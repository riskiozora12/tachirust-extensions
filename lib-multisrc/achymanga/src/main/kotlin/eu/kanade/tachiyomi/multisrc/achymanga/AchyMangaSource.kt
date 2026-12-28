package eu.kanade.tachiyomi.multisrc.achymanga

import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLEncoder
import java.util.Base64
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/**
 * AchyManga (https://achymanga.online) dedicated parser,
 * 29 Dec 2026. Adapted from the upstream Keiyoushi AchyManga
 * source (Apache-2.0) to this repo's HttpSource API.
 *
 * User screenshot: detail renders but "no chapters found".
 * The modules used the generic engine, but AchyManga is a
 * custom Astro site: catalogue cards a[data-series-card]
 * (data-title/data-cover/data-idioma/data-tipo), detail
 * chapters #grid-caps a[data-num] linking
 * /manga/<hash>/<slug>/capitulo-<n>, and reader pages in an
 * XOR-obfuscated manifest (#datos-manifiesto-d, key and 4x4
 * tile permutation in the inline reader script). Scrambled
 * pages (?s=1 / _s.webp) are descrambled in an interceptor,
 * same tile math as the site's canvas reader.
 *
 * Verified live 29 Dec 2026 via impit_tls: /catalogo
 * (82 es cards), /catalogo?idioma=en (6 en cards),
 * /catalogo?q=kashita (1 card), /populares (18 ranked
 * cards, no data-series-card), detail Kashita Maryoku wa
 * (43 chapters #grid-caps), reader capitulo-1 manifest
 * decrypts to 23 plain webp pages; Jimoto capitulo-1
 * manifest pages carry ?s=1 (scrambled). Novels
 * (data-tipo=novela) are text/audio, left out.
 * versionId = 2, host-locked, own icon.
 */
