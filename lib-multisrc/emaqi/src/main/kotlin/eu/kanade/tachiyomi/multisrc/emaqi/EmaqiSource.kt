package eu.kanade.tachiyomi.multisrc.emaqi

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.multisrc.hostlock.optText

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Headers
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * emaqi (https://emaqi.com) dedicated parser, 29 Dec 2026.
 *
 * Official Next.js manga store. The generic engine showed
 * "no chapters found" on detail (user screenshot 29 Dec 2026)
 * because volumes/chapters are not links in the HTML: they live
 * only in the escaped RSC payload ("volumes":[...],
 * "chapters":[...]). Routes verified live 29 Dec 2026 via
 * impit_tls + phone proxy (VM egress times out on this host):
 *  - Popular: /top/ranking, Latest: /top/new (164 cards),
 *    search: /search?q=<q> (40 cards for "knight"); cards are
 *    a[href^=/manga/] with cover img alt = title, cover wrapped
 *    in /_next/image?url=<r.emaqi.com image>.
 *  - Detail: /manga/<slug>; RSC volumes (screenshot title:
 *    Vol. 1-3, paid) and chapters (EXCEL SAGA: 144 chapters,
 *    1-3 free). Chapters win when present, else volumes are
 *    listed as chapters. Paid entries are marked with a lock.
 *  - Reader: the web reader requires an emaqi account /
 *    Premium / the app (no public reader route; /volumes/vol-1
 *    is a store page). getPageList errors honestly telling the
 *    user to open it in WebView and sign in; nothing is
 *    bypassed. versionId = 2, host-locked, own icon.
 */
abstract class EmaqiSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "emaqi"
    override val lang = "en"
    override val baseUrl = "https://emaqi.com"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    // Gelombang 2: genre asli /search?genre=<slug> terbukti beda
    // hasil (action vs romance 40 vs 40 judul berbeda total).
    // Checklist multi 31 Dec 2026: GraphQL tagSlugGroups, satu grup
    // per genre = AND (satu grup banyak slug = OR, terbukti audit).
    private class GenreCheck(name: String) :
        eu.kanade.tachiyomi.source.model.Filter.CheckBox(name)

    private class GenreGroup :
        eu.kanade.tachiyomi.source.model.Filter.Group<GenreCheck>(
            "Genre",
            listOf(
                "isekai", "fantasy", "action", "romance",
                "boys-love", "yuri", "rom-com", "adventure",
                "sports", "horror", "psychological", "slice-of-life",
                "suspense", "comedy", "sci-fi", "drama",
                "dark-drama", "mystery", "death-game", "military",
                "All",
            ).map { GenreCheck(it) },
        ) {
        val values: List<String>
            get() = state.filter { it.state }.map { it.name }
    }

    override fun getFilterList(): FilterList = FilterList(GenreGroup())

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing("$baseUrl/top/ranking", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing("$baseUrl/top/new", page)

    // Gelombang 3: paginasi search via GraphQL asli situs
    // (POST api.emaqi.com/graphql SearchResultComics, limit 40;
    // terbukti page1/2 beda, hasNextPage dari respons).
    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val genres = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.values.orEmpty()
        val input = JSONObject()
            .put("keyword", query.trim())
            .put("page", page)
            .put("limit", 40)
        if (genres.isNotEmpty()) {
            val groups = JSONArray()
            genres.forEach { genre ->
                groups.put(
                    JSONObject().put(
                        "tagSlugs",
                        JSONArray().put(genre),
                    ),
                )
            }
            input.put("tagSlugGroups", groups)
        }
        val payload = JSONObject()
            .put(
                "query",
                "query SearchResultComics(\$input: SearchInput!) " +
                    "{ searchComics(input: \$input) { comics { " +
                    "slug title cover { url } } hasNextPage } }",
            )
            .put("variables", JSONObject().put("input", input))
        val requestHeaders = headersBuilder()
            .set("Content-Type", "application/json")
            .set("x-platform", "web")
            .build()
        val body = try {
            client.newCall(
                POST(
                    "https://api.emaqi.com/graphql",
                    requestHeaders,
                    payload.toString()
                        .toRequestBody("application/json".toMediaType()),
                ),
            ).awaitSuccessRetry().use { it.body.string() }
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException(
                "HTTP gagal / request failed: ${e.message} — emaqi search",
                e,
            )
        }
        val result = JSONObject(body)
            .optJSONObject("data")
            ?.optJSONObject("searchComics")
            ?: throw IOException(
                "Respons search tidak dikenal / unexpected search " +
                    "response — emaqi",
            )
        val comics = result.optJSONArray("comics") ?: JSONArray()
        val mangas = (0 until comics.length()).mapNotNull { i ->
            val comic = comics.optJSONObject(i)
                ?: return@mapNotNull null
            val slug = (comic.optText("slug") ?: "").trim()
            val title = (comic.optText("title") ?: "").trim()
            if (slug.isBlank() || title.isBlank()) {
                return@mapNotNull null
            }
            SManga.create().also { manga ->
                manga.title = title
                manga.url = "/manga/$slug"
                manga.thumbnail_url = comic.optJSONObject("cover")
                    ?.optText("url")?.takeIf { it.startsWith("http") }
            }
        }.distinctBy { it.url }
        // Kosong halaman 1 = hasil nol sah, bukan error.
        return MangasPage(
            mangas,
            result.optBoolean("hasNextPage", false),
        )
    }

    private suspend fun listing(url: String, page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val doc = fetchDocument(url)
        val mangas = doc.select("a[href^=/manga/]").mapNotNull { link ->
            val href = link.attr("href").substringBefore("?")
                .removeSuffix("/")
            val slug = href.removePrefix("/manga/")
            if (slug.isBlank() || slug.contains("/")) {
                return@mapNotNull null
            }
            val img = link.selectFirst("img") ?: return@mapNotNull null
            val title = img.attr("alt").trim()
            if (title.isBlank()) return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = href
                manga.thumbnail_url = unwrapNextImage(img.attr("src"))
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty()) {
            throw IOException("Tidak ada hasil / no results — $name")
        }
        return MangasPage(mangas, false)
    }

    private fun unwrapNextImage(src: String): String? {
        if (src.startsWith("http")) return src
        val encoded = src.substringAfter("url=", "")
            .substringBefore("&")
        if (encoded.isBlank()) return null
        val decoded = runCatching {
            URLDecoder.decode(encoded, "UTF-8")
        }.getOrNull()
        return decoded?.takeIf { it.startsWith("http") }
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
        val body = fetchBody(baseUrl + manga.url)
        val rsc = body.replace("\\\"", "\"")
        val doc = Jsoup.parse(body, baseUrl + manga.url)
        val title = doc.selectFirst("h1")?.text()?.trim()
            ?: throw IOException(
                "Judul tidak ditemukan / title not found — ${manga.url}",
            )
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc
                    .selectFirst("meta[property=og:image]")
                    ?.attr("content")?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.description = synopsis(rsc)
                    ?: doc.selectFirst("meta[name=description]")
                        ?.attr("content")?.trim()
                        ?.takeIf { it.isNotBlank() }
                created.author = creators(rsc)
                created.genre = doc.select("a[href^=/genres/]")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.status = if (rsc.contains("\"completed\":true")) {
                    SManga.COMPLETED
                } else {
                    SManga.ONGOING
                }
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            parseChapters(rsc, manga.url)
                .ifEmpty { parseVolumes(rsc, manga.url) }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException(
                "Tidak ada bab/volume ditemukan / no chapters or " +
                    "volumes found — buka di WebView / open in " +
                    "WebView: $baseUrl${manga.url}",
            )
        }
        return SMangaUpdate(details, chapterList)
    }

    // RSC payload is escaped JSON inside __next_f.push strings,
    // so quotes appear as \" in the raw body.
    private fun segment(body: String, key: String): String {
        val start = body.indexOf("\"$key\":[")
        if (start < 0) return ""
        val from = start + key.length + 4
        var depth = 0
        var i = from
        while (i < body.length) {
            when (body[i]) {
                '[' -> depth++
                ']' -> {
                    if (depth == 0) return body.substring(from, i)
                    depth--
                }
            }
            i++
        }
        return body.substring(from)
    }

    private fun parseChapters(body: String, mangaUrl: String): List<SChapter> =
        CHAPTER_REGEX.findAll(segment(body, "chapters")).map { match ->
            val number = match.groupValues[1].toFloat()
            val free = match.groupValues[3] == "true"
            SChapter.create().also { chapter ->
                chapter.url = mangaUrl + "#chapter-" +
                    match.groupValues[1] + if (free) "-free" else "-locked"
                chapter.name = (if (free) "" else "🔒 ") +
                    unescape(match.groupValues[2])
                chapter.chapter_number = number
                chapter.date_upload = parseDate(match.groupValues[4])
            }
        }.distinctBy { it.url }
            .sortedByDescending { it.chapter_number }
            .toList()

    private fun parseVolumes(body: String, mangaUrl: String): List<SChapter> =
        VOLUME_REGEX.findAll(segment(body, "volumes")).map { match ->
            val number = match.groupValues[1].toFloat()
            val free = match.groupValues[5] == "true"
            SChapter.create().also { chapter ->
                chapter.url = mangaUrl + "/volumes/" +
                    match.groupValues[2] +
                    if (free) "#free" else "#locked"
                chapter.name = (if (free) "" else "🔒 ") +
                    unescape(match.groupValues[4])
                chapter.chapter_number = number
                chapter.date_upload = parseDate(match.groupValues[3])
            }
        }.distinctBy { it.url }
            .sortedByDescending { it.chapter_number }
            .toList()

    private fun synopsis(body: String): String? =
        SYNOPSIS_REGEX.find(body)?.groupValues?.get(1)
            ?.let { unescape(it).trim() }
            ?.takeIf { it.isNotBlank() }

    private fun creators(body: String): String? =
        CREATORS_REGEX.find(body)?.groupValues?.get(1)
            ?.let { inner ->
                Regex("\"([^\"]+)\"").findAll(inner)
                    .map { unescape(it.groupValues[1]) }
                    .joinToString()
            }?.takeIf { it.isNotBlank() }

    private fun unescape(text: String): String = text
        .replace("\\\"", "\"")
        .replace("\\/", "/")
        .replace("\\n", "\n")
        .replace("\\\\", "\\")

    private fun parseDate(text: String): Long = runCatching {
        val format = SimpleDateFormat(
            "yyyy-MM-dd'T'HH:mm:ss",
            Locale.US,
        )
        format.timeZone = TimeZone.getTimeZone("UTC")
        format.parse(text.take(19))?.time ?: 0L
    }.getOrDefault(0L)

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val locked = chapter.url.endsWith("-locked") ||
            chapter.url.endsWith("#locked")
        throw IOException(
            if (locked) {
                "Bab/volume berbayar / paid chapter or volume — " +
                    "buka di WebView dan masuk akun emaqi / open " +
                    "in WebView and sign in to emaqi: " +
                    baseUrl + chapter.url.substringBefore("#")
            } else {
                "Reader web emaqi butuh akun / emaqi web reader " +
                    "needs an account — buka di WebView dan masuk " +
                    "dulu / open in WebView and sign in first: " +
                    baseUrl + chapter.url.substringBefore("#")
            },
        )
    }

    override suspend fun getImageUrl(page: Page): String = page.imageUrl!!

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url

    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url.substringBefore("#")

    private suspend fun fetchDocument(url: String): Document =
        Jsoup.parse(fetchBody(url), url)

    private suspend fun fetchBody(url: String): String = try {
        client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException(
            "HTTP gagal / request failed: ${e.message} — $url",
            e,
        )
    }

    companion object {
        private val CHAPTER_REGEX = Regex(
            """\{"comicId":"[^"]+","chapterNumber":(\d+),""" +
                """"linkVolumeNumber":\d+,"name":"([^"]+)",""" +
                """"price":"[^"]*","startPage":\d+,"endPage":\d+,""" +
                """"free":(true|false),"releasesAt":"([^"]+)"""",
        )
        private val VOLUME_REGEX = Regex(
            """\{"volumeNumber":(\d+),"slug":"([^"]+)",""" +
                """"releasesAt":"([^"]+)","endsAt":(?:null|"[^"]*"),""" +
                """"totalPages":\d+,"comicId":"[^"]+",""" +
                """"name":"([^"]+)","price":"[^"]*",""" +
                """"cover":\{[^}]*\},"free":(true|false)""",
        )
        private val SYNOPSIS_REGEX = Regex(
            """"synopsis":"((?:[^"\\]|\\.)*)"""",
        )
        private val CREATORS_REGEX = Regex(
            """"creators":\[([^\]]*)\]""",
        )
    }
}
