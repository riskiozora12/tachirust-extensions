package eu.kanade.tachiyomi.extension.id.bacakomikpicstr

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
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * BacaKomik.pics, WordPress custom (hello-elementor), live-tested 27 Dec 2026
 * via public WP REST:
 *  - GET /wp-json/wp/v2/komik_series?per_page=30&page=N&orderby=modified&_embed=wp:featuredmedia
 *  - search: same endpoint with &search=
 *  - popular: /komik-populer/ HTML cards a.card (REST has no view ordering)
 *  - chapters: /wp-json/wp/v2/komik_chapter?search={title}, slug is
 *    {seriesSlug}-chapter-N; reader images are in chapter content.rendered.
 * Own extension + site logo icon.
 */
class BacaKomikPics : HttpSource() {
    init { HostLock.verify() }

    override val name = "BacaKomik.pics"
    override val baseUrl = "https://bacakomik.pics"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    private class GenreFilter : Filter.Select<String>(
        "Genre",
        arrayOf("Semua", "Action", "Adventure", "Comedy", "Drama", "Ecchi",
            "Fantasy", "Harem", "Historical", "Horror", "Isekai", "Josei",
            "Magic", "Martial Arts", "Mature", "Mystery", "Psychological",
            "Romance", "School Life", "Sci-Fi", "Seinen", "Shoujo",
            "Shounen", "Slice of Life", "Sports", "Supernatural",
            "Thriller", "Tragedy", "Yuri"),
    ) {
        val value: String get() = if (state == 0) "" else values[state]
    }

    override fun getFilterList(): FilterList = FilterList(GenreFilter())

