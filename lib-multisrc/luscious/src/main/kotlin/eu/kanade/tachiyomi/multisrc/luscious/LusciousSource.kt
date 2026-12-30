package eu.kanade.tachiyomi.multisrc.luscious

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry

import eu.kanade.tachiyomi.network.GET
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

/**
 * Luscious (https://www.luscious.net) dedicated parser, 28 Dec 2026.
 *
 * The all-languages batch pointed every Luscious module at the generic
 * engine, which looks for chapter anchors on the detail page. A
 * Luscious album has none -- the album IS the chapter, its pictures
 * are the pages -- so detail showed "0 bab / Tidak ada bab yang
 * ditemukan" (user screenshot 28 Dec 2026, Christmas Special).
 *
 * Verified live the same day via impit + phone proxy (VM egress is
 * refused by the site):
 *  - Cards: a[class*=albumCardOuterLink] title attr + cover img,
 *    href /albums/<slug>_<id>/.
 *  - Popular: /albums/list/display/date_trending/album_type/manga/
 *    with /page/N/ pagination (30 cards/page).
 *  - Latest: /languages/<slug>/albums/album_type/manga/ when the
 *    module has a site language (english-language_1, spanish_3,
 *    japanese_2, italian_4, german_5, french_6, chinese_8,
 *    korean_9, portuguese_100, other_99), else the global list.
 *  - Search: /albums/list/?search_query=<q>, /page/N/ before query.
 *  - Detail: og:title/og:image, /genres/ + /languages/ links,
 *    "N pictures" count. The meta description is site boilerplate,
 *    so it is not shown as the synopsis.
 *  - Reader: main picture grid a[class*=page_slab-module__cardLink]
 *    (50/page, comments also link /pictures/album/ and must not be
 *    counted), detail pagination ?page=N. Thumbs are .315x0.jpg /
 *    .320x0.avif; .640x0. is the largest variant the CDN serves
 *    (960x0 and the bare original both 404, og:image uses 640x0).
 * One album = one chapter. versionId = 2, host-locked, own icon.
 */
