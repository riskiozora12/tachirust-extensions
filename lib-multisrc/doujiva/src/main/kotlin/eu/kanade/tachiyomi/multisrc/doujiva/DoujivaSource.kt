package eu.kanade.tachiyomi.multisrc.doujiva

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
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Doujiva (https://doujiva.com) dedicated parser, 28 Dec 2026.
 *
 * User screenshot: detail loaded (55-page doujinshi) but
 * "0 bab / Tidak ada bab yang ditemukan". Doujiva is a Next.js
 * gallery site, not a manga theme: chapters are
 * /manga/<slug>/read/<id> anchors labelled "Read" (single
 * doujinshi) or "Ch. N <date>" (manhwa series; 262 chapters on
 * the sampled series), next to ?page=N thumbnail links. The
 * generic engine's chapter selectors match none of that.
 * One request per screen here, no probing.
 *
 * Verified live 28 Dec 2026 via impit_tls:
 *  - Latest: /?page=N (25 cards; page 1 scoped to the
 *    "Latest Uploads" section so trending/popular carousels
 *    do not leak in), Popular: /?sort=popular-all&page=N,
 *    Search: /search?q=<query>&page=N. Cards are
 *    a[href^=/manga/] with h3/p title and cover.thumb.webp;
 *    the flagcdn language flag img must not become the title.
 *  - Detail: h1 title, og:image cover, og:description,
 *    /artist/<slug> authors, /tag/<slug> genres,
 *    numberOfPages in the JSON-LD.
 *  - Reader: DOM holds 1 img for a doujinshi (paginated
 *    ?page=N) but every img for a manhwa chapter. Full page
 *    URLs cdn.doujiva.com/<slug>/chapter-N/NNN.webp sit in the
 *    RSC payload; a manhwa payload carries every chapter's
 *    pages, so extraction is filtered to the chapter segment
 *    of the first DOM img and sorted by page number
 *    (55 pages sampled doujinshi, 11 sampled manhwa ch. 262).
 * versionId = 2, host-locked, own icon.
 */
abstract class DoujivaSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Doujiva"
    override val lang = "all"
    override val baseUrl = "https://doujiva.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing("/?sort=popular-all&page=$page", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing("/?page=$page", page, latestSectionOnly = page == 1)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) return getLatestUpdates(page)
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        return listing("/search?q=$encoded&page=$page", page, emptyIsError = false)
    }

    private suspend fun listing(
        path: String,
        page: Int,
        emptyIsError: Boolean = true,
        latestSectionOnly: Boolean = false,
    ): MangasPage {
        val doc = fetchDocument(baseUrl + path).second
        val scope: Element = if (latestSectionOnly) {
            doc.select("h2").firstOrNull { it.text().trim() == "Latest Uploads" }
                ?.parents()?.firstOrNull { it.tagName() == "section" }
                ?: doc.body()
        } else {
            doc.body()
        }
        val mangas = scope.select("a[href^=/manga/]").mapNotNull { card ->
            val href = card.attr("href").substringBefore("?")
            if (href.contains("/read/")) return@mapNotNull null
            val title = card.selectFirst("h3")?.text()?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: card.selectFirst("p")?.text()?.trim()
                    ?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = href
                manga.thumbnail_url = card.select("img")
                    .map { it.attr("src") }
                    .firstOrNull { it.contains("cdn.doujiva.com") }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $baseUrl$path")
        }
        val hasNext = doc.select("a[href]").any { link ->
            PAGE_REGEX.find(link.attr("href"))?.groupValues?.get(1)
                ?.toIntOrNull()?.let { it > page } == true
        }
        return MangasPage(mangas, hasNext)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val (body, doc) = fetchDocument(baseUrl + manga.url)
        val title = doc.selectFirst("h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Judul tidak ditemukan / title not found — ${manga.url}")

        // Chapter anchors: "Ch. N <date>" for series, a lone
        // "Read" for a single doujinshi. ?page=N thumbnail
        // links and First/Latest shortcuts are dropped.
        // "First Chapter" / "Latest Ch. N" shortcuts share their
        // href with the real "Ch. N" anchor and come first, so
        // dedup must prefer the numbered label, not the first.
        val chapterAnchors = doc.select("a[href*=/read/]")
            .filter { !it.attr("href").contains("?") }
            .map { it.attr("href") to it.text().trim() }
            .groupBy { it.first }
            .map { (href, labels) ->
                href to (labels.firstOrNull {
                    CHAPTER_REGEX.containsMatchIn(it.second)
                }?.second ?: labels.first().second)
            }
        val numbered = chapterAnchors.mapNotNull { (href, text) ->
            val match = CHAPTER_REGEX.find(text) ?: return@mapNotNull null
            href to match
        }.sortedByDescending {
            it.second.groupValues[1].toFloatOrNull() ?: -1f
        }
        val pageCount = PAGES_REGEX.find(body)?.groupValues?.get(1)

        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc
                    .selectFirst("meta[property=og:image]")
                    ?.attr("content")?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.description = doc
                    .selectFirst("meta[property=og:description]")
                    ?.attr("content")?.trim()?.takeIf { it.isNotBlank() }
                created.author = doc.select("a[href^=/artist/]")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.genre = doc.select("a[href^=/tag/]")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.status = if (numbered.size > 1) {
                    SManga.ONGOING
                } else {
                    SManga.COMPLETED
                }
                created.initialized = true
            }
        } else {
            manga
        }

        val chapterList = if (fetchChapters) {
            when {
                numbered.isNotEmpty() -> numbered.map { (href, match) ->
                    SChapter.create().also { chapter ->
                        chapter.url = href
                        val number = match.groupValues[1]
                        chapter.name = "Chapter $number"
                        chapter.chapter_number = number.toFloatOrNull() ?: -1f
                        chapter.date_upload = match.groupValues[2]
                            .takeIf { it.isNotBlank() }
                            ?.let { date ->
                                runCatching {
                                    SimpleDateFormat("MMM d, yyyy", Locale.US)
                                        .parse(date)?.time
                                }.getOrNull()
                            } ?: 0L
                    }
                }
                chapterAnchors.isNotEmpty() -> listOf(
                    SChapter.create().also { chapter ->
                        chapter.url = chapterAnchors.first().first
                        chapter.name = if (pageCount != null) {
                            "Chapter 1 ($pageCount pages)"
                        } else {
                            "Chapter 1"
                        }
                        chapter.chapter_number = 1f
                        chapter.date_upload = 0L
                    },
                )
                else -> throw IOException(
                    "Tidak ada bab / no chapters found — " +
                        "buka di WebView / open in WebView: " +
                        baseUrl + manga.url,
                )
            }
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val (body, doc) = fetchDocument(url)
        val domImages = doc.select("img")
            .map { it.attr("src") }
            .filter { PAGE_IMAGE_REGEX.containsMatchIn(it) }
            .distinct()
        // The payload carries every chapter's pages on a series,
        // so keep only the segment the DOM reader opened with.
        val segment = domImages.firstOrNull()
            ?.let { PAGE_IMAGE_REGEX.find(it)?.groupValues?.get(1) }
        val images = if (segment != null) {
            PAGE_URL_REGEX.findAll(body)
                .map { it.value }
                .filter { it.contains("/$segment/") }
                .distinct()
                .sortedBy {
                    PAGE_NUMBER_REGEX.find(it)?.groupValues?.get(1)
                        ?.toIntOrNull() ?: Int.MAX_VALUE
                }
                .toList()
                .ifEmpty { domImages }
        } else {
            domImages
        }
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka bab di WebView / open the chapter in " +
                    "WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Pair<String, Document> = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        body to Jsoup.parse(body, url)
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
        private val CHAPTER_REGEX =
            Regex("""^Ch\.\s*([\d.]+)(?:\s+([A-Z][a-z]{2} \d{1,2}, \d{4}))?""")
        private val PAGES_REGEX = Regex(""""numberOfPages":\s*(\d+)""")
        private val PAGE_IMAGE_REGEX =
            Regex("""cdn\.doujiva\.com/[^/]+/(chapter-[^/]+)/\d+\.webp""")
        private val PAGE_URL_REGEX =
            Regex("""https://cdn\.doujiva\.com/[^"\\\s]+?/chapter-[^/]+/\d+\.webp""")
        private val PAGE_NUMBER_REGEX = Regex("""/(\d+)\.webp$""")
    }
}
