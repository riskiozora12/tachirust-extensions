package eu.kanade.tachiyomi.extension.id.sektedoujintr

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
 * Sekte Doujin (sektedoujin.cc): Indonesian NSFW source with a public
 * JSON API (same backend shape as KumaPoi), live-tested 27 Dec 2026:
 *  - Browse/search: GET /api/latest?page&limit&q&genre&type&status
 *    -> {items:[{slug,title,cover_image,genres,status,type,...}],totalPages}
 *  - Detail+chapters: GET /api/series/{slug} -> {series:{...},chapters:[...]}
 *  - Reader: GET /api/read/{slug}/{chapter_number} -> {chapter:{images:[...]}}
 *  - Genres: GET /api/bootstrap -> genres[{name,count}]
 * Own extension + site favicon icon (512x512).
 */
class SekteDoujin : HttpSource() {
    init { HostLock.verify() }

    override val name = "Sekte Doujin"
    override val baseUrl = "https://sektedoujin.cc"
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

    override fun getFilterList(): FilterList = FilterList(
        StatusFilter(),
        TypeFilter(),
        Filter.Separator(),
        GenreGroup(GENRES),
    )

    // ------------------------------------------------------------------
    // Lists
    // ------------------------------------------------------------------

    override suspend fun getLatestUpdates(page: Int): MangasPage = browse(page)

    // Popular: the site has no paginated popular endpoint (bundle only
    // calls /api/latest with page/limit/q/genre/type/status; sort params
    // are ignored, verified live 29 Dec 2026). Its own popular order is
    // /api/bootstrap popularToday (views desc). Page 1 starts with that
    // exact order; paging then continues through the catalogue in
    // 48-item chunks re-sorted by views desc, deduped against the
    // popularToday entries, so Popular never mirrors Latest.
    private val popularPool = mutableListOf<SManga>()
    private val popularSlugs = mutableSetOf<String>()
    private var popularChunk = 0
    private var popularExhausted = false
    private var popularLoadedAt = 0L

    override suspend fun getPopularManga(page: Int): MangasPage {
        val pageSize = 30
        ensurePopularPool(page * pageSize)
        val from = (page - 1) * pageSize
        val slice = synchronized(popularPool) {
            if (from >= popularPool.size) {
                emptyList()
            } else {
                popularPool.subList(from, minOf(from + pageSize, popularPool.size)).toList()
            }
        }
        val hasNext = synchronized(popularPool) {
            popularPool.size > page * pageSize || !popularExhausted
        }
        if (slice.isEmpty() && page == 1) {
            throw IOException("Populer kosong / empty popular list")
        }
        return MangasPage(slice, hasNext && slice.isNotEmpty())
    }

