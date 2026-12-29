package eu.kanade.tachiyomi.multisrc.mangathemesia

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList

/**
 * Filters for MangaThemesia (WordPress "MangaStream" theme) sites.
 *
 * Proven live on komikstation.org (27 Dec 2026): the browse form at
 * /manga/ submits GET genre[] / status / type / order. Genre checkbox
 * values are site-specific (numeric term IDs on komikstation, slugs on
 * some other sites), so [GenreFilter.slug] is only a fallback: the source
 * resolves the real value from the site's own filter form at runtime
 * (label -> value) and falls back to the slug when the form is missing.
 *
 * The theme has no server-side genre exclusion. TriState EXCLUDE is
 * therefore applied client-side only when a list item exposes its genres
 * (some theme variants render genre links inside .bsx); items without
 * visible genres are kept. INCLUDE is fully server-side.
 */
internal class GenreFilter(name: String, val slug: String) : Filter.TriState(name)

internal class GenreGroup(genres: List<Pair<String, String>>) :
    Filter.Group<GenreFilter>(
        "Genre",
        genres.map { (name, slug) -> GenreFilter(name, slug) },
    )

internal class StatusFilter : Filter.Select<String>(
    "Status",
    arrayOf("Semua", "Ongoing", "Completed", "Hiatus", "Cancelled", "Dropped"),
) {
    val value: String get() = arrayOf("", "ongoing", "completed", "hiatus", "cancelled", "dropped")[state]
}

internal class TypeFilter : Filter.Select<String>(
    "Tipe",
    arrayOf("Semua", "Manga", "Manhwa", "Manhua", "Comic", "Novel"),
) {
    val value: String get() = arrayOf("", "manga", "manhwa", "manhua", "comic", "novel")[state]
}

internal class OrderFilter : Filter.Select<String>(
    "Urutan",
    arrayOf("Default", "Populer", "Rilisan Terbaru", "Seri Baru", "A-Z", "Z-A"),
    1, // Populer
) {
    val value: String
        get() = arrayOf("", "popular", "update", "latest", "title", "titlereverse")[state]
}

/** Common genre list across Indonesian MangaThemesia sites (name to slug). */
internal val GENRES: List<Pair<String, String>> = listOf(
    "Action" to "action",
    "Adult" to "adult",
    "Adventure" to "adventure",
    "Comedy" to "comedy",
    "Demons" to "demons",
    "Doujinshi" to "doujinshi",
    "Drama" to "drama",
    "Ecchi" to "ecchi",
    "Fantasy" to "fantasy",
    "Gender Bender" to "gender-bender",
    "Gore" to "gore",
    "Harem" to "harem",
    "Historical" to "historical",
    "Horror" to "horror",
    "Isekai" to "isekai",
    "Josei" to "josei",
    "Magic" to "magic",
    "Martial Arts" to "martial-arts",
    "Mature" to "mature",
    "Mecha" to "mecha",
    "Military" to "military",
    "Murim" to "murim",
    "Mystery" to "mystery",
    "Oneshot" to "oneshot",
    "Psychological" to "psychological",
    "Regression" to "regression",
    "Reincarnation" to "reincarnation",
    "Romance" to "romance",
    "School Life" to "school-life",
    "Sci-fi" to "sci-fi",
    "Seinen" to "seinen",
    "Shoujo" to "shoujo",
    "Shoujo Ai" to "shoujo-ai",
    "Shounen" to "shounen",
    "Shounen Ai" to "shounen-ai",
    "Slice of Life" to "slice-of-life",
    "Smut" to "smut",
    "Sports" to "sports",
    "Supernatural" to "supernatural",
    "Thriller" to "thriller",
    "Tragedy" to "tragedy",
    "Villainess" to "villainess",
    "Webtoon" to "webtoon",
    "Wuxia" to "wuxia",
    "Yaoi" to "yaoi",
    "Yuri" to "yuri",
    "Academy" to "academy",
    "Apocalypse" to "apocalypse",
    "Cultivation" to "cultivation",
    "Dungeon" to "dungeon",
    "Full Color" to "full-color",
    "Hentai" to "hentai",
    "Martial Art" to "martial-art",
    "Netorare" to "netorare",
    "NTR" to "ntr",
    "Office Worker" to "office-worker",
    "Returner" to "returner",
    "School" to "school",
    "System" to "system",
    "Tower" to "tower",
)

internal fun mangaThemesiaFilters(
    genres: List<Pair<String, String>> = GENRES,
): FilterList = FilterList(
    OrderFilter(),
    StatusFilter(),
    TypeFilter(),
    Filter.Separator(),
    GenreGroup(genres),
)
