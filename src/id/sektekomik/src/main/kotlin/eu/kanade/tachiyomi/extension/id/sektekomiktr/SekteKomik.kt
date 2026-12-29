package eu.kanade.tachiyomi.extension.id.sektekomiktr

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
 * Sekte Komik (01.sektekomik.id): Colorlib-Anime theme, same family
 * as Komikzoid. The first build guessed a sektedoujin-style JSON API
 * plus generic /manga anchor cards; the phone showed "Tidak ada
 * hasil" on Populer/Terbaru/Jelajahi (user screenshots 28 Dec 2026)
 * because card titles live in the h5 link text (not title attr / img
 * alt / a heading inside the link) and covers live in
 * .set-bg[data-setbg] with no <img> at all, so every card was
 * discarded.
 *
 * Real structure, verified live 28 Dec 2026 via cfbypass_cloudflare
 * (impit/Scrapling/Alveria all hit "Just a moment" from the VM, also
 * via the phone proxy; the phone itself reaches the real pages):
 *  - List: GET /manga?page=N&sort=<view|updated|published|default>
 *    &search=<q>&categorie=<genre>&type=<manga|manhwa|manhua>.
 *    Grid cards are .product__page__content .col-6 .product__item
 *    (24/page); the "Most Viewed Today" swiper and the sidebar use
 *    the same card class outside .col-6 and must not leak in.
 *    sort=view -> Martial Peak first, sort=updated -> latest grid,
 *    search=magic emperor -> exactly 1 card, categorie+type filter
 *    proven, pagination ?page=2..198.
 *  - Detail: .anime__details__content (h3 title, .set-bg cover,
 *    p synopsis, widget li Type/Status/Categorie), chapters
 *    .anime__details__episodes a.chapter-item -> /manga/{slug}/ch/{n}
 *    (Magic Emperor: 972 chapters), newest timestamp in a script as
 *    new Date(<epoch ms>) for .lastUpdated.
 *  - Reader: .read-img img, page images on cdn.sektekomik.id/proxy/
 *    (65 pages for Magic Emperor ch.1); ad/logo imgs excluded.
 * Own extension + site favicon icon. versionId = 2.
 */
class SekteKomik : HttpSource() {
    init { HostLock.verify() }

