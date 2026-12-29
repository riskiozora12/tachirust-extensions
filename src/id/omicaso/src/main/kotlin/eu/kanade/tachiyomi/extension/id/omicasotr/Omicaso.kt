package eu.kanade.tachiyomi.extension.id.omicasotr

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry

import eu.kanade.tachiyomi.network.GET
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
import java.util.Locale

/**
 * Omicaso: Indonesian MIXED manga/manhwa catalog. Origin returned
 * HTTP 521 from the build VM 27 Dec 2026, so this parser is untested
 * there and must be verified on the user's phone. Indexed pages
 * (Nov 2026 crawl) show a custom catalog at the root with
 * /?genre=<slug> and /?genre=<slug>&sort=updated filters, "Trending
 * Now" / "Latest Chapter Updates" / "Library" sections and Adult
 * genres mixed with general titles. The parser therefore keys off
 * series anchors and chapter anchors generically instead of theme
 * classes, and errors honestly when nothing parses.
 * Icon: text logo (no favicon reachable while the origin is down).
 * versionId = 2.
 */
class Omicaso : HttpSource() {
    init { HostLock.verify() }

    override val name = "Omicaso"
    override val baseUrl = "https://omicaso.org"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    private class GenreFilter(name: String) : Filter.TriState(name)
    private class GenreGroup(genres: List<String>) :
        Filter.Group<GenreFilter>("Genre", genres.map { GenreFilter(it) })

    override fun getFilterList(): FilterList = FilterList(GenreGroup(GENRES))

    override suspend fun getPopularManga(page: Int): MangasPage =
        catalog(page, sort = "popular")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        catalog(page, sort = "updated")

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val genres = mutableListOf<String>()
        filters.forEach { filter ->
            if (filter is GenreGroup) {
                filter.state.forEach { g ->
                    if (g.state == Filter.TriState.STATE_INCLUDE) genres += slug(g.name)
                }
            }
        }
        return catalog(page, sort = "updated", genres = genres, query = query)
    }

    private suspend fun catalog(
        page: Int,
        sort: String,
        genres: List<String> = emptyList(),
        query: String = "",
    ): MangasPage {
        val builder = "$baseUrl/".toHttpUrl().newBuilder()
            .addQueryParameter("sort", sort)
        genres.forEach { builder.addQueryParameter("genre", it) }
        if (query.isNotBlank()) builder.addQueryParameter("q", query)
        if (page > 1) builder.addQueryParameter("page", page.toString())
        val url = builder.build().toString()
        val doc = fetchDocument(url)
        val seen = mutableSetOf<String>()
        var rawCount = 0
        val mangas = doc.select("a[href]").mapNotNull { link ->
            val href = link.absUrl("href").ifBlank { link.attr("href") }
            if (!SERIES_REGEX.containsMatchIn(href)) return@mapNotNull null
            val path = pathOf(href)
            if (!seen.add(path)) return@mapNotNull null
            val img = link.selectFirst("img")
            val title = link.selectFirst("h2, h3, .title")?.text()?.trim()?.ifBlank { null }
                ?: img?.attr("alt")?.trim()?.ifBlank { null }
                ?: link.text().trim().lines().firstOrNull()?.trim()?.ifBlank { null }
                ?: return@mapNotNull null
            rawCount++
            if (query.isNotBlank() && !title.contains(query, true)) return@mapNotNull null
            SManga.create().also { created ->
                created.url = path
                created.title = title
                created.thumbnail_url = img?.let { imgUrl(it.absUrl("src").ifBlank { it.attr("src") }) }
            }
        }
        // EXT17-05: empty search is a result, not an error
        if (mangas.isEmpty() && page == 1 && query.isBlank() && genres.isEmpty()) {
            throw IOException("Tidak ada komik ditemukan / no manga parsed — $url")
        }
        // EXT17-06: hasNext from raw count before client query filter
        return MangasPage(mangas, mangas.isNotEmpty() && rawCount >= 24)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val url = baseUrl + manga.url
        val doc = fetchDocument(url)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = doc.selectFirst("h1")?.text()?.trim()?.ifBlank { null } ?: manga.title
                created.thumbnail_url = doc.selectFirst("meta[property=og:image]")?.attr("content")
                    ?.let { imgUrl(it) } ?: manga.thumbnail_url
                created.description = doc.selectFirst("meta[property=og:description]")?.attr("content")
                    ?.trim()?.ifBlank { null }
                created.genre = doc.select("a[href*='genre='], a[href*=/genre/]")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }.distinct().joinToString().ifBlank { null }
                created.status = SManga.UNKNOWN
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select("a[href]").mapNotNull { link ->
                val href = link.absUrl("href").ifBlank { link.attr("href") }
                if (!CHAPTER_REGEX.containsMatchIn(href)) return@mapNotNull null
                val name = link.text().trim().lines().firstOrNull()?.trim()
                    ?.ifBlank { null } ?: return@mapNotNull null
                val number = NUMBER_REGEX.find(name)?.groupValues?.get(1)
                    ?: NUMBER_REGEX.find(href)?.groupValues?.get(1)
                    ?: return@mapNotNull null
                SChapter.create().also { created ->
                    created.url = pathOf(href)
                    created.name = if (name.contains("chapter", true) || name.contains("ch.", true)) {
                        name
                    } else {
                        "Chapter $number"
                    }
                    created.chapter_number = number.toFloatOrNull() ?: -1f
                }
            }.distinctBy { it.url }
                .sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter ditemukan / no chapters parsed — $url")
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter)
        val doc = fetchDocument(url)
        val images = doc.select("main img, article img, .reader img, .chapter-content img, img")
            .mapNotNull { img ->
                listOf("src", "data-src", "data-lazy-src")
                    .firstNotNullOfOrNull { attr -> img.absUrl(attr).ifBlank { img.attr(attr) }.ifBlank { null } }
                    ?.let { imgUrl(it) }
            }
            .filter { !it.contains("logo", true) && !it.contains("avatar", true) }
            .distinct()
        if (images.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — $url")
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document {
        val body = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        return Jsoup.parse(body, url)
    }

    private fun pathOf(href: String): String =
        href.removePrefix(baseUrl).ifBlank { "/" }.let { if (it.startsWith("/")) it else "/$it" }

    private fun imgUrl(url: String): String? = when {
        url.isBlank() || url.startsWith("data:") -> null
        url.startsWith("//") -> "https:$url"
        url.startsWith("/") -> baseUrl + url
        else -> url
    }

    private fun slug(name: String): String =
        name.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-')

    companion object {
        private val SERIES_REGEX = Regex(
            "/(series|manga|manhwa|manhua|komik|title)/[^/]+/?$",
            RegexOption.IGNORE_CASE,
        )
        private val CHAPTER_REGEX = Regex(
            "(chapter|ch)[-_/ ]?\\d+",
            RegexOption.IGNORE_CASE,
        )
        private val NUMBER_REGEX = Regex("(\\d+(?:\\.\\d+)?)")
        private val GENRES = listOf(
            "Action", "Adult", "Adventure", "Aliens", "Comedy", "Drama",
            "Ecchi", "Fantasy", "Full Color", "Harem", "Historical",
            "Horror", "Isekai", "Josei", "Magic", "Magical Girls",
            "Mature", "Romance", "Royal Family", "School Life", "Seinen",
            "Shoujo", "Shounen", "Slice of Life", "Supernatural", "Webtoon",
        )
    }
}
