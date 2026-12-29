package eu.kanade.tachiyomi.extension.id.manhwalisttr

import eu.kanade.tachiyomi.multisrc.mangathemesia.MangaThemesiaSource

/**
 * Manhwa List: Indonesian source, live-tested 27 Dec 2026. Own extension +
 * site logo icon. Chapters are server-rendered (#chapterlist li), so an
 * empty container is a series with no chapter yet, not an error.
 */
class ManhwaList : MangaThemesiaSource(
    "Manhwa List",
    "https://m1.manhwalist.my.id",
    emptyChapterListIsValid = true,
    genreList = listOf("18+" to "18", "4-Koma" to "4-koma", "Academy" to "academy", "Action" to "action", "Adaptation" to "adaptation", "Adult" to "adult", "Adventure" to "adventure", "Age Gap" to "age-gap", "Animals" to "animals", "Anthology" to "anthology", "Apocalypse" to "apocalypse", "Comedy" to "comedy", "Comic" to "comic", "Cooking" to "cooking", "demon" to "demon", "Demons" to "demons", "Doujinshi" to "doujinshi", "Drama" to "drama", "Ecchi" to "ecchi", "Fantasy" to "fantasy", "Fight" to "fight", "Game" to "game", "Gender Bender" to "gender-bender", "Genius" to "genius", "Gore" to "gore", "Harem" to "harem", "Hentai" to "hentai", "Historical" to "historical", "Horror" to "horror", "Hunter" to "hunter", "Hunters" to "hunters", "Isekai" to "isekai", "Josei" to "josei", "Lolicon" to "lolicon", "Long Strip" to "long-strip", "Magic" to "magic", "Manhwa" to "manhwa", "Martial Art" to "martial-art", "Martial Arts" to "martial-arts", "Mature" to "mature", "MC Rebirth" to "mc-rebirth", "Mecha" to "mecha", "Military" to "military", "Monster girls" to "monster-girls", "Monsters" to "monsters", "Murim" to "murim", "Mystery" to "mystery", "Mythology" to "mythology", "Psychological" to "psychological", "Regression" to "regression", "Reincarnation" to "reincarnation", "Romance" to "romance", "School" to "school", "School Life" to "school-life", "Sci-fi" to "sci-fi", "Seinen" to "seinen", "Shotacon" to "shotacon", "Shoujo" to "shoujo", "Shoujo Ai" to "shoujo-ai", "Shounen" to "shounen", "Shounen Ai" to "shounen-ai", "Slice of Life" to "slice-of-life", "Smut" to "smut", "Sports" to "sports", "Super Power" to "super-power", "Supernatural" to "supernatural", "Superpower" to "superpower", "Supranatural" to "supranatural", "System" to "system", "Thriller" to "thriller", "Tragedy" to "tragedy", "Webtoon" to "webtoon", "Webtoons" to "webtoons", "Yaoi" to "yaoi", "Yuri" to "yuri"),
)
