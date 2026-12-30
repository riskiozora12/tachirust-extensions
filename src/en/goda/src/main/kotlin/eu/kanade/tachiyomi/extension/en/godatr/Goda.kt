package eu.kanade.tachiyomi.extension.en.godatr

import eu.kanade.tachiyomi.multisrc.genericen.GenericEnSource

/** Goda: English source added 28 Dec 2026 from the Keiyoushi catalog
 * (user order: all English sources). Generic multi-theme engine; own icon. */
class Goda : GenericEnSource("Goda", "https://manhuascans.org", genreRoute = "/manga-tag/{v}", genreList = listOf("ACTION" to "/manga-tag/action", "FANTASY" to "/manga-tag/fantasy", "ISEKAI" to "/manga-tag/isekai", "SHOUJO" to "/manga-tag/shoujo", "SHOUNEN" to "/manga-tag/shounen", "SYSTEM" to "/manga-tag/system", "WUXIA" to "/manga-tag/wuxia"))
