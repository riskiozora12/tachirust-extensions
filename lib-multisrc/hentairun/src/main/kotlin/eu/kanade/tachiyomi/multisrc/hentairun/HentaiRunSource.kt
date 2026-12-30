package eu.kanade.tachiyomi.multisrc.hentairun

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
 * HentaiRun (https://hentairun.com) dedicated parser, 28 Dec 2026.
 *
 * The all-languages batch pointed the en/es/fr/de/ru/ja/ko/all
 * modules at the generic engine, which probes Madara/MangaThemesia
 * URLs, so Terbaru showed "no titles parsed", last error HTTP 404
 * on the probed series archive (user screenshot 28 Dec 2026).
 * Markup verified live the same day via impit/scrapling
 * (skills impit_tls, scrapling_tls):
 *  - Cards: a[href=/gallery/<id>/] wrapping an img whose src ends
 *    in thumb.jpg (https://m11.hentairun.com/<...>/thumb.jpg),
 *    title in the anchor aria-label / inner p (28 cards/page).
 *  - Popular: homepage / and /page/N/ ("Latest Galleries"; the
 *    site has no popular sort, unfiltered like E-Hentai).
 *  - Latest: /language/<name>/[/page/N/] newest first; english,
 *    spanish, french, german, japanese and korean verified live,
 *    russian mapped by the same pattern. "all" uses the homepage,
 *    so a language module no longer shows the same list as "all".
 *  - Search: /search/?q=<query> (verified live, 28 cards);
 *    pagination is JS buttons, page 2+ requested as &page=N.
 *  - Detail: h1 title, og:image cover.jpg, /tag/ /parody/
 *    /artist/ /character/ /language/ /category/ rows (name in
 *    the first inner span, count in the second), "Pages: N".
 *  - Reader: one gallery = one chapter; /view/<id>/1/ and
 *    /view/<id>/5/ of a 5-page gallery verified live serving
 *    //m11.hentairun.com/<...>/1.webp and 5.webp, so page URLs
 *    are synthesized as <cover base>/<i>.webp for i=1..N.
 * No desktop UA override: the app/WebView mobile UA stays, so any
 * Cloudflare clearance from WebView remains valid for requests.
 * versionId = 2, host-locked, own icon per module.
 */
abstract class HentaiRunSource(
    override val lang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "HentaiRun"
    override val baseUrl = "https://hentairun.com"
    override val supportsLatest = true
    override val versionId = 2

    private val languageName: String? = LANGUAGE_NAMES[lang]

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

private class Check(name: String) :
        eu.kanade.tachiyomi.source.model.Filter.CheckBox(name)

    private abstract class CheckGroup(
        label: String,
        options: List<Pair<String, String>>,
    ) : eu.kanade.tachiyomi.source.model.Filter.Group<Check>(
        label,
        options.map { Check(it.first) },
    ) {
        private val pairs = options
        val values: List<String>
            get() = state.mapIndexedNotNull { index, check ->
                if (check.state) pairs[index].second else null
            }
    }


    private class TagGroup : CheckGroup(
        "Tag",
        listOf(
            "big-breasts" to "big-breasts", "sole-female" to "sole-female", "sole-male" to "sole-male",
            "nakadashi" to "nakadashi", "anal" to "anal", "blowjob" to "blowjob",
            "group" to "group", "stockings" to "stockings", "mosaic-censorship" to "mosaic-censorship",
            "full-color" to "full-color", "schoolgirl-uniform" to "schoolgirl-uniform", "bondage" to "bondage",
            "dark-skin" to "dark-skin", "glasses" to "glasses", "ahegao" to "ahegao",
            "yaoi" to "yaoi", "variant-set" to "variant-set", "big-penis" to "big-penis",
            "paizuri" to "paizuri", "furry" to "furry",
        ),
    )

    override fun getFilterList(): FilterList = FilterList(
        eu.kanade.tachiyomi.source.model.Filter.Header(
            "Tag tercentang dicari sebagai term AND " +
                "(big breasts vs +sole female: 28 kartu, " +
                "overlap 17, urutan berubah, 31 Dec 2026); " +
                "satu tag tanpa pencarian memakai /tag/ persis",
        ),
        TagGroup(),
    )

    override suspend fun getPopularManga(page: Int): MangasPage =
        listPage(if (page <= 1) "/" else "/page/$page/", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val language = languageName ?: return getPopularManga(page)
        val path = "/language/$language/" +
            if (page > 1) "page/$page/" else ""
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
            return listPage(
                "/tag/${tags[0]}/" +
                    if (page > 1) "?page=$page" else "",
                page,
            )
        }
        val terms = listOfNotNull(
            query.trim().takeIf { it.isNotBlank() },
        ) + tags.map { it.replace("-", " ") }
        if (terms.isEmpty()) return getLatestUpdates(page)
        val joined = terms.joinToString(" ")
        val url = "$baseUrl/search/?q=" +
            URLEncoder.encode(joined, "UTF-8") +
            if (page > 1) "&page=$page" else ""
        val doc = fetchDocument(url)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException(
                    "Tidak ada hasil / no results — $name: $joined",
                )
            }
            return MangasPage(emptyList(), false)
        }
        val lastPage = doc.select("button")
            .mapNotNull { it.text().trim().toIntOrNull() }
            .maxOrNull() ?: page
        return MangasPage(mangas, page < lastPage)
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
        val hasNext = doc.select("a[href]").any { link ->
            link.attr("href").contains("/page/${page + 1}/")
        }
        return MangasPage(mangas, hasNext)
    }

    private fun parseList(doc: Document): List<SManga> =
        doc.select("a[href^=/gallery/]").mapNotNull { card ->
            val href = card.attr("href")
            if (!GALLERY_REGEX.matches(href)) return@mapNotNull null
            val img = card.selectFirst("img[src*=thumb.jpg]")
                ?: return@mapNotNull null
            val title = card.attr("aria-label").trim()
                .takeIf { it.isNotBlank() }
                ?: card.selectFirst("p")?.text()?.trim()
                    ?.takeIf { it.isNotBlank() }
                ?: img.attr("alt").trim().takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = href
                manga.thumbnail_url = absoluteUrl(img.attr("src"))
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
        val title = doc.selectFirst("h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException(
                "Galeri tidak ditemukan / gallery not found — ${manga.url}",
            )
        val pages = PAGES_REGEX.find(doc.body().text())
            ?.groupValues?.get(1)?.toIntOrNull()
        val details = if (fetchDetails) {
            fun rowNames(prefix: String): List<String> =
                doc.select("a[href^=$prefix]").mapNotNull { link ->
                    link.selectFirst("span")?.text()?.trim()
                        ?.takeIf { it.isNotBlank() }
                }.distinct()
            val artists = rowNames("/artist/")
            val groups = rowNames("/group/")
            val tags = rowNames("/tag/") + rowNames("/category/") +
                rowNames("/parody/") + rowNames("/character/")
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = coverUrl(doc)
                    ?: manga.thumbnail_url
                created.author = groups.joinToString()
                    .takeIf { it.isNotBlank() }
                    ?: artists.joinToString().takeIf { it.isNotBlank() }
                created.artist = artists.joinToString()
                    .takeIf { it.isNotBlank() }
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
        // og:image .../cover.jpg -> page i is .../<i>.webp
        // (verified live on /view/<id>/1/ and /view/<id>/5/).
        val base = coverUrl(doc)?.removeSuffix("cover.jpg")
        val images = if (base != null && pages != null && pages > 0) {
            (1..pages).map { i -> base + i + ".webp" }
        } else {
            emptyList()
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

    private fun coverUrl(doc: Document): String? =
        doc.selectFirst("meta[property=og:image]")
            ?.attr("content")?.takeIf { it.isNotBlank() }
            ?.let { absoluteUrl(it) }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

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
        private val PAGES_REGEX = Regex("""Pages:\s*(\d+)""")
        private val GALLERY_REGEX = Regex("""/gallery/\d+/""")

        // Module lang -> hentairun.com /language/<name>; english,
        // spanish, french, german, japanese, korean verified live
        // 28 Dec 2026, russian by the same pattern. "all" has no
        // entry on purpose.
        private val LANGUAGE_NAMES = mapOf(
            "en" to "english",
            "es" to "spanish",
            "fr" to "french",
            "de" to "german",
            "ru" to "russian",
            "ja" to "japanese",
            "ko" to "korean",
        )
    }
}
