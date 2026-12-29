package eu.kanade.tachiyomi.extension.id.indomanhwatr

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
import java.util.Locale

/**
 * IndoManhwa (indomanhwa.com), added 28 Dec 2026 at owner order.
 * Next.js static site (live-proven): homepage card anchors render
 * href="/" but the RSC payload carries the real
 * \"href\":\"/<slug>\",\"children\":\"<title>\" pairs; covers are the
 * card <img alt=title>. Detail /<slug> lists chapters
 * read/<slug>-chapter-N. NOTE: reader URLs currently answer a
 * static-demo/404 page on the site itself (verified 28 Dec 2026),
 * so getPageList surfaces that honestly instead of inventing pages.
 * Catalog routes /all and /list/… 404, /genre/… is a demo stub
 * (live-proven 29 Dec 2026, P7-103): the homepage payload (27 titles)
 * is the whole reachable catalog, client-paged 20/page; search
 * matches all query tokens against title+slug.
 * versionId = 2, own icon.
 */
class IndoManhwa : HttpSource() {
    init { HostLock.verify() }

    override val name = "IndoManhwa"
    override val baseUrl = "https://indomanhwa.com"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    override suspend fun getPopularManga(page: Int): MangasPage = listing(page)
    override suspend fun getLatestUpdates(page: Int): MangasPage = listing(page)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val all = catalog()
        val tokens = query.lowercase(Locale.ROOT)
            .split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() }
        val filtered = if (tokens.isEmpty()) {
            all
        } else {
            all.filter { manga ->
                val haystack = (manga.title + " " + manga.url)
                    .lowercase(Locale.ROOT)
                tokens.all { it in haystack }
            }
        }
        return pageOf(filtered, page)
    }

    private fun pageOf(items: List<SManga>, page: Int): MangasPage {
        val slice = items.drop((page - 1) * PAGE_SIZE).take(PAGE_SIZE)
        return MangasPage(slice, page * PAGE_SIZE < items.size)
    }

    private suspend fun listing(page: Int): MangasPage = pageOf(catalog(), page)

    private suspend fun catalog(): List<SManga> {
        val html = fetchHtml("$baseUrl/")
        val doc = Jsoup.parse(html, baseUrl)
        val covers = doc.select("img[alt]").associate { img ->
            img.attr("alt").trim() to abs(img.attr("data-src").ifBlank { img.attr("src") })
        }
        val mangas = PAYLOAD_REGEX.findAll(html).mapNotNull { match ->
            val slug = match.groupValues[1]
            val title = match.groupValues[2].replace("\\u0026", "&").trim()
            if (slug in RESERVED || title.length < 3) return@mapNotNull null
            SManga.create().apply {
                url = "/$slug"
                this.title = title
                thumbnail_url = covers[title]
            }
        }.distinctBy { it.url }.toList()
        if (mangas.isEmpty()) throw IOException("Daftar kosong / empty list — $baseUrl/")
        return mangas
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
        val chapterList = if (fetchChapters) {
            doc.select("a[href*=-chapter-]").mapNotNull { a ->
                val href = a.attr("href").trim()
                val number = NUMBER_REGEX.find(href)?.groupValues?.get(1)?.toFloatOrNull()
                    ?: return@mapNotNull null
                SChapter.create().apply {
                    url = if (href.startsWith("/")) href else "/$href"
                    name = "Chapter ${formatNumber(number)}"
                    chapter_number = number
                }
            }.distinctBy { it.url }.sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter / no chapters — ${manga.url}")
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val html = fetchHtml(url)
        if (html.contains("DEMO", true) || html.contains("404 Not Found", true)) {
            throw IOException(
                "Halaman baca tidak tersedia di situsnya / reader page " +
                    "unavailable on the site itself — $url",
            )
        }
        val doc = Jsoup.parse(html, url)
        val urls = doc.select("img").mapNotNull { img ->
            abs(img.attr("data-src").ifBlank { img.attr("src") })
        }.filter { img ->
            val lower = img.lowercase(Locale.ROOT)
            !lower.endsWith(".gif") && "logo" !in lower && "banner" !in lower &&
                "avatar" !in lower
        }.distinct()
        if (urls.isEmpty()) throw IOException("Tidak ada halaman gambar / no pages — $url")
        return urls.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    private fun formatNumber(number: Float): String =
        if (number % 1f == 0f) number.toInt().toString() else number.toString()

    private suspend fun fetchHtml(url: String): String {
        val body = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        if (body.isBlank()) throw IOException("Respons kosong / empty response — $url")
        if (body.contains("Just a moment", true) || body.contains("cf-challenge", true)) {
            throw IOException(
                "Cloudflare challenge — buka situs di WebView dulu / " +
                    "open the site in WebView first: $url",
            )
        }
        return body
    }

    private suspend fun fetchDoc(url: String): Document = Jsoup.parse(fetchHtml(url), url)

    private fun abs(url: String?): String? = when {
        url.isNullOrBlank() || url.startsWith("data:") -> null
        url.startsWith("http") -> url
        url.startsWith("//") -> "https:$url"
        url.startsWith("/") -> baseUrl + url
        else -> "$baseUrl/$url"
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private companion object {
        const val PAGE_SIZE = 20
        val PAYLOAD_REGEX = Regex(
            """\\"href\\":\\"/([a-z0-9][a-z0-9-]*)\\",\\"(?:title|children)\\":\\"([^"\\]{3,})\\"""",
        )
        val NUMBER_REGEX = Regex("""-chapter-([\d]+(?:\.[\d]+)?)""", RegexOption.IGNORE_CASE)
        val RESERVED = setOf(
            "dmca", "privacy-policy", "contact-us", "genre", "search",
            "bookmark", "daftar-komik", "komik-populer", "komik-baru",
        )
    }
}