    private suspend fun ensurePopularPool(needed: Int) {
        if (System.currentTimeMillis() - popularLoadedAt > 10 * 60 * 1000L) {
            synchronized(popularPool) {
                popularPool.clear()
                popularSlugs.clear()
                popularChunk = 0
                popularExhausted = false
            }
            popularLoadedAt = System.currentTimeMillis()
            val boot = apiGet("$baseUrl/api/bootstrap")
            val today = boot.optJSONArray("popularToday") ?: JSONArray()
            val entries = (0 until today.length()).mapNotNull { i ->
                today.optJSONObject(i)?.let { parseManga(it) }
            }
            synchronized(popularPool) {
                entries.forEach { manga ->
                    if (popularSlugs.add(manga.url)) popularPool += manga
                }
            }
        }
        while (!popularExhausted &&
            synchronized(popularPool) { popularPool.size } < needed
        ) {
            popularChunk += 1
            val json = apiGet("$baseUrl/api/latest?page=$popularChunk&limit=48")
            val items = json.optJSONArray("items") ?: JSONArray()
            val ranked = (0 until items.length())
                .mapNotNull { i -> items.optJSONObject(i) }
                .sortedByDescending { it.optInt("views", 0) }
                .mapNotNull { parseManga(it) }
            synchronized(popularPool) {
                ranked.forEach { manga ->
                    if (popularSlugs.add(manga.url)) popularPool += manga
                }
            }
            if (popularChunk >= json.optInt("totalPages", popularChunk)) {
                popularExhausted = true
            }
        }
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
        return browse(
            page, query, included.firstOrNull().orEmpty(),
            type, status, excluded, included.drop(1),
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
    ): MangasPage {
        val builder = "$baseUrl/api/latest".toHttpUrl().newBuilder()
            .addQueryParameter("page", page.toString())
            .addQueryParameter("limit", "30")
        if (query.isNotBlank()) builder.addQueryParameter("q", query)
        if (genre.isNotBlank()) builder.addQueryParameter("genre", genre)
        if (type.isNotBlank()) builder.addQueryParameter("type", type)
        if (status.isNotBlank()) builder.addQueryParameter("status", status)
        val json = apiGet(builder.build().toString())
        val items = json.optJSONArray("items") ?: JSONArray()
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
        return SManga.create().also { created ->
            created.url = "/manga/$slug"
            created.title = title
            created.thumbnail_url = absolute(item.optText("cover_image").orEmpty())
            created.author = item.optText("author").orEmpty().ifBlank { null }
            created.genre = genreList(item.optText("genres").orEmpty())
            created.status = parseStatus(item.optText("status").orEmpty())
        }
    }

    // API sends genres comma-joined without spaces
    // ("Adult,Fantasy,Mature"); the app splits genre chips on ", ",
    // so split on "," first and rejoin with ", " or all genres
    // collapse into one chip (user screenshot 28 Dec 2026).
    private fun genreList(vararg parts: String): String? = parts
        .flatMap { it.split(",") }
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .distinct()
        .joinToString()
        .ifBlank { null }

    private fun parseStatus(text: String): Int = when {
        text.contains("ongoing", true) -> SManga.ONGOING
        text.contains("completed", true) || text.contains("complete", true) -> SManga.COMPLETED
        text.contains("hiatus", true) -> SManga.ON_HIATUS
        text.contains("cancel", true) || text.contains("dropped", true) -> SManga.CANCELLED
        else -> SManga.UNKNOWN
    }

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
            SManga.create().also { created ->
                created.url = manga.url
                created.title = series.optText("title").orEmpty().ifBlank { manga.title }
                created.thumbnail_url = absolute(series.optText("cover_image").orEmpty()) ?: manga.thumbnail_url
                created.author = series.optText("author").orEmpty().ifBlank { null }
                created.artist = series.optText("artist").orEmpty().ifBlank { null }
                created.description = listOfNotNull(
                    series.optText("synopsis").orEmpty().ifBlank { null },
                    series.optText("alt_title").orEmpty().ifBlank { null }
                        ?.let { "Judul alternatif: $it" },
                ).joinToString("\n\n").ifBlank { null }
                created.genre = genreList(series.optText("genres").orEmpty())
                created.status = parseStatus(series.optText("status").orEmpty())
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
                SChapter.create().also { created ->
                    created.url = "/read/$slug/chapter-$number"
                    created.name = ch.optText("title").orEmpty().ifBlank { "Chapter $number" }
                    created.chapter_number = number.toFloatOrNull() ?: -1f
                    created.date_upload = parseIsoDate(ch.optText("published_at").orEmpty())
                }
            }.distinctBy { it.url }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            return SMangaUpdate(details, emptyList())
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
        private val GENRES = listOf(
            "Action", "Adilt", "Adult", "Adventure", "Aheago", "Ahegao", "Ahego", "Anal", "Anal intercourse", "Apron", "Armpit", "Aunt", "Bald", "Bathroom", "Bbew", "Bbm", "Bbw", "BDSM", "Beach", "Beauty Mark", "Bestiality", "Big Areolae", "Big Ass", "Big Breast", "Big Breasts", "Big Dick", "Big nipples", "Big Penis", "BigAss", "Bikini", "Biting", "Black mail", "Blackmail", "Blindfold", "Blinfold", "Blowjob", "Blowjob Face", "Body swap", "Bondage", "Booty", "Breast feeding", "Bride", "Bss", "Bukake", "Bukkake", "Bun hair", "Bunny girl", "Business suit", "Busty", "Cat girl", "Catgirl", "Cheating", "Chinese dress", "Chubby", "Closed eyes", "Co-workers", "Collar", "College", "Comedi", "Comedy", "Condom", "Cooking", "Cosplay", "Cosplaying", "Cousin", "Cow girl", "Cow girls", "Cowgirl", "Creampie", "Cunnilingus", "Curly hair", "Dark skin", "Darkskin", "Daughter", "Deepthroat", "Defloration", "Demon", "Demons", "Dilf", "Dog girl", "Double Penetration", "Doujin", "Drama", "Drugs", "Drunk", "Ecchi", "Elf", "Emotionless sex", "Exhibitionism", "Eyebrows", "Face mask", "Facesitting", "Facial", "Facial hair", "Family", "Fangs", "Fantasy", "Females Only", "Femdom", "Fffm foursome", "Ffm threesome", "Filming", "Fingering", "Fivesome plus", "Footjob", "Forced", "Foreigner", "Fox girl", "Full Color", "Futanari", "Game", "Gangbang", "Garter belt", "Gater belt", "Gender Bender", "Ghost", "Ghotic Lolita", "Glasses", "Gloves", "Gore", "Granddaughter", "Group", "Gyaru", "Hair buns", "hairy", "Handjob", "Harem", "Heart Pupils", "Hentai", "Hidden sex", "High School", "Hipnotis", "Historical", "Hons", "Horn", "Horns", "Horror", "Hot spring", "Hotpants", "Hotspring", "House wife", "HouseWife", "Huge", "Huge boobs", "Huge breasts", "Huge penis", "Humiliation", "Impregnant", "Impregnate", "Impregnation", "Incesst", "Incest", "Inseki", "Inverted nipple", "Inverted Nipples", "Isekai", "Josei", "Kemonomimi", "Kimono", "Kissing", "Kogal", "Kuudere", "Lactation", "Light Hair", "Lingerie", "Lolicon", "Lotion", "Love Hotel", "Magic", "Magical Girl", "Maid", "Manga", "Manhua", "Manhwa", "Mantap", "Martial Arts", "Masked face", "Masturbation", "Mating Press", "Mature", "Mecha", "Miko", "MILF", "Milf. Netorare", "Milftoon", "Military", "Milking", "Mind break", "Mind control", "Mmf Threesome", "Monster", "Monster Girl", "Monsters", "Mosaic censorship", "Mother", "Motion", "Mouse girl", "Mouth mask", "Multiple orgasms", "muscle", "Muscles", "Mystery", "Nakadashi", "Nakdashi", "Netorare", "Netorase", "Netori", "Niece", "Nipple piercing", "Ntr", "Nun", "Nurse", "Office lady", "Office Workers", "Ojousama", "Old man", "Old Woman", "Onee-San", "Oni", "Oppa loli", "Orgy", "Osananajimi", "Outdoors", "Oyakodon", "Paizuri", "Pantyhose", "Parody", "Pet play", "Petite", "Piercing", "Pony tail", "Ponytail", "Ponytails", "Pregnant", "Project", "Prostitution", "Psychological", "Pubic hair", "Rape", "Reincarnation", "Rimjob", "Robot", "Romance", "Romance. Drama", "Rough translation", "Scat", "School", "School Girl", "School girl uniform", "School gym uniform", "School Life", "Schoolgirl outfit", "Schoolgirl uniform", "Sci-fi", "Seinen", "Senior Girl", "Sex toys", "Shemale", "Shibari", "Short Hair", "Shota", "Shotacon", "Shoujo", "Shoujo Ai", "Shounen", "Sister", "Sixty-nine", "Slave", "Slice of Life", "Small breasts", "Smegma", "Smut", "Snake girl", "Sole Female", "Sole Male", "Some male", "Spanking", "Sports", "Sportswear", "Spots", "Squirting", "Stocking", "Stockings", "Story Arc", "Succubus", "Supernatural", "Sweating", "Swimsuit", "Swinging", "Swinsuit", "Tail", "Tail plug", "Tall girl", "Tankoubon", "Teacher", "Thick eyebrows", "Threesome", "Thriller", "Tomboy", "Toys", "Tragedy", "Tree", "Tsundere", "Twintails", "Ugly Bastard", "Uncencored", "Uncensored", "Uncle", "Unusual pupils", "Urination", "Vampire", "Vanilla", "Video Games", "Villainess", "Virgin", "Voyeurism", "Vtuber", "Webtoon", "Webtoons", "Widow", "Wolf girl", "X-ray", "Yandere", "Yuri",
        )
    }
}
