package eu.kanade.tachiyomi.multisrc.zmanga

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * ZManga (WordPress) theme, Indonesian sites.
 *
 * Proven live 27 Dec 2026 (maid.my.id, crotpedia.net, mangapoi.io ->
 * mangapoi.cloud, shirodoujin.com): listing cards .flexbox2-item
 * (advanced-search / genre / search), .flexbox4-item and .flexbox3-item
 * (home latest), detail .series-title/.series-synops/.series-genres/
 * .series-info/.series-thumb with chapters .flexch-infoz a, reader
 * images in .reader-area. Newer variant (Shiro Doujin): /series/{slug}/
 * detail with .series-description-content, .series-tags a,
 * .series-subline status and .series-chapters li a. Genre archives are
 * /genres/{slug}/ on classic sites and /genre/{slug}/ on the new variant;
 * advanced-search form fields title + genre[] + order=popular/latest are
 * used for popular/latest/search so one path covers both variants.
 * /manga-list/ exists only on some sites, so it is not relied on.
 */
abstract class ZMangaSource(
    override val name: String,
    override val baseUrl: String,
    override val lang: String = "id",
) : HttpSource() {
    init { HostLock.verify() }

    override val supportsLatest = true
    override val versionId = 2

    private suspend fun getDocument(url: String): Document {
        val request = Request.Builder().url(url).headers(headers).build()
        val body = client.newCall(request).awaitBody(url)
        return Jsoup.parse(body, url)
    }

    private suspend fun Call.awaitBody(url: String): String = suspendCancellableCoroutine { cont ->
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(IOException("$name: gagal memuat $url (${e.message})", e))
            }
            override fun onResponse(call: Call, response: Response) {
                response.use {
                    if (!it.isSuccessful) {
                        if (cont.isActive) cont.resumeWithException(
                            IOException("$name HTTP ${it.code} saat memuat $url"),
                        )
                    } else if (cont.isActive) {
                        cont.resume(it.body.string())
                    }
                }
            }
        })
        cont.invokeOnCancellation { cancel() }
    }

    private fun abs(path: String): String = baseUrl.trimEnd('/') + path

    private fun toPath(url: String): String {
        val parsed = runCatching { url.toHttpUrl() }.getOrNull() ?: return url
        return parsed.encodedPath + (parsed.encodedQuery?.let { "?$it" } ?: "")
    }

    private fun imageUrl(img: Element?): String? {
        if (img == null) return null
        // P14-709: srcset widest + placeholder/flag/icon filenames are
        // not covers.
        for (attr in listOf("data-srcset", "srcset")) {
            val v = img.attr(attr)
            if (v.isNotBlank()) {
                val best = v.split(',').mapNotNull { part ->
                    val bits = part.trim().split(Regex("\\s+"))
                    val u = bits.firstOrNull()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    u to (bits.getOrNull(1)?.removeSuffix("w")?.toDoubleOrNull() ?: 0.0)
                }.maxByOrNull { it.second }?.first
                if (best != null && !isPlaceholderImage(best)) {
                    return when {
                        best.startsWith("http") -> best
                        best.startsWith("//") -> "https:$best"
                        best.startsWith("/") -> abs(best)
                        else -> img.absUrl("src").substringBeforeLast('/', "") + "/" + best
                    }
                }
            }
        }
        for (attr in listOf("data-lazy-src", "data-src", "data-original", "src")) {
            val value = img.attr(attr)
            if (value.isNotBlank() && !value.startsWith("data:") &&
                !isPlaceholderImage(value)
            ) {
                return img.absUrl(attr).ifBlank { value }
            }
        }
        return null
    }

    private fun isPlaceholderImage(url: String): Boolean {
        val file = url.substringBefore('?').substringAfterLast('/').lowercase()
        return listOf("placeholder", "flag", "icon", "avatar", "logo", "blank", "no-image", "noimage")
            .any { it in file }
    }

    private fun coverUrl(card: Element): String? =
        card.select("img").firstNotNullOfOrNull { imageUrl(it) }

    // ---- Listing ---------------------------------------------------------

    private fun parseCards(doc: Document): List<SManga> {
        // ZM-1: largest candidate wins, not first non-empty (a small
        // rail must not beat the main grid).
        val candidates = mutableListOf<List<SManga>>()
        for (selector in listOf(".flexbox2-item", ".flexbox4-item", ".flexbox3-item", ".flexbox-item")) {
            val cards = doc.select(selector)
            if (cards.isEmpty()) continue
            val seen = mutableSetOf<String>()
            val mangas = cards.mapNotNull { card ->
                val link = card.selectFirst("a[href*=/manga/], a[href*=/series/]")
                    ?: card.selectFirst("a[href]") ?: return@mapNotNull null
                val title = card.selectFirst(".flexbox2-title .title")?.text()
                    ?: card.selectFirst(".title a")?.text()
                    ?: card.selectFirst(".flexbox-title")?.text()
                    ?: link.attr("title").takeIf { it.isNotBlank() }
                    ?: link.text()
                if (title.isBlank()) return@mapNotNull null
                val path = toPath(link.absUrl("href").ifBlank { link.attr("href") })
                if (!seen.add(path)) return@mapNotNull null
                SManga.create().apply {
                    url = path
                    this.title = title.trim().lines().firstOrNull()?.trim()
                        ?.replace(Regex("(?i)\\s+(chapter|bab)\\s*[0-9.]+$"), "")
                        ?.trim().orEmpty()
                    thumbnail_url = coverUrl(card)
                    genre = card.select(".genres a").joinToString { it.text() }
                        .takeIf { it.isNotBlank() }
                    initialized = false
                }
            }
            if (mangas.isNotEmpty()) candidates += mangas
        }
        return candidates.maxByOrNull { it.size } ?: emptyList()
    }

    private fun hasNextPage(doc: Document, page: Int): Boolean {
        if (doc.selectFirst(".pagination a.next, a.page-numbers.next") != null) return true
        return doc.select(".pagination a, a.page-numbers").any { a ->
            val text = a.text().trim()
            text.contains("Berikutnya", true) || text.equals("Next", true) ||
                (text.toIntOrNull() ?: 0) > page
        }
    }

    private suspend fun listing(url: String, page: Int): MangasPage {
        val doc = getDocument(url)
        val mangas = parseCards(doc)
        return MangasPage(mangas, mangas.isNotEmpty() && hasNextPage(doc, page))
    }

    private fun advancedSearchUrl(
        page: Int, order: String, query: String? = null, genreSlugs: List<String> = emptyList(),
        status: String = "", type: String = "",
    ): String {
        val path = if (page > 1) "/advanced-search/page/$page/" else "/advanced-search/"
        val builder = abs(path).toHttpUrl().newBuilder().addQueryParameter("order", order)
        if (!query.isNullOrBlank()) builder.addQueryParameter("title", query.trim())
        genreSlugs.forEach { builder.addQueryParameter("genre[]", it) }
        if (status.isNotBlank()) builder.addQueryParameter("status", status)
        if (type.isNotBlank()) builder.addQueryParameter("type", type)
        return builder.build().toString()
    }

    override suspend fun getPopularManga(page: Int): MangasPage {
        val result = runCatching { listing(advancedSearchUrl(page, "popular"), page) }.getOrNull()
        if (result != null && result.mangas.isNotEmpty()) return result
        // P11-202: an empty advanced-search page >1 is the end, not a
        // reason to fall back to homepage page N (wrong order/dupes).
        if (result != null && page > 1) return MangasPage(emptyList(), false)
        return listing(if (page > 1) abs("/page/$page/") else abs("/"), page)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val result = runCatching { listing(advancedSearchUrl(page, "latest"), page) }.getOrNull()
        if (result != null && result.mangas.isNotEmpty()) return result
        if (result != null && page > 1) return MangasPage(emptyList(), false)
        return listing(if (page > 1) abs("/page/$page/") else abs("/"), page)
    }

    private inner class SortFilter : Filter.Select<String>(
        "Sort", arrayOf("Terbaru", "Populer", "Update Terakhir", "Rating", "A-Z", "Z-A"),
    ) {
        val value: String
            get() = arrayOf("latest", "popular", "update", "rating", "title", "titlereverse")[state]
    }

    private inner class StatusFilter : Filter.Select<String>(
        "Status", arrayOf("Semua", "Ongoing", "Completed"),
    ) { val value: String get() = arrayOf("", "ongoing", "completed")[state] }

    private inner class TypeFilter : Filter.Select<String>(
        "Tipe", arrayOf("Semua", "Manga", "Manhwa", "Manhua", "Doujinshi", "One-shot", "Image-set"),
    ) {
        val value: String
            get() = arrayOf("", "Manga", "Manhwa", "Manhua", "Doujinshi", "One-shot", "Image-set")[state]
    }

    // Filter lengkap sesuai form advanced-search situs (29 Dec 2026).
    override fun getFilterList(): FilterList =
        FilterList(SortFilter(), StatusFilter(), TypeFilter(), GenreGroup())

    // Sites override with their own genre list (CrotPedia tags
    // do not match the generic list, user report 29 Dec 2026).
    protected open val genreList: List<Pair<String, String>>
        get() = GENRE_LIST

    // Genre checklist multi (31 Dec 2026): form web genre[]
    // checkbox, AND terbukti 4/4 situs zmanga.
    private inner class GenreCheck(name: String, val slug: String) :
        Filter.CheckBox(name)

    private inner class GenreGroup : Filter.Group<GenreCheck>(
        "Genre",
        genreList.map { GenreCheck(it.first, it.second) },
    ) {
        val slugs: List<String>
            get() = state.filter { it.state }.map { it.slug }
    }

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val genres = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.slugs.orEmpty()
        val genre = genres.singleOrNull()
        val sort = filters.filterIsInstance<SortFilter>().firstOrNull()?.value ?: "latest"
        val status = filters.filterIsInstance<StatusFilter>().firstOrNull()?.value.orEmpty()
        val type = filters.filterIsInstance<TypeFilter>().firstOrNull()?.value.orEmpty()
        val plain = status.isBlank() && type.isBlank() && sort == "latest"
        if (query.isBlank() && genre == null && plain) return getPopularManga(page)
        if (query.isBlank() && genre != null && plain) {
            // Classic archive /genres/{slug}/, new variant /genre/{slug}/.
            for (prefix in listOf("/genres/", "/genre/")) {
                val path = prefix + genre + if (page > 1) "/page/$page/" else "/"
                val result = runCatching { listing(abs(path), page) }.getOrNull()
                if (result != null && result.mangas.isNotEmpty()) return result
            }
            return MangasPage(emptyList(), false) // P11-202: end of archive is not an error
        }
        val result = runCatching {
            listing(advancedSearchUrl(page, sort, query, genres, status, type), page)
        }.getOrNull()
        if (result != null && (result.mangas.isNotEmpty() || genres.isNotEmpty())) return result
        val searchPath = if (page > 1) "/page/$page/" else "/"
        val url = abs(searchPath).toHttpUrl().newBuilder()
            .addQueryParameter("s", query.trim()).build().toString()
        return listing(url, page)
    }

    // ---- Detail + chapters ---------------------------------------------

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = getDocument(getMangaUrl(manga))
        val updated = if (fetchDetails) parseDetails(manga, doc) else manga
        // 0 chapters keeps details instead of failing the update.
        val chapterList = if (fetchChapters) parseChapters(doc) else chapters
        return SMangaUpdate(updated, chapterList)
    }

    private fun parseDetails(manga: SManga, doc: Document): SManga {
        val info = mutableMapOf<String, String>()
        for (li in doc.select(".series-info li")) {
            val key = li.selectFirst("b")?.text()?.trim().orEmpty()
            if (key.isNotEmpty()) info[key] = li.selectFirst("span")?.text()?.trim().orEmpty()
        }
        val statusText = listOfNotNull(
            doc.selectFirst(".series-infoz")?.text(),
            doc.selectFirst(".series-subline")?.text(),
            info["Status"],
        ).joinToString(" ")
        val author = info["Author"]?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst(".series-creators")?.text()
                ?.removePrefix("Author")?.trim()?.takeIf { it.isNotBlank() }
        val genres = doc.select(".series-genres a").map { it.text() }
            .ifEmpty { doc.select(".series-tags a").map { it.text() } }
        return SManga.create().apply {
            url = manga.url
            title = doc.selectFirst(".series-title")?.text()?.takeIf { it.isNotBlank() }
                ?: manga.title
            thumbnail_url = imageUrl(doc.selectFirst(".series-thumb img, .series-cover-card img, .series-cover img"))
                ?: manga.thumbnail_url
            description = doc.selectFirst(".series-synops")?.text()?.takeIf { it.isNotBlank() }
                ?: doc.selectFirst(".series-description-content")?.text()?.takeIf { it.isNotBlank() }
                ?: doc.selectFirst("meta[property=og:description]")?.attr("content")
            this.author = author
            genre = genres.distinct().joinToString().takeIf { it.isNotBlank() }
            status = when {
                statusText.contains("Belum Tamat", true) ||
                    statusText.contains("Pending", true) -> SManga.ONGOING
                statusText.contains("Ongoing", true) -> SManga.ONGOING
                statusText.contains("Completed", true) || statusText.contains("Tamat", true) -> SManga.COMPLETED
                statusText.contains("Hiatus", true) -> SManga.ON_HIATUS
                statusText.contains("Dropped", true) -> SManga.CANCELLED
                else -> SManga.UNKNOWN
            }
            initialized = true
        }
    }

    private fun parseChapters(doc: Document): List<SChapter> {
        // ZM-1/DD-1: merge both layouts and dedupe by URL instead of
        // first-non-empty (mobile+desktop lists duplicated chapters).
        val classic = doc.select(".flexch-infoz a[href]").map { a ->
            val date = a.selectFirst(".date")?.text()?.trim().orEmpty()
            chapter(a, a.text().replace(date, "").trim(), date)
        }
        val series = doc.select(".series-chapters li a[href]").map { a ->
            val date = a.selectFirst(".series-chapter-date")?.text()?.trim().orEmpty()
            val name = a.selectFirst("strong")?.text()?.trim()
                ?: a.text().replace(date, "").trim()
            chapter(a, name, date)
        }
        val chapters = (classic + series).distinctBy {
            it.url.substringBefore('?').trimEnd('/').lowercase()
        }
        // Chapter urut benar: terbaru dulu, tidak kebalik/acak.
        return if (chapters.count { it.chapter_number >= 0 } * 2 >= chapters.size) {
            chapters.sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
    }

    private fun chapter(link: Element, name: String, date: String): SChapter =
        SChapter.create().apply {
            url = toPath(link.absUrl("href").ifBlank { link.attr("href") })
            this.name = name.ifBlank { link.attr("title") }.ifBlank { "Chapter" }
            chapter_number = Regex("""(?i)(?:chapter|ch\.?|episode|bab)\s*([0-9]+(?:\.[0-9]+)?)""")
                .find(this.name)?.groupValues?.get(1)?.toFloatOrNull() ?: -1f
            date_upload = parseDate(date)
        }

    private fun parseDate(text: String): Long {
        if (text.isBlank()) return 0L
        val lower = text.lowercase()
        val now = System.currentTimeMillis()
        if ("baru saja" in lower || "just now" in lower) return now - now % 86_400_000L
        Regex("(\\d+)\\s*(detik|menit|jam|hari|minggu|bulan|tahun|seconds?|minutes?|hours?|days?|weeks?|months?|years?)")
            .find(lower)?.let { m ->
                val amount = m.groupValues[1].toLongOrNull() ?: return@let
                val unit = when (m.groupValues[2]) {
                    "detik", "second", "seconds" -> 1_000L
                    "menit", "minute", "minutes" -> 60_000L
                    "jam", "hour", "hours" -> 3_600_000L
                    "hari", "day", "days" -> 86_400_000L
                    "minggu", "week", "weeks" -> 7 * 86_400_000L
                    "bulan", "month", "months" -> 30 * 86_400_000L
                    else -> 365 * 86_400_000L
                }
                val t = now - amount * unit
                return if (unit >= 86_400_000L) t - t % 86_400_000L else t - t % 3_600_000L
            }
        var normalized = text
        for ((id, en) in ID_MONTHS) {
            normalized = normalized.replace(id, en, ignoreCase = true)
        }
        for (pattern in listOf("MMMM d, yyyy", "d MMMM yyyy", "MMM d, yyyy", "yyyy-MM-dd")) {
            runCatching {
                SimpleDateFormat(pattern, Locale.US).parse(normalized.trim())?.time
            }.getOrNull()?.let { return it }
        }
        return 0L
    }

    // ---- Pages -----------------------------------------------------------

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter)
        val doc = getDocument(url)
        val selectors = listOf(
            ".reader-area img", ".entry-content img", "article img",
            "main p img", ".content p img",
        )
        // P14-706: largest selector candidate wins.
        val best = selectors.map { selector ->
            doc.select(selector)
                .filter { it.parent()?.tagName() != "noscript" }
                .mapNotNull { imageUrl(it) }
                .filter {
                    !it.startsWith("data:") && "gravatar" !in it && "histats" !in it &&
                        "logo" !in it.substringBefore('?').substringAfterLast('/').lowercase() &&
                        "/ads/" !in it
                }
                .let { list -> list.filterIndexed { i, u -> i == 0 || list[i - 1] != u } }
        }.filter { it.isNotEmpty() }.maxByOrNull { it.size }
        if (best != null) {
            return best.mapIndexed { i, imageUrl -> Page(i, url, imageUrl) }
        }
        throw IOException("$name: tidak ada gambar halaman di $url")
    }

    override fun getMangaUrl(manga: SManga): String =
        if (manga.url.startsWith("http")) manga.url else abs(manga.url)

    override fun getChapterUrl(chapter: SChapter): String =
        if (chapter.url.startsWith("http")) chapter.url else abs(chapter.url)

    private companion object {
        // Display name to archive/advanced-search slug (proven on maid.my.id
        // genre list + advanced-search form, 27 Dec 2026).
        val GENRE_LIST = listOf(
            "Action" to "action", "Adventure" to "adventure", "Comedy" to "comedy",
            "Demons" to "demons", "Drama" to "drama", "Ecchi" to "ecchi",
            "Fantasy" to "fantasy", "Game" to "game", "Gender Bender" to "gender-bender",
            "Harem" to "harem", "Historical" to "historical", "Horror" to "horror",
            "Isekai" to "isekai", "Josei" to "josei", "Magic" to "magic",
            "Martial Arts" to "martial-arts", "Mature" to "mature", "Mecha" to "mecha",
            "Military" to "military", "Music" to "music", "Mystery" to "mystery",
            "One Shot" to "one-shot", "Psychological" to "psychological",
            "Romance" to "romance", "School" to "school", "School Life" to "school-life",
            "Sci-Fi" to "sci-fi", "Seinen" to "seinen", "Shoujo" to "shoujo",
            "Shoujo Ai" to "shoujo-ai", "Shounen" to "shounen", "Shounen Ai" to "shounen-ai",
            "Slice of Life" to "slice-of-life", "Sports" to "sports",
            "Super Power" to "super-power", "Supernatural" to "supernatural",
            "Thriller" to "thriller", "Tragedy" to "tragedy", "Vampire" to "vampire",
            "Yuri" to "yuri", "Adult" to "adult", "Doujinshi" to "doujinshi",
            "Hentai" to "hentai", "Smut" to "smut",
        )
        val ID_MONTHS = listOf(
            "Januari" to "January", "Februari" to "February", "Maret" to "March",
            "April" to "April", "Mei" to "May", "Juni" to "June", "Juli" to "July",
            "Agustus" to "August", "September" to "September", "Oktober" to "October",
            "November" to "November", "Desember" to "December",
        )
    }
}
