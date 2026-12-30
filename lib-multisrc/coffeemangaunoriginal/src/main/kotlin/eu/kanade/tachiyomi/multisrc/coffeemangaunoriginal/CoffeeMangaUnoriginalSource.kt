package eu.kanade.tachiyomi.multisrc.coffeemangaunoriginal

import android.util.Base64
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
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Coffee Manga (Unoriginal) (https://coffeemanga.net) dedicated
 * parser, 29 Dec 2026.
 *
 * User screenshot: chapter names glued number+label+date
 * ("506Chapter 50613 Feb"), 499 chapters missing and an
 * unnumbered "First chapter". The module used the generic
 * engine, which scraped the detail HTML; that page only renders
 * the newest 20 chapters (number, label and date in one anchor)
 * plus First/Latest buttons. coffeemanga.net is an Inertia
 * (Laravel) site, not Madara/MangaThemesia, and has no upstream
 * Keiyoushi parser (the Keiyoushi Coffee Manga is a different
 * site), so this reads the site's own data, verified live via
 * impit_tls:
 *  - Every page embeds props JSON in script[data-page].
 *  - Popular: /manga/?orden=vistas, Latest: orden=reciente,
 *    pagination /manga/page/N/?orden=..., search /search?q=&page=.
 *    props.series[] cards, props.pagination last/page.
 *  - Detail: props.series metadata; ALL chapters in
 *    /manga/<slug>/chapters.json with clean labels
 *    ("Chapter 506", "Chapter 135.5") — 555 chapters for
 *    Romance in the Beast World. Dates there are day+month
 *    labels only, so the year is inferred walking newest to
 *    oldest from the detail page's ISO last_chapter_at.
 *    Locked chapters are skipped.
 *  - Reader: props.pages holds page 1 only; the rest live in a
 *    sealed manifest. props.reader.x is HMAC-XOR sealed JSON
 *    (endpoint, param names, version, key, token) exactly as
 *    the site's own reader JS opens it (rk|host|chapterId,
 *    ks|block keystream); fetching it returns the page list
 *    (29 pages verified on chapter 520). HTTP 428 means the
 *    site wants a Turnstile token: honest WebView error, the
 *    verification is never automated.
 * Manga/chapter URLs stay the site paths so library entries
 * from the generic build keep working. No desktop UA override.
 * versionId = 2, host-locked, own icon.
 */
open class CoffeeMangaUnoriginalSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Coffee Manga (Unoriginal)"
    override val baseUrl = "https://coffeemanga.net"
    override val lang = "en"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    override suspend fun getPopularManga(page: Int): MangasPage =
        browse(page, "vistas")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        browse(page, "reciente")

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        // Checklist 31 Dec 2026: arsip /manga-genre/<slug>/
        // satu saja (genre[] search 0), multi = gabungan/OR
        // tiap genre label jujur. Sort orden gabung arsip.
        // Query teks + genre error terlihat.
        val genres = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.values.orEmpty()
        val orden = filters.filterIsInstance<SelectFilter>()
            .firstOrNull()?.value.orEmpty()
        if (genres.isEmpty()) {
            if (query.isBlank()) {
                return browse(
                    page,
                    orden.ifBlank { "reciente" },
                )
            }
            val q = URLEncoder.encode(query.trim(), "UTF-8")
            return parseListing(
                fetchProps("$baseUrl/search?q=$q&page=$page"),
                emptyIsError = false,
            )
        }
        if (query.isNotBlank()) {
            throw IOException(
                "Kosongkan pencarian untuk memakai filter genre / " +
                    "clear search to use genre filter",
            )
        }
        if (genres.size > 12) {
            throw IOException(
                "Maksimal 12 genre sekaligus / max 12 genres",
            )
        }
        val mangas = mutableListOf<SManga>()
        var hasNext = false
        for (genre in genres) {
            val url = if (page <= 1) {
                "$baseUrl/manga-genre/$genre/"
            } else {
                "$baseUrl/manga-genre/$genre/page/$page/"
            } + if (orden.isNotBlank()) "?orden=$orden" else ""
            val result = parseListing(
                fetchProps(url),
                emptyIsError = false,
            )
            mangas += result.mangas
            if (result.hasNextPage) hasNext = true
        }
        val deduped = mangas.distinctBy { it.url }
        return MangasPage(deduped, deduped.isNotEmpty() && hasNext)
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


    private class GenreGroup : CheckGroup(
        "Genre (gabungan)",
        listOf(
            "romance" to "romance", "drama" to "drama", "josei" to "josei",
            "smut" to "smut", "supernatural" to "supernatural", "fantasy" to "fantasy",
            "shounen" to "shounen", "shoujo" to "shoujo", "adventure" to "adventure",
            "full-color" to "full-color", "slice-of-life" to "slice-of-life", "ecchi" to "ecchi",
            "harem" to "harem", "mystery" to "mystery", "psychological" to "psychological",
            "sci-fi" to "sci-fi", "tragedy" to "tragedy", "horror" to "horror",
            "martial-arts" to "martial-arts", "reincarnation" to "reincarnation", "sports" to "sports",
            "yuri" to "yuri", "royal-family" to "royal-family", "webtoon" to "webtoon",
            "regression" to "regression", "office-workers" to "office-workers", "mecha" to "mecha",
            "manhwa-hot" to "manhwa-hot", "childhood-friends" to "childhood-friends", "reverse-harem" to "reverse-harem",
            "kids" to "kids", "monsters" to "monsters", "thriller" to "thriller",
            "shotacon" to "shotacon", "vampire" to "vampire", "game" to "game",
            "web-comic" to "web-comic", "comedy" to "comedy", "action" to "action",
            "manhwa" to "manhwa", "seinen" to "seinen", "school-life" to "school-life",
            "historical" to "historical", "mature" to "mature", "isekai" to "isekai",
            "adult" to "adult", "adaptation" to "adaptation", "webtoons" to "webtoons",
            "manga" to "manga", "manhua" to "manhua", "gender-bender" to "gender-bender",
            "magic" to "magic", "shoujo-ai" to "shoujo-ai", "royalty" to "royalty",
            "transmigration" to "transmigration", "revenge" to "revenge", "long-strip" to "long-strip",
            "time-travel" to "time-travel", "love-romance" to "love-romance", "villainess" to "villainess",
            "comic" to "comic", "demon" to "demon", "murim" to "murim",
            "cooking" to "cooking", "survival" to "survival", "crime" to "crime",
            "one-shot" to "one-shot", "yuri-gl" to "yuri-gl",
        ),
    )

    override fun getFilterList(): FilterList = FilterList(
        eu.kanade.tachiyomi.source.model.Filter.Header(
            "Genre tercentang digabung (OR); situs hanya " +
                "mendukung satu genre per permintaan",
        ),
        GenreGroup(),
        SelectFilter(
            "Sort",
            listOf(
                "Default" to "",
                "Most viewed" to "vistas",
                "Recent" to "reciente",
            ),
        ),
    )

    private fun resolveUrl(raw: String?): String? {
        val url = raw?.trim()?.ifEmpty { null } ?: return null
        return when {
            url.startsWith("http") -> url
            url.startsWith("//") -> "https:$url"
            url.startsWith("/") -> baseUrl + url
            else -> "$baseUrl/$url"
        }
    }

    private suspend fun browse(page: Int, orden: String): MangasPage {
        val url = if (page <= 1) {
            "$baseUrl/manga/?orden=$orden"
        } else {
            "$baseUrl/manga/page/$page/?orden=$orden"
        }
        return parseListing(fetchProps(url))
    }

    private fun parseListing(
        props: JSONObject,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val series = props.optJSONArray("series") ?: JSONArray()
        val mangas = (0 until series.length()).mapNotNull { index ->
            val item = series.optJSONObject(index) ?: return@mapNotNull null
            val title = item.optText("title") ?: return@mapNotNull null
            val path = item.optText("url")
                ?: item.optText("slug")?.let { "/manga/$it/" }
                ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                // MED-4: absolute path must not become baseUrl+absolute.
                manga.url = path.removePrefix(baseUrl).substringBefore('?')
                    .let { if (it.startsWith("/")) it else "/$it" }
                manga.thumbnail_url = resolveUrl(item.optText("cover"))
                manga.status = parseStatus(item.optText("status"))
                manga.genre = item.optText("type")
                    ?.replaceFirstChar { it.uppercase() }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && emptyIsError) {
            throw IOException("Tidak ada judul ditemukan / no titles")
        }
        val pagination = props.optJSONObject("pagination")
        val hasNext = pagination != null &&
            pagination.optInt("page", 1) < pagination.optInt("last", 1)
        return MangasPage(mangas, mangas.isNotEmpty() && hasNext)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val slug = manga.url.trim('/').substringAfterLast('/')
        val props = fetchProps("$baseUrl/manga/$slug/")
        val series = props.optJSONObject("series")
            ?: throw IOException(
                "Judul tidak ditemukan / title not found — ${manga.url}",
            )
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = series.optText("title") ?: manga.title
                created.thumbnail_url = resolveUrl(series.optText("cover_lg"))
                    ?: resolveUrl(series.optText("cover"))
                    ?: manga.thumbnail_url
                created.author = series.optJSONArray("authors").names()
                created.artist = series.optJSONArray("artists").names()
                    ?: created.author
                created.genre = series.optJSONArray("genres").names()
                created.status = parseStatus(series.optText("status"))
                created.description = series.optText("synopsis")
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            fetchChapters(slug, series.optText("last_chapter_at"))
        } else {
            chapters
        }
        // Gelombang 2: urutan chapter terbaru-dulu dipastikan,
        // tidak ikut urutan API/situs yang bisa ascending.
        return SMangaUpdate(
            details,
            chapterList.sortedWith(
                compareByDescending<SChapter> { it.chapter_number }
                    .thenByDescending { it.date_upload },
            ),
        )
    }

    private suspend fun fetchChapters(
        slug: String,
        lastChapterAt: String?,
    ): List<SChapter> {
        val root = fetchJson("$baseUrl/manga/$slug/chapters.json")
        val items = root.optJSONArray("items") ?: JSONArray()
        // Labels carry day+month only; walk newest to oldest and
        // roll the year back whenever the month jumps forward.
        var year = lastChapterAt?.take(4)?.toIntOrNull()
            ?: Calendar.getInstance().get(Calendar.YEAR)
        var prevMonth = 13
        return (0 until items.length()).mapNotNull { index ->
            val item = items.optJSONObject(index) ?: return@mapNotNull null
            if (item.optBoolean("locked")) return@mapNotNull null
            val chapterSlug = item.optText("slug") ?: return@mapNotNull null
            val label = item.optText("label")?.trim()
                ?: return@mapNotNull null
            // MED-5: "Vol.2 Chapter 10" is 10, not 2; slug
            // chapter-10-extra still yields 10.
            val number = Regex("(?i)(?:chapter|ch\\.?|episode|bab)\\s*(\\d+(?:\\.\\d+)?)")
                .find(label)?.groupValues?.get(1)?.toFloatOrNull()
                ?: NUMBER_REGEX.find(label)?.value?.toFloatOrNull()
                ?: Regex("chapter-(\\d+(?:-\\d+)?)")
                    .find(chapterSlug)?.groupValues?.get(1)
                    ?.replace('-', '.')?.toFloatOrNull()
                ?: -1f
            val date = parseLabelDate(item.optText("published_label"), year)
            if (date != null) {
                if (date.second > prevMonth) year--
                prevMonth = date.second
            }
            SChapter.create().also { chapter ->
                chapter.url = "/manga/$slug/$chapterSlug/"
                chapter.name = label
                chapter.chapter_number = number
                chapter.date_upload = date?.let {
                    labelDateMillis(it.first, it.second, year)
                } ?: 0L
            }
        }.distinctBy { it.url }
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val chapterUrl = getChapterUrl(chapter)
        val props = fetchProps(chapterUrl)
        val chapterObj = props.optJSONObject("chapter")
            ?: throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "buka bab di WebView: $chapterUrl",
            )
        val firstPage = props.optJSONArray("pages")
            ?.optJSONObject(0)?.optText("src")
        val sealed = props.optJSONObject("reader")?.optText("x")
        val chapterId = chapterObj.optLong("id")
        val seriesSlug = props.optJSONObject("series")?.optText("slug")
            ?: chapter.url.trim('/').split('/').getOrNull(1)
        val pages = if (sealed != null && chapterId > 0 && seriesSlug != null) {
            fetchManifestPages(sealed, chapterId, seriesSlug, chapterUrl)
        } else {
            emptyList()
        }
        val merged = pages.map { page ->
            if (page.first == 1 && firstPage != null) {
                page.first to firstPage
            } else {
                page
            }
        }.ifEmpty {
            firstPage?.let { listOf(1 to it) } ?: emptyList()
        }
        if (merged.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "buka bab di WebView: $chapterUrl",
            )
        }
        return merged.sortedBy { it.first }
            .mapIndexed { index, (_, imageUrl) ->
                Page(index, chapterUrl, imageUrl)
            }
    }

    /**
     * Opens the sealed reader manifest the same way the site's
     * own reader JS does and returns (page number, image URL).
     */
    private suspend fun fetchManifestPages(
        sealed: String,
        chapterId: Long,
        seriesSlug: String,
        chapterUrl: String,
    ): List<Pair<Int, String>> {
        val host = baseUrl.substringAfter("://").substringBefore('/')
        val key = hmac(READER_KEY, "rk|$host|$chapterId")
        val raw = Base64.decode(sealed, Base64.URL_SAFE)
        var offset = 0
        var block = 0
        while (offset < raw.size) {
            val stream = hmac(key, "ks|$block")
            for (i in stream.indices) {
                if (offset + i >= raw.size) break
                raw[offset + i] =
                    (raw[offset + i].toInt() xor stream[i].toInt()).toByte()
            }
            offset += 32
            block++
        }
        val manifest = runCatching { JSONObject(String(raw, Charsets.UTF_8)) }
            .getOrNull() ?: return emptyList()
        val endpoint = manifest.optText("e") ?: return emptyList()
        val params = manifest.optJSONArray("p") ?: return emptyList()
        val slugParam = params.optText(0) ?: return emptyList()
        val tokenParam = params.optText(2) ?: return emptyList()
        val token = manifest.optText("q") ?: return emptyList()
        val version = manifest.optInt("v", 0)
        val url = "$baseUrl/$endpoint/$chapterId" +
            "?$slugParam=${URLEncoder.encode(seriesSlug, "UTF-8")}" +
            "&$tokenParam=${URLEncoder.encode(token, "UTF-8")}"
        val response = client.newCall(
            GET(url, headersBuilder().set("Accept", "application/json").build()),
        ).awaitSuccessRetry()
        val body = response.use { resp ->
            if (resp.code == 428) {
                throw IOException(
                    "Situs minta verifikasi / verification required — " +
                        "buka bab di WebView dulu: $chapterUrl",
                )
            }
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code} — $url")
            }
            resp.body.string()
        }
        val root = runCatching { JSONObject(body) }.getOrNull()
            ?: runCatching { JSONArray(body) }.getOrNull()
            ?: return emptyList()
        val shape = when (version / 3) {
            1 -> (root as? JSONArray)?.let { array ->
                JSONObject()
                    .put("c", array.optLong(0))
                    .put("d", array.optText(2))
            }
            2 -> (root as? JSONObject)?.optJSONObject("r")
            else -> root as? JSONObject
        } ?: return emptyList()
        if (shape.optLong("c") != chapterId) return emptyList()
        val data = shape.optText("d") ?: return emptyList()
        val decoded = when (version % 3) {
            1 -> String(
                Base64.decode(data, Base64.URL_SAFE),
                Charsets.UTF_8,
            )
            2 -> {
                val bytes = Base64.decode(data, Base64.URL_SAFE)
                val hexKey = manifest.optText("k").orEmpty()
                val keyBytes = hexKey.chunked(2)
                    .mapNotNull { it.toIntOrNull(16)?.toByte() }
                if (keyBytes.isNotEmpty()) {
                    for (i in bytes.indices) {
                        bytes[i] = (bytes[i].toInt() xor
                            keyBytes[i % keyBytes.size].toInt()).toByte()
                    }
                }
                String(bytes, Charsets.UTF_8)
            }
            else -> data
        }
        val array = runCatching { JSONArray(decoded) }.getOrNull()
            ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val page = array.optJSONObject(index) ?: return@mapNotNull null
            val number = page.optInt("n", index + 1)
            val image = page.optText("src")
                ?: page.optText("srcset")?.let { srcset ->
                    // Largest candidate is listed last: "url 800w".
                    srcset.split(',').lastOrNull()?.trim()
                        ?.substringBefore(' ')?.ifBlank { null }
                }
                ?: return@mapNotNull null
            number to image
        }.distinctBy { it.first }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private fun parseStatus(status: String?): Int =
        when (status?.lowercase()) {
            "ongoing" -> SManga.ONGOING
            "completed" -> SManga.COMPLETED
            "hiatus", "paused" -> SManga.ON_HIATUS
            "dropped", "cancelled", "canceled" -> SManga.CANCELLED
            else -> SManga.UNKNOWN
        }

    /** "21 Dec" -> (day, month). */
    private fun parseLabelDate(label: String?, year: Int): Pair<Int, Int>? {
        if (label.isNullOrBlank()) return null
        val parts = label.trim().split(' ')
        if (parts.size < 2) return null
        val day = parts[0].toIntOrNull() ?: return null
        val month = MONTHS[parts[1].take(3).lowercase()] ?: return null
        return day to month
    }

    private fun labelDateMillis(day: Int, month: Int, year: Int): Long =
        runCatching {
            val format = SimpleDateFormat("yyyy-M-d", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            format.parse("$year-$month-$day")?.time ?: 0L
        }.getOrDefault(0L)

    private fun JSONArray?.names(): String? {
        if (this == null) return null
        return (0 until length()).mapNotNull { index ->
            optText(index) ?: optJSONObject(index)?.optText("name")
        }.distinct().joinToString().ifEmpty { null }
    }

    private fun hmac(key: ByteArray, message: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(message.toByteArray(Charsets.UTF_8))
    }

    private suspend fun fetchProps(url: String): JSONObject {
        val html = fetchText(url)
        val json = Jsoup.parse(html).selectFirst("script[data-page]")
            ?.data()?.trim().orEmpty()
        if (json.isEmpty()) {
            throw IOException(
                "Situs minta verifikasi / verification required — " +
                    "buka di WebView: $url",
            )
        }
        return JSONObject(json).optJSONObject("props")
            ?: throw IOException("Data situs kosong / empty site data — $url")
    }

    private suspend fun fetchJson(url: String): JSONObject =
        JSONObject(fetchText(url))

    private suspend fun fetchText(url: String): String = try {
        client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private val NUMBER_REGEX = Regex("""\d+(?:\.\d+)?""")
        private val MONTHS = mapOf(
            "jan" to 1, "feb" to 2, "mar" to 3, "apr" to 4,
            "may" to 5, "jun" to 6, "jul" to 7, "aug" to 8,
            "sep" to 9, "oct" to 10, "nov" to 11, "dec" to 12,
        )

        // Reader seal key as derived by the site's own reader JS
        // (app bundle, 29 Dec 2026). If the site rotates it, the
        // manifest stops opening and getPageList falls back to
        // page 1 plus the honest WebView error path.
        private val READER_KEY = byteArrayOf(
            0x14, 0x3d, 0x17, 0xcc.toByte(), 0x4f, 0xbf.toByte(),
            0x2e, 0x4e, 0x94.toByte(), 0x41, 0xe4.toByte(), 0x93.toByte(),
            0xc4.toByte(), 0x76, 0x5c, 0x91.toByte(), 0x5c, 0xe5.toByte(),
            0x5d, 0x6d, 0x0f, 0x7b, 0xf1.toByte(), 0xb4.toByte(),
            0x5a, 0xf3.toByte(), 0x2f, 0x5d, 0x76, 0xa7.toByte(),
            0x69, 0x9c.toByte(),
        )
    }
}
