package eu.kanade.tachiyomi.multisrc.mangaclub

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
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

/**
 * Manga Club (https://www.mangaclub.net) dedicated parser, 29 Dec 2026.
 *
 * User screenshot: a title showed only chapters 81-86 with
 * "80 bab hilang" and every date "Hari Ini". Cause proven live the
 * same day (impit_tls + phone proxy): the detail page server-renders
 * only the 10 newest chapters; the rest load through the theme's
 * "Load More Chapters" AJAX (admin-ajax.php action
 * mangaverse_load_more, type=series, category_id from
 * .chapters-list[data-category], 10 per page, has_more flag). The
 * generic engine read only the rendered 10 and stamped them with
 * the current date. Chapters 1-80 do exist on the site (verified:
 * 81 entries paged to the end, AJAX pages 1-9).
 *
 * Site structure (all 8 languages under /<lang>/):
 *  - Popular: homepage "All Series" grid via AJAX type=series_grid
 *    (20 .series-card per page, cover in background-image style).
 *  - Latest: AJAX type=home, newest chapter posts
 *    (article.entry-archive), deduped to their series.
 *  - Search: GET /<lang>/?s=<query>, series cards on the page.
 *  - Detail: h1.series-title, .series-description, cover
 *    .series-header-thumbnail img / og:image. The site exposes no
 *    genre/author/status.
 *  - Chapters: initial 10 in .chapters-list plus every AJAX page
 *    until has_more=false (bounded). The site hides chapter dates
 *    (empty <time datetime="">), so date_upload stays 0 (unknown)
 *    instead of a fabricated "today".
 *  - Reader: page images on cdn.mangaclub.net in <img> tags.
 * versionId = 2, host-locked, own icon per module.
 */
