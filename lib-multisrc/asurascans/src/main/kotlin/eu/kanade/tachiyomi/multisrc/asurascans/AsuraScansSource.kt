package eu.kanade.tachiyomi.multisrc.asurascans

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.multisrc.hostlock.optText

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
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLEncoder

/**
 * Asura Scans (https://asurascans.com) dedicated parser, 29 Dec 2026.
 *
 * The generic engine reported "Gagal untuk menembus Cloudflare" and
 * 0 chapters on detail while WebView opened the site fine (user
 * screenshot 29 Dec 2026): normal Astro SSR pages carry the
 * Cloudflare challenge-platform beacon, which the generic engine
 * mistook for a challenge. This parser never treats that beacon
 * alone as a challenge; only a real "Just a moment" page errors.
 * Routes verified live 29 Dec 2026 via impit_tls (all HTTP 200):
 *  - Latest: /browse/comics (default sort = latest), Popular:
 *    /browse/comics?sort=popular, search:
 *    /browse/comics?search=<q>; pagination &page=N (20 cards/page,
 *    card = a[href^=/comics/] with cover img alt = title).
 *  - Detail: /comics/<slug>-<token>, h1 title, genre links
 *    /browse?genres=..., chapter links .../chapter/<number>
 *    (13 chapters on the screenshot title).
 *  - Reader: chapter page imgs on cdn.asurascans.com under
 *    /asura-images/chapters/ (30 pages on chapter 1).
 * Genre filter (30 Dec 2026, waveF): the SSR /browse page ignores
 * ?genres= (audit waveA: 19/20 overlap), but the site's own
 * BrowseFilters island calls GET /api/series?sort=latest&order=desc
 * &limit=20&offset=<n>&genres=<slug>[&search=<q>] — verified live
 * via impit_tls: all total=435, romance total=23 (all 23 carry the
 * romance slug, page 2 = 3), romance+action total=15,
 * search=field+romance total=2, violence=7/game=25/demon=9;
 * xianxia is in the site genre list but currently has 0 series
 * (data=null) and honestly returns empty. Genre list (37) is the
 * site's availableGenres from the /browse props. No genre selected
 * keeps the proven HTML listing path unchanged.
 * No User-Agent override: the WebView clearance cookie must stay
 * valid if Cloudflare ever does challenge. versionId = 2,
 * host-locked, own icon.
 */
