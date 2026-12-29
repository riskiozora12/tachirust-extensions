package eu.kanade.tachiyomi.extension.id.mikorokutr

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
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * MikoRoku: Indonesian NSFW (borderline-H) Next.js source.
 * Live-tested 27 Dec 2026:
 *  - Catalog: GET /api/catalog/metadata -> {mangaCount:113, manga:[{
 *    slug,title,cover/img,desc,author,artist,genres,status,rating,
 *    chapterCount,latestUpdate,type}]} (novel types filtered out)
 *  - Detail route /series/<slug> 500s server-side; details come from
 *    the same catalog entry.
 *  - Chapters: Blogger feed of the chapter host (the site's own
 *    "blogger" chapter source): GET https://www.mikodrive.my.id/feeds/
 *    posts/default?alt=json&max-results=50&start-index=N&q=<title>,
 *    entries "<Title> Chapter <n>" with page images in content
 *    (Kanojo no Tomodachi ch.141 proven, blogger.googleusercontent).
 *  - Reader: fetch the chapter post, .post-body/.separator images.
 * Icon: site /assets/icons/mikoroku.png. versionId = 2.
 */
class MikoRoku : HttpSource() {
    init { HostLock.verify() }

    override val name = "MikoRoku"
    override val baseUrl = "https://mikoroku.com"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")


    private class SortFilter : Filter.Select<String>("Urutan", SORT_NAMES) {
        val value: String get() = SORT_VALUES[state]
    }
    private class StatusFilter : Filter.Select<String>("Status", STATUS_NAMES) {
        val value: String get() = STATUS_VALUES[state]
    }
    private class TypeFilter : Filter.Select<String>("Tipe", TYPE_NAMES) {
        val value: String get() = TYPE_VALUES[state]
    }
    private class GenreFilter(name: String) : Filter.TriState(name)
    private class GenreGroup(genres: List<String>) :
        Filter.Group<GenreFilter>("Genre", genres.map { GenreFilter(it) })

    override fun getFilterList(): FilterList = FilterList(SortFilter(), StatusFilter(), TypeFilter(), GenreGroup(GENRES))

