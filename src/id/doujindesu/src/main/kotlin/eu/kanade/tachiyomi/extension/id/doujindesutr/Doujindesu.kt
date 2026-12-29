package eu.kanade.tachiyomi.extension.id.doujindesutr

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
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

/**
 * Doujindesu (doujin.desu.xxx), React SPA. The public API answers
 * {"_enc_resp_": "<hex>"}; the SPA bundle carries the scheme, proven
 * live 27 Dec 2026 against the real payload:
 *  - hourly key: salt + "_" + floor(now/3600000), Java-style string
 *    hash, then a 32-char LCG key (1664525/1013904223);
 *  - XOR stream over the hex bytes, then decodeURIComponent +
 *    JSON.parse (current hour, then -1/+1 like the SPA).
 * Decrypted shapes: browse = top-level array
 * [{slug,title,cover_url,status,type,chapters[],manga_genres[]}],
 * pagination limit/offset with x-total-count header; detail
 * /api/manga/{slug} adds description/author/artist/chapters[];
 * reader /api/chapters/{id} -> content_urls[] (signed URLs, image
 * host requires the Referer header below). Genre filter takes
 * comma-joined slugs (server OR); excluded genres are applied
 * client-side from manga_genres. Site routes /manga/{slug} and
 * /reader/{id}. Own extension + site favicon icon, versionId = 2.
 */
class Doujindesu : HttpSource() {
    init { HostLock.verify() }

    override val name = "Doujindesu"
    override val baseUrl = "https://doujin.desu.xxx"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept", "application/json")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    // ------------------------------------------------------------------
    // Filters (values proven against the live API 27 Dec 2026)
    // ------------------------------------------------------------------

    private class GenreFilter(val slug: String, name: String) : Filter.TriState(name)
    private class GenreGroup :
        Filter.Group<GenreFilter>("Genre", GENRES.map { GenreFilter(it.second, it.first) })

    private class SortFilter : Filter.Select<String>(
        "Urutkan",
        arrayOf(
            "Update Chapter Terbaru", "Terpopuler", "Terbaru",
            "Terlama", "Rating", "Judul A-Z",
        ),
    ) {
        val value: String
            get() = arrayOf(
                "latest_chapter", "views", "newest",
                "oldest", "rating", "title_asc",
            )[state]
    }

    private class StatusFilter : Filter.Select<String>(
        "Status",
        arrayOf("Semua", "Ongoing", "Completed", "Hiatus"),
    ) {
        val value: String
            get() = arrayOf("", "publishing", "completed", "hiatus")[state]
    }

    private class TypeFilter : Filter.Select<String>(
        "Tipe",
        arrayOf("Semua", "Doujinshi", "Manga", "Manhwa"),
    ) {
        val value: String
            get() = arrayOf("", "doujinshi", "manga", "manhwa")[state]
    }

    override fun getFilterList(): FilterList = FilterList(
        SortFilter(),
        StatusFilter(),
        TypeFilter(),
        Filter.Separator(),
        GenreGroup(),
    )

