package eu.kanade.tachiyomi.multisrc.dankefrslesen

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.multisrc.hostlock.optText
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Headers
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.IOException

/**
 * Danke fürs Lesen (https://danke.moe) dedicated parser, 29 Dec 2026.
 *
 * User screenshot: Terbaru empty, the generic engine probed
 * WordPress-style URLs and ended at /manga/ HTTP 404. The site is
 * a Guya reader (upstream Keiyoushi Guya multisrc, Apache-2.0)
 * with a JSON API, verified live 29 Dec 2026 via impit_tls:
 *  - Listing/search: GET /api/get_all_series/ returns an object
 *    keyed by title (656 series) with slug, cover, author, artist
 *    and last_updated (epoch seconds). Latest sorts by
 *    last_updated descending (Rentarou's Family first live),
 *    Popular alphabetically (the API exposes no view counts),
 *    search filters titles locally. Chunked 50 per page.
 *  - Detail/chapters: GET /api/series/<slug>/ (100 Girlfriends:
 *    308 chapters). Chapters keyed by number ("5.5" included),
 *    one entry per scanlator group, is_public honoured,
 *    release_date per group in epoch seconds.
 *  - Reader: page files from the same series payload, served at
 *    /media/manga/<slug>/chapters/<folder>/<group>/<file>
 *    (HTTP 206 verified), cover under /media/manga/ too.
 * No desktop UA override: the app/WebView mobile UA stays.
 * versionId = 2, host-locked, own icon.
 */
