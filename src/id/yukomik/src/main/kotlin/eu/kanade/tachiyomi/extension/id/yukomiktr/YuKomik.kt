package eu.kanade.tachiyomi.extension.id.yukomiktr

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
import java.util.TimeZone

/**
 * YuKomik (https://v1.yukomik.com): Indonesian custom Qwik SSR site,
 * live-tested 27 Dec 2026:
 *  - Latest: GET /?page=N ; Popular: GET /popular/
 *  - Search: GET /search/?search=... ; Genre: GET /tax/genre/{slug}/
 *    (the site genre list has 500+ junk tags; a curated subset is used)
 *  - Type lists: GET /type/manga|manhwa|manhua/ , /comic-list/
 *  - Cards: a[href^=/{manga,manhwa,manhua,comic}/]; latest cards carry
 *    an h3 title inside the anchor, popular/genre cards split image and
 *    title anchors (title in h2, cover img alt = series name) — the
 *    parser must accept both or Jelajahi (popular) comes back empty
 *    (user screenshot 27 Dec 2026 night).
 *  - Popular pagination is cumulative SSR: ?page=N returns the first
 *    18*N cards, so page N is sliced out of the cumulative list.
 *  - Detail: GET /{type}/{slug}/ — h1, a[href^=/tax/genre/] genre chips
 *    (junk chips "18+ 18+" and "Genre List" dropped), "Author" info row.
 *    Chapter anchors only carry chapter 1 + the latest 15, so the full
 *    list comes from the JSON-LD hasPart entries (url + datePublished,
 *    verified 29 Dec 2026: Academy's Genius Swordmaster 168 chapters,
 *    anchors alone showed 16 = "152 bab hilang" on the phone).
 *  - Reader: GET /{type}/{slug}/chapter-{n}/ — #readerarea img.imgku
 * Cover/page images are signed imgkomik.xyz URLs served in the HTML.
 * versionId = 2. Own extension + site icon
 * (v1.yukomik.com/android-icon-192x192.png from manifest.json).
 */
class YuKomik : HttpSource() {
    init { HostLock.verify() }

