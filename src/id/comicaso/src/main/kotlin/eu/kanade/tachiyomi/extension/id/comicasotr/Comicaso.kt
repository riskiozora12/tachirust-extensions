package eu.kanade.tachiyomi.extension.id.comicasotr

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
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Comicaso (comicaso.co), custom site, live-tested 27 Dec 2026:
 * popular home trending cards a.trending-card, latest/search
 * /browse?sort=updated&q=&page= cards .home-grid-item, genre /genres?genre=,
 * detail /manga/{slug} (.genre a, .detail-chapter-row time[datetime]),
 * reader /read/{slug}/{id}.
 * The reader sometimes shows a slide-to-verify human check; that gate is NOT
 * automated here — getPageList parses images when present and otherwise
 * tells the user to verify in WebView first. Adult chapters redirect to
 * /login?adult_content=1 (account login, 18+ declaration, live-proven
 * 27 Dec 2026 on Deeply Rooted in You ch.1) — that gate is not bypassed
 * either; the user logs in via WebView, then the shared cookie lets the
 * reader load. Page images live in #reader-images img[data-offline-src]
 * (site reader-offline.js), so that attribute wins over src/data-src.
 * Own extension + site icon.
 */
class Comicaso : HttpSource() {
    init { HostLock.verify() }

    override val name = "Comicaso"
    override val baseUrl = "https://comicaso.co"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    private class GenreFilter : Filter.Select<String>("Genre", GENRES) {
        val value: String get() = if (state == 0) "" else GENRES[state]
    }

    private class SortFilter : Filter.Select<String>(
        "Urutkan", arrayOf("Terbaru update", "Baru ditambahkan"),
    ) {
        val value: String get() = arrayOf("updated", "new")[state]
    }

    override fun getFilterList(): FilterList = FilterList(GenreFilter(), SortFilter())

