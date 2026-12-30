package eu.kanade.tachiyomi.multisrc.airibox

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

/**
 * Airibox (https://airibox.top) dedicated parser, 28 Dec 2026.
 *
 * The all-languages batch pointed Airibox at the generic engine,
 * which probes manga-theme archives this site does not have --
 * Terbaru showed "no titles parsed", last error HTTP 404 on the
 * series archive (user screenshot 28 Dec 2026).
 * airibox.top is a plain WordPress photo-album blog
 * (twentytwentyfive): every post is one photo set, there are no
 * chapters and no popularity data.
 *
 * Verified live the same day via impit_tls + curl:
 *  - Cards: li.wp-block-post inside the main query template
 *    ul.wp-block-post-template (the "latest posts" widget reuses
 *    the same card markup under a wp-container-core-post-template
 *    ul and must be excluded, or an empty search returns the four
 *    newest posts as fake results), title/link
 *    .wp-block-post-title a
 *    (root slug /<slug>/), cover = first .entry-content img
 *    (featured_media is always 0, full gallery is embedded in the
 *    listing), 10 posts/page.
 *  - Latest: / then /page/N/ (21 pages, /page/22/ is 404, the last
 *    page has no /page/22/ pagination link). Popular = same newest
 *    list; the site exposes no view counts to rank by.
 *  - Search: /?s=<q>, then /page/N/?s=<q>.
 *  - Detail: h1.wp-block-post-title, .wp-block-post-date
 *    time[datetime] (prev/next post dates also appear on the page,
 *    so the date anchor must point at this post), one post = one
 *    chapter "Album (N photos)".
 *  - Reader: .entry-content img in order (305-740 photos/post,
 *    webp on airibox.top/wp-content/uploads/, HTTP 200 proven).
 * One post = one chapter. versionId = 2, host-locked, own icon.
 */
abstract class AiriboxSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Airibox"
    override val lang = "all"
    override val baseUrl = "https://airibox.top"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: the app default UA must match the WebView UA,
    // or any clearance solved in WebView is rejected for extension
    // requests claiming a different browser.
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    override fun getFilterList(): FilterList = FilterList()

    override suspend fun getPopularManga(page: Int): MangasPage =
        listPage(page, null)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listPage(page, null)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage = listPage(page, query.trim().ifBlank { null })

    private suspend fun listPage(page: Int, query: String?): MangasPage {
        val path = if (page > 1) "/page/$page/" else "/"
        val url = baseUrl + path + if (query != null) {
            "?s=" + URLEncoder.encode(query, "UTF-8")
        } else {
            ""
        }
        val doc = fetchDocument(url)
        val mangas = parseCards(doc)
        if (mangas.isEmpty() && page == 1) {
            throw IOException(
                if (query != null) {
                    "Tidak ada hasil / no results — $name: $query"
                } else {
                    "Daftar kosong / empty list — $name: $url"
                },
            )
        }
        val hasNext = doc.select("a.page-numbers[href]")
            .any { it.attr("href").contains("/page/${page + 1}/") }
        return MangasPage(mangas, hasNext)
    }

    private fun parseCards(doc: Document): List<SManga> {
        val template = doc.select("ul.wp-block-post-template")
            .firstOrNull { "wp-container-core-post-template" !in it.className() }
            ?: return emptyList()
        return template.select("> li.wp-block-post").mapNotNull { card ->
            val link = card.selectFirst(".wp-block-post-title a[href]")
                ?: return@mapNotNull null
            val title = link.text().trim()
            val href = link.attr("href")
            if (title.isBlank() || !href.startsWith(baseUrl)) {
                return@mapNotNull null
            }
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(href)
                manga.thumbnail_url = card
                    .selectFirst(".entry-content img[src]")
                    ?.absUrl("src")?.takeIf { it.startsWith("http") }
            }
        }.distinctBy { it.url }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val images = pageImages(doc)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = doc.selectFirst("h1.wp-block-post-title")
                    ?.text()?.trim()?.ifBlank { null } ?: manga.title
                created.thumbnail_url = images.firstOrNull()
                    ?: manga.thumbnail_url
                created.description = images.size
                    .takeIf { it > 0 }?.let { "$it photos" }
                created.status = SManga.UNKNOWN
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            // The post itself is the single chapter; only offer it
            // when the gallery really has pictures.
            if (images.isEmpty()) {
                emptyList()
            } else {
                listOf(
                    SChapter.create().also { chapter ->
                        chapter.url = manga.url
                        chapter.name = "Album (${images.size} photos)"
                        chapter.chapter_number = 1f
                        chapter.date_upload = parseUploaded(doc, manga.url)
                    },
                )
            }
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        val images = pageImages(doc)
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — ${chapter.url}",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, baseUrl + chapter.url, imageUrl)
        }
    }

    private fun pageImages(doc: Document): List<String> =
        doc.select(".entry-content img[src]")
            .map { it.absUrl("src") }
            .filter { it.startsWith("http") }
            .distinct()

    private fun parseUploaded(doc: Document, mangaUrl: String): Long {
        val datetime = doc.select(".wp-block-post-date a[href] time[datetime]")
            .firstOrNull {
                normalizeUrl(it.parent()?.attr("href").orEmpty()) == mangaUrl
            }
            ?.attr("datetime") ?: return 0L
        return try {
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.ROOT)
                .parse(datetime)?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl).substringBefore("?")
        return if (path.startsWith("/")) path else "/$path"
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        if (body.contains("<title>Just a moment", true)) {
            throw IOException(
                "Cloudflare challenge — buka situs di WebView dulu / " +
                    "open the site in WebView first: $url",
            )
        }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }
}
