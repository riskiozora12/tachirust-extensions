package eu.kanade.tachiyomi.multisrc.pandachaika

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
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URLEncoder
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/**
 * PandaChaika (https://panda.chaika.moe) dedicated parser,
 * 28 Dec 2026.
 *
 * The 5 modules (en/all/id/ja/zh) used the generic engine, which
 * probes Madara/MangaThemesia archive URLs, so Terbaru showed
 * "no titles parsed" with last error HTTP 404 on the series
 * archive (user screenshot 28 Dec 2026). panda.chaika.moe is a
 * zip-archive backup site ("Panda Backup"), verified live the
 * same day via impit_tls through the phone proxy (VM egress
 * times out on this host):
 *  - Listing: /search/?view=cover cards .as-card, title link
 *    a.as-card-title href /archive/<id>/, cover img.as-card-cover
 *    https://static.chaika.moe/media/images/thumbs/
 *    archive_<id>/thumb2.jpg, 48 cards/page, ?page=N.
 *    Latest sort=public_date, popular sort=rating, both
 *    asc_desc=desc. Search title=<query>.
 *  - Language tags: tags=language:english (12,771 results) and
 *    tags=language:japanese (53) verified live; indonesian and
 *    chinese tags return "No results", so id/zh/all modules
 *    stay unfiltered instead of erroring empty.
 *  - Detail: public JSON /api/?archive=<id> (title, filecount,
 *    category, rating, posted, tags[] "namespace:value").
 *    One archive = one chapter "Gallery (N pages)".
 *  - Reader: the archive-images/archive-reader API commands
 *    require auth (401 verified), and compare-archives returns
 *    image metadata with full/thumbnail null. The public path
 *    is the zip download /archive/<id>/download/ with HTTP
 *    Range (accept-ranges: bytes, 206 verified; entries stored
 *    method 0 in the checked archive). getPageList reads the
 *    zip central directory from the tail range and maps each
 *    image entry; an image interceptor range-fetches exactly one entry
 *    (inflating method 8), so the whole archive is never
 *    downloaded to read one page. ZIP64 archives are refused
 *    with an honest error.
 * No desktop UA override: the app/WebView mobile UA stays.
 * versionId = 2, host-locked, own icon per module.
 */
