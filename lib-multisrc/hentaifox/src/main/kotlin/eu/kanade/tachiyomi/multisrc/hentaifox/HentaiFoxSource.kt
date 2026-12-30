package eu.kanade.tachiyomi.multisrc.hentaifox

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
 * HentaiFox (https://hentaifox.com) dedicated parser, 28 Dec 2026.
 *
 * All five modules used the generic engine, so detail showed
 * "0 bab" / "Tidak ada bab yang ditemukan" (user screenshot
 * 28 Dec 2026): this is a gallery site with no chapter list.
 * Markup verified live the same day via impit (skill impit_tls):
 *  - Cards: .thumb, title h2.g_title a[href=/gallery/<id>/],
 *    cover img data-src .../thumb.jpg (20 per page).
 *  - Popular: homepage, paginated /page/2/ then /pag/<N>/
 *    (the site's own sort=popular search timed out from the VM,
 *    so it is not used).
 *  - Latest: /language/<name>[/pag/<N>/], newest first
 *    (japanese verified live); "all" falls back to the homepage.
 *  - Search: /search/?q=<query>&page=<N>.
 *  - Detail: h1, .cover img .../cover.jpg, .info ul field rows
 *    (Tags/Languages/Category/... a.tag_btn with a count badge),
 *    hidden input#load_pages page count (147 on the sample).
 *  - Reader: one gallery = one chapter. Detail embeds only the
 *    first 10 thumbs (the rest load via JS), so pages are
 *    synthesized 1..load_pages from the reader page
 *    /g/<id>/1/ img#gimg data-src .../1.webp (page 147 reader
 *    verified with the same pattern); if that fetch fails the
 *    cover directory + .webp is the fallback.
 * No desktop UA override: the app/WebView mobile UA stays, so any
 * Cloudflare clearance from WebView remains valid for requests.
 * versionId = 2, host-locked, own icon per module.
 */
