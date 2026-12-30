package eu.kanade.tachiyomi.multisrc.hentaiclap

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.Headers
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLEncoder

/**
 * HentaiClap (https://hentaiclap.com) dedicated parser, 28 Dec 2026.
 *
 * The all-languages batch pointed all 8 modules at the generic
 * engine: card markup puts the category h3 ("Artist CG", "Western")
 * before the real title, so grid titles were the category, and
 * detail showed "0 bab" (user screenshot 28 Dec 2026).
 * Markup verified live the same day via impit (skill impit_tls):
 *  - Cards: .thumb, title a[href^=/gallery/] h2, cover
 *    .inner_thumb img data-src (.../thumb.jpg), 25 per page.
 *  - Latest: /language/<name>/[?page=N]; Popular:
 *    /language/<name>/popular/[?page=N] (all 7 module languages
 *    verified live; "all" falls back to the newest homepage).
 *  - Search: /search/?key=<q>[&page=N], global only (a
 *    "language:english" term returns 0 cards, verified live).
 *  - Detail: h1, cover.jpg, .gt_right_info rows (Parodies /
 *    Artists / Languages / Category / Tags, values a.gt_tag with
 *    a count badge), span.pages "Pages N", relative upload time.
 *  - Reader: one gallery = one chapter. Detail thumbs
 *    #thumbs_container .gb_thumb are Nt.jpg but the full-page
 *    extension varies per page (verified 1.jpg vs 10.webp on the
 *    same gallery), so each /read/<id>/<n>/ page is fetched and
 *    its img data-src used; fetched 8 at a time.
 * No desktop UA override: the app/WebView mobile UA stays, so any
 * Cloudflare clearance from WebView remains valid for requests.
 * versionId = 2, host-locked, own icon per module.
 */
