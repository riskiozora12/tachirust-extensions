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

    private class SortFilter : Filter.Select<String>("Urutan", SORT_NAMES) {
        val value: String get() = SORT_VALUES[state]
    }
    private class StatusFilter : Filter.Select<String>("Status", STATUS_NAMES) {
        val value: String get() = STATUS_VALUES[state]
    }
    private class TypeFilter : Filter.Select<String>("Tipe", TYPE_NAMES) {
        val value: String get() = TYPE_VALUES[state]
    }
    private class GenreFilter(name: String) : Filter.TriState(name)

    private class GenreGroup : Filter.Group<GenreFilter>(
        "Genre",
        GENRES.map { GenreFilter(it) },
    )

    override fun getFilterList(): FilterList = FilterList(SortFilter(), StatusFilter(), TypeFilter(), GenreGroup())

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
        val sort = filters.filterIsInstance<SortFilter>().firstOrNull()?.value.orEmpty()
        val status = filters.filterIsInstance<StatusFilter>().firstOrNull()?.value.orEmpty()
        val type = filters.filterIsInstance<TypeFilter>().firstOrNull()?.value.orEmpty()
        var items = catalogue()
        if (status.isNotBlank()) {
            items = items.filter { it.optText("status").orEmpty() == status }
        }
        if (type.isNotBlank()) {
            items = items.filter { it.optText("type").orEmpty() == type }
        }
        if (included.isNotEmpty() || excluded.isNotEmpty()) {
            items = items.filter { obj ->
                val genres = genresOf(obj)
                genres.containsAll(included) &&
                    genres.none { it in excluded }
            }
        }
        val matched = if (query.isBlank()) {
            items
        } else {
            items.filter { it.optText("title").orEmpty().contains(query.trim(), true) }
        }
        val filtered = when (sort) {
            "rating" -> matched.sortedByDescending { it.optDouble("rating", 0.0) }
            "updated" -> matched.sortedByDescending { it.optText("updatedAt").orEmpty() }
            "title" -> matched.sortedBy { it.optText("title").orEmpty().lowercase() }
            "chapters" -> matched.sortedByDescending { it.optInt("chapterCount") }
            else -> matched.sortedByDescending { it.optInt("views") }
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
        private val SORT_NAMES = arrayOf("Populer", "Terbaru", "Rating", "A-Z", "Chapter Terbanyak")
        private val SORT_VALUES = arrayOf("views", "updated", "rating", "title", "chapters")
        private val STATUS_NAMES = arrayOf("Semua", "Ongoing", "Completed", "Hiatus")
        private val STATUS_VALUES = arrayOf("", "Ongoing", "Completed", "Hiatus")
        private val TYPE_NAMES = arrayOf("Semua", "Manga", "Manhwa", "Manhua", "Comic")
        private val TYPE_VALUES = arrayOf("", "Manga", "Manhwa", "Manhua", "Comic")
        // Full genre list from catalogue genres[], live 29 Dec 2026.
        val GENRES = listOf("Action", "Adilt", "Adult", "Adventure", "Aheago", "Ahegao", "Ahego", "Anal", "Anal intercourse", "Apron", "Armpit", "Aunt", "BDSM", "Bald", "Bathroom", "Bbew", "Bbm", "Bbw", "Beach", "Beauty Mark", "Big Areolae", "Big Ass", "Big Breast", "Big Breasts", "Big Dick", "Big Penis", "Big nipples", "Bikini", "Biting", "Black mail", "Blackmail", "Blindfold", "Blinfold", "Blowjob", "Blowjob Face", "Body swap", "Bondage", "Booty", "Breast feeding", "Bride", "Bss", "Bukake", "Bukkake", "Bun hair", "Bunny girl", "Business suit", "Busty", "Cat girl", "Catgirl", "Cheating", "Chubby", "Closed eyes", "Co-workers", "Collar", "College", "Comedy", "Condom", "Cooking", "Cosplay", "Cosplaying", "Cousin", "Cow girl", "Cow girls", "Cowgirl", "Creampie", "Cunnilingus", "Curly hair", "Dark skin", "Darkskin", "Daughter", "Deepthroat", "Defloration", "Demon", "Demons", "Dilf", "Dog girl", "Double Penetration", "Drama", "Drugs", "Drunk", "Ecchi", "Elf", "Emotionless sex", "Exhibitionism", "Eyebrows", "Face mask", "Facesitting", "Facial", "Fangs", "Fantasy", "Femdom", "Fffm foursome", "Ffm threesome", "Filming", "Fingering", "Fivesome plus", "Footjob", "Forced", "Foreigner", "Fox girl", "Full Color", "Game", "Gangbang", "Garter belt", "Gater belt", "Gender Bender", "Ghost", "Ghotic Lolita", "Glasses", "Granddaughter", "Group", "Gyaru", "Hair buns", "Handjob", "Harem", "Heart Pupils", "Hentai", "Hidden sex", "High School", "Hipnotis", "Historical", "Hons", "Horn", "Horns", "Horror", "Hot spring", "Hotpants", "Hotspring", "House wife", "HouseWife", "Huge", "Huge boobs", "Huge breasts", "Huge penis", "Humiliation", "Impregnant", "Impregnate", "Impregnation", "Incesst", "Incest", "Inseki", "Inverted Nipples", "Inverted nipple", "Isekai", "Josei", "Kemonomimi", "Kimono", "Kissing", "Kogal", "Kuudere", "Lactation", "Light Hair", "Lingerie", "Lolicon", "Lotion", "Love Hotel", "MILF", "Magic", "Magical Girl", "Maid", "Manga", "Manhwa", "Mantap", "Martial Arts", "Masturbation", "Mating Press", "Mature", "Mecha", "Miko", "Milftoon", "Military", "Milking", "Mind break", "Mind control", "Mmf Threesome", "Monster", "Monster Girl", "Monsters", "Mosaic censorship", "Mother", "Mouse girl", "Muscles", "Mystery", "Nakadashi", "Nakdashi", "Netorare", "Netorase", "Netori", "Niece", "Ntr", "Nun", "Nurse", "Office lady", "Ojousama", "Old Woman", "Old man", "Onee-San", "Oni", "Orgy", "Osananajimi", "Outdoors", "Oyakodon", "Paizuri", "Pantyhose", "Parody", "Pet play", "Petite", "Piercing", "Pony tail", "Ponytail", "Ponytails", "Pregnant", "Project", "Prostitution", "Psychological", "Pubic hair", "Rape", "Reincarnation", "Rimjob", "Robot", "Romance", "Rough translation", "Scat", "School", "School Girl", "School Life", "School girl uniform", "Schoolgirl outfit", "Sci-fi", "Seinen", "Senior Girl", "Sex toys", "Short Hair", "Shota", "Shotacon", "Shoujo", "Shoujo Ai", "Shounen", "Sister", "Slave", "Slice of Life", "Small breasts", "Smut", "Snake girl", "Sole Female", "Sole Male", "Some male", "Sports", "Sportswear", "Squirting", "Stockings", "Story Arc", "Succubus", "Supernatural", "Sweating", "Swimsuit", "Swinsuit", "Tail", "Tall girl", "Tankoubon", "Teacher", "Threesome", "Thriller", "Tomboy", "Toys", "Tragedy", "Tree", "Tsundere", "Twintails", "Ugly Bastard", "Uncencored", "Uncensored", "Uncle", "Vampire", "Vanilla", "Virgin", "Voyeurism", "Vtuber", "Webtoon", "Widow", "Yandere", "Yuri", "hairy", "muscle")
        val NUMBER_REGEX = Regex("""chapter[- ]?([\d]+(?:\.[\d]+)?)""", RegexOption.IGNORE_CASE)
    }
}
