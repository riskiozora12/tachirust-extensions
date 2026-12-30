package eu.kanade.tachiyomi.multisrc.rule34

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
 * Rule34 (https://rule34.xxx) dedicated parser, 28 Dec 2026.
 *
 * User screenshot: Terbaru CloudflareException while the homepage
 * opened fine in WebView. The installed 1.6.1 module was the generic
 * Madara/MangaThemesia probing engine; rule34.xxx is a Gelbooru
 * image board (footer: "Running Gelbooru Beta 0.2"), a post IS the
 * chapter (one picture), there are no manga, series or chapter anchors
 * for the generic engine to find. The site is Cloudflare/CAPTCHA
 * challenged from the VM and the phone proxy (impit_tls,
 * scrapling_tls and alveria_ringan all 403 "Rule34.xxx CAPTCHA" /
 * "Just a moment..." on 28 Dec 2026), and its JSON API now needs an
 * account key, so this uses the canonical Gelbooru HTML routes and
 * the clearance the user solves in WebView:
 *  - Popular: index.php?page=post&s=list&tags=sort:score&pid=N
 *  - Latest:  index.php?page=post&s=list&tags=all&pid=N
 *  - Search:  same with tags=<query> (plain words become one
 *    underscore tag, tag syntax with : or _ passes through, so
 *    "hatsune_miku vocaloid" still searches two tags)
 *  - pid is a post offset, 42 posts per Gelbooru page.
 *  - Cards: span.thumb a[href*=s=view&id=], img alt/title is the
 *    tag list, img src is the thumbnail cover.
 *  - Detail: index.php?page=post&s=view&id=<id>, tag sidebar
 *    li.tag-type-* (artist/character/copyright/general), stats
 *    list, img#image. One post = one chapter "Post (1 picture)".
 *  - Reader: "Original image" link when present, else img#image
 *    src. Video posts throw an honest error.
 *
 * No UA override: the app default UA must match the WebView UA or
 * Cloudflare clearance solved in WebView is rejected (Borat Scans
 * lesson). One request per screen, no probing burst.
 * versionId = 2, host-locked, own icon.
 */
open class Rule34Source : HttpSource() {
    init { HostLock.verify() }

    override val name = "Rule34"
    override val baseUrl = "https://rule34.xxx"
    override val lang = "all"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override fun getFilterList(): FilterList = FilterList()

    override suspend fun getPopularManga(page: Int): MangasPage =
        listPage("sort:score", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listPage("all", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return getLatestUpdates(page)
        // Plain words ("hatsune miku") are one Gelbooru tag;
        // anything already using tag syntax passes through as-is,
        // where spaces separate multiple tags.
        val tags = if (trimmed.contains(':') || trimmed.contains('_')) {
            trimmed
        } else {
            trimmed.replace(Regex("\\s+"), "_")
        }
        return listPage(tags, page)
    }

    private suspend fun listPage(tags: String, page: Int): MangasPage {
        val pid = (page - 1) * PAGE_SIZE
        val url = "$baseUrl/index.php?page=post&s=list" +
            "&tags=" + URLEncoder.encode(tags, "UTF-8") +
            "&pid=" + pid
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
        val hasNext = mangas.size >= PAGE_SIZE ||
            doc.select("#paginator a[href*=pid=]").any { link ->
                val nextPid = PID_REGEX.find(link.attr("href"))
                    ?.groupValues?.get(1)?.toIntOrNull() ?: 0
                nextPid > pid
            }
        return MangasPage(mangas, hasNext)
    }

    private fun parseCards(doc: Document): List<SManga> =
        doc.select("span.thumb").mapNotNull { thumb ->
            val link = thumb.selectFirst("a[href*=s=view]")
                ?: return@mapNotNull null
            val id = ID_REGEX.find(link.attr("href"))
                ?.groupValues?.get(1) ?: return@mapNotNull null
            val img = link.selectFirst("img")
            val tags = listOf(
                img?.attr("alt").orEmpty(),
                img?.attr("title").orEmpty(),
            ).firstOrNull { it.isNotBlank() }
                ?.split(Regex("\\s+"))
                ?.filter { it.isNotBlank() }
                .orEmpty()
            SManga.create().also { manga ->
                manga.title = tags.take(6)
                    .joinToString(" ") { it.replace('_', ' ') }
                    .ifBlank { "Post #$id" }
                manga.url = "/index.php?page=post&s=view&id=$id"
                manga.thumbnail_url = img?.attr("src")
                    ?.takeIf { it.startsWith("http") }
                manga.genre = tags.take(20)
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
        val isVideo = doc.selectFirst("video#image, video") != null &&
            doc.selectFirst("img#image") == null
        val hasMedia = doc.selectFirst("img#image") != null || isVideo
        val details = if (fetchDetails) {
            val artist = tagTexts(doc, "tag-type-artist")
            val genres = (
                tagTexts(doc, "tag-type-character") +
                    tagTexts(doc, "tag-type-copyright") +
                    tagTexts(doc, "tag-type-general") +
                    tagTexts(doc, "tag-type-metadata")
                ).distinct().take(30)
            val stats = doc.select("#stats li, .sidebar li")
                .map { it.text().trim() }
                .filter {
                    it.startsWith("Id:") || it.startsWith("Posted:") ||
                        it.startsWith("Rating:") ||
                        it.startsWith("Score:") ||
                        it.startsWith("Size:") ||
                        it.startsWith("Source:")
                }
                .distinct()
                .joinToString("\n")
            SManga.create().also { created ->
                created.url = manga.url
                created.title = manga.title
                created.author = artist.joinToString()
                    .ifBlank { null }
                created.genre = genres.joinToString()
                    .ifBlank { manga.genre }
                created.description = stats.ifBlank { null }
                created.thumbnail_url = doc.selectFirst("img#image")
                    ?.attr("src")?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.status = SManga.UNKNOWN
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            if (!hasMedia) {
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
                        chapter.date_upload = parsePostedDate(doc)
                    },
                )
            }
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    private fun tagTexts(doc: Document, typeClass: String): List<String> =
        doc.select("li.$typeClass a")
            .filter { it.attr("href").contains("s=list") }
            .map { it.text().trim() }
            .filter { it.isNotBlank() && it != "?" }
            .distinct()

    private fun parsePostedDate(doc: Document): Long {
        val line = doc.select("#stats li, .sidebar li")
            .map { it.text().trim() }
            .firstOrNull { it.startsWith("Posted:") }
            ?: return 0L
        val raw = line.removePrefix("Posted:").trim()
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

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        val img = doc.selectFirst("img#image")
        if (img == null && doc.selectFirst("video") != null) {
            throw IOException(
                "Post video, buka di WebView / video post, open in " +
                    "WebView: ${baseUrl + chapter.url}",
            )
        }
        val original = doc.select("a[href]")
            .firstOrNull {
                it.text().trim().equals("Original image", true)
            }
            ?.attr("href")?.takeIf { it.startsWith("http") }
        val imageUrl = original
            ?: img?.attr("src")?.takeIf { it.startsWith("http") }
            ?: throw IOException(
                "Tidak ada gambar / no image — ${chapter.url}",
            )
        return listOf(Page(0, baseUrl + chapter.url, imageUrl))
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        if (body.contains("<title>Just a moment", true) ||
            body.contains("challenge-platform") ||
            body.contains("Rule34.xxx CAPTCHA")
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
        private const val PAGE_SIZE = 42
        private val ID_REGEX = Regex("""[?&]id=(\d+)""")
        private val PID_REGEX = Regex("""[?&]pid=(\d+)""")
        private val DATE_PATTERNS = listOf(
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd HH:mm",
            "yyyy-MM-dd",
        )
    }
}
