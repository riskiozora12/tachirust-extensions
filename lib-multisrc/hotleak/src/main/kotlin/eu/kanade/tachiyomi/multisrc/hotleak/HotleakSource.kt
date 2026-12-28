package eu.kanade.tachiyomi.multisrc.hotleak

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
import kotlin.math.ceil

/**
 * Hotleak (https://hotleak.vip) dedicated parser, 28 Dec 2026.
 *
 * User screenshot: detail loaded (Mackenzie Jones) but "0 bab /
 * Tidak ada bab yang ditemukan". Hotleak is a creator photo/video
 * site, not a manga theme, so the generic engine found no chapter
 * links. One request per screen here, no probing.
 *
 * Verified live 28 Dec 2026 via impit_tls through the phone proxy
 * (VM egress times out on this host):
 *  - Popular: /hot?page=N, Latest: /creators?page=N, 28 creator
 *    cards each, page 2 disjoint from page 1.
 *  - Search: /search?search=<q> (form field name "search"),
 *    creator cards; "mackenzie" returned 12 incl. mackzjoness.
 *  - Cards: article.movie-item > a[href=/<username>],
 *    h3.movie-link title, img.post-thumbnail cover,
 *    .date "@username".
 *  - Detail: /<username>/photo, og:title/og:description/og:image,
 *    "Photos (866)" count in the media tabs, 48 photos per page.
 *  - Reader page 1: .light-gallery-item[data-src] full-size
 *    image-cdn.hotleak.vip/storage/images/...webp (HTTP 200).
 *  - Reader page N>1: ajax GET /<username>?page=N&type=photos
 *    with X-Requested-With: XMLHttpRequest returns a JSON array
 *    (48 items) whose "banner" field is the full-size image path;
 *    without the header the site returns the HTML profile page.
 * Chapters are photo pages (48 photos each) derived from the
 * Photos count; videos are not readable as manga pages and are
 * left to WebView. versionId = 2, host-locked, own icon.
 */
abstract class HotleakSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Hotleak"
    override val lang = "all"
    override val baseUrl = "https://hotleak.vip"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing("/hot?page=$page")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing("/creators?page=$page")

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) return getLatestUpdates(page)
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            .replace("+", "%20")
        return listing("/search?search=$encoded&page=$page", emptyIsError = false)
    }

    private suspend fun listing(
        path: String,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = doc.select("article.movie-item > a[href]")
            .mapNotNull { link ->
                val url = normalizeUrl(link.attr("href"))
                val slug = url.trim('/')
                if (slug.isBlank() || '/' in slug || slug in RESERVED) {
                    return@mapNotNull null
                }
                val title = link.selectFirst("h3.movie-link")?.text()?.trim()
                    ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = url
                    manga.thumbnail_url = link.selectFirst("img.post-thumbnail")
                        ?.attr("src")?.trim()?.takeIf { it.startsWith("http") }
                    manga.author = link.selectFirst(".date")?.text()?.trim()
                        ?.takeIf { it.isNotBlank() }
                }
            }.distinctBy { it.url }
        if (mangas.isEmpty() && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $baseUrl$path")
        }
        return MangasPage(mangas, mangas.size >= PAGE_SIZE)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val username = manga.url.trim('/')
        val doc = fetchDocument("$baseUrl/$username/photo")
        val ogTitle = doc.selectFirst("meta[property=og:title]")
            ?.attr("content")?.trim().orEmpty()
        val title = ogTitle
            .replace(Regex("""\s+aka\s+\S+\s+OnlyFans.*$"""), "")
            .replace(Regex("""\s+OnlyFans.*$"""), "")
            .trim().takeIf { it.isNotBlank() }
            ?: manga.title.takeIf { it.isNotBlank() }
            ?: throw IOException("Kreator tidak ditemukan / creator not found — ${manga.url}")
        val photoCount = PHOTOS_COUNT_REGEX.find(doc.text())
            ?.let { match ->
                val value = match.groupValues[1].replace(",", "").toDoubleOrNull()
                val multiplier = when (match.groupValues[2]) {
                    "K" -> 1_000.0
                    "M" -> 1_000_000.0
                    else -> 1.0
                }
                value?.times(multiplier)?.toInt()
            }
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc
                    .selectFirst("meta[property=og:image]")
                    ?.attr("content")?.trim()?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.description = doc
                    .selectFirst("meta[property=og:description]")
                    ?.attr("content")?.trim()?.takeIf { it.isNotBlank() }
                created.author = "@$username"
                created.status = SManga.ONGOING
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val pages = photoCount
                ?.let { ceil(it / PHOTOS_PER_PAGE.toDouble()).toInt() }
                ?.coerceIn(1, MAX_CHAPTER_PAGES) ?: 1
            (1..pages).map { page ->
                SChapter.create().also { chapter ->
                    chapter.url = "/$username/photo?page=$page"
                    chapter.name = if (photoCount != null) {
                        "Photos — halaman $page"
                    } else {
                        "Photos"
                    }
                    chapter.chapter_number = page.toFloat()
                    chapter.date_upload = 0L
                }
            }
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val username = chapter.url.trim('/').substringBefore('/')
        val page = PAGE_REGEX.find(chapter.url)?.groupValues?.get(1)
            ?.toIntOrNull() ?: 1
        val images = if (page <= 1) {
            fetchDocument("$baseUrl/$username/photo")
                .select(".light-gallery-item[data-src]")
                .map { it.attr("data-src").trim() }
                .filter { it.startsWith("http") }
        } else {
            val ajaxHeaders = headers.newBuilder()
                .set("X-Requested-With", "XMLHttpRequest")
                .build()
            val body = fetchBody(
                "$baseUrl/$username?page=$page&type=photos",
                ajaxHeaders,
            )
            BANNER_REGEX.findAll(body)
                .map { "https://image-cdn.hotleak.vip/" +
                    it.groupValues[1].replace("\\/", "/") }
                .toList()
        }.distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka kreator di WebView / open the creator in " +
                    "WebView: $baseUrl/$username/photo",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, "$baseUrl/$username/photo", imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl).substringBefore("?")
        return if (path.startsWith("/")) path else "/$path"
    }

    private suspend fun fetchDocument(url: String): Document =
        Jsoup.parse(fetchBody(url, headers), url)

    private suspend fun fetchBody(url: String, headers: Headers): String = try {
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
        private const val PAGE_SIZE = 28
        private const val PHOTOS_PER_PAGE = 48
        private const val MAX_CHAPTER_PAGES = 200
        private val PHOTOS_COUNT_REGEX =
            Regex("""Photos\s*\(([\d.,]+)([KM]?)\)""")
        private val PAGE_REGEX = Regex("""[?&]page=(\d+)""")
        private val BANNER_REGEX = Regex(""""banner"\s*:\s*"([^"]+)"""")
        private val RESERVED = setOf(
            "hot", "creators", "videos", "photos", "search",
            "onlyfans", "login", "register",
        )
    }
}
