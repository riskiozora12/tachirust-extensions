package eu.kanade.tachiyomi.extension.id.dokibltr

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
 * DokiBL (dokibl.com), custom site, live-tested 27 Dec 2026. Indonesian
 * section lives under /id, so baseUrl is the root and every path carries
 * the /id prefix: popular /id/hot (.hot-item), latest home /id (.card,
 * single page), search /id/search?q=, genre /id/genre/{slug}/page/N,
 * detail /id/komik-{slug} (.chip genres, chapter links /chapter-N),
 * reader /id/komik-{slug}/chapter-N images on bacabl.com.
 * Own extension + site icon.
 */
class DokiBl : HttpSource() {
    init { HostLock.verify() }

    override val name = "DokiBL"
    override val baseUrl = "https://dokibl.com"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/id")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    private class GenreFilter : Filter.Select<String>("Genre", GENRES) {
        val value: String get() = if (state == 0) "" else GENRES[state].lowercase(Locale.ROOT).replace(' ', '-')
    }

    override fun getFilterList(): FilterList = FilterList(GenreFilter())

    override suspend fun getPopularManga(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val doc = fetchDoc("$baseUrl/id/hot")
        val mangas = doc.select(".hot-item").mapNotNull { item ->
            val link = item.selectFirst("a.hot-title") ?: return@mapNotNull null
            SManga.create().apply {
                url = pathOf(link.absUrl("href"))
                title = link.text().trim().ifBlank { return@mapNotNull null }
                thumbnail_url = abs(item.selectFirst("img")?.attr("src"))
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty()) throw IOException("Daftar kosong / empty list — $baseUrl/id/hot")
        return MangasPage(mangas, false)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        return cards("$baseUrl/id", emptyIsError = true)
    }

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        var genre = ""
        filters.forEach { if (it is GenreFilter) genre = it.value }
        val url = when {
            query.isNotBlank() -> "$baseUrl/id/search".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .apply { if (page > 1) addQueryParameter("page", page.toString()) }
                .build().toString()
            genre.isNotBlank() ->
                if (page == 1) "$baseUrl/id/genre/$genre" else "$baseUrl/id/genre/$genre/page/$page"
            else -> "$baseUrl/id/genre/bl" + if (page > 1) "/page/$page" else ""
        }
        return cards(url, emptyIsError = query.isBlank())
    }

    private suspend fun cards(url: String, emptyIsError: Boolean): MangasPage {
        val doc = fetchDoc(url)
        val mangas = doc.select(".card").mapNotNull { card ->
            val link = card.selectFirst(".card-title a, a.card-cover") ?: return@mapNotNull null
            val href = link.absUrl("href")
            if (!href.contains("/id/komik-")) return@mapNotNull null
            SManga.create().apply {
                this.url = pathOf(href)
                title = card.selectFirst(".card-title")?.text()?.trim()?.ifBlank { null }
                    ?: return@mapNotNull null
                thumbnail_url = abs(card.selectFirst("img")?.attr("src"))
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $url")
        }
        val hasNext = doc.select("a[href*=/page/]").isNotEmpty() && mangas.isNotEmpty()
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
        val details = if (fetchDetails) {
            SManga.create().apply {
                url = manga.url
                title = doc.selectFirst("h1")?.text()?.trim()?.ifBlank { null } ?: manga.title
                thumbnail_url = abs(
                    doc.selectFirst("meta[property=og:image]")?.attr("content"),
                ) ?: manga.thumbnail_url
                description = doc.select(".panel").firstOrNull {
                    it.selectFirst(".sec-title")?.text()?.contains("Ringkasan", true) == true
                }?.text()?.removePrefix("Ringkasan")?.trim()?.ifBlank { null }
                    ?: doc.selectFirst("meta[property=og:description]")?.attr("content")
                        ?.ifBlank { null }
                genre = doc.select(".panel .chip, .chip")
                    .map { it.text().trim() }.distinct().joinToString().ifBlank { null }
                status = parseStatus(doc.selectFirst(".st-badge")?.text() ?: "")
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select("a[href*=/chapter-]").mapNotNull { a ->
                val href = a.absUrl("href")
                if (!href.contains(manga.url.trimEnd('/') + "/chapter-")) {
                    return@mapNotNull null
                }
                SChapter.create().apply {
                    url = pathOf(href)
                    name = a.selectFirst(".ch-name")?.text()?.trim()?.ifBlank { null }
                        ?: a.text().trim().ifBlank { "Chapter" }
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
        val urls = doc.select("img").mapNotNull { img ->
            abs(img.attr("data-src").ifBlank { img.attr("src") })
        }.filter {
            !it.contains("logo", true) && !it.contains("intro", true) &&
                !it.contains("/covers/", true)
        }.distinct()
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
            "Semua", "Action", "Adult", "BL", "Comedy", "Drama", "Fantasy",
            "Josei", "Mature", "Psychological", "Romance", "School Life",
            "Shounen Ai", "Smut", "Supernatural", "Yaoi",
        )
    }
}
