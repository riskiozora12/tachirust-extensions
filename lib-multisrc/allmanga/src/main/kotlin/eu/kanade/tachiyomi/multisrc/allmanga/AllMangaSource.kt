package eu.kanade.tachiyomi.multisrc.allmanga

import android.util.Base64
import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.multisrc.hostlock.optText
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.IOException
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AllManga (https://mkissa.to) dedicated parser, 29 Dec 2026.
 *
 * User screenshot 29 Dec 2026 05:41 WITA: Terbaru empty, the generic
 * engine probed Madara/MangaThemesia listing URLs on a JS site.
 * Adapted from the upstream Keiyoushi AllManga parser
 * (src/en/allanime, Apache-2.0): GraphQL at api.mkissa.net/api with
 * header x-build-id, Popular = queryPopular, Latest/search = mangas
 * edges, detail = manga + episodeInfos, reader = chapterPages whose
 * response is AES-GCM encrypted ("tobeparsed") and whose request must
 * carry a signed extensions.aaReq (lane k9). Verified live 29 Dec
 * 2026 from the VM: Popular/Latest/detail 200 with cards/chapters,
 * signed chapterPages decrypted to 37 page URLs, cover 200.
 * NEED_CAPTCHA (Turnstile) is NOT automated: honest WebView error.
 * No desktop UA override, so WebView clearance stays valid.
 * versionId = 2, host-locked, own icon.
 */
abstract class AllMangaSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "AllManga"
    override val lang = "en"
    override val baseUrl = "https://mkissa.to"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Origin", baseUrl)
        .set("x-build-id", BUILD_ID)

    override suspend fun getPopularManga(page: Int): MangasPage {
        val variables = JSONObject()
            .put("type", "manga")
            .put("size", LIMIT)
            .put("dateRange", 0)
            .put("page", page)
            .put("allowAdult", false)
            .put("allowUnknown", false)
        val data = graphQL(POPULAR_QUERY, variables)
        val recs = data.optJSONObject("queryPopular")
            ?.optJSONArray("recommendations") ?: JSONArray()
        val mangas = (0 until recs.length()).mapNotNull { i ->
            recs.optJSONObject(i)?.optJSONObject("anyCard")?.toSManga()
        }
        return pageOf(mangas, page)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        search(page, "")

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage = search(page, query, filters, emptyIsError = false)

    // Genre checklist multi-select (user order 31 Dec 2026): TriState
    // include/exclude, API genres/excludeGenres arrays proven live
    // (Action+Romance differs from Action alone, exclude removes).
    // 71 genres are the site's own list. Sort/country/year/adult are
    // the site's SearchInput fields, each proven to change results;
    // types/excludeTypes are ignored by the API, so not offered.
    private class GenreCheck(name: String) : Filter.TriState(name)

    private class GenreGroup : Filter.Group<GenreCheck>(
        "Genre",
        listOf(
            "Drama", "Fantasy", "Romance", "Comedy",
            "Action", "Manhwa", "Shounen", "Adventure",
            "Slice of Life", "Seinen", "Supernatural", "Josei",
            "Webtoons", "Magic", "Shoujo", "Isekai",
            "Historical", "Adult", "Harem", "Ecchi",
            "Reincarnation", "Mystery", "Psychological", "Martial Arts",
            "Manhua", "Mature", "Sci-Fi", "Demons",
            "Horror", "School", "Thriller", "Tragedy",
            "Monster Girls", "Smut", "Yuri", "Girls' Love",
            "Sports", "Military", "Super Power", "Wuxia",
            "Cooking", "Shoujo Ai", "Shounen Ai", "Gender Bender",
            "Boys' Love", "Crime", "Mecha", "Loli",
            "Crossdressing", "Gyaru", "Superhero", "Zombies",
            "Medical", "Music", "Shota", "Police",
            "Game", "Magical Girls", "Reverse Harem", "Youkai",
            "Kids", "Philosophical", "Samurai", "Parody",
            "Vampire", "Doujinshi", "Space", "One Shot",
            "Post Apocalyptic", "Cars", "4 Koma",
        ).map { GenreCheck(it) },
    )

    private class SortFilter : Filter.Select<String>(
        "Sort",
        arrayOf(
            "Latest Update", "Top", "Popular", "Trending", "Recent",
            "Release Year", "Name A-Z", "Name Z-A",
        ),
    ) {
        val value: String? get() = arrayOf(
            null, "Top", "Popular", "Trending", "Recent",
            "Release_Year", "Name_ASC", "Name_DESC",
        )[state]
    }

    private class CountryFilter : Filter.Select<String>(
        "Country Origin",
        arrayOf("All", "Japan", "China", "Korea", "Other"),
    ) {
        val value: String get() =
            arrayOf("ALL", "JP", "CN", "KR", "OTHER")[state]
    }

    private class YearFilter : Filter.Select<String>(
        "Year",
        arrayOf("All") + (2026 downTo 1990).map { it.toString() },
    ) {
        val value: Int? get() = if (state == 0) null else 2027 - state
    }

    private class AdultFilter : Filter.CheckBox("Allow Adult", false)

    override fun getFilterList(): FilterList = FilterList(
        GenreGroup(),
        SortFilter(),
        CountryFilter(),
        YearFilter(),
        AdultFilter(),
    )

    private suspend fun search(
        page: Int,
        query: String,
        filters: FilterList = FilterList(),
        emptyIsError: Boolean = true,
    ): MangasPage {
        val genreGroup = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()
        val includeGenres = genreGroup?.state
            ?.filter { it.isIncluded() }?.map { it.name }.orEmpty()
        val excludeGenres = genreGroup?.state
            ?.filter { it.isExcluded() }?.map { it.name }.orEmpty()
        val sortBy = filters.filterIsInstance<SortFilter>()
            .firstOrNull()?.value
        val country = filters.filterIsInstance<CountryFilter>()
            .firstOrNull()?.value ?: "ALL"
        val year = filters.filterIsInstance<YearFilter>()
            .firstOrNull()?.value
        val allowAdult = filters.filterIsInstance<AdultFilter>()
            .firstOrNull()?.state ?: false
        val cleaned = query.replace(UNSEARCHABLE, " ").trim()
        val search = JSONObject()
            .put("query", cleaned.ifEmpty { JSONObject.NULL })
            .put("sortBy", sortBy ?: JSONObject.NULL)
            .put(
                "genres",
                if (includeGenres.isEmpty()) JSONObject.NULL
                else org.json.JSONArray(includeGenres),
            )
            .put(
                "excludeGenres",
                if (excludeGenres.isEmpty()) JSONObject.NULL
                else org.json.JSONArray(excludeGenres),
            )
            .put("isManga", true)
            .put("allowAdult", allowAdult)
            .put("year", year ?: JSONObject.NULL)
            .put("allowUnknown", false)
        val variables = JSONObject()
            .put("search", search)
            .put("size", LIMIT)
            .put("page", page)
            .put("translationType", "sub")
            .put("countryOrigin", country)
        val data = graphQL(SEARCH_QUERY, variables)
        val edges = data.optJSONObject("mangas")
            ?.optJSONArray("edges") ?: JSONArray()
        val mangas = (0 until edges.length()).mapNotNull { i ->
            edges.optJSONObject(i)?.toSManga()
        }
        return pageOf(mangas, page, emptyIsError)
    }

    private fun pageOf(
        mangas: List<SManga>,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        if (mangas.isEmpty()) {
            if (page == 1 && emptyIsError) {
                throw IOException(
                    "Tidak ada hasil / no results — $name",
                )
            }
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas.distinctBy { it.url }, mangas.size >= LIMIT)
    }

    private fun JSONObject.toSManga(): SManga? {
        val id = optText("_id") ?: return null
        val title = optText("englishName") ?: optText("name") ?: return null
        return SManga.create().also { manga ->
            manga.title = title
            manga.url = "/manga/$id"
            manga.thumbnail_url = optText("thumbnail")?.toThumbnailUrl()
        }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) {
            return SMangaUpdate(manga, chapters)
        }
        val mangaId = manga.url.substringAfter("/manga/")
            .substringBefore('/').substringBefore('?')
        val variables = JSONObject()
            .put("id", mangaId)
            .put("showId", "manga@$mangaId")
            .put(
                "search",
                JSONObject()
                    .put("fromSearch", true)
                    .put("allowAdult", true),
            )
        val data = graphQL(UPDATE_QUERY, variables)
        val item = data.optJSONObject("manga")
            ?: throw IOException(
                "Manga tidak ditemukan / manga not found — ${manga.url}",
            )
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = item.optText("englishName")
                    ?: item.optText("name") ?: manga.title
                created.thumbnail_url =
                    item.optText("thumbnail")?.toThumbnailUrl()
                        ?: manga.thumbnail_url
                created.author = item.optJSONArray("authors")
                    ?.textList()?.joinToString()
                    ?.takeIf { it.isNotBlank() }
                created.description = item.optText("description")?.let {
                    Jsoup.parseBodyFragment(it).body().text()
                }?.takeIf { it.isNotBlank() }
                val genres = (item.optJSONArray("genres")?.textList()
                    .orEmpty() + item.optJSONArray("tags")?.textList()
                    .orEmpty().map { it.tagName() }).distinct()
                created.genre = genres.joinToString()
                    .takeIf { it.isNotBlank() }
                created.status = when (item.optText("status")) {
                    "Releasing" -> SManga.ONGOING
                    "Finished" -> SManga.COMPLETED
                    "Cancelled" -> SManga.CANCELLED
                    else -> SManga.UNKNOWN
                }
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val infos = data.optJSONArray("episodeInfos") ?: JSONArray()
            val byNum = mutableMapOf<String, JSONObject>()
            for (i in 0 until infos.length()) {
                val info = infos.optJSONObject(i) ?: continue
                val num = info.optText("episodeIdNum")
                    ?: info.optDouble("episodeIdNum").takeIf {
                        !it.isNaN()
                    }?.let { formatNum(it) } ?: continue
                byNum[num] = info
            }
            val available = item.optJSONObject("availableChaptersDetail")
                ?.optJSONArray("sub")?.textList().orEmpty()
            available.distinctBy { it.toFloatOrNull() ?: it }.map { num ->
                val info = byNum[num]
                val note = info?.optText("notes")
                SChapter.create().also { chapter ->
                    chapter.url = "/manga/$mangaId/chapter-$num-sub"
                    chapter.name = if (note.isNullOrBlank() ||
                        note.substringAfterLast(' ').toDoubleOrNull() ==
                        num.toDoubleOrNull()
                    ) {
                        "Chapter $num"
                    } else {
                        "Chapter $num: $note"
                    }
                    chapter.chapter_number = num.toFloatOrNull() ?: -1f
                    chapter.date_upload = parseDate(
                        info?.optJSONObject("uploadDates")?.optText("sub"),
                    )
                }
            }.sortedByDescending {
                if (it.chapter_number < 0f) Float.NEGATIVE_INFINITY
                else it.chapter_number
            }
        } else {
            chapters
        }
        // Gelombang 2: urutan chapter terbaru-dulu dipastikan,
        // tidak ikut urutan API/situs yang bisa ascending.
        return SMangaUpdate(
            details,
            chapterList.sortedWith(
                compareByDescending<SChapter> { it.chapter_number }
                    .thenByDescending { it.date_upload },
            ),
        )
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        // /manga/<id>/chapter-<num>-sub
        val parts = chapter.url.trim('/').split('/')
        val mangaId = parts.getOrNull(1)
            ?: throw IOException("Bab tidak valid / invalid chapter")
        val chapterString = parts.getOrNull(2)
            ?.removeSurrounding("chapter-", "-sub")
            ?: throw IOException("Bab tidak valid / invalid chapter")
        val variables = JSONObject()
            .put("mangaId", mangaId)
            .put("translationType", "sub")
            .put("chapterString", chapterString)
            .put("limit", 10)
            .put("offset", 0)
        val extensions = JSONObject()
            .put("k", LANE)
            .put("aaReq", signQuery(PAGES_QUERY))
            .put("captcha", JSONObject.NULL)
        val data = graphQL(PAGES_QUERY, variables, extensions)
        val payload = data.optText("tobeparsed")
            ?: throw IOException(
                "Tidak ada halaman / no pages — ${chapter.url}",
            )
        val decrypted = JSONObject(decryptData(payload))
        val edges = decrypted.optJSONObject("chapterPages")
            ?.optJSONArray("edges") ?: JSONArray()
        var images = emptyList<String>()
        for (i in 0 until edges.length()) {
            val edge = edges.optJSONObject(i) ?: continue
            val urls = edge.optJSONArray("pictureUrls") ?: continue
            if (urls.length() == 0) continue
            val head = edge.optText("pictureUrlHead").orEmpty()
            images = (0 until urls.length()).mapNotNull { j ->
                val url = urls.optJSONObject(j)?.optText("url")
                    ?: return@mapNotNull null
                if (url.startsWith("http")) url else head + url
            }
            if (images.isNotEmpty()) break
        }
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — ${chapter.url}",
            )
        }
        return images.distinct().mapIndexed { index, imageUrl ->
            Page(index, baseUrl + chapter.url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String =
        "$baseUrl${manga.url}?fromSearch=1"

    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private suspend fun graphQL(
        query: String,
        variables: JSONObject,
        extensions: JSONObject? = null,
    ): JSONObject {
        val body = JSONObject()
            .put("query", query)
            .put("variables", variables)
        if (extensions != null) body.put("extensions", extensions)
        val request = Request.Builder()
            .url(API_URL)
            .headers(headers)
            .post(body.toString().toRequestBody(JSON_MEDIA))
            .build()
        val text = try {
            client.newCall(request).awaitSuccessRetry()
                .use { it.body.string() }
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message}", e)
        }
        val json = try {
            JSONObject(text)
        } catch (e: Exception) {
            throw IOException("Respons tidak valid / invalid response", e)
        }
        val errors = json.optJSONArray("errors")
        if (errors != null && errors.length() > 0) {
            val message = errors.optJSONObject(0)?.optText("message")
                ?: "GraphQL error"
            if (message == "NEED_CAPTCHA") {
                throw IOException(
                    "Situs minta verifikasi Turnstile. Buka dalam " +
                        "WebView, selesaikan verifikasi, lalu coba lagi. " +
                        "/ Site needs Turnstile verification: open in " +
                        "WebView, solve it, then retry.",
                )
            }
            throw IOException(message)
        }
        return json.optJSONObject("data")
            ?: throw IOException("Respons kosong / empty response")
    }

    private fun signQuery(query: String): String {
        val timestamp = System.currentTimeMillis() / TIMESTAMP_STEP *
            TIMESTAMP_STEP
        val queryHash = sha256(query.toByteArray()).toHex()
        val iv = sha256(
            "$EPOCH:$BUILD_ID:$queryHash:$timestamp:$LANE".toByteArray(),
        ).copyOf(IV_SIZE)
        val signature = JSONObject()
            .put("v", VERSION)
            .put("ts", timestamp)
            .put("epoch", EPOCH)
            .put("buildId", BUILD_ID)
            .put("qh", queryHash)
            .put("k", LANE)
            .toString()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(LANE_KEY, "AES"),
            GCMParameterSpec(128, iv),
        )
        val encrypted = cipher.doFinal(signature.toByteArray())
        return Base64.encodeToString(
            byteArrayOf(VERSION.toByte()) + iv + encrypted,
            Base64.NO_WRAP,
        )
    }

    private fun decryptData(payload: String): String {
        val bytes = Base64.decode(payload, Base64.DEFAULT)
        val iv = bytes.copyOfRange(1, 1 + IV_SIZE)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(LANE_KEY, "AES"),
            GCMParameterSpec(128, iv),
        )
        return String(
            cipher.doFinal(bytes.copyOfRange(1 + IV_SIZE, bytes.size)),
        )
    }

    private fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun ByteArray.toHex(): String =
        joinToString("") { "%02x".format(it) }

    private fun JSONArray.textList(): List<String> =
        (0 until length()).mapNotNull { optText(it) }

    private fun String.toThumbnailUrl(): String =
        if (startsWith("http")) this else "$IMAGE_PROXY/$THUMBNAIL_HOST/$this?w=250"

    // theme:male_protagonist -> Male Protagonist
    private fun String.tagName(): String = if (':' in this) {
        substringAfter(':').split('_').joinToString(" ") { word ->
            word.replaceFirstChar { it.uppercase() }
        }
    } else {
        this
    }

    private fun formatNum(value: Double): String =
        if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()

    private fun parseDate(value: String?): Long {
        if (value.isNullOrBlank()) return 0L
        val format = SimpleDateFormat(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            Locale.US,
        ).apply { timeZone = TimeZone.getTimeZone("UTC") }
        return try {
            format.parse(value)?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    companion object {
        private const val API_URL = "https://api.mkissa.net/api"
        private const val BUILD_ID = "194"
        private const val LANE = "k9"
        private const val VERSION = 1
        private const val EPOCH = 5
        private const val IV_SIZE = 12
        private const val LIMIT = 20
        private const val TIMESTAMP_STEP = 5 * 60 * 1000L
        private const val IMAGE_PROXY = "https://wp.youtube-anime.com"
        private const val THUMBNAIL_HOST = "aln.youtube-anime.com"
        private val JSON_MEDIA = "application/json".toMediaType()
        private val UNSEARCHABLE = Regex("""(?:['’]s\b|['’"&\s])+""")
        private val LANE_KEY = (
            "e755eae02e4e77f7226874be353d3ff0a177d646" +
                "bb3a201258fb787dd514b64e"
            ).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}

private const val POPULAR_QUERY = """
    query (
        ${'$'}type: VaildPopularTypeEnumType!
        ${'$'}size: Int!
        ${'$'}page: Int
        ${'$'}dateRange: Int
        ${'$'}allowAdult: Boolean
        ${'$'}allowUnknown: Boolean
    ) {
        queryPopular(
            type: ${'$'}type
            size: ${'$'}size
            dateRange: ${'$'}dateRange
            page: ${'$'}page
            allowAdult: ${'$'}allowAdult
            allowUnknown: ${'$'}allowUnknown
        ) {
            recommendations {
                anyCard {
                    _id
                    name
                    thumbnail
                    englishName
                }
            }
        }
    }
"""

private const val SEARCH_QUERY = """
    query (
        ${'$'}search: SearchInput
        ${'$'}size: Int
        ${'$'}page: Int
        ${'$'}translationType: VaildTranslationTypeMangaEnumType
        ${'$'}countryOrigin: VaildCountryOriginEnumType
    ) {
        mangas(
            search: ${'$'}search
            limit: ${'$'}size
            page: ${'$'}page
            translationType: ${'$'}translationType
            countryOrigin: ${'$'}countryOrigin
        ) {
            edges {
                _id
                name
                thumbnail
                englishName
            }
        }
    }
"""

private const val UPDATE_QUERY = """
    query (${'$'}id: String!, ${'$'}showId: String!, ${'$'}search: SearchInput) {
        manga(_id: ${'$'}id, search: ${'$'}search) {
            _id
            name
            englishName
            thumbnail
            description
            authors
            genres
            tags
            status
            availableChaptersDetail
        }
        episodeInfos(
            showId: ${'$'}showId
            episodeNumStart: 0
            episodeNumEnd: 9999
        ) {
            episodeIdNum
            notes
            uploadDates
        }
    }
"""

private const val PAGES_QUERY = """
    query (
        ${'$'}mangaId: String!
        ${'$'}translationType: VaildTranslationTypeMangaEnumType!
        ${'$'}chapterString: String!
        ${'$'}limit: Int!
        ${'$'}offset: Int
    ) {
        chapterPages(
            mangaId: ${'$'}mangaId
            translationType: ${'$'}translationType
            chapterString: ${'$'}chapterString
            limit: ${'$'}limit
            offset: ${'$'}offset
        ) {
            edges {
                pictureUrls
                pictureUrlHead
            }
            manga {
                _id
                countryOfOrigin
            }
        }
    }
"""
