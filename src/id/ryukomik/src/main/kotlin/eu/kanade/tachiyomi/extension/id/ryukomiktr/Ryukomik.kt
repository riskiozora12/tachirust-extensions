package eu.kanade.tachiyomi.extension.id.ryukomiktr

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
import java.util.Locale
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException

/**
 * Ryukomik (ryukomik.com): multi-source aggregator (Next.js SSR),
 * live-tested 27 Dec 2026. This extension uses its main "kiryuu"
 * source: listing via the site JSON API api.ryukomik.com/kiryuu/
 * pustaka?page=N (latest, 24/page, hasMore), detail
 * /komik/kiryuu/<slug> with
 * chapters /chapter/kiryuu/<slug>/chapter-<n>.<id>, reader images
 * server-rendered. Search uses the site's own JSON helper
 * api.ryukomik.com/kiryuu/search?q= (detail_link slug is mapped back
 * to the ryukomik route). The site has no popular ordering
 * (filters orderby is only modified/date/title and home
 * populer_manga/manhwa/manhua are empty, verified 29 Dec 2026), so
 * Popular uses pustaka-filter?orderby=date (newest series), which
 * differs from Latest (orderby=modified). Own extension + site icon
 * (/icon-v3-192.png 192x192).
 */
class Ryukomik : HttpSource() {
    init { HostLock.verify() }

    override val name = "Ryukomik"
    override val baseUrl = "https://ryukomik.com"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    // No Referer header: covers live on v8.kiryuu.to behind hotlink
    // protection that 403s / drops requests carrying a ryukomik.com
    // Referer (jpg/png blocked, webp passed — user screenshot 27 Dec
    // 2026 night showed exactly that pattern). The site itself loads
    // covers with referrerPolicy="no-referrer". Site + search API were
    // verified 200 without Referer, and reader images are on
    // cdn.kiryuu.io. Do not re-add Referer here; the host reuses these
    // headers for thumbnail and page image requests.
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")


    private class SortFilter : Filter.Select<String>("Urutan", SORT_NAMES) {
        val value: String get() = SORT_VALUES[state]
    }
    private class GenreFilter(name: String, val slug: String) : Filter.TriState(name)
    private class GenreGroup(genres: List<Pair<String, String>>) :
        Filter.Group<GenreFilter>("Genre", genres.map { GenreFilter(it.first, it.second) })

    override fun getFilterList(): FilterList = FilterList(SortFilter(), GenreGroup(GENRES))

    override suspend fun getPopularManga(page: Int): MangasPage =
        fetchApiCards("https://api.ryukomik.com/kiryuu/pustaka-filter?page=$page&orderby=date")
    override suspend fun getLatestUpdates(page: Int): MangasPage =
        fetchApiCards("https://api.ryukomik.com/kiryuu/pustaka?page=$page")

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val included = mutableListOf<String>()
        var sort = ""
        val excluded = mutableSetOf<String>()
        filters.forEach { filter ->
            if (filter is SortFilter) sort = filter.value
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
        if (genre.isNotBlank()) {
            val result = fetchApiCards(
                "https://api.ryukomik.com/kiryuu/pustaka-filter?page=$page&orderby=${sort.ifBlank { "modified" }}&genre=$genre",
                emptyIsError = false,
            )
            val extra = included.drop(1)
            val filtered = result.mangas.filter { manga ->
                val genres = manga.genre.orEmpty().split(",")
                    .map { it.trim().lowercase(Locale.ROOT).replace(' ', '-') }
                (extra.isEmpty() || genres.containsAll(extra)) &&
                    genres.none { it.replace('-', ' ') in excluded } &&
                    (query.isBlank() || manga.title.contains(query.trim(), true))
            }
            return MangasPage(filtered, result.hasNextPage)
        }
        if (sort.isNotBlank() && query.isBlank()) {
            return fetchApiCards(
                "https://api.ryukomik.com/kiryuu/pustaka-filter?page=$page&orderby=$sort",
                emptyIsError = false,
            )
        }
        if (page > 1 || query.isBlank()) return getLatestUpdates(page)
        val url = "https://api.ryukomik.com/kiryuu/search".toHttpUrl().newBuilder()
            .addQueryParameter("q", query).build().toString()
        val data = apiGet(url).optJSONArray("data") ?: JSONArray()
        val mangas = (0 until data.length()).mapNotNull { i ->
            val item = data.optJSONObject(i) ?: return@mapNotNull null
            val title = item.optText("title").orEmpty()
            val slug = item.optText("detail_link").orEmpty().trimEnd('/').substringAfterLast('/')
            if (title.isBlank() || slug.isBlank()) return@mapNotNull null
            SManga.create().also { created ->
                created.url = "/komik/kiryuu/$slug"
                created.title = title
                created.thumbnail_url = item.optText("image").orEmpty().ifBlank { null }
            }
        }.distinctBy { it.url }
        return MangasPage(mangas, false)
    }

