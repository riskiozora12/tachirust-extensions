package eu.kanade.tachiyomi.multisrc.webcomics

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.Filter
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
 * Webcomics (https://webcomicsapp.com) dedicated parser, 28 Dec 2026.
 *
 * User screenshot: Terbaru empty -- the generic engine probed
 * WordPress-style routes (/series/?page=1) and got HTTP 404. The site
 * is Nuxt SSR, verified live the same day via impit_tls:
 *  - Popular: /<lang>/genres/all/all/hottest/<page> (18 cards,
 *    88 pages); Latest: .../genres/all/all/newest/<page>. Other
 *    languages 301 to localized routes (id: /id/genre/semua/semua/
 *    terpopuler/1), which OkHttp follows; English genre slugs in the
 *    path are kept by the redirect.
 *  - Cards: a[href=/<lang>/<genre>/<slug>/<24hex>], title in img alt.
 *    Only the first 3 covers are eager <img> (imgg-h.mangaina.com);
 *    the other 15 are lazy data:image/svg placeholders (user
 *    screenshot 29 Dec 2026: covers blank in Terbaru). The real
 *    cover URL for every card is in the Nuxt payload as
 *    "<book_id>","<name>","https://imgg.mangaina.com/<hash>.webp"
 *    (18/18 verified live), so cards read the cover from there.
 *  - Search: /<lang>/search?q=<query>&page=<page>.
 *  - Detail: h1 title, og:image cover, synopsis in
 *    [data-testid=book-detail-pc-synopsis], author + genres in the
 *    keywords meta, status text "Up to Ch. N, Ongoing/Completed".
 *    Only 20 chapters inline; the "view all chapters" anchor
 *    (/<lang>/chapters/<slug>/<id>, localized word per language)
 *    lists every chapter: a[href=/<lang>/<genre>/<slug>/<n>/<id>]
 *    "Ch. n yyyy-MM-dd HH:mm" (132 chapters verified).
 *  - Reader: only the first slices are <img> tags; every page slice
 *    filename (<base64>_<md5>_cpImg.webp) is in the Nuxt payload in
 *    order, served from imgg.mangaina.com (182 slices verified).
 * Paid/locked chapters are not bypassed: if the reader payload has
 * no page slices, an honest locked/login error is shown.
 * versionId = 2, host-locked, own icon per module.
 */
abstract class WebcomicsSource(
    override val lang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "Webcomics"
    override val baseUrl = "https://webcomicsapp.com"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/$lang/")
        .set("Accept-Language", "$lang,en;q=0.8")

    override fun getFilterList(): FilterList = FilterList(
        eu.kanade.tachiyomi.source.model.Filter.Header(
            "Genre tercentang digabung (OR); situs hanya " +
                "satu genre per halaman. Kosongkan " +
                "pencarian untuk memakai filter genre",
        ),
        SortFilter(),
        GenreGroup(),
    )

    private class SortFilter : Filter.Select<String>(
        "Sort",
        arrayOf("Hottest", "Newest"),
        0,
    ) {
        val value: String get() = arrayOf("hottest", "newest")[state]
    }

private class Check(name: String) :
        eu.kanade.tachiyomi.source.model.Filter.CheckBox(name)

    private abstract class CheckGroup(
        label: String,
        options: List<Pair<String, String>>,
    ) : eu.kanade.tachiyomi.source.model.Filter.Group<Check>(
        label,
        options.map { Check(it.first) },
    ) {
        private val pairs = options
        val values: List<String>
            get() = state.mapIndexedNotNull { index, check ->
                if (check.state) pairs[index].second else null
            }
    }


    private class GenreGroup : CheckGroup(
        "Genre (gabungan)",
        listOf(
            "Romance" to "romance", "Action" to "action", "Fantasy" to "fantasy",
            "BL" to "bl", "Eastern Fantasy" to "eastern-fantasy", "Eastern Romance" to "eastern-romance",
            "Drama" to "drama", "GL" to "gl", "LGBTQ+" to "lgbtq+",
            "Slice of Life" to "slice-of-life", "Comedy" to "comedy", "Horror" to "horror",
            "Mystery" to "mystery", "Sci-Fi" to "sci-fi",
        ),
    )

    override suspend fun getPopularManga(page: Int): MangasPage =
        genrePage("all", "hottest", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        genrePage("all", "newest", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        // Checklist 31 Dec 2026: arsip genre satu saja
        // (plus/koma fallback all), jadi multi = gabungan/OR
        // arsip tiap genre (maks 12), label jujur.
        val genres = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.values.orEmpty()
        if (query.isNotBlank()) {
            if (genres.isNotEmpty()) {
                throw IOException(
                    "Kosongkan pencarian untuk memakai filter genre",
                )
            }
            val url = "$baseUrl/$lang/search?q=" +
                URLEncoder.encode(query.trim(), "UTF-8") +
                "&page=$page"
            val mangas = parseCards(fetchBody(url))
            if (mangas.isEmpty() && page == 1) {
                throw IOException(
                    "Tidak ada hasil / no results — $name: $query",
                )
            }
            return MangasPage(mangas, mangas.size >= PAGE_SIZE)
        }
        val sort = filters.filterIsInstance<SortFilter>()
            .firstOrNull()?.value ?: "hottest"
        if (genres.isEmpty()) return genrePage("all", sort, page)
        if (genres.size > 12) {
            throw IOException(
                "Maksimal 12 genre sekaligus / max 12 genres",
            )
        }
        val mangas = mutableListOf<SManga>()
        var hasNext = false
        for (genre in genres) {
            val result = genrePage(genre, sort, page, false)
            mangas += result.mangas
            if (result.hasNextPage) hasNext = true
        }
        val deduped = mangas.distinctBy { it.url }
        if (deduped.isEmpty() && page == 1) {
            throw IOException("Daftar kosong / empty list — $name")
        }
        return MangasPage(deduped, deduped.isNotEmpty() && hasNext)
    }

    private suspend fun genrePage(
        genre: String,
        sort: String,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val url = "$baseUrl/$lang/genres/$genre/all/$sort/$page"
        val mangas = parseCards(fetchBody(url))
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $name: $url")
        }
        return MangasPage(mangas, mangas.size >= PAGE_SIZE)
    }

    private fun parseCards(body: String): List<SManga> {
        // Lazy cards carry a data:image/svg placeholder src; the
        // real cover for every card is in the Nuxt payload keyed
        // by book id.
        val payloadCovers = COVER_REGEX.findAll(body).associate {
            it.groupValues[1] to it.groupValues[2]
        }
        return Jsoup.parse(body, baseUrl).select("a[href]")
            .mapNotNull { link ->
                val href = link.attr("href").substringBefore("?")
                if (!CARD_REGEX.matches(href)) return@mapNotNull null
                val title = link.selectFirst(".home-card-title")
                    ?.text()?.trim()?.ifBlank { null }
                    ?: link.selectFirst("img")?.attr("alt")?.trim()
                        ?.ifBlank { null }
                    ?: return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = href
                    manga.thumbnail_url =
                        payloadCovers[href.substringAfterLast("/")]
                            ?: link.selectFirst("img")?.attr("src")
                                ?.takeIf { it.startsWith("http") }
                }
            }.distinctBy { it.url }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val details = if (fetchDetails) parseDetails(manga, doc) else manga
        val chapterList = if (fetchChapters) {
            // Detail shows only the first 20 chapters; follow the
            // "view all chapters" anchor (localized path word) when
            // present so the full list is offered.
            val slug = manga.url.trim('/').split("/").getOrNull(2)
            val id = manga.url.trim('/').split("/").lastOrNull()
            val allChaptersUrl = if (slug != null && id != null) {
                doc.select("a[href]").firstOrNull { anchor ->
                    val href = anchor.attr("href").substringBefore("?")
                    href.endsWith("/$slug/$id") && href != manga.url
                }?.attr("href")?.substringBefore("?")
            } else {
                null
            }
            val chaptersDoc = if (allChaptersUrl != null) {
                runCatching { fetchDocument(baseUrl + allChaptersUrl) }
                    .getOrNull() ?: doc
            } else {
                doc
            }
            parseChapters(chaptersDoc, id)
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    private fun parseDetails(manga: SManga, doc: Document): SManga {
        val keywords = doc.selectFirst("meta[name=keywords]")
            ?.attr("content")?.split(",")?.map { it.trim() }.orEmpty()
        // keywords: "<title>, <author>, <Genre / Genre> comics,manga,..."
        // Detail genre names are localized (id: Aksi, Romantis,
        // Fantasi Asia; verified live 29 Dec 2026) while filter
        // names are English: normalize so chips match the filter.
        val genreText = keywords.firstOrNull { it.endsWith(" comics") }
            ?.removeSuffix(" comics")?.split(" / ")
            ?.map { GENRE_ALIASES[it.trim().lowercase()] ?: it.trim() }
            ?.distinct()?.joinToString()
        val author = keywords.getOrNull(1)
            ?.takeIf { it.isNotBlank() && !it.endsWith(" comics") }
        val statusText = STATUS_REGEX.find(doc.text())?.groupValues?.get(1)
        return SManga.create().also { created ->
            created.url = manga.url
            created.title = doc.selectFirst("h1")?.text()?.trim()
                ?.ifBlank { null } ?: manga.title
            created.thumbnail_url = doc
                .selectFirst("meta[property=og:image]")?.attr("content")
                ?.takeIf { it.startsWith("http") } ?: manga.thumbnail_url
            created.description = doc
                .selectFirst("[data-testid=book-detail-pc-synopsis] div")
                ?.text()?.trim()?.ifBlank { null }
            created.author = author
            created.genre = genreText
            created.status = when (statusText?.lowercase()) {
                "ongoing" -> SManga.ONGOING
                "completed" -> SManga.COMPLETED
                else -> SManga.UNKNOWN
            }
            created.initialized = true
        }
    }

    private fun parseChapters(doc: Document, mangaId: String?): List<SChapter> {
        val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        return doc.select("a[href]").mapNotNull { anchor ->
            val href = anchor.attr("href").substringBefore("?")
            val match = CHAPTER_REGEX.matchEntire(href)
                ?: return@mapNotNull null
            if (mangaId != null && match.groupValues[2] != mangaId) {
                return@mapNotNull null
            }
            val number = match.groupValues[1]
            val text = anchor.text().trim()
            SChapter.create().also { chapter ->
                chapter.url = href
                chapter.name = text.replace(Regex("\\s+20\\d\\d.*$"), "").trim()
                    .ifBlank { "Ch. $number" }
                chapter.chapter_number = number.toFloatOrNull() ?: -1f
                chapter.date_upload = DATE_REGEX.find(text)?.value
                    ?.let { runCatching { dateFormat.parse(it)?.time } }
                    ?.getOrNull() ?: 0L
            }
        }.distinctBy { it.url }
            .sortedByDescending { it.chapter_number }
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val body = fetchBody(baseUrl + chapter.url)
        // Every slice filename is in the Nuxt payload in reading
        // order; the first ones also appear as full <img> URLs, so
        // dedup by filename keeping first occurrence.
        val filenames = PAGE_REGEX.findAll(body)
            .map { it.value.substringAfterLast("/") }
            .distinct()
            .toList()
        if (filenames.isEmpty()) {
            throw IOException(
                "Chapter terkunci / locked chapter — buka di WebView " +
                    "untuk login/bayar, lalu coba lagi / open in WebView " +
                    "to log in or pay, then retry: ${chapter.url}",
            )
        }
        return filenames.mapIndexed { index, filename ->
            Page(index, baseUrl + chapter.url, "$IMAGE_HOST/$filename")
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document =
        Jsoup.parse(fetchBody(url), url)

    private suspend fun fetchBody(url: String): String = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        if (body.contains("<title>Just a moment", true)) {
            throw IOException(
                "Cloudflare challenge — buka situs di WebView dulu / " +
                    "open the site in WebView first: $url",
            )
        }
        body
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private const val PAGE_SIZE = 18
        private const val IMAGE_HOST = "https://imgg.mangaina.com"
        private val COVER_REGEX = Regex(
            """"([0-9a-f]{24})","(?:[^"\\]|\\.)*",""" +
                """"(https://imgg\.mangaina\.com/[0-9a-f]{32}\.webp)"""",
        )
        private val CARD_REGEX =
            Regex("""/[a-z-]+/[^/]+/[^/]+/[0-9a-f]{24}""")
        private val CHAPTER_REGEX =
            Regex("""/[a-z-]+/[^/]+/[^/]+/(\d+(?:\.\d+)?)/([0-9a-f]{24})""")
        private val PAGE_REGEX =
            Regex("""[A-Za-z0-9+=_-]+_[0-9a-f]{32}_cpImg\.webp""")
        private val DATE_REGEX = Regex("""\d{4}-\d{2}-\d{2} \d{2}:\d{2}""")
        private val STATUS_REGEX =
            Regex("""(?i)Up to Ch\.\s*[\d.]+,\s*(Ongoing|Completed)""")
        // Real genre slugs from /en/genres/all/all/hottest/1
        // (28 Dec 2026); English slugs survive the localized redirect.
        private val GENRE_ALIASES = mapOf(
            "aksi" to "Action", "romantis" to "Romance",
            "fantasi" to "Fantasy", "fantasi asia" to "Eastern Fantasy",
            "romantis asia" to "Eastern Romance", "komedi" to "Comedy",
            "boys love" to "BL", "boys-love" to "BL",
            "girls love" to "GL", "girls-love" to "GL",
            "horor" to "Horror", "misteri" to "Mystery",
            "penggalan kehidupan" to "Slice of Life",
        )
    }
}
