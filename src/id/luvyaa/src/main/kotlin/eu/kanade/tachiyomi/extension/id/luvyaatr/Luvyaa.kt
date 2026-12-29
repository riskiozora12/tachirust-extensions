package eu.kanade.tachiyomi.extension.id.luvyaatr

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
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
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Calendar
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Luvyaa v7 (https://v7.luvyaa.co): Indonesian MIXED source. The old
 * v6 MangaThemesia site shut down ("Luvyaa versi lama sudah tutup",
 * user screenshot 28 Dec 2026) and everything moved to a custom Astro
 * site, so this is a standalone source now (no MangaThemesia).
 * Live-verified 28 Dec 2026 via the user's phone proxy (VM egress
 * gets a Cloudflare 403):
 *  - Browse: GET /komik?sort=latest|popular|rating|chapters|title
 *    &page=N, genre=slug / genres=a&genres=b&genreMode=or|and,
 *    isPremium=true|false; 24 article.catalog-grid-item cards/page,
 *    /komik/<publicId> links, h3 title, cover img. Search:
 *    GET /cari?q=<query>&page=N (genre= also applies there).
 *  - Detail: GET /komik/<publicId> — h1 title, cover img[alt=title],
 *    /genre/<slug> links, #comic-synopsis-text, dt/dd pairs
 *    (Sumber/Tipe/Status/Penulis/Ilustrator/Tahun Rilis), chapters
 *    a[href^=/baca/] "Ch. N · title · date" (early-access chapters
 *    carry a countdown and are marked locked).
 *  - Reader: GET /api/v1/chapters/<chapterId>/images (header
 *    x-view-ctx: 0) -> data.images[] {pageNumber,url,scramble}.
 *    Page images are tile-scrambled (v2 grid c x r, v1 strips n,
 *    seeded PRNG + Fisher-Yates, same scheme the site's own
 *    ReaderPages JS uses to unshuffle on canvas); an interceptor
 *    descrambles them back to a normal JPEG. Signed image URLs
 *    expire in ~45 min, so the interceptor refetches the images
 *    API once on 403/410. Locked chapters answer 403
 *    LOCKED_CHAPTER with the site's own message (coin/VIP/timer),
 *    shown honestly; CHALLENGE_REQUIRED means read via WebView.
 * Old v6 library entries (/manga/<slug>/) are remapped by exact
 * title search on v7 when possible. versionId = 2 (same source ID
 * as before). Own extension + site icon.
 */
class Luvyaa : HttpSource() {
    init { HostLock.verify() }

    override val name = "Luvyaa"
    override val baseUrl = "https://v7.luvyaa.co"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set(
            "User-Agent",
            "Mozilla/5.0 (Linux; Android 13; SM-S918B) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
        )
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")
        .set(
            "sec-ch-ua",
            "\"Google Chrome\";v=\"131\", \"Chromium\";v=\"131\", " +
                "\"Not_A Brand\";v=\"24\"",
        )
        .set("sec-ch-ua-mobile", "?1")
        .set("sec-ch-ua-platform", "\"Android\"")

    // Descramble tile-shuffled page images + refresh expired signed
    // URLs. Page URLs carry a fragment:
    // #luv1:<chapterId>:<pageNumber>:<v>:<seed>:<cOrN>:<r>
    override val client: OkHttpClient by lazy {
        super.client.newBuilder().addInterceptor(::imageInterceptor).build()
    }

    private class SortFilter : Filter.Select<String>(
        "Urutkan",
        arrayOf(
            "Terbaru", "Terpopuler", "Rating Tertinggi",
            "Chapter Terbanyak", "Abjad (A-Z)",
        ),
    ) {
        val value: String get() = arrayOf(
            "latest", "popular", "rating", "chapters", "title",
        )[state]
    }

    private class GenreModeFilter : Filter.Select<String>(
        "Mode Genre",
        arrayOf("Salah Satu (OR)", "Semua Terpilih (AND)"),
    ) {
        val value: String get() = arrayOf("or", "and")[state]
    }

