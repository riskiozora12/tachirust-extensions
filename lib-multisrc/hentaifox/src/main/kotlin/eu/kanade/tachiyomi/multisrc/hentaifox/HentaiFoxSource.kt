package eu.kanade.tachiyomi.multisrc.hentaifox

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Headers
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLEncoder

/**
 * HentaiFox (https://hentaifox.com) dedicated parser, 28 Dec 2026.
 *
 * All five modules used the generic engine, so detail showed
 * "0 bab" / "Tidak ada bab yang ditemukan" (user screenshot
 * 28 Dec 2026): this is a gallery site with no chapter list.
 * Markup verified live the same day via impit (skill impit_tls):
 *  - Cards: .thumb, title h2.g_title a[href=/gallery/<id>/],
 *    cover img data-src .../thumb.jpg (20 per page).
 *  - Popular: homepage, paginated /page/2/ then /pag/<N>/
 *    (the site's own sort=popular search timed out from the VM,
 *    so it is not used).
 *  - Latest: /language/<name>[/pag/<N>/], newest first
 *    (japanese verified live); "all" falls back to the homepage.
 *  - Search: /search/?q=<query>&page=<N>.
 *  - Detail: h1, .cover img .../cover.jpg, .info ul field rows
 *    (Tags/Languages/Category/... a.tag_btn with a count badge),
 *    hidden input#load_pages page count (147 on the sample).
 *  - Reader: one gallery = one chapter. Detail embeds only the
 *    first 10 thumbs (the rest load via JS), so pages are
 *    synthesized 1..load_pages from the reader page
 *    /g/<id>/1/ img#gimg data-src .../1.webp (page 147 reader
 *    verified with the same pattern); if that fetch fails the
 *    cover directory + .webp is the fallback.
 * No desktop UA override: the app/WebView mobile UA stays, so any
 * Cloudflare clearance from WebView remains valid for requests.
 * versionId = 2, host-locked, own icon per module.
 */
