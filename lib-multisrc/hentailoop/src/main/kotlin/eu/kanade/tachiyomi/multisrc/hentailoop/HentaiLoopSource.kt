package eu.kanade.tachiyomi.multisrc.hentailoop

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.multisrc.hostlock.optText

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
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.parser.Parser
import java.io.IOException

/**
 * HentaiLoop (https://hentailoop.com) dedicated parser,
 * 28 Dec 2026.
 *
 * User screenshot: detail loaded (title, cover, terms) but
 * "0 bab / Tidak ada bab yang ditemukan". HentaiLoop is a
 * custom WordPress gallery theme, not Madara/MangaThemesia:
 * one gallery = one chapter, and the generic engine's
 * chapter selectors do not match its read/p/N/ reader
 * links. One request per screen here, no probing.
 *
 * Verified live 28 Dec 2026 via impit_tls:
 *  - Latest: / + /page/N/, 20 div.manga-card cards
 *    (a[href=/manga/<slug>/], h2.title, cover img),
 *    pagination up to page 2336.
 *  - Popular: the homepage "The Best" widget,
 *    10 div.best-card cards, no pagination.
 *  - Search: POST /wp-admin/admin-ajax.php
 *    action=nativeSearch&subAction=search&query=<q>
 *    (the ?s= page renders no server-side results;
 *    REST posts is empty). JSON data.posts[]
 *    {title, thumb, link}; no pagination parameter.
 *  - Detail: h1, .manga-thumb cover
 *    (.../<slug>-page-1-400x600.jpg), .manga-term-name /
 *    .manga-term-content rows (Artists/Genres/Languages/
 *    Characters/Parodies/Tags), .counter "Pages: N",
 *    .status "Status: Completed". Only the first 10
 *    page thumbnails are in the HTML.
 *  - Reader: read/p/N/ pages hold one full image
 *    iN.hentailoop.com/<yyyy>/<mm>/<slug>-page-N.jpg;
 *    synthesized from the cover pattern + Pages count
 *    (page 30/30 and 41/41 verified HTTP 200, 42 = 404).
 * versionId = 2, host-locked, own icon.
 */
