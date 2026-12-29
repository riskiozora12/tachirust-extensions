package eu.kanade.tachiyomi.multisrc.xcomic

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
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException

/**
 * XCOMIC (https://xcomic.me) dedicated parser, 29 Dec 2026.
 *
 * User screenshot: Popular stuck at 5 titles + "Hasil tidak
 * ditemukan", detail Tutor's Efforts showed 9 of 124 chapters,
 * every date "Hari Ini". The module pointed at the generic
 * engine, which guessed WordPress routes on this Qwik SSR
 * aggregator and only read the homepage widget + the 9
 * per-source latest-chapter links on the title page.
 *
 * Verified live 29 Dec 2026 via phone proxy (VM egress times
 * out on this host); no upstream Keiyoushi parser exists:
 *  - Browse/search: /search?sortby=field_follow (Popular),
 *    field_update (Latest), word=<q> (search), page=N,
 *    48 cards/page: a[href^=/title/] > img[alt][src=/_f/...].
 *  - Detail: /title/<id> h1, meta description, a[href^=/tag/],
 *    and a "Sources N" grid: each /source/<id> block carries
 *    "<count> chapters" + scanlator badge. Chapters live on
 *    the source page, not the title page (Tutor's Efforts:
 *    9 sources, best 114 chapters, merged ~124).
 *  - Source page: a[href^=/chapter/] "Chapter N" rows with
 *    time[data-time] epoch ms (real dates, not "Hari Ini").
 *  - Reader: /chapter/<id> embeds "imageUrls":[...] in the
 *    Qwik state (122 pages for Chapter 124), images on
 *    iNN.imgNN.org. No <img> tags in the SSR HTML.
 * Genre filter added 29 Dec 2026 (user: no genre filter):
 * TriState over the site's 128 genres, genres_in/genres_ex.
 * Chapters merged across sources (cap 12, most chapters
 * first), deduped by chapter number, scanlator = source
 * badge. No desktop UA override. versionId = 2, host-locked.
 */
