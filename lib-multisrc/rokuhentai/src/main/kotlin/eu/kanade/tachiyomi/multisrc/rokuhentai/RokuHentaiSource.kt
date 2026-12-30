package eu.kanade.tachiyomi.multisrc.rokuhentai

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Headers
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Roku Hentai (https://rokuhentai.com) dedicated parser,
 * 28 Dec 2026.
 *
 * User screenshot: Terbaru "no titles parsed", last error
 * HTTP 404 on the generic series archive. rokuhentai.com is a custom
 * gallery site, not a manga theme: cards are .site-manga-card
 * linking /<id> (details) and /<id>/0 (reader), which neither
 * the generic engine's card selectors nor its anchor fallback
 * match, so every probed listing parsed 0 titles. One request
 * per screen here, no probing.
 *
 * Verified live 28 Dec 2026 via impit_tls + phone proxy:
 *  - Latest: / (24 cards, title
 *    .site-manga-card__title--primary with a leading language
 *    flag, caption "N images · date", cover
 *    /_images/cover-thumbnails/<id>.jpg). Cursor pagination:
 *    noscript NEXT link /?p=<last-id> (search keeps &q=).
 *  - Search: /?q=<query>, same cards; the site's own tag
 *    syntax (kind:/language:/tag:/artist:...) passes through.
 *  - No popular endpoint, so Popular = Latest.
 *  - Detail: /<id>, .site-manga-info (title link, cover
 *    /_images/covers/<id>.jpg, "N images · date", tag chips
 *    .mdc-chip__text), one gallery = one chapter.
 *  - Reader: /<id>/0 carries every page as
 *    img.site-reader__image data-src
 *    /_images/pages/<id>/<n>.jpg (183 on the sampled gallery,
 *    0..182).
 * versionId = 2, host-locked, own icon.
 */
abstract class RokuHentaiSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Roku Hentai"
    override val lang = "all"
    override val baseUrl = "https://rokuhentai.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA so the
    // Cloudflare clearance from WebView stays valid.
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override fun getFilterList(): FilterList = FilterList()

    // Cursor pagination: page N>1 needs the NEXT URL of page
    // N-1. Cache it per listing key (query).
    private val nextUrls = mutableMapOf<String, String>()

    override suspend fun getPopularManga(page: Int): MangasPage =
        searchPage(page, "")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        searchPage(page, "")

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage = searchPage(page, query.trim())

    private suspend fun searchPage(page: Int, query: String): MangasPage {
        val url = if (page > 1) {
            nextUrls[query] ?: return MangasPage(emptyList(), false)
        } else if (query.isBlank()) {
            "$baseUrl/"
        } else {
            "$baseUrl/?q=" + URLEncoder.encode(query, "UTF-8")
        }
        val doc = fetchDocument(url)
        val mangas = parseCards(doc)
        if (mangas.isEmpty()) {
            if (page == 1 && query.isBlank()) {
                throw IOException(
                    "Daftar kosong / empty list — buka situs di " +
                        "WebView dulu / open the site in WebView " +
                        "first: $baseUrl/",
                )
            }
            return MangasPage(emptyList(), false)
        }
        val next = doc.select(".site-search-noscript a[href]")
            .firstOrNull { it.text().trim().equals("NEXT", true) }
            ?.absUrl("href")?.takeIf { it.contains("p=") }
        if (next != null) nextUrls[query] = next else nextUrls.remove(query)
        return MangasPage(mangas, next != null)
    }

    private fun parseCards(doc: Document): List<SManga> =
        doc.select(".site-manga-card").mapNotNull { card ->
            val id = card.id().removePrefix("site-manga-card-")
                .takeIf { ID_REGEX.matches(it) }
                ?: card.select("a[href]").firstNotNullOfOrNull { link ->
                    HREF_ID_REGEX.find(link.attr("href"))
                        ?.groupValues?.get(1)
                }
                ?: return@mapNotNull null
            val title = card
                .selectFirst(".site-manga-card__title--primary")
                ?.text()?.let { cleanTitle(it) }
                ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = "/$id"
                manga.thumbnail_url = "$baseUrl/_images/covers/$id.jpg"
                manga.description = card
                    .selectFirst(".site-manga-card__title--secondary")
                    ?.text()?.trim()?.takeIf { it.isNotBlank() }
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
        val info = doc.selectFirst(".site-manga-info")
            ?: throw IOException(
                "Galeri tidak ditemukan / gallery not found — " +
                    "${manga.url}",
            )
        val title = info.selectFirst(".site-manga-info__title-text a")
            ?.text()?.let { cleanTitle(it) }
            ?.takeIf { it.isNotBlank() } ?: manga.title
        val caption = info.select(".site-manga-info__title-text")
            .getOrNull(1)?.text().orEmpty()
        val pages = IMAGES_REGEX.find(caption)?.groupValues?.get(1)
        val date = DATE_REGEX.find(caption)?.value?.let { parseDate(it) } ?: 0L
        val chips = info.select(".mdc-chip__text")
            .map { it.ownText().trim() }
            .filter { it.isNotBlank() }
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = info
                    .selectFirst(".site-manga-info__cover .mdc-card__media")
                    ?.attr("style")?.let { STYLE_URL_REGEX.find(it) }
                    ?.groupValues?.get(1)?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.author = chips
                    .firstOrNull { it.startsWith("artist:", true) }
                    ?.substringAfter(":")?.trim()
                    ?.takeIf { it.isNotBlank() }
                created.genre = chips.joinToString()
                    .takeIf { it.isNotBlank() }
                created.description = listOfNotNull(
                    pages?.let { "$it pages" },
                    manga.description,
                ).joinToString("\n").takeIf { it.isNotBlank() }
                created.status = SManga.COMPLETED
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url + "/0"
                    chapter.name = if (pages != null) {
                        "Gallery ($pages pages)"
                    } else {
                        "Gallery"
                    }
                    chapter.chapter_number = 1f
                    chapter.date_upload = date
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val doc = fetchDocument(url)
        val images = doc.select("img.site-reader__image")
            .map { img ->
                img.attr("data-src").ifBlank { img.attr("src") }
            }
            .filter { it.contains("/_images/pages/") }
            .distinct()
            .sortedBy { image ->
                PAGE_NUMBER_REGEX.find(image)?.groupValues?.get(1)
                    ?.toIntOrNull() ?: Int.MAX_VALUE
            }
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka galeri di WebView / open the gallery in " +
                    "WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    /** Strip the leading language flag (regional indicators). */
    private fun cleanTitle(raw: String): String {
        var title = raw.trim()
        while (title.isNotEmpty()) {
            val codePoint = title.codePointAt(0)
            if (codePoint in 0x1F1E6..0x1F1FF ||
                Character.isWhitespace(codePoint)
            ) {
                title = title.substring(Character.charCount(codePoint))
            } else {
                break
            }
        }
        return title.trim()
    }

    private fun parseDate(text: String): Long = try {
        SimpleDateFormat("MMM d, yyyy, h:mm a", Locale.US)
            .parse(text.trim())?.time ?: 0L
    } catch (e: Exception) {
        0L
    }

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        if (isChallengePage(body)) {
            throw IOException(
                "Cloudflare meminta verifikasi — buka situs di " +
                    "WebView, selesaikan, lalu coba lagi / " +
                    "Cloudflare check, open the site in WebView " +
                    "first: $baseUrl/",
            )
        }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        if (e.message?.contains("HTTP 429") == true) {
            throw IOException(
                "Situs membatasi permintaan (HTTP 429) — tunggu " +
                    "sebentar lalu coba lagi / rate limited, wait " +
                    "and retry: $url",
                e,
            )
        }
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    /**
     * Real challenge page only. Normal rokuhentai pages carry
     * Cloudflare's precursor/jsd beacon
     * (/cdn-cgi/challenge-platform/scripts/precursor/main.js)
     * even after clearance, so a bare "challenge-platform"
     * substring match false-positived every listing while the
     * site opened fine in WebView (user screenshot 28 Dec 2026
     * 22:37 WITA; live home 200 with cards + precursor beacon).
     * Content markers win; beacons are stripped before the
     * remaining challenge markers are checked.
     */
    private fun isChallengePage(body: String): Boolean {
        if (body.contains("site-manga-card") ||
            body.contains("site-manga-info") ||
            body.contains("site-reader__image")
        ) {
            return false
        }
        val withoutBeacons = body
            .replace("challenge-platform/scripts/precursor", "", true)
            .replace("challenge-platform/scripts/jsd", "", true)
        return withoutBeacons.contains("Just a moment...", true) ||
            withoutBeacons.contains("challenge-platform", true) ||
            withoutBeacons.contains("cf-chl-", true)
    }

    companion object {
        private val ID_REGEX = Regex("""^[a-z0-9]{6}$""")
        private val HREF_ID_REGEX = Regex("""/([a-z0-9]{6})(?:/0)?/?$""")
        private val IMAGES_REGEX = Regex("""(\d+)\s*images""")
        private val DATE_REGEX =
            Regex("""[A-Z][a-z]{2} \d{1,2}, \d{4}, \d{1,2}:\d{2} [ap]m""")
        private val STYLE_URL_REGEX = Regex("""url\("?([^")]+)"?\)""")
        private val PAGE_NUMBER_REGEX = Regex("""/(\d+)\.jpg""")
    }
}
