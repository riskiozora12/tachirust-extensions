package eu.kanade.tachiyomi.extension.id.pixhentaitr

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
import java.util.Locale
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException

/**
 * Pix Hentai (pixhentai.com): WordPress OceanWP doujin site, live-tested
 * 27 Dec 2026. Each post is one complete doujin: listing cards are
 * article.blog-entry (h2.blog-entry-title a + .thumbnail img), detail
 * images live in .entry-content, genres are /genre/<slug>/ archives,
 * search is /?s=<query>. One synthetic chapter per post.
 * Popular (29 Dec 2026): site has no views counter; WordPress
 * orderby=comment_count gives a real most-commented order that
 * differs from Latest (previously both used the homepage list,
 * so Terbaru/Jelajahi were identical). Search-result articles
 * lack the blog-entry class, so cards match article.entry.
 * Own extension + site logo icon (Pixhentai-logo.png 169x44, padded).
 */
class PixHentai : HttpSource() {
    init { HostLock.verify() }

    override val name = "Pix Hentai"
    override val baseUrl = "https://pixhentai.com"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    private class GenreFilter(name: String, val slug: String) : Filter.TriState(name)
    private class GenreGroup(genres: List<Pair<String, String>>) :
        Filter.Group<GenreFilter>("Genre", genres.map { GenreFilter(it.first, it.second) })

    override fun getFilterList(): FilterList = FilterList(GenreGroup(GENRES))

    override suspend fun getPopularManga(page: Int): MangasPage = fetchList(popularUrl(page))
    override suspend fun getLatestUpdates(page: Int): MangasPage = fetchList(listUrl(page))

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val included = mutableListOf<String>()
        val excluded = mutableSetOf<String>()
        filters.forEach { filter ->
            if (filter is GenreGroup) {
                filter.state.forEach { g ->
                    when (g.state) {
                        Filter.TriState.STATE_INCLUDE -> included += g.slug
                        Filter.TriState.STATE_EXCLUDE ->
                            excluded += g.name.lowercase(Locale.ROOT)
                    }
                }
            }
        }
        val genre = included.firstOrNull().orEmpty()
        val url = when {
            genre.isNotBlank() -> if (page > 1) "$baseUrl/genre/$genre/page/$page/" else "$baseUrl/genre/$genre/"
            query.isNotBlank() -> listUrl(page).toHttpUrl().newBuilder()
                .addQueryParameter("s", query)
                .build().toString()
            else -> listUrl(page)
        }
        val result = fetchList(url, emptyIsError = query.isBlank() && genre.isBlank())
        val extra = included.drop(1)
        val filtered = result.mangas.filter { manga ->
            val genres = manga.genre.orEmpty().split(",")
                .map { it.trim().lowercase(Locale.ROOT).replace(' ', '-') }
            (extra.isEmpty() || genres.containsAll(extra)) &&
                genres.none { it.replace('-', ' ') in excluded } &&
                (genre.isBlank() || query.isBlank() ||
                    manga.title.contains(query.trim(), true))
        }
        return MangasPage(filtered, result.hasNextPage)
    }

    private fun listUrl(page: Int): String = if (page > 1) "$baseUrl/page/$page/" else "$baseUrl/"

    private fun popularUrl(page: Int): String =
        listUrl(page) + "?orderby=comment_count&order=desc"

    private suspend fun fetchList(
        url: String,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val doc = fetchDocument(url)
        val mangas = doc.select("article.entry").mapNotNull { article ->
            val link = article.selectFirst("h2.blog-entry-title a, .blog-entry-title a, h2.entry-title a, h2 a") ?: return@mapNotNull null
            val href = link.absUrl("href")
            val title = link.text().trim()
            if (href.isBlank() || title.isBlank()) return@mapNotNull null
            SManga.create().also { created ->
                created.url = pathOf(href)
                created.title = title
                created.thumbnail_url = article.selectFirst(".thumbnail img, img")?.let { img ->
                    img.absUrl("data-src").ifBlank { img.absUrl("src") }.ifBlank { null }
                }
                created.genre = article.classNames()
                    .filter { it.startsWith("category-") }
                    .joinToString { it.removePrefix("category-").replace('-', ' ') }
                    .ifBlank { null }
                created.status = SManga.UNKNOWN
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && emptyIsError) throw IOException("Tidak ada hasil / no results — $url")
        val hasNext = doc.selectFirst("a.next.page-numbers, .pagination a.next") != null
        return MangasPage(mangas, mangas.isNotEmpty() && hasNext)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val doc = fetchDocument(baseUrl + manga.url)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = doc.selectFirst("h1.entry-title, h1")?.text()?.trim()?.ifBlank { null } ?: manga.title
                created.thumbnail_url = doc.selectFirst("meta[property=og:image]")?.attr("content")?.ifBlank { null }
                    ?: manga.thumbnail_url
                created.description = doc.select(".entry-content p").joinToString("\n\n") { it.text().trim() }
                    .ifBlank { null }
                created.genre = doc.select("a[href*=/genre/]").map { it.text().trim() }
                    .filter { it.isNotBlank() }.distinct().joinToString().ifBlank { null }
                created.status = SManga.UNKNOWN
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            listOf(
                SChapter.create().also { created ->
                    created.url = manga.url
                    created.name = "Chapter 1"
                    created.chapter_number = 1f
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
        val images = doc.select(".entry-content img").mapNotNull { img ->
            img.absUrl("data-src").ifBlank { img.absUrl("src") }.ifBlank { null }
        }.filter { !it.contains("logo", ignoreCase = true) }.distinct()
        if (images.isEmpty()) throw IOException("Tidak ada halaman gambar / no page images — $url")
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document {
        val body = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        return Jsoup.parse(body, url)
    }

    private fun pathOf(href: String): String = runCatching {
        href.toHttpUrl().encodedPath
    }.getOrDefault(href.trim().removePrefix(baseUrl))

    companion object {
        // Top categories from /wp-json/wp/v2/categories (live 27 Dec 2026).
        private val GENRES = listOf(
            "Sub Indo" to "komik-hentai-indonesia", "Big Boobs" to "big-boobs",
            "Toket Besar" to "toket-besar", "Doggy" to "doggy", "Blowjob" to "blowjob",
            "Doujinshi" to "doujinshi", "Big Butt" to "big-butt", "Uncensored" to "uncensored",
            "Milf" to "milf", "Large Breasts" to "large-breasts", "Housewife" to "housewife",
            "Cheating" to "cheating", "Selingkuh" to "selingkuh", "Full Color" to "full-color",
            "Paizuri" to "paizuri", "Berwarna" to "berwarna", "Breast Sucking" to "breast-sucking",
            "Fingering" to "fingering", "Netorare" to "netorare", "Stockings" to "stockings",
            "Bedroom" to "bedroom", "Handjob" to "handjob", "Anal" to "anal",
            "Threesome" to "threesome", "Vanilla" to "vanilla", "Sedarah" to "sedarah",
            "Anime" to "anime", "Glasses" to "glasses", "Bikini" to "bikini",
        )
    }
}