open class XComicSource(
    override val lang: String = "en",
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "XCOMIC"
    override val baseUrl = "https://xcomic.me"
    override val supportsLatest = true
    override val versionId = 2

    override suspend fun getPopularManga(page: Int): MangasPage =
        browse(page, sortby = "field_follow")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        browse(page, sortby = "field_update")

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val included = mutableListOf<String>()
        val excluded = mutableListOf<String>()
        filters.filterIsInstance<GenreGroup>()
            .flatMap { it.state }
            .forEach { genre ->
                when (genre.state) {
                    Filter.TriState.STATE_INCLUDE -> included += genre.slug
                    Filter.TriState.STATE_EXCLUDE -> excluded += genre.slug
                }
            }
        return browse(
            page,
            sortby = filters.filterIsInstance<SortFilter>()
                .firstOrNull()?.value,
            word = query.trim(),
            genresIn = included,
            genresEx = excluded,
        )
    }

    override fun getFilterList(): FilterList = FilterList(
        SortFilter(),
        Filter.Header("Genre: ketuk untuk sertakan, ketuk lagi untuk kecualikan"),
        GenreGroup(GENRES),
    )


    private class SortFilter : Filter.Select<String>(
        "Urutan",
        arrayOf("Terbaru", "Populer", "Rating", "A-Z", "Z-A", "Chapter Terbanyak"),
    ) {
        val value: String get() = arrayOf("field_update", "field_follow", "field_score", "field_name_asc", "field_name_desc", "field_chapter")[state]
    }
    private class GenreFilter(name: String, val slug: String) :
        Filter.TriState(name)

    private class GenreGroup(genres: List<Pair<String, String>>) :
        Filter.Group<GenreFilter>(
            "Genre",
            genres.map { (name, slug) -> GenreFilter(name, slug) },
        )

    private suspend fun browse(
        page: Int,
        sortby: String? = null,
        word: String? = null,
        genresIn: List<String> = emptyList(),
        genresEx: List<String> = emptyList(),
    ): MangasPage {
        val url = "$baseUrl/search".toHttpUrl().newBuilder().apply {
            if (!sortby.isNullOrBlank()) addQueryParameter("sortby", sortby)
            if (!word.isNullOrBlank()) addQueryParameter("word", word)
            // Site URL builder (verified live 29 Dec 2026):
            // genres_in=action,romance / genres_ex=... slugs from
            // the _categorys state; query + genre combine.
            if (genresIn.isNotEmpty()) {
                addQueryParameter("genres_in", genresIn.joinToString(","))
            }
            if (genresEx.isNotEmpty()) {
                addQueryParameter("genres_ex", genresEx.joinToString(","))
            }
            addQueryParameter("page", page.toString())
        }.build().toString()
        val doc = fetchDocument(url)
        val mangas = parseCards(doc)
        if (mangas.isEmpty() && page == 1) {
            throw IOException(
                "Tidak ada judul ditemukan / no titles — buka di WebView: $url",
            )
        }
        return MangasPage(mangas, mangas.size >= PAGE_SIZE)
    }

    private fun parseCards(doc: Document): List<SManga> =
        doc.select("a[href^=/title/]").mapNotNull { anchor ->
            val img = anchor.selectFirst("img[alt][src]") ?: return@mapNotNull null
            val title = img.attr("alt").trim()
            val href = anchor.attr("href").substringBefore('?')
            if (title.isEmpty() || !href.matches(TITLE_PATH)) {
                return@mapNotNull null
            }
            SManga.create().also { manga ->
                manga.title = title
                manga.url = href
                manga.thumbnail_url = absolute(img.attr("src"))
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
        val details = if (fetchDetails) parseDetails(doc, manga) else manga
        val chapterList = if (fetchChapters) {
            fetchChapters(doc, manga)
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    private fun parseDetails(doc: Document, manga: SManga): SManga {
        val title = doc.selectFirst("h1 a")?.text()?.trim()
            ?: doc.selectFirst("h1")?.text()?.trim()
        if (title.isNullOrEmpty()) {
            throw IOException(
                "Judul tidak ditemukan / title not found — " +
                    "buka di WebView: $baseUrl${manga.url}",
            )
        }
        return SManga.create().also { details ->
            details.url = manga.url
            details.title = title
            details.thumbnail_url = doc
                .selectFirst("img[src^=/_f/]")?.attr("src")
                ?.let { absolute(it) } ?: manga.thumbnail_url
            details.description = doc
                .selectFirst("meta[name=description]")?.attr("content")
                ?.trim()?.ifEmpty { null }
            details.genre = doc.select("a[href^=/tag/]")
                .map { it.text().trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .joinToString()
                .ifEmpty { null }
            val authors = doc.select("a[href^=/search?word=]")
                .map { it.text().trim() }
                .filter { it.isNotEmpty() }
                .distinct()
            details.author = authors.firstOrNull()
            details.artist = authors.getOrNull(1)
            val text = doc.body().text().lowercase()
            details.status = when {
                "releasing" in text || "ongoing" in text -> SManga.ONGOING
                "completed" in text || "finished" in text -> SManga.COMPLETED
                "hiatus" in text -> SManga.ON_HIATUS
                "cancelled" in text || "dropped" in text -> SManga.CANCELLED
                else -> SManga.UNKNOWN
            }
        }
    }

    private data class SourceBlock(
        val path: String,
        val count: Int,
        val scanlator: String?,
    )

    private fun parseSources(doc: Document): List<SourceBlock> =
        doc.select("a[href^=/source/]").mapNotNull { anchor ->
            val path = anchor.attr("href").substringBefore('?')
            if (!path.matches(SOURCE_PATH)) return@mapNotNull null
            var node = anchor.parent()
            var blockText = ""
            var scanlator: String? = null
            var depth = 0
            while (node != null && depth < 6) {
                val text = node.text()
                if (text.contains("chapters")) {
                    blockText = text
                    scanlator = node.select("span")
                        .map { it.text().trim() }
                        .lastOrNull {
                            it.isNotEmpty() &&
                                !it.startsWith("#") &&
                                it.length < 60 &&
                                !it.contains("chapters")
                        }
                    break
                }
                node = node.parent()
                depth++
            }
            val count = CHAPTER_COUNT.find(blockText)
                ?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull() ?: 0
            SourceBlock(path, count, scanlator)
        }.distinctBy { it.path }
            .sortedByDescending { it.count }
            .take(MAX_SOURCES)

    private suspend fun fetchChapters(
        doc: Document,
        manga: SManga,
    ): List<SChapter> {
        val sources = parseSources(doc)
        if (sources.isEmpty()) {
            throw IOException(
                "Tidak ada bab ditemukan / no chapters — " +
                    "buka di WebView: $baseUrl${manga.url}",
            )
        }
        val merged = LinkedHashMap<String, SChapter>()
        for (source in sources) {
            val sourceDoc = try {
                fetchDocument(baseUrl + source.path)
            } catch (e: IOException) {
                if (merged.isEmpty() && source == sources.last()) throw e
                continue
            }
            for (chapter in parseChapterRows(sourceDoc, source.scanlator)) {
                val key = if (chapter.chapter_number >= 0f) {
                    "n:${chapter.chapter_number}"
                } else {
                    "u:${chapter.url}"
                }
                merged.putIfAbsent(key, chapter)
            }
        }
        if (merged.isEmpty()) {
            throw IOException(
                "Tidak ada bab ditemukan / no chapters — " +
                    "buka di WebView: $baseUrl${manga.url}",
            )
        }
        return merged.values.sortedByDescending { it.chapter_number }
    }

    private fun parseChapterRows(
        doc: Document,
        scanlator: String?,
    ): List<SChapter> =
        doc.select("a[href^=/chapter/]").mapNotNull { anchor ->
            val href = anchor.attr("href").substringBefore('?')
            val name = anchor.text().trim()
            if (!href.matches(CHAPTER_PATH) || name.isEmpty()) {
                return@mapNotNull null
            }
            val row = anchor.parents().firstOrNull {
                it.selectFirst("time[data-time]") != null
            }
            val date = row?.selectFirst("time[data-time]")
                ?.attr("data-time")?.toLongOrNull() ?: 0L
            SChapter.create().also { chapter ->
                chapter.url = href
                chapter.name = name
                chapter.chapter_number = CHAPTER_NUMBER.find(name)
                    ?.groupValues?.get(1)?.toFloatOrNull() ?: -1f
                chapter.date_upload = date
                chapter.scanlator = scanlator
            }
        }.distinctBy { it.url }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val html = fetchHtml(url)
        val arrayStart = html.indexOf("\"imageUrls\"")
        val urls = if (arrayStart >= 0) {
            val slice = html.substring(arrayStart)
            val end = slice.indexOf(']')
            val body = if (end >= 0) slice.substring(0, end) else slice
            IMAGE_URL.findAll(body).map { it.value }.distinct().toList()
        } else {
            emptyList()
        }
        if (urls.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "buka bab di WebView: $url",
            )
        }
        return urls.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private fun absolute(src: String): String =
        if (src.startsWith("http")) src else baseUrl + src

    private suspend fun fetchDocument(url: String): Document =
        Jsoup.parse(fetchHtml(url), url)

    private suspend fun fetchHtml(url: String): String = try {
        client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private val GENRES = listOf(
            "Action" to "action",
            "Adult" to "adult",
            "Adventure" to "adventure",
            "Age Gap" to "age_gap",
            "Aliens" to "aliens",
            "Animals" to "animals",
            "Art-by-AI" to "art_by_ai",
            "Bara" to "bara",
            "Beasts" to "beasts",
            "Blackmail" to "blackmail",
            "Bloody" to "bloody",
            "Bodyswap" to "bodyswap",
            "Boys" to "boys",
            "Boys Love" to "boys_love",
            "Brocon Siscon" to "brocon_siscon",
            "Cars" to "cars",
            "Cheating/Infidelity" to "cheating_infidelity",
            "Childhood Friends" to "childhood_friends",
            "College life" to "college_life",
            "Comedy" to "comedy",
            "Comic" to "comic",
            "Contest winning" to "contest_winning",
            "Cooking" to "cooking",
            "Crime" to "crime",
            "Crossdressing" to "crossdressing",
            "Cultivation" to "cultivation",
            "Death Game" to "death_game",
            "Degeneratemc" to "degeneratemc",
            "Delinquents" to "delinquents",
            "Dementia" to "dementia",
            "Demons" to "demons",
            "Drama" to "drama",
            "Dungeons" to "dungeons",
            "Ecchi" to "ecchi",
            "Emperor's Daughter" to "emperors_daughter",
            "Fantasy" to "fantasy",
            "Female-protagonists" to "female_protagonists",
            "Fetish" to "fetish",
            "Futa" to "futa",
            "Game" to "game",
            "Genderswap" to "genderswap",
            "Ghosts" to "ghosts",
            "Girls" to "girls",
            "Girls Love" to "girls_love",
            "Gore" to "gore",
            "Gyaru" to "gyaru",
            "Harem" to "harem",
            "Harlequin" to "harlequin",
            "Hentai" to "hentai",
            "Historical" to "historical",
            "Horror" to "horror",
            "Incest" to "incest",
            "Isekai" to "isekai",
            "Kids" to "kids",
            "Loli" to "loli",
            "Mafia" to "mafia",
            "Magic" to "magic",
            "Magical Girls" to "magical_girls",
            "Mahjong" to "mahjong",
            "Male-protagonists" to "male_protagonists",
            "Martial Arts" to "martial_arts",
            "Master-Servant" to "master_servant",
            "Mature" to "mature",
            "Mecha" to "mecha",
            "Medical" to "medical",
            "Milf" to "milf",
            "Military" to "military",
            "Monster Girls" to "monster_girls",
            "Monsters" to "monsters",
            "Music" to "music",
            "Mystery" to "mystery",
            "Netorare/NTR" to "netorare_ntr",
            "Netori" to "netori",
            "Ninja" to "ninja",
            "Office Workers" to "office_workers",
            "Omegaverse" to "omegaverse",
            "Parody" to "parody",
            "Philosophical" to "philosophical",
            "Police" to "police",
            "Post-Apocalyptic" to "post_apocalyptic",
            "Psychological" to "psychological",
            "Regression" to "regression",
            "Reincarnation" to "reincarnation",
            "Revenge" to "revenge",
            "Reverse Harem" to "reverse_harem",
            "Reverse Isekai" to "reverse_isekai",
            "Romance" to "romance",
            "Royal family" to "royal_family",
            "Royalty" to "royalty",
            "Samurai" to "samurai",
            "School Life" to "school_life",
            "Sci-Fi" to "sci_fi",
            "Sexual Violence" to "sexual_violence",
            "Shota" to "shota",
            "Shoujo ai" to "shoujo_ai",
            "Shounen ai" to "shounen_ai",
            "Showbiz" to "showbiz",
            "Slice of Life" to "slice_of_life",
            "SM/BDSM/SUB-DOM" to "sm_bdsm_sub_dom",
            "Smut" to "smut",
            "Space" to "space",
            "Sports" to "sports",
            "Spy" to "spy",
            "Step-family" to "step_family",
            "Story-by-AI" to "story_by_ai",
            "Super Power" to "super_power",
            "Superhero" to "superhero",
            "Supernatural" to "supernatural",
            "Survival" to "survival",
            "Suspense" to "suspense",
            "Teacher-Student" to "teacher_student",
            "Thriller" to "thriller",
            "Time Travel" to "time_travel",
            "Tower Climbing" to "tower_climbing",
            "Traditional Games" to "traditional_games",
            "Tragedy" to "tragedy",
            "Transmigration" to "transmigration",
            "Vampires" to "vampires",
            "Video Games" to "video_games",
            "Villainess" to "villainess",
            "Violence" to "violence",
            "Virtual Reality" to "virtual_reality",
            "Wuxia" to "wuxia",
            "Xianxia" to "xianxia",
            "Xuanhuan" to "xuanhuan",
            "Yakuzas" to "yakuzas",
            "Youkai" to "youkai",
            "Zombies" to "zombies",
        )
        private const val PAGE_SIZE = 48
        private const val MAX_SOURCES = 12
        private val TITLE_PATH = Regex("""/title/[A-Za-z0-9]+""")
        private val SOURCE_PATH = Regex("""/source/[A-Za-z0-9]+""")
        private val CHAPTER_PATH = Regex("""/chapter/[A-Za-z0-9]+""")
        private val CHAPTER_COUNT = Regex("""([\d,]+)\s+chapters""")
        private val CHAPTER_NUMBER =
            Regex("""(?i)chapter\s+(\d+(?:\.\d+)?)""")
        private val IMAGE_URL =
            Regex("""https://i\d+\.img\d+\.org/_f/[^"'\s<>]+?\.(?:webp|jpg|png)""")
    }
}
