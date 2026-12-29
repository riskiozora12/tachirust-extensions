package eu.kanade.tachiyomi.extension.id.mirrorkomiktr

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
import kotlinx.coroutines.delay
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.util.Locale

/**
 * MirrorKomik: Indonesian MIXED CodeIgniter source cloning MangaThemesia
 * markup. Live-tested 27 Dec 2026:
 *  - Popular: homepage sections "Popular Today"
 *    (.bixbox.hothome .bsx, 5 cards) + "Serial Populer Mingguan"
 *    (#wpop-items .serieslist.pop li, 18 ranked). The old popular
 *    route GET /cari?s= (empty search) answers HTTP 500 on the site
 *    itself (user screenshot 28 Dec 2026 00:22 WITA, reproduced
 *    live), so it must never be used for browsing.
 *  - Latest: GET /list-update?page_komik_info=N (a.komik-card cards)
 *  - Search: GET /cari?s=<query> (.bsx cards); genre: GET /genre/<Name>
 *    (.bsx cards, genre names capitalised in the URL)
 *  - Detail: /manga/<slug> (also /manhwa/, /manhua/), h1.entry-title,
 *    .entry-content synopsis, .mgen a genres, #chapterlist li with
 *    /chapter/<slug>-<id>-<n> links (37 chapters proven)
 *  - Reader: page images are NOT in the chapter HTML (#readerarea
 *    only holds an SVG loader; reading it gave the user
 *    UnknownFormatException with 2/2 pages, 27 Dec 2026). The site
 *    JS (thischs) fetches GET /chapter/listchap,<token> with the
 *    token from #thisch's data-token and gets a JSON array of page
 *    image URLs with ad entries mixed in. Live-proven 27 Dec 2026
 *    (Genius Blinker ch.1/5/108): numbered page files, ads are
 *    bookmark-dulu / pasang-iklan / random png without page numbers.
 *  - Maintenance redirect (28 Dec 2026 08:36 WITA, user
 *    screenshots Agen Rahasia Kelas SSS Xv1 ch.1 + Tokyo Kinoko
 *    ch.1, toast "Tidak ada halaman gambar (listchap)"): the site
 *    now 302-redirects every non-homepage path (detail, chapter,
 *    list-update, cari, genre, listchap) to the mirrorkomik.id
 *    "Pusat Link Alternatif" landing page. Reproduced live from
 *    VM egress, phone-proxy residential IP and a real browser;
 *    both alternative mirrors (mirrorinkomik.my.id,
 *    mirrorku.my.id) redirect the same way, homepage/login/static
 *    still 200. OkHttp follows the redirect, so the reader parsed
 *    the landing page, found no #thisch token and reported empty
 *    pages. Detect the landing page and error honestly as site
 *    maintenance instead; pages return by themselves once the
 *    site stops redirecting.
 * Icon: site favicon (MK logo). versionId = 2.
 */
class MirrorKomik : HttpSource() {
    init { HostLock.verify() }

    override val name = "MirrorKomik"
    override val baseUrl = "https://mirrorkomik.info"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    private class GenreFilter(name: String) : Filter.TriState(name)
    private class GenreGroup(genres: List<String>) :
        Filter.Group<GenreFilter>("Genre", genres.map { GenreFilter(it) })

    override fun getFilterList(): FilterList = FilterList(GenreGroup(GENRES))

