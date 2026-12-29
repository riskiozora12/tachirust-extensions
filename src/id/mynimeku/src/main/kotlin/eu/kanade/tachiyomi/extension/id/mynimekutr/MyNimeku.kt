package eu.kanade.tachiyomi.extension.id.mynimekutr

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
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale

/**
 * MyNimeku: Indonesian MIXED anime+komik WordPress portal; this source
 * only exposes the komik side. Live-tested 27 Dec 2026:
 *  - Popular: GET /full-list/mix/o:popular~t:DOUJINSHI,MANGA,MANHUA,
 *    MANHWA,ONE-SHOT/page/N/ (.mynimeku-mix-feed__item, /komik/<slug>/)
 *  - Latest: GET /latest-komik/page/N/ (.mynimeku-update-feed__item)
 *  - Search: GET /search/<query>/ (.mynimeku-search-feed__item, komik
 *    and anime mixed; only /komik/ results are kept)
 *  - Genre: /full-list/mix/g:<genre>~t:.../ (site mix-filter syntax)
 *  - Detail: /komik/<slug>/, genre-* body classes, chapters
 *    .komik-series-chapter-item a[href=/chapter/<...>-chapter-<n>-.../]
 *  - Reader: .komik-reader-content img (image.mydriveku.my.id)
 * Icon: site icon-mynimeku.png. versionId = 2.
 */
class MyNimeku : HttpSource() {
    init { HostLock.verify() }

    override val name = "MyNimeku"
    override val baseUrl = "https://www.mynimeku.com"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")


    private class SortFilter : Filter.Select<String>("Urutan", SORT_NAMES) {
        val value: String get() = SORT_VALUES[state]
    }
    private class StatusFilter : Filter.Select<String>("Status", STATUS_NAMES) {
        val value: String get() = STATUS_VALUES[state]
    }
    private class TypeFilter : Filter.Select<String>("Tipe", TYPE_NAMES) {
        val value: String get() = TYPE_VALUES[state]
    }
    private class GenreFilter(name: String) : Filter.TriState(name)
    private class GenreGroup(genres: List<String>) :
        Filter.Group<GenreFilter>("Genre", genres.map { GenreFilter(it) })

    override fun getFilterList(): FilterList = FilterList(SortFilter(), StatusFilter(), TypeFilter(), GenreGroup(GENRES))

