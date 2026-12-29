package eu.kanade.tachiyomi.extension.id.softkomiktr

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.multisrc.hostlock.optText

import android.util.Base64
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import java.util.Locale
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLDecoder
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Softkomik (softkomik.app): Next.js SSR, live-tested 27 Dec 2026.
 * List /komik/list?page=<n>, search /komik/list?name=<query>, genre
 * /komik/genre/<Name>, detail /<slug>-bahasa-indonesia with chapters
 * /<slug>-bahasa-indonesia/chapter/<nnn>. The reader page embeds an
 * encrypted __NEXT_DATA__ payload (props.pageProps._stk, CryptoJS
 * AES passphrase format "Salted__", passphrase shipped in the site's
 * public JS bundle); decrypting it yields imgList[] relative paths
 * served from psy1.komik.im (or image.komik.im/softkomik when
 * data.storageInter2 is set). Verified locally against a live
 * chapter (28 images). Own extension + site icon (/icon-192.png).
 */
class Softkomik : HttpSource() {
    init { HostLock.verify() }

    override val name = "Softkomik"
    override val baseUrl = "https://softkomik.app"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")


    private class TypeFilter : Filter.Select<String>("Tipe", TYPE_NAMES) {
        val value: String get() = TYPE_VALUES[state]
    }
    private class GenreFilter(name: String) : Filter.TriState(name)
    private class GenreGroup(genres: List<String>) :
        Filter.Group<GenreFilter>("Genre", genres.map { GenreFilter(it) })

    override fun getFilterList(): FilterList = FilterList(TypeFilter(), GenreGroup(GENRES))

    override suspend fun getPopularManga(page: Int): MangasPage {
        // EXT-9.3: homepage "Populer Hari Ini" section; the list
        // endpoint ignores sort params (live-checked 29 Dec 2026).
        if (page > 1) return MangasPage(emptyList(), false)
        val doc = fetchDocument("$baseUrl/")
        val heading = doc.select("h1, h2, h3, div, span").firstOrNull {
            it.ownText().contains("Populer Hari Ini", true)
        }
        val section = heading?.parents()?.firstOrNull { parent ->
            parent.select("a[href*=-bahasa-indonesia]").size >= 3
        }
        val mangas = if (section != null) {
            parseCards(org.jsoup.Jsoup.parse(section.html(), baseUrl))
        } else {
            parseCards(doc)
        }
        if (mangas.isEmpty()) {
            throw IOException("Tidak ada hasil populer / no popular results — $baseUrl/")
        }
        return MangasPage(mangas, false)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        fetchCards("$baseUrl/komik/list?page=$page", page)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val included = mutableListOf<String>()
        var type = ""
        val excluded = mutableSetOf<String>()
        filters.forEach { filter ->
            if (filter is TypeFilter) type = filter.value
            if (filter is GenreGroup) {
                filter.state.forEach { g ->
                    when (g.state) {
                        Filter.TriState.STATE_INCLUDE -> included += g.name
                        Filter.TriState.STATE_EXCLUDE ->
                            excluded += g.name.lowercase(Locale.ROOT)
                    }
                }
            }
        }
        val genre = included.firstOrNull().orEmpty()
        val url = when {
            type.isNotBlank() && genre.isBlank() && query.isBlank() ->
                "$baseUrl/komik/type/$type" + if (page > 1) "?page=$page" else ""
            genre.isNotBlank() -> "$baseUrl/komik/genre/${genre.replace(" ", "%20")}" +
                if (page > 1) "?page=$page" else ""
            query.isNotBlank() -> "$baseUrl/komik/list".toHttpUrl().newBuilder()
                .addQueryParameter("name", query)
                .apply { if (page > 1) addQueryParameter("page", page.toString()) }
                .build().toString()
            else -> "$baseUrl/komik/list?page=$page"
        }
        val result = fetchCards(url, page)
        val extra = included.drop(1).map { it.lowercase(Locale.ROOT) }
        val filtered = result.mangas.filter { manga ->
            val genres = manga.genre.orEmpty().split(",")
                .map { it.trim().lowercase(Locale.ROOT) }
            (extra.isEmpty() || genres.containsAll(extra)) &&
                genres.none { it in excluded } &&
                (genre.isBlank() || query.isBlank() ||
                    manga.title.contains(query.trim(), true))
        }
        return MangasPage(filtered, result.hasNextPage)
    }

    private suspend fun fetchCards(url: String, page: Int): MangasPage {
        val doc = fetchDocument(url)
        val mangas = parseCards(doc)
        if (mangas.isEmpty()) {
            if (page == 1) throw IOException("Tidak ada hasil / no results — $url")
            return MangasPage(emptyList(), false)
        }
        val hasNext = doc.select("a[href]").any { a ->
            Regex("[?&]page=(\\d+)").find(a.attr("href"))
                ?.groupValues?.get(1)?.toIntOrNull() == page + 1
        }
        return MangasPage(mangas, hasNext)
    }

    private fun parseCards(doc: Document): List<SManga> {
        val byUrl = linkedMapOf<String, SManga>()
        doc.select("a[href*=-bahasa-indonesia]").forEach { link ->
            val path = pathOf(link.absUrl("href"))
            if (!DETAIL_REGEX.matches(path)) return@forEach
            val img = link.selectFirst("img")
            val title = listOf(
                img?.attr("alt") ?: "",
                link.attr("title"),
                link.selectFirst("h1, h2, h3, h4")?.text() ?: "",
            ).firstOrNull { it.isNotBlank() }?.trim() ?: return@forEach
            if (path !in byUrl) {
                byUrl[path] = SManga.create().also { created ->
                    created.url = path
                    created.title = title
                    created.thumbnail_url = img?.let { unwrapNextImage(it.absUrl("src")) }
                }
            }
        }
        return byUrl.values.toList()
    }

