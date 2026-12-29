package eu.kanade.tachiyomi.extension.id.keikomiktr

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
import java.util.Locale

/**
 * Keikomik (https://keikomik.site): Next.js; detail chapters
 * /chapter/<slug>-chapter-N, reader images kreisnow.web.id.
 * Catalog/search via the site's own JSON API (live-proven 29 Dec 2026,
 * P7-101): GET /api/list?page=N&limit=18[&genre=<Name>][&sort=views|
 * UpdateAt&direction=desc] -> {data:[{slug,name,image}],hasNextPage};
 * GET /api/search?q= -> [{slug,name,image}] (complete match list).
 * Genre values are display names (Action, Sci-Fi, ...), not slugs.
 * versionId = 2 so the source ID differs from any Keiyoushi source of
 * the same name/lang. Own extension + site logo icon.
 */
class Keikomik : HttpSource() {
    init { HostLock.verify() }

    override val name = "Keikomik"
    override val baseUrl = "https://keikomik.site"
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

    private suspend fun fetchJsonArray(url: String): org.json.JSONArray {
        val response = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry()
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        response.use {
            if (!it.isSuccessful) throw IOException("HTTP ${it.code} — $url")
            return try {
                org.json.JSONArray(it.body.string())
            } catch (e: Exception) {
                throw IOException("Respons bukan JSON / non-JSON response — $url", e)
            }
        }
    }

    // ------------------------------------------------------------- lists

