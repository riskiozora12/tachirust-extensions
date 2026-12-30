package eu.kanade.tachiyomi.multisrc.hentaiera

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

/**
 * HentaiEra (https://hentaiera.com) dedicated parser, 28 Dec 2026.
 *
 * User screenshots 28 Dec 2026: grid titles were the category
 * ("Artist CG"/"Western") and detail showed "0 bab". All 8 language
 * modules used the generic engine, which takes the first heading
 * anchor in each card — on this site that is the /category/ link —
 * and knows no chapter list for gallery sites.
 * Markup verified live the same day via impit (skill impit_tls):
 *  - Cards: .thumb, real title in h2.gallery_title a
 *    href /gallery/<id>/, cover img data-src .../thumb.jpg.
 *  - Latest: homepage /?page=N (25 cards); per language
 *    /language/<name>/?page=N. "all" uses the homepage.
 *  - Popular: /search/?key=&pp=1 (the site's own sort toggle;
 *    its pagination links point at /popular which 404s, so page
 *    stays on the pp search URL).
 *  - Search: /search/?key=<query>&page=N. The language toggle
 *    params (jp=1 etc.) do not filter results (verified live:
 *    identical result set), so search is unfiltered.
 *  - Detail: h1 title, .left_cover img data-src cover.jpg,
 *    ul.galleries_info rows (Parodies/Characters/Tags/Artists/
 *    Groups/Languages/Category), #pages_btn "N Pages".
 *  - Reader: one gallery = one chapter; .gthumb thumbs
 *    .../<n>t.jpg for every page, full page is the same URL
 *    without the t (verified on /view/<id>/1/: 1.jpg, HTTP 200).
 * No desktop UA override: the app/WebView mobile UA stays, so any
 * Cloudflare clearance from WebView remains valid for requests.
 * versionId = 2, host-locked, own icon per module.
 */
