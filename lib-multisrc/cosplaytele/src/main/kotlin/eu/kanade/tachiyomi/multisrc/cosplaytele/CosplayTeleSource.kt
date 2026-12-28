package eu.kanade.tachiyomi.multisrc.cosplaytele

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
 * CosplayTele (https://cosplaytele.com) dedicated parser,
 * 28 Dec 2026.
 *
 * User screenshot: Terbaru "no titles parsed", last error HTTP 404
 * on the generic series-archive probe. The engine probes Madara /
 * MangaThemesia / WordPress listing URLs, but this is a WordPress
 * cosplay gallery blog, verified live 28 Dec 2026 via impit_tls:
 *  - Cards: .col.post-item (h5.post-title a + img.wp-post-image),
 *    latest = homepage + /page/N/, 65 unique posts on page 1.
 *  - Popular: /24-hours/ top-view page (55 cards, no pagination).
 *  - Search: /?s=<query> (+/page/N/?s=<query>), same cards.
 *  - Detail: h1.entry-title, categories rel="category tag", info
 *    blockquote (Cosplayer/Character/Appear In/Photos), one post
 *    = one chapter.
 *  - Reader: .entry-content img.attachment-full (73 photos on the
 *    checked post, matching its "73 photos" label; related-post
 *    thumbnails carry other classes and stay out).
 * versionId = 2, host-locked, own icon.
 */
abstract class CosplayTeleSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "CosplayTele"
    override val lang = "all"
    override val baseUrl = "https://cosplaytele.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getPopularManga(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        return listPage("$baseUrl/24-hours/", page, hasNext = false)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listPage(
            if (page == 1) "$baseUrl/" else "$baseUrl/page/$page/",
            page,
        )

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val url = if (page == 1) {
            "$baseUrl/?s=$encoded"
        } else {
            "$baseUrl/page/$page/?s=$encoded"
        }
        return listPage(url, page)
    }

    private suspend fun listPage(
        url: String,
        page: Int,
        hasNext: Boolean? = null,
    ): MangasPage {
        val doc = fetchDocument(url)
        val mangas = doc.select(".col.post-item").mapNotNull { card ->
            val link = card.selectFirst("h5.post-title a[href]")
                ?: return@mapNotNull null
            val title = link.text().trim()
                .takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(link.attr("href"))
                manga.thumbnail_url = absoluteImage(
                    card.selectFirst("img.wp-post-image")?.attr("src")
                        ?: card.selectFirst("img")?.attr("src"),
                )
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1) {
            throw IOException(
                "Daftar kosong / empty list — $name: $url",
            )
        }
        val next = hasNext ?: doc.select("a.page-number[href]").any {
            it.attr("href").contains("/page/${page + 1}/")
        }
        return MangasPage(mangas, next)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) {
            return SMangaUpdate(manga, chapters)
        }
        val doc = fetchDocument(baseUrl + manga.url)
        val title = doc.selectFirst("h1.entry-title")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException(
                "Galeri tidak ditemukan / gallery not found — " +
                    manga.url,
            )
        val photos = pageImages(doc).size
        val details = if (fetchDetails) {
            val info = doc.selectFirst(".entry-content blockquote")
                ?.wholeText()?.lines()
                ?.map { it.trim() }
                ?.filter { it.isNotBlank() }
                ?.filterNot {
                    it.startsWith("File Size") ||
                        it.startsWith("Unzip Password")
                }
            val author = info?.firstOrNull {
                it.startsWith("Cosplayer:")
            }?.removePrefix("Cosplayer:")?.trim()
                ?.takeIf { it.isNotBlank() }
            val genres = doc.select("a[rel=\"category tag\"]")
                .map { it.text().trim() }
                .filter { it.isNotBlank() }
                .distinct()
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = absoluteImage(
                    doc.selectFirst(
                        ".entry-content img.attachment-full",
                    )?.attr("src"),
                ) ?: manga.thumbnail_url
                created.author = author
                created.genre = genres.joinToString()
                    .takeIf { it.isNotBlank() }
                created.description = info?.joinToString("\n")
                    ?.takeIf { it.isNotBlank() }
                created.status = SManga.COMPLETED
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url
                    chapter.name = if (photos > 0) {
                        "Album ($photos photos)"
                    } else {
                        "Album"
                    }
                    chapter.chapter_number = 1f
                    chapter.date_upload = parseDate(
                        doc.selectFirst("time[datetime]")
                            ?.attr("datetime"),
                    )
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        val images = pageImages(doc)
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka di WebView / open in WebView: " +
                    "$baseUrl${chapter.url}",
            )
        }
        return images.mapIndexed { index, image ->
            Page(index, "", image)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private fun pageImages(doc: Document): List<String> =
        doc.select(".entry-content img.attachment-full")
            .mapNotNull { absoluteImage(it.attr("src")) }
            .distinct()

    private fun parseDate(value: String?): Long {
        val text = value?.trim()?.takeIf { it.isNotBlank() }
            ?: return 0L
        return try {
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
                .parse(text)?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    private fun normalizeUrl(href: String): String {
        val path = href.trim().removePrefix(baseUrl)
        return if (path.startsWith("/")) path else "/$path"
    }

    private fun absoluteImage(src: String?): String? {
        val value = src?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return when {
            value.startsWith("//") -> "https:$value"
            value.startsWith("http") -> value
            value.startsWith("/") -> baseUrl + value
            else -> null
        }
    }

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers))
            .awaitSuccessRetry()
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
}
