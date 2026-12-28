package eu.kanade.tachiyomi.multisrc.lunarmanga

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.multisrc.hostlock.optText

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Headers
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Lunar Manga (https://lunarx.cz) dedicated parser, 28 Dec 2026.
 *
 * User screenshot: Terbaru "no titles parsed", last error HTTP 404
 * /series/?page=1. Lunar is a Next.js app, not a WordPress theme,
 * so the generic engine's probing finds nothing.
 *
 * Verified live 28 Dec 2026 via impit_tls + phone proxy (the site
 * is very slow from the VM egress, fast via an Indonesian IP):
 *  - Browse/search: GET https://api.lunarx.cz/api/manga/search
 *    ?page=N&sort=popular|latest&language=<lang>&query=<q>
 *    -> {manga: [{slug, title, cover_url, ...}], total_pages}.
 *    "q" is ignored; the search parameter is "query".
 *  - Detail: GET /api/manga/title/<slug> -> {manga: {...}};
 *    genres/themes/translated_languages are stringified JSON.
 *  - Chapters: GET /api/manga/<slug>?language=<lang> -> {data:
 *    [{chapter, chapter_number, chapter_title, language,
 *    uploaded_at, is_coming_soon}]}.
 *  - Reader: GET /api/manga/<slug>/<chapter>?language=<lang>
 *    returns data.images, but those URLs are honeypots (verified
 *    HTTP 404) and the real pages are sealed in data.session_data
 *    behind the site's anti-bot unpacking. We do not bypass that;
 *    the reader errors honestly and points at WebView instead of
 *    showing fake pages. If the site ever serves plain images
 *    (no session_data), they are used as-is.
 * versionId = 2, host-locked, own icon.
 */
abstract class LunarMangaSource(
    override val lang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "Lunar Manga"
    override val baseUrl = "https://lunarx.cz"
    override val supportsLatest = true
    override val versionId = 2

    private val apiUrl = "https://api.lunarx.cz"

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getPopularManga(page: Int): MangasPage =
        search(page, "", "popular")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        search(page, "", "latest")

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage = search(page, query, "latest")

    private suspend fun search(
        page: Int,
        query: String,
        sort: String,
    ): MangasPage {
        val url = buildString {
            append(apiUrl).append("/api/manga/search?page=").append(page)
            append("&sort=").append(sort)
            if (lang != "all") append("&language=").append(lang)
            if (query.isNotBlank()) {
                append("&query=")
                    .append(URLEncoder.encode(query.trim(), "UTF-8"))
            }
        }
        val json = fetchJson(url)
        val mangas = parseMangaArray(json.optJSONArray("manga"))
        if (mangas.isEmpty() && page == 1 && query.isBlank()) {
            throw IOException("Daftar kosong / empty list — $name")
        }
        val totalPages = json.optInt("total_pages", page)
        return MangasPage(mangas, page < totalPages)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val slug = manga.url.substringAfterLast("/")
        val details = if (fetchDetails) {
            val item = fetchJson("$apiUrl/api/manga/title/$slug")
                .optJSONObject("manga")
                ?: throw IOException(
                    "Seri tidak ditemukan / series not found — ${manga.url}",
                )
            SManga.create().also { created ->
                created.url = manga.url
                created.title = item.optText("title") ?: manga.title
                created.thumbnail_url = item.optText("cover_url")
                    ?.takeIf { it.startsWith("http") } ?: manga.thumbnail_url
                created.author = item.optText("author")
                created.artist = item.optText("artist")
                created.description = item.optText("description")
                created.genre = parseStringifiedArray(item.optText("genres"))
                created.status = when (
                    item.optText("publication_status")?.lowercase(Locale.ROOT)
                ) {
                    "ongoing" -> SManga.ONGOING
                    "completed", "complete" -> SManga.COMPLETED
                    "hiatus", "on hiatus" -> SManga.ON_HIATUS
                    "cancelled", "canceled", "dropped" -> SManga.CANCELLED
                    else -> SManga.UNKNOWN
                }
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val url = buildString {
                append(apiUrl).append("/api/manga/").append(slug)
                if (lang != "all") append("?language=").append(lang)
            }
            val data = fetchJson(url).optJSONArray("data")
            val parsed = mutableListOf<SChapter>()
            if (data != null) {
                for (i in 0 until data.length()) {
                    val item = data.optJSONObject(i) ?: continue
                    if (item.optBoolean("is_coming_soon", false)) continue
                    val chapter = item.optText("chapter") ?: continue
                    val chapterLang = item.optText("language") ?: lang
                    val title = item.optText("chapter_title")
                        ?: "Chapter $chapter"
                    parsed += SChapter.create().also { created ->
                        created.url = "/manga/$slug/$chapter" +
                            "?language=$chapterLang"
                        created.name = if (lang == "all") {
                            "$title [$chapterLang]"
                        } else {
                            title
                        }
                        val sub = item.optText("chapter_subnumber")
                        created.chapter_number =
                            if (sub.isNullOrBlank()) {
                                item.optDouble("chapter_number", -1.0).toFloat()
                            } else {
                                "$chapter.$sub".toFloatOrNull() ?: -1f
                            }
                        created.date_upload =
                            parseDate(item.optText("uploaded_at"))
                    }
                }
            }
            parsed.distinctBy { it.url }
                .sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException(
                "Tidak ada bab ditemukan / no chapters found — ${manga.url}",
            )
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        // chapter.url = /manga/<slug>/<chapter>?language=<lang>
        val path = chapter.url.substringBefore("?")
        val chapterLang = chapter.url.substringAfter("language=", lang)
            .substringBefore("&")
        val slugChapter = path.removePrefix("/manga/")
        val json = fetchJson(
            "$apiUrl/api/manga/$slugChapter?language=$chapterLang",
        )
        val data = json.optJSONObject("data")
            ?: throw IOException(
                "Bab tidak ditemukan / chapter not found — ${chapter.url}",
            )
        // Real pages are sealed in session_data behind the site's
        // anti-bot unpacking; data.images are honeypot URLs that
        // 404 (verified 28 Dec 2026). Error honestly, point at
        // WebView, never show fake pages.
        if (!data.optText("session_data").isNullOrBlank()) {
            throw IOException(
                "Situs melindungi halaman baca (anti-bot), extension " +
                    "tidak bisa membacanya — buka bab ini di WebView / " +
                    "site protects reader pages, open this chapter in " +
                    "WebView: $baseUrl$path",
            )
        }
        val images = data.optJSONArray("images")
        val urls = mutableListOf<String>()
        if (images != null) {
            for (i in 0 until images.length()) {
                images.optText(i)?.takeIf { it.startsWith("http") }
                    ?.let { urls += it }
            }
        }
        if (urls.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka chapter di WebView / open the chapter in " +
                    "WebView: $baseUrl$path",
            )
        }
        return urls.distinct().mapIndexed { index, url -> Page(index, "", url) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url.substringBefore("?")

    private fun parseMangaArray(array: JSONArray?): List<SManga> {
        if (array == null) return emptyList()
        val mangas = mutableListOf<SManga>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val slug = item.optText("slug") ?: continue
            val title = item.optText("title") ?: continue
            mangas += SManga.create().also { manga ->
                manga.title = title
                manga.url = "/manga/$slug"
                manga.thumbnail_url = item.optText("cover_url")
                    ?.takeIf { it.startsWith("http") }
                manga.genre = parseStringifiedArray(item.optText("genres"))
            }
        }
        return mangas.distinctBy { it.url }
    }

    /** genres arrives as a stringified JSON array: "[\"Action\",...]". */
    private fun parseStringifiedArray(value: String?): String? {
        if (value.isNullOrBlank()) return null
        return try {
            val array = JSONArray(value)
            val items = mutableListOf<String>()
            for (i in 0 until array.length()) {
                array.optText(i)?.let { items += it }
            }
            items.distinct().joinToString().takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            value.takeIf { !it.startsWith("[") }
        }
    }

    private fun parseDate(value: String?): Long {
        if (value.isNullOrBlank()) return 0L
        // 2026-10-26T05:45:44.351+00:00
        val cleaned = value.substringBefore(".") + "Z"
        return try {
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT)
                .apply { timeZone = TimeZone.getTimeZone("UTC") }
                .parse(cleaned)?.time ?: 0L
        } catch (e: Exception) {
            0L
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
}
