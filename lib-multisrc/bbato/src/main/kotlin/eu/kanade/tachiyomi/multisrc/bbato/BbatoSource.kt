package eu.kanade.tachiyomi.multisrc.bbato

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry

import eu.kanade.tachiyomi.network.GET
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
import java.net.URLEncoder

/**
 * Bbato (https://bato1.co.uk) dedicated parser, 29 Dec 2026.
 *
 * User screenshot 29 Dec 2026 05:51 WITA: Terbaru empty, the
 * generic engine probed Madara/MangaThemesia URLs and died on
 * /series/?page=1 (404). bato1.co.uk is server-rendered with
 * its own mt-* markup, so one request per screen here, no
 * probing:
 * - Latest: /updated[/page/N], article.mt-card cards.
 * - Search: /filter?keyword=<q>&page=N, same cards.
 * - Popular: no sort route exists (filter sorts are only
 *   recently_updated/added/release_date/title_az), so the
 *   homepage Popular rank list (a.mt-rank-item, day/week/
 *   month tabs, deduped) is page 1.
 * - Detail: /manga/<slug>, h1.mt-comic-title, chapters
 *   a[href*=/read/] with .mt-chap-item-name/-date.
 * - Reader: /read/<slug>/chapter-N, img[data-number] pages
 *   (the data-number=notice banner is skipped), ordered by
 *   page number; lazy pages carry the URL in data-src.
 * Covers are lazy too: img data-src, src is a placeholder.
 *
 * Verified live 29 Dec 2026 via impit_tls: /home 200 (30
 * rank items), /updated 200 (20 cards), /filter?keyword=ghost
 * 200 (20 cards), detail 200 (17 chapters), reader 200
 * (196 pages). A Cloudflare challenge is not automated: the
 * error says to open the site in WebView once and retry.
 * versionId = 2, host-locked, own icon.
 *
 * Audit putaran 3 HIGH-4 (29 Dec 2026): chapter links are
 * filtered to this title's own slug (/read/<slug>/chapter-N)
 * so latest/recommendation widgets of other titles cannot
 * leak into the chapter list. Verified live: detail page
 * chapter links all carry the own slug today.
 */
