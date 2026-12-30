package eu.kanade.tachiyomi.multisrc.mangabolt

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
import java.util.TimeZone

/**
 * MangaBolt (https://mangabolt.com) dedicated parser, 28 Dec 2026.
 *
 * User screenshot: Jelajahi "Hasil tidak ditemukan", detail Fairy
 * Tail 0 bab with HTTP 429. The generic engine probes eight
 * WordPress listing URLs before the homepage; MangaBolt is a custom
 * site, so the probe storm trips its rate limit and the detail
 * request that follows also 429s. One request per screen here.
 *
 * Verified live 28 Dec 2026 via impit_tls:
 *  - Popular: homepage .featured-card (6, with covers) +
 *    .popular-list (5, no covers). The site exposes no popularity
 *    sort (/directory sort = title|newest|updated only).
 *  - Latest: /recent?page=N .release-row (20/page, dedup by series).
 *  - Search/browse: /directory?q=&page=N .series-card (24/page).
 *  - Detail: .series-description, .series-facts Status,
 *    .genre-list a, chapters li[data-chapter-entry] a
 *    (/chapters/<id>, name span, time[datetime] ISO) -- pinned
 *    latest block duplicates the grouped list, dedup by URL.
 *  - Reader: figure.page-slot img (cdn.mangabolt.com).
 * versionId = 2, host-locked, own icon.
 */
