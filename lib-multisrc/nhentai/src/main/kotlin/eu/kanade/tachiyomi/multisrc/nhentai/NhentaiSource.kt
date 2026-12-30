package eu.kanade.tachiyomi.multisrc.nhentai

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
 * NHentai (https://nhentai.net) dedicated parser, 28 Dec 2026.
 *
 * The all-languages batch pointed all 4 modules (en/all/ja/zh) at
 * the generic engine, which probes Madara/MangaThemesia URLs, so
 * Terbaru showed "no titles parsed" with last error HTTP 404 on the
 * probed series archive URL (user screenshot 28 Dec 2026). nhentai.net is a
 * gallery site with an official API v2; shapes verified live the
 * same day via impit (skill impit_tls) through the phone proxy
 * (VM egress times out on this host):
 *  - Latest (all): GET /api/v2/galleries?page=N, 25 per page,
 *    result[] {id, media_id, english_title, japanese_title,
 *    thumbnail "galleries/<media>/thumb.webp", num_pages,
 *    num_favorites}, plus num_pages/per_page/total.
 *  - Latest (en/ja/zh) + Search: GET /api/v2/search?query=
 *    language:<english|japanese|chinese> <terms>&page=N, newest
 *    first by default (language totals verified live).
 *  - Popular: same search with sort=popular-today (query=* for
 *    the "all" module; sort on /galleries is ignored by the API).
 *  - Detail: GET /api/v2/galleries/<id> {title{english,japanese,
 *    pretty}, cover/thumbnail {path}, scanlator, upload_date
 *    (epoch seconds), tags[] {type,name} (category/language/
 *    parody/character/artist/group/tag), num_pages,
 *    num_favorites, pages[] {number,path}}.
 *  - Images: thumbnails/covers https://t.nhentai.net/<path>,
 *    reader pages https://i.nhentai.net/<path> (both verified
 *    HTTP 200 image/webp live).
 * One gallery = one chapter. No desktop UA override: the
 * app/WebView mobile UA stays, so any Cloudflare clearance from
 * WebView remains valid for requests.
 * versionId = 2, host-locked, own icon per module.
 */
