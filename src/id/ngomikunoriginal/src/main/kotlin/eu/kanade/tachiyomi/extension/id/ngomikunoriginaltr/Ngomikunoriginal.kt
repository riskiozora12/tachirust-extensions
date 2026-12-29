package eu.kanade.tachiyomi.extension.id.ngomikunoriginaltr

import eu.kanade.tachiyomi.multisrc.mangathemesia.MangaThemesiaSource

/**
 * Ngomik (unoriginal) (id): 02.ngomik.cc is a MangaThemesia
 * (WordPress MangaStream) site, archive /manga/. Dedicated parser
 * since 29 Dec 2026 (user screenshot: no genre filter, Latest stuck
 * on the generic engine). MangaThemesiaSource provides the genre
 * TriState filter (site numeric genre IDs resolved from the site's
 * own filter form), Popular/Latest paging via order=popular/update,
 * search, detail chapters from #chapterlist and ts_reader pages.
 * Live-tested 29 Dec 2026: Latest/Popular 22 cards/page with next
 * page, genre Action/Romance filter, Nano Machine 345 chapters,
 * reader chapter 1 images.
 */
class Ngomikunoriginal : MangaThemesiaSource(
    "Ngomik (unoriginal)",
    "https://02.ngomik.cc",
    "id",
    genreList = listOf("Action" to "action", "Adult" to "adult", "Adventure" to "adventure", "Bloody" to "bloody", "Comedy" to "comedy", "Cooking" to "cooking", "Demons" to "demons", "Doujinshi" to "doujinshi", "Drama" to "drama", "Ecchi" to "ecchi", "Fantasy" to "fantasy", "Game" to "game", "Gender Bender" to "gender-bender", "Harem" to "harem", "Historical" to "historical", "Horror" to "horror", "Isekai" to "isekai", "Josei" to "josei", "Lolicon" to "lolicon", "Mafia" to "mafia", "Magic" to "magic", "Martial Arts" to "martial-arts", "Mature" to "mature", "Mecha" to "mecha", "Medical" to "medical", "Mystery" to "mystery", "Overpowered" to "overpowered", "Psychological" to "psychological", "Reincarnation" to "reincarnation", "Returner" to "returner", "Revenge" to "revenge", "Romance" to "romance", "School" to "school", "School Life" to "school-life", "Sci-fi" to "sci-fi", "Seinen" to "seinen", "Shotacon" to "shotacon", "Shoujo" to "shoujo", "Shoujo Ai" to "shoujo-ai", "Shounen" to "shounen", "Shounen Ai" to "shounen-ai", "Slice of Life" to "slice-of-life", "Smut" to "smut", "Sports" to "sports", "Superhero" to "superhero", "Supernatural" to "supernatural", "Thriller" to "thriller", "Tragedy" to "tragedy", "Webtoons" to "webtoons", "Yaoi" to "yaoi", "Yuri" to "yuri"),
)
