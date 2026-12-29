package eu.kanade.tachiyomi.extension.id.soulscanstr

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
 * Soul Scans (https://s2.soulscans.fit): Indonesian custom SvelteKit site
 * with a public JSON API, live-tested 27 Dec 2026:
 *  - Browse/search: GET /api/search?type=COMIC&limit=30&page=N
 *    &sort=latest|popular&order=desc[&q=...][&genre=<slug>]
 *    -> {data:[{slug,title,poster_image_url,comic_status,comic_subtype,
 *    primary_genre,...}],total_pages}
 *  - Detail+chapters: GET /api/series/comic/{slug}
 *    -> {title,synopsis,poster_image_url,author_name,genres:[{name}],
 *    units:[{number,slug,title,created_at,is_locked}]}
 *  - Reader: GET /api/series/comic/{slug}/chapter/{unitSlug}
 *    -> {chapter:{pages:[{image_url}],is_locked}}
 * Site routes: /comic/{slug}, /comic/{slug}/chapter/{unitSlug}.
 * poster_image_url sometimes points at the internal
 * http://127.0.0.1:3000/api/uploads/... origin; the public image host is
 * imgk.soulscans.fit (same /api/uploads path), so it is rewritten.
 * Latest chapters may be premium-locked (is_locked) and then have no pages.
 * versionId = 2. Own extension + site favicon icon
 * (imgk.soulscans.fit/api/uploads/site-branding/favicon-*.png).
 */
class SoulScans : HttpSource() {
    init { HostLock.verify() }

    override val name = "Soul Scans"
    override val baseUrl = "https://s2.soulscans.fit"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept", "application/json")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")


    private class SortFilter : Filter.Select<String>("Urutan", SORT_NAMES) {
        val value: String get() = SORT_VALUES[state]
    }
    private class StatusFilter : Filter.Select<String>("Status", STATUS_NAMES) {
        val value: String get() = STATUS_VALUES[state]
    }
    private class GenreFilter(name: String, val slug: String) : Filter.TriState(name)
    private class GenreGroup(genres: List<Pair<String, String>>) :
        Filter.Group<GenreFilter>("Genre", genres.map { GenreFilter(it.first, it.second) })

    override fun getFilterList(): FilterList = FilterList(SortFilter(), StatusFilter(), GenreGroup(GENRES))

    override suspend fun getPopularManga(page: Int): MangasPage = browse(page, sort = "popular")
    override suspend fun getLatestUpdates(page: Int): MangasPage = browse(page, sort = "latest")

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val included = mutableListOf<String>()
        var sort = ""
        var status = ""
        val excluded = mutableSetOf<String>()
        filters.forEach { filter ->
            if (filter is SortFilter) sort = filter.value
            if (filter is StatusFilter) status = filter.value
            if (filter is GenreGroup) {
                filter.state.forEach { g ->
                    when (g.state) {
                        Filter.TriState.STATE_INCLUDE -> included += g.slug
                        Filter.TriState.STATE_EXCLUDE -> excluded += g.name.lowercase(Locale.ROOT)
                    }
                }
            }
        }
        val genre = included.firstOrNull().orEmpty()
        return browse(
            page, sort = sort.ifBlank { "latest" }, query = query, genre = genre,
            status = status,
            excluded = excluded, extraGenres = included.drop(1),
        )
    }

    private suspend fun browse(
        page: Int,
        sort: String,
        query: String = "",
        genre: String = "",
        status: String = "",
        excluded: Set<String> = emptySet(),
        extraGenres: List<String> = emptyList(),
    ): MangasPage {
        val builder = "$baseUrl/api/search".toHttpUrl().newBuilder()
            .addQueryParameter("type", "COMIC")
            .addQueryParameter("limit", "30")
            .addQueryParameter("page", page.toString())
            .addQueryParameter("sort", sort)
            .addQueryParameter("order", "desc")
        if (query.isNotBlank()) builder.addQueryParameter("q", query)
        if (genre.isNotBlank()) builder.addQueryParameter("genre", genre)
        if (status.isNotBlank()) builder.addQueryParameter("status", status)
        val json = apiGet(builder.build().toString())
        val data = json.optJSONArray("data") ?: JSONArray()
        val mangas = (0 until data.length()).mapNotNull { i ->
            val item = data.optJSONObject(i) ?: return@mapNotNull null
            val primary = item.optText("primary_genre").orEmpty()
                .lowercase(Locale.ROOT).replace(' ', '-')
            if (primary.replace('-', ' ') in excluded) {
                return@mapNotNull null
            }
            if (extraGenres.isNotEmpty() && primary !in extraGenres) {
                return@mapNotNull null
            }
            parseManga(item)
        }
        if (page == 1 && mangas.isEmpty() && query.isBlank() && genre.isBlank()) {
            throw IOException("Tidak ada hasil / no results — $name")
        }
        return MangasPage(
            mangas,
            mangas.isNotEmpty() && page < json.optInt("total_pages", page),
        )
    }

    private fun parseManga(item: JSONObject): SManga? {
        val slug = item.optText("slug").orEmpty()
        val title = item.optText("title").orEmpty()
        if (slug.isBlank() || title.isBlank()) return null
        return SManga.create().also { created ->
            created.url = "/comic/$slug"
            created.title = title
            created.thumbnail_url = imageUrl(item.optText("poster_image_url").orEmpty())
            created.author = item.optText("author_name").orEmpty().ifBlank { null }
            // comic_subtype (MANGA/MANHWA/...) is the series type, not a
            // genre; user screenshot 29 Dec 2026 showed "MANGA" as a
            // genre chip on Path of the Shaman.
            created.genre = item.optText("primary_genre").orEmpty()
                .takeIf { it.isNotBlank() && it.lowercase(Locale.ROOT) !in TYPE_NAMES }
            created.status = parseStatus(item.optText("comic_status").orEmpty().ifBlank { item.optText("series_status").orEmpty() })
        }
    }

    private fun parseStatus(text: String): Int = when {
        text.contains("ongoing", true) -> SManga.ONGOING
        text.contains("belum tamat", true) -> SManga.ONGOING
            text.contains("complete", true) || text.contains("tamat", true) -> SManga.COMPLETED
        text.contains("hiatus", true) -> SManga.ON_HIATUS
        text.contains("cancel", true) || text.contains("drop", true) -> SManga.CANCELLED
        else -> SManga.UNKNOWN
    }

    private fun imageUrl(path: String): String? = when {
        path.isBlank() || path == "null" -> null
        path.contains("127.0.0.1:3000") ->
            "https://imgk.soulscans.fit" + path.substringAfter("127.0.0.1:3000")
        path.startsWith("http") -> path
        path.startsWith("/api/uploads") -> "https://imgk.soulscans.fit$path"
        path.startsWith("/") -> baseUrl + path
        else -> "$baseUrl/$path"
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val slug = manga.url.trimEnd('/').substringAfterLast('/')
        val json = apiGet("$baseUrl/api/series/comic/$slug")
        if (json.optText("slug").orEmpty().isBlank()) {
            throw IOException("Detail tidak ditemukan / series not found — ${manga.url}")
        }
        val details = if (fetchDetails) {
            val genres = json.optJSONArray("genres") ?: JSONArray()
            val genreNames = (0 until genres.length()).mapNotNull { i ->
                genres.optJSONObject(i)?.optText("name").orEmpty()?.ifBlank { null }
            }.filter { it.lowercase(Locale.ROOT) !in TYPE_NAMES }
                .distinctBy { it.lowercase(Locale.ROOT) }
            SManga.create().also { created ->
                created.url = manga.url
                created.title = json.optText("title").orEmpty().ifBlank { manga.title }
                created.thumbnail_url = imageUrl(json.optText("poster_image_url").orEmpty()) ?: manga.thumbnail_url
                created.author = json.optText("author_name").orEmpty().ifBlank { null }
                created.artist = json.optText("artist_name").orEmpty().ifBlank { null }
                created.description = listOfNotNull(
                    json.optText("synopsis").orEmpty().ifBlank { null },
                    json.optText("alternative_titles").orEmpty().takeIf { it.isNotBlank() && it != "null" }
                        ?.let { "Judul alternatif: $it" },
                ).joinToString("\n\n").ifBlank { null }
                created.genre = genreNames.joinToString().ifBlank { null }
                created.status = parseStatus(
                    json.optText("comic_status").orEmpty().ifBlank { json.optText("series_status").orEmpty() },
                )
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val units = json.optJSONArray("units") ?: JSONArray()
            (0 until units.length()).mapNotNull { i ->
                val unit = units.optJSONObject(i) ?: return@mapNotNull null
                val unitSlug = unit.optText("slug").orEmpty()
                if (unitSlug.isBlank()) return@mapNotNull null
                val number = unit.optText("number").orEmpty().toFloatOrNull()
                SChapter.create().also { created ->
                    created.url = "/comic/$slug/chapter/$unitSlug"
                    val label = unit.optText("title").orEmpty().ifBlank {
                        "Chapter ${number?.let { trimNumber(it) } ?: unitSlug}"
                    }
                    created.name = if (unit.optBoolean("is_locked")) "$label 🔒" else label
                    created.chapter_number = number ?: -1f
                    created.date_upload = parseIsoDate(unit.optText("created_at").orEmpty())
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

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        // /comic/{slug}/chapter/{unitSlug} -> /api/series/comic/{slug}/chapter/{unitSlug}
        val parts = chapter.url.trim('/').split("/")
        if (parts.size < 4) throw IOException("URL chapter tidak dikenal — ${chapter.url}")
        val json = apiGet("$baseUrl/api/series/comic/${parts[1]}/chapter/${parts[3]}")
        val chapterJson = json.optJSONObject("chapter")
            ?: throw IOException("Chapter tidak ditemukan / chapter not found — ${chapter.url}")
        if (chapterJson.optBoolean("is_locked")) {
            throw IOException("Chapter terkunci premium / premium-locked chapter — ${chapter.url}")
        }
        val pages = chapterJson.optJSONArray("pages") ?: JSONArray()
        val urls = (0 until pages.length()).mapNotNull { i ->
            imageUrl(pages.optJSONObject(i)?.optText("image_url").orEmpty().orEmpty())
        }
        if (urls.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        return urls.mapIndexed { index, imageUrl -> Page(index, getChapterUrl(chapter), imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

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
        // Series types, never genres (comic_subtype values).
        private val TYPE_NAMES = setOf("manga", "manhwa", "manhua", "comic", "novel")

        // From GET /api/genres, 27 Dec 2026 (name to slug).
        private val SORT_NAMES = arrayOf("Terbaru", "Populer", "Rating")
        private val SORT_VALUES = arrayOf("latest", "popular", "rating")
        private val STATUS_NAMES = arrayOf("Semua", "Ongoing", "Completed")
        private val STATUS_VALUES = arrayOf("", "ONGOING", "COMPLETED")
        private val GENRES = listOf("4 Koma" to "4-koma", "Action" to "action", "Adaptation" to "adaptation", "Adult" to "adult", "Adventure" to "adventure", "Comedy" to "comedy", "Cooking" to "cooking", "Crime" to "crime", "Crossdressing" to "crossdressing", "Cultivation" to "cultivation", "Dark Fantasy" to "dark-fantasy", "Demon" to "demon", "Demons" to "demons", "Drama" to "drama", "Ecchi" to "ecchi", "Fantas" to "fantas", "Fantasy" to "fantasy", "Game" to "game", "Gender Bender" to "gender-bender", "Girls Love" to "girls-love", "Gore" to "gore", "Harem" to "harem", "Hentai" to "hentai", "Historical" to "historical", "Horror" to "horror", "Isekai" to "isekai", "Josei" to "josei", "Lolicon" to "lolicon", "Magic" to "magic", "Magical Girls" to "magical-girls", "Martial Art" to "martial-art", "Martial Arts" to "martial-arts", "Mature" to "mature", "Mecha" to "mecha", "Medical" to "medical", "Military" to "military", "Monsters" to "monsters", "Murim" to "murim", "Music" to "music", "Mystery" to "mystery", "Necromancer" to "necromancer", "One Shot" to "one-shot", "Philosophical" to "philosophical", "Project" to "project", "Psychological" to "psychological", "Regression" to "regression", "Reincarnation" to "reincarnation", "Reverse Harem" to "reverse-harem", "Romance" to "romance", "School" to "school", "School Life" to "school-life", "Sci Fi" to "sci-fi", "Seinen" to "seinen", "Shotacon" to "shotacon", "Shoujo" to "shoujo", "Shoujo Ai" to "shoujo-ai", "Shoujog" to "shoujog", "Shounen" to "shounen", "Shounen Ai" to "shounen-ai", "Slice Of Life" to "slice-of-life", "Smut" to "smut", "Sport" to "sport", "Sports" to "sports", "Superhero" to "superhero", "Supernatural" to "supernatural", "Supranatural" to "supranatural", "Survival" to "survival", "Thriller" to "thriller", "Tragedy" to "tragedy", "Webtoon" to "webtoon", "Webtoons" to "webtoons", "Wuxia" to "wuxia", "Xianxia" to "xianxia", "Yaoi" to "yaoi", "Yuri" to "yuri")
    }
}
