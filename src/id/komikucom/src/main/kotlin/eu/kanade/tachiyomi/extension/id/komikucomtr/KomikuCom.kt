package eu.kanade.tachiyomi.extension.id.komikucomtr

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

/**
 * Komiku.com (01.komiku.asia): Next.js site with public JSON API,
 * live-tested 27 Dec 2026:
 *  - Latest/genre: GET /api/v2/comics?page&limit&genres= -> {items,totalPages}
 *  - Popular: GET /api/v2/comics/popular?period=Harian -> [item]
 *  - Search: GET /api/v2/comics/search?q= -> [item]
 *  - Detail: GET /api/v2/comics/{slug}; chapters need numeric id:
 *    GET /api/v2/comics/{id}/chapters -> [{n,title,releasedAt,id}]
 *  - Reader: GET /api/v2/comics/{comicId}/chapters/id/{chapterId}
 *    -> {pages:[{index,url}]}. Site routes /manga/{slug},
 *    /read/id/{slug}/ch{n}-{chapterId}.
 * versionId = 2. Own extension + site logo icon (/icons/komiku-icon-192.png).
 */
class KomikuCom : HttpSource() {
    init { HostLock.verify() }

    override val name = "Komiku.com"
    override val baseUrl = "https://01.komiku.asia"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept", "application/json")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    // Genre checklist multi (31 Dec 2026): API genres=A,B koma
    // = AND terbukti 3927/2118 -> 537.
    private class GenreCheck(name: String) : Filter.CheckBox(name)

    private class GenreGroup : Filter.Group<GenreCheck>(
        "Genre",
        GENRES.drop(1).map { GenreCheck(it) },
    ) {
        val value: String
            get() = state.filter { it.state }
                .joinToString(",") { it.name }
    }

    // Sort/status/type proven live 29 Dec 2026 on /api/v2/comics
    // (sort=popular|rating|az|newest, status=Ongoing|Completed|Hiatus,
    // type=Manga|Manhwa|Manhua; totals differ per value).
    private class SortFilter : Filter.Select<String>(
        "Urutan", arrayOf("Default", "Populer", "Rating", "A-Z", "Terbaru"),
    ) {
        val value: String get() = arrayOf("", "popular", "rating", "az", "newest")[state]
    }

    private class StatusFilter : Filter.Select<String>(
        "Status", arrayOf("Semua", "Ongoing", "Completed", "Hiatus"),
    ) {
        val value: String get() = arrayOf("", "Ongoing", "Completed", "Hiatus")[state]
    }

    private class TypeFilter : Filter.Select<String>(
        "Tipe", arrayOf("Semua", "Manga", "Manhwa", "Manhua"),
    ) {
        val value: String get() = arrayOf("", "Manga", "Manhwa", "Manhua")[state]
    }

    override fun getFilterList(): FilterList =
        FilterList(SortFilter(), StatusFilter(), TypeFilter(), GenreGroup())

    override suspend fun getPopularManga(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val array = apiGetArray("$baseUrl/api/v2/comics/popular?period=Harian")
        val mangas = parseItems(array)
        if (mangas.isEmpty()) throw IOException("Tidak ada komik ditemukan / no manga found — $name")
        return MangasPage(mangas, false)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage = browse(page, "")

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        var genre = ""
        var sort = ""
        var status = ""
        var type = ""
        filters.forEach {
            when (it) {
                is GenreGroup -> genre = it.value
                is SortFilter -> sort = it.value
                is StatusFilter -> status = it.value
                is TypeFilter -> type = it.value
                else -> Unit
            }
        }
        val filtered = genre.isNotBlank() || sort.isNotBlank() ||
            status.isNotBlank() || type.isNotBlank()
        if (query.isNotBlank() && filtered) {
            val result = browse(page, genre, sort, status, type)
            return MangasPage(
                result.mangas.filter {
                    it.title.contains(query.trim(), true)
                },
                result.hasNextPage,
            )
        }
        if (query.isNotBlank() && !filtered) {
            if (page > 1) return MangasPage(emptyList(), false)
            val url = "$baseUrl/api/v2/comics/search".toHttpUrl().newBuilder()
                .addQueryParameter("q", query).build().toString()
            val mangas = parseItems(apiGetArray(url))
            // Empty search is a result, not an error.
            return MangasPage(mangas, false)
        }
        return browse(page, genre, sort, status, type)
    }

