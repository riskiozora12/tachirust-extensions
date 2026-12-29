package eu.kanade.tachiyomi.extension.id.komikdoujintr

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
 * KomikDoujin (komikdoujin.com), same WordPress theme as Area Komik, added 28 Dec 2026 at owner order; homepage/detail live via Indonesian IP (VM egress unreachable):
 * cards .komik-card, popular /komik-terpopuler/, latest home /page/N/,
 * search /?s=, detail /series/{slug}/ (.meta-item/.genre-tag/#lin-chapters),
 * reader /chapter/{slug}/ images .chapter-img.
 * Own extension + site logo icon.
 */
class KomikDoujin : HttpSource() {
    init { HostLock.verify() }

    override val name = "KomikDoujin"
    override val baseUrl = "https://komikdoujin.com"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    private class TypeFilter : Filter.Select<String>(
        "Tipe", arrayOf("Semua", "Manga", "Manhwa", "Manhua", "Lokal", "Toon"),
    ) {
        val value: String get() = arrayOf("", "manga", "manhwa", "manhua", "lokal", "toon")[state]
    }

    private class GenreFilter : Filter.Select<String>("Genre", GENRES) {
        val value: String get() = if (state == 0) "" else GENRES[state].lowercase(Locale.ROOT).replace(' ', '-')
    }

    private class SortFilter : Filter.Select<String>(
        "Sort", arrayOf("Terbaru", "Populer"),
    )

    private class StatusFilter : Filter.Select<String>(
        "Status", arrayOf("Semua", "Ongoing", "Completed", "Hiatus"),
    ) { val value: String get() = arrayOf("", "ongoing", "completed", "hiatus")[state] }

    // Filter lengkap 29 Dec 2026: sort/status/tipe/genre.
    override fun getFilterList(): FilterList =
        FilterList(SortFilter(), StatusFilter(), TypeFilter(), GenreFilter())

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing(if (page == 1) "$baseUrl/komik-terpopuler/" else "$baseUrl/komik-terpopuler/page/$page/")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing(if (page == 1) "$baseUrl/" else "$baseUrl/page/$page/")

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        var type = ""
        var genre = ""
        var status = ""
        var sort = 0
        filters.forEach { f ->
            when (f) {
                is TypeFilter -> type = f.value
                is GenreFilter -> genre = f.value
                is StatusFilter -> status = f.value
                is SortFilter -> sort = f.state
                else -> Unit
            }
        }
        val url = when {
            genre.isNotBlank() ->
                if (page == 1) "$baseUrl/genre/$genre/" else "$baseUrl/genre/$genre/page/$page/"
            query.isNotBlank() -> "$baseUrl/".toHttpUrl().newBuilder()
                .addQueryParameter("s", query)
                .apply { if (page > 1) addPathSegment("page").addPathSegment(page.toString()) }
                .build().toString()
            status.isNotBlank() -> "$baseUrl/".toHttpUrl().newBuilder()
                .addQueryParameter("status", status)
                .apply { if (page > 1) addPathSegment("page").addPathSegment(page.toString()) }
                .build().toString()
            type.isNotBlank() ->
                if (page == 1) "$baseUrl/$type/" else "$baseUrl/$type/page/$page/"
            sort == 1 ->
                if (page == 1) "$baseUrl/komik-terpopuler/" else "$baseUrl/komik-terpopuler/page/$page/"
            else -> if (page == 1) "$baseUrl/manga/" else "$baseUrl/manga/page/$page/"
        }
        val result = listing(url, emptyIsError = query.isBlank() && genre.isBlank())
        // EXT-9.4: query+genre/type combine (title client-side).
        val filtered = result.mangas.filter { manga ->
            (genre.isBlank() || query.isBlank() ||
                manga.title.contains(query.trim(), true)) &&
                (type.isBlank() || genre.isBlank() ||
                    manga.genre.orEmpty().contains(type, true) ||
                    manga.url.contains("/$type/"))
        }
        return MangasPage(filtered, result.hasNextPage)
    }

    private suspend fun listing(url: String, emptyIsError: Boolean = true): MangasPage {
        val doc = fetchDoc(url)
        val mangas = doc.select(".komik-card").mapNotNull { card ->
            val link = card.selectFirst(".card-title a, a.thumb-wrap") ?: return@mapNotNull null
            val href = link.absUrl("href")
            if (!href.contains("/series/")) return@mapNotNull null
            SManga.create().apply {
                this.url = pathOf(href)
                title = card.selectFirst(".card-title")?.text()?.trim()
                    ?.ifBlank { null } ?: link.attr("title").ifBlank { return@mapNotNull null }
                thumbnail_url = abs(card.selectFirst("img")?.let {
                    it.attr("data-src").ifBlank { it.attr("src") }
                })
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $url")
        }
        val hasNext = mangas.isNotEmpty() &&
            doc.select("a.next, .pagination a[href]").any { a ->
                a.text().contains("next", true) ||
                    Regex("/page/(\\d+)").find(a.attr("href"))
                        ?.groupValues?.get(1)?.toIntOrNull()
                        ?.let { it > 1 } == true &&
                    a.attr("href").contains("/page/")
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
        val meta = doc.select(".meta-item").associate {
            val text = it.text()
            text.substringBefore(':').trim().lowercase(Locale.ROOT) to
                text.substringAfter(':', "").trim()
        }
        val details = if (fetchDetails) {
            SManga.create().apply {
                url = manga.url
                title = doc.selectFirst("h1")?.text()?.trim()?.ifBlank { null } ?: manga.title
                thumbnail_url = abs(
                    doc.selectFirst("meta[property=og:image]")?.attr("content"),
                ) ?: manga.thumbnail_url
                author = meta["author"]?.ifBlank { null }
                description = listOfNotNull(
                    meta["alternatif"]?.let { "Judul alternatif: $it" },
                    doc.selectFirst(".sinopsis, .entry-content p")?.text()?.trim()?.ifBlank { null },
                ).joinToString("\n\n").ifBlank { null }
                genre = doc.select(".genre-tag").joinToString { it.text().trim() }
                    .ifBlank { meta["genre"] }
                status = parseStatus(meta["status"] ?: "")
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select("#lin-chapters a[href*=/chapter/], .chapter-list a[href*=/chapter/]")
                .mapNotNull { a ->
                    val href = a.absUrl("href")
                    if (href.isBlank()) return@mapNotNull null
                    val text = a.text().trim()
                    SChapter.create().apply {
                        url = pathOf(href)
                        name = Regex("""Chapter\s*[\d.]+(?:\s*End)?""", RegexOption.IGNORE_CASE)
                            .find(text)?.value ?: text.ifBlank { "Chapter" }
                        chapter_number = chapterNumber(name, url)
                        date_upload = Regex("""(\d{2}/\d{2}/\d{4})""").find(text)
                            ?.groupValues?.get(1)?.let { parseDate(it, "dd/MM/yyyy") } ?: 0L
                    }
                }.distinctBy { it.url }
                    .sortedByDescending { it.chapter_number }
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
        val urls = doc.select(".chapter-img img, img.chapter-img, .entry-content img")
            .mapNotNull { img ->
                abs(img.attr("data-src").ifBlank { img.attr("src") })
            }
            .filter { !it.contains("banner", true) && !it.endsWith(".gif", true) }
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
        // Top 100 genres by count from komikdoujin.com/genre/
        // (939 total, verified live 29 Dec 2026); previous
        // 18-genre list did not match detail tags.
        private val GENRES = arrayOf("Semua", "Adult", "Doujinshi", "Full Color", "Nakadashi", "Blowjob", "Big Breast", "Uncensored", "Sole Female", "Big Breasts", "Ahegao", "MILF", "Sole Male", "Cheating", "Drama", "Webtoon", "NTR", "Romance", "Big Ass", "Mature", "Smut", "Big Penis", "Seinen", "Group", "Manga", "Explicit Sex", "Incest", "X-Ray", "Paizuri", "Komik Indo", "Harem", "Huge Breasts", "Netorare", "Anal", "Masturbation", "Doujin", "Impregnation", "Big Cock", "Hairy", "Comedy", "Glasses", "Borderline H", "Strip X", "Story Arc", "Fingering", "Manhwa", "Hijab", "Brutal Sex", "Schoolgirl Uniform", "Mother", "Condom", "Cunnilingus", "Defloration", "Dark Skin", "DILF", "Parody", "Handjob", "Inseki", "Filming", "Femdom", "School Life", "School Uniform", "Sex Toys", "Teacher", "Fantasy", "Pregnant", "Webtoons", "Sweating", "Stocking", "Shota", "Bondage", "Stockings", "Mind Break", "Exhibitionism", "Collar", "Lactation", "Gyaru", "Tanpa Text", "Multi-work Series", "Blackmail", "Swimsuit", "Image CG", "Kissing", "Double Penetration", "Virginity", "Bikini", "Muscle", "Beauty Mark", "Shotacon", "Lingerie", "Rape", "Ecchi", "Forced", "Prostitution", "Females Only", "Mind Control", "Big Areolae", "Huge Breast", "Unusual Pupils", "MMF Threesome", "Bald")
    }
}
