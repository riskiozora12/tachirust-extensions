package eu.kanade.tachiyomi.extension.id.siikomiktr

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import java.util.Locale
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.time.Instant

/**
 * Siikomik (siikomik.com): Next.js SSR comic site.
 *
 * Browse/search use the site's own catalog API, live-tested
 * 29 Dec 2026: GET /api/v1/comic?limit=24&sort=latest|popular
 * [&cursor=offset:<n>][&q=<query>][&genre=<slug>] returns
 * {items, meta, nextCursor}; cursor is a plain offset, page 2
 * differs from page 1 with zero overlap. The old parser read the
 * SSR /komik/ page only (24 cards, hasNext=false), so Terbaru
 * stopped after one page and Popular equalled Latest.
 *
 * Detail /komik/<slug>/: the rendered chapter <a> list omits
 * locked chapters (except the latest via "Baca akhir"), so one
 * chapter was always missing. The RSC payload's initialChapters
 * array carries every chapter (slug, name, number, publishedAt,
 * locked); parse that, mark locked with 🔒, fall back to the
 * <a> list. Verified: Tears on a Withered Flower 133 chapters
 * (was 132), Let's Raise the Villain Properly 48 (was 47).
 *
 * Reader /komik/<slug>/chapter-<n>/: page images are signed
 * /api/media/... URLs in the SSR payload, deduped in order,
 * cover variants dropped. Locked chapters carry no page images
 * (only the cover), so detect the chapter object's locked flag
 * and fail honestly instead of returning the cover as a page.
 */
class Siikomik : HttpSource() {
    init { HostLock.verify() }

    override val name = "Siikomik"
    override val baseUrl = "https://siikomik.com"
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
    private class GenreFilter(name: String, val slug: String) : Filter.TriState(name)
    private class GenreGroup(genres: List<Pair<String, String>>) :
        Filter.Group<GenreFilter>("Genre", genres.map { GenreFilter(it.first, it.second) })

    override fun getFilterList(): FilterList = FilterList(SortFilter(), StatusFilter(), GenreGroup(GENRES))

    override suspend fun getPopularManga(page: Int): MangasPage =
        fetchCatalog(page, sort = "popular")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        fetchCatalog(page, sort = "latest")

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val included = mutableListOf<String>()
        var sort = ""
        var status = ""
        val excluded = mutableSetOf<String>()
        filters.forEach { filter ->
            if (filter is SortFilter) sort = filter.value
            if (filter is StatusFilter) status = filter.value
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
        val genre = included.firstOrNull().orEmpty()
        if (query.isBlank() && genre.isBlank() && excluded.isEmpty() &&
            sort.isBlank() && status.isBlank()) {
            return getLatestUpdates(page)
        }
        val result = fetchCatalog(
            page, sort = sort.ifBlank { "latest" }, query = query, genre = genre,
            status = status,
            emptyIsError = false,
        )
        val extra = included.drop(1)
        val filtered = result.mangas.filter { manga ->
            val genres = manga.genre.orEmpty().split(",")
                .map { it.trim().lowercase(Locale.ROOT).replace(' ', '-') }
            (extra.isEmpty() || genres.containsAll(extra)) &&
                genres.none { it.replace('-', ' ') in excluded }
        }
        return MangasPage(filtered, result.hasNextPage)
    }

