package eu.kanade.tachiyomi.extension.id.komikdewasaarttr

import eu.kanade.tachiyomi.multisrc.mangathemesia.MangaThemesiaSource
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate

/**
 * Komik Dewasa Art: Indonesian NSFW MangaThemesia source, archive at /komik/.
 * Own extension + site logo icon.
 *
 * Chapter order: this site lists chapters oldest-first in the DOM
 * (verified live 1 Jan 2027: 160 chapters ascending 1..160, decimal
 * 3 < 3.5 < 4, single-chapter series unaffected), while the host expects
 * newest-first, so the parsed list is reversed here. Only when chapters
 * were actually fetched; a details-only update must not flip the
 * caller's existing list.
 */
class KomikDewasaArt : MangaThemesiaSource("Komik Dewasa Art", "https://komikdewasa.art", archivePath = "komik") {

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val update = super.getMangaUpdate(manga, chapters, fetchDetails, fetchChapters)
        if (!fetchChapters) return update
        return SMangaUpdate(update.manga, update.chapters.reversed())
    }
}
