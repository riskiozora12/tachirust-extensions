package eu.kanade.tachiyomi.multisrc.nhentaixxx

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
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * NHentai.xxx (https://nhentai.xxx) dedicated parser, 28 Dec 2026.
 *
 * The all-languages batch pointed the all/en/ja/zh modules at the
 * generic engine, which probes Madara/MangaThemesia URLs, so
 * Terbaru showed "no titles parsed", last error HTTP 404 on the
 * probed series archive (user screenshot 28 Dec 2026). Markup
 * verified live the same day via impit (skill impit_tls) through
 * the phone proxy (VM egress times out on this host):
 *  - Cards: .gallery_item, a href /g/<id>/, title .caption,
 *    cover img.lazy data-src https://i5.nhentaimg.com/<...>/thumb.jpg,
 *    data-languages ids english=1, japanese=2, chinese=3
 *    (25 cards/page, homepage 5 Popular Now + 25 New Uploads).
 *  - Latest: /language/<name>/?page=N newest first; "all" uses
 *    the homepage and parses only the New Uploads box.
 *  - Popular: /language/<name>/popular/?page=N; "all" uses the
 *    homepage Popular Now box (the site has no unfiltered
 *    popular listing, /popular/ is 404).
 *  - Search: /search/?key=<query>&page=N. Site search is not
 *    language-filtered ("language:english maid" and
 *    "english, maid" both verified empty), so language modules
 *    filter cards client-side by data-languages.
 *  - Detail: h1 title, cover.jpg, li.tags rows (Tags/Artists/
 *    Groups/Languages/Category, values in .tag_name), Pages: N
 *    (.tag_name.pages, mirrored in hidden #load_pages).
 *  - Reader: one gallery = one chapter; detail embeds only the
 *    first 10 thumbs (.gt_th img data-src .../<n>t.jpg), so the
 *    exact full-image pattern is read from reader page 1
 *    (#fimg data-src .../1.webp) and synthesized 1..N
 *    (916.webp of a 916-page gallery verified HTTP 200).
 * No desktop UA override: the app/WebView mobile UA stays, so any
 * Cloudflare clearance from WebView remains valid for requests.
 * versionId = 2, host-locked, own icon per module.
 */
abstract class NhentaiXxxSource(
    override val lang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "NHentai.xxx"
    override val baseUrl = "https://nhentai.xxx"
    override val supportsLatest = true
    override val versionId = 2

    private val languageName: String? = LANGUAGE_NAMES[lang]
    private val languageId: String? = LANGUAGE_IDS[lang]

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    // Gelombang 3 genre/kategori asli situs (riset3).
    private class CategoryFilter :
        eu.kanade.tachiyomi.source.model.Filter.Text("Tag (slug)")

    // Checklist multi 31 Dec 2026: tag slug -> frasa search term
    // AND (audit: dua tag menyusutkan hasil jauh). Daftar tag
    // populer situs; tag lain lewat Tag (slug).
    private class TagCheck(name: String) :
        eu.kanade.tachiyomi.source.model.Filter.CheckBox(name)

    private class TagGroup :
        eu.kanade.tachiyomi.source.model.Filter.Group<TagCheck>(
            "Tag",
            listOf(
                "big-breasts", "sole-female", "sole-male", "anal",
                "group", "nakadashi", "stockings", "lolicon",
                "blowjob", "schoolgirl-uniform", "glasses", "full-color",
                "yaoi", "rape", "shotacon", "multi-work-series",
                "males-only", "mosaic-censorship", "bondage", "ahegao",
                "incest", "x-ray", "milf", "dark-skin",
                "paizuri", "sex-toys", "twintails", "double-penetration",
                "defloration", "netorare", "futanari", "ponytail",
                "tankoubon", "ffm-threesome", "anal-intercourse", "femdom",
                "hairy", "yuri", "collar", "big-penis",
                "swimsuit", "kemonomimi", "impregnation", "dilf",
                "full-censorship", "muscle", "bbm", "kissing",
                "cheating", "big-ass", "rough-translation", "sweating",
                "pantyhose", "sister", "masturbation", "tentacles",
                "uncensored", "mind-break", "mind-control", "bikini",
                "lactation", "gloves", "crossdressing", "mmf-threesome",
                "tomgirl", "schoolboy-uniform", "extraneous-ads", "pregnant",
                "urination", "exhibitionism", "huge-breasts", "handjob",
                "teacher", "females-only", "unusual-pupils", "maid",
                "beauty-mark", "fingering", "furry", "gender-change",
                "story-arc", "very-long-hair", "mother", "harem",
                "horns", "lingerie", "condom", "tail",
                "cunnilingus", "anthology", "footjob", "catgirl",
                "gag", "drugs", "small-breasts", "piercing",
                "prostitution", "garter-belt", "big-areolae", "stomach-deformation",
            ).map { TagCheck(it) },
        ) {
        val values: List<String>
            get() = state.filter { it.state }.map { it.name }
    }

    override fun getFilterList(): FilterList =
        FilterList(
        eu.kanade.tachiyomi.source.model.Filter.Header(
            "Tag checklist = search term AND (bukan tag persis); " +
                "daftar tag populer, tag lain lewat Tag (slug)",
        ),
        TagGroup(), CategoryFilter(),
    )

    override suspend fun getPopularManga(page: Int): MangasPage {
        val language = languageName
            ?: return homeBoxPage("Popular Now", page, paginated = false)
        return listPage("/language/$language/popular/?page=$page", page)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val language = languageName
            ?: return homeBoxPage("New Uploads", page, paginated = true)
        return listPage("/language/$language/?page=$page", page)
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val extra = filters.filterIsInstance<CategoryFilter>()
            .firstOrNull()?.state?.trim()?.lowercase()
            ?.replace(" ", "-")?.takeIf { it.isNotBlank() }
        val tags = filters.filterIsInstance<TagGroup>()
            .firstOrNull()?.values.orEmpty()
        val terms = (tags.map { it.replace("-", " ") } +
            listOfNotNull(extra?.replace("-", " ")) +
            listOfNotNull(query.trim().takeIf { it.isNotBlank() }))
            .joinToString(" ")
        if (terms.isBlank()) return getLatestUpdates(page)
        val url = "$baseUrl/search/?key=" +
            URLEncoder.encode(terms, "UTF-8") + "&page=$page"
        val doc = fetchDocument(url)
        val mangas = parseList(doc, filterLanguage = true)
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException(
                    "Tidak ada hasil / no results — $name: $terms",
                )
            }
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private suspend fun listPage(path: String, page: Int): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = parseList(doc, filterLanguage = false)
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException("Daftar kosong / empty list — $name: $path")
            }
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    // Homepage carries a Popular Now box above New Uploads; parse
    // only the requested box so the two lists do not mix.
    private suspend fun homeBoxPage(
        heading: String,
        page: Int,
        paginated: Boolean,
    ): MangasPage {
        if (!paginated && page > 1) return MangasPage(emptyList(), false)
        val path = if (page <= 1) "/" else "/?page=$page"
        val doc = fetchDocument(baseUrl + path)
        // The h2 heading sits in .content_box, above the
        // .galleries_box card grid inside the same box.
        val box = doc.select(".content_box").firstOrNull { element ->
            element.selectFirst("h2")?.text()?.contains(heading) == true
        }
        val mangas = if (box != null) {
            parseCards(box.select(".gallery_item"), filterLanguage = false)
        } else if (page > 1) {
            parseList(doc, filterLanguage = false)
        } else {
            emptyList()
        }
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException("Daftar kosong / empty list — $name: $path")
            }
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, paginated && hasNextPage(doc, page))
    }

    private fun parseList(
        doc: Document,
        filterLanguage: Boolean,
    ): List<SManga> = parseCards(doc.select(".gallery_item"), filterLanguage)

    private fun parseCards(
        cards: List<Element>,
        filterLanguage: Boolean,
    ): List<SManga> = cards.mapNotNull { card ->
        if (filterLanguage && languageId != null) {
            val ids = card.attr("data-languages").split(" ")
            if (languageId !in ids) return@mapNotNull null
        }
        val href = card.selectFirst("a[href*=/g/]")?.attr("href")
            ?: return@mapNotNull null
        val title = card.selectFirst(".caption")?.text()?.trim()
            ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        SManga.create().also { manga ->
            manga.title = title
            manga.url = normalizeUrl(href)
            manga.thumbnail_url = card.selectFirst("img.lazy")
                ?.attr("data-src")?.takeIf { it.isNotBlank() }
                ?.let { absoluteUrl(it) }
        }
    }.distinctBy { it.url }

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.select("a.page-link").any { link ->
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
        val title = doc.selectFirst("h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException(
                "Galeri tidak ditemukan / gallery not found — ${manga.url}",
            )
        val pages = pageCount(doc)
        val details = if (fetchDetails) {
            val tags = mutableListOf<String>()
            var author: String? = null
            var artist: String? = null
            doc.select("li.tags").forEach { row ->
                val label = row.selectFirst("span.text")?.text()
                    ?.removeSuffix(":")?.trim()
                val values = row.select(".tag_name")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                when (label) {
                    "Artists" -> artist = values.joinToString()
                        .takeIf { it.isNotBlank() }
                    "Groups" -> author = values.joinToString()
                        .takeIf { it.isNotBlank() }
                }
                if (label != null && label != "Languages" &&
                    label != "Language"
                ) {
                    tags += values
                }
            }
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc.select("img")
                    .firstNotNullOfOrNull { img ->
                        img.attr("data-src")
                            .takeIf { it.endsWith("/cover.jpg") }
                            ?.let { absoluteUrl(it) }
                    } ?: manga.thumbnail_url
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
                    chapter.date_upload = uploadedAt(doc)
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        val pages = pageCount(doc)
        // Reader page 1 carries the exact full-image URL
        // (#fimg data-src .../1.webp); synthesize 1..N from it.
        // Fall back to the first detail thumb (.../1t.jpg) with
        // the site's webp full images if that fetch fails.
        val firstFull = try {
            val reader = fetchDocument(baseUrl + chapter.url + "1/")
            reader.selectFirst("#fimg")?.attr("data-src")
                ?.takeIf { it.isNotBlank() }?.let { absoluteUrl(it) }
        } catch (e: IOException) {
            null
        }
        val pattern = firstFull?.let { FULL_REGEX.find(it) }
        val images = when {
            pattern != null && pages != null && pages > 0 ->
                (1..pages).map { i ->
                    pattern.groupValues[1] + i + "." + pattern.groupValues[3]
                }
            pattern != null -> listOf(firstFull)
            else -> {
                val thumbBase = doc.select(".gt_th img")
                    .firstNotNullOfOrNull { img ->
                        img.attr("data-src").takeIf { it.isNotBlank() }
                            ?.let { absoluteUrl(it) }
                            ?.let { THUMB_REGEX.find(it) }
                    }
                if (thumbBase != null && pages != null && pages > 0) {
                    (1..pages).map { i ->
                        thumbBase.groupValues[1] + i + ".webp"
                    }
                } else {
                    doc.select(".gt_th img").mapNotNull { img ->
                        img.attr("data-src").takeIf { it.isNotBlank() }
                            ?.let { absoluteUrl(it) }
                            ?.let { thumb ->
                                THUMB_REGEX.find(thumb)?.let { match ->
                                    match.groupValues[1] +
                                        match.groupValues[2] + ".webp"
                                }
                            }
                    }.distinct()
                }
            }
        }
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — ${chapter.url}",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, baseUrl + chapter.url, imageUrl)
        }
    }

    private fun pageCount(doc: Document): Int? =
        doc.selectFirst("#load_pages")?.attr("value")?.toIntOrNull()
            ?: doc.selectFirst(".tag_name.pages")?.text()?.trim()
                ?.toIntOrNull()

    private fun uploadedAt(doc: Document): Long {
        val utc = doc.selectFirst(".uploaded[data-utc]")
            ?.attr("data-utc")?.takeIf { it.isNotBlank() } ?: return 0L
        return try {
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
                .apply { timeZone = TimeZone.getTimeZone("UTC") }
                .parse(utc)?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl)
        return if (path.startsWith("/")) path else "/$path"
    }

    private fun absoluteUrl(url: String): String? = when {
        url.startsWith("http") -> url
        url.startsWith("//") -> "https:$url"
        url.startsWith("/") -> baseUrl + url
        else -> null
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
        private val FULL_REGEX = Regex("""^(.*/)(\d+)\.(\w+)$""")
        private val THUMB_REGEX = Regex("""^(.*/)(\d+)t\.(\w+)$""")

        // Module lang -> nhentai.xxx /language/<name> and the
        // data-languages id on cards (verified live 28 Dec 2026).
        // "all" has no entry on purpose.
        private val LANGUAGE_NAMES = mapOf(
            "en" to "english",
            "ja" to "japanese",
            "zh" to "chinese",
        )
        private val LANGUAGE_IDS = mapOf(
            "en" to "1",
            "ja" to "2",
            "zh" to "3",
        )
    }
}