    private class PremiumFilter : Filter.Select<String>(
        "Premium",
        arrayOf("Semua", "Gratis", "Berbayar / Koin"),
    ) {
        val value: String get() = arrayOf("", "false", "true")[state]
    }

    private class GenreCheckBox(name: String, val slug: String) :
        Filter.CheckBox(name)

    private class GenreGroup(genres: List<GenreCheckBox>) :
        Filter.Group<GenreCheckBox>("Genre", genres)

    override fun getFilterList(): FilterList = FilterList(
        SortFilter(),
        Filter.Separator(),
        PremiumFilter(),
        GenreModeFilter(),
        GenreGroup(GENRES.map { GenreCheckBox(it.first, it.second) }),
    )

    override suspend fun getPopularManga(page: Int): MangasPage =
        listPage("$baseUrl/komik?sort=popular&page=$page", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listPage("$baseUrl/komik?sort=latest&page=$page", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        var sort = "latest"
        var genreMode = "or"
        var premium = ""
        val genres = mutableListOf<String>()
        filters.forEach { filter ->
            when (filter) {
                is SortFilter -> sort = filter.value
                is GenreModeFilter -> genreMode = filter.value
                is PremiumFilter -> premium = filter.value
                is GenreGroup -> filter.state
                    .filter { it.state }
                    .forEach { genres += it.slug }
                else -> Unit
            }
        }
        val builder = if (query.isNotBlank()) {
            // /komik ignores q; search lives on /cari (genre= applies).
            "$baseUrl/cari".toHttpUrl().newBuilder()
                .addQueryParameter("q", query.trim())
                .addQueryParameter("sort", sort)
                .also { b ->
                    // EXT17-01: all selected genres, not just the first
                    genres.forEach {
                        b.addQueryParameter("genre", it)
                        b.addQueryParameter("genres", it)
                    }
                    if (genres.size > 1) b.addQueryParameter("genreMode", genreMode)
                    if (premium.isNotBlank()) b.addQueryParameter("isPremium", premium)
                }
        } else {
            "$baseUrl/komik".toHttpUrl().newBuilder()
                .addQueryParameter("sort", sort)
                .also { b ->
                    genres.forEach { b.addQueryParameter("genres", it) }
                    if (genres.size > 1) {
                        b.addQueryParameter("genreMode", genreMode)
                    }
                    if (premium.isNotBlank()) {
                        b.addQueryParameter("isPremium", premium)
                    }
                }
        }
        builder.addQueryParameter("page", page.toString())
        return listPage(builder.build().toString(), page)
    }

    private suspend fun listPage(url: String, page: Int): MangasPage {
        val doc = fetchDocument(url)
        val mangas = parseCards(doc)
        if (page == 1 && mangas.isEmpty() && !url.contains("/cari")) {
            throw IOException("Tidak ada hasil / no results — $url")
        }
        val hasNext = doc.select("a[href]").any { a ->
            a.attr("href").contains("page=${page + 1}") &&
                a.text().contains("Berikutnya", ignoreCase = true)
        }
        return MangasPage(mangas, hasNext && mangas.isNotEmpty())
    }

    private fun parseCards(doc: Document): List<SManga> =
        doc.select("article.catalog-grid-item").mapNotNull { card ->
            val link = card.selectFirst("h3 a[href^=/komik/]")
                ?: card.selectFirst("a[href^=/komik/]")
                ?: return@mapNotNull null
            val href = link.attr("href").substringBefore('?')
            val title = link.text().trim()
                .ifBlank { card.selectFirst("img")?.attr("alt")?.trim().orEmpty() }
            if (!href.startsWith("/komik/") || title.isBlank()) {
                return@mapNotNull null
            }
            SManga.create().also { created ->
                created.url = href
                created.title = title
                created.thumbnail_url = card.selectFirst("img")
                    ?.absUrl("src")?.ifBlank { null }
            }
        }.distinctBy { it.url }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val path = resolvePath(manga)
        val doc = fetchDocument(baseUrl + path)
        val details = if (fetchDetails) {
            val heading = doc.selectFirst("h1")?.text()?.trim().orEmpty()
            if (heading.isBlank()) {
                throw IOException(
                    "Detail tidak ditemukan / series not found — ${manga.url}",
                )
            }
            val info = doc.select("dt").associate { dt ->
                dt.text().trim().lowercase(Locale.ROOT) to
                    (dt.nextElementSibling()?.text()?.trim().orEmpty())
            }
            val genres = doc.select("a[href^=/genre/]")
                .map { it.text().trim() }
                .filter { it.isNotBlank() }
                .distinct()
            val type = info["tipe"].orEmpty()
                .substringBefore(" (").trim()
            SManga.create().also { created ->
                created.url = path
                created.title = heading
                created.thumbnail_url = doc.select("img")
                    .firstOrNull { it.attr("alt").trim() == heading }
                    ?.absUrl("src")?.ifBlank { null }
                    ?: doc.select("img[src*=/uploads/]")
                        .firstOrNull {
                            !it.attr("src").contains("/branding/")
                        }
                        ?.absUrl("src")?.ifBlank { null }
                    ?: manga.thumbnail_url
                created.description =
                    doc.selectFirst("#comic-synopsis-text")
                        ?.text()?.trim()?.ifBlank { null }
                created.author = info["penulis"]?.ifBlank { null }
                created.artist = info["ilustrator"]?.ifBlank { null }
                created.genre = (listOf(type) + genres)
                    .filter { it.isNotBlank() }.distinct()
                    .joinToString().ifBlank { null }
                created.status = when (
                    info["status"].orEmpty().lowercase(Locale.ROOT)
                ) {
                    "ongoing", "berlanjut" -> SManga.ONGOING
                    "completed", "complete", "tamat", "selesai" ->
                        SManga.COMPLETED
                    "hiatus" -> SManga.ON_HIATUS
                    "cancelled", "canceled", "dropped" -> SManga.CANCELLED
                    else -> SManga.UNKNOWN
                }
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select("a[href^=/baca/]").mapNotNull { a ->
                val href = a.attr("href").substringBefore('?')
                val text = a.text().replace(Regex("\\s+"), " ").trim()
                // Skip the "Mulai Baca / Terbaru / Pertama" shortcut
                // buttons; real rows start with "Ch. N".
                val match = Regex("^Ch\\.\\s*([0-9]+(?:\\.[0-9]+)?)")
                    .find(text) ?: return@mapNotNull null
                val number = match.groupValues[1].toFloatOrNull() ?: -1f
                val rest = text.substring(match.value.length).trim()
                val titlePart = rest.substringBefore(" · ").trim()
                    .takeUnless {
                        it.isBlank() ||
                            it.equals("BARU", ignoreCase = true) ||
                            Regex("^[0-9]+(\\.[0-9]+)?[rb]?$").matches(it) ||
                            COUNTDOWN.containsMatchIn(it)
                    }
                val locked = COUNTDOWN.containsMatchIn(text) ||
                    text.contains("koin", ignoreCase = true)
                SChapter.create().also { created ->
                    created.url = href
                    created.name = buildString {
                        append("Chapter ")
                        append(trimNumber(number))
                        if (!titlePart.isNullOrBlank()) {
                            append(" - ")
                            append(titlePart)
                        }
                        if (locked) append(" 🔒")
                    }
                    created.chapter_number = number
                    created.date_upload = parseDate(text)
                }
            }.distinctBy { it.url }
                .sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException(
                "Tidak ada chapter ditemukan / no chapters — ${manga.url}",
            )
        }
        return SMangaUpdate(details, chapterList)
    }

    // v6 library entries point at /manga/<slug>/ which no longer
    // exists; remap by exact title search on v7 when possible.
    private suspend fun resolvePath(manga: SManga): String {
        if (manga.url.startsWith("/komik/")) return manga.url
        val title = manga.title.trim()
        if (title.isNotBlank()) {
            val url = "$baseUrl/cari".toHttpUrl().newBuilder()
                .addQueryParameter("q", title)
                .build().toString()
            val match = parseCards(fetchDocument(url))
                .firstOrNull { it.title.equals(title, ignoreCase = true) }
            if (match != null) return match.url
        }
        throw IOException(
            "Luvyaa pindah ke v7 dan judul ini tidak ketemu otomatis — " +
                "cari ulang lewat Jelajahi / Luvyaa moved to v7, " +
                "search the title again — ${manga.url}",
        )
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val chapterId = chapter.url.substringAfterLast('/')
            .substringBefore('?')
        if (chapterId.isBlank()) {
            throw IOException("Chapter tidak valid / invalid chapter — ${chapter.url}")
        }
        val images = fetchImages(chapterId)
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — ${chapter.url}",
            )
        }
        return images.mapIndexed { index, image ->
            Page(index, getChapterUrl(chapter), image.url)
        }
    }

    private class PageImage(val url: String)

    private suspend fun fetchImages(chapterId: String): List<PageImage> {
        val url = "$baseUrl/api/v1/chapters/$chapterId/images"
        val apiHeaders = headers.newBuilder()
            .set("x-view-ctx", "0")
            .set("Accept", "application/json")
            .build()
        // Not awaitSuccessRetry: locked chapters answer 403 with
        // the site's own message in the body, which must survive.
        val body = client.newCall(GET(url, apiHeaders))
            .awaitBody()
        return parseImages(chapterId, body)
    }


    private suspend fun Call.awaitBody(): String =
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { cancel() }
            enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val text = response.use { it.body.string() }
                    if (cont.isActive) cont.resume(text)
                }
            })
        }

    private fun parseImages(chapterId: String, body: String): List<PageImage> {
        val json = try {
            JSONObject(body)
        } catch (e: Exception) {
            throw IOException("Respons reader tidak valid / invalid reader response", e)
        }
        if (!json.optBoolean("success")) {
            val error = json.optJSONObject("error")
            val code = error?.optText("code").orEmpty()
            val message = error?.optText("message")?.ifBlank { null }
            throw IOException(
                when (code) {
                    "CHALLENGE_REQUIRED" ->
                        "Verifikasi pembaca dibutuhkan — buka chapter ini " +
                            "lewat WebView dulu / reader verification " +
                            "required, open via WebView first"
                    else -> message
                        ?: "Chapter terkunci / chapter locked — $chapterId"
                },
            )
        }
        val array = json.optJSONObject("data")?.optJSONArray("images")
            ?: return emptyList()
        val images = mutableListOf<Pair<Int, PageImage>>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val pageNumber = item.optInt("pageNumber", i + 1)
            val rawUrl = item.optText("url")?.trim().orEmpty()
            if (rawUrl.isBlank()) continue
            val absolute = if (rawUrl.startsWith("http")) {
                rawUrl
            } else {
                baseUrl + rawUrl
            }
            val scramble = item.optJSONObject("scramble")
            val fragment = if (scramble != null) {
                val v = scramble.optInt("v", 0)
                val seed = scramble.optLong("s", 0L)
                val cOrN = if (v == 2) {
                    scramble.optInt("c", 4)
                } else {
                    scramble.optInt("n", 0)
                }
                val r = if (v == 2) scramble.optInt("r", 5) else 0
                "#luv1:$chapterId:$pageNumber:$v:$seed:$cOrN:$r"
            } else {
                "#luv1:$chapterId:$pageNumber:0:0:0:0"
            }
            images += pageNumber to PageImage(absolute + fragment)
        }
        return images.sortedBy { it.first }.map { it.second }
    }

    private fun imageInterceptor(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val fragment = request.url.fragment
        if (fragment == null || !fragment.startsWith("luv1:")) {
            return chain.proceed(request)
        }
        val parts = fragment.split(":")
        if (parts.size < 7) return chain.proceed(request)
        val chapterId = parts[1]
        val pageNumber = parts[2].toIntOrNull()
        val version = parts[3].toIntOrNull() ?: 0
        val seed = parts[4].toLongOrNull() ?: 0L
        val cOrN = parts[5].toIntOrNull() ?: 0
        val rows = parts[6].toIntOrNull() ?: 0

        val cleanRequest = request.newBuilder()
            .url(request.url.newBuilder().fragment(null).build())
            .build()
        var response = chain.proceed(cleanRequest)
        if ((response.code == 403 || response.code == 410) &&
            pageNumber != null
        ) {
            // Signed URL expired: mint a fresh one from the API.
            val fresh = runCatching {
                val apiHeaders = headers.newBuilder()
                    .set("x-view-ctx", "0")
                    .set("Accept", "application/json")
                    .build()
                // Bypass this interceptor's fragment handling: the
                // API URL has no luv1 fragment.
                val body = OkHttpClient.Builder()
                    .build()
                    .newCall(
                        GET(
                            "$baseUrl/api/v1/chapters/$chapterId/images",
                            apiHeaders,
                        ),
                    )
                    .execute()
                    .use { it.body.string() }
                val parsed = parseImages(chapterId, body)
                parsed.getOrNull(pageNumber - 1)?.url
                    ?.substringBefore('#')
            }.getOrNull()
            if (!fresh.isNullOrBlank()) {
                response.close()
                response = chain.proceed(
                    cleanRequest.newBuilder().url(fresh).build(),
                )
            }
        }
        if (!response.isSuccessful || version == 0) return response
        val bytes = response.body.bytes()
        val descrambled = descramble(bytes, version, seed, cOrN, rows)
            ?: return response.newBuilder()
                .body(bytes.toResponseBody(response.body.contentType()))
                .build()
        return response.newBuilder()
            .body(descrambled.toResponseBody("image/jpeg".toMediaType()))
            .header("Content-Length", descrambled.size.toString())
            .build()
    }

    // Same unshuffle the site's ReaderPages JS does on canvas:
    // seeded PRNG (mulberry-style) + Fisher-Yates permutation; the
    // scrambled tile at position C belongs at position perm[C].
    // v2 = grid cols x rows, v1 = horizontal strips. Remainder
    // right/bottom edges are not scrambled.
    private fun descramble(
        bytes: ByteArray,
        version: Int,
        seed: Long,
        cOrN: Int,
        rows: Int,
    ): ByteArray? {
        val source = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?: return null
        try {
            val width = source.width
            val height = source.height
            if (width < 8 || height < 8) return null
            val output = Bitmap.createBitmap(
                width,
                height,
                Bitmap.Config.ARGB_8888,
            )
            val canvas = Canvas(output)
            if (version == 2) {
                val colsWanted = cOrN.coerceIn(2, 10)
                val rowsWanted = rows.coerceIn(2, 10)
                val tileWidth = (width / colsWanted / 8) * 8
                val tileHeight = (height / rowsWanted / 8) * 8
                if (tileWidth < 8 || tileHeight < 8) return null
                val cols = minOf(colsWanted, width / tileWidth)
                val gridRows = minOf(rowsWanted, height / tileHeight)
                val count = cols * gridRows
                if (count < 2) return null
                val perm = permutation(seed, count)
                for (c in 0 until count) {
                    val sx = (c % cols) * tileWidth
                    val sy = (c / cols) * tileHeight
                    val dx = (perm[c] % cols) * tileWidth
                    val dy = (perm[c] / cols) * tileHeight
                    canvas.drawBitmap(
                        source,
                        Rect(sx, sy, sx + tileWidth, sy + tileHeight),
                        Rect(dx, dy, dx + tileWidth, dy + tileHeight),
                        null,
                    )
                }
                val gridWidth = tileWidth * cols
                val gridHeight = tileHeight * gridRows
                if (width > gridWidth) {
                    canvas.drawBitmap(
                        source,
                        Rect(gridWidth, 0, width, gridHeight),
                        Rect(gridWidth, 0, width, gridHeight),
                        null,
                    )
                }
                if (height > gridHeight) {
                    canvas.drawBitmap(
                        source,
                        Rect(0, gridHeight, width, height),
                        Rect(0, gridHeight, width, height),
                        null,
                    )
                }
            } else {
                val stripsWanted = cOrN.coerceIn(4, 20)
                if (height < 16) return null
                val stripHeight = (height / stripsWanted / 8) * 8
                if (stripHeight < 8) return null
                val stripCount = minOf(stripsWanted, height / stripHeight)
                if (stripCount < 2) return null
                val perm = permutation(seed, stripCount)
                for (b in 0 until stripCount) {
                    val sy = b * stripHeight
                    val dy = perm[b] * stripHeight
                    canvas.drawBitmap(
                        source,
                        Rect(0, sy, width, sy + stripHeight),
                        Rect(0, dy, width, dy + stripHeight),
                        null,
                    )
                }
                val covered = stripCount * stripHeight
                if (height > covered) {
                    canvas.drawBitmap(
                        source,
                        Rect(0, covered, width, height),
                        Rect(0, covered, width, height),
                        null,
                    )
                }
            }
            val stream = ByteArrayOutputStream()
            output.compress(Bitmap.CompressFormat.JPEG, 95, stream)
            output.recycle()
            return stream.toByteArray()
        } finally {
            source.recycle()
        }
    }

    private fun permutation(seed: Long, count: Int): IntArray {
        val result = IntArray(count) { it }
        if (count < 2) return result
        var t = seed.toInt()
        fun nextRandom(): Double {
            t += 1831565813
            var a = (t xor (t ushr 15)) * (1 or t)
            a = (a + ((a xor (a ushr 7)) * (61 or a))) xor a
            return (a xor (a ushr 14)).toUInt().toDouble() / 4294967296.0
        }
        for (r in count - 1 downTo 1) {
            val s = (nextRandom() * (r + 1)).toInt()
            val tmp = result[r]
            result[r] = result[s]
            result[s] = tmp
        }
        if (result.indices.all { result[it] == it }) {
            val tmp = result[0]
            result[0] = result[1]
            result[1] = tmp
        }
        return result
    }

    private fun trimNumber(value: Float): String =
        if (value % 1f == 0f) value.toInt().toString() else value.toString()

    private fun parseDate(text: String): Long {
        val now = System.currentTimeMillis()
        Regex("([0-9]+)\\s*menit lalu").find(text)?.let {
            return now - it.groupValues[1].toLong() * 60_000L
        }
        Regex("([0-9]+)\\s*jam lalu").find(text)?.let {
            return now - it.groupValues[1].toLong() * 3_600_000L
        }
        Regex("([0-9]+)\\s*hari lalu").find(text)?.let {
            return now - it.groupValues[1].toLong() * 86_400_000L
        }
        val match = Regex(
            "([0-9]{1,2})\\s+(Jan|Feb|Mar|Apr|Mei|Jun|Jul|Agu|Sep|Okt|Nov|Des)" +
                "(?:\\s+([0-9]{4}))?",
        ).find(text) ?: return 0L
        val month = MONTHS[match.groupValues[2]] ?: return 0L
        val calendar = Calendar.getInstance()
        val explicitYear = match.groupValues[3].toIntOrNull()
        calendar.set(
            explicitYear ?: calendar.get(Calendar.YEAR),
            month,
            match.groupValues[1].toInt(),
            0,
            0,
            0,
        )
        calendar.set(Calendar.MILLISECOND, 0)
        if (explicitYear == null && calendar.timeInMillis > now) {
            calendar.add(Calendar.YEAR, -1)
        }
        return calendar.timeInMillis
    }

    override fun getMangaUrl(manga: SManga): String =
        if (manga.url.startsWith("http")) manga.url else baseUrl + manga.url

    override fun getChapterUrl(chapter: SChapter): String =
        if (chapter.url.startsWith("http")) {
            chapter.url
        } else {
            baseUrl + chapter.url
        }

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        Jsoup.parse(body, url)
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private val COUNTDOWN = Regex("[0-9]+\\s*h\\s*[0-9]+\\s*j")
        private val MONTHS = mapOf(
            "Jan" to Calendar.JANUARY, "Feb" to Calendar.FEBRUARY,
            "Mar" to Calendar.MARCH, "Apr" to Calendar.APRIL,
            "Mei" to Calendar.MAY, "Jun" to Calendar.JUNE,
            "Jul" to Calendar.JULY, "Agu" to Calendar.AUGUST,
            "Sep" to Calendar.SEPTEMBER, "Okt" to Calendar.OCTOBER,
            "Nov" to Calendar.NOVEMBER, "Des" to Calendar.DECEMBER,
        )

        // Genre slugs from the site's catalog filter form
        // (live-verified 28 Dec 2026, 85 genres).
        private val GENRES = listOf(
            "Action" to "action", "Adaptation" to "adaptation",
            "Adult" to "adult", "Adventure" to "adventure",
            "Age Gap" to "age-gap", "Ahegao" to "ahegao",
            "Bbw" to "bbw", "Beauty Mark" to "beauty-mark",
            "Big Areolae" to "big-areolae", "Big Ass" to "big-ass",
            "Big Breasts" to "big-breasts",
            "Big Penis" to "big-penis",
            "Childhood Friends" to "childhood-friends",
            "Comedy" to "comedy", "Cooking" to "cooking",
            "Crime" to "crime", "Dark Fantasy" to "dark-fantasy",
            "Dark skin" to "dark-skin", "Demon" to "demon",
            "Demons" to "demons", "Drama" to "drama",
            "Ecchi" to "ecchi", "Fantasy" to "fantasy",
            "Femdom" to "femdom", "Full Color" to "full-color",
            "Game" to "game", "Gender Bender" to "gender-bender",
            "Gore" to "gore", "Gyaru" to "gyaru",
            "Handjob" to "handjob", "Harem" to "harem",
            "Historical" to "historical", "Horror" to "horror",
            "Isekai" to "isekai", "Josei" to "josei",
            "Josei(W)" to "joseiw", "Kids" to "kids",
            "MILF" to "milf", "Magic" to "magic",
            "Manga" to "manga", "Manhwa" to "manhwa",
            "Martial Arts" to "martial-arts", "Mature" to "mature",
            "Mecha" to "mecha", "Military" to "military",
            "Music" to "music", "Mystery" to "mystery",
            "Nakadashi" to "nakadashi",
            "Office Workers" to "office-workers",
            "Paizuri" to "paizuri",
            "Psychological" to "psychological",
            "Regression" to "regression",
            "Reincarnation" to "reincarnation",
            "Reverse Harem" to "reverse-harem", "Rofan" to "rofan",
            "Romance" to "romance", "Royal family" to "royal-family",
            "School" to "school", "School Girl" to "school-girl",
            "School Life" to "school-life", "Sci-fi" to "sci-fi",
            "Seinen" to "seinen", "Shoujo" to "shoujo",
            "Shoujo Ai" to "shoujo-ai", "Shoujo(G)" to "shoujog",
            "Shounen" to "shounen",
            "Slice of Life" to "slice-of-life", "Smut" to "smut",
            "Sole Male" to "sole-male", "Sports" to "sports",
            "Super Power" to "super-power",
            "Supernatural" to "supernatural",
            "Thriler" to "thriler", "Thriller" to "thriller",
            "Time Travel" to "time-travel", "Tragedy" to "tragedy",
            "Transmigration" to "transmigration",
            "Uncensored" to "uncensored",
            "Villainess" to "villainess",
            "Web Comic" to "web-comic", "Webtoon" to "webtoon",
            "Webtoons" to "webtoons", "Yaoi" to "yaoi",
            "Yaoi(BL)" to "yaoibl", "Yuri" to "yuri",
        )
    }
}
