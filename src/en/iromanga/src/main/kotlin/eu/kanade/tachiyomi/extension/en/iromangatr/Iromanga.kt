package eu.kanade.tachiyomi.extension.en.iromangatr

import eu.kanade.tachiyomi.multisrc.genericen.GenericEnSource

/** Iro Manga: English source added 28 Dec 2026 from the Keiyoushi catalog
 * (user order: all English sources). Generic multi-theme engine; own icon. */
class Iromanga : GenericEnSource("Iro Manga", "https://iromanga.com", genreRoute = "/genre/{v}", genreList = listOf("Action" to "/genre/action", "Adventure" to "/genre/adventure", "Comedy" to "/genre/comedy", "Drama" to "/genre/drama", "Fantasy" to "/genre/fantasy", "Horror" to "/genre/horror", "Mystery" to "/genre/mystery", "Psychological" to "/genre/psychological", "Romance" to "/genre/romance", "School Life" to "/genre/school-life", "Sci-Fi" to "/genre/sci-fi", "Shounen" to "/genre/shounen", "Slice of Life" to "/genre/slice-of-life", "Sports" to "/genre/sports", "Supernatural" to "/genre/supernatural", "Thriller" to "/genre/thriller"))
