package eu.kanade.tachiyomi.extension.id.sektekomiktr

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.multisrc.hostlock.optText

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
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Sekte Komik (01.sektekomik.id): behind Cloudflare from the test
 * network on 27 Dec 2026 (403 "Just a moment..." on /, /manga and
 * /api/...), so this is built from public evidence: the indexed
 * "Daftar Komik" page lives at /manga?categorie=<genre> with
 * Order/Type/Genre selectors, and the same operator runs
 * sektedoujin.cc whose public JSON API shape is
 * /api/latest|/api/series/{slug}|/api/read/{slug}/{n}. The source
 * tries that API first and falls back to parsing /manga HTML cards,
 * detail /manga/<slug> and chapter anchors. Own extension + site
 * favicon icon (130x130 via Google favicon cache, direct fetch is
 * Cloudflare-blocked).
 */
class SekteKomik : HttpSource() {
    init { HostLock.verify() }

    override val name = "Sekte Komik"
    override val baseUrl = "https://01.sektekomik.id"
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

    override suspend fun getPopularManga(page: Int): MangasPage = browse(page)
    override suspend fun getLatestUpdates(page: Int): MangasPage = browse(page)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        var genreName = ""
        var genreSlug = ""
        filters.forEach { filter ->
            if (filter is GenreGroup) {
                filter.state.forEach { g ->
                    if (g.state == Filter.TriState.STATE_INCLUDE && genreSlug.isBlank()) {
                        genreName = g.name
                        genreSlug = g.slug
                    }
                }
            }
        }
        return browse(page, query, genreName, genreSlug)
    }

    private suspend fun browse(
        page: Int,
        query: String = "",
        genreName: String = "",
        genreSlug: String = "",
    ): MangasPage {
        // API first (sektedoujin.cc backend shape).
        val apiResult = runCatching {
            val builder = "$baseUrl/api/latest".toHttpUrl().newBuilder()
                .addQueryParameter("page", page.toString())
                .addQueryParameter("limit", "30")
            if (query.isNotBlank()) builder.addQueryParameter("q", query)
            if (genreName.isNotBlank()) builder.addQueryParameter("genre", genreName)
            val json = apiGet(builder.build().toString())
            val items = json.optJSONArray("items") ?: JSONArray()
            val mangas = (0 until items.length()).mapNotNull { parseApiManga(items.optJSONObject(it)) }
            if (mangas.isEmpty()) throw IOException("empty api")
            MangasPage(mangas, page < json.optInt("totalPages", page))
        }.getOrNull()
        if (apiResult != null) return apiResult

        // HTML fallback: /manga?categorie=<genre>&page=<n> (search via ?s=).
        val builder = "$baseUrl/manga".toHttpUrl().newBuilder()
        if (genreSlug.isNotBlank()) builder.addQueryParameter("categorie", genreSlug)
        if (query.isNotBlank()) builder.addQueryParameter("s", query)
        if (page > 1) builder.addQueryParameter("page", page.toString())
        val url = builder.build().toString()
        val doc = fetchDocument(url)
        val mangas = parseCards(doc)
        if (mangas.isEmpty()) throw IOException("Tidak ada hasil / no results — $url")
        return MangasPage(mangas, doc.selectFirst("a[href*=page=${page + 1}]") != null)
    }

    private fun parseApiManga(item: JSONObject?): SManga? {
        if (item == null) return null
        val slug = item.optText("slug").orEmpty()
        val title = item.optText("title").orEmpty()
        if (slug.isBlank() || title.isBlank()) return null
        return SManga.create().also { created ->
            created.url = "/manga/$slug"
            created.title = title
            created.thumbnail_url = absolute(item.optText("cover_image").orEmpty())
            created.author = item.optText("author").orEmpty().ifBlank { null }
            created.genre = listOf(item.optText("genres").orEmpty(), item.optText("type").orEmpty())
                .filter { it.isNotBlank() }.joinToString().ifBlank { null }
            created.status = parseStatus(item.optText("status").orEmpty())
        }
    }

    private fun parseCards(doc: Document): List<SManga> {
        val byUrl = linkedMapOf<String, SManga>()
        doc.select("a[href*=/manga/]").forEach { link ->
            val path = pathOf(link.absUrl("href"))
            if (!DETAIL_REGEX.matches(path)) return@forEach
            val img = link.selectFirst("img")
            val title = listOf(
                link.attr("title"),
                img?.attr("alt") ?: "",
                link.selectFirst("h1, h2, h3, h4, h5")?.text() ?: "",
            ).firstOrNull { it.isNotBlank() }?.trim() ?: return@forEach
            if (path !in byUrl) {
                byUrl[path] = SManga.create().also { created ->
                    created.url = path
                    created.title = title
                    created.thumbnail_url = img?.let {
                        it.absUrl("data-src").ifBlank { it.absUrl("src") }
                    }?.ifBlank { null }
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
        val slug = manga.url.trimEnd('/').substringAfterLast('/')
        val apiSeries = runCatching {
            apiGet("$baseUrl/api/series/$slug")
        }.getOrNull()?.optJSONObject("series")
        if (apiSeries != null) {
            val details = if (fetchDetails) {
                (parseApiManga(apiSeries) ?: manga).apply {
                    description = apiSeries.optText("synopsis").orEmpty().ifBlank { null }
                    artist = apiSeries.optText("artist").orEmpty().ifBlank { null }
                    initialized = true
                }
            } else {
                manga
            }
            val chapterList = if (fetchChapters) {
                val array = runCatching { apiGet("$baseUrl/api/series/$slug") }
                    .getOrNull()?.optJSONArray("chapters") ?: JSONArray()
                (0 until array.length()).mapNotNull { i ->
                    val ch = array.optJSONObject(i) ?: return@mapNotNull null
                    val number = ch.optText("chapter_number").orEmpty()
                    if (number.isBlank()) return@mapNotNull null
                    SChapter.create().also { created ->
                        created.url = "/manga/$slug/chapter-$number"
                        created.name = ch.optText("title").orEmpty().ifBlank { "Chapter $number" }
                        created.chapter_number = number.toFloatOrNull() ?: -1f
                        created.date_upload = parseIsoDate(ch.optText("published_at").orEmpty())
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

        val doc = fetchDocument(baseUrl + manga.url)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = doc.selectFirst("h1")?.text()?.trim()?.ifBlank { null } ?: manga.title
                created.thumbnail_url = doc.selectFirst("meta[property=og:image]")?.attr("content")
                    ?.ifBlank { null } ?: manga.thumbnail_url
                created.description = doc.select("p").map { it.text().trim() }
                    .filter { it.length > 40 }.maxByOrNull { it.length }
                created.genre = doc.select("a[href*=categorie=], a[href*=genre]").map { it.text().trim() }
                    .filter { it.isNotBlank() }.distinct().joinToString().ifBlank { null }
                created.status = SManga.UNKNOWN
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select("a[href*=chapter]").mapNotNull { link ->
                val path = pathOf(link.absUrl("href"))
                if (!path.contains(slug)) return@mapNotNull null
                val match = CHAPTER_REGEX.find(path) ?: return@mapNotNull null
                SChapter.create().also { created ->
                    created.url = path
                    created.name = link.text().trim().ifBlank { "Chapter ${match.groupValues[1]}" }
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
        // API: /manga/{slug}/chapter-{n} -> /api/read/{slug}/{n}
        val slug = chapter.url.trim('/').split("/").getOrNull(1) ?: ""
        val number = CHAPTER_REGEX.find(chapter.url)?.groupValues?.get(1) ?: ""
        if (slug.isNotBlank() && number.isNotBlank()) {
            val images = runCatching {
                val json = apiGet("$baseUrl/api/read/$slug/$number")
                val array = json.optJSONObject("chapter")?.optJSONArray("images") ?: JSONArray()
                (0 until array.length()).mapNotNull { absolute(array.optText(it).orEmpty()) }
            }.getOrDefault(emptyList())
            if (images.isNotEmpty()) {
                return images.mapIndexed { index, imageUrl ->
                    Page(index, getChapterUrl(chapter), imageUrl)
                }
            }
        }
        val url = baseUrl + chapter.url
        val doc = fetchDocument(url)
        val images = doc.select("img").mapNotNull { img ->
            img.absUrl("data-src").ifBlank { img.absUrl("src") }.ifBlank { null }
        }.filter {
            !it.contains("logo", ignoreCase = true) &&
                !it.contains("cover", ignoreCase = true) &&
                !it.endsWith(".svg", ignoreCase = true)
        }.distinct()
        if (images.isEmpty()) throw IOException("Tidak ada halaman gambar / no page images — $url")
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun parseStatus(text: String): Int = when {
        text.contains("ongoing", true) -> SManga.ONGOING
        text.contains("complete", true) || text.contains("tamat", true) -> SManga.COMPLETED
        text.contains("hiatus", true) -> SManga.ON_HIATUS
        else -> SManga.UNKNOWN
    }

    private fun absolute(path: String): String? = when {
        path.isBlank() -> null
        path.startsWith("http") -> path
        path.startsWith("/") -> baseUrl + path
        else -> "$baseUrl/$path"
    }

    private suspend fun fetchString(url: String): String = try {
        client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    private suspend fun fetchDocument(url: String): Document = Jsoup.parse(fetchString(url), url)

    private suspend fun apiGet(url: String): JSONObject = try {
        JSONObject(fetchString(url))
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("Respons bukan JSON / non-JSON response — $url", e)
    }

    private fun pathOf(href: String): String = runCatching {
        href.toHttpUrl().encodedPath
    }.getOrDefault(href.trim().removePrefix(baseUrl))

    private fun parseIsoDate(text: String): Long {
        if (text.isBlank()) return 0L
        val formats = listOf("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'", "yyyy-MM-dd")
        for (pattern in formats) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.ROOT).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }.parse(text)?.time
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return 0L
    }

    companion object {
        private val DETAIL_REGEX = Regex("^/manga/[^/]+/?$")
        private val CHAPTER_REGEX = Regex("chapter[-/]([0-9]+(?:\\.[0-9]+)?)")

        // Genre selector on the indexed /manga page (crawl 27 Dec 2026).
        private val GENRES = listOf(
            "Action" to "action", "Adventure" to "adventure", "Comedy" to "comedy",
            "Crime" to "crime", "Drama" to "drama", "Fantasy" to "fantasy",
            "Gender Bender" to "gender-bender", "Harem" to "harem",
            "Historical" to "historical", "Horror" to "horror", "Isekai" to "isekai",
            "Martial Arts" to "martial-arts", "Mecha" to "mecha", "Romance" to "romance",
            "School Life" to "school-life", "Sci-Fi" to "sci-fi", "Seinen" to "seinen",
            "Shounen" to "shounen", "Slice of Life" to "slice-of-life",
            "Tragedy" to "tragedy",
        )
    }
}
