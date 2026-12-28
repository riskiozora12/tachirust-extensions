package eu.kanade.tachiyomi.extension.id.komikasiatr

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
import java.util.Calendar
import java.util.Locale

/**
 * KomikAsia (komikasia.com), added 28 Dec 2026 after live verification
 * (impit, VM egress):
 *  - 8.039 titles, SSR cards `.kn-card` (24/page), pagination
 *    /komik/page/N/ and /komik/populer/page/N/
 *  - Latest:  /komik/?sort=latest   Popular: /komik/populer/
 *  - Search:  /cari/?q=<query>&page=N (the /cari/page/N/ links the
 *    site renders carry a double-encoded query and return nothing;
 *    ?page= is the working form, proven page 2 differs)
 *  - Filters: /komik/?genre=<slug,slug>&status=&format=&sort=
 *    (115 genres from the site's own filter form; comma = AND.
 *    Exclusion is not supported server-side -- "genre=action,-fantasy"
 *    returned the same count as include -- so genre is include-only
 *    checkboxes here, never a fake tri-state.)
 *  - Detail:  h1, .kn-dcover img, .kn-dgenres a.chip, .synopsis-body,
 *    info dl.kn-info (Tipe/Status/Pengarang), chapters .ep-grid a.ep
 *    with data-num + Indonesian date text ("19 Des 2026")
 *  - Reader:  img.page on bacamanga-images.*.workers.dev
 *    (/chapter/<slug>/chapter-N/0001-<id>.jpg, long-strip pages)
 *
 * Indonesian chapter text verified visually (Overgeared ch. 352
 * dialogue). Independence: despite the CDN worker name, the pipeline
 * differs from bacamanga.io (different image host/path scheme, page
 * slicing 21 vs 27 pages on the same chapter, KomikAsia a chapter
 * ahead) and from ManhwaIndo (WordPress); no existing source here
 * uses this CDN. versionId = 2, own extension + site-logo icon.
 */
class KomikAsia : HttpSource() {
    init { HostLock.verify() }

    override val name = "KomikAsia"
    override val baseUrl = "https://komikasia.com"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    // ------------------------------------------------------------------
    // Filters (values from the site's own filter form, 28 Dec 2026)
    // ------------------------------------------------------------------

    private class Genre(name: String, val slug: String) : Filter.CheckBox(name)

    private class GenreGroup : Filter.Group<Genre>("Genre", GENRES)

    private class StatusFilter : Filter.Select<String>(
        "Status",
        arrayOf("Semua", "Ongoing", "Tamat", "Hiatus"),
    ) {
        val value: String get() = arrayOf("", "ongoing", "completed", "hiatus")[state]
    }

    private class FormatFilter : Filter.Select<String>(
        "Tipe",
        arrayOf("Semua", "Manga", "Manhwa", "Manhua"),
    ) {
        val value: String get() = arrayOf("", "manga", "manhwa", "manhua")[state]
    }

    private class SortFilter : Filter.Select<String>(
        "Urutkan",
        arrayOf(
            "Bawaan", "Update terbaru", "Rilis terbaru", "Terpopuler",
            "Rating tertinggi", "Judul A-Z", "Judul Z-A", "Tahun terbaru",
        ),
    ) {
        val value: String
            get() = arrayOf(
                "", "latest", "newest", "popular", "rating", "az", "za", "year",
            )[state]
    }

    override fun getFilterList(): FilterList = FilterList(
        SortFilter(),
        StatusFilter(),
        FormatFilter(),
        Filter.Separator(),
        GenreGroup(),
    )

    // ------------------------------------------------------------------
    // Lists
    // ------------------------------------------------------------------

