package eu.kanade.tachiyomi.multisrc.genericen

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.multisrc.hostlock.optText

import android.util.Base64
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CancellationException
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URI
import java.util.Calendar
import java.util.Locale

/**
 * Generic English comic-site engine (28 Dec 2026).
 *
 * One thin module per site subclasses this with just a name and base URL;
 * the engine covers as many English comic themes as plain HTML allows:
 *
 *  - Madara (WordPress): /manga/?m_orderby=views|trending|latest|alphabet
 *    with /manga/page/N/ pagination, .page-item-detail cards,
 *    li.wp-manga-chapter, .reading-content reader, chapter AJAX
 *    (POST <manga>/ajax/chapters/, admin-ajax manga_get_chapters).
 *  - MangaThemesia / MangaStream (WordPress): /manga/?order=popular|
 *    update|title&page=N, .bsx cards, #chapterlist, ts_reader JSON,
 *    admin-ajax get_chapters.
 *  - MangaReader / MangaStream-style and custom sites: /series/,
 *    /comics/, /browse, /popular, /latest archives, generic card
 *    selectors, then an anchor-scan fallback (series-shaped hrefs).
 *  - Search: WordPress /?s=&post_type=wp-manga, then post_type=manga,
 *    then plain /?s=, then /search?q=|query=|keyword=, /browse?search=.
 *
 * Listing URLs are probed in order and the first strategy that parses
 * into titles wins; the winner is cached per mode (popular / latest /
 * A-Z / search) so later pages and visits go straight to it. Probing
 * only happens on page 1 (or a fresh search): a cached strategy that
 * returns an empty or 404 page beyond page 1 is the end of the list,
 * never a reason to fall through to the homepage and repeat titles.
 *
 * Honest limits: sites that need JavaScript, a JSON API, login, or that
 * sit behind a Cloudflare challenge will fail with a message saying so
 * (open in WebView) instead of a silent empty list. Madara's
 * madara_load_more AJAX pagination is not used -- the same archive is
 * reachable server-side via /manga/page/N/ on Madara sites. Genre
 * filtering is not offered (values are site-specific; see Filters.kt).
 *
 * versionId = 2 so source IDs differ from Keiyoushi's extensions of the
 * same name/lang (versionId 1 would collide and mix libraries).
 */
