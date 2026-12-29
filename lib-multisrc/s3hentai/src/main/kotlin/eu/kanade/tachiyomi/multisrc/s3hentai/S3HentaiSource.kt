package eu.kanade.tachiyomi.multisrc.s3hentai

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
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * 3Hentai (https://3hentai.net) dedicated parser, 28 Dec 2026.
 *
 * The all-languages batch pointed all 28 modules at the generic
 * engine, which knows Madara/MangaThemesia/WordPress cards only, so
 * Terbaru/Jelajahi listed series pages ("Serie .hack", covers mostly
 * missing) and detail showed "0 bab" (user screenshot 28 Dec 2026).
 * Markup verified live the same day via impit (skill impit_tls):
 *  - Cards: .doujin-col a.cover href /d/<id>, cover img data-src
 *    (https://s1.3hentai.xyz/d<...>/thumb.jpg), title in .title.
 *  - Popular: homepage "Popular Hentai at the moment", paginated
 *    /<page> (unfiltered, like E-Hentai /popular).
 *  - Latest: /language/<name>/<page>, newest first (same order as
 *    search language:<name>). All 27 module languages exist on the
 *    site (checked live); "all" falls back to the homepage.
 *  - Search: /search?q=language:<name> <query>&page=N.
 *  - Detail: h1 title, cover.jpg, .tag-container field rows
 *    (Categories/Series/Characters/Tags/Artists/Groups/Languages),
 *    Pages count, time[datetime] upload date.
 *  - Reader: one gallery = one chapter; #thumbnail-gallery thumbs
 *    .../<n>t.jpg on one page even for 76-page galleries, full page
 *    is the same URL without the t (verified /d/<id>/1 img 1.jpg).
 * No desktop UA override: the app/WebView mobile UA stays, so any
 * Cloudflare clearance from WebView remains valid for requests.
 * versionId = 2, host-locked, own icon per module.
 */
abstract class S3HentaiSource(
    override val lang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "3Hentai"
    override val baseUrl = "https://3hentai.net"
    override val supportsLatest = true
    override val versionId = 2

    private val languageName: String? = LANGUAGE_NAMES[lang]

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    // Genre checkbox (29 Dec 2026, user screenshot: filter was a
    // bare text box). Top 100 tags from 3hentai.net/tags-popular;
    // site search syntax verified live via impit: include
    // tag:"full color", exclude -tag:"full color", combined with
    // language:english and with a second tag (25 cards each).
    // tag:full-color without quotes returns nothing.
    private class GenreFilter : Filter.Group<GenreCheck>(
        "Genre / Tag",
        GENRES.map { GenreCheck(it) },
    )

    private class GenreCheck(name: String) :
        Filter.TriState(name)

    private class TagFilter : Filter.Text(
        "Tag lain (opsional, mis. tag:\"full color\")",
    )

    override fun getFilterList(): FilterList = FilterList(GenreFilter(), TagFilter())

    override suspend fun getPopularManga(page: Int): MangasPage {
        // EXT17-03: homepage popular is all-languages; scope it to this
        // module's language through search instead.
        val language = languageName
            ?: return listPage(if (page <= 1) "/" else "/$page", page)
        val terms = "language:$language"
        val url = "$baseUrl/search?q=" + URLEncoder.encode(terms, "UTF-8") +
            if (page > 1) "&page=$page" else ""
        val doc = fetchDocument(url)
        val mangas = parseList(doc)
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Daftar kosong / empty list — $name: $terms")
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val language = languageName ?: return getPopularManga(page)
        val path = "/language/$language" + if (page > 1) "/$page" else ""
        return listPage(path, page)
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val tag = filters.filterIsInstance<TagFilter>().firstOrNull()
            ?.state?.trim().orEmpty()
        val genreTerms = filters.filterIsInstance<GenreFilter>()
            .firstOrNull()?.state.orEmpty().mapNotNull { check ->
                when (check.state) {
                    Filter.TriState.STATE_INCLUDE ->
                        "tag:\"${check.name}\""
                    Filter.TriState.STATE_EXCLUDE ->
                        "-tag:\"${check.name}\""
                    else -> null
                }
            }
        val terms = (listOfNotNull(
            languageName?.let { "language:$it" },
            query.trim().takeIf { it.isNotBlank() },
            tag.takeIf { it.isNotBlank() },
        ) + genreTerms).joinToString(" ")
        if (terms.isBlank()) return getLatestUpdates(page)
        val url = "$baseUrl/search?q=" + URLEncoder.encode(terms, "UTF-8") +
            if (page > 1) "&page=$page" else ""
        val doc = fetchDocument(url)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            // EXT17-05: empty search is a result, not an error.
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

    private fun parseList(doc: Document): List<SManga> =
        doc.select(".doujin-col").mapNotNull { card ->
            val link = card.selectFirst("a.cover") ?: return@mapNotNull null
            val href = link.attr("href")
            if (!href.contains("/d/")) return@mapNotNull null
            val title = card.selectFirst(".title")?.text()?.trim()
                ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(href)
                manga.thumbnail_url = card.selectFirst("img")?.let { img ->
                    img.attr("data-src").takeIf { it.startsWith("http") }
                        ?: img.attr("src").takeIf { it.startsWith("http") }
                }
            }
        }.distinctBy { it.url }

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.select("a.page-link").any { link ->
            // EXT17-03: exact page match, not substring (page=2 in page=21)
            val href = link.attr("href")
            href.substringBefore('?').trimEnd('/').substringAfterLast('/') ==
                (page + 1).toString() ||
                Regex("[?&]page=${page + 1}(&|$)").containsMatchIn(href)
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
        val pages = doc.select(".tag-container")
            .firstNotNullOfOrNull { row ->
                if (row.ownText().contains("Pages:")) {
                    PAGES_REGEX.find(row.text())?.groupValues?.get(1)
                } else {
                    null
                }
            }
        val details = if (fetchDetails) {
            val tags = mutableListOf<String>()
            var author: String? = null
            var artist: String? = null
            doc.select(".tag-container").forEach { row ->
                val label = row.selectFirst("span.font-weight-bold")?.text()
                    ?.removeSuffix(":")?.trim()
                    ?: row.ownText().substringBefore(":").trim()
                        .takeIf { it.isNotBlank() }
                val values = row.select("a.name")
                    .map { it.text().trim() }.filter { it.isNotBlank() }
                when (label) {
                    "Artists" -> artist = values.joinToString()
                        .takeIf { it.isNotBlank() }
                    "Groups" -> author = values.joinToString()
                        .takeIf { it.isNotBlank() }
                }
                if (label != null && label != "Languages" &&
                    label != "Language" && label != "Pages"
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
                            .takeIf { it.startsWith("http") && it.endsWith("/cover.jpg") }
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
                    chapter.date_upload = parseUploaded(doc)
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        val images = doc.select("#thumbnail-gallery .single-thumb img")
            .mapNotNull { img ->
                val thumb = img.attr("data-src").takeIf { it.startsWith("http") }
                    ?: img.attr("src").takeIf { it.startsWith("http") }
                    ?: return@mapNotNull null
                // .../<n>t.jpg thumb -> .../<n>.jpg full page.
                if (thumb.endsWith("t.jpg")) {
                    thumb.dropLast("t.jpg".length) + ".jpg"
                } else {
                    thumb
                }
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

    private fun parseUploaded(doc: Document): Long {
        val datetime = doc.selectFirst("time[datetime]")?.attr("datetime")
            ?: return 0L
        return try {
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.ROOT)
                .apply { timeZone = TimeZone.getTimeZone("UTC") }
                .parse(datetime)?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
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

        private val GENRES = listOf(
        "big breasts (female)",
        "sole female",
        "sole male",
        "group",
        "stockings (female)",
        "nakadashi (female)",
        "anal (female)",
        "blowjob (female)",
        "schoolgirl uniform (female)",
        "rape (female)",
        "ahegao (female)",
        "double penetration (female)",
        "defloration",
        "milf",
        "paizuri (female)",
        "x-ray (female)",
        "bondage (female)",
        "full color",
        "glasses (female)",
        "netorare (female)",
        "tankoubon",
        "incest",
        "multi-work series",
        "mosaic censorship",
        "sex toys (female)",
        "mind break (female)",
        "impregnation (female)",
        "hairy (female)",
        "swimsuit (female)",
        "ffm threesome",
        "glasses (male)",
        "cheating (female)",
        "dilf",
        "ponytail (female)",
        "femdom",
        "big ass (female)",
        "sweating (female)",
        "futanari (female)",
        "collar (female)",
        "twintails (female)",
        "schoolboy uniform (male)",
        "mmf threesome",
        "pantyhose (female)",
        "full censorship",
        "bbm",
        "sister",
        "yuri",
        "bikini (female)",
        "story arc",
        "uncensored",
        "yaoi",
        "lactation (female)",
        "big penis (male)",
        "anal (male)",
        "huge breasts (female)",
        "dark skin (female)",
        "mind control (female)",
        "exhibitionism (female)",
        "males only",
        "muscle (male)",
        "lingerie (female)",
        "dark skin (male)",
        "gloves (female)",
        "mother",
        "group (female)",
        "masturbation (female)",
        "drugs (female)",
        "garter belt (female)",
        "kissing (female)",
        "fingering",
        "teacher (female)",
        "maid (female)",
        "condom (male)",
        "blackmail (female)",
        "prostitution (female)",
        "footjob (female)",
        "unusual pupils (female)",
        "small breasts",
        "kemonomimi (female)",
        "bukkake (female)",
        "beauty mark (female)",
        "gender change (male)",
        "pregnant (female)",
        "virginity",
        "harem (female)",
        "urination (female)",
        "deepthroat (female)",
        "gag (female)",
        "anal intercourse (female)",
        "tentacles (female)",
        "bbw (female)",
        "gender bender (male)",
        "cunnilingus (female)",
        "big areolae (female)",
        "crossdressing (male)",
        "handjob (female)",
        "filming (female)",
        "group (male)",
        "very long hair (female)",
        "piercing (female)",
        )

        // Module lang -> 3hentai.net /language/<name>; every name
        // below verified live 28 Dec 2026 (filipino does not exist,
        // the site calls it tagalog). "all" has no entry on purpose.
        private val LANGUAGE_NAMES = mapOf(
            "en" to "english",
            "id" to "indonesian",
            "ja" to "japanese",
            "zh" to "chinese",
            "ko" to "korean",
            "es" to "spanish",
            "fr" to "french",
            "de" to "german",
            "it" to "italian",
            "pt" to "portuguese",
            "ru" to "russian",
            "th" to "thai",
            "vi" to "vietnamese",
            "nl" to "dutch",
            "pl" to "polish",
            "hu" to "hungarian",
            "cs" to "czech",
            "uk" to "ukrainian",
            "tr" to "turkish",
            "ar" to "arabic",
            "bg" to "bulgarian",
            "ceb" to "cebuano",
            "jv" to "javanese",
            "la" to "latin",
            "is" to "icelandic",
            "my" to "burmese",
            "tl" to "tagalog",
        )
    }
}
