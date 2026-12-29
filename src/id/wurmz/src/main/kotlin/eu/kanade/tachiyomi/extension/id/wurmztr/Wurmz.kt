package eu.kanade.tachiyomi.extension.id.wurmztr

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
import java.net.URLEncoder
import java.util.Locale

/**
 * Wurmz (https://wurmz.net): Indonesian custom Next.js site, live-tested
 * 27 Dec 2026 (server-rendered HTML):
 *  - Browse/search: GET /semua-komik?q=&type=manga|manhwa|manhua
 *    &status=ongoing|tamat|hiatus|drop
 *    &sort=update|new|old|popular_today|popular_3d|popular_7d
 *    |popular_30d|popular_all&page=N
 *    cards are article.comic-card (a[href^=/detail/], img cover,
 *    h2.comic-title, span.type-badge)
 *  - Genre: GET /genre/{Name} (e.g. /genre/Drama, linked from detail)
 *  - Detail: GET /detail/{type}/{slug} — h1 title (+ " Bahasa Indonesia"
 *    suffix), a.chip genre links, "Oleh ..." author line, Sinopsis
 *    paragraph, chapters a.chap-cell[href$= /chapter/{n}]
 *  - Reader: GET /detail/{type}/{slug}/chapter/{n} — img.reader-image
 * versionId = 2. Own extension + site icon (wurmz.net/icon-512.png).
 */
class Wurmz : HttpSource() {
    init { HostLock.verify() }

    override val name = "Wurmz"
    override val baseUrl = "https://wurmz.net"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    private class GenreFilter(name: String) : Filter.TriState(name)
    private class GenreGroup(genres: List<String>) :
        Filter.Group<GenreFilter>("Genre", genres.map { GenreFilter(it) })

    private class TypeFilter : Filter.Select<String>(
        "Tipe",
        arrayOf("Semua", "Manga", "Manhwa", "Manhua"),
    ) {
        val value: String get() = arrayOf("", "manga", "manhwa", "manhua")[state]
    }

    private class StatusFilter : Filter.Select<String>(
        "Status",
        arrayOf("Semua", "Ongoing", "Tamat", "Hiatus", "Drop"),
    ) {
        val value: String get() = arrayOf("", "ongoing", "tamat", "hiatus", "drop")[state]
    }

    private class SortFilter : Filter.Select<String>(
        "Urutkan",
        arrayOf(
            "Update Terbaru", "Komik Baru", "Terlama", "Populer Hari Ini",
            "Populer 3 Hari", "Populer 7 Hari", "Populer 1 Bulan",
            "Populer Sepanjang Masa",
        ),
    ) {
        val value: String
            get() = arrayOf(
                "update", "new", "old", "popular_today", "popular_3d",
                "popular_7d", "popular_30d", "popular_all",
            )[state]
    }

    override fun getFilterList(): FilterList = FilterList(
        SortFilter(),
        TypeFilter(),
        StatusFilter(),
        Filter.Separator(),
        GenreGroup(GENRES),
    )

