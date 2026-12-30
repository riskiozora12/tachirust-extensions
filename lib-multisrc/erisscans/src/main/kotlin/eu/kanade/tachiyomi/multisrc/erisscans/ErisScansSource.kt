package eu.kanade.tachiyomi.multisrc.erisscans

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

/**
 * Eris Scans (https://erisscans.com) dedicated parser, 29 Dec 2026.
 *
 * User screenshot 29 Dec 2026: reader "no page images found" on
 * /chapter/663b2e1e47a-663b2f9329c/ and blank cover. Verified live
 * (site is slow, ~35s/page from the VM; impit_tls timed out, plain
 * fetch worked): this custom engine (same family as Asmodeus,
 * cdn.meowing.org) renders covers as background-image divs, not
 * <img>, and reader pages as <img class="lazy w-full myImage"
 * uid="663b2f940fc.avif" src=placeholder>; the site script sets
 * src = https://cdn.meowing.org/uploads/<uid>. The generic engine
 * found neither, hence 0 pages and no cover.
 * Routes verified live 29 Dec 2026:
 *  - Popular: homepage "Trending" section (6 cards), Latest:
 *    homepage "Latest Updates" section (12 cards). Cards are
 *    a[href^=/series/][title] with a background-image cover div;
 *    /series/?genre= links inside cards are not series.
 *  - Search/browse + genre filter (30 Dec 2026, waveF): /series/
 *    lists every series as button[id][title][tags][data-type]
 *    [data-status] (653 cards live; /library only had 401) and
 *    the site filters that list in JS (tagsIntersect: every
 *    selected genre must be in the card's tags JSON, compared
 *    lowercase; server ignores ?genre=, audit waveA 653/653
 *    overlap). Search therefore filters the same 653 cards
 *    locally by title/alt titles and by the selected genre
 *    (trimmed lowercase both sides — site tags carry stray
 *    spaces like " drama"), paginated 24/page. Verified live
 *    via impit_tls: adult 407/653, romance 598, action 3,
 *    josei 538, adult+romance (AND) 371; all 83 site genres
 *    match at least 1 card after trimming. Genre list (83) is
 *    the site's own /series/?genre= dropdown, junk included
 *    (adultd, joseiv, sumt) exactly as the site offers it.
 *  - Detail: /series/<uid>/, h1 title, og:image cover,
 *    "Status ongoing|completed|hiatus", genre links
 *    /series/?genre=..., chapters a[href^=/chapter/] with
 *    title="Chapter N", d="5 hours ago", c="<coins>" (c>1 is a
 *    paid/locked chapter, marked with a lock; 12 chapters on the
 *    screenshot title, chapters 11-12 locked at c=100).
 *  - Reader: img.myImage[uid] -> cdn.meowing.org/uploads/<uid>
 *    (12 pages on the screenshot chapter; first page verified
 *    HTTP 206 image/avif). No pages means locked/login: honest
 *    WebView error, never automated.
 * No User-Agent override so any WebView cookie stays valid.
 * versionId = 2, host-locked, own icon.
 */
