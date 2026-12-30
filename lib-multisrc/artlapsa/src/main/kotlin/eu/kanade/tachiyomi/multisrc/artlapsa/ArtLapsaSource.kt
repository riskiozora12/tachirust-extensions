package eu.kanade.tachiyomi.multisrc.artlapsa

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.multisrc.hostlock.optText
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Headers
import org.json.JSONArray
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URLEncoder
import java.util.Calendar

/**
 * Art Lapsa (https://artlapsa.com) dedicated parser, 29 Dec 2026.
 *
 * User screenshot: detail showed 38 chapters but the reader failed
 * with "no page images found" on /read/<uuid>. The module pointed at
 * the generic engine, which looks for page <img> tags; this Laravel
 * Livewire (Keyoapp) site embeds the reader pages only as escaped
 * JSON inside x-data="immersiveReader({ pages: JSON.parse('[...]') })"
 * (56 pages verified live via impit_tls on the screenshot chapter,
 * path entries on cdn.artlapsa.com). Logic adapted from the upstream
 * Keiyoushi ArtLapsa/KeyoappLivewire parser (Apache-2.0):
 *  - Popular: /search?sort=popular&page=N (home is a fixed top-N).
 *  - Latest: /latest?page=N. Search: /search?title=<q>&page=N
 *    (title over 100 chars answers 404, so it is truncated).
 *  - Cards: main#main-content [wire:key*=serie], title from the
 *    series link title attribute, cover img[alt$=' cover'].
 *  - Detail: h1, og:image cover, dt/dd Author/Artist,
 *    a[aria-label=Status], genre links, #expand_content p.
 *  - Chapters: #chapters cards, paid (coin/star) and upcoming
 *    excluded like upstream's default, relative dates ("1d ago").
 *  - Reader: immersiveReader JSON.parse pages[].path, JS-string
 *    unescaped; empty means paid/login, honest WebView error.
 * No desktop UA override: the app/WebView mobile UA stays.
 * versionId = 2, host-locked, own icon.
 */
