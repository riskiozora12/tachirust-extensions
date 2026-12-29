package eu.kanade.tachiyomi.multisrc.hentaicosplay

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
 * Hentai Cosplay (https://hentai-cosplay-xxx.com) dedicated
 * parser, 28 Dec 2026.
 *
 * User screenshot: Terbaru "no titles parsed", last error HTTP
 * 404 on /series/?page=1. This is a photo-gallery site, not a
 * manga theme: cards are .image-list-item linking
 * /image/<slug>/, which the generic engine never matches.
 * One request per screen here, no probing.
 *
 * Verified live 28 Dec 2026 via impit_tls:
 *  - Latest: /search/[/page/N] ("New Images", 32 cards, newest
 *    dates first).
 *  - Popular: /ranking/[/page/N], same cards.
 *  - Search: /search/keyword/<query>[/page/N] (Frieren: 28
 *    cards, 41 pages).
 *  - Cards: .image-list-item, title .image-list-item-title a,
 *    cover .image-list-item-image img (p=160x200 webp, upgraded
 *    to p=700), date .image-list-item-regist-date.
 *  - Detail: title #title h2, tags #detail_tag a, cover
 *    og:image, one gallery = one chapter.
 *  - Reader: full-size webp anchors
 *    #display_image_detail a[data-modal-gallery-image-item]
 *    (48 photos on the sampled gallery); related-gallery cards
 *    live outside that container, so they never leak in.
 *
 * Mobile template (app WebView UA, user screenshot 28 Dec 2026
 * 22:54 WITA Populer empty): cards #entry_list li > a, cover
 * .content_img img, detail title #right_sidebar h3, reader
 * #detail_list a[data-modal-gallery-image-item]. Both templates
 * parsed; desktop verified impit_tls, mobile verified live
 * with mobile UA (ranking/latest 22, search 20, detail 54).
 * versionId = 2, host-locked, own icon.
 */
abstract class HentaiCosplaySource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Hentai Cosplay"
    override val lang = "all"
    override val baseUrl = "https://hentai-cosplay-xxx.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing(if (page > 1) "/ranking/page/$page/" else "/ranking/", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing(if (page > 1) "/search/page/$page/" else "/search/", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) return getLatestUpdates(page)
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            .replace("+", "%20")
        val path = if (page > 1) {
            "/search/keyword/$encoded/page/$page/"
        } else {
            "/search/keyword/$encoded/"
        }
        return listing(path, page, emptyIsError = false)
    }

    private suspend fun listing(
        path: String,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val desktop = doc.select(".image-list-item").mapNotNull { card ->
            val link = card.selectFirst(".image-list-item-title a[href*=/image/]")
                ?: card.selectFirst(".image-list-item-image a[href*=/image/]")
                ?: return@mapNotNull null
            val title = link.text().trim().takeIf { it.isNotBlank() }
                ?: card.selectFirst("img")?.attr("alt")?.trim()
                    ?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(link.attr("href"))
                manga.thumbnail_url = card
                    .selectFirst(".image-list-item-image img, img")
                    ?.let { img -> img.attr("data-src").ifBlank { img.attr("src") } }
                    ?.takeIf { it.startsWith("http") }
                    ?.replace("p=160x200/", "p=700/")
            }
        }
        // Mobile template (app UA): #entry_list li > a cards.
        val mobile = doc.select("#entry_list > li > a[href*=/image/]")
            .mapNotNull { link ->
                val img = link.selectFirst(".content_img img, img")
                val title = img?.attr("alt")?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?: link.select("span").lastOrNull()?.text()?.trim()
                        ?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = normalizeUrl(link.attr("href"))
                    manga.thumbnail_url = img
                        ?.let { it.attr("data-src").ifBlank { it.attr("src") } }
                        ?.takeIf { it.startsWith("http") }
                        ?.replace("p=160x200/", "p=700/")
                }
            }
        val mangas = (desktop + mobile).distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException("Daftar kosong / empty list \u2014 $baseUrl$path")
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.select("a[href*=/page/]").any { link ->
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
        val title = doc.selectFirst("#title h2")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("#right_sidebar h3")?.text()?.trim()
                ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[property=og:title]")
                ?.attr("content")?.removeSuffix(" - Hentai Cosplay")
                ?.trim()?.takeIf { it.isNotBlank() }
            ?: throw IOException(
                "Galeri tidak ditemukan / gallery not found \u2014 ${manga.url}",
            )
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc
                    .selectFirst("meta[property=og:image]")
                    ?.attr("content")?.takeIf { it.startsWith("http") }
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
            val photos = pageImages(doc).size
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url
                    chapter.name = if (photos > 0) {
                        "Gallery ($photos photos)"
                    } else {
                        "Gallery"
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
        val images = pageImages(doc).distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found \u2014 " +
                    "buka galeri di WebView / open the gallery in " +
                    "WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    private fun pageImages(doc: Document): List<String> =
        doc.select(
            "#display_image_detail a[data-modal-gallery-image-item], " +
                "#detail_list a[data-modal-gallery-image-item]",
        )
            .map { it.attr("href") }
            .filter { it.startsWith("http") }
            .ifEmpty {
                doc.select("#display_image_detail img, #detail_list img")
                    .map { img -> img.attr("data-src").ifBlank { img.attr("src") } }
                    .filter { it.startsWith("http") }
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
        // Audit G-03: no challenge detection; a CF page parsed as an
        // empty gallery instead of telling the user to open WebView.
        val head = body.take(20_000)
        if (head.contains("Just a moment", true) ||
            head.contains("cf-challenge", true) ||
            head.contains("Attention Required", true)
        ) {
            throw IOException(
                "Cloudflare challenge — buka situs di WebView dulu / " +
                    "open the site in WebView first: $url",
            )
        }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        if (e.message?.contains("HTTP 429") == true) {
            throw IOException(
                "Situs membatasi permintaan (HTTP 429) \u2014 tunggu " +
                    "sebentar lalu coba lagi / rate limited, wait and " +
                    "retry: $url",
                e,
            )
        }
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} \u2014 $url", e)
    }

    companion object {
        private val PAGE_REGEX = Regex("""/page/(\d+)/""")
    }
}
