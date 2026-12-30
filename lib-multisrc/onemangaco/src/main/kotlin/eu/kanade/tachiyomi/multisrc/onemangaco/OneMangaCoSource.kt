package eu.kanade.tachiyomi.multisrc.onemangaco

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
 * 1Manga.co (https://1manga.co) dedicated parser, 29 Dec 2026.
 *
 * User screenshot: detail Hardcore Leveling Warrior showed
 * 0 chapters with HTTP 403 on /manga/hardcore-leveling-warrior.
 * The module used the generic engine, whose listing probing
 * burst (many guessed WordPress/theme URLs in a row) trips the
 * site's bot protection, so the detail request right after it
 * was answered 403. The same URL is a plain 200 with a single
 * request: verified live 29 Dec 2026 via impit_tls from the VM
 * and via the phone proxy (Indonesian IP), and with curl under
 * okhttp/mobile/desktop user agents. 1manga.co is a
 * MangaHub-family site (upstream Keiyoushi OneMangaCo, theme
 * mangahub), server-rendered, so no probing is needed at all:
 * one request per screen here.
 *
 * Verified live 29 Dec 2026:
 *  - Popular: /popular[/page/N] (30 .media-manga cards/page,
 *    title .media-heading a, cover img.manga-thumb
 *    thumb.mghcdn.com).
 *  - Latest: /updates[/page/N], same cards.
 *  - Search: /search?q=<query>, same cards, one page
 *    (11 cards for "naruto"); no next page is offered.
 *  - Detail: /manga/<slug>, h1 title, Author/Artist/Status
 *    label rows, a.label.genre-label genres, p.ZyMp7
 *    description, chapters a._3pfyN linking
 *    /chapter/<slug>/chapter-<n> with "#<n> - Chapter <n>" and
 *    a relative date (495 chapters on the sampled title).
 *  - Reader: /chapter/<slug>/chapter-<n> carries the page
 *    images as img src imgx.mghcdn.com/<slug>/<n>/<page>.webp
 *    (6 pages on chapter 494).
 * versionId = 2, host-locked, own icon.
 */
abstract class OneMangaCoSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "1Manga.co"
    override val lang = "en"
    override val baseUrl = "https://1manga.co"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA so any
    // clearance solved in WebView stays valid.
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")


    private class SortFilter : Filter.Select<String>(
        "Sort",
        arrayOf("Popular", "Latest", "New", "Completed"),
    ) {
        val path: String
            get() = arrayOf(
                "/popular", "/updates", "/new", "/completed",
            )[state]
    }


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
        "Genre (gabungan)",
        listOf(
            "Action" to "action", "Adaptation" to "adaptation", "Adventure" to "adventure",
            "Animals" to "animals", "Award winning" to "award-winning", "Comedy" to "comedy",
            "Crime" to "crime", "Delinquents" to "delinquents", "Demons" to "demons",
            "Drama" to "drama", "Erotica" to "erotica", "Fantasy" to "fantasy",
            "Full color" to "full-color", "Ghosts" to "ghosts", "Gore" to "gore",
            "Harem" to "harem", "Historical" to "historical", "Horror" to "horror",
            "Isekai" to "isekai", "Long strip" to "long-strip", "Magic" to "magic",
            "Manhua" to "manhua", "Manhwa" to "manhwa", "Martial arts" to "martial-arts",
            "Mature" to "mature", "Military" to "military", "Monsters" to "monsters",
            "Mystery" to "mystery", "Philosophical" to "philosophical", "Pornographic" to "pornographic",
            "Post-apocalyptic" to "post-apocalyptic", "Psychological" to "psychological", "Reincarnation" to "reincarnation",
            "Romance" to "romance", "Safe" to "safe", "School life" to "school-life",
            "Sci-fi" to "sci-fi", "Seinen" to "seinen", "Sexual violence" to "sexual-violence",
            "Shounen" to "shounen", "Slice of life" to "slice-of-life", "Sports" to "sports",
            "Suggestive" to "suggestive", "Superhero" to "superhero", "Superhuman" to "supernatural",
            "Survival" to "survival", "Thriller" to "thriller", "Time travel" to "time-travel",
            "Tragedy" to "tragedy", "Web comic" to "web-comic", "Webtoons" to "webtoons",
            "Wuxia" to "wuxia",
        ),
    )

    override fun getFilterList(): FilterList = FilterList(
        eu.kanade.tachiyomi.source.model.Filter.Header(
            "Genre tercentang digabung (OR); situs hanya " +
                "mendukung satu genre per permintaan",
        ),
        SortFilter(),
        GenreGroup(),
    )


    override suspend fun getPopularManga(page: Int): MangasPage =
        listingPage("/popular", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listingPage("/updates", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        // Checklist 31 Dec 2026: arsip /genre/<slug> satu
        // saja (koma kosong, search genre[] 500), multi =
        // gabungan/OR tiap genre label jujur. Query teks +
        // genre/sort error terlihat, tidak dibuang senyap.
        val genres = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.values.orEmpty()
        if (query.isNotBlank()) {
            if (genres.isNotEmpty()) {
                throw IOException(
                    "Kosongkan pencarian untuk memakai filter " +
                        "genre / clear search to use genre filter",
                )
            }
            if (page > 1) return MangasPage(emptyList(), false)
            val url = "$baseUrl/search?q=" +
                URLEncoder.encode(query.trim(), "UTF-8")
            return MangasPage(parseCards(fetchDocument(url)), false)
        }
        if (genres.isEmpty()) {
            val sort = filters.filterIsInstance<SortFilter>()
                .firstOrNull()?.path ?: "/popular"
            return listingPage(sort, page)
        }
        if (genres.size > 12) {
            throw IOException(
                "Maksimal 12 genre sekaligus / max 12 genres",
            )
        }
        val mangas = mutableListOf<SManga>()
        var hasNext = false
        for (genre in genres) {
            val path = "/genre/$genre"
            val url = if (page > 1) {
                "$baseUrl$path/page/$page"
            } else {
                "$baseUrl$path"
            }
            val doc = fetchDocument(url)
            mangas += parseCards(doc)
            if (doc.select("a[href]").any {
                    it.absUrl("href")
                        .contains("$path/page/${page + 1}")
                }
            ) {
                hasNext = true
            }
        }
        val deduped = mangas.distinctBy { it.url }
        if (deduped.isEmpty() && page == 1) {
            throw IOException(
                "Daftar kosong / empty list — genre terpilih",
            )
        }
        return MangasPage(deduped, deduped.isNotEmpty() && hasNext)
    }

    private suspend fun listingPage(path: String, page: Int): MangasPage {
        val url = if (page > 1) "$baseUrl$path/page/$page" else "$baseUrl$path"
        val doc = fetchDocument(url)
        val mangas = parseCards(doc)
        if (mangas.isEmpty() && page == 1) {
            throw IOException(
                "Daftar kosong / empty list — buka situs di " +
                    "WebView dulu / open the site in WebView " +
                    "first: $url",
            )
        }
        val hasNext = doc.select("a[href]")
            .any { it.absUrl("href").contains("$path/page/${page + 1}") }
        return MangasPage(mangas, hasNext)
    }

    private fun parseCards(doc: Document): List<SManga> =
        doc.select(".media-manga").mapNotNull { card ->
            val link = card.selectFirst(".media-heading a[href]")
                ?: return@mapNotNull null
            val title = link.text().trim().takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val path = link.absUrl("href").removePrefix(baseUrl)
                .takeIf { it.startsWith("/manga/") }
                ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = path
                manga.thumbnail_url = card.selectFirst("img.manga-thumb")
                    ?.absUrl("src")?.takeIf { it.isNotBlank() }
            }
        }.distinctBy { it.url }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = doc.selectFirst("h1")?.ownText()?.trim()
                    ?.takeIf { it.isNotBlank() } ?: manga.title
                created.thumbnail_url = doc
                    .selectFirst("img[src*=thumb.mghcdn.com]")
                    ?.absUrl("src")?.takeIf { it.isNotBlank() }
                    ?: manga.thumbnail_url
                created.author = labelValue(doc, "Author")
                created.artist = labelValue(doc, "Artist")
                created.genre = doc.select("a.label.genre-label")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.description = doc.selectFirst("p.ZyMp7")
                    ?.text()?.trim()?.takeIf { it.isNotBlank() }
                created.status = when (labelValue(doc, "Status")?.lowercase()) {
                    "ongoing" -> SManga.ONGOING
                    "completed", "complete" -> SManga.COMPLETED
                    else -> SManga.UNKNOWN
                }
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select("a._3pfyN[href]").mapNotNull { link ->
                val path = link.absUrl("href").removePrefix(baseUrl)
                    .takeIf { it.startsWith("/chapter/") }
                    ?: return@mapNotNull null
                val name = link.selectFirst("._2IG5P")?.text()
                    ?.trim()?.removePrefix("-")?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?: link.text().trim().takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                SChapter.create().also { chapter ->
                    chapter.url = path
                    chapter.name = name
                    chapter.chapter_number = CHAPTER_NUMBER_REGEX
                        .find(name)?.groupValues?.get(1)?.toFloatOrNull()
                        ?: -1f
                    chapter.date_upload = parseRelativeDate(
                        link.selectFirst("small")?.text().orEmpty(),
                    )
                }
            }.distinctBy { it.url }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException(
                "Tidak ada bab ditemukan / no chapters found — " +
                    "buka judul ini di WebView / open this title " +
                    "in WebView: ${baseUrl + manga.url}",
            )
        }
        return SMangaUpdate(details, chapterList)
    }

    /** Value next to a detail label row ("Author", "Status", ...). */
    private fun labelValue(doc: Document, label: String): String? =
        doc.select("span._3SlhO")
            .firstOrNull { it.text().trim().equals(label, true) }
            ?.nextElementSibling()?.text()?.trim()
            ?.takeIf { it.isNotBlank() }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val doc = fetchDocument(url)
        val images = doc.select("img[src*=imgx.mghcdn.com]")
            .map { it.absUrl("src") }
            .filter { it.isNotBlank() }
            .distinct()
            .sortedBy { image ->
                PAGE_NUMBER_REGEX.find(image)?.groupValues?.get(1)
                    ?.toIntOrNull() ?: Int.MAX_VALUE
            }
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka bab ini di WebView / open this chapter " +
                    "in WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    /** "2 hours ago" / "2 weeks ago" / "a day ago" -> epoch ms. */
    private fun parseRelativeDate(text: String): Long {
        val match = RELATIVE_DATE_REGEX.find(text.trim().lowercase())
            ?: return 0L
        val amount = match.groupValues[1].let {
            if (it == "a" || it == "an") 1L else it.toLongOrNull() ?: return 0L
        }
        val unitMs = when (match.groupValues[2]) {
            "minute", "minutes" -> 60_000L
            "hour", "hours" -> 3_600_000L
            "day", "days" -> 86_400_000L
            "week", "weeks" -> 604_800_000L
            "month", "months" -> 2_592_000_000L
            "year", "years" -> 31_536_000_000L
            else -> return 0L
        }
        return System.currentTimeMillis() - amount * unitMs
    }

    private suspend fun fetchDocument(url: String): Document = try {
        val body = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry()
                .use { it.body.string() }
        } catch (e: IOException) {
            // The site is normal in WebView; a lone 403 here is
            // bot-filtering of this request, not proof of rate
            // limiting. Retry once slowly with browser-like
            // Accept headers before giving up.
            if (e.message?.contains("HTTP 403") != true) throw e
            kotlinx.coroutines.delay(2_000)
            val retryHeaders = headersBuilder()
                .set(
                    "Accept",
                    "text/html,application/xhtml+xml," +
                        "application/xml;q=0.9,*/*;q=0.8",
                )
                .set("Upgrade-Insecure-Requests", "1")
                .build()
            client.newCall(GET(url, retryHeaders)).awaitSuccessRetry()
                .use { it.body.string() }
        }
        val head = body.take(20_000)
        if (head.contains("Just a moment", ignoreCase = true) ||
            head.contains("Attention Required", ignoreCase = true)
        ) {
            throw IOException(
                "Situs minta verifikasi — buka situs di WebView, " +
                    "selesaikan, lalu coba lagi / site asks for " +
                    "verification, open it in WebView first: $baseUrl/",
            )
        }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        if (e.message?.contains("HTTP 403") == true ||
            e.message?.contains("HTTP 429") == true
        ) {
            throw IOException(
                "Situs menolak permintaan extension (HTTP " +
                    "403/429) padahal web normal — buka judul " +
                    "ini di WebView sekali lalu coba lagi / " +
                    "site rejected the extension request, open " +
                    "it in WebView once then retry: $url",
                e,
            )
        }
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private val GENRES: List<Pair<String, String>> = listOf(
            "Action" to "action", "Adaptation" to "adaptation", "Adventure" to "adventure", "Animals" to "animals", "Award winning" to "award-winning", "Comedy" to "comedy", "Crime" to "crime", "Delinquents" to "delinquents", "Demons" to "demons", "Drama" to "drama", "Erotica" to "erotica", "Fantasy" to "fantasy", "Full color" to "full-color", "Ghosts" to "ghosts", "Gore" to "gore", "Harem" to "harem", "Historical" to "historical", "Horror" to "horror", "Isekai" to "isekai", "Long strip" to "long-strip", "Magic" to "magic", "Manhua" to "manhua", "Manhwa" to "manhwa", "Martial arts" to "martial-arts", "Mature" to "mature", "Military" to "military", "Monsters" to "monsters", "Mystery" to "mystery", "Philosophical" to "philosophical", "Pornographic" to "pornographic", "Post-apocalyptic" to "post-apocalyptic", "Psychological" to "psychological", "Reincarnation" to "reincarnation", "Romance" to "romance", "Safe" to "safe", "School life" to "school-life", "Sci-fi" to "sci-fi", "Seinen" to "seinen", "Sexual violence" to "sexual-violence", "Shounen" to "shounen", "Slice of life" to "slice-of-life", "Sports" to "sports", "Suggestive" to "suggestive", "Superhero" to "superhero", "Superhuman" to "supernatural", "Survival" to "survival", "Thriller" to "thriller", "Time travel" to "time-travel", "Tragedy" to "tragedy", "Web comic" to "web-comic", "Webtoons" to "webtoons", "Wuxia" to "wuxia",
        )
        private val CHAPTER_NUMBER_REGEX =
            Regex("""(\d+(?:\.\d+)?)""")
        private val PAGE_NUMBER_REGEX = Regex("""/(\d+)\.webp""")
        private val RELATIVE_DATE_REGEX =
            Regex("""(\d+|a|an)\s+(minute|minutes|hour|hours|day|days|week|weeks|month|months|year|years)\s+ago""")
    }
}