abstract class AsuraScansSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Asura Scans"
    override val lang = "en"
    override val baseUrl = "https://asurascans.com"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    // Checklist multi 31 Dec 2026: /api/series genres= koma = AND
    // (action 407, comedy 92, action,comedy 87); status/type/sort
    // API terbukti (ongoing/completed/hiatus, manhwa/manga/manhua,
    // popular/latest/title asc-desc beda judul pertama).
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
        arrayOf("All", "Ongoing", "Completed", "Hiatus"),
    ) {
        val value: String?
            get() = arrayOf(null, "ongoing", "completed", "hiatus")
                .getOrNull(state)
    }

    private class TypeFilter : Filter.Select<String>(
        "Type",
        arrayOf("All", "Manhwa", "Manga", "Manhua"),
    ) {
        val value: String?
            get() = arrayOf(null, "manhwa", "manga", "manhua")
                .getOrNull(state)
    }

    private class SortFilter : Filter.Select<String>(
        "Sort",
        arrayOf("Latest", "Popular", "Title A-Z", "Title Z-A"),
    ) {
        val sort: String
            get() = arrayOf("latest", "popular", "title", "title")[state]
        val order: String
            get() = if (state == 2) "asc" else "desc"
    }

    override fun getFilterList(): FilterList = FilterList(
        GenreGroup(), StatusFilter(), TypeFilter(), SortFilter(),
    )

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing("$baseUrl/browse/comics?sort=popular&page=$page", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing("$baseUrl/browse/comics?page=$page", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val genres = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.values.orEmpty()
        val status = filters.filterIsInstance<StatusFilter>()
            .firstOrNull()?.value
        val type = filters.filterIsInstance<TypeFilter>()
            .firstOrNull()?.value
        val sort = filters.filterIsInstance<SortFilter>().firstOrNull()
        if (genres.isNotEmpty() || status != null || type != null ||
            (sort != null && sort.state > 0)
        ) {
            return apiListing(
                page, query.trim(), genres, status, type,
                sort?.sort ?: "latest", sort?.order ?: "desc",
            )
        }
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        return listing("$baseUrl/browse/comics?search=$q&page=$page", page)
    }

    /** Genre search via the site's own /api/series (see header). */
    private suspend fun apiListing(
        page: Int,
        query: String,
        genres: List<String>,
        status: String?,
        type: String?,
        sort: String,
        order: String,
    ): MangasPage {
        val offset = (page - 1) * PAGE_SIZE
        var url = "$baseUrl/api/series?sort=$sort&order=$order" +
            "&limit=$PAGE_SIZE&offset=$offset"
        if (genres.isNotEmpty()) {
            url += "&genres=" + genres.joinToString(",")
        }
        if (status != null) url += "&status=$status"
        if (type != null) url += "&type=$type"
        if (query.isNotBlank()) {
            url += "&search=" + URLEncoder.encode(query, "UTF-8")
        }
        val root = JSONObject(fetchBody(url))
        val data = root.optJSONArray("data")
        val mangas = mutableListOf<SManga>()
        if (data != null) {
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                val title = item.optText("title").orEmpty().trim()
                val publicUrl = item.optText("public_url").orEmpty().trim()
                if (title.isBlank() || !publicUrl.startsWith("/comics/")) {
                    continue
                }
                mangas += SManga.create().also { manga ->
                    manga.title = title
                    manga.url = publicUrl.removeSuffix("/")
                    manga.thumbnail_url = item.optText("cover").orEmpty()
                        .takeIf { it.startsWith("http") }
                    val genres = item.optJSONArray("genres")
                    if (genres != null) {
                        manga.genre = (0 until genres.length())
                            .mapNotNull {
                                genres.optJSONObject(it)
                                    ?.optText("name").orEmpty()?.trim()
                            }
                            .filter { it.isNotBlank() }
                            .joinToString()
                            .takeIf { it.isNotBlank() }
                    }
                    manga.status = when (item.optText("status").orEmpty()) {
                        "ongoing" -> SManga.ONGOING
                        "completed" -> SManga.COMPLETED
                        "hiatus" -> SManga.ON_HIATUS
                        else -> SManga.UNKNOWN
                    }
                }
            }
        }
        val meta = root.optJSONObject("meta")
        val total = meta?.optInt("total", -1) ?: -1
        val hasNext = meta?.optBoolean("has_more", false) == true ||
            (total > 0 && offset + mangas.size < total)
        // Zero is a real answer here (e.g. xianxia has no series
        // yet, or genre+query matches nothing): empty, not error.
        return MangasPage(mangas.distinctBy { it.url }, hasNext)
    }

    private suspend fun listing(url: String, page: Int): MangasPage {
        val doc = fetchDocument(url)
        val mangas = doc.select("a[href^=/comics/]").mapNotNull { link ->
            val href = link.attr("href").substringBefore("?")
            if (href.contains("/chapter/")) return@mapNotNull null
            val img = link.selectFirst("img") ?: return@mapNotNull null
            val title = img.attr("alt").trim()
            if (title.isBlank()) return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = href.removeSuffix("/")
                manga.thumbnail_url = img.attr("src")
                    .takeIf { it.startsWith("http") }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Tidak ada hasil / no results — $name")
        }
        val hasNext = doc.html().contains("page=${page + 1}")
        return MangasPage(mangas, hasNext)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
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
                    ?.takeIf { it.isNotBlank() }
                created.genre = doc.select("a[href*=/browse?genres=]")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.status = SManga.ONGOING
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select("a[href*=/chapter/]").mapNotNull { link ->
                val href = link.attr("href").substringBefore("?")
                val number = href.substringAfterLast("/chapter/")
                    .toFloatOrNull() ?: return@mapNotNull null
                SChapter.create().also { chapter ->
                    chapter.url = href.removeSuffix("/")
                    chapter.name = "Chapter " +
                        if (number % 1f == 0f) {
                            number.toInt().toString()
                        } else {
                            number.toString()
                        }
                    chapter.chapter_number = number
                    chapter.date_upload = relativeDate(link.text())
                }
            }.distinctBy { it.url }
                .sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        val images = doc.select("img[src*=/asura-images/chapters/]")
            .map { it.attr("src") }
            .filter { it.startsWith("http") }
            .distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka chapter di WebView / open the chapter in " +
                    "WebView: $baseUrl${chapter.url}",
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
            else -> return 0L
        }
        return System.currentTimeMillis() - amount * unitMs
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document =
        Jsoup.parse(fetchBody(url), url)

    private suspend fun fetchBody(url: String): String = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        // Normal pages carry the challenge-platform beacon; only a
        // real interstitial (no site content) is a challenge.
        if (body.contains("<title>Just a moment", true) &&
            !body.contains("/comics/")
        ) {
            throw IOException(
                "Cloudflare meminta verifikasi — buka situs di " +
                    "WebView dulu / open the site in WebView " +
                    "first: $url",
            )
        }
        body
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private const val PAGE_SIZE = 20

        // Site availableGenres (37) from /browse props, 30 Dec 2026.
        private val GENRES = listOf(
            "Action" to "action",
            "Adventure" to "adventure",
            "Comedy" to "comedy",
            "Crazy MC" to "crazy-mc",
            "Dark Fantasy" to "dark-fantasy",
            "Demon" to "demon",
            "Drama" to "drama",
            "Dungeons" to "dungeons",
            "Fantasy" to "fantasy",
            "Game" to "game",
            "Genius MC" to "genius-mc",
            "Isekai" to "isekai",
            "Magic" to "magic",
            "Martial Arts" to "martial-arts",
            "Murim" to "murim",
            "Mystery" to "mystery",
            "Necromancer" to "necromancer",
            "Overpowered" to "overpowered",
            "Psychological" to "psychological",
            "Regression" to "regression",
            "Reincarnation" to "reincarnation",
            "Revenge" to "revenge",
            "Romance" to "romance",
            "School Life" to "school-life",
            "Sci-fi" to "sci-fi",
            "Shoujo" to "shoujo",
            "Shounen" to "shounen",
            "Slice of Life" to "slice-of-life",
            "Supernatural" to "supernatural",
            "System" to "system",
            "Tower" to "tower",
            "Tragedy" to "tragedy",
            "Transmigration" to "transmigration",
            "Villain" to "villain",
            "Violence" to "violence",
            "Wuxia" to "wuxia",
            "Xianxia" to "xianxia",
        )

        private val RELATIVE_REGEX =
            Regex("""(\d+)\s+(minute|minutes|hour|hours|day|days|week|weeks|month|months)\s+ago""")
    }
}
