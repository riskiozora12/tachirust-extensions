package eu.kanade.tachiyomi.multisrc.photos18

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

/**
 * Photos18 (https://www.photos18.com) dedicated parser,
 * 28 Dec 2026.
 *
 * User screenshot: detail "[LE] LERB-241" loaded but showed
 * "0 bab / Tidak ada bab yang ditemukan" and the site logo as
 * cover. Photos18 is a Yii photo-gallery site, not a manga
 * theme, so the generic engine found no chapter links on the
 * album page. One request per screen here, no probing.
 *
 * Verified live 28 Dec 2026 via impit_tls (phone proxy; VM
 * egress mostly times out on this host):
 *  - Cards: #videos .card, title .card-body a[href=/v/<id>],
 *    cover img /images/node/<..>.avif, category label.badge.
 *  - Latest: /sort/created?page=N&per-page=100 (100 cards).
 *  - Popular: /sort/views?page=N&per-page=100 (100 cards).
 *  - Search: /q/<query>?page=N (the /?q= form canonicalises
 *    there; 24 cards sampled, unknown keyword = 0 cards).
 *  - Detail: h1.title, breadcrumb /cat/<id> category, one
 *    album = one chapter "Album (N photos)".
 *  - Reader: #content .imgHolder a[data-fancybox=gallery]
 *    href -> img.photos18.com/images/image/<..>.avif, all
 *    49 photos of the sampled album on one page; related
 *    albums are .card outside #content and never leak in.
 *    Images are AVIF-only (jpg variant 404, verified).
 * versionId = 2, host-locked, own icon.
 */
abstract class Photos18Source : HttpSource() {
    init { HostLock.verify() }

    override val name = "Photos18"
    override val lang = "all"
    override val baseUrl = "https://www.photos18.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "zh-TW,zh;q=0.9,en;q=0.8")

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing("/sort/views?page=$page&per-page=100", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing("/sort/created?page=$page&per-page=100", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) return getLatestUpdates(page)
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            .replace("+", "%20")
        return listing("/q/$encoded?page=$page", page, emptyIsError = false)
    }

    private suspend fun listing(
        path: String,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = doc.select("#videos .card")
            .mapNotNull { card ->
                val link = card.selectFirst(".card-body a[href^=/v/]")
                    ?: return@mapNotNull null
                // Some albums genuinely have an empty title on
                // the site (verified /v/ql2dD); keep the card
                // reachable with an id placeholder instead of
                // dropping almost half a search page.
                val title = link.text().trim().ifBlank {
                    "Photos18 " + link.attr("href").substringAfterLast("/")
                }
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = link.attr("href").substringBefore("?")
                    manga.thumbnail_url = card.selectFirst("img")
                        ?.attr("abs:src")?.takeIf { it.startsWith("http") }
                    manga.genre = card.selectFirst("label.badge")
                        ?.text()?.trim()?.takeIf { it.isNotBlank() }
                }
            }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $baseUrl$path")
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.select("a[href*=page=]").any { link ->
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
        // Empty h1 exists on the site too (see listing note);
        // only a page with neither title nor photos is missing.
        val title = doc.selectFirst("h1.title, h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: manga.title.takeIf { it.isNotBlank() }
            ?: ("Photos18 " + manga.url.substringAfterLast("/"))
        val photos = albumImages(doc).size
        if (photos == 0 && doc.selectFirst("h1.title, h1")?.text().isNullOrBlank()) {
            throw IOException("Album tidak ditemukan / album not found — ${manga.url}")
        }
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = albumImages(doc).firstOrNull()
                    ?: manga.thumbnail_url
                created.genre = doc
                    .selectFirst(".breadcrumb-item a[href^=/cat/]")
                    ?.text()?.trim()?.takeIf { it.isNotBlank() }
                    ?: manga.genre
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
                    chapter.name = if (photos > 0) "Album ($photos photos)" else "Album"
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
        doc.select("#content .imgHolder a[data-fancybox][href]")
            .map { it.attr("abs:href") }
            .filter { it.startsWith("http") }
            .distinct()

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        if (body.contains("<title>Just a moment", true)) {
            throw IOException(
                "Cloudflare meminta verifikasi — buka situs di " +
                    "WebView sekali lalu coba lagi / open the site " +
                    "in WebView once, then retry: $url",
            )
        }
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
        private val PAGE_REGEX = Regex("""[?&]page=(\d+)""")
    }
}