abstract class MangaClubSource(
    override val lang: String,
    private val siteLang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "Manga Club"
    override val baseUrl = "https://www.mangaclub.net"
    override val supportsLatest = true
    override val versionId = 2

    private var cachedNonce: String? = null
    private var nonceFetchedAt = 0L

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/$siteLang/")
        .set("Accept-Language", "$siteLang,en;q=0.8")

    override suspend fun getPopularManga(page: Int): MangasPage {
        val (html, hasMore) = ajax(page, "series_grid")
        val mangas = parseCards(Jsoup.parse(html, baseUrl))
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Daftar kosong / empty list — $name")
        }
        return MangasPage(mangas, hasMore)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val (html, hasMore) = ajax(page, "home")
        val doc = Jsoup.parse(html, baseUrl)
        val mangas = doc.select("article.entry-archive").mapNotNull { item ->
            val link = item.selectFirst(".archive-series a[href]")
                ?: return@mapNotNull null
            val href = relativeUrl(link.attr("href"))
            if (!SERIES_REGEX.matches(href)) return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = cleanTitle(link.text())
                manga.url = href
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Daftar kosong / empty list — $name")
        }
        return MangasPage(mangas, hasMore)
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) return getPopularManga(page)
        val url = "$baseUrl/$siteLang/?s=" +
            URLEncoder.encode(query.trim(), "UTF-8")
        val mangas = parseCards(fetchDocument(url))
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Tidak ada hasil / no results — $name: $query")
        }
        // Search renders every matching series card at once; the
        // load-more button below it pages chapter results, not series.
        return MangasPage(mangas, false)
    }

    private fun parseCards(doc: Document): List<SManga> =
        doc.select(".series-card").mapNotNull { card ->
            val link = card.selectFirst("a.series-card-link[href]")
                ?: card.selectFirst("a[href]") ?: return@mapNotNull null
            val href = relativeUrl(link.attr("href"))
            if (!SERIES_REGEX.matches(href)) return@mapNotNull null
            val title = card.selectFirst(".series-card-title")?.text()
                ?.trim()?.ifBlank { null } ?: return@mapNotNull null
            val style = card.selectFirst(".series-card-thumb")
                ?.attr("style").orEmpty()
            SManga.create().also { manga ->
                manga.title = cleanTitle(title)
                manga.url = href
                manga.thumbnail_url = COVER_REGEX.find(style)
                    ?.groupValues?.get(1)?.takeIf { it.startsWith("http") }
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
            parseAllChapters(manga, doc)
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    private fun parseDetails(manga: SManga, doc: Document): SManga =
        SManga.create().also { created ->
            created.url = manga.url
            created.title = doc.selectFirst("h1.series-title")?.text()
                ?.trim()?.ifBlank { null }?.let { cleanTitle(it) }
                ?: manga.title
            created.thumbnail_url = doc
                .selectFirst(".series-header-thumbnail img")
                ?.attr("src")?.takeIf { it.startsWith("http") }
                ?: doc.selectFirst("meta[property=og:image]")
                    ?.attr("content")?.takeIf { it.startsWith("http") }
                ?: manga.thumbnail_url
            created.description = doc.selectFirst(".series-description")
                ?.text()?.trim()?.ifBlank { null }
            created.status = SManga.UNKNOWN
            created.initialized = true
        }

    private suspend fun parseAllChapters(
        manga: SManga,
        doc: Document,
    ): List<SChapter> {
        val chapters = parseChapterItems(doc).toMutableList()
        val categoryId = doc.selectFirst(".chapters-list")
            ?.attr("data-category")?.takeIf { it.isNotBlank() }
        val total = doc.selectFirst("#load-more-series")
            ?.attr("data-total")?.toIntOrNull()
        if (categoryId != null && (total == null || chapters.size < total)) {
            // Detail renders only the 10 newest; page the theme AJAX
            // until has_more=false so no chapter is silently missing.
            var page = 2
            var hasMore = true
            while (hasMore && page <= MAX_CHAPTER_PAGES) {
                val (html, more) = ajax(
                    page,
                    "series",
                    mapOf(
                        "category_id" to categoryId,
                        "order" to "desc",
                    ),
                    nonceFrom(doc),
                )
                val items = parseChapterItems(Jsoup.parse(html, baseUrl))
                if (items.isEmpty()) break
                chapters += items
                hasMore = more
                page++
            }
        }
        val result = chapters.distinctBy { it.url }
            .sortedByDescending { it.chapter_number }
        if (result.isEmpty()) {
            throw IOException(
                "Bab tidak ditemukan / no chapters found — $name: ${manga.url}",
            )
        }
        return result
    }

    private fun parseChapterItems(doc: Document): List<SChapter> =
        doc.select(".chapters-list a.chapter-link[href]").mapNotNull { link ->
            val href = relativeUrl(link.attr("href"))
            if (!CHAPTER_REGEX.matches(href)) return@mapNotNull null
            val rawTitle = link.selectFirst(".chapter-title")?.text()
                ?.trim().orEmpty()
            // "<Series>, Bab 407" — the chapter number follows the
            // last comma; series names may contain numbers themselves.
            val number = NUMBER_REGEX.find(rawTitle.substringAfterLast(","))
                ?.value
                ?: NUMBER_REGEX.findAll(href.substringAfterLast("/"))
                    .lastOrNull()?.value
                ?: return@mapNotNull null
            SChapter.create().also { chapter ->
                chapter.url = href
                chapter.name = "Chapter $number"
                chapter.chapter_number = number.toFloatOrNull() ?: -1f
                // The site hides chapter dates (empty datetime), so
                // unknown (0) instead of a fabricated "today".
                chapter.date_upload = 0L
            }
        }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        val images = doc.select("img[src]").mapNotNull { img ->
            val src = img.attr("src").trim()
            src.takeIf {
                it.startsWith("http") &&
                    it.contains("cdn.mangaclub.net")
            }
        }.distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Halaman tidak ditemukan / no pages found — buka di " +
                    "WebView untuk cek / open in WebView to check: " +
                    chapter.url,
            )
        }
        return images.mapIndexed { index, url ->
            Page(index, baseUrl + chapter.url, url)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun relativeUrl(href: String): String =
        href.substringBefore("?").removePrefix(baseUrl)

    private fun cleanTitle(title: String): String {
        // Series names carry a trailing language tag ("Eleceed ID").
        val suffix = " " + siteLang.uppercase()
        return title.trim().removeSuffix(suffix).trim()
            .ifBlank { title.trim() }
    }

    private fun nonceFrom(doc: Document): String? =
        NONCE_REGEX.find(doc.html())?.groupValues?.get(1)

    private suspend fun nonce(): String {
        val cached = cachedNonce
        if (cached != null &&
            System.currentTimeMillis() - nonceFetchedAt < NONCE_TTL_MS
        ) {
            return cached
        }
        val doc = fetchDocument("$baseUrl/$siteLang/")
        val fresh = nonceFrom(doc)
            ?: throw IOException("Nonce tidak ditemukan — $name")
        cachedNonce = fresh
        nonceFetchedAt = System.currentTimeMillis()
        return fresh
    }

    private suspend fun ajax(
        page: Int,
        type: String,
        extra: Map<String, String> = emptyMap(),
        knownNonce: String? = null,
    ): Pair<String, Boolean> {
        val body = FormBody.Builder()
            .add("action", "mangaverse_load_more")
            .add("nonce", knownNonce ?: nonce())
            .add("page", page.toString())
            .add("type", type)
            .add("lang", siteLang)
            .apply { extra.forEach { (k, v) -> add(k, v) } }
            .build()
        val ajaxHeaders = headersBuilder()
            .set("X-Requested-With", "XMLHttpRequest")
            .build()
        val json = try {
            client.newCall(POST("$baseUrl/wp-admin/admin-ajax.php", ajaxHeaders, body))
                .awaitSuccessRetry().use { it.body.string() }
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $name", e)
        }
        if (!json.contains("\"success\":true")) {
            throw IOException("AJAX gagal / AJAX failed — $name type=$type page=$page")
        }
        val html = extractJsonHtml(json)
            ?: throw IOException("AJAX kosong / empty AJAX — $name type=$type")
        return html to json.contains("\"has_more\":true")
    }

    private fun extractJsonHtml(json: String): String? {
        val start = json.indexOf("\"html\":\"")
        if (start < 0) return null
        val sb = StringBuilder()
        var i = start + "\"html\":\"".length
        while (i < json.length) {
            val c = json[i]
            when {
                c == '"' -> return sb.toString()
                c == '\\' && i + 1 < json.length -> {
                    when (val esc = json[i + 1]) {
                        'n' -> sb.append('\n')
                        't' -> sb.append('\t')
                        'r' -> sb.append('\r')
                        'u' -> {
                            val hex = json.substring(
                                i + 2,
                                minOf(i + 6, json.length),
                            )
                            hex.toIntOrNull(16)?.let { sb.append(it.toChar()) }
                            i += 4
                        }
                        else -> sb.append(esc)
                    }
                    i += 2
                }
                else -> {
                    sb.append(c)
                    i++
                }
            }
        }
        return sb.toString().ifBlank { null }
    }

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        if (body.contains("Just a moment")) {
            throw IOException(
                "Cloudflare challenge — buka situs di WebView dulu / " +
                    "open the site in WebView first: $url",
            )
        }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private const val MAX_CHAPTER_PAGES = 300
        private const val NONCE_TTL_MS = 60 * 60 * 1000L
        private val SERIES_REGEX =
            Regex("""/[a-z-]+/manga/[^/]+\.html""")
        private val CHAPTER_REGEX =
            Regex("""/[a-z-]+/[^/]+/[^/]+\.html""")
        private val COVER_REGEX =
            Regex("""background-image:\s*url\('([^']+)'\)""")
        private val NONCE_REGEX =
            Regex(""""nonce":"([^"]+)"""")
        private val NUMBER_REGEX =
            Regex("""\d+(?:\.\d+)?""")
    }
}
