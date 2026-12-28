package eu.kanade.tachiyomi.multisrc.hentaipaw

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
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URLEncoder

/**
 * HentaiPaw (https://hentaipaw.com) dedicated parser, 28 Dec 2026.
 *
 * The all-languages batch pointed the module at the generic
 * engine, which probes Madara/MangaThemesia URLs, so Terbaru
 * showed "no titles parsed", last error HTTP 404 on the probed
 * archive (user screenshot 28 Dec 2026). hentaipaw.com is a
 * Next.js gallery site; markup verified live the same day via
 * impit (skill impit_tls) through the phone proxy (VM egress
 * gets a Cloudflare WAF page):
 *  - Cards: a.group -> /articles/<id>, cover
 *    cdn.imagedeliveries.com/<id>/thumbnails/cover.webp, title in
 *    the card's div[title] (30 cards/page).
 *  - Latest: /?page=N, the homepage "New" section. Page 1 also
 *    carries a 10-card Daily Ranking block above it, which is
 *    skipped so Terbaru stays newest-first.
 *  - Popular: /articles/rank/?t=daily&page=N.
 *  - Search: /articles/search?keyword=<q>&page=N (the site's
 *    own search form).
 *  - Detail: h1, cover.webp, #article-tag-information rows
 *    (Artists/Groups/Parodies/Characters/Tags/Language/
 *    Category, "N/A" when empty), preview thumbnails
 *    thumbnails/<n>.webp.
 *  - Reader: one gallery = one chapter. /viewer?articleId=<id>
 *    &page=1 embeds every page URL
 *    cdn.imagedeliveries.com/<id>/<hash>/<n>.webp in the RSC
 *    payload, in order (30-page gallery verified); the detail
 *    preview thumbnails are the fallback.
 * No desktop UA override: the app/WebView mobile UA stays, so
 * any Cloudflare clearance from WebView remains valid.
 * versionId = 2, host-locked, own icon.
 */
abstract class HentaiPawSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "HentaiPaw"
    override val lang = "all"
    override val baseUrl = "https://hentaipaw.com"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    override suspend fun getPopularManga(page: Int): MangasPage =
        listPage("/articles/rank/?t=daily&page=$page", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listPage("/?page=$page", page, latestOnly = true)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) return getLatestUpdates(page)
        val path = "/articles/search?keyword=" +
            URLEncoder.encode(query.trim(), "UTF-8") + "&page=$page"
        val doc = fetchDocument(baseUrl + path)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException("Tidak ada hasil / no results — $name: $query")
            }
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private suspend fun listPage(
        path: String,
        page: Int,
        latestOnly: Boolean = false,
    ): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = parseList(doc, latestOnly)
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException("Daftar kosong / empty list — $name: $path")
            }
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private fun parseList(
        doc: Document,
        latestOnly: Boolean = false,
    ): List<SManga> {
        // Homepage page 1: Daily Ranking block sits above the
        // "New" section; only take cards inside the New section.
        val root: Element = if (latestOnly) {
            doc.select("h1").firstOrNull {
                it.text().trim().startsWith("New ")
            }?.parent() ?: doc.body()
        } else {
            doc.body()
        }
        return root.select("a.group[href]").mapNotNull { card ->
            val href = card.attr("href")
            if (!ARTICLE_REGEX.matches(href)) return@mapNotNull null
            val title = card.selectFirst("div[title]")?.attr("title")
                ?.trim()?.takeIf { it.isNotBlank() }
                ?: card.selectFirst("img")?.attr("alt")
                    ?.substringBeforeLast(",")?.trim()
                    ?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = href
                manga.thumbnail_url = card.selectFirst("img")
                    ?.attr("src")?.takeIf { it.isNotBlank() }
            }
        }.distinctBy { it.url }
    }

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.select("a[href*=page=]").any { link ->
            PAGE_REGEX.find(link.attr("href"))
                ?.groupValues?.get(1)?.toIntOrNull()
                ?.let { it > page } == true
        }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val title = doc.selectFirst("#article-details h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("h1")?.text()?.trim()
                ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Galeri tidak ditemukan / gallery not found — ${manga.url}")
        val pages = previewThumbs(doc, manga.url).size
            .takeIf { it > 0 }
        val details = if (fetchDetails) {
            val tags = mutableListOf<String>()
            var author: String? = null
            var artist: String? = null
            doc.select("#article-tag-information > div > div")
                .forEach { row ->
                    val label = row.selectFirst("h3")?.text()
                        ?.removeSuffix(":")?.trim()
                    val values = row.select("a div, p").map {
                        it.text().trim()
                    }.filter { it.isNotBlank() && it != "N/A" }
                    when (label) {
                        "Artists" -> artist = values.joinToString()
                            .takeIf { it.isNotBlank() }
                        "Groups" -> author = values.joinToString()
                            .takeIf { it.isNotBlank() }
                        "Parodies", "Characters", "Tags",
                        "Category" -> tags += values
                    }
                }
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc
                    .selectFirst("#article-details img")
                    ?.attr("src")?.takeIf { it.isNotBlank() }
                    ?: manga.thumbnail_url
                created.author = author ?: artist
                created.artist = artist
                created.genre = tags.distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.description = pages?.let { "$it pages" }
                created.status = SManga.COMPLETED
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url
                    chapter.name = if (pages != null) {
                        "Gallery ($pages pages)"
                    } else {
                        "Gallery"
                    }
                    chapter.chapter_number = 1f
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val id = ID_REGEX.find(chapter.url)?.groupValues?.get(1)
            ?: throw IOException("ID galeri tidak ditemukan / no gallery id — ${chapter.url}")
        val viewerUrl = "$baseUrl/viewer?articleId=$id&page=1"
        val html = fetchText(viewerUrl)
        val pageRegex = Regex(
            """https://cdn\.imagedeliveries\.com/$id/[0-9a-f]+/(\d+)\.webp""",
        )
        var images = pageRegex.findAll(html)
            .map { it.groupValues[1].toInt() to it.value }
            .distinctBy { it.first }
            .sortedBy { it.first }
            .map { it.second }
            .toList()
        if (images.isEmpty()) {
            // Fallback: detail preview thumbnails (smaller, but
            // still the gallery pages in order).
            val doc = fetchDocument(baseUrl + chapter.url)
            images = previewThumbs(doc, chapter.url)
        }
        if (images.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, viewerUrl, imageUrl)
        }
    }

    /** Preview thumbnail URLs of this gallery, page order. */
    private fun previewThumbs(doc: Document, mangaUrl: String): List<String> {
        val id = ID_REGEX.find(mangaUrl)?.groupValues?.get(1)
            ?: return emptyList()
        val thumbRegex = Regex(
            """https://cdn\.imagedeliveries\.com/$id/thumbnails/(\d+)\.webp""",
        )
        return doc.select("img[src]").mapNotNull { img ->
            val src = img.attr("src")
            thumbRegex.matchEntire(src)?.let {
                it.groupValues[1].toInt() to src
            }
        }.distinctBy { it.first }
            .sortedBy { it.first }
            .map { it.second }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document =
        Jsoup.parse(fetchText(url), url)

    private suspend fun fetchText(url: String): String = try {
        client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private val ARTICLE_REGEX = Regex("""/articles/\d+""")
        private val ID_REGEX = Regex("""/articles/(\d+)""")
        private val PAGE_REGEX = Regex("""[?&]page=(\d+)""")
    }
}
