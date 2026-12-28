package eu.kanade.tachiyomi.multisrc.hentaiimage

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

/**
 * Hentai Image (https://hentai-img.com) dedicated parser,
 * 28 Dec 2026.
 *
 * User screenshots: Terbaru = CloudflareException challenge,
 * while the same site opens fine in WebView. The installed
 * 1.6.1 is the old generic engine: it probes Madara /
 * MangaThemesia listing URLs in a burst (none of them exist on
 * this gallery site -- the homepage is just a menu) and it
 * predates the UA fix, so the clearance solved in WebView is
 * rejected for extension requests. One request per screen
 * here, no probing, no UA override.
 *
 * Verified live 28 Dec 2026 via impit_tls (HTTP 200, no
 * challenge from VM egress):
 *  - Latest: /search/[/page/N/], Popular: /ranking/[/page/N/],
 *    32 .image-list-item cards (.image-list-item-image a
 *    /image/<slug>/, cover p=160x200 thumb,
 *    .image-list-item-title), wp-pagenavi pagination.
 *  - Search: POST keyword=<query> to
 *    /default/images/process-search/ (the site's own form);
 *    later pages follow the wp-pagenavi next link template.
 *  - Detail: h2 title (h1 is the site logo), og:image cover,
 *    #detail_tag a tags, reader images
 *    a[data-modal-gallery-image-item] full-size hrefs
 *    (staticNN.../upload/.../N.webp), album split over
 *    /image/<slug>/page/N/ at 100 images per page -- one
 *    chapter per site page ("Album (N images)" when single,
 *    "Album part i" otherwise) so a 1000-image album does not
 *    load as one reader list. Related .image-list-item cards
 *    on the detail page never leak into the reader.
 * versionId = 2, host-locked, own icon.
 */
