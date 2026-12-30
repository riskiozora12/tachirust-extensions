package eu.kanade.tachiyomi.multisrc.mangathemesia

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.multisrc.hostlock.optText

import android.util.Base64
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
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
 * MangaThemesia (WordPress "MangaStream" theme) multisrc, Indonesian focus.
 *
 * Verified live on komikstation.org (27 Dec 2026):
 *  - Popular:  GET /manga/?order=popular&page=N   (30 .bsx items)
 *  - Latest:   GET /manga/?order=update&page=N
 *  - Browse:   GET /manga/?genre[]=<site value>&status=&type=&order=
 *    (genre values are site-specific numeric IDs there, resolved from the
 *    site's own filter form; see Filters.kt)
 *  - Search:   GET /?s=<query>&post_type=manga&paged=N (the theme's search
 *    form; Cloudflare challenged this path from the test network, so it is
 *    form-proven but not response-proven there)
 *  - Detail:   h1.entry-title, .thumb img, .imptdt (Status/Tipe),
 *    .fmed (Penulis/Ilustrator/Terbitan), .mgen a (genre),
 *    .entry-content (sinopsis), #chapterlist li (.chapternum/.chapterdate)
 *  - Reader:   ts_reader.run({..."sources":[{"images":[...]}]}) and
 *    #readerarea img (noscript duplicates deduped)
 *
 * versionId = 2 so source IDs differ from Keiyoushi's MangaThemesia
 * extensions (same name/lang with versionId 1 would collide and mix
 * libraries).
 *
 * HTTP failures always surface as an IOException carrying the status/code
 * and URL; an empty parse on page 1 of popular/latest is an error, never
 * a silent empty list.
 */
abstract class MangaThemesiaSource(
    override val name: String,
    baseUrl: String,
    override val lang: String = "id",
    // Archive slug differs per site: /manga/ on most, /komik/ on
    // Komikmu/KomikRemaja/Mangasusu (proven live 27 Dec 2026).
    private val archivePath: String = "manga",
    // Server-rendered chapter lists only (proven Manhwa List 27 Dec 2026:
    // Lookism detail carries 639 #chapterlist li server-side): an empty
    // #chapterlist container then means the series genuinely has no
    // chapter yet (newly posted), not a parse failure. Leave false for
    // AJAX-loaded lists (Astral Scans) so a broken AJAX stays an error.
    private val emptyChapterListIsValid: Boolean = false,
    // Per-site genre list; generic GENRES does not match adult
    // sites' tags (user reports 29 Dec 2026: Kanzenin, Komik
    // Dewasak, Komik Station, KomikIndo).
    private val genreList: List<Pair<String, String>>? = null,
) : HttpSource() {
    init { HostLock.verify() }

    override val baseUrl: String = baseUrl.trimEnd('/')
    override val supportsLatest = true
    override val versionId = 2

    // Referer: several image CDNs used by these sites hotlink-protect and
    // only serve images when the site itself is the referer. The host
    // builder already carries a browser User-Agent; keep it.
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    override fun getFilterList(): FilterList =
        mangaThemesiaFilters(genreList ?: GENRES)

    // ------------------------------------------------------------------
    // HTTP
    // ------------------------------------------------------------------

    protected suspend fun fetchDocument(url: String): Document {
        val response = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry()
        } catch (e: Exception) {
            // awaitSuccess throws with the HTTP code in its message; always
            // attach the URL so the user sees what actually failed.
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        response.use {
            if (!it.isSuccessful) throw IOException("HTTP ${it.code} — $url")
            val html = it.body.string()
            if (html.isBlank()) throw IOException("Respons kosong / empty response — $url")
            val doc = Jsoup.parse(html, url)
            val title = doc.title()
            // Gelombang 3: challenge asli saja (judul + halaman kecil
            // + markup challenge); halaman normal ber-CF tidak divonis.
            if (html.length < 60_000 &&
                title.contains("Just a moment", ignoreCase = true) &&
                (html.contains("cf-challenge", true) ||
                    html.contains("_cf_chl_opt", true))
            ) {
                throw IOException("Cloudflare challenge — buka situs di browser dulu / open the site in a browser first: $url")
            }
            return doc
        }
    }

    // ------------------------------------------------------------------
    // Lists: popular / latest / search
    // ------------------------------------------------------------------

    override suspend fun getPopularManga(page: Int): MangasPage =
        fetchMangaPage(browseUrl(page, order = "popular"), page, emptyIsError = true)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        fetchMangaPage(browseUrl(page, order = "update"), page, emptyIsError = true)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val hasActiveFilter = filters.any { filter ->
            when (filter) {
                is StatusFilter -> filter.value.isNotBlank()
                is TypeFilter -> filter.value.isNotBlank()
                is GenreGroup -> filter.state.any { it.state != Filter.TriState.STATE_IGNORE }
                else -> false
            }
        }
        if (query.isNotBlank() && hasActiveFilter) {
            // P14-701: query used to kill every filter. Browse keeps
            // genre/status/type server-side; the query is then applied
            // to titles client-side (WP search cannot combine them).
            var order = "popular"; var status = ""; var type = ""
            val included = mutableListOf<GenreFilter>()
            val excludedSlugs = mutableSetOf<String>()
            filters.forEach { filter ->
                when (filter) {
                    is OrderFilter -> order = filter.value
                    is StatusFilter -> status = filter.value
                    is TypeFilter -> type = filter.value
                    is GenreGroup -> filter.state.forEach { genre ->
                        when (genre.state) {
                            Filter.TriState.STATE_INCLUDE -> included += genre
                            Filter.TriState.STATE_EXCLUDE -> excludedSlugs += genre.slug
                        }
                    }
                    else -> Unit
                }
            }
            val tokens = query.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotBlank() }
            val result = fetchMangaPage(
                browseUrl(page, order, status, type, resolveGenreValues(included)),
                page, emptyIsError = false, excludedSlugs = excludedSlugs,
            )
            return MangasPage(
                result.mangas.filter { m ->
                    tokens.all { it in m.title.lowercase(Locale.ROOT) }
                },
                result.hasNextPage,
            )
        }
        if (query.isNotBlank()) {
            // WordPress search ignores the browse filters; the theme's own
            // search form is /?s=<query>&post_type=manga.
            val url = "$baseUrl/".toHttpUrl().newBuilder()
                .addQueryParameter("s", query)
                .addQueryParameter("post_type", "manga")
                // WordPress search paginates with "paged", not "page"
                // (audit EXT-B1-001, 28 Dec 2026): "page" was ignored,
                // so search page 2+ repeated page 1 on all 26 sources.
                .addQueryParameter("paged", page.toString())
                .build().toString()
            // Zero results is a legitimate search outcome, not an error.
            return fetchMangaPage(url, page, emptyIsError = false)
        }
        var order = "popular"
        var status = ""
        var type = ""
        val included = mutableListOf<GenreFilter>()
        val excludedSlugs = mutableSetOf<String>()
        filters.forEach { filter ->
            when (filter) {
                is OrderFilter -> order = filter.value
                is StatusFilter -> status = filter.value
                is TypeFilter -> type = filter.value
                is GenreGroup -> filter.state.forEach { genre ->
                    when (genre.state) {
                        Filter.TriState.STATE_INCLUDE -> included += genre
                        Filter.TriState.STATE_EXCLUDE -> excludedSlugs += genre.slug
                    }
                }
                else -> Unit
            }
        }
        val genreValues = resolveGenreValues(included)
        return fetchMangaPage(
            browseUrl(page, order, status, type, genreValues),
            page,
            emptyIsError = false,
            excludedSlugs = excludedSlugs,
        )
    }

    private fun browseUrl(
        page: Int,
        order: String,
        status: String = "",
        type: String = "",
        genreValues: List<String> = emptyList(),
    ): String {
        val archiveUrl = if (archivePath.isBlank()) "$baseUrl/" else "$baseUrl/$archivePath/"
        val builder = archiveUrl.toHttpUrl().newBuilder()
        genreValues.forEach { builder.addQueryParameter("genre[]", it) }
        builder.addQueryParameter("status", status)
        builder.addQueryParameter("type", type)
        builder.addQueryParameter("order", order)
        builder.addQueryParameter("page", page.toString())
        return builder.build().toString()
    }

    protected suspend fun fetchMangaPage(
        url: String,
        page: Int,
        emptyIsError: Boolean,
        excludedSlugs: Set<String> = emptySet(),
    ): MangasPage {
        val doc = fetchDocument(url)
        // MT-1 (29 Dec 2026): every card selector is evaluated and
        // compared, with header/nav/footer/aside/sidebar chrome and
        // widget/carousel containers filtered out. The old code took
        // every .bsx in the document and only fell back to the grid
        // selectors when .bsx was totally empty, so a 5-title sidebar
        // widget beat a 24-title .utao/.bs grid ("mentok 5"), or 5
        // widget titles polluted the head of a 30-title grid. The
        // earliest (most specific) candidate at least half the size
        // of the largest wins, same rule as GenericEnSource.
        // P11-203: score by non-widget cards. A 13-card widget rail
        // used to beat a 24-card grid under the half-size rule; a
        // candidate whose cards mostly sit in widget containers now
        // scores only its main-grid remainder.
        val candidates = CARD_SELECTORS.mapNotNull { selector ->
            val elements = doc.select(selector).filterNot { isInChrome(it) }
            val main = mainGridElements(elements)
            val items = main.mapNotNull { parseListItem(it, excludedSlugs) }
                .distinctBy { normalizeUrlKey(it.url) }
            if (items.isEmpty()) null else items to elements.count { !isInWidget(it) }
        }
        val items = if (candidates.isEmpty()) {
            emptyList()
        } else {
            val bestScore = candidates.maxOf { it.second }
            val largest = candidates.maxOf { it.first.size }
            candidates.first {
                it.second >= bestScore && it.first.size * 2 >= largest
            }.first
        }
        if (items.isEmpty() && emptyIsError && page == 1) {
            throw IOException("Tidak ada judul ditemukan / no titles parsed (selector .bsx) — $url")
        }
        // Page parameter ignored by the site: identical titles to the
        // previous page means the list ended (MT-2 guard for the
        // lowered no-pagination threshold below).
        val listingKey = url.replace(PAGE_PARAM_REGEX, "")
        val urls = items.map { it.url }
        val previous = synchronized(listingStates) { listingStates[listingKey] }
        if (page > 1 && items.isNotEmpty() && previous != null &&
            page == previous.first + 1 && urls == previous.second
        ) {
            return MangasPage(emptyList(), false)
        }
        synchronized(listingStates) {
            listingStates[listingKey] = page to urls
            while (listingStates.size > 8) {
                listingStates.remove(listingStates.keys.first())
            }
        }
        val hasNext = doc.selectFirst(
            ".pagination a.next, .pagination .next a, a.next.page-numbers, " +
                ".hpage a.r, .pagination a:contains(Next), .pagination a:contains(Selanjutnya), " +
                // Load-more / WP-PageNavi themes (MT-2): the old closed
                // class list missed these.
                ".nextpostslink, a.next-posts, .load-more a, a.load-more, " +
                "button.load-more, #load-more, .ajax-load-more, " +
                "button:contains(Load More), a:contains(Load More), " +
                "button:contains(Muat Lebih), a:contains(Muat Lebih)",
        ) != null ||
            // Numeric-only pagination: a page link beyond this page.
            hasPageLinkBeyond(doc, page) ||
            // No pagination block at all but a full page of items:
            // assume more. The old >= 20 threshold stranded per_page
            // 10-18 load-more sites on page 1 (MT-2); a repeated page
            // is caught by the duplicate guard above.
            (doc.selectFirst(".pagination, .hpage, .wp-pagenavi") == null &&
                items.size >= 8)
        return MangasPage(items, items.isNotEmpty() && hasNext)
    }

    /** Header/nav/footer/sidebar chrome never holds the main grid. */
    private fun isInChrome(element: Element): Boolean =
        element.closest("header, nav, footer, aside, .sidebar, #sidebar") != null

    /**
     * Ancestor marked as a widget/carousel/slider/related rail. The
     * card's own classes are not checked, and "popular"/"trending"
     * are deliberately not markers (a Popular grid legitimately lives
     * in such a section; the candidate size comparison handles
     * unmarked widgets).
     */
    private fun isInWidget(element: Element): Boolean =
        element.parents().any { parent ->
            val marker = (parent.className() + " " + parent.id())
                .lowercase(Locale.ROOT)
            WIDGET_MARKERS.any { it in marker }
        }

    /**
     * Drop widget-rail cards when a real main grid remains outside
     * them; keep everything when nearly all cards are widget-marked
     * (the grid itself is a slider / wrapper carries a widget class).
     */
    private fun mainGridElements(elements: List<Element>): List<Element> {
        val main = elements.filterNot { isInWidget(it) }
        return if (main.isNotEmpty() && main.size * 2 >= elements.size) {
            main
        } else {
            elements
        }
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

    private fun parseListItem(element: Element, excludedSlugs: Set<String>): SManga? {
        val link = element.selectFirst("a[href]") ?: return null
        val href = link.absUrl("href").ifBlank { link.attr("href") }
        if (href.isBlank()) return null
        if (excludedSlugs.isNotEmpty()) {
            // Client-side exclusion, only when the card exposes genres.
            val itemGenres = element.select("a[href*=/genres/], a[href*=/genre/]").mapNotNull { a ->
                a.attr("href").trimEnd('/').substringAfterLast('/').lowercase(Locale.ROOT)
                    .takeIf { it.isNotBlank() }
            }.toSet()
            if (itemGenres.isNotEmpty() && itemGenres.intersect(excludedSlugs).isNotEmpty()) {
                return null
            }
        }
        val title = link.attr("title").ifBlank {
            element.selectFirst(".tt, .bigor .tt, h2, h3")?.text()
        }?.trim().orEmpty()
        if (title.isBlank()) return null
        return SManga.create().apply {
            url = pathOf(href)
            this.title = title
            thumbnail_url = element.select("img").firstNotNullOfOrNull { imgUrl(it) }
        }
    }

    /** Real image URL from an <img>, skipping lazy placeholders and flag icons. */
    private fun imgUrl(img: Element): String? {
        val candidates = listOf(
            img.attr("abs:data-src"),
            img.attr("abs:data-lazy-src"),
            img.attr("abs:data-original"),
            // Cloudflare Rocket Loader: real URL in data-cfsrc, src is a
            // data: placeholder (proven variant on MangaThemesia sites).
            img.attr("abs:data-cfsrc"),
            img.attr("abs:src"),
            widestSrcset(img.attr("srcset"), img),
            widestSrcset(img.attr("data-srcset"), img),
        )
        return candidates.firstOrNull { candidate ->
            !candidate.isNullOrBlank() &&
                !candidate.startsWith("data:") &&
                "/flags/" !in candidate &&
                "placeholder" !in candidate.lowercase(Locale.ROOT)
        }
    }

    /** Widest srcset entry (P14-703), resolved against the document. */
    private fun widestSrcset(srcset: String, img: Element): String? {
        if (srcset.isBlank()) return null
        val entries = Regex("([^,\\s]+)(?:\\s+(\\d+(?:\\.\\d+)?)[wx])?")
            .findAll(srcset).mapNotNull { m ->
                val url = m.groupValues[1].trim()
                if (url.isBlank() || url.startsWith("data:")) null
                else url to (m.groupValues[2].toDoubleOrNull() ?: 0.0)
            }.toList()
        val best = entries.maxByOrNull { it.second }?.first ?: return null
        return when {
            best.startsWith("http") -> best
            best.startsWith("//") ->
                (if (baseUrl.startsWith("https")) "https:" else "http:") + best
            best.startsWith("/") -> baseUrl + best
            else -> img.absUrl("src").substringBeforeLast('/', "") + "/" + best
        }
    }

    private fun normalizeUrlKey(url: String): String =
        url.substringBefore('?').trimEnd('/').lowercase(Locale.ROOT)

    private fun pathOf(href: String): String = runCatching {
        val uri = URI(href)
        buildString {
            append(uri.rawPath.ifBlank { "/" })
            uri.rawQuery?.let { append("?").append(it) }
        }
    }.getOrDefault(href.removePrefix(baseUrl))

    // ------------------------------------------------------------------
    // Genre value resolution (site-specific IDs vs slugs)
    // ------------------------------------------------------------------

    // Last listing page seen (key = URL without its page parameter),
    // to stop paging when a site ignores page= and repeats page 1
    // (load-more themes). See fetchMangaPage.
    // Per-listing state (P11-204): one shared slot let Popular and
    // Latest clobber each other; ordered URL equality means a page
    // with the same set in a different order is not "the end".
    private val listingStates =
        linkedMapOf<String, Pair<Int, List<String>>>()

    @Volatile
    private var genreValueCache: Map<String, String>? = null

    private suspend fun resolveGenreValues(included: List<GenreFilter>): List<String> {
        if (included.isEmpty()) return emptyList()
        val formValues = genreValueCache ?: run {
            val fetched = runCatching {
                val doc = fetchDocument(if (archivePath.isBlank()) "$baseUrl/" else "$baseUrl/$archivePath/")
                val map = mutableMapOf<String, String>()
                doc.select("form.filters input[name='genre[]'], form input[name='genre[]']")
                    .forEach { input ->
                        val value = input.attr("value")
                        if (value.isBlank()) return@forEach
                        val label = input.id().takeIf { it.isNotBlank() }
                            ?.let { doc.selectFirst("label[for='$it']")?.text() }
                            ?: input.parent()?.selectFirst("label")?.text()
                        label?.let { map[normalizeGenre(it)] = value }
                    }
                map
            }.getOrDefault(emptyMap())
            // P11-211: a failed/empty form fetch must not poison the
            // cache for the process lifetime; retry next browse.
            if (fetched.isNotEmpty()) genreValueCache = fetched
            fetched
        }
        // Fall back to the slug: correct on slug-valued sites, and on
        // ID-valued sites a genre missing from the form simply does not
        // filter instead of breaking the whole browse.
        return included.map { formValues[normalizeGenre(it.name)] ?: it.slug }
    }

    private fun normalizeGenre(name: String): String =
        name.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "")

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
        // One page carries both details and the full chapter list.
        val doc = fetchDocument(url)
        val details = if (fetchDetails) parseDetails(doc, manga) else manga
        val chapterList = if (fetchChapters) parseChapters(doc, url) else chapters
        return SMangaUpdate(details, chapterList)
    }

    private fun parseDetails(doc: Document, manga: SManga): SManga {
        val title = doc.selectFirst("h1.entry-title, .entry-title, h1")?.text()?.trim()
            ?.removeSuffix(" Bahasa Indonesia")?.trim()
        if (title.isNullOrBlank()) {
            throw IOException("Judul tidak ditemukan / title not parsed — ${doc.location()}")
        }
        // Label -> value rows used by the theme (.fmed, .imptdt, .spe span).
        val info = mutableMapOf<String, String>()
        doc.select(".fmed, .imptdt, .wd-full, .spe span, .infotable tr").forEach { row ->
            // .fmed/.wd-full: <b>Penulis</b> <span>...</span>
            // .imptdt: bare text label, value in <i>/<a> ("Status <i>Berjalan</i>")
            val labelElement = row.selectFirst("b, strong, th")
            val label = (labelElement?.text() ?: row.ownText()).trim().trimEnd(':')
                .lowercase(Locale.ROOT)
            if (label.isBlank() || label.length > 40) return@forEach
            val value = row.selectFirst("span, i, td:last-child, a")?.text()?.trim()
                ?: row.text().removePrefix(labelElement?.text().orEmpty()).trim()
            if (value.isNotBlank()) info.putIfAbsent(label, value)
        }
        fun infoOf(vararg labels: String): String? =
            labels.firstNotNullOfOrNull { info[it] }?.takeIf { it != "-" && it.isNotBlank() }

        val genres = doc.select(
            ".mgen a, .seriestugenre a, .md-sh-genres a, .infox a[href*=/genres/], " +
                ".bigcontent a[href*=/genres/], .series-info a[href*=/genres/]",
        ).map { it.text().trim() }.filter { it.isNotBlank() }.distinct()

        val description: String? = doc.selectFirst(
            ".entry-content, .desc, [itemprop=description], .sinopsis, .md-syn",
        )?.let { el ->
            el.select("p").joinToString("\n\n") { it.text().trim() }
                .ifBlank { el.text().trim() }
        }?.takeIf { it.isNotBlank() }
        val altTitles = infoOf("judul alternatif", "alternative", "alt titles", "judul lain")

        return SManga.create().apply {
            url = manga.url
            this.title = title
            thumbnail_url = doc.select(
                ".thumb img, .bigcontent .thumb img, img.wp-post-image, .series-thumb img, .md-sh-cover img",
            ).firstNotNullOfOrNull { imgUrl(it) } ?: manga.thumbnail_url
            author = infoOf("penulis", "author", "pengarang")
            artist = infoOf("ilustrator", "artist", "illustrator")
            this.description = listOfNotNull(
                description,
                altTitles?.let { "Judul alternatif: $it" },
                // P7-108: type/year are not genres; keep them visible
                // in the description instead of polluting genre.
                listOfNotNull(
                    infoOf("tipe", "type")?.let { "Tipe: $it" },
                    infoOf("terbitan", "released", "tahun")?.let { "Tahun: $it" },
                ).joinToString(" • ").takeIf { it.isNotBlank() },
            ).joinToString("\n\n").takeIf { it.isNotBlank() }
            genre = genres.distinct().joinToString().takeIf { it.isNotBlank() }
            status = parseStatus(
                infoOf("status")
                    ?: doc.selectFirst(".md-pill-st, .kh-status .status-text")?.text(),
            )
            initialized = true
        }
    }

    private fun parseStatus(text: String?): Int {
        val t = text?.lowercase(Locale.ROOT)?.trim() ?: return SManga.UNKNOWN
        return when {
            // P14-705: "Belum Tamat"/"Pending" are not completed;
            // substring "end" matched Pending.
            "belum tamat" in t || "not yet" in t || "pending" in t -> SManga.ONGOING
            "hiatus" in t -> SManga.ON_HIATUS
            "cancel" in t || "dropped" in t || "dibatalkan" in t -> SManga.CANCELLED
            "ongoing" in t || "berjalan" in t || "on going" in t -> SManga.ONGOING
            "completed" in t || "complete" in t || "tamat" in t ||
                "selesai" in t || Regex("\\bend(ed)?\\b").containsMatchIn(t) ->
                SManga.COMPLETED
            else -> SManga.UNKNOWN
        }
    }

    private suspend fun parseChapters(doc: Document, mangaUrl: String): List<SChapter> {
        val rows = doc.select(
            "#chapterlist li, .eplister li, .clstyle li, #chapterlist .eph-num",
        )
        val chapters = rows.mapNotNull { row ->
            val link = row.selectFirst(".eph-num a[href], a[href]:not(.dload)") ?: return@mapNotNull null
            val href = link.absUrl("href").ifBlank { link.attr("href") }
            if (href.isBlank() || href.contains("klikcdn", ignoreCase = true)) return@mapNotNull null
            val name = row.selectFirst(".chapternum")?.text()?.trim()
                ?: link.text().trim().lines().firstOrNull()?.trim()
                ?: return@mapNotNull null
            if (name.isBlank()) return@mapNotNull null
            val dateText = row.selectFirst(".chapterdate")?.let {
                it.text().trim().ifBlank { it.attr("datetime").trim() }
            }
            SChapter.create().apply {
                url = pathOf(href)
                this.name = name
                chapter_number = row.attr("data-num").toFloatOrNull()
                    ?: CHAPTER_NUMBER_REGEX.find(name)?.groupValues?.get(1)?.toFloatOrNull()
                    ?: -1f
                date_upload = dateText?.let { parseDate(it) } ?: 0L
            }
        }.distinctBy { normalizeUrlKey(it.url) }
        // Chapter urut benar: terbaru dulu (situs kadang ascending).
        val sortedChapters = if (chapters.count { it.chapter_number >= 0 } * 2 >= chapters.size) {
            chapters.sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        if (sortedChapters.isNotEmpty()) return sortedChapters
        // Empty-but-present container on a server-rendered site: series
        // posted before its first chapter (proven Manhwa List 27 Dec 2026,
        // "This Field Mouse Has Taken Cinderella" posted that day with an
        // empty #chapterlist ul). Returning empty keeps the details
        // (status/genre) instead of failing the whole update with a toast.
        val hasChapterContainer = doc.selectFirst("#chapterlist, .eplister, .clstyle") != null
        // P14-702: a series with 0 chapters must not lose its details
        // on every source, not only emptyChapterListIsValid ones.
        if (hasChapterContainer) return emptyList()
        // Some variants (proven astralscans.site 27 Dec 2026) render no
        // chapter rows server-side; the theme loads them from
        // POST /wp-admin/admin-ajax.php action=get_chapters&id=<post_id>,
        // which returns <option value="chapter-url">Chapter N</option> rows.
        // No container and AJAX empty: return empty so details survive
        // (P14-702); a genuinely broken parser shows 0 chapters
        // instead of failing the whole update.
        return fetchAjaxChapters(doc, mangaUrl)
    }

    private suspend fun fetchAjaxChapters(doc: Document, mangaUrl: String): List<SChapter> {
        val postId = doc.selectFirst("link[rel=shortlink]")?.attr("href")
            ?.let { Regex("""[?&]p=(\d+)""").find(it)?.groupValues?.get(1) }
            ?: Regex(""""series_id"\s*:\s*(\d+)""").find(doc.html())?.groupValues?.get(1)
            ?: return emptyList()
        val body = FormBody.Builder()
            .add("action", "get_chapters")
            .add("id", postId)
            .build()
        val html = try {
            client.newCall(POST("$baseUrl/wp-admin/admin-ajax.php", headers, body))
                .awaitSuccessRetry()
                .use { it.body.string() }
        } catch (e: Exception) {
            throw IOException("Chapter AJAX gagal / chapter AJAX failed: ${e.message} — $mangaUrl", e)
        }
        return Jsoup.parse(html, baseUrl).select("option[value]").mapNotNull { option ->
            val href = option.absUrl("value").ifBlank { option.attr("value") }
            val name = option.text().trim()
            if (href.isBlank() || name.isBlank()) return@mapNotNull null // D14-702: relative option values resolve via absUrl
            SChapter.create().apply {
                url = pathOf(href)
                this.name = name
                chapter_number = CHAPTER_NUMBER_REGEX.find(name)?.groupValues?.get(1)
                    ?.toFloatOrNull() ?: -1f
                date_upload = 0L
            }
        }.distinctBy { normalizeUrlKey(it.url) }
            .let { chapters ->
                if (chapters.count { it.chapter_number >= 0 } * 2 >= chapters.size) {
                    chapters.sortedByDescending { it.chapter_number }
                } else {
                    chapters
                }
            }
    }

    // ------------------------------------------------------------------
    // Reader pages
    // ------------------------------------------------------------------

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter)
        val doc = fetchDocument(url)
        val images = listOfNotNull(
            tsReaderImages(doc)?.takeIf { it.isNotEmpty() },
            readerAreaImages(doc).takeIf { it.isNotEmpty() },
            genericReaderImages(doc).takeIf { it.isNotEmpty() },
        ).maxByOrNull { it.size } ?: emptyList()
        if (images.isEmpty()) {
            // Some sites password-protect the newest chapter(s)
            // (ts_reader "protected":true, sources empty; proven noromax02.my.id).
            if (doc.selectFirst(".post-password-form") != null) {
                throw IOException("Chapter dilindungi password / password-protected chapter — $url")
            }
            throw IOException("Tidak ada halaman gambar / no page images (ts_reader/#readerarea) — $url")
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    /**
     * ts_reader.run({... "sources":[{"images":[...]}]}) embedded JSON.
     *
     * Variants proven across MangaThemesia sites (Doujinku reader empty
     * on the phone 27 Dec 2026 while detail/chapters parsed):
     *  - the whole call hidden in a base64 data: script src
     *    (<script src="data:text/javascript;base64,dHNfcmVhZGVyLnJ1bih7...">,
     *    "dHNfcmVhZGVyLnJ1bih7" is 'ts_reader.run({' in base64), so
     *    script.data() never contains it;
     *  - no trailing semicolon after ts_reader.run({...}), which the old
     *    regex required;
     *  - the image array keyed "imageUrls" instead of "images".
     * #readerarea is filled by that script, so missing it means no pages.
     */
    private fun tsReaderImages(doc: Document): List<String>? {
        val texts = mutableListOf<String>()
        doc.select("script").forEach { script ->
            val data = script.data()
            if (data.contains("ts_reader") || data.contains("\"images\"") ||
                data.contains("\"imageUrls\"")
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
        var best: List<String>? = null
        for (text in texts) {
            val runIndex = text.indexOf("ts_reader.run(")
            if (runIndex >= 0) {
                val jsonStart = text.indexOf('{', runIndex)
                if (jsonStart >= 0) {
                    extractBalancedJson(text, jsonStart)?.let { jsonText ->
                        parseTsReaderSources(jsonText)?.let {
                            if (best == null || it.size > best!!.size) best = it
                        }
                    }
                }
            }
            // Direct "images":[...] / "imageUrls":[...] array, for scripts
            // that embed the list without the full ts_reader object.
            IMAGE_LIST_REGEX.findAll(text).forEach { match ->
                parseImageArray(match.groupValues[1])?.let {
                    if (best == null || it.size > best!!.size) best = it
                }
            }
        }
        return best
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
        // Largest source wins; a partial mirror must not beat the
        // complete one (D14-702).
        var best: List<String>? = null
        for (i in 0 until sources.length()) {
            val source = sources.optJSONObject(i) ?: continue
            val images = source.optJSONArray("images")
                ?: source.optJSONArray("imageUrls")
                ?: continue
            val urls = imageArrayUrls(images)
            if (urls.isNotEmpty() && (best == null || urls.size > best!!.size)) {
                best = urls
            }
        }
        best
    }.getOrNull()

    private fun parseImageArray(arrayText: String): List<String>? = runCatching {
        imageArrayUrls(JSONArray(arrayText)).takeIf { it.isNotEmpty() }
    }.getOrNull()

    private fun imageArrayUrls(images: JSONArray): List<String> =
        (0 until images.length())
            .map { idx ->
                // Entries are usually plain URL strings; some
                // variants wrap them as {"url": ...} / {"src": ...}.
                val obj = images.optJSONObject(idx)
                (obj?.optText("url").orEmpty()?.ifBlank { null }
                    ?: obj?.optText("src").orEmpty()?.ifBlank { null }
                    ?: images.optText(idx).orEmpty()).trim()
            }
            .mapNotNull { resolveImageUrl(it) }
            .let { list -> list.filterIndexed { i, u -> i == 0 || list[i - 1] != u } }

    private fun readerAreaImages(doc: Document): List<String> =
        doc.select(
            "#readerarea img, .readerarea img, #reader img, div.images img, " +
                "img.ts-main-image, .md-reader img, .md-readerarea img, " +
                "[class*=reader] img, .chapter-content img, .reading-content img",
        )
            .mapNotNull { imgUrl(it) }
            .filter { isPageImage(it) }
            .let { list -> list.filterIndexed { i, u -> i == 0 || list[i - 1] != u } }

    /**
     * Last-resort reader scan for custom MangaThemesia variants whose
     * reader container class is unknown (proven needed on ManhwaDesu
     * 27 Dec 2026: detail/chapters parsed on the phone, reader empty —
     * its md-* theme has no #readerarea/ts_reader images we matched).
     * Only runs when the proven paths found nothing. Page images are
     * the large repeated <img> set inside the article body; logos,
     * avatars, banners, flags and small WP thumbnails are excluded.
     * Also scans inline scripts/noscript/textarea raw HTML for image
     * URL lists some themes embed instead of <img> tags.
     */
    private fun genericReaderImages(doc: Document): List<String> {
        val bodyImgs = doc.select(
            "article img, main img, .entry-content img, .post-content img, " +
                ".content img, #content img, .md-content img",
        ).mapNotNull { imgUrl(it) }.filter { isPageImage(it) }.distinct()
        if (bodyImgs.size >= 3) return bodyImgs

        val embedded = mutableListOf<String>()
        doc.select("noscript, textarea").forEach { el ->
            // Raw HTML hidden in noscript/textarea (lazy-load themes).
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
        }.mapNotNull { resolveImageUrl(it) }
            .filter { isPageImage(it) }
            .distinct()
        if (scriptUrls.size >= 3) {
            // Keep the largest same-host group: page images share a CDN
            // host, stray cover/OG images do not.
            return scriptUrls.groupBy { runCatching { URI(it).host }.getOrNull() }
                .values.maxByOrNull { it.size } ?: scriptUrls
        }
        return bodyImgs.ifEmpty { embedded.distinct() }
    }

    private fun resolveImageUrl(raw: String): String? {
        val url = raw.trim().replace("\\/", "/")
        return when {
            url.startsWith("http://") || url.startsWith("https://") -> url
            url.startsWith("//") ->
                (if (baseUrl.startsWith("https")) "https:" else "http:") + url
            url.startsWith("/") -> baseUrl + url
            url.isBlank() || url.startsWith("data:") -> null
            else -> "$baseUrl/${url.trimStart('.', '/')}"
        }
    }

    private fun isPageImage(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        if (lower.startsWith("data:")) return false
        val banned = listOf(
            "logo", "avatar", "banner", "placeholder", "/flags/",
            "favicon", "icon-", "-icon", "ads.", "/ads/", "gravatar",
        )
        val fileName = lower.substringBefore('?').substringAfterLast('/')
        if (banned.any { it in fileName || it == "/flags/" && it in lower ||
                it == "/ads/" && it in lower }) return false
        // Small WordPress thumbnails (cover/avatar sizes), e.g. -150x150,
        // -193x278; real pages are full-size or large.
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
    // Dates: Indonesian/English, relative and absolute
    // ------------------------------------------------------------------

    internal fun parseDate(text: String, now: Long = System.currentTimeMillis()): Long {
        val clean = text.trim().lowercase(Locale.ROOT)
        if (clean.isBlank()) return 0L
        if (clean.contains("baru saja") || clean.contains("just now")) return now - now % DAY_MS
        if (clean.contains("kemarin") || clean.contains("yesterday")) return now - now % DAY_MS - DAY_MS

        RELATIVE_REGEX.find(clean)?.let { match ->
            val amount = match.groupValues[1].toLongOrNull() ?: return@let
            val unitMs = when (match.groupValues[2]) {
                "detik", "second", "seconds", "sec", "secs" -> 1_000L
                "menit", "minute", "minutes", "min", "mins" -> 60_000L
                "jam", "hour", "hours", "hr", "hrs" -> 3_600_000L
                "hari", "day", "days" -> DAY_MS
                "minggu", "week", "weeks" -> 7 * DAY_MS
                "bulan", "month", "months" -> 30 * DAY_MS
                "tahun", "year", "years" -> 365 * DAY_MS
                else -> return@let
            }
            val t = now - amount * unitMs
            return if (unitMs >= DAY_MS) t - t % DAY_MS else t - t % 3_600_000L
        }

        // "Desember 25, 2026" / "December 25, 2026"
        MONTH_FIRST_REGEX.find(clean)?.let { match ->
            val month = MONTHS[match.groupValues[1]] ?: return@let
            return calendarTime(match.groupValues[3].toInt(), month, match.groupValues[2].toInt())
        }
        // "25 Desember 2026" / "25 December 2026"
        DAY_FIRST_REGEX.find(clean)?.let { match ->
            val month = MONTHS[match.groupValues[2]] ?: return@let
            return calendarTime(match.groupValues[3].toInt(), month, match.groupValues[1].toInt())
        }
        // ISO "2026-12-25"
        ISO_REGEX.find(clean)?.let { match ->
            return calendarTime(
                match.groupValues[1].toInt(),
                match.groupValues[2].toInt() - 1,
                match.groupValues[3].toInt(),
            )
        }
        // Numeric "25/12/2026" or "25-12-2026" (day first, Indonesian style)
        NUMERIC_REGEX.find(clean)?.let { match ->
            val first = match.groupValues[1].toInt()
            val second = match.groupValues[2].toInt()
            val year = match.groupValues[3].toInt()
            // Swap only when day-first is impossible (e.g. 12/25/2026).
            val (day, month) = if (first > 12 || second <= 12) first to second else second to first
            if (month in 1..12 && day in 1..31) return calendarTime(year, month - 1, day)
        }
        return 0L
    }

    private fun calendarTime(year: Int, monthZeroBased: Int, day: Int): Long {
        if (monthZeroBased !in 0..11 || day !in 1..31) return 0L
        val cal = Calendar.getInstance().apply {
            isLenient = false
            clear()
            set(year, monthZeroBased, day)
        }
        return runCatching { cal.timeInMillis }.getOrDefault(0L)
    }

    private companion object {
        const val DAY_MS = 86_400_000L
        // .bsx is the standard card; .bs/.utao/md-card are child-theme
        // variants. Order = specificity for the candidate comparison.
        val CARD_SELECTORS = listOf(
            ".bsx", ".listupd .bs", ".utao",
            ".listupd article.md-card", "article.md-card",
        )
        val WIDGET_MARKERS = listOf(
            "widget", "carousel", "slider", "swiper", "owl-", "slick",
            "sidebar", "related", "recommend",
        )
        val PAGE_LINK_REGEX = Regex("/page/(\\d+)|[?&](?:paged|page)=(\\d+)")
        val PAGE_PARAM_REGEX = Regex("[?&](?:paged|page)=\\d+")
        val CHAPTER_NUMBER_REGEX = Regex("""(?:chapter|ch\.?|episode|ep\.?|bab)\s*([\d]+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
        // "images":[...] / "imageUrls":[...] embedded array. Non-greedy
        // so later script code is not swallowed into the array.
        val IMAGE_LIST_REGEX = Regex(
            """["']?(?:images|imageUrls)["']?\s*[:=]\s*(\[.*?])""",
            RegexOption.DOT_MATCHES_ALL,
        )
        val IMAGE_URL_REGEX = Regex(
            """https?://[^\s"'<>\\]+?\.(?:jpe?g|png|webp|avif)(?:\?[^\s"'<>\\]*)?""",
            RegexOption.IGNORE_CASE,
        )
        val WP_THUMB_REGEX = Regex("""-(\d+)x(\d+)\.(?:jpe?g|png|webp|avif)(?:\?|$)""")
        val RELATIVE_REGEX = Regex(
            """(\d+)\s*(detik|menit|jam|hari|minggu|bulan|tahun|seconds?|secs?|minutes?|mins?|hours?|hrs?|days?|weeks?|months?|years?)\b""",
        )
        val MONTH_FIRST_REGEX = Regex("""([a-z]+)\s+(\d{1,2})(?:st|nd|rd|th)?,?\s+(\d{4})""")
        val DAY_FIRST_REGEX = Regex("""(\d{1,2})\s+([a-z]+)\s+(\d{4})""")
        val ISO_REGEX = Regex("""(\d{4})-(\d{1,2})-(\d{1,2})""")
        val NUMERIC_REGEX = Regex("""(\d{1,2})[/-](\d{1,2})[/-](\d{4})""")
        val MONTHS: Map<String, Int> = mapOf(
            "januari" to 0, "january" to 0, "jan" to 0,
            "februari" to 1, "february" to 1, "feb" to 1,
            "maret" to 2, "march" to 2, "mar" to 2,
            "april" to 3, "apr" to 3,
            "mei" to 4, "may" to 4,
            "juni" to 5, "june" to 5, "jun" to 5,
            "juli" to 6, "july" to 6, "jul" to 6,
            "agustus" to 7, "august" to 7, "agu" to 7, "ags" to 7, "aug" to 7,
            "september" to 8, "sep" to 8, "sept" to 8,
            "oktober" to 9, "october" to 9, "okt" to 9, "oct" to 9,
            "november" to 10, "nov" to 10,
            "desember" to 11, "december" to 11, "des" to 11, "dec" to 11,
        )
    }
}