    override val name = "YuKomik"
    override val baseUrl = "https://v1.yukomik.com"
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
        arrayOf("Semua", "Manga", "Manhwa", "Manhua", "Comic"),
    ) {
        val value: String get() = arrayOf("", "manga", "manhwa", "manhua", "comic")[state]
    }

    override fun getFilterList(): FilterList = FilterList(
        TypeFilter(),
        Filter.Separator(),
        GenreGroup(GENRES),
    )

    override suspend fun getPopularManga(page: Int): MangasPage {
        val url = if (page > 1) "$baseUrl/popular/?page=$page" else "$baseUrl/popular/"
        val all = parseCards(fetchDocument(url))
        if (page == 1 && all.isEmpty()) {
            throw IOException("Tidak ada hasil / no results — $url")
        }
        // Cumulative SSR: ?page=2 holds cards 1..36, ?page=3 holds
        // 1..54 (verified 27 Dec 2026). Slice this page's 18 out so
        // the app does not show the earlier pages again. If the site
        // ever switches to plain 18-per-page, all.size stays <= 18
        // and the list is returned untouched.
        val mangas = if (all.size > POPULAR_PAGE_SIZE) {
            all.drop((page - 1) * POPULAR_PAGE_SIZE).take(POPULAR_PAGE_SIZE)
        } else {
            all
        }
        val hasNext = mangas.isNotEmpty() &&
            (all.size >= page * POPULAR_PAGE_SIZE)
        return MangasPage(mangas, hasNext)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listPage("$baseUrl/?page=$page", page)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        var type = ""
        val included = mutableListOf<String>()
        val excluded = mutableSetOf<String>()
        filters.forEach { filter ->
            when (filter) {
                is TypeFilter -> type = filter.value
                is GenreGroup -> filter.state.forEach { g ->
                    when (g.state) {
                        Filter.TriState.STATE_INCLUDE -> included += g.slug
                        Filter.TriState.STATE_EXCLUDE -> excluded += g.name.lowercase(Locale.ROOT)
                    }
                }
                else -> Unit
            }
        }
        val genre = included.firstOrNull().orEmpty()
        val extraGenres = included.drop(1)
        // EXT17-01: genre page + title filter when both given
        val url = when {
            query.isNotBlank() && genre.isBlank() -> "$baseUrl/search/".toHttpUrl().newBuilder()
                .addQueryParameter("search", query)
                .apply { if (page > 1) addQueryParameter("page", page.toString()) }
                .build().toString()
            genre.isNotBlank() ->
                "$baseUrl/tax/genre/$genre/" + if (page > 1) "?page=$page" else ""
            type == "comic" -> "$baseUrl/comic-list/" + if (page > 1) "?page=$page" else ""
            type.isNotBlank() -> "$baseUrl/type/$type/" + if (page > 1) "?page=$page" else ""
            else -> "$baseUrl/?page=$page"
        }
        // Type/genre/search lists use the same h2 cards and the same
        // cumulative ?page=N SSR as popular; only the home fallback
        // (latest) is a plain list.
        val result = listPage(url, page, cumulative = url != "$baseUrl/?page=$page")
        if (excluded.isEmpty() && extraGenres.isEmpty() && query.isBlank()) return result
        return MangasPage(
            result.mangas.filter { manga ->
                val genres = manga.genre.orEmpty().split(",")
                    .map { it.trim().lowercase(Locale.ROOT).replace(' ', '-') }
                genres.none { it.replace('-', ' ') in excluded } &&
                    (extraGenres.isEmpty() || genres.containsAll(extraGenres)) &&
                    (query.isBlank() || genre.isBlank() || manga.title.contains(query.trim(), true)) &&
                    (type.isBlank() || query.isBlank() || manga.url.startsWith("/$type/"))
            },
            result.hasNextPage,
        )
    }

    private suspend fun listPage(
        url: String,
        page: Int,
        cumulative: Boolean = false,
    ): MangasPage {
        val doc = fetchDocument(url)
        val all = parseCards(doc)
        if (page == 1 && all.isEmpty()) {
            throw IOException("Tidak ada hasil / no results — $url")
        }
        val mangas = if (cumulative && all.size > POPULAR_PAGE_SIZE) {
            all.drop((page - 1) * POPULAR_PAGE_SIZE).take(POPULAR_PAGE_SIZE)
        } else {
            all
        }
        val hasNext = doc.select("a[href]").any { a ->
            Regex("[?&]page=(\\d+)").find(a.attr("href"))
                ?.groupValues?.get(1)?.toIntOrNull() == page + 1
        } || all.size > page * POPULAR_PAGE_SIZE
        return MangasPage(mangas, hasNext) // EXT17-06: raw cumulative count decides
    }

    private fun parseCards(doc: Document): List<SManga> =
        doc.select(
            "a[href^=/manga/], a[href^=/manhwa/], a[href^=/manhua/], a[href^=/comic/]",
        ).mapNotNull { a ->
            val href = a.attr("href")
            // Series links only: /{type}/{slug}/ (no chapter segment).
            if (href.trim('/').split('/').size != 2) return@mapNotNull null
            // Latest cards: h3 inside the anchor. Popular/genre cards:
            // image anchor (img alt = series name, badge text is the
            // type) + separate title anchor inside an h2. Accept all
            // three, never the badge text.
            val title = a.selectFirst("h3, h2")?.text()?.trim().orEmpty()
                .ifBlank { a.selectFirst("img")?.attr("alt")?.trim().orEmpty() }
                .ifBlank {
                    if (a.parent()?.tagName() in listOf("h2", "h3")) {
                        a.text().trim()
                    } else {
                        ""
                    }
                }
            if (title.isBlank()) return@mapNotNull null
            SManga.create().also { created ->
                created.url = href
                created.title = title
                created.thumbnail_url = a.selectFirst("img")?.let { img ->
                    img.absUrl("src").ifBlank { img.absUrl("data-src") }
                }?.ifBlank { null }
                // P7-110: first path segment is series type, not genre.
                created.genre = a.parents().take(3)
                    .firstNotNullOfOrNull { parent ->
                        parent.select("a[href^=/tax/genre/]")
                            .mapNotNull { cleanGenre(it.attr("href"), it.text()) }
                            .joinToString()
                            .ifBlank { null }
                    }
            }
        }
            // Image + title anchors duplicate each series; keep the
            // copy that carries the cover.
            .groupBy { it.url }
            .values
            .map { copies -> copies.firstOrNull { it.thumbnail_url != null } ?: copies.first() }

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
            if (heading.isBlank()) {
                throw IOException("Detail tidak ditemukan / series not found — ${manga.url}")
            }
            val bodyText = doc.body().text()
            SManga.create().also { created ->
                created.url = manga.url
                created.title = heading
                created.thumbnail_url = doc.selectFirst("meta[property=og:image]")
                    ?.attr("content")?.ifBlank { null }
                    ?: doc.select("img").firstOrNull {
                        it.absUrl("src").contains("imgkomik")
                    }?.absUrl("src")?.ifBlank { null }
                    ?: manga.thumbnail_url
                created.author = Regex("Author\\s+(.+?)\\s+(?:Total Chapters|Chapters|Views)")
                    .find(bodyText)?.groupValues?.get(1)?.trim()?.ifBlank { null }
                created.description = doc.select("p").map { it.text().trim() }
                    .filter { it.length > 80 }
                    .maxByOrNull { it.length }
                created.genre = doc.select("a[href^=/tax/genre/]")
                    .mapNotNull { cleanGenre(it.attr("href"), it.text()) }
                    .distinct().joinToString().ifBlank { null }
                created.status = parseStatus(bodyText)
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            // Anchors only render chapter 1 + the latest 15; the full
            // list lives in the JSON-LD hasPart entries. Merge both,
            // own-slug only, newest first.
            val fromJsonLd = doc.select("script[type=application/ld+json]")
                .flatMap { script ->
                    Regex(
                        Regex.escape(manga.url) +
                            "chapter-([0-9]+(?:\\.[0-9]+)?)/\"\\s*,\\s*\"datePublished\"\\s*:\\s*\"([^\"]+)\"",
                    ).findAll(script.data()).mapNotNull { match ->
                        val number = match.groupValues[1].toFloatOrNull()
                            ?: return@mapNotNull null
                        SChapter.create().also { created ->
                            created.url = manga.url +
                                "chapter-${match.groupValues[1]}/"
                            created.name = "Chapter ${trimNumber(number)}"
                            created.chapter_number = number
                            created.date_upload = parseIsoDate(match.groupValues[2])
                        }
                    }.toList()
                }
            val fromAnchors = doc.select("a[href*=/chapter-]").mapNotNull { a ->
                val href = a.attr("href")
                if (!href.startsWith(manga.url + "chapter-")) return@mapNotNull null
                val number = Regex("chapter-([0-9]+(?:\\.[0-9]+)?)")
                    .find(href)?.groupValues?.get(1)?.toFloatOrNull()
                if (href.isBlank() || number == null) return@mapNotNull null
                SChapter.create().also { created ->
                    created.url = href
                    created.name = "Chapter ${trimNumber(number)}"
                    created.chapter_number = number
                    created.date_upload = parseRelativeDate(a.text())
                }
            }
            (fromJsonLd + fromAnchors)
                .distinctBy { it.url }
                .sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter ditemukan / no chapters — ${manga.url}")
        }
        return SMangaUpdate(details, chapterList)
    }

    /** Drops junk chips: "Genre List" (/tax/genre/) and "18+ 18+". */
    private fun cleanGenre(href: String, text: String): String? {
        val name = text.trim().replace(Regex("\\s+"), " ")
        if (name.isBlank() || href.trimEnd('/') == "/tax/genre") return null
        if (name == "Genre List") return null
        if (Regex("^(18\\+\\s*)+$").matches(name)) return null
        return name
    }

    /** JSON-LD datePublished, e.g. "2026-12-22T19:00:07.450Z". */
    private fun parseIsoDate(text: String): Long {
        for (pattern in listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
        )) {
            try {
                val format = SimpleDateFormat(pattern, Locale.US)
                format.timeZone = TimeZone.getTimeZone("UTC")
                return format.parse(text)?.time ?: 0L
            } catch (e: Exception) {
                // try the next pattern
            }
        }
        return 0L
    }

    private fun trimNumber(value: Float): String =
        if (value % 1f == 0f) value.toInt().toString() else value.toString()

    private fun parseStatus(text: String): Int = when {
        text.contains("on-going", true) || text.contains("ongoing", true) -> SManga.ONGOING
        text.contains("completed", true) || text.contains("tamat", true) -> SManga.COMPLETED
        text.contains("hiatus", true) -> SManga.ON_HIATUS
        else -> SManga.UNKNOWN
    }

    /** "1 mgg lalu", "2 hari lalu", "3 jam lalu", "4 thn lalu", "5 bln lalu". */
    private fun parseRelativeDate(text: String): Long {
        val match = Regex("(\\d+)\\s*(mnt|menit|jam|hari|mgg|minggu|bln|bulan|thn|tahun)\\s*lalu")
            .find(text.lowercase(Locale.ROOT)) ?: return 0L
        val amount = match.groupValues[1].toLongOrNull() ?: return 0L
        val unitMs = when (match.groupValues[2]) {
            "mnt", "menit" -> 60_000L
            "jam" -> 3_600_000L
            "hari" -> 86_400_000L
            "mgg", "minggu" -> 604_800_000L
            "bln", "bulan" -> 2_592_000_000L
            else -> 31_536_000_000L
        }
        return System.currentTimeMillis() - amount * unitMs
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        val urls = doc.select("#readerarea img, .readerarea img, img.imgku")
            .mapNotNull { img ->
                img.absUrl("src").ifBlank { img.absUrl("data-src") }.ifBlank { null }
            }
            .filter { !it.contains("banner") && !it.contains("favicon") }
            .distinct()
        if (urls.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        return urls.mapIndexed { index, imageUrl -> Page(index, getChapterUrl(chapter), imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
        Jsoup.parse(body, url)
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private const val POPULAR_PAGE_SIZE = 18

        // Curated subset of /tax/genre/ (500+ tags on site), 27 Dec 2026.
        private val GENRES = listOf(
            "Action" to "action", "Adult" to "adult", "Adventure" to "adventure",
            "Comedy" to "comedy", "Drama" to "drama", "Ecchi" to "ecchi",
            "Fantasy" to "fantasy", "Harem" to "harem", "Historical" to "historical",
            "Horror" to "horror", "Isekai" to "isekai", "Josei" to "josei",
            "Magic" to "magic", "Martial Arts" to "martial-arts",
            "Mature" to "mature", "Mecha" to "mecha", "Murim" to "murim",
            "Mystery" to "mystery", "Psychological" to "psychological",
            "Reincarnation" to "reincarnation", "Romance" to "romance",
            "School Life" to "school-life", "Sci-fi" to "sci-fi",
            "Seinen" to "seinen", "Shoujo" to "shoujo", "Shounen" to "shounen",
            "Slice of Life" to "slice-of-life", "Smut" to "smut",
            "Sports" to "sports", "Supernatural" to "supernatural",
            "Thriller" to "thriller", "Wuxia" to "wuxia", "Yaoi" to "yaoi",
            "Yuri" to "yuri",
        )
    }
}
