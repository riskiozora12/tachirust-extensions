package eu.kanade.tachiyomi.extension.en.mangamachinatr

import eu.kanade.tachiyomi.multisrc.genericen.GenericEnSource

/** MangaMachina: English source added 28 Dec 2026 from the Keiyoushi catalog
 * (user order: all English sources). Generic multi-theme engine; own icon. */
class Mangamachina : GenericEnSource("MangaMachina", "https://mangamachina.com", genreList = listOf("Action" to "/manga?genre=Action", "Adventure" to "/manga?genre=Adventure", "Drama" to "/manga?genre=Drama", "Fantasy" to "/manga?genre=Fantasy", "Mature" to "/manga?genre=Mature", "Shounen" to "/manga?genre=Shounen"))
