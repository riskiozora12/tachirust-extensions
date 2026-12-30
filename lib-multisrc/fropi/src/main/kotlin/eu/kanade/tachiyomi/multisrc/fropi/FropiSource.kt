package eu.kanade.tachiyomi.multisrc.fropi

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.multisrc.hostlock.optText
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Headers
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Fropi (https://fropi.net) dedicated parser, 29 Dec 2026.
 *
 * User screenshot 29 Dec 2026 06:17 WITA: chapter names had the
 * date glued on ("Chapter 90 07.12.2026"), every date showed
 * "Hari Ini", and 83 of 93 chapters were missing. Cause: the
 * generic engine scraped the Next.js detail page, whose SSR only
 * renders the newest ~10 chapter cards (name span + date span
 * concatenated, date never parsed).
 *
 * This parser uses the site's own JSON API (found in its JS
 * bundle, baseUrl "/api"), verified live 29 Dec 2026:
 *  - Popular: GET /api/v1/series?sort=popularity&limit=24
 *    Latest:  GET /api/v1/series?sort=updated&limit=24
 *    Search:  GET /api/v1/series?q=<query>&limit=24
 *    Cursor pagination via nextCursor / ?cursor=.
 *  - Detail: GET /api/v1/series/<slug> (title, cover, authors,
 *    artists, genres, status, description).
 *  - Chapters: GET /api/v1/series/<slug>/chapters, 50 per page,
 *    follow nextCursor until null (93 chapters on the screenshot
 *    title, chapter 90 publishedAt 2026-12-07). Clean name
 *    "Chapter 90", real upload date from publishedAt, locked
 *    chapters marked with a lock.
 *  - Reader: GET /api/v1/series/<slug>/chapters/<chapterId>,
 *    pages[].url (21 pages on chapter 90). The chapter id rides
 *    in the URL fragment so WebView still opens the normal
 *    /series/<slug>/chapter-<number> page; old generic-engine
 *    chapter URLs without a fragment are resolved by number.
 * Cover/page CDN (m1.relay-core.com) answers 403 without a
 * fropi.net Referer and 200 with it, so headersBuilder sets it.
 * No User-Agent override. versionId = 2, host-locked, own icon.
 *
 * Audit putaran 3 HIGH-1 (29 Dec 2026): cursor pages are cached
 * per listing params, so scrolling to page N costs N requests
 * total, not 1+2+...+N. A page past the end returns empty
 * instead of repeating the last page.
 */
