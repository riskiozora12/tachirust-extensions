package eu.kanade.tachiyomi.extension.en.omoitr

import eu.kanade.tachiyomi.multisrc.genericen.GenericEnSource

/** Omoi: English source added 28 Dec 2026 from the Keiyoushi catalog
 * (user order: all English sources). Generic multi-theme engine; own icon.
 * Genre list (28) harvested from the site itself 30 Dec 2026
 * (waveE audit), values are the site's exact genre hrefs (/discover?tags[]=<value>). */
class Omoi : GenericEnSource("Omoi", "https://www.omoi.com",
    genreList = listOf(
        "Action" to "/discover?tags[]=action",
        "Adventure" to "/discover?tags[]=adventure",
        "Comedy" to "/discover?tags[]=comedy",
        "Drama" to "/discover?tags[]=drama",
        "Romance" to "/discover?tags[]=romance",
        "Fantasy" to "/discover?tags[]=fantasy",
        "Sci-Fi" to "/discover?tags[]=scifi",
        "Sports" to "/discover?tags[]=sports",
        "Horror" to "/discover?tags[]=horror",
        "Mystery" to "/discover?tags[]=mystery",
        "Boys Love" to "/discover?tags[]=boys-love",
        "Girls Love/Yuri" to "/discover?tags[]=girls-love",
        "Tragedy" to "/discover?tags[]=tragedy",
        "Ecchi" to "/discover?tags[]=ecchi",
        "Slice of Life" to "/discover?tags[]=slice-of-life",
        "Harem" to "/discover?tags[]=harem",
        "Psychological" to "/discover?tags[]=psychological",
        "Supernatural" to "/discover?tags[]=supernatural",
        "School Life" to "/discover?tags[]=school-life",
        "Martial Arts" to "/discover?tags[]=martial-arts",
        "Historical" to "/discover?tags[]=historical",
        "Mecha" to "/discover?tags[]=mecha",
        "Indie" to "/discover?tags[]=indie",
        "Shonen" to "/discover?tags[]=shounen",
        "Shojo" to "/discover?tags[]=shoujo",
        "Seinen" to "/discover?tags[]=seinen",
        "Josei" to "/discover?tags[]=josei",
        "Mature" to "/discover?tags[]=mature",
    ),
)
