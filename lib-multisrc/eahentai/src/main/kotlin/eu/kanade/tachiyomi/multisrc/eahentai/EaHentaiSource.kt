package eu.kanade.tachiyomi.multisrc.eahentai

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
 * EAHentai (https://eahentai.com) dedicated parser, 29 Dec 2026.
 *
 * User screenshot 06:10 WITA: Terbaru empty, the generic engine
 * probed WordPress-style URLs and ended at /series/?page=1 404.
 * The site is a Next.js gallery site (upstream Keiyoushi has a
 * dedicated EAHentai source), verified live 29 Dec 2026 via
 * impit_tls through the phone proxy (VM egress timed out):
 *  - Cards: a[aria-label][href=/a/<id>] with the title in
 *    aria-label and cover i.eahentai.com/.../thumbnail/image1t.jpg.
 *  - Latest: /latest?p=N (42 cards, pagination to p=1524).
 *    The site exposes no popular listing (search orderby other
 *    than date_desc falls back to relevance and needs a query),
 *    so Popular uses the Latest route.
 *  - Search: /search?type=gallery&q=<q>&p=N&orderby=date_desc
 *    (q=maid: 42 cards, 45 pages).
 *  - Detail: /a/<id> h1 title, og:image cover, "75 Pages",
 *    /artist/<slug>, /parody/<slug>, tag links /search?q=<tag>.
 *    One gallery is one chapter.
 *  - Reader: full pages are sequential
 *    i.eahentai.com/file/ea-gallery/galleries/<hash>/image<N>.webp
 *    (image75 HTTP 200 WebP, image76 404 for the 75-page sample);
 *    hash and page count come from the detail page.
 * No desktop UA override: the app/WebView mobile UA stays, so a
 * WebView clearance cookie remains valid.
 * versionId = 2, host-locked, own icon.
 */
open class EaHentaiSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "EAHentai"
    override val baseUrl = "https://eahentai.com"
    override val lang = "en"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing("$baseUrl/latest?p=$page", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing("$baseUrl/latest?p=$page", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        return if (q.isEmpty()) {
            listing("$baseUrl/latest?p=$page", page)
        } else {
            listing(
                "$baseUrl/search?type=gallery&q=$q&p=$page" +
                    "&orderby=date_desc",
                page,
            )
        }
    }

    private suspend fun listing(url: String, page: Int): MangasPage {
        val doc = fetchDoc(url)
        val mangas = doc.select("a[aria-label][href^=/a/]")
            .mapNotNull { card ->
                val href = card.attr("href")
                if (!href.matches(Regex("""/a/\d+"""))) {
                    return@mapNotNull null
                }
                val title = card.attr("aria-label").trim()
                if (title.isEmpty()) return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = href
                    manga.thumbnail_url = card.selectFirst("img")
                        ?.attr("abs:src")?.ifEmpty { null }
                }
            }
            .distinctBy { it.url }
        if (mangas.isEmpty() && page == 1) {
            throw IOException(
                "Tidak ada judul ditemukan / no titles parsed — " +
                    "buka di WebView: $url",
            )
        }
        val hasNext = doc.select("a[href*=\"p=${page + 1}\"]")
            .isNotEmpty()
        return MangasPage(mangas, hasNext)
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
        val doc = fetchDoc(baseUrl + manga.url)
        val pageCount = pageCountOf(doc)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = doc.selectFirst("h1")?.text()?.trim()
                    ?.ifEmpty { null } ?: manga.title
                created.thumbnail_url = doc
                    .selectFirst("meta[property=og:image]")
                    ?.attr("content")?.ifEmpty { null }
                    ?: manga.thumbnail_url
                created.artist = doc
                    .selectFirst("a[href^=/artist/]")?.text()?.trim()
                    ?.ifEmpty { null }
                created.author = created.artist
                val genres = mutableListOf<String>()
                doc.selectFirst("a[href^=/parody/]")?.text()?.trim()
                    ?.ifEmpty { null }?.let { genres += it }
                genres += doc.select("a[href^=\"/search?p=1&q=\"]")
                    .map { it.text().trim() }
                    .filter { it.isNotEmpty() }
                created.genre = genres.distinct()
                    .joinToString(", ").ifEmpty { null }
                created.description = pageCount?.let { "$it pages" }
                created.status = SManga.COMPLETED
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url
                    chapter.name = pageCount?.let { "Gallery ($it pages)" }
                        ?: "Gallery"
                    chapter.chapter_number = 1f
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDoc(baseUrl + chapter.url)
        val cover = doc.selectFirst("meta[property=og:image]")
            ?.attr("content").orEmpty()
        // .../galleries/<hash>/thumbnail/image1t.jpg
        val hash = Regex("""/galleries/([a-f0-9]+)/""")
            .find(cover)?.groupValues?.get(1)
        val pageCount = pageCountOf(doc)
        if (hash.isNullOrEmpty() || pageCount == null || pageCount < 1) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "buka di WebView: " + baseUrl + chapter.url,
            )
        }
        return (1..pageCount).map { number ->
            Page(
                number - 1,
                baseUrl + chapter.url,
                "https://i.eahentai.com/file/ea-gallery/galleries/" +
                    "$hash/image$number.webp",
            )
        }
    }

    private fun pageCountOf(doc: Document): Int? {
        val text = doc.body()?.text().orEmpty()
        return Regex("""Preview\s+(\d+)\s+pages""")
            .find(text)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("""(\d[\d,]*)\s+Pages""")
                .find(text)?.groupValues?.get(1)
                ?.replace(",", "")?.toIntOrNull()
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private suspend fun fetchDoc(url: String): Document = try {
        val body = client.newCall(GET(url, headers))
            .awaitSuccessRetry().use { it.body.string() }
        if (body.contains("Just a moment") &&
            !body.contains("aria-label")
        ) {
            throw IOException(
                "Situs minta verifikasi / verification required — " +
                    "buka di WebView: $url",
            )
        }
        Jsoup.parse(body, baseUrl)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException(
            "HTTP gagal / request failed: ${e.message} — $url", e,
        )
    }
}
