package eu.kanade.tachiyomi.multisrc.everiaclubunoriginal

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
 * EveriaClub (unoriginal) (https://www.everiaclub.com)
 * dedicated parser, 28 Dec 2026.
 *
 * User screenshot: Terbaru "no titles parsed", last error
 * HTTP 404 on /series/?page=1. everiaclub.com is a photo-album
 * site, not a manga theme: cards are div.leftp linking
 * /kk<id>b<title> (raw spaces/unicode in the href) with a lazy
 * cover img (data-original on files.pursue.cc, src is a loading
 * placeholder), which neither the generic engine's card
 * selectors nor its anchor fallback match, so every probed
 * listing parsed 0 titles. One request per screen here, no
 * probing.
 *
 * Verified live 28 Dec 2026 via impit_tls:
 *  - Latest: / and /?page=N, 50 div.leftp cards, pagination
 *    ul.pagination a[href*=?page=N]. The site has no popular
 *    listing, so Popular serves the same homepage listing.
 *  - Search: /search.php?keyword=<q>[&page=N] (the site's own
 *    search form), same cards (12 for "Porcha", 50 for
 *    "Cosplay").
 *  - Detail: title in h1, genres .end .tags, photos are
 *    .mainleft img.lazy data-original (15 on the sampled
 *    album; sidebar .mainright img.alazy related covers are
 *    excluded by scoping to .mainleft). One album = one
 *    chapter. Album hrefs carry raw spaces/unicode, so the
 *    stored url is percent-encoded (verified: the encoded
 *    detail URL answers 200).
 * versionId = 2, host-locked, own icon.
 */
abstract class EveriaClubUnoriginalSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "EveriaClub (unoriginal)"
    override val lang = "all"
    override val baseUrl = "https://www.everiaclub.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getPopularManga(page: Int): MangasPage =
        getLatestUpdates(page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing(if (page > 1) "/?page=$page" else "/", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) return getLatestUpdates(page)
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val path = "/search.php?keyword=$encoded" +
            if (page > 1) "&page=$page" else ""
        return listing(path, page, emptyIsError = false)
    }

    private suspend fun listing(
        path: String,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = doc.select("div.leftp").mapNotNull { card ->
            val link = card.selectFirst("p a[href^=/kk]")
                ?: card.selectFirst("a[href^=/kk]")
                ?: return@mapNotNull null
            val title = link.text().trim().takeIf { it.isNotBlank() }
                ?: card.selectFirst("img")?.attr("title")?.trim()
                    ?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = cleanTitle(title)
                manga.url = encodePath(link.attr("href"))
                manga.thumbnail_url = card.selectFirst("img")
                    ?.let { img ->
                        img.attr("data-original")
                            .ifBlank { img.attr("src") }
                    }
                    ?.takeIf { it.startsWith("http") }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $baseUrl$path")
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    // Search results double-encode entities (&#8211; shows
    // literally); normalise the common ones.
    private fun cleanTitle(title: String): String = title
        .replace("&#8211;", "–").replace("&#038;", "&")
        .replace("&amp;", "&").trim()

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.select(".pagination a[href]").any { link ->
            PAGE_REGEX.find(link.attr("href"))?.groupValues?.get(1)
                ?.toIntOrNull()?.let { it > page } == true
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
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Album tidak ditemukan / album not found — ${manga.url}")
        val photos = pageImages(doc)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = cleanTitle(title)
                created.thumbnail_url = photos.firstOrNull()
                    ?: manga.thumbnail_url
                created.description = doc
                    .selectFirst("meta[name=description]")
                    ?.attr("content")?.trim()?.takeIf { it.isNotBlank() }
                created.genre = doc.select(".end .tags")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString()
                    .takeIf { it.isNotBlank() } ?: manga.genre
                created.status = SManga.COMPLETED
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url
                    chapter.name = if (photos.isNotEmpty()) {
                        "Album (${photos.size} photos)"
                    } else {
                        "Album"
                    }
                    chapter.chapter_number = 1f
                    chapter.date_upload = 0L
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val images = pageImages(fetchDocument(url)).distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka album di WebView / open the album in " +
                    "WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    private fun pageImages(doc: Document): List<String> =
        doc.select(".mainleft img.lazy")
            .map { img ->
                img.attr("data-original").ifBlank { img.attr("src") }
            }
            .filter { it.startsWith("http") }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    // Album hrefs are /kk<id>b<title> with raw spaces/unicode;
    // percent-encode everything outside the unreserved/path set
    // so OkHttp accepts the stored url.
    private fun encodePath(href: String): String {
        val path = href.removePrefix(baseUrl).substringBefore("?")
            .let { if (it.startsWith("/")) it else "/$it" }
        val out = StringBuilder()
        for (byte in path.toByteArray(Charsets.UTF_8)) {
            val c = byte.toInt().toChar()
            if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' ||
                c in "-._~!$&'()*+,;=:@/%"
            ) {
                out.append(c)
            } else {
                out.append('%').append(
                    (byte.toInt() and 0xFF).toString(16)
                        .uppercase().padStart(2, '0'),
                )
            }
        }
        return out.toString()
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