abstract class HentaiLoopSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "HentaiLoop"
    override val lang = "all"
    override val baseUrl = "https://hentailoop.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val path = if (page > 1) "/page/$page/" else "/"
        val doc = fetchDocument(baseUrl + path)
        val mangas = parseCards(doc, "div.manga-card")
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Daftar kosong / empty list — $baseUrl$path")
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    override suspend fun getPopularManga(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val doc = fetchDocument("$baseUrl/")
        val mangas = parseCards(doc, "div.best-card")
        if (mangas.isEmpty()) {
            throw IOException("Daftar kosong / empty list — $baseUrl/")
        }
        return MangasPage(mangas, false)
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) return getLatestUpdates(page)
        if (page > 1) return MangasPage(emptyList(), false)
        val body = FormBody.Builder()
            .add("action", "nativeSearch")
            .add("subAction", "search")
            .add("query", query.trim())
            .build()
        val text = fetchText("$baseUrl/wp-admin/admin-ajax.php", body)
        val posts = try {
            JSONObject(text).optJSONObject("data")
                ?.optJSONArray("posts")
        } catch (e: Exception) {
            null
        } ?: throw IOException(
            "Pencarian gagal / search failed — $baseUrl",
        )
        val mangas = (0 until posts.length()).mapNotNull { i ->
            val post = posts.optJSONObject(i) ?: return@mapNotNull null
            val link = post.optText("link").orEmpty()
            val title = Parser.unescapeEntities(
                post.optText("title").orEmpty(), false,
            ).trim()
            if (link.isBlank() || title.isBlank()) {
                return@mapNotNull null
            }
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(link)
                manga.thumbnail_url = post.optText("thumb").orEmpty()
                    .takeIf { it.startsWith("http") }
            }
        }.distinctBy { it.url }
        return MangasPage(mangas, false)
    }

    private fun parseCards(doc: Document, selector: String): List<SManga> =
        doc.select(selector).mapNotNull { card ->
            val link = card.selectFirst("a[href*=/manga/]")
                ?: return@mapNotNull null
            val url = normalizeUrl(link.attr("href"))
            if (!url.startsWith("/manga/")) return@mapNotNull null
            val title = card.selectFirst("h2.title, .best-title")
                ?.text()?.trim()
                ?.ifBlank {
                    link.selectFirst("img")?.attr("alt")
                        ?.removeSuffix(" page 1")?.trim()
                }
                ?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = url
                manga.thumbnail_url = card.selectFirst("img")
                    ?.let { img ->
                        img.attr("data-src").ifBlank { img.attr("src") }
                    }
                    ?.takeIf { it.startsWith("http") }
            }
        }.distinctBy { it.url }

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.select("a.page-numbers[href]").any { link ->
            PAGE_REGEX.find(link.attr("href"))?.groupValues?.get(1)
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
            ?: throw IOException(
                "Galeri tidak ditemukan / gallery not found — ${manga.url}",
            )
        val pages = pageCount(doc)
        val details = if (fetchDetails) {
            val terms = termRows(doc)
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = coverUrl(doc)
                    ?: manga.thumbnail_url
                created.author = terms["Artists"]
                    ?.joinToString()?.takeIf { it.isNotBlank() }
                created.genre = listOfNotNull(
                    terms["Genres"], terms["Tags"],
                ).flatten().distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.description = doc
                    .selectFirst("meta[property=og:description]")
                    ?.attr("content")?.trim()
                    ?.takeIf { it.isNotBlank() }
                created.status = if (
                    doc.selectFirst(".pre-meta .status")?.text()
                        ?.contains("Completed", ignoreCase = true) == true
                ) {
                    SManga.COMPLETED
                } else {
                    SManga.UNKNOWN
                }
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url
                    chapter.name = if (pages > 0) {
                        "Gallery ($pages pages)"
                    } else {
                        "Gallery"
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
        val doc = fetchDocument(url)
        val cover = coverUrl(doc)
        val match = cover?.let { PAGE_IMAGE_REGEX.find(it) }
        val count = pageCount(doc)
        if (match == null || count <= 0) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka galeri di WebView / open the gallery in " +
                    "WebView: $url",
            )
        }
        val (prefix, _, extension) = match.destructured
        return (1..count).map { page ->
            Page(page - 1, url, "$prefix-page-$page.$extension")
        }
    }

    private fun coverUrl(doc: Document): String? =
        doc.selectFirst(".manga-thumb img")
            ?.let { img -> img.attr("data-src").ifBlank { img.attr("src") } }
            ?.takeIf { it.startsWith("http") }

    private fun pageCount(doc: Document): Int =
        doc.selectFirst(".pre-meta .counter")?.text()
            ?.let { PAGES_REGEX.find(it)?.groupValues?.get(1)?.toIntOrNull() }
            ?: 0

    private fun termRows(doc: Document): Map<String, List<String>> {
        val rows = mutableMapOf<String, List<String>>()
        for (nameEl in doc.select(".manga-term-name")) {
            val name = nameEl.text().trim()
            val content = nameEl.nextElementSibling() ?: continue
            if (!content.hasClass("manga-term-content")) continue
            val values = content.select("a").map { it.text().trim() }
                .filter { it.isNotBlank() }
            if (name.isNotBlank() && values.isNotEmpty()) {
                rows[name] = values
            }
        }
        return rows
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url

    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url.trimEnd('/') + "/read/p/1/"

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl).substringBefore("?")
        return if (path.startsWith("/")) path else "/$path"
    }

    private suspend fun fetchDocument(url: String): Document =
        Jsoup.parse(fetchText(url), url)

    private suspend fun fetchText(
        url: String,
        body: FormBody? = null,
    ): String = try {
        val request = if (body == null) {
            GET(url, headers)
        } else {
            POST(url, headers, body)
        }
        client.newCall(request).awaitSuccessRetry()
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
        private val PAGE_REGEX = Regex("""/page/(\d+)/""")
        private val PAGES_REGEX = Regex("""Pages:\s*(\d+)""")
        // .../<slug>-page-1-400x600.jpg -> prefix, page, extension
        private val PAGE_IMAGE_REGEX =
            Regex("""^(.*)-page-(\d+)(?:-\d+x\d+)?\.(\w+)$""")
    }
}
