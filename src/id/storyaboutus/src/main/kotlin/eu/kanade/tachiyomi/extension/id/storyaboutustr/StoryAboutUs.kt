package eu.kanade.tachiyomi.extension.id.storyaboutustr

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Headers
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.util.Locale

/**
 * Story About Us (https://www.storyabout-us.com): Indonesian BL /
 * omegaverse NOVEL site (text chapters, not comic pages) behind
 * Cloudflare — every path returned 403 "Your request was blocked."
 * from the build VM on 27 Dec 2026, so this parser is built from the
 * search-index crawl of the same week and is UNTESTED from the VM;
 * the user tests on phone.
 * Indexed evidence:
 *  - List: GET /novel/index.html — cards with h3 title,
 *    "Ongoing · 216 chapter · 1771 view", hashtags (#omegaverse)
 *    (list is JS-rendered; the crawler saw "0 judul")
 *  - Reader: GET /novel/reader.html?novel={slug}&chapter={n}
 *    ("Novel Reader — Story About Us", synopsis + "BAB {n}" text)
 * Because chapters are text, getPageList only returns images when the
 * reader page actually contains page images; otherwise it throws a
 * clear error pointing at the WebView instead of faking pages.
 * versionId = 2. Own extension; icon is a temporary monogram — the
 * origin is Cloudflare-blocked from the VM and no favicon is present
 * in the Google/DuckDuckGo favicon indexes (checked 27 Dec 2026),
 * replace icon.png/mipmaps with the real logo when reachable.
 */
class StoryAboutUs : HttpSource() {
    init { HostLock.verify() }

    override val name = "Story About Us"
    override val baseUrl = "https://www.storyabout-us.com"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    private class GenreFilter(name: String) : Filter.TriState(name)
    private class GenreGroup(genres: List<String>) :
        Filter.Group<GenreFilter>("Genre / Tag", genres.map { GenreFilter(it) })

    override fun getFilterList(): FilterList = FilterList(GenreGroup(GENRES))

