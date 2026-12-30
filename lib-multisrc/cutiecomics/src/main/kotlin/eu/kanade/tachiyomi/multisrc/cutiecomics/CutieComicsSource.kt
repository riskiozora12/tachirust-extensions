package eu.kanade.tachiyomi.multisrc.cutiecomics

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.FormBody
import okhttp3.Headers
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException

/**
 * Cutie Comics (https://cutiecomics.com) dedicated parser,
 * 29 Dec 2026.
 *
 * User screenshot 29 Dec 2026 06:02 WITA: Terbaru empty, the
 * generic engine probed Madara/MangaThemesia URLs and died on
 * a guessed archive route (404). The site is DataLife Engine, one
 * request per screen here, no probing. Logic adapted from the
 * upstream Keiyoushi CutieComics parser (Apache-2.0):
 *  - Listing: /page/N, cards #dle-content > div.w25, title
 *    strong.field-content > a, cover a > img. The site has no
 *    popular sort (upstream serves this listing as Popular and
 *    has no Latest); the listing is newest-first, so Terbaru
 *    uses the same route instead of an empty screen.
 *  - Search: POST /index.php?do=search, DLE form fields
 *    (do/subaction/full_search/search_start/result_from/story),
 *    same cards. Upstream requires at least 4 characters.
 *  - Detail: h1#page-title, cover + pages div.galery > img,
 *    genres from /tags/ links. One gallery = one chapter.
 *  - Reader: div.galery > img in document order.
 * Verified live 29 Dec 2026 via impit_tls: home 200 (20 cards),
 * detail 23183-elf-mama-no-amayakashi 200 (30 gallery pages,
 * cover webp 200, page jpg 200), search "elf mama" POST 200
 * (13 cards). No desktop UA override, so a WebView clearance
 * cookie stays valid. versionId = 2, host-locked, own icon.
 */
