package eu.kanade.tachiyomi.multisrc.projectsuki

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
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Project Suki (https://projectsuki.com) dedicated parser,
 * 28 Dec 2026.
 *
 * User screenshots: Terbaru listed titles (with the "new" badge
 * glued into titles, e.g. "new Logging 10,000 Years...") then
 * "Hasil tidak ditemukan" on scroll, and Chapter 113 reader
 * showed 1/1 (only the credit image). The site is a custom
 * FoOlSlide-like app (/book/<id>, /read/<book>/<chapter>/<page>),
 * not WordPress, so the generic engine's probing found the
 * homepage cards but invented pagination and read one image.
 *
 * Verified live 28 Dec 2026 via impit_tls (phone proxy; VM
 * egress timed out):
 *  - Latest: homepage "Latest Chapters" .item cards (30, title
 *    a[itemprop=title], cover img.thumbnail). No pagination on
 *    the site, so hasNextPage stays false instead of erroring.
 *  - Popular: homepage .trending sidebar (Trending + New
 *    additions, 20, cover + title).
 *  - Search/browse: /search?q=<query>&page=<0-based>, .browse
 *    cards (h4 a title, img.browse cover, 30/page). Empty query
 *    is the alphabetical browse list (/browse itself answers a
 *    site SQL error, verified live).
 *  - Detail: h2[itemprop=title], img.img-thumbnail cover,
 *    .strong label rows (Author/Artist/Status/Genre(s)/
 *    Description), chapter table a[href^=/read/] with group
 *    link and dateCreated title="dd-MM-yyyy".
 *  - Reader: .strip-reader holds only page 1; the rest loads
 *    via POST /callpage {"bookid","chapterid","first":true}
 *    -> {"src":"<img ...>...","chapter_id":...} (Chapter 113:
 *    1 + 25 = 26 pages). One GET + one POST per chapter.
 * versionId = 2, host-locked, own icon.
 */
abstract class ProjectSukiSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Project Suki"
    override val lang = "all"
    override val baseUrl = "https://projectsuki.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getPopularManga(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val doc = fetchDocument("$baseUrl/")
        val mangas = doc.select(".trending").mapNotNull { card ->
            val link = card.selectFirst(".trending-text a[href^=/book/]")
                ?: card.selectFirst("a[href^=/book/]")
                ?: return@mapNotNull null
            val title = link.text().trim()
                .takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(link.attr("href"))
                manga.thumbnail_url = card.selectFirst("img")
                    ?.attr("src")?.let { absolute(it) }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty()) {
            throw IOException("Daftar populer kosong / empty popular list — $name")
        }
        return MangasPage(mangas, false)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val doc = fetchDocument("$baseUrl/")
        val mangas = doc.select(".item").mapNotNull { card ->
            val link = card.selectFirst("a[itemprop=title][href^=/book/]")
                ?: card.selectFirst("p.title a[href^=/book/]")
                ?: return@mapNotNull null
            // Title attribute/text of the link only: the "new"
            // badge span sits before it in p.title.
            val title = link.attr("title").trim()
                .takeIf { it.isNotBlank() }
                ?: link.text().trim().takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(link.attr("href"))
                manga.thumbnail_url = card.selectFirst("img.thumbnail")
                    ?.attr("src")?.let { absolute(it) }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty()) {
            throw IOException("Daftar terbaru kosong / empty latest list — $name")
        }
        // Homepage has no pagination; claiming a next page is
        // what produced "Hasil tidak ditemukan" on scroll.
        return MangasPage(mangas, false)
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        // Site paging is 0-based: page=0 is the first page.
        val url = "$baseUrl/search?q=" +
            URLEncoder.encode(query.trim(), "UTF-8") +
            "&page=" + (page - 1)
        val doc = fetchDocument(url)
        val mangas = doc.select("div.browse").mapNotNull { card ->
            val link = card.selectFirst("h4 a[href^=/book/]")
                ?: return@mapNotNull null
            val title = link.text().trim()
                .takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(link.attr("href"))
                manga.thumbnail_url = card.selectFirst("img.browse")
                    ?.attr("src")?.let { absolute(it) }
            }
        }.distinctBy { it.url }
        val hasNext = doc.select("a[href*=\"page=\"]").any { link ->
            PAGE_REGEX.find(link.attr("href"))?.groupValues?.get(1)
                ?.toIntOrNull()?.let { it > page - 1 } == true
        }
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
        val title = doc.selectFirst("h2[itemprop=title]")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Seri tidak ditemukan / series not found — ${manga.url}")
        val details = if (fetchDetails) {
            val fields = detailFields(doc)
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc.selectFirst("img.img-thumbnail")
                    ?.attr("src")?.let { absolute(it) }
                    ?: manga.thumbnail_url
                created.author = fields["author"]
                created.artist = fields["artist"]
                created.description = fields["description"]
                created.genre = fields["genre(s)"]
                created.status = when (
                    fields["status"]?.lowercase(Locale.ROOT)
                ) {
                    "ongoing" -> SManga.ONGOING
                    "completed", "complete" -> SManga.COMPLETED
                    "hiatus", "on hiatus" -> SManga.ON_HIATUS
                    "cancelled", "canceled", "dropped" -> SManga.CANCELLED
                    else -> SManga.UNKNOWN
                }
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select("tbody a[href^=/read/]").mapNotNull { link ->
                val name = link.ownText().trim()
                    .takeIf { it.isNotBlank() }
                    ?: link.text().trim().takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                val row = link.parents().firstOrNull { it.tagName() == "tr" }
                SChapter.create().also { chapter ->
                    chapter.url = normalizeUrl(link.attr("href"))
                    chapter.name = name
                    chapter.chapter_number = NUMBER_REGEX.find(name)
                        ?.groupValues?.get(1)?.toFloatOrNull() ?: -1f
                    chapter.scanlator = row
                        ?.selectFirst("a[href^=/group/]")?.text()?.trim()
                        ?.takeIf { it.isNotBlank() }
                    chapter.date_upload = parseDate(
                        row?.selectFirst("[itemtype*=dateCreated]")
                            ?.attr("title"),
                    )
                }
            }.distinctBy { it.url }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException(
                "Tidak ada bab ditemukan / no chapters found — ${manga.url}",
            )
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        // /read/<bookId>/<chapterId>/<page>
        val parts = chapter.url.trim('/').split("/")
        val bookId = parts.getOrNull(1)
        val chapterId = parts.getOrNull(2)
        val doc = fetchDocument(baseUrl + chapter.url)
        val first = doc.selectFirst(".strip-reader img")
            ?.attr("src")?.let { absolute(it) }
        val images = mutableListOf<String>()
        if (first != null) images += first
        if (bookId != null && chapterId != null) {
            // Remaining pages come from the site's own strip
            // reader endpoint, exactly as its main.js calls it.
            val body = JSONObject()
                .put("bookid", bookId)
                .put("chapterid", chapterId)
                .put("first", true)
                .toString()
                .toRequestBody(JSON_MEDIA)
            val text = try {
                client.newCall(
                    POST("$baseUrl/callpage", headers, body),
                ).awaitSuccessRetry().use { it.body.string() }
            } catch (e: Exception) {
                throw IOException(
                    "HTTP gagal / request failed: ${e.message} — " +
                        "$baseUrl/callpage",
                    e,
                )
            }
            val src = try {
                JSONObject(text).optText("src")
            } catch (e: Exception) {
                null
            }
            if (!src.isNullOrBlank()) {
                Jsoup.parseBodyFragment(src, baseUrl)
                    .select("img").forEach { img ->
                        absolute(img.attr("src"))?.let { images += it }
                    }
            }
        }
        val pages = images.distinct()
        if (pages.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka chapter di WebView / open the chapter in " +
                    "WebView: $baseUrl${chapter.url}",
            )
        }
        return pages.mapIndexed { index, url -> Page(index, "", url) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    // Detail label rows: .row > .strong "Author:" + sibling value.
    private fun detailFields(doc: Document): Map<String, String> {
        val fields = mutableMapOf<String, String>()
        doc.select(".strong").forEach { label ->
            val key = label.text().trim().removeSuffix(":")
                .lowercase(Locale.ROOT)
            val value = label.nextElementSibling()?.text()?.trim()
                ?.takeIf { it.isNotBlank() } ?: return@forEach
            if (key.isNotBlank() && key !in fields) fields[key] = value
        }
        return fields
    }

    private fun absolute(src: String?): String? {
        val cleaned = src?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return when {
            cleaned.startsWith("http") -> cleaned
            cleaned.startsWith("//") -> "https:$cleaned"
            cleaned.startsWith("/") -> baseUrl + cleaned
            else -> null
        }
    }

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl).substringBefore("?")
        return if (path.startsWith("/")) path else "/$path"
    }

    private fun parseDate(value: String?): Long {
        if (value.isNullOrBlank()) return 0L
        // dateCreated title="28-12-2026"
        return try {
            SimpleDateFormat("dd-MM-yyyy", Locale.ROOT)
                .apply { timeZone = TimeZone.getTimeZone("UTC") }
                .parse(value.trim())?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        if (body.contains("<title>Just a moment", true)) {
            throw IOException(
                "Cloudflare menghalangi — buka $baseUrl di WebView, " +
                    "selesaikan verifikasi, lalu coba lagi / " +
                    "Cloudflare is blocking — open $baseUrl in " +
                    "WebView, solve the check, then retry",
            )
        }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private val NUMBER_REGEX = Regex("""(\d+(?:\.\d+)?)""")
        private val PAGE_REGEX = Regex("""[?&]page=(\d+)""")
        private val JSON_MEDIA = "application/json".toMediaType()
    }
}
