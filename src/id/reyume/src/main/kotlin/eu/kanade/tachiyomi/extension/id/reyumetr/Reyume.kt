package eu.kanade.tachiyomi.extension.id.reyumetr

import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.multisrc.hostlock.optText
import eu.kanade.tachiyomi.multisrc.zeistmanga.ZeistMangaSource
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SManga
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.IOException

/**
 * ReYume: Indonesian ZeistManga (Blogger) source, own extension + icon.
 *
 * Popular/latest override (29 Dec 2026, user screenshot: Jelajahi =
 * Terbaru): the shared ZeistManga listing reads the Series feed for
 * both, popular by published and latest by updated, but on this site
 * series posts are never bumped (published == updated), so both lists
 * were byte-identical. Popular now reads the homepage Popular Posts
 * widget (Blogger view counts, 10 titles) followed by the remaining
 * series by their numeric score label; latest follows chapter-post
 * activity, mapping each chapter's series-title label back to its
 * series post. Search/detail/chapters/reader stay in ZeistMangaSource.
 */
class Reyume : ZeistMangaSource("ReYume", "https://www.re-yume.my.id") {

    private data class SeriesEntry(
        val title: String,
        val path: String,
        val cats: List<String>,
        val cover: String?,
        val score: Double,
    )

    private suspend fun fetchText(url: String): String {
        val response = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry()
        } catch (e: Exception) {
            throw IOException("$name: gagal memuat $url (${e.message})", e)
        }
        response.use {
            if (!it.isSuccessful) throw IOException("$name HTTP ${it.code} saat memuat $url")
            return it.body.string()
        }
    }

    private suspend fun feedEntries(
        label: String,
        startIndex: Int,
        maxResults: Int,
    ): Pair<List<SeriesEntry>, Int> {
        val url = "$baseUrl/feeds/posts/default/-/${encodeLabel(label)}".toHttpUrl().newBuilder()
            .addQueryParameter("alt", "json")
            .addQueryParameter("max-results", maxResults.toString())
            .addQueryParameter("start-index", startIndex.toString())
            .build().toString()
        val feed = try {
            JSONObject(fetchText(url)).getJSONObject("feed")
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("$name: feed Blogger tidak valid di $url (${e.message})", e)
        }
        val total = feed.optJSONObject("openSearch\$totalResults")?.optText("\$t")
            ?.toIntOrNull() ?: 0
        val entries = feed.optJSONArray("entry") ?: JSONArray()
        val out = mutableListOf<SeriesEntry>()
        for (i in 0 until entries.length()) {
            val e = entries.getJSONObject(i)
            val links = e.optJSONArray("link") ?: JSONArray()
            var link: String? = null
            for (j in 0 until links.length()) {
                val l = links.getJSONObject(j)
                if (l.optText("rel") == "alternate") link = l.optText("href")
            }
            if (link.isNullOrBlank()) continue
            val cats = e.optJSONArray("category")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.getJSONObject(it).optText("term") }
            } ?: emptyList()
            val cover = e.optJSONObject("media\$thumbnail")?.optText("url")
                ?.takeIf { it.isNotBlank() }
                ?.replace(Regex("""/s\d+(-c)?/"""), "/w400/")
                ?.replace(Regex("""=s\d+(-c)?$"""), "=w400")
            out += SeriesEntry(
                title = e.optJSONObject("title")?.optText("\$t").orEmpty(),
                path = link.removePrefix(baseUrl).ifBlank { "/" },
                cats = cats,
                cover = cover,
                score = cats.firstNotNullOfOrNull { it.toDoubleOrNull() } ?: 0.0,
            )
        }
        return out to total
    }

    private fun encodeLabel(label: String): String =
        java.net.URLEncoder.encode(label, "UTF-8").replace("+", "%20")

    private suspend fun allSeries(): List<SeriesEntry> {
        val all = mutableListOf<SeriesEntry>()
        var start = 1
        while (true) {
            val (entries, total) = feedEntries("Series", start, FEED_PAGE_SIZE)
            if (entries.isEmpty()) break
            all += entries
            if (all.size >= total) break
            start += entries.size
        }
        return all
    }

    private fun SeriesEntry.toManga(): SManga = SManga.create().apply {
        url = path
        title = this@toManga.title
        thumbnail_url = cover
        genre = cats.filter { it in GENRES }.joinToString().takeIf { it.isNotBlank() }
        status = when (cats.firstOrNull { it in STATUSES }?.lowercase()) {
            "ongoing" -> SManga.ONGOING
            "completed", "end", "tamat" -> SManga.COMPLETED
            "hiatus" -> SManga.ON_HIATUS
            "dropped" -> SManga.CANCELLED
            else -> SManga.UNKNOWN
        }
        initialized = false
    }

    private fun paginate(all: List<SManga>, page: Int): MangasPage {
        val from = (page - 1) * PAGE_SIZE
        if (from >= all.size) return MangasPage(emptyList(), false)
        val slice = all.subList(from, minOf(from + PAGE_SIZE, all.size))
        return MangasPage(slice, from + PAGE_SIZE < all.size)
    }

    override suspend fun getPopularManga(page: Int): MangasPage {
        // Homepage Popular Posts widget = Blogger view-count ranking.
        val doc = Jsoup.parse(fetchText("$baseUrl/"), baseUrl)
        val widget = doc.select("#PopularPosts2 article").mapNotNull { article ->
            val a = article.selectFirst("a[href]") ?: return@mapNotNull null
            val title = article.select("a[href]").map { it.text().trim() }
                .maxByOrNull { it.length }?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val cover = article.selectFirst("img")?.let {
                it.attr("data-src").ifBlank { it.attr("src") }
            }?.takeIf { it.isNotBlank() }?.replace("/w300/", "/w400/")
            SManga.create().apply {
                url = a.absUrl("href").removePrefix(baseUrl).ifBlank { a.attr("href") }
                this.title = title
                thumbnail_url = cover
                initialized = false
            }
        }.distinctBy { it.url }
        val seen = widget.map { it.url }.toSet()
        val rest = allSeries()
            .filter { it.path !in seen }
            .sortedByDescending { it.score }
            .map { it.toManga() }
        return paginate(widget + rest, page)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        // Latest = most recent chapter activity, not series-post dates.
        val series = allSeries()
        val byLabel = mutableMapOf<String, SeriesEntry>()
        for (entry in series) {
            for (cat in entry.cats) {
                if (cat !in KNOWN_CATS && cat.toDoubleOrNull() == null) {
                    byLabel.putIfAbsent(cat, entry)
                }
            }
        }
        val ordered = LinkedHashMap<String, SManga>()
        var start = 1
        var exhausted = false
        while (ordered.size <= page * PAGE_SIZE && !exhausted) {
            val (chapters, total) = feedEntries("Chapter", start, FEED_PAGE_SIZE)
            if (chapters.isEmpty()) break
            for (chapter in chapters) {
                val label = chapter.cats.firstOrNull { it != "Chapter" } ?: continue
                val entry = byLabel[label] ?: continue
                ordered.putIfAbsent(entry.path, entry.toManga())
            }
            start += chapters.size
            exhausted = start > total
        }
        val all = ordered.values.toList()
        val result = paginate(all, page)
        return MangasPage(result.mangas, result.hasNextPage || !exhausted)
    }

    private companion object {
        const val PAGE_SIZE = 20
        const val FEED_PAGE_SIZE = 150

        val GENRES = setOf(
            "Action", "Adventure", "Animals", "Comedy", "Demons", "Drama", "Ecchi",
            "Fantasy", "Full Color", "Game", "Gender Bender", "Harem", "Historical",
            "Horror", "Isekai", "Josei", "Magic", "Martial Arts", "Martial Art",
            "Mature", "Mecha", "Military", "Music", "Mystery", "Office Worker",
            "One Shot", "Police", "Psychological", "Reincarnation", "Romance",
            "School Life", "School", "Sci-Fi", "Seinen", "Shoujo", "Shoujo Ai",
            "Shounen", "Shounen Ai", "Slice of Life", "Sports", "Super Power",
            "Supernatural", "System", "Thriller", "Tragedy", "Vampire", "Yuri",
            "Webtoon", "Doujinshi", "Adult",
        )
        val STATUSES = setOf("Ongoing", "Completed", "End", "Hiatus", "Dropped", "Tamat")
        val KNOWN_CATS = GENRES + STATUSES + setOf(
            "Series", "Project", "Update", "Chapter", "Manga", "Manhwa", "Manhua",
            "Western", "Blog", "A-Z", "New", "JP", "ID", "china", "China",
            "Jepang", "Korea", "tess",
        )
    }
}