open class ArtLapsaSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "Art Lapsa"
    override val baseUrl = "https://artlapsa.com"
    override val lang = "en"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    override suspend fun getPopularManga(page: Int): MangasPage =
        parseListing("$baseUrl/search?sort=popular&page=$page", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        parseListing("$baseUrl/latest?page=$page", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val genre = selectedGenre(filters)
        val status = filters.filterIsInstance<StatusFilter>()
            .firstOrNull()?.value
        val sort = filters.filterIsInstance<SortFilter>()
            .firstOrNull()?.value
        val type = filters.filterIsInstance<TypeFilter>()
            .firstOrNull()?.value
        val mainGenre = filters.filterIsInstance<MainGenreFilter>()
            .firstOrNull()?.value
        if (query.isBlank() && genre == null && status == null &&
            sort == null && type == null && mainGenre == null
        ) {
            return getPopularManga(page)
        }
        val params = mutableListOf<Pair<String, String>>()
        if (query.isNotBlank()) {
            params += "title" to query.trim().take(100)
        }
        genre?.let { params += "genre" to it }
        status?.let { params += "status" to it }
        sort?.let { params += "sort" to it }
        type?.let { params += "type" to it }
        mainGenre?.let { params += "main_genres" to it }
        params += "page" to page.toString()
        val qs = params.joinToString("&") {
            it.first + "=" + URLEncoder.encode(it.second, "UTF-8")
        }
        return parseListing(
            "$baseUrl/search?$qs",
            page,
            emptyIsError = false,
        )
    }

    // Gelombang 3: genre numerik asli form /search (583 option).
    private class GenreFilter : eu.kanade.tachiyomi.source.model.Filter.Select<String>(
        "Genre",
        arrayOf("All", "(Dynamics - Dom/Sub", "4-Koma", "Abuse", "Abused", "Academy", "Action", "Action Adventure", "Adaptation", "Adoption", "Adoptive Father", "Adult", "Adult Fantasy Romance", "Adult Life", "Adult Romance", "Adventure", "Adventure Fantasy", "Age Gap", "Aging", "Agriculture", "Alchemy", "Amnesia", "Animal Characteristics", "Animal Companion", "Animal Costume", "Animal Fantasy", "Animal Transformation (Cat)", "Anthology", "Anthology-Style Drama", "Antiheroine", "Apothecary", "Aristocracy", "Aristocratic Setting", "Arranged Marriage", "Artist", "Art School", "Assassin", "Ayakashi", "Baby", "Banished Heroine", "Banishment Fantasy", "Battle", "BDSM", "Beastfolk", "Beastman", "Beastman Romance", "Beastmen", "Beast Taming", "Betrayal", "BL (Boys&#039; Love)", "Body Double", "Boss/Secretary", "Broken Engagement", "Buddy", "Bullying", "Business", "Café / Restaurant Setting", "Camping", "Captivity", "Career Development", "Cat Boy", "Cats", "Celebrity", "Celebrity Romance", "CEO", "Character Growth", "Cheat", "Cheat Skills", "Cheerleading", "Chess", "Child Abuse", "Childcare", "Childhood", "Childhood Friends", "Childhood Friends Romance", "Childhood Promise", "Child Protagonist", "Chinese-Style", "Chinese Fantasy", "Cinderella-Style Fantasy", "Cinderella-style Romance", "Cinderella Fantasy", "Cinderella Story", "Clairvoyance", "Class Difference", "Classic Fantasy", "Co-habitation", "Cohabitation", "Cohabitation Romance", "Colleagues", "College Life", "Comedic", "Comedy", "Comeuppance", "Comeuppance Elements", "Coming-of-Age", "Commander", "Commerce", "Complete", "Confident Heroine", "Contemporary", "Contemporary Romance", "Contract marriage", "Contract Relationship", "Cooking", "Court Drama", "Court Intrigue", "Court Politics", "Coworkers", "Cozy Fantasy", "Crafting", "Craftsmanship", "Crime", "Cross-dressing", "Cross-Dressing Heroine", "Cross-Species Marriage", "Crossdressing", "Curse", "Cursed", "Cursed Knights", "Cursed Male Lead", "Cursed Nobleman", "Dark Fantasy", "Dark romance", "Dating Sim", "Death and Rebirth", "Debt", "Demons", "Detective", "Devoted love", "Devoted MLs", "Disguise", "Divorce", "Doting", "Doting Husband Romance", "Doting Love", "Dragon", "Dragons", "Drama", "Dressmaker", "Duke", "Dungeon", "Ecchi", "Economics", "Educational", "Elderly Protagonist", "Elf", "Elves", "Emotional", "Emotional Abuse", "Emotional Conflict", "Emotional Drama", "Emotional Fantasy Romance", "Emotional Healing", "Emotional Manipulation", "Emotional Revenge", "Emotional Trauma", "Emperor", "End-of-Life Care", "Engagement-Breakup Story", "Engagement Annulment", "Engagement Breakup", "Engagement Cancellation", "Eroge", "Erotica", "Erotic Fantasy", "Escape", "Escape and Adventure", "Essay", "Exile", "Exorcism", "Explicit", "Explicit Content", "Fairies", "Fairy Magic", "Fake Bride", "Fake Engagement", "Fake Identity", "Fake Marriage", "Fake Relationship", "Fallen Nobility", "False Accusation", "False Saint", "Family", "Family Conflict", "Family Drama", "Family Politics", "Fantasy", "Fantasy Romance", "Farming, Food", "Fated Mates", "Female-oriented", "Female-oriented fantasy", "Female Empowerment", "Female Lead Fantasy", "Female Protagonist", "First Love", "Fluff", "Fluffy", "Food/Cooking", "Forbidden Love", "Forced Engagement", "Forced Proximity", "Forced Servitude", "Former Villain", "Found Family", "Friends-to-Lovers", "Friendship", "Frontier Development", "Frontier Life", "Full-Color", "Gag Humor", "Game", "Game Adaptation", "Game World", "Gaming", "Gaslighting", "Gender Bender", "Ghosts", "Gods", "Good-natured Protagonist", "Gothic Fantasy", "Gothic Feel", "Gothic Shoujo", "Gourmet", "Growth Fantasy", "Guild", "Guild Building", "Handsome Guy", "Handsome Men", "Happy Endings", "Happy Feelings", "Harem", "Harem Elements", "Healing", "Healing Fantasy", "Healing Romance", "Healing Story", "Heartbreak", "Heartwarming", "Heir Romance", "Hentai", "Hero", "Hero&#039;s Downfall", "Hidden Power", "High School", "Historical", "Historical Fantasy", "Holy Woman", "Horror", "Host Club Romance", "Hotel Setting", "Human Drama", "Identity Theft", "Illness", "Indie-style romance", "Infidelity", "Inner Palace", "Insensitive/Anhedonia", "Intrigue", "Isekai", "Isekai (Summoning)", "Isekai-style fantasy", "Isekai Fantasy", "istreatment", "Japanese-style fantasy", "Japanese-style Romance Fantasy", "Japanese Fantasy", "Japanese Folklore", "Japanese Setting", "Japanese Style", "Jealousy", "Jewelry", "Josei", "Josei Fantasy", "Josei Romance", "Kingdom Building", "Knight", "Knights", "Kunoichi / Female Ninja", "Kyoto", "Lab Life", "Light Novel", "Light Romance", "Love Comedy", "Love Triangle", "Magi", "Magic", "Magic Academy", "Magic Fantasy", "Magician", "Maid", "Making Friends", "Manga Adaptation", "Manipulation", "Marital Conflict", "Marriage", "Marriage Hunting", "Marriage Life", "Marriage of Convenience", "Married Couple", "Married Life Drama", "Married Life Romance", "Martial Arts", "Master-Servant", "Mature", "Mature (18+)", "Medical", "Medicine Seller", "Melodrama", "Memory Loss", "Mentor", "Military", "Military Fantasy", "Mind Reading", "Mistreatment", "Misunderstanding Comedy", "Misunderstanding Romance", "Misunderstandings", "Misunderstood Heroine", "Modern", "Modern Drama", "Modern Dungeon", "Modern Knowledge", "Modern Setting", "Monster Girl", "Monster Hunting", "Monster Taming", "Museums", "Music", "Mutual Crush", "Mutual Love", "Mutual Pining", "Mystery", "Neglect", "Neglected Protagonist", "Neglected Wife", "Newlywed", "Newlywed Romance", "Night-time", "Nobility", "Noble / Royal Drama", "Noble Drama", "Noble family", "Noble Lady", "Noble Lady Fantasy", "Noble Lady Romance", "Noble Romance", "Noble Society", "Noble society drama", "Noble Society Fantasy", "Noble society romance", "Noblewoman", "Non-Human", "Non-Human Races", "Nostalgia", "Obsession", "Obsessive Love", "Office", "Office Lady", "Office Love Story", "Office Romance", "Office Workers", "Office Workplace", "Omegaverse", "One-Shot", "Onmyouji", "Opposites Attract", "Organized Crime", "Otaku Culture", "Otaku Marriage", "Otherworld Fantasy", "Otome Game", "Otome Game Isekai", "Overlooked Protagonist", "Overpowered", "Overpowered Protagonist", "Overprotective Brother", "Overprotective Parent", "Parallel World", "Parenting", "Parody", "Pharmacist", "Pharmacology", "Political Drama", "Political Fantasy", "Political Intrigue", "Political Marriage", "Politics", "Positivity", "Possessive", "Possessive Love", "Poverty", "Power Awakening", "Powerful Protagonist", "Pregnancy", "Prince", "Promise", "Protagonists", "Psychic Powers", "Psychological", "Psychological Drama", "Psychological Romance", "Psychological Thriller", "Queer Character", "Real-Life", "Rebellion", "Redemption", "Redemption &amp; Comebacks", "Redemption Story", "Redemption Themes", "Regression", "Regret Romance", "Regret Story", "Reijou", "Reincarnated Protagonist", "Reincarnation", "Reincarnation elements", "Remarriage", "Rescue", "Rescue Romance", "Reunion", "Revenge", "Revenge and Comeuppance", "Revenge Drama", "Revenge Romance", "Revenge Thriller", "Reversal Love Comedy", "Rivals Romance", "Rivals to Lovers", "Rivals‑To‑Lovers", "Role Reversal", "Rom-Com", "Romance", "Romance Comedy", "Romantic Comedy", "Romantic Drama", "Romantic Fantasy", "Romcom", "Royal Court", "Royal Court Romance", "Royal Decree", "Royal Romance", "Royalty", "Sadistic", "Saint", "Saintess", "School", "School Fantasy", "School Life", "School Romance", "Sci-fi", "Science Fiction", "Second-Life", "Second Chance", "Second Chances", "Secret Identity", "Secret Power", "Secret Relationship", "Seinen", "Seinen action", "Seinen Manga", "Self-Discovery", "Self-Growth", "Self-Respect", "Serious", "Servant Life", "Sexless marriage", "Sexual Training", "Sheltered Heroine", "Shinobumaru", "Shojo", "Shonen", "Short Story", "Shota", "Shoujo", "Shoujo/Josei", "Shoujo Fantasy", "Shoujo Romance", "Shounen", "Sibling Bond", "Sibling Bonding", "Sibling Rivalry", "Single Life", "Sisters", "Slapstick", "Slavery", "Slice of Life", "Slice of Life Romance", "Slow-Burn", "Slow-Burn Love", "Slow Burn Romance", "Slow Life", "Smut", "Smut Anthology", "Social Class Difference", "Social Climbing", "Spicy", "Spin-off", "Spinoff", "Sports", "Spy", "Spy Romance", "Strategy", "Streaming", "Strong Female Lead", "Student-Teacher Dynamic", "Substitute", "Substitute Bride", "Summoning", "Supernatural", "Supernatural Drama", "Supernatural Fantasy", "Supernatural romance", "Super Strength", "Survival", "Suspense", "Sword &amp; Magic", "Taisho Era", "Taming", "Teacher-Student Dynamic", "Teen’s Love", "Territory Development", "Time Leap", "Time Loop", "Time Regression", "Time Reversal Drama", "Time Travel", "Time Travel (Death Regression)", "TL", "TL (Teens’ Love)", "TL Manga", "Tragedy", "Tragic Heroine", "Training/Practice", "Transformation Story", "Transported to Another World", "Trauma", "Tsuchi no Eichi", "Tsundere", "Tsundere Heroine", "Tsundere Male Lead", "Twins", "Tycoon", "Underdog", "Underdog Story", "Underdog to Overpowered", "Understated Protagonist", "Underworld", "Unique Skill Fantasy", "Unrequited Love", "Village Life", "Villainess", "Villainess-adjacent Fantasy", "Villainess-Style Romance", "Villainess Attempt", "Villainess Fantasy", "Villainess Reincarnation", "Villainess Romance", "Villainess Sister", "Violence", "Virgin Heroine", "Virgin Male Lead", "Wholesome", "Women&#039;s Manga", "Working Adults Romance", "Working Life", "Workplace", "Workplace Drama", "Workplace Fantasy", "Workplace Romance", "Yandere", "Yandere Love", "Yandere Romance", "Yokai", "Younger Lover", "Younger Male Lead", "Younger Top", "Young Lady", "Youth", "Youth Drama", "Youth Romance", "Yugyōji Tama", "Yuri"),
    ) {
        val value: String?
            get() = listOf<String?>(null, "98", "584", "146", "167", "401", "28", "335", "164", "517", "533", "16", "293", "68", "93", "18", "370", "109", "440", "427", "463", "88", "216", "535", "425", "502", "424", "30", "342", "530", "344", "119", "457", "60", "474", "99", "459", "526", "532", "391", "318", "478", "97", "501", "203", "272", "494", "524", "105", "490", "153", "491", "374", "562", "265", "409", "267", "470", "154", "347", "210", "211", "241", "392", "303", "466", "548", "413", "513", "469", "437", "247", "248", "50", "269", "276", "534", "544", "550", "310", "289", "460", "377", "225", "422", "434", "224", "282", "313", "393", "102", "364", "13", "343", "378", "435", "462", "473", "204", "327", "124", "320", "37", "183", "77", "404", "106", "372", "202", "468", "178", "221", "453", "362", "296", "174", "567", "168", "396", "143", "226", "219", "576", "152", "91", "103", "125", "496", "423", "117", "262", "181", "128", "542", "358", "61", "115", "326", "15", "421", "206", "110", "25", "410", "394", "454", "57", "537", "89", "481", "51", "40", "255", "149", "259", "278", "408", "159", "441", "349", "568", "497", "308", "196", "65", "271", "508", "547", "588", "127", "436", "257", "131", "180", "447", "565", "163", "70", "73", "217", "45", "451", "516", "54", "86", "161", "213", "6", "240", "418", "165", "475", "234", "341", "311", "411", "200", "438", "552", "428", "492", "500", "298", "509", "529", "220", "121", "104", "134", "464", "72", "514", "574", "585", "92", "184", "480", "26", "275", "581", "577", "390", "46", "253", "157", "337", "569", "485", "563", "551", "120", "42", "21", "306", "169", "246", "356", "274", "75", "141", "304", "268", "515", "369", "166", "426", "7", "252", "575", "78", "295", "258", "79", "467", "80", "223", "243", "549", "242", "543", "58", "386", "231", "305", "519", "244", "564", "338", "528", "541", "557", "52", "399", "8", "279", "266", "137", "570", "324", "48", "558", "71", "587", "489", "34", "49", "20", "31", "321", "339", "227", "55", "185", "554", "360", "129", "139", "172", "76", "170", "579", "251", "273", "483", "561", "9", "96", "495", "59", "205", "173", "486", "156", "301", "407", "520", "351", "333", "84", "389", "555", "297", "476", "499", "456", "299", "546", "503", "446", "100", "350", "199", "85", "24", "175", "189", "449", "482", "292", "448", "498", "309", "277", "116", "171", "317", "332", "346", "35", "222", "354", "229", "66", "560", "136", "566", "81", "140", "126", "212", "493", "82", "95", "405", "113", "138", "559", "101", "432", "416", "44", "477", "64", "352", "419", "573", "133", "415", "479", "506", "400", "444", "345", "523", "365", "357", "107", "56", "330", "192", "510", "145", "218", "359", "397", "214", "122", "249", "177", "232", "130", "237", "319", "381", "445", "47", "522", "193", "36", "288", "281", "238", "290", "384", "582", "363", "38", "239", "536", "148", "433", "87", "33", "511", "236", "302", "455", "194", "201", "230", "235", "284", "328", "10", "62", "195", "487", "264", "580", "114", "316", "521", "270", "63", "197", "228", "69", "484", "323", "29", "375", "14", "368", "280", "176", "43", "74", "325", "260", "27", "123", "488", "387", "383", "525", "545", "450", "132", "198", "430", "395", "429", "112", "182", "361", "11", "505", "287", "315", "22", "186", "414", "147", "442", "571", "155", "162", "19", "312", "118", "398", "108", "135", "17", "263", "388", "412", "402", "452", "215", "512", "531", "348", "431", "504", "90", "329", "578", "188", "385", "23", "254", "380", "245", "538", "111", "150", "336", "208", "586", "439", "144", "465", "507", "367", "233", "286", "158", "539", "589", "261", "540", "331", "191", "53", "340", "572", "458", "518", "420", "443", "283", "142", "461", "471", "322", "187", "472", "209", "355", "67", "417", "39", "256", "307", "41", "379", "285", "371", "190", "382", "366", "160", "179", "294", "314", "406", "83", "291", "334", "94", "151", "300", "353", "527", "373", "403", "207", "553", "556", "250", "376", "32", "583").getOrNull(state)
    }

    // Web form itself is single-genre (multi proven 404/ignored
    // 31 Dec 2026); complete fields added, genre stays Select
    // rather than a fake checklist.
    private class StatusFilter :
        eu.kanade.tachiyomi.source.model.Filter.Select<String>(
            "Status",
            arrayOf("All", "Ongoing", "Completed", "Dropped", "On Hold", "Soon"),
        ) {
        val value: String? get() = arrayOf(
            null, "ongoing", "completed", "droped", "onhold", "soon",
        )[state]
    }

    private class SortFilter :
        eu.kanade.tachiyomi.source.model.Filter.Select<String>(
            "Sort",
            arrayOf("Default", "Latest", "Oldest", "Popular", "Most Viewed", "Most Rated"),
        ) {
        val value: String? get() = arrayOf(
            null, "latest", "oldest", "popular", "most_viewed",
            "most_rated",
        )[state]
    }

    private class TypeFilter :
        eu.kanade.tachiyomi.source.model.Filter.Select<String>(
            "Type",
            arrayOf("All", "Manhwa", "Manhua", "Manga", "Comic", "Anthology"),
        ) {
        val value: String? get() = arrayOf(
            null, "manhwa", "manhua", "manga", "comic", "anthology",
        )[state]
    }

    private class MainGenreFilter :
        eu.kanade.tachiyomi.source.model.Filter.Select<String>(
            "Main Genre",
            arrayOf("All", "Romance", "Action", "Manga"),
        ) {
        val value: String? get() =
            arrayOf(null, "romance", "action", "manga")[state]
    }

    override fun getFilterList(): FilterList = FilterList(
        GenreFilter(), StatusFilter(), SortFilter(), TypeFilter(),
        MainGenreFilter(),
    )

    private fun selectedGenre(filters: FilterList): String? =
        filters.filterIsInstance<GenreFilter>().firstOrNull()?.value

    private suspend fun parseListing(
        url: String,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val document = fetchDocument(url)
        val cards = document.select("main#main-content [wire:key*=serie]")
            .ifEmpty { document.select("a[href*=/series/][title]") }
        val mangas = cards.mapNotNull { card ->
            if (card.isNovel()) return@mapNotNull null
            val link = card.selectFirst("a[href*=/series/]") ?: card
                .takeIf { it.tagName() == "a" } ?: return@mapNotNull null
            val title = link.attr("title").trim()
                .ifEmpty { link.attr("aria-label").substringBefore(" [").trim() }
                .ifEmpty { return@mapNotNull null }
            val path = link.attr("abs:href").removePrefix(baseUrl)
                .substringBefore('?')
            if (!path.startsWith("/series/")) return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = path
                // MED-8: cover fallback beyond img[alt$=' cover'],
                // lazy attrs and srcset included.
                manga.thumbnail_url = card.select("img")
                    .firstNotNullOfOrNull { img ->
                        listOf("data-src", "data-lazy-src", "src")
                            .firstNotNullOfOrNull { attr ->
                                img.absUrl(attr).takeIf {
                                    it.startsWith("http") &&
                                        "placeholder" !in it.lowercase()
                                }
                            } ?: img.attr("srcset").split(",")
                                .lastOrNull()?.trim()?.substringBefore(" ")
                                ?.let { resolveUrl(it) }
                    }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException("Tidak ada judul ditemukan / no titles — $url")
        }
        val hasNext = document.select("a[href]").any { a ->
            Regex("[?&]page=(\\d+)").find(a.attr("href"))
                ?.groupValues?.get(1)?.toIntOrNull() == page + 1
        }
        return MangasPage(mangas, mangas.isNotEmpty() && hasNext)
    }

    private fun Element.isNovel(): Boolean =
        select("[data-type=novel], [aria-label=novel]").isNotEmpty()

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val document = fetchDocument(baseUrl + manga.url)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = document.selectFirst("h1")?.text()?.trim()
                    ?.ifEmpty { null } ?: manga.title
                created.thumbnail_url = resolveUrl(
                    document.selectFirst("meta[property=og:image]")
                        ?.attr("content"),
                ) ?: manga.thumbnail_url
                created.author = document
                    .selectFirst("dt:contains(Author) + dd")?.text()?.trim()
                    ?.ifEmpty { null }
                created.artist = document
                    .selectFirst("dt:contains(Artist) + dd")?.text()?.trim()
                    ?.ifEmpty { null } ?: created.author
                created.status = when (
                    document.selectFirst("a[aria-label=Status]")?.text()
                        ?.trim()?.substringBefore(' ')?.lowercase()
                ) {
                    "ongoing" -> SManga.ONGOING
                    "completed" -> SManga.COMPLETED
                    "hiatus", "paused" -> SManga.ON_HIATUS
                    "dropped", "cancelled", "canceled" -> SManga.CANCELLED
                    else -> SManga.UNKNOWN
                }
                val genres = document
                    .select("div:has(>h1) a[href*=/genres/]")
                    .map { it.text().trim() }.filter { it.isNotEmpty() }
                created.genre = genres.distinct().joinToString()
                    .ifEmpty { null }
                created.description = document
                    .selectFirst("#expand_content p")?.text()?.trim()
                    ?.ifEmpty { null }
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            parseChapters(document)
        } else {
            chapters
        }
        // Gelombang 2: urutan chapter terbaru-dulu dipastikan,
        // tidak ikut urutan API/situs yang bisa ascending.
        return SMangaUpdate(
            details,
            chapterList.sortedWith(
                compareByDescending<SChapter> { it.chapter_number }
                    .thenByDescending { it.date_upload },
            ),
        )
    }

    private fun parseChapters(document: Document): List<SChapter> =
        document.select(
            "#chapters > :is(a, div)" +
                ":not(:has(.text-sm span:matches(Upcoming)))" +
                ":not(:has(img[alt~=Coin], img[src*=star-circle]))",
        ).mapNotNull { element ->
            val link = element.selectFirst("a[href*=/read/]")
                ?: return@mapNotNull null
            val path = link.attr("abs:href").removePrefix(baseUrl)
                .substringBefore('?')
            if (!path.startsWith("/read/")) return@mapNotNull null
            val chapterName = element.selectFirst(".text-sm")?.text()?.trim()
                ?.ifEmpty { null } ?: link.attr("aria-label").trim()
                .ifEmpty { return@mapNotNull null }
            SChapter.create().also { chapter ->
                chapter.url = path
                chapter.name = chapterName
                chapter.chapter_number = CHAPTER_NUMBER_REGEX
                    .find(chapterName)?.let { m ->
                        m.groupValues.getOrNull(1)?.toFloatOrNull()
                            ?: m.groupValues.getOrNull(2)?.toFloatOrNull()
                    } ?: -1f
                chapter.date_upload = element.selectFirst(".text-xs")
                    ?.text()?.let { parseRelativeDate(it) } ?: 0L
            }
        }.distinctBy { it.url }
            .sortedByDescending {
                if (it.chapter_number < 0f) Float.NEGATIVE_INFINITY
                else it.chapter_number
            }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val document = fetchDocument(url)
        val pagesJs = document.selectFirst("[x-data^=immersiveReader]")
            ?.attr("x-data")
            ?.substringAfter("JSON.parse('", "")
            ?.substringBefore("')")
        if (pagesJs.isNullOrEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "bab berbayar atau perlu login, buka di WebView: $url",
            )
        }
        val pagesJson = pagesJs
            .replace("\\u0022", "\"")
            .replace("\\u0026", "&")
            .replace("\\/", "/")
        val array = try {
            JSONArray(pagesJson)
        } catch (e: Exception) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — $url", e,
            )
        }
        val images = (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.optText("path")
                ?.replace("\\/", "/")?.let { resolveUrl(it) }
        }.distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "bab berbayar atau perlu login, buka di WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun resolveUrl(raw: String?): String? {
        val url = raw?.trim()?.ifEmpty { null } ?: return null
        return when {
            url.startsWith("http") -> url
            url.startsWith("//") -> "https:$url"
            url.startsWith("/") -> baseUrl + url
            else -> "$baseUrl/$url"
        }
    }

    private fun parseRelativeDate(text: String): Long {
        val match = RELATIVE_DATE_REGEX.find(text.trim().lowercase())
            ?: return 0L
        val amount = match.groupValues[1].toIntOrNull() ?: return 0L
        val calendar = Calendar.getInstance()
        when (match.groupValues[2]) {
            "m", "min", "mins", "minute", "minutes" ->
                calendar.add(Calendar.MINUTE, -amount)
            "h", "hr", "hrs", "hour", "hours" ->
                calendar.add(Calendar.HOUR_OF_DAY, -amount)
            "d", "day", "days" -> calendar.add(Calendar.DAY_OF_YEAR, -amount)
            "w", "wk", "wks", "week", "weeks" ->
                calendar.add(Calendar.WEEK_OF_YEAR, -amount)
            "mo", "mos", "month", "months" ->
                calendar.add(Calendar.MONTH, -amount)
            "y", "yr", "yrs", "year", "years" ->
                calendar.add(Calendar.YEAR, -amount)
            else -> return 0L
        }
        return calendar.timeInMillis
    }

    private suspend fun fetchDocument(url: String): Document = try {
        val html = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        Jsoup.parse(html, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private val CHAPTER_NUMBER_REGEX =
            """(?i)(?:chapter|episode|ep\.?|bab|ch\.?)\s*(\d+(?:\.\d+)?)|^\s*(\d+(?:\.\d+)?)\s*$""".toRegex()
        private val RELATIVE_DATE_REGEX =
            """(\d+)\s*(mo|mos|month|months|m|min|mins|minute|minutes|h|hr|hrs|hour|hours|d|day|days|w|wk|wks|week|weeks|y|yr|yrs|year|years)\s+ago"""
                .toRegex()
    }
}
