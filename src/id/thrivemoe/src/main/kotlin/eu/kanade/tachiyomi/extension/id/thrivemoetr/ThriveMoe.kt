package eu.kanade.tachiyomi.extension.id.thrivemoetr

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
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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
 * Thrive.moe (https://thrive.moe): Indonesian Next.js (pages router) site,
 * live-tested 27 Dec 2026. All data comes from the __NEXT_DATA__ JSON:
 *  - Home: pageProps {terbaru:[], terpopuler:[{id,title,cover}],
 *    thrive:[{id,title,cover}]}. Live 28 Dec 2026 terpopuler AND
 *    terbaru were both empty, only thrive had 10 titles, so Popular
 *    threw and Jelajahi showed no results (user screenshots).
 *    Popular/Jelajahi now fall back to the thrive list.
 *  - Search: GET /search?q=... -> pageProps {res:[...]} (res still
 *    always empty 28 Dec 2026, even for an existing title); empty
 *    site results fall back to local title matching on the home list.
 *  - Genre: /genre/<slug>?page=N works again (live 29 Dec 2026):
 *    pageProps {data:[100 titles], count, page, maxPage}. Falls
 *    back to detail/rec tags if the route dies again.
 *  - Listing paging (29 Dec 2026, user "mentok"): home terbaru has
 *    88 titles and terpopuler 50, but page>1 returned empty. Lists
 *    are now paged locally PAGE_SIZE at a time with hasNext.
 *  - Detail prefers GET /api/manga/{uuid} (same shape, fresher:
 *    Yane no Shita no Artemis chapter 13 there while the cached
 *    __NEXT_DATA__ stopped at 12; chapters ascending there).
 *    Chapters 1-8 of that title exist in no Indonesian release
 *    (MangaDex id feed is 9-13 only), so they cannot be shown.
 *  - Detail: GET /title/{uuid} -> pageProps {title,alt_title,desc_ID,
 *    image,status,author[],artist[],tags[],demographic,
 *    chapterlist:[{chapter_id,chapter_number,chapter_title,created_at}]}
 *  - Reader: GET /read/{chapterUuid} -> pageProps {prefix,image:[file]}
 *    pages are https://cdn.thrive.moe/data/{prefix}/{file}
 * Covers in __NEXT_DATA__ point at uploads.mangadex.org, but that host
 * answers browser-like User-Agents with an HTML block page (200 text/html),
 * so the app image loader showed blank covers (user screenshot 27 Dec
 * 2026 night). The rendered pages use cdn.thrive.moe/covers/... .256.jpg
 * (detail .512.jpg), which serves the image to any UA; coverUrl() rewrites
 * to that CDN.
 * versionId = 2. Own extension + site icon
 * (thrive.moe/android-chrome-512x512.png from site.webmanifest).
 */
class ThriveMoe : HttpSource() {
    init { HostLock.verify() }

    override val name = "Thrive.moe"
    override val baseUrl = "https://thrive.moe"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    private class GenreFilter(name: String, val slug: String) : Filter.TriState(name)
    private class GenreGroup(genres: List<Pair<String, String>>) :
        Filter.Group<GenreFilter>("Genre", genres.map { GenreFilter(it.first, it.second) })

    override fun getFilterList(): FilterList = FilterList(GenreGroup(GENRES))

    // Every home list the site actually fills, deduped. 28 Dec 2026
    // only "thrive" had titles; terpopuler/terbaru were empty.
    private fun homeMangas(props: JSONObject): List<SManga> =
        (parseList(props.optJSONArray("thrive")) +
            parseList(props.optJSONArray("terbaru")) +
            parseList(props.optJSONArray("terpopuler"))).distinctBy { it.url }

    // Home lists are long (terbaru 88, terpopuler 50 live) but the
    // site has no listing route beyond them; page locally so
    // Terbaru/Populer keep scrolling instead of stopping (mentok).
    private fun paginate(mangas: List<SManga>, page: Int): MangasPage {
        val from = (page - 1) * PAGE_SIZE
        if (from >= mangas.size) return MangasPage(emptyList(), false)
        val slice = mangas.subList(from, minOf(from + PAGE_SIZE, mangas.size))
        return MangasPage(slice, from + PAGE_SIZE < mangas.size)
    }

    override suspend fun getPopularManga(page: Int): MangasPage {
        val props = nextData("$baseUrl/")
        val popular = parseList(props.optJSONArray("terpopuler"))
        // Site popular list was empty 28 Dec 2026; Jelajahi/Populer
        // must still show the titles the home page does have.
        val mangas = popular.ifEmpty { homeMangas(props) }
        if (mangas.isEmpty()) throw IOException("Daftar kosong / empty list — $name")
        return paginate(mangas, page)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val props = nextData("$baseUrl/")
        val mangas = (parseList(props.optJSONArray("terbaru")) +
            parseList(props.optJSONArray("thrive"))).distinctBy { it.url }
            .ifEmpty { homeMangas(props) }
        if (mangas.isEmpty()) throw IOException("Daftar terbaru kosong / empty latest list — $name")
        return paginate(mangas, page)
    }

    // Genre route 404s on the site. Fallback: home titles whose
    // detail tags match, plus rec[] recommendations carrying the tag.
    private suspend fun genreFallback(genreName: String): List<SManga> {
        val home = homeMangas(nextData("$baseUrl/"))
        val wanted = genreName.lowercase(Locale.ROOT)
        return coroutineScope {
            home.map { manga ->
                async {
                    runCatching {
                        val props = nextData(baseUrl + manga.url)
                        val tags = joinArray(props.optJSONArray("tags"))
                        val found = mutableListOf<SManga>()
                        if (tags.orEmpty().split(",").any {
                                it.trim().lowercase(Locale.ROOT) == wanted
                            }
                        ) {
                            manga.genre = tags
                            found += manga
                        }
                        found += parseList(props.optJSONArray("rec")).filter { rec ->
                            rec.genre.orEmpty().split(",").any {
                                it.trim().lowercase(Locale.ROOT) == wanted
                            }
                        }
                        found
                    }.getOrDefault(emptyList())
                }
            }.flatMap { it.await() }.distinctBy { it.url }
        }
    }

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val included = mutableListOf<Pair<String, String>>()
        val excluded = mutableSetOf<String>()
        filters.forEach { filter ->
            if (filter is GenreGroup) {
                filter.state.forEach { g ->
                    when (g.state) {
                        Filter.TriState.STATE_INCLUDE -> included += g.slug to g.name
                        Filter.TriState.STATE_EXCLUDE -> excluded += g.name.lowercase(Locale.ROOT)
                    }
                }
            }
        }
        val genre = included.firstOrNull()?.first.orEmpty()
        val genreName = included.firstOrNull()?.second.orEmpty()
        val extraGenres = included.drop(1).map { it.first }
        // Genre route is alive and paginated: data=100/page with
        // count + maxPage (romance: 3625 titles, 37 pages live).
        if (genre.isNotBlank()) {
            val fromSite = runCatching {
                val props = nextData("$baseUrl/genre/$genre?page=$page")
                val data = parseList(props.optJSONArray("data"))
                val maxPage = props.optInt("maxPage", page)
                if (data.isEmpty()) null else MangasPage(data, page < maxPage)
            }.getOrNull()
            val pool = fromSite?.mangas ?: if (page > 1) {
                return MangasPage(emptyList(), false)
            } else {
                genreFallback(genreName)
            }
            val filtered = pool.filter { manga ->
                val genres = manga.genre.orEmpty().split(",")
                    .map { it.trim().lowercase(Locale.ROOT).replace(' ', '-') }
                (extraGenres.isEmpty() || genres.containsAll(extraGenres)) &&
                    genres.none { it.replace('-', ' ') in excluded } &&
                    (query.isBlank() || manga.title.contains(query.trim(), true))
            }
            return MangasPage(
                filtered,
                filtered.isNotEmpty() && (fromSite?.hasNextPage ?: false),
            )
        }
        if (query.isBlank()) return getLatestUpdates(page)
        // Site search API (res capped at 100, no server paging);
        // page the result locally. Falls back to the search page
        // payload, then to local home-title matching.
        val url = "$baseUrl/api/search".toHttpUrl().newBuilder()
            .addQueryParameter("q", query).build().toString()
        val fromSite = runCatching {
            parseList(fetchJson(url).optJSONArray("res"))
        }.getOrDefault(emptyList()).ifEmpty {
            runCatching {
                val pageUrl = "$baseUrl/search".toHttpUrl().newBuilder()
                    .addQueryParameter("q", query).build().toString()
                parseList(nextData(pageUrl).optJSONArray("res"))
            }.getOrDefault(emptyList())
        }
        val mangas = fromSite.ifEmpty {
            homeMangas(nextData("$baseUrl/")).filter {
                it.title.contains(query, ignoreCase = true)
            }
        }.filter { manga ->
            excluded.isEmpty() ||
                manga.genre.orEmpty().split(",").none { it.trim().lowercase(Locale.ROOT) in excluded }
        }
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Tidak ada hasil / no results — $name")
        }
        return paginate(mangas, page)
    }

    // __NEXT_DATA__ covers point at uploads.mangadex.org, which serves an
    // HTML block page to browser-like UAs (blank covers in the app).
    // cdn.thrive.moe mirrors the same /covers/<id>/<file> path and serves
    // resized variants as <file>.256.jpg / <file>.512.jpg to any UA.
    private fun coverUrl(raw: String?, suffix: String = ".256.jpg"): String? {
        val url = raw?.trim().orEmpty()
        if (url.isBlank()) return null
        val cdn = url.replace("https://uploads.mangadex.org/", "https://cdn.thrive.moe/")
            .replace("http://uploads.mangadex.org/", "https://cdn.thrive.moe/")
        if (!cdn.contains("cdn.thrive.moe/covers/")) return cdn
        val sized = Regex("""\.(256|512)\.jpg$""")
        return if (sized.containsMatchIn(cdn)) {
            cdn.replace(sized, suffix)
        } else {
            cdn + suffix
        }
    }

    private fun parseList(array: JSONArray?): List<SManga> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            val id = item.optText("id").orEmpty().ifBlank { item.optText("manga_id").orEmpty() }
            val title = item.optText("title").orEmpty()
            if (id.isBlank() || title.isBlank()) return@mapNotNull null
            SManga.create().also { created ->
                created.url = "/title/$id"
                created.title = title
                created.thumbnail_url = coverUrl(item.optText("cover").orEmpty())
                val tags = item.optJSONArray("tags")
                if (tags != null) {
                    created.genre = (0 until tags.length()).mapNotNull { j ->
                        tags.optText(j).orEmpty().ifBlank { null }
                    }.joinToString().ifBlank { null }
                }
            }
        }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        // /api/manga/{uuid} is fresher than the cached title page
        // (chapter 13 vs 12 live); same shape, chapters ascending.
        val mangaId = manga.url.substringAfterLast("/")
        val props = runCatching { fetchJson("$baseUrl/api/manga/$mangaId") }
            .getOrNull()
            ?.takeIf { it.optText("title").orEmpty().isNotBlank() }
            ?: nextData(baseUrl + manga.url)
        if (props.optText("title").orEmpty().isBlank()) {
            throw IOException("Detail tidak ditemukan / series not found — ${manga.url}")
        }
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = props.optText("title").orEmpty().ifBlank { manga.title }
                created.thumbnail_url = coverUrl(props.optText("image").orEmpty(), ".512.jpg")
                    ?: manga.thumbnail_url
                created.author = joinArray(props.optJSONArray("author"))
                created.artist = joinArray(props.optJSONArray("artist"))
                created.description = listOfNotNull(
                    props.optText("desc_ID").orEmpty().ifBlank { null },
                    props.optText("alt_title").orEmpty().ifBlank { null }
                        ?.let { "Judul alternatif: $it" },
                ).joinToString("\n\n").ifBlank { null }
                created.genre = listOfNotNull(
                    joinArray(props.optJSONArray("tags")),
                    props.optText("demographic").orEmpty().ifBlank { null }
                        ?.replaceFirstChar { it.uppercase() },
                ).joinToString().ifBlank { null }
                created.status = parseStatus(props.optText("status").orEmpty())
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val array = props.optJSONArray("chapterlist") ?: JSONArray()
            (0 until array.length()).mapNotNull { i ->
                val ch = array.optJSONObject(i) ?: return@mapNotNull null
                val chapterId = ch.optText("chapter_id").orEmpty()
                if (chapterId.isBlank()) return@mapNotNull null
                val number = ch.optText("chapter_number").orEmpty()
                SChapter.create().also { created ->
                    created.url = "/read/$chapterId"
                    created.name = listOf(
                        "Chapter ${number.ifBlank { "?" }}",
                        ch.optText("chapter_title").orEmpty(),
                    ).filter { it.isNotBlank() }.joinToString(" - ")
                    created.chapter_number = number.toFloatOrNull() ?: -1f
                    created.date_upload = parseIsoDate(ch.optText("created_at").orEmpty())
                    created.scanlator = ch.optText("scanlator").orEmpty().ifBlank { null }
                }
            }.distinctBy { it.url }
                .sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter ditemukan / no chapters — ${manga.url}")
        }
        return SMangaUpdate(details, chapterList)
    }

    private fun joinArray(array: JSONArray?): String? {
        if (array == null) return null
        return (0 until array.length()).mapNotNull { i ->
            array.optText(i).orEmpty().ifBlank { null }
        }.joinToString().ifBlank { null }
    }

    private fun parseStatus(text: String): Int = when {
        text.contains("ongoing", true) -> SManga.ONGOING
        text.contains("complete", true) -> SManga.COMPLETED
        text.contains("hiatus", true) -> SManga.ON_HIATUS
        text.contains("cancel", true) -> SManga.CANCELLED
        else -> SManga.UNKNOWN
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val props = nextData(baseUrl + chapter.url)
        val prefix = props.optText("prefix").orEmpty()
        val images = props.optJSONArray("image") ?: JSONArray()
        val urls = (0 until images.length()).mapNotNull { i ->
            val file = images.optText(i).orEmpty()
            when {
                file.isBlank() -> null
                file.startsWith("http") -> file
                prefix.isNotBlank() -> "https://cdn.thrive.moe/data/$prefix/$file"
                else -> null
            }
        }
        if (urls.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        return urls.mapIndexed { index, imageUrl -> Page(index, getChapterUrl(chapter), imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchJson(url: String): JSONObject {
        val body = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        return try {
            JSONObject(body)
        } catch (e: Exception) {
            throw IOException("Data bukan JSON / non-JSON data — $url", e)
        }
    }

    private suspend fun nextData(url: String): JSONObject {
        val doc = fetchDocument(url)
        val script = doc.selectFirst("script#__NEXT_DATA__")?.data()
            ?: throw IOException("Data halaman tidak ditemukan / no __NEXT_DATA__ — $url")
        return try {
            JSONObject(script).optJSONObject("props")?.optJSONObject("pageProps") ?: JSONObject()
        } catch (e: Exception) {
            throw IOException("Data halaman bukan JSON / non-JSON page data — $url", e)
        }
    }

    private suspend fun fetchDocument(url: String) = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
        Jsoup.parse(body, url)
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    private fun parseIsoDate(text: String): Long {
        if (text.isBlank()) return 0L
        val formats = listOf(
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd",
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
        private const val PAGE_SIZE = 30

        // Genre links shown on the site home page, 27 Dec 2026 (name to slug).
        private val GENRES = listOf(
            "Action" to "action", "Adventure" to "adventure", "Boys Love" to "boys-love",
            "Comedy" to "comedy", "Crime" to "crime", "Drama" to "drama",
            "Fantasy" to "fantasy", "Girls Love" to "girls-love",
            "Historical" to "historical", "Horror" to "horror", "Isekai" to "isekai",
            "Mecha" to "mecha", "Medical" to "medical", "Mystery" to "mystery",
            "Psychological" to "psychological", "Romance" to "romance",
            "Sci-Fi" to "sci-fi", "Slice of Life" to "slice-of-life",
            "Sports" to "sports", "Superhero" to "superhero",
            "Thriller" to "thriller", "Tragedy" to "tragedy",
        )
    }
}
