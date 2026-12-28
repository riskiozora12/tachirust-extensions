package eu.kanade.tachiyomi.multisrc.jjcos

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
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * JJCOS (https://jjcos.com) dedicated parser, 28 Dec 2026.
 *
 * User screenshot: Terbaru "no titles parsed", last error
 * HTTP 404 on the probed series archive. JJCOS is a static
 * Gridea photo-album blog, not a manga theme: album cards
 * are article.custom-article (figure.img-box cover,
 * h3.fh5co-article-title, /post/<title>/ links with literal
 * spaces and CJK), which neither the generic engine's card
 * selectors nor its manga/series anchor fallback match, so
 * every probed listing parsed 0 titles. One request per
 * screen here, no probing.
 *
 * Verified live 28 Dec 2026 via impit_tls through the phone
 * proxy (VM egress times out on this host):
 *  - Latest: / + /page/N/, 20 cards per page, pagination
 *    input max=1696 at check time. The site has no
 *    popularity sort, so Popular shows the same listing.
 *  - Search: the site's own search is client-side Fuse over
 *    the Gridea index at /api/ (11.8 MB JSON, posts carry
 *    title/feature/link/dateFormat); search here filters
 *    that same index by title, cached per process, 20 per
 *    page like the site.
 *  - Detail: h1.fh5co-article-title ("<title> - JJCOS"),
 *    a.tag genre links, date breadcrumb, one album = one
 *    chapter. Sampled album: 32 photos.
 *  - Reader: #post-content img (i1.wp.com webp, last photo
 *    of the sampled album verified HTTP 200); the feature
 *    image and prev/next post images live outside
 *    #post-content, so they never leak in.
 * versionId = 2, host-locked, own icon.
 */
