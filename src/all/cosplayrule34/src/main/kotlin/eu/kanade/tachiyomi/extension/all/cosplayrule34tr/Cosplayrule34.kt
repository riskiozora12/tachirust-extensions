package eu.kanade.tachiyomi.extension.all.cosplayrule34tr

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
 * CosplayRule34 (https://cosplayrule34.com) dedicated parser,
 * 28 Dec 2026. The module used the generic engine: Terbaru listed,
 * but detail showed "0 bab" and the next list page toasted
 * "Hasil tidak ditemukan" (user screenshot 28 Dec 2026).
 * Markup verified live the same day via impit (skill impit_tls):
 *  - Cards: .grid-item, cover in style background-image
 *    (https://cosplayrule34.com/images/albums/<...>.webp), title
 *    link a[href=/post/<id>], photo-count badge.
 *  - Latest: /?page=N; Popular: /top?page=N; Search:
 *    /search/<query>?page=N (the site search form rewrites to
 *    that path in JS; /search?search= is a 404).
 *  - Detail: h1 "... - N leaked photos ...", og:image cover,
 *    og:description, /model/<name> author, /cosplay/<name> tag.
 *  - Reader: one post = one chapter. HTML paginates images
 *    2 per ?page=, so pages are synthesized 1..N from the first
 *    image URL (/images/a/<...>/<n>.webp) and the photo count;
 *    verified live for post 104067: 64.webp = 200, 65.webp = 404.
 *    Without a count in the title, ?page= links are followed.
 * No desktop UA override: the app/WebView mobile UA stays, so any
 * Cloudflare clearance from WebView remains valid for requests.
 * versionId = 2, host-locked, own icon.
 */
class Cosplayrule34 : HttpSource() {
    init { HostLock.verify() }

    override val name = "CosplayRule34"
    override val baseUrl = "https://cosplayrule34.com"
    override val lang = "all"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    override suspend fun getPopularManga(page: Int): MangasPage =
        listPage(if (page <= 1) "/top" else "/top?page=$page", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listPage(if (page <= 1) "/" else "/?page=$page", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val q = query.trim()
        if (q.isBlank()) return getLatestUpdates(page)
        val encoded = URLEncoder.encode(q, "UTF-8").replace("+", "%20")
        val path = "/search/$encoded" + if (page > 1) "?page=$page" else ""
        return listPage(path, page)
    }

    private suspend fun listPage(path: String, page: Int): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException("Daftar kosong / empty list — $name: $path")
            }
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private fun parseList(doc: Document): List<SManga> =
        doc.select(".grid-item").mapNotNull { card ->
            val link = card.selectFirst("a[href^=/post/]")
                ?: return@mapNotNull null
            val title = link.text().trim().removeSuffix("…").trim()
                .takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = link.attr("href")
                manga.thumbnail_url = COVER_REGEX
                    .find(card.attr("style"))?.groupValues?.get(1)
            }
        }.distinctBy { it.url }

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.select("a[href]").any { it.attr("href").contains("page=" + (page + 1)) }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val title = doc.selectFirst("h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Post tidak ditemukan / post not found — ${manga.url}")
        val count = photoCount(doc)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url =
                    doc.selectFirst("meta[property=og:image]")
                        ?.attr("content")?.takeIf { it.startsWith("http") }
                        ?: manga.thumbnail_url
                created.author = doc.selectFirst("a[href^=/model/]")
                    ?.text()?.trim()?.takeIf { it.isNotBlank() }
                created.genre = doc.selectFirst("a[href^=/cosplay/]")
                    ?.text()?.trim()?.takeIf { it.isNotBlank() }
                created.description =
                    doc.selectFirst("meta[property=og:description]")
                        ?.attr("content")?.trim()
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
                    chapter.name = if (count != null) {
                        "Album ($count photos)"
                    } else {
                        "Album"
                    }
                    chapter.chapter_number = 1f
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        val first = doc.select("img[src]").firstNotNullOfOrNull { img ->
            img.attr("src").takeIf { IMAGE_REGEX.matches(it) }
        }
        val count = photoCount(doc)
        val images = when {
            first != null && count != null && count > 0 -> {
                val match = IMAGE_REGEX.matchEntire(first)!!
                val prefix = match.groupValues[1]
                val ext = match.groupValues[3]
                (1..count).map { "$prefix$it$ext" }
            }
            else -> collectPagedImages(doc, chapter.url)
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

    // Fallback when the title carries no photo count: the detail
    // HTML shows 2 images per ?page=, follow the next-page links.
    private suspend fun collectPagedImages(
        firstDoc: Document,
        path: String,
    ): List<String> {
        val images = linkedSetOf<String>()
        var doc = firstDoc
        var page = 1
        while (true) {
            doc.select("img[src]").forEach { img ->
                val src = img.attr("src")
                if (IMAGE_REGEX.matches(src)) images += src
            }
            val hasNext = doc.select("a[href]").any {
                it.attr("href").contains("page=" + (page + 1))
            }
            if (!hasNext || page >= MAX_DETAIL_PAGES) break
            page++
            doc = fetchDocument("$baseUrl$path?page=$page")
        }
        return images.toList()
    }

    private fun photoCount(doc: Document): Int? {
        val texts = listOfNotNull(
            doc.selectFirst("h1")?.text(),
            doc.selectFirst("meta[property=og:description]")
                ?.attr("content"),
        )
        return texts.firstNotNullOfOrNull { text ->
            COUNT_REGEX.find(text)?.groupValues?.get(1)?.toIntOrNull()
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private const val MAX_DETAIL_PAGES = 60
        private val COVER_REGEX =
            Regex("""background-image:\s*url\((https?://[^)]+)\)""")
        private val COUNT_REGEX = Regex("""(\d+)\s+(?:leaked\s+)?photos""")
        private val IMAGE_REGEX =
            Regex("""^(https?://\S+/images/\S+/)(\d+)(\.\w+)$""")
    }
}
