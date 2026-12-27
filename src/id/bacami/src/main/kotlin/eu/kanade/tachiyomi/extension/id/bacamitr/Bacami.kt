package eu.kanade.tachiyomi.extension.id.bacamitr

import eu.kanade.tachiyomi.multisrc.mangathemesia.MangaThemesiaSource

/**
 * Bacami (v1.bacami.site): connection closed from the test VM on 27 Dec 2026,
 * but the site is live (search index crawled same day: detail /komik/{slug}/
 * with Released/Type/Author/Serialization fields and "Title – Chapter N"
 * chapter list = MangaThemesia layout, archive /komik/). Installed per user
 * order; untested from VM, verify on phone. Icon: site favicon (256px via
 * Google favicon service for the domain).
 */
class Bacami : MangaThemesiaSource("Bacami", "https://v1.bacami.site", archivePath = "komik")