abstract class HentaiClapSource(
    override val lang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "HentaiClap"
    override val baseUrl = "https://hentaiclap.com"
    override val supportsLatest = true
    override val versionId = 2

    private val languageName: String? = LANGUAGE_NAMES[lang]

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    // Gelombang 3 genre/kategori asli situs (riset3).
    private class CategoryFilter :
        eu.kanade.tachiyomi.source.model.Filter.Select<String>(
            "Category",
            arrayOf("All", "western", "doujinshi"),
        ) {
        val value: String?
            get() = values.getOrNull(state)?.takeIf { it != "All" }
    }

    override fun getFilterList(): FilterList = FilterList(CategoryFilter())

    override suspend fun getPopularManga(page: Int): MangasPage {
        val language = languageName ?: return listPage(pagePath("/", page), page)
        return listPage(pagePath("/language/$language/popular/", page), page)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val language = languageName ?: return listPage(pagePath("/", page), page)
        return listPage(pagePath("/language/$language/", page), page)
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val category = filters.filterIsInstance<CategoryFilter>()
            .firstOrNull()?.value
        if (category != null) {
            if (query.isNotBlank()) {
                throw IOException(
                    "Kosongkan pencarian untuk memakai filter " +
                        "kategori / clear search to use category filter",
                )
            }
            return listPage("/category/$category/" + if (page > 1) "?page=$page" else "", page)
        }
        if (query.isBlank()) return getLatestUpdates(page)
        val url = "$baseUrl/search/?key=" + URLEncoder.encode(query.trim(), "UTF-8") +
            if (page > 1) "&page=$page" else ""
        val doc = fetchDocument(url)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            if (page == 1) throw IOException("Tidak ada hasil / no results — $name: $query")
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private fun pagePath(path: String, page: Int): String =
        if (page > 1) "$path?page=$page" else path

    private suspend fun listPage(path: String, page: Int): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            if (page == 1) throw IOException("Daftar kosong / empty list — $name: $path")
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private fun parseList(doc: Document): List<SManga> =
        doc.select(".thumb").mapNotNull { card ->
            val titleLink = card.selectFirst("a[href^=/gallery/] h2")
                ?.parent() ?: return@mapNotNull null
            val title = titleLink.text().trim().takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(titleLink.attr("href"))
                manga.thumbnail_url = card.selectFirst(".inner_thumb img")
                    ?.attr("data-src")?.takeIf { it.startsWith("http") }
            }
        }.distinctBy { it.url }

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.select("a.page-link").any { link ->
            Regex("[?&]page=${page + 1}(?![0-9])").containsMatchIn(link.attr("href"))
        }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val title = doc.selectFirst("h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Galeri tidak ditemukan / gallery not found — ${manga.url}")
        // span.pages can overcount by one vs the thumb grid
        // (verified: "Pages 11", 10 thumbs/read links), so the
        // thumb count wins when present.
        val thumbCount = doc.select("#thumbs_container .gb_thumb").size
        val pages = if (thumbCount > 0) {
            thumbCount.toString()
        } else {
            doc.selectFirst(".gt_right_info .pages")?.text()
                ?.let { PAGES_REGEX.find(it)?.groupValues?.get(1) }
        }
        val details = if (fetchDetails) {
            val tags = mutableListOf<String>()
            var author: String? = null
            var artist: String? = null
            doc.select(".gt_right_info ul").forEach { row ->
                val label = row.selectFirst(".ri_txt")?.text()?.trim()
                    ?: return@forEach
                val values = row.select("a.gt_tag, a.gt_tag_second").map { link ->
                    link.clone().also { it.select(".badge").remove() }
                        .text().trim()
                }.filter { it.isNotBlank() }
                when (label) {
                    "Artists" -> artist = values.joinToString()
                        .takeIf { it.isNotBlank() }
                    "Groups" -> author = values.joinToString()
                        .takeIf { it.isNotBlank() }
                }
                if (label != "Languages" && label != "Language") {
                    tags += values
                }
            }
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc.select("img")
                    .firstNotNullOfOrNull { img ->
                        img.attr("data-src")
                            .takeIf { it.startsWith("http") && it.endsWith("/cover.jpg") }
                    } ?: manga.thumbnail_url
                created.author = author ?: artist
                created.artist = artist
                created.genre = tags.distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.description = pages?.let { "$it pages" }
                created.status = SManga.COMPLETED
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url
                    chapter.name = if (pages != null) {
                        "Gallery ($pages pages)"
                    } else {
                        "Gallery"
                    }
                    chapter.chapter_number = 1f
                    chapter.date_upload = parseUploaded(doc)
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        val readUrls = doc.select("#thumbs_container .gb_thumb a")
            .map { normalizeUrl(it.attr("href")) }
            .filter { it.startsWith("/read/") }
            .distinct()
        if (readUrls.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        // Full-page extension varies (jpg/webp), so read each
        // /read/<id>/<n>/ page; 8 in flight at a time.
        val images = mutableListOf<String>()
        for (chunk in readUrls.chunked(8)) {
            val fetched = coroutineScope {
                chunk.map { readUrl ->
                    async {
                        val readDoc = fetchDocument(baseUrl + readUrl)
                        readDoc.select("img").firstNotNullOfOrNull { img ->
                            img.attr("data-src").takeIf {
                                it.startsWith("http") &&
                                    (it.endsWith(".jpg") || it.endsWith(".webp") ||
                                        it.endsWith(".png"))
                            }
                        } ?: throw IOException(
                            "Halaman gambar tidak ditemukan / page image not found — $readUrl",
                        )
                    }
                }.awaitAll()
            }
            images += fetched
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, baseUrl + readUrls[index], imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl)
        return if (path.startsWith("/")) path else "/$path"
    }

    private fun parseUploaded(doc: Document): Long {
        val text = doc.selectFirst(".gt_right_info .added")?.text()
            ?.lowercase() ?: return 0L
        val amount = PAGES_REGEX.find(text)?.groupValues?.get(1)
            ?.toLongOrNull() ?: return 0L
        val unitMs = when {
            "minute" in text -> 60_000L
            "hour" in text -> 3_600_000L
            "day" in text -> 86_400_000L
            "week" in text -> 604_800_000L
            "month" in text -> 2_592_000_000L
            "year" in text -> 31_536_000_000L
            else -> return 0L
        }
        return System.currentTimeMillis() - amount * unitMs
    }

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private val PAGES_REGEX = Regex("""(\d+)""")

        // Module lang -> hentaiclap.com /language/<name>; every
        // name below verified live 28 Dec 2026. "all" has no entry
        // on purpose (homepage newest / global search).
        private val LANGUAGE_NAMES = mapOf(
            "en" to "english",
            "ja" to "japanese",
            "es" to "spanish",
            "fr" to "french",
            "ko" to "korean",
            "de" to "german",
            "ru" to "russian",
        )
    }
}
