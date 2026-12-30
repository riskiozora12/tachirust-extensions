package eu.kanade.tachiyomi.multisrc.pururin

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
 * Pururin (https://pururin.me) dedicated parser, 28 Dec 2026.
 *
 * The all-languages batch pointed the 3 modules (all/en/ja) at
 * the generic engine, which picked a chapter link from another
 * gallery on the detail page, so the reader reported "no page
 * images found" (user screenshot 28 Dec 2026, "The Price of
 * Sin"). Markup verified live the same day via impit_tls
 * through the phone proxy (VM egress times out on this host):
 *  - Cards: a.card-gallery href /gallery/<id>/<slug>, cover
 *    img.card-img-top https://i.pururin.me/<hash>/cover.jpg,
 *    title .meta .title h2 (20-25 cards/page). Related-gallery
 *    sidebars are not card-gallery, so they never leak in.
 *  - Latest: /browse/tags/language/<id>/<name>?page=N newest
 *    first (site languages are only english 13010 and
 *    japanese 13011, matching the module languages); "all"
 *    uses the homepage /?page=N.
 *  - Popular: same language path with sort=most-popular;
 *    "all" uses /browse?sort=most-popular&page=N.
 *  - Search: /search?q=<query>&page=N (site search form;
 *    global, no per-language flag verified).
 *  - Detail: h1 span[itemprop=name], img.cover cover.jpg,
 *    tag links /browse/tags/<kind>/<id>/<slug> (artist/circle/
 *    parody/content/language/...), span[itemprop=numberOfPages].
 *  - Reader: one gallery = one chapter; detail embeds every
 *    thumb <cover-dir>/<n>t.jpg and /read/<id>/01/<slug> serves
 *    <cover-dir>/1.jpg, so page URLs are synthesized as
 *    <cover-dir>/<i>.jpg for i=1..N (102.jpg of the 102-page
 *    screenshot gallery verified HTTP 200).
 * No desktop UA override: the app/WebView mobile UA stays.
 * versionId = 2, host-locked, own icon per module.
 */
abstract class PururinSource(
    override val lang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "Pururin"
    override val baseUrl = "https://pururin.me"
    override val supportsLatest = true
    override val versionId = 2

    private val languagePath: String? = LANGUAGE_PATHS[lang]

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    // Checklist multi 31 Dec 2026: included_tags form diabaikan
    // server (audit), q= frasa gabungan AND term lemah
    // ("big breasts full color" 15 kartu). Excluded tidak
    // dijanjikan.
    private class TagCheck(name: String) :
        eu.kanade.tachiyomi.source.model.Filter.CheckBox(name)

    private class TagGroup :
        eu.kanade.tachiyomi.source.model.Filter.Group<TagCheck>(
            "Tag",
            listOf(
                "Abortion", "Absorption", "Age Progression", "Age Regression",
                "Ahegao", "Alien", "Alien Girl", "All The Way Through",
                "Amputee", "Anal", "Anal Birth", "Analphagia",
                "Angel", "Anorexic", "Anthology", "Apron",
                "Armpit Licking", "Armpit Sex", "Asphyxiation", "Ass Expansion",
                "Assjob", "Aunt", "Autofellatio", "Autopaizuri",
                "Bald", "Ball Sucking", "Balljob", "Balls Expansion",
                "Bandages", "Bat", "Bat Girl", "Bathroom Sex",
                "BBM", "BBW", "BDSM", "Beach Sex",
                "Bear", "Bear Boy", "Bear Girl", "Beauty Mark",
                "Bee Boy", "Bee Girl", "Bestiality", "Big Areolae",
                "Big Ass", "Big Balls", "Big Breasts", "Big Clit",
                "Big Lips", "Big Nipples", "Big Penis", "Big Vagina",
                "Bike Shorts", "Bikini", "Bisexual", "Blackmail",
                "Blind", "Blindfold", "Blood", "Bloomers",
                "Blowjob", "Blowjob Face", "Body Modification", "Body Painting",
                "Body Swap", "Body Writing", "Bodystocking", "Bodysuit",
                "Bondage", "Brain Fuck", "Breast Expansion", "Breast Feeding",
                "Bride", "Brother", "Bukkake", "Bull",
                "Bunny Boy", "Bunny Girl", "Business Suit", "Butler",
                "Cannibalism", "Cashier", "Cat", "Catboy",
                "Catfight", "Catgirl", "CBT", "Centaur",
                "Cervix Penetration", "Chastity Belt", "Cheating", "Cheerleader",
                "Cheetah", "Chikan", "Childhood Friend", "Chinese Dress",
                "Chloroform", "Christmas", "Clamp", "Clit Growth",
                "Clit Stimulation", "Closed Eyes", "Clothed Female Nude Male", "Clothed Male Nude Female",
                "Clothed Paizuri", "Coach", "Collar", "Comedy",
                "Condom", "Coprophagia", "Corruption", "Corset",
                "Cosplay", "Cousin", "Cow", "Cowgirl",
                "Cowman", "Crossdressing", "Crotch Tattoo", "Crown",
                "Crying", "Cum Bath", "Cum In Eye", "Cum Out Nose",
                "Cum Swap", "Cunnilingus", "Cuntboy", "Dark Nipples",
                "Dark Sclera", "Dark Skin", "Daughter", "Deepthroat",
                "Deer Boy", "Deer Girl", "Defloration", "Demon Boy",
                "Demon Girl", "Detached Sleeves", "Diaper", "Dicknipples",
                "DILF", "Dinosaur", "Dog", "Dog Boy",
                "Dog Girl", "Doll", "Dolphin", "Donkey",
                "Double Anal", "Double Blowjob", "Double Penetration", "Double Vaginal",
                "Dougi", "Dragon", "Drill Hair", "Drugs",
                "Drunk", "Ear Fuck", "Eel", "Egg Laying",
                "Elder Sister", "Electric Shocks", "Elephant", "Elf",
                "Emotionless Sex", "Enema", "Exhibitionism", "Exposed Clothing",
                "Eye Penetration", "Eye-covering Bang", "Eyemask", "Eyepatch",
                "Facesitting", "Facial Hair", "Fairy", "Farting",
                "Father", "Females Only", "Femdom", "Feminization",
                "FFF Threesome", "FFM Threesome", "FFT Threesome", "Filming",
                "Fingering", "First Person Perspective", "Fish", "Fishnets",
                "Fisting", "Foot Insertion", "Foot Licking", "Footjob",
                "Forniphilia", "Fox", "Fox Boy", "Fox Girl",
                "Freckles", "Frog", "Frog Boy", "Frog Girl",
                "Frottage", "Full Body Tattoo", "Full Color", "Fundoshi",
                "Furry", "Furry on Furry", "Futanari", "Futanari On Female",
                "Futanari On Futanari", "Futanari On Male", "Futanari Only", "Futanarization",
                "Gag", "Gang Rape", "Gaping", "Garter Belt",
                "Gasmask", "Gender Bender", "Ghost", "Giant",
                "Giantess", "Glasses", "Glory Hole", "Gloves",
                "Goat Boy", "Goblin", "Gokkun", "Gothic",
                "Granddaughter", "Grandfather", "Grandmother", "Group Sex",
                "Growth", "Guro", "Gyaru", "Gyaru-Oh",
                "Gymshorts", "Hair Buns", "Hairjob", "Hairy",
                "Hairy Armpits", "Halo", "Handicapped", "Handjob",
                "Happy Sex", "Harem", "Harpy", "Hat",
                "Headless", "Heterochromia", "Hidden Sex", "High Heels",
                "Hijab", "Horns", "Horse", "Horse Boy",
                "Horse Cock", "Horse Girl", "Hotpants", "Huge Breasts",
                "Huge Penis", "Human Cattle", "Human On Furry", "Humiliation",
                "Idol", "Imouto", "Impregnation", "Incest",
                "Incomplete", "Infantilism", "Inflation", "Insect",
                "Insect Boy", "Insect Girl", "Inseki", "Inverted Nipples",
                "Invisible", "Josou Seme", "Kangaroo Girl", "Kappa",
                "Kemonomimi", "Kimono", "Kissing", "Kneepit Sex",
                "Kneesocks", "Kunoichi", "Lab Coat", "Lactation",
                "Lamia", "Large Insertions", "Latex", "Layer Cake",
                "Leash", "Leg Lock", "Legjob", "Leotard",
                "Licking", "Lingerie", "Living Clothes", "Lizard Girl",
                "Lizard Guy", "Loli", "Long Gloves", "Long Tongue",
                "Love Hotel", "Machine", "Maggot", "Magical Girl",
                "Maid", "Male On Futanari", "Male Pregnancy", "Maledom",
                "Males Only", "Masked Face", "Masturbation", "Mecha Boy",
                "Mecha Girl", "Menstruation", "Mermaid", "Merman",
                "Mesugaki", "Mesuiki", "Metal Armor", "Midget",
                "Miko", "MILF", "Military", "Milking",
                "Mind Break", "Mind Control", "Minigirl", "Miniguy",
                "Minotaur", "MMF Threesome", "MMM Threesome", "MMT Threesome",
                "Mojo", "Monkey", "Monkey Girl", "Monoeye",
                "Monster", "Monster Girl", "Moral Degeneration", "Mother",
                "Mouse Boy", "Mouse Girl", "Mouth Mask", "MTF Threesome",
                "Multimouth Blowjob", "Multiple Arms", "Multiple Breasts", "Multiple Paizuri",
                "Multiple Penises", "Muscle", "Mute", "Nakadashi",
                "Navel Fuck", "Nazi", "Necrophilia", "Netorare",
                "Netori", "Niece", "Ninja", "Nipple Birth",
                "Nipple Expansion", "Nipple Fuck", "Nipple Stimulation", "No Penetration",
                "Non-H", "Nose Fuck", "Nose Hook", "Novel",
                "Nun", "Nurse", "Nyotaimori", "Octopus",
                "Office Lady", "Oil", "Old Lady", "Omorashi",
                "Onahole", "Oni", "Onsen", "Oppai Loli",
                "Orc", "Orgasm Denial", "Orgasm Torture", "Out Of Order",
                "Oyakodon", "Paizuri", "Panda Girl", "Pantyhose",
                "Pantyjob", "Parasite", "Pasties", "Pegging",
                "Penis Birth", "Penis Enlargement", "Personality Excretion", "Petplay",
            ).map { TagCheck(it) },
        ) {
        val values: List<String>
            get() = state.filter { it.state }.map { it.name }
    }

    private class TagTextFilter :
        eu.kanade.tachiyomi.source.model.Filter.Text("Tag")

    private class SortFilter :
        eu.kanade.tachiyomi.source.model.Filter.Select<String>(
            "Sort",
            arrayOf("Latest", "Most popular"),
        ) {
        val value: String? get() = arrayOf(null, "most-popular")[state]
    }

    override fun getFilterList(): FilterList = FilterList(
        eu.kanade.tachiyomi.source.model.Filter.Header(
            "Tag checklist = search term AND (bukan tag persis); " +
                "daftar tag populer, tag lain lewat Tag (slug)",
        ),
        SortFilter(), TagGroup(), TagTextFilter(),
    )

    override suspend fun getPopularManga(page: Int): MangasPage {
        val language = languagePath
        val path = if (language != null) {
            "/browse/tags/language/$language?sort=most-popular&page=$page"
        } else {
            "/browse?sort=most-popular&page=$page"
        }
        return listPage(path, page)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val language = languagePath
            ?: return listPage(if (page <= 1) "/" else "/?page=$page", page)
        return listPage(
            "/browse/tags/language/$language?page=$page", page,
        )
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val tags = filters.filterIsInstance<TagGroup>()
            .firstOrNull()?.values.orEmpty()
            .map { it.lowercase() }
        val extra = filters.filterIsInstance<TagTextFilter>()
            .firstOrNull()?.state?.trim()?.takeIf { it.isNotBlank() }
        val terms = (tags + listOfNotNull(extra) +
            listOfNotNull(query.trim().takeIf { it.isNotBlank() }))
            .joinToString(" ")
        if (terms.isBlank()) return getLatestUpdates(page)
        val sort = filters.filterIsInstance<SortFilter>()
            .firstOrNull()?.value
        val url = "$baseUrl/search?q=" +
            URLEncoder.encode(terms, "UTF-8") +
            (sort?.let { "&sort=$it" } ?: "") + "&page=$page"
        val doc = fetchDocument(url)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException(
                    "Tidak ada hasil / no results — $name: $terms",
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
        doc.select("a.card-gallery[href*=/gallery/]")
            .mapNotNull { card ->
                val href = card.attr("href").takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                val title = card.selectFirst(".meta .title h2")
                    ?.text()?.trim()?.takeIf { it.isNotBlank() }
                    ?: card.attr("title").trim()
                        .takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = normalizeUrl(href)
                    manga.thumbnail_url = card
                        .selectFirst("img.card-img-top")
                        ?.attr("src")?.let { absoluteUrl(it) }
                }
            }.distinctBy { it.url }

    private fun hasNextPage(doc: Document, page: Int): Boolean {
        val lastPage = doc.selectFirst(".row-gallery")
            ?.attr("data-last-page")?.toIntOrNull()
        if (lastPage != null) return page < lastPage
        return doc.select("link[rel=next]").isNotEmpty()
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
        val title = doc.selectFirst("h1 span[itemprop=name]")
            ?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("h1")?.text()?.trim()
                ?.takeIf { it.isNotBlank() }
            ?: throw IOException(
                "Galeri tidak ditemukan / gallery not found — ${manga.url}",
            )
        val pages = doc.selectFirst("span[itemprop=numberOfPages]")
            ?.text()?.trim()?.toIntOrNull()
        val details = if (fetchDetails) {
            val tags = mutableListOf<String>()
            var artist: String? = null
            doc.select("a[href*=/browse/tags/]").forEach { link ->
                val kind = TAG_KIND_REGEX.find(link.attr("href"))
                    ?.groupValues?.get(1) ?: return@forEach
                val value = link.text().trim()
                if (value.isBlank()) return@forEach
                when (kind) {
                    "artist" -> artist = value
                    "language", "scanlator", "uploader",
                    "convention", "collection" -> Unit
                    else -> tags += value
                }
            }
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc.selectFirst("img.cover")
                    ?.attr("src")?.let { absoluteUrl(it) }
                    ?: manga.thumbnail_url
                created.author = artist
                created.artist = artist
                created.genre = tags.distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.description = doc
                    .selectFirst("meta[name=description]")
                    ?.attr("content")?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?: pages?.let { "$it pages" }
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
        val pages = doc.selectFirst("span[itemprop=numberOfPages]")
            ?.text()?.trim()?.toIntOrNull()
        val cover = doc.selectFirst("img.cover")?.attr("src")
            ?.let { absoluteUrl(it) }
        // .../<hash>/cover.jpg -> .../<hash>/<i>.jpg full pages;
        // detail thumbs are <i>t.jpg in the same directory.
        val dir = cover?.substringBeforeLast('/', "")
            ?.takeIf { it.isNotBlank() }
        // Gelombang 2: detail memuat semua thumb asli (203/203);
        // parse itu utama, sintesis cover-dir hanya fallback.
        val thumbImages = doc.select("img[src*=/][src$='t.jpg']")
                .mapNotNull { img ->
                    img.attr("src").takeIf { it.isNotBlank() }
                        ?.let { absoluteUrl(it) }
                        ?.let { thumb ->
                            THUMB_REGEX.find(thumb)?.let { match ->
                                match.groupValues[1] +
                                    match.groupValues[2] + ".jpg"
                            }
                        }
                }.distinct()
        val images = when {
            thumbImages.isNotEmpty() &&
                (pages == null || thumbImages.size >= pages) -> thumbImages
            dir != null && pages != null && pages > 0 ->
                (1..pages).map { i -> "$dir/$i.jpg" }
            else -> doc.select("img[src*=/][src$='t.jpg']")
                .mapNotNull { img ->
                    img.attr("src").takeIf { it.isNotBlank() }
                        ?.let { absoluteUrl(it) }
                        ?.let { thumb ->
                            THUMB_REGEX.find(thumb)?.let { match ->
                                match.groupValues[1] +
                                    match.groupValues[2] + ".jpg"
                            }
                        }
                }.distinct()
        }
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — ${chapter.url}",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, baseUrl + chapter.url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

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
        throw IOException(
            "HTTP gagal / request failed: ${e.message} — $url", e,
        )
    }

    companion object {
        private val TAG_KIND_REGEX =
            Regex("""/browse/tags/([a-z]+)/""")
        private val THUMB_REGEX = Regex("""^(.*/)(\d+)t\.jpg$""")

        // Module lang -> pururin.me language tag path (verified
        // live 28 Dec 2026; the site has only these two).
        // "all" has no entry on purpose.
        private val LANGUAGE_PATHS = mapOf(
            "en" to "13010/english",
            "ja" to "13011/japanese",
        )
    }
}