abstract class GenericEnSource(
    override val name: String,
    baseUrl: String,
    override val lang: String = "en",
    // Known-Madara sites (upstream theme=madara): only Madara listing
    // URLs, so the first request is already the right one. Probing
    // MangaThemesia//latest/homepage//series/ first is a burst of
    // junk requests that Cloudflare-fronted Madara sites (Borat
    // Scans, 28 Dec 2026) answer with a challenge even after the
    // user solved it in WebView.
    private val madaraOnly: Boolean = false,
) : HttpSource() {
    init { HostLock.verify() }

    override val baseUrl: String = baseUrl.trimEnd('/')
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: the app default UA must match the WebView UA, or
    // Cloudflare clearance solved in WebView (mobile) is rejected for
    // OkHttp requests claiming desktop Windows Chrome, looping the
    // challenge. Referer: image CDNs used by these sites commonly
    // hotlink-protect.
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override fun getFilterList(): FilterList = genericEnFilters()

    // ------------------------------------------------------------------
    // HTTP
    // ------------------------------------------------------------------

    /** Cloudflare challenge: probing more URLs cannot help, fail fast. */
    private class CloudflareException(url: String) : IOException(
        "Cloudflare challenge — buka situs di WebView dulu / " +
            "open the site in WebView first: $url",
    )

    private suspend fun fetchHtml(url: String, body: FormBody? = null, referer: String? = null): String {
        val requestHeaders = if (referer == null && body == null) {
            headers
        } else {
            headersBuilder()
                .set("Referer", referer ?: "$baseUrl/")
                .apply { if (body != null) set("X-Requested-With", "XMLHttpRequest") }
                .build()
        }
        val request = if (body == null) GET(url, requestHeaders) else POST(url, requestHeaders, body)
        val response = try {
            client.newCall(request).awaitSuccessRetry()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // awaitSuccessRetry throws with the HTTP code in its message;
            // always attach the URL so the user sees what actually failed.
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        response.use {
            if (!it.isSuccessful) throw IOException("HTTP ${it.code} — $url")
            val html = it.body.string()
            if (html.isBlank()) throw IOException("Respons kosong / empty response — $url")
            if (isCloudflareChallenge(html)) throw CloudflareException(url)
            return html
        }
    }

    private fun isCloudflareChallenge(html: String): Boolean {
        val head = html.take(20_000)
        if (head.contains("Just a moment", ignoreCase = true) ||
            head.contains("cf-challenge", ignoreCase = true) ||
            head.contains("Attention Required", ignoreCase = true)
        ) {
            return true
        }
        // Normal pages behind Cloudflare carry the JSD beacon
        // (/cdn-cgi/challenge-platform/scripts/jsd/main.js); that
        // alone is not a challenge (Naisho, 28 Dec 2026: every
        // page false-positived even after WebView clearance).
        val withoutJsd = head.replace(
            "challenge-platform/scripts/jsd", "", ignoreCase = true,
        )
        return withoutJsd.contains("challenge-platform", ignoreCase = true)
    }

    private suspend fun fetchDocument(url: String): Document =
        Jsoup.parse(fetchHtml(url), url)

    // ------------------------------------------------------------------
    // Listing strategies: popular / latest / A-Z / search
    // ------------------------------------------------------------------

    private class Strategy(val label: String, val url: (Int) -> String)

    // Winning strategy index per mode, -1 = not probed yet.
    @Volatile private var popularStrategy = -1
    @Volatile private var latestStrategy = -1
    @Volatile private var azStrategy = -1
    @Volatile private var searchStrategy = -1

    // Last listing page seen per mode, to stop paging when a site
    // ignores the page parameter and repeats page 1 (load-more themes
    // whose AJAX endpoint we do not call). Keyed by modeLabel.
    @Volatile private var lastListingMode = ""
    @Volatile private var lastListingPage = 0
    @Volatile private var lastListingUrls: Set<String> = emptySet()

    /** WordPress pretty-permalink pagination: /manga/page/2/?m_orderby=views */
    private fun wpUrl(path: String, page: Int, vararg params: Pair<String, String>): String {
        val pagedPath = if (page > 1) path + "page/$page/" else path
        return buildUrl(pagedPath, params.toList())
    }

    /** Query-string pagination: /manga/?order=popular&page=2 (also paged=). */
    private fun queryUrl(
        path: String,
        page: Int,
        pageParam: String = "page",
        vararg params: Pair<String, String>,
    ): String = buildUrl(path, params.toList() + (pageParam to page.toString()))

    private fun buildUrl(path: String, params: List<Pair<String, String>>): String {
        val builder = (baseUrl + path).toHttpUrl().newBuilder()
        params.forEach { builder.addQueryParameter(it.first, it.second) }
        return builder.build().toString()
    }

    private fun popularStrategies(): List<Strategy> = if (madaraOnly) listOf(
        Strategy("Madara views") { page -> wpUrl("/manga/", page, "m_orderby" to "views") },
        Strategy("Madara trending") { page -> wpUrl("/manga/", page, "m_orderby" to "trending") },
        Strategy("manga archive") { page -> wpUrl("/manga/", page) },
    ) else listOf(
        Strategy("Madara views") { page -> wpUrl("/manga/", page, "m_orderby" to "views") },
        Strategy("Madara trending") { page -> wpUrl("/manga/", page, "m_orderby" to "trending") },
        Strategy("MangaThemesia popular") { page -> queryUrl("/manga/", page, params = arrayOf("order" to "popular")) },
        Strategy("manga archive") { page -> wpUrl("/manga/", page) },
        Strategy("series archive") { page -> queryUrl("/series/", page) },
        Strategy("comics archive") { page -> queryUrl("/comics/", page) },
        Strategy("popular page") { page -> queryUrl("/popular", page) },
        Strategy("browse archive") { page -> queryUrl("/browse", page) },
        Strategy("homepage") { page -> wpUrl("/", page) },
    )

    private fun latestStrategies(): List<Strategy> = if (madaraOnly) listOf(
        Strategy("Madara latest") { page -> wpUrl("/manga/", page, "m_orderby" to "latest") },
        Strategy("manga archive") { page -> wpUrl("/manga/", page) },
    ) else listOf(
        Strategy("Madara latest") { page -> wpUrl("/manga/", page, "m_orderby" to "latest") },
        Strategy("MangaThemesia update") { page -> queryUrl("/manga/", page, params = arrayOf("order" to "update")) },
        Strategy("latest page") { page -> queryUrl("/latest", page) },
        Strategy("latest-updates page") { page -> queryUrl("/latest-updates", page) },
        Strategy("homepage") { page -> wpUrl("/", page) },
        Strategy("manga archive") { page -> wpUrl("/manga/", page) },
        Strategy("series archive") { page -> queryUrl("/series/", page) },
    )

    private fun azStrategies(): List<Strategy> = if (madaraOnly) listOf(
        Strategy("Madara alphabet") { page -> wpUrl("/manga/", page, "m_orderby" to "alphabet") },
    ) else listOf(
        Strategy("Madara alphabet") { page -> wpUrl("/manga/", page, "m_orderby" to "alphabet") },
        Strategy("MangaThemesia title") { page -> queryUrl("/manga/", page, params = arrayOf("order" to "title")) },
        Strategy("WordPress title order") {
            page -> wpUrl("/manga/", page, "orderby" to "title", "order" to "asc")
        },
    )

    private fun searchStrategies(query: String): List<Strategy> = if (madaraOnly) listOf(
        Strategy("WordPress wp-manga search") {
            page -> queryUrl("/", page, "paged", "s" to query, "post_type" to "wp-manga")
        },
    ) else listOf(
        Strategy("WordPress wp-manga search") {
            page -> queryUrl("/", page, "paged", "s" to query, "post_type" to "wp-manga")
        },
        Strategy("WordPress manga search") {
            page -> queryUrl("/", page, "paged", "s" to query, "post_type" to "manga")
        },
        Strategy("WordPress search") { page -> queryUrl("/", page, "paged", "s" to query) },
        Strategy("search?q=") { page -> queryUrl("/search", page, params = arrayOf("q" to query)) },
        Strategy("search?query=") { page -> queryUrl("/search", page, params = arrayOf("query" to query)) },
        Strategy("search?keyword=") { page -> queryUrl("/search", page, params = arrayOf("keyword" to query)) },
        Strategy("browse?search=") { page -> queryUrl("/browse", page, params = arrayOf("search" to query)) },
    )

    override suspend fun getPopularManga(page: Int): MangasPage = runStrategies(
        strategies = popularStrategies(),
        page = page,
        cachedIndex = popularStrategy,
        onWinner = { popularStrategy = it },
        emptyIsError = true,
        modeLabel = "popular",
    )

    override suspend fun getLatestUpdates(page: Int): MangasPage = runStrategies(
        strategies = latestStrategies(),
        page = page,
        cachedIndex = latestStrategy,
        onWinner = { latestStrategy = it },
        emptyIsError = true,
        modeLabel = "latest",
    )

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        if (query.isNotBlank()) {
            // Zero results is a legitimate search outcome, not an error --
            // unless every strategy failed at HTTP level (site down /
            // blocked), which runStrategies still surfaces.
            return runStrategies(
                strategies = searchStrategies(query.trim()),
                page = page,
                cachedIndex = searchStrategy,
                onWinner = { searchStrategy = it },
                emptyIsError = false,
                modeLabel = "search",
            )
        }
        val sort = filters.filterIsInstance<SortFilter>().firstOrNull()?.value ?: "popular"
        return when (sort) {
            "latest" -> getLatestUpdates(page)
            "az" -> runStrategies(
                strategies = azStrategies(),
                page = page,
                cachedIndex = azStrategy,
                onWinner = { azStrategy = it },
                emptyIsError = true,
                modeLabel = "A-Z",
            )
            else -> getPopularManga(page)
        }
    }

    /**
     * Try listing strategies in order (cached winner first) until one
     * parses into titles. See the class doc for the caching/end-of-list
     * rules. [emptyIsError] only applies to page 1: paging past the end
     * is an empty page, never an error.
     */
    private suspend fun runStrategies(
        strategies: List<Strategy>,
        page: Int,
        cachedIndex: Int,
        onWinner: (Int) -> Unit,
        emptyIsError: Boolean,
        modeLabel: String,
    ): MangasPage {
        val order = if (cachedIndex in strategies.indices) {
            listOf(cachedIndex) + strategies.indices.filter { it != cachedIndex }
        } else {
            strategies.indices.toList()
        }
        var anyDocument = false
        var lastError: String? = null
        for (index in order) {
            val url = strategies[index].url(page)
            val doc = try {
                fetchDocument(url)
            } catch (e: CloudflareException) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e.message
                // Cached winner 404ing past page 1 = end of pagination
                // (WordPress archives 404 beyond the last page).
                if (index == cachedIndex && page > 1) return MangasPage(emptyList(), false)
                continue
            }
            anyDocument = true
            val items = parseCards(doc)
            if (items.isNotEmpty()) {
                // Page parameter ignored by the site: the exact same
                // titles as the previous page means the list ended,
                // not another page of duplicates (GE-2 guard for the
                // lowered no-pagination threshold below).
                val urls = items.map { it.url }.toSet()
                if (page > 1 && modeLabel == lastListingMode &&
                    page == lastListingPage + 1 && urls == lastListingUrls
                ) {
                    return MangasPage(emptyList(), false)
                }
                lastListingMode = modeLabel
                lastListingPage = page
                lastListingUrls = urls
                onWinner(index)
                return MangasPage(items, hasNextPage(doc, items, page))
            }
            // Cached winner returning an empty page past page 1 is the
            // end of the list; probing the homepage here would repeat
            // titles the user already saw.
            if (index == cachedIndex && page > 1) return MangasPage(emptyList(), false)
        }
        if (page == 1 && (emptyIsError || !anyDocument)) {
            val tried = strategies.joinToString(", ") { it.label }
            val cause = lastError?.let { " Last error: $it." } ?: ""
            throw IOException(
                "Tidak ada judul ditemukan / no titles parsed ($modeLabel; " +
                    "tried: $tried).$cause Site may need JavaScript/login, " +
                    "or be blocked — try opening it in WebView: $baseUrl",
            )
        }
        return MangasPage(emptyList(), false)
    }

    private fun hasNextPage(doc: Document, items: List<SManga>, page: Int): Boolean {
        val nextLink = doc.selectFirst(
            "a.next, .pagination .next a, a[rel=next], .nav-links .next, " +
                "a.page-numbers.next, .hpage a.r, " +
                ".pagination .active + li a, .pagination .current + li a, " +
                ".page-numbers.current + a.page-numbers, " +
                // WP-PageNavi / load-more themes (GE-2): the old closed
                // class list missed these, so a full first page read as
                // the last page.
                ".nextpostslink, a.next-posts, .wp-pagenavi .nextpostslink, " +
                ".load-more a, a.load-more, button.load-more, #load-more, " +
                ".ajax-load-more, .madara-load-more, " +
                ".pagination a:contains(Next), .nav-links a:contains(Next), " +
                ".pagination a:contains(Selanjutnya), " +
                "button:contains(Load More), a:contains(Load More)",
        )
        if (nextLink != null) return true
        // Numeric-only pagination (no next class at all): a page link
        // beyond the current page proves there is a next page.
        if (hasPageLinkBeyond(doc, page)) return true
        // A pagination block with no next link means this is the last page.
        if (doc.selectFirst(
                ".pagination, .nav-links, .page-numbers, .hpage, .wp-pagenavi",
            ) != null
        ) return false
        // No pagination block at all: assume more from a small full page.
        // The old >= 10 threshold stranded per_page 5-9 sites on page 1
        // (GE-2); a repeated page is caught by the duplicate guard in
        // runStrategies, and an empty/404 page past page 1 ends the list.
        return items.size >= 5
    }

    /** True when a pagination link points past [page] (/page/N/, ?page=N). */
    private fun hasPageLinkBeyond(doc: Document, page: Int): Boolean =
        doc.select(
            ".pagination a[href], .nav-links a[href], " +
                ".wp-pagenavi a[href], a.page-numbers[href]",
        ).any { link ->
            val href = link.absUrl("href").ifBlank { link.attr("href") }
            val linked = PAGE_LINK_REGEX.find(href)
                ?.groupValues?.drop(1)?.firstOrNull { it.isNotBlank() }
                ?.toIntOrNull()
                ?: link.text().trim().toIntOrNull()
            linked != null && linked > page
        }

    // ------------------------------------------------------------------
    // Card parsing (browse / search lists)
    // ------------------------------------------------------------------

    /**
     * Every card selector is evaluated and compared (GE-1, 29 Dec 2026).
     * The old rule returned the first selector with >= 4 titles, so a
     * 5-title carousel/widget in <main> beat the real 24-title grid
     * below it -- the "mentok 5" pattern. Now widget-marked containers
     * are filtered per selector, and the earliest (most specific)
     * candidate at least half the size of the largest candidate wins:
     * widget 5 vs grid 24 picks the grid, while Madara .page-item-detail
     * 24 vs generic .item 30 (grid + related) still picks Madara, and
     * .bsx 30 vs homepage-section .utao 56 still picks .bsx.
     */
    private fun parseCards(doc: Document): List<SManga> {
        val candidates = mutableListOf<List<SManga>>()
        for (selector in CARD_SELECTORS) {
            val elements = doc.select(selector).filterNot { isInChrome(it) }
            val items = mainGridElements(elements)
                .mapNotNull { parseCard(it) }
                .distinctBy { it.url }
            if (items.isNotEmpty()) candidates += items
        }
        var anchors = anchorFallback(doc, includeWidget = false)
        if (anchors.size < 4) {
            // Widget-inclusive anchor scan only when it clearly reveals
            // a grid the selectors missed; otherwise it would re-add a
            // widget to a legitimately small search page.
            val inclusive = anchorFallback(doc, includeWidget = true)
            val bestSelector = candidates.maxOfOrNull { it.size } ?: 0
            if (inclusive.size >= maxOf(12, 3 * bestSelector)) anchors = inclusive
        }
        if (anchors.isNotEmpty()) candidates += anchors
        if (candidates.isEmpty()) return emptyList()
        val largest = candidates.maxOf { it.size }
        return candidates.first { it.size * 2 >= largest }
    }

    /**
     * Drop cards inside widget/carousel/slider/related containers when
     * a real main grid remains outside them. If nearly everything is
     * widget-marked (the grid itself is a slider, or the whole content
     * wrapper carries a widget class), keep all elements instead.
     */
    private fun mainGridElements(elements: List<Element>): List<Element> {
        val main = elements.filterNot { isInWidget(it) }
        return if (main.isNotEmpty() &&
            (main.size >= 3 || main.size * 2 >= elements.size)
        ) main else elements
    }

    /** Header/nav/footer/sidebar chrome never holds the main grid. */
    private fun isInChrome(element: Element): Boolean =
        element.closest("header, nav, footer, aside, .sidebar, #sidebar") != null

    /**
     * Ancestor marked as a widget/carousel/slider/related rail. The
     * card's own classes are not checked (a grid card may itself carry
     * e.g. a slider-item class), and "popular"/"trending" are
     * deliberately not markers: a Popular listing grid legitimately
     * lives inside such a section, and the size comparison in
     * parseCards already handles unmarked widgets.
     */
    private fun isInWidget(element: Element): Boolean =
        element.parents().any { parent ->
            val marker = (parent.className() + " " + parent.id())
                .lowercase(Locale.ROOT)
            WIDGET_MARKERS.any { it in marker }
        }

    private fun parseCard(element: Element): SManga? {
        // Prefer an anchor that carries a title or wraps the cover; some
        // cards also link genre/author/chapter inside the same element.
        val anchors = element.select("a[href]").filter { isSeriesHref(it.absUrl("href")) }
        val link = anchors.firstOrNull { it.attr("title").isNotBlank() }
            ?: anchors.firstOrNull { it.selectFirst("img") != null }
            ?: anchors.firstOrNull()
            ?: return null
        val href = link.absUrl("href").ifBlank { link.attr("href") }
        // Madara cards can put a language badge anchor FIRST inside the
        // heading (<a href="/comic-tag/english/"><span
        // class="manga-title-badges">flag emoji</span></a>, seen on
        // AllPornComics.co 28 Dec 2026): taking the first heading
        // anchor made every grid title just the flag. Skip badge
        // anchors and take the first candidate that cleans to a title.
        val headingTitle = element
            .select("h2 a, h3 a, h4 a, h5 a, .tt, .title, .manga-title, .series-title")
            .firstNotNullOfOrNull { candidate ->
                if (candidate.selectFirst(".manga-title-badges") != null) {
                    null
                } else {
                    cleanTitle(candidate.text())
                }
            }
        val title = headingTitle
            ?: cleanTitle(element.selectFirst("h2, h3, h4, h5")?.text())
            ?: cleanTitle(link.attr("title").ifBlank { null })
            ?: cleanTitle(element.selectFirst("img")?.attr("alt")?.ifBlank { null })
            ?: cleanTitle(link.text())
            ?: return null
        return SManga.create().apply {
            url = pathOf(href)
            this.title = title
            thumbnail_url = coverOf(element)
        }
    }

    /**
     * Last-resort list scan: every anchor whose href is series-shaped
     * (/manga/<slug>, /series/<slug>, /comic/<slug>, /title/<slug>,
     * /read/<slug>...), grouped by URL, chapter links dropped. Titles
     * come from the anchor text / title attribute / cover alt, longest
     * non-junk candidate wins per URL.
     */
    private fun anchorFallback(doc: Document, includeWidget: Boolean): List<SManga> {
        val byUrl = LinkedHashMap<String, SManga>()
        for (anchor in doc.select("a[href]")) {
            if (isInChrome(anchor)) continue
            if (!includeWidget && isInWidget(anchor)) continue
            val href = anchor.absUrl("href").ifBlank { anchor.attr("href") }
            if (!isSeriesHref(href) || !SERIES_PATH_REGEX.containsMatchIn(pathOnly(href))) continue
            val title = cleanTitle(
                anchor.attr("title").ifBlank { null }
                    ?: anchor.selectFirst("img")?.attr("alt")?.ifBlank { null }
                    ?: anchor.text(),
            )
            val key = pathOf(href)
            val existing = byUrl[key]
            if (existing == null) {
                if (title == null) continue
                byUrl[key] = SManga.create().apply {
                    url = key
                    this.title = title
                    thumbnail_url = coverOf(anchor)
                }
            } else {
                if (title != null && title.length > existing.title.length) existing.title = title
                if (existing.thumbnail_url == null) existing.thumbnail_url = coverOf(anchor)
            }
            if (byUrl.size >= 100) break
        }
        return byUrl.values.toList()
    }

    /** Cover from an <img>, a data-setbg/data-bg element, or CSS background. */
    private fun coverOf(element: Element): String? {
        element.select("img").firstNotNullOfOrNull { imgUrl(it) }?.let { return it }
        element.select("[data-setbg], [data-bg], [data-background]").firstNotNullOfOrNull { el ->
            resolveUrl(el.absUrl("data-setbg").ifBlank { el.absUrl("data-bg") }
                .ifBlank { el.absUrl("data-background") })
        }?.let { return it }
        val style = element.select("[style*=background]").firstOrNull()?.attr("style") ?: return null
        val raw = CSS_URL_REGEX.find(style)?.groupValues?.get(1) ?: return null
        return resolveUrl(raw)
    }

    /** Real image URL from an <img>, skipping lazy placeholders and icons. */
    private fun imgUrl(img: Element): String? {
        val srcset = img.attr("data-srcset").ifBlank { img.attr("srcset") }
        val candidates = listOf(
            img.attr("abs:data-src"),
            img.attr("abs:data-lazy-src"),
            img.attr("abs:data-original"),
            // Cloudflare Rocket Loader: real URL in data-cfsrc, src is a
            // data: placeholder.
            img.attr("abs:data-cfsrc"),
            // Largest srcset entry is conventionally listed last.
            srcset.split(",").lastOrNull()?.trim()?.substringBefore(" ")
                ?.let { resolveUrl(it) },
            img.attr("abs:src"),
        )
        return candidates.firstOrNull { candidate ->
            !candidate.isNullOrBlank() &&
                !candidate.startsWith("data:") &&
                !candidate.lowercase(Locale.ROOT).endsWith(".svg") &&
                "/flags/" !in candidate &&
                "placeholder" !in candidate.lowercase(Locale.ROOT) &&
                "gravatar" !in candidate.lowercase(Locale.ROOT)
        }
    }

    private fun resolveUrl(raw: String?): String? {
        val url = raw?.trim()?.replace("\\/", "/")?.trim('"', '\'') ?: return null
        return when {
            url.isBlank() || url.startsWith("data:") -> null
            url.startsWith("http://") || url.startsWith("https://") -> url
            url.startsWith("//") -> "https:$url"
            url.startsWith("/") -> origin() + url
            else -> null
        }
    }

    private fun origin(): String = runCatching {
        val uri = URI(baseUrl)
        "${uri.scheme}://${uri.host}" + if (uri.port > 0) ":${uri.port}" else ""
    }.getOrDefault(baseUrl)

    private fun hostOf(url: String): String? =
        runCatching { URI(url).host?.lowercase(Locale.ROOT)?.removePrefix("www.") }.getOrNull()

    private fun pathOnly(url: String): String =
        runCatching { URI(url).rawPath.orEmpty() }.getOrDefault(url)

    /** Stored SManga/SChapter URL: path+query on this host, full URL elsewhere. */
    private fun pathOf(href: String): String {
        if (hostOf(href) != null && hostOf(href) != hostOf(baseUrl)) return href
        return runCatching {
            val uri = URI(href)
            buildString {
                append(uri.rawPath.ifBlank { "/" })
                uri.rawQuery?.let { append("?").append(it) }
            }
        }.getOrDefault(href.removePrefix(baseUrl))
    }

    /**
     * Could this href be a series detail page? Rejects chapter links,
     * taxonomy/author/pagination/account paths, and nav words. A bare
     * root slug (/some-series/) is allowed here because MangaThemesia
     * series live there; the anchor fallback additionally requires a
     * series-shaped prefix so it stays strict.
     */
    private fun isSeriesHref(href: String): Boolean {
        if (href.isBlank() || href.startsWith("#") || href.startsWith("javascript:", true)) return false
        if (!href.startsWith("http://") && !href.startsWith("https://")) return false
        // Series pages live on the site host (www-insensitive); external
        // anchors in generic .card/.item blocks are ads or affiliates.
        if (hostOf(href) != hostOf(baseUrl)) return false
        val path = pathOnly(href).lowercase(Locale.ROOT)
        if (path.isBlank() || path == "/") return false
        if (CHAPTER_HREF_REGEX.containsMatchIn(path)) return false
        if (href.contains("?s=") || href.contains("action=")) return false
        val segments = path.split('/').filter { it.isNotBlank() }
        if (segments.any { it in BAD_SEGMENTS }) return false
        if (segments.size == 1 && segments[0] in NAV_WORDS) return false
        return true
    }

    /** Cleaned card title, or null when the text is junk / a chapter label. */
    private fun cleanTitle(raw: String?): String? {
        var title = raw?.replace(WHITESPACE_REGEX, " ")?.trim().orEmpty()
        if (title.isBlank()) return null
        // Card anchors often read "Series Title Chapter 12".
        title = title.replace(TRAILING_CHAPTER_REGEX, "").trim()
        // Language badge flags / decorative emoji prefixing a title
        // (Madara .manga-title-badges) are not part of the title.
        title = title.replace(LEADING_EMOJI_REGEX, "").trim()
        if (title.length < 2) return null
        // Emoji/symbol-only text (a lone flag badge) is not a title.
        if (title.none { it.isLetterOrDigit() }) return null
        if (title.all { it.isDigit() || it == '.' }) return null
        if (CHAPTER_LABEL_REGEX.matches(title)) return null
        if (title.lowercase(Locale.ROOT) in JUNK_TITLES) return null
        return title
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
        val url = getMangaUrl(manga)
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        // One page carries both details and (usually) the chapter list.
        val doc = fetchDocument(url)
        val details = if (fetchDetails) parseDetails(doc, manga) else manga
        val chapterList = if (fetchChapters) parseChapters(doc, url) else chapters
        return SMangaUpdate(details, chapterList)
    }

    private fun parseDetails(doc: Document, manga: SManga): SManga {
        val title = cleanTitle(
            doc.selectFirst(
                ".post-title h1, h1.entry-title, .series-title, .manga-title, h1",
            )?.text(),
        )
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")
                ?.substringBefore(" | ")?.trim()?.ifBlank { null }
            ?: manga.title.takeIf { it.isNotBlank() }
            ?: throw IOException("Judul tidak ditemukan / title not parsed — ${doc.location()}")

        // Label -> value rows across themes: Madara .post-content_item /
        // .post-status (.summary-heading + .summary-content),
        // MangaThemesia .fmed/.imptdt/.spe, generic tables and dt/dd.
        val info = mutableMapOf<String, String>()
        fun putInfo(label: String, value: String) {
            val key = label.lowercase(Locale.ROOT).trim().trimEnd(':')
                .removeSuffix("(s)").trim()
            val clean = value.replace(WHITESPACE_REGEX, " ").trim().trimStart(':', ' ')
            if (key.isNotBlank() && key.length <= 40 && clean.isNotBlank() && clean != "-") {
                info.putIfAbsent(key, clean)
            }
        }
        doc.select(
            ".post-content_item, .post-status, .fmed, .imptdt, .spe span, " +
                ".infotable tr, table.info tr, .info-item, .detail-item, " +
                // Manga18.Club: .detail_listInfo .item > .info_label +
                // .info_value (Author/Artist/Status/Other name).
                ".detail_listInfo .item",
        ).forEach { row ->
            val labelElement = row.selectFirst(
                ".summary-heading, .summary-title, b, strong, th, .label, " +
                    ".info_label",
            )
            val label = (labelElement?.text() ?: row.ownText()).trim()
            if (label.isBlank()) return@forEach
            val value = row.selectFirst(
                ".summary-content, td:last-child, .value, .info_value",
            )?.text()
                ?: row.text().removePrefix(labelElement?.text().orEmpty())
            putInfo(label, value)
        }
        doc.select("dt").forEach { dt ->
            val dd = dt.nextElementSibling()
            if (dd != null && dd.tagName() == "dd") putInfo(dt.text(), dd.text())
        }
        fun infoOf(vararg labels: String): String? =
            labels.firstNotNullOfOrNull { info[it] }

        // Chrome filter matters: header genre menus link every genre.
        val genres = doc.select(
            "a[href*=/genre], .genres-content a, .mgen a, .genre a, .genres a",
        ).filterNot { isInChrome(it) }
            .map { it.text().trim() }
            .filter { it.isNotBlank() && it.length <= 40 && !it.equals("genre", true) }
            .distinct()
            .ifEmpty {
                infoOf("genre", "genres")?.split(",")?.map { it.trim() }
                    ?.filter { it.isNotBlank() } ?: emptyList()
            }

        val description = doc.selectFirst(
            ".summary__content, .description-summary, .entry-content, " +
                ".synopsis, .desc, [itemprop=description], .manga-summary",
        )?.let { el ->
            val clone = el.clone()
            clone.select("script, style, .show-more, .read-more").remove()
            // Jsoup text() already normalizes whitespace per paragraph;
            // collapsing again here would destroy the paragraph breaks.
            clone.select("p").joinToString("\n\n") { it.text().trim() }
                .ifBlank { clone.text().trim() }
        }?.trim()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[property=og:description]")?.attr("content")
                ?.trim()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[name=description]")?.attr("content")
                ?.trim()?.takeIf { it.isNotBlank() }

        val altTitles = infoOf("alternative", "other name", "alt name", "alternative name")

        return SManga.create().apply {
            url = manga.url
            this.title = title
            thumbnail_url = doc.select(
                ".summary_image img, .thumb img, img.wp-post-image, .cover img, " +
                    ".series-thumb img, .manga-cover img, .post-thumb img, " +
                    // Manga18.Club detail cover; its og:image host
                    // (azmin.*) is dead, the in-page cdn cover works.
                    ".detail_avatar img",
            ).firstNotNullOfOrNull { imgUrl(it) }
                ?: resolveUrl(doc.selectFirst("meta[property=og:image]")?.attr("content"))
                ?: manga.thumbnail_url
            author = infoOf("author", "writer", "creator")
            artist = infoOf("artist", "illustrator")
            this.description = listOfNotNull(
                description,
                altTitles?.let { "Alternative: $it" },
            ).joinToString("\n\n").takeIf { it.isNotBlank() }
            // lib 1.6 genre is one string: fold type and year in.
            genre = (genres + listOfNotNull(
                infoOf("type"),
                infoOf("release", "released", "year", "published"),
            )).distinct().joinToString().takeIf { it.isNotBlank() }
            status = parseStatus(infoOf("status"))
            initialized = true
        }
    }

    private fun parseStatus(text: String?): Int = when {
        text == null -> SManga.UNKNOWN
        text.contains("ongoing", true) || text.contains("on going", true) ||
            text.contains("updating", true) -> SManga.ONGOING
        text.contains("completed", true) || text.contains("complete", true) ||
            text.contains("finished", true) || text.contains("ended", true) -> SManga.COMPLETED
        text.contains("hiatus", true) -> SManga.ON_HIATUS
        text.contains("cancel", true) || text.contains("dropped", true) -> SManga.CANCELLED
        else -> SManga.UNKNOWN
    }

    /**
     * Chapters from the detail page, then Madara/MangaThemesia AJAX when
     * the page renders none. An empty result is returned as an empty
     * list (details stay visible) rather than failing the whole update:
     * a newly posted series legitimately has no chapters yet, and the
     * reader still errors honestly if a chapter has no pages.
     */
    private suspend fun parseChapters(doc: Document, mangaUrl: String): List<SChapter> {
        val chapters = chapterAnchors(doc, mangaUrl)
        if (chapters.isNotEmpty()) return chapters
        return fetchAjaxChapters(doc, mangaUrl)
    }

    private fun chapterAnchors(root: Element, mangaUrl: String): List<SChapter> {
        val known = root.select(
            "li.wp-manga-chapter a[href], #chapterlist li a[href], .eplister li a[href], " +
                ".listing-chapters_wrap li a[href], .chapters li a[href], " +
                ".chapter-list li a[href], ul.chapters a[href], #chapters a[href], " +
                ".chapterlist a[href], .episodes li a[href], .episode-list a[href]",
        ).filterNot { isInChrome(it) }
        var chapters = known.mapNotNull { parseChapter(it, mangaUrl) }.distinctBy { it.url }
        if (chapters.size < 3) {
            // Known selectors matched nothing (or only first/last-chapter
            // buttons): generic scan for chapter-shaped anchors, keep
            // whichever list is larger.
            val generic = root.select("a[href]")
                .filter { anchor -> !isInChrome(anchor) && isChapterAnchor(anchor) }
                .mapNotNull { parseChapter(it, mangaUrl) }
                .distinctBy { it.url }
            if (generic.size > chapters.size) chapters = generic
        }
        // "Latest chapters" widgets link other series; when enough
        // chapters carry this series' slug, keep only those.
        val slug = pathOnly(mangaUrl).trim('/').substringAfterLast('/')
        if (slug.isNotBlank()) {
            val own = chapters.filter { it.url.contains(slug, ignoreCase = true) }
            if (own.size >= 3) chapters = own
        }
        // Newest first. Only sort when most numbers are known, otherwise
        // document order (already newest-first on these themes) is safer.
        val numbered = chapters.count { it.chapter_number >= 0f }
        return if (chapters.isNotEmpty() && numbered * 2 >= chapters.size) {
            chapters.sortedWith(compareByDescending { it.chapter_number })
        } else {
            chapters
        }
    }

    private fun isChapterAnchor(anchor: Element): Boolean {
        val href = anchor.absUrl("href").ifBlank { anchor.attr("href") }
        if (!href.startsWith("http")) return false
        val path = pathOnly(href)
        if (path.isBlank() || path == "/") return false
        if (path.split('/').any { it.lowercase(Locale.ROOT) in BAD_SEGMENTS }) return false
        if (CHAPTER_HREF_REGEX.containsMatchIn(path)) return true
        // Chapter-shaped text with a non-chapter href, e.g. /read/<slug>/12.
        val text = anchor.text().replace(WHITESPACE_REGEX, " ").trim()
        return text.length <= 120 && CHAPTER_TEXT_REGEX.containsMatchIn(text)
    }

    private fun parseChapter(anchor: Element, mangaUrl: String): SChapter? {
        val href = anchor.absUrl("href").ifBlank { anchor.attr("href") }
        if (!href.startsWith("http")) return null
        if (pathOf(href) == pathOf(mangaUrl)) return null
        val rawText = anchor.text().replace(WHITESPACE_REGEX, " ").trim()
        val number = CHAPTER_TEXT_REGEX.find(rawText)?.groupValues?.get(1)?.toFloatOrNull()
            ?: CHAPTER_HREF_REGEX.find(pathOnly(href))?.let { match ->
                (match.groupValues[1].ifBlank { match.groupValues[2] }).toFloatOrNull()
            }
            ?: -1f
        // Anchor text sometimes drags the release date along
        // ("Chapter 12 - Jan 5, 2026"); strip only a date-like suffix so
        // real subtitles ("Chapter 12 - The Beginning") survive.
        var name = rawText
        val suffix = rawText.substringAfter(" - ", "")
        if (suffix.isNotBlank() && parseDate(suffix) > 0L) {
            name = rawText.substringBefore(" - ").trim()
        }
        if (name.isBlank() || name.length > 120) {
            name = if (number >= 0f) "Chapter ${formatNumber(number)}" else return null
        }
        val row = anchor.closest("li, tr") ?: anchor.parent()
        val dateText = row?.selectFirst("time[datetime]")?.attr("datetime")?.ifBlank { null }
            ?: row?.selectFirst(
                ".chapter-release-date, .chapterdate, .release-date, .date, time",
            )?.text()?.trim()?.ifBlank { null }
        return SChapter.create().apply {
            url = pathOf(href)
            this.name = name
            chapter_number = number
            date_upload = dateText?.let { parseDate(it) } ?: 0L
        }
    }

    private fun formatNumber(number: Float): String =
        if (number % 1f == 0f) number.toInt().toString() else number.toString()

    /**
     * Chapter AJAX fallbacks, in order:
     *  1. Madara current: POST <manga-url>ajax/chapters/ (HTML list).
     *  2. Madara older:   admin-ajax action=manga_get_chapters&manga=<id>.
     *  3. MangaThemesia:  admin-ajax action=get_chapters&id=<id>
     *     (returns <option value="chapter-url">Chapter N</option> rows).
     * Failures are swallowed per-route; an all-empty result is an empty
     * chapter list (see parseChapters). Cloudflare still fails fast.
     */
    private suspend fun fetchAjaxChapters(doc: Document, mangaUrl: String): List<SChapter> {
        val routes = mutableListOf<Pair<String, FormBody?>>()
        routes += (mangaUrl.trimEnd('/') + "/ajax/chapters/") to FormBody.Builder().build()
        postIdOf(doc)?.let { postId ->
            routes += "$baseUrl/wp-admin/admin-ajax.php" to FormBody.Builder()
                .add("action", "manga_get_chapters").add("manga", postId).build()
            routes += "$baseUrl/wp-admin/admin-ajax.php" to FormBody.Builder()
                .add("action", "get_chapters").add("id", postId).build()
        }
        for ((url, body) in routes) {
            val html = try {
                fetchHtml(url, body, referer = mangaUrl)
            } catch (e: CloudflareException) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                continue
            }
            // Full parse, not body fragment: the HTML parser drops
            // <option> rows outside a <select> in fragment context.
            val fragment = Jsoup.parse(html, baseUrl)
            val chapters = chapterAnchors(fragment, mangaUrl).ifEmpty {
                // MangaThemesia get_chapters: <option value="url">Chapter N</option>
                fragment.select("option[value]").mapNotNull { option ->
                    val href = option.absUrl("value").ifBlank { option.attr("value") }
                    val name = option.text().trim()
                    if (!href.startsWith("http") || name.isBlank()) return@mapNotNull null
                    SChapter.create().apply {
                        this.url = pathOf(href)
                        this.name = name
                        chapter_number = CHAPTER_TEXT_REGEX.find(name)
                            ?.groupValues?.get(1)?.toFloatOrNull() ?: -1f
                        date_upload = 0L
                    }
                }.distinctBy { it.url }
                    .sortedWith(compareByDescending { it.chapter_number })
            }
            if (chapters.isNotEmpty()) return chapters
        }
        return emptyList()
    }

    private fun postIdOf(doc: Document): String? {
        doc.selectFirst("link[rel=shortlink]")?.attr("href")
            ?.let { Regex("""[?&]p=(\d+)""").find(it)?.groupValues?.get(1) }
            ?.let { return it }
        Regex("""postid-(\d+)""").find(doc.body().className())
            ?.groupValues?.get(1)?.let { return it }
        doc.selectFirst("input[name=manga_id], input#manga_id, [data-post-id]")
            ?.let { el ->
                (el.attr("value").ifBlank { el.attr("data-post-id") })
                    .takeIf { it.all { c -> c.isDigit() } && it.isNotBlank() }
                    ?.let { return it }
            }
        return Regex(""""(?:manga_id|series_id|post_id)"\s*:\s*"?(\d+)""")
            .find(doc.html())?.groupValues?.get(1)
    }

    // ------------------------------------------------------------------
    // Reader pages
    // ------------------------------------------------------------------

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter)
        val doc = fetchDocument(url)
        var images = tsReaderImages(doc)?.takeIf { it.isNotEmpty() }
            ?: containerImages(doc).ifEmpty { genericReaderImages(doc) }
        // The cover (og:image) sometimes rides along in the reader
        // container; it is not page 1 when real pages follow.
        val cover = resolveUrl(doc.selectFirst("meta[property=og:image]")?.attr("content"))
        if (cover != null && images.size > 1) images = images.filter { it != cover }
        if (images.isEmpty()) {
            if (doc.selectFirst(".post-password-form") != null) {
                throw IOException("Chapter dilindungi password / password-protected chapter — $url")
            }
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka chapter di WebView / open the chapter in WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    /**
     * ts_reader.run({... "sources":[{"images":[...]}]}) embedded JSON
     * (MangaThemesia reader). Variants handled: the whole call hidden in
     * a base64 data: script src, no trailing semicolon, and the image
     * array keyed "imageUrls" instead of "images".
     */
    private fun tsReaderImages(doc: Document): List<String>? {
        val texts = mutableListOf<String>()
        doc.select("script").forEach { script ->
            val data = script.data()
            if (data.contains("ts_reader") || data.contains("\"images\"") ||
                data.contains("\"imageUrls\"") || data.contains("\"pages\"") ||
                data.contains("\"chapterImages\"") ||
                data.contains("slides_p_path")
            ) {
                texts += data
            }
            val src = script.attr("src")
            if (src.startsWith("data:") && src.contains("base64,")) {
                runCatching {
                    val decoded = Base64.decode(
                        src.substringAfter("base64,"),
                        Base64.DEFAULT,
                    ).toString(Charsets.UTF_8)
                    if (decoded.contains("ts_reader") || decoded.contains("images")) {
                        texts += decoded
                    }
                }
            }
        }
        for (text in texts) {
            val runIndex = text.indexOf("ts_reader.run(")
            if (runIndex >= 0) {
                val jsonStart = text.indexOf('{', runIndex)
                if (jsonStart >= 0) {
                    extractBalancedJson(text, jsonStart)?.let { jsonText ->
                        parseTsReaderSources(jsonText)?.let { return it }
                    }
                }
            }
            IMAGE_LIST_REGEX.findAll(text).forEach { match ->
                parseImageArray(match.groupValues[1])?.let { return it }
            }
            // Manga18.Club: page URLs only exist as a base64 array
            // (var slides_p_path = ["aHR0cHM6...", ...]) that JS
            // injects into .chapter_boxImages; no <img> in the HTML.
            SLIDES_PATH_REGEX.findAll(text).forEach { match ->
                parseSlidesPath(match.groupValues[1])?.let { return it }
            }
        }
        return null
    }

    /** Balanced-brace JSON object starting at [start], string-aware. */
    private fun extractBalancedJson(text: String, start: Int): String? {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until text.length) {
            val c = text[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return text.substring(start, i + 1)
                }
            }
        }
        return null
    }

    private fun parseTsReaderSources(jsonText: String): List<String>? = runCatching {
        val sources = JSONObject(jsonText).optJSONArray("sources") ?: return null
        // First source with images (Server 1); later sources are mirrors.
        for (i in 0 until sources.length()) {
            val source = sources.optJSONObject(i) ?: continue
            val images = source.optJSONArray("images")
                ?: source.optJSONArray("imageUrls")
                ?: continue
            val urls = imageArrayUrls(images)
            if (urls.isNotEmpty()) return urls
        }
        null
    }.getOrNull()

    private fun parseImageArray(arrayText: String): List<String>? = runCatching {
        imageArrayUrls(JSONArray(arrayText)).takeIf { it.isNotEmpty() }
    }.getOrNull()

    /** slides_p_path entries are base64-encoded page URLs. */
    private fun parseSlidesPath(arrayText: String): List<String>? = runCatching {
        val array = JSONArray(arrayText)
        (0 until array.length())
            .mapNotNull { idx ->
                val encoded = array.optText(idx)?.trim().orEmpty()
                if (encoded.isBlank()) return@mapNotNull null
                runCatching {
                    Base64.decode(encoded, Base64.DEFAULT)
                        .toString(Charsets.UTF_8).trim()
                }.getOrNull()
            }
            .mapNotNull { resolveUrl(it) }
            .filter { isPageImage(it) }
            .distinct()
            .takeIf { it.isNotEmpty() }
    }.getOrNull()

    private fun imageArrayUrls(images: JSONArray): List<String> =
        (0 until images.length())
            .map { idx ->
                // Entries are usually plain URL strings; some variants
                // wrap them as {"url": ...} / {"src": ...}.
                val obj = images.optJSONObject(idx)
                (obj?.optText("url") ?: obj?.optText("src") ?: images.optText(idx))
                    .orEmpty().trim()
            }
            .mapNotNull { resolveUrl(it) }
            .filter { isPageImage(it) }
            .distinct()

    /** Known reader containers: Madara, MangaThemesia, MangaReader-style. */
    private fun containerImages(doc: Document): List<String> =
        doc.select(
            ".reading-content img, .readerarea img, #readerarea img, " +
                ".chapter-content img, #chapter-content img, .page-break img, " +
                "img.wp-manga-chapter-img, #reader img, .reader-content img, " +
                ".entry-content img, [class*=reader] img, " +
                // Manga18.me reader (.read-content, img.p1..pN) and
                // Manga18.Club's JS-filled .chapter_boxImages.
                ".read-content img, .chapter_boxImages img",
        )
            .filterNot { isInChrome(it) }
            .filterNot { isSmallIcon(it) }
            .mapNotNull { imgUrl(it) }
            .filter { isPageImage(it) }
            .distinct()

    /**
     * Last-resort reader scan for unknown containers. Page images are
     * the large repeated <img> set in the article body, a noscript /
     * textarea raw-HTML block, or an image-URL list in a script (the
     * largest same-host group: pages share a CDN host, stray cover/OG
     * images do not). Thresholds keep a cover-only page from posing as
     * a chapter.
     */
    private fun genericReaderImages(doc: Document): List<String> {
        val bodyImgs = doc.select(
            "article img, main img, .post-content img, .content img, #content img",
        ).filterNot { isInChrome(it) || isSmallIcon(it) }
            .mapNotNull { imgUrl(it) }
            .filter { isPageImage(it) }
            .distinct()
        if (bodyImgs.size >= 3) return bodyImgs

        val embedded = mutableListOf<String>()
        doc.select("noscript, textarea").forEach { el ->
            Jsoup.parseBodyFragment(el.html(), baseUrl).select("img")
                .mapNotNull { imgUrl(it) }
                .filter { isPageImage(it) }
                .forEach { embedded += it }
        }
        if (embedded.distinct().size >= 3) return embedded.distinct()

        val scriptUrls = doc.select("script").flatMap { script ->
            IMAGE_URL_REGEX.findAll(script.data().replace("\\/", "/"))
                .map { it.value }
                .toList()
        }.mapNotNull { resolveUrl(it) }
            .filter { isPageImage(it, strict = true) }
            .distinct()
        if (scriptUrls.size >= 3) {
            return scriptUrls.groupBy { hostOf(it) }
                .values.maxByOrNull { it.size } ?: scriptUrls
        }
        return bodyImgs.ifEmpty { embedded.distinct() }
    }

    /** Declared tiny dimensions: icon/avatar, not a page. */
    private fun isSmallIcon(img: Element): Boolean {
        val width = img.attr("width").toIntOrNull() ?: return false
        val height = img.attr("height").toIntOrNull() ?: return false
        return width in 1..199 && height in 1..199
    }

    private fun isPageImage(url: String, strict: Boolean = false): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        if (lower.startsWith("data:") || lower.endsWith(".svg")) return false
        val banned = listOf(
            "logo", "avatar", "banner", "placeholder", "/flags/",
            "favicon", "icon-", "-icon", "ads.", "/ads/", "gravatar",
            "sprite", "spinner", "loading",
        ) + if (strict) listOf("cover", "thumbnail", "thumb") else emptyList()
        if (banned.any { it in lower }) return false
        // Small WordPress thumbnails (cover/avatar sizes), e.g. -150x150;
        // real pages are full-size or large.
        WP_THUMB_REGEX.find(lower)?.let { match ->
            val w = match.groupValues[1].toIntOrNull() ?: 0
            val h = match.groupValues[2].toIntOrNull() ?: 0
            if (w in 1..399 && h in 1..399) return false
        }
        return true
    }

    override fun getMangaUrl(manga: SManga): String =
        if (manga.url.startsWith("http")) manga.url else baseUrl + manga.url

    override fun getChapterUrl(chapter: SChapter): String =
        if (chapter.url.startsWith("http")) chapter.url else baseUrl + chapter.url

    // ------------------------------------------------------------------
    // Dates: English relative and absolute
    // ------------------------------------------------------------------

    internal fun parseDate(text: String, now: Long = System.currentTimeMillis()): Long {
        val clean = text.trim().lowercase(Locale.ROOT)
        if (clean.isBlank()) return 0L
        if (clean.contains("just now") || clean == "today") return now
        if (clean.contains("yesterday")) return now - DAY_MS

        RELATIVE_REGEX.find(clean)?.let { match ->
            val amount = when (match.groupValues[1]) {
                "a", "an" -> 1L
                else -> match.groupValues[1].toLongOrNull() ?: return@let
            }
            val unitMs = when (match.groupValues[2]) {
                "second", "sec" -> 1_000L
                "minute", "min" -> 60_000L
                "hour", "hr" -> 3_600_000L
                "day" -> DAY_MS
                "week" -> 7 * DAY_MS
                "month" -> 30 * DAY_MS
                "year" -> 365 * DAY_MS
                else -> return@let
            }
            return now - amount * unitMs
        }

        // "January 5, 2026" / "Jan 5 2026"
        MONTH_FIRST_REGEX.find(clean)?.let { match ->
            val month = MONTHS[match.groupValues[1]] ?: return@let
            return calendarTime(match.groupValues[3].toInt(), month, match.groupValues[2].toInt())
        }
        // "5 January 2026" / "5th Jan 2026"
        DAY_FIRST_REGEX.find(clean)?.let { match ->
            val month = MONTHS[match.groupValues[2]] ?: return@let
            return calendarTime(match.groupValues[3].toInt(), month, match.groupValues[1].toInt())
        }
        // ISO "2026-01-05" (also the date part of a datetime attribute)
        ISO_REGEX.find(clean)?.let { match ->
            return calendarTime(
                match.groupValues[1].toInt(),
                match.groupValues[2].toInt() - 1,
                match.groupValues[3].toInt(),
            )
        }
        // Numeric "01/05/2026": English sites are month-first; swap only
        // when month-first is impossible (e.g. 25/12/2026).
        NUMERIC_REGEX.find(clean)?.let { match ->
            val first = match.groupValues[1].toInt()
            val second = match.groupValues[2].toInt()
            val year = match.groupValues[3].toInt()
            val (month, day) = if (first > 12) second to first else first to second
            if (month in 1..12 && day in 1..31) return calendarTime(year, month - 1, day)
        }
        return 0L
    }

    private fun calendarTime(year: Int, monthZeroBased: Int, day: Int): Long =
        Calendar.getInstance().apply {
            clear()
            set(year, monthZeroBased, day)
        }.timeInMillis

    private companion object {
        const val DAY_MS = 86_400_000L

        val CARD_SELECTORS = listOf(
            ".page-item-detail", // Madara
            ".c-tabs-item__content", // Madara (alt layout)
            ".bsx", // MangaThemesia
            ".listupd .bs, .utao", // MangaThemesia variants
            ".manga-item", ".series-item", ".comic-item",
            ".manga-card", ".series-card", ".book-item",
            ".grid-item", ".item", ".card", "article", ".thumb",
        )
        val WIDGET_MARKERS = listOf(
            "widget", "carousel", "slider", "swiper", "owl-", "slick",
            "sidebar", "related", "recommend",
        )
        val PAGE_LINK_REGEX = Regex(
            "/page/(\\d+)|[?&](?:paged|page)=(\\d+)",
        )
        val SERIES_PATH_REGEX = Regex(
            """/(?:manga|series|comic|comics|title|titles|book|novel|read|manhwa|manhua)/[^/]+""",
            RegexOption.IGNORE_CASE,
        )
        val CHAPTER_HREF_REGEX = Regex(
            """(?:chapter|episode)[-_/]?(\d+(?:\.\d+)?)|/(?:ch|ep)[-_/](\d+(?:\.\d+)?)""",
            RegexOption.IGNORE_CASE,
        )
        val CHAPTER_TEXT_REGEX = Regex(
            """\b(?:chapter|episode|chap|ch|ep)\.?\s*[-#:]?\s*(\d+(?:\.\d+)?)""",
            RegexOption.IGNORE_CASE,
        )
        val CHAPTER_LABEL_REGEX = Regex(
            """(?:chapter|episode|chap|ch|ep)\.?\s*[-#:]?\s*\d+(?:\.\d+)?""",
            RegexOption.IGNORE_CASE,
        )
        val TRAILING_CHAPTER_REGEX = Regex(
            """\s*[-–—]?\s*(?:chapter|episode)\s*\d+(?:\.\d+)?\s*$""",
            RegexOption.IGNORE_CASE,
        )
        val SLIDES_PATH_REGEX = Regex(
            """slides_p_path\s*=\s*(\[.*?])""",
            RegexOption.DOT_MATCHES_ALL,
        )
        val WHITESPACE_REGEX = Regex("""\s+""")
        // Leading emoji (flag badges are regional-indicator surrogate
        // pairs) plus variation selectors / ZWJ joiners.
        val LEADING_EMOJI_REGEX = Regex(
            """^([\uD83C-\uDBFF][\uDC00-\uDFFF]|\uFE0F|\u200D)+\s*""",
        )
        val CSS_URL_REGEX = Regex("""url\(['"]?([^'")]+)['"]?\)""")
        // "images":[...] / "imageUrls":[...] / "pages":[...] embedded array.
        val IMAGE_LIST_REGEX = Regex(
            """["']?(?:images|imageUrls|pages|pageUrls|chapterImages)["']?\s*[:=]\s*(\[.*?])""",
            RegexOption.DOT_MATCHES_ALL,
        )
        val IMAGE_URL_REGEX = Regex(
            """https?://[^\s"'<>\\]+?\.(?:jpe?g|png|webp|avif)(?:\?[^\s"'<>\\]*)?""",
            RegexOption.IGNORE_CASE,
        )
        val WP_THUMB_REGEX = Regex("""-(\d+)x(\d+)\.(?:jpe?g|png|webp|avif)(?:\?|$)""")
        val RELATIVE_REGEX = Regex(
            """(\d+|a|an)\s+(second|sec|minute|min|hour|hr|day|week|month|year)s?\s+ago""",
        )
        val MONTH_FIRST_REGEX = Regex("""([a-z]+)\s+(\d{1,2})(?:st|nd|rd|th)?,?\s+(\d{4})""")
        val DAY_FIRST_REGEX = Regex("""(\d{1,2})(?:st|nd|rd|th)?\s+([a-z]+)\s+(\d{4})""")
        val ISO_REGEX = Regex("""(\d{4})-(\d{1,2})-(\d{1,2})""")
        val NUMERIC_REGEX = Regex("""(\d{1,2})[/-](\d{1,2})[/-](\d{4})""")
        val MONTHS: Map<String, Int> = mapOf(
            "january" to 0, "jan" to 0,
            "february" to 1, "feb" to 1,
            "march" to 2, "mar" to 2,
            "april" to 3, "apr" to 3,
            "may" to 4,
            "june" to 5, "jun" to 5,
            "july" to 6, "jul" to 6,
            "august" to 7, "aug" to 7,
            "september" to 8, "sep" to 8, "sept" to 8,
            "october" to 9, "oct" to 9,
            "november" to 10, "nov" to 10,
            "december" to 11, "dec" to 11,
        )
        val BAD_SEGMENTS = setOf(
            "genre", "genres", "tag", "tags", "author", "artist",
            "category", "categories", "page", "login", "register",
            "bookmark", "bookmarks", "history", "search", "wp-admin",
            "wp-login.php", "feed", "comments", "manga-genre",
        )
        val NAV_WORDS = setOf(
            "home", "manga", "series", "comics", "comic", "browse",
            "latest", "popular", "search", "genres", "genre", "bookmark",
            "bookmarks", "history", "login", "register", "about",
            "contact", "privacy", "terms", "dmca", "all", "list",
        )
        val JUNK_TITLES = setOf(
            "read more", "more", "view all", "latest", "popular", "home",
            "next", "previous", "prev", "chapter list", "read now",
            "start reading", "bookmark", "login", "register",
        )
    }
}
