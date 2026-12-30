package eu.kanade.tachiyomi.extension.en.manhwagalaxytr

import eu.kanade.tachiyomi.multisrc.genericen.GenericEnSource

/** ManhwaGalaxy: English source added 28 Dec 2026 from the Keiyoushi catalog
 * (user order: all English sources). Generic multi-theme engine; own icon.
 * Genre list (3) harvested from the site itself 30 Dec 2026
 * (waveB audit),
 * values are the site's exact genre hrefs. */
class Manhwagalaxy : GenericEnSource(
    "ManhwaGalaxy",
    "https://manhwagalaxy.com",
    genreList = listOf(
        "Drama" to "/genre/drama/",
        "Mature" to "/genre/mature/",
        "Romance" to "/genre/romance/",
    ),
)