    private suspend fun fetchCatalog(
        page: Int,
        sort: String,
        query: String = "",
        genre: String = "",
        status: String = "",
        emptyIsError: Boolean = true,
    ): MangasPage {
        val url = "$baseUrl/api/v1/comic".toHttpUrl().newBuilder()
            .addQueryParameter("limit", PAGE_SIZE.toString())
            .addQueryParameter("sort", sort)
            .apply {
                if (page > 1) {
                    addQueryParameter("cursor", "offset:${(page - 1) * PAGE_SIZE}")
                }
                if (query.isNotBlank()) addQueryParameter("q", query)
                if (genre.isNotBlank()) addQueryParameter("genre", genre)
                if (status.isNotBlank()) addQueryParameter("status", status)
            }
            .build().toString()
        val root = JSONObject(fetchString(url))
        val items = root.optJSONArray("items")
        val mangas = mutableListOf<SManga>()
        if (items != null) {
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                val slug = item.text("slug") ?: continue
                val title = item.text("title") ?: continue
                val cover = item.optJSONObject("cover")
                mangas += SManga.create().also { created ->
                    created.url = "/komik/$slug/"
                    created.title = title
                    created.thumbnail_url = cover?.text("thumbnail250")
                        ?: cover?.text("url")
                }
            }
        }
        if (mangas.isEmpty()) {
            if (page > 1 || !emptyIsError) return MangasPage(emptyList(), false)
            throw IOException("Tidak ada hasil / no results — $url")
        }
        return MangasPage(mangas, mangas.isNotEmpty() && root.text("nextCursor") != null)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val html = fetchString(baseUrl + manga.url)
        val doc = Jsoup.parse(html, baseUrl + manga.url)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = doc.selectFirst("h1")?.text()?.trim()?.ifBlank { null } ?: manga.title
                created.thumbnail_url = doc.selectFirst("meta[property=og:image]")?.attr("content")
                    ?.ifBlank { null } ?: manga.thumbnail_url
                created.description = doc.select("p").map { it.text().trim() }
                    .filter { it.length > 40 }.maxByOrNull { it.length }
                created.genre = doc.select("a[href*=genre=]")
                    .filter { it.closest("nav, header, footer") == null }.map { it.text().trim() }
                    .filter { it.isNotBlank() }.distinct().joinToString().ifBlank { null }
                val text = doc.body().text()
                created.status = when {
                    text.contains("OnGoing", true) || text.contains("Ongoing", true) -> SManga.ONGOING
                    text.contains("Completed", true) -> SManga.COMPLETED
                    text.contains("Hiatus", true) -> SManga.ON_HIATUS
                    else -> SManga.UNKNOWN
                }
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            parseChapters(html, manga.url).ifEmpty { parseChapterLinks(doc, manga.url) }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter ditemukan / no chapters — ${manga.url}")
        }
        return SMangaUpdate(details, chapterList)
    }

    /**
     * Every chapter from the RSC initialChapters array, locked
     * ones included. Objects look like (escaped in the payload):
     * \"slug\":\"chapter-48\",\"name\":\"Chapter 48\",\"title\":null,
     * \"number\":48,\"publishedAt\":\"2026-12-26T14:28:47.584Z\",
     * \"price\":50,\"freeAt\":null,\"locked\":true
     */
    private fun parseChapters(html: String, mangaUrl: String): List<SChapter> {
        val start = html.indexOf("initialChapters")
        if (start < 0) return emptyList()
        val segment = html.substring(start)
        val base = mangaUrl.trimEnd('/')
        return CHAPTER_OBJECT_REGEX.findAll(segment).map { match ->
            val slug = match.groupValues[1]
            val name = match.groupValues[2]
            val locked = match.groupValues[5] == "true"
            SChapter.create().also { created ->
                created.url = "$base/$slug/"
                created.name = if (locked) "$name 🔒" else name
                created.chapter_number = match.groupValues[3].toFloatOrNull() ?: -1f
                created.date_upload = runCatching {
                    Instant.parse(match.groupValues[4]).toEpochMilli()
                }.getOrDefault(0L)
            }
        }.distinctBy { it.url }
            .sortedByDescending { it.chapter_number }
            .toList()
    }

    private fun parseChapterLinks(doc: Document, mangaUrl: String): List<SChapter> =
        doc.select("a[href*=/chapter-]").mapNotNull { link ->
            val path = pathOf(link.absUrl("href"))
            if (!path.startsWith(mangaUrl.trimEnd('/') + "/")) return@mapNotNull null
            val match = CHAPTER_REGEX.find(path) ?: return@mapNotNull null
            SChapter.create().also { created ->
                created.url = path
                created.name = "Chapter ${match.groupValues[1]}"
                created.chapter_number = match.groupValues[1].toFloatOrNull() ?: -1f
            }
        }.distinctBy { it.url }.sortedByDescending { it.chapter_number }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val html = fetchString(url)
        val slug = CHAPTER_REGEX.find(chapter.url)?.let { "chapter-${it.groupValues[1]}" }
        if (slug != null && isLockedChapter(html, slug)) {
            throw IOException(
                "Chapter ini terkunci (berbayar) di Siikomik — " +
                    "buka lewat WebView dan login/beli di situsnya. / " +
                    "Locked paid chapter — open in WebView. — $url",
            )
        }
        // Signed media URLs appear several times in the SSR payload;
        // keep first occurrence order, drop cover-sized variants.
        val images = MEDIA_REGEX.findAll(html.replace("&amp;", "&"))
            .map { it.value }
            .filter { !it.contains("-193x278") && !it.contains("-250x500") &&
                !it.contains("-350x490") && !it.contains("-430x430") &&
                !it.contains("-450x450") }
            .distinct()
            .toList()
        if (images.isEmpty()) throw IOException("Tidak ada halaman gambar / no page images — $url")
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    /** The reader payload's own chapter object, before "next". */
    private fun isLockedChapter(html: String, slug: String): Boolean {
        val pattern = Regex(
            """\\?"slug\\?":\\?"${Regex.escape(slug)}\\?",\\?"name\\?":\\?"[^"\\]*\\?",""" +
                """\\?"title\\?":(?:null|\\?"[^"\\]*\\?"),\\?"number\\?":[0-9.]+,""" +
                """\\?"publishedAt\\?":\\?"[^"\\]*\\?",\\?"price\\?":[0-9]+,""" +
                """\\?"freeAt\\?":(?:null|\\?"[^"\\]*\\?"),\\?"locked\\?":true""",
        )
        return pattern.containsMatchIn(html)
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchString(url: String): String = try {
        client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    private fun pathOf(href: String): String = runCatching {
        href.toHttpUrl().encodedPath
    }.getOrDefault(href.trim().removePrefix(baseUrl))

    private fun JSONObject.text(key: String): String? =
        (opt(key) as? String)?.takeIf { it.isNotBlank() }

    companion object {
        private const val PAGE_SIZE = 24
        private val CHAPTER_REGEX = Regex("/chapter-([0-9]+(?:\\.[0-9]+)?)/?$")
        private val CHAPTER_OBJECT_REGEX = Regex(
            """\\?"slug\\?":\\?"(chapter-[0-9]+(?:\.[0-9]+)?)\\?",\\?"name\\?":\\?"([^"\\]+)\\?",""" +
                """\\?"title\\?":(?:null|\\?"[^"\\]*\\?"),\\?"number\\?":([0-9]+(?:\.[0-9]+)?),""" +
                """\\?"publishedAt\\?":\\?"([^"\\]+)\\?",\\?"price\\?":[0-9]+,""" +
                """\\?"freeAt\\?":(?:null|\\?"[^"\\]*\\?"),\\?"locked\\?":(true|false)""",
        )
        private val MEDIA_REGEX = Regex(
            "https://siikomik\\.com/api/media/[^\\s\"'<>\\\\]+\\.(?:webp|jpg|jpeg|png)(?:\\?[^\\s\"'<>\\\\]*)?",
        )

        // Genre links on /komik/ (live 27 Dec 2026).
        private val SORT_NAMES = arrayOf("Terbaru", "Populer", "Rating", "A-Z")
        private val SORT_VALUES = arrayOf("latest", "popular", "rating", "title")
        private val STATUS_NAMES = arrayOf("Semua", "Ongoing", "Completed")
        private val STATUS_VALUES = arrayOf("", "ONGOING", "COMPLETED")
        private val GENRES = listOf(
            "Action" to "action", "Adult" to "adult", "Adventure" to "adventure",
            "Comedy" to "comedy", "Drama" to "drama", "Ecchi" to "ecchi",
            "Fantasy" to "fantasy", "Harem" to "harem", "Historical" to "historical",
            "Horror" to "horror", "Mystery" to "mystery", "Office" to "office",
            "Office Workers" to "office-workers", "Psychological" to "psychological",
            "Revenge" to "revenge", "Romance" to "romance", "School Life" to "school-life",
            "Slice of Life" to "slice-of-life", "Smut" to "smut", "Sports" to "sports",
            "Supernatural" to "supernatural", "Tragedy" to "tragedy",
        )
    }
}
