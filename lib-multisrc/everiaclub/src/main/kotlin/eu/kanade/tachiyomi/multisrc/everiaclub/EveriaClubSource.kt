package eu.kanade.tachiyomi.multisrc.everiaclub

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

/**
 * Everia.club (https://everia.club) dedicated parser, 28 Dec 2026.
 *
 * User screenshot: Terbaru/Jelajahi showed only 1 album. The site
 * is a WordPress photo-album grid (The Post Grid plugin), not a
 * manga theme: cards are .rt-grid-item linking dated post URLs
 * /YYYY/MM/DD/<slug>/, which the generic engine barely parses.
 * One request per screen here, no probing.
 *
 * Verified live 28 Dec 2026 via impit_tls:
 *  - Latest: / and /page/N, 30 .rt-grid-item cards per page
 *    (title .entry-title a.tpg-post-link, cover img in the same
 *    card), pagination .rt-pagination-wrap[data-total-pages]
 *    (1708 pages at check time).
 *  - Popular: the site exposes no popular/trending listing, so
 *    Popular reuses the latest grid instead of inventing a URL.
 *  - Search: the WP search form submits /?s=<query> (pagination
 *    /page/N/?s=<query>); results parsed with the same cards,
 *    plus a blog-entry fallback. Search was slow from the VM
 *    (>30 s twice), so it is not live-proven end to end.
 *  - Detail: title h2.entry-title, cover og:image, tags from
 *    /tag/ links, one album = one chapter.
 *  - Reader: .entry-content img, split over WordPress sub-pages
 *    <post>/2../N linked from .page-links a.post-page-numbers;
 *    sub-pages are merged into one chapter. Related-album covers
 *    live outside .entry-content, so they never leak in.
 * versionId = 2, host-locked, own icon.
 */
abstract class EveriaClubSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Everia.club"
    override val lang = "all"
    override val baseUrl = "https://everia.club"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getPopularManga(page: Int): MangasPage =
        getLatestUpdates(page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing(if (page > 1) "/page/$page/" else "/", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) return getLatestUpdates(page)
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val path = if (page > 1) "/page/$page/?s=$encoded" else "/?s=$encoded"
        return listing(path, page, emptyIsError = false)
    }

    private suspend fun listing(
        path: String,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val cards = doc.select(".rt-grid-item").ifEmpty {
            doc.select("article.blog-entry, .blog-entry")
        }
        val mangas = cards.mapNotNull { card ->
            val link = card.selectFirst(".entry-title a[href]")
                ?: card.selectFirst("a.tpg-post-link[href]")
                ?: return@mapNotNull null
            val title = link.text().trim().takeIf { it.isNotBlank() }
                ?: card.selectFirst("img")?.attr("alt")?.trim()
                    ?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(link.attr("href"))
                manga.thumbnail_url = card.selectFirst("img")
                    ?.let { img ->
                        img.attr("data-src").ifBlank { img.attr("src") }
                    }
                    ?.takeIf { it.startsWith("http") }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $baseUrl$path")
        }
        return MangasPage(mangas, hasNextPage(doc, page, mangas.size))
    }

    private fun hasNextPage(doc: Document, page: Int, count: Int): Boolean {
        val total = doc.selectFirst(".rt-pagination-wrap")
            ?.attr("data-total-pages")?.toIntOrNull()
        if (total != null) return page < total
        val linked = doc.select(".pagination-list a[href], .rt-pagination a[href]")
            .any { link ->
                link.attr("data-paged").toIntOrNull()
                    ?.let { it > page } == true ||
                    PAGE_REGEX.find(link.attr("href"))
                        ?.groupValues?.get(1)?.toIntOrNull()
                        ?.let { it > page } == true
            }
        return linked || count >= PAGE_SIZE
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val title = doc.selectFirst("h2.entry-title")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("title")?.text()
                ?.substringBefore(" – Everia.club")?.trim()
                ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Album tidak ditemukan / album not found — ${manga.url}")
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc
                    .selectFirst("meta[property=og:image]")
                    ?.attr("content")?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.description = doc
                    .selectFirst("meta[property=og:description], meta[name=description]")
                    ?.attr("content")?.trim()?.takeIf { it.isNotBlank() }
                created.genre = doc.select("a[href*=/tag/]")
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
                    chapter.name = "Album"
                    chapter.chapter_number = 1f
                    chapter.date_upload = 0L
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
        val images = pageImages(doc).toMutableList()
        // WordPress <!--nextpage--> split: merge every sub-page
        // linked from .page-links (page 1 is the chapter URL).
        val subPages = doc.select(".page-links a.post-page-numbers[href]")
            .mapNotNull { link ->
                val number = link.text().trim().toIntOrNull()
                    ?: return@mapNotNull null
                if (number <= 1) null else number to link.absUrl("href")
                    .ifBlank { baseUrl + normalizeUrl(link.attr("href")) }
            }
            .distinctBy { it.first }
            .sortedBy { it.first }
            .take(MAX_SUBPAGES)
        for ((_, subUrl) in subPages) {
            images += pageImages(fetchDocument(subUrl))
        }
        val distinct = images.distinct()
        if (distinct.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka album di WebView / open the album in " +
                    "WebView: $url",
            )
        }
        return distinct.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    private fun pageImages(doc: Document): List<String> =
        doc.select(".entry-content img")
            .map { img -> img.attr("data-src").ifBlank { img.attr("src") } }
            .filter { it.startsWith("http") }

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
        private const val MAX_SUBPAGES = 50
        private const val PAGE_SIZE = 30
        private val PAGE_REGEX = Regex("""/page/(\d+)""")
    }
}
