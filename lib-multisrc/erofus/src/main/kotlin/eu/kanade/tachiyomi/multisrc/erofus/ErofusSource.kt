package eu.kanade.tachiyomi.multisrc.erofus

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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.Headers
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLEncoder

/**
 * Erofus (https://www.erofus.com) dedicated parser, 29 Dec 2026.
 *
 * User screenshot 29 Dec 2026: detail "TabooLicious.xxx Comics"
 * showed 0 chapters. The generic engine probed WordPress routes on
 * a custom gallery site. Verified live 29 Dec 2026 via impit_tls
 * (phone proxy; VM egress timed out), all HTTP 200:
 *  - Listing cards are a.a-click[href^=/comics/] with
 *    .thumbnail-title and /thumb/ cover imgs, 82 cards/page.
 *    Latest /?sort=recent&page=N, Popular /?sort=viewed&page=N,
 *    search /?search=<q>&page=N (site minimum 3 characters).
 *    Search results link deep nodes directly
 *    (/comics/<cat>/<series>[/<issue>]).
 *  - The site is a nested album tree: /comics/<cat> lists series
 *    (screenshot category: 15), a series lists issues
 *    (Sib Secret: Issue 1, Issue 2), an issue lists pictures
 *    (a[href^=/pic/], 13 on Issue 1). Detail chapters are the
 *    sub-albums under the manga URL, ?sort=az for stable order,
 *    following ?page=N on big categories. A leaf album with
 *    pictures and no sub-albums becomes one "Gallery" chapter.
 *  - Reader walks sub-albums recursively (depth <= 3) until
 *    /pic/ thumbs, then /thumb/ -> /medium/ is the full image
 *    (verified 200 image/jpeg; /large/ and /full/ are 404).
 * No User-Agent override, so a WebView clearance cookie stays
 * valid if the site ever challenges. versionId = 2, host-locked,
 * own icon.
 */
