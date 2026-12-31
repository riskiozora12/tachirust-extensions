package eu.kanade.tachiyomi.extension.id.apkomiktr

import eu.kanade.tachiyomi.multisrc.mangathemesia.MangaThemesiaSource
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import java.io.IOException

/**
 * APKOMIK: Indonesian source via https://01.apkomik.com (landing
 * https://apkomik.com). Own extension + site logo icon.
 *
 * Genre list = the site's own /manga/ filter form verbatim
 * (64 checkboxes, numeric term IDs resolved at runtime from the
 * form by the lib; verified live via proxy 31 Dec 2026:
 * Vampire 10, Vampire+Action 7 AND, Vampire+4-Koma 0).
 * The generic lib list had 5 ghost genres absent from the site
 * (Murim/Villainess/Webtoon/Wuxia/Yaoi, silently unfiltered)
 * and missed 23 real ones. Status/Type/Order stay the lib
 * Selects matching the web form.
 *
 * Exclude is dead on this site (listing cards carry no genre
 * links, 0/30), so an exclude selection errors visibly instead
 * of silently doing nothing; include is fully server-side.
 */
class Apkomik : MangaThemesiaSource(
    "APKOMIK",
    "https://01.apkomik.com",
    genreList = listOf(
            "4-Koma" to "4-koma",
            "Action" to "action",
            "Adult" to "adult",
            "Adventure" to "adventure",
            "apocalypse" to "apocalypse",
            "Comedy" to "comedy",
            "Cooking" to "cooking",
            "Crime" to "crime",
            "Crossdressing" to "crossdressing",
            "Demons" to "demons",
            "Doujinshi" to "doujinshi",
            "Drama" to "drama",
            "dungeons" to "dungeons",
            "Ecchi" to "ecchi",
            "Fantasy" to "fantasy",
            "Game" to "game",
            "Gender bender" to "gender-bender",
            "Gore" to "gore",
            "Harem" to "harem",
            "Historical" to "historical",
            "Horror" to "horror",
            "Isekai" to "isekai",
            "Josei" to "josei",
            "Lolicon" to "lolicon",
            "Magic" to "magic",
            "Martial Arts" to "martial-arts",
            "Mature" to "mature",
            "Mecha" to "mecha",
            "Medical" to "medical",
            "Military" to "military",
            "monsters" to "monsters",
            "Music" to "music",
            "Mystery" to "mystery",
            "One-Shot" to "one-shot",
            "Parody" to "parody",
            "Police" to "police",
            "Post apocalyptic" to "post-apocalyptic",
            "Psychological" to "psychological",
            "Regression" to "regression",
            "Reincarnation" to "reincarnation",
            "Romance" to "romance",
            "School" to "school",
            "School Life" to "school-life",
            "Sci-Fi" to "sci-fi",
            "Seinen" to "seinen",
            "sepernatural" to "sepernatural",
            "sh" to "sh",
            "Shotacon" to "shotacon",
            "Shoujo" to "shoujo",
            "Shoujo Ai" to "shoujo-ai",
            "Shounen" to "shounen",
            "Shounen Ai" to "shounen-ai",
            "Si-fi" to "si-fi",
            "Slice of Life" to "slice-of-life",
            "Smut" to "smut",
            "Sports" to "sports",
            "Super Power" to "super-power",
            "Supernatural" to "supernatural",
            "Superpowers" to "superpowers",
            "Thriller" to "thriller",
            "Tragedy" to "tragedy",
            "Vampire" to "vampire",
            "Yuri" to "yuri",
            "Zombies" to "zombies",
    ),
) {
    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val hasExclude = filters.any { filter ->
            filter is Filter.Group<*> && filter.state.any { item ->
                item is Filter.TriState &&
                    item.state == Filter.TriState.STATE_EXCLUDE
            }
        }
        if (hasExclude) {
            throw IOException(
                "Exclude genre tidak didukung APKOMIK (kartu situs " +
                    "tanpa genre) — pakai include saja / genre " +
                    "exclude is not supported on APKOMIK",
            )
        }
        return super.getSearchManga(page, query, filters)
    }
}
