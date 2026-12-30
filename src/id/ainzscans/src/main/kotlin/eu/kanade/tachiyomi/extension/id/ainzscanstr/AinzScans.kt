package eu.kanade.tachiyomi.extension.id.ainzscanstr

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
 * Ainz Scans (v1.ainzscans.uk), live-tested 27 Dec 2026 via public JSON API:
 *  - GET /api/search?type=COMIC&limit=30&page=N&sort=views|latest&q=&genre=&status=&comic_type=
 *    -> {data:[{slug,title,poster_image_url,...}],total_pages}
 *  - GET /api/series/comic/{slug} -> detail + units[] (chapters) + genres[]
 *  - GET /api/series/comic/{slug}/chapter/{chapterSlug} -> chapter.pages[].image_url
 * Site routes: /comic/{slug}, /comic/{slug}/chapter/{chapterSlug}.
 * Own extension + site favicon icon (1254px original).
 */
class AinzScans : HttpSource() {
    init { HostLock.verify() }

    override val name = "Ainz Scans"
    override val baseUrl = "https://v1.ainzscans.uk"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept", "application/json")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")


    private class SortFilter : Filter.Select<String>(
        "Urutan", arrayOf("Terbaru", "Populer"),
    ) {
        val value: String get() = arrayOf("latest", "views")[state]
    }

