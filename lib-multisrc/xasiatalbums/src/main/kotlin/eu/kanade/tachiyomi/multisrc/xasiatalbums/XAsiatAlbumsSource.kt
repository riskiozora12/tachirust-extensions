package eu.kanade.tachiyomi.multisrc.xasiatalbums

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
 * XAsiat Albums (https://www.xasiat.com) dedicated parser,
 * 28 Dec 2026.
 *
 * User screenshot: album detail loaded (title/cover/
 * description) but "0 bab / Tidak ada bab yang ditemukan".
 * xasiat.com is a KVS tube site, not a manga theme, so the
 * generic engine found no chapter anchors. One request per
 * screen here, no probing.
 *
 * Structure from the upstream Keiyoushi XAsiat Albums
 * source (site is hard-Cloudflare from the VM and the phone
 * proxy -- impit/scrapling/alveria/cfbypass all challenged
 * 28 Dec 2026 -- but listing/detail already load on the
 * user's phone, so clearance + matching UA reach these
 * endpoints too):
 *  - Listings are KVS async blocks, 12 albums per page:
 *    /albums/?mode=async&function=get_block&block_id=
 *    list_albums_common_albums_list&from=N&sort_by=...
 *    (popular album_viewed_week, latest post_date), cards
 *    .list-albums .item a[href*=/albums/] with title attr
 *    and img data-original cover.
 *  - Search: /search/search/ with block
 *    list_albums_albums_list_search_result, q=<query> and
 *    a separate from_albums offset.
 *  - Detail: .entry-title, og:image / og:description,
 *    .info-content a tag links, one album = one chapter.
 *  - Reader: every image is on the detail page as
 *    a[href*=/get_image/] (href ends ".jpg/" with a trailing
 *    slash; the img inside is a lazy-load placeholder).
 *    Related-album anchors never contain /get_image/, so
 *    they cannot leak in.
 *  - HTML requests carry X-Requested-With: XMLHttpRequest
 *    (the async blocks expect it); image requests drop it
 *    so the CDN does not 403.
 * versionId = 2, host-locked, own icon.
 */
abstract class XAsiatAlbumsSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "XAsiat Albums"
    override val lang = "all"
    override val baseUrl = "https://www.xasiat.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA so the
    // Cloudflare clearance stays valid (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    // X-Requested-With goes on HTML requests only (added in
    // fetchDocument), never in headersBuilder, so image
    // requests to the CDN do not carry it.

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing("/albums/", BLOCK_LIST, page, "sort_by=album_viewed_week")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing("/albums/", BLOCK_LIST, page, "sort_by=post_date")

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) return getLatestUpdates(page)
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            .replace("+", "%20")
        return listing(
            "/search/search/",
            BLOCK_SEARCH,
            page,
            "q=$encoded",
            emptyIsError = false,
        )
    }

    private suspend fun listing(
        path: String,
        blockId: String,
        page: Int,
        extra: String,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val offset = (page - 1) * ITEMS_PER_PAGE + 1
        val url = buildString {
            append(baseUrl).append(path)
            append("?mode=async&function=get_block&block_id=")
            append(blockId)
            append("&from=").append(offset)
            if (blockId == BLOCK_SEARCH) {
                append("&from_albums=").append(offset)
            }
            append("&").append(extra)
            append("&_=").append(System.currentTimeMillis())
        }
        val doc = fetchDocument(url)
        val mangas = doc.select(".list-albums .item a[href]")
            .mapNotNull { link ->
                val albumUrl = normalizeUrl(link.attr("href"))
                if (!albumUrl.contains("/albums/")) return@mapNotNull null
                val title = link.attr("title").trim()
                    .ifBlank {
                        link.selectFirst("img")?.attr("alt")?.trim().orEmpty()
                    }
                    .takeIf { it.isNotBlank() } ?: return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = albumUrl
                    manga.thumbnail_url = link.selectFirst("img")
                        ?.let { img ->
                            img.attr("data-original")
                                .ifBlank { img.attr("src") }
                        }
                        ?.takeIf { it.startsWith("http") }
                    manga.status = SManga.COMPLETED
                }
            }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException(
                "Daftar kosong / empty list — buka situs di " +
                    "WebView dulu / open the site in WebView " +
                    "first: $baseUrl/albums/",
            )
        }
        val hasNext = doc.select(".pagination a[href], .pages a[href], .pager a[href]")
            .any { it.text().contains("Next", ignoreCase = true) } ||
            mangas.size >= ITEMS_PER_PAGE
        return MangasPage(mangas, hasNext)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val title = doc.selectFirst(".entry-title")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("h1")?.text()?.trim()
                ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Album tidak ditemukan / album not found — ${manga.url}")
        val photos = albumImages(doc).size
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
                created.genre = doc.select(".info-content a")
                    .filter { it.attr("href").contains("/albums/") }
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
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url
                    chapter.name = if (photos > 0) {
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
        val images = albumImages(fetchDocument(url)).distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka album di WebView / open the album in " +
                    "WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    private fun albumImages(doc: Document): List<String> =
        doc.select("a[href*=/get_image/]")
            .mapNotNull { link ->
                val href = link.attr("href").trim()
                when {
                    href.startsWith("http") -> href
                    href.startsWith("//") -> "https:$href"
                    href.startsWith("/") -> baseUrl + href
                    else -> null
                }
            }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl).substringBefore("?")
        return if (path.startsWith("/")) path else "/$path"
    }

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers.newBuilder()
                .set("X-Requested-With", "XMLHttpRequest").build())).awaitSuccessRetry()
            .use { it.body.string() }
        if (body.contains("<title>Just a moment", true) &&
            body.contains("challenge-platform")
        ) {
            throw IOException(
                "Cloudflare challenge — buka situs di WebView " +
                    "dulu / open the site in WebView first: $baseUrl/",
            )
        }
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
        private const val ITEMS_PER_PAGE = 12
        private const val BLOCK_LIST = "list_albums_common_albums_list"
        private const val BLOCK_SEARCH =
            "list_albums_albums_list_search_result"
    }
}
