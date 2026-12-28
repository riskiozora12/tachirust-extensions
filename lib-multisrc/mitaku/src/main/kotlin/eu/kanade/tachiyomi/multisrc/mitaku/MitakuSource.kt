package eu.kanade.tachiyomi.multisrc.mitaku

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
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Mitaku (https://mitaku.net) dedicated parser, 28 Dec 2026.
 *
 * User screenshot: post detail filled (title, cover, Cosplayer /
 * Character / Anime info) but 0 chapters. Mitaku is a WordPress
 * cosplay-album site, not a manga theme: a post has no chapter
 * links at all, so the generic engine made no chapter. One post
 * = one "Gallery" chapter here (video-only posts are named as
 * such, like upstream).
 *
 * Selectors/URLs from the upstream Keiyoushi Mitaku source
 * (verified there; mitaku.net is behind a Cloudflare challenge
 * that impit_tls/scrapling_tls/alveria_ringan/cfbypass could not
 * pass from the VM or the phone proxy on 28 Dec 2026, so the
 * real HTML could not be re-fetched here — the user's phone
 * detail screenshot matches this structure):
 *  - Listing: /page/N, cards div.article-container article
 *    (title = first a[title], cover img), next page =
 *    div.wp-pagenavi a.page.larger. WordPress home is newest
 *    first, so Popular and Latest are the same listing
 *    (upstream marks supportsLatest = false).
 *  - Search: /page/N?s=<query>, same cards.
 *  - Detail: article h1, cover meta[property=og:image], genres
 *    span.cat-links a + span.tag-links a, info lines
 *    .entry-content > p ("Cosplayer: ..." becomes the author;
 *    download-gate lines are dropped from the description).
 *  - Reader: a.msacwl-img-link, full image in data-mfp-src
 *    (fallback href).
 * No UA override, so the WebView Cloudflare clearance stays
 * valid for extension requests. versionId = 2, host-locked,
 * own icon.
 */
abstract class MitakuSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Mitaku"
    override val lang = "all"
    override val baseUrl = "https://mitaku.net"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    // WordPress home listing is newest first; no separate
    // popular ranking exists on the site.
    override suspend fun getPopularManga(page: Int): MangasPage =
        listing("/page/$page", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        getPopularManga(page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) return getPopularManga(page)
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        return listing("/page/$page?s=$encoded", page, emptyIsError = false)
    }

    private suspend fun listing(
        path: String,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = doc.select("div.article-container article")
            .mapNotNull { card ->
                val link = card.selectFirst("a[href]")
                    ?: return@mapNotNull null
                val title = link.attr("title").trim()
                    .ifBlank {
                        card.selectFirst("h1, h2, h3")?.text()?.trim()
                            .orEmpty()
                    }
                    .takeIf { it.isNotBlank() } ?: return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = normalizeUrl(link.attr("href"))
                    manga.thumbnail_url = card.selectFirst("img")
                        ?.let { img ->
                            img.attr("data-src")
                                .ifBlank { img.attr("data-original") }
                                .ifBlank { img.attr("src") }
                        }
                        ?.takeIf { it.startsWith("http") }
                }
            }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException(
                "Daftar kosong / empty list — buka di WebView " +
                    "dulu bila Cloudflare menantang / open in " +
                    "WebView first if Cloudflare challenges: " +
                    "$baseUrl$path",
            )
        }
        val hasNext = doc.selectFirst("div.wp-pagenavi a.page.larger") != null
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
        val article = doc.selectFirst("article")
            ?: throw IOException("Post tidak ditemukan / post not found — ${manga.url}")
        val title = article.selectFirst("h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Post tidak ditemukan / post not found — ${manga.url}")
        val infoLines = article.select(".entry-content > p").map { p ->
            p.text().split(":", limit = 2).map { it.trim() }
        }
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc
                    .selectFirst("meta[property=og:image]")
                    ?.attr("content")?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.author = infoLines
                    .firstOrNull { it.firstOrNull() == "Cosplayer" }
                    ?.getOrNull(1)?.takeIf { it.isNotBlank() }
                created.description = infoLines
                    .filter { line ->
                        line.firstOrNull() !in DOWNLOAD_LABELS &&
                            line.joinToString(": ").isNotBlank()
                    }
                    .joinToString("\n") { it.joinToString(": ") }
                    .takeIf { it.isNotBlank() }
                created.genre = article
                    .select("span.cat-links a, span.tag-links a")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }.distinct()
                    .joinToString().takeIf { it.isNotBlank() }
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
                    chapter.name = if (title.endsWith("(Video)")) {
                        "Video saja — tonton di WebView / " +
                            "video-only, watch in WebView"
                    } else {
                        "Gallery"
                    }
                    chapter.chapter_number = 1f
                    chapter.date_upload = parseDate(
                        doc.selectFirst(".entry-date")?.attr("datetime"),
                    )
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val doc = fetchDocument(url)
        val images = doc.select("a.msacwl-img-link")
            .map { element ->
                element.absUrl("data-mfp-src")
                    .ifBlank { element.absUrl("href") }
            }
            .filter { it.startsWith("http") }
            .distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found " +
                    "(post video saja?) — buka di WebView / open " +
                    "in WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl).substringBefore("?")
        return if (path.startsWith("/")) path else "/$path"
    }

    private fun parseDate(text: String?): Long {
        val value = text?.trim()?.takeIf { it.isNotBlank() } ?: return 0L
        for (pattern in DATE_PATTERNS) {
            try {
                return SimpleDateFormat(pattern, Locale.ROOT).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }.parse(value)?.time ?: continue
            } catch (e: Exception) {
                // try the next pattern
            }
        }
        return 0L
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
        if (e.message?.contains("HTTP 403") == true) {
            throw IOException(
                "Cloudflare menantang (HTTP 403) — buka Mitaku " +
                    "di WebView, selesaikan tantangannya, lalu coba " +
                    "lagi / open Mitaku in WebView, pass the " +
                    "challenge, then retry: $url",
                e,
            )
        }
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private val DOWNLOAD_LABELS = setOf("Password Download", "Ouo")
        private val DATE_PATTERNS = listOf(
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd",
        )
    }
}
