package eu.kanade.tachiyomi.extension.id.hatsutr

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
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Hatsu (https://new.hatsu.to): Nuxt SSR: homepage cards /manga/<slug> (200), genre /genre/<slug> SSR (200, from site nav), detail chapters /manga/<slug>/chapter-N, reader images cdn.hatsu.id (200). /library is client-rendered (no cards in HTML) so search filters homepage+genre listing titles client-side; pagination not exposed in SSR -> single page. Ecchi/adult genres present -> MIXED.
 * versionId = 2 so the source ID differs from any Keiyoushi source of
 * the same name/lang. Own extension + site logo icon.
 */
class Hatsu : HttpSource() {
    init { HostLock.verify() }

    override val name = "Hatsu"
    override val baseUrl = "https://new.hatsu.to"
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
        var genre = ""
        filters.forEach { filter ->
            if (filter is GenreGroup) {
                filter.state.firstOrNull { it.state == Filter.TriState.STATE_INCLUDE }
                    ?.let { genre = it.slug }
            }
        }
        val template = when {
            genre.isNotBlank() && GENRE_URL.isNotBlank() -> GENRE_URL
            query.isNotBlank() -> SEARCH_URL
            else -> POPULAR_URL
        }
        return listing(page, template, query.trim(), genre)
    }

    private suspend fun listing(page: Int, template: String, query: String, genre: String): MangasPage {
        if (template.startsWith("API:")) return apiListing(page, template, query, genre)
        if (template == "CLIENT_HOME") {
            // Search page is client-rendered; filter the SSR homepage.
            if (page > 1) return MangasPage(emptyList(), false)
            val items = parseList(fetchDocument(POPULAR_URL))
                .filter { it.title.contains(query, ignoreCase = true) }
            return MangasPage(items, false)
        }
        val url = buildUrl(template, page, query, genre)
        val doc = fetchDocument(url)
        var items = parseList(doc)
        if (query.isNotBlank() && template == GENRE_URL) {
            items = items.filter { it.title.contains(query, ignoreCase = true) }
        }
        if (items.isEmpty() && page == 1 && query.isBlank()) {
            throw IOException("Tidak ada judul ditemukan / no titles parsed — $url")
        }
        val hasNext = PAGED && items.isNotEmpty() && (
            doc.select("a[href]").any { a ->
                val href = a.attr("href")
                href.contains("page=${page + 1}") || href.contains("/page/${page + 1}")
            } || items.size >= 20
            )
        return MangasPage(items, hasNext)
    }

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
            // Homepage hero slides link the detail page only from a
            // "Lihat Detail" button: no img/title text inside the
            // anchor, the real title is in its title attribute
            // ("Lihat detail <title>") and in the slide <h1>, and the
            // cover is the slide background img next to the anchor.
            // Cards carry the title in .ctitle / img alt. Taking the
            // anchor text first showed "Lihat Detail" + blank cover
            // for every hero-only series (user screenshot 27 Dec 2026).
            val cardTitle = anchors.firstNotNullOfOrNull { a ->
                a.selectFirst(".ctitle")?.text()?.trim()?.takeIf { it.length > 2 }
            }
            val alt = anchors.firstNotNullOfOrNull { a ->
                a.select("img").firstNotNullOfOrNull { img ->
                    img.attr("alt").trim().removePrefix("Cover ")
                        .takeIf {
                            it.length > 2 && !it.equals("No Cover", true) &&
                                !it.equals("Lihat Detail", true)
                        }
                }
            }
            val attrTitle = anchors.firstNotNullOfOrNull { a ->
                a.attr("title").trim()
                    .replace(Regex("""^Lihat detail\s+""", RegexOption.IGNORE_CASE), "")
                    .takeIf { it.length > 2 && !it.equals("Lihat Detail", true) }
            }
            val slideTitle = anchors.firstNotNullOfOrNull { a ->
                a.parents().firstOrNull { it.hasClass("slide") }
                    ?.selectFirst("h1")?.text()?.trim()?.takeIf { it.length > 2 }
            }
            val text = anchors.map { it.text().trim() }
                .flatMap { it.lines() }
                .map { it.trim() }
                .filter {
                    it.length > 2 && !it.startsWith("Chapter", true) &&
                        !it.equals("Start Reading", true) &&
                        !it.equals("Lihat Detail", true) &&
                        !it.equals("Baca Sekarang", true) &&
                        !it.equals("No Cover", true) && it.toFloatOrNull() == null
                }
                .maxByOrNull { it.length }
            val title = cardTitle ?: alt ?: attrTitle ?: slideTitle ?: text
                ?: return@mapNotNull null
            val cover = anchors.firstNotNullOfOrNull { a ->
                a.select("img").firstNotNullOfOrNull { imgUrl(it) }
            } ?: anchors.firstNotNullOfOrNull { a ->
                a.parents().firstOrNull { it.hasClass("slide") }
                    ?.select("img")?.firstNotNullOfOrNull { imgUrl(it) }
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

    private fun parseDetails(doc: Document, manga: SManga): SManga {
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
            thumbnail_url = doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?.trim()?.takeIf { it.startsWith("http") } ?: manga.thumbnail_url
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
        // The detail DOM only renders the newest ~32 chapters (virtual
        // scroll) and Jsoup glues .cnum/.cdate/.views spans together
        // ("Chapter 9272 bulan lalu 👁 123", date parsed as 9272
        // months -> year 1964; user screenshot 29 Dec 2026). The
        // __NUXT_DATA__ payload carries every chapter with a clean
        // number + ISO createdAt, so read chapters from there first.
        parseNuxtChapters(doc, seriesSlug).takeIf { it.isNotEmpty() }?.let { return it }
        val chapters = doc.select("a[href]").mapNotNull { a ->
            val href = a.absUrl("href").ifBlank { a.attr("href").trim() }
            if (!CHAPTER_REGEX.containsMatchIn(href)) return@mapNotNull null
            // Detail pages also link other series' chapters (recommendations).
            if (seriesSlug.isNotBlank() && seriesSlug !in href) return@mapNotNull null
            val number = (NUMBER_REGEX.find(href)?.groupValues?.get(1)
                ?: NUMBER_REGEX.find(a.selectFirst(".cnum")?.text().orEmpty())?.groupValues?.get(1))
                ?.replace(Regex("""^(\d+)-(\d+)$"""), "$1.$2")?.toFloatOrNull() ?: -1f
            // Skip "Mulai dari Awal" / "Chapter Terbaru" shortcut anchors:
            // they duplicate chapter 1 / the latest chapter and would win
            // distinctBy with a nameless entry.
            val cnum = a.selectFirst(".cnum")?.text()?.trim().orEmpty()
            if (cnum.isBlank() && a.text().contains("chapter", true) &&
                NUMBER_REGEX.find(a.text()) == null
            ) {
                return@mapNotNull null
            }
            val name = if (number >= 0) {
                "Chapter ${formatNumber(number)}"
            } else {
                cnum.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            }
            // Proper chapter rows (.cnum/.cdate) must win distinctBy
            // over shortcut anchors to the same chapter URL.
            (cnum.isNotBlank()) to SChapter.create().apply {
                url = pathOf(href)
                this.name = name
                chapter_number = number
                date_upload = parseRelativeDate(
                    a.selectFirst(".cdate")?.text().orEmpty(),
                )
            }
        }.sortedByDescending { it.first }
            .map { it.second }
            .distinctBy { it.url }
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

    /**
     * Chapters from the Nuxt devalue payload (`#__NUXT_DATA__`): a flat
     * JSON array where dict values / list items are indices into the
     * same array. The manga object (slug == series slug) holds
     * chapters -> {chapters: [chapter indices], count, hasMore}; each
     * chapter object has number + createdAt. Verified live 29 Dec 2026
     * on Magic Emperor: 963 chapters, 954 down to 1, fractional
     * numbers included (781.5 -> /chapter-781.5).
     */
    private fun parseNuxtChapters(doc: Document, seriesSlug: String): List<SChapter> {
        if (seriesSlug.isBlank()) return emptyList()
        val payloadText = doc.selectFirst("script#__NUXT_DATA__")?.data()?.trim().orEmpty()
        if (payloadText.isBlank()) return emptyList()
        val payload = runCatching { JSONArray(payloadText) }.getOrNull() ?: return emptyList()
        fun resolve(value: Any?): Any? =
            if (value is Number) payload.opt(value.toInt()) else value
        fun field(obj: JSONObject, key: String): Any? = resolve(obj.opt(key))

        var chapterList: JSONArray? = null
        for (i in 0 until payload.length()) {
            val obj = payload.optJSONObject(i) ?: continue
            if (!obj.has("slug") || !obj.has("chapters")) continue
            if (field(obj, "slug")?.toString() != seriesSlug) continue
            val chaptersObj = field(obj, "chapters") as? JSONObject ?: continue
            chapterList = field(chaptersObj, "chapters") as? JSONArray
            if (chapterList != null) break
        }
        val list = chapterList ?: return emptyList()
        val chapters = mutableListOf<SChapter>()
        for (i in 0 until list.length()) {
            val obj = resolve(list.opt(i)) as? JSONObject ?: continue
            val number = (field(obj, "number") as? Number)?.toFloat() ?: continue
            if (number < 0) continue
            chapters += SChapter.create().apply {
                url = "/manga/$seriesSlug/chapter-${formatNumber(number)}"
                name = "Chapter ${formatNumber(number)}"
                chapter_number = number
                date_upload = parseIsoDate(field(obj, "createdAt")?.toString().orEmpty())
            }
        }
        return chapters.distinctBy { it.url }
            .sortedByDescending { it.chapter_number }
    }

    private fun parseIsoDate(text: String): Long {
        if (text.isBlank()) return 0L
        for (pattern in listOf("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'")) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.ROOT)
                    .apply { timeZone = TimeZone.getTimeZone("UTC") }
                    .parse(text)?.time
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return 0L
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
            "minute", "minutes", "menit" -> 60_000L
            "hour", "hours", "jam" -> 3_600_000L
            "day", "days", "hari" -> DAY_MS
            "week", "weeks", "minggu" -> 7 * DAY_MS
            "month", "months", "bulan" -> 30 * DAY_MS
            "year", "years", "tahun" -> 365 * DAY_MS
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

    override fun getFilterList(): FilterList = FilterList(GenreGroup(GENRES))

    private class GenreFilter(name: String, val slug: String) : Filter.TriState(name)

    private class GenreGroup(genres: List<Pair<String, String>>) :
        Filter.Group<GenreFilter>("Genre", genres.map { (name, slug) -> GenreFilter(name, slug) })

    private companion object {
        const val DAY_MS = 86_400_000L
        const val POPULAR_URL = "https://new.hatsu.to/"
        const val LATEST_URL = "https://new.hatsu.to/"
        const val SEARCH_URL = "CLIENT_HOME"
        const val GENRE_URL = "https://new.hatsu.to/genre/{genre}"
        const val PAGE_HOST = "cdn.hatsu.id"
        const val PAGED = false
        const val SINGLE_CHAPTER = false
        val DETAIL_REGEX = Regex("""/manga/[^/]+/?$""")
        val CHAPTER_REGEX = Regex("""/manga/[^/]+/chapter-[^/]+/?$""")
        val NUMBER_REGEX = Regex("""(?:chapter[-/ ]?|ch\.?\s*)([\d]+(?:[.-][\d]+)?)""", RegexOption.IGNORE_CASE)
        val RELATIVE_REGEX = Regex(
            """(\d+)\s*(seconds?|minutes?|hours?|days?|weeks?|months?|years?|detik|menit|jam|hari|minggu|bulan|tahun)\b""",
        )
        val IMAGE_URL_REGEX = Regex("""https?://[^\s"'\\]+\.(?:jpg|jpeg|png|webp|avif)(?:\?[^\s"'\\]*)?""")
        val GENRES: List<Pair<String, String>> = listOf(
            "Action" to "action",
            "Adventure" to "adventure",
            "Comedy" to "comedy",
            "Drama" to "drama",
            "Ecchi" to "ecchi",
            "Fantasy" to "fantasy",
            "Isekai" to "isekai",
            "Josei" to "josei",
            "Romance" to "romance",
            "School Life" to "school-life",
            "Seinen" to "seinen",
            "Shoujo" to "shoujo",
            "Shounen" to "shounen",
            "Slice Of Life" to "slice-of-life",
            "Supernatural" to "supernatural",
        )
    }
}
