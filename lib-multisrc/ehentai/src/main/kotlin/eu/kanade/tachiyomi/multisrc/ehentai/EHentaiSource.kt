package eu.kanade.tachiyomi.multisrc.ehentai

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
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * E-Hentai (https://e-hentai.org) dedicated parser, 28 Dec 2026.
 *
 * The all-languages batch pointed every E-Hentai module at the generic
 * engine, which knows Madara/MangaThemesia/WordPress cards only, so
 * Popular/Latest/Jelajahi all came back empty on the phone (user
 * screenshot 28 Dec 2026). E-Hentai markup is its own thing, verified
 * live the same day via impit:
 *  - Lists: table.itg rows; title link td.gl3c.glname > a (/g/{id}/
 *    {token}/) with .glink title and .gt tags (title="ns:tag");
 *    cover td.gl2c .glthumb img, real URL in data-src (src is a
 *    data: placeholder for lazy rows).
 *  - Popular: GET /popular (site ignores f_search there, unfiltered).
 *  - Latest/search: GET /?f_search=language:{tag} {query}; cursor
 *    pagination via ?next={lastGalleryId} (a#unext), cached per query.
 *  - Detail: #gn title, #gj alt title, #gd1 cover (style url),
 *    #taglist namespace rows, #gdd posted/language/pages, newer
 *    versions in #gnd a.
 *  - Reader: gallery thumbnail pages (?p=N, 20 thumbs) link
 *    /s/{token}/{id}-{page}; the image itself is #img on that page,
 *    resolved lazily in getImageUrl like the app's built-in source.
 * One gallery = one chapter (newer versions become v2, v3, ...).
 * versionId = 2, host-locked, own icon per module.
 */
abstract class EHentaiSource(
    override val lang: String,
    private val languageTag: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "E-Hentai"
    override val baseUrl = "https://e-hentai.org"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set(
            "User-Agent",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
        )
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    private class CategoryFilter(name: String, val bit: Int) : Filter.TriState(name)

    private class CategoryGroup :
        Filter.Group<CategoryFilter>(
            "Exclude category",
            CATEGORIES.map { CategoryFilter(it.first, it.second) },
        )

    override fun getFilterList(): FilterList = FilterList(CategoryGroup())

    // Cursor pagination: page N>1 needs the last gallery id of page
    // N-1 (?next=). Cache the next cursor per listing key.
    private val cursors = mutableMapOf<String, String>()

    override suspend fun getPopularManga(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val doc = fetchDocument("$baseUrl/popular")
        val mangas = parseList(doc)
        if (mangas.isEmpty()) throw IOException("Daftar populer kosong / empty popular list — $name")
        return MangasPage(mangas, false)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        searchPage(page, "", FilterList())

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage = searchPage(page, query, filters)

    private suspend fun searchPage(page: Int, query: String, filters: FilterList): MangasPage {
        var excludeCats = 0
        filters.forEach { filter ->
            if (filter is Filter.Group<*>) {
                filter.state.forEach { state ->
                    if (state is CategoryFilter && state.isExcluded()) {
                        excludeCats = excludeCats or state.bit
                    }
                }
            }
        }
        // "other"/"none" are not E-Hentai language tags (live 28 Dec
        // 2026: language:other and language:none = "No hits found",
        // user screenshot Terbaru empty). "other" = translated minus
        // the 15 languages that have their own module; "none" =
        // speechless (no text). Exclusion-only queries are ignored
        // by the site, so "other" needs the translated anchor.
        val languageTerms = when (languageTag) {
            "other" -> "language:translated " +
                "-language:english -language:japanese " +
                "-language:chinese -language:korean " +
                "-language:spanish -language:russian " +
                "-language:portuguese -language:french " +
                "-language:italian -language:thai " +
                "-language:vietnamese -language:german " +
                "-language:polish -language:hungarian " +
                "-language:dutch"
            "none" -> "language:speechless"
            else -> "language:" + languageTag
        }
        val terms = listOf(languageTerms, query.trim())
            .filter { it.isNotBlank() }.joinToString(" ")
        
        val key = "$terms|$excludeCats"
        val url = buildString {
            append(baseUrl).append("/?f_search=")
            append(URLEncoder.encode(terms, "UTF-8"))
            if (excludeCats != 0) append("&f_cats=").append(excludeCats)
            if (page > 1) {
                val cursor = cursors[key]
                    ?: return MangasPage(emptyList(), false)
                append("&next=").append(cursor)
            }
        }
        val doc = fetchDocument(url)
        doc.selectFirst(".searchwarn")?.let { throw IOException(it.text()) }
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            if (page == 1) throw IOException("Tidak ada hasil / no results — $name: $terms")
            return MangasPage(emptyList(), false)
        }
        val next = doc.selectFirst("a#unext")?.attr("href")
            ?.substringAfter("next=", "")?.substringBefore("&")
            ?.takeIf { it.isNotBlank() }
        if (next != null) cursors[key] = next else cursors.remove(key)
        return MangasPage(mangas, next != null)
    }

    private fun parseList(doc: Document): List<SManga> =
        doc.select(".itg > tbody > tr")
            .filter { it.selectFirst("th") == null && it.selectFirst(".itd") == null }
            .mapNotNull { row ->
                val link = row.selectFirst(".gl3c > a, .gl2e > div > a")
                    ?: return@mapNotNull null
                val href = link.attr("href")
                if (!href.contains("/g/")) return@mapNotNull null
                val thumb = row.selectFirst(".gl1e img, .gl2c .glthumb img")
                val title = link.selectFirst(".glink")?.text()
                    ?: thumb?.attr("title")?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = normalizeUrl(href)
                    manga.thumbnail_url = thumb?.let { img ->
                        img.attr("data-src").takeIf { it.startsWith("http") }
                            ?: img.attr("src").takeIf { it.startsWith("http") }
                    }
                    manga.genre = link.select(".gt")
                        .mapNotNull { it.attr("title").substringAfter(":", "").trim()
                            .takeIf { tag -> tag.isNotBlank() } }
                        .distinct().joinToString().takeIf { it.isNotBlank() }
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
        val title = doc.selectFirst("#gn")?.text()
            ?: throw IOException("Galeri tidak ditemukan / gallery not found — ${manga.url}")
        val posted = parsePosted(doc)
        val pages = doc.select("#gdd .gdt2")
            .firstNotNullOfOrNull { PAGES_REGEX.find(it.text())?.groupValues?.get(1) }
        val details = if (fetchDetails) {
            val tags = mutableListOf<String>()
            var author: String? = null
            var artist: String? = null
            doc.select("#taglist tr").forEach { row ->
                val namespace = row.selectFirst(".tc")?.text()?.removeSuffix(":")?.trim()
                val values = row.select("a").map { it.text().trim() }.filter { it.isNotBlank() }
                when (namespace) {
                    "artist" -> artist = values.joinToString().takeIf { it.isNotBlank() }
                    "group" -> author = values.joinToString().takeIf { it.isNotBlank() }
                }
                if (namespace != null && namespace != "language") tags += values
            }
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc.selectFirst("#gd1 div")?.attr("style")
                    ?.let { COVER_REGEX.find(it)?.groupValues?.get(1) }
                    ?: manga.thumbnail_url
                created.author = author ?: artist
                created.artist = artist
                created.genre = (listOfNotNull(
                    doc.selectFirst("#gdc .cs")?.text()?.trim()?.takeIf { it.isNotBlank() },
                ) + tags).distinct().joinToString().takeIf { it.isNotBlank() }
                created.description = listOfNotNull(
                    doc.selectFirst("#gj")?.text()?.trim()?.takeIf { it.isNotBlank() }
                        ?.let { "Judul alternatif: $it" },
                    pages?.let { "$it pages" },
                ).joinToString("\n\n").takeIf { it.isNotBlank() }
                created.status = SManga.COMPLETED
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val self = SChapter.create().also { chapter ->
                chapter.url = manga.url
                chapter.name = if (pages != null) "Gallery ($pages pages)" else "Gallery"
                chapter.chapter_number = 1f
                chapter.date_upload = posted
            }
            val newer = doc.select("#gnd a").mapIndexed { index, link ->
                SChapter.create().also { chapter ->
                    chapter.url = normalizeUrl(link.attr("href"))
                    chapter.name = "v${index + 2}: ${link.text()}"
                    chapter.chapter_number = index + 2f
                    chapter.date_upload = posted
                }
            }
            (newer.reversed() + self).distinctBy { it.url }
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val urls = linkedSetOf<String>()
        var pageIndex = 0
        while (pageIndex < MAX_THUMB_PAGES) {
            val url = if (pageIndex == 0) {
                baseUrl + chapter.url
            } else {
                baseUrl + chapter.url + "?p=" + pageIndex
            }
            val doc = fetchDocument(url)
            val found = doc.select("#gdt a[href*=/s/]")
                .map { it.attr("href") }
                .filter { it.contains("/s/") }
            val before = urls.size
            urls += found
            if (urls.size == before) break
            // Stop when the gallery nav has no ">" next link.
            val hasNext = doc.select("a[onclick=return false]")
                .any { it.text() == ">" }
            if (!hasNext) break
            pageIndex++
        }
        if (urls.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        return urls.sortedBy { it.substringAfterLast("-").toIntOrNull() ?: Int.MAX_VALUE }
            .mapIndexed { index, url -> Page(index, url) }
    }

    override suspend fun getImageUrl(page: Page): String {
        val doc = fetchDocument(page.url)
        val image = doc.selectFirst("#img")?.attr("src")
            ?: throw IOException("Gambar tidak ditemukan / image not found — ${page.url}")
        if (image == "https://ehgt.org/g/509.gif") {
            throw IOException("Kuota halaman E-Hentai habis / exceeded page quota")
        }
        return image
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl)
        return if (path.startsWith("/")) path else "/$path"
    }

    private fun parsePosted(doc: Document): Long {
        val text = doc.select("#gdd .gdt1")
            .firstOrNull { it.text().lowercase(Locale.ROOT) == "posted:" }
            ?.nextElementSibling()?.text()?.trim() ?: return 0L
        return try {
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT)
                .apply { timeZone = TimeZone.getTimeZone("UTC") }
                .parse(text)?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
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
        private const val MAX_THUMB_PAGES = 200
        private val PAGES_REGEX = Regex("""(\d+)\s+pages""")
        private val COVER_REGEX = Regex("""url\((https?://[^)]+)\)""")
        private val CATEGORIES = listOf(
            "Doujinshi" to 2,
            "Manga" to 4,
            "Artist CG" to 8,
            "Game CG" to 16,
            "Western" to 512,
            "Non-H" to 256,
            "Image Set" to 32,
            "Cosplay" to 64,
            "Asian Porn" to 128,
            "Misc" to 1,
        )
    }
}
