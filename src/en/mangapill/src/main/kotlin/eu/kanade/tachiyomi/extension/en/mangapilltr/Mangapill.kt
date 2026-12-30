package eu.kanade.tachiyomi.extension.en.mangapilltr

import eu.kanade.tachiyomi.multisrc.genericen.GenericEnSource

/** MangaPill: English source added 28 Dec 2026 from the Keiyoushi catalog
 * (user order: all English sources). Generic multi-theme engine; own icon. */
class Mangapill : GenericEnSource("MangaPill", "https://mangapill.com", genreList = listOf("Action" to "/search?genre=Action", "Adventure" to "/search?genre=Adventure", "Demons" to "/search?genre=Demons", "Drama" to "/search?genre=Drama", "Fantasy" to "/search?genre=Fantasy", "Horror" to "/search?genre=Horror", "Military" to "/search?genre=Military", "Psychological" to "/search?genre=Psychological", "Supernatural" to "/search?genre=Supernatural", "Thriller" to "/search?genre=Thriller"))
