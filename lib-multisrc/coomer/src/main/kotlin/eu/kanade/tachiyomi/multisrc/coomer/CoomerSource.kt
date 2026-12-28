package eu.kanade.tachiyomi.multisrc.coomer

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
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Coomer (https://coomer.st) dedicated parser, 28 Dec 2026.
 *
 * The module used the generic engine, which probes Madara /
 * MangaThemesia listing URLs, so Terbaru showed "no titles parsed"
 * (user screenshot 28 Dec 2026). coomer.st is a Vite SPA -- the HTML
 * is an empty shell -- backed by its own JSON API, verified live the
 * same day via curl:
 *  - Every API call needs the site's own "Accept: text/css" header;
 *    without it the API answers 403 ("If you want to scrape, use
 *    Accept: text/css header in your requests for now").
 *  - Latest: GET /api/v1/posts?o=<offset> (50 posts/page).
 *  - Popular: GET /api/v1/posts/popular?period=day&o=<offset>.
 *  - Search: GET /api/v1/posts?q=<query>&o=<offset> (post content),
 *    plus an exact creator lookup on page 1 via
 *    /api/v1/{service}/user/{id}/profile for onlyfans/fansly/
 *    candfans, so searching a username finds that creator.
 *  - Creator: /api/v1/{service}/user/{id}/profile -> name (fansly
 *    ids are numeric, the name only exists here), post_count;
 *    /posts?o=<offset> -> 50 posts/page; /post/{postId} ->
 *    previews[] with the image server + path for the reader.
 *  - Covers: https://img.coomer.st/icons/{service}/{id} (verified
 *    200). Reader images use the preview's own server
 *    (https://n*.coomer.st/data<path>?f=<name>, the URL the site
 *    itself redirects to; that host refused the VM egress, so it is
 *    not VM-proven -- the 800px thumbnail host is only a fallback
 *    quality, not used for pages).
 * Creator = manga, post = chapter (image posts only; a video-only
 * post would have no pages). The /creators list (220k entries,
 * ~6 MB gzipped) is deliberately NOT used: too heavy for the phone,
 * lists are built from the post feeds instead, deduplicated by
 * creator. No desktop UA override: the app/WebView mobile UA stays.
 * versionId = 2, host-locked, own icon.
 */
abstract class CoomerSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Coomer"
    override val baseUrl = "https://coomer.st"
    override val lang = "all"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept", "text/css")

    override fun getFilterList(): FilterList = FilterList()

    override suspend fun getPopularManga(page: Int): MangasPage =
        postsPage(
            "$baseUrl/api/v1/posts/popular?period=day&o=${offset(page)}",
            page,
        )

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        postsPage("$baseUrl/api/v1/posts?o=${offset(page)}", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return getLatestUpdates(page)
        val direct = if (page == 1) directCreator(trimmed) else null
        val json = fetchJson(
            "$baseUrl/api/v1/posts?q=" +
                URLEncoder.encode(trimmed, "UTF-8") +
                "&o=${offset(page)}",
        )
        val posts = json.optJSONArray("posts")
        val mangas = (listOfNotNull(direct) + creatorsFromPosts(posts))
            .distinctBy { it.url }
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException(
                    "Tidak ada hasil / no results — $name: $trimmed",
                )
            }
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, (posts?.length() ?: 0) >= PAGE_SIZE)
    }

    private fun offset(page: Int): Int = (page - 1).coerceAtLeast(0) * PAGE_SIZE

    private suspend fun postsPage(url: String, page: Int): MangasPage {
        val posts = fetchJson(url).optJSONArray("posts")
        val mangas = creatorsFromPosts(posts)
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException("Daftar kosong / empty list — $name: $url")
            }
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, (posts?.length() ?: 0) >= PAGE_SIZE)
    }

    /** Post feed -> one entry per creator, feed order kept. */
    private fun creatorsFromPosts(posts: JSONArray?): List<SManga> {
        if (posts == null) return emptyList()
        return (0 until posts.length()).mapNotNull { index ->
            val post = posts.optJSONObject(index) ?: return@mapNotNull null
            val service = post.optText("service") ?: return@mapNotNull null
            val user = post.optText("user") ?: return@mapNotNull null
            creatorManga(service, user, user)
        }.distinctBy { it.url }
    }

    private fun creatorManga(
        service: String,
        user: String,
        title: String,
    ): SManga = SManga.create().also { manga ->
        manga.title = title
        manga.url = "/$service/user/$user"
        manga.thumbnail_url = "https://img.coomer.st/icons/$service/$user"
    }

    /** Exact username lookup; null when no service has that creator. */
    private suspend fun directCreator(query: String): SManga? {
        val id = query.lowercase().removePrefix("@")
        if (!CREATOR_ID_REGEX.matches(id)) return null
        for (service in SERVICES) {
            val profile = try {
                fetchJson("$baseUrl/api/v1/$service/user/$id/profile")
            } catch (e: IOException) {
                if (e.message?.contains("HTTP 404") == true) continue
                throw e
            }
            val name = profile.optText("name") ?: continue
            return creatorManga(service, id, name)
        }
        return null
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
        val postCount = profile.optInt("post_count", 0).takeIf { it > 0 }

        val chapterList = if (fetchChapters) {
            fetchChapters(service, user)
        } else {
            chapters
        }
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = creatorName
                created.thumbnail_url =
                    "https://img.coomer.st/icons/$service/$user"
                created.author = creatorName
                created.genre = service
                created.description = buildString {
                    postCount?.let { append("$it posts") }
                    if (fetchChapters && postCount != null &&
                        postCount > chapterList.size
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

    private fun hasImage(post: JSONObject): Boolean {
        val filePath = post.optJSONObject("file")?.optText("path")
        if (filePath != null && isImagePath(filePath)) return true
        val attachments = post.optJSONArray("attachments") ?: return false
        return (0 until attachments.length()).any { index ->
            attachments.optJSONObject(index)?.optText("path")
                ?.let { isImagePath(it) } == true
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
        val json = fetchJson(
            "$baseUrl/api/v1/$service/user/$user/post/$postId",
        )
        val images = mutableListOf<String>()
        val previews = json.optJSONArray("previews")
        if (previews != null) {
            for (index in 0 until previews.length()) {
                val preview = previews.optJSONObject(index) ?: continue
                val path = preview.optText("path") ?: continue
                if (!isImagePath(path)) continue
                val server = preview.optText("server") ?: baseUrl
                val fileName = preview.optText("name")
                images += server + "/data" + path +
                    if (fileName != null) {
                        "?f=" + URLEncoder.encode(fileName, "UTF-8")
                    } else {
                        ""
                    }
            }
        }
        if (images.isEmpty()) {
            // Fallback: file + attachments of the post itself, via
            // the site data route (redirects to the image server).
            val post = json.optJSONObject("post")
            val paths = mutableListOf<String>()
            post?.optJSONObject("file")?.optText("path")?.let { paths += it }
            val attachments = post?.optJSONArray("attachments")
            if (attachments != null) {
                for (index in 0 until attachments.length()) {
                    attachments.optJSONObject(index)?.optText("path")
                        ?.let { paths += it }
                }
            }
            images += paths.filter { isImagePath(it) }
                .map { "$baseUrl/data$it" }
        }
        val distinct = images.distinct()
        if (distinct.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar (postingan hanya video?) / " +
                    "no page images (video-only post?) — ${chapter.url}",
            )
        }
        return distinct.mapIndexed { index, imageUrl ->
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
        private val SERVICES = listOf("onlyfans", "fansly", "candfans")
        private val IMAGE_EXTENSIONS =
            setOf("jpg", "jpeg", "png", "gif", "webp", "avif", "bmp")
        private val CREATOR_ID_REGEX = Regex("""[a-z0-9._-]+""")
        private val CREATOR_URL_REGEX =
            Regex("""^/([^/]+)/user/([^/?#]+)""")
        private val CHAPTER_URL_REGEX =
            Regex("""^/([^/]+)/user/([^/]+)/post/([^/?#]+)""")
        private val HTML_TAG_REGEX = Regex("""<[^>]+>""")
        private val WHITESPACE_REGEX = Regex("""\s+""")
    }
}
