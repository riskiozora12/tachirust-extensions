package eu.kanade.tachiyomi.extension.id.ikirutr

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
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.util.Locale

/**
 * Ikiru (https://v1.ikiru.ws): Nuxt SSR: /advanced-search?page=N&q= (200, q proven, sort values popular/update from site select), detail /series/<slug>, reader /series/<slug>/chapter/N pages cdn.ikiru.app avif (200). Adult/ecchi/smut filters on site -> MIXED.
 * versionId = 2 so the source ID differs from any Keiyoushi source of
 * the same name/lang. Own extension + site logo icon.
 */
class Ikiru : HttpSource() {
    init { HostLock.verify() }

    override val name = "Ikiru"
    override val baseUrl = "https://v1.ikiru.ws"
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
        val included = mutableListOf<String>()
        var extraParams = ""
        val excluded = mutableSetOf<String>()
        filters.forEach { filter ->
            when (filter) {
                is SortFilter -> if (filter.value.isNotBlank()) {
                    extraParams += "&sort=${filter.value}"
                }
                is StatusFilter -> if (filter.value.isNotBlank()) {
                    extraParams += "&status=${filter.value}"
                }
                is TypeFilter -> if (filter.value.isNotBlank()) {
                    extraParams += "&type=${filter.value}"
                }
                else -> Unit
            }
            if (filter is GenreGroup) {
                filter.state.forEach { g ->
                    when (g.state) {
                        Filter.TriState.STATE_INCLUDE -> included += g.slug
                        Filter.TriState.STATE_EXCLUDE ->
                            excluded += g.name.lowercase(Locale.ROOT)
                    }
                }
            }
        }
        val extraGenres = included.drop(1)
        val genre = (listOfNotNull(included.firstOrNull()) + extraGenres).joinToString(",")
        val template = when {
            genre.isNotBlank() && GENRE_URL.isNotBlank() -> GENRE_URL
            query.isNotBlank() -> SEARCH_URL
            else -> POPULAR_URL
        }
        val result = listing(page, template + extraParams, query.trim(), genre)
        val extra = emptyList<String>()
        val filtered = result.mangas.filter { manga ->
            val genres = manga.genre.orEmpty().split(",")
                .map { it.trim().lowercase(Locale.ROOT).replace(' ', '-') }
            (extra.isEmpty() || genres.containsAll(extra)) &&
                genres.none { it.replace('-', ' ') in excluded }
        }
        return MangasPage(filtered, result.hasNextPage)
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
                Regex("[?&]page=${page + 1}(?:&|$)").containsMatchIn(href) ||
                Regex("/page/${page + 1}(?:/|\\?|$)").containsMatchIn(href)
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

