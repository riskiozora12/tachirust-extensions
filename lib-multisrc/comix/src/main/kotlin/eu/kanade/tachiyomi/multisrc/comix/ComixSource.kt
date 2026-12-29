package eu.kanade.tachiyomi.multisrc.comix

import android.app.Application
import android.webkit.WebView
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Headers
import org.json.JSONArray
import org.json.JSONObject
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException
import java.net.URLEncoder
import kotlin.coroutines.resume

/**
 * Comix (https://comix.li) dedicated parser, 29 Dec 2026.
 *
 * User screenshot 29 Dec 2026 06:00 WITA: Terbaru empty, the
 * generic engine probed Madara/MangaThemesia URLs and died on
 * /series/?page=1 (404). comix.li is a JS app whose pages
 * server-render an `initial-data` JSON script:
 * - Home carries the trending top-50 (Popular) and the hot
 *   chapter_updated_at list (Latest), cards with title, url
 *   (/title/<hid>-<slug>) and poster.
 * - A title page carries full detail (authors, artists,
 *   genres, synopsis, status, first/latest chapter urls).
 * Search, the chapter list and reader pages only exist after
 * the page renders, so those three load the real page in a
 * hidden WebView (same engine/UA/cookies as the app's own
 * WebView) and read the rendered links/images from the DOM.
 * No probing, one page per screen.
 *
 * Verified live 29 Dec 2026: home 200 (trending 50, latest
 * 31), title 200 (detail + first/latest chapter urls),
 * cover 200. WebView DOM extraction is not phone-proven yet.
 * versionId = 2, host-locked, own icon.
 *
 * Audit putaran 3 HIGH-3 (29 Dec 2026): chapter links are
 * filtered to this title's own prefix
 * (/title/<hid>-<slug>/<id>-chapter-<n>, verified live from
 * firstChapterUrl/latestChapterUrl) in both the DOM script
 * and Kotlin, so recommendation/latest blocks of other
 * titles cannot leak into the chapter list.
 */
