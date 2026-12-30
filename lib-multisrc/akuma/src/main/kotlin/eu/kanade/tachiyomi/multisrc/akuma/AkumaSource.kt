package eu.kanade.tachiyomi.multisrc.akuma

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry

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
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Akuma (https://akuma.moe) dedicated parser, 28 Dec 2026.
 *
 * The all-languages batch pointed every Akuma module at the generic
 * engine, which knows Madara/MangaThemesia/WordPress cards only.
 * Akuma is a gallery site (E-Hentai style): Terbaru showed a single
 * coverless entry, then "Hasil tidak ditemukan" (user screenshot
 * 28 Dec 2026). Markup verified live the same day via Alveria +
 * phone proxy (VM egress and the phone proxy both get a DDoS-Guard
 * 403 on plain fetch; the phone itself passes, so no User-Agent
 * override here -- the WebView clearance cookie must stay valid):
 *  - Lists: ul.post-loop > li, .title a -> /g/{id}, category link,
 *    flag-icon, time.date; 60 entries/page, cursor pagination via
 *    a.page-link[rel=next] (?q=...&cursor=...). The default
 *    "minimal" view has NO thumbnails (user screenshot 28 Dec 2026
 *    22:12: titles with placeholder covers), so listings are
 *    fetched through the site's view switch -- POST view=3 with
 *    the CSRF token, the same route upstream Keiyoushi Akuma uses
 *    -- which answers in thumbnail view (.overlay-title + img
 *    cover on s2.akuma.moe; verified live 28 Dec 2026 via Alveria
 *    + phone proxy: 60 items, 60 covers, cover loads 247x350).
 *    If that POST fails, fall back to the plain minimal listing
 *    instead of erroring the whole screen.
 *  - Language: ?q=language:{tag} (english, indonesian and arabic
 *    verified live, 60 entries each). Search terms append to the
 *    same q, site syntax (category:, artist:, -female:...) passes
 *    through untouched. There is no popular endpoint (/popular is
 *    404), so Popular shows the same language listing as Latest.
 *  - Detail: h1.entry-title, .entry-cover img, ul.info-list
 *    li.meta-data (Category/Language/Group/Artist/tag namespaces/
 *    Date/Pages), ol.page-loop thumbnails.
 *  - Reader: /g/{id}/{page}, full image in #image-container img,
 *    resolved lazily in getImageUrl. Thumbnail URLs cannot be
 *    turned into full URLs (different hash suffix), so page URLs
 *    are built from the Pages count instead.
 * One gallery = one chapter. versionId = 2, host-locked, own icon.
 */
abstract class AkumaSource(
    override val lang: String,
    private val languageTag: String?,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "Akuma"
    override val baseUrl = "https://akuma.moe"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    // Genre checkbox (user screenshot 29 Dec 2026: filter was a
    // bare text box). Site syntax verified live via Alveria +
    // phone proxy: category:doujinshi, female:"big breasts"
    // (60 galleries, different from home), female:"zzzzqqq"
    // (0 galleries), detail tags female:/other:/artist:.
    private class CategoryCheck(name: String) : Filter.TriState(name)

    private class CategoryFilter : Filter.Group<CategoryCheck>(
        "Kategori",
        listOf("doujinshi", "manga", "artist cg").map { CategoryCheck(it) },
    )

    private class GenreCheck(name: String) : Filter.TriState(name)

    private class GenreFilter : Filter.Group<GenreCheck>(
        "Genre / Tag",
        GENRE_TAGS.map { GenreCheck(it) },
    )

    private class TagFilter : Filter.Text(
        "Tag lain (opsional, mis. artist:\"nama\")",
    )

    override fun getFilterList(): FilterList =
        FilterList(CategoryFilter(), GenreFilter(), TagFilter())

    // Cursor pagination: page N>1 needs the rel=next URL of page
    // N-1. Cache it per listing key.
    private val nextUrls = mutableMapOf<String, Pair<Int, String>>()

    private var csrfToken: String? = null

    // No popular endpoint exists on the site (/popular is 404, verified
    // 28 Dec 2026); Popular and Latest share the language listing but
    // keep separate cursor keys so they cannot poison each other.
    override suspend fun getPopularManga(page: Int): MangasPage =
        searchPage(page, "", mode = "popular")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        searchPage(page, "", mode = "latest")

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val tag = filters.filterIsInstance<TagFilter>().firstOrNull()
            ?.state?.trim().orEmpty()
        val categoryTerms = filters.filterIsInstance<CategoryFilter>()
            .firstOrNull()?.state.orEmpty().mapNotNull { check ->
                when (check.state) {
                    Filter.TriState.STATE_INCLUDE ->
                        "category:\"${check.name}\""
                    Filter.TriState.STATE_EXCLUDE ->
                        "-category:\"${check.name}\""
                    else -> null
                }
            }
        val genreTerms = filters.filterIsInstance<GenreFilter>()
            .firstOrNull()?.state.orEmpty().mapNotNull { check ->
                when (check.state) {
                    Filter.TriState.STATE_INCLUDE ->
                        "female:\"${check.name}\""
                    Filter.TriState.STATE_EXCLUDE ->
                        "-female:\"${check.name}\""
                    else -> null
                }
            }
        val combined = (listOf(query.trim(), tag) +
            categoryTerms + genreTerms)
            .filter { it.isNotBlank() }.joinToString(" ")
        return searchPage(page, combined, mode = "search", emptyIsError = false)
    }

    private suspend fun searchPage(
        page: Int,
        query: String,
        mode: String,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val terms = listOfNotNull(
            languageTag?.let { "language:$it" },
            query.trim().takeIf { it.isNotBlank() },
        ).joinToString(" ")
        // EXT17-02: key includes the listing mode, not just the terms.
        val key = "$mode|$terms"
        var url = if (terms.isBlank()) {
            "$baseUrl/"
        } else {
            "$baseUrl/?q=" + URLEncoder.encode(terms, "UTF-8")
        }
        if (page > 1) {
            val cached = nextUrls[key]
            if (cached != null && cached.first == page) {
                url = cached.second
            } else {
                // Cursor lost (process restart): walk from page 1
                // following rel=next instead of dead-ending.
                var current = url
                for (p in 1 until page) {
                    val doc = fetchListing(current)
                    val next = doc.selectFirst("a.page-link[rel=next]")
                        ?.attr("abs:href")?.takeIf { it.contains("cursor=") }
                        ?: return MangasPage(emptyList(), false)
                    nextUrls[key] = (p + 1) to next
                    current = next
                }
                url = current
            }
        }
        val doc = fetchListing(url)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            // EXT17-05: empty search is a result, not an error.
            if (page == 1 && emptyIsError) {
                throw IOException(
                    "Tidak ada hasil / no results — $name: $terms",
                )
            }
            return MangasPage(emptyList(), false)
        }
        val next = doc.selectFirst("a.page-link[rel=next]")
            ?.attr("abs:href")?.takeIf { it.contains("cursor=") }
        if (next != null) nextUrls[key] = (page + 1) to next else nextUrls.remove(key)
        return MangasPage(mangas, next != null)
    }

    private fun parseList(doc: Document): List<SManga> =
        doc.select("ul.post-loop > li").mapNotNull { item ->
            val link = item.selectFirst("a[href*=/g/]")
                ?: return@mapNotNull null
            val href = link.attr("href")
            if (!GALLERY_REGEX.containsMatchIn(href)) return@mapNotNull null
            val title = item.selectFirst(".overlay-title")?.text()?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: item.selectFirst(".title a")?.text()?.trim()
                ?: link.selectFirst("img")?.attr("alt")?.trim()
                ?: ""
            if (title.isBlank()) return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(href)
                manga.thumbnail_url = item.selectFirst("img")?.let { img ->
                    img.attr("data-src").takeIf { it.startsWith("http") }
                        ?: img.attr("src").takeIf { it.startsWith("http") }
                }
                manga.genre = item.selectFirst("a.category-minimal")
                    ?.text()?.trim()?.takeIf { it.isNotBlank() }
                    ?: item.selectFirst(".overlay-category")?.text()
                        ?.trim()?.takeIf { it.isNotBlank() }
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
        val title = doc.selectFirst("h1.entry-title")?.text()?.trim()
            ?: throw IOException(
                "Galeri tidak ditemukan / gallery not found — ${manga.url}",
            )
        val pages = pageCount(doc)
        val posted = parseDate(
            doc.selectFirst("li.meta-data.date time")?.attr("datetime"),
        )
        val details = if (fetchDetails) {
            val tags = mutableListOf<String>()
            var author: String? = null
            var artist: String? = null
            doc.select("ul.info-list li.meta-data").forEach { row ->
                val label = row.selectFirst("span.data")
                    ?.text()?.trim()?.lowercase(Locale.ROOT)
                val values = row.select("span.value a")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                when (label) {
                    "artist" -> artist =
                        values.joinToString().takeIf { it.isNotBlank() }
                    "group" -> author =
                        values.joinToString().takeIf { it.isNotBlank() }
                    "date", "pages", "language" -> Unit
                    else -> tags += values
                }
            }
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc
                    .selectFirst(".entry-cover img")?.attr("src")
                    ?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.author = author ?: artist
                created.artist = artist
                created.genre = tags.distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.description = pages?.let { "$it pages" }
                created.status = SManga.COMPLETED
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            if (pages == null || pages <= 0) {
                emptyList()
            } else {
                listOf(
                    SChapter.create().also { chapter ->
                        chapter.url = manga.url
                        chapter.name = "Gallery ($pages pages)"
                        chapter.chapter_number = 1f
                        chapter.date_upload = posted
                    },
                )
            }
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        val pages = pageCount(doc)
            ?: throw IOException(
                "Jumlah halaman tidak ditemukan / page count not " +
                    "found — ${chapter.url}",
            )
        if (pages <= 0 || pages > MAX_PAGES) {
            throw IOException(
                "Jumlah halaman tidak wajar / unreasonable page " +
                    "count $pages — ${chapter.url}",
            )
        }
        return (1..pages).map { number ->
            Page(number - 1, "$baseUrl${chapter.url}/$number")
        }
    }

    override suspend fun getImageUrl(page: Page): String {
        val doc = fetchDocument(page.url)
        return doc.selectFirst("#image-container img")?.attr("src")
            ?.takeIf { it.startsWith("http") }
            ?: throw IOException(
                "Gambar tidak ditemukan / image not found — ${page.url}",
            )
    }

    private fun pageCount(doc: Document): Int? =
        doc.selectFirst("li.meta-data.pages span.value")
            ?.text()?.trim()?.toIntOrNull()
            ?: doc.select("ol.page-loop > li").size.takeIf { it > 0 }

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl).substringBefore("?")
            .removeSuffix("/")
        return if (path.startsWith("/")) path else "/$path"
    }

    private fun parseDate(text: String?): Long {
        if (text.isNullOrBlank()) return 0L
        return try {
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT)
                .apply { timeZone = TimeZone.getTimeZone("UTC") }
                .parse(text.trim())?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url


    // Thumbnail-view listing: POST view=3 + CSRF token (upstream
    // Keiyoushi route). Any failure falls back to the minimal GET
    // listing, which still has titles, rather than a dead screen.
    private suspend fun fetchListing(url: String): Document {
        try {
            val doc = postThumbnailView(url)
            if (doc.select("ul.post-loop > li").isNotEmpty()) return doc
        } catch (e: IOException) {
            if (e.message?.contains("DDoS-Guard") == true) throw e
            csrfToken = null
            try {
                val doc = postThumbnailView(url)
                if (doc.select("ul.post-loop > li").isNotEmpty()) {
                    return doc
                }
            } catch (retry: IOException) {
                if (retry.message?.contains("DDoS-Guard") == true) {
                    throw retry
                }
            }
        }
        return fetchDocument(url)
    }

    private suspend fun postThumbnailView(url: String): Document {
        val token = csrfToken ?: fetchDocument("$baseUrl/")
            .selectFirst("head meta[name=csrf-token]")?.attr("content")
            ?.takeIf { it.isNotBlank() }
            ?.also { csrfToken = it }
            ?: throw IOException("CSRF token tidak ditemukan — $baseUrl/")
        val ajaxHeaders = headersBuilder()
            .set("X-CSRF-TOKEN", token)
            .set("X-Requested-With", "XMLHttpRequest")
            .build()
        val body = FormBody.Builder().add("view", "3").build()
        val html = client.newCall(POST(url, ajaxHeaders, body))
            .awaitSuccessRetry().use { it.body.string() }
        if ((html.contains("DDoS-Guard") && html.length < 30_000) || html.contains("<title>Just a moment", true)) {
            throw IOException(
                "DDoS-Guard challenge — buka situs di WebView dulu / " +
                    "open the site in WebView first: $url",
            )
        }
        return Jsoup.parse(html, url)
    }

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        if ((body.contains("DDoS-Guard") && body.length < 30_000) || body.contains("<title>Just a moment", true)) {
            throw IOException(
                "DDoS-Guard challenge — buka situs di WebView dulu / " +
                    "open the site in WebView first: $url",
            )
        }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    private companion object {
        val GENRE_TAGS = listOf("big breasts", "sole female", "blowjob", "nakadashi", "ahegao", "anal", "paizuri", "milf", "incest", "rape", "cheating", "netorare", "schoolgirl uniform", "maid", "nun", "nurse", "teacher", "mother", "sister", "daughter", "glasses", "stockings", "pantyhose", "swimsuit", "bikini", "lingerie", "apron", "kimono", "chinese dress", "bunny girl", "catgirl", "elf", "demon girl", "succubus", "futanari", "pregnant", "lactation", "bondage", "femdom", "footjob", "handjob", "fingering", "masturbation", "toys", "exhibitionism", "blackmail", "mind control", "corruption", "defloration", "group", "yuri", "big ass", "big nipples", "dark skin", "tanlines", "sweat", "smell", "facesitting", "cunnilingus", "deepthroat", "bukkake", "group sex")
        private const val MAX_PAGES = 2000
        private val GALLERY_REGEX = Regex("""/g/[A-Za-z0-9]+/?$""")
    }
}
