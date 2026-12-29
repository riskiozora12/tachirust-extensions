package eu.kanade.tachiyomi.extension.id.natsutr

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.FormBody
import okhttp3.Headers
import org.json.JSONArray
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.util.Locale

/**
 * Natsu: Indonesian MIXED WordPress source, custom Tailwind theme
 * (natsu_id). Live-tested 27 Dec 2026:
 *  - Library: POST /wp-admin/admin-ajax.php?action=advanced_search with
 *    nonce (from ?type=search_form&action=get_nonce), page, genre /
 *    genre_exclude (JSON arrays of slugs), type, status, order,
 *    orderby=popular|updated|rating|title, query. Returns card HTML
 *    with /manga/<slug>/ anchors (Martial Peak first for popular).
 *  - Detail: /manga/<slug>/ h1, a[href*=/genre/], chapter anchors
 *    /manga/<slug>/chapter-<n>.<id>/ (242 chapters proven inline)
 *  - Reader: page images on cdn.natsu.id (55 proven)
 * Icon: site Icon-Natsu-300x300.png. versionId = 2.
 */
class Natsu : HttpSource() {
    init { HostLock.verify() }

    override val name = "Natsu"
    override val baseUrl = "https://natsu.one"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/library/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    private class GenreFilter(name: String) : Filter.TriState(name)
    private class GenreGroup(genres: List<String>) :
        Filter.Group<GenreFilter>("Genre", genres.map { GenreFilter(it) })

    private class SortFilter : Filter.Select<String>(
        "Urutkan",
        arrayOf("Popular", "Updated", "Rating", "Title"),
    ) {
        val value: String get() = arrayOf("popular", "updated", "rating", "title")[state]
    }

    override fun getFilterList(): FilterList = FilterList(
        SortFilter(),
        Filter.Separator(),
        GenreGroup(GENRES),
    )

