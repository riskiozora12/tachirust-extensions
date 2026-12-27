package eu.kanade.tachiyomi.extension.id.cosmicscanstr

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock

import android.util.Base64
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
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
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * CosmicScans (04.cosmicscans.to): the website sits behind a Turnstile
 * browser gate ("Memeriksa browser", HTTP 403 for every non-browser
 * client, verified 27 Dec 2026 from VM and residential phone proxy),
 * so scraping the HTML can never work from an extension. The site's
 * own frontend reads a JSON API on its CDN host instead, and that API
 * answers without the gate (verified live 27 Dec 2026):
 *  - Browse:  GET /v1/manga/filter?limit&order_by=popular|update|az|za|added
 *             &release_status&type_manga&is_project&genres_slug&after=<cursor>
 *  - Search:  GET /v1/manga/search?limit&q
 *  - Detail:  GET /v1/manga/mangaDetail/{slug} (chapters included)
 *  - Reader:  GET /v1/manga/readingPage/{chapterSlug}, then an image
 *             session: POST /v1/manga/img/session with ephemeral EC
 *             keys; the sealed reply (ECDH + HKDF-SHA256 + AES-GCM)
 *             carries sign/mask keys and the page count, and each
 *             page is GET /v1/manga/img/r/{token} where the token is
 *             HMAC-signed and XOR-masked (protocol reimplemented from
 *             live behaviour; page 0 of Lookism ch.640 verified as a
 *             real 800x15445 JPEG). While the site's Turnstile image
 *             protection is off the reader token is "dev-bypass"; if
 *             it turns on, reading needs the WebView and we say so.
 * Page URLs handed to the host are stable fragment URLs; an
 * interceptor mints a fresh token per image request (tokens expire
 * within minutes) and renews the session once on a 403.
 * versionId = 2 so the source ID differs from Keiyoushi's.
 * Own extension + site icon.
 */
class CosmicScans : HttpSource() {
    init { HostLock.verify() }

    override val name = "CosmicScans"
    override val baseUrl = "https://04.cosmicscans.to"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    private val apiUrl = "https://cdncid.csmcscns.id/v1/manga"

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set(
            "User-Agent",
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
        )
        .set("Origin", baseUrl)
        .set("Referer", "$baseUrl/")
        .set("Accept", "application/json")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    // Stable fragment page URLs -> fresh signed image URL per request.
    override val client: OkHttpClient by lazy {
        super.client.newBuilder().addInterceptor(::imageInterceptor).build()
    }

    // ------------------------------------------------------------------
    // Filters
    // ------------------------------------------------------------------

    private class SelectFilter(
        name: String,
        private val options: Array<Pair<String, String?>>,
    ) : Filter.Select<String>(name, options.map { it.first }.toTypedArray()) {
        val value: String? get() = options[state].second
    }

    private class Genre(name: String, val slug: String) : Filter.CheckBox(name)

    private class GenreGroup : Filter.Group<Genre>("Genre", GENRES.map { Genre(it.first, it.second) })

    override fun getFilterList(): FilterList = FilterList(
        SelectFilter(
            "Urutkan",
            arrayOf(
                "Populer" to "popular",
                "Terbaru Update" to "update",
                "A–Z" to "az",
                "Z–A" to "za",
                "Baru Ditambahkan" to "added",
            ),
        ),
        SelectFilter(
            "Status",
            arrayOf(
                "Semua" to null,
                "Ongoing" to "Ongoing",
                "Completed" to "Completed",
                "Hiatus" to "Hiatus",
                "Dropped" to "Dropped",
            ),
        ),
        SelectFilter(
            "Tipe",
            arrayOf(
                "Semua" to null,
                "Manga" to "Manga",
                "Manhwa" to "Manhwa",
                "Manhua" to "Manhua",
                "Webtoon" to "Webtoon",
            ),
        ),
        SelectFilter(
            "Project",
            arrayOf("Semua" to null, "Project Saja" to "true"),
        ),
        Filter.Separator(),
        GenreGroup(),
    )

    // ------------------------------------------------------------------
    // Lists (cursor pagination: remember the next cursor per listing)
    // ------------------------------------------------------------------

    private var nextCursor: Pair<String, String>? = null

