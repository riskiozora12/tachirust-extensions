package eu.kanade.tachiyomi.multisrc.naisho

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.multisrc.hostlock.optText
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Naisho (https://naisho.moe) dedicated parser, 28 Dec 2026.
 *
 * User screenshot: Terbaru failed with CloudflareException while
 * the site opened fine in WebView. Two causes: the generic engine
 * treated the Cloudflare JSD beacon script
 * (/cdn-cgi/challenge-platform/scripts/jsd/main.js, present on
 * normal pages) as a challenge, and Naisho is a Laravel Livewire
 * gallery site whose cards are not in the initial HTML at all.
 * Markup/protocol verified live 28 Dec 2026 via scrapling_tls:
 *  - Latest/search: GET /g (search: /g?search=<query>) carries a
 *    lazy "post-grid" Livewire component; POSTing its snapshot to
 *    the page's data-update-uri with call __lazyLoad(<x-init
 *    param>) returns a "posts-loaded" dispatch with items
 *    {slug,url,cover,name,page_count,category,language} (24/page)
 *    plus a new snapshot (nextCursor/hasMore). Further pages are
 *    call loadMore with that snapshot. State is cached per
 *    mode/query; a cold page>1 replays from page 1.
 *  - Popular: GET /trending, call __lazyLoadIsland on the
 *    pages::trending snapshot with island metadata; the returned
 *    islandFragment is server-rendered cards
 *    (div[wire:key=post-<slug>] a[title] img). One page only.
 *  - Detail: GET /g/<slug> is server-rendered (h1, cover img,
 *    label/value rows Category/Language/Group/.../Date/Pages).
 *    One gallery = one chapter "Gallery (N pages)".
 *  - Reader: GET /g/<slug>/1 embeds pages: JSON.parse('[...]')
 *    with full image src per page (detail thumbs under /tbn/
 *    have different suffixes and cannot be derived).
 * No desktop UA override: the app/WebView mobile UA stays, so any
 * Cloudflare clearance solved in WebView remains valid.
 * 28 Dec 2026 evening (user screenshot): Terbaru failed with
 * "post-grid missing" on the phone while /g served the component
 * and WebView opened /home fine. Cause: the Jsoup selectors
 * escaped the colon in wire:name/wire:key ([wire\:name=...]),
 * which matches nothing; upstream Keiyoushi Naisho (Apache-2.0)
 * selects [wire:name=post-grid] unescaped. Aligned to upstream:
 * unescaped wire selectors, X-Livewire: 1, and _token in the
 * Livewire payload. Verified live: /g + search 24 items,
 * loadMore 24, /trending 18 cards, detail + reader pages.
 * versionId = 2, host-locked, own icon.
 */
