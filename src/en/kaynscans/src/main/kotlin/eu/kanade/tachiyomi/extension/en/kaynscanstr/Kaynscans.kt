package eu.kanade.tachiyomi.extension.en.kaynscanstr

import eu.kanade.tachiyomi.multisrc.genericen.GenericEnSource

/** Kayn Scans: English source added 28 Dec 2026 from the Keiyoushi catalog
 * (user order: all English sources). Generic multi-theme engine; own icon. */
class Kaynscans : GenericEnSource("Kayn Scans", "https://kaynscans.com", genreRoute = "/genres/{v}", genreList = listOf("Action" to "/genres/action", "Adventure" to "/genres/adventure", "Comedy" to "/genres/comedy", "Drama" to "/genres/drama", "Fantasy" to "/genres/fantasy", "Harem" to "/genres/harem", "Historical" to "/genres/historical", "Martial arts" to "/genres/martial-arts", "Romance" to "/genres/romance", "Seinen" to "/genres/seinen", "Shounen" to "/genres/shounen", "Supernatural" to "/genres/supernatural"))
