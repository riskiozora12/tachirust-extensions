package eu.kanade.tachiyomi.extension.id.koronaxscantr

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
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale

/**
 * KoronaxScan (project.koronaxscan.my.id, Next.js SSR, geo-block ID/MY).
 * Routes verified live 29 Dec 2026 via impit_tls + phone proxy (ID IP):
 * /populer?page=N (16 cards), /update?page=N (18), /tag?tag= (13),
 * /detail/{slug} (metadata + only latest 5 chapters + buttons),
 * /episode/{slug} (ALL chapters, "yyyy/MM/dd Chapter N"),
 * /reader/{slug}/{n} (img alt="Halaman N", _next/image wrapped).
 * Search page is client-side only; the catalogue is tiny (19 series in
 * sitemap), so search filters the /update + /populer union by title.
 * versionId = 2.
 */
class KoronaxScan : HttpSource() {
    init { HostLock.verify() }

    override val name = "KoronaxScan"
    override val baseUrl = "https://project.koronaxscan.my.id"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    // No mutable mode flag: popular/latest/search run on concurrent
    // coroutines and a shared var raced between tabs (audit
    // EXT-B1-005, 28 Dec 2026). Mode is a plain parameter now.

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    private class GenreFilter : Filter.Select<String>("Genre", GENRE_NAMES) {
        val value: String get() = GENRE_VALUES[state]
    }

    override fun getFilterList(): FilterList = FilterList(GenreFilter())