    override suspend fun getPopularManga(page: Int): MangasPage =
        browse("popular", page, listOf("order_by" to "popular"))

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        browse("update", page, listOf("order_by" to "update"))

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        if (query.isNotBlank()) {
            val url = "$apiUrl/search".toHttpUrl().newBuilder()
                .addQueryParameter("limit", "48")
                .addQueryParameter("q", query.trim())
                .build()
            val data = fetchJson(url.toString()).optJSONArray("data") ?: JSONArray()
            return MangasPage(data.mapObjects { it.toSManga() }, false)
        }
        val params = mutableListOf<Pair<String, String>>()
        val selects = filters.filterIsInstance<SelectFilter>()
        selects.getOrNull(0)?.value?.let { params += "order_by" to it }
        selects.getOrNull(1)?.value?.let { params += "release_status" to it }
        selects.getOrNull(2)?.value?.let { params += "type_manga" to it }
        selects.getOrNull(3)?.value?.let { params += "is_project" to it }
        filters.filterIsInstance<GenreGroup>().firstOrNull()?.state
            ?.filter { it.state }
            ?.forEach { params += "genres_slug" to it.slug }
        val key = params.joinToString("&") { "${it.first}=${it.second}" }
        return browse("search:$key", page, params)
    }

    private suspend fun browse(key: String, page: Int, params: List<Pair<String, String>>): MangasPage {
        val builder = "$apiUrl/filter".toHttpUrl().newBuilder()
            .addQueryParameter("limit", PAGE_SIZE.toString())
        params.forEach { builder.addQueryParameter(it.first, it.second) }
        if (page > 1) {
            val cursor = nextCursor?.takeIf { it.first == key }
                ?: return MangasPage(emptyList(), false)
            builder.addQueryParameter("after", cursor.second)
        }
        val json = fetchJson(builder.build().toString())
        val data = json.optJSONArray("data") ?: JSONArray()
        val cursor = json.optJSONObject("cursor")
        val hasNext = cursor?.optBoolean("hasNext") == true
        nextCursor = cursor?.optString("nextCursor")?.takeIf { it.isNotBlank() && hasNext }
            ?.let { key to it }
        val mangas = data.mapObjects { it.toSManga() }
        if (page == 1 && mangas.isEmpty()) {
            throw IOException("Tidak ada hasil / no results — $name")
        }
        return MangasPage(mangas, hasNext)
    }

    private fun JSONObject.toSManga(): SManga = SManga.create().also { manga ->
        manga.url = "/series/${optText("slug").orEmpty()}"
        manga.title = optText("title").orEmpty()
        manga.thumbnail_url = optText("cover")
        manga.genre = optJSONArray("genres")?.let { arr ->
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { g -> g.isNotBlank() } }
                .joinToString()
        }?.takeIf { it.isNotBlank() }
        manga.status = parseStatus(optText("status"))
        manga.description = optText("type")
        manga.initialized = false
    }

    // ------------------------------------------------------------------
    // Detail + chapters
    // ------------------------------------------------------------------

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val slug = manga.url.removePrefix("/series/").removePrefix("/manga/").trim('/')
        val data = fetchJson("$apiUrl/mangaDetail/$slug").optJSONObject("data")
            ?: throw IOException("Detail tidak ditemukan / series not found — ${manga.url}")
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = "/series/$slug"
                created.title = data.optText("title") ?: manga.title
                created.thumbnail_url = data.optText("cover")
                    ?: manga.thumbnail_url
                created.author = data.optText("author")
                created.artist = data.optText("artist")
                created.description = listOf(
                    data.optText("type").orEmpty(),
                    data.optText("rating")?.let { "Rating: $it" }.orEmpty(),
                    data.optText("sinopsis").orEmpty(),
                ).filter { it.isNotBlank() }.joinToString("\n\n").takeIf { it.isNotBlank() }
                created.genre = data.optJSONArray("genre")?.let { arr ->
                    (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { g -> g.isNotBlank() } }
                        .joinToString()
                }?.takeIf { it.isNotBlank() }
                created.status = parseStatus(data.optText("status"))
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val arr = data.optJSONArray("chapters") ?: JSONArray()
            arr.mapObjects { chapter ->
                if (chapter.optText("redirect_link") != null) return@mapObjects null
                val num = chapter.optText("chapterNum").orEmpty()
                SChapter.create().also { created ->
                    created.url = "/chapter/${chapter.optText("slug").orEmpty()}"
                    created.name = "Chapter $num"
                    created.chapter_number = num.toFloatOrNull() ?: -1f
                    created.date_upload = parseDate(chapter.optText("time"))
                }
            }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter ditemukan / no chapters — ${manga.url}")
        }
        return SMangaUpdate(details, chapterList)
    }

    private fun parseStatus(status: String?): Int = when (status?.lowercase(Locale.ROOT)) {
        "ongoing" -> SManga.ONGOING
        "completed", "complete" -> SManga.COMPLETED
        "hiatus", "on hiatus", "on-hold", "on hold" -> SManga.ON_HIATUS
        "dropped" -> SManga.CANCELLED
        else -> SManga.UNKNOWN
    }

    private fun parseDate(time: String?): Long {
        if (time.isNullOrBlank()) return 0L
        for (pattern in listOf("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'")) {
            try {
                val format = SimpleDateFormat(pattern, Locale.ROOT)
                format.timeZone = TimeZone.getTimeZone("UTC")
                return format.parse(time)?.time ?: 0L
            } catch (_: Exception) {
                // try next pattern
            }
        }
        return 0L
    }

    // ------------------------------------------------------------------
    // Reader: image session + signed page tokens
    // ------------------------------------------------------------------

    private val sessions = ConcurrentHashMap<String, ImageSession>()

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val slug = chapter.url.substringAfterLast('/')
        val data = fetchJson("$apiUrl/readingPage/$slug").optJSONObject("data")
        if (data != null && data.optText("redirect_link") != null) {
            throw IOException(
                "Chapter ini dialihkan situs ke luar / redirected externally — ${chapter.url}",
            )
        }
        val session = imageSession(slug, renew = false)
        if (session.pageCount <= 0) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        return List(session.pageCount) { index ->
            Page(index, "$baseUrl/chapter/$slug", "$apiUrl/img/r#$slug:$index")
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url

    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun imageInterceptor(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val fragment = request.url.fragment
        if (fragment == null || request.url.encodedPath != "/v1/manga/img/r") {
            return chain.proceed(request)
        }
        val slug = fragment.substringBeforeLast(':')
        val index = fragment.substringAfterLast(':').toIntOrNull()
            ?: return chain.proceed(request)
        val session = imageSession(slug, renew = false)
        val response = chain.proceed(
            request.newBuilder().url("$apiUrl/img/r/${session.token(slug, index)}").build(),
        )
        if (response.code != 403) return response
        response.close()
        val renewed = imageSession(slug, renew = true)
        return chain.proceed(
            request.newBuilder().url("$apiUrl/img/r/${renewed.token(slug, index)}").build(),
        )
    }

    @Synchronized
    private fun imageSession(slug: String, renew: Boolean): ImageSession {
        if (!renew) sessions[slug]?.let { return it }
        val config = fetchJsonBlocking("$apiUrl/img/config").optJSONObject("data")
        if (config?.optBoolean("protectionEnabled") == true) {
            throw IOException(
                "CosmicScans mengaktifkan proteksi verifikasi gambar — " +
                    "baca chapter ini lewat WebView dulu / image protection is on, read via WebView",
            )
        }
        val keys = SessionKeys()
        val body = JSONObject()
            .put("turnstile_token", "dev-bypass")
            .put("chapter_slug", slug)
            .put("pub", keys.publicKey)
            .put("dev", keys.deviceKey)
            .toString()
            .toRequestBody("application/json".toMediaType())
        val response = client.newCall(POST("$apiUrl/img/session", headers, body))
            .execute()
        val json = response.use {
            if (!it.isSuccessful) throw IOException("Sesi gambar gagal / image session failed: HTTP ${it.code}")
            JSONObject(it.body.string())
        }
        val data = json.optJSONObject("data")
            ?: throw IOException("Sesi gambar gagal / image session failed — $slug")
        return keys.open(data).also { sessions[slug] = it }
    }

    private class ImageSession(
        private val sessionId: String,
        private val signKey: ByteArray,
        private val maskKey: ByteArray,
        val pageCount: Int,
        private val version: Int,
        private val deviceKey: PrivateKey,
    ) {
        // Display page -> index the server serves it under (trap pages
        // inserted from v2, shuffled order from v3).
        private val realIndices: IntArray = run {
            val traps = if (version >= 2) trapIndices(pageCount) else emptyList()
            val order = if (version == 3) shuffledOrder(pageCount) else IntArray(pageCount) { it }
            val inverse = IntArray(pageCount).also { inv ->
                order.forEachIndexed { i, page -> inv[page] = i }
            }
            IntArray(pageCount) { page ->
                traps.fold(inverse[page]) { index, trap -> if (trap <= index) index + 1 else index }
            }
        }

        fun token(slug: String, page: Int): String {
            val index = realIndices[page]
            val raw = "$slug:$index:${System.currentTimeMillis()}".encodeToByteArray()
            val masked = ByteArray(raw.size) { i ->
                (raw[i].toInt() xor maskKey[i % maskKey.size].toInt()).toByte()
            }
            val token = "$sessionId.${hmacSha256(signKey, masked).base64Url()}.${masked.base64Url()}"
            if (version != 3) return token
            val signature = Signature.getInstance("SHA256withECDSA").run {
                initSign(deviceKey)
                update(masked)
                sign()
            }
            return "$token.${derToRaw(signature).base64Url()}"
        }

        private fun trapIndices(count: Int): List<Int> {
            if (count < 3) return emptyList()
            val hash = hmacSha256(signKey, "trap".encodeToByteArray())
            return List(1 + (hash[0].toInt() and 0xFF) % 2) {
                1 + readUShort(hash, 1 + 2 * it) % (count - 1)
            }.distinct().sorted()
        }

        private fun shuffledOrder(count: Int): IntArray {
            val stream = mutableListOf<Byte>()
            var block = 0
            while (stream.size < 2 * count) {
                stream += hmacSha256(signKey, "shuf|$block".encodeToByteArray()).toList()
                block++
            }
            val bytes = stream.toByteArray()
            val order = IntArray(count) { it }
            for (i in count - 1 downTo 1) {
                val j = readUShort(bytes, 2 * i) % (i + 1)
                order[i] = order[j].also { order[j] = order[i] }
            }
            return order
        }
    }

    private class SessionKeys {
        private val exchange: KeyPair = newKeyPair()
        private val device: KeyPair = newKeyPair()

        val publicKey: String = rawPublicKey(exchange.public as ECPublicKey).base64Url()
        val deviceKey: String = device.public.encoded.base64Url()

        fun open(data: JSONObject): ImageSession {
            val sealed = data.getJSONObject("sealed")
            val sessionId = data.getString("sessionId")
            val shared = KeyAgreement.getInstance("ECDH").run {
                init(exchange.private)
                doPhase(publicKeyFromRaw(sealed.getString("pub").decodeBase64Url()), true)
                generateSecret()
            }
            val key = hkdfSha256(shared, sessionId.encodeToByteArray(), HKDF_INFO, 32)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key, "AES"),
                GCMParameterSpec(128, sealed.getString("iv").decodeBase64Url()),
            )
            cipher.updateAAD(sessionId.encodeToByteArray())
            val plain = cipher.doFinal(sealed.getString("ct").decodeBase64Url())
            require(plain.size == 66) { "Sesi gambar tidak valid, coba muat ulang bab" }
            return ImageSession(
                sessionId = sessionId,
                signKey = plain.copyOfRange(0, 32),
                maskKey = plain.copyOfRange(32, 64),
                pageCount = readUShort(plain, 64),
                version = data.optInt("v", 1),
                deviceKey = device.private,
            )
        }

        companion object {
            private val HKDF_INFO = "cosmic-img-axis".encodeToByteArray()

            private fun newKeyPair(): KeyPair = KeyPairGenerator.getInstance("EC")
                .apply { initialize(ECGenParameterSpec("secp256r1")) }
                .generateKeyPair()
        }
    }

    // ------------------------------------------------------------------
    // HTTP + crypto helpers
    // ------------------------------------------------------------------

    private suspend fun fetchJson(url: String): JSONObject {
        val response = try {
            client.newCall(GET(url, headers)).awaitSuccess()
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        return response.use {
            if (!it.isSuccessful) throw IOException("HTTP ${it.code} — $url")
            JSONObject(it.body.string())
        }
    }

    private fun fetchJsonBlocking(url: String): JSONObject {
        val response = client.newCall(GET(url, headers)).execute()
        return response.use {
            if (!it.isSuccessful) throw IOException("HTTP ${it.code} — $url")
            JSONObject(it.body.string())
        }
    }

    // The API sends explicit JSON nulls (redirect_link, author, artist,
    // big_cover, ...). On older Android org.json, optString() turns an
    // explicit null into the literal text "null", which is not blank:
    // the chapter filter then treated every chapter as externally
    // redirected and dropped all 642 Lookism chapters (user screenshot
    // 28 Dec 2026, "0 bab"). Never read nullable fields with optString.
    private fun JSONObject.optText(key: String): String? =
        if (isNull(key)) {
            null
        } else {
            optString(key).takeIf { it.isNotBlank() && it != "null" }
        }

    private inline fun <T> JSONArray.mapObjects(transform: (JSONObject) -> T?): List<T> =
        (0 until length()).mapNotNull { optJSONObject(it)?.let(transform) }

    companion object {
        private const val PAGE_SIZE = 24

        private val GENRES = listOf(
            "Action" to "action",
            "Adventure" to "adventure",
            "Comedy" to "comedy",
            "Cultivation" to "cultivation",
            "Delinquent" to "delinquent",
            "Drama" to "drama",
            "Ecchi" to "ecchi",
            "Fantasy" to "fantasy",
            "Harem" to "harem",
            "Historical" to "historical",
            "Horror" to "horror",
            "Isekai" to "isekai",
            "Martial Arts" to "martial-arts",
            "Murim" to "murim",
            "Mystery" to "mystery",
            "Psychological" to "psychological",
            "Reincarnation" to "reincarnation",
            "Returner" to "returner",
            "Revenge" to "revenge",
            "Romance" to "romance",
            "School Life" to "school-life",
            "Sci-Fi" to "sci-fi",
            "Seinen" to "seinen",
            "Shoujo" to "shoujo",
            "Shounen" to "shounen",
            "Slice of Life" to "slice-of-life",
            "Sports" to "sports",
            "Supernatural" to "supernatural",
            "System" to "system",
            "Thriller" to "thriller",
            "Tragedy" to "tragedy",
        )
    }
}

