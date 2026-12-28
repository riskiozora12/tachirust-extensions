package eu.kanade.tachiyomi.multisrc.foamgirl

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
import java.util.TimeZone

/**
 * FoamGirl (https://foamgirl.net) dedicated parser, 28 Dec 2026.
 *
 * User screenshots: Terbaru showed only the two featured-slider
 * albums (Bomi, Lenti) and then loaded forever; the Lenti album
 * detail had 0 chapters. FoamGirl is a WordPress CX-UDY
 * photo-album site, not a manga theme: real cards are li.i_list
 * with a.meta-title linking /<id>.html, which the generic
 * engine misses (it matched only the header slider, and no
 * chapter links exist on an album page). One request per
 * screen here, no probing.
 *
 * Verified live 28 Dec 2026 via impit_tls:
 *  - Latest: / and /page/N, 20 li.i_list cards (title
 *    a.meta-title, cover img.waitpic data-original, photo count
 *    .postlist-imagenum), pagination .navigation.pagination
 *    a.page-numbers (2639 pages). No popular listing exists on
 *    the site, so Popular mirrors Latest.
 *  - Search: /?s=<query> (page N: /page/N/?s=<query>), same
 *    cards ("Lenti" = 6 cards, incl. the screenshot album
 *    /1832362.html).
 *  - Detail: title .item_title h1 with the photo count in
 *    span.post_title_topimg ("(90P)"), category
 *    .image-info-cat a, date .image-info-time (yyyy.MM.dd),
 *    one album = one chapter.
 *  - Reader: #image_div img, 15 photos per sub-page split over
 *    /<id>_2.html../<id>_6.html linked from
 *    .nav-links.page_imges a.page-numbers (90 photos on the
 *    sampled album); sub-pages are merged into one chapter.
 *    Related-album covers (.xg_content) and the ad banner live
 *    outside #image_div, so they never leak in.
 * versionId = 2, host-locked, own icon.
 */
abstract class FoamGirlSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "FoamGirl"
    override val lang = "all"
    override val baseUrl = "https://foamgirl.net"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    // The site has no popular/hot listing; mirror Latest.
    override suspend fun getPopularManga(page: Int): MangasPage =
        getLatestUpdates(page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing(if (page > 1) "/page/$page" else "/", page)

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
        val mangas = doc.select("li.i_list").mapNotNull { card ->
            val link = card.selectFirst("a.meta-title[href]")
                ?: return@mapNotNull null
            val title = link.text().trim()
                .takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(link.attr("href"))
                manga.thumbnail_url = card.selectFirst("img")
                    ?.let { img ->
                        img.attr("data-original")
                            .ifBlank { img.attr("data-src") }
                            .ifBlank { img.attr("src") }
                    }
                    ?.takeIf { it.startsWith("http") }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $baseUrl$path")
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.select(".navigation.pagination a.page-numbers[href]").any { link ->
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
        val heading = doc.selectFirst(".item_title h1")
            ?: throw IOException("Album tidak ditemukan / album not found — ${manga.url}")
        val countText = heading.selectFirst("span.post_title_topimg")
            ?.text()?.trim().orEmpty()
        val title = heading.ownText().trim()
            .ifBlank { heading.text().removeSuffix(countText).trim() }
            .takeIf { it.isNotBlank() }
            ?: throw IOException("Album tidak ditemukan / album not found — ${manga.url}")
        val photos = PHOTOS_REGEX.find(countText)?.groupValues?.get(1)
            ?: PHOTOS_REGEX.find(title)?.groupValues?.get(1)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc.selectFirst("#image_div img")
                    ?.attr("src")?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.description = doc
                    .selectFirst("meta[name=description]")
                    ?.attr("content")?.trim()?.takeIf { it.isNotBlank() }
                created.genre = (
                    doc.select(".image-info-cat a").map { it.text().trim() } +
                        doc.select(".single-tags a").map { it.text().trim() }
                    ).filter { it.isNotBlank() }.distinct()
                    .joinToString().takeIf { it.isNotBlank() }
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
                    chapter.name = if (photos != null) {
                        "Album ($photos photos)"
                    } else {
                        "Album"
                    }
                    chapter.chapter_number = 1f
                    chapter.date_upload = parseDate(
                        doc.selectFirst(".image-info-time")?.text(),
                    )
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
        // Album split 15 photos per sub-page (/<id>_2.html ...):
        // merge every sub-page linked from the page nav.
        val subPages = doc.select(".nav-links.page_imges a.page-numbers[href]")
            .mapNotNull { link ->
                val number = link.text().trim().toIntOrNull()
                    ?: return@mapNotNull null
                if (number <= 1) {
                    null
                } else {
                    number to link.absUrl("href")
                        .ifBlank { baseUrl + normalizeUrl(link.attr("href")) }
                }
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
        doc.select("#image_div img")
            .map { img ->
                img.attr("data-original")
                    .ifBlank { img.attr("data-src") }
                    .ifBlank { img.attr("src") }
            }
            .filter { it.startsWith("http") }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl).substringBefore("?")
        return if (path.startsWith("/")) path else "/$path"
    }

    private fun parseDate(text: String?): Long {
        val value = text?.trim()?.takeIf { it.isNotBlank() } ?: return 0L
        return try {
            SimpleDateFormat("yyyy.MM.dd", Locale.ROOT).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.parse(value)?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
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
        private const val MAX_SUBPAGES = 100
        private val PHOTOS_REGEX = Regex("""(\d+)\s*(?:P\b|photos)""", RegexOption.IGNORE_CASE)
        private val PAGE_REGEX = Regex("""/page/(\d+)""")
    }
}
