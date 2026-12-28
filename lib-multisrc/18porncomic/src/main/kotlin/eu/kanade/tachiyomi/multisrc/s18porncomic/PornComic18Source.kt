package eu.kanade.tachiyomi.multisrc.s18porncomic

import android.util.Base64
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

/**
 * 18 Porn Comic (https://18porncomic.com) dedicated parser,
 * 29 Dec 2026.
 *
 * User screenshot: Populer every title "New", cover the red
 * NEW placeholder. Homepage cards (.story_item) carry a badge
 * <img alt="New" src="https://18porncomic.com/new.gif"> inside
 * .mg_chapter, and the generic engine took that badge as the
 * title and cover. Here the title is .mg_name a and the cover
 * is .story_images img; the badge is rejected explicitly.
 *
 * Verified live 29 Dec 2026 via impit_tls:
 *  - Popular: /list-manga?order_by=views (20 cards),
 *    Latest: /list-manga?order_by=lastest (site typo),
 *    Search: /list-manga?search=<q>, pagination
 *    /list-manga/<page>?... .
 *  - Detail: /comic/<slug>, .detail_name h1, cover
 *    .detail_avatar img, author/artist/status/genres in
 *    .detail_listInfo, chapters .chapter_box a.chapter_num
 *    with dd-MM-yyyy dates.
 *  - Reader: /comic/<slug>/english carries slides_p_path,
 *    a JS array of base64 page image URLs.
 * versionId = 2, host-locked, own icon.
 */
abstract class PornComic18Source : HttpSource() {
    init { HostLock.verify() }

    override val name = "18 Porn Comic"
    override val lang = "en"
    override val baseUrl = "https://18porncomic.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA so any
    // Cloudflare clearance from WebView stays valid.
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override fun getFilterList(): FilterList = FilterList()

