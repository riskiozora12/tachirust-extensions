package eu.kanade.tachiyomi.extension.en.reimangatr

import eu.kanade.tachiyomi.multisrc.genericen.GenericEnSource

/** ReiManga: English source added 28 Dec 2026 from the Keiyoushi catalog
 * (user order: all English sources). Generic multi-theme engine; own icon. */
class Reimanga : GenericEnSource("ReiManga", "https://reimanga.net", genreRoute = "/advanced-search?genre={v}", genreValues = mapOf("sci-fi" to "scifi"))
