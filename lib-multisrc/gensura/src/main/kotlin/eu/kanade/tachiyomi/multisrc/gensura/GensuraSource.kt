package eu.kanade.tachiyomi.multisrc.gensura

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

/**
 * Gensura (https://gensura.net) dedicated parser, 29 Dec 2026.
 *
 * User screenshot: detail showed 0 chapters. The module pointed at
 * the generic engine, but this is a Django "mangareader" gallery
 * site, not WordPress: a title is one gallery whose pages live at
 * /manga/<slug>/<page>/ (94 pages on the screenshot title), so
 * there are no chapter links for the generic engine to find.
 * Verified live 29 Dec 2026 (site is slow, ~40 s/page from VM):
 *  - Latest /newest/[/N/], Popular /most-popular/[/N/],
 *    search /search/?q=<query>; cards a[href^=/manga/] with
 *    h2.box-title and /media/.../thumbnail.webp cover (42 cards).
 *  - Detail: h1, cover thumbnail.webp, metadata table
 *    Authors:/Tags:/Pages: rows.
 *  - Reader: one "Gallery (N pages)" chapter; the detail page
 *    lists every page thumbnail as .../<hash>-t.webp and the full
 *    page is the same URL without "-t" (page 1 verified: reader
 *    image equals first thumbnail stripped, HTTP 200/206 webp).
 * No desktop UA override: the app/WebView mobile UA stays.
 * versionId = 2, host-locked, own icon.
 */
