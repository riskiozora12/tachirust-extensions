package eu.kanade.tachiyomi.extension.id.shiyurasubtr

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
 * ShiyuraSub (shiyurasub.blogspot.com, Blogger/ZeistManga, tidak ada di
 * Keiyoushi). Detail/chapter/reader dari ZeistMangaSource; listing dan
 * search ditimpa di sini (29 Dec 2026, screenshot user: Terbaru mentok
 * dan sama persis dengan Jelajahi, cover buram).
 *
 * Situs ini hanya punya 14 postingan seri (total postingan 1017, label
 * Chapter 1003), jadi daftar memang habis di 14 judul. Yang salah:
 * Populer (orderby published) dan Terbaru (orderby updated) membaca
 * postingan seri yang sama sehingga urutannya nyaris identik. Terbaru
 * di sini diurutkan dari aktivitas bab terakhir: feed label Chapter
 * 150 bab terbaru, label seri yang pertama muncul paling atas
 * (terbukti live: Detektif Conan ch.1166, Jojolands ch.35, JJLC ch.04,
 * Gantz ch.190, Gamaran ch.70, Opm One ch.145, Jojo part 8 ch.110),
 * seri tanpa bab baru menyusul urutan updated. Populer tetap urutan
 * updated postingan seri (Blogger tidak punya metrik populer).
 *
 * Cover buram karena thumbnail Blogger bentuk "...=s72-c" (akhiran)
 * tidak kena regex "/s72-c/" di parser bersama, jadi tetap 72px.
 * Di sini kedua bentuk dinaikkan ke w400 (terbukti live HTTP 200).
 */
class Shiyurasub : ZeistMangaSource("ShiyuraSub", "https://shiyurasub.blogspot.com") {

    private data class SeriesEntry(
        val title: String,
        val path: String,
        val cats: List<String>,
        val cover: String?,
    )

    private suspend fun feedJson(path: String, query: String?, maxResults: Int, orderBy: String?): JSONObject {
        val builder = "$baseUrl/feeds/posts/default$path".toHttpUrl().newBuilder()
            .addQueryParameter("alt", "json")
            .addQueryParameter("max-results", maxResults.toString())
        if (orderBy != null) builder.addQueryParameter("orderby", orderBy)
        if (!query.isNullOrBlank()) builder.addQueryParameter("q", query)
        val url = builder.build().toString()
        val body = client.newCall(Request.Builder().url(url).headers(headers).build())
            .awaitSuccessRetry().use { it.body.string() }
        return try {
            JSONObject(body).getJSONObject("feed")
        } catch (e: Exception) {
            throw IOException("$name: feed Blogger tidak valid di $url (${e.message})", e)
        }
    }

    private fun entriesOf(feed: JSONObject): List<SeriesEntry> {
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
        return out
    }

    private suspend fun seriesFeed(query: String): List<SeriesEntry> =
        entriesOf(feedJson("", query, MAX_SERIES, "updated"))
            .filter { "Chapter" !in it.cats }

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

    private fun pageOf(entries: List<SeriesEntry>, page: Int): MangasPage {
        val from = (page - 1) * PAGE_SIZE
        if (from >= entries.size) return MangasPage(emptyList(), false)
        val slice = entries.subList(from, minOf(from + PAGE_SIZE, entries.size))
        return MangasPage(slice.map(::toManga), from + PAGE_SIZE < entries.size)
    }

    override suspend fun getPopularManga(page: Int): MangasPage =
        pageOf(seriesFeed("-label:Chapter"), page)

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val series = seriesFeed("-label:Chapter")
        // Urutan aktivitas bab: label seri dari bab-bab terbaru.
        val chapters = entriesOf(feedJson("/-/Chapter", null, MAX_CHAPTER_SCAN, "published"))
        val activeLabels = mutableListOf<String>()
        for (chapter in chapters) {
            for (cat in chapter.cats) {
                if (cat !in NON_SERIES_CATS && cat !in activeLabels) activeLabels += cat
            }
        }
        val ranked = series.sortedBy { entry ->
            val rank = activeLabels.indexOfFirst { it in entry.cats }
            if (rank < 0) Int.MAX_VALUE else rank
        }
        return pageOf(ranked, page)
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
        return pageOf(seriesFeed(q), page)
    }

    private companion object {
        const val PAGE_SIZE = 20
        const val MAX_SERIES = 150
        const val MAX_CHAPTER_SCAN = 150

        val GENRE_LIST = listOf(
            "Action", "Adventure", "Comedy", "Drama", "Fantasy", "Gore",
            "Historical", "Horror", "Martial Arts", "Mystery", "Parody",
            "Police", "Psychological", "Sci-Fi", "Seinen", "Shounen",
            "Super Power", "Supernatural",
        )
        val GENRES = GENRE_LIST.toSet()
        val STATUSES = setOf("Ongoing", "Completed", "End", "Hiatus", "Dropped", "Tamat")
        val NON_SERIES_CATS = GENRES + STATUSES + setOf(
            "Chapter", "Series", "Project", "Update", "Manga", "Manhwa", "Manhua",
        )
    }
}
