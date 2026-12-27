package eu.kanade.tachiyomi.extension.id.pramramadhantr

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
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException

/**
 * Pramramadhan (01.pramramadhan.my.id): small Indonesian fan-translation
 * site, custom PHP. Domain was NXDOMAIN on 27 Dec 2026 (DoH check), so
 * routes come from the Feb 2026 Wayback snapshot of the homepage:
 * series at /series/<slug>, chapters at /series/<slug>/chapter/<n.nn>,
 * search page /search.php?q= with JSON helper /api/search.php?q=,
 * covers under /images/covers/. Parser is anchor-based so it tolerates
 * the site's card markup. Own extension + site logo icon
 * (/images/logo.png 1024x1024 from the snapshot).
 */
class Pramramadhan : HttpSource() {
    init { HostLock.verify() }

    override val name = "Pramramadhan"
    override val baseUrl = "https://01.pramramadhan.my.id"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    override suspend fun getPopularManga(page: Int): MangasPage = fetchHome(page)
    override suspend fun getLatestUpdates(page: Int): MangasPage = fetchHome(page)

    private suspend fun fetchHome(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val doc = fetchDocument("$baseUrl/")
        val mangas = parseSeriesLinks(doc)
        if (mangas.isEmpty()) throw IOException("Tidak ada hasil / no results — $baseUrl/")
        return MangasPage(mangas, false)
    }

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        if (page > 1 || query.isBlank()) return fetchHome(page)
        // JSON helper first; fall back to the HTML search page.
        val apiUrl = "$baseUrl/api/search.php".toHttpUrl().newBuilder()
            .addQueryParameter("q", query).build().toString()
        val fromApi = runCatching {
            val body = fetchString(apiUrl)
            val array = when {
                body.trimStart().startsWith("[") -> JSONArray(body)
                else -> JSONObject(body).optJSONArray("data") ?: JSONArray()
            }
            (0 until array.length()).mapNotNull { i ->
                val item = array.optJSONObject(i) ?: return@mapNotNull null
                val slug = item.optString("slug")
                val title = item.optString("title").ifBlank { item.optString("judul") }
                if (slug.isBlank() || title.isBlank()) return@mapNotNull null
                SManga.create().also { created ->
                    created.url = "/series/$slug"
                    created.title = title
                    created.thumbnail_url = absolute(
                        item.optString("cover").ifBlank { item.optString("thumbnail") },
                    )
                }
            }
        }.getOrDefault(emptyList())
        if (fromApi.isNotEmpty()) return MangasPage(fromApi.distinctBy { it.url }, false)
        val doc = fetchDocument(
            "$baseUrl/search.php".toHttpUrl().newBuilder()
                .addQueryParameter("q", query).build().toString(),
        )
        val mangas = parseSeriesLinks(doc)
        if (mangas.isEmpty()) throw IOException("Tidak ada hasil / no results — $query")
        return MangasPage(mangas, false)
    }

    private fun parseSeriesLinks(doc: Document): List<SManga> {
        val byUrl = linkedMapOf<String, SManga>()
        doc.select("a[href*=/series/]").forEach { link ->
            val path = pathOf(link.absUrl("href"))
            if (!SERIES_REGEX.matches(path)) return@forEach
            val img = link.selectFirst("img")
            val title = listOf(
                link.attr("title"),
                img?.attr("alt") ?: "",
                link.selectFirst("h1, h2, h3, h4")?.text() ?: "",
                link.text(),
            ).firstOrNull { it.isNotBlank() && it.length > 2 }?.trim() ?: return@forEach
            val cover = img?.let { it.absUrl("data-src").ifBlank { it.absUrl("src") } }
                ?.ifBlank { null }
                ?: link.parent()?.selectFirst("img")?.absUrl("src")?.ifBlank { null }
            val existing = byUrl[path]
            if (existing == null) {
                byUrl[path] = SManga.create().also { created ->
                    created.url = path
                    created.title = title
                    created.thumbnail_url = cover
                }
            } else if (existing.thumbnail_url.isNullOrBlank() && cover != null) {
                existing.thumbnail_url = cover
            }
        }
        return byUrl.values.toList()
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val doc = fetchDocument(baseUrl + manga.url)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = doc.selectFirst("h1")?.text()?.trim()?.ifBlank { null } ?: manga.title
                created.thumbnail_url = doc.selectFirst("meta[property=og:image]")?.attr("content")
                    ?.ifBlank { null } ?: manga.thumbnail_url
                created.description = doc.select("p").map { it.text().trim() }
                    .filter { it.length > 40 }.maxByOrNull { it.length }
                created.genre = doc.select("a[href*=genre], a[href*=tag]").map { it.text().trim() }
                    .filter { it.isNotBlank() }.distinct().joinToString().ifBlank { null }
                created.status = SManga.UNKNOWN
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select("a[href*=/chapter/]").mapNotNull { link ->
                val path = pathOf(link.absUrl("href"))
                val match = CHAPTER_REGEX.find(path) ?: return@mapNotNull null
                if (!path.startsWith(manga.url.trimEnd('/') + "/")) return@mapNotNull null
                val number = match.groupValues[1].toFloatOrNull() ?: -1f
                SChapter.create().also { created ->
                    created.url = path
                    created.name = link.text().trim().ifBlank { "Chapter ${match.groupValues[1]}" }
                    created.chapter_number = number
                }
            }.distinctBy { it.url }.sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter ditemukan / no chapters — ${manga.url}")
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val doc = fetchDocument(url)
        val images = doc.select("img").mapNotNull { img ->
            img.absUrl("data-src").ifBlank { img.absUrl("src") }.ifBlank { null }
        }.filter {
            !it.contains("logo", ignoreCase = true) &&
                !it.contains("cover", ignoreCase = true) &&
                !it.endsWith(".svg", ignoreCase = true)
        }.distinct()
        if (images.isEmpty()) throw IOException("Tidak ada halaman gambar / no page images — $url")
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchString(url: String): String = try {
        client.newCall(GET(url, headers)).awaitSuccess().use { it.body.string() }
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    private suspend fun fetchDocument(url: String): Document = Jsoup.parse(fetchString(url), url)

    private fun absolute(path: String): String? = when {
        path.isBlank() -> null
        path.startsWith("http") -> path
        path.startsWith("/") -> baseUrl + path
        else -> "$baseUrl/$path"
    }

    private fun pathOf(href: String): String = runCatching {
        href.toHttpUrl().encodedPath
    }.getOrDefault(href.trim().removePrefix(baseUrl))

    companion object {
        private val SERIES_REGEX = Regex("^/series/[^/]+/?$")
        private val CHAPTER_REGEX = Regex("/chapter/([0-9]+(?:\\.[0-9]+)?)")
    }
}
