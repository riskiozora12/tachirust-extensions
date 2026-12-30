package eu.kanade.tachiyomi.multisrc.pururin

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
 * Pururin (https://pururin.me) dedicated parser, 28 Dec 2026.
 *
 * The all-languages batch pointed the 3 modules (all/en/ja) at
 * the generic engine, which picked a chapter link from another
 * gallery on the detail page, so the reader reported "no page
 * images found" (user screenshot 28 Dec 2026, "The Price of
 * Sin"). Markup verified live the same day via impit_tls
 * through the phone proxy (VM egress times out on this host):
 *  - Cards: a.card-gallery href /gallery/<id>/<slug>, cover
 *    img.card-img-top https://i.pururin.me/<hash>/cover.jpg,
 *    title .meta .title h2 (20-25 cards/page). Related-gallery
 *    sidebars are not card-gallery, so they never leak in.
 *  - Latest: /browse/tags/language/<id>/<name>?page=N newest
 *    first (site languages are only english 13010 and
 *    japanese 13011, matching the module languages); "all"
 *    uses the homepage /?page=N.
 *  - Popular: same language path with sort=most-popular;
 *    "all" uses /browse?sort=most-popular&page=N.
 *  - Search: /search?q=<query>&page=N (site search form;
 *    global, no per-language flag verified).
 *  - Detail: h1 span[itemprop=name], img.cover cover.jpg,
 *    tag links /browse/tags/<kind>/<id>/<slug> (artist/circle/
 *    parody/content/language/...), span[itemprop=numberOfPages].
 *  - Reader: one gallery = one chapter; detail embeds every
 *    thumb <cover-dir>/<n>t.jpg and /read/<id>/01/<slug> serves
 *    <cover-dir>/1.jpg, so page URLs are synthesized as
 *    <cover-dir>/<i>.jpg for i=1..N (102.jpg of the 102-page
 *    screenshot gallery verified HTTP 200).
 * No desktop UA override: the app/WebView mobile UA stays.
 * versionId = 2, host-locked, own icon per module.
 */
abstract class PururinSource(
    override val lang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "Pururin"
    override val baseUrl = "https://pururin.me"
    override val supportsLatest = true
    override val versionId = 2

    private val languagePath: String? = LANGUAGE_PATHS[lang]

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    override suspend fun getPopularManga(page: Int): MangasPage {
        val language = languagePath
        val path = if (language != null) {
            "/browse/tags/language/$language?sort=most-popular&page=$page"
        } else {
            "/browse?sort=most-popular&page=$page"
        }
        return listPage(path, page)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val language = languagePath
            ?: return listPage(if (page <= 1) "/" else "/?page=$page", page)
        return listPage(
            "/browse/tags/language/$language?page=$page", page,
        )
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) return getLatestUpdates(page)
        val url = "$baseUrl/search?q=" +
            URLEncoder.encode(query.trim(), "UTF-8") +
            "&page=$page"
        val doc = fetchDocument(url)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException(
                    "Tidak ada hasil / no results — $name: $query",
                )
            }
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private suspend fun listPage(path: String, page: Int): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException(
                    "Daftar kosong / empty list — $name: $path",
                )
            }
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private fun parseList(doc: Document): List<SManga> =
        doc.select("a.card-gallery[href*=/gallery/]")
            .mapNotNull { card ->
                val href = card.attr("href").takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                val title = card.selectFirst(".meta .title h2")
                    ?.text()?.trim()?.takeIf { it.isNotBlank() }
                    ?: card.attr("title").trim()
                        .takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = normalizeUrl(href)
                    manga.thumbnail_url = card
                        .selectFirst("img.card-img-top")
                        ?.attr("src")?.let { absoluteUrl(it) }
                }
            }.distinctBy { it.url }

    private fun hasNextPage(doc: Document, page: Int): Boolean {
        val lastPage = doc.selectFirst(".row-gallery")
            ?.attr("data-last-page")?.toIntOrNull()
        if (lastPage != null) return page < lastPage
        return doc.select("link[rel=next]").isNotEmpty()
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
        val doc = fetchDocument(baseUrl + manga.url)
        val title = doc.selectFirst("h1 span[itemprop=name]")
            ?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("h1")?.text()?.trim()
                ?.takeIf { it.isNotBlank() }
            ?: throw IOException(
                "Galeri tidak ditemukan / gallery not found — ${manga.url}",
            )
        val pages = doc.selectFirst("span[itemprop=numberOfPages]")
            ?.text()?.trim()?.toIntOrNull()
        val details = if (fetchDetails) {
            val tags = mutableListOf<String>()
            var artist: String? = null
            doc.select("a[href*=/browse/tags/]").forEach { link ->
                val kind = TAG_KIND_REGEX.find(link.attr("href"))
                    ?.groupValues?.get(1) ?: return@forEach
                val value = link.text().trim()
                if (value.isBlank()) return@forEach
                when (kind) {
                    "artist" -> artist = value
                    "language", "scanlator", "uploader",
                    "convention", "collection" -> Unit
                    else -> tags += value
                }
            }
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc.selectFirst("img.cover")
                    ?.attr("src")?.let { absoluteUrl(it) }
                    ?: manga.thumbnail_url
                created.author = artist
                created.artist = artist
                created.genre = tags.distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.description = doc
                    .selectFirst("meta[name=description]")
                    ?.attr("content")?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?: pages?.let { "$it pages" }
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
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        val pages = doc.selectFirst("span[itemprop=numberOfPages]")
            ?.text()?.trim()?.toIntOrNull()
        val cover = doc.selectFirst("img.cover")?.attr("src")
            ?.let { absoluteUrl(it) }
        // .../<hash>/cover.jpg -> .../<hash>/<i>.jpg full pages;
        // detail thumbs are <i>t.jpg in the same directory.
        val dir = cover?.substringBeforeLast('/', "")
            ?.takeIf { it.isNotBlank() }
        // Gelombang 2: detail memuat semua thumb asli (203/203);
        // parse itu utama, sintesis cover-dir hanya fallback.
        val thumbImages = doc.select("img[src*=/][src$='t.jpg']")
                .mapNotNull { img ->
                    img.attr("src").takeIf { it.isNotBlank() }
                        ?.let { absoluteUrl(it) }
                        ?.let { thumb ->
                            THUMB_REGEX.find(thumb)?.let { match ->
                                match.groupValues[1] +
                                    match.groupValues[2] + ".jpg"
                            }
                        }
                }.distinct()
        val images = when {
            thumbImages.isNotEmpty() &&
                (pages == null || thumbImages.size >= pages) -> thumbImages
            dir != null && pages != null && pages > 0 ->
                (1..pages).map { i -> "$dir/$i.jpg" }
            else -> doc.select("img[src*=/][src$='t.jpg']")
                .mapNotNull { img ->
                    img.attr("src").takeIf { it.isNotBlank() }
                        ?.let { absoluteUrl(it) }
                        ?.let { thumb ->
                            THUMB_REGEX.find(thumb)?.let { match ->
                                match.groupValues[1] +
                                    match.groupValues[2] + ".jpg"
                            }
                        }
                }.distinct()
        }
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — ${chapter.url}",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, baseUrl + chapter.url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl)
        return if (path.startsWith("/")) path else "/$path"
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
        throw IOException(
            "HTTP gagal / request failed: ${e.message} — $url", e,
        )
    }

    companion object {
        private val TAG_KIND_REGEX =
            Regex("""/browse/tags/([a-z]+)/""")
        private val THUMB_REGEX = Regex("""^(.*/)(\d+)t\.jpg$""")

        // Module lang -> pururin.me language tag path (verified
        // live 28 Dec 2026; the site has only these two).
        // "all" has no entry on purpose.
        private val LANGUAGE_PATHS = mapOf(
            "en" to "13010/english",
            "ja" to "13011/japanese",
        )
    }
}
