package eu.kanade.tachiyomi.multisrc.flamecomics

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
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.IOException

/**
 * Flame Comics (https://flamecomics.xyz) dedicated parser,
 * 29 Dec 2026.
 *
 * User screenshot: Latest showed every series 4x, most covers
 * blank. The module pointed at the generic engine, which scraped
 * the Next.js HTML: each card links /series/<id> three times and
 * covers hide inside /_next/image?url= wrappers. The site embeds
 * its data as __NEXT_DATA__ JSON (verified live 29 Dec 2026 via
 * phone proxy; VM egress times out on this host):
 *  - Popular/search: /browse pageProps.series[] (168 series,
 *    popularityRank, cover filename, categories, author).
 *    Search filters that full list locally, like the site does.
 *  - Latest: /latest pageProps.allSeries[] in site order.
 *  - Cover: https://cdn.flamecomics.xyz/uploads/images/series/
 *    <id>/<cover>?<last_edit> (HTTP 200 verified).
 *  - Detail: /series/<id> pageProps.series + chapters[]
 *    (chapter "319.00", title, token, release_date epoch sec;
 *    series/2 = 321 chapters). Chapter URL /series/<id>/<token>.
 *  - Reader: chapter pageProps.chapter.images{} keyed by page
 *    index, name per page; image URL is the chapter CDN folder
 *    + name + ?<edit_time> (14 pages verified).
 * One card per series (distinctBy url), real covers. No desktop
 * UA override: app/WebView mobile UA stays.
 * versionId = 2, host-locked, own icon.
 */
