package eu.kanade.tachiyomi.extension.id.shinigamitr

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
 * Shinigami (s1.shinigami.mx, 301 -> s2.shinigami.mx): public JSON
 * API, live-tested 27 Dec 2026:
 *  - Browse/search: GET api.shinigami.io/v1/manga/list
 *    ?offset&sort=latest&q&genre=<slug> (12 per page, meta.has_next;
 *    no sort = popular/rank order, genre filter verified)
 *  - Detail: GET /v1/manga/detail/{manga_id} (taxonomy Genre/Author)
 *  - Chapters: GET /v1/chapter/{manga_id}/list with cursor pagination
 *    (meta.next_cursor, followed until has_next is false)
 *  - Reader: GET /v1/chapter/detail/{chapter_id}
 *    -> base_url + chapter.path + chapter.data[] file names
 * Site route: /series/{manga_id}. Own extension + site favicon icon
 * (shinigami.to/favicon.ico 32x32).
 */
class Shinigami : HttpSource() {
    init { HostLock.verify() }

    override val name = "Shinigami"
    override val baseUrl = "https://s2.shinigami.mx"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    private val apiUrl = "https://api.shinigami.io/v1"

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "https://s1.shinigami.mx/")
        .set("Accept", "application/json")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    private class GenreFilter(name: String, val slug: String) : Filter.TriState(name)
    private class GenreGroup(genres: List<Pair<String, String>>) :
        Filter.Group<GenreFilter>("Genre", genres.map { GenreFilter(it.first, it.second) })

    private class SortFilter : Filter.Select<String>(
        "Sort", arrayOf("Populer", "Terbaru", "Rating"),
    ) { val value: String get() = arrayOf("", "latest", "rating")[state] }

    private class StatusFilter : Filter.Select<String>(
        "Status", arrayOf("Semua", "Ongoing", "Completed", "Hiatus"),
    ) {
        val value: Int get() = arrayOf(-1, SManga.ONGOING, SManga.COMPLETED, SManga.ON_HIATUS)[state]
    }

    private class TypeFilter : Filter.Select<String>(
        "Tipe", arrayOf("Semua", "Manga", "Manhwa", "Manhua"),
    ) { val value: String get() = arrayOf("", "manga", "manhwa", "manhua")[state] }

    // Filter lengkap 29 Dec 2026: sort Populer/Terbaru/Rating +
    // tipe format= server-side (verified live), status client-side
    // (API ignores status param, verified), genre checkbox.
    override fun getFilterList(): FilterList =
        FilterList(SortFilter(), StatusFilter(), TypeFilter(), GenreGroup(GENRES))

    override suspend fun getPopularManga(page: Int): MangasPage = browse(page, sort = "")
    override suspend fun getLatestUpdates(page: Int): MangasPage = browse(page, sort = "latest")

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
        val sort = filters.filterIsInstance<SortFilter>().firstOrNull()?.value ?: "latest"
        val status = filters.filterIsInstance<StatusFilter>().firstOrNull()?.value ?: -1
        val format = filters.filterIsInstance<TypeFilter>().firstOrNull()?.value.orEmpty()
        val result = browse(page, sort = sort, query = query, genre = genre, format = format)
        val extra = included.drop(1)
        val filtered = result.mangas.filter { manga ->
            val genres = manga.genre.orEmpty().split(",")
                .map { it.trim().lowercase(Locale.ROOT).replace(' ', '-') }
            (extra.isEmpty() || genres.containsAll(extra)) &&
                genres.none { it.replace('-', ' ') in excluded } &&
                (status < 0 || manga.status == status)
        }
        return MangasPage(filtered, result.hasNextPage)
    }

    private suspend fun browse(
        page: Int,
        sort: String,
        query: String = "",
        genre: String = "",
        format: String = "",
    ): MangasPage {
        val builder = "$apiUrl/manga/list".toHttpUrl().newBuilder()
            .addQueryParameter("offset", ((page - 1) * PAGE_SIZE).toString())
        if (sort.isNotBlank()) builder.addQueryParameter("sort", sort)
        if (query.isNotBlank()) builder.addQueryParameter("q", query)
        if (genre.isNotBlank()) builder.addQueryParameter("genre", genre)
        if (format.isNotBlank()) builder.addQueryParameter("format", format)
        val json = apiGet(builder.build().toString())
        val data = json.optJSONArray("data") ?: JSONArray()
        val mangas = (0 until data.length()).mapNotNull { parseManga(data.optJSONObject(it)) }
            .distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && query.isBlank() && genre.isBlank()) {
            throw IOException("Tidak ada hasil / no results — $query")
        }
        val hasNext = json.optJSONObject("meta")?.optBoolean("has_next") ?: false
        return MangasPage(mangas, mangas.isNotEmpty() && hasNext)
    }

    private fun taxonomyNames(item: JSONObject, type: String): List<String> {
        val array = item.optJSONObject("taxonomy")?.optJSONArray(type) ?: return emptyList()
        return (0 until array.length()).mapNotNull {
            array.optJSONObject(it)?.optText("name").orEmpty()?.ifBlank { null }
        }
    }

    private fun parseManga(item: JSONObject?): SManga? {
        if (item == null) return null
        val id = item.optText("manga_id").orEmpty()
        val title = item.optText("title").orEmpty()
        if (id.isBlank() || title.isBlank()) return null
        return SManga.create().also { created ->
            created.url = "/series/$id"
            created.title = title
            created.thumbnail_url = item.optText("cover_portrait_url").orEmpty()
                .ifBlank { item.optText("cover_image_url").orEmpty() }.ifBlank { null }
            created.author = taxonomyNames(item, "Author").joinToString().ifBlank { null }
            created.artist = taxonomyNames(item, "Artist").joinToString().ifBlank { null }
            created.genre = taxonomyNames(item, "Genre")
                .joinToString().ifBlank { null }
            created.status = when (item.optInt("status", -1)) {
                1 -> SManga.ONGOING
                2 -> SManga.COMPLETED
                3 -> SManga.ON_HIATUS
                else -> SManga.UNKNOWN
            }
        }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val id = manga.url.trimEnd('/').substringAfterLast('/')
        val details = if (fetchDetails) {
            val data = apiGet("$apiUrl/manga/detail/$id").optJSONObject("data")
                ?: throw IOException("Detail tidak ditemukan / not found — ${manga.url}")
            (parseManga(data) ?: manga).apply {
                description = listOfNotNull(
                    data.optText("description").orEmpty().ifBlank { null },
                    data.optText("alternative_title").orEmpty().ifBlank { null }
                        ?.let { "Judul alternatif: $it" },
                ).joinToString("\n\n").ifBlank { null }
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val all = mutableListOf<SChapter>()
            var cursor: String? = null
            var guard = 0
            while (guard < 200) {
                guard++
                val builder = "$apiUrl/chapter/$id/list".toHttpUrl().newBuilder()
                if (!cursor.isNullOrBlank()) builder.addQueryParameter("cursor", cursor)
                val json = apiGet(builder.build().toString())
                val data = json.optJSONArray("data") ?: JSONArray()
                for (i in 0 until data.length()) {
                    val ch = data.optJSONObject(i) ?: continue
                    val chapterId = ch.optText("chapter_id").orEmpty()
                    if (chapterId.isBlank()) continue
                    val number = ch.optText("chapter_number").orEmpty()
                    all += SChapter.create().also { created ->
                        created.url = "/chapter/$chapterId"
                        created.name = ch.optText("chapter_title").orEmpty().ifBlank { "Chapter $number" }
                        created.chapter_number = number.toFloatOrNull() ?: -1f
                        created.date_upload = parseIsoDate(ch.optText("release_date").orEmpty())
                    }
                }
                val meta = json.optJSONObject("meta")
                cursor = meta?.optText("next_cursor").orEmpty()?.ifBlank { null }
                if (meta?.optBoolean("has_next") != true || cursor == null) break
            }
            all.distinctBy { it.url }.sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter ditemukan / no chapters — ${manga.url}")
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val chapterId = chapter.url.trimEnd('/').substringAfterLast('/')
        val data = apiGet("$apiUrl/chapter/detail/$chapterId").optJSONObject("data")
            ?: throw IOException("Chapter tidak ditemukan / not found — ${chapter.url}")
        val base = data.optText("base_url").orEmpty().trimEnd('/')
        val chapterObj = data.optJSONObject("chapter")
            ?: throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        val path = chapterObj.optText("path").orEmpty()
        val files = chapterObj.optJSONArray("data") ?: JSONArray()
        val images = (0 until files.length()).mapNotNull { i ->
            val file = files.optText(i).orEmpty()
            if (file.isBlank()) null else base + path + file
        }
        if (images.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, getChapterUrl(chapter), imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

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
        private const val PAGE_SIZE = 12

        // Common genres from GET /v1/taxonomy/list?type=genre (27 Dec 2026).
        private val GENRES = listOf(
            "Action" to "action", "Adult" to "adult", "Adventure" to "adventure",
            "Comedy" to "comedy", "Drama" to "drama", "Ecchi" to "ecchi",
            "Fantasy" to "fantasy", "Harem" to "harem", "Historical" to "historical",
            "Horror" to "horror", "Isekai" to "isekai", "Josei" to "josei",
            "Martial Arts" to "martial-arts", "Mature" to "mature", "Mecha" to "mecha",
            "Murim" to "murim", "Mystery" to "mystery", "Psychological" to "psychological",
            "Romance" to "romance", "School Life" to "school-life", "Sci-Fi" to "sci-fi",
            "Seinen" to "seinen", "Shoujo" to "shoujo", "Shounen" to "shounen",
            "Slice of Life" to "slice-of-life", "Sports" to "sports",
            "Supernatural" to "supernatural", "Thriller" to "thriller",
            "Tragedy" to "tragedy", "Wuxia" to "wuxia",
        )
    }
}
