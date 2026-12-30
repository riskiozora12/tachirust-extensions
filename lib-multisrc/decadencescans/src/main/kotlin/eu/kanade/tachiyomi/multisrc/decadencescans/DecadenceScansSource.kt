package eu.kanade.tachiyomi.multisrc.decadencescans

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.FormBody
import okhttp3.Headers
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Decadence Scans (https://reader.decadencescans.com) dedicated
 * Madara parser, 29 Dec 2026.
 *
 * User screenshot: detail showed only 2 chapters (the Madara
 * first/last read buttons) and the reader stopped at 1/1 page.
 * The module pointed at the generic engine. This Madara site
 * renders no chapter list on the detail page, only an empty
 * #manga-chapters-holder filled by AJAX, and the reader defaults
 * to paged style (1 of 30 pages on the screenshot chapter).
 * Logic adapted from the upstream Keiyoushi Madara parser
 * (Apache-2.0), verified live 29 Dec 2026 via impit_tls:
 *  - Popular: /manga/?m_orderby=views, Latest: m_orderby=latest,
 *    page N at /manga/page/N/, 10 cards per page, past-the-end
 *    answers 404. Cards: .page-item-detail.
 *  - Search: /?s=<q>&post_type=wp-manga, /page/N/ for page N,
 *    cards .c-tabs-item__content.
 *  - Detail: .post-title h1, .summary_image cover,
 *    .description-summary, .author-content/.artist-content,
 *    .genres-content, Status post-content_item.
 *  - Chapters: POST <manga>/ajax/chapters/ li.wp-manga-chapter,
 *    kept only under the manga's own slug so sidebar/widget
 *    links can never leak in (25 chapters on the screenshot
 *    title). Letter suffixes map to decimals (10C -> 10.3).
 *  - Reader: <chapter>?style=list img.wp-manga-chapter-img
 *    (30 pages on the screenshot chapter; src carries a leading
 *    space, trimmed).
 * No desktop UA override: the app/WebView mobile UA stays.
 * versionId = 2, host-locked, own icon.
 * Compile-check re-trigger 29 Dec 2026: first CI run failed
 * configuring an unrelated missing module before compiling.
 */
open class DecadenceScansSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Decadence Scans"
    override val baseUrl = "https://reader.decadencescans.com"
    override val lang = "en"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    override suspend fun getPopularManga(page: Int): MangasPage =
        parseListing(listingUrl(page, "views"), page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        parseListing(listingUrl(page, "latest"), page)

    private fun listingUrl(page: Int, orderBy: String): String =
        if (page == 1) {
            "$baseUrl/manga/?m_orderby=$orderBy"
        } else {
            "$baseUrl/manga/page/$page/?m_orderby=$orderBy"
        }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val genre = selectedGenre(filters)
        if (query.isBlank() && genre != null) {
            val slug = genre.lowercase().replace(' ', '-')
            val genreUrl = if (page == 1) {
                "$baseUrl/manga-genre/$slug/?m_orderby=views"
            } else {
                "$baseUrl/manga-genre/$slug/page/$page/?m_orderby=views"
            }
            return parseListing(genreUrl, page)
        }
        val term = listOf(query.trim(), genre.orEmpty())
            .filter { it.isNotBlank() }.joinToString(" ")
        val encoded = URLEncoder.encode(term, "UTF-8")
        val url = if (page == 1) {
            "$baseUrl/?s=$encoded&post_type=wp-manga"
        } else {
            "$baseUrl/page/$page/?s=$encoded&post_type=wp-manga"
        }
        val document = fetchDocumentOrNullOn404(url, page)
            ?: return MangasPage(emptyList(), false)
        val rawCards = document.select(".c-tabs-item__content")
        val mangas = rawCards
            .mapNotNull { card ->
                val link = card.selectFirst(".post-title a[href]")
                    ?: card.selectFirst(".tab-thumb a[href]")
                    ?: return@mapNotNull null
                val path = mangaPath(link.attr("abs:href"))
                    ?: return@mapNotNull null
                val title = link.text().trim()
                    .ifEmpty { link.attr("title").trim() }
                    .ifEmpty { return@mapNotNull null }
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = path
                    manga.thumbnail_url = coverUrl(card.selectFirst("img"))
                }
            }.distinctBy { it.url }
        return MangasPage(mangas, mangas.isNotEmpty() && rawCards.size >= PAGE_SIZE)
    }

    // MED-6: genre filter (search-term backed where the site has no
    // genre API; the term is combined with the query, never replaces it).
    private class GenreFilter : eu.kanade.tachiyomi.source.model.Filter.Select<String>(
        "Genre",
        arrayOf("All", "Romance", "Comedy", "Drama", "Fantasy", "Josei",
            "Historical", "Supernatural", "School Life", "Slice of Life",
            "Harem", "Shoujo", "Action", "Smut", "Seinen", "Adventure",
            "Mature", "Tragedy"),
    ) {
        val value: String? get() = values.getOrNull(state)?.takeIf { it != "All" }
    }

    override fun getFilterList(): FilterList = FilterList(GenreFilter())

    private fun selectedGenre(filters: FilterList): String? =
        filters.filterIsInstance<GenreFilter>().firstOrNull()?.value

    private suspend fun parseListing(url: String, page: Int): MangasPage {
        val document = fetchDocumentOrNullOn404(url, page)
            ?: return MangasPage(emptyList(), false)
        val rawCards = document.select(".page-item-detail")
        val mangas = rawCards
            .mapNotNull { card ->
                val link = card.selectFirst(".post-title a[href]")
                    ?: card.selectFirst(".item-thumb a[href]")
                    ?: return@mapNotNull null
                val path = mangaPath(link.attr("abs:href"))
                    ?: return@mapNotNull null
                val title = link.text().trim()
                    .ifEmpty { link.attr("title").trim() }
                    .ifEmpty { return@mapNotNull null }
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = path
                    manga.thumbnail_url = coverUrl(
                        card.selectFirst(".item-thumb img"),
                    )
                }
            }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Tidak ada judul ditemukan / no titles — $url")
        }
        return MangasPage(mangas, mangas.isNotEmpty() && rawCards.size >= PAGE_SIZE)
    }

    /** Only /manga/<slug>/ title paths, never chapter/widget links. */
    private fun mangaPath(absoluteUrl: String): String? {
        val path = absoluteUrl.removePrefix(baseUrl)
            .substringBefore('?').substringBefore('#')
        return path.takeIf { MANGA_PATH_REGEX.matches(it) }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val details = if (fetchDetails) {
            val document = fetchDocument(baseUrl + manga.url)
            SManga.create().also { created ->
                created.url = manga.url
                created.title = document.selectFirst(".post-title h1")
                    ?.text()?.trim()?.ifEmpty { null } ?: manga.title
                created.thumbnail_url = coverUrl(
                    document.selectFirst(".summary_image img"),
                ) ?: manga.thumbnail_url
                created.author = document.select(".author-content a")
                    .joinToString { it.text().trim() }.ifEmpty { null }
                created.artist = document.select(".artist-content a")
                    .joinToString { it.text().trim() }
                    .ifEmpty { null } ?: created.author
                created.genre = document.select(".genres-content a")
                    .map { it.text().trim() }.filter { it.isNotEmpty() }
                    .distinct().joinToString().ifEmpty { null }
                created.description = document
                    .selectFirst(".description-summary")?.text()?.trim()
                    ?.ifEmpty { null }
                created.status = when (
                    statusText(document)?.lowercase()
                ) {
                    "ongoing", "on going" -> SManga.ONGOING
                    "completed", "complete" -> SManga.COMPLETED
                    "hiatus", "on hold" -> SManga.ON_HIATUS
                    "dropped", "cancelled", "canceled" -> SManga.CANCELLED
                    else -> SManga.UNKNOWN
                }
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            fetchChapters(manga)
        } else {
            chapters
        }
        // Gelombang 2: urutan chapter terbaru-dulu dipastikan,
        // tidak ikut urutan API/situs yang bisa ascending.
        return SMangaUpdate(
            details,
            chapterList.sortedWith(
                compareByDescending<SChapter> { it.chapter_number }
                    .thenByDescending { it.date_upload },
            ),
        )
    }

    private fun statusText(document: Document): String? =
        document.select(".post-content_item").firstOrNull { item ->
            item.selectFirst(".summary-heading")?.text()?.trim()
                .equals("Status", ignoreCase = true)
        }?.selectFirst(".summary-content")?.text()?.trim()
            ?.ifEmpty { null }

    private suspend fun fetchChapters(manga: SManga): List<SChapter> {
        val mangaUrl = baseUrl + manga.url
        val ajaxHeaders = headersBuilder()
            .set("Referer", mangaUrl)
            .set("X-Requested-With", "XMLHttpRequest")
            .build()
        val html = try {
            client.newCall(
                POST(
                    mangaUrl.trimEnd('/') + "/ajax/chapters/",
                    ajaxHeaders,
                    FormBody.Builder().build(),
                ),
            ).awaitSuccessRetry().use { it.body.string() }
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException(
                "HTTP gagal / request failed: ${e.message} — $mangaUrl", e,
            )
        }
        val document = Jsoup.parse(html, mangaUrl)
        val ownPrefix = manga.url.trimEnd('/') + "/"
        val chapters = document.select("li.wp-manga-chapter a[href]")
            .mapNotNull { link ->
                val path = link.attr("abs:href").removePrefix(baseUrl)
                    .substringBefore('?').substringBefore('#')
                if (!path.startsWith(ownPrefix) || path == ownPrefix) {
                    return@mapNotNull null
                }
                val chapterName = link.text().trim()
                    .ifEmpty { return@mapNotNull null }
                SChapter.create().also { chapter ->
                    chapter.url = path
                    chapter.name = chapterName
                    chapter.chapter_number = chapterNumber(chapterName)
                    chapter.date_upload = link.parent()
                        ?.selectFirst(".chapter-release-date i")?.text()
                        ?.let { parseDate(it) } ?: 0L
                }
            }.distinctBy { it.url }
            .sortedByDescending {
                if (it.chapter_number < 0f) Float.NEGATIVE_INFINITY
                else it.chapter_number
            }
        if (chapters.isEmpty()) {
            throw IOException(
                "Tidak ada bab ditemukan / no chapters — $mangaUrl",
            )
        }
        return chapters
    }

    private fun chapterNumber(name: String): Float {
        val match = CHAPTER_NUMBER_REGEX.find(name) ?: return -1f
        val whole = match.groupValues[1].toFloatOrNull() ?: return -1f
        val letter = match.groupValues[2].lowercase()
        if (letter.isEmpty()) return whole
        // MED-5: 10.5a -> 10.51, not 10.6.
        return whole + (letter[0] - 'a' + 1) / 100f
    }

    // MED-8: lazy data-src before placeholder src.
    private fun coverUrl(img: org.jsoup.nodes.Element?): String? {
        if (img == null) return null
        for (attr in listOf("data-src", "data-lazy-src", "src")) {
            val v = img.absUrl(attr)
            if (v.startsWith("http") && "placeholder" !in v.lowercase()) {
                return v
            }
        }
        return null
    }

    private fun parseDate(text: String): Long = try {
        SimpleDateFormat("MMMM d, yyyy", Locale.US)
            .parse(text.trim())?.time ?: 0L
    } catch (e: Exception) {
        0L
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val document = fetchDocument(url + "?style=list")
        val images = document.select("img.wp-manga-chapter-img")
            .mapNotNull { img ->
                img.attr("abs:src").trim().ifEmpty { null }
                    ?: img.attr("abs:data-src").trim().ifEmpty { null }
            }.distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "buka di WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocumentOrNullOn404(
        url: String,
        page: Int,
    ): Document? = try {
        fetchDocument(url)
    } catch (e: IOException) {
        // Past-the-end listing pages answer 404 on this site.
        if (page > 1 && e.message?.contains("HTTP 404") == true) {
            null
        } else {
            throw e
        }
    }

    private suspend fun fetchDocument(url: String): Document = try {
        val html = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        Jsoup.parse(html, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private const val PAGE_SIZE = 10
        private val MANGA_PATH_REGEX = """/manga/[^/]+/""".toRegex()
        private val CHAPTER_NUMBER_REGEX =
            """(?i)chapter\s*(\d+(?:\.\d+)?)([a-z])?\b""".toRegex()
    }
}
