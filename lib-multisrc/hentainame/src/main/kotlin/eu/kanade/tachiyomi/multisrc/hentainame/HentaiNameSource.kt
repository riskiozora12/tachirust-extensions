package eu.kanade.tachiyomi.multisrc.hentainame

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
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Hentai.name (https://www.hentai.name) dedicated parser,
 * 28 Dec 2026.
 *
 * The all-languages batch pointed the all module at the generic
 * engine, which probes Madara/MangaThemesia URLs; Terbaru and
 * Jelajahi showed a single "Last Searches" card with no cover
 * (user screenshot 28 Dec 2026). Markup verified live the same
 * day via the phone proxy with a mobile UA (/new/ answered 200;
 * VM egress, impit, Scrapling, Alveria and cfbypass all hit
 * Cloudflare on the homepage):
 *  - Cards: div.gallery, a.cover href /g/<id>/ (trailing slash
 *    required, without it the site answers 404), .caption title,
 *    cover img poster_1.webp (50 cards/page).
 *  - Latest/popular: galleries are only listed by date, so both
 *    use /new/?p=N; next page is a.next.
 *  - Search: /search/<query-with-dashes>/?sort=popular&p=N
 *    (the site's own search form; whitespace becomes dashes).
 *  - Detail: #bigcontainer, h1 title, #cover img poster.webp,
 *    #info .field-name rows (Parodies/Tags/Artists/Groups/
 *    Languages/Categories, values in .tags a minus the count),
 *    "N pages", upload date in #info time (ISO text).
 *  - Reader: one gallery = one chapter; page images live next
 *    to the cover as <cover-dir>/<n>.webp for n=1..N (1.webp
 *    and the last page of a 31-page gallery verified HTTP 200).
 * No desktop UA override: the app/WebView mobile UA stays, so
 * any Cloudflare clearance from WebView remains valid.
 * versionId = 2, host-locked, own icon.
 */
abstract class HentaiNameSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Hentai.name"
    override val lang = "all"
    override val baseUrl = "https://www.hentai.name"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    override suspend fun getPopularManga(page: Int): MangasPage =
        listPage("/new/?p=$page", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listPage("/new/?p=$page", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val slug = query.trim().lowercase(Locale.ROOT)
            .replace(WHITESPACE, "-")
        if (slug.isBlank()) return getLatestUpdates(page)
        val encoded = URLEncoder.encode(slug, "UTF-8")
            .replace("+", "-")
        return listPage("/search/$encoded/?sort=popular&p=$page", page)
    }

    private suspend fun listPage(path: String, page: Int): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException(
                    "Tidak ada judul / no titles — $name: $path. " +
                        "Buka situs di WebView dulu bila Cloudflare " +
                        "menantang / open the site in WebView first " +
                        "if Cloudflare challenges: $baseUrl",
                )
            }
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, doc.selectFirst("a.next") != null)
    }

    private fun parseList(doc: Document): List<SManga> =
        doc.select("div.gallery").mapNotNull { card ->
            val href = card.selectFirst("a.cover")?.attr("href")
                ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val title = card.selectFirst(".caption")?.text()?.trim()
                ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(href)
                manga.thumbnail_url = card.selectFirst("img")
                    ?.imgUrl()
            }
        }.distinctBy { it.url }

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
        val info = doc.selectFirst("#bigcontainer")
            ?: throw IOException(
                "Galeri tidak ditemukan / gallery not found — ${manga.url}",
            )
        val title = info.selectFirst("h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException(
                "Galeri tidak ditemukan / gallery not found — ${manga.url}",
            )
        val pages = totalPages(info)
        val details = if (fetchDetails) {
            val tags = mutableListOf<String>()
            var author: String? = null
            var artist: String? = null
            info.select("#info .field-name").forEach { row ->
                val label = row.ownText().removeSuffix(":").trim()
                val values = row.select(".tags a").map { link ->
                    link.clone().also {
                        it.select(".count").remove()
                    }.text().trim()
                }.filter { it.isNotBlank() }
                when (label) {
                    "Artists" -> artist = values.joinToString()
                        .takeIf { it.isNotBlank() }
                    "Groups" -> author = values.joinToString()
                        .takeIf { it.isNotBlank() }
                }
                if (label != "Languages" && label != "Language") {
                    tags += values
                }
            }
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = info.selectFirst("#cover img")
                    ?.imgUrl() ?: manga.thumbnail_url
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
                    chapter.date_upload = uploadDate(info)
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        val info = doc.selectFirst("#bigcontainer") ?: doc
        val cover = info.selectFirst("#cover img")?.imgUrl()
        val pages = totalPages(info)
        if (cover.isNullOrBlank() || pages == null || pages <= 0) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — ${chapter.url}",
            )
        }
        val dir = cover.substringBeforeLast('/')
        return (1..pages).map { i ->
            Page(i - 1, baseUrl + chapter.url, "$dir/$i.webp")
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private fun totalPages(info: Element): Int? =
        PAGES_REGEX.find(info.selectFirst("#info")?.text() ?: info.text())
            ?.groupValues?.get(1)?.toIntOrNull()

    private fun uploadDate(info: Element): Long {
        val text = info.selectFirst("#info time")?.text()?.trim()
            ?: return 0L
        return try {
            SimpleDateFormat("yyyy-MM-dd", Locale.US)
                .parse(text)?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    private fun Element.imgUrl(): String? =
        listOf("data-cfsrc", "data-src", "data-lazy-src", "src")
            .firstNotNullOfOrNull { attr ->
                attr(attr).takeIf { it.isNotBlank() }
                    ?.let { absoluteUrl(it) }
            }

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl)
        val withSlash = if (path.startsWith("/")) path else "/$path"
        return if (withSlash.endsWith("/")) withSlash else "$withSlash/"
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
        private val PAGES_REGEX = Regex("""(\d+)\s+pages?""")
        private val WHITESPACE = Regex("""\s+""")
    }
}