    override suspend fun getPopularManga(page: Int): MangasPage =
        listPage(page, "order_by=views")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listPage(page, "order_by=lastest")

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val q = query.trim()
        return if (q.isBlank()) {
            getPopularManga(page)
        } else {
            listPage(page, "search=" + URLEncoder.encode(q, "UTF-8"))
        }
    }

    private suspend fun listPage(page: Int, params: String): MangasPage {
        val path = if (page > 1) "/list-manga/$page" else "/list-manga"
        val doc = fetchDocument("$baseUrl$path?$params")
        val mangas = parseCards(doc)
        if (mangas.isEmpty() && page == 1) {
            throw IOException(
                "Daftar kosong / empty list — buka situs di " +
                    "WebView dulu / open the site in WebView " +
                    "first: $baseUrl/",
            )
        }
        val hasNext = doc.select("a[href]").any {
            it.attr("href").contains("/list-manga/${page + 1}")
        }
        return MangasPage(mangas, hasNext)
    }

    private fun parseCards(doc: Document): List<SManga> =
        doc.select(".story_item").mapNotNull { card ->
            val titleLink = card.selectFirst(".mg_name a")
                ?: return@mapNotNull null
            val title = titleLink.text().trim()
            // The "New" badge (alt="New", /new.gif) is never a title.
            if (title.isBlank() || title.equals("New", true)) {
                return@mapNotNull null
            }
            val href = titleLink.attr("href")
            val url = href.substringAfter(baseUrl)
                .substringBefore("?").trimEnd('/')
            if (!url.startsWith("/comic/")) return@mapNotNull null
            val cover = card.selectFirst(".story_images img")
                ?.let { it.attr("src").ifBlank { it.attr("data-src") } }
                ?.takeIf { it.isNotBlank() && !it.contains("new.gif") }
                ?.replace("http://", "https://")
            SManga.create().also { manga ->
                manga.title = title
                manga.url = url
                manga.thumbnail_url = cover
            }
        }.distinctBy { it.url }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val title = doc.selectFirst(".detail_name h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() } ?: manga.title
        val info = mutableMapOf<String, String>()
        doc.select(".detail_listInfo .item").forEach { item ->
            val label = item.selectFirst(".info_label")?.text()
                ?.trim()?.lowercase(Locale.US).orEmpty()
            val value = item.selectFirst(".info_value")?.text()?.trim().orEmpty()
            if (label.isNotBlank() && value.isNotBlank()) info[label] = value
        }
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc
                    .selectFirst(".detail_avatar img")
                    ?.attr("src")?.replace("http://", "https://")
                    ?.takeIf { it.isNotBlank() }
                    ?: manga.thumbnail_url
                created.author = info["author"]
                    ?.takeIf { !it.equals("Updating", true) }
                created.artist = info["artist"]
                    ?.takeIf { !it.equals("Updating", true) }
                created.genre = doc
                    .select(".detail_listInfo a[href*=/manga-list/]")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.description = info["other name"]
                    ?.let { "Other name: $it" }
                created.status = when {
                    info["status"]?.contains("On Going", true) == true ->
                        SManga.ONGOING
                    info["status"]?.contains("Complete", true) == true ->
                        SManga.COMPLETED
                    else -> SManga.UNKNOWN
                }
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select(".chapter_box li").mapNotNull { li ->
                val link = li.selectFirst("a.chapter_num")
                    ?: return@mapNotNull null
                val href = link.attr("href")
                val url = href.substringAfter(baseUrl)
                    .substringBefore("?").trimEnd('/')
                if (!url.startsWith("/comic/")) return@mapNotNull null
                SChapter.create().also { chapter ->
                    chapter.url = url
                    chapter.name = link.text().trim()
                        .removePrefix("#").trim()
                        .ifBlank { "Chapter" }
                    chapter.date_upload = li.select(".chapter_info")
                        .firstOrNull()?.text()?.let { parseDate(it) } ?: 0L
                }
            }.distinctBy { it.url }.ifEmpty {
                throw IOException(
                    "Tidak ada chapter / no chapters found — " +
                        "${manga.url}",
                )
            }
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val doc = fetchDocument(url)
        val html = doc.html()
        val encoded = SLIDES_REGEX.find(html)?.groupValues?.get(1)
            ?.let { block ->
                QUOTED_REGEX.findAll(block).map { it.groupValues[1] }.toList()
            }.orEmpty()
        var images = encoded.mapNotNull { entry ->
            try {
                String(Base64.decode(entry, Base64.DEFAULT)).trim()
                    .takeIf { it.startsWith("http") }
            } catch (e: Exception) {
                null
            }
        }.distinct()
        if (images.isEmpty()) {
            images = doc.select(
                "#chapter_boxImages img, .image_story img, img.image-chapter",
            ).map { it.attr("src").ifBlank { it.attr("data-src") } }
                .filter { it.startsWith("http") }
                .distinct()
        }
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka chapter di WebView / open the chapter in " +
                    "WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, url, imageUrl.replace("http://", "https://"))
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun parseDate(text: String): Long = try {
        SimpleDateFormat("dd-MM-yyyy", Locale.US)
            .parse(text.trim())?.time ?: 0L
    } catch (e: Exception) {
        0L
    }

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        if (body.contains("Just a moment...")) {
            throw IOException(
                "Cloudflare meminta verifikasi — buka situs di " +
                    "WebView, selesaikan, lalu coba lagi / " +
                    "Cloudflare check, open the site in WebView " +
                    "first: $baseUrl/",
            )
        }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        if (e.message?.contains("HTTP 429") == true) {
            throw IOException(
                "Situs membatasi permintaan (HTTP 429) — tunggu " +
                    "sebentar lalu coba lagi / rate limited, wait " +
                    "and retry: $url",
                e,
            )
        }
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private val SLIDES_REGEX =
            Regex("""slides_p_path\s*=\s*\[(.*?)]""", RegexOption.DOT_MATCHES_ALL)
        private val QUOTED_REGEX = Regex(""""([^"]+)"""")
    }
}
