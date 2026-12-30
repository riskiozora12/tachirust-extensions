package eu.kanade.tachiyomi.multisrc.buondua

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
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Buon Dua (https://buondua.com) dedicated parser, 28 Dec 2026.
 *
 * The all-languages batch pointed this module at the generic
 * engine, which probes Madara/MangaThemesia/archive URLs; Buon Dua
 * is a Joomla photo-album site, so every probe missed and Terbaru
 * showed "no titles parsed" with last error HTTP 404 on the
 * guessed archive path (user screenshot 28 Dec 2026).
 *
 * Verified live the same day via impit_tls (HTTP 200, no
 * Cloudflare challenge from VM egress):
 *  - Cards: .items-row with .item-thumb img cover and
 *    .page-header a title, href /<slug>-<id> (20 cards/page).
 *  - Latest: /?start=(page-1)*20, Popular: /hot?start=...,
 *    Search: /?search=<q>&start=...; a.pagination-next carries
 *    the next start= offset (javascript:; when disabled).
 *  - Detail: og:title/og:image, .article-tags a.tag genres,
 *    .article-info date "HH:mm dd-MM-yyyy", title carries the
 *    photo count "(272 photos + 2 videos)" and the page title
 *    "( Page 1 / 14 )". Related .items-row cards also appear on
 *    the detail page and must not be read as chapters/pages.
 *  - Reader: .article-fulltext img, ~20 per sub-page, split over
 *    ?page=1..N. One album = one chapter, videos are not pages.
 * versionId = 2, host-locked, own icon. No User-Agent override:
 * the app/WebView UA stays, so any future clearance still matches.
 */
open class BuonDuaSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Buon Dua"
    override val baseUrl = "https://buondua.com"
    override val lang = "all"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    override fun getFilterList(): FilterList = FilterList()

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing("$baseUrl/hot?start=${(page - 1) * PAGE_SIZE}")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing("$baseUrl/?start=${(page - 1) * PAGE_SIZE}")

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) return getPopularManga(page)
        val url = "$baseUrl/".toHttpUrl().newBuilder()
            .addQueryParameter("search", query.trim())
            .addQueryParameter("start", ((page - 1) * PAGE_SIZE).toString())
            .build().toString()
        return listing(url, emptyIsError = false)
    }

    private suspend fun listing(
        url: String,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val doc = fetchDocument(url)
        val mangas = doc.select(".items-row").mapNotNull { card ->
            val link = card.selectFirst(".page-header a[href]")
                ?: card.selectFirst(".item-thumb a[href]")
                ?: return@mapNotNull null
            val title = link.text().trim()
                .ifBlank {
                    card.selectFirst(".item-thumb img")
                        ?.attr("alt")?.trim().orEmpty()
                }
            if (title.isBlank()) return@mapNotNull null
            val path = normalizeUrl(link.attr("href"))
            if (!ALBUM_REGEX.matches(path)) return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = path
                manga.thumbnail_url = card.selectFirst(".item-thumb img")
                    ?.attr("src")?.takeIf { it.startsWith("http") }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $name: $url")
        }
        val hasNext = doc.select("a.pagination-next[href*=start=]")
            .isNotEmpty()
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
        val rawTitle = doc.selectFirst("meta[property=og:title]")
            ?.attr("content")?.trim().orEmpty()
        val title = rawTitle.replace(PAGE_SUFFIX_REGEX, "").trim()
            .ifBlank { manga.title }
        val photoCount = PHOTO_COUNT_REGEX.find(title)
            ?.groupValues?.get(1)?.toIntOrNull()
        val details = if (fetchDetails) {
            val genres = doc.select(".article-tags a.tag")
                .map { it.text().trim() }
                .filter { it.isNotBlank() }
                .distinct()
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc
                    .selectFirst("meta[property=og:image]")
                    ?.attr("content")?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.genre = genres.joinToString()
                    .takeIf { it.isNotBlank() }
                created.description = photoCount?.let { "$it photos" }
                created.status = SManga.UNKNOWN
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            // The album itself is the single chapter; only offer it
            // when the article body really has pictures.
            if (pageImages(doc).isEmpty()) {
                emptyList()
            } else {
                listOf(
                    SChapter.create().also { chapter ->
                        chapter.url = manga.url
                        chapter.name = if (photoCount != null) {
                            "Album ($photoCount photos)"
                        } else {
                            "Album"
                        }
                        chapter.chapter_number = 1f
                        chapter.date_upload = parseDate(doc)
                    },
                )
            }
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val first = fetchDocument(baseUrl + chapter.url)
        val totalPages = docTotalPages(first)
        val images = linkedSetOf<String>()
        images += pageImages(first)
        for (page in 2..totalPages) {
            val doc = fetchDocument(baseUrl + chapter.url + "?page=$page")
            val before = images.size
            images += pageImages(doc)
            if (images.size == before) break
        }
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — ${chapter.url}",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, baseUrl + chapter.url, imageUrl)
        }
    }

    /** Article-body pictures only; related cards are excluded. */
    private fun pageImages(doc: Document): List<String> =
        doc.select(".article-fulltext img[src]")
            .map { it.attr("src") }
            .filter { it.startsWith("http") }
            .distinct()

    private fun docTotalPages(doc: Document): Int {
        val fromTitle = TOTAL_PAGES_REGEX
            .find(doc.title())?.groupValues?.get(1)?.toIntOrNull()
        val fromLinks = doc.select("a.pagination-link[href*=?page=]")
            .mapNotNull {
                PAGE_PARAM_REGEX.find(it.attr("href"))
                    ?.groupValues?.get(1)?.toIntOrNull()
            }.maxOrNull()
        return (fromTitle ?: fromLinks ?: 1).coerceIn(1, MAX_ALBUM_PAGES)
    }

    private fun parseDate(doc: Document): Long {
        val text = doc.selectFirst(".article-info")?.text() ?: return 0L
        val match = DATE_REGEX.find(text)?.value ?: return 0L
        return try {
            SimpleDateFormat("HH:mm dd-MM-yyyy", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("Asia/Ho_Chi_Minh")
            }.parse(match)?.time ?: 0L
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

    companion object {
        private const val PAGE_SIZE = 20
        private const val MAX_ALBUM_PAGES = 100
        private val ALBUM_REGEX = Regex("""/[^/]+-\d+$""")
        private val PHOTO_COUNT_REGEX = Regex("""\((\d+)\s+photos""")
        private val PAGE_SUFFIX_REGEX =
            Regex("""\s*-\s*\(\s*Page\s+\d+\s*/\s*\d+\s*\)\s*$""")
        private val TOTAL_PAGES_REGEX =
            Regex("""\(\s*Page\s+\d+\s*/\s*(\d+)\s*\)""")
        private val PAGE_PARAM_REGEX = Regex("""[?&]page=(\d+)""")
        private val DATE_REGEX = Regex("""\d{2}:\d{2}\s+\d{2}-\d{2}-\d{4}""")
    }
}
