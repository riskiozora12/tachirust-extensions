package eu.kanade.tachiyomi.extension.en.hentaratr

import eu.kanade.tachiyomi.multisrc.genericen.GenericEnSource

/** Hentara: English source added 28 Dec 2026 from the Keiyoushi catalog
 * (user order: all English sources). Generic multi-theme engine; own icon. */
class Hentara : GenericEnSource("Hentara", "https://hentara.com", genreRoute = "/genres/{v}-manhwa", genreList = listOf("Action" to "/genres/action-manhwa", "Adult" to "/genres/adult-manhwa", "Comedy" to "/genres/comedy-manhwa", "Doujinshi" to "/genres/doujinshi-manhwa", "Drama" to "/genres/drama-manhwa", "Fantasy" to "/genres/fantasy-manhwa", "Harem" to "/genres/harem-manhwa", "Isekai" to "/genres/isekai-manhwa", "Mature" to "/genres/mature-manhwa", "Romance" to "/genres/romance-manhwa", "School Life" to "/genres/school-life-manhwa", "Slice of Life" to "/genres/slice-of-life-manhwa"))