    private suspend fun browse(
        page: Int,
        genre: String,
        sort: String = "",
        status: String = "",
        type: String = "",
    ): MangasPage {
        val builder = "$baseUrl/api/v2/comics".toHttpUrl().newBuilder()
            .addQueryParameter("page", page.toString())
            .addQueryParameter("limit", "30")
        if (genre.isNotBlank()) builder.addQueryParameter("genres", genre)
        if (sort.isNotBlank()) builder.addQueryParameter("sort", sort)
        if (status.isNotBlank()) builder.addQueryParameter("status", status)
        if (type.isNotBlank()) builder.addQueryParameter("type", type)
        val json = apiGet(builder.build().toString())
        val mangas = parseItems(json.optJSONArray("items") ?: JSONArray())
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Tidak ada komik ditemukan / no manga found — $name")
        }
        val totalPages = json.optInt("totalPages", page)
        return MangasPage(mangas, page < totalPages)
    }

    private fun parseItems(array: JSONArray): List<SManga> =
        (0 until array.length()).mapNotNull { i ->
            array.optJSONObject(i)?.let { parseManga(it) }
        }

    private fun parseManga(item: JSONObject): SManga? {
        val slug = item.optText("slug").orEmpty()
        val title = item.optText("title").orEmpty()
        if (slug.isBlank() || title.isBlank()) return null
        return SManga.create().apply {
            url = "/manga/$slug"
            this.title = title
            thumbnail_url = item.optText("coverUrl").orEmpty().ifBlank { null }
            author = item.optText("author").orEmpty().ifBlank { null }
            artist = item.optText("artist").orEmpty().ifBlank { null }
            genre = jsonArrayStrings(item.optJSONArray("genres"))
                .joinToString().ifBlank { null }
            status = parseStatus(item.optText("status").orEmpty())
        }
    }

    private fun parseStatus(text: String): Int = when {
        text.contains("ongoing", true) -> SManga.ONGOING
        text.contains("completed", true) || text.contains("complete", true) -> SManga.COMPLETED
        text.contains("hiatus", true) -> SManga.ON_HIATUS
        text.contains("cancel", true) || text.contains("dropped", true) -> SManga.CANCELLED
        else -> SManga.UNKNOWN
    }

    private fun jsonArrayStrings(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { array.optText(it).orEmpty().ifBlank { null } }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val slug = manga.url.trimEnd('/').substringAfterLast('/')
        val data = apiGet("$baseUrl/api/v2/comics/$slug")
        val comicId = data.optLong("id", -1L)
        val details = if (fetchDetails) {
            SManga.create().apply {
                url = manga.url
                title = data.optText("title").orEmpty().ifBlank { manga.title }
                thumbnail_url = data.optText("coverUrl").orEmpty().ifBlank { null }
                    ?: manga.thumbnail_url
                author = data.optText("author").orEmpty().ifBlank { null }
                artist = data.optText("artist").orEmpty().ifBlank { null }
                description = listOfNotNull(
                    data.optText("synopsis").orEmpty().ifBlank { null },
                    data.optText("alt").orEmpty().ifBlank { null }
                        ?.let { "Judul alternatif: $it" },
                ).joinToString("\n\n").ifBlank { null }
                genre = (jsonArrayStrings(data.optJSONArray("genres")) +
                    listOfNotNull(data.optText("type").orEmpty().ifBlank { null }))
                    .joinToString().ifBlank { null }
                status = parseStatus(data.optText("status").orEmpty())
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            if (comicId < 0) throw IOException("ID komik tidak ditemukan — ${manga.url}")
            val array = apiGetArray("$baseUrl/api/v2/comics/$comicId/chapters")
            (0 until array.length()).mapNotNull { i ->
                val ch = array.optJSONObject(i) ?: return@mapNotNull null
                val chapterId = ch.optLong("id", -1L)
                if (chapterId < 0) return@mapNotNull null
                val number = ch.optDouble("n", -1.0).toFloat()
                SChapter.create().apply {
                    url = "/read/id/$slug/ch${trimNumber(number)}-$chapterId"
                    name = ch.optText("title").orEmpty().ifBlank { "Chapter ${trimNumber(number)}" }
                    chapter_number = number
                    date_upload = ch.optLong("releasedAt", 0L)
                        .let { if (it in 1..9_999_999_999L) it * 1000L else it }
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

    private fun trimNumber(n: Float): String =
        if (n % 1f == 0f) n.toInt().toString() else n.toString()

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        // /read/id/{slug}/ch{n}-{chapterId}
        val parts = chapter.url.trim('/').split("/")
        if (parts.size < 4) throw IOException("URL chapter tidak dikenal — ${chapter.url}")
        val slug = parts[2]
        val chapterId = parts[3].substringAfterLast('-')
        val detail = apiGet("$baseUrl/api/v2/comics/$slug")
        val comicId = detail.optLong("id", -1L)
        if (comicId < 0) throw IOException("ID komik tidak ditemukan — ${chapter.url}")
        val data = apiGet("$baseUrl/api/v2/comics/$comicId/chapters/id/$chapterId")
        val pages = data.optJSONArray("pages") ?: JSONArray()
        val urls = (0 until pages.length()).mapNotNull { i ->
            pages.optJSONObject(i)?.optText("url").orEmpty()?.ifBlank { null }
        }
        if (urls.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        return urls.mapIndexed { index, imageUrl ->
            Page(index, getChapterUrl(chapter), imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun apiGet(url: String): JSONObject {
        val body = fetchBody(url)
        return try {
            JSONObject(body)
        } catch (e: Exception) {
            throw IOException("Respons bukan JSON / non-JSON response — $url", e)
        }
    }

    private suspend fun apiGetArray(url: String): JSONArray {
        val body = fetchBody(url)
        return try {
            JSONArray(body)
        } catch (e: Exception) {
            throw IOException("Respons bukan JSON array — $url", e)
        }
    }

    private suspend fun fetchBody(url: String): String = try {
        client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private val GENRES = arrayOf(
            "Semua", "Action", "Adult", "Adventure", "Comedy", "Cooking",
            "Drama", "Ecchi", "Fantasy", "Game", "Gender Bender", "Gore",
            "Harem", "Historical", "Horror", "Isekai", "Josei", "Magic",
            "Martial Arts", "Mature", "Mecha", "Military", "Murim", "Mystery",
            "One-Shot", "Psychological", "Regression", "Reincarnation",
            "Romance", "School Life", "Sci-Fi", "Seinen", "Shoujo", "Shounen",
            "Slice of Life", "Sports", "Supernatural", "Thriller", "Tragedy",
            "Vampire", "Webtoons", "Wuxia", "Yaoi", "Yuri",
        )
    }
}
