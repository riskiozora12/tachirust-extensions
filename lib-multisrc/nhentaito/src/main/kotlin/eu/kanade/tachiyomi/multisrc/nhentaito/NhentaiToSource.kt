package eu.kanade.tachiyomi.multisrc.nhentaito

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry

import eu.kanade.tachiyomi.network.GET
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
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * NHentai.to (https://nhentai.to) dedicated parser, 28 Dec 2026.
 *
 * The all-languages batch pointed the en/ja/zh/ko/all modules at
 * the generic engine, which probes Madara/MangaThemesia URLs, so
 * Terbaru showed "no titles parsed", last error HTTP 404 on the
 * probed series archive (user screenshot 28 Dec 2026). Markup
 * verified live the same day via scrapling_tls through the phone
 * proxy (VM egress times out on this host):
 *  - Cards: .gallery, a.cover href /g/<id>/, title .caption,
 *    cover img data-src (lazyload) or src (thumb-eager) on
 *    supercdn.site .../thumb.webp (24-25 cards/page; in-feed ad
 *    cards link outside /g/ and are filtered out).
 *  - Popular: /popular?page=N (site "Most Liked", unfiltered).
 *  - Latest: /language/<name>?page=N newest first; the site's
 *    languages include english/japanese/chinese/korean, matching
 *    the module languages. "all" uses /go?page=N and parses only
 *    the .index-latest ("New Uploads") box, not the Popular Now
 *    row above it. The root URL is an age-gate landing page, so
 *    it is never fetched.
 *  - Search: /search/?q=<terms>&page=N; prefixing the language
 *    name as a plain term ("english maid") filters by language
 *    (verified live; "language:english maid" finds nothing).
 *  - Detail: #info h1, #cover img .../cover.webp, #tags
 *    .tag-container rows (Parodies/Characters/Tags/Artists/
 *    Groups/Languages/Categories/Pages/Uploaded, values in
 *    .name), one gallery = one chapter "Gallery (N pages)".
 *  - Reader: .gallerythumb img.lazyload data-src
 *    .../<n>t.webp -> full page .../<n>.webp; page URLs are
 *    synthesized 1..N from the first thumb (1.webp and 28.webp
 *    of a 28-page gallery verified HTTP 206 image/webp).
 * No desktop UA override: the app/WebView mobile UA stays, so any
 * Cloudflare clearance from WebView remains valid for requests.
 * versionId = 2, host-locked, own icon per module.
 */
abstract class NhentaiToSource(
    override val lang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "NHentai.to"
    override val baseUrl = "https://nhentai.to"
    override val supportsLatest = true
    override val versionId = 2

    private val languageName: String? = LANGUAGE_NAMES[lang]

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    // Gelombang 3 genre/kategori asli situs (riset3).
    private class CategoryFilter :
        eu.kanade.tachiyomi.source.model.Filter.Text("Tag (slug)")

    // Tag populer asli situs dari halaman pertama /tags/ (situs tidak punya /tags/popular/, 404; urutan alfabet), 30 Dec 2026
    // (impit_tls), maks 100; rute /tag/<slug>/ terverifikasi
    // beda dari home. Ribuan tag situs tidak didump semua.
    private class TagFilter :
        eu.kanade.tachiyomi.source.model.Filter.Select<String>(
            "Tag",
            arrayOf(
                "All",
                "0-shift", "0-72mm-gatling-hou", "04matsuko", "08th-mobile-suit-team",
                "0ero", "10-19", "10-chan", "101-goushitsu",
                "10mo-and-okagarisho", "1call4am", "1ch", "1up",
                "2024-beastages", "21-seiki-sekai-seifuku-club", "35-machi", "36p",
                "3d", "3dlive", "3on3-freestyle", "3p-threepii",
                "4uu", "5505-project", "65ml", "7-no-oden-wa-70-yen",
                "774cake", "7andc", "86-saver", "89-hachikyu",
                "95-tan", "a-kyokufuri", "a-little-wisper", "a-love-ru",
                "a-to-z", "a-ga", "a-h-e-sesaku-iinkai", "a-kaguya",
                "a-track", "a-sou", "a-m-p", "a-s-y",
                "a-w-u", "aa-aikawadojo", "aako", "abby-lord",
                "abe-ryu", "abekawa-mochiko", "abenattsu", "abeno-junichi",
                "abenobashi-mahou-shotengai", "abimeo", "abishinia", "abnormal",
                "abortion", "absorption", "abu-noumaru", "aburakatabura",
                "aburamashimashi", "aburi-salmon-maru", "aburitoro-salmon-o-kawari", "abuto-usui",
                "abyss-ring", "abyssinia", "ac2", "achernar-alchemy",
                "achilles-shunsoku-girls", "acid-sea", "actraiser", "adachi-kuraudo",
                "adachiken", "adashino-suisan", "addis-ababa", "additional-eyes",
                "adette", "adette-kilstler", "adiene", "adieu",
                "adorablew", "adventitious-mouth", "adventitious-penis", "adventitious-vagina",
                "aerlie", "aevum", "afks", "afro",
                "after-school-paradise", "age-progression", "age-regression", "agent-k",
                "agero", "aggressors-of-dark-kombat", "ah-megami-sama", "ah-my-buddha",
                "ah-my-goddes", "ahegao", "ahiru-okano", "ahoderasouryo",
                "ahru", "ai-ebihara", "ai-generated", "ai-kora",
            ),
        ) {
        val value: String?
            get() = values.getOrNull(state)?.takeIf { it != "All" }
    }

    override fun getFilterList(): FilterList =
        FilterList(TagFilter(), CategoryFilter())

    override suspend fun getPopularManga(page: Int): MangasPage =
        listPage("/popular?page=$page", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val language = languageName
        val path = if (language != null) {
            "/language/$language?page=$page"
        } else {
            "/go?page=$page"
        }
        return listPage(path, page)
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val category = filters.filterIsInstance<CategoryFilter>()
            .firstOrNull()?.state?.trim()?.lowercase()
            ?.replace(" ", "-")?.takeIf { it.isNotBlank() }
        val tag = filters.filterIsInstance<TagFilter>()
            .firstOrNull()?.value ?: category
        if (tag != null) {
            if (query.isNotBlank()) {
                throw IOException(
                    "Kosongkan pencarian untuk memakai filter " +
                        "tag / clear search to use tag filter",
                )
            }
            return listPage("/tag/$tag/" + if (page > 1) "?page=$page" else "", page)
        }
        val terms = listOfNotNull(
            languageName,
            query.trim().takeIf { it.isNotBlank() },
        ).joinToString(" ")
        if (terms.isBlank()) return getLatestUpdates(page)
        val url = "$baseUrl/search/?q=" + URLEncoder.encode(terms, "UTF-8") +
            "&page=$page"
        val doc = fetchDocument(url)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            if (page == 1) throw IOException("Tidak ada hasil / no results — $name: $terms")
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private suspend fun listPage(path: String, page: Int): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            if (page == 1) throw IOException("Daftar kosong / empty list — $name: $path")
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private fun parseList(doc: Document): List<SManga> {
        // /go carries a Popular Now row above New Uploads; only
        // the latest box is the listing there. Other pages have
        // no .index-latest and fall back to the whole document.
        val root = doc.selectFirst(".index-latest") ?: doc
        return root.select(".gallery").mapNotNull { card ->
            val href = card.selectFirst("a.cover[href]")?.attr("href")
                ?.takeIf { GALLERY_REGEX.matches(it) }
                ?: return@mapNotNull null
            val title = card.selectFirst(".caption")?.text()?.trim()
                ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = href
                manga.thumbnail_url = card.selectFirst("img")?.let { img ->
                    img.attr("data-src").takeIf { it.isNotBlank() }
                        ?: img.attr("src").takeIf {
                            it.isNotBlank() && !it.startsWith("data:")
                        }
                }?.let { absoluteUrl(it) }
            }
        }.distinctBy { it.url }
    }

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.select(".pagination a.page").any { link ->
            Regex("[?&]page=${page + 1}(?![0-9])").containsMatchIn(link.attr("href"))
        }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val title = doc.selectFirst("#info h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("h1")?.text()?.trim()
                ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Galeri tidak ditemukan / gallery not found — ${manga.url}")
        var pages: Int? = null
        var uploaded: Long = 0L
        val tags = mutableListOf<String>()
        var author: String? = null
        var artist: String? = null
        doc.select("#tags .tag-container").forEach { row ->
            val label = row.ownText().trim().removeSuffix(":").trim()
            val values = row.select(".name").map { it.text().trim() }
                .filter { it.isNotBlank() }
            when (label) {
                "Artists" -> artist = values.joinToString()
                    .takeIf { it.isNotBlank() }
                "Groups" -> author = values.joinToString()
                    .takeIf { it.isNotBlank() }
                "Pages" -> pages = values.firstOrNull()?.toIntOrNull()
                "Uploaded" -> uploaded = row.selectFirst("time[datetime]")
                    ?.attr("datetime")?.let { parseDate(it) } ?: 0L
                "Languages", "Language" -> Unit
                else -> tags += values
            }
        }
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc.selectFirst("#cover img")
                    ?.attr("src")?.takeIf { it.isNotBlank() }
                    ?.let { absoluteUrl(it) } ?: manga.thumbnail_url
                created.author = author ?: artist
                created.artist = artist
                created.genre = tags.distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.description = pages?.let { "$it pages" }
                created.status = SManga.COMPLETED
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url
                    chapter.name = if (pages != null) {
                        "Gallery ($pages pages)"
                    } else {
                        "Gallery"
                    }
                    chapter.chapter_number = 1f
                    chapter.date_upload = uploaded
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        var pages: Int? = null
        doc.select("#tags .tag-container").forEach { row ->
            if (row.ownText().trim().removeSuffix(":").trim() == "Pages") {
                pages = row.selectFirst(".name")?.text()?.trim()?.toIntOrNull()
            }
        }
        val thumbs = doc.select(".gallerythumb img").mapNotNull { img ->
            img.attr("data-src").takeIf { it.isNotBlank() }
                ?.let { absoluteUrl(it) }
        }.distinct()
        // .../<n>t.webp thumb -> .../<n>.webp full page; synthesize
        // 1..N from the first thumb so a truncated thumb grid can
        // never drop trailing pages.
        val base = thumbs.firstOrNull()?.let { THUMB_REGEX.find(it) }
        val images = when {
            base != null && pages != null && pages!! > 0 ->
                (1..pages!!).map { i ->
                    base.groupValues[1] + i + "." + base.groupValues[3]
                }
            else -> thumbs.map { thumb ->
                THUMB_REGEX.find(thumb)?.let { match ->
                    match.groupValues[1] + match.groupValues[2] +
                        "." + match.groupValues[3]
                } ?: thumb
            }.distinct()
        }
        if (images.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, baseUrl + chapter.url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun absoluteUrl(url: String): String? = when {
        url.startsWith("http") -> url
        url.startsWith("//") -> "https:$url"
        url.startsWith("/") -> baseUrl + url
        else -> null
    }

    private fun parseDate(value: String): Long = try {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
            .parse(value)?.time ?: 0L
    } catch (e: Exception) {
        0L
    }

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private val GALLERY_REGEX = Regex("""/g/\d+/""")
        private val THUMB_REGEX = Regex("""^(.*/)(\d+)t\.(\w+)$""")

        // Module lang -> nhentai.to /language/<name>; the site
        // lists these among its languages (verified live
        // 28 Dec 2026). "all" has no entry on purpose.
        private val LANGUAGE_NAMES = mapOf(
            "en" to "english",
            "ja" to "japanese",
            "zh" to "chinese",
            "ko" to "korean",
        )
    }
}
