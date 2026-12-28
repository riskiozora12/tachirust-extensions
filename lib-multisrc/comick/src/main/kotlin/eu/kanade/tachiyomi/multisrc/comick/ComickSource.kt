package eu.kanade.tachiyomi.multisrc.comick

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
import org.jsoup.Jsoup
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Comick (Unoriginal) (https://comick.live) dedicated parser,
 * 28 Dec 2026.
 *
 * User screenshot: Terbaru "no titles parsed", last error HTTP 404
 * the series archive URL. comick.live is a custom Laravel/Alpine app; the
 * generic engine's WordPress probing finds nothing.
 *
 * Verified live 28 Dec 2026 via impit_tls + phone proxy:
 *  - Popular: GET /api/comics/top?day=30&type=follow -> data[]
 *    {title, slug, default_thumbnail} (50 items).
 *  - Latest: /home embeds <script id="sv-data"> JSON;
 *    data.recent_add[] {title, slug, full_image_path, created_at}
 *    is the truly newest-added list (20 items). The /api/search
 *    route is Cloudflare-challenged from the VM even via the phone
 *    proxy, so latest must not depend on it.
 *  - Search: GET /api/search?q=<q>&type=comic -> data[] +
 *    next_cursor. Challenged from the VM; on the phone it needs
 *    the WebView Cloudflare clearance (same UA), so a 403 gets an
 *    honest "solve in WebView" error instead of empty results.
 *    Item fields parsed defensively (default_thumbnail /
 *    full_image_path / md_covers[0].b2key).
 *  - Detail: /comic/<slug> embeds <script id="comic-data"> JSON
 *    {title, desc, status (1 ongoing, 2 completed, 3 cancelled,
 *    4 hiatus), md_comic_md_genres[].md_genres.name, authors[],
 *    artists[], default_thumbnail}.
 *  - Chapters: GET /api/comics/<slug>/chapter-list?page=N
 *    (60/page, pagination.last_page) data[] {hid, chap, title,
 *    lang, group_name[], created_at}; chapter URL =
 *    /comic/<slug>/<hid>-chapter-<chap>-<lang>. All languages
 *    (source lang = all); name carries lang + group.
 *  - Reader: GET /api/comics/<slug>/<hid>-chapter-<chap>-<lang>
 *    -> chapter.images[].url. Image CDN answers 403 without a
 *    Referer, 200 with Referer https://comick.live/ (verified).
 * versionId = 2, host-locked, own icon.
 */
abstract class ComickSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Comick (Unoriginal)"
    override val lang = "all"
    override val baseUrl = "https://comick.live"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    // Referer is load-bearing: the image CDN 403s without it.
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getPopularManga(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val json = fetchJson("$baseUrl/api/comics/top?day=30&type=follow")
        val mangas = parseComicArray(json.optJSONArray("data"))
        if (mangas.isEmpty()) {
            throw IOException("Daftar populer kosong / empty popular list — $name")
        }
        return MangasPage(mangas, false)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val html = fetchText("$baseUrl/home")
        val embedded = embeddedJson(html, "sv-data")
            ?: throw IOException(
                "Data terbaru tidak ditemukan / latest data not " +
                    "found — $baseUrl/home",
            )
        val recent = embedded.optJSONObject("data")
            ?.optJSONArray("recent_add")
        val mangas = parseComicArray(recent)
        if (mangas.isEmpty()) {
            throw IOException("Daftar terbaru kosong / empty latest list — $name")
        }
        return MangasPage(mangas, false)
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        // The search API is cursor-paged; the app asks by page
        // number, so only the first cursor page is reachable.
        if (page > 1) return MangasPage(emptyList(), false)
        val url = "$baseUrl/api/search?type=comic&q=" +
            URLEncoder.encode(query.trim(), "UTF-8")
        val json = try {
            fetchJson(url)
        } catch (e: IOException) {
            if (e.message?.contains("HTTP 403") == true) {
                throw IOException(
                    "Cloudflare menghalangi pencarian — buka " +
                        "$baseUrl/search di WebView, selesaikan " +
                        "verifikasi, lalu coba lagi / Cloudflare is " +
                        "blocking search — open $baseUrl/search in " +
                        "WebView, pass the check, then retry",
                    e,
                )
            }
            throw e
        }
        val mangas = parseComicArray(json.optJSONArray("data"))
        return MangasPage(mangas, false)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val slug = manga.url.removePrefix("/comic/").trim('/')
        val details = if (fetchDetails) {
            val html = fetchText(baseUrl + manga.url)
            val data = embeddedJson(html, "comic-data")
                ?: throw IOException(
                    "Detail tidak ditemukan / details not found — ${manga.url}",
                )
            SManga.create().also { created ->
                created.url = manga.url
                created.title = data.optText("title") ?: manga.title
                created.thumbnail_url = data.optText("default_thumbnail")
                    ?: manga.thumbnail_url
                created.description = data.optText("desc")
                    ?.replace(Regex("\\s+"), " ")?.trim()
                    ?.takeIf { it.isNotBlank() }
                created.author = names(data.optJSONArray("authors"))
                created.artist = names(data.optJSONArray("artists"))
                created.genre = data.optJSONArray("md_comic_md_genres")
                    ?.let { genres ->
                        (0 until genres.length()).mapNotNull { i ->
                            genres.optJSONObject(i)
                                ?.optJSONObject("md_genres")?.optText("name")
                        }
                    }?.distinct()?.joinToString()
                    ?.takeIf { it.isNotBlank() }
                created.status = when (data.optInt("status", 0)) {
                    1 -> SManga.ONGOING
                    2 -> SManga.COMPLETED
                    3 -> SManga.CANCELLED
                    4 -> SManga.ON_HIATUS
                    else -> SManga.UNKNOWN
                }
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            fetchChapters(slug)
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

    private suspend fun fetchChapters(slug: String): List<SChapter> {
        val chapters = mutableListOf<SChapter>()
        var page = 1
        var lastPage = 1
        while (page <= lastPage && page <= MAX_CHAPTER_PAGES) {
            val json = fetchJson(
                "$baseUrl/api/comics/$slug/chapter-list?page=$page",
            )
            lastPage = json.optJSONObject("pagination")
                ?.optInt("last_page", 1) ?: 1
            val data = json.optJSONArray("data") ?: break
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                val hid = item.optText("hid") ?: continue
                val chap = item.optText("chap") ?: continue
                val lang = item.optText("lang") ?: "en"
                val group = item.optJSONArray("group_name")
                    ?.optText(0)
                val title = item.optText("title")
                chapters += SChapter.create().also { chapter ->
                    chapter.url = "/comic/$slug/$hid-chapter-$chap-$lang"
                    chapter.name = buildString {
                        append("Chapter ").append(chap)
                        if (!title.isNullOrBlank()) append(" - ").append(title)
                        append(" [").append(lang).append("]")
                        if (!group.isNullOrBlank()) {
                            append(" (").append(group).append(")")
                        }
                    }
                    chapter.chapter_number = chap.toFloatOrNull() ?: -1f
                    chapter.date_upload = parseDate(item.optText("created_at"))
                    chapter.scanlator = group
                }
            }
            page++
        }
        return chapters.distinctBy { it.url }
            .sortedByDescending { it.chapter_number }
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        // chapter.url = /comic/<slug>/<hid>-chapter-<chap>-<lang>
        val parts = chapter.url.trim('/').split("/")
        if (parts.size != 3) {
            throw IOException("URL bab tidak dikenal / unknown chapter URL — ${chapter.url}")
        }
        val json = fetchJson("$baseUrl/api/comics/${parts[1]}/${parts[2]}")
        val images = json.optJSONObject("chapter")
            ?.optJSONArray("images")
        val urls = mutableListOf<String>()
        if (images != null) {
            for (i in 0 until images.length()) {
                val url = images.optJSONObject(i)?.optText("url")
                if (!url.isNullOrBlank() && url.startsWith("http")) {
                    urls += url
                }
            }
        }
        if (urls.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka chapter di WebView / open the chapter in " +
                    "WebView: $baseUrl${chapter.url}",
            )
        }
        return urls.distinct().mapIndexed { index, url -> Page(index, "", url) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun parseComicArray(array: JSONArray?): List<SManga> {
        if (array == null) return emptyList()
        val mangas = mutableListOf<SManga>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val slug = item.optText("slug") ?: continue
            val title = item.optText("title") ?: continue
            mangas += SManga.create().also { manga ->
                manga.title = title
                manga.url = "/comic/$slug"
                manga.thumbnail_url = item.optText("default_thumbnail")
                    ?: item.optText("full_image_path")
                    ?: item.optJSONArray("md_covers")?.optJSONObject(0)
                        ?.optText("b2key")
                        ?.let { "https://meo.comick.pictures/$it" }
            }
        }
        return mangas.distinctBy { it.url }
    }

    private fun names(array: JSONArray?): String? {
        if (array == null) return null
        val values = (0 until array.length()).mapNotNull { i ->
            array.optJSONObject(i)?.optText("name") ?: array.optText(i)
        }
        return values.distinct().joinToString().takeIf { it.isNotBlank() }
    }

    private fun embeddedJson(html: String, id: String): JSONObject? {
        val text = Jsoup.parse(html).selectFirst("script#$id")?.data()
            ?.takeIf { it.isNotBlank() } ?: return null
        return try {
            JSONObject(text)
        } catch (e: Exception) {
            null
        }
    }

    private fun parseDate(value: String?): Long {
        if (value.isNullOrBlank()) return 0L
        // 2026-12-22T13:18:01.000000Z
        val cleaned = value.substringBefore(".") + "Z"
        return try {
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT)
                .apply { timeZone = TimeZone.getTimeZone("UTC") }
                .parse(cleaned)?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    private suspend fun fetchText(url: String): String = try {
        client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    private suspend fun fetchJson(url: String): JSONObject {
        val body = fetchText(url)
        return try {
            JSONObject(body)
        } catch (e: Exception) {
            throw IOException(
                "Respons bukan JSON / response is not JSON — $url",
                e,
            )
        }
    }

    companion object {
        // 60 chapters/page; cap runaway pagination on huge series.
        private const val MAX_CHAPTER_PAGES = 100
    }
}
