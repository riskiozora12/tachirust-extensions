package eu.kanade.tachiyomi.extension.id.roseveiltr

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
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Roseveil (roseveil.my.id): anime/comic/novel site with a public JSON
 * API, live-tested 27 Dec 2026 (comic catalogue only here):
 *  - Browse/search: GET api.roseveil.my.id/api/search
 *    ?sort=popular|latest&limit&page&type=COMIC&q&genre
 *    -> {data:[{title,slug,poster_image_url,...}],total_pages}
 *  - Detail+chapters: GET /api/series/comic/{slug}
 *    -> {title,synopsis,genres:[{name}],units:[{slug,number,title}]}
 *  - Reader: GET /api/series/comic/{slug}/chapter/{chapterSlug}
 *    -> chapter.pages:[{page_number,image_url}] (signed R2 URLs,
 *    fetched fresh on every read)
 * Site routes: /comic/{slug}, /comic/{slug}/chapter/{chapterSlug}.
 * Own extension + site favicon icon (28x28, upscaled).
 */
class Roseveil : HttpSource() {
    init { HostLock.verify() }

    override val name = "Roseveil"
    override val baseUrl = "https://roseveil.my.id"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    private val apiUrl = "https://api.roseveil.my.id/api"

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept", "application/json")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    private class GenreFilter(name: String, val slug: String) : Filter.TriState(name)
    private class GenreGroup(genres: List<Pair<String, String>>) :
        Filter.Group<GenreFilter>("Genre", genres.map { GenreFilter(it.first, it.second) })

    override fun getFilterList(): FilterList = FilterList(GenreGroup(GENRES))