    override suspend fun getPopularManga(page: Int): MangasPage =
        mixList(page, "o:popular")

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val url = if (page > 1) "$baseUrl/latest-komik/page/$page/" else "$baseUrl/latest-komik/"
        return parseFeed(fetchDocument(url), page, url)
    }

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val included = mutableListOf<String>()
        val excluded = mutableSetOf<String>()
        var sort = ""; var status = ""; var type = ""
        filters.forEach { filter ->
            when (filter) {
                is SortFilter -> sort = filter.value
                is StatusFilter -> status = filter.value
                is TypeFilter -> type = filter.value
            else -> Unit
            }
            if (filter is GenreGroup) {
                filter.state.forEach { g ->
                    when (g.state) {
                        Filter.TriState.STATE_INCLUDE -> included += g.name
                        Filter.TriState.STATE_EXCLUDE -> excluded += g.name.lowercase(Locale.ROOT)
                    }
                }
            }
        }
        // EXT17-01: query + genre combine (genre client-side on search feed)
        if (query.isNotBlank()) {
            val encoded = URLEncoder.encode(query, "UTF-8").replace("+", "%20")
            val url = if (page > 1) {
                "$baseUrl/search/$encoded/page/$page/"
            } else {
                "$baseUrl/search/$encoded/"
            }
            return parseFeed(fetchDocument(url), page, url, excluded, included)
        }
        val parts = mutableListOf<String>()
        if (sort.isNotBlank()) parts += "o:$sort"
        if (status.isNotBlank()) parts += "s:$status"
        if (included.isNotEmpty()) parts += "g:${slug(included.first())}"
        if (parts.isNotEmpty() || type.isNotBlank()) {
            return mixList(page, parts.joinToString("~").ifBlank { "o:popular" },
                excluded, included.drop(1), type)
        }
        return getPopularManga(page)
    }

    private suspend fun mixList(
        page: Int,
        filter: String,
        excluded: Set<String> = emptySet(),
        included: List<String> = emptyList(),
        type: String = "",
    ): MangasPage {
        val types = if (type.isNotBlank()) "t:$type"
            else "t:DOUJINSHI,MANGA,MANHUA,MANHWA,ONE-SHOT"
        val base = "$baseUrl/full-list/mix/$filter~$types/"
        val url = if (page > 1) "${base}page/$page/" else base
        return parseFeed(fetchDocument(url), page, url, excluded, included)
    }

    private fun parseFeed(
        doc: Document,
        page: Int,
        url: String,
        excluded: Set<String> = emptySet(),
        included: List<String> = emptyList(),
    ): MangasPage {
        val cards = doc.select(
            ".mynimeku-mix-feed__item, .mynimeku-update-feed__item, " +
                ".mynimeku-search-feed__item, .mynimeku-update-widget__item",
        )
        val mangas = cards.mapNotNull { card ->
            val link = card.selectFirst("a[href*=/komik/]") ?: return@mapNotNull null
            val href = link.absUrl("href").ifBlank { link.attr("href") }
            val title = card.selectFirst(
                ".mynimeku-mix-feed__title, .mynimeku-update-feed__series-title, " +
                    ".mynimeku-search-feed__title, .mynimeku-update-widget__series-title",
            )?.text()?.trim()
                ?: link.attr("aria-label").trim().ifBlank { null }
                ?: card.selectFirst("img")?.attr("alt")?.trim()
                ?: return@mapNotNull null
            if (title.isBlank()) return@mapNotNull null
            val genres = card.select(
                ".mynimeku-mix-feed__genre, .mynimeku-search-feed__genre",
            ).map { it.text().trim() }
            if (genres.any { it.lowercase(Locale.ROOT) in excluded }) return@mapNotNull null
            if (included.isNotEmpty() && genres.isNotEmpty() &&
                !genres.map { it.lowercase(Locale.ROOT) }
                    .containsAll(included.map { it.lowercase(Locale.ROOT) })
            ) {
                return@mapNotNull null
            }
            SManga.create().also { created ->
                created.url = pathOf(href)
                created.title = title
                created.thumbnail_url = card.selectFirst("img")?.let { imgOf(it) }
                created.genre = genres.filter { it.isNotBlank() }.joinToString().ifBlank { null }
            }
        }.distinctBy { it.url }.sortedByDescending { it.chapter_number }
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Tidak ada komik ditemukan / no komik parsed — $url")
        }
        val hasNext = doc.selectFirst("a[href*=/page/${page + 1}/]") != null
        return MangasPage(mangas, hasNext)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val url = baseUrl + manga.url
        val doc = fetchDocument(url)
        val details = if (fetchDetails) {
            val bodyClasses = doc.body()?.classNames().orEmpty()
            SManga.create().also { created ->
                created.url = manga.url
                created.title = doc.selectFirst(".komik-series-hero h1, .komik-series-title, h1.entry-title")
                    ?.text()?.trim()?.ifBlank { null } ?: manga.title
                created.thumbnail_url = doc.selectFirst(".komik-series-hero__cover img, meta[property=og:image]")
                    ?.let { if (it.tagName() == "meta") imgUrl(it.attr("content")) else imgOf(it) }
                    ?: manga.thumbnail_url
                created.description = doc.selectFirst(
                    ".komik-series-synopsis, .komik-series-description, .entry-content",
                )?.text()?.trim()?.ifBlank { null }
                created.genre = bodyClasses.filter { it.startsWith("genre-") }
                    .map { it.removePrefix("genre-").replace("-", " ") }
                    .joinToString().ifBlank { null }
                created.status = when {
                    bodyClasses.any { it.contains("completed", true) } -> SManga.COMPLETED
                    else -> SManga.UNKNOWN
                }
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select(".komik-series-chapter-item").mapNotNull { row ->
                val link = row.selectFirst("a[href*=/chapter/]") ?: return@mapNotNull null
                val href = link.absUrl("href").ifBlank { link.attr("href") }
                val number = row.selectFirst(".komik-series-chapter-item__num")?.text()?.trim()
                    ?: CHAPTER_REGEX.find(href)?.groupValues?.get(1)
                    ?: return@mapNotNull null
                SChapter.create().also { created ->
                    created.url = pathOf(href)
                    created.name = "Chapter $number"
                    created.chapter_number = number.toFloatOrNull() ?: -1f
                    created.date_upload = parseRelativeDate(
                        row.selectFirst(".komik-series-chapter-item__date")?.text(),
                    )
                }
            }.distinctBy { it.url }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter ditemukan / no chapters parsed — $url")
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter)
        val doc = fetchDocument(url)
        val images = doc.select(".komik-reader-content img, .komik-book-reader img")
            .mapNotNull { imgOf(it) }
            .distinct()
        if (images.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images (.komik-reader-content) — $url")
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document {
        val body = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        return Jsoup.parse(body, url)
    }

    private fun pathOf(href: String): String =
        href.removePrefix(baseUrl).ifBlank { "/" }.let { if (it.startsWith("/")) it else "/$it" }

    private fun imgOf(img: Element): String? =
        listOf("data-lazy-src", "data-src", "src")
            .firstNotNullOfOrNull { attr -> img.absUrl(attr).ifBlank { img.attr(attr) }.ifBlank { null } }
            ?.let { imgUrl(it) }

    private fun imgUrl(url: String): String? = when {
        url.isBlank() || url.startsWith("data:") -> null
        url.startsWith("//") -> "https:$url"
        url.startsWith("/") -> baseUrl + url
        else -> url
    }

    private fun slug(name: String): String =
        name.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-')

    private fun parseRelativeDate(text: String?): Long {
        if (text.isNullOrBlank()) return 0L
        val amount = Regex("(\\d+)").find(text)?.groupValues?.get(1)?.toLongOrNull() ?: return 0L
        val day = 86_400_000L
        val ago = when {
            text.contains("menit", true) || text.contains("minute", true) -> amount * 60_000L
            text.contains("jam", true) || text.contains("hour", true) -> amount * 3_600_000L
            text.contains("hari", true) || text.contains("day", true) -> amount * day
            text.contains("minggu", true) || text.contains("week", true) -> amount * 7 * day
            text.contains("bulan", true) || text.contains("month", true) -> amount * 30 * day
            text.contains("tahun", true) || text.contains("year", true) -> amount * 365 * day
            else -> return 0L
        }
        return System.currentTimeMillis() - ago
    }

    companion object {
        private val CHAPTER_REGEX = Regex("chapter-(\\d+(?:\\.\\d+)?)")
        private val SORT_NAMES = arrayOf("Default", "Populer", "Terbaru", "Seri Baru", "A-Z", "Z-A")
        private val SORT_VALUES = arrayOf("", "popular", "modified", "date", "az", "za")
        private val STATUS_NAMES = arrayOf("Semua", "Ongoing", "Completed")
        private val STATUS_VALUES = arrayOf("", "on-going", "completed")
        private val TYPE_NAMES = arrayOf("Semua", "Manga", "Manhwa", "Manhua", "Doujinshi", "One-Shot")
        private val TYPE_VALUES = arrayOf("", "MANGA", "MANHWA", "MANHUA", "DOUJINSHI", "ONE-SHOT")
        // Full genre list from /full-list/ form, live 29 Dec 2026.
        private val GENRES = listOf("Action", "Adult", "Adult Cast", "Adventure", "Anthropomorphic", "Avant Garde", "Award Winning", "Boys love", "Cars", "Cgdct", "Childcare", "Comedy", "Crossdressing", "Drama", "Ecchi", "Erotica", "Fantasy", "Gag Humor", "Game", "Girls love", "Gore", "Gourmet", "Harem", "Hentai", "High Stakes Game", "Historical", "Horror", "Idols", "Idols (Male)", "Isekai", "Josei", "Love Polygon", "Love Status Quo", "Mahou Shoujo", "Martial Arts", "Mature", "Medical", "Military", "Music", "Mystery", "Mythology", "Organized Crime", "Otaku Culture", "Parody", "Performing Arts", "Psychological", "Racing", "Reincarnation", "Reverse Harem", "Romance", "Samurai", "School", "School Life", "Sci-fi", "Seinen", "Shoujo", "Shounen", "Showbiz", "Slice of life", "Smut", "Space", "Sports", "Super Power", "Supernatural", "Survival", "Suspense", "Time Travel", "Urban Fantasy", "Vampire", "Video Game", "Villainess", "Workplace")
    }
}
