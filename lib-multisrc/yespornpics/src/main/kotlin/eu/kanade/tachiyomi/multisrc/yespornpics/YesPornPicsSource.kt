package eu.kanade.tachiyomi.multisrc.yespornpics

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
import java.util.Locale

/**
 * YesPornPics (https://yespornpics.com) dedicated parser,
 * 28 Dec 2026.
 *
 * User screenshot: Terbaru "no titles parsed". YesPornPics is
 * a photo gallery, not a manga theme: album cards are
 * div.gallery a[href=/sex/<slug>] with an img cover, which
 * neither the generic engine's card selectors nor its
 * manga/series anchor fallback match, so every probed listing
 * parsed 0 titles. One request per screen here, no probing.
 *
 * Verified live 28 Dec 2026 via impit_tls through the phone
 * proxy (VM egress times out on this host):
 *  - Latest: / + /sex/N, 180 cards per page, "Next" link.
 *  - Popular: /hot/pornstar[/N], 48 model cards per page
 *    (title carries a leading gallery count, stripped).
 *    Opening a model shows its galleries as chapters.
 *  - Search: the site form /search.php?model=<q> redirects
 *    to the slug listing /sex/<slug>[/N]; search goes there
 *    directly. Unknown slug 404s -> honest empty result.
 *  - Detail (gallery): h5 model name, h6 tag links, meta
 *    description, one album = one chapter. Sampled album:
 *    22 photos.
 *  - Reader: div.jpeg a href is the full image, its img is
 *    the hd- thumbnail; related/cam thumbs live outside
 *    div.jpeg, so they never leak in.
 * versionId = 2, host-locked, own icon.
 */
abstract class YesPornPicsSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "YesPornPics"
    override val lang = "all"
    override val baseUrl = "https://yespornpics.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getPopularManga(page: Int): MangasPage {
        val path = if (page > 1) "/hot/pornstar/$page" else "/hot/pornstar"
        return listingPage(path, page)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val path = if (page > 1) "/sex/$page" else "/"
        return listingPage(path, page)
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val slug = query.trim().lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "-").trim('-')
        if (slug.isBlank()) return getLatestUpdates(page)
        val path = if (page > 1) "/sex/$slug/$page" else "/sex/$slug"
        return try {
            listingPage(path, page)
        } catch (e: IOException) {
            if (e.message?.contains("HTTP 404") == true) {
                MangasPage(emptyList(), false)
            } else {
                throw e
            }
        }
    }

    private suspend fun listingPage(path: String, page: Int): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = parseCards(doc)
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Daftar kosong / empty list — $baseUrl$path")
        }
        val hasNext = doc.select("a[href]").any {
            it.text().trim().equals("Next", ignoreCase = true)
        }
        return MangasPage(mangas, hasNext)
    }

    private fun parseCards(doc: Document): List<SManga> =
        doc.select("div.gallery a[href^=/sex/]")
            .mapNotNull { link ->
                val url = normalizeUrl(link.attr("href"))
                // Pagination slugs (/sex/2) are not albums.
                if (url.removePrefix("/sex/").all { it.isDigit() }) {
                    return@mapNotNull null
                }
                val img = link.selectFirst("img")
                val title = cleanTitle(
                    link.attr("title").ifBlank { img?.attr("alt").orEmpty() },
                ).takeIf { it.isNotBlank() } ?: return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = url
                    manga.thumbnail_url = img
                        ?.let { it.attr("data-src").ifBlank { it.attr("src") } }
                        ?.let { absolutize(it) }
                }
            }.distinctBy { it.url }

    private fun cleanTitle(raw: String): String = raw.trim()
        .replace(Regex("^yes!\\s*", RegexOption.IGNORE_CASE), "")
        .replace(Regex("^\\d+\\s+"), "")
        .replace(Regex("\\s*porn pics\\s*$", RegexOption.IGNORE_CASE), "")
        .trim()

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val images = albumImages(doc)
        val title = doc.title()
            .replace(Regex("\\s*yes porn pics xxx\\s*$", RegexOption.IGNORE_CASE), "")
            .replace(
                Regex("^Yes Porn Pics\\s+", RegexOption.IGNORE_CASE), "",
            )
            .replace(
                Regex("\\s+XXX Sex Gallery # \\d+\\s*$", RegexOption.IGNORE_CASE),
                "",
            )
            .trim().ifBlank { manga.title }
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.author = doc.selectFirst("h5")?.text()?.trim()
                    ?.replace(Regex("\\s+"), " ")
                    ?.takeIf { it.isNotBlank() }
                created.thumbnail_url = doc.selectFirst("div.jpeg img")
                    ?.attr("src")?.let { absolutize(it) }
                    ?: parseCards(doc).firstOrNull()?.thumbnail_url
                    ?: manga.thumbnail_url
                created.description = doc
                    .selectFirst("meta[name=Description], meta[name=description]")
                    ?.attr("content")?.trim()?.takeIf { it.isNotBlank() }
                created.genre = doc.select("h6 a[href^=/sex/]")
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
            if (images.isNotEmpty()) {
                listOf(
                    SChapter.create().also { chapter ->
                        chapter.url = manga.url
                        chapter.name = "Album (${images.size} photos)"
                        chapter.chapter_number = 1f
                    },
                )
            } else {
                // Model/tag page: its galleries are the chapters.
                parseCards(doc).mapIndexed { index, card ->
                    SChapter.create().also { chapter ->
                        chapter.url = card.url
                        chapter.name = card.title
                        chapter.chapter_number = (index + 1).toFloat()
                    }
                }
            }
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
        doc.select("div.jpeg a[href]")
            .map { absolutize(it.attr("href")) }
            .filterNotNull()
            .distinct()

    private fun absolutize(url: String): String? = when {
        url.startsWith("//") -> "https:$url"
        url.startsWith("http") -> url
        url.startsWith("/") -> baseUrl + url
        else -> null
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
}
