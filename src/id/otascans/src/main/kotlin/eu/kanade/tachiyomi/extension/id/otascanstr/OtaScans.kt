package eu.kanade.tachiyomi.extension.id.otascanstr

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.multisrc.hostlock.optText

import android.util.Base64
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Ota Scans (YuriLabs, yurilab.top): Indonesian NSFW Madara-theme
 * WordPress source. Live-tested 27 Dec 2026:
 *  - Archive: GET /manga/page/N/ latest, GET /popular/page/N/ popular
 *    (.manga__item cards, /series/<slug>/); genre: /series-genre/<slug>/
 *    Site ignores m_orderby (views/latest/trending/rating/alphabet all
 *    returned identical lists, verified live 29 Dec 2026), so Popular
 *    must use the site's own /popular/ archive (homepage "See All").
 *  - Search: GET /?s=<query>&post_type=wp-manga
 *  - Detail: .summary__content synopsis, .genres-content a genres;
 *    chapters via POST <series>/ajax/chapters/?t=1
 *    (li.wp-manga-chapter, premium chapters have href="#" and are
 *    skipped, free chapters proven)
 *  - Reader: images encrypted in #chapter-protector-data
 *    (CryptoJS AES, passphrase = wpmangaprotectornonce page global,
 *    EVP_BytesToKey MD5 + salt/iv in the JSON; decrypt proven locally,
 *    webp pages on yurilab.top/wp-content/uploads/WP-manga/data/...)
 * Icon: site cropped icon (chibi). versionId = 2.
 */
class OtaScans : HttpSource() {
    init { HostLock.verify() }

    override val name = "Ota Scans"
    override val baseUrl = "https://yurilab.top"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    private class GenreFilter(name: String) : Filter.TriState(name)
    private class GenreGroup(genres: List<String>) :
        Filter.Group<GenreFilter>("Genre", genres.map { GenreFilter(it) })

    override fun getFilterList(): FilterList = FilterList(GenreGroup(GENRES))

