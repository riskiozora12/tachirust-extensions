package eu.kanade.tachiyomi.multisrc.asmodeusscans

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.multisrc.hostlock.optText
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
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLEncoder

/**
 * Asmodeus Scans (https://asmotoon.com) dedicated parser, 29 Dec 2026.
 *
 * The generic engine showed the detail page but 0 chapters (user
 * screenshot 29 Dec 2026): the chapter list is not in the detail
 * HTML, it is loaded by series.js from
 * GET /?_chapters_html=1&series_uid=<uid>&series_slug=<slug>
 * -> {success, chapter_count, rows_html} with a.chapter-row rows
 * (data-ch-label, data-ch-locked, data-ch-date epoch seconds).
 * Verified live 29 Dec 2026 (skill impit_tls): 8 chapters for the
 * screenshot title, chapters 6-8 locked/paid, 1-5 free; reader page
 * images are plain <img src="https://cdn.meowing.org/uploads/...">.
 * Latest: /recently-updated?page=N, article.ru-card (.ru-title a,
 * cover img[data-src]). Popular: homepage .rc-card cards
 * (a.rc-title-link + a.rc-cover img[data-src]), one page.
 * Search: /?_ajax=suggest&q=<q> -> {success, items[{title,url,
 * cover,type,status}]} (the site's own nav search endpoint).
 * Locked chapters are listed but the reader throws an honest
 * locked/paid error instead of empty pages. No desktop UA override.
 */
