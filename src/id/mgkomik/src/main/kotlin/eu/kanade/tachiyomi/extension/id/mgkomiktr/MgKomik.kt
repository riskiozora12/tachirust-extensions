package eu.kanade.tachiyomi.extension.id.mgkomiktr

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
 * MG Komik (https://one.mgkomik.to): Indonesian MIXED source, custom
 * theme (NOT MangaThemesia — the old /manga/?order=update archive
 * 404s on the user's phone, screenshot 27 Dec 2026 night, while the
 * website itself works). Live-verified 27 Dec 2026 via the user's
 * phone proxy + cfbypass_cloudflare (VM egress is WAF-blocked):
 *  - Browse/search: GET /search/?q=&order=latest|trending|views|
 *    rating|chapters|new|alphabet|za&status=ongoing|completed|hiatus
 *    &types[]=manga|manhwa|manhua&genres[]=<slug>&year=&page=N
 *    (24 article.card per page, "Halaman X dari Y" pager; genres[]
 *    proven, plain genre= is ignored by the site)
 *  - Cards: article.card, h3.card-title a[href=/komik/{slug}/],
 *    cover img[data-cover]
 *  - Detail: GET /komik/{slug}/ — h1, .d-genres a.chip,
 *    .d-syn-txt, status in .info-stats, chapter anchors
 *    a[href=/komik/{slug}/chapter-{n}/] "Chapter {n} [BARU] {rel} lalu"
 *  - Reader: GET /komik/{slug}/chapter-{n}/ — .rd-pages img
 *    (static*.downloader-app.eu.org webp)
 * Genre list = the site's own 85 filter genres. versionId = 2.
 * Own extension + site icon.
 */
class MgKomik : HttpSource() {
    init { HostLock.verify() }

    override val name = "MG Komik"
    override val baseUrl = "https://one.mgkomik.to"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set(
            "User-Agent",
            "Mozilla/5.0 (Linux; Android 13; SM-S918B) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
        )
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")
        .set("Sec-Fetch-Dest", "document")
        .set("Sec-Fetch-Mode", "navigate")
        .set("Sec-Fetch-Site", "same-origin")

    private class SortFilter : Filter.Select<String>(
        "Urutkan",
        arrayOf(
            "Update Terbaru", "Trending", "Paling Dilihat", "Rating",
            "Chapter Terbanyak", "Baru Ditambahkan", "A-Z", "Z-A",
        ),
    ) {
        val value: String get() = arrayOf(
            "latest", "trending", "views", "rating",
            "chapters", "new", "alphabet", "za",
        )[state]
    }

    private class StatusFilter : Filter.Select<String>(
        "Status",
        arrayOf("Semua", "Ongoing", "Completed", "Hiatus"),
    ) {
        val value: String get() = arrayOf("", "ongoing", "completed", "hiatus")[state]
    }

    private class TypeCheck(name: String, val value: String) : Filter.CheckBox(name)
    private class TypeGroup : Filter.Group<TypeCheck>(
        "Tipe",
        listOf(
            TypeCheck("Manga", "manga"),
            TypeCheck("Manhwa", "manhwa"),
            TypeCheck("Manhua", "manhua"),
        ),
    )

    private class GenreCheck(name: String, val slug: String) : Filter.CheckBox(name)
    private class GenreGroup : Filter.Group<GenreCheck>(
        "Genre",
        GENRES.map { GenreCheck(it.first, it.second) },
    )

    override fun getFilterList(): FilterList = FilterList(
        SortFilter(),
        StatusFilter(),
        Filter.Separator(),
        TypeGroup(),
        Filter.Separator(),
        GenreGroup(),
    )

    override suspend fun getPopularManga(page: Int): MangasPage =
        listPage(searchUrl(page, order = "trending"), page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listPage(searchUrl(page, order = "latest"), page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        var order = "latest"
        var status = ""
        val types = mutableListOf<String>()
        val genres = mutableListOf<String>()
        filters.forEach { filter ->
            when (filter) {
                is SortFilter -> order = filter.value
                is StatusFilter -> status = filter.value
                is TypeGroup -> filter.state.filter { it.state }
                    .forEach { types += it.value }
                is GenreGroup -> filter.state.filter { it.state }
                    .forEach { genres += it.slug }
                else -> Unit
            }
        }
        return listPage(
            searchUrl(page, query, order, status, types, genres),
            page,
        )
    }

    private fun searchUrl(
        page: Int,
        query: String = "",
        order: String = "latest",
        status: String = "",
        types: List<String> = emptyList(),
        genres: List<String> = emptyList(),
    ): String = "$baseUrl/search/".toHttpUrl().newBuilder().apply {
        if (query.isNotBlank()) addQueryParameter("q", query)
        addQueryParameter("order", order)
        if (status.isNotBlank()) addQueryParameter("status", status)
        types.forEach { addQueryParameter("types[]", it) }
        genres.forEach { addQueryParameter("genres[]", it) }
        if (page > 1) addQueryParameter("page", page.toString())
    }.build().toString()

    private suspend fun listPage(url: String, page: Int): MangasPage {
        val doc = fetchDocument(url)
        val mangas = doc.select("article.card").mapNotNull { card ->
            val link = card.selectFirst("h3.card-title a, a.card-cover")
                ?: return@mapNotNull null
            val href = link.attr("href")
            val title = card.selectFirst("h3.card-title")?.text()?.trim().orEmpty()
                .ifBlank { card.selectFirst("img[data-cover]")?.attr("alt")?.trim().orEmpty() }
            if (href.isBlank() || title.isBlank()) return@mapNotNull null
            SManga.create().also { created ->
                created.url = href
                created.title = title
                created.thumbnail_url = card.selectFirst("img[data-cover]")
                    ?.absUrl("src")?.ifBlank { null }
            }
        }.distinctBy { it.url }
        if (page == 1 && mangas.isEmpty()) {
            throw IOException("Tidak ada hasil / no results — $url")
        }
        val totalPages = Regex("Halaman\\s+\\d+\\s+dari\\s+(\\d+)")
            .find(doc.body().text())?.groupValues?.get(1)?.toIntOrNull()
        val hasNext = if (totalPages != null) {
            page < totalPages
        } else {
            doc.select("a[href*='page=${page + 1}']").isNotEmpty()
        }
        return MangasPage(mangas, hasNext && mangas.isNotEmpty())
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
            val heading = doc.selectFirst("h1")?.text()?.trim().orEmpty()
            if (heading.isBlank()) {
                throw IOException("Detail tidak ditemukan / series not found — ${manga.url}")
            }
            SManga.create().also { created ->
                created.url = manga.url
                created.title = heading
                created.thumbnail_url = doc.selectFirst("meta[property=og:image]")
                    ?.attr("content")?.ifBlank { null } ?: manga.thumbnail_url
                created.description = doc.selectFirst(".d-syn-txt")?.text()?.trim()
                    ?.ifBlank { null }
                    ?: doc.selectFirst("meta[property=og:description]")
                        ?.attr("content")?.ifBlank { null }
                created.genre = doc.select(".d-genres a.chip")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString().ifBlank { null }
                created.status = parseStatus(doc.body().text())
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select("a[href*=/chapter-]").mapNotNull { a ->
                val href = a.attr("href")
                // Chapter anchors of this series only, labelled
                // "Chapter {n}"; the read/latest buttons share the
                // href shape but are deduped by url below.
                if (!href.startsWith(manga.url)) return@mapNotNull null
                val number = Regex("chapter-([0-9]+(?:\\.[0-9]+)?)")
                    .find(href)?.groupValues?.get(1)?.toFloatOrNull()
                    ?: return@mapNotNull null
                SChapter.create().also { created ->
                    created.url = href
                    created.name = "Chapter ${trimNumber(number)}"
                    created.chapter_number = number
                    created.date_upload = parseRelativeDate(a.text())
                }
            }.distinctBy { it.url }
                .sortedByDescending { it.chapter_number }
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

    private fun parseStatus(text: String): Int {
        val status = Regex("Status\\s+(Ongoing|Completed|Hiatus)", RegexOption.IGNORE_CASE)
            .find(text)?.groupValues?.get(1)?.lowercase(Locale.ROOT)
        return when (status) {
            "ongoing" -> SManga.ONGOING
            "completed" -> SManga.COMPLETED
            "hiatus" -> SManga.ON_HIATUS
            else -> SManga.UNKNOWN
        }
    }

    /** "8 jam lalu", "3 hari lalu", "1 minggu lalu", "1 bulan lalu". */
    private fun parseRelativeDate(text: String): Long {
        val match = Regex("(\\d+)\\s*(menit|jam|hari|minggu|bulan|tahun)\\s*lalu")
            .find(text.lowercase(Locale.ROOT)) ?: return 0L
        val amount = match.groupValues[1].toLongOrNull() ?: return 0L
        val unitMs = when (match.groupValues[2]) {
            "menit" -> 60_000L
            "jam" -> 3_600_000L
            "hari" -> 86_400_000L
            "minggu" -> 604_800_000L
            "bulan" -> 2_592_000_000L
            else -> 31_536_000_000L
        }
        return System.currentTimeMillis() - amount * unitMs
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        val urls = doc.select(".rd-pages img, .rd-page img")
            .mapNotNull { img ->
                img.absUrl("src").ifBlank { img.absUrl("data-src") }.ifBlank { null }
            }
            .filter { !it.contains("/banner/") && !it.contains("flagcdn") }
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
        // The site's own 85 filter genres (data-g slugs), 27 Dec 2026.
        private val GENRES = listOf(
            "4-Koma" to "4-koma", "Action" to "action",
            "Adaptation" to "adaptation", "Adult" to "adult",
            "Adventure" to "adventure", "Animals" to "animals",
            "Apocalypse" to "apocalypse",
            "Childhood Friends" to "childhood-friends",
            "Comedy" to "comedy", "Cooking" to "cooking",
            "Crime" to "crime", "Demon" to "demon", "Demons" to "demons",
            "Drama" to "drama", "Dungeons" to "dungeons",
            "Ecchi" to "ecchi", "Fantasy" to "fantasy",
            "Fight" to "fight", "Fighting" to "fighting",
            "Full Color" to "full-color", "Game" to "game",
            "Gender Bender" to "gender-bender", "Gore" to "gore",
            "Harem" to "harem", "Historical" to "historical",
            "Horror" to "horror", "Isekai" to "isekai",
            "Josei" to "josei", "Josei (W)" to "joseiw",
            "Kids" to "kids", "Magic" to "magic",
            "Mangatoon" to "mangatoon", "Martial Arts" to "martial-arts",
            "Mature" to "mature", "Mecha" to "mecha",
            "Medical" to "medical", "Military" to "military",
            "Modern" to "modern", "Monsters" to "monsters",
            "Murim" to "murim", "Music" to "music",
            "Mystery" to "mystery", "Office Workers" to "office-workers",
            "One-Shot" to "one-shot", "Overpowered" to "overpowered",
            "Police" to "police", "Psychological" to "psychological",
            "Regression" to "regression", "Reincarnation" to "reincarnation",
            "Revenge" to "revenge", "Reverse Harem" to "reverse-harem",
            "Rofan" to "rofan", "Romance" to "romance",
            "Royal Family" to "royal-family", "School" to "school",
            "School Life" to "school-life", "Sci-Fi" to "sci-fi",
            "Seinen" to "seinen", "Shoujo" to "shoujo",
            "Shoujo Ai" to "shoujo-ai", "Shoujo Ai (alt)" to "shouai",
            "Shoujo (G)" to "shoujog", "Shounen" to "shounen",
            "Shounen (B)" to "shounenb", "Slice of Life" to "slice-of-life",
            "Smut" to "smut", "Sports" to "sports",
            "Super Power" to "super-power", "Superhero" to "superhero",
            "Supernatural" to "supernatural", "Survival" to "survival",
            "System" to "system", "Thriller" to "thriller",
            "Time Travel" to "time-travel", "Tragedy" to "tragedy",
            "Transmigration" to "transmigration", "Vampire" to "vampire",
            "Villainess" to "villainess", "Violence" to "violence",
            "War" to "war", "Webtoon" to "webtoon",
            "Webtoons" to "webtoons", "Wuxia" to "wuxia", "Yuri" to "yuri",
        )
    }
}
