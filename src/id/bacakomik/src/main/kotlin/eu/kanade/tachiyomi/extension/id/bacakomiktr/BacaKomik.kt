package eu.kanade.tachiyomi.extension.id.bacakomiktr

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
import java.net.URI
import java.util.Locale

/** BacaKomik (bacakomik.cx), live-tested 27 Dec 2026. Covers/pages are lazy-loaded: data-lazy-src only. */
class BacaKomik : HttpSource() {
    init { HostLock.verify() }

    override val name = "BacaKomik"
    override val baseUrl = "https://bacakomik.cx"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    private suspend fun fetchDocument(url: String): Document {
        val response = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry()
        } catch (e: Exception) {
            throw IOException("HTTP gagal: ${e.message} — $url", e)
        }
        response.use {
            if (!it.isSuccessful) throw IOException("HTTP ${it.code} — $url")
            val html = it.body.string()
            if (html.isBlank()) throw IOException("Respons kosong — $url")
            if (html.contains("Just a moment", true) || html.contains("cf-challenge", true)) {
                throw IOException("Cloudflare challenge — buka situs di browser dulu: $url")
            }
            return Jsoup.parse(html, url)
        }
    }

    override suspend fun getPopularManga(page: Int): MangasPage =
        fetchPage(paged("/komik-populer/", page), true)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        fetchPage(paged("/komik-terbaru/", page), true)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        var genre = ""
        var type = ""
        filters.forEach { filter ->
            when (filter) {
                is TypeFilter -> type = filter.value
                is GenreGroup -> filter.state.forEach {
                    if (it.state == Filter.TriState.STATE_INCLUDE && genre.isEmpty()) genre = it.slug
                }
                else -> Unit
            }
        }
        val url = when {
            genre.isNotEmpty() -> paged("/genres/$genre/", page)
            query.isNotBlank() -> {
                val path = if (page > 1) "$baseUrl/page/$page/" else "$baseUrl/"
                path.toHttpUrl().newBuilder().addQueryParameter("s", query.trim()).build().toString()
            }
            type.isNotEmpty() -> paged("/baca-$type/", page)
            else -> paged("/komik-populer/", page)
        }
        val result = fetchPage(url, false)
        val filtered = result.mangas.filter { manga ->
            genre.isEmpty() || query.isBlank() ||
                manga.title.contains(query.trim(), true)
        }
        return MangasPage(filtered, result.hasNextPage)
    }

    private fun paged(path: String, page: Int): String =
        if (page > 1) "$baseUrl$path" + "page/$page/" else "$baseUrl$path"

    private suspend fun fetchPage(url: String, emptyIsError: Boolean): MangasPage {
        val doc = fetchDocument(url)
        val items = doc.select(".postbody .animepost").mapNotNull { card ->
            val a = card.selectFirst(".animposx > a") ?: return@mapNotNull null
            val href = a.absUrl("href").ifBlank { a.attr("href") }
            val title = card.selectFirst(".tt")?.text()?.trim().orEmpty()
            if (href.isBlank() || title.isBlank()) return@mapNotNull null
            SManga.create().apply {
                this.url = pathOf(href)
                this.title = title
                thumbnail_url = card.selectFirst(".limit img")?.let { img ->
                        imgUrl(img.attr("abs:data-lazy-src"))
                            ?: imgUrl(img.attr("abs:data-src"))
                            ?: imgUrl(img.attr("abs:src"))
                    }
                initialized = false
            }
        }.distinctBy { it.url }
        if (items.isEmpty() && emptyIsError) throw IOException("Tidak ada judul ditemukan — $url")
        return MangasPage(items, doc.selectFirst("a.next.page-numbers") != null)
    }

    private fun imgUrl(url: String): String? =
        url.trim().takeIf { it.startsWith("http") && !it.startsWith("data:") }

    private fun pathOf(href: String): String = runCatching {
        val uri = URI(href.trim())
        uri.rawPath.ifBlank { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")
    }.getOrDefault(href.trim().removePrefix(baseUrl))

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
        val list = if (fetchChapters) parseChapters(doc, url) else chapters
        return SMangaUpdate(details, list)
    }

    private fun parseDetails(doc: Document, manga: SManga): SManga {
        val title = doc.selectFirst("h1.entry-title")?.text()?.trim()
            ?.removePrefix("Komik")?.trim()
        if (title.isNullOrBlank()) throw IOException("Judul tidak ditemukan — ${doc.location()}")
        val info = mutableMapOf<String, String>()
        doc.select(".infox .spe > span").forEach { span ->
            val text = span.text().trim()
            val idx = text.indexOf(':')
            if (idx > 0) info[text.substring(0, idx).trim().lowercase(Locale.ROOT)] =
                text.substring(idx + 1).trim()
        }
        val genres = doc.select(".genre-info a").map { it.text().trim() }
            .filter { it.isNotBlank() }.distinct()
        return SManga.create().apply {
            url = manga.url
            this.title = title
            thumbnail_url = doc.selectFirst("meta[property=og:image]")?.attr("content")?.trim()
                ?.takeIf { it.startsWith("http") }
                ?: doc.selectFirst(".thumb img")?.let { imgUrl(it.attr("abs:data-lazy-src")) }
                ?: manga.thumbnail_url
            author = info["author"]
            artist = info["artis"]
            description = doc.selectFirst(".desc .entry-content")?.text()?.trim()
                ?.takeIf { it.isNotBlank() }
            genre = genres.distinct()
                .joinToString().takeIf { it.isNotBlank() }
            status = when {
                info["status"]?.contains("berjalan", true) == true -> SManga.ONGOING
                info["status"]?.contains("tamat", true) == true -> SManga.COMPLETED
                else -> SManga.UNKNOWN
            }
            initialized = true
        }
    }

    private fun parseChapters(doc: Document, mangaUrl: String): List<SChapter> {
        val list = doc.select("#chapter_list li").mapNotNull { li ->
            val a = li.selectFirst(".lchx a") ?: return@mapNotNull null
            val href = a.absUrl("href").ifBlank { a.attr("href") }
            val name = a.text().trim()
            if (href.isBlank() || name.isBlank()) return@mapNotNull null
            SChapter.create().apply {
                url = pathOf(href)
                this.name = name
                chapter_number = NUMBER_REGEX.find(name)?.groupValues?.get(1)?.toFloatOrNull() ?: -1f
                date_upload = parseRelative(li.selectFirst(".dt a")?.text().orEmpty())
            }
        }.distinctBy { it.url }.sortedByDescending { it.chapter_number }
        if (list.isEmpty()) throw IOException("Tidak ada chapter ditemukan — $mangaUrl")
        return list
    }

    private fun parseRelative(text: String): Long {
        val clean = text.lowercase(Locale.ROOT)
        val match = RELATIVE_REGEX.find(clean) ?: return 0L
        val amount = match.groupValues[1].toLongOrNull() ?: return 0L
        val unit = when (match.groupValues[2]) {
            "detik" -> 1_000L
            "menit" -> 60_000L
            "jam" -> 3_600_000L
            "hari" -> 86_400_000L
            "minggu" -> 7 * 86_400_000L
            "bulan" -> 30 * 86_400_000L
            "tahun" -> 365 * 86_400_000L
            else -> return 0L
        }
        return System.currentTimeMillis() - amount * unit
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter)
        val doc = fetchDocument(url)
        val images = doc.select(".chapter-content img")
            .mapNotNull { imgUrl(it.attr("abs:data-lazy-src")) }
            .distinct()
        if (images.isEmpty()) throw IOException("Tidak ada halaman gambar — $url")
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String =
        if (manga.url.startsWith("http")) manga.url else baseUrl + manga.url

    override fun getChapterUrl(chapter: SChapter): String =
        if (chapter.url.startsWith("http")) chapter.url else baseUrl + chapter.url

    override fun getFilterList(): FilterList = FilterList(
        TypeFilter(),
        Filter.Separator(),
        GenreGroup(GENRES),
    )

    private class GenreFilter(name: String, val slug: String) : Filter.TriState(name)
    private class GenreGroup(genres: List<Pair<String, String>>) :
        Filter.Group<GenreFilter>("Genre (satu)", genres.map { GenreFilter(it.first, it.second) })

    private class TypeFilter : Filter.Select<String>(
        "Tipe",
        arrayOf("Semua", "Manga", "Manhwa", "Manhua"),
    ) {
        val value: String get() = arrayOf("", "manga", "manhwa", "manhua")[state]
    }

    private companion object {
        val NUMBER_REGEX = Regex("""([\d]+(?:\.\d+)?)""")
        val RELATIVE_REGEX = Regex("""(\d+)\s*(detik|menit|jam|hari|minggu|bulan|tahun)\b""")
        val GENRES = listOf(
            "Action" to "action", "Adult" to "adult", "Adventure" to "adventure",
            "Comedy" to "comedy", "Drama" to "drama", "Ecchi" to "ecchi",
            "Fantasy" to "fantasy", "Harem" to "harem", "Horror" to "horror",
            "Isekai" to "isekai", "Martial Arts" to "martial-arts", "Mature" to "mature",
            "Mystery" to "mystery", "Romance" to "romance", "School Life" to "school-life",
            "Sci-fi" to "sci-fi", "Seinen" to "seinen", "Shoujo" to "shoujo",
            "Shounen" to "shounen", "Slice of Life" to "slice-of-life", "Smut" to "smut",
            "Sports" to "sports", "Supernatural" to "supernatural", "Thriller" to "thriller",
            "Yaoi" to "yaoi", "Yuri" to "yuri",
        )
    }
}
