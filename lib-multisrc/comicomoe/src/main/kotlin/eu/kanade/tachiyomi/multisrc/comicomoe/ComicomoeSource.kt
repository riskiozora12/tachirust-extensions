package eu.kanade.tachiyomi.multisrc.comicomoe

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import android.util.Base64
import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.multisrc.hostlock.optText
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Headers
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Comico.moe dedicated parser, 29 Dec 2026.
 *
 * User screenshot: Latest empty, generic engine probing
 * Madara/MangaThemesia routes and ending at /series/?page=1 404.
 * comico.moe is a Nuxt site with its own JSON API; logic adapted
 * from the upstream Keiyoushi Comicomoe parser (Apache-2.0,
 * src/all/comicomoe) and verified live 29 Dec 2026:
 *  - Popular/search: /api/manga?source=all&sort=popular / q=<query>
 *    (23 cards, total 153302; search "solo leveling" 21 results).
 *  - Latest: /api/stats/titles?sort=latest&language=<lang>
 *    (12 cards for en).
 *  - Detail: /api/manga/<id>; chapters merged from every readable
 *    provider in /api/manga/<id>/sources, each paged through
 *    /api/manga/<id>/chapters?source=&language= (Uzaki-chan:
 *    MangaDex provider alone 189 en chapters).
 *  - Reader: /api/reader/access/<chapterId> token, then POST
 *    /api/reader/chapters/<chapterId>/open?d=<token> with
 *    {"proxyMethod":"all"} (readerSourceId must be omitted, not
 *    null -- the API rejects null). Sessions expire (HTTP 410):
 *    page URLs carry chapter/provider/drm in the fragment and the
 *    interceptor reopens the session, same as upstream. When the
 *    site cannot proxy a chapter, fall back to its "direct" mode
 *    and read Atsu pages directly (verified live; the proxy mode
 *    itself answered 502 from the VM egress that day).
 *  - CuuTruyen pages arrive as shuffled full-width strips;
 *    drmData (base64, XOR key) lists where each strip belongs and
 *    the interceptor unscrambles, adapted from upstream.
 * Content ratings safe+suggestive, upstream default.
 * CI recheck after parallel settings cleanup. No desktop
 * UA override: app/WebView mobile UA stays so any Cloudflare
 * clearance cookie remains valid. versionId = 2, host-locked.
 *
 * Audit putaran 3 HIGH-2 (29 Dec 2026): chapter fan-out is
 * bounded (3 providers, 4 chapter pages at a time), chapters
 * without an id are dropped instead of sharing "/reader/null",
 * and duplicates are removed by url and by (number, scanlator);
 * the same number from another scanlator stays (verified live:
 * Uzaki-chan ch.141 from several groups is real).
 */