    override suspend fun getPopularManga(page: Int): MangasPage = listNovels(page)
    override suspend fun getLatestUpdates(page: Int): MangasPage = listNovels(page)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val included = mutableSetOf<String>()
        val excluded = mutableSetOf<String>()
        filters.forEach { filter ->
            if (filter is GenreGroup) {
                filter.state.forEach { g ->
                    when (g.state) {
                        Filter.TriState.STATE_INCLUDE ->
                            included += g.name.lowercase(Locale.ROOT)
                        Filter.TriState.STATE_EXCLUDE ->
                            excluded += g.name.lowercase(Locale.ROOT)
                    }
                }
            }
        }
        val all = listNovels(1).mangas
        val filtered = all.filter { manga ->
            (query.isBlank() || manga.title.contains(query, true)) &&
                (included.isEmpty() || included.any { tag ->
                    manga.genre.orEmpty().lowercase(Locale.ROOT).contains(tag)
                }) &&
                excluded.none { tag ->
                    manga.genre.orEmpty().lowercase(Locale.ROOT).contains(tag)
                }
        }
        if (filtered.isEmpty()) {
            throw IOException("Tidak ada hasil / no results — $name")
        }
        return MangasPage(filtered, false)
    }

    private suspend fun listNovels(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val doc = fetchDocument("$baseUrl/novel/index.html")
        val mangas = parseNovelCards(doc)
        if (mangas.isEmpty()) {
            throw IOException(
                "Daftar novel kosong / empty novel list (daftar dirender JS " +
                    "dan situs di belakang Cloudflare; buka WebView sekali " +
                    "bila kena challenge) — $name",
            )
        }
        return MangasPage(mangas, false)
    }

    private fun parseNovelCards(doc: Document): List<SManga> {
        val bySlug = linkedMapOf<String, SManga>()
        doc.select("a[href*=reader.html], a[href*=novel=]").forEach { a ->
            val slug = Regex("novel=([a-z0-9-]+)").find(a.attr("href"))
                ?.groupValues?.get(1) ?: return@forEach
            val cardText = a.parent()?.text().orEmpty()
            val title = a.selectFirst("h2, h3, h4")?.text()?.trim()
                ?: a.text().trim().lines().firstOrNull()?.trim()
            if (title.isNullOrBlank() || bySlug.containsKey(slug)) return@forEach
            bySlug[slug] = SManga.create().also { created ->
                created.url = "/novel/reader.html?novel=$slug&chapter=1"
                created.title = title
                created.thumbnail_url = a.selectFirst("img")?.absUrl("src")?.ifBlank { null }
                created.genre = Regex("#([A-Za-z0-9_]+)").findAll(cardText)
                    .map { it.groupValues[1] }.distinct().joinToString()
                    .ifBlank { null }
                created.status = parseStatus(cardText)
            }
        }
        if (bySlug.isNotEmpty()) return bySlug.values.toList()
        // Fallback: heading cards whose link shape differs.
        return doc.select("h3").mapNotNull { h3 ->
            val title = h3.text().trim()
            val href = h3.parents().select("a[href]").firstOrNull()?.attr("href").orEmpty()
            val slug = Regex("novel=([a-z0-9-]+)").find(href)?.groupValues?.get(1)
                ?: return@mapNotNull null
            if (title.isBlank()) return@mapNotNull null
            SManga.create().also { created ->
                created.url = "/novel/reader.html?novel=$slug&chapter=1"
                created.title = title
            }
        }.distinctBy { it.url }
    }

    private fun parseStatus(text: String): Int = when {
        text.contains("Ongoing", true) -> SManga.ONGOING
        text.contains("End", true) || text.contains("Completed", true) ||
            text.contains("Tamat", true) -> SManga.COMPLETED
        text.contains("Hiatus", true) -> SManga.ON_HIATUS
        else -> SManga.UNKNOWN
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val slug = Regex("novel=([a-z0-9-]+)").find(manga.url)?.groupValues?.get(1)
            ?: throw IOException("URL novel tidak dikenal — ${manga.url}")
        val doc = fetchDocument("$baseUrl/novel/reader.html?novel=$slug&chapter=1")
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = manga.title
                created.thumbnail_url = doc.selectFirst("meta[property=og:image]")
                    ?.attr("content")?.ifBlank { null } ?: manga.thumbnail_url
                created.description = doc.selectFirst("meta[name=description]")
                    ?.attr("content")?.ifBlank { null }
                    ?: doc.select("p").map { it.text().trim() }
                        .filter { it.length > 80 }.maxByOrNull { it.length }
                created.genre = manga.genre
                created.status = manga.status
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val numbers = doc.select("a[href*=reader.html], option[value*=chapter]")
                .mapNotNull { element ->
                    val href = element.attr("href").ifBlank { element.attr("value") }
                    if (!href.contains("novel=$slug")) return@mapNotNull null
                    Regex("chapter=(\\d+)").find(href)?.groupValues?.get(1)?.toIntOrNull()
                }.distinct().sortedDescending()
            val effective = numbers.ifEmpty { listOf(1) }
            effective.map { number ->
                SChapter.create().also { created ->
                    created.url = "/novel/reader.html?novel=$slug&chapter=$number"
                    created.name = "Bab $number"
                    created.chapter_number = number.toFloat()
                }
            }
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        val urls = doc.select("main img, article img, .reader img, #reader img")
            .mapNotNull { img ->
                img.absUrl("src").ifBlank { img.absUrl("data-src") }.ifBlank { null }
            }
            .filter {
                !it.contains("logo", true) && !it.contains("avatar", true) &&
                    !it.contains("favicon", true) && !it.contains("cover", true)
            }
            .distinct()
        if (urls.isEmpty()) {
            throw IOException(
                "Chapter ini novel teks, bukan gambar / text novel chapter, " +
                    "no page images — buka lewat WebView: ${baseUrl + chapter.url}",
            )
        }
        return urls.mapIndexed { index, imageUrl ->
            Page(index, baseUrl + chapter.url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccess().use { it.body.string() }
        if (body.contains("Your request was blocked") ||
            (body.contains("Just a moment") && body.contains("challenges.cloudflare.com"))
        ) {
            throw IOException(
                "Cloudflare challenge — buka WebView untuk verifikasi / " +
                    "open WebView to verify — $url",
            )
        }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        // Tags/genres seen in the index crawl (hashtags + story guides).
        private val GENRES = listOf(
            "Omegaverse", "Drama", "Romance", "Historical", "Oriental",
            "Kontemporer", "Regresi", "Balas Dendam", "Kerajaan", "Chaebol",
            "Cinta Pertama", "Kontrak", "Penyembuhan", "Dark", "Komedi",
            "Fantasy", "Modern", "Sekolah", "Kantor", "Reinkarnasi",
        )
    }
}
