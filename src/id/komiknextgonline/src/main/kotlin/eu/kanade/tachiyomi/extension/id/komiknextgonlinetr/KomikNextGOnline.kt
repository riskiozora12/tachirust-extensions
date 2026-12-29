package eu.kanade.tachiyomi.extension.id.komiknextgonlinetr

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
import org.jsoup.Jsoup
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Komik Next G Online: WordPress (Toocheke child theme) children's comics,
 * live-tested 27 Dec 2026. Each "comic" post is a one-shot whose pages are
 * the size-full images in the post content, so a manga has one chapter
 * (itself). Listing/search/tag via WP REST:
 *  GET /wp-json/wp/v2/comic?per_page&page&search&comic_tags&_embed=wp:featuredmedia
 * Detail/reader parse the post HTML (/comic/{slug}/, img.size-full).
 * Tag IDs from /wp-json/wp/v2/comic_tags. versionId = 2.
 * Own extension + site logo icon (cropped-1-05-192x192.png).
 */
class KomikNextGOnline : HttpSource() {
    init { HostLock.verify() }

    override val name = "Komik Next G Online"
    override val baseUrl = "https://komiknextgonline.com"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    private class TagFilter : Filter.Select<String>("Tema", TAG_NAMES) {
        val value: Int get() = TAG_IDS[state]
    }

    override fun getFilterList(): FilterList = FilterList(TagFilter())

    override suspend fun getPopularManga(page: Int): MangasPage =
        browse(page, "", 0, orderBy = "comment_count")
    override suspend fun getLatestUpdates(page: Int): MangasPage = browse(page, "", 0)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        var tag = 0
        filters.forEach { if (it is TagFilter) tag = it.value }
        return browse(page, query, tag)
    }

    private suspend fun browse(
        page: Int,
        query: String,
        tag: Int,
        orderBy: String = "modified",
    ): MangasPage {
        val builder = "$baseUrl/wp-json/wp/v2/comic".toHttpUrl().newBuilder()
            .addQueryParameter("per_page", "30")
            .addQueryParameter("page", page.toString())
            .addQueryParameter("_embed", "wp:featuredmedia,wp:term")
            .addQueryParameter("orderby", orderBy)
            .addQueryParameter("order", "desc")
        if (query.isNotBlank()) builder.addQueryParameter("search", query)
        if (tag > 0) builder.addQueryParameter("comic_tags", tag.toString())
        val body = fetchBody(builder.build().toString())
        val array = try {
            JSONArray(body)
        } catch (e: Exception) {
            throw IOException("Respons bukan JSON array — $name", e)
        }
        val mangas = (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            val slug = item.optText("slug").orEmpty()
            val title = item.optJSONObject("title")?.optText("rendered").orEmpty()
                ?.let { Jsoup.parse(it).text() }.orEmpty()
            if (slug.isBlank() || title.isBlank()) return@mapNotNull null
            SManga.create().apply {
                url = "/comic/$slug/"
                this.title = title
                thumbnail_url = item.optJSONObject("_embedded")
                    ?.optJSONArray("wp:featuredmedia")?.optJSONObject(0)
                    ?.optText("source_url").orEmpty()?.ifBlank { null }
                genre = item.optJSONObject("_embedded")
                    ?.optJSONArray("wp:term")?.let { groups ->
                        (0 until groups.length()).flatMap { g ->
                            val terms = groups.optJSONArray(g)
                            if (terms == null) {
                                emptyList()
                            } else {
                                (0 until terms.length()).mapNotNull { t ->
                                    terms.optJSONObject(t)?.optText("name")
                                }
                            }
                        }
                    }?.distinct()?.joinToString()?.ifBlank { null }
                status = SManga.UNKNOWN
            }
        }
        if (mangas.isEmpty() && page == 1 && query.isBlank()) {
            throw IOException("Tidak ada komik ditemukan / no manga found — $name")
        }
        return MangasPage(mangas, mangas.isNotEmpty() && array.length() >= 30)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = Jsoup.parse(fetchBody(baseUrl + manga.url), baseUrl + manga.url)
        val details = if (fetchDetails) {
            SManga.create().apply {
                url = manga.url
                title = doc.selectFirst("h1")?.text()?.trim()?.ifBlank { null }
                    ?: manga.title
                thumbnail_url = doc.selectFirst("meta[property=og:image]")
                    ?.attr("content")?.ifBlank { null } ?: manga.thumbnail_url
                description = doc.selectFirst("meta[name=description]")
                    ?.attr("content")?.trim()?.ifBlank { null }
                genre = doc.select("a[href*=/comic_tags/], a[href*=/tag/]")
                    .map { it.text().trim() }.filter { it.isNotBlank() }
                    .distinct().joinToString().ifBlank { null }
                status = SManga.UNKNOWN
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            listOf(
                SChapter.create().apply {
                    url = manga.url
                    name = "Baca Komik"
                    chapter_number = 1f
                    date_upload = parseDate(
                        doc.selectFirst("meta[property=article:published_time]")
                            ?.attr("content").orEmpty(),
                    )
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = Jsoup.parse(fetchBody(baseUrl + chapter.url), baseUrl + chapter.url)
        var urls = doc.select("img.size-full").mapNotNull {
            it.attr("abs:src").ifBlank { null }
        }.distinct()
        if (urls.isEmpty()) {
            urls = doc.select(".single-comic-wrapper img, .entry-content img")
                .mapNotNull { it.attr("abs:src").ifBlank { null } }
                .filter { !it.contains("logo", true) }
                .distinct()
        }
        if (urls.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        return urls.mapIndexed { index, imageUrl ->
            Page(index, getChapterUrl(chapter), imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchBody(url: String): String = try {
        client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    private fun parseDate(text: String): Long {
        if (text.isBlank()) return 0L
        val formats = listOf(
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd",
        )
        for (pattern in formats) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.ROOT).apply {
                    timeZone = TimeZone.getTimeZone("Asia/Jakarta")
                }.parse(text)?.time
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return 0L
    }

    companion object {
        private val TAG_NAMES = arrayOf(
            "Semua", "Horor", "Islami", "Keluarga", "Pendidikan", "Persahabatan",
        )
        private val TAG_IDS = intArrayOf(0, 1163, 1161, 1271, 1167, 1168)
    }
}
