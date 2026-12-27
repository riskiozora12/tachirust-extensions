package eu.kanade.tachiyomi.extension.id.idamantr

import eu.kanade.tachiyomi.multisrc.mangathemesia.MangaThemesiaSource
import eu.kanade.tachiyomi.multisrc.zeistmanga.ZeistMangaSource
import eu.kanade.tachiyomi.multisrc.zmanga.ZMangaSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory

/** Indonesia Aman (TachiRust): 7 Indonesian sources, live-tested 27 Dec 2026. */
class IdAmanFactory : SourceFactory {
    override fun createSources(): List<Source> = listOf(
        object : MangaThemesiaSource("Komik Station", "https://komikstation.org") {},
        object : MangaThemesiaSource("Manhwa List", "https://m1.manhwalist.my.id") {},
        object : MangaThemesiaSource("Ngomik", "https://02.ngomik.cc") {},
        object : ZeistMangaSource("ReYume", "https://www.re-yume.my.id") {},
        object : ZeistMangaSource("LepoyTL", "https://www.lepoytl.my.id") {},
        object : ZeistMangaSource("NgamenKomik", "https://ngamenkomik05.blogspot.com") {},
        object : ZeistMangaSource("ShiyuraSub", "https://shiyurasub.blogspot.com") {},
    )
}
