package eu.kanade.tachiyomi.extension.en.ninkocomicstr

import eu.kanade.tachiyomi.multisrc.genericen.GenericEnSource

/** Ninko Comics: English source added 28 Dec 2026 from the Keiyoushi catalog
 * (user order: all English sources). Generic multi-theme engine; own icon.
 * Genre list (22) harvested from the site itself 30 Dec 2026
 * (waveE audit), values are the site's exact genre hrefs (/comics/?genre=<value>). */
class Ninkocomics : GenericEnSource("Ninko Comics", "https://ninkocomics.com",
    genreList = listOf(
        "Action" to "/comics/?genre=action",
        "Adventure" to "/comics/?genre=adventure",
        "Comedy" to "/comics/?genre=comedy",
        "Crime" to "/comics/?genre=crime",
        "Drama" to "/comics/?genre=drama",
        "Fantasy" to "/comics/?genre=fantasy",
        "Harem" to "/comics/?genre=harem",
        "Historical" to "/comics/?genre=historical",
        "Horror" to "/comics/?genre=horror",
        "Isekai" to "/comics/?genre=isekai",
        "Martial Arts" to "/comics/?genre=martial-arts",
        "Mature" to "/comics/?genre=mature",
        "Murim" to "/comics/?genre=murim",
        "Mystery" to "/comics/?genre=mystery",
        "Psychological" to "/comics/?genre=psychological",
        "Sci-Fi" to "/comics/?genre=sci-fi",
        "Slice of Life" to "/comics/?genre=slice-of-life",
        "Sports" to "/comics/?genre=sports",
        "Superhero" to "/comics/?genre=superhero",
        "Superpower" to "/comics/?genre=superpower",
        "Tragedy" to "/comics/?genre=tragedy",
        "Wuxia" to "/comics/?genre=wuxia",
    ),
)