abstract class HentaiFoxSource(
    override val lang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "HentaiFox"
    override val baseUrl = "https://hentaifox.com"
    override val supportsLatest = true
    override val versionId = 2

    private val languageName: String? = LANGUAGE_NAMES[lang]

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    // Gelombang 3 genre/kategori asli situs (riset3).
    private class CategoryFilter :
        eu.kanade.tachiyomi.source.model.Filter.Select<String>(
            "Category",
            arrayOf("All", "doujinshi", "manga"),
        ) {
        val value: String?
            get() = listOf<String?>(null, "doujinshi", "manga")
                .getOrNull(state)
    }
    override fun getFilterList(): FilterList = FilterList(CategoryFilter())

    override suspend fun getPopularManga(page: Int): MangasPage {
        val path = when {
            page <= 1 -> "/"
            page == 2 -> "/page/2/"
            else -> "/pag/$page/"
        }
        return listPage(path, page)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val language = languageName ?: return getPopularManga(page)
        val path = "/language/$language/" +
            if (page > 1) "pag/$page/" else ""
        return listPage(path, page)
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val category = filters.filterIsInstance<CategoryFilter>()
            .firstOrNull()?.value
        if (category != null) {
            if (query.isNotBlank()) {
                throw IOException(
                    "Kosongkan pencarian untuk memakai filter kategori",
                )
            }
            return listPage(
                "/category/$category/" +
                    if (page > 1) "pag/$page/" else "",
                page,
            )
        }
        if (query.isBlank()) return getLatestUpdates(page)
        val url = "$baseUrl/search/?q=" +
            URLEncoder.encode(query.trim(), "UTF-8") +
            if (page > 1) "&page=$page" else ""
        val doc = fetchDocument(url)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException(
                    "Tidak ada hasil / no results — $name: $query",
                )
            }
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private suspend fun listPage(path: String, page: Int): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException(
                    "Daftar kosong / empty list — $name: $path",
                )
            }
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private fun parseList(doc: Document): List<SManga> =
        doc.select(".thumb").mapNotNull { card ->
            val link = card.selectFirst(".g_title a")
                ?: return@mapNotNull null
            val href = link.attr("href")
            if (!href.contains("/gallery/")) return@mapNotNull null
            val title = link.text().trim()
                .takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(href)
                manga.thumbnail_url = card.selectFirst("img")?.let { img ->
                    img.attr("data-src").takeIf { it.startsWith("http") }
                        ?: img.attr("src").takeIf { it.startsWith("http") }
                }
            }
        }.distinctBy { it.url }

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.select("a.page-link").any { link ->
            val href = link.attr("href")
            href.contains("/pag/" + (page + 1) + "/") ||
                href.contains("/page/" + (page + 1) + "/") ||
                Regex("[?&]page=${page + 1}(?![0-9])").containsMatchIn(href)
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
        val title = doc.selectFirst("h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException(
                "Galeri tidak ditemukan / gallery not found — ${manga.url}",
            )
        val pages = pageCount(doc)
        val details = if (fetchDetails) {
            val tags = mutableListOf<String>()
            var author: String? = null
            var artist: String? = null
            doc.select(".info ul").forEach { row ->
                val label = row.selectFirst("span.i_text")?.text()
                    ?.removeSuffix(":")?.trim()
                val values = row.select("a.tag_btn")
                    .map { it.ownText().trim() }
                    .filter { it.isNotBlank() }
                when (label) {
                    "Artists", "Artist" -> artist =
                        values.joinToString().takeIf { it.isNotBlank() }
                    "Groups", "Group" -> author =
                        values.joinToString().takeIf { it.isNotBlank() }
                }
                if (label != null && label != "Languages" &&
                    label != "Language"
                ) {
                    tags += values
                }
            }
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc.selectFirst(".cover img")
                    ?.attr("src")?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.author = author ?: artist
                created.artist = artist
                created.genre = tags.distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.description = pages?.let { "$it pages" }
                created.status = SManga.COMPLETED
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url
                    chapter.name = if (pages != null) {
                        "Gallery ($pages pages)"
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
        val doc = fetchDocument(baseUrl + chapter.url)
        val pages = pageCount(doc)
            ?: throw IOException(
                "Jumlah halaman tidak ditemukan / page count not " +
                    "found — ${chapter.url}",
            )
        val galleryId = GALLERY_ID_REGEX.find(chapter.url)
            ?.groupValues?.get(1)
        // Learn the real image directory + extension from the
        // reader's first page; fall back to the cover directory.
        var imageBase: String? = null
        var extension = "webp"
        if (galleryId != null) {
            try {
                val reader = fetchDocument("$baseUrl/g/$galleryId/1/")
                val first = reader.selectFirst("img#gimg")
                    ?.attr("data-src")
                    ?.takeIf { it.startsWith("http") }
                val match = first?.let { FIRST_PAGE_REGEX.find(it) }
                if (match != null) {
                    imageBase = match.groupValues[1]
                    extension = match.groupValues[2]
                }
            } catch (e: Exception) {
                // Fall through to the cover-directory fallback.
            }
        }
        if (imageBase == null) {
            val cover = doc.selectFirst(".cover img")?.attr("src")
                ?.takeIf { it.startsWith("http") }
                ?: throw IOException(
                    "Tidak ada halaman gambar / no page images — " +
                        chapter.url,
                )
            imageBase = cover.substringBeforeLast("/") + "/"
        }
        return (1..pages).map { number ->
            Page(
                number - 1,
                baseUrl + chapter.url,
                "$imageBase$number.$extension",
            )
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private fun pageCount(doc: Document): Int? =
        doc.selectFirst("input#load_pages")?.attr("value")
            ?.toIntOrNull()?.takeIf { it > 0 }
            ?: doc.select("span.pages").firstNotNullOfOrNull { span ->
                PAGES_REGEX.find(span.text())
                    ?.groupValues?.get(1)?.toIntOrNull()
            }

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl)
        return if (path.startsWith("/")) path else "/$path"
    }

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private val PAGES_REGEX = Regex("""Pages:\s*(\d+)""")
        private val GALLERY_ID_REGEX = Regex("""/gallery/(\d+)""")
        private val FIRST_PAGE_REGEX = Regex("""^(.*/)1\.(\w+)$""")

        // Module lang -> hentaifox.com /language/<name>; english
        // and japanese verified live 28 Dec 2026, chinese/korean
        // follow the same naming. "all" has no entry on purpose.
        private val LANGUAGE_NAMES = mapOf(
            "en" to "english",
            "ja" to "japanese",
            "zh" to "chinese",
            "ko" to "korean",
        )
    }
}
