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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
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
    // Gelombang 2 (30 Des 2026): rute genre asli situs custom,
    // mis. "/comics?genre={v}" / "/genres/{v}-manhwa". {v} = nilai
    // situs sesudah genreValues. Null = arsip standar + resolusi
    // link genre homepage. Rute ini satu-satunya rute genre modul
    // itu: gagal = error terlihat, tanpa fallback tak-terfilter.
    private val genreRoute: String? = null,
    private val genreValues: Map<String, String> = emptyMap(),
    // Arsip Madara slug custom (toonily: /webtoons/ bukan /manga/).
    private val archivePath: String? = null,
    // Strategi listing pertama yang terbukti benar di situs ini
    // ("home"/"series"/"browse"/"search"): probing URL sampah
    // sebelumnya memicu Cloudflare padahal listing ini jalan
    // (myhentaigallery/simplyhentai/webtoonlib/ezmanga/qiscans/
    // mangahub, riset gelombang 2).
    private val firstStrategy: String? = null,
    // Gelombang 4: daftar genre ASLI situs ini (label to nilai),
    // dipanen dari web-nya, untuk situs yang discovery dinamis
    // tidak bisa melihat genre-nya (JS/API/challenge dari VM tapi
    // normal di WebView). Nilai "/path/" = href arsip genre persis,
    // "form:<slug>" = nilai form filter, lain = slug legacy.
    // Null = discovery dinamis dari halaman situs sendiri.
    private val genreList: List<Pair<String, String>>? = null,
    // MangaThemesia/mangareader browse form sites (Arena Scans
    // 31 Dec 2026): Popular/Latest/search only via /manga/?order=
    // and ?q=; Madara m_orderby is ignored there, so Terbaru and
    // Jelajahi came out identical.
    private val themesiaBrowse: Boolean = false,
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
        // Audit A6-06: 1507 non-English modules sent en-US and got the
        // English version / language redirect of their own site.
        .set("Accept-Language", acceptLanguage())

    private fun acceptLanguage(): String {
        val tag = when (lang.lowercase(Locale.ROOT)) {
            "pt-br" -> "pt-BR"; "zh-hans", "zh-cn" -> "zh-CN"
            "zh-hant", "zh-tw", "zh-hk" -> "zh-TW"; "es-419" -> "es-419"
            else -> lang.lowercase(Locale.ROOT).substringBefore('-')
        }
        return if (tag == "en") "en-US,en;q=0.9" else "$tag,$tag;q=0.9,en;q=0.5"
    }

    /** Path prefix of a path-ful baseUrl (https://site/en), audit A6-05. */
    private val basePath: String =
        runCatching { URI(baseUrl).rawPath.orEmpty().trimEnd('/') }.getOrDefault("")

    // Genre asli situs ini, dipanen dari halaman situs sendiri
    // (gelombang 4). Null = belum termuat; daftar standar
    // sama-semua gelombang 1 sudah dibuang.
    @Volatile private var siteGenres: List<Pair<String, String>>? = null
    @Volatile private var genreFetchStarted = false
    private val genreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun getFilterList(): FilterList {
        val genres = genreList ?: siteGenres
        if (genres == null) ensureGenreFetch()
        return genericEnFilters(genres)
    }

    /** Panen genre di latar, sekali, hanya saat sumber ini dipakai. */
    private fun ensureGenreFetch() {
        if (genreList != null || siteGenres != null || genreFetchStarted) return
        genreFetchStarted = true
        genreScope.launch {
            val found = runCatching { fetchSiteGenres() }.getOrNull()
            if (!found.isNullOrEmpty()) {
                if ((siteGenres?.size ?: 0) < found.size) siteGenres = found
            } else {
                // Gagal (challenge/offline): izinkan coba lagi saat
                // filter dibuka berikutnya, jangan kunci selamanya.
                genreFetchStarted = false
            }
        }
    }

    /**
     * Ambil daftar genre dari situs sendiri: homepage, arsip
     * /manga/ (form filter MangaThemesia), halaman genre, lalu
     * sitemap taxonomy WordPress. Berhenti saat >= 5 ketemu.
     */
    private suspend fun fetchSiteGenres(): List<Pair<String, String>> {
        var best: List<Pair<String, String>> = emptyList()
        for (path in listOf("/", "/manga/", "/genres/", "/genre/", "/browse/")) {
            val doc = try {
                fetchDocument(baseUrl + path)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                continue
            }
            val found = extractGenres(doc)
            if (found.size > best.size) best = found
            if (best.size >= 5) return best
        }
        if (best.size < 5) {
            val fromSitemap = fetchSitemapGenres()
            if (fromSitemap.size > best.size) best = fromSitemap
        }
        return best
    }

    /** Genre dari sitemap taxonomy WP: URL arsip genre persis situs. */
    private suspend fun fetchSitemapGenres(): List<Pair<String, String>> {
        val locRegex = Regex("<loc>\\s*([^<]+?)\\s*</loc>")
        val genrePath = Regex(
            "^/(manga-genre|genres?|manga-tag)/([^/?#]+)/?\$",
        )
        for (path in listOf(
            "/wp-sitemap-taxonomies-manga-genre-1.xml",
            "/manga-genre-sitemap.xml",
            "/genre-sitemap.xml",
        )) {
            val xml = try {
                fetchHtml(baseUrl + path)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                continue
            }
            val found = linkedMapOf<String, String>()
            for (m in locRegex.findAll(xml)) {
                val url = m.groupValues[1].trim()
                val p = url.removePrefix(baseUrl).substringBefore('?')
                val seg = genrePath.matchEntire(p)?.groupValues?.get(2)
                    ?: continue
                if (seg == "page" || seg == "feed") continue
                val label = seg.replace('-', ' ')
                    .replaceFirstChar { it.titlecase(Locale.ROOT) }
                if (p !in found) found[p] = label
            }
            if (found.size >= 3) {
                return found.entries
                    .map { it.value to it.key }
                    .sortedBy { it.first.lowercase(Locale.ROOT) }
                    .take(800)
            }
        }
        return emptyList()
    }

    /**
     * Ekstrak genre asli dari satu dokumen situs: nilai form
     * filter (checkbox/select genre) + link arsip genre.
     * Link tag/category hanya dipakai bila genre ketat < 5.
     */
    private fun extractGenres(doc: Document): List<Pair<String, String>> {
        val form = linkedMapOf<String, String>()
        val inputs = doc.select(
            "input[name='genre[]'], input[name=genre][type=checkbox], " +
                "input[name='genres[]']",
        )
        if (inputs.size >= 3) {
            for (input in inputs) {
                val value = input.attr("value").trim()
                if (value.isEmpty()) continue
                val label = cleanGenreLabel(
                    input.closest("label")?.text()
                        ?: input.parent()?.text()
                        ?: value,
                )
                if (label.isNotEmpty() && value !in form) {
                    form[value] = label
                }
            }
        }
        for (select in doc.select("select[name*=genre]")) {
            val options = select.select("option[value]")
                .filter { it.attr("value").isNotBlank() }
            if (options.size < 3) continue
            for (option in options) {
                val value = option.attr("value").trim()
                val label = cleanGenreLabel(option.text())
                if (label.isNotEmpty() && value !in form) {
                    form[value] = label
                }
            }
        }
        // AquaManga genre pills (108): /manga/?genre=<slug> links
        // in a scoped pill container, not a form.
        for (a in doc.select(
            "#aqua-genre-pills a[href*='?genre='], " +
                ".aqua-genre-pills a[href*='?genre=']",
        )) {
            val slug = a.absUrl("href").substringAfter("?genre=", "")
                .substringBefore('&').trim()
            val label = cleanGenreLabel(a.text())
            if (slug.isNotEmpty() && label.isNotEmpty() &&
                slug !in form
            ) {
                form[slug] = label
            }
        }
        if (form.size >= 5) {
            // Dedup duplicate labels (Arena: Action ID 74 and 31;
            // selecting both = AND = 0 series). First wins.
            val seenLabels = mutableSetOf<String>()
            return form.entries
                .filter {
                    seenLabels.add(it.value.lowercase(Locale.ROOT))
                }
                .map { it.value to "form:" + it.key }
                .sortedBy { it.first.lowercase(Locale.ROOT) }
                .take(800)
        }
        val strict = linkedMapOf<String, String>()
        val loose = linkedMapOf<String, String>()
        val strictRegex = Regex(
            "^/(manga-genre|genres?|manga-tag)/([^/?#]+)/?\$",
        )
        val looseRegex = Regex(
            "^/(tags?|category|categories)/([^/?#]+)/?$",
        )
        for (a in doc.select("a[href]")) {
            val href = a.absUrl("href")
            if (!href.startsWith(baseUrl)) continue
            val path = href.removePrefix(baseUrl).substringBefore('?')
            val target = when {
                strictRegex.matches(path) -> strict
                looseRegex.matches(path) -> loose
                else -> continue
            }
            val seg = path.trim('/').substringAfterLast('/')
            if (seg == "page" || seg == "feed" || seg.isEmpty()) continue
            val label = cleanGenreLabel(a.text())
            if (label.isEmpty() || label.length > 40) continue
            if (label.all { it.isDigit() }) continue
            val low = label.lowercase(Locale.ROOT)
            if (low in setOf("genre", "genres", "all", "view all", "more")) {
                continue
            }
            if (path !in target) target[path] = label
        }
        // Pola custom gelombang 4: /<x>-category/<slug> (allporncomic),
        // /manga-list/<Genre> (manga18club), link ?genre=<nilai>
        // (webtoonlib). Hanya sah bila grupnya >= 5 link berbeda,
        // supaya link seri biasa tidak jadi genre karangan.
        val custom = linkedMapOf<String, String>()
        val customGroups = mutableMapOf<String, MutableMap<String, String>>()
        val customRegex = Regex(
            "^/([a-z0-9-]*-category|manga-list)/([^/?#]+)/?$",
        )
        for (a in doc.select("a[href]")) {
            val href = a.absUrl("href")
            if (!href.startsWith(baseUrl)) continue
            val path = href.removePrefix(baseUrl).substringBefore('?')
            val query = href.substringAfter('?', "")
            val label = cleanGenreLabel(a.text())
            if (label.isEmpty() || label.length > 40) continue
            if (label.all { it.isDigit() }) continue
            val m = customRegex.matchEntire(path)
            if (m != null) {
                val seg = m.groupValues[2]
                if (seg == "page" || seg == "feed") continue
                val group = customGroups.getOrPut(m.groupValues[1]) {
                    linkedMapOf()
                }
                if (path !in group) group[path] = label
                continue
            }
            val genreParam = query.split('&')
                .firstOrNull { it.startsWith("genre=") }
                ?.removePrefix("genre=")
                ?.takeIf { it.isNotBlank() }
            if (genreParam != null && path.length <= 20) {
                val value = "$path?genre=$genreParam"
                val group = customGroups.getOrPut("?genre=") {
                    linkedMapOf()
                }
                if (value !in group) group[value] = label
            }
        }
        for ((_, group) in customGroups) {
            if (group.size >= 5) custom.putAll(group)
        }
        val links = when {
            strict.size >= 5 -> strict
            custom.size >= 5 && strict.isEmpty() -> custom
            else -> strict + loose + custom
        }
        val merged = linkedMapOf<String, String>()
        for ((value, label) in form) merged["form:$value"] = label
        for ((path, label) in links) merged[path] = label
        return merged.entries
            .map { it.value to it.key }
            .sortedBy { it.first.lowercase(Locale.ROOT) }
            .take(800)
    }

    /** Label genre bersih: buang hitungan "(123)" / "123" di ekor. */
    private fun cleanGenreLabel(raw: String): String = raw
        .replace(Regex("\\s+"), " ")
        .replace(Regex("\\s*\\(\\d[\\d.,]*\\)\\s*\$"), "")
        .replace(Regex("\\s+\\d[\\d.,]*\\s*\$"), "")
        .trim()
        .trim('-', ':', '|')
        .trim()

    /** Simpan genre dari dokumen listing yang sudah terfetch. */
    private fun harvestGenres(doc: Document) {
        if (genreList != null) return
        val found = runCatching { extractGenres(doc) }.getOrNull()
            ?: return
        if (found.size >= 3 && found.size > (siteGenres?.size ?: 0)) {
            siteGenres = found
        }
    }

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
            if (e.message?.contains("Cloudflare challenge") == true) {
                throw CloudflareException(url)
            }
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        response.use {
            if (!it.isSuccessful) throw IOException("HTTP ${it.code} — $url")
            // Audit D6-1: cap the body; a hostile/huge page must not OOM
            // a low-end phone. 8 MiB is far above any listing/detail HTML.
            val html = it.body.byteStream().use { stream ->
                val buf = ByteArray(8 * 1024 * 1024)
                var total = 0
                while (total < buf.size) {
                    val read = stream.read(buf, total, buf.size - total)
                    if (read < 0) break
                    total += read
                }
                String(buf, 0, total, Charsets.UTF_8)
            }
            if (html.isBlank()) throw IOException("Respons kosong / empty response — $url")
            if (isCloudflareChallenge(html)) throw CloudflareException(url)
            return html
        }
    }

    // Gelombang 3 (koreksi user): extension bilang Cloudflare
    // padahal WebView normal tanpa verifikasi = deteksi palsu.
    // Halaman normal di belakang Cloudflare membawa beacon JSD
    // (/cdn-cgi/challenge-platform/...) dan kata-kata challenge
    // di script; itu BUKAN challenge. Hanya vonis challenge bila
    // judul halaman persis halaman challenge Cloudflare DAN ada
    // markup challenge asli, dan halaman kecil tanpa konten.
    // Beacon JSD normal (challenge-platform/scripts/jsd) bukan challenge.
    private fun isCloudflareChallenge(html: String): Boolean {
        if (html.length > 120_000) return false
        val head = html.take(30_000)
        val titleChallenge =
            head.contains("<title>Just a moment", true) ||
                head.contains("<title>Attention Required", true)
        if (!titleChallenge) return false
        return head.contains("cf-chl", true) ||
            head.contains("_cf_chl_opt", true) ||
            head.contains("challenge-form", true) ||
            head.contains("/cdn-cgi/challenge-platform/", true)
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

    private fun firstStrategies(): List<Strategy> = when (firstStrategy) {
        "home" -> listOf(Strategy("homepage") { page -> wpUrl("/", page) })
        "series" -> listOf(Strategy("series archive") { page -> queryUrl("/series/", page) })
        "browse" -> listOf(Strategy("browse archive") { page -> queryUrl("/browse", page) })
        "search" -> listOf(Strategy("search archive") { page -> queryUrl("/search", page) })
        else -> emptyList()
    }

    private fun popularStrategies(): List<Strategy> = firstStrategies() + if (themesiaBrowse) listOf(
        Strategy("Themesia popular") { page -> queryUrl("/manga/", page, params = arrayOf("order" to "popular")) },
    ) else if (archivePath != null) listOf(
        Strategy("Madara views") { page -> wpUrl(archivePath, page, "m_orderby" to "views") },
        Strategy("Madara trending") { page -> wpUrl(archivePath, page, "m_orderby" to "trending") },
        Strategy("manga archive") { page -> wpUrl(archivePath, page) },
    ) else if (madaraOnly) listOf(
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

    private fun latestStrategies(): List<Strategy> = firstStrategies() + if (themesiaBrowse) listOf(
        Strategy("Themesia update") { page -> queryUrl("/manga/", page, params = arrayOf("order" to "update")) },
    ) else if (archivePath != null) listOf(
        Strategy("Madara latest") { page -> wpUrl(archivePath, page, "m_orderby" to "latest") },
        Strategy("manga archive") { page -> wpUrl(archivePath, page) },
    ) else if (madaraOnly) listOf(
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

    private fun searchStrategies(query: String): List<Strategy> = if (themesiaBrowse) listOf(
        Strategy("Themesia browse q") { page ->
            queryUrl("/manga/", page, params = arrayOf("q" to query))
        },
    ) else if (madaraOnly) listOf(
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
        val selectedGenres = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.values.orEmpty()
        if (query.isNotBlank() && selectedGenres.isEmpty()) {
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
                query = query.trim(),
            )
        }
        val sort = filters.filterIsInstance<SortFilter>().firstOrNull()?.value ?: "popular"
        val status = filters.filterIsInstance<StatusFilter>().firstOrNull()?.value
        val type = filters.filterIsInstance<TypeFilter>().firstOrNull()?.value
        if (selectedGenres.isNotEmpty() || status != null || type != null) {
            return filteredBrowse(
                page, sort, selectedGenres, status, type,
                query.trim(),
            )
        }
        if (query.isNotBlank()) {
            return runStrategies(
                strategies = searchStrategies(query.trim()),
                page = page,
                cachedIndex = searchStrategy,
                onWinner = { searchStrategy = it },
                emptyIsError = false,
                modeLabel = "search",
                query = query.trim(),
            )
        }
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
     * Genre/status/type browse (30 Dec 2026 owner order: filter lengkap).
     * No fallback to unfiltered listing: a filter that silently does
     * nothing is worse than a visible error. Routes, in order:
     * MangaThemesia archive params, then genre archives
     * (/manga-genre/, /genres/, /genre/) with Madara/Themesia sort.
     * First route parsing into cards wins; none -> visible error.
     */
    @Volatile private var genreHrefCache: Map<String, String>? = null

    /**
     * Resolusi dinamis rute genre dari link homepage (gelombang 2):
     * cocokkan segmen terakhir href / label link dengan slug genre.
     * Ketemu -> href persis situs (paging ?page= / /page/N/);
     * tidak ketemu -> null (rute standar + error terlihat lanjut).
     */
    private suspend fun resolveGenreHref(genre: String, page: Int): String? {
        val map = genreHrefCache ?: run {
            val doc = try {
                fetchDocument("$baseUrl/")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                return null
            }
            val found = mutableMapOf<String, String>()
            for (a in doc.select("a[href]")) {
                val href = a.absUrl("href")
                if (!href.startsWith(baseUrl)) continue
                val path = href.removePrefix(baseUrl).substringBefore('?').trim('/')
                val seg = path.substringAfterLast('/').lowercase(Locale.ROOT)
                val label = a.text().trim().lowercase(Locale.ROOT)
                    .replace(Regex("[^a-z0-9]+"), "-").trim('-')
                val looksGenre = listOf("genre", "tag", "category", "categories")
                    .any { it in path.lowercase(Locale.ROOT) }
                if (!looksGenre) continue
                if (seg.isNotEmpty() && seg !in found) found[seg] = href
                if (label.isNotEmpty() && label !in found) found[label] = href
            }
            genreHrefCache = found
            found
        }
        val href = map[genre] ?: map.entries.firstOrNull {
            it.key == "$genre-manhwa" || it.key == "$genre-manga" ||
                it.key.startsWith("$genre-")
        }?.value ?: return null
        if (page <= 1) return href
        return if ('?' in href) "$href&page=$page"
        else href.trimEnd('/') + "/page/$page/"
    }

    /**
     * Multi-genre checklist consumption (31 Dec 2026, proven live
     * per family, audit-genericen-multi.md):
     * - form:<v> values: /manga/?genre[]=a&genre[]=b (Themesia /
     *   mangareader numeric IDs / init-manga) = AND.
     * - archive path values (/manga-genre/, /genre/, custom
     *   -category): slug -> Madara advanced search
     *   /?s=&post_type=wp-manga&genre[]=a&genre[]=b&op=1 = AND
     *   (op=1 wajib; tanpa op hasilnya OR, /manga/?genre[]= di
     *   Madara diam-diam unfiltered).
     * - /genres/<slug>: /manga/?genre[]=a&genre[]=b (manganova).
     * - ?genre=<v> values: path /manga/ = Madara advanced di atas
     *   (AquaManga terbukti); path lain = param diulang
     *   (kewn/mangapill terbukti AND).
     * - genreRoute custom / slug legacy: form genre[] di /manga/.
     * Status/type digabung hanya di rute form; rute lain error
     * terlihat, tidak diam-diam diabaikan.
     */
    private suspend fun multiGenreBrowse(
        page: Int,
        sort: String,
        genres: List<String>,
        status: String?,
        type: String?,
        query: String,
    ): MangasPage {
        val order = when (sort) {
            "latest" -> "update"; "az" -> "title"; else -> "popular"
        }
        val urls = mutableListOf<String>()
        fun slugOf(value: String): String = value
            .substringBefore('?').trim('/').substringAfterLast('/')
        when {
            genres.all { it.startsWith("form:") } -> {
                val params = mutableListOf<Pair<String, String>>()
                if (query.isNotBlank()) params += "q" to query
                genres.forEach {
                    params += "genre[]" to it.removePrefix("form:")
                }
                if (status != null) params += "status" to status
                if (type != null) params += "type" to type
                params += "order" to order
                urls += queryUrl("/manga/", page, params = params.toTypedArray())
            }
            genres.all { it.startsWith("/genres/") } -> {
                if (status != null || type != null || query.isNotBlank()) {
                    throw IOException(
                        "Filter status/type/pencarian tidak bisa digabung multi-genre di $name.",
                    )
                }
                val params = genres.map { "genre[]" to slugOf(it) } +
                    listOf("order" to order)
                urls += queryUrl("/manga/", page, params = params.toTypedArray())
            }
            genres.all { "?genre=" in it } &&
                genres.none { it.startsWith("/manga") } -> {
                if (status != null || type != null || query.isNotBlank()) {
                    throw IOException(
                        "Filter status/type/pencarian tidak bisa digabung multi-genre di $name.",
                    )
                }
                val path = genres.first().substringBefore('?')
                val params = genres.map {
                    "genre" to it.substringAfter("?genre=")
                        .substringBefore('&')
                }
                urls += queryUrl(path, page, params = params.toTypedArray())
            }
            else -> {
                if (status != null || type != null) {
                    throw IOException(
                        "Filter status/type tidak bisa digabung multi-genre di $name; pakai genre saja.",
                    )
                }
                val slugs = genres.map { value ->
                    when {
                        value.startsWith("form:") ->
                            value.removePrefix("form:")
                        "?genre=" in value -> value
                            .substringAfter("?genre=").substringBefore('&')
                        value.startsWith("/") -> slugOf(value)
                        else -> genreValues[value] ?: value
                    }
                }
                // WP taxonomy plus route first when every value is
                // an archive path under one prefix (AllPornComic
                // proof 31 Dec 2026: /porncomic-category/milfg+3dd/
                // = 517 vs 2276/2088 single = AND; its Madara
                // advanced genre[] search returns no-results).
                // Empty result falls through to advanced search.
                if (query.isBlank() && genres.all { it.startsWith("/") }) {
                    val prefixes = genres.map {
                        it.substringBefore('?').trim('/')
                            .substringBeforeLast('/', "")
                    }.distinct()
                    if (prefixes.size == 1 && prefixes[0].isNotEmpty()) {
                        val joined = slugs.joinToString("+")
                        val orderParam = when (sort) {
                            "latest" -> "latest"
                            "az" -> "alphabet"
                            else -> "views"
                        }
                        val base = "$baseUrl/${prefixes[0]}/$joined/"
                        urls += if (page <= 1) {
                            "$base?m_orderby=$orderParam"
                        } else {
                            "${base}page/$page/?m_orderby=$orderParam"
                        }
                    }
                }
                val params = mutableListOf(
                    "s" to query, "post_type" to "wp-manga",
                )
                slugs.forEach { params += "genre[]" to it }
                params += "op" to "1"
                urls += queryUrl("/", page, "paged", params = params.toTypedArray())
            }
        }
        var lastError: String? = null
        for (url in urls) {
            val doc = try {
                fetchDocument(url)
            } catch (e: CloudflareException) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e.message
                if (page > 1) return MangasPage(emptyList(), false)
                continue
            }
            harvestGenres(doc)
            val items = parseCards(doc)
            if (items.isNotEmpty()) {
                return MangasPage(items, hasNextPage(doc, items, page))
            }
            if (page > 1) return MangasPage(emptyList(), false)
        }
        throw IOException(
            "Multi-genre tidak menghasilkan judul / no titles for " +
                "genres=$genres — situs mungkin tidak mendukung " +
                "kombinasi ini. " + (lastError ?: ""),
        )
    }

    private suspend fun filteredBrowse(
        page: Int,
        sort: String,
        genres: List<String>,
        status: String?,
        type: String?,
        query: String = "",
    ): MangasPage {
        if (genres.size > 1) {
            return multiGenreBrowse(page, sort, genres, status, type, query)
        }
        val genre = genres.firstOrNull()
        val order = when (sort) {
            "latest" -> "update"; "az" -> "title"; else -> "popular"
        }
        val madaraOrder = when (sort) {
            "latest" -> "latest"; "az" -> "alphabet"; else -> "views"
        }
        val urls = mutableListOf<String>()
        if (genre != null && genre.startsWith("/")) {
            // Href arsip genre persis dari situs (gelombang 4):
            // satu-satunya rute, status/type tidak bisa digabung.
            if (status != null || type != null) throw IOException(
                "Filter status/type tidak bisa digabung genre di $name; pakai genre saja.",
            )
            urls += if (page <= 1) {
                baseUrl + genre
            } else if ('?' in genre) {
                "$baseUrl$genre&page=$page"
            } else {
                baseUrl + genre.trimEnd('/') + "/page/$page/"
            }
        } else if (genre != null && genre.startsWith("form:")) {
            // Nilai form filter situs (MangaThemesia): genre[] asli.
            val params = mutableListOf<Pair<String, String>>()
            params += "genre[]" to genre.removePrefix("form:")
            if (status != null) params += "status" to status
            if (type != null) params += "type" to type
            params += "order" to order
            urls += queryUrl("/manga/", page, params = params.toTypedArray())
        } else if (genre != null && genreRoute != null) {
            // Rute genre asli modul ini: satu-satunya rute, tanpa
            // fallback. Status/type tidak didukung rute custom:
            // error terlihat, jangan diterima lalu diabaikan diam.
            if (status != null || type != null) throw IOException(
                "Filter status/type tidak didukung $name; pakai genre saja.",
            )
            val value = genreValues[genre] ?: genre
            val path = genreRoute.replace("{v}", value)
            urls += if (page <= 1) {
                baseUrl + path
            } else if ('?' in path) {
                "$baseUrl$path&page=$page"
            } else {
                baseUrl + path.trimEnd('/') + "/page/$page/"
            }
        } else if (genre != null && status == null && type == null) {
            // Arsip genre standar DULU. /manga/?genre[]= gelombang 1
            // terbukti senyap-salah di situs custom (arsip tak
            // terfilter menang: mangadrama/goda) -- sekarang terakhir.
            for (prefix in listOf("/manga-genre/", "/genres/", "/genre/")) {
                urls += wpUrl("$prefix$genre/", page, "m_orderby" to madaraOrder)
                urls += queryUrl("$prefix$genre/", page, params = arrayOf("order" to order))
            }
            // Resolusi dinamis: link genre persis dari homepage situs
            // (numerik berlabel, sufiks -manhwa, /manga-tag/, dst).
            resolveGenreHref(genre, page)?.let { urls += it }
            val params = mutableListOf<Pair<String, String>>()
            params += "genre[]" to genre
            params += "order" to order
            urls += queryUrl("/manga/", page, params = params.toTypedArray())
        } else {
            // MangaThemesia: /manga/?genre[]=&status=&type=&order=&page=
            val params = mutableListOf<Pair<String, String>>()
            if (genre != null) params += "genre[]" to genre
            if (status != null) params += "status" to status
            if (type != null) params += "type" to type
            params += "order" to order
            urls += queryUrl("/manga/", page, params = params.toTypedArray())
        }
        var lastError: String? = null
        for (url in urls) {
            val doc = try {
                fetchDocument(url)
            } catch (e: CloudflareException) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e.message
                if (page > 1) return MangasPage(emptyList(), false)
                continue
            }
            harvestGenres(doc)
            val items = parseCards(doc)
            if (items.isNotEmpty()) {
                return MangasPage(items, hasNextPage(doc, items, page))
            }
            if (page > 1) return MangasPage(emptyList(), false)
        }
        throw IOException(
            "Filter tidak menghasilkan judul / no titles for this filter " +
                "(genre=$genre status=$status type=$type) — situs mungkin " +
                "tidak punya genre itu atau format filternya beda. " +
                (lastError ?: ""),
        )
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
        query: String = "",
    ): MangasPage {
        val order = if (cachedIndex in strategies.indices) {
            listOf(cachedIndex) + strategies.indices.filter { it != cachedIndex }
        } else {
            strategies.indices.toList()
        }
        var anyDocument = false
        var lastError: String? = null
        // Audit C3-13: a wrong-post_type search can return the latest
        // grid/sidebar and used to win + get cached as "search". On
        // page 1, results sharing no token with the query are only a
        // fallback while later strategies are probed.
        val queryTokens = query.lowercase(Locale.ROOT)
            .split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 }
        var fallback: MangasPage? = null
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
            harvestGenres(doc)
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
                if (page == 1 && queryTokens.isNotEmpty() &&
                    items.none { item ->
                        val t = item.title.lowercase(Locale.ROOT)
                        queryTokens.any { it in t }
                    }
                ) {
                    if (fallback == null) {
                        fallback = MangasPage(items, hasNextPage(doc, items, page))
                    }
                    continue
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
        if (fallback != null) return fallback
        // Audit D6-2: a cached winner that now parses nothing on page 1
        // (site changed theme) must not stay cached forever.
        if (page == 1 && cachedIndex in strategies.indices) onWinner(-1)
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
                .distinctBy { normalizeUrlKey(it.url) }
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
            main.size * 2 >= elements.size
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
            val key = normalizeUrlKey(pathOf(href))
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
            if (byUrl.size >= 1000) break // audit GE-3: cap was 100
        }
        return byUrl.values.toList()
    }

    /** Dedupe key: trailing slash and tracking params are not identity
     * (audit GE-3: /manga/x/ vs /manga/x vs ?utm= were three entries). */
    private fun normalizeUrlKey(url: String): String {
        val path = url.substringBefore('?').trimEnd('/').ifBlank { "/" }
        val query = url.substringAfter('?', "")
            .split('&').filter { it.isNotBlank() }
            .filterNot { it.substringBefore('=').startsWith("utm_") }
            .sorted()
        return if (query.isEmpty()) path else path + "?" + query.joinToString("&")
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
            // Audit A6-20: pick the widest srcset entry by descriptor;
            // splitting on "," broke CDN URLs containing commas
            // (w_300,h_400 transforms) and last != largest.
            srcsetUrl(srcset),
            img.attr("abs:src"),
        )
        return candidates.firstOrNull { candidate ->
            !candidate.isNullOrBlank() &&
                !candidate.startsWith("data:") &&
                !candidate.lowercase(Locale.ROOT).substringBefore('?').endsWith(".svg") &&
                "/flags/" !in candidate &&
                listOf("placeholder", "gravatar", "avatar", "logo", "banner",
                    "favicon", "sprite").none {
                    it in candidate.lowercase(Locale.ROOT)
                        .substringAfterLast('/').substringBefore('?')
                }
        }
    }

    /** Widest entry of a srcset, comma-in-URL safe. */
    private fun srcsetUrl(srcset: String): String? {
        if (srcset.isBlank()) return null
        val entries = Regex("""(\S+)\s+(\d+)w""").findAll(srcset)
            .map { it.groupValues[1] to (it.groupValues[2].toIntOrNull() ?: 0) }
            .toList()
        val best = entries.maxByOrNull { it.second }?.first
            ?: srcset.split(",").lastOrNull()?.trim()?.substringBefore(" ")
        return best?.let { resolveUrl(it) }
    }

    private fun resolveUrl(raw: String?): String? {
        val url = raw?.trim()?.replace("\\/", "/")?.trim('"', '\'') ?: return null
        return when {
            url.isBlank() || url.startsWith("data:") -> null
            url.startsWith("http://") || url.startsWith("https://") -> url
            url.startsWith("//") ->
                // Keep the site scheme; forcing https killed http-only CDNs.
                baseUrl.substringBefore("://") + ":" + url
            url.startsWith("/") -> origin() + url
            // Audit A6-20: relative without leading slash (images/x.jpg,
            // ../x.jpg) resolved against the base URL instead of dropped.
            else -> runCatching {
                URI("$baseUrl/").resolve(url).toString()
            }.getOrNull()?.takeIf { it.startsWith("http") }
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
            var path = uri.rawPath.ifBlank { "/" }
            // Audit A6-05: baseUrl https://site/en + stored /en/series/x
            // became /en/en/series/x in getMangaUrl.
            if (basePath.isNotEmpty() &&
                (path == basePath || path.startsWith("$basePath/"))
            ) {
                path = path.removePrefix(basePath).ifBlank { "/" }
            }
            buildString {
                append(path)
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
            val rawKey = label.lowercase(Locale.ROOT).trim().trimEnd(':')
                .removeSuffix("(s)").trim()
            // Audit A6-09: plural labels never matched infoOf("author").
            val key = when (rawKey) {
                "authors" -> "author"; "artists" -> "artist"
                "alternative names", "other names", "alt names" -> "alternative"
                "genres" -> "genre"; "types" -> "type"
                "statuses" -> "status"; "writers" -> "writer"
                "creators" -> "creator"; "illustrators" -> "illustrator"
                else -> rawKey
            }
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
                ?: row.text()
                    .removePrefix(labelElement?.text().orEmpty())
                    .removePrefix(label)
                    .trim().trimStart(':', ' ')
            putInfo(label, value)
        }
        doc.select("dt").forEach { dt ->
            val dd = dt.nextElementSibling()
            if (dd != null && dd.tagName() == "dd") putInfo(dt.text(), dd.text())
        }
        fun infoOf(vararg labels: String): String? =
            labels.firstNotNullOfOrNull { info[it] }

        // Scoped genre containers first (AquaManga pills live in
        // <header>, so the chrome filter below would drop them;
        // Arena .mrc-genres .mgen). Chrome filter matters for the
        // generic fallback: header genre menus link every genre.
        val scopedGenres = doc.select(
            ".aqua-series-genres a[href], .series-genres a[href], " +
                ".mrc-genres .mgen a[href]",
        ).map { it.text().trim() }
            .filter { it.isNotBlank() && it.length <= 40 }
            .distinct()
        val genres = scopedGenres.ifEmpty {
            doc.select(
                "a[href*=/genre], .genres-content a, .mgen a, .genre a, .genres a",
            ).filterNot { isInChrome(it) }
                .map { it.text().trim() }
                .filter {
                    it.isNotBlank() && it.length <= 40 &&
                        !it.equals("genre", true)
                }
                .distinct()
        }.ifEmpty {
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

    private fun parseStatus(text: String?): Int {
        // Audit A6-09/A6-06: word boundaries ("Incomplete" contained
        // "complete"), hiatus/cancel before completed ("completed
        // season, hiatus"), and common non-English status words.
        val t = text?.lowercase(Locale.ROOT)?.trim().orEmpty()
        if (t.isBlank()) return SManga.UNKNOWN
        fun has(vararg words: String) = words.any {
            Regex("\\b" + Regex.escape(it) + "\\b").containsMatchIn(t) || it in t && ' ' in it
        }
        return when {
            // "Belum Tamat" = not finished yet, never COMPLETED.
            t.startsWith("belum") || t.startsWith("not yet") -> SManga.ONGOING
            has("incomplete", "incompleto") -> SManga.ONGOING
            has("hiatus", "pausado", "en pausa", "ara verildi") -> SManga.ON_HIATUS
            has("cancelled", "canceled", "cancelado", "dropped", "iptal") -> SManga.CANCELLED
            has("ongoing", "on going", "updating", "en curso", "en emisión",
                "em andamento", "em lançamento", "devam ediyor", "güncel",
                "berjalan", "on-going") -> SManga.ONGOING
            has("completed", "complete", "finished", "ended", "finalizado",
                "concluído", "completo", "tamamlandı", "tamat") -> SManga.COMPLETED
            else -> SManga.UNKNOWN
        }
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
        // Partial HTML list + load-more marker: the rest only exists
        // behind the AJAX endpoint (chapter kepotong). Merge, AJAX
        // entries win on name/date for the same URL.
        val loadMore = doc.selectFirst(
            ".btn-load-more, .load-more-chapters, .show-more-chapters, " +
                "[class*=load-more][class*=chapter], button:contains(Load More), " +
                "a:contains(Show more chapters), a:contains(Load more chapters)",
        ) != null ||
            // Madara lazy chapter holder (AllPornComic.io: HTML
            // keeps only 3 widget anchors, full list is AJAX).
            doc.selectFirst("#manga-chapters-holder") != null
        if (chapters.isEmpty() || loadMore) {
            val ajax = fetchAjaxChapters(doc, mangaUrl)
            if (ajax.isEmpty()) return chapters
            if (chapters.isEmpty()) return ajax
            val byKey = LinkedHashMap<String, SChapter>()
            chapters.forEach { byKey[normalizeUrlKey(it.url)] = it }
            ajax.forEach { byKey[normalizeUrlKey(it.url)] = it }
            return orderChapters(byKey.values.toList())
        }
        return chapters
    }

    /** Newest-first ordering shared by HTML/AJAX/option chapter lists. */
    private fun orderChapters(chapters: List<SChapter>): List<SChapter> {
        if (chapters.size < 2) return chapters
        val numbered = chapters.filter { it.chapter_number >= 0f }
        if (numbered.size * 2 < chapters.size) {
            // Mostly unnumbered: detect direction from the numbered
            // subset instead of trusting document order blindly.
            if (numbered.size >= 2 &&
                numbered.first().chapter_number < numbered.last().chapter_number
            ) {
                return chapters.reversed()
            }
            return chapters
        }
        var lastNumber = Float.MAX_VALUE
        val effective = chapters.map { ch ->
            if (ch.chapter_number >= 0f) lastNumber = ch.chapter_number
            ch to if (ch.chapter_number >= 0f) ch.chapter_number
            else lastNumber - 0.001f
        }
        return effective.sortedByDescending { it.second }.map { it.first }
    }

    private fun chapterAnchors(root: Element, mangaUrl: String): List<SChapter> {
        val known = root.select(
            "li.wp-manga-chapter a[href], #chapterlist li a[href], .eplister li a[href], " +
                ".listing-chapters_wrap li a[href], .chapters li a[href], " +
                ".chapter-list li a[href], ul.chapters a[href], #chapters a[href], " +
                ".chapterlist a[href], .episodes li a[href], .episode-list a[href], " +
                    "#aqua-ch-list a.aqua-ch-item[href], .aqua-ch-list a[href]",
        ).filterNot { isInChrome(it) }
            .filterNot { isQuickChapterButton(it) }
        var chapters = known.mapNotNull { parseChapter(it, mangaUrl) }
            .distinctBy { normalizeUrlKey(it.url) }
        // Audit A6-08: a known selector yielding >= 3 (first/last/latest
        // buttons) used to disable the generic scan entirely. Always
        // scan; merge when the generic list is larger.
        val generic = root.select("a[href]")
            .filter { anchor ->
                !isInChrome(anchor) && !isQuickChapterButton(anchor) &&
                    isChapterAnchor(anchor)
            }
            .mapNotNull { parseChapter(it, mangaUrl) }
            .distinctBy { normalizeUrlKey(it.url) }
        if (generic.size > chapters.size) {
            val knownKeys = chapters.map { normalizeUrlKey(it.url) }.toSet()
            chapters = chapters + generic.filter {
                normalizeUrlKey(it.url) !in knownKeys
            }
        }
        // Dropdown chapter list rendered directly in detail
        // (MangaThemesia select) — no anchor to scan.
        val options = optionChapters(root, mangaUrl)
        if (options.size > chapters.size) {
            val keys = chapters.map { normalizeUrlKey(it.url) }.toSet()
            chapters = chapters + options.filter {
                normalizeUrlKey(it.url) !in keys
            }
        }
        // "Latest chapters" widgets link other series; when enough
        // chapters carry this series' slug as a path segment, keep only
        // those. Substring matching mixed solo into solo-leveling.
        val slug = pathOnly(mangaUrl).trim('/').substringAfterLast('/')
        if (slug.isNotBlank()) {
            val own = chapters.filter { ch ->
                pathOnly(ch.url).split('/').any { seg ->
                    seg.equals(slug, true) ||
                        seg.startsWith("$slug-chapter", true) ||
                        seg.startsWith("$slug-episode", true)
                }
            }
            if (own.size >= 3) chapters = own
        }
        // Newest first. Only sort when most numbers are known, otherwise
        // document order (already newest-first on these themes) is safer.
        // Unnumbered chapters (prologue/extra) keep their document
        // neighbourhood instead of sinking to the oldest end (A6-08).
        return orderChapters(chapters)
    }

    /** First/Latest/Start-reading buttons are not chapters. */
    private fun isQuickChapterButton(anchor: Element): Boolean {
        if (anchor.hasClass("aqua-ch-quick-btn")) return true
        val text = anchor.text().replace(WHITESPACE_REGEX, " ")
            .trim().lowercase(Locale.ROOT)
        return text in setOf(
            "first chapter", "latest chapter", "last chapter",
            "start reading", "read first", "read last",
        )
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
        val nameElement = anchor.selectFirst(
            ".aqua-ch-item__name, .chapternum, .chapter-name",
        )
        val rawText = (nameElement?.text() ?: anchor.text())
            .replace(WHITESPACE_REGEX, " ").trim()
        val number = anchor.attr("data-num").toFloatOrNull()
            ?: anchor.closest("li")?.attr("data-num")?.toFloatOrNull()
            ?: CHAPTER_TEXT_REGEX.find(rawText)?.groupValues?.get(1)?.toFloatOrNull()
            ?: Regex("""第\s*(\d+(?:\.\d+)?)\s*[话話回]""").find(rawText)
                ?.groupValues?.get(1)?.toFloatOrNull()
            // Audit C3-13: chapter-12-5 is 12.5, not 12.
            ?: Regex("""(?:chapter|episode)[-_/](\d+)-(\d+)(?:[-_/]|$)""",
                RegexOption.IGNORE_CASE).find(pathOnly(href))?.let { m ->
                "${m.groupValues[1]}.${m.groupValues[2]}".toFloatOrNull()
            }
            ?: CHAPTER_HREF_REGEX.find(pathOnly(href))?.let { match ->
                (match.groupValues[1].ifBlank { match.groupValues[2] }).toFloatOrNull()
            }
            ?: -1f
        // Anchor text sometimes drags the release date along
        // ("Chapter 12 - Jan 5, 2026"); strip only a date-like suffix so
        // real subtitles ("Chapter 12 - The Beginning") survive.
        var name = rawText
            .replace("\u00A0", " ")
            .replace(Regex("&(#\\d+|#x[0-9a-fA-F]+|[a-zA-Z]+);"), " ")
            .replace(WHITESPACE_REGEX, " ").trim()
        // Date suffix after the LAST separator, only when the whole
        // suffix is a date (subtitle with its own " - " survives).
        for (sep in listOf(" - ", " | ", " · ", " • ")) {
            val suffix = name.substringAfterLast(sep, "")
            if (suffix.isNotBlank() && suffix.length <= 40 &&
                parseDate(suffix) > 0L &&
                suffix.none { it.isLetter() && suffix.length > 25 }
            ) {
                name = name.substringBeforeLast(sep).trim()
                break
            }
        }
        // Badge/views junk trailing the real name.
        name = name.replace(
            Regex("\\s+(NEW|HOT|VIP|Premium|Free|Locked|\\d+(\\.\\d+)?[KkMm]?\\s*views?)\\s*\$", RegexOption.IGNORE_CASE), "",
        ).trim().trimEnd('-', '|', '·', '•').trim()
        if (name.isBlank() || name.length > 120) {
            name = if (number >= 0f) "Chapter ${formatNumber(number)}" else return null
        }
        // Row is the anchor itself when it is the item (AquaManga):
        // anchor.parent() is the whole list container and its first
        // date would be borrowed by every chapter.
        val row = anchor.closest("li, tr") ?: anchor
        val dateText = row.selectFirst("time[datetime]")
            ?.attr("datetime")?.ifBlank { null }
            ?: row.selectFirst(
                ".aqua-ch-item__time, .chapter-release-date, " +
                    ".chapterdate, .release-date, .date, time",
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
            val fragment = Jsoup.parse(html, mangaUrl)
            val chapters = chapterAnchors(fragment, mangaUrl)
            if (chapters.isNotEmpty()) return chapters
        }
        return emptyList()
    }

    /** <option value="chapter-url">Chapter N</option> rows. */
    private fun optionChapters(root: Element, mangaUrl: String): List<SChapter> =
        root.select("option[value]").mapNotNull { option ->
            val raw = option.attr("value").trim()
            if (raw.isBlank() || raw == "#" || raw.startsWith("javascript")) {
                return@mapNotNull null
            }
            val href = option.absUrl("value").ifBlank { raw }
            if (!href.startsWith("http")) return@mapNotNull null
            if (pathOf(href) == pathOf(mangaUrl)) return@mapNotNull null
            val name = option.text().replace(WHITESPACE_REGEX, " ").trim()
            val number = CHAPTER_TEXT_REGEX.find(name)
                ?.groupValues?.get(1)?.toFloatOrNull()
                ?: CHAPTER_HREF_REGEX.find(pathOnly(href))?.let { m ->
                    (m.groupValues[1].ifBlank { m.groupValues[2] }).toFloatOrNull()
                } ?: -1f
            if (name.isBlank() && number < 0f) return@mapNotNull null
            SChapter.create().apply {
                url = pathOf(href)
                this.name = name.ifBlank { "Chapter ${formatNumber(number)}" }
                chapter_number = number
                date_upload = 0L
            }
        }.distinctBy { normalizeUrlKey(it.url) }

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
        // Audit A6-07: a known container/script with 1-2 images (cover/
        // promo) used to win over the real generic page set. Compare
        // candidates and take the largest; ties keep the known source.
        val knownImages = tsReaderImages(doc)?.takeIf { it.isNotEmpty() }
            ?: containerImages(doc)
        var images = if (knownImages.size >= 3) {
            knownImages
        } else {
            val generic = genericReaderImages(doc)
            if (generic.size > knownImages.size) generic else knownImages
        }
        images = distinctConsecutive(images)
        // The cover (og:image) sometimes rides along in the reader
        // container; drop it only when it is not plausibly page 1
        // (audit C3-13: page 1 identical to cover was deleted).
        val cover = resolveUrl(doc.selectFirst("meta[property=og:image]")?.attr("content"))
        if (cover != null && images.size > 1 &&
            (images.count { it == cover } > 1 || images.first() != cover)
        ) {
            images = images.filter { it != cover }
        }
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
            // Audit A6-07: a gallery/cover script before the real reader
            // script used to win; take the largest image array instead.
            val arrays = IMAGE_LIST_REGEX.findAll(text)
                .mapNotNull { parseImageArray(it.groupValues[1]) }
                .toList()
            arrays.maxByOrNull { it.size }?.let { return it }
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
        // Largest source wins; a partial first mirror must not truncate
        // the chapter when a later source is complete.
        var best: List<String>? = null
        for (i in 0 until sources.length()) {
            val source = sources.optJSONObject(i) ?: continue
            val images = source.optJSONArray("images")
                ?: source.optJSONArray("imageUrls")
                ?: continue
            val urls = imageArrayUrls(images)
            if (urls.isNotEmpty() && (best == null || urls.size > best.size)) {
                best = urls
            }
        }
        best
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
            .let { distinctConsecutive(it) }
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
            .let { distinctConsecutive(it) }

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
            .let { distinctConsecutive(it) }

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

    /** Drop only back-to-back repeats (selector overlap); a legit page
     * URL repeated later in the chapter survives (audit A6-07/C3-13). */
    private fun distinctConsecutive(urls: List<String>): List<String> =
        urls.filterIndexed { i, url -> i == 0 || url != urls[i - 1] }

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
        // Banned words only in the file name: a /banner/ directory or a
        // loading- segment in the path is not proof of a non-page.
        val fileName = lower.substringAfterLast('/').substringBefore('?')
        if (banned.any { it in fileName }) return false
        // Small WordPress thumbnails (cover/avatar sizes), e.g. -150x150;
        // real pages are full-size or large.
        WP_THUMB_REGEX.find(lower)?.let { match ->
            val w = match.groupValues[1].toIntOrNull() ?: 0
            val h = match.groupValues[2].toIntOrNull() ?: 0
            if (w in 1..399 && h in 1..399) return false
        }
        return true
    }

    override fun getMangaUrl(manga: SManga): String = absoluteUrl(manga.url)

    override fun getChapterUrl(chapter: SChapter): String = absoluteUrl(chapter.url)

    private fun absoluteUrl(url: String): String = when {
        url.startsWith("http") -> url
        // Legacy stored URL already carrying the base path prefix.
        basePath.isNotEmpty() && (url == basePath || url.startsWith("$basePath/")) ->
            origin() + url
        else -> baseUrl + url
    }

    // ------------------------------------------------------------------
    // Dates: English relative and absolute
    // ------------------------------------------------------------------

    internal fun parseDate(text: String, now: Long = System.currentTimeMillis()): Long {
        val clean = text.trim().lowercase(Locale.ROOT)
        if (clean.isBlank()) return 0L
        // Audit DATE-1: relative dates quantized to day start so
        // date_upload does not move on every refresh within a day.
        val dayStart = now - (now % DAY_MS)
        if (clean.contains("just now") || clean == "today" ||
            clean == "hari ini" || clean == "hoy" || clean == "hoje"
        ) return dayStart
        if (clean.contains("yesterday") || clean.contains("kemarin") ||
            clean.contains("ayer") || clean.contains("ontem")
        ) return dayStart - DAY_MS

        RELATIVE_REGEX.find(clean)?.let { match ->
            val amountText = match.groupValues[1].ifBlank {
                match.groupValues[3].ifBlank { match.groupValues[5] }
            }
            val amount = when (amountText) {
                "a", "an" -> 1L
                else -> amountText.toLongOrNull() ?: return@let
            }
            val unit = match.groupValues[2].ifBlank {
                match.groupValues[4].ifBlank { match.groupValues[6] }
            }
            val unitMs = when (unit) {
                "second", "sec", "detik", "segundo", "segundos" -> 1_000L
                "minute", "min", "menit", "minuto", "minutos" -> 60_000L
                "hour", "hr", "jam", "hora", "horas" -> 3_600_000L
                "day", "hari", "día", "dia", "dias", "días" -> DAY_MS
                "week", "minggu", "semana", "semanas" -> 7 * DAY_MS
                "month", "bulan", "mes", "meses", "mês" -> 30 * DAY_MS
                "year", "tahun", "año", "años", "ano", "anos" -> 365 * DAY_MS
                else -> return@let
            }
            val at = now - amount * unitMs
            return if (unitMs >= DAY_MS) at - (at % DAY_MS) else at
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

    private fun calendarTime(year: Int, monthZeroBased: Int, day: Int): Long {
        // Audit DATE-2: lenient Calendar rolled 2026-02-31 into March
        // and month 13 into next year; invalid dates are unknown (0).
        if (monthZeroBased !in 0..11 || day !in 1..31 || year !in 1970..2100) {
            return 0L
        }
        val cal = Calendar.getInstance().apply {
            clear()
            isLenient = false
            set(year, monthZeroBased, day)
        }
        return runCatching { cal.timeInMillis }.getOrDefault(0L)
    }

    private companion object {
        const val DAY_MS = 86_400_000L

        val CARD_SELECTORS = listOf(
            ".mrc-title", // Arena/mangareader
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
            """/(?:manga|series|comic|comics|title|titles|book|novel|read|read-manga|title-detail|serie|webtoon|webtoons|porncomic|manhwa|manhua|view|gallery)/[^/]+""",
            RegexOption.IGNORE_CASE,
        )
        val CHAPTER_HREF_REGEX = Regex(
            """(?:chapter|episode)[-_/]?(\d+(?:\.\d+)?)|/(?:ch|ep)[-_/](\d+(?:\.\d+)?)""",
            RegexOption.IGNORE_CASE,
        )
        val CHAPTER_TEXT_REGEX = Regex(
            """\b(?:chapter|episode|chap|ch|ep|cap[ií]tulo|chapitre|kapitel|bölüm|bolum|bab|cap)\.?\s*[-#:]?\s*(\d+(?:\.\d+)?)""",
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
            """(\d+|a|an)\s+(second|sec|minute|min|hour|hr|day|week|month|year)s?\s+ago|(\d+)\s+(detik|menit|jam|hari|minggu|bulan|tahun)\s+(?:yang\s+)?lalu|(\d+)\s+(segundos?|minutos?|horas?|d[ií]as?|semanas?|mes(?:es)?|a[ñn]os?)\s+atr[aá]s""",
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
            "all_comment", "comment", "replies", "list-mode",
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
            "start reading", "bookmark", "login", "register", "text mode",
        )
    }
}
