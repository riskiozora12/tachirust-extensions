package eu.kanade.tachiyomi.extension.id.siikomiktr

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
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException

/**
 * Siikomik (siikomik.com): Next.js SSR comic site, live-tested
 * 27 Dec 2026. List at /komik/ (a.s4-card cards), search at
 * /cari/?q=<query>&genre=<slug>, detail /komik/<slug>/ with chapters
 * /komik/<slug>/chapter-<n>/, reader page images are signed
 * /api/media/... URLs embedded in the SSR payload (only the first few
 * are <img> tags, so page URLs are extracted from the raw HTML and
 * deduped in order). List pagination is client-side, so browse
 * returns the first SSR page. Own extension + site logo icon
 * (/logo.png 192x192).
 */
class Siikomik : HttpSource() {
    init { HostLock.verify() }

    override val name = "Siikomik"
    override val baseUrl = "https://siikomik.com"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    private class GenreFilter(name: String, val slug: String) : Filter.TriState(name)
    private class GenreGroup(genres: List<Pair<String, String>>) :
        Filter.Group<GenreFilter>("Genre", genres.map { GenreFilter(it.first, it.second) })

    override fun getFilterList(): FilterList = FilterList(GenreGroup(GENRES))

    override suspend fun getPopularManga(page: Int): MangasPage = fetchCards("$baseUrl/komik/", page)
    override suspend fun getLatestUpdates(page: Int): MangasPage = fetchCards("$baseUrl/komik/", page)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        var genre = ""
        filters.forEach { filter ->
            if (filter is GenreGroup) {
                filter.state.forEach { g ->
                    if (g.state == Filter.TriState.STATE_INCLUDE && genre.isBlank()) genre = g.slug
                }
            }
        }
        if (query.isBlank() && genre.isBlank()) return getLatestUpdates(page)
        val url = "$baseUrl/cari/".toHttpUrl().newBuilder()
            .addQueryParameter("q", query)
            .apply { if (genre.isNotBlank()) addQueryParameter("genre", genre) }
            .build().toString()
        return fetchCards(url, page)
    }

    private suspend fun fetchCards(url: String, page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val doc = fetchDocument(url)
        val mangas = parseCards(doc)
        if (mangas.isEmpty()) throw IOException("Tidak ada hasil / no results — $url")
        return MangasPage(mangas, false)
    }

    private fun parseCards(doc: Document): List<SManga> {
        val byUrl = linkedMapOf<String, SManga>()
        doc.select("a[href*=/komik/]").forEach { link ->
            val path = pathOf(link.absUrl("href"))
            if (!DETAIL_REGEX.matches(path)) return@forEach
            val img = link.selectFirst("img")
            val title = listOf(
                link.attr("title"),
                img?.attr("alt") ?: "",
                link.selectFirst("h1, h2, h3, h4")?.text() ?: "",
            ).firstOrNull { it.isNotBlank() }?.trim() ?: return@forEach
            if (path !in byUrl) {
                byUrl[path] = SManga.create().also { created ->
                    created.url = path
                    created.title = title
                    created.thumbnail_url = img?.absUrl("src")?.ifBlank { null }
                }
            }
        }
        return byUrl.values.toList()
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val doc = fetchDocument(baseUrl + manga.url)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = doc.selectFirst("h1")?.text()?.trim()?.ifBlank { null } ?: manga.title
                created.thumbnail_url = doc.selectFirst("meta[property=og:image]")?.attr("content")
                    ?.ifBlank { null } ?: manga.thumbnail_url
                created.description = doc.select("p").map { it.text().trim() }
                    .filter { it.length > 40 }.maxByOrNull { it.length }
                created.genre = doc.select("a[href*=genre=]").map { it.text().trim() }
                    .filter { it.isNotBlank() }.distinct().joinToString().ifBlank { null }
                val text = doc.body().text()
                created.status = when {
                    text.contains("OnGoing", true) || text.contains("Ongoing", true) -> SManga.ONGOING
                    text.contains("Completed", true) -> SManga.COMPLETED
                    text.contains("Hiatus", true) -> SManga.ON_HIATUS
                    else -> SManga.UNKNOWN
                }
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select("a[href*=/chapter-]").mapNotNull { link ->
                val path = pathOf(link.absUrl("href"))
                if (!path.startsWith(manga.url.trimEnd('/') + "/")) return@mapNotNull null
                val match = CHAPTER_REGEX.find(path) ?: return@mapNotNull null
                SChapter.create().also { created ->
                    created.url = path
                    created.name = "Chapter ${match.groupValues[1]}"
                    created.chapter_number = match.groupValues[1].toFloatOrNull() ?: -1f
                }
            }.distinctBy { it.url }.sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter ditemukan / no chapters — ${manga.url}")
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val html = fetchString(url)
        // Signed media URLs appear several times in the SSR payload;
        // keep first occurrence order, drop cover-sized variants.
        val images = MEDIA_REGEX.findAll(html.replace("&amp;", "&"))
            .map { it.value }
            .filter { !it.contains("-193x278") && !it.contains("-250x500") &&
                !it.contains("-350x490") && !it.contains("-430x430") &&
                !it.contains("-450x450") }
            .distinct()
            .toList()
        if (images.isEmpty()) throw IOException("Tidak ada halaman gambar / no page images — $url")
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchString(url: String): String = try {
        client.newCall(GET(url, headers)).awaitSuccess().use { it.body.string() }
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    private suspend fun fetchDocument(url: String): Document = Jsoup.parse(fetchString(url), url)

    private fun pathOf(href: String): String = runCatching {
        href.toHttpUrl().encodedPath
    }.getOrDefault(href.trim().removePrefix(baseUrl))

    companion object {
        private val DETAIL_REGEX = Regex("^/komik/[^/]+/?$")
        private val CHAPTER_REGEX = Regex("/chapter-([0-9]+(?:\\.[0-9]+)?)/?$")
        private val MEDIA_REGEX = Regex(
            "https://siikomik\\.com/api/media/[^\\s\"'<>\\\\]+\\.(?:webp|jpg|jpeg|png)(?:\\?[^\\s\"'<>\\\\]*)?",
        )

        // Genre links on /komik/ (live 27 Dec 2026).
        private val GENRES = listOf(
            "Action" to "action", "Adult" to "adult", "Adventure" to "adventure",
            "Comedy" to "comedy", "Drama" to "drama", "Ecchi" to "ecchi",
            "Fantasy" to "fantasy", "Harem" to "harem", "Historical" to "historical",
            "Horror" to "horror", "Mystery" to "mystery", "Office" to "office",
            "Office Workers" to "office-workers", "Psychological" to "psychological",
            "Revenge" to "revenge", "Romance" to "romance", "School Life" to "school-life",
            "Slice of Life" to "slice-of-life", "Smut" to "smut", "Sports" to "sports",
            "Supernatural" to "supernatural", "Tragedy" to "tragedy",
        )
    }
}
