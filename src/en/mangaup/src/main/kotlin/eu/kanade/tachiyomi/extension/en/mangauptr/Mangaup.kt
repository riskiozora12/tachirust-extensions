package eu.kanade.tachiyomi.extension.en.mangauptr

import eu.kanade.tachiyomi.multisrc.genericen.GenericEnSource

/** Manga UP!: English source added 28 Dec 2026 from the Keiyoushi catalog
 * (user order: all English sources). Generic multi-theme engine; own icon. */
class Mangaup : GenericEnSource("Manga UP!", "https://global.manga-up.com", genreRoute = "/genre/{v}", genreValues = mapOf("action" to "13?tag=Action", "adventure" to "14?tag=Adventure", "comedy" to "15?tag=Comedy", "school-life" to "16?tag=SchoolLife", "historical" to "19?tag=Historical", "game" to "20?tag=Game"), genreList = listOf("Action" to "/genre/13?tag=Action", "Adventure" to "/genre/14?tag=Adventure", "Comedy" to "/genre/15?tag=Comedy", "Completed" to "/genre/256?tag=Completed", "Dark Fantasy" to "/genre/17?tag=DarkFantasy", "Game" to "/genre/20?tag=Game", "Historical" to "/genre/19?tag=Historical", "LGBTQ+" to "/genre/253?tag=LGBTQ+", "School Life" to "/genre/16?tag=SchoolLife", "Suspense" to "/genre/18?tag=Suspense", "View more" to "/genre/21?tag=Media%20Tie-Ins"))
