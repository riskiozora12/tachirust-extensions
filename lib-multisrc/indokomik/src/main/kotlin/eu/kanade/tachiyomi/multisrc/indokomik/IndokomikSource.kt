package eu.kanade.tachiyomi.multisrc.indokomik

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
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.util.Locale

/**
 * Indokomik (indokomik.com) dedicated parser, split from the shared
 * ArsipBab engine 29 Dec 2026 (user screenshot: Terbaru empty).
 * The site changed its listing markup: covers now have empty alt
 * text and sit in their own anchor (a.row__pic) apart from the
 * title anchor (a.row__t) on the homepage, while /populer uses
 * a.card with the title in span.card__t. The shared engine required
 * cover+title in one anchor, so every card was dropped.
 *
 * Verified live 29 Dec 2026 via impit_tls through the phone proxy
 * (VM egress times out): Terbaru homepage 12 .row cards,
 * /?page=2 another 12, Populer 30 a.card cards (single page,
 * ?page=2 repeats page 1), detail root slug with data-start
 * chapter offsets + JSON-LD numberOfPages, reader pages are
 * sequential /img/img{id}_{page}.webp (last page verified 200).
 * Search /search?query= is behind the site's JS browser check
 * (HTTP 429 "Checking your browser"); it is never automated --
 * the error tells the user to open the site in WebView first.
 * versionId = 2, own icon.
 */
