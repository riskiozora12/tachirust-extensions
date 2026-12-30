package eu.kanade.tachiyomi.multisrc.danbooru

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Headers
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Danbooru (https://danbooru.donmai.us) dedicated parser, 28 Dec 2026.
 *
 * The all-languages batch pointed the module at the generic engine.
 * Danbooru is an image board: a post IS the chapter (one picture),
 * there are no chapter anchors, so detail showed "0 bab / Tidak ada
 * bab yang ditemukan" (user screenshot 28 Dec 2026).
 *
 * Routes (canonical Danbooru, HTML because listing/detail already
 * parsed on the user's phone through the generic engine; the site
 * is Cloudflare-challenged from the VM, so no live VM proof):
 *  - Popular: /posts?tags=order:score&page=N
 *  - Latest:  /posts?page=N
 *  - Search:  /posts?tags=<query>&page=N (plain words become one
 *    underscore tag, tag syntax with : or _ is passed through)
 *  - Cards: article.post-preview, a.post-preview-link href
 *    /posts/<id>, img alt = title, img src = preview cover,
 *    data-tags = genre tags.
 *  - Detail: /posts/<id>, tag lists a.search-tag (artist /
 *    character / copyright / general), #post-information lines,
 *    og:image cover. One post = one chapter "Post (1 picture)".
 *  - Reader: img#image data-large-file-url (original), falling
 *    back to data-file-url then src (sample). Video posts throw an
 *    honest error instead of a broken page.
 *
 * No UA override: the app default UA must match the WebView UA or
 * Cloudflare clearance solved in WebView is rejected (Borat Scans
 * lesson). One request per screen, no probing burst.
 * versionId = 2, host-locked, own icon.
 */
open class DanbooruSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Danbooru"
    override val baseUrl = "https://danbooru.donmai.us"
    override val lang = "all"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override fun getFilterList(): FilterList = FilterList()

    override suspend fun getPopularManga(page: Int): MangasPage =
        listPage("order:score", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listPage(null, page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return getLatestUpdates(page)
        // Plain words ("hatsune miku") are one Danbooru tag;
        // anything already using tag syntax passes through as-is.
        val tags = if (trimmed.contains(':') || trimmed.contains('_')) {
            trimmed
        } else {
            trimmed.replace(Regex("\\s+"), "_")
        }
        return listPage(tags, page)
    }

    private suspend fun listPage(tags: String?, page: Int): MangasPage {
        val url = buildString {
            append(baseUrl).append("/posts?page=").append(page)
            if (!tags.isNullOrBlank()) {
                append("&tags=").append(URLEncoder.encode(tags, "UTF-8"))
            }
        }
        val doc = fetchDocument(url)
        val mangas = parseCards(doc)
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException(
                    "Tidak ada hasil / no results — $name: $url",
                )
            }
            return MangasPage(emptyList(), false)
        }
        val hasNext = doc.selectFirst(
            "a[rel=next], .paginator-next, a.next",
        ) != null || mangas.size >= PAGE_SIZE
        return MangasPage(mangas, hasNext)
    }

    private fun parseCards(doc: Document): List<SManga> =
        doc.select("article.post-preview").mapNotNull { article ->
            val link = article.selectFirst(
                "a.post-preview-link[href*=/posts/]",
            ) ?: return@mapNotNull null
            val id = POST_ID_REGEX.find(link.attr("href"))
                ?.groupValues?.get(1) ?: return@mapNotNull null
            val img = link.selectFirst("img")
            val title = img?.attr("alt")?.trim()?.ifBlank { null }
                ?: "Post #$id"
            SManga.create().also { manga ->
                manga.title = title
                manga.url = "/posts/$id"
                manga.thumbnail_url = img?.attr("src")
                    ?.takeIf { it.startsWith("http") }
                manga.genre = article.attr("data-tags")
                    .split(" ")
                    .filter { it.isNotBlank() }
                    .take(20)
                    .joinToString { it.replace('_', ' ') }
                    .ifBlank { null }
            }
        }.distinctBy { it.url }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val isVideo = doc.selectFirst("video#image") != null
        val hasImage = doc.selectFirst("img#image") != null || isVideo
        val details = if (fetchDetails) {
            val artist = tagTexts(doc, ".artist-tag-list")
            val genres = (
                tagTexts(doc, ".character-tag-list") +
                    tagTexts(doc, ".copyright-tag-list") +
                    tagTexts(doc, ".general-tag-list")
                ).distinct().take(30)
            val info = doc.select("#post-information li")
                .map { it.text().trim() }
                .filter { it.isNotBlank() }
                .joinToString("\n")
            SManga.create().also { created ->
                created.url = manga.url
                created.title = manga.title
                created.author = artist.joinToString()
                    .ifBlank { null }
                created.genre = genres.joinToString()
                    .ifBlank { manga.genre }
                created.description = info.ifBlank { null }
                created.thumbnail_url = doc
                    .selectFirst("meta[property=og:image]")
                    ?.attr("content")?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.status = SManga.UNKNOWN
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            if (!hasImage) {
                emptyList()
            } else {
                listOf(
                    SChapter.create().also { chapter ->
                        chapter.url = manga.url
                        chapter.name = if (isVideo) {
                            "Post (video)"
                        } else {
                            "Post (1 picture)"
                        }
                        chapter.chapter_number = 1f
                        chapter.date_upload = parseDate(
                            doc.selectFirst("time[datetime]")
                                ?.attr("datetime"),
                        )
                    },
                )
            }
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    private fun tagTexts(doc: Document, listSelector: String): List<String> =
        doc.select("$listSelector a.search-tag")
            .map { it.text().trim() }
            .filter { it.isNotBlank() }
            .distinct()

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        if (doc.selectFirst("video#image") != null) {
            throw IOException(
                "Post video, buka di WebView / video post, open in " +
                    "WebView: ${baseUrl + chapter.url}",
            )
        }
        val img = doc.selectFirst("img#image")
            ?: throw IOException(
                "Tidak ada gambar / no image — ${chapter.url}",
            )
        val imageUrl = listOf(
            img.attr("data-large-file-url"),
            img.attr("data-file-url"),
            img.attr("src"),
        ).firstOrNull { it.startsWith("http") }
            ?: throw IOException(
                "Tidak ada gambar / no image — ${chapter.url}",
            )
        return listOf(Page(0, baseUrl + chapter.url, imageUrl))
    }

    private fun parseDate(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        for (pattern in DATE_PATTERNS) {
            try {
                return SimpleDateFormat(pattern, Locale.US)
                    .parse(raw)?.time ?: continue
            } catch (e: Exception) {
                // try the next pattern
            }
        }
        return 0L
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        if (body.contains("<title>Just a moment", true) ||
            body.contains("challenge-platform")
        ) {
            throw IOException(
                "Cloudflare challenge — buka situs di WebView dulu / " +
                    "open the site in WebView first: $url",
            )
        }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private const val PAGE_SIZE = 20
        private val POST_ID_REGEX = Regex("""/posts/(\d+)""")
        private val DATE_PATTERNS = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
        )
    }
}
