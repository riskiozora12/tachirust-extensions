package eu.kanade.tachiyomi.extension.id.doujindesutr

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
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
import java.io.IOException

/**
 * Doujindesu (doujin.desu.xxx), React SPA, probed 27 Dec 2026: the public
 * API (/api/manga?limit=&page=&sort=latest_chapter, /api/manga/{slug},
 * /api/chapters/{id}) answers 200 but the payload is encrypted
 * ({"_enc_resp_": "..."}) for non-browser clients. Decrypting that
 * anti-scrape layer is not implemented here; this parser handles the plain
 * JSON shape the SPA consumes (slug/title/cover fields, chapters[], images[])
 * if the API ever serves it, and otherwise fails with a clear message
 * instead of an empty list. Installed per user order; reading currently
 * needs the website/WebView. Own extension + site favicon icon.
 */
class Doujindesu : HttpSource() {
    init { HostLock.verify() }

    override val name = "Doujindesu"
    override val baseUrl = "https://doujin.desu.xxx"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept", "application/json")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    override fun getFilterList(): FilterList = FilterList()

    override suspend fun getPopularManga(page: Int): MangasPage = browse(page, "views", "")
    override suspend fun getLatestUpdates(page: Int): MangasPage =
        browse(page, "latest_chapter", "")

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage =
        browse(page, "latest_chapter", query)

    private suspend fun browse(page: Int, sort: String, query: String): MangasPage {
        val url = "$baseUrl/api/manga".toHttpUrl().newBuilder()
            .addQueryParameter("limit", "30")
            .addQueryParameter("page", page.toString())
            .addQueryParameter("sort", sort)
            .apply { if (query.isNotBlank()) addQueryParameter("search", query) }
            .build().toString()
        val json = apiGet(url)
        val data = json.optJSONArray("data") ?: json.optJSONArray("manga") ?: JSONArray()
        val mangas = (0 until data.length()).mapNotNull { i ->
            val item = data.optJSONObject(i) ?: return@mapNotNull null
            val slug = item.optString("slug")
            if (slug.isBlank()) return@mapNotNull null
            SManga.create().apply {
                this.url = "/manga/$slug"
                title = item.optString("title").ifBlank { slug }
                thumbnail_url = listOf("cover_image", "cover", "thumbnail", "image")
                    .firstNotNullOfOrNull { item.optString(it).ifBlank { null } }
                    ?.let { if (it.startsWith("http")) it else baseUrl + it }
            }
        }
        return MangasPage(mangas, mangas.size >= 30)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val slug = manga.url.trimEnd('/').substringAfterLast('/')
        val json = apiGet("$baseUrl/api/manga/$slug")
        val item = json.optJSONObject("data") ?: json
        val details = if (fetchDetails) {
            SManga.create().apply {
                url = manga.url
                title = item.optString("title").ifBlank { manga.title }
                thumbnail_url = listOf("cover_image", "cover", "thumbnail", "image")
                    .firstNotNullOfOrNull { item.optString(it).ifBlank { null } }
                    ?: manga.thumbnail_url
                author = item.optString("author").ifBlank { null }
                description = item.optString("synopsis")
                    .ifBlank { item.optString("description") }.ifBlank { null }
                status = when {
                    item.optString("status").contains("ongoing", true) -> SManga.ONGOING
                    item.optString("status").contains("complet", true) -> SManga.COMPLETED
                    else -> SManga.UNKNOWN
                }
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val array = item.optJSONArray("chapters") ?: JSONArray()
            (0 until array.length()).mapNotNull { i ->
                val ch = array.optJSONObject(i) ?: return@mapNotNull null
                val id = ch.optString("id").ifBlank { ch.optString("slug") }
                if (id.isBlank()) return@mapNotNull null
                SChapter.create().apply {
                    url = "/reader/$id"
                    name = ch.optString("title").ifBlank {
                        "Chapter ${ch.optString("number")}"
                    }
                    chapter_number = ch.optString("number").toFloatOrNull() ?: -1f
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
        val id = chapter.url.trimEnd('/').substringAfterLast('/')
        val json = apiGet("$baseUrl/api/chapters/$id")
        val item = json.optJSONObject("data") ?: json
        val images = item.optJSONArray("images") ?: item.optJSONArray("pages") ?: JSONArray()
        val urls = (0 until images.length()).mapNotNull { i ->
            val value = images.optString(i).ifBlank {
                images.optJSONObject(i)?.optString("image_url") ?: ""
            }
            value.ifBlank { null }?.let { if (it.startsWith("http")) it else baseUrl + it }
        }
        if (urls.isEmpty()) throw IOException("Tidak ada halaman gambar / no pages — ${chapter.url}")
        return urls.mapIndexed { index, imageUrl -> Page(index, getChapterUrl(chapter), imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun apiGet(url: String): JSONObject {
        val body = try {
            client.newCall(GET(url, headers)).awaitSuccess().use { it.body.string() }
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        val json = try {
            JSONObject(body)
        } catch (e: Exception) {
            throw IOException("Respons bukan JSON / not JSON — $url", e)
        }
        if (json.has("_enc_resp_")) {
            throw IOException(
                "API Doujindesu terenkripsi untuk klien non-browser " +
                    "(_enc_resp_) — baca lewat website/WebView: $baseUrl/",
            )
        }
        return json
    }
}
