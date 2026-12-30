package eu.kanade.tachiyomi.multisrc.inkwell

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
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URLEncoder

/**
 * Inkwell (https://inkwelt.xyz) dedicated parser, 29 Dec 2026.
 *
 * User screenshot 06:40 WITA: chapter names "Chapter 2723m ago"
 * (relative time glued to the name, number parsed as 2723,
 * 2696 chapters "missing", every date "Hari Ini"). The module
 * pointed at the generic engine, which took the whole anchor
 * text; the site is Next.js and name/time are separate spans.
 * No upstream Keiyoushi parser for this site was found, so
 * this reads the site's own markup/payload, verified live
 * 29 Dec 2026 via impit_tls + phone proxy (VM egress timed
 * out):
 *  - Popular: home order=hot, Latest: order=new, both the
 *    #latest section (60 cards article.comic-card, lp=<page>,
 *    streamed in a hidden div identified by its Prev/Next
 *    page link to #latest). lang=<en|id> per module.
 *  - Search: /search?lang=<lang>&kind=all&q=<query>&page=<n>,
 *    24 cards per page. Genre filter (user screenshot
 *    29 Dec 2026 09:00 WITA: filter sheet had no genre):
 *    the site's own browse select lists 43 genres and takes
 *    repeated genre=<Name> params (AND), verified live.
 *  - Duplicate titles: the site lists the same series under
 *    two title ids ("A Regressor's Tale..." / "The
 *    Regressor's Tale...", same cover, same latest chapter).
 *    Cards dedupe on the article-stripped normalized title
 *    plus the latest-chapter label, so a genuinely different
 *    series sharing a title keeps its own card.
 *  - Detail: /title/<id> h1, og:image cover, meta description,
 *    genre links, author from JSON-LD.
 *  - Chapters: RSC payload "chapters" array (id/name/number/
 *    scanlator/uploadedAt epoch/index) holds every chapter
 *    (Berserk 405, SSR list shows only 100). Names stay clean
 *    ("Chapter 27"), the number comes from "Chapter N" in the
 *    name because the payload number field is the group
 *    number on e.g. "Group 2 Chapter 386" (number=2), the
 *    group prefix becomes the scanlator, and uploadedAt is
 *    the real date. DOM chapter-panel spans are the fallback.
 *  - Reader: /read/<id> img /api/img/p/<title>/<chapter>/<n>.
 * No desktop UA override: the app/WebView mobile UA stays.
 * versionId = 2, host-locked, own icon.
 */
