package eu.kanade.tachiyomi.extension.id.manhwalisttr

import eu.kanade.tachiyomi.multisrc.mangathemesia.MangaThemesiaSource

/**
 * Manhwa List: Indonesian source, live-tested 27 Dec 2026. Own extension +
 * site logo icon. Chapters are server-rendered (#chapterlist li), so an
 * empty container is a series with no chapter yet, not an error.
 */
class ManhwaList : MangaThemesiaSource(
    "Manhwa List",
    "https://m1.manhwalist.my.id",
    emptyChapterListIsValid = true,
)
