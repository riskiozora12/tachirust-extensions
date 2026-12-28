package eu.kanade.tachiyomi.multisrc.onlyhaven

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

/**
 * OnlyHaven (https://cum.st) dedicated parser, 28 Dec 2026.
 *
 * User screenshot: Terbaru "no titles parsed", last error
 * HTTP 404 on the probed series archive. cum.st is a
 * SvelteKit SPA (creator post archive), not a manga theme,
 * so the generic engine's WordPress probing finds nothing.
 * The site has a public JSON API; one request per screen
 * here, no probing.
 *
 * Verified live 28 Dec 2026 via impit_tls + phone proxy
 * (VM egress times out on cum.st):
 *  - Latest: GET /api/v1/posts?o=<offset>&n=50&compact=1
 *    &sort=recent&type=media -> {total, posts[]} with
 *    id/service/creatorId/creatorName/captionText/
 *    attachments[{kind, sha256}]. Sampled page: 42 image,
 *    5 gif, 3 video posts; popular is video-dominated
 *    (1/50 image posts), so every attachment is a page:
 *    images at original size, gif/video as their
 *    preview.webp frame (verified 206 image/webp).
 *  - Popular: GET /api/v1/posts/popular?o=&n=50&compact=1
 *    &period=day (date defaults to today server-side,
 *    total capped at 500).
 *  - Search: latest endpoint + &q=<query> (verified:
 *    q filters, search/query/text params do not).
 *  - Detail: GET /api/v1/<service>/user/<creatorId>/post/<id>
 *    -> caption, published (epoch s), creator{name,
 *    displayName}, attachments with variants[original.*].
 *    One post = one chapter "Post (N photos)".
 *  - Cover: https://img.cum.st/thumbnail/<sha256>/preview.webp
 *    (800px). Reader: https://cdn.cum.st/media/<sha256>/
 *    original.jpg (variant name from the API; pattern from
 *    the site's own JS, range request verified 206
 *    image/jpeg; a1-a4.cum.st mirror the same path).
 * versionId = 2, host-locked, own icon.
 */