abstract class HentaiFoxSource(
    override val lang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "HentaiFox"
    override val baseUrl = "https://hentaifox.com"
    override val supportsLatest = true
    override val versionId = 2

    private val languageName: String? = LANGUAGE_NAMES[lang]

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    // Gelombang 3 genre/kategori asli situs (riset3).
    private class CategoryFilter :
        eu.kanade.tachiyomi.source.model.Filter.Select<String>(
            "Category",
            arrayOf(
            "All", "doujinshi", "manga", "big breasts",
            "sole female", "sole male", "nakadashi", "blowjob",
            "anal", "group", "stockings", "lolicon",
            "full color", "rape", "schoolgirl uniform", "ahegao",
            "glasses", "multi-work series", "shotacon", "incest",
            "x-ray", "milf", "yaoi", "mosaic censorship",
            "defloration", "bondage", "big penis", "males only",
            "paizuri", "femdom", "dark skin", "netorare",
            "rough translation", "uncensored", "impregnation", "sex toys",
            "double penetration", "hairy", "big ass", "cheating",
            "ffm threesome", "mind break", "futanari", "sweating",
            "twintails", "kissing", "collar", "muscle",
            "ponytail", "dilf", "yuri", "swimsuit",
            "sister", "bbm", "full censorship", "masturbation",
            "mind control", "anal intercourse", "kemonomimi | animal ears", "exhibitionism",
            "schoolboy uniform", "bikini", "huge breasts", "tomgirl",
            "mother", "crossdressing", "story arc", "schoolgirl",
            "unusual pupils", "teacher", "pantyhose", "handjob",
            "mmf threesome", "lactation", "fingering", "tentacles",
            "cunnilingus", "females only", "condom", "urination",
            "harem", "pregnant", "drugs", "beauty mark",
            "virginity", "prostitution", "lingerie", "small breasts",
            "tankoubon", "gloves", "big areolae", "filming",
            "blackmail", "horns", "stomach deformation", "maid",
            "bbw", "demon girl", "rimjob", "squirting",
            "deepthroat", "footjob", "bukkake", "tail",
            "furry", "very long hair", "bald", "gyaru",
            "piercing", "sole dickgirl", "elf", "catgirl",
            "gag", "inflation", "garter belt", "already uploaded",
            "blindfold", "sleeping", "gender bender", "slave",
            "tanlines", "tomboy", "bunny girl", "monster",
            "humiliation", "inseki", "no penetration", "breast feeding",
            "gender change", "scanmark", "monster girl", "scat",
            "corruption", "nipple stimulation", "tall girl", "kimono",
            "snuff", "webtoon", "smell", "transformation",
            "daughter", "inverted nipples", "thigh high boots", "leg lock",
            "blowjob face", "bisexual", "prostate massage", "eye-covering bang",
            "dick growth", "halo", "cervix penetration", "crotch tattoo",
            "business suit", "bestiality", "leotard", "drunk",
            "breast expansion", "bodysuit", "gokkun", "hidden sex",
            "dickgirl on dickgirl", "old man", "schoolboy", "bdsm",
            "big nipples", "shemale", "wings", "latex",
            "dickgirl on male", "bloomers", "urethra insertion", "facesitting",
            "magical girl", "school swimsuit", "fox girl", "orgasm denial",
            "huge penis", "voyeurism", "strap-on", "feminization",
            "hairy armpits", "possession", "ryona", "oyakodon",
            "apron", "vore", "incomplete", "pixie cut",
            "enema", "oppai loli", "small penis", "comic",
            "guro", "giantess", "multiple orgasms", "spanking",
            "hair buns", "guys only", "chikan", "cosplaying",
            "dickgirl on female", "cumflation", "facial hair", "military",
            "torture", "piss drinking", "yandere", "tribadism",
            "shibari", "forbidden content", "body modification", "emotionless sex",
            "smegma", "masked face", "hotpants", "chastity belt",
            "blood", "moral degeneration", "cousin", "nurse",
            "tail plug", "male on dickgirl", "tall man", "miniguy",
            "twins", "fisting", "leash", "bike shorts",
            "tiara", "nun", "miko", "cbt",
            "cowgirl", "gaping", "vtuber", "catboy",
            "pegging", "aunt", "foot licking", "sumata",
            "birth", "big balls", "solo action", "clothed female nude male",
            "triple penetration", "gyaru-oh", "chloroform", "rewrite",
            "scar", "tracksuit", "armpit licking", "asphyxiation",
            "swinging", "exposed clothing", "replaced", "oni",
            "body swap", "public use", "3d", "focus anal",
            "demon", "ball sucking", "large insertions", "frottage",
            "body writing", "farting", "nipple fuck", "thick eyebrows",
            "phimosis", "pasties", "smalldom", "milking",
            "brother", "human on furry", "onahole", "eyepatch",
            "mesuiki", "freckles", "lab coat", "amputee",
            "compilation", "gender morph", "doujinshi", "robot",
            "dog girl", "girls only", "witch", "full-packaged futanari",
            "unusual teeth", "niece", "eggs", "fishnets",
            "orc", "poor grammar", "widow", "double blowjob",
            "double vaginal", "parasite", "dog", "big clit",
            "large tattoo", "multimouth blowjob", "long tongue",
        ),
        ) {
        val value: String?
            get() = listOf<String?>(
                null, "doujinshi", "manga", "tag:big-breasts",
                "tag:sole-female", "tag:sole-male", "tag:nakadashi", "tag:blowjob",
                "tag:anal", "tag:group", "tag:stockings", "tag:lolicon",
                "tag:full-color", "tag:rape", "tag:schoolgirl-uniform", "tag:ahegao",
                "tag:glasses", "tag:multi-work-series", "tag:shotacon", "tag:incest",
                "tag:x-ray", "tag:milf", "tag:yaoi", "tag:mosaic-censorship",
                "tag:defloration", "tag:bondage", "tag:big-penis", "tag:males-only",
                "tag:paizuri", "tag:femdom", "tag:dark-skin", "tag:netorare",
                "tag:rough-translation", "tag:uncensored", "tag:impregnation", "tag:sex-toys",
                "tag:double-penetration", "tag:hairy", "tag:big-ass", "tag:cheating",
                "tag:ffm-threesome", "tag:mind-break", "tag:futanari", "tag:sweating",
                "tag:twintails", "tag:kissing", "tag:collar", "tag:muscle",
                "tag:ponytail", "tag:dilf", "tag:yuri", "tag:swimsuit",
                "tag:sister", "tag:bbm", "tag:full-censorship", "tag:masturbation",
                "tag:mind-control", "tag:anal-intercourse", "tag:kemonomimi", "tag:exhibitionism",
                "tag:schoolboy-uniform", "tag:bikini", "tag:huge-breasts", "tag:tomgirl",
                "tag:mother", "tag:crossdressing", "tag:story-arc", "tag:schoolgirl",
                "tag:unusual-pupils", "tag:teacher", "tag:pantyhose", "tag:handjob",
                "tag:mmf-threesome", "tag:lactation", "tag:fingering", "tag:tentacles",
                "tag:cunnilingus", "tag:females-only", "tag:condom", "tag:urination",
                "tag:harem", "tag:pregnant", "tag:drugs", "tag:beauty-mark",
                "tag:virginity", "tag:prostitution", "tag:lingerie", "tag:small-breasts",
                "tag:tankoubon", "tag:gloves", "tag:big-areolae", "tag:filming",
                "tag:blackmail", "tag:horns", "tag:stomach-deformation", "tag:maid",
                "tag:bbw", "tag:demon-girl", "tag:rimjob", "tag:squirting",
                "tag:deepthroat", "tag:footjob", "tag:bukkake", "tag:tail",
                "tag:furry", "tag:very-long-hair", "tag:bald", "tag:gyaru",
                "tag:piercing", "tag:sole-dickgirl", "tag:elf", "tag:catgirl",
                "tag:gag", "tag:inflation", "tag:garter-belt", "tag:already-uploaded",
                "tag:blindfold", "tag:sleeping", "tag:gender-bender", "tag:slave",
                "tag:tanlines", "tag:tomboy", "tag:bunny-girl", "tag:monster",
                "tag:humiliation", "tag:inseki", "tag:no-penetration", "tag:breast-feeding",
                "tag:gender-change", "tag:scanmark", "tag:monster-girl", "tag:scat",
                "tag:corruption", "tag:nipple-stimulation", "tag:tall-girl", "tag:kimono",
                "tag:snuff", "tag:webtoon", "tag:smell", "tag:transformation",
                "tag:daughter", "tag:inverted-nipples", "tag:thigh-high-boots", "tag:leg-lock",
                "tag:blowjob-face", "tag:bisexual", "tag:prostate-massage", "tag:eye-covering-bang",
                "tag:dick-growth", "tag:halo", "tag:cervix-penetration", "tag:crotch-tattoo",
                "tag:business-suit", "tag:bestiality", "tag:leotard", "tag:drunk",
                "tag:breast-expansion", "tag:bodysuit", "tag:gokkun", "tag:hidden-sex",
                "tag:dickgirl-on-dickgirl", "tag:old-man", "tag:schoolboy", "tag:bdsm",
                "tag:big-nipples", "tag:shemale", "tag:wings", "tag:latex",
                "tag:dickgirl-on-male", "tag:bloomers", "tag:urethra-insertion", "tag:facesitting",
                "tag:magical-girl", "tag:school-swimsuit", "tag:fox-girl", "tag:orgasm-denial",
                "tag:huge-penis", "tag:voyeurism", "tag:strap-on", "tag:feminization",
                "tag:hairy-armpits", "tag:possession", "tag:ryona", "tag:oyakodon",
                "tag:apron", "tag:vore", "tag:incomplete", "tag:pixie-cut",
                "tag:enema", "tag:oppai-loli", "tag:small-penis", "tag:comic",
                "tag:guro", "tag:giantess", "tag:multiple-orgasms", "tag:spanking",
                "tag:hair-buns", "tag:guys-only", "tag:chikan", "tag:cosplaying",
                "tag:dickgirl-on-female", "tag:cumflation", "tag:facial-hair", "tag:military",
                "tag:torture", "tag:piss-drinking", "tag:yandere", "tag:tribadism",
                "tag:shibari", "tag:forbidden-content", "tag:body-modification", "tag:emotionless-sex",
                "tag:smegma", "tag:masked-face", "tag:hotpants", "tag:chastity-belt",
                "tag:blood", "tag:moral-degeneration", "tag:cousin", "tag:nurse",
                "tag:tail-plug", "tag:male-on-dickgirl", "tag:tall-man", "tag:miniguy",
                "tag:twins", "tag:fisting", "tag:leash", "tag:bike-shorts",
                "tag:tiara", "tag:nun", "tag:miko", "tag:cbt",
                "tag:cowgirl", "tag:gaping", "tag:vtuber", "tag:catboy",
                "tag:pegging", "tag:aunt", "tag:foot-licking", "tag:sumata",
                "tag:birth", "tag:big-balls", "tag:solo-action", "tag:clothed-female-nude-male",
                "tag:triple-penetration", "tag:gyaru-oh", "tag:chloroform", "tag:rewrite",
                "tag:scar", "tag:tracksuit", "tag:armpit-licking", "tag:asphyxiation",
                "tag:swinging", "tag:exposed-clothing", "tag:replaced", "tag:oni",
                "tag:body-swap", "tag:public-use", "tag:3d", "tag:focus-anal",
                "tag:demon", "tag:ball-sucking", "tag:large-insertions", "tag:frottage",
                "tag:body-writing", "tag:farting", "tag:nipple-fuck", "tag:thick-eyebrows",
                "tag:phimosis", "tag:pasties", "tag:smalldom", "tag:milking",
                "tag:brother", "tag:human-on-furry", "tag:onahole", "tag:eyepatch",
                "tag:mesuiki", "tag:freckles", "tag:lab-coat", "tag:amputee",
                "tag:compilation", "tag:gender-morph", "tag:doujinshi", "tag:robot",
                "tag:dog-girl", "tag:girls-only", "tag:witch", "tag:full-packaged-futanari",
                "tag:unusual-teeth", "tag:niece", "tag:eggs", "tag:fishnets",
                "tag:orc", "tag:poor-grammar", "tag:widow", "tag:double-blowjob",
                "tag:double-vaginal", "tag:parasite", "tag:dog", "tag:big-clit",
                "tag:large-tattoo", "tag:multimouth-blowjob", "tag:long-tongue",
            )
                .getOrNull(state)
    }
    override fun getFilterList(): FilterList = FilterList(CategoryFilter())

    override suspend fun getPopularManga(page: Int): MangasPage {
        val path = when {
            page <= 1 -> "/"
            page == 2 -> "/page/2/"
            else -> "/pag/$page/"
        }
        return listPage(path, page)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val language = languageName ?: return getPopularManga(page)
        val path = "/language/$language/" +
            if (page > 1) "pag/$page/" else ""
        return listPage(path, page)
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val category = filters.filterIsInstance<CategoryFilter>()
            .firstOrNull()?.value
        if (category != null) {
            if (query.isNotBlank()) {
                throw IOException(
                    "Kosongkan pencarian untuk memakai filter kategori",
                )
            }
            return listPage(
                if (category.startsWith("tag:")) "/tag/${category.removePrefix("tag:")}/" else "/category/$category/" +
                    if (page > 1) "pag/$page/" else "",
                page,
            )
        }
        if (query.isBlank()) return getLatestUpdates(page)
        val url = "$baseUrl/search/?q=" +
            URLEncoder.encode(query.trim(), "UTF-8") +
            if (page > 1) "&page=$page" else ""
        val doc = fetchDocument(url)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException(
                    "Tidak ada hasil / no results — $name: $query",
                )
            }
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private suspend fun listPage(path: String, page: Int): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException(
                    "Daftar kosong / empty list — $name: $path",
                )
            }
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private fun parseList(doc: Document): List<SManga> =
        doc.select(".thumb").mapNotNull { card ->
            val link = card.selectFirst(".g_title a")
                ?: return@mapNotNull null
            val href = link.attr("href")
            if (!href.contains("/gallery/")) return@mapNotNull null
            val title = link.text().trim()
                .takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(href)
                manga.thumbnail_url = card.selectFirst("img")?.let { img ->
                    img.attr("data-src").takeIf { it.startsWith("http") }
                        ?: img.attr("src").takeIf { it.startsWith("http") }
                }
            }
        }.distinctBy { it.url }

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.select("a.page-link").any { link ->
            val href = link.attr("href")
            href.contains("/pag/" + (page + 1) + "/") ||
                href.contains("/page/" + (page + 1) + "/") ||
                Regex("[?&]page=${page + 1}(?![0-9])").containsMatchIn(href)
        }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) {
            return SMangaUpdate(manga, chapters)
        }
        val doc = fetchDocument(baseUrl + manga.url)
        val title = doc.selectFirst("h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException(
                "Galeri tidak ditemukan / gallery not found — ${manga.url}",
            )
        val pages = pageCount(doc)
        val details = if (fetchDetails) {
            val tags = mutableListOf<String>()
            var author: String? = null
            var artist: String? = null
            doc.select(".info ul").forEach { row ->
                val label = row.selectFirst("span.i_text")?.text()
                    ?.removeSuffix(":")?.trim()
                val values = row.select("a.tag_btn")
                    .map { it.ownText().trim() }
                    .filter { it.isNotBlank() }
                when (label) {
                    "Artists", "Artist" -> artist =
                        values.joinToString().takeIf { it.isNotBlank() }
                    "Groups", "Group" -> author =
                        values.joinToString().takeIf { it.isNotBlank() }
                }
                if (label != null && label != "Languages" &&
                    label != "Language"
                ) {
                    tags += values
                }
            }
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc.selectFirst(".cover img")
                    ?.attr("src")?.takeIf { it.startsWith("http") }
                    ?: manga.thumbnail_url
                created.author = author ?: artist
                created.artist = artist
                created.genre = tags.distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.description = pages?.let { "$it pages" }
                created.status = SManga.COMPLETED
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url
                    chapter.name = if (pages != null) {
                        "Gallery ($pages pages)"
                    } else {
                        "Gallery"
                    }
                    chapter.chapter_number = 1f
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        val pages = pageCount(doc)
            ?: throw IOException(
                "Jumlah halaman tidak ditemukan / page count not " +
                    "found — ${chapter.url}",
            )
        val galleryId = GALLERY_ID_REGEX.find(chapter.url)
            ?.groupValues?.get(1)
        // Learn the real image directory + extension from the
        // reader's first page; fall back to the cover directory.
        var imageBase: String? = null
        var extension = "webp"
        if (galleryId != null) {
            try {
                val reader = fetchDocument("$baseUrl/g/$galleryId/1/")
                val first = reader.selectFirst("img#gimg")
                    ?.attr("data-src")
                    ?.takeIf { it.startsWith("http") }
                val match = first?.let { FIRST_PAGE_REGEX.find(it) }
                if (match != null) {
                    imageBase = match.groupValues[1]
                    extension = match.groupValues[2]
                }
            } catch (e: Exception) {
                // Fall through to the cover-directory fallback.
            }
        }
        if (imageBase == null) {
            val cover = doc.selectFirst(".cover img")?.attr("src")
                ?.takeIf { it.startsWith("http") }
                ?: throw IOException(
                    "Tidak ada halaman gambar / no page images — " +
                        chapter.url,
                )
            imageBase = cover.substringBeforeLast("/") + "/"
        }
        return (1..pages).map { number ->
            Page(
                number - 1,
                baseUrl + chapter.url,
                "$imageBase$number.$extension",
            )
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private fun pageCount(doc: Document): Int? =
        doc.selectFirst("input#load_pages")?.attr("value")
            ?.toIntOrNull()?.takeIf { it > 0 }
            ?: doc.select("span.pages").firstNotNullOfOrNull { span ->
                PAGES_REGEX.find(span.text())
                    ?.groupValues?.get(1)?.toIntOrNull()
            }

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl)
        return if (path.startsWith("/")) path else "/$path"
    }

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private val PAGES_REGEX = Regex("""Pages:\s*(\d+)""")
        private val GALLERY_ID_REGEX = Regex("""/gallery/(\d+)""")
        private val FIRST_PAGE_REGEX = Regex("""^(.*/)1\.(\w+)$""")

        // Module lang -> hentaifox.com /language/<name>; english
        // and japanese verified live 28 Dec 2026, chinese/korean
        // follow the same naming. "all" has no entry on purpose.
        private val LANGUAGE_NAMES = mapOf(
            "en" to "english",
            "ja" to "japanese",
            "zh" to "chinese",
            "ko" to "korean",
        )
    }
}
