package eu.kanade.tachiyomi.extension.id.idcampurantr

import eu.kanade.tachiyomi.multisrc.mangathemesia.MangaThemesiaSource
import eu.kanade.tachiyomi.multisrc.zeistmanga.ZeistMangaSource
import eu.kanade.tachiyomi.multisrc.zmanga.ZMangaSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory

/** Indonesia Campuran (TachiRust): 4 Indonesian sources, live-tested 27 Dec 2026. */
class IdCampuranFactory : SourceFactory {
    override fun createSources(): List<Source> = listOf(
        object : MangaThemesiaSource("Rosyscans", "https://rosyscans.com") {},
        object : ZeistMangaSource("Aarlas", "https://www.arlas.online") {},
        object : ZeistMangaSource("IniOtaku", "https://www.iniotaku2.com") {},
        object : ZMangaSource("Maid - Manga", "https://www.maid.my.id") {},
    )
}