    override suspend fun getPopularManga(page: Int): MangasPage =
        browse(page, "", "", popular = true)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        browse(page, "", "", popular = false)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        var genre = ""
        filters.forEach { if (it is GenreFilter) genre = it.value }
        return browse(page, query, genre, popular = false)
    }

    private fun listUrl(page: Int, genre: String, popular: Boolean): String = when {
        genre.isNotBlank() -> "$baseUrl/tag?tag=" + enc(genre) + "&page=$page"
        popular -> "$baseUrl/populer?page=$page"
        else -> "$baseUrl/update?page=$page"
    }

    private suspend fun browse(page: Int, query: String, genre: String, popular: Boolean): MangasPage {
        if (query.isNotBlank()) {
            // /search is client-side (no SSR results). Catalogue is tiny,
            // so filter the update+populer union (or the genre page).
            if (page > 1) return MangasPage(emptyList(), false)
            // Fetch every listing page (catalogue is tiny, 19 series:
            // /update 18+1, /populer 16+3) so search also finds titles
            // that only sit on page 2, e.g. One Punch-Man (Webcomic).
            val docs = mutableListOf<Document>()
            val routes = if (genre.isNotBlank()) listOf(false) else listOf(false, true)
            for (popular in routes) {
                var p = 1
                while (p <= 10) {
                    val doc = fetchDocument(listUrl(p, genre, popular))
                    docs += doc
                    val more = doc.select("a[href]").any {
                        it.attr("href").contains("page=${p + 1}")
                    }
                    if (!more) break
                    p++
                }
            }
            val seen = mutableSetOf<String>()
            val mangas = docs.flatMap { parseCards(it) }
                .filter { seen.add(it.url) }
                .filter { it.title.contains(query, ignoreCase = true) }
            return MangasPage(mangas, false)
        }
        val doc = fetchDocument(listUrl(page, genre, popular))
        val mangas = parseCards(doc)
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Tidak ada komik ditemukan / no manga found — $name")
        }
        val hasNext = mangas.isNotEmpty() && doc.select("a[href]").any { a ->
            val href = a.attr("href")
            href.contains("page=${page + 1}")
        }
        return MangasPage(mangas, hasNext)
    }

    private fun parseCards(doc: Document): List<SManga> {
        val seen = mutableSetOf<String>()
        val result = mutableListOf<SManga>()
        for (a in doc.select("a[href]")) {
            val path = pathOf(a.attr("abs:href").ifBlank { a.attr("href") })
            if (!DETAIL_REGEX.matches(path)) continue
            val slug = path.trim('/').substringAfterLast('/')
            if (RESERVED_REGEX.matches(slug)) continue
            if (!seen.add(path)) continue
            val img = a.selectFirst("img") ?: a.parents().take(3)
                .firstNotNullOfOrNull { it.selectFirst("img") }
            val title = cleanTitle(
                img?.attr("alt")?.ifBlank { null }
                    ?: a.attr("title").ifBlank { null }
                    ?: a.text(),
            )
            if (title.isBlank()) continue
            result += SManga.create().apply {
                url = path
                this.title = title
                thumbnail_url = img?.let { imageUrl(it) }
            }
        }
        return result
    }

    private fun cleanTitle(raw: String): String {
        var t = raw.replace(Regex("\\s+"), " ").trim()
        t = t.removePrefix("Komik ").removePrefix("Baca ")
        // Card text often appends chapter/rating info after the title.
        t = t.split(Regex("(?i)\\bchapter\\s+\\d")).first().trim()
        return t
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val details = if (fetchDetails) {
            SManga.create().apply {
                url = manga.url
                title = doc.select("h1").map { it.text().trim() }
                    .firstOrNull { it.isNotBlank() && !it.equals(name, true) }
                    ?.let { cleanTitle(it) } ?: manga.title
                thumbnail_url = doc.selectFirst("meta[property=og:image]")?.attr("content")
                    ?.ifBlank { null }
                    ?: doc.select("img").firstOrNull {
                        val s = imageUrl(it) ?: ""
                        s.isNotBlank() && !PAGE_EXCLUDE.containsMatchIn(s)
                    }?.let { imageUrl(it) }
                    ?: manga.thumbnail_url
                val metaDesc = doc.selectFirst("meta[name=description]")?.attr("content")
                    ?.trim().orEmpty()
                val bodyDesc = doc.select("p").map { it.text().trim() }
                    .filter { it.length > 80 }.maxByOrNull { it.length }.orEmpty()
                description = bodyDesc.ifBlank { metaDesc }.ifBlank { null }
                genre = doc.select("a[href]").filter { a ->
                    val h = a.attr("href")
                    (h.contains("genre", true) || h.contains("/tag", true)) &&
                        a.text().trim().length in 2..30
                }.map { it.text().trim() }.distinct().joinToString().ifBlank { null }
                val text = doc.body()?.text().orEmpty()
                author = Regex("(?i)(?:penulis|author|pengarang)\\s*[:：]\\s*([^·|]{2,60})")
                    .find(text)?.groupValues?.get(1)?.trim()?.ifBlank { null }
                status = when {
                    text.contains("Completed", true) || text.contains("Tamat", true) -> SManga.COMPLETED
                    text.contains("Hiatus", true) -> SManga.ON_HIATUS
                    text.contains("Ongoing", true) || text.contains("Berjalan", true) ||
                        text.contains("Sedang Berjalan", true) -> SManga.ONGOING
                    else -> SManga.UNKNOWN
                }
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            // Detail SSR only carries the latest 5 chapters plus
            // "Baca Chapter 1/Terbaru" buttons (screenshot 29 Dec 2026:
            // 6 mangled names, 4+ chapters missing, no dates). The full
            // list lives at /episode/<slug>.
            val slug = manga.url.trim('/').substringAfterLast('/')
            // /episode SSR anchors only carry the first 20 chapters
            // ("Muat lebih banyak" is client-side slice(0,20)); the full
            // list is in the RSC payload as escaped JSON objects with
            // chapter_number/title/isPremium/createdAt (Yotaka: 41 rows
            // vs 20 anchors, screenshot 29 Dec 2026 35 missing).
            val episodeHtml = runCatching {
                fetchRaw("$baseUrl/episode/$slug")
            }.getOrNull()
            val fromPayload = episodeHtml?.let { parseChaptersPayload(it, slug) }.orEmpty()
            val fromAnchors = episodeHtml?.let {
                parseChapters(Jsoup.parse(it, "$baseUrl/episode/$slug"))
            }.orEmpty()
            val merged = LinkedHashMap<String, SChapter>()
            (fromPayload + fromAnchors + parseChapters(doc)).forEach {
                merged.putIfAbsent(it.url, it)
            }
            merged.values.sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter ditemukan / no chapters — ${manga.url}")
        }
        return SMangaUpdate(details, chapterList)
    }

    private fun parseChapters(doc: Document): List<SChapter> {
        val seen = mutableSetOf<String>()
        val result = mutableListOf<SChapter>()
        for (a in doc.select("a[href]")) {
            val path = pathOf(a.attr("abs:href").ifBlank { a.attr("href") })
            if (!CHAPTER_REGEX.matches(path)) continue
            if (!seen.add(path)) continue
            val number = Regex("(?i)chapter[- ]?(\\d+(?:\\.\\d+)?)").find(path)
                ?.groupValues?.get(1)?.toFloatOrNull()
                ?: Regex("(?i)chapter\\s+(\\d+(?:\\.\\d+)?)").find(a.text())
                    ?.groupValues?.get(1)?.toFloatOrNull()
                ?: path.trim('/').substringAfterLast('/').toFloatOrNull()
                ?: -1f
            // Anchor text carries the date ("2026/12/28 Chapter 8.2" on
            // /episode, "28 Des 2026 Chapter 8.2" on detail) or button
            // words ("Baca Chapter Terbaru Ch 8.2"). Never use it as the
            // name: name is always "Chapter N" from the URL number, and
            // the date becomes date_upload (was unset = "Hari Ini").
            val label = a.text().replace(Regex("\\s+"), " ").trim()
            result += SChapter.create().apply {
                url = path
                name = if (number >= 0) "Chapter " + trimNumber(number) else "Chapter"
                chapter_number = number
                date_upload = parseChapterDate(label)
            }
        }
        return result.sortedByDescending { it.chapter_number }
    }

    private fun parseChaptersPayload(html: String, slug: String): List<SChapter> {
        val result = mutableListOf<SChapter>()
        for (m in CHAPTER_PAYLOAD_REGEX.findAll(html)) {
            val number = m.groupValues[1].toFloatOrNull() ?: continue
            val title = m.groupValues[3]
                .replace("\\\\\"", "\"").replace("\\\\", "\\").trim()
            val premium = m.groupValues[4] == "true"
            val isoDate = m.groupValues[5].substringBefore("T")
            result += SChapter.create().apply {
                url = "/reader/$slug/" + trimNumber(number)
                name = "Chapter " + trimNumber(number) +
                    (if (title.isNotBlank()) " - $title" else "") +
                    (if (premium) " \uD83D\uDD12" else "")
                chapter_number = number
                date_upload = parseChapterDate(isoDate.replace("-", "/"))
            }
        }
        return result.distinctBy { it.url }
            .sortedByDescending { it.chapter_number }
    }

    private fun parseChapterDate(label: String): Long {
        val iso = Regex("(\\d{4})/(\\d{1,2})/(\\d{1,2})").find(label)
        if (iso != null) {
            val (y, m, d) = iso.destructured
            return epochDay(y.toInt(), m.toInt(), d.toInt())
        }
        val id = Regex("(\\d{1,2})\\s+([A-Za-z]{3,})\\s+(\\d{4})").find(label)
        if (id != null) {
            val month = ID_MONTHS[id.groupValues[2].take(3).lowercase(Locale.ROOT)]
            if (month != null) {
                return epochDay(id.groupValues[3].toInt(), month, id.groupValues[1].toInt())
            }
        }
        return 0L
    }

    private fun epochDay(year: Int, month: Int, day: Int): Long {
        val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Jakarta"))
        cal.clear()
        cal.set(year, month - 1, day)
        return cal.timeInMillis
    }

    private fun trimNumber(n: Float): String =
        if (n % 1f == 0f) n.toInt().toString() else n.toString()

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        val pageImgs = doc.select("img[alt^=Halaman]")
            .ifEmpty { doc.select("img") }
        val urls = pageImgs.mapNotNull { imageUrl(it) }
            .filter { it.startsWith("http") && !PAGE_EXCLUDE.containsMatchIn(it) }
            .distinct()
        if (urls.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        return urls.mapIndexed { index, imageUrl -> Page(index, getChapterUrl(chapter), imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchRaw(url: String): String = try {
        client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    private suspend fun fetchDocument(url: String): Document =
        Jsoup.parse(fetchRaw(url), url)

    private fun imageUrl(img: Element): String? {
        val candidates = listOf(
            img.attr("abs:data-src"), img.attr("abs:data-lazy-src"),
            img.attr("abs:src"),
            img.attr("srcset").split(",").firstOrNull()?.trim()?.substringBefore(" ")
                ?.let { if (it.startsWith("http")) it else baseUrl + it } ?: "",
        )
        val picked = candidates.firstOrNull {
            it.isNotBlank() && !it.startsWith("data:") &&
                !it.contains("logo", true) && !it.contains("avatar", true)
        } ?: return null
        // Next.js image optimizer wrapper: /_next/image?url=<enc>&w=&q=
        // Serve the original file instead of the resized proxy copy.
        if (picked.contains("/_next/image?")) {
            val encoded = picked.substringAfter("url=", "").substringBefore("&")
            if (encoded.isNotBlank()) {
                val decoded = java.net.URLDecoder.decode(encoded, "UTF-8")
                if (decoded.startsWith("http")) return decoded
            }
        }
        return picked
    }

    private fun pathOf(url: String): String {
        val noQuery = url.substringBefore("?").substringBefore("#")
        return if (noQuery.startsWith("http")) {
            "/" + noQuery.removePrefix("https://").removePrefix("http://")
                .substringAfter("/", "")
        } else {
            noQuery
        }
    }

    private fun enc(text: String): String =
        URLEncoder.encode(text, "UTF-8").replace("+", "%20")

    companion object {
        private val DETAIL_REGEX = Regex("^/detail/[^/]+$")
        private val CHAPTER_REGEX = Regex("^/reader/[^/]+/[^/]+$")
        // Escaped RSC JSON: \"chapter_number\":41,\"title\":null,
        // \"isPremium\":false,...\"createdAt\":\"2026-12-25T...\"
        private val CHAPTER_PAYLOAD_REGEX = Regex(
            """chapter_number\\{0,2}":([0-9]+(?:\.[0-9]+)?),\\{0,2}"title\\{0,2}":(null|\\{0,2}"(.*?)\\{0,2}"),\\{0,2}"isPremium\\{0,2}":(true|false)[^}]*?\\{0,2}"createdAt\\{0,2}":\\{0,2}"([^\\"]+)""",
        )
        private val RESERVED_REGEX = Regex("(?i)a^")
        private val PAGE_EXCLUDE = Regex("(?i)logo|avatar|dmca")
        private val ID_MONTHS = mapOf(
            "jan" to 1, "feb" to 2, "mar" to 3, "apr" to 4, "mei" to 5,
            "jun" to 6, "jul" to 7, "agu" to 8, "sep" to 9, "okt" to 10,
            "nov" to 11, "des" to 12,
        )
        private val GENRE_NAMES = arrayOf("Semua", "Action", "Adult", "Comedy", "Drama", "Fantasy", "Harem", "Magic", "Monster Girls", "Romance", "Seinen", "Shounen", "Slice of Life", "Supernatural")
        private val GENRE_VALUES = arrayOf("", "Action", "Adult", "Comedy", "Drama", "Fantasy", "Harem", "Magic", "Monster Girls", "Romance", "Seinen", "Shounen", "Slice of Life", "Supernatural")
    }
}
