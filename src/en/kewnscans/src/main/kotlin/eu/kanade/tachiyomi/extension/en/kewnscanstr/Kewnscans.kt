package eu.kanade.tachiyomi.extension.en.kewnscanstr

import eu.kanade.tachiyomi.multisrc.genericen.GenericEnSource

/** Kewn Scans: English source added 28 Dec 2026 from the Keiyoushi catalog
 * (user order: all English sources). Generic multi-theme engine; own icon. */
class Kewnscans : GenericEnSource("Kewn Scans", "https://kewnscans.org", genreList = listOf("Action" to "/series/?genre=action", "Cooking" to "/series/?genre=cooking", "Drama" to "/series/?genre=drama", "Fantasy" to "/series/?genre=fantasy", "Historical" to "/series/?genre=historical", "Reincarnation" to "/series/?genre=reincarnation", "Romance" to "/series/?genre=romance", "Slice of Life" to "/series/?genre=slice of life", "Sports" to "/series/?genre=sports"))
