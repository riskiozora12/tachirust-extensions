package eu.kanade.tachiyomi.extension.id.webtoonstr

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.multisrc.hostlock.optText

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
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URI
import java.util.Locale

/**
 * Webtoons Indonesia (webtoons.com/id), live-tested 27 Dec 2026.
 * Desktop UA forced: mobile UA redirects to m. with poorer markup.
 * Images on webtoon-phinf require Referer webtoons.com (403 without).
 * Episodes via m.webtoons.com JSON API (all at once, pageSize=99999).
 * Originals/genre/complete/search return the FULL list in one page
 * (?page= ignored, live-proven 29 Dec 2026 P7-103: genre action 152,
 * complete 1028 cards), so those are client-sliced 30/page; Canvas
 * is server-paged and returned as-is.
 */
class Webtoons : HttpSource() {
    init { HostLock.verify() }

    override val name = "Webtoons.com"
    override val baseUrl = "https://www.webtoons.com"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set(
            "User-Agent",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
        )
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    private suspend fun fetchBody(url: String): String {
        val response = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry()
        } catch (e: Exception) {
            throw IOException("HTTP gagal: ${e.message} — $url", e)
        }
        response.use {
            if (!it.isSuccessful) throw IOException("HTTP ${it.code} — $url")
            val body = it.body.string()
            if (body.isBlank()) throw IOException("Respons kosong — $url")
            return body
        }
    }

    private suspend fun fetchDocument(url: String): Document =
        Jsoup.parse(fetchBody(url), url)

    override suspend fun getPopularManga(page: Int): MangasPage =
        fetchCards("$baseUrl/id/ranking/popular", page, true)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        fetchCards("$baseUrl/id/originals?sortOrder=UPDATE", page, true)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        // Checklist 31 Dec 2026: genre situs satu per
        // judul, multi = gabungan/OR daftar tiap genre.
        var type = "original"
        var genres = emptyList<String>()
        var sort = "MANA"
        filters.forEach { filter ->
            when (filter) {
                is TypeFilter -> type = filter.value
                is SortFilter -> sort = filter.value
                is GenreGroup -> genres = filter.values
                else -> Unit
            }
        }
        if (query.isNotBlank()) {
            if (genres.isNotEmpty()) {
                throw IOException(
                    "Kosongkan pencarian untuk memakai filter genre",
                )
            }
            val url = "$baseUrl/id/search".toHttpUrl().newBuilder()
                .addQueryParameter("keyword", query.trim()).build().toString()
            return fetchCards(url, page, false)
        }
        if (genres.size > 12) {
            throw IOException("Maksimal 12 genre sekaligus")
        }
        if (type == "canvas") {
            val targets = genres.ifEmpty { listOf("") }
            val mangas = mutableListOf<SManga>()
            var hasNext = false
            for (genre in targets) {
                val url = "$baseUrl/id/canvas/list".toHttpUrl().newBuilder()
                    .addQueryParameter(
                        "genreTab",
                        genre.ifEmpty { "ALL" }.uppercase(Locale.ROOT),
                    )
                    .addQueryParameter("sortOrder", sort)
                    .addQueryParameter("page", page.toString())
                    .build().toString()
                val result = fetchCards(url, page, false, serverPaged = true)
                mangas += result.mangas
                if (result.hasNextPage) hasNext = true
            }
            val deduped = mangas.distinctBy { it.url }
            return MangasPage(deduped, deduped.isNotEmpty() && hasNext)
        }
        if (genres.isEmpty()) {
            return fetchCards(
                "$baseUrl/id/originals/complete?sortOrder=$sort",
                page,
                false,
            )
        }
        // Original: daftar genre satu halaman penuh; gabung
        // semua, dedup, lalu slice lokal.
        val all = mutableListOf<SManga>()
        for (genre in genres) {
            all += fetchAllCards("$baseUrl/id/genres/$genre?sortOrder=$sort")
        }
        val deduped = all.distinctBy { it.url }
        val slice = deduped.drop((page - 1) * PAGE_SIZE).take(PAGE_SIZE)
        return MangasPage(slice, page * PAGE_SIZE < deduped.size)
    }

    private suspend fun fetchAllCards(url: String): List<SManga> {
        val doc = fetchDocument(url)
        return doc.select("a[data-title-no], a.challenge_item").mapNotNull { card ->
            val href = card.absUrl("href").ifBlank { card.attr("href") }
            if (!href.contains("title_no=")) return@mapNotNull null
            val title = card.selectFirst(".info_text .title, .title, p.subj")?.text()?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: card.selectFirst("img")?.attr("alt")?.trim()
            if (title.isNullOrBlank()) return@mapNotNull null
            SManga.create().apply {
                this.url = pathOf(href)
                this.title = title
                thumbnail_url = card.selectFirst("img")?.attr("abs:src")
                    ?.takeIf { it.startsWith("http") }
                genre = card.selectFirst(".info_text .genre, .genre, p.genre")?.text()?.trim()
                initialized = false
            }
        }.distinctBy { it.url }
    }

    private suspend fun fetchCards(
        url: String,
        page: Int,
        emptyIsError: Boolean,
        serverPaged: Boolean = false,
    ): MangasPage {
        val doc = fetchDocument(url)
        val items = doc.select("a[data-title-no], a.challenge_item").mapNotNull { card ->
            val href = card.absUrl("href").ifBlank { card.attr("href") }
            if (!href.contains("title_no=")) return@mapNotNull null
            val title = card.selectFirst(".info_text .title, .title, p.subj")?.text()?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: card.selectFirst("img")?.attr("alt")?.trim()
            if (title.isNullOrBlank()) return@mapNotNull null
            SManga.create().apply {
                this.url = pathOf(href)
                this.title = title
                thumbnail_url = card.selectFirst("img")?.attr("abs:src")
                    ?.takeIf { it.startsWith("http") }
                genre = card.selectFirst(".info_text .genre, .genre, p.genre")?.text()?.trim()
                initialized = false
            }
        }.distinctBy { it.url }
        if (items.isEmpty() && emptyIsError) throw IOException("Tidak ada judul ditemukan — $url")
        if (serverPaged) {
            val hasNext = doc.select(".paginate a[href*=page=]").isNotEmpty() &&
                items.isNotEmpty()
            return MangasPage(items, hasNext)
        }
        val slice = items.drop((page - 1) * PAGE_SIZE).take(PAGE_SIZE)
        return MangasPage(slice, page * PAGE_SIZE < items.size)
    }

    private fun pathOf(href: String): String = runCatching {
        val uri = URI(href.trim())
        uri.rawPath.ifBlank { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")
    }.getOrDefault(href.trim().removePrefix(baseUrl))

    private fun titleNoOf(url: String): String? =
        TITLE_NO_REGEX.find(url)?.groupValues?.get(1)

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val url = getMangaUrl(manga)
        val details = if (fetchDetails) parseDetails(fetchDocument(url), manga) else manga
        val list = if (fetchChapters) parseChapters(manga) else chapters
        return SMangaUpdate(details, list)
    }

    private fun parseDetails(doc: Document, manga: SManga): SManga {
        val title = doc.selectFirst("h1.subj")?.text()?.trim()
        if (title.isNullOrBlank()) throw IOException("Judul tidak ditemukan — ${doc.location()}")
        val author = doc.selectFirst(".author_area")?.text()?.trim()
            ?.replace("Informasi Kreator", "")?.trim()?.takeIf { it.isNotBlank() }
        val genre = doc.select("h2.genre").map { it.text().trim() }
            .filter { it.isNotBlank() }.distinct()
        val dayInfo = doc.selectFirst("p.day_info")?.text()?.trim()
        return SManga.create().apply {
            url = manga.url
            this.title = title
            thumbnail_url = doc.selectFirst("meta[property=og:image]")?.attr("content")?.trim()
                ?.takeIf { it.startsWith("http") } ?: manga.thumbnail_url
            this.author = author
            description = doc.selectFirst("p.summary")?.text()?.trim()
                ?.takeIf { it.isNotBlank() }
            this.genre = genre.joinToString().takeIf { it.isNotBlank() }
            status = if (dayInfo?.contains("complete", true) == true ||
                dayInfo?.contains("tamat", true) == true
            ) {
                SManga.COMPLETED
            } else {
                SManga.ONGOING
            }
            initialized = true
        }
    }

    private suspend fun parseChapters(manga: SManga): List<SChapter> {
        val titleNo = titleNoOf(manga.url)
            ?: throw IOException("title_no tidak ditemukan — ${manga.url}")
        val isCanvas = manga.url.contains("/canvas/")
        val kind = if (isCanvas) "canvas" else "webtoon"
        val body = fetchBody(
            "https://m.webtoons.com/api/v1/$kind/$titleNo/episodes?pageSize=99999",
        )
        val json = JSONObject(body)
        val episodes = json.optJSONObject("result")?.optJSONArray("episodeList")
            ?: throw IOException("Daftar episode tidak ditemukan — ${manga.url}")
        val list = (0 until episodes.length()).mapNotNull { i ->
            val ep = episodes.optJSONObject(i) ?: return@mapNotNull null
            val viewerLink = ep.optText("viewerLink").orEmpty()
            val episodeNo = ep.optInt("episodeNo", -1)
            if (viewerLink.isBlank() || episodeNo < 0) return@mapNotNull null
            SChapter.create().apply {
                url = pathOf(
                    if (viewerLink.startsWith("http")) viewerLink else baseUrl + viewerLink,
                )
                val epTitle = ep.optText("episodeTitle").orEmpty().trim()
                name = if (epTitle.isNotBlank()) "#$episodeNo $epTitle" else "Episode $episodeNo"
                chapter_number = episodeNo.toFloat()
                date_upload = ep.optLong("exposureDateMillis", 0L)
            }
        }.reversed() // API ascending, host expects descending
        if (list.isEmpty()) throw IOException("Tidak ada episode ditemukan — ${manga.url}")
        return list
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter)
        val doc = fetchDocument(url)
        val images = doc.select("#_imageList img._images").mapNotNull { img ->
            val src = img.attr("abs:data-url").ifBlank { img.attr("abs:src") }
            src.takeIf { it.startsWith("http") && "_warning" !in it }
        }
        if (images.isEmpty()) throw IOException("Tidak ada halaman gambar — $url")
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String =
        if (manga.url.startsWith("http")) manga.url else baseUrl + manga.url

    override fun getChapterUrl(chapter: SChapter): String =
        if (chapter.url.startsWith("http")) chapter.url else baseUrl + chapter.url

    override fun getFilterList(): FilterList = FilterList(
        Filter.Header(
            "Genre tercentang digabung (OR); satu judul " +
                "satu genre di katalog situs. Kosongkan " +
                "pencarian untuk memakai filter genre",
        ),
        TypeFilter(),
        SortFilter(),
        Filter.Separator(),
        GenreGroup(),
    )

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
            "Drama" to "drama", "Fantasi" to "fantasy", "Romantis Fantasi" to "romantic_fantasy",
            "Komedi" to "comedy", "Aksi" to "action", "Slice of Life" to "slice_of_life",
            "Romansa" to "romance", "Thriller" to "thriller", "Horor" to "horror",
            "Lokal" to "local", "Web Novel" to "web_novel",
        ),
    )

    private class TypeFilter : Filter.Select<String>(
        "Tipe",
        arrayOf("Original", "Canvas"),
    ) {
        val value: String get() = arrayOf("original", "canvas")[state]
    }

    private class SortFilter : Filter.Select<String>(
        "Urutan",
        arrayOf("Popularitas", "Like", "Terbaru"),
    ) {
        val value: String get() = arrayOf("MANA", "LIKEIT", "UPDATE")[state]
    }

    private companion object {
        const val PAGE_SIZE = 30
        val TITLE_NO_REGEX = Regex("""title_no=(\d+)""")
    }
}