abstract class AchyMangaSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "AchyManga"
    override val baseUrl = "https://achymanga.online"
    override val supportsLatest = true
    override val versionId = 2

    override val client: OkHttpClient by lazy {
        super.client.newBuilder()
            .addInterceptor(::descrambleImage)
            .build()
    }

    // No UA override: app UA must match WebView UA.
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", if (lang == "es") "es-ES,es;q=0.9" else "en-US,en;q=0.9")

    // The site only ranks its Spanish series; English
    // popular falls back to the English catalogue.
    override suspend fun getPopularManga(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        return if (lang == "es") {
            val doc = fetchDocument("$baseUrl/populares?adulto=0")
            val mangas = doc.select("a[href^=/manga/]")
                .mapNotNull { card ->
                    // Ranked cards carry h3; the top-3 hero
                    // cards only carry the title as img alt.
                    val title = card.selectFirst("h3")?.text()?.trim()
                        ?.takeIf { it.isNotBlank() }
                        ?: card.selectFirst("img")?.attr("alt")?.trim()
                            ?.takeIf { it.isNotBlank() }
                        ?: return@mapNotNull null
                    val url = normalizeUrl(card.attr("href"))
                    if (!SERIES_REGEX.matches(url)) return@mapNotNull null
                    SManga.create().also { manga ->
                        manga.title = title
                        manga.url = url
                        manga.thumbnail_url = card.selectFirst("img")
                            ?.absUrl("src")?.takeIf { it.startsWith("http") }
                    }
                }.distinctBy { it.url }
            if (mangas.isEmpty()) {
                throw IOException("Daftar kosong / empty list — $baseUrl/populares")
            }
            MangasPage(mangas, false)
        } else {
            parseSeriesList(fetchDocument(catalogueUrl()))
        }
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        return parseSeriesList(
            fetchDocument(catalogueUrl() + "&orden=actualizadas"),
        )
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val url = catalogueUrl() + if (query.isNotBlank()) {
            "&q=" + URLEncoder.encode(query.trim(), "UTF-8")
                .replace("+", "%20")
        } else {
            ""
        }
        return parseSeriesList(fetchDocument(url), emptyIsError = false)
    }

    private fun catalogueUrl() =
        "$baseUrl/catalogo?idioma=$lang&adulto=0"

    // Every list fits on one page; novels are text, left out.
    private fun parseSeriesList(
        doc: Document,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val mangas = doc.select("a[data-series-card]")
            .filter {
                it.attr("data-tipo") != "novela" &&
                    it.attr("data-idioma") == lang
            }
            .mapNotNull { card ->
                val title = card.attr("data-title").trim()
                    .takeIf { it.isNotBlank() } ?: return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = normalizeUrl(card.attr("href"))
                    manga.thumbnail_url = card.attr("data-cover")
                        .takeIf { it.startsWith("http") }
                    manga.author = card.attr("data-author")
                        .takeIf { it.isNotBlank() }
                }
            }.distinctBy { it.url }
        if (mangas.isEmpty() && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $baseUrl/catalogo")
        }
        return MangasPage(mangas, false)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val details = if (fetchDetails) parseDetails(doc, manga) else manga
        val chapterList = if (fetchChapters) {
            doc.select("#grid-caps a[data-num]").map { link ->
                SChapter.create().also { chapter ->
                    chapter.url = normalizeUrl(link.attr("href"))
                    chapter.name = link.selectFirst("span")?.text()?.trim()
                        ?.takeIf { it.isNotBlank() }
                        ?: "Capítulo ${link.attr("data-num")}"
                    chapter.chapter_number =
                        link.attr("data-num").toFloatOrNull() ?: -1f
                    chapter.date_upload =
                        parseRelativeDate(link.selectFirst("p")?.text())
                }
            }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException(
                "Tidak ada bab ditemukan / no chapters found — " +
                    "${baseUrl + manga.url}",
            )
        }
        return SMangaUpdate(details, chapterList)
    }

    private fun parseDetails(doc: Document, manga: SManga): SManga {
        val title = doc.selectFirst("h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException(
                "Judul tidak ditemukan / title not found — ${manga.url}",
            )
        return SManga.create().also { created ->
            created.url = manga.url
            created.title = title
            created.author = doc.selectFirst("h1 + p a")?.text()?.trim()
                ?: doc.selectFirst("h1 + p")?.text()?.trim()
                    ?.takeIf { it.isNotBlank() }
            created.genre = doc.select("a[href*=genero=]")
                .map { it.text().trim() }
                .filter { it.isNotBlank() }.distinct()
                .joinToString().takeIf { it.isNotBlank() }
            created.status = when (
                doc.select("span").firstOrNull {
                    it.text().trim().lowercase() in STATUS_WORDS
                }?.text()?.trim()?.lowercase()
            ) {
                "en curso", "ongoing" -> SManga.ONGOING
                "finalizada", "finalizado", "completed" -> SManga.COMPLETED
                "en pausa", "hiatus" -> SManga.ON_HIATUS
                "cancelado", "cancelled" -> SManga.CANCELLED
                else -> SManga.UNKNOWN
            }
            created.thumbnail_url = doc.selectFirst("main img")
                ?.absUrl("src")?.takeIf { it.startsWith("http") }
                ?: manga.thumbnail_url
            created.description = doc.selectFirst("#sinopsis")
                ?.text()?.trim()?.takeIf { it.isNotBlank() }
            created.initialized = true
        }
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val doc = fetchDocument(url)
        val reader = doc.select("script:not([src])")
            .firstOrNull { MANIFEST_KEY_REGEX.containsMatchIn(it.data()) }
            ?.data()
            ?: throw IOException(
                "Manifest reader tidak ditemukan / reader manifest " +
                    "not found — buka bab di WebView / open the " +
                    "chapter in WebView: $url",
            )
        val key = MANIFEST_KEY_REGEX.find(reader)!!.groupValues[1]
            .encodeToByteArray()
        val permutation = PERMUTATION_REGEX.find(reader)
            ?.groupValues?.get(1)?.replace(" ", "")
        val manifest = doc.selectFirst("#datos-manifiesto-d")?.data()
            ?: throw IOException(
                "Manifest halaman kosong / empty page manifest — $url",
            )
        val pages = decryptManifest(manifest, key)
        if (pages.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — $url",
            )
        }
        return pages.mapIndexed { index, pageUrl ->
            val scrambled = "?s=1" in pageUrl ||
                pageUrl.substringBefore('?').endsWith("_s.webp")
            val imageUrl = if (scrambled && permutation != null) {
                "$pageUrl#$permutation"
            } else {
                pageUrl
            }
            Page(index, url, imageUrl)
        }
    }

    // Manifest: {"d":"<base64url>"}; XOR with the reader key,
    // then a JSON array of page URLs.
    private fun decryptManifest(manifest: String, key: ByteArray): List<String> {
        val encoded = MANIFEST_D_REGEX.find(manifest)?.groupValues?.get(1)
            ?: return emptyList()
        val raw = runCatching {
            Base64.getMimeDecoder().decode(
                encoded.replace('-', '+').replace('_', '/'),
            )
        }.getOrNull() ?: return emptyList()
        val decoded = ByteArray(raw.size) { i ->
            (raw[i].toInt() xor key[i % key.size].toInt()).toByte()
        }
        return PAGE_URL_REGEX.findAll(String(decoded, Charsets.UTF_8))
            .map { it.value.replace("\\/", "/") }
            .filter { it.startsWith("http") }
            .toList()
    }

    // Scrambled pages are cut into a 4x4 tile grid (tile
    // sizes rounded down to 8px, margins kept), same as the
    // site's canvas reader. The permutation rides in the
    // image URL fragment set by getPageList.
    private fun descrambleImage(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val permutation = request.url.fragment
            ?.split(',')?.mapNotNull { it.toIntOrNull() }
            ?.takeIf { it.size == GRID * GRID }
            ?: return chain.proceed(request)
        val response = chain.proceed(request)
        if (!response.isSuccessful) return response
        val image = response.use {
            BitmapFactory.decodeStream(it.body.byteStream())
        } ?: throw IOException("Failed to decode image")
        val result = image.copy(Bitmap.Config.ARGB_8888, true)
        val tileWidth = TILE_STEP * (image.width / (GRID * TILE_STEP))
        val tileHeight = TILE_STEP * (image.height / (GRID * TILE_STEP))
        if (tileWidth > 0 && tileHeight > 0) {
            val pixels = IntArray(tileWidth * tileHeight)
            permutation.forEachIndexed { tile, original ->
                image.getPixels(
                    pixels, 0, tileWidth,
                    tile % GRID * tileWidth, tile / GRID * tileHeight,
                    tileWidth, tileHeight,
                )
                result.setPixels(
                    pixels, 0, tileWidth,
                    original % GRID * tileWidth,
                    original / GRID * tileHeight,
                    tileWidth, tileHeight,
                )
            }
        }
        image.recycle()
        val output = Buffer()
        result.compress(Bitmap.CompressFormat.JPEG, 90, output.outputStream())
        result.recycle()
        return response.newBuilder()
            .removeHeader("Content-Length")
            .removeHeader("Content-Type")
            .body(output.asResponseBody(JPEG, output.size))
            .build()
    }

    private fun parseRelativeDate(text: String?): Long {
        val match = RELATIVE_DATE_REGEX.find(text ?: return 0L) ?: return 0L
        val amount = match.groupValues[1].toLongOrNull() ?: return 0L
        val unit = match.groupValues[2].lowercase()
        val chronoUnit = when {
            unit.startsWith("sem") || unit.startsWith("week") -> ChronoUnit.WEEKS
            unit.startsWith("mes") || unit.startsWith("mo") -> ChronoUnit.MONTHS
            unit.startsWith("min") -> ChronoUnit.MINUTES
            unit.startsWith("h") -> ChronoUnit.HOURS
            unit.startsWith("d") -> ChronoUnit.DAYS
            unit.startsWith("a") || unit.startsWith("y") -> ChronoUnit.YEARS
            unit.startsWith("s") -> ChronoUnit.SECONDS
            else -> return 0L
        }
        return ZonedDateTime.now().minus(amount, chronoUnit)
            .toInstant().toEpochMilli()
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl).substringBefore("?")
            .trimEnd('/')
        return if (path.startsWith("/")) path else "/$path"
    }

    private suspend fun fetchDocument(url: String): Document {
        val body = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry()
                .use { it.body.string() }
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
        val doc = Jsoup.parse(body, url)
        if ("just a moment" in doc.title().lowercase()) {
            throw IOException(
                "Cloudflare meminta verifikasi / verification " +
                    "required — buka AchyManga di WebView sekali, " +
                    "lalu coba lagi / open AchyManga in WebView " +
                    "once, then retry: $baseUrl",
            )
        }
        return doc
    }

    companion object {
        private val SERIES_REGEX = Regex("""/manga/[a-f0-9]+/[^/]+""")
        private val MANIFEST_KEY_REGEX = Regex("""CLAVE_XOR\s*=\s*'([^']+)'""")
        private val PERMUTATION_REGEX =
            Regex("""PERMUTACION_16\s*=\s*\[([\d,\s]+)]""")
        private val MANIFEST_D_REGEX = Regex(""""d"\s*:\s*"([^"]+)"""")
        private val PAGE_URL_REGEX = Regex("""https?://[^"\\\s]+""")
        private val RELATIVE_DATE_REGEX = Regex("""(\d+)\s*(\p{L}+)""")
        private val STATUS_WORDS = setOf(
            "en curso", "ongoing", "finalizada", "finalizado",
            "completed", "en pausa", "hiatus", "cancelado", "cancelled",
        )
        private val JPEG = "image/jpeg".toMediaType()
        private const val GRID = 4
        private const val TILE_STEP = 8
    }
}
