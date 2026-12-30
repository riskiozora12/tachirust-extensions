package eu.kanade.tachiyomi.multisrc.imhentai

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
 * IMHentai (https://imhentai.xxx) dedicated parser, 28 Dec 2026.
 *
 * The all-languages batch pointed the 8 modules at the generic
 * engine, which took each card's category link as the title and
 * the language flag as the cover, so Terbaru/Jelajahi showed
 * "Doujinshi" titles with flag covers (user screenshot
 * 28 Dec 2026). Markup verified live the same day via
 * scrapling_tls through the phone proxy (VM egress times out;
 * plain fetch gets a Cloudflare challenge):
 *  - Cards: .thumb, real title h2.gallery_title a href
 *    /gallery/<id>/, cover .inner_thumb img.lazy data-src
 *    https://mNN.imhentai.xxx/<...>/thumb.jpg (20 cards/page).
 *  - Popular: /popular?page=N (site sort pp).
 *  - Latest: /language/<name>/?page=N newest first; site
 *    languages english/japanese/spanish/french/korean/german/
 *    russian match the module languages. "all" falls back to
 *    the homepage /?page=N.
 *  - Search: /search/?key=<query> plus per-language flags
 *    en/jp/es/fr/kr/de/ru (1 = include, 0 = exclude; verified
 *    live: key=maid with en=1 and the rest 0 returns English
 *    cards only).
 *  - Detail: h1 title, .left_cover img.lazy cover.jpg,
 *    .galleries_info rows (Parodies/Languages/Category/Artists/
 *    Groups/Tags, values in a.tag minus the .badge count),
 *    "Pages: N".
 *  - Reader: one gallery = one chapter; detail embeds only the
 *    first 10 thumbs (.gthumb img data-src .../<n>t.jpg), so
 *    page URLs are synthesized as <base>/<i>.jpg for i=1..N
 *    from the first thumb (37.jpg of a 37-page gallery verified
 *    HTTP 200).
 * No desktop UA override: the app/WebView mobile UA stays, so any
 * Cloudflare clearance from WebView remains valid for requests.
 * versionId = 2, host-locked, own icon per module.
 */
abstract class ImHentaiSource(
    override val lang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "IMHentai"
    override val baseUrl = "https://imhentai.xxx"
    override val supportsLatest = true
    override val versionId = 2

    private val languageName: String? = LANGUAGE_NAMES[lang]
    private val languageFlag: String? = LANGUAGE_FLAGS[lang]

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    // Gelombang 3 genre/kategori asli situs (riset3).
    private class CategoryFilter :
        eu.kanade.tachiyomi.source.model.Filter.Select<String>(
            "Category",
            arrayOf(
            "All", "manga", "big breasts", "sole female",
            "sole male", "nakadashi", "anal", "lolicon",
            "blowjob", "group", "stockings", "mosaic censorship",
            "full color", "schoolgirl uniform", "bondage", "dark skin",
            "glasses", "ahegao", "yaoi", "shotacon",
            "rape", "variant set", "big penis", "paizuri",
            "furry", "x-ray", "big ass", "milf",
            "incest", "males only", "futanari", "comic",
            "sex toys", "multi-work series", "muscle", "double penetration",
            "collar", "swimsuit", "netorare", "yuri",
            "impregnation", "twintails", "kemonomimi", "defloration",
            "huge breasts", "hairy", "ponytail", "femdom",
            "tentacles", "pregnant", "uncensored", "ffm threesome",
            "anal intercourse", "bikini", "lactation", "masturbation",
            "pantyhose", "western imageset", "sweating", "dilf",
            "bbm", "handjob", "kissing", "gloves",
            "cheating", "mind control", "unusual pupils", "western cg",
            "sister", "urination", "mind break", "mmf threesome",
            "tomgirl", "crossdressing", "horns", "tankoubon",
            "exhibitionism", "very long hair", "bukkake", "piercing",
            "mother", "big areolae", "no penetration", "catgirl",
            "full censorship", "lingerie", "maid", "footjob",
            "bunny girl", "tail", "stomach deformation", "gag",
            "females only", "elf", "cunnilingus", "bbw",
            "fingering", "demon girl", "beauty mark", "shemale",
            "inflation", "harem", "small breasts", "schoolboy uniform",
            "condom", "bestiality", "teacher", "scat",
            "monster", "blindfold", "first person perspective", "monster girl",
            "garter belt", "rough translation", "rimjob", "vtuber",
            "tanlines", "filming", "story arc", "sole dickgirl",
            "prostitution", "bald", "deepthroat", "huge penis",
            "gyaru", "big balls", "squirting", "transformation",
            "drugs", "halo", "breast expansion", "anthology",
            "big nipples", "gender bender", "eye-covering bang", "bodysuit",
            "wings", "fox girl", "leotard", "kimono",
            "sleeping", "snuff", "animated", "blackmail",
            "guro", "corruption", "thigh high boots", "latex",
            "bloomers", "vore", "tall girl", "gender change",
            "virginity", "breast feeding", "nudity only", "nipple stimulation",
            "humiliation", "blowjob face", "slave", "inverted nipples",
            "spanking", "strap-on", "crotch tattoo", "tomboy",
            "hairy armpits", "cumflation", "shibari", "smell",
            "bdsm", "human on furry", "school swimsuit", "body writing",
            "daughter", "urethra insertion", "enema", "bisexual",
            "hair buns", "dickgirl on male", "dickgirl on dickgirl", "catboy",
            "gaping", "ryona", "business suit", "inseki",
            "ai generated", "nurse", "torture", "birth",
            "dick growth", "cowgirl", "old man", "magical girl",
            "masked face", "nun", "sample", "already uploaded",
            "gokkun", "leash", "nipple fuck", "apron",
            "cervix penetration", "dickgirl on female", "facial hair", "facesitting",
            "makeup", "focus anal", "giantess", "leg lock",
            "prostate massage", "pixie cut", "oppai loli", "fisting",
            "small penis", "miko", "dog girl", "hidden sex",
            "robot", "feminization", "horse girl", "drunk",
            "3d", "chikan", "tiara", "cosplaying",
            "milking", "dog", "solo action", "smegma",
            "male on dickgirl", "painted nails", "dog boy", "chastity belt",
            "focus blowjob", "dark nipples", "tall man", "pasties",
            "large insertions", "amputee", "eggs", "large tattoo",
            "bike shorts", "blood", "focus paizuri", "tail plug",
            "voyeurism", "eyepatch", "military", "body modification",
            "oyakodon", "tribadism", "nipple piercing", "incomplete",
            "scanmark", "witch", "hotpants", "freckles",
            "horse", "asphyxiation", "exposed clothing", "fishnets",
            "pegging", "clothed female nude male", "prolapse", "themeless",
            "farting", "demon", "wolf girl", "piss drinking",
            "novel", "orc", "foot licking", "wolf boy",
            "oni", "possession", "triple penetration", "multiple orgasms",
            "slime", "scar", "artbook", "cbt",
            "twins", "lizard guy", "gyaru-oh", "high heels",
            "chloroform", "eyemask", "vaginal birth", "miniguy",
            "goblin", "sumata", "christmas", "long tongue",
            "emotionless sex", "machine", "orgasm denial", "tickling",
            "public use", "unusual teeth", "lizard girl", "bride",
            "nose hook", "petplay",
        ),
        ) {
        val value: String?
            get() = listOf<String?>(
                null, "manga", "tag:big-breasts", "tag:sole-female",
                "tag:sole-male", "tag:nakadashi", "tag:anal", "tag:lolicon",
                "tag:blowjob", "tag:group", "tag:stockings", "tag:mosaic-censorship",
                "tag:full-color", "tag:schoolgirl-uniform", "tag:bondage", "tag:dark-skin",
                "tag:glasses", "tag:ahegao", "tag:yaoi", "tag:shotacon",
                "tag:rape", "tag:variant-set", "tag:big-penis", "tag:paizuri",
                "tag:furry", "tag:x-ray", "tag:big-ass", "tag:milf",
                "tag:incest", "tag:males-only", "tag:futanari", "tag:comic",
                "tag:sex-toys", "tag:multi-work-series", "tag:muscle", "tag:double-penetration",
                "tag:collar", "tag:swimsuit", "tag:netorare", "tag:yuri",
                "tag:impregnation", "tag:twintails", "tag:kemonomimi", "tag:defloration",
                "tag:huge-breasts", "tag:hairy", "tag:ponytail", "tag:femdom",
                "tag:tentacles", "tag:pregnant", "tag:uncensored", "tag:ffm-threesome",
                "tag:anal-intercourse", "tag:bikini", "tag:lactation", "tag:masturbation",
                "tag:pantyhose", "tag:western-imageset", "tag:sweating", "tag:dilf",
                "tag:bbm", "tag:handjob", "tag:kissing", "tag:gloves",
                "tag:cheating", "tag:mind-control", "tag:unusual-pupils", "tag:western-cg",
                "tag:sister", "tag:urination", "tag:mind-break", "tag:mmf-threesome",
                "tag:tomgirl", "tag:crossdressing", "tag:horns", "tag:tankoubon",
                "tag:exhibitionism", "tag:very-long-hair", "tag:bukkake", "tag:piercing",
                "tag:mother", "tag:big-areolae", "tag:no-penetration", "tag:catgirl",
                "tag:full-censorship", "tag:lingerie", "tag:maid", "tag:footjob",
                "tag:bunny-girl", "tag:tail", "tag:stomach-deformation", "tag:gag",
                "tag:females-only", "tag:elf", "tag:cunnilingus", "tag:bbw",
                "tag:fingering", "tag:demon-girl", "tag:beauty-mark", "tag:shemale",
                "tag:inflation", "tag:harem", "tag:small-breasts", "tag:schoolboy-uniform",
                "tag:condom", "tag:bestiality", "tag:teacher", "tag:scat",
                "tag:monster", "tag:blindfold", "tag:first-person-perspective", "tag:monster-girl",
                "tag:garter-belt", "tag:rough-translation", "tag:rimjob", "tag:vtuber",
                "tag:tanlines", "tag:filming", "tag:story-arc", "tag:sole-dickgirl",
                "tag:prostitution", "tag:bald", "tag:deepthroat", "tag:huge-penis",
                "tag:gyaru", "tag:big-balls", "tag:squirting", "tag:transformation",
                "tag:drugs", "tag:halo", "tag:breast-expansion", "tag:anthology",
                "tag:big-nipples", "tag:gender-bender", "tag:eye-covering-bang", "tag:bodysuit",
                "tag:wings", "tag:fox-girl", "tag:leotard", "tag:kimono",
                "tag:sleeping", "tag:snuff", "tag:animated", "tag:blackmail",
                "tag:guro", "tag:corruption", "tag:thigh-high-boots", "tag:latex",
                "tag:bloomers", "tag:vore", "tag:tall-girl", "tag:gender-change",
                "tag:virginity", "tag:breast-feeding", "tag:nudity-only", "tag:nipple-stimulation",
                "tag:humiliation", "tag:blowjob-face", "tag:slave", "tag:inverted-nipples",
                "tag:spanking", "tag:strap-on", "tag:crotch-tattoo", "tag:tomboy",
                "tag:hairy-armpits", "tag:cumflation", "tag:shibari", "tag:smell",
                "tag:bdsm", "tag:human-on-furry", "tag:school-swimsuit", "tag:body-writing",
                "tag:daughter", "tag:urethra-insertion", "tag:enema", "tag:bisexual",
                "tag:hair-buns", "tag:dickgirl-on-male", "tag:dickgirl-on-dickgirl", "tag:catboy",
                "tag:gaping", "tag:ryona", "tag:business-suit", "tag:inseki",
                "tag:ai-generated", "tag:nurse", "tag:torture", "tag:birth",
                "tag:dick-growth", "tag:cowgirl", "tag:old-man", "tag:magical-girl",
                "tag:masked-face", "tag:nun", "tag:sample", "tag:already-uploaded",
                "tag:gokkun", "tag:leash", "tag:nipple-fuck", "tag:apron",
                "tag:cervix-penetration", "tag:dickgirl-on-female", "tag:facial-hair", "tag:facesitting",
                "tag:makeup", "tag:focus-anal", "tag:giantess", "tag:leg-lock",
                "tag:prostate-massage", "tag:pixie-cut", "tag:oppai-loli", "tag:fisting",
                "tag:small-penis", "tag:miko", "tag:dog-girl", "tag:hidden-sex",
                "tag:robot", "tag:feminization", "tag:horse-girl", "tag:drunk",
                "tag:3d", "tag:chikan", "tag:tiara", "tag:cosplaying",
                "tag:milking", "tag:dog", "tag:solo-action", "tag:smegma",
                "tag:male-on-dickgirl", "tag:painted-nails", "tag:dog-boy", "tag:chastity-belt",
                "tag:focus-blowjob", "tag:dark-nipples", "tag:tall-man", "tag:pasties",
                "tag:large-insertions", "tag:amputee", "tag:eggs", "tag:large-tattoo",
                "tag:bike-shorts", "tag:blood", "tag:focus-paizuri", "tag:tail-plug",
                "tag:voyeurism", "tag:eyepatch", "tag:military", "tag:body-modification",
                "tag:oyakodon", "tag:tribadism", "tag:nipple-piercing", "tag:incomplete",
                "tag:scanmark", "tag:witch", "tag:hotpants", "tag:freckles",
                "tag:horse", "tag:asphyxiation", "tag:exposed-clothing", "tag:fishnets",
                "tag:pegging", "tag:clothed-female-nude-male", "tag:prolapse", "tag:themeless",
                "tag:farting", "tag:demon", "tag:wolf-girl", "tag:piss-drinking",
                "tag:novel", "tag:orc", "tag:foot-licking", "tag:wolf-boy",
                "tag:oni", "tag:possession", "tag:triple-penetration", "tag:multiple-orgasms",
                "tag:slime", "tag:scar", "tag:artbook", "tag:cbt",
                "tag:twins", "tag:lizard-guy", "tag:gyaru-oh", "tag:high-heels",
                "tag:chloroform", "tag:eyemask", "tag:vaginal-birth", "tag:miniguy",
                "tag:goblin", "tag:sumata", "tag:christmas", "tag:long-tongue",
                "tag:emotionless-sex", "tag:machine", "tag:orgasm-denial", "tag:tickling",
                "tag:public-use", "tag:unusual-teeth", "tag:lizard-girl", "tag:bride",
                "tag:nose-hook", "tag:petplay",
            )
                .getOrNull(state)
    }
    override fun getFilterList(): FilterList = FilterList(CategoryFilter())

    override suspend fun getPopularManga(page: Int): MangasPage =
        listPage(if (page <= 1) "/popular" else "/popular?page=$page", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val language = languageName
            ?: return listPage(if (page <= 1) "/" else "/?page=$page", page)
        val path = "/language/$language/" +
            if (page > 1) "?page=$page" else ""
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
                    if (page > 1) "?page=$page" else "",
                page,
            )
        }
        if (query.isBlank()) return getLatestUpdates(page)
        val flags = LANGUAGE_FLAGS.values.joinToString("") { flag ->
            "&$flag=" + if (flag == languageFlag) "1" else "0"
        }
        val url = "$baseUrl/search/?key=" +
            URLEncoder.encode(query.trim(), "UTF-8") +
            (if (languageFlag != null) flags else "") +
            if (page > 1) "&page=$page" else ""
        val doc = fetchDocument(url)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            if (page == 1) throw IOException("Tidak ada hasil / no results — $name: $query")
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private suspend fun listPage(path: String, page: Int): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            if (page == 1) throw IOException("Daftar kosong / empty list — $name: $path")
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private fun parseList(doc: Document): List<SManga> =
        doc.select(".thumb").mapNotNull { card ->
            // Latest/language/search cards wrap the title in
            // h2.gallery_title; popular cards use a bare
            // .caption a (verified live 28 Dec 2026).
            val titleLink = card.selectFirst("h2.gallery_title a")
                ?: card.selectFirst(".caption a[href*=/gallery/]")
                ?: return@mapNotNull null
            val href = titleLink.attr("href").takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val title = titleLink.text().trim()
                .takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = normalizeUrl(href)
                manga.thumbnail_url = card
                    .selectFirst(".inner_thumb img.lazy")
                    ?.attr("data-src")?.let { absoluteUrl(it) }
            }
        }.distinctBy { it.url }

    private fun hasNextPage(doc: Document, page: Int): Boolean =
        doc.select("a.page-link").any { link ->
            Regex("[?&]page=${page + 1}(?![0-9])").containsMatchIn(link.attr("href"))
        }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val title = doc.selectFirst(".right_details h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("h1")?.text()?.trim()
                ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Galeri tidak ditemukan / gallery not found — ${manga.url}")
        val pages = PAGES_REGEX.find(doc.body().text())
            ?.groupValues?.get(1)?.toIntOrNull()
        val details = if (fetchDetails) {
            val tags = mutableListOf<String>()
            var author: String? = null
            var artist: String? = null
            doc.select(".galleries_info li").forEach { row ->
                val label = row.selectFirst(".tags_text")?.text()
                    ?.removeSuffix(":")?.trim()
                val values = row.select("a.tag").map { tag ->
                    tag.clone().also {
                        it.select(".badge").remove()
                    }.text().trim()
                }.filter { it.isNotBlank() }
                when (label) {
                    "Artists" -> artist = values.joinToString()
                        .takeIf { it.isNotBlank() }
                    "Groups" -> author = values.joinToString()
                        .takeIf { it.isNotBlank() }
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
                created.thumbnail_url = doc
                    .selectFirst(".left_cover img.lazy")
                    ?.attr("data-src")?.let { absoluteUrl(it) }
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
        val pages = PAGES_REGEX.find(doc.body().text())
            ?.groupValues?.get(1)?.toIntOrNull()
        val firstThumb = doc.select(".gthumb img")
            .firstNotNullOfOrNull { img ->
                img.attr("data-src").takeIf { it.isNotBlank() }
                    ?.let { absoluteUrl(it) }
            }
        // .../<n>t.jpg thumb -> .../<n>.jpg full page; detail only
        // embeds 10 thumbs, so synthesize 1..N from the first one.
        val base = firstThumb?.let { THUMB_REGEX.find(it) }
        val images = when {
            base != null && pages != null && pages > 0 ->
                (1..pages).map { i ->
                    base.groupValues[1] + i + "." + base.groupValues[3]
                }
            else -> doc.select(".gthumb img").mapNotNull { img ->
                img.attr("data-src").takeIf { it.isNotBlank() }
                    ?.let { absoluteUrl(it) }
                    ?.let { thumb ->
                        THUMB_REGEX.find(thumb)?.let { match ->
                            match.groupValues[1] + match.groupValues[2] +
                                "." + match.groupValues[3]
                        } ?: thumb
                    }
            }.distinct()
        }
        if (images.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, baseUrl + chapter.url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl)
        return if (path.startsWith("/")) path else "/$path"
    }

    private fun absoluteUrl(url: String): String? = when {
        url.startsWith("http") -> url
        url.startsWith("//") -> "https:$url"
        url.startsWith("/") -> baseUrl + url
        else -> null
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
        private val THUMB_REGEX = Regex("""^(.*/)(\d+)t\.(\w+)$""")

        // Module lang -> imhentai.xxx /language/<name> and the
        // search-form flag for the same language (verified live
        // 28 Dec 2026). "all" has no entry on purpose.
        private val LANGUAGE_NAMES = mapOf(
            "en" to "english",
            "ja" to "japanese",
            "es" to "spanish",
            "fr" to "french",
            "ko" to "korean",
            "de" to "german",
            "ru" to "russian",
        )
        private val LANGUAGE_FLAGS = mapOf(
            "en" to "en",
            "ja" to "jp",
            "es" to "es",
            "fr" to "fr",
            "ko" to "kr",
            "de" to "de",
            "ru" to "ru",
        )
    }
}