    override suspend fun getPopularManga(page: Int): MangasPage = browse(page, "popular")
    override suspend fun getLatestUpdates(page: Int): MangasPage = browse(page, "latest")

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val included = mutableListOf<String>()
        val excluded = mutableSetOf<String>()
        filters.forEach { filter ->
            if (filter is GenreGroup) {
                filter.state.forEach { g ->
                    when (g.state) {
                        Filter.TriState.STATE_INCLUDE -> included += g.slug
                        Filter.TriState.STATE_EXCLUDE ->
                            excluded += g.name.lowercase(Locale.ROOT)
                    }
                }
            }
        }
        val genre = included.firstOrNull().orEmpty()
        val result = browse(page, "latest", query, genre)
        val extra = included.drop(1)
        val filtered = result.mangas.filter { manga ->
            val genres = manga.genre.orEmpty().split(",")
                .map { it.trim().lowercase(Locale.ROOT).replace(' ', '-') }
            (extra.isEmpty() || genres.containsAll(extra)) &&
                genres.none { it.replace('-', ' ') in excluded }
        }
        return MangasPage(filtered, result.hasNextPage)
    }

    private suspend fun browse(
        page: Int,
        sort: String,
        query: String = "",
        genre: String = "",
    ): MangasPage {
        val builder = "$apiUrl/search".toHttpUrl().newBuilder()
            .addQueryParameter("sort", sort)
            .addQueryParameter("limit", "24")
            .addQueryParameter("page", page.toString())
            .addQueryParameter("type", "COMIC")
        if (query.isNotBlank()) builder.addQueryParameter("q", query)
        if (genre.isNotBlank()) builder.addQueryParameter("genre", genre)
        val json = apiGet(builder.build().toString())
        val data = json.optJSONArray("data") ?: JSONArray()
        val mangas = (0 until data.length()).mapNotNull { parseManga(data.optJSONObject(it)) }
            .distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && query.isBlank() && genre.isBlank()) {
            throw IOException("Tidak ada hasil / no results — $query")
        }
        return MangasPage(mangas, mangas.isNotEmpty() && page < json.optInt("total_pages", page))
    }

    private fun parseManga(item: JSONObject?): SManga? {
        if (item == null) return null
        val slug = item.optText("slug").orEmpty()
        val title = item.optText("title").orEmpty()
        if (slug.isBlank() || title.isBlank()) return null
        return SManga.create().also { created ->
            created.url = "/comic/$slug"
            created.title = title
            created.thumbnail_url = absolute(
                item.optText("poster_image_url").orEmpty().ifBlank { item.optText("banner_image_url").orEmpty() },
            )
            created.author = item.optText("author_name").orEmpty().ifBlank { null }
            created.artist = item.optText("artist_name").orEmpty().ifBlank { null }
            created.genre = item.optText("primary_genre").orEmpty()
                .ifBlank { null }
            created.status = parseStatus(
                item.optText("comic_status").orEmpty().ifBlank { item.optText("series_status").orEmpty() },
            )
        }
    }

    private fun parseStatus(text: String): Int = when {
        text.contains("ongoing", true) -> SManga.ONGOING
        text.contains("belum tamat", true) -> SManga.ONGOING
        text.contains("complete", true) || text.contains("tamat", true) -> SManga.COMPLETED
        text.contains("hiatus", true) -> SManga.ON_HIATUS
        text.contains("cancel", true) || text.contains("dropped", true) -> SManga.CANCELLED
        else -> SManga.UNKNOWN
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val slug = manga.url.trimEnd('/').substringAfterLast('/')
        val series = apiGet("$apiUrl/series/comic/$slug")
        if (series.optText("slug").orEmpty().isBlank()) {
            throw IOException("Detail tidak ditemukan / not found — ${manga.url}")
        }
        val details = if (fetchDetails) {
            (parseManga(series) ?: manga).apply {
                description = series.optText("synopsis").orEmpty().ifBlank { null }
                val genres = series.optJSONArray("genres")
                if (genres != null) {
                    genre = (0 until genres.length()).mapNotNull {
                        genres.optJSONObject(it)?.optText("name").orEmpty()?.ifBlank { null }
                    }.joinToString().ifBlank { genre }
                }
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val units = series.optJSONArray("units") ?: JSONArray()
            (0 until units.length()).mapNotNull { i ->
                val unit = units.optJSONObject(i) ?: return@mapNotNull null
                if (unit.optBoolean("is_locked")) return@mapNotNull null
                val chapterSlug = unit.optText("slug").orEmpty()
                if (chapterSlug.isBlank()) return@mapNotNull null
                val number = unit.optText("number").orEmpty()
                SChapter.create().also { created ->
                    created.url = "/comic/$slug/chapter/$chapterSlug"
                    created.name = unit.optText("title").orEmpty().ifBlank { "Chapter $number" }
                    created.chapter_number = number.toFloatOrNull() ?: -1f
                    created.date_upload = parseIsoDate(unit.optText("created_at").orEmpty())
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
        // /comic/{slug}/chapter/{chapterSlug}
        val parts = chapter.url.trim('/').split("/")
        if (parts.size < 4) throw IOException("URL chapter tidak dikenal — ${chapter.url}")
        val json = apiGet("$apiUrl/series/comic/${parts[1]}/chapter/${parts[3]}")
        val pages = json.optJSONObject("chapter")?.optJSONArray("pages") ?: JSONArray()
        val images = (0 until pages.length()).mapNotNull { i ->
            val page = pages.optJSONObject(i) ?: return@mapNotNull null
            val imageUrl = page.optText("image_url").orEmpty().ifBlank { null } ?: return@mapNotNull null
            page.optInt("page_number", i + 1) to imageUrl
        }.sortedBy { it.first }.map { it.second }
        if (images.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, getChapterUrl(chapter), imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun absolute(path: String): String? = when {
        path.isBlank() -> null
        path.startsWith("http") -> path
        path.startsWith("/") -> "https://api.roseveil.my.id$path"
        else -> "$apiUrl/$path"
    }

    private suspend fun apiGet(url: String): JSONObject {
        val body = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        return try {
            JSONObject(body)
        } catch (e: Exception) {
            throw IOException("Respons bukan JSON / non-JSON response — $url", e)
        }
    }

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
        // Common genres from GET /api/genres (live 27 Dec 2026).
        private val GENRES = listOf(
            "Action" to "action", "Adult" to "adult", "Adventure" to "adventure",
            "Comedy" to "comedy", "Drama" to "drama", "Ecchi" to "ecchi",
            "Fantasy" to "fantasy", "Harem" to "harem", "Historical" to "historical",
            "Horror" to "horror", "Isekai" to "isekai", "Josei" to "josei",
            "Martial Arts" to "martial-arts", "Mature" to "mature", "Mecha" to "mecha",
            "Mystery" to "mystery", "Psychological" to "psychological",
            "Romance" to "romance", "School Life" to "school-life", "Sci-Fi" to "sci-fi",
            "Seinen" to "seinen", "Shoujo" to "shoujo", "Shounen" to "shounen",
            "Slice of Life" to "slice-of-life", "Smut" to "smut", "Sports" to "sports",
            "Supernatural" to "supernatural", "Thriller" to "thriller",
            "Tragedy" to "tragedy", "Yaoi" to "yaoi", "Yuri" to "yuri",
        )
    }
}
