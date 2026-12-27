package eu.kanade.tachiyomi.extension.id.cgbumtr

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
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
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * CGBUM (cgbum.com), custom site, live-tested 27 Dec 2026:
 * browse /daftar-komik?page=&sort=views|latest&type=&status=&genres[]=,
 * search /cari?q=, cards .comic-card, detail /komik/{slug}cgbum
 * (.meta-row/.genre-pill/.ch-grid-item), reader /baca/{slug}cgbum/chapter/{n}.
 * Reader images are behind a proof-of-work anti-bot gate
 * (/reader-access.php challenge); that gate is NOT automated here, so
 * getPageList only returns images already present in the HTML and otherwise
 * tells the user to read via WebView. Browse/detail/chapters work.
 * Own extension + site logo icon.
 */
class Cgbum : HttpSource() {
    init { HostLock.verify() }

    override val name = "CGBUM"
    override val baseUrl = "https://cgbum.com"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    private class GenreFilter : Filter.Select<String>("Genre", GENRES) {
        val value: String get() = if (state == 0) "" else GENRES[state]
    }

    private class TypeFilter : Filter.Select<String>(
        "Tipe", arrayOf("Semua", "Manga", "Manhwa", "Manhua", "Pornhwa"),
    ) {
        val value: String get() = arrayOf("", "manga", "manhwa", "manhua", "pornhwa")[state]
    }

    private class StatusFilter : Filter.Select<String>(
        "Status", arrayOf("Semua", "Ongoing", "Tamat"),
    ) {
        val value: String get() = arrayOf("", "ongoing", "tamat")[state]
    }

    override fun getFilterList(): FilterList =
        FilterList(GenreFilter(), TypeFilter(), StatusFilter())

