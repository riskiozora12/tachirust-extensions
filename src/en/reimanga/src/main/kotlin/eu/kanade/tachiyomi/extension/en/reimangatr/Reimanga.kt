package eu.kanade.tachiyomi.extension.en.reimangatr

import eu.kanade.tachiyomi.multisrc.genericen.GenericEnSource

/** ReiManga: English source added 28 Dec 2026 from the Keiyoushi catalog
 * (user order: all English sources). Generic multi-theme engine; own icon. */
class Reimanga : GenericEnSource("ReiManga", "https://reimanga.net", genreRoute = "/advanced-search?genre={v}", genreValues = mapOf("sci-fi" to "scifi"), genreList = listOf("Action" to "/advanced-search?genre=action", "Adventure" to "/advanced-search?genre=adventure", "Comedy" to "/advanced-search?genre=comedy", "Drama" to "/advanced-search?genre=drama", "Fantasy" to "/advanced-search?genre=fantasy", "Horror" to "/advanced-search?genre=horror", "Mecha" to "/advanced-search?genre=mecha", "Mystery" to "/advanced-search?genre=mystery", "Psychological" to "/advanced-search?genre=psychological", "Romance" to "/advanced-search?genre=romance", "Sci-fi" to "/advanced-search?genre=scifi", "Slice of Life" to "/advanced-search?genre=slice-of-life", "Sports" to "/advanced-search?genre=sports", "Supernatural" to "/advanced-search?genre=supernatural", "Thriller" to "/advanced-search?genre=thriller"))
