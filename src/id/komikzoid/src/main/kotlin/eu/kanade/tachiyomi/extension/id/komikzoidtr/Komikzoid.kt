package eu.kanade.tachiyomi.extension.id.komikzoidtr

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
import java.net.URI
import java.util.Locale

/**
 * Komikzoid (https://01.komikzoid.id): custom "Colorlib Anime" style
 * site, NOT MangaThemesia. The first build guessed MangaThemesia and
 * the phone showed "no titles parsed (selector .bsx)" on
 * /manga/?order=update (user screenshot 27 Dec 2026 night) because
 * this theme has no .bsx cards at all.
 *
 * Real structure (theme identified from the Keiyoushi catalog entry,
 * which registers this site under its colorlibanime theme; selectors
 * below are that theme's documented card/detail/reader markup):
 *  - List:   GET /manga?page=N&sort=<default|updated|published|view>
 *            &search=<query>; cards .product__item with a.img-link,
 *            h5 title, cover in .set-bg[data-setbg]; next page when
 *            .fa-angle-right is present.
 *  - Detail: .anime__details__content (h3 title, h3 + span author,
 *            p synopsis, .set-bg cover, li status), chapters
 *            .anime__details__episodes a, newest-chapter timestamp in
 *            a script as lastUpdated ... Date(<epoch ms>).
 *  - Reader: .container .read-img > img.
 *
 * Cloudflare challenges every route from the VM (curl, curl_cffi,
 * Camoucat and Alveria, direct and via the user's phone proxy, all
 * "Just a moment" 27 Dec 2026), so this is not VM-proven live; the
 * user's phone reaches the real pages (its error was the empty
 * .bsx parse, not a challenge), so the phone test decides.
 * versionId = 2 so the source ID differs from Keiyoushi's.
 * Own extension + site logo icon (favicon 16px upscale).
 */
class Komikzoid : HttpSource() {
    init { HostLock.verify() }

    override val name = "Komikzoid"
    override val baseUrl = "https://01.komikzoid.id"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    // ------------------------------------------------------------- HTTP

    private suspend fun fetchDocument(url: String): Document {
        val response = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry()
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        response.use {
            if (!it.isSuccessful) throw IOException("HTTP ${it.code} — $url")
            val html = it.body.string()
            if (html.isBlank()) throw IOException("Respons kosong / empty response — $url")
            if (html.contains("Just a moment", true) ||
                html.contains("cf-challenge", true) ||
                html.contains("Attention Required", true)
            ) {
                throw IOException(
                    "Cloudflare challenge — buka situs di browser dulu / " +
                        "open the site in a browser first: $url",
                )
            }
            return Jsoup.parse(html, url)
        }
    }

