package eu.kanade.tachiyomi.extension.id.komikavtr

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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.util.Locale

/**
 * Komik AV (https://komikav.net): Qwik SSR: /popular/, homepage latest, /search/<query>/ (200, proven), /tax/genre/<slug>/ from detail, detail /manga/<slug>/ chapters chapter-N, reader images imgkomik.xyz (200); covers are data-src. Many cover URLs point at dead/hijacked hosts (cdn*.manhwature.com 404 via i0.wp.com, s3.imgkomik.xyz signed URLs 502, cdn.imgkomik.xyz/komikcast03.com returns an HTML page) while s1/cdn4.imgkomik.xyz covers work — dead covers are replaced from the Shinigami catalogue by exact title match (proven 27 Dec 2026: 19/26 dead covers on latest+popular repaired, rest keep the original URL). Pagination is cumulative SSR (live-proven 29 Dec 2026, P7-102): ?page=N on popular/home/genre/search renders the first N*18 cards, so page N slices drop((N-1)*18).take(18); hasNext while the cumulative list is full. Mixed catalogue -> MIXED.
 * versionId = 2 so the source ID differs from any Keiyoushi source of
 * the same name/lang. Own extension + site logo icon.
 */
class KomikAv : HttpSource() {
    init { HostLock.verify() }

    override val name = "Komik AV"
    override val baseUrl = "https://komikav.net"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    // ------------------------------------------------------------- HTTP

    private suspend fun fetchDocument(url: String): Document {
        val response = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry()
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        response.use {
            if (!it.isSuccessful) throw IOException("HTTP ${it.code} — $url")
            val html = it.body.string()
            if (html.isBlank()) throw IOException("Respons kosong / empty response — $url")
            if (html.contains("Just a moment", true) || html.contains("cf-challenge", true) ||
                html.contains("Attention Required", true)
            ) {
                throw IOException(
                    "Cloudflare challenge — buka situs di browser dulu / " +
                        "open the site in a browser first: $url",
                )
            }
            return Jsoup.parse(html, url)
        }
    }

    private suspend fun fetchJson(url: String): JSONObject {
        val response = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry()
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        response.use {
            if (!it.isSuccessful) throw IOException("HTTP ${it.code} — $url")
            return try {
                JSONObject(it.body.string())
            } catch (e: Exception) {
                throw IOException("Respons bukan JSON / non-JSON response — $url", e)
            }
        }
    }

    // ------------------------------------------------------------- lists

    override suspend fun getPopularManga(page: Int): MangasPage = listing(page, POPULAR_URL, "", "")

