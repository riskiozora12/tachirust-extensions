package eu.kanade.tachiyomi.extension.id.kombatchtr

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
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Kombatch: Indonesian NSFW source. kombatch.cc now 301-redirects to its
 * successor kumapoi.cc (path is dropped, so the API is called on the
 * successor domain directly; same public JSON API as the KumaPoi
 * extension, live-tested 27 Dec 2026):
 *  - Browse/search: GET /api/latest?page&limit&q&genre&type&status
 *  - Popular: no popular endpoint (sort/order params are ignored,
 *    /api/popular 404, live-tested 29 Dec 2026); the site's own
 *    popular order is /api/bootstrap popularToday, then the
 *    catalogue re-sorted by views desc (cached pool, paged 30).
 *  - Detail+chapters: GET /api/series/{slug}
 *  - Reader: GET /api/read/{slug}/{chapter_number}
 * versionId = 2 so the source ID differs from Keiyoushi's Kombatch.
 * Own extension + site logo icon.
 */
class Kombatch : HttpSource() {
    init { HostLock.verify() }

    override val name = "Kombatch"
    override val baseUrl = "https://kumapoi.cc"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept", "application/json")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    // ------------------------------------------------------------------
    // Filters: genre (server-side, one included genre per request; the
    // API takes a single genre name), type, status. Excluded genres are
    // applied client-side from each item's genre list.
    // ------------------------------------------------------------------

    private class GenreFilter(name: String) : Filter.TriState(name)
    private class GenreGroup(genres: List<String>) :
        Filter.Group<GenreFilter>("Genre", genres.map { GenreFilter(it) })

    private class StatusFilter : Filter.Select<String>(
        "Status",
        arrayOf("Semua", "Ongoing", "Completed", "Hiatus"),
    ) {
        val value: String get() = arrayOf("", "Ongoing", "Completed", "Hiatus")[state]
    }

    private class TypeFilter : Filter.Select<String>(
        "Tipe",
        arrayOf("Semua", "Manga", "Manhwa", "Manhua", "Doujinshi", "Comic", "Novel"),
    ) {
        val value: String
            get() = arrayOf("", "Manga", "Manhwa", "Manhua", "Doujinshi", "Comic", "Novel")[state]
    }

    private class SortFilter : Filter.Select<String>(
        "Sort", arrayOf("Terbaru", "Populer", "Rating", "A-Z"),
    )

    override fun getFilterList(): FilterList = FilterList(
        SortFilter(),
        StatusFilter(),
        TypeFilter(),
        Filter.Separator(),
        GenreGroup(GENRES),
    )

    // ------------------------------------------------------------------
    // Lists
    // ------------------------------------------------------------------

    override suspend fun getPopularManga(page: Int): MangasPage = popular(page)
    override suspend fun getLatestUpdates(page: Int): MangasPage = browse(page)

