package eu.kanade.tachiyomi.multisrc.mangaball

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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Manga Ball (https://mangaball.net) dedicated parser, 29 Dec 2026.
 *
 * User screenshot: Terbaru empty. All 42 language modules pointed
 * at the generic engine, which probes WordPress routes
 * (WordPress route -> 404); mangaball.net is a Next.js site with
 * its own JSON API. Logic adapted from the upstream Keiyoushi
 * Manga Ball parser (Apache-2.0), verified live via impit_tls +
 * phone proxy (VM egress times out, plain curl hits Cloudflare
 * WAF 403 on the API):
 *  - Latest: GET /api/v1/title/search-advanced?sort_by=lastupdate
 *    Popular: sort_by=views, search adds keyword=<query>; all
 *    with page/limit=24 and chapterLanguage=<site langs of this
 *    module>. Live: 24 cards, pagination total_pages 6693,
 *    search "reborn rich" 3 results.
 *  - Detail: GET /api/v1/title/detail/<id> (Reborn Rich ongoing,
 *    author/tags/description, cover on
 *    bulbasaur.poke-black-and-white.net/covers/ HTTP 200).
 *  - Chapters: POST /api/v1/chapter/chapter-listing-by-title-id
 *    with a bare "application/json" body (a String body makes
 *    OkHttp append "; charset=utf-8", which the API rejects
 *    with HTTP 400 - upstream note). 1784 chapters all languages,
 *    filtered to this module's site langs (497 en, Ch.244).
 *  - Reader: GET /api/v1/chapter-detail?chapter_id=<id> ->
 *    data.chapter.pages[] (95 pages verified, image HTTP 200).
 * Manga URL stores /title-detail/<id> (the id the chapter POST
 * needs; slugs are sometimes UUIDs), chapter URL stores
 * /chapter-detail/<chapter id>, matching the site's own paths.
 * Cover priority mirrors the site: image.cover.path (backslash
 * normalised, covers CDN prefix), then file/cdn_* fallbacks.
 * No desktop UA override: app/WebView mobile UA stays, so a
 * WebView Cloudflare clearance remains valid for the API.
 * Genre filter added 29 Dec 2026 (user screenshot: no genre
 * in filter sheet): TriState over the site genre group.
 * versionId = 2, host-locked, own icon per module.
 */
open class MangaBallSource(override val lang: String) : HttpSource() {
    init { HostLock.verify() }

    override val name = "Manga Ball"
    override val baseUrl = "https://mangaball.net"
    override val supportsLatest = true
    override val versionId = 2

    // Site chapter-language codes for this module (upstream map).
    private val siteLangs: List<String>
        get() = when (lang) {
            "ca" -> listOf("ca", "ca-ad", "ca-es", "ca-fr", "ca-it", "ca-pt")
            "es" -> listOf("es", "es-ar", "es-mx", "es-es", "es-la", "es-419")
            "is" -> listOf("ib", "ib-is", "is")
            "it" -> listOf("it", "it-it")
            "ja" -> listOf("ja", "jp")
            "kn" -> listOf("kn", "kn-in", "kn-my", "kn-sg", "kn-tw")
            "ko" -> listOf("ko", "kr")
            "ml" -> listOf("ml", "ml-in", "ml-my", "ml-sg", "ml-tw")
            "nl" -> listOf("nl", "nl-be")
            "pt-BR" -> listOf("pt-br", "pt-pt")
            "sr" -> listOf("sr", "sr-cyrl")
            "th" -> listOf("th", "th-hk", "th-kh", "th-la", "th-my", "th-sg")
            "zh" -> listOf("zh", "zh-cn", "zh-hk", "zh-mo", "zh-sg", "zh-tw", "cn")
            else -> listOf(lang)
        }

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept", "application/json")
        .set("X-Requested-With", "XMLHttpRequest")

    override suspend fun getPopularManga(page: Int): MangasPage =
        searchAdvanced(page, "views", "")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        searchAdvanced(page, "lastupdate", "")

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage = searchAdvanced(
        page,
        filters.filterIsInstance<SortFilter>().firstOrNull()?.value
            ?: if (query.isBlank()) "lastupdate" else null,
        query.trim(),
        filters,
    )

    override fun getFilterList(): FilterList =
        FilterList(SortFilter(), StatusFilter(), GenreGroup())


    private class SortFilter : Filter.Select<String>(
        "Urutan",
        arrayOf("Terbaru", "Populer", "Rating", "Seri Baru", "A-Z"),
    ) {
        val value: String get() = arrayOf("lastupdate", "views", "rating", "created_at", "name")[state]
    }

    private class StatusFilter : Filter.Select<String>(
        "Status",
        arrayOf("Semua", "Ongoing", "Completed"),
    ) {
        val value: String get() = arrayOf("", "ongoing", "completed")[state]
    }
    private class GenreFilter(name: String, val tagId: String) :
        Filter.TriState(name)

    private class GenreGroup : Filter.Group<GenreFilter>(
        "Genre",
        GENRES.map { (name, id) -> GenreFilter(name, id) },
    )

    private suspend fun searchAdvanced(
        page: Int,
        sortBy: String?,
        query: String,
        filters: FilterList = FilterList(),
    ): MangasPage {
        val url = buildString {
            append("$baseUrl/api/v1/title/search-advanced")
            append("?page=$page&limit=24")
            if (sortBy != null) {
                append("&sort_by=$sortBy&sort_order=desc")
            }
            append("&tag_mode=AND&adult_mode=all")
            append("&chapterLanguage=")
            append(siteLangs.joinToString(","))
            if (query.isNotBlank()) {
                append("&keyword=")
                append(URLEncoder.encode(query, "UTF-8"))
            }
            val genreGroup = filters.filterIsInstance<GenreGroup>()
                .firstOrNull()
            val included = genreGroup?.state
                ?.filter { it.state == Filter.TriState.STATE_INCLUDE }
                ?.map { it.tagId }.orEmpty()
            val excluded = genreGroup?.state
                ?.filter { it.state == Filter.TriState.STATE_EXCLUDE }
                ?.map { it.tagId }.orEmpty()
            if (included.isNotEmpty()) {
                append("&tags=")
                append(included.joinToString(","))
            }
            if (excluded.isNotEmpty()) {
                append("&exclude_tags=")
                append(excluded.joinToString(","))
            }
            val status = filters.filterIsInstance<StatusFilter>()
                .firstOrNull()?.value.orEmpty()
            if (status.isNotBlank()) append("&status=$status")
        }
        val root = fetchJson(url)
        val data = root.optJSONArray("data") ?: JSONArray()
        val mangas = (0 until data.length()).mapNotNull { index ->
            val item = data.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optText("id") ?: return@mapNotNull null
            val title = item.optText("name") ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = "/title-detail/$id"
                manga.thumbnail_url = coverUrl(item.optJSONObject("image"))
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && query.isBlank()) {
            throw IOException(
                "Tidak ada judul / no titles — buka dalam WebView " +
                    "untuk verifikasi / open in WebView: $baseUrl/",
            )
        }
        val pagination = root.optJSONObject("pagination")
        val hasNext = pagination != null &&
            pagination.optInt("page", page) <
            pagination.optInt("total_pages", page)
        return MangasPage(mangas, hasNext)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        // Stored URL is /title-detail/<id>; older generic entries
        // may carry a slug, which the detail endpoint also takes.
        val idOrSlug = manga.url.substringAfterLast('/')
            .substringBefore('?')
        val data = fetchJson("$baseUrl/api/v1/title/detail/$idOrSlug")
            .optJSONObject("data")
            ?: throw IOException(
                "Judul tidak ditemukan / title not found — ${manga.url}",
            )
        val titleId = data.optText("id") ?: idOrSlug
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = "/title-detail/$titleId"
                created.title = data.optText("name") ?: manga.title
                created.thumbnail_url =
                    coverUrl(data.optJSONObject("image"))
                        ?: manga.thumbnail_url
                created.author = data.optJSONArray("author").names()
                created.artist = data.optJSONArray("artist").names()
                    ?: created.author
                created.genre = data.optJSONArray("tags").names()
                created.status = parseStatus(data.optText("status"))
                created.description = data.optJSONArray("description")
                    .texts().joinToString("\n\n").ifEmpty { null }
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            fetchChapters(titleId)
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    private suspend fun fetchChapters(titleId: String): List<SChapter> {
        val payload = JSONObject().put("title_id", titleId).toString()
        // ByteArray body: a String body makes OkHttp append
        // "; charset=utf-8" and this API rejects that with 400.
        val body = payload.encodeToByteArray().toRequestBody(JSON_MEDIA)
        val request = Request.Builder()
            .url("$baseUrl/api/v1/chapter/chapter-listing-by-title-id")
            .headers(headers)
            .post(body)
            .build()
        val root = try {
            val text = client.newCall(request).awaitSuccessRetry()
                .use { it.body.string() }
            JSONObject(text)
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException(
                "HTTP gagal / request failed: ${e.message}", e,
            )
        }
        val data = root.optJSONArray("data") ?: JSONArray()
        return (0 until data.length()).mapNotNull { index ->
            val item = data.optJSONObject(index) ?: return@mapNotNull null
            if (item.optText("lang") !in siteLangs) return@mapNotNull null
            val id = item.optText("id") ?: return@mapNotNull null
            val number = item.optDouble("number", Double.NaN)
            val volume = item.optDouble("volume", 0.0)
            val rawName = item.optText("name")?.trim().orEmpty()
            SChapter.create().also { chapter ->
                chapter.url = "/chapter-detail/$id"
                chapter.name = buildString {
                    if (volume > 0) {
                        append("Vol. ", formatNumber(volume), " ")
                    }
                    val numberText = if (number.isNaN()) {
                        null
                    } else {
                        formatNumber(number)
                    }
                    when {
                        numberText != null && rawName.contains(numberText) ->
                            append(rawName)
                        numberText != null -> {
                            append("Ch. ", numberText)
                            if (rawName.isNotEmpty()) append(" ", rawName)
                        }
                        rawName.isNotEmpty() -> append(rawName)
                        else -> append("Chapter")
                    }
                }
                if (!number.isNaN()) {
                    chapter.chapter_number = number.toFloat()
                }
                chapter.scanlator =
                    item.optJSONObject("group")?.optText("name")
                        ?: item.optText("group_name")
                chapter.date_upload =
                    parseIsoDate(item.optText("created_at"))
            }
        }.distinctBy { it.url }.sortedByDescending { it.chapter_number }
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val id = chapter.url.substringAfterLast('/')
            .substringBefore('?')
        val url = "$baseUrl/api/v1/chapter-detail?chapter_id=$id"
        val pages = fetchJson(url)
            .optJSONObject("data")
            ?.optJSONObject("chapter")
            ?.optJSONArray("pages")
            .texts()
            .distinct()
        if (pages.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "buka bab di WebView: ${getChapterUrl(chapter)}",
            )
        }
        return pages.mapIndexed { index, imageUrl ->
            Page(index, getChapterUrl(chapter), imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private fun coverUrl(image: JSONObject?): String? {
        if (image == null) return null
        val path = image.optJSONObject("cover")?.optText("path")
            ?.trim()?.replace('\\', '/')?.takeIf { it.isNotEmpty() }
        if (path != null) {
            return if (path.startsWith("http")) path else COVER_BASE + path
        }
        return listOf("file", "cdn_mangadex", "cdn_mangaupdate", "cdn_mangaupdates")
            .firstNotNullOfOrNull { image.optText(it) }
    }

    private fun formatNumber(value: Double): String =
        if (value % 1.0 == 0.0) {
            value.toLong().toString()
        } else {
            value.toString()
        }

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
        // API stamps look like 2026-12-28T21:25:55.658000 (UTC).
        val trimmed = text.substringBefore('.').substringBefore('Z')
        return runCatching {
            val format = SimpleDateFormat(
                "yyyy-MM-dd'T'HH:mm:ss",
                Locale.US,
            ).apply { timeZone = TimeZone.getTimeZone("UTC") }
            format.parse(trimmed)?.time ?: 0L
        }.getOrDefault(0L)
    }

    private fun JSONArray?.texts(): List<String> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { optText(it) }
    }

    private fun JSONArray?.names(): String? {
        if (this == null) return null
        return (0 until length()).mapNotNull { index ->
            optJSONObject(index)?.optText("name")
        }.distinct().joinToString().ifEmpty { null }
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
        // Site genre group (36 tags, ids from mangaball.net/genres
        // 29 Dec 2026). Live: tags=<id> filters (Action 16500 of
        // 160633 en), comma = AND (Action+Romance 3439),
        // exclude_tags=<id> excludes (144133 = total - Action).
        private val GENRES: List<Pair<String, String>> = listOf(
        "Action" to "685146c5f3ed681c80f257e3",
        "Adult" to "689371f0a943baf927094f03",
        "Adventure" to "685146c5f3ed681c80f257e6",
        "Boys' Love" to "685148ef15e8b86aae68e573",
        "Comedy" to "685146c5f3ed681c80f257e5",
        "Crime" to "685148da15e8b86aae68e51f",
        "Drama" to "685148cf15e8b86aae68e4dd",
        "Ecchi" to "6892a73ba943baf927094e37",
        "Fantasy" to "685146c5f3ed681c80f257ea",
        "Girls' Love" to "685148da15e8b86aae68e524",
        "Historical" to "685148db15e8b86aae68e527",
        "Horror" to "685148da15e8b86aae68e520",
        "Isekai" to "685146c5f3ed681c80f257e9",
        "Josei(W)" to "694cc2d9f8014f5e0a63ac73",
        "Magical Girls" to "6851490d15e8b86aae68e5d4",
        "Mature" to "68932d11a943baf927094e7b",
        "Mecha" to "6851490c15e8b86aae68e5d2",
        "Medical" to "6851494e15e8b86aae68e66e",
        "Mystery" to "685148d215e8b86aae68e4f4",
        "Philosophical" to "685148e215e8b86aae68e544",
        "Psychological" to "685148d715e8b86aae68e507",
        "Revenge" to "694cc2d9f8014f5e0a63ac75",
        "Romance" to "685148cf15e8b86aae68e4db",
        "Sci-Fi" to "685148cf15e8b86aae68e4da",
        "Shoujo(G)" to "694cc2d9f8014f5e0a63ac74",
        "Shounen Ai" to "689f0ab1f2e66744c6091524",
        "Slice of Life" to "685148d015e8b86aae68e4e3",
        "Smut" to "689371f2a943baf927094f04",
        "Sports" to "685148f515e8b86aae68e588",
        "Superhero" to "6851492915e8b86aae68e61c",
        "Thriller" to "685148d915e8b86aae68e51e",
        "Tragedy" to "685148db15e8b86aae68e529",
        "User Created" to "68932c3ea943baf927094e77",
        "Wuxia" to "6851490715e8b86aae68e5c3",
        "Yaoi" to "68932f68a943baf927094eaa",
        "Yuri" to "6896a885a943baf927094f66",
        )
        private val JSON_MEDIA = "application/json".toMediaType()
        private const val COVER_BASE =
            "https://bulbasaur.poke-black-and-white.net/covers/"
    }
}
