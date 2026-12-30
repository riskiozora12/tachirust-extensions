package eu.kanade.tachiyomi.multisrc.eggporncomics

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.FormBody
import okhttp3.Headers
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException

/**
 * Eggporncomics (https://eggporncomics.com) dedicated parser,
 * 29 Dec 2026.
 *
 * User screenshot: Latest empty, the generic engine probed
 * WordPress routes (/series/?page=1 -> 404). This is a custom Yii
 * gallery site, verified live via impit_tls + phone proxy:
 *  - Latest: /latest-comics?page=N, 20 cards .grid-item
 *    (.preview a[href^=/comics/], title .name, cover
 *    /images/postImg/<id>/thumb300_<n>.webp).
 *  - The site has no popular listing (menu only has Latest;
 *    /popular-comics is 404, sort params are ignored), so Popular
 *    reuses /latest-comics.
 *  - Search: POST /search?page=N with form field
 *    SearchForm[query] (search "lucy" + page 2 verified).
 *  - Detail: h1 "<title> - <tag> porn comics", tags
 *    a[href*=/comics-tag/], meta description, and the whole
 *    gallery as thumbs a[href*='per-page=1'] img (110 thumbs on
 *    one detail page, no thumb pagination).
 *  - One gallery = one chapter; reader full image is the thumb
 *    path without the thumb300_ prefix
 *    (/images/postImg/<id>/<n>.webp, HTTP 200 verified).
 * No desktop UA override: the app/WebView mobile UA stays.
 * versionId = 2, host-locked, own icon.
 */
open class EggporncomicsSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Eggporncomics"
    override val baseUrl = "https://eggporncomics.com"
    override val lang = "en"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    override suspend fun getPopularManga(page: Int): MangasPage =
        parseListing(fetchDocument("$baseUrl/latest-comics?page=$page"), page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        parseListing(fetchDocument("$baseUrl/latest-comics?page=$page"), page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val genre = selectedGenre(filters)
        if (query.isBlank() && genre != null) {
            // Gelombang 2: kategori asli situs /category/<id>/<slug>.
            return parseListing(
                fetchDocument("$baseUrl/category/$genre?page=$page"),
                page,
            )
        }
        val term = query.trim()
        if (term.isBlank()) return getLatestUpdates(page)
        val url = "$baseUrl/search?page=$page"
        val body = FormBody.Builder()
            .add("SearchForm[query]", term)
            .build()
        return parseListing(fetchDocument(url, body), page, emptyIsError = false)
    }

    // MED-6: genre filter (search-term backed where the site has no
    // genre API; the term is combined with the query, never replaces it).
    private class GenreFilter : eu.kanade.tachiyomi.source.model.Filter.Select<String>(
        "Category",
        arrayOf("All", "7/3d-comics", "1/anime-comics", "2/cartoon",
            "6/dickgirls-shemale", "19/doujinshi", "4/furry",
            "3/games-comics", "10/hentai-manga", "14/interracial",
            "11/milf", "15/mindcontrol", "12/western",
            "8/yaoi-and-gay", "9/yuri-and-lesbian", "5/family-therapy", "16/porn-comix", "17/jab-comix", "18/8muses"),
    ) {
        val value: String? get() = values.getOrNull(state)?.takeIf { it != "All" }
    }

    override fun getFilterList(): FilterList = FilterList(GenreFilter())

    private fun selectedGenre(filters: FilterList): String? =
        filters.filterIsInstance<GenreFilter>().firstOrNull()?.value

    private fun parseListing(
        document: Document,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val mangas = document.select(".grid-item").mapNotNull { card ->
            val link = card.selectFirst(".preview a[href^=/comics/]")
                ?: return@mapNotNull null
            val path = link.attr("abs:href").removePrefix(baseUrl)
                .substringBefore('?')
            if (!COMIC_PATH_REGEX.matches(path)) return@mapNotNull null
            val title = link.selectFirst(".name")?.text()?.trim()
                ?.ifEmpty { null }
                ?: link.selectFirst("img")?.attr("alt")?.trim()
                    ?.ifEmpty { null }
                ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = path
                manga.thumbnail_url = link.selectFirst("img")
                    ?.attr("abs:src")?.ifEmpty { null }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException(
                "Tidak ada judul ditemukan / no titles — " +
                    document.location(),
            )
        }
        // MED-1: exact page parameter, not substring (page=2 in page=20).
        val hasNext = document.select("a[href]").any { a ->
            Regex("[?&]page=(\\d+)").find(a.attr("href"))
                ?.groupValues?.get(1)?.toIntOrNull() == page + 1
        }
        return MangasPage(mangas, mangas.isNotEmpty() && hasNext)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val document = fetchDocument(baseUrl + manga.url)
        val thumbs = galleryThumbs(document)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = document.selectFirst("h1")?.text()?.trim()
                    ?.replace(TITLE_SUFFIX_REGEX, "")?.trim()
                    ?.ifEmpty { null } ?: manga.title
                created.thumbnail_url = thumbs.firstOrNull()
                    ?: manga.thumbnail_url
                created.status = SManga.COMPLETED
                val genres = document.select("a[href*=/comics-tag/]")
                    .map { it.text().trim() }
                    .filter { it.isNotEmpty() }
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
            if (thumbs.isEmpty()) {
                throw IOException(
                    "Tidak ada bab ditemukan / no chapters — " +
                        baseUrl + manga.url,
                )
            }
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url
                    chapter.name = "Gallery (${thumbs.size} pages)"
                    chapter.chapter_number = 1f
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val document = fetchDocument(url)
        val images = galleryThumbs(document)
            .map { it.replace("/thumb300_", "/") }
            .distinct()
            // LOW-4: numeric page order, not DOM/lexicographic.
            .sortedBy { url ->
                Regex("(\\d+)\\.[a-z]+$").find(url.substringBefore('?'))
                    ?.groupValues?.get(1)?.toIntOrNull() ?: Int.MAX_VALUE
            }
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — $url",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, url, imageUrl)
        }
    }

    private fun galleryThumbs(document: Document): List<String> =
        document.select("a[href*='per-page=1'] img")
            .map { it.attr("abs:src") }
            .filter { it.contains("/images/postImg/") }
            .distinct()

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocument(
        url: String,
        body: FormBody? = null,
    ): Document = try {
        val request = if (body == null) {
            GET(url, headers)
        } else {
            POST(url, headers, body)
        }
        val html = client.newCall(request).awaitSuccessRetry()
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
        private val COMIC_PATH_REGEX = """/comics/\d+/[^/?]+""".toRegex()
        private val TITLE_SUFFIX_REGEX =
            """\s+-\s+.*\sporn comics$""".toRegex()
    }
}