    override suspend fun getPopularManga(page: Int): MangasPage = archive(page, "popular")
    override suspend fun getLatestUpdates(page: Int): MangasPage = archive(page, "manga")

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        var genre = ""
        val excluded = mutableSetOf<String>()
        filters.forEach { filter ->
            if (filter is GenreGroup) {
                filter.state.forEach { g ->
                    when (g.state) {
                        Filter.TriState.STATE_INCLUDE -> if (genre.isBlank()) genre = g.name
                        Filter.TriState.STATE_EXCLUDE -> excluded += g.name.lowercase(Locale.ROOT)
                    }
                }
            }
        }
        val url = when {
            query.isNotBlank() -> "$baseUrl/".toHttpUrl().newBuilder()
                .addQueryParameter("s", query)
                .addQueryParameter("post_type", "wp-manga")
                .apply { if (page > 1) addQueryParameter("paged", page.toString()) }
                .build().toString()
            genre.isNotBlank() -> {
                val base = "$baseUrl/series-genre/${slug(genre)}/"
                if (page > 1) "${base}page/$page/" else base
            }
            else -> return getPopularManga(page)
        }
        return parseCards(fetchDocument(url), page, url, excluded)
    }

    private suspend fun archive(page: Int, section: String): MangasPage {
        val url = if (page > 1) "$baseUrl/$section/page/$page/" else "$baseUrl/$section/"
        return parseCards(fetchDocument(url), page, url)
    }

    private fun parseCards(
        doc: Document,
        page: Int,
        url: String,
        excluded: Set<String> = emptySet(),
    ): MangasPage {
        val mangas = doc.select(".manga__item").mapNotNull { card ->
            val link = card.selectFirst("a[href*=/series/]") ?: return@mapNotNull null
            val href = link.absUrl("href").ifBlank { link.attr("href") }
            if (!SERIES_REGEX.containsMatchIn(href)) return@mapNotNull null
            val title = card.selectFirst(".post-title h2, .post-title a, h2")?.text()?.trim()
                ?: card.selectFirst("img")?.attr("alt")?.trim()
                ?: return@mapNotNull null
            if (title.isBlank()) return@mapNotNull null
            val genres = card.select(".manga-genres a, .genre-item").map { it.text().trim() }
            if (genres.any { it.lowercase(Locale.ROOT) in excluded }) return@mapNotNull null
            SManga.create().also { created ->
                created.url = pathOf(href)
                created.title = title
                created.thumbnail_url = card.selectFirst(".manga__thumb img, img")?.let {
                    imgUrl(it.absUrl("src").ifBlank { it.attr("src") })
                }
                created.genre = genres.filter { it.isNotBlank() }.joinToString().ifBlank { null }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Tidak ada komik ditemukan / no manga parsed (.manga__item) — $url")
        }
        val hasNext = doc.selectFirst("a[href*=/page/${page + 1}/]") != null
        return MangasPage(mangas, hasNext)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val url = baseUrl + manga.url
        val doc = fetchDocument(url)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = doc.selectFirst(".post-title h1, h1")?.text()?.trim()?.ifBlank { null }
                    ?: manga.title
                created.thumbnail_url = doc.selectFirst(".summary_image img, meta[property=og:image]")
                    ?.let { if (it.tagName() == "meta") imgUrl(it.attr("content")) else imgUrl(it.absUrl("src").ifBlank { it.attr("src") }) }
                    ?: manga.thumbnail_url
                created.author = doc.selectFirst(".author-content a")?.text()?.trim()?.ifBlank { null }
                created.artist = doc.selectFirst(".artist-content a")?.text()?.trim()?.ifBlank { null }
                created.description = doc.selectFirst(".summary__content")?.text()?.trim()?.ifBlank { null }
                created.genre = doc.select(".genres-content a").map { it.text().trim() }
                    .filter { it.isNotBlank() }.distinct().joinToString().ifBlank { null }
                created.status = parseStatus(doc.selectFirst(".post-status .summary-content")?.text())
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val ajaxUrl = url.trimEnd('/') + "/ajax/chapters/?t=1"
            val html = try {
                client.newCall(POST(ajaxUrl, headers, FormBody.Builder().build()))
                    .awaitSuccessRetry().use { it.body.string() }
            } catch (e: Exception) {
                throw IOException("Chapter AJAX gagal / chapter AJAX failed: ${e.message} — $url", e)
            }
            Jsoup.parse(html, baseUrl).select("li.wp-manga-chapter").mapNotNull { row ->
                val link = row.selectFirst("a[href]") ?: return@mapNotNull null
                val href = link.absUrl("href").ifBlank { link.attr("href") }
                if (href.isBlank() || href.endsWith("#")) return@mapNotNull null
                val name = link.text().trim().lines().firstOrNull()?.trim()
                    ?: return@mapNotNull null
                if (name.isBlank()) return@mapNotNull null
                SChapter.create().also { created ->
                    created.url = pathOf(href)
                    created.name = name
                    created.chapter_number = CHAPTER_REGEX.find(name)?.groupValues?.get(1)?.toFloatOrNull()
                        ?: CHAPTER_REGEX.find(href)?.groupValues?.get(1)?.toFloatOrNull()
                        ?: -1f
                    created.date_upload = parseRelativeDate(row.selectFirst(".chapter-release-date")?.text())
                }
            }.distinctBy { it.url }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException(
                "Tidak ada chapter gratis ditemukan / no free chapters (premium terkunci?) — $url",
            )
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter)
        val html = fetchText(url)
        val doc = Jsoup.parse(html, url)
        val plain = doc.select(".reading-content .page-break img, .reading-content img.wp-manga-chapter-img")
            .mapNotNull { imgUrl(it.absUrl("src").ifBlank { it.attr("src") }) }
            .distinct()
        if (plain.isNotEmpty()) {
            return plain.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
        }
        val data = CHAPTER_DATA_REGEX.find(html)?.groupValues?.get(1)?.replace("\\/", "/")
            ?: throw IOException("Tidak ada halaman gambar / no page images (chapter_data) — $url")
        val nonce = NONCE_REGEX.find(html)?.groupValues?.get(1)
            ?: throw IOException("Nonce reader tidak ditemukan / reader nonce missing — $url")
        val images = decryptChapterData(data, nonce, url)
        if (images.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images (dekripsi kosong) — $url")
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    /** CryptoJS AES passphrase format: EVP_BytesToKey(MD5, salt) -> AES-256-CBC. */
    private fun decryptChapterData(data: String, passphrase: String, url: String): List<String> {
        return try {
            val json = JSONObject(data)
            val ciphertext = Base64.decode(json.getString("ct"), Base64.DEFAULT)
            val iv = hexToBytes(json.getString("iv"))
            val salt = hexToBytes(json.getString("s"))
            val key = evpBytesToKey(passphrase.toByteArray(Charsets.UTF_8), salt, 32)
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            val plain = String(cipher.doFinal(ciphertext), Charsets.UTF_8)
            // Plaintext is a JSON string containing a JSON array of URLs.
            val arrayText = if (plain.trim().startsWith("\"")) {
                JSONArray("[$plain]").getString(0)
            } else {
                plain
            }
            val array = JSONArray(arrayText)
            (0 until array.length()).mapNotNull { i ->
                imgUrl(array.optText(i).orEmpty().replace("\\/", "/"))
            }.distinct()
        } catch (e: Exception) {
            throw IOException("Gagal dekripsi reader / reader decrypt failed: ${e.message} — $url", e)
        }
    }

    private fun evpBytesToKey(password: ByteArray, salt: ByteArray, keyLength: Int): ByteArray {
        val md5 = MessageDigest.getInstance("MD5")
        var derived = ByteArray(0)
        var previous = ByteArray(0)
        while (derived.size < keyLength) {
            md5.reset()
            md5.update(previous)
            md5.update(password)
            md5.update(salt)
            previous = md5.digest()
            derived += previous
        }
        return derived.copyOf(keyLength)
    }

    private fun hexToBytes(hex: String): ByteArray =
        hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun parseStatus(text: String?): Int = when {
        text == null -> SManga.UNKNOWN
        text.contains("ongoing", true) || text.contains("berjalan", true) -> SManga.ONGOING
        text.contains("completed", true) || text.contains("tamat", true) -> SManga.COMPLETED
        text.contains("hiatus", true) -> SManga.ON_HIATUS
        else -> SManga.UNKNOWN
    }

    private suspend fun fetchText(url: String): String = try {
        client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    private suspend fun fetchDocument(url: String): Document = Jsoup.parse(fetchText(url), url)

    private fun pathOf(href: String): String =
        href.removePrefix(baseUrl).ifBlank { "/" }.let { if (it.startsWith("/")) it else "/$it" }

    private fun imgUrl(url: String): String? = when {
        url.isBlank() || url.startsWith("data:") -> null
        url.startsWith("//") -> "https:$url"
        url.startsWith("/") -> baseUrl + url
        else -> url
    }

    private fun slug(name: String): String =
        name.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-')

    private fun parseRelativeDate(text: String?): Long {
        if (text.isNullOrBlank()) return 0L
        val amount = Regex("(\\d+)").find(text)?.groupValues?.get(1)?.toLongOrNull() ?: return 0L
        val day = 86_400_000L
        val ago = when {
            text.contains("menit", true) || text.contains("minute", true) -> amount * 60_000L
            text.contains("jam", true) || text.contains("hour", true) -> amount * 3_600_000L
            text.contains("hari", true) || text.contains("day", true) -> amount * day
            text.contains("minggu", true) || text.contains("week", true) -> amount * 7 * day
            text.contains("bulan", true) || text.contains("month", true) -> amount * 30 * day
            text.contains("tahun", true) || text.contains("year", true) -> amount * 365 * day
            else -> return 0L
        }
        return System.currentTimeMillis() - ago
    }

    companion object {
        private val SERIES_REGEX = Regex("/series/[^/]+/?$")
        private val CHAPTER_REGEX = Regex("(\\d+(?:\\.\\d+)?)")
        private val CHAPTER_DATA_REGEX = Regex("""var chapter_data='([^']+)'""")
        private val NONCE_REGEX = Regex("""wpmangaprotectornonce='([^']+)'""")
        private val GENRES = listOf(
            "Action", "Adult", "Adventure", "Comedy", "Drama", "Ecchi", "Fantasy",
            "Full Color", "Futanari", "Girls Love", "Historical", "Horror",
            "Josei", "Magic", "Mature", "Romance", "School Life", "Seinen",
            "Shoujo", "Shoujo Ai", "Slice of Life", "Smut", "Supernatural",
            "Webtoon", "Yuri",
        )
    }
}
