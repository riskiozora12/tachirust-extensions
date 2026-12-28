package eu.kanade.tachiyomi.extension.id.mangalaytr

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.multisrc.hostlock.optText

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Headers
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Mangalay: old Indonesian Blogger manga blog (2012-2014, SAFE).
 * Not a ZeistManga theme (no Series/Chapter labels), so series are
 * grouped from the Blogger summary feed. Live-tested 27 Dec 2026:
 *  - Feed: GET /feeds/posts/summary?alt=json&max-results=500
 *    (+start-index paging, 244 posts total) with title, alternate
 *    link, published, media$thumbnail
 *  - Posts are chapters: "Worst Chapter 131 Bahasa Indonesia" split
 *    into -page1/-page2 posts, "CLOVER Chapter 39", "Slam Dunk
 *    Chapter 4", plus "List Baca Komik ..." index posts (skipped)
 *  - Reader: chapter post images (blogger.googleusercontent, s1600)
 * Icon: text logo (blog header is plain text, favicon is Blogger's).
 * versionId = 2.
 */
class Mangalay : HttpSource() {
    init { HostLock.verify() }

    override val name = "Mangalay"
    override val baseUrl = "https://mangalay.blogspot.com"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    override fun getFilterList(): FilterList = FilterList()

    private data class Post(
        val series: String,
        val number: Float,
        val part: Int,
        val url: String,
        val published: Long,
        val thumbnail: String?,
    )

    override suspend fun getPopularManga(page: Int): MangasPage {
        val series = seriesList()
            .sortedByDescending { (_, posts) -> posts.size }
        return pageOf(series, page)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val series = seriesList()
            .sortedByDescending { (_, posts) -> posts.maxOf { it.published } }
        return pageOf(series, page)
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val series = seriesList()
            .filter { (name, _) -> query.isBlank() || name.contains(query, true) }
            .sortedByDescending { (_, posts) -> posts.maxOf { it.published } }
        return pageOf(series, page)
    }

    private fun pageOf(series: List<Pair<String, List<Post>>>, page: Int): MangasPage {
        val pageSize = 30
        val from = (page - 1) * pageSize
        if (from >= series.size) return MangasPage(emptyList(), false)
        val slice = series.subList(from, minOf(from + pageSize, series.size))
        val mangas = slice.map { (name, posts) ->
            SManga.create().apply {
                url = "/series/${slug(name)}"
                title = name
                thumbnail_url = posts.firstNotNullOfOrNull { it.thumbnail }
                status = SManga.COMPLETED
            }
        }
        return MangasPage(mangas, from + pageSize < series.size)
    }

    private suspend fun seriesList(): List<Pair<String, List<Post>>> {
        val posts = mutableListOf<Post>()
        var startIndex = 1
        while (startIndex <= 501) {
            val url = "$baseUrl/feeds/posts/summary?alt=json&max-results=500&start-index=$startIndex"
            val feed = apiGet(url).optJSONObject("feed") ?: break
            val entries = feed.optJSONArray("entry") ?: break
            if (entries.length() == 0) break
            for (i in 0 until entries.length()) {
                parsePost(entries.optJSONObject(i) ?: continue)?.let { posts += it }
            }
            if (entries.length() < 100) break
            startIndex += entries.length()
        }
        if (posts.isEmpty()) {
            throw IOException("Feed kosong / empty Blogger feed — $baseUrl/feeds/posts/summary")
        }
        return posts.groupBy { it.series }.map { (name, list) -> name to list }
    }

    private fun parsePost(entry: JSONObject): Post? {
        val title = entry.optJSONObject("title")?.optText("\$t").orEmpty()?.trim().orEmpty()
        if (title.isBlank() || title.startsWith("List Baca", true)) return null
        val links = entry.optJSONArray("link") ?: return null
        var href = ""
        for (j in 0 until links.length()) {
            val link = links.optJSONObject(j) ?: continue
            if (link.optText("rel").orEmpty() == "alternate") href = link.optText("href").orEmpty()
        }
        if (href.isBlank()) return null
        val match = CHAPTER_REGEX.find(title)
        val series: String
        val number: Float
        if (match != null) {
            series = match.groupValues[1].trim()
            number = match.groupValues[2].toFloatOrNull() ?: -1f
        } else {
            // Standalone posts (e.g. "QP (Hiroshi Takahashi)") are their
            // own one-chapter series.
            series = title
            number = 1f
        }
        if (series.isBlank()) return null
        val part = PART_REGEX.find(href)?.groupValues?.get(1)?.toIntOrNull()
            ?: PART_REGEX.find(title)?.groupValues?.get(1)?.toIntOrNull()
            ?: 0
        val thumbnail = entry.optJSONObject("media\$thumbnail")?.optText("url").orEmpty()
            ?.replace("/s72-c/", "/s400/")?.ifBlank { null }
        return Post(
            series = series,
            number = number,
            part = part,
            url = href,
            published = parseIsoDate(entry.optJSONObject("published")?.optText("\$t").orEmpty().orEmpty()),
            thumbnail = thumbnail,
        )
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val slug = manga.url.trimEnd('/').substringAfterLast('/')
        val (seriesName, posts) = seriesList().firstOrNull { slug(it.first) == slug }
            ?: throw IOException("Seri tidak ditemukan / series not found — ${manga.url}")
        val details = if (fetchDetails) {
            SManga.create().apply {
                url = manga.url
                title = seriesName
                thumbnail_url = posts.firstNotNullOfOrNull { it.thumbnail } ?: manga.thumbnail_url
                description = "Arsip Mangalay (blogspot), ${posts.size} post chapter."
                status = SManga.COMPLETED
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            posts.sortedWith(
                compareByDescending<Post> { it.number }.thenByDescending { it.part },
            ).map { post ->
                SChapter.create().also { chapter ->
                    chapter.url = post.url
                    chapter.name = if (post.part > 0) {
                        "Chapter ${formatNumber(post.number)} (Bagian ${post.part})"
                    } else {
                        "Chapter ${formatNumber(post.number)}"
                    }
                    chapter.chapter_number = if (post.part > 0) {
                        post.number + post.part / 10f
                    } else {
                        post.number
                    }
                    chapter.date_upload = post.published
                }
            }.distinctBy { it.url }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter ditemukan / no chapters — ${manga.url}")
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter)
        val html = fetchText(url)
        val doc = Jsoup.parse(html, url)
        val images = doc.select(".post-body img, .entry-content img, .separator img")
            .mapNotNull { img ->
                listOf("src", "data-src")
                    .firstNotNullOfOrNull { attr -> img.absUrl(attr).ifBlank { img.attr(attr) }.ifBlank { null } }
            }
            .filter { it.contains("googleusercontent") }
            .distinct()
        if (images.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — $url")
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        if (chapter.url.startsWith("http")) chapter.url else baseUrl + chapter.url

    private fun formatNumber(number: Float): String =
        if (number % 1f == 0f) number.toInt().toString() else number.toString()

    private fun slug(name: String): String =
        name.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-')

    private suspend fun fetchText(url: String): String = try {
        client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    private suspend fun apiGet(url: String): JSONObject {
        val body = fetchText(url)
        return try {
            JSONObject(body)
        } catch (e: Exception) {
            throw IOException("Respons bukan JSON / non-JSON response — $url", e)
        }
    }

    private fun parseIsoDate(text: String): Long {
        if (text.isBlank()) return 0L
        val formats = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
        )
        for (pattern in formats) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.ROOT).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }.parse(text)?.time
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return 0L
    }

    companion object {
        private val CHAPTER_REGEX = Regex(
            "^(.+?)\\s+Chapter\\s+(\\d+(?:\\.\\d+)?)",
            RegexOption.IGNORE_CASE,
        )
        private val PART_REGEX = Regex("(?:page|bagian)[\\s-]?(\\d+)", RegexOption.IGNORE_CASE)
    }
}
