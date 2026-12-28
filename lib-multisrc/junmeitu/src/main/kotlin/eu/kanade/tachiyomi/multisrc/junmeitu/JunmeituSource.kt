package eu.kanade.tachiyomi.multisrc.junmeitu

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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.Headers
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLEncoder

/**
 * Junmeitu (https://meijuntu.com) dedicated parser,
 * 28 Dec 2026.
 *
 * User screenshot: Terbaru "no titles parsed", last error
 * HTTP 404 on the probed latest archive. Junmeitu
 * is a photo-album site, not a manga theme: album cards are
 * .pic-list li a[href=/beauty/<slug>.html] with the title in
 * <p>/img alt, which neither the generic engine's card
 * selectors nor its manga/series anchor fallback match, so
 * every probed listing parsed 0 titles. One request per
 * screen here, no probing.
 *
 * Verified live 28 Dec 2026 via impit_tls (phone proxy;
 * VM egress timed out):
 *  - Latest: /beauty/ + /beauty/index-N.html, 32 cards,
 *    pagination up to index-1903.
 *  - Popular: /beauty/hot-N.html, same cards.
 *  - Search: /search/<query>-N.html (the /search/?q= form
 *    lands there), 24 cards on page 1 of the sampled query,
 *    14 on page 2.
 *  - Detail: h1.title, .picture-details with model/agency/
 *    date, one album = one chapter.
 *  - Reader: .content .pictures img, ONE photo per
 *    sub-page <slug>-N.html linked from .pages (52 photos
 *    on the sampled album, first/last image HTTP 200);
 *    sub-pages are merged in parallel batches of 8.
 *    Related-album covers (.relations, lazy data-src) live
 *    outside .content .pictures, so they never leak in.
 * versionId = 2, host-locked, own icon.
 */
abstract class JunmeituSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Junmeitu"
    override val lang = "all"
    override val baseUrl = "https://meijuntu.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing("/beauty/hot-$page.html", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing(if (page > 1) "/beauty/index-$page.html" else "/beauty/", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) return getLatestUpdates(page)
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        return listing("/search/$encoded-$page.html", page, emptyIsError = false)
    }

    private suspend fun listing(
        path: String,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = doc.select(".pic-list li a[href]")
            .mapNotNull { link ->
                val url = normalizeUrl(link.attr("href"))
                if (!ALBUM_REGEX.matches(url)) return@mapNotNull null
                val title = link.selectFirst("p")?.text()?.trim()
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
                }
            }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $baseUrl$path")
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.select("a[href]").any { link ->
            val number = link.text().trim().toIntOrNull()
                ?: return@any false
            number > page &&
                PAGE_LINK_REGEX.find(link.attr("href"))
                    ?.groupValues?.get(1)?.toIntOrNull() == number
        }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val title = doc.selectFirst("h1.title")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Album tidak ditemukan / album not found — ${manga.url}")
        val photos = totalPages(doc)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc
                    .selectFirst(".content .pictures img")
                    ?.let { img -> img.attr("data-src").ifBlank { img.attr("src") } }
                    ?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.author = doc
                    .selectFirst(".picture-details .special span.gao")
                    ?.text()?.trim()?.takeIf { it.isNotBlank() }
                created.genre = doc
                    .select(".picture-details a[href*=/xzjg/] span.gao")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString().takeIf { it.isNotBlank() }
                created.description = doc.selectFirst(".picture-details")
                    ?.text()?.trim()?.takeIf { it.isNotBlank() }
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
                    chapter.name = if (photos > 1) "Album ($photos photos)" else "Album"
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
        val total = totalPages(doc).coerceAtMost(MAX_PHOTOS)
        // One photo per sub-page <slug>-N.html (.pages links);
        // merge them all, in parallel batches to stay gentle.
        val stem = chapter.url.removeSuffix(".html")
        val rest = if (total > 1) {
            coroutineScope {
                (2..total).chunked(BATCH).flatMap { batch ->
                    batch.map { number ->
                        async {
                            pageImages(
                                fetchDocument("$baseUrl$stem-$number.html"),
                            )
                        }
                    }.awaitAll().flatten()
                }
            }
        } else {
            emptyList()
        }
        val images = (pageImages(doc) + rest).distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka album di WebView / open the album in " +
                    "WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    private fun totalPages(doc: Document): Int =
        doc.select(".pages a[href]").mapNotNull { link ->
            link.text().trim().toIntOrNull()
        }.maxOrNull() ?: 1

    private fun pageImages(doc: Document): List<String> =
        doc.select(".content .pictures img")
            .map { img -> img.attr("data-src").ifBlank { img.attr("src") } }
            .filter { it.startsWith("http") }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl)
            .removePrefix("https://www.meijuntu.com")
            .removePrefix("https://www.junmeitu.com")
            .substringBefore("?")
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
        private const val BATCH = 8
        private const val MAX_PHOTOS = 1000
        private val ALBUM_REGEX =
            Regex("""^/(beauty|handsome|street|news)/[a-z0-9_]+\.html$""")
        private val PAGE_LINK_REGEX = Regex("""-(\d+)\.html$""")
    }
}
