package eu.kanade.tachiyomi.multisrc.comicasura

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

/**
 * Comic Asura (https://comicasura.net) dedicated parser,
 * 29 Dec 2026.
 *
 * The generic engine reported Terbaru empty, last error HTTP 404
 * /series/?page=1 (user screenshot 29 Dec 2026): this site has no
 * WordPress routes. Verified live 29 Dec 2026 via impit_tls:
 *  - Latest: /advanced-search?sort=latest&page=N, Popular:
 *    sort=bookmark, search: name=<q>; main cards are the
 *    div.grid anchors to /manga/<slug> (15/page, cover img alt =
 *    title). The POPULAR sidebar below the grid is excluded by
 *    scoping to the grid.
 *  - Detail: /manga/<slug>, h1.comic-title-content, og:image
 *    cover, genre links /manga-list/<genre>, chapter links
 *    /manga/<slug>/chapter-<n> (413 on Nano Machine, fractional
 *    numbers use chapter-1-1 for 1.1).
 *  - Reader: page imgs on imgs-*.2xstorage.com (101 pages on
 *    Nano Machine chapter 1), /thumb/ covers excluded.
 * No User-Agent override so a WebView clearance cookie stays
 * valid. versionId = 2, host-locked, own icon.
 */
abstract class ComicAsuraSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Comic Asura"
    override val lang = "en"
    override val baseUrl = "https://comicasura.net"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    private open class SelectFilter(
        name: String,
        private val options: List<Pair<String, String>>,
    ) : Filter.Select<String>(
        name,
        options.map { it.first }.toTypedArray(),
    ) {
        val value: String get() = options[state].second
    }


    private class Check(name: String) :
        eu.kanade.tachiyomi.source.model.Filter.CheckBox(name)

    private abstract class CheckGroup(
        label: String,
        options: List<Pair<String, String>>,
    ) : eu.kanade.tachiyomi.source.model.Filter.Group<Check>(
        label,
        options.map { Check(it.first) },
    ) {
        private val pairs = options
        val values: List<String>
            get() = state.mapIndexedNotNull { index, check ->
                if (check.state) pairs[index].second else null
            }
    }


    private class GenreGroup : CheckGroup(
        "Genre (gabungan)",
        listOf(
            "Action" to "action", "Adaptation" to "adaptation", "Adult" to "adult",
            "Adventure" to "adventure", "Boys Love" to "boys-love", "childhood_friends" to "childhood-friends",
            "Comedy" to "comedy", "Demons" to "demons", "Doujinshi" to "doujinshi",
            "Drama" to "drama", "Ecchi" to "ecchi", "Erotica" to "erotica",
            "Fantasy" to "fantasy", "Full Color" to "full-color", "Gender bender" to "gender-bender",
            "Harem" to "harem", "Heartwarming" to "heartwarming", "hentai" to "hentai",
            "Historical" to "historical", "Isekai" to "isekai", "Josei" to "josei",
            "Long Strip" to "long-strip", "Magic" to "magic", "Manga" to "manga",
            "Manhua" to "manhua", "Manhwa" to "manhwa", "Martial arts" to "martial-arts",
            "Mature" to "mature", "Mecha" to "mecha", "Monsters" to "monsters",
            "Mystery" to "mystery", "netorare" to "netorare", "Office Workers" to "office-workers",
            "One shot" to "one-shot", "Pornographic" to "pornographic", "Psychological" to "psychological",
            "Reincarnation" to "reincarnation", "Revenge" to "revenge", "Romance" to "romance",
            "School life" to "school-life", "Shoujo" to "shoujo", "Shounen" to "shounen",
            "Slice of life" to "slice-of-life", "sm_bdsm" to "sm-bdsm", "Smut" to "smut",
            "Super Power" to "super-power", "Supernatural" to "supernatural", "Survival" to "survival",
            "Time Travel" to "time-travel", "Tragedy" to "tragedy", "Transmigration" to "transmigration",
            "Vampires" to "vampires", "Villainess" to "villainess", "Webtoons" to "webtoons",
            "Yaoi" to "yaoi", "Yuri" to "yuri",
        ),
    )
    private class SortFilter : SelectFilter("Sort", SORTS)
    private class StatusFilter : SelectFilter("Status", STATUSES)
    private class TypeFilter : SelectFilter("Type", TYPES)

    // Genres/sort/status/type harvested live 30 Dec 2026 from
    // /genres + the /advanced-search form (waveA audit).
    // Submitting genres[] to /advanced-search returns HTTP 500
    // (re-verified 30 Dec 2026, VM and phone proxy), so genre
    // uses the proven /manga-list/<slug>?page=N route instead;
    // sort/status/type then do not apply. Without a genre they
    // go to /advanced-search, where each was verified to change
    // the result set.
    override fun getFilterList(): FilterList = FilterList(
        Filter.Header(
            "Genre tercentang digabung (OR); form situs " +
                "genres[] error 500, jadi Sort/Status/Type " +
                "hanya tanpa genre. Kosongkan pencarian " +
                "untuk memakai filter",
        ),
        GenreGroup(),
        SortFilter(),
        StatusFilter(),
        TypeFilter(),
    )

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing("$baseUrl/advanced-search?sort=bookmark&page=$page", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing("$baseUrl/advanced-search?sort=latest&page=$page", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        // Checklist 31 Dec 2026: /advanced-search genres[]
        // tetap HTTP 500 (1 dan 2 genre), arsip
        // /manga-list/<slug> hidup, jadi multi = gabungan/OR
        // arsip tiap genre (maks 12), label jujur.
        val genres = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.values.orEmpty()
        val trimmed = query.trim()
        if (trimmed.isNotBlank()) {
            if (genres.isNotEmpty()) {
                throw IOException(
                    "Kosongkan pencarian untuk memakai filter genre",
                )
            }
            val q = URLEncoder.encode(trimmed, "UTF-8")
            return listing(
                "$baseUrl/advanced-search?name=$q&page=$page",
                page,
            )
        }
        if (genres.isNotEmpty()) {
            if (genres.size > 12) {
                throw IOException(
                    "Maksimal 12 genre sekaligus / max 12 genres",
                )
            }
            val mangas = mutableListOf<SManga>()
            var hasNext = false
            for (genre in genres) {
                val result = listing(
                    "$baseUrl/manga-list/$genre?page=$page",
                    page,
                    emptyIsError = false,
                )
                mangas += result.mangas
                if (result.hasNextPage) hasNext = true
            }
            val deduped = mangas.distinctBy { it.url }
            if (deduped.isEmpty() && page == 1) {
                throw IOException("Tidak ada hasil / no results — $name")
            }
            return MangasPage(deduped, deduped.isNotEmpty() && hasNext)
        }
        val sort = filters.filterIsInstance<SortFilter>()
            .firstOrNull()?.value ?: "latest"
        val status = filters.filterIsInstance<StatusFilter>()
            .firstOrNull()?.value ?: "all"
        val type = filters.filterIsInstance<TypeFilter>()
            .firstOrNull()?.value ?: "all"
        return listing(
            "$baseUrl/advanced-search?sort=$sort&status=$status" +
                "&type=$type&page=$page",
            page,
        )
    }

    private suspend fun listing(
        url: String,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val doc = fetchDocument(url)
        val mangas = doc.select("div.grid > a[href*=/manga/]")
            .mapNotNull { link ->
                val href = link.attr("href").substringBefore("?")
                val slug = href.substringAfter("/manga/")
                    .substringBefore("/")
                if (slug.isBlank()) return@mapNotNull null
                val img = link.selectFirst("img")
                    ?: return@mapNotNull null
                val title = img.attr("alt").trim()
                if (title.isBlank()) return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = "/manga/$slug"
                    manga.thumbnail_url = img.attr("src")
                        .takeIf { it.startsWith("http") }
                }
            }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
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
        val title = doc.selectFirst("h1.comic-title-content")
            ?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("h1")?.text()?.trim()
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
                    .selectFirst("meta[property=og:description]")
                    ?.attr("content")?.trim()
                    ?.takeIf { it.isNotBlank() }
                created.genre = doc.select("a[href*=/manga-list/]")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.status = if (
                    doc.body().text().contains("Completed", true)
                ) {
                    SManga.COMPLETED
                } else {
                    SManga.ONGOING
                }
                created.initialized = true
            }
        } else {
            manga
        }
        val slug = manga.url.substringAfter("/manga/")
            .substringBefore("/")
        val chapterList = if (fetchChapters) {
            doc.select("a[href*=/manga/$slug/chapter-]")
                .mapNotNull { link ->
                    val href = link.attr("href").substringBefore("?")
                    val raw = href.substringAfterLast("/chapter-")
                        .removeSuffix("/")
                    val number = raw.replace("-", ".").toFloatOrNull()
                        ?: return@mapNotNull null
                    SChapter.create().also { chapter ->
                        chapter.url = "/manga/$slug/chapter-$raw"
                        chapter.name = link.attr("title").trim()
                            .takeIf { it.isNotBlank() }
                            ?: "Chapter " + formatNumber(number)
                        chapter.chapter_number = number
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
        val images = doc.select("img[src*=2xstorage.com]")
            .map { it.attr("src") }
            .filter { it.startsWith("http") && !it.contains("/thumb/") }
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

    private fun formatNumber(number: Float): String =
        if (number % 1f == 0f) {
            number.toInt().toString()
        } else {
            number.toString()
        }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        if (body.contains("Just a moment") &&
            !body.contains("/manga/")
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
        private val SORTS = listOf(
            "Latest" to "latest",
            "Rating" to "rating",
            "Bookmark" to "bookmark",
            "Name A-Z" to "name_asc",
            "Name Z-A" to "name_desc",
        )
        private val STATUSES = listOf(
            "All" to "all",
            "Completed" to "completed",
            "Ongoing" to "ongoing",
            "Pending" to "pending",
        )
        private val TYPES = listOf(
            "All" to "all",
            "Manga" to "manga",
            "One-shot" to "one-shot",
            "Novel" to "novel",
            "Manhwa" to "manhwa",
            "Manhua" to "manhua",
        )
    }
}
