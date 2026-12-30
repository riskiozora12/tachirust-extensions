package eu.kanade.tachiyomi.multisrc.doujinioj18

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
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Doujin.io - J18 (https://doujin.io) dedicated parser,
 * 29 Dec 2026.
 *
 * User screenshot: Terbaru empty, generic engine probing
 * Madara/MangaThemesia URLs. doujin.io is a Laravel + Vue SPA
 * (empty <user-app/> shell, no cards in HTML); its JSON API was
 * read from the site JS chunks and verified live 29 Dec 2026
 * (skill impit_tls + session probe):
 *  - Popular: GET /api/mangas/popular -> {data:[10 items]}
 *    (one page only, "Popular This Week" on the home page).
 *  - Latest: POST /api/mangas/newest {limit, offset} ->
 *    {data:[items]}; the home store pages limit=5/offset+=5,
 *    limit=20 verified live (20 items).
 *  - Search: POST /api/mangas/search {keyword, tags:[],
 *    page, sort:"published_at", sort_dir:"desc"} ->
 *    {data:{current_page,last_page,per_page:10,data:[items]}}.
 *  - Detail: GET /api/mangas/<optimus_id> -> {data:{title,
 *    slug, description, subtitle, thumb, creator_name,
 *    tags[{name}]}}.
 *  - Chapters: GET /api/chapters?manga_id=<optimus_id> ->
 *    {data:[{chapter_name, chapter_order, page_count,
 *    optimus_id, manga_optimus_id, published_at}]}.
 *  - Reader: GET /api/mangas/<manga>/<chapter>/manifest is
 *    the XBReader WebPub manifest; guests get HTTP 401
 *    {"message":"Unauthenticated."} (verified live) because
 *    the site is "Join to Read (It's Free)". When the user is
 *    logged in via WebView the manifest readingOrder hrefs
 *    are returned as pages; otherwise an honest login error
 *    is shown. Login itself is never automated.
 * POSTs need the Laravel CSRF token from the home page meta
 * (X-CSRF-TOKEN header; 419 = token stale, refreshed once).
 * Item identity is optimus_id; manga URL keeps the site
 * route /manga/<optimus_id>/<slug>.
 * No desktop UA override: the app/WebView mobile UA stays,
 * so a WebView login session remains valid for requests.
 * versionId = 2, host-locked, own icon.
 */
open class DoujinIoJ18Source : HttpSource() {
    init { HostLock.verify() }

    override val name = "Doujin.io - J18"
    override val baseUrl = "https://doujin.io"
    override val lang = "en"
    override val supportsLatest = true
    override val versionId = 2

    private var csrfToken: String? = null

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept", "application/json")
        .set("X-Requested-With", "XMLHttpRequest")

    override suspend fun getPopularManga(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val json = fetchJson("$baseUrl/api/mangas/popular")
        val mangas = parseList(json.optJSONArray("data"))
        if (mangas.isEmpty()) throw emptyError("Populer")
        return MangasPage(mangas, false)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val body = JSONObject()
            .put("limit", LATEST_LIMIT)
            .put("offset", (page - 1) * LATEST_LIMIT)
        val json = postJson("$baseUrl/api/mangas/newest", body)
        val rawCount = json.optJSONArray("data")?.length() ?: 0
        val mangas = parseList(json.optJSONArray("data"))
        if (mangas.isEmpty()) {
            if (page == 1) throw emptyError("Terbaru")
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, rawCount >= LATEST_LIMIT)
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        // Checklist 31 Dec 2026: API tags array AND terbukti
        // live: tag 62 total 103, +49 jadi 10, +23 jadi 2;
        // keyword+tags gabung (elf+62 = 0). Sort API tetap
        // published_at desc (opsi sort situs belum dipetakan).
        val tags = JSONArray()
        filters.filterIsInstance<GenreGroup>().firstOrNull()?.values
            ?.forEach { it.toIntOrNull()?.let { id -> tags.put(id) } }
        val body = JSONObject()
            .put("keyword", query.trim())
            .put("tags", tags)
            .put("page", page)
            .put("sort", "published_at")
            .put("sort_dir", "desc")
        val json = postJson("$baseUrl/api/mangas/search", body)
        val data = json.optJSONObject("data")
        val mangas = parseList(data?.optJSONArray("data"))
        if (mangas.isEmpty()) {
            return MangasPage(emptyList(), false)
        }
        val lastPage = data?.optInt("last_page", page) ?: page
        return MangasPage(mangas, page < lastPage)
    }


    private class Check(name: String) :
        eu.kanade.tachiyomi.source.model.Filter.CheckBox(name)

    private abstract class CheckGroup(
        label: String,
        options: List<Pair<String, String>>,
    ) : eu.kanade.tachiyomi.source.model.Filter.Group<Check>(
        label,
        options.map { Check(it.first) },
    ) {
        private val pairs = options
        val values: List<String>
            get() = state.mapIndexedNotNull { index, check ->
                if (check.state) pairs[index].second else null
            }
    }

    private class SelectFilter(
        name: String,
        private val options: List<Pair<String, String>>,
    ) : eu.kanade.tachiyomi.source.model.Filter.Select<String>(
        name,
        options.map { it.first }.toTypedArray(),
    ) {
        val value: String get() = options[state].second
    }

    private class TextFilter(name: String) :
        eu.kanade.tachiyomi.source.model.Filter.Text(name)

    private class GenreGroup : CheckGroup(
        "Genre / Tag",
        listOf(
            "Aggressive Sex" to "22", "Anal" to "23", "BBM" to "104",
            "BSS" to "105", "Big Breasts" to "62", "Blowjob" to "26",
            "Bondage" to "27", "Cheating" to "29", "Creampie" to "32",
            "Crossdressing" to "33", "Cunnilingus" to "34", "Dark Skin" to "35",
            "Defloration" to "36", "Demon Girl" to "38", "Doll Joints" to "112",
            "Elf" to "41", "Exhibitionism" to "106", "Family" to "107",
            "Femdom" to "44", "Footjob" to "46", "Full Color" to "49",
            "Furry" to "50", "Futanari" to "51", "Gender Bender" to "53",
            "Group" to "54", "Gyaru" to "55", "Gym Uniform" to "56",
            "Kemonomimi" to "114", "Lactation" to "61", "Maid Uniform" to "9",
            "Mind Control" to "65", "Mindbreak" to "108", "Monster Girl" to "109",
            "Muscle" to "69", "Netorare" to "71", "Ninja Outfit" to "73",
            "Non-H" to "74", "Nun Outfit" to "75", "Nurse Outfit" to "76",
            "Old Man" to "78", "Pay To Play" to "82", "Petite" to "80",
            "Pregnant" to "81", "Rimjob" to "83", "School Uniform" to "84",
            "Small Breasts" to "110", "Solo Action" to "63", "Swimsuit" to "90",
            "Tanlines" to "91", "Tentacles" to "92", "Titjob" to "93",
            "Toys" to "94", "Urination" to "95", "Yaoi" to "99",
        ),
    )

    override fun getFilterList(): FilterList = FilterList(GenreGroup())

    private fun parseList(items: JSONArray?): List<SManga> {
        if (items == null) return emptyList()
        return (0 until items.length()).mapNotNull { index ->
            val item = items.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optLong("optimus_id", 0L).takeIf { it > 0 }
                ?: return@mapNotNull null
            val title = item.optText("title") ?: return@mapNotNull null
            val slug = item.optText("slug")
            SManga.create().also { manga ->
                manga.title = title
                manga.url = if (slug != null) "/manga/$id/$slug" else "/manga/$id"
                manga.thumbnail_url = resolveUrl(item.optText("thumb"))
                manga.author = item.optText("creator_name")
            }
        }.distinctBy { it.url }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val mangaId = mangaIdFromUrl(manga.url)
        val details = if (fetchDetails) {
            val json = fetchJson("$baseUrl/api/mangas/$mangaId")
            val data = json.optJSONObject("data")
                ?: throw IOException("Judul tidak ditemukan / not found — ${manga.url}")
            SManga.create().also { created ->
                created.url = manga.url
                created.title = data.optText("title") ?: manga.title
                created.thumbnail_url = resolveUrl(data.optText("thumb"))
                    ?: manga.thumbnail_url
                created.author = data.optText("creator_name")
                created.artist = data.optText("creator_name")
                val tags = data.optJSONArray("tags")
                created.genre = if (tags == null) {
                    null
                } else {
                    (0 until tags.length()).mapNotNull { index ->
                        tags.optJSONObject(index)?.optText("name")
                    }.distinct().joinToString().takeIf { it.isNotBlank() }
                }
                created.description = listOfNotNull(
                    data.optText("subtitle"),
                    data.optText("description"),
                ).joinToString("\n\n").takeIf { it.isNotBlank() }
                created.status = SManga.UNKNOWN
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val json = fetchJson("$baseUrl/api/chapters?manga_id=$mangaId")
            val items = json.optJSONArray("data")
            val parsed = if (items == null) {
                emptyList()
            } else {
                (0 until items.length()).mapNotNull { index ->
                    val item = items.optJSONObject(index)
                        ?: return@mapNotNull null
                    val chapterId = item.optLong("optimus_id", 0L)
                        .takeIf { it > 0 } ?: return@mapNotNull null
                    val ownerId = item.optLong("manga_optimus_id", 0L)
                        .takeIf { it > 0 } ?: mangaId
                    val order = item.optInt("chapter_order", index)
                    val chapterName = item.optText("chapter_name")
                    SChapter.create().also { chapter ->
                        chapter.url = "/manga/$ownerId/chapter/$chapterId"
                        chapter.name = chapterName
                            ?: "Chapter ${order + 1}"
                        // MED-5: number from the name first (0, 10.5,
                        // specials); order+1 only as fallback.
                        chapter.chapter_number = chapterName?.let { n ->
                            Regex("(?i)(?:chapter|ch\\.?|episode|bab)\\s*(\\d+(?:\\.\\d+)?)")
                                .find(n)?.groupValues?.get(1)?.toFloatOrNull()
                        } ?: (order + 1).toFloat()
                        chapter.date_upload =
                            parseDate(item.optText("published_at"))
                    }
                }
            }
            parsed.distinctBy { it.url }
                .sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val segments = chapter.url.trim('/').split('/')
        val mangaId = segments.getOrNull(1)?.toLongOrNull()
        val chapterId = segments.getOrNull(3)?.toLongOrNull()
        if (mangaId == null || chapterId == null) {
            throw IOException("Bab tidak dikenal / unknown chapter — ${chapter.url}")
        }
        val manifestUrl = "$baseUrl/api/mangas/$mangaId/$chapterId/manifest"
        val json = try {
            fetchJson(manifestUrl)
        } catch (e: IOException) {
            if (e.message?.contains("HTTP 401") == true) {
                throw IOException(
                    "Situs minta login (gratis) / login required — " +
                        "buka WebView, login dulu, lalu coba lagi: " +
                        baseUrl + chapter.url,
                )
            }
            throw e
        }
        val order = json.optJSONArray("readingOrder")
            ?: json.optJSONArray("resources")
        val images = if (order == null) {
            emptyList()
        } else {
            (0 until order.length()).mapNotNull { index ->
                val link = order.optJSONObject(index)
                    ?: return@mapNotNull null
                val href = link.optText("href") ?: return@mapNotNull null
                val type = link.optText("type") ?: ""
                if (type.isNotBlank() && !type.startsWith("image/")) {
                    return@mapNotNull null
                }
                resolveUrl(href) ?: return@mapNotNull null
            }.distinct()
        }
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "buka di WebView: " + baseUrl + chapter.url,
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, baseUrl + chapter.url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun resolveUrl(raw: String?): String? {
        val url = raw?.trim()?.ifEmpty { null } ?: return null
        return when {
            url.startsWith("http") -> url
            url.startsWith("//") -> "https:$url"
            url.startsWith("/") -> baseUrl + url
            else -> "$baseUrl/$url"
        }
    }

    private fun mangaIdFromUrl(url: String): Long =
        url.trim('/').split('/').getOrNull(1)?.toLongOrNull()
            ?: throw IOException("Judul tidak dikenal / unknown title — $url")

    private fun emptyError(what: String) = IOException(
        "Tidak ada judul ditemukan / no titles parsed ($what) — $name",
    )

    private fun parseDate(value: String?): Long {
        if (value.isNullOrBlank()) return 0L
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return try {
            format.parse(value.substringBefore('.'))?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    private suspend fun fetchCsrf(force: Boolean = false): String {
        if (!force) csrfToken?.let { return it }
        val html = client.newCall(
            GET(
                "$baseUrl/",
                headersBuilder().set("Accept", "text/html").build(),
            ),
        ).awaitSuccessRetry().use { it.body.string() }
        val token = CSRF_REGEX.find(html)?.groupValues?.getOrNull(1)
            ?: throw IOException("CSRF token tidak ditemukan — $baseUrl/")
        csrfToken = token
        return token
    }

    private suspend fun postJson(url: String, body: JSONObject): JSONObject {
        suspend fun attempt(forceCsrf: Boolean): JSONObject {
            val requestHeaders = headersBuilder()
                .set("X-CSRF-TOKEN", fetchCsrf(forceCsrf))
                .build()
            val text = client.newCall(
                POST(url, requestHeaders, body.toString().toRequestBody(JSON_MEDIA)),
            ).awaitSuccessRetry().use { it.body.string() }
            return JSONObject(text)
        }
        return try {
            attempt(false)
        } catch (e: IOException) {
            // Laravel 419 = CSRF token stale; refresh once, retry once.
            if (e.message?.contains("HTTP 419") == true) {
                csrfToken = null
                attempt(true)
            } else {
                throw e
            }
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
    }

    private suspend fun fetchJson(url: String): JSONObject = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        JSONObject(body)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private const val LATEST_LIMIT = 20
        private val JSON_MEDIA = "application/json".toMediaType()
        private val CSRF_REGEX =
            Regex("""name="csrf-token" content="([^"]+)"""")
    }
}
