package eu.kanade.tachiyomi.extension.id.komikindoidtr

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
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale

/**
 * KomikIndoID: real site is s1.komikindo.cv (27 Dec 2026 night).
 * komikindo.to is only an SEO front: its detail pages have NO chapters
 * ("Mulai Baca" links out to s1.../#chapter_list) and placeholder
 * covers (alt "Belum ada Gambar", src /ki/belum-ada-gambar.svg) —
 * user screenshot 27 Dec 2026 23:59 WITA: 0 bab + cover kosong.
 * On s1: cards article.k3-card with real wp-content/uploads covers,
 * latest /komik-terbaru/, popular /komik-populer/,
 * genre /genres/{slug}/, search /?s=, detail /komik/{slug}/ with
 * #chapter_list links /{slug}-chapter-{n}/, reader page images
 * /media/{id}/chapter-{n}/..._{NNN}.webp (alt "... halaman N"),
 * everything else on the reader page is ads.
 * Custom HttpSource (SSR HTML), live-tested via curl Chrome UA.
 * versionId = 2. Own extension + site logo icon.
 */
class KomikIndoID : HttpSource() {
    init { HostLock.verify() }

    override val name = "KomikIndoID"
    override val baseUrl = "https://s1.komikindo.cv"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    // Genre checklist multi (31 Dec 2026): arsip server satu
    // genre, sisa include/exclude client dari link genre kartu.
    private class GenreCheck(name: String, val slug: String) :
        Filter.TriState(name)

    private class GenreGroup : Filter.Group<GenreCheck>(
        "Genre",
        GENRE_NAMES.drop(1).zip(GENRE_VALUES.drop(1))
            .map { GenreCheck(it.first, it.second) },
    )

    private class SortFilter : Filter.Select<String>(
        "Sort", arrayOf("Terbaru", "Populer"),
    )

    override fun getFilterList(): FilterList = FilterList(SortFilter(), GenreGroup())

