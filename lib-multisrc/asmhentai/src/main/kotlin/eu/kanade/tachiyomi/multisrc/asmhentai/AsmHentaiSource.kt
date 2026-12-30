package eu.kanade.tachiyomi.multisrc.asmhentai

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
 * AsmHentai (https://asmhentai.com) dedicated parser, 28 Dec 2026.
 *
 * The all-languages batch pointed the en/ja/zh/all modules at the
 * generic engine, which probes Madara/MangaThemesia URLs, so
 * Terbaru showed "no titles parsed", last error HTTP 404 on
 * the probed series archive (user screenshot 28 Dec 2026). Markup verified
 * live the same day via impit (skill impit_tls):
 *  - Cards: .preview_item, a href /g/<id>/, cover img.lazy
 *    data-src //images.asmhentai.com/<...>/thumb.jpg, title in
 *    h2.caption (20 cards/page).
 *  - Popular: homepage /?page=N (site has no popular sort;
 *    unfiltered, like E-Hentai /popular).
 *  - Latest: /language/<name>/?page=N newest first; the site's
 *    languages are english/japanese/chinese, matching the module
 *    languages. "all" falls back to the homepage.
 *  - Search: /search/?q=<terms>&page=N, comma-separated terms;
 *    prefixing the language name ("english, maid") filters by
 *    language (verified live; "language:english" finds nothing).
 *  - Detail: h1 title, cover.jpg, .tags rows (Tags/Artists/
 *    Groups/Languages/Category, values in .badge.tag minus the
 *    .gallery_count), "Pages: N".
 *  - Reader: one gallery = one chapter; detail embeds only the
 *    first 10 thumbs (.preview_thumb img data-src .../<n>t.jpg),
 *    so page URLs are synthesized as <base>/<i>.jpg for i=1..N
 *    from the first thumb (gallery page /gallery/<id>/1/ serves
 *    1.jpg; 181.jpg of a 181-page gallery verified HTTP 200).
 * No desktop UA override: the app/WebView mobile UA stays, so any
 * Cloudflare clearance from WebView remains valid for requests.
 * versionId = 2, host-locked, own icon per module.
 */
abstract class AsmHentaiSource(
    override val lang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "AsmHentai"
    override val baseUrl = "https://asmhentai.com"
    override val supportsLatest = true
    override val versionId = 2

    private val languageName: String? = LANGUAGE_NAMES[lang]

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    // Gelombang 3 genre/kategori asli situs (riset3).
    private class CategoryFilter :
        eu.kanade.tachiyomi.source.model.Filter.Select<String>(
            "Category",
            arrayOf("All", "manga", "doujinshi"),
        ) {
        val value: String?
            get() = values.getOrNull(state)?.takeIf { it != "All" }
    }

    // Tag populer asli situs dari /tags/popular/, 30 Dec 2026
    // (impit_tls), maks 100; rute /tag/<slug>/ terverifikasi
    // beda dari home. Ribuan tag situs tidak didump semua.
    private class TagFilter :
        eu.kanade.tachiyomi.source.model.Filter.Select<String>(
            "Tag",
            arrayOf(
                "All",
                "big-breasts", "sole-female", "sole-male", "group",
                "anal", "nakadashi", "lolicon", "stockings",
                "blowjob", "schoolgirl-uniform", "full-color", "glasses",
                "yaoi", "shotacon", "mosaic-censorship", "rape",
                "ahegao", "bondage", "males-only", "multi-work-series",
                "milf", "incest", "dark-skin", "x-ray",
                "paizuri", "netorare", "futanari", "sex-toys",
                "tankoubon", "double-penetration", "ffm-threesome", "full-censorship",
                "defloration", "yuri", "swimsuit", "twintails",
                "femdom", "impregnation", "big-penis", "collar",
                "ponytail", "rough-translation", "kemonomimi", "dilf",
                "anal-intercourse", "cheating", "hairy", "pantyhose",
                "kissing", "big-ass", "muscle", "bbm",
                "tentacles", "uncensored", "sister", "bikini",
                "mind-control", "masturbation", "crossdressing", "story-arc",
                "lactation", "tomgirl", "mind-break", "huge-breasts",
                "pregnant", "sweating", "schoolboy-uniform", "females-only",
                "mmf-threesome", "maid", "exhibitionism", "teacher",
                "handjob", "mother", "fingering", "unusual-pupils",
                "harem", "gloves", "anthology", "condom",
                "lingerie", "beauty-mark", "extraneous-ads", "cunnilingus",
                "tail", "horns", "footjob", "urination",
                "very-long-hair", "catgirl", "demon-girl", "small-breasts",
                "big-areolae", "piercing", "elf", "bunny-girl",
                "gag", "gyaru", "garter-belt", "prostitution",
            ),
        ) {
        val value: String?
            get() = values.getOrNull(state)?.takeIf { it != "All" }
    }

    override fun getFilterList(): FilterList =
        FilterList(CategoryFilter(), TagFilter())

    override suspend fun getPopularManga(page: Int): MangasPage =
        listPage(if (page <= 1) "/" else "/?page=$page", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val language = languageName ?: return getPopularManga(page)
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
        val tag = filters.filterIsInstance<TagFilter>()
            .firstOrNull()?.value
        if (tag != null) {
            if (query.isNotBlank() || category != null) {
                throw IOException(
                    "Pilih salah satu: kosongkan pencarian dan " +
                        "kategori untuk memakai filter tag / clear " +
                        "search and category to use tag filter",
                )
            }
            return listPage("/tag/$tag/" + if (page > 1) "?page=$page" else "", page)
        }
        if (category != null) {
            if (query.isNotBlank()) {
                throw IOException(
                    "Kosongkan pencarian untuk memakai filter " +
                        "kategori / clear search to use category filter",
                )
            }
            return listPage("/category/$category/" + if (page > 1) "?page=$page" else "", page)
        }
        val terms = listOfNotNull(
            languageName,
            query.trim().takeIf { it.isNotBlank() },
        ).joinToString(", ")
        if (terms.isBlank()) return getLatestUpdates(page)
        val url = "$baseUrl/search/?q=" + URLEncoder.encode(terms, "UTF-8") +
            if (page > 1) "&page=$page" else ""
        val doc = fetchDocument(url)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            if (page == 1) throw IOException("Tidak ada hasil / no results — $name: $terms")
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private suspend fun listPage(path: String, page: Int): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            if (page == 1) throw IOException("Daftar kosong / empty list — $name: $path")
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private fun parseList(doc: Document): List<SManga> =
        doc.select(".preview_item").mapNotNull { card ->
            val href = card.selectFirst(".image a[href*=/g/]")?.attr("href")
                ?: card.selectFirst("a[href*=/g/]")?.attr("href")
                ?: return@mapNotNull null
            val title = card.selectFirst("h2.caption")?.text()?.trim()
                ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(href)
                manga.thumbnail_url = card.selectFirst("img.lazy")
                    ?.attr("data-src")?.let { absoluteUrl(it) }
            }
        }.distinctBy { it.url }

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.select("a.page-link").any { link ->
            Regex("[?&]page=${page + 1}(?![0-9])").containsMatchIn(link.attr("href"))
        }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val title = doc.selectFirst(".info h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("h1")?.text()?.trim()
                ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Galeri tidak ditemukan / gallery not found — ${manga.url}")
        val pages = PAGES_REGEX.find(doc.body().text())
            ?.groupValues?.get(1)?.toIntOrNull()
        val details = if (fetchDetails) {
            val tags = mutableListOf<String>()
            var author: String? = null
            var artist: String? = null
            doc.select(".tags").forEach { row ->
                val label = row.selectFirst("h3")?.text()
                    ?.removeSuffix(":")?.trim()
                val values = row.select(".badge.tag").map { badge ->
                    badge.clone().also {
                        it.select(".gallery_count").remove()
                    }.text().trim()
                }.filter { it.isNotBlank() }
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
                created.thumbnail_url = doc.select("img.lazy")
                    .firstNotNullOfOrNull { img ->
                        img.attr("data-src")
                            .takeIf { it.endsWith("/cover.jpg") }
                            ?.let { absoluteUrl(it) }
                    } ?: manga.thumbnail_url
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
        val pages = PAGES_REGEX.find(doc.body().text())
            ?.groupValues?.get(1)?.toIntOrNull()
        val firstThumb = doc.select(".preview_thumb img")
            .firstNotNullOfOrNull { img ->
                img.attr("data-src").takeIf { it.isNotBlank() }
                    ?.let { absoluteUrl(it) }
            }
        // .../<n>t.jpg thumb -> .../<n>.jpg full page; detail only
        // embeds 10 thumbs, so synthesize 1..N from the first one.
        val base = firstThumb?.let { THUMB_REGEX.find(it) }
        val images = when {
            base != null && pages != null && pages > 0 ->
                (1..pages).map { i ->
                    base.groupValues[1] + i + "." + base.groupValues[3]
                }
            else -> doc.select(".preview_thumb img").mapNotNull { img ->
                img.attr("data-src").takeIf { it.isNotBlank() }
                    ?.let { absoluteUrl(it) }
                    ?.let { thumb ->
                        THUMB_REGEX.find(thumb)?.let { match ->
                            match.groupValues[1] + match.groupValues[2] +
                                "." + match.groupValues[3]
                        } ?: thumb
                    }
            }.distinct()
        }
        if (images.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, baseUrl + chapter.url, imageUrl)
        }
    }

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
        private val THUMB_REGEX = Regex("""^(.*/)(\d+)t\.(\w+)$""")

        // Module lang -> asmhentai.com /language/<name>; the site
        // only has these three (verified live 28 Dec 2026).
        // "all" has no entry on purpose.
        private val LANGUAGE_NAMES = mapOf(
            "en" to "english",
            "ja" to "japanese",
            "zh" to "chinese",
        )
    }
}
