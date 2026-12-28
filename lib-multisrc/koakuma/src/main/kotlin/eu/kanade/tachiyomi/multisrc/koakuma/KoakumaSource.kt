package eu.kanade.tachiyomi.multisrc.koakuma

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
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLEncoder
import java.time.Instant

/**
 * Koakuma (https://koakuma.moe) dedicated parser, 28 Dec 2026.
 *
 * User screenshot: Terbaru "no titles parsed". The module used
 * the generic Madara/MangaThemesia engine, but Koakuma is a
 * gallery site: an adult-age page (POST /age sets the
 * __Host-prefs cookie {"adult":true}) in front of
 * article[data-gallery-card] cards linking to /g/<id>, which
 * the generic engine never parses. One request per screen
 * here, no probing.
 *
 * Verified live 28 Dec 2026 via impit_tls through the phone
 * proxy: age page, then homepage with 77 gallery cards
 * (figure a[title] /g/<id>, thumbnail img). /browse, /popular
 * and /g/<id> sit behind Anubis, so detail/reader selectors
 * (#gallery-title, #gallery-tags ul[data-namespace],
 * reader /g/<id>/read/1 a[data-reader-preview][data-src],
 * a[rel=next] pagination) follow the upstream Keiyoushi
 * Koakuma source (Apache-2.0).
 *
 * Anubis guards /browse, /popular, search and /g/<id>, but
 * NOT the homepage (verified live 28 Dec 2026 22:47 WITA:
 * /browse Anubis page, homepage 77 cards with the prefs
 * cookie). So Popular/Latest page 1 fall back to the
 * homepage sections when Anubis answers; detail/search
 * still need the Anubis cookie earned by opening a gallery
 * in WebView (the homepage alone earns none).
 * Anubis and the reader's daily Turnstile clearance are NOT
 * automated. The __Host-prefs adult cookie is merged in a
 * network interceptor (after OkHttp's cookie jar ran), so a
 * clearance cookie earned in WebView is kept, not replaced.
 * If a challenge page comes back anyway, the error says to
 * open the site in WebView once and retry.
 * versionId = 2, host-locked, own icon.
 */
