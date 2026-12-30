package eu.kanade.tachiyomi.multisrc.alphamanga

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
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Alpha Manga (https://www.alpha-manga.com) dedicated parser,
 * 29 Dec 2026.
 *
 * The English batch pointed this module at the generic engine,
 * which probes Madara/MangaThemesia listing URLs, so Terbaru
 * failed with "no titles parsed", last error empty response on
 * the series archive page (user screenshot 29 Dec 2026).
 * alpha-manga.com is the official Alpha Manga site (Vue/Laravel),
 * not a WordPress manga theme. Verified live the same day
 * (skill impit_tls):
 *  - Latest/search: GET /manga/search.json?page=<n>[&query=<q>]
 *    -> {data:[{manga_sele_id,title,author_names,
 *    banner_image_url,detail_url}], total, has_more, page},
 *    20/page, default order = recently updated (105 total).
 *    There is no sort parameter; Popular is the homepage
 *    "Trending" section (.p-top-trending__rank-item cards).
 *  - Detail: GET /manga/<id> HTML (h1, .p-manga-detail__authors,
 *    __status, __tags, __about-text) plus a chapter-list element
 *    whose :initial-episodes attribute is a JSON array
 *    [{story_no,episode_no,title,update_date,status,viewer_url}]
 *    with status "free" or "unlock".
 *  - Reader: GET /manga/<id>/<episode> HTML; free episodes carry
 *    viewer-manga-horizontal v-bind:pages = JSON array of signed
 *    webp page URLs wrapped in "first"/"last" markers. Unlock
 *    episodes serve an unlock form instead of pages: those error
 *    honestly (open WebView / unlock on the site), never faked.
 * No desktop UA override: the app/WebView mobile UA stays.
 * versionId = 2, host-locked, own icon.
 */
abstract class AlphaMangaSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Alpha Manga"
    override val lang = "en"
    override val baseUrl = "https://www.alpha-manga.com"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")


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
        "Genre",
        listOf(
            "Action" to "1003", "Anime" to "1041", "Reincarnation" to "1005",
            "Romance" to "1033", "Shojo" to "1002", "Shonen" to "1001",
            "Slice of Life" to "1057", "Villainess" to "1037",
        ),
    )

    override fun getFilterList(): FilterList = FilterList(GenreGroup())


    override suspend fun getPopularManga(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val document = fetchDocument("$baseUrl/")
        val mangas = document
            .select(".p-top-trending__rank-item a.c-manga-card")
            .mapNotNull { card ->
                val url = card.attr("abs:href")
                    .removePrefix(baseUrl)
                    .takeIf { it.startsWith("/manga/") }
                    ?: return@mapNotNull null
                val title = card.selectFirst(".c-manga-card__title")
                    ?.text()?.trim()?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = url
                    manga.thumbnail_url = card
                        .selectFirst("img.c-manga-card__image")
                        ?.attr("abs:src")?.takeIf { it.isNotBlank() }
                }
            }.distinctBy { it.url }
        if (mangas.isEmpty()) {
            throw IOException(
                "Tidak ada judul ditemukan / no titles parsed " +
                    "(popular Trending) — $baseUrl/",
            )
        }
        return MangasPage(mangas, false)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        searchPage(page, "")

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        // Checklist AND 31 Dec 2026: search.json genre=id
        // satu saja (koma redirect home, repeat=terakhir),
        // total katalog kecil (105, genre 17-35), jadi iris
        // daftar lengkap tiap genre client-side, cache
        // 10 menit. Query+genre gabung server terbukti
        // (q=a 105 -> q=a+genre1003 35, q ngawur+genre 0).
        val trimmed = query.trim()
        val genres = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.values.orEmpty()
        if (genres.size <= 1) {
            return searchPage(page, trimmed, genres.firstOrNull())
        }
        val key = (genres + trimmed).joinToString("|")
        val now = System.currentTimeMillis()
        val cached = intersectCache
        val all = if (cached != null && cached.first == key &&
            now - cached.third < 600_000L
        ) {
            cached.second
        } else {
            var result: List<SManga>? = null
            for (genre in genres) {
                val items = mutableListOf<SManga>()
                var p = 1
                while (p <= 10) {
                    val url = buildString {
                        append("$baseUrl/manga/search.json?page=$p")
                        append("&genre=$genre")
                        if (trimmed.isNotBlank()) {
                            append("&query=")
                            append(URLEncoder.encode(trimmed, "UTF-8"))
                        }
                    }
                    val json = fetchJson(url)
                    val data = json.optJSONArray("data")
                    if (data != null) {
                        items += (0 until data.length())
                            .mapNotNull { index ->
                                val item = data.optJSONObject(index)
                                    ?: return@mapNotNull null
                                val title = item.optText("title")
                                    ?: return@mapNotNull null
                                val detailUrl =
                                    item.optText("detail_url")
                                        ?.removePrefix(baseUrl)
                                        ?.takeIf {
                                            it.startsWith("/manga/")
                                        }
                                        ?: return@mapNotNull null
                                SManga.create().also { manga ->
                                    manga.title = title
                                    manga.url = detailUrl
                                    manga.thumbnail_url =
                                        item.optText("banner_image_url")
                                    manga.author =
                                        item.optText("author_names")
                                }
                            }
                    }
                    if (!json.optBoolean("has_more", false)) break
                    p++
                }
                val deduped = items.distinctBy { it.url }
                result = if (result == null) {
                    deduped
                } else {
                    val urls = deduped.map { it.url }.toSet()
                    result.filter { it.url in urls }
                }
                if (result.isEmpty()) break
            }
            val final = result.orEmpty()
            intersectCache = Triple(key, final, now)
            final
        }
        val from = (page - 1) * 20
        if (from >= all.size) return MangasPage(emptyList(), false)
        val slice = all.subList(from, minOf(from + 20, all.size))
        return MangasPage(slice, from + 20 < all.size)
    }

    private var intersectCache: Triple<String, List<SManga>, Long>? = null

    private suspend fun searchPage(
        page: Int,
        query: String,
        genre: String? = null,
    ): MangasPage {
        val url = buildString {
            append("$baseUrl/manga/search.json?page=$page")
            if (genre != null) append("&genre=$genre")
            if (query.isNotBlank()) {
                append("&query=")
                append(URLEncoder.encode(query, "UTF-8"))
            }
        }
        val json = fetchJson(url)
        val data = json.optJSONArray("data")
        val mangas = if (data == null) {
            emptyList()
        } else {
            (0 until data.length()).mapNotNull { index ->
                val item = data.optJSONObject(index)
                    ?: return@mapNotNull null
                val title = item.optText("title")
                    ?: return@mapNotNull null
                val detailUrl = item.optText("detail_url")
                    ?.removePrefix(baseUrl)
                    ?.takeIf { it.startsWith("/manga/") }
                    ?: return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = detailUrl
                    manga.thumbnail_url =
                        item.optText("banner_image_url")
                    manga.author = item.optText("author_names")
                }
            }.distinctBy { it.url }
        }
        if (mangas.isEmpty() && page == 1) {
            throw IOException(
                "Tidak ada hasil / no results — $name: $query",
            )
        }
        return MangasPage(mangas, json.optBoolean("has_more", false))
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) {
            return SMangaUpdate(manga, chapters)
        }
        val document = fetchDocument(baseUrl + manga.url)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = document.selectFirst("h1")
                    ?.text()?.trim()?.takeIf { it.isNotBlank() }
                    ?: manga.title
                created.thumbnail_url = document
                    .selectFirst(".p-manga-detail__banner-image img")
                    ?.attr("abs:src")?.takeIf { it.isNotBlank() }
                    ?: manga.thumbnail_url
                val authors = document
                    .selectFirst(".p-manga-detail__authors")
                    ?.text()?.trim()
                created.author = authors
                    ?.substringBefore("/ Author")?.trim()
                    ?.substringAfterLast("Illustrator")?.trim()
                    ?.takeIf { it.isNotBlank() } ?: manga.author
                created.artist = authors
                    ?.substringBefore("/ Illustrator")?.trim()
                    ?.takeIf { it.isNotBlank() }
                created.genre = document
                    .select(".p-manga-detail__tags a")
                    .joinToString { it.text().trim() }
                    .takeIf { it.isNotBlank() }
                created.description = document
                    .selectFirst(".p-manga-detail__about-text")
                    ?.text()?.trim()?.takeIf { it.isNotBlank() }
                created.status = when (
                    document.selectFirst(".p-manga-detail__status")
                        ?.text()?.trim()?.lowercase()
                ) {
                    "ongoing" -> SManga.ONGOING
                    "completed" -> SManga.COMPLETED
                    else -> SManga.UNKNOWN
                }
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            parseChapters(document)
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    private fun parseChapters(document: Document): List<SChapter> {
        val raw = document.selectFirst("chapter-list")
            ?.attr(":initial-episodes")?.takeIf { it.isNotBlank() }
            ?: Regex(
                """:initial-episodes='(\[.*?\])'""",
                RegexOption.DOT_MATCHES_ALL,
            ).find(document.html())?.groupValues?.get(1)
            ?: return emptyList()
        val episodes = try {
            JSONArray(raw)
        } catch (e: Exception) {
            return emptyList()
        }
        val dateFormat = SimpleDateFormat(
            "MMM dd, yyyy HH:mm",
            Locale.US,
        )
        return (0 until episodes.length()).mapNotNull { index ->
            val episode = episodes.optJSONObject(index)
                ?: return@mapNotNull null
            val viewerUrl = episode.optText("viewer_url")
                ?.removePrefix(baseUrl)
                ?.takeIf { it.startsWith("/manga/") }
                ?: return@mapNotNull null
            val title = episode.optText("title")
                ?: "Chapter ${episode.optInt("story_no", index + 1)}"
            val locked = episode.optText("status") == "unlock"
            SChapter.create().also { chapter ->
                chapter.url = viewerUrl
                chapter.name = if (locked) "$title 🔒" else title
                chapter.chapter_number =
                    episode.optInt("story_no", 0).toFloat()
                chapter.date_upload = episode.optText("update_date")
                    ?.let {
                        try {
                            dateFormat.parse(it)?.time ?: 0L
                        } catch (e: Exception) {
                            0L
                        }
                    } ?: 0L
            }
        }
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val document = fetchDocument(baseUrl + chapter.url)
        val raw = document.selectFirst("viewer-manga-horizontal")
            ?.attr("v-bind:pages")?.takeIf { it.isNotBlank() }
        val images = if (raw == null) {
            emptyList()
        } else {
            try {
                val pages = JSONArray(raw)
                (0 until pages.length())
                    .mapNotNull { pages.opt(it) as? String }
                    .filter { it.startsWith("http") }
                    .distinct()
            } catch (e: Exception) {
                emptyList()
            }
        }
        if (images.isEmpty()) {
            throw IOException(
                "Bab terkunci / chapter locked (unlock) — buka " +
                    "dalam WebView untuk login/unlock di situs: " +
                    baseUrl + chapter.url,
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, baseUrl + chapter.url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url

    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers))
            .awaitSuccessRetry().use { it.body.string() }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException(
            "HTTP gagal / request failed: ${e.message} — $url",
            e,
        )
    }

    private suspend fun fetchJson(url: String): JSONObject = try {
        val body = client.newCall(GET(url, headers))
            .awaitSuccessRetry().use { it.body.string() }
        JSONObject(body)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException(
            "HTTP gagal / request failed: ${e.message} — $url",
            e,
        )
    }

    companion object {
        private val GENRES = listOf(
            "Action" to "1003",
            "Anime" to "1041",
            "Reincarnation" to "1005",
            "Romance" to "1033",
            "Shojo" to "1002",
            "Shonen" to "1001",
            "Slice of Life" to "1057",
            "Villainess" to "1037",
        )
    }
}
