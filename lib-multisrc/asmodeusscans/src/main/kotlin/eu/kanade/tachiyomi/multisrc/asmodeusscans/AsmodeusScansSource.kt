package eu.kanade.tachiyomi.multisrc.asmodeusscans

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
 * Asmodeus Scans (https://asmotoon.com) dedicated parser, 29 Dec 2026.
 *
 * The generic engine showed the detail page but 0 chapters (user
 * screenshot 29 Dec 2026): the chapter list is not in the detail
 * HTML, it is loaded by series.js from
 * GET /?_chapters_html=1&series_uid=<uid>&series_slug=<slug>
 * -> {success, chapter_count, rows_html} with a.chapter-row rows
 * (data-ch-label, data-ch-locked, data-ch-date epoch seconds).
 * Verified live 29 Dec 2026 (skill impit_tls): 8 chapters for the
 * screenshot title, chapters 6-8 locked/paid, 1-5 free; reader page
 * images are plain <img src="https://cdn.meowing.org/uploads/...">.
 * Latest: /recently-updated?page=N, article.ru-card (.ru-title a,
 * cover img[data-src]). Popular: homepage .rc-card cards
 * (a.rc-title-link + a.rc-cover img[data-src]), one page.
 * Search: /?_ajax=suggest&q=<q> -> {success, items[{title,url,
 * cover,type,status}]} (the site's own nav search endpoint).
 * Locked chapters are listed but the reader throws an honest
 * locked/paid error instead of empty pages. No desktop UA override.
 */
abstract class AsmodeusScansSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Asmodeus Scans"
    override val lang = "en"
    override val baseUrl = "https://asmotoon.com"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    override suspend fun getPopularManga(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val doc = fetchDoc("$baseUrl/")
        val mangas = doc.select(".rc-card").mapNotNull { card ->
            val link = card.selectFirst("a.rc-title-link") ?: return@mapNotNull null
            val url = link.attr("href").takeIf { it.startsWith("/") }
                ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = link.text().trim()
                manga.url = url
                manga.thumbnail_url = card.selectFirst("a.rc-cover img")
                    ?.attr("data-src")?.takeIf { it.isNotBlank() }
            }
        }.filter { it.title.isNotBlank() }.distinctBy { it.url }
        if (mangas.isEmpty()) {
            throw IOException("Tidak ada judul ditemukan / no titles parsed — $name Populer")
        }
        return MangasPage(mangas, false)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val doc = fetchDoc("$baseUrl/recently-updated?page=$page")
        val mangas = doc.select("article.ru-card").mapNotNull { card ->
            val link = card.selectFirst(".ru-title a") ?: return@mapNotNull null
            val url = link.attr("href").takeIf { it.startsWith("/") }
                ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = link.text().trim()
                manga.url = url
                manga.thumbnail_url = card.selectFirst("a.ru-cover img")
                    ?.attr("data-src")?.takeIf { it.isNotBlank() }
            }
        }.filter { it.title.isNotBlank() }.distinctBy { it.url }
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException("Tidak ada judul ditemukan / no titles parsed — $name Terbaru")
            }
            return MangasPage(emptyList(), false)
        }
        val hasNext = doc.selectFirst("a[href*='recently-updated?page=${page + 1}']") != null
        return MangasPage(mangas, hasNext)
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (page > 1 || query.isBlank()) return MangasPage(emptyList(), false)
        val url = "$baseUrl/?_ajax=suggest&q=" + URLEncoder.encode(query.trim(), "UTF-8")
        val json = fetchJson(url)
        val items = json.optJSONArray("items")
        val mangas = if (items == null) {
            emptyList()
        } else {
            (0 until items.length()).mapNotNull { index ->
                val item = items.optJSONObject(index) ?: return@mapNotNull null
                val title = item.optText("title") ?: return@mapNotNull null
                val itemUrl = item.optText("url")?.takeIf { it.startsWith("/") }
                    ?: return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = itemUrl
                    manga.thumbnail_url = item.optText("cover")
                }
            }.distinctBy { it.url }
        }
        if (mangas.isEmpty()) {
            throw IOException("Tidak ada hasil / no results — $name: $query")
        }
        return MangasPage(mangas, false)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDoc(baseUrl + manga.url)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = doc.selectFirst("h1.l2-title")?.text()?.trim()
                    ?.takeIf { it.isNotBlank() } ?: manga.title
                created.thumbnail_url = doc.selectFirst(".l2-poster img")
                    ?.attr("data-src")?.takeIf { it.isNotBlank() }
                    ?: manga.thumbnail_url
                created.author = doc.selectFirst(".l2-by")?.text()
                    ?.removePrefix("By")?.trim()?.takeIf { it.isNotBlank() }
                val meta = doc.selectFirst(".l2-meta")?.text().orEmpty()
                created.status = when {
                    meta.contains("Ongoing", true) -> SManga.ONGOING
                    meta.contains("Completed", true) -> SManga.COMPLETED
                    else -> SManga.UNKNOWN
                }
                created.description = doc.selectFirst("meta[name=description]")
                    ?.attr("content")?.takeIf { it.isNotBlank() }
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            fetchChapters(doc, manga.url)
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    private suspend fun fetchChapters(doc: Document, mangaUrl: String): List<SChapter> {
        val list = doc.selectFirst("#chapters-list")
            ?: throw IOException("Daftar bab tidak ditemukan / chapter list missing — $mangaUrl")
        val uid = list.attr("data-series-uid")
        val slug = list.attr("data-series-slug")
            .ifBlank { mangaUrl.trim('/') }
        val url = "$baseUrl/?_chapters_html=1&series_uid=" +
            URLEncoder.encode(uid, "UTF-8") + "&series_slug=" +
            URLEncoder.encode(slug, "UTF-8")
        val json = fetchJson(url)
        val rowsHtml = json.optText("rows_html")
            ?: throw IOException("Tidak ada bab yang ditemukan / no chapters — $mangaUrl")
        val rows = Jsoup.parseBodyFragment(rowsHtml, baseUrl)
            .select("a.chapter-row[data-ch-label]")
        val chapters = rows.mapNotNull { row ->
            val chapterUrl = row.attr("data-ch-url")
                .ifBlank { row.attr("href") }
                .takeIf { it.startsWith("/") } ?: return@mapNotNull null
            val label = row.attr("data-ch-label").trim()
                .ifBlank { return@mapNotNull null }
            val locked = row.attr("data-ch-locked") == "1"
            SChapter.create().also { chapter ->
                chapter.url = chapterUrl
                chapter.name = if (locked) "$label 🔒" else label
                chapter.chapter_number = CHAPTER_NUMBER.find(label)
                    ?.groupValues?.get(1)?.toFloatOrNull() ?: -1f
                chapter.date_upload = row.attr("data-ch-date")
                    .toLongOrNull()?.times(1000) ?: 0L
            }
        }.distinctBy { it.url }
        if (chapters.isEmpty()) {
            throw IOException("Tidak ada bab yang ditemukan / no chapters — $mangaUrl")
        }
        return chapters
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDoc(baseUrl + chapter.url)
        val images = doc.select("img[src*='cdn.meowing.org/uploads/']")
            .map { it.attr("src") }
            .filter { it.isNotBlank() }
            .distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — bab terkunci/berbayar " +
                    "atau buka di WebView / locked or paid chapter, open in WebView: " +
                    baseUrl + chapter.url,
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, baseUrl + chapter.url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDoc(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    private suspend fun fetchJson(url: String): JSONObject = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        JSONObject(body)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private val CHAPTER_NUMBER = Regex("""(\d+(?:\.\d+)?)""")
    }
}