abstract class NhentaiSource(
    override val lang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "NHentai"
    override val baseUrl = "https://nhentai.net"
    override val supportsLatest = true
    override val versionId = 2

    private val languageName: String? = LANGUAGE_NAMES[lang]

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept", "application/json")

    // Checklist multi 31 Dec 2026: API tag:"..." AND + exclude
    // -tag:"..." (big breasts 248.335, sole female 216.228,
    // keduanya 90.261, exclude menyusutkan). TriState: centang =
    // include, centang lagi = exclude. Daftar 100 tag populer;
    // tag lain lewat Tag (teks).
    private class TagCheck(name: String) :
        eu.kanade.tachiyomi.source.model.Filter.TriState(name)

    private class TagGroup :
        eu.kanade.tachiyomi.source.model.Filter.Group<TagCheck>(
            "Tag",
            listOf(
                "big-breasts", "sole-female", "sole-male", "nakadashi",
                "blowjob", "anal", "group", "stockings",
                "lolicon", "full-color", "rape", "schoolgirl-uniform",
                "ahegao", "glasses", "multi-work-series", "shotacon",
                "incest", "x-ray", "milf", "yaoi",
                "mosaic-censorship", "defloration", "bondage", "big-penis",
                "males-only", "paizuri", "femdom", "dark-skin",
                "netorare", "rough-translation", "uncensored", "impregnation",
                "sex-toys", "double-penetration", "hairy", "big-ass",
                "cheating", "ffm-threesome", "mind-break", "futanari",
                "sweating", "twintails", "kissing", "collar",
                "muscle", "ponytail", "dilf", "yuri",
                "swimsuit", "sister", "bbm", "full-censorship",
                "masturbation", "mind-control", "anal-intercourse", "kemonomimi",
                "exhibitionism", "schoolboy-uniform", "bikini", "huge-breasts",
                "tomgirl", "mother", "crossdressing", "story-arc",
                "schoolgirl", "unusual-pupils", "teacher", "pantyhose",
                "handjob", "mmf-threesome", "lactation", "fingering",
                "tentacles", "cunnilingus", "females-only", "condom",
                "urination", "harem", "pregnant", "drugs",
                "beauty-mark", "virginity", "prostitution", "lingerie",
                "small-breasts", "tankoubon", "gloves", "big-areolae",
                "filming", "blackmail", "horns", "stomach-deformation",
                "maid", "bbw", "demon-girl", "rimjob",
                "squirting", "deepthroat", "footjob", "bukkake",
            ).map { TagCheck(it) },
        ) {
        val included: List<String>
            get() = state.filter { it.isIncluded() }.map { it.name }
        val excluded: List<String>
            get() = state.filter { it.isExcluded() }.map { it.name }
    }

    private class TagFilter :
        eu.kanade.tachiyomi.source.model.Filter.Text("Tag (teks)")

    private class SortFilter :
        eu.kanade.tachiyomi.source.model.Filter.Select<String>(
            "Sort",
            arrayOf(
                "Latest", "Popular today", "Popular week",
                "Popular month", "Popular all time",
            ),
        ) {
        val value: String?
            get() = arrayOf(
                null, "popular-today", "popular-week",
                "popular-month", "popular",
            ).getOrNull(state)
    }

    override fun getFilterList(): FilterList = FilterList(
        SortFilter(), TagGroup(), TagFilter(),
    )

    override suspend fun getPopularManga(page: Int): MangasPage {
        val query = languageName?.let { "language:$it" } ?: "*"
        return searchPage(query, page, sort = "popular-today")
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val language = languageName
            ?: return listPage("$baseUrl/api/v2/galleries?page=$page", page)
        return searchPage("language:$language", page)
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val tag = filters.filterIsInstance<TagFilter>()
            .firstOrNull()?.state?.trim()?.takeIf { it.isNotBlank() }
        val group = filters.filterIsInstance<TagGroup>().firstOrNull()
        val terms = (listOfNotNull(
            languageName?.let { "language:$it" },
            tag?.let { "tag:\"$it\"" },
            query.trim().takeIf { it.isNotBlank() },
        ) + group?.included.orEmpty()
            .map { "tag:\"${it.replace("-", " ")}\"" } +
            group?.excluded.orEmpty()
                .map { "-tag:\"${it.replace("-", " ")}\"" })
            .joinToString(" ")
        val sort = filters.filterIsInstance<SortFilter>()
            .firstOrNull()?.value
        if (terms.isBlank() && sort == null) return getLatestUpdates(page)
        return searchPage(terms.ifBlank { "*" }, page, sort = sort)
    }

    private suspend fun searchPage(
        query: String,
        page: Int,
        sort: String? = null,
    ): MangasPage {
        val url = "$baseUrl/api/v2/search?query=" +
            URLEncoder.encode(query, "UTF-8") + "&page=$page" +
            (sort?.let { "&sort=$it" } ?: "")
        return listPage(url, page)
    }

    private suspend fun listPage(url: String, page: Int): MangasPage {
        val json = fetchJson(url)
        val result = json.optJSONArray("result") ?: JSONArray()
        val mangas = (0 until result.length()).mapNotNull { i ->
            parseCard(result.optJSONObject(i) ?: return@mapNotNull null)
        }.distinctBy { it.url }
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException("Tidak ada hasil / no results — $name: $url")
            }
            return MangasPage(emptyList(), false)
        }
        val numPages = json.optInt("num_pages", page)
        return MangasPage(mangas, page < numPages)
    }

    private fun parseCard(item: JSONObject): SManga? {
        val id = item.optInt("id", 0).takeIf { it > 0 } ?: return null
        val english = item.optText("english_title")
        val japanese = item.optText("japanese_title")
        val title = if (lang == "ja") {
            japanese ?: english
        } else {
            english ?: japanese
        } ?: return null
        return SManga.create().also { manga ->
            manga.title = title
            manga.url = "/g/$id/"
            manga.thumbnail_url = item.optText("thumbnail")
                ?.let { "https://t.nhentai.net/$it" }
        }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val json = fetchGallery(manga.url)
        val numPages = json.optInt("num_pages", 0)
        val details = if (fetchDetails) {
            val titles = json.optJSONObject("title")
            val english = titles?.optText("english")
            val japanese = titles?.optText("japanese")
            val pretty = titles?.optText("pretty")
            val tags = json.optJSONArray("tags") ?: JSONArray()
            val genres = mutableListOf<String>()
            var author: String? = null
            var artist: String? = null
            for (i in 0 until tags.length()) {
                val tag = tags.optJSONObject(i) ?: continue
                val tagName = tag.optText("name") ?: continue
                when (tag.optText("type")) {
                    "artist" -> artist = listOfNotNull(artist, tagName)
                        .joinToString()
                    "group" -> author = listOfNotNull(author, tagName)
                        .joinToString()
                    "language" -> Unit
                    else -> genres += tagName
                }
            }
            val favorites = json.optInt("num_favorites", 0)
            SManga.create().also { created ->
                created.url = manga.url
                created.title = if (lang == "ja") {
                    japanese ?: english ?: pretty ?: manga.title
                } else {
                    english ?: japanese ?: pretty ?: manga.title
                }
                created.thumbnail_url = json.optJSONObject("cover")
                    ?.optText("path")
                    ?.let { "https://t.nhentai.net/$it" }
                    ?: json.optJSONObject("thumbnail")?.optText("path")
                        ?.let { "https://t.nhentai.net/$it" }
                    ?: manga.thumbnail_url
                created.author = author ?: artist
                created.artist = artist
                created.genre = genres.distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.description = listOfNotNull(
                    numPages.takeIf { it > 0 }?.let { "$it pages" },
                    favorites.takeIf { it > 0 }?.let { "$it favorites" },
                    json.optText("scanlator")?.let { "Scanlator: $it" },
                ).joinToString(" • ").takeIf { it.isNotBlank() }
                created.status = SManga.COMPLETED
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url
                    chapter.name = if (numPages > 0) {
                        "Gallery ($numPages pages)"
                    } else {
                        "Gallery"
                    }
                    chapter.chapter_number = 1f
                    chapter.date_upload =
                        json.optLong("upload_date", 0L) * 1000L
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val json = fetchGallery(chapter.url)
        val pages = json.optJSONArray("pages") ?: JSONArray()
        val images = (0 until pages.length()).mapNotNull { i ->
            val page = pages.optJSONObject(i) ?: return@mapNotNull null
            val path = page.optText("path") ?: return@mapNotNull null
            page.optInt("number", i + 1) to "https://i.nhentai.net/$path"
        }.sortedBy { it.first }.map { it.second }.distinct()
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

    private suspend fun fetchGallery(url: String): JSONObject {
        val id = GALLERY_ID_REGEX.find(url)?.groupValues?.get(1)
            ?: throw IOException("ID galeri tidak valid / invalid gallery id — $url")
        return fetchJson("$baseUrl/api/v2/galleries/$id")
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
        private val GALLERY_ID_REGEX = Regex("""/g/(\d+)""")

        // Module lang -> nhentai.net search language:<name>; all
        // three verified live 28 Dec 2026. "all" has no entry on
        // purpose (unfiltered /api/v2/galleries latest).
        private val LANGUAGE_NAMES = mapOf(
            "en" to "english",
            "ja" to "japanese",
            "zh" to "chinese",
        )
    }
}