abstract class PandaChaikaSource(
    override val lang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "PandaChaika"
    override val baseUrl = "https://panda.chaika.moe"
    override val supportsLatest = true
    override val versionId = 2

    private val languageTag: String? = LANGUAGE_TAGS[lang]

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    // Page image URLs carry a fragment pc1:<offset>:<size>:<method>
    // pointing into the archive zip; the interceptor below turns
    // the app's image request into one HTTP Range fetch of that
    // single zip entry. The extensions API has no getImage()
    // override, so this is the supported hook (same pattern as
    // ToonLook's descramble interceptor).
    override val client: OkHttpClient by lazy {
        super.client.newBuilder().addInterceptor(::imageInterceptor).build()
    }

    override suspend fun getPopularManga(page: Int): MangasPage =
        listPage(page, sort = "rating", titleQuery = null)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listPage(page, sort = "public_date", titleQuery = null)

    override fun getFilterList(): FilterList = FilterList(SortFilter(), CategoryFilter(), GenreGroup())


    private class SortFilter : Filter.Select<String>(
        "Urutan",
        arrayOf("Terbaru", "Rating", "Judul A-Z", "Chapter Terbanyak"),
    ) {
        val value: String get() = arrayOf("public_date", "rating", "title", "filecount")[state]
    }

    private class CategoryFilter : Filter.Select<String>(
        "Kategori",
        arrayOf("Semua", "Doujinshi", "Manga", "Artist CG", "Game CG", "Western", "Non-H", "Image Set", "Cosplay", "Asian Porn", "Misc"),
    ) {
        val value: String get() = arrayOf("", "doujinshi", "manga", "artistcg", "gamecg", "western", "non-h", "imageset", "cosplay", "asianporn", "misc")[state]
    }
    private class GenreCheckBox(name: String, val tag: String) :
        Filter.CheckBox(name)

    private class GenreGroup : Filter.Group<GenreCheckBox>(
        "Genre / Tag",
        GENRE_TAGS.map { GenreCheckBox(it.first, it.second) },
    )

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val tags = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.state.orEmpty()
            .filter { it.state }.map { it.tag }
        return listPage(
            page,
            sort = filters.filterIsInstance<SortFilter>().firstOrNull()?.value
                ?: "public_date",
            titleQuery = query.trim().takeIf { it.isNotBlank() },
            extraTags = tags,
            category = filters.filterIsInstance<CategoryFilter>()
                .firstOrNull()?.value.orEmpty(),
        )
    }

    private suspend fun listPage(
        page: Int,
        sort: String,
        titleQuery: String?,
        extraTags: List<String> = emptyList(),
        category: String = "",
    ): MangasPage {
        val url = buildString {
            append("$baseUrl/search/?view=cover&sort=$sort")
            append("&asc_desc=desc&page=$page")
            if (category.isNotBlank()) append("&category=$category")
            // Site tags param is comma-AND (verified live
            // 29 Dec 2026: two tags comma = narrower than one).
            val tags = listOfNotNull(languageTag) + extraTags
            if (tags.isNotEmpty()) {
                append("&tags=")
                append(URLEncoder.encode(tags.joinToString(","), "UTF-8"))
            }
            titleQuery?.let {
                append("&title=")
                append(URLEncoder.encode(it, "UTF-8"))
            }
        }
        val doc = fetchDocument(url)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException(
                    "Tidak ada hasil / no results — $name" +
                        (titleQuery?.let { ": $it" } ?: ""),
                )
            }
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private fun parseList(doc: Document): List<SManga> =
        doc.select(".as-card").mapNotNull { card ->
            val titleLink = card.selectFirst("a.as-card-title")
                ?: return@mapNotNull null
            val href = titleLink.attr("href").takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val title = titleLink.text().trim()
                .takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(href)
                manga.thumbnail_url = card
                    .selectFirst("img.as-card-cover")
                    ?.attr("src")?.let { absoluteUrl(it) }
            }
        }.distinctBy { it.url }
            // Same work re-uploaded as [English]/[Digital]/
            // [Decensored]/"+ extra" variants flooded Terbaru
            // with look-alike cards (user screenshot 29 Dec
            // 2026: 9th/10th Day twice each). Collapse variants
            // of one normalized title, keep first (newest).
            .distinctBy { normalizeTitle(it.title) }

    private fun normalizeTitle(title: String): String {
        var normalized = title.lowercase()
        // Strip trailing variant brackets repeatedly, then a
        // trailing "+ bonus" segment, then brackets again.
        while (true) {
            val stripped = normalized
                .replace(TRAILING_BRACKET_REGEX, "")
                .replace(TRAILING_PLUS_REGEX, "")
                .trim()
            if (stripped == normalized) break
            normalized = stripped
        }
        return normalized.replace(WHITESPACE_REGEX, " ").trim()
    }

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.select("a.page-link").any { link ->
            PAGE_REGEX.find(link.attr("href"))
                ?.groupValues?.get(1)?.toIntOrNull()
                ?.let { it > page } == true
        }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val id = archiveId(manga.url)
        val json = fetchJson("$baseUrl/api/?archive=$id")
        val title = json.optText("title")
            ?: throw IOException("Arsip tidak ditemukan / archive not found — ${manga.url}")
        val fileCount = json.optInt("filecount", 0)
        val details = if (fetchDetails) {
            val tags = json.optJSONArray("tags")
            var author: String? = null
            var artist: String? = null
            val genres = mutableListOf<String>()
            if (tags != null) {
                for (i in 0 until tags.length()) {
                    val tag = tags.optText(i) ?: continue
                    val namespace = tag.substringBefore(':', "")
                    val value = tag.substringAfter(':', tag)
                        .replace('_', ' ').trim()
                    if (value.isBlank()) continue
                    when (namespace) {
                        "artist" -> artist = value
                        "group" -> author = value
                        "language" -> Unit
                        else -> genres += value
                    }
                }
            }
            val category = json.optText("category")
            val rating = json.optDouble("rating", 0.0)
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url =
                    "https://static.chaika.moe/media/images/thumbs/" +
                    "archive_$id/thumb2.jpg"
                created.author = author ?: artist
                created.artist = artist
                created.genre = genres.distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.description = listOfNotNull(
                    category,
                    if (fileCount > 0) "$fileCount pages" else null,
                    if (rating > 0) "Rating $rating" else null,
                ).joinToString(" · ").takeIf { it.isNotBlank() }
                created.status = SManga.COMPLETED
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val posted = json.optLong("posted", 0L)
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url
                    chapter.name = if (fileCount > 0) {
                        "Gallery ($fileCount pages)"
                    } else {
                        "Gallery"
                    }
                    chapter.chapter_number = 1f
                    if (posted > 0) chapter.date_upload = posted * 1000
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val id = archiveId(chapter.url)
        val downloadUrl = "$baseUrl/archive/$id/download/"
        val total = headContentLength(downloadUrl)
        val tailStart = maxOf(0L, total - TAIL_BYTES)
        val tail = fetchRange(downloadUrl, tailStart, total - 1)
        val eocd = findEndOfCentralDirectory(tail)
            ?: throw IOException("Arsip rusak / bad archive (no zip directory) — ${chapter.url}")
        val entryCount = u16(tail, eocd + 10)
        val cdSize = u32(tail, eocd + 12)
        val cdOffset = u32(tail, eocd + 16)
        if (entryCount == 0xFFFF || cdSize == 0xFFFFFFFFL ||
            cdOffset == 0xFFFFFFFFL
        ) {
            throw IOException(
                "Arsip ZIP64 belum didukung / ZIP64 archive not supported — ${chapter.url}",
            )
        }
        val cd = if (cdOffset >= tailStart) {
            tail.copyOfRange(
                (cdOffset - tailStart).toInt(),
                (cdOffset - tailStart + cdSize).toInt(),
            )
        } else {
            fetchRange(downloadUrl, cdOffset, cdOffset + cdSize - 1)
        }
        val entries = parseCentralDirectory(cd)
            .filter { entry ->
                entry.name.substringAfterLast('.', "")
                    .lowercase() in IMAGE_EXTENSIONS &&
                    !entry.name.endsWith("/")
            }
            .sortedWith { a, b -> naturalCompare(a.name, b.name) }
        if (entries.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        return entries.mapIndexed { index, entry ->
            Page(
                index,
                chapter.url,
                "$downloadUrl#pc1:${entry.localHeaderOffset}:" +
                    "${entry.compressedSize}:${entry.method}",
            )
        }
    }

    private fun imageInterceptor(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val fragment = request.url.fragment
        if (fragment == null || !fragment.startsWith("pc1:")) {
            return chain.proceed(request)
        }
        val parts = fragment.removePrefix("pc1:").split(':')
        if (parts.size != 3) return chain.proceed(request)
        val localHeaderOffset = parts[0].toLongOrNull()
            ?: throw IOException("Offset halaman rusak / bad page offset")
        val compressedSize = parts[1].toLongOrNull()
            ?: throw IOException("Ukuran halaman rusak / bad page size")
        val method = parts[2].toIntOrNull()
            ?: throw IOException("Metode halaman rusak / bad page method")
        if (compressedSize <= 0 || compressedSize > MAX_PAGE_BYTES) {
            throw IOException("Halaman terlalu besar / page too large: $compressedSize")
        }
        val downloadUrl = request.url.newBuilder().fragment(null).build()
        // One range request covering the local header plus the
        // entry data, with slack for the file name + extra field.
        fun rangeCall(start: Long, end: Long): Response {
            val rangeRequest = request.newBuilder()
                .url(downloadUrl)
                .header("Range", "bytes=$start-$end")
                .build()
            val response = chain.proceed(rangeRequest)
            if (response.code != 206) {
                response.close()
                throw IOException(
                    "Server menolak Range / range refused: HTTP ${response.code}",
                )
            }
            return response
        }
        val compressed = rangeCall(
            localHeaderOffset,
            localHeaderOffset + LOCAL_HEADER_BYTES + HEADER_SLACK +
                compressedSize - 1,
        ).use { response ->
            val stream = response.body.byteStream()
            val header = stream.readExact(LOCAL_HEADER_BYTES)
            if (!header.startsWith(ZIP_LOCAL_SIGNATURE)) {
                throw IOException("Header zip rusak / bad zip local header")
            }
            val nameLength = u16(header, 26)
            val extraLength = u16(header, 28)
            val skip = nameLength + extraLength
            if (skip <= HEADER_SLACK) {
                stream.skipExact(skip.toLong())
                stream.readExact(compressedSize.toInt())
            } else {
                // Long name/extra: fetch the entry data exactly.
                val dataStart = localHeaderOffset + LOCAL_HEADER_BYTES + skip
                rangeCall(dataStart, dataStart + compressedSize - 1)
                    .use { it.body.bytes() }
            }
        }
        val bytes = when (method) {
            0 -> compressed
            8 -> InflaterInputStream(
                ByteArrayInputStream(compressed),
                Inflater(true),
            ).use { it.readBytes() }
            else -> throw IOException(
                "Kompresi zip tidak didukung / unsupported zip method $method",
            )
        }
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .header("Content-Length", bytes.size.toString())
            .body(bytes.toResponseBody("image/jpeg".toMediaTypeOrNull()))
            .build()
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private data class ZipEntry(
        val name: String,
        val method: Int,
        val compressedSize: Long,
        val localHeaderOffset: Long,
    )

    private fun parseCentralDirectory(cd: ByteArray): List<ZipEntry> {
        val entries = mutableListOf<ZipEntry>()
        var offset = 0
        while (offset + CENTRAL_HEADER_BYTES <= cd.size &&
            cd.startsWith(ZIP_CENTRAL_SIGNATURE, offset)
        ) {
            val method = u16(cd, offset + 10)
            val compressedSize = u32(cd, offset + 20)
            val nameLength = u16(cd, offset + 28)
            val extraLength = u16(cd, offset + 30)
            val commentLength = u16(cd, offset + 32)
            val localHeaderOffset = u32(cd, offset + 42)
            val nameStart = offset + CENTRAL_HEADER_BYTES
            if (nameStart + nameLength > cd.size) break
            val name = String(
                cd, nameStart, nameLength, Charsets.UTF_8,
            )
            if (compressedSize != 0xFFFFFFFFL &&
                localHeaderOffset != 0xFFFFFFFFL
            ) {
                entries += ZipEntry(
                    name, method, compressedSize, localHeaderOffset,
                )
            }
            offset = nameStart + nameLength + extraLength + commentLength
        }
        return entries
    }

    private fun findEndOfCentralDirectory(tail: ByteArray): Int? {
        // EOCD is at least 22 bytes, comment at most 64 KiB.
        var i = tail.size - 22
        val stop = maxOf(0, tail.size - 22 - 0xFFFF)
        while (i >= stop) {
            if (tail.startsWith(ZIP_EOCD_SIGNATURE, i) &&
                i + 22 + u16(tail, i + 20) == tail.size
            ) {
                return i
            }
            i--
        }
        return null
    }

    private suspend fun headContentLength(url: String): Long {
        val request = Request.Builder()
            .url(url)
            .headers(headers)
            .head()
            .build()
        return client.newCall(request).awaitSuccessRetry().use { response ->
            response.header("Content-Length")?.toLongOrNull()
                ?.takeIf { it > 0 }
                ?: throw IOException("Ukuran arsip tidak diketahui / unknown archive size — $url")
        }
    }

    private fun rangeRequest(url: String, start: Long, end: Long): Request =
        Request.Builder()
            .url(url)
            .headers(headers)
            .header("Range", "bytes=$start-$end")
            .build()

    private suspend fun fetchRange(
        url: String,
        start: Long,
        end: Long,
    ): ByteArray =
        client.newCall(rangeRequest(url, start, end))
            .awaitSuccessRetry().use { response ->
                if (response.code != 206) {
                    throw IOException(
                        "Server menolak Range / range refused: HTTP ${response.code} — $url",
                    )
                }
                response.body.bytes()
            }

    private fun archiveId(url: String): String =
        ARCHIVE_ID_REGEX.find(url)?.groupValues?.get(1)
            ?: throw IOException("ID arsip tidak ditemukan / archive id not found — $url")

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl)
        return if (path.startsWith("/")) path else "/$path"
    }

    private fun absoluteUrl(url: String): String? = when {
        url.startsWith("http") -> url
        url.startsWith("//") -> "https:$url"
        url.startsWith("/") -> baseUrl + url
        else -> null
    }

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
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
        private val TRAILING_BRACKET_REGEX =
            Regex("""\s*\[[^\]]*\]\s*$""")
        private val TRAILING_PLUS_REGEX = Regex("""\s*\+\s+.*$""")
        private val WHITESPACE_REGEX = Regex("""\s+""")
        private val PAGE_REGEX = Regex("""[?&]page=(\d+)""")
        private val ARCHIVE_ID_REGEX = Regex("""/archive/(\d+)""")
        private val IMAGE_EXTENSIONS = setOf(
            "jpg", "jpeg", "png", "gif", "webp", "bmp", "avif",
        )
        private val ZIP_LOCAL_SIGNATURE =
            byteArrayOf(0x50, 0x4B, 0x03, 0x04)
        private val ZIP_CENTRAL_SIGNATURE =
            byteArrayOf(0x50, 0x4B, 0x01, 0x02)
        private val ZIP_EOCD_SIGNATURE =
            byteArrayOf(0x50, 0x4B, 0x05, 0x06)

        private const val TAIL_BYTES = 262_144L
        private const val LOCAL_HEADER_BYTES = 30
        private const val CENTRAL_HEADER_BYTES = 46
        private const val HEADER_SLACK = 1024
        private const val MAX_PAGE_BYTES = 64L * 1024 * 1024

        // Curated site tags (namespace:value), each verified
        // live to return results 29 Dec 2026.
        private val GENRE_TAGS = listOf(
            "Big Breasts" to "female:big_breasts",
            "Stockings" to "female:stockings",
            "Blowjob" to "female:blowjob",
            "Ahegao" to "female:ahegao",
            "Masturbation" to "female:masturbation",
            "Exhibitionism" to "female:exhibitionism",
            "Anal" to "female:anal",
            "Paizuri" to "female:paizuri",
            "Harem" to "female:harem",
            "Yaoi" to "male:yaoi",
            "Defloration" to "female:defloration",
            "Facesitting" to "female:facesitting",
            "Glasses" to "female:glasses",
            "Maid" to "female:maid",
            "Swimsuit" to "female:swimsuit",
            "Schoolgirl Uniform" to "female:schoolgirl_uniform",
            "Incest" to "female:incest",
            "MILF" to "female:milf",
            "Cheating" to "female:cheating",
            "Group" to "mixed:group",
            "Yuri" to "female:yuri",
            "Pregnant" to "female:pregnant",
            "Lactation" to "female:lactation",
            "Footjob" to "female:footjob",
            "Handjob" to "female:handjob",
            "Cunnilingus" to "female:cunnilingus",
            "Mind Control" to "female:mind_control",
            "Tomboy" to "female:tomboy",
            "Sole Female" to "female:sole_female",
        )

        // Only english/japanese language tags exist on the site
        // (verified live 28 Dec 2026); id/zh/all stay unfiltered.
        private val LANGUAGE_TAGS = mapOf(
            "en" to "language:english",
            "ja" to "language:japanese",
        )
    }
}

