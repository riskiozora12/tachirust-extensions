package eu.kanade.tachiyomi.multisrc.arsipbab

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
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.util.Locale

/**
 * Indokomik / Nakaltoon engine (live-proven 28 Dec 2026): root-slug
 * detail pages hold the whole archive on one page. Chapter entries
 * carry data-start page offsets, JSON-LD carries numberOfPages, and
 * page images are sequential /img/img{id}_{page}.webp (first ~60 in
 * HTML, the rest synthesized from the proven pattern; last page of
 * both sample series verified 200 WebP). Listing cards are root-slug
 * anchors with /img/ covers; /populer, homepage latest, search
 * /search?query=. versionId = 2, own icon per site.
 */
abstract class ArsipBabSource(
    override val name: String,
    baseUrl: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val baseUrl: String = baseUrl.trimEnd('/')
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing(if (page == 1) "$baseUrl/populer" else "$baseUrl/populer?page=$page")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing(if (page == 1) "$baseUrl/" else "$baseUrl/?page=$page")

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        if (query.isBlank()) return getPopularManga(page)
        val url = "$baseUrl/search".toHttpUrl().newBuilder()
            .addQueryParameter("query", query.trim())
            .apply { if (page > 1) addQueryParameter("page", page.toString()) }
            .build().toString()
        return listing(url, emptyIsError = false)
    }

    private suspend fun listing(url: String, emptyIsError: Boolean = true): MangasPage {
        val doc = fetchDoc(url)
        val mangas = doc.select("a[href]").mapNotNull { a ->
            val href = a.absUrl("href").ifBlank { a.attr("href") }
            val path = pathOf(href)
            if (!DETAIL_REGEX.matches(path)) return@mapNotNull null
            val img = a.selectFirst("img") ?: return@mapNotNull null
            val cover = abs(img.attr("data-src").ifBlank { img.attr("src") })
                ?: return@mapNotNull null
            if ("/img/" !in cover) return@mapNotNull null
            val title = img.attr("alt").trim().ifBlank { null }
                ?: a.text().lines().map { it.trim() }
                    .firstOrNull { it.length > 2 && !it.contains("bab", true) }
                ?: return@mapNotNull null
            SManga.create().apply {
                this.url = path
                this.title = title.replace(Regex("""\s+\d+\s*bab$""", RegexOption.IGNORE_CASE), "")
                thumbnail_url = cover
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $url")
        }
        val hasNext = mangas.isNotEmpty() && doc.select("a[href]").any {
            val href = it.attr("href")
            href.contains("page=") || it.text().contains("berikutnya", true)
        }
        return MangasPage(mangas, hasNext)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDoc(baseUrl + manga.url)
        val details = if (fetchDetails) {
            SManga.create().apply {
                url = manga.url
                title = doc.selectFirst("h1")?.text()?.trim()?.ifBlank { null } ?: manga.title
                thumbnail_url = abs(doc.selectFirst("meta[property=og:image]")?.attr("content"))
                    ?: manga.thumbnail_url
                author = doc.select("a[href*=/author/]").firstOrNull()?.text()?.trim()
                    ?.ifBlank { null }
                description = doc.selectFirst("meta[name=description]")?.attr("content")
                    ?.trim()?.ifBlank { null }
                genre = doc.select("a[href*=/genre/]").map { it.text().trim() }
                    .filter { it.isNotBlank() && it.length < 40 }.distinct()
                    .joinToString().ifBlank { null }
                val body = doc.body()?.text()?.lowercase(Locale.ROOT).orEmpty()
                status = when {
                    "completed" in body || "tamat" in body -> SManga.COMPLETED
                    "ongoing" in body || "berjalan" in body -> SManga.ONGOING
                    "hiatus" in body -> SManga.ON_HIATUS
                    else -> SManga.UNKNOWN
                }
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) parseChapters(doc, manga) else chapters
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter / no chapters — ${manga.url}")
        }
        return SMangaUpdate(details, chapterList)
    }

    private fun parseChapters(doc: Document, manga: SManga): List<SChapter> {
        // data-start = index of the chapter's first page in the
        // sequential /img/img{id}_{page}.webp run.
        val starts = doc.select("[data-start]").mapNotNull { el ->
            val start = el.attr("data-start").toIntOrNull() ?: return@mapNotNull null
            val label = el.text().trim()
            val number = NUMBER_REGEX.find(label)?.groupValues?.get(1)?.toFloatOrNull()
                ?: return@mapNotNull null
            Triple(start, number, label)
        }.distinctBy { it.first }.sortedBy { it.first }
        if (starts.isEmpty()) return emptyList()
        val total = totalPages(doc)
        return starts.mapIndexed { index, (start, number, label) ->
            val end = starts.getOrNull(index + 1)?.first ?: total
            SChapter.create().apply {
                // start/end ride in the URL so the reader needs no
                // second detail fetch to slice its pages.
                url = "${manga.url}#bab-$start-$end"
                name = Regex("""Chapter\s*[\d.]+""", RegexOption.IGNORE_CASE)
                    .find(label)?.value ?: "Chapter ${formatNumber(number)}"
                chapter_number = number
            }
        }.sortedByDescending { it.chapter_number }
    }

    private fun totalPages(doc: Document): Int =
        TOTAL_REGEX.find(doc.html())?.groupValues?.get(1)?.toIntOrNull() ?: 0

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val slug = chapter.url.substringBefore('#')
        val range = RANGE_REGEX.find(chapter.url)
        val doc = fetchDoc(baseUrl + slug)
        val cover = abs(doc.selectFirst("meta[property=og:image]")?.attr("content"))
            ?: doc.select("img[src*=/img/]").firstOrNull()?.absUrl("src")
            ?: throw IOException("Cover tidak ditemukan / no cover — $slug")
        val match = IMG_REGEX.find(cover)
            ?: throw IOException("Pola gambar tidak dikenal / unknown image pattern — $cover")
        val prefix = match.groupValues[1]
        val total = totalPages(doc)
        val start = range?.groupValues?.get(1)?.toIntOrNull() ?: 0
        var end = range?.groupValues?.get(2)?.toIntOrNull() ?: total
        if (end <= start) end = total
        if (end <= start) throw IOException("Tidak ada halaman / no pages — ${chapter.url}")
        return (start until end).mapIndexed { index, page ->
            Page(index, getChapterUrl(chapter), "$prefix$page.webp")
        }
    }

    private fun formatNumber(number: Float): String =
        if (number % 1f == 0f) number.toInt().toString() else number.toString()

    private suspend fun fetchDoc(url: String): Document {
        val body = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        if (body.isBlank()) throw IOException("Respons kosong / empty response — $url")
        if (body.contains("<title>Just a moment", true) || body.contains("cf-challenge", true)) {
            throw IOException(
                "Cloudflare challenge — buka situs di WebView dulu / " +
                    "open the site in WebView first: $url",
            )
        }
        return Jsoup.parse(body, url)
    }

    private fun abs(url: String?): String? = when {
        url.isNullOrBlank() -> null
        url.startsWith("http") -> url
        url.startsWith("//") -> "https:$url"
        url.startsWith("/") -> baseUrl + url
        else -> "$baseUrl/$url"
    }

    private fun pathOf(href: String): String =
        href.removePrefix(baseUrl).substringBefore('#').substringBefore('?')
            .let { if (it.startsWith("/")) it else "/$it" }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private companion object {
        val DETAIL_REGEX = Regex("""/[a-z0-9][a-z0-9-]{2,}""")
        val NUMBER_REGEX = Regex("""(?:chapter|bab)\s*([\d]+(?:\.[\d]+)?)""", RegexOption.IGNORE_CASE)
        val TOTAL_REGEX = Regex(""""numberOfPages"\s*:\s*"?(\d+)""")
        val RANGE_REGEX = Regex("""#bab-(\d+)-(\d+)""")
        val IMG_REGEX = Regex("""^(.*/img/img\d+_)\d+\.webp$""")
    }
}
