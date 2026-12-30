package eu.kanade.tachiyomi.multisrc.cinblue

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
 * Cin.blue (https://cin.blue) dedicated parser, 28 Dec 2026.
 *
 * The all-languages batch pointed all 4 modules (en/all/ja/zh) at the
 * generic engine, which probes Madara/MangaThemesia listing URLs, so
 * Terbaru failed with "no titles parsed", last error HTTP 404
 * the series archive page (user screenshot 28 Dec 2026). cin.blue is a
 * Next.js gallery site; its own JSON API was found in the site JS
 * chunk and verified live the same day (skill impit_tls + curl):
 *  - List/search: GET https://same.yui.pw/api/v6/search/<q>/<page>/<sort>
 *    -> {num_pages, per_page, result:[{id, title{english,japanese,
 *    pretty}, lang, cover{t}, num_pages}]}. Sort "popular" for
 *    Popular, "date" for Latest/search. Language filter is a search
 *    term: language:english|japanese|chinese (the module languages);
 *    "all" sends "-" (the site's own empty-query term).
 *  - Detail/reader: GET /api/v6/book/<id> -> title, images.cover.t,
 *    images.pages[].t (full page URLs, verified HTTP 200 webp),
 *    tags[{type,name}] (artist/group/tag/category/...), num_pages,
 *    upload_date (epoch millis as string).
 * One gallery = one chapter "Gallery (N pages)".
 * No desktop UA override: the app/WebView mobile UA stays, so any
 * Cloudflare clearance from WebView remains valid for requests.
 * versionId = 2, host-locked, own icon per module.
 */
abstract class CinBlueSource(
    override val lang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "Cin.blue"
    override val baseUrl = "https://cin.blue"
    override val supportsLatest = true
    override val versionId = 2

    private val languageName: String? = LANGUAGE_NAMES[lang]

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    // Gelombang 3 genre: tag:<teks> API asli (riset3).
    private class TagFilter :
        eu.kanade.tachiyomi.source.model.Filter.Text("Tag")
    override fun getFilterList(): FilterList = FilterList(TagFilter())

    override suspend fun getPopularManga(page: Int): MangasPage =
        searchPage(page, "", "popular")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        searchPage(page, "", "date")

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val tag = filters.filterIsInstance<TagFilter>()
            .firstOrNull()?.state?.trim()?.takeIf { it.isNotBlank() }
        val term = listOfNotNull(
            tag?.let { "tag:$it" },
            query.trim().takeIf { it.isNotBlank() },
        ).joinToString(" ")
        return searchPage(page, term, "date")
    }

    private suspend fun searchPage(
        page: Int,
        query: String,
        sort: String,
    ): MangasPage {
        val terms = listOfNotNull(
            languageName?.let { "language:$it" },
            query.takeIf { it.isNotBlank() },
        ).joinToString(" ").ifBlank { "-" }
        val url = "$API/search/" + URLEncoder.encode(terms, "UTF-8") +
            "/$page/$sort"
        val json = fetchJson(url)
        val mangas = parseList(json.optJSONArray("result"))
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException(
                    "Tidak ada hasil / no results — $name: $terms",
                )
            }
            return MangasPage(emptyList(), false)
        }
        val numPages = json.optInt("num_pages", page)
        return MangasPage(mangas, page < numPages)
    }

    private fun parseList(result: JSONArray?): List<SManga> {
        if (result == null) return emptyList()
        return (0 until result.length()).mapNotNull { index ->
            val item = result.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optInt("id", 0).takeIf { it > 0 }
                ?: return@mapNotNull null
            val title = pickTitle(item.optJSONObject("title"))
                ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = "/v/$id"
                manga.thumbnail_url =
                    item.optJSONObject("cover")?.optText("t")
            }
        }.distinctBy { it.url }
    }

    private fun pickTitle(title: JSONObject?): String? {
        if (title == null) return null
        val keys = if (lang == "ja") {
            listOf("japanese", "english", "pretty")
        } else {
            listOf("english", "pretty", "japanese")
        }
        return keys.firstNotNullOfOrNull { title.optText(it) }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val book = fetchBook(manga.url)
        val pages = book.optInt("num_pages", 0).takeIf { it > 0 }
            ?: book.optJSONObject("images")
                ?.optJSONArray("pages")?.length()?.takeIf { it > 0 }
        val details = if (fetchDetails) {
            val tags = mutableListOf<String>()
            var author: String? = null
            var artist: String? = null
            val tagArray = book.optJSONArray("tags")
            if (tagArray != null) {
                for (index in 0 until tagArray.length()) {
                    val tag = tagArray.optJSONObject(index) ?: continue
                    val tagName = tag.optText("name") ?: continue
                    when (tag.optText("type")) {
                        "artist" -> artist = listOfNotNull(artist, tagName)
                            .joinToString()
                        "group" -> author = listOfNotNull(author, tagName)
                            .joinToString()
                        "language" -> Unit
                        else -> tags += tagName
                    }
                }
            }
            SManga.create().also { created ->
                created.url = manga.url
                created.title = pickTitle(book.optJSONObject("title"))
                    ?: manga.title
                created.thumbnail_url = book.optJSONObject("images")
                    ?.optJSONObject("cover")?.optText("t")
                    ?: manga.thumbnail_url
                created.author = author ?: artist
                created.artist = artist
                created.genre = tags.distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.description = pages?.let { "$it pages" }
                created.status = SManga.COMPLETED
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url
                    chapter.name = if (pages != null) {
                        "Gallery ($pages pages)"
                    } else {
                        "Gallery"
                    }
                    chapter.chapter_number = 1f
                    chapter.date_upload =
                        book.optText("upload_date")?.toLongOrNull() ?: 0L
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val book = fetchBook(chapter.url)
        val pageArray = book.optJSONObject("images")
            ?.optJSONArray("pages")
        val images = if (pageArray == null) {
            emptyList()
        } else {
            (0 until pageArray.length()).mapNotNull { index ->
                pageArray.optJSONObject(index)?.optText("t")
            }.distinct()
        }
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — ${chapter.url}",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, baseUrl + chapter.url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchBook(url: String): JSONObject {
        val id = url.substringAfterLast('/').substringBefore('?')
            .takeIf { it.isNotBlank() }
            ?: throw IOException("Galeri tidak ditemukan / gallery not found — $url")
        val book = fetchJson("$API/book/$id")
        if (book.optBoolean("error", false) ||
            pickTitle(book.optJSONObject("title")) == null
        ) {
            throw IOException("Galeri tidak ditemukan / gallery not found — $url")
        }
        return book
    }

    private suspend fun fetchJson(url: String): JSONObject = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        JSONObject(body)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private const val API = "https://same.yui.pw/api/v6"

        // Module lang -> API language: term; verified live
        // 28 Dec 2026. "all" has no entry on purpose (query "-").
        private val LANGUAGE_NAMES = mapOf(
            "en" to "english",
            "ja" to "japanese",
            "zh" to "chinese",
        )
    }
}
