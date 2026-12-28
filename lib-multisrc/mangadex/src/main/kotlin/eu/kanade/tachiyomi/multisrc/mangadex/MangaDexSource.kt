package eu.kanade.tachiyomi.multisrc.mangadex

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.optText

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.suspendCancellableCoroutine
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

/**
 * MangaDex source using the official public API (https://api.mangadex.org).
 * Content ratings are limited to safe + suggestive.
 *
 * Name/versionId are parameters so each module keeps the source ID it
 * shipped with: en/id are "MangaDex (TachiRust)"/1 (27 Dec 2026), the
 * all-languages batch modules are "MangaDex"/2 (28 Dec 2026, originally
 * on the generic engine, which parsed 0 titles on MangaDex).
 */
abstract class MangaDexSource(
    override val lang: String,
    override val name: String = "MangaDex (TachiRust)",
    override val versionId: Int = 1,
) : HttpSource(), ConfigurableSource {
    init { HostLock.verify() }

    override val baseUrl = "https://mangadex.org"
    override val supportsLatest = true

    private val apiUrl = "https://api.mangadex.org"

    // MangaDex API language code for this module's language, or null
    // for "all" (no language filter). Module langs follow the host's
    // ISO codes; MangaDex uses its own variants for a few of them.
    // Languages MangaDex does not carry still query with their code:
    // the API answers an honest empty list, never a parse error.
    private val apiLang: String? = when (lang) {
        "all" -> null
        "es-419" -> "es-la"
        "pt-BR" -> "pt-br"
        "zh-Hans" -> "zh"
        "zh-Hant" -> "zh-hk"
        "fil" -> "tl"
        else -> lang.lowercase()
    }

    // set(), not add(): the host builder already carries a browser-like
    // User-Agent. A second UA header makes MangaDex reply 400 ("You must
    // set an appropriate User-Agent header"), and the browser UA alone
    // gets a bot-challenge redirect. Exactly one app UA must go out.
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("User-Agent", "TachiRust-Extensions/1.0 (https://github.com/riskiozora12/tachirust-extensions)")
        .set("Accept", "application/json")

    // Small in-memory cache: latest stays near-realtime (30s), browsing is
    // cached longer so scrolling/searching does not hammer the API.
    private data class Cached(val at: Long, val body: String)
    private val cache = ConcurrentHashMap<String, Cached>()

    private suspend fun apiGet(url: String, ttlMs: Long = 120_000): JSONObject {
        val now = System.currentTimeMillis()
        cache[url]?.takeIf { now - it.at < ttlMs }?.let { return JSONObject(it.body) }
        val request = Request.Builder().url(url).headers(headers).build()
        val body = client.newCall(request).awaitBody()
        if (cache.size > 64) cache.clear()
        cache[url] = Cached(now, body)
        return JSONObject(body)
    }

    private suspend fun Call.awaitBody(): String = suspendCancellableCoroutine { cont ->
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }
            override fun onResponse(call: Call, response: Response) {
                response.use {
                    if (!it.isSuccessful) {
                        // Surface the API's own error text instead of a bare
                        // code, so failures never look like "no results".
                        val detail = runCatching { it.body.string().take(200) }.getOrDefault("")
                        if (cont.isActive) cont.resumeWithException(
                            IOException("MangaDex HTTP ${it.code}: $detail")
                        )
                    } else if (cont.isActive) {
                        cont.resume(it.body.string())
                    }
                }
            }
        })
        cont.invokeOnCancellation { cancel() }
    }

    override fun getFilterList(): FilterList = mangaDexFilters()

    private val preferences: SharedPreferences by lazy {
        Injekt.get<Application>().getSharedPreferences("source_$id", Context.MODE_PRIVATE)
    }

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        ListPreference(screen.context).apply {
            key = "imageQuality"
            title = "Image quality / Kualitas gambar"
            entries = arrayOf("Original", "Data saver (smaller, faster)")
            entryValues = arrayOf("data", "data-saver")
            setDefaultValue("data")
            summary = "%s"
        }.also(screen::addPreference)
    }

    private fun mangaListUrl(page: Int, orderKey: String, query: String? = null, extra: List<Pair<String, String>> = emptyList()): String {
        val builder = "$apiUrl/manga".toHttpUrl().newBuilder()
            .addQueryParameter("limit", PAGE_SIZE.toString())
            .addQueryParameter("offset", ((page - 1) * PAGE_SIZE).toString())
            .apply { apiLang?.let { addQueryParameter("availableTranslatedLanguage[]", it) } }
            .addQueryParameter("hasAvailableChapters", "true")
            .addQueryParameter("includes[]", "cover_art")
            .addQueryParameter("includes[]", "author")
            .addQueryParameter("includes[]", "artist")
            .addQueryParameter("contentRating[]", "safe")
            .addQueryParameter("contentRating[]", "suggestive")
            .addQueryParameter("order[$orderKey]", if (orderKey == "title") "asc" else "desc")
        if (!query.isNullOrBlank()) builder.addQueryParameter("title", query)
        extra.forEach { (k, v) -> builder.addQueryParameter(k, v) }
        return builder.build().toString()
    }

    private suspend fun fetchMangaPage(url: String, ttlMs: Long = 120_000): MangasPage {
        val json = apiGet(url, ttlMs)
        val data = json.optJSONArray("data") ?: JSONArray()
        val mangas = (0 until data.length()).map { parseManga(data.getJSONObject(it)) }
        val total = json.optInt("total", mangas.size)
        val offset = json.optInt("offset", 0)
        return MangasPage(mangas, offset + mangas.size < total)
    }

    override suspend fun getPopularManga(page: Int): MangasPage =
        fetchMangaPage(mangaListUrl(page, "followedCount"))

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        fetchMangaPage(mangaListUrl(page, "latestUploadedChapter"), ttlMs = 30_000)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        var sort = if (query.isBlank()) "followedCount" else "relevance"
        val extra = mutableListOf<Pair<String, String>>()
        filters.forEach { filter ->
            when (filter) {
                is SortFilter -> sort = listOf(
                    "relevance", "latestUploadedChapter", "followedCount",
                    "rating", "createdAt", "title",
                )[filter.state]
                is StatusFilter -> listOf(null, "ongoing", "completed", "hiatus", "cancelled")[filter.state]?.let { extra += ("status[]" to it) }
                is OriginFilter -> listOf(null, "ja", "ko", "zh", "en", "id")[filter.state]?.let { extra += ("originalLanguage[]" to it) }
                is DemographicFilter -> listOf(null, "shounen", "shoujo", "seinen", "josei")[filter.state]?.let { extra += ("publicationDemographic[]" to it) }
                is TagGroup -> filter.state.forEach { tag ->
                    when (tag.state) {
                        Filter.TriState.STATE_INCLUDE -> extra += ("includedTags[]" to tag.tag.id)
                        Filter.TriState.STATE_EXCLUDE -> extra += ("excludedTags[]" to tag.tag.id)
                    }
                }
                else -> Unit
            }
        }
        if (extra.any { it.first == "includedTags[]" }) extra += ("includedTagsMode" to "AND")
        if (extra.any { it.first == "excludedTags[]" }) extra += ("excludedTagsMode" to "OR")
        return fetchMangaPage(mangaListUrl(page, sort, query, extra))
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        // Details and chapters in parallel: one round-trip time, not two.
        return coroutineScope {
            val mangaDeferred = async {
                if (!fetchDetails) manga else {
                    val url = "$apiUrl/manga/${manga.url}".toHttpUrl().newBuilder()
                        .addQueryParameter("includes[]", "cover_art")
                        .addQueryParameter("includes[]", "author")
                        .addQueryParameter("includes[]", "artist")
                        .build().toString()
                    parseManga(apiGet(url, ttlMs = 60_000).getJSONObject("data"))
                }
            }
            val chaptersDeferred = async {
                if (fetchChapters) fetchChapters(manga.url) else chapters
            }
            SMangaUpdate(mangaDeferred.await(), chaptersDeferred.await())
        }
    }

    private suspend fun fetchChapters(mangaId: String): List<SChapter> {
        suspend fun feed(offset: Int): JSONObject {
            val url = "$apiUrl/manga/$mangaId/feed".toHttpUrl().newBuilder()
                .addQueryParameter("limit", "500")
                .addQueryParameter("offset", offset.toString())
                .apply { apiLang?.let { addQueryParameter("translatedLanguage[]", it) } }
                .addQueryParameter("includes[]", "scanlation_group")
                .addQueryParameter("contentRating[]", "safe")
                .addQueryParameter("contentRating[]", "suggestive")
                .addQueryParameter("order[volume]", "desc")
                .addQueryParameter("order[chapter]", "desc")
                .build().toString()
            return apiGet(url, ttlMs = 60_000)
        }
        fun parse(json: JSONObject): List<SChapter> {
            val data = json.optJSONArray("data") ?: JSONArray()
            return (0 until data.length()).map { parseChapter(data.getJSONObject(it)) }
        }
        val first = feed(0)
        val total = first.optInt("total", 0)
        if (total <= 500) return parse(first)
        // Remaining pages in parallel: long series update in one round-trip time.
        val rest = coroutineScope {
            (500 until total step 500).map { offset -> async { parse(feed(offset)) } }
                .map { it.await() }
        }
        return parse(first) + rest.flatten()
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val json = apiGet("$apiUrl/at-home/server/${chapter.url}")
        val base = json.getString("baseUrl")
        val chapterJson = json.getJSONObject("chapter")
        val hash = chapterJson.getString("hash")
        // Preference value "data-saver" is the URL path segment, but the
        // at-home JSON key is camelCase "dataSaver".
        val quality = preferences.getString("imageQuality", "data") ?: "data"
        val jsonKey = if (quality == "data-saver") "dataSaver" else "data"
        val files = chapterJson.optJSONArray(jsonKey) ?: JSONArray()
        if (files.length() == 0) throw IOException(
            "Chapter eksternal / External chapter: tidak ada halaman di MangaDex, baca di situs penerbitnya."
        )
        return (0 until files.length()).map { i ->
            Page(i, "", "$base/$quality/$hash/${files.getString(i)}")
        }
    }

    override fun getMangaUrl(manga: SManga): String = "$baseUrl/title/${manga.url}"

    override fun getChapterUrl(chapter: SChapter): String = "$baseUrl/chapter/${chapter.url}"

    private fun localized(obj: JSONObject?): String? {
        if (obj == null) return null
        // Deterministic fallback only: never an arbitrary first JSON key
        // (that showed German descriptions / Korean titles in EN source).
        for (key in listOfNotNull(apiLang, lang, "en", "ja-ro", "ko-ro", "zh-ro").distinct()) {
            obj.optText(key).orEmpty().takeIf { it.isNotBlank() }?.let { return it }
        }
        return null
    }

    private fun parseManga(data: JSONObject): SManga {
        val id = data.getString("id")
        val attrs = data.getJSONObject("attributes")
        val relationships = data.optJSONArray("relationships") ?: JSONArray()
        var cover: String? = null
        val authors = mutableListOf<String>()
        val artists = mutableListOf<String>()
        for (i in 0 until relationships.length()) {
            val rel = relationships.getJSONObject(i)
            val relAttrs = rel.optJSONObject("attributes") ?: continue
            when (rel.optText("type").orEmpty()) {
                "cover_art" -> cover = relAttrs.optText("fileName").orEmpty().takeIf { it.isNotBlank() }
                    ?.let { "https://uploads.mangadex.org/covers/$id/$it.256.jpg" }
                "author" -> relAttrs.optText("name").orEmpty().takeIf { it.isNotBlank() }?.let(authors::add)
                "artist" -> relAttrs.optText("name").orEmpty().takeIf { it.isNotBlank() }?.let(artists::add)
            }
        }
        val tags = attrs.optJSONArray("tags") ?: JSONArray()
        val genres = (0 until tags.length()).mapNotNull { i ->
            localized(tags.getJSONObject(i).optJSONObject("attributes")?.optJSONObject("name"))
        }
        return SManga.create().apply {
            url = id
            title = localized(attrs.optJSONObject("title")) ?: "Unknown"
            thumbnail_url = cover
            author = authors.distinct().joinToString().takeIf { it.isNotBlank() }
            artist = artists.distinct().joinToString().takeIf { it.isNotBlank() }
            val altTitles = (attrs.optJSONArray("altTitles") ?: JSONArray()).let { arr ->
                (0 until arr.length()).mapNotNull { localized(arr.optJSONObject(it)) }.distinct()
            }
            description = listOfNotNull(
                localized(attrs.optJSONObject("description")),
                altTitles.takeIf { it.isNotEmpty() }
                    ?.joinToString(prefix = "Alt titles: "),
            ).joinToString("\n\n").takeIf { it.isNotBlank() }
            // lib 1.6 has only a genre string: fold demographic, origin,
            // year and content rating in so website metadata is not lost.
            val extra = listOfNotNull(
                attrs.optText("publicationDemographic").orEmpty().takeIf { it.isNotBlank() && it != "null" }
                    ?.replaceFirstChar { it.uppercase() },
                attrs.optText("originalLanguage").orEmpty().takeIf { it.isNotBlank() }
                    ?.let { "Origin: $it" },
                attrs.optInt("year", 0).takeIf { it > 0 }?.toString(),
                attrs.optText("contentRating").orEmpty().takeIf { it == "suggestive" }
                    ?.replaceFirstChar { it.uppercase() },
            )
            genre = (genres + extra).joinToString().takeIf { it.isNotBlank() }
            status = when (attrs.optText("status").orEmpty()) {
                "ongoing" -> SManga.ONGOING
                "completed" -> SManga.COMPLETED
                "hiatus" -> SManga.ON_HIATUS
                "cancelled" -> SManga.CANCELLED
                else -> SManga.UNKNOWN
            }
            initialized = true
        }
    }

    private fun parseChapter(data: JSONObject): SChapter {
        val attrs = data.getJSONObject("attributes")
        val volume = attrs.optText("volume").orEmpty().takeIf { it.isNotBlank() && it != "null" }
        val chapter = attrs.optText("chapter").orEmpty().takeIf { it.isNotBlank() && it != "null" }
        val title = attrs.optText("title").orEmpty().takeIf { it.isNotBlank() && it != "null" }
        val relationships = data.optJSONArray("relationships") ?: JSONArray()
        val groups = mutableListOf<String>()
        for (i in 0 until relationships.length()) {
            val rel = relationships.getJSONObject(i)
            if (rel.optText("type").orEmpty() == "scanlation_group") {
                rel.optJSONObject("attributes")?.optText("name").orEmpty()
                    ?.takeIf { it.isNotBlank() }?.let(groups::add)
            }
        }
        return SChapter.create().apply {
            url = data.getString("id")
            val external = !attrs.optText("externalUrl").orEmpty().isNullOrBlank() &&
                attrs.optText("externalUrl").orEmpty() != "null"
            name = buildString {
                if (external) append("[External] ")
                // "all" module mixes every translation language, so
                // label each chapter or duplicates look identical.
                if (apiLang == null) {
                    attrs.optText("translatedLanguage").orEmpty()
                        .takeIf { it.isNotBlank() && it != "null" }
                        ?.let { append("[$it] ") }
                }
                if (volume != null) append("Vol. $volume ")
                if (chapter != null) append("Ch. $chapter")
                if (title != null) {
                    if (isNotEmpty()) append(" - ")
                    append(title)
                }
                if (isEmpty()) append("Chapter")
            }
            chapter_number = chapter?.toFloatOrNull() ?: -1f
            scanlator = groups.distinct().joinToString().takeIf { it.isNotBlank() }
            date_upload = runCatching {
                // SimpleDateFormat, not java.time: minSdk 21 has no java.time.
                SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
                    .apply { timeZone = TimeZone.getTimeZone("UTC") }
                    .parse(attrs.optText("publishAt").orEmpty())?.time ?: 0L
            }.getOrDefault(0L)
        }
    }

    private companion object {
        const val PAGE_SIZE = 20
    }
}
