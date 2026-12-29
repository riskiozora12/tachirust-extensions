package eu.kanade.tachiyomi.extension.id.narasininjatr

import eu.kanade.tachiyomi.multisrc.mangathemesia.MangaThemesiaSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import java.net.URLEncoder

/**
 * NarasiNinja: Indonesian MIXED MangaThemesia source, archive at /komik.
 *
 * Fix 29 Dec 2026 (user screenshot: Terbaru mentok): the archive page
 * carries an EMPTY #pagination-container.hpage that the site fills via
 * JS, so the shared parser's hasNext fallback ("no pagination block +
 * full page") never fired and every list stopped at page 1. Live proof
 * (impit + phone proxy): Terbaru p1/p2/p3 = 21/21/21 different cards,
 * Populer p1 differs from Terbaru, search /search/<query>?page=N =
 * 20/page with page 2 different, detail The Dignity of a Chaebol =
 * 33 chapternum rows, reader chapter-1 images on yuucdn.com.
 * Search uses the site's own /search/<query> route (its form redirects
 * there); the shared WordPress ?s= search returned the archive instead.
 */
class NarasiNinja : MangaThemesiaSource("NarasiNinja", "https://narasininja.net", archivePath = "komik",
    genreList = listOf("Action" to "action", "Adaptation" to "adaptation", "Adventure" to "adventure", "Comedy" to "comedy", "Crossdressing" to "crossdressing", "Drama" to "drama", "Fantasy" to "fantasy", "Harem" to "harem", "Historical" to "historical", "Horror" to "horror", "Martial Arts" to "martial-arts", "Mature" to "mature", "Mystery" to "mystery", "Romance" to "romance", "School Life" to "school-life", "Sci-fi" to "sci-fi", "Seinen" to "seinen", "Shounen" to "shounen", "Slice of Life" to "slice-of-life", "Super Power" to "super-power", "Supernatural" to "supernatural", "Tragedy" to "tragedy"),
) {

    // Full page (archive 21, search 20) means another page exists; the
    // JS-filled pagination container cannot be trusted server-side.
    private fun MangasPage.withHasNext(): MangasPage =
        MangasPage(mangas, mangas.size >= 20)

    override suspend fun getPopularManga(page: Int): MangasPage =
        super.getPopularManga(page).withHasNext()

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        super.getLatestUpdates(page).withHasNext()

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        if (query.isBlank()) return super.getSearchManga(page, query, filters).withHasNext()
        val encoded = URLEncoder.encode(query.trim(), "UTF-8").replace("+", "%20")
        return fetchMangaPage(
            "$baseUrl/search/$encoded?page=$page",
            page,
            emptyIsError = false,
        ).withHasNext()
    }
}