    override suspend fun getPopularManga(page: Int): MangasPage =
        apiList(page, genre = "", sort = "views")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        apiList(page, genre = "", sort = "UpdateAt")

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        var genre = ""
        filters.forEach { filter ->
            if (filter is GenreGroup) {
                filter.state.firstOrNull { it.state == Filter.TriState.STATE_INCLUDE }
                    ?.let { genre = it.slug }
            }
        }
        // /api/search returns the complete match list (no paging, no
        // genre field), so a query takes precedence over the genre.
        if (query.isNotBlank()) return apiSearch(page, query.trim())
        return apiList(page, genre = genre, sort = "UpdateAt")
    }

    private suspend fun apiList(page: Int, genre: String, sort: String): MangasPage {
        val builder = "$baseUrl/api/list".toHttpUrl().newBuilder()
            .addQueryParameter("page", page.toString())
            .addQueryParameter("limit", "18")
            .addQueryParameter("sort", sort)
            .addQueryParameter("direction", "desc")
        if (genre.isNotBlank()) builder.addQueryParameter("genre", genre)
        val json = fetchJson(builder.build().toString())
        val data = json.optJSONArray("data")
        val items = mutableListOf<SManga>()
        if (data != null) {
            for (i in 0 until data.length()) {
                val obj = data.optJSONObject(i) ?: continue
                val slug = obj.optText("slug").orEmpty().trim()
                val title = obj.optText("name").orEmpty().trim()
                if (slug.isBlank() || title.isBlank()) continue
                items += SManga.create().apply {
                    url = "/komik/$slug"
                    this.title = title
                    thumbnail_url = obj.optText("image").orEmpty().trim()
                        .takeIf { it.startsWith("http") }
                    initialized = false
                }
            }
        }
        if (items.isEmpty() && page == 1) {
            throw IOException("Tidak ada judul ditemukan / no titles — genre=$genre")
        }
        return MangasPage(items, json.optBoolean("hasNextPage") && items.isNotEmpty())
    }

    private suspend fun apiSearch(page: Int, query: String): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val searchUrl = "$baseUrl/api/search".toHttpUrl().newBuilder()
            .addQueryParameter("q", query).build().toString()
        val array = fetchJsonArray(searchUrl)
        val items = mutableListOf<SManga>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val slug = obj.optText("slug").orEmpty().trim()
            val title = obj.optText("name").orEmpty().trim()
            if (slug.isBlank() || title.isBlank()) continue
            items += SManga.create().apply {
                url = "/komik/$slug"
                this.title = title
                thumbnail_url = obj.optText("image").orEmpty().trim()
                    .takeIf { it.startsWith("http") }
                initialized = false
            }
        }
        return MangasPage(items.distinctBy { it.url }, false)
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
        // __NEXT_DATA__ item carries genre/author/status/description;
        // the rendered page has no genre anchors at all.
        val item = doc.selectFirst("script#__NEXT_DATA__")?.data()
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?.optJSONObject("props")?.optJSONObject("pageProps")
            ?.optJSONObject("item")
        val title = item?.optText("name")?.trim()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: manga.title
        val genreArray = item?.optJSONArray("genre")
        val genres = if (genreArray != null) {
            (0 until genreArray.length()).mapNotNull {
                (genreArray.opt(it) as? String)?.trim()?.takeIf { g -> g.isNotBlank() }
            }.distinct()
        } else {
            doc.select("a[href*=/genre/], a[href*=/category/], a[href*=/tag/], a[href*=/tax/]")
                .map { it.text().trim() }
                .filter { it.isNotBlank() && it.length < 40 }
                .distinct()
        }
        val description = item?.optText("description")?.trim()?.takeIf { it.isNotBlank() }
            ?: doc.select("p").map { it.text().trim() }
                .filter { it.length > 60 }
                .maxByOrNull { it.length }
            ?: doc.selectFirst("meta[name=description]")?.attr("content")?.trim()
            ?: doc.selectFirst("meta[property=og:description]")?.attr("content")?.trim()
        val statusText = item?.optText("status")?.lowercase(Locale.ROOT).orEmpty()
        val body = doc.body()?.text()?.lowercase(Locale.ROOT).orEmpty()
        return SManga.create().apply {
            url = manga.url
            this.title = title
            thumbnail_url = item?.optText("image")?.trim()?.takeIf { it.startsWith("http") }
                ?: doc.selectFirst("meta[property=og:image]")?.attr("content")
                    ?.trim()?.takeIf { it.startsWith("http") } ?: manga.thumbnail_url
            author = item?.optText("author")?.trim()?.takeIf { it.isNotBlank() }
            this.description = description?.takeIf { it.isNotBlank() }
            genre = genres.joinToString().takeIf { it.isNotBlank() }
            status = when {
                "completed" in statusText || "tamat" in statusText -> SManga.COMPLETED
                "hiatus" in statusText -> SManga.ON_HIATUS
                "ongoing" in statusText || "berjalan" in statusText -> SManga.ONGOING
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
        // Primary: __NEXT_DATA__ komikList carries every chapter the site
        // still serves, with epoch CreateAt. Anchor text merges the name
        // with the relative date ("Chapter 286 1 bulan yang lalu"), so
        // anchors are only a fallback with that suffix stripped.
        val payload = doc.selectFirst("script#__NEXT_DATA__")?.data()
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?.optJSONObject("props")?.optJSONObject("pageProps")
            ?.optJSONArray("komikList")
        if (payload != null && seriesSlug.isNotBlank()) {
            val fromPayload = (0 until payload.length()).mapNotNull { i ->
                val obj = payload.optJSONObject(i) ?: return@mapNotNull null
                val number = obj.optDouble("id", -1.0)
                if (number < 0) return@mapNotNull null
                val label = formatNumber(number.toFloat())
                SChapter.create().apply {
                    url = "/chapter/$seriesSlug-chapter-$label"
                    name = "Chapter $label"
                    chapter_number = number.toFloat()
                    date_upload = obj.optLong("CreateAt")
                        .takeIf { it > 0 } ?: obj.optLong("UpdateAt")
                }
            }.distinctBy { it.url }
                .sortedByDescending { it.chapter_number }
            if (fromPayload.isNotEmpty()) return fromPayload
        }
        val chapters = doc.select("a[href]").mapNotNull { a ->
            val href = a.absUrl("href").ifBlank { a.attr("href").trim() }
            if (!CHAPTER_REGEX.containsMatchIn(href)) return@mapNotNull null
            // Detail pages also link other series' chapters (recommendations).
            if (seriesSlug.isNotBlank() && seriesSlug !in href) return@mapNotNull null
            val number = (NUMBER_REGEX.find(href)?.groupValues?.get(1)
                ?: NUMBER_REGEX.find(a.text())?.groupValues?.get(1))
                ?.replace(Regex("""^(\d+)-(\d+)$"""), "$1.$2")?.toFloatOrNull() ?: -1f
            val name = if (number >= 0) {
                "Chapter ${formatNumber(number)}"
            } else {
                a.text().trim()
                    .replace(RELATIVE_SUFFIX_REGEX, "").trim()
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
                    "/ads/" !in lower && "/cover/" !in lower && "histats" !in lower &&
                    "keikomik%20img" !in lower && "logo" !in lower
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
        const val PAGE_HOST = "kreisnow.web.id"
        const val SINGLE_CHAPTER = false
        val CHAPTER_REGEX = Regex("""/chapter/[^/]+/?$""")
        val NUMBER_REGEX = Regex("""(?:chapter[-/ ]?|ch\.?\s*)([\d]+(?:[.-][\d]+)?)""", RegexOption.IGNORE_CASE)
        val RELATIVE_REGEX = Regex(
            """(\d+)\s*(seconds?|minutes?|hours?|days?|weeks?|months?|years?|detik|menit|jam|hari|minggu|bulan|tahun)\b""",
        )
        val RELATIVE_SUFFIX_REGEX = Regex(
            """\s*\d+\s*(?:seconds?|minutes?|hours?|days?|weeks?|months?|years?|detik|menit|jam|hari|minggu|bulan|tahun)(?:\s+yang\s+lalu|\s+ago)?\s*$""",
            RegexOption.IGNORE_CASE,
        )
        val IMAGE_URL_REGEX = Regex("""https?://[^\s"'\\]+\.(?:jpg|jpeg|png|webp|avif)(?:\?[^\s"'\\]*)?""")
        val GENRES: List<Pair<String, String>> = listOf(
            "Action" to "Action",
            "Adventure" to "Adventure",
            "Comedy" to "Comedy",
            "Fantasy" to "Fantasy",
            "Horror" to "Horror",
            "Isekai" to "Isekai",
            "Mystery" to "Mystery",
            "Romance" to "Romance",
            "Sci-Fi" to "Sci-Fi",
            "Slice of Life" to "Slice of Life",
            "Supernatural" to "Supernatural",
        )
    }
}
