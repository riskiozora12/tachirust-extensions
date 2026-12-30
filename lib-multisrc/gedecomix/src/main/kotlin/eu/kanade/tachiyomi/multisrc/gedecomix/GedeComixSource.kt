package eu.kanade.tachiyomi.multisrc.gedecomix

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
import okhttp3.Headers
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLEncoder
import java.time.Instant

/**
 * GEDE Comix (https://gedecomix.com) dedicated parser, 29 Dec 2026.
 *
 * User screenshot: Latest empty, the generic engine probed
 * /series/?page=1 -> 404. The site is Madara (wp-manga) with a
 * custom "mc-" template, verified live via impit_tls + phone proxy:
 *  - Popular: /porn-comics/?m_orderby=views, Latest:
 *    /porn-comics/?m_orderby=latest (page N:
 *    /porn-comics/page/N/?m_orderby=...), 24 cards
 *    article.mc-card (.mc-card__title a, img.mc-card__img,
 *    data-comic=/porncomic/<slug>/), pager a.mc-pager__step--next.
 *  - Search: /?s=<q>&post_type=wp-manga (page N:
 *    /page/N/?s=<q>&post_type=wp-manga), same cards
 *    (search "maid": 18 cards + next page).
 *  - Detail: h1.mc-hero__title, img.mc-hero__img,
 *    .mc-tag--status, terms dl.mc-terms (Genre(s)/Artist(s)/Tags),
 *    chapters .mc-chapter-list .mc-chapter a.mc-chapter__link
 *    (.mc-chapter__name, time[datetime]) filtered to the series
 *    slug so related-comic cards cannot leak in.
 *  - Reader: img.mc-rpage__img (132 pages on the verified
 *    chapter, page image HTTP 200 WebP).
 * Cloudflare "Just a moment" is an honest WebView error, never
 * automated. No desktop UA override: the app/WebView mobile UA
 * stays so the clearance cookie remains valid.
 * versionId = 2, host-locked, own icon.
 */
open class GedeComixSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "GEDE Comix"
    override val baseUrl = "https://gedecomix.com"
    override val lang = "en"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    override suspend fun getPopularManga(page: Int): MangasPage =
        parseListing(fetchDocument(listingUrl(page, "views")), page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        parseListing(fetchDocument(listingUrl(page, "latest")), page)

    override fun getFilterList(): FilterList = FilterList(
        SortFilter(), Filter.Separator(), GenreFilter(), TypeFilter(), StatusFilter(),
    )

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        // Genre filter (30 Dec 2026, waveC audit): the site's own
        // genre select (14 values on the homepage) submits
        // /?s=<q>&post_type=wp-manga&genre[]=<slug>; verified live
        // via impit_tls + phone proxy (genre 3d vs anime differ,
        // query+genre and /page/2/ genre paging both work).
        // Consumed with a blank query AND with a text query.
        // Checklist multi (31 Dec 2026, Steel live proof): the site
        // form sends genre[]/type[]/status[] repeated; genre is OR
        // (anime=2, manga=11, both=13 union). Sort m_orderby proven
        // on the same route (views reorders the same set).
        val genres = filters.filterIsInstance<GenreFilter>()
            .firstOrNull()?.values.orEmpty()
        val types = filters.filterIsInstance<TypeFilter>()
            .firstOrNull()?.values.orEmpty()
        val statuses = filters.filterIsInstance<StatusFilter>()
            .firstOrNull()?.values.orEmpty()
        val sort = filters.filterIsInstance<SortFilter>()
            .firstOrNull()?.value
        if (query.isBlank() && genres.isEmpty() && types.isEmpty() &&
            statuses.isEmpty() && sort == null
        ) {
            return getLatestUpdates(page)
        }
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        fun params(name: String, values: List<String>): String =
            values.joinToString("") {
                "&$name%5B%5D=" + URLEncoder.encode(it, "UTF-8")
            }
        val extra = params("genre", genres) + params("type", types) +
            params("status", statuses) +
            (sort?.let { "&m_orderby=$it" } ?: "")
        val url = if (page <= 1) {
            "$baseUrl/?s=$encoded&post_type=wp-manga$extra"
        } else {
            "$baseUrl/page/$page/?s=$encoded&post_type=wp-manga$extra"
        }
        return parseListing(fetchDocument(url), page)
    }

