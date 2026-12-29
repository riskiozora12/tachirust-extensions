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
class KomikDewasak : MangaThemesiaSource(
    "Komik Dewasak", "https://komikdewasa.mom", archivePath = "komik",
    genreList = listOf("3D" to "3d", "Action" to "action", "Adult" to "adult", "Adventure" to "adventure", "Aheago" to "aheago", "ahegao" to "ahegao", "Ahego" to "ahego", "anal" to "anal", "Anal intercourse" to "anal-intercourse", "Apron" to "apron", "Aunt" to "aunt", "Bald" to "bald", "Bathroom" to "bathroom", "Bbew" to "bbew", "Bbm" to "bbm", "Bbw" to "bbw", "BDSM" to "bdsm", "Beach" to "beach", "Beauty Mark" to "beauty-mark", "Bebih" to "bebih", "big" to "big", "big aas" to "big-aas", "Big Areolae" to "big-areolae", "Big Ass" to "big-ass", "Big Big Breast" to "big-big-breast", "Big Blowjob" to "big-blowjob", "Big Breast" to "big-breast", "Big Breasts" to "big-breasts", "Big Dick" to "big-dick", "Big nipples" to "big-nipples", "Big Penis" to "big-penis", "big pennis" to "big-pennis", "Bigbreast" to "bigbreast", "bigpenis" to "bigpenis", "Bike Shorts" to "bike-shorts", "Bikini" to "bikini", "Bisexual" to "bisexual", "Biting" to "biting", "Black mail" to "black-mail", "blackmail" to "blackmail", "blacmail" to "blacmail", "blakmail" to "blakmail", "Blindfold" to "blindfold", "Blinfold" to "blinfold", "blow job" to "blow-job", "Blowjob" to "blowjob", "Blowjob Face" to "blowjob-face", "Body Swap" to "body-swap", "Bondage" to "bondage", "Booty" to "booty", "Box Gurih" to "box-gurih", "Breast feeding" to "breast-feeding", "breasts" to "breasts", "Bride" to "bride", "Bss" to "bss", "Bukake" to "bukake", "Bukkake" to "bukkake", "Bun hair" to "bun-hair", "Bunny girl" to "bunny-girl", "Business Suit" to "business-suit", "Busty" to "busty", "Cat girl" to "cat-girl", "Catgirl" to "catgirl", "cheating" to "cheating", "Chinese dress" to "chinese-dress", "Chubby" to "chubby", "Co-workers" to "co-workers", "Collar" to "collar", "Comedy" to "comedy", "Condom" to "condom", "Cosplay" to "cosplay", "Cousin" to "cousin", "Cow girl" to "cow-girl", "Cowgirl" to "cowgirl", "Creampie" to "creampie", "Cunnilingus" to "cunnilingus", "Curly hair" to "curly-hair", "Dark Skin" to "dark-skin", "darkin" to "darkin", "Darkskin" to "darkskin", "darkskj" to "darkskj", "daughter" to "daughter", "Deepthroat" to "deepthroat", "Defloration" to "defloration", "Demon" to "demon", "Demon Girl" to "demon-girl", "dilf" to "dilf", "Dog girl" to "dog-girl", "Double Penetration" to "double-penetration", "doujin" to "doujin", "Drama" to "drama", "Drugs" to "drugs", "Ecchi" to "ecchi", "Fantasy" to "fantasy", "femdom" to "femdom", "Full Color" to "full-color", "Full Colour" to "full-colour", "Handjob" to "handjob", "Harem" to "harem", "Hentai" to "hentai", "Inseki" to "inseki", "Lingerie" to "lingerie", "Manhua" to "manhua", "Manhwa" to "manhwa", "mantap" to "mantap", "Masturbation" to "masturbation", "Mature" to "mature", "MILF" to "milf", "mother" to "mother", "Multi-work Series" to "multi-work-series", "nakadashi" to "nakadashi", "netorare" to "netorare", "rape" to "rape", "Romance" to "romance", "school girl" to "school-girl", "School Life" to "school-life", "School Uniform" to "school-uniform", "Seinen" to "seinen", "small beast" to "small-beast", "sole female" to "sole-female", "Sole Male" to "sole-male", "Tragedy" to "tragedy", "Webtoon" to "webtoon"),
) {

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