private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray =
    Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        doFinal(data)
    }

private fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
    val prk = hmacSha256(salt, ikm)
    val out = mutableListOf<Byte>()
    var previous = ByteArray(0)
    var counter = 1
    while (out.size < length) {
        previous = hmacSha256(prk, previous + info + byteArrayOf(counter.toByte()))
        out += previous.toList()
        counter++
    }
    return out.take(length).toByteArray()
}

private fun readUShort(bytes: ByteArray, offset: Int): Int =
    ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)

private fun rawPublicKey(key: ECPublicKey): ByteArray =
    byteArrayOf(0x04) + key.w.affineX.toFixed32() + key.w.affineY.toFixed32()

private fun publicKeyFromRaw(raw: ByteArray): ECPublicKey {
    require(raw.size == 65 && raw[0] == 0x04.toByte()) { "Kunci publik sesi tidak valid" }
    val point = ECPoint(
        BigInteger(1, raw.copyOfRange(1, 33)),
        BigInteger(1, raw.copyOfRange(33, 65)),
    )
    val params = AlgorithmParameters.getInstance("EC").apply {
        init(ECGenParameterSpec("secp256r1"))
    }.getParameterSpec(ECParameterSpec::class.java)
    return KeyFactory.getInstance("EC")
        .generatePublic(ECPublicKeySpec(point, params)) as ECPublicKey
}

private fun BigInteger.toFixed32(): ByteArray {
    val bytes = toByteArray().takeLast(32).toByteArray()
    return ByteArray(32 - bytes.size) + bytes
}

// DER ECDSA signature -> raw r || s as WebCrypto produces.
private fun derToRaw(der: ByteArray): ByteArray {
    val rLength = der[3].toInt() and 0xFF
    val r = der.copyOfRange(4, 4 + rLength)
    val sLength = der[5 + rLength].toInt() and 0xFF
    val s = der.copyOfRange(6 + rLength, 6 + rLength + sLength)
    return BigInteger(1, r).toFixed32() + BigInteger(1, s).toFixed32()
}

private fun ByteArray.base64Url(): String =
    Base64.encodeToString(this, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

private fun String.decodeBase64Url(): ByteArray = Base64.decode(this, Base64.URL_SAFE)
