package eu.kanade.tachiyomi.multisrc.artlapsa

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
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URLEncoder
import java.util.Calendar

/**
 * Art Lapsa (https://artlapsa.com) dedicated parser, 29 Dec 2026.
 *
 * User screenshot: detail showed 38 chapters but the reader failed
 * with "no page images found" on /read/<uuid>. The module pointed at
 * the generic engine, which looks for page <img> tags; this Laravel
 * Livewire (Keyoapp) site embeds the reader pages only as escaped
 * JSON inside x-data="immersiveReader({ pages: JSON.parse('[...]') })"
 * (56 pages verified live via impit_tls on the screenshot chapter,
 * path entries on cdn.artlapsa.com). Logic adapted from the upstream
 * Keiyoushi ArtLapsa/KeyoappLivewire parser (Apache-2.0):
 *  - Popular: /search?sort=popular&page=N (home is a fixed top-N).
 *  - Latest: /latest?page=N. Search: /search?title=<q>&page=N
 *    (title over 100 chars answers 404, so it is truncated).
 *  - Cards: main#main-content [wire:key*=serie], title from the
 *    series link title attribute, cover img[alt$=' cover'].
 *  - Detail: h1, og:image cover, dt/dd Author/Artist,
 *    a[aria-label=Status], genre links, #expand_content p.
 *  - Chapters: #chapters cards, paid (coin/star) and upcoming
 *    excluded like upstream's default, relative dates ("1d ago").
 *  - Reader: immersiveReader JSON.parse pages[].path, JS-string
 *    unescaped; empty means paid/login, honest WebView error.
 * No desktop UA override: the app/WebView mobile UA stays.
 * versionId = 2, host-locked, own icon.
 */
