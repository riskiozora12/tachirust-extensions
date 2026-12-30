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

    private class SelectFilter(
        name: String,
        private val options: List<Pair<String, String>>,
    ) : eu.kanade.tachiyomi.source.model.Filter.Select<String>(
        name,
        options.map { it.first }.toTypedArray(),
    ) {
        val value: String get() = options[state].second
    }


    private class CategoryGroup : CheckGroup(
        "Category (gabungan)",
        listOf(
            "3D" to "3d", "Adult Comix" to "adult-comix", "AI generated" to "ai-generated",
            "Arabatos" to "arabatos", "Black & White" to "black-white", "Crazy Dad" to "crazy-dad",
            "Croc" to "croc", "Daval3D" to "daval3d", "Devin Dickie" to "devin-dickie",
            "Doujinshi" to "doujinshi", "Dragon Ball" to "dragon-ball", "Dsan" to "dsan",
            "Erotic Comics" to "erotic-comics", "Family Sex" to "family-sex", "Felsala" to "felsala",
            "Feminization" to "feminization", "Fred Perry" to "fred-perry", "Free Comix" to "free-comix",
            "Furry" to "furry", "Futanari" to "futanari", "Gay | Yaoi" to "gay-yao",
            "Gay Comix" to "gay-comix", "Giantess" to "giantess", "Hentai" to "hentai",
            "Illustrated" to "illustrated", "Interracial" to "interracial", "JABCOMIX" to "jabcomix",
            "Jay Marvel" to "jay-marvel", "John Persons" to "john-persons", "Kaos Comics" to "kaos-comics",
            "Lesbian" to "lesbian", "LuciusLogan" to "luciuslogan", "Melkor-Mancin" to "melkor-mancin",
            "Milftoon" to "milftoon", "Mom-Son" to "mom-son", "Nandof" to "nandof",
            "Naruto" to "naruto", "Parody" to "parody", "Pegasus Smith" to "pegasus-smith",
            "Pigking" to "pigking", "Porn Comic" to "porn-comic", "Rabies" to "rabies",
            "Rule 34" to "rule-34", "Shadbase" to "shadbase", "Shadman" to "shadman",
            "Spanish" to "spanish", "Steven Universe" to "steven-universe", "Super heroes" to "super-heroes",
            "Superheroine" to "superheroine", "Teen Titans" to "teen-titans", "The Simpsons" to "the-simpsons",
            "Tracy Scops" to "tracy-scops", "Transmorpher DDS" to "transmorpher-dds", "Uncategorized" to "uncategorized",
            "western" to "western", "Y3DF" to "y3df",
        ),
    )

    override fun getFilterList(): FilterList =
        FilterList(
        eu.kanade.tachiyomi.source.model.Filter.Header(
            "Genre tercentang digabung (OR); situs hanya " +
                "mendukung satu genre per permintaan",
        ),
            CategoryGroup(),
        )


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
        // Checklist 31 Dec 2026: arsip /category/<slug>/ satu
        // saja (koma = kategori pertama), multi = gabungan/OR
        // tiap kategori label jujur. Query teks + kategori
        // error terlihat. WP REST posts sempat 502 dari VM,
        // jadi rute arsip HTML yang sudah terbukti dipakai.
        val categories = filters.filterIsInstance<CategoryGroup>()
            .firstOrNull()?.values.orEmpty()
        if (categories.isEmpty()) {
            if (query.isBlank()) return getLatestUpdates(page)
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val url = if (page <= 1) {
                "$baseUrl/?s=$encoded"
            } else {
                "$baseUrl/page/$page/?s=$encoded"
            }
            return parseListing(fetchDocument(url), page)
        }
        if (query.isNotBlank()) {
            throw IOException(
                "Kosongkan pencarian untuk memakai filter " +
                    "kategori / clear search to use category filter",
            )
        }
        if (categories.size > 12) {
            throw IOException(
                "Maksimal 12 kategori sekaligus / max 12 categories",
            )
        }
        val mangas = mutableListOf<SManga>()
        var hasNext = false
        for (category in categories) {
            val url = if (page <= 1) {
                "$baseUrl/category/$category/"
            } else {
                "$baseUrl/category/$category/page/$page/"
            }
            val result = parseListing(fetchDocument(url), page)
            mangas += result.mangas
            if (result.hasNextPage) hasNext = true
        }
        val deduped = mangas.distinctBy { it.url }
        return MangasPage(deduped, deduped.isNotEmpty() && hasNext)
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