abstract class CutieComicsSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Cutie Comics"
    override val lang = "en"
    override val baseUrl = "https://cutiecomics.com"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")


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


    private class GenreGroup : CheckGroup(
        "Category (gabungan)",
        listOf(
            "Game characters" to "gamecharacters", "Incest" to "incest", "Rape" to "rape",
            "Interracial" to "interracial", "Monsters" to "monsters", "Furry" to "furry",
            "Futanari" to "futanari", "Cartoons" to "cartoons", "Hentai pictures" to "hentaipictures",
            "MILF" to "milf", "Other" to "other",
        ),
    )

    override fun getFilterList(): FilterList = FilterList(
        eu.kanade.tachiyomi.source.model.Filter.Header(
            "Genre tercentang digabung (OR); situs hanya " +
                "mendukung satu genre per permintaan",
        ),
        GenreGroup(),
    )


    override suspend fun getPopularManga(page: Int): MangasPage =
        listing(page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing(page)

    private suspend fun listing(
        page: Int,
        category: String? = null,
    ): MangasPage {
        val url = when {
            category == null -> "$baseUrl/page/$page"
            page <= 1 -> "$baseUrl/$category/"
            else -> "$baseUrl/$category/page/$page/"
        }
        val doc = fetchDocument(url)
        return parseMangaList(doc, page)
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        // Checklist 31 Dec 2026: kategori DLE /<slug>/ satu
        // saja (plus 404), multi = gabungan/OR tiap kategori
        // label jujur. Query teks + kategori error terlihat.
        val trimmed = query.trim()
        val categories = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.values.orEmpty()
        if (trimmed.isBlank()) {
            if (categories.isEmpty()) return getLatestUpdates(page)
            if (categories.size > 12) {
                throw IOException(
                    "Maksimal 12 kategori sekaligus / max 12",
                )
            }
            val mangas = mutableListOf<SManga>()
            var hasNext = false
            for (category in categories) {
                val result = listing(page, category)
                mangas += result.mangas
                if (result.hasNextPage) hasNext = true
            }
            val deduped = mangas.distinctBy { it.url }
            return MangasPage(
                deduped,
                deduped.isNotEmpty() && hasNext,
            )
        }
        if (categories.isNotEmpty()) {
            throw IOException(
                "Kosongkan pencarian untuk memakai filter " +
                    "kategori / clear search to use category filter",
            )
        }
        if (trimmed.length < 4) {
            throw IOException(
                "Pencarian minimal 4 karakter / search needs at " +
                    "least 4 characters",
            )
        }
        val body = FormBody.Builder()
            .add("do", "search")
            .add("subaction", "search")
            .add("full_search", "0")
            .add("search_start", "$page")
            .add("result_from", "${(page - 1) * 20 + 1}")
            .add("story", trimmed)
            .build()
        val doc = fetchDocument(
            POST("$baseUrl/index.php?do=search", headers, body),
        )
        return parseMangaList(doc, page, emptyIsError = false)
    }

    private fun parseMangaList(
        doc: Document,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val mangas = doc.select("#dle-content > div.w25")
            .mapNotNull { element ->
                val link = element.selectFirst(
                    "strong.field-content > a",
                ) ?: return@mapNotNull null
                val title = link.ownText().trim()
                    .ifBlank { link.text().trim() }
                    .takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                val url = normalizeUrl(link.attr("href"))
                    .takeIf { it.endsWith(".html") }
                    ?: return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = url
                    manga.thumbnail_url =
                        element.selectFirst("a > img")
                            ?.absUrl("src")
                            ?.takeIf { it.isNotBlank() }
                }
            }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException(
                "Tidak ada judul ditemukan / no titles — " +
                    "$baseUrl/page/$page, coba buka di WebView",
            )
        }
        val hasNext = doc.selectFirst(
            ".navigation > a > i.fa-angle-right",
        ) != null
        return MangasPage(mangas, hasNext)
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
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = doc.selectFirst("h1#page-title")
                    ?.text()?.trim()
                    ?.takeIf { it.isNotBlank() } ?: manga.title
                created.thumbnail_url =
                    doc.selectFirst("div.galery > img")
                        ?.absUrl("src")
                        ?.takeIf { it.isNotBlank() }
                        ?: manga.thumbnail_url
                created.genre = doc.select("a[href*=/tags/]")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                    .distinct()
                    .joinToString()
                    .ifEmpty { null }
                created.status = SManga.COMPLETED
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val pages = doc.select("div.galery > img").size
            if (pages == 0) {
                throw IOException(
                    "Tidak ada halaman gambar / no page images — " +
                        "buka di WebView: ${baseUrl + manga.url}",
                )
            }
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url
                    chapter.name = "Gallery ($pages pages)"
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
        val pages = doc.select("div.galery > img")
            .map { it.absUrl("src") }
            .filter { it.isNotBlank() }
            .distinct()
        if (pages.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "buka di WebView: ${baseUrl + chapter.url}",
            )
        }
        return pages.mapIndexed { index, imageUrl ->
            Page(index, baseUrl + chapter.url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String =
        baseUrl + manga.url

    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private fun normalizeUrl(href: String): String {
        val absolute = when {
            href.startsWith("http") -> href
            href.startsWith("/") -> baseUrl + href
            else -> "$baseUrl/$href"
        }
        return absolute.removePrefix(baseUrl)
            .substringBefore('?')
            .substringBefore('#')
    }

    private suspend fun fetchDocument(url: String): Document =
        fetchDocument(GET(url, headers))

    private suspend fun fetchDocument(
        request: okhttp3.Request,
    ): Document {
        val html = try {
            client.newCall(request).awaitSuccessRetry()
                .use { it.body.string() }
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException(
                "HTTP gagal / request failed: ${e.message} — " +
                    request.url,
                e,
            )
        }
        if (html.contains("Just a moment", ignoreCase = true) &&
            !html.contains("dle-content")
        ) {
            throw IOException(
                "Situs minta verifikasi / verification needed — " +
                    "buka sekali di WebView lalu coba lagi: $baseUrl",
            )
        }
        return Jsoup.parse(html, baseUrl)
    }

    companion object {
        private val GENRES = listOf(
            "Game characters" to "gamecharacters",
            "Incest" to "incest",
            "Rape" to "rape",
            "Interracial" to "interracial",
            "Monsters" to "monsters",
            "Furry" to "furry",
            "Futanari" to "futanari",
            "Cartoons" to "cartoons",
            "Hentai pictures" to "hentaipictures",
            "MILF" to "milf",
            "Other" to "other",
        )
    }
}
