package eu.kanade.tachiyomi.multisrc.comicasura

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
 * Comic Asura (https://comicasura.net) dedicated parser,
 * 29 Dec 2026.
 *
 * The generic engine reported Terbaru empty, last error HTTP 404
 * /series/?page=1 (user screenshot 29 Dec 2026): this site has no
 * WordPress routes. Verified live 29 Dec 2026 via impit_tls:
 *  - Latest: /advanced-search?sort=latest&page=N, Popular:
 *    sort=bookmark, search: name=<q>; main cards are the
 *    div.grid anchors to /manga/<slug> (15/page, cover img alt =
 *    title). The POPULAR sidebar below the grid is excluded by
 *    scoping to the grid.
 *  - Detail: /manga/<slug>, h1.comic-title-content, og:image
 *    cover, genre links /manga-list/<genre>, chapter links
 *    /manga/<slug>/chapter-<n> (413 on Nano Machine, fractional
 *    numbers use chapter-1-1 for 1.1).
 *  - Reader: page imgs on imgs-*.2xstorage.com (101 pages on
 *    Nano Machine chapter 1), /thumb/ covers excluded.
 * No User-Agent override so a WebView clearance cookie stays
 * valid. versionId = 2, host-locked, own icon.
 */
abstract class ComicAsuraSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Comic Asura"
    override val lang = "en"
    override val baseUrl = "https://comicasura.net"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override fun getFilterList(): FilterList = FilterList()

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing("$baseUrl/advanced-search?sort=bookmark&page=$page", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing("$baseUrl/advanced-search?sort=latest&page=$page", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        return listing("$baseUrl/advanced-search?name=$q&page=$page", page)
    }

    private suspend fun listing(url: String, page: Int): MangasPage {
        val doc = fetchDocument(url)
        val mangas = doc.select("div.grid > a[href*=/manga/]")
            .mapNotNull { link ->
                val href = link.attr("href").substringBefore("?")
                val slug = href.substringAfter("/manga/")
                    .substringBefore("/")
                if (slug.isBlank()) return@mapNotNull null
                val img = link.selectFirst("img")
                    ?: return@mapNotNull null
                val title = img.attr("alt").trim()
                if (title.isBlank()) return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = "/manga/$slug"
                    manga.thumbnail_url = img.attr("src")
                        .takeIf { it.startsWith("http") }
                }
            }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Tidak ada hasil / no results — $name")
        }
        val hasNext = doc.html().contains("page=${page + 1}")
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
        val title = doc.selectFirst("h1.comic-title-content")
            ?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("h1")?.text()?.trim()
            ?: throw IOException(
                "Judul tidak ditemukan / title not found — ${manga.url}",
            )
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
                    ?.attr("content")?.trim()
                    ?.takeIf { it.isNotBlank() }
                created.genre = doc.select("a[href*=/manga-list/]")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.status = if (
                    doc.body().text().contains("Completed", true)
                ) {
                    SManga.COMPLETED
                } else {
                    SManga.ONGOING
                }
                created.initialized = true
            }
        } else {
            manga
        }
        val slug = manga.url.substringAfter("/manga/")
            .substringBefore("/")
        val chapterList = if (fetchChapters) {
            doc.select("a[href*=/manga/$slug/chapter-]")
                .mapNotNull { link ->
                    val href = link.attr("href").substringBefore("?")
                    val raw = href.substringAfterLast("/chapter-")
                        .removeSuffix("/")
                    val number = raw.replace("-", ".").toFloatOrNull()
                        ?: return@mapNotNull null
                    SChapter.create().also { chapter ->
                        chapter.url = "/manga/$slug/chapter-$raw"
                        chapter.name = link.attr("title").trim()
                            .takeIf { it.isNotBlank() }
                            ?: "Chapter " + formatNumber(number)
                        chapter.chapter_number = number
                    }
                }.distinctBy { it.url }
                .sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        val images = doc.select("img[src*=2xstorage.com]")
            .map { it.attr("src") }
            .filter { it.startsWith("http") && !it.contains("/thumb/") }
            .distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka chapter di WebView / open the chapter in " +
                    "WebView: $baseUrl${chapter.url}",
            )
        }
        return images.mapIndexed { index, url -> Page(index, "", url) }
    }

    override suspend fun getImageUrl(page: Page): String = page.imageUrl!!

    private fun formatNumber(number: Float): String =
        if (number % 1f == 0f) {
            number.toInt().toString()
        } else {
            number.toString()
        }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        if (body.contains("Just a moment") &&
            !body.contains("/manga/")
        ) {
            throw IOException(
                "Cloudflare meminta verifikasi — buka situs di " +
                    "WebView dulu / open the site in WebView " +
                    "first: $url",
            )
        }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }
}