open class ArtLapsaSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Art Lapsa"
    override val baseUrl = "https://artlapsa.com"
    override val lang = "en"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    override suspend fun getPopularManga(page: Int): MangasPage =
        parseListing("$baseUrl/search?sort=popular&page=$page", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        parseListing("$baseUrl/latest?page=$page", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val term = listOf(query.trim(), selectedGenre(filters).orEmpty())
            .filter { it.isNotBlank() }.joinToString(" ")
        if (term.isBlank()) return getPopularManga(page)
        val title = URLEncoder.encode(term.take(100), "UTF-8")
        return parseListing(
            "$baseUrl/search?title=$title&page=$page", page,
            emptyIsError = false,
        )
    }

    // MED-6: genre filter (search-term backed where the site has no
    // genre API; the term is combined with the query, never replaces it).
    private class GenreFilter : eu.kanade.tachiyomi.source.model.Filter.Select<String>(
        "Genre",
        arrayOf("All", "Action", "Adventure", "Comedy", "Drama", "Ecchi",
            "Fantasy", "Harem", "Historical", "Horror", "Isekai", "Josei",
            "Magic", "Martial Arts", "Mature", "Mecha", "Military", "Mystery",
            "Psychological", "Romance", "School Life", "Sci-Fi", "Seinen",
            "Shoujo", "Shounen", "Slice of Life", "Sports", "Supernatural",
            "Thriller", "Tragedy", "Yaoi", "Yuri"),
    ) {
        val value: String? get() = values.getOrNull(state)?.takeIf { it != "All" }
    }

    override fun getFilterList(): FilterList = FilterList(GenreFilter())

    private fun selectedGenre(filters: FilterList): String? =
        filters.filterIsInstance<GenreFilter>().firstOrNull()?.value

    private suspend fun parseListing(
        url: String,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val document = fetchDocument(url)
        val cards = document.select("main#main-content [wire:key*=serie]")
            .ifEmpty { document.select("a[href*=/series/][title]") }
        val mangas = cards.mapNotNull { card ->
            if (card.isNovel()) return@mapNotNull null
            val link = card.selectFirst("a[href*=/series/]") ?: card
                .takeIf { it.tagName() == "a" } ?: return@mapNotNull null
            val title = link.attr("title").trim()
                .ifEmpty { link.attr("aria-label").substringBefore(" [").trim() }
                .ifEmpty { return@mapNotNull null }
            val path = link.attr("abs:href").removePrefix(baseUrl)
                .substringBefore('?')
            if (!path.startsWith("/series/")) return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = path
                // MED-8: cover fallback beyond img[alt$=' cover'],
                // lazy attrs and srcset included.
                manga.thumbnail_url = card.select("img")
                    .firstNotNullOfOrNull { img ->
                        listOf("data-src", "data-lazy-src", "src")
                            .firstNotNullOfOrNull { attr ->
                                img.absUrl(attr).takeIf {
                                    it.startsWith("http") &&
                                        "placeholder" !in it.lowercase()
                                }
                            } ?: img.attr("srcset").split(",")
                                .lastOrNull()?.trim()?.substringBefore(" ")
                                ?.let { resolveUrl(it) }
                    }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException("Tidak ada judul ditemukan / no titles — $url")
        }
        val hasNext = document.select("a[href]").any { a ->
            Regex("[?&]page=(\\d+)").find(a.attr("href"))
                ?.groupValues?.get(1)?.toIntOrNull() == page + 1
        }
        return MangasPage(mangas, mangas.isNotEmpty() && hasNext)
    }

    private fun Element.isNovel(): Boolean =
        select("[data-type=novel], [aria-label=novel]").isNotEmpty()

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val document = fetchDocument(baseUrl + manga.url)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = document.selectFirst("h1")?.text()?.trim()
                    ?.ifEmpty { null } ?: manga.title
                created.thumbnail_url = resolveUrl(
                    document.selectFirst("meta[property=og:image]")
                        ?.attr("content"),
                ) ?: manga.thumbnail_url
                created.author = document
                    .selectFirst("dt:contains(Author) + dd")?.text()?.trim()
                    ?.ifEmpty { null }
                created.artist = document
                    .selectFirst("dt:contains(Artist) + dd")?.text()?.trim()
                    ?.ifEmpty { null } ?: created.author
                created.status = when (
                    document.selectFirst("a[aria-label=Status]")?.text()
                        ?.trim()?.substringBefore(' ')?.lowercase()
                ) {
                    "ongoing" -> SManga.ONGOING
                    "completed" -> SManga.COMPLETED
                    "hiatus", "paused" -> SManga.ON_HIATUS
                    "dropped", "cancelled", "canceled" -> SManga.CANCELLED
                    else -> SManga.UNKNOWN
                }
                val genres = document
                    .select("div:has(>h1) a[href*=/genres/]")
                    .map { it.text().trim() }.filter { it.isNotEmpty() }
                created.genre = genres.distinct().joinToString()
                    .ifEmpty { null }
                created.description = document
                    .selectFirst("#expand_content p")?.text()?.trim()
                    ?.ifEmpty { null }
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            parseChapters(document)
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

    private fun parseChapters(document: Document): List<SChapter> =
        document.select(
            "#chapters > :is(a, div)" +
                ":not(:has(.text-sm span:matches(Upcoming)))" +
                ":not(:has(img[alt~=Coin], img[src*=star-circle]))",
        ).mapNotNull { element ->
            val link = element.selectFirst("a[href*=/read/]")
                ?: return@mapNotNull null
            val path = link.attr("abs:href").removePrefix(baseUrl)
                .substringBefore('?')
            if (!path.startsWith("/read/")) return@mapNotNull null
            val chapterName = element.selectFirst(".text-sm")?.text()?.trim()
                ?.ifEmpty { null } ?: link.attr("aria-label").trim()
                .ifEmpty { return@mapNotNull null }
            SChapter.create().also { chapter ->
                chapter.url = path
                chapter.name = chapterName
                chapter.chapter_number = CHAPTER_NUMBER_REGEX
                    .find(chapterName)?.let { m ->
                        m.groupValues.getOrNull(1)?.toFloatOrNull()
                            ?: m.groupValues.getOrNull(2)?.toFloatOrNull()
                    } ?: -1f
                chapter.date_upload = element.selectFirst(".text-xs")
                    ?.text()?.let { parseRelativeDate(it) } ?: 0L
            }
        }.distinctBy { it.url }
            .sortedByDescending {
                if (it.chapter_number < 0f) Float.NEGATIVE_INFINITY
                else it.chapter_number
            }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val document = fetchDocument(url)
        val pagesJs = document.selectFirst("[x-data^=immersiveReader]")
            ?.attr("x-data")
            ?.substringAfter("JSON.parse('", "")
            ?.substringBefore("')")
        if (pagesJs.isNullOrEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "bab berbayar atau perlu login, buka di WebView: $url",
            )
        }
        val pagesJson = pagesJs
            .replace("\\u0022", "\"")
            .replace("\\u0026", "&")
            .replace("\\/", "/")
        val array = try {
            JSONArray(pagesJson)
        } catch (e: Exception) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — $url", e,
            )
        }
        val images = (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.optText("path")
                ?.replace("\\/", "/")?.let { resolveUrl(it) }
        }.distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "bab berbayar atau perlu login, buka di WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun resolveUrl(raw: String?): String? {
        val url = raw?.trim()?.ifEmpty { null } ?: return null
        return when {
            url.startsWith("http") -> url
            url.startsWith("//") -> "https:$url"
            url.startsWith("/") -> baseUrl + url
            else -> "$baseUrl/$url"
        }
    }

    private fun parseRelativeDate(text: String): Long {
        val match = RELATIVE_DATE_REGEX.find(text.trim().lowercase())
            ?: return 0L
        val amount = match.groupValues[1].toIntOrNull() ?: return 0L
        val calendar = Calendar.getInstance()
        when (match.groupValues[2]) {
            "m", "min", "mins", "minute", "minutes" ->
                calendar.add(Calendar.MINUTE, -amount)
            "h", "hr", "hrs", "hour", "hours" ->
                calendar.add(Calendar.HOUR_OF_DAY, -amount)
            "d", "day", "days" -> calendar.add(Calendar.DAY_OF_YEAR, -amount)
            "w", "wk", "wks", "week", "weeks" ->
                calendar.add(Calendar.WEEK_OF_YEAR, -amount)
            "mo", "mos", "month", "months" ->
                calendar.add(Calendar.MONTH, -amount)
            "y", "yr", "yrs", "year", "years" ->
                calendar.add(Calendar.YEAR, -amount)
            else -> return 0L
        }
        return calendar.timeInMillis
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
        private val CHAPTER_NUMBER_REGEX =
            """(?i)(?:chapter|episode|ep\.?|bab|ch\.?)\s*(\d+(?:\.\d+)?)|^\s*(\d+(?:\.\d+)?)\s*$""".toRegex()
        private val RELATIVE_DATE_REGEX =
            """(\d+)\s*(mo|mos|month|months|m|min|mins|minute|minutes|h|hr|hrs|hour|hours|d|day|days|w|wk|wks|week|weeks|y|yr|yrs|year|years)\s+ago"""
                .toRegex()
    }
}
