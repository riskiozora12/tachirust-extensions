package eu.kanade.tachiyomi.multisrc.nakedpics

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
import org.json.JSONArray
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException

/**
 * NakedPics (https://hotnakedwomen.com) dedicated parser,
 * 28 Dec 2026.
 *
 * User screenshots: Terbaru listed category cards
 * (Japanese/Teen/Chinese/Beautiful) and the "Teen Nude Pics"
 * detail had 0 bab. The homepage is a category grid, so the
 * generic engine parsed categories as titles; real galleries
 * live on /recent/ (Latest) and /popular/ (Popular) as
 * .grid-item a[href^=/gals/<slug>-<id>/] cards, 30 per page.
 * Infinite scroll is JSON on the same path:
 * ?cat=<cid>&limit=30&offset=M returns
 * [{g_url, desc, t_url_460, gid}] (cid = recent/popular for
 * those pages, the slug for search). Search is
 * /search/<slug>/ (the POST form 404s; the site JS slugifies
 * and redirects there, spaces become hyphens). Detail: h1
 * title, /models/ author, /tags/ + /channels/ genres, one
 * gallery = one chapter; reader .grid-item.thumb a[href]
 * points at full-size cdni.hotnakedwomen.com/1280/...jpg
 * (20 photos on the sampled gallery, image HTTP 200).
 * Related galleries load via JS into an empty container, so
 * they never leak into the reader. One request per screen,
 * no probing.
 *
 * Verified live 28 Dec 2026 via impit_tls through the phone
 * proxy (VM egress times out on this host).
 * versionId = 2, host-locked, own icon.
 */
abstract class NakedPicsSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "NakedPics"
    override val lang = "all"
    override val baseUrl = "https://hotnakedwomen.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing("/popular/", "popular", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing("/recent/", "recent", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val slug = query.trim().lowercase()
            .replace(Regex("[^a-z0-9]+"), "-").trim('-')
        if (slug.isBlank()) return getLatestUpdates(page)
        return try {
            listing("/search/$slug/", slug, page, emptyIsError = false)
        } catch (e: IOException) {
            // Unknown search slug 404s on the site; that is an
            // honest empty result, not a broken source.
            if (page == 1 && e.message?.contains("HTTP 404") == true) {
                MangasPage(emptyList(), false)
            } else {
                throw e
            }
        }
    }

    private suspend fun listing(
        path: String,
        cid: String,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val mangas = if (page <= 1) {
            parseCards(fetchDocument(baseUrl + path))
        } else {
            val offset = (page - 1) * PAGE_SIZE
            val body = fetchBody(
                "$baseUrl$path?cat=$cid&limit=$PAGE_SIZE&offset=$offset",
            )
            parseJsonCards(body)
        }
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $baseUrl$path")
        }
        return MangasPage(mangas, mangas.size >= PAGE_SIZE)
    }

    private fun parseCards(doc: Document): List<SManga> =
        doc.select(".grid-item a[href^=/gals/]")
            .mapNotNull { link ->
                val url = normalizeUrl(link.attr("href"))
                val img = link.selectFirst("img")
                val title = cleanTitle(
                    link.selectFirst("figcaption")?.text()
                        ?.takeIf { it.isNotBlank() }
                        ?: img?.attr("alt").orEmpty(),
                ).takeIf { it.isNotBlank() } ?: return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = url
                    manga.thumbnail_url = img?.let {
                        it.attr("data-src").ifBlank { it.attr("src") }
                    }?.takeIf { it.startsWith("http") }
                }
            }.distinctBy { it.url }

    private fun parseJsonCards(body: String): List<SManga> {
        val array = try {
            JSONArray(body)
        } catch (e: Exception) {
            throw IOException("Respons daftar tidak dikenal / bad list response", e)
        }
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val url = item.optText("g_url")?.let { normalizeUrl(it) }
                ?: return@mapNotNull null
            if (!url.startsWith("/gals/")) return@mapNotNull null
            val title = cleanTitle(item.optText("desc").orEmpty())
                .takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = url
                manga.thumbnail_url = item.optText("t_url_460")
                    ?: item.optText("t_url")
            }
        }.distinctBy { it.url }
    }

    // Card captions end with the numeric gallery id.
    private fun cleanTitle(raw: String): String =
        raw.trim().replace(Regex("""\s+\d{5,}$"""), "").trim()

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
            ?: throw IOException("Galeri tidak ditemukan / gallery not found — ${manga.url}")
        val photos = albumImages(doc).size
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc
                    .selectFirst(".grid-item.thumb img")
                    ?.let { img -> img.attr("data-src").ifBlank { img.attr("src") } }
                    ?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.description = doc
                    .selectFirst("meta[name=description]")
                    ?.attr("content")?.trim()?.takeIf { it.isNotBlank() }
                created.author = doc.select("a[href^=/models/]")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString().takeIf { it.isNotBlank() }
                created.genre = doc.select("a[href^=/tags/], a[href^=/channels/]")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString().takeIf { it.isNotBlank() }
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
        val images = albumImages(fetchDocument(url)).distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka galeri di WebView / open the gallery in " +
                    "WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    private fun albumImages(doc: Document): List<String> =
        doc.select(".grid-item.thumb a[href]")
            .map { it.attr("href") }
            .filter { it.startsWith("http") && it.substringBefore("?").endsWith(".jpg") }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl).substringBefore("?")
        return if (path.startsWith("/")) path else "/$path"
    }

    private suspend fun fetchDocument(url: String): Document =
        Jsoup.parse(fetchBody(url), url)

    private suspend fun fetchBody(url: String): String = try {
        client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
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
        private const val PAGE_SIZE = 30
    }
}