    override suspend fun getLatestUpdates(page: Int): MangasPage = listing(page, LATEST_URL, "", "")

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        // Checklist 31 Dec 2026: arsip /tax/genre/<slug>
        // satu saja, multi = gabungan/OR (maks 12).
        var genres = emptyList<String>()
        var sort = ""
        var type = ""
        filters.forEach { filter ->
            when (filter) {
                is GenreGroup -> genres = filter.values
                is SortFilter -> sort = filter.value
                is TypeFilter -> type = filter.value
                else -> Unit
            }
        }
        if (genres.isNotEmpty()) {
            if (genres.size > 12) {
                throw IOException("Maksimal 12 genre sekaligus")
            }
            val mangas = mutableListOf<SManga>()
            var hasNext = false
            for (genre in genres) {
                val result = listing(page, GENRE_URL, query.trim(), genre)
                mangas += result.mangas
                if (result.hasNextPage) hasNext = true
            }
            val deduped = mangas.distinctBy { it.url }
            return MangasPage(deduped, deduped.isNotEmpty() && hasNext)
        }
        val template = when {
            query.isNotBlank() -> SEARCH_URL
            type.isNotBlank() -> "$baseUrl/type/$type/?page={page}"
            sort == "latest" -> LATEST_URL
            sort == "az" -> "$baseUrl/comic-list/?page={page}"
            else -> POPULAR_URL
        }
        return listing(page, template, query.trim(), "")
    }

    private suspend fun listing(page: Int, template: String, query: String, genre: String): MangasPage {
        if (template.startsWith("API:")) return apiListing(page, template, query, genre)
        if (template == "CLIENT_HOME") {
            // Search page is client-rendered; filter the SSR homepage.
            if (page > 1) return MangasPage(emptyList(), false)
            val items = parseList(fetchDocument(POPULAR_URL))
                .filter { it.title.contains(query, ignoreCase = true) }
            return MangasPage(repairDeadCovers(items), false)
        }
        val url = buildUrl(template, page, query, genre)
        val doc = fetchDocument(url)
        var items = parseList(doc)
        if (query.isNotBlank() && template == GENRE_URL) {
            items = items.filter { it.title.contains(query, ignoreCase = true) }
        }
        if (items.isEmpty() && page == 1 && query.isBlank() && genre.isBlank()) {
            throw IOException("Tidak ada judul ditemukan / no titles parsed — $url")
        }
        // Cumulative SSR: ?page=N contains pages 1..N (18 cards each).
        val slice = items.drop((page - 1) * PAGE_SIZE).take(PAGE_SIZE)
        val hasNext = items.size >= page * PAGE_SIZE && slice.isNotEmpty()
        return MangasPage(repairDeadCovers(slice), hasNext)
    }

    /**
     * Cover hosts proven dead 27 Dec 2026 (user screenshot: Childhood
     * Friend / To Save Seven / Martial Peak / Keep A Low Profile blank
     * while s1.imgkomik.xyz covers showed): cdn*.manhwature.com files
     * are gone (404 direct and via i0.wp.com Photon), s3.imgkomik.xyz
     * signed cover URLs answer 502, and
     * cdn.imgkomik.xyz/komikcast03.com serves an HTML page instead of
     * the image. Replace only those covers, in parallel, from the
     * Shinigami catalogue on an exact (normalised) title or
     * alternative-title match; anything unmatched keeps its original
     * URL and a failed lookup never fails the listing.
     */
    private suspend fun repairDeadCovers(items: List<SManga>): List<SManga> {
        if (items.none { isDeadCover(it.thumbnail_url) }) return items
        return coroutineScope {
            items.map { manga ->
                async {
                    if (isDeadCover(manga.thumbnail_url)) {
                        fallbackCover(manga.title)?.let { manga.thumbnail_url = it }
                    }
                    manga
                }
            }.awaitAll()
        }
    }

    private fun isDeadCover(url: String?): Boolean {
        if (url.isNullOrBlank()) return true
        val lower = url.lowercase(Locale.ROOT)
        return "manhwature.com" in lower ||
            "://s3.imgkomik.xyz/" in lower ||
            "imgkomik.xyz/komikcast03.com/" in lower
    }

    private suspend fun fallbackCover(rawTitle: String): String? = runCatching {
        val title = rawTitle.replace(Regex("""\s*\([^)]*\)\s*$"""), "")
            .substringBefore(":").trim()
        if (title.isBlank()) return@runCatching null
        val url = "https://api.shinigami.io/v1/manga/list".toHttpUrl().newBuilder()
            .addQueryParameter("q", title)
            .addQueryParameter("offset", "0")
            .build().toString()
        val fallbackHeaders = headersBuilder()
            .set("Referer", "https://s1.shinigami.mx/")
            .set("Accept", "application/json")
            .build()
        val response = client.newCall(GET(url, fallbackHeaders)).awaitSuccessRetry()
        response.use {
            if (!it.isSuccessful) return@use null
            val data = JSONObject(it.body.string()).optJSONArray("data")
                ?: return@use null
            val wanted = normalizeTitle(title)
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                val titles = listOf(item.optText("title").orEmpty()) +
                    item.optText("alternative_title").orEmpty().split("|")
                if (titles.any { candidate ->
                        val n = normalizeTitle(candidate)
                        normalizeTitle(candidate) == wanted ||
                            (wanted.length >= 12 && n.startsWith(wanted))
                    }) {
                    return@use item.optText("cover_portrait_url").orEmpty().trim()
                        .ifBlank { item.optText("cover_image_url").orEmpty().trim() }
                        .takeIf { cover -> cover.startsWith("http") }
                }
            }
            null
        }
    }.getOrNull()

    private fun normalizeTitle(title: String): String =
        title.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "")

    private fun buildUrl(template: String, page: Int, query: String, genre: String): String =
        template.replace("{page}", page.toString())
            .replace("{genre}", genre)
            .replace("{query}", URLEncoder.encode(query, "UTF-8").replace("+", "%20"))

    /** DreamTeams-style JSON API listing; unused templates never reach here. */
    private suspend fun apiListing(page: Int, template: String, query: String, genre: String): MangasPage {
        val sort = if (template == "API:latest") "latest" else "popular"
        val builder = "https://api.dreamteams.ink/api/search".toHttpUrl().newBuilder()
            .addQueryParameter("type", "COMIC")
            .addQueryParameter("sort", sort)
            .addQueryParameter("limit", "30")
            .addQueryParameter("page", page.toString())
        if (query.isNotBlank()) builder.addQueryParameter("q", query)
        if (genre.isNotBlank()) builder.addQueryParameter("genre", genre)
        val json = fetchJson(builder.build().toString())
        val data = json.optJSONArray("data") ?: json.optJSONArray("items")
        val items = mutableListOf<SManga>()
        if (data != null) {
            for (i in 0 until data.length()) {
                val obj = data.optJSONObject(i) ?: continue
                val slug = obj.optText("slug").orEmpty().trim()
                val title = obj.optText("title").orEmpty().trim()
                if (slug.isBlank() || title.isBlank()) continue
                items += SManga.create().apply {
                    url = "/comic/$slug"
                    this.title = title
                    thumbnail_url = obj.optText("poster_image_url").orEmpty().trim()
                        .takeIf { it.startsWith("http") }
                    initialized = false
                }
            }
        }
        val total = json.optInt("total", items.size)
        return MangasPage(items, page * 30 < total)
    }

    private fun parseList(doc: Document): List<SManga> {
        val byUrl = linkedMapOf<String, MutableList<Element>>()
        doc.select("a[href]").forEach { a ->
            val href = a.absUrl("href").ifBlank { a.attr("href").trim() }
            if (DETAIL_REGEX.containsMatchIn(href)) {
                byUrl.getOrPut(pathOf(href)) { mutableListOf() }.add(a)
            }
        }
        return byUrl.mapNotNull { (path, anchors) ->
            val alt = anchors.firstNotNullOfOrNull { a ->
                a.select("img").firstNotNullOfOrNull { img ->
                    img.attr("alt").trim().removePrefix("Cover ").takeIf { it.length > 2 }
                }
            }
            val text = anchors.map { it.text().trim() }
                .flatMap { it.lines() }
                .map { it.trim() }
                .filter {
                    it.length > 2 && !it.startsWith("Chapter", true) &&
                        !it.equals("Start Reading", true) && it.toFloatOrNull() == null
                }
                .maxByOrNull { it.length }
            val title = alt ?: text ?: return@mapNotNull null
            val cover = anchors.firstNotNullOfOrNull { a ->
                a.select("img").firstNotNullOfOrNull { imgUrl(it) }
            }
            SManga.create().apply {
                url = path
                this.title = title
                thumbnail_url = cover
                initialized = false
            }
        }
    }

    private fun imgUrl(img: Element): String? {
        val candidates = listOf(
            img.attr("abs:data-src"),
            img.attr("abs:data-lazy-src"),
            img.attr("abs:src"),
            img.attr("data-srcset").substringBefore(" ").trim(),
            img.attr("srcset").substringBefore(" ").trim(),
        )
        return candidates.firstOrNull { c ->
            c.isNotBlank() && !c.startsWith("data:") &&
                !c.endsWith(".svg", true) && "logo" !in c.lowercase(Locale.ROOT)
        }?.let { if (it.startsWith("//")) "https:$it" else it }
    }

    private fun pathOf(href: String): String = runCatching {
        val uri = URI(href.trim())
        buildString {
            append(uri.rawPath.ifBlank { "/" })
            uri.rawQuery?.let { append("?").append(it) }
        }
    }.getOrDefault(href.trim().removePrefix(baseUrl))

    // ------------------------------------------------------------- detail

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val url = getMangaUrl(manga)
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(url)
        val details = if (fetchDetails) parseDetails(doc, manga) else manga
        val chapterList = if (fetchChapters) parseChapters(doc, manga, url) else chapters
        return SMangaUpdate(details, chapterList)
    }

    private suspend fun parseDetails(doc: Document, manga: SManga): SManga {
        val title = doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: manga.title
        val genres = doc.select("a[href*=/genre/], a[href*=/category/], a[href*=/tag/], a[href*=/tax/]")
            .map { it.text().trim() }
            .filter { it.isNotBlank() && it.length < 40 }
            .distinct()
        val description = doc.select("p").map { it.text().trim() }
            .filter { it.length > 60 }
            .maxByOrNull { it.length }
            ?: doc.selectFirst("meta[name=description]")?.attr("content")?.trim()
            ?: doc.selectFirst("meta[property=og:description]")?.attr("content")?.trim()
        val body = doc.body()?.text()?.lowercase(Locale.ROOT).orEmpty()
        return SManga.create().apply {
            url = manga.url
            this.title = title
            // og:image is the same dead cover on many series; keep a
            // repaired listing cover instead of overwriting it.
            thumbnail_url = doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?.trim()?.takeIf { it.startsWith("http") && !isDeadCover(it) }
                ?: manga.thumbnail_url?.takeIf { !isDeadCover(it) }
                ?: fallbackCover(title)
                ?: manga.thumbnail_url
            author = null
            this.description = description?.takeIf { it.isNotBlank() }
            genre = genres.joinToString().takeIf { it.isNotBlank() }
            status = when {
                "completed" in body || "tamat" in body -> SManga.COMPLETED
                "hiatus" in body -> SManga.ON_HIATUS
                "ongoing" in body || "berjalan" in body -> SManga.ONGOING
                else -> SManga.UNKNOWN
            }
            initialized = true
        }
    }

    private fun parseChapters(doc: Document, manga: SManga, mangaUrl: String): List<SChapter> {
        val seriesSlug = manga.url.trim('/').substringAfterLast('/')
        val chapters = doc.select("a[href]")
            .sortedByDescending { it.text().contains("chapter", true) && NUMBER_REGEX.containsMatchIn(it.text()) }
            .mapNotNull { a ->
            val href = a.absUrl("href").ifBlank { a.attr("href").trim() }
            if (!CHAPTER_REGEX.containsMatchIn(href)) return@mapNotNull null
            // Detail pages also link other series' chapters (recommendations).
            if (seriesSlug.isNotBlank() && seriesSlug !in href) return@mapNotNull null
            val number = (NUMBER_REGEX.find(href)?.groupValues?.get(1)
                ?: NUMBER_REGEX.find(a.text())?.groupValues?.get(1))
                ?.replace(Regex("""^(\d+)-(\d+)$"""), "$1.$2")?.toFloatOrNull() ?: -1f
            // Anchor text glues the relative date: "Chapter 28 3 bln lalu".
            val rawName = a.text().lines().map { it.trim() }
                .firstOrNull { it.contains("chapter", true) && it.length < 80 }
            val name = when {
                number >= 0 -> "Chapter ${formatNumber(number)}"
                rawName != null -> RELATIVE_SUFFIX_REGEX.replace(rawName, "").trim()
                else -> a.text().trim()
            }
            if (name.isBlank()) return@mapNotNull null
            SChapter.create().apply {
                url = pathOf(href)
                this.name = name
                chapter_number = number
                date_upload = parseRelativeDate(a.text())
            }
        }.distinctBy { it.url }
            .sortedByDescending { it.chapter_number }
        if (chapters.isNotEmpty()) return chapters
        if (SINGLE_CHAPTER) {
            return listOf(
                SChapter.create().apply {
                    url = manga.url
                    name = "Chapter 1"
                    chapter_number = 1f
                },
            )
        }
        throw IOException("Tidak ada chapter ditemukan / no chapters parsed — $mangaUrl")
    }

    private fun formatNumber(number: Float): String =
        if (number % 1f == 0f) number.toInt().toString() else number.toString()

    private fun parseRelativeDate(text: String, now: Long = System.currentTimeMillis()): Long {
        val clean = text.lowercase(Locale.ROOT)
        if (clean.contains("just now") || clean.contains("baru saja")) return now
        val match = RELATIVE_REGEX.find(clean) ?: return 0L
        val amount = match.groupValues[1].toLongOrNull() ?: return 0L
        val unitMs = when (match.groupValues[2]) {
            "second", "seconds", "detik" -> 1_000L
            "minute", "minutes", "menit", "mnt" -> 60_000L
            "hour", "hours", "jam" -> 3_600_000L
            "day", "days", "hari" -> DAY_MS
            "week", "weeks", "minggu", "mgg" -> 7 * DAY_MS
            "month", "months", "bulan", "bln" -> 30 * DAY_MS
            "year", "years", "tahun", "thn" -> 365 * DAY_MS
            else -> return 0L
        }
        return now - amount * unitMs
    }

    // ------------------------------------------------------------- reader

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter)
        val doc = fetchDocument(url)
        var images = doc.select("img").mapNotNull { imgUrl(it) }
            .filter { img ->
                val lower = img.lowercase(Locale.ROOT)
                !lower.endsWith(".gif") && "banner" !in lower && "avatar" !in lower &&
                    "gravatar" !in lower && "coming" !in lower && "-cover" !in lower &&
                    "/ads/" !in lower && "/cover/" !in lower && "histats" !in lower
            }
            .distinct()
        if (PAGE_HOST.isNotBlank()) {
            val hosted = images.filter { PAGE_HOST in it }
            if (hosted.isNotEmpty()) images = hosted
        }
        if (images.isEmpty()) {
            // Some readers keep page URLs only in the embedded JSON payload.
            images = IMAGE_URL_REGEX.findAll(doc.html()).map { it.value }
                .filter { PAGE_HOST.isBlank() || PAGE_HOST in it }
                .distinct().toList()
        }
        if (images.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — $url")
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String =
        if (manga.url.startsWith("http")) manga.url else baseUrl + manga.url

    override fun getChapterUrl(chapter: SChapter): String =
        if (chapter.url.startsWith("http")) chapter.url else baseUrl + chapter.url

    // ------------------------------------------------------------- filters

    override fun getFilterList(): FilterList = FilterList(
        Filter.Header(
            "Genre tercentang digabung (OR); arsip situs " +
                "satu genre saja. Urutan/Tipe hanya tanpa genre",
        ),
        SortFilter(), TypeFilter(), GenreGroup(),
    )


    private class SortFilter : Filter.Select<String>("Urutan", SORT_NAMES) {
        val value: String get() = SORT_VALUES[state]
    }
    private class TypeFilter : Filter.Select<String>("Tipe", TYPE_NAMES) {
        val value: String get() = TYPE_VALUES[state]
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


    private class GenreGroup : CheckGroup(
        "Genre (gabungan)",
        listOf(
            "Action" to "action", "Adventure" to "adventure", "Comedy" to "comedy",
            "Drama" to "drama", "Fantasy" to "fantasy", "Historical" to "historical",
            "Horror" to "horror", "Isekai" to "isekai", "Martial Arts" to "martial-arts",
            "Romance" to "romance", "School Life" to "school-life", "Seinen" to "seinen",
            "Shoujo" to "shoujo", "Shounen" to "shounen", "Slice Of Life" to "slice-of-life",
            "Supernatural" to "supernatural", "Webtoons" to "webtoons",
        ),
    )

    private companion object {
        const val DAY_MS = 86_400_000L
        const val POPULAR_URL = "https://komikav.net/popular/?page={page}"
        const val LATEST_URL = "https://komikav.net/?page={page}"
        const val SEARCH_URL = "https://komikav.net/search/{query}/?page={page}"
        const val GENRE_URL = "https://komikav.net/tax/genre/{genre}/?page={page}"
        const val PAGE_HOST = "imgkomik"
        const val PAGE_SIZE = 18
        const val SINGLE_CHAPTER = false
        val DETAIL_REGEX = Regex("""/manga/[^/]+/?$""")
        val CHAPTER_REGEX = Regex("""/manga/[^/]+/chapter-[^/]+/?$""")
        val NUMBER_REGEX = Regex("""(?:chapter[-/ ]?|ch\.?\s*)([\d]+(?:[.-][\d]+)?)""", RegexOption.IGNORE_CASE)
        val RELATIVE_REGEX = Regex(
            """(\d+)\s*(seconds?|minutes?|hours?|days?|weeks?|months?|years?|detik|menit|mnt|jam|hari|minggu|mgg|bulan|bln|tahun|thn)\b""",
        )
        val RELATIVE_SUFFIX_REGEX = Regex(
            """\s*\d+\s*(?:seconds?|minutes?|hours?|days?|weeks?|months?|years?|detik|menit|mnt|jam|hari|minggu|mgg|bulan|bln|tahun|thn)\s*(?:ago|lalu)?\s*$""",
            RegexOption.IGNORE_CASE,
        )
        val IMAGE_URL_REGEX = Regex("""https?://[^\s"'\\]+\.(?:jpg|jpeg|png|webp|avif)(?:\?[^\s"'\\]*)?""")
        private val SORT_NAMES = arrayOf("Populer", "Terbaru", "A-Z")
        private val SORT_VALUES = arrayOf("popular", "latest", "az")
        private val TYPE_NAMES = arrayOf("Semua", "Manga", "Manhwa", "Manhua")
        private val TYPE_VALUES = arrayOf("", "manga", "manhwa", "manhua")
    }
}
