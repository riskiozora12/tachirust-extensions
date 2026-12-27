package eu.kanade.tachiyomi.multisrc.mangadex

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/**
 * MangaDex source using the official public API (https://api.mangadex.org).
 * Only English and Indonesian translations are exposed by this repository.
 * Content ratings are limited to safe + suggestive.
 */
abstract class MangaDexSource(override val lang: String) : HttpSource() {
    override val name = "MangaDex"
    override val baseUrl = "https://mangadex.org"
    override val supportsLatest = true
    override val versionId = 1

    private val apiUrl = "https://api.mangadex.org"

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .add("User-Agent", "TachiRust-Extensions/1.0 (https://github.com/riskiozora12/tachirust-extensions)")

    private suspend fun apiGet(url: String): JSONObject {
        val response = client.newCall(GET(url, headers)).awaitSuccess()
        return JSONObject(response.body.string())
    }

    private fun mangaListUrl(page: Int, orderKey: String, query: String? = null): String {
        val builder = "$apiUrl/manga".toHttpUrl().newBuilder()
            .addQueryParameter("limit", PAGE_SIZE.toString())
            .addQueryParameter("offset", ((page - 1) * PAGE_SIZE).toString())
            .addQueryParameter("availableTranslatedLanguage[]", lang)
            .addQueryParameter("hasAvailableChapters", "true")
            .addQueryParameter("includes[]", "cover_art")
            .addQueryParameter("includes[]", "author")
            .addQueryParameter("includes[]", "artist")
            .addQueryParameter("contentRating[]", "safe")
            .addQueryParameter("contentRating[]", "suggestive")
            .addQueryParameter("order[$orderKey]", "desc")
        if (!query.isNullOrBlank()) builder.addQueryParameter("title", query)
        return builder.build().toString()
    }

    private suspend fun fetchMangaPage(url: String): MangasPage {
        val json = apiGet(url)
        val data = json.optJSONArray("data") ?: JSONArray()
        val mangas = (0 until data.length()).map { parseManga(data.getJSONObject(it)) }
        val total = json.optInt("total", mangas.size)
        val offset = json.optInt("offset", 0)
        return MangasPage(mangas, offset + mangas.size < total)
    }

    override suspend fun getPopularManga(page: Int): MangasPage =
        fetchMangaPage(mangaListUrl(page, "followedCount"))

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        fetchMangaPage(mangaListUrl(page, "latestUploadedChapter"))

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage =
        fetchMangaPage(mangaListUrl(page, "relevance", query))

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val updatedManga = if (fetchDetails) {
            val url = "$apiUrl/manga/${manga.url}".toHttpUrl().newBuilder()
                .addQueryParameter("includes[]", "cover_art")
                .addQueryParameter("includes[]", "author")
                .addQueryParameter("includes[]", "artist")
                .build().toString()
            parseManga(apiGet(url).getJSONObject("data"))
        } else {
            manga
        }
        val updatedChapters = if (fetchChapters) fetchChapters(manga.url) else chapters
        return SMangaUpdate(updatedManga, updatedChapters)
    }

    private suspend fun fetchChapters(mangaId: String): List<SChapter> {
        val result = mutableListOf<SChapter>()
        var offset = 0
        while (true) {
            val url = "$apiUrl/manga/$mangaId/feed".toHttpUrl().newBuilder()
                .addQueryParameter("limit", "500")
                .addQueryParameter("offset", offset.toString())
                .addQueryParameter("translatedLanguage[]", lang)
                .addQueryParameter("includes[]", "scanlation_group")
                .addQueryParameter("contentRating[]", "safe")
                .addQueryParameter("contentRating[]", "suggestive")
                .addQueryParameter("order[volume]", "desc")
                .addQueryParameter("order[chapter]", "desc")
                .build().toString()
            val json = apiGet(url)
            val data = json.optJSONArray("data") ?: JSONArray()
            for (i in 0 until data.length()) {
                result += parseChapter(data.getJSONObject(i))
            }
            offset += data.length()
            if (data.length() == 0 || offset >= json.optInt("total", offset)) break
        }
        return result
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val json = apiGet("$apiUrl/at-home/server/${chapter.url}")
        val base = json.getString("baseUrl")
        val chapterJson = json.getJSONObject("chapter")
        val hash = chapterJson.getString("hash")
        val files = chapterJson.getJSONArray("data")
        return (0 until files.length()).map { i ->
            Page(i, "", "$base/data/$hash/${files.getString(i)}")
        }
    }

    override fun getMangaUrl(manga: SManga): String = "$baseUrl/title/${manga.url}"

    override fun getChapterUrl(chapter: SChapter): String = "$baseUrl/chapter/${chapter.url}"

    private fun localized(obj: JSONObject?): String? {
        if (obj == null) return null
        return obj.optString(lang).takeIf { it.isNotBlank() }
            ?: obj.optString("en").takeIf { it.isNotBlank() }
            ?: obj.keys().asSequence().firstOrNull()?.let { obj.optString(it) }?.takeIf { it.isNotBlank() }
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
            when (rel.optString("type")) {
                "cover_art" -> cover = relAttrs.optString("fileName").takeIf { it.isNotBlank() }
                    ?.let { "https://uploads.mangadex.org/covers/$id/$it.256.jpg" }
                "author" -> relAttrs.optString("name").takeIf { it.isNotBlank() }?.let(authors::add)
                "artist" -> relAttrs.optString("name").takeIf { it.isNotBlank() }?.let(artists::add)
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
            description = localized(attrs.optJSONObject("description"))
            genre = genres.joinToString().takeIf { it.isNotBlank() }
            status = when (attrs.optString("status")) {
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
        val volume = attrs.optString("volume").takeIf { it.isNotBlank() && it != "null" }
        val chapter = attrs.optString("chapter").takeIf { it.isNotBlank() && it != "null" }
        val title = attrs.optString("title").takeIf { it.isNotBlank() && it != "null" }
        val relationships = data.optJSONArray("relationships") ?: JSONArray()
        val groups = mutableListOf<String>()
        for (i in 0 until relationships.length()) {
            val rel = relationships.getJSONObject(i)
            if (rel.optString("type") == "scanlation_group") {
                rel.optJSONObject("attributes")?.optString("name")
                    ?.takeIf { it.isNotBlank() }?.let(groups::add)
            }
        }
        return SChapter.create().apply {
            url = data.getString("id")
            name = buildString {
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
                Instant.parse(attrs.optString("publishAt")).toEpochMilli()
            }.getOrDefault(0L)
        }
    }

    private companion object {
        const val PAGE_SIZE = 20
    }
}
