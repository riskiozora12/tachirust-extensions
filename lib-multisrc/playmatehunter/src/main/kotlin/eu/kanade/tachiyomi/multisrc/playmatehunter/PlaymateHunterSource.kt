package eu.kanade.tachiyomi.multisrc.playmatehunter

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

/**
 * Playmate Hunter (https://pmatehunter.com) dedicated parser,
 * 28 Dec 2026.
 *
 * User screenshot: Terbaru "no titles parsed". pmatehunter.com
 * is a TGP front page (masonry theme), not a manga theme and
 * not even a full album site: the homepage is 150 div.item
 * cards, every one linking to an elitebabes.com album, and
 * /sort/, /search/, /page/ paths just 302 back home. The
 * generic engine matched none of the cards, so every probed
 * listing parsed 0 titles. One request per screen here, no
 * probing: Latest and Popular are the daily home selection
 * (the site has no other listing), Search filters those card
 * titles, and detail/reader follow the elitebabes album the
 * card points at (manga.url is that album path).
 *
 * Verified live 28 Dec 2026 via impit_tls + phone proxy
 * (VM egress timed out):
 *  - Home: 150 div.item cards, all elitebabes.com albums,
 *    title from img alt ("Model Corrie Yee in Dock Of The
 *    Bay"), cover cdn.pmatehunter.com masonry_400.
 *  - Album detail: h1, meta description, /model/ author,
 *    /tag/ genres, one album = one chapter.
 *  - Reader: a[data-fancybox=images], largest size in
 *    data-srcset (up to 2400w; href is a smaller copy).
 *    Video albums have no fancybox images; the reader then
 *    errors honestly instead of inventing pages.
 * versionId = 2, host-locked, own icon.
 */
abstract class PlaymateHunterSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Playmate Hunter"
    override val lang = "all"
    override val baseUrl = "https://pmatehunter.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getPopularManga(page: Int): MangasPage =
        home(page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        home(page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) return home(page)
        if (page > 1) return MangasPage(emptyList(), false)
        val needle = query.trim().lowercase()
        val mangas = homeCards().filter {
            needle in it.title.lowercase()
        }
        return MangasPage(mangas, false)
    }

    private suspend fun home(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val mangas = homeCards()
        if (mangas.isEmpty()) {
            throw IOException("Daftar kosong / empty list — $baseUrl/")
        }
        return MangasPage(mangas, false)
    }

    private suspend fun homeCards(): List<SManga> {
        val doc = fetchDocument("$baseUrl/")
        return doc.select("div.item > a[href]")
            .mapNotNull { link ->
                val url = albumPath(link.attr("href"))
                    ?: return@mapNotNull null
                val img = link.selectFirst("img")
                val title = img?.attr("alt")?.trim()
                    ?.removePrefix("Model ")?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = url
                    manga.thumbnail_url = img
                        ?.let { it.attr("src").ifBlank { null } }
                        ?.takeIf { it.startsWith("http") }
                }
            }.distinctBy { it.url }
    }

    /** Cards point at elitebabes albums; keep just the path. */
    private fun albumPath(href: String): String? {
        val path = href
            .removePrefix("http://www.elitebabes.com")
            .removePrefix("https://www.elitebabes.com")
            .substringBefore("?")
        if (!path.startsWith("/") || path.trim('/').isBlank() ||
            '/' in path.trim('/')
        ) {
            return null
        }
        return path
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(ALBUM_BASE + manga.url)
        val title = doc.selectFirst("h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Album tidak ditemukan / album not found — ${manga.url}")
        val photos = albumImages(doc).size
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc
                    .selectFirst("a[data-fancybox=images] img")
                    ?.attr("src")?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.description = doc
                    .selectFirst("meta[name=description]")
                    ?.attr("content")?.trim()?.takeIf { it.isNotBlank() }
                created.genre = doc.select("a[href*=/tag/]")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() && !it.startsWith("+") && !it.startsWith("-") }
                    .distinct().joinToString().takeIf { it.isNotBlank() }
                created.author = doc
                    .selectFirst("a[href*=/model/]")?.text()?.trim()
                    ?.takeIf { it.isNotBlank() } ?: manga.author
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
        val url = ALBUM_BASE + chapter.url
        val images = albumImages(fetchDocument(url)).distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found " +
                    "(album video?) — buka album di WebView / open " +
                    "the album in WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    private fun albumImages(doc: Document): List<String> =
        doc.select("a[data-fancybox=images]")
            .mapNotNull { link ->
                largestSrcset(link.attr("data-srcset"))
                    ?: link.attr("href").takeIf { it.startsWith("http") }
            }
            .filter { it.substringBefore("?").endsWith(".jpg") }

    private fun largestSrcset(srcset: String): String? =
        srcset.split(",")
            .mapNotNull { part ->
                val bits = part.trim().split(Regex("\\s+"))
                val url = bits.firstOrNull()
                    ?.takeIf { it.startsWith("http") } ?: return@mapNotNull null
                val width = bits.getOrNull(1)?.removeSuffix("w")
                    ?.toIntOrNull() ?: 0
                url to width
            }
            .maxByOrNull { it.second }?.first

    override fun getMangaUrl(manga: SManga): String = ALBUM_BASE + manga.url
    override fun getChapterUrl(chapter: SChapter): String = ALBUM_BASE + chapter.url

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
        private const val ALBUM_BASE = "https://www.elitebabes.com"
    }
}
