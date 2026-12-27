package eu.kanade.tachiyomi.extension.id.narasininjatr

import eu.kanade.tachiyomi.multisrc.mangathemesia.MangaThemesiaSource

/**
 * NarasiNinja: Indonesian MIXED MangaThemesia source, archive at /komik.
 * Live-tested 27 Dec 2026: /komik?order=popular 200 (.bsx cards), detail
 * /komik/the-dignity-of-a-chaebol (#chapterlist li, chapternum), reader
 * chapter-1 (#readerarea img.ts-main-image, yuucdn.com). Icon: site
 * icon-192.png. Search form is /search on the site; the shared parser's
 * WordPress search is kept (untested from the build VM).
 */
class NarasiNinja : MangaThemesiaSource("NarasiNinja", "https://narasininja.net", archivePath = "komik")