    override suspend fun getPopularManga(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val doc = fetchDoc("$baseUrl/?scope=all")
        val mangas = doc.select("a.trending-card[href*=/manga/]").mapNotNull { card ->
            SManga.create().apply {
                url = pathOf(card.absUrl("href"))
                title = card.selectFirst("h3")?.text()?.trim()?.ifBlank { null }
                    ?: return@mapNotNull null
                thumbnail_url = abs(card.selectFirst("img")?.attr("src"))
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty()) throw IOException("Daftar kosong / empty list — $baseUrl/")
        return MangasPage(mangas, false)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        browse(page, "", FilterList())

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage =
        browse(page, query, filters)

    private suspend fun browse(page: Int, query: String, filters: FilterList): MangasPage {
        var genre = ""
        var sort = "updated"
        filters.forEach { f ->
            when (f) {
                is GenreFilter -> genre = f.value
                is SortFilter -> sort = f.value
                else -> Unit
            }
        }
        val url = if (genre.isNotBlank()) {
            "$baseUrl/genres".toHttpUrl().newBuilder()
                .addQueryParameter("genre", genre)
                .addQueryParameter("sort", sort)
                .apply { if (page > 1) addQueryParameter("page", page.toString()) }
                .build().toString()
        } else {
            "$baseUrl/browse".toHttpUrl().newBuilder()
                .addQueryParameter("sort", sort)
                .addQueryParameter("page", page.toString())
                .apply { if (query.isNotBlank()) addQueryParameter("q", query) }
                .build().toString()
        }
        val doc = fetchDoc(url)
        val mangas = doc.select(".home-grid-item").mapNotNull { item ->
            val link = item.selectFirst("a.card[href*=/manga/]") ?: return@mapNotNull null
            SManga.create().apply {
                this.url = pathOf(link.absUrl("href"))
                title = item.selectFirst("h3, .card-title-overlay")?.text()?.trim()
                    ?.ifBlank { null } ?: return@mapNotNull null
                thumbnail_url = abs(item.selectFirst("img")?.attr("src"))
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && query.isBlank() && genre.isBlank()) {
            throw IOException("Daftar kosong / empty list — $url")
        }
        val filtered = if (genre.isNotBlank() && query.isNotBlank()) {
            mangas.filter { it.title.contains(query.trim(), true) }
        } else {
            mangas
        }
        val hasNext = mangas.isNotEmpty() && doc.select("a[href]").any { a ->
            Regex("[?&]page=(\\d+)").find(a.attr("href"))
                ?.groupValues?.get(1)?.toIntOrNull()?.let { it > page } == true ||
                a.text().contains("Berikutnya", true)
        }
        return MangasPage(filtered, hasNext)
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
                thumbnail_url = abs(
                    doc.selectFirst("meta[property=og:image]")?.attr("content"),
                ) ?: manga.thumbnail_url
                description = doc.selectFirst("meta[property=og:description]")
                    ?.attr("content")?.ifBlank { null }
                genre = doc.select(".genre a, .detail-genres a")
                    .joinToString { it.text().trim() }.ifBlank { null }
                status = parseStatus(doc.selectFirst(".trending-status, .status")?.text() ?: "")
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select("a.detail-chapter-row[href*=/read/]").mapNotNull { a ->
                val href = a.absUrl("href")
                if (href.isBlank()) return@mapNotNull null
                SChapter.create().apply {
                    url = pathOf(href)
                    name = a.selectFirst("strong")?.text()?.trim()?.ifBlank { null }
                        ?: a.text().trim().ifBlank { "Chapter" }
                    chapter_number = chapterNumber(name, name)
                    date_upload = a.selectFirst("time")?.attr("datetime")
                        ?.let { parseDate(it.take(19), "yyyy-MM-dd'T'HH:mm:ss") } ?: 0L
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
        if (doc.title().contains("Verifikasi", true) ||
            doc.selectFirst(".detail-verification-page") != null
        ) {
            throw IOException(
                "Comicaso meminta verifikasi geser (human check) yang tidak " +
                    "diotomatisasi — buka chapter ini di WebView dan verifikasi " +
                    "dulu, lalu coba lagi: " + getChapterUrl(chapter),
            )
        }
        // Adult chapters redirect to the login page (title "Masuk",
        // hidden adult_content=1 field); without this check the login
        // page parsed as zero pages and showed a misleading
        // "Tidak ada halaman gambar".
        if (doc.selectFirst("input[name=adult_content]") != null ||
            doc.selectFirst("form.auth-form[action=/login]") != null
        ) {
            throw IOException(
                "Chapter dewasa Comicaso wajib login akun (18+) — buka " +
                    "chapter ini di WebView, masuk/buat akun Comicaso, " +
                    "lalu coba lagi: " + getChapterUrl(chapter),
            )
        }
        val readerImages = doc.select("#reader-images img")
        val candidates = readerImages.ifEmpty {
            doc.select("main img, .reader img, .chapter-content img, article img")
        }
        val urls = candidates
            .filter { !it.hasAttr("data-end-card-version") }
            .mapNotNull { img ->
                abs(
                    img.attr("data-offline-src")
                        .ifBlank { img.attr("data-src") }
                        .ifBlank { img.attr("data-lazy-src") }
                        .ifBlank { img.attr("src") }
                        .ifBlank {
                            img.attr("srcset").substringBefore(",")
                                .trim().substringBefore(" ")
                        },
                )
            }
            .filter {
                !it.contains("logo", true) && !it.contains("icon", true) &&
                    !it.contains("avatar", true) &&
                    !it.endsWith(".svg", true)
            }
            .distinct()
        if (urls.isEmpty()) throw IOException("Tidak ada halaman gambar / no pages — ${chapter.url}")
        return urls.mapIndexed { index, imageUrl -> Page(index, getChapterUrl(chapter), imageUrl) }
    }

    protected suspend fun fetchDoc(url: String): Document {
        val body = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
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
            "Semua", "Action", "Adaptation", "Adventure", "Comedy", "Drama",
            "Fantasy", "Historical", "Horror", "Josei", "Magic", "Martial Arts",
            "Mystery", "Psychological", "Romance", "School Life", "Seinen",
            "Shoujo", "Shounen", "Slice of Life", "Supernatural", "Thriller",
        )
    }
}