abstract class HentaiEraSource(
    override val lang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "HentaiEra"
    override val baseUrl = "https://hentaiera.com"
    override val supportsLatest = true
    override val versionId = 2

    private val languageName: String? = LANGUAGE_NAMES[lang]

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    // Form search situs: order lt/pp/dl/tr, category
    // mg/dj/ws/is/ac/gc, language en/jp/es/fr/kr/de/ru (1/0).
    private class OrderFilter :
        eu.kanade.tachiyomi.source.model.Filter.Select<String>(
            "Sort",
            arrayOf("Latest", "Popular", "Downloaded", "Top Rated"),
        ) {
        val value: String
            get() = arrayOf("lt", "pp", "dl", "tr")[state]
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
            get() = state.filter { it.state }
                .map { check -> pairs.first { it.first == check.name }.second }
        val allValues: List<String> get() = pairs.map { it.second }
    }

    private class CategoryGroup : CheckGroup(
        "Category",
        listOf(
            "Manga" to "mg", "Doujinshi" to "dj", "Western" to "ws",
            "Image Set" to "is", "Artist CG" to "ac", "Game CG" to "gc",
        ),
    )

    private class LanguageGroup : CheckGroup(
        "Language",
        listOf(
            "English" to "en", "Japanese" to "jp", "Spanish" to "es",
            "French" to "fr", "Korean" to "kr", "German" to "de",
            "Russian" to "ru",
        ),
    )

    private class TagTextFilter :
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
                "big-breasts", "sole-female", "sole-male", "nakadashi",
                "anal", "lolicon", "blowjob", "group",
                "stockings", "mosaic-censorship", "full-color", "schoolgirl-uniform",
                "bondage", "dark-skin", "glasses", "ahegao",
                "yaoi", "shotacon", "rape", "variant-set",
                "big-penis", "paizuri", "furry", "x-ray",
                "big-ass",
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
        OrderFilter(), CategoryGroup(), LanguageGroup(),
        TagGroup(), TagTextFilter(),
    )

    override suspend fun getPopularManga(page: Int): MangasPage =
        listPage("/search/?key=&pp=1" + pageParam(page), page)

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val language = languageName
        val path = if (language != null) {
            "/language/$language/" + if (page > 1) "?page=$page" else ""
        } else if (page > 1) {
            "/?page=$page"
        } else {
            "/"
        }
        return listPage(path, page)
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val order = filters.filterIsInstance<OrderFilter>()
            .firstOrNull()?.value ?: "lt"
        val tags = filters.filterIsInstance<TagGroup>()
            .firstOrNull()?.values.orEmpty()
        val extra = filters.filterIsInstance<TagTextFilter>()
            .firstOrNull()?.state?.trim()?.lowercase()
            ?.replace(" ", "-")?.takeIf { it.isNotBlank() }
        val terms = (tags.map { it.replace("-", " ") } +
            listOfNotNull(extra?.replace("-", " ")) +
            listOfNotNull(query.trim().takeIf { it.isNotBlank() }))
            .joinToString(" ")
        val params = mutableListOf(
            "key=" + URLEncoder.encode(terms, "UTF-8"),
        )
        listOf("lt", "pp", "dl", "tr").forEach {
            params += "$it=" + if (it == order) "1" else "0"
        }
        val categories = filters.filterIsInstance<CategoryGroup>()
            .firstOrNull()
        categories?.allValues?.forEach { value ->
            val on = categories.values.isEmpty() ||
                value in categories.values
            params += "$value=" + if (on) "1" else "0"
        }
        val languages = filters.filterIsInstance<LanguageGroup>()
            .firstOrNull()
        languages?.allValues?.forEach { value ->
            val on = languages.values.isEmpty() ||
                value in languages.values
            params += "$value=" + if (on) "1" else "0"
        }
        if (page > 1) params += "page=$page"
        val doc = fetchDocument(
            "$baseUrl/search/?" + params.joinToString("&"),
        )
        val mangas = parseList(doc)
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

    private fun pageParam(page: Int): String =
        if (page > 1) "&page=$page" else ""

    private suspend fun listPage(path: String, page: Int): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            if (page == 1) throw IOException("Daftar kosong / empty list — $name: $path")
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private fun parseList(doc: Document): List<SManga> =
        doc.select(".thumb").mapNotNull { card ->
            val link = card.selectFirst("h2.gallery_title a")
                ?: return@mapNotNull null
            val href = link.attr("href")
            if (!href.contains("/gallery/")) return@mapNotNull null
            val title = link.text().trim()
                .takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(href)
                manga.thumbnail_url = card.selectFirst("img")?.let { img ->
                    img.attr("data-src").takeIf { it.startsWith("http") }
                        ?: img.attr("src").takeIf { it.startsWith("http") }
                }
            }
        }.distinctBy { it.url }

    private fun hasNextPage(doc: Document, page: Int): Boolean {
        val next = Regex("""[?&]page=${page + 1}(&|$)""")
        return doc.select("a.page-link").any { next.containsMatchIn(it.attr("href")) }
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
            ?: throw IOException("Galeri tidak ditemukan / gallery not found — ${manga.url}")
        val pages = doc.selectFirst("#pages_btn")?.text()
            ?.let { PAGES_REGEX.find(it)?.groupValues?.get(1) }
            ?: doc.select(".gthumb").size.takeIf { it > 0 }?.toString()
        val details = if (fetchDetails) {
            val tags = mutableListOf<String>()
            var author: String? = null
            var artist: String? = null
            doc.select("ul.galleries_info li").forEach { row ->
                val label = row.selectFirst("span.tags_text")?.text()?.trim()
                val values = row.select(".info_tags a .item_name")
                    .map { it.text().trim() }.filter { it.isNotBlank() }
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
                created.thumbnail_url = doc.selectFirst(".left_cover img")
                    ?.attr("data-src")?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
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
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        val images = doc.select(".gthumb img")
            .mapNotNull { img ->
                val thumb = img.attr("data-src").takeIf { it.startsWith("http") }
                    ?: img.attr("src").takeIf { it.startsWith("http") }
                    ?: return@mapNotNull null
                // .../<n>t.jpg thumb -> .../<n>.jpg full page.
                THUMB_REGEX.replace(thumb, ".$1")
            }.distinct()
        if (images.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, baseUrl + chapter.url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl)
        return if (path.startsWith("/")) path else "/$path"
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
        private val PAGES_REGEX = Regex("""(\d+)""")
        private val THUMB_REGEX = Regex("""t\.(jpg|png|webp)$""")

        // Module lang -> hentaiera.com /language/<name>; the seven
        // names are the site's own language menu. "all" has no
        // entry on purpose (homepage latest).
        private val LANGUAGE_NAMES = mapOf(
            "en" to "english",
            "ja" to "japanese",
            "es" to "spanish",
            "fr" to "french",
            "ko" to "korean",
            "de" to "german",
            "ru" to "russian",
        )
    }
}