private fun ByteArray.startsWith(
    signature: ByteArray,
    offset: Int = 0,
): Boolean {
    if (offset < 0 || offset + signature.size > size) return false
    return signature.indices.all { this[offset + it] == signature[it] }
}

private fun u16(bytes: ByteArray, offset: Int): Int =
    (bytes[offset].toInt() and 0xFF) or
        ((bytes[offset + 1].toInt() and 0xFF) shl 8)

private fun u32(bytes: ByteArray, offset: Int): Long =
    (bytes[offset].toLong() and 0xFF) or
        ((bytes[offset + 1].toLong() and 0xFF) shl 8) or
        ((bytes[offset + 2].toLong() and 0xFF) shl 16) or
        ((bytes[offset + 3].toLong() and 0xFF) shl 24)

private fun InputStream.readExact(count: Int): ByteArray {
    val buffer = ByteArray(count)
    var read = 0
    while (read < count) {
        val chunk = read(buffer, read, count - read)
        if (chunk < 0) {
            throw IOException("Data terpotong / truncated data: $read/$count")
        }
        read += chunk
    }
    return buffer
}

private fun InputStream.skipExact(count: Long) {
    var remaining = count
    while (remaining > 0) {
        val skipped = skip(remaining)
        if (skipped <= 0) {
            if (read() < 0) {
                throw IOException("Data terpotong / truncated data")
            }
            remaining--
        } else {
            remaining -= skipped
        }
    }
}

/** Natural filename order: 2.jpg before 10.jpg, folders first. */
private fun naturalCompare(a: String, b: String): Int {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        val ca = a[i]
        val cb = b[j]
        if (ca.isDigit() && cb.isDigit()) {
            var endA = i
            while (endA < a.length && a[endA].isDigit()) endA++
            var endB = j
            while (endB < b.length && b[endB].isDigit()) endB++
            val numA = a.substring(i, endA).trimStart('0')
            val numB = b.substring(j, endB).trimStart('0')
            if (numA.length != numB.length) {
                return numA.length - numB.length
            }
            val cmp = numA.compareTo(numB)
            if (cmp != 0) return cmp
            i = endA
            j = endB
        } else {
            val cmp = ca.lowercaseChar().compareTo(cb.lowercaseChar())
            if (cmp != 0) return cmp
            i++
            j++
        }
    }
    return (a.length - i) - (b.length - j)
}
