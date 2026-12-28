package eu.kanade.tachiyomi.multisrc.simplycosplay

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

/**
 * Simply Cosplay (https://www.simply-cosplay.com) dedicated
 * parser, 28 Dec 2026.
 *
 * User screenshot: detail "Chainsaw Man" loaded with cover and
 * description but "0 bab / Tidak ada bab yang ditemukan". The
 * site is a Next.js photo-set gallery, not a manga theme: sets
 * are a.th cards linking /sets/<slug>, while the generic engine
 * matched /series/<slug> collection pages, which contain set
 * cards but no chapter anchors. One request per screen here,
 * no probing.
 *
 * Verified live 28 Dec 2026 via phone proxy (VM egress times
 * out on this host; root 308-redirects to /web):
 *  - Latest: /sets?page=N, 24 cards, page links to 4.
 *  - Popular: /sets?sort=hot&page=N, 24 cards.
 *  - Search: /search?q=<query> (form action), 1 card for
 *    "makima"; no pagination (page=2 is 404), so one page.
 *  - Detail: h1 "<Character> · <title>", og:image 1440w,
 *    meta description, /personas/ author, /tags/ +
 *    /characters/ + /series/ genre links, one set = one
 *    chapter "Album (N photos)".
 *  - Reader: thumbnails img[alt^="Image "] with srcset up to
 *    1440w (8 photos on the sampled set); related-set cards
 *    use different alt text, so they never leak in.
 *  - Old library entries pointing at /series/, /characters/,
 *    /personas/ or /tags/ collections keep working: their set
 *    cards become the chapter list.
 * versionId = 2, host-locked, own icon.
 */
abstract class SimplyCosplaySource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Simply Cosplay"
    override val lang = "all"
    override val baseUrl = "https://www.simply-cosplay.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing("/sets?sort=hot&page=$page", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing("/sets?page=$page", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) return getLatestUpdates(page)
        if (page > 1) return MangasPage(emptyList(), false)
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            .replace("+", "%20")
        return listing("/search?q=$encoded", page, emptyIsError = false)
    }

    private suspend fun listing(
        path: String,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = setCards(doc)
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $baseUrl$path")
        }
        val hasNext = !path.startsWith("/search") &&
            doc.select("a[href*=page=]").any { link ->
                PAGE_REGEX.find(link.attr("href"))?.groupValues?.get(1)
                    ?.toIntOrNull()?.let { it > page } == true
            }
        return MangasPage(mangas, hasNext)
    }

    private fun setCards(doc: Document): List<SManga> =
        doc.select("a.th[href^=/sets/]").mapNotNull { card ->
            val url = normalizeUrl(card.attr("href"))
            val title = card.selectFirst("h3")?.text()?.trim()
                ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = url
                manga.thumbnail_url = card.selectFirst(".im img, img")
                    ?.let { img -> largestSrcset(img) }
                manga.author = card.selectFirst(".who .nm")?.text()
                    ?.trim()?.takeIf { it.isNotBlank() }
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
        val isSet = manga.url.startsWith("/sets/")
        val title = doc.selectFirst("h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[property=og:title]")
                ?.attr("content")?.substringBefore(" | ")?.trim()
                ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Set tidak ditemukan / set not found — ${manga.url}")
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
                    ?.attr("content")?.trim()?.takeIf { it.isNotBlank() }
                created.author = doc.select("a[href^=/personas/]")
                    .map { it.text().trim() }
                    .firstOrNull { it.isNotBlank() && it != "View channel" }
                    ?: manga.author
                created.genre = doc.select(
                    "a[href^=/tags/], a[href^=/characters/], a[href^=/series/]",
                ).map { it.text().trim() }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString().takeIf { it.isNotBlank() }
                created.status = SManga.COMPLETED
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            if (isSet) {
                val photos = albumImages(doc).size
                listOf(
                    SChapter.create().also { chapter ->
                        chapter.url = manga.url
                        chapter.name = if (photos > 0) {
                            "Album ($photos photos)"
                        } else {
                            "Album"
                        }
                        chapter.chapter_number = 1f
                        chapter.date_upload = 0L
                    },
                )
            } else {
                // Old collection entry (/series/ etc.): each set
                // card is a chapter.
                setCards(doc).mapIndexed { index, set ->
                    SChapter.create().also { chapter ->
                        chapter.url = set.url
                        chapter.name = set.title
                        chapter.chapter_number = (index + 1).toFloat()
                        chapter.date_upload = 0L
                    }
                }
            }
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val images = albumImages(fetchDocument(url)).distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka set di WebView / open the set in " +
                    "WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    private fun albumImages(doc: Document): List<String> =
        doc.select("img[alt^=Image ]")
            .mapNotNull { img -> largestSrcset(img) }
            .filter { it.startsWith("http") }

    /** Largest srcset candidate (1440w), else src upgraded. */
    private fun largestSrcset(img: Element): String? {
        val srcset = img.attr("srcset").ifBlank { img.attr("srcSet") }
        val best = srcset.split(",")
            .map { it.trim().split(Regex("\\s+")) }
            .filter { it.isNotEmpty() && it[0].startsWith("http") }
            .maxByOrNull { parts ->
                parts.getOrNull(1)?.removeSuffix("w")?.toIntOrNull() ?: 0
            }?.firstOrNull()
        return best ?: img.attr("src").takeIf { it.startsWith("http") }
            ?.replace("-480.webp", "-960.webp")
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl).substringBefore("?")
        return if (path.startsWith("/")) path else "/$path"
    }

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        if (e.message?.contains("HTTP 429") == true) {
            throw IOException(
                "Situs membatasi permintaan (HTTP 429) — tunggu " +
                    "sebentar lalu coba lagi / rate limited, wait and " +
                    "retry: $url",
                e,
            )
        }
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private val PAGE_REGEX = Regex("""[?&]page=(\d+)""")
    }
}
