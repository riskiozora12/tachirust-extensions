package eu.kanade.tachiyomi.multisrc.mangago

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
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
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Locale

/**
 * Mangago (https://www.mangago.me) dedicated parser, gelombang 3
 * 30 Dec 2026. Logika diadaptasi dari parser khusus Keiyoushi
 * (keiyoushi/extensions-source, Apache-2.0, commit 1dea1cc,
 * Mangago versionCode 47). Terbukti live via proxy HP: popular
 * /genre/all/ 48/hal != latest /list/latest/all/ 44/hal, search
 * /r/l_search 10/hal, genre dinamis 36, chapter tabel lengkap
 * terbaru-dulu, reader imgsrcs AES + tile descrambler.
 * Tanpa UA override (UA app = WebView, cookie solver valid);
 * semua request + gambar lewat client aplikasi (cookie jar sama).
 */
abstract class MangagoSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Mangago"
    override val lang = "en"
    override val baseUrl = "https://www.mangago.me"
    override val supportsLatest = true
    override val versionId = 2

    override val client: OkHttpClient = super.client.newBuilder()
        .addInterceptor(::imageInterceptor)
        .build()

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")
        .set("Cookie", "_m_superu=1")

    private fun imageInterceptor(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val fragment = request.url.fragment
        if (fragment == null || !fragment.contains("desckey=")) {
            return chain.proceed(request)
        }
        val key = fragment.substringAfter("desckey=")
            .substringBefore("&")
        val cols = fragment.substringAfter("cols=")
            .substringBefore("&").toIntOrNull() ?: 0
        val clean = request.newBuilder()
            .url(request.url.newBuilder().fragment(null).build())
            .build()
        val response = chain.proceed(clean)
        if (!response.isSuccessful || cols <= 0) return response
        val body = response.body.byteStream().use {
            Descrambler.unscrambleImage(it, key, cols)
        }
        return response.newBuilder().body(body).build()
    }

    private class SortFilter : Filter.Select<String>(
        "Sort",
        arrayOf("Views", "Popular", "New Manga", "Latest Update", "Default"),
    ) {
        val value: String
            get() = listOf(
                "view", "comment_count", "create_date",
                "update_date", "random",
            )[state]
    }

    private class StatusCheckBox(name: String) :
        Filter.CheckBox(name, true)

    private class StatusGroup : Filter.Group<StatusCheckBox>(
        "Status",
        listOf(StatusCheckBox("Completed"), StatusCheckBox("Ongoing")),
    )

    private class GenreCheckBox(name: String) : Filter.CheckBox(name) {
        var exclude: Boolean = false
    }

    private class GenreGroup(genres: List<String>) :
        Filter.Group<GenreCheckBox>(
            "Genres (tap again in app for exclude where supported)",
            genres.map { GenreCheckBox(it) },
        )

    @Volatile
    private var genreCache: List<String>? = null

    override fun getFilterList(): FilterList {
        val genres = genreCache.orEmpty()
        return if (genres.isEmpty()) {
            FilterList(
                Filter.Header("Ignored if using text search"),
                SortFilter(),
                StatusGroup(),
            )
        } else {
            FilterList(
                Filter.Header("Ignored if using text search"),
                SortFilter(),
                StatusGroup(),
                GenreGroup(genres),
            )
        }
    }

    override suspend fun getPopularManga(page: Int): MangasPage =
        parseListing(
            "$baseUrl/genre/all/$page/?f=1&o=1&sortby=view&e=",
            page,
        )

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        parseListing("$baseUrl/list/latest/all/$page/", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isNotBlank()) {
            val q = URLEncoder.encode(query.trim(), "UTF-8")
            return parseListing(
                "$baseUrl/r/l_search?name=$q&page=$page",
                page,
                allowEmpty = true,
            )
        }
        if (genreCache == null) fetchGenres()
        val sort = filters.filterIsInstance<SortFilter>()
            .firstOrNull()?.value ?: "view"
        val status = filters.filterIsInstance<StatusGroup>()
            .firstOrNull()?.state
        val completed = if (status?.getOrNull(0)?.state == true) 1 else 0
        val ongoing = if (status?.getOrNull(1)?.state == true) 1 else 0
        val included = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.state
            ?.filter { it.state && !it.exclude }
            ?.map { it.name }.orEmpty()
        val excluded = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.state
            ?.filter { it.exclude }
            ?.map { it.name }.orEmpty()
        val genrePath = if (included.isEmpty()) {
            "all"
        } else {
            included.joinToString(",") {
                URLEncoder.encode(it, "UTF-8").replace("+", "%20")
            }
        }
        val excludeParam = excluded.joinToString(",") {
            URLEncoder.encode(it, "UTF-8").replace("+", "%20")
        }
        return parseListing(
            "$baseUrl/genre/$genrePath/$page/" +
                "?f=$completed&o=$ongoing&sortby=$sort&e=$excludeParam",
            page,
            allowEmpty = true,
        )
    }

    private suspend fun fetchGenres() {
        runCatching {
            val doc = fetchDocument("$baseUrl/genre/all/")
            genreCache = doc.select("#genre_panel .genre_select_div[_id]")
                .map { it.attr("_id").trim() }
                .filter { it.isNotEmpty() }
                .distinct()
        }
    }

    private suspend fun parseListing(
        url: String,
        page: Int,
        allowEmpty: Boolean = false,
    ): MangasPage {
        val doc = fetchDocument(url)
        val mangas = doc.select(".updatesli, .pic_list > li")
            .mapNotNull { card ->
                val link = card.selectFirst("a.thm-effect[title]")
                    ?: card.selectFirst("a[href*=/read-manga/][title]")
                    ?: return@mapNotNull null
                val href = link.attr("href")
                val path = href.substringAfter("mangago.me")
                    .substringBefore("?")
                if (!path.startsWith("/read-manga/")) {
                    return@mapNotNull null
                }
                val title = link.attr("title").trim()
                    .ifBlank { link.text().trim() }
                if (title.isBlank()) return@mapNotNull null
                val img = card.selectFirst("img")
                val thumb = img?.let {
                    it.attr("abs:data-src").takeIf { s ->
                        s.startsWith("http") && !s.contains("placeholder")
                    } ?: it.attr("abs:src").takeIf { s ->
                        s.startsWith("http")
                    }
                }
                SManga.create().also { manga ->
                    manga.url = if (path.endsWith("/")) path else "$path/"
                    manga.title = title
                    manga.thumbnail_url = thumb
                }
            }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && !allowEmpty) {
            throw IOException(
                "Daftar kosong / empty list — buka di WebView, " +
                    "selesaikan verifikasi Cloudflare, kembali " +
                    "lalu muat ulang: $baseUrl",
            )
        }
        val hasNext = doc.selectFirst(".current+li > a") != null
        return MangasPage(mangas, hasNext)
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
        val doc = fetchDocument(baseUrl + manga.url)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = doc.selectFirst(".w-title h1")
                    ?.text()?.trim()?.takeIf { it.isNotBlank() }
                    ?: manga.title
                created.thumbnail_url = doc
                    .selectFirst("#information img")
                    ?.attr("abs:src")?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.description = doc
                    .selectFirst(".manga_summary")?.text()?.trim()
                    ?.takeIf {
                        it.isNotBlank() &&
                            !it.startsWith("not found", true)
                    }
                val info = doc.select(".manga_info li, .manga_right tr")
                fun infoValue(label: String): String? = info
                    .firstOrNull {
                        it.text().startsWith(label, true)
                    }?.text()?.substringAfter(":")?.trim()
                    ?.takeIf { it.isNotBlank() }
                created.author = infoValue("Author")
                    ?.substringBefore(" 20")?.trim()
                created.genre = info
                    .firstOrNull {
                        it.text().startsWith("Genre", true)
                    }?.select("a")?.map { it.text().trim() }
                    ?.filter { it.isNotBlank() }
                    ?.distinct()?.joinToString()
                    ?.takeIf { it.isNotBlank() }
                created.status = when {
                    infoValue("Status")?.contains("Completed", true) == true ->
                        SManga.COMPLETED
                    infoValue("Status")?.contains("Ongoing", true) == true ->
                        SManga.ONGOING
                    else -> SManga.UNKNOWN
                }
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select(
                "table#chapter_table > tbody > tr, " +
                    "table#raws_table > tbody > tr, " +
                    "table.uk-table > tbody > tr",
            ).mapNotNull { row ->
                val link = row.selectFirst("a.chico")
                    ?: return@mapNotNull null
                val href = link.attr("href")
                    .substringAfter("mangago.me")
                if (!href.startsWith("/read-manga/")) {
                    return@mapNotNull null
                }
                if (href.contains("/raw/")) return@mapNotNull null
                val name = link.text().trim()
                if (name.isBlank()) return@mapNotNull null
                SChapter.create().also { chapter ->
                    chapter.url = href
                    chapter.name = name
                    chapter.scanlator = row.selectFirst("td.no a")
                        ?.text()?.trim()?.takeIf { it.isNotBlank() }
                    chapter.date_upload = parseDate(
                        row.selectFirst("td:last-child")?.text()
                            .orEmpty(),
                    )
                    chapter.chapter_number =
                        CHAPTER_NUMBER_REGEX.find(name)
                            ?.groupValues?.get(1)?.toFloatOrNull()
                            ?: -1f
                }
            }.distinctBy { it.url }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException(
                "Tidak ada bab ditemukan / no chapters found — " +
                    "buka di WebView / open in WebView: " +
                    baseUrl + manga.url,
            )
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val chapterUrl = if (chapter.url.startsWith("http")) {
            chapter.url
        } else {
            baseUrl + chapter.url
        }
        val doc = fetchDocument(chapterUrl)
        val totalPages = TOTAL_PAGES_REGEX
            .find(doc.html())?.groupValues?.get(1)?.toIntOrNull()
            ?: 0
        val firstBatch = decodeBatch(doc)
        if (firstBatch.isEmpty()) {
            throw IOException(
                "Gambar tidak ditemukan / no pages — buka di " +
                    "WebView, selesaikan verifikasi, kembali lalu " +
                    "muat ulang: $chapterUrl",
            )
        }
        if (totalPages <= firstBatch.size) {
            return firstBatch.mapIndexed { index, image ->
                Page(index, imageUrl = image)
            }
        }
        // Batch berikutnya lewat template #curl pg-{page}.
        val template = doc.selectFirst("input#curl")
            ?.attr("value").orEmpty()
        val images = firstBatch.toMutableList()
        var nextPage = firstBatch.size + 1
        while (images.size < totalPages && template.isNotBlank()) {
            val batchUrl = baseUrl + "/read-manga/" +
                chapterUrl.substringAfter("/read-manga/")
                    .substringBefore("/") +
                template.replace("{page}", nextPage.toString())
            val batchDoc = fetchDocument(batchUrl)
            val batch = decodeBatch(batchDoc)
            if (batch.isEmpty()) break
            images += batch
            nextPage = images.size + 1
        }
        return images.take(totalPages)
            .mapIndexed { index, image -> Page(index, imageUrl = image) }
    }

    private suspend fun decodeBatch(doc: Document): List<String> {
        val encrypted = doc.selectFirst("script:containsData(imgsrcs)")
            ?.data()
            ?.let { IMG_SRCS_REGEX.find(it)?.groupValues?.get(1) }
            ?.let {
                runCatching {
                    Base64.getMimeDecoder().decode(it)
                }.getOrNull()
            } ?: return emptyList()
        val chapterJsUrl = doc.selectFirst("script[src*=chapter.js]")
            ?.attr("abs:src")?.takeIf { it.startsWith("http") }
            ?: return emptyList()
        val chapterJsRaw = fetchBody(chapterJsUrl)
        val chapterJs = runCatching {
            SoJsonV4Deobfuscator.decode(chapterJsRaw)
        }.getOrDefault(chapterJsRaw)
        return runCatching {
            Descrambler.decodeImageList(encrypted, chapterJs)
        }.getOrDefault(emptyList())
            .filter { it.startsWith("http") }
    }

    override suspend fun getImageUrl(page: Page): String = page.imageUrl!!

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url

    override fun getChapterUrl(chapter: SChapter): String =
        if (chapter.url.startsWith("http")) {
            chapter.url
        } else {
            baseUrl + chapter.url
        }

    private suspend fun fetchDocument(url: String): Document =
        Jsoup.parse(fetchBody(url), url)

    private suspend fun fetchBody(url: String): String {
        val body = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry()
                .use { it.body.string() }
        } catch (e: IOException) {
            val message = e.message.orEmpty()
            if (message.contains("HTTP 403") ||
                message.contains("HTTP 503")
            ) {
                throw IOException(
                    "Cloudflare/verifikasi — buka www.mangago.me " +
                        "di WebView, selesaikan verifikasi, kembali " +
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
                "Cloudflare/verifikasi — buka www.mangago.me di " +
                    "WebView, selesaikan verifikasi, kembali lalu " +
                    "muat ulang: $baseUrl",
            )
        }
        return body
    }

    private fun parseDate(text: String): Long = runCatching {
        SimpleDateFormat("MMM d, yyyy", Locale.US)
            .parse(text.trim())?.time ?: 0L
    }.getOrDefault(0L)

    companion object {
        private val IMG_SRCS_REGEX =
            Regex("""var imgsrcs\s*=\s*['"]([a-zA-Z0-9+=/]+)['"]""")
        private val TOTAL_PAGES_REGEX =
            Regex("""total_pages\s*=\s*(\d+)""")
        private val CHAPTER_NUMBER_REGEX =
            Regex("""Ch\.?\s*(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
    }
}
