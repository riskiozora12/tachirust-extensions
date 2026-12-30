package eu.kanade.tachiyomi.multisrc.comicland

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
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * ComicLand (https://comicland.org) dedicated parser, 29 Dec 2026.
 *
 * The all-languages batch pointed this module at the generic engine,
 * which probes Madara/MangaThemesia listing URLs, so Terbaru failed
 * with "no titles parsed" (user screenshot 29 Dec 2026 05:58 WITA).
 * comicland.org is a React SPA; its own JSON API was found in the
 * site JS bundle and verified live the same day (skill impit_tls +
 * curl):
 *  - Latest: GET https://api.comicland.org/api/comics?offset=&limit=
 *    -> {code:0,data:{list:[{id,slug,title,description,cover_url}]}}
 *    (the site home "recommend" feed; the site has no latest route).
 *  - Popular: GET /api/comics/popular -> same list shape, one page.
 *  - Search: GET /api/comic/search?q=&offset=&limit=
 *    -> {code:0,data:{items:[...],total,has_more}}.
 *  - Detail: GET /api/comic/detail?slug= -> title, description,
 *    cover_url, chapters[{chapter_index,title,page_count}],
 *    authors/artists[{name}], genres[{name}], alt_titles[].
 *  - Reader: GET /api/chapter/pages_by_index?slug=&index=
 *    -> {pages:[cdn image URLs], chapter_count}.
 * Covers/pages live on cdn.comicland.org (verified HTTP 200).
 * Web routes are /comic/<slug> and /comic/<slug>/chapter/<index>.
 * No desktop UA override: the app/WebView mobile UA stays.
 * versionId = 2, host-locked, own icon.
 */
abstract class ComicLandSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "ComicLand"
    override val lang = "en"
    override val baseUrl = "https://comicland.org"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")


    private class GenreTextFilter :
        eu.kanade.tachiyomi.source.model.Filter.Text(
            "Genre (slug, mis. action)",
        )

    override fun getFilterList(): FilterList = FilterList(
        eu.kanade.tachiyomi.source.model.Filter.Header(
            "Situs tidak menerbitkan daftar genre; isi slug " +
                "genre dari halaman detail (rute web " +
                "/genre/<slug>). Kosongkan pencarian untuk " +
                "memakai filter genre",
        ),
        GenreTextFilter(),
    )

    override suspend fun getPopularManga(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val data = fetchData("$API/comics/popular")
        val mangas = parseList(data.optJSONArray("list"))
        if (mangas.isEmpty()) {
            throw IOException("Tidak ada judul / no titles — $name Populer")
        }
        return MangasPage(mangas, false)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val offset = (page - 1) * PAGE_SIZE
        val data = fetchData("$API/comics?offset=$offset&limit=$PAGE_SIZE")
        val mangas = parseList(data.optJSONArray("list"))
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException("Tidak ada judul / no titles — $name Terbaru")
            }
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, mangas.size >= PAGE_SIZE)
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        // Filter genre 31 Dec 2026: bundle situs sendiri
        // memanggil /comics_by_genre?name=<slug genre>
        // &offset=&limit=20 (halaman web /genre/<slug>);
        // API 403 dari VM, daftar genre tidak diterbitkan
        // situs, jadi Text slug jujur, bukan checklist karangan.
        val genre = filters.filterIsInstance<GenreTextFilter>()
            .firstOrNull()?.state?.trim()?.lowercase()
            ?.replace(" ", "-")?.takeIf { it.isNotBlank() }
        val q = query.trim()
        if (genre != null && q.isNotBlank()) {
            throw IOException(
                "Kosongkan pencarian untuk memakai filter genre",
            )
        }
        val offset = (page - 1) * PAGE_SIZE
        if (genre != null) {
            val url = "$API/comics_by_genre".toHttpUrl().newBuilder()
                .addQueryParameter("name", genre)
                .addQueryParameter("offset", offset.toString())
                .addQueryParameter("limit", PAGE_SIZE.toString())
                .build().toString()
            val data = fetchData(url)
            val mangas = parseList(data.optJSONArray("list"))
            if (mangas.isEmpty() && page == 1) {
                throw IOException(
                    "Tidak ada hasil / no results — genre: $genre",
                )
            }
            return MangasPage(mangas, mangas.size >= PAGE_SIZE)
        }
        if (q.isBlank()) return getLatestUpdates(page)
        val url = "$API/comic/search".toHttpUrl().newBuilder()
            .addQueryParameter("q", q)
            .addQueryParameter("offset", offset.toString())
            .addQueryParameter("limit", PAGE_SIZE.toString())
            .build().toString()
        val data = fetchData(url)
        val mangas = parseList(data.optJSONArray("items"))
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException("Tidak ada hasil / no results — $name: $q")
            }
            return MangasPage(emptyList(), false)
        }
        val hasMore = data.optBoolean("has_more", mangas.size >= PAGE_SIZE)
        return MangasPage(mangas, hasMore)
    }

    private fun parseList(list: JSONArray?): List<SManga> {
        if (list == null) return emptyList()
        return (0 until list.length()).mapNotNull { index ->
            val item = list.optJSONObject(index) ?: return@mapNotNull null
            val slug = item.optText("slug") ?: return@mapNotNull null
            val title = item.optText("title") ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = "/comic/$slug"
                manga.thumbnail_url = item.optText("cover_url")
                manga.description = item.optText("description")
            }
        }.distinctBy { it.url }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val slug = slugOf(manga.url)
        val data = fetchData("$API/comic/detail?slug=$slug")
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = data.optText("title") ?: manga.title
                created.thumbnail_url = data.optText("cover_url")
                    ?: manga.thumbnail_url
                created.author = namesOf(data.optJSONArray("authors"))
                created.artist = namesOf(data.optJSONArray("artists"))
                created.genre = namesOf(data.optJSONArray("genres"))
                val alt = data.optJSONArray("alt_titles")?.let { array ->
                    (0 until array.length()).mapNotNull { array.optText(it) }
                }.orEmpty()
                created.description = listOfNotNull(
                    data.optText("description"),
                    alt.takeIf { it.isNotEmpty() }
                        ?.joinToString(prefix = "Alt: "),
                ).joinToString("\n\n").takeIf { it.isNotBlank() }
                created.status = SManga.UNKNOWN
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val array = data.optJSONArray("chapters")
            val parsed = if (array == null) {
                emptyList()
            } else {
                (0 until array.length()).mapNotNull { index ->
                    val item = array.optJSONObject(index)
                        ?: return@mapNotNull null
                    val chapterIndex = item.optInt("chapter_index", 0)
                        .takeIf { it > 0 } ?: return@mapNotNull null
                    SChapter.create().also { chapter ->
                        chapter.url = "/comic/$slug/chapter/$chapterIndex"
                        chapter.name = item.optText("title")
                            ?: "Chapter $chapterIndex"
                        chapter.chapter_number = chapterIndex.toFloat()
                    }
                }
            }
            // App expects newest first.
            parsed.sortedByDescending { it.chapter_number }
                .distinctBy { it.url }
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        // /comic/<slug>/chapter/<index>
        val parts = chapter.url.trim('/').split('/')
        val slug = parts.getOrNull(1)
            ?: throw IOException("Bab tidak ditemukan / chapter not found — ${chapter.url}")
        val index = parts.getOrNull(3)?.toIntOrNull()
            ?: throw IOException("Bab tidak ditemukan / chapter not found — ${chapter.url}")
        val data = fetchData(
            "$API/chapter/pages_by_index?slug=$slug&index=$index",
        )
        val array = data.optJSONArray("pages")
        val images = if (array == null) {
            emptyList()
        } else {
            (0 until array.length()).mapNotNull { array.optText(it) }
                .distinct()
        }
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — ${chapter.url}",
            )
        }
        return images.mapIndexed { i, imageUrl ->
            Page(i, baseUrl + chapter.url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private fun slugOf(url: String): String =
        url.trim('/').split('/').getOrNull(1)?.takeIf { it.isNotBlank() }
            ?: throw IOException("Judul tidak ditemukan / title not found — $url")

    private fun namesOf(array: JSONArray?): String? {
        if (array == null) return null
        return (0 until array.length())
            .mapNotNull { array.optJSONObject(it)?.optText("name") }
            .distinct().joinToString()
            .takeIf { it.isNotBlank() }
    }

    private suspend fun fetchData(url: String): JSONObject {
        val json = try {
            val body = client.newCall(GET(url, headers))
                .awaitSuccessRetry()
                .use { it.body.string() }
            JSONObject(body)
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException(
                "HTTP gagal / request failed: ${e.message} — $url", e,
            )
        }
        val data = json.optJSONObject("data")
        if (json.optInt("code", -1) != 0 || data == null) {
            throw IOException(
                "Situs menolak / site refused: " +
                    (json.optText("message") ?: "unknown") + " — $url",
            )
        }
        return data
    }

    companion object {
        private const val API = "https://api.comicland.org/api"
        private const val PAGE_SIZE = 20
    }
}
