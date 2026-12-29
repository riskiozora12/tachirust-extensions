package eu.kanade.tachiyomi.multisrc.chikari

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Chikari (https://chikari.moe) dedicated parser, 29 Dec 2026.
 *
 * The all-languages batch pointed the module at the generic engine,
 * which probes Madara/MangaThemesia listing URLs, so Terbaru failed
 * with "no titles parsed" (user screenshot 29 Dec 2026). chikari.moe
 * is a SvelteKit SPA; the listing HTML carries no cards at all.
 * Adapted from the upstream Keiyoushi Chikari source (Apache-2.0,
 * keiyoushi/extensions-source src/en/chikari) and verified live the
 * same day via impit_tls + curl:
 *  - List/search: GET /api/series?sort=popular|updated|...&q=
 *    &type=manga&type=manhwa&type=manhua (site default types)
 *    &content_rating=safe,suggestive,erotica,pornographic
 *    &limit=36&offset=N -> {items:[{slug,title,cover_url}], total}.
 *    Latest total 6168, 36 cards; search "solo" finds Solo Leveling.
 *  - Detail: GET /api/series/<slug> -> title, type, status,
 *    description, cover_url, genres[{name}], authors[{name,role}],
 *    alt_titles.
 *  - Chapters: GET /api/series/<slug>/chapters?order=desc
 *    &limit=200&offset=N -> {items:[{number,title,created_at,
 *    scans[{slug,name}]}], total}. A chapter translated by several
 *    groups is listed once per group (?scan=<slug>), as upstream.
 *  - Reader: GET /api/series/<slug>/chapters/<number>[?scan=]
 *    -> {pages:[image urls]}.
 * After too many requests the API answers HTTP 429 with
 * "challenge_required" (Turnstile in the site pages, upstream
 * note). That is never automated here: the error tells the user to
 * open the WebView and complete the site's verification. Requests
 * are spaced at least 2s apart like upstream's rate limit.
 * No desktop UA override: the app/WebView mobile UA stays, so any
 * clearance from WebView remains valid for requests.
 * versionId = 2, host-locked, own icon.
 */
abstract class ChikariSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Chikari"
    override val lang = "en"
    override val baseUrl = "https://chikari.moe"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept", "application/json")

    override suspend fun getPopularManga(page: Int): MangasPage =
        searchPage(page, "", getFilterList())

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val filters = getFilterList()
        filters.filterIsInstance<SortFilter>().firstOrNull()?.state =
            SORTS.indexOfFirst { it.value == "updated" }
        return searchPage(page, "", filters)
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage = searchPage(page, query.trim(), filters)

    private suspend fun searchPage(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val sort = filters.filterIsInstance<SortFilter>()
            .firstOrNull()?.selectedSort ?: SORTS.first()
        val types = filters.filterIsInstance<TypeFilter>()
            .firstOrNull()?.checked?.ifEmpty { DEFAULT_TYPES }
            ?: DEFAULT_TYPES
        val statuses = filters.filterIsInstance<StatusFilter>()
            .firstOrNull()?.checked.orEmpty()
        val ratings = filters.filterIsInstance<ContentRatingFilter>()
            .firstOrNull()?.checked.orEmpty()
        val genres = filters.filterIsInstance<GenreFilter>().firstOrNull()
        val url = "$baseUrl/api/series".toHttpUrl().newBuilder().apply {
            addQueryParameter("sort", sort.value)
            sort.period?.let { addQueryParameter("period", it) }
            if (query.isNotBlank()) addQueryParameter("q", query)
            types.forEach { addQueryParameter("type", it) }
            statuses.forEach { addQueryParameter("status", it) }
            genres?.included?.forEach { addQueryParameter("genre", it) }
            genres?.excluded?.forEach {
                addQueryParameter("genre_exclude", it)
            }
            if (ratings.isNotEmpty()) {
                addQueryParameter("content_rating", ratings.joinToString(","))
            }
            addQueryParameter("limit", PAGE_SIZE.toString())
            addQueryParameter("offset", ((page - 1) * PAGE_SIZE).toString())
        }.build().toString()
        val json = fetchJson(url)
        val mangas = parseList(json.optJSONArray("items"))
        if (mangas.isEmpty() && page == 1) {
            throw IOException(
                "Tidak ada hasil / no results — $name" +
                    if (query.isNotBlank()) ": $query" else "",
            )
        }
        val total = json.optInt("total", 0)
        return MangasPage(mangas, page * PAGE_SIZE < total)
    }

    private fun parseList(items: JSONArray?): List<SManga> {
        if (items == null) return emptyList()
        return (0 until items.length()).mapNotNull { index ->
            val item = items.optJSONObject(index) ?: return@mapNotNull null
            val slug = item.optText("slug") ?: return@mapNotNull null
            val title = item.optText("title") ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = "/series/$slug"
                manga.thumbnail_url = item.optText("cover_url")
            }
        }.distinctBy { it.url }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) {
            return SMangaUpdate(manga, chapters)
        }
        val slug = slugOf(manga.url)
        val details = if (fetchDetails) {
            parseDetails(fetchJson("$baseUrl/api/series/$slug"), manga)
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            fetchChapters(slug)
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    private fun parseDetails(json: JSONObject, manga: SManga): SManga {
        val authors = mutableListOf<String>()
        val artists = mutableListOf<String>()
        val authorArray = json.optJSONArray("authors")
        if (authorArray != null) {
            for (index in 0 until authorArray.length()) {
                val author = authorArray.optJSONObject(index) ?: continue
                val authorName = author.optText("name") ?: continue
                if (author.optText("role") == "artist") {
                    artists += authorName
                } else {
                    authors += authorName
                }
            }
        }
        val genres = mutableListOf<String>()
        json.optText("type")?.let {
            genres += it.replaceFirstChar { c -> c.uppercase() }
        }
        val genreArray = json.optJSONArray("genres")
        if (genreArray != null) {
            for (index in 0 until genreArray.length()) {
                genreArray.optJSONObject(index)?.optText("name")
                    ?.let { genres += it }
            }
        }
        val altTitles = mutableListOf<String>()
        val altArray = json.optJSONArray("alt_titles")
        if (altArray != null) {
            for (index in 0 until altArray.length()) {
                altArray.optText(index)?.let { altTitles += it }
            }
        }
        return SManga.create().also { created ->
            created.url = manga.url
            created.title = json.optText("title") ?: manga.title
            created.thumbnail_url = json.optText("cover_url")
                ?: manga.thumbnail_url
            created.author = authors.distinct().joinToString()
                .takeIf { it.isNotBlank() }
            created.artist = artists.distinct().joinToString()
                .takeIf { it.isNotBlank() }
            created.genre = genres.distinct().joinToString()
                .takeIf { it.isNotBlank() }
            created.description = buildString {
                json.optText("description")?.let { append(it) }
                if (altTitles.isNotEmpty()) {
                    if (isNotEmpty()) append("\n\n")
                    append("Alternative titles: ")
                    append(altTitles.joinToString(" · "))
                }
            }.takeIf { it.isNotBlank() }
            created.status = when (json.optText("status")) {
                "releasing" -> SManga.ONGOING
                "completed" -> SManga.COMPLETED
                "hiatus" -> SManga.ON_HIATUS
                "cancelled" -> SManga.CANCELLED
                else -> SManga.UNKNOWN
            }
        }
    }

    private suspend fun fetchChapters(slug: String): List<SChapter> {
        val chapters = mutableListOf<SChapter>()
        var offset = 0
        var total = Int.MAX_VALUE
        while (offset < total) {
            val url = "$baseUrl/api/series/$slug/chapters".toHttpUrl()
                .newBuilder()
                .addQueryParameter("order", "desc")
                .addQueryParameter("limit", CHAPTERS_PAGE_SIZE.toString())
                .addQueryParameter("offset", offset.toString())
                .build().toString()
            val json = fetchJson(url)
            total = json.optInt("total", 0)
            val items = json.optJSONArray("items") ?: break
            if (items.length() == 0) break
            for (index in 0 until items.length()) {
                val item = items.optJSONObject(index) ?: continue
                chapters += parseChapter(item, slug)
            }
            offset += items.length()
        }
        if (chapters.isEmpty()) {
            throw IOException(
                "Tidak ada bab / no chapters — $baseUrl/series/$slug",
            )
        }
        return chapters
    }

    private fun parseChapter(item: JSONObject, slug: String): List<SChapter> {
        val number = if (item.has("number") && !item.isNull("number")) {
            item.optDouble("number")
        } else {
            null
        }
        val token = number?.let { formatNumber(it) } ?: "oneshot"
        val baseName = buildString {
            append(if (number == null) "Oneshot" else "Chapter $token")
            item.optText("title")
                ?.replace(TITLE_PREFIX_REGEX, "")
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?.let { append(": ", it) }
        }
        val dateUpload = parseDate(item.optText("created_at"))
        val scans = item.optJSONArray("scans")
        if (scans == null || scans.length() == 0) {
            return listOf(
                SChapter.create().also { chapter ->
                    chapter.url = "/series/$slug/$token"
                    chapter.name = baseName
                    chapter.chapter_number = number?.toFloat() ?: -1f
                    chapter.date_upload = dateUpload
                },
            )
        }
        return (0 until scans.length()).mapNotNull { index ->
            val scan = scans.optJSONObject(index) ?: return@mapNotNull null
            val scanSlug = scan.optText("slug") ?: return@mapNotNull null
            SChapter.create().also { chapter ->
                chapter.url = "/series/$slug/$token?scan=$scanSlug"
                chapter.name = baseName
                chapter.chapter_number = number?.toFloat() ?: -1f
                chapter.date_upload = dateUpload
                chapter.scanlator = scan.optText("name")
            }
        }
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val chapterUrl = (baseUrl + chapter.url).toHttpUrl()
        val slug = chapterUrl.pathSegments.getOrNull(1)
            ?: throw IOException("Bab tidak ditemukan / chapter not found — ${chapter.url}")
        val number = chapterUrl.pathSegments.getOrNull(2)
            ?: throw IOException("Bab tidak ditemukan / chapter not found — ${chapter.url}")
        val url = "$baseUrl/api/series/$slug/chapters/$number".toHttpUrl()
            .newBuilder().apply {
                chapterUrl.queryParameter("scan")?.let {
                    addQueryParameter("scan", it)
                }
            }.build().toString()
        val pageArray = fetchJson(url).optJSONArray("pages")
        val images = if (pageArray == null) {
            emptyList()
        } else {
            (0 until pageArray.length()).mapNotNull { index ->
                pageArray.optText(index)
            }.distinct()
        }
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — ${chapter.url}",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, baseUrl + chapter.url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    override fun getFilterList(): FilterList = FilterList(
        SortFilter(),
        TypeFilter(),
        StatusFilter(),
        ContentRatingFilter(),
        GenreFilter(),
    )

    private fun slugOf(url: String): String =
        url.substringBefore('?').trim('/').substringAfterLast('/')
            .takeIf { it.isNotBlank() }
            ?: throw IOException("Judul tidak ditemukan / series not found — $url")

    private fun formatNumber(value: Double): String =
        if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()

    private fun parseDate(value: String?): Long {
        // API sends ISO instants like 2026-12-28T21:53:23.207792+00:00
        val text = value?.take(19) ?: return 0L
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
        return try {
            format.parse(text)?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    @Volatile
    private var lastRequestAt = 0L

    private suspend fun fetchJson(url: String): JSONObject {
        // Upstream rate limit: 1 request per 2 seconds to this host.
        val wait = lastRequestAt + REQUEST_GAP_MS - System.currentTimeMillis()
        if (wait > 0) delay(wait)
        lastRequestAt = System.currentTimeMillis()
        val response = try {
            client.newCall(GET(url, headers)).awaitResponse()
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        response.use {
            val body = it.body.string()
            if (it.code == 429 && body.contains("challenge_required")) {
                throw IOException(
                    "Terlalu banyak permintaan: buka WebView dan selesaikan " +
                        "verifikasi situs / Too many requests: open the " +
                        "WebView and complete the site's verification",
                )
            }
            if (!it.isSuccessful) {
                throw IOException("HTTP ${it.code} — $url")
            }
            return try {
                JSONObject(body)
            } catch (e: Exception) {
                throw IOException(
                    "Respons situs tidak terbaca / unreadable response — $url",
                    e,
                )
            }
        }
    }

    private suspend fun Call.awaitResponse(): Response =
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { cancel() }
            enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(e)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    if (continuation.isActive) {
                        continuation.resume(response)
                    } else {
                        response.close()
                    }
                }
            })
        }

    private class SortOption(val name: String, val value: String, val period: String? = null)

    private class SortFilter :
        Filter.Select<String>("Sort by", SORTS.map { it.name }.toTypedArray()) {
        val selectedSort: SortOption get() = SORTS[state]
    }

    private class CheckBoxOption(name: String, val value: String, state: Boolean) :
        Filter.CheckBox(name, state)

    private open class CheckBoxGroup(
        name: String,
        options: List<CheckBoxOption>,
    ) : Filter.Group<CheckBoxOption>(name, options) {
        val checked: List<String>
            get() = state.filter { it.state }.map { it.value }
    }

    private class TypeFilter :
        CheckBoxGroup(
            "Type",
            listOf(
                CheckBoxOption("Manga", "manga", true),
                CheckBoxOption("Manhwa", "manhwa", true),
                CheckBoxOption("Manhua", "manhua", true),
                CheckBoxOption("OEL", "oel", false),
            ),
        )

    private class StatusFilter :
        CheckBoxGroup(
            "Status",
            listOf(
                CheckBoxOption("Releasing", "releasing", false),
                CheckBoxOption("Completed", "completed", false),
                CheckBoxOption("Hiatus", "hiatus", false),
                CheckBoxOption("Cancelled", "cancelled", false),
                CheckBoxOption("Upcoming", "upcoming", false),
            ),
        )

    private class ContentRatingFilter :
        CheckBoxGroup(
            "Content rating",
            listOf(
                CheckBoxOption("Safe", "safe", true),
                CheckBoxOption("Suggestive", "suggestive", true),
                CheckBoxOption("Erotica", "erotica", true),
                CheckBoxOption("Pornographic", "pornographic", true),
            ),
        )

    private class Genre(name: String, val slug: String) : Filter.TriState(name)

    private class GenreFilter :
        Filter.Group<Genre>(
            "Genres",
            GENRES.map { (name, slug) -> Genre(name, slug) },
        ) {
        val included: List<String>
            get() = state.filter { it.isIncluded() }.map { it.slug }
        val excluded: List<String>
            get() = state.filter { it.isExcluded() }.map { it.slug }
    }

    companion object {
        private const val PAGE_SIZE = 36
        private const val CHAPTERS_PAGE_SIZE = 200
        private const val REQUEST_GAP_MS = 2_000L
        private val DEFAULT_TYPES = listOf("manga", "manhwa", "manhua")

        // Titles often repeat the number ("Chapter 1 Prologue"),
        // which the site leaves out too (upstream).
        private val TITLE_PREFIX_REGEX = Regex(
            """^\s*(?:(?:chapter|ch\.?)\s*[\d.]+\s*[\p{Pd}:.]?\s*|[\d.]+\s*:\s*)""",
            RegexOption.IGNORE_CASE,
        )

        // Trending and Most Bookmarked are counted over a period,
        // the site's default is the week (upstream).
        private val SORTS = listOf(
            SortOption("Popularity", "popular"),
            SortOption("Top Rated", "top_rated"),
            SortOption("Complete & Bingeable", "bingeable"),
            SortOption("Hidden Gems", "gems"),
            SortOption("Trending", "trending-week", "week"),
            SortOption("Recently Updated", "updated"),
            SortOption("Recently Added", "added"),
            SortOption("Most Bookmarked", "most_bookmarked", "week"),
        )

        private val GENRES = listOf(
            "Action" to "action",
            "Adult" to "adult",
            "Adventure" to "adventure",
            "Award Winning" to "award_winning",
            "Boys Love" to "boys_love",
            "Comedy" to "comedy",
            "Doujinshi" to "doujinshi",
            "Drama" to "drama",
            "Ecchi" to "ecchi",
            "Erotica" to "erotica",
            "Fantasy" to "fantasy",
            "Gender Bender" to "gender_bender",
            "Girls Love" to "girls_love",
            "Gourmet" to "gourmet",
            "Harem" to "harem",
            "Hentai" to "hentai",
            "Historical" to "historical",
            "Horror" to "horror",
            "Josei" to "josei",
            "Lolicon" to "lolicon",
            "Mahou Shoujo" to "mahou_shoujo",
            "Martial Arts" to "martial_arts",
            "Mature" to "mature",
            "Mecha" to "mecha",
            "Music" to "music",
            "Mystery" to "mystery",
            "Psychological" to "psychological",
            "Romance" to "romance",
            "School Life" to "school_life",
            "Sci-Fi" to "sci-fi",
            "Seinen" to "seinen",
            "Shotacon" to "shotacon",
            "Shoujo" to "shoujo",
            "Shoujo Ai" to "shoujo_ai",
            "Shounen" to "shounen",
            "Shounen Ai" to "shounen_ai",
            "Slice of Life" to "slice_of_life",
            "Smut" to "smut",
            "Sports" to "sports",
            "Supernatural" to "supernatural",
            "Suspense" to "suspense",
            "Thriller" to "thriller",
            "Tragedy" to "tragedy",
            "Yaoi" to "yaoi",
            "Yuri" to "yuri",
        )
    }
}