open class FlameComicsSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Flame Comics"
    override val baseUrl = "https://flamecomics.xyz"
    override val lang = "en"
    override val supportsLatest = true
    override val versionId = 2

    override suspend fun getPopularManga(page: Int): MangasPage {
        val series = browseSeries()
        val mangas = series
            // Gelombang 2: popularityRank tidak ada di payload
            // browse (168 series) sehingga sort lama = A-Z.
            // Popular asli = likes terbanyak.
            .sortedByDescending { it.optInt("likes", 0) }
            .mapNotNull { parseCard(it) }
            .distinctBy { it.url }
        return paginate(mangas, page)
    }

    // LOW-2: full list is local; page it client-side.
    private fun paginate(mangas: List<SManga>, page: Int): MangasPage {
        val from = (page - 1) * PAGE_SIZE
        if (from >= mangas.size) return MangasPage(emptyList(), false)
        val slice = mangas.subList(from, minOf(from + PAGE_SIZE, mangas.size))
        return MangasPage(slice, from + PAGE_SIZE < mangas.size)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val props = fetchProps("$baseUrl/latest")
        val all = props.optJSONArray("allSeries") ?: JSONArray()
        val mangas = (0 until all.length())
            .mapNotNull { all.optJSONObject(it) }
            .mapNotNull { parseCard(it) }
            .distinctBy { it.url }
        if (mangas.isEmpty()) {
            throw IOException("Tidak ada judul ditemukan / no titles — $baseUrl/latest")
        }
        return paginate(mangas, page)
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        // Checklist multi 31 Dec 2026: browse 168 series client,
        // categories 62 unik; semua tercentang harus ada (AND,
        // Action+Fantasy 114 dari 143/128). Status/type dari field
        // kartu yang sama.
        val needle = query.trim().lowercase()
        val genres = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.values.orEmpty()
        val status = filters.filterIsInstance<StatusFilter>()
            .firstOrNull()?.value
        val type = filters.filterIsInstance<TypeFilter>()
            .firstOrNull()?.value
        val sort = filters.filterIsInstance<SortFilter>()
            .firstOrNull()?.state ?: 0
        var items = browseSeries().filter { item ->
            val haystack = listOfNotNull(
                item.optText("title"),
                item.optJSONArray("altTitles")?.joinTexts(),
                item.optJSONArray("categories")?.joinTexts(),
                item.optJSONArray("tags")?.joinTexts(),
            ).joinToString(" ").lowercase()
            val categories = item.optJSONArray("categories")
            val categorySet = if (categories == null) {
                emptySet()
            } else {
                (0 until categories.length())
                    .mapNotNull { categories.optText(it) }.toSet()
            }
            (needle.isEmpty() || needle in haystack) &&
                categorySet.containsAll(genres) &&
                (status == null || item.optText("status") == status) &&
                (type == null || item.optText("type") == type)
        }
        items = when (sort) {
            1 -> items.sortedByDescending { it.optInt("likes", 0) }
            2 -> items.sortedByDescending { it.optLong("time", 0L) }
            3 -> items.sortedBy { it.optText("title")?.lowercase() }
            else -> items
        }
        val mangas = items.mapNotNull { parseCard(it) }
            .distinctBy { it.url }
        return paginate(mangas, page)
    }

    private class GenreCheck(name: String) :
        eu.kanade.tachiyomi.source.model.Filter.CheckBox(name)

    private class GenreGroup :
        eu.kanade.tachiyomi.source.model.Filter.Group<GenreCheck>(
            "Genre",
            listOf(
                "Action", "Fantasy", "Shounen", "Adventure",
                "Comedy", "Martial Arts", "Romance", "Drama",
                "Supernatural", "Isekai", "Psychological", "Harem",
                "Mystery", "Calm Protagonist", "School Life", "Magic",
                "Monster", "Dungeons", "Sci-fi", "Shoujo",
                "System", "Seinen", "Slice of Life", "Tragedy",
                "Murim", "Reincarnation", "Games", "Horror",
                "Regression", "Survival", "Leveling", "Revenge",
                "Official", "Mature", "Fusion Fantasy", "Thriller",
                "Historical", "Ecchi", "Academy", "Cultivation",
                "Sword and Magic", "Post-Apocalyptic", "Josei", "Apocalypse",
                "Modern Fantasy", "Video Games", "Time Travel", "Pokemon",
                "Military", "Hunter", "Zombies", "Transmigration",
                "Novel", "Noir", "Shoujo Ai", "VR",
                "Vampires", "Swordmaster", "Youth", "Ecchi comedy",
                "Betrayal", "Dragons",
            ).map { GenreCheck(it) },
        ) {
        val values: List<String>
            get() = state.filter { it.state }.map { it.name }
    }

    private class StatusFilter :
        eu.kanade.tachiyomi.source.model.Filter.Select<String>(
            "Status",
            arrayOf(
                "All", "Ongoing", "Completed", "Hiatus",
                "Dropped", "Cancelled", "Coming Soon",
            ),
        ) {
        val value: String? get() = values.getOrNull(state)?.takeIf { state > 0 }
    }

    private class TypeFilter :
        eu.kanade.tachiyomi.source.model.Filter.Select<String>(
            "Type",
            arrayOf(
                "All", "Manhwa", "Manga", "Manhua",
                "Web Novel", "Novel", "Russian", "Comic",
            ),
        ) {
        val value: String? get() = values.getOrNull(state)?.takeIf { state > 0 }
    }

    private class SortFilter :
        eu.kanade.tachiyomi.source.model.Filter.Select<String>(
            "Sort",
            arrayOf("Default", "Popular", "Latest", "Title A-Z"),
        )

    override fun getFilterList(): FilterList = FilterList(
        SortFilter(), GenreGroup(), StatusFilter(), TypeFilter(),
    )

    // MED-7: browse list cached 5 minutes instead of refetching
    // the whole catalogue on every Popular/Search call.
    @Volatile private var browseCache: List<JSONObject>? = null
    @Volatile private var browseCacheAt = 0L

    private suspend fun browseSeries(): List<JSONObject> {
        val now = System.currentTimeMillis()
        browseCache?.takeIf { now - browseCacheAt < 5 * 60 * 1000L }
            ?.let { return it }
        val props = fetchProps("$baseUrl/browse")
        val series = props.optJSONArray("series") ?: JSONArray()
        val list = (0 until series.length())
            .mapNotNull { series.optJSONObject(it) }
        browseCache = list
        browseCacheAt = System.currentTimeMillis()
        return list
    }

    private fun parseCard(item: JSONObject): SManga? {
        val id = item.optInt("series_id", 0)
        val title = item.optText("title") ?: return null
        if (id <= 0) return null
        return SManga.create().also { manga ->
            manga.title = title
            manga.url = "/series/$id"
            manga.thumbnail_url = coverUrl(item)
            manga.author = item.optJSONArray("author").joinTexts()
            manga.artist = item.optJSONArray("artist").joinTexts()
            manga.genre = item.optJSONArray("categories").joinTexts()
                ?: item.optJSONArray("tags").joinTexts()
            manga.status = parseStatus(item.optText("status"))
            manga.description = item.optText("description")
                ?.let { Jsoup.parse(it).text() }
        }
    }

    private fun coverUrl(item: JSONObject): String? {
        val cover = item.optText("cover") ?: return null
        // MED-4: cover may already be a path/URL.
        if (cover.startsWith("http")) return cover
        if (cover.startsWith("//")) return "https:$cover"
        if (cover.startsWith("/")) return baseUrl + cover
        val id = item.optInt("series_id", 0)
        if (id <= 0) return null
        val edit = item.optLong("last_edit", 0L)
        val query = if (edit > 0) "?$edit" else ""
        return "https://cdn.flamecomics.xyz/uploads/images/series/$id/$cover$query"
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val id = manga.url.substringAfterLast('/').substringBefore('?')
        val props = fetchProps("$baseUrl/series/$id")
        val series = props.optJSONObject("series")
            ?: throw IOException("Judul tidak ditemukan / title not found — ${manga.url}")
        val details = if (fetchDetails) {
            parseCard(series)?.also { it.url = manga.url } ?: manga
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val array = props.optJSONArray("chapters") ?: JSONArray()
            (0 until array.length())
                .mapNotNull { array.optJSONObject(it) }
                .mapNotNull { parseChapter(id, it) }
                .distinctBy { it.url }
                .sortedByDescending {
                    if (it.chapter_number < 0f) Float.NEGATIVE_INFINITY
                    else it.chapter_number
                }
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

    private fun parseChapter(seriesId: String, item: JSONObject): SChapter? {
        val token = item.optText("token") ?: return null
        val number = item.optText("chapter")?.toFloatOrNull() ?: -1f
        val label = if (number >= 0f) {
            "Chapter ${formatNumber(number)}"
        } else {
            "Chapter"
        }
        val title = item.optText("title")
        return SChapter.create().also { chapter ->
            chapter.url = "/series/$seriesId/$token"
            chapter.name = if (title.isNullOrBlank()) label else "$label - $title"
            chapter.chapter_number = number
            chapter.date_upload = item.optLong("release_date", 0L) * 1000L
        }
    }

    private fun formatNumber(number: Float): String =
        if (number % 1f == 0f) number.toInt().toString() else number.toString()

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val props = fetchProps(url)
        val data = props.optJSONObject("chapter")
            ?: throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "buka bab di WebView: $url",
            )
        val images = data.optJSONObject("images")
            ?: throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "buka bab di WebView: $url",
            )
        val seriesId = data.optInt("series_id", 0)
        val token = data.optText("token")
            ?: chapter.url.substringAfterLast('/')
        val edit = data.optLong("edit_time", 0L)
        val query = if (edit > 0) "?$edit" else ""
        val names = images.keys().asSequence()
            .mapNotNull { key ->
                val index = key.toIntOrNull() ?: return@mapNotNull null
                val name = images.optJSONObject(key)?.optText("name")
                    ?: return@mapNotNull null
                index to name
            }
            .sortedBy { it.first }
            .map { it.second }
            .distinct()
            .toList()
        if (names.isEmpty() || seriesId <= 0) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "buka bab di WebView: $url",
            )
        }
        return names.mapIndexed { index, name ->
            Page(
                index,
                url,
                "https://cdn.flamecomics.xyz/uploads/images/series/" +
                    "$seriesId/$token/$name$query",
            )
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private fun parseStatus(status: String?): Int =
        when (status?.lowercase()) {
            "ongoing" -> SManga.ONGOING
            "completed" -> SManga.COMPLETED
            "hiatus" -> SManga.ON_HIATUS
            "dropped", "cancelled", "canceled" -> SManga.CANCELLED
            else -> SManga.UNKNOWN
        }

    private fun JSONArray?.joinTexts(): String? {
        if (this == null) return null
        val texts = (0 until length()).mapNotNull { optText(it) }
        return texts.distinct().joinToString().ifEmpty { null }
    }

    private suspend fun fetchProps(url: String): JSONObject {
        val html = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry()
                .use { it.body.string() }
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        val script = Jsoup.parse(html).selectFirst("script#__NEXT_DATA__")
            ?: throw IOException(
                "Data situs tidak ditemukan / site data missing — " +
                    "buka di WebView: $url",
            )
        return try {
            JSONObject(script.data())
                .optJSONObject("props")
                ?.optJSONObject("pageProps")
                ?: throw IOException("Data situs kosong / empty site data — $url")
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Data situs rusak / bad site data — $url", e)
        }
    }

    private companion object {
        const val PAGE_SIZE = 24
    }
}
