package eu.kanade.tachiyomi.extension.en.erisscanstr

import eu.kanade.tachiyomi.multisrc.erisscans.ErisScansSource

/** Eris Scans: dedicated parser 29 Dec 2026 (reader pages are
 * img.myImage[uid] -> cdn.meowing.org/uploads/<uid>, covers are
 * background-image divs; the generic engine found neither).
 * Own icon, host-locked, versionId 2. */
class Erisscans : ErisScansSource()
