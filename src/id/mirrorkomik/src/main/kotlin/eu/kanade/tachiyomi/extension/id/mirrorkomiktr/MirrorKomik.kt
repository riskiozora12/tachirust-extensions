package eu.kanade.tachiyomi.extension.id.mirrorkomiktr

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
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
import java.util.Locale

/**
 * MirrorKomik: Indonesian MIXED CodeIgniter source cloning MangaThemesia
 * markup. Live-tested 27 Dec 2026:
 *  - Latest: GET /list-update?page_komik_info=N (a.komik-card cards)
 *  - Search: GET /cari?s=<query> (.bsx cards); genre: GET /genre/<Name>
 *    (.bsx cards, genre names capitalised in the URL)
 *  - Detail: /manga/<slug> (also /manhwa/, /manhua/), h1.entry-title,
 *    .entry-content synopsis, .mgen a genres, #chapterlist li with
 *    /chapter/<slug>-<id>-<n> links (37 chapters proven)
 *  - Reader: /chapter/... redirected to /login from the build VM
 *    (login-walled there); the parser reads the standard
 *    #readerarea/ts_reader images and errors honestly on the login wall,
 *    to be verified on the user's phone.
 * Icon: site favicon (MK logo). versionId = 2.
 */
class MirrorKomik : HttpSource() {
    init { HostLock.verify() }

    override val name = "MirrorKomik"
    override val baseUrl = "https://mirrorkomik.info"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    private class GenreFilter(name: String) : Filter.TriState(name)
    private class GenreGroup(genres: List<String>) :
        Filter.Group<GenreFilter>("Genre", genres.map { GenreFilter(it) })

    override fun getFilterList(): FilterList = FilterList(GenreGroup(GENRES))