abstract class OnlyHavenSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "OnlyHaven"
    override val lang = "all"
    override val baseUrl = "https://cum.st"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing(
            "$baseUrl/api/v1/posts/popular?o=${offset(page)}" +
                "&n=$PAGE_SIZE&compact=1&period=day",
            page,
        )

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing(latestUrl(page, null), page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.isBlank()) return getLatestUpdates(page)
        return listing(latestUrl(page, query.trim()), page, emptyIsError = false)
    }

    private fun offset(page: Int): Int = (page - 1) * PAGE_SIZE

    private fun latestUrl(page: Int, query: String?): String {
        val base = "$baseUrl/api/v1/posts?o=${offset(page)}" +
            "&n=$PAGE_SIZE&compact=1&sort=recent&type=media"
        return if (query == null) {
            base
        } else {
            base + "&q=" + URLEncoder.encode(query, "UTF-8")
        }
    }

    private suspend fun listing(
        url: String,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val json = fetchJson(url)
        val posts = json.optJSONArray("posts") ?: JSONArray()
        val mangas = (0 until posts.length()).mapNotNull { i ->
            posts.optJSONObject(i)?.let { parsePost(it) }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $url")
        }
        val total = json.optLong("total", 0L)
        val hasNext = posts.length() >= PAGE_SIZE &&
            offset(page) + posts.length() < total
        return MangasPage(mangas, hasNext)
    }

    private fun parsePost(post: JSONObject): SManga? {
        val id = post.optText("id") ?: return null
        val service = post.optText("service") ?: return null
        val creatorId = post.optText("creatorId") ?: return null
        val cover = mediaAttachments(post.optJSONArray("attachments"))
            .firstOrNull() ?: return null
        val creator = post.optText("creatorName")
        val caption = post.optText("title")
            ?: post.optText("captionText")
        return SManga.create().also { manga ->
            manga.title = caption?.let { cleanTitle(it) }
                ?.takeIf { it.isNotBlank() }
                ?: creator ?: "Post $id"
            manga.url = "/creators/$service/$creatorId/post/$id"
            manga.thumbnail_url = cover.optText("sha256")
                ?.let { "https://img.cum.st/thumbnail/$it/preview.webp" }
            manga.author = creator
        }
    }

    private fun cleanTitle(raw: String): String =
        raw.replace(WHITESPACE_REGEX, " ").trim().take(120)

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val post = fetchPost(manga.url)
        val images = mediaAttachments(post.optJSONArray("attachments"))
        val creator = post.optJSONObject("creator")
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = post.optText("title")
                    ?: post.optText("caption")?.let { cleanTitle(it) }
                    ?.takeIf { it.isNotBlank() }
                    ?: manga.title
                created.thumbnail_url = images.firstOrNull()
                    ?.optText("sha256")
                    ?.let { "https://img.cum.st/thumbnail/$it/preview.webp" }
                    ?: manga.thumbnail_url
                created.description = post.optText("caption")
                created.author = creator?.optText("displayName")
                    ?: creator?.optText("name") ?: manga.author
                created.genre = genreOf(post)
                created.status = SManga.COMPLETED
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url
                    chapter.name = when {
                        images.isEmpty() -> "Post"
                        images.all { it.optText("kind") == "image" } ->
                            "Post (${images.size} photos)"
                        else -> "Post (${images.size} media)"
                    }
                    chapter.chapter_number = 1f
                    chapter.date_upload = post.optLong("published", 0L) * 1000L
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val post = fetchPost(chapter.url)
        val images = mediaAttachments(post.optJSONArray("attachments"))
            .mapNotNull { attachment ->
                val sha = attachment.optText("sha256") ?: return@mapNotNull null
                val variant = if (attachment.optText("kind") == "image") {
                    attachment.optJSONArray("variants")
                } else {
                    null
                }?.let { variants ->
                        (0 until variants.length())
                            .mapNotNull { variants.optJSONObject(it)?.optText("name") }
                            .firstOrNull { it.startsWith("original.") }
                    }
                if (variant != null) {
                    "https://cdn.cum.st/media/$sha/$variant"
                } else {
                    "https://img.cum.st/thumbnail/$sha/preview.webp"
                }
            }.distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka post di WebView / open the post in " +
                    "WebView: $baseUrl${chapter.url}",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, baseUrl + chapter.url, imageUrl)
        }
    }

    /** All attachments with a sha, in site position order. */
    private fun mediaAttachments(attachments: JSONArray?): List<JSONObject> {
        if (attachments == null) return emptyList()
        return (0 until attachments.length())
            .mapNotNull { attachments.optJSONObject(it) }
            .filter { it.optText("sha256") != null }
            .sortedBy { it.optInt("position", 0) }
    }

    private fun genreOf(post: JSONObject): String? {
        val names = mutableListOf<String>()
        for (key in listOf("tags", "creatorTags")) {
            val array = post.optJSONArray(key) ?: continue
            for (i in 0 until array.length()) {
                val item = array.opt(i)
                val name = when (item) {
                    is JSONObject -> item.optText("name") ?: item.optText("slug")
                    else -> array.optText(i)
                }
                if (!name.isNullOrBlank()) names += name
            }
        }
        post.optText("service")?.let { names += it }
        return names.distinct().joinToString()
            .takeIf { it.isNotBlank() }
    }

    /** /creators/<service>/<creatorId>/post/<id> -> API detail. */
    private suspend fun fetchPost(url: String): JSONObject {
        val parts = url.trim('/').split('/')
        if (parts.size != 5 || parts[0] != "creators" || parts[3] != "post") {
            throw IOException("URL post tidak dikenal / unknown post URL — $url")
        }
        return fetchJson(
            "$baseUrl/api/v1/${parts[1]}/user/${parts[2]}/post/${parts[4]}",
        )
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchJson(url: String): JSONObject = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        JSONObject(body)
    } catch (e: IOException) {
        if (e.message?.contains("HTTP 429") == true) {
            throw IOException(
                "Situs membatasi permintaan (HTTP 429) — tunggu " +
                    "sebentar lalu coba lagi / rate limited, wait and " +
                    "retry: $url",
                e,
            )
        }
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private const val PAGE_SIZE = 50
        private val WHITESPACE_REGEX = Regex("""\s+""")
    }
}
