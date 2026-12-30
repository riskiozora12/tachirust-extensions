package eu.kanade.tachiyomi.multisrc.zeistmanga

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.optText

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * ZeistManga (Blogger) theme, Indonesian sites.
 *
 * Proven live 27 Dec 2026 (e.g. ngamenkomik05.blogspot.com): series posts
 * carry label "Series" + genre/status/type labels + a series-title label;
 * chapter posts carry label "Chapter" + the same series-title label.
 * The Blogger JSON feed (/feeds/posts/default/-/Label?alt=json) exposes
 * title, alternate link, categories and media$thumbnail without JS, so
 * listing/search/chapters use the feed and only detail/pages parse HTML
 * (#synopsis, .y6x11p info rows, og:image, .post-body/.separator img).
 * The series-title label is often a shortened title (long titles with a
 * comma cannot be a Blogger label), so it is recovered from the feed
 * entry categories of the detail post, never guessed from the title alone
 * when that lookup succeeds.
 */
abstract class ZeistMangaSource(
    override val name: String,
    override val baseUrl: String,
    override val lang: String = "id",
) : HttpSource() {
    init { HostLock.verify() }

    override val supportsLatest = true
    override val versionId = 2

    private suspend fun getString(url: String): String {
        val request = Request.Builder().url(url).headers(headers).build()
        return client.newCall(request).awaitBody(url)
    }

    private suspend fun Call.awaitBody(url: String): String = suspendCancellableCoroutine { cont ->
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(IOException("$name: gagal memuat $url (${e.message})", e))
            }
            override fun onResponse(call: Call, response: Response) {
                response.use {
                    if (!it.isSuccessful) {
                        if (cont.isActive) cont.resumeWithException(
                            IOException("$name HTTP ${it.code} saat memuat $url"),
                        )
                    } else if (cont.isActive) {
                        cont.resume(it.body.string())
                    }
                }
            }
        })
        cont.invokeOnCancellation { cancel() }
    }

    private suspend fun getDocument(url: String): Document = Jsoup.parse(getString(url), url)

    // ---- Blogger feed -------------------------------------------------

    private data class Entry(
        val title: String,
        val path: String,
        val cats: List<String>,
        val cover: String?,
        val published: String?,
    )

    private suspend fun feed(
        labels: List<String> = emptyList(),
        query: String? = null,
        page: Int = 1,
        perPage: Int = PAGE_SIZE,
        orderBy: String? = null,
    ): Triple<List<Entry>, Int, Int> {
        val path = buildString {
            append(baseUrl.trimEnd('/')).append("/feeds/posts/default")
            if (labels.isNotEmpty()) {
                append("/-/")
                append(labels.joinToString("/") { encodeLabel(it) })
            }
        }
        val builder = path.toHttpUrl().newBuilder()
            .addQueryParameter("alt", "json")
            .addQueryParameter("max-results", perPage.toString())
            .addQueryParameter("start-index", ((page - 1) * perPage + 1).toString())
        if (!query.isNullOrBlank()) builder.addQueryParameter("q", query)
        if (orderBy != null) builder.addQueryParameter("orderby", orderBy)
        val url = builder.build().toString()
        val feed = try {
            JSONObject(getString(url)).getJSONObject("feed")
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("$name: feed Blogger tidak valid di $url (${e.message})", e)
        }
        val total = feed.optJSONObject("openSearch\$totalResults")?.optText("\$t").orEmpty()?.toIntOrNull() ?: 0
        val entries = feed.optJSONArray("entry") ?: JSONArray()
        val out = mutableListOf<Entry>()
        for (i in 0 until entries.length()) {
            val e = entries.getJSONObject(i)
            val links = e.optJSONArray("link") ?: JSONArray()
            var link: String? = null
            for (j in 0 until links.length()) {
                val l = links.getJSONObject(j)
                if (l.optText("rel").orEmpty() == "alternate") link = l.optText("href").orEmpty()
            }
            if (link.isNullOrBlank()) continue
            val cats = e.optJSONArray("category")?.let { arr ->
                (0 until arr.length()).map { arr.getJSONObject(it).optText("term").orEmpty() }
            } ?: emptyList()
            val thumb = e.optJSONObject("media\$thumbnail")?.optText("url").orEmpty()
                ?.takeIf { it.isNotBlank() }
                ?.replace(Regex("""/s\d+(-c)?/"""), "/w400/")
            out += Entry(
                title = e.optJSONObject("title")?.optText("\$t").orEmpty().orEmpty(),
                path = toPath(link),
                cats = cats,
                cover = thumb,
                published = e.optJSONObject("published")?.optText("\$t").orEmpty(),
            )
        }
        return Triple(out, total, entries.length())
    }

    private fun encodeLabel(label: String): String =
        java.net.URLEncoder.encode(label, "UTF-8").replace("+", "%20")

    private fun toPath(url: String): String {
        val base = baseUrl.trimEnd('/')
        return if (url.startsWith(base)) url.removePrefix(base).ifBlank { "/" } else url
    }

    private fun entryToManga(e: Entry): SManga = SManga.create().apply {
        url = e.path
        title = e.title
        thumbnail_url = e.cover
        genre = e.cats.mapNotNull { GENRE_BY_LOWER[it.trim().lowercase()] }.distinct().joinToString().takeIf { it.isNotBlank() }
        status = statusFrom(e.cats.firstOrNull { it in STATUSES })
        initialized = false
    }

    private fun statusFrom(text: String?): Int = when (text?.trim()?.lowercase()) {
        "ongoing" -> SManga.ONGOING
        "completed", "complete", "end", "tamat" -> SManga.COMPLETED
        "hiatus" -> SManga.ON_HIATUS
        "dropped", "cancelled", "canceled" -> SManga.CANCELLED
        else -> SManga.UNKNOWN
    }

    // Blogger has no popularity metric: popular = newest series posts,
    // latest = series posts ordered by last update (chapter activity
    // bumps the series post on these themes).
    override suspend fun getPopularManga(page: Int): MangasPage {
        val (entries, total, raw) = feed(labels = listOf("Series"), page = page)
        return MangasPage(entries.map(::entryToManga), hasNext(page, total, raw))
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val (entries, total, raw) = feed(labels = listOf("Series"), page = page, orderBy = "updated")
        return MangasPage(entries.map(::entryToManga), hasNext(page, total, raw))
    }

    // Z-2: totalResults missing (=0) must not end paging at page 1;
    // a full raw page implies more.
    private fun hasNext(page: Int, total: Int, raw: Int): Boolean =
        if (total > 0) page * PAGE_SIZE < total else raw >= PAGE_SIZE

    override fun getFilterList(): FilterList = FilterList(StatusFilter(), TypeFilter(), GenreGroup())


    private class StatusFilter : Filter.Select<String>(
        "Status",
        arrayOf("Semua", "Ongoing", "Completed", "Dropped"),
    ) {
        val value: String get() = arrayOf("", "Ongoing", "Completed", "Dropped")[state]
    }

    private class TypeFilter : Filter.Select<String>(
        "Tipe",
        arrayOf("Semua", "Manga", "Manhwa", "Manhua", "Novel"),
    ) {
        val value: String get() = arrayOf("", "Manga", "Manhwa", "Manhua", "Novel")[state]
    }
    // Genre checklist multi (31 Dec 2026): label Blogger AND
    // terbukti Action+Romance+Series 17 vs 44/56.
    private class GenreCheck(name: String) : Filter.CheckBox(name)

    private class GenreGroup : Filter.Group<GenreCheck>(
        "Genre",
        GENRE_LIST.map { GenreCheck(it) },
    ) {
        val labels: List<String>
            get() = state.filter { it.state }.map { it.name }
    }

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val genres = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.labels.orEmpty()
        val status = filters.filterIsInstance<StatusFilter>()
            .firstOrNull()?.value.orEmpty()
        val type = filters.filterIsInstance<TypeFilter>()
            .firstOrNull()?.value.orEmpty()
        return if (query.isBlank()) {
            // Z-1: /-/Genre/Series is a server-side AND, so paging and
            // total count series only (filtering after paging used to
            // return short pages and stop early).
            val labels = genres + listOfNotNull(
                status.ifBlank { null }, type.ifBlank { null }, "Series",
            )
            val (entries, total, raw) = feed(labels = labels, page = page)
            val series = entries.filter { "Series" in it.cats }
            MangasPage(series.map(::entryToManga), hasNext(page, total, raw))
        } else {
            val q = buildString {
                append("label:Series ")
                genres.forEach {
                    append("label:\"").append(it).append("\" ")
                }
                if (status.isNotBlank()) append("label:\"").append(status).append("\" ")
                if (type.isNotBlank()) append("label:\"").append(type).append("\" ")
                append(query.trim())
            }
            val (entries, _, raw) = feed(query = q, page = page)
            // P14-708: entries without an alternate link are dropped
            // before counting, so hasNext uses the raw feed count.
            MangasPage(entries.map(::entryToManga), raw >= PAGE_SIZE)
        }
    }

    // ---- Detail + chapters ---------------------------------------------

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val detailUrl = getMangaUrl(manga)
        val doc = if (fetchDetails || fetchChapters) getDocument(detailUrl) else null
        val updated = if (fetchDetails && doc != null) parseDetails(manga, doc) else manga
        val chapterList = if (fetchChapters && doc != null) {
            fetchChapters(manga, doc)
        } else {
            chapters
        }
        return SMangaUpdate(updated, chapterList)
    }

    private fun parseDetails(manga: SManga, doc: Document): SManga {
        val labels = doc.select("a[href*=/search/label/]").mapNotNull { a ->
            Regex("""/search/label/([^?&]+)""").find(a.attr("href"))?.groupValues?.get(1)
                ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
        }.distinct()
        val rows = mutableMapOf<String, String>()
        for (el in doc.select(".y6x11p")) {
            val text = el.text().trim()
            for (key in listOf("Status", "Type", "Author", "Artist", "Release", "Serialization")) {
                if (text.startsWith(key)) rows[key] = text.removePrefix(key).trim()
            }
        }
        return SManga.create().apply {
            url = manga.url
            title = manga.title.takeIf { it.isNotBlank() }
                ?: doc.select("h1").map { it.text().substringBefore("document.title").trim() }
                    .maxByOrNull { it.length } ?: manga.title
            thumbnail_url = doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?.takeIf { it.isNotBlank() } ?: manga.thumbnail_url
            description = doc.selectFirst("#synopsis")?.text()?.takeIf { it.isNotBlank() }
                ?: doc.selectFirst(".synopsis")?.text()?.takeIf { it.isNotBlank() }
                ?: doc.selectFirst("meta[property=og:description]")?.attr("content")
            author = rows["Author"]?.takeIf { it.isNotBlank() && it != "?" }
            artist = rows["Artist"]?.takeIf { it.isNotBlank() && it != "?" }
            val genres = labels.mapNotNull { GENRE_BY_LOWER[it.trim().lowercase()] }
            genre = genres.distinct().joinToString().takeIf { it.isNotBlank() } ?: manga.genre
            status = statusFrom(rows["Status"]?.takeIf { it.isNotBlank() }
                ?: labels.firstOrNull { it in STATUSES })
                .takeIf { it != SManga.UNKNOWN } ?: manga.status
            initialized = true
        }
    }

    /** Series-title label: from #myUL feed script, else feed categories. */
    private suspend fun chapterLabel(manga: SManga, doc: Document): String {
        doc.selectFirst("#myUL script[src]")?.attr("src")?.let { src ->
            Regex("""/feeds/posts/default/-/([^?]+)""").find(src)?.groupValues?.get(1)?.let { raw ->
                // D14-703: /-/A/B carries two labels; the series-title
                // label is the one that is not a known category.
                val parts = raw.split('/').map {
                    runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it)
                }.filter { it.isNotBlank() }
                return parts.lastOrNull { it !in KNOWN_CATS } ?: parts.lastOrNull()
                    ?: return@let
            }
        }
        // Find this detail post in the Series feed and read its categories.
        val words = manga.title.split(Regex("""\s+""")).take(6).joinToString(" ")
        if (words.isNotBlank()) {
            val (entries, _, _) = runCatching {
                feed(query = "label:Series $words", perPage = 10)
            }.getOrDefault(Triple(emptyList<Entry>(), 0, 0))
            val match = entries.firstOrNull { it.path == manga.url }
                ?: entries.firstOrNull { it.title.equals(manga.title, ignoreCase = true) }
            match?.let { labelFromCats(it.cats, manga.title)?.let { label -> return label } }
        }
        return manga.title
    }

    private fun labelFromCats(cats: List<String>, title: String): String? {
        val candidates = cats.filter {
            it !in KNOWN_CATS && it.length > 1 && !it.startsWith("Score") &&
                !it.matches(Regex("""[0-9.]+"""))
        }
        if (candidates.isEmpty()) return null
        val lower = title.lowercase()
        return candidates.maxWithOrNull(
            compareBy<String> { c ->
                c.lowercase() in lower || lower.startsWith(c.lowercase().take(12))
            }.thenBy { it.length },
        )
    }

    private suspend fun fetchChapters(manga: SManga, doc: Document): List<SChapter> {
        val label = chapterLabel(manga, doc)
        val all = mutableListOf<Entry>()
        var page = 1
        while (page <= MAX_FEED_PAGES) {
            val (entries, total, raw) = feed(labels = listOf(label), page = page, perPage = FEED_PAGE_SIZE)
            if (entries.isEmpty()) break
            all += entries
            // Z-2: missing total must not stop at 150 chapters.
            if (total > 0 && page * FEED_PAGE_SIZE >= total) break
            if (raw < FEED_PAGE_SIZE) break
            page++
        }
        var chapters = all.filter { "Chapter" in it.cats && "Series" !in it.cats }
        if (chapters.isEmpty()) chapters = all.filter { it.path != manga.url }
        if (chapters.isEmpty()) {
            throw IOException("$name: daftar chapter kosong untuk label \"$label\" (${getMangaUrl(manga)})")
        }
        return chapters.distinctBy { it.path }.map { e ->
            SChapter.create().apply {
                url = e.path
                name = e.title.ifBlank { "Chapter" }
                chapter_number = Regex("""(?i)(?:chapter|ch\.?|episode|bab)\s*([0-9]+(?:\.[0-9]+)?)""")
                    .find(e.title)?.groupValues?.get(1)?.toFloatOrNull() ?: -1f
                date_upload = parseFeedDate(e.published)
            }
        }.sortedByDescending { it.chapter_number }
    }

    private fun parseFeedDate(text: String?): Long {
        if (text.isNullOrBlank()) return 0L
        for (pattern in listOf("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "yyyy-MM-dd'T'HH:mm:ssXXX")) {
            runCatching {
                SimpleDateFormat(pattern, Locale.US).parse(text)?.time
            }.getOrNull()?.let { return it }
        }
        return 0L
    }

    // ---- Pages -----------------------------------------------------------

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter)
        val html = getString(url)
        val doc = Jsoup.parse(html, url)
        val selectors = listOf(".post-body img", ".separator img", "article img", "#Blog1 img")
        // P14-706: largest candidate wins; a 1-image promo container
        // must not beat the real reader set.
        val best = selectors.map { extractImages(doc.select(it)) }
            .filter { it.isNotEmpty() }.maxByOrNull { it.size }
        if (best != null && best.size >= 3) {
            return best.mapIndexed { i, imageUrl -> Page(i, url, imageUrl) }
        }
        // ReYume (27 Dec 2026): page images live inside a hidden
        // <textarea id="zeist-raw-data"> as raw HTML text, so Jsoup never
        // sees them as elements and every selector above misses. Parse the
        // textarea contents as a fragment and read the images from there.
        // Read textareas from the DOM, never by regex over the raw HTML:
        // the reader script's comment contains a literal "<textarea>"
        // before the real element, so a regex captures from that fake tag
        // and the real images end up nested inside an inner textarea as
        // plain text (v1.6.2 still failed on-device because of this).
        val rawBlocks = doc.select("textarea")
            .map { area -> area.textNodes().joinToString("") { it.wholeText } }
            .filter { "<img" in it }
        val rawBest = rawBlocks.map {
            extractImages(Jsoup.parseBodyFragment(it, url).select("img"))
        }.filter { it.isNotEmpty() }.maxByOrNull { it.size }
        val winner = listOfNotNull(best, rawBest).maxByOrNull { it.size }
        if (winner != null) {
            return winner.mapIndexed { i, imageUrl -> Page(i, url, imageUrl) }
        }
        throw IOException("$name: tidak ada gambar halaman di $url")
    }

    private fun extractImages(imgs: Iterable<org.jsoup.nodes.Element>): List<String> =
        imgs.mapNotNull { img ->
            // P14-707: resolve the attribute actually read (a relative
            // data-src used to resolve via absUrl("src")), and read
            // srcset widest entry.
            val srcset = listOf("data-srcset", "srcset").firstNotNullOfOrNull { attr ->
                val v = img.attr(attr)
                if (v.isBlank()) null else v.split(',').mapNotNull { part ->
                    val bits = part.trim().split(Regex("\\s+"))
                    val u = bits.firstOrNull()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    u to (bits.getOrNull(1)?.removeSuffix("w")?.toDoubleOrNull() ?: 0.0)
                }.maxByOrNull { it.second }?.first?.let { u ->
                    when {
                        u.startsWith("http") -> u
                        u.startsWith("//") -> "https:$u"
                        u.startsWith("/") -> baseUrl.trimEnd('/') + u
                        else -> img.absUrl("src").substringBeforeLast('/', "") + "/" + u
                    }
                }
            }
            srcset ?: listOf("data-src", "data-original", "src")
                .firstNotNullOfOrNull { attr ->
                    img.attr(attr).takeIf { it.isNotBlank() && !it.startsWith("data:") }
                        ?.let { img.absUrl(attr).ifBlank { it } }
                }
        }.filter {
            !it.startsWith("data:") && "gravatar" !in it &&
                "logo" !in it.substringBefore('?').substringAfterLast('/').lowercase()
        }.let { list -> list.filterIndexed { i, u -> i == 0 || list[i - 1] != u } }

    override fun getMangaUrl(manga: SManga): String =
        if (manga.url.startsWith("http")) manga.url else baseUrl.trimEnd('/') + manga.url

    override fun getChapterUrl(chapter: SChapter): String =
        if (chapter.url.startsWith("http")) chapter.url else baseUrl.trimEnd('/') + chapter.url

    private companion object {
        const val PAGE_SIZE = 20
        const val FEED_PAGE_SIZE = 150
        const val MAX_FEED_PAGES = 40

        val GENRE_LIST = listOf("Oneshot", "Crime", "Gore", 
            "Action", "Adventure", "Animals", "Comedy", "Demons", "Drama", "Ecchi",
            "Fantasy", "Full Color", "Game", "Gender Bender", "Harem", "Historical",
            "Horror", "Isekai", "Josei", "Magic", "Martial Arts", "Mature", "Mecha",
            "Military", "Music", "Mystery", "Office Worker", "One Shot", "Police",
            "Psychological", "Reincarnation", "Romance", "School Life", "Sci-Fi",
            "Seinen", "Shoujo", "Shoujo Ai", "Shounen", "Shounen Ai", "Slice of Life",
            "Sports", "Super Power", "Supernatural", "System", "Thriller", "Tragedy",
            "Vampire", "Yuri", "Adult", "Doujinshi", "Hentai", "Smut",
        )
        val GENRES = GENRE_LIST.toSet() + setOf("Martial Art", "School", "Webtoon", "Doujinshi", "Adult", "Hentai", "Smut")
        // P7-109: label casing varies per site; match case-insensitively
        // and emit the canonical spelling.
        val GENRE_BY_LOWER = GENRES.associateBy { it.lowercase() }
        val STATUSES = setOf("Ongoing", "Completed", "End", "Hiatus", "Dropped", "Tamat")
        val KNOWN_CATS = GENRES + STATUSES + setOf(
            "Series", "Project", "Update", "Chapter", "Manga", "Manhwa", "Manhua",
            "Western", "Blog", "A-Z", "New", "JP", "ID", "china", "China", "Jepang",
            "Korea", "tess",
        )
    }
}
