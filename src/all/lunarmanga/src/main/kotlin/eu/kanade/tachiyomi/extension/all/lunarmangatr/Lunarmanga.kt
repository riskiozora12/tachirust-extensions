package eu.kanade.tachiyomi.extension.all.lunarmangatr

import eu.kanade.tachiyomi.multisrc.lunarmanga.LunarMangaSource

/** Lunar Manga (all): dedicated API parser (28 Dec 2026 fix);
 * own icon, host-locked. Reader pages are anti-bot sealed on the
 * site, so the reader errors honestly toward WebView. */
class Lunarmanga : LunarMangaSource("all")