abstract class IndokomikSource(
    override val name: String,
    baseUrl: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val baseUrl: String = baseUrl.trimEnd('/')
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")


    // Genre arsip /genre/{slug}; daftar gabungan kode
    // lama 81 + indeks web 82 = 98 slug (31 Dec 2026).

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
            get() = state.mapIndexedNotNull { index, check ->
                if (check.state) pairs[index].second else null
            }
    }


    private class GenreGroup : CheckGroup(
        "Genre (gabungan)",
        listOf(
            "Action" to "action", "Adult" to "adult", "Ahegao" to "ahegao",
            "Anal" to "anal", "Apron" to "apron", "Bathroom" to "bathroom",
            "Big" to "big", "Big Aas" to "big-aas", "Big Areolae" to "big-areolae",
            "Big Ass" to "big-ass", "Big Breast" to "big-breast", "Big Breasts" to "big-breasts",
            "Big Dick" to "big-dick", "Big Penis" to "big-penis", "Blackmail" to "blackmail",
            "Blindfold" to "blindfold", "Blow Job" to "blow-job", "Blowjob" to "blowjob",
            "Booty" to "booty", "Bukkake" to "bukkake", "Busty" to "busty",
            "Cheating" to "cheating", "Chubby" to "chubby", "Collar" to "collar",
            "Comedy" to "comedy", "Condom" to "condom", "Creampie" to "creampie",
            "Cunnilingus" to "cunnilingus", "Dilf" to "dilf", "Double Penetration" to "double-penetration",
            "Drama" to "drama", "Ecchi" to "ecchi", "Family" to "family",
            "Femdom" to "femdom", "Fingering" to "fingering", "Full Color" to "full-color",
            "Full Colour" to "full-colour", "Group" to "group", "Gyaru" to "gyaru",
            "Hairy" to "hairy", "Hamdjob" to "hamdjob", "Handjob" to "handjob",
            "Harem" to "harem", "Hentai" to "hentai", "House Wife" to "house-wife",
            "Housewife" to "housewife", "Huge Boobs" to "huge-boobs", "Huge Breasts" to "huge-breasts",
            "Impregnation" to "impregnation", "Incest" to "incest", "Inseki" to "inseki",
            "L Oli" to "l-oli", "Lingerie" to "lingerie", "Loli" to "loli",
            "Lolicon" to "lolicon", "Madloki" to "madloki", "Manga" to "manga",
            "Manhwa" to "manhwa", "Mantap" to "mantap", "Manwha" to "manwha",
            "Mature" to "mature", "Milf" to "milf", "Milftoon" to "milftoon",
            "Mind Control" to "mind-control", "Mother" to "mother", "Multi Work Series" to "multi-work-series",
            "Nakadashi" to "nakadashi", "Netorare" to "netorare", "Netori" to "netori",
            "Paizuri" to "paizuri", "Parody" to "parody", "Pregnan" to "pregnan",
            "Pregnant" to "pregnant", "Rape" to "rape", "Romance" to "romance",
            "School Girl" to "school-girl", "School Life" to "school-life", "School Uniform" to "school-uniform",
            "Seinen" to "seinen", "Shota" to "shota", "Shotacon" to "shotacon",
            "Sister" to "sister", "Sleeping" to "sleeping", "Small Breasts" to "small-breasts",
            "Smallbreast" to "smallbreast", "Smut" to "smut", "Sole Female" to "sole-female",
            "Sole Male" to "sole-male", "Sports" to "sports", "Stocking" to "stocking",
            "Story Arc" to "story-arc", "Threesome" to "threesome", "Ugly Bastard" to "ugly-bastard",
            "Uncensored" to "uncensored", "Vanilla" to "vanilla", "Virgin" to "virgin",
            "Webtoon" to "webtoon", "X Ray" to "x-ray",
        ),
    )

    private class SortFilter : eu.kanade.tachiyomi.source.model.Filter.Select<String>(
        "Sort", arrayOf("Populer", "Terbaru"),
    )

    private class StatusFilter : eu.kanade.tachiyomi.source.model.Filter.Select<String>(
        "Status", arrayOf("Semua", "Ongoing", "Completed"),
    ) { val value: String get() = arrayOf("", "ongoing", "completed")[state] }

    private class TypeFilter : eu.kanade.tachiyomi.source.model.Filter.Select<String>(
        "Tipe", arrayOf("Semua", "Comic", "Manga", "Manhwa", "Manhua"),
    ) { val value: String get() = arrayOf("", "comic", "manga", "manhwa", "manhua")[state] }

    // Filter lengkap + genre situs asli 29 Dec 2026.
    override fun getFilterList(): FilterList = FilterList(
        eu.kanade.tachiyomi.source.model.Filter.Header(
            "Genre tercentang digabung (OR); Sort/Status/" +
                "Tipe hanya tanpa genre",
        ),
        SortFilter(), StatusFilter(), TypeFilter(), GenreGroup(),
    )


    override suspend fun getPopularManga(page: Int): MangasPage =
        // /populer is a single 30-card page; ?page=2 repeats it.
        if (page == 1) listing("$baseUrl/populer", page = page) else MangasPage(emptyList(), false)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing(if (page == 1) "$baseUrl/" else "$baseUrl/?page=$page", page = page, latest = true)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        // Checklist 31 Dec 2026: arsip genre satu saja,
        // multi = gabungan/OR arsip tiap genre (maks 12).
        val genres = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.values.orEmpty()
        if (genres.isNotEmpty()) {
            if (genres.size > 12) {
                throw IOException("Maksimal 12 genre sekaligus")
            }
            val mangas = mutableListOf<SManga>()
            var hasNext = false
            for (genre in genres) {
                val url = if (page == 1) "$baseUrl/genre/$genre"
                else "$baseUrl/genre/$genre/page/$page"
                val result = listing(url, page = page, emptyIsError = false)
                mangas += result.mangas
                if (result.hasNextPage) hasNext = true
            }
            var deduped = mangas.distinctBy { it.url }
            if (query.isNotBlank()) {
                val tokens = query.lowercase(Locale.ROOT)
                    .split(Regex("\\s+"))
                deduped = deduped.filter { m ->
                    tokens.all { it in m.title.lowercase(Locale.ROOT) }
                }
            }
            return MangasPage(deduped, deduped.isNotEmpty() && hasNext)
        }
        if (query.isBlank()) {
            val status = filters.filterIsInstance<StatusFilter>().firstOrNull()?.value.orEmpty()
            val type = filters.filterIsInstance<TypeFilter>().firstOrNull()?.value.orEmpty()
            val sort = filters.filterIsInstance<SortFilter>().firstOrNull()?.state ?: 0
            return when {
                status.isNotBlank() -> listing(
                    if (page == 1) "$baseUrl/status/$status" else "$baseUrl/status/$status/page/$page",
                    page = page, emptyIsError = false,
                )
                type.isNotBlank() -> listing(
                    if (page == 1) "$baseUrl/type/$type" else "$baseUrl/type/$type/page/$page",
                    page = page, emptyIsError = false,
                )
                sort == 1 -> getLatestUpdates(page)
                else -> getPopularManga(page)
            }
        }
        val url = "$baseUrl/search".toHttpUrl().newBuilder()
            .addQueryParameter("query", query.trim())
            .apply { if (page > 1) addQueryParameter("page", page.toString()) }
            .build().toString()
        return listing(url, page = page, emptyIsError = false)
    }

    private suspend fun listing(
        url: String,
        page: Int = 1,
        emptyIsError: Boolean = true,
        latest: Boolean = false,
    ): MangasPage {
        val doc = fetchDoc(url)
        val mangas = parseCards(doc)
        if (mangas.isEmpty() && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $url")
        }
        // Homepage latest is 12 rows per page with no pager links
        // in the HTML; a full page means there is a next one.
        val hasNext = mangas.isNotEmpty() && (
            (latest && mangas.size >= LATEST_PAGE_SIZE) ||
                doc.select("a[href]").any {
                    // P7-104: only a page link beyond this page counts;
                    // a link to page=1 on the last page looped forever.
                    val linked = Regex("[?&]page=(\\d+)")
                        .find(it.attr("href"))?.groupValues?.get(1)?.toIntOrNull()
                    (linked != null && linked > page) ||
                        it.text().contains("berikutnya", true)
                }
            )
        return MangasPage(mangas, hasNext)
    }

    private fun parseCards(doc: Document): List<SManga> {
        val byPath = linkedMapOf<String, SManga>()

        fun add(path: String, title: String?, cover: String?) {
            if (!DETAIL_REGEX.matches(path)) return
            if (path.substring(1) in RESERVED) return
            val cleanTitle = title?.trim()?.ifBlank { null } ?: return
            if (cover.isNullOrBlank() || "/img/" !in cover) return
            byPath.putIfAbsent(
                path,
                SManga.create().apply {
                    this.url = path
                    this.title = cleanTitle
                        .replace(Regex("""\s+\d+\s*bab$""", RegexOption.IGNORE_CASE), "")
                    thumbnail_url = cover
                },
            )
        }

        // Homepage rows: cover and title are separate anchors.
        doc.select(".row").forEach { row ->
            val titleAnchor = row.selectFirst("a.row__t") ?: return@forEach
            val href = titleAnchor.absUrl("href").ifBlank { titleAnchor.attr("href") }
            val img = row.selectFirst("a.row__pic img") ?: row.selectFirst("img")
            add(
                pathOf(href),
                titleAnchor.text(),
                abs(img?.attr("data-src")?.ifBlank { img.attr("src") } ?: img?.attr("src")),
            )
        }

        // /populer (and taxonomy/search grids): one a.card anchor,
        // title in span.card__t, cover img with empty alt.
        doc.select("a.card").forEach { card ->
            val href = card.absUrl("href").ifBlank { card.attr("href") }
            val img = card.selectFirst("img")
            add(
                pathOf(href),
                card.selectFirst(".card__t")?.text(),
                abs(img?.attr("data-src")?.ifBlank { img.attr("src") } ?: img?.attr("src")),
            )
        }

        // Fallback for any other layout: pair a cover anchor with a
        // title anchor pointing at the same detail slug.
        if (byPath.isEmpty()) {
            val covers = mutableMapOf<String, String>()
            val titles = mutableMapOf<String, String>()
            doc.select("a[href]").forEach { a ->
                val href = a.absUrl("href").ifBlank { a.attr("href") }
                val path = pathOf(href)
                if (!DETAIL_REGEX.matches(path)) return@forEach
                val img = a.selectFirst("img")
                if (img != null) {
                    val cover = abs(img.attr("data-src").ifBlank { img.attr("src") })
                    if (!cover.isNullOrBlank() && "/img/" in cover) {
                        covers.putIfAbsent(path, cover)
                    }
                    img.attr("alt").trim().ifBlank { null }?.let {
                        titles.putIfAbsent(path, it)
                    }
                } else {
                    val text = a.text().trim()
                    if (text.length > 2 && !text.contains("bab", true)) {
                        titles.putIfAbsent(path, text)
                    }
                }
            }
            covers.forEach { (path, cover) -> add(path, titles[path], cover) }
        }

        return byPath.values.toList()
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
            SManga.create().apply {
                url = manga.url
                title = doc.selectFirst("h1")?.text()?.trim()?.ifBlank { null } ?: manga.title
                thumbnail_url = abs(doc.selectFirst("meta[property=og:image]")?.attr("content"))
                    ?: manga.thumbnail_url
                author = doc.select("a[href*=/author/]").firstOrNull()?.text()?.trim()
                    ?.ifBlank { null }
                description = doc.selectFirst("meta[name=description]")?.attr("content")
                    ?.trim()?.ifBlank { null }
                // P11-213: genre links outside nav/header/footer only,
                // and never the menu labels themselves.
                genre = doc.select("a[href*=/genre/]")
                    .filter { it.closest("nav, header, footer") == null }
                    .map { it.text().trim() }
                    .filter {
                        it.isNotBlank() && it.length < 40 &&
                            it.lowercase(Locale.ROOT) !in
                            setOf("genre", "semua genre", "semua", "all genres")
                    }.distinct()
                    .joinToString().ifBlank { null }
                // Status only from a status-labelled fragment, never
                // the whole body (recommendations mention tamat etc).
                val body = doc.body()?.text()?.lowercase(Locale.ROOT).orEmpty()
                val statusText = Regex(
                    "status\\s*[:\\-]?\\s*(ongoing|completed|tamat|hiatus|berjalan|belum tamat)",
                ).find(body)?.groupValues?.get(1).orEmpty()
                status = when {
                    "belum tamat" in statusText -> SManga.ONGOING
                    "completed" in statusText || "tamat" in statusText -> SManga.COMPLETED
                    "ongoing" in statusText || "berjalan" in statusText -> SManga.ONGOING
                    "hiatus" in statusText -> SManga.ON_HIATUS
                    else -> SManga.UNKNOWN
                }
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) parseChapters(doc, manga) else chapters
        return SMangaUpdate(details, chapterList)
    }

    private fun parseChapters(doc: Document, manga: SManga): List<SChapter> {
        // data-start = index of the chapter's first page in the
        // sequential /img/img{id}_{page}.webp run.
        val starts = doc.select("[data-start]").mapNotNull { el ->
            val start = el.attr("data-start").toIntOrNull() ?: return@mapNotNull null
            val label = el.text().trim()
            // P11-208: labels without chapter/bab still carry a number.
            val number = NUMBER_REGEX.find(label)?.groupValues?.get(1)?.toFloatOrNull()
                ?: Regex("(\\d+(?:\\.\\d+)?)").find(label)?.groupValues?.get(1)
                    ?.toFloatOrNull()
                ?: return@mapNotNull null
            Triple(start, number, label)
        }.groupBy { it.first }.values
            .map { group -> group.maxByOrNull { it.second }!! }
            .sortedBy { it.first }
        if (starts.isEmpty()) return emptyList()
        val total = totalPages(doc)
        return starts.mapIndexed { index, (start, number, label) ->
            val end = starts.getOrNull(index + 1)?.first ?: total
            SChapter.create().apply {
                // start/end ride in the URL so the reader needs no
                // second detail fetch to slice its pages.
                url = "${manga.url}#bab-$start-$end"
                name = Regex("""Chapter\s*[\d.]+""", RegexOption.IGNORE_CASE)
                    .find(label)?.value ?: "Chapter ${formatNumber(number)}"
                chapter_number = number
                date_upload = parseChapterDate(label)
            }
        }.sortedByDescending { it.chapter_number }
    }

    private fun totalPages(doc: Document): Int {
        TOTAL_REGEX.find(doc.html())?.groupValues?.get(1)?.toIntOrNull()
            ?.takeIf { it > 0 }?.let { return it }
        // P11-208 fallback: highest sequential page index in the HTML.
        val indices = Regex("/img/img\\d+_(\\d+)\\.(?:webp|jpe?g|png)")
            .findAll(doc.html()).mapNotNull { it.groupValues[1].toIntOrNull() }
            .toList()
        return if (indices.isEmpty()) 0 else indices.max() + 1
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val slug = chapter.url.substringBefore('#')
        val range = RANGE_REGEX.find(chapter.url)
        val doc = fetchDoc(baseUrl + slug)
        val cover = abs(doc.selectFirst("meta[property=og:image]")?.attr("content"))
            ?: doc.select("img[src*=/img/]").firstOrNull()?.absUrl("src")
            ?: throw IOException("Cover tidak ditemukan / no cover — $slug")
        val match = IMG_REGEX.find(cover)
            ?: throw IOException("Pola gambar tidak dikenal / unknown image pattern — $cover")
        val prefix = match.groupValues[1]
        val ext = match.groupValues[2]
        val total = totalPages(doc)
        val start = range?.groupValues?.get(1)?.toIntOrNull() ?: 0
        var end = range?.groupValues?.get(2)?.toIntOrNull() ?: total
        if (end <= start) end = total
        if (end <= start) throw IOException("Tidak ada halaman / no pages — ${chapter.url}")
        return (start until end).mapIndexed { index, page ->
            Page(index, getChapterUrl(chapter), "$prefix$page.$ext")
        }
    }


    // P14-711: chapter date from the entry text when present
    // ("12 Desember 2026" / "2026-12-12" / relative), else 0.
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
            "januari" to 0, "january" to 0, "februari" to 1, "february" to 1,
            "maret" to 2, "march" to 2, "april" to 3, "mei" to 4, "may" to 4,
            "juni" to 5, "june" to 5, "juli" to 6, "july" to 6,
            "agustus" to 7, "august" to 7, "september" to 8, "oktober" to 9,
            "october" to 9, "november" to 10, "desember" to 11, "december" to 11,
        )
        Regex("(\\d{1,2})\\s+([a-z]+)\\s+(\\d{4})").find(lower)?.let { m ->
            val month = months[m.groupValues[2]] ?: return@let
            return calendarTime(m.groupValues[3].toInt(), month, m.groupValues[1].toInt())
        }
        Regex("(\\d{4})-(\\d{1,2})-(\\d{1,2})").find(lower)?.let { m ->
            return calendarTime(
                m.groupValues[1].toInt(),
                m.groupValues[2].toInt() - 1,
                m.groupValues[3].toInt(),
            )
        }
        return 0L
    }

    private fun calendarTime(year: Int, monthZeroBased: Int, day: Int): Long {
        if (monthZeroBased !in 0..11 || day !in 1..31) return 0L
        val cal = java.util.Calendar.getInstance().apply {
            isLenient = false
            clear()
            set(year, monthZeroBased, day)
        }
        return runCatching { cal.timeInMillis }.getOrDefault(0L)
    }

    private fun formatNumber(number: Float): String =
        if (number % 1f == 0f) number.toInt().toString() else number.toString()

    private suspend fun fetchDoc(url: String): Document {
        val body = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
        } catch (e: Exception) {
            val message = e.message.orEmpty()
            if ("429" in message || "403" in message) {
                throw IOException(
                    "Situs minta verifikasi browser / browser check — " +
                        "buka situs di WebView dulu, lalu coba lagi / " +
                        "open the site in WebView first, then retry: $url",
                    e,
                )
            }
            throw IOException("HTTP gagal / request failed: $message — $url", e)
        }
        if (body.isBlank()) throw IOException("Respons kosong / empty response — $url")
        if (body.contains("Just a moment", true) || body.contains("cf-challenge", true) ||
            body.contains("Checking your browser", true)
        ) {
            throw IOException(
                "Situs minta verifikasi browser / browser check — " +
                    "buka situs di WebView dulu, lalu coba lagi / " +
                    "open the site in WebView first, then retry: $url",
            )
        }
        return Jsoup.parse(body, url)
    }

    private fun abs(url: String?): String? = when {
        url.isNullOrBlank() -> null
        url.startsWith("http") -> url
        url.startsWith("//") -> "https:$url"
        url.startsWith("/") -> baseUrl + url
        else -> "$baseUrl/$url"
    }

    private fun pathOf(href: String): String =
        href.removePrefix(baseUrl).substringBefore('#').substringBefore('?')
            .let { if (it.startsWith("/")) it else "/$it" }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private companion object {
        const val LATEST_PAGE_SIZE = 12
        val RESERVED = setOf(
            "populer", "genre", "type", "status", "author", "search",
            "terms", "privacy", "dmca", "contact",
        )
        val DETAIL_REGEX = Regex("""/[a-z0-9][a-z0-9-]{2,}""")
        val NUMBER_REGEX = Regex("""(?:chapter|bab)\s*([\d]+(?:\.[\d]+)?)""", RegexOption.IGNORE_CASE)
        val TOTAL_REGEX = Regex(""""numberOfPages"\s*:\s*"?(\d+)""")
        val RANGE_REGEX = Regex("""#bab-(\d+)-(\d+)""")
        val IMG_REGEX = Regex("""^(.*/img/img\d+_)\d+\.(webp|jpe?g|png)$""")
    }
}