abstract class KoakumaSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Koakuma"
    override val lang = "all"
    override val baseUrl = "https://koakuma.moe"
    override val supportsLatest = true
    override val versionId = 2

    // Merge __Host-prefs into the Cookie header instead of
    // setting it in headersBuilder: an explicit Cookie header
    // would stop OkHttp adding jar cookies (Anubis clearance
    // from WebView). A network interceptor runs after the jar.
    override val client: OkHttpClient by lazy {
        super.client.newBuilder()
            .addNetworkInterceptor(Interceptor { chain ->
                val request = chain.request()
                val existing = request.header("Cookie").orEmpty()
                if (request.url.host != "koakuma.moe" ||
                    "__Host-prefs=" in existing
                ) {
                    chain.proceed(request)
                } else {
                    val merged = listOf(existing, PREFS_COOKIE)
                        .filter { it.isNotBlank() }
                        .joinToString("; ")
                    chain.proceed(
                        request.newBuilder()
                            .header("Cookie", merged)
                            .build(),
                    )
                }
            })
            .build()
    }

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing(paged("/popular", page), page, "popular-title")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing(paged("/browse", page), page, "latest-title")

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) return getLatestUpdates(page)
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            .replace("+", "%20")
        val path = "/browse?q=$encoded" +
            if (page > 1) "&page=$page" else ""
        return listing(path, page, emptyIsError = false)
    }

    private fun paged(path: String, page: Int): String =
        if (page > 1) "$path?page=$page" else path

    private suspend fun listing(
        path: String,
        page: Int,
        homeSection: String? = null,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val doc = try {
            fetchDocument(baseUrl + path)
        } catch (e: VerificationException) {
            // Anubis guards listing routes but not the homepage:
            // serve its Popular / Latest uploads section instead
            // of a dead error screen (page 1 only).
            if (page != 1 || homeSection == null) throw e
            val home = fetchDocument("$baseUrl/")
            val mangas = parseCards(
                home.select(
                    "[aria-labelledby=$homeSection] " +
                        "article[data-gallery-card]",
                ),
            )
            if (mangas.isEmpty()) throw e
            return MangasPage(mangas, false)
        }
        val mangas = parseCards(doc.select("article[data-gallery-card]"))
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $baseUrl$path")
        }
        return MangasPage(mangas, doc.selectFirst("a[rel=next]") != null)
    }

    private fun parseCards(
        cards: org.jsoup.select.Elements,
    ): List<SManga> =
        cards
            .mapNotNull { card ->
                val link = card.selectFirst("figure a[title]")
                    ?: card.selectFirst("h3 a[href^=/g/]")
                    ?: return@mapNotNull null
                val url = normalizeUrl(link.attr("href"))
                if (!GALLERY_REGEX.matches(url)) return@mapNotNull null
                val title = link.attr("title").trim()
                    .ifBlank { link.text().trim() }
                    .takeIf { it.isNotBlank() } ?: return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = url
                    manga.thumbnail_url = card.selectFirst("figure img")
                        ?.attr("src")?.takeIf { it.startsWith("http") }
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
        val title = doc.selectFirst("#gallery-title")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException(
                "Galeri tidak ditemukan / gallery not found — ${manga.url}",
            )
        val tags = doc.select("#gallery-tags ul[data-namespace]")
            .associate { list ->
                list.attr("data-namespace") to list.select("a[title]")
                    .map { it.attr("title").substringAfter(':').trim() }
                    .filter { it.isNotBlank() }
            }
        val pagesText = doc.selectFirst("#gallery-head div[title\$=pages]")
            ?.text()?.trim()
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc
                    .selectFirst(
                        "section[aria-labelledby=gallery-title] > header figure img",
                    )?.attr("src")?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.author = (tags["group"] ?: tags["artist"])
                    ?.joinToString()?.takeIf { it.isNotBlank() }
                created.artist = tags["artist"]?.joinToString()
                    ?.takeIf { it.isNotBlank() }
                created.genre = (
                    listOfNotNull(
                        doc.selectFirst("#gallery-head a[href^=/categories/]")
                            ?.text()?.trim(),
                    ) + listOf("female", "male", "mixed", "tag", "other")
                        .flatMap { tags[it].orEmpty() }
                    ).filter { it.isNotBlank() }.distinct()
                    .joinToString().takeIf { it.isNotBlank() }
                created.description = listOfNotNull(
                    pagesText,
                    tags["language"]?.joinToString()
                        ?.takeIf { it.isNotBlank() }
                        ?.let { "Language: $it" },
                ).joinToString("\n").takeIf { it.isNotBlank() }
                created.status = SManga.COMPLETED
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val count = pagesText?.filter { it.isDigit() }?.toIntOrNull()
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url
                    chapter.name = if (count != null && count > 0) {
                        "Gallery ($count pages)"
                    } else {
                        "Gallery"
                    }
                    chapter.chapter_number = 1f
                    chapter.date_upload = doc
                        .selectFirst("#gallery-head time[datetime]")
                        ?.attr("datetime")
                        ?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
                        ?: 0L
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url + "/read/1"
        val doc = fetchDocument(url)
        if (doc.selectFirst("form[action=/clearance]") != null) {
            throw IOException(
                "Situs minta verifikasi reader / reader clearance " +
                    "required — buka galeri ini di WebView sekali, " +
                    "lalu coba lagi / open this gallery in WebView " +
                    "once, then retry: ${baseUrl + chapter.url}",
            )
        }
        val images = doc.select("a[data-reader-preview][data-src]")
            .map { it.absUrl("data-src") }
            .filter { it.startsWith("http") }
            .distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka galeri di WebView / open the gallery in " +
                    "WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url + "/read/1"

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl).substringBefore("?")
            .trimEnd('/')
        return if (path.startsWith("/")) path else "/$path"
    }

    private suspend fun fetchDocument(url: String): Document {
        val doc = try {
            val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
                .use { it.body.string() }
            Jsoup.parse(body, url)
        } catch (e: IOException) {
            if (e.message?.contains("HTTP 429") == true) {
                throw IOException(
                    "Situs membatasi permintaan (HTTP 429) — tunggu " +
                        "sebentar lalu coba lagi / rate limited, wait " +
                        "and retry: $url",
                    e,
                )
            }
            throw e
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        // Adult-age page or Anubis bot check: never automated.
        // A WebView visit earns the cookies the jar then reuses.
        val title = doc.title()
        if (doc.selectFirst("form[action=/age]") != null ||
            "not a bot" in title
        ) {
            throw VerificationException(
                "Situs minta verifikasi / verification required — " +
                    "buka Koakuma di WebView, ketuk satu galeri " +
                    "sampai halamannya terbuka, lalu kembali dan " +
                    "coba lagi / open Koakuma in WebView, tap a " +
                    "gallery until it loads, then retry: $baseUrl",
            )
        }
        return doc
    }

    private class VerificationException(message: String) :
        IOException(message)

    companion object {
        private val GALLERY_REGEX = Regex("""/g/\d+""")
        // __Host-prefs cookie holding {"adult":true}, base64url.
        private const val PREFS_COOKIE =
            "__Host-prefs=eyJhZHVsdCI6dHJ1ZX0"
    }
}
