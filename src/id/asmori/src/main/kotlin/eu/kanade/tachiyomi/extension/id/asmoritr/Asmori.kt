package eu.kanade.tachiyomi.extension.id.asmoritr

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
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Asmori (asmori.my.id), WordPress "comic-theme", live-tested 27 Dec 2026:
 * browse /komik/?browse_page=&browse_sort=popular|latest_update&browse_search=
 * &browse_genres[]=&browse_status=&browse_format=, cards .series-card,
 * detail /komik/{slug}/ (.series-fact/.series-synopsis/.series-chapter-row),
 * reader /baca/{slug}-chapter-N/ images img[data-reader-src].
 * Own extension + site logo icon.
 */
class Asmori : HttpSource() {
    init { HostLock.verify() }

    override val name = "Asmori"
    override val baseUrl = "https://asmori.my.id"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")


    private class SortFilter : Filter.Select<String>(
        "Urutan",
        arrayOf("Terbaru", "Populer", "Seri Baru", "Rating", "A-Z"),
    ) {
        val value: String
            get() = arrayOf(
                "latest_update", "popular", "new_series", "rating", "az",
            )[state]
    }

    private class BrowseTypeFilter : Filter.Select<String>(
        "Sumber", arrayOf("Semua", "Mirror", "Project"),
    ) {
        val value: String get() = arrayOf("all", "mirror", "project")[state]
    }

    private class MinChaptersFilter : Filter.Text("Min. chapter")

    // Genre checklist multi (31 Dec 2026): browse_genres[]
    // checkbox web, AND terbukti action+romance 15 vs 24/24.
    private class GenreCheck(name: String) : Filter.CheckBox(name) {
        val slug: String
            get() = name.lowercase(Locale.ROOT).replace(' ', '-')
    }

    private class GenreGroup : Filter.Group<GenreCheck>(
        "Genre",
        GENRES.drop(1).map { GenreCheck(it) },
    ) {
        val slugs: List<String>
            get() = state.filter { it.state }.map { it.slug }
    }

    private class StatusFilter : Filter.Select<String>(
        "Status", arrayOf("Semua", "Ongoing", "Completed", "Hiatus", "Cancelled"),
    ) {
        val value: String get() = arrayOf("", "ongoing", "completed", "hiatus", "cancelled")[state]
    }

    private class FormatFilter : Filter.Select<String>(
        "Format", arrayOf("Semua", "Manga", "Manhwa", "Manhua", "Other"),
    ) {
        val value: String get() = arrayOf("", "manga", "manhwa", "manhua", "other")[state]
    }

    override fun getFilterList(): FilterList =
        FilterList(SortFilter(), GenreGroup(), StatusFilter(), FormatFilter(), BrowseTypeFilter(), MinChaptersFilter())

    override suspend fun getPopularManga(page: Int): MangasPage =
        browse(page, "popular", "", FilterList())

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        browse(page, "latest_update", "", FilterList())

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage =
        browse(
            page,
            filters.filterIsInstance<SortFilter>().firstOrNull()?.value ?: "latest_update",
            query,
            filters,
        )

