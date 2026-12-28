package eu.kanade.tachiyomi.extension.id.kumopoitr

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
import okhttp3.OkHttpClient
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
 * KumoPoi (beta.kumopoi.com, beda dari KumaPoi kumapoi.cc): situs Next.js,
 * daftar komik dirender JS di browser sehingga HTML /comics tidak memuat
 * kartu komik sama sekali (bug 27 Dec 2026: "Tidak ada komik ditemukan"
 * di HP padahal web jalan). Parser lama menebak rute SSR /comics + /comic/
 * dan selalu kosong. Jalur asli situs (ditelusuri dari bundle JS + dites
 * live lewat IP residential 27 Dec 2026; dari VM kena WAF Cloudflare
 * "Attention Required" 403, di HP user lolos):
 *  - Daftar: GET api.kumopoi.com/api/v1/comics?sort&page&limit=24
 *    [&search&type&status&genre=slug,slug&excludeGenre=slug]
 *    -> {data:{data:[{slug,title,cover,type,status,genres,...}],
 *       meta:{total,page,limit,totalPages}}} (6201 komik saat dites)
 *  - Detail: GET /api/v1/comics/{slug} -> {data:{...,chapters:[...]}}
 *  - Chapter: GET /api/v1/comics/{slug}/chapters?limit=1300
 *  - Reader: GET beta.kumopoi.com/api/reader/challenge
 *    -> {data:{challenge,salt,difficulty}}, selesaikan proof-of-work
 *    SHA-256("{salt}:{nonce base36}") berawalan "0" x difficulty, lalu
 *    POST /api/reader/manifest {chapterId,challenge,powNonce}
 *    -> {data:{locked,pages:[{id,order,mode,token}]}}; gambar di
 *    /api/reader/media?token=..&mode=.. dan WAJIB header Sec-Fetch
 *    image/no-cors/same-origin (tanpa itu 403), sedangkan challenge/
 *    manifest wajib Sec-Fetch empty/cors/same-origin (tanpa itu 403
 *    "Forbidden"). Tanpa challenge valid manifest mengembalikan
 *    halaman dummy "dummy_*" (honeypot) — ditolak di sini.
 *  - Sejak 29 Des 2026 challenge/manifest juga 403 "Forbidden" bila
 *    Referer bukan halaman komik/bab (/comic/<slug>...): Referer
 *    root situs atau /comics ditolak, URL bab diterima (terbukti
 *    live: root 403, bab 200 + manifest 25 halaman). Karena itu
 *    challenge/manifest memakai Referer URL bab, dan gambar media
 *    (dimuat host dengan header sumber) Referer-nya ditulis ulang
 *    interceptor ke URL bab terakhir.
 *  - Cover relatif di host gambar kumo.gorae.my.id.
 * versionId = 2. Own extension + site logo icon.
 */
class KumoPoi : HttpSource() {
    init { HostLock.verify() }

    override val name = "KumoPoi"
    override val baseUrl = "https://beta.kumopoi.com"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    private val apiUrl = "https://api.kumopoi.com/api/v1"
    private val imageUrl = "https://kumo.gorae.my.id"

    // Header bawaan dipakai juga image loader host untuk cover + halaman
    // reader; media reader menolak (403) tanpa trio Sec-Fetch image ini.
    // Panggilan challenge/manifest menimpanya dengan empty/cors.
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set(
            "User-Agent",
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
        )
        .set("Referer", "$baseUrl/")
        .set("Origin", baseUrl)
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")
        .set("Sec-Fetch-Dest", "image")
        .set("Sec-Fetch-Mode", "no-cors")
        .set("Sec-Fetch-Site", "same-origin")

    // Referer bab terakhir untuk gambar media (lihat catatan kelas).
    @Volatile
    private var lastReaderReferer: String = "$baseUrl/"

    override val client: OkHttpClient by lazy {
        super.client.newBuilder()
            .addInterceptor { chain ->
                val request = chain.request()
                if (request.url.encodedPath == "/api/reader/media") {
                    chain.proceed(
                        request.newBuilder()
                            .header("Referer", lastReaderReferer)
                            .build(),
                    )
                } else {
                    chain.proceed(request)
                }
            }
            .build()
    }

    private fun apiHeaders(referer: String = "$baseUrl/"): Headers =
        headers.newBuilder()
            .set("Referer", referer)
            .set("Accept", "application/json")
            .set("Sec-Fetch-Dest", "empty")
            .set("Sec-Fetch-Mode", "cors")
            .set("Sec-Fetch-Site", "same-origin")
            .build()

