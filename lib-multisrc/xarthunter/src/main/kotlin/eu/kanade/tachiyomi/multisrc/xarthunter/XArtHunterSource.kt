package eu.kanade.tachiyomi.multisrc.xarthunter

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
 * XArt Hunter (https://www.xarthunter.com) dedicated
 * parser, 28 Dec 2026.
 *
 * User screenshot: Terbaru "no titles parsed", last error
 * HTTP 404 on /series/?page=1. XArt Hunter is a WordPress
 * photo-album site (masonry theme, same family as Elite
 * Babes), not a manga theme: album cards are
 * ul.list-gallery li figure a[href=/<slug>/] with a title
 * attribute, which neither the generic engine's card
 * selectors nor its manga/series anchor fallback match,
 * so every probed listing parsed 0 titles. One request per
 * screen here, no probing.
 *
 * Verified live 28 Dec 2026 via impit_tls + phone proxy
 * (VM egress times out on this host):
 *  - Latest: /sort/newest/ + /sort/newest/mpage/N/,
 *    20 album cards, mpage links 2-5.
 *  - Popular: /sort/popular/ + /sort/popular/mpage/N/, same.
 *  - Search: /search/post/<query>/ + /mpage/N/.
 *  - Detail: h1 title ("Cyan in X Art set One More Arabian
 *    Night"), meta description, /tag/<slug>/ genre links,
 *    one album = one chapter. Card titles end with
 *    " from X Art", stripped; model prefix from the card
 *    /model/ link when the title does not name her.
 *  - Reader: a[data-fancybox=images] in the static gallery,
 *    largest size in data-srcset (up to 2400w; href is a
 *    smaller 1800w copy), 16 photos on the sampled album;
 *    related albums live in a non-static list-gallery
 *    without fancybox links, so they never leak in.
 * versionId = 2, host-locked, own icon.
 */
abstract class XArtHunterSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "XArt Hunter"
    override val lang = "all"
    override val baseUrl = "https://www.xarthunter.com"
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
                val author = card
                    .selectFirst("a[href*=/model/] span, a[href*=/model/]")
                    ?.text()?.trim()?.takeIf { it.isNotBlank() }
                // Card titles are often just the set name
                // ("One More Arabian Night"); prefix the model
                // when the title does not already name her.
                val rawTitle = link.attr("title").trim()
                    .removeSuffix(" from X Art").trim()
                    .ifBlank { link.selectFirst("img")?.attr("alt")?.trim().orEmpty() }
                    .takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val title = if (author != null &&
                    !rawTitle.contains(author, ignoreCase = true)
                ) {
                    "$author - $rawTitle"
                } else {
                    rawTitle
                }
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = url
                    manga.thumbnail_url = link.selectFirst("img")
                        ?.let { img -> img.attr("data-src").ifBlank { img.attr("src") } }
                        ?.takeIf { it.startsWith("http") }
                    manga.author = author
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
                    .selectFirst("ul.list-gallery.static img")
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
                created.author = doc
                    .selectFirst("a[href*=/model/]")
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
        doc.select("a[data-fancybox=images]")
            .mapNotNull { link ->
                // data-srcset holds the largest copies
                // ("..._2400.jpg 2400w, ..._1800.jpg 1800w");
                // href is a smaller copy, img src a thumbnail.
                val largest = link.attr("data-srcset")
                    .split(",")
                    .mapNotNull { entry ->
                        val parts = entry.trim().split(Regex("\\s+"))
                        val imageUrl = parts.firstOrNull()
                            ?.takeIf { it.startsWith("http") }
                            ?: return@mapNotNull null
                        val width = parts.getOrNull(1)
                            ?.removeSuffix("w")?.toIntOrNull() ?: 0
                        width to imageUrl
                    }
                    .maxByOrNull { it.first }?.second
                largest ?: link.attr("href")
                    .takeIf { it.startsWith("http") }
            }
            .filter { it.substringBefore("?").endsWith(".jpg") }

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
        )
    }
}
