package eu.kanade.tachiyomi.multisrc.freeadultcomix

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.Filter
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
import java.time.Instant

/**
 * Free Adult Comix (https://freeadultcomix.com) dedicated parser,
 * 29 Dec 2026.
 *
 * User screenshot: Latest empty, the generic engine probed
 * /series/?page=1 -> 404. The site is WordPress with the
 * "tema-fotos" photo-gallery theme: every post is one gallery.
 * Verified live via impit_tls + phone proxy (VM egress times out,
 * the phone answers 200):
 *  - Latest (en): / and /page/N/, 24 cards
 *    ul.videos li .video-conteudo (a.titulo,
 *    img.thumb.wp-post-image). Latest (es): the site's own
 *    /category/spanish/ archive, same cards and pagination.
 *  - Popular: the site has no sort/popular route (order,
 *    orderby and /popular/ style paths verified to change
 *    nothing or 404), so Popular reads the same archive.
 *  - Search: /?s=<q>, page N: /page/N/?s=<q> (search
 *    "simpsons": 24 cards + pager to page 19).
 *  - Detail: h1, og:image cover, genres from .post-tags a
 *    (categories + tags), one gallery = one "Gallery" chapter
 *    dated by article:published_time.
 *  - Reader: figure.dgwt-jg-item > a[href] full images
 *    (Art Class 3: 117 pages, first/last image HTTP 200).
 * Logic adapted from the upstream Keiyoushi all/freeadultcomix
 * parser (Apache-2.0). Cloudflare "Just a moment" is an honest
 * WebView error, never automated. No desktop UA override: the
 * app/WebView mobile UA stays so any clearance cookie remains
 * valid. versionId = 2, host-locked, own icon.
 * Compile-check touch 29 Dec 2026 (CI compile-changed).
 */
