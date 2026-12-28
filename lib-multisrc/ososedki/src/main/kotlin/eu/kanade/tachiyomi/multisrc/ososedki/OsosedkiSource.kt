package eu.kanade.tachiyomi.multisrc.ososedki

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
 * OSOSEDKI (https://ososedki.com) dedicated parser,
 * 28 Dec 2026.
 *
 * User screenshot: album detail opened with the right title
 * and description but showed "0 bab / Tidak ada bab yang
 * ditemukan" and no cover. OSOSEDKI is a photo-album site,
 * not a manga theme: cards are article.gallery-item with
 * a.gallery-link to /photos/<owner>_<id> (h3 title, cover
 * img.gallery-img), and album pages have no chapter links,
 * so the generic engine never created a chapter. One
 * request per screen here, no probing.
 *
 * Verified live 28 Dec 2026 via scrapling_tls through the
 * phone proxy (impit_tls timed out from VM egress):
 *  - Latest: / and /?page=N, 24 cards/page, 2569 pages.
 *  - Popular: /top and /top?page=N, 24 cards/page (the site
 *    renders no pagination links there, but page 2 works).
 *  - Search: /search?q=<query>&page=N, 24 cards/page
 *    ("Danaduhbuffalo" = 21 cards, "cosplay" page 2 = 24).
 *  - Detail: h1 "<title> (N leaked photos) from Onlyfans,
 *    Patreon and Fansly", og:image cover, /model/ author,
 *    /cosplay/ + /fandom/ genre links in .album-info; one
 *    album = one chapter "Album (N photos)".
 *  - Reader: a[data-gallery=album] hrefs are the full-size
 *    /images/a/1280/<owner>/<id>/N.webp images (39 on the
 *    sampled album, last one verified HTTP 200 image/webp),
 *    listed in lexicographic filename order (1, 10, 11, ...)
 *    so they are sorted numerically here. Related-album
 *    cards below carry no data-gallery links, so they never
 *    leak in.
 * versionId = 2, host-locked, own icon.
 */
abstract class OsosedkiSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "OSOSEDKI"
    override val lang = "all"
    override val baseUrl = "https://ososedki.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing(if (page > 1) "/top?page=$page" else "/top", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing(if (page > 1) "/?page=$page" else "/", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) return getLatestUpdates(page)
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        return listing(
            "/search?q=$encoded&page=$page",
            page,
            emptyIsError = false,
        )
    }

    private suspend fun listing(
        path: String,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = doc.select("article.gallery-item").mapNotNull { card ->
            val link = card.selectFirst("a.gallery-link[href]")
                ?: return@mapNotNull null
            val title = card.selectFirst("h3")?.text()?.trim()
                ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(link.attr("href"))
                manga.thumbnail_url = card.selectFirst("img.gallery-img")
                    ?.let { img ->
                        img.attr("data-src")
                            .ifBlank { img.attr("src") }
                    }
                    ?.let { absolutize(it) }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $baseUrl$path")
        }
        return MangasPage(mangas, hasNextPage(doc, page, mangas.size))
    }

    private fun hasNextPage(doc: Document, page: Int, count: Int): Boolean {
        val linked = doc.select("a[href*=\"page=\"]").any { link ->
            PAGE_REGEX.find(link.attr("href"))?.groupValues?.get(1)
                ?.toIntOrNull()?.let { it > page } == true
        }
        // /top renders no pagination links but still paginates,
        // so a full page also counts as having a next page.
        return linked || count >= PAGE_SIZE
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val heading = doc.selectFirst("h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Album tidak ditemukan / album not found — ${manga.url}")
        val photos = PHOTOS_REGEX.find(heading)?.groupValues?.get(1)
        val title = heading
            .replace(HEADING_SUFFIX_REGEX, "")
            .trim()
            .takeIf { it.isNotBlank() } ?: heading
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc
                    .selectFirst("meta[property=og:image]")
                    ?.attr("content")?.let { absolutize(it) }
                    ?: manga.thumbnail_url
                created.author = doc
                    .selectFirst(".album-info a[href^=\"/model/\"]")
                    ?.text()?.trim()?.takeIf { it.isNotBlank() }
                created.description = doc
                    .selectFirst("meta[name=description]")
                    ?.attr("content")?.trim()?.takeIf { it.isNotBlank() }
                created.genre = doc.select(
                    ".album-info a[href^=\"/cosplay/\"], " +
                        ".album-info a[href^=\"/fandom/\"], " +
                        ".album-info a[href^=\"/category/\"]",
                ).map { it.text().trim() }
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
                    chapter.name = if (photos != null) {
                        "Album ($photos photos)"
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
        val url = baseUrl + chapter.url
        val doc = fetchDocument(url)
        // Full-size images; the site lists them in lexicographic
        // filename order (1, 10, 11, ...), so sort numerically.
        val images = doc.select("a[data-gallery=album][href]")
            .mapNotNull { link -> absolutize(link.attr("href")) }
            .distinct()
            .sortedBy { imageUrl ->
                FILE_NUMBER_REGEX.find(imageUrl)?.groupValues?.get(1)
                    ?.toIntOrNull() ?: Int.MAX_VALUE
            }
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka album di WebView / open the album in " +
                    "WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl).substringBefore("?")
        return if (path.startsWith("/")) path else "/$path"
    }

    private fun absolutize(url: String): String? {
        val value = url.trim()
        return when {
            value.startsWith("http") -> value
            value.startsWith("/") -> baseUrl + value
            else -> null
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
        private const val PAGE_SIZE = 24
        private val PHOTOS_REGEX =
            Regex("""\((\d+)\s+leaked photos\)""", RegexOption.IGNORE_CASE)
        private val HEADING_SUFFIX_REGEX =
            Regex("""\s*\(\d+\s+leaked photos\).*$""", RegexOption.IGNORE_CASE)
        private val PAGE_REGEX = Regex("""[?&]page=(\d+)""")
        private val FILE_NUMBER_REGEX = Regex("""/(\d+)\.[a-zA-Z0-9]+(?:\?.*)?$""")
    }
}
