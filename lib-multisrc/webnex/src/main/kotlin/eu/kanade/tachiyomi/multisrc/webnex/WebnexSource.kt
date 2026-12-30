package eu.kanade.tachiyomi.multisrc.webnex

import android.util.Base64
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
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLEncoder

/**
 * Webnex (https://webnex.cc) dedicated parser, 28 Dec 2026.
 *
 * User screenshot: Terbaru empty -- the generic engine probed
 * WordPress-style routes (/series/?page=1) and got HTTP 404. The site
 * is Next.js SSR, verified live the same day via impit_tls
 * (skill impit_tls) + Alveria:
 *  - Browse: /browse?page=<n> (36 cards, a.card-link ->
 *    /manga/<slug>-<10char id>, .card-title, cover on
 *    images.webnex.cc). Popular is the default order;
 *    Latest: /browse?sort=updated&page=<n> (verified different
 *    first card); also sort=year_newest, kind=manga|manhwa|manhua,
 *    status=completed, genre=<Name>. Search: /browse?q=<query>
 *    (3 results for "solo leveling" verified).
 *  - Detail: h1, .series-desc synopsis, .series-badge status
 *    (Ongoing/...), genre/theme/format chips in .detail-row,
 *    cover img. Chapters: li.ch-row, a.ch-link ->
 *    /read/<seriesId>-<chapterId>, .ch-num number, .ch-title,
 *    .ch-source-name scanlator, .ch-time relative date; only 50
 *    per page, rest at ?page=<n>#chapters (7 pages verified on a
 *    321-chapter series), so every chapter page is fetched.
 *  - Reader: pages are NOT in the HTML. The site's own client
 *    (ProtectedReader) fetches /read/<id>/pages?f=3 with the
 *    chapter as Referer; the JSON is {d, s} where d is base64
 *    XOR-obfuscated with a byte stream seeded by "$s|<chapter
 *    path>" (algorithm read from the site's public JS chunk and
 *    ported below). The endpoint answers 403 {"pages":[],
 *    "message":"Open this chapter on webnex.cc to read."} until
 *    the browser has run the site's /session/open +
 *    /read/<id>/open scripts, which set the wnx_web cookie after
 *    JS checks an extension cannot execute (verified: plain and
 *    Sec-Fetch requests from the VM stay 403, Alveria reader
 *    stayed on the loading skeleton). So getPageList mirrors the
 *    client flow -- fetch the open scripts, then /pages?f=3 --
 *    which succeeds once the cookie exists (e.g. after opening
 *    the chapter once in WebView, whose cookies the app shares),
 *    and otherwise fails with that exact instruction instead of
 *    an empty reader. /read/<id>/warm only returns 3 preview
 *    images and is deliberately not used as a fake chapter.
 * versionId = 2, host-locked, own icon.
 */
