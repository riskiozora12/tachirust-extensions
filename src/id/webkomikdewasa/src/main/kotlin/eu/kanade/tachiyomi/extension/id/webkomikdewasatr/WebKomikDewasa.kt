package eu.kanade.tachiyomi.extension.id.webkomikdewasatr

import eu.kanade.tachiyomi.multisrc.mangathemesia.MangaThemesiaSource
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import java.io.IOException

/**
 * Web Komik Dewasa (webkomikdewasa.top), dedicated parser 29 Dec 2026.
 *
 * User screenshot: Terbaru/Jelajahi identical and detail chapters leaked
 * other titles ("Manhwa Warna...", "Completed Manga...") with every date
 * "Hari Ini". Cause: the module ran the generic engine, which scraped
 * recommendation/sidebar series links on the detail page as chapters.
 *
 * The site is MangaThemesia with archive slug "series" (verified live
 * 29 Dec 2026 via impit):
 *  - Popular: GET /series/?order=popular&page=N (20 .bsx cards)
 *  - Latest:  GET /series/?order=update&page=N (page 2 differs)
 *  - Search:  GET /?s=<query>&post_type=manga&paged=N
 *  - Detail:  /series/<slug>/, chapters only in #chapterlist li
 *    (.chapternum/.chapterdate, e.g. "December 28, 2026")
 *  - Reader:  ts_reader.run sources images
 *
 * On top of the shared MangaThemesia parser, chapters are filtered to
 * this series' own slug so a sidebar/recommendation link can never
 * leak in as a chapter again.
 */
class WebKomikDewasa : MangaThemesiaSource(
    "Web Komik Dewasa",
    "https://webkomikdewasa.top",
    "id",
    archivePath = "series",
    emptyChapterListIsValid = true,
    // Genre list from webkomikdewasa.top/manga/ (verified live
    // 29 Dec 2026); generic list did not match detail tags.
    genreList = listOf("3D" to "3d", "Adik Kakak" to "adik-kakak", "Affair" to "affair", "Ahegao" to "ahegao", "Big Ass" to "big-ass", "Big Breast" to "big-breast", "Big Breasts" to "big-breasts", "Big Cock" to "big-cock", "Bigbreast" to "bigbreast", "Blowjob" to "blowjob", "Cheating" to "cheating", "Corruption" to "corruption", "Creampie" to "creampie", "Doujin" to "doujin", "Doujinshi" to "doujinshi", "Drama" to "drama", "Drama" to "drama-2", "Fantasi" to "fantasi", "Full Color" to "full-color", "Harem" to "harem", "Hijab" to "hijab", "Huge Breasts" to "huge-breasts", "Ibu dan Anak" to "ibu-dan-anak", "Impregnation" to "impregnation", "Komik Indo" to "komik-indo", "Licking" to "licking", "Manga" to "manga", "Manhwa" to "manhwa", "Married Woman" to "married-woman", "Mature" to "mature", "MILF" to "milf", "Mom And Son" to "mom-and-son", "Mother-in-law" to "mother-in-law", "Nakadashi" to "nakadashi", "NTR" to "ntr", "Original" to "original", "Romance" to "romance", "Romance Mesum" to "romance-mesum", "School Life" to "school-life", "Seinen" to "seinen", "Seks Keluarga" to "seks-keluarga", "Slice of Life" to "slice-of-life", "Smut" to "smut", "Sole Female" to "sole-female", "Sole Male" to "sole-male", "Uncensored" to "uncensored"),
) {
    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val update = super.getMangaUpdate(manga, chapters, fetchDetails, fetchChapters)
        if (!fetchChapters) return update
        val slug = manga.url.trim('/').substringAfterLast('/')
        val own = update.chapters.filter { chapter ->
            val path = chapter.url.trim('/')
            path == slug || path.startsWith("$slug-")
        }
        if (own.isEmpty() && update.chapters.isNotEmpty()) {
            throw IOException(
                "Tidak ada chapter milik judul ini / no chapters for this series — ${getMangaUrl(manga)}",
            )
        }
        return SMangaUpdate(update.manga, own)
    }
}
