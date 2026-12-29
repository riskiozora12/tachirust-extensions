package eu.kanade.tachiyomi.extension.id.themangatr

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
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.util.Locale

/**
 * TheManga (https://www.themanga.site): Indonesian custom site behind
 * Cloudflare — every path (including favicon) returned 403 "Just a
 * moment..." from the build VM on 27 Dec 2026, so this parser is built
 * from the search-index crawl of the same week and is UNTESTED from the
 * VM; the user tests on phone (where Cloudflare usually passes).
 * Indexed evidence:
 *  - Browse: GET /?type=manhwa&status=ongoing&page=N and
 *    /?type=manhwa&sort=newest&page=N ("Hasil Pencarian" listing)
 *  - Detail: GET /manga/{slug} — title, alt titles, Library/Views/
 *    Ranking stats, synopsis, "{n} Chapters" then chapter rows
 *    "{number} Chapter {number} {date}" (dates like "10 Des 2026",
 *    also English month abbreviations)
 *  - Chapter URL shape was not in the index; chapter anchors are
 *    therefore matched generically (href containing "chapter" under
 *    the series path) and reader images are the large imgs on that page.
 * Search query parameter is likewise unindexed; q/search/s are tried
 * via the single `q` parameter plus client-side title filtering.
 * versionId = 2. Own extension + site logo icon (Google favicon index
 * for themanga.site, origin blocked by Cloudflare from the VM).
 * Fixed 29 Dec 2026 (user screenshot: Martial Peak showed 1 chapter):
 * chapter rows are div.chapter-row[data-href], not anchors — the old
 * a[href*=chapter] matched only the "Chapter 1" button. Detail shows
 * latest 20 rows; the full list loads from ?all=1&page=1 ("Muat
 * semua" button), verified live: Martial Peak 3,864 rows. Genre/
 * author/status come from the JSON-LD block. Browse/search verified
 * live: /?sort=popular|newest&page=N (12 cards/page), /?q= search.
 */
class TheManga : HttpSource() {
    init { HostLock.verify() }

    override val name = "TheManga"
    override val baseUrl = "https://www.themanga.site"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    private class GenreFilter(name: String, val slug: String) : Filter.TriState(name)
    private class GenreGroup(genres: List<Pair<String, String>>) :
        Filter.Group<GenreFilter>("Genre", genres.map { GenreFilter(it.first, it.second) })

    private class TypeFilter : Filter.Select<String>(
        "Tipe",
        arrayOf("Semua", "Manga", "Manhwa", "Manhua"),
    ) {
        val value: String get() = arrayOf("", "manga", "manhwa", "manhua")[state]
    }

    private class StatusFilter : Filter.Select<String>(
        "Status",
        arrayOf("Semua", "Ongoing", "Completed"),
    ) {
        val value: String get() = arrayOf("", "ongoing", "completed")[state]
    }

    private class SortFilter : Filter.Select<String>(
        "Urutkan",
        arrayOf("Terbaru", "Populer", "Terlama"),
    ) {
        val value: String get() = arrayOf("newest", "popular", "oldest")[state]
    }

    override fun getFilterList(): FilterList = FilterList(
        SortFilter(),
        TypeFilter(),
        StatusFilter(),
        Filter.Separator(),
        GenreGroup(GENRES),
    )