    override suspend fun getPopularManga(page: Int): MangasPage {
        // Homepage popular sections only; /cari?s= (empty search)
        // is HTTP 500 on the site itself. Live-proven 28 Dec 2026:
        // homepage 200 with 5 Popular Today .bsx cards and 18
        // ranked #wpop-items rows, covers in img data-src.
        if (page > 1) return MangasPage(emptyList(), false)
        val doc = fetchDocument("$baseUrl/")
        val hot = parseBsxCards(doc.select(".bixbox.hothome .bsx"))
        val weekly = doc.select("#wpop-items .serieslist.pop li").mapNotNull { row ->
            val link = row.selectFirst("h2 a.series[href], a.series[href]")
                ?: return@mapNotNull null
            val href = link.absUrl("href").ifBlank { link.attr("href") }
            if (!SERIES_REGEX.containsMatchIn(href)) return@mapNotNull null
            val title = link.text().trim()
                .ifBlank { row.selectFirst("img")?.attr("alt")?.trim().orEmpty() }
            if (title.isBlank()) return@mapNotNull null
            val genres = row.select("a[href*=/genre/]").map { it.text().trim() }
            SManga.create().also { created ->
                created.url = pathOf(href)
                created.title = title
                created.thumbnail_url = row.selectFirst(".imgseries img, img")
                    ?.let { imgOf(it) }
                created.genre = genres.filter { it.isNotBlank() }
                    .distinct().joinToString().ifBlank { null }
            }
        }
        val mangas = (hot + weekly)
            .distinctBy { it.url.lowercase(Locale.ROOT) }
        if (mangas.isEmpty()) {
            throw IOException(
                "Tidak ada komik populer ditemukan / no popular manga parsed " +
                    "(.bixbox.hothome, #wpop-items) — $baseUrl/",
            )
        }
        return MangasPage(mangas, false)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val doc = fetchDocument("$baseUrl/list-update?page_komik_info=$page")
        val mangas = doc.select("a.komik-card[href]").mapNotNull { card ->
            val href = card.absUrl("href").ifBlank { card.attr("href") }
            val title = card.selectFirst(".komik-info, h3, h2")?.text()?.trim()
                ?.lines()?.firstOrNull()?.trim()
                ?: card.selectFirst("img")?.attr("alt")?.trim()
                ?: return@mapNotNull null
            if (title.isBlank() || !SERIES_REGEX.containsMatchIn(href)) return@mapNotNull null
            SManga.create().also { created ->
                created.url = pathOf(href)
                created.title = title
                created.thumbnail_url = card.selectFirst("img")?.let { imgOf(it) }
            }
        }.distinctBy { it.url }.sortedByDescending { it.chapter_number }
        if (mangas.isEmpty()) return parseBsx(doc, page)
        return MangasPage(mangas, mangas.size >= 15)
    }

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val included = mutableListOf<String>()
        val excluded = mutableSetOf<String>()
        filters.forEach { filter ->
            if (filter is GenreGroup) {
                filter.state.forEach { g ->
                    when (g.state) {
                        Filter.TriState.STATE_INCLUDE -> included += g.name
                        Filter.TriState.STATE_EXCLUDE -> excluded += g.name.lowercase(Locale.ROOT)
                    }
                }
            }
        }
        val genre = included.firstOrNull().orEmpty()
        // P11-201: page parameter on search/genre (was stuck at 1);
        // P11-210: genre branch keeps query as title filter, extra
        // included genres filter client-side by card genre links.
        val url = when {
            genre.isNotBlank() -> "$baseUrl/genre/${genre.replace(" ", "-")}" +
                if (page > 1) "/page/$page" else ""
            query.isNotBlank() -> "$baseUrl/cari".toHttpUrl().newBuilder()
                .addQueryParameter("s", query)
                .apply { if (page > 1) addQueryParameter("page", page.toString()) }
                .build().toString()
            else -> return getLatestUpdates(page)
        }
        val result = parseBsx(fetchDocument(url), page, excluded)
        val extra = included.drop(1).map { it.lowercase(Locale.ROOT) }
        val filtered = result.mangas.filter { manga ->
            val genres = manga.genre.orEmpty().split(",")
                .map { it.trim().lowercase(Locale.ROOT) }
            (extra.isEmpty() || genres.containsAll(extra)) &&
                (genre.isBlank() || query.isBlank() ||
                    manga.title.contains(query.trim(), true))
        }
        return MangasPage(filtered, result.hasNextPage)
    }

    private fun parseBsx(doc: Document, page: Int, excluded: Set<String> = emptySet()): MangasPage {
        val mangas = parseBsxCards(doc.select(".bsx"), excluded)
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Tidak ada komik ditemukan / no manga parsed (.bsx) — $baseUrl")
        }
        val hasNext = mangas.isNotEmpty() && doc.select(
            ".pagination a[href], a.page-numbers[href], a.next[href]",
        ).any { a ->
            val href = a.attr("href")
            Regex("/page/(\\d+)").find(href)?.groupValues?.get(1)
                ?.toIntOrNull()?.let { it > page } == true ||
                Regex("[?&]page=(\\d+)").find(href)?.groupValues?.get(1)
                    ?.toIntOrNull()?.let { it > page } == true ||
                a.text().contains("Berikutnya", true)
        }
        return MangasPage(mangas, hasNext)
    }

    private fun parseBsxCards(
        cards: List<Element>,
        excluded: Set<String> = emptySet(),
    ): List<SManga> =
        cards.mapNotNull { card ->
            val link = card.selectFirst("a[href]") ?: return@mapNotNull null
            val href = link.absUrl("href").ifBlank { link.attr("href") }
            if (!SERIES_REGEX.containsMatchIn(href)) return@mapNotNull null
            val title = card.selectFirst(".tt, h2, h3")?.text()?.trim()
                ?: link.attr("title").trim().ifBlank { null }
                ?: card.selectFirst("img")?.attr("alt")?.trim()
                ?: return@mapNotNull null
            if (title.isBlank()) return@mapNotNull null
            val genres = card.select("a[href*=/genre/]").map { it.text().trim() }
            if (genres.any { it.lowercase(Locale.ROOT) in excluded }) return@mapNotNull null
            SManga.create().also { created ->
                created.url = pathOf(href)
                created.title = title
                created.thumbnail_url = card.selectFirst("img")?.let { imgOf(it) }
                created.genre = genres.filter { it.isNotBlank() }.joinToString().ifBlank { null }
            }
        }.distinctBy { it.url }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val url = baseUrl + manga.url
        val doc = fetchDocument(url)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = doc.selectFirst("h1.entry-title, h1")?.text()?.trim()
                    ?.removeSuffix(" Bahasa Indonesia")?.ifBlank { null } ?: manga.title
                created.thumbnail_url = doc.selectFirst(".thumb img, meta[property=og:image]")
                    ?.let { if (it.tagName() == "meta") imgUrl(it.attr("content")) else imgOf(it) }
                    ?: manga.thumbnail_url
                created.description = doc.selectFirst(".entry-content")?.text()?.trim()?.ifBlank { null }
                created.genre = doc.select(".mgen a").map { it.text().trim() }
                    .ifEmpty {
                        doc.select("a[href*=/genre/]")
                            .filter { it.closest("nav, header, footer") == null }
                            .map { it.text().trim() }
                    }
                    .filter { it.isNotBlank() }.distinct().joinToString().ifBlank { null }
                created.author = infoValue(doc, "Author", "Penulis")
                created.artist = infoValue(doc, "Artist", "Ilustrator")
                created.status = parseStatus(infoValue(doc, "Status"))
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select("#chapterlist li, .eplister li").mapNotNull { row ->
                val link = row.selectFirst("a[href*=/chapter/]") ?: return@mapNotNull null
                val href = link.absUrl("href").ifBlank { link.attr("href") }
                val name = row.selectFirst(".chapternum")?.text()?.trim()
                    ?: link.text().trim().lines().firstOrNull()?.trim()
                    ?: return@mapNotNull null
                if (name.isBlank()) return@mapNotNull null
                SChapter.create().also { created ->
                    created.url = pathOf(href)
                    created.name = name
                    created.chapter_number = row.attr("data-num").toFloatOrNull()
                        ?: CHAPTER_REGEX.find(name)?.groupValues?.get(1)?.toFloatOrNull()
                        // P11-216: ...-chapter-10-5 is 10.5, not 5.
                        ?: Regex("chapter-(\\d+)-(\\d+)")
                            .find(href)?.let {
                                "${it.groupValues[1]}.${it.groupValues[2]}"
                                    .toFloatOrNull()
                            }
                        ?: href.trimEnd('/').substringAfterLast('-').toFloatOrNull()
                        ?: -1f
                    created.date_upload = parseRelativeDate(row.selectFirst(".chapterdate")?.text())
                }
            }.distinctBy { it.url }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter ditemukan / no chapters parsed (#chapterlist) — $url")
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter)
        // Site frequently answers 503/508 (resource limit, seen
        // 28 Dec 2026 from VM and phone-proxy egress alike); one
        // retry after a pause turns many of those into real pages
        // instead of an error. Never fall back to DOM ads on failure.
        val doc = try {
            fetchDocument(url)
        } catch (e: IOException) {
            delay(3_000)
            fetchDocument(url)
        }
        val token = doc.selectFirst("#thisch")?.attr("data-token")?.trim().orEmpty()
            .ifBlank { doc.selectFirst("[data-token]")?.attr("data-token")?.trim().orEmpty() }
        if (token.isNotBlank()) {
            val images = fetchListChapImages(token, url)
            if (images.isNotEmpty()) {
                return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
            }
            // Token exists but listchap gave nothing usable: error
            // honestly. Falling through to DOM images served the
            // PASANG IKLAN banner as page 1 (user screenshot
            // 27 Dec 2026 23:55, Genius Blinker ch.6, 2 pages).
            // 28 Dec 2026: listchap now returns only the
            // bookmark-dulu ad entry and the web reader itself sits
            // on the loader behind a guest ad gate
            // (/guest/lihatIklan, "Bebas Iklan 30 Menit") / login
            // redirect, so pages are site-locked, not misparsed.
            // Never auto-click the ad gate; the user opens WebView,
            // clears it there, and the shared cookie unlocks retry.
            throw IOException(
                "Halaman terkunci iklan/login di situs MirrorKomik / " +
                    "pages locked behind the site ad/login gate — buka WebView, " +
                    "selesaikan gerbangnya, lalu coba lagi — $url",
            )
        }
        if (doc.selectFirst("form[action*=login], input[type=password]") != null) {
            throw IOException("Reader butuh login di situs / reader is login-walled — $url")
        }
        // Fallback only: #readerarea normally holds just the SVG
        // loader, which the image decoder cannot read
        // (UnknownFormatException), so loaders/ads are filtered out
        // and an empty result errors honestly instead.
        // Never .entry-content: that is where the ad banner lives.
        val images = doc.select("#readerarea img, .reader-area img, #listchs img")
            .mapNotNull { imgOf(it) }
            .filter { !it.contains("logo", true) && !isAdOrLoader(it) }
            .distinct()
        // A real chapter has many pages; 1-2 survivors here are the
        // ad banner + loader remnants the user saw, not a chapter.
        if (images.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images (listchap) — $url")
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    private suspend fun fetchListChapImages(token: String, chapterUrl: String): List<String> {
        val apiUrl = "$baseUrl/chapter/listchap,$token"
        val requestHeaders = headers.newBuilder()
            .set("Referer", chapterUrl)
            .set("X-Requested-With", "XMLHttpRequest")
            .set("Accept", "application/json, text/javascript, */*; q=0.01")
            .build()
        val body = try {
            client.newCall(GET(apiUrl, requestHeaders)).awaitSuccessRetry().use { it.body.string() }
        } catch (e: Exception) {
            // One retry: 503/508 from this host is usually transient.
            delay(3_000)
            try {
                client.newCall(GET(apiUrl, requestHeaders)).awaitSuccessRetry().use { it.body.string() }
            } catch (e2: Exception) {
                throw IOException("HTTP gagal / request failed: ${e2.message} — listchap", e2)
            }
        }
        if (isLandingBody(body)) throw IOException(maintenanceMessage(chapterUrl))
        val array = try {
            JSONArray(body)
        } catch (e: Exception) {
            throw IOException("Respons listchap bukan JSON / listchap is not JSON — $chapterUrl", e)
        }
        val urls = (0 until array.length())
            .mapNotNull { array.optText(it).orEmpty().trim().ifBlank { null } }
            .mapNotNull { imgUrl(it) }
            .filter { !isAdOrLoader(it) }
            .distinct()
        // Ads without known markers are random-name files ending in
        // -<5-6 digits>.png/webp with no page number before the dash;
        // real pages are 001.jpg / 001-123456.webp / 1.jpg (a random
        // name may end in a digit, e.g. ...l4007.jpg, so page files
        // must not be required to match a strict number pattern).
        // Real page files carry a number (001.jpg, 1.jpg, hash names
        // with digits); ad files like bannerpromo.jpg / promo.gif
        // often have none. Only apply when numbered files dominate,
        // so an all-hash chapter is never emptied by this filter.
        // P11-207: keep unnumbered pages between numbered ones
        // (cover/credit/hash names); only leading/trailing
        // unnumbered entries are ad suspects.
        val numberedIdx = urls.indices.filter { i ->
            urls[i].substringBefore('?').substringAfterLast('/')
                .any { it.isDigit() }
        }
        val base = if (numberedIdx.isNotEmpty() &&
            numberedIdx.size * 2 >= urls.size
        ) {
            urls.subList(numberedIdx.first(), numberedIdx.last() + 1)
        } else {
            urls
        }
        val withoutAds = base.filterNot {
            AD_FILE_REGEX.containsMatchIn(it.substringBefore('?').substringAfterLast('/'))
        }
        return if (withoutAds.isNotEmpty() && withoutAds.size * 2 >= base.size) {
            withoutAds
        } else {
            base
        }
    }

    private fun isAdOrLoader(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        // .svg loader = UnknownFormatException in the reader; .gif
        // entries in listchap are promo/loader art, never pages.
        return lower.substringBefore('?').let {
            it.endsWith(".svg") || it.endsWith(".gif")
        } || AD_MARKERS.any { lower.contains(it) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun infoValue(doc: Document, vararg labels: String): String? =
        doc.select(".imptdt, .fmed, .spe span, .infotable tr").firstNotNullOfOrNull { row ->
            val label = row.selectFirst("b, strong, th")?.text()?.trim() ?: return@firstNotNullOfOrNull null
            if (labels.none { label.contains(it, true) }) return@firstNotNullOfOrNull null
            row.selectFirst("span, i, td:last-child, a")?.text()?.trim()?.ifBlank { null }
                ?: row.text().removePrefix(label).trim().trim(':').trim().ifBlank { null }
        }

    private fun parseStatus(text: String?): Int = when {
        text == null -> SManga.UNKNOWN
        text.contains("ongoing", true) || text.contains("berjalan", true) -> SManga.ONGOING
        text.contains("completed", true) || text.contains("tamat", true) -> SManga.COMPLETED
        text.contains("hiatus", true) -> SManga.ON_HIATUS
        else -> SManga.UNKNOWN
    }

    private suspend fun fetchDocument(url: String): Document {
        // This host frequently answers transient 500/503/508
        // (resource limit; homepage/list/genre all seen flapping
        // 28 Dec 2026 while the same URL works seconds later).
        // One retry after a pause instead of an instant error.
        var doc = Jsoup.parse(fetchBody(url), url)
        if (isLandingPage(doc)) {
            // 302 to the mirrorkomik.id link-alternative landing
            // page (site maintenance, 28 Dec 2026): OkHttp follows
            // it and returns 200, so without this check the reader
            // parsed the landing page and reported empty pages.
            // Retry once in case the redirect is flapping, then
            // error honestly instead of "no page images".
            delay(3_000)
            doc = Jsoup.parse(fetchBody(url), url)
            if (isLandingPage(doc)) throw IOException(maintenanceMessage(url))
        }
        return doc
    }

    private suspend fun fetchBody(url: String): String = try {
        client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
    } catch (e: Exception) {
        delay(3_000)
        try {
            client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
        } catch (e2: Exception) {
            throw IOException("HTTP gagal / request failed: ${e2.message} — $url", e2)
        }
    }

    private fun isLandingPage(doc: Document): Boolean =
        doc.title().contains("Pusat Link Alternatif", ignoreCase = true)

    private fun isLandingBody(body: String): Boolean =
        body.contains("Pusat Link Alternatif", ignoreCase = true)

    private fun maintenanceMessage(url: String): String =
        "Situs MirrorKomik sedang maintenance / site is redirecting " +
            "to its link-alternative page (mirrorkomik.id) — coba lagi nanti — $url"

    private fun pathOf(href: String): String =
        href.removePrefix(baseUrl).ifBlank { "/" }.let { if (it.startsWith("/")) it else "/$it" }

    private fun imgOf(img: Element): String? =
        listOf("data-src", "data-lazy-src", "src")
            .firstNotNullOfOrNull { attr -> img.absUrl(attr).ifBlank { img.attr(attr) }.ifBlank { null } }
            ?.let { imgUrl(it) }

    private fun imgUrl(url: String): String? = when {
        url.isBlank() || url.startsWith("data:") || url.contains("IMGLOGO") -> null
        url.startsWith("//") -> "https:$url"
        url.startsWith("/") -> baseUrl + url
        else -> url
    }

    private fun parseRelativeDate(text: String?): Long {
        if (text.isNullOrBlank()) return 0L
        val amount = Regex("(\\d+)").find(text)?.groupValues?.get(1)?.toLongOrNull() ?: return 0L
        val day = 86_400_000L
        val ago = when {
            text.contains("menit", true) || text.contains("minute", true) -> amount * 60_000L
            text.contains("jam", true) || text.contains("hour", true) -> amount * 3_600_000L
            text.contains("hari", true) || text.contains("day", true) -> amount * day
            text.contains("minggu", true) || text.contains("week", true) -> amount * 7 * day
            text.contains("bulan", true) || text.contains("month", true) -> amount * 30 * day
            text.contains("tahun", true) || text.contains("year", true) -> amount * 365 * day
            else -> return 0L
        }
        return System.currentTimeMillis() - ago
    }

    companion object {
        private val SERIES_REGEX = Regex("/(manga|manhwa|manhua)/[^/]+/?$", RegexOption.IGNORE_CASE)
        private val CHAPTER_REGEX = Regex("(\\d+(?:\\.\\d+)?)")
        private val AD_FILE_REGEX = Regex(
            "(?i)(?<![0-9]{3})-[0-9]{5,}\\.(?:jpg|jpeg|png|webp)$",
        )
        private val AD_MARKERS = listOf(
            "pasang-iklan", "bookmark-dulu", "readerarea.svg", "loader.svg",
            "cdngue", "uangjajan", "gifyu", "lazyload.gif", "trakteer",
            "histats", "copynime",
        )
        // Full genre list from site sidebar /genre/ links, live 29 Dec 2026.
        private val GENRES = listOf("18+", "4 Koma", "Action", "Adaptation", "adventure", "age gap", "aliens", "animals", "anthology", "BDSM", "beasts", "bloody", "bodyswap", "boys", "business", "campus", "celebrity", "cheating", "childhood friends", "college life", "comedy", "cooking", "crime", "crossdressing", "cunnilingus", "delinguents", "dementia", "demons", "doujinshi", "drama", "dungeons", "ecchi", "exhibitionism", "fantasy", "femdom", "fetish", "fingering", "game", "gender bender", "ghosts", "girls", "glasses", "gore", "guideverse", "gyaru", "harem", "hentai", "Historical", "Horror", "incest", "infidelity", "Isekai", "Josei", "kids", "Lolicon", "mafia", "magic", "martial art", "mature", "mecha", "medical", "milf", "military", "monsters", "mtl", "music", "mystery", "Nakadashi", "ninja", "non human", "ntr", "obsession", "office workers", "omegaverse", "one shot", "parodi", "philosophical", "police", "post apocalyptic", "project", "psychological", "Regression", "reincarnation", "revenge", "reverse harem", "reverse isekai", "romance", "royal family", "Royalty", "samurai", "school", "sci fi", "Seinen", "shotacon", "Shoujo", "shoujo ai", "Shounen", "shounen ai", "Shounen+Ai", "showbiz", "Slice of Life", "Slice+of+Life", "sport", "super power", "supernatural", "survival", "system", "Thriller", "time travel", "tragedy", "transmigration", "vampire", "vanilla", "villain", "villainess", "violence", "virgin", "virtual reality", "Webtoons", "yakuzas", "yaoi", "Yuri", "zombies")
    }
}