abstract class BbatoSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Bbato"
    override val lang = "en"
    override val baseUrl = "https://bato1.co.uk"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getPopularManga(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val doc = fetchDocument("$baseUrl/home")
        val mangas = doc.select("a.mt-rank-item").mapNotNull { item ->
            val url = normalizeUrl(item.attr("href"))
            if (!MANGA_REGEX.matches(url)) return@mapNotNull null
            val title = item.selectFirst(".mt-rank-title")?.text()?.trim()
                ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = url
                manga.thumbnail_url = coverUrl(item.selectFirst("img"))
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty()) {
            throw IOException("Daftar kosong / empty list — $baseUrl/home")
        }
        return MangasPage(mangas, false)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val path = if (page > 1) "/updated/page/$page" else "/updated"
        return listing(path, page)
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        // Checklist 31 Dec 2026: form /filter genre[] 41 +
        // type[] 6 + status[] 5 + sort 4 + keyword. Multi genre
        // server = gabungan/OR: genre_mode=and terbukti TIDAK
        // menyempitkan (gourmet+kids halaman 1 identik dengan
        // tanpa mode, berisi judul kedua genre), jadi label
        // jujur "gabungan", bukan AND palsu. Type novel=2 judul,
        // gourmet+completed beda, sort title_az beda,
        // keyword diner+gourmet=2 (impit_tls). Year/minchap
        // form tidak dipasang: 1930s/minchap=50 hasil identik
        // tanpa filter (diabaikan server).
        val params = mutableListOf<String>()
        if (query.isNotBlank()) {
            params += "keyword=" + URLEncoder.encode(query.trim(), "UTF-8")
                .replace("+", "%20")
        }
        filters.filterIsInstance<GenreGroup>().firstOrNull()?.values
            ?.forEach { params += "genre%5B%5D=$it" }
        filters.filterIsInstance<TypeGroup>().firstOrNull()?.values
            ?.forEach { params += "type%5B%5D=$it" }
        filters.filterIsInstance<StatusGroup>().firstOrNull()?.values
            ?.forEach { params += "status%5B%5D=$it" }
        val sort = filters.filterIsInstance<SelectFilter>()
            .firstOrNull()?.value?.takeIf { it.isNotBlank() }
        if (sort != null) params += "sort=$sort"
        params += "page=$page"
        return listing(
            "/filter?" + params.joinToString("&"),
            page,
            emptyIsError = false,
        )
    }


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

    private class TextFilter(name: String) :
        eu.kanade.tachiyomi.source.model.Filter.Text(name)

    private class GenreGroup : CheckGroup(
        "Genre (gabungan)",
        listOf(
            "Action" to "action", "Adventure" to "adventure", "Avant Garde" to "avant-garde",
            "Boys Love" to "boys-love", "Comedy" to "comedy", "Demons" to "demons",
            "Drama" to "drama", "Ecchi" to "ecchi", "Fantasy" to "fantasy",
            "Girls Love" to "girls-love", "Gourmet" to "gourmet", "Harem" to "harem",
            "Horror" to "horror", "Isekai" to "isekai", "Iyashikei" to "iyashikei",
            "Josei" to "josei", "Kids" to "kids", "Magic" to "magic",
            "Mahou Shoujo" to "mahou-shoujo", "Martial Arts" to "martial-arts", "Mecha" to "mecha",
            "Military" to "military", "Music" to "music", "Mystery" to "mystery",
            "Parody" to "parody", "Psychological" to "psychological", "Reverse Harem" to "reverse-harem",
            "Romance" to "romance", "School" to "school", "Sci-Fi" to "sci-fi",
            "Seinen" to "seinen", "Shoujo" to "shoujo", "Shounen" to "shounen",
            "Slice of Life" to "slice-of-life", "Space" to "space", "Sports" to "sports",
            "Super Power" to "super-power", "Supernatural" to "supernatural", "Suspense" to "suspense",
            "Thriller" to "thriller", "Vampire" to "vampire",
        ),
    )

    private class TypeGroup : CheckGroup(
        "Type (gabungan)",
        listOf(
            "Manga" to "manga", "One Shot" to "one-shot",
            "Doujinshi" to "doujinshi", "Novel" to "novel",
            "Manhwa" to "manhwa", "Manhua" to "manhua",
        ),
    )

    private class StatusGroup : CheckGroup(
        "Status (gabungan)",
        listOf(
            "Completed" to "completed", "Releasing" to "releasing",
            "On Hiatus" to "on_hiatus",
            "Discontinued" to "discontinued",
            "Not Yet Published" to "info",
        ),
    )

    override fun getFilterList(): FilterList = FilterList(
        eu.kanade.tachiyomi.source.model.Filter.Header(
            "Genre tercentang digabung (OR) oleh situs; " +
                "mode AND situs tidak menyempitkan hasil",
        ),
        GenreGroup(),
        TypeGroup(),
        StatusGroup(),
        SelectFilter(
            "Sort",
            listOf(
                "Recently updated" to "recently_updated",
                "Recently added" to "recently_added",
                "Release date" to "release_date",
                "Name A-Z" to "title_az",
            ),
        ),
    )

    private suspend fun listing(
        path: String,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = doc.select("article.mt-card").mapNotNull { card ->
            val link = card.selectFirst("a.mt-card-title")
                ?: return@mapNotNull null
            val url = normalizeUrl(link.attr("href"))
            if (!MANGA_REGEX.matches(url)) return@mapNotNull null
            val title = link.text().trim()
                .takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = url
                manga.thumbnail_url = coverUrl(card.selectFirst("img"))
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $baseUrl$path")
        }
        // MED-1: exact page number in pager links only.
        val hasNext = doc.select(
            ".pagination a[href], .pager a[href], nav a[href], a.page-link[href]",
        ).any { a ->
            val href = a.attr("href")
            Regex("/page/(\\d+)").find(href)?.groupValues?.get(1)
                ?.toIntOrNull() == page + 1 ||
                Regex("[?&]page=(\\d+)").find(href)?.groupValues?.get(1)
                    ?.toIntOrNull() == page + 1
        } || doc.select("a[href]").any { a ->
            // Fallback: exact /page/N segment anywhere, never substring.
            Regex("/page/${page + 1}(?:/|\\?|$)").containsMatchIn(a.attr("href"))
        }
        return MangasPage(mangas, mangas.isNotEmpty() && hasNext)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val title = doc.selectFirst("h1.mt-comic-title")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException(
                "Judul tidak ditemukan / title not found — ${manga.url}",
            )
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url =
                    coverUrl(doc.selectFirst(".mt-comic-poster img"))
                        ?: manga.thumbnail_url
                created.author = doc.select("a[itemprop=author]")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.genre = doc.select(".mt-hero-genres a")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.description =
                    doc.selectFirst(".mt-comic-synopsis p")?.text()?.trim()
                        ?.takeIf { it.isNotBlank() }
                created.status = when (
                    doc.selectFirst(".mt-status-tag")?.text()?.trim()
                        ?.lowercase()
                ) {
                    "ongoing", "releasing" -> SManga.ONGOING
                    "completed" -> SManga.COMPLETED
                    "on hiatus", "hiatus" -> SManga.ON_HIATUS
                    "discontinued", "cancelled", "canceled" ->
                        SManga.CANCELLED
                    else -> SManga.UNKNOWN
                }
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val ownSlug = manga.url.removePrefix("/manga/").trim('/')
            doc.select("a[href*=/read/]").mapNotNull { link ->
                val url = normalizeUrl(link.attr("href"))
                if (!url.startsWith("/read/$ownSlug/")) {
                    return@mapNotNull null
                }
                if (!CHAPTER_REGEX.matches(url)) return@mapNotNull null
                val name = link.selectFirst(".mt-chap-item-name")
                    ?.text()?.trim()?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                SChapter.create().also { chapter ->
                    chapter.url = url
                    chapter.name = name
                    chapter.chapter_number =
                        CHAPTER_NUMBER_REGEX.find(name)
                            ?.groupValues?.get(1)?.toFloatOrNull() ?: -1f
                    chapter.date_upload = parseRelativeDate(
                        link.selectFirst(".mt-chap-item-date")?.text(),
                    )
                }
            }.distinctBy { it.url }
                .sortedByDescending {
                    if (it.chapter_number < 0f) Float.NEGATIVE_INFINITY
                    else it.chapter_number
                }
        } else {
            chapters
        }
        // Gelombang 2: urutan chapter terbaru-dulu dipastikan,
        // tidak ikut urutan API/situs yang bisa ascending.
        return SMangaUpdate(
            details,
            chapterList.sortedWith(
                compareByDescending<SChapter> { it.chapter_number }
                    .thenByDescending { it.date_upload },
            ),
        )
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val doc = fetchDocument(url)
        val images = doc.select("img[data-number]")
            .mapNotNull { img ->
                val number = img.attr("data-number").toIntOrNull()
                    ?: return@mapNotNull null
                val src = img.absUrl("data-src")
                    .ifBlank { img.absUrl("src") }
                if (!src.startsWith("http")) return@mapNotNull null
                number to src
            }
            .distinctBy { it.second }
            .sortedBy { it.first }
            .map { it.second }
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka chapter di WebView / open the chapter in " +
                    "WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun coverUrl(img: org.jsoup.nodes.Element?): String? =
        img?.absUrl("data-src")?.takeIf { it.startsWith("http") }
            ?: img?.absUrl("data-fallback")?.takeIf { it.startsWith("http") }
            // MED-8: real src fallback when it is not a placeholder.
            ?: img?.absUrl("src")?.takeIf {
                it.startsWith("http") &&
                    "placeholder" !in it.lowercase() &&
                    "blank" !in it.substringAfterLast('/').lowercase()
            }

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl).substringBefore("?")
            .trimEnd('/')
        return if (path.startsWith("/")) path else "/$path"
    }

    private fun parseRelativeDate(text: String?): Long {
        val value = text?.trim()?.lowercase() ?: return 0L
        val amount = RELATIVE_REGEX.find(value)?.groupValues?.get(1)
            ?.toLongOrNull() ?: return 0L
        val unitMs = when {
            "minute" in value -> 60_000L
            "hour" in value -> 3_600_000L
            "day" in value -> 86_400_000L
            "week" in value -> 604_800_000L
            "month" in value -> 2_592_000_000L
            "year" in value -> 31_536_000_000L
            else -> return 0L
        }
        return System.currentTimeMillis() - amount * unitMs
    }

    private suspend fun fetchDocument(url: String): Document {
        val doc = try {
            val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
                .use { it.body.string() }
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
        // Cloudflare challenge: never automated. A WebView visit
        // earns the clearance cookie the jar then reuses.
        val title = doc.title().lowercase()
        if ("just a moment" in title ||
            doc.selectFirst("form[action*=challenge]") != null
        ) {
            throw IOException(
                "Cloudflare meminta verifikasi / verification " +
                    "required — buka Bbato di WebView sekali, lalu " +
                    "kembali dan coba lagi / open Bbato in WebView " +
                    "once, then retry: $baseUrl",
            )
        }
        return doc
    }

    companion object {
        private val MANGA_REGEX = Regex("""/manga/[a-z0-9][a-z0-9\-]*""")
        private val CHAPTER_REGEX =
            Regex("""/read/[a-z0-9][a-z0-9\-]*/chapter-[0-9]+(?:\.[0-9]+)?""")
        private val CHAPTER_NUMBER_REGEX =
            Regex("""(?i)chapter\s*([0-9]+(?:\.[0-9]+)?)""")
        private val RELATIVE_REGEX = Regex("""(\d+)""")
    }
}
