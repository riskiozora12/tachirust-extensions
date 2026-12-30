package eu.kanade.tachiyomi.extension.en.drakescanstr

import eu.kanade.tachiyomi.multisrc.genericen.GenericEnSource

/** Drake Scans: English source added 28 Dec 2026 from the Keiyoushi catalog
 * (user order: all English sources). Generic multi-theme engine; own icon. */
class Drakescans : GenericEnSource("Drake Scans", "https://drakecomic.net", genreRoute = "/genres/{v}", genreList = listOf("Action" to "/genres/action", "Adventure" to "/genres/adventure", "Comedy" to "/genres/comedy", "Cultivation" to "/genres/cultivation", "Drama" to "/genres/drama", "Fantasy" to "/genres/fantasy", "Harem" to "/genres/harem", "Martial arts" to "/genres/martial-arts", "Romance" to "/genres/romance", "Shounen" to "/genres/shounen", "Supernatural" to "/genres/supernatural", "System" to "/genres/system"))