abstract class HentaiImageSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Hentai Image"
    override val lang = "all"
    override val baseUrl = "https://hentai-img.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA, or the
    // Cloudflare clearance solved in WebView is rejected for
    // extension requests (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing(fetchDocument(listingUrl("/ranking/", page)).first, page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing(fetchDocument(listingUrl("/search/", page)).first, page)

    private fun listingUrl(path: String, page: Int): String =
        baseUrl + if (page > 1) path + "page/$page/" else path

    // Search pagination template derived from the page-1
    // wp-pagenavi next link, keyed by query.
    @Volatile private var searchTemplate: Pair<String, String>? = null

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val keyword = query.trim()
        if (keyword.isBlank()) return getLatestUpdates(page)
        if (page == 1) {
            val (doc, finalUrl) = fetchDocument(
                "$baseUrl/default/images/process-search/",
                FormBody.Builder().add("keyword", keyword).build(),
            )
            searchTemplate = nextPageTemplate(doc, finalUrl)
                ?.let { keyword to it }
            return listing(doc, page, emptyIsError = false)
        }
        val template = searchTemplate?.takeIf { it.first == keyword }?.second
            ?: run {
                // Fresh process landing straight on page > 1:
                // re-run the form once to learn the template.
                val (doc, finalUrl) = fetchDocument(
                    "$baseUrl/default/images/process-search/",
                    FormBody.Builder().add("keyword", keyword).build(),
                )
                nextPageTemplate(doc, finalUrl)
                    ?.also { searchTemplate = keyword to it }
            }
            ?: return MangasPage(emptyList(), false)
        return listing(
            fetchDocument(template.replace("%d", page.toString())).first,
            page,
            emptyIsError = false,
        )
    }

    private fun nextPageTemplate(doc: Document, finalUrl: String): String? {
        val next = doc.selectFirst(".wp-pagenavi a.nextpostslink[href]")
            ?.absUrl("href")?.takeIf { it.isNotBlank() }
        if (next != null && PAGE_REGEX.containsMatchIn(next)) {
            return PAGE_REGEX.replace(next, "/page/%d/")
        }
        // Fallback: results landed on a pretty URL; paginate it
        // the same way /search/ and /ranking/ paginate.
        val base = finalUrl.substringBefore("?")
        return if (base.startsWith(baseUrl) && base != "$baseUrl/") {
            base.trimEnd('/') + "/page/%d/"
        } else {
            null
        }
    }

    private fun listing(
        doc: Document,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val mangas = doc.select(".image-list-item").mapNotNull { card ->
            val link = card.selectFirst(
                ".image-list-item-image a[href*=/image/]",
            ) ?: card.selectFirst("a[href*=/image/]")
                ?: return@mapNotNull null
            val img = card.selectFirst(".image-list-item-image img, img")
            val title = card.selectFirst(".image-list-item-title a")
                ?.text()?.trim()?.takeIf { it.isNotBlank() }
                ?: card.selectFirst(".image-list-item-title")
                    ?.text()?.trim()?.takeIf { it.isNotBlank() }
                ?: img?.attr("alt")?.trim()?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(link.attr("href"))
                manga.thumbnail_url = img
                    ?.let { it.attr("data-src").ifBlank { it.attr("src") } }
                    ?.let { if (it.startsWith("//")) "https:$it" else it }
                    ?.takeIf { it.startsWith("http") }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException("Daftar kosong / empty list — ${doc.location()}")
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.selectFirst(".wp-pagenavi a.nextpostslink[href]") != null ||
            doc.select(".wp-pagenavi a.page").any { link ->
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
        val doc = fetchDocument(baseUrl + manga.url).first
        val title = doc.selectFirst("h2")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[property=og:title]")
                ?.attr("content")?.removeSuffix(" - Hentai Image")?.trim()
                ?.takeIf { it.isNotBlank() }
            ?: throw IOException(
                "Album tidak ditemukan / album not found — ${manga.url}",
            )
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc
                    .selectFirst("meta[property=og:image]")
                    ?.attr("content")?.trim()
                    ?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.genre = doc.select("#detail_tag a")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.status = SManga.COMPLETED
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val imagesOnFirstPage = pageImages(doc).size
            val maxPage = doc.select("a[href*=/page/]")
                .mapNotNull { link ->
                    PAGE_REGEX.find(link.attr("href"))
                        ?.groupValues?.get(1)?.toIntOrNull()
                }
                .maxOrNull() ?: 1
            if (maxPage <= 1) {
                listOf(
                    SChapter.create().also { chapter ->
                        chapter.url = manga.url
                        chapter.name = "Album ($imagesOnFirstPage images)"
                        chapter.chapter_number = 1f
                        chapter.date_upload = 0L
                    },
                )
            } else {
                (1..maxPage).map { part ->
                    SChapter.create().also { chapter ->
                        chapter.url = manga.url.trimEnd('/') +
                            if (part > 1) "/page/$part/" else "/"
                        chapter.name = "Album part $part"
                        chapter.chapter_number = part.toFloat()
                        chapter.date_upload = 0L
                    }
                }
            }
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val doc = fetchDocument(url).first
        val images = pageImages(doc).distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka album di WebView / open the album in " +
                    "WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    private fun pageImages(doc: Document): List<String> =
        doc.select("a[data-modal-gallery-image-item][href]")
            .map { it.absUrl("href").ifBlank { it.attr("href") } }
            .filter { it.startsWith("http") }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl).substringBefore("?")
        return if (path.startsWith("/")) path else "/$path"
    }

    /** Returns the parsed document and the final URL after redirects. */
    private suspend fun fetchDocument(
        url: String,
        body: FormBody? = null,
    ): Pair<Document, String> {
        val request = if (body == null) {
            GET(url, headers)
        } else {
            POST(url, headers, body)
        }
        val (html, finalUrl) = try {
            client.newCall(request).awaitSuccessRetry().use { response ->
                response.body.string() to response.request.url.toString()
            }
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
        if (isCloudflareChallenge(html)) {
            throw IOException(
                "Cloudflare challenge — buka situs di WebView dulu / " +
                    "open the site in WebView first: $baseUrl/",
            )
        }
        return Jsoup.parse(html, finalUrl) to finalUrl
    }

    private fun isCloudflareChallenge(html: String): Boolean {
        val head = html.take(20_000)
        return head.contains("Just a moment", ignoreCase = true) ||
            head.contains("cf-challenge", ignoreCase = true) ||
            head.contains("Attention Required", ignoreCase = true) ||
            head.contains("challenge-platform", ignoreCase = true)
    }

    companion object {
        private val PAGE_REGEX = Regex("""/page/(\d+)/""")
    }
}
