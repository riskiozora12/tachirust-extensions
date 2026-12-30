package eu.kanade.tachiyomi.multisrc.comizy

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
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Comizy (https://comizy.io) dedicated parser, 29 Dec 2026.
 *
 * User screenshot: chapter names mangled as
 * "23Chapter 23Newjust now00", 15 chapters missing, and a
 * numberless "Start Reading" entry. Cause proven live
 * (impit_tls): the generic engine read the detail page anchors,
 * whose text is "<n>Chapter <n>New<relative date>00", and the
 * page only anchors the latest 20 chapters plus a
 * "Start Reading" link to chapter 1 -- chapters 2..16 of the
 * screenshot title had no anchor at all.
 *
 * Upstream Keiyoushi Comizy (Apache-2.0) uses the "mangak"
 * theme: JSON API at api.comizy.io plus the Next.js
 * initialManga/initialChapter payloads. Adapted here:
 *  - Popular/Latest/search: GET api.comizy.io/titles/search
 *    ?sort=views_today|latest, q=<query>, page, limit=24
 *    (live: 24 items, pagination.has_next).
 *  - Detail: initialManga in the detail HTML (id, name,
 *    cover, summary, status, authors/artists/genres).
 *  - Chapters: GET api.comizy.io/titles/<id>/chapters
 *    (live: all 36 chapters of the screenshot title, clean
 *    "Chapter N" names with a numeric number field), with
 *    the initialManga chapter list as fallback.
 *  - Reader: initialChapter.pages[].url in the chapter HTML
 *    (live: 10 pages on chapter 1).
 * No User-Agent override, so WebView clearance stays valid.
 * versionId = 2, host-locked, own icon.
 */
abstract class ComizySource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Comizy"
    override val lang = "en"
    override val baseUrl = "https://comizy.io"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    // Checklist multi 31 Dec 2026: API genres= koma = AND
    // (action/romance cap 10.000, keduanya 5.866; q+genre jalan).
    private class GenreCheck(name: String) : Filter.CheckBox(name)

    private class GenreGroup : Filter.Group<GenreCheck>(
        "Genre",
        GENRES.map { GenreCheck(it.first) },
    ) {
        val values: List<String>
            get() = state.filter { it.state }
                .map { GENRES.first { genre -> genre.first == it.name }.second }
    }

    private class SortFilter : Filter.Select<String>(
        "Sort",
        arrayOf("Default", "Latest", "Most viewed today"),
    ) {
        val value: String
            get() = arrayOf("", "latest", "views_today")[state]
    }

    // Genre slugs harvested live 30 Dec 2026 from /genres
    // (waveA audit, counts stripped from labels). Consumed via
    // the titles/search API genres=<slug> parameter, verified
    // 30 Dec 2026: genres=action returns 24/24 items carrying
    // the action genre (5/24 overlap with unfiltered),
    // genres=anthology total 32; genre=/genre_slug= are ignored
    // by the API and are not used.
    override fun getFilterList(): FilterList = FilterList(
        SortFilter(),
        GenreGroup(),
    )

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing(page, "views_today", "")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing(page, "latest", "")

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val sort = filters.filterIsInstance<SortFilter>()
            .firstOrNull()?.value.orEmpty()
        val genres = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.values.orEmpty()
        return listing(page, sort, query.trim(), genres)
    }

    private suspend fun listing(
        page: Int,
        sort: String,
        query: String,
        genres: List<String> = emptyList(),
    ): MangasPage {
        val params = mutableListOf("page=$page", "limit=24")
        if (sort.isNotBlank()) params += "sort=$sort"
        if (genres.isNotEmpty()) {
            params += "genres=" + genres.joinToString(",")
        }
        if (query.isNotBlank()) {
            params += "q=" + URLEncoder.encode(query.take(50), "UTF-8")
        }
        val data = fetchJson("$API/titles/search?" + params.joinToString("&"))
            .optJSONObject("data")
            ?: throw IOException("Respons tidak dikenal / bad response — $name")
        val items = data.optJSONArray("items")
        val mangas = if (items == null) {
            emptyList()
        } else {
            (0 until items.length()).mapNotNull { index ->
                val item = items.optJSONObject(index) ?: return@mapNotNull null
                val slug = item.optText("slug") ?: return@mapNotNull null
                val title = item.optText("name") ?: return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = "/$slug"
                    manga.thumbnail_url = item.optText("cover")
                }
            }.distinctBy { it.url }
        }
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Tidak ada hasil / no results — $name")
        }
        val hasNext = data.optJSONObject("pagination")
            ?.optBoolean("has_next", false) ?: false
        return MangasPage(mangas, hasNext)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val slug = manga.url.substringBefore('?').trim('/').substringAfterLast('/')
        val html = fetchText(baseUrl + manga.url)
        val initial = extractJsonObject(html, "initialManga")
            ?: throw IOException(
                "Detail tidak ditemukan / details not found — ${manga.url}",
            )
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = initial.optText("name") ?: manga.title
                created.thumbnail_url = initial.optText("cover")
                    ?: manga.thumbnail_url
                created.author = names(initial.optJSONArray("authors"))
                created.artist = names(initial.optJSONArray("artists"))
                created.genre = names(initial.optJSONArray("genres"))
                created.description = initial.optText("summary")
                created.status = when (
                    initial.optText("status")?.lowercase()
                ) {
                    "ongoing" -> SManga.ONGOING
                    "completed", "complete" -> SManga.COMPLETED
                    "hiatus" -> SManga.ON_HIATUS
                    "cancelled", "canceled" -> SManga.CANCELLED
                    else -> SManga.UNKNOWN
                }
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val id = initial.optText("id")
            val fromApi = if (id == null) {
                emptyList()
            } else {
                runCatching {
                    parseChapters(
                        fetchJson(
                            "$API/titles/$id/chapters?cv=" +
                                System.currentTimeMillis(),
                        ).optJSONObject("data")?.optJSONArray("chapters"),
                        slug,
                    )
                }.getOrDefault(emptyList())
            }
            fromApi.ifEmpty {
                parseChapters(initial.optJSONArray("chapters"), slug)
            }.ifEmpty {
                throw IOException(
                    "Tidak ada bab / no chapters — ${manga.url}",
                )
            }
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    private fun parseChapters(array: JSONArray?, slug: String): List<SChapter> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val chapterSlug = item.optText("slug") ?: return@mapNotNull null
            val number = item.optDouble("number", Double.NaN)
                .takeIf { !it.isNaN() }
                ?: CHAPTER_NUMBER_REGEX.find(chapterSlug)
                    ?.groupValues?.get(1)?.toDoubleOrNull()
            // Clean name from the API ("Chapter 36"); never the
            // detail anchor text with its New/date/views junk.
            val cleanName = item.optText("name")
                ?.takeIf { it.length <= 80 && !it.contains("just now", true) }
                ?: number?.let { "Chapter ${formatNumber(it)}" }
                ?: return@mapNotNull null
            SChapter.create().also { chapter ->
                chapter.url = "/$slug/$chapterSlug"
                chapter.name = cleanName
                chapter.chapter_number = number?.toFloat() ?: -1f
                chapter.date_upload = parseDate(
                    item.optText("updated_at") ?: item.optText("updatedAt")
                        ?: item.optText("date"),
                )
            }
        }.distinctBy { it.url }
            .sortedByDescending { it.chapter_number }
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val html = fetchText(baseUrl + chapter.url)
        val initial = extractJsonObject(html, "initialChapter")
            ?: throw IOException(
                "Halaman tidak ditemukan / pages not found — ${chapter.url}",
            )
        val pages = initial.optJSONArray("pages")
        val images = if (pages == null) {
            emptyList()
        } else {
            (0 until pages.length()).mapNotNull { index ->
                pages.optJSONObject(index)?.optText("url")
            }.distinct()
        }.ifEmpty {
            val array = initial.optJSONArray("images")
            if (array == null) {
                emptyList()
            } else {
                (0 until array.length()).mapNotNull { array.optText(it) }
                    .distinct()
            }
        }
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — ${chapter.url}",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, baseUrl + chapter.url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun names(array: JSONArray?): String? {
        if (array == null) return null
        return (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.optText("name")
        }.distinct().joinToString().takeIf { it.isNotBlank() }
    }

    private fun formatNumber(number: Double): String =
        if (number % 1.0 == 0.0) number.toInt().toString() else number.toString()

    private fun parseDate(value: String?): Long {
        if (value.isNullOrBlank()) return 0L
        for (pattern in DATE_PATTERNS) {
            try {
                val format = SimpleDateFormat(pattern, Locale.US)
                format.timeZone = TimeZone.getTimeZone("UTC")
                return format.parse(value)?.time ?: continue
            } catch (e: Exception) {
                // try the next pattern
            }
        }
        return 0L
    }

    /** Brace-matched JSON object after `"key":` in Next.js HTML. */
    private fun extractJsonObject(html: String, key: String): JSONObject? {
        val marker = "\"$key\":"
        var start = html.indexOf(marker)
        while (start >= 0) {
            var i = start + marker.length
            while (i < html.length && html[i].isWhitespace()) i++
            if (i < html.length && html[i] == '{') {
                var depth = 0
                var inString = false
                var escaped = false
                for (j in i until html.length) {
                    val c = html[j]
                    if (inString) {
                        when {
                            escaped -> escaped = false
                            c == '\\' -> escaped = true
                            c == '"' -> inString = false
                        }
                    } else {
                        when (c) {
                            '"' -> inString = true
                            '{' -> depth++
                            '}' -> {
                                depth--
                                if (depth == 0) {
                                    return runCatching {
                                        JSONObject(html.substring(i, j + 1))
                                    }.getOrNull()
                                }
                            }
                        }
                    }
                }
                return null
            }
            start = html.indexOf(marker, start + marker.length)
        }
        return null
    }

    private suspend fun fetchText(url: String): String = try {
        client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    private suspend fun fetchJson(url: String): JSONObject = try {
        JSONObject(fetchText(url))
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private val GENRES = listOf(
            "Action" to "action",
            "Adaptation" to "adaptation",
            "Adult" to "adult",
            "Adventure" to "adventure",
            "Anthology" to "anthology",
            "Comedy" to "comedy",
            "Comic" to "comic",
            "Cooking" to "cooking",
            "Demons" to "demons",
            "Doujinshi" to "doujinshi",
            "Drama" to "drama",
            "Ecchi" to "ecchi",
            "Fantasy" to "fantasy",
            "Full Color" to "full-color",
            "Game" to "game",
            "Gender bender" to "gender-bender",
            "Ghosts" to "ghosts",
            "Harem" to "harem",
            "Hentai" to "hentai",
            "Historical" to "historical",
            "Horror" to "horror",
            "Isekai" to "isekai",
            "Josei" to "josei",
            "Long strip" to "long-strip",
            "Magic" to "magic",
            "Manga" to "manga",
            "Manhua" to "manhua",
            "Manhwa" to "manhwa",
            "Martial arts" to "martial-arts",
            "Mature" to "mature",
            "Mecha" to "mecha",
            "Medical" to "medical",
            "Military" to "military",
            "Monster" to "monster",
            "Monster girls" to "monster-girls",
            "Monsters" to "monsters",
            "Music" to "music",
            "Mystery" to "mystery",
            "Office workers" to "office-workers",
            "One shot" to "one-shot",
            "Police" to "police",
            "Psychological" to "psychological",
            "Reincarnation" to "reincarnation",
            "Romance" to "romance",
            "School life" to "school-life",
            "Sci fi" to "sci-fi",
            "Science fiction" to "science-fiction",
            "Shoujo" to "shoujo",
            "Shoujo ai" to "shoujo-ai",
            "Shounen" to "shounen",
            "Shounen ai" to "shounen-ai",
            "Slice of life" to "slice-of-life",
            "Smut" to "smut",
            "Soft Yaoi" to "soft-yaoi",
            "Sports" to "sports",
            "Super Power" to "super-power",
            "Superhero" to "superhero",
            "Supernatural" to "supernatural",
            "Thriller" to "thriller",
            "Time travel" to "time-travel",
            "Tragedy" to "tragedy",
            "Vampire" to "vampire",
            "Vampires" to "vampires",
            "Video games" to "video-games",
            "Villainess" to "villainess",
            "Web comic" to "web-comic",
            "Webtoons" to "webtoons",
            "Worth the read" to "worth-the-read",
            "Yaoi" to "yaoi",
            "Yuri" to "yuri",
            "Zombies" to "zombies",
        )
        private const val API = "https://api.comizy.io"
        private val CHAPTER_NUMBER_REGEX =
            """chapter-(\d+(?:\.\d+)?)""".toRegex()
        private val DATE_PATTERNS = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd",
        )
    }
}
