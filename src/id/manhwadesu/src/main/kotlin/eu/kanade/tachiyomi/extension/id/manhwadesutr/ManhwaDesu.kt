package eu.kanade.tachiyomi.extension.id.manhwadesutr

import eu.kanade.tachiyomi.multisrc.mangathemesia.MangaThemesiaSource

/** ManhwaDesu: Indonesian NSFW MangaThemesia variant (md-card/md-series selectors in the shared parser), archive at /komik/. Unreachable/Cloudflare from the build VM 27 Dec 2026 (web exists; user tests on phone). Own extension + site logo icon. */
class ManhwaDesu : MangaThemesiaSource("ManhwaDesu", "https://manhwadesu.email", archivePath = "komik")