private class Check(name: String) :
        eu.kanade.tachiyomi.source.model.Filter.CheckBox(name)

    private abstract class CheckGroup(
        label: String,
        options: List<Pair<String, String>>,
    ) : eu.kanade.tachiyomi.source.model.Filter.Group<Check>(
        label,
        options.map { Check(it.first) },
    ) {
        private val pairs = options
        val values: List<String>
            get() = state.mapIndexedNotNull { index, check ->
                if (check.state) pairs[index].second else null
            }
    }


    private class GenreGroup : CheckGroup(
        "Genre (gabungan)",
        listOf(
            "Action" to "action", "Adult" to "adult", "Adventure" to "adventure",
            "Comedy" to "comedy", "Drama" to "drama", "Ecchi" to "ecchi",
            "Fantasy" to "fantasy", "Harem" to "harem", "Historical" to "historical",
            "Horror" to "horror", "Isekai" to "isekai", "Josei" to "josei",
            "Magic" to "magic", "Martial Arts" to "martial-arts", "Mature" to "mature",
            "Mecha" to "mecha", "Murim" to "murim", "Mystery" to "mystery",
            "Psychological" to "psychological", "Regression" to "regression", "Reincarnation" to "reincarnation",
            "Romance" to "romance", "School Life" to "school-life", "Sci-Fi" to "sci-fi",
            "Seinen" to "seinen", "Shoujo" to "shoujo", "Shounen" to "shounen",
            "Slice Of Life" to "slice-of-life", "Smut" to "smut", "Sports" to "sports",
            "Supernatural" to "supernatural", "Thriller" to "thriller", "Tragedy" to "tragedy",
            "Wuxia" to "wuxia", "Yuri" to "yuri",
        ),
    )

    private class StatusFilter : Filter.Select<String>(
        "Status", arrayOf("Semua", "Ongoing", "Completed", "Hiatus"),
    ) {
        val value: String get() = arrayOf("", "ONGOING", "COMPLETED", "HIATUS")[state]
    }

    private class TypeFilter : Filter.Select<String>(
        "Tipe", arrayOf("Semua", "Manga", "Manhwa", "Manhua"),
    ) {
        val value: String get() = arrayOf("", "MANGA", "MANHWA", "MANHUA")[state]
    }

    override fun getFilterList(): FilterList = FilterList(
        Filter.Header(
            "Genre tercentang digabung (OR); API genre= " +
                "satu saja (koma 0, repeat error 500)",
        ),
        SortFilter(), GenreGroup(), StatusFilter(), TypeFilter(),
    )

    override suspend fun getPopularManga(page: Int): MangasPage = browse(page, "views", "", FilterList())
    override suspend fun getLatestUpdates(page: Int): MangasPage = browse(page, "latest", "", FilterList())

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage =
        browse(
            page,
            filters.filterIsInstance<SortFilter>().firstOrNull()?.value ?: "latest",
            query,
            filters,
        )

    private suspend fun browse(page: Int, sort: String, query: String, filters: FilterList): MangasPage {
        val genres = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.values.orEmpty()
        if (genres.size > 12) {
            throw IOException("Maksimal 12 genre sekaligus")
        }
        if (genres.size <= 1) {
            return browseOne(page, sort, query, filters, genres.firstOrNull().orEmpty())
        }
        val mangas = mutableListOf<SManga>()
        var hasNext = false
        for (genre in genres) {
            val result = browseOne(page, sort, query, filters, genre)
            mangas += result.mangas
            if (result.hasNextPage) hasNext = true
        }
        val deduped = mangas.distinctBy { it.url }
        return MangasPage(deduped, deduped.isNotEmpty() && hasNext)
    }

    private suspend fun browseOne(
        page: Int,
        sort: String,
        query: String,
        filters: FilterList,
        genre: String,
    ): MangasPage {
        val url = "$baseUrl/api/search".toHttpUrl().newBuilder()
            .addQueryParameter("type", "COMIC")
            .addQueryParameter("limit", "30")
            .addQueryParameter("page", page.toString())
            .addQueryParameter("sort", sort)
            .addQueryParameter("order", "desc")
            .apply {
                if (query.isNotBlank()) addQueryParameter("q", query)
                if (genre.isNotBlank()) addQueryParameter("genre", genre)
                filters.forEach { f ->
                    when (f) {
                        is StatusFilter -> if (f.value.isNotBlank()) addQueryParameter("status", f.value)
                        is TypeFilter -> if (f.value.isNotBlank()) addQueryParameter("comic_type", f.value)
                        else -> Unit
                    }
                }
            }.build().toString()
        val json = apiGet(url)
        val data = json.optJSONArray("data") ?: JSONArray()
        val mangas = (0 until data.length()).mapNotNull { i ->
            val item = data.optJSONObject(i) ?: return@mapNotNull null
            val slug = item.optText("slug").orEmpty()
            if (slug.isBlank()) return@mapNotNull null
            SManga.create().apply {
                this.url = "/comic/$slug"
                title = item.optText("title").orEmpty().ifBlank { slug }
                thumbnail_url = coverUrl(
                    item.optText("poster_image_url").orEmpty()
                        .ifBlank { item.optText("banner_image_url").orEmpty() },
                )
            }
        }
        if (mangas.isEmpty() && page == 1 && query.isBlank() && genre.isBlank()) {
            throw IOException("Daftar kosong / empty list — $url")
        }
        return MangasPage(mangas, page < json.optInt("total_pages", page))
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val slug = manga.url.trimEnd('/').substringAfterLast('/')
        val json = apiGet("$baseUrl/api/series/comic/$slug")
        val details = if (fetchDetails) {
            SManga.create().apply {
                url = manga.url
                title = json.optText("title").orEmpty().ifBlank { manga.title }
                thumbnail_url = coverUrl(
                    json.optText("poster_image_url").orEmpty()
                        .ifBlank { json.optText("banner_image_url").orEmpty() },
                ) ?: manga.thumbnail_url
                author = json.optText("author_name").orEmpty().ifBlank { null }
                artist = json.optText("artist_name").orEmpty().ifBlank { null }
                description = json.optText("synopsis").orEmpty().ifBlank { null }
                val genres = json.optJSONArray("genres") ?: JSONArray()
                genre = (0 until genres.length()).mapNotNull {
                    genres.optJSONObject(it)?.optText("name").orEmpty()?.ifBlank { null }
                }.joinToString().ifBlank { null }
                status = parseStatus(
                    json.optText("comic_status").orEmpty().ifBlank { json.optText("series_status").orEmpty() },
                )
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val units = json.optJSONArray("units") ?: JSONArray()
            (0 until units.length()).mapNotNull { i ->
                val unit = units.optJSONObject(i) ?: return@mapNotNull null
                val chapterSlug = unit.optText("slug").orEmpty()
                if (chapterSlug.isBlank()) return@mapNotNull null
                SChapter.create().apply {
                    url = "/comic/$slug/chapter/$chapterSlug"
                    name = unit.optText("title").orEmpty().ifBlank { "Chapter ${unit.optText("number").orEmpty()}" }
                    chapter_number = unit.optText("number").orEmpty().toFloatOrNull() ?: -1f
                    date_upload = parseIso(unit.optText("created_at").orEmpty())
                }
            }.distinctBy { it.url }.sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter / no chapters — ${manga.url}")
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        // /comic/{slug}/chapter/{chapterSlug}
        val parts = chapter.url.trim('/').split("/")
        if (parts.size < 4) throw IOException("URL chapter tidak dikenal — ${chapter.url}")
        val json = apiGet("$baseUrl/api/series/comic/${parts[1]}/chapter/${parts[3]}")
        val pages = json.optJSONObject("chapter")?.optJSONArray("pages") ?: JSONArray()
        val urls = (0 until pages.length()).mapNotNull { i ->
            pages.optJSONObject(i)?.optText("image_url").orEmpty()?.ifBlank { null }
        }
        if (urls.isEmpty()) throw IOException("Tidak ada halaman gambar / no pages — ${chapter.url}")
        return urls.mapIndexed { index, imageUrl -> Page(index, getChapterUrl(chapter), imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    /**
     * Cover host rewrite (27 Dec 2026, user screenshot: every cover
     * empty in Terbaru/Jelajahi). The API returns poster URLs on
     * api.ainzscans01.com / adminv2.ainzscans01.com (some http://),
     * and those hosts cut the connection for image loads. The site
     * itself serves the same /api/uploads/... path from its own
     * domain (detail page og:image / img src), which answers
     * 200 image/jpeg|webp — so rewrite any /api/uploads/ cover to
     * baseUrl. Older wp-content covers keep their original URL.
     */
    private fun coverUrl(raw: String): String? {
        val url = raw.trim()
        if (url.isBlank() || url == "null") return null
        val idx = url.indexOf("/api/uploads/")
        return if (idx >= 0) baseUrl + url.substring(idx) else url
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
            throw IOException("Respons bukan JSON / not JSON — $url", e)
        }
    }

    private fun parseStatus(text: String): Int = when {
        text.contains("ongoing", true) -> SManga.ONGOING
        text.contains("complet", true) -> SManga.COMPLETED
        text.contains("hiatus", true) -> SManga.ON_HIATUS
        text.contains("cancel", true) -> SManga.CANCELLED
        else -> SManga.UNKNOWN
    }

    private fun parseIso(text: String): Long = try {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .parse(text)?.time ?: 0L
    } catch (e: Exception) {
        0L
    }

    companion object {
    }
}
