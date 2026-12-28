package eu.kanade.tachiyomi.multisrc.pornsticky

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

/**
 * PornSticky (https://pornsticky.com) dedicated parser,
 * 28 Dec 2026.
 *
 * User screenshot: Terbaru "no titles parsed", last error
 * HTTP 404 on the generic series-archive probe. The module used the
 * generic engine probing Madara/MangaThemesia URLs; the site
 * is a photo-gallery site whose homepage is a category grid
 * (Footjob/Japanese/Pussy/...), not a gallery listing.
 * Real galleries are #container li a[href^=/pics/<slug>-<id>/]
 * cards with img data-src cdni.pornsticky.com/460/... covers,
 * listed at /search/<slug>/ + /search/<slug>/<page>/
 * (160 cards/page, .pagination a.next; an unknown search
 * slug answers HTTP 410, a model name 301s to
 * /pornstars/<slug>/ which uses the same cards). There is no
 * latest/popular endpoint (/recent/, /popular/, /latest/,
 * /top/ all 404), so Popular and Latest both use the broad
 * /search/porn/ listing. Detail: h1 title, a.person author,
 * [data-related] genre list, one gallery = one chapter;
 * reader a.ss-image href points at full-size
 * cdni.pornsticky.com/1280/...jpg (16 photos on the sampled
 * gallery, image HTTP 200). Related galleries load via JS
 * into #container2, so they never leak into the reader.
 * One request per screen, no probing.
 *
 * Verified live 28 Dec 2026 via impit_tls through the phone
 * proxy (VM egress times out on this host).
 * versionId = 2, host-locked, own icon.
 */
abstract class PornStickySource : HttpSource() {
    init { HostLock.verify() }

    override val name = "PornSticky"
    override val lang = "all"
    override val baseUrl = "https://pornsticky.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing("porn", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing("porn", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val slug = query.trim().lowercase()
            .replace(Regex("[^a-z0-9]+"), "-").trim('-')
        if (slug.isBlank()) return getLatestUpdates(page)
        return try {
            listing(slug, page, emptyIsError = false)
        } catch (e: IOException) {
            // Unknown search slug answers HTTP 410 (404 on some
            // paths); that is an honest empty result, not a
            // broken source.
            if (page == 1 &&
                (e.message?.contains("HTTP 410") == true ||
                    e.message?.contains("HTTP 404") == true)
            ) {
                MangasPage(emptyList(), false)
            } else {
                throw e
            }
        }
    }

    private suspend fun listing(
        slug: String,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val path = if (page <= 1) {
            "/search/$slug/"
        } else {
            "/search/$slug/$page/"
        }
        val doc = fetchDocument(baseUrl + path)
        val mangas = parseCards(doc)
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $baseUrl$path")
        }
        val hasNext = doc.selectFirst(".pagination a.next") != null
        return MangasPage(mangas, hasNext)
    }

    private fun parseCards(doc: Document): List<SManga> =
        doc.select("#container li a[href*=/pics/]")
            .mapNotNull { link ->
                val url = normalizeUrl(link.attr("href"))
                if (!url.startsWith("/pics/")) return@mapNotNull null
                val img = link.selectFirst("img")
                val title = cleanTitle(
                    link.attr("title").ifBlank {
                        img?.attr("alt").orEmpty()
                    },
                ).takeIf { it.isNotBlank() } ?: return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = url
                    manga.thumbnail_url = img?.let {
                        it.attr("data-src").ifBlank { it.attr("src") }
                    }?.takeIf { it.startsWith("http") }
                }
            }.distinctBy { it.url }

    // Search page 2+ card titles end with the numeric gallery id.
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
                    .selectFirst("#container a.ss-image img")
                    ?.let { img -> img.attr("data-src").ifBlank { img.attr("src") } }
                    ?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.author = doc.select("a.person")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString().takeIf { it.isNotBlank() }
                created.genre = doc.selectFirst("[data-related]")
                    ?.attr("data-related")
                    ?.split(",")
                    ?.map { it.trim() }
                    ?.filter { it.isNotBlank() }
                    ?.distinct()?.joinToString()?.takeIf { it.isNotBlank() }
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
        doc.select("#container a.ss-image[href]")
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
}
