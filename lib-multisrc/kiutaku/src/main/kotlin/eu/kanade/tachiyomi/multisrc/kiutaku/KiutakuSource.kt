package eu.kanade.tachiyomi.multisrc.kiutaku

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
import java.util.TimeZone

/**
 * Kiutaku (https://kiutaku.com) dedicated parser, 28 Dec 2026.
 *
 * User screenshot: Terbaru "no titles parsed", last error
 * HTTP 404 on the probed series archive. Kiutaku is a Joomla
 * cosplay-album site (xiuren template), not a manga theme:
 * album cards are .items-row blocks linking to /<id>, which
 * neither the generic engine's card selectors nor its
 * manga/series anchor fallback match, so every probed
 * listing parsed 0 titles. One request per screen here,
 * no probing.
 *
 * Verified live 28 Dec 2026 via impit_tls (phone proxy;
 * VM egress timed out):
 *  - Latest: / + /?start=N, 20 cards/page, Next start=20.
 *  - Popular: /hot + /hot?start=N, same cards.
 *  - Search: /?search=<query> (+ &start=N), same cards.
 *  - Card: a.item-link href=/<id>, cover img (alt = title),
 *    title in .item-content h2 a.item-link, tags /tag/<id>.
 *  - Detail: .article h1, date + description in
 *    .article-info, genres .article-tags a.tag, one album
 *    = one chapter. Related .items-row cards sit below the
 *    article and never leak into the reader.
 *  - Reader: .article-fulltext img, 20 photos per page,
 *    album paginated ?page=2..N through
 *    nav.pagination a.pagination-link (sampled album:
 *    4 pages, 63 photos, last page verified).
 * versionId = 2, host-locked, own icon.
 */
abstract class KiutakuSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Kiutaku"
    override val lang = "all"
    override val baseUrl = "https://kiutaku.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing(startPath("/hot", page), page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing(startPath("/", page), page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) return getLatestUpdates(page)
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            .replace("+", "%20")
        val start = (page - 1) * PAGE_SIZE
        val path = if (start > 0) {
            "/?search=$encoded&start=$start"
        } else {
            "/?search=$encoded"
        }
        return listing(path, page, emptyIsError = false)
    }

    private fun startPath(path: String, page: Int): String {
        val start = (page - 1) * PAGE_SIZE
        return if (start > 0) "$path?start=$start" else path
    }

    private suspend fun listing(
        path: String,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = doc.select(".items-row").mapNotNull { card ->
            val link = card.selectFirst(".item-content h2 a.item-link")
                ?: card.selectFirst("a.item-link[href]")
                ?: return@mapNotNull null
            val url = normalizeUrl(link.attr("href"))
            // Albums are numeric root ids; drop nav/tag cards.
            if (!ALBUM_REGEX.matches(url)) return@mapNotNull null
            val img = card.selectFirst(".item-thumb img, img")
            val title = link.text().trim()
                .ifBlank { img?.attr("alt")?.trim().orEmpty() }
                .takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = url
                manga.thumbnail_url = img
                    ?.let { it.attr("data-src").ifBlank { it.attr("src") } }
                    ?.takeIf { it.startsWith("http") }
                manga.genre = card.select(".item-tags a.tag")
                    .map { it.text().trim().removePrefix("#") }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString()
                    .takeIf { it.isNotBlank() }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $baseUrl$path")
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private fun hasNextPage(doc: Document, page: Int): Boolean {
        val currentStart = (page - 1) * PAGE_SIZE
        return doc.select("a[href*=start=]").any { link ->
            START_REGEX.find(link.attr("href"))?.groupValues?.get(1)
                ?.toIntOrNull()?.let { it > currentStart } == true
        }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val article = doc.selectFirst(".article")
            ?: throw IOException("Album tidak ditemukan / album not found — ${manga.url}")
        val title = article.selectFirst("h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Album tidak ditemukan / album not found — ${manga.url}")
        val dateUpload = parseDate(article.select(".article-info").text())
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = manga.thumbnail_url
                    ?: article.selectFirst(".article-fulltext img")
                        ?.let { it.attr("data-src").ifBlank { it.attr("src") } }
                        ?.takeIf { it.startsWith("http") }
                created.description = article.select(".article-info")
                    .map { it.text().trim() }
                    .firstOrNull { it.isNotBlank() && DATE_REGEX.find(it) == null }
                created.genre = article.select(".article-tags a.tag")
                    .map { it.text().trim().removePrefix("#") }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.author = title.substringBefore(" – ").trim()
                    .takeIf { it.isNotBlank() && it != title }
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
                    chapter.name = "Album"
                    chapter.chapter_number = 1f
                    chapter.date_upload = dateUpload
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val first = fetchDocument(url)
        val images = albumImages(first).toMutableList()
        val lastPage = first.select("nav.pagination a.pagination-link[href]")
            .mapNotNull {
                PAGE_REGEX.find(it.attr("href"))?.groupValues?.get(1)?.toIntOrNull()
            }
            .maxOrNull() ?: 1
        for (page in 2..minOf(lastPage, MAX_ALBUM_PAGES)) {
            images += albumImages(fetchDocument("$url?page=$page"))
        }
        val distinct = images.distinct()
        if (distinct.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka album di WebView / open the album in " +
                    "WebView: $url",
            )
        }
        return distinct.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    private fun albumImages(doc: Document): List<String> =
        doc.select(".article .article-fulltext img")
            .map { it.attr("data-src").ifBlank { it.attr("src") } }
            .filter { it.startsWith("http") }

    private fun parseDate(text: String): Long {
        val match = DATE_REGEX.find(text) ?: return 0L
        return try {
            SimpleDateFormat("HH:mm dd-MM-yyyy", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.parse(match.value)?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl).substringBefore("?")
            .substringBefore("#")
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
        private const val MAX_ALBUM_PAGES = 60
        private val ALBUM_REGEX = Regex("""/\d+""")
        private val START_REGEX = Regex("""[?&]start=(\d+)""")
        private val PAGE_REGEX = Regex("""[?&]page=(\d+)""")
        private val DATE_REGEX = Regex("""\d{1,2}:\d{2} \d{2}-\d{2}-\d{4}""")
    }
}
