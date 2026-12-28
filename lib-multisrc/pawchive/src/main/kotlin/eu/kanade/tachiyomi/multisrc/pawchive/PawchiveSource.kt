package eu.kanade.tachiyomi.multisrc.pawchive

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
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import okhttp3.Headers
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Pawchive (https://pawchive.pw) dedicated parser, 28 Dec 2026.
 *
 * The module used the generic engine, which probes Madara /
 * MangaThemesia listing URLs, so Terbaru showed "no titles parsed"
 * (user screenshot 28 Dec 2026). pawchive.pw is an SPA backed by
 * its own JSON API (Kemono-family), verified live the same day via
 * curl through the phone proxy (VM egress times out on this host):
 *  - Every API call sends the site's own "Accept: text/css" header,
 *    same as its sibling Coomer.
 *  - Latest: GET /api/v1/posts?o=<offset> -> bare JSON array,
 *    50 posts/page. There is NO popular endpoint (the popular
 *    route answers 404), so Popular = Latest.
 *  - Search: GET /api/v1/posts?q=<query>&o=<offset> (post content).
 *  - Creator: /api/v1/{service}/user/{id}/profile -> name,
 *    public_id; /posts?o=<offset> -> bare array, 50 posts/page;
 *    /post/{postId} -> file + attachments, each with its own
 *    image server + path for the reader.
 *  - Covers: <baseUrl>/icons/{service}/{id} (verified
 *    200 image/webp). Reader images: <server>/data<path>?f=<name>
 *    (verified 200 image/jpeg).
 * Creator = manga, post = chapter (image posts only; a video/PDF
 * -only post would have no pages). Post feeds carry only the
 * numeric creator id, so list titles are resolved from each
 * creator's profile, fetched concurrently; a failed profile falls
 * back to the id instead of failing the whole list. The
 * creators list endpoint (5.6 MB) is deliberately NOT used: too
 * heavy for the phone. No desktop UA override: the app/WebView
 * mobile UA stays. versionId = 2, host-locked, own icon.
 */
abstract class PawchiveSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Pawchive"
    override val baseUrl = "https://pawchive.pw"
    override val lang = "all"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept", "text/css")

    override fun getFilterList(): FilterList = FilterList()

    // No popular endpoint on this site (404); Popular = Latest.
    override suspend fun getPopularManga(page: Int): MangasPage =
        getLatestUpdates(page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        postsPage("$baseUrl/api/v1/posts?o=${offset(page)}", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return getLatestUpdates(page)
        return postsPage(
            "$baseUrl/api/v1/posts?q=" +
                URLEncoder.encode(trimmed, "UTF-8") +
                "&o=${offset(page)}",
            page,
        )
    }

    private fun offset(page: Int): Int = (page - 1).coerceAtLeast(0) * PAGE_SIZE

    private suspend fun postsPage(url: String, page: Int): MangasPage {
        val posts = fetchJsonArray(url)
        val mangas = creatorsFromPosts(posts)
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException(
                    "Tidak ada hasil / no results — $name: $url",
                )
            }
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, posts.length() >= PAGE_SIZE)
    }

    /** Post feed -> one entry per creator, feed order kept. */
    private suspend fun creatorsFromPosts(posts: JSONArray): List<SManga> {
        val creators = (0 until posts.length()).mapNotNull { index ->
            val post = posts.optJSONObject(index) ?: return@mapNotNull null
            val service = post.optText("service") ?: return@mapNotNull null
            val user = post.optText("user") ?: return@mapNotNull null
            service to user
        }.distinct()
        return coroutineScope {
            creators.map { (service, user) ->
                async {
                    val profile = try {
                        fetchJson(
                            "$baseUrl/api/v1/$service/user/$user/profile",
                        )
                    } catch (e: Exception) {
                        null
                    }
                    val title = profile?.optText("name")
                        ?: profile?.optText("public_id")
                        ?: user
                    creatorManga(service, user, title)
                }
            }.map { it.await() }
        }
    }

    private fun creatorManga(
        service: String,
        user: String,
        title: String,
    ): SManga = SManga.create().also { manga ->
        manga.title = title
        manga.url = "/$service/user/$user"
        manga.thumbnail_url = "$baseUrl/icons/$service/$user"
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val (service, user) = parseCreatorUrl(manga.url)
        val profile = fetchJson("$baseUrl/api/v1/$service/user/$user/profile")
        val creatorName = profile.optText("name") ?: manga.title
        val publicId = profile.optText("public_id")

        val chapterList = if (fetchChapters) {
            fetchChapters(service, user)
        } else {
            chapters
        }
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = creatorName
                created.thumbnail_url = "$baseUrl/icons/$service/$user"
                created.author = creatorName
                created.genre = service
                created.description = buildString {
                    publicId?.let { append("@$it") }
                    if (fetchChapters &&
                        chapterList.size >= MAX_CHAPTER_PAGES * PAGE_SIZE / 2
                    ) {
                        if (isNotEmpty()) append(" • ")
                        append(
                            "menampilkan ${chapterList.size} postingan " +
                                "gambar terbaru / showing the " +
                                "${chapterList.size} latest image posts",
                        )
                    }
                }.takeIf { it.isNotBlank() }
                created.status = SManga.ONGOING
                created.initialized = true
            }
        } else {
            manga
        }
        return SMangaUpdate(details, chapterList)
    }

    private suspend fun fetchChapters(
        service: String,
        user: String,
    ): List<SChapter> {
        val posts = mutableListOf<JSONObject>()
        var page = 0
        while (page < MAX_CHAPTER_PAGES) {
            val batch = fetchJsonArray(
                "$baseUrl/api/v1/$service/user/$user/posts?o=${page * PAGE_SIZE}",
            )
            for (index in 0 until batch.length()) {
                batch.optJSONObject(index)?.let { posts += it }
            }
            if (batch.length() < PAGE_SIZE) break
            page++
        }
        val imagePosts = posts.filter { hasImage(it) }
        return imagePosts.mapIndexed { index, post ->
            val postId = post.optText("id").orEmpty()
            val published = post.optText("published")
            SChapter.create().also { chapter ->
                chapter.url = "/$service/user/$user/post/$postId"
                chapter.name = chapterName(post, published)
                chapter.chapter_number =
                    (imagePosts.size - index).toFloat()
                chapter.date_upload = parseDate(published)
            }
        }
    }

    private fun hasImage(post: JSONObject): Boolean =
        imageEntries(post).isNotEmpty()

    /** file + attachments entries that are images, in site order. */
    private fun imageEntries(post: JSONObject): List<JSONObject> {
        val entries = mutableListOf<JSONObject>()
        post.optJSONObject("file")?.let { entries += it }
        val attachments = post.optJSONArray("attachments")
        if (attachments != null) {
            for (index in 0 until attachments.length()) {
                attachments.optJSONObject(index)?.let { entries += it }
            }
        }
        return entries.filter { entry ->
            entry.optText("path")?.let { isImagePath(it) } == true
        }
    }

    private fun isImagePath(path: String): Boolean =
        path.substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS

    private fun chapterName(post: JSONObject, published: String?): String {
        val raw = post.optText("title") ?: post.optText("substring")
        val cleaned = raw
            ?.replace(HTML_TAG_REGEX, " ")
            ?.replace("&amp;", "&")
            ?.replace("&quot;", "\"")
            ?.replace("&#39;", "'")
            ?.replace(WHITESPACE_REGEX, " ")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        if (cleaned != null) {
            return if (cleaned.length > 80) {
                cleaned.take(80).trimEnd() + "…"
            } else {
                cleaned
            }
        }
        val date = published?.substringBefore('T')
        return if (date != null) "Post $date" else "Post"
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val match = CHAPTER_URL_REGEX.find(chapter.url)
            ?: throw IOException(
                "Postingan tidak ditemukan / post not found — ${chapter.url}",
            )
        val (service, user, postId) = match.destructured
        val post = fetchJson(
            "$baseUrl/api/v1/$service/user/$user/post/$postId",
        )
        val images = imageEntries(post).mapNotNull { entry ->
            val path = entry.optText("path") ?: return@mapNotNull null
            val server = entry.optText("server") ?: baseUrl
            val fileName = entry.optText("name")
            server + "/data" + path +
                if (fileName != null) {
                    "?f=" + URLEncoder.encode(fileName, "UTF-8")
                } else {
                    ""
                }
        }.distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar (postingan hanya video?) / " +
                    "no page images (video-only post?) — ${chapter.url}",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, baseUrl + chapter.url, imageUrl)
        }
    }

    private fun parseCreatorUrl(url: String): Pair<String, String> {
        val match = CREATOR_URL_REGEX.find(url)
            ?: throw IOException(
                "Kreator tidak ditemukan / creator not found — $url",
            )
        return match.groupValues[1] to match.groupValues[2]
    }

    private fun parseDate(published: String?): Long {
        if (published.isNullOrBlank()) return 0L
        return try {
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.parse(published.substringBefore('.'))?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchJson(url: String): JSONObject =
        JSONObject(fetchBody(url))

    private suspend fun fetchJsonArray(url: String): JSONArray =
        JSONArray(fetchBody(url))

    private suspend fun fetchBody(url: String): String = try {
        client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private const val PAGE_SIZE = 50

        // 10 pages x 50 = the 500 latest posts; a creator can have
        // 1000+, fetching every page would stall the detail screen.
        private const val MAX_CHAPTER_PAGES = 10
        private val IMAGE_EXTENSIONS =
            setOf("jpg", "jpeg", "png", "gif", "webp", "avif", "bmp")
        private val CREATOR_URL_REGEX =
            Regex("""^/([^/]+)/user/([^/?#]+)""")
        private val CHAPTER_URL_REGEX =
            Regex("""^/([^/]+)/user/([^/]+)/post/([^/?#]+)""")
        private val HTML_TAG_REGEX = Regex("""<[^>]+>""")
        private val WHITESPACE_REGEX = Regex("""\s+""")
    }
}