    override suspend fun getPopularManga(page: Int): MangasPage =
        browse(page, "", "", popular = true)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        browse(page, "", "", popular = false)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        var includes = emptyList<String>()
        var excludes = emptyList<String>()
        var popular = false
        filters.forEach { f ->
            if (f is GenreGroup) {
                includes = f.state
                    .filter { it.state == Filter.TriState.STATE_INCLUDE }
                    .map { it.slug }
                excludes = f.state
                    .filter { it.state == Filter.TriState.STATE_EXCLUDE }
                    .map { it.slug }
            }
            if (f is SortFilter) popular = f.state == 1
        }
        return browse(
            page, query, includes.firstOrNull().orEmpty(),
            popular = popular, includes = includes, excludes = excludes,
        )
    }

    private fun listUrl(page: Int, query: String, genre: String, popular: Boolean): String = when {
        genre.isNotBlank() -> "$baseUrl/genres/$genre/" +
            if (page > 1) "page/$page/" else ""
        query.isNotBlank() -> "$baseUrl/?s=" + enc(query) +
            if (page > 1) "&page=$page" else ""
        popular -> "$baseUrl/komik-populer/" + if (page > 1) "page/$page/" else ""
        else -> "$baseUrl/komik-terbaru/" + if (page > 1) "page/$page/" else ""
    }
    // EXT-9.4: genre branch + title filter in browse() below.
    // EXT-9.4: genre branch + title filter in browse() below.

    private suspend fun browse(
        page: Int,
        query: String,
        genre: String,
        popular: Boolean,
        includes: List<String> = emptyList(),
        excludes: List<String> = emptyList(),
    ): MangasPage {
        val doc = fetchDocument(listUrl(page, query, genre, popular))
        val allMangas = parseCards(doc)
        var mangas = if (genre.isNotBlank() && query.isNotBlank()) {
            allMangas.filter { it.title.contains(query.trim(), true) }
        } else {
            allMangas
        }
        if (includes.size > 1 || excludes.isNotEmpty()) {
            mangas = mangas.filter { item ->
                val slugs = item.genre.orEmpty().split(",")
                    .map { it.trim().lowercase().replace(' ', '-') }
                includes.all { it in slugs } &&
                    excludes.none { it in slugs }
            }
        }
        if (mangas.isEmpty() && page == 1 && query.isBlank()) {
            throw IOException("Tidak ada komik ditemukan / no manga found — $name")
        }
        // Search pages carry no pagination links; a full page (20
        // cards) means another page may exist (?s=..&page=2 works).
        val hasNext = mangas.isNotEmpty() && (doc.select("a[href]").any { a ->
            val href = a.attr("href")
                Regex("/page/${page + 1}(?:/|\\?|$)").containsMatchIn(href) ||
                Regex("[?&]page=${page + 1}(?:&|$)").containsMatchIn(href) ||
                a.text().contains("Berikutnya", true) || a.text().equals("Next", true)
        } || (query.isNotBlank() && mangas.size >= 20))
        return MangasPage(mangas, hasNext)
    }

    private fun parseCards(doc: Document): List<SManga> {
        // s1 cards: article.k3-card > a.k3-picture (real cover img)
        // + h3 title link. Restricting to cards keeps header menu
        // detail links (Boruto, One Piece) out of the list.
        val cards = doc.select("article.k3-card")
        if (cards.isNotEmpty()) {
            val seen = mutableSetOf<String>()
            val result = mutableListOf<SManga>()
            for (card in cards) {
                val a = card.selectFirst("a.k3-picture[href]")
                    ?: card.selectFirst("h3 a[href]") ?: continue
                val path = pathOf(a.attr("abs:href").ifBlank { a.attr("href") })
                if (!DETAIL_REGEX.matches(path)) continue
                if (!seen.add(path)) continue
                val img = card.selectFirst("img")
                val title = cleanTitle(
                    card.selectFirst("h3, h2")?.text()?.ifBlank { null }
                        ?: a.attr("title").ifBlank { null }
                        ?: img?.attr("alt")?.takeUnless {
                            it.isBlank() || it.contains("Belum ada Gambar", true)
                        }
                        ?: "",
                )
                if (title.isBlank()) continue
                result += SManga.create().apply {
                    url = path
                    this.title = title
                    thumbnail_url = img?.let { imageUrl(it) }
                    // Genre slugs kartu untuk AND client multi.
                    genre = card.select("a[href*=/genres/]")
                        .map {
                            it.attr("href").substringAfter("/genres/")
                                .trim('/').substringBefore('/')
                        }.filter { it.isNotBlank() }
                        .distinct().joinToString()
                        .takeIf { it.isNotBlank() }
                }
            }
            if (result.isNotEmpty()) return result
        }
        val seen = mutableSetOf<String>()
        val result = mutableListOf<SManga>()
        for (a in doc.select("a[href]")) {
            val path = pathOf(a.attr("abs:href").ifBlank { a.attr("href") })
            if (!DETAIL_REGEX.matches(path)) continue
            val slug = path.trim('/').substringAfterLast('/')
            if (RESERVED_REGEX.matches(slug)) continue
            if (!seen.add(path)) continue
            val img = a.selectFirst("img") ?: a.parents().take(3)
                .firstNotNullOfOrNull { it.selectFirst("img") }
            // Title lives in the card's h3; img alt is the placeholder
            // text "Belum ada Gambar" on this site, never a title.
            val title = cleanTitle(
                a.selectFirst("h3, h2")?.text()?.ifBlank { null }
                    ?: a.attr("title").ifBlank { null }
                    ?: img?.attr("alt")?.takeUnless {
                        it.isBlank() || it.contains("Belum ada Gambar", true)
                    }
                    ?: "",
            )
            if (title.isBlank()) continue
            result += SManga.create().apply {
                url = path
                this.title = title
                thumbnail_url = img?.let { imageUrl(it) }
            }
        }
        return result
    }

    private fun cleanTitle(raw: String): String {
        var t = raw.replace(Regex("\\s+"), " ").trim()
        t = t.removePrefix("Komik ").removePrefix("Baca ")
        // Card text often appends chapter/rating info after the title.
        t = t.split(Regex("(?i)\\bchapter\\s+\\d")).first().trim()
        return t
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val details = if (fetchDetails) {
            SManga.create().apply {
                url = manga.url
                title = doc.select("h1").map { it.text().trim() }
                    .firstOrNull { it.isNotBlank() && !it.equals(name, true) }
                    ?.let { cleanTitle(it) } ?: manga.title
                thumbnail_url = doc.selectFirst("meta[property=og:image]")?.attr("content")
                    ?.takeUnless {
                        it.isBlank() || it.contains("belum-ada-gambar", true) ||
                            it.contains("/ki/hero", true)
                    }
                    ?: doc.select("img[itemprop*=image]").firstOrNull {
                        val s = imageUrl(it) ?: ""
                        s.isNotBlank() && !PAGE_EXCLUDE.containsMatchIn(s)
                    }?.let { imageUrl(it) }
                    ?: manga.thumbnail_url
                // Full synopsis lives in #sinopsis; the longest <p> on
                // the page is script/chapter-list junk, never use it.
                val synopsis = (doc.selectFirst("#sinopsis p[itemprop=description]")
                    ?: doc.selectFirst("#sinopsis p")
                    ?: doc.selectFirst(".ks-intro p"))?.text()?.trim()
                    ?.removeSuffix("Selengkapnya")?.trim().orEmpty()
                val metaDesc = doc.selectFirst("meta[name=description]")?.attr("content")
                    ?.trim().orEmpty()
                description = synopsis.ifBlank { metaDesc }.ifBlank { null }
                genre = doc.select(".ks-genres a[href], a[href*=/genres/]").filter { a ->
                    a.attr("href").contains("/genres/") &&
                        a.text().trim().length in 2..30
                }.map { it.text().trim() }.distinct().joinToString().ifBlank { null }
                val text = doc.selectFirst(".ks-facts")?.text()
                    ?: doc.body()?.text().orEmpty()
                author = Regex(
                    "(?i)(?:pengarang|penulis|author)\\s*[:：]\\s*(.+?)" +
                        "(?=\\s+(?:ilustrator|grafis|jenis komik|status|informasi)\\b|$)",
                ).find(text)?.groupValues?.get(1)?.trim()?.ifBlank { null }
                status = when {
                    text.contains("Completed", true) || text.contains("Tamat", true) -> SManga.COMPLETED
                    text.contains("Hiatus", true) -> SManga.ON_HIATUS
                    text.contains("Ongoing", true) || text.contains("Berjalan", true) ||
                        text.contains("Sedang Berjalan", true) -> SManga.ONGOING
                    else -> SManga.UNKNOWN
                }
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) parseChapters(doc) else chapters
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter ditemukan / no chapters — ${manga.url}")
        }
        return SMangaUpdate(details, chapterList)
    }

    private fun parseChapters(doc: Document): List<SChapter> {
        val seen = mutableSetOf<String>()
        val result = mutableListOf<SChapter>()
        val links = doc.select("#chapter_list a[href]")
            .ifEmpty { doc.select("a[href]") }
        for (a in links) {
            val path = pathOf(a.attr("abs:href").ifBlank { a.attr("href") })
            if (!CHAPTER_REGEX.matches(path)) continue
            if (!seen.add(path)) continue
            // /{slug}-chapter-11-1/ is chapter 11.1, not 11.
            val dashed = Regex("(?i)chapter-(\\d+)-(\\d+)/?$").find(path)
            val number = dashed?.let {
                "${it.groupValues[1]}.${it.groupValues[2]}".toFloatOrNull()
            } ?: Regex("(?i)chapter[- ]?(\\d+(?:\\.\\d+)?)").find(path)
                ?.groupValues?.get(1)?.toFloatOrNull()
                ?: Regex("(?i)chapter\\s+(\\d+(?:\\.\\d+)?)").find(a.text())
                    ?.groupValues?.get(1)?.toFloatOrNull()
                ?: -1f
            val label = a.text().replace(Regex("\\s+"), " ").trim()
                .replace(Regex("(?i)\\s+UP$"), "")
            result += SChapter.create().apply {
                url = path
                name = when {
                    label.contains("chapter", true) && label.length <= 60 -> label
                    number >= 0 -> "Chapter " + trimNumber(number)
                    else -> "Chapter"
                }
                chapter_number = number
                date_upload = parseChapterDate(
                    label + " " + (a.parent()?.text().orEmpty()),
                )
            }
        }
        return result.sortedByDescending { it.chapter_number }
    }

    private fun parseChapterDate(text: String): Long {
        val lower = text.lowercase(Locale.ROOT)
        val now = System.currentTimeMillis()
        Regex("(\\d+)\\s*(jam|hari|minggu|bulan|tahun|hours?|days?|weeks?|months?|years?)")
            .find(lower)?.let { m ->
                val amount = m.groupValues[1].toLongOrNull() ?: return@let
                val unit = when (m.groupValues[2]) {
                    "jam", "hour", "hours" -> 3_600_000L
                    "hari", "day", "days" -> 86_400_000L
                    "minggu", "week", "weeks" -> 7 * 86_400_000L
                    "bulan", "month", "months" -> 30 * 86_400_000L
                    else -> 365 * 86_400_000L
                }
                val t = now - amount * unit
                return if (unit >= 86_400_000L) t - t % 86_400_000L else t - t % 3_600_000L
            }
        val months = mapOf(
            "januari" to 1, "februari" to 2, "maret" to 3, "april" to 4,
            "mei" to 5, "juni" to 6, "juli" to 7, "agustus" to 8,
            "september" to 9, "oktober" to 10, "november" to 11,
            "desember" to 12,
        )
        Regex("(\\d{1,2})\\s+([a-z]+)\\s+(\\d{4})").find(lower)?.let { m ->
            val month = months[m.groupValues[2]] ?: return@let
            return runCatching {
                java.text.SimpleDateFormat("d/M/yyyy", Locale.US)
                    .parse("${m.groupValues[1]}/$month/${m.groupValues[3]}")
                    ?.time ?: 0L
            }.getOrDefault(0L)
        }
        return 0L
    }

    private fun trimNumber(n: Float): String =
        if (n % 1f == 0f) n.toInt().toString() else n.toString()

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        // Real pages: /media/{id}/chapter-{n}/..._{NNN}.webp with
        // alt "... halaman N". The rest of the page is slot ads
        // (blogger .gif) and the series cover — never pages.
        val pageUrls = doc.select("img").filter { img ->
            val src = imageUrl(img) ?: ""
            src.contains("/media/") || img.attr("alt").contains("halaman", true)
        }.mapNotNull { imageUrl(it) }
            .filter { it.startsWith("http") && !PAGE_EXCLUDE.containsMatchIn(it) }
            .distinct()
        val urls = pageUrls.ifEmpty {
            doc.select("img").mapNotNull { imageUrl(it) }
                .filter { it.startsWith("http") && !PAGE_EXCLUDE.containsMatchIn(it) }
                .distinct()
        }
        if (urls.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        return urls.mapIndexed { index, imageUrl -> Page(index, getChapterUrl(chapter), imageUrl) }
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

    private fun imageUrl(img: Element): String? {
        val candidates = listOf(
            img.attr("abs:data-src"), img.attr("abs:data-lazy-src"),
            img.attr("abs:src"),
            img.attr("srcset").split(",").firstOrNull()?.trim()?.substringBefore(" ")
                ?.let { if (it.startsWith("http")) it else baseUrl + it } ?: "",
        )
        return candidates.firstOrNull {
            it.isNotBlank() && !it.startsWith("data:") &&
                !it.contains("logo", true) && !it.contains("avatar", true) &&
                !it.contains("belum-ada-gambar", true) &&
                !it.substringBefore("?").endsWith(".svg", true)
        }
    }

    private fun pathOf(url: String): String {
        val noQuery = url.substringBefore("?").substringBefore("#")
        return if (noQuery.startsWith("http")) {
            "/" + noQuery.removePrefix("https://").removePrefix("http://")
                .substringAfter("/", "")
        } else {
            noQuery
        }
    }

    private fun enc(text: String): String =
        URLEncoder.encode(text, "UTF-8").replace("+", "%20")

    companion object {
        private val DETAIL_REGEX = Regex("^/komik/[^/]+/$")
        private val CHAPTER_REGEX = Regex("^/[^/]+-chapter-[^/]+/$")
        private val RESERVED_REGEX = Regex("(?i)daftar-genre")
        private val PAGE_EXCLUDE = Regex("(?i)logo|mark\\.svg|belum-ada-gambar|\\.svg|\\.gif|avatar|dmca")
        // Genre list from s1.komikindo.cv/daftar-genre/
        // (verified live 29 Dec 2026 via Alveria); previous
        // 18-genre list did not match detail tags.
        private val GENRE_NAMES = arrayOf("Semua", "Action", "Adult", "Adventure", "Boys' Love", "Comedy", "Crime", "Demons", "Drama", "Drama Supernatural", "Ecchi", "Fantasi", "Game", "Gender Bender", "Girls' Love", "Harem", "Historical", "Horor", "Isekai", "Josei", "Life", "Magic", "Magical Girls", "Martial Arts", "Mature", "Mecha", "Medical", "Music", "Misteri", "Philosophical", "Psychological", "Romance", "School", "School Life", "Sci-Fi", "Seinen", "Shoujo", "Shoujo Ai", "Shounen", "Shounen Ai", "Keseharian", "Smut", "Sports", "Superhero", "Supernatural", "Thriller", "Traged", "Tragedy", "Wuxia", "Yaoi", "Yuri")
        // s1 genre route uses slugs: /genres/action/
        private val GENRE_VALUES = arrayOf("", "action", "adult", "adventure", "boys-love", "comedy", "crime", "demons", "drama", "drama-supernatural", "ecchi", "fantasy", "game", "gender-bender", "girls-love", "harem", "historical", "horror", "isekai", "josei", "life", "magic", "magical-girls", "martial-arts", "mature", "mecha", "medical", "music", "mystery", "philosophical", "psychological", "romance", "school", "school-life", "sci-fi", "seinen", "shoujo", "shoujo-ai", "shounen", "shounen-ai", "slice-of-life", "smut", "sports", "superhero", "supernatural", "thriller", "traged", "tragedy", "wuxia", "yaoi", "yuri")
    }
}
