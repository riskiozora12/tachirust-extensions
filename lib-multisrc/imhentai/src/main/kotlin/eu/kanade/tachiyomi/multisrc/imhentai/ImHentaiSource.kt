package eu.kanade.tachiyomi.multisrc.imhentai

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
 * IMHentai (https://imhentai.xxx) dedicated parser, 28 Dec 2026.
 *
 * The all-languages batch pointed the 8 modules at the generic
 * engine, which took each card's category link as the title and
 * the language flag as the cover, so Terbaru/Jelajahi showed
 * "Doujinshi" titles with flag covers (user screenshot
 * 28 Dec 2026). Markup verified live the same day via
 * scrapling_tls through the phone proxy (VM egress times out;
 * plain fetch gets a Cloudflare challenge):
 *  - Cards: .thumb, real title h2.gallery_title a href
 *    /gallery/<id>/, cover .inner_thumb img.lazy data-src
 *    https://mNN.imhentai.xxx/<...>/thumb.jpg (20 cards/page).
 *  - Popular: /popular?page=N (site sort pp).
 *  - Latest: /language/<name>/?page=N newest first; site
 *    languages english/japanese/spanish/french/korean/german/
 *    russian match the module languages. "all" falls back to
 *    the homepage /?page=N.
 *  - Search: /search/?key=<query> plus per-language flags
 *    en/jp/es/fr/kr/de/ru (1 = include, 0 = exclude; verified
 *    live: key=maid with en=1 and the rest 0 returns English
 *    cards only).
 *  - Detail: h1 title, .left_cover img.lazy cover.jpg,
 *    .galleries_info rows (Parodies/Languages/Category/Artists/
 *    Groups/Tags, values in a.tag minus the .badge count),
 *    "Pages: N".
 *  - Reader: one gallery = one chapter; detail embeds only the
 *    first 10 thumbs (.gthumb img data-src .../<n>t.jpg), so
 *    page URLs are synthesized as <base>/<i>.jpg for i=1..N
 *    from the first thumb (37.jpg of a 37-page gallery verified
 *    HTTP 200).
 * No desktop UA override: the app/WebView mobile UA stays, so any
 * Cloudflare clearance from WebView remains valid for requests.
 * versionId = 2, host-locked, own icon per module.
 */
abstract class ImHentaiSource(
    override val lang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "IMHentai"
    override val baseUrl = "https://imhentai.xxx"
    override val supportsLatest = true
    override val versionId = 2

    private val languageName: String? = LANGUAGE_NAMES[lang]
    private val languageFlag: String? = LANGUAGE_FLAGS[lang]

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    // Daftar kategori/tag asli situs (riset3).
    override fun getFilterList(): FilterList = FilterList(
        eu.kanade.tachiyomi.source.model.Filter.Header(
            "Multi tag dicari sebagai term tag: AND di " +
                "search situs (pola keluarga tag-search " +
                "terbukti nhentai.to/hentairun; situs ini " +
                "challenge dari VM 31 Dec 2026, belum " +
                "terbukti live di sini). Satu tag tanpa " +
                "pencarian memakai arsip /tag/ persis",
        ),
        TagGroup(),
    )

    override suspend fun getPopularManga(page: Int): MangasPage =
        listPage(if (page <= 1) "/popular" else "/popular?page=$page", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val language = languageName
            ?: return listPage(if (page <= 1) "/" else "/?page=$page", page)
        val path = "/language/$language/" +
            if (page > 1) "?page=$page" else ""
        return listPage(path, page)
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val tags = filters.filterIsInstance<TagGroup>()
            .firstOrNull()?.values.orEmpty()
        if (tags.size == 1 && query.isBlank()) {
            val category = tags[0]
            val base = if (category.startsWith("tag:")) {
                "/tag/${category.removePrefix("tag:")}/"
            } else {
                "/category/$category/"
            }
            return listPage(
                base + if (page > 1) "?page=$page" else "",
                page,
            )
        }
        if (tags.isEmpty() && query.isBlank()) {
            return getLatestUpdates(page)
        }
        val key = (listOfNotNull(
            query.trim().takeIf { it.isNotBlank() },
        ) + tags).joinToString(" ")
        val flags = LANGUAGE_FLAGS.values.joinToString("") { flag ->
            "&$flag=" + if (flag == languageFlag) "1" else "0"
        }
        val url = "$baseUrl/search/?key=" +
            URLEncoder.encode(key, "UTF-8") +
            (if (languageFlag != null) flags else "") +
            if (page > 1) "&page=$page" else ""
        val doc = fetchDocument(url)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException(
                    "Tidak ada hasil / no results — $name: $key",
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
            if (page == 1) throw IOException("Daftar kosong / empty list — $name: $path")
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private fun parseList(doc: Document): List<SManga> =
        doc.select(".thumb").mapNotNull { card ->
            // Latest/language/search cards wrap the title in
            // h2.gallery_title; popular cards use a bare
            // .caption a (verified live 28 Dec 2026).
            val titleLink = card.selectFirst("h2.gallery_title a")
                ?: card.selectFirst(".caption a[href*=/gallery/]")
                ?: return@mapNotNull null
            val href = titleLink.attr("href").takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val title = titleLink.text().trim()
                .takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(href)
                manga.thumbnail_url = card
                    .selectFirst(".inner_thumb img.lazy")
                    ?.attr("data-src")?.let { absoluteUrl(it) }
            }
        }.distinctBy { it.url }

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.select("a.page-link").any { link ->
            Regex("[?&]page=${page + 1}(?![0-9])").containsMatchIn(link.attr("href"))
        }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val title = doc.selectFirst(".right_details h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("h1")?.text()?.trim()
                ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Galeri tidak ditemukan / gallery not found — ${manga.url}")
        val pages = PAGES_REGEX.find(doc.body().text())
            ?.groupValues?.get(1)?.toIntOrNull()
        val details = if (fetchDetails) {
            val tags = mutableListOf<String>()
            var author: String? = null
            var artist: String? = null
            doc.select(".galleries_info li").forEach { row ->
                val label = row.selectFirst(".tags_text")?.text()
                    ?.removeSuffix(":")?.trim()
                val values = row.select("a.tag").map { tag ->
                    tag.clone().also {
                        it.select(".badge").remove()
                    }.text().trim()
                }.filter { it.isNotBlank() }
                when (label) {
                    "Artists" -> artist = values.joinToString()
                        .takeIf { it.isNotBlank() }
                    "Groups" -> author = values.joinToString()
                        .takeIf { it.isNotBlank() }
                }
                if (label != null && label != "Languages" &&
                    label != "Language"
                ) {
                    tags += values
                }
            }
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc
                    .selectFirst(".left_cover img.lazy")
                    ?.attr("data-src")?.let { absoluteUrl(it) }
                    ?: manga.thumbnail_url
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
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        val pages = PAGES_REGEX.find(doc.body().text())
            ?.groupValues?.get(1)?.toIntOrNull()
        val firstThumb = doc.select(".gthumb img")
            .firstNotNullOfOrNull { img ->
                img.attr("data-src").takeIf { it.isNotBlank() }
                    ?.let { absoluteUrl(it) }
            }
        // .../<n>t.jpg thumb -> .../<n>.jpg full page; detail only
        // embeds 10 thumbs, so synthesize 1..N from the first one.
        val base = firstThumb?.let { THUMB_REGEX.find(it) }
        val images = when {
            base != null && pages != null && pages > 0 ->
                (1..pages).map { i ->
                    base.groupValues[1] + i + "." + base.groupValues[3]
                }
            else -> doc.select(".gthumb img").mapNotNull { img ->
                img.attr("data-src").takeIf { it.isNotBlank() }
                    ?.let { absoluteUrl(it) }
                    ?.let { thumb ->
                        THUMB_REGEX.find(thumb)?.let { match ->
                            match.groupValues[1] + match.groupValues[2] +
                                "." + match.groupValues[3]
                        } ?: thumb
                    }
            }.distinct()
        }
        if (images.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, baseUrl + chapter.url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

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
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private val PAGES_REGEX = Regex("""Pages:\s*(\d+)""")
        private val THUMB_REGEX = Regex("""^(.*/)(\d+)t\.(\w+)$""")

        // Module lang -> imhentai.xxx /language/<name> and the
        // search-form flag for the same language (verified live
        // 28 Dec 2026). "all" has no entry on purpose.
        private val LANGUAGE_NAMES = mapOf(
            "en" to "english",
            "ja" to "japanese",
            "es" to "spanish",
            "fr" to "french",
            "ko" to "korean",
            "de" to "german",
            "ru" to "russian",
        )
        private val LANGUAGE_FLAGS = mapOf(
            "en" to "en",
            "ja" to "jp",
            "es" to "es",
            "fr" to "fr",
            "ko" to "kr",
            "de" to "de",
            "ru" to "ru",
        )
    }
}
