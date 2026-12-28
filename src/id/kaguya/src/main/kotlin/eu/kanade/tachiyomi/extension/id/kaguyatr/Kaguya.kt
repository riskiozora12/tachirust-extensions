package eu.kanade.tachiyomi.extension.id.kaguyatr

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.multisrc.hostlock.optText

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Kaguya (02.kaguya.re): situs Next.js seplatform KumoPoi. Parser HTML
 * tebakan lama rusak di HP user 27 Dec 2026: tombol "Baca Sekarang"
 * (URL sama dengan chapter pertama) menang dedup sehingga jadi chapter
 * palsu di urutan terbawah, nama chapter kotor ("Chapter 6 114
 * 1 minggu" = nomor + views + tanggal relatif), dan reader cuma
 * memungut 5 gambar settings/iklan dari payload karena halaman asli
 * dimuat client-side. Jalur asli situs (bundle JS + dites live lewat
 * IP residential 27 Dec 2026; dari VM kena WAF Cloudflare 403, di HP
 * user lolos):
 *  - Daftar: GET tsuki.kaguya.re/api/v1/comics?sort&page&limit=24
 *    [&search&type&status&genre=slug,slug&excludeGenre=slug]
 *  - Detail: GET /api/v1/comics/{slug}; chapter:
 *    GET /api/v1/comics/{slug}/chapters?limit=1300
 *    -> {data:{chapters:[{id,number,title,isLocked,publishedAt}]}}.
 *    Nama bersih "Chapter {number}" (title situs bila ada), tanpa
 *    tombol Baca Sekarang.
 *  - Reader: GET /api/reader/challenge -> proof-of-work SHA-256
 *    "{salt}:{nonce base36}" berawalan "0" x difficulty, lalu POST
 *    /api/reader/manifest {chapterId,challenge,powNonce} ->
 *    {data:{locked,pages:[{id,order,mode,token}]}} (Saikai no Yuusha
 *    ch 1.1 = 18 halaman asli, bukan iklan). Gambar di
 *    /api/reader/media?token=..&mode=..; manifest memasang cookie
 *    sesi media yang disimpan cookie jar host dan dipakai image
 *    loader. Syarat header terbukti live: Referer wajib berawalan
 *    {baseUrl}/comic/ (Referer root = 403 di challenge DAN media),
 *    challenge/manifest wajib Sec-Fetch empty/cors/same-origin,
 *    media wajib Sec-Fetch image/no-cors/same-origin. Halaman dummy
 *    honeypot ditolak.
 *  - Cover relatif di storage.kaguyacdn.my.id, butuh Referer Kaguya.
 * versionId = 2. Own extension + site logo icon. MIXED (genre Adult).
 */
class Kaguya : HttpSource() {
    init { HostLock.verify() }

    override val name = "Kaguya"
    override val baseUrl = "https://02.kaguya.re"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    private val apiUrl = "https://tsuki.kaguya.re/api/v1"
    private val imageUrl = "https://storage.kaguyacdn.my.id"

    // Header bawaan dipakai juga image loader host untuk cover +
    // halaman reader: media menolak (403) tanpa trio Sec-Fetch image
    // dan tanpa Referer berawalan /comic/. Challenge/manifest
    // menimpanya dengan empty/cors (Referer tetap /comic/).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set(
            "User-Agent",
            "Mozilla/5.0 (Linux; Android 13; SM-A135F) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
        )
        .set("Referer", "$baseUrl/comic/")
        .set("Origin", baseUrl)
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")
        .set("Sec-Fetch-Dest", "image")
        .set("Sec-Fetch-Mode", "no-cors")
        .set("Sec-Fetch-Site", "same-origin")

    private fun apiHeaders(): Headers = headers.newBuilder()
        .set("Accept", "application/json")
        .set("Sec-Fetch-Dest", "empty")
        .set("Sec-Fetch-Mode", "cors")
        .set("Sec-Fetch-Site", "same-origin")
        .build()

    // ------------------------------------------------------------------
    // Filters: urutan/tipe/status + genre tri-state server-side
    // (140 genre teratas dari /api/v1/genres situs, 1116 total).
    // ------------------------------------------------------------------

    private class SortFilter : Filter.Select<String>(
        "Urutkan",
        arrayOf(
            "Terbaru", "Terpopuler", "Bookmark Terbanyak", "Chapter Terbanyak",
            "Tahun Rilis", "A - Z", "Z - A", "Terlama",
        ),
    ) {
        val value: String
            get() = arrayOf(
                "latest", "popular", "bookmarks", "chapters",
                "year", "az", "za", "oldest",
            )[state]
    }

    private class TypeFilter : Filter.Select<String>(
        "Tipe",
        arrayOf("Semua", "Manhwa (Korea)", "Manga (Jepang)", "Manhua (China)"),
    ) {
        val value: String get() = arrayOf("", "MANHWA", "MANGA", "MANHUA")[state]
    }

    private class StatusFilter : Filter.Select<String>(
        "Status",
        arrayOf("Semua", "Ongoing", "End Season", "Tamat", "Dropped"),
    ) {
        val value: String
            get() = arrayOf("", "ONGOING", "END_SEASON", "END", "DROP")[state]
    }

    private class GenreFilter(val slug: String, name: String) : Filter.TriState(name)
    private class GenreGroup : Filter.Group<GenreFilter>(
        "Genre",
        GENRES.map { (genreName, slug) -> GenreFilter(slug, genreName) },
    )

    override fun getFilterList(): FilterList = FilterList(
        SortFilter(),
        TypeFilter(),
        StatusFilter(),
        Filter.Separator(),
        GenreGroup(),
    )

    // ------------------------------------------------------------------
    // Lists
    // ------------------------------------------------------------------

    override suspend fun getPopularManga(page: Int): MangasPage =
        browse(page, sort = "popular")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        browse(page, sort = "latest")

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        var sort = "latest"
        var type = ""
        var status = ""
        val included = mutableListOf<String>()
        val excluded = mutableListOf<String>()
        filters.forEach { filter ->
            when (filter) {
                is SortFilter -> sort = filter.value
                is TypeFilter -> type = filter.value
                is StatusFilter -> status = filter.value
                is GenreGroup -> filter.state.forEach { genre ->
                    when (genre.state) {
                        Filter.TriState.STATE_INCLUDE -> included += genre.slug
                        Filter.TriState.STATE_EXCLUDE -> excluded += genre.slug
                    }
                }
                else -> Unit
            }
        }
        return browse(page, query, sort, type, status, included, excluded)
    }

    private suspend fun browse(
        page: Int,
        query: String = "",
        sort: String = "latest",
        type: String = "",
        status: String = "",
        includedGenres: List<String> = emptyList(),
        excludedGenres: List<String> = emptyList(),
    ): MangasPage {
        val builder = "$apiUrl/comics".toHttpUrl().newBuilder()
            .addQueryParameter("sort", sort)
            .addQueryParameter("page", page.toString())
            .addQueryParameter("limit", "24")
        if (query.isNotBlank()) builder.addQueryParameter("search", query)
        if (type.isNotBlank()) builder.addQueryParameter("type", type)
        if (status.isNotBlank()) builder.addQueryParameter("status", status)
        if (includedGenres.isNotEmpty()) {
            builder.addQueryParameter("genre", includedGenres.joinToString(","))
        }
        if (excludedGenres.isNotEmpty()) {
            builder.addQueryParameter("excludeGenre", excludedGenres.joinToString(","))
        }
        val data = apiGet(builder.build().toString()).optJSONObject("data")
            ?: throw IOException("Respons daftar tidak dikenal — $name")
        val items = data.optJSONArray("data") ?: JSONArray()
        val mangas = (0 until items.length()).mapNotNull { i ->
            items.optJSONObject(i)?.let { parseManga(it) }
        }
        if (mangas.isEmpty() && page == 1 && query.isBlank() &&
            includedGenres.isEmpty() && type.isBlank() && status.isBlank()
        ) {
            throw IOException("Tidak ada komik ditemukan / no manga found — $name")
        }
        val totalPages = data.optJSONObject("meta")?.optInt("totalPages", page) ?: page
        return MangasPage(mangas, page < totalPages)
    }

    private fun parseManga(item: JSONObject): SManga? {
        val slug = item.optText("slug").orEmpty()
        val title = item.optText("title").orEmpty().trim()
        if (slug.isBlank() || title.isBlank()) return null
        return SManga.create().apply {
            url = "/comic/$slug"
            this.title = title
            thumbnail_url = coverUrl(
                item.optText("coverMedium").orEmpty().ifBlank { item.optText("cover").orEmpty() },
            )
            genre = (listOf(item.optText("type").orEmpty()) + genreNames(item))
                .filter { it.isNotBlank() }.joinToString().ifBlank { null }
            status = parseStatus(item.optText("status").orEmpty())
        }
    }

    private fun genreNames(item: JSONObject): List<String> {
        val array = item.optJSONArray("genres") ?: return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            array.optJSONObject(i)?.optText("name").orEmpty()?.ifBlank { null }
        }
    }

    private fun parseStatus(text: String): Int = when (text.uppercase(Locale.ROOT)) {
        "ONGOING" -> SManga.ONGOING
        "END", "COMPLETED" -> SManga.COMPLETED
        "END_SEASON" -> SManga.ON_HIATUS
        "DROP", "DROPPED", "CANCELLED" -> SManga.CANCELLED
        else -> SManga.UNKNOWN
    }

    private fun coverUrl(path: String): String? = when {
        path.isBlank() || path == "null" -> null
        path.startsWith("http") -> path
        else -> imageUrl + "/" + path.trimStart('/')
            .split("/").joinToString("/") { segment ->
                URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
            }
    }

    // ------------------------------------------------------------------
    // Detail + chapters (nama bersih dari API, tanpa Baca Sekarang)
    // ------------------------------------------------------------------

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val slug = manga.url.trimEnd('/').substringAfterLast('/')
        val details = if (fetchDetails) {
            val data = apiGet("$apiUrl/comics/$slug").optJSONObject("data")
                ?: throw IOException("Detail tidak ditemukan / series not found — ${manga.url}")
            SManga.create().apply {
                url = manga.url
                title = data.optText("title").orEmpty().trim().ifBlank { manga.title }
                thumbnail_url = coverUrl(
                    data.optText("coverMedium").orEmpty().ifBlank { data.optText("cover").orEmpty() },
                ) ?: manga.thumbnail_url
                author = data.optText("author").orEmpty().ifBlank { null }
                artist = data.optText("artist").orEmpty().ifBlank { null }
                val altTitles = data.optJSONArray("altTitles")?.let { array ->
                    (0 until array.length()).mapNotNull { i ->
                        array.optText(i).orEmpty().ifBlank { null }
                    }
                }.orEmpty()
                description = listOfNotNull(
                    data.optText("description").orEmpty().ifBlank { null },
                    altTitles.takeIf { it.isNotEmpty() }
                        ?.let { "Judul alternatif: " + it.joinToString(", ") },
                ).joinToString("\n\n").ifBlank { null }
                genre = (listOf(
                    data.optText("type").orEmpty(),
                    if (data.optInt("year") > 0) data.optInt("year").toString() else "",
                ) + genreNames(data))
                    .filter { it.isNotBlank() }.joinToString().ifBlank { null }
                status = parseStatus(data.optText("status").orEmpty())
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val data = apiGet("$apiUrl/comics/$slug/chapters?limit=1300")
                .optJSONObject("data")
            val array = data?.optJSONArray("chapters") ?: JSONArray()
            (0 until array.length()).mapNotNull { i ->
                val chapter = array.optJSONObject(i) ?: return@mapNotNull null
                val id = chapter.optText("id").orEmpty()
                val number = chapter.optText("number").orEmpty()
                if (id.isBlank() || number.isBlank()) return@mapNotNull null
                val label = chapter.optText("title").orEmpty().ifBlank { "Chapter $number" }
                SChapter.create().apply {
                    url = "/comic/$slug/chapter/$id"
                    name = if (chapter.optBoolean("isLocked")) "$label 🔒" else label
                    chapter_number = number.toFloatOrNull() ?: -1f
                    date_upload = parseIsoDate(chapter.optText("publishedAt").orEmpty())
                }
            }.distinctBy { it.url }
                .sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter ditemukan / no chapters — ${manga.url}")
        }
        return SMangaUpdate(details, chapterList)
    }

    // ------------------------------------------------------------------
    // Reader: challenge + proof-of-work + manifest (lihat catatan kelas)
    // ------------------------------------------------------------------

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val chapterId = chapter.url.trimEnd('/').substringAfterLast('/')
        val challengeData = apiGet("$baseUrl/api/reader/challenge")
            .optJSONObject("data")
        val challenge = challengeData?.optText("challenge").orEmpty().orEmpty()
        val salt = challengeData?.optText("salt").orEmpty().orEmpty()
        val difficulty = challengeData?.optInt("difficulty", 0) ?: 0
        val nonce = if (salt.isNotBlank() && difficulty > 0) {
            solvePow(salt, difficulty)
        } else {
            "0"
        }
        val body = JSONObject()
            .put("chapterId", chapterId)
            .put("challenge", challenge)
            .put("powNonce", nonce)
            .toString()
            .toRequestBody("application/json".toMediaType())
        val manifest = try {
            val text = client.newCall(
                POST("$baseUrl/api/reader/manifest", apiHeaders(), body),
            ).awaitSuccessRetry().use { it.body.string() }
            JSONObject(text)
        } catch (e: Exception) {
            throw IOException(
                "Manifest reader gagal / reader manifest failed: ${e.message} — ${chapter.url}",
                e,
            )
        }
        val data = manifest.optJSONObject("data")
        if (data == null || data.optBoolean("locked")) {
            throw IOException(
                "Chapter terkunci / chapter locked (premium atau login) — ${chapter.url}",
            )
        }
        val pages = data.optJSONArray("pages") ?: JSONArray()
        val urls = (0 until pages.length()).mapNotNull { i ->
            val page = pages.optJSONObject(i) ?: return@mapNotNull null
            // Halaman dummy = challenge ditolak server (honeypot).
            if (page.optText("id").orEmpty().startsWith("dummy")) return@mapNotNull null
            val token = page.optText("token").orEmpty()
            if (token.isBlank()) return@mapNotNull null
            if (token.startsWith("http")) {
                token
            } else {
                val mode = page.optText("mode").orEmpty().ifBlank { "r2" }
                "$baseUrl/api/reader/media?token=" +
                    URLEncoder.encode(token, "UTF-8") + "&mode=$mode"
            }
        }
        if (urls.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        return urls.mapIndexed { index, imageUrl ->
            Page(index, getChapterUrl(chapter), imageUrl)
        }
    }

    // Sama persis dengan reader web: nonce base36 pertama yang
    // SHA-256("{salt}:{nonce}") hex-nya berawalan "0" x difficulty.
    private fun solvePow(salt: String, difficulty: Int): String {
        val target = "0".repeat(difficulty)
        val digest = MessageDigest.getInstance("SHA-256")
        for (i in 0 until 200_000) {
            val nonce = i.toString(36)
            val hash = digest.digest("$salt:$nonce".toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
            if (hash.startsWith(target)) return nonce
        }
        return "0"
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    // ------------------------------------------------------------------
    // HTTP / dates
    // ------------------------------------------------------------------

    private suspend fun apiGet(url: String): JSONObject {
        val body = try {
            client.newCall(GET(url, apiHeaders())).awaitSuccessRetry()
                .use { it.body.string() }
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
        // 140 genre teratas (jumlah komik) dari GET
        // tsuki.kaguya.re/api/v1/genres, 27 Dec 2026. Nilai = slug.
        private val GENRES = listOf(
            "Fantasy" to "fantasy", "Romance" to "romance", "Drama" to "drama", "Action" to "action",
            "Comedy" to "comedy", "Shounen" to "shounen", "Adventure" to "adventure", "Seinen" to "seinen",
            "Harem" to "harem", "Adaptation" to "adaptation", "Big Breast" to "big-breast", "Slice of Life" to "slice-of-life",
            "School Life" to "school-life", "Full Color" to "full-color", "Adult" to "adult", "Suggestive" to "suggestive",
            "Blowjob" to "blowjob", "Nakadashi" to "nakadashi", "Supernatural" to "supernatural", "Magic" to "magic",
            "Isekai" to "isekai", "Sole Male" to "sole-male", "Sole Female" to "sole-female", "Josei" to "josei",
            "Reincarnation" to "reincarnation", "Ahegao" to "ahegao", "Smut" to "smut", "Martial Arts" to "martial-arts",
            "Monsters" to "monsters", "Story Arc" to "story-arc", "X-Ray" to "x-ray", "Big Penis" to "big-penis",
            "Fingering" to "fingering", "Shoujo" to "shoujo", "MILF" to "milf", "Group" to "group",
            "Mature" to "mature", "Psychological" to "psychological", "Erotica" to "erotica", "Original" to "original",
            "Mystery" to "mystery", "Stocking" to "stocking", "Demons" to "demons", "Paizuri" to "paizuri",
            "Monster Girls" to "monster-girls", "Cunnilingus" to "cunnilingus", "Big Ass" to "big-ass", "Multi-work Series" to "multi-work-series",
            "Cheating" to "cheating", "School Uniform" to "school-uniform", "Male Protagonist" to "male-protagonist", "Historical" to "historical",
            "Gyaru" to "gyaru", "Tragedy" to "tragedy", "Glasses" to "glasses", "Handjob" to "handjob",
            "Webtoon/Webcomic" to "webtoonwebcomic", "Anal" to "anal", "Rape" to "rape", "Hairy" to "hairy",
            "Sexual Violence" to "sexual-violence", "Gore" to "gore", "Masturbation" to "masturbation", "Web Comic" to "web-comic",
            "Ecchi" to "ecchi", "Femdom" to "femdom", "Netorare" to "netorare", "Shota" to "shota",
            "Loli" to "loli", "Sci-Fi" to "sci-fi", "Defloration" to "defloration", "Huge Breast" to "huge-breast",
            "Incest" to "incest", "Condom" to "condom", "Sex toys" to "sex-toys", "Survival" to "survival",
            "Unusual Pupils" to "unusual-pupils", "Dark Skin" to "dark-skin", "Webtoon" to "webtoon", "Horror" to "horror",
            "Sweating" to "sweating", "Uncensored" to "uncensored", "Virginity" to "virginity", "Long Strip" to "long-strip",
            "Collar" to "collar", "Based on a Novel" to "based-on-a-novel", "Blackmail" to "blackmail", "Impregnation" to "impregnation",
            "Game Elements" to "game-elements", "DILF" to "dilf", "Doujin" to "doujin", "Lingerie" to "lingerie",
            "Bondage" to "bondage", "Double Penetration" to "double-penetration", "Muscle" to "muscle", "Exhibitionism" to "exhibitionism",
            "Filming" to "filming", "Oneshot" to "oneshot", "Swimsuit" to "swimsuit", "Twintails" to "twintails",
            "Video Games" to "video-games", "Military" to "military", "Teacher" to "teacher", "Bikini" to "bikini",
            "Girls' Love" to "girls-love", "Kemomimi" to "kemomimi", "Mind Break" to "mind-break", "Animals" to "animals",
            "Award Winning" to "award-winning", "Cooking" to "cooking", "European Ambience" to "european-ambience", "Office Workers" to "office-workers",
            "Murim" to "murim", "Pantyhose" to "pantyhose", "Cultivation" to "cultivation", "Delinquents" to "delinquents",
            "Thriller" to "thriller", "Lactation" to "lactation", "Arrogant Character/s" to "arrogant-characters", "Business Suit" to "business-suit",
            "Nobility/Aristocracy" to "nobilityaristocracy", "Level System" to "level-system", "Mother" to "mother", "Prostitution" to "prostitution",
            "Sister" to "sister", "Big Breasts" to "big-breasts", "Humiliation" to "humiliation", "Martial Artist/s" to "martial-artists",
            "Revenge" to "revenge", "Crossdressing" to "crossdressing", "Horns" to "horns", "Strong Male Lead" to "strong-male-lead",
            "Time Travel" to "time-travel", "Villainess" to "villainess", "Blindfold" to "blindfold", "System" to "system",
            "Regression" to "regression", "Sports" to "sports", "Betrayal" to "betrayal", "Drunk" to "drunk",
        )
    }
}
