package eu.kanade.tachiyomi.multisrc.misskon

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
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * MissKon (https://misskon.com) dedicated parser, 28 Dec 2026.
 *
 * User screenshot: album "[Bimilstory] Hayun Vol.18 Sexy Cop
 * X-File (120 photos + 3 videos)" detail opened with cover and
 * title but "0 bab / Tidak ada bab yang ditemukan". MissKon is
 * a WordPress Sahifa photo-album site, not a manga theme, and
 * an album page has no chapter links, so the generic engine
 * synthesizes no chapter. One request per screen here, no
 * probing.
 *
 * Verified live 28 Dec 2026 via impit_tls through the phone
 * proxy (VM egress times out on this site; scrapling_tls got
 * the homepage 200 from VM egress on retry):
 *  - Latest: / and /page/N/, 20 article.item-list cards
 *    (title h2.post-box-title a -> /<postid>-<slug>/, cover
 *    .post-thumbnail img, lazy data-src with an SVG
 *    placeholder in src), pagination .pagination a.page.
 *  - Popular: /trending/, 20 li.ltp-item (a.ltp-link,
 *    .ltp-title, img.ltp-thumb data-src); single page.
 *  - Search: /?s=<query> (page N: /page/N/?s=<query>), same
 *    item-list cards, title may wrap the query in <em>.
 *  - Detail: h1.post-title, tags .post-tag a, info box
 *    .entry .box (album title/model/items/size), date from
 *    JSON-LD datePublished; one album = one chapter. The
 *    chapter is named plain "Album" because the site only
 *    shows a preview subset online (36 of the 120 photos on
 *    the sampled album); the full album is download-only.
 *  - Reader: GET /wp-json/wp/v2/posts/<id> (id is the leading
 *    number of the slug), content.rendered holds every
 *    preview image (kul.misskon.com .webp, 36 on the sampled
 *    album, last one verified HTTP 206 image/webp) in one
 *    request. Fallback if REST fails: .entry img merged over
 *    the post sub-pages linked from .page-link
 *    a.post-page-numbers (/2/, /3/, ...).
 * versionId = 2, host-locked, own icon.
 */
abstract class MissKonSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "MissKon"
    override val lang = "all"
    override val baseUrl = "https://misskon.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getPopularManga(page: Int): MangasPage {
        // /trending/ is a single ranked page, no pagination.
        if (page > 1) return MangasPage(emptyList(), false)
        return listing("/trending/", page)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing(if (page > 1) "/page/$page/" else "/", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) return getLatestUpdates(page)
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val path = if (page > 1) "/page/$page/?s=$encoded" else "/?s=$encoded"
        return listing(path, page, emptyIsError = false)
    }

    private suspend fun listing(
        path: String,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = (doc.select("article.item-list").mapNotNull { card ->
            val link = card.selectFirst("h2.post-box-title a[href]")
                ?: return@mapNotNull null
            cardManga(link, link.text(), card.selectFirst(".post-thumbnail img"))
        } + doc.select("li.ltp-item").mapNotNull { item ->
            val link = item.selectFirst("a.ltp-link[href]")
                ?: return@mapNotNull null
            cardManga(
                link,
                item.selectFirst(".ltp-title")?.text().orEmpty(),
                item.selectFirst("img.ltp-thumb"),
            )
        }).distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $baseUrl$path")
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private fun cardManga(link: Element, rawTitle: String, img: Element?): SManga? {
        val title = rawTitle.trim().takeIf { it.isNotBlank() } ?: return null
        return SManga.create().also { manga ->
            manga.title = title
            manga.url = normalizeUrl(link.attr("href"))
            manga.thumbnail_url = imageUrl(img)
        }
    }

    /** Lazy cards carry an SVG placeholder in src; real cover is data-src. */
    private fun imageUrl(img: Element?): String? = img?.let {
        listOf(it.attr("data-src"), it.attr("src"))
            .firstOrNull { url -> url.startsWith("http") }
    }

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.select(".pagination a.page[href]").any { link ->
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
        val title = doc.selectFirst("h1.post-title")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Album tidak ditemukan / album not found — ${manga.url}")
        val info = doc.selectFirst(".entry .box")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = manga.thumbnail_url
                    ?: imageUrl(doc.selectFirst(".entry img"))
                created.author = info?.let {
                    MODEL_REGEX.find(it)?.groupValues?.get(1)?.trim()
                }?.takeIf { it.isNotBlank() }
                created.description = info
                created.genre = doc.select(".post-tag a")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }.distinct()
                    .joinToString().takeIf { it.isNotBlank() }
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
                    chapter.date_upload = parseDate(
                        DATE_REGEX.find(doc.html())?.groupValues?.get(1),
                    )
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val images = restImages(chapter.url).ifEmpty { htmlImages(url) }
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka album di WebView / open the album in " +
                    "WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    /** All preview images from WP REST content.rendered, one request. */
    private suspend fun restImages(chapterUrl: String): List<String> {
        val id = POST_ID_REGEX.find(chapterUrl)?.groupValues?.get(1)
            ?: return emptyList()
        val body = try {
            client.newCall(
                GET("$baseUrl/wp-json/wp/v2/posts/$id?_fields=content", headers),
            ).awaitSuccessRetry().use { it.body.string() }
        } catch (e: Exception) {
            return emptyList()
        }
        val rendered = try {
            JSONObject(body).optJSONObject("content")
                ?.optText("rendered").orEmpty()
        } catch (e: Exception) {
            ""
        }
        if (rendered.isBlank()) return emptyList()
        return Jsoup.parse(rendered, baseUrl).select("img")
            .mapNotNull { imageUrl(it) }
            .filter { "logo" !in it }
            .distinct()
    }

    /** Preview images from detail HTML + post sub-pages; REST fallback. */
    private suspend fun htmlImages(url: String): List<String> {
        val doc = fetchDocument(url)
        val images = entryImages(doc).toMutableList()
        val subPages = doc.select(".page-link a.post-page-numbers[href]")
            .mapNotNull { link ->
                val number = link.text().trim().toIntOrNull()
                    ?: return@mapNotNull null
                if (number <= 1) {
                    null
                } else {
                    number to link.absUrl("href")
                        .ifBlank { baseUrl + normalizeUrl(link.attr("href")) }
                }
            }
            .distinctBy { it.first }
            .sortedBy { it.first }
            .take(MAX_SUBPAGES)
        for ((_, subUrl) in subPages) {
            images += entryImages(fetchDocument(subUrl))
        }
        return images.distinct()
    }

    private fun entryImages(doc: Document): List<String> =
        doc.select(".entry img")
            .mapNotNull { imageUrl(it) }
            .filter { "logo" !in it }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl).substringBefore("?")
        return if (path.startsWith("/")) path else "/$path"
    }

    private fun parseDate(text: String?): Long {
        val value = text?.trim()?.takeIf { it.isNotBlank() } ?: return 0L
        return try {
            SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.parse(value)?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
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
        private const val MAX_SUBPAGES = 20
        private val PAGE_REGEX = Regex("""/page/(\d+)/""")
        private val POST_ID_REGEX = Regex("""^/(\d+)-""")
        private val MODEL_REGEX = Regex("""Model:\s*(.+?)\s+Number of items:""")
        private val DATE_REGEX = Regex(""""datePublished":"(\d{4}-\d{2}-\d{2})""")
    }
}