abstract class JjcosSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "JJCOS"
    override val lang = "all"
    override val baseUrl = "https://jjcos.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    // The static site has no popularity sort; Popular = Latest.
    override suspend fun getPopularManga(page: Int): MangasPage =
        getLatestUpdates(page)

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val path = if (page > 1) "/page/$page/" else "/"
        val doc = fetchDocument(baseUrl + path)
        val mangas = doc.select("article.custom-article")
            .mapNotNull { card ->
                val link = card.selectFirst(
                    "h3.fh5co-article-title a[href], figure.img-box a[href]",
                ) ?: return@mapNotNull null
                val url = normalizeUrl(link.attr("href"))
                if (!url.startsWith("/post/") || url == "/post/about/") {
                    return@mapNotNull null
                }
                val img = card.selectFirst("figure.img-box img, img")
                val title = link.text().trim()
                    .ifBlank { img?.attr("alt")?.trim().orEmpty() }
                    .takeIf { it.isNotBlank() } ?: return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = url
                    manga.thumbnail_url = img
                        ?.let { it.attr("data-src").ifBlank { it.attr("src") } }
                        ?.takeIf { it.startsWith("http") }
                    manga.genre = card.select("a.tag")
                        .map { it.text().trim().removePrefix("#").trim() }
                        .filter { it.isNotBlank() }
                        .distinct().joinToString()
                        .takeIf { it.isNotBlank() }
                }
            }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Daftar kosong / empty list — $baseUrl$path")
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private fun hasNextPage(doc: Document, page: Int): Boolean {
        val maxPage = doc.selectFirst("input.pagination-input[max]")
            ?.attr("max")?.toIntOrNull()
        if (maxPage != null) return page < maxPage
        return doc.select("a[href*=/page/]").any { link ->
            PAGE_REGEX.find(link.attr("href"))?.groupValues?.get(1)
                ?.toIntOrNull()?.let { it > page } == true
        }
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) return getLatestUpdates(page)
        val terms = query.trim().lowercase(Locale.ROOT)
            .split(Regex("\\s+")).filter { it.isNotBlank() }
        val matches = searchIndex().filter { entry ->
            val title = entry.title.lowercase(Locale.ROOT)
            terms.all { it in title }
        }
        val from = (page - 1) * PAGE_SIZE
        if (from >= matches.size) return MangasPage(emptyList(), false)
        val slice = matches.subList(from, minOf(from + PAGE_SIZE, matches.size))
        return MangasPage(
            slice.map { entry ->
                SManga.create().also { manga ->
                    manga.title = entry.title
                    manga.url = entry.url
                    manga.thumbnail_url = entry.thumbnail
                }
            },
            from + PAGE_SIZE < matches.size,
        )
    }

    private data class IndexEntry(
        val title: String,
        val url: String,
        val thumbnail: String?,
    )

    @Volatile
    private var indexCache: List<IndexEntry>? = null

    private suspend fun searchIndex(): List<IndexEntry> {
        indexCache?.let { return it }
        val body = try {
            client.newCall(GET("$baseUrl/api/", headers)).awaitSuccessRetry()
                .use { it.body.string() }
        } catch (e: Exception) {
            throw IOException(
                "Indeks pencarian gagal dimuat / search index " +
                    "failed to load: ${e.message} — $baseUrl/api/",
                e,
            )
        }
        val entries = INDEX_REGEX.findAll(body).mapNotNull { match ->
            val title = unescapeJson(match.groupValues[1])
            val url = normalizeUrl(unescapeJson(match.groupValues[3]))
            if (title.isBlank() || !url.startsWith("/post/") ||
                url == "/post/about/"
            ) {
                return@mapNotNull null
            }
            IndexEntry(
                title,
                url,
                unescapeJson(match.groupValues[2])
                    .takeIf { it.startsWith("http") },
            )
        }.distinctBy { it.url }.toList()
        if (entries.isEmpty()) {
            throw IOException(
                "Indeks pencarian kosong / empty search index — $baseUrl/api/",
            )
        }
        indexCache = entries
        return entries
    }

    private fun unescapeJson(raw: String): String {
        if ('\\' !in raw) return raw.trim()
        val out = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                when (val next = raw[i + 1]) {
                    'u' -> {
                        val hex = raw.substring(i + 2, minOf(i + 6, raw.length))
                        val code = hex.toIntOrNull(16)
                        if (code != null && hex.length == 4) {
                            out.append(code.toChar())
                            i += 6
                        } else {
                            out.append(next)
                            i += 2
                        }
                    }
                    'n' -> { out.append('\n'); i += 2 }
                    't' -> { out.append('\t'); i += 2 }
                    'r' -> { out.append('\r'); i += 2 }
                    else -> { out.append(next); i += 2 }
                }
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString().trim()
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val title = doc.selectFirst("h1.fh5co-article-title, h1")
            ?.text()?.trim()?.removeSuffix(" - JJCOS")?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Album tidak ditemukan / album not found — ${manga.url}")
        val images = albumImages(doc)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = images.firstOrNull()
                    ?: manga.thumbnail_url
                created.description = doc
                    .selectFirst("meta[name=description]")
                    ?.attr("content")?.trim()?.takeIf { it.isNotBlank() }
                created.genre = doc.select("a.tag")
                    .map { it.text().trim().removePrefix("#").trim() }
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
                    chapter.name = if (images.isNotEmpty()) {
                        "Album (${images.size} photos)"
                    } else {
                        "Album"
                    }
                    chapter.chapter_number = 1f
                    chapter.date_upload = parseDate(doc)
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    private fun parseDate(doc: Document): Long {
        val text = doc.select(".breadcrumb-item").joinToString(" ") { it.text() }
        val date = DATE_REGEX.find(text)?.value ?: return 0L
        return try {
            SimpleDateFormat("yyyy-MM-dd", Locale.US)
                .apply { timeZone = TimeZone.getTimeZone("UTC") }
                .parse(date)?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val images = albumImages(fetchDocument(url))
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
        doc.select("#post-content img")
            .map { it.attr("data-src").ifBlank { it.attr("src") } }
            .filter { it.startsWith("http") }
            .distinct()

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
        private const val PAGE_SIZE = 20
        private val PAGE_REGEX = Regex("""/page/(\d+)""")
        private val DATE_REGEX = Regex("""\d{4}-\d{2}-\d{2}""")
        private val INDEX_REGEX = Regex(
            """"title":"((?:\\.|[^"\\])*)","feature":"((?:\\.|[^"\\])*)","link":"((?:\\.|[^"\\])*)"""",
        )
    }
}