    /**
     * Popular must differ from Latest (user screenshot 29 Dec 2026:
     * both tabs identical because both called browse()). The site
     * has no popular endpoint; its homepage popular order comes
     * from /api/bootstrap popularToday. Page 1 starts with that
     * exact order, then the catalogue (6 pages x 48) re-sorted by
     * views desc, deduped against the head, paged 30 at a time.
     * Pool cached 10 minutes.
     */
    private suspend fun popular(page: Int): MangasPage {
        val now = System.currentTimeMillis()
        var pool = popularPool
        if (pool.isEmpty() || now - popularPoolAt > POPULAR_CACHE_MS) {
            val head = runCatching {
                val array = apiGet("$baseUrl/api/bootstrap").optJSONArray("popularToday")
                    ?: JSONArray()
                (0 until array.length()).mapNotNull { i ->
                    array.optJSONObject(i)?.let { parseManga(it) }
                }
            }.getOrDefault(emptyList())
            val seen = head.map { it.url }.toMutableSet()
            val catalogue = mutableListOf<JSONObject>()
            for (p in 1..POPULAR_CATALOGUE_PAGES) {
                val items = apiGet("$baseUrl/api/latest?page=$p&limit=48")
                    .optJSONArray("items") ?: JSONArray()
                for (i in 0 until items.length()) {
                    items.optJSONObject(i)?.let { catalogue += it }
                }
            }
            val rest = catalogue
                .sortedByDescending { it.optLong("views") }
                .mapNotNull { parseManga(it) }
                .filter { seen.add(it.url) }
            pool = head + rest
            if (pool.isEmpty()) throw IOException("Daftar populer kosong / popular list empty")
            popularPool = pool
            popularPoolAt = now
        }
        val from = (page - 1) * PAGE_SIZE
        if (from >= pool.size) return MangasPage(emptyList(), false)
        val to = minOf(from + PAGE_SIZE, pool.size)
        return MangasPage(pool.subList(from, to), to < pool.size)
    }

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val included = mutableListOf<String>()
        var type = ""
        var status = ""
        val excluded = mutableSetOf<String>()
        filters.forEach { filter ->
            when (filter) {
                is StatusFilter -> status = filter.value
                is TypeFilter -> type = filter.value
                is GenreGroup -> filter.state.forEach { g ->
                    when (g.state) {
                        Filter.TriState.STATE_INCLUDE -> included += g.name
                        Filter.TriState.STATE_EXCLUDE -> excluded += g.name.lowercase(Locale.ROOT)
                    }
                }
                else -> Unit
            }
        }
        val sort = filters.filterIsInstance<SortFilter>().firstOrNull()?.state ?: 0
        return browse(
            page, query, included.firstOrNull().orEmpty(),
            type, status, excluded, included.drop(1), sort,
        )
    }

    private suspend fun browse(
        page: Int,
        query: String = "",
        genre: String = "",
        type: String = "",
        status: String = "",
        excluded: Set<String> = emptySet(),
        extraGenres: List<String> = emptyList(),
        sort: Int = 0,
    ): MangasPage {
        val builder = "$baseUrl/api/latest".toHttpUrl().newBuilder()
            .addQueryParameter("page", page.toString())
            .addQueryParameter("limit", "30")
        if (query.isNotBlank()) builder.addQueryParameter("q", query)
        if (genre.isNotBlank()) builder.addQueryParameter("genre", genre)
        if (type.isNotBlank()) builder.addQueryParameter("type", type)
        if (status.isNotBlank()) builder.addQueryParameter("status", status)
        val json = apiGet(builder.build().toString())
        val rawItems = json.optJSONArray("items") ?: JSONArray()
        val itemList = (0 until rawItems.length()).mapNotNull { rawItems.optJSONObject(it) }
        val sortedItems = when (sort) {
            1 -> itemList.sortedByDescending { it.optLong("views") }
            2 -> itemList.sortedByDescending { it.optDouble("rating") }
            3 -> itemList.sortedBy { it.optText("title").orEmpty().lowercase(Locale.ROOT) }
            else -> itemList
        }
        val items = JSONArray(sortedItems)
        val mangas = (0 until items.length()).mapNotNull { i ->
            val item = items.optJSONObject(i) ?: return@mapNotNull null
            val genres = item.optText("genres").orEmpty()
            val genreSet = genres.split(",")
                .map { it.trim().lowercase(Locale.ROOT) }.toSet()
            if (genreSet.any { it in excluded }) {
                return@mapNotNull null
            }
            if (extraGenres.isNotEmpty() &&
                !genreSet.containsAll(
                    extraGenres.map { it.lowercase(Locale.ROOT) },
                )
            ) {
                return@mapNotNull null
            }
            parseManga(item)
        }
        val totalPages = json.optInt("totalPages", page)
        return MangasPage(mangas, mangas.isNotEmpty() && page < totalPages)
    }

    private fun parseManga(item: JSONObject): SManga? {
        val slug = item.optText("slug").orEmpty()
        val title = item.optText("title").orEmpty()
        if (slug.isBlank() || title.isBlank()) return null
        return SManga.create().apply {
            url = "/manga/$slug"
            this.title = title
            thumbnail_url = absolute(item.optText("cover_image").orEmpty())
            author = item.optText("author").orEmpty().ifBlank { null }
            genre = genreChips(item.optText("genres"))
            status = parseStatus(item.optText("status").orEmpty())
        }
    }

    private fun parseStatus(text: String): Int = when {
        text.contains("ongoing", true) -> SManga.ONGOING
        text.contains("completed", true) || text.contains("complete", true) -> SManga.COMPLETED
        text.contains("hiatus", true) -> SManga.ON_HIATUS
        text.contains("cancel", true) || text.contains("dropped", true) -> SManga.CANCELLED
        else -> SManga.UNKNOWN
    }

    /**
     * The API joins genres with "," and no following space
     * ("Adult,Ahegao,Femdom,..."), while the app splits genre
     * chips on ", " — passing the raw string merged every genre
     * into one chip (user screenshot 29 Dec 2026). Split on ","
     * ourselves, trim, drop blanks and placeholder "N/A"
     * (released is often "N/A"), dedupe, rejoin with ", ".
     */
    private fun genreChips(vararg raw: String?): String? = raw
        .flatMap { it.orEmpty().split(",") }
        .map { it.trim() }
        .filter { it.isNotBlank() && !it.equals("N/A", ignoreCase = true) }
        .distinctBy { it.lowercase(Locale.ROOT) }
        .joinToString(", ")
        .ifBlank { null }

    private fun absolute(path: String): String? = when {
        path.isBlank() -> null
        path.startsWith("http") -> path
        path.startsWith("/") -> baseUrl + path
        else -> "$baseUrl/$path"
    }

    // ------------------------------------------------------------------
    // Detail + chapters
    // ------------------------------------------------------------------

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val slug = manga.url.trimEnd('/').substringAfterLast('/')
        val json = apiGet("$baseUrl/api/series/$slug")
        val series = json.optJSONObject("series")
            ?: throw IOException("Detail tidak ditemukan / series not found — ${manga.url}")
        val details = if (fetchDetails) {
            SManga.create().apply {
                url = manga.url
                title = series.optText("title").orEmpty().ifBlank { manga.title }
                thumbnail_url = absolute(series.optText("cover_image").orEmpty()) ?: manga.thumbnail_url
                author = series.optText("author").orEmpty().ifBlank { null }
                artist = series.optText("artist").orEmpty().ifBlank { null }
                description = listOfNotNull(
                    series.optText("synopsis").orEmpty().ifBlank { null },
                    series.optText("alt_title").orEmpty().ifBlank { null }
                        ?.let { "Judul alternatif: $it" },
                ).joinToString("\n\n").ifBlank { null }
                genre = genreChips(series.optText("genres"))
                status = parseStatus(series.optText("status").orEmpty())
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val array = json.optJSONArray("chapters") ?: JSONArray()
            (0 until array.length()).mapNotNull { i ->
                val ch = array.optJSONObject(i) ?: return@mapNotNull null
                val number = ch.optText("chapter_number").orEmpty()
                if (number.isBlank()) return@mapNotNull null
                SChapter.create().apply {
                    url = "/read/$slug/chapter-$number"
                    name = ch.optText("title").orEmpty().ifBlank { "Chapter $number" }
                    chapter_number = number.toFloatOrNull() ?: -1f
                    date_upload = parseIsoDate(ch.optText("published_at").orEmpty())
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

    // ------------------------------------------------------------------
    // Reader
    // ------------------------------------------------------------------

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        // /read/{slug}/chapter-{n} -> /api/read/{slug}/{n}
        val parts = chapter.url.trim('/').split("/")
        if (parts.size < 3) throw IOException("URL chapter tidak dikenal — ${chapter.url}")
        val slug = parts[1]
        val number = parts[2].removePrefix("chapter-")
        val json = apiGet("$baseUrl/api/read/$slug/$number")
        val images = json.optJSONObject("chapter")?.optJSONArray("images") ?: JSONArray()
        val urls = (0 until images.length()).mapNotNull { i ->
            absolute(images.optText(i).orEmpty())
        }
        if (urls.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        return urls.mapIndexed { index, imageUrl -> Page(index, getChapterUrl(chapter), imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    // ------------------------------------------------------------------
    // HTTP / dates
    // ------------------------------------------------------------------

    private suspend fun apiGet(url: String): JSONObject {
        val body = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        return try {
            JSONObject(body)
        } catch (e: Exception) {
            throw IOException("Respons bukan JSON / non-JSON response — $url", e)
        }
    }

    private fun parseIsoDate(text: String): Long {
        if (text.isBlank()) return 0L
        val formats = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd",
        )
        for (pattern in formats) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.ROOT).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }.parse(text)?.time
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return 0L
    }

    companion object {
        private const val PAGE_SIZE = 30
        private const val POPULAR_CATALOGUE_PAGES = 6
        private const val POPULAR_CACHE_MS = 10 * 60 * 1000L

        @Volatile private var popularPool: List<SManga> = emptyList()
        @Volatile private var popularPoolAt: Long = 0L

        // Top genres harvested from kumapoi.cc API items
        // (500 items, 29 Dec 2026); genre=MILF verified live
        // (total 1697). Generic list did not match detail tags.
        private val GENRES = listOf("MILF", "Adult", "Big Breasts", "Mature", "Nakadashi", "Drama", "Cheating", "Romance", "Seinen", "Ahegao", "Sole Male", "Netorare", "Big Ass", "Blowjob", "Sole Female", "Femdom", "Harem", "Smut", "Huge breasts", "hairy", "Incest", "Manhwa", "Big Areolae", "Virgin", "Comedy", "Group", "Beauty Mark", "Rape", "Shotacon", "Glasses", "Paizuri", "Ecchi", "Dilf", "Impregnation", "Stockings", "Big Dick", "Ffm threesome", "Pregnant", "School Girl", "Big Penis", "Fantasy", "Blackmail", "Short Hair", "Squirting", "School girl uniform", "Bbw", "Gyaru", "Mother", "Kissing", "HouseWife", "Anal", "Threesome", "Deepthroat", "Bald", "Condom", "Pubic hair", "Teacher", "Swimsuit", "Vanilla", "Cunnilingus", "Bbm", "Oyakodon", "Tankoubon", "Lingerie", "Ponytail", "Full Color", "Dark skin", "School Life", "Bikini", "Twintails", "Collar", "Exhibitionism", "Aunt", "Double Penetration", "Blowjob Face", "Ntr", "Mmf Threesome", "Filming", "Fingering", "Kemonomimi", "Handjob", "Uncensored", "Cowgirl", "Lactation", "Masturbation", "Ugly Bastard", "Parody", "Tall girl", "Cosplay", "Supernatural", "Inverted Nipples", "Pantyhose", "Widow", "Mating Press", "Bukkake", "Busty", "Creampie", "Defloration", "Tomboy", "Sex toys")
    }
}
