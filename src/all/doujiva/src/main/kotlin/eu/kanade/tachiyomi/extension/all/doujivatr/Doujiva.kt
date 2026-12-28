package eu.kanade.tachiyomi.extension.all.doujivatr

import eu.kanade.tachiyomi.multisrc.doujiva.DoujivaSource

/** Doujiva (all): dedicated parser since 28 Dec 2026 (detail
 * loaded but 0 chapters under the generic engine; chapters are
 * /manga/<slug>/read/<id> anchors). Own icon, host-locked. */
class Doujiva : DoujivaSource()