    override suspend fun getPopularManga(page: Int): MangasPage =
        browse(page, sort = "popular")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        browse(page, sort = "newest")

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        var sort = "newest"
        var type = ""
        var status = ""
        val included = mutableListOf<String>()
        val excluded = mutableSetOf<String>()
        filters.forEach { filter ->
            when (filter) {
                is SortFilter -> sort = filter.value
                is TypeFilter -> type = filter.value
                is StatusFilter -> status = filter.value
                is GenreGroup -> filter.state.forEach { g ->
                    when (g.state) {
                        Filter.TriState.STATE_INCLUDE -> included += g.slug
                        Filter.TriState.STATE_EXCLUDE -> excluded += g.name.lowercase(Locale.ROOT)
                    }
                }
                else -> Unit
            }
        }
        return browse(
            page, sort, query, type, status,
            included.firstOrNull().orEmpty(), excluded, included.drop(1),
        )
    }

    private suspend fun browse(
        page: Int,
        sort: String,
        query: String = "",
        type: String = "",
        status: String = "",
        genre: String = "",
        excluded: Set<String> = emptySet(),
        extraGenres: List<String> = emptyList(),
    ): MangasPage {
        val builder = "$baseUrl/".toHttpUrl().newBuilder()
            .addQueryParameter("sort", sort)
            .addQueryParameter("page", page.toString())
        if (query.isNotBlank()) builder.addQueryParameter("q", query)
        if (type.isNotBlank()) builder.addQueryParameter("type", type)
        if (status.isNotBlank()) builder.addQueryParameter("status", status)
        if (genre.isNotBlank()) builder.addQueryParameter("genre", genre)
        val doc = fetchDocument(builder.build().toString())
        var mangas = parseCards(doc)
        if (query.isNotBlank() && mangas.none { it.title.contains(query, true) }) {
            // Unknown search parameter: keep server result as-is rather
            // than hiding everything when the parameter is ignored.
            mangas = mangas.filter { it.title.contains(query, true) }
                .ifEmpty { mangas }
        }
        mangas = mangas.filter { manga ->
            val genres = manga.genre.orEmpty().split(",")
                .map { it.trim().lowercase(Locale.ROOT).replace(' ', '-') }
            (excluded.isEmpty() ||
                genres.none { it.replace('-', ' ') in excluded }) &&
                (extraGenres.isEmpty() || genres.containsAll(extraGenres))
        }
        if (page == 1 && mangas.isEmpty() && query.isBlank() && genre.isBlank()) {
            throw IOException(
                "Tidak ada hasil / no results (situs di belakang Cloudflare; " +
                    "buka WebView sekali bila kena challenge) — $name",
            )
        }
        val hasNext = doc.select("a[href]").any { a ->
            Regex("[?&]page=(\\d+)").find(a.attr("href"))
                ?.groupValues?.get(1)?.toIntOrNull() == page + 1
        }
        return MangasPage(mangas, mangas.isNotEmpty() && hasNext)
    }

    private fun parseCards(doc: Document): List<SManga> =
        doc.select("a[href^=/manga/], a[href*='themanga.site/manga/']")
            .mapNotNull { a ->
                val href = a.attr("href").substringAfter("themanga.site")
                if (href.trim('/').split('/').size != 2) return@mapNotNull null
                val title = a.selectFirst("h2, h3, h4")?.text()?.trim()
                    ?: a.selectFirst("img")?.attr("alt")?.trim()
                    ?: a.attr("title").trim()
                if (title.isNullOrBlank()) return@mapNotNull null
                SManga.create().also { created ->
                    created.url = href
                    created.title = title.removePrefix("Baca ")
                        .removeSuffix(" Bahasa Indonesia").trim()
                    created.thumbnail_url = a.selectFirst("img")?.let { img ->
                        img.absUrl("src").ifBlank { img.absUrl("data-src") }
                    }?.ifBlank { null }
                }
            }.distinctBy { it.url }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val details = if (fetchDetails) {
            val heading = doc.selectFirst("h1")?.text()?.trim().orEmpty()
                .removePrefix("Baca ").removeSuffix(" Bahasa Indonesia").trim()
            if (heading.isBlank() && doc.selectFirst("meta[property=og:title]") == null) {
                throw IOException("Detail tidak ditemukan / series not found — ${manga.url}")
            }
            SManga.create().also { created ->
                created.url = manga.url
                created.title = heading.ifBlank { manga.title }
                created.thumbnail_url = doc.selectFirst("meta[property=og:image]")
                    ?.attr("content")?.ifBlank { null } ?: manga.thumbnail_url
                created.description = doc.selectFirst("meta[name=description]")
                    ?.attr("content")?.ifBlank { null }
                    ?: doc.select("p").map { it.text().trim() }
                        .filter { it.length > 80 }.maxByOrNull { it.length }
                val ld = doc.select("script[type=application/ld+json]")
                    .joinToString(" ") { it.data() }
                created.genre = Regex("\"genre\"\\s*:\\s*\\[([^\\]]*)\\]")
                    .find(ld)?.groupValues?.get(1)
                    ?.let { Regex("\"([^\"]+)\"").findAll(it).map { m -> m.groupValues[1] } }
                    ?.distinct()?.joinToString()?.ifBlank { null }
                    ?: doc.select("a[href*=/genre/]")
                        .map { it.text().trim() }.filter { it.isNotBlank() }
                        .distinct().joinToString().ifBlank { null }
                created.author = Regex("\"author\"\\s*:\\s*\\{[^}]*\"name\"\\s*:\\s*\"([^\"]+)\"")
                    .find(ld)?.groupValues?.get(1)?.ifBlank { null }
                created.status = parseStatus(doc.body().text())
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            // Detail page lists only the latest ~20 rows; the site's
            // own "Muat semua" button loads ?all=1&page=1 with every
            // chapter row (Martial Peak: 3,864).
            val chapterDoc = if (doc.selectFirst("#chapter-load-all") != null) {
                fetchDocument(baseUrl + manga.url + "?all=1&page=1")
            } else {
                doc
            }
            parseChapters(chapterDoc, manga.url)
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter ditemukan / no chapters — ${manga.url}")
        }
        return SMangaUpdate(details, chapterList)
    }

    private fun parseChapters(doc: Document, mangaUrl: String): List<SChapter> {
        val slug = mangaUrl.trim('/').substringAfterLast('/')
        val rows = doc.select(".chapter-row[data-href]").mapNotNull { row ->
            val href = row.attr("data-href").substringAfter("themanga.site")
            if (!href.contains("/manga/$slug/chapter/")) return@mapNotNull null
            val number = Regex("/chapter/([0-9]+(?:\\.[0-9]+)?)")
                .find(href)?.groupValues?.get(1)?.toFloatOrNull()
                ?: return@mapNotNull null
            SChapter.create().also { created ->
                created.url = href
                created.name = row.selectFirst(".chapter-title")?.text()?.trim()
                    ?.ifBlank { null } ?: "Chapter ${trimNumber(number)}"
                created.chapter_number = number
                created.date_upload = row.selectFirst("span[data-local-time]")
                    ?.attr("data-local-time")?.let { parseIsoDate(it) }
                    ?.takeIf { it > 0 } ?: parseDate(row.text())
            }
        }
        if (rows.isNotEmpty()) return rows.distinctBy { it.url }.sortedByDescending { it.chapter_number }
        // Fallback for any template variant using real anchors.
        return doc.select("a[href*=chapter]").mapNotNull { a ->
            val href = a.attr("href").substringAfter("themanga.site")
            if (!href.contains("/manga/$slug/chapter/")) return@mapNotNull null
            val number = Regex("/chapter/([0-9]+(?:\\.[0-9]+)?)")
                .find(href)?.groupValues?.get(1)?.toFloatOrNull()
                ?: return@mapNotNull null
            SChapter.create().also { created ->
                created.url = href
                created.name = "Chapter ${trimNumber(number)}"
                created.chapter_number = number
                created.date_upload = parseDate(a.parent()?.text().orEmpty())
            }
        }.distinctBy { it.url }.sortedByDescending { it.chapter_number }
    }

    private fun parseIsoDate(value: String): Long = try {
        java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
            .parse(value)?.time ?: 0L
    } catch (e: Exception) {
        0L
    }

    private fun trimNumber(value: Float): String =
        if (value % 1f == 0f) value.toInt().toString() else value.toString()

    private fun parseStatus(text: String): Int = when {
        text.contains("Ongoing", true) -> SManga.ONGOING
        text.contains("Completed", true) || text.contains("Tamat", true) -> SManga.COMPLETED
        text.contains("Hiatus", true) -> SManga.ON_HIATUS
        else -> SManga.UNKNOWN
    }

    /** Indexed dates look like "10 Des 2026" / "30 Oct 2026". */
    private fun parseDate(text: String): Long {
        val match = Regex("(\\d{1,2})\\s+([A-Za-z]{3,})\\s+(\\d{4})").find(text) ?: return 0L
        val months = mapOf(
            "jan" to 0, "feb" to 1, "mar" to 2, "apr" to 3, "mei" to 4, "may" to 4,
            "jun" to 5, "jul" to 6, "agu" to 7, "aug" to 7, "sep" to 8,
            "okt" to 9, "oct" to 9, "nov" to 10, "des" to 11, "dec" to 11,
        )
        val month = months[match.groupValues[2].take(3).lowercase(Locale.ROOT)] ?: return 0L
        val calendar = java.util.Calendar.getInstance()
        calendar.set(
            match.groupValues[3].toInt(), month, match.groupValues[1].toInt(), 0, 0, 0,
        )
        calendar.set(java.util.Calendar.MILLISECOND, 0)
        return calendar.timeInMillis
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = if (chapter.url.startsWith("http")) chapter.url else baseUrl + chapter.url
        val doc = fetchDocument(url)
        val urls = doc.select(
            "#readerarea img, .readerarea img, .reader img, main img, article img",
        ).mapNotNull { img ->
            img.absUrl("src").ifBlank { img.absUrl("data-src") }.ifBlank { null }
        }.filter {
            !it.contains("\${") &&
                !it.contains("logo", true) && !it.contains("avatar", true) &&
                !it.contains("favicon", true) && !it.contains("banner", true)
        }.distinct()
        if (urls.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        return urls.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        if (chapter.url.startsWith("http")) chapter.url else baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
        if (body.contains("Just a moment") && body.contains("challenges.cloudflare.com")) {
            throw IOException(
                "Cloudflare challenge — buka WebView untuk verifikasi / " +
                    "open WebView to verify — $url",
            )
        }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private val GENRES = listOf(
            "Action" to "action", "Adventure" to "adventure", "Comedy" to "comedy",
            "Drama" to "drama", "Ecchi" to "ecchi", "Fantasy" to "fantasy",
            "Harem" to "harem", "Historical" to "historical", "Horror" to "horror",
            "Isekai" to "isekai", "Josei" to "josei", "Magic" to "magic",
            "Martial Arts" to "martial-arts", "Mature" to "mature",
            "Mecha" to "mecha", "Murim" to "murim", "Mystery" to "mystery",
            "Psychological" to "psychological", "Reincarnation" to "reincarnation",
            "Romance" to "romance", "School Life" to "school-life",
            "Sci-fi" to "sci-fi", "Seinen" to "seinen", "Shoujo" to "shoujo",
            "Shounen" to "shounen", "Slice of Life" to "slice-of-life",
            "Sports" to "sports", "Supernatural" to "supernatural",
            "Thriller" to "thriller", "Wuxia" to "wuxia", "Yaoi" to "yaoi",
            "Yuri" to "yuri",
        )
    }
}
