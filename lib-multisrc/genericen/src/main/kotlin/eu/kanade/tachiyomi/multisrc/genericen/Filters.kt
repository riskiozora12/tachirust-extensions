package eu.kanade.tachiyomi.multisrc.genericen

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList

/**
 * Filters for the generic English engine (30 Dec 2026 owner order:
 * filter lengkap, genre lengkap).
 *
 * Sort + Genre + Status + Type, consumed in filteredBrowse() when the
 * search query is blank. Genre values are the standard WordPress
 * manga genre slugs (Madara /manga-genre/<slug>/, MangaThemesia
 * genre[]=<slug>); a genre the site does not have produces a visible
 * error instead of silently returning the unfiltered list.
 * A non-blank query always goes through the site's own search.
 */
internal class SortFilter : Filter.Select<String>(
    "Sort",
    arrayOf("Popular", "Latest", "A-Z"),
    0,
) {
    val value: String get() = arrayOf("popular", "latest", "az")[state]
}

internal class GenreFilter : Filter.Select<String>(
    "Genre",
    GENRES.map { it.first }.toTypedArray(),
    0,
) {
    val value: String? get() = GENRES[state].second
}

internal class StatusFilter : Filter.Select<String>(
    "Status",
    arrayOf("Any", "Ongoing", "Completed", "Hiatus"),
    0,
) {
    val value: String? get() = arrayOf(null, "ongoing", "completed", "hiatus")[state]
}

internal class TypeFilter : Filter.Select<String>(
    "Type",
    arrayOf("Any", "Manga", "Manhwa", "Manhua", "Comic", "Novel"),
    0,
) {
    val value: String? get() =
        arrayOf(null, "manga", "manhwa", "manhua", "comic", "novel")[state]
}

private val GENRES: List<Pair<String, String?>> = listOf(
    "Any" to null,
    "Action" to "action", "Adult" to "adult", "Adventure" to "adventure",
    "Ahegao" to "ahegao", "Anal" to "anal", "Anime" to "anime",
    "Bara" to "bara", "Bdsm" to "bdsm", "Big Breasts" to "big-breasts",
    "Blowjob" to "blowjob", "Bondage" to "bondage", "Boobjob" to "boobjob",
    "Cheating" to "cheating", "Comedy" to "comedy", "Cooking" to "cooking",
    "Cosplay" to "cosplay", "Creampie" to "creampie", "Crime" to "crime",
    "Cunnilingus" to "cunnilingus", "Demons" to "demons",
    "Doujinshi" to "doujinshi", "Drama" to "drama", "Ecchi" to "ecchi",
    "Fantasy" to "fantasy", "Female Protagonist" to "female-protagonist",
    "Femdom" to "femdom", "Full Color" to "full-color",
    "Furry" to "furry", "Futanari" to "futanari", "Game" to "game",
    "Gender Bender" to "gender-bender", "Ghosts" to "ghosts",
    "Group" to "group", "Gyaru" to "gyaru", "Harem" to "harem",
    "Hentai" to "hentai", "Historical" to "historical",
    "Horror" to "horror", "Incest" to "incest", "Isekai" to "isekai",
    "Josei" to "josei", "Loli" to "loli", "Long Strip" to "long-strip",
    "Magic" to "magic", "Maid" to "maid", "Male Protagonist" to "male-protagonist",
    "Manga" to "manga", "Manhua" to "manhua", "Manhwa" to "manhwa",
    "Martial Arts" to "martial-arts", "Masturbation" to "masturbation",
    "Mature" to "mature", "Mecha" to "mecha", "Medical" to "medical",
    "Milf" to "milf", "Monster Girls" to "monster-girls",
    "Monsters" to "monsters", "Mother" to "mother", "Music" to "music",
    "Mystery" to "mystery", "Netorare" to "netorare", "Ntr" to "ntr",
    "Office" to "office", "One Shot" to "one-shot", "Oral" to "oral",
    "Pantsu" to "pantsu", "Parody" to "parody", "Police" to "police",
    "Pornographic" to "pornographic", "Pregnant" to "pregnant",
    "Psychological" to "psychological", "Rape" to "rape",
    "Reincarnation" to "reincarnation", "Romance" to "romance",
    "School Life" to "school-life", "Sci-Fi" to "sci-fi",
    "Seinen" to "seinen", "Sex Toys" to "sex-toys", "Shota" to "shota",
    "Shoujo" to "shoujo", "Shoujo Ai" to "shoujo-ai",
    "Shounen" to "shounen", "Shounen Ai" to "shounen-ai",
    "Sister" to "sister", "Slice Of Life" to "slice-of-life",
    "Smut" to "smut", "Softcore" to "softcore", "Sports" to "sports",
    "Super Power" to "super-power", "Supernatural" to "supernatural",
    "Teacher" to "teacher", "Threesome" to "threesome",
    "Thriller" to "thriller", "Tragedy" to "tragedy",
    "Uncensored" to "uncensored", "Vampires" to "vampires",
    "Vanilla" to "vanilla", "Video Games" to "video-games",
    "Virgin" to "virgin", "Webtoon" to "webtoon", "Wuxia" to "wuxia",
    "Xianxia" to "xianxia", "Xuanhuan" to "xuanhuan", "Yaoi" to "yaoi",
    "Yuri" to "yuri", "Zombies" to "zombies",
)

internal fun genericEnFilters(): FilterList = FilterList(
    SortFilter(),
    GenreFilter(),
    StatusFilter(),
    TypeFilter(),
)