    override suspend fun getPopularManga(page: Int): MangasPage =
        browse(page, "views", "", FilterList())

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        browse(page, "latest", "", FilterList())

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        if (query.isNotBlank()) {
            val url = "$baseUrl/cari".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .apply { if (page > 1) addQueryParameter("page", page.toString()) }
                .build().toString()
            return listing(url, emptyIsError = false)
        }
        return browse(page, "latest", query, filters)
    }

    private suspend fun browse(
        page: Int,
        sort: String,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val url = "$baseUrl/daftar-komik".toHttpUrl().newBuilder()
            .addQueryParameter("page", page.toString())
            .addQueryParameter("sort", sort)
            .apply {
                filters.forEach { f ->
                    when (f) {
                        is GenreFilter -> if (f.value.isNotBlank()) {
                            addQueryParameter("genres[]", f.value)
                        }
                        is TypeFilter -> if (f.value.isNotBlank()) {
                            addQueryParameter("type", f.value)
                        }
                        is StatusFilter -> if (f.value.isNotBlank()) {
                            addQueryParameter("status", f.value)
                        }
                        else -> Unit
                    }
                }
            }.build().toString()
        return listing(url)
    }

    private suspend fun listing(url: String, emptyIsError: Boolean = true): MangasPage {
        val doc = fetchDoc(url)
        val mangas = doc.select(".comic-card").mapNotNull { card ->
            val link = card.selectFirst(".comic-card-title a, a.comic-card-cover")
                ?: return@mapNotNull null
            val href = link.absUrl("href")
            if (!href.contains("/komik/")) return@mapNotNull null
            SManga.create().apply {
                this.url = pathOf(href)
                title = card.selectFirst(".comic-card-title")?.text()?.trim()?.ifBlank { null }
                    ?: card.selectFirst("img")?.attr("alt")?.ifBlank { null }
                    ?: return@mapNotNull null
                thumbnail_url = abs(card.selectFirst("img")?.attr("src"))
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $url")
        }
        val hasNext = doc.select("a[href*=page=]").any {
            it.attr("href").contains("page=") && mangas.isNotEmpty()
        }
        return MangasPage(mangas, hasNext)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDoc(baseUrl + manga.url)
        val meta = doc.select(".meta-row").associate {
            it.selectFirst(".meta-label")?.text()?.trim()?.lowercase(Locale.ROOT) to
                it.selectFirst(".meta-value")?.text()?.trim()
        }
        val details = if (fetchDetails) {
            SManga.create().apply {
                url = manga.url
                title = doc.selectFirst("h1")?.text()?.trim()
                    ?.removeSuffix("Bahasa Indonesia")?.trim()?.ifBlank { null } ?: manga.title
                thumbnail_url = abs(
                    doc.selectFirst("meta[property=og:image]")?.attr("content"),
                ) ?: manga.thumbnail_url
                author = meta["author"]?.takeIf { it != "-" }
                description = doc.selectFirst("meta[property=og:description]")
                    ?.attr("content")?.ifBlank { null }
                genre = doc.select(".genre-pill").joinToString { it.text().trim() }
                    .ifBlank { meta["tipe"] }
                status = parseStatus(doc.selectFirst(".badge-status")?.text() ?: "")
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select(".ch-grid-item a[href*=/baca/], a.ch-grid-item[href*=/baca/]")
                .mapNotNull { a ->
                    val href = a.absUrl("href")
                    if (href.isBlank()) return@mapNotNull null
                    SChapter.create().apply {
                        url = pathOf(href)
                        name = a.text().trim().ifBlank { "Chapter" }
                        chapter_number = chapterNumber(name, url)
                    }
                }.distinctBy { it.url }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter / no chapters — ${manga.url}")
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDoc(baseUrl + chapter.url)
        val urls = doc.select("#readerImages img, .reader-images img")
            .mapNotNull { img ->
                abs(img.attr("data-src").ifBlank { img.attr("src") })
            }.distinct()
        if (urls.isEmpty()) {
            throw IOException(
                "Reader CGBUM dilindungi verifikasi anti-bot (proof-of-work) yang " +
                    "tidak diotomatisasi — baca chapter ini lewat WebView: " +
                    getChapterUrl(chapter),
            )
        }
        return urls.mapIndexed { index, imageUrl -> Page(index, getChapterUrl(chapter), imageUrl) }
    }

    protected suspend fun fetchDoc(url: String): Document {
        val body = try {
            client.newCall(GET(url, headers)).awaitSuccess().use { it.body.string() }
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        if (body.isBlank()) throw IOException("Respons kosong / empty response — $url")
        val doc = Jsoup.parse(body, url)
        if (doc.title().contains("Just a moment", true) || body.contains("cf-challenge", true)) {
            throw IOException("Cloudflare challenge — buka situs di WebView dulu / open the site in WebView first: $url")
        }
        return doc
    }

    protected fun abs(url: String?): String? = when {
        url.isNullOrBlank() -> null
        url.startsWith("http") -> url
        url.startsWith("//") -> "https:$url"
        url.startsWith("/") -> baseUrl + url
        else -> "$baseUrl/$url"
    }

    protected fun pathOf(url: String): String =
        url.removePrefix(baseUrl).ifBlank { "/" }

    protected fun parseStatus(text: String): Int = when {
        text.contains("ongoing", true) || text.contains("berjalan", true) -> SManga.ONGOING
        text.contains("complet", true) || text.contains("tamat", true) ||
            text.contains("finished", true) -> SManga.COMPLETED
        text.contains("hiatus", true) -> SManga.ON_HIATUS
        text.contains("cancel", true) || text.contains("dropped", true) -> SManga.CANCELLED
        else -> SManga.UNKNOWN
    }

    protected fun chapterNumber(name: String, url: String): Float =
        Regex("""chapter[- ]?(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
            .find(url)?.groupValues?.get(1)?.toFloatOrNull()
            ?: Regex("""(\d+(?:\.\d+)?)""").find(name)?.groupValues?.get(1)?.toFloatOrNull()
            ?: -1f

    protected fun parseDate(text: String, pattern: String): Long = try {
        SimpleDateFormat(pattern, Locale("id", "ID")).parse(text.trim())?.time ?: 0L
    } catch (e: Exception) {
        0L
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    companion object {
        private val GENRES = arrayOf(
            "Semua", "Action", "Adult", "Adventure", "Comedy", "Drama", "Ecchi",
            "Fantasy", "Harem", "Hentai", "Historical", "Horror", "Josei",
            "Magic", "Martial Arts", "Mature", "MILF", "Murim", "Mystery",
            "Psychological", "Romance", "School Life", "Seinen", "Shoujo",
            "Shounen", "Slice of Life", "Smut", "Sports", "Supernatural",
            "Thriller", "Tragedy", "Yaoi", "Yuri",
        )
    }
}
