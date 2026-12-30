package eu.kanade.tachiyomi.multisrc.sxypix

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.multisrc.hostlock.optText

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.FormBody
import okhttp3.Headers
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import kotlin.math.ceil

/**
 * SxyPix (https://www.sxypix.com) dedicated parser, 28 Dec 2026.
 *
 * The all-languages batch pointed SxyPix at the generic engine,
 * which probes manga-theme archives this site does not have --
 * Terbaru showed "no titles parsed", last error HTTP 404 on the
 * series archive (user screenshot 28 Dec 2026).
 * sxypix.com is a photo-gallery board: every gallery is one
 * album, there are no manga chapters.
 *
 * Verified live the same day via impit_tls (phone proxy; VM
 * egress times out on this host) + curl:
 *  - Lists come from the site's own infinite-scroll endpoint
 *    POST /php/apg.php {mode, param=<JSON>} ->
 *    {r:[card html...], info:{tp,total,gpp:36}}; one request
 *    per screen, no probing. Mode "x" order "latest" per "all"
 *    = Terbaru (206k galleries), order "trend" per "week" =
 *    Populer (the homepage list), mode "s" key=<key> = search
 *    (the /s/<key> page, key built like the site's makeValidKey:
 *    punctuation/space runs become "-"). An unmatched search
 *    returns r=[] total=0.
 *  - Cards: a.grid-item[href=/w/<32-hex hash>] with
 *    title="... [N pix]", cover img.gall_cover[data-src]
 *    (protocol-relative //x.sxypix.com/...); each apg page also
 *    carries 2 ad tiles (div.grid-item without a /w/ link) that
 *    the anchor selector excludes. 36 cards/page.
 *  - Detail: /w/<hash>, title .gall_title, uploader .ip_uname,
 *    search-tag links a.ps_link, photo count in the pp_obj
 *    script (total/gpp) and .ip_count b.
 *  - Reader: .pix_el img.gall_cover[data-src] tiles, 36 per
 *    apg page (mode "w", param page+ghash; page 2/3 of a
 *    107-photo gallery verified, image HTTP 200). Image URLs
 *    are signed per photo and cannot be synthesised, so a
 *    gallery over 36 photos is one chapter per apg part
 *    ("Album part i"); 36 or fewer is a single
 *    "Album (N photos)" chapter.
 * versionId = 2, host-locked, own icon.
 */
