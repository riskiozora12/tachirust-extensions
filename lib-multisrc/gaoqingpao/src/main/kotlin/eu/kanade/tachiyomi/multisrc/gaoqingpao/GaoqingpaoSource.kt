package eu.kanade.tachiyomi.multisrc.gaoqingpao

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

/**
 * Gaoqingpao (https://www.gaoqingpao.com) dedicated parser,
 * 28 Dec 2026.
 *
 * User screenshot: detail opened (cover/title fine) but
 * "0 bab / Tidak ada bab yang ditemukan". Gaoqingpao is a
 * WordPress photo-album site: the detail HTML carries only ONE
 * preview image in .entry-content and no chapter links at all,
 * so the generic engine synthesizes no chapter. The full album
 * lives in the WP REST content.rendered.
 *
 * Verified live 28 Dec 2026 via scrapling_tls (impit_tls gets
 * HTTP 403 from VM egress; the phone/app itself loads fine):
 *  - Latest: / and /page/N, 30 li.item cards (title
 *    .item-title a, cover .item-thumb img, genre
 *    .item-category). No popular endpoint on the site, so
 *    Popular falls back to the same latest listing.
 *  - Search: /?s=<query>&paged=N, same cards, 10 per page.
 *  - Detail: .entry-title, cover .entry-content img, category
 *    link in .entry-info; one album = one chapter, photo count
 *    from the "(123P)"/"123P" suffix in the title when present.
 *  - Reader: GET /wp-json/wp/v2/posts/<id> (id from
 *    /g<id>.html), content.rendered holds every album image as
 *    /images/<dir>/<n>.webp on img.gaoqingpao.com (g100786:
 *    123 images, last one verified HTTP 200 image/webp).
 *    Fallback if REST fails: .entry-content img + JSON-LD
 *    "images" from the detail HTML (preview subset, never 0).
 * versionId = 2, host-locked, own icon.
 */
abstract class GaoqingpaoSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Gaoqingpao"
    override val lang = "all"
    override val baseUrl = "https://www.gaoqingpao.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")

    override suspend fun getPopularManga(page: Int): MangasPage =
        getLatestUpdates(page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing(if (page > 1) "/page/$page/" else "/", LATEST_PAGE_SIZE)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) return getLatestUpdates(page)
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        return listing("/?s=$encoded&paged=$page", SEARCH_PAGE_SIZE)
    }

    private suspend fun listing(path: String, pageSize: Int): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = doc.select("li.item").mapNotNull { card ->
            val link = card.selectFirst(".item-title a[href]")
                ?: card.selectFirst("a.item-thumb[href]")
                ?: return@mapNotNull null
            val title = link.attr("title").trim()
                .ifBlank { card.selectFirst(".item-title")?.text()?.trim() ?: "" }
                .takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(link.attr("href"))
                manga.thumbnail_url = card.selectFirst(".item-thumb img, img")
                    ?.let { img -> img.attr("data-src").ifBlank { img.attr("src") } }
                    ?.takeIf { it.startsWith("http") }
                manga.genre = card.selectFirst(".item-category")?.text()?.trim()
                    ?.takeIf { it.isNotBlank() }
            }
        }.distinctBy { it.url }
        return MangasPage(mangas, mangas.size >= pageSize)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val title = doc.selectFirst(".entry-title")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Album tidak ditemukan / album not found — ${manga.url}")
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc.selectFirst(".entry-content img")
                    ?.let { img -> img.attr("data-src").ifBlank { img.attr("src") } }
                    ?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.description = doc
                    .selectFirst("meta[property=og:description]")
                    ?.attr("content")?.trim()?.takeIf { it.isNotBlank() }
                created.genre = doc.select(".entry-info a[href]")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString()
                    .takeIf { it.isNotBlank() } ?: manga.genre
                created.status = SManga.COMPLETED
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val photos = PHOTOS_REGEX.find(title)?.groupValues?.get(1)
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url
                    chapter.name = if (photos != null) {
                        "Album ($photos photos)"
                    } else {
                        "Album"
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

    /** Full album from WP REST content.rendered. */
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
            .map { img -> img.attr("data-src").ifBlank { img.attr("src") } }
            .map { absolutizeImage(it) }
            .filter { it.startsWith("http") }
            .distinct()
    }

    /** Preview subset from detail HTML; only if REST fails. */
    private suspend fun htmlImages(url: String): List<String> {
        val doc = fetchDocument(url)
        val fromContent = doc.select(".entry-content img")
            .map { img -> img.attr("data-src").ifBlank { img.attr("src") } }
        val fromJsonLd = IMAGE_URL_REGEX.findAll(doc.html())
            .map { it.value }
            .toList()
        return (fromContent + fromJsonLd)
            .map { absolutizeImage(it) }
            .filter { it.startsWith("http") }
            .distinct()
    }

    private fun absolutizeImage(src: String): String = when {
        src.startsWith("http") -> src
        src.startsWith("/images/") -> "https://img.gaoqingpao.com$src"
        src.startsWith("/") -> baseUrl + src
        else -> src
    }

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
        private const val LATEST_PAGE_SIZE = 30
        private const val SEARCH_PAGE_SIZE = 10
        private val POST_ID_REGEX = Regex("""/g(\d+)\.html""")
        private val PHOTOS_REGEX = Regex("""(\d+)\s*P\b""")
        private val IMAGE_URL_REGEX =
            Regex("""https://img\.gaoqingpao\.com/images/[^"'\s\\]+""")
    }
}
