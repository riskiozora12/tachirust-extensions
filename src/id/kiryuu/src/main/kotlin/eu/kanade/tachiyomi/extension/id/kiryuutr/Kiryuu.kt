package eu.kanade.tachiyomi.extension.id.kiryuutr

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry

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
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URI
import java.util.Locale

/**
 * Kiryuu (v8.kiryuu.to), Indonesian manga/manhwa/manhua.
 *
 * Live-tested 27 Dec 2026 from the test network:
 *  - Popular: GET /manga/?orderby=popular        (30 titles, Martial Peak first)
 *  - Latest:  GET /manga/?orderby=date           (newest first)
 *  - Browse:  GET /manga/?the_genre=action,comedy&the_status=ongoing
 *             &the_type=manhwa&orderby=popular|date|title|rating
 *             (values taken from the site's own filter selector, 151 genres)
 *  - Search:  POST /wp-admin/admin-ajax.php?action=advanced_search with
 *             nonce from ?type=search_form&action=get_nonce (the site's
 *             own advanced search; 24 cards/page, genre include+exclude,
 *             status/type arrays, orderby popular|updated|title|rating).
 *             The archive ?search_term= field is NOT used: it matches any
 *             single word and sorts by popularity, so an exact long title
 *             ("Legendary Hero Is an Academy Honors Student") is buried
 *             past page 1 and migration reported "alternative not found"
 *             for every Kiryuu title (27 Dec 2026). advanced_search
 *             matches the title phrase exactly, punctuation included:
 *             "To Hell With Being A Saint, I'm A Doctor" (straight ')
 *             finds nothing, the curly-’ spelling finds it, so search
 *             retries apostrophe variants, then progressively shortened
 *             phrases, before giving up.
 *  - Paging:  /manga/page/<n>/?<same params>
 *  - Detail:  h1 title, og:image cover, a[href*=/genre/] genres,
 *             "Summary" synopsis block, Type row; chapter anchors
 *             /manga/<slug>/chapter-<n>.<id>/ with relative dates
 *             (Martial Peak detail carries all 3872 chapters inline)
 *  - Reader:  page images on cdn.kiryuu.io (16 webp pages proven,
 *             HTTP 200 with and without Referer)
 *
 * The theme is a custom Tailwind WordPress theme, not MangaThemesia:
 * cards have no stable class names, so listing parsing keys off the
 * /manga/<slug>/ anchor pattern (cover anchor + title anchor + chapter
 * anchors share one card) instead of CSS classes that change per build.
 *
 * versionId = 2 so the source ID differs from Keiyoushi's Kiryuu
 * (same name/lang with versionId 1 would collide and mix libraries).
 * Genre include AND exclude both go to advanced_search (proven live:
 * genre=["action"] and genre_exclude=["action"] filter server-side).
 */
class Kiryuu : HttpSource() {
    init { HostLock.verify() }

