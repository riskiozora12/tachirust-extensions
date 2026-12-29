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