// Compile-check trigger after parallel settings fix, 29 Dec 2026.
abstract class FropiSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Fropi"
    override val lang = "en"
    override val baseUrl = "https://fropi.net"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept", "application/json")
        .set("Accept-Language", "en-US,en;q=0.9")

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
        "Genre",
        listOf(
            "Romance" to "Romance", "Fantasy" to "Fantasy", "Shoujo" to "Shoujo",
            "Drama" to "Drama", "Josei" to "Josei", "Comedy" to "Comedy",
            "Historical" to "Historical", "Smut" to "Smut", "Supernatural" to "Supernatural",
            "School Life" to "School Life", "Slice of Life" to "Slice of Life", "Adult" to "Adult",
            "Action" to "Action", "Psychological" to "Psychological", "Mature" to "Mature",
            "Mystery" to "Mystery", "Tragedy" to "Tragedy", "Adventure" to "Adventure",
            "Harem" to "Harem", "Martial Arts" to "Martial Arts", "Gender Bender" to "Gender Bender",
            "Horror" to "Horror", "Shoujo Ai" to "Shoujo Ai", "Yuri" to "Yuri",
            "Shounen Ai" to "Shounen Ai", "Seinen" to "Seinen", "Shounen" to "Shounen",
            "로맨스" to "로맨스", "눈물샘자극" to "눈물샘자극", "후회물" to "후회물",
            "고자극로맨스" to "고자극로맨스", "선결혼후연애" to "선결혼후연애", "로판" to "로판",
            "소설원작" to "소설원작",
        ),
    )

    private class SelectFilter(
        name: String,
        private val options: List<Pair<String, String>>,
    ) : eu.kanade.tachiyomi.source.model.Filter.Select<String>(
        name,
        options.map { it.first }.toTypedArray(),
    ) {
        val value: String get() = options[state].second
    }

    override fun getFilterList(): FilterList = FilterList(
        eu.kanade.tachiyomi.source.model.Filter.Header(
            "Multi genre disaring AND dari data genre API " +
                "(genre= server satu saja, terbukti " +
                "31 Dec 2026: Action 13, Horror 4 judul)",
        ),
        GenreGroup(),
        SelectFilter(
            "Status",
            listOf(
                "All" to "", "Ongoing" to "ongoing",
                "Completed" to "completed", "Hiatus" to "hiatus",
            ),
        ),
        SelectFilter(
            "Type",
            listOf(
                "All" to "", "Manhwa" to "manhwa",
                "Manga" to "manga", "Manhua" to "manhua",
            ),
        ),
        SelectFilter(
            "Sort",
            listOf(
                "Popular" to "popularity", "Latest" to "updated",
            ),
        ),
    )


    private fun resolveUrl(raw: String?): String? {
        val url = raw?.trim()?.ifEmpty { null } ?: return null
        return when {
            url.startsWith("http") -> url
            url.startsWith("//") -> "https:$url"
            url.startsWith("/") -> baseUrl + url
            else -> "$baseUrl/$url"
        }
    }


    override suspend fun getPopularManga(page: Int): MangasPage =
        listing(page, "sort=popularity")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing(page, "sort=updated")

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        // Checklist AND 31 Dec 2026: genre=<Inggris> server
        // terbukti (Action 13, Horror 4, Romance halaman
        // pertama memang semua Romance), koma/repeat/array
        // diabaikan server. Item API memuat genres[], jadi
        // multi disaring client dari daftar genre pertama
        // (limit=50, maks 12 fetch, katalog 338 judul).
        // status/type/sort/q gabung server terbukti.
        val genres = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.values.orEmpty()
        val selects = filters.filterIsInstance<SelectFilter>()
        val status = selects.getOrNull(0)?.value.orEmpty()
        val type = selects.getOrNull(1)?.value.orEmpty()
        val sort = selects.getOrNull(2)?.value
            ?.takeIf { it.isNotBlank() } ?: "popularity"
        fun enc(v: String) = URLEncoder.encode(v, "UTF-8")
        val baseParams = buildString {
            append("sort=").append(sort)
            if (query.isNotBlank()) {
                append("&q=").append(enc(query.trim()))
            }
            if (status.isNotBlank()) append("&status=").append(status)
            if (type.isNotBlank()) append("&type=").append(type)
        }
        if (genres.size <= 1) {
            val params = baseParams + genres.firstOrNull()
                ?.let { "&genre=" + enc(it) }.orEmpty()
            return listing(page, params, emptyIsError = false)
        }
        if (genres.size > 12) {
            throw IOException(
                "Maksimal 12 genre sekaligus / max 12 genres",
            )
        }
        val key = baseParams + "|" + genres.joinToString("|")
        val now = System.currentTimeMillis()
        val cached = intersectCache
        val all = if (cached != null && cached.first == key &&
            now - cached.third < 600_000L
        ) {
            cached.second
        } else {
            val collected = mutableListOf<SManga>()
            var cursor: String? = null
            var fetches = 0
            while (fetches < 12) {
                val url = "$baseUrl/api/v1/series?limit=50&" +
                    baseParams + "&genre=" + enc(genres[0]) +
                    (cursor?.let { "&cursor=" + enc(it) } ?: "")
                val json = fetchJson(url)
                val items = json.optJSONArray("items") ?: JSONArray()
                for (i in 0 until items.length()) {
                    val item = items.optJSONObject(i) ?: continue
                    val itemGenres = item.optJSONArray("genres")
                        ?.let { arr ->
                            (0 until arr.length())
                                .mapNotNull { arr.optText(it) }
                        }.orEmpty()
                    if (!itemGenres.containsAll(genres)) continue
                    val slug = item.optText("slug") ?: continue
                    val title = item.optText("title") ?: continue
                    collected += SManga.create().also { manga ->
                        manga.title = title
                        manga.url = "/series/$slug"
                        manga.thumbnail_url = resolveUrl(
                            item.optJSONObject("cover")
                                ?.optText("url"),
                        )
                        manga.genre = itemGenres.joinToString()
                    }
                }
                fetches++
                cursor = json.optText("nextCursor")
                    ?.takeIf { it != cursor }
                if (cursor == null) break
            }
            val deduped = collected.distinctBy { it.url }
            intersectCache = Triple(key, deduped, now)
            deduped
        }
        val from = (page - 1) * 24
        if (from >= all.size) return MangasPage(emptyList(), false)
        val slice = all.subList(from, minOf(from + 24, all.size))
        return MangasPage(slice, from + 24 < all.size)
    }

    private var intersectCache: Triple<String, List<SManga>, Long>? = null

    // The API paginates by cursor, the host by page number.
    // Fetched pages are cached per params (audit HIGH-1): page N
    // after 1..N-1 costs one request, a repeat costs none, and
    // only a cold jump walks cursors from the deepest cached
    // page. Raw slug/title/cover triples are cached, not SManga
    // instances the host may mutate.
    private class CachedPage(
        val items: List<Triple<String, String, String?>>,
        val nextCursor: String?,
    )

    private class CachedListing {
        val pages = mutableListOf<CachedPage>()
        var fetchedAtMs = 0L
    }

    private val listingMutex = Mutex()
    private val listingCache =
        LinkedHashMap<String, CachedListing>()

    private suspend fun listing(
        page: Int,
        params: String,
        emptyIsError: Boolean = true,
    ): MangasPage =
        listingMutex.withLock {
            val wanted = page.coerceAtLeast(1)
            val entry = listingCache.getOrPut(params) { CachedListing() }
            val pages = entry.pages
            // Freshness: a page-1 request after the TTL refetches
            // (Latest must not serve a stale first page forever);
            // deeper pages keep serving the cached walk so an
            // in-progress scroll stays consistent.
            val now = System.currentTimeMillis()
            if (wanted == 1 && pages.isNotEmpty() &&
                now - entry.fetchedAtMs > LISTING_TTL_MS
            ) {
                pages.clear()
            }
            if (pages.isEmpty()) entry.fetchedAtMs = now
            // Bound memory: keep the 8 most recent listings
            // (popular/latest plus a few searches).
            while (listingCache.size > 8) {
                val eldest = listingCache.keys.firstOrNull { it != params }
                    ?: break
                listingCache.remove(eldest)
            }
            while (pages.size < wanted) {
                val cursor = pages.lastOrNull()?.nextCursor
                if (pages.isNotEmpty() && cursor == null) break
                val url = "$baseUrl/api/v1/series?limit=24&$params" +
                    (cursor?.let {
                        "&cursor=" + URLEncoder.encode(it, "UTF-8")
                    } ?: "")
                val json = fetchJson(url)
                val items = json.optJSONArray("items") ?: JSONArray()
                val parsed = (0 until items.length()).mapNotNull { i ->
                    val item = items.optJSONObject(i)
                        ?: return@mapNotNull null
                    val slug = item.optText("slug")
                        ?: return@mapNotNull null
                    val title = item.optText("title")
                        ?: return@mapNotNull null
                    Triple(
                        slug,
                        title,
                        item.optJSONObject("cover")?.optText("url"),
                    )
                }.distinctBy { it.first }
                // A cursor that does not advance would loop
                // forever on the next page request: treat as end.
                val next = json.optText("nextCursor")
                    ?.takeIf { it != cursor }
                pages += CachedPage(parsed, next)
            }
            val cached = pages.getOrNull(wanted - 1)
                ?: return@withLock MangasPage(emptyList(), false)
            if (cached.items.isEmpty() && wanted == 1 && emptyIsError) {
                throw IOException("Tidak ada hasil / no results — $name")
            }
            val mangas = cached.items.map { (slug, title, cover) ->
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = "/series/$slug"
                    manga.thumbnail_url = resolveUrl(cover)
                }
            }
            MangasPage(mangas, cached.nextCursor != null)
        }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val slug = manga.url.substringAfter("/series/")
            .substringBefore("/").substringBefore("#")
        val details = if (fetchDetails) {
            val json = fetchJson("$baseUrl/api/v1/series/$slug")
            SManga.create().also { created ->
                created.url = "/series/$slug"
                created.title = json.optText("title") ?: manga.title
                created.thumbnail_url = resolveUrl(
                    json.optJSONObject("cover")?.optText("url"),
                ) ?: manga.thumbnail_url
                created.author = json.stringList("authors")
                created.artist = json.stringList("artists")
                created.description = json.optText("description")
                created.genre = listOfNotNull(
                    json.stringList("genres"),
                    json.stringList("tags"),
                ).joinToString().takeIf { it.isNotBlank() }
                created.status = when (json.optText("status")?.lowercase()) {
                    "ongoing" -> SManga.ONGOING
                    "completed", "complete" -> SManga.COMPLETED
                    "hiatus" -> SManga.ON_HIATUS
                    "cancelled", "canceled", "dropped" -> SManga.CANCELLED
                    else -> SManga.UNKNOWN
                }
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            fetchAllChapters(slug)
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    private suspend fun fetchAllChapters(slug: String): List<SChapter> {
        val result = mutableListOf<SChapter>()
        var cursor: String? = null
        // 50 chapters per page; cap at 200 pages (10000 chapters),
        // and stop if the cursor stops advancing (LOW-5).
        val seenCursors = mutableSetOf<String>()
        for (page in 1..200) {
            val url = "$baseUrl/api/v1/series/$slug/chapters" +
                (cursor?.let { "?cursor=" + URLEncoder.encode(it, "UTF-8") } ?: "")
            val json = fetchJson(url)
            val items = json.optJSONArray("items") ?: JSONArray()
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                val id = item.optText("id") ?: continue
                // MED-5: number may be a string "10.5"; never drop
                // the chapter for an unparseable number.
                val number = item.optDouble("number", Double.NaN)
                    .takeIf { !it.isNaN() }
                    ?: item.optText("number")?.toDoubleOrNull()
                    ?: -1.0
                val locked = item.optJSONObject("access")
                    ?.optBoolean("locked", false) ?: false
                val chapterTitle = item.optText("title")
                result += SChapter.create().also { chapter ->
                    chapter.url = "/series/$slug/chapter-" +
                        formatNumber(number) + "#" + id
                    chapter.name = (if (locked) "🔒 " else "") +
                        "Chapter " + formatNumber(number) +
                        (chapterTitle?.let { " - $it" } ?: "")
                    chapter.chapter_number = number.toFloat()
                    chapter.date_upload = parseDate(item.optText("publishedAt"))
                    chapter.scanlator = item.optText("translator")
                }
            }
            val next = json.optText("nextCursor") ?: break
            if (!seenCursors.add(next)) break
            cursor = next
        }
        return result.distinctBy { it.url }
            .sortedByDescending { it.chapter_number }
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val slug = chapter.url.substringAfter("/series/")
            .substringBefore("/")
        var chapterId = chapter.url.substringAfter("#", "")
            .takeIf { it.isNotBlank() }
        if (chapterId == null) {
            // Chapter stored by the old generic engine: resolve the
            // API id from the chapter number in the URL.
            val number = chapter.url.substringAfterLast("chapter-")
                .substringBefore("#").toDoubleOrNull()
            chapterId = fetchAllChapters(slug)
                .firstOrNull { it.chapter_number.toDouble() == number }
                ?.url?.substringAfter("#")
        }
        if (chapterId == null) {
            throw IOException(
                "Bab tidak ditemukan / chapter not found — " +
                    "buka chapter di WebView / open the chapter " +
                    "in WebView: $baseUrl${chapter.url}",
            )
        }
        val json = fetchJson(
            "$baseUrl/api/v1/series/$slug/chapters/$chapterId",
        )
        val locked = json.optJSONObject("access")
            ?.optBoolean("locked", false) ?: false
        val pages = json.optJSONArray("pages") ?: JSONArray()
        val images = (0 until pages.length()).mapNotNull { i ->
            resolveUrl(pages.optJSONObject(i)?.optText("url"))
        }.distinct()
        if (images.isEmpty()) {
            throw IOException(
                if (locked) {
                    "Bab terkunci / chapter locked — buka di " +
                        "WebView untuk unlock / open in WebView " +
                        "to unlock: $baseUrl${chapter.url}"
                } else {
                    "Tidak ada halaman gambar / no page images " +
                        "found — buka chapter di WebView / open " +
                        "the chapter in WebView: " +
                        "$baseUrl${chapter.url}"
                },
            )
        }
        return images.mapIndexed { index, url -> Page(index, "", url) }
    }

    override suspend fun getImageUrl(page: Page): String = page.imageUrl!!

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url

    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url.substringBefore("#")

    private companion object {
        const val LISTING_TTL_MS = 5 * 60 * 1000L
    }

    private fun formatNumber(number: Double): String =
        if (number % 1.0 == 0.0) {
            number.toInt().toString()
        } else {
            number.toString()
        }

    private fun parseDate(value: String?): Long {
        if (value.isNullOrBlank()) return 0L
        val format = SimpleDateFormat(
            "yyyy-MM-dd'T'HH:mm:ss",
            Locale.US,
        ).apply { timeZone = TimeZone.getTimeZone("UTC") }
        return try {
            format.parse(value.substringBefore("."))?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    private fun JSONObject.stringList(key: String): String? {
        val array = optJSONArray(key) ?: return null
        return (0 until array.length())
            .mapNotNull { array.optText(it) }
            .distinct().joinToString()
            .takeIf { it.isNotBlank() }
    }

    private suspend fun fetchJson(url: String): JSONObject = try {
        val body = client.newCall(GET(url, headers))
            .awaitSuccessRetry().use { it.body.string() }
        JSONObject(body)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException(
            "HTTP gagal / request failed: ${e.message} — $url",
            e,
        )
    }
}
