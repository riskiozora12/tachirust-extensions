package eu.kanade.tachiyomi.multisrc.hentaienvy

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
 * HentaiEnvy (https://hentaienvy.com) dedicated parser, 28 Dec 2026.
 *
 * The all-languages batch pointed all 8 modules at the generic
 * engine, which knows Madara/MangaThemesia/WordPress cards only, so
 * detail showed "0 bab / Tidak ada bab yang ditemukan" for a
 * 75-page gallery (user screenshot 28 Dec 2026). Markup verified
 * live the same day via impit (skill impit_tls):
 *  - Cards: .hnv-gallery-card, title link
 *    .hnv-gallery-card__title a href /gallery/<id>/, cover img
 *    https://mNN.hentaienvy.com/.../thumb.jpg.
 *  - Popular: homepage /?page=N (unfiltered, newest first).
 *  - Latest: /language/<name>/?page=N (english, japanese,
 *    spanish, french, korean, german, russian all verified 200);
 *    "all" falls back to the homepage.
 *  - Search: /search/?key=language:<name> <query>&page=N
 *    (language:english mom verified live).
 *  - Detail: h1#gallery-title, .hnv-gallery-description,
 *    .hnv-gallery-entity-group field rows (Parodies/Tags/Artists/
 *    Groups/Languages/Category/Pages), cover.jpg.
 *  - Reader: one gallery = one chapter; /g/<id>/1/ carries
 *    #readerPagesJson [{"page":1,"ext":"webp",...},...] plus
 *    data-reader-image-base on #readerApp, so every full page is
 *    <base>/<page>.<ext> (75.webp verified HTTP 200 webp; the
 *    detail page itself only thumbs the first 12 pages).
 * No desktop UA override: the app/WebView mobile UA stays, so any
 * Cloudflare clearance from WebView remains valid for requests.
 * versionId = 2, host-locked, own icon per module.
 */
abstract class HentaiEnvySource(
    override val lang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "HentaiEnvy"
    override val baseUrl = "https://hentaienvy.com"
    override val supportsLatest = true
    override val versionId = 2

    private val languageName: String? = LANGUAGE_NAMES[lang]

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    // Gelombang 3 genre/kategori asli situs (riset3).
    private class CategoryFilter :
        eu.kanade.tachiyomi.source.model.Filter.Select<String>(
            "Category",
            arrayOf("All", "western", "doujinshi"),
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
                "big-breasts", "sole-female", "sole-male", "nakadashi",
                "anal", "lolicon", "blowjob", "group",
                "stockings", "mosaic-censorship", "full-color", "schoolgirl-uniform",
                "bondage", "dark-skin", "glasses", "ahegao",
                "yaoi", "shotacon", "rape", "variant-set",
                "big-penis", "paizuri", "furry", "x-ray",
                "big-ass", "milf", "incest", "males-only",
                "futanari", "comic", "sex-toys", "multi-work-series",
                "muscle", "double-penetration", "collar", "swimsuit",
                "yuri", "netorare", "impregnation", "twintails",
                "kemonomimi", "defloration", "huge-breasts", "hairy",
                "ponytail", "femdom", "tentacles", "pregnant",
                "uncensored", "ffm-threesome", "anal-intercourse", "bikini",
                "lactation", "masturbation", "pantyhose", "western-imageset",
                "sweating", "dilf", "bbm", "handjob",
                "kissing", "gloves", "cheating", "mind-control",
                "unusual-pupils", "western-cg", "sister", "urination",
                "mind-break", "mmf-threesome", "tomgirl", "crossdressing",
                "horns", "tankoubon", "exhibitionism", "very-long-hair",
                "bukkake", "piercing", "mother", "big-areolae",
                "no-penetration", "catgirl", "full-censorship", "lingerie",
                "maid", "footjob", "stomach-deformation", "bunny-girl",
                "tail", "gag", "females-only", "elf",
                "cunnilingus", "bbw", "fingering", "demon-girl",
                "beauty-mark", "shemale", "inflation", "harem",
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
        val terms = (listOfNotNull(
            languageName?.let { "language:$it" },
        ) + tags.map { it.replace("-", " ") } +
            listOfNotNull(extra?.replace("-", " "), category) +
            listOfNotNull(query.trim().takeIf { it.isNotBlank() }))
            .joinToString(" ")
        if (terms.isBlank() ||
            (tags.isEmpty() && extra == null && category == null &&
                query.isBlank())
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
        doc.select(".hnv-gallery-card").mapNotNull { card ->
            val link = card.selectFirst(".hnv-gallery-card__title a")
                ?: return@mapNotNull null
            val href = link.attr("href")
            if (!href.contains("/gallery/")) return@mapNotNull null
            val title = link.text().trim()
                .takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(href)
                manga.thumbnail_url = card.selectFirst("img")?.let { img ->
                    img.attr("src").takeIf { it.startsWith("http") }
                        ?: img.attr("data-src")
                            .takeIf { it.startsWith("http") }
                }
            }
        }.distinctBy { it.url }

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.select("a[href]").any { link ->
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
        val title = doc.selectFirst("#gallery-title")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("h1")?.text()?.trim()
                ?.takeIf { it.isNotBlank() }
            ?: throw IOException(
                "Galeri tidak ditemukan / gallery not found — ${manga.url}",
            )
        var pages: String? = null
        val tags = mutableListOf<String>()
        var author: String? = null
        var artist: String? = null
        doc.select(".hnv-gallery-entity-group").forEach { row ->
            val label = row.selectFirst(".hnv-gallery-entity-label")
                ?.text()?.removeSuffix(":")?.trim()
            val values = row.select(".hnv-gallery-tag__name")
                .map { it.text().trim() }.filter { it.isNotBlank() }
            when (label) {
                "Pages" -> pages = PAGES_REGEX
                    .find(row.text())?.groupValues?.get(1)
                "Artists" -> artist = values.joinToString()
                    .takeIf { it.isNotBlank() }
                "Groups" -> author = values.joinToString()
                    .takeIf { it.isNotBlank() }
            }
            if (label != null && label != "Languages" &&
                label != "Language" && label != "Pages"
            ) {
                tags += values
            }
        }
        val details = if (fetchDetails) {
            val description = doc
                .selectFirst(".hnv-gallery-description")
                ?.text()?.trim()?.takeIf { it.isNotBlank() }
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc.select("img")
                    .firstNotNullOfOrNull { img ->
                        img.attr("src")
                            .takeIf {
                                it.startsWith("http") &&
                                    it.endsWith("/cover.jpg")
                            }
                    } ?: manga.thumbnail_url
                created.author = author ?: artist
                created.artist = artist
                created.genre = tags.distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.description = listOfNotNull(
                    description,
                    pages?.let { "$it pages" },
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
        val id = GALLERY_ID_REGEX.find(chapter.url)?.groupValues?.get(1)
            ?: throw IOException(
                "ID galeri tidak ditemukan / gallery id not found — " +
                    chapter.url,
            )
        val readerUrl = "$baseUrl/g/$id/1/"
        val doc = fetchDocument(readerUrl)
        val imageBase = doc.selectFirst("#readerApp")
            ?.attr("data-reader-image-base")?.trimEnd('/')
            ?.takeIf { it.startsWith("http") }
        val pagesJson = doc.selectFirst("#readerPagesJson")?.data()
            ?: doc.selectFirst("#readerPagesJson")?.html()
        val images = if (imageBase != null && !pagesJson.isNullOrBlank()) {
            READER_PAGE_REGEX.findAll(pagesJson).map { match ->
                val page = match.groupValues[1]
                val ext = match.groupValues[2]
                "$imageBase/$page.$ext"
            }.distinct().toList()
        } else {
            emptyList()
        }
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — ${chapter.url}",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, readerUrl, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl)
        return if (path.startsWith("/")) path else "/$path"
    }

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        // Audit G-03: challenge detection (see HentaiCosplay).
        val head = body.take(20_000)
        if (head.contains("<title>Just a moment", true) ||
            head.contains("cf-challenge", true) ||
            head.contains("Attention Required", true)
        ) {
            throw IOException(
                "Cloudflare challenge — buka situs di WebView dulu / " +
                    "open the site in WebView first: $url",
            )
        }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException(
            "HTTP gagal / request failed: ${e.message} — $url",
            e,
        )
    }

    companion object {
        private val PAGES_REGEX = Regex("""(\d+)""")
        private val GALLERY_ID_REGEX = Regex("""/gallery/(\d+)""")
        private val READER_PAGE_REGEX =
            Regex(""""page"\s*:\s*(\d+)\s*,\s*"ext"\s*:\s*"([A-Za-z0-9]+)"""")

        // Module lang -> hentaienvy.com /language/<name>; every
        // name below verified live 28 Dec 2026. "all" has no entry
        // on purpose (homepage fallback).
        private val LANGUAGE_NAMES = mapOf(
            "en" to "english",
            "ja" to "japanese",
            "es" to "spanish",
            "fr" to "french",
            "ko" to "korean",
            "de" to "german",
            "ru" to "russian",
        )
    }
}
