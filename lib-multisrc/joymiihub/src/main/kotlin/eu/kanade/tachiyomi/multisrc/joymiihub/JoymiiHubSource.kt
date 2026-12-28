package eu.kanade.tachiyomi.multisrc.joymiihub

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
 * Joymii Hub (https://www.joymiihub.com) dedicated parser,
 * 28 Dec 2026.
 *
 * User screenshot: Terbaru "no titles parsed", last error
 * HTTP 404 on the probed series archive. Joymii Hub is a
 * WordPress photo-album site (masonry theme, same family
 * as Elite Babes), not a manga theme: album cards are
 * ul.list-gallery li figure a[href=/<slug>/] with a title
 * attribute, which neither the generic engine's card
 * selectors nor its manga/series anchor fallback match,
 * so every probed listing parsed 0 titles. One request per
 * screen here, no probing.
 *
 * Verified live 28 Dec 2026 via impit_tls through the
 * phone proxy (VM egress times out on this host):
 *  - Popular: /sort/popular/ + /sort/popular/mpage/N/,
 *    20 album cards, mpage links 2-5.
 *  - Latest: /sort/newest/ + /sort/newest/mpage/N/, same.
 *  - Search: /search/post/<query>/, 61 cards on the
 *    sampled query, 0 on a nonsense query (no false hits).
 *  - Detail: h1 title, meta description, /model/<slug>/
 *    author, /tag/<slug>/ genre, one album = one chapter.
 *  - Reader: ul.list-gallery.static:not(.slider) a[href]
 *    full-size cdn.joymiihub.com/content/...jpg (15 photos
 *    on the sampled album, first image HTTP 206 range);
 *    the ad/related slider is a static list too, hence
 *    :not(.slider).
 * versionId = 2, host-locked, own icon.
 */
abstract class JoymiiHubSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Joymii Hub"
    override val lang = "all"
    override val baseUrl = "https://www.joymiihub.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing(paged("/sort/popular/", page), page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing(paged("/sort/newest/", page), page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) return getLatestUpdates(page)
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            .replace("+", "%20")
        return listing(paged("/search/post/$encoded/", page), page, emptyIsError = false)
    }

    private fun paged(path: String, page: Int): String =
        if (page > 1) path + "mpage/$page/" else path

    private suspend fun listing(
        path: String,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = doc.select("ul.list-gallery:not(.static) > li figure")
            .mapNotNull { card ->
                val link = card.selectFirst("a[href][title]") ?: return@mapNotNull null
                val url = normalizeUrl(link.attr("href"))
                // Albums are root slugs; drop tag/model/nav cards.
                val slug = url.trim('/')
                if (slug.isBlank() || '/' in slug || slug in RESERVED) {
                    return@mapNotNull null
                }
                val title = link.attr("title").trim()
                    .ifBlank { link.selectFirst("img")?.attr("alt")?.trim().orEmpty() }
                    .takeIf { it.isNotBlank() } ?: return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = url
                    manga.thumbnail_url = link.selectFirst("img")
                        ?.let { img -> img.attr("data-src").ifBlank { img.attr("src") } }
                        ?.takeIf { it.startsWith("http") }
                    manga.author = card
                        .selectFirst("a[href*=/model/] span, a[href*=/model/]")
                        ?.text()?.trim()?.takeIf { it.isNotBlank() }
                }
            }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $baseUrl$path")
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.select("a[href*=mpage/]").any { link ->
            MPAGE_REGEX.find(link.attr("href"))?.groupValues?.get(1)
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
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Album tidak ditemukan / album not found — ${manga.url}")
        val photos = albumImages(doc).size
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc
                    .selectFirst("ul.list-gallery.static:not(.slider) img")
                    ?.let { img -> img.attr("data-src").ifBlank { img.attr("src") } }
                    ?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.description = doc
                    .selectFirst("meta[name=description]")
                    ?.attr("content")?.trim()?.takeIf { it.isNotBlank() }
                created.genre = doc.select("a[href*=/tag/]")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() && !it.startsWith("+") && !it.startsWith("-") }
                    .distinct().joinToString().takeIf { it.isNotBlank() }
                created.author = doc.selectFirst("a[href*=/model/]")
                    ?.text()?.trim()?.takeIf { it.isNotBlank() }
                    ?: manga.author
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
                    chapter.name = if (photos > 0) "Album ($photos photos)" else "Album"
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
        doc.select("ul.list-gallery.static:not(.slider) a[href]")
            .map { it.attr("href") }
            .filter { it.startsWith("http") && it.substringBefore("?").endsWith(".jpg") }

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
        private val MPAGE_REGEX = Regex("""mpage/(\d+)""")
        private val RESERVED = setOf(
            "explore", "search", "sort", "random", "faves", "models",
            "tags", "pinboards", "collections", "watch-later",
            "history", "leaderboard", "community", "erotic-art-channels",
            "privacy-policy", "18usc2257", "contact", "dmca",
            "advertisers", "model", "tag",
        )
    }
}
