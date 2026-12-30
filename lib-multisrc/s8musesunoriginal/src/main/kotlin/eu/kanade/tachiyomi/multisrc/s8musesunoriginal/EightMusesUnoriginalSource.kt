package eu.kanade.tachiyomi.multisrc.s8musesunoriginal

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.Filter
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
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * 8Muses (unoriginal) (https://8muses.xxx) dedicated parser,
 * 29 Dec 2026.
 *
 * User screenshot: Terbaru titles are generic ("Adopted",
 * "Artwork" repeated) and the detail shows 0 chapters. The
 * generic engine guessed WordPress routes on this Next.js
 * gallery site, so it never saw the issue links. The generic
 * titles are the site's real album titles (verified live:
 * /comics lists Adopted, Artwork x3, Ben 10...), so duplicate
 * titles get their slug number appended ("Artwork #7") to tell
 * albums apart.
 *
 * Verified live 29 Dec 2026 via impit_tls:
 *  - Latest/Popular: /comics (36 article.comic-card, title
 *    .card-title a[title], cover img via /_next/image?url=...
 *    wrapping the real thumbnail), pagination /comics/page/N
 *    (112 pages). No popular endpoint, so Popular = Latest.
 *  - Search: /?s=<query> (same cards, single page, no pager).
 *  - Detail: /comics/<slug>, h1 title, .post-facts
 *    Author/Pages/Issues, .post-taxonomy categories+tags,
 *    chapter links /comics/<slug>/issue-N/read.
 *  - Reader: issue page carries every page as
 *    .reader-scroll-stack img (direct image URLs).
 * versionId = 2, host-locked, own icon.
 */
