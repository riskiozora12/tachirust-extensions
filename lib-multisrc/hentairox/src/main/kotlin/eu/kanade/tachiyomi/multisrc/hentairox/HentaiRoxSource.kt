package eu.kanade.tachiyomi.multisrc.hentairox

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
 * HentaiRox (https://hentairox.com) dedicated parser, 28 Dec 2026.
 *
 * The en/ja/all modules used the generic engine, which took each
 * card's category heading (h3.hr-home-card__cat) as the title, so
 * Terbaru/Jelajahi showed only two covers titled "Doujinshi" and
 * "Western" (user screenshot 28 Dec 2026). Markup verified live
 * the same day via impit/scrapling (skills impit_tls,
 * scrapling_tls):
 *  - Cards: .hr-home-card (homepage and /?page=N, 20/page) and
 *    .hr-gallery-card (language/search pages, 20/page); the real
 *    title is h2.*__title a -> /gallery/<id>/, cover is
 *    a.*__cover img thumb.jpg. The category/language links that
 *    precede them in the card must not be read as the title.
 *  - Latest: /language/<english|japanese>/ newest first; "all"
 *    uses the global /?page=N listing.
 *  - Popular: /language/<name>/popular/; there is no global
 *    popular page (/popular/ is 404), so "all" reuses the global
 *    listing.
 *  - Search: /search/?key=<terms>&page=N, comma-separated terms;
 *    prefixing the language name ("english, slimes") filters by
 *    language (verified live: 3 English results vs 16 unfiltered).
 *  - Detail: h1, cover.jpg, .hr-gallery-metadata entity groups
 *    (Parodies/Tags/Languages/Category/...), .hr-gallery-pages
 *    "N pages". One gallery = one chapter.
 *  - Reader: /g/<id>/<page>/, full image in #readerImg, resolved
 *    lazily in getImageUrl. The full-image extension cannot be
 *    derived from the .jpg thumbnail (verified live: thumbs are
 *    <n>t.jpg while full pages are <n>.webp, and <n>.jpg 404s),
 *    so page URLs are built from the page count instead.
 * No desktop UA override: the app/WebView mobile UA stays, so any
 * Cloudflare clearance from WebView remains valid for requests.
 * versionId = 2, host-locked, own icon per module.
 */
abstract class HentaiRoxSource(
    override val lang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "HentaiRox"
    override val baseUrl = "https://hentairox.com"
    override val supportsLatest = true
    override val versionId = 2

    private val languageName: String? = LANGUAGE_NAMES[lang]

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

        // Gelombang 3 genre/kategori asli situs (riset3).
    private class CategoryFilter :
        eu.kanade.tachiyomi.source.model.Filter.Select<String>(
            "Category",
            arrayOf("All", "doujinshi", "western"),
        ) {
        val value: String?
            get() = values.getOrNull(state)?.takeIf { it != "All" }
    }

    // Checklist multi 31 Dec 2026: tag slug -> frasa search term
    // AND (audit: dua tag menyusutkan hasil jauh). Daftar tag
    // populer situs; tag lain lewat Tag (slug).
    private class TagCheck(name: String) :
        eu.kanade.tachiyomi.source.model.Filter.CheckBox(name)

    private class TagGroup :
        eu.kanade.tachiyomi.source.model.Filter.Group<TagCheck>(
            "Tag",
            listOf(
                "big-breasts", "sole-female", "sole-male", "anal",
                "nakadashi", "group", "blowjob", "lolicon",
                "full-color", "stockings", "yaoi", "schoolgirl-uniform",
                "glasses", "furry", "shotacon", "rape",
                "bondage", "males-only", "big-penis", "dark-skin",
            ).map { TagCheck(it) },
        ) {
        val values: List<String>
            get() = state.filter { it.state }.map { it.name }
    }

    private class TagTextFilter :
        eu.kanade.tachiyomi.source.model.Filter.Text("Tag (slug)")

    override fun getFilterList(): FilterList =
        FilterList(
        eu.kanade.tachiyomi.source.model.Filter.Header(
            "Tag checklist = search term AND (bukan tag persis); " +
                "daftar tag populer, tag lain lewat Tag (slug)",
        ),
        CategoryFilter(), TagGroup(), TagTextFilter(),
    )

    override suspend fun getPopularManga(page: Int): MangasPage {
        val language = languageName
            ?: return listPage("/?page=$page", page)
        val path = "/language/$language/popular/" +
            if (page > 1) "?page=$page" else ""
        return listPage(path, page)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val language = languageName
            ?: return listPage("/?page=$page", page)
        val path = "/language/$language/" +
            if (page > 1) "?page=$page" else ""
        return listPage(path, page)
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val category = filters.filterIsInstance<CategoryFilter>()
            .firstOrNull()?.value
        val tags = filters.filterIsInstance<TagGroup>()
            .firstOrNull()?.values.orEmpty()
        val extra = filters.filterIsInstance<TagTextFilter>()
            .firstOrNull()?.state?.trim()?.lowercase()
            ?.replace(" ", "-")?.takeIf { it.isNotBlank() }
        if (tags.isEmpty() && extra == null && query.isBlank() &&
            category != null
        ) {
            return listPage(
                "/category/$category/" +
                    if (page > 1) "?page=$page" else "",
                page,
            )
        }
        val terms = (listOfNotNull(languageName) +
            tags.map { it.replace("-", " ") } +
            listOfNotNull(extra?.replace("-", " "), category) +
            listOfNotNull(query.trim().takeIf { it.isNotBlank() }))
            .joinToString(" ")
        if (tags.isEmpty() && extra == null && category == null &&
            query.isBlank()
        ) {
            return getLatestUpdates(page)
        }
        val url = "$baseUrl/search/?key=" +
            URLEncoder.encode(terms, "UTF-8") +
            if (page > 1) "&page=$page" else ""
        val doc = fetchDocument(url)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException(
                    "Tidak ada hasil / no results — $name: $terms",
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
        doc.select(".hr-gallery-card, .hr-home-card")
            .mapNotNull { card ->
                val titleLink = card.selectFirst(
                    ".hr-gallery-card__title a[href*=/gallery/], " +
                        ".hr-home-card__title a[href*=/gallery/]",
                ) ?: return@mapNotNull null
                val title = titleLink.text().trim()
                    .takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = normalizeUrl(titleLink.attr("href"))
                    manga.thumbnail_url = card.selectFirst(
                        ".hr-gallery-card__cover img, " +
                            ".hr-home-card__cover img",
                    )?.let { img ->
                        img.attr("src").ifBlank { img.attr("data-src") }
                    }?.let { absoluteUrl(it) }
                }
            }.distinctBy { it.url }

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.select("a[href*=page=]").any { link ->
            Regex("[?&]page=${page + 1}(?![0-9])").containsMatchIn(link.attr("href"))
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
            doc.select(".hr-gallery-entity-group").forEach { group ->
                val label = group
                    .selectFirst(".hr-gallery-entity-label")?.text()
                    ?.removeSuffix(":")?.trim()
                val values = group.select(".hr-gallery-tag__name")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                when (label) {
                    "Artists" -> artist = values.joinToString()
                        .takeIf { it.isNotBlank() }
                    "Groups" -> author = values.joinToString()
                        .takeIf { it.isNotBlank() }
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
                created.thumbnail_url = doc
                    .selectFirst("img[src$='/cover.jpg']")
                    ?.attr("src")?.let { absoluteUrl(it) }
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
        if (pages <= 0 || pages > MAX_PAGES) {
            throw IOException(
                "Jumlah halaman tidak wajar / unreasonable page " +
                    "count $pages — ${chapter.url}",
            )
        }
        val id = GALLERY_ID_REGEX.find(chapter.url)?.groupValues?.get(1)
            ?: doc.selectFirst("#js-thumbs-grid")
                ?.attr("data-gallery-id")?.takeIf { it.isNotBlank() }
            ?: throw IOException(
                "ID galeri tidak ditemukan / gallery id not " +
                    "found — ${chapter.url}",
            )
        return (1..pages).map { number ->
            Page(number - 1, "$baseUrl/g/$id/$number/")
        }
    }

    override suspend fun getImageUrl(page: Page): String {
        val doc = fetchDocument(page.url)
        return doc.selectFirst("#readerImg")?.attr("src")
            ?.takeIf { it.startsWith("http") }
            ?: throw IOException(
                "Gambar tidak ditemukan / image not found — ${page.url}",
            )
    }

    private fun pageCount(doc: Document): Int? =
        doc.selectFirst(".hr-gallery-pages")?.text()
            ?.let { PAGES_REGEX.find(it)?.groupValues?.get(1) }
            ?.toIntOrNull()
            ?: doc.selectFirst("#js-thumbs-grid")
                ?.attr("data-total-pages")?.toIntOrNull()

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl)
        return if (path.startsWith("/")) path else "/$path"
    }

    private fun absoluteUrl(url: String): String? = when {
        url.startsWith("http") -> url
        url.startsWith("//") -> "https:$url"
        url.startsWith("/") -> baseUrl + url
        else -> null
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
        private const val MAX_PAGES = 5000
        private val PAGES_REGEX = Regex("""(\d+)\s+pages""")
        private val GALLERY_ID_REGEX = Regex("""/gallery/(\d+)""")

        // Module lang -> hentairox.com /language/<name>; only the
        // en/ja modules exist besides "all" (no entry on purpose).
        private val LANGUAGE_NAMES = mapOf(
            "en" to "english",
            "ja" to "japanese",
        )
    }
}
