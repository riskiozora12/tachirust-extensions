package eu.kanade.tachiyomi.extension.en.mangatowntr

import eu.kanade.tachiyomi.multisrc.genericen.GenericEnSource

/** Mangatown: English source added 28 Dec 2026 from the Keiyoushi catalog
 * (user order: all English sources). Generic multi-theme engine; own icon.
 * Genre list (34) harvested from the site itself 30 Dec 2026
 * (waveB audit),
 * values are the site's exact genre hrefs. */
class Mangatown : GenericEnSource(
    "Mangatown",
    "https://www.mangatown.com",
    genreList = listOf(
        "Action" to "/directory/0-action-0-0-0-0/",
        "Adventure" to "/directory/0-adventure-0-0-0-0/",
        "Drama" to "/directory/0-drama-0-0-0-0/",
        "Ecchi" to "/directory/0-ecchi-0-0-0-0/",
        "Comedy" to "/directory/0-comedy-0-0-0-0/",
        "Fantasy" to "/directory/0-fantasy-0-0-0-0/",
        "Harem" to "/directory/0-harem-0-0-0-0/",
        "4 Koma" to "/directory/0-4_koma-0-0-0-0/",
        "Cooking" to "/directory/0-cooking-0-0-0-0/",
        "Doujinshi" to "/directory/0-doujinshi-0-0-0-0/",
        "Gender Bender" to "/directory/0-gender_bender-0-0-0-0/",
        "Historical" to "/directory/0-historical-0-0-0-0/",
        "Horror" to "/directory/0-horror-0-0-0-0/",
        "Martial Arts" to "/directory/0-martial_arts-0-0-0-0/",
        "Mature" to "/directory/0-mature-0-0-0-0/",
        "Mecha" to "/directory/0-mecha-0-0-0-0/",
        "Music" to "/directory/0-music-0-0-0-0/",
        "Mystery" to "/directory/0-mystery-0-0-0-0/",
        "One Shot" to "/directory/0-one_shot-0-0-0-0/",
        "Psychological" to "/directory/0-psychological-0-0-0-0/",
        "Reverse Harem" to "/directory/0-reverse_harem-0-0-0-0/",
        "Romance" to "/directory/0-romance-0-0-0-0/",
        "School Life" to "/directory/0-school_life-0-0-0-0/",
        "Sci Fi" to "/directory/0-sci_fi-0-0-0-0/",
        "Shotacon" to "/directory/0-shotacon-0-0-0-0/",
        "Slice Of Life" to "/directory/0-slice_of_life-0-0-0-0/",
        "Smut" to "/directory/0-smut-0-0-0-0/",
        "Sports" to "/directory/0-sports-0-0-0-0/",
        "Supernatural" to "/directory/0-supernatural-0-0-0-0/",
        "Suspense" to "/directory/0-suspense-0-0-0-0/",
        "Tragedy" to "/directory/0-tragedy-0-0-0-0/",
        "Vampire" to "/directory/0-vampire-0-0-0-0/",
        "Webtoons" to "/directory/0-webtoons-0-0-0-0/",
        "Youkai" to "/directory/0-youkai-0-0-0-0/",
    ),
)
