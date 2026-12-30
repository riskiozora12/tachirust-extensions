package eu.kanade.tachiyomi.extension.en.weebcentraltr

import eu.kanade.tachiyomi.multisrc.genericen.GenericEnSource

/** Weeb Central: English source added 28 Dec 2026 from the Keiyoushi catalog
 * (user order: all English sources). Generic multi-theme engine; own icon.
 * Genre list (38) harvested from the site itself 30 Dec 2026
 * (waveE audit), values are the site's exact genre hrefs (/search/data?included_tag=<Label>). */
class Weebcentral : GenericEnSource("Weeb Central", "https://weebcentral.com",
    genreList = listOf(
        "Action" to "/search/data?included_tag=Action",
        "Adult" to "/search/data?included_tag=Adult",
        "Adventure" to "/search/data?included_tag=Adventure",
        "Comedy" to "/search/data?included_tag=Comedy",
        "Doujinshi" to "/search/data?included_tag=Doujinshi",
        "Drama" to "/search/data?included_tag=Drama",
        "Ecchi" to "/search/data?included_tag=Ecchi",
        "Fantasy" to "/search/data?included_tag=Fantasy",
        "Gender Bender" to "/search/data?included_tag=Gender%20Bender",
        "Harem" to "/search/data?included_tag=Harem",
        "Hentai" to "/search/data?included_tag=Hentai",
        "Historical" to "/search/data?included_tag=Historical",
        "Horror" to "/search/data?included_tag=Horror",
        "Isekai" to "/search/data?included_tag=Isekai",
        "Josei" to "/search/data?included_tag=Josei",
        "Lolicon" to "/search/data?included_tag=Lolicon",
        "Martial Arts" to "/search/data?included_tag=Martial%20Arts",
        "Mature" to "/search/data?included_tag=Mature",
        "Mecha" to "/search/data?included_tag=Mecha",
        "Mystery" to "/search/data?included_tag=Mystery",
        "Psychological" to "/search/data?included_tag=Psychological",
        "Romance" to "/search/data?included_tag=Romance",
        "School Life" to "/search/data?included_tag=School%20Life",
        "Sci-fi" to "/search/data?included_tag=Sci-fi",
        "Seinen" to "/search/data?included_tag=Seinen",
        "Shotacon" to "/search/data?included_tag=Shotacon",
        "Shoujo" to "/search/data?included_tag=Shoujo",
        "Shoujo Ai" to "/search/data?included_tag=Shoujo%20Ai",
        "Shounen" to "/search/data?included_tag=Shounen",
        "Shounen Ai" to "/search/data?included_tag=Shounen%20Ai",
        "Slice of Life" to "/search/data?included_tag=Slice%20of%20Life",
        "Smut" to "/search/data?included_tag=Smut",
        "Sports" to "/search/data?included_tag=Sports",
        "Supernatural" to "/search/data?included_tag=Supernatural",
        "Tragedy" to "/search/data?included_tag=Tragedy",
        "Yaoi" to "/search/data?included_tag=Yaoi",
        "Yuri" to "/search/data?included_tag=Yuri",
        "Other" to "/search/data?included_tag=Other",
    ),
)