abstract class SxyPixSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "SxyPix"
    override val lang = "all"
    override val baseUrl = "https://www.sxypix.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: the app default UA must match the WebView UA,
    // or any clearance solved in WebView is rejected for extension
    // requests claiming a different browser.
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    override fun getFilterList(): FilterList = FilterList()

    override suspend fun getPopularManga(page: Int): MangasPage =
        listPage(
            page, "x",
            JSONObject()
                .put("page", page)
                .put("order", "trend")
                .put("per", "week"),
            null,
        )

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listPage(
            page, "x",
            JSONObject()
                .put("page", page)
                .put("order", "latest")
                .put("per", "all"),
            null,
        )

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val key = makeValidKey(query)
        if (key.isBlank()) return getLatestUpdates(page)
        return listPage(
            page, "s",
            JSONObject()
                .put("page", page)
                .put("order", "latest")
                .put("per", "all")
                .put("key", key),
            query.trim(),
        )
    }

    private suspend fun listPage(
        page: Int,
        mode: String,
        param: JSONObject,
        query: String?,
    ): MangasPage {
        val json = fetchApg(mode, param)
        val fragments = json.optJSONArray("r")
        val html = buildString {
            if (fragments != null) {
                for (i in 0 until fragments.length()) {
                    append(fragments.optText(i).orEmpty())
                }
            }
        }
        val mangas = parseCards(Jsoup.parseBodyFragment(html, baseUrl))
        if (mangas.isEmpty() && page == 1) {
            throw IOException(
                if (query != null) {
                    "Tidak ada hasil / no results — $name: $query"
                } else {
                    "Daftar kosong / empty list — $name"
                },
            )
        }
        val totalPages = json.optJSONObject("info")?.optInt("tp", 0) ?: 0
        return MangasPage(mangas, page < totalPages)
    }

    private fun parseCards(doc: Document): List<SManga> =
        doc.select("a.grid-item[href]").mapNotNull { card ->
            val href = card.attr("href").substringBefore("?")
            if (!GALLERY_PATH.matches(href)) return@mapNotNull null
            val title = card.attr("title")
                .replace(PIX_SUFFIX, "").trim()
                .ifBlank {
                    card.selectFirst("meta[itemprop=caption]")
                        ?.attr("content")?.trim().orEmpty()
                }
                .ifBlank {
                    card.selectFirst("img.gall_cover")?.attr("alt")
                        ?.trim().orEmpty()
                }
            if (title.isBlank()) return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = href
                manga.thumbnail_url = imageUrl(
                    card.selectFirst("img.gall_cover")?.attr("data-src"),
                )
            }
        }.distinctBy { it.url }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val html = fetchHtml(baseUrl + manga.url)
        val doc = Jsoup.parse(html, baseUrl + manga.url)
        val total = parseTotal(html, doc)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = doc.selectFirst(".gall_title")
                    ?.text()?.trim()?.ifBlank { null } ?: manga.title
                created.author = doc.selectFirst(".ip_uname")
                    ?.text()?.trim()?.ifBlank { null }
                created.genre = doc.select("a.ps_link")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                    .distinct()
                    .joinToString(", ")
                    .ifBlank { null }
                created.thumbnail_url = pageImages(doc).firstOrNull()
                    ?: manga.thumbnail_url
                created.description = total
                    .takeIf { it > 0 }?.let { "$it photos" }
                created.status = SManga.UNKNOWN
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            if (total <= 0) {
                emptyList()
            } else {
                val parts = ceil(total.toDouble() / PER_PAGE).toInt()
                (1..parts).map { part ->
                    val count = if (part < parts) {
                        PER_PAGE
                    } else {
                        total - PER_PAGE * (parts - 1)
                    }
                    SChapter.create().also { chapter ->
                        chapter.url = if (parts == 1) {
                            manga.url
                        } else {
                            "${manga.url}?part=$part"
                        }
                        chapter.name = if (parts == 1) {
                            "Album ($total photos)"
                        } else {
                            "Album part $part ($count photos)"
                        }
                        chapter.chapter_number = part.toFloat()
                    }
                }.reversed()
            }
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val path = chapter.url.substringBefore("?")
        val part = PART_PARAM.find(chapter.url)
            ?.groupValues?.get(1)?.toIntOrNull() ?: 1
        val images = if (part <= 1) {
            val doc = Jsoup.parse(
                fetchHtml(baseUrl + path),
                baseUrl + path,
            )
            pageImages(doc)
        } else {
            val ghash = path.removePrefix("/w/")
            val json = fetchApg(
                "w",
                JSONObject().put("page", part).put("ghash", ghash),
            )
            val fragments = json.optJSONArray("r")
            val html = buildString {
                if (fragments != null) {
                    for (i in 0 until fragments.length()) {
                        append(fragments.optText(i).orEmpty())
                    }
                }
            }
            pageImages(Jsoup.parseBodyFragment(html, baseUrl))
        }
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — ${chapter.url}",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, baseUrl + path, imageUrl)
        }
    }

    private fun pageImages(doc: Document): List<String> =
        doc.select(".pix_el img.gall_cover[data-src]")
            .mapNotNull { imageUrl(it.attr("data-src")) }
            .distinct()

    private fun parseTotal(html: String, doc: Document): Int =
        PP_TOTAL.find(html)?.groupValues?.get(1)?.toIntOrNull()
            ?: doc.selectFirst(".ip_count b")?.text()
                ?.replace(Regex("[^0-9]"), "")?.toIntOrNull()
            ?: pageImages(doc).size

    private fun imageUrl(raw: String?): String? {
        val url = raw?.trim().orEmpty()
        return when {
            url.startsWith("//") -> "https:$url"
            url.startsWith("http") -> url
            else -> null
        }
    }

    private fun makeValidKey(query: String): String =
        query.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-')

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url.substringBefore("?")

    private suspend fun fetchApg(mode: String, param: JSONObject): JSONObject {
        val body = FormBody.Builder()
            .add("mode", mode)
            .add("param", param.toString())
            .build()
        val text = fetchText(POST("$baseUrl/php/apg.php", headers, body))
        return try {
            JSONObject(text)
        } catch (e: Exception) {
            throw IOException(
                "Respons tidak dikenal / unexpected response — $name",
                e,
            )
        }
    }

    private suspend fun fetchHtml(url: String): String =
        fetchText(GET(url, headers))

    private suspend fun fetchText(
        request: okhttp3.Request,
    ): String = try {
        val body = client.newCall(request).awaitSuccessRetry()
            .use { it.body.string() }
        if (body.contains("<title>Just a moment", true)) {
            throw IOException(
                "Cloudflare challenge — buka situs di WebView dulu / " +
                    "open the site in WebView first: $baseUrl/",
            )
        }
        body
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException(
            "HTTP gagal / request failed: ${e.message} — ${request.url}",
            e,
        )
    }

    companion object {
        private const val PER_PAGE = 36
        private val GALLERY_PATH = Regex("/w/[0-9a-f]{32}")
        private val PIX_SUFFIX = Regex("""\s*\[\d+ pix]$""")
        private val PART_PARAM = Regex("""[?&]part=(\d+)""")
        private val PP_TOTAL = Regex("""total:(\d+),\s*gpp:""")
    }
}
