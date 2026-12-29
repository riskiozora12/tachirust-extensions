package eu.kanade.tachiyomi.extension.id.zhuximanhwatr

import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.multisrc.hostlock.optText
import eu.kanade.tachiyomi.multisrc.zeistmanga.ZeistMangaSource
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SManga
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * Zhuxi Manhwa (zhuximanhwa.blogspot.com, Blogger/ZeistManga, tidak ada
 * di Keiyoushi). Detail/chapter/reader dari ZeistMangaSource; listing
 * dan search ditimpa di sini karena situs ini tidak konsisten memberi
 * label "Series": 29 Dec 2026 hanya 15 dari 23 postingan seri berlabel
 * Series (Accidental Love, Cry or Better Yet Beg, CEO Sombong dll
 * tidak), jadi Terbaru mentok 15 judul dan seri terbaru justru hilang
 * (screenshot user berhenti di 5 judul terakhir). Query feed Blogger
 * "-label:Chapter" terbukti live mengembalikan tepat 23 postingan seri
 * (total postingan 1126, label Chapter 1103), urut updated.
 * Cover feed juga buram: thumbnail Blogger bentuk "...=s72-c" (akhiran)
 * tidak kena regex "/s72-c/" di parser bersama, jadi tetap 72px.
 * Di sini kedua bentuk dinaikkan ke w400 (terbukti live HTTP 200,
 * gambar 400px). Detail og:image sudah w1200 dari situs.
 */
class ZhuxiManhwa : ZeistMangaSource("Zhuxi Manhwa", "https://zhuximanhwa.blogspot.com") {

    private data class SeriesEntry(
        val title: String,
        val path: String,
        val cats: List<String>,
        val cover: String?,
    )

    private suspend fun seriesFeed(query: String, page: Int): Pair<List<SeriesEntry>, Int> {
        val url = "$baseUrl/feeds/posts/default".toHttpUrl().newBuilder()
            .addQueryParameter("alt", "json")
            .addQueryParameter("max-results", PAGE_SIZE.toString())
            .addQueryParameter("start-index", ((page - 1) * PAGE_SIZE + 1).toString())
            .addQueryParameter("orderby", "updated")
            .addQueryParameter("q", query)
            .build().toString()
        val body = client.newCall(Request.Builder().url(url).headers(headers).build())
            .awaitSuccessRetry().use { it.body.string() }
        val feed = try {
            JSONObject(body).getJSONObject("feed")
        } catch (e: Exception) {
            throw IOException("$name: feed Blogger tidak valid di $url (${e.message})", e)
        }
        val total = feed.optJSONObject("openSearch\$totalResults")?.optText("\$t")
            .orEmpty()?.toIntOrNull() ?: 0
        val entries = feed.optJSONArray("entry") ?: JSONArray()
        val out = mutableListOf<SeriesEntry>()
        for (i in 0 until entries.length()) {
            val e = entries.getJSONObject(i)
            val links = e.optJSONArray("link") ?: JSONArray()
            var link: String? = null
            for (j in 0 until links.length()) {
                val l = links.getJSONObject(j)
                if (l.optText("rel").orEmpty() == "alternate") link = l.optText("href").orEmpty()
            }
            if (link.isNullOrBlank()) continue
            val cats = e.optJSONArray("category")?.let { arr ->
                (0 until arr.length()).map { arr.getJSONObject(it).optText("term").orEmpty() }
            } ?: emptyList()
            if ("Chapter" in cats) continue
            val thumb = e.optJSONObject("media\$thumbnail")?.optText("url").orEmpty()
                ?.takeIf { it.isNotBlank() }
                ?.replace(Regex("""/s\d+(-c)?/"""), "/w400/")
                ?.replace(Regex("""=s\d+(-c)?$"""), "=w400")
            out += SeriesEntry(
                title = e.optJSONObject("title")?.optText("\$t").orEmpty().orEmpty(),
                path = link.removePrefix(baseUrl).ifBlank { "/" },
                cats = cats,
                cover = thumb,
            )
        }
        return out to total
    }

    private fun toManga(e: SeriesEntry): SManga = SManga.create().apply {
        url = e.path
        title = e.title
        thumbnail_url = e.cover
        genre = e.cats.filter { it in GENRES }.joinToString().takeIf { it.isNotBlank() }
        status = when (e.cats.firstOrNull { it in STATUSES }?.lowercase()) {
            "ongoing" -> SManga.ONGOING
            "completed", "complete", "end", "tamat" -> SManga.COMPLETED
            "hiatus" -> SManga.ON_HIATUS
            "dropped", "cancelled", "canceled" -> SManga.CANCELLED
            else -> SManga.UNKNOWN
        }
        initialized = false
    }

    // Blogger tidak punya metrik populer: Populer = seri terakhir
    // diperbarui, sama seperti Terbaru.
    override suspend fun getPopularManga(page: Int): MangasPage = latest(page)

    override suspend fun getLatestUpdates(page: Int): MangasPage = latest(page)

    private suspend fun latest(page: Int): MangasPage {
        val (entries, total) = seriesFeed("-label:Chapter", page)
        return MangasPage(entries.map(::toManga), page * PAGE_SIZE < total)
    }

    override fun getFilterList(): FilterList = FilterList(GenreFilter())

    private class GenreFilter : Filter.Select<String>(
        "Genre",
        arrayOf("Semua") + GENRE_LIST.toTypedArray(),
    )

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val genre = filters.filterIsInstance<GenreFilter>().firstOrNull()
            ?.let { GENRE_LIST.getOrNull(it.state - 1) }
        val q = buildString {
            append("-label:Chapter")
            if (genre != null) append(" label:").append(genre)
            if (query.isNotBlank()) append(' ').append(query.trim())
        }
        val (entries, total) = seriesFeed(q, page)
        return MangasPage(entries.map(::toManga), page * PAGE_SIZE < total)
    }

    private companion object {
        const val PAGE_SIZE = 20

        val GENRE_LIST = listOf(
            "Action", "Adventure", "Comedy", "Drama", "Fantasy", "Historical",
            "Horror", "Josei", "Magic", "Manhua", "Manhwa", "Manga", "Mystery",
            "Romance", "Shoujo",
        )
        val GENRES = GENRE_LIST.toSet()
        val STATUSES = setOf("Ongoing", "Completed", "End", "Hiatus", "Dropped", "Tamat")
    }
}