abstract class WebnexSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Webnex"
    override val lang = "en"
    override val baseUrl = "https://webnex.cc"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en;q=0.9")

    override fun getFilterList(): FilterList = FilterList(
        SortFilter(),
        KindGroup(),
        StatusGroup(),
        DemographicGroup(),
        RatedGroup(),
        LanguageGroup(),
        GenreGroup(),
        YearFromFilter(),
        YearToFilter(),
        AuthorFilter(),
        ArtistFilter(),
        StudioFilter(),
    )

    // Checklist multi 31 Dec 2026: form /browse genre= berulang = AND
    // (Action 459 hal, Romance 866, keduanya 130); kind/status/
    // demographic/rated/language checkbox form dikirim berulang juga.
    // Sort 6 radio form; year from/to + author/artist/studio text
    // form terbukti menyusutkan hasil. Chapters form tidak dipasang:
    // chapters=200 memberi 0 kartu dari VM, param belum terbukti.
    private class SortFilter : Filter.Select<String>(
        "Sort",
        arrayOf(
            "Popular", "Relevance", "Latest updated",
            "Year newest", "Year oldest", "Title",
        ),
        0,
    ) {
        val value: String?
            get() = arrayOf(
                null, "relevance", "updated",
                "year_newest", "year_oldest", "title",
            )[state]
    }

    private class Check(name: String) : Filter.CheckBox(name)

    private abstract class CheckGroup(
        label: String,
        options: List<Pair<String, String>>,
    ) : Filter.Group<Check>(label, options.map { Check(it.first) }) {
        private val pairs = options
        val values: List<String>
            get() = state.filter { it.state }
                .map { check -> pairs.first { it.first == check.name }.second }
    }

    private class KindGroup : CheckGroup(
        "Type",
        listOf("Manga" to "manga", "Manhwa" to "manhwa", "Manhua" to "manhua"),
    )

    private class StatusGroup : CheckGroup(
        "Status",
        listOf(
            "Ongoing" to "ongoing", "Completed" to "completed",
            "On hiatus" to "hiatus", "Cancelled" to "cancelled",
        ),
    )

    private class DemographicGroup : CheckGroup(
        "Demographic",
        listOf(
            "Shounen" to "shounen", "Shoujo" to "shoujo",
            "Seinen" to "seinen", "Josei" to "josei",
        ),
    )

    private class RatedGroup : CheckGroup(
        "Content rating",
        listOf(
            "Safe" to "safe", "Suggestive" to "suggestive",
            "Erotica" to "erotica", "Pornographic (18+)" to "pornographic",
        ),
    )

    private class LanguageGroup : CheckGroup(
        "Original language",
        listOf(
            "Japanese" to "ja", "Korean" to "ko",
            "Chinese" to "zh", "Chinese (HK)" to "zh-hk",
        ),
    )

    private class GenreGroup : Filter.Group<Check>(
        "Genre",
        GENRES.drop(1).map { Check(it) },
    ) {
        val values: List<String>
            get() = state.filter { it.state }.map { it.name }
    }

    private class YearFromFilter : Filter.Text("Year from")
    private class YearToFilter : Filter.Text("Year to")
    private class AuthorFilter : Filter.Text("Author")
    private class ArtistFilter : Filter.Text("Artist")
    private class StudioFilter : Filter.Text("Studio")

    override suspend fun getPopularManga(page: Int): MangasPage =
        browsePage(page, null, FilterList())

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        browsePage(page, null, FilterList(SortFilter().apply { state = 1 }))

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage = browsePage(page, query.trim().ifBlank { null }, filters)

    private suspend fun browsePage(
        page: Int,
        query: String?,
        filters: FilterList,
    ): MangasPage {
        val params = mutableListOf("page=$page")
        query?.let { params += "q=" + URLEncoder.encode(it, "UTF-8") }
        filters.filterIsInstance<SortFilter>().firstOrNull()?.value
            ?.let { params += "sort=$it" }
        filters.filterIsInstance<KindGroup>().firstOrNull()?.values
            ?.forEach { params += "kind=$it" }
        filters.filterIsInstance<StatusGroup>().firstOrNull()?.values
            ?.forEach { params += "status=$it" }
        filters.filterIsInstance<DemographicGroup>().firstOrNull()?.values
            ?.forEach { params += "demographic=$it" }
        filters.filterIsInstance<RatedGroup>().firstOrNull()?.values
            ?.forEach { params += "rated=$it" }
        filters.filterIsInstance<LanguageGroup>().firstOrNull()?.values
            ?.forEach { params += "language=$it" }
        filters.filterIsInstance<GenreGroup>().firstOrNull()?.values
            ?.forEach { params += "genre=" + URLEncoder.encode(it, "UTF-8") }
        filters.filterIsInstance<YearFromFilter>().firstOrNull()?.state
            ?.trim()?.takeIf { it.isNotBlank() }
            ?.let { params += "from=" + URLEncoder.encode(it, "UTF-8") }
        filters.filterIsInstance<YearToFilter>().firstOrNull()?.state
            ?.trim()?.takeIf { it.isNotBlank() }
            ?.let { params += "to=" + URLEncoder.encode(it, "UTF-8") }
        filters.filterIsInstance<AuthorFilter>().firstOrNull()?.state
            ?.trim()?.takeIf { it.isNotBlank() }
            ?.let { params += "author=" + URLEncoder.encode(it, "UTF-8") }
        filters.filterIsInstance<ArtistFilter>().firstOrNull()?.state
            ?.trim()?.takeIf { it.isNotBlank() }
            ?.let { params += "artist=" + URLEncoder.encode(it, "UTF-8") }
        filters.filterIsInstance<StudioFilter>().firstOrNull()?.state
            ?.trim()?.takeIf { it.isNotBlank() }
            ?.let { params += "studio=" + URLEncoder.encode(it, "UTF-8") }
        val url = "$baseUrl/browse?" + params.joinToString("&")
        val mangas = parseCards(fetchDocument(url))
        if (mangas.isEmpty() && page == 1) {
            throw IOException(
                if (query != null) {
                    "Tidak ada hasil / no results — $name: $query"
                } else {
                    "Daftar kosong / empty list — $name: $url"
                },
            )
        }
        return MangasPage(mangas, mangas.size >= PAGE_SIZE)
    }

    private fun parseCards(doc: Document): List<SManga> =
        doc.select("a.card-link[href^=/manga/]").mapNotNull { link ->
            val href = link.attr("href").substringBefore("?")
            val title = link.selectFirst(".card-title")?.text()?.trim()
                ?.ifBlank { null }
                ?: link.selectFirst("img")?.attr("alt")?.trim()
                    ?.removeSuffix(" cover")?.ifBlank { null }
                ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = href
                manga.thumbnail_url = link.selectFirst("img")
                    ?.attr("src")?.takeIf { it.startsWith("http") }
            }
        }.distinctBy { it.url }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val details = if (fetchDetails) parseDetails(manga, doc) else manga
        val chapterList = if (fetchChapters) {
            val all = parseChapters(doc).toMutableList()
            // 50 chapters per page; pagination links look like
            // /manga/<slug>?page=7#chapters.
            val maxPage = doc.select("a[href*=#chapters]").mapNotNull { anchor ->
                PAGE_PARAM_REGEX.find(anchor.attr("href"))
                    ?.groupValues?.get(1)?.toIntOrNull()
            }.maxOrNull() ?: 1
            for (page in 2..minOf(maxPage, MAX_CHAPTER_PAGES)) {
                val pageDoc = fetchDocument("${baseUrl}${manga.url}?page=$page")
                all += parseChapters(pageDoc)
            }
            all.distinctBy { it.url }
                .sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    private fun parseDetails(manga: SManga, doc: Document): SManga {
        val badges = doc.select(".series-badge").map { it.text().trim() }
        val genres = doc.select(".detail-row").flatMap { row ->
            val label = row.selectFirst(".detail-label")?.text()?.trim()
            if (label == "Genres" || label == "Themes" || label == "Format") {
                row.select(".chip").map { it.text().trim() }
            } else {
                emptyList()
            }
        }.filter { it.isNotBlank() }.distinct()
        return SManga.create().also { created ->
            created.url = manga.url
            created.title = doc.selectFirst("h1")?.text()?.trim()
                ?.ifBlank { null } ?: manga.title
            created.thumbnail_url = doc.selectFirst("img.cover-img")
                ?.attr("src")?.takeIf { it.startsWith("http") }
                ?: doc.select("img[src*=images.webnex.cc]")
                    .firstOrNull()?.attr("src")
                ?: manga.thumbnail_url
            created.description = doc.selectFirst(".series-desc")
                ?.text()?.trim()?.ifBlank { null }
            created.genre = genres.joinToString(", ").ifBlank { null }
            created.status = when {
                badges.any { it.equals("Ongoing", true) } -> SManga.ONGOING
                badges.any { it.equals("Completed", true) } -> SManga.COMPLETED
                badges.any { it.contains("Hiatus", true) } -> SManga.ON_HIATUS
                badges.any { it.contains("Cancelled", true) } -> SManga.CANCELLED
                else -> SManga.UNKNOWN
            }
            created.initialized = true
        }
    }

    private fun parseChapters(doc: Document): List<SChapter> =
        doc.select("li.ch-row").mapNotNull { row ->
            val link = row.selectFirst("a.ch-link[href^=/read/]")
                ?: return@mapNotNull null
            val href = link.attr("href").substringBefore("?")
            val number = NUMBER_REGEX.find(
                row.selectFirst(".ch-num")?.text().orEmpty(),
            )?.value?.toFloatOrNull() ?: -1f
            val title = row.selectFirst(".ch-title")?.text()?.trim()
                ?.ifBlank { null }
            SChapter.create().also { chapter ->
                chapter.url = href
                chapter.name = buildString {
                    append(if (number >= 0) "Chapter ${formatNumber(number)}" else "Chapter")
                    if (title != null) append(" - ").append(title)
                }
                chapter.chapter_number = number
                chapter.scanlator = row.selectFirst(".ch-source-name")
                    ?.text()?.trim()?.ifBlank { null }
                chapter.date_upload = parseRelativeDate(
                    row.selectFirst(".ch-time")?.text()?.trim().orEmpty(),
                )
            }
        }

    private fun formatNumber(number: Float): String =
        if (number % 1f == 0f) number.toInt().toString() else number.toString()

    /** "5d ago", "1w ago", "1mo ago", "1y ago" -> epoch millis. */
    private fun parseRelativeDate(text: String): Long {
        val match = RELATIVE_DATE_REGEX.find(text) ?: return 0L
        val amount = match.groupValues[1].toLongOrNull() ?: return 0L
        val unitMillis = when (match.groupValues[2]) {
            "m" -> 60_000L
            "h" -> 3_600_000L
            "d" -> 86_400_000L
            "w" -> 604_800_000L
            "mo" -> 2_592_000_000L
            "y" -> 31_536_000_000L
            else -> return 0L
        }
        return System.currentTimeMillis() - amount * unitMillis
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val chapterPath = chapter.url.substringBefore("?")
        var body = fetchPagesJson(chapterPath)
        if (body == null) {
            // Mirror the site client: run its open scripts first
            // (they set the wnx_web cookie when the checks pass,
            // e.g. cookies shared from WebView), then retry once.
            runCatching { fetchBody("$baseUrl/session/open", scriptHeaders(chapterPath)) }
            runCatching { fetchBody("$baseUrl$chapterPath/open", scriptHeaders(chapterPath)) }
            body = fetchPagesJson(chapterPath)
        }
        if (body == null) {
            throw IOException(
                "Halaman terkunci anti-bot / anti-bot locked pages — " +
                    "buka chapter ini sekali di WebView sampai gambar " +
                    "muncul, lalu coba lagi / open this chapter once " +
                    "in WebView until the images load, then retry: " +
                    "$baseUrl$chapterPath",
            )
        }
        val urls = decodePages(body, chapterPath)
        if (urls.isEmpty()) {
            throw IOException(
                "Tidak ada halaman / no pages — $baseUrl$chapterPath",
            )
        }
        return urls.mapIndexed { index, url ->
            Page(index, baseUrl + chapterPath, url)
        }
    }

    private fun scriptHeaders(chapterPath: String): Headers =
        headersBuilder()
            .set("Referer", baseUrl + chapterPath)
            .set("Sec-Fetch-Dest", "script")
            .set("Sec-Fetch-Mode", "no-cors")
            .set("Sec-Fetch-Site", "same-origin")
            .build()

    /** Null on the site's 403 anti-bot answer; body otherwise. */
    private suspend fun fetchPagesJson(chapterPath: String): String? {
        val pageHeaders = headersBuilder()
            .set("Referer", baseUrl + chapterPath)
            .set("Accept", "application/json")
            .set("Sec-Fetch-Dest", "empty")
            .set("Sec-Fetch-Mode", "cors")
            .set("Sec-Fetch-Site", "same-origin")
            .build()
        val response = try {
            client.newCall(
                GET("$baseUrl$chapterPath/pages?f=3", pageHeaders),
            ).awaitSuccessRetry()
        } catch (e: IOException) {
            // awaitSuccessRetry throws on the site's 403 anti-bot
            // answer; that is the locked case, not a hard failure.
            if (e.message?.contains("HTTP 403") == true) return null
            throw e
        }
        return response.use {
            val text = it.body.string()
            if (text.contains("\"pages\":[]")) null else text
        }
    }

    /**
     * Port of the decoder in the site's public reader chunk:
     * {d: base64, s: seed}; bytes of d XOR a mulberry-style byte
     * stream seeded by FNV-1a of "$s|<chapterPath>", giving a JSON
     * array of page URLs. A plain {"pages":[...]} body (the
     * site's error shape, or a future unobfuscated one) is also
     * accepted.
     */
    private fun decodePages(body: String, chapterPath: String): List<String> {
        val json = runCatching { JSONObject(body) }.getOrNull()
            ?: return emptyList()
        json.optJSONArray("pages")?.let { pages ->
            return pages.toStringList()
        }
        val data = json.optText("d") ?: return emptyList()
        val seed = json.optText("s") ?: return emptyList()
        var hash = 0x811c9dc5.toInt()
        for (char in "$seed|$chapterPath") {
            hash = (hash xor char.code) * 0x01000193
        }
        var state = hash
        fun nextByte(): Int {
            state += 0x6d2b79f5
            var e = (state xor (state ushr 15)) * (1 or state)
            e = (e + (e xor (e ushr 7)) * (61 or e)) xor e
            return (e xor (e ushr 14)) and 0xff
        }
        val bytes = Base64.decode(data, Base64.DEFAULT)
        for (i in bytes.indices) {
            bytes[i] = (bytes[i].toInt() xor nextByte()).toByte()
        }
        val array = runCatching {
            JSONArray(String(bytes, Charsets.UTF_8))
        }.getOrNull() ?: return emptyList()
        return array.toStringList()
    }

    private fun JSONArray.toStringList(): List<String> =
        (0 until length()).mapNotNull { optText(it) }
            .filter { it.startsWith("http") }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document =
        Jsoup.parse(fetchBody(url, headers), url)

    private suspend fun fetchBody(url: String, requestHeaders: Headers): String = try {
        val body = client.newCall(GET(url, requestHeaders)).awaitSuccessRetry()
            .use { it.body.string() }
        if (body.contains("<title>Just a moment", true)) {
            throw IOException(
                "Cloudflare challenge — buka situs di WebView dulu / " +
                    "open the site in WebView first: $url",
            )
        }
        body
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private const val PAGE_SIZE = 36
        private const val MAX_CHAPTER_PAGES = 200
        private val PAGE_PARAM_REGEX = Regex("""[?&]page=(\d+)""")
        private val NUMBER_REGEX = Regex("""\d+(?:\.\d+)?""")
        private val RELATIVE_DATE_REGEX =
            Regex("""(\d+)\s*(mo|m|h|d|w|y)\s+ago""")
        // Genre names from the homepage genre links (28 Dec 2026).
        private val GENRES = listOf(
            "All",
            "Romance", "Drama", "Comedy", "Fantasy", "Slice of Life",
            "Action", "Shounen", "Shoujo", "Seinen", "Adventure",
            "Yaoi", "Supernatural", "School Life", "Boys' Love",
            "Josei", "Psychological", "Mystery", "Mature",
        )
    }
}
