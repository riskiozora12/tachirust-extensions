package eu.kanade.tachiyomi.extension.id.voratoontr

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
 * VoraToon (successor of Komikcast): Indonesian SAFE Next.js source,
 * live-tested from the build VM 27 Dec 2026. Pages are RSC payloads
 * (header RSC: 1); the JSON lives in "initialData":{...}:
 *  - Browse/search: GET /browse?page&sort&q&genre&status&format&type&anime&min
 *    -> initialData {series:[{id,data:{slug,title,coverImage,...}}],
 *    seriesMeta:{page,lastPage}, genres:[...]}
 *  - Detail+chapters: GET /series/{slug}
 *    -> initialData {series:[...], chapters:[{chapterIndex,createdAt,data}]}
 *  - Reader: GET /series/{slug}/chapter/{n}
 *    -> initialData {chapter:{data:{images:[...]}}} (65 images proven)
 * versionId = 2 so the source ID differs from Keiyoushi's VoraToon/Komikcast.
 * Own extension + site logo icon.
 */
class VoraToon : HttpSource() {
    init { HostLock.verify() }

    override val name = "VoraToon"
    override val baseUrl = "https://voratoon.co"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("RSC", "1")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    // ------------------------------------------------------------------
    // Filters (same query params the site's own browse page uses)
    // ------------------------------------------------------------------

    private open class UriPartFilter(
        name: String,
        val param: String,
        private val vals: Array<Pair<String, String>>,
    ) : Filter.Select<String>(name, vals.map { it.first }.toTypedArray()) {
        val value: String get() = vals[state].second
    }

    private class SortFilter : UriPartFilter(
        "Urutkan", "sort",
        arrayOf(
            "Terbaru" to "new", "Populer" to "popular", "Rating" to "rating",
            "A - Z" to "az", "Seri Baru" to "newseries", "Favorit" to "bookmark",
        ),
    )

    private class StatusFilter : UriPartFilter(
        "Status", "status",
        arrayOf(
            "Semua" to "", "Ongoing" to "ongoing", "Completed" to "completed",
            "Hiatus" to "hiatus", "Cancelled" to "cancelled",
        ),
    )

    private class FormatFilter : UriPartFilter(
        "Format", "format",
        arrayOf(
            "Semua" to "", "Manga" to "manga", "Manhwa" to "manhwa",
            "Manhua" to "manhua", "Webtoon" to "webtoon",
        ),
    )

    private class TypeFilter : UriPartFilter(
        "Tipe", "type",
        arrayOf("Semua" to "", "Project" to "project", "Mirror" to "mirror"),
    )

    private class AdaptationFilter : UriPartFilter(
        "Adaptasi", "anime",
        arrayOf("Semua" to "", "Animated" to "yes", "Yet Animated" to "no"),
    )

    private class MinChapterFilter : Filter.Text("Minimum Chapter")

    private class GenreOption(name: String, val value: String) : Filter.CheckBox(name)

    private class GenreFilter :
        Filter.Group<GenreOption>(
            "Genre",
            GENRES.map { GenreOption(it, it.lowercase(Locale.ROOT)) },
        )

    override fun getFilterList(): FilterList = FilterList(
        SortFilter(), StatusFilter(), FormatFilter(), TypeFilter(),
        AdaptationFilter(), MinChapterFilter(), Filter.Separator(), GenreFilter(),
    )

    // ------------------------------------------------------------------
    // Lists
    // ------------------------------------------------------------------

