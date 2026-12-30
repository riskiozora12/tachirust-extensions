package eu.kanade.tachiyomi.extension.id.bacakomikpicstr

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.multisrc.hostlock.optText

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * BacaKomik.pics, WordPress custom (hello-elementor), live-tested 27 Dec 2026
 * via public WP REST:
 *  - GET /wp-json/wp/v2/komik_series?per_page=30&page=N&orderby=modified&_embed=wp:featuredmedia
 *  - search: same endpoint with &search=
 *  - popular: /komik-populer/ HTML cards a.card (REST has no view ordering)
 *  - chapters: /wp-json/wp/v2/komik_chapter?search={title}, slug is
 *    {seriesSlug}-chapter-N; reader images are in chapter content.rendered.
 * Own extension + site logo icon.
 */
class BacaKomikPics : HttpSource() {
    init { HostLock.verify() }

    override val name = "BacaKomik.pics"
    override val baseUrl = "https://bacakomik.pics"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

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
        "Genre",
        listOf(
            "192.2k nakadashi" to "793", "3D" to "28", "Absurd" to "377",
            "Acting" to "688", "Action" to "45", "Adik Kakak" to "247",
            "Adult" to "3", "Adventure" to "49", "Age Gap" to "296",
            "Age Progression" to "409", "Age Regression" to "553", "Ahegao" to "50",
            "AI Art" to "477", "AI Generated" to "122", "Alcohol" to "503",
            "Aliens" to "665", "America" to "526", "Amnesia" to "676",
            "Anal" to "82", "Anal Impregnation" to "788", "Anal Intercourse" to "402",
            "Anecdote" to "666", "Animal Characteristics" to "546", "Animal Hybrid" to "694",
            "Animal Transformation" to "597", "Animal Urges" to "598", "Animated" to "569",
            "Anime" to "465", "Anorexia" to "263", "Anthologies" to "667",
            "anthology" to "797", "Apartment Life" to "523", "Apparel Bukkake" to "736",
            "Apron" to "183", "Aristocracy" to "627", "Armpit" to "730",
            "Armpit Fetish" to "748", "Armpit Fuck" to "418", "Armpit Licking" to "555",
            "Armpit Licking Sumata" to "759", "Arranged Marriage" to "648", "Art School" to "681",
            "artbook" to "780", "artistcg" to "776", "Asphyxiation / Smothering" to "550",
            "Assjob" to "269", "Aunt" to "114", "Autofellatio" to "572",
            "Average Guy" to "324", "Axed" to "646", "Bad Boy" to "567",
            "Bad Man" to "504", "Bald" to "194", "Ball Sucking" to "557",
            "Bandages" to "411", "Bar" to "524", "Based On A Novel" to "622",
            "Based on a Web Novel" to "628", "Based on Another Work" to "629", "Bathhouse" to "683",
            "bathing room" to "796", "BBM" to "276", "BBM / Fat Guy" to "378",
            "BBW" to "163", "BBW / Chubby / Fat Woman" to "471", "BDSM" to "145",
            "Beach" to "499", "Beauty Mark" to "273", "Beautymark" to "214",
            "Bender" to "186", "Bestiality" to "256", "Betrayal" to "579",
            "Big Areolae" to "206", "Big Ass" to "85", "big balls" to "770",
            "Big Breas" to "232", "Big Breast" to "74", "Big Breasts" to "229",
            "Big Cock" to "224", "Big Lips" to "588", "Big Nipples" to "577",
            "Big Penis" to "89", "Big Tits" to "669", "Bigbreast" to "215",
            "Bike Shorts" to "155", "Bikini" to "95", "Billiards" to "601",
            "Birth" to "326", "Bisexua" to "803", "Bisexual" to "57",
            "BL" to "93", "Blackmail" to "34", "Blindfold" to "174",
            "Blonde Gal" to "297", "Bloomers" to "218", "Blowjob" to "75",
            "Blowjob Face" to "419", "Blowjob MILF" to "607", "Body Modification" to "330",
            "Body Swap" to "171", "Body Swapping" to "638", "Body Writing" to "731",
            "Bodystocking" to "635", "Bodysuit" to "261", "bon" to "664",
            "Bondage" to "51", "Booty" to "187", "Borderline H" to "649",
            "Boss-Employee Relationship" to "521", "Bowjob" to "264", "Breast Expansion" to "254",
            "Breast Feeding" to "172", "Bride" to "581", "Brothel" to "715",
            "Brutal Sex" to "225", "Bukkake" to "426", "Bully" to "384",
            "Bullying" to "451", "Bunny Girl" to "428", "Burping" to "754",
            "Business Suit" to "132", "Busty" to "188", "Cafe" to "599",
            "Camping" to "485", "Cartoon" to "467", "Catgirl" to "541",
            "Celeb" to "689", "Centaurs" to "695", "CEOs" to "603",
            "Cervix Penetration" to "468", "Chastity Belt" to "644", "Cheaters" to "480",
            "Cheating" to "35", "Chikan" to "403", "Childhood Friend" to "288",
            "Childhood Friend/Female Friend" to "291", "Childhood Friends" to "306", "Childhood Promise" to "663",
            "Chinese Dress" to "583", "chloroform" to "805", "Christmas" to "332",
            "Christmas / Xmas" to "457", "Chubby" to "455", "Classic Manga" to "631",
            "classroom" to "784", "Clit Stimulation" to "391", "Closed Eye" to "616",
            "closed eyes" to "772", "Clothed Female Nude Male" to "743", "clothed male nude female" to "768",
            "Clothed Paizuri" to "278", "Cohabitation" to "307", "Collar" to "90",
            "Collar / Choker" to "536", "Collection of Stories" to "354", "College" to "486",
            "Comedy" to "7", "Comic" to "558", "Comics" to "684",
            "Coming of Age" to "706", "Compilation" to "421", "Condom" to "105",
            "Contemporary Fantasy" to "670", "Contract Lovers" to "623", "Convenience Store" to "385",
            "Cooking" to "542", "Corruption" to "732", "Cosplay" to "252",
            "Cosplaying" to "420", "Costume" to "443", "Cougar" to "345",
            "Countryside" to "346", "Cousin" to "180", "Cowgirl" to "371",
            "Cowman" to "589", "Coworkers" to "343", "Cows" to "609",
            "Crazy Women" to "478", "Creampie" to "268", "Crime" to "654",
            "Criminals" to "699", "Crossdressing" to "52", "Crotch Tattoo" to "392",
            "Crush" to "325", "Crying" to "370", "Cum Swap" to "262",
            "Cumflation" to "606", "Cunnilingus" to "43", "Dancing" to "525",
            "Dark Comedy" to "700", "Dark Nipples" to "321", "Dark Skin" to "118",
            "Daughter" to "83", "Daughter Father" to "801", "Deal with the Devil" to "636",
            "Death of a Loved One" to "336", "Debt" to "690", "Decensored" to "275",
            "Deepthroat" to "189", "Defloration" to "54", "Delicious Milfs" to "604",
            "Delinquents" to "656", "Delivery" to "605", "Demon Fingering" to "238",
            "Demon Girl" to "193", "Demon Girl / Succubus" to "511", "Demon King" to "630",
            "Demons" to "474", "Desert" to "491", "Detectives" to "655",
            "Dickgirl on Female" to "366", "Dickgirl On Male" to "494", "Dildo" to "197",
            "DILF" to "154", "Domination" to "495", "Double Penetration" to "119",
            "Double Vaginal" to "739", "Doujin" to "33", "Doujinsh" to "810",
            "Doujinshi" to "15", "Drama" to "19", "Drama / Fantasy / Romance" to "458",
            "Drama Mature" to "446", "Drugs" to "131", "Drunk" to "107",
            "Dysfunctional Families" to "543", "Ecchi" to "20", "Elf" to "165",
            "Elves" to "720", "Emotional Abuse" to "460", "Emotionless" to "290",
            "Emotionless Sex" to "195", "Emotionless Sexx" to "236", "Enema" to "658",
            "Europe" to "508", "Exhibitionism" to "53", "Explicit Sex" to "308",
            "Exposed Clothing" to "259", "extraneous ads" to "799", "Eye-covering Bang" to "612",
            "Eyemask" to "437", "Facesitting" to "257", "Facial Hair" to "415",
            "Family" to "333", "Family Trip" to "492", "Fantasi" to "246",
            "Fantasy" to "56", "Fantasy World" to "671", "Far East" to "650",
            "Farting" to "552", "Fat Guy" to "611", "Fat Woman" to "456",
            "Fated Lovers" to "672", "Father" to "329", "Father-Daughter Relationship" to "802",
            "Females Only" to "181", "Femdom" to "40", "Feminization" to "544",
            "Fetish" to "314", "FFF Threesome" to "520", "FFM Threesome" to "379",
            "FFT Threesome" to "507", "Filming" to "87", "Fingering" to "65",
            "First Love" to "339", "First Person Perspective" to "578", "First Time" to "496",
            "Fishing" to "487", "Fishnets" to "545", "Fisting" to "643",
            "Focus Anal" to "659", "focus blowjob" to "792", "Foot Licking" to "574",
            "Football" to "376", "Footjob" to "86", "Forbidden Love" to "363",
            "Forced" to "452", "Forest" to "488", "Fox Girl" to "397",
            "Freckles" to "459", "Friends" to "309", "Friends To Lover" to "322",
            "Friendzone" to "517", "Frustrated" to "661", "full censorship" to "769",
            "Full Color" to "69", "Fundoshi" to "617", "Furry" to "199",
            "Futanari" to "156", "Futanarization" to "367", "Fxckbuddy" to "340",
            "Gag" to "357", "Gal" to "266", "Gambling" to "602",
            "Game" to "32", "Game World" to "315", "Gamer" to "316",
            "Gangbang" to "227", "Gaping" to "424", "Garter Belt" to "76",
            "Gende Bender" to "234", "Gender Bender" to "64", "Gender Change" to "169",
            "Genital Piercing" to "435", "Genre(s) Ahegao" to "614", "Ghost" to "235",
            "Ghosts" to "349", "giantess" to "767", "GL" to "445",
            "Glasses" to "77", "Global Release" to "351", "Glory Hole" to "466",
            "Gloves" to "358", "Goblin" to "408", "Gokkun" to "745",
            "Gore" to "10", "Grand Daughter" to "331", "Grandmother" to "436",
            "Granny" to "303", "Group" to "78", "Group Play" to "347",
            "Group Sex" to "348", "Guns" to "701", "Guro" to "327",
            "Gyaru" to "157", "Gyaru-OH" to "473", "Gym" to "337",
            "gymshorts" to "778", "Hair Buns" to "647", "Hairy" to "177",
            "Hairy Armpit" to "740", "hairy armpits" to "795", "halo" to "774",
            "Hand to Hand Combat" to "702", "Handjob" to "73", "Handjob/Paizuri" to "298",
            "Hardcore" to "386", "Hardsex" to "249", "Harem" to "18",
            "Harness" to "433", "Heart Pupils" to "747", "Heartwarming" to "713",
            "Heavy Erotica" to "502", "hegao" to "794", "Hentai" to "216",
            "Hidden Sex" to "393", "High Heels" to "632", "High Stakes Games" to "568",
            "Hijab" to "4", "Historical" to "135", "Hometown Adventures" to "481",
            "hood" to "783", "Horns" to "166", "Horror" to "72",
            "Horse Girl" to "532", "Hot Girls" to "489", "Hot Pants" to "738",
            "Hotels and Inns" to "527", "HouseWife" to "305", "Huge Ass" to "744",
            "Huge Breast" to "158", "Huge Breasts" to "258", "Huge Penis" to "422",
            "Human Cattle" to "580", "Human Pets" to "600", "Humiliating" to "497",
            "Humiliation" to "141", "i" to "741", "i Big Breasts" to "811",
            "i Filming" to "752", "Idol" to "746", "ig Breasts" to "284",
            "Image CG" to "88", "Image Set" to "432", "Impregnation" to "123",
            "Incest" to "506", "Independence Day" to "518", "Infidelity" to "334",
            "infirmary" to "818", "Inflation" to "639", "Inseki" to "42",
            "Intercourse" to "427", "Interracial" to "287", "Interspecies Relationship" to "696",
            "Inverted Nipples" to "112", "Invisible" to "201", "Isekai" to "191",
            "Isolated Society" to "697", "Japanese" to "500", "Japanese Webtoon" to "444",
            "Japanese Webtoons" to "534", "Josei" to "67", "k multiple orgasms" to "808",
            "Kemomimi" to "59", "Kemonomimi" to "394", "Kemonomimi / Animal Ears" to "576",
            "Kidnapping" to "677", "Kimono" to "162", "Kissing" to "274",
            "kodomo doushi" to "761", "kodomo only" to "762", "Komik Indo" to "31",
            "Kunoichi" to "613", "l Oyakodon" to "804", "lact" to "756",
            "Lactation" to "159", "large insertions" to "800", "latex" to "816",
            "Leash" to "441", "Leg Lock" to "283", "legjob" to "809",
            "Leotard" to "60", "Lesbi" to "25", "Lewd" to "498",
            "Lifestyle Change" to "509", "Lingerie" to "79", "Living Together" to "310",
            "Locked Up" to "678", "Loli" to "657", "Lolicon" to "318",
            "Lolipai" to "210", "Loneliness" to "512", "long tongue" to "771",
            "Love Confession" to "522", "Love Hate" to "364", "Love Triangle" to "311",
            "Low Lolicon" to "540", "Low Shotacon" to "556", "low smegma" to "790",
            "Mafia" to "725", "Magic" to "479", "magical girl" to "785",
            "Mahiro Oyama" to "368", "Maid" to "130", "Maids" to "707",
            "Makeup" to "554", "Males Only" to "244", "Manga" to "226",
            "Manhwa" to "209", "Manipulative" to "365", "Marriage" to "490",
            "Married" to "510", "Married Life" to "461", "Married Woman" to "285",
            "Martial Art" to "175", "Martial Arts" to "208", "Masked Face" to "407",
            "Massage" to "513", "Master-Servant Relationship" to "624", "Masturbation" to "61",
            "Mature" to "21", "Mature Romance" to "724", "Medical" to "584",
            "Mercenaries" to "721", "Mesuiki" to "170", "Mihari Oyama" to "369",
            "Miko" to "300", "MILF" to "27", "MILF Muscle" to "281",
            "Military" to "729", "Milking" to "640", "Mind Break" to "134",
            "Mind Control" to "117", "Mind Games" to "562", "miniguy" to "764",
            "Minotaur" to "590", "Mistery" to "29", "MMF" to "505",
            "MMF Threesome" to "373", "Mom And Son" to "239", "Monster" to "167",
            "Monster Girl" to "204", "Monster Girls" to "475", "Monsters" to "722",
            "Moral Degeneration" to "401", "Mosaic Censorship" to "271", "Mother" to "113",
            "Mother Role" to "304", "Mother-Daughter" to "621", "Mother-Son" to "549",
            "Motion" to "570", "Mouth Mask" to "812", "Mouthmask" to "438",
            "Multi-Girls" to "757", "Multi-work Serie" to "219", "Multi-work Series" to "213",
            "MultiMouth Blowjob" to "359", "Multiple Orgasms" to "390", "multiple pairings" to "814",
            "Multiple Paizuri" to "440", "Multiple Rounds" to "292", "Muscle" to "120",
            "Music" to "680", "Mystery" to "192", "Nakadash" to "751",
            "Nakadashi" to "36", "Navel Fuck" to "758", "Necro" to "152",
            "Neighbors" to "615", "Nephew" to "382", "Netorare" to "217",
            "Netorase" to "372", "Netori" to "211", "Niece" to "115",
            "Nipple Birth" to "642", "Nipple Fuck" to "160", "Nipple Piercing" to "429",
            "Nipple Stimulation" to "374", "No Penetration" to "735", "No Text" to "111",
            "Nobility" to "563", "Nonhuman" to "651", "Novel" to "531",
            "NTR" to "12", "Nudity" to "312", "Nun" to "593",
            "Nurse" to "196", "Obsessive Love" to "652", "OEL" to "482",
            "Office" to "352", "oil" to "806", "Old Lady" to "472",
            "Old Man" to "147", "Older Woman" to "302", "On Campus" to "323",
            "One Shot" to "528", "One-Night Stand" to "708", "Onsen" to "389",
            "oppai loli" to "779", "Opposites Attract" to "353", "Orc" to "685",
            "orgasm denial" to "791", "Orgy" to "470", "Orphans" to "637",
            "Otaku Culture" to "668", "Outcast" to "653", "Outdoors" to "515",
            "Oyakodon" to "84", "Painted Nails" to "575", "Paizuri" to "44",
            "Panty Shots" to "714", "Pantyhose" to "106", "Parody" to "14",
            "Part Timer" to "387", "Party" to "519", "Past Memories" to "673",
            "pasties" to "817", "Person in a Strange World" to "533", "Pet Play" to "716",
            "Petite" to "361", "Phone Sex" to "737", "Physical Abuse" to "516",
            "Physical Fitness" to "514", "Piercing" to "430", "Pig Man" to "582",
            "Piss Drinking" to "753", "Pixie Cut" to "380", "Play or Die" to "679",
            "Playboys" to "709", "Police" to "476", "Ponytail" to "207",
            "Possession" to "223", "Possessive Lovers" to "691", "Pregnan" to "250",
            "Pregnancy" to "733", "Pregnant" to "68", "Pretty Boy" to "710",
            "Prison" to "703", "Prolapse" to "641", "Prostitute" to "619",
            "Prostitution" to "55", "Psychological" to "46", "Psychopaths" to "626",
            "Pubic Hair" to "529", "Public" to "91", "Public Sex" to "355",
            "public use" to "813", "R*pe" to "462", "randoseru" to "775",
            "rape" to "781", "Raw Sex" to "293", "Red Light" to "717",
            "Reincarnation" to "571", "Remake" to "483", "Restaurants" to "682",
            "Revenge" to "260", "Reverse" to "819", "Reverse Harem" to "341",
            "Reverse Prostitution" to "299", "Rimjob" to "142", "Rivalries" to "317",
            "Robot" to "469", "Romance" to "22", "Romantic" to "230",
            "Roommates" to "692", "Rough" to "453", "rough translation" to "760",
            "Royalty" to "564", "Ryona" to "551", "Sadistic" to "328",
            "sagging breasts" to "773", "Salaryman" to "362", "scanmark" to "763",
            "Scar" to "594", "Scat" to "245", "School" to "242",
            "School Girl" to "749", "school gym uniform" to "777", "School Life" to "26",
            "School Uniform" to "121", "Schoolboy Uniform" to "270", "Schoolgirl" to "267",
            "Schoolgirl Uniform" to "279", "Sci-fi" to "203", "Secret Affair" to "286",
            "Secret Identity" to "711", "Secret Relationship" to "538", "Seduction" to "294",
            "Seinen" to "17", "Sex Adventure" to "127", "Sex Toy" to "704",
            "Sex Toys" to "62", "Sexual Abuse" to "350", "Sexual Content" to "313",
            "Sexually" to "660", "Sexually Frustrated" to "454", "Shaved Head" to "442",
            "Shemale" to "241", "Shibari" to "645", "Shimaidon" to "416",
            "Short Hair" to "319", "Short Story" to "610", "Shota" to "608",
            "Shotacon" to "221", "Shounen" to "220", "Showbiz" to "693",
            "Siblings" to "686", "Single Parent" to "539", "Sister" to "110",
            "Sisters" to "335", "Situationship" to "342", "Skin Suit" to "591",
            "Slave" to "449", "Slavery-ish" to "634", "Sleep" to "383",
            "Sleeping" to "137", "Slice of Life" to "24", "Small Breast" to "94",
            "Small Breasts" to "535", "Small Penis" to "128", "Smalldom" to "439",
            "Smegma" to "463", "Smell" to "464", "Smut" to "16",
            "Snuff" to "153", "Social Gap" to "712", "Sol Male" to "243",
            "Sole Dickgirl" to "412", "Sole Female" to "139", "Sole Male" to "126",
            "Solo Action" to "559", "Son" to "560", "Soushuuhen" to "404",
            "Spanking" to "742", "Speculum" to "734", "Split Personality" to "674",
            "Sport" to "448", "Sports" to "173", "Squirting" to "320",
            "ssbbw" to "798", "Stalkers" to "718", "Star-Crossed Lovers" to "675",
            "Steamy" to "620", "Step Family" to "405", "Stepbrother" to "662",
            "Stepmom" to "493", "Stepmother" to "338", "Stepsister" to "585",
            "stirrup legwear" to "782", "Stocking" to "80", "Stockings" to "253",
            "Stomach Deformation" to "425", "Story Arc" to "41", "Strap-On" to "566",
            "Strip X" to "63", "Student" to "399", "Student-Teacher Relationship" to "719",
            "Suicide" to "726", "Sumata" to "164", "Superhero" to "13",
            "Superheroine" to "537", "Supernatural" to "30", "Superpowers" to "447",
            "Survival" to "388", "suspended" to "787", "Sweat" to "295",
            "Sweating" to "148", "Sweet Romance" to "501", "Swimsuit" to "108",
            "Swinger" to "116", "Swinging" to "280", "Swordplay" to "723",
            "t Sole Female" to "251", "Tail" to "360", "Tall Girl" to "289",
            "Tall Man" to "595", "Tankoubon" to "395", "Tanlines" to "184",
            "Tanpa Text" to "8", "Teacher" to "81", "Teacher-Student" to "400",
            "Teachers" to "789", "Teaching" to "727", "Teen" to "233",
            "Tennis" to "413", "Tentacles" to "248", "Textless" to "547",
            "Threesome" to "231", "Thriller" to "705", "Tickling" to "750",
            "Time Stop" to "356", "Time Travel" to "565", "Titfuck" to "561",
            "Tomboy" to "182", "Tomgirl" to "212", "Torture" to "272",
            "Touhou Parody" to "255", "Tournaments" to "698", "Toys" to "618",
            "Tracksuit" to "398", "Tragedy" to "11", "Transfer Students" to "807",
            "transformation" to "786", "Transported to Another World" to "687", "Trauma" to "592",
            "Travel" to "406", "Tribadism" to "596", "Tsundere" to "548",
            "Tutor" to "423", "Tutors" to "728", "Twins" to "124",
            "Twintails" to "161", "unbirth" to "765", "Uncensored" to "6",
            "Uncle" to "381", "Unexpected Heat" to "586", "Uniform" to "228",
            "Unrequited Love" to "573", "Unusual Pupils" to "138", "Urethra Insertion" to "434",
            "Urination" to "530", "Vaginal Birth" to "755", "Valentine's Day" to "587",
            "Vanilla" to "190", "Variant Set" to "431", "Very Long Hair" to "396",
            "Violence" to "625", "Virgin" to "301", "Virgin Loss" to "265",
            "Virginity" to "66", "Virginity Loss" to "282", "vore" to "766",
            "Voyeurism" to "414", "Waitress" to "633", "Webtoon" to "70",
            "Webtoons" to "484", "Weight Gain" to "410", "Western" to "450",
            "Wholesome" to "375", "Widow" to "109", "Widower" to "417",
            "Work Life" to "344", "X-Ray" to "151", "Yandere" to "143",
            "Yaoi" to "92", "Yuri" to "58", "zenra" to "815",
        ),
    )

    private class SortFilter : Filter.Select<String>("Urutan", SORT_NAMES) {
        val value: String get() = SORT_VALUES[state]
    }

    override fun getFilterList(): FilterList = FilterList(
        Filter.Header(
            "Multi genre disaring AND dari field genre REST " +
                "(genre=id1,id2 server OR, item memuat semua " +
                "id genre; terbukti 31 Dec 2026)",
        ),
        SortFilter(), GenreGroup(),
    )

    override suspend fun getPopularManga(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val body = fetchText("$baseUrl/komik-populer/")
        val doc = Jsoup.parse(body, baseUrl)
        val mangas = doc.select("a.card[href*=/series/]").mapNotNull { card ->
            val href = card.absUrl("href")
            SManga.create().apply {
                url = href.removePrefix(baseUrl)
                title = card.selectFirst(".card-title")?.text()?.trim()?.ifBlank { null }
                    ?: return@mapNotNull null
                thumbnail_url = card.selectFirst("img")?.attr("src")?.ifBlank { null }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty()) throw IOException("Daftar kosong / empty list — $baseUrl/komik-populer/")
        return MangasPage(mangas, false)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage = restList(page, "")

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val genres = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.values.orEmpty()
        val sort = filters.filterIsInstance<SortFilter>()
            .firstOrNull()?.value.orEmpty()
        if (genres.size <= 1) {
            return restList(page, query.trim(), genres.firstOrNull().orEmpty(), sort)
        }
        if (genres.size > 12) {
            throw IOException("Maksimal 12 genre sekaligus")
        }
        val wanted = genres.mapNotNull { it.toIntOrNull() }.toSet()
        val key = genres.joinToString(",") + "|" + query.trim() + "|" + sort
        val now = System.currentTimeMillis()
        val cached = intersectCache
        val all = if (cached != null && cached.first == key &&
            now - cached.third < 600_000L
        ) {
            cached.second
        } else {
            val collected = mutableListOf<SManga>()
            var p = 1
            while (p <= 12) {
                val url = "$baseUrl/wp-json/wp/v2/komik_series".toHttpUrl().newBuilder()
                    .addQueryParameter("per_page", "100")
                    .addQueryParameter("page", p.toString())
                    .addQueryParameter("orderby", sort.substringBefore(":").ifBlank { "modified" })
                    .addQueryParameter("order", sort.substringAfter(":", "desc"))
                    .addQueryParameter("_embed", "wp:featuredmedia")
                    .apply {
                        if (query.isNotBlank()) addQueryParameter("search", query.trim())
                        addQueryParameter("genre", genres.joinToString(","))
                    }
                    .build().toString()
                val array = JSONArray(fetchText(url))
                if (array.length() == 0) break
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val ids = item.optJSONArray("genre")?.let { arr ->
                        (0 until arr.length()).map { arr.optInt(it) }.toSet()
                    }.orEmpty()
                    if (!ids.containsAll(wanted)) continue
                    val slug = item.optText("slug").orEmpty()
                    if (slug.isBlank()) continue
                    collected += SManga.create().apply {
                        this.url = "/series/$slug/"
                        title = Jsoup.parse(
                            item.optJSONObject("title")?.optText("rendered").orEmpty() ?: slug,
                        ).text().trim()
                        thumbnail_url = featuredImage(item)
                    }
                }
                if (array.length() < 100) break
                p++
            }
            val deduped = collected.distinctBy { it.url }
            intersectCache = Triple(key, deduped, now)
            deduped
        }
        val from = (page - 1) * 30
        if (from >= all.size) return MangasPage(emptyList(), false)
        val slice = all.subList(from, minOf(from + 30, all.size))
        return MangasPage(slice, from + 30 < all.size)
    }

    private var intersectCache: Triple<String, List<SManga>, Long>? = null

    private suspend fun restList(page: Int, query: String, genre: String = "", sort: String = ""): MangasPage {
        val url = "$baseUrl/wp-json/wp/v2/komik_series".toHttpUrl().newBuilder()
            .addQueryParameter("per_page", "30")
            .addQueryParameter("page", page.toString())
            .addQueryParameter("orderby", sort.substringBefore(":").ifBlank { "modified" })
            .addQueryParameter("order", sort.substringAfter(":", "desc"))
            .addQueryParameter("_embed", "wp:featuredmedia")
            .apply {
                if (query.isNotBlank()) addQueryParameter("search", query)
                if (genre.isNotBlank()) addQueryParameter("genre", genre)
            }
            .build().toString()
        val array = JSONArray(fetchText(url))
        val mangas = (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            val slug = item.optText("slug").orEmpty()
            if (slug.isBlank()) return@mapNotNull null
            SManga.create().apply {
                this.url = "/series/$slug/"
                title = Jsoup.parse(item.optJSONObject("title")?.optText("rendered").orEmpty() ?: slug)
                    .text().trim()
                thumbnail_url = featuredImage(item)
            }
        }
        if (mangas.isEmpty() && page == 1 && query.isBlank()) {
            throw IOException("Daftar kosong / empty list — $url")
        }
        return MangasPage(mangas, mangas.isNotEmpty() && array.length() >= 30)
    }

    private fun featuredImage(item: JSONObject): String? {
        val media = item.optJSONObject("_embedded")
            ?.optJSONArray("wp:featuredmedia")?.optJSONObject(0) ?: return null
        return media.optText("source_url").orEmpty().ifBlank { null }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val slug = manga.url.trimEnd('/').substringAfterLast('/')
        val url = "$baseUrl/wp-json/wp/v2/komik_series".toHttpUrl().newBuilder()
            .addQueryParameter("slug", slug)
            .addQueryParameter("_embed", "wp:featuredmedia")
            .build().toString()
        val item = JSONArray(fetchText(url)).optJSONObject(0)
            ?: throw IOException("Detail tidak ditemukan / not found — ${manga.url}")
        val title = Jsoup.parse(item.optJSONObject("title")?.optText("rendered").orEmpty() ?: manga.title)
            .text().trim()
        val content = Jsoup.parse(item.optJSONObject("content")?.optText("rendered").orEmpty() ?: "")
            .text()
        fun field(label: String): String? =
            Regex("""$label\s*:\s*(.+?)(?=(?:Alternatif|Author|Status|Sinopsis)\s*:|$)""")
                .find(content)?.groupValues?.get(1)?.trim()?.ifBlank { null }
        val details = if (fetchDetails) {
            SManga.create().apply {
                this.url = manga.url
                this.title = title
                thumbnail_url = featuredImage(item) ?: manga.thumbnail_url
                author = field("Author")
                description = listOfNotNull(
                    field("Sinopsis"),
                    field("Alternatif")?.let { "Judul alternatif: $it" },
                ).joinToString("\n\n").ifBlank { null }
                val classes = item.optJSONArray("class_list") ?: JSONArray()
                genre = (0 until classes.length()).mapNotNull { i ->
                    classes.optText(i).orEmpty().takeIf { it.startsWith("genre-") }
                        ?.removePrefix("genre-")?.replace('-', ' ')
                        ?.replaceFirstChar { it.uppercase() }
                }.joinToString().ifBlank { null }
                status = parseStatus(field("Status") ?: "")
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            val searchUrl = "$baseUrl/wp-json/wp/v2/komik_chapter".toHttpUrl().newBuilder()
                .addQueryParameter("per_page", "100")
                .addQueryParameter("search", title)
                .addQueryParameter("orderby", "date")
                .addQueryParameter("order", "desc")
                .build().toString()
            val array = JSONArray(fetchText(searchUrl))
            (0 until array.length()).mapNotNull { i ->
                val ch = array.optJSONObject(i) ?: return@mapNotNull null
                val chapterSlug = ch.optText("slug").orEmpty()
                if (!chapterSlug.startsWith("$slug-chapter")) return@mapNotNull null
                SChapter.create().apply {
                    this.url = "/chapter/$chapterSlug/"
                    name = Jsoup.parse(ch.optJSONObject("title")?.optText("rendered").orEmpty() ?: "")
                        .text().trim().ifBlank { "Chapter" }
                    chapter_number = Regex("""chapter-(\d+(?:\.\d+)?)""")
                        .find(chapterSlug)?.groupValues?.get(1)?.toFloatOrNull() ?: -1f
                    date_upload = parseDate(ch.optText("date").orEmpty())
                }
            }.distinctBy { it.url }.sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter / no chapters — ${manga.url}")
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val slug = chapter.url.trimEnd('/').substringAfterLast('/')
        val url = "$baseUrl/wp-json/wp/v2/komik_chapter".toHttpUrl().newBuilder()
            .addQueryParameter("slug", slug)
            .build().toString()
        val item = JSONArray(fetchText(url)).optJSONObject(0)
            ?: throw IOException("Chapter tidak ditemukan / not found — ${chapter.url}")
        val html = item.optJSONObject("content")?.optText("rendered").orEmpty() ?: ""
        val urls = Jsoup.parse(html).select("img").mapNotNull { img ->
            img.attr("data-src").ifBlank { img.attr("src") }.ifBlank { null }
        }.distinct()
        if (urls.isEmpty()) throw IOException("Tidak ada halaman gambar / no pages — ${chapter.url}")
        return urls.mapIndexed { index, imageUrl -> Page(index, getChapterUrl(chapter), imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchText(url: String): String = try {
        client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    private fun parseStatus(text: String): Int = when {
        text.contains("ongoing", true) -> SManga.ONGOING
        text.contains("complet", true) -> SManga.COMPLETED
        text.contains("hiatus", true) -> SManga.ON_HIATUS
        else -> SManga.UNKNOWN
    }

    private fun parseDate(text: String): Long = try {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).parse(text)?.time ?: 0L
    } catch (e: Exception) {
        0L
    }
    companion object {
        private val SORT_NAMES = arrayOf("Terbaru", "Seri Baru", "A-Z")
        private val SORT_VALUES = arrayOf("", "date:desc", "title:asc")
        // Full genre taxonomy from WP REST /genre, live 29 Dec 2026.
    }
}
