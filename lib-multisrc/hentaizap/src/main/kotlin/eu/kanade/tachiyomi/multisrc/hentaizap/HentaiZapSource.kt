package eu.kanade.tachiyomi.multisrc.hentaizap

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
 * HentaiZap (https://hentaizap.com) dedicated parser, 28 Dec 2026.
 *
 * The all-languages batch pointed the en/ja/es/fr/ko/de/ru/all
 * modules at the generic engine, which took each card's
 * category/language links as titles, so Terbaru/Jelajahi showed
 * only 2-3 titles and opening one gave the detail page
 * "Language: spanish - (80,463) results" with 0 chapters (user
 * screenshot 28 Dec 2026). Markup verified live the same day
 * via impit/scrapling (skills impit_tls/scrapling_tls):
 *  - Cards: .hz-gallery-card, title .hz-gallery-card__title a
 *    href /gallery/<id>/, cover .hz-gallery-card__cover img
 *    https://m<server>.hentaizap.com/<dir>/<hash>/thumb.jpg
 *    (30 on home, 24-25 per language/search page). The card
 *    header also links /category/<name>/ and
 *    /language/<name>/, which must not become titles.
 *  - Latest/popular/search: the site filter form posts to
 *    /search/?filter=yes with lt=1 (latest) or pp=1 (popular),
 *    key=<query> for search, and one language flag per module
 *    (en/jp/es/fr/kr/de/ru; "all" sends none). Verified live:
 *    es search returned 25/25 spanish-flagged cards, es latest
 *    25/25, es popular mostly spanish (multi-language
 *    galleries keep their first flag). Pagination ?page=N.
 *  - Detail: h1#gallery-title, .hz-gallery-description,
 *    .hz-gallery-entity-group rows (Parodies/Tags/Groups/
 *    Languages/Category, values .hz-gallery-tag__name),
 *    "Pages: N" (also data-total-pages on #js-thumbs-grid),
 *    cover .../cover.jpg.
 *  - Reader: one gallery = one chapter; detail embeds only
 *    the first 10 thumbs (.hz-gallery-thumb img .../<n>t.jpg),
 *    while the reader page /g/<id>/1/ serves the full page as
 *    .../<n>.webp, so page URLs are synthesized as
 *    <base>/<i>.webp for i=1..N from the first thumb
 *    (45.webp of a 45-page gallery verified HTTP 206,
 *    46.webp 404; <n>.jpg is 404).
 * No desktop UA override: the app/WebView mobile UA stays, so
 * any Cloudflare clearance from WebView remains valid.
 * versionId = 2, host-locked, own icon per module.
 */
abstract class HentaiZapSource(
    override val lang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "HentaiZap"
    override val baseUrl = "https://hentaizap.com"
    override val supportsLatest = true
    override val versionId = 2

    private val languageFlag: String? = LANGUAGE_FLAGS[lang]

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    // Gelombang 3 genre/kategori asli situs (riset3).
    private class CategoryFilter :
        eu.kanade.tachiyomi.source.model.Filter.Text("Tag (slug)")

    // Checklist multi 31 Dec 2026: tag slug -> frasa search term
    // AND (audit: dua tag menyusutkan hasil jauh). Daftar tag
    // populer situs; tag lain lewat Tag (slug).
    private class TagCheck(name: String) :
        eu.kanade.tachiyomi.source.model.Filter.CheckBox(name)

    private class TagGroup :
        eu.kanade.tachiyomi.source.model.Filter.Group<TagCheck>(
            "Tag",
            listOf(
                "big-breasts", "sole-female", "sole-male", "nakadashi",
                "anal", "lolicon", "blowjob", "group",
                "stockings", "mosaic-censorship", "full-color", "schoolgirl-uniform",
                "bondage", "dark-skin", "glasses", "ahegao",
                "yaoi", "shotacon", "rape", "variant-set",
                "big-penis", "paizuri", "furry", "x-ray",
                "big-ass", "milf", "incest", "males-only",
                "futanari", "comic", "sex-toys", "multi-work-series",
                "muscle", "double-penetration", "swimsuit", "collar",
                "netorare", "yuri", "impregnation", "twintails",
                "kemonomimi", "defloration", "huge-breasts", "hairy",
                "ponytail", "femdom", "tentacles", "pregnant",
                "uncensored", "ffm-threesome",
            ).map { TagCheck(it) },
        ) {
        val values: List<String>
            get() = state.filter { it.state }.map { it.name }
    }

    // Form search situs: order lt/pp/tr/dl, category
    // m/d/w/i/a/g, language en/jp/es/fr/kr/de/ru checkbox.
    private class OrderFilter :
        eu.kanade.tachiyomi.source.model.Filter.Select<String>(
            "Sort",
            arrayOf("Latest", "Popular", "Top Rated", "Downloaded"),
        ) {
        val value: String
            get() = arrayOf("lt", "pp", "tr", "dl")[state]
    }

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
            get() = state.filter { it.state }
                .map { check -> pairs.first { it.first == check.name }.second }
    }

    private class CategoryGroup : CheckGroup(
        "Category",
        listOf(
            "Manga" to "m", "Doujinshi" to "d", "Western" to "w",
            "Image Set" to "i", "Artist CG" to "a", "Game CG" to "g",
        ),
    )

    private class LanguageGroup : CheckGroup(
        "Language",
        listOf(
            "English" to "en", "Japanese" to "jp", "Spanish" to "es",
            "French" to "fr", "Korean" to "kr", "German" to "de",
            "Russian" to "ru",
        ),
    )

    override fun getFilterList(): FilterList =
        FilterList(
        eu.kanade.tachiyomi.source.model.Filter.Header(
            "Tag checklist = search term AND (bukan tag persis); " +
                "daftar tag populer, tag lain lewat Tag (slug)",
        ),
        OrderFilter(), CategoryGroup(), LanguageGroup(),
        TagGroup(), CategoryFilter(),
    )

    override suspend fun getPopularManga(page: Int): MangasPage =
        listPage(searchUrl("pp", null, page), page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listPage(searchUrl("lt", null, page), page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val extra = filters.filterIsInstance<CategoryFilter>()
            .firstOrNull()?.state?.trim()?.lowercase()
            ?.replace(" ", "-")?.takeIf { it.isNotBlank() }
        val tags = filters.filterIsInstance<TagGroup>()
            .firstOrNull()?.values.orEmpty()
        val terms = (tags.map { it.replace("-", " ") } +
            listOfNotNull(extra?.replace("-", " ")) +
            listOfNotNull(query.trim().takeIf { it.isNotBlank() }))
            .joinToString(" ")
        val order = filters.filterIsInstance<OrderFilter>()
            .firstOrNull()?.value ?: "lt"
        val categories = filters.filterIsInstance<CategoryGroup>()
            .firstOrNull()?.values.orEmpty()
        val languages = filters.filterIsInstance<LanguageGroup>()
            .firstOrNull()?.values.orEmpty()
        val doc = fetchDocument(
            searchUrl(order, terms.ifBlank { null }, page, categories, languages),
        )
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

    private fun searchUrl(
        order: String,
        query: String?,
        page: Int,
        categories: List<String> = emptyList(),
        languages: List<String> = emptyList(),
    ): String {
        val params = mutableListOf("filter=yes", "$order=1")
        if (!query.isNullOrBlank()) {
            params += "key=" + URLEncoder.encode(query, "UTF-8")
        }
        categories.forEach { params += "$it=1" }
        if (languages.isEmpty()) {
            languageFlag?.let { params += "$it=1" }
        } else {
            languages.forEach { params += "$it=1" }
        }
        if (page > 1) params += "page=$page"
        return "$baseUrl/search/?" + params.joinToString("&")
    }

    private suspend fun listPage(url: String, page: Int): MangasPage {
        val doc = fetchDocument(url)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException("Daftar kosong / empty list — $name: $url")
            }
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private fun parseList(doc: Document): List<SManga> =
        doc.select(".hz-gallery-card").mapNotNull { card ->
            val link = card.selectFirst(".hz-gallery-card__title a[href]")
                ?: return@mapNotNull null
            val href = link.attr("href")
            if (!href.contains("/gallery/")) return@mapNotNull null
            val title = link.text().trim()
                .takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(href)
                manga.thumbnail_url =
                    card.selectFirst(".hz-gallery-card__cover img")
                        ?.attr("src")?.let { absoluteUrl(it) }
            }
        }.distinctBy { it.url }

    private fun hasNextPage(doc: Document, page: Int): Boolean {
        val next = Regex(""".*[?&]page=${page + 1}(&.*)?$""")
        return doc.select("a[href]").any { next.matches(it.attr("href")) }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val title = doc.selectFirst("h1#gallery-title")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("h1")?.text()?.trim()
                ?.takeIf { it.isNotBlank() }
            ?: throw IOException(
                "Galeri tidak ditemukan / gallery not found — ${manga.url}",
            )
        val pages = totalPages(doc)
        val details = if (fetchDetails) {
            val tags = mutableListOf<String>()
            var author: String? = null
            var artist: String? = null
            doc.select(".hz-gallery-entity-group").forEach { row ->
                val label = row.selectFirst(".hz-gallery-entity-label")
                    ?.text()?.removeSuffix(":")?.trim()
                val values = row.select(".hz-gallery-tag__name")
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
            val description = listOfNotNull(
                doc.selectFirst(".hz-gallery-description")?.text()
                    ?.trim()?.takeIf { it.isNotBlank() },
                pages?.let { "$it pages" },
            ).joinToString("\n").takeIf { it.isNotBlank() }
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc.select("img")
                    .firstNotNullOfOrNull { img ->
                        img.attr("src")
                            .takeIf { it.endsWith("/cover.jpg") }
                            ?.let { absoluteUrl(it) }
                    } ?: manga.thumbnail_url
                created.author = author ?: artist
                created.artist = artist
                created.genre = tags.distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.description = description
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
        val pages = totalPages(doc)
        val thumbs = doc.select(".hz-gallery-thumb img")
            .mapNotNull { img ->
                img.attr("src").takeIf { it.isNotBlank() }
                    ?.let { absoluteUrl(it) }
            }.distinct()
        // .../<n>t.jpg thumb -> .../<n>.webp full page; detail
        // only embeds 10 thumbs, synthesize 1..N from the first.
        val base = thumbs.firstOrNull()?.let { THUMB_REGEX.find(it) }
        val images = when {
            base != null && pages != null && pages > 0 ->
                (1..pages).map { i -> base.groupValues[1] + i + ".webp" }
            else -> thumbs.map { thumb ->
                THUMB_REGEX.find(thumb)?.let { match ->
                    match.groupValues[1] + match.groupValues[2] + ".webp"
                } ?: thumb
            }
        }
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — ${chapter.url}",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, baseUrl + chapter.url, imageUrl)
        }
    }

    private fun totalPages(doc: Document): Int? =
        doc.selectFirst("#js-thumbs-grid")
            ?.attr("data-total-pages")?.toIntOrNull()
            ?: PAGES_REGEX.find(doc.body().text())
                ?.groupValues?.get(1)?.toIntOrNull()

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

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
        private val PAGES_REGEX = Regex("""Pages:\s*(\d+)""")
        private val THUMB_REGEX = Regex("""^(.*/)(\d+)t\.jpg$""")

        // Module lang -> hentaizap.com filter flag (verified
        // live 28 Dec 2026). "all" has no entry on purpose.
        private val LANGUAGE_FLAGS = mapOf(
            "en" to "en",
            "ja" to "jp",
            "es" to "es",
            "fr" to "fr",
            "ko" to "kr",
            "de" to "de",
            "ru" to "ru",
        )
    }
}
