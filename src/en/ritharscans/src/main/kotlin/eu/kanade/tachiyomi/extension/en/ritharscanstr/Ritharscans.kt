package eu.kanade.tachiyomi.extension.en.ritharscanstr

import eu.kanade.tachiyomi.multisrc.genericen.GenericEnSource

/** RitharScans: English source added 28 Dec 2026 from the Keiyoushi catalog
 * (user order: all English sources). Generic multi-theme engine; own icon.
 * Genre list (22) harvested from the site itself 30 Dec 2026
 * (waveE audit), values are the site's exact genre hrefs (/search?genre=<id>). */
class Ritharscans : GenericEnSource("RitharScans", "https://ritharscans.com",
    genreList = listOf(
        "Action" to "/search?genre=1",
        "Seinen" to "/search?genre=3",
        "Fantasy" to "/search?genre=4",
        "Comedy" to "/search?genre=5",
        "Romance" to "/search?genre=7",
        "Shounen" to "/search?genre=8",
        "Reincarnation" to "/search?genre=15",
        "Supernatural" to "/search?genre=20",
        "Adventure" to "/search?genre=2",
        "Drama" to "/search?genre=6",
        "Isekai" to "/search?genre=9",
        "Slice Of Life" to "/search?genre=10",
        "Harem" to "/search?genre=11",
        "School Life" to "/search?genre=12",
        "Mystery" to "/search?genre=13",
        "Magic" to "/search?genre=14",
        "Sci-Fi" to "/search?genre=16",
        "Anti-Hero" to "/search?genre=17",
        "Survival" to "/search?genre=18",
        "Dark Fantasy" to "/search?genre=19",
        "Demons" to "/search?genre=21",
        "Historical" to "/search?genre=22",
    ),
)