    // ------------------------------------------------------------- lists

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing(page, query = "", sort = "view", emptyIsError = true)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing(page, query = "", sort = "updated", emptyIsError = true)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        var sort = "view"
        var genre = ""
        var type = ""
        filters.forEach { filter ->
            when (filter) {
                is OrderFilter -> sort = filter.value
                is GenreFilter -> genre = filter.value
                is TypeFilter -> type = filter.value
                else -> Unit
            }
        }
        // Zero search results is legitimate, not an error.
        return listing(
            page, query.trim(), sort,
            emptyIsError = false, genre = genre, type = type,
        )
    }

    private suspend fun listing(
        page: Int,
        query: String,
        sort: String,
        emptyIsError: Boolean,
        genre: String = "",
        type: String = "",
    ): MangasPage {
        // Site filter params are categorie=<slug>&type=<type>
        // (live /manga form 31 Dec 2026); the old genre= param
        // was dead. One genre only: the backend 500s on
        // multi-genre, so this stays an honest single Select
        // exactly like the website.
        val url = "$baseUrl/manga".toHttpUrl().newBuilder()
            .addQueryParameter("page", page.toString())
            .addQueryParameter("sort", sort)
            .addQueryParameter("search", query)
            .apply {
                if (genre.isNotBlank()) {
                    addQueryParameter("categorie", genre)
                }
                if (type.isNotBlank()) addQueryParameter("type", type)
            }
            .build().toString()
        val doc = fetchDocument(url)
        val items = parseList(doc)
        if (items.isEmpty() && emptyIsError && page == 1) {
            throw IOException(
                "Tidak ada judul ditemukan / no titles parsed " +
                    "(selector .product__item) — $url",
            )
        }
        // EXT17-06: next-arrow only inside pagination, not anywhere on the page
        val hasNext = doc.selectFirst(
            ".pagination a.next, .pagination .fa-angle-right, a.next.page-numbers, " +
                ".pagination a[href*='page=${page + 1}']",
        ) != null
        return MangasPage(items, hasNext)
    }

    private fun parseList(doc: Document): List<SManga> {
        // Theme card first; the nested variant scopes to the content
        // column so sidebar "top" widgets do not leak into the list.
        var cards = doc.select(
            ".product__page__content > [style]:has(.col-6) .product__item",
        )
        if (cards.isEmpty()) cards = doc.select(".product__item")
        val items = cards.mapNotNull { card ->
            val link = card.selectFirst("a.img-link[href]")
                ?: card.selectFirst("a[href*=/manga/]")
                ?: return@mapNotNull null
            val href = link.absUrl("href").ifBlank { link.attr("href") }
            val title = card.selectFirst("h5")?.text()?.trim()
                ?.ifBlank { null }
                ?: link.attr("title").trim().ifBlank { null }
                ?: return@mapNotNull null
            if (href.isBlank()) return@mapNotNull null
            SManga.create().apply {
                url = pathOf(href)
                this.title = title
                thumbnail_url = coverOf(card)
            }
        }
        return items.distinctBy { it.url }
    }

    /** Cover lives in a .set-bg div's data-setbg, not an <img>. */
    private fun coverOf(element: Element): String? {
        val setBg = element.selectFirst(".set-bg")?.let {
            it.attr("abs:data-setbg").ifBlank { it.attr("data-setbg") }
        }?.substringBefore("?")?.trim()
        if (!setBg.isNullOrBlank()) return setBg
        return element.select("img").firstNotNullOfOrNull { img ->
            listOf(
                img.attr("abs:data-src"),
                img.attr("abs:data-lazy-src"),
                img.attr("abs:src"),
            ).firstOrNull { it.isNotBlank() && !it.startsWith("data:") }
        }
    }

    // ------------------------------------------------------------- detail

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val url = getMangaUrl(manga)
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        // One page carries both details and the chapter list.
        val doc = fetchDocument(url)
        val details = if (fetchDetails) parseDetails(doc, manga) else manga
        val chapterList = if (fetchChapters) parseChapters(doc, url) else chapters
        return SMangaUpdate(details, chapterList)
    }

    private fun parseDetails(doc: Document, manga: SManga): SManga {
        val element = doc.selectFirst(".anime__details__content")
            ?: throw IOException(
                "Detail tidak ditemukan / details not parsed " +
                    "(.anime__details__content) — ${doc.location()}",
            )
        val title = element.selectFirst("h3")?.text()?.trim()
        if (title.isNullOrBlank()) {
            throw IOException("Judul tidak ditemukan / title not parsed — ${doc.location()}")
        }
        // Info rows are <li><span>Label:</span> value</li> in this theme.
        val info = mutableMapOf<String, String>()
        element.select("li").forEach { row ->
            val label = row.selectFirst("span")?.text()?.trim()
                ?.trimEnd(':')?.lowercase(Locale.ROOT)
                ?: return@forEach
            val value = row.ownText().trim().trimStart(':').trim()
                .ifBlank { row.select("a").joinToString { it.text().trim() } }
            if (label.isNotBlank() && value.isNotBlank()) info.putIfAbsent(label, value)
        }
        fun infoOf(vararg labels: String): String? =
            labels.firstNotNullOfOrNull { info[it] }?.takeIf { it != "-" && it.isNotBlank() }

        val statusText = infoOf("status")
            ?: element.selectFirst("li:contains(status)")?.text()
                ?.substringAfter("status", "")?.trimStart(' ', ':')
        val genres = element.select("li:contains(Genre) a, .anime__details__widget a[href*=/genre/]")
            .map { it.text().trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .ifEmpty {
                infoOf("genre", "genres")?.split(",")
                    ?.map { it.trim() }?.filter { it.isNotBlank() }.orEmpty()
            }

        return SManga.create().apply {
            url = manga.url
            this.title = title
            thumbnail_url = coverOf(element) ?: manga.thumbnail_url
            author = element.selectFirst("h3 + span")?.text()?.trim()
                ?.ifBlank { null } ?: infoOf("author", "penulis", "pengarang")
            artist = infoOf("artist", "ilustrator", "illustrator")
            description = element.select("p").joinToString("\n\n") { it.text().trim() }
                .ifBlank { null }
            genre = genres
                .distinct().joinToString().ifBlank { null }
            status = when {
                statusText == null -> SManga.UNKNOWN
                statusText.contains("ongoing", true) ||
                    statusText.contains("berjalan", true) -> SManga.ONGOING
                statusText.contains("complete", true) ||
                    statusText.contains("tamat", true) ||
                    statusText.contains("selesai", true) -> SManga.COMPLETED
                statusText.contains("hiatus", true) -> SManga.ON_HIATUS
                statusText.contains("cancel", true) ||
                    statusText.contains("dropped", true) -> SManga.CANCELLED
                else -> SManga.UNKNOWN
            }
            initialized = true
        }
    }

    private fun parseChapters(doc: Document, mangaUrl: String): List<SChapter> {
        // Newest chapter's upload time is embedded as
        // lastUpdated ... Date(<epoch ms>) in an inline script.
        val latestTime = doc.select("script:containsData(lastUpdated)")
            .firstNotNullOfOrNull { script ->
                DATE_REGEX.find(script.data())?.groupValues?.get(1)?.toLongOrNull()
            } ?: 0L
        val chapters = doc.select(".anime__details__episodes a").mapNotNull { link ->
            val href = link.absUrl("href").ifBlank { link.attr("href") }
            val name = link.text().trim()
            if (href.isBlank() || name.isBlank()) return@mapNotNull null
            SChapter.create().apply {
                url = pathOf(href)
                this.name = name
                chapter_number = CHAPTER_NUMBER_REGEX.find(name)
                    ?.groupValues?.get(1)?.toFloatOrNull() ?: -1f
                date_upload = parseChapterDate(link.parent()?.text().orEmpty())
            }
        }.distinctBy { it.url }.sortedByDescending { it.chapter_number }
        if (chapters.isEmpty()) {
            throw IOException(
                "Tidak ada chapter ditemukan / no chapters parsed " +
                    "(.anime__details__episodes) — $mangaUrl",
            )
        }
        // EXT-9.6: dates parsed per row when present; embedded
        // timestamp only fills the newest when its row has none.
        // List is newest first in this theme; only the newest chapter
        // carries the embedded timestamp.
        if (latestTime > 0L && chapters.first().date_upload == 0L) {
            chapters.first().date_upload = latestTime
        }
        return chapters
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
        Regex("(\\d{1,2})[/-](\\d{1,2})[/-](\\d{4})").find(lower)?.let { m ->
            return runCatching {
                java.text.SimpleDateFormat("d/M/yyyy", Locale.US)
                    .parse("${m.groupValues[1]}/${m.groupValues[2]}/${m.groupValues[3]}")
                    ?.time ?: 0L
            }.getOrDefault(0L)
        }
        return 0L
    }

    // ------------------------------------------------------------- reader

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter)
        val doc = fetchDocument(url)
        var images = doc.select(".container .read-img > img")
            .mapNotNull { pageImageUrl(it) }
        if (images.isEmpty()) {
            images = doc.select(".read-img img, .read-content img")
                .mapNotNull { pageImageUrl(it) }
        }
        images = images.distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images (.read-img) — $url",
            )
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    private fun pageImageUrl(img: Element): String? =
        listOf(
            img.attr("abs:data-src"),
            img.attr("abs:data-lazy-src"),
            img.attr("abs:data-original"),
            img.attr("abs:src"),
        ).firstOrNull { it.isNotBlank() && !it.startsWith("data:") }

    // ------------------------------------------------------------- filters

    private class GenreFilter : Filter.Select<String>(
        "Genre (satu / single, sesuai situs)",
        arrayOf("Semua / All") + GENRES.map { it.first }.toTypedArray(),
    ) {
        val value: String
            get() = if (state == 0) "" else GENRES[state - 1].second
    }

    private class TypeFilter : Filter.Select<String>(
        "Tipe / Type",
        arrayOf("Semua / All", "Manga", "Manhwa", "Manhua"),
    ) {
        val value: String
            get() = when (state) {
                1 -> "manga"
                2 -> "manhwa"
                3 -> "manhua"
                else -> ""
            }
    }

    override fun getFilterList(): FilterList =
        FilterList(OrderFilter(), TypeFilter(), GenreFilter())

    private class OrderFilter :
        Filter.Select<String>(
            "Urutkan / Order By",
            arrayOf("Populer / Views", "Terbaru / Updated", "Baru / New", "A-Z"),
        ) {
        val value: String
            get() = when (state) {
                1 -> "updated"
                2 -> "published"
                3 -> "default"
                else -> "view"
            }
    }

    // ------------------------------------------------------------- helpers

    override fun getMangaUrl(manga: SManga): String =
        if (manga.url.startsWith("http")) manga.url else baseUrl + manga.url

    override fun getChapterUrl(chapter: SChapter): String =
        if (chapter.url.startsWith("http")) chapter.url else baseUrl + chapter.url

    private fun pathOf(href: String): String = runCatching {
        val uri = URI(href)
        buildString {
            append(uri.rawPath.ifBlank { "/" })
            uri.rawQuery?.let { append("?").append(it) }
        }
    }.getOrDefault(href.removePrefix(baseUrl))

    private companion object {
        // Genre select on /manga (live 31 Dec 2026 via
        // cfbypass+phone proxy, duplicate sci-fi/seinen
        // options on the site deduped): SekteKomik's 28
        // verbatim plus Gore and Magic.
        val GENRES = listOf(
            "Action" to "action", "Adventure" to "adventure",
            "Comedy" to "comedy", "Crime" to "crime", "Drama" to "drama",
            "Fantasy" to "fantasy", "Gender Bender" to "gender-bender",
            "Gore" to "gore", "Harem" to "harem",
            "Historical" to "historical", "Horror" to "horror",
            "Isekai" to "isekai", "Magic" to "magic",
            "Martial Arts" to "martial-arts", "Mecha" to "mecha",
            "Medical" to "medical", "Mystery" to "mystery",
            "Oneshot" to "oneshot", "Psychological" to "psychological",
            "Romance" to "romance", "School Life" to "school-life",
            "Sci-Fi" to "sci-fi", "Seinen" to "seinen",
            "Shounen" to "shounen", "Slice of Life" to "slice-of-life",
            "Sports" to "sports", "Superhero" to "superhero",
            "Supernatural" to "supernatural", "Thriller" to "thriller",
            "Tragedy" to "tragedy",
        )
        val DATE_REGEX = Regex("""Date\((\d+)\)""")
        val CHAPTER_NUMBER_REGEX = Regex(
            """(?:chapter|ch\.?|episode|ep\.?)\s*([\d]+(?:\.\d+)?)""",
            RegexOption.IGNORE_CASE,
        )
    }
}
