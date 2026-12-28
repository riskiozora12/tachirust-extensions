package eu.kanade.tachiyomi.multisrc.dreammanga

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.multisrc.hostlock.optText
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Headers
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Dream-Manga dedicated parser, 29 Dec 2026.
 *
 * User screenshot: Latest titles became dates ("28.12.2026 of"),
 * the detail title carried the chapter ("Contract Admission -
 * Chapter 34") and only 1 chapter showed. The module pointed at
 * the generic engine on https://dream-manga.com, which redirects
 * to https://read.dream-manga.com (DLE engine). Verified live
 * via Alveria + phone proxy (impit_tls from the VM only got the
 * redirect / bot-check page):
 *  - Latest: homepage li.latest cards; .latest__title a is the
 *    clean series title (/109914-contract-admission.html), the
 *    /reader/<id>/<chapter> link next to it carries the date
 *    ("28.12.2026 - Chapter 34") the generic engine took as title.
 *    24 cards live, Contract Admission among them.
 *  - Popular: homepage shelf [data-shelf-panel=popular] a.poster
 *    cards (.poster__title), 8 live. No paginated popular route.
 *  - Search: /search/<query> .readed cards (.readed__title a),
 *    "contract admission" -> 1 result live.
 *  - Detail: h1 clean title, .page__poster img cover,
 *    .page__text description, .page__tags a genres, Author row
 *    in .page__list. Chapters are NOT in the HTML list (only a
 *    3-link SSR nav); the full list is the __DATA__ JSON
 *    (chapters[] id/title/date, 47 live for Contract Admission,
 *    Chapter 34 down to Chapter 1).
 *  - Reader: /reader/<seriesId>/<chapterId> img.reader__item
 *    (src or data-src, signed komacdn URLs). The next chapter's
 *    pages are appended after a .chapter-separator, so parsing
 *    stops there (88 pages live for chapter 1, 28 more after).
 * The site answers plain requests with a JS bot-check redirect
 * (/_c?t=...); on the phone the WebView pass sets the cookie and
 * extension requests reuse it, so no UA override here and a
 * bot-check answer becomes an honest WebView error.
 * versionId = 2, host-locked, own icon.
 */
open class DreamMangaSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Dream-Manga"
    override val baseUrl = "https://read.dream-manga.com"
    override val lang = "en"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    override suspend fun getPopularManga(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val document = fetchDocument("$baseUrl/")
        val mangas = document
            .select("[data-shelf-panel=popular] a.poster")
            .mapNotNull { card ->
                val title = card.selectFirst(".poster__title")?.text()
                    ?.trim()?.ifEmpty { null } ?: return@mapNotNull null
                val path = seriesPath(card.attr("abs:href"))
                    ?: return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = path
                    manga.thumbnail_url = card.selectFirst("img")
                        ?.attr("abs:src")?.ifEmpty { null }
                }
            }.distinctBy { it.url }
        if (mangas.isEmpty()) {
            throw IOException(
                "Tidak ada judul ditemukan / no titles — $baseUrl/",
            )
        }
        return MangasPage(mangas, false)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val document = fetchDocument("$baseUrl/")
        val mangas = document.select("li.latest").mapNotNull { card ->
            val link = card.selectFirst(".latest__title a")
                ?: return@mapNotNull null
            val title = link.text().trim().ifEmpty { null }
                ?: return@mapNotNull null
            val path = seriesPath(link.attr("abs:href"))
                ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = path
                manga.thumbnail_url = card.selectFirst(".latest__img img")
                    ?.attr("abs:src")?.ifEmpty { null }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty()) {
            throw IOException(
                "Tidak ada judul ditemukan / no titles — $baseUrl/",
            )
        }
        return MangasPage(mangas, false)
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            .replace("+", "%20")
        val url = "$baseUrl/search/$encoded"
        val document = fetchDocument(url)
        val mangas = document.select(".readed").mapNotNull { card ->
            val link = card.selectFirst(".readed__title a")
                ?: return@mapNotNull null
            val title = link.text().trim().ifEmpty { null }
                ?: return@mapNotNull null
            val path = seriesPath(link.attr("abs:href"))
                ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = path
                manga.thumbnail_url = card
                    .selectFirst(".readed__img img")?.attr("abs:src")
                    ?.ifEmpty { null }
            }
        }.distinctBy { it.url }
        return MangasPage(mangas, false)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val document = fetchDocument(baseUrl + manga.url)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = document.selectFirst("h1")?.text()?.trim()
                    ?.ifEmpty { null } ?: manga.title
                created.thumbnail_url = document
                    .selectFirst(".page__poster img")?.attr("abs:src")
                    ?.ifEmpty { null } ?: manga.thumbnail_url
                created.author = document.select(".page__list li")
                    .firstOrNull {
                        it.selectFirst("div")?.text()?.trim() == "Author:"
                    }?.ownText()?.trim()?.ifEmpty { null }
                created.artist = created.author
                created.description = document.selectFirst(".page__text")
                    ?.text()?.trim()?.ifEmpty { null }
                created.genre = document.select(".page__tags a")
                    .map { it.text().trim() }
                    .filter { it.isNotEmpty() }
                    .distinct().joinToString().ifEmpty { null }
                created.status = SManga.UNKNOWN
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            parseChapters(document, manga.url)
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    private fun parseChapters(
        document: Document,
        mangaUrl: String,
    ): List<SChapter> {
        val seriesId = SERIES_ID_REGEX.find(mangaUrl)?.groupValues?.get(1)
        val dataJson = document.select("script").firstNotNullOfOrNull { script ->
            val text = script.data()
            val start = text.indexOf("__DATA__ = ")
            if (start < 0) {
                null
            } else {
                text.substring(start + "__DATA__ = ".length)
                    .substringBefore(";</script>").trim()
                    .removeSuffix(";")
            }
        }
        val array = dataJson?.let {
            try {
                JSONObject(it).optJSONArray("chapters")
            } catch (e: Exception) {
                null
            }
        }
        if (array != null && seriesId != null) {
            val chapters = (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index)
                    ?: return@mapNotNull null
                val chapterId = item.optLong("id", 0L)
                if (chapterId <= 0L) return@mapNotNull null
                val name = item.optText("title")?.trim()?.ifEmpty { null }
                    ?: return@mapNotNull null
                SChapter.create().also { chapter ->
                    chapter.url = "/reader/$seriesId/$chapterId"
                    chapter.name = name
                    chapter.chapter_number = CHAPTER_NUMBER_REGEX
                        .find(name)?.groupValues?.get(1)?.toFloatOrNull()
                        ?: -1f
                    chapter.date_upload = parseDate(item.optText("date"))
                }
            }.distinctBy { it.url }
            if (chapters.isNotEmpty()) return chapters
        }
        // Fallback: SSR nav links (first/latest only on this site).
        return document.select(".chapters-ssr a[href*=/reader/]")
            .mapNotNull { link ->
                val path = link.attr("abs:href").removePrefix(baseUrl)
                    .substringBefore('?')
                if (!path.startsWith("/reader/")) return@mapNotNull null
                val name = link.text().trim().ifEmpty { null }
                    ?: return@mapNotNull null
                SChapter.create().also { chapter ->
                    chapter.url = path
                    chapter.name = name
                    chapter.chapter_number = CHAPTER_NUMBER_REGEX
                        .find(name)?.groupValues?.get(1)?.toFloatOrNull()
                        ?: -1f
                }
            }.distinctBy { it.url }
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val document = fetchDocument(url)
        val separator = document.selectFirst(".chapter-separator")
        val images = document.select("img.reader__item")
            .takeWhile { img ->
                separator == null ||
                    img.parents().none { it == separator } &&
                    isBefore(img, separator)
            }
            .mapNotNull { img ->
                img.attr("abs:data-src").ifEmpty { img.attr("abs:src") }
                    .ifEmpty { null }
            }.distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "buka di WebView dulu: $url",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, url, imageUrl)
        }
    }

    private fun isBefore(
        element: org.jsoup.nodes.Element,
        other: org.jsoup.nodes.Element,
    ): Boolean {
        var node: org.jsoup.nodes.Node? = element
        while (node != null) {
            var sibling = node.nextSibling()
            while (sibling != null) {
                if (sibling == other) return true
                sibling = sibling.nextSibling()
            }
            node = node.parent()
        }
        return false
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun seriesPath(href: String): String? {
        val path = href.removePrefix(baseUrl).substringBefore('?')
        return path.takeIf { SERIES_PATH_REGEX.matches(it) }
    }

    private fun parseDate(text: String?): Long {
        if (text.isNullOrBlank()) return 0L
        return try {
            SimpleDateFormat("dd.MM.yyyy", Locale.US)
                .parse(text.trim())?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    private suspend fun fetchDocument(url: String): Document = try {
        val response = client.newCall(GET(url, headers))
            .awaitSuccessRetry()
        val finalUrl = response.request.url.toString()
        val html = response.use { it.body.string() }
        if (finalUrl.contains("/_c?") || html.contains("/_c?t=") &&
            !html.contains("latest__title") &&
            !html.contains("reader__item") &&
            !html.contains("__DATA__")
        ) {
            throw IOException(
                "Situs minta verifikasi / site verification — " +
                    "buka di WebView dulu, lalu coba lagi: $url",
            )
        }
        Jsoup.parse(html, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private val SERIES_PATH_REGEX = """/\d+-[^/]+\.html""".toRegex()
        private val SERIES_ID_REGEX = """/(\d+)-""".toRegex()
        private val CHAPTER_NUMBER_REGEX =
            """(?i)chapter\s*(\d+(?:\.\d+)?)""".toRegex()
    }
}