open class DankeSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Danke fürs Lesen"
    override val baseUrl = "https://danke.moe"
    override val lang = "en"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")


    private class SortFilter :
        eu.kanade.tachiyomi.source.model.Filter.Select<String>(
            "Sort",
            arrayOf("Latest update", "Title A-Z"),
        ) {
        val value: String get() = arrayOf("latest", "title")[state]
    }

    private class AuthorFilter :
        eu.kanade.tachiyomi.source.model.Filter.Text("Author")

    private class ArtistFilter :
        eu.kanade.tachiyomi.source.model.Filter.Text("Artist")

    override fun getFilterList(): FilterList = FilterList(
        eu.kanade.tachiyomi.source.model.Filter.Header(
            "Situs/API tidak punya data genre, status, " +
                "atau type (656 seri dicek 31 Dec 2026); " +
                "filter dari field API yang ada",
        ),
        SortFilter(), AuthorFilter(), ArtistFilter(),
    )

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing(page) { series ->
            series.sortedBy { sortKey(it.title) }
        }

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing(page) { series ->
            series.sortedByDescending { it.lastUpdated }
        }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val sort = filters.filterIsInstance<SortFilter>()
            .firstOrNull()?.value ?: "latest"
        val author = filters.filterIsInstance<AuthorFilter>()
            .firstOrNull()?.state?.trim()?.lowercase()
            .orEmpty()
        val artist = filters.filterIsInstance<ArtistFilter>()
            .firstOrNull()?.state?.trim()?.lowercase()
            .orEmpty()
        return listing(page) { series ->
            val needle = query.trim().lowercase()
            val filtered = series.filter {
                (needle.isEmpty() ||
                    it.title.lowercase().contains(needle)) &&
                    (author.isEmpty() ||
                        it.author?.lowercase()
                            ?.contains(author) == true) &&
                    (artist.isEmpty() ||
                        it.artist?.lowercase()
                            ?.contains(artist) == true)
            }
            if (sort == "title") {
                filtered.sortedBy { sortKey(it.title) }
            } else {
                filtered.sortedByDescending { it.lastUpdated }
            }
        }
    }

    private fun sortKey(title: String): String =
        title.trimStart('"', '\'', '#', ' ').lowercase()

    private data class SeriesEntry(
        val title: String,
        val slug: String,
        val cover: String?,
        val lastUpdated: Long,
        val author: String?,
        val artist: String?,
    )

    private suspend fun listing(
        page: Int,
        sort: (List<SeriesEntry>) -> List<SeriesEntry>,
    ): MangasPage {
        val json = fetchJson("$baseUrl/api/get_all_series/")
        val entries = mutableListOf<SeriesEntry>()
        val titles = json.keys()
        while (titles.hasNext()) {
            val title = titles.next()
            val entry = json.optJSONObject(title) ?: continue
            val slug = entry.optText("slug") ?: continue
            entries += SeriesEntry(
                title = title,
                slug = slug,
                cover = entry.optText("cover")?.let { absolute(it) },
                lastUpdated = entry.optLong("last_updated", 0L),
                author = entry.optText("author"),
                artist = entry.optText("artist"),
            )
        }
        val sorted = sort(entries)
        val from = (page - 1) * PAGE_SIZE
        if (from >= sorted.size) return MangasPage(emptyList(), false)
        val chunk = sorted.subList(
            from,
            minOf(from + PAGE_SIZE, sorted.size),
        )
        val mangas = chunk.map { entry ->
            SManga.create().also { manga ->
                manga.title = entry.title
                manga.url = "/read/manga/${entry.slug}/"
                manga.thumbnail_url = entry.cover
            }
        }
        return MangasPage(mangas, from + PAGE_SIZE < sorted.size)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) {
            return SMangaUpdate(manga, chapters)
        }
        val slug = slugOf(manga.url)
        val json = fetchJson("$baseUrl/api/series/$slug/")
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = json.optText("title") ?: manga.title
                created.thumbnail_url = json.optText("cover")
                    ?.let { absolute(it) } ?: manga.thumbnail_url
                created.author = json.optText("author")
                created.artist = json.optText("artist")
                    ?: created.author
                created.description = json.optText("description")
                    ?.let { Jsoup.parse(it).text().trim() }
                    ?.ifEmpty { null }
                created.status = SManga.UNKNOWN
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            parseChapters(slug, json)
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    private fun parseChapters(slug: String, json: JSONObject): List<SChapter> {
        val groupNames = json.optJSONObject("groups")
        val chaptersJson = json.optJSONObject("chapters")
            ?: return emptyList()
        val result = mutableListOf<SChapter>()
        val numbers = chaptersJson.keys()
        while (numbers.hasNext()) {
            val number = numbers.next()
            val chapter = chaptersJson.optJSONObject(number) ?: continue
            if (!chapter.optBoolean("is_public", true)) continue
            val title = chapter.optText("title")
            val groups = chapter.optJSONObject("groups") ?: continue
            val releaseDates = chapter.optJSONObject("release_date")
            val groupIds = groups.keys()
            while (groupIds.hasNext()) {
                val groupId = groupIds.next()
                val pages = groups.optJSONArray(groupId) ?: continue
                if (pages.length() == 0) continue
                result += SChapter.create().also { created ->
                    created.url = "/read/manga/$slug/$number/$groupId/"
                    created.name = if (title.isNullOrEmpty()) {
                        "Chapter $number"
                    } else {
                        "Chapter $number: $title"
                    }
                    created.chapter_number =
                        number.toFloatOrNull() ?: -1f
                    created.scanlator = groupNames?.optText(groupId)
                    created.date_upload =
                        (releaseDates?.optLong(groupId, 0L) ?: 0L) * 1000L
                }
            }
        }
        return result.sortedByDescending { it.chapter_number }
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        // /read/manga/<slug>/<number>/<group>/
        val parts = chapter.url.trim('/').split('/')
        if (parts.size < 5) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    baseUrl + chapter.url,
            )
        }
        val slug = parts[2]
        val number = parts[3]
        val groupId = parts[4]
        val json = fetchJson("$baseUrl/api/series/$slug/")
        val chapterJson = json.optJSONObject("chapters")
            ?.optJSONObject(number)
        val folder = chapterJson?.optText("folder")
        val files = chapterJson?.optJSONObject("groups")
            ?.optJSONArray(groupId)
        if (folder.isNullOrEmpty() || files == null ||
            files.length() == 0
        ) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "buka di WebView: " + baseUrl + chapter.url,
            )
        }
        val images = (0 until files.length()).mapNotNull { index ->
            files.optText(index)?.let { file ->
                "$baseUrl/media/manga/$slug/chapters/$folder/" +
                    "$groupId/$file"
            }
        }.distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    baseUrl + chapter.url,
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, baseUrl + chapter.url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private fun slugOf(url: String): String =
        url.trim('/').split('/').getOrNull(2)
            ?: throw IOException("URL seri tidak dikenal: $url")

    private fun absolute(path: String): String =
        if (path.startsWith("http")) path else baseUrl + path

    private suspend fun fetchJson(url: String): JSONObject = try {
        val body = client.newCall(GET(url, headers))
            .awaitSuccessRetry().use { it.body.string() }
        JSONObject(body)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException(
            "HTTP gagal / request failed: ${e.message} — $url", e,
        )
    }

    companion object {
        private const val PAGE_SIZE = 50
    }
}
