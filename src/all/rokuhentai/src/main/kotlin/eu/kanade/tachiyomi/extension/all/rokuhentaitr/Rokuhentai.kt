package eu.kanade.tachiyomi.extension.all.rokuhentaitr

import eu.kanade.tachiyomi.multisrc.rokuhentai.RokuHentaiSource

/** Roku Hentai (all): dedicated parser since 1.6.2 (28 Dec 2026) --
 * the generic engine parsed 0 titles on this custom gallery site
 * (.site-manga-card cards, /<id> details, /<id>/0 reader). */
class Rokuhentai : RokuHentaiSource()