open class FreeAdultComixSource(
    override val lang: String = "en",
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "Free Adult Comix"
    override val baseUrl = "https://freeadultcomix.com"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    private val archivePath: String
        get() = if (lang == "es") "/category/spanish/" else "/"

    override fun getFilterList(): FilterList =
        FilterList(CategoryFilter())

    private class CategoryFilter : Filter.Select<String>(
        "Category",
        arrayOf(
            "All", "3D", "Adult Comix", "AI generated",
            "Arabatos", "Black & White", "Crazy Dad", "Croc",
            "Daval3D", "Devin Dickie", "Doujinshi", "Dragon Ball",
            "Dsan", "Erotic Comics", "Family Sex", "Felsala",
            "Feminization", "Fred Perry", "Free Comix", "Furry",
            "Futanari", "Gay | Yaoi", "Gay Comix", "Giantess",
            "Hentai", "Illustrated", "Interracial", "JABCOMIX",
            "Jay Marvel", "John Persons", "Kaos Comics", "Lesbian",
            "LuciusLogan", "Melkor-Mancin", "Milftoon", "Mom-Son",
            "Nandof", "Naruto", "Parody", "Pegasus Smith",
            "Pigking", "Porn Comic", "Rabies", "Rule 34",
            "Shadbase", "Shadman", "Spanish", "Steven Universe",
            "Super heroes", "Superheroine", "Teen Titans", "The Simpsons",
            "Tracy Scops", "Transmorpher DDS", "Uncategorized", "western",
            "Y3DF",
        ),
    ) {
        val value: String? get() = VALUES.getOrNull(state)

        companion object {
            private val VALUES = listOf<String?>(
                null, "3d", "adult-comix", "ai-generated",
                "arabatos", "black-white", "crazy-dad", "croc",
                "daval3d", "devin-dickie", "doujinshi", "dragon-ball",
                "dsan", "erotic-comics", "family-sex", "felsala",
                "feminization", "fred-perry", "free-comix", "furry",
                "futanari", "gay-yao", "gay-comix", "giantess",
                "hentai", "illustrated", "interracial", "jabcomix",
                "jay-marvel", "john-persons", "kaos-comics", "lesbian",
                "luciuslogan", "melkor-mancin", "milftoon", "mom-son",
                "nandof", "naruto", "parody", "pegasus-smith",
                "pigking", "porn-comic", "rabies", "rule-34",
                "shadbase", "shadman", "spanish", "steven-universe",
                "super-heroes", "superheroine", "teen-titans", "the-simpsons",
                "tracy-scops", "transmorpher-dds", "uncategorized", "western",
                "y3df",
            )
        }
    }

    override suspend fun getPopularManga(page: Int): MangasPage =
        getLatestUpdates(page)

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val url = if (page <= 1) {
            baseUrl + archivePath
        } else {
            baseUrl + archivePath + "page/$page/"
        }
        return parseListing(fetchDocument(url), page)
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) {
            // Category filter: the 56 categories from the site
            // category select (audit 30 Dec 2026; the ~1900 tags
            // are deliberately not hardcoded). Verified live
            // 30 Dec 2026 via impit_tls: /category/3d/ = 24 cards
            // (overlap 4/24 with homepage, 0/24 with
            // /category/hentai/), /category/3d/page/2/ = 24
            // different cards.
            val category = filters.filterIsInstance<CategoryFilter>()
                .firstOrNull()?.value ?: return getLatestUpdates(page)
            val url = if (page <= 1) {
                "$baseUrl/category/$category/"
            } else {
                "$baseUrl/category/$category/page/$page/"
            }
            return parseListing(fetchDocument(url), page)
        }
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val url = if (page <= 1) {
            "$baseUrl/?s=$encoded"
        } else {
            "$baseUrl/page/$page/?s=$encoded"
        }
        return parseListing(fetchDocument(url), page)
    }

    private fun parseListing(document: Document, page: Int): MangasPage {
        val mangas = document.select("ul.videos li .video-conteudo")
            .mapNotNull { card ->
                val link = card.selectFirst("a.titulo[href]")
                    ?: return@mapNotNull null
                val path = link.attr("abs:href").removePrefix(baseUrl)
                    .substringBefore('?')
                if (!POST_PATH_REGEX.matches(path)) return@mapNotNull null
                val title = link.attr("title").trim().ifEmpty { null }
                    ?: link.text().trim().ifEmpty { null }
                    ?: return@mapNotNull null
                val cover = card.selectFirst("img.thumb.wp-post-image")
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = path
                    manga.thumbnail_url = cover?.attr("abs:src")
                        ?.ifEmpty { null }
                        ?: cover?.attr("abs:data-src")?.ifEmpty { null }
                }
            }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1) {
            throw IOException(
                "Tidak ada judul ditemukan / no titles — " +
                    document.location(),
            )
        }
        val hasNext = document.selectFirst("link[rel=next]") != null ||
            document.select("a[href]").any {
                it.attr("abs:href").contains("/page/${page + 1}/")
            }
        return MangasPage(mangas, hasNext)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val document = fetchDocument(baseUrl + manga.url)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = document.selectFirst("h1")
                    ?.text()?.trim()?.ifEmpty { null } ?: manga.title
                created.thumbnail_url = document
                    .selectFirst("meta[property=og:image]")
                    ?.attr("content")?.trim()?.ifEmpty { null }
                    ?: manga.thumbnail_url
                created.status = SManga.COMPLETED
                created.genre = document.select(".post-tags a")
                    .map { it.text().trim() }
                    .filter { it.isNotEmpty() }
                    .distinct().joinToString().ifEmpty { null }
                created.description = document
                    .selectFirst("meta[name=description]")
                    ?.attr("content")?.trim()?.ifEmpty { null }
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val dateUpload = document
                .selectFirst("meta[property=article:published_time]")
                ?.attr("content")?.let { raw ->
                    runCatching { Instant.parse(raw).toEpochMilli() }
                        .getOrNull()
                } ?: 0L
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url
                    chapter.name = "Gallery"
                    chapter.chapter_number = 1f
                    chapter.date_upload = dateUpload
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val document = fetchDocument(url)
        val images = document.select("figure.dgwt-jg-item > a[href]")
            .map { it.attr("abs:href") }
            .filter { it.isNotEmpty() }
            .distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "buka chapter di WebView / open the chapter " +
                    "in WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document = try {
        val html = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        if (html.contains("Just a moment")) {
            throw IOException(
                "Situs minta verifikasi / verification required — " +
                    "buka di WebView dulu: $url",
            )
        }
        Jsoup.parse(html, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private val POST_PATH_REGEX = """/[^/?]+/?""".toRegex()
    }
}
