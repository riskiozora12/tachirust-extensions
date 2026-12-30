package eu.kanade.tachiyomi.multisrc.ahrigallery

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

/**
 * Ahri Gallery (https://ahri-gallery.com) dedicated parser,
 * 28 Dec 2026.
 *
 * User screenshot: Terbaru "no titles parsed", last error HTTP 404
 * on the generic series-archive probe. The engine probes Madara /
 * MangaThemesia / WordPress listing URLs, but this is a gallery
 * site (E-Hentai-like), verified live 28 Dec 2026 via
 * scrapling_tls:
 *  - Lists: index.php?route=comic/list&page=N, .gallery-group
 *    cards (100/page, cover //c2.../image/cover/h300/...avif,
 *    title link route=comic/article&comic_id=&c_id= -- c_id is
 *    required, detail without it has no title/reader).
 *  - Popular: sort=fav&order=DESC. Latest: sort=default&order=DESC.
 *  - Search: search_key=<query> (+ category_id from the filter
 *    page route=comic/filter); keyword/search/q params are ignored
 *    by the site, tested live.
 *  - Language per module: the site filters by the lang_filter
 *    cookie (Japanese/English/Portuguese/...), set by its language
 *    menu (lang_filter.js); query params do not work, tested live.
 *    The "all" module sends no cookie.
 *  - Detail: .gallery_title, cover h800, .tag_list namespace rows
 *    (artist:/group:/parody:/female:/...), category button,
 *    Length/Favorite table, Read link route=comic/reader&gk_id=.
 *  - Reader: images are JS-built (read_online_v2.js):
 *    IMAGE_SERVER[image_server_id][n] + IMAGE_FOLDER +
 *    Image_List[i].sort + "." + extension. Parsed from the inline
 *    script; a constructed page URL was verified HTTP 200 live.
 * One gallery = one chapter. The chapter URL is the article URL,
 * so getPageList re-fetches detail -> Read link -> reader and the
 * gk_id token is always fresh.
 * versionId = 2, host-locked, own icon per module.
 */
