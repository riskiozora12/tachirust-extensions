package eu.kanade.tachiyomi.multisrc.eahentai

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
 * EAHentai (https://eahentai.com) dedicated parser, 29 Dec 2026.
 *
 * User screenshot 06:10 WITA: Terbaru empty, the generic engine
 * probed WordPress-style URLs and ended at /series/?page=1 404.
 * The site is a Next.js gallery site (upstream Keiyoushi has a
 * dedicated EAHentai source), verified live 29 Dec 2026 via
 * impit_tls through the phone proxy (VM egress timed out):
 *  - Cards: a[aria-label][href=/a/<id>] with the title in
 *    aria-label and cover i.eahentai.com/.../thumbnail/image1t.jpg.
 *  - Latest: /latest?p=N (42 cards, pagination to p=1524).
 *    The site exposes no popular listing (search orderby other
 *    than date_desc falls back to relevance and needs a query),
 *    so Popular uses the Latest route.
 *  - Search: /search?type=gallery&q=<q>&p=N&orderby=date_desc
 *    (q=maid: 42 cards, 45 pages).
 *  - Detail: /a/<id> h1 title, og:image cover, "75 Pages",
 *    /artist/<slug>, /parody/<slug>, tag links /search?q=<tag>.
 *    One gallery is one chapter.
 *  - Reader: full pages are sequential
 *    i.eahentai.com/file/ea-gallery/galleries/<hash>/image<N>.webp
 *    (image75 HTTP 200 WebP, image76 404 for the 75-page sample);
 *    hash and page count come from the detail page.
 * No desktop UA override: the app/WebView mobile UA stays, so a
 * WebView clearance cookie remains valid.
 * versionId = 2, host-locked, own icon.
 */
open class EaHentaiSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "EAHentai"
    override val baseUrl = "https://eahentai.com"
    override val lang = "en"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    // Gelombang 2: Popular asli hanya section "Popular" homepage
    // (14 item, tanpa paginasi); /popular 404, sort=popular diabaikan.
    override suspend fun getPopularManga(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val doc = fetchDoc("$baseUrl/")
        val mangas = mutableListOf<SManga>()
        var inPopular = false
        for (el in doc.body().allElements) {
            val tag = el.tagName()
            if (tag in listOf("h1", "h2", "h3")) {
                inPopular = el.text().trim().equals("Popular", true)
                continue
            }
            if (!inPopular || tag != "a") continue
            val href = el.attr("href")
            if (!href.matches(Regex("/a/[0-9]+"))) continue
            val title = el.attr("aria-label").trim()
                .ifEmpty { el.selectFirst("img")?.attr("alt")?.trim().orEmpty() }
            if (title.isEmpty()) continue
            mangas += SManga.create().also { manga ->
                manga.title = title
                manga.url = href
                manga.thumbnail_url = el.selectFirst("img")
                    ?.attr("abs:src")?.ifEmpty { null }
            }
        }
        val items = mangas.distinctBy { it.url }
        if (items.isEmpty()) {
            // Section berubah: jujur error, jangan samarkan Latest.
            throw IOException(
                "Section Popular tidak ditemukan / no Popular section — " +
                    "buka di WebView: $baseUrl/",
            )
        }
        return MangasPage(items, false)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing("$baseUrl/latest?p=$page", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        // Gelombang 3: tag:"<genre>" syntax asli situs.
        // Checklist multi 31 Dec 2026: tag:"..." berurutan = AND
        // (Big Breasts 16, Full Color 6, keduanya 2).
        val tags = filters.filterIsInstance<TagGroup>()
            .firstOrNull()?.values.orEmpty()
        val term = (listOfNotNull(
            query.trim().takeIf { it.isNotBlank() },
        ) + tags.map { "tag:\"$it\"" }).joinToString(" ")
        val q = URLEncoder.encode(term, "UTF-8")
        return if (q.isEmpty()) {
            listing("$baseUrl/latest?p=$page", page)
        } else {
            listing(
                "$baseUrl/search?type=gallery&q=$q&p=$page" +
                    "&orderby=date_desc",
                page,
                emptyIsError = false,
            )
        }
    }

    private class TagCheck(name: String) :
        eu.kanade.tachiyomi.source.model.Filter.CheckBox(name)

    private class TagGroup :
        eu.kanade.tachiyomi.source.model.Filter.Group<TagCheck>(
            "Genre",
            listOf(
                "Ahegao", "Alien", "Amputee", "Anal",
                "Anal Intercourse", "Angel", "Animal Ears", "Apron",
                "Armpit Sex", "Armpits", "Artist CG", "Asphyxiation",
                "Assjob", "Autofellatio", "Autopaizuri", "BBM",
                "BBW", "Bald", "Ball Sucking", "Bandages",
                "Bandaid", "Beauty Mark", "Belly Job", "Bestiality",
                "Big Areolae", "Big Ass", "Big Balls", "Big Breasts",
                "Big Clit", "Big Nipples", "Big Penis", "Bike Shorts",
                "Bikini", "Bimbofication", "Birth", "Bisexual",
                "Blackmail", "Blindfold", "Blindfolded", "Bloomer",
                "Blowjob", "Blowjob Face", "Body Modification", "Body Painting",
                "Body Swap", "Body Writing", "Bodysuit", "Bondage",
                "Bottle", "Boy", "Breast Expansion", "Breast Feeding",
                "Breast Sucking", "Breastjob", "Breath Play", "Brother",
                "Brown Hair", "Bukkake", "Bunny Girl", "Business Suit",
                "Camera", "Captured", "Catgirl", "Cervix Penetration",
                "Chastity Belt", "Cheating", "Chikan", "Chinese Dress",
                "Choking", "Clit Growth", "Cloned", "Closed Eyes",
                "Clothed", "Collar", "Comic", "Condom",
                "Corruption", "Cosplay", "Cosplaying", "Cousin",
                "Cowgirl", "Creampie", "Crossdressing", "Crotch Tattoo",
                "Cumflation", "Cunnilingus", "DILF", "Daughter",
                "Deepthroat", "Defloration", "Demon", "Demon Girl",
                "Detached Sleeves", "Dick Growth", "Dickgirl", "Dickgirl on Dickgirl",
                "Dickgirl on Female", "Dickgirl on Male", "Dicknipples", "Dinosaur",
                "Dog Girl", "Doggirl", "Doggy Style", "Double Anal",
                "Double Penetration", "Double Vaginal", "Drill Hair", "Drugs",
                "Drunk", "Elf", "Emotionless Sex", "Enema",
                "Erection", "Exhibitionism", "Exposed Clothing", "Eye Penetration",
                "Eye-covering Bang", "Eyebrows", "Facesitting", "Facial",
                "Fairy", "Fantasy", "Father", "Fellatio",
                "Females Only", "Femdom", "Feminization", "Filming",
                "Fingering", "First Person Perspective", "Fishnets", "Fisting",
                "Focus Anal", "Focus Blowjob", "Foot Licking", "Footjob",
                "Fox Girl", "Freckles", "French Kissing", "Frottage",
                "Full Censorship", "Full Color", "Futanari", "Gag",
                "Gaping", "Gender Bender", "Gender Change", "Ghost",
                "Giantess", "Glasses", "Glory Hole", "Gloves",
                "Gokkun", "Gore", "Green Hair", "Group",
                "Growth", "Guro", "Gym Uniform", "Hairy",
                "Hairy Armpits", "Halo", "Handjob", "Harem",
                "Headphones", "Hermaphrodite", "Hidden Sex", "High Heels",
                "Horns", "Horse", "Hotpants", "Huge Breasts",
                "Human Pet", "Humiliation", "Hypnosis", "Impregnation",
                "Incest", "Incomplete", "Inflation", "Insect",
                "Insect Girl", "Inverted Nipples", "Josou Seme", "Kimono",
                "Kissing", "Kunoichi", "Lab Coat", "Lactation",
                "Large Areolae", "Large Insertion", "Large Tattoo", "Leg Lock",
                "Leotard", "Lingerie", "Living Clothes", "Lizard",
                "Lolicon", "Long Tongue", "Maid", "Male on Dickgirl",
                "Males Only", "Mask", "Masked Face", "Masturbation",
                "Mature", "Mecha", "Metal Armor", "Midget",
                "Milf", "Mind Break", "Mind Control", "Minigirl",
                "Monkey", "Monster", "Monster Girl", "Mosaic Censorship",
                "Mother", "Multi-work Series", "Multiple Orgasms", "Muscle",
                "Muscular", "Nakadashi", "Necrophilia", "Netorare",
                "Nipple Fuck", "Nipple Penetration", "Nipple Stimulation", "No Penetration",
                "Nurse", "Oil", "Old Man", "Oni",
                "Onigiri", "Orc", "Orgasm Denial", "Paizuri",
                "Pantyhose", "Pantyjob", "Parasite", "Pasties",
                "Pegging", "Penis Birth", "Petplay", "Piercing",
                "Pirotess", "Piss Drinking", "Plant", "Ponytail",
                "Possession", "Pregnant", "Prostitution", "Pubic Hair",
                "Public", "Purple Hair", "Raccoon", "Rape",
                "Red Hair", "Rimjob", "Rough Translation", "Scat",
                "School", "School Gym Uniform", "Schoolboy", "Schoolgirl",
                "Schoolgirl Uniform", "Scrotal Lingerie", "Selfcest", "Sex Toys",
                "Shaved Head", "Sheep", "Shemale", "Shibari",
                "Shimapan", "Shotacon", "Siblings", "Silver Hair",
                "Sister", "Skinny", "Slave", "Sleeping",
                "Sleeveless", "Slime", "Slime Girl", "Small Breasts",
                "Small Penis", "Smell", "Snake", "Snuff",
                "Sole Female", "Sole Male", "Solo", "Squirting",
                "Starfish", "Stockings", "Story Arc", "Strap-on",
                "Sweating", "Swimsuit", "Swinging", "Tail",
                "Tail Plug", "Tanlines", "Tattoo", "Teacher",
                "Tearful", "Teasing", "Tentacles", "Thigh High Boots",
                "Thighjob", "Thighs", "Thong", "Threesome",
                "Tiara", "Tickling", "Tights", "Tiny Breasts",
                "Tomboy", "Tongue", "Torture", "Tracksuit",
                "Transformation", "Translated", "Trap", "Triple Penetration",
                "Twins", "Twintails", "Uncensored", "Unusual Pupils",
                "Unusual Teeth", "Urination", "Vampire", "Vore",
                "Voyeurism", "Waiter", "Waitress", "Wedding Dress",
                "Wet Clothes", "Whip", "Widow", "Wings",
                "Witch", "Wolf", "Wolf Girl", "X-ray",
                "Yaoi", "Yuri", "Zombie",
            ).map { TagCheck(it) },
        ) {
        val values: List<String>
            get() = state.filter { it.state }.map { it.name }
    }

    override fun getFilterList(): FilterList = FilterList(
        eu.kanade.tachiyomi.source.model.Filter.Header(
            "Tag checklist = search term AND (bukan tag persis); " +
                "daftar tag populer, tag lain lewat Tag (slug)",
        ),
        TagGroup(),
    )

    private suspend fun listing(
        url: String,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val doc = fetchDoc(url)
        val mangas = doc.select("a[aria-label][href^=/a/]")
            .mapNotNull { card ->
                val href = card.attr("href")
                if (!href.matches(Regex("""/a/\d+"""))) {
                    return@mapNotNull null
                }
                val title = card.attr("aria-label").trim()
                if (title.isEmpty()) return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = href
                    manga.thumbnail_url = card.selectFirst("img")
                        ?.attr("abs:src")?.ifEmpty { null }
                }
            }
            .distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException(
                "Tidak ada judul ditemukan / no titles parsed — " +
                    "buka di WebView: $url",
            )
        }
        val hasNext = doc.select("a[href]").any { a ->
            Regex("[?&]p=(\\d+)").find(a.attr("href"))
                ?.groupValues?.get(1)?.toIntOrNull() == page + 1
        }
        return MangasPage(mangas, mangas.isNotEmpty() && hasNext)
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
        val doc = fetchDoc(baseUrl + manga.url)
        val pageCount = pageCountOf(doc)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = doc.selectFirst("h1")?.text()?.trim()
                    ?.ifEmpty { null } ?: manga.title
                created.thumbnail_url = resolveUrl(
                    doc.selectFirst("meta[property=og:image]")
                        ?.attr("content"),
                ) ?: manga.thumbnail_url
                created.artist = doc
                    .selectFirst("a[href^=/artist/]")?.text()?.trim()
                    ?.ifEmpty { null }
                created.author = created.artist
                val genres = mutableListOf<String>()
                doc.selectFirst("a[href^=/parody/]")?.text()?.trim()
                    ?.ifEmpty { null }?.let { genres += it }
                genres += doc.select("a[href^=\"/search?p=1&q=\"]")
                    .map { it.text().trim() }
                    .filter { it.isNotEmpty() }
                created.genre = genres.distinct()
                    .joinToString(", ").ifEmpty { null }
                created.description = pageCount?.let { "$it pages" }
                created.status = SManga.COMPLETED
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url
                    chapter.name = pageCount?.let { "Gallery ($it pages)" }
                        ?: "Gallery"
                    chapter.chapter_number = 1f
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDoc(baseUrl + chapter.url)
        val cover = doc.selectFirst("meta[property=og:image]")
            ?.attr("content").orEmpty()
        // .../galleries/<hash>/thumbnail/image1t.jpg
        val hash = Regex("""/galleries/([a-f0-9]+)/""")
            .find(cover)?.groupValues?.get(1)
        val pageCount = pageCountOf(doc)
        if (hash.isNullOrEmpty() || pageCount == null || pageCount < 1) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "buka di WebView: " + baseUrl + chapter.url,
            )
        }
        // Gelombang 2: ekstensi campuran (image16.jpg di tengah
        // webp) mematahkan sintesis. Daftar asli lengkap ada di
        // payload detail: galleries/<hash>/image<N>.<ext>.
        val real = Regex(
            "/galleries/" + hash + "/image([0-9]+)[.](webp|jpg|png)",
        ).findAll(doc.html())
            .map { it.groupValues[1].toInt() to it.groupValues[2] }
            .distinctBy { it.first }
            .sortedBy { it.first }
            .toList()
        val numbers = if (real.size >= pageCount) {
            real
        } else {
            (1..pageCount).map { it to "webp" }
        }
        return numbers.mapIndexed { index, (number, ext) ->
            Page(
                index,
                baseUrl + chapter.url,
                "https://i.eahentai.com/file/ea-gallery/galleries/" +
                    "$hash/image$number.$ext",
            )
        }
    }

    private fun pageCountOf(doc: Document): Int? {
        val text = doc.body()?.text().orEmpty()
        // D-1: Preview may be a subset; the larger count wins.
        val preview = Regex("""Preview\s+(\d+)\s+pages""")
            .find(text)?.groupValues?.get(1)?.toIntOrNull()
        val total = Regex("""(\d[\d,]*)\s+Pages""")
            .find(text)?.groupValues?.get(1)
            ?.replace(",", "")?.toIntOrNull()
        return listOfNotNull(preview, total).maxOrNull()
    }

    private fun resolveUrl(raw: String?): String? {
        val url = raw?.trim()?.ifEmpty { null } ?: return null
        return when {
            url.startsWith("http") -> url
            url.startsWith("//") -> "https:$url"
            url.startsWith("/") -> baseUrl + url
            else -> "$baseUrl/$url"
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private suspend fun fetchDoc(url: String): Document = try {
        val body = client.newCall(GET(url, headers))
            .awaitSuccessRetry().use { it.body.string() }
        if (body.contains("<title>Just a moment", true) &&
            !body.contains("aria-label")
        ) {
            throw IOException(
                "Situs minta verifikasi / verification required — " +
                    "buka di WebView: $url",
            )
        }
        Jsoup.parse(body, baseUrl)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException(
            "HTTP gagal / request failed: ${e.message} — $url", e,
        )
    }
}
