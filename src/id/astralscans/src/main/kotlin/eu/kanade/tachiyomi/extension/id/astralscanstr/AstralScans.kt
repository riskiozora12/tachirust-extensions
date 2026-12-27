package eu.kanade.tachiyomi.extension.id.astralscanstr

import eu.kanade.tachiyomi.multisrc.mangathemesia.MangaThemesiaSource

/**
 * Astral Scans: Indonesian source, live-tested via UR exit 27 Dec 2026
 * (popular/latest/detail/reader 200; chapters load via the theme's
 * admin-ajax get_chapters endpoint, handled by the multisrc fallback).
 * Own extension + site logo icon.
 */
class AstralScans : MangaThemesiaSource("Astral Scans", "https://astralscans.site")