    override suspend fun getPopularManga(page: Int): MangasPage =
        browse(page, sort = "popular")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        browse(page, sort = "new")

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val builder = "$baseUrl/browse".toHttpUrl().newBuilder()
            .addQueryParameter("page", page.toString())
        if (query.isNotBlank()) builder.addQueryParameter("q", query)
        filters.forEach { filter ->
            when (filter) {
                is UriPartFilter -> if (filter.value.isNotBlank()) {
                    builder.addQueryParameter(filter.param, filter.value)
                }
                is MinChapterFilter -> filter.state.trim().toIntOrNull()
                    ?.takeIf { it > 0 }
                    ?.let { builder.addQueryParameter("min", it.toString()) }
                is GenreFilter -> {
                    val selected = filter.state.filter { it.state }.map { it.value }
                    if (selected.isNotEmpty()) {
                        builder.addQueryParameter("genre", selected.joinToString(","))
                    }
                }
                else -> Unit
            }
        }
        return parseBrowse(builder.build().toString(), emptyIsError = false)
    }

    private suspend fun browse(page: Int, sort: String): MangasPage = parseBrowse(
        "$baseUrl/browse".toHttpUrl().newBuilder()
            .addQueryParameter("page", page.toString())
            .addQueryParameter("sort", sort)
            .build().toString(),
    )

    private suspend fun parseBrowse(url: String, emptyIsError: Boolean = true): MangasPage {
        val data = initialData(url)
        val series = data.optJSONArray("series") ?: JSONArray()
        val mangas = (0 until series.length()).mapNotNull { i ->
            series.optJSONObject(i)?.let { parseSeries(it) }
        }
        if (mangas.isEmpty() && emptyIsError) {
            throw IOException("Tidak ada judul ditemukan / no titles parsed — $url")
        }
        val meta = data.optJSONObject("seriesMeta")
        val hasNext = meta != null && meta.optInt("page", 1) < meta.optInt("lastPage", 1)
        return MangasPage(mangas, hasNext)
    }

    private fun parseSeries(item: JSONObject): SManga? {
        val data = item.optJSONObject("data") ?: return null
        val title = data.optText("title").orEmpty()
        val slug = data.optText("slug").orEmpty().ifBlank { item.optInt("id").toString() }
        if (title.isBlank() || slug.isBlank() || slug == "0") return null
        val genres = data.optJSONArray("genres")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.optJSONObject("data")?.optText("name").orEmpty()
                    ?.takeIf { it.isNotBlank() }
            }
        }.orEmpty()
        return SManga.create().apply {
            url = "/series/$slug"
            this.title = title
            thumbnail_url = data.optText("coverImage").orEmpty().ifBlank { null }
            author = data.optText("author").orEmpty().ifBlank { null }
            description = listOfNotNull(
                data.optText("synopsis").orEmpty().ifBlank { null },
                data.optText("nativeTitle").orEmpty().ifBlank { null }
                    ?.takeIf { it != title }
                    ?.let { "Judul alternatif: $it" },
            ).joinToString("\n\n").ifBlank { null }
            genre = (genres + listOfNotNull(
                data.optText("format").orEmpty().ifBlank { null },
                data.optText("type").orEmpty().ifBlank { null },
            )).distinct().joinToString().ifBlank { null }
            status = parseStatus(data.optText("status").orEmpty())
            initialized = true
        }
    }

    private fun parseStatus(text: String): Int = when (text.lowercase(Locale.ROOT)) {
        "ongoing", "on going" -> SManga.ONGOING
        "completed", "complete" -> SManga.COMPLETED
        "hiatus" -> SManga.ON_HIATUS
        "cancelled", "canceled" -> SManga.CANCELLED
        else -> SManga.UNKNOWN
    }

    // ------------------------------------------------------------------
    // Detail + chapters
    // ------------------------------------------------------------------

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val slug = manga.url.trimEnd('/').substringAfterLast('/')
        val data = initialData("$baseUrl/series/$slug")
        val details = if (fetchDetails) {
            data.optJSONArray("series")?.optJSONObject(0)?.let { parseSeries(it) } ?: manga
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val array = data.optJSONArray("chapters") ?: JSONArray()
            (0 until array.length()).mapNotNull { i ->
                val ch = array.optJSONObject(i) ?: return@mapNotNull null
                val chData = ch.optJSONObject("data")
                val index = chData?.optDouble("index")?.takeIf { !it.isNaN() }
                    ?: ch.optDouble("chapterIndex").takeIf { !it.isNaN() }
                    ?: return@mapNotNull null
                val formatted = index.toFloat().toString().removeSuffix(".0")
                val chTitle = chData?.optText("title").orEmpty().orEmpty()
                SChapter.create().apply {
                    url = "/series/$slug/chapter/$formatted"
                    name = if (chTitle.isBlank()) {
                        "Chapter $formatted"
                    } else {
                        "Chapter $formatted: $chTitle"
                    }
                    chapter_number = index.toFloat()
                    date_upload = parseIsoDate(
                        ch.optText("createdAt").orEmpty().ifBlank { ch.optText("updatedAt").orEmpty() },
                    )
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

    // ------------------------------------------------------------------
    // Reader
    // ------------------------------------------------------------------

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter)
        val data = initialData(url)
        val images = data.optJSONObject("chapter")
            ?.optJSONObject("data")
            ?.optJSONArray("images")
        val urls = if (images == null) {
            emptyList()
        } else {
            (0 until images.length())
                .map { images.optText(it).orEmpty().trim() }
                .filter { it.startsWith("http") }
                .distinct()
        }
        if (urls.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — $url")
        }
        return urls.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String =
        if (manga.url.startsWith("http")) manga.url else baseUrl + manga.url

    override fun getChapterUrl(chapter: SChapter): String =
        if (chapter.url.startsWith("http")) chapter.url else baseUrl + chapter.url

    // ------------------------------------------------------------------
    // RSC payload extraction
    // ------------------------------------------------------------------

    private suspend fun initialData(url: String): JSONObject {
        val body = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        if (body.contains("Just a moment", ignoreCase = true)) {
            throw IOException("Cloudflare challenge — buka situs di browser dulu / open the site in a browser first: $url")
        }
        val marker = body.indexOf("\"initialData\":")
        if (marker < 0) {
            throw IOException("Payload initialData tidak ditemukan / not found — $url")
        }
        val start = body.indexOf('{', marker)
        if (start < 0) throw IOException("Payload rusak / malformed payload — $url")
        var depth = 0
        var inString = false
        var escaped = false
        var end = -1
        for (i in start until body.length) {
            val c = body[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
            } else {
                when (c) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            end = i
                            break
                        }
                    }
                }
            }
        }
        if (end < 0) throw IOException("Payload tidak lengkap / truncated payload — $url")
        return try {
            JSONObject(body.substring(start, end + 1))
        } catch (e: Exception) {
            throw IOException("Payload bukan JSON / non-JSON payload — $url", e)
        }
    }

    private fun parseIsoDate(text: String): Long {
        if (text.isBlank()) return 0L
        val formats = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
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
        // Genre list from the site's own browse payload (48 genres, 27 Dec 2026).
        private val GENRES = listOf(
            "4-Koma", "Action", "Adult", "Adventure", "Comedy", "Cooking",
            "Demons", "Drama", "Ecchi", "Fantasy", "Game", "Gender Bender",
            "Gore", "Harem", "Historical", "Horror", "Isekai", "Josei",
            "Magic", "Martial Arts", "Mature", "Mecha", "Medical", "Military",
            "Music", "Mystery", "One-Shot", "Police", "Psychological",
            "Reincarnation", "Romance", "School", "School Life", "Sci-Fi",
            "Seinen", "Shoujo", "Shoujo Ai", "Shounen", "Shounen Ai",
            "Slice of Life", "Sports", "Super Power", "Supernatural",
            "Thriller", "Tragedy", "Vampire", "Webtoons", "Yuri",
        )
    }
}
