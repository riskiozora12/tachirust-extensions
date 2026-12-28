package eu.kanade.tachiyomi.multisrc.nsfwalbum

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
 * NSFWalbum (https://nsfwalbum.com) dedicated parser,
 * 28 Dec 2026.
 *
 * User screenshot: Terbaru "no titles parsed", last error
 * HTTP 404 on the probed series archive. NSFWalbum is a JS
 * photo-album search engine, not a manga theme: the homepage
 * shell carries no cards at all, listings load over AJAX.
 * One request per screen here, no probing.
 *
 * Verified live 28 Dec 2026 via impit_tls through the phone
 * proxy (VM egress times out on this host):
 *  - Listing: GET /backend.php?&queryString=<q>&prev_items=4
 *    &p=N, q empty = newest (31-32 cards/page), q of the
 *    form "search=<text>" = search (29 cards sampled);
 *    an empty body means end of list / no results.
 *    Cards are figure.video_figure with the title in
 *    .video_name a[href=/album/<id>] and the cover in
 *    img.thumbPhoto. The site has no popular endpoint
 *    (nav is only "New" + "Sites/Models"), so Popular
 *    shows the same newest feed as Latest.
 *  - Detail: /album/<id> is server-rendered (the age gate
 *    is a JS overlay only, content needs no cookie):
 *    .gallery_name h6 title, .models studio/model links,
 *    meta description, img.albumPhoto thumbs in data-src
 *    (first batch) / data-lz (the rest), 226 photos on the
 *    sampled album. One album = one chapter.
 *  - Reader: full images by thumb transform, each verified
 *    HTTP 200 live (thumb ~17 KB, full ~1.3-1.9 MB):
 *    image.imx.to/u/t/ -> /u/i/, i.imx.to/t/ -> /i/,
 *    tN.pixhost.cc/thumbs/ -> imgN.pixhost.cc/images/.
 *    Unknown hosts resolve lazily in getImageUrl through
 *    the site's own route: iframe_image.php?id=<photoId>
 *    carries an XOR-obfuscated "spirit" token, and
 *    backend.php?&spirit=<token>&photo=<photoId> returns
 *    JSON [fullUrl, width, height].
 * versionId = 2, host-locked, own icon.
 */
abstract class NsfwAlbumSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "NSFWalbum"
    override val lang = "all"
    override val baseUrl = "https://nsfwalbum.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing("", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing("", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) return getLatestUpdates(page)
        return listing("search=" + query.trim(), page, emptyIsError = false)
    }

    private suspend fun listing(
        queryString: String,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val encoded = URLEncoder.encode(queryString, "UTF-8")
        val url = "$baseUrl/backend.php?&queryString=$encoded" +
            "&prev_items=4&p=$page"
        val doc = fetchDocument(url)
        val mangas = doc.select("figure.video_figure")
            .mapNotNull { card ->
                val link = card.selectFirst(".video_name a[href*=/album/]")
                    ?: return@mapNotNull null
                val title = link.text().trim()
                    .takeIf { it.isNotBlank() } ?: return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = normalizeUrl(link.attr("href"))
                    manga.thumbnail_url = card
                        .selectFirst("img.thumbPhoto")
                        ?.attr("src")?.takeIf { it.startsWith("http") }
                }
            }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException(
                "Daftar kosong / empty list — buka di WebView " +
                    "dulu bila situs meminta verifikasi / open in " +
                    "WebView first if the site asks: $baseUrl",
            )
        }
        // Empty body = end of feed; a non-empty page may still
        // be followed by one empty fetch, which stops paging.
        return MangasPage(mangas, mangas.isNotEmpty())
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val photos = albumPhotos(doc)
        val title = doc.selectFirst(".gallery_name h6")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: manga.title.takeIf { it.isNotBlank() }
            ?: throw IOException("Album tidak ditemukan / album not found — ${manga.url}")
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = photos.firstOrNull()?.thumb
                    ?: manga.thumbnail_url
                created.description = doc
                    .selectFirst("meta[name=description]")
                    ?.attr("content")?.trim()?.takeIf { it.isNotBlank() }
                created.genre = doc.select(".models a")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString().takeIf { it.isNotBlank() }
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
                    chapter.name = if (photos.isNotEmpty()) {
                        "Album (${photos.size} photos)"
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
        val photos = albumPhotos(fetchDocument(url))
        if (photos.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka album di WebView / open the album in " +
                    "WebView: $url",
            )
        }
        // imageUrl stays null so getImageUrl resolves each page
        // lazily; the thumb rides in the fragment for the
        // no-request transform, the photo id for the fallback.
        return photos.mapIndexed { index, photo ->
            Page(
                index,
                "$baseUrl/iframe_image.php?id=${photo.id}#${photo.thumb}",
                null,
            )
        }
    }

    override suspend fun getImageUrl(page: Page): String {
        val thumb = page.url.substringAfter("#", "")
        val full = fullImageUrl(thumb)
        if (full != thumb) return full
        // Unknown image host: use the site's own resolution
        // route (spirit token from the iframe page, then the
        // backend photo JSON). Fall back to the thumb rather
        // than failing the page outright.
        val photoId = PHOTO_ID_REGEX.find(page.url)?.groupValues?.get(1)
            ?: return thumb.ifBlank {
                throw IOException("Gambar tidak ditemukan / image not found — ${page.url}")
            }
        return try {
            val iframe = fetchText("$baseUrl/iframe_image.php?id=$photoId")
            val match = SPIRIT_REGEX.find(iframe)
                ?: throw IOException("spirit token not found")
            val key = match.groupValues[2].toInt()
            val spirit = match.groupValues[1]
                .map { (it.code xor key).toChar() }.joinToString("")
            val encoded = URLEncoder.encode(spirit, "UTF-8")
            val json = fetchText(
                "$baseUrl/backend.php?&spirit=$encoded&photo=$photoId",
            )
            JSON_URL_REGEX.find(json)?.groupValues?.get(1)
                ?.replace("\\/", "/")
                ?.takeIf { it.startsWith("http") }
                ?: throw IOException("full image url not found")
        } catch (e: Exception) {
            thumb.ifBlank { throw e }
        }
    }

    private data class AlbumPhoto(val id: String, val thumb: String)

    private fun albumPhotos(doc: Document): List<AlbumPhoto> =
        doc.select("img.albumPhoto").mapNotNull { img ->
            val thumb = img.attr("data-src")
                .ifBlank { img.attr("data-lz") }
                .takeIf { it.startsWith("http") }
                ?: return@mapNotNull null
            AlbumPhoto(img.attr("data-img-id"), thumb)
        }.distinctBy { it.thumb }

    private fun fullImageUrl(thumb: String): String {
        if (thumb.isBlank()) return thumb
        PIXHOST_REGEX.find(thumb)?.let { match ->
            return thumb.replace(
                match.value,
                "https://img${match.groupValues[1]}.pixhost.cc/images/",
            )
        }
        return thumb
            .replace("image.imx.to/u/t/", "image.imx.to/u/i/")
            .replace("i.imx.to/t/", "i.imx.to/i/")
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl).substringBefore("?")
        return if (path.startsWith("/")) path else "/$path"
    }

    private suspend fun fetchDocument(url: String): Document =
        Jsoup.parse(fetchText(url), url)

    private suspend fun fetchText(url: String): String = try {
        client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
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
        private val PIXHOST_REGEX =
            Regex("""^https://t(\d+)\.pixhost\.cc/thumbs/""")
        private val PHOTO_ID_REGEX = Regex("""[?&]id=(\d+)""")
        private val SPIRIT_REGEX =
            Regex("""annihilate\("([^"]+)",\s*(\d+)\)""")
        private val JSON_URL_REGEX = Regex(""""(https:[^"]+)"""")
    }
}