open class GensuraSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Gensura"
    override val baseUrl = "https://gensura.net"
    override val lang = "en"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    override fun getFilterList(): FilterList = FilterList(GenreFilter())

    private class GenreFilter : Filter.Select<String>(
        "Genre / Tag",
        arrayOf(
            "All", "Ahegao", "Anal", "Bald",
            "BBM", "Big Areolae", "Big Breasts", "Big Nipples",
            "Big Penis", "Blowjob", "Bodysuit", "Cervix Penetration",
            "Collar", "Crotch Tattoo", "Dark Skin", "DILF",
            "Doujinshi", "Exhibitionism", "Exposed Clothing", "Facial Hair",
            "Farting", "Full Color", "Futanari", "Gloves",
            "Group", "Hairy", "Hairy Armpits", "Impregnation",
            "Kissing", "Lactation", "Lingerie", "MILF",
            "Mosaic Censorship", "Nakadashi", "Netorare", "Nose Hook",
            "Pregnant", "Prostitution", "Scat", "Smell",
            "Tall Man", "Urination", "X-Ray",
        ),
    ) {
        val value: String? get() = VALUES.getOrNull(state)

        companion object {
            private val VALUES = listOf<String?>(
                null, "/tags/ahegao/", "/tags/anal/", "/tags/bald/",
                "/tags/bbm/", "/tags/big-areolae/", "/tags/big-breasts/", "/tags/big-nipples/",
                "/tags/big-penis/", "/tags/blowjob/", "/tags/bodysuit/", "/tags/cervix-penetration/",
                "/tags/collar/", "/tags/crotch-tattoo/", "/tags/dark-skin/", "/tags/dilf/",
                "/categories/doujinshi/", "/tags/exhibitionism/", "/tags/exposed-clothing/", "/tags/facial-hair/",
                "/tags/farting/", "/tags/full-color/", "/tags/futanari/", "/tags/gloves/",
                "/tags/group/", "/tags/hairy/", "/tags/hairy-armpits/", "/tags/impregnation/",
                "/tags/kissing/", "/tags/lactation/", "/tags/lingerie/", "/tags/milf/",
                "/tags/mosaic-censorship/", "/tags/nakadashi/", "/tags/netorare/", "/tags/nose-hook/",
                "/tags/pregnant/", "/tags/prostitution/", "/tags/scat/", "/tags/smell/",
                "/tags/tall-man/", "/tags/urination/", "/tags/x-ray/",
            )
        }
    }

    override suspend fun getPopularManga(page: Int): MangasPage =
        parseListing(listingUrl("most-popular", page), page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        parseListing(listingUrl("newest", page), page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) {
            // Genre/tag filter: 42 tags harvested from detail
            // pages (genre4-merged; the live /tags/ index is an
            // empty shell, audit 30 Dec 2026). Values are full
            // paths because Doujinshi lives under /categories/.
            // Verified live 30 Dec 2026 via impit_tls:
            // /tags/anal/ = 42 cards (overlap 15/42 with /newest/,
            // 17/42 with /tags/milf/), /tags/anal/2/ = 42
            // different cards, /categories/doujinshi/ = 42 cards.
            val tagPath = filters.filterIsInstance<GenreFilter>()
                .firstOrNull()?.value ?: return getLatestUpdates(page)
            val url = if (page <= 1) {
                baseUrl + tagPath
            } else {
                "$baseUrl$tagPath$page/"
            }
            return parseListing(url, page)
        }
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val url = if (page <= 1) {
            "$baseUrl/search/?q=$q"
        } else {
            "$baseUrl/search/?q=$q&page=$page"
        }
        return parseListing(url, page)
    }

    private fun listingUrl(section: String, page: Int): String =
        if (page <= 1) "$baseUrl/$section/" else "$baseUrl/$section/$page/"

    private suspend fun parseListing(url: String, page: Int): MangasPage {
        val document = fetchDocument(url)
        val mangas = document.select("a[href^=/manga/]").mapNotNull { link ->
            val path = link.attr("href").substringBefore('?')
            // Card links are /manga/<slug>/ only; page links add /<n>/.
            if (!CARD_PATH_REGEX.matches(path)) return@mapNotNull null
            val title = link.selectFirst("h2.box-title")?.text()?.trim()
                ?.ifEmpty { null } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = path
                manga.thumbnail_url = link.selectFirst("img")
                    ?.attr("abs:src")?.ifEmpty { null }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Tidak ada judul ditemukan / no titles — $url")
        }
        val hasNext = document.select("a[href]").any { link ->
            val href = link.attr("href")
            href.contains("/${page + 1}/") || href.contains("page=${page + 1}")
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
        val pageCount = pageThumbnails(document).size
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = document.selectFirst("h1")?.text()?.trim()
                    ?.ifEmpty { null } ?: manga.title
                created.thumbnail_url = document
                    .selectFirst("img[src*=thumbnail.webp]")
                    ?.attr("abs:src")?.ifEmpty { null }
                    ?: manga.thumbnail_url
                created.author = tableRowValues(document, "Authors:")
                    .joinToString().ifEmpty { null }
                created.artist = created.author
                created.status = SManga.COMPLETED
                created.genre = document.select("a[href^=/tags/]")
                    .map { it.text().trim() }
                    .filter { it.isNotEmpty() }
                    .distinct().joinToString().ifEmpty { null }
                created.description = buildString {
                    val group = tableRowValues(document, "Group:")
                    val parody = tableRowValues(document, "Parody:")
                    if (group.isNotEmpty()) {
                        append("Group: ${group.joinToString()}\n")
                    }
                    if (parody.isNotEmpty()) {
                        append("Parody: ${parody.joinToString()}\n")
                    }
                    if (pageCount > 0) append("Pages: $pageCount")
                }.trim().ifEmpty { null }
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            if (pageCount == 0) {
                throw IOException(
                    "Tidak ada bab / no chapters — " +
                        "buka di WebView: ${baseUrl + manga.url}",
                )
            }
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url
                    chapter.name = "Gallery ($pageCount pages)"
                    chapter.chapter_number = 1f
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
        val images = pageThumbnails(document)
            .map { it.replace("-t.webp", ".webp") }
            .distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "buka di WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, url, imageUrl)
        }
    }

    /** Page thumbnails on the detail page, in reading order. */
    private fun pageThumbnails(document: Document): List<String> =
        document.select("img[src$=-t.webp]")
            .map { it.attr("abs:src") }
            .filter { it.isNotEmpty() }
            .distinct()

    private fun tableRowValues(document: Document, label: String): List<String> =
        document.select("tr").firstOrNull { row ->
            row.selectFirst("td")?.text()?.trim() == label
        }?.select("td a")?.map { it.text().trim() }
            ?.filter { it.isNotEmpty() }?.distinct().orEmpty()

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document = try {
        val html = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        Jsoup.parse(html, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private val CARD_PATH_REGEX = Regex("^/manga/[^/]+/$")
    }
}
