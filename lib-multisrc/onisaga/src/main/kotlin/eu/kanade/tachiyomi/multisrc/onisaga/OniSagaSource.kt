package eu.kanade.tachiyomi.multisrc.onisaga

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.multisrc.hostlock.optText

import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.FormBody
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
 * OniSaga (https://onisaga.com) dedicated parser, 28 Dec 2026.
 *
 * User screenshots: Terbaru showed only 5 titles, Populer loaded
 * forever, and titles were glued with "No cover on file ...".
 * onisaga.com moved to a custom app in Nov 2026; the generic
 * engine scraped the homepage spotlight cards only (5 items,
 * card text concatenated) and its probing never ended.
 *
 * API shape from upstream Keiyoushi all/onisaga v9 (fetched
 * 28 Dec 2026); the site itself is Cloudflare-challenged from
 * the VM and the phone proxy, so live verification here was
 * impossible -- on the phone the WebView clearance applies
 * (no UA override, same as other parsers):
 *  - Browse: POST /api/rpc/catalog/browse
 *    {"json":{"limit":42,"q":..,"languages":[lang],
 *    "sort":"updated"|null,"cursor":..}} ->
 *    {"json":{"items":[{slug,title,coverUrl}],"nextCursor":..}}
 *    Signed cursor paging: the cursor for the next page of a
 *    listing is cached by listing key, like upstream.
 *    Cover paths need ?w=480 or there is no cover.
 *  - Detail + chapters: POST /api/rpc/account/titleView
 *    {"json":{"slug":..,"lang":..,"stream":..,
 *    "chapters":"all","order":"desc","cc":cursor}} ->
 *    title/coverUrl/model{detail,options{groups,languages},
 *    scope,list{rows{items,nextCursor}}}. Chapter rows carry
 *    selection.candidates[] releases; chapter URL =
 *    /read/<slug>/<releaseId>.
 *  - Reader: POST /api/rpc/account/readerView
 *    {"json":{"slug":..,"releaseId":..}} ->
 *    bootstrap.manifest.pages[].url (signed /api/media/ URLs,
 *    valid up to ~30 min; a renamed title answers with the
 *    new slug and no bootstrap, retried once).
 *  - Adult titles need the age statement cookie:
 *    POST /api/age-confirmation (action=confirm) once when
 *    the cookie is absent, like upstream (showAdult default).
 *  - Cloudflare 403 / "Just a moment" gets an honest
 *    "solve in WebView" error instead of empty results.
 * versionId = 2, host-locked, own icon.
 */
abstract class OniSagaSource(
    override val lang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "OniSaga"
    override val baseUrl = "https://onisaga.com"
    override val supportsLatest = true
    override val versionId = 2

    // "all" browses every language; the rest filter to theirs.
    private val siteLanguage: String? get() = lang.takeIf { it != "all" }

    // Signed cursors: next-page cursor per listing key.
    private val cursors = mutableMapOf<String, String>()

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getPopularManga(page: Int): MangasPage =
        browse(page, query = null, sort = null)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        browse(page, query = null, sort = "updated")

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage = browse(
        page,
        query = query.trim().ifEmpty { null },
        sort = if (query.isBlank()) "updated" else null,
    )

    private suspend fun browse(
        page: Int,
        query: String?,
        sort: String?,
    ): MangasPage {
        val key = "q=${query.orEmpty()}|sort=${sort.orEmpty()}" +
            "|lang=${siteLanguage.orEmpty()}"
        val input = JSONObject().put("limit", PAGE_SIZE)
        query?.let { input.put("q", it) }
        sort?.let { input.put("sort", it) }
        siteLanguage?.let {
            input.put("languages", JSONArray().put(it))
        }
        if (page > 1) {
            val cursor = cursors[key]
                ?: return MangasPage(emptyList(), false)
            input.put("cursor", cursor)
        }
        val result = rpc("catalog/browse", input)
        val nextCursor = result.optText("nextCursor")
        if (nextCursor != null) {
            cursors[key] = nextCursor
        } else {
            cursors.remove(key)
        }
        val items = result.optJSONArray("items")
        val mangas = mutableListOf<SManga>()
        if (items != null) {
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                val slug = item.optText("slug") ?: continue
                val title = item.optText("title") ?: continue
                mangas += SManga.create().also { manga ->
                    manga.title = title
                    manga.url = "/title/$slug"
                    manga.thumbnail_url = coverUrl(
                        item.optText("coverUrl"),
                    )
                }
            }
        }
        if (mangas.isEmpty() && page == 1) {
            throw IOException(
                "Daftar kosong / empty list — $name",
            )
        }
        return MangasPage(
            mangas.distinctBy { it.url },
            nextCursor != null,
        )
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
        val slug = manga.url.substringAfter("/title/")
            .substringBefore("/")
            .takeIf { it.isNotBlank() && it != manga.url }
            ?: throw IOException(
                "Judul tidak dikenal / unknown title — ${manga.url}",
            )
        val title = titleView(slug, siteLanguage, null, null)
        val details = if (fetchDetails) {
            parseDetails(title, manga)
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            parseChapters(title)
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException(
                "Tidak ada bab ditemukan / no chapters found — " +
                    manga.url,
            )
        }
        return SMangaUpdate(details, chapterList)
    }

    private fun parseDetails(title: JSONObject, manga: SManga): SManga {
        val model = title.optJSONObject("model")
        val detail = model?.optJSONObject("detail")
        return SManga.create().also { created ->
            created.url = "/title/" +
                (title.optText("slug") ?: manga.url
                    .substringAfter("/title/"))
            created.title = title.optText("title") ?: manga.title
            created.thumbnail_url = coverUrl(
                title.optText("coverUrl"),
            ) ?: manga.thumbnail_url
            created.description = detail?.optText("synopsis_md")
            created.author = creditedAs(
                detail, "story", "story_and_art", "original_creator",
            )
            created.artist = creditedAs(
                detail, "art", "story_and_art",
            )
            created.genre = detail?.optJSONArray("terms")
                ?.let { terms ->
                    (0 until terms.length()).mapNotNull { i ->
                        val term = terms.optJSONObject(i)
                        if (term?.optBoolean("spoiler") == true) {
                            null
                        } else {
                            term?.optText("name")
                        }
                    }
                }
                ?.distinct()?.joinToString()
                ?.takeIf { it.isNotBlank() }
            created.status = when (
                detail?.optText("publication_status")
            ) {
                "releasing" -> SManga.ONGOING
                "completed" -> SManga.COMPLETED
                "hiatus" -> SManga.ON_HIATUS
                "cancelled" -> SManga.CANCELLED
                else -> SManga.UNKNOWN
            }
        }
    }

    private fun creditedAs(
        detail: JSONObject?,
        vararg roles: String,
    ): String? {
        val credits = detail?.optJSONArray("credits") ?: return null
        val names = mutableListOf<String>()
        for (i in 0 until credits.length()) {
            val credit = credits.optJSONObject(i) ?: continue
            if (credit.optText("role") in roles) {
                credit.optText("name")?.let { names += it }
            }
        }
        return names.distinct().joinToString()
            .takeIf { it.isNotBlank() }
    }

    private suspend fun parseChapters(
        first: JSONObject,
    ): List<SChapter> {
        val slug = first.optText("slug") ?: return emptyList()
        val model = first.optJSONObject("model") ?: return emptyList()
        val options = model.optJSONObject("options")
        val languageOptions = options?.optJSONArray("languages")
        // Languages to walk: this source's, or all of them.
        val languages = siteLanguage?.let { listOf(it) }
            ?: (0 until (languageOptions?.length() ?: 0))
                .mapNotNull { i ->
                    languageOptions?.optJSONObject(i)
                        ?.optText("language")
                }
                .distinct()
        val scope = model.optJSONObject("scope")
        val chapters = mutableListOf<Pair<Double, SChapter>>()
        for (language in languages) {
            // Best stream (numbering) for this language.
            var stream: String? = null
            var bestUnits = -1
            if (languageOptions != null) {
                for (i in 0 until languageOptions.length()) {
                    val option = languageOptions.optJSONObject(i)
                        ?: continue
                    if (option.optText("language") != language) {
                        continue
                    }
                    val units = option.optInt("readableUnits", 0)
                    if (units > bestUnits) {
                        bestUnits = units
                        stream = option.optText("streamId")
                    }
                }
            }
            var page = if (
                scope?.optText("language") == language &&
                scope?.optText("streamId") == stream
            ) {
                first
            } else {
                titleView(slug, language, stream, null)
            }
            while (true) {
                val pageModel = page.optJSONObject("model")
                val rows = pageModel?.optJSONObject("list")
                    ?.optJSONObject("rows")
                    ?: throw IOException(
                        "Bab tidak tersedia / chapters " +
                            "unavailable — $slug",
                    )
                val groupNames = mutableMapOf<String, String>()
                val groups = pageModel?.optJSONObject("options")
                    ?.optJSONArray("groups")
                if (groups != null) {
                    for (i in 0 until groups.length()) {
                        val group = groups.optJSONObject(i)
                            ?: continue
                        val id = group.optText("id") ?: continue
                        val groupName = group.optText("name")
                            ?: continue
                        groupNames[id] = groupName
                    }
                }
                val items = rows.optJSONArray("items")
                if (items != null) {
                    for (i in 0 until items.length()) {
                        val row = items.optJSONObject(i)
                            ?: continue
                        chapters += rowChapters(
                            row, slug, groupNames,
                        )
                    }
                }
                val next = rows.optText("nextCursor") ?: break
                page = titleView(slug, language, stream, next)
            }
        }
        return chapters
            .sortedByDescending { it.first }
            .map { it.second }
            .distinctBy { it.url }
    }

    private fun rowChapters(
        row: JSONObject,
        slug: String,
        groupNames: Map<String, String>,
    ): List<Pair<Double, SChapter>> {
        val label = row.optText("label") ?: return emptyList()
        val title = row.optText("title")
        val name = if (
            title.isNullOrBlank() ||
            title.equals(label, ignoreCase = true)
        ) {
            label
        } else {
            "$label: $title"
        }
        val number = if (row.isNull("number")) {
            -1f
        } else {
            row.optDouble("number", -1.0).toFloat()
        }
        val storyOrder = row.optDouble("storyOrder", 0.0)
        val candidates = row.optJSONObject("selection")
            ?.optJSONArray("candidates")
            ?: return emptyList()
        val result = mutableListOf<Pair<Double, SChapter>>()
        for (i in 0 until candidates.length()) {
            val release = candidates.optJSONObject(i) ?: continue
            val releaseId = release.optText("id") ?: continue
            val groups = mutableListOf<String>()
            val groupIds = release.optJSONArray("groupIds")
            if (groupIds != null) {
                for (j in 0 until groupIds.length()) {
                    groupIds.optText(j)?.let { id ->
                        groupNames[id]?.let { groups += it }
                    }
                }
            }
            if (groups.isEmpty() &&
                release.optText("releaseKind") == "official"
            ) {
                groups += "Official"
            }
            val releaseLang = release.optText("language")
            val scanlator = when {
                siteLanguage != null -> groups
                groups.isEmpty() -> listOfNotNull(
                    releaseLang?.uppercase(Locale.ROOT),
                )
                else -> listOf(
                    "${releaseLang?.uppercase(Locale.ROOT)} - " +
                        groups.joinToString(),
                )
            }
            result += storyOrder to SChapter.create().also { chapter ->
                chapter.url = "/read/$slug/$releaseId"
                chapter.name = name
                chapter.chapter_number = number
                chapter.date_upload = parseDate(
                    release.optText("readableAt"),
                )
                chapter.scanlator = scanlator.joinToString()
                    .takeIf { it.isNotBlank() }
            }
        }
        return result
    }

    private suspend fun titleView(
        slug: String,
        language: String?,
        stream: String?,
        cursor: String?,
    ): JSONObject {
        val input = JSONObject()
            .put("slug", slug)
            .put("chapters", "all")
            .put("order", "desc")
        language?.let { input.put("lang", it) }
        stream?.let { input.put("stream", it) }
        cursor?.let { input.put("cc", it) }
        return rpc("account/titleView", input)
    }

    override suspend fun getPageList(
        chapter: SChapter,
    ): List<Page> {
        val parts = chapter.url.removePrefix("/read/")
            .split('/')
        if (parts.size != 2) {
            throw IOException(
                "Bab lama, refresh daftar bab / old chapter, " +
                    "refresh the chapter list — ${chapter.url}",
            )
        }
        var (slug, releaseId) = parts
        var view = readerView(slug, releaseId)
        // Renamed title: answer carries the new slug only.
        view.optText("slug")?.takeIf { it != slug }?.let {
            slug = it
            view = readerView(slug, releaseId)
        }
        val pages = view.optJSONObject("bootstrap")
            ?.optJSONObject("manifest")
            ?.optJSONArray("pages")
            ?: throw IOException(
                "Halaman tidak tersedia, refresh daftar bab / " +
                    "pages unavailable, refresh the chapter " +
                    "list — ${chapter.url}",
            )
        val urls = mutableListOf<String>()
        for (i in 0 until pages.length()) {
            val url = pages.optJSONObject(i)?.optText("url")
                ?: continue
            urls += if (url.startsWith("http")) {
                url
            } else {
                baseUrl + url
            }
        }
        if (urls.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images " +
                    "found — ${chapter.url}",
            )
        }
        return urls.mapIndexed { index, url ->
            Page(index, "", url)
        }
    }

    private suspend fun readerView(
        slug: String,
        releaseId: String,
    ): JSONObject = rpc(
        "account/readerView",
        JSONObject()
            .put("slug", slug)
            .put("releaseId", releaseId),
    )

    override fun getMangaUrl(manga: SManga): String =
        baseUrl + manga.url

    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    // Adult covers are paths on the main host; without a width
    // parameter there is no cover at all.
    private fun coverUrl(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val absolute = if (raw.startsWith("http")) {
            raw
        } else {
            baseUrl + raw
        }
        return if (absolute.contains("?")) {
            "$absolute&w=480"
        } else {
            "$absolute?w=480"
        }
    }

    private fun parseDate(value: String?): Long {
        if (value.isNullOrBlank()) return 0L
        // 2026-12-28T12:00:00.000Z / +00:00 variants.
        val cleaned = value.replace(Regex("\\.\\d+"), "")
            .replace("+00:00", "Z")
        return try {
            SimpleDateFormat(
                "yyyy-MM-dd'T'HH:mm:ss'Z'",
                Locale.ROOT,
            ).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.parse(cleaned)?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    private suspend fun rpc(
        method: String,
        input: JSONObject,
    ): JSONObject {
        confirmAge()
        val body = JSONObject().put("json", input).toString()
            .toRequestBody(JSON_MEDIA)
        val text = try {
            client.newCall(
                POST("$baseUrl/api/rpc/$method", headers, body),
            ).awaitSuccessRetry().use { it.body.string() }
        } catch (e: IOException) {
            if (e.message?.contains("HTTP 403") == true ||
                e.message?.contains("HTTP 503") == true
            ) {
                throw cloudflareError(e)
            }
            throw e
        } catch (e: Exception) {
            throw IOException(
                "HTTP gagal / request failed: ${e.message} — " +
                    "$baseUrl/api/rpc/$method",
                e,
            )
        }
        if (text.contains("<title>Just a moment", true)) {
            throw cloudflareError(null)
        }
        val json = try {
            JSONObject(text)
        } catch (e: Exception) {
            throw IOException(
                "Jawaban situs tidak dikenal / unexpected " +
                    "site response — $baseUrl/api/rpc/$method",
                e,
            )
        }
        return json.optJSONObject("json") ?: json
    }

    // The age statement guests must give before adult titles
    // show; kept in a cookie for 180 days. Best effort only.
    private suspend fun confirmAge() {
        try {
            val url = okhttp3.HttpUrl.Builder()
                .scheme("https").host("onisaga.com").build()
            val hasCookie = client.cookieJar
                .loadForRequest(url)
                .any { it.name == AGE_COOKIE }
            if (hasCookie) return
            val form = FormBody.Builder()
                .add("action", "confirm")
                .add("next", "/")
                .build()
            client.newBuilder().followRedirects(false).build()
                .newCall(
                    POST("$baseUrl/api/age-confirmation", headers, form),
                ).awaitSuccessRetry().close()
        } catch (e: Exception) {
            // Listing still works for non-adult titles.
        }
    }

    private fun cloudflareError(cause: Exception?) = IOException(
        "Request extension ditolak situs (403/503), belum tentu " +
            "Cloudflare — coba muat ulang; bila WebView normal " +
            "tanpa verifikasi, laporkan sebagai bug extension: " +
            baseUrl,
        cause,
    )

    companion object {
        private const val PAGE_SIZE = 42
        private const val AGE_COOKIE =
            "__Host-onisaga.age_confirmed"
        private val JSON_MEDIA =
            "application/json".toMediaType()
    }
}
