package eu.kanade.tachiyomi.multisrc.doujins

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
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Doujins (https://doujins.com) dedicated parser, 29 Dec 2026.
 *
 * User screenshot: detail showed 0 chapters. The module pointed at
 * the generic engine, which probes Madara/MangaThemesia routes;
 * on doujins.com one gallery is one chapter and the reader pages
 * live on the detail page itself as img.doujin[data-file]
 * (Lucy Gym Encounter: 18 pages, verified live via impit_tls).
 * Logic adapted from the upstream Keiyoushi Doujins parser
 * (Apache-2.0):
 *  - Latest: /folders?start=<sec>&end=<sec> JSON (XHR), folders[]
 *    with name/link/thumbnail/artistList/tags. Upstream pages by
 *    3-day windows, but that window was empty live on 29 Dec 2026
 *    (no releases 25-28 Dec; 7 days gave 27 folders), so this
 *    pages by 14-day windows instead.
 *  - Popular: /top/month, search: /searches?words=<q>&page=N.
 *    Cards .thumbnail-doujin a.gallery-visited-from-favorites,
 *    title div.title .text, premium folders excluded.
 *  - Detail: .folder-title a (last), .gallery-artist a,
 *    .tag-area a, one "Chapter" chapter, date from
 *    .folder-message ("June 10th, 2024 - 18 images").
 *  - Reader: img.doujin data-file URLs (amp; unescaped).
 * No desktop UA override: app/WebView mobile UA stays, so a
 * Cloudflare clearance from WebView remains valid.
 * versionId = 2, host-locked, own icon.
 */
open class DoujinsSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Doujins"
    override val baseUrl = "https://doujins.com"
    override val lang = "en"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val daySec = 24L * 60 * 60
        val end = System.currentTimeMillis() / 1000 + daySec -
            PAGE_DAYS * daySec * (page - 1)
        val start = end - PAGE_DAYS * daySec
        val url = "$baseUrl/folders?start=$start&end=$end"
        val xhrHeaders = headers.newBuilder()
            .set("X-Requested-With", "XMLHttpRequest")
            .set("Accept", "application/json")
            .build()
        val body = client.newCall(GET(url, xhrHeaders))
            .awaitSuccessRetry().use { it.body.string() }
        val folders = try {
            JSONObject(body).optJSONArray("folders") ?: JSONArray()
        } catch (e: Exception) {
            throw IOException(
                "Situs minta verifikasi / verification needed — " +
                    "buka di WebView: $baseUrl",
                e,
            )
        }
        val mangas = (0 until folders.length()).mapNotNull { index ->
            val item = folders.optJSONObject(index)
                ?: return@mapNotNull null
            val title = item.optText("name") ?: return@mapNotNull null
            val link = item.optText("link") ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = link.substringBefore('#')
                manga.thumbnail_url = item.optText("thumbnail")
                    ?: item.optText("thumbnail2")
                        ?.substringBefore(" 2x")
                manga.artist = item.optText("artistList")
                manga.author = manga.artist
                manga.genre = item.optJSONArray("tags")?.let { tags ->
                    (0 until tags.length()).mapNotNull {
                        tags.optJSONObject(it)?.optText("tag")
                    }.distinct().joinToString().ifEmpty { null }
                }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Tidak ada judul ditemukan / no titles — $url")
        }
        return MangasPage(mangas, mangas.isNotEmpty() && page < 60)
    }

    // Checklist multi 31 Dec 2026: /searches?words= term AND
    // (bakunyuu 17 kartu, bakunyuu+bbw 12). Label tag situs
    // tanpa id numerik jadi term.
    private class TagCheck(name: String) :
        eu.kanade.tachiyomi.source.model.Filter.CheckBox(name)

    private class TagGroup :
        eu.kanade.tachiyomi.source.model.Filter.Group<TagCheck>(
            "Tag",
            listOf(
                "Audio-45943", "Bakunyuu-14", "BBW-1320", "Bondage-153",
                "Brother-x-Sister-26618", "Cheating-12", "Dark-Skin-27962", "Father-x-Daughter-26762",
                "Femdom-196", "Footjob-2341", "Fucked-Silly-26728", "Futanari-715",
                "Gang-bang-10", "Gender-Bender-26727", "Innocent-135", "Lactation-429",
                "Loli18+-51558", "Masturbation-22", "MILF-9847", "Mind-Break-26624",
                "Mind-Control-28131", "Monster-Girl-28337", "Mother-x-Son-9389", "Netorare-9867",
                "Pantyhose-644", "Pegging-4349", "Pregnant-128", "Rape-30",
                "Schoolgirl-60", "Shotacon-44", "Sleeping-958", "Slut-8491",
                "Succubus-543", "Tentacles-419", "Trap-Yaoi-28015", "Yuri-34",
            ).map { TagCheck(it) },
        ) {
        val values: List<String>
            get() = state.filter { it.state }.map { it.name }
    }

    private class TagTextFilter :
        eu.kanade.tachiyomi.source.model.Filter.Text("Tag")

    override fun getFilterList(): FilterList = FilterList(
        eu.kanade.tachiyomi.source.model.Filter.Header(
            "Tag checklist = search term AND (bukan tag persis); " +
                "daftar tag populer, tag lain lewat Tag (slug)",
        ),
        TagGroup(), TagTextFilter(),
    )

    override suspend fun getPopularManga(page: Int): MangasPage =
        parseGalleryPage("$baseUrl/top/month?page=$page", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val tags = filters.filterIsInstance<TagGroup>()
            .firstOrNull()?.values.orEmpty()
            .map {
                it.substringBeforeLast("-").lowercase()
                    .replace("-", " ")
            }
        val extra = filters.filterIsInstance<TagTextFilter>()
            .firstOrNull()?.state?.trim()?.takeIf { it.isNotBlank() }
        val words = (tags + listOfNotNull(extra) +
            listOfNotNull(query.trim().takeIf { it.isNotBlank() }))
            .joinToString(" ")
        return parseGalleryPage(
            "$baseUrl/searches?words=" +
                URLEncoder.encode(words, "UTF-8") + "&page=$page",
            page,
        )
    }

    private suspend fun parseGalleryPage(
        url: String,
        page: Int,
    ): MangasPage {
        val document = fetchDocument(url)
        val cards = document.select(
            "div:not(.premium-folder) > .thumbnail-doujin " +
                "a.gallery-visited-from-favorites",
        ).ifEmpty {
            document.select(".thumbnail-doujin a[href]")
        }
        val mangas = cards.mapNotNull { card ->
            val href = card.attr("href").substringBefore('#')
            val title = card.select("div.title .text").text()
                .ifBlank { card.select("div.title").text() }
            if (href.isBlank() || title.isBlank()) {
                return@mapNotNull null
            }
            SManga.create().also { manga ->
                manga.title = title
                manga.url = href.removePrefix(baseUrl)
                manga.thumbnail_url = card.select("img").attr("src")
                    .ifBlank {
                        card.select("img").attr("srcset")
                            .substringBefore(" 2x")
                    }.ifBlank { null }
                manga.artist = card.parent()?.nextElementSibling()
                    ?.select(".single-line strong")?.lastOrNull()
                    ?.text()?.substringAfter("Artist: ")
                    ?.ifBlank { null }
                manga.author = manga.artist
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Tidak ada judul ditemukan / no titles — $url")
        }
        val pagination = document.select(".pagination").firstOrNull()
        val hasNext = pagination != null &&
            !pagination.select("li.page-item:last-child")
                .hasClass("disabled")
        return MangasPage(mangas, hasNext)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) {
            return SMangaUpdate(manga, chapters)
        }
        val document = fetchDocument(baseUrl + manga.url)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = document.select(".folder-title a")
                    .lastOrNull()?.text()?.ifBlank { null }
                    ?: manga.title
                created.artist = document.select(".gallery-artist a")
                    .joinToString { it.text() }.ifEmpty { null }
                created.author = created.artist
                created.genre = document.select(".tag-area a")
                    .map { it.text() }.filter { it.isNotBlank() }
                    .distinct().joinToString().ifEmpty { null }
                created.description = document
                    .select("meta[name=description]").attr("content")
                    .ifBlank { null }
                created.thumbnail_url = document
                    .select("img.doujin[data-thumb]").firstOrNull()
                    ?.attr("data-thumb")?.ifBlank { null }
                    ?: manga.thumbnail_url
                created.status = SManga.COMPLETED
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            listOf(parseChapter(document, manga.url))
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    private fun parseChapter(document: Document, url: String): SChapter =
        SChapter.create().also { chapter ->
            chapter.url = url
            chapter.name = "Chapter"
            chapter.chapter_number = 1f
            chapter.scanlator = document
                .select("div.folder-message:contains(Translated)")
                .text().substringAfter("by:").trim()
                .ifEmpty { null }
            val dateText = document
                .select(".text-md-right.text-sm-left > .folder-message")
                .text().ifBlank {
                    document.select(".folder-message").text()
                }
            chapter.date_upload = parseDate(dateText)
        }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val document = fetchDocument(url)
        val pages = document.select("img.doujin[data-file]")
            .map { it.attr("data-file").replace("amp;", "") }
            .filter { it.isNotBlank() }
            .distinct()
        if (pages.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "buka bab di WebView: $url",
            )
        }
        return pages.mapIndexed { index, imageUrl ->
            Page(index, url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private fun parseDate(text: String): Long {
        val cleaned = text.substringBefore(" • ")
            .substringBefore(" - ")
            .replace(Regex("(\\d+)(st|nd|rd|th)"), "$1")
            .trim()
        if (cleaned.isBlank()) return 0L
        return runCatching {
            val format = SimpleDateFormat("MMMM d, yyyy", Locale.US)
                .apply { timeZone = TimeZone.getTimeZone("UTC") }
            format.parse(cleaned)?.time ?: 0L
        }.getOrDefault(0L)
    }

    private suspend fun fetchDocument(url: String): Document {
        val html = client.newCall(GET(url, headers))
            .awaitSuccessRetry().use { it.body.string() }
        if (html.contains("<title>Just a moment")) {
            throw IOException(
                "Situs minta verifikasi / verification needed — " +
                    "buka di WebView: $url",
            )
        }
        return Jsoup.parse(html, url)
    }

    companion object {
        private const val PAGE_DAYS = 14L
    }
}
