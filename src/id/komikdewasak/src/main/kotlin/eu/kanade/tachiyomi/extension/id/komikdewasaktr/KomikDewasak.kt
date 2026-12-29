package eu.kanade.tachiyomi.extension.id.komikdewasaktr

import eu.kanade.tachiyomi.multisrc.mangathemesia.MangaThemesiaSource
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import java.util.Locale

/**
 * Komik Dewasak: Indonesian source, archive is /komik/ (not /manga/, which
 * redirects to one series; fixed 29 Dec 2026, Popular stuck at 5). Own
 * extension + site logo icon.
 *
 * Reader ad filter (user screenshot 29 Dec 2026 16:22 WITA: slot banners
 * inside the reader pages): komikdewasa.mom wraps #readerarea in sponsor
 * blocks (.kln links to go.linksaya.com / Biolink_KT.png, animated .gif
 * banners) inside the article body, so the shared MangaThemesia generic
 * reader scan returns pages + ads and wins the largest-list pick in
 * getPageList. Real chapter pages on this site always live under
 * /uploads/manga-images/<slug>/chapter-<n>/<page>.jpg (verified live 29 Dec
 * 2026 on three chapters: Dingin ch.01 = 16 pages, Aku Menginginkanmu
 * ch.07 = 18, Ayah Tunggal ch.30 = 31, ads on go.linksaya.com /
 * img7.linksaya.com storage / i*.wp.com thumbnails). When that set is
 * present it is the chapter; otherwise fall back to dropping the known
 * sponsor patterns only, never to an empty list.
 */
class KomikDewasak : MangaThemesiaSource("Komik Dewasak", "https://komikdewasa.mom", archivePath = "komik") {

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val pages = super.getPageList(chapter)
        val realPages = pages.filter { page ->
            val url = page.imageUrl.orEmpty().lowercase(Locale.ROOT)
            "/uploads/manga-images/" in url && "thumbnail" !in url
        }
        val filtered = if (realPages.size >= 3) {
            realPages
        } else {
            pages.filterNot { page -> isSponsorImage(page.imageUrl.orEmpty()) }
        }.ifEmpty { pages }
        return filtered.mapIndexed { index, page -> Page(index, page.url, page.imageUrl) }
    }

    private fun isSponsorImage(imageUrl: String): Boolean {
        val url = imageUrl.lowercase(Locale.ROOT)
        return "go.linksaya.com" in url ||
            "biolink" in url ||
            "sponsor" in url ||
            "histats.com" in url ||
            "/wp-content/themes/" in url ||
            url.substringBefore('?').endsWith(".gif")
    }
}