abstract class LusciousSource(
    override val lang: String,
    private val languageSlug: String?,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "Luscious"
    override val baseUrl = "https://www.luscious.net"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        // Tanpa UA override: UA app = WebView (gelombang 3).
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    // Gelombang 3 genre/kategori asli situs (riset3).
    private class CategoryFilter :
        eu.kanade.tachiyomi.source.model.Filter.Select<String>(
            "Genre",
            arrayOf(
            "All", "3D Art", "AI Art", "Artist Collection",
            "BDSM", "Bestiality Hentai", "Cosplay", "Cross-Dressing",
            "Defloration / First Time", "Ebony Girls", "Extreme Gore", "Extreme Scat",
            "Fantasy / Monster Girls", "Fetish", "Furries", "Futanari",
            "Group Sex", "Harem", "Humor", "Incest",
            "Interracial", "Kemonomimi / Animal Ears", "Latina Girls", "Lolicon",
            "Mature", "Members: Original Art", "Military", "Mind Control",
            "Monsters & Tentacles", "NC / Reluctance", "Netorare / Cheating", "No Genre Given",
            "Other Ethnicity Girls", "Private to Luscious", "Public Sex", "Romance",
            "SFW", "School / College", "Sex Workers", "Shotacon",
            "Softcore / Ecchi", "Superheroes", "TV / Movies", "Tankōbon",
            "Tits/Ass", "Video Games", "Vintage", "Western",
            "Workplace Sex",
        ),
        ) {
        val value: String?
            get() = listOf<String?>(
                null, "25", "63", "19",
                "27", "5", "22", "30",
                "59", "32", "60", "61",
                "10", "2", "8", "31",
                "36", "56", "41", "24",
                "28", "39", "33", "3",
                "13", "18", "48", "34",
                "38", "37", "40", "1",
                "57", "55", "43", "42",
                "23", "35", "47", "4",
                "9", "17", "51", "6",
                "62", "15", "58", "11",
                "50",
            )
                .getOrNull(state)
    }
    override fun getFilterList(): FilterList = FilterList(CategoryFilter())


    override suspend fun getPopularManga(page: Int): MangasPage =
        listPage("/albums/list/display/date_trending/album_type/manga/", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        if (languageSlug != null) {
            listPage("/languages/$languageSlug/albums/album_type/manga/", page)
        } else {
            listPage("/albums/list/album_type/manga/", page)
        }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val genre = filters.filterIsInstance<CategoryFilter>()
            .firstOrNull()?.value
        if (genre != null) {
            if (query.isNotBlank()) {
                throw IOException(
                    "Kosongkan pencarian untuk memakai filter genre",
                )
            }
            return listPage(
                "/albums/list/display/date_trending/" +
                    "album_type/manga/genres/+$genre/",
                page,
            )
        }
        val path = if (page > 1) "/albums/list/page/$page/" else "/albums/list/"
        val doc = fetchDocument(
            baseUrl + path + "?search_query=" +
                URLEncoder.encode(query.trim(), "UTF-8"),
        )
        val mangas = parseCards(doc)
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Tidak ada hasil / no results — $name: $query")
        }
        return MangasPage(mangas, hasNextPage(doc, page, mangas))
    }

    private suspend fun listPage(path: String, page: Int): MangasPage {
        val url = baseUrl + if (page > 1) path + "page/$page/" else path
        val doc = fetchDocument(url)
        val mangas = parseCards(doc)
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Daftar kosong / empty list — $name: $url")
        }
        return MangasPage(mangas, hasNextPage(doc, page, mangas))
    }

    // Language lists serve 29 cards, not PAGE_SIZE (30): a size-only
    // check stopped Terbaru on page 1 even though the site links
    // page/2/ (verified live 29 Dec 2026, de module). Trust the
    // site's own next-page link, keep the full-page fallback.
    private fun hasNextPage(
        doc: Document,
        page: Int,
        mangas: List<SManga>,
    ): Boolean = mangas.isNotEmpty() && (
        doc.select("a[href*=\"page/${page + 1}/\"]").isNotEmpty() ||
            doc.select("a[href*=\"page=${page + 1}\"]").isNotEmpty() ||
            mangas.size >= PAGE_SIZE
        )

    private fun parseCards(doc: Document): List<SManga> =
        doc.select("a[class*=albumCardOuterLink][href*=/albums/]")
            .mapNotNull { link ->
                val href = link.attr("href")
                if (!ALBUM_REGEX.containsMatchIn(href)) return@mapNotNull null
                val title = link.attr("title").trim()
                    .ifBlank { link.selectFirst("img")?.attr("alt")?.trim().orEmpty() }
                if (title.isBlank()) return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = normalizeUrl(href)
                    manga.thumbnail_url = link.selectFirst("img")
                        ?.attr("src")?.takeIf { it.startsWith("http") }
                }
            }.distinctBy { it.url }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val pictureCount = PICTURE_COUNT_REGEX.find(doc.text())
            ?.groupValues?.get(1)?.toIntOrNull()
        val details = if (fetchDetails) {
            val title = doc.selectFirst("meta[property=og:title]")
                ?.attr("content")?.substringBefore(" - Parody:")
                ?.substringBefore(" - Hentai")?.trim()?.ifBlank { null }
                ?: manga.title
            val genres = doc.select("a[href^=/genres/], a[href^=/languages/]")
                .map { it.text().trim() }
                .filter { it.isNotBlank() && it.length <= 40 }
                .distinct()
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc
                    .selectFirst("meta[property=og:image]")?.attr("content")
                    ?.takeIf { it.startsWith("http") }?.let { upgradeImage(it) }
                    ?: manga.thumbnail_url
                created.genre = genres.joinToString()
                    .takeIf { it.isNotBlank() }
                created.description = pictureCount?.let { "$it pictures" }
                created.status = SManga.UNKNOWN
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            // The album itself is the single chapter; only offer it
            // when the picture grid really has pictures.
            if (pictureLinks(doc).isEmpty()) {
                emptyList()
            } else {
                listOf(
                    SChapter.create().also { chapter ->
                        chapter.url = manga.url
                        chapter.name = if (pictureCount != null) {
                            "Album ($pictureCount pictures)"
                        } else {
                            "Album"
                        }
                        chapter.chapter_number = 1f
                        chapter.date_upload = 0L
                    },
                )
            }
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val images = linkedMapOf<String, String>()
        var page = 1
        while (page <= MAX_ALBUM_PAGES) {
            val url = baseUrl + chapter.url +
                if (page > 1) "?page=$page" else ""
            val doc = fetchDocument(url)
            val before = images.size
            pictureLinks(doc).forEach { (pictureId, thumb) ->
                images.putIfAbsent(pictureId, upgradeImage(thumb))
            }
            if (images.size == before) break
            val hasNext = doc.select("a[href*=?page=${page + 1}]").isNotEmpty()
            if (!hasNext) break
            page++
        }
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — ${chapter.url}",
            )
        }
        return images.values.mapIndexed { index, imageUrl ->
            Page(index, baseUrl + chapter.url, imageUrl)
        }
    }

    /** Main-grid picture links only: picture id -> thumbnail URL. */
    private fun pictureLinks(doc: Document): List<Pair<String, String>> {
        val anchors = doc.select(
            "a[class*=page_slab-module__cardLink][href*=/pictures/album/]",
        ).ifEmpty { doc.select("a[href*=/pictures/album/]") }
        return anchors.mapNotNull { anchor ->
            val href = anchor.attr("href")
            val pictureId = PICTURE_ID_REGEX.find(href)?.groupValues?.get(1)
                ?: return@mapNotNull null
            val thumb = anchor.selectFirst("img")?.attr("src")
                ?.takeIf { it.startsWith("http") } ?: return@mapNotNull null
            pictureId to thumb
        }.distinctBy { it.first }
    }

    private fun upgradeImage(url: String): String =
        THUMB_REGEX.replace(url, ".640x0.$1")

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl).substringBefore("?")
        return if (path.startsWith("/")) path else "/$path"
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        if (body.contains("<title>Just a moment", true)) {
            throw IOException(
                "Cloudflare challenge — buka situs di WebView dulu / " +
                    "open the site in WebView first: $url",
            )
        }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private const val PAGE_SIZE = 30
        private const val MAX_ALBUM_PAGES = 100
        private val ALBUM_REGEX = Regex("""/albums/[^/]+_\d+/?$""")
        private val PICTURE_ID_REGEX = Regex("""/pictures/album/[^/]+/id/(\d+)""")
        private val PICTURE_COUNT_REGEX = Regex("""(\d+)\s+pictures""")
        private val THUMB_REGEX =
            Regex("""\.\d+x\d+\.(avif|jpg|jpeg|png|webp|gif)""")
    }
}