    override suspend fun getPopularManga(page: Int): MangasPage =
        fetchListPage(popularUrl(page), page, emptyIsError = true)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        fetchListPage(browseUrl(page, sort = "latest"), page, emptyIsError = true)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        if (query.isNotBlank()) {
            val url = "$baseUrl/cari/".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .addQueryParameter("page", page.toString())
                .build().toString()
            return fetchListPage(url, page, emptyIsError = false)
        }
        var sort = ""
        var status = ""
        var format = ""
        val genres = mutableListOf<String>()
        filters.forEach { filter ->
            when (filter) {
                is SortFilter -> sort = filter.value
                is StatusFilter -> status = filter.value
                is FormatFilter -> format = filter.value
                is GenreGroup -> filter.state.forEach { genre ->
                    if (genre.state) genres += genre.slug
                }
                else -> Unit
            }
        }
        return fetchListPage(
            browseUrl(page, sort, status, format, genres),
            page,
            emptyIsError = false,
        )
    }

    private fun popularUrl(page: Int): String =
        if (page > 1) "$baseUrl/komik/populer/page/$page/" else "$baseUrl/komik/populer/"

    private fun browseUrl(
        page: Int,
        sort: String = "",
        status: String = "",
        format: String = "",
        genres: List<String> = emptyList(),
    ): String {
        val base = if (page > 1) "$baseUrl/komik/page/$page/" else "$baseUrl/komik/"
        val builder = base.toHttpUrl().newBuilder()
        if (genres.isNotEmpty()) builder.addQueryParameter("genre", genres.joinToString(","))
        if (status.isNotBlank()) builder.addQueryParameter("status", status)
        if (format.isNotBlank()) builder.addQueryParameter("format", format)
        if (sort.isNotBlank()) builder.addQueryParameter("sort", sort)
        return builder.build().toString()
    }

    private suspend fun fetchListPage(url: String, page: Int, emptyIsError: Boolean): MangasPage {
        val doc = fetchDocument(url)
        val items = doc.select("article.kn-card").mapNotNull { card ->
            val link = card.selectFirst(".kn-card-title a[href]")
                ?: card.selectFirst("a.kn-cover[href]")
                ?: return@mapNotNull null
            val href = link.attr("href")
            if (!DETAIL_REGEX.matches(href)) return@mapNotNull null
            val title = link.text().trim()
                .ifBlank { card.selectFirst("img")?.attr("alt")?.trim().orEmpty() }
            if (title.isBlank()) return@mapNotNull null
            SManga.create().apply {
                this.url = href
                this.title = title
                thumbnail_url = card.selectFirst("img")?.attr("abs:src")
                    ?.takeIf { it.startsWith("http") }
            }
        }.distinctBy { it.url }
        if (items.isEmpty() && emptyIsError && page == 1) {
            throw IOException("Tidak ada judul ditemukan / no titles parsed (.kn-card) — $url")
        }
        val hasNext = items.isNotEmpty() && doc.select("a[href]").any { a ->
            a.attr("href").contains("/page/${page + 1}/")
        }
        return MangasPage(items, hasNext)
    }

    // ------------------------------------------------------------------
    // Detail + chapters
    // ------------------------------------------------------------------

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val doc = fetchDocument(baseUrl + manga.url)
        val details = if (fetchDetails) {
            SManga.create().apply {
                url = manga.url
                title = doc.selectFirst("h1")?.text()?.trim()?.ifBlank { null } ?: manga.title
                thumbnail_url = doc.selectFirst(".kn-dcover img")?.attr("abs:src")
                    ?.takeIf { it.startsWith("http") }
                    ?: doc.selectFirst("meta[property=og:image]")?.attr("content")
                        ?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                description = doc.selectFirst(".synopsis-body")?.text()?.trim()
                    ?.ifBlank { null }
                genre = doc.select(".kn-dgenres a.chip")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                    .distinct()
                    .joinToString()
                    .ifBlank { null }
                val info = infoMap(doc)
                author = info["pengarang"]?.ifBlank { null }
                artist = info["ilustrator"]?.ifBlank { null }
                status = parseStatus(info["status"].orEmpty())
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) parseChapters(doc) else chapters
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter ditemukan / no chapters (.ep-grid) — ${manga.url}")
        }
        return SMangaUpdate(details, chapterList)
    }

    private fun infoMap(doc: Document): Map<String, String> {
        val map = mutableMapOf<String, String>()
        doc.select("dl.kn-info > div").forEach { row ->
            val key = row.selectFirst("dt")?.text()?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val value = row.selectFirst("dd")?.text()?.trim().orEmpty()
            if (key.isNotBlank() && value.isNotBlank()) map.putIfAbsent(key, value)
        }
        return map
    }

    private fun parseStatus(raw: String): Int = when {
        raw.contains("tamat", true) || raw.contains("completed", true) -> SManga.COMPLETED
        raw.contains("hiatus", true) -> SManga.ON_HIATUS
        raw.contains("ongoing", true) || raw.contains("berjalan", true) -> SManga.ONGOING
        else -> SManga.UNKNOWN
    }

    private fun parseChapters(doc: Document): List<SChapter> {
        val seen = mutableSetOf<String>()
        val result = mutableListOf<SChapter>()
        for (a in doc.select(".ep-grid a.ep[href]")) {
            val href = a.attr("href")
            if (!CHAPTER_REGEX.matches(href)) continue
            if (!seen.add(href)) continue
            val number = a.attr("data-num").toFloatOrNull()
                ?: CHAPTER_NUM_REGEX.find(href)?.groupValues?.get(1)?.toFloatOrNull()
                ?: -1f
            val label = a.selectFirst("b")?.text()?.trim().orEmpty()
            val subtitle = a.attr("title")
                .substringAfter("–", "")
                .replace(Regex("(?i)^\\s*chapter\\s*[\\d.]+\\s*"), "")
                .trim()
            result += SChapter.create().apply {
                url = href
                name = when {
                    label.isNotBlank() && subtitle.isNotBlank() -> "$label – $subtitle"
                    label.isNotBlank() -> label
                    number >= 0 -> "Chapter " + trimNumber(number)
                    else -> "Chapter"
                }
                chapter_number = number
                date_upload = parseDate(a.selectFirst("small")?.text().orEmpty())
            }
        }
        return result.sortedByDescending { it.chapter_number }
    }

    /** "19 Des 2026" (Indonesian month abbreviations). 0 when unknown. */
    private fun parseDate(raw: String): Long {
        val match = DATE_REGEX.find(raw.trim()) ?: return 0L
        val (day, monthName, year) = match.destructured
        val month = MONTHS[monthName.lowercase(Locale.ROOT)] ?: return 0L
        return Calendar.getInstance().apply {
            clear()
            set(year.toInt(), month, day.toInt())
        }.timeInMillis
    }

    private fun trimNumber(n: Float): String =
        if (n % 1f == 0f) n.toInt().toString() else n.toString()

    // ------------------------------------------------------------------
    // Reader
    // ------------------------------------------------------------------

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        val urls = doc.select("img.page").mapNotNull { img ->
            img.attr("abs:src").takeIf { it.startsWith("http") }
                ?: img.attr("abs:data-src").takeIf { it.startsWith("http") }
        }.distinct()
        if (urls.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images (img.page) — ${chapter.url}")
        }
        return urls.mapIndexed { index, imageUrl -> Page(index, getChapterUrl(chapter), imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document {
        val body = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        if (body.isBlank()) throw IOException("Respons kosong / empty response — $url")
        val doc = Jsoup.parse(body, url)
        if (doc.title().contains("Just a moment", ignoreCase = true) ||
            body.contains("cf-challenge", ignoreCase = true)
        ) {
            throw IOException("Cloudflare challenge — buka situs di browser dulu / open the site in a browser first: $url")
        }
        return doc
    }

    companion object {
        private val DETAIL_REGEX = Regex("^/komik/[^/]+/$")
        private val CHAPTER_REGEX = Regex("^/komik/[^/]+/chapter-[^/]+/$")
        private val CHAPTER_NUM_REGEX = Regex("chapter-([\\d.]+)")
        private val DATE_REGEX = Regex("(\\d{1,2})\\s+([A-Za-z]{3,})\\s+(\\d{4})")
        private val MONTHS = mapOf(
            "jan" to 0, "feb" to 1, "mar" to 2, "apr" to 3, "mei" to 4,
            "jun" to 5, "jul" to 6, "agu" to 7, "sep" to 8, "okt" to 9,
            "nov" to 10, "des" to 11,
        )

        // All 115 genres from the site's filter form (28 Dec 2026).
        private val GENRES = listOf(
            Genre("4-Koma", "4-koma"),
            Genre("Academy", "academy"),
            Genre("Action", "action"),
            Genre("Adaptation", "adaptation"),
            Genre("Adventure", "adventure"),
            Genre("Age Gap", "age-gap"),
            Genre("Animals", "animals"),
            Genre("Apocalypse", "apocalypse"),
            Genre("Beasts", "beasts"),
            Genre("Blacksmith", "blacksmith"),
            Genre("Bodyswap", "bodyswap"),
            Genre("College life", "college-life"),
            Genre("Comedy", "comedy"),
            Genre("Comic", "comic"),
            Genre("Cooking", "cooking"),
            Genre("Crime", "crime"),
            Genre("Crossdressing", "crossdressing"),
            Genre("Dark Fantasy", "dark-fantasy"),
            Genre("Demon", "demon"),
            Genre("Demons", "demons"),
            Genre("Doujinshi", "doujinshi"),
            Genre("Drama", "drama"),
            Genre("Ecchi", "ecchi"),
            Genre("Entertainment", "entertainment"),
            Genre("Fantasy", "fantasy"),
            Genre("Fight", "fight"),
            Genre("Fighting", "fighting"),
            Genre("Full Color", "full-color"),
            Genre("Game", "game"),
            Genre("Gender Bender", "gender-bender"),
            Genre("Genderswap", "genderswap"),
            Genre("Genius", "genius"),
            Genre("Ghosts", "ghosts"),
            Genre("Girls", "girls"),
            Genre("Girls' Love", "girls-love"),
            Genre("Gore", "gore"),
            Genre("Gyaru", "gyaru"),
            Genre("Harem", "harem"),
            Genre("Historical", "historical"),
            Genre("Horror", "horror"),
            Genre("Isekai", "isekai"),
            Genre("Josei", "josei"),
            Genre("Knight", "knight"),
            Genre("Long Strip", "long-strip"),
            Genre("Mafia", "mafia"),
            Genre("Magic", "magic"),
            Genre("Manga", "manga"),
            Genre("Mangatoon", "mangatoon"),
            Genre("Manhwa", "manhwa"),
            Genre("Martial Art", "martial-art"),
            Genre("Martial Arts", "martial-arts"),
            Genre("Mature", "mature"),
            Genre("MC Rebirth", "mc-rebirth"),
            Genre("Mecha", "mecha"),
            Genre("Medical", "medical"),
            Genre("Military", "military"),
            Genre("Monster", "monster"),
            Genre("Monster girls", "monster-girls"),
            Genre("Monsters", "monsters"),
            Genre("Murim", "murim"),
            Genre("Music", "music"),
            Genre("Mystery", "mystery"),
            Genre("Mythology", "mythology"),
            Genre("Office Workers", "office-workers"),
            Genre("One Shot", "one-shot"),
            Genre("Oneshot", "oneshot"),
            Genre("Police", "police"),
            Genre("Psychological", "psychological"),
            Genre("Regression", "regression"),
            Genre("Reincarnation", "reincarnation"),
            Genre("Revenge", "revenge"),
            Genre("Reverse Harem", "reverse-harem"),
            Genre("Rofan", "rofan"),
            Genre("Romance", "romance"),
            Genre("Royalty", "royalty"),
            Genre("School", "school"),
            Genre("School life", "school-life"),
            Genre("Sci-Fi", "sci-fi"),
            Genre("Seinen", "seinen"),
            Genre("Shoujo", "shoujo"),
            Genre("Shoujo Ai", "shoujo-ai"),
            Genre("Shoujo(G)", "shoujog"),
            Genre("Shounen", "shounen"),
            Genre("Shounen Ai", "shounen-ai"),
            Genre("Shounen(B)", "shounenb"),
            Genre("Slice of Life", "slice-of-life"),
            Genre("Slow Life", "slow-life"),
            Genre("Sport", "sport"),
            Genre("Sports", "sports"),
            Genre("Strategy", "strategy"),
            Genre("Super Power", "super-power"),
            Genre("Superhero", "superhero"),
            Genre("Supernatural", "supernatural"),
            Genre("Supranatural", "supranatural"),
            Genre("Survival", "survival"),
            Genre("Sword Fight", "sword-fight"),
            Genre("Sword Master", "sword-master"),
            Genre("Swormanship", "swormanship"),
            Genre("System", "system"),
            Genre("Tess", "tess"),
            Genre("Thriller", "thriller"),
            Genre("Time Travel", "time-travel"),
            Genre("Tragedy", "tragedy"),
            Genre("Trauma", "trauma"),
            Genre("Vampire", "vampire"),
            Genre("Video Games", "video-games"),
            Genre("Villainess", "villainess"),
            Genre("Violence", "violence"),
            Genre("Web Comic", "web-comic"),
            Genre("Webtoon", "webtoon"),
            Genre("Webtoons", "webtoons"),
            Genre("Wuxia", "wuxia"),
            Genre("Xuanhuan", "xuanhuan"),
            Genre("Yaoi", "yaoi"),
            Genre("Yuri", "yuri"),
        )
    }
}
