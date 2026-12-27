package eu.kanade.tachiyomi.extension.id.klikmangatr

import eu.kanade.tachiyomi.multisrc.mangathemesia.MangaThemesiaSource

/**
 * KlikManga (https://v1.klikmanga.net): klikmanga.org redirects to v1.klikmanga.net (baseUrl = target) which currently serves a WordPress maintenance page (200, 'Something Big Will Happening Here'); search-index crawls (7-12 days old) show classic MangaThemesia detail /manga/<slug>/ with Sinopsis/Daftar Chapter, so MangaThemesiaSource archive=manga. UNTESTED live while maintenance is on, user tests on phone.
 * versionId = 2 via MangaThemesiaSource. Own extension + site logo icon.
 */
class KlikManga : MangaThemesiaSource("KlikManga", "https://v1.klikmanga.net")