    override suspend fun getPopularManga(page: Int): MangasPage =
        browse(page, sort = "popular_all")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        browse(page, sort = "update")

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        var sort = "update"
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
                        Filter.TriState.STATE_INCLUDE -> included += g.name
                        Filter.TriState.STATE_EXCLUDE -> excluded += g.name.lowercase(Locale.ROOT)
                    }
                }
                else -> Unit
            }
        }
        val genre = included.firstOrNull().orEmpty()
        val extraGenres = included.drop(1).map { it.lowercase(Locale.ROOT) }
        if (genre.isNotBlank()) {
            // EXT17-01: genre + query combine (title client-side)
            val encoded = URLEncoder.encode(genre, "UTF-8").replace("+", "%20")
            val url = if (page > 1) "$baseUrl/genre/$encoded?page=$page" else "$baseUrl/genre/$encoded"
            val doc = fetchDocument(url)
            val mangas = parseCards(doc).filter { manga ->
                val genres = manga.genre.orEmpty().split(",")
                    .map { it.trim().lowercase(Locale.ROOT) }
                genres.none { it in excluded } &&
                    (extraGenres.isEmpty() || genres.containsAll(extraGenres)) &&
                    (query.isBlank() || manga.title.contains(query.trim(), true))
            }
            if (page == 1 && mangas.isEmpty() && query.isBlank()) {
                throw IOException("Tidak ada hasil genre / no genre results — $genre")
            }
            return MangasPage(mangas, hasNextPage(doc, page))
        }
        return browse(page, sort, query, type, status, excluded)
    }

    private suspend fun browse(
        page: Int,
        sort: String,
        query: String = "",
        type: String = "",
        status: String = "",
        excluded: Set<String> = emptySet(),
    ): MangasPage {
        val builder = "$baseUrl/semua-komik".toHttpUrl().newBuilder()
            .addQueryParameter("sort", sort)
            .addQueryParameter("page", page.toString())
        if (query.isNotBlank()) builder.addQueryParameter("q", query)
        if (type.isNotBlank()) builder.addQueryParameter("type", type)
        if (status.isNotBlank()) builder.addQueryParameter("status", status)
        val doc = fetchDocument(builder.build().toString())
        val mangas = parseCards(doc).filter { manga ->
            excluded.isEmpty() || manga.genre.orEmpty().split(",")
                .none { it.trim().lowercase(Locale.ROOT) in excluded }
        }
        if (page == 1 && mangas.isEmpty() && query.isBlank()) {
            throw IOException("Tidak ada hasil / no results — $name")
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.select("a[href]").any { a ->
            Regex("[?&]page=(\\d+)").find(a.attr("href"))
                ?.groupValues?.get(1)?.toIntOrNull() == page + 1
        }

    private fun parseCards(doc: Document): List<SManga> =
        doc.select("article.comic-card").mapNotNull { card ->
            val link = card.selectFirst("a[href^=/detail/]") ?: return@mapNotNull null
            val href = link.attr("href").substringBefore("/chapter/")
            val title = card.selectFirst("h2.comic-title")?.text()?.trim()
                ?: link.attr("aria-label").trim()
            if (href.isBlank() || title.isBlank()) return@mapNotNull null
            SManga.create().also { created ->
                created.url = href
                created.title = title
                created.thumbnail_url = card.selectFirst("img")?.absUrl("src")?.ifBlank { null }
                created.genre = card.select("a[href^=/genre/], .genre-chip")
                    .joinToString { it.text().trim() }.ifBlank { null }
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
            if (heading.isBlank()) {
                throw IOException("Detail tidak ditemukan / series not found — ${manga.url}")
            }
            val authorLine = doc.select("p").firstOrNull { it.text().startsWith("Oleh") }?.text()
            val synopsis = doc.select("h3").firstOrNull { it.text().trim() == "Sinopsis" }
                ?.nextElementSibling()?.text()?.trim()
            SManga.create().also { created ->
                created.url = manga.url
                created.title = heading.removeSuffix(" Bahasa Indonesia").trim()
                    .ifBlank { manga.title }
                created.thumbnail_url = doc.selectFirst("img[src*=/covers/]")?.absUrl("src")
                    ?.ifBlank { null } ?: manga.thumbnail_url
                created.author = authorLine?.removePrefix("Oleh")?.substringBefore("·")
                    ?.trim()?.ifBlank { null }
                created.description = synopsis?.ifBlank { null }
                created.genre = doc.select("a.chip[href^=/genre/]").joinToString { it.text().trim() }
                    .ifBlank { null }
                created.status = parseStatus(doc.body().text())
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select("a.chap-cell[href*=/chapter/]").mapNotNull { a ->
                val href = a.attr("href")
                val number = href.trimEnd('/').substringAfterLast('/').toFloatOrNull()
                if (href.isBlank()) return@mapNotNull null
                SChapter.create().also { created ->
                    created.url = href
                    created.name = a.attr("title").ifBlank {
                        "Chapter ${number?.let { trimNumber(it) } ?: a.text().trim()}"
                    }
                    created.chapter_number = number ?: -1f
                }
            }.distinctBy { it.url }.sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter ditemukan / no chapters — ${manga.url}")
        }
        return SMangaUpdate(details, chapterList)
    }

    private fun trimNumber(value: Float): String =
        if (value % 1f == 0f) value.toInt().toString() else value.toString()

    private fun parseStatus(text: String): Int = when {
        text.contains("Ongoing", true) -> SManga.ONGOING
        text.contains("Tamat", true) || text.contains("Completed", true) -> SManga.COMPLETED
        text.contains("Hiatus", true) -> SManga.ON_HIATUS
        text.contains("Drop", true) -> SManga.CANCELLED
        else -> SManga.UNKNOWN
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        val urls = doc.select("img.reader-image, .reader-page img")
            .mapNotNull { it.absUrl("src").ifBlank { null } }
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
        // Genre names as linked from detail pages (/genre/{Name}).
        private val GENRES = listOf(
            "Action", "Adult", "Adventure", "Comedy", "Drama", "Ecchi", "Fantasy",
            "Gender Bender", "Harem", "Historical", "Horror", "Incest", "Isekai",
            "Josei", "Magic", "Martial Arts", "Mature", "Mecha", "Murim", "Mystery",
            "Psychological", "Reincarnation", "Romance", "School Life", "Sci-fi",
            "Seinen", "Shoujo", "Shounen", "Slice of Life", "Smut", "Sports",
            "Supernatural", "Thriller", "Tragedy", "Wuxia", "Yaoi", "Yuri",
        )
    }
}