abstract class AsmodeusScansSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Asmodeus Scans"
    override val lang = "en"
    override val baseUrl = "https://asmotoon.com"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    // Populer = browse sort=popular (31 Dec 2026): homepage
    // .rc-card ternyata section Recently Updated, sama Terbaru.
    override suspend fun getPopularManga(page: Int): MangasPage =
        browseManga(page, "", emptyList(), sort = "popular")

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val doc = fetchDoc("$baseUrl/recently-updated?page=$page")
        val mangas = doc.select("article.ru-card").mapNotNull { card ->
            val link = card.selectFirst(".ru-title a") ?: return@mapNotNull null
            val url = link.attr("href").takeIf { it.startsWith("/") }
                ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = link.text().trim()
                manga.url = url
                manga.thumbnail_url = card.selectFirst("a.ru-cover img")
                    ?.attr("data-src")?.takeIf { it.isNotBlank() }
            }
        }.filter { it.title.isNotBlank() }.distinctBy { it.url }
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException("Tidak ada judul ditemukan / no titles parsed — $name Terbaru")
            }
            return MangasPage(emptyList(), false)
        }
        val hasNext = doc.selectFirst("a[href*='recently-updated?page=${page + 1}']") != null
        return MangasPage(mangas, hasNext)
    }

    override fun getFilterList(): FilterList = FilterList(
        GenreGroup(GENRES), TypeFilter(), StatusFilter(), SortFilter(),
    )

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        // Genre filter (30 Dec 2026, waveC audit): the site's browse
        // form submits /?browse=1&q=<q>&tag[]=<tag> (101 real tags
        // after dropping 6 typo duplicates); verified live via
        // impit_tls + phone proxy (action vs romance differ,
        // q=hero+action 35 cards vs q=hero 40). Consumed with a
        // blank query AND with a text query; a text query with
        // genre=Any keeps the old suggest endpoint below.
        val genres = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.state?.filter { it.state }
            ?.map { it.value }.orEmpty()
        val type = filters.filterIsInstance<TypeFilter>()
            .firstOrNull()?.value
        val status = filters.filterIsInstance<StatusFilter>()
            .firstOrNull()?.value
        val sort = filters.filterIsInstance<SortFilter>()
            .firstOrNull()?.value
        if (genres.isNotEmpty() || type != null || status != null ||
            sort != null || query.isBlank()
        ) {
            return browseManga(
                page, query.trim(), genres, type, status, sort,
            )
        }
        if (page > 1) return MangasPage(emptyList(), false)
        val url = "$baseUrl/?_ajax=suggest&q=" + URLEncoder.encode(query.trim(), "UTF-8")
        val json = fetchJson(url)
        val items = json.optJSONArray("items")
        val mangas = if (items == null) {
            emptyList()
        } else {
            (0 until items.length()).mapNotNull { index ->
                val item = items.optJSONObject(index) ?: return@mapNotNull null
                val title = item.optText("title") ?: return@mapNotNull null
                val itemUrl = item.optText("url")?.takeIf { it.startsWith("/") }
                    ?: return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = itemUrl
                    manga.thumbnail_url = item.optText("cover")
                }
            }.distinctBy { it.url }
        }
        if (mangas.isEmpty()) {
            throw IOException("Tidak ada hasil / no results — $name: $query")
        }
        return MangasPage(mangas, false)
    }

    /**
     * Browse listing (genre filter / blank query): page 1 is the
     * server-rendered /?browse=1 page (40 cards,
     * a[data-type][data-status]); later pages use the site's own
     * load-more endpoint /?_ajax=search[&q=][&tag[0]=]&offset=
     * -> {html, has_more} with 20 cards per step (offset 40, 60,
     * ...), verified live 30 Dec 2026.
     */
    private suspend fun browseManga(
        page: Int,
        query: String,
        genres: List<String>,
        type: String? = null,
        status: String? = null,
        sort: String? = null,
    ): MangasPage {
        val qParam = if (query.isBlank()) {
            ""
        } else {
            "&q=" + encodeParam(query)
        }
        if (page <= 1) {
            val tagParam = genres.joinToString("") {
                "&tag%5B%5D=" + encodeParam(it)
            }
            val extra = listOfNotNull(
                type?.let { "&type=" + encodeParam(it) },
                status?.let { "&status=" + encodeParam(it) },
                sort?.let { "&sort=" + encodeParam(it) },
            ).joinToString("")
            val doc = fetchDoc(
                "$baseUrl/?browse=1$qParam$tagParam$extra",
            )
            val mangas = parseBrowseCards(doc)
            val hasNext = doc.selectFirst("#load-more-sentinel") != null
            return MangasPage(mangas, hasNext)
        }
        val offset = 40 + (page - 2) * 20
        val tagParam = genres.mapIndexed { i, g ->
            "&tag%5B$i%5D=" + encodeParam(g)
        }.joinToString("")
        val extra = listOfNotNull(
            type?.let { "&type=" + encodeParam(it) },
            status?.let { "&status=" + encodeParam(it) },
            sort?.let { "&sort=" + encodeParam(it) },
        ).joinToString("")
        val json = fetchJson(
            "$baseUrl/?_ajax=search$qParam$tagParam$extra&offset=$offset",
        )
        val html = json.optText("html") ?: return MangasPage(emptyList(), false)
        val mangas = parseBrowseCards(Jsoup.parseBodyFragment(html, baseUrl))
        if (mangas.isEmpty()) return MangasPage(emptyList(), false)
        return MangasPage(mangas, json.optBoolean("has_more", false))
    }

    private fun parseBrowseCards(doc: Document): List<SManga> =
        doc.select("a[data-type][data-status][href]").mapNotNull { card ->
            val url = card.attr("href").takeIf { it.startsWith("/") }
                ?: return@mapNotNull null
            val title = card.selectFirst("h2")?.text()?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: card.selectFirst("img")?.attr("alt")?.trim()
                    ?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = url
                manga.thumbnail_url = card.selectFirst("img")
                    ?.attr("data-src")?.takeIf { it.isNotBlank() }
            }
        }.distinctBy { it.url }

    private fun encodeParam(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    // Genre checklist multi tag[] AND terbukti (action+fantasy
    // 150 vs 176/247), 31 Dec 2026.
    private class GenreCheck(name: String, val value: String) :
        Filter.CheckBox(name)

    private class GenreGroup(genres: List<Pair<String, String>>) :
        Filter.Group<GenreCheck>(
            "Genre",
            genres.map { GenreCheck(it.first, it.second) },
        )

    private class TypeFilter : Filter.Select<String>(
        "Type",
        arrayOf("All", "Manhwa", "Manhua", "Mangatoon", "Manga", "Novel"),
    ) {
        val value: String? get() = arrayOf(
            null, "manhwa", "manhua", "mangatoon", "manga", "novel",
        )[state]
    }

    private class StatusFilter : Filter.Select<String>(
        "Status",
        arrayOf("All", "Ongoing", "Completed"),
    ) {
        val value: String? get() =
            arrayOf(null, "ongoing", "completed")[state]
    }

    private class SortFilter : Filter.Select<String>(
        "Sort",
        arrayOf(
            "Latest", "Trending", "Popular", "Views", "Rating",
            "A-Z", "Z-A",
        ),
    ) {
        val value: String? get() = arrayOf(
            null, "trending", "popular", "views", "rating", "az", "za",
        )[state]
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDoc(baseUrl + manga.url)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = doc.selectFirst("h1.l2-title")?.text()?.trim()
                    ?.takeIf { it.isNotBlank() } ?: manga.title
                created.thumbnail_url = doc.selectFirst(".l2-poster img")
                    ?.attr("data-src")?.takeIf { it.isNotBlank() }
                    ?: manga.thumbnail_url
                created.author = doc.selectFirst(".l2-by")?.text()
                    ?.removePrefix("By")?.trim()?.takeIf { it.isNotBlank() }
                val meta = doc.selectFirst(".l2-meta")?.text().orEmpty()
                created.status = when {
                    meta.contains("Ongoing", true) -> SManga.ONGOING
                    meta.contains("Completed", true) -> SManga.COMPLETED
                    else -> SManga.UNKNOWN
                }
                created.description = doc.selectFirst("meta[name=description]")
                    ?.attr("content")?.takeIf { it.isNotBlank() }
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            fetchChapters(doc, manga.url)
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    private suspend fun fetchChapters(doc: Document, mangaUrl: String): List<SChapter> {
        val list = doc.selectFirst("#chapters-list")
            ?: throw IOException("Daftar bab tidak ditemukan / chapter list missing — $mangaUrl")
        val uid = list.attr("data-series-uid")
        val slug = list.attr("data-series-slug")
            .ifBlank { mangaUrl.trim('/') }
        val url = "$baseUrl/?_chapters_html=1&series_uid=" +
            URLEncoder.encode(uid, "UTF-8") + "&series_slug=" +
            URLEncoder.encode(slug, "UTF-8")
        val json = fetchJson(url)
        val rowsHtml = json.optText("rows_html")
            ?: throw IOException("Tidak ada bab yang ditemukan / no chapters — $mangaUrl")
        val rows = Jsoup.parseBodyFragment(rowsHtml, baseUrl)
            .select("a.chapter-row[data-ch-label]")
        val chapters = rows.mapNotNull { row ->
            val chapterUrl = row.attr("data-ch-url")
                .ifBlank { row.attr("href") }
                .takeIf { it.startsWith("/") } ?: return@mapNotNull null
            val label = row.attr("data-ch-label").trim()
                .ifBlank { return@mapNotNull null }
            val locked = row.attr("data-ch-locked") == "1"
            SChapter.create().also { chapter ->
                chapter.url = chapterUrl
                chapter.name = if (locked) "$label 🔒" else label
                chapter.chapter_number = CHAPTER_NUMBER.find(label)
                    ?.groupValues?.get(1)?.toFloatOrNull() ?: -1f
                chapter.date_upload = row.attr("data-ch-date")
                    .toLongOrNull()?.times(1000) ?: 0L
            }
        }.distinctBy { it.url }
        if (chapters.isEmpty()) {
            throw IOException("Tidak ada bab yang ditemukan / no chapters — $mangaUrl")
        }
        return chapters
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDoc(baseUrl + chapter.url)
        val images = doc.select("img[src*='cdn.meowing.org/uploads/']")
            .map { it.attr("src") }
            .filter { it.isNotBlank() }
            .distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — bab terkunci/berbayar " +
                    "atau buka di WebView / locked or paid chapter, open in WebView: " +
                    baseUrl + chapter.url,
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, baseUrl + chapter.url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDoc(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    private suspend fun fetchJson(url: String): JSONObject = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        JSONObject(body)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        // Site browse tags, harvested 30 Dec 2026 (waveB/waveC);
        // 6 typo duplicates dropped (adeventure/comdey/fantsasy/
        // monters/romace/villian, correct tags also listed).
        private val GENRES = listOf(
            "Academy" to "academy",
            "Action" to "action",
            "Adaption" to "adaption",
            "Adult" to "adult",
            "Adventure" to "adventure",
            "Adventurer" to "adventurer",
            "Apocalypse" to "apocalypse",
            "Banished" to "banished",
            "Battle" to "battle",
            "Battle Fantasy" to "battle fantasy",
            "Big Breasts" to "big breasts",
            "Cheat" to "cheat",
            "Cheat Abilities" to "cheat abilities",
            "Comedy" to "comedy",
            "Crafting" to "crafting",
            "Crossdressing" to "crossdressing",
            "Cuckold" to "cuckold",
            "Cultivation" to "cultivation",
            "Dark Fantasy" to "dark fantasy",
            "Death Flag" to "death flag",
            "Demon" to "demon",
            "Diplomacy" to "diplomacy",
            "Drama" to "drama",
            "Ecchi" to "ecchi",
            "Erotica" to "erotica",
            "Expulsion" to "expulsion",
            "Fantasy" to "fantasy",
            "Fight" to "fight",
            "Full-Color" to "full-color",
            "Game" to "game",
            "Game World" to "game world",
            "Gender Bender" to "gender bender",
            "Gyaru" to "gyaru",
            "Harem" to "harem",
            "Isekai" to "isekai",
            "Josei" to "josei",
            "Kamen Rider" to "kamen rider",
            "Kingdom Building" to "kingdom building",
            "Magic" to "magic",
            "Magic Beasts" to "magic beasts",
            "Mangatoon" to "mangatoon",
            "Martial Arts" to "martial arts",
            "Mecha" to "mecha",
            "Medical" to "medical",
            "Military" to "military",
            "Mind Control" to "mind control",
            "Monster" to "monster",
            "Monsters" to "monsters",
            "Mystery" to "mystery",
            "Nobility" to "nobility",
            "Noble" to "noble",
            "Office Workers" to "office workers",
            "Official Colored" to "official colored",
            "Overpower" to "overpower",
            "Overpowered" to "overpowered",
            "Overpowered Main Character" to "overpowered main character",
            "Post-Apocalyptic" to "post-apocalyptic",
            "Psychological" to "psychological",
            "Regression" to "regression",
            "Reincarnation" to "reincarnation",
            "Retribution" to "retribution",
            "Revenge" to "revenge",
            "Reverse Harem" to "reverse harem",
            "Rom-Com" to "rom-com",
            "Romance" to "romance",
            "Royalty & Nobility" to "royalty & nobility",
            "Saint" to "saint",
            "Samurai" to "samurai",
            "School" to "school",
            "School Life" to "school life",
            "Sci-Fi" to "sci-fi",
            "Second Chance" to "second chance",
            "Seinen" to "seinen",
            "Serializing" to "serializing",
            "Shoujo" to "shoujo",
            "Shounen" to "shounen",
            "Slavery" to "slavery",
            "Slice Of Life" to "slice of life",
            "Spiderlily" to "spiderlily",
            "Superhero" to "superhero",
            "Supernatural" to "supernatural",
            "Superpowered" to "superpowered",
            "Survival" to "survival",
            "Suspense" to "suspense",
            "System" to "system",
            "Thriller" to "thriller",
            "Thrilling" to "thrilling",
            "Time Travel" to "time travel",
            "Traditional Games" to "traditional games",
            "Transmigration" to "transmigration",
            "Tsundere" to "tsundere",
            "Tukii No Fansub" to "tukii no fansub",
            "Underworld" to "underworld",
            "Unparalleled" to "unparalleled",
            "Video Games" to "video games",
            "Villain" to "villain",
            "Villainess" to "villainess",
            "Violence" to "violence",
            "War" to "war",
            "Weak To Strong" to "weak to strong",
            "Yokai" to "yokai",
        )
        private val CHAPTER_NUMBER = Regex("""(\d+(?:\.\d+)?)""")
    }
}