abstract class MangaBoltSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "MangaBolt"
    override val lang = "en"
    override val baseUrl = "https://mangabolt.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getPopularManga(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val doc = fetchDocument("$baseUrl/")
        val featured = doc.select(".featured-card").mapNotNull { card ->
            val link = card.selectFirst("h2 a[href*=/series/]")
                ?: return@mapNotNull null
            manga(link, card.selectFirst("img")?.attr("src"))
        }
        val popular = doc.select(".popular-list a[href*=/series/]")
            .mapNotNull { manga(it, null) }
        val mangas = (featured + popular).distinctBy { it.url }
        if (mangas.isEmpty()) {
            throw IOException("Daftar populer kosong / empty popular list — $name")
        }
        return MangasPage(mangas, false)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val doc = fetchDocument("$baseUrl/recent?page=$page")
        val mangas = doc.select(".release-row").mapNotNull { row ->
            val series = row.selectFirst("a[href*=/series/]")
                ?: return@mapNotNull null
            val title = row.selectFirst("h2 a")?.text()?.trim()
                ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(series.attr("href"))
                manga.thumbnail_url = row.selectFirst("img")
                    ?.attr("src")?.takeIf { it.startsWith("http") }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Daftar terbaru kosong / empty latest list — $name")
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val genre = selectedGenre(filters)
        val url = buildString {
            if (query.isBlank() && genre != null) {
                // Gelombang 2: rute genre asli /genres/<slug-hash>.
                append(baseUrl).append("/genres/").append(genre)
                    .append("?page=").append(page)
            } else {
                append(baseUrl).append("/directory?page=").append(page)
            }
            if (query.isNotBlank()) {
                append("&q=").append(URLEncoder.encode(query.trim(), "UTF-8"))
            }
        }
        val doc = fetchDocument(url)
        val mangas = doc.select(".series-card").mapNotNull { card ->
            val link = card.selectFirst("h3 a[href*=/series/]")
                ?: return@mapNotNull null
            manga(link, card.selectFirst("img")?.attr("src"))?.also { manga ->
                manga.genre = card.select(".card-genres a")
                    .map { it.text().trim() }.filter { it.isNotBlank() }
                    .distinct().joinToString().takeIf { it.isNotBlank() }
            }
        }.distinctBy { it.url }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private class GenreFilter : eu.kanade.tachiyomi.source.model.Filter.Select<String>(
        "Genre",
        arrayOf("All", "action-64cff1319d2fd2cb", "adventure-9a3c16424750cbde", "cars-9e499e4cdaf42f92", "comedy-85f1c8c8e324b6be", "dementia-eb403cad8269bf3f", "demons-bd2a88c5ee97737d", "doujinshi-2bdd14f88eec1b48", "drama-da72bf5bbca4ca33", "ecchi-7322f2b65a684d62", "fantasy-542855513e4f74d0", "game-5c412a262086b970", "gender-bender-12b7f9398ce920f9", "harem-fa42346095c93353", "historical-7be303f8f3cb5566", "horror-271a22f75d73e13f", "isekai-595b77302778561f", "josei-667edb009f897a8b", "kids-8f5abd926df783c8", "magic-ed1a5a81b8121ad1", "martial-arts-7dc1d981910d1ae3", "mecha-86c6f21aa41b38f2", "military-b96da71c6bdcdbdf", "music-6eb00b4b2614a144", "mystery-9ed9b84aa0a7d0ba", "parody-d28ce796d313114e", "police-2efeeeb01318ac94", "psychological-988894c5b35c99aa", "romance-3bc3567a7fc6511a", "samurai-031cfd72a8550309", "school-6cd2e331855da821", "sci-fi-19437ff645c91301", "seinen-9931afeb6cc3f933", "shoujo-6fec73284cfd55ba", "shoujo-ai-9d31fe47a56076aa", "shounen-d71b993009c3d57f", "shounen-ai-12eb810e47de0150", "slice-of-life-28654d68e09fa093", "space-20eac5aae274985f", "sports-9b1f5daf0a3d610e", "supernatural-fe29726a1809673d", "super-power-05c2547beab9a4cc", "thriller-9360404e4f35ac20", "tragedy-afc51426a0ecf987", "vampire-ef177717b2d61a6a", "yaoi-984d21ef2c67daed", "yuri-5af45e38fe555dd5"),
    ) {
        val value: String? get() = values.getOrNull(state)?.takeIf { it != "All" }
    }

    override fun getFilterList(): FilterList = FilterList(GenreFilter())

    private fun selectedGenre(filters: FilterList): String? =
        filters.filterIsInstance<GenreFilter>().firstOrNull()?.value

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val title = doc.selectFirst("h1")?.text()?.trim()
            ?: throw IOException("Seri tidak ditemukan / series not found — ${manga.url}")
        val details = if (fetchDetails) {
            val statusText = doc.select(".series-facts > div")
                .firstOrNull {
                    it.selectFirst("dt")?.text()?.trim()
                        .equals("Status", ignoreCase = true)
                }?.selectFirst("dd")?.text()?.trim()?.lowercase(Locale.ROOT)
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc.selectFirst(
                    "meta[property=og:image]",
                )?.attr("content")?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.description = doc.selectFirst(".series-description")
                    ?.text()?.trim()?.takeIf { it.isNotBlank() }
                created.genre = doc.select(".genre-list a")
                    .map { it.text().trim() }.filter { it.isNotBlank() }
                    .distinct().joinToString().takeIf { it.isNotBlank() }
                created.status = when (statusText) {
                    "publishing", "ongoing" -> SManga.ONGOING
                    "finished" -> SManga.COMPLETED
                    "on hiatus" -> SManga.ON_HIATUS
                    "discontinued" -> SManga.CANCELLED
                    else -> SManga.UNKNOWN
                }
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select("li[data-chapter-entry] a[href*=/chapters/]")
                .mapNotNull { link ->
                    val name = link.selectFirst(".chapter-row-copy span")
                        ?.text()?.trim()?.takeIf { it.isNotBlank() }
                        ?: return@mapNotNull null
                    SChapter.create().also { chapter ->
                        chapter.url = normalizeUrl(link.attr("href"))
                        chapter.name = name
                        chapter.chapter_number = NUMBER_REGEX.find(name)
                            ?.groupValues?.get(1)?.toFloatOrNull() ?: -1f
                        chapter.date_upload = parseDate(
                            link.selectFirst("time[datetime]")
                                ?.attr("datetime"),
                        )
                    }
                }
                .distinctBy { it.url }
                .sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException(
                "Tidak ada bab ditemukan / no chapters found — ${manga.url}",
            )
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        val images = doc.select("figure.page-slot img")
            .map { it.attr("data-src").ifBlank { it.attr("src") } }
            .filter { it.startsWith("http") }
            .distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka chapter di WebView / open the chapter in " +
                    "WebView: $baseUrl${chapter.url}",
            )
        }
        return images.mapIndexed { index, url -> Page(index, "", url) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun manga(link: Element, cover: String?): SManga? {
        val title = link.text().trim().takeIf { it.isNotBlank() } ?: return null
        return SManga.create().also { manga ->
            manga.title = title
            manga.url = normalizeUrl(link.attr("href"))
            manga.thumbnail_url = cover?.takeIf { it.startsWith("http") }
        }
    }

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.select("a[href*=\"page=\"]").any { link ->
            PAGE_REGEX.find(link.attr("href"))?.groupValues?.get(1)
                ?.toIntOrNull()?.let { it > page } == true
        }

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl).substringBefore("?")
        return if (path.startsWith("/")) path else "/$path"
    }

    private fun parseDate(value: String?): Long {
        if (value.isNullOrBlank()) return 0L
        // 2026-12-22T18:36:52.000000Z
        val cleaned = value.substringBefore(".") + "Z"
        return try {
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT)
                .apply { timeZone = TimeZone.getTimeZone("UTC") }
                .parse(cleaned)?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        // 429 after retries: say so plainly instead of 0 chapters.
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
        private val NUMBER_REGEX = Regex("""(\d+(?:\.\d+)?)""")
        private val PAGE_REGEX = Regex("""[?&]page=(\d+)""")
    }
}