    private suspend fun browse(
        page: Int,
        sort: String,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val url = "$baseUrl/komik/".toHttpUrl().newBuilder()
            .addQueryParameter("browse_page", page.toString())
            .addQueryParameter("browse_sort", sort)
            .apply {
                if (query.isNotBlank()) addQueryParameter("browse_search", query)
                filters.forEach { f ->
                    when (f) {
                        is GenreGroup -> f.slugs.forEach {
                            addQueryParameter("browse_genres[]", it)
                        }
                        is BrowseTypeFilter -> if (f.value != "all") {
                            addQueryParameter("browse_type", f.value)
                        }
                        is MinChaptersFilter -> f.state.trim()
                            .toIntOrNull()?.takeIf { it > 0 }?.let {
                                addQueryParameter(
                                    "min_chapters", it.toString(),
                                )
                            }
                        is StatusFilter -> if (f.value.isNotBlank()) {
                            addQueryParameter("browse_status", f.value)
                        }
                        is FormatFilter -> if (f.value.isNotBlank()) {
                            addQueryParameter("browse_format", f.value)
                        }
                        else -> Unit
                    }
                }
            }.build().toString()
        val doc = fetchDoc(url)
        val mangas = doc.select(".series-card").mapNotNull { card ->
            val link = card.selectFirst("a[href*=/komik/]") ?: return@mapNotNull null
            val href = link.absUrl("href")
            if (href.trimEnd('/').endsWith("/komik")) return@mapNotNull null
            SManga.create().apply {
                this.url = pathOf(href)
                title = card.selectFirst(".card-title")?.text()?.trim()?.ifBlank { null }
                    ?: link.attr("aria-label").ifBlank { return@mapNotNull null }
                thumbnail_url = abs(card.selectFirst("img")?.let {
                    it.attr("data-src").ifBlank { it.attr("src") }
                })
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && query.isBlank()) {
            throw IOException("Daftar kosong / empty list — $url")
        }
        val hasNext = doc.select("a.page-numbers").any {
            Regex("""browse_page=${page + 1}(?:&|$)""").containsMatchIn(it.attr("href"))
        }
        return MangasPage(mangas, mangas.isNotEmpty() && hasNext)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDoc(baseUrl + manga.url)
        val facts = doc.select(".series-fact").associate {
            it.selectFirst("span")?.text()?.trim()?.lowercase(Locale.ROOT) to
                it.selectFirst("strong")?.text()?.trim()
        }
        val details = if (fetchDetails) {
            SManga.create().apply {
                url = manga.url
                title = doc.selectFirst("h1")?.text()?.trim()?.ifBlank { null } ?: manga.title
                thumbnail_url = abs(
                    doc.selectFirst(".series-cover img, .cover-wrap img")?.attr("src"),
                ) ?: manga.thumbnail_url
                author = facts["author"]?.ifBlank { null }
                description = doc.selectFirst(".series-synopsis, .synopsis")?.text()?.trim()
                    ?.ifBlank { null }
                    ?: doc.selectFirst("meta[property=og:description]")?.attr("content")
                        ?.ifBlank { null }
                genre = doc.select(".series-genres a, .genre-list a")
                    .joinToString { it.text().trim() }.ifBlank { null }
                status = parseStatus(facts["status"] ?: "")
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select(".series-chapter-row").mapNotNull { row ->
                val link = row.selectFirst("a[href*=/baca/]") ?: return@mapNotNull null
                val href = link.absUrl("href")
                SChapter.create().apply {
                    url = pathOf(href)
                    // .series-chapter-name = <strong>Chapter 124</strong><small>21/12/2026</small>
                    // with no whitespace between, so plain text() merges them
                    // into "Chapter 12421/12/2026" (user screenshot 29 Dec 2026).
                    // Take the <strong> name only, strip a trailing date as
                    // fallback, and read the real date from data-date.
                    name = row.selectFirst(".series-chapter-name strong")?.text()?.trim()
                        ?.ifBlank { null }
                        ?: row.selectFirst(".series-chapter-name")?.ownText()?.trim()
                            ?.ifBlank { null }
                        ?: row.selectFirst(".series-chapter-name")?.text()?.trim()
                            ?.replace(Regex("""\s*\d{2}/\d{2}/\d{4}\s*$"""), "")
                            ?.trim()?.ifBlank { null }
                        ?: "Chapter"
                    chapter_number = chapterNumber(name, url)
                    date_upload = row.attr("data-date").toLongOrNull()
                        ?.takeIf { it > 0 }?.times(1000L)
                        ?: Regex("""(\d{2}/\d{2}/\d{4})""")
                            .find(row.selectFirst(".series-chapter-name small")?.text() ?: "")
                            ?.groupValues?.get(1)?.let { parseDate(it, "dd/MM/yyyy") }
                        ?: 0L
                }
            }.distinctBy { it.url }.sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter / no chapters — ${manga.url}")
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDoc(baseUrl + chapter.url)
        val urls = doc.select("img[data-reader-src], .reader-area img, .chapter-content img")
            .mapNotNull { img ->
                abs(
                    img.attr("data-reader-src")
                        .ifBlank { img.attr("data-src") }
                        .ifBlank { img.attr("src") },
                )
            }
            .filter { !it.contains("Logo.png", true) }
            .let { list ->
                list.filterIndexed { i, u -> i == 0 || list[i - 1] != u }
            }
        if (urls.isEmpty()) throw IOException("Tidak ada halaman gambar / no pages — ${chapter.url}")
        return urls.mapIndexed { index, imageUrl -> Page(index, getChapterUrl(chapter), imageUrl) }
    }

    protected suspend fun fetchDoc(url: String): Document {
        val body = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        if (body.isBlank()) throw IOException("Respons kosong / empty response — $url")
        val doc = Jsoup.parse(body, url)
        if (doc.title().contains("Just a moment", true) || body.contains("cf-challenge", true)) {
            throw IOException("Cloudflare challenge — buka situs di WebView dulu / open the site in WebView first: $url")
        }
        return doc
    }

    protected fun abs(url: String?): String? = when {
        url.isNullOrBlank() -> null
        url.startsWith("http") -> url
        url.startsWith("//") -> "https:$url"
        url.startsWith("/") -> baseUrl + url
        else -> "$baseUrl/$url"
    }

    protected fun pathOf(url: String): String =
        url.removePrefix(baseUrl).ifBlank { "/" }

    protected fun parseStatus(text: String): Int = when {
        text.contains("ongoing", true) || text.contains("berjalan", true) -> SManga.ONGOING
        text.contains("complet", true) || text.contains("tamat", true) ||
            text.contains("finished", true) -> SManga.COMPLETED
        text.contains("hiatus", true) -> SManga.ON_HIATUS
        text.contains("cancel", true) || text.contains("dropped", true) -> SManga.CANCELLED
        else -> SManga.UNKNOWN
    }

    protected fun chapterNumber(name: String, url: String): Float =
        Regex("""chapter[- ]?(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
            .find(url)?.groupValues?.get(1)?.toFloatOrNull()
            // P11-216: "Season 2 Chapter 10" is 10, not 2.
            ?: Regex(
                """(?:chapter|bab|episode)[- ]?(\d+(?:\.\d+)?)""",
                RegexOption.IGNORE_CASE,
            ).find(name)?.groupValues?.get(1)?.toFloatOrNull()
            ?: Regex("""(\d+(?:\.\d+)?)""").find(name)?.groupValues?.get(1)?.toFloatOrNull()
            ?: -1f

    protected fun parseDate(text: String, pattern: String): Long = try {
        SimpleDateFormat(pattern, Locale("id", "ID")).parse(text.trim())?.time ?: 0L
    } catch (e: Exception) {
        0L
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    companion object {
        private val GENRES = arrayOf(
            "Semua", "Action", "Adult", "Adventure", "Comedy", "Demon", "Drama",
            "Ecchi", "Fantasy", "Gender Bender", "Harem", "Historical", "Horror",
            "Josei", "Magic", "Martial Arts", "Mature", "Mystery",
            "Psychological", "Romance", "School Life", "Sci-Fi", "Seinen",
            "Shoujo", "Shounen", "Slice Of Life", "Smut", "Sports",
            "Supernatural", "Thriller", "Tragedy", "Yuri",
        )
    }
}
