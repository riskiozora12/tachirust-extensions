package eu.kanade.tachiyomi.multisrc.v2ph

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
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * V2PH (https://www.v2ph.com) dedicated parser, 28 Dec 2026.
 *
 * User screenshot: detail loaded (title/cover/description) but
 * "0 bab / Tidak ada bab yang ditemukan". V2PH is a photo-album
 * site, not a manga theme: album cards are
 * div.card a.media-cover[href=/album/<slug>] with an h6 title,
 * and an album page has no chapter anchors at all, so the
 * generic engine created no chapter. One request per screen
 * here, no probing.
 *
 * Verified live 28 Dec 2026 via impit_tls through the phone
 * proxy (VM egress times out on this host):
 *  - Latest: empty search /search/?page=N, 16 cards/page,
 *    newest first (2027 magazine issues on page 1),
 *    .pagination links up to page 100.
 *  - Popular: homepage "Featured Albums" section
 *    (aria-labelledby=featured-albums-title), 12 cards,
 *    no pagination on the site, so page 1 only.
 *  - Search: /search/?q=<query>&page=N (the site's own form;
 *    q=Nnian returned 16 cards, 5 pages).
 *  - Detail: h1 title, og:image cover, og:description, dl
 *    rows Vendor/Model/Tags/Date/Photos, one album = one
 *    chapter.
 *  - Reader: img.album-photo full-size
 *    https://cdn.v2ph.com/photos/<id>.jpg, 10 photos on the
 *    album page (1800px wide). Album ?page=2+ is login-gated
 *    ("You need to log in to view more content"), so only
 *    the free first 10 are listed and the chapter name says
 *    so when the album is longer; the gate is never bypassed.
 *    CDN images need a Referer (403 without, 206 with).
 * versionId = 2, host-locked, own icon.
 */
abstract class V2PhSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "V2PH"
    override val lang = "all"
    override val baseUrl = "https://www.v2ph.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    // Referer is required by cdn.v2ph.com image requests.
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getPopularManga(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val doc = fetchDocument("$baseUrl/")
        val section = doc.selectFirst(
            "section[aria-labelledby=featured-albums-title]",
        ) ?: doc
        val mangas = parseCards(section)
        if (mangas.isEmpty()) {
            throw IOException("Daftar kosong / empty list — $baseUrl/")
        }
        return MangasPage(mangas, false)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing("/search/?page=$page", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) return getLatestUpdates(page)
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            .replace("+", "%20")
        return listing("/search/?q=$encoded&page=$page", page, emptyIsError = false)
    }

    private suspend fun listing(
        path: String,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = parseCards(doc)
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $baseUrl$path")
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private fun parseCards(root: Element): List<SManga> =
        root.select("div.card:has(a.media-cover[href^=/album/])")
            .mapNotNull { card ->
                val link = card.selectFirst("a.media-cover[href^=/album/]")
                    ?: return@mapNotNull null
                val url = normalizeUrl(link.attr("href"))
                val title = card.selectFirst("h6 a")?.text()?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?: link.selectFirst("img")?.attr("alt")?.trim()
                        ?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = url
                    manga.thumbnail_url = link.selectFirst("img")
                        ?.let { img -> img.attr("data-src").ifBlank { img.attr("src") } }
                        ?.takeIf { it.startsWith("http") }
                    manga.author = card.selectFirst("a[href^=/actor/]")
                        ?.text()?.trim()?.takeIf { it.isNotBlank() }
                    manga.artist = card.selectFirst("a[href^=/company/]")
                        ?.text()?.trim()?.takeIf { it.isNotBlank() }
                    manga.genre = card.select("a[href^=/category/]")
                        .map { it.text().trim() }
                        .filter { it.isNotBlank() }
                        .distinct().joinToString()
                        .takeIf { it.isNotBlank() }
                }
            }.distinctBy { it.url }

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.select(".pagination a[href*=page=]").any { link ->
            PAGE_REGEX.find(link.attr("href"))?.groupValues?.get(1)
                ?.toIntOrNull()?.let { it > page } == true
        }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val title = doc.selectFirst("h1")?.text()?.trim()
            ?.removeSuffix(" - Page 1")?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Album tidak ditemukan / album not found — ${manga.url}")
        val rows = detailRows(doc)
        val totalPhotos = rows["Photos"]?.filter { it.isDigit() }
            ?.toIntOrNull() ?: 0
        val freePhotos = albumImages(doc).size
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc
                    .selectFirst("meta[property=og:image]")
                    ?.attr("content")?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.description = doc
                    .selectFirst("meta[property=og:description]")
                    ?.attr("content")?.trim()?.takeIf { it.isNotBlank() }
                created.author = rows["Model"] ?: manga.author
                created.artist = rows["Vendor"] ?: manga.artist
                created.genre = detailRoot(doc).select("dl a[href^=/category/]")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString()
                    .takeIf { it.isNotBlank() } ?: manga.genre
                created.status = SManga.COMPLETED
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url
                    chapter.name = when {
                        totalPhotos > freePhotos && freePhotos > 0 ->
                            "Album ($freePhotos of $totalPhotos photos, " +
                                "rest needs login)"
                        totalPhotos > 0 -> "Album ($totalPhotos photos)"
                        else -> "Album"
                    }
                    chapter.chapter_number = 1f
                    chapter.date_upload = parseDate(rows["Date"])
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    /** dl dt/dd label rows on the detail card (Vendor, Model, ...). */
    /** Main detail card; related-album cards below also carry dl rows. */
    private fun detailRoot(doc: Document): Element =
        doc.selectFirst("main > div.card") ?: doc

    private fun detailRows(doc: Document): Map<String, String> {
        val rows = mutableMapOf<String, String>()
        for (dt in detailRoot(doc).select("dl dt")) {
            val label = dt.text().trim()
            val value = dt.nextElementSibling()
                ?.takeIf { it.tagName() == "dd" }
                ?.text()?.trim().orEmpty()
            if (label.isNotBlank() && value.isNotBlank()) {
                rows.putIfAbsent(label, value)
            }
        }
        return rows
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val images = albumImages(fetchDocument(url)).distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "album ini mungkin butuh login / this album may " +
                    "need login, buka di WebView / open it in " +
                    "WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    private fun albumImages(doc: Document): List<String> =
        doc.select("img.album-photo[src]")
            .map { it.attr("src") }
            .filter { it.startsWith("https://cdn.v2ph.com/photos/") }

    private fun parseDate(text: String?): Long {
        if (text.isNullOrBlank()) return 0L
        return try {
            SimpleDateFormat("yyyy-MM-dd", Locale.US)
                .apply { timeZone = TimeZone.getTimeZone("UTC") }
                .parse(text.trim())?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl).substringBefore("?")
        return if (path.startsWith("/")) path else "/$path"
    }

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        if (e.message?.contains("HTTP 429") == true) {
            throw IOException(
                "Situs membatasi permintaan (HTTP 429) — tunggu " +
                    "sebentar lalu coba lagi / rate limited, wait and " +
                    "retry: $url",
                e,
            )
        }
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private val PAGE_REGEX = Regex("""[?&]page=(\d+)""")
    }
}