abstract class ComixSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Comix"
    override val lang = "en"
    override val baseUrl = "https://comix.li"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")

    override suspend fun getPopularManga(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val queries = fetchInitialData("$baseUrl/")
        val items = queries.keys().asSequence()
            .firstOrNull { it.contains("\"top\"") && it.contains("trending") }
            ?.let { queries.optJSONArray(it) }
            ?: throw IOException("Daftar kosong / empty list — $baseUrl/")
        return MangasPage(parseCards(items), false)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val queries = fetchInitialData("$baseUrl/")
        val items = queries.keys().asSequence()
            .firstOrNull { it.contains("chapter_updated_at") }
            ?.let { queries.optJSONObject(it)?.optJSONArray("items") }
            ?: throw IOException("Daftar kosong / empty list — $baseUrl/")
        return MangasPage(parseCards(items), false)
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val term = listOf(query.trim(), selectedGenre(filters).orEmpty())
            .filter { it.isNotBlank() }.joinToString(" ")
        if (term.isBlank()) return getLatestUpdates(page)
        if (page > 1) return MangasPage(emptyList(), false)
        val encoded = URLEncoder.encode(term, "UTF-8")
            .replace("+", "%20")
        val json = renderAndExtract(
            "$baseUrl/browse?keyword=$encoded",
            SEARCH_JS,
        ) ?: return MangasPage(emptyList(), false)
        val mangas = JSONArray(json).let { array ->
            (0 until array.length()).mapNotNull { i ->
                val item = array.optJSONObject(i) ?: return@mapNotNull null
                val url = item.optText("url") ?: return@mapNotNull null
                val title = item.optText("title")
                    ?: return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = url
                    manga.thumbnail_url = resolveUrl(item.optText("cover"))
                }
            }
        }.distinctBy { it.url }
        return MangasPage(mangas, false)
    }

    private class GenreFilter : eu.kanade.tachiyomi.source.model.Filter.Select<String>(
        "Genre",
        arrayOf("All", "Action", "Adventure", "Comedy", "Drama", "Ecchi",
            "Fantasy", "Harem", "Historical", "Horror", "Isekai", "Josei",
            "Magic", "Martial Arts", "Mature", "Mecha", "Military", "Mystery",
            "Psychological", "Romance", "School Life", "Sci-Fi", "Seinen",
            "Shoujo", "Shounen", "Slice of Life", "Sports", "Supernatural",
            "Thriller", "Tragedy", "Yaoi", "Yuri"),
    ) {
        val value: String? get() = values.getOrNull(state)?.takeIf { it != "All" }
    }

    override fun getFilterList(): FilterList = FilterList(GenreFilter())

    private fun selectedGenre(filters: FilterList): String? =
        filters.filterIsInstance<GenreFilter>().firstOrNull()?.value

    private fun resolveUrl(raw: String?): String? {
        val url = raw?.trim()?.ifEmpty { null } ?: return null
        return when {
            url.startsWith("http") -> url
            url.startsWith("//") -> "https:$url"
            url.startsWith("/") -> baseUrl + url
            else -> "$baseUrl/$url"
        }
    }

    private fun parseCards(items: JSONArray): List<SManga> =
        (0 until items.length()).mapNotNull { i ->
            val item = items.optJSONObject(i) ?: return@mapNotNull null
            val title = item.optText("title") ?: return@mapNotNull null
            val url = item.optText("url")
                ?: item.optText("hid")?.let { "/title/$it" }
                ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = url
                manga.thumbnail_url = item.optJSONObject("poster")
                    ?.let { it.optText("medium") ?: it.optText("large") }
                    ?.let { if (it.startsWith("http")) it else baseUrl + it }
            }
        }.distinctBy { it.url }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) {
            return SMangaUpdate(manga, chapters)
        }
        val pageUrl = baseUrl + manga.url
        val details = if (fetchDetails) {
            val queries = fetchInitialData(pageUrl)
            val detail = queries.keys().asSequence()
                .firstOrNull { it.contains("\"detail\"") }
                ?.let { queries.optJSONObject(it) }
                ?: throw IOException(
                    "Detail tidak ditemukan / detail not found — $pageUrl",
                )
            SManga.create().also { created ->
                created.url = manga.url
                created.title = detail.optText("title") ?: manga.title
                created.thumbnail_url = detail.optJSONObject("poster")
                    ?.let { it.optText("large") ?: it.optText("medium") }
                    ?.let { if (it.startsWith("http")) it else baseUrl + it }
                    ?: manga.thumbnail_url
                created.author = termTitles(detail.optJSONArray("authors"))
                created.artist = termTitles(detail.optJSONArray("artists"))
                created.genre = listOfNotNull(
                    termTitles(detail.optJSONArray("genres")),
                    termTitles(detail.optJSONArray("demographics")),
                ).joinToString().takeIf { it.isNotBlank() }
                created.description = detail.optText("synopsis")
                created.status = when (
                    detail.optText("status")?.lowercase()
                ) {
                    "releasing", "ongoing" -> SManga.ONGOING
                    "finished", "completed" -> SManga.COMPLETED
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
            val json = renderAndExtract(pageUrl, CHAPTERS_JS)
                ?: throw IOException(
                    "Bab tidak ditemukan / no chapters found — " +
                        "buka judul ini di WebView sekali, lalu " +
                        "kembali / open this title in WebView " +
                        "once, then retry: $pageUrl",
                )
            val ownPrefix = manga.url.trimEnd('/') + "/"
            val chapters = JSONArray(json).let { array ->
                (0 until array.length()).mapNotNull { i ->
                    val item = array.optJSONObject(i)
                        ?: return@mapNotNull null
                    val url = item.optText("url")
                        ?.removePrefix(baseUrl)
                        ?.takeIf { it.startsWith(ownPrefix) }
                        ?: return@mapNotNull null
                    val number = CHAPTER_NUMBER_REGEX.find(url)
                        ?.groupValues?.get(1)?.toFloatOrNull()
                    SChapter.create().also { chapter ->
                        chapter.url = url
                        chapter.name = item.optText("name")
                            ?.takeIf { it.length <= 80 }
                            ?: number?.let {
                                "Chapter ${formatNumber(it)}"
                            }
                            ?: "Chapter"
                        chapter.chapter_number = number ?: -1f
                    }
                }
            }.distinctBy { it.url }
                .sortedByDescending { it.chapter_number }
            if (chapters.isEmpty()) {
                throw IOException(
                    "Bab tidak ditemukan / no chapters found — " +
                        "buka judul ini di WebView sekali, lalu " +
                        "kembali / open this title in WebView " +
                        "once, then retry: $pageUrl",
                )
            }
            chapters
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val pageUrl = baseUrl + chapter.url
        val json = renderAndExtract(pageUrl, PAGES_JS)
            ?: throw IOException(
                "Tidak ada halaman gambar / no page images " +
                    "found — buka chapter di WebView / open the " +
                    "chapter in WebView: $pageUrl",
            )
        val images = JSONArray(json).let { array ->
            (0 until array.length()).mapNotNull { array.optText(it) }
        }.distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images " +
                    "found — buka chapter di WebView / open the " +
                    "chapter in WebView: $pageUrl",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, pageUrl, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private fun termTitles(array: JSONArray?): String? {
        if (array == null) return null
        return (0 until array.length())
            .mapNotNull { array.optJSONObject(it)?.optText("title") }
            .distinct().joinToString().takeIf { it.isNotBlank() }
    }

    private fun formatNumber(number: Float): String =
        if (number % 1f == 0f) number.toInt().toString()
        else number.toString()

    @Volatile private var initialCacheUrl: String? = null
    @Volatile private var initialCache: JSONObject? = null
    @Volatile private var initialCacheAt = 0L

    private suspend fun fetchInitialData(url: String): JSONObject {
        val now = System.currentTimeMillis()
        initialCache?.takeIf {
            initialCacheUrl == url && now - initialCacheAt < 60_000L
        }?.let { return it }
        val body = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry()
                .use { it.body.string() }
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException(
                "HTTP gagal / request failed: ${e.message} — $url", e,
            )
        }
        val match = INITIAL_DATA_REGEX.find(body)
            ?: throw IOException(
                "Data halaman tidak ditemukan / page data not " +
                    "found — buka Comix di WebView sekali, lalu " +
                    "coba lagi / open Comix in WebView once, " +
                    "then retry: $url",
            )
        val queries = JSONObject(match.groupValues[1])
            .optJSONObject("queries")
            ?: throw IOException("Data halaman kosong / empty page data — $url")
        initialCacheUrl = url
        initialCache = queries
        initialCacheAt = System.currentTimeMillis()
        return queries
    }

    /**
     * Loads [url] in a hidden WebView and polls [script] until
     * it returns a non-empty JSON string (the page renders its
     * lists client-side). Returns null on timeout.
     */
    private suspend fun renderAndExtract(
        url: String,
        script: String,
    ): String? = withContext(Dispatchers.Main) {
        val webView = WebView(Injekt.get<Application>())
        try {
            webView.settings.javaScriptEnabled = true
            webView.settings.domStorageEnabled = true
            headers["User-Agent"]?.let {
                webView.settings.userAgentString = it
            }
            webView.loadUrl(url)
            var result: String? = null
            var waited = 0L
            while (result == null && waited < RENDER_TIMEOUT_MS) {
                delay(RENDER_POLL_MS)
                waited += RENDER_POLL_MS
                val value = evaluate(webView, script)
                if (!value.isNullOrBlank() && value != "null" &&
                    value != "[]"
                ) {
                    result = value
                }
            }
            result
        } finally {
            webView.stopLoading()
            webView.destroy()
        }
    }

    private suspend fun evaluate(
        webView: WebView,
        script: String,
    ): String? = suspendCancellableCoroutine { continuation ->
        webView.evaluateJavascript(script) { value ->
            val decoded = value
                ?.takeIf { it != "null" }
                ?.let {
                    try {
                        JSONArray("[$it]").optText(0)
                    } catch (_: Exception) {
                        null
                    }
                }
            if (continuation.isActive) continuation.resume(decoded)
        }
    }

    companion object {
        private const val RENDER_TIMEOUT_MS = 30_000L
        private const val RENDER_POLL_MS = 750L
        private val INITIAL_DATA_REGEX = Regex(
            """<script[^>]*id="initial-data"[^>]*>(.*?)</script>""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val CHAPTER_NUMBER_REGEX =
            Regex("""-chapter-([0-9]+(?:\.[0-9]+)?)""")

        private const val SEARCH_JS = """
            (() => {
              const out = [];
              const seen = new Set();
              for (const a of document.querySelectorAll('a[href^="/title/"]')) {
                const href = a.getAttribute('href');
                if (!href || seen.has(href)) continue;
                if (/-chapter-/.test(href)) continue;
                const img = a.querySelector('img');
                const title = (a.getAttribute('title') ||
                  (img && img.alt) || a.textContent || '').trim();
                if (!title) continue;
                seen.add(href);
                out.push({url: href, title: title,
                  cover: img ? (img.currentSrc || img.src) : null});
              }
              return out.length ? JSON.stringify(out) : null;
            })()
        """

        private const val CHAPTERS_JS = """
            (() => {
              const out = [];
              const seen = new Set();
              const own = location.pathname.replace(/\/$/, '') + '/';
              for (const a of document.querySelectorAll('a[href*="-chapter-"]')) {
                const raw = a.getAttribute('href');
                if (!raw) continue;
                const href = raw.replace(location.origin, '');
                if (seen.has(href)) continue;
                if (!href.startsWith(own)) continue;
                seen.add(href);
                out.push({url: href,
                  name: (a.textContent || '').trim().replace(/\s+/g, ' ')});
              }
              return out.length ? JSON.stringify(out) : null;
            })()
        """

        private const val PAGES_JS = """
            (() => {
              const out = [];
              for (const img of document.querySelectorAll('img')) {
                const src = img.currentSrc || img.src || '';
                if (!src.startsWith('http')) continue;
                if (/\/(covers|avatars|assets)\//.test(src)) continue;
                if (img.naturalWidth && img.naturalWidth < 300) continue;
                if (!out.includes(src)) out.push(src);
              }
              return out.length ? JSON.stringify(out) : null;
            })()
        """
    }
}
