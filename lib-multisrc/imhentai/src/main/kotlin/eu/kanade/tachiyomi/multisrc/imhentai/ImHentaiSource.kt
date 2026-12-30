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

    // Daftar kategori/tag asli situs (riset3).
    private class Check(name: String) :
        eu.kanade.tachiyomi.source.model.Filter.CheckBox(name)

    private abstract class CheckGroup(
        label: String,
        options: List<Pair<String, String>>,
    ) : eu.kanade.tachiyomi.source.model.Filter.Group<Check>(
        label,
        options.map { Check(it.first) },
    ) {
        private val pairs = options
        val values: List<String>
            get() = state.mapIndexedNotNull { index, check ->
                if (check.state) pairs[index].second else null
            }
    }


    private class TagGroup : CheckGroup(
        "Category / Tag",
        listOf(
            "manga" to "manga", "big breasts" to "tag:big-breasts", "sole female" to "tag:sole-female",
            "sole male" to "tag:sole-male", "nakadashi" to "tag:nakadashi", "anal" to "tag:anal",
            "lolicon" to "tag:lolicon", "blowjob" to "tag:blowjob", "group" to "tag:group",
            "stockings" to "tag:stockings", "mosaic censorship" to "tag:mosaic-censorship", "full color" to "tag:full-color",
            "schoolgirl uniform" to "tag:schoolgirl-uniform", "bondage" to "tag:bondage", "dark skin" to "tag:dark-skin",
            "glasses" to "tag:glasses", "ahegao" to "tag:ahegao", "yaoi" to "tag:yaoi",
            "shotacon" to "tag:shotacon", "rape" to "tag:rape", "variant set" to "tag:variant-set",
            "big penis" to "tag:big-penis", "paizuri" to "tag:paizuri", "furry" to "tag:furry",
            "x-ray" to "tag:x-ray", "big ass" to "tag:big-ass", "milf" to "tag:milf",
            "incest" to "tag:incest", "males only" to "tag:males-only", "futanari" to "tag:futanari",
            "comic" to "tag:comic", "sex toys" to "tag:sex-toys", "multi-work series" to "tag:multi-work-series",
            "muscle" to "tag:muscle", "double penetration" to "tag:double-penetration", "collar" to "tag:collar",
            "swimsuit" to "tag:swimsuit", "netorare" to "tag:netorare", "yuri" to "tag:yuri",
            "impregnation" to "tag:impregnation", "twintails" to "tag:twintails", "kemonomimi" to "tag:kemonomimi",
            "defloration" to "tag:defloration", "huge breasts" to "tag:huge-breasts", "hairy" to "tag:hairy",
            "ponytail" to "tag:ponytail", "femdom" to "tag:femdom", "tentacles" to "tag:tentacles",
            "pregnant" to "tag:pregnant", "uncensored" to "tag:uncensored", "ffm threesome" to "tag:ffm-threesome",
            "anal intercourse" to "tag:anal-intercourse", "bikini" to "tag:bikini", "lactation" to "tag:lactation",
            "masturbation" to "tag:masturbation", "pantyhose" to "tag:pantyhose", "western imageset" to "tag:western-imageset",
            "sweating" to "tag:sweating", "dilf" to "tag:dilf", "bbm" to "tag:bbm",
            "handjob" to "tag:handjob", "kissing" to "tag:kissing", "gloves" to "tag:gloves",
            "cheating" to "tag:cheating", "mind control" to "tag:mind-control", "unusual pupils" to "tag:unusual-pupils",
            "western cg" to "tag:western-cg", "sister" to "tag:sister", "urination" to "tag:urination",
            "mind break" to "tag:mind-break", "mmf threesome" to "tag:mmf-threesome", "tomgirl" to "tag:tomgirl",
            "crossdressing" to "tag:crossdressing", "horns" to "tag:horns", "tankoubon" to "tag:tankoubon",
            "exhibitionism" to "tag:exhibitionism", "very long hair" to "tag:very-long-hair", "bukkake" to "tag:bukkake",
            "piercing" to "tag:piercing", "mother" to "tag:mother", "big areolae" to "tag:big-areolae",
            "no penetration" to "tag:no-penetration", "catgirl" to "tag:catgirl", "full censorship" to "tag:full-censorship",
            "lingerie" to "tag:lingerie", "maid" to "tag:maid", "footjob" to "tag:footjob",
            "bunny girl" to "tag:bunny-girl", "tail" to "tag:tail", "stomach deformation" to "tag:stomach-deformation",
            "gag" to "tag:gag", "females only" to "tag:females-only", "elf" to "tag:elf",
            "cunnilingus" to "tag:cunnilingus", "bbw" to "tag:bbw", "fingering" to "tag:fingering",
            "demon girl" to "tag:demon-girl", "beauty mark" to "tag:beauty-mark", "shemale" to "tag:shemale",
            "inflation" to "tag:inflation", "harem" to "tag:harem", "small breasts" to "tag:small-breasts",
            "schoolboy uniform" to "tag:schoolboy-uniform", "condom" to "tag:condom", "bestiality" to "tag:bestiality",
            "teacher" to "tag:teacher", "scat" to "tag:scat", "monster" to "tag:monster",
            "blindfold" to "tag:blindfold", "first person perspective" to "tag:first-person-perspective", "monster girl" to "tag:monster-girl",
            "garter belt" to "tag:garter-belt", "rough translation" to "tag:rough-translation", "rimjob" to "tag:rimjob",
            "vtuber" to "tag:vtuber", "tanlines" to "tag:tanlines", "filming" to "tag:filming",
            "story arc" to "tag:story-arc", "sole dickgirl" to "tag:sole-dickgirl", "prostitution" to "tag:prostitution",
            "bald" to "tag:bald", "deepthroat" to "tag:deepthroat", "huge penis" to "tag:huge-penis",
            "gyaru" to "tag:gyaru", "big balls" to "tag:big-balls", "squirting" to "tag:squirting",
            "transformation" to "tag:transformation", "drugs" to "tag:drugs", "halo" to "tag:halo",
            "breast expansion" to "tag:breast-expansion", "anthology" to "tag:anthology", "big nipples" to "tag:big-nipples",
            "gender bender" to "tag:gender-bender", "eye-covering bang" to "tag:eye-covering-bang", "bodysuit" to "tag:bodysuit",
            "wings" to "tag:wings", "fox girl" to "tag:fox-girl", "leotard" to "tag:leotard",
            "kimono" to "tag:kimono", "sleeping" to "tag:sleeping", "snuff" to "tag:snuff",
            "animated" to "tag:animated", "blackmail" to "tag:blackmail", "guro" to "tag:guro",
            "corruption" to "tag:corruption", "thigh high boots" to "tag:thigh-high-boots", "latex" to "tag:latex",
            "bloomers" to "tag:bloomers", "vore" to "tag:vore", "tall girl" to "tag:tall-girl",
            "gender change" to "tag:gender-change", "virginity" to "tag:virginity", "breast feeding" to "tag:breast-feeding",
            "nudity only" to "tag:nudity-only", "nipple stimulation" to "tag:nipple-stimulation", "humiliation" to "tag:humiliation",
            "blowjob face" to "tag:blowjob-face", "slave" to "tag:slave", "inverted nipples" to "tag:inverted-nipples",
            "spanking" to "tag:spanking", "strap-on" to "tag:strap-on", "crotch tattoo" to "tag:crotch-tattoo",
            "tomboy" to "tag:tomboy", "hairy armpits" to "tag:hairy-armpits", "cumflation" to "tag:cumflation",
            "shibari" to "tag:shibari", "smell" to "tag:smell", "bdsm" to "tag:bdsm",
            "human on furry" to "tag:human-on-furry", "school swimsuit" to "tag:school-swimsuit", "body writing" to "tag:body-writing",
            "daughter" to "tag:daughter", "urethra insertion" to "tag:urethra-insertion", "enema" to "tag:enema",
            "bisexual" to "tag:bisexual", "hair buns" to "tag:hair-buns", "dickgirl on male" to "tag:dickgirl-on-male",
            "dickgirl on dickgirl" to "tag:dickgirl-on-dickgirl", "catboy" to "tag:catboy", "gaping" to "tag:gaping",
            "ryona" to "tag:ryona", "business suit" to "tag:business-suit", "inseki" to "tag:inseki",
            "ai generated" to "tag:ai-generated", "nurse" to "tag:nurse", "torture" to "tag:torture",
            "birth" to "tag:birth", "dick growth" to "tag:dick-growth", "cowgirl" to "tag:cowgirl",
            "old man" to "tag:old-man", "magical girl" to "tag:magical-girl", "masked face" to "tag:masked-face",
            "nun" to "tag:nun", "sample" to "tag:sample", "already uploaded" to "tag:already-uploaded",
            "gokkun" to "tag:gokkun", "leash" to "tag:leash", "nipple fuck" to "tag:nipple-fuck",
            "apron" to "tag:apron", "cervix penetration" to "tag:cervix-penetration", "dickgirl on female" to "tag:dickgirl-on-female",
            "facial hair" to "tag:facial-hair", "facesitting" to "tag:facesitting", "makeup" to "tag:makeup",
            "focus anal" to "tag:focus-anal", "giantess" to "tag:giantess", "leg lock" to "tag:leg-lock",
            "prostate massage" to "tag:prostate-massage", "pixie cut" to "tag:pixie-cut", "oppai loli" to "tag:oppai-loli",
            "fisting" to "tag:fisting", "small penis" to "tag:small-penis", "miko" to "tag:miko",
            "dog girl" to "tag:dog-girl", "hidden sex" to "tag:hidden-sex", "robot" to "tag:robot",
            "feminization" to "tag:feminization", "horse girl" to "tag:horse-girl", "drunk" to "tag:drunk",
            "3d" to "tag:3d", "chikan" to "tag:chikan", "tiara" to "tag:tiara",
            "cosplaying" to "tag:cosplaying", "milking" to "tag:milking", "dog" to "tag:dog",
            "solo action" to "tag:solo-action", "smegma" to "tag:smegma", "male on dickgirl" to "tag:male-on-dickgirl",
            "painted nails" to "tag:painted-nails", "dog boy" to "tag:dog-boy", "chastity belt" to "tag:chastity-belt",
            "focus blowjob" to "tag:focus-blowjob", "dark nipples" to "tag:dark-nipples", "tall man" to "tag:tall-man",
            "pasties" to "tag:pasties", "large insertions" to "tag:large-insertions", "amputee" to "tag:amputee",
            "eggs" to "tag:eggs", "large tattoo" to "tag:large-tattoo", "bike shorts" to "tag:bike-shorts",
            "blood" to "tag:blood", "focus paizuri" to "tag:focus-paizuri", "tail plug" to "tag:tail-plug",
            "voyeurism" to "tag:voyeurism", "eyepatch" to "tag:eyepatch", "military" to "tag:military",
            "body modification" to "tag:body-modification", "oyakodon" to "tag:oyakodon", "tribadism" to "tag:tribadism",
            "nipple piercing" to "tag:nipple-piercing", "incomplete" to "tag:incomplete", "scanmark" to "tag:scanmark",
            "witch" to "tag:witch", "hotpants" to "tag:hotpants", "freckles" to "tag:freckles",
            "horse" to "tag:horse", "asphyxiation" to "tag:asphyxiation", "exposed clothing" to "tag:exposed-clothing",
            "fishnets" to "tag:fishnets", "pegging" to "tag:pegging", "clothed female nude male" to "tag:clothed-female-nude-male",
            "prolapse" to "tag:prolapse", "themeless" to "tag:themeless", "farting" to "tag:farting",
            "demon" to "tag:demon", "wolf girl" to "tag:wolf-girl", "piss drinking" to "tag:piss-drinking",
            "novel" to "tag:novel", "orc" to "tag:orc", "foot licking" to "tag:foot-licking",
            "wolf boy" to "tag:wolf-boy", "oni" to "tag:oni", "possession" to "tag:possession",
            "triple penetration" to "tag:triple-penetration", "multiple orgasms" to "tag:multiple-orgasms", "slime" to "tag:slime",
            "scar" to "tag:scar", "artbook" to "tag:artbook", "cbt" to "tag:cbt",
            "twins" to "tag:twins", "lizard guy" to "tag:lizard-guy", "gyaru-oh" to "tag:gyaru-oh",
            "high heels" to "tag:high-heels", "chloroform" to "tag:chloroform", "eyemask" to "tag:eyemask",
            "vaginal birth" to "tag:vaginal-birth", "miniguy" to "tag:miniguy", "goblin" to "tag:goblin",
            "sumata" to "tag:sumata", "christmas" to "tag:christmas", "long tongue" to "tag:long-tongue",
            "emotionless sex" to "tag:emotionless-sex", "machine" to "tag:machine", "orgasm denial" to "tag:orgasm-denial",
            "tickling" to "tag:tickling", "public use" to "tag:public-use", "unusual teeth" to "tag:unusual-teeth",
            "lizard girl" to "tag:lizard-girl", "bride" to "tag:bride", "nose hook" to "tag:nose-hook",
            "petplay" to "tag:petplay",
        ),
    )

    override fun getFilterList(): FilterList = FilterList(
        eu.kanade.tachiyomi.source.model.Filter.Header(
            "Multi tag dicari sebagai term tag: AND di " +
                "search situs (pola keluarga tag-search " +
                "terbukti nhentai.to/hentairun; situs ini " +
                "challenge dari VM 31 Dec 2026, belum " +
                "terbukti live di sini). Satu tag tanpa " +
                "pencarian memakai arsip /tag/ persis",
        ),
        TagGroup(),
    )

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
        val tags = filters.filterIsInstance<TagGroup>()
            .firstOrNull()?.values.orEmpty()
        if (tags.size == 1 && query.isBlank()) {
            val category = tags[0]
            val base = if (category.startsWith("tag:")) {
                "/tag/${category.removePrefix("tag:")}/"
            } else {
                "/category/$category/"
            }
            return listPage(
                base + if (page > 1) "?page=$page" else "",
                page,
            )
        }
        if (tags.isEmpty() && query.isBlank()) {
            return getLatestUpdates(page)
        }
        val key = (listOfNotNull(
            query.trim().takeIf { it.isNotBlank() },
        ) + tags).joinToString(" ")
        val flags = LANGUAGE_FLAGS.values.joinToString("") { flag ->
            "&$flag=" + if (flag == languageFlag) "1" else "0"
        }
        val url = "$baseUrl/search/?key=" +
            URLEncoder.encode(key, "UTF-8") +
            (if (languageFlag != null) flags else "") +
            if (page > 1) "&page=$page" else ""
        val doc = fetchDocument(url)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException(
                    "Tidak ada hasil / no results — $name: $key",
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
