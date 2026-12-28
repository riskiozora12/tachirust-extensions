package eu.kanade.tachiyomi.extension.en.boratscanstr

import eu.kanade.tachiyomi.multisrc.genericen.GenericEnSource

/** Borat Scans: English source added 28 Dec 2026 from the Keiyoushi catalog
 * (user order: all English sources). Upstream is plain Madara
 * (theme=madara, chapterMode=MangaAjax), so madaraOnly: no probing
 * burst against its Cloudflare front (user screenshot 28 Dec 2026:
 * Terbaru empty, Cloudflare error on /series/ probe even after
 * solving the challenge in WebView). Own icon. */
class Boratscans : GenericEnSource(
    "Borat Scans",
    "https://boratscans.com",
    madaraOnly = true,
)