    override val name = "Sekte Komik"
    override val baseUrl = "https://01.sektekomik.id"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set(
            "User-Agent",
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
        )
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")
        .set("sec-ch-ua", "\"Google Chrome\";v=\"131\", \"Chromium\";v=\"131\", \"Not_A Brand\";v=\"24\"")
        .set("sec-ch-ua-mobile", "?1")
        .set("sec-ch-ua-platform", "\"Android\"")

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
                    "Cloudflare challenge — buka situs di WebView dulu / " +
                        "open the site in WebView first: $url",
                )
            }
            return Jsoup.parse(html, url)
        }
    }

    // ------------------------------------------------------------- lists

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing(page, query = "", sort = "view", genre = "", type = "", emptyIsError = true)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing(page, query = "", sort = "updated", genre = "", type = "", emptyIsError = true)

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
        return listing(page, query.trim(), sort, genre, type, emptyIsError = false)
    }

    private suspend fun listing(
        page: Int,
        query: String,
        sort: String,
        genre: String,
        type: String,
        emptyIsError: Boolean,
    ): MangasPage {
        val builder = "$baseUrl/manga".toHttpUrl().newBuilder()
            .addQueryParameter("page", page.toString())
            .addQueryParameter("sort", sort)
        if (query.isNotBlank()) builder.addQueryParameter("search", query)
        if (genre.isNotBlank()) builder.addQueryParameter("categorie", genre)
        if (type.isNotBlank()) builder.addQueryParameter("type", type)
        val url = builder.build().toString()
        val doc = fetchDocument(url)
        val items = parseList(doc)
        if (items.isEmpty() && emptyIsError && page == 1) {
            throw IOException(
                "Tidak ada judul ditemukan / no titles parsed " +
                    "(selector .col-6 .product__item) — $url",
            )
        }
        val hasNext = doc.select("a[href]").any { link ->
            link.attr("href").contains("page=${page + 1}")
        }
        return MangasPage(items, hasNext)
    }

    private fun parseList(doc: Document): List<SManga> {
        // Grid cards only: the "Most Viewed Today" swiper and the
        // sidebar reuse .product__item outside the .col-6 grid cells.
        var cards = doc.select(".product__page__content .col-6 .product__item")
        if (cards.isEmpty()) cards = doc.select(".col-6 .product__item")
        val items = cards.mapNotNull { card ->
            val link = card.selectFirst("h5 a[href]")
                ?: card.selectFirst("a.img-link[href]")
                ?: return@mapNotNull null
            val href = link.absUrl("href").ifBlank { link.attr("href") }
            // Title is the h5 link text (site truncates long titles
            // with "..."; the detail page carries the full title).
            val title = card.selectFirst("h5")?.text()?.trim()?.ifBlank { null }
                ?: link.text().trim().ifBlank { null }
                ?: return@mapNotNull null
            if (href.isBlank()) return@mapNotNull null
            SManga.create().apply {
                url = pathOf(href).trimEnd()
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
        }?.trim()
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
        val title = element.selectFirst(".anime__details__title h3, h3")?.text()?.trim()
        if (title.isNullOrBlank()) {
            throw IOException("Judul tidak ditemukan / title not parsed — ${doc.location()}")
        }
        // Widget rows are <li><span>Label:</span> value</li>.
        val info = mutableMapOf<String, String>()
        element.select(".anime__details__widget li").forEach { row ->
            val label = row.selectFirst("span")?.text()?.trim()
                ?.trimEnd(':')?.lowercase(Locale.ROOT)
                ?: return@forEach
            val value = row.select("a").joinToString { it.text().trim() }
                .ifBlank { row.ownText().trim().trimStart(':').trim() }
            if (label.isNotBlank() && value.isNotBlank()) info.putIfAbsent(label, value)
        }
        val genres = element.select("a[href*=categorie=]")
            .map { it.text().trim() }
            .filter { it.isNotBlank() }
            .distinct()
        val statusText = info["status"]

        return SManga.create().apply {
            url = manga.url
            this.title = title
            thumbnail_url = coverOf(element) ?: manga.thumbnail_url
            author = element.selectFirst(".anime__details__title span")?.text()?.trim()
                ?.takeIf { it.isNotBlank() && !it.equals("N/A", true) }
            description = element.select(".anime__details__text > p, p")
                .map { it.text().trim() }
                .filter { it.length > 20 }
                .maxByOrNull { it.length }
            genre = (genres + listOfNotNull(info["type"]?.replaceFirstChar {
                it.titlecase(Locale.ROOT)
            })).distinct().joinToString().ifBlank { null }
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
        // moment(new Date(<epoch ms>)) for the .lastUpdated element.
        val latestTime = doc.select("script:containsData(lastUpdated)")
            .firstNotNullOfOrNull { script ->
                DATE_REGEX.find(script.data())?.groupValues?.get(1)?.toLongOrNull()
            } ?: 0L
        val chapters = doc.select(".anime__details__episodes a.chapter-item")
            .mapNotNull { link ->
                val href = link.absUrl("href").ifBlank { link.attr("href") }
                if (href.isBlank()) return@mapNotNull null
                val number = link.attr("data-chapter").trim().toFloatOrNull()
                    ?: CHAPTER_REGEX.find(href)?.groupValues?.get(1)?.toFloatOrNull()
                    ?: -1f
                SChapter.create().apply {
                    url = pathOf(href)
                    name = if (number >= 0f) {
                        "Chapter ${formatNumber(number)}"
                    } else {
                        link.text().trim().ifBlank { "Chapter" }
                    }
                    chapter_number = number
                    date_upload = 0L
                }
            }.distinctBy { it.url }.sortedByDescending { it.chapter_number }
        if (chapters.isEmpty()) {
            throw IOException(
                "Tidak ada chapter ditemukan / no chapters parsed " +
                    "(.anime__details__episodes) — $mangaUrl",
            )
        }
        // List is newest first; only the newest chapter carries the
        // embedded timestamp.
        if (latestTime > 0L) chapters.first().date_upload = latestTime
        return chapters
    }

    private fun formatNumber(number: Float): String =
        if (number % 1f == 0f) number.toInt().toString() else number.toString()

    // ------------------------------------------------------------- reader

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter)
        val doc = fetchDocument(url)
        var images = doc.select(".read-img img")
            .mapNotNull { pageImageUrl(it) }
        if (images.isEmpty()) {
            images = doc.select("img")
                .mapNotNull { pageImageUrl(it) }
                .filter { it.contains("/proxy/") || it.contains("chapter", true) }
        }
        images = images.filterNot { imageUrl ->
            PAGE_EXCLUDE.containsMatchIn(imageUrl)
        }.distinct()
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

    private class TypeFilter :
        Filter.Select<String>(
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

    private class GenreFilter :
        Filter.Select<String>(
            "Genre",
            arrayOf("Semua / All") + GENRES.map { it.first }.toTypedArray(),
        ) {
        val value: String
            get() = if (state == 0) "" else GENRES[state - 1].second
    }

    // ------------------------------------------------------------- helpers

    override fun getMangaUrl(manga: SManga): String =
        if (manga.url.startsWith("http")) manga.url else baseUrl + manga.url

    override fun getChapterUrl(chapter: SChapter): String =
        if (chapter.url.startsWith("http")) chapter.url else baseUrl + chapter.url

    private fun pathOf(href: String): String = runCatching {
        val uri = URI(href.trim())
        buildString {
            append(uri.rawPath.ifBlank { "/" })
            uri.rawQuery?.let { append("?").append(it) }
        }
    }.getOrDefault(href.trim().removePrefix(baseUrl))

    private companion object {
        val DATE_REGEX = Regex("""new Date\((\d+)\)""")
        val CHAPTER_REGEX = Regex("""/ch/([0-9]+(?:\.[0-9]+)?)""")
        val PAGE_EXCLUDE = Regex(
            "logo|stop-judol|banner|promo|iklan|\\.svg($|\\?)",
            RegexOption.IGNORE_CASE,
        )

        // Genre select on /manga (live 28 Dec 2026, duplicate
        // "Seinen" option on the site deduped).
        val GENRES = listOf(
            "Action" to "action", "Adventure" to "adventure",
            "Comedy" to "comedy", "Crime" to "crime", "Drama" to "drama",
            "Fantasy" to "fantasy", "Gender Bender" to "gender-bender",
            "Harem" to "harem", "Historical" to "historical",
            "Horror" to "horror", "Isekai" to "isekai",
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
    }
}