    private fun parseDetails(doc: Document, manga: SManga): SManga {
        val title = doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: manga.title
        val genres = doc.select("a[href*=/genre/], a[href*=/category/], a[href*=/tag/], a[href*=/tax/]")
            .filter { it.closest("nav, header, footer") == null }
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
                "belum tamat" in body -> SManga.ONGOING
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
        val chapters = doc.select("a[href]").mapNotNull { a ->
            val href = a.absUrl("href").ifBlank { a.attr("href").trim() }
            if (!CHAPTER_REGEX.containsMatchIn(href)) return@mapNotNull null
            // Detail pages also link other series' chapters (recommendations).
            if (seriesSlug.isNotBlank() && seriesSlug !in href) return@mapNotNull null
            val number = (NUMBER_REGEX.find(href)?.groupValues?.get(1)
                ?: NUMBER_REGEX.find(a.text())?.groupValues?.get(1))
                ?.replace(Regex("""^(\d+)-(\d+)$"""), "$1.$2")?.toFloatOrNull() ?: -1f
            val name = a.text().lines().map { it.trim() }
                .firstOrNull { it.contains("chapter", true) && it.length < 80 }
                ?: if (number >= 0) "Chapter ${formatNumber(number)}" else a.text().trim()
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

    override fun getFilterList(): FilterList = FilterList(SortFilter(), StatusFilter(), TypeFilter(), GenreGroup(GENRES))


    private class SortFilter : Filter.Select<String>("Urutan", SORT_NAMES) {
        val value: String get() = SORT_VALUES[state]
    }
    private class StatusFilter : Filter.Select<String>("Status", STATUS_NAMES) {
        val value: String get() = STATUS_VALUES[state]
    }
    private class TypeFilter : Filter.Select<String>("Tipe", TYPE_NAMES) {
        val value: String get() = TYPE_VALUES[state]
    }
    private class GenreFilter(name: String, val slug: String) : Filter.TriState(name)

    private class GenreGroup(genres: List<Pair<String, String>>) :
        Filter.Group<GenreFilter>("Genre", genres.map { (name, slug) -> GenreFilter(name, slug) })

    private companion object {
        const val DAY_MS = 86_400_000L
        const val POPULAR_URL = "https://v1.ikiru.ws/advanced-search?sort=popular&page={page}"
        const val LATEST_URL = "https://v1.ikiru.ws/advanced-search?sort=update&page={page}"
        const val SEARCH_URL = "https://v1.ikiru.ws/advanced-search?q={query}&page={page}"
        const val GENRE_URL = "https://v1.ikiru.ws/advanced-search?genre={genre}&page={page}"
        const val PAGE_HOST = "cdn.ikiru.app"
        const val PAGED = true
        const val SINGLE_CHAPTER = false
        val DETAIL_REGEX = Regex("""/series/[^/]+/?$""")
        val CHAPTER_REGEX = Regex("""/series/[^/]+/chapter/[^/]+/?$""")
        val NUMBER_REGEX = Regex("""(?:chapter[-/ ]?|ch\.?\s*)([\d]+(?:[.-][\d]+)?)""", RegexOption.IGNORE_CASE)
        val RELATIVE_REGEX = Regex(
            """(\d+)\s*(seconds?|minutes?|hours?|days?|weeks?|months?|years?|detik|menit|jam|hari|minggu|bulan|tahun)\b""",
        )
        val IMAGE_URL_REGEX = Regex("""https?://[^\s"'\\]+\.(?:jpg|jpeg|png|webp|avif)(?:\?[^\s"'\\]*)?""")
        private val SORT_NAMES = arrayOf("Populer", "Terbaru", "Seri Baru", "Rating", "A-Z")
        private val SORT_VALUES = arrayOf("popular", "update", "added", "rating", "title")
        private val STATUS_NAMES = arrayOf("Semua", "Ongoing", "Completed")
        private val STATUS_VALUES = arrayOf("", "Ongoing", "Completed")
        private val TYPE_NAMES = arrayOf("Semua", "Manga", "Manhwa", "Manhua", "Novel")
        private val TYPE_VALUES = arrayOf("", "Manga", "Manhwa", "Manhua", "Novel")
        val GENRES: List<Pair<String, String>> = listOf("Action" to "Action", "Adult" to "Adult", "Adventure" to "Adventure", "Bocil" to "Bocil", "Business" to "Business", "Comedy" to "Comedy", "Demons" to "Demons", "Doujinshi" to "Doujinshi", "Drama" to "Drama", "Ecchi" to "Ecchi", "Entertainment" to "Entertainment", "Fantasy" to "Fantasy", "Gender Bender" to "Gender Bender", "Gore" to "Gore", "Harem" to "Harem", "Healing" to "Healing", "Hentai" to "Hentai", "Historical" to "Historical", "Horror" to "Horror", "Isekai" to "Isekai", "Josei" to "Josei", "Lolicon" to "Lolicon", "Magic" to "Magic", "Martial Arts" to "Martial Arts", "Mature" to "Mature", "Mecha" to "Mecha", "Medical" to "Medical", "Music" to "Music", "Mystery" to "Mystery", "One-Shot" to "One-Shot", "Parody" to "Parody", "Posession" to "Posession", "Psychological" to "Psychological", "Regresi" to "Regresi", "Romance" to "Romance", "School Life" to "School Life", "Sci-fi" to "Sci-fi", "Seinen" to "Seinen", "Shotacon" to "Shotacon", "Shoujo" to "Shoujo", "Shoujo Ai" to "Shoujo Ai", "Shounen" to "Shounen", "Shounen Ai" to "Shounen Ai", "Smut" to "Smut", "Sports" to "Sports", "Supernatural" to "Supernatural", "Time Travel" to "Time Travel", "Tragedy" to "Tragedy", "Transmigation" to "Transmigation", "Yaoi" to "Yaoi", "Yuri" to "Yuri")
    }
}
