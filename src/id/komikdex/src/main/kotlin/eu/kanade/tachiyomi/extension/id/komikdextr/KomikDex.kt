package eu.kanade.tachiyomi.extension.id.komikdextr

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
 * KomikDex: Nuxt site with public JSON API, live-tested 27 Dec 2026:
 *  - Browse/search/genre: GET /api/manga?page&limit&search&genre
 *    -> {data:{data:[{id,title,genres,status,covers,author}],meta}}
 *  - Detail+chapters: GET /api/manga/{id} -> {data:{...,chapters:[{id,title,number}]}}
 *  - Reader: GET /api/chapters/{chapterId} -> {data:{images:[uploads/...]}}
 *    Site chapter path /manga/{id}/chapter-{rest} maps to chapter id
 *    "ch-{rest}". Covers/images on cdn3.alterkaiscans.my.id/komikdex-uploads/.
 * versionId = 2. Own extension + site logo icon (/logo-512.png).
 */
class KomikDex : HttpSource() {
    init { HostLock.verify() }

    override val name = "KomikDex"
    override val baseUrl = "https://komikdex.net"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept", "application/json")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    private class GenreFilter : Filter.Select<String>("Genre", GENRES) {
        val value: String get() = if (state == 0) "" else GENRES[state]
    }

    override fun getFilterList(): FilterList = FilterList(GenreFilter())

    override suspend fun getPopularManga(page: Int): MangasPage = browse(page, sort = "popular")
    override suspend fun getLatestUpdates(page: Int): MangasPage = browse(page, sort = "latest")

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        var genre = ""
        filters.forEach { if (it is GenreFilter) genre = it.value }
        return browse(page, query, genre)
    }

    private suspend fun browse(
        page: Int,
        query: String = "",
        genre: String = "",
        sort: String = "",
    ): MangasPage {
        val builder = "$baseUrl/api/manga".toHttpUrl().newBuilder()
            .addQueryParameter("page", page.toString())
            .addQueryParameter("limit", "30")
        if (query.isNotBlank()) builder.addQueryParameter("search", query)
        if (genre.isNotBlank()) builder.addQueryParameter("genre", genre)
        if (sort.isNotBlank()) builder.addQueryParameter("sort", sort)
        val data = apiGet(builder.build().toString()).optJSONObject("data")
            ?: throw IOException("Respons API tidak dikenal — $name")
        val items = data.optJSONArray("data") ?: JSONArray()
        val mangas = (0 until items.length()).mapNotNull { i ->
            items.optJSONObject(i)?.let { parseManga(it) }
        }
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Tidak ada komik ditemukan / no manga found — $name")
        }
        val totalPages = data.optJSONObject("meta")?.optInt("totalPages", page) ?: page
        return MangasPage(mangas, page < totalPages)
    }

    private fun parseManga(item: JSONObject): SManga? {
        val id = item.optText("id").orEmpty()
        val title = item.optText("title").orEmpty()
        if (id.isBlank() || title.isBlank()) return null
        return SManga.create().apply {
            url = "/manga/$id"
            this.title = title
            thumbnail_url = item.optJSONArray("covers")?.optText(0).orEmpty()
                ?.ifBlank { null }?.let { cdn(it) }
            author = item.optJSONObject("author")?.optText("name").orEmpty()?.ifBlank { null }
            genre = jsonArrayStrings(item.optJSONArray("genres")).joinToString()
                .ifBlank { null }
            status = parseStatus(item.optText("status").orEmpty())
        }
    }

    private fun parseStatus(text: String): Int = when {
        text.contains("ongoing", true) -> SManga.ONGOING
        text.contains("completed", true) || text.contains("complete", true) -> SManga.COMPLETED
        text.contains("hiatus", true) -> SManga.ON_HIATUS
        text.contains("cancel", true) -> SManga.CANCELLED
        else -> SManga.UNKNOWN
    }

    private fun cdn(path: String): String = when {
        path.startsWith("http") -> path
        else -> "https://cdn3.alterkaiscans.my.id/komikdex-uploads/" + path.trimStart('/')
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
        val id = manga.url.trimEnd('/').substringAfterLast('/')
        val data = apiGet("$baseUrl/api/manga/$id").optJSONObject("data")
            ?: throw IOException("Detail tidak ditemukan / not found — ${manga.url}")
        val details = if (fetchDetails) {
            SManga.create().apply {
                url = manga.url
                title = data.optText("title").orEmpty().ifBlank { manga.title }
                thumbnail_url = data.optJSONArray("covers")?.optText(0).orEmpty()
                    ?.ifBlank { null }?.let { cdn(it) } ?: manga.thumbnail_url
                author = data.optJSONObject("author")?.optText("name").orEmpty()?.ifBlank { null }
                description = listOfNotNull(
                    data.optText("description").orEmpty().ifBlank { null },
                    jsonArrayStrings(data.optJSONArray("alternativeTitles"))
                        .joinToString().ifBlank { null }
                        ?.let { "Judul alternatif: $it" },
                ).joinToString("\n\n").ifBlank { null }
                genre = jsonArrayStrings(data.optJSONArray("genres")).joinToString()
                    .ifBlank { null }
                status = parseStatus(data.optText("status").orEmpty())
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val array = data.optJSONArray("chapters") ?: JSONArray()
            (0 until array.length()).mapNotNull { i ->
                val ch = array.optJSONObject(i) ?: return@mapNotNull null
                val chapterId = ch.optText("id").orEmpty()
                if (chapterId.isBlank()) return@mapNotNull null
                val number = ch.optDouble("number", -1.0).toFloat()
                SChapter.create().apply {
                    url = "/manga/$id/chapter-" + chapterId.removePrefix("ch-")
                    name = ch.optText("title").orEmpty().ifBlank {
                        "Chapter " + trimNumber(number)
                    }
                    chapter_number = number
                    date_upload = parseIsoDate(ch.optText("createdAt").orEmpty())
                    scanlator = ch.optJSONObject("group")?.optText("name").orEmpty()
                        ?.ifBlank { null }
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
        val rest = chapter.url.trimEnd('/').substringAfterLast("chapter-")
        val data = apiGet("$baseUrl/api/chapters/ch-$rest").optJSONObject("data")
            ?: throw IOException("Chapter tidak ditemukan / not found — ${chapter.url}")
        val images = jsonArrayStrings(data.optJSONArray("images")).map { cdn(it) }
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
        val formats = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd HH:mm:ss.SSS",
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd",
        )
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
        private val GENRES = arrayOf(
            "Semua", "Action", "Adaptation", "Adventure", "Comedy", "Drama",
            "Ecchi", "Erotica", "Fantasy", "Gore", "Harem", "Horror", "Isekai",
            "Josei", "Mahou Shoujo", "Martial Arts", "Monster", "Mystery",
            "Oneshot", "Psychological", "Romance", "School", "Sci-Fi", "Seinen",
            "Shoujo", "Shounen", "Slice of Life", "Supernatural", "Thriller",
            "Tragedy", "Vampire", "Yuri",
        )
    }
}
