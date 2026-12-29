package eu.kanade.tachiyomi.extension.id.manhwaindotr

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
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URI
import java.util.Locale

/**
 * Manhwa Indo (manhwaindo.my), live-tested 27 Dec 2026.
 * Chapter list via /wp-json/agc/v1/chapters (HTML only carries 60).
 * Image CDN gmbr.pro is Cloudflare-blocked direct; rewrite to the
 * Photon proxy the site itself uses (proven 200, original dimensions).
 */
class ManhwaIndo : HttpSource() {
    init { HostLock.verify() }

    override val name = "Manhwa Indo"
    override val baseUrl = "https://www.manhwaindo.my"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    private suspend fun fetchBody(url: String): String {
        val response = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry()
        } catch (e: Exception) {
            throw IOException("HTTP gagal: ${e.message} — $url", e)
        }
        response.use {
            if (!it.isSuccessful) throw IOException("HTTP ${it.code} — $url")
            val body = it.body.string()
            if (body.isBlank()) throw IOException("Respons kosong — $url")
            if (body.contains("Just a moment", true) || body.contains("cf-challenge", true)) {
                throw IOException("Cloudflare challenge — buka situs di browser dulu: $url")
            }
            return body
        }
    }

    private suspend fun fetchDocument(url: String): Document =
        Jsoup.parse(fetchBody(url), url)

    override suspend fun getPopularManga(page: Int): MangasPage =
        fetchExplore(page, sort = "views", emptyIsError = true)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        fetchExplore(page, sort = "modified", emptyIsError = true)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        var sort = "views"
        var status = ""
        var type = ""
        val genres = mutableListOf<String>()
        val excluded = mutableSetOf<String>()
        filters.forEach { filter ->
            when (filter) {
                is SortFilter -> sort = filter.value
                is StatusFilter -> status = filter.value
                is TypeFilter -> type = filter.value
                is GenreGroup -> filter.state.forEach {
                    when (it.state) {
                        Filter.TriState.STATE_INCLUDE -> genres += it.slug
                        Filter.TriState.STATE_EXCLUDE ->
                            excluded += it.name.lowercase(Locale.ROOT)
                    }
                }
                else -> Unit
            }
        }
        val hasFilter = genres.isNotEmpty() || status.isNotEmpty() ||
            type.isNotEmpty() || excluded.isNotEmpty()
        if (query.isNotBlank() && !hasFilter) {
            val path = if (page > 1) "$baseUrl/page/$page/" else "$baseUrl/"
            val url = path.toHttpUrl().newBuilder()
                .addQueryParameter("s", query.trim()).build().toString()
            return fetchCards(url, false)
        }
        // P11-210: filters stay server-side, query filters titles,
        // exclude filters card genres when present.
        val result = fetchExplore(page, sort, genres, status, type, emptyIsError = false)
        val filtered = result.mangas.filter { manga ->
            (query.isBlank() || manga.title.contains(query.trim(), true)) &&
                manga.genre.orEmpty().split(",")
                    .none { it.trim().lowercase(Locale.ROOT) in excluded }
        }
        return MangasPage(filtered, result.hasNextPage)
    }

    private suspend fun fetchExplore(
        page: Int,
        sort: String,
        genres: List<String> = emptyList(),
        status: String = "",
        type: String = "",
        emptyIsError: Boolean,
    ): MangasPage {
        val path = if (page > 1) "$baseUrl/explore/page/$page/" else "$baseUrl/explore/"
        val builder = path.toHttpUrl().newBuilder().addQueryParameter("sort", sort)
        genres.forEach { builder.addQueryParameter("genre[]", it) }
        if (status.isNotEmpty()) builder.addQueryParameter("status", status)
        if (type.isNotEmpty()) builder.addQueryParameter("type", type)
        return fetchCards(builder.build().toString(), emptyIsError)
    }

    private suspend fun fetchCards(url: String, emptyIsError: Boolean): MangasPage {
        val doc = fetchDocument(url)
        val items = doc.select("a.bm-card").mapNotNull { card ->
            val href = card.absUrl("href").ifBlank { card.attr("href") }
            val title = card.selectFirst(".bm-card__title")?.text()?.trim().orEmpty()
            if (href.isBlank() || title.isBlank()) return@mapNotNull null
            SManga.create().apply {
                this.url = pathOf(href)
                this.title = title
                thumbnail_url = card.selectFirst(".bm-cover img")?.attr("abs:src")
                    ?.let { photon(it) }
                initialized = false
            }
        }.distinctBy { it.url }
        if (items.isEmpty() && emptyIsError) throw IOException("Tidak ada judul ditemukan — $url")
        return MangasPage(items, doc.selectFirst("a.next.page-numbers") != null)
    }

    /** gmbr.pro direct is Cloudflare-blocked; Photon proxy proven. */
    private fun photon(url: String): String? {
        val clean = url.trim().replaceFirst("http://", "https://")
        if (!clean.startsWith("http")) return null
        val uri = runCatching { URI(clean) }.getOrNull() ?: return clean
        val host = uri.host ?: return clean
        if (!host.endsWith("gmbr.pro")) return clean
        return "https://i0.wp.com/$host${uri.rawPath}?quality=100&strip=all&ssl=1"
    }

    private fun pathOf(href: String): String = runCatching {
        val uri = URI(href.trim())
        uri.rawPath.ifBlank { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")
    }.getOrDefault(href.trim().removePrefix(baseUrl))

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val url = getMangaUrl(manga)
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(url)
        val details = if (fetchDetails) parseDetails(doc, manga) else manga
        val list = if (fetchChapters) parseChapters(doc, url) else chapters
        return SMangaUpdate(details, list)
    }

    private fun parseDetails(doc: Document, manga: SManga): SManga {
        val title = doc.selectFirst("h1.bm-series__title")?.text()?.trim()
        if (title.isNullOrBlank()) throw IOException("Judul tidak ditemukan — ${doc.location()}")
        val badges = doc.select(".bm-series__badges .bm-badge").map { it.text().trim() }
        val meta = mutableMapOf<String, String>()
        doc.select("dl.bm-meta > div").forEach { row ->
            val key = row.selectFirst("dt")?.text()?.trim()?.lowercase(Locale.ROOT)
            val value = row.selectFirst("dd")?.text()?.trim()
            if (!key.isNullOrBlank() && !value.isNullOrBlank()) meta[key] = value
        }
        val genres = doc.select("a.bm-chip").map { it.text().trim() }
            .filter { it.isNotBlank() }.distinct()
        return SManga.create().apply {
            url = manga.url
            this.title = title
            thumbnail_url = doc.selectFirst(".bm-series__cover img")?.attr("abs:src")
                ?.let { photon(it) } ?: manga.thumbnail_url
            author = meta["penulis"]
            artist = meta["artist"]
            description = doc.select(".bm-synopsis__body p").joinToString("\n\n") { it.text().trim() }
                .takeIf { it.isNotBlank() }
            genre = genres.distinct().joinToString()
                .takeIf { it.isNotBlank() }
            status = when {
                badges.any { it.contains("ongoing", true) } -> SManga.ONGOING
                badges.any { it.contains("completed", true) } -> SManga.COMPLETED
                badges.any { it.contains("hiatus", true) } -> SManga.ON_HIATUS
                else -> SManga.UNKNOWN
            }
            initialized = true
        }
    }

    private suspend fun parseChapters(doc: Document, mangaUrl: String): List<SChapter> {
        val seriesId = SERIES_ID_REGEX.find(doc.html())?.groupValues?.get(1)
        if (seriesId != null) {
            val body = runCatching {
                fetchBody("$baseUrl/wp-json/agc/v1/chapters?series=$seriesId")
            }.getOrNull()
            if (body != null) {
                val arr = runCatching { JSONArray(body) }.getOrNull()
                if (arr != null && arr.length() > 0) {
                    val parsed = (0 until arr.length()).mapNotNull { i ->
                        val item = arr.optJSONObject(i) ?: return@mapNotNull null
                        val href = item.optText("url").orEmpty()
                        val chapter = item.optText("chapter").orEmpty()
                        if (href.isBlank() || chapter.isBlank()) return@mapNotNull null
                        // P11-216: chapter may be "Chapter 10" text.
                        val number = chapter.toFloatOrNull()
                            ?: Regex("(?i)(?:chapter|bab)\\s*(\\d+(?:\\.\\d+)?)")
                                .find(chapter)?.groupValues?.get(1)
                                ?.toFloatOrNull()
                        SChapter.create().apply {
                            url = pathOf(href)
                            name = if (number != null) {
                                "Chapter " + if (number % 1f == 0f) {
                                    number.toInt().toString()
                                } else {
                                    number.toString()
                                }
                            } else {
                                chapter
                            }
                            chapter_number = number ?: -1f
                            date_upload = item.optLong("date", 0L) * 1000L
                        }
                    }.distinctBy { it.url }
                        .sortedByDescending {
                            if (it.chapter_number < 0f) {
                                Float.NEGATIVE_INFINITY
                            } else {
                                it.chapter_number
                            }
                        }
                    // P11-206: all-invalid API falls back to HTML.
                    if (parsed.isNotEmpty()) return parsed
                }
            }
        }
        // Fallback: 60 newest chapters rendered in HTML.
        val list = doc.select("a.bm-chitem").mapNotNull { a ->
            val href = a.absUrl("href").ifBlank { a.attr("href") }
            val name = a.selectFirst(".bm-chitem__name")?.text()?.trim()
                ?: a.text().trim()
            if (href.isBlank() || name.isBlank()) return@mapNotNull null
            SChapter.create().apply {
                url = pathOf(href)
                this.name = name
                chapter_number = NUMBER_REGEX.find(name)?.groupValues?.get(1)?.toFloatOrNull() ?: -1f
            }
        }.distinctBy { it.url }
        if (list.isEmpty()) throw IOException("Tidak ada chapter ditemukan — $mangaUrl")
        return list
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter)
        val doc = fetchDocument(url)
        val images = doc.select(".reader-area p img")
            .mapNotNull { photon(it.attr("abs:src")) }
            .let { list ->
                list.filterIndexed { i, u -> i == 0 || list[i - 1] != u }
            }
        if (images.isEmpty()) throw IOException("Tidak ada halaman gambar — $url")
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String =
        if (manga.url.startsWith("http")) manga.url else baseUrl + manga.url

    override fun getChapterUrl(chapter: SChapter): String =
        if (chapter.url.startsWith("http")) chapter.url else baseUrl + chapter.url

    override fun getFilterList(): FilterList = FilterList(
        SortFilter(),
        StatusFilter(),
        TypeFilter(),
        Filter.Separator(),
        GenreGroup(GENRES),
    )

    private class GenreFilter(name: String, val slug: String) : Filter.TriState(name)
    private class GenreGroup(genres: List<Pair<String, String>>) :
        Filter.Group<GenreFilter>("Genre", genres.map { GenreFilter(it.first, it.second) })

    private class SortFilter : Filter.Select<String>(
        "Urutan",
        arrayOf("Populer", "Terbaru", "Judul", "Rilisan Baru"),
    ) {
        val value: String get() = arrayOf("views", "modified", "title", "date")[state]
    }

    private class StatusFilter : Filter.Select<String>(
        "Status",
        arrayOf("Semua", "Ongoing", "Completed", "Hiatus"),
    ) {
        val value: String get() = arrayOf("", "Ongoing", "Completed", "Hiatus")[state]
    }

    private class TypeFilter : Filter.Select<String>(
        "Tipe",
        arrayOf("Semua", "Manga", "Manhwa", "Manhua", "Comic", "Novel"),
    ) {
        val value: String get() = arrayOf("", "Manga", "Manhwa", "Manhua", "Comic", "Novel")[state]
    }

    private companion object {
        val SERIES_ID_REGEX = Regex("""seriesId:\s*(\d+)""")
        val NUMBER_REGEX = Regex("""([\d]+(?:\.\d+)?)""")
        // Genre slugs from the site's own explore form (126, 27 Dec 2026),
        // curated subset without junk duplicates.
        val GENRES = listOf(
            "4-Koma" to "4-koma", "Action" to "action", "Adaptation" to "adaptation",
            "Adult" to "adult", "Adventure" to "adventure", "Apocalypse" to "apocalypse",
            "Boys' Love" to "boys-love", "Comedy" to "comedy", "Cooking" to "cooking",
            "Crime" to "crime", "Dark Fantasy" to "dark-fantasy", "Demons" to "demons",
            "Doujinshi" to "doujinshi", "Drama" to "drama", "Ecchi" to "ecchi",
            "Fantasy" to "fantasy", "Full Color" to "full-color", "Game" to "game",
            "Gender Bender" to "gender-bender", "Gore" to "gore", "Harem" to "harem",
            "Hentai" to "hentai", "Historical" to "historical", "Horror" to "horror",
            "Incest" to "incest", "Isekai" to "isekai", "Josei" to "josei",
            "Long Strip" to "long-strip", "Magic" to "magic", "Martial Arts" to "martial-arts",
            "Mature" to "mature", "Mecha" to "mecha", "Medical" to "medical",
            "Military" to "military", "Monster Girls" to "monster-girls", "Monsters" to "monsters",
            "Murim" to "murim", "Music" to "music", "Mystery" to "mystery",
            "One-Shot" to "one-shot", "Psychological" to "psychological",
            "Regression" to "regression", "Reincarnation" to "reincarnation",
            "Revenge" to "revenge", "Romance" to "romance", "Royalty" to "royalty",
            "School Life" to "school-life", "Sci-fi" to "sci-fi", "Seinen" to "seinen",
            "Sexual Violence" to "sexual-violence", "Shoujo" to "shoujo",
            "Shoujo Ai" to "shoujo-ai", "Shounen" to "shounen", "Shounen Ai" to "shounen-ai",
            "Slice of Life" to "slice-of-life", "Smut" to "smut", "Sports" to "sport",
            "Super Power" to "super-power", "Superhero" to "superhero",
            "Supernatural" to "supernatural", "Survival" to "survival", "System" to "system",
            "Thriller" to "thriller", "Time Travel" to "time-travel", "Tragedy" to "tragedy",
            "Transmigration" to "transmigration", "Vampire" to "vampire",
            "Villainess" to "villainess", "Webtoon" to "webtoon", "Wuxia" to "wuxia",
            "Xianxia" to "xianxia", "Yaoi" to "yaoi", "Yuri" to "yuri", "Zombies" to "zombies",
        )
    }
}