    /** /_next/image?url=<encoded>&w=.. -> the original cover URL. */
    private fun unwrapNextImage(src: String): String? {
        if (src.isBlank()) return null
        if (!src.contains("/_next/image")) return src
        val encoded = src.substringAfter("url=", "").substringBefore("&")
        if (encoded.isBlank()) return src
        return runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrDefault(src)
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
                created.genre = doc.select("a[href*=/komik/genre/]").map { it.text().trim() }
                    .filter { it.isNotBlank() }.distinct().joinToString().ifBlank { null }
                val text = doc.body().text()
                created.author = Regex("Author\\s+([^\\n]+)").find(text)?.groupValues?.get(1)
                    ?.trim()?.ifBlank { null }
                created.status = when {
                    text.contains("ongoing", true) -> SManga.ONGOING
                    text.contains("completed", true) || text.contains("tamat", true) ->
                        SManga.COMPLETED
                    text.contains("hiatus", true) -> SManga.ON_HIATUS
                    else -> SManga.UNKNOWN
                }
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select("a[href*=/chapter/]").mapNotNull { link ->
                val path = pathOf(link.absUrl("href"))
                if (!path.startsWith(manga.url.trimEnd('/') + "/")) return@mapNotNull null
                val match = CHAPTER_REGEX.find(path) ?: return@mapNotNull null
                val numberText = match.groupValues[1]
                SChapter.create().also { created ->
                    created.url = path
                    created.name = "Chapter $numberText"
                    created.chapter_number = numberText.toFloatOrNull() ?: -1f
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
        val html = fetchString(url)
        val stk = NEXT_DATA_REGEX.find(html)?.groupValues?.get(1)
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?.optJSONObject("props")?.optJSONObject("pageProps")
            ?.optText("_stk").orEmpty()?.ifBlank { null }
            ?: throw IOException("Reader terenkripsi tidak lengkap / encrypted reader missing — $url")
        val payload = try {
            JSONObject(decryptCryptoJs(stk, PASSPHRASE))
        } catch (e: Exception) {
            throw IOException("Gagal dekripsi reader / reader decrypt failed — $url", e)
        }
        val imgList = payload.optJSONArray("imgList") ?: JSONArray()
        val storageInter2 = payload.optJSONObject("data")
            ?.optJSONObject("data")?.optBoolean("storageInter2") ?: false
        val host = if (storageInter2) {
            "https://image.komik.im/softkomik"
        } else {
            "https://psy1.komik.im"
        }
        val images = (0 until imgList.length()).mapNotNull { i ->
            val path = imgList.optText(i).orEmpty()
            when {
                path.isBlank() -> null
                path.startsWith("http") -> path
                else -> "$host/${path.trimStart('/')}"
            }
        }
        if (images.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — $url")
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    /** CryptoJS AES.decrypt(ciphertext, passphrase): EVP_BytesToKey MD5. */
    private fun decryptCryptoJs(base64: String, passphrase: String): String {
        val raw = Base64.decode(base64, Base64.DEFAULT)
        require(raw.size > 16 && String(raw.copyOfRange(0, 8), Charsets.US_ASCII) == "Salted__") {
            "bad salt header"
        }
        val salt = raw.copyOfRange(8, 16)
        val data = raw.copyOfRange(16, raw.size)
        val password = passphrase.toByteArray(Charsets.UTF_8)
        val md5 = MessageDigest.getInstance("MD5")
        var derived = ByteArray(0)
        var previous = ByteArray(0)
        while (derived.size < 48) {
            md5.reset()
            md5.update(previous)
            md5.update(password)
            md5.update(salt)
            previous = md5.digest()
            derived += previous
        }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(derived.copyOfRange(0, 32), "AES"),
            IvParameterSpec(derived.copyOfRange(32, 48)),
        )
        return String(cipher.doFinal(data), Charsets.UTF_8)
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchString(url: String): String = try {
        client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    private suspend fun fetchDocument(url: String): Document = Jsoup.parse(fetchString(url), url)

    private fun pathOf(href: String): String = runCatching {
        href.toHttpUrl().encodedPath
    }.getOrDefault(href.trim().removePrefix(baseUrl))

    companion object {
        private val DETAIL_REGEX = Regex("^/[^/]+-bahasa-indonesia/?$")
        private val CHAPTER_REGEX = Regex("/chapter/([0-9]+(?:\\.[0-9]+)?)")
        private val NEXT_DATA_REGEX = Regex(
            "<script id=\"__NEXT_DATA__\"[^>]*>(.*?)</script>",
            RegexOption.DOT_MATCHES_ALL,
        )

        // Public passphrase shipped in the site's reader JS bundle
        // (NEXT_PUBLIC_ENCRYPTION_KEY fallback, live 27 Dec 2026).
        private const val PASSPHRASE = "nYTInq9MwR4pWa8yeXtu/2iO3t9nGP65WHpWEvqpEdU="

        private val TYPE_NAMES = arrayOf("Semua", "Manga", "Manhwa", "Manhua")
        private val TYPE_VALUES = arrayOf("", "manga", "manhwa", "manhua")
        private val GENRES = listOf(
            "Action", "Adult", "Adventure", "Comedy", "Drama", "Ecchi", "Fantasy",
            "Harem", "Historical", "Horror", "Isekai", "Josei", "Martial Arts",
            "Mature", "Mecha", "Murim", "Mystery", "Psychological", "Romance",
            "School Life", "Sci-Fi", "Seinen", "Shoujo", "Shounen", "Slice of Life",
            "Smut", "Sports", "Supernatural", "Thriller", "Tragedy", "Wuxia",
            "Yaoi", "Yuri",
        )
    }
}
