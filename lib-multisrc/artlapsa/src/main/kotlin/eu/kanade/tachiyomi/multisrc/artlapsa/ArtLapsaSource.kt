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
        // Checklist 31 Dec 2026: server genre satu saja,
        // jadi multi = gabungan/OR fetch /search per genre
        // (maks 12), filter lain ikut tiap fetch.
        val genres = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.values.orEmpty()
        val status = filters.filterIsInstance<StatusFilter>()
            .firstOrNull()?.value
        val sort = filters.filterIsInstance<SortFilter>()
            .firstOrNull()?.value
        val type = filters.filterIsInstance<TypeFilter>()
            .firstOrNull()?.value
        val mainGenre = filters.filterIsInstance<MainGenreFilter>()
            .firstOrNull()?.value
        if (query.isBlank() && genres.isEmpty() &&
            status == null && sort == null && type == null &&
            mainGenre == null
        ) {
            return getPopularManga(page)
        }
        if (genres.size > 12) {
            throw IOException(
                "Maksimal 12 genre sekaligus / max 12 genres",
            )
        }
        val targets: List<String?> =
            if (genres.isEmpty()) listOf(null) else genres
        val mangas = mutableListOf<SManga>()
        var hasNext = false
        for (genre in targets) {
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
                it.first + "=" +
                    URLEncoder.encode(it.second, "UTF-8")
            }
            val result = parseListing(
                "$baseUrl/search?$qs",
                page,
                emptyIsError = false,
            )
            mangas += result.mangas
            if (result.hasNextPage) hasNext = true
        }
        val deduped = mangas.distinctBy { it.url }
        return MangasPage(deduped, deduped.isNotEmpty() && hasNext)
    }

    // Genre numerik asli form /search (583 option).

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


    private class GenreGroup : CheckGroup(
        "Genre (gabungan)",
        listOf(
            "(Dynamics - Dom/Sub" to "98", "4-Koma" to "584", "Abuse" to "146",
            "Abused" to "167", "Academy" to "401", "Action" to "28",
            "Action Adventure" to "335", "Adaptation" to "164", "Adoption" to "517",
            "Adoptive Father" to "533", "Adult" to "16", "Adult Fantasy Romance" to "293",
            "Adult Life" to "68", "Adult Romance" to "93", "Adventure" to "18",
            "Adventure Fantasy" to "370", "Age Gap" to "109", "Aging" to "440",
            "Agriculture" to "427", "Alchemy" to "463", "Amnesia" to "88",
            "Animal Characteristics" to "216", "Animal Companion" to "535", "Animal Costume" to "425",
            "Animal Fantasy" to "502", "Animal Transformation (Cat)" to "424", "Anthology" to "30",
            "Anthology-Style Drama" to "342", "Antiheroine" to "530", "Apothecary" to "344",
            "Aristocracy" to "119", "Aristocratic Setting" to "457", "Arranged Marriage" to "60",
            "Artist" to "474", "Art School" to "99", "Assassin" to "459",
            "Ayakashi" to "526", "Baby" to "532", "Banished Heroine" to "391",
            "Banishment Fantasy" to "318", "Battle" to "478", "BDSM" to "97",
            "Beastfolk" to "501", "Beastman" to "203", "Beastman Romance" to "272",
            "Beastmen" to "494", "Beast Taming" to "524", "Betrayal" to "105",
            "BL (Boys&#039; Love)" to "490", "Body Double" to "153", "Boss/Secretary" to "491",
            "Broken Engagement" to "374", "Buddy" to "562", "Bullying" to "265",
            "Business" to "409", "Café / Restaurant Setting" to "267", "Camping" to "470",
            "Captivity" to "154", "Career Development" to "347", "Cat Boy" to "210",
            "Cats" to "211", "Celebrity" to "241", "Celebrity Romance" to "392",
            "CEO" to "303", "Character Growth" to "466", "Cheat" to "548",
            "Cheat Skills" to "413", "Cheerleading" to "513", "Chess" to "469",
            "Child Abuse" to "437", "Childcare" to "247", "Childhood" to "248",
            "Childhood Friends" to "50", "Childhood Friends Romance" to "269", "Childhood Promise" to "276",
            "Child Protagonist" to "534", "Chinese-Style" to "544", "Chinese Fantasy" to "550",
            "Cinderella-Style Fantasy" to "310", "Cinderella-style Romance" to "289", "Cinderella Fantasy" to "460",
            "Cinderella Story" to "377", "Clairvoyance" to "225", "Class Difference" to "422",
            "Classic Fantasy" to "434", "Co-habitation" to "224", "Cohabitation" to "282",
            "Cohabitation Romance" to "313", "Colleagues" to "393", "College Life" to "102",
            "Comedic" to "364", "Comedy" to "13", "Comeuppance" to "343",
            "Comeuppance Elements" to "378", "Coming-of-Age" to "435", "Commander" to "462",
            "Commerce" to "473", "Complete" to "204", "Confident Heroine" to "327",
            "Contemporary" to "124", "Contemporary Romance" to "320", "Contract marriage" to "37",
            "Contract Relationship" to "183", "Cooking" to "77", "Court Drama" to "404",
            "Court Intrigue" to "106", "Court Politics" to "372", "Coworkers" to "202",
            "Cozy Fantasy" to "468", "Crafting" to "178", "Craftsmanship" to "221",
            "Crime" to "453", "Cross-dressing" to "362", "Cross-Dressing Heroine" to "296",
            "Cross-Species Marriage" to "174", "Crossdressing" to "567", "Curse" to "168",
            "Cursed" to "396", "Cursed Knights" to "143", "Cursed Male Lead" to "226",
            "Cursed Nobleman" to "219", "Dark Fantasy" to "576", "Dark romance" to "152",
            "Dating Sim" to "91", "Death and Rebirth" to "103", "Debt" to "125",
            "Demons" to "496", "Detective" to "423", "Devoted love" to "117",
            "Devoted MLs" to "262", "Disguise" to "181", "Divorce" to "128",
            "Doting" to "542", "Doting Husband Romance" to "358", "Doting Love" to "61",
            "Dragon" to "115", "Dragons" to "326", "Drama" to "15",
            "Dressmaker" to "421", "Duke" to "206", "Dungeon" to "110",
            "Ecchi" to "25", "Economics" to "410", "Educational" to "394",
            "Elderly Protagonist" to "454", "Elf" to "57", "Elves" to "537",
            "Emotional" to "89", "Emotional Abuse" to "481", "Emotional Conflict" to "51",
            "Emotional Drama" to "40", "Emotional Fantasy Romance" to "255", "Emotional Healing" to "149",
            "Emotional Manipulation" to "259", "Emotional Revenge" to "278", "Emotional Trauma" to "408",
            "Emperor" to "159", "End-of-Life Care" to "441", "Engagement-Breakup Story" to "349",
            "Engagement Annulment" to "568", "Engagement Breakup" to "497", "Engagement Cancellation" to "308",
            "Eroge" to "196", "Erotica" to "65", "Erotic Fantasy" to "271",
            "Escape" to "508", "Escape and Adventure" to "547", "Essay" to "588",
            "Exile" to "127", "Exorcism" to "436", "Explicit" to "257",
            "Explicit Content" to "131", "Fairies" to "180", "Fairy Magic" to "447",
            "Fake Bride" to "565", "Fake Engagement" to "163", "Fake Identity" to "70",
            "Fake Marriage" to "73", "Fake Relationship" to "217", "Fallen Nobility" to "45",
            "False Accusation" to "451", "False Saint" to "516", "Family" to "54",
            "Family Conflict" to "86", "Family Drama" to "161", "Family Politics" to "213",
            "Fantasy" to "6", "Fantasy Romance" to "240", "Farming, Food" to "418",
            "Fated Mates" to "165", "Female-oriented" to "475", "Female-oriented fantasy" to "234",
            "Female Empowerment" to "341", "Female Lead Fantasy" to "311", "Female Protagonist" to "411",
            "First Love" to "200", "Fluff" to "438", "Fluffy" to "552",
            "Food/Cooking" to "428", "Forbidden Love" to "492", "Forced Engagement" to "500",
            "Forced Proximity" to "298", "Forced Servitude" to "509", "Former Villain" to "529",
            "Found Family" to "220", "Friends-to-Lovers" to "121", "Friendship" to "104",
            "Frontier Development" to "134", "Frontier Life" to "464", "Full-Color" to "72",
            "Gag Humor" to "514", "Game" to "574", "Game Adaptation" to "585",
            "Game World" to "92", "Gaming" to "184", "Gaslighting" to "480",
            "Gender Bender" to "26", "Ghosts" to "275", "Gods" to "581",
            "Good-natured Protagonist" to "577", "Gothic Fantasy" to "390", "Gothic Feel" to "46",
            "Gothic Shoujo" to "253", "Gourmet" to "157", "Growth Fantasy" to "337",
            "Guild" to "569", "Guild Building" to "485", "Handsome Guy" to "563",
            "Handsome Men" to "551", "Happy Endings" to "120", "Happy Feelings" to "42",
            "Harem" to "21", "Harem Elements" to "306", "Healing" to "169",
            "Healing Fantasy" to "246", "Healing Romance" to "356", "Healing Story" to "274",
            "Heartbreak" to "75", "Heartwarming" to "141", "Heir Romance" to "304",
            "Hentai" to "268", "Hero" to "515", "Hero&#039;s Downfall" to "369",
            "Hidden Power" to "166", "High School" to "426", "Historical" to "7",
            "Historical Fantasy" to "252", "Holy Woman" to "575", "Horror" to "78",
            "Host Club Romance" to "295", "Hotel Setting" to "258", "Human Drama" to "79",
            "Identity Theft" to "467", "Illness" to "80", "Indie-style romance" to "223",
            "Infidelity" to "243", "Inner Palace" to "549", "Insensitive/Anhedonia" to "242",
            "Intrigue" to "543", "Isekai" to "58", "Isekai (Summoning)" to "386",
            "Isekai-style fantasy" to "231", "Isekai Fantasy" to "305", "istreatment" to "519",
            "Japanese-style fantasy" to "244", "Japanese-style Romance Fantasy" to "564", "Japanese Fantasy" to "338",
            "Japanese Folklore" to "528", "Japanese Setting" to "541", "Japanese Style" to "557",
            "Jealousy" to "52", "Jewelry" to "399", "Josei" to "8",
            "Josei Fantasy" to "279", "Josei Romance" to "266", "Kingdom Building" to "137",
            "Knight" to "570", "Knights" to "324", "Kunoichi / Female Ninja" to "48",
            "Kyoto" to "558", "Lab Life" to "71", "Light Novel" to "587",
            "Light Romance" to "489", "Love Comedy" to "34", "Love Triangle" to "49",
            "Magi" to "20", "Magic" to "31", "Magic Academy" to "321",
            "Magic Fantasy" to "339", "Magician" to "227", "Maid" to "55",
            "Making Friends" to "185", "Manga Adaptation" to "554", "Manipulation" to "360",
            "Marital Conflict" to "129", "Marriage" to "139", "Marriage Hunting" to "172",
            "Marriage Life" to "76", "Marriage of Convenience" to "170", "Married Couple" to "579",
            "Married Life Drama" to "251", "Married Life Romance" to "273", "Martial Arts" to "483",
            "Master-Servant" to "561", "Mature" to "9", "Mature (18+)" to "96",
            "Medical" to "495", "Medicine Seller" to "59", "Melodrama" to "205",
            "Memory Loss" to "173", "Mentor" to "486", "Military" to "156",
            "Military Fantasy" to "301", "Mind Reading" to "407", "Mistreatment" to "520",
            "Misunderstanding Comedy" to "351", "Misunderstanding Romance" to "333", "Misunderstandings" to "84",
            "Misunderstood Heroine" to "389", "Modern" to "555", "Modern Drama" to "297",
            "Modern Dungeon" to "476", "Modern Knowledge" to "499", "Modern Setting" to "456",
            "Monster Girl" to "299", "Monster Hunting" to "546", "Monster Taming" to "503",
            "Museums" to "446", "Music" to "100", "Mutual Crush" to "350",
            "Mutual Love" to "199", "Mutual Pining" to "85", "Mystery" to "24",
            "Neglect" to "175", "Neglected Protagonist" to "189", "Neglected Wife" to "449",
            "Newlywed" to "482", "Newlywed Romance" to "292", "Night-time" to "448",
            "Nobility" to "498", "Noble / Royal Drama" to "309", "Noble Drama" to "277",
            "Noble family" to "116", "Noble Lady" to "171", "Noble Lady Fantasy" to "317",
            "Noble Lady Romance" to "332", "Noble Romance" to "346", "Noble Society" to "35",
            "Noble society drama" to "222", "Noble Society Fantasy" to "354", "Noble society romance" to "229",
            "Noblewoman" to "66", "Non-Human" to "560", "Non-Human Races" to "136",
            "Nostalgia" to "566", "Obsession" to "81", "Obsessive Love" to "140",
            "Office" to "126", "Office Lady" to "212", "Office Love Story" to "493",
            "Office Romance" to "82", "Office Workers" to "95", "Office Workplace" to "405",
            "Omegaverse" to "113", "One-Shot" to "138", "Onmyouji" to "559",
            "Opposites Attract" to "101", "Organized Crime" to "432", "Otaku Culture" to "416",
            "Otaku Marriage" to "44", "Otherworld Fantasy" to "477", "Otome Game" to "64",
            "Otome Game Isekai" to "352", "Overlooked Protagonist" to "419", "Overpowered" to "573",
            "Overpowered Protagonist" to "133", "Overprotective Brother" to "415", "Overprotective Parent" to "479",
            "Parallel World" to "506", "Parenting" to "400", "Parody" to "444",
            "Pharmacist" to "345", "Pharmacology" to "523", "Political Drama" to "365",
            "Political Fantasy" to "357", "Political Intrigue" to "107", "Political Marriage" to "56",
            "Politics" to "330", "Positivity" to "192", "Possessive" to "510",
            "Possessive Love" to "145", "Poverty" to "218", "Power Awakening" to "359",
            "Powerful Protagonist" to "397", "Pregnancy" to "214", "Prince" to "122",
            "Promise" to "249", "Protagonists" to "177", "Psychic Powers" to "232",
            "Psychological" to "130", "Psychological Drama" to "237", "Psychological Romance" to "319",
            "Psychological Thriller" to "381", "Queer Character" to "445", "Real-Life" to "47",
            "Rebellion" to "522", "Redemption" to "193", "Redemption &amp; Comebacks" to "36",
            "Redemption Story" to "288", "Redemption Themes" to "281", "Regression" to "238",
            "Regret Romance" to "290", "Regret Story" to "384", "Reijou" to "582",
            "Reincarnated Protagonist" to "363", "Reincarnation" to "38", "Reincarnation elements" to "239",
            "Remarriage" to "536", "Rescue" to "148", "Rescue Romance" to "433",
            "Reunion" to "87", "Revenge" to "33", "Revenge and Comeuppance" to "511",
            "Revenge Drama" to "236", "Revenge Romance" to "302", "Revenge Thriller" to "455",
            "Reversal Love Comedy" to "194", "Rivals Romance" to "201", "Rivals to Lovers" to "230",
            "Rivals‑To‑Lovers" to "235", "Role Reversal" to "284", "Rom-Com" to "328",
            "Romance" to "10", "Romance Comedy" to "62", "Romantic Comedy" to "195",
            "Romantic Drama" to "487", "Romantic Fantasy" to "264", "Romcom" to "580",
            "Royal Court" to "114", "Royal Court Romance" to "316", "Royal Decree" to "521",
            "Royal Romance" to "270", "Royalty" to "63", "Sadistic" to "197",
            "Saint" to "228", "Saintess" to "69", "School" to "484",
            "School Fantasy" to "323", "School Life" to "29", "School Romance" to "375",
            "Sci-fi" to "14", "Science Fiction" to "368", "Second-Life" to "280",
            "Second Chance" to "176", "Second Chances" to "43", "Secret Identity" to "74",
            "Secret Power" to "325", "Secret Relationship" to "260", "Seinen" to "27",
            "Seinen action" to "123", "Seinen Manga" to "488", "Self-Discovery" to "387",
            "Self-Growth" to "383", "Self-Respect" to "525", "Serious" to "545",
            "Servant Life" to "450", "Sexless marriage" to "132", "Sexual Training" to "198",
            "Sheltered Heroine" to "430", "Shinobumaru" to "395", "Shojo" to "429",
            "Shonen" to "112", "Short Story" to "182", "Shota" to "361",
            "Shoujo" to "11", "Shoujo/Josei" to "505", "Shoujo Fantasy" to "287",
            "Shoujo Romance" to "315", "Shounen" to "22", "Sibling Bond" to "186",
            "Sibling Bonding" to "414", "Sibling Rivalry" to "147", "Single Life" to "442",
            "Sisters" to "571", "Slapstick" to "155", "Slavery" to "162",
            "Slice of Life" to "19", "Slice of Life Romance" to "312", "Slow-Burn" to "118",
            "Slow-Burn Love" to "398", "Slow Burn Romance" to "108", "Slow Life" to "135",
            "Smut" to "17", "Smut Anthology" to "263", "Social Class Difference" to "388",
            "Social Climbing" to "412", "Spicy" to "402", "Spin-off" to "452",
            "Spinoff" to "215", "Sports" to "512", "Spy" to "531",
            "Spy Romance" to "348", "Strategy" to "431", "Streaming" to "504",
            "Strong Female Lead" to "90", "Student-Teacher Dynamic" to "329", "Substitute" to "578",
            "Substitute Bride" to "188", "Summoning" to "385", "Supernatural" to "23",
            "Supernatural Drama" to "254", "Supernatural Fantasy" to "380", "Supernatural romance" to "245",
            "Super Strength" to "538", "Survival" to "111", "Suspense" to "150",
            "Sword &amp; Magic" to "336", "Taisho Era" to "208", "Taming" to "586",
            "Teacher-Student Dynamic" to "439", "Teen’s Love" to "144", "Territory Development" to "465",
            "Time Leap" to "507", "Time Loop" to "367", "Time Regression" to "233",
            "Time Reversal Drama" to "286", "Time Travel" to "158", "Time Travel (Death Regression)" to "539",
            "TL" to "589", "TL (Teens’ Love)" to "261", "TL Manga" to "540",
            "Tragedy" to "331", "Tragic Heroine" to "191", "Training/Practice" to "53",
            "Transformation Story" to "340", "Transported to Another World" to "572", "Trauma" to "458",
            "Tsuchi no Eichi" to "518", "Tsundere" to "420", "Tsundere Heroine" to "443",
            "Tsundere Male Lead" to "283", "Twins" to "142", "Tycoon" to "461",
            "Underdog" to "471", "Underdog Story" to "322", "Underdog to Overpowered" to "187",
            "Understated Protagonist" to "472", "Underworld" to "209", "Unique Skill Fantasy" to "355",
            "Unrequited Love" to "67", "Village Life" to "417", "Villainess" to "39",
            "Villainess-adjacent Fantasy" to "256", "Villainess-Style Romance" to "307", "Villainess Attempt" to "41",
            "Villainess Fantasy" to "379", "Villainess Reincarnation" to "285", "Villainess Romance" to "371",
            "Villainess Sister" to "190", "Violence" to "382", "Virgin Heroine" to "366",
            "Virgin Male Lead" to "160", "Wholesome" to "179", "Women&#039;s Manga" to "294",
            "Working Adults Romance" to "314", "Working Life" to "406", "Workplace" to "83",
            "Workplace Drama" to "291", "Workplace Fantasy" to "334", "Workplace Romance" to "94",
            "Yandere" to "151", "Yandere Love" to "300", "Yandere Romance" to "353",
            "Yokai" to "527", "Younger Lover" to "373", "Younger Male Lead" to "403",
            "Younger Top" to "207", "Young Lady" to "553", "Youth" to "556",
            "Youth Drama" to "250", "Youth Romance" to "376", "Yugyōji Tama" to "32",
            "Yuri" to "583",
        ),
    )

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
        eu.kanade.tachiyomi.source.model.Filter.Header(
            "Genre tercentang digabung (OR); form situs " +
                "satu genre saja (multi server 404/diabaikan, " +
                "terbukti 31 Dec 2026)",
        ),
        GenreGroup(), StatusFilter(), SortFilter(), TypeFilter(),
        MainGenreFilter(),
    )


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
