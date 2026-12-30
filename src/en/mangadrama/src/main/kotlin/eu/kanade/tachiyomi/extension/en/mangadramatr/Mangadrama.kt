package eu.kanade.tachiyomi.extension.en.mangadramatr

import eu.kanade.tachiyomi.multisrc.genericen.GenericEnSource

/** Manga Drama: English source added 28 Dec 2026 from the Keiyoushi catalog
 * (user order: all English sources). Generic multi-theme engine; own icon. */
class Mangadrama : GenericEnSource("Manga Drama", "https://mangadrama.com", genreRoute = "/genre/{v}/", genreList = listOf("Action" to "/genre/action/", "Action" to "form:action", "Adventure" to "/genre/adventure/", "Adventure" to "form:adventure", "Comedy" to "/genre/comedy/", "Comedy" to "form:comedy", "Drama" to "/genre/drama/", "Drama" to "form:drama", "Fantasy" to "/genre/fantasy/", "Fantasy" to "form:fantasy", "Manhwa" to "/genre/manhwa/", "Manhwa" to "form:manhwa", "Romance" to "/genre/romance/", "Romance" to "form:romance", "School Life" to "/genre/school-life/", "School Life" to "form:school-life", "Shounen" to "/genre/shounen/", "Shounen" to "form:shounen", "Sports" to "/genre/sports/", "Sports" to "form:sports"))
