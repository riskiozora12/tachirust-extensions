package eu.kanade.tachiyomi.multisrc.yabai

import android.webkit.CookieManager
import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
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
import okhttp3.Cookie
import okhttp3.Headers
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Yabai (https://yabai.si) dedicated parser, 28 Dec 2026.
 *
 * User screenshot: Terbaru "no titles parsed", last error
 * HTTP 404 on the generic series archive. The module used the generic
 * Madara/MangaThemesia engine, but yabai.si is a Laravel +
 * Inertia gallery behind DDoS-Guard -- there are no manga
 * theme URLs to probe.
 *
 * Structure follows the upstream Keiyoushi Yabai source
 * (Apache-2.0), verified from its source 28 Dec 2026; the
 * site itself answers 403 DDoS-Guard from the VM egress and
 * from the phone proxy (impit_tls / scrapling_tls /
 * alveria_ringan / cfbypass_cloudflare all challenged), so
 * this is not live-proven from here and not phone-proven:
 *  - Listings: POST /g {"cat","lng","qry","tag":"[]","cursor"}
 *    with X-Inertia + X-Inertia-Version + X-XSRF-TOKEN
 *    headers; props.post_list.data[] {slug,name,cover},
 *    props.post_list.meta.next_cursor for pagination.
 *  - Detail: GET /g/<slug>, props.post.data {slug,name,cover,
 *    tags{Group,Artist,...},date{default}}.
 *  - Reader: GET /g/<slug>/read, props.pages.data.list
 *    {root,code,head[],hash[],rand[],type[]} -> image URL
 *    root/code/NNNN-hash-rand.type sorted by page number.
 *  - Tokens (Inertia version + XSRF-TOKEN cookie) come from a
 *    plain GET of the homepage; 409/419/403 refreshes them
 *    once and retries, like upstream.
 *  - The __ddg2_ DDoS-Guard cookie check (check.ddos-guard.net
 *    /check.js, the site's own mechanism) is kept as an
 *    interceptor, like upstream. No captcha is solved here:
 *    if the guard still blocks, the error says to open the
 *    site in WebView once and retry.
 * No desktop UA override: the app/WebView mobile UA stays so
 * a clearance earned in WebView remains valid. Upstream has
 * supportsLatest = false and Popular = the same /g listing;
 * here Terbaru uses that same listing so the tab the user
 * opened is not empty. One gallery = one chapter.
 * versionId = 2, host-locked, own icon.
 */
abstract class YabaiSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Yabai"
    override val baseUrl = "https://yabai.si"
    override val lang = "all"
    override val supportsLatest = true
    override val versionId = 2

    // Plain client for token / guard-check requests: using the
    // intercepted client there would recurse.
    private val plainClient: OkHttpClient get() = super.client

    override val client: OkHttpClient by lazy {
        super.client.newBuilder()
            .addInterceptor(DDosGuardInterceptor(plainClient))
            .build()
    }

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    private var inertiaVersion: String? = null
    private var xsrfToken: String? = null

    private val popularCursors = mutableMapOf<Int, String>()
    private val latestCursors = mutableMapOf<Int, String>()
    private val searchCursors = mutableMapOf<Int, String>()

    override fun getFilterList(): FilterList = FilterList(
        CategoryFilter(),
        LanguageFilter(),
    )

    override suspend fun getPopularManga(page: Int): MangasPage =
        fetchGalleries(page, "", "", "", popularCursors)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        fetchGalleries(page, "", "", "", latestCursors)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val category = filters.filterIsInstance<CategoryFilter>()
            .firstOrNull()
        val language = filters.filterIsInstance<LanguageFilter>()
            .firstOrNull()
        val cat = category?.let {
            CATEGORIES[it.vals[it.state]]?.toString()
        } ?: ""
        val lng = language?.let { LANGUAGES[it.vals[it.state]] } ?: ""
        return fetchGalleries(
            page, cat, lng, query.trim(), searchCursors,
        )
    }

    private fun fetchGalleries(
        page: Int,
        cat: String,
        lng: String,
        qry: String,
        cursors: MutableMap<Int, String>,
    ): MangasPage {
        if (page == 1) cursors.clear()
        val body = JSONObject()
            .put("cat", cat)
            .put("lng", lng)
            .put("qry", qry)
            .put("tag", "[]")
            .put(
                "cursor",
                if (page == 1) JSONObject.NULL else cursors[page],
            )
        val props = inertiaJson("POST", "$baseUrl/g", body)
        val postList = props.optJSONObject("post_list")
            ?: throw IOException(
                "Daftar kosong / empty list — $name: /g",
            )
        val data = postList.optJSONArray("data") ?: JSONArray()
        val mangas = (0 until data.length()).mapNotNull { index ->
            data.optJSONObject(index)?.let { galleryManga(it) }
        }
        if (mangas.isEmpty() && page == 1) {
            throw IOException(
                "Tidak ada hasil / no results — $name",
            )
        }
        val nextCursor = postList.optJSONObject("meta")
            ?.optText("next_cursor")
        if (nextCursor != null) cursors[page + 1] = nextCursor
        return MangasPage(mangas, nextCursor != null)
    }

    private fun galleryManga(item: JSONObject): SManga? {
        val slug = item.optText("slug") ?: return null
        val title = item.optText("name") ?: return null
        return SManga.create().also { manga ->
            manga.title = title
            manga.url = "/g/$slug"
            manga.thumbnail_url = item.optText("cover")
            manga.status = SManga.COMPLETED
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
        val props = inertiaJson("GET", baseUrl + manga.url, null)
        val gallery = props.optJSONObject("post")
            ?.optJSONObject("data")
            ?: throw IOException(
                "Galeri tidak ditemukan / gallery not found — " +
                    manga.url,
            )
        val details = if (fetchDetails) {
            detailManga(manga, gallery)
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            listOf(
                SChapter.create().also { chapter ->
                    chapter.name = "Gallery"
                    chapter.url = manga.url
                    chapter.chapter_number = 1f
                    chapter.date_upload = parseDate(
                        gallery.optJSONObject("date")
                            ?.optText("default"),
                    )
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    private fun detailManga(
        manga: SManga,
        gallery: JSONObject,
    ): SManga {
        val tags = gallery.optJSONObject("tags")
        fun tagNames(key: String): List<String> {
            val array = tags?.optJSONArray(key) ?: return emptyList()
            return (0 until array.length()).mapNotNull { index ->
                val tag = array.optJSONObject(index)
                tag?.optText("full_name") ?: tag?.optText("name")
            }
        }
        val genreNames = mutableListOf<String>()
        if (tags != null) {
            val keys = tags.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (key != "Group" && key != "Artist") {
                    genreNames += tagNames(key)
                }
            }
        }
        return SManga.create().also { created ->
            created.url = manga.url
            created.title = gallery.optText("name") ?: manga.title
            created.thumbnail_url = gallery.optText("cover")
                ?: manga.thumbnail_url
            created.author = tagNames("Group")
                .joinToString(", ").takeIf { it.isNotBlank() }
            created.artist = tagNames("Artist")
                .joinToString(", ").takeIf { it.isNotBlank() }
            created.genre = genreNames.distinct()
                .joinToString(", ").takeIf { it.isNotBlank() }
            created.status = SManga.COMPLETED
            created.initialized = true
        }
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val props = inertiaJson(
            "GET", "$baseUrl${chapter.url}/read", null,
        )
        val list = props.optJSONObject("pages")
            ?.optJSONObject("data")
            ?.optJSONObject("list")
            ?: throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    chapter.url,
            )
        val root = list.optText("root")
        val code = list.opt("code")?.toString()
        val head = list.optJSONArray("head")
        val hash = list.optJSONArray("hash")
        val rand = list.optJSONArray("rand")
        val type = list.optJSONArray("type")
        if (root == null || code == null || head == null ||
            hash == null || rand == null || type == null
        ) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    chapter.url,
            )
        }
        val entries = (0 until head.length()).mapNotNull { index ->
            val number = head.optText(index) ?: return@mapNotNull null
            val hashValue = hash.optText(index)
                ?: return@mapNotNull null
            val randValue = rand.optText(index)
                ?: return@mapNotNull null
            val typeValue = type.optText(index)
                ?: return@mapNotNull null
            val padded = number.padStart(4, '0')
            Triple(
                number.toIntOrNull() ?: Int.MAX_VALUE,
                index,
                "$root/$code/$padded-$hashValue-$randValue.$typeValue",
            )
        }.sortedWith(compareBy({ it.first }, { it.second }))
        if (entries.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    chapter.url,
            )
        }
        return entries.mapIndexed { index, entry ->
            Page(index, baseUrl + chapter.url, entry.third)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url

    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    // -- Inertia plumbing -------------------------------------------

    private fun inertiaJson(
        method: String,
        url: String,
        body: JSONObject?,
    ): JSONObject {
        if (inertiaVersion == null || xsrfToken == null) {
            updateTokens()
        }
        var response = inertiaCall(method, url, body)
        // 409 = Inertia version stale, 419 = CSRF expired,
        // 403 = DDoS-Guard: refresh tokens once and retry.
        if (response.code == 409 || response.code == 419 ||
            response.code == 403
        ) {
            response.close()
            updateTokens()
            response = inertiaCall(method, url, body)
        }
        response.use { res ->
            val text = res.body.string()
            if (!res.isSuccessful) {
                throw guardError(
                    "HTTP ${res.code} — $url",
                )
            }
            val json = try {
                JSONObject(text)
            } catch (e: Exception) {
                throw guardError("Respons bukan JSON — $url")
            }
            return json.optJSONObject("props")
                ?: throw guardError("Respons tanpa props — $url")
        }
    }

    private fun inertiaCall(
        method: String,
        url: String,
        body: JSONObject?,
    ): Response {
        val builder = headers.newBuilder()
            .set("X-Requested-With", "XMLHttpRequest")
            .set("X-Inertia", "true")
        inertiaVersion?.let {
            builder.set("X-Inertia-Version", it)
        }
        val request = if (method == "POST") {
            builder.set("Content-Type", "application/json")
            xsrfToken?.let { builder.set("X-XSRF-TOKEN", it) }
            POST(
                url,
                builder.build(),
                (body?.toString() ?: "{}")
                    .toRequestBody(JSON_MEDIA_TYPE),
            )
        } else {
            GET(url, builder.build())
        }
        return try {
            client.newCall(request).execute()
        } catch (e: IOException) {
            throw IOException(
                "HTTP gagal / request failed: ${e.message} — $url",
                e,
            )
        }
    }

    @Synchronized
    private fun updateTokens() {
        // Plain GET (no X-Requested-With) so a DDoS-Guard
        // clearance earned in WebView applies.
        val response = try {
            client.newCall(GET(baseUrl, headers)).execute()
        } catch (e: IOException) {
            throw IOException(
                "HTTP gagal / request failed: ${e.message} — $baseUrl",
                e,
            )
        }
        response.use { res ->
            val requestUrl = res.request.url
            val cookie = client.cookieJar.loadForRequest(requestUrl)
                .firstOrNull { it.name == "XSRF-TOKEN" }
            if (cookie != null) {
                xsrfToken = URLDecoder.decode(
                    cookie.value, Charsets.UTF_8.name(),
                )
            } else {
                for (header in res.headers("Set-Cookie")) {
                    if (header.startsWith("XSRF-TOKEN=")) {
                        val value = header.substringAfter("=")
                            .substringBefore(";")
                        xsrfToken = URLDecoder.decode(
                            value, Charsets.UTF_8.name(),
                        )
                        break
                    }
                }
            }
            val text = res.body.string()
            val match = VERSION_REGEX.find(text)
                ?: VERSION_REGEX_PLAIN.find(text)
            if (match != null) {
                inertiaVersion = match.groupValues[1]
            }
        }
        if (xsrfToken == null || inertiaVersion == null) {
            throw guardError("Token Inertia tidak didapat")
        }
    }

    private fun guardError(detail: String) = IOException(
        "DDoS-Guard menghalangi ($detail) — buka $baseUrl di " +
            "WebView, selesaikan verifikasi, lalu coba lagi / " +
            "DDoS-Guard is blocking — open $baseUrl in WebView, " +
            "solve the check, then retry",
    )

    private fun parseDate(value: String?): Long {
        if (value.isNullOrBlank()) return 0L
        return try {
            SimpleDateFormat("yyyy-M-d HH:mm", Locale.ENGLISH)
                .apply { timeZone = TimeZone.getTimeZone("UTC") }
                .parse(value)?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    // -- Filters (upstream lists) -----------------------------------

    internal open class SelectFilter(
        name: String,
        val vals: List<String>,
    ) : Filter.Select<String>(name, vals.toTypedArray(), 0)

    internal class CategoryFilter :
        SelectFilter("Category", CATEGORIES.keys.toList())

    internal class LanguageFilter :
        SelectFilter("Language", LANGUAGES.keys.toList())

    companion object {
        private val JSON_MEDIA_TYPE =
            "application/json".toMediaType()
        private val VERSION_REGEX =
            Regex("""&quot;version&quot;:&quot;([^&]+)&quot;""")
        private val VERSION_REGEX_PLAIN =
            Regex(""""version":"([^"]+)"""")

        private val CATEGORIES = mapOf<String, Any>(
            "All" to "",
            "Doujinshi" to 1,
            "Manga" to 2,
            "Artist CG" to 3,
            "Game CG" to 4,
            "Western" to 5,
            "Non-H" to 6,
            "Image Set" to 7,
            "Cosplay" to 8,
            "Misc" to 9,
            "Asian Porn" to 10,
            "Private" to 11,
        )

        private val LANGUAGES = mapOf(
            "All" to "",
            "Japanese" to "jp",
            "English" to "gb",
            "Korean" to "kr",
            "Russian" to "ru",
            "Chinese" to "cn",
            "French" to "fr",
            "Italian" to "it",
            "Spanish" to "es",
            "Portuguese" to "pt",
            "German" to "de",
            "Thai" to "th",
            "Arabic" to "sa",
            "Turkish" to "tr",
            "Hebrew" to "il",
            "Tagalog" to "ph",
            "Ukrainian" to "ua",
            "Bulgarian" to "bg",
            "Dutch" to "nl",
            "Mongolian" to "mn",
            "Vietnamese" to "vn",
            "Macedonian" to "mk",
            "Polish" to "pl",
            "Hungarian" to "hu",
            "Norwegian" to "no",
            "Indonesian" to "id",
            "Lithuanian" to "lt",
            "Serbian" to "rs",
            "Persian" to "ir",
            "Croatian" to "hr",
            "Czech" to "cz",
            "Slovak" to "sk",
            "Romanian" to "ro",
            "Finnish" to "fi",
            "Greek" to "gr",
            "Swedish" to "se",
            "Latin" to "va",
        )
    }
}

/**
 * DDoS-Guard __ddg2_ cookie check, adapted from the upstream
 * Keiyoushi Yabai source (Apache-2.0): on a 403 from
 * Server: ddos-guard without a __ddg2_ cookie, fetch the
 * guard's own check.js, call the check URL it names, and
 * retry with the cookie it sets. This is the site's own
 * cookie mechanism, not a captcha solver.
 */
private class DDosGuardInterceptor(
    private val plainClient: OkHttpClient,
) : Interceptor {

    private val cookieManager by lazy { CookieManager.getInstance() }

    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest = chain.request()
        val response = chain.proceed(originalRequest)
        if (response.code != 403 ||
            response.header("Server") != "ddos-guard"
        ) {
            return response
        }
        val cookies = cookieManager
            ?.getCookie(originalRequest.url.toString())
        val oldCookies = if (!cookies.isNullOrEmpty()) {
            cookies.split(";").mapNotNull {
                Cookie.parse(originalRequest.url, it.trim())
            }
        } else {
            emptyList()
        }
        val ddg2 = oldCookies.firstOrNull { it.name == "__ddg2_" }
        if (!ddg2?.value.isNullOrEmpty()) {
            return response
        }
        response.close()
        val newCookie = try {
            getNewCookie(originalRequest)
        } catch (e: Exception) {
            null
        } ?: return chain.proceed(originalRequest)
        val cookieHeader = (oldCookies + newCookie)
            .joinToString("; ") { "${it.name}=${it.value}" }
        val modified = originalRequest.newBuilder()
            .header("Cookie", cookieHeader)
            .build()
        return chain.proceed(modified)
    }

    private fun getNewCookie(original: Request): Cookie? {
        val checkJs = plainClient.newCall(
            Request.Builder()
                .url(WELL_KNOWN_URL)
                .headers(original.headers)
                .build(),
        ).execute().use { it.body.string() }
        val wellKnown = checkJs.substringAfter("'", "")
            .substringBefore("'", "")
        if (wellKnown.isBlank()) return null
        val url = original.url
        val checkUrl = "${url.scheme}://${url.host}$wellKnown"
        val response = plainClient.newCall(
            Request.Builder()
                .url(checkUrl)
                .headers(original.headers)
                .build(),
        ).execute()
        response.use { res ->
            val setCookie = res.header("Set-Cookie") ?: return null
            return Cookie.parse(url, setCookie)
        }
    }

    companion object {
        private const val WELL_KNOWN_URL =
            "https://check.ddos-guard.net/check.js"
    }
}