    override val name = "Kiryuu"
    override val baseUrl = "https://v8.kiryuu.to"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    // ------------------------------------------------------------------
    // HTTP
    // ------------------------------------------------------------------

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
            if (html.contains("Just a moment", ignoreCase = true) ||
                html.contains("cf-challenge", ignoreCase = true)
            ) {
                throw IOException(
                    "Cloudflare challenge — buka situs di browser dulu / " +
                        "open the site in a browser first: $url",
                )
            }
            return Jsoup.parse(html, url)
        }
    }

    // ------------------------------------------------------------------
    // Lists: popular / latest / search / browse
    // ------------------------------------------------------------------

    override suspend fun getPopularManga(page: Int): MangasPage =
        fetchMangaPage(browseUrl(page, order = "popular"), page, emptyIsError = true)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        fetchMangaPage(browseUrl(page, order = "date"), page, emptyIsError = true)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        var order = "popular"
        var status = ""
        var type = ""
        val includedGenres = mutableListOf<String>()
        val excludedGenres = mutableListOf<String>()
        filters.forEach { filter ->
            when (filter) {
                // advanced_search calls latest "updated"; "date" silently
                // falls back to popular there (proven live).
                is OrderFilter -> order = if (filter.value == "date") "updated" else filter.value
                is StatusFilter -> status = filter.value
                is TypeFilter -> type = filter.value
                is GenreGroup -> filter.state.forEach { genre ->
                    when (genre.state) {
                        Filter.TriState.STATE_INCLUDE -> includedGenres += genre.slug
                        Filter.TriState.STATE_EXCLUDE -> excludedGenres += genre.slug
                    }
                }
                else -> Unit
            }
        }
        val trimmed = query.trim()
        return try {
            val nonce = fetchSearchNonce()
            var result = advancedSearch(page, trimmed, order, status, type, includedGenres, excludedGenres, nonce)
            if (page == 1 && result.mangas.isEmpty() && trimmed.isNotBlank()) {
                // advanced_search matches the title phrase exactly,
                // punctuation included. A library title from another
                // source may spell it with a straight apostrophe where
                // Kiryuu uses curly (or the reverse), or differ in a
                // trailing word. Retry those spellings, then shorter
                // phrases, before reporting no alternative.
                for (variant in queryVariants(trimmed)) {
                    result = advancedSearch(
                        page, variant, order, status, type, includedGenres, excludedGenres, nonce,
                    )
                    if (result.mangas.isNotEmpty()) break
                }
            }
            result
        } catch (e: Exception) {
            // Search endpoint unreachable/changed: fall back to the old
            // archive listing instead of failing the whole search.
            val archiveOrder = if (order == "updated") "date" else order
            val url = browseUrl(page, archiveOrder, status, type, includedGenres, trimmed)
            fetchMangaPage(url, page, emptyIsError = false)
        }
    }

    /**
     * Apostrophe-swapped spelling first, then the phrase shortened one
     * trailing word at a time (min 3 words, max 6 retries) — a shortened
     * phrase is still a substring of the real title, so it matches.
     */
    private fun queryVariants(query: String): List<String> {
        val variants = linkedSetOf<String>()
        val swapped = query.replace('\'', '’').replace('`', '’')
        if (swapped != query) variants += swapped
        val straight = query.replace('’', '\'').replace('‘', '\'')
        if (straight != query) variants += straight
        val words = query.split(Regex("\\s+")).filter { it.isNotBlank() }
        var keep = words.size - 1
        while (keep >= 3 && variants.size < 8) {
            variants += words.take(keep).joinToString(" ")
            keep--
        }
        return variants.toList()
    }

    private suspend fun fetchSearchNonce(): String {
        val url = "$baseUrl/wp-admin/admin-ajax.php?type=search_form&action=get_nonce"
        val html = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
        } catch (e: Exception) {
            throw IOException("Nonce pencarian gagal / search nonce failed: ${e.message} — $url", e)
        }
        return NONCE_REGEX.find(html)?.groupValues?.get(1)
            ?: throw IOException("Nonce pencarian tidak ditemukan / search nonce missing — $url")
    }

    private suspend fun advancedSearch(
        page: Int,
        query: String,
        order: String,
        status: String,
        type: String,
        includedGenres: List<String>,
        excludedGenres: List<String>,
        nonce: String,
    ): MangasPage {
        fun jsonArray(values: List<String>): String =
            values.joinToString(",", "[", "]") { "\"$it\"" }
        val body = FormBody.Builder()
            .add("nonce", nonce)
            .add("page", page.toString())
            .add("genre", jsonArray(includedGenres))
            .add("genre_exclude", jsonArray(excludedGenres))
            .add("author", "[]")
            .add("artist", "[]")
            .add("project", "0")
            .add("type", jsonArray(listOfNotNull(type.ifBlank { null })))
            .add("status", jsonArray(listOfNotNull(status.ifBlank { null })))
            .add("order", "desc")
            .add("orderby", order)
            .add("query", query)
            .build()
        val url = "$baseUrl/wp-admin/admin-ajax.php?action=advanced_search"
        val html = try {
            client.newCall(POST(url, headers, body)).awaitSuccessRetry().use { it.body.string() }
        } catch (e: Exception) {
            throw IOException("Pencarian gagal / search failed: ${e.message} — $url", e)
        }
        if (html.trim() == "-1" || html.trim() == "0") {
            throw IOException("Nonce pencarian ditolak / search nonce rejected — $url")
        }
        if (html.contains("Just a moment", ignoreCase = true) ||
            html.contains("cf-challenge", ignoreCase = true)
        ) {
            throw IOException("Cloudflare challenge — buka situs di browser dulu: $baseUrl/")
        }
        val items = parseList(Jsoup.parse(html, baseUrl))
        // Zero results is a legitimate search outcome, not an error.
        return MangasPage(items, items.size >= ADVANCED_SEARCH_PAGE_SIZE)
    }

    private fun browseUrl(
        page: Int,
        order: String,
        status: String = "",
        type: String = "",
        genres: List<String> = emptyList(),
        query: String = "",
    ): String {
        val path = if (page > 1) "$baseUrl/manga/page/$page/" else "$baseUrl/manga/"
        val builder = path.toHttpUrl().newBuilder()
        if (query.isNotBlank()) builder.addQueryParameter("search_term", query)
        if (genres.isNotEmpty()) builder.addQueryParameter("the_genre", genres.joinToString(","))
        if (status.isNotBlank()) builder.addQueryParameter("the_status", status)
        if (type.isNotBlank()) builder.addQueryParameter("the_type", type)
        builder.addQueryParameter("orderby", order)
        return builder.build().toString()
    }

    private suspend fun fetchMangaPage(url: String, page: Int, emptyIsError: Boolean): MangasPage {
        val doc = fetchDocument(url)
        val items = parseList(doc)
        if (items.isEmpty() && emptyIsError && page == 1) {
            throw IOException("Tidak ada judul ditemukan / no titles parsed — $url")
        }
        val hasNext = doc.select("a[href*=/manga/page/]").any { a ->
            PAGE_REGEX.find(a.attr("href"))?.groupValues?.get(1)?.toIntOrNull()
                ?.let { it > page } == true
        }
        return MangasPage(items, hasNext)
    }

    /**
     * Cards are grouped by detail URL: the cover anchor (img, no text),
     * the title anchor (text) and chapter anchors (different URL) all sit
     * in one card. Title = longest non-chapter anchor text for the URL,
     * cover = first non-flag img inside any anchor for the URL.
     */
    private fun parseList(doc: Document): List<SManga> {
        val byUrl = linkedMapOf<String, MutableList<Element>>()
        // Archive cards live in the #search-results grid; nav/filter/
        // pagination anchors outside it must never become titles (fake
        // "Series" card, 29 Dec 2026). Search fragments have no grid.
        val scope = doc.selectFirst("#search-results") ?: doc
        scope.select("a[href]").forEach { a ->
            if (a.attr("href").trim().startsWith("#")) return@forEach
            val href = a.absUrl("href").ifBlank { a.attr("href").trim() }
            if (DETAIL_REGEX.matches(href) &&
                href.removePrefix("$baseUrl/manga/").trim('/') !in RESERVED_SLUGS
            ) {
                val anchors = byUrl.getOrPut(pathOf(href)) { mutableListOf() }
                anchors.add(a)
            }
        }
        return byUrl.mapNotNull { (path, anchors) ->
            val title = anchors.map { it.text().trim() }
                .filter { it.isNotBlank() && !it.startsWith("Chapter", ignoreCase = true) }
                .maxByOrNull { it.length }
                ?: return@mapNotNull null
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
        )
        return candidates.firstOrNull { candidate ->
            candidate.isNotBlank() &&
                !candidate.startsWith("data:") &&
                !candidate.endsWith(".svg", ignoreCase = true) &&
                "logo" !in candidate.lowercase(Locale.ROOT)
        }
    }

    private fun pathOf(href: String): String = runCatching {
        val uri = URI(href.trim())
        buildString {
            append(uri.rawPath.ifBlank { "/" })
            uri.rawQuery?.let { append("?").append(it) }
        }
    }.getOrDefault(href.trim().removePrefix(baseUrl))

    // ------------------------------------------------------------------
    // Detail + chapters (one page carries both)
    // ------------------------------------------------------------------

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
        val chapterList = if (fetchChapters) parseChapters(doc, url) else chapters
        return SMangaUpdate(details, chapterList)
    }

    private fun parseDetails(doc: Document, manga: SManga): SManga {
        val title = doc.selectFirst("h1")?.text()?.trim()
        if (title.isNullOrBlank()) {
            throw IOException("Judul tidak ditemukan / title not parsed — ${doc.location()}")
        }
        val genres = doc.select("a[href*=/genre/]")
            .map { it.text().trim() }
            .filter { it.isNotBlank() }
            .distinct()
        // Label/value rows render as plain text lines ("Type" / "Manhwa").
        val lines = doc.body()?.text()?.let { bodyText ->
            // Jsoup text() collapses lines; use wholeText of the article.
            doc.selectFirst("article")?.wholeText()
                ?.lines()?.map { it.trim() }?.filter { it.isNotBlank() }
                ?: bodyText.lines()
        } ?: emptyList()
        fun valueAfter(label: String): String? {
            val idx = lines.indexOfFirst { it.equals(label, ignoreCase = true) }
            return if (idx >= 0) lines.getOrNull(idx + 1)?.takeIf { it != "-" } else null
        }
        val type = valueAfter("Type")
        val statusText = valueAfter("Status")
            ?: lines.firstOrNull {
                it in setOf("Ongoing", "Completed", "On Hiatus", "Cancelled", "Unknown")
            }
        // Synopsis follows the "Summary" heading; meta description is the
        // fallback (proven present on detail pages).
        val summaryIdx = lines.indexOfFirst { it.equals("Summary", ignoreCase = true) }
        val synopsis = if (summaryIdx >= 0) {
            lines.drop(summaryIdx + 1)
                .takeWhile { line ->
                    line !in genres && !line.startsWith("Chapter", ignoreCase = true) &&
                        !line.equals("Show more", ignoreCase = true)
                }
                .distinct() // theme renders the synopsis twice (clamp + full)
                .joinToString("\n\n")
                .takeIf { it.isNotBlank() }
        } else {
            null
        } ?: doc.selectFirst("meta[name=description]")?.attr("content")?.trim()
            ?.takeIf { it.isNotBlank() }

        return SManga.create().apply {
            url = manga.url
            this.title = title
            thumbnail_url = doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?.trim()?.takeIf { it.startsWith("http") }
                ?: manga.thumbnail_url
            author = valueAfter("Author")
            artist = valueAfter("Artist")
            description = synopsis
            // lib 1.6 genre is one string: fold the type in.
            genre = (genres + listOfNotNull(type)).distinct().joinToString()
                .takeIf { it.isNotBlank() }
            status = parseStatus(statusText)
            initialized = true
        }
    }

    private fun parseStatus(text: String?): Int = when {
        text == null -> SManga.UNKNOWN
        text.contains("ongoing", true) -> SManga.ONGOING
        text.contains("completed", true) || text.contains("complete", true) -> SManga.COMPLETED
        text.contains("hiatus", true) -> SManga.ON_HIATUS
        text.contains("cancel", true) -> SManga.CANCELLED
        else -> SManga.UNKNOWN
    }

    private fun parseChapters(doc: Document, mangaUrl: String): List<SChapter> {
        val chapters = doc.select("a[href*=/chapter-]").mapNotNull { a ->
            val href = a.absUrl("href").ifBlank { a.attr("href").trim() }
            if (!CHAPTER_REGEX.containsMatchIn(href)) return@mapNotNull null
            val text = a.text().trim()
            val name = CHAPTER_NAME_REGEX.find(text)?.value?.trim()
                ?: text.lines().firstOrNull()?.trim()
                ?: return@mapNotNull null
            if (name.isBlank()) return@mapNotNull null
            SChapter.create().apply {
                url = pathOf(href)
                this.name = name
                chapter_number = CHAPTER_NUMBER_REGEX.find(name)?.groupValues?.get(1)
                    ?.toFloatOrNull() ?: -1f
                date_upload = parseRelativeDate(text)
            }
        }.distinctBy { it.url }
            .sortedByDescending { it.chapter_number }
        if (chapters.isEmpty()) {
            throw IOException("Tidak ada chapter ditemukan / no chapters parsed — $mangaUrl")
        }
        return chapters
    }

    /** "1 day ago" / "3 jam yang lalu" style relative dates on chapter rows. */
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

    // ------------------------------------------------------------------
    // Reader pages
    // ------------------------------------------------------------------

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter)
        val doc = fetchDocument(url)
        // Proven: page images live on cdn.kiryuu.io; ads/banners are .gif
        // on other hosts and the logo/avatar are filtered by imgUrl rules.
        var images = doc.select("img").mapNotNull { imgUrl(it) }
            .filter { "cdn.kiryuu.io" in it }
            .distinct()
        if (images.isEmpty()) {
            images = doc.select("img").mapNotNull { imgUrl(it) }
                .filter {
                    !it.endsWith(".gif", ignoreCase = true) &&
                        "gravatar" !in it && "banner" !in it.lowercase(Locale.ROOT)
                }
                .distinct()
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

    // ------------------------------------------------------------------
    // Filters (values from the site's own selector, live 27 Dec 2026)
    // ------------------------------------------------------------------

    override fun getFilterList(): FilterList = FilterList(
        OrderFilter(),
        StatusFilter(),
        TypeFilter(),
        Filter.Separator(),
        GenreGroup(GENRES),
    )

    private class GenreFilter(name: String, val slug: String) : Filter.TriState(name)

    private class GenreGroup(genres: List<Pair<String, String>>) :
        Filter.Group<GenreFilter>("Genre", genres.map { (name, slug) -> GenreFilter(name, slug) })

    private class OrderFilter : Filter.Select<String>(
        "Urutan",
        arrayOf("Populer", "Terbaru", "Judul", "Rating"),
    ) {
        val value: String get() = arrayOf("popular", "date", "title", "rating")[state]
    }

    private class StatusFilter : Filter.Select<String>(
        "Status",
        arrayOf("Semua", "Ongoing", "Completed", "On Hiatus", "Cancelled", "Unknown"),
    ) {
        val value: String
            get() = arrayOf("", "ongoing", "completed", "on-hiatus", "cancelled", "unknown")[state]
    }

    private class TypeFilter : Filter.Select<String>(
        "Tipe",
        arrayOf("Semua", "Manga", "Manhwa", "Manhua", "Comic", "Indonesian", "Mangatoon", "Novel"),
    ) {
        val value: String
            get() = arrayOf(
                "", "manga", "manhwa", "manhua", "comic", "indonesian", "mangatoon", "novel",
            )[state]
    }

    private companion object {
        const val DAY_MS = 86_400_000L
        const val ADVANCED_SEARCH_PAGE_SIZE = 24
        val NONCE_REGEX = Regex("""name=['"]search_nonce['"]\s+value=['"]([a-f0-9]+)['"]""")
        val DETAIL_REGEX = Regex("""https://v8\.kiryuu\.to/manga/[a-z0-9][a-z0-9-]*/?""")
        val RESERVED_SLUGS = setOf(
            "series", "page", "genre", "advanced-search", "bookmark", "premium",
        )
        val CHAPTER_REGEX = Regex("""/manga/[^/]+/chapter-[^/]+/?$""")
        val CHAPTER_NAME_REGEX = Regex(
            """Chapter\s+[\d]+(?:\.\d+)?""",
            RegexOption.IGNORE_CASE,
        )
        val CHAPTER_NUMBER_REGEX = Regex(
            """(?:chapter|ch\.?)\s*([\d]+(?:\.\d+)?)""",
            RegexOption.IGNORE_CASE,
        )
        val PAGE_REGEX = Regex("""/manga/page/(\d+)/""")
        val RELATIVE_REGEX = Regex(
            """(\d+)\s*(seconds?|minutes?|hours?|days?|weeks?|months?|years?|detik|menit|jam|hari|minggu|bulan|tahun)\b""",
        )

        // All 151 genres from the site's filter selector (27 Dec 2026),
        // name to the_genre slug. Adult/Hentai etc. included: the site is
        // MIXED, genres must not disappear between web and app.
        val GENRES: List<Pair<String, String>> = listOf(
        "4-Koma" to "4-koma",
        "Action" to "action",
        "Adaptation" to "adaptation",
        "Adult" to "adult",
        "Adventure" to "adventure",
        "Animals" to "animals",
        "Anthology" to "anthology",
        "Antihero" to "antihero",
        "apocalypse" to "apocalypse",
        "Award Winning" to "award-winning",
        "Beasts" to "beasts",
        "Bodyswap" to "bodyswap",
        "Boys' Love" to "boys-love",
        "Bully" to "bully",
        "Cartoon" to "cartoon",
        "Childhood Friends" to "childhood-friends",
        "Comedy" to "comedy",
        "Comic" to "comic",
        "Cooking" to "cooking",
        "Crime" to "crime",
        "Crossdressing" to "crossdressing",
        "Dance" to "dance",
        "Dark Fantasy" to "dark-fantasy",
        "Delinquent" to "delinquent",
        "Delinquents" to "delinquents",
        "Dementia" to "dementia",
        "Demon" to "demon",
        "Demons" to "demons",
        "Doujinshi" to "doujinshi",
        "Drama" to "drama",
        "Dungeons" to "dungeons",
        "Ecchi" to "ecchi",
        "Emperor's daughter" to "emperors-daughter",
        "Entertainment" to "entertainment",
        "Fan-Colored" to "fan-colored",
        "Fantas" to "fantas",
        "Fantasy" to "fantasy",
        "Fetish" to "fetish",
        "Full Color" to "full-color",
        "Game" to "game",
        "Games" to "games",
        "Gang" to "gang",
        "Gender Bender" to "gender-bender",
        "Genderswap" to "genderswap",
        "Ghosts" to "ghosts",
        "Girls" to "girls",
        "Girls' Love" to "girls-love",
        "gore" to "gore",
        "gorre" to "gorre",
        "Gyaru" to "gyaru",
        "Harem" to "harem",
        "Hentai" to "hentai",
        "Hero" to "hero",
        "Historical" to "historical",
        "Horror" to "horror",
        "Imageset" to "imageset",
        "Incest" to "incest",
        "Isekai" to "isekai",
        "Josei" to "josei",
        "Josei(W)" to "joseiw",
        "Kids" to "kids",
        "Leveling" to "leveling",
        "Loli" to "loli",
        "Lolicon" to "lolicon",
        "Long Strip" to "long-strip",
        "Mafia" to "mafia",
        "Magi" to "magi",
        "Magic" to "magic",
        "Magical Girls" to "magical-girls",
        "Martial Art" to "martial-art",
        "Martial Arts" to "martial-arts",
        "Mature" to "mature",
        "Mecha" to "mecha",
        "Medical" to "medical",
        "Military" to "military",
        "Mirror" to "mirror",
        "Modern" to "modern",
        "Monster Girls" to "monster-girls",
        "Monsters" to "monsters",
        "Murim" to "murim",
        "Music" to "music",
        "Mystery" to "mystery",
        "Necromancer" to "necromancer",
        "Ninja" to "ninja",
        "Non-human" to "non-human",
        "Office Workers" to "office-workers",
        "Official Colored" to "official-colored",
        "One-Shot" to "one-shot",
        "Oneshot" to "oneshot",
        "Overpowered" to "overpowered",
        "Parody" to "parody",
        "Pets" to "pets",
        "Philosophical" to "philosophical",
        "Police" to "police",
        "Post-Apocalyptic" to "post-apocalyptic",
        "Project" to "project",
        "Psychological" to "psychological",
        "Regression" to "regression",
        "Reincarnation" to "reincarnation",
        "Revenge" to "revenge",
        "Reverse Harem" to "reverse-harem",
        "Reverse Isekai" to "reverse-isekai",
        "Romance" to "romance",
        "Royalty" to "royalty",
        "School" to "school",
        "School Life" to "school-life",
        "Sci-fi" to "sci-fi",
        "Seinen" to "seinen",
        "Seinen(M)" to "seinenm",
        "Seinin" to "seinin",
        "Sexual Violence" to "sexual-violence",
        "Shotacon" to "shotacon",
        "Shoujo" to "shoujo",
        "Shoujo Ai" to "shoujo-ai",
        "Shoujo(G)" to "shoujog",
        "Shounen" to "shounen",
        "Shounen Ai" to "shounen-ai",
        "Shounen(B)" to "shounenb",
        "Shounn" to "shounn",
        "Showbiz" to "showbiz",
        "Slice of Life" to "slice-of-life",
        "Smut" to "smut",
        "Space" to "space",
        "Sport" to "sport",
        "Sports" to "sports",
        "Super Power" to "super-power",
        "Superhero" to "superhero",
        "Supernatural" to "supernatural",
        "Supranatural" to "supranatural",
        "Survival" to "survival",
        "System" to "system",
        "Thriller" to "thriller",
        "Time Travel" to "time-travel",
        "Traditional Games" to "traditional-games",
        "Tragedy" to "tragedy",
        "Transmigration" to "transmigration",
        "Vampire" to "vampire",
        "Vampires" to "vampires",
        "Video Games" to "video-games",
        "Villainess" to "villainess",
        "Violence" to "violence",
        "Virtual Reality" to "virtual-reality",
        "Web Comic" to "web-comic",
        "Webtoon" to "webtoon",
        "Webtoons" to "webtoons",
        "Wuxia" to "wuxia",
        "Xianxia" to "xianxia",
        "Xuanhuan" to "xuanhuan",
        "Yaoi" to "yaoi",
        "Yuri" to "yuri",
        "Zombies" to "zombies",
        )
    }
}
