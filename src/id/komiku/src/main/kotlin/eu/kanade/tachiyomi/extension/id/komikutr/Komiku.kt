package eu.kanade.tachiyomi.extension.id.komikutr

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

/** Komiku (komiku.to) public JSON API, live-tested 27 Dec 2026. No login/key. */
class Komiku : HttpSource() {
    init { HostLock.verify() }

    override val name = "Komiku"
    override val baseUrl = "https://komiku.to"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept", "application/json")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    private suspend fun fetchJson(url: String): JSONObject {
        val response = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry()
        } catch (e: Exception) {
            throw IOException("HTTP gagal: ${e.message} — $url", e)
        }
        response.use {
            val body = it.body.string()
            if (!it.isSuccessful) {
                val msg = runCatching { JSONObject(body).optText("message").orEmpty() }.getOrNull()
                throw IOException("HTTP ${it.code}${msg?.let { m -> " $m" } ?: ""} — $url")
            }
            if (body.isBlank()) throw IOException("Respons kosong — $url")
            return JSONObject(body)
        }
    }

    override suspend fun getPopularManga(page: Int): MangasPage =
        fetchList(page, sort = "popular", emptyIsError = true)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        fetchList(page, sort = "latest", emptyIsError = true)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        var sort = "popular"
        var status = ""
        var type = ""
        val included = mutableListOf<String>()
        val excluded = mutableSetOf<String>()
        filters.forEach { filter ->
            when (filter) {
                is SortFilter -> sort = filter.value
                is StatusFilter -> status = filter.value
                is TypeFilter -> type = filter.value
                is GenreGroup -> filter.state.forEach {
                    if (it.state == Filter.TriState.STATE_INCLUDE) included += it.slug
                    if (it.state == Filter.TriState.STATE_EXCLUDE) excluded += it.slug
                }
                else -> Unit
            }
        }
        // EXT17-01: query + filters combine; extra included genres client-side
        val result = if (query.isNotBlank()) {
            if (query.trim().length < 2) return MangasPage(emptyList(), false)
            val builder = "$baseUrl/api/search".toHttpUrl().newBuilder()
                .addQueryParameter("q", query.trim())
                .addQueryParameter("page", page.toString())
            included.firstOrNull()?.let { builder.addQueryParameter("genre", it) }
            if (status.isNotEmpty()) builder.addQueryParameter("status", status)
            if (type.isNotEmpty()) builder.addQueryParameter("tipe", type)
            parseList(fetchJson(builder.build().toString()), page)
        } else {
            fetchList(page, sort, included.firstOrNull().orEmpty(), status, type, emptyIsError = false)
        }
        if (included.size <= 1 && excluded.isEmpty()) return result
        return MangasPage(
            result.mangas.filter { manga ->
                val genres = manga.genre?.split(",")?.map { it.trim().lowercase(Locale.ROOT) }.orEmpty()
                (included.isEmpty() || genres.containsAll(included)) &&
                    genres.none { it in excluded }
            },
            result.hasNextPage,
        )
    }

    private suspend fun fetchList(
        page: Int,
        sort: String,
        genre: String = "",
        status: String = "",
        type: String = "",
        emptyIsError: Boolean,
    ): MangasPage {
        val builder = "$baseUrl/api/comics".toHttpUrl().newBuilder()
            .addQueryParameter("sort", sort)
            .addQueryParameter("page", page.toString())
        if (genre.isNotEmpty()) builder.addQueryParameter("genre", genre)
        if (status.isNotEmpty()) builder.addQueryParameter("status", status)
        if (type.isNotEmpty()) builder.addQueryParameter("tipe", type)
        val result = parseList(fetchJson(builder.build().toString()), page)
        if (result.mangas.isEmpty() && emptyIsError && page == 1) {
            throw IOException("Tidak ada judul ditemukan — $baseUrl/api/comics")
        }
        return result
    }

    private fun parseList(json: JSONObject, page: Int): MangasPage {
        val items = json.optJSONArray("items") ?: JSONArray()
        val list = (0 until items.length()).mapNotNull { i ->
            val item = items.optJSONObject(i) ?: return@mapNotNull null
            val slug = item.optText("slug").orEmpty()
            val title = item.optText("title").orEmpty()
            if (slug.isBlank() || title.isBlank()) return@mapNotNull null
            SManga.create().apply {
                url = "/manga/$slug"
                this.title = title
                thumbnail_url = coverUrl(item)
                genre = genreSlugs(item).joinToString()
                initialized = false
            }
        }
        val total = json.optInt("total", list.size)
        val perPage = json.optInt("per_page", 24).coerceAtLeast(1)
        return MangasPage(list, page * perPage < total)
    }

    private fun coverUrl(item: JSONObject): String? {
        val variants = item.optJSONObject("thumbnail")?.optJSONObject("variants") ?: return null
        val keys = variants.keys().asSequence().toList()
        val best = keys.maxByOrNull { it.removePrefix("w").toIntOrNull() ?: 0 } ?: return null
        return variants.optText(best).orEmpty().takeIf { it.startsWith("http") }
    }

    private fun genreSlugs(item: JSONObject): List<String> {
        val genres = item.optJSONArray("genres") ?: return emptyList()
        return (0 until genres.length()).mapNotNull {
            genres.optJSONObject(it)?.optText("slug").orEmpty()?.takeIf { s -> s.isNotBlank() }
        }
    }

    private fun slugOf(manga: SManga): String =
        manga.url.trim('/').substringAfterLast('/')

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val slug = slugOf(manga)
        val details = if (fetchDetails) parseDetails(slug, manga) else manga
        val list = if (fetchChapters) parseChapters(slug) else chapters
        return SMangaUpdate(details, list)
    }

    private suspend fun parseDetails(slug: String, manga: SManga): SManga {
        val comic = fetchJson("$baseUrl/api/comics/$slug").optJSONObject("comic")
            ?: throw IOException("Detail tidak ditemukan — $slug")
        val genres = comic.optJSONArray("genres")?.let { arr ->
            (0 until arr.length()).mapNotNull {
                arr.optJSONObject(it)?.optText("name").orEmpty()?.takeIf { n -> n.isNotBlank() }
            }
        } ?: emptyList()
        val type = comic.optJSONObject("type")?.optText("name").orEmpty()
        return SManga.create().apply {
            url = manga.url
            title = comic.optText("title").orEmpty().ifBlank { manga.title }
            thumbnail_url = coverUrl(comic) ?: manga.thumbnail_url
            author = comic.optJSONObject("creator")?.optText("name").orEmpty()?.takeIf { it.isNotBlank() }
            description = comic.optText("synopsis").orEmpty().ifBlank { comic.optText("summary").orEmpty() }
                .takeIf { it.isNotBlank() }
            genre = (genres + listOfNotNull(type?.takeIf { it.isNotBlank() })).distinct()
                .joinToString().takeIf { it.isNotBlank() }
            status = when (comic.optJSONObject("status")?.optText("slug").orEmpty()) {
                "ongoing" -> SManga.ONGOING
                "completed" -> SManga.COMPLETED
                "hiatus" -> SManga.ON_HIATUS
                else -> SManga.UNKNOWN
            }
            initialized = true
        }
    }

    private suspend fun parseChapters(slug: String): List<SChapter> {
        val json = fetchJson("$baseUrl/api/comics/$slug/chapters")
        val arr = json.optJSONArray("chapters") ?: JSONArray()
        val list = (0 until arr.length()).mapNotNull { i ->
            val ch = arr.optJSONObject(i) ?: return@mapNotNull null
            val number = ch.optDouble("number", -1.0)
            if (number < 0) return@mapNotNull null
            val label = formatNumber(number)
            SChapter.create().apply {
                url = "/$slug-chapter-$label"
                name = "Chapter $label" + if (ch.optBoolean("is_premium")) " [Premium]" else ""
                chapter_number = number.toFloat()
                date_upload = parseIso(ch.optText("published_at").orEmpty())
            }
        }.reversed() // API ascending, host expects descending
        if (list.isEmpty()) throw IOException("Tidak ada chapter ditemukan — $slug")
        return list
    }

    private fun formatNumber(number: Double): String =
        if (number % 1.0 == 0.0) number.toLong().toString()
        else number.toString().trimEnd('0').trimEnd('.')

    private fun parseIso(text: String): Long {
        if (text.isBlank()) return 0L
        val patterns = listOf("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'")
        for (pattern in patterns) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }.parse(text)?.time
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return 0L
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val match = CHAPTER_REGEX.find(chapter.url)
            ?: throw IOException("URL chapter tidak dikenal — ${chapter.url}")
        val slug = match.groupValues[1]
        val number = match.groupValues[2]
        val json = fetchJson("$baseUrl/api/comics/$slug/chapters/$number/pages")
        val pages = json.optJSONArray("pages") ?: JSONArray()
        // Keep array order; long pages split into parts with same page_number.
        val images = (0 until pages.length()).mapNotNull { i ->
            pages.optJSONObject(i)?.optText("src").orEmpty()?.takeIf { it.startsWith("http") }
        }
        if (images.isEmpty()) throw IOException("Tidak ada halaman gambar — ${chapter.url}")
        return images.mapIndexed { index, imageUrl -> Page(index, getChapterUrl(chapter), imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String =
        if (manga.url.startsWith("http")) manga.url else baseUrl + manga.url

    override fun getChapterUrl(chapter: SChapter): String =
        if (chapter.url.startsWith("http")) chapter.url else baseUrl + chapter.url

    override fun getFilterList(): FilterList = FilterList(
        SortFilter(),
        StatusFilter(),
        TypeFilter(),
        Filter.Separator(),
        GenreGroup(GENRES),
    )

    private class GenreFilter(name: String, val slug: String) : Filter.TriState(name)
    private class GenreGroup(genres: List<Pair<String, String>>) :
        Filter.Group<GenreFilter>("Genre", genres.map { GenreFilter(it.first, it.second) })

    private class SortFilter : Filter.Select<String>(
        "Urutan",
        arrayOf("Populer", "Terbaru", "Trending", "Komik Baru", "Judul A-Z"),
    ) {
        val value: String get() = arrayOf("popular", "latest", "trending", "new", "title")[state]
    }

    private class StatusFilter : Filter.Select<String>(
        "Status",
        arrayOf("Semua", "Ongoing", "Completed", "Hiatus"),
    ) {
        val value: String get() = arrayOf("", "ongoing", "completed", "hiatus")[state]
    }

    private class TypeFilter : Filter.Select<String>(
        "Tipe",
        arrayOf("Semua", "Manga", "Manhwa", "Manhua"),
    ) {
        val value: String get() = arrayOf("", "manga", "manhwa", "manhua")[state]
    }

    private companion object {
        val CHAPTER_REGEX = Regex("""^/(.+)-chapter-([\d.]+)$""")
        // 81 genre slugs from filters.genres, live 27 Dec 2026; duplicates
        // with -2/-3 suffixes are distinct site genres, kept as-is.
        val GENRES = listOf(
            "4-Koma" to "4-koma", "Academy" to "academy", "Action" to "action",
            "Adaptation" to "adaptation", "Adult" to "adult", "Adventure" to "adventure",
            "Age Gap" to "age-gap", "Animals" to "animals", "Anthology" to "anthology",
            "Apocalypse" to "apocalypse", "Comedy" to "comedy", "Cooking" to "cooking",
            "Crime" to "crime", "Crossdress" to "crossdress", "Dark Fantasy" to "dark-fantasy",
            "Demons" to "demons", "Doujinshi" to "doujinshi", "Drama" to "drama",
            "Ecchi" to "ecchi", "Entertainment" to "entertainment", "Family" to "family",
            "Fantasy" to "fantasy", "Full Color" to "full-color", "Game" to "game",
            "Gender Bender" to "gender-bender", "Gore" to "gore", "Harem" to "harem",
            "Historical" to "historical", "Horror" to "horror", "Horror 2" to "horror-2",
            "Isekai" to "isekai", "Josei" to "josei", "Long Strip" to "long-strip",
            "Magic" to "magic", "Martial Arts" to "martial-arts", "Mature" to "mature",
            "Mecha" to "mecha", "Medical" to "medical", "Millitary" to "millitary",
            "Monster" to "monster", "Monsters" to "monsters", "Murim" to "murim",
            "Music" to "music", "Mystery" to "mystery", "Mystery 2" to "mystery-2",
            "Mythology" to "mythology", "One-Shot" to "one-shot", "Police" to "police",
            "Psychological" to "psychological", "Reincarnation" to "reincarnation",
            "Romance" to "romance", "Romance 2" to "romance-2", "School" to "school",
            "School Life" to "school-life", "Sci-fi" to "sci-fi", "Sci-fi 2" to "sci-fi-2",
            "Seinen" to "seinen", "Shoujo" to "shoujo", "Shoujo Ai" to "shoujo-ai",
            "Shounen" to "shounen", "Shounen Ai" to "shounen-ai",
            "Slice of Life" to "slice-of-life", "Slice of Life 2" to "slice-of-life-2",
            "Smut" to "smut", "Sports" to "sports", "Sports 2" to "sports-2",
            "Super Power" to "super-power", "Superhero" to "superhero",
            "Supernatural" to "supernatural", "Supernatural 2" to "supernatural-2",
            "Supernatural 3" to "supernatural-3", "Survival" to "survival",
            "System" to "system", "Thriller" to "thriller", "Thriller 2" to "thriller-2",
            "Tragedy" to "tragedy", "Transmigration" to "transmigration",
            "Vampire" to "vampire", "Villain" to "villain", "Webtoons" to "webtoons",
            "Wuxia" to "wuxia", "Yuri" to "yuri", "Zombies" to "zombies",
        )
    }
}
