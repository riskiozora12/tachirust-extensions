package eu.kanade.tachiyomi.extension.id.riztranslationtr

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
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Riztranslation (riztranslation.pages.dev): Indonesian fan-translation
 * SPA backed by a public JSON API, live-tested 27 Dec 2026:
 *  - List: GET book-management-express.vercel.app/api/books?page&limit
 *    -> {data:[{id,judul,cover,author,status,type,genres,chapters}]}
 *    (no server search/genre param, so search+genre filter client-side
 *    over the full catalogue, which is small)
 *  - Detail: GET /api/books/{id}; site route /detail/{id}
 *  - Reader: GET /api/chapters/{chapterId}?bookId={id}
 *    -> data.isigambar is a JSON string of image URLs; route
 *    /view/{bookId}/{chapterId}
 * Own extension + site icon (imgur favicon 1274x1263).
 */
class Riztranslation : HttpSource() {
    init { HostLock.verify() }

    override val name = "Riztranslation"
    override val baseUrl = "https://riztranslation.pages.dev"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    private val apiUrl = "https://book-management-express.vercel.app/api"

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept", "application/json")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")


    private class SortFilter : Filter.Select<String>("Urutan", SORT_NAMES) {
        val value: String get() = SORT_VALUES[state]
    }
    private class StatusFilter : Filter.Select<String>("Status", STATUS_NAMES) {
        val value: String get() = STATUS_VALUES[state]
    }
    private class TypeFilter : Filter.Select<String>("Tipe", TYPE_NAMES) {
        val value: String get() = TYPE_VALUES[state]
    }
    private class GenreFilter(name: String) : Filter.TriState(name)
    private class GenreGroup(genres: List<String>) :
        Filter.Group<GenreFilter>("Genre", genres.map { GenreFilter(it) })

    override fun getFilterList(): FilterList = FilterList(SortFilter(), StatusFilter(), TypeFilter(), GenreGroup(GENRES))

    override suspend fun getPopularManga(page: Int): MangasPage = browse(page)
    override suspend fun getLatestUpdates(page: Int): MangasPage = browse(page)

    private suspend fun browse(page: Int): MangasPage {
        val books = fetchBooks(page, PAGE_SIZE)
        if (books.isEmpty() && page == 1) throw IOException("Tidak ada hasil / no results — $apiUrl/books")
        return MangasPage(books.mapNotNull { parseBook(it) }, books.size >= PAGE_SIZE)
    }

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val included = mutableSetOf<String>()
        var sort = ""
        var status = ""
        var type = ""
        val excluded = mutableSetOf<String>()
        filters.forEach { filter ->
            if (filter is SortFilter) sort = filter.value
            if (filter is StatusFilter) status = filter.value
            if (filter is TypeFilter) type = filter.value
            if (filter is GenreGroup) {
                filter.state.forEach { g ->
                    when (g.state) {
                        Filter.TriState.STATE_INCLUDE -> included += g.name.lowercase(Locale.ROOT)
                        Filter.TriState.STATE_EXCLUDE -> excluded += g.name.lowercase(Locale.ROOT)
                    }
                }
            }
        }
        if (query.isBlank() && included.isEmpty() && excluded.isEmpty() &&
            status.isBlank() && type.isBlank() && sort.isBlank()) return browse(1)
        // P7-105: walk every API page, not only the first 200 books.
        val all = mutableListOf<JSONObject>()
        var apiPage = 1
        while (apiPage <= 50) {
            val batch = fetchBooks(apiPage, 200)
            if (batch.isEmpty()) break
            all += batch
            if (batch.size < 200) break
            apiPage++
        }
        val mangas = all.mapNotNull { book ->
            val title = book.optText("judul").orEmpty()
            val alt = book.optText("alt_judul").orEmpty()
            if (query.isNotBlank() &&
                !title.contains(query, true) && !alt.contains(query, true)
            ) {
                return@mapNotNull null
            }
            val genres = genreNames(book).map { it.lowercase(Locale.ROOT) }.toSet()
            if (status.isNotBlank() &&
                !book.optText("status").orEmpty().equals(status, true)) return@mapNotNull null
            if (type.isNotBlank() &&
                !book.optText("type").orEmpty().equals(type, true)) return@mapNotNull null
            if (included.isNotEmpty() && !genres.containsAll(included)) return@mapNotNull null
            if (excluded.isNotEmpty() && genres.any { it in excluded }) return@mapNotNull null
            parseBook(book)
        }
        // EXT17-05: empty search is a result, not an error
        val sorted = if (sort == "az") {
            mangas.sortedBy { it.title.lowercase(Locale.ROOT) }
        } else {
            mangas
        }
        return MangasPage(sorted, false)
    }

    private suspend fun fetchBooks(page: Int, limit: Int): List<JSONObject> {
        val json = apiGet("$apiUrl/books?page=$page&limit=$limit")
        val data = json.optJSONArray("data") ?: JSONArray()
        return (0 until data.length()).mapNotNull { data.optJSONObject(it) }
    }

    private fun genreNames(book: JSONObject): List<String> {
        val genres = book.optJSONArray("genres") ?: return emptyList()
        return (0 until genres.length()).mapNotNull {
            genres.optJSONObject(it)?.optText("nama").orEmpty()?.ifBlank { null }
        }
    }

    private fun parseBook(book: JSONObject): SManga? {
        val id = book.optInt("id", -1)
        val title = book.optText("judul").orEmpty()
        if (id < 0 || title.isBlank()) return null
        return SManga.create().also { created ->
            created.url = "/detail/$id"
            created.title = title
            created.thumbnail_url = book.optText("cover").orEmpty().ifBlank { null }
            created.author = book.optText("author").orEmpty().ifBlank { null }
            created.artist = book.optText("artist").orEmpty().ifBlank { null }
            created.genre = genreNames(book)
                .joinToString().ifBlank { null }
            created.status = parseStatus(book.optText("status").orEmpty())
        }
    }

    private fun parseStatus(text: String): Int = when {
        text.contains("ongoing", true) -> SManga.ONGOING
        text.contains("complete", true) || text.contains("tamat", true) -> SManga.COMPLETED
        text.contains("hiatus", true) -> SManga.ON_HIATUS
        else -> SManga.UNKNOWN
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val id = manga.url.trimEnd('/').substringAfterLast('/')
        val book = apiGet("$apiUrl/books/$id").optJSONObject("data")
            ?: throw IOException("Detail tidak ditemukan / not found — ${manga.url}")
        val details = if (fetchDetails) {
            (parseBook(book) ?: manga).apply {
                description = listOfNotNull(
                    book.optText("synopsis").orEmpty().ifBlank { null },
                    book.optText("alt_judul").orEmpty().ifBlank { null }
                        ?.let { "Judul alternatif: $it" },
                ).joinToString("\n\n").ifBlank { null }
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val array = book.optJSONArray("chapters") ?: JSONArray()
            (0 until array.length()).mapNotNull { i ->
                val ch = array.optJSONObject(i) ?: return@mapNotNull null
                val chapterId = ch.optInt("id", -1)
                if (chapterId < 0) return@mapNotNull null
                val number = ch.optDouble("chapter", -1.0)
                SChapter.create().also { created ->
                    created.url = "/view/$id/$chapterId"
                    created.name = ch.optText("nama").orEmpty().ifBlank {
                        "Chapter ${trimNumber(number)}"
                    }
                    created.chapter_number = number.toFloat()
                    created.date_upload = parseIsoDate(ch.optText("created_at").orEmpty())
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
        // /view/{bookId}/{chapterId}
        val parts = chapter.url.trim('/').split("/")
        if (parts.size < 3) throw IOException("URL chapter tidak dikenal — ${chapter.url}")
        val data = apiGet("$apiUrl/chapters/${parts[2]}?bookId=${parts[1]}")
            .optJSONObject("data")
            ?: throw IOException("Chapter tidak ditemukan / not found — ${chapter.url}")
        val raw = data.optText("isigambar").orEmpty()
        val images = runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { array.optText(it).orEmpty().ifBlank { null } }
        }.getOrDefault(emptyList())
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

    private fun trimNumber(number: Double): String =
        if (number % 1.0 == 0.0) number.toInt().toString() else number.toString()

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
        private const val PAGE_SIZE = 24

        // From GET /api/genres (live 27 Dec 2026).
        private val SORT_NAMES = arrayOf("Default", "A-Z")
        private val SORT_VALUES = arrayOf("", "az")
        private val STATUS_NAMES = arrayOf("Semua", "Ongoing", "Completed", "Complete", "Oneshot")
        private val STATUS_VALUES = arrayOf("", "ongoing", "completed", "complete", "oneshot")
        private val TYPE_NAMES = arrayOf("Semua", "Manga", "Web Manga", "Web Novel", "Light Novel")
        private val TYPE_VALUES = arrayOf("", "Manga", "Web Manga", "Web Novel", "Light Novel")
        private val GENRES = listOf(
            "Action", "Adventure", "Comedy", "Drama", "Fantasy", "Isekai",
            "Lucid Dream", "Mysteri", "Romance", "School Life", "Sci-Fi",
            "Slice of Life", "Supernatural", "Time Travel", "Tragedy",
        )
    }
}
