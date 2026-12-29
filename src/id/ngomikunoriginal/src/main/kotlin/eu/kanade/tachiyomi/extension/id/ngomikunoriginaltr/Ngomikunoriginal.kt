package eu.kanade.tachiyomi.extension.id.ngomikunoriginaltr

import eu.kanade.tachiyomi.multisrc.mangathemesia.MangaThemesiaSource

/**
 * Ngomik (unoriginal) (id): 02.ngomik.cc is a MangaThemesia
 * (WordPress MangaStream) site, archive /manga/. Dedicated parser
 * since 29 Dec 2026 (user screenshot: no genre filter, Latest stuck
 * on the generic engine). MangaThemesiaSource provides the genre
 * TriState filter (site numeric genre IDs resolved from the site's
 * own filter form), Popular/Latest paging via order=popular/update,
 * search, detail chapters from #chapterlist and ts_reader pages.
 * Live-tested 29 Dec 2026: Latest/Popular 22 cards/page with next
 * page, genre Action/Romance filter, Nano Machine 345 chapters,
 * reader chapter 1 images.
 */
class Ngomikunoriginal : MangaThemesiaSource(
    "Ngomik (unoriginal)",
    "https://02.ngomik.cc",
    "id",
)