    override suspend fun getPopularManga(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val body = fetchText("$baseUrl/komik-populer/")
        val doc = Jsoup.parse(body, baseUrl)
        val mangas = doc.select("a.card[href*=/series/]").mapNotNull { card ->
            val href = card.absUrl("href")
            SManga.create().apply {
                url = href.removePrefix(baseUrl)
                title = card.selectFirst(".card-title")?.text()?.trim()?.ifBlank { null }
                    ?: return@mapNotNull null
                thumbnail_url = card.selectFirst("img")?.attr("src")?.ifBlank { null }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty()) throw IOException("Daftar kosong / empty list — $baseUrl/komik-populer/")
        return MangasPage(mangas, false)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage = restList(page, "")

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val genre = filters.filterIsInstance<GenreFilter>()
            .firstOrNull()?.value.orEmpty()
        val term = listOf(query.trim(), genre)
            .filter { it.isNotBlank() }.joinToString(" ")
        return restList(page, term)
    }

    private suspend fun restList(page: Int, query: String): MangasPage {
        val url = "$baseUrl/wp-json/wp/v2/komik_series".toHttpUrl().newBuilder()
            .addQueryParameter("per_page", "30")
            .addQueryParameter("page", page.toString())
            .addQueryParameter("orderby", "modified")
            .addQueryParameter("order", "desc")
            .addQueryParameter("_embed", "wp:featuredmedia")
            .apply { if (query.isNotBlank()) addQueryParameter("search", query) }
            .build().toString()
        val array = JSONArray(fetchText(url))
        val mangas = (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            val slug = item.optText("slug").orEmpty()
            if (slug.isBlank()) return@mapNotNull null
            SManga.create().apply {
                this.url = "/series/$slug/"
                title = Jsoup.parse(item.optJSONObject("title")?.optText("rendered").orEmpty() ?: slug)
                    .text().trim()
                thumbnail_url = featuredImage(item)
            }
        }
        if (mangas.isEmpty() && page == 1 && query.isBlank()) {
            throw IOException("Daftar kosong / empty list — $url")
        }
        return MangasPage(mangas, mangas.isNotEmpty() && array.length() >= 30)
    }

    private fun featuredImage(item: JSONObject): String? {
        val media = item.optJSONObject("_embedded")
            ?.optJSONArray("wp:featuredmedia")?.optJSONObject(0) ?: return null
        return media.optText("source_url").orEmpty().ifBlank { null }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val slug = manga.url.trimEnd('/').substringAfterLast('/')
        val url = "$baseUrl/wp-json/wp/v2/komik_series".toHttpUrl().newBuilder()
            .addQueryParameter("slug", slug)
            .addQueryParameter("_embed", "wp:featuredmedia")
            .build().toString()
        val item = JSONArray(fetchText(url)).optJSONObject(0)
            ?: throw IOException("Detail tidak ditemukan / not found — ${manga.url}")
        val title = Jsoup.parse(item.optJSONObject("title")?.optText("rendered").orEmpty() ?: manga.title)
            .text().trim()
        val content = Jsoup.parse(item.optJSONObject("content")?.optText("rendered").orEmpty() ?: "")
            .text()
        fun field(label: String): String? =
            Regex("""$label\s*:\s*(.+?)(?=(?:Alternatif|Author|Status|Sinopsis)\s*:|$)""")
                .find(content)?.groupValues?.get(1)?.trim()?.ifBlank { null }
        val details = if (fetchDetails) {
            SManga.create().apply {
                this.url = manga.url
                this.title = title
                thumbnail_url = featuredImage(item) ?: manga.thumbnail_url
                author = field("Author")
                description = listOfNotNull(
                    field("Sinopsis"),
                    field("Alternatif")?.let { "Judul alternatif: $it" },
                ).joinToString("\n\n").ifBlank { null }
                val classes = item.optJSONArray("class_list") ?: JSONArray()
                genre = (0 until classes.length()).mapNotNull { i ->
                    classes.optText(i).orEmpty().takeIf { it.startsWith("genre-") }
                        ?.removePrefix("genre-")?.replace('-', ' ')
                        ?.replaceFirstChar { it.uppercase() }
                }.joinToString().ifBlank { null }
                status = parseStatus(field("Status") ?: "")
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val searchUrl = "$baseUrl/wp-json/wp/v2/komik_chapter".toHttpUrl().newBuilder()
                .addQueryParameter("per_page", "100")
                .addQueryParameter("search", title)
                .addQueryParameter("orderby", "date")
                .addQueryParameter("order", "desc")
                .build().toString()
            val array = JSONArray(fetchText(searchUrl))
            (0 until array.length()).mapNotNull { i ->
                val ch = array.optJSONObject(i) ?: return@mapNotNull null
                val chapterSlug = ch.optText("slug").orEmpty()
                if (!chapterSlug.startsWith("$slug-chapter")) return@mapNotNull null
                SChapter.create().apply {
                    this.url = "/chapter/$chapterSlug/"
                    name = Jsoup.parse(ch.optJSONObject("title")?.optText("rendered").orEmpty() ?: "")
                        .text().trim().ifBlank { "Chapter" }
                    chapter_number = Regex("""chapter-(\d+(?:\.\d+)?)""")
                        .find(chapterSlug)?.groupValues?.get(1)?.toFloatOrNull() ?: -1f
                    date_upload = parseDate(ch.optText("date").orEmpty())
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
        val slug = chapter.url.trimEnd('/').substringAfterLast('/')
        val url = "$baseUrl/wp-json/wp/v2/komik_chapter".toHttpUrl().newBuilder()
            .addQueryParameter("slug", slug)
            .build().toString()
        val item = JSONArray(fetchText(url)).optJSONObject(0)
            ?: throw IOException("Chapter tidak ditemukan / not found — ${chapter.url}")
        val html = item.optJSONObject("content")?.optText("rendered").orEmpty() ?: ""
        val urls = Jsoup.parse(html).select("img").mapNotNull { img ->
            img.attr("data-src").ifBlank { img.attr("src") }.ifBlank { null }
        }.distinct()
        if (urls.isEmpty()) throw IOException("Tidak ada halaman gambar / no pages — ${chapter.url}")
        return urls.mapIndexed { index, imageUrl -> Page(index, getChapterUrl(chapter), imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchText(url: String): String = try {
        client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    private fun parseStatus(text: String): Int = when {
        text.contains("ongoing", true) -> SManga.ONGOING
        text.contains("complet", true) -> SManga.COMPLETED
        text.contains("hiatus", true) -> SManga.ON_HIATUS
        else -> SManga.UNKNOWN
    }

    private fun parseDate(text: String): Long = try {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).parse(text)?.time ?: 0L
    } catch (e: Exception) {
        0L
    }
}
