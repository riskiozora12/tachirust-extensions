package eu.kanade.tachiyomi.extension.id.doujinmanhwatr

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
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * DoujinManhwa (doujinmanhwa.com), added 28 Dec 2026 at owner order.
 * JS portal over a public JSON API (live-proven): /api/public-comics
 * (full catalogue, ~2.9k titles) and /api/public-comic?slug= with
 * chapters[].images reader URLs. Catalogue is cached per process;
 * popular = views desc, latest = updatedAt desc, search = title
 * filter, all paged locally 30/page. versionId = 2, own icon.
 */
class DoujinManhwa : HttpSource() {
    init { HostLock.verify() }

    override val name = "DoujinManhwa"
    override val baseUrl = "https://www.doujinmanhwa.com"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    @Volatile private var catalogue: List<JSONObject>? = null

    private suspend fun fetchJson(url: String): JSONObject {
        val body = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        if (body.isBlank()) throw IOException("Respons kosong / empty response — $url")
        return try {
            JSONObject(body)
        } catch (e: Exception) {
            throw IOException("Respons bukan JSON / non-JSON response — $url", e)
        }
    }

    private suspend fun catalogue(): List<JSONObject> {
        catalogue?.let { return it }
        val json = fetchJson("$baseUrl/api/public-comics")
        val results = json.optJSONArray("results") ?: JSONArray()
        val items = (0 until results.length()).mapNotNull { results.optJSONObject(it) }
            .filter { !it.optText("slug").isNullOrBlank() && !it.optText("title").isNullOrBlank() }
        if (items.isEmpty()) throw IOException("Katalog kosong / empty catalogue — $baseUrl")
        catalogue = items
        return items
    }

    private fun toManga(obj: JSONObject): SManga = SManga.create().apply {
        url = "/" + obj.optText("slug").orEmpty()
        title = obj.optText("title").orEmpty()
        thumbnail_url = obj.optText("image")?.takeIf { it.startsWith("http") }
            ?: obj.optText("cover")?.let { if (it.startsWith("http")) it else "$baseUrl/$it" }
    }

    private fun paged(items: List<JSONObject>, page: Int): MangasPage {
        val from = (page - 1) * PAGE_SIZE
        if (from >= items.size) return MangasPage(emptyList(), false)
        val slice = items.subList(from, minOf(from + PAGE_SIZE, items.size))
        return MangasPage(slice.map { toManga(it) }, from + PAGE_SIZE < items.size)
    }

