package eu.kanade.tachiyomi.multisrc.asurascans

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
 * Asura Scans (https://asurascans.com) dedicated parser, 29 Dec 2026.
 *
 * The generic engine reported "Gagal untuk menembus Cloudflare" and
 * 0 chapters on detail while WebView opened the site fine (user
 * screenshot 29 Dec 2026): normal Astro SSR pages carry the
 * Cloudflare challenge-platform beacon, which the generic engine
 * mistook for a challenge. This parser never treats that beacon
 * alone as a challenge; only a real "Just a moment" page errors.
 * Routes verified live 29 Dec 2026 via impit_tls (all HTTP 200):
 *  - Latest: /browse/comics (default sort = latest), Popular:
 *    /browse/comics?sort=popular, search:
 *    /browse/comics?search=<q>; pagination &page=N (20 cards/page,
 *    card = a[href^=/comics/] with cover img alt = title).
 *  - Detail: /comics/<slug>-<token>, h1 title, genre links
 *    /browse?genres=..., chapter links .../chapter/<number>
 *    (13 chapters on the screenshot title).
 *  - Reader: chapter page imgs on cdn.asurascans.com under
 *    /asura-images/chapters/ (30 pages on chapter 1).
 * No User-Agent override: the WebView clearance cookie must stay
 * valid if Cloudflare ever does challenge. versionId = 2,
 * host-locked, own icon.
 */
abstract class AsuraScansSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Asura Scans"
    override val lang = "en"
    override val baseUrl = "https://asurascans.com"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override fun getFilterList(): FilterList = FilterList()

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing("$baseUrl/browse/comics?sort=popular&page=$page", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing("$baseUrl/browse/comics?page=$page", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        return listing("$baseUrl/browse/comics?search=$q&page=$page", page)
    }

    private suspend fun listing(url: String, page: Int): MangasPage {
        val doc = fetchDocument(url)
        val mangas = doc.select("a[href^=/comics/]").mapNotNull { link ->
            val href = link.attr("href").substringBefore("?")
            if (href.contains("/chapter/")) return@mapNotNull null
            val img = link.selectFirst("img") ?: return@mapNotNull null
            val title = img.attr("alt").trim()
            if (title.isBlank()) return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = href.removeSuffix("/")
                manga.thumbnail_url = img.attr("src")
                    .takeIf { it.startsWith("http") }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Tidak ada hasil / no results — $name")
        }
        val hasNext = doc.html().contains("page=${page + 1}")
        return MangasPage(mangas, hasNext)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val title = doc.selectFirst("h1")?.text()?.trim()
            ?: throw IOException(
                "Judul tidak ditemukan / title not found — ${manga.url}",
            )
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc
                    .selectFirst("meta[property=og:image]")
                    ?.attr("content")?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.description = doc
                    .selectFirst("meta[name=description]")
                    ?.attr("content")?.trim()
                    ?.takeIf { it.isNotBlank() }
                created.genre = doc.select("a[href*=/browse?genres=]")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.status = SManga.ONGOING
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select("a[href*=/chapter/]").mapNotNull { link ->
                val href = link.attr("href").substringBefore("?")
                val number = href.substringAfterLast("/chapter/")
                    .toFloatOrNull() ?: return@mapNotNull null
                SChapter.create().also { chapter ->
                    chapter.url = href.removeSuffix("/")
                    chapter.name = "Chapter " +
                        if (number % 1f == 0f) {
                            number.toInt().toString()
                        } else {
                            number.toString()
                        }
                    chapter.chapter_number = number
                    chapter.date_upload = relativeDate(link.text())
                }
            }.distinctBy { it.url }
                .sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        val images = doc.select("img[src*=/asura-images/chapters/]")
            .map { it.attr("src") }
            .filter { it.startsWith("http") }
            .distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka chapter di WebView / open the chapter in " +
                    "WebView: $baseUrl${chapter.url}",
            )
        }
        return images.mapIndexed { index, url -> Page(index, "", url) }
    }

    override suspend fun getImageUrl(page: Page): String = page.imageUrl!!

    private fun relativeDate(text: String): Long {
        val match = RELATIVE_REGEX.find(text) ?: return 0L
        val amount = match.groupValues[1].toLongOrNull() ?: return 0L
        val unitMs = when (match.groupValues[2]) {
            "minute", "minutes" -> 60_000L
            "hour", "hours" -> 3_600_000L
            "day", "days" -> 86_400_000L
            "week", "weeks" -> 604_800_000L
            "month", "months" -> 2_592_000_000L
            else -> return 0L
        }
        return System.currentTimeMillis() - amount * unitMs
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        // Normal pages carry the challenge-platform beacon; only a
        // real interstitial (no site content) is a challenge.
        if (body.contains("<title>Just a moment", true) &&
            !body.contains("/comics/")
        ) {
            throw IOException(
                "Cloudflare meminta verifikasi — buka situs di " +
                    "WebView dulu / open the site in WebView " +
                    "first: $url",
            )
        }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private val RELATIVE_REGEX =
            Regex("""(\d+)\s+(minute|minutes|hour|hours|day|days|week|weeks|month|months)\s+ago""")
    }
}
