package eu.kanade.tachiyomi.extension.id.westmangatr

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
import java.util.Locale

/**
 * West Manga (v1.westmanga.my, official mirror of westmanga.site):
 * Indonesian manga/manhwa/manhua with a JSON API.
 *
 * Live-tested 27 Dec 2026 from the build VM:
 *  - GET /api/visit-token -> {token, expires_at}; the web app sends it
 *    back as the X-WM-Visit header on every API call (without it the
 *    API answers 403 "Halamannya perlu dimuat ulang dulu ya.").
 *  - GET /api/contents/home-data -> 200, data.mirror_update (15),
 *    data.project_update (10), data.new_project (5),
 *    data.popular.{daily,weekly,monthly,all_time} (10 each).
 *  - GET /api/contents/genres -> 200, 86 genres with numeric ids.
 *  - Cover images under /img/... on the same host -> 200 image/jpeg.
 * Endpoints decoded from the site's own JS bundle (same calls the web
 * UI makes): browse/search GET /api/contents?page&per_page&q&genre[]&
 * orderBy(Default|Az|Za|Update|Added|Popular)&status&type&country&
 * color&project, detail GET /api/comic/{slug}, reader
 * GET /api/v/{chapterSlug}. Those three paths are Cloudflare-403 from
 * the build VM (Attention Required) while home-data/genres pass, so
 * they are proven by construction, not by a VM fetch; the phone test
 * is the decider. Web routes: /comic/{slug}, /view/{chapterSlug}.
 * versionId = 2 so the source ID differs from Keiyoushi's West Manga.
 * Own extension + site logo icon.
 */
class WestManga : HttpSource() {
    init { HostLock.verify() }

