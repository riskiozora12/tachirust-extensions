package eu.kanade.tachiyomi.multisrc.erisscans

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
 *  - Search/browse: /library lists every series as
 *    button[id][title][tags] (401 cards; the site search form
 *    GET /series/?q= returns the same list and filters in JS),
 *    so search filters that list by title/alt titles locally,
 *    paginated 24/page.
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

    override fun getFilterList(): FilterList = FilterList()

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
        val doc = fetchDocument("$baseUrl/library")
        val q = query.trim().lowercase()
        val all = doc.select("button[id][title]").mapNotNull { button ->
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
            SManga.create().also { manga ->
                manga.title = title
                manga.url = link.attr("href").substringBefore("?")
                    .removeSuffix("/")
                manga.thumbnail_url = coverFrom(button)
                manga.genre = button.attr("tags")
                    .removeSurrounding("[", "]")
                    .split(",")
                    .map { it.trim().trim('"') }
                    .filter { it.isNotBlank() }
                    .joinToString()
                    .takeIf { it.isNotBlank() }
                manga.status = when (button.attr("data-status")) {
                    "ongoing" -> SManga.ONGOING
                    "completed" -> SManga.COMPLETED
                    "hiatus" -> SManga.ON_HIATUS
                    else -> SManga.UNKNOWN
                }
            }
        }.distinctBy { it.url }
        if (all.isEmpty() && page == 1) {
            throw IOException("Tidak ada hasil / no results — $name")
        }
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
        private val BG_URL_REGEX =
            Regex("""background-image:\s*url\(([^)]+)\)""")
        private val CHAPTER_NUMBER_REGEX =
            Regex("""(\d+(?:\.\d+)?)""")
        private val RELATIVE_REGEX =
            Regex("""(\d+)\s+(minute|minutes|hour|hours|day|days|week|weeks|month|months|year|years)\s+ago""")
    }
}
