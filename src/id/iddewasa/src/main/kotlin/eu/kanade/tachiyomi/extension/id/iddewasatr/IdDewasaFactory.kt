package eu.kanade.tachiyomi.extension.id.iddewasatr

import eu.kanade.tachiyomi.multisrc.mangathemesia.MangaThemesiaSource
import eu.kanade.tachiyomi.multisrc.zeistmanga.ZeistMangaSource
import eu.kanade.tachiyomi.multisrc.zmanga.ZMangaSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory

/** Indonesia Dewasa 18+ (TachiRust): 11 Indonesian sources, live-tested 27 Dec 2026. */
class IdDewasaFactory : SourceFactory {
    override fun createSources(): List<Source> = listOf(
        object : MangaThemesiaSource("Dojing.net", "https://dojing.net") {},
        object : MangaThemesiaSource("Kanzenin", "https://kanzenin.info") {},
        object : MangaThemesiaSource("Komik Dewasak", "https://komikdewasa.mom") {},
        object : MangaThemesiaSource("Komikindo", "https://komikindo.blog") {},
        object : MangaThemesiaSource("Komiktap", "https://komiktap.info") {},
        object : MangaThemesiaSource("Mihentai", "https://mihentai.net") {},
        object : MangaThemesiaSource("Sasangeyou", "https://sasangeyou.net") {},
        object : MangaThemesiaSource("Komikmu", "https://komikmu.top", archivePath = "komik") {},
        object : MangaThemesiaSource("Noromax", "https://noromax02.my.id") {},
        object : MangaThemesiaSource("Mangasusu", "https://mangasusuku.com", archivePath = "komik") {},
        object : MangaThemesiaSource("KomikRemaja", "https://komikremaja.art", archivePath = "komik") {},
        object : ZeistMangaSource("Lightsaber Scanlation", "https://lsscanlation.blogspot.com") {},
        object : ZMangaSource("CrotPedia", "https://crotpedia.net") {},
        object : ZMangaSource("Mangapoi", "https://mangapoi.io") {},
        object : ZMangaSource("Shiro Doujin", "https://shirodoujin.com") {},
    )
}