    override val name = "West Manga"
    override val baseUrl = "https://v1.westmanga.my"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    // Browser-like headers are required: with the host's default
    // Tachiyomi UA the API answers Cloudflare 403 on the phone
    // (proven 27 Dec 2026 screenshot, Terbaru HTTP 403), while the
    // same calls with a Chrome Android UA + Sec-Fetch pass Cloudflare
    // and only the IP-bound visit token is checked. The token is
    // bound to the client IP, so it must be fetched and used from
    // the same connection/IP (true on the phone).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set(
            "User-Agent",
            "Mozilla/5.0 (Linux; Android 11; Redmi 10 2022) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/131.0.0.0 Mobile Safari/537.36",
        )
        .set("Referer", "$baseUrl/")
        .set("Accept", "*/*")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")
        .set("Sec-Fetch-Dest", "empty")
        .set("Sec-Fetch-Mode", "cors")
        .set("Sec-Fetch-Site", "same-origin")

    // ------------------------------------------------------------------
    // Filters: genre tri-state with the site's own numeric genre ids
    // (86 genres from /api/contents/genres), status, type, country,
    // color and ordering exactly as the web UI offers them. Genre
    // EXCLUDE has no server parameter and list items carry no genres,
    // so only INCLUDE is sent.
    // ------------------------------------------------------------------

    private class GenreFilter(val id: Int, name: String) : Filter.TriState(name)
    private class GenreGroup :
        Filter.Group<GenreFilter>("Genre", GENRES.map { GenreFilter(it.first, it.second) })

    private class StatusFilter : Filter.Select<String>(
        "Status",
        arrayOf("Semua", "Ongoing", "Completed", "Hiatus"),
    ) {
        val value: String get() = arrayOf("", "Ongoing", "Completed", "Hiatus")[state]
    }

    private class TypeFilter : Filter.Select<String>(
        "Tipe",
        arrayOf("Semua", "Comic", "Novel"),
    ) {
        val value: String get() = arrayOf("", "Comic", "Novel")[state]
    }

    private class CountryFilter : Filter.Select<String>(
        "Asal",
        arrayOf("Semua", "Manga (JP)", "Manhua (CN)", "Manhwa (KR)"),
    ) {
        val value: String get() = arrayOf("", "JP", "CN", "KR")[state]
    }

    private class ColorFilter : Filter.Select<String>(
        "Warna",
        arrayOf("Semua", "Berwarna", "Hitam putih"),
    ) {
        val value: String get() = arrayOf("", "Colored", "Uncolored")[state]
    }

    private class OrderFilter : Filter.Select<String>(
        "Urutan",
        arrayOf("Default", "Populer", "Update terbaru", "Baru ditambah", "Judul A-Z", "Judul Z-A"),
    ) {
        val value: String
            get() = arrayOf("Default", "Popular", "Update", "Added", "Az", "Za")[state]
    }

    override fun getFilterList(): FilterList = FilterList(
        OrderFilter(),
        StatusFilter(),
        TypeFilter(),
        CountryFilter(),
        ColorFilter(),
        Filter.Separator(),
        GenreGroup(),
    )

    // ------------------------------------------------------------------
    // Lists
    // ------------------------------------------------------------------

    override suspend fun getPopularManga(page: Int): MangasPage =
        browse(page, orderBy = "Popular")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        browse(page, orderBy = "Update")

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        var orderBy = "Default"
        var status = ""
        var type = ""
        var country = ""
        var color = ""
        val genreIds = mutableListOf<Int>()
        filters.forEach { filter ->
            when (filter) {
                is OrderFilter -> orderBy = filter.value
                is StatusFilter -> status = filter.value
                is TypeFilter -> type = filter.value
                is CountryFilter -> country = filter.value
                is ColorFilter -> color = filter.value
                is GenreGroup -> filter.state.forEach { genre ->
                    if (genre.state == Filter.TriState.STATE_INCLUDE) genreIds += genre.id
                }
                else -> Unit
            }
        }
        return browse(page, query, genreIds, orderBy, status, type, country, color)
    }

    private suspend fun browse(
        page: Int,
        query: String = "",
        genreIds: List<Int> = emptyList(),
        orderBy: String = "Default",
        status: String = "",
        type: String = "",
        country: String = "",
        color: String = "",
    ): MangasPage {
        val builder = "$baseUrl/api/contents".toHttpUrl().newBuilder()
            .addQueryParameter("page", page.toString())
            .addQueryParameter("per_page", PER_PAGE.toString())
            .addQueryParameter("orderBy", orderBy)
        if (query.isNotBlank()) builder.addQueryParameter("q", query)
        genreIds.forEach { builder.addQueryParameter("genre[]", it.toString()) }
        if (status.isNotBlank()) builder.addQueryParameter("status", status)
        if (type.isNotBlank()) builder.addQueryParameter("type", type)
        if (country.isNotBlank()) builder.addQueryParameter("country", country)
        if (color.isNotBlank()) builder.addQueryParameter("color", color)
        val json = apiGet(builder.build().toString())
        val data = json.optJSONArray("data") ?: JSONArray()
        val mangas = (0 until data.length()).mapNotNull { i ->
            data.optJSONObject(i)?.let { parseManga(it) }
        }
        // Regression 29 Dec 2026: the API names this object
        // "paginator" (not "pagination") and caps per_page at 25, so
        // PER_PAGE=40 + the old key made hasNext always false and
        // Terbaru/Populer stopped after one page (25 titles).
        val pagination = json.optJSONObject("paginator")
            ?: json.optJSONObject("pagination")
        val lastPage = pagination?.let {
            listOf("last_page", "lastPage", "total_pages", "totalPages")
                .firstNotNullOfOrNull { key -> it.optInt(key, 0).takeIf { v -> v > 0 } }
        }
        val hasNext = if (lastPage != null) page < lastPage else mangas.size >= PER_PAGE
        return MangasPage(mangas, hasNext)
    }

    private fun parseManga(item: JSONObject): SManga? {
        val slug = item.optText("slug").orEmpty()
        val title = item.optText("title").orEmpty()
        if (slug.isBlank() || title.isBlank()) return null
        return SManga.create().apply {
            url = "/comic/$slug"
            this.title = title
            thumbnail_url = absolute(item.optText("cover").orEmpty())
            status = parseStatus(item.optText("status").orEmpty())
            genre = listOfNotNull(
                countryName(item.optText("country_id").orEmpty()),
                if (item.optBoolean("color")) "Berwarna" else null,
                if (item.optBoolean("hot")) "Hot" else null,
            ).joinToString().ifBlank { null }
            initialized = false
        }
    }

    private fun countryName(code: String): String? = when (code.uppercase(Locale.ROOT)) {
        "JP" -> "Manga"
        "CN" -> "Manhua"
        "KR" -> "Manhwa"
        "ID" -> "Komik Indonesia"
        else -> null
    }

    private fun parseStatus(text: String): Int = when {
        text.contains("ongoing", true) -> SManga.ONGOING
        text.contains("completed", true) || text.contains("complete", true) -> SManga.COMPLETED
        text.contains("hiatus", true) -> SManga.ON_HIATUS
        text.contains("cancel", true) || text.contains("dropped", true) -> SManga.CANCELLED
        else -> SManga.UNKNOWN
    }

    private fun absolute(path: String): String? = when {
        path.isBlank() -> null
        path.startsWith("http") -> path
        path.startsWith("/") -> baseUrl + path
        else -> "$baseUrl/$path"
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
        val json = apiGet("$baseUrl/api/comic/$slug")
        val data = json.optJSONObject("data")
            ?: throw IOException("Detail tidak ditemukan / comic not found — ${manga.url}")
        val details = if (fetchDetails) {
            SManga.create().apply {
                url = manga.url
                title = data.optText("title").orEmpty().ifBlank { manga.title }
                thumbnail_url = absolute(data.optText("cover").orEmpty()) ?: manga.thumbnail_url
                author = data.optText("author").orEmpty().ifBlank { null }
                description = listOfNotNull(
                    data.optText("sinopsis").orEmpty().ifBlank { null },
                    data.optText("alternative_name").orEmpty().ifBlank { null }
                        ?.let { "Judul alternatif: $it" },
                    data.optDouble("rating", 0.0).takeIf { it > 0 }
                        ?.let { "Rating: $it" },
                ).joinToString("\n\n").ifBlank { null }
                val genres = data.optJSONArray("genres") ?: JSONArray()
                genre = (0 until genres.length()).mapNotNull { i ->
                    genres.optJSONObject(i)?.optText("name").orEmpty()?.ifBlank { null }
                }.plus(listOfNotNull(countryName(data.optText("country_id").orEmpty())))
                    .distinct().joinToString().ifBlank { null }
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
                val chapterSlug = ch.optText("slug").orEmpty()
                if (chapterSlug.isBlank()) return@mapNotNull null
                val number = ch.optText("number").orEmpty()
                SChapter.create().apply {
                    url = "/view/$chapterSlug"
                    name = ch.optText("title").orEmpty().ifBlank {
                        if (number.isNotBlank()) "Chapter $number" else chapterSlug
                    }
                    chapter_number = number.toFloatOrNull() ?: -1f
                    date_upload = chapterDate(ch)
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

    private fun chapterDate(ch: JSONObject): Long {
        val created = ch.optJSONObject("created_at") ?: ch.optJSONObject("updated_at")
        val seconds = created?.optLong("time", 0L) ?: 0L
        return if (seconds > 0) seconds * 1000 else 0L
    }

    // ------------------------------------------------------------------
    // Reader
    // ------------------------------------------------------------------

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val chapterSlug = chapter.url.trimEnd('/').substringAfterLast('/')
        val json = apiGet("$baseUrl/api/v/$chapterSlug")
        val images = json.optJSONObject("data")?.optJSONArray("images") ?: JSONArray()
        val urls = (0 until images.length()).mapNotNull { i ->
            absolute(images.optText(i).orEmpty())
        }
        if (urls.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        return urls.mapIndexed { index, imageUrl -> Page(index, getChapterUrl(chapter), imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    // ------------------------------------------------------------------
    // HTTP with the site's visit token (X-WM-Visit). The token is
    // fetched from /api/visit-token and cached until shortly before
    // it expires; a failed call refreshes it once and retries, which
    // is what the web app does on X-WM-Visit-Error.
    // ------------------------------------------------------------------

    @Volatile
    private var visitToken: String? = null

    @Volatile
    private var visitTokenExpiresAt: Long = 0L

    private suspend fun fetchVisitToken(): String {
        val body = client.newCall(GET("$baseUrl/api/visit-token", headers))
            .awaitSuccessRetry().use { it.body.string() }
        val json = JSONObject(body)
        val token = json.optText("token").orEmpty()
        if (token.isBlank()) throw IOException("Token kunjungan kosong / empty visit token")
        visitToken = token
        visitTokenExpiresAt = json.optLong("expires_at", 0L)
        return token
    }

    private suspend fun currentVisitToken(forceRefresh: Boolean = false): String {
        val cached = visitToken
        val nowSeconds = System.currentTimeMillis() / 1000
        if (!forceRefresh && cached != null && visitTokenExpiresAt - nowSeconds > 300) {
            return cached
        }
        return fetchVisitToken()
    }

    private suspend fun apiGet(url: String): JSONObject {
        var lastError: Exception? = null
        for (attempt in 0..1) {
            try {
                val token = currentVisitToken(forceRefresh = attempt > 0)
                val requestHeaders = headers.newBuilder()
                    .set("X-WM-Visit", token)
                    .build()
                val body = client.newCall(GET(url, requestHeaders))
                    .awaitSuccessRetry().use { it.body.string() }
                return try {
                    JSONObject(body)
                } catch (e: Exception) {
                    throw IOException("Respons bukan JSON / non-JSON response — $url", e)
                }
            } catch (e: IOException) {
                if (e.message?.contains("bukan JSON") == true) throw e
                lastError = e
            }
        }
        throw IOException(
            "HTTP gagal / request failed: ${lastError?.message} — $url",
            lastError,
        )
    }

    companion object {
        private const val PER_PAGE = 25

        // Numeric genre ids + names from GET /api/contents/genres
        // (86 genres, fetched 27 Dec 2026).
        private val GENRES = listOf(
            344 to "4-Koma", 13 to "Action", 2279 to "Adult", 4 to "Adventure", 1494 to "Anthology", 5 to "Comedy", 2028 to "Comedy. Ecchi", 54 to "Cooking", 856 to "Crime", 1306 to "Crossdressing", 1318 to "Demon", 64 to "Demons", 6 to "Drama", 14 to "Ecchi", 1837 to "Ecchi. Comedy", 7 to "Fantasy", 36 to "Game", 149 to "Gender Bender", 157 to "Genderswap", 1843 to "genre drama", 1579 to "Ghosts", 56 to "Gore", 812 to "Gyaru", 17 to "Harem", 44 to "Historical", 211 to "Horror", 20 to "Isekai", 742 to "Isekai Action", 164 to "Josei", 5917 to "Long Strip", 65 to "Magic", 1527 to "Magical Girls", 268 to "Manga", 32 to "Manhua", 754 to "Martial Art", 8 to "Martial arts", 22 to "Mecha", 704 to "Medical", 1576 to "Military", 2994 to "mons", 1744 to "Monster", 1714 to "Monster girls", 91 to "Monsters", 457 to "Music", 30 to "Mystery", 2956 to "Ninja", 5002 to "Novel", 1501 to "Office Workers", 405 to "Oneshot", 2894 to "Philosophical", 2148 to "Police", 313 to "Project", 23 to "Psychological", 5476 to "Regression", 57 to "Reincarnation", 1532 to "Reverse Harem", 15 to "Romance", 102 to "School", 9 to "School life", 33 to "Sci fi", 18 to "Seinen", 1525 to "SeinenAction", 1070 to "Shotacon", 110 to "Shoujo", 113 to "Shoujo Ai", 10 to "Shounen", 776 to "Si-fi", 11 to "Slice of Life", 586 to "Smut", 103 to "Sports", 274 to "Super Power", 34 to "Supernatural", 2794 to "Survival", 181 to "Suspense", 3088 to "System", 170 to "Thriller", 1592 to "Time Travel", 92 to "Tragedy", 1050 to "Urban", 160 to "Vampire", 1093 to "Video Games", 2831 to "Villainess", 2490 to "Virtual Reality", 486 to "Webtoons", 357 to "Yuri", 377 to "Zombies",
        )
    }
}
