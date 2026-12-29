package eu.kanade.tachiyomi.extension.id.komikstationtr

import eu.kanade.tachiyomi.multisrc.mangathemesia.MangaThemesiaSource

/** Komik Station: Indonesian source, live-tested 27 Dec 2026. Genre list from the site's own genre form/page, verified live 29 Dec 2026 (generic list did not match detail tags). Own extension + site logo icon. */
class KomikStation : MangaThemesiaSource(
    "Komik Station", "https://komikstation.org",
    genreList = listOf("Action" to "action", "Adventure" to "adventure", "Comedy" to "comedy", "Doujinshi" to "doujinshi", "Drama" to "drama", "Ecchi" to "ecchi", "Fantasy" to "fantasy", "Gender Bender" to "gender-bender", "Harem" to "harem", "Historical" to "historical", "Horror" to "horror", "Isekai" to "isekai", "Josei" to "josei", "Martial Arts" to "martial-arts", "Mature" to "mature", "Mecha" to "mecha", "Mystery" to "mystery", "Oneshot" to "oneshot", "Psychological" to "psychological", "rama" to "rama", "Romance" to "romance", "School Life" to "school-life", "Sci-fi" to "sci-fi", "Seinen" to "seinen", "Shoujo" to "shoujo", "Shoujo Ai" to "shoujo-ai", "Shounen" to "shounen", "Shounen Ai" to "shounen-ai", "Slice of Life" to "slice-of-life", "Sports" to "sports", "Supernatural" to "supernatural", "Tragedy" to "tragedy", "Yaoi" to "yaoi", "Yuri" to "yuri"),
)
