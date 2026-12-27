package eu.kanade.tachiyomi.extension.id.komikindoidtr

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale

/**
 * KomikIndoID: komikindo.sh -> komikindo.lat -> komikindo.to (27 Dec 2026);
 * daftar /komik-terbaru/, genre /komik/?genre={Nama}&urut=terbaru,
 * cari /komik/?s=, detail /komik/{slug}/.
 * Cards are a.bookcard with the title in an inner h3 and a placeholder
 * cover img (alt "Belum ada Gambar", src /ki/belum-ada-gambar.svg) —
 * never use that alt as the title (user screenshot 27 Dec 2026 night).
 * Custom HttpSource (SSR HTML), live-tested via curl Chrome UA 27 Dec 2026.
 * versionId = 2. Own extension + site logo icon.
 */
class KomikIndoID : HttpSource() {
    init { HostLock.verify() }

    override val name = "KomikIndoID"
    override val baseUrl = "https://komikindo.to"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    @Volatile private var popularMode = false

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    private class GenreFilter : Filter.Select<String>("Genre", GENRE_NAMES) {
        val value: String get() = GENRE_VALUES[state]
    }

    override fun getFilterList(): FilterList = FilterList(GenreFilter())

    override suspend fun getPopularManga(page: Int): MangasPage {
        popularMode = true
        return browse(page, "", "")
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        popularMode = false
        return browse(page, "", "")
    }

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        popularMode = false
        var genre = ""
        filters.forEach { if (it is GenreFilter) genre = it.value }
        return browse(page, query, genre)
    }

    private fun listUrl(page: Int, query: String, genre: String): String = when {
        genre.isNotBlank() -> "$baseUrl/komik/?genre=" + enc(genre) +
            "&urut=terbaru" + if (page > 1) "&page=$page" else ""
        query.isNotBlank() -> "$baseUrl/komik/?s=" + enc(query) +
            if (page > 1) "&page=$page" else ""
        else -> "$baseUrl/komik-terbaru/" + if (page > 1) "page/$page/" else ""
    }

    private suspend fun browse(page: Int, query: String, genre: String): MangasPage {
        val doc = fetchDocument(listUrl(page, query, genre))
        val mangas = parseCards(doc)
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Tidak ada komik ditemukan / no manga found — $name")
        }
        val hasNext = mangas.isNotEmpty() && doc.select("a[href]").any { a ->
            val href = a.attr("href")
            href.contains("/page/${page + 1}") || href.contains("page=${page + 1}") ||
                a.text().contains("Berikutnya", true) || a.text().equals("Next", true)
        }
        return MangasPage(mangas, hasNext)
    }

    private fun parseCards(doc: Document): List<SManga> {
        val seen = mutableSetOf<String>()
        val result = mutableListOf<SManga>()
        for (a in doc.select("a[href]")) {
            val path = pathOf(a.attr("abs:href").ifBlank { a.attr("href") })
            if (!DETAIL_REGEX.matches(path)) continue
            val slug = path.trim('/').substringAfterLast('/')
            if (RESERVED_REGEX.matches(slug)) continue
            if (!seen.add(path)) continue
            val img = a.selectFirst("img") ?: a.parents().take(3)
                .firstNotNullOfOrNull { it.selectFirst("img") }
            // Title lives in the card's h3; img alt is the placeholder
            // text "Belum ada Gambar" on this site, never a title.
            val title = cleanTitle(
                a.selectFirst("h3, h2")?.text()?.ifBlank { null }
                    ?: a.attr("title").ifBlank { null }
                    ?: img?.attr("alt")?.takeUnless {
                        it.isBlank() || it.contains("Belum ada Gambar", true)
                    }
                    ?: "",
            )
            if (title.isBlank()) continue
            result += SManga.create().apply {
                url = path
                this.title = title
                thumbnail_url = img?.let { imageUrl(it) }
            }
        }
        return result
    }

    private fun cleanTitle(raw: String): String {
        var t = raw.replace(Regex("\\s+"), " ").trim()
        t = t.removePrefix("Komik ").removePrefix("Baca ")
        // Card text often appends chapter/rating info after the title.
        t = t.split(Regex("(?i)\\bchapter\\s+\\d")).first().trim()
        return t
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val details = if (fetchDetails) {
            SManga.create().apply {
                url = manga.url
                title = doc.select("h1").map { it.text().trim() }
                    .firstOrNull { it.isNotBlank() && !it.equals(name, true) }
                    ?.let { cleanTitle(it) } ?: manga.title
                thumbnail_url = doc.selectFirst("meta[property=og:image]")?.attr("content")
                    ?.takeUnless {
                        it.isBlank() || it.contains("belum-ada-gambar", true) ||
                            it.contains("/ki/hero", true)
                    }
                    ?: doc.select("img").firstOrNull {
                        val s = imageUrl(it) ?: ""
                        s.isNotBlank() && !PAGE_EXCLUDE.containsMatchIn(s)
                    }?.let { imageUrl(it) }
                    ?: manga.thumbnail_url
                val metaDesc = doc.selectFirst("meta[name=description]")?.attr("content")
                    ?.trim().orEmpty()
                val bodyDesc = doc.select("p").map { it.text().trim() }
                    .filter { it.length > 80 }.maxByOrNull { it.length }.orEmpty()
                description = bodyDesc.ifBlank { metaDesc }.ifBlank { null }
                genre = doc.select("a[href]").filter { a ->
                    val h = a.attr("href")
                    (h.contains("genre", true) || h.contains("/tag", true)) &&
                        a.text().trim().length in 2..30
                }.map { it.text().trim() }.distinct().joinToString().ifBlank { null }
                val text = doc.body()?.text().orEmpty()
                author = Regex("(?i)(?:penulis|author|pengarang)\\s*[:：]\\s*([^·|]{2,60})")
                    .find(text)?.groupValues?.get(1)?.trim()?.ifBlank { null }
                status = when {
                    text.contains("Completed", true) || text.contains("Tamat", true) -> SManga.COMPLETED
                    text.contains("Hiatus", true) -> SManga.ON_HIATUS
                    text.contains("Ongoing", true) || text.contains("Berjalan", true) ||
                        text.contains("Sedang Berjalan", true) -> SManga.ONGOING
                    else -> SManga.UNKNOWN
                }
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) parseChapters(doc) else chapters
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter ditemukan / no chapters — ${manga.url}")
        }
        return SMangaUpdate(details, chapterList)
    }

    private fun parseChapters(doc: Document): List<SChapter> {
        val seen = mutableSetOf<String>()
        val result = mutableListOf<SChapter>()
        for (a in doc.select("a[href]")) {
            val path = pathOf(a.attr("abs:href").ifBlank { a.attr("href") })
            if (!CHAPTER_REGEX.matches(path)) continue
            if (!seen.add(path)) continue
            val number = Regex("(?i)chapter[- ]?(\\d+(?:\\.\\d+)?)").find(path)
                ?.groupValues?.get(1)?.toFloatOrNull()
                ?: Regex("(?i)chapter\\s+(\\d+(?:\\.\\d+)?)").find(a.text())
                    ?.groupValues?.get(1)?.toFloatOrNull()
                ?: path.trim('/').substringAfterLast('/').toFloatOrNull()
                ?: -1f
            val label = a.text().replace(Regex("\\s+"), " ").trim()
            result += SChapter.create().apply {
                url = path
                name = when {
                    label.contains("chapter", true) && label.length <= 60 -> label
                    number >= 0 -> "Chapter " + trimNumber(number)
                    else -> "Chapter"
                }
                chapter_number = number
            }
        }
        return result.sortedByDescending { it.chapter_number }
    }

    private fun trimNumber(n: Float): String =
        if (n % 1f == 0f) n.toInt().toString() else n.toString()

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        val urls = doc.select("img").mapNotNull { imageUrl(it) }
            .filter { it.startsWith("http") && !PAGE_EXCLUDE.containsMatchIn(it) }
            .distinct()
        if (urls.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        return urls.mapIndexed { index, imageUrl -> Page(index, getChapterUrl(chapter), imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document {
        val body = try {
            client.newCall(GET(url, headers)).awaitSuccess().use { it.body.string() }
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        return Jsoup.parse(body, url)
    }

    private fun imageUrl(img: Element): String? {
        val candidates = listOf(
            img.attr("abs:data-src"), img.attr("abs:data-lazy-src"),
            img.attr("abs:src"),
            img.attr("srcset").split(",").firstOrNull()?.trim()?.substringBefore(" ")
                ?.let { if (it.startsWith("http")) it else baseUrl + it } ?: "",
        )
        return candidates.firstOrNull {
            it.isNotBlank() && !it.startsWith("data:") &&
                !it.contains("logo", true) && !it.contains("avatar", true) &&
                !it.contains("belum-ada-gambar", true) &&
                !it.substringBefore("?").endsWith(".svg", true)
        }
    }

    private fun pathOf(url: String): String {
        val noQuery = url.substringBefore("?").substringBefore("#")
        return if (noQuery.startsWith("http")) {
            "/" + noQuery.removePrefix("https://").removePrefix("http://")
                .substringAfter("/", "")
        } else {
            noQuery
        }
    }

    private fun enc(text: String): String =
        URLEncoder.encode(text, "UTF-8").replace("+", "%20")

    companion object {
        private val DETAIL_REGEX = Regex("^/komik/[^/]+/$")
        private val CHAPTER_REGEX = Regex("^/[^/]+-chapter-[^/]+/$")
        private val RESERVED_REGEX = Regex("(?i)daftar-genre")
        private val PAGE_EXCLUDE = Regex("(?i)logo|mark\\.svg|belum-ada-gambar|\\.svg|\\.gif|avatar|dmca")
        private val GENRE_NAMES = arrayOf("Semua", "Action", "Adventure", "Comedy", "Drama", "Fantasy", "Historical", "Horror", "Isekai", "Mystery", "Psychological", "Romance", "Sci-Fi", "Shounen", "Slice of Life", "Thriller", "Tragedy", "Wuxia", "Yuri")
        // Site genre pills use display names: /komik/?genre=Action
        private val GENRE_VALUES = arrayOf("", "Action", "Adventure", "Comedy", "Drama", "Fantasy", "Historical", "Horror", "Isekai", "Mystery", "Psychological", "Romance", "Sci-Fi", "Shounen", "Slice of Life", "Thriller", "Tragedy", "Wuxia", "Yuri")
    }
}