open class InkwellSource(
    override val lang: String = "en",
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "Inkwell"
    override val baseUrl = "https://inkwelt.xyz"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    override suspend fun getPopularManga(page: Int): MangasPage =
        parseHomeSection(page, "hot")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        parseHomeSection(page, "new")

    private suspend fun parseHomeSection(page: Int, order: String): MangasPage {
        val url = "$baseUrl/?kind=all&lang=$lang&period=day" +
            "&order=$order&layout=grid&lp=$page&mp=1&wp=1"
        val document = fetchDocumentOrNullOn404(url, page)
            ?: return MangasPage(emptyList(), false)
        // The #latest section streams in a hidden div; its own
        // Prev/Next page links are the only #latest links with
        // that text, so they identify the section reliably.
        val pager = document.select("a[href*=#latest]").firstOrNull {
            val text = it.text()
            text.contains("Next page") || text.contains("Prev page")
        }
        // LOW-3: no pager -> no section guess; cards from every
        // section would mix Popular/Latest. Empty is honest here
        // only on page >1; page 1 throws below via empty check.
        val section = pager?.parents()?.firstOrNull { it.hasAttr("hidden") }
        val mangas = section?.let { parseCards(it) } ?: emptyList()
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Tidak ada judul ditemukan / no titles — $url")
        }
        val hasNext = document.select("a[href*=#latest]")
            .any { it.text().contains("Next page") }
        return MangasPage(mangas, mangas.isNotEmpty() && hasNext)
    }

    override fun getFilterList(): FilterList = FilterList(SortFilter(), StatusFilter(), TypeFilter(), GenreGroup())


    private class SortFilter : Filter.Select<String>(
        "Urutan",
        arrayOf("Terbaru", "Seri Baru", "A-Z"),
    ) {
        val value: String get() = arrayOf("latest", "added", "title")[state]
    }

    private class StatusFilter : Filter.Select<String>(
        "Status",
        arrayOf("Semua", "Ongoing", "Completed", "Hiatus", "Cancelled"),
    ) {
        val value: String get() = arrayOf("", "ONGOING", "COMPLETED", "ON_HIATUS", "CANCELLED")[state]
    }

    private class TypeFilter : Filter.Select<String>(
        "Tipe",
        arrayOf("Semua", "Manga", "Webtoon", "Manhwa", "Manhua"),
    ) {
        val value: String get() = arrayOf("all", "manga", "webtoon", "manhwa", "manhua")[state]
    }
    private class GenreCheckBox(name: String) : Filter.CheckBox(name)

    private class GenreGroup : Filter.Group<GenreCheckBox>(
        "Genre",
        GENRES.map { GenreCheckBox(it) },
    )

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val genres = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.state.orEmpty()
            .filter { it.state }
            .joinToString("") {
                "&genre=" + URLEncoder.encode(it.name, "UTF-8")
            }
        val kind = filters.filterIsInstance<TypeFilter>()
            .firstOrNull()?.value ?: "all"
        val status = filters.filterIsInstance<StatusFilter>()
            .firstOrNull()?.value.orEmpty()
        val sort = filters.filterIsInstance<SortFilter>()
            .firstOrNull()?.value ?: "latest"
        val url = "$baseUrl/search?lang=$lang&kind=$kind" +
            "&q=$encoded$genres&page=$page&sort=$sort" +
            if (status.isNotBlank()) "&status=$status" else ""
        val document = fetchDocumentOrNullOn404(url, page)
            ?: return MangasPage(emptyList(), false)
        val mangas = parseCards(document)
        val hasNext = document.select("a[href]").any { a ->
            Regex("[?&]page=(\\d+)").find(a.attr("href"))
                ?.groupValues?.get(1)?.toIntOrNull() == page + 1
        }
        return MangasPage(mangas, hasNext && mangas.isNotEmpty())
    }

    private fun parseCards(root: Element): List<SManga> =
        root.select("article.comic-card").mapNotNull { card ->
            val link = card.selectFirst("h3 a[href^=/title/]")
                ?: return@mapNotNull null
            val path = link.attr("href").substringBefore('#')
                .substringBefore('?')
            if (!TITLE_PATH_REGEX.matches(path)) return@mapNotNull null
            val title = link.text().trim().ifEmpty { return@mapNotNull null }
            val latest = card.selectFirst(".comic-meta a[href^=/read/]")
                ?.text()?.trim().orEmpty()
            SManga.create().also { manga ->
                manga.title = title
                manga.url = path
                manga.thumbnail_url = card.selectFirst("img[src]")
                    ?.attr("abs:src")?.trim()?.ifEmpty { null }
            } to latest
        }.distinctBy { it.first.url }
            .distinctBy { (manga, latest) ->
                normalizeTitle(manga.title) + "|" + latest.lowercase()
            }.map { it.first }

    /** "A Regressor's Tale" and "The Regressor's Tale" are
     * the same series listed twice; strip the leading article
     * and punctuation so the pair collapses to one card. */
    private fun normalizeTitle(title: String): String = title
        .lowercase()
        .replace('’', '\'')
        .replace(NON_ALNUM_REGEX, " ")
        .trim()
        .removePrefix("the ")
        .removePrefix("an ")
        .removePrefix("a ")
        .replace(WHITESPACE_REGEX, " ")
        .trim()

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val url = baseUrl + manga.url
        val html = fetchHtml(url)
        val document = Jsoup.parse(html, url)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = document.selectFirst("h1")?.text()?.trim()
                    ?.ifEmpty { null } ?: manga.title
                created.thumbnail_url = document
                    .selectFirst("meta[property=og:image]")
                    ?.attr("content")?.trim()?.ifEmpty { null }
                    ?: manga.thumbnail_url
                created.description = document
                    .selectFirst("meta[name=description]")
                    ?.attr("content")?.trim()?.ifEmpty { null }
                created.author = AUTHOR_REGEX.findAll(html)
                    .map { unescapeJson(it.groupValues[1]) }
                    .distinct().joinToString().ifEmpty { null }
                created.artist = created.author
                created.genre = document
                    .select("a[href*=genre=]")
                    .map { it.text().trim() }
                    .filter { it.isNotEmpty() }
                    .distinct().joinToString().ifEmpty { null }
                created.status = SManga.UNKNOWN
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            parseChapters(html, document, url)
        } else {
            chapters
        }
        // Gelombang 2: urutan chapter terbaru-dulu dipastikan,
        // tidak ikut urutan API/situs yang bisa ascending.
        return SMangaUpdate(
            details,
            chapterList.sortedWith(
                compareByDescending<SChapter> { it.chapter_number }
                    .thenByDescending { it.date_upload },
            ),
        )
    }

    private fun parseChapters(
        html: String,
        document: Document,
        mangaUrl: String,
    ): List<SChapter> {
        // RSC payload: \"chapters\":[{\"id\":...,\"uploadedAt\":...}]
        val unescaped = html.replace("\\\"", "\"")
        val array = CHAPTERS_ARRAY_REGEX.find(unescaped)?.groupValues?.get(1)
        val fromPayload = array?.let { body ->
            CHAPTER_OBJECT_REGEX.findAll(body).map { match ->
                val rawName = unescapeJson(match.groupValues[2])
                    .replace(WHITESPACE_REGEX, " ").trim()
                val group = GROUP_PREFIX_REGEX.find(rawName)
                val cleanName = if (group != null) {
                    rawName.removePrefix(group.value).trim()
                } else {
                    rawName
                }
                val payloadScanlator = match.groupValues[4]
                    .takeUnless { it == "null" }
                    ?.removeSurrounding("\"")
                    ?.let { unescapeJson(it) }
                    ?.trim()?.ifEmpty { null }
                SChapter.create().also { chapter ->
                    chapter.url = "/read/" + match.groupValues[1]
                    chapter.name = cleanName.ifEmpty { rawName }
                    chapter.chapter_number = chapterNumber(
                        rawName,
                        match.groupValues[3].toFloatOrNull() ?: -1f,
                    )
                    chapter.scanlator = payloadScanlator
                        ?: group?.groupValues?.get(1)?.trim()
                    chapter.date_upload =
                        match.groupValues[5].toLongOrNull() ?: 0L
                }
            }.toList()
        }.orEmpty()
        val chapters = fromPayload.ifEmpty {
            // Fallback: SSR chapter-panel, name and relative
            // time are separate spans (never glue them).
            document.select(".chapter-panel a[href^=/read/]")
                .mapNotNull { link ->
                    val name = link.selectFirst("span.truncate")
                        ?.text()?.trim()?.ifEmpty { null }
                        ?: return@mapNotNull null
                    SChapter.create().also { chapter ->
                        chapter.url = link.attr("href")
                            .substringBefore('#').substringBefore('?')
                        chapter.name = name
                        chapter.chapter_number = chapterNumber(name, -1f)
                        chapter.date_upload = link
                            .selectFirst("span.font-mono")?.text()
                            ?.let { parseRelative(it) } ?: 0L
                    }
                }
        }.distinctBy { it.url }
            .sortedByDescending {
                if (it.chapter_number < 0f) Float.NEGATIVE_INFINITY
                else it.chapter_number
            }
        if (chapters.isEmpty()) {
            throw IOException(
                "Tidak ada bab ditemukan / no chapters — $mangaUrl",
            )
        }
        return chapters
    }

    /** Number from "Chapter N" in the name; the payload number
     * field alone is wrong when a group prefix is present. */
    private fun chapterNumber(name: String, fallback: Float): Float {
        // D-6: first "Chapter N" wins ("Chapter 10 - Chapter 11
        // preview" is chapter 10); group prefix has no keyword.
        val first = CHAPTER_NUMBER_REGEX.find(name) ?: return fallback
        return first.groupValues[1].toFloatOrNull() ?: fallback
    }

    private fun parseRelative(text: String): Long {
        val match = RELATIVE_REGEX.find(text.trim().lowercase())
            ?: return 0L
        val amount = match.groupValues[1].toLongOrNull() ?: return 0L
        val unitMs = when (match.groupValues[2]) {
            "m" -> 60_000L
            "h" -> 3_600_000L
            "d" -> 86_400_000L
            "w" -> 604_800_000L
            "mo" -> 2_592_000_000L
            "y" -> 31_536_000_000L
            else -> return 0L
        }
        return System.currentTimeMillis() - amount * unitMs
    }

    private fun unescapeJson(text: String): String = text
        .replace("\\/", "/")
        .replace("\\n", " ")
        .replace("\\u0026", "&")
        .replace("\\\\", "\\")

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val document = fetchDocument(url)
        val images = document.select("img[src*=/api/img/p/]")
            .mapNotNull { it.attr("abs:src").trim().ifEmpty { null } }
            .distinct()
            .sortedBy { imageUrl ->
                // LOW-3: "001.jpg" -> 1, not MAX_VALUE for all.
                Regex("(\\d+)").find(
                    imageUrl.substringBefore('?').substringAfterLast('/'),
                )?.groupValues?.get(1)?.toIntOrNull() ?: Int.MAX_VALUE
            }
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "buka di WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocumentOrNullOn404(
        url: String,
        page: Int,
    ): Document? = try {
        fetchDocument(url)
    } catch (e: IOException) {
        if (page > 1 && e.message?.contains("HTTP 404") == true) {
            null
        } else {
            throw e
        }
    }

    private suspend fun fetchDocument(url: String): Document =
        Jsoup.parse(fetchHtml(url), url)

    private suspend fun fetchHtml(url: String): String = try {
        val html = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        if (html.contains("<title>Just a moment", true) &&
            !html.contains("comic-card") &&
            !html.contains("chapter-panel")
        ) {
            throw IOException(
                "Situs minta verifikasi / verification required — " +
                    "buka di WebView: $url",
            )
        }
        html
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private const val SEARCH_PAGE_SIZE = 24
        // The site's own browse genre select, verified live
        // 29 Dec 2026; repeated genre= params combine as AND.
        private val GENRES = listOf(
            "Action", "Adventure", "Animals", "Comedy", "Cooking",
            "Crime", "Demon", "Drama", "Fantasy", "Gender Bender",
            "Heartwarming", "Historical", "Horror", "Isekai",
            "Magic", "Martial Arts", "Mecha", "Medical",
            "Military", "Monsters", "Murim", "Music", "Mystery",
            "Psychological", "Reincarnation", "Revenge", "Romance",
            "Royalty", "School Life", "Sci-Fi", "Short Story",
            "Slice of Life", "Sports", "Superhero", "Supernatural",
            "Superpowers", "Survival", "Thriller", "Time Travel",
            "Tragedy", "Video Games", "Villainess", "Wuxia",
        )
        private val NON_ALNUM_REGEX = """[^a-z0-9]+""".toRegex()
        private val TITLE_PATH_REGEX = """/title/\d+""".toRegex()
        private val WHITESPACE_REGEX = """\s+""".toRegex()
        private val CHAPTERS_ARRAY_REGEX =
            """"chapters":\[(\{.*?\})\]""".toRegex(RegexOption.DOT_MATCHES_ALL)
        private val CHAPTER_OBJECT_REGEX =
            """\{"id":"(\d+)","mangaId":"\d+","name":"((?:[^"\\]|\\.)*)","number":([\d.]+),"scanlator":(null|"(?:[^"\\]|\\.)*"),"uploadedAt":(\d+)"""
                .toRegex()
        private val GROUP_PREFIX_REGEX =
            """^(Group\s+\d+)\s+""".toRegex()
        private val CHAPTER_NUMBER_REGEX =
            """(?i)(?:chapter|ch\.?|episode)\s*(\d+(?:\.\d+)?)""".toRegex()
        private val RELATIVE_REGEX =
            """^(\d+)\s*(mo|m|h|d|w|y)\s+ago$""".toRegex()
        private val AUTHOR_REGEX =
            """"author":\[\{"@type":"Person","name":"((?:[^"\\]|\\.)*)""""
                .toRegex()
    }
}