abstract class AhriGallerySource(
    override val lang: String,
    private val langFilter: String?,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "Ahri Gallery"
    override val baseUrl = "https://ahri-gallery.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")


    private class Check(name: String) :
        eu.kanade.tachiyomi.source.model.Filter.CheckBox(name)

    private abstract class CheckGroup(
        label: String,
        options: List<Pair<String, String>>,
    ) : eu.kanade.tachiyomi.source.model.Filter.Group<Check>(
        label,
        options.map { Check(it.first) },
    ) {
        private val pairs = options
        val values: List<String>
            get() = state.mapIndexedNotNull { index, check ->
                if (check.state) pairs[index].second else null
            }
    }

    private class SelectFilter(
        name: String,
        private val options: List<Pair<String, String>>,
    ) : eu.kanade.tachiyomi.source.model.Filter.Select<String>(
        name,
        options.map { it.first }.toTypedArray(),
    ) {
        val value: String get() = options[state].second
    }


    private class CategoryGroup : CheckGroup(
        "Category (gabungan)",
        listOf(
            "Doujinshi" to "4", "Manga" to "6", "Artist CG" to "3",
            "Game CG" to "8", "Western" to "2", "Non-H" to "5",
            "Image Set" to "1", "Misc" to "7",
        ),
    )

    override fun getFilterList(): FilterList = FilterList(
        eu.kanade.tachiyomi.source.model.Filter.Header(
            "Kategori tercentang digabung (OR)",
        ),
        CategoryGroup(),
        SelectFilter(
            "Sort",
            listOf(
                "Default" to "",
                "Favorites" to "sort=fav&order=DESC",
                "Latest" to "sort=default&order=DESC",
            ),
        ),
    )


    override suspend fun getPopularManga(page: Int): MangasPage =
        listPage(page, "sort=fav&order=DESC")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listPage(page, "sort=default&order=DESC")

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        // Checklist 31 Dec 2026: category_id server satu saja
        // (koma = daftar generik), kategori galeri saling
        // lepas, jadi multi = gabungan/OR tiap kategori,
        // label jujur. search_key + sort gabung tiap fetch.
        val categories = filters.filterIsInstance<CategoryGroup>()
            .firstOrNull()?.values.orEmpty()
        val sort = filters.filterIsInstance<SelectFilter>()
            .firstOrNull()?.value.orEmpty()
        if (categories.size > 12) {
            throw IOException(
                "Maksimal 12 kategori sekaligus / max 12 categories",
            )
        }
        val targets = if (categories.isEmpty()) {
            listOf("")
        } else {
            categories
        }
        val mangas = mutableListOf<SManga>()
        var hasNext = false
        for (categoryId in targets) {
            val params = mutableListOf<String>()
            if (query.isNotBlank()) {
                params += "search_key=" +
                    URLEncoder.encode(query.trim(), "UTF-8")
            }
            if (categoryId.isNotBlank()) {
                params += "category_id=$categoryId"
            }
            if (sort.isNotBlank()) params += sort
            val result = listPage(page, params.joinToString("&"))
            mangas += result.mangas
            if (result.hasNextPage) hasNext = true
        }
        val deduped = mangas.distinctBy { it.url }
        return MangasPage(deduped, deduped.isNotEmpty() && hasNext)
    }

    private suspend fun listPage(page: Int, params: String): MangasPage {
        val url = buildString {
            append(baseUrl).append("/index.php?route=comic/list")
            if (params.isNotBlank()) append("&").append(params)
            append("&page=").append(page)
        }
        val doc = fetchDocument(url)
        val mangas = doc.select(".gallery-group").mapNotNull { card ->
            val link = card.selectFirst("h5.title a[href*=comic/article]")
                ?: card.selectFirst("a[href*=comic/article]")
                ?: return@mapNotNull null
            val title = link.attr("title").trim()
                .ifBlank { link.text().trim() }
                .takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(link.attr("href"))
                manga.thumbnail_url = absoluteImage(
                    card.selectFirst("img")?.attr("src"),
                )
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1) {
            throw IOException(
                "Daftar kosong / empty list — $name: $url",
            )
        }
        return MangasPage(mangas, hasNextPage(doc, page))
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
        val doc = fetchDocument(baseUrl + manga.url)
        val title = doc.selectFirst(".gallery_title")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException(
                "Galeri tidak ditemukan / gallery not found — ${manga.url}",
            )
        val length = galleryLength(doc)
        val details = if (fetchDetails) {
            val tags = mutableListOf<String>()
            val authors = mutableListOf<String>()
            for (row in doc.select(".tag_list tr")) {
                val namespace = row.selectFirst("td.tc")?.text()
                    ?.trim()?.removeSuffix(":")?.lowercase()
                val names = row.select(".tag a")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                if (namespace == "artist" || namespace == "group") {
                    authors += names
                }
                tags += names
            }
            val category = doc.selectFirst(".gallery_action .btn-warning")
                ?.text()?.trim()?.takeIf { it.isNotBlank() }
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = absoluteImage(
                    doc.selectFirst(".gallery_card img")?.attr("src"),
                ) ?: manga.thumbnail_url
                created.author = authors.distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.genre = (listOfNotNull(category) + tags)
                    .distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.description = listOfNotNull(
                    doc.selectFirst(".gallery_title2")?.text()?.trim()
                        ?.takeIf { it.isNotBlank() && it != title },
                    length?.let { "Length: $it pages" },
                ).joinToString("\n").takeIf { it.isNotBlank() }
                created.status = SManga.COMPLETED
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url
                    chapter.name = if (length != null) {
                        "Gallery ($length pages)"
                    } else {
                        "Gallery"
                    }
                    chapter.chapter_number = 1f
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val detail = fetchDocument(baseUrl + chapter.url)
        val readHref = detail.selectFirst("a[href*=route=comic/reader]")
            ?.attr("href")?.takeIf { it.isNotBlank() }
            ?: throw IOException(
                "Tombol Read tidak ditemukan / no Read link — " +
                    "buka di WebView / open in WebView: " +
                    "$baseUrl${chapter.url}",
            )
        val reader = fetchDocument(baseUrl + normalizeUrl(readHref))
        val html = reader.html()
        val folder = IMAGE_FOLDER_REGEX.find(html)?.groupValues?.get(1)
        val serverId = SERVER_ID_REGEX.find(html)?.groupValues?.get(1)
        val server = if (serverId != null) {
            // Server URLs are JSON-escaped: "\/\/a3-2...top\/image\/"
            Regex(
                "\"" + Regex.escape(serverId) +
                    "\":\\[\"((?:\\\\?/\\\\?/|https?:\\\\?/\\\\?/)[^\"]+)\"",
            ).find(html)?.groupValues?.get(1)?.replace("\\/", "/")
        } else {
            null
        }
        val items = IMAGE_ITEM_REGEX.findAll(html).toList()
        if (folder.isNullOrBlank() || server.isNullOrBlank() ||
            items.isEmpty()
        ) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka di WebView / open in WebView: " +
                    "$baseUrl${chapter.url}",
            )
        }
        val base = if (server.startsWith("//")) "https:$server" else server
        return items.mapIndexed { index, match ->
            val sort = match.groupValues[1]
            val extension = match.groupValues[2].lowercase()
            Page(index, "", "$base$folder$sort.$extension")
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private fun galleryLength(doc: Document): Int? {
        for (row in doc.select(".gallery_action tr")) {
            val cells = row.select("td")
            if (cells.size >= 2 &&
                cells[0].text().contains("Length", ignoreCase = true)
            ) {
                return cells[1].text().trim().toIntOrNull()
            }
        }
        return null
    }

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.select("a[href*=\"page=\"]").any { link ->
            PAGE_REGEX.find(link.attr("href"))?.groupValues?.get(1)
                ?.toIntOrNull()?.let { it > page } == true
        }

    private fun normalizeUrl(href: String): String {
        var path = href.trim().removePrefix(baseUrl)
        if (path.startsWith("./")) path = path.removePrefix(".")
        return if (path.startsWith("/")) path else "/$path"
    }

    private fun absoluteImage(src: String?): String? {
        val value = src?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return when {
            value.startsWith("//") -> "https:$value"
            value.startsWith("http") -> value
            else -> null
        }
    }

    private suspend fun fetchDocument(url: String): Document = try {
        val requestHeaders = if (langFilter != null) {
            headers.newBuilder()
                .set("Cookie", "lang_filter=$langFilter")
                .build()
        } else {
            headers
        }
        val body = client.newCall(GET(url, requestHeaders))
            .awaitSuccessRetry()
            .use { it.body.string() }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        if (e.message?.contains("HTTP 429") == true) {
            throw IOException(
                "Situs membatasi permintaan (HTTP 429) — tunggu " +
                    "sebentar lalu coba lagi / rate limited, wait and " +
                    "retry: $url",
                e,
            )
        }
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private val CATEGORIES = listOf(
            "All" to 0,
            "Doujinshi" to 4,
            "Manga" to 6,
            "Artist CG" to 3,
            "Game CG" to 8,
            "Western" to 2,
            "Non-H" to 5,
            "Image Set" to 1,
            "Misc" to 7,
        )
        private val PAGE_REGEX = Regex("""[?&]page=(\d+)""")
        private val IMAGE_FOLDER_REGEX =
            Regex("""IMAGE_FOLDER\s*=\s*"([^"]+)"""")
        private val SERVER_ID_REGEX =
            Regex("""image_server_id\s*=\s*(\d+)""")
        private val IMAGE_ITEM_REGEX = Regex(
            """\{"sort":"(\d+)","extension":"([A-Za-z0-9]+)"\}""",
        )
    }
}
