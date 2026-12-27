package eu.kanade.tachiyomi.extension.id.cosmicscanstr

import eu.kanade.tachiyomi.multisrc.mangathemesia.MangaThemesiaSource

/**
 * CosmicScans (04.cosmicscans.to): Turnstile browser check (403) from the
 * test VM on 27 Dec 2026. Keiyoushi's CosmicScans.id was a MangaThemesia
 * source and the layout is reported unchanged across domain moves, so this
 * uses MangaThemesiaSource with the default /manga/ archive. Untested from
 * VM; verify on phone (open the site in WebView first if challenged).
 * Icon: could not be retrieved (challenge blocks favicon, favicon services
 * have no copy) — no icon files shipped rather than a duplicate/generic one.
 */
class CosmicScans : MangaThemesiaSource("CosmicScans", "https://04.cosmicscans.to")