abstract class ErisScansSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Eris Scans"
    override val lang = "en"
    override val baseUrl = "https://erisscans.com"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    // Checklist multi 31 Dec 2026: kartu /series/ memuat tags +
    // data-status + data-type; semua genre tercentang harus ada di
    // tags (AND client, adult+romance 371 dari 407/598).
    private class GenreCheck(name: String) : Filter.CheckBox(name)

    private class GenreGroup : Filter.Group<GenreCheck>(
        "Genre",
        GENRES.map { GenreCheck(it.first) },
    ) {
        val values: List<String>
            get() = state.filter { it.state }
                .map { GENRES.first { genre -> genre.first == it.name }.second }
    }

    private class StatusFilter : Filter.Select<String>(
        "Status",
        arrayOf("All", "Ongoing", "Completed", "Hiatus", "Dropped"),
    ) {
        val value: String?
            get() = arrayOf(null, "ongoing", "completed", "hiatus", "dropped")
                .getOrNull(state)
    }

    private class TypeFilter : Filter.Select<String>(
        "Type",
        arrayOf("All", "Manhwa", "Mangatoon", "Manhua", "Comic"),
    ) {
        val value: String?
            get() = arrayOf(null, "manhwa", "mangatoon", "manhua", "comic")
                .getOrNull(state)
    }

    override fun getFilterList(): FilterList = FilterList(
        GenreGroup(), StatusFilter(), TypeFilter(),
    )

    override suspend fun getPopularManga(page: Int): MangasPage =
        sectionPage("Trending", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        sectionPage("Latest Updates", page)

    private suspend fun sectionPage(heading: String, page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val doc = fetchDocument("$baseUrl/")
        val mangas = sectionCards(doc, heading)
        if (mangas.isEmpty()) {
            throw IOException("Tidak ada hasil / no results — $name")
        }
        return MangasPage(mangas, false)
    }

    /** Cards after the <h2> with this text, until the next <h2>. */
    private fun sectionCards(doc: Document, heading: String): List<SManga> {
        val all = doc.body().select("*")
        val start = all.indexOfFirst {
            it.tagName() == "h2" && it.text().trim() == heading
        }
        if (start < 0) return emptyList()
        val cards = mutableListOf<SManga>()
        for (element in all.drop(start + 1)) {
            if (element.tagName() == "h2") break
            if (element.tagName() == "a") {
                cardFromLink(element)?.let { cards.add(it) }
            }
        }
        return cards.distinctBy { it.url }
    }

    private fun cardFromLink(link: Element): SManga? {
        val href = link.attr("href").substringBefore("?")
        if (!href.startsWith("/series/") || href == "/series/" ||
            link.attr("href").contains("?")
        ) {
            return null
        }
        val title = link.attr("title").trim()
            .ifBlank { link.attr("alt").trim() }
        if (title.isBlank()) return null
        return SManga.create().also { manga ->
            manga.title = title
            manga.url = href.removeSuffix("/")
            manga.thumbnail_url = coverFrom(link)
        }
    }

    /** Cover is a background-image div, never an <img>. */
    private fun coverFrom(scope: Element): String? {
        val style = scope.selectFirst("div[style*=background-image]")
            ?.attr("style") ?: return null
        val url = BG_URL_REGEX.find(style)?.groupValues?.get(1)
            ?: return null
        if (!url.startsWith("http")) return null
        // The blurred backdrop uses ?w=5; ask for a real cover.
        return url.substringBefore("?") + "?w=600"
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val genres = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.values.orEmpty()
            .map { it.trim().lowercase() }
        val status = filters.filterIsInstance<StatusFilter>()
            .firstOrNull()?.value
        val type = filters.filterIsInstance<TypeFilter>()
            .firstOrNull()?.value
        val doc = fetchDocument("$baseUrl/series/")
        val q = query.trim().lowercase()
        val cards = doc.select("button[id][title]")
        if (cards.isEmpty()) {
            throw IOException("Tidak ada hasil / no results — $name")
        }
        val all = cards.mapNotNull { button ->
            val link = button.selectFirst("a[href^=/series/]")
                ?: return@mapNotNull null
            val title = button.attr("alt").trim()
                .ifBlank { link.attr("title").trim() }
            if (title.isBlank()) return@mapNotNull null
            // button title carries alternative titles too.
            val haystack = (title + " " + button.attr("title"))
                .lowercase()
            if (q.isNotEmpty() && q !in haystack) {
                return@mapNotNull null
            }
            val tags = button.attr("tags")
                .removeSurrounding("[", "]")
                .split(",")
                .map { it.trim().trim('"').trim() }
                .filter { it.isNotBlank() }
            val tagSet = tags.map { it.lowercase() }.toSet()
            if (!tagSet.containsAll(genres)) {
                return@mapNotNull null
            }
            if (status != null && button.attr("data-status") != status) {
                return@mapNotNull null
            }
            if (type != null && button.attr("data-type") != type) {
                return@mapNotNull null
            }
            SManga.create().also { manga ->
                manga.title = title
                manga.url = link.attr("href").substringBefore("?")
                    .removeSuffix("/")
                manga.thumbnail_url = coverFrom(button)
                manga.genre = tags.joinToString()
                    .takeIf { it.isNotBlank() }
                manga.status = when (button.attr("data-status")) {
                    "ongoing" -> SManga.ONGOING
                    "completed" -> SManga.COMPLETED
                    "hiatus" -> SManga.ON_HIATUS
                    "dropped" -> SManga.CANCELLED
                    else -> SManga.UNKNOWN
                }
            }
        }.distinctBy { it.url }
        // Cards parsed but query/genre matched none: honest empty
        // page, not an error (cards.isEmpty() above is the error).
        if (all.isEmpty()) return MangasPage(emptyList(), false)
        val from = (page - 1) * PAGE_SIZE
        if (from >= all.size) return MangasPage(emptyList(), false)
        val slice = all.subList(from, minOf(from + PAGE_SIZE, all.size))
        return MangasPage(slice, from + PAGE_SIZE < all.size)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url + "/")
        val title = doc.selectFirst("h1")?.text()?.trim()
            ?: throw IOException(
                "Judul tidak ditemukan / title not found — ${manga.url}",
            )
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc
                    .selectFirst("meta[property=og:image]")
                    ?.attr("content")?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.description = doc
                    .selectFirst("meta[name=description]")
                    ?.attr("content")?.trim()
                    ?.substringBefore(" - Eris Scans")
                    ?.takeIf { it.isNotBlank() }
                created.genre = doc.select("a[href*=?genre=]")
                    .map { it.text().trim().trim(',').trim() }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.status = when {
                    doc.body().text().contains("Status completed") ->
                        SManga.COMPLETED
                    doc.body().text().contains("Status hiatus") ->
                        SManga.ON_HIATUS
                    doc.body().text().contains("Status ongoing") ->
                        SManga.ONGOING
                    else -> SManga.UNKNOWN
                }
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select("a[href^=/chapter/][title]").mapNotNull { link ->
                val name = link.attr("title").trim()
                if (name.isBlank()) return@mapNotNull null
                val coins = link.attr("c").toIntOrNull() ?: 0
                SChapter.create().also { chapter ->
                    chapter.url = link.attr("href")
                        .substringBefore("?").removeSuffix("/")
                    chapter.name = if (coins > 1) "🔒 $name" else name
                    chapter.chapter_number = CHAPTER_NUMBER_REGEX
                        .find(name)?.groupValues?.get(1)
                        ?.toFloatOrNull() ?: -1f
                    chapter.date_upload = relativeDate(link.attr("d"))
                }
            }.distinctBy { it.url }
                .sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url + "/")
        // Pages are placeholder imgs; the real file is in uid and
        // the site script loads cdn.meowing.org/uploads/<uid>.
        val images = doc.select("img.myImage[uid]")
            .map { it.attr("uid").trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .map { "https://cdn.meowing.org/uploads/$it" }
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "bab mungkin terkunci/berbayar, buka chapter di " +
                    "WebView / chapter may be locked or paid, open " +
                    "it in WebView: $baseUrl${chapter.url}/",
            )
        }
        return images.mapIndexed { index, url -> Page(index, "", url) }
    }

    override suspend fun getImageUrl(page: Page): String = page.imageUrl!!

    private fun relativeDate(text: String): Long {
        val match = RELATIVE_REGEX.find(text) ?: return 0L
        val amount = match.groupValues[1].toLongOrNull() ?: return 0L
        val unitMs = when (match.groupValues[2]) {
            "minute", "minutes" -> 60_000L
            "hour", "hours" -> 3_600_000L
            "day", "days" -> 86_400_000L
            "week", "weeks" -> 604_800_000L
            "month", "months" -> 2_592_000_000L
            "year", "years" -> 31_536_000_000L
            else -> return 0L
        }
        return System.currentTimeMillis() - amount * unitMs
    }

    override fun getMangaUrl(manga: SManga): String =
        baseUrl + manga.url + "/"

    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url + "/"

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        if (body.contains("Just a moment") &&
            !body.contains("/series/")
        ) {
            throw IOException(
                "Cloudflare meminta verifikasi — buka situs di " +
                    "WebView dulu / open the site in WebView " +
                    "first: $url",
            )
        }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private const val PAGE_SIZE = 24

        // Site /series/?genre= dropdown (83), 30 Dec 2026.
        private val GENRES = listOf(
            "Action" to "action",
            "Adult" to "adult",
            "Adult webtoon" to "adult webtoon",
            "Adultd" to "adultd",
            "Adventure" to "adventure",
            "Affectionate woman" to "affectionate woman",
            "Anthology" to "anthology",
            "Bad woman" to "bad woman",
            "Campus" to "campus",
            "Campus stuff" to "campus stuff",
            "Comedy" to "comedy",
            "Complete" to "complete",
            "Contemporary" to "contemporary",
            "Crime" to "crime",
            "Daily" to "daily",
            "Dark romance" to "dark romance",
            "Drama" to "drama",
            "Drama." to "drama.",
            "Ecchi" to "ecchi",
            "Erotic romance" to "erotic romance",
            "Erotica" to "erotica",
            "Fantasy" to "fantasy",
            "First love" to "first love",
            "Forbidden love" to "forbidden love",
            "Full color" to "full color",
            "Gl" to "gl",
            "Harem" to "harem",
            "Hentai" to "hentai",
            "High water level" to "high water level",
            "Historical" to "historical",
            "Horror" to "horror",
            "Indifferent man" to "indifferent man",
            "Isekai" to "isekai",
            "Joise" to "joise",
            "Josei" to "josei",
            "Joseiv" to "joseiv",
            "Marriage/cohabitation" to "marriage/cohabitation",
            "Married couple" to "married couple",
            "Mater" to "mater",
            "Mature" to "mature",
            "Maturemature" to "maturemature",
            "Misunderstanding/disagreement" to "misunderstanding/disagreement",
            "Modern background" to "modern background",
            "Mystery" to "mystery",
            "Office" to "office",
            "Office romance" to "office romance",
            "Omnibus" to "omnibus",
            "Oriental style" to "oriental style",
            "Period drama" to "period drama",
            "Political marriage" to "political marriage",
            "Possessiveness/exclusivity/jealousy" to "possessiveness/exclusivity/jealousy",
            "Psychological" to "psychological",
            "Pure girl" to "pure girl",
            "Regression" to "regression",
            "Reincarnation" to "reincarnation",
            "Revenge" to "revenge",
            "Reverse harem" to "reverse harem",
            "Romace" to "romace",
            "Romance" to "romance",
            "School life" to "school life",
            "Sci-fi" to "sci-fi",
            "Seducer" to "seducer",
            "Seinen" to "seinen",
            "Short story" to "short story",
            "Shoujo" to "shoujo",
            "Slice of life" to "slice of life",
            "Slice of life." to "slice of life.",
            "Smart guy" to "smart guy",
            "Smut" to "smut",
            "Sports" to "sports",
            "Ssulmanhwa​" to "ssulmanhwa​",
            "Straightforward man" to "straightforward man",
            "Sumt" to "sumt",
            "Super power" to "super power",
            "Supernatural" to "supernatural",
            "Sweet water" to "sweet water",
            "Thriller" to "thriller",
            "Tragedy" to "tragedy",
            "Unrivaled man" to "unrivaled man",
            "Webtoon" to "webtoon",
            "Yuri" to "yuri",
            "Yuri gl" to "yuri gl",
            "짝사랑과 정략결혼 했더니" to "짝사랑과 정략결혼 했더니",
        )
        private val BG_URL_REGEX =
            Regex("""background-image:\s*url\(([^)]+)\)""")
        private val CHAPTER_NUMBER_REGEX =
            Regex("""(\d+(?:\.\d+)?)""")
        private val RELATIVE_REGEX =
            Regex("""(\d+)\s+(minute|minutes|hour|hours|day|days|week|weeks|month|months|year|years)\s+ago""")
    }
}