    override suspend fun getPopularManga(page: Int): MangasPage =
        browse(page, "views", "", emptyList(), "", "", emptySet())

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        browse(page, "latest_chapter", "", emptyList(), "", "", emptySet())

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        var sort = "latest_chapter"
        var status = ""
        var type = ""
        val included = mutableListOf<String>()
        val excluded = mutableSetOf<String>()
        filters.forEach { filter ->
            when (filter) {
                is SortFilter -> sort = filter.value
                is StatusFilter -> status = filter.value
                is TypeFilter -> type = filter.value
                is GenreGroup -> filter.state.forEach { genre ->
                    when (genre.state) {
                        Filter.TriState.STATE_INCLUDE -> included += genre.slug
                        Filter.TriState.STATE_EXCLUDE -> excluded += genre.slug
                    }
                }
                else -> Unit
            }
        }
        return browse(page, sort, query, included, status, type, excluded)
    }

    private suspend fun browse(
        page: Int,
        sort: String,
        query: String,
        genres: List<String>,
        status: String,
        type: String,
        excluded: Set<String>,
    ): MangasPage {
        val offset = (page - 1) * PAGE_SIZE
        val url = "$baseUrl/api/manga".toHttpUrl().newBuilder()
            .addQueryParameter("limit", PAGE_SIZE.toString())
            .addQueryParameter("offset", offset.toString())
            .addQueryParameter("sort", sort)
            .apply {
                if (query.isNotBlank()) addQueryParameter("search", query)
                if (genres.isNotEmpty()) {
                    addQueryParameter("genre", genres.joinToString(","))
                }
                if (status.isNotBlank()) addQueryParameter("status", status)
                if (type.isNotBlank()) addQueryParameter("type", type)
            }
            .build().toString()
        val (payload, total) = apiGet(url)
        val data = when (payload) {
            is JSONArray -> payload
            is JSONObject -> payload.optJSONArray("data")
                ?: payload.optJSONArray("manga") ?: JSONArray()
            else -> JSONArray()
        }
        val mangas = (0 until data.length()).mapNotNull { i ->
            val item = data.optJSONObject(i) ?: return@mapNotNull null
            val slug = item.optText("slug").orEmpty()
            if (slug.isBlank()) return@mapNotNull null
            if (excluded.isNotEmpty() &&
                genreSlugs(item).any { it in excluded }
            ) {
                return@mapNotNull null
            }
            SManga.create().apply {
                this.url = "/manga/$slug"
                title = item.optText("title").orEmpty().ifBlank { slug }
                thumbnail_url = absoluteUrl(
                    listOf("cover_url", "cover_image", "cover", "thumbnail", "image")
                        .firstNotNullOfOrNull { item.optText(it).orEmpty().ifBlank { null } },
                )
                genre = genreNames(item).joinToString(", ").ifBlank { null }
            }
        }
        val hasNext = if (total != null) {
            offset + data.length() < total
        } else {
            data.length() >= PAGE_SIZE
        }
        return MangasPage(mangas, hasNext)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val slug = manga.url.trimEnd('/').substringAfterLast('/')
        val (payload, _) = apiGet("$baseUrl/api/manga/$slug")
        val item = when (payload) {
            is JSONObject -> payload.optJSONObject("data") ?: payload
            else -> throw IOException("Detail Doujindesu tidak dikenal — ${manga.url}")
        }
        val details = if (fetchDetails) {
            SManga.create().apply {
                url = manga.url
                title = item.optText("title").orEmpty().ifBlank { manga.title }
                thumbnail_url = absoluteUrl(
                    listOf("cover_url", "cover_image", "cover", "thumbnail", "image")
                        .firstNotNullOfOrNull { item.optText(it).orEmpty().ifBlank { null } },
                ) ?: manga.thumbnail_url
                author = item.optText("author").orEmpty().ifBlank { null }
                artist = item.optText("artist").orEmpty().ifBlank { null }
                description = stripHtml(
                    item.optText("description").orEmpty()
                        .ifBlank { item.optText("synopsis").orEmpty() },
                ).ifBlank { null }
                genre = (genreNames(item) + listOfNotNull(
                    item.optText("type").orEmpty().ifBlank { null }
                        ?.replaceFirstChar { it.uppercase() },
                )).distinct().joinToString(", ").ifBlank { null }
                status = parseStatus(item.optText("status").orEmpty())
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val array = item.optJSONArray("chapters") ?: JSONArray()
            (0 until array.length()).mapNotNull { i ->
                val ch = array.optJSONObject(i) ?: return@mapNotNull null
                val id = ch.optText("id").orEmpty().ifBlank { ch.optText("slug").orEmpty() }
                if (id.isBlank()) return@mapNotNull null
                val number = ch.optDouble("chapter_number", Double.NaN)
                SChapter.create().apply {
                    url = "/reader/$id"
                    name = ch.optText("title").orEmpty().ifBlank {
                        if (number.isNaN()) {
                            "Chapter"
                        } else {
                            "Chapter ${formatNumber(number)}"
                        }
                    }
                    chapter_number = if (number.isNaN()) -1f else number.toFloat()
                    date_upload = parseIsoDate(ch.optText("created_at").orEmpty())
                }
            }.distinctBy { it.url }.sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter / no chapters — ${manga.url}")
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val id = chapter.url.trimEnd('/').substringAfterLast('/')
        val (payload, _) = apiGet("$baseUrl/api/chapters/$id")
        val item = when (payload) {
            is JSONObject -> payload.optJSONObject("data") ?: payload
            else -> throw IOException("Chapter Doujindesu tidak dikenal — ${chapter.url}")
        }
        val images = item.optJSONArray("content_urls")
            ?: item.optJSONArray("images")
            ?: item.optJSONArray("pages") ?: JSONArray()
        val urls = (0 until images.length()).mapNotNull { i ->
            val value = images.optText(i).orEmpty().ifBlank {
                images.optJSONObject(i)?.optText("image_url").orEmpty() ?: ""
            }
            absoluteUrl(value.ifBlank { null })
        }
        if (urls.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no pages — ${chapter.url}")
        }
        return urls.mapIndexed { index, imageUrl ->
            Page(index, getChapterUrl(chapter), imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    // ------------------------------------------------------------------
    // API + _enc_resp_ decryption (mirrors the SPA bundle)
    // ------------------------------------------------------------------

    /** Returns the decrypted payload and the x-total-count, if sent. */
    private suspend fun apiGet(url: String): Pair<Any, Int?> {
        val (body, total) = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry().use { response ->
                response.body.string() to
                    response.header("x-total-count")?.toIntOrNull()
            }
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        val trimmed = body.trimStart()
        if (!trimmed.startsWith("{")) {
            return parseJson(trimmed, url) to total
        }
        val json = try {
            JSONObject(trimmed)
        } catch (e: Exception) {
            throw IOException("Respons bukan JSON / not JSON — $url", e)
        }
        val encrypted = json.optText("_enc_resp_").orEmpty()
        if (encrypted.isBlank()) return json to total
        return decryptEncResp(encrypted, url) to total
    }

    private fun decryptEncResp(hex: String, url: String): Any {
        val bucket = System.currentTimeMillis() / 3600000
        var lastError: Exception? = null
        for (candidate in listOf(bucket, bucket - 1, bucket + 1)) {
            try {
                val key = hourlyKey(candidate)
                val bytes = ByteArray(hex.length / 2)
                var state = 42
                for (i in bytes.indices) {
                    val cipher = hex.substring(i * 2, i * 2 + 2).toInt(16)
                    val plain = cipher xor key[i % key.length].code xor (i * 13) xor state
                    bytes[i] = (plain and 255).toByte()
                    state = (state + cipher) % 256
                }
                // The SPA does decodeURIComponent(xorResult); URLDecoder
                // also turns '+' into a space, which decodeURIComponent
                // does not, so protect literal '+' first (the encoder
                // emits %2B for a real plus, so this is only a guard).
                val encoded = String(bytes, Charsets.ISO_8859_1)
                    .replace("+", "%2B")
                val decoded = URLDecoder.decode(encoded, "UTF-8")
                return parseJson(decoded.trim(), url)
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw IOException(
            "Gagal mendekripsi respons Doujindesu (_enc_resp_) — $url",
            lastError,
        )
    }

    private fun hourlyKey(bucket: Long): String {
        val input = SALT + "_" + bucket
        var hash = 0
        for (ch in input) {
            hash = (hash shl 5) - hash + ch.code
        }
        var seed = abs(hash.toLong())
        if (seed == 0L) seed = 123456789L
        val key = StringBuilder(32)
        repeat(32) {
            seed = (seed * 1664525 + 1013904223) % 4294967296L
            key.append((33 + (seed % 93).toInt()).toChar())
        }
        return key.toString()
    }

    private fun parseJson(text: String, url: String): Any = try {
        if (text.startsWith("[")) JSONArray(text) else JSONObject(text)
    } catch (e: Exception) {
        throw IOException("Respons bukan JSON / not JSON — $url", e)
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private fun absoluteUrl(value: String?): String? = when {
        value.isNullOrBlank() -> null
        value.startsWith("http") -> value
        value.startsWith("//") -> "https:$value"
        value.startsWith("/") -> baseUrl + value
        else -> "$baseUrl/$value"
    }

    private fun genreEntries(item: JSONObject): List<JSONObject> {
        val array = item.optJSONArray("manga_genres") ?: return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            array.optJSONObject(i)?.optJSONObject("genres")
        }
    }

    private fun genreNames(item: JSONObject): List<String> =
        genreEntries(item).mapNotNull { it.optText("name").orEmpty().ifBlank { null } }

    private fun genreSlugs(item: JSONObject): List<String> =
        genreEntries(item).mapNotNull { it.optText("slug").orEmpty().ifBlank { null } }

    private fun parseStatus(text: String): Int = when {
        text.contains("ongoing", true) || text.contains("publishing", true) ->
            SManga.ONGOING
        text.contains("complet", true) -> SManga.COMPLETED
        text.contains("hiatus", true) -> SManga.ON_HIATUS
        text.contains("cancel", true) || text.contains("dropped", true) ->
            SManga.CANCELLED
        else -> SManga.UNKNOWN
    }

    private fun stripHtml(html: String): String = html
        .replace(Regex("(?i)<br\\s*/?>"), "\n")
        .replace(Regex("(?i)</(p|div)>"), "\n")
        .replace(Regex("<[^>]+>"), "")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace(Regex("\n{3,}"), "\n\n")
        .trim()

    private fun formatNumber(number: Double): String =
        if (number % 1.0 == 0.0) number.toInt().toString() else number.toString()

    private fun parseIsoDate(text: String): Long {
        if (text.isBlank()) return 0L
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd HH:mm:ss",
        )
        for (pattern in patterns) {
            try {
                return SimpleDateFormat(pattern, Locale.ROOT).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }.parse(text)?.time ?: 0L
            } catch (_: Exception) {
                // try the next pattern
            }
        }
        return 0L
    }

    companion object {
        private const val PAGE_SIZE = 30
        private const val SALT =
            "doujindesu-scrapers-cannot-read-this-super-secret-salt-2026-v2"

        // From GET /api/genres, 27 Dec 2026 (name to slug).
        private val GENRES = listOf(
        "Age Progression" to "age-progression",
        "Age Regression" to "age-regression",
        "Ahegao" to "ahegao",
        "All The Way Through" to "all-the-way-through",
        "Amputee" to "amputee",
        "Anal" to "anal",
        "Anorexia" to "anorexia",
        "Apron" to "apron",
        "Artist CG" to "artist-cg",
        "Aunt" to "aunt",
        "Bald" to "bald",
        "Bestiality" to "bestiality",
        "Big Ass" to "big-ass",
        "Big Breast" to "big-breast",
        "Big Penis" to "big-penis",
        "Bike Shorts" to "bike-shorts",
        "Bikini" to "bikini",
        "Birth" to "birth",
        "Bisexual" to "bisexual",
        "Blackmail" to "blackmail",
        "Blindfold" to "blindfold",
        "Bloomers" to "bloomers",
        "Blowjob" to "blowjob",
        "Body Swap" to "body-swap",
        "Bodysuit" to "bodysuit",
        "Bondage" to "bondage",
        "Business Suit" to "business-suit",
        "Cheating" to "cheating",
        "Collar" to "collar",
        "Condom" to "condom",
        "Cousin" to "cousin",
        "Crossdressing" to "crossdressing",
        "Cunnilingus" to "cunnilingus",
        "Dark Skin" to "dark-skin",
        "Daughter" to "daughter",
        "Defloration" to "defloration",
        "Demon" to "demon",
        "Demon Girl" to "demon-girl",
        "Dick Growth" to "dick-growth",
        "DILF" to "dilf",
        "Double Penetration" to "double-penetration",
        "Drugs" to "drugs",
        "Drunk" to "drunk",
        "Elf" to "elf",
        "Emotionless Sex" to "emotionless-sex",
        "Exhibitionism" to "exhibitionism",
        "Eyepatch" to "eyepatch",
        "Females Only" to "females-only",
        "Femdom" to "femdom",
        "Filming" to "filming",
        "Fingerin" to "fingerin",
        "Fingering" to "fingering",
        "Foot" to "foot",
        "Footjob" to "footjob",
        "Full Color" to "full-color",
        "Furry" to "furry",
        "Futanari" to "futanari",
        "Garter Belt" to "garter-belt",
        "Gender Bender" to "gender-bender",
        "Ghost" to "ghost",
        "Glasses" to "glasses",
        "Group" to "group",
        "Guro" to "guro",
        "Gyaru" to "gyaru",
        "Hairy" to "hairy",
        "Handjob" to "handjob",
        "Harem" to "harem",
        "Horns" to "horns",
        "Huge Breast" to "huge-breast",
        "Huge Breastm Condom" to "huge-breastm-condom",
        "Huge Penis" to "huge-penis",
        "Humilation" to "humilation",
        "Humiliation" to "humiliation",
        "Impregnation" to "impregnation",
        "Incest" to "incest",
        "Inflation" to "inflation",
        "Insect" to "insect",
        "Inseki" to "inseki",
        "Inverted Nipples" to "inverted-nipples",
        "Invisible" to "invisible",
        "Kemomi" to "kemomi",
        "Kemomimi" to "kemomimi",
        "Kimono" to "kimono",
        "Lactation" to "lactation",
        "Leotard" to "leotard",
        "Lingerie" to "lingerie",
        "Loli" to "loli",
        "Lolipai" to "lolipai",
        "Maid" to "maid",
        "Males Only" to "males-only",
        "Masturbation" to "masturbation",
        "Miko" to "miko",
        "MILF" to "milf",
        "Mind Break" to "mind-break",
        "Mind Control" to "mind-control",
        "Minigirl" to "minigirl",
        "Miniguy" to "miniguy",
        "Monster" to "monster",
        "Monster Girl" to "monster-girl",
        "Mother" to "mother",
        "Multi-work Series" to "multi-work-series",
        "Muscle" to "muscle",
        "Musscle" to "musscle",
        "Nakadashi" to "nakadashi",
        "Necrophilia" to "necrophilia",
        "Netorare" to "netorare",
        "Niece" to "niece",
        "Nipple Fuck" to "nipple-fuck",
        "Nurse" to "nurse",
        "Old Man" to "old-man",
        "Oyakodon" to "oyakodon",
        "Paizuri" to "paizuri",
        "Pantyhose" to "pantyhose",
        "Possession" to "possession",
        "Pregnant" to "pregnant",
        "Prostitution" to "prostitution",
        "Rape" to "rape",
        "Rimjob" to "rimjob",
        "Scat" to "scat",
        "School Uniform" to "school-uniform",
        "Sex Toys" to "sex-toys",
        "Shemale" to "shemale",
        "Shota" to "shota",
        "Sister" to "sister",
        "Sleeping" to "sleeping",
        "Slime" to "slime",
        "Small Breast" to "small-breast",
        "Snuff" to "snuff",
        "Sole Female" to "sole-female",
        "Sole Male" to "sole-male",
        "Stocking" to "stocking",
        "Story Arc" to "story-arc",
        "Sumata" to "sumata",
        "Sweating" to "sweating",
        "Swimsuit" to "swimsuit",
        "Tanlines" to "tanlines",
        "Teacher" to "teacher",
        "Tentacles" to "tentacles",
        "Tomboy" to "tomboy",
        "Tomgirl" to "tomgirl",
        "Torture" to "torture",
        "Twins" to "twins",
        "Twintails" to "twintails",
        "Uncensored" to "uncensored",
        "Uncesored" to "uncesored",
        "Unusual Pupils" to "unusual-pupils",
        "Virginity" to "virginity",
        "Webtoon" to "webtoon",
        "Widow" to "widow",
        "X-Ray" to "x-ray",
        "Yandere" to "yandere",
        "Yaoi" to "yaoi",
        "Yuri" to "yuri",
        )
    }
}
