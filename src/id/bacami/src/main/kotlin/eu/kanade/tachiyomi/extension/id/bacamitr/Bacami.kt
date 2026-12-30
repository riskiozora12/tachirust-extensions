package eu.kanade.tachiyomi.extension.id.bacamitr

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
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Bacami (https://v1.bacami.site): Indonesian MIXED source (Adult /
 * Smut genres exist), custom theme (NOT MangaThemesia — the old
 * /komik/?order=popular archive 301s to /komik-baru/ and .bsx cards
 * do not exist; user screenshot 27 Dec 2026 night showed "Tidak ada
 * judul ditemukan"). Live-verified 27 Dec 2026 via the user's phone
 * proxy (VM egress gets a Cloudflare challenge):
 *  - Browse: GET /custom-search/orderby/popular|latest|views|title/
 *    and single-segment variants /custom-search/type/{manga|manhwa|
 *    manhua}/orderby/{order}/, /custom-search/genre/{slug}/orderby/
 *    {order}/ (type+genre combined 404s, multi-genre is ignored),
 *    pagination /page/{n}/, 15 article.genre-card per page,
 *    a.genre-title + .genre-cover img[data-src] (bmcdn.my.id)
 *  - Search: GET /search/{query}/ (+ /page/{n}/), same cards
 *  - Detail: GET /komik/{slug}/ — h1.manga-title ("… Bahasa
 *    Indonesia"), .manga-description, .manga-altname, .info-item
 *    Released/Type/Author/Serialization, .manga-genres .genre a,
 *    figure.manga-image img[data-src], chapters .chapter-item
 *    a.ch-link "Title – Chapter N" + .ch-date "27 December, 2026"
 *    (no status field on the site, so status stays UNKNOWN)
 *  - Reader: GET /{slug}-chapter-{n}/ — page images in the
 *    configReader script imageUrls array (bmcdn.my.id jpeg)
 * versionId = 2. Own extension + site icon.
 */
class Bacami : HttpSource() {
    init { HostLock.verify() }

    override val name = "Bacami"
    override val baseUrl = "https://v1.bacami.site"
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

    private class SortFilter : Filter.Select<String>(
        "Urutkan",
        arrayOf("Populer", "Terbaru", "Paling Dilihat", "Skor", "Judul A-Z"),
    ) {
        val value: String get() = arrayOf(
            "popular", "latest", "views", "score", "name",
        )[state]
    }

    private class StatusFilter : Filter.Select<String>(
        "Status",
        arrayOf("Semua", "Hot", "Project", "Tamat"),
    ) {
        val value: String get() = arrayOf("", "hot", "project", "tamat")[state]
    }

    private class TypeFilter : Filter.Select<String>(
        "Tipe",
        arrayOf("Semua", "Manga", "Manhwa", "Manhua"),
    ) {
        val value: String get() = arrayOf("", "manga", "manhwa", "manhua")[state]
    }

    private class GenreFilter : Filter.Select<String>(
        "Genre",
        arrayOf("Semua") + GENRES.map { it.first }.toTypedArray(),
    ) {
        val value: String get() = if (state == 0) "" else GENRES[state - 1].second
    }

    override fun getFilterList(): FilterList = FilterList(
        SortFilter(),
        Filter.Separator(),
        StatusFilter(),
        TypeFilter(),
        Filter.Header(
            "Genre situs ini hanya bisa satu (multi terbukti " +
                "ditolak server 31 Des 2026)",
        ),
        GenreFilter(),
    )

    override suspend fun getPopularManga(page: Int): MangasPage =
        listPage(customSearchUrl(page, order = "popular"), page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listPage(customSearchUrl(page, order = "latest"), page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        var order = "latest"
        var type = ""
        var genre = ""
        var status = ""
        filters.forEach { filter ->
            when (filter) {
                is SortFilter -> order = filter.value
                is TypeFilter -> type = filter.value
                is GenreFilter -> genre = filter.value
                is StatusFilter -> status = filter.value
                else -> Unit
            }
        }
        // EXT17-01: query + filter combine instead of query killing filters
        if (query.isNotBlank() && genre.isBlank() && type.isBlank() && status.isBlank()) {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val url = "$baseUrl/search/$encoded/" +
                if (page > 1) "page/$page/" else ""
            return listPage(url, page, emptyIsError = false)
        }
        val result = listPage(customSearchUrl(page, order, type, genre, status), page, emptyIsError = query.isBlank())
        if (query.isBlank()) return result
        return MangasPage(
            result.mangas.filter { it.title.contains(query.trim(), true) },
            result.hasNextPage,
        )
    }

    // Facets combine in one path (Steel proof 31 Dec 2026:
    // genre/adventure/status/tamat/type/manhwa/orderby/score/ =
    // 15 cards, 17 pages vs 183 genre-only). Multi-genre is
    // impossible server-side (comma/plus slug mangled to 0 cards,
    // repeated segment 404, genre[] query WP error), so Genre
    // stays an honest single Select, labelled in the filter list.
    private fun customSearchUrl(
        page: Int,
        order: String,
        type: String = "",
        genre: String = "",
        status: String = "",
    ): String {
        val segment = buildString {
            if (genre.isNotBlank()) append("genre/$genre/")
            if (status.isNotBlank()) append("status/$status/")
            if (type.isNotBlank()) append("type/$type/")
        }
        return "$baseUrl/custom-search/${segment}orderby/$order/" +
            if (page > 1) "page/$page/" else ""
    }

    private suspend fun listPage(url: String, page: Int, emptyIsError: Boolean = true): MangasPage {
        val doc = fetchDocument(url)
        val mangas = doc.select("article.genre-card").mapNotNull { card ->
            val link = card.selectFirst("a.genre-title") ?: return@mapNotNull null
            val href = link.attr("href").removePrefix(baseUrl)
            val title = link.text().trim()
                .ifBlank { link.attr("title").trim() }
            if (href.isBlank() || title.isBlank()) return@mapNotNull null
            SManga.create().also { created ->
                created.url = href
                created.title = title
                created.thumbnail_url = card.selectFirst(".genre-cover img")
                    ?.let { img ->
                        img.absUrl("data-src").ifBlank { img.absUrl("src") }
                    }?.ifBlank { null }
            }
        }.distinctBy { it.url }
        if (page == 1 && mangas.isEmpty() && emptyIsError) {
            throw IOException("Tidak ada hasil / no results — $url")
        }
        val hasNext = doc.selectFirst("a.next.page-numbers") != null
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
            val heading = doc.selectFirst("h1.manga-title, h1")?.text()?.trim()
                .orEmpty().removeSuffix(" Bahasa Indonesia").trim()
            if (heading.isBlank()) {
                throw IOException("Detail tidak ditemukan / series not found — ${manga.url}")
            }
            val info = doc.select(".info-item").associate { item ->
                item.selectFirst(".info-label")?.text()?.trim()
                    ?.removeSuffix(":")?.lowercase(Locale.ROOT).orEmpty() to
                    item.selectFirst(".info-value")?.text()?.trim().orEmpty()
            }
            val genres = doc.select(".manga-genres .genre a")
                .map { it.text().trim() }.filter { it.isNotBlank() }
            val type = info["type"].orEmpty()
            val description = listOfNotNull(
                doc.selectFirst(".manga-description")?.text()?.trim()
                    ?.ifBlank { null },
                doc.selectFirst(".manga-altname")?.text()?.trim()
                    ?.ifBlank { null }?.let { "Judul lain: $it" },
            ).joinToString("\n\n").ifBlank { null }
            SManga.create().also { created ->
                created.url = manga.url
                created.title = heading
                created.thumbnail_url =
                    doc.selectFirst("figure.manga-image img")
                        ?.let { img ->
                            img.absUrl("data-src").ifBlank { img.absUrl("src") }
                        }?.ifBlank { null } ?: manga.thumbnail_url
                created.description = description
                created.author = info["author"]?.ifBlank { null }
                    ?.takeUnless { it.equals("N/A", ignoreCase = true) }
                created.genre = (listOf(type) + genres)
                    .filter { it.isNotBlank() }.distinct()
                    .joinToString().ifBlank { null }
                created.status = SManga.UNKNOWN
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select(".chapter-item a.ch-link").mapNotNull { a ->
                val href = a.attr("href").removePrefix(baseUrl)
                if (href.isBlank()) return@mapNotNull null
                val number = chapterNumber(href)
                val label = a.text().trim()
                SChapter.create().also { created ->
                    created.url = href
                    // EXT17-07: keep the chapter number in the name
                    created.name = when {
                        label.isBlank() -> "Chapter ${trimNumber(number)}"
                        label.contains("chapter", true) -> label
                        else -> "Chapter ${trimNumber(number)} – " +
                            label.substringAfter("–").trim().ifBlank { label }
                    }
                    created.chapter_number = number
                    created.date_upload = parseDate(
                        a.parent()?.selectFirst(".ch-date")?.text().orEmpty(),
                    )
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

    // /{slug}-chapter-2-1/ is chapter 2.1, /{slug}-chapter-954/ is 954.
    private fun chapterNumber(href: String): Float {
        val match = Regex("-chapter-([0-9]+)(?:-([0-9]+))?/?$")
            .find(href) ?: return -1f
        val whole = match.groupValues[1]
        val fraction = match.groupValues[2]
        return if (fraction.isBlank()) {
            whole.toFloatOrNull() ?: -1f
        } else {
            "$whole.$fraction".toFloatOrNull() ?: -1f
        }
    }

    private fun trimNumber(value: Float): String =
        if (value % 1f == 0f) value.toInt().toString() else value.toString()

    private fun parseDate(text: String): Long {
        val cleaned = text.trim()
        if (cleaned.isBlank()) return 0L
        for (pattern in listOf("d MMMM, yyyy", "d MMMM yyyy")) {
            try {
                return SimpleDateFormat(pattern, Locale.ENGLISH)
                    .parse(cleaned)?.time ?: 0L
            } catch (_: Exception) {
                // try next pattern
            }
        }
        return 0L
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        val scriptUrls = doc.select("script").firstNotNullOfOrNull { script ->
            val data = script.data()
            val array = Regex("imageUrls\\s*:\\s*\\[(.*?)]", RegexOption.DOT_MATCHES_ALL)
                .find(data)?.groupValues?.get(1) ?: return@firstNotNullOfOrNull null
            Regex("\"(https:[^\"]+)\"").findAll(array)
                .map { it.groupValues[1].replace("\\/", "/") }
                .toList().ifEmpty { null }
        }
        val urls = (scriptUrls ?: doc.select(".entry-content img")
            .mapNotNull { img ->
                img.absUrl("data-src").ifBlank { img.absUrl("src") }.ifBlank { null }
            })
            .filter { !it.contains("404_image") && !it.contains("/logo") }
            .distinct()
        if (urls.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        return urls.mapIndexed { index, imageUrl ->
            Page(index, getChapterUrl(chapter), imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        Jsoup.parse(body, url)
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        // Genre slugs on the site (detail .manga-genres links and
        // card genre text, spot-verified live 27 Dec 2026).
        private val GENRES = listOf(
            "4-Koma" to "4-koma", "Action" to "action-2", "Adaptation" to "adaptation",
            "Adult" to "adult", "Adventure" to "adventure", "Apocalypse" to "apocalypse",
            "Comedy" to "comedy", "Comedy Mystery Romance Slice Of Life Supernatural" to "comedy-mystery-romance-slice-of-life-supernatural", "Comedy Romance Slice Of Life" to "comedy-romance-slice-of-life",
            "Cooking" to "cooking", "Crime" to "crime", "Cultivation" to "cultivation",
            "Demon" to "demon", "Demons" to "demons", "Doujinshi" to "doujinshi",
            "Drama" to "drama", "Ecchi" to "ecchi", "Fantasy" to "fantasy",
            "Furry" to "furry", "Game" to "game", "Gender Bender" to "gender-bender",
            "Genius" to "genius", "Gore" to "gore", "Harem" to "harem",
            "Hentai" to "hentai", "Historical" to "historical", "Horror" to "horror",
            "Isekai" to "isekai", "Josei" to "josei", "Lolicon" to "lolicon",
            "Long Strip" to "long-strip", "Love Polygon" to "love-polygon", "Magic" to "magic",
            "Magical Girl" to "magical-girl", "Manhua" to "manhua", "Manhwa" to "manhwa",
            "Martial Art" to "martial-art", "Martial Arts" to "martial-arts", "Mature" to "mature",
            "Mecha" to "mecha", "Medical" to "medical", "Military" to "military",
            "Monster" to "monster", "Monster Girls" to "monster-girls", "Monsters" to "monsters",
            "Murim" to "murim", "Music" to "music", "Mystery" to "mystery",
            "Mystery Shounen" to "mystery-shounen", "Mythology" to "mythology", "One Shot" to "one-shot",
            "Oneshot" to "oneshot", "Parody" to "parody", "Philosophical" to "philosophical",
            "Police" to "police", "Post-Apocalyptic" to "post-apocalyptic", "Psychological" to "psychological",
            "Rebirth" to "rebirth", "Reincarnation" to "reincarnation", "Romance" to "romance",
            "Romantic Subtext" to "romantic-subtext", "Samurai" to "samurai", "School" to "school",
            "School Life" to "school-life", "Sci-fi" to "sci-fi", "Seinen" to "seinen",
            "Shotacon" to "shotacon", "Shoujo" to "shoujo", "Shoujo Ai" to "shoujo-ai",
            "Shounen" to "shounen", "Shounen Ai" to "shounen-ai", "Slice of Life" to "slice-of-life",
            "Smut" to "smut", "Space" to "space", "Sports" to "sports",
            "Superhero" to "superhero", "Supernatural" to "supernatural", "Super Power" to "super-power",
            "Survival" to "survival", "Suspense" to "suspense", "System" to "system",
            "Team Sports" to "team-sports", "Thriller" to "thriller", "Time Travel" to "time-travel",
            "Tragedy" to "tragedy", "Urban" to "urban", "Urban Fantasy" to "urban-fantasy",
            "Vampire" to "vampire", "Video Game" to "video-game", "Villainess" to "villainess",
            "Visual Arts" to "visual-arts", "Webtoon" to "webtoon", "Webtoons" to "webtoons",
            "Wuxia" to "wuxia", "Yaoi" to "yaoi", "Yuri" to "yuri",
            "Zombies" to "zombies",
        )
    }
}