abstract class EightMusesUnoriginalSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "8Muses (unoriginal)"
    override val lang = "en"
    override val baseUrl = "https://8muses.xxx"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA so any
    // Cloudflare clearance from WebView stays valid.
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")



    private class Check(name: String) :
        eu.kanade.tachiyomi.source.model.Filter.CheckBox(name)

    private abstract class CheckGroup(
        label: String,
        options: List<Pair<String, String>>,
    ) : eu.kanade.tachiyomi.source.model.Filter.Group<Check>(
        label,
        options.map { Check(it.first) },
    ) {
        private val pairs = options
        val values: List<String>
            get() = state.mapIndexedNotNull { index, check ->
                if (check.state) pairs[index].second else null
            }
    }

    private class SelectFilter(
        name: String,
        private val options: List<Pair<String, String>>,
    ) : eu.kanade.tachiyomi.source.model.Filter.Select<String>(
        name,
        options.map { it.first }.toTypedArray(),
    ) {
        val value: String get() = options[state].second
    }


    private class CategoryGroup : CheckGroup(
        "Category (gabungan)",
        listOf(
            "3d porn comics" to "3d-porn-comics", "3dmonsterstories" to "3dmonsterstories", "8muses" to "8muses",
            "aarokira" to "aarokira", "abimboleb" to "abimboleb", "accel-art" to "accel-art",
            "adult porn comics" to "adult-porn-comics", "adultcomicsclub" to "adultcomicsclub", "allporncomics" to "allporncomics",
            "cartoon porn" to "cartoon-porn", "dbsm comics" to "dbsm-comics", "expansion fan comics" to "expansion-fan-comics",
            "free porn comics" to "free-porn-comics", "incase comics" to "incase-comics", "jay marvel comics" to "jay-marvel-comics",
            "john persons comics" to "john-persons-comics", "naruto porn comics" to "naruto-porn", "norasuko" to "norasuko",
            "poonnet" to "poonnet", "porn comics" to "porn-comics", "seiren comics" to "seiren-comics",
            "sex comics" to "sex-comics", "superheroinecomixxx" to "superheroinecomixxx", "tease comix" to "tease-comix",
            "theme collections" to "theme-collections",
        ),
    )

    private class TagGroup : CheckGroup(
        "Tag (gabungan)",
        listOf(
            "3d" to "3d", "3d-anime-porn" to "3d-anime-porn", "3d-porn" to "3d-porn",
            "3d-porn-comics" to "3d-porn-comics", "3d-sex-comic" to "3d-sex-comic", "8muses" to "8muses",
            "8muses-comics" to "8muses-comics", "8muses-porn-comics" to "8muses-porn-comics",
        ),
    )

    override fun getFilterList(): FilterList = FilterList(
        eu.kanade.tachiyomi.source.model.Filter.Header(
            "Genre tercentang digabung (OR); situs hanya " +
                "mendukung satu genre per permintaan",
        ),
        CategoryGroup(),
        TagGroup(),
    )


    override suspend fun getPopularManga(page: Int): MangasPage =
        listPage(page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listPage(page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        // Checklist 31 Dec 2026: arsip /category/<slug> dan
        // /tag/<slug> satu saja (plus 404, wp-json categories
        // 404), multi = gabungan/OR semua kategori+tag
        // tercentang, label jujur. Query teks + filter error
        // terlihat, tidak dibuang senyap.
        val categories = filters.filterIsInstance<CategoryGroup>()
            .firstOrNull()?.values.orEmpty()
        val tags = filters.filterIsInstance<TagGroup>()
            .firstOrNull()?.values.orEmpty()
        if (query.isNotBlank()) {
            if (categories.isNotEmpty() || tags.isNotEmpty()) {
                throw IOException(
                    "Kosongkan pencarian untuk memakai filter " +
                        "kategori/tag / clear search to use filters",
                )
            }
            if (page > 1) return MangasPage(emptyList(), false)
            val url = "$baseUrl/?s=" +
                URLEncoder.encode(query.trim(), "UTF-8")
            return MangasPage(parseCards(fetchDocument(url)), false)
        }
        val targets = categories.map { "category" to it } +
            tags.map { "tag" to it }
        if (targets.isEmpty()) return listPage(page)
        if (targets.size > 12) {
            throw IOException(
                "Maksimal 12 kategori/tag sekaligus / max 12",
            )
        }
        val mangas = mutableListOf<SManga>()
        var hasNext = false
        for ((kind, slug) in targets) {
            val result = taxonomyPage(kind, slug, page)
            mangas += result.mangas
            if (result.hasNextPage) hasNext = true
        }
        val deduped = mangas.distinctBy { it.url }
        return MangasPage(deduped, deduped.isNotEmpty() && hasNext)
    }

    private suspend fun listPage(page: Int): MangasPage {
        val url = if (page <= 1) "$baseUrl/comics" else "$baseUrl/comics/page/$page"
        val doc = fetchDocument(url)
        val mangas = parseCards(doc)
        if (mangas.isEmpty() && page == 1) {
            throw IOException(
                "Daftar kosong / empty list — buka situs di " +
                    "WebView dulu / open the site in WebView " +
                    "first: $baseUrl/comics",
            )
        }
        val hasNext = doc.select("a[href]")
            .any { it.attr("href") == "/comics/page/${page + 1}" }
        return MangasPage(mangas, hasNext)
    }

    private suspend fun taxonomyPage(
        kind: String,
        slug: String,
        page: Int,
    ): MangasPage {
        val url = if (page <= 1) {
            "$baseUrl/$kind/$slug"
        } else {
            "$baseUrl/$kind/$slug/page/$page"
        }
        val doc = fetchDocument(url)
        val mangas = parseCards(doc)
        if (mangas.isEmpty() && page == 1) {
            throw IOException(
                "Kategori/tag kosong / empty $kind — $slug",
            )
        }
        val hasNext = doc.select("a[href]").any {
            it.attr("href") == "/$kind/$slug/page/${page + 1}"
        }
        return MangasPage(mangas, hasNext)
    }

    private fun parseCards(doc: Document): List<SManga> =
        doc.select("article.comic-card").mapNotNull { card ->
            val link = card.selectFirst(".card-title a[href]")
                ?: card.selectFirst("a.comic-cover[href]")
                ?: return@mapNotNull null
            val href = link.attr("href")
            val slug = SLUG_REGEX.find(href)?.groupValues?.get(1)
                ?: return@mapNotNull null
            val rawTitle = link.attr("title").ifBlank { link.text() }.trim()
                .takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = displayTitle(rawTitle, slug)
                manga.url = "/comics/$slug"
                manga.thumbnail_url = card.selectFirst("img")
                    ?.let { unwrapNextImage(it.absUrl("src")) }
                manga.author = card.selectFirst(".card-details span")
                    ?.text()?.trim()?.takeIf { it.isNotBlank() }
                manga.description = card.selectFirst(".card-page-count")
                    ?.text()?.trim()?.takeIf { it.isNotBlank() }
            }
        }.distinctBy { it.url }

    /** "Artwork" (slug artwork-7) -> "Artwork #7". */
    private fun displayTitle(title: String, slug: String): String {
        val number = SLUG_NUMBER_REGEX.find(slug)?.groupValues?.get(1)
        return if (number != null && !title.endsWith(number)) {
            "$title #$number"
        } else {
            title
        }
    }

    /** /_next/image?url=<encoded real url>&w=.. -> real url. */
    private fun unwrapNextImage(src: String): String? {
        if (src.isBlank()) return null
        val encoded = NEXT_IMAGE_REGEX.find(src)?.groupValues?.get(1)
            ?: return src
        return try {
            URLDecoder.decode(encoded, "UTF-8")
        } catch (e: Exception) {
            src
        }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val slug = manga.url.substringAfterLast("/")
        val rawTitle = doc.selectFirst("h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
        val facts = doc.select(".post-facts div").associate { div ->
            div.selectFirst("dt")?.text()?.trim().orEmpty() to
                div.selectFirst("dd")?.text()?.trim().orEmpty()
        }
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = rawTitle?.let { displayTitle(it, slug) }
                    ?: manga.title
                created.thumbnail_url = doc
                    .selectFirst(".post-summary img, .post-cover img")
                    ?.let { unwrapNextImage(it.absUrl("src")) }
                    ?: manga.thumbnail_url
                created.author = facts["Author"]?.takeIf { it.isNotBlank() }
                    ?: manga.author
                created.genre = doc.select(".post-taxonomy a")
                    .map { it.text().trim().removePrefix("#").trim() }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.description = listOfNotNull(
                    facts["Pages"]?.takeIf { it.isNotBlank() }
                        ?.let { "$it pages" },
                    facts["Issues"]?.takeIf { it.isNotBlank() }
                        ?.let { "$it issues" },
                ).joinToString(" · ").takeIf { it.isNotBlank() }
                created.status = SManga.COMPLETED
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val found = doc.select("a[href*=/issue-][href$=/read]")
                .mapNotNull { link ->
                    val href = link.attr("href")
                    val number = ISSUE_REGEX.find(href)
                        ?.groupValues?.get(1)?.toIntOrNull()
                        ?: return@mapNotNull null
                    SChapter.create().also { chapter ->
                        chapter.url = href
                        chapter.name = "Issue $number"
                        chapter.chapter_number = number.toFloat()
                    }
                }.distinctBy { it.url }
                .sortedByDescending { it.chapter_number }
            if (found.isEmpty()) {
                throw IOException(
                    "Tidak ada bab yang ditemukan / no chapters " +
                        "found — buka galeri di WebView / open the " +
                        "gallery in WebView: ${baseUrl + manga.url}",
                )
            }
            found
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val doc = fetchDocument(url)
        val images = doc.select(".reader-scroll-stack img, .reader img")
            .map { it.absUrl("src") }
            .filter { it.isNotBlank() && !it.contains("logo") }
            .distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka bab di WebView / open the chapter in " +
                    "WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        val isChallenge = body.contains("Just a moment...") &&
            !body.contains("comic-card") && !body.contains("post-page")
        if (isChallenge) {
            throw IOException(
                "Cloudflare meminta verifikasi — buka situs di " +
                    "WebView, selesaikan, lalu coba lagi / " +
                    "Cloudflare check, open the site in WebView " +
                    "first: $baseUrl/",
            )
        }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        if (e.message?.contains("HTTP 429") == true) {
            throw IOException(
                "Situs membatasi permintaan (HTTP 429) — tunggu " +
                    "sebentar lalu coba lagi / rate limited, wait " +
                    "and retry: $url",
                e,
            )
        }
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private val CATEGORIES: List<Pair<String, String>> = listOf(
            "3d porn comics" to "3d-porn-comics", "3dmonsterstories" to "3dmonsterstories", "8muses" to "8muses", "aarokira" to "aarokira", "abimboleb" to "abimboleb", "accel-art" to "accel-art", "adult porn comics" to "adult-porn-comics", "adultcomicsclub" to "adultcomicsclub", "allporncomics" to "allporncomics", "cartoon porn" to "cartoon-porn", "dbsm comics" to "dbsm-comics", "expansion fan comics" to "expansion-fan-comics", "free porn comics" to "free-porn-comics", "incase comics" to "incase-comics", "jay marvel comics" to "jay-marvel-comics", "john persons comics" to "john-persons-comics", "naruto porn comics" to "naruto-porn", "norasuko" to "norasuko", "poonnet" to "poonnet", "porn comics" to "porn-comics", "seiren comics" to "seiren-comics", "sex comics" to "sex-comics", "superheroinecomixxx" to "superheroinecomixxx", "tease comix" to "tease-comix", "theme collections" to "theme-collections",
        )
        private val TAGS: List<Pair<String, String>> = listOf(
            "3d" to "3d", "3d-anime-porn" to "3d-anime-porn", "3d-porn" to "3d-porn", "3d-porn-comics" to "3d-porn-comics", "3d-sex-comic" to "3d-sex-comic", "8muses" to "8muses", "8muses-comics" to "8muses-comics", "8muses-porn-comics" to "8muses-porn-comics",
        )
        private val SLUG_REGEX = Regex("""^/comics/([^/]+)/?$""")
        private val SLUG_NUMBER_REGEX = Regex("""-(\d+)$""")
        private val ISSUE_REGEX = Regex("""/issue-(\d+)/read$""")
        private val NEXT_IMAGE_REGEX = Regex("""[?&]url=([^&]+)""")
    }
}

// compile-check trigger 29 Dec 2026
// compile-check retry
