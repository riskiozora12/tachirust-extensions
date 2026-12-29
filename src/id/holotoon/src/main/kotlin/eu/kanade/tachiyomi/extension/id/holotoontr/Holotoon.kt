package eu.kanade.tachiyomi.extension.id.holotoontr

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.multisrc.hostlock.optText

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.FormBody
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
 * Holotoon (https://holodek.run): Astro SSR (holodek.run, given URL): /comic listing, /browse?sort=popular|latest&page=N&q=&genre= (genre values from site select; browse/search 200), detail /comic/<slug> chapters /read/<slug>/chapter-N. Detail is behind an age gate: GET /comic/<slug> 302 -> /age-gate until POST /api/age-consent (form redirect=<path>) sets the holo_age_ok cookie, so fetchDocument posts consent itself and retries once (user screenshot 27 Dec 2026: detail showed 0 chapters because the gate page was parsed). Reader /read/... has its own Cloudflare rule (user screenshot 28 Dec 2026: "Gagal untuk menembus Cloudflare" even after WebView, browse/detail fine): live-probed via phone proxy, plain/Accept-only/Sec-Fetch-only requests get 403 "Just a moment", adding the sec-ch-ua client hint alone flips reader to 200, so headersBuilder sends a Chrome-Android UA plus sec-ch-ua hints. Reader pages are the /image/comic/ panels only; novel chapters are article.novel-content text and error honestly. Adult/hentai genres -> MIXED.
 * versionId = 2 so the source ID differs from any Keiyoushi source of
 * the same name/lang. Own extension + site logo icon.
 */
class Holotoon : HttpSource() {
    init { HostLock.verify() }

    override val name = "Holotoon"
    override val baseUrl = "https://holodek.run"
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
            "Accept",
            "text/html,application/xhtml+xml,application/xml;q=0.9," +
                "image/avif,image/webp,*/*;q=0.8",
        )
        // The /read/ Cloudflare rule keys on the sec-ch-ua client hint:
        // without it reader is 403 "Just a moment" while browse/detail
        // pass; with it reader is 200 (live-probed 28 Dec 2026).
        .set("sec-ch-ua", "\"Chromium\";v=\"131\", \"Not_A Brand\";v=\"24\"")
        .set("sec-ch-ua-mobile", "?1")
        .set("sec-ch-ua-platform", "\"Android\"")
        .set("Sec-Fetch-Dest", "document")
        .set("Sec-Fetch-Mode", "navigate")
        .set("Sec-Fetch-Site", "same-origin")
        .set("Sec-Fetch-User", "?1")
        .set("Upgrade-Insecure-Requests", "1")

    // ------------------------------------------------------------- HTTP

    private suspend fun fetchDocument(url: String, ageConsentDone: Boolean = false): Document {
        val response = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry()
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        val html = response.use {
            if (!it.isSuccessful) throw IOException("HTTP ${it.code} — $url")
            it.body.string()
        }
        if (html.isBlank()) throw IOException("Respons kosong / empty response — $url")
        if (html.contains("Just a moment", true) || html.contains("cf-challenge", true) ||
            html.contains("Attention Required", true)
        ) {
            throw IOException(
                "Cloudflare challenge — buka situs di browser dulu / " +
                    "open the site in a browser first: $url",
            )
        }
        if ("/api/age-consent" in html) {
            // Age gate: detail redirects here until consent is posted.
            // Post it (sets holo_age_ok in the host cookie jar), then
            // retry the original URL once.
            if (ageConsentDone) {
                throw IOException(
                    "Age gate Holotoon tidak lolos / age gate still blocking — $url",
                )
            }
            postAgeConsent(url)
            return fetchDocument(url, ageConsentDone = true)
        }
        return Jsoup.parse(html, url)
    }

    private suspend fun postAgeConsent(redirectUrl: String) {
        val body = FormBody.Builder()
            .add("redirect", pathOf(redirectUrl))
            .build()
        val consentHeaders = headersBuilder()
            .set("Referer", "$baseUrl/age-gate")
            .build()
        try {
            client.newCall(POST("$baseUrl/api/age-consent", consentHeaders, body))
                .awaitSuccessRetry().close()
        } catch (e: Exception) {
            throw IOException(
                "Age gate Holotoon gagal / age consent failed: ${e.message} — $redirectUrl",
                e,
            )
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
        // Primary path: the JSON reader API is NOT behind the /read/
        // Cloudflare rule (live-probed 28 Dec 2026: /api/reader/<slug>/
        // chapter-N returns 200 pages[] from both VM and phone egress
        // while /read/... HTML was 403 "Just a moment" without the
        // sec-ch-ua hint). It only needs the age-consent cookie:
        // without it the API answers 403 age_consent_required, so post
        // consent and retry once. HTML parsing below stays as fallback.
        apiPageList(chapter, url)?.let { return it }
        val doc = fetchDocument(url)
        var images = doc.select("img").mapNotNull { imgUrl(it) }
            .filter { img ->
                val lower = img.lowercase(Locale.ROOT)
                !lower.endsWith(".gif") && "banner" !in lower && "avatar" !in lower &&
                    "gravatar" !in lower && "coming" !in lower && "-cover" !in lower &&
                    "/ads/" !in lower && "/cover/" !in lower && "histats" !in lower &&
                    "chapter-header" !in lower && "chapter-footer" !in lower &&
                    "/image/covers/" !in lower && "/api/image/" !in lower
            }
            .distinct()
        // Real panels live under /image/comic/<slug>/chapter-N/; the
        // header/footer/cover/recommendation images around them are
        // not pages.
        val panels = images.filter { "/image/comic/" in it }
        if (panels.isNotEmpty()) {
            images = panels
        } else if (PAGE_HOST.isNotBlank()) {
            val hosted = images.filter { PAGE_HOST in it }
            if (hosted.isNotEmpty()) images = hosted
        }
        if (images.isEmpty()) {
            // Some readers keep page URLs only in the embedded JSON payload.
            images = IMAGE_URL_REGEX.findAll(doc.html()).map { it.value }
                .filter { "/image/comic/" in it }
                .distinct().toList()
        }
        if (images.isEmpty()) {
            if (doc.selectFirst("article.novel-content") != null) {
                throw IOException(
                    "Chapter novel teks, bukan komik gambar — baca lewat " +
                        "WebView / text novel chapter, read via WebView: $url",
                )
            }
            throw IOException("Tidak ada halaman gambar / no page images — $url")
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    /**
     * GET /api/reader/<slug>/chapter-N -> pages[].imagePath
     * ("/api/image/comic/<slug>/chapter-N/001_xxx.webp", served
     * directly by https://holo.imgsvr.my.id/image/...). Returns null
     * on any failure so the HTML reader path can take over, except a
     * 429 which is reported honestly instead of hammering the site.
     */
    private suspend fun apiPageList(chapter: SChapter, chapterUrl: String): List<Page>? {
        val match = READER_API_REGEX.find(pathOf(chapter.url)) ?: return null
        val apiUrl = "$baseUrl/api/reader/${match.groupValues[1]}/${match.groupValues[2]}"
        var consentDone = false
        while (true) {
            val (code, body) = try {
                client.newCall(GET(apiUrl, headers)).awaitSuccessRetry().use {
                    it.code to it.body.string()
                }
            } catch (e: Exception) {
                return null
            }
            when {
                code == 200 -> {
                    val pages = runCatching {
                        val array = JSONObject(body).optJSONArray("pages")
                            ?: return null
                        (0 until array.length()).mapNotNull { i ->
                            val obj = array.optJSONObject(i) ?: return@mapNotNull null
                            val path = obj.optText("imagePath").orEmpty().trim()
                            if (path.isBlank()) return@mapNotNull null
                            obj.optInt("pageNumber", i + 1) to when {
                                path.startsWith("http") -> path
                                path.startsWith("/api/image/") ->
                                    "https://holo.imgsvr.my.id" +
                                        path.removePrefix("/api")
                                else -> baseUrl + path
                            }
                        }.sortedBy { it.first }.map { it.second }.distinct()
                    }.getOrNull()
                    return pages?.takeIf { it.isNotEmpty() }
                        ?.mapIndexed { index, imageUrl -> Page(index, chapterUrl, imageUrl) }
                }
                code == 403 && "age_consent_required" in body && !consentDone -> {
                    consentDone = true
                    runCatching { postAgeConsent(chapterUrl) }.getOrElse { return null }
                }
                code == 429 -> throw IOException(
                    "Holotoon membatasi permintaan (429) — tunggu sebentar lalu " +
                        "coba lagi / rate limited, wait and retry: $chapterUrl",
                )
                else -> return null
            }
        }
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
        const val POPULAR_URL = "https://holodek.run/browse?sort=popular&page={page}"
        const val LATEST_URL = "https://holodek.run/browse?sort=latest&page={page}"
        const val SEARCH_URL = "https://holodek.run/browse?q={query}&page={page}"
        const val GENRE_URL = "https://holodek.run/browse?genre={genre}&page={page}"
        const val PAGE_HOST = "imgsvr"
        const val PAGED = true
        const val SINGLE_CHAPTER = false
        val DETAIL_REGEX = Regex("""/comic/[^/]+/?$""")
        val CHAPTER_REGEX = Regex("""/read/[^/]+/chapter-[^/]+/?$""")
        val READER_API_REGEX = Regex("""/read/([^/]+)/(chapter-[^/]+)/?$""")
        val NUMBER_REGEX = Regex("""(?:chapter[-/ ]?|ch\.?\s*)([\d]+(?:[.-][\d]+)?)""", RegexOption.IGNORE_CASE)
        val RELATIVE_REGEX = Regex(
            """(\d+)\s*(seconds?|minutes?|hours?|days?|weeks?|months?|years?|detik|menit|jam|hari|minggu|bulan|tahun)\b""",
        )
        val IMAGE_URL_REGEX = Regex("""https?://[^\s"'\\]+\.(?:jpg|jpeg|png|webp|avif)(?:\?[^\s"'\\]*)?""")
        private val SORT_NAMES = arrayOf("Terbaru", "Populer", "Rating", "A-Z")
        private val SORT_VALUES = arrayOf("latest", "popular", "rating", "az")
        private val STATUS_NAMES = arrayOf("Semua", "Ongoing", "Completed", "Hiatus")
        private val STATUS_VALUES = arrayOf("", "ongoing", "completed", "hiatus")
        private val TYPE_NAMES = arrayOf("Semua", "Manga", "Manhwa", "Manhua", "Comic", "Webtoon")
        private val TYPE_VALUES = arrayOf("", "manga", "manhwa", "manhua", "comic", "webtoon")
        val GENRES: List<Pair<String, String>> = listOf("Action" to "action", "Adaptation" to "adaptation", "Adult" to "adult", "Adventure" to "adventure", "Age Gap" to "age-gap", "Aliens" to "aliens", "Animals" to "animals", "Anthology" to "anthology", "Bara(ML)" to "baraml", "Beasts" to "beasts", "Bloody" to "bloody", "Bodyswap" to "bodyswap", "Boys" to "boys", "Cars" to "cars", "Cheating/Infidelity" to "cheatinginfidelity", "Childhood Friends" to "childhood-friends", "College life" to "college-life", "Comedy" to "comedy", "Contest winning" to "contest-winning", "Cooking" to "cooking", "Crime" to "crime", "Crossdressing" to "crossdressing", "Delinquents" to "delinquents", "Dementia" to "dementia", "Demons" to "demons", "Drama" to "drama", "Dungeons" to "dungeons", "Ecchi" to "ecchi", "Emperor&#39;s daughter" to "emperors-daughter", "Fan-Colored" to "fan-colored", "Fantasy" to "fantasy", "Fetish" to "fetish", "Full Color" to "full-color", "Game" to "game", "Gender Bender" to "gender-bender", "Genderswap" to "genderswap", "Ghosts" to "ghosts", "Girls" to "girls", "Gore" to "gore", "Gyaru" to "gyaru", "Harem" to "harem", "Harlequin" to "harlequin", "Hentai" to "hentai", "Historical" to "historical", "Horror" to "horror", "Incest" to "incest", "Isekai" to "isekai", "Josei(W)" to "joseiw", "Kids" to "kids", "Kodomo(Kid)" to "kodomokid", "Magic" to "magic", "Magical Girls" to "magical-girls", "Martial Arts" to "martial-arts", "Mature" to "mature", "Mecha" to "mecha", "Medical" to "medical", "Military" to "military", "Monster Girls" to "monster-girls", "Monsters" to "monsters", "Music" to "music", "Mystery" to "mystery", "Netorare/NTR" to "netorarentr", "Ninja" to "ninja", "Non-human" to "non-human", "Office Workers" to "office-workers", "Omegaverse" to "omegaverse", "Parody" to "parody", "Philosophical" to "philosophical", "Police" to "police", "Post-Apocalyptic" to "post-apocalyptic", "Psychological" to "psychological", "Regression" to "regression", "Reincarnation" to "reincarnation", "Revenge" to "revenge", "Reverse Harem" to "reverse-harem", "Reverse Isekai" to "reverse-isekai", "Romance" to "romance", "Royal family" to "royal-family", "Royalty" to "royalty", "Samurai" to "samurai", "School Life" to "school-life", "Sci-Fi" to "sci-fi", "Seinen(M)" to "seinenm", "Shoujo ai" to "shoujo-ai", "Shoujo(G)" to "shoujog", "Shounen ai" to "shounen-ai", "Shounen(B)" to "shounenb", "Showbiz" to "showbiz", "Silver &amp; Golden" to "silver--golden", "Slice of Life" to "slice-of-life", "SM/BDSM/SUB-DOM" to "smbdsmsub-dom", "Smut" to "smut", "Space" to "space", "Sports" to "sports", "Super Power" to "super-power", "Superhero" to "superhero", "Supernatural" to "supernatural", "Survival" to "survival", "Thriller" to "thriller", "Time Travel" to "time-travel", "Tower Climbing" to "tower-climbing", "Traditional Games" to "traditional-games", "Tragedy" to "tragedy", "Transmigration" to "transmigration", "Vampires" to "vampires", "Video Games" to "video-games", "Villainess" to "villainess", "Violence" to "violence", "Virtual Reality" to "virtual-reality", "Wuxia" to "wuxia", "Xianxia" to "xianxia", "Xuanhuan" to "xuanhuan", "Yakuzas" to "yakuzas", "Yuri(GL)" to "yurigl", "Zombies" to "zombies")
    }
}
