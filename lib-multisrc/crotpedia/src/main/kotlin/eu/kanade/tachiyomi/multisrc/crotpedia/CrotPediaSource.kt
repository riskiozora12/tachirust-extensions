package eu.kanade.tachiyomi.multisrc.crotpedia

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.zmanga.ZMangaSource
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * CrotPedia (crotpedia.net), ZManga theme like upstream Keiyoushi
 * CrotPedia (Apache-2.0), plus members-only chapter handling.
 *
 * Proven live 29 Dec 2026 via impit_tls + phone proxy: listing
 * /advanced-search/?order=latest|popular 16 cards, search title=bride
 * 1 card, detail /baca/series/<slug>/ chapters .flexch-infoz a, open
 * reader .reader-area img (Bride Maid ch.5 = 37 pages,
 * reader.eromanga.cfd). But some chapters are members-only: anonymous
 * GET /baca/<slug>-chapter-<n>-bahasa-indonesia/ answers 302 to
 * /login/ (Sexy Say Aaah ch.1, Bride Maid ch.6; ch.5 and ch.7 open),
 * deterministically per post, with no lock marker on the detail page.
 * The shared ZManga reader followed the redirect, parsed the login
 * page and reported "tidak ada gambar halaman" (user screenshot
 * 29 Dec 2026 06:52 WITA). Detect the login landing and say so
 * honestly: log in once in WebView (cookies are shared with the
 * extension client), then retry. No login automation.
 *
 * Audit putaran 3 HIGH-5 (29 Dec 2026): the login landing is
 * detected BEFORE any image is accepted -- a /login final URL
 * errors immediately, and a login form/title errors before the
 * broad fallback selectors, so banner images on the login page
 * are never served as chapter pages. The .reader-area check
 * stays first among image sources because an open reader page
 * itself contains a .login-register widget (verified live
 * 29 Dec 2026); a form check before it would break open
 * chapters.
 */
