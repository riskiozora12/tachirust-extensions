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


    private class SortFilter : Filter.Select<String>("Urutan", SORT_NAMES) {
        val value: String get() = SORT_VALUES[state]
    }
    private class GenreFilter(name: String, val slug: String) : Filter.TriState(name)
    private class GenreGroup(genres: List<Pair<String, String>>) :
        Filter.Group<GenreFilter>("Genre", genres.map { GenreFilter(it.first, it.second) })

    override fun getFilterList(): FilterList = FilterList(SortFilter(), GenreGroup(GENRES))

    override suspend fun getPopularManga(page: Int): MangasPage = fetchList(popularUrl(page))
    override suspend fun getLatestUpdates(page: Int): MangasPage = fetchList(listUrl(page))

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val included = mutableListOf<String>()
        val excluded = mutableSetOf<String>()
        var sort = ""
        filters.forEach { filter ->
            if (filter is SortFilter) sort = filter.value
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
        val sortedUrl = if (sort.isBlank()) url else url.toHttpUrl().newBuilder()
            .addQueryParameter("orderby", sort.substringBefore(":"))
            .addQueryParameter("order", sort.substringAfter(":", "desc"))
            .build().toString()
        val result = fetchList(sortedUrl, emptyIsError = query.isBlank() && genre.isBlank())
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
        private val SORT_NAMES = arrayOf("Default", "Terbaru", "Populer", "A-Z", "Acak")
        private val SORT_VALUES = arrayOf("", "date:desc", "comment_count:desc", "title:asc", "rand:desc")
        // Full category list from WP REST categories, live 29 Dec 2026.
        private val GENRES = listOf("3D" to "3d", "Anal" to "anal", "Anime" to "anime", "Athlete" to "athlete", "Attack On Titan" to "attack-on-titan", "Bath" to "bath", "BBW" to "bbw", "Beach" to "beach", "Bedroom" to "bedroom", "Berwarna" to "berwarna", "Best" to "best", "Big Boobs" to "big-boobs", "Big butt" to "big-butt", "Bikini" to "bikini", "Blackmail" to "blackmail", "Blowjob" to "blowjob", "Bondage" to "bondage", "Breast Expansion" to "breast-expansion", "Breast Feeding" to "breast-feeding", "Breast Sucking" to "breast-sucking", "Bukkake" to "bukkake", "Cheating" to "cheating", "Chubby" to "chubby", "Classroom" to "classroom", "Comedy" to "comedy", "Consensual" to "consensual", "Cosplay" to "cosplay", "Cousin" to "cousin", "Cowgirl" to "cowgirl", "Daughter" to "daughter", "Doctor" to "doctor", "Doggy" to "doggy", "Double Penetration" to "double-penetration", "Doujinshi" to "doujinshi", "Dragon Ball" to "dragon-ball", "Drama" to "drama", "English Translated" to "english-translated", "Fantasy" to "fantasy", "Fat" to "fat", "Festival" to "festival", "Fingering" to "fingering", "Footjob" to "footjob", "Full Color" to "full-color", "Futanari" to "futanari", "Gangbang" to "gangbang", "Giantess" to "giantess", "Girlfriend" to "girlfriend", "Girls und Panzer" to "girls-und-panzer", "Glasses" to "glasses", "Groping" to "groping", "Gundam Seed Destiny" to "gundam-seed-destiny", "Handjob" to "handjob", "Harem" to "harem", "Hinata" to "hinata", "Horror" to "horror", "Hospital" to "hospital", "Hot pants" to "hot-pants", "Hotel" to "hotel", "Housewife" to "housewife", "Hypnosis" to "hypnosis", "Impregnation" to "impregnation", "Kantai Collection" to "kantai-collection", "Kimono" to "kimono", "Large Breasts" to "large-breasts", "Lolicon" to "lolicon", "Macross Frontier" to "macross-frontier", "Masturbation" to "masturbation", "Milf" to "milf", "Missionary" to "missionary", "Modern" to "modern", "Mom" to "mom", "Mother" to "mother", "Naruto" to "naruto", "Netorare" to "netorare", "Ngentot Mama" to "ngentot-mama", "Ngentot Tante" to "ngentot-tante", "Nurse" to "nurse", "Office lady" to "office-lady", "One Piece" to "one-piece", "Outdoor" to "outdoor", "Paizuri" to "paizuri", "Pantyhose" to "pantyhose", "Pemerkosaan" to "pemerkosaan", "Perawan" to "perawan", "Pokemon" to "pokemon", "Pool" to "pool", "Pregnant" to "pregnant", "Public Fuck" to "public-fuck", "Restaurant" to "restaurant", "Restroom" to "restroom", "Romance" to "romance", "Sakura" to "sakura", "School" to "school", "Sedarah" to "sedarah", "Selingkuh" to "selingkuh", "Sex Toys" to "sex-toys", "Shotacon" to "shotacon", "Shower" to "shower", "Small Breasts" to "small-breasts", "Small Tits" to "small-tits", "Spiderman" to "spiderman", "Step Father" to "step-father", "Step Mom" to "step-mom", "Step Mother" to "step-mother", "Step Sister" to "step-sister", "Stockings" to "stockings", "Student" to "student", "Sub Indo" to "komik-hentai-indonesia", "Superhero" to "superhero", "Swimsuit" to "swimsuit", "Teacher" to "teacher", "Teenager" to "teenager", "The Avengers" to "the-avengers", "Threesome" to "threesome", "Toilet" to "toilet", "Toket Besar" to "toket-besar", "Twintails" to "twintails", "Uncategorized" to "uncategorized", "Uncensored" to "uncensored", "Uncle" to "uncle", "Uniform" to "uniform", "Vanilla" to "vanilla", "Virgin" to "virgin", "Warrior" to "warrior", "Wife" to "wife", "Workmate" to "workmate", "Yuri" to "yuri")
    }
}