    override suspend fun getPopularManga(page: Int): MangasPage {
        val items = catalog().sortedWith(
            compareByDescending<JSONObject> { it.optDouble("rating", 0.0) }
                .thenByDescending { it.optInt("chapterCount") },
        )
        return pageOf(items, page)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val items = catalog().sortedByDescending {
            maxOf(it.optLong("latestUpdate"), it.optLong("updatedAt"))
        }
        return pageOf(items, page)
    }

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val included = mutableSetOf<String>()
        val excluded = mutableSetOf<String>()
        var sort = ""; var status = ""; var type = ""
        filters.forEach { filter ->
            when (filter) {
                is SortFilter -> sort = filter.value
                is StatusFilter -> status = filter.value
                is TypeFilter -> type = filter.value
            else -> Unit
            }
            if (filter is GenreGroup) {
                filter.state.forEach { genre ->
                    when (genre.state) {
                        Filter.TriState.STATE_INCLUDE -> included += genre.name.lowercase(Locale.ROOT)
                        Filter.TriState.STATE_EXCLUDE -> excluded += genre.name.lowercase(Locale.ROOT)
                    }
                }
            }
        }
        val items = catalog().filter { item ->
            val title = item.optText("title").orEmpty()
            val alt = item.optText("altTitle").orEmpty()
            val genres = stringList(item.optJSONArray("genres"))
                .map { it.lowercase(Locale.ROOT) }.toSet()
            (query.isBlank() || title.contains(query, true) || alt.contains(query, true)) &&
                included.all { it in genres } &&
                excluded.none { it in genres } &&
                (status.isBlank() || item.optText("status").orEmpty() == status) &&
                (type.isBlank() || item.optText("type").orEmpty() == type)
        }
        val sorted = when (sort) {
            "rating" -> items.sortedByDescending { it.optDouble("rating", 0.0) }
            "latest" -> items.sortedByDescending {
                maxOf(it.optLong("latestUpdate"), it.optLong("updatedAt"))
            }
            "az" -> items.sortedBy { it.optText("title").orEmpty().lowercase(Locale.ROOT) }
            else -> items
        }
        return pageOf(sorted, page)
    }

    private fun pageOf(items: List<JSONObject>, page: Int): MangasPage {
        val pageSize = 30
        val from = (page - 1) * pageSize
        if (from >= items.size) return MangasPage(emptyList(), false)
        val slice = items.subList(from, minOf(from + pageSize, items.size))
        return MangasPage(slice.mapNotNull { parseManga(it) }, from + pageSize < items.size)
    }

    private suspend fun catalog(): List<JSONObject> {
        val json = apiGet("$baseUrl/api/catalog/metadata")
        val array = json.optJSONArray("manga") ?: JSONArray()
        return (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            val type = item.optText("type").orEmpty()
            // Drop metadata-less stubs (19 of 113 live 29 Dec 2026: no
            // title/cover, absent from the site manga-list) BEFORE
            // paging; slicing first then dropping them in parseManga
            // made page 2 show only 11 titles and the list look stuck.
            if (type.contains("novel", true) || item.optBoolean("isDraft") ||
                item.optText("title").isNullOrBlank()
            ) {
                null
            } else {
                item
            }
        }
    }

    private fun parseManga(item: JSONObject): SManga? {
        val slug = item.optText("slug").orEmpty().ifBlank { item.optText("id").orEmpty() }
        val title = item.optText("title").orEmpty()
        if (slug.isBlank() || title.isBlank()) return null
        return SManga.create().apply {
            url = "/series/$slug"
            this.title = title
            thumbnail_url = item.optText("cover").orEmpty().ifBlank { item.optText("img").orEmpty() }
                .ifBlank { null }
            author = item.optText("author").orEmpty().ifBlank { null }
            artist = item.optText("artist").orEmpty().ifBlank { null }
            genre = stringList(item.optJSONArray("genres")).joinToString().ifBlank { null }
            status = parseStatus(item.optText("status").orEmpty())
        }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val slug = manga.url.trimEnd('/').substringAfterLast('/')
        val item = catalog().firstOrNull {
            it.optText("slug").orEmpty() == slug || it.optText("id").orEmpty() == slug
        }
        val title = item?.optText("title").orEmpty()?.ifBlank { null } ?: manga.title
        val details = if (fetchDetails) {
            if (item != null) {
                parseManga(item)?.apply {
                    description = listOfNotNull(
                        item.optText("desc").orEmpty().ifBlank { null },
                        item.optText("altTitle").orEmpty().ifBlank { null }
                            ?.let { "Judul alternatif: $it" },
                    ).joinToString("\n\n").ifBlank { null }
                    initialized = true
                } ?: manga
            } else {
                manga
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) fetchChapters(title, slug) else chapters
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter ditemukan / no chapters in Blogger feed — ${manga.url}")
        }
        return SMangaUpdate(details, chapterList)
    }

    private suspend fun fetchChapters(title: String, slug: String): List<SChapter> {
        val chapters = mutableListOf<SChapter>()
        var startIndex = 1
        // No fixed entry cap (P7-106: the old startIndex<=501 dropped
        // chapters past ~550 feed entries); stop on a short page, with
        // a high safety bound against a feed that never ends.
        while (startIndex <= 5001) {
            val url = "$CHAPTER_HOST/feeds/posts/default".toHttpUrl().newBuilder()
                .addQueryParameter("alt", "json")
                .addQueryParameter("max-results", "50")
                .addQueryParameter("start-index", startIndex.toString())
                .addQueryParameter("q", title)
                .build().toString()
            val feed = apiGet(url).optJSONObject("feed") ?: break
            val entries = feed.optJSONArray("entry") ?: break
            if (entries.length() == 0) break
            for (i in 0 until entries.length()) {
                val entry = entries.optJSONObject(i) ?: continue
                val entryTitle = entry.optJSONObject("title")?.optText("\$t").orEmpty()?.trim().orEmpty()
                // Token-sequence match for every title length (P7-106:
                // titles <8 chars used to skip filtering entirely and
                // mix in other series; substring would over-match).
                if (!titleMatches(entryTitle, title) && !titleMatches(entryTitle, slug)) {
                    continue
                }
                val number = CHAPTER_REGEX.find(entryTitle)?.groupValues?.get(1)
                    ?.replace(',', '.') ?: continue
                val part = PART_REGEX.find(entryTitle)?.groupValues?.get(1)?.toIntOrNull()
                val links = entry.optJSONArray("link") ?: continue
                var href = ""
                for (j in 0 until links.length()) {
                    val link = links.optJSONObject(j) ?: continue
                    if (link.optText("rel").orEmpty() == "alternate") href = link.optText("href").orEmpty()
                }
                if (href.isBlank()) continue
                chapters += SChapter.create().also { chapter ->
                    chapter.url = href
                    chapter.name = if (part != null) {
                        "Chapter $number Part $part"
                    } else {
                        "Chapter $number"
                    }
                    // Parts sort inside their chapter (10 Part 1 < Part 2
                    // < 10.5) instead of collapsing onto the base number.
                    chapter.chapter_number = (number.toFloatOrNull() ?: -1f) +
                        (part?.let { it * 0.001f } ?: 0f)
                    chapter.date_upload = parseIsoDate(
                        entry.optJSONObject("published")?.optText("\$t").orEmpty().orEmpty(),
                    )
                }
            }
            if (entries.length() < 50) break
            startIndex += 50
        }
        // Dedupe by URL, not number (P7-106: same-number parts /
        // re-uploads were silently dropped).
        return chapters.distinctBy { it.url }
            .sortedWith(
                compareByDescending<SChapter> { it.chapter_number }
                    .thenByDescending { it.date_upload }
                    .thenByDescending { it.name },
            )
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter)
        val html = fetchText(url)
        val doc = Jsoup.parse(html, url)
        val images = doc.select(".post-body img, .entry-content img, .separator img")
            .mapNotNull { img ->
                listOf("src", "data-src")
                    .firstNotNullOfOrNull { attr -> img.absUrl(attr).ifBlank { img.attr(attr) }.ifBlank { null } }
            }
            .filter { it.contains("googleusercontent") || it.contains("blogger") }
            .distinct()
        if (images.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — $url")
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        if (chapter.url.startsWith("http")) chapter.url else baseUrl + chapter.url

    private fun parseStatus(text: String): Int = when {
        text.contains("ongoing", true) -> SManga.ONGOING
        text.contains("completed", true) || text.contains("complete", true) -> SManga.COMPLETED
        text.contains("hiatus", true) -> SManga.ON_HIATUS
        else -> SManga.UNKNOWN
    }

    private fun stringList(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull {
            array.optText(it).orEmpty().trim().ifBlank { null }
        }
    }

    private fun tokens(text: String): List<String> =
        text.lowercase(Locale.ROOT).split(Regex("[^a-z0-9]+"))
            .filter { it.isNotBlank() }

    /** True when [title]'s tokens appear as a contiguous run in [entryTitle]. */
    private fun titleMatches(entryTitle: String, title: String): Boolean {
        val entry = tokens(entryTitle)
        val wanted = tokens(title)
        if (wanted.isEmpty() || wanted.size > entry.size) return false
        return (0..entry.size - wanted.size).any { start ->
            entry.subList(start, start + wanted.size) == wanted
        }
    }

    private suspend fun fetchText(url: String): String = try {
        client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    private suspend fun apiGet(url: String): JSONObject {
        val body = fetchText(url)
        return try {
            JSONObject(body)
        } catch (e: Exception) {
            throw IOException("Respons bukan JSON / non-JSON response — $url", e)
        }
    }

    private fun parseIsoDate(text: String): Long {
        if (text.isBlank()) return 0L
        val formats = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
        )
        for (pattern in formats) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.ROOT).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }.parse(text)?.time
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return 0L
    }

    companion object {
        private const val CHAPTER_HOST = "https://www.mikodrive.my.id"
        private val PART_REGEX = Regex(
            "(?:part|bagian)\\s*[:\\-]?\\s*(\\d+)",
            RegexOption.IGNORE_CASE,
        )
        private val CHAPTER_REGEX = Regex(
            "(?:chapter|chapters|ch\\.?|chap\\.?|ep\\.?|episode)\\s*[:\\-]?\\s*(\\d+(?:[.,]\\d+)?)",
            RegexOption.IGNORE_CASE,
        )
        private val SORT_NAMES = arrayOf("Default", "Rating", "Terbaru", "A-Z")
        private val SORT_VALUES = arrayOf("", "rating", "latest", "az")
        private val STATUS_NAMES = arrayOf("Semua", "Ongoing", "Completed", "Hiatus", "Dropped")
        private val STATUS_VALUES = arrayOf("", "ongoing", "completed", "hiatus", "dropped")
        private val TYPE_NAMES = arrayOf("Semua", "Manga", "Doujinshi", "One-Shot", "CG Collection")
        private val TYPE_VALUES = arrayOf("", "manga", "doujinshi", "oneshot", "cg_collection")
        // Full genre list from /api/catalog/metadata, live 29 Dec 2026.
        private val GENRES = listOf("Action", "Admventure", "Adult", "Adventure", "age gap", "Ahegao", "alcohol", "alteration of common sense", "Banished Hero", "bbw", "beauty mark", "Bedroom Domination", "Big A**", "big areolae", "big ass", "Big B****ts", "Big breasts", "big nipples", "bikini", "blowjob", "bondage", "boss x subordinate", "brainwashing", "breast feeding", "Butler", "Cheat", "Cheating", "childhood friend", "Childhood Friends", "clothed sex", "Comedy", "Cousin", "cowgirl", "Creampie", "Crossdressing", "dark skin", "Doujinshi", "Drama", "drunk", "Duke's Daughter", "Ecchi", "Elf", "Erotic", "Erotica", "Exclusive", "Fantasy", "Fellatio", "female boss", "female domination", "femdom", "ffm threesome", "footjob", "french kiss", "full body contact", "Gap moe", "Glasses", "Gore", "Graphic violence", "group", "Gyaru", "Gym Uniform", "hairy", "Harem", "Hentai", "hitozuma", "horns", "Horror", "huge breasts", "humiliation", "hypnosis", "icha love", "icha-love", "Im****nation", "Impregnation", "In***t", "Incest", "incontinence", "Introvert MC", "Isekai", "kemonomimi", "kissing", "Living Together", "locker sex", "Magic", "Maid", "Male-oriented", "married woman", "mating press", "Mature", "Mecha", "MILF", "Mind Break", "minshuku", "multimouth blowjob", "Multiple Creampie", "Multiple Orgasm", "multiple paizuri", "muscular", "Mystery", "Nakadashi", "netorare", "Noble", "NTR", "nun", "nuru gucha", "Ojou-sama", "onee shota", "Oppai", "Oya****n", "Paizuri", "Pleasure Fall", "Plump", "pregnant", "Princess", "Psychological", "Pure love", "Reincarnation", "restrained", "restraint", "Rising from Ruin", "Romance", "Rough Translation", "sadistic sister", "sagging breasts", "School", "School Life", "School Uniform", "Schoolgirl", "Sci-Fi", "Scumbag MC", "Seinen", "Sex Friends", "sex slavery", "Sexual Violence", "Shota", "Shotacon", "Shounen", "Size Difference", "Slice of Life", "Smut", "soft S&M", "sole female", "sole male", "Stepsister", "stockings", "Story arc", "Strategy Game", "Strongest Protagonist", "summer", "Summoned Hero", "Supernatural", "Survival", "Sweating", "sweaty sex", "Swimsuit", "thigh sex", "tied up", "tight space", "Tragedy", "training", "Tsundere", "urination", "vacation", "Vanilla", "Virgin MC", "virginity", "voyeurism", "Wholesome", "Yandere")
    }
}