abstract class CrotPediaSource : ZMangaSource("CrotPedia", "https://crotpedia.net") {
    // Own genre list from crotpedia.net/advanced-search/ form
    // (149 genre[] values verified live 29 Dec 2026 via impit +
    // phone proxy); the generic ZManga list did not match the
    // tags shown on detail pages (user report 29 Dec 2026).
    override val genreList: List<Pair<String, String>> = listOf("2 Penetration" to "2-penetration", "3 Penetration" to "3-penetration", "Ahegao" to "ahegao", "Anal" to "anal", "Apron" to "apron", "Bdsm" to "bdsm", "Big Breast" to "big-breast", "Big Penis" to "big-penis", "Blackmail" to "blackmail", "Bloomers" to "bloomers", "Blowjob" to "blowjob", "Body Swap" to "body-swap", "Bondage" to "bondage", "Bukkake" to "bukkake", "Bunny Girl" to "bunny-girl", "Censored" to "censored", "Cervix Penetration" to "cervix-penetration", "Cheating" to "cheating", "Chinese Dress" to "chinese-dress", "Colored" to "colored", "Condom" to "condom", "Cosplay" to "cosplay", "Crossdressing" to "crossdressing", "Dark Skin" to "dark-skin", "Deepthroat" to "deepthroat", "Double Penetration" to "double-penetration", "Drama" to "drama", "Elf" to "elf", "Emotionless" to "emotionless", "exhibitionism" to "exhibitionism", "Fanbox" to "fanbox", "Female Only" to "female-only", "Femboy" to "femboy", "Femdom" to "femdom", "FFM Threesome" to "ffm-threesome", "Filming" to "filming", "Fingering" to "fingering", "Footjob" to "footjob", "Force" to "force", "Fox Girl" to "fox-girl", "Futanari" to "futanari", "Gender Bender" to "gender-bender", "Glasses" to "glasses", "Group" to "group", "Hair Buns" to "hair-buns", "Handjob" to "handjob", "Harem" to "harem", "Impregnation" to "impregnation", "Incest" to "incest", "Inseki" to "inseki", "Kemonomimi" to "kemonomimi", "Kimono" to "kimono", "Kissing" to "kissing", "Kogal" to "kogal", "Kuudere" to "kuudere", "Lactation" to "lactation", "Lingerie" to "lingerie", "Loli" to "loli", "Maid" to "maid", "Manhwa" to "manhwa", "Masturbation" to "masturbation", "Milf" to "milf", "Mind Break" to "mind-break", "Mind Control" to "mind-control", "MMF Threesome" to "mmf-threesome", "Monster" to "monster", "Nakadashi" to "nakadashi", "Netorare" to "netorare", "Netorase" to "netorase", "Netori" to "netori", "No Penetration" to "no-penetration", "Nun" to "nun", "Nurse" to "nurse", "Office Lady" to "office-lady", "Old Man" to "old-man", "Osananajimi" to "osananajimi", "Oyakodon" to "oyakodon", "Paizuri" to "paizuri", "Pantyhose" to "pantyhose", "Parodi: Ao no Hako" to "parodi-ao-no-hako", "Parodi: Arknights" to "parodi-arknights", "Parodi: Arknights Endfield" to "parodi-arknights-endfield", "Parodi: Azur Lane" to "parodi-azur-lane", "Parodi: Blue Archive" to "parodi-blue-archive", "Parodi: Bocchi the Rock!" to "parodi-bocchi-the-rock", "Parodi: Boku no Hero Academia" to "parodi-boku-no-hero-academia", "Parodi: Boku no Kokoro no Yabai Yatsu" to "parodi-boku-no-kokoro-no-yabai-yatsu", "Parodi: Bokutachi wa Benkyou ga Dekinai" to "parodi-bokutachi-wa-benkyou-ga-dekinai", "Parodi: Fate Grand Order" to "parodi-fate-grand-order", "Parodi: Genshin Impact" to "parodi-genshin-impact", "Parodi: Girls Frontline" to "parodi-girls-frontline", "Parodi: Gotoubun no Hanayome" to "parodi-gotoubun-no-hanayome", "Parodi: Hololive" to "parodi-hololive", "Parodi: Honkai Impact" to "parodi-honkai-impact", "Parodi: Honkai Star Rail" to "parodi-honkai-star-rail", "Parodi: Kantai Collection" to "parodi-kantai-collection", "Parodi: Kyoukai no Kanata" to "parodi-kyoukai-no-kanata", "Parodi: Love Live" to "parodi-love-live", "Parodi: Make Heroine ga Oosugiru" to "parodi-make-heroine-ga-oosugiru", "Parodi: Nanabun no Nijyuuni" to "parodi-nanabun-no-nijyuuni", "Parodi: Nijisanji" to "parodi-nijisanji", "Parodi: Nikke Goddes of Factory" to "parodi-nikke-goddes-of-factory", "Parodi: Princess Connect!" to "parodi-princess-connect", "Parodi: Seishun Buta Yarou wa Bunny Girl Senpai no Yume o Mi" to "parodi-seishun-buta-yarou-wa-bunny-girl-senpai-no-yume-o-minai", "Parodi: Sono Bisque Doll wa Koi o Suru" to "parodi-sono-bisque-doll-wa-koi-o-suru", "Parodi: Sousou no Frieren" to "parodi-sousou-no-frieren", "Parodi: The iDOLM@STER" to "parodi-the-idolmster", "Parodi: To Love-Ru" to "parodi-to-love-ru", "Parodi: Tokidoki Bosotto Russia-go de Dereru Tonari no Alya-" to "parodi-tokidoki-bosotto-russia-go-de-dereru-tonari-no-alya-san", "Parodi: Touhou" to "parodi-touhou", "Parodi: Xenoblade Chronicles" to "parodi-xenoblade-chronicles", "Parodi: Zenless Zone Zero" to "parodi-zenless-zone-zero", "Pegging" to "pegging", "Pixiv" to "pixiv", "Ponytail" to "ponytail", "Possession" to "possession", "Pregnant" to "pregnant", "Prostitution" to "prostitution", "Rape" to "rape", "Reincarnation" to "reincarnation", "Rimjob" to "rimjob", "Romance" to "romance", "Shimaidon" to "shimaidon", "Shotacon" to "shotacon", "Sister" to "sister", "Sleeping" to "sleeping", "Sole Female" to "sole-female", "Sole Male" to "sole-male", "Squirting" to "squirting", "Stockings" to "stockings", "Stomach Deformation" to "stomach-deformation", "Succubus" to "succubus", "Sweating" to "sweating", "Swimsuit" to "swimsuit", "Tankoubon" to "tankoubon", "Teacher" to "teacher", "Tomboy" to "tomboy", "Toys" to "toys", "Tsundere" to "tsundere", "Twins" to "twins", "Twintails" to "twintails", "Uncensored" to "uncensored", "Uniform" to "uniform", "Vanilla" to "vanilla", "Virginity" to "virginity", "Webtoon" to "webtoon", "X-Ray" to "x-ray", "Yandere" to "yandere", "Yuri" to "yuri")

