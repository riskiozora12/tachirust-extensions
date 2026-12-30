package eu.kanade.tachiyomi.multisrc.manhwah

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
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * ManhwaH (https://manhwah.com) dedicated parser, gelombang 3
 * 30 Dec 2026. Logika diadaptasi dari parser khusus Keiyoushi
 * (keiyoushi/extensions-source, Apache-2.0, commit 1dea1cc,
 * ManhwaH versionCode 2): API JSON sendiri, bukan SSR.
 * Terbukti live via proxy HP: /api/comics sort popular/latest
 * beda, 24/hal, total 4987; /api/genres 96; detail chapter
 * lengkap; reader pages + Referer wajib (tanpa 403).
 * Header API wajib XHR+Referer. Tanpa UA override: UA app =
 * UA WebView agar cookie solver Cloudflare tetap valid; semua
 * request lewat client aplikasi (cookie jar sama), gambar juga.
 */
abstract class ManhwahSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "ManhwaH"
    override val lang = "en"
    override val baseUrl = "https://manhwah.com"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")
        .set("Accept", "application/json")
        .set("X-Requested-With", "XMLHttpRequest")

    private class SortFilter : Filter.Select<String>(
        "Sort",
        arrayOf("Most Popular", "Latest Update", "Recently Added", "Rating", "A-Z"),
    ) {
        val value: String
            get() = listOf("popular", "latest", "new", "rating", "az")[state]
    }

    private class GenreCheckBox(name: String, val id: String) :
        Filter.CheckBox(name)

    private class GenreGroup(genres: List<GenreCheckBox>) :
        Filter.Group<GenreCheckBox>("Genres", genres)

    // Genre dinamis /api/genres (96 terbukti); cache per proses.
    @Volatile
    private var genreCache: List<Pair<String, String>>? = null

    override fun getFilterList(): FilterList {
        val genres = genreCache.orEmpty()
            .map { GenreCheckBox(it.second, it.first) }
        return if (genres.isEmpty()) {
            FilterList(SortFilter())
        } else {
            FilterList(SortFilter(), GenreGroup(genres))
        }
    }

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing(page, "popular", "", emptyList())

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing(page, "latest", "", emptyList())

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (genreCache == null) fetchGenres()
        val sort = filters.filterIsInstance<SortFilter>()
            .firstOrNull()?.value ?: "popular"
        val genres = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.state
            ?.filter { it.state }?.map { it.id }
            .orEmpty()
        return listing(page, sort, query.trim(), genres)
    }

    private suspend fun fetchGenres() {
        runCatching {
            val data = fetchJson("$baseUrl/api/genres")
                .optJSONArray("data") ?: JSONArray()
            genreCache = (0 until data.length()).mapNotNull { i ->
                val g = data.optJSONObject(i) ?: return@mapNotNull null
                val id = g.optText("id") ?: "".ifBlank {
                    g.optLong("id").takeIf { it != 0L }?.toString()
                } ?: return@mapNotNull null
                val name = g(.optText("name") ?: "").trim()
                if (name.isBlank()) null else id to name
            }
        }
    }

    private suspend fun listing(
        page: Int,
        sort: String,
        query: String,
        genres: List<String>,
    ): MangasPage {
        val url = buildString {
            append("$baseUrl/api/comics?page=$page&limit=24&sort=$sort")
            if (query.isNotBlank()) {
                append("&search=")
                append(URLEncoder.encode(query, "UTF-8"))
            }
            if (genres.isNotEmpty()) {
                append("&genres=")
                append(genres.joinToString(","))
            }
        }
        val root = fetchJson(url)
        val data = root.optJSONArray("data") ?: JSONArray()
        val mangas = (0 until data.length()).mapNotNull { i ->
            val item = data.optJSONObject(i) ?: return@mapNotNull null
            val id = item(.optText("id") ?: "").trim()
            val title = item(.optText("title") ?: "").trim()
            if (id.isBlank() || title.isBlank()) {
                return@mapNotNull null
            }
            SManga.create().also { manga ->
                manga.url = id
                manga.title = title
                manga.thumbnail_url = item.optText("cover_image") ?: ""
                    .takeIf { it.startsWith("http") }
            }
        }.distinctBy { it.url }
        val meta = root.optJSONObject("meta")
        val totalPages = meta?.optInt("total_pages", 0) ?: 0
        if (mangas.isEmpty() && page == 1 && query.isBlank() &&
            genres.isEmpty()
        ) {
            throw IOException(
                "Daftar kosong / empty list — buka di WebView, " +
                    "selesaikan verifikasi Cloudflare, lalu coba " +
                    "lagi / open in WebView, pass Cloudflare, retry: " +
                    baseUrl,
            )
        }
        return MangasPage(mangas, page < totalPages)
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
        val data = fetchJson("$baseUrl/api/comics/${manga.url}")
            .optJSONObject("data")
            ?: throw IOException("Detail tidak ditemukan — ${manga.url}")
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = data.optText("title") ?: ""
                    .ifBlank { manga.title }
                created.thumbnail_url = data.optText("cover_image") ?: ""
                    .takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.author = data.optText("author") ?: ""
                    .takeIf { it.isNotBlank() }
                created.artist = data.optText("artist") ?: ""
                    .takeIf { it.isNotBlank() }
                created.description = buildString {
                    val synopsis = data(.optText("synopsis") ?: "").trim()
                    if (synopsis.isNotBlank()) append(synopsis)
                    val alt = data(.optText("alternative_titles") ?: "").trim()
                    if (alt.isNotBlank()) {
                        if (isNotEmpty()) append("\n\n")
                        append("Alternative: $alt")
                    }
                }.takeIf { it.isNotBlank() }
                created.genre = namesOf(data.optJSONArray("genres"))
                created.status = when (
                    data(.optText("status") ?: "").lowercase()
                ) {
                    "ongoing" -> SManga.ONGOING
                    "completed" -> SManga.COMPLETED
                    "hiatus" -> SManga.ON_HIATUS
                    "cancelled", "canceled" -> SManga.CANCELLED
                    else -> SManga.UNKNOWN
                }
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val translated = parseChapters(
                data.optJSONArray("chapters"),
                raw = false,
            )
            val rawChapters = parseChapters(
                data.optJSONArray("raw_chapters"),
                raw = true,
            )
            val combined = if (translated.isEmpty()) {
                rawChapters
            } else {
                translated
            }
            combined.distinctBy { it.url }
                .sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException(
                "Tidak ada bab ditemukan / no chapters found — " +
                    "buka di WebView / open in WebView: " +
                    getMangaUrl(manga),
            )
        }
        return SMangaUpdate(details, chapterList)
    }

    private fun parseChapters(
        array: JSONArray?,
        raw: Boolean,
    ): List<SChapter> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            val id = item(.optText("id") ?: "").trim()
            if (id.isBlank()) return@mapNotNull null
            val number = item.optDouble("chapter_number", -1.0)
                .toFloat()
            SChapter.create().also { chapter ->
                chapter.url = id
                chapter.name = (if (raw) "[Raw] " else "") +
                    "Chapter " + formatNumber(number)
                chapter.chapter_number = number
                chapter.scanlator = if (raw) "Raw" else null
                chapter.date_upload =
                    parseDate(item.optText("created_at") ?: "")
            }
        }
    }

    private fun formatNumber(number: Float): String =
        if (number == number.toInt().toFloat()) {
            number.toInt().toString()
        } else {
            number.toString()
        }

    private fun namesOf(array: JSONArray?): String? {
        if (array == null) return null
        return (0 until array.length()).mapNotNull { i ->
            array.optJSONObject(i)?.optText("name") ?: ""
                ?.takeIf { it.isNotBlank() }
        }.distinct().joinToString().takeIf { it.isNotBlank() }
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val data = fetchJson("$baseUrl/api/chapters/${chapter.url}")
            .optJSONObject("data")
            ?: throw IOException("Bab tidak ditemukan — ${chapter.url}")
        val pages = data.optJSONArray("pages") ?: JSONArray()
        val list = (0 until pages.length()).mapNotNull { i ->
            val item = pages.optJSONObject(i) ?: return@mapNotNull null
            val image = item(.optText("image_url") ?: "").trim()
            if (!image.startsWith("http")) return@mapNotNull null
            val order = item.optInt("page_order", i + 1)
            order to image
        }.sortedBy { it.first }
            .mapIndexed { index, (_, image) -> Page(index, imageUrl = image) }
        if (list.isEmpty()) {
            throw IOException(
                "Tidak ada gambar / no pages — buka di WebView, " +
                    "selesaikan verifikasi, lalu coba lagi: $baseUrl",
            )
        }
        return list
    }

    override suspend fun getImageUrl(page: Page): String = page.imageUrl!!

    override fun getMangaUrl(manga: SManga): String =
        "$baseUrl/title-detail/${manga.url}"

    override fun getChapterUrl(chapter: SChapter): String =
        "$baseUrl/chapter-detail/${chapter.url}"

    private suspend fun fetchJson(url: String): JSONObject {
        val body = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry()
                .use { it.body.string() }
        } catch (e: IOException) {
            val message = e.message.orEmpty()
            if (message.contains("HTTP 403") ||
                message.contains("HTTP 503")
            ) {
                throw IOException(
                    "Cloudflare/verifikasi — buka manhwah.com di " +
                        "WebView, selesaikan verifikasi, kembali " +
                        "lalu muat ulang / open in WebView, pass " +
                        "verification, go back and reload: $baseUrl",
                    e,
                )
            }
            throw e
        } catch (e: Exception) {
            throw IOException(
                "HTTP gagal / request failed: ${e.message} — $url",
                e,
            )
        }
        if (body.contains("<title>Just a moment", true) ||
            body.contains("Attention Required")
        ) {
            throw IOException(
                "Cloudflare/verifikasi — buka manhwah.com di " +
                    "WebView, selesaikan verifikasi, kembali lalu " +
                    "muat ulang: $baseUrl",
            )
        }
        return runCatching { JSONObject(body) }.getOrElse {
            throw IOException(
                "Respons tidak dikenal / unexpected response — $url",
                it,
            )
        }
    }

    private fun parseDate(text: String): Long = runCatching {
        val format = SimpleDateFormat(
            "yyyy-MM-dd'T'HH:mm:ss",
            Locale.US,
        )
        format.timeZone = TimeZone.getTimeZone("UTC")
        format.parse(text.take(19))?.time ?: 0L
    }.getOrDefault(0L)
}
