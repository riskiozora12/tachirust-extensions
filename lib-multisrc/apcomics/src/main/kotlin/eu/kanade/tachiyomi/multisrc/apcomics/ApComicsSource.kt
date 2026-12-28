package eu.kanade.tachiyomi.multisrc.apcomics

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.FormBody
import okhttp3.Headers
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLEncoder

/**
 * AP Comics (https://apcomics.org) dedicated Madara parser,
 * 29 Dec 2026. Upstream Keiyoushi Apcomics is a Madara source.
 *
 * User screenshot 29 Dec 2026: "Sinful Lust" showed 14 chapters that
 * were CHAPTER-1 of many different artists. Cause proven live
 * (impit_tls): the Madara detail page renders no chapter list, only
 * an empty #manga-chapters-holder loaded by AJAX, while the sidebar
 * "latest releases" widget links other series' chapters. The generic
 * engine scanned those widget anchors and returned them as this
 * series' chapters (15 foreign chapter links, 0 own on the detail
 * page). The real list is POST <manga>/ajax/chapters/ (14 own
 * chapters for Sinful Lust, verified live). This parser therefore
 * takes chapters ONLY from that AJAX list and additionally keeps
 * only URLs under the series' own slug, so a widget can never leak
 * in again.
 *
 * Listing: /manga/?m_orderby=views|latest, /manga/page/N/,
 * .page-item-detail cards. Search: /?s=<q>&post_type=wp-manga.
 * Detail: .post-title h1, .summary_image img, .description-summary,
 * .author-content/.artist-content/.genres-content ("Updating" is the
 * site's empty value and is dropped). Reader: .reading-content img
 * (data-src, verified live: 188 pages on Sinful Lust chapter 7).
 * No desktop UA override, so WebView Cloudflare clearance stays valid.
 * versionId = 2, host-locked, own icon.
 */
abstract class ApComicsSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "AP Comics"
    override val lang = "en"
    override val baseUrl = "https://apcomics.org"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing(page, "views")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing(page, "latest")

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val path = if (page > 1) "/page/$page/" else "/"
        val doc = fetchDocument("$baseUrl$path?s=$q&post_type=wp-manga")
        return parseListing(doc, page)
    }

    private suspend fun listing(page: Int, orderBy: String): MangasPage {
        val path = if (page > 1) "/manga/page/$page/" else "/manga/"
        val doc = fetchDocument("$baseUrl$path?m_orderby=$orderBy")
        return parseListing(doc, page)
    }

    private fun parseListing(doc: Document, page: Int): MangasPage {
        val mangas = doc.select(".page-item-detail").mapNotNull { card ->
            val link = card.selectFirst(".post-title a[href], .item-thumb a[href]")
                ?: return@mapNotNull null
            val href = link.absUrl("href").ifBlank { link.attr("href") }
            val title = link.attr("title").trim()
                .ifBlank { card.selectFirst(".post-title a")?.text()?.trim() }
                ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            if (!href.contains("/manga/")) return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = pathOf(href)
                manga.thumbnail_url = card.selectFirst(".item-thumb img")
                    ?.let { img ->
                        img.attr("data-src").trim()
                            .ifBlank { img.attr("src").trim() }
                            .takeIf { it.startsWith("http") }
                    }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Tidak ada judul / no titles — $name")
        }
        val hasNext = doc.selectFirst(
            "link[rel=next], .nav-links a.next, a.next.page-numbers",
        ) != null
        return MangasPage(mangas, hasNext)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val mangaUrl = getMangaUrl(manga)
        val details = if (fetchDetails) {
            val doc = fetchDocument(mangaUrl)
            SManga.create().also { created ->
                created.url = manga.url
                created.title = doc.selectFirst(".post-title h1")?.text()?.trim()
                    ?.takeIf { it.isNotBlank() } ?: manga.title
                created.thumbnail_url = doc.selectFirst(".summary_image img")
                    ?.let { img ->
                        img.attr("data-src").trim()
                            .ifBlank { img.attr("src").trim() }
                            .takeIf { it.startsWith("http") }
                    } ?: manga.thumbnail_url
                created.author = cleanField(doc.selectFirst(".author-content")?.text())
                created.artist = cleanField(doc.selectFirst(".artist-content")?.text())
                created.genre = cleanField(doc.selectFirst(".genres-content")?.text())
                created.description = doc
                    .selectFirst(".description-summary .summary__content")
                    ?.text()?.trim()?.takeIf { it.isNotBlank() }
                created.status = SManga.UNKNOWN
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            fetchChapters(mangaUrl)
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    /** Site's empty metadata value is the literal word "Updating". */
    private fun cleanField(text: String?): String? =
        text?.trim()?.takeIf { it.isNotBlank() && !it.equals("Updating", true) }

    /**
     * Chapters ONLY from POST <manga>/ajax/chapters/, filtered to the
     * series' own slug. Never scan the detail page: its sidebar widget
     * links other series (the 29 Dec 2026 Sinful Lust bug).
     */
    private suspend fun fetchChapters(mangaUrl: String): List<SChapter> {
        val slug = mangaUrl.trimEnd('/').substringAfterLast('/')
        val url = mangaUrl.trimEnd('/') + "/ajax/chapters/"
        val html = fetchHtml(url, FormBody.Builder().build(), referer = mangaUrl)
        val doc = Jsoup.parse(html, baseUrl)
        return doc.select("li.wp-manga-chapter a[href]").mapNotNull { anchor ->
            val href = anchor.absUrl("href").ifBlank { anchor.attr("href") }
            if (!href.contains("/manga/$slug/")) return@mapNotNull null
            val name = anchor.text().replace(WHITESPACE, " ").trim()
            if (name.isBlank()) return@mapNotNull null
            SChapter.create().also { chapter ->
                chapter.url = pathOf(href)
                chapter.name = name
                chapter.chapter_number = CHAPTER_NUMBER.find(name)
                    ?.groupValues?.get(1)?.toFloatOrNull() ?: -1f
                chapter.date_upload = 0L
            }
        }.distinctBy { it.url }
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter)
        val doc = fetchDocument(url)
        val images = doc.select(".reading-content img").mapNotNull { img ->
            img.attr("data-src").trim()
                .ifBlank { img.attr("src").trim() }
                .takeIf { it.startsWith("http") }
        }.distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "buka chapter di WebView / open the chapter in WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun pathOf(href: String): String =
        href.removePrefix(baseUrl).substringBefore('#')
            .let { if (it.startsWith("/")) it else "/$it" }

    private suspend fun fetchDocument(url: String): Document =
        Jsoup.parse(fetchHtml(url, null, referer = "$baseUrl/"), baseUrl)

    private suspend fun fetchHtml(
        url: String,
        body: FormBody?,
        referer: String,
    ): String {
        val requestHeaders = headers.newBuilder()
            .set("Referer", referer)
            .apply {
                if (body != null) set("X-Requested-With", "XMLHttpRequest")
            }
            .build()
        val request = if (body != null) {
            POST(url, requestHeaders, body)
        } else {
            GET(url, requestHeaders)
        }
        val html = client.newCall(request).awaitSuccessRetry()
            .use { it.body.string() }
        if (html.contains("Just a moment") &&
            html.contains("challenge-platform")
        ) {
            throw IOException(
                "Cloudflare meminta verifikasi / verification required — " +
                    "buka dalam WebView / open in WebView: $url",
            )
        }
        return html
    }

    companion object {
        private val WHITESPACE = Regex("\\s+")
        private val CHAPTER_NUMBER = Regex("(?i)chapter\\s*-?\\s*(\\d+(?:\\.\\d+)?)")
    }
}