    // ------------------------------------------------------------------
    // Filters: urutan/tipe/status + genre tri-state (include dan exclude
    // sama-sama server-side, nilai slug dari /api/v1/genres situs).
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
            genre = genreChips(
                listOf(item.optText("type").orEmpty()) + genreNames(item),
            )
            status = parseStatus(item.optText("status").orEmpty())
        }
    }

    private fun genreNames(item: JSONObject): List<String> {
        val array = item.optJSONArray("genres") ?: return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val name = array.optJSONObject(i)?.optText("name").orEmpty()
                .ifBlank { array.optText(i).orEmpty() }
            name.ifBlank { null }
        }
    }

    /**
     * Genre chips kegabung seperti Kombatch (screenshot user 29 Des
     * 2026): app memecah chip genre pada ", ", jadi nama genre yang
     * sendiri tergabung koma tanpa spasi ("Adult,Big Breast") tampil
     * satu chip. Pecah tiap nama pada ",", trim, buang kosong dan
     * placeholder "N/A", dedupe, gabung ulang eksplisit dengan ", ".
     */
    private fun genreChips(raw: List<String>): String? = raw
        .flatMap { it.split(",") }
        .map { it.trim() }
        .filter { it.isNotBlank() && !it.equals("N/A", ignoreCase = true) }
        .distinctBy { it.lowercase(Locale.ROOT) }
        .joinToString(", ")
        .ifBlank { null }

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
                genre = genreChips(
                    listOf(
                        data.optText("type").orEmpty(),
                        if (data.optInt("year") > 0) data.optInt("year").toString() else "",
                    ) + genreNames(data),
                )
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
        // Gerbang Referer 29 Des 2026: challenge/manifest/media hanya
        // menerima Referer halaman komik/bab, bukan root situs.
        lastReaderReferer = getChapterUrl(chapter)
        val challengeData = apiGet(
            "$baseUrl/api/reader/challenge",
            apiHeaders(getChapterUrl(chapter)),
        ).optJSONObject("data")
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
                POST(
                    "$baseUrl/api/reader/manifest",
                    apiHeaders(getChapterUrl(chapter)),
                    body,
                ),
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

    private suspend fun apiGet(
        url: String,
        requestHeaders: Headers = apiHeaders(),
    ): JSONObject {
        val body = try {
            client.newCall(GET(url, requestHeaders)).awaitSuccessRetry()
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
        // 209 genre dari GET /api/v1/genres (27 Dec 2026), urut jumlah
        // komik terbanyak. Nilai filter = slug.
        private val GENRES = listOf(
            "Adult" to "adult", "Big Breast" to "big-breast", "Nakadashi" to "nakadashi", "Blowjob" to "blowjob",
            "Sole Female" to "sole-female", "Sole Male" to "sole-male", "Original" to "original", "MILF" to "milf",
            "Ahegao" to "ahegao", "X-Ray" to "x-ray", "Doujin" to "doujin", "Stocking" to "stocking",
            "Full Color" to "full-color", "Group" to "group", "Cheating" to "cheating", "Paizuri" to "paizuri",
            "School Uniform" to "school-uniform", "Big Ass" to "big-ass", "Story Arc" to "story-arc", "Big Penis" to "big-penis",
            "Glasses" to "glasses", "Hairy" to "hairy", "Anal" to "anal", "Netorare" to "netorare",
            "Uncensored" to "uncensored", "Incest" to "incest", "Fingering" to "fingering", "Harem" to "harem",
            "Cunnilingus" to "cunnilingus", "Defloration" to "defloration", "Impregnation" to "impregnation", "Rape" to "rape",
            "Sweating" to "sweating", "Seinen" to "seinen", "Femdom" to "femdom", "Dark Skin" to "dark-skin",
            "Drama" to "drama", "Shota" to "shota", "Huge Breast" to "huge-breast", "Condom" to "condom",
            "Masturbation" to "masturbation", "Handjob" to "handjob", "Lingerie" to "lingerie", "Sex toys" to "sex-toys",
            "Virginity" to "virginity", "Romance" to "romance", "DILF" to "dilf", "Multi-work Series" to "multi-work-series",
            "Swimsuit" to "swimsuit", "Twintails" to "twintails", "Unusual Pupils" to "unusual-pupils", "Bondage" to "bondage",
            "Double Penetration" to "double-penetration", "Mother" to "mother", "Exhibitionism" to "exhibitionism", "Loli" to "loli",
            "Collar" to "collar", "Pantyhose" to "pantyhose", "Blackmail" to "blackmail", "Teacher" to "teacher",
            "Bikini" to "bikini", "Mind Break" to "mind-break", "Sister" to "sister", "Gyaru" to "gyaru",
            "Filming" to "filming", "Lactation" to "lactation", "Threesome" to "threesome", "Pregnant" to "pregnant",
            "Kemomimi" to "kemomimi", "Muscle" to "muscle", "Smut" to "smut", "Prostitution" to "prostitution",
            "Small Breast" to "small-breast", "Mature" to "mature", "Inseki" to "inseki", "Ponytail" to "ponytail",
            "Big Areolae" to "big-areolae", "Mind Control" to "mind-control", "Business Suit" to "business-suit", "Garter Belt" to "garter-belt",
            "Footjob" to "footjob", "Kissing" to "kissing", "Beauty Mark" to "beauty-mark", "Squirting" to "squirting",
            "Drugs" to "drugs", "Tankoubon" to "tankoubon", "Maid" to "maid", "Horns" to "horns",
            "Rimjob" to "rimjob", "Vanilla" to "vanilla", "Inverted Nipples" to "inverted-nipples", "Kimono" to "kimono",
            "Sleeping" to "sleeping", "Bald" to "bald", "Comedy" to "comedy", "Blindfold" to "blindfold",
            "Drunk" to "drunk", "Oyakodon" to "oyakodon", "Demon Girl" to "demon-girl", "Humiliation" to "humiliation",
            "Fantasy" to "fantasy", "Apron" to "apron", "Censored" to "censored", "Tomboy" to "tomboy",
            "Yuri" to "yuri", "Elf" to "elf", "Tanlines" to "tanlines", "School Life" to "school-life",
            "Deepthroat" to "deepthroat", "Old Man" to "old-man", "Aunt" to "aunt", "Widow" to "widow",
            "Josei" to "josei", "Daughter" to "daughter", "Monster Girl" to "monster-girl", "Yandere" to "yandere",
            "Monster" to "monster", "Leotard" to "leotard", "Bisexual" to "bisexual", "Futanari" to "futanari",
            "Gender Bender" to "gender-bender", "Nurse" to "nurse", "Supernatural" to "supernatural", "Bukkake" to "bukkake",
            "Sumata" to "sumata", "Bloomers" to "bloomers", "Crossdressing" to "crossdressing", "Emotionless Sex" to "emotionless-sex",
            "Tentacles" to "tentacles", "Tomgirl" to "tomgirl", "Twins" to "twins", "Ecchi" to "ecchi",
            "Cosplay" to "cosplay", "Females Only" to "females-only", "Ghost" to "ghost", "Cowgirl" to "cowgirl",
            "Gloves" to "gloves", "Cousin" to "cousin", "Bike Shorts" to "bike-shorts", "Inflation" to "inflation",
            "Bunny Girl" to "bunny-girl", "Slice of Life" to "slice-of-life", "BDSM" to "bdsm", "Bodysuit" to "bodysuit",
            "Yaoi" to "yaoi", "Bestiality" to "bestiality", "Hidden Sex" to "hidden-sex", "Lolipai" to "lolipai",
            "Action" to "action", "Males Only" to "males-only", "Miko" to "miko", "Snuff" to "snuff",
            "Dick Growth" to "dick-growth", "Netorase" to "netorase", "Niece" to "niece", "Piercing" to "piercing",
            "Big Nipples" to "big-nipples", "Birth" to "birth", "Netori" to "netori", "Guro" to "guro",
            "Historical" to "historical", "Nipple Fuck" to "nipple-fuck", "Tsundere" to "tsundere", "Digital" to "digital",
            "Possession" to "possession", "Body Swap" to "body-swap", "Tail" to "tail", "Eyepatch" to "eyepatch",
            "Adventure" to "adventure", "Scat" to "scat", "Sports" to "sports", "Torture" to "torture",
            "Amputee" to "amputee", "Busty" to "busty", "Furry" to "furry", "Slime" to "slime",
            "Demon" to "demon", "Tall girl" to "tall-girl", "Voyeurism" to "voyeurism", "Artist CG" to "artist-cg",
            "Psychological" to "psychological", "Swinging" to "swinging", "Ugly Bastard" to "ugly-bastard", "Mystery" to "mystery",
            "Age Regression" to "age-regression", "Insect" to "insect", "Invisible" to "invisible", "Kuudere" to "kuudere",
            "Necrophilia" to "necrophilia", "Martial Arts" to "martial-arts", "Nipples" to "nipples", "Osananajimi" to "osananajimi",
            "Shemale" to "shemale", "Small Penis" to "small-penis", "Horror" to "horror", "Sci-Fi" to "sci-fi",
            "Tragedy" to "tragedy", "Mating Press" to "mating-press", "Shounen" to "shounen", "All The Way Through" to "all-the-way-through",
            "Bride" to "bride", "Age Progression" to "age-progression", "Booty" to "booty", "No Penetration" to "no-penetration",
            "Biting" to "biting", "Minigirl" to "minigirl", "Miniguy" to "miniguy", "Monsters" to "monsters",
            "Regression" to "regression",
        )
    }
}
