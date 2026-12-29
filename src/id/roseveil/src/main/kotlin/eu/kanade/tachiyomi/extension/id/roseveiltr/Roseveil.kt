package eu.kanade.tachiyomi.extension.id.roseveiltr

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
 * Roseveil (roseveil.my.id): anime/comic/novel site with a public JSON
 * API, live-tested 27 Dec 2026 (comic catalogue only here):
 *  - Browse/search: GET api.roseveil.my.id/api/search
 *    ?sort=popular|latest&limit&page&type=COMIC&q&genre
 *    -> {data:[{title,slug,poster_image_url,...}],total_pages}
 *  - Detail+chapters: GET /api/series/comic/{slug}
 *    -> {title,synopsis,genres:[{name}],units:[{slug,number,title}]}
 *  - Reader: GET /api/series/comic/{slug}/chapter/{chapterSlug}
 *    -> chapter.pages:[{page_number,image_url}] (signed R2 URLs,
 *    fetched fresh on every read)
 * Site routes: /comic/{slug}, /comic/{slug}/chapter/{chapterSlug}.
 * Own extension + site favicon icon (28x28, upscaled).
 */
class Roseveil : HttpSource() {
    init { HostLock.verify() }

    override val name = "Roseveil"
    override val baseUrl = "https://roseveil.my.id"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    private val apiUrl = "https://api.roseveil.my.id/api"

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