    override suspend fun getPopularManga(page: Int): MangasPage =
        parseBsx(fetchDocument("$baseUrl/cari?s="), page)

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val doc = fetchDocument("$baseUrl/list-update?page_komik_info=$page")
        val mangas = doc.select("a.komik-card[href]").mapNotNull { card ->
            val href = card.absUrl("href").ifBlank { card.attr("href") }
            val title = card.selectFirst(".komik-info, h3, h2")?.text()?.trim()
                ?.lines()?.firstOrNull()?.trim()
                ?: card.selectFirst("img")?.attr("alt")?.trim()
                ?: return@mapNotNull null
            if (title.isBlank() || !SERIES_REGEX.containsMatchIn(href)) return@mapNotNull null
            SManga.create().also { created ->
                created.url = pathOf(href)
                created.title = title
                created.thumbnail_url = card.selectFirst("img")?.let { imgOf(it) }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty()) return parseBsx(doc, page)
        return MangasPage(mangas, mangas.size >= 15)
    }

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        var genre = ""
        val excluded = mutableSetOf<String>()
        filters.forEach { filter ->
            if (filter is GenreGroup) {
                filter.state.forEach { g ->
                    when (g.state) {
                        Filter.TriState.STATE_INCLUDE -> if (genre.isBlank()) genre = g.name
                        Filter.TriState.STATE_EXCLUDE -> excluded += g.name.lowercase(Locale.ROOT)
                    }
                }
            }
        }
        val url = when {
            query.isNotBlank() -> "$baseUrl/cari".toHttpUrl().newBuilder()
                .addQueryParameter("s", query).build().toString()
            genre.isNotBlank() -> "$baseUrl/genre/${genre.replace(" ", "-")}"
            else -> return getLatestUpdates(page)
        }
        return parseBsx(fetchDocument(url), page, excluded)
    }

    private fun parseBsx(doc: Document, page: Int, excluded: Set<String> = emptySet()): MangasPage {
        val mangas = doc.select(".bsx").mapNotNull { card ->
            val link = card.selectFirst("a[href]") ?: return@mapNotNull null
            val href = link.absUrl("href").ifBlank { link.attr("href") }
            if (!SERIES_REGEX.containsMatchIn(href)) return@mapNotNull null
            val title = card.selectFirst(".tt, h2, h3")?.text()?.trim()
                ?: link.attr("title").trim().ifBlank { null }
                ?: card.selectFirst("img")?.attr("alt")?.trim()
                ?: return@mapNotNull null
            if (title.isBlank()) return@mapNotNull null
            val genres = card.select("a[href*=/genre/]").map { it.text().trim() }
            if (genres.any { it.lowercase(Locale.ROOT) in excluded }) return@mapNotNull null
            SManga.create().also { created ->
                created.url = pathOf(href)
                created.title = title
                created.thumbnail_url = card.selectFirst("img")?.let { imgOf(it) }
                created.genre = genres.filter { it.isNotBlank() }.joinToString().ifBlank { null }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Tidak ada komik ditemukan / no manga parsed (.bsx) — $baseUrl")
        }
        return MangasPage(mangas, false)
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
            SManga.create().also { created ->
                created.url = manga.url
                created.title = doc.selectFirst("h1.entry-title, h1")?.text()?.trim()
                    ?.removeSuffix(" Bahasa Indonesia")?.ifBlank { null } ?: manga.title
                created.thumbnail_url = doc.selectFirst(".thumb img, meta[property=og:image]")
                    ?.let { if (it.tagName() == "meta") imgUrl(it.attr("content")) else imgOf(it) }
                    ?: manga.thumbnail_url
                created.description = doc.selectFirst(".entry-content")?.text()?.trim()?.ifBlank { null }
                created.genre = doc.select(".mgen a, a[href*=/genre/]").map { it.text().trim() }
                    .filter { it.isNotBlank() }.distinct().joinToString().ifBlank { null }
                created.author = infoValue(doc, "Author", "Penulis")
                created.artist = infoValue(doc, "Artist", "Ilustrator")
                created.status = parseStatus(infoValue(doc, "Status"))
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select("#chapterlist li, .eplister li").mapNotNull { row ->
                val link = row.selectFirst("a[href*=/chapter/]") ?: return@mapNotNull null
                val href = link.absUrl("href").ifBlank { link.attr("href") }
                val name = row.selectFirst(".chapternum")?.text()?.trim()
                    ?: link.text().trim().lines().firstOrNull()?.trim()
                    ?: return@mapNotNull null
                if (name.isBlank()) return@mapNotNull null
                SChapter.create().also { created ->
                    created.url = pathOf(href)
                    created.name = name
                    created.chapter_number = row.attr("data-num").toFloatOrNull()
                        ?: CHAPTER_REGEX.find(name)?.groupValues?.get(1)?.toFloatOrNull()
                        ?: href.trimEnd('/').substringAfterLast('-').toFloatOrNull()
                        ?: -1f
                    created.date_upload = parseRelativeDate(row.selectFirst(".chapterdate")?.text())
                }
            }.distinctBy { it.url }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter ditemukan / no chapters parsed (#chapterlist) — $url")
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter)
        val doc = fetchDocument(url)
        if (doc.selectFirst("form[action*=login], input[type=password]") != null &&
            doc.select("#readerarea img, .reader-area img").isEmpty()
        ) {
            throw IOException("Reader butuh login di situs / reader is login-walled — $url")
        }
        val images = doc.select("#readerarea img, .reader-area img, .entry-content img")
            .mapNotNull { imgOf(it) }
            .filter { !it.contains("logo", true) }
            .distinct()
        if (images.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images (#readerarea) — $url")
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun infoValue(doc: Document, vararg labels: String): String? =
        doc.select(".imptdt, .fmed, .spe span, .infotable tr").firstNotNullOfOrNull { row ->
            val label = row.selectFirst("b, strong, th")?.text()?.trim() ?: return@firstNotNullOfOrNull null
            if (labels.none { label.contains(it, true) }) return@firstNotNullOfOrNull null
            row.selectFirst("span, i, td:last-child, a")?.text()?.trim()?.ifBlank { null }
                ?: row.text().removePrefix(label).trim().trim(':').trim().ifBlank { null }
        }

    private fun parseStatus(text: String?): Int = when {
        text == null -> SManga.UNKNOWN
        text.contains("ongoing", true) || text.contains("berjalan", true) -> SManga.ONGOING
        text.contains("completed", true) || text.contains("tamat", true) -> SManga.COMPLETED
        text.contains("hiatus", true) -> SManga.ON_HIATUS
        else -> SManga.UNKNOWN
    }

    private suspend fun fetchDocument(url: String): Document {
        val body = try {
            client.newCall(GET(url, headers)).awaitSuccess().use { it.body.string() }
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        return Jsoup.parse(body, url)
    }

    private fun pathOf(href: String): String =
        href.removePrefix(baseUrl).ifBlank { "/" }.let { if (it.startsWith("/")) it else "/$it" }

    private fun imgOf(img: Element): String? =
        listOf("data-src", "data-lazy-src", "src")
            .firstNotNullOfOrNull { attr -> img.absUrl(attr).ifBlank { img.attr(attr) }.ifBlank { null } }
            ?.let { imgUrl(it) }

    private fun imgUrl(url: String): String? = when {
        url.isBlank() || url.startsWith("data:") || url.contains("IMGLOGO") -> null
        url.startsWith("//") -> "https:$url"
        url.startsWith("/") -> baseUrl + url
        else -> url
    }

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
        private val SERIES_REGEX = Regex("/(manga|manhwa|manhua)/[^/]+/?$", RegexOption.IGNORE_CASE)
        private val CHAPTER_REGEX = Regex("(\\d+(?:\\.\\d+)?)")
        private val GENRES = listOf(
            "Action", "Adventure", "Comedy", "Drama", "Ecchi", "Fantasy", "Harem",
            "Historical", "Horror", "Isekai", "Josei", "Magic", "Martial Arts",
            "Mature", "Mystery", "Reincarnation", "Romance", "School Life",
            "Sci-fi", "Seinen", "Shoujo", "Shounen", "Slice of Life", "Supernatural",
            "Thriller", "Webtoons", "Yaoi", "Yuri",
        )
    }
}
