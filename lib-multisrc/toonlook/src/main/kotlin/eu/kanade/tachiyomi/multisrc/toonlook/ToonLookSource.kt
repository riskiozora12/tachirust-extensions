package eu.kanade.tachiyomi.multisrc.toonlook

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import android.util.Base64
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
import okhttp3.Headers
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * ToonLook (https://toonlook.com) dedicated parser, 28 Dec 2026.
 *
 * User screenshot: detail Skillful Hands loaded with 84 chapters
 * but the reader said "Tidak ada halaman gambar / no page images
 * found". The site runs the Mangora WordPress theme: chapter HTML
 * contains no page <img> at all. Pages live in the inline
 * chapterData JSON (base https://img.toonlook.com/images/<lang>/
 * <mangaId>/<chapterDir>, data = base64 JSON [{src,w,h}]) and
 * every page image is strip-scrambled (imageScramble config:
 * stripHeight 500, salt toonlook-mangora-scramble-v1; seed =
 * SHA-256 of "salt|stripHeight|lang/mangaId/chapterDir/file",
 * mulberry32 Fisher-Yates over full-height strips, remainder
 * strip untouched -- exactly what chapter-reader.js restores on
 * canvas). An interceptor descrambles pages back to JPEG;
 * proven locally on Skillful Hands ch.1 page 1 (720x5000,
 * 13 pages, order [1,6,5,3,0,9,7,4,8,2]).
 *
 * Verified live 28 Dec 2026 via impit_tls + phone proxy (VM
 * egress times out on this host):
 *  - Cards: .manga-item (24/page), title link /manhwa/<slug>/,
 *    cover img.manga-item__img-inner, genres
 *    .manga-item__genres span.
 *  - Popular: /top-manhwa/?sortby=all_top&chapter_lang=<lang>
 *    &paged=N. Latest: /manhwa/page/N/?sortby=latest.
 *    Search: /?s=<query>&paged=N.
 *  - Detail: h1, og:image cover, og:description, .manga-genres a,
 *    .manga-status__label; chapters a[href*=-chapter-] named
 *    "Chapter N" + date dd/MM/yy, Read First/Last boundary
 *    anchors (data-reader-boundary) excluded, dedup by URL.
 *  - zh module uses the /zh prefix (detail + chapter + images/zh
 *    verified); en/all use the root (English).
 * No UA override: app UA must match WebView UA (see genericen).
 * versionId = 2, host-locked, own icon per module.
 */
abstract class ToonLookSource(
    override val lang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "ToonLook"
    override val baseUrl =
        if (lang == "zh") "https://toonlook.com/zh"
        else "https://toonlook.com"
    override val supportsLatest = true
    override val versionId = 2

    private val contentLang = if (lang == "zh") "zh" else "en"

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    // Descramble strip-shuffled page images. Page URLs carry a
    // fragment: #tl1:<stripHeight>:<salt>:<seedKey>
    override val client: OkHttpClient by lazy {
        super.client.newBuilder().addInterceptor(::imageInterceptor).build()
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
            "Action" to "action", "Adult" to "adult", "Adventure" to "adventure",
            "Bdsm" to "bdsm", "Borderline H" to "borderline-h", "Comedy" to "comedy",
            "Coworkers" to "coworkers", "Crime" to "crime", "Delinquents" to "delinquents",
            "Drama" to "drama", "Ecchi" to "ecchi", "Explicit Sex" to "explicit-sex",
            "Fantasy" to "fantasy", "Fetish" to "fetish", "Full Color" to "full-color",
            "Gender Bender" to "gender-bender", "Harem" to "harem", "Hentai" to "hentai",
            "Historical" to "historical", "Horror" to "horror", "Josei" to "josei",
            "Mahou Shoujo" to "mahou-shoujo", "Manhwa" to "manhwa", "Martial Arts" to "martial-arts",
            "Mature" to "mature", "Mystery" to "mystery", "Ntr" to "ntr",
            "Nudity" to "nudity", "Psychological" to "psychological", "Romance" to "romance",
            "Salaryman" to "salaryman", "School Life" to "school-life", "Sci Fi" to "sci-fi",
            "Seinen" to "seinen", "Sexual Abuse" to "sexual-abuse", "Sexual Content" to "sexual-content",
            "Shounen" to "shounen", "Slice Of Life" to "slice-of-life", "Smut" to "smut",
            "Sports" to "sports", "Supernatural" to "supernatural", "Thriller" to "thriller",
            "Tragedy" to "tragedy", "Webtoons" to "webtoons", "Work Life" to "work-life",
            "Yaoi" to "yaoi", "Yuri" to "yuri",
        ),
    )

    override fun getFilterList(): FilterList = FilterList(
        eu.kanade.tachiyomi.source.model.Filter.Header(
            "Multi genre: pindai maks 12 halaman arsip " +
                "genre pertama, kartu harus memuat semua genre",
        ),
        GenreGroup(),
    )


    override suspend fun getPopularManga(page: Int): MangasPage {
        val chapterLang = if (lang == "all") "all" else contentLang
        val doc = fetchDocument(
            "$baseUrl/top-manhwa/?sortby=all_top" +
                "&chapter_lang=$chapterLang&paged=$page",
        )
        return listPage(doc, page)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val doc = fetchDocument(
            "$baseUrl/manhwa/page/$page/?sortby=latest",
        )
        return listPage(doc, page)
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        // Checklist AND 31 Dec 2026: arsip /genre/<slug> satu
        // saja, tapi kartu memuat .manga-item__genres span,
        // jadi pindai arsip genre pertama (maks 12 halaman,
        // cache 10 menit) dan saring kartu yang memuat semua
        // genre tercentang. Query teks + genre error terlihat.
        val genres = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.values.orEmpty()
        if (genres.isEmpty()) {
            if (query.isBlank()) return getLatestUpdates(page)
            val doc = fetchDocument(
                "$baseUrl/?s=" +
                    URLEncoder.encode(query.trim(), "UTF-8") +
                    "&paged=$page",
            )
            val mangas = parseCards(doc)
            return MangasPage(mangas, hasNextPage(doc, page))
        }
        if (query.isNotBlank()) {
            throw IOException(
                "Kosongkan pencarian untuk memakai filter genre",
            )
        }
        if (genres.size == 1) {
            val doc = fetchDocument(
                "$baseUrl/genre/${genres[0]}/" +
                    if (page > 1) "page/$page/" else "",
            )
            return listPage(doc, page)
        }
        val key = genres.joinToString("|")
        val now = System.currentTimeMillis()
        val cached = intersectCache
        val all = if (cached != null && cached.first == key &&
            now - cached.third < 600_000L
        ) {
            cached.second
        } else {
            val wanted = genres.map { slug ->
                slug.split("-").joinToString(" ") {
                    it.replaceFirstChar { c -> c.uppercase() }
                }.lowercase()
            }.toSet()
            val collected = mutableListOf<SManga>()
            var p = 1
            while (p <= 12) {
                val doc = fetchDocument(
                    "$baseUrl/genre/${genres[0]}/" +
                        if (p > 1) "page/$p/" else "",
                )
                val cards = parseCards(doc)
                if (cards.isEmpty()) break
                collected += cards.filter { manga ->
                    val cardGenres = manga.genre.orEmpty()
                        .split(",").map { it.trim().lowercase() }
                        .toSet()
                    wanted.all { it in cardGenres }
                }
                if (!hasNextPage(doc, p)) break
                p++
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

    private fun listPage(doc: Document, page: Int): MangasPage {
        val mangas = parseCards(doc)
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Daftar kosong / empty list — $name")
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private fun parseCards(doc: Document): List<SManga> =
        doc.select(".manga-item").mapNotNull { card ->
            val link = card.select("a[href*=/manhwa/]")
                .firstOrNull { SERIES_REGEX.containsMatchIn(it.attr("href")) }
                ?: return@mapNotNull null
            val title = card.selectFirst("img.manga-item__img-inner")
                ?.attr("alt")?.trim()?.takeIf { it.isNotBlank() }
                ?: link.text().trim().takeIf {
                    it.isNotBlank() && !it.equals("Read", true)
                }
                ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(link.attr("href"))
                manga.thumbnail_url = card
                    .selectFirst("img.manga-item__img-inner")
                    ?.attr("src")?.takeIf { it.startsWith("http") }
                manga.genre = card.select(".manga-item__genres span")
                    .map { it.text().trim() }.filter { it.isNotBlank() }
                    .distinct().joinToString()
                    .takeIf { it.isNotBlank() }
            }
        }.distinctBy { it.url }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) {
            return SMangaUpdate(manga, chapters)
        }
        val doc = fetchDocument(baseUrl + manga.url)
        val title = doc.selectFirst("h1")?.text()?.trim()
            ?: throw IOException(
                "Seri tidak ditemukan / series not found — ${manga.url}",
            )
        val details = if (fetchDetails) {
            val statusText = doc.selectFirst(".manga-status__label")
                ?.text()?.trim()?.lowercase(Locale.ROOT)
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc.selectFirst(
                    "meta[property=og:image]",
                )?.attr("content")?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.description = doc.selectFirst(
                    "meta[property=og:description]",
                )?.attr("content")?.trim()
                    ?.takeIf { it.isNotBlank() }
                created.genre = doc.select(".manga-genres a")
                    .map { it.text().trim() }.filter { it.isNotBlank() }
                    .distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.status = when {
                    statusText == null -> SManga.UNKNOWN
                    "complet" in statusText -> SManga.COMPLETED
                    "ongoing" in statusText -> SManga.ONGOING
                    "hiatus" in statusText -> SManga.ON_HIATUS
                    "drop" in statusText || "cancel" in statusText ->
                        SManga.CANCELLED
                    else -> SManga.UNKNOWN
                }
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select("a[href*=-chapter-]")
                .filter { !it.hasAttr("data-reader-boundary") }
                .mapNotNull { link ->
                    val url = normalizeUrl(link.attr("href"))
                    if (!url.startsWith(manga.url)) {
                        return@mapNotNull null
                    }
                    val text = link.text().replace(WHITESPACE, " ").trim()
                    val name = CHAPTER_NAME_REGEX.find(text)?.value
                        ?.trim() ?: return@mapNotNull null
                    SChapter.create().also { chapter ->
                        chapter.url = url
                        chapter.name = name
                        chapter.chapter_number =
                            NUMBER_REGEX.find(name)?.groupValues?.get(1)
                                ?.toFloatOrNull() ?: -1f
                        chapter.date_upload = parseDate(
                            DATE_REGEX.find(text)?.value,
                        )
                    }
                }
                .distinctBy { it.url }
                .sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException(
                "Tidak ada bab ditemukan / no chapters found — ${manga.url}",
            )
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val html = fetchHtml(baseUrl + chapter.url)
        val data = extractChapterData(html)
            ?: throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka chapter di WebView / open the chapter in " +
                    "WebView: $baseUrl${chapter.url}",
            )
        val base = data.optText("base")?.trimEnd('/')
        val encoded = data.optText("data")
        if (base.isNullOrBlank() || encoded.isNullOrBlank()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "$baseUrl${chapter.url}",
            )
        }
        val scramble = data.optJSONObject("imageScramble")
        val scrambleEnabled = scramble?.optBoolean("enabled") == true ||
            scramble?.optText("enabled") == "1"
        val stripHeight = scramble?.optInt("stripHeight", 500)
            ?.takeIf { it > 0 } ?: 500
        val salt = scramble?.optText("salt")
            ?: "toonlook-mangora-scramble-v1"
        val items = try {
            JSONArray(String(Base64.decode(encoded, Base64.DEFAULT)))
        } catch (e: Exception) {
            throw IOException(
                "Data halaman rusak / bad page data — $baseUrl${chapter.url}",
                e,
            )
        }
        val pages = mutableListOf<Page>()
        for (i in 0 until items.length()) {
            val src = items.optJSONObject(i)?.optText("src")
                ?.trim()?.takeIf { it.isNotBlank() } ?: continue
            val url = if (src.startsWith("http")) src else "$base/$src"
            val fragment = if (scrambleEnabled) {
                "#tl1:$stripHeight:$salt:${seedKey(url)}"
            } else {
                ""
            }
            pages += Page(pages.size, "", url + fragment)
        }
        if (pages.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "$baseUrl${chapter.url}",
            )
        }
        return pages
    }

    // Same seed key chapter-reader.js builds from the image URL:
    // lang/mangaId/chapterDir/file, lowercased.
    private fun seedKey(url: String): String {
        val parts = url.substringBefore("?").substringBefore("#")
            .split("/").filter { it.isNotBlank() }
        val langIndex = parts.indexOfFirst {
            it.equals(contentLang, ignoreCase = true)
        }
        return if (langIndex >= 0 && parts.size >= langIndex + 4) {
            parts.subList(langIndex, langIndex + 4)
                .joinToString("/").lowercase(Locale.ROOT)
        } else {
            parts.takeLast(4).joinToString("/").lowercase(Locale.ROOT)
        }
    }

    private fun extractChapterData(html: String): JSONObject? {
        val marker = html.indexOf("var chapterData =")
        if (marker < 0) return null
        val start = html.indexOf('{', marker)
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until html.length) {
            val c = html[i]
            when {
                escaped -> escaped = false
                inString && c == '\\' -> escaped = true
                c == '"' -> inString = !inString
                !inString && c == '{' -> depth++
                !inString && c == '}' -> {
                    depth--
                    if (depth == 0) {
                        return runCatching {
                            JSONObject(html.substring(start, i + 1))
                        }.getOrNull()
                    }
                }
            }
        }
        return null
    }

    private fun imageInterceptor(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val fragment = request.url.fragment
        if (fragment == null || !fragment.startsWith("tl1:")) {
            return chain.proceed(request)
        }
        val parts = fragment.split(":", limit = 4)
        if (parts.size < 4) return chain.proceed(request)
        val stripHeight = parts[1].toIntOrNull() ?: return chain.proceed(request)
        val salt = parts[2]
        val seedKey = parts[3]
        val cleanRequest = request.newBuilder()
            .url(request.url.newBuilder().fragment(null).build())
            .build()
        val response = chain.proceed(cleanRequest)
        if (!response.isSuccessful) return response
        val bytes = response.body.bytes()
        val descrambled = descramble(bytes, stripHeight, salt, seedKey)
            ?: return response.newBuilder()
                .body(bytes.toResponseBody(response.body.contentType()))
                .build()
        return response.newBuilder()
            .body(descrambled.toResponseBody("image/jpeg".toMediaType()))
            .header("Content-Length", descrambled.size.toString())
            .build()
    }

    // Same restore chapter-reader.js does on canvas: shuffled
    // order of full strips, scrambled strip at slot s belongs at
    // originalIndex = order[s]; remainder strip untouched.
    private fun descramble(
        bytes: ByteArray,
        stripHeight: Int,
        salt: String,
        seedKey: String,
    ): ByteArray? {
        val source = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?: return null
        try {
            val width = source.width
            val height = source.height
            val stripCount = height / stripHeight
            if (width <= 0 || stripCount < 2) return null
            val order = shuffledOrder(
                stripCount,
                "$salt|$stripHeight|$seedKey",
            )
            val output = Bitmap.createBitmap(
                width, height, Bitmap.Config.ARGB_8888,
            )
            try {
                val canvas = Canvas(output)
                for (slot in order.indices) {
                    val original = order[slot]
                    canvas.drawBitmap(
                        source,
                        Rect(0, slot * stripHeight, width, (slot + 1) * stripHeight),
                        Rect(0, original * stripHeight, width, (original + 1) * stripHeight),
                        null,
                    )
                }
                val remainderY = stripCount * stripHeight
                if (remainderY < height) {
                    canvas.drawBitmap(
                        source,
                        Rect(0, remainderY, width, height),
                        Rect(0, remainderY, width, height),
                        null,
                    )
                }
                val stream = ByteArrayOutputStream()
                output.compress(Bitmap.CompressFormat.JPEG, 95, stream)
                return stream.toByteArray()
            } finally {
                output.recycle()
            }
        } finally {
            source.recycle()
        }
    }

    private fun shuffledOrder(count: Int, seedText: String): IntArray {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(seedText.toByteArray(Charsets.UTF_8))
        var state = ((digest[0].toLong() and 0xFF) shl 24) or
            ((digest[1].toLong() and 0xFF) shl 16) or
            ((digest[2].toLong() and 0xFF) shl 8) or
            (digest[3].toLong() and 0xFF)
        val order = IntArray(count) { it }
        for (index in count - 1 downTo 1) {
            // mulberry32 step, unsigned 32-bit arithmetic in Long.
            state = (state + 0x6D2B79F5L) and MASK32
            var value = state
            value = ((value xor (value ushr 15)) * (value or 1L)) and MASK32
            value = value xor ((value +
                (((value xor (value ushr 7)) * (value or 61L)) and MASK32)) and MASK32)
            value = (value xor (value ushr 14)) and MASK32
            val swapIndex = (value.toDouble() / 4294967296.0 * (index + 1))
                .toInt()
            val tmp = order[index]
            order[index] = order[swapIndex]
            order[swapIndex] = tmp
        }
        return order
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.select("a[href]").any { link ->
            val href = link.attr("href")
            PAGE_REGEX.find(href)?.groupValues?.get(1)?.toIntOrNull()
                ?.let { it > page } == true ||
                PAGED_REGEX.find(href)?.groupValues?.get(1)?.toIntOrNull()
                    ?.let { it > page } == true
        }

    private fun normalizeUrl(href: String): String {
        var path = href.removePrefix("https://toonlook.com")
            .substringBefore("?").substringBefore("#")
        if (path.startsWith("/zh/")) path = path.removePrefix("/zh")
        return if (path.startsWith("/")) path else "/$path"
    }

    private fun parseDate(value: String?): Long {
        if (value.isNullOrBlank()) return 0L
        return try {
            SimpleDateFormat("dd/MM/yy", Locale.ROOT)
                .parse(value)?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    private suspend fun fetchHtml(url: String): String = try {
        client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    private suspend fun fetchDocument(url: String): Document =
        Jsoup.parse(fetchHtml(url), url)

    companion object {
        private const val MASK32 = 0xFFFFFFFFL
        private val WHITESPACE = Regex("""\s+""")
        private val NUMBER_REGEX = Regex("""(\d+(?:\.\d+)?)""")
        private val DATE_REGEX = Regex("""\d{2}/\d{2}/\d{2}""")
        private val PAGE_REGEX = Regex("""/page/(\d+)/""")
        private val PAGED_REGEX = Regex("""[?&]paged=(\d+)""")
        private val SERIES_REGEX = Regex("""/manhwa/[^/]+/?$""")
        private val CHAPTER_NAME_REGEX =
            Regex("""(?i)chapter\s*\d+(?:\.\d+)?(?:\s*[-–]\s*.+?)?(?=\s+\d{2}/\d{2}/\d{2}|$)""")
    }
}