    override suspend fun getPopularManga(page: Int): MangasPage =
        paged(catalogue().sortedByDescending { it.optInt("views") }, page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        paged(catalogue().sortedByDescending { it.optText("updatedAt").orEmpty() }, page)


    // Genre filter: catalogue items carry genres[] (284 distinct
    // live 29 Dec 2026); list = genres on >=10 titles.
    // Include = all must match, exclude = none may match.
    private class GenreFilter(name: String) : Filter.TriState(name)

    private class GenreGroup : Filter.Group<GenreFilter>(
        "Genre",
        GENRES.map { GenreFilter(it) },
    )

    override fun getFilterList(): FilterList = FilterList(GenreGroup())

    private fun genresOf(obj: JSONObject): Set<String> {
        val arr = obj.optJSONArray("genres") ?: return emptySet()
        return (0 until arr.length()).mapNotNull { arr.optText(it) }
            .map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val group = filters.filterIsInstance<GenreGroup>().firstOrNull()
        val included = group?.state.orEmpty()
            .filter { it.state == Filter.TriState.STATE_INCLUDE }
            .map { it.name }
        val excluded = group?.state.orEmpty()
            .filter { it.state == Filter.TriState.STATE_EXCLUDE }
            .map { it.name }.toSet()
        var items = catalogue()
        if (included.isNotEmpty() || excluded.isNotEmpty()) {
            items = items.filter { obj ->
                val genres = genresOf(obj)
                genres.containsAll(included) &&
                    genres.none { it in excluded }
            }
        }
        val filtered = if (query.isBlank()) {
            items.sortedByDescending { it.optInt("views") }
        } else {
            items.filter { it.optText("title").orEmpty().contains(query.trim(), true) }
        }
        return paged(filtered, page)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val slug = manga.url.trim('/')
        val url = "$baseUrl/api/public-comic".toHttpUrl().newBuilder()
            .addQueryParameter("slug", slug).build().toString()
        val comic = fetchJson(url).optJSONObject("comic")
            ?: throw IOException("Komik tidak ditemukan / comic not found — $slug")
        val details = if (fetchDetails) {
            SManga.create().apply {
                this.url = manga.url
                title = comic.optText("title")?.ifBlank { null } ?: manga.title
                thumbnail_url = toManga(comic).thumbnail_url ?: manga.thumbnail_url
                author = comic.optText("author")?.takeIf { it.isNotBlank() && it != "N/A" }
                artist = comic.optText("artist")?.ifBlank { null }
                description = comic.optText("synopsis")?.ifBlank { null }
                genre = comic.optJSONArray("genres")?.let { arr ->
                    (0 until arr.length()).mapNotNull { arr.optText(it) }
                        .joinToString().ifBlank { null }
                }
                status = when {
                    comic.optText("status").orEmpty().contains("complet", true) -> SManga.COMPLETED
                    comic.optText("status").orEmpty().contains("ongoing", true) -> SManga.ONGOING
                    comic.optText("status").orEmpty().contains("hiatus", true) -> SManga.ON_HIATUS
                    else -> SManga.UNKNOWN
                }
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val arr = comic.optJSONArray("chapters") ?: JSONArray()
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
                .mapIndexed { index, ch ->
                    val label = ch.optText("title").orEmpty()
                        .replace("Latest:", "").trim().ifBlank { "Chapter" }
                    val number = NUMBER_REGEX.find(label)?.groupValues?.get(1)?.toFloatOrNull()
                        ?: NUMBER_REGEX.find(ch.optText("url").orEmpty())?.groupValues?.get(1)
                            ?.toFloatOrNull() ?: -1f
                    // EXT17-04: identity is the chapter's own url/index, not
                    // its number — same-number parts and numberless chapters
                    // must not collapse into one entry.
                    val key = ch.optText("url").orEmpty().trim()
                        .takeIf { it.isNotBlank() }?.let { "u:" + URLEncoder.encode(it, "UTF-8") }
                        ?: "i:$index"
                    SChapter.create().apply {
                        this.url = "${manga.url}#$key"
                        name = label
                        chapter_number = number
                        date_upload = parseDate(ch.optText("date").orEmpty())
                    }
                }.distinctBy { it.url }.sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter / no chapters — $slug")
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val slug = chapter.url.substringBefore('#').trim('/')
        val wanted = chapter.url.substringAfter('#', "")
        val url = "$baseUrl/api/public-comic".toHttpUrl().newBuilder()
            .addQueryParameter("slug", slug).build().toString()
        val comic = fetchJson(url).optJSONObject("comic")
            ?: throw IOException("Komik tidak ditemukan / comic not found — $slug")
        val arr = comic.optJSONArray("chapters") ?: JSONArray()
        val chapters = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
        val match = chapters.firstOrNull { ch ->
            when {
                wanted.startsWith("u:") ->
                    URLEncoder.encode(ch.optText("url").orEmpty().trim(), "UTF-8") ==
                        wanted.removePrefix("u:")
                wanted.startsWith("i:") ->
                    chapters.indexOf(ch).toString() == wanted.removePrefix("i:")
                else -> {
                    // Legacy #<number> urls from before EXT17-04.
                    val number = NUMBER_REGEX.find(ch.optText("title").orEmpty())
                        ?.groupValues?.get(1)?.toFloatOrNull()
                        ?: NUMBER_REGEX.find(ch.optText("url").orEmpty())?.groupValues?.get(1)
                            ?.toFloatOrNull()
                    number != null && formatNumber(number) == wanted
                }
            }
        } ?: chapters.firstOrNull()
            ?: throw IOException("Tidak ada chapter / no chapters — $slug")
        val images = match.optJSONArray("images") ?: JSONArray()
        val urls = (0 until images.length()).mapNotNull { images.optText(it) }
            .filter { it.startsWith("http") }.distinct()
        if (urls.isEmpty()) throw IOException("Tidak ada halaman gambar / no pages — ${chapter.url}")
        return urls.mapIndexed { index, imageUrl -> Page(index, getChapterUrl(chapter), imageUrl) }
    }

    private fun formatNumber(number: Float): String =
        if (number % 1f == 0f) number.toInt().toString() else number.toString()

    private fun parseDate(text: String): Long {
        val clean = text.trim()
        for (pattern in listOf("MMMM d, yyyy", "d MMMM yyyy", "yyyy-MM-dd")) {
            try {
                return SimpleDateFormat(pattern, Locale("id", "ID")).parse(clean)?.time ?: continue
            } catch (e: Exception) {
                // try next pattern
            }
        }
        return 0L
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private companion object {
        const val PAGE_SIZE = 30
        val GENRES = listOf(
            "Action", "Adult", "Adventure", "Ahegao",
            "Anal", "Apron", "Aunt", "Bald",
            "Bathroom", "Bbm", "Bbw", "Beauty Mark",
            "Big Areolae", "Big Ass", "Big Breasts", "Big Dick",
            "Big Penis", "Bikini", "Blackmail", "Blowjob",
            "Blowjob Face", "Bondage", "Booty", "Bukkake",
            "Bunny girl", "Busty", "Cheating", "Chubby",
            "Comedy", "Condom", "Cosplay", "Creampie",
            "Cunnilingus", "Dark skin", "Darkskin", "Deepthroat",
            "Dilf", "Double Penetration", "Drama", "Ecchi",
            "Elf", "Exhibitionism", "Eyebrows", "Fangs",
            "Fantasy", "Femdom", "Ffm threesome", "Filming",
            "Fingering", "Full Color", "Gangbang", "Glasses",
            "Group", "Gyaru", "hairy", "Handjob",
            "Harem", "Heart Pupils", "Hidden sex", "House wife",
            "HouseWife", "Huge boobs", "Huge breasts", "Humiliation",
            "Impregnation", "Incest", "Inseki", "Inverted Nipples",
            "Isekai", "Kemonomimi", "Kimono", "Kissing",
            "Kogal", "Lactation", "Lingerie", "Lolicon",
            "Love Hotel", "Magic", "Maid", "Manga",
            "Manhwa", "Mantap", "Masturbation", "Mating Press",
            "Mature", "MILF", "Mmf Threesome", "Monster Girl",
            "Mother", "Nakadashi", "Netorare", "Netorase",
            "Ntr", "Office lady", "Osananajimi", "Outdoors",
            "Oyakodon", "Paizuri", "Pantyhose", "Parody",
            "Ponytail", "Pregnant", "Prostitution", "Psychological",
            "Pubic hair", "Rape", "Reincarnation", "Romance",
            "School Girl", "School girl uniform", "School Life", "Schoolgirl outfit",
            "Seinen", "Short Hair", "Shotacon", "Shounen",
            "Sister", "Slice of Life", "Smut", "Sole Female",
            "Sole Male", "Squirting", "Stockings", "Story Arc",
            "Supernatural", "Swimsuit", "Tall girl", "Teacher",
            "Threesome", "Tomboy", "Twintails", "Uncensored",
            "Vanilla", "Virgin", "Webtoon",
        )
        val NUMBER_REGEX = Regex("""chapter[- ]?([\d]+(?:\.[\d]+)?)""", RegexOption.IGNORE_CASE)
    }
}
