package eu.kanade.tachiyomi.multisrc.baetoon

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.multisrc.hostlock.optText
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Headers
import org.json.JSONArray
import org.jsoup.Jsoup
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Baetoon (https://baetoon.com) dedicated parser, 29 Dec 2026.
 *
 * User screenshot: detail showed 0 chapters. The module pointed at
 * the generic engine, which probes Madara/MangaThemesia routes;
 * Baetoon is a Next.js site with its own JSON API. Logic adapted
 * from the upstream Keiyoushi Baetoon parser (Apache-2.0) and
 * verified live via impit_tls:
 *  - Popular: /api/titles/search?sort=most-view&page=N&limit=24
 *  - Latest: sort=lastest-updates (site spelling), search adds
 *    text=<query>. Cards carry seriesHref + coverNormal.
 *  - Detail: /api/titles/<id> -> metadata + chapters[] grouped by
 *    upload source; one upload per source kept (upstream default),
 *    scanlator = sourceName. Afterlife Diner: 155 chapters.
 *  - Reader: /api/chapters/<id> -> pages[] image URLs (87 pages
 *    verified on Afterlife Diner chapter 150).
 * Manga/chapter URLs stay the site paths (/title-detail/<slug>-<id>,
 * /chapter-detail/<id>) so library entries from the generic build
 * keep working; the API id is the last path segment part.
 * No desktop UA override: app/WebView mobile UA stays.
 * versionId = 2, host-locked, own icon.
 */
open class BaetoonSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Baetoon"
    override val baseUrl = "https://baetoon.com"
    override val lang = "en"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/advanced-search")
        .set("Accept", "application/json")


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

    private class SelectFilter(
        name: String,
        private val options: List<Pair<String, String>>,
    ) : eu.kanade.tachiyomi.source.model.Filter.Select<String>(
        name,
        options.map { it.first }.toTypedArray(),
    ) {
        val value: String get() = options[state].second
    }


    private class GenreGroup : CheckGroup(
        "Genre (gabungan)",
        listOf(
            "4-koma" to "4-koma", "action" to "action", "adaptation" to "adaptation",
            "adventure" to "adventure", "aliens" to "aliens", "animals" to "animals",
            "anthology" to "anthology", "award-winning" to "award-winning", "boys-love" to "boys-love",
            "comedy" to "comedy", "comic" to "comic", "cooking" to "cooking",
            "crime" to "crime", "crossdressing" to "crossdressing", "delinquents" to "delinquents",
            "demons" to "demons", "doujinshi" to "doujinshi", "drama" to "drama",
            "ecchi" to "ecchi", "fan-colored" to "fan-colored", "fantasy" to "fantasy",
            "full-color" to "full-color", "genderswap" to "genderswap", "ghosts" to "ghosts",
            "girls-love" to "girls-love", "gore" to "gore", "gyaru" to "gyaru",
            "harem" to "harem", "historical" to "historical", "horror" to "horror",
            "isekai" to "isekai", "josei-w" to "josei-w", "loli" to "loli",
            "long-strip" to "long-strip", "mafia" to "mafia", "magic" to "magic",
            "magical-girls" to "magical-girls", "manga" to "manga", "manhua" to "manhua",
            "manhwa" to "manhwa", "martial-arts" to "martial-arts", "mature" to "mature",
            "mecha" to "mecha", "medical" to "medical", "military" to "military",
            "monster-girls" to "monster-girls", "monsters" to "monsters", "music" to "music",
            "mystery" to "mystery", "ninja" to "ninja", "office-workers" to "office-workers",
            "official-colored" to "official-colored", "oneshot" to "oneshot", "philosophical" to "philosophical",
            "police" to "police", "post-apocalyptic" to "post-apocalyptic", "psychological" to "psychological",
            "reincarnation" to "reincarnation", "reverse-harem" to "reverse-harem", "romance" to "romance",
            "samurai" to "samurai", "school-life" to "school-life", "sci-fi" to "sci-fi",
            "seinen" to "seinen", "self-published" to "self-published", "sexual-violence" to "sexual-violence",
            "shoujo-g" to "shoujo-g", "shounen-ai" to "shounen-ai", "slice-of-life" to "slice-of-life",
            "sports" to "sports", "superhero" to "superhero", "supernatural" to "supernatural",
            "survival" to "survival", "thriller" to "thriller", "time-travel" to "time-travel",
            "traditional-games" to "traditional-games", "tragedy" to "tragedy", "vampires" to "vampires",
            "video-games" to "video-games", "villainess" to "villainess", "virtual-reality" to "virtual-reality",
            "web-comic" to "web-comic", "wuxia" to "wuxia", "yaoi" to "yaoi",
            "zombies" to "zombies",
        ),
    )

    override fun getFilterList(): FilterList = FilterList(
        eu.kanade.tachiyomi.source.model.Filter.Header(
            "Genre tercentang digabung (OR); API situs " +
                "mengabaikan filter genre",
        ),
        GenreGroup(),
    )


    override suspend fun getPopularManga(page: Int): MangasPage =
        searchTitles(page, "most-view", "")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        searchTitles(page, "lastest-updates", "")

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        // Checklist 31 Dec 2026: API titles/search mengabaikan
        // genre/tags (total tetap), arsip /genre/<slug> satu
        // genre saja, jadi multi = gabungan/OR arsip tiap
        // genre, label jujur. Query teks + genre error
        // terlihat (rute search API tidak memfilter genre).
        val genres = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.values.orEmpty()
        if (genres.isEmpty()) {
            return searchTitles(page, "most-view", query.trim())
        }
        if (query.isNotBlank()) {
            throw IOException(
                "Kosongkan pencarian untuk memakai filter genre",
            )
        }
        if (genres.size > 12) {
            throw IOException(
                "Maksimal 12 genre sekaligus / max 12 genres",
            )
        }
        val mangas = mutableListOf<SManga>()
        var hasNext = false
        for (genre in genres) {
            val genreUrl = "$baseUrl/genre/$genre" +
                if (page > 1) "?page=$page" else ""
            val doc = Jsoup.parse(
                client.newCall(GET(genreUrl, headers))
                    .awaitSuccessRetry().use { it.body.string() },
                genreUrl,
            )
            mangas += doc.select("a[href^=/title-detail/]")
                .mapNotNull { link ->
                    val img = link.selectFirst("img")
                    val title = img?.attr("alt")?.trim()
                        ?.takeIf { it.isNotBlank() }
                        ?: link.text().trim()
                            .takeIf { it.isNotBlank() }
                        ?: return@mapNotNull null
                    SManga.create().also { manga ->
                        manga.title = title
                        manga.url = link.attr("href")
                            .substringBefore("?")
                        manga.thumbnail_url = img?.attr("abs:src")
                            ?.takeIf { it.startsWith("http") }
                    }
                }
            if (doc.select("a[href*=page=${page + 1}]").isNotEmpty()) {
                hasNext = true
            }
        }
        val deduped = mangas.distinctBy { it.url }
        if (deduped.isEmpty() && page == 1) {
            throw IOException("Tidak ada judul — genre terpilih")
        }
        return MangasPage(deduped, deduped.isNotEmpty() && hasNext)
    }

    private suspend fun searchTitles(
        page: Int,
        sort: String,
        query: String,
    ): MangasPage {
        val url = buildString {
            append("$baseUrl/api/titles/search?sort=$sort&page=$page&limit=24")
            if (query.isNotBlank()) {
                append("&text=")
                append(URLEncoder.encode(query, "UTF-8"))
            }
        }
        val root = fetchJson(url)
        val data = root.optJSONArray("data") ?: JSONArray()
        val mangas = (0 until data.length()).mapNotNull { index ->
            val item = data.optJSONObject(index) ?: return@mapNotNull null
            val title = item.optText("title") ?: return@mapNotNull null
            val path = item.optText("seriesHref")
                ?: item.optText("id")?.let { "/title-detail/$it" }
                ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = path.substringBefore('?')
                manga.thumbnail_url = item.optText("coverNormal")
                manga.author = item.optText("author")
                    ?.takeUnless { it in PLACEHOLDER_CREATORS }
                manga.genre = item.optJSONArray("tags").joinTexts()
                manga.status = parseStatus(item.optText("status"))
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Tidak ada judul ditemukan / no titles — $url")
        }
        val pagination = root.optJSONObject("pagination")
        val hasNext = pagination != null &&
            pagination.optInt("page", page) <
            pagination.optInt("totalPages", page)
        return MangasPage(mangas, hasNext)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val id = manga.url.substringAfterLast('/').substringAfterLast('-')
        val data = fetchJson("$baseUrl/api/titles/$id")
            .optJSONObject("data")
            ?: throw IOException("Judul tidak ditemukan / title not found — ${manga.url}")
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = data.optText("title") ?: manga.title
                created.thumbnail_url = data.optText("coverNormal")
                    ?: manga.thumbnail_url
                created.author = data.optText("author")
                    ?.takeUnless { it in PLACEHOLDER_CREATORS }
                created.artist = data.optText("artist")
                    ?.takeUnless { it in PLACEHOLDER_CREATORS }
                    ?: created.author
                created.genre = listOfNotNull(
                    data.optText("type"),
                ).plus(data.optJSONArray("tags").texts())
                    .plus(data.optJSONArray("keywords").texts())
                    .distinct().joinToString().ifEmpty { null }
                created.status = parseStatus(data.optText("status"))
                created.description = data.optText("description")
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            parseChapters(data.optJSONArray("chapters"))
        } else {
            chapters
        }
        // Gelombang 2: urutan chapter terbaru-dulu dipastikan,
        // tidak ikut urutan API/situs yang bisa ascending.
        return SMangaUpdate(
            details,
            chapterList.sortedWith(
                compareByDescending<SChapter> { it.chapter_number }
                    .thenByDescending { it.date_upload },
            ),
        )
    }

    private fun parseChapters(chapters: JSONArray?): List<SChapter> {
        if (chapters == null) return emptyList()
        return (0 until chapters.length()).flatMap { index ->
            val chapter = chapters.optJSONObject(index)
                ?: return@flatMap emptyList()
            val name = chapter.optText("title")
                ?: chapter.optText("number")?.let { "Chapter $it" }
                ?: return@flatMap emptyList()
            val number = chapter.optText("number")?.toFloatOrNull() ?: -1f
            val sources = chapter.optJSONArray("sources")
            val uploads = if (sources == null || sources.length() == 0) {
                listOf(chapter)
            } else {
                (0 until sources.length()).mapNotNull {
                    sources.optJSONObject(it)
                }
            }
            uploads
                .distinctBy { it.optText("sourceName") }
                .mapNotNull { upload ->
                    val uploadId = upload.optText("id")
                        ?: return@mapNotNull null
                    SChapter.create().also { created ->
                        created.url = "/chapter-detail/$uploadId"
                        created.name = name
                        created.chapter_number = number
                        created.scanlator = upload.optText("sourceName")
                        created.date_upload =
                            parseIsoDate(upload.optText("datetime"))
                    }
                }
        }.distinctBy { it.url }
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val id = chapter.url.substringAfterLast('/')
        val url = "$baseUrl/api/chapters/$id"
        val data = fetchJson(url).optJSONObject("data")
            ?: throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "buka bab di WebView: ${getChapterUrl(chapter)}",
            )
        val pages = data.optJSONArray("pages").texts().distinct()
        if (pages.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "buka bab di WebView: ${getChapterUrl(chapter)}",
            )
        }
        return pages.mapIndexed { index, imageUrl ->
            Page(index, getChapterUrl(chapter), imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private fun parseStatus(status: String?): Int =
        when (status?.lowercase()) {
            "ongoing" -> SManga.ONGOING
            "completed" -> SManga.COMPLETED
            "hiatus", "paused" -> SManga.ON_HIATUS
            "dropped", "cancelled", "canceled" -> SManga.CANCELLED
            else -> SManga.UNKNOWN
        }

    private fun parseIsoDate(text: String?): Long {
        if (text.isNullOrBlank()) return 0L
        return runCatching {
            val format = SimpleDateFormat(
                "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
                Locale.US,
            ).apply { timeZone = TimeZone.getTimeZone("UTC") }
            format.parse(text)?.time ?: 0L
        }.getOrDefault(0L)
    }

    private fun JSONArray?.texts(): List<String> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { optText(it) }
    }

    private fun JSONArray?.joinTexts(): String? =
        texts().distinct().joinToString().ifEmpty { null }

    private suspend fun fetchJson(url: String): JSONObject = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        JSONObject(body)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        // Site placeholder for titles with no credited creators.
        private val PLACEHOLDER_CREATORS =
            setOf("Korean Creator", "Korean Studio")
    }
}