    override suspend fun getPopularManga(page: Int): MangasPage = library(page, "popular")
    override suspend fun getLatestUpdates(page: Int): MangasPage = library(page, "updated")

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        var sort = "popular"
        val included = mutableListOf<String>()
        val excluded = mutableListOf<String>()
        filters.forEach { filter ->
            when (filter) {
                is SortFilter -> sort = filter.value
                is GenreGroup -> filter.state.forEach { genre ->
                    when (genre.state) {
                        Filter.TriState.STATE_INCLUDE -> included += slug(genre.name)
                        Filter.TriState.STATE_EXCLUDE -> excluded += slug(genre.name)
                    }
                }
                else -> Unit
            }
        }
        return library(page, sort, query, included, excluded)
    }

    private suspend fun library(
        page: Int,
        orderby: String,
        query: String = "",
        genres: List<String> = emptyList(),
        excluded: List<String> = emptyList(),
    ): MangasPage {
        val nonceHtml = fetchText("$baseUrl/wp-admin/admin-ajax.php?type=search_form&action=get_nonce")
        val nonce = NONCE_REGEX.find(nonceHtml)?.groupValues?.get(1)
            ?: throw IOException("Nonce pencarian tidak ditemukan / search nonce missing — $baseUrl/library/")
        val body = FormBody.Builder()
            .add("nonce", nonce)
            .add("page", page.toString())
            .add("genre", JSONArray(genres).toString())
            .add("genre_exclude", JSONArray(excluded).toString())
            .add("author", "[]")
            .add("artist", "[]")
            .add("project", "0")
            .add("type", "[]")
            .add("status", "[]")
            .add("order", "desc")
            .add("orderby", orderby)
            .add("query", query)
            .build()
        val html = try {
            client.newCall(
                POST("$baseUrl/wp-admin/admin-ajax.php?action=advanced_search", headers, body),
            ).awaitSuccessRetry().use { it.body.string() }
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $baseUrl/library/", e)
        }
        val doc = Jsoup.parse(html, baseUrl)
        val seen = mutableSetOf<String>()
        val rawLinks = doc.select("a[href*=/manga/]")
        val rawCount = rawLinks.count { link ->
            SERIES_REGEX.containsMatchIn(
                link.absUrl("href").ifBlank { link.attr("href") },
            )
        }
        val mangas = rawLinks.mapNotNull { link ->
            val href = link.absUrl("href").ifBlank { link.attr("href") }
            if (!SERIES_REGEX.containsMatchIn(href)) return@mapNotNull null
            val path = pathOf(href)
            if (!seen.add(path)) return@mapNotNull null
            val img = link.selectFirst("img")
            val title = img?.attr("alt")?.trim()?.ifBlank { null }
                ?: link.text().trim().lines().firstOrNull()?.trim()?.ifBlank { null }
                ?: return@mapNotNull null
            SManga.create().also { created ->
                created.url = path
                created.title = title
                created.thumbnail_url = img?.let {
                    imgUrl(it.absUrl("src").ifBlank { it.attr("src") })
                }
            }
        }
        if (mangas.isEmpty() && page == 1 && query.isBlank() && genres.isEmpty()) {
            throw IOException("Tidak ada komik ditemukan / no manga parsed (advanced_search) — $baseUrl/library/")
        }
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
                created.genre = doc.select("a[href*=/genre/]").map { it.text().trim() }
                    .filter { it.isNotBlank() }.distinct().joinToString().ifBlank { null }
                created.status = SManga.UNKNOWN
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select("a[href*=/chapter-]").mapNotNull { link ->
                val href = link.absUrl("href").ifBlank { link.attr("href") }
                val number = CHAPTER_REGEX.find(href)?.groupValues?.get(1) ?: return@mapNotNull null
                SChapter.create().also { created ->
                    created.url = pathOf(href)
                    created.name = "Chapter $number"
                    created.chapter_number = number.toFloatOrNull() ?: -1f
                    created.date_upload = parseRelativeDate(link.parent()?.text())
                }
            }.distinctBy { it.url }.sortedByDescending { it.chapter_number }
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
        val images = doc.select("img[src]")
            .mapNotNull { imgUrl(it.absUrl("src").ifBlank { it.attr("src") }) }
            .filter { it.contains("cdn.natsu.id") || it.contains("/img/") }
            .distinct()
        if (images.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images (cdn.natsu.id) — $url")
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchText(url: String): String = try {
        client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    private suspend fun fetchDocument(url: String): Document = Jsoup.parse(fetchText(url), url)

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

    private fun parseRelativeDate(text: String?): Long {
        if (text.isNullOrBlank()) return 0L
        val match = Regex("(\\d+)\\s*(menit|minute|jam|hour|hari|day|minggu|week|bulan|month|tahun|year)")
            .find(text.lowercase(Locale.ROOT)) ?: return 0L
        val amount = match.groupValues[1].toLongOrNull() ?: return 0L
        val day = 86_400_000L
        val ago = when (match.groupValues[2]) {
            "menit", "minute" -> amount * 60_000L
            "jam", "hour" -> amount * 3_600_000L
            "hari", "day" -> amount * day
            "minggu", "week" -> amount * 7 * day
            "bulan", "month" -> amount * 30 * day
            else -> amount * 365 * day
        }
        return System.currentTimeMillis() - ago
    }

    companion object {
        private val NONCE_REGEX = Regex("name=['\"]search_nonce['\"]\\s+value=['\"]([^'\"]+)")
        private val SERIES_REGEX = Regex("/manga/[^/]+/?$")
        private val CHAPTER_REGEX = Regex("/chapter-(\\d+(?:\\.\\d+)?)\\.")
        private val GENRES = listOf(
            "Action", "Adult", "Adventure", "Comedy", "Drama", "Ecchi", "Fantasy",
            "Harem", "Historical", "Horror", "Isekai", "Josei", "Magic",
            "Martial Arts", "Mature", "Mystery", "Romance", "School Life",
            "Sci-fi", "Seinen", "Shoujo", "Shounen", "Slice of Life",
            "Supernatural", "Thriller", "Webtoon", "Yaoi", "Yuri",
        )
    }
}