    override suspend fun getPopularManga(page: Int): MangasPage = browse(page, "popular")
    override suspend fun getLatestUpdates(page: Int): MangasPage = browse(page, "latest")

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
                        Filter.TriState.STATE_EXCLUDE ->
                            excluded += g.name.lowercase(Locale.ROOT)
                    }
                }
            }
        }
        val genre = included.firstOrNull().orEmpty()
        val result = browse(page, sort.ifBlank { "latest" }, query, genre, status)
        val extra = included.drop(1)
        val filtered = result.mangas.filter { manga ->
            val genres = manga.genre.orEmpty().split(",")
                .map { it.trim().lowercase(Locale.ROOT).replace(' ', '-') }
            (extra.isEmpty() || genres.containsAll(extra)) &&
                genres.none { it.replace('-', ' ') in excluded }
        }
        return MangasPage(filtered, result.hasNextPage)
    }

    private suspend fun browse(
        page: Int,
        sort: String,
        query: String = "",
        genre: String = "",
        status: String = "",
    ): MangasPage {
        val builder = "$apiUrl/search".toHttpUrl().newBuilder()
            .addQueryParameter("sort", sort)
            .addQueryParameter("limit", "24")
            .addQueryParameter("page", page.toString())
            .addQueryParameter("type", "COMIC")
            .apply { if (status.isNotBlank()) addQueryParameter("status", status) }
        if (query.isNotBlank()) builder.addQueryParameter("q", query)
        if (genre.isNotBlank()) builder.addQueryParameter("genre", genre)
        val json = apiGet(builder.build().toString())
        val data = json.optJSONArray("data") ?: JSONArray()
        val mangas = (0 until data.length()).mapNotNull { parseManga(data.optJSONObject(it)) }
            .distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && query.isBlank() && genre.isBlank()) {
            throw IOException("Tidak ada hasil / no results — $query")
        }
        return MangasPage(mangas, mangas.isNotEmpty() && page < json.optInt("total_pages", page))
    }

    private fun parseManga(item: JSONObject?): SManga? {
        if (item == null) return null
        val slug = item.optText("slug").orEmpty()
        val title = item.optText("title").orEmpty()
        if (slug.isBlank() || title.isBlank()) return null
        return SManga.create().also { created ->
            created.url = "/comic/$slug"
            created.title = title
            created.thumbnail_url = absolute(
                item.optText("poster_image_url").orEmpty().ifBlank { item.optText("banner_image_url").orEmpty() },
            )
            created.author = item.optText("author_name").orEmpty().ifBlank { null }
            created.artist = item.optText("artist_name").orEmpty().ifBlank { null }
            created.genre = item.optText("primary_genre").orEmpty()
                .ifBlank { null }
            created.status = parseStatus(
                item.optText("comic_status").orEmpty().ifBlank { item.optText("series_status").orEmpty() },
            )
        }
    }

    private fun parseStatus(text: String): Int = when {
        text.contains("ongoing", true) -> SManga.ONGOING
        text.contains("belum tamat", true) -> SManga.ONGOING
        text.contains("complete", true) || text.contains("tamat", true) -> SManga.COMPLETED
        text.contains("hiatus", true) -> SManga.ON_HIATUS
        text.contains("cancel", true) || text.contains("dropped", true) -> SManga.CANCELLED
        else -> SManga.UNKNOWN
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val slug = manga.url.trimEnd('/').substringAfterLast('/')
        val series = apiGet("$apiUrl/series/comic/$slug")
        if (series.optText("slug").orEmpty().isBlank()) {
            throw IOException("Detail tidak ditemukan / not found — ${manga.url}")
        }
        val details = if (fetchDetails) {
            (parseManga(series) ?: manga).apply {
                description = series.optText("synopsis").orEmpty().ifBlank { null }
                val genres = series.optJSONArray("genres")
                if (genres != null) {
                    genre = (0 until genres.length()).mapNotNull {
                        genres.optJSONObject(it)?.optText("name").orEmpty()?.ifBlank { null }
                    }.joinToString().ifBlank { genre }
                }
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val units = series.optJSONArray("units") ?: JSONArray()
            (0 until units.length()).mapNotNull { i ->
                val unit = units.optJSONObject(i) ?: return@mapNotNull null
                if (unit.optBoolean("is_locked")) return@mapNotNull null
                val chapterSlug = unit.optText("slug").orEmpty()
                if (chapterSlug.isBlank()) return@mapNotNull null
                val number = unit.optText("number").orEmpty()
                SChapter.create().also { created ->
                    created.url = "/comic/$slug/chapter/$chapterSlug"
                    created.name = unit.optText("title").orEmpty().ifBlank { "Chapter $number" }
                    created.chapter_number = number.toFloatOrNull() ?: -1f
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

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        // /comic/{slug}/chapter/{chapterSlug}
        val parts = chapter.url.trim('/').split("/")
        if (parts.size < 4) throw IOException("URL chapter tidak dikenal — ${chapter.url}")
        val json = apiGet("$apiUrl/series/comic/${parts[1]}/chapter/${parts[3]}")
        val pages = json.optJSONObject("chapter")?.optJSONArray("pages") ?: JSONArray()
        val images = (0 until pages.length()).mapNotNull { i ->
            val page = pages.optJSONObject(i) ?: return@mapNotNull null
            val imageUrl = page.optText("image_url").orEmpty().ifBlank { null } ?: return@mapNotNull null
            page.optInt("page_number", i + 1) to imageUrl
        }.sortedBy { it.first }.map { it.second }
        if (images.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, getChapterUrl(chapter), imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun absolute(path: String): String? = when {
        path.isBlank() -> null
        path.startsWith("http") -> path
        path.startsWith("/") -> "https://api.roseveil.my.id$path"
        else -> "$apiUrl/$path"
    }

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
        val formats = listOf("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'", "yyyy-MM-dd")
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
        // Common genres from GET /api/genres (live 27 Dec 2026).
        private val SORT_NAMES = arrayOf("Terbaru", "Populer", "Rating")
        private val SORT_VALUES = arrayOf("latest", "popular", "rating")
        private val STATUS_NAMES = arrayOf("Semua", "Ongoing", "Completed")
        private val STATUS_VALUES = arrayOf("", "ONGOING", "COMPLETED")
        private val GENRES = listOf("Action" to "action", "Adaptation" to "adaptation", "Adoption" to "adoption", "Adult" to "adult", "Adut" to "adut", "Advanture" to "advanture", "Adventure" to "adventure", "Age Gap" to "age-gap", "Agegap" to "agegap", "Ahegao" to "ahegao", "Aksi" to "aksi", "Anal" to "anal", "Angst" to "angst", "Animals" to "animals", "Anthology" to "anthology", "Apocalyptic" to "apocalyptic", "Apron" to "apron", "Assassin" to "assassin", "Bad Girl" to "bad-girl", "Ball Sucking" to "ball-sucking", "Battle Romance" to "battle-romance", "Bdsm" to "bdsm", "Beastman" to "beastman", "Big Areolae" to "big-areolae", "Big Ass" to "big-ass", "Big Breast" to "big-breast", "Big Breasts" to "big-breasts", "Big Penis" to "big-penis", "Bikini" to "bikini", "Bisexual" to "bisexual", "Blackmail" to "blackmail", "Blindfold" to "blindfold", "Blowjob" to "blowjob", "Blowjob Face" to "blowjob-face", "Bondage" to "bondage", "Boys Love" to "boys-love", "Business Suit" to "business-suit", "Cantik" to "cantik", "Celeb" to "celeb", "Celebrity" to "celebrity", "Cheating" to "cheating", "Child" to "child", "Childhood Friend" to "childhood-friend", "Childhood Friends" to "childhood-friends", "Childhoods Friend" to "childhoods-friend", "Chilhood" to "chilhood", "Collagelife" to "collagelife", "Collar" to "collar", "College" to "college", "College Life" to "college-life", "Comedi" to "comedi", "Comedy" to "comedy", "Comedy Fantasy Romance Yaoi" to "comedy-fantasy-romance-yaoi", "Comic" to "comic", "Condom" to "condom", "Contemporary" to "contemporary", "Contract" to "contract", "Cooking" to "cooking", "Cosplayer Ml" to "cosplayer-ml", "Cosplaying" to "cosplaying", "Crazy Conflict Drama Angst" to "crazy-conflict-drama-angst", "Crime" to "crime", "Crossdressing" to "crossdressing", "Crush" to "crush", "Crybaby Top" to "crybaby-top", "Cunnilingus" to "cunnilingus", "Danmei" to "danmei", "Dark Academy" to "dark-academy", "Defloration" to "defloration", "Delinquent" to "delinquent", "Demon" to "demon", "Demons" to "demons", "Dewasa" to "dewasa", "Double Penetration" to "double-penetration", "Drama" to "drama", "Drama Fantasy" to "drama-fantasy", "Drunk" to "drunk", "Ecchi" to "ecchi", "Emotional" to "emotional", "Emotionless Sex" to "emotionless-sex", "Enemies To Lovers" to "enemies-to-lovers", "Enemy To Lovers" to "enemy-to-lovers", "Esper" to "esper", "Exhibitionism" to "exhibitionism", "Eye Covering Bang" to "eye-covering-bang", "Family" to "family", "Famtasy" to "famtasy", "Fanrasy" to "fanrasy", "Fantas" to "fantas", "Fantasi" to "fantasi", "Fantasi Romance" to "fantasi-romance", "Fantasi Romantis" to "fantasi-romantis", "Fantasy" to "fantasy", "Fantasy Rmance" to "fantasy-rmance", "Fantasy Romance" to "fantasy-romance", "Femdom" to "femdom", "Femdombdsm" to "femdombdsm", "Fetish" to "fetish", "Ffm Threesome" to "ffm-threesome", "Filming" to "filming", "Fingering" to "fingering", "First Love" to "first-love", "Full Color" to "full-color", "Full Colour" to "full-colour", "Furry" to "furry", "Gaib" to "gaib", "Game" to "game", "Gender Bender" to "gender-bender", "Genderswap" to "genderswap", "Ghost" to "ghost", "Glasses" to "glasses", "Gloves" to "gloves", "Group" to "group", "Guide" to "guide", "Guideverse" to "guideverse", "Gyaru" to "gyaru", "Hairy" to "hairy", "Handjob" to "handjob", "Hard Working Fl" to "hard-working-fl", "Harem" to "harem", "Healing" to "healing", "Hentai" to "hentai", "Historial" to "historial", "Historical" to "historical", "Historical Romance" to "historical-romance", "History" to "history", "Horor" to "horor", "Horror" to "horror", "Horse Girl" to "horse-girl", "Humiliation" to "humiliation", "Husband" to "husband", "Idol" to "idol", "Impregnation" to "impregnation", "Isekai" to "isekai", "Josai" to "josai", "Josei" to "josei", "Josei Romance School Life" to "josei-romance-school-life", "Joseiw" to "joseiw", "Kelahiran Kembali" to "kelahiran-kembali", "Kemampuan Supranatural" to "kemampuan-supranatural", "Kemomimi" to "kemomimi", "Kemonomimi" to "kemonomimi", "Kerajaan" to "kerajaan", "Kiamat" to "kiamat", "Kingdom" to "kingdom", "Kissing" to "kissing", "Kuat" to "kuat", "Lactation" to "lactation", "Lingerie" to "lingerie", "Litrpg" to "litrpg", "Long Strip" to "long-strip", "Lovehate" to "lovehate", "Magic" to "magic", "Maid" to "maid", "Manga" to "manga", "Manhua" to "manhua", "Manhwa" to "manhwa", "Marriage" to "marriage", "Martial Arts" to "martial-arts", "Masturbation" to "masturbation", "Matur" to "matur", "Mature" to "mature", "Mecha" to "mecha", "Medical" to "medical", "Memory Loss" to "memory-loss", "Metafiction" to "metafiction", "Milf" to "milf", "Military" to "military", "Mind Break" to "mind-break", "Mind Control" to "mind-control", "Mirror" to "mirror", "Mirroradventure" to "mirroradventure", "Mistery" to "mistery", "Misunderstanding" to "misunderstanding", "Modern" to "modern", "Modern Fantasy" to "modern-fantasy", "Modern Fusion Fantasy" to "modern-fusion-fantasy", "Modern Setting" to "modern-setting", "Monster" to "monster", "Monsters" to "monsters", "Mosaic Censorship" to "mosaic-censorship", "Mpreg" to "mpreg", "Multimouth Blowjob" to "multimouth-blowjob", "Multipanel Sequence" to "multipanel-sequence", "Multiple Orgasms" to "multiple-orgasms", "Muscle" to "muscle", "Mysteri" to "mysteri", "Mystery" to "mystery", "Nakadashi" to "nakadashi", "Nanny Balas Dendam" to "nanny-balas-dendam", "Netorare" to "netorare", "Netori" to "netori", "Ntr" to "ntr", "Obsess" to "obsess", "Obsessed" to "obsessed", "Obsessive Male Lead" to "obsessive-male-lead", "Obssesive Male Lead" to "obssesive-male-lead", "Office" to "office", "Office Life" to "office-life", "Office Romance" to "office-romance", "Office Work" to "office-work", "Office Workers" to "office-workers", "Official Colour" to "official-colour", "Older Bottom" to "older-bottom", "Older Fl" to "older-fl", "Omegaverse" to "omegaverse", "One Night Stand" to "one-night-stand", "One Shot" to "one-shot", "Oneshot" to "oneshot", "Paizuri" to "paizuri", "Paladin" to "paladin", "Pantyhose" to "pantyhose", "Part Time" to "part-time", "Pengacara" to "pengacara", "Pengasuhan Anak" to "pengasuhan-anak", "Pet" to "pet", "Petualangan" to "petualangan", "Pixie Cut" to "pixie-cut", "Political" to "political", "Posesif Ml" to "posesif-ml", "Possessive Ml" to "possessive-ml", "Power Bottom" to "power-bottom", "Pregnant" to "pregnant", "Prettyboy" to "prettyboy", "Project" to "project", "Prostitution" to "prostitution", "Psychological" to "psychological", "Psychology" to "psychology", "Rape" to "rape", "Redflag" to "redflag", "Regresi" to "regresi", "Regresion" to "regresion", "Regression" to "regression", "Regret" to "regret", "Reincanation" to "reincanation", "Reincarnation" to "reincarnation", "Revenge" to "revenge", "Reverse Harem" to "reverse-harem", "Rich" to "rich", "Rimjob" to "rimjob", "Roamance" to "roamance", "Roamnce" to "roamnce", "Roman" to "roman", "Roman Kingdom" to "roman-kingdom", "Roman Office" to "roman-office", "Romance" to "romance", "Romance Fantasy" to "romance-fantasy", "Romance Shoujo" to "romance-shoujo", "Romantis" to "romantis", "Romcom" to "romcom", "Royal" to "royal", "Royal Family" to "royal-family", "Royalty" to "royalty", "School" to "school", "School Life" to "school-life", "Schoolgirl Uniform" to "schoolgirl-uniform", "Sci Fi" to "sci-fi", "Science Fiction" to "science-fiction", "Second Life" to "second-life", "Secret Baby" to "secret-baby", "Seinen" to "seinen", "Series" to "series", "Sex Toys" to "sex-toys", "Short Story" to "short-story", "Shota" to "shota", "Shotacon" to "shotacon", "Shoujo" to "shoujo", "Shoujo Ai" to "shoujo-ai", "Shoujo Romance" to "shoujo-romance", "Shoujo Romance Fantasy" to "shoujo-romance-fantasy", "Shoujog" to "shoujog", "Shouju" to "shouju", "Shounen" to "shounen", "Shounen Ai" to "shounen-ai", "Showbiz" to "showbiz", "Slice Of Life" to "slice-of-life", "Slice Of Slice" to "slice-of-slice", "Smut" to "smut", "Sole Female" to "sole-female", "Sole Male" to "sole-male", "Sport" to "sport", "Sports" to "sports", "Stocking" to "stocking", "Stockings" to "stockings", "Story Arc" to "story-arc", "Straight" to "straight", "Super Power" to "super-power", "Supernatural" to "supernatural", "Superpower" to "superpower", "Supranatural" to "supranatural", "Survival" to "survival", "Sweating" to "sweating", "Swimsuit" to "swimsuit", "System" to "system", "Tail" to "tail", "Tentacles" to "tentacles", "Thriller" to "thriller", "Time Travel" to "time-travel", "Tomboy" to "tomboy", "Toxic Relationship" to "toxic-relationship", "Tragedy" to "tragedy", "Tragedyangst" to "tragedyangst", "Tragis" to "tragis", "Transmigration" to "transmigration", "Trauma" to "trauma", "Tsundere" to "tsundere", "Twintails" to "twintails", "Uncensored" to "uncensored", "Unusual Pupils" to "unusual-pupils", "Urban Fantasy" to "urban-fantasy", "Vampires" to "vampires", "Video Games" to "video-games", "Villainess" to "villainess", "Virginity" to "virginity", "Virtual Reality" to "virtual-reality", "Wdwq" to "wdwq", "Web Novel" to "web-novel", "Web Novel Kr" to "web-novel-kr", "Webtoon" to "webtoon", "Webtoons" to "webtoons", "Wholesome" to "wholesome", "Widow" to "widow", "Wife" to "wife", "Woman" to "woman", "X Ray" to "x-ray", "Xuanhuan" to "xuanhuan", "Yandere" to "yandere", "Yandere Ml" to "yandere-ml", "Yaoi" to "yaoi", "Ydrama" to "ydrama", "Young Adult" to "young-adult", "Younger Ml" to "younger-ml", "Younger Top" to "younger-top", "Yuri" to "yuri")
    }
}
