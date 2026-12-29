package eu.kanade.tachiyomi.extension.id.komikkitatr

import eu.kanade.tachiyomi.multisrc.mangathemesia.MangaThemesiaSource

/** KomikKita: Indonesian MangaThemesia source from the 27 Dec 2026 source research (not in Keiyoushi). Live-tested 27 Dec 2026: /manga/?order=popular cards, detail with 1253 chapter links (One Piece), readerarea CDN images, 70 genre filters incl. Adult (MIXED). Own extension + site icon. */
class KomikKita : MangaThemesiaSource("KomikKita", "https://komikkita.net",
    genreList = listOf("Action" to "action", "Adult" to "adult", "Adventure" to "adventure", "Comedy" to "comedy", "Doujinshi" to "doujinshi", "Drama" to "drama", "Ecchi" to "ecchi", "Fantasy" to "fantasy", "Gender Bender" to "gender-bender", "Harem" to "harem", "Historical" to "historical", "Horror" to "horror", "Josei" to "josei", "Lolicon" to "lolicon", "Martial Arts" to "martial-arts", "Mature" to "mature", "Mecha" to "mecha", "Mystery" to "mystery", "Psychological" to "psychological", "Romance" to "romance", "School Life" to "school-life", "Sci-fi" to "sci-fi", "Seinen" to "seinen", "Shotacon" to "shotacon", "Shoujo" to "shoujo", "Shoujo Ai" to "shoujo-ai", "Shounen" to "shounen", "Shounen Ai" to "shounen-ai", "Slice of Life" to "slice-of-life", "Smut" to "smut", "Sports" to "sports", "Supernatural" to "supernatural", "Tragedy" to "tragedy", "Yaoi" to "yaoi", "Yuri" to "yuri"),
)