open class NaishoSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Naisho"
    override val baseUrl = "https://naisho.moe"
    override val lang = "all"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    // ------------------------------------------------------------------
    // Livewire plumbing
    // ------------------------------------------------------------------

    private class GridState(
        val pageUrl: String,
        val csrf: String,
        val updateUri: String,
        var snapshot: String,
        var nextPage: Int,
    )

    // Audit G-07: unbounded per-query state (snapshot strings) grew
    // forever; keep the 8 most recent grids, evict eldest.
    private val gridStates = object : LinkedHashMap<String, GridState>(16, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, GridState>?,
        ): Boolean = size > 8
    }

    private class LivewirePage(
        val doc: Document,
        val csrf: String,
        val updateUri: String,
    )

    private suspend fun fetchLivewirePage(url: String): LivewirePage {
        val html = fetchHtml(url)
        val doc = Jsoup.parse(html, url)
        val script = doc.selectFirst("script[data-csrf]")
            ?: throw IOException("Halaman tidak dikenal / unexpected page — $url")
        val csrf = script.attr("data-csrf")
        val updateUri = script.attr("data-update-uri").takeIf { it.isNotBlank() }
            ?: script.attr("data-module-url").trimEnd('/') + "/update"
        return LivewirePage(doc, csrf, updateUri)
    }

    private suspend fun livewireCall(
        pageUrl: String,
        csrf: String,
        updateUri: String,
        snapshot: String,
        method: String,
        params: JSONArray,
        metadata: JSONObject? = null,
    ): JSONObject {
        val call = JSONObject()
            .put("path", "")
            .put("method", method)
            .put("params", params)
        if (metadata != null) call.put("metadata", metadata)
        val payload = JSONObject().put("_token", csrf).put(
            "components",
            JSONArray().put(
                JSONObject()
                    .put("snapshot", snapshot)
                    .put("updates", JSONObject())
                    .put("calls", JSONArray().put(call)),
            ),
        )
        val requestHeaders = headersBuilder()
            .set("Referer", pageUrl)
            .set("X-Livewire", "1")
            .set("X-CSRF-TOKEN", csrf)
            .set("Accept", "text/html, application/xhtml+xml")
            .build()
        val body = payload.toString().toRequestBody(JSON_MEDIA)
        val text = try {
            client.newCall(POST(updateUri, requestHeaders, body))
                .awaitSuccessRetry().use { it.body.string() }
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $updateUri", e)
        }
        if (isCloudflareChallenge(text)) throw cloudflareError(pageUrl)
        val components = try {
            JSONObject(text).optJSONArray("components")
        } catch (e: Exception) {
            null
        } ?: throw IOException("Respons Livewire tidak dikenal / bad Livewire response — $pageUrl")
        return components.optJSONObject(0)
            ?: throw IOException("Respons Livewire kosong / empty Livewire response — $pageUrl")
    }

    // ------------------------------------------------------------------
    // Listing
    // ------------------------------------------------------------------

    override suspend fun getPopularManga(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val url = "$baseUrl/trending"
        val livewire = fetchLivewirePage(url)
        val component = livewire.doc.selectFirst("[wire:name=pages::trending]")
            ?: throw IOException("Komponen trending tidak ditemukan / trending component missing")
        val snapshot = component.attr("wire:snapshot")
        val islandName = try {
            JSONObject(snapshot).optJSONObject("memo")
                ?.optJSONArray("islands")?.optJSONObject(0)?.optText("name")
        } catch (e: Exception) {
            null
        } ?: throw IOException("Island trending tidak ditemukan / trending island missing")
        val metadata = JSONObject().put(
            "island",
            JSONObject().put("name", islandName).put("mode", "morph"),
        )
        val result = livewireCall(
            url, livewire.csrf, livewire.updateUri, snapshot,
            "__lazyLoadIsland", JSONArray(), metadata,
        )
        val fragment = result.optJSONObject("effects")
            ?.optJSONArray("islandFragments")?.optText(0)
            ?: throw IOException("Trending kosong / empty trending — $url")
        val doc = Jsoup.parse(fragment, url)
        val mangas = doc.select("div[wire:key^=post-]").mapNotNull { card ->
            val link = card.selectFirst("a[href*=/g/]") ?: return@mapNotNull null
            val title = link.attr("title").trim().takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(link.attr("href"))
                manga.thumbnail_url = card.selectFirst("img")
                    ?.attr("src")?.takeIf { it.startsWith("http") }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty()) {
            throw IOException("Trending kosong / empty trending — $url")
        }
        return MangasPage(mangas, false)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        gridPage("latest", "", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return getLatestUpdates(page)
        return gridPage("search:$trimmed", trimmed, page)
    }

    private suspend fun gridPage(key: String, query: String, page: Int): MangasPage {
        val cached = synchronized(gridStates) { gridStates[key] }
        val state: GridState
        var result: JSONObject
        if (page <= 1 || cached == null || cached.nextPage > page) {
            val url = if (query.isBlank()) {
                "$baseUrl/g"
            } else {
                "$baseUrl/g?search=" + URLEncoder.encode(query, "UTF-8")
            }
            val livewire = fetchLivewirePage(url)
            val component = livewire.doc.selectFirst("[wire:name=post-grid]")
                ?: throw IOException("Komponen post-grid tidak ditemukan / post-grid missing — $url")
            val lazyParam = LAZY_LOAD_REGEX.find(component.attr("x-init"))
                ?.groupValues?.get(1)
                ?: throw IOException("Parameter lazy tidak ditemukan / lazy param missing — $url")
            state = GridState(
                url, livewire.csrf, livewire.updateUri,
                component.attr("wire:snapshot"), nextPage = 2,
            )
            result = livewireCall(
                url, state.csrf, state.updateUri, state.snapshot,
                "__lazyLoad", JSONArray().put(lazyParam),
            )
            state.snapshot = result.optText("snapshot") ?: state.snapshot
            synchronized(gridStates) { gridStates[key] = state }
            if (page <= 1) return gridResult(result, page, query)
        } else {
            state = cached
            result = JSONObject()
        }
        // Advance with loadMore until the requested page.
        while (state.nextPage <= page) {
            result = livewireCall(
                state.pageUrl, state.csrf, state.updateUri, state.snapshot,
                "loadMore", JSONArray(),
            )
            state.snapshot = result.optText("snapshot") ?: state.snapshot
            state.nextPage++
        }
        return gridResult(result, page, query)
    }

    private fun gridResult(result: JSONObject, page: Int, query: String): MangasPage {
        val dispatches = result.optJSONObject("effects")
            ?.optJSONArray("dispatches")
        var items: JSONArray? = null
        if (dispatches != null) {
            for (i in 0 until dispatches.length()) {
                val dispatch = dispatches.optJSONObject(i) ?: continue
                if (dispatch.optText("name") == "posts-loaded") {
                    items = dispatch.optJSONObject("params")
                        ?.optJSONArray("items")
                }
            }
        }
        val mangas = mutableListOf<SManga>()
        if (items != null) {
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                val title = item.optText("name") ?: continue
                val slug = item.optText("slug") ?: continue
                mangas += SManga.create().also { manga ->
                    manga.title = title
                    manga.url = "/g/$slug"
                    manga.thumbnail_url = item.optText("cover")
                }
            }
        }
        if (mangas.isEmpty()) {
            if (page <= 1) {
                throw IOException(
                    if (query.isBlank()) {
                        "Daftar kosong / empty list — $name"
                    } else {
                        "Tidak ada hasil / no results — $name: $query"
                    },
                )
            }
            return MangasPage(emptyList(), false)
        }
        val hasMore = try {
            JSONObject(result.optText("snapshot") ?: "{}")
                .optJSONObject("data")?.optBoolean("hasMore", false) ?: false
        } catch (e: Exception) {
            false
        }
        return MangasPage(mangas.distinctBy { it.url }, hasMore)
    }

    // ------------------------------------------------------------------
    // Detail + reader
    // ------------------------------------------------------------------

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = Jsoup.parse(fetchHtml(baseUrl + manga.url), baseUrl + manga.url)
        val title = doc.selectFirst("article h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Galeri tidak ditemukan / gallery not found — ${manga.url}")

        // Label/value rows: uppercase label span + button values
        // (Category/Language/Group/Male/...) or a plain value span
        // (Date/Pages).
        val rows = linkedMapOf<String, List<String>>()
        doc.select("span.uppercase").forEach { labelSpan ->
            val label = labelSpan.text().trim()
            if (label.isBlank() || label.length > 24) return@forEach
            val parent = labelSpan.parent() ?: return@forEach
            val buttonValues = parent.select("button span")
                .map { it.text().trim() }.filter { it.isNotBlank() }
            val values = buttonValues.ifEmpty {
                parent.select("> span").map { it.text().trim() }
                    .filter { it.isNotBlank() && it != label }
            }
            if (values.isNotEmpty()) rows[label] = values
        }
        val pages = rows["Pages"]?.firstOrNull()
            ?.filter { it.isDigit() }?.takeIf { it.isNotBlank() }
        val uploaded = doc.selectFirst("time[datetime]")?.attr("datetime")

        val details = if (fetchDetails) {
            val tags = rows.entries
                .filter { it.key !in setOf("Language", "Date", "Pages") }
                .flatMap { it.value }
            val author = (rows["Group"] ?: rows["Artist"])
                ?.joinToString()?.takeIf { it.isNotBlank() }
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc.select("article img[src]")
                    .firstNotNullOfOrNull { img ->
                        img.attr("src").takeIf {
                            it.startsWith("http") && "/tbn/" !in it
                        }
                    } ?: manga.thumbnail_url
                created.author = author
                created.artist = author
                created.genre = tags.distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.description = listOfNotNull(
                    rows["Language"]?.joinToString()?.let { "Language: $it" },
                    pages?.let { "$it pages" },
                ).joinToString("\n").takeIf { it.isNotBlank() }
                created.status = SManga.COMPLETED
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url
                    chapter.name = if (pages != null) {
                        "Gallery ($pages pages)"
                    } else {
                        "Gallery"
                    }
                    chapter.chapter_number = 1f
                    chapter.date_upload = parseUploaded(uploaded)
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val readerUrl = baseUrl + chapter.url + "/1"
        val html = fetchHtml(readerUrl)
        val images = parseReaderPages(html)
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — ${chapter.url}",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, readerUrl, imageUrl)
        }
    }

    private fun parseReaderPages(html: String): List<String> {
        val marker = "pages: JSON.parse('"
        val start = html.indexOf(marker)
        if (start < 0) return emptyList()
        val contentStart = start + marker.length
        val end = html.indexOf("'),", contentStart)
        if (end < 0) return emptyList()
        val decoded = UNICODE_ESCAPE_REGEX.replace(
            html.substring(contentStart, end),
        ) { match ->
            match.groupValues[1].toInt(16).toChar().toString()
        }
        val fromJson = try {
            val array = JSONArray(decoded)
            (0 until array.length()).mapNotNull { i ->
                array.optJSONObject(i)?.optText("src")
                    ?.replace("\\/", "/")
                    ?.takeIf { it.startsWith("http") }
            }
        } catch (e: Exception) {
            emptyList()
        }
        if (fromJson.isNotEmpty()) return fromJson.distinct()
        // Fallback: full-size image URLs in the decoded payload
        // (thumbnails live under /tbn/ and are excluded).
        return IMAGE_URL_REGEX.findAll(decoded.replace("\\/", "/"))
            .map { it.value }
            .filter { "/tbn/" !in it }
            .distinct()
            .toList()
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    // ------------------------------------------------------------------
    // HTTP helpers
    // ------------------------------------------------------------------

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl)
        return if (path.startsWith("/")) path else "/$path"
    }

    private fun parseUploaded(datetime: String?): Long {
        if (datetime.isNullOrBlank()) return 0L
        return try {
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT)
                .apply { timeZone = TimeZone.getTimeZone("UTC") }
                .parse(datetime.trim())?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    private fun cloudflareError(url: String) = IOException(
        "Cloudflare challenge — buka situs di WebView dulu / " +
            "open the site in WebView first: $url",
    )

    private fun isCloudflareChallenge(html: String): Boolean {
        // Normal Naisho pages carry the CF JSD beacon
        // (/cdn-cgi/challenge-platform/scripts/jsd/main.js); that
        // alone is not a challenge. A real challenge page says
        // "Just a moment" / carries cf-challenge markup.
        if (html.length > 120_000) return false
        val head = html.take(30_000)
        val title = head.contains("<title>Just a moment", true) ||
            head.contains("<title>Attention Required", true)
        if (!title) return false
        return head.contains("cf-chl", true) ||
            head.contains("_cf_chl_opt", true) ||
            head.contains("challenge-form", true) ||
            head.contains("/cdn-cgi/challenge-platform/", true)
    }

    private suspend fun fetchHtml(url: String): String {
        val text = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry()
                .use { it.body.string() }
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        if (text.isBlank()) {
            throw IOException("Respons kosong / empty response — $url")
        }
        if (isCloudflareChallenge(text)) throw cloudflareError(url)
        return text
    }

    companion object {
        private val JSON_MEDIA = "application/json".toMediaType()
        private val LAZY_LOAD_REGEX =
            Regex("""__lazyLoad\('([A-Za-z0-9+/=]+)'\)""")
        private val UNICODE_ESCAPE_REGEX =
            Regex("""\\u([0-9a-fA-F]{4})""")
        private val IMAGE_URL_REGEX =
            Regex("""https://[^" ]+""")
    }
}