open class ComicomoeSource(
    private val sourceLang: String = "en",
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "Comico.moe"
    override val baseUrl = "https://comico.moe"
    override val lang = sourceLang
    override val supportsLatest = true
    override val versionId = 2

    private val siteLanguage: String
        get() = SITE_LANGUAGES[sourceLang] ?: sourceLang

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept", "application/json")

    // Page URLs carry "<chapter id>|<provider>|<drmData>" in the
    // fragment; the interceptor reopens expired reader sessions
    // (410) and unscrambles CuuTruyen pages.
    override val client: OkHttpClient by lazy {
        super.client.newBuilder().addInterceptor(::pageInterceptor).build()
    }

    override suspend fun getPopularManga(page: Int): MangasPage =
        browse(page, "sort=popular")

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val offset = (page - 1) * PAGE_SIZE
        val url = "$baseUrl/api/stats/titles?sort=latest" +
            "&language=$siteLanguage&languages=$siteLanguage" +
            "&contentRating=safe&contentRating=suggestive" +
            "&limit=$PAGE_SIZE&offset=$offset"
        val items = fetchJsonArray(url)
        val mangas = (0 until items.length()).mapNotNull {
            items.optJSONObject(it)?.toSManga()
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Tidak ada judul ditemukan / no titles — $url")
        }
        return MangasPage(mangas, mangas.isNotEmpty() && items.length() == PAGE_SIZE)
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val term = listOf(query.trim(), selectedGenre(filters).orEmpty())
            .filter { it.isNotBlank() }.joinToString(" ")
        return if (term.isBlank()) {
            browse(page, "sort=popular")
        } else {
            browse(
                page,
                "q=" + URLEncoder.encode(term, "UTF-8"),
                emptyIsError = false,
            )
        }
    }

    private class GenreFilter : eu.kanade.tachiyomi.source.model.Filter.Select<String>(
        "Genre",
        arrayOf("All", "Action", "Adventure", "Comedy", "Drama", "Ecchi",
            "Fantasy", "Harem", "Historical", "Horror", "Isekai", "Josei",
            "Magic", "Martial Arts", "Mature", "Mecha", "Military", "Mystery",
            "Psychological", "Romance", "School Life", "Sci-Fi", "Seinen",
            "Shoujo", "Shounen", "Slice of Life", "Sports", "Supernatural",
            "Thriller", "Tragedy", "Yaoi", "Yuri"),
    ) {
        val value: String? get() = values.getOrNull(state)?.takeIf { it != "All" }
    }

    override fun getFilterList(): FilterList = FilterList(GenreFilter())

    private fun selectedGenre(filters: FilterList): String? =
        filters.filterIsInstance<GenreFilter>().firstOrNull()?.value

    private fun resolveUrl(raw: String?): String? {
        val url = raw?.trim()?.ifEmpty { null } ?: return null
        return when {
            url.startsWith("http") -> url
            url.startsWith("//") -> "https:$url"
            url.startsWith("/") -> baseUrl + url
            else -> "$baseUrl/$url"
        }
    }

    private suspend fun browse(
        page: Int,
        params: String,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val offset = (page - 1) * PAGE_SIZE
        val url = "$baseUrl/api/manga?source=all&$params" +
            "&contentRating=safe&contentRating=suggestive" +
            "&limit=$PAGE_SIZE&offset=$offset"
        val root = fetchJson(url)
        val items = root.optJSONArray("items") ?: JSONArray()
        val mangas = (0 until items.length()).mapNotNull {
            items.optJSONObject(it)?.toSManga()
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException("Tidak ada judul ditemukan / no titles — $url")
        }
        val total = root.optInt("total", 0)
        // LOW-6: MAX_RESULTS is the API offset ceiling; allow the
        // last reachable page instead of cutting one early.
        val hasNext = mangas.isNotEmpty() &&
            offset + PAGE_SIZE < total &&
            offset + PAGE_SIZE < MAX_RESULTS
        return MangasPage(mangas, hasNext)
    }

    private fun JSONObject.toSManga(): SManga? {
        val id = optText("id") ?: return null
        val title = optText("title") ?: return null
        return SManga.create().also { manga ->
            manga.url = "/manga/$id"
            manga.title = title
            manga.thumbnail_url = resolveUrl(optText("coverUrl"))
            manga.status = parseStatus(optText("status"))
            manga.author = creators("author")
            manga.artist = creators("artist")
            val tags = optJSONArray("tags")
            val tagNames = if (tags == null) {
                emptyList()
            } else {
                (0 until tags.length()).mapNotNull {
                    tags.optJSONObject(it)?.optText("name")
                }
            }
            val comick = optJSONArray("comickTags")
            val comickNames = if (comick == null) {
                emptyList()
            } else {
                (0 until comick.length()).mapNotNull { comick.optText(it) }
            }
            manga.genre = (listOfNotNull(
                optText("format")?.replaceFirstChar(Char::uppercase),
                optText("demographic")?.replaceFirstChar(Char::uppercase),
            ) + tagNames + comickNames).distinct()
                .joinToString().ifEmpty { null }
            manga.description = optText("description")
        }
    }

    private fun JSONObject.creators(role: String): String? {
        val authors = optJSONArray("authors") ?: return null
        return (0 until authors.length()).mapNotNull { index ->
            authors.optJSONObject(index)
                ?.takeIf { it.optText("role") == role }
                ?.optText("name")
        }.joinToString().ifEmpty { null }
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
        val id = manga.url.substringAfterLast('/')
        val details = if (fetchDetails) {
            fetchJson("$baseUrl/api/manga/$id").toSManga()
                ?: throw IOException(
                    "Judul tidak ditemukan / title not found — ${manga.url}",
                )
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            fetchChapters(id)
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    private suspend fun fetchChapters(mangaId: String): List<SChapter> =
        coroutineScope {
            val providers = fetchJsonArray(
                "$baseUrl/api/manga/$mangaId/sources",
            )
            val providerGate = Semaphore(3)
            val pageGate = Semaphore(4)
            (0 until providers.length()).mapNotNull { index ->
                providers.optJSONObject(index)
                    ?.takeIf { it.optInt("readableChapterCount", 0) > 0 }
                    ?.let { it.optText("sourceId") to it.optText("name") }
            }.map { (sourceId, providerName) ->
                async {
                    if (sourceId == null) {
                        emptyList()
                    } else {
                        providerGate.withPermit {
                            providerChapters(mangaId, sourceId, pageGate)
                                .mapNotNull { it.toSChapter(providerName) }
                        }
                    }
                }
            }.awaitAll().flatten()
                .distinctBy { it.url }
                .distinctBy {
                    if (it.chapter_number >= 0f) {
                        "${it.chapter_number}|${it.scanlator}|${it.name}"
                    } else {
                        it.url
                    }
                }
                .sortedByDescending {
                    it.chapter_number.takeUnless { n -> n.isNaN() }
                        ?: Float.NEGATIVE_INFINITY
                }
        }

    private suspend fun providerChapters(
        mangaId: String,
        provider: String,
        pageGate: Semaphore,
    ): List<JSONObject> = coroutineScope {
        fun url(offset: Int) = "$baseUrl/api/manga/$mangaId/chapters" +
            "?source=$provider&language=$siteLanguage" +
            "&limit=$CHAPTER_PAGE_SIZE&offset=$offset"
        val first = fetchJson(url(0))
        val total = first.optInt("total", 0)
        val rest = (CHAPTER_PAGE_SIZE until total step CHAPTER_PAGE_SIZE)
            .map { offset ->
                async {
                    pageGate.withPermit {
                        fetchJson(url(offset)).optJSONArray("items")
                            ?.toObjectList().orEmpty()
                    }
                }
            }
        first.optJSONArray("items")?.toObjectList().orEmpty() +
            rest.awaitAll().flatten()
    }

    private fun JSONArray.toObjectList(): List<JSONObject> =
        (0 until length()).mapNotNull { optJSONObject(it) }

    private fun JSONObject.toSChapter(provider: String?): SChapter? {
        // No id means no reader URL; never emit "/reader/null"
        // (audit HIGH-2: every such chapter would collide).
        val id = optText("id")?.takeIf { it.isNotBlank() } ?: return null
        return SChapter.create().also { chapter ->
            chapter.url = "/reader/$id"
            chapter.name = buildString {
                optText("volume")?.let { append("Vol. ", it, " ") }
                optText("number")?.let { append("Ch. ", it) }
                optText("title")?.let {
                    if (isEmpty()) append(it) else append(" - ", it)
                }
                if (isEmpty()) append("Oneshot")
            }.trim()
            // MED-5: "10-5" -> 10.5, "10a" -> 10.01.
            chapter.chapter_number = optText("number")?.let { raw ->
                raw.toFloatOrNull()
                    ?: Regex("^(\\d+)-(\\d+)$").find(raw.trim())?.let { m ->
                        "${m.groupValues[1]}.${m.groupValues[2]}".toFloatOrNull()
                    }
                    ?: Regex("^(\\d+(?:\\.\\d+)?)([a-z])$", RegexOption.IGNORE_CASE)
                        .find(raw.trim())?.let { m ->
                            val base = m.groupValues[1].toFloatOrNull()
                            val letter = m.groupValues[2].lowercase()[0]
                            base?.plus((letter - 'a' + 1) / 100f)
                        }
            } ?: -1f
            chapter.scanlator = listOfNotNull(
                optText("scanlationGroup"), provider,
            ).distinct().joinToString().ifEmpty { null }
            chapter.date_upload = parseIsoDate(optText("publishedAt"))
        }
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val chapterId = chapter.url.substringAfterLast('/')
        val token = accessToken(chapterId)
        val session = try {
            openSession(chapterId, token, null, "all")
        } catch (e: IOException) {
            return atsuPages(chapterId, token) ?: throw e
        }
        val pages = session.optJSONArray("pages")
        val drm = session.optJSONArray("drmData")
        val provider = session.optText("readerSourceId").orEmpty()
        if (pages == null || pages.length() == 0) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "buka bab di WebView: ${getChapterUrl(chapter)}",
            )
        }
        return (0 until pages.length()).mapNotNull { index ->
            val path = pages.optText(index) ?: return@mapNotNull null
            val drmData = drm?.optText(index)
                ?.filterNot(Char::isWhitespace).orEmpty()
            val imageUrl = resolveUrl(path) +
                "#$chapterId|$provider|$drmData"
            Page(index, getChapterUrl(chapter), imageUrl)
        }
    }

    // When the site cannot proxy a chapter its reader asks the
    // provider itself; Atsu is the only one it can ask. Null when
    // Atsu does not have the chapter.
    private suspend fun atsuPages(
        chapterId: String,
        token: String,
    ): List<Page>? {
        val direct = try {
            openSession(chapterId, token, null, "direct")
        } catch (e: IOException) {
            return null
        }
        val sources = direct.optJSONArray("browserSources") ?: return null
        val atsu = (0 until sources.length()).mapNotNull {
            sources.optJSONObject(it)
        }.firstOrNull { it.optText("readerSourceId") == "atsu" }
            ?: return null
        val external = atsu.optText("externalChapterId") ?: return null
        val parts = external.split(':', limit = 2)
        if (parts.size != 2) return null
        val url = "https://atsu.moe/api/read/chapter" +
            "?mangaId=${URLEncoder.encode(parts[0], "UTF-8")}" +
            "&chapterId=${URLEncoder.encode(parts[1], "UTF-8")}"
        val pages = fetchJson(url).optJSONObject("readChapter")
            ?.optJSONArray("pages") ?: return null
        return pages.toObjectList()
            .sortedBy { it.optInt("number", 0) }
            .mapIndexedNotNull { index, page ->
                val image = page.optText("image")
                    ?: return@mapIndexedNotNull null
                Page(index, "$baseUrl/reader/$chapterId",
                    "https://cdn.atsu.moe/static/" +
                        image.removePrefix("/"))
            }.ifEmpty { null }
    }

    private suspend fun accessToken(chapterId: String): String =
        fetchJson("$baseUrl/api/reader/access/$chapterId")
            .optText("token")
            ?: throw IOException("Token reader kosong / empty reader token")

    private suspend fun openSession(
        chapterId: String,
        token: String,
        readerSourceId: String?,
        proxyMethod: String,
    ): JSONObject {
        // readerSourceId must be omitted when null: the API
        // rejects an explicit JSON null (verified live, HTTP 400).
        val body = JSONObject().put("proxyMethod", proxyMethod)
        if (readerSourceId != null) {
            body.put("readerSourceId", readerSourceId)
        }
        val url = "$baseUrl/api/reader/chapters/$chapterId/open" +
            "?d=" + URLEncoder.encode(token, "UTF-8")
        val requestHeaders = headers.newBuilder()
            .set("Referer", "$baseUrl/reader/$chapterId")
            .build()
        val text = client.newCall(
            POST(
                url,
                requestHeaders,
                body.toString().toRequestBody(JSON_MEDIA_TYPE),
            ),
        ).awaitSuccessRetry().use { it.body.string() }
        return JSONObject(text)
    }

    private fun pageInterceptor(chain: Interceptor.Chain): Response {
        var request = chain.request()
        // Atsu's image server refuses requests from another site.
        if (request.url.host == "cdn.atsu.moe") {
            request = request.newBuilder()
                .header("Referer", "https://atsu.moe/")
                .build()
        }
        val fragment = request.url.fragment?.split('|')
            ?: return chain.proceed(request)
        if (fragment.size < 3) return chain.proceed(request)
        val (chapterId, provider) = fragment
        var response = chain.proceed(request)
        // Reader sessions expire after a few minutes; reopen once
        // or twice on 410 with the same provider.
        repeat(2) {
            if (response.code != 410) return@repeat
            response.close()
            val index = request.url.pathSegments.lastOrNull()
                ?.toIntOrNull() ?: return@repeat
            val session = reopenedSession(chapterId, provider)
            val pages = session.optJSONArray("pages")
            val path = pages?.optText(index) ?: return@repeat
            val drmData = session.optJSONArray("drmData")
                ?.optText(index)?.filterNot(Char::isWhitespace).orEmpty()
            request = request.newBuilder()
                .url(resolveUrl(path) + "#$chapterId|$provider|$drmData")
                .build()
            response = chain.proceed(request)
        }
        val drmData = request.url.fragment?.split('|')
            ?.getOrNull(2)?.ifEmpty { null }
        return if (drmData == null || !response.isSuccessful) {
            response
        } else {
            response.use { unscramble(it, drmData) }
        }
    }

    // Blocking reopen: async would queue behind the page loads.
    private fun reopenedSession(
        chapterId: String,
        provider: String,
    ): JSONObject {
        val access = client.newCall(
            GET("$baseUrl/api/reader/access/$chapterId", headers),
        ).execute()
        val token = access.use {
            if (!it.isSuccessful) throw IOException("HTTP ${it.code}")
            JSONObject(it.body.string()).optText("token")
        } ?: throw IOException("Token reader kosong / empty reader token")
        val body = JSONObject().put("proxyMethod", "all")
            .put("readerSourceId", provider)
        val url = "$baseUrl/api/reader/chapters/$chapterId/open" +
            "?d=" + URLEncoder.encode(token, "UTF-8")
        val requestHeaders = headers.newBuilder()
            .set("Referer", "$baseUrl/reader/$chapterId")
            .build()
        val response = client.newCall(
            POST(
                url,
                requestHeaders,
                body.toString().toRequestBody(JSON_MEDIA_TYPE),
            ),
        ).execute()
        return response.use {
            if (!it.isSuccessful) throw IOException("HTTP ${it.code}")
            JSONObject(it.body.string())
        }
    }

    // CuuTruyen pages: full-width strips in shuffled order;
    // drmData lists where each strip belongs (upstream logic).
    private fun unscramble(response: Response, drmData: String): Response {
        val scrambled = response.body.byteStream()
            .use(BitmapFactory::decodeStream)
            ?: throw IOException("Undecodable CuuTruyen page")
        val page = try {
            unscrambleBitmap(scrambled, drmData)
        } finally {
            scrambled.recycle()
        }
        val buffer = Buffer()
        try {
            page.compress(Bitmap.CompressFormat.JPEG, 90,
                buffer.outputStream())
        } finally {
            page.recycle()
        }
        return response.newBuilder()
            .body(buffer.asResponseBody(JPEG_MEDIA_TYPE))
            .build()
    }

    private fun unscrambleBitmap(source: Bitmap, drmData: String): Bitmap {
        val decoded = Base64.decode(drmData, Base64.DEFAULT)
        val key = "3141592653589793".encodeToByteArray()
        val mapping = decoded.mapIndexed { index, byte ->
            (byte.toInt() xor key[index % key.size].toInt()).toByte()
        }.toByteArray().decodeToString()
        if (!mapping.startsWith("#v4|")) {
            throw IOException("Unsupported CuuTruyen page data")
        }
        val result = Bitmap.createBitmap(
            source.width, source.height, Bitmap.Config.ARGB_8888,
        )
        val canvas = Canvas(result)
        var sourceY = 0
        mapping.split('|').drop(1).forEach { strip ->
            val (destinationY, height) = strip.split('-', limit = 2)
                .map(String::toInt)
            canvas.drawBitmap(
                source,
                Rect(0, sourceY, source.width, sourceY + height),
                Rect(0, destinationY, source.width,
                    destinationY + height),
                null,
            )
            sourceY += height
        }
        return result
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private fun resolveUrl(path: String): String =
        if (path.startsWith("http")) path else baseUrl + path

    private fun parseStatus(status: String?): Int =
        when (status?.lowercase()) {
            "ongoing" -> SManga.ONGOING
            "completed" -> SManga.COMPLETED
            "hiatus" -> SManga.ON_HIATUS
            "cancelled", "canceled" -> SManga.CANCELLED
            else -> SManga.UNKNOWN
        }

    private fun parseIsoDate(text: String?): Long {
        if (text.isNullOrBlank()) return 0L
        return runCatching {
            val format = SimpleDateFormat(
                "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US,
            ).apply { timeZone = TimeZone.getTimeZone("UTC") }
            format.parse(text)?.time ?: 0L
        }.getOrDefault(0L)
    }

    private suspend fun fetchJson(url: String): JSONObject = try {
        JSONObject(fetchText(url))
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    private suspend fun fetchJsonArray(url: String): JSONArray = try {
        JSONArray(fetchText(url))
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    private suspend fun fetchText(url: String): String =
        client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }

    companion object {
        private const val PAGE_SIZE = 24
        private const val CHAPTER_PAGE_SIZE = 100

        // The API refuses offset + limit above this (upstream).
        private const val MAX_RESULTS = 10000

        private val JSON_MEDIA_TYPE =
            "application/json; charset=utf-8".toMediaType()
        private val JPEG_MEDIA_TYPE = "image/jpeg".toMediaType()

        private val SITE_LANGUAGES = mapOf(
            "es-419" to "es-la",
            "fil" to "tl",
            "pt-BR" to "pt-br",
            "zh-Hans" to "zh",
            "zh-Hant" to "zh-hk",
        )
    }
}
// Comico.moe CI recheck 20261229 atomic-api
// Comico.moe CI recheck 20261229 atomic-api v2