abstract class ErofusSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Erofus"
    override val lang = "en"
    override val baseUrl = "https://www.erofus.com"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override fun getFilterList(): FilterList =
        FilterList(GenreGroup(), SortFilter())

    // Checklist multi 31 Dec 2026: search term gabungan AND
    // lemah (animal+milf menyusut, audit) + query + sort.
    private class GenreCheck(name: String) : Filter.CheckBox(name)

    private class GenreGroup : Filter.Group<GenreCheck>(
        "Genre / Tag",
        listOf(
            "3d comics",
            "Milffur",
            "Milftoon",
            "Transformation",
            "animal",
            "animatedincest",
            "attracted",
            "bestiality",
            "big boobs",
            "big dick",
            "cheating wife",
            "dog",
            "doggystyle",
            "drawingincest",
            "family",
            "friends mom",
            "gender-bender",
            "giantess",
            "illustratedinterracial",
            "incest",
            "incestchronicles3d",
            "incestcomics",
            "interracial",
            "milf",
            "mini giantess",
            "mom",
            "mom-son",
            "seduced",
            "sissy",
            "young",
        ).map { GenreCheck(it) },
    ) {
        val values: List<String>
            get() = state.filter { it.state }
                .map { check -> PAIRS.first { it.first == check.name }.second }

        companion object {
            private val PAIRS = listOf(
                "3d comics" to "3d comics",
                "Milffur" to "Milffur",
                "Milftoon" to "Milftoon",
                "Transformation" to "Transformation",
                "animal" to "animal",
                "animatedincest" to "animatedincest",
                "attracted" to "attracted",
                "bestiality" to "bestiality",
                "big boobs" to "big boobs",
                "big dick" to "big dick",
                "cheating wife" to "cheating wife",
                "dog" to "dog",
                "doggystyle" to "doggystyle",
                "drawingincest" to "drawingincest",
                "family" to "family",
                "friends mom" to "friends mom",
                "gender-bender" to "gender-bender",
                "giantess" to "giantess",
                "illustratedinterracial" to "illustratedinterracial",
                "incest" to "incest",
                "incestchronicles3d" to "incestchronicles3d",
                "incestcomics" to "incestcomics",
                "interracial" to "interracial",
                "milf" to "milf",
                "mini giantess" to "mini giantess",
                "mom" to "mom",
                "mom-son" to "mom-son",
                "seduced" to "seduced",
                "sissy" to "sissy",
                "young" to "young",
            )
        }
    }

    private class SortFilter : Filter.Select<String>(
        "Sort",
        arrayOf("Recent", "Viewed", "Liked", "A-Z"),
    ) {
        val value: String get() = VALUES.getOrElse(state) { "recent" }

        companion object {
            private val VALUES = listOf("recent", "viewed", "liked", "az")
        }
    }

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing("$baseUrl/?sort=viewed&page=$page", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing("$baseUrl/?sort=recent&page=$page", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val trimmed = query.trim()
        val sort = filters.filterIsInstance<SortFilter>()
            .firstOrNull()?.value ?: "recent"
        val tags = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.values.orEmpty()
        if (trimmed.isNotEmpty() && trimmed.length < 3) {
            throw IOException(
                "Pencarian minimal 3 karakter / search needs at " +
                    "least 3 characters — $name",
            )
        }
        val terms = (tags +
            listOfNotNull(trimmed.takeIf { it.isNotEmpty() }))
            .joinToString(" ")
        return if (terms.isBlank()) {
            listing("$baseUrl/?sort=$sort&page=$page", page)
        } else {
            val q = URLEncoder.encode(terms, "UTF-8")
            listing("$baseUrl/?search=$q&sort=$sort&page=$page", page)
        }
    }

    private data class Card(val url: String, val title: String, val cover: String?)

    private fun cards(doc: Document): List<Card> =
        doc.select("a.a-click[href^=/comics/]").mapNotNull { link ->
            val href = link.attr("href").substringBefore("?")
                .removeSuffix("/")
            if (href == "/comics" || href.isBlank()) {
                return@mapNotNull null
            }
            val title = link.selectFirst(".thumbnail-title")
                ?.text()?.trim()?.takeIf { it.isNotBlank() }
                ?: link.attr("title").trim()
                    .takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val cover = link.selectFirst("img")?.attr("src")
                ?.takeIf { it.isNotBlank() }
                ?.let { absolutize(it) }
            Card(href, title, cover)
        }.distinctBy { it.url }

    private suspend fun listing(url: String, page: Int): MangasPage {
        val doc = fetchDocument(url)
        val found = cards(doc)
        val mangas = found.map { card ->
            SManga.create().also { manga ->
                manga.title = card.title
                manga.url = card.url
                manga.thumbnail_url = card.cover
            }
        }
        // Full pages carry 82 cards; the last page carries fewer
        // (verified: recent page 12 = 4 cards, no page links when
        // a sort parameter is present).
        val hasNext = found.size >= 80 ||
            doc.html().contains("page=${page + 1}")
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
        val first = fetchDocument("$baseUrl${manga.url}?sort=az")
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = first.title()
                    .substringBefore(" | Erofus").trim()
                    .takeIf { it.isNotBlank() } ?: manga.title
                created.thumbnail_url = manga.thumbnail_url
                    ?: cards(first).firstOrNull()?.cover
                created.genre = first.select("a.album-tag")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.status = SManga.UNKNOWN
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val subAlbums = collectSubAlbums(manga.url, first)
            if (subAlbums.isNotEmpty()) {
                // ?sort=az order is ascending; the app lists newest
                // first, so reverse and number by position.
                subAlbums.mapIndexed { index, card ->
                    SChapter.create().also { chapter ->
                        chapter.url = card.url
                        chapter.name = card.title
                        chapter.chapter_number = (index + 1).toFloat()
                    }
                }.reversed()
            } else if (pictureUrls(first).isNotEmpty()) {
                listOf(
                    SChapter.create().also { chapter ->
                        chapter.url = manga.url
                        chapter.name = "Gallery"
                        chapter.chapter_number = 1f
                    },
                )
            } else {
                throw IOException(
                    "Tidak ada bab yang ditemukan / no chapters " +
                        "found — buka di WebView / open in WebView: " +
                        "$baseUrl${manga.url}",
                )
            }
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    /** Sub-albums directly under [parentUrl], following ?page=N. */
    private suspend fun collectSubAlbums(
        parentUrl: String,
        first: Document,
    ): List<Card> {
        fun direct(doc: Document): List<Card> = cards(doc).filter {
            it.url.startsWith("$parentUrl/") &&
                !it.url.removePrefix("$parentUrl/").contains("/")
        }
        val firstCards = direct(first)
        if (firstCards.size < 80) return firstCards
        // Big category: page links run to ?page=26 (Various
        // Authors). Fetch the remaining pages in parallel.
        val maxPage = Regex("""[?&]page=(\d+)""")
            .findAll(first.html())
            .mapNotNull { it.groupValues[1].toIntOrNull() }
            .maxOrNull()?.coerceAtMost(30) ?: 1
        if (maxPage <= 1) return firstCards
        val rest = coroutineScope {
            (2..maxPage).map { page ->
                async {
                    runCatching {
                        direct(
                            fetchDocument(
                                "$baseUrl$parentUrl?sort=az&page=$page",
                            ),
                        )
                    }.getOrDefault(emptyList())
                }
            }.awaitAll()
        }
        return (firstCards + rest.flatten()).distinctBy { it.url }
    }

    private fun pictureUrls(doc: Document): List<String> =
        doc.select("a[href^=/pic/] img").mapNotNull { img ->
            img.attr("src").takeIf { it.contains("/thumb/") }
                ?.let { absolutize(it.replace("/thumb/", "/medium/")) }
        }.distinct()

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val images = collectPictures(chapter.url, depth = 0)
            .distinct().take(1000)
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka chapter di WebView / open the chapter in " +
                    "WebView: $baseUrl${chapter.url}",
            )
        }
        return images.mapIndexed { index, url -> Page(index, "", url) }
    }

    private suspend fun collectPictures(
        url: String,
        depth: Int,
    ): List<String> {
        val doc = fetchDocument("$baseUrl$url?sort=az")
        val pictures = pictureUrls(doc).toMutableList()
        if (pictures.isNotEmpty()) {
            // Leaf albums paginate pictures like listings do.
            var page = 1
            var lastCount = pictures.size
            while (lastCount >= 80 && page < 20) {
                page++
                val next = runCatching {
                    pictureUrls(
                        fetchDocument("$baseUrl$url?sort=az&page=$page"),
                    )
                }.getOrDefault(emptyList())
                if (next.isEmpty()) break
                pictures += next
                lastCount = next.size
            }
            return pictures
        }
        if (depth >= 3) return emptyList()
        val subAlbums = collectSubAlbums(url, doc)
        val collected = mutableListOf<String>()
        for (sub in subAlbums) {
            collected += collectPictures(sub.url, depth + 1)
            if (collected.size >= 1000) break
        }
        return collected
    }

    override suspend fun getImageUrl(page: Page): String = page.imageUrl!!

    private fun absolutize(url: String): String = when {
        url.startsWith("http") -> url
        url.startsWith("/") -> baseUrl + url
        else -> "$baseUrl/$url"
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers))
            .awaitSuccessRetry().use { it.body.string() }
        if (body.contains("Just a moment") &&
            !body.contains("a-click")
        ) {
            throw IOException(
                "Situs meminta verifikasi — buka situs di WebView " +
                    "dulu / open the site in WebView first: $url",
            )
        }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException(
            "HTTP gagal / request failed: ${e.message} — $url", e,
        )
    }
}