private class Check(name: String) : Filter.CheckBox(name)

    private abstract class CheckGroup(
        label: String,
        options: List<Pair<String, String>>,
    ) : Filter.Group<Check>(label, options.map { Check(it.first) }) {
        private val pairs = options
        val values: List<String>
            get() = state.mapIndexedNotNull { index, check ->
                if (check.state) pairs[index].second else null
            }
    }

    private class GenreFilter : CheckGroup("Genre (OR)", GENRES)
    private class TypeFilter : CheckGroup(
        "Type",
        listOf("Manga" to "manga", "Novel" to "text", "Video" to "video"),
    )
    private class StatusFilter : CheckGroup(
        "Status",
        listOf("Ongoing" to "on-going", "Completed" to "end"),
    )
    private class SortFilter : Filter.Select<String>(
        "Sort",
        arrayOf("Default", "Newest", "Latest", "Trending", "Views", "Rating", "A-Z"),
        0,
    ) {
        val value: String? get() = arrayOf(
            null, "new-manga", "latest", "trending", "views", "rating", "alphabet",
        )[state]
    }

    private fun listingUrl(page: Int, orderBy: String): String =
        if (page <= 1) {
            "$baseUrl/porn-comics/?m_orderby=$orderBy"
        } else {
            "$baseUrl/porn-comics/page/$page/?m_orderby=$orderBy"
        }

    private fun parseListing(document: Document, page: Int): MangasPage {
        val mangas = document.select("article.mc-card").mapNotNull { card ->
            val link = card.selectFirst(".mc-card__title a[href]")
                ?: return@mapNotNull null
            val path = link.attr("abs:href").removePrefix(baseUrl)
                .substringBefore('?')
            if (!COMIC_PATH_REGEX.matches(path)) return@mapNotNull null
            val title = link.text().trim().ifEmpty { null }
                ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = path
                manga.thumbnail_url = card.selectFirst("img.mc-card__img")
                    ?.attr("abs:src")?.ifEmpty { null }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1) {
            throw IOException(
                "Tidak ada judul ditemukan / no titles — " +
                    document.location(),
            )
        }
        val hasNext = document
            .selectFirst("a.mc-pager__step--next[href]") != null
        return MangasPage(mangas, hasNext)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val document = fetchDocument(baseUrl + manga.url)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = document.selectFirst("h1.mc-hero__title")
                    ?.text()?.trim()?.ifEmpty { null } ?: manga.title
                created.thumbnail_url = document
                    .selectFirst("img.mc-hero__img")
                    ?.attr("abs:src")?.ifEmpty { null }
                    ?: manga.thumbnail_url
                created.status = when (
                    document.selectFirst(".mc-tag--status")
                        ?.text()?.trim()?.lowercase()
                ) {
                    "completed" -> SManga.COMPLETED
                    "ongoing" -> SManga.ONGOING
                    else -> SManga.UNKNOWN
                }
                created.artist = termValues(document, "Artist(s)")
                    .joinToString().ifEmpty { null }
                created.author = termValues(document, "Author(s)")
                    .joinToString().ifEmpty { null }
                val genres = termValues(document, "Genre(s)") +
                    termValues(document, "Tags")
                created.genre = genres.distinct().joinToString()
                    .ifEmpty { null }
                created.description = document
                    .selectFirst("meta[name=description]")
                    ?.attr("content")?.trim()?.ifEmpty { null }
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val ownPrefix = manga.url.trimEnd('/') + "/"
            val parsed = document
                .select(".mc-chapter-list .mc-chapter")
                .mapNotNull { item ->
                    val link = item.selectFirst("a.mc-chapter__link[href]")
                        ?: return@mapNotNull null
                    val path = link.attr("abs:href").removePrefix(baseUrl)
                        .substringBefore('?')
                    if (!path.startsWith(ownPrefix) || path == ownPrefix) {
                        return@mapNotNull null
                    }
                    val chapterName = item.selectFirst(".mc-chapter__name")
                        ?.text()?.trim()?.ifEmpty { null }
                        ?: link.text().trim().ifEmpty { null }
                        ?: return@mapNotNull null
                    SChapter.create().also { chapter ->
                        chapter.url = path
                        chapter.name = chapterName
                        chapter.chapter_number = CHAPTER_NUMBER_REGEX
                            .find(chapterName)?.groupValues?.get(1)
                            ?.toFloatOrNull() ?: -1f
                        chapter.date_upload = item
                            .selectFirst("time[datetime]")
                            ?.attr("datetime")?.let { raw ->
                                runCatching {
                                    Instant.parse(raw).toEpochMilli()
                                }.getOrNull()
                            } ?: 0L
                    }
                }.distinctBy { it.url }
            if (parsed.isEmpty()) {
                throw IOException(
                    "Tidak ada bab ditemukan / no chapters — " +
                        baseUrl + manga.url,
                )
            }
            parsed
        } else {
            chapters
        }
        // Gelombang 2: urutan chapter terbaru-dulu dipastikan,
        // tidak ikut urutan API/situs yang bisa ascending.
        return SMangaUpdate(
            details,
            chapterList.sortedWith(
                compareByDescending<SChapter> { it.chapter_number }
                    .thenByDescending { it.date_upload },
            ),
        )
    }

    private fun termValues(document: Document, label: String): List<String> =
        document.select(".mc-terms__row").firstOrNull { row ->
            row.selectFirst("dt")?.text()?.trim() == label
        }?.select("dd a")?.map { it.text().trim() }
            ?.filter { it.isNotEmpty() } ?: emptyList()

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val document = fetchDocument(url)
        val images = document.select("img.mc-rpage__img")
            .map { it.attr("abs:src") }
            .filter { it.isNotEmpty() }
            .distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "buka chapter di WebView / open the chapter " +
                    "in WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document = try {
        val html = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        if (html.contains("<title>Just a moment", true)) {
            throw IOException(
                "Situs minta verifikasi / verification required — " +
                    "buka di WebView dulu: $url",
            )
        }
        Jsoup.parse(html, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        // Site genre select values, harvested live 30 Dec 2026.
        private val GENRES = listOf(
            "3D" to "3d",
            "AI Porn" to "ai-porn",
            "Anime" to "anime",
            "Cartoon" to "cartoon",
            "Doujinshi" to "doujinshi",
            "Dragon Ball Porn Comics" to "dragon-ball-porn-comics",
            "Furry" to "furry",
            "Hentai Manga" to "hentai-manga",
            "Indian" to "indian",
            "Interracial" to "interracial",
            "Manga" to "manga",
            "Manhwa" to "manhwa",
            "Porn Comics" to "porn-comics",
            "Western" to "western",
        )
        private val COMIC_PATH_REGEX = """/porncomic/[^/?]+/?""".toRegex()
        private val CHAPTER_NUMBER_REGEX =
            """(?i)chapter\s+(\d+(?:\.\d+)?)""".toRegex()
    }
}