    private suspend fun fetchApiCards(
        url: String,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val json = apiGet(url)
        val data = json.optJSONArray("data") ?: JSONArray()
        val mangas = (0 until data.length()).mapNotNull { i ->
            val item = data.optJSONObject(i) ?: return@mapNotNull null
            val title = item.optText("title").orEmpty()
            val slug = item.optText("slug").orEmpty()
                .ifBlank { item.optText("detail_link").orEmpty().trimEnd('/').substringAfterLast('/') }
            if (title.isBlank() || slug.isBlank()) return@mapNotNull null
            SManga.create().also { created ->
                created.url = "/komik/kiryuu/$slug"
                created.title = title
                created.thumbnail_url = item.optText("image").orEmpty().ifBlank { null }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && emptyIsError) throw IOException("Tidak ada hasil / no results — $url")
        val hasNext = if (json.has("hasMore")) json.optBoolean("hasMore") else mangas.size >= 24
        return MangasPage(mangas, mangas.isNotEmpty() && hasNext)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val doc = fetchDocument(baseUrl + manga.url)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = doc.selectFirst("h1")?.text()?.trim()?.ifBlank { null } ?: manga.title
                created.thumbnail_url = doc.selectFirst("meta[property=og:image]")?.attr("content")
                    ?.ifBlank { null } ?: manga.thumbnail_url
                created.description = doc.select("p").map { it.text().trim() }
                    .filter { it.length > 40 }.maxByOrNull { it.length }
                created.genre = doc.select("a[href*=/genre/]")
                    .filter { it.closest("nav, header, footer") == null }.map { it.text().trim() }
                    .filter { it.isNotBlank() }.distinct().joinToString().ifBlank { null }
                created.status = SManga.UNKNOWN
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select("a[href*=/chapter/]").mapNotNull { link ->
                val path = pathOf(link.absUrl("href"))
                val match = CHAPTER_REGEX.find(path) ?: return@mapNotNull null
                val number = match.groupValues[1].toFloatOrNull() ?: -1f
                SChapter.create().also { created ->
                    created.url = path
                    created.name = "Chapter ${match.groupValues[1]}"
                    created.chapter_number = number
                }
            }.distinctBy { it.url }.sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter ditemukan / no chapters — ${manga.url}")
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val doc = fetchDocument(url)
        val images = doc.select("img").mapNotNull { img ->
            img.absUrl("data-src").ifBlank { img.absUrl("src") }.ifBlank { null }
        }.filter {
            !it.contains("/flags/") && !it.contains("icon", ignoreCase = true) &&
                !it.contains("premium", ignoreCase = true) &&
                !it.contains("histats", ignoreCase = true) &&
                !it.endsWith(".svg", ignoreCase = true)
        }.distinct()
        if (images.isEmpty()) throw IOException("Tidak ada halaman gambar / no page images — $url")
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchString(url: String): String = try {
        client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    private suspend fun fetchDocument(url: String): Document = Jsoup.parse(fetchString(url), url)

    private suspend fun apiGet(url: String): JSONObject = try {
        JSONObject(fetchString(url))
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("Respons bukan JSON / non-JSON response — $url", e)
    }

    private fun pathOf(href: String): String = runCatching {
        href.toHttpUrl().encodedPath
    }.getOrDefault(href.trim().removePrefix(baseUrl))

    companion object {
        private val CHAPTER_REGEX = Regex("/chapter-([0-9]+(?:\\.[0-9]+)?)\\.")

        // From /genre?source=kiryuu (live 27 Dec 2026), common subset.
        private val SORT_NAMES = arrayOf("Terbaru", "Seri Baru", "Z-A")
        private val SORT_VALUES = arrayOf("modified", "date", "title")
        private val GENRES = listOf(
            "Action" to "action", "Adult" to "adult", "Adventure" to "adventure",
            "Comedy" to "comedy", "Drama" to "drama", "Ecchi" to "ecchi",
            "Fantasy" to "fantasy", "Harem" to "harem", "Historical" to "historical",
            "Horror" to "horror", "Isekai" to "isekai", "Josei" to "josei",
            "Martial Arts" to "martial-arts", "Mature" to "mature", "Mecha" to "mecha",
            "Murim" to "murim", "Mystery" to "mystery", "Psychological" to "psychological",
            "Romance" to "romance", "School Life" to "school-life", "Sci-Fi" to "sci-fi",
            "Seinen" to "seinen", "Shoujo" to "shoujo", "Shounen" to "shounen",
            "Slice of Life" to "slice-of-life", "Sports" to "sports",
            "Supernatural" to "supernatural", "Thriller" to "thriller",
            "Tragedy" to "tragedy", "Wuxia" to "wuxia", "Yaoi" to "yaoi", "Yuri" to "yuri",
        )
    }
}
