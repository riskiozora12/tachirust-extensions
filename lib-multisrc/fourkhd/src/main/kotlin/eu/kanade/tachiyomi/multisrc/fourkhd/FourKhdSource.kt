package eu.kanade.tachiyomi.multisrc.fourkhd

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
import java.util.Locale

/**
 * 4KHD (https://www.4khd.com) dedicated parser, 28 Dec 2026.
 *
 * User screenshot: Terbaru "no titles parsed", last error HTTP 404
 * on /series/?page=1. 4KHD is a plain WordPress photo-album site,
 * not a manga theme: cards are li.wp-block-post linking
 * /content/<yy>/<slug>.html, which neither the generic engine's
 * card selectors nor its /manga|series|... anchor fallback match,
 * so every probed listing (homepage included) parsed 0 titles.
 * One request per screen here, no probing.
 *
 * Verified live 28 Dec 2026 via impit_tls:
 *  - Latest: / and /page/N, 12 li.wp-block-post cards (title in
 *    .wp-block-post-title a, cover .wp-block-post-featured-image
 *    img, category-* class on the li), pagination
 *    .wp-block-query-pagination a.page-numbers.
 *  - Popular: /pages/popular[/page/N], same cards.
 *  - Search: /search/<query>[/page/N] (the WP ?s= form 302s
 *    there), same cards.
 *  - Detail: title .wp-block-post-title (the h1 is the site
 *    logo), one album = one chapter, photo count in the title
 *    ("[2.29GB-73photos]").
 *  - Reader: .entry-content img, split over WordPress sub-pages
 *    <post>.html/2../4 linked from .page-links a.page-numbers
 *    (20+20+20+13 = 73 photos on the sampled album); sub-pages
 *    are merged into one chapter. Related-album covers live
 *    outside .entry-content, so they never leak in.
 * versionId = 2, host-locked, own icon.
 */
abstract class FourKhdSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "4KHD"
    override val lang = "all"
    override val baseUrl = "https://www.4khd.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing(if (page > 1) "/pages/popular/page/$page" else "/pages/popular", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing(if (page > 1) "/page/$page" else "/", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) return getLatestUpdates(page)
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val path = if (page > 1) "/search/$encoded/page/$page" else "/search/$encoded"
        return listing(path, page, emptyIsError = false)
    }

    private suspend fun listing(
        path: String,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = doc.select("li.wp-block-post").mapNotNull { card ->
            val link = card.selectFirst(".wp-block-post-title a[href*=/content/]")
                ?: card.selectFirst(".wp-block-post-featured-image a[href*=/content/]")
                ?: return@mapNotNull null
            val title = card.selectFirst(".wp-block-post-title")?.text()?.trim()
                ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(link.attr("href"))
                manga.thumbnail_url = card
                    .selectFirst(".wp-block-post-featured-image img, img")
                    ?.let { img -> img.attr("data-src").ifBlank { img.attr("src") } }
                    ?.takeIf { it.startsWith("http") }
                manga.genre = card.classNames()
                    .filter { it.startsWith("category-") }
                    .map {
                        it.removePrefix("category-").replace('-', ' ')
                            .replaceFirstChar { c -> c.titlecase(Locale.ROOT) }
                    }
                    .distinct().joinToString().takeIf { it.isNotBlank() }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $baseUrl$path")
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.select(".wp-block-query-pagination a.page-numbers").any { link ->
            link.text().replace(",", "").trim().toIntOrNull()
                ?.let { it > page } == true
        }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val title = doc.selectFirst(".wp-block-post-title")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Album tidak ditemukan / album not found — ${manga.url}")
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc.selectFirst(".entry-content img")
                    ?.let { img -> img.attr("data-src").ifBlank { img.attr("src") } }
                    ?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.description = doc
                    .selectFirst("meta[property=og:description]")
                    ?.attr("content")?.trim()?.takeIf { it.isNotBlank() }
                created.genre = manga.genre
                created.status = SManga.COMPLETED
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val photos = PHOTOS_REGEX.find(title)?.groupValues?.get(1)
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url
                    chapter.name = if (photos != null) {
                        "Album ($photos photos)"
                    } else {
                        "Album"
                    }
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
        val subPages = doc.select(".page-links a.page-numbers[href]")
            .mapNotNull { link ->
                val number = link.text().trim().toIntOrNull() ?: return@mapNotNull null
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
        private val PHOTOS_REGEX = Regex("""(\d+)\s*photos""", RegexOption.IGNORE_CASE)
    }
}