    init { HostLock.verify() }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter)
        val (finalUrl, body) = fetch(url)
        // Members-only chapters redirect to /login/: say so
        // before accepting any image (audit HIGH-5).
        val finalPath = finalUrl.substringBefore("?").trimEnd('/')
        if (finalPath.endsWith("/login") || "/login/" in finalPath) {
            throw IOException(
                "$name: bab ini login khusus member — buka WebView, " +
                    "login dulu di situsnya, lalu coba lagi ($url)",
            )
        }
        val doc = Jsoup.parse(body, finalUrl)
        fun imagesFor(selector: String): List<String> =
            doc.select(selector)
                .filter { it.parent()?.tagName() != "noscript" }
                .mapNotNull { imageUrl(it) }
                .filter {
                    !it.startsWith("data:") && "gravatar" !in it && "histats" !in it &&
                        "logo" !in it.lowercase() && "/ads/" !in it
                }
                .let { list -> list.filterIndexed { i, u -> i == 0 || list[i - 1] != u } }
        val readerImages = imagesFor(".reader-area img")
        if (readerImages.isNotEmpty()) {
            return readerImages.mapIndexed { i, imageUrl ->
                Page(i, url, imageUrl)
            }
        }
        // No reader images: a login form/title here means the
        // login landing was served without a /login URL. Check
        // before the broad fallback selectors so login-page
        // banner images are never served as pages.
        val loginLanding =
            doc.selectFirst("form#loginform, .login-form") != null ||
                doc.title().startsWith("Login")
        if (loginLanding) {
            throw IOException(
                "$name: bab ini login khusus member — buka WebView, " +
                    "login dulu di situsnya, lalu coba lagi ($url)",
            )
        }
        for (selector in listOf(
            ".entry-content img", "article img",
            "main p img", ".content p img",
        )) {
            val images = imagesFor(selector)
            if (images.isNotEmpty()) {
                return images.mapIndexed { i, imageUrl -> Page(i, url, imageUrl) }
            }
        }
        throw IOException("$name: tidak ada gambar halaman di $url")
    }

    private fun imageUrl(img: Element?): String? {
        if (img == null) return null
        for (attr in listOf("data-lazy-src", "data-src", "data-original", "src")) {
            val value = img.attr(attr)
            if (value.isNotBlank() && !value.startsWith("data:")) {
                val resolved = img.absUrl(attr)
                if (resolved.startsWith("http")) return resolved
                return when {
                    value.startsWith("//") -> "https:$value"
                    value.startsWith("/") -> baseUrl + value
                    else -> "$baseUrl/$value"
                }
            }
        }
        return null
    }

    private suspend fun fetch(url: String): Pair<String, String> =
        suspendCancellableCoroutine { cont ->
            val request = Request.Builder().url(url).headers(headers).build()
            val call = client.newCall(request)
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) {
                        cont.resumeWithException(
                            IOException("$name: gagal memuat $url (${e.message})", e),
                        )
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        if (!it.isSuccessful) {
                            if (cont.isActive) {
                                cont.resumeWithException(
                                    IOException("$name HTTP ${it.code} saat memuat $url"),
                                )
                            }
                        } else if (cont.isActive) {
                            cont.resume(it.request.url.toString() to it.body.string())
                        }
                    }
                }
            })
            cont.invokeOnCancellation { call.cancel() }
        }
}
