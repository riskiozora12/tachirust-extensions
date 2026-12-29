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
