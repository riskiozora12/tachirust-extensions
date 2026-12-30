package eu.kanade.tachiyomi.multisrc.achymanga

import android.graphics.Bitmap
import android.graphics.BitmapFactory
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


    private class SelectFilter(
        name: String,
        private val options: List<Pair<String, String>>,
    ) : Filter.Select<String>(
        name,
        arrayOf("Any", *options.map { it.first }.toTypedArray()),
    ) {
        val value: String?
            get() = if (state == 0) null else options[state - 1].second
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


    private class GenreGroup : CheckGroup(
        "Genre",
        listOf(
            "Absurdist Comedy" to "comedia-absurda", "Action" to "accion", "Adulto" to "adulto",
            "Adventure" to "aventura", "Animals" to "animales", "Armaduras" to "armaduras",
            "Aventura de fantasía" to "aventura-de-fantasia", "Business" to "negocios", "Chicas monstruo" to "chicas-monstruo",
            "Comedia de acción absurda" to "comedia-de-accion-absurda", "Comedia negra" to "comedia-negra", "Comedy" to "comedia",
            "Comedy" to "comedy", "Crimen" to "crimen", "Dark Comedy" to "comedia-oscura",
            "Dark Fantasy" to "dark-fantasy", "Dark Fantasy" to "fantasia-oscura", "Delincuentes" to "delincuentes",
            "Dinámicas de gremios" to "dinamicas-de-gremios", "Doujinshi" to "doujinshi", "Drama" to "drama",
            "Dramatic Fantasy" to "fantasia-dramatica", "Ecchi" to "ecchi", "Espada y brujería" to "espada-y-brujeria",
            "Espionage" to "espionaje", "Everyday Life" to "vida-cotidiana", "Exorcism" to "exorcismo",
            "F" to "f", "Fantasy" to "fantasia", "Fantasy" to "fantasy",
            "Fantasy / Sci-Fi" to "fantasia-ciencia-ficcion", "Femenino" to "femenino", "Gyaru" to "gyaru",
            "Harem" to "harem", "Harem" to "haren", "Hentai" to "hentai",
            "Historical Drama" to "drama-historico", "Histórico" to "historico", "Horror" to "horror",
            "Horror cósmico" to "horror-cosmico", "Horror gótico" to "horror-gotico", "Ice Hockey" to "hockey-sobre-hielo",
            "Isekai" to "isekai", "Japanese Folklore" to "folklore-japones", "Josei" to "josei",
            "Linguistics" to "linguistica", "M" to "m", "Magic" to "magia",
            "Male" to "male", "Martial Arts & Military Tactics" to "artes-marciales-y-tactica-militar", "Masculino" to "masculino",
            "Monsters" to "monstruos", "Monstruo cambiaformas" to "monstruo-cambiaformas", "Música" to "musica",
            "Mystery" to "misterio", "Oficinistas" to "oficinistas", "One shot" to "one-shot",
            "Oscuro" to "oscuro", "Otaku" to "otaku", "Parodia" to "parodia",
            "Prison Comedy" to "comedia-carcelaria", "Protagonista absurdamente roto y despreocupado" to "protagonista-absurdamente-roto-y-despreocupado", "Psicológico" to "psicologico",
            "Psychological Drama" to "drama-psicologico", "Psychological Suspense" to "suspenso-psicologico", "Reincarnation" to "reencarnacion",
            "Revenge" to "venganza", "Romance" to "romance", "Romance disfuncional" to "romance-disfuncional",
            "Romantic Comedy" to "comedia-romantica", "Royalty" to "realeza", "School" to "school",
            "School Life" to "escolar", "School Life" to "school-life", "School Life" to "vida-escolar",
            "Sci-Fi" to "ciencia-ficcion", "Seinen" to "seinen", "Shojo" to "shojo",
            "Shonen" to "shonen", "Shonen / Seinen" to "shonen-seinen", "Short Story" to "historia-corta",
            "Showbiz / Entertainment" to "showbiz-entretenimiento", "Slice of Life" to "recuentos-de-la-vida", "Sports" to "deportes",
            "Sports" to "spokon", "Submarine Horror" to "horror-submarino", "Suggestive" to "sugestivo",
            "Superhéroes" to "superheroes", "Supernatural" to "sobrenatural", "Survival" to "supervivencia",
            "Suspense" to "suspenso", "Swords" to "espadas", "Time Loops" to "bucles-temporales",
            "Tragedia" to "tragedia", "Video Games" to "videojuegos", "Yandere" to "yandere",
            "Yokai" to "yokai", "Yuri" to "yuri",
        ),
    )

    // Filter options harvested live 30 Dec 2026 from the
    // /catalogo form (genero/autor/demografia/estado/tipo/orden).
    override fun getFilterList(): FilterList = FilterList(
        GenreGroup(),
        SelectFilter("Author", AUTHORS),
        SelectFilter("Demography", DEMOGRAPHIES),
        SelectFilter("Status", STATUSES),
        SelectFilter("Type", TYPES),
        SelectFilter("Sort", SORTS),
    )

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
        // Checklist AND 31 Dec 2026: genero server satu saja
        // (repeat=pertama, koma 0), katalog satu halaman
        // penuh, jadi iris hasil fetch tiap genre client-side.
        // Filter lain (autor/demografia/estado/tipo/orden)
        // + q diterapkan di fetch genre pertama.
        val genres = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.values.orEmpty()
        val names = listOf(
            "autor", "demografia", "estado", "tipo", "orden",
        )
        val otherParams = StringBuilder()
        filters.filterIsInstance<SelectFilter>()
            .forEachIndexed { index, filter ->
                val value = filter.value ?: return@forEachIndexed
                otherParams.append("&").append(names[index])
                    .append("=").append(
                        URLEncoder.encode(value, "UTF-8")
                            .replace("+", "%20"),
                    )
            }
        val qParam = if (query.isNotBlank()) {
            "&q=" + URLEncoder.encode(query.trim(), "UTF-8")
                .replace("+", "%20")
        } else {
            ""
        }
        if (genres.size <= 1) {
            val params = StringBuilder(catalogueUrl())
            params.append(qParam)
            genres.firstOrNull()?.let {
                params.append("&genero=").append(
                    URLEncoder.encode(it, "UTF-8").replace("+", "%20"),
                )
            }
            params.append(otherParams)
            return parseSeriesList(
                fetchDocument(params.toString()),
                emptyIsError = false,
            )
        }
        var result: List<SManga>? = null
        for ((index, genre) in genres.withIndex()) {
            val url = catalogueUrl() + "&genero=" +
                URLEncoder.encode(genre, "UTF-8").replace("+", "%20") +
                if (index == 0) qParam + otherParams.toString() else ""
            val items = parseSeriesList(
                fetchDocument(url),
                emptyIsError = false,
            ).mangas
            result = if (result == null) {
                items
            } else {
                val urls = items.map { it.url }.toSet()
                result.filter { it.url in urls }
            }
            if (result.isEmpty()) break
        }
        return MangasPage(result.orEmpty(), false)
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
                // Query param, not only fragment: image loaders
                // may strip the fragment, which left pages
                // scrambled on the phone (30 Dec 2026).
                val separator = if ("?" in pageUrl) "&" else "?"
                "$pageUrl${separator}achyper=$permutation" +
                    "#$permutation"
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
        val permutation = (
            request.url.queryParameter("achyper")
                ?: request.url.fragment
            )?.split(',')?.mapNotNull { it.toIntOrNull() }
            ?.takeIf { it.size == GRID * GRID }
            ?: return chain.proceed(request)
        val cleanRequest = request.newBuilder()
            .url(
                request.url.newBuilder()
                    .removeAllQueryParameters("achyper")
                    .fragment(null)
                    .build(),
            )
            .build()
        val response = chain.proceed(cleanRequest)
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
        private val GENRES: List<Pair<String, String>> = listOf(
            "Absurdist Comedy" to "comedia-absurda",
            "Action" to "accion",
            "Adulto" to "adulto",
            "Adventure" to "aventura",
            "Animals" to "animales",
            "Armaduras" to "armaduras",
            "Aventura de fantasía" to "aventura-de-fantasia",
            "Business" to "negocios",
            "Chicas monstruo" to "chicas-monstruo",
            "Comedia de acción absurda" to "comedia-de-accion-absurda",
            "Comedia negra" to "comedia-negra",
            "Comedy" to "comedia",
            "Comedy" to "comedy",
            "Crimen" to "crimen",
            "Dark Comedy" to "comedia-oscura",
            "Dark Fantasy" to "dark-fantasy",
            "Dark Fantasy" to "fantasia-oscura",
            "Delincuentes" to "delincuentes",
            "Dinámicas de gremios" to "dinamicas-de-gremios",
            "Doujinshi" to "doujinshi",
            "Drama" to "drama",
            "Dramatic Fantasy" to "fantasia-dramatica",
            "Ecchi" to "ecchi",
            "Espada y brujería" to "espada-y-brujeria",
            "Espionage" to "espionaje",
            "Everyday Life" to "vida-cotidiana",
            "Exorcism" to "exorcismo",
            "F" to "f",
            "Fantasy" to "fantasia",
            "Fantasy" to "fantasy",
            "Fantasy / Sci-Fi" to "fantasia-ciencia-ficcion",
            "Femenino" to "femenino",
            "Gyaru" to "gyaru",
            "Harem" to "harem",
            "Harem" to "haren",
            "Hentai" to "hentai",
            "Historical Drama" to "drama-historico",
            "Histórico" to "historico",
            "Horror" to "horror",
            "Horror cósmico" to "horror-cosmico",
            "Horror gótico" to "horror-gotico",
            "Ice Hockey" to "hockey-sobre-hielo",
            "Isekai" to "isekai",
            "Japanese Folklore" to "folklore-japones",
            "Josei" to "josei",
            "Linguistics" to "linguistica",
            "M" to "m",
            "Magic" to "magia",
            "Male" to "male",
            "Martial Arts & Military Tactics" to "artes-marciales-y-tactica-militar",
            "Masculino" to "masculino",
            "Monsters" to "monstruos",
            "Monstruo cambiaformas" to "monstruo-cambiaformas",
            "Música" to "musica",
            "Mystery" to "misterio",
            "Oficinistas" to "oficinistas",
            "One shot" to "one-shot",
            "Oscuro" to "oscuro",
            "Otaku" to "otaku",
            "Parodia" to "parodia",
            "Prison Comedy" to "comedia-carcelaria",
            "Protagonista absurdamente roto y despreocupado" to "protagonista-absurdamente-roto-y-despreocupado",
            "Psicológico" to "psicologico",
            "Psychological Drama" to "drama-psicologico",
            "Psychological Suspense" to "suspenso-psicologico",
            "Reincarnation" to "reencarnacion",
            "Revenge" to "venganza",
            "Romance" to "romance",
            "Romance disfuncional" to "romance-disfuncional",
            "Romantic Comedy" to "comedia-romantica",
            "Royalty" to "realeza",
            "School" to "school",
            "School Life" to "escolar",
            "School Life" to "school-life",
            "School Life" to "vida-escolar",
            "Sci-Fi" to "ciencia-ficcion",
            "Seinen" to "seinen",
            "Shojo" to "shojo",
            "Shonen" to "shonen",
            "Shonen / Seinen" to "shonen-seinen",
            "Short Story" to "historia-corta",
            "Showbiz / Entertainment" to "showbiz-entretenimiento",
            "Slice of Life" to "recuentos-de-la-vida",
            "Sports" to "deportes",
            "Sports" to "spokon",
            "Submarine Horror" to "horror-submarino",
            "Suggestive" to "sugestivo",
            "Superhéroes" to "superheroes",
            "Supernatural" to "sobrenatural",
            "Survival" to "supervivencia",
            "Suspense" to "suspenso",
            "Swords" to "espadas",
            "Time Loops" to "bucles-temporales",
            "Tragedia" to "tragedia",
            "Video Games" to "videojuegos",
            "Yandere" to "yandere",
            "Yokai" to "yokai",
            "Yuri" to "yuri",
        )
        private val AUTHORS: List<Pair<String, String>> = listOf(
            "Adachitoka" to "Adachitoka",
            "Ai Hamachino" to "Ai Hamachino",
            "Amane Kashiko" to "Amane Kashiko",
            "Amara / Sasaki Izumi" to "Amara / Sasaki Izumi",
            "Aromemi" to "Aromemi",
            "Autor oficial" to "Autor oficial",
            "Barako" to "Barako",
            "Bobu" to "Bobu",
            "Chanta" to "Chanta",
            "Dadada" to "Dadada",
            "Daisuke Fuwa, Ryuuga Kawasaki" to "Daisuke Fuwa, Ryuuga Kawasaki",
            "Desconocido" to "Desconocido",
            "Gosei Furukawa" to "Gosei Furukawa",
            "Guion: Kei Sazane · Dibujo: Soyouu" to "Guion: Kei Sazane · Dibujo: Soyouu",
            "Guion: Shun Numa · Dibujo: Yuushin Kuroki" to "Guion: Shun Numa · Dibujo: Yuushin Kuroki",
            "Heaven99" to "Heaven99",
            "Hinahime" to "Hinahime",
            "Hiroya Oku" to "Hiroya Oku",
            "Historia original: Heaven99 · Manga: Ginkan" to "Historia original: Heaven99 · Manga: Ginkan",
            "Historia original: Jounouchi / Dibujo: Kimatsuri" to "Historia original: Jounouchi / Dibujo: Kimatsuri",
            "Hitsuji Gondaira" to "Hitsuji Gondaira",
            "Kanya Aki / Tsubasa" to "Kanya Aki / Tsubasa",
            "Kazuyuki Sasaki" to "Kazuyuki Sasaki",
            "Keisuke Yamato" to "Keisuke Yamato",
            "Kengo Matsumoto" to "Kengo Matsumoto",
            "Kentaro Mikashima" to "Kentaro Mikashima",
            "Kizashi Nanamine / Benbe Giya" to "Kizashi Nanamine / Benbe Giya",
            "Kono Shota" to "Kono Shota",
            "Kou Tosaya" to "Kou Tosaya",
            "Macchari Samurai" to "Macchari Samurai",
            "Mameda" to "Mameda",
            "Marusen" to "Marusen",
            "Masakichi" to "Masakichi",
            "Mei Hachimoku / Kanehito Yamada / Tsukasa Abe" to "Mei Hachimoku / Kanehito Yamada / Tsukasa Abe",
            "Mikanuji" to "Mikanuji",
            "Mofumofu" to "Mofumofu",
            "Mukade Makino" to "Mukade Makino",
            "Myon / Tomoyuki Hino" to "Myon / Tomoyuki Hino",
            "Natsu Hyuuga" to "Natsu Hyuuga",
            "Natsuki Hokami" to "Natsuki Hokami",
            "Natsuna Tsunatsu / Toshihiro Chigusa" to "Natsuna Tsunatsu / Toshihiro Chigusa",
            "Nazuna Miki / Tsukasa Araki" to "Nazuna Miki / Tsukasa Araki",
            "Nekokuro" to "Nekokuro",
            "Nene Yukimori" to "Nene Yukimori",
            "Nishida Kensuke" to "Nishida Kensuke",
            "Nishiki Kyousuke" to "Nishiki Kyousuke",
            "Norihiro Yagi" to "Norihiro Yagi",
            "Novela original: Haruyume · Manga: Takoyakiyoshi · Diseño de personajes: Ekakibito" to "Novela original: Haruyume · Manga: Takoyakiyoshi · Diseño de personajes: Ekakibito",
            "Novela original: Satori Mizushima | Manga: megumi | Diseño de personajes: Niwada" to "Novela original: Satori Mizushima | Manga: megumi | Diseño de personajes: Niwada",
            "Peperon" to "Peperon",
            "Ririka Ubana" to "Ririka Ubana",
            "Rokujou Rokume · Arte: Obata Takashi · Diseño de personajes original: Kisetsu" to "Rokujou Rokume · Arte: Obata Takashi · Diseño de personajes original: Kisetsu",
            "Ryoma Kitada" to "Ryoma Kitada",
            "Ryuusei Yamada" to "Ryuusei Yamada",
            "Satori Mizushima" to "Satori Mizushima",
            "Shinobu Kasaya" to "Shinobu Kasaya",
            "Shiori Ota / Mine Fuzuki" to "Shiori Ota / Mine Fuzuki",
            "Shirona" to "Shirona",
            "Shiroya Maken" to "Shiroya Maken",
            "sono.N" to "sono.N",
            "Tama Mitsuboshi" to "Tama Mitsuboshi",
            "Tatsu Murakoshi" to "Tatsu Murakoshi",
            "TERU · Marvel" to "TERU · Marvel",
            "tokitokoro" to "tokitokoro",
            "Tomo Nakama" to "Tomo Nakama",
            "Tono Kokoro, Fukuda Shuto, Tapioka" to "Tono Kokoro, Fukuda Shuto, Tapioka",
            "Toshinari Masuda / Jama Riki / Koushi Hiraoka" to "Toshinari Masuda / Jama Riki / Koushi Hiraoka",
            "Tsukikage" to "Tsukikage",
            "Warabimochi" to "Warabimochi",
            "Wataru Karasuma" to "Wataru Karasuma",
            "Yasashii Naizou" to "Yasashii Naizou",
            "Yu Ando" to "Yu Ando",
            "Yuhachi" to "Yuhachi",
            "Yukihito / Sharmon" to "Yukihito / Sharmon",
        )
        private val DEMOGRAPHIES = listOf(
            "Shonen" to "shonen", "Shojo" to "shojo",
            "Seinen" to "seinen", "Josei" to "josei",
            "Kodomo" to "kodomo",
        )
        private val STATUSES = listOf(
            "Ongoing" to "ongoing", "Completed" to "completed",
            "Hiatus" to "hiatus", "Cancelled" to "cancelled",
        )
        private val TYPES = listOf(
            "Manga" to "manga", "Manhwa" to "manhwa",
            "Manhua" to "manhua", "Webtoon" to "webtoon",
            "Novel" to "novela", "Comic" to "comic",
            "One shot" to "one_shot", "Doujinshi" to "doujinshi",
            "OEL" to "oel",
        )
        private val SORTS = listOf(
            "Title (A-Z)" to "titulo",
            "Most recent" to "recientes",
            "Recently updated" to "actualizadas",
        )
        private val JPEG = "image/jpeg".toMediaType()
        private const val GRID = 4
        private const val TILE_STEP = 8
    }
}
