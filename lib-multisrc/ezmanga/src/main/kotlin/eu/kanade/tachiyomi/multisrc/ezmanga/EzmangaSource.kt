package eu.kanade.tachiyomi.multisrc.ezmanga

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
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * EZmanga (https://ezmanga.org) dedicated parser, 29 Dec 2026.
 *
 * The generic engine scraped the Angular series page, whose chapter
 * rows are "Chapter 37" + a separate date span; it glued them into
 * "Chapter 37 Aug 16 2", only saw the first rendered rows (29 chapters
 * missing) plus a numberless "Read First", and dated everything today
 * (user screenshot 29 Dec 2026 06:14 WITA).
 *
 * Adapted from the upstream Keiyoushi EZmanga/EZManhwa parser
 * (Apache-2.0): the site JSON API at https://vapi.ezmanga.org/api/v1
 *  - Latest/Popular: GET /series?page=&perPage=20&sort=latest|popular
 *  - Search: GET /series/search?page=&perPage=20&q=
 *  - Detail: GET /series/<slug>
 *  - Chapters: GET /series/<slug>/chapters?page=&perPage=100&sort=desc
 *    (all pages; number/title/createdAt/becameFreeAt/requiresPurchase)
 *  - Reader: GET /series/<slug>/chapters/<chapterSlug> -> images[]
 * Verified live 29 Dec 2026 via impit_tls + phone proxy (VM egress is
 * Cloudflare-WAF 403 on ezmanga.org): latest/popular/search cards,
 * screenshot title detail with all 60 chapters (37 free dated
 * 2026-08-16 becameFreeAt, locked 49-60 marked), reader chapter 37
 * 10 page images HTTP 200. Locked chapters stay listed with a lock
 * mark; opening one gives an honest purchase/WebView error, never
 * automated. No desktop UA override, so the WebView clearance cookie
 * stays valid. versionId = 2, host-locked, own icon.
 */
abstract class EzmangaSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "EZmanga"
    override val lang = "en"
    override val baseUrl = "https://ezmanga.org"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept", "application/json, text/plain, */*")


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

    private class SelectFilter(
        name: String,
        private val options: List<Pair<String, String>>,
    ) : eu.kanade.tachiyomi.source.model.Filter.Select<String>(
        name,
        options.map { it.first }.toTypedArray(),
    ) {
        val value: String get() = options[state].second
    }


    private class GenreGroup : CheckGroup(
        "Genre",
        listOf(
            "Action" to "action", "Adventure" to "adventure", "All Ages" to "all-ages",
            "another world" to "another-world", "Comedy" to "comedy", "crossdressing" to "crossdressing",
            "dr" to "dr", "Drama" to "drama", "elf" to "elf",
            "emale cartoon" to "emale-cartoon", "Fantasy" to "fantasy", "full color" to "full-color",
            "Game World" to "game-world", "Gender Bender" to "gender-bender", "GORE" to "gore",
            "Historical" to "historical", "Horror" to "horror", "Isekai" to "isekai",
            "Josei" to "josei", "love affair" to "love-affair", "Magic" to "magic",
            "manhwa" to "manhwa", "Martial Arts" to "martial-arts", "Modern" to "modern",
            "Mystery" to "mystery", "Psychological" to "psychological", "pure" to "pure",
            "Regression" to "regression", "revenge" to "revenge", "Romance" to "romance",
            "Royalty" to "royalty", "School Life" to "school-life", "Science Fiction" to "science-fiction",
            "shoujo" to "shoujo", "Slice of Life" to "slice-of-life", "Sports" to "sports",
            "Supernatural" to "supernatural", "Thriller" to "thriller", "Webtoon" to "webtoon",
            "white cat" to "white-cat",
        ),
    )

    override fun getFilterList(): FilterList = FilterList(
        GenreGroup(),
        SelectFilter(
            "Status",
            listOf(
                "All" to "", "Ongoing" to "ONGOING",
                "Completed" to "COMPLETED",
            ),
        ),
        SelectFilter(
            "Type",
            listOf(
                "All" to "", "Manhwa" to "MANHWA",
                "Manhua" to "MANHUA",
            ),
        ),
        SelectFilter(
            "Sort",
            listOf(
                "Latest" to "latest", "Popular" to "popular",
            ),
        ),
    )

    override suspend fun getPopularManga(page: Int): MangasPage =
        seriesList("$API/series?page=$page&perPage=$PAGE_SIZE&sort=popular", "Populer")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        seriesList("$API/series?page=$page&perPage=$PAGE_SIZE&sort=latest", "Terbaru")

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        // Checklist AND 31 Dec 2026: server genre= satu saja
        // (koma 0, repeat 400), jadi iris daftar tiap genre
        // client-side. perPage=100 terbukti (romance 695 =
        // 7 halaman); cap 10 halaman/genre, cache 10 menit.
        // Status/type/sort gabung server terbukti:
        // romance+ONGOING 695->493, +MANHWA 692, sort popular.
        // Query teks + genre: endpoint search menolak genre
        // (400) dan series menolak q, jadi error terlihat
        // bila keduanya dipakai, tidak dibuang senyap.
        val genres = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.values.orEmpty()
        val selects = filters.filterIsInstance<SelectFilter>()
        val status = selects.getOrNull(0)?.value.orEmpty()
        val type = selects.getOrNull(1)?.value.orEmpty()
        val sort = selects.getOrNull(2)?.value
            ?.takeIf { it.isNotBlank() } ?: "latest"
        val q = query.trim()
        if (q.isNotBlank()) {
            if (genres.isNotEmpty() || status.isNotBlank() ||
                type.isNotBlank()
            ) {
                throw IOException(
                    "Kosongkan pencarian untuk memakai filter " +
                        "genre/status/type / clear search to use filters",
                )
            }
            val url = "$API/series/search".toHttpUrl().newBuilder()
                .addQueryParameter("page", page.toString())
                .addQueryParameter("perPage", PAGE_SIZE.toString())
                .addQueryParameter("q", q)
                .build().toString()
            return seriesList(url, "cari: $q")
        }
        if (genres.size <= 1) {
            val builder = "$API/series".toHttpUrl().newBuilder()
                .addQueryParameter("page", page.toString())
                .addQueryParameter("perPage", PAGE_SIZE.toString())
                .addQueryParameter("sort", sort)
            genres.firstOrNull()?.let {
                builder.addQueryParameter("genre", it)
            }
            if (status.isNotBlank()) {
                builder.addQueryParameter("status", status)
            }
            if (type.isNotBlank()) {
                builder.addQueryParameter("type", type)
            }
            return seriesList(builder.build().toString(), "filter")
        }
        val key = (genres + status + type + sort).joinToString("|")
        val now = System.currentTimeMillis()
        val cached = intersectCache
        val all = if (cached != null && cached.first == key &&
            now - cached.third < 600_000L
        ) {
            cached.second
        } else {
            var result: List<SManga>? = null
            for (genre in genres) {
                val items = mutableListOf<SManga>()
                var p = 1
                var totalPages = 1
                while (p <= totalPages && p <= 10) {
                    val builder = "$API/series".toHttpUrl().newBuilder()
                        .addQueryParameter("page", p.toString())
                        .addQueryParameter("perPage", "100")
                        .addQueryParameter("sort", sort)
                        .addQueryParameter("genre", genre)
                    if (status.isNotBlank()) {
                        builder.addQueryParameter("status", status)
                    }
                    if (type.isNotBlank()) {
                        builder.addQueryParameter("type", type)
                    }
                    val json = fetchJson(builder.build().toString())
                    items += parseSeries(json.optJSONArray("data"))
                    totalPages = json.optInt("totalPages", p)
                    p++
                }
                val deduped = items.distinctBy { it.url }
                result = if (result == null) {
                    deduped
                } else {
                    val urls = deduped.map { it.url }.toSet()
                    result.filter { it.url in urls }
                }
                if (result.isEmpty()) break
            }
            val final = result.orEmpty()
            intersectCache = Triple(key, final, now)
            final
        }
        val from = (page - 1) * PAGE_SIZE
        if (from >= all.size) return MangasPage(emptyList(), false)
        val slice = all.subList(from, minOf(from + PAGE_SIZE, all.size))
        return MangasPage(slice, from + PAGE_SIZE < all.size)
    }

    private var intersectCache: Triple<String, List<SManga>, Long>? = null

    private suspend fun seriesList(url: String, what: String): MangasPage {
        val json = fetchJson(url)
        val mangas = parseSeries(json.optJSONArray("data"))
        if (mangas.isEmpty()) {
            throw IOException("Tidak ada judul / no titles — $name $what")
        }
        val current = json.optInt("current", 1)
        val totalPages = json.optInt("totalPages", current)
        return MangasPage(mangas, current < totalPages)
    }

    private fun parseSeries(list: JSONArray?): List<SManga> {
        if (list == null) return emptyList()
        return (0 until list.length()).mapNotNull { index ->
            val item = list.optJSONObject(index) ?: return@mapNotNull null
            if (item.optText("type") == "NOVEL") return@mapNotNull null
            val slug = item.optText("slug") ?: return@mapNotNull null
            val title = item.optText("title")?.trim()
                ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = "/series/$slug"
                manga.thumbnail_url = item.optText("cover")
            }
        }.distinctBy { it.url }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val slug = slugOf(manga.url)
        val details = if (fetchDetails) {
            val data = fetchJson("$API/series/$slug")
            SManga.create().also { created ->
                created.url = manga.url
                created.title = data.optText("title")?.trim()
                    ?.takeIf { it.isNotBlank() } ?: manga.title
                created.thumbnail_url = data.optText("cover")
                    ?: manga.thumbnail_url
                created.author = data.optText("author")?.trim()
                    ?.takeIf { it.isNotBlank() }
                created.artist = data.optText("artist")?.trim()
                    ?.takeIf { it.isNotBlank() }
                created.genre = namesOf(data.optJSONArray("genres"))
                val alt = data.optText("alternativeTitles")?.trim()
                    ?.takeIf { it.isNotBlank() }
                created.description = listOfNotNull(
                    data.optText("description")?.let {
                        Jsoup.parseBodyFragment(it).body().text()
                            .takeIf { text -> text.isNotBlank() }
                    },
                    alt?.let { "Alt: $it" },
                ).joinToString("\n\n").takeIf { it.isNotBlank() }
                created.status = when (data.optText("status")) {
                    "ONGOING", "MASS_RELEASED" -> SManga.ONGOING
                    "COMPLETED" -> SManga.COMPLETED
                    "DROPPED" -> SManga.CANCELLED
                    "HIATUS" -> SManga.ON_HIATUS
                    else -> SManga.UNKNOWN
                }
            }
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

    private suspend fun fetchChapters(slug: String): List<SChapter> {
        val chapters = mutableListOf<SChapter>()
        var page = 1
        var totalPages = 1
        while (page <= totalPages) {
            val json = fetchJson(
                "$API/series/$slug/chapters?page=$page&perPage=100&sort=desc",
            )
            totalPages = json.optInt("totalPages", 1).coerceAtLeast(1)
            val data = json.optJSONArray("data")
            if (data != null) {
                for (index in 0 until data.length()) {
                    val item = data.optJSONObject(index) ?: continue
                    parseChapter(slug, item)?.let { chapters += it }
                }
            }
            page++
        }
        if (chapters.isEmpty()) {
            throw IOException(
                "Tidak ada bab / no chapters — $baseUrl/series/$slug",
            )
        }
        // API is newest-first; keep that, de-duplicated by URL.
        return chapters.distinctBy { it.url }
    }

    private fun parseChapter(slug: String, item: JSONObject): SChapter? {
        val chapterSlug = item.optText("slug") ?: return null
        val number = item.optDouble("number", Double.NaN)
        val numStr = when {
            number.isNaN() -> chapterSlug.removePrefix("chapter-")
                .takeIf { it.toDoubleOrNull() != null }
            number % 1.0 == 0.0 -> number.toInt().toString()
            else -> number.toString()
        }
        val title = item.optText("title")?.trim()
            ?.takeIf { it.isNotBlank() }
        val baseName = when {
            numStr == null -> title ?: "Chapter"
            title == null || title == numStr -> "Chapter $numStr"
            title.startsWith("Chapter", ignoreCase = true) -> title
            else -> "Chapter $numStr - $title"
        }
        val locked = item.optBoolean("requiresPurchase", false)
        return SChapter.create().also { chapter ->
            chapter.url = "/series/$slug/$chapterSlug"
            chapter.name = if (locked) "🔒 $baseName" else baseName
            chapter.chapter_number =
                (numStr?.toFloatOrNull() ?: -1f)
            chapter.date_upload = parseDate(
                item.optText("becameFreeAt") ?: item.optText("createdAt"),
            )
        }
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        // /series/<slug>/<chapterSlug>
        val parts = chapter.url.trim('/').split('/')
        val slug = parts.getOrNull(1)
            ?: throw IOException("Bab tidak ditemukan / chapter not found — ${chapter.url}")
        val chapterSlug = parts.getOrNull(2)
            ?: throw IOException("Bab tidak ditemukan / chapter not found — ${chapter.url}")
        val data = fetchJson("$API/series/$slug/chapters/$chapterSlug")
        if (data.optBoolean("requiresPurchase", false)) {
            throw IOException(
                "Bab terkunci/berbayar / chapter locked (purchase) — " +
                    "login/beli di WebView / log in via WebView: " +
                    "$baseUrl${chapter.url}",
            )
        }
        val array = data.optJSONArray("images")
        val images = if (array == null) {
            emptyList()
        } else {
            (0 until array.length()).mapNotNull { index ->
                val image = array.optJSONObject(index)
                    ?: return@mapNotNull null
                val url = image.optText("url") ?: return@mapNotNull null
                image.optInt("order", index) to url
            }.sortedBy { it.first }.map { it.second }.distinct()
        }
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "buka chapter di WebView / open in WebView: " +
                    "$baseUrl${chapter.url}",
            )
        }
        return images.mapIndexed { i, imageUrl ->
            Page(i, baseUrl + chapter.url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private fun slugOf(url: String): String =
        url.trim('/').split('/').getOrNull(1)?.takeIf { it.isNotBlank() }
            ?: throw IOException("Judul tidak ditemukan / title not found — $url")

    private fun namesOf(array: JSONArray?): String? {
        if (array == null) return null
        return (0 until array.length())
            .mapNotNull { array.optJSONObject(it)?.optText("name") }
            .distinct().joinToString()
            .takeIf { it.isNotBlank() }
    }

    private fun parseDate(value: String?): Long {
        if (value.isNullOrBlank()) return 0L
        for (pattern in DATE_PATTERNS) {
            try {
                val format = SimpleDateFormat(pattern, Locale.ENGLISH)
                format.timeZone = TimeZone.getTimeZone("UTC")
                return format.parse(value)?.time ?: continue
            } catch (e: Exception) {
                continue
            }
        }
        return 0L
    }

    private suspend fun fetchJson(url: String): JSONObject {
        val body = try {
            client.newCall(GET(url, headers))
                .awaitSuccessRetry()
                .use { it.body.string() }
        } catch (e: IOException) {
            throw IOException(
                "HTTP gagal / request failed: ${e.message} — " +
                    "kalau verifikasi, buka WebView dulu / " +
                    "if challenged, open WebView first: $baseUrl",
                e,
            )
        }
        return try {
            JSONObject(body)
        } catch (e: Exception) {
            throw IOException(
                "Respons bukan JSON / not JSON (verifikasi?) — " +
                    "buka WebView dulu / open WebView first: $baseUrl",
                e,
            )
        }
    }

    companion object {
        private const val API = "https://vapi.ezmanga.org/api/v1"
        private const val PAGE_SIZE = 20
        private val DATE_PATTERNS = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
        )
    }
}
