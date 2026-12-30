package eu.kanade.tachiyomi.extension.id.komikdoujintr

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry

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
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * KomikDoujin (komikdoujin.com), same WordPress theme as Area Komik, added 28 Dec 2026 at owner order; homepage/detail live via Indonesian IP (VM egress unreachable):
 * cards .komik-card, popular /komik-terpopuler/, latest home /page/N/,
 * search /?s=, detail /series/{slug}/ (.meta-item/.genre-tag/#lin-chapters),
 * reader /chapter/{slug}/ images .chapter-img.
 * Own extension + site logo icon.
 */
class KomikDoujin : HttpSource() {
    init { HostLock.verify() }

    override val name = "KomikDoujin"
    override val baseUrl = "https://komikdoujin.com"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    private class TypeFilter : Filter.Select<String>(
        "Tipe", arrayOf("Semua", "Manga", "Manhwa", "Manhua", "Lokal", "Toon"),
    ) {
        val value: String get() = arrayOf("", "manga", "manhwa", "manhua", "lokal", "toon")[state]
    }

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
            "192.2k nakadashi" to "192-2k-nakadashi", "3D" to "3d", "Absurd" to "absurd",
            "Action" to "action", "Adult" to "adult", "Adventure" to "adventure",
            "Affair" to "affair", "Age Gap" to "age-gap", "Age Progression" to "age-progression",
            "Age Regression" to "age-regression", "Ahegao" to "ahegao", "AI Art" to "ai-art",
            "ai generated" to "ai-generated", "Alcohol" to "alcohol", "Aliens" to "aliens",
            "Amnesia" to "amnesia", "Anal" to "anal", "Anal Intercourse" to "anal-intercourse",
            "Ancient Korea" to "ancient-korea", "Anecdote" to "anecdote", "Angel" to "angel",
            "Animal Characteristics" to "animal-characteristics", "Anorexia" to "anorexia", "Anthologies" to "anthologies",
            "anthology" to "anthology", "Apartment Life" to "apartment-life", "Apartment Setting" to "apartment-setting",
            "Aphrodisiac" to "aphrodisiac", "Apology Sex" to "apology-sex", "App Matching" to "app-matching",
            "Apparel Bukkake" to "apparel-bukkake", "Apron" to "apron", "Ara Ara" to "ara-ara",
            "Aristocracy" to "aristocracy", "Armpit Fetish" to "armpit-fetish", "Armpit Fuck" to "armpit-fuck",
            "Armpit Licking" to "armpit-licking", "Arranged Marriage" to "arranged-marriage", "Art" to "art",
            "Art School" to "art-school", "artbook" to "artbook", "Artist" to "artist",
            "artistcg" to "artistcg", "Asphyxiation / Smothering" to "asphyxiation-smothering", "Ass Expansion" to "ass-expansion",
            "Assjob" to "assjob", "Aunt" to "aunt", "Average Guy" to "average-guy",
            "Bad Man" to "bad-man", "Bald" to "bald", "Ball Sucking" to "ball-sucking",
            "Ballet Dancing" to "ballet-dancing", "Bandages" to "bandages", "Bar" to "bar",
            "Based on a Novel" to "based-on-a-novel", "Based on a Web Novel" to "based-on-a-web-novel", "Based on Another Work" to "based-on-another-work",
            "Bathhouse" to "bathhouse", "bathing room" to "bathing-room", "BBM" to "bbm",
            "BBM / Fat Guy" to "bbm-fat-guy", "BBW" to "bbw", "BDSM" to "bdsm",
            "Beach" to "beach", "Beauty Mark" to "beauty-mark", "Beautymark" to "beautymark",
            "Bestiality" to "bestiality", "Betrayal" to "betrayal", "Big Areolae" to "big-areolae",
            "Big Ass" to "big-ass", "big balls" to "big-balls", "Big Breast" to "big-breast",
            "Big Breasts" to "big-breasts", "Big Cock" to "big-cock", "Big Lips" to "big-lips",
            "Big Nipples" to "big-nipples", "Big Penis" to "big-penis", "Big Tits" to "big-tits",
            "Bigbreast" to "bigbreast", "Bike Shorts" to "bike-shorts", "Bikini" to "bikini",
            "Billiards" to "billiards", "Birth" to "birth", "Bisexual" to "bisexual",
            "Bitch" to "bitch", "Bitch Teacher" to "bitch-teacher", "BL" to "bl",
            "Blackmail" to "blackmail", "Blindfold" to "blindfold", "Blonde" to "blonde",
            "Blonde Gal" to "blonde-gal", "Bloomers" to "bloomers", "Blowjob" to "blowjob",
            "Blowjob Face" to "blowjob-face", "Body Modification" to "body-modification", "Body Swap" to "body-swap",
            "Body Swapping" to "body-swapping", "Body Writing" to "body-writing", "Bodyguards" to "bodyguards",
            "Bodystocking" to "bodystocking", "Bodysuit" to "bodysuit", "Bondage" to "bondage",
            "Bookstore" to "bookstore", "Booty" to "booty", "Borderline H" to "borderline-h",
            "Boss-Employee" to "boss-employee", "Boss-Employee Relationship" to "boss-employee-relationship", "Bowjob" to "bowjob",
            "Breast Expansion" to "breast-expansion", "Breast Feeding" to "breast-feeding", "Breast Milk" to "breast-milk",
            "Breeding" to "breeding", "Bride" to "bride", "Broken Condom" to "broken-condom",
            "Brutal Sex" to "brutal-sex", "Bukkake" to "bukkake", "Bully" to "bully",
            "Bullying" to "bullying", "Bullying Revenge" to "bullying-revenge", "Bunny Girl" to "bunny-girl",
            "Bunny Suit" to "bunny-suit", "Burping" to "burping", "Business" to "business",
            "Business Suit" to "business-suit", "Busty" to "busty", "Butlers" to "butlers",
            "Butt Plug" to "butt-plug", "Buxom" to "buxom", "Cafe" to "cafe",
            "Cartoon" to "cartoon", "Catgirl" to "catgirl", "Celeb" to "celeb",
            "Cervix Penetration" to "cervix-penetration", "Chastity Belt" to "chastity-belt", "Cheaters" to "cheaters",
            "Cheating" to "cheating", "Cheating elements" to "cheating-elements", "Cheating-ish" to "cheating-ish",
            "Cheerleaders" to "cheerleaders", "Chikan" to "chikan", "Childhood Friend" to "childhood-friend",
            "Childhood Friends" to "childhood-friends", "Childhood Promise" to "childhood-promise", "Chinese Dress" to "chinese-dress",
            "chloroform" to "chloroform", "Christmas" to "christmas", "Christmas / Xmas" to "christmas-xmas",
            "Classic Manga" to "classic-manga", "classroom" to "classroom", "Clit Stimulation" to "clit-stimulation",
            "Closed Eye" to "closed-eye", "closed eyes" to "closed-eyes", "Clothed Female Nude Male" to "clothed-female-nude-male",
            "clothed male nude female" to "clothed-male-nude-female", "Clothed Paizuri" to "clothed-paizuri", "Cohabitation" to "cohabitation",
            "Collar" to "collar", "Collection of Stories" to "collection-of-stories", "College" to "college",
            "Comedy" to "comedy", "Comedy Ecchi" to "comedy-ecchi", "Comics" to "comics",
            "Coming of Age" to "coming-of-age", "Command Play" to "command-play", "Competitive Sex" to "competitive-sex",
            "Compilation" to "compilation", "Concubines" to "concubines", "Condom" to "condom",
            "Confession" to "confession", "Contemporary Fantasy" to "contemporary-fantasy", "Contract Lovers" to "contract-lovers",
            "Convenience Store" to "convenience-store", "Cooking" to "cooking", "Corruption" to "corruption",
            "Cosplay" to "cosplay", "Cosplaying" to "cosplaying", "Costume" to "costume",
            "Cougar" to "cougar", "Countryside" to "countryside", "Cousin" to "cousin",
            "Cowgirl" to "cowgirl", "Coworkers" to "coworkers", "Cows" to "cows",
            "Crazy Women" to "crazy-women", "Creampie" to "creampie", "Crime" to "crime",
            "Criminals" to "criminals", "Crossdressing" to "crossdressing", "Crotch Tattoo" to "crotch-tattoo",
            "Crush" to "crush", "Crying" to "crying", "Cum Swap" to "cum-swap",
            "Cumflation" to "cumflation", "Cunnilingus" to "cunnilingus", "Curse" to "curse",
            "Daily Sex" to "daily-sex", "Dancing" to "dancing", "Dark Comedy" to "dark-comedy",
            "Dark Nipples" to "dark-nipples", "Dark Power" to "dark-power", "Dark Skin" to "dark-skin",
            "Dating" to "dating", "Daughter" to "daughter", "Deal with the Devil" to "deal-with-the-devil",
            "Death of a Loved One" to "death-of-a-loved-one", "Debt" to "debt", "Debt Payment" to "debt-payment",
            "Deepthroat" to "deepthroat", "Defaced" to "defaced", "Defloration" to "defloration",
            "Delinquent" to "delinquent", "Delinquent Mother" to "delinquent-mother", "Delinquents" to "delinquents",
            "Delivery" to "delivery", "Demon Fingering" to "demon-fingering", "Demon Girl" to "demon-girl",
            "Demon King" to "demon-king", "Demons" to "demons", "Depraved" to "depraved",
            "Detached Sleeves" to "detached-sleeves", "Detectives" to "detectives", "Dickgirl on Female" to "dickgirl-on-female",
            "Dildo" to "dildo", "DILF" to "dilf", "Doctor-Patient" to "doctor-patient",
            "Domestic Abuse" to "domestic-abuse", "Domination" to "domination", "Domination Loss" to "domination-loss",
            "Dormitory" to "dormitory", "Double Blowjob" to "double-blowjob", "Double Penetration" to "double-penetration",
            "Double Vaginal" to "double-vaginal", "Dougi" to "dougi", "Doujin" to "doujin",
            "Doujinshi" to "doujinshi", "Dragons" to "dragons", "Drama" to "drama",
            "Drill Hair" to "drill-hair", "Drugs" to "drugs", "Drunk" to "drunk",
            "Drunk Sex" to "drunk-sex", "Dysfunctional Families" to "dysfunctional-families", "Dystopia" to "dystopia",
            "Ecchi" to "ecchi", "Elf" to "elf", "Elves" to "elves",
            "Emotional Abuse" to "emotional-abuse", "Emotionless Sex" to "emotionless-sex", "Endurance" to "endurance",
            "Enema" to "enema", "Energy Drain" to "energy-drain", "Exhibitionism" to "exhibitionism",
            "Explicit Sex" to "explicit-sex", "Exposed Clothing" to "exposed-clothing", "extraneous ads" to "extraneous-ads",
            "Eye-covering Bang" to "eye-covering-bang", "Eyebrows" to "eyebrows", "Eyemask" to "eyemask",
            "Facefuck" to "facefuck", "Facesitting" to "facesitting", "Facial Hair" to "facial-hair",
            "Family" to "family", "Family-ish" to "family-ish", "Fantasy" to "fantasy",
            "Fantasy World" to "fantasy-world", "Far East" to "far-east", "Farting" to "farting",
            "Fat Guy" to "fat-guy", "Fate/Grand Order" to "fate-grand-order", "Fated Lovers" to "fated-lovers",
            "Father" to "father", "Father-Daughter Relationship" to "father-daughter-relationship", "Female Protagonist" to "female-protagonist",
            "Female Warrior" to "female-warrior", "Females Only" to "females-only", "Femdom" to "femdom",
            "Femdom-ish" to "femdom-ish", "Feminization" to "feminization", "Fetish" to "fetish",
            "Fetish Trigger" to "fetish-trigger", "FFFM Foursome" to "fffm-foursome", "FFM Threesome" to "ffm-threesome",
            "Filming" to "filming", "Final Fantasy" to "final-fantasy", "Fingering" to "fingering",
            "First Love" to "first-love", "First Time" to "first-time", "Fishing" to "fishing",
            "Fishnets" to "fishnets", "Fisting" to "fisting", "Focus Anal" to "focus-anal",
            "focus blowjob" to "focus-blowjob", "Foot Licking" to "foot-licking", "Football" to "football",
            "Footjob" to "footjob", "Forbidden" to "forbidden", "Forbidden Love" to "forbidden-love",
            "Forced" to "forced", "Forest" to "forest", "Former Gravure" to "former-gravure",
            "Former Idol" to "former-idol", "Fox Girl" to "fox-girl", "Framed for a Crime" to "framed-for-a-crime",
            "freckles" to "freckles", "Freeloading Ghost" to "freeloading-ghost", "Friends" to "friends",
            "Friends To Lover" to "friends-to-lover", "Frottage" to "frottage", "Frustrated Wife" to "frustrated-wife",
            "Fuckbuddy" to "fuckbuddy", "Full Body Tattoo" to "full-body-tattoo", "full censorship" to "full-censorship",
            "Full Color" to "full-color", "Fundoshi" to "fundoshi", "Furry" to "furry",
            "Futanari" to "futanari", "Futanarization" to "futanarization", "FWB" to "fwb",
            "Gag" to "gag", "Gambling" to "gambling", "Game" to "game",
            "Game World" to "game-world", "Gamer" to "gamer", "Gang Rape" to "gang-rape",
            "Gangbang" to "gangbang", "Gangbang Reverse" to "gangbang-reverse", "Gaping" to "gaping",
            "Garter Belt" to "garter-belt", "Gende Bender" to "gende-bender", "Gender Bender" to "gender-bender",
            "Gender Change" to "gender-change", "Genital Piercing" to "genital-piercing", "Genre(s) Ahegao" to "genres-ahegao",
            "Gentle Femdom" to "gentle-femdom", "Ghost" to "ghost", "Ghost Girl" to "ghost-girl",
            "Ghost Possession" to "ghost-possession", "Ghosts" to "ghosts", "giantess" to "giantess",
            "Gimai" to "gimai", "Girls und Panzer" to "girls-und-panzer", "GL" to "gl",
            "Glasses" to "glasses", "Global Release" to "global-release", "Glory Hole" to "glory-hole",
            "Gloves" to "gloves", "Goblin" to "goblin", "Goddess" to "goddess",
            "Gokkun" to "gokkun", "Gore" to "gore", "Granddaughter" to "granddaughter",
            "Grandmother" to "grandmother", "Granny" to "granny", "Great Akuta" to "great-akuta",
            "Group" to "group", "Group Play" to "group-play", "Group Sex" to "group-sex",
            "Guns" to "guns", "Guro" to "guro", "Gyaru" to "gyaru",
            "Gyaru-OH" to "gyaru-oh", "Gym" to "gym", "gymshorts" to "gymshorts",
            "Hair Buns" to "hair-buns", "Hairy" to "hairy", "Hairy Armpit" to "hairy-armpit",
            "hairy armpits" to "hairy-armpits", "Halloween" to "halloween", "halo" to "halo",
            "Hand to Hand Combat" to "hand-to-hand-combat", "Handjob" to "handjob", "Handjob/Paizuri" to "handjob-paizuri",
            "Hardcore" to "hardcore", "Hardsex" to "hardsex", "Harem" to "harem",
            "Harem-ish" to "harem-ish", "Harem. Romance" to "harem-romance", "Harness" to "harness",
            "Headphones" to "headphones", "Heart Pupils" to "heart-pupils", "Heartwarming" to "heartwarming",
            "Heavy Erotica" to "heavy-erotica", "hegao" to "hegao", "Hentai" to "hentai",
            "Hidden Sex" to "hidden-sex", "High Heels" to "high-heels", "High Stakes Games" to "high-stakes-games",
            "Hijab" to "hijab", "Historical" to "historical", "Home Visit" to "home-visit",
            "Honor Student" to "honor-student", "hood" to "hood", "Horns" to "horns",
            "Horror" to "horror", "Horror Sex" to "horror-sex", "Hosts" to "hosts",
            "Hot Girls" to "hot-girls", "Hot Pants" to "hot-pants", "HouseWife" to "housewife",
            "Huge Ass" to "huge-ass", "Huge boobs" to "huge-boobs", "Huge Breast" to "huge-breast",
            "Huge Breasts" to "huge-breasts", "Huge Penis" to "huge-penis", "Human Cattle" to "human-cattle",
            "Human Pets" to "human-pets", "Humiliating" to "humiliating", "Humiliation" to "humiliation",
            "Hypnosis" to "hypnosis", "Icha Love" to "icha-love", "Idol" to "idol",
            "Illness" to "illness", "Image CG" to "image-cg", "Image Set" to "image-set",
            "Impregnation" to "impregnation", "Incest" to "incest", "Incest-ish" to "incest-ish",
            "Infidelity" to "infidelity", "infirmary" to "infirmary", "Inflation" to "inflation",
            "Influencer" to "influencer", "Innkeeper" to "innkeeper", "Inseki" to "inseki",
            "Intense" to "intense", "Intercourse" to "intercourse", "Interracial" to "interracial",
            "Inverted Nipples" to "inverted-nipples", "Investigation" to "investigation", "Isekai" to "isekai",
            "Island" to "island", "Isolated Society" to "isolated-society", "Japanese Webtoon" to "japanese-webtoon",
            "Japanese Webtoons" to "japanese-webtoons", "Jealousy" to "jealousy", "Josei" to "josei",
            "k multiple orgasms" to "k-multiple-orgasms", "Kancolle" to "kancolle", "Kemomimi" to "kemomimi",
            "Kemonomimi" to "kemonomimi", "Kidnapping" to "kidnapping", "Kimono" to "kimono",
            "Kind Slut" to "kind-slut", "Kissing" to "kissing", "Knight" to "knight",
            "kodomo doushi" to "kodomo-doushi", "kodomo only" to "kodomo-only", "Komik Indo" to "komik-indo",
            "Kouhai" to "kouhai", "Kunoichi" to "kunoichi", "Kuro Gal" to "kuro-gal",
            "Lactation" to "lactation", "Landlady" to "landlady", "Landlords" to "landlords",
            "Large Insertion" to "large-insertion", "large insertions" to "large-insertions", "latex" to "latex",
            "Leash" to "leash", "Leg Lock" to "leg-lock", "legjob" to "legjob",
            "Lending Wife" to "lending-wife", "Leotard" to "leotard", "Lesbi" to "lesbi",
            "Lesbian/Futanari" to "lesbian-futanari", "Lewd" to "lewd", "Lifestyle Change" to "lifestyle-change",
            "Light Hair" to "light-hair", "Lingerie" to "lingerie", "Literature Girl" to "literature-girl",
            "Living Together" to "living-together", "Locked Up" to "locked-up", "Loli" to "loli",
            "Loli Features" to "loli-features", "Lolicon" to "lolicon", "Lolipai" to "lolipai",
            "Loneliness" to "loneliness", "long tongue" to "long-tongue", "Love Confession" to "love-confession",
            "Love Hate" to "love-hate", "Love Hotel" to "love-hotel", "Love Triangle" to "love-triangle",
            "Low Incest" to "low-incest", "Low Lolicon" to "low-lolicon", "Low Shotacon" to "low-shotacon",
            "low smegma" to "low-smegma", "machine translation" to "machine-translation", "Mafia" to "mafia",
            "Magic" to "magic", "magical girl" to "magical-girl", "Mahiro Oyama" to "mahiro-oyama",
            "Maid" to "maid", "Maids" to "maids", "Makeup" to "makeup",
            "Male on Dickgirl" to "male-on-dickgirl", "Male Protagonist" to "male-protagonist", "Males Only" to "males-only",
            "Manga" to "manga", "Manga Genben" to "manga-genben", "Manhua" to "manhua",
            "Manhwa" to "manhwa", "Manipulative" to "manipulative", "Mansion" to "mansion",
            "Marriage" to "marriage", "Married" to "married", "Married Life" to "married-life",
            "Married Woman" to "married-woman", "Martial Art" to "martial-art", "Martial Arts" to "martial-arts",
            "Masked Face" to "masked-face", "Masochist" to "masochist", "Massage" to "massage",
            "Master-Servant Relationship" to "master-servant-relationship", "Masturbation" to "masturbation", "Mature" to "mature",
            "Mature Romance" to "mature-romance", "Medical" to "medical", "Meikko" to "meikko",
            "Melancholy" to "melancholy", "Mercenaries" to "mercenaries", "Mesugaki" to "mesugaki",
            "Mesuiki" to "mesuiki", "Mihari Oyama" to "mihari-oyama", "Miko" to "miko",
            "MILF" to "milf", "Military" to "military", "Milking" to "milking",
            "Mind Break" to "mind-break", "Mind Control" to "mind-control", "Mind Games" to "mind-games",
            "miniguy" to "miniguy", "Mistery" to "mistery", "MMF" to "mmf",
            "MMF Threesome" to "mmf-threesome", "Mom And Son" to "mom-and-son", "Monster" to "monster",
            "Monster Girl" to "monster-girl", "Monster Girls" to "monster-girls", "Monsters" to "monsters",
            "Moral Degeneration" to "moral-degeneration", "Morning Sex" to "morning-sex", "Mosaic Censorship" to "mosaic-censorship",
            "Mother" to "mother", "Mother Role" to "mother-role", "Mother-Daughter" to "mother-daughter",
            "Mother-Son" to "mother-son", "Mouth Mask" to "mouth-mask", "Mouthmask" to "mouthmask",
            "Multi-Girls" to "multi-girls", "Multi-work Series" to "multi-work-series", "Multimouth Blowjob" to "multimouth-blowjob",
            "Multiple Boys" to "multiple-boys", "Multiple Couples" to "multiple-couples", "Multiple Creampie" to "multiple-creampie",
            "Multiple Girls" to "multiple-girls", "Multiple Males" to "multiple-males", "Multiple MILFs" to "multiple-milfs",
            "Multiple Orgasms" to "multiple-orgasms", "multiple pairings" to "multiple-pairings", "Multiple Paizuri" to "multiple-paizuri",
            "Multiple Rounds" to "multiple-rounds", "Multiple Sisters" to "multiple-sisters", "Multiple Stories" to "multiple-stories",
            "Muscle" to "muscle", "Music" to "music", "Mystery" to "mystery",
            "Nakadashi" to "nakadashi", "Navel Fuck" to "navel-fuck", "Necro" to "necro",
            "Neighbors" to "neighbors", "Nephew" to "nephew", "Netorare" to "netorare",
            "Netorase" to "netorase", "Netori" to "netori", "Niece" to "niece",
            "Night Butterfly" to "night-butterfly", "Ninja" to "ninja", "Nipple Birth" to "nipple-birth",
            "Nipple Fuck" to "nipple-fuck", "Nipple Piercing" to "nipple-piercing", "Nipple Stimulation" to "nipple-stimulation",
            "No Penetration" to "no-penetration", "Nobility" to "nobility", "Nonhuman" to "nonhuman",
            "NTR" to "ntr", "NTR Revenge" to "ntr-revenge", "Nudity" to "nudity",
            "Nudity Only" to "nudity-only", "Nun" to "nun", "Nurse" to "nurse",
            "Nursing" to "nursing", "Obsessive Love" to "obsessive-love", "OEL" to "oel",
            "Office" to "office", "Office lady" to "office-lady", "Office Lady-ish" to "office-lady-ish",
            "Oil" to "oil", "Oil Massage" to "oil-massage", "Ojousama" to "ojousama",
            "Old Lady" to "old-lady", "Old Man" to "old-man", "Older Woman" to "older-woman",
            "Omorashi" to "omorashi", "On Campus" to "on-campus", "Onahole" to "onahole",
            "One Shot" to "one-shot", "One-Night Stand" to "one-night-stand", "Onee-san" to "onee-san",
            "Onsen" to "onsen", "Oppai Loli" to "oppai-loli", "Opposites Attract" to "opposites-attract",
            "Orc" to "orc", "Orgasm Denial" to "orgasm-denial", "Orgy" to "orgy",
            "Original" to "original", "Orphans" to "orphans", "Osananajimi" to "osananajimi",
            "Otaku" to "otaku", "Otaku Culture" to "otaku-culture", "Outcast" to "outcast",
            "Outdoor Sex" to "outdoor-sex", "Outdoors" to "outdoors", "Oyakodo" to "oyakodo",
            "Oyakodon" to "oyakodon", "Painted Nails" to "painted-nails", "Paizuri" to "paizuri",
            "Pandemic" to "pandemic", "Panty Shots" to "panty-shots", "Pantyhose" to "pantyhose",
            "Parody" to "parody", "Part Timer" to "part-timer", "Past Memories" to "past-memories",
            "Pasties" to "pasties", "Pegging" to "pegging", "Person in a Strange World" to "person-in-a-strange-world",
            "Pet Play" to "pet-play", "Petite" to "petite", "Petplay" to "petplay",
            "Phone Sex" to "phone-sex", "Physical Abuse" to "physical-abuse", "Physical Fitness" to "physical-fitness",
            "Pickup" to "pickup", "Piercing" to "piercing", "Pig Man" to "pig-man",
            "Pillory" to "pillory", "Piss Drinking" to "piss-drinking", "Pixie Cut" to "pixie-cut",
            "Play or Die" to "play-or-die", "Playboys" to "playboys", "Playful" to "playful",
            "Police" to "police", "Policewoman" to "policewoman", "Polyamory" to "polyamory",
            "Ponytail" to "ponytail", "Poor Grammar" to "poor-grammar", "Possession" to "possession",
            "Possession-ish" to "possession-ish", "Possessive Lovers" to "possessive-lovers", "Post-apocalyptic" to "post-apocalyptic",
            "Pregnancy" to "pregnancy", "Pregnant" to "pregnant", "Pretty Boy" to "pretty-boy",
            "Priest" to "priest", "Prison" to "prison", "Prolapse" to "prolapse",
            "Promise Sex" to "promise-sex", "Prostate Massage" to "prostate-massage", "Prostitute" to "prostitute",
            "Prostitution" to "prostitution", "Psychological" to "psychological", "Psychological Horror" to "psychological-horror",
            "Psychopaths" to "psychopaths", "Pubic Hair" to "pubic-hair", "Public" to "public",
            "Public Sex" to "public-sex", "Public Use" to "public-use", "Quintuplets" to "quintuplets",
            "randoseru" to "randoseru", "Rape" to "rape", "Red Light" to "red-light",
            "Reincarnation" to "reincarnation", "Remake" to "remake", "Resort" to "resort",
            "Resort Island" to "resort-island", "Restaurants" to "restaurants", "Revenge" to "revenge",
            "Reverse" to "reverse", "Reverse Harem" to "reverse-harem", "Reverse Prostitution" to "reverse-prostitution",
            "Rich Boy" to "rich-boy", "Rich Kids" to "rich-kids", "Rimjob" to "rimjob",
            "Rivalries" to "rivalries", "Roleplay" to "roleplay", "Romance" to "romance",
            "Romantic" to "romantic", "Roommates" to "roommates", "Rough" to "rough",
            "rough translation" to "rough-translation", "Royalty" to "royalty", "Ruins" to "ruins",
            "Ryona" to "ryona", "Sacrifice" to "sacrifice", "Sadistic" to "sadistic",
            "sagging breasts" to "sagging-breasts", "Salaryman" to "salaryman", "Saliva" to "saliva",
            "Sarkasm" to "sarkasm", "scanmark" to "scanmark", "Scat" to "scat",
            "School" to "school", "School Club" to "school-club", "School Girl" to "school-girl",
            "school gym uniform" to "school-gym-uniform", "School Life" to "school-life", "School Nurse" to "school-nurse",
            "School Swimsuit" to "school-swimsuit", "School Uniform" to "school-uniform", "Schoolboy Uniform" to "schoolboy-uniform",
            "Schoolgirl" to "schoolgirl", "Schoolgirl Uniform" to "schoolgirl-uniform", "Sci-Fi" to "sci-fi",
            "Sci-fi-ish" to "sci-fi-ish", "Second Chance" to "second-chance", "Secret Affair" to "secret-affair",
            "Secret Fetish" to "secret-fetish", "Secret Identity" to "secret-identity", "Secret Relationship" to "secret-relationship",
            "Secret Sex" to "secret-sex", "Secret Slut" to "secret-slut", "Seduction" to "seduction",
            "Seinen" to "seinen", "Senpai" to "senpai", "Senpai-Kouhai" to "senpai-kouhai",
            "Service Sex" to "service-sex", "Sex Adventure" to "sex-adventure", "Sex Doll" to "sex-doll",
            "Sex Toy" to "sex-toy", "Sex Toys" to "sex-toys", "Sexual Abuse" to "sexual-abuse",
            "Sexual Content" to "sexual-content", "Sexually Frustrated" to "sexually-frustrated", "Shaved Head" to "shaved-head",
            "Shemale" to "shemale", "Shibari" to "shibari", "Shigure" to "shigure",
            "Shimaidon" to "shimaidon", "Ship" to "ship", "Shop Setting" to "shop-setting",
            "Short Hair" to "short-hair", "Short Stories" to "short-stories", "Short Story" to "short-story",
            "Shota" to "shota", "Shotacon" to "shotacon", "Shounen" to "shounen",
            "Sibling" to "sibling", "Siblings" to "siblings", "Sister" to "sister",
            "Sister Complex" to "sister-complex", "Sister-in-law" to "sister-in-law", "Sister&#039;s Friend" to "sisters-friend",
            "Sisters" to "sisters", "Situationship" to "situationship", "Size Difference" to "size-difference",
            "Skin Suit" to "skin-suit", "Slave" to "slave", "Slavery-ish" to "slavery-ish",
            "Sleep" to "sleep", "Sleep Rape" to "sleep-rape", "Sleeping" to "sleeping",
            "Slice of Life" to "slice-of-life", "Slow Life" to "slow-life", "Slutty" to "slutty",
            "Small Breast" to "small-breast", "Small Breasts" to "small-breasts", "Small Penis" to "small-penis",
            "Smalldom" to "smalldom", "Smegma" to "smegma", "Smell" to "smell",
            "Smut" to "smut", "snuff" to "snuff", "Soapland" to "soapland",
            "Social Gap" to "social-gap", "Social Media" to "social-media", "Sol Male" to "sol-male",
            "Sole Dickgirl" to "sole-dickgirl", "Sole Female" to "sole-female", "Sole Female Multiple Males" to "sole-female-multiple-males",
            "Sole Male" to "sole-male", "Sole Male Multiple" to "sole-male-multiple", "Sole Male Multiple Females" to "sole-male-multiple-females",
            "Sole Male Multiple Females-ish" to "sole-male-multiple-females-ish", "Sole Male Multiple-ish" to "sole-male-multiple-ish", "solo action" to "solo-action",
            "Solo Female" to "solo-female", "Soushuuhen" to "soushuuhen", "Spanking" to "spanking",
            "Speculum" to "speculum", "Split Personality" to "split-personality", "Spoiled" to "spoiled",
            "Sport" to "sport", "Sports" to "sports", "Sportswear" to "sportswear",
            "Squirting" to "squirting", "ssbbw" to "ssbbw", "Stalkers" to "stalkers",
            "Star-Crossed Lovers" to "star-crossed-lovers", "Steamy" to "steamy", "Step Family" to "step-family",
            "Stepbrother" to "stepbrother", "Stepdaughter" to "stepdaughter", "Stepmom" to "stepmom",
            "Stepmother" to "stepmother", "Stepsister" to "stepsister", "stirrup legwear" to "stirrup-legwear",
            "Stocking" to "stocking", "Stockings" to "stockings", "Stomach Deformation" to "stomach-deformation",
            "Story Arc" to "story-arc", "Strip X" to "strip-x", "Student" to "student",
            "Student Council" to "student-council", "Student-Teacher Relationship" to "student-teacher-relationship", "Submission" to "submission",
            "Succubus" to "succubus", "Succubus Possession" to "succubus-possession", "Sudden Lewd" to "sudden-lewd",
            "Sugar Mommy" to "sugar-mommy", "Sumata" to "sumata", "Sundress" to "sundress",
            "Superhero" to "superhero", "Supernatural" to "supernatural", "Superpowers" to "superpowers",
            "Survival" to "survival", "suspended" to "suspended", "Swallowing" to "swallowing",
            "Sweat" to "sweat", "Sweating" to "sweating", "Sweet Romance" to "sweet-romance",
            "Swimsuit" to "swimsuit", "Swinger" to "swinger", "Swinging" to "swinging",
            "Swordplay" to "swordplay", "Taboo" to "taboo", "Tag(s) Borderline H" to "tags-borderline-h",
            "Tail" to "tail", "Tall Girl" to "tall-girl", "Tall Man" to "tall-man",
            "Tankoubon" to "tankoubon", "Tanlines" to "tanlines", "Tanpa Text" to "tanpa-text",
            "Teacher" to "teacher", "Teacher-Student" to "teacher-student", "Teachers" to "teachers",
            "Teen" to "teen", "Teitoku" to "teitoku", "Temptation" to "temptation",
            "Tennis" to "tennis", "Tentacles" to "tentacles", "Textless" to "textless",
            "Thigh High Boots" to "thigh-high-boots", "Threesome" to "threesome", "Threesome-ish" to "threesome-ish",
            "Thriller" to "thriller", "Throat Fuck" to "throat-fuck", "Tickling" to "tickling",
            "Time Loop" to "time-loop", "Time Skip" to "time-skip", "Time Stop" to "time-stop",
            "Time Travel" to "time-travel", "Tomboy" to "tomboy", "Tomboy-ish" to "tomboy-ish",
            "Tomgirl" to "tomgirl", "Toon" to "toon", "Touhou Parody" to "touhou-parody",
            "Toxic Relationship" to "toxic-relationship", "Toys" to "toys", "Tracksuit" to "tracksuit",
            "Tragedy" to "tragedy", "Training" to "training", "Training Sex" to "training-sex",
            "Trains" to "trains", "Transfer Students" to "transfer-students", "Transformation" to "transformation",
            "Transported to Another World" to "transported-to-another-world", "Trap" to "trap", "Trapped" to "trapped",
            "Trauma" to "trauma", "Tribadism" to "tribadism", "Triple Penetration" to "triple-penetration",
            "Tsundere" to "tsundere", "Tutor" to "tutor", "Tutors" to "tutors",
            "Twins" to "twins", "Twintails" to "twintails", "Unbirth" to "unbirth",
            "Uncensored" to "uncensored", "Uncle" to "uncle", "Unexpected Heat" to "unexpected-heat",
            "Uniform" to "uniform", "Unrequited Love" to "unrequited-love", "Unusual Pupils" to "unusual-pupils",
            "Unusual Teeth" to "unusual-teeth", "Urban Fantasy" to "urban-fantasy", "Urban Legend" to "urban-legend",
            "Urethra Insertion" to "urethra-insertion", "Urination" to "urination", "urping" to "urping",
            "Vacation Wife" to "vacation-wife", "Vaginal Birth" to "vaginal-birth", "Vanilla" to "vanilla",
            "Variant Set" to "variant-set", "VCS" to "vcs", "Very Long Hair" to "very-long-hair",
            "Vibrator" to "vibrator", "Violence" to "violence", "Virgin" to "virgin",
            "Virginity" to "virginity", "Virginity Loss" to "virginity-loss", "Vomit" to "vomit",
            "vore" to "vore", "Voyeurism" to "voyeurism", "Waitress" to "waitress",
            "Weak Spot" to "weak-spot", "Webtoon" to "webtoon", "Webtoons" to "webtoons",
            "Weight Gain" to "weight-gain", "Western" to "western", "Wholesome" to "wholesome",
            "Widow" to "widow", "Widower" to "widower", "Witch" to "witch",
            "Work Life" to "work-life", "Workplace" to "workplace", "X-Ray" to "x-ray",
            "Yandere" to "yandere", "Yanmama" to "yanmama", "Yaoi" to "yaoi",
            "Yokai" to "yokai", "Young Wife" to "young-wife", "Yuri" to "yuri",
            "zenra" to "zenra",
        ),
    )

    private class SortFilter : Filter.Select<String>(
        "Sort", arrayOf("Terbaru", "Populer"),
    )

    private class StatusFilter : Filter.Select<String>(
        "Status", arrayOf("Semua", "Ongoing", "Completed", "Hiatus"),
    ) { val value: String get() = arrayOf("", "ongoing", "completed", "hiatus")[state] }

    // Filter lengkap 29 Dec 2026: sort/status/tipe/genre.
    override fun getFilterList(): FilterList = FilterList(
        Filter.Header(
            "Genre tercentang digabung (OR), daftar lengkap " +
                "940 genre web; Sort/Status/Tipe hanya " +
                "tanpa genre",
        ),
        SortFilter(), StatusFilter(), TypeFilter(), GenreGroup(),
    )

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing(if (page == 1) "$baseUrl/komik-terpopuler/" else "$baseUrl/komik-terpopuler/page/$page/")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing(if (page == 1) "$baseUrl/" else "$baseUrl/page/$page/")

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        var type = ""
        var status = ""
        var sort = 0
        var genres = emptyList<String>()
        filters.forEach { f ->
            when (f) {
                is TypeFilter -> type = f.value
                is GenreGroup -> genres = f.values
                is StatusFilter -> status = f.value
                is SortFilter -> sort = f.state
                else -> Unit
            }
        }
        if (genres.isNotEmpty()) {
            if (genres.size > 12) {
                throw IOException("Maksimal 12 genre sekaligus")
            }
            val mangas = mutableListOf<SManga>()
            var hasNext = false
            for (genre in genres) {
                val url = if (page == 1) "$baseUrl/genre/$genre/"
                else "$baseUrl/genre/$genre/page/$page/"
                val result = listing(url, emptyIsError = false)
                mangas += result.mangas
                if (result.hasNextPage) hasNext = true
            }
            var deduped = mangas.distinctBy { it.url }
            if (query.isNotBlank()) {
                deduped = deduped.filter {
                    it.title.contains(query.trim(), true)
                }
            }
            return MangasPage(deduped, deduped.isNotEmpty() && hasNext)
        }
        val url = when {
            query.isNotBlank() -> "$baseUrl/".toHttpUrl().newBuilder()
                .addQueryParameter("s", query)
                .apply { if (page > 1) addPathSegment("page").addPathSegment(page.toString()) }
                .build().toString()
            status.isNotBlank() -> "$baseUrl/".toHttpUrl().newBuilder()
                .addQueryParameter("status", status)
                .apply { if (page > 1) addPathSegment("page").addPathSegment(page.toString()) }
                .build().toString()
            type.isNotBlank() ->
                if (page == 1) "$baseUrl/$type/" else "$baseUrl/$type/page/$page/"
            sort == 1 ->
                if (page == 1) "$baseUrl/komik-terpopuler/" else "$baseUrl/komik-terpopuler/page/$page/"
            else -> if (page == 1) "$baseUrl/manga/" else "$baseUrl/manga/page/$page/"
        }
        val result = listing(url, emptyIsError = query.isBlank())
        return MangasPage(result.mangas, result.hasNextPage)
    }

    private suspend fun listing(url: String, emptyIsError: Boolean = true): MangasPage {
        val doc = fetchDoc(url)
        val mangas = doc.select(".komik-card").mapNotNull { card ->
            val link = card.selectFirst(".card-title a, a.thumb-wrap") ?: return@mapNotNull null
            val href = link.absUrl("href")
            if (!href.contains("/series/")) return@mapNotNull null
            SManga.create().apply {
                this.url = pathOf(href)
                title = card.selectFirst(".card-title")?.text()?.trim()
                    ?.ifBlank { null } ?: link.attr("title").ifBlank { return@mapNotNull null }
                thumbnail_url = abs(card.selectFirst("img")?.let {
                    it.attr("data-src").ifBlank { it.attr("src") }
                })
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $url")
        }
        val hasNext = mangas.isNotEmpty() &&
            doc.select("a.next, .pagination a[href]").any { a ->
                a.text().contains("next", true) ||
                    Regex("/page/(\\d+)").find(a.attr("href"))
                        ?.groupValues?.get(1)?.toIntOrNull()
                        ?.let { it > 1 } == true &&
                    a.attr("href").contains("/page/")
            }
        return MangasPage(mangas, hasNext)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDoc(baseUrl + manga.url)
        val meta = doc.select(".meta-item").associate {
            val text = it.text()
            text.substringBefore(':').trim().lowercase(Locale.ROOT) to
                text.substringAfter(':', "").trim()
        }
        val details = if (fetchDetails) {
            SManga.create().apply {
                url = manga.url
                title = doc.selectFirst("h1")?.text()?.trim()?.ifBlank { null } ?: manga.title
                thumbnail_url = abs(
                    doc.selectFirst("meta[property=og:image]")?.attr("content"),
                ) ?: manga.thumbnail_url
                author = meta["author"]?.ifBlank { null }
                description = listOfNotNull(
                    meta["alternatif"]?.let { "Judul alternatif: $it" },
                    doc.selectFirst(".sinopsis, .entry-content p")?.text()?.trim()?.ifBlank { null },
                ).joinToString("\n\n").ifBlank { null }
                genre = doc.select(".genre-tag").joinToString { it.text().trim() }
                    .ifBlank { meta["genre"] }
                status = parseStatus(meta["status"] ?: "")
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select("#lin-chapters a[href*=/chapter/], .chapter-list a[href*=/chapter/]")
                .mapNotNull { a ->
                    val href = a.absUrl("href")
                    if (href.isBlank()) return@mapNotNull null
                    val text = a.text().trim()
                    SChapter.create().apply {
                        url = pathOf(href)
                        name = Regex("""Chapter\s*[\d.]+(?:\s*End)?""", RegexOption.IGNORE_CASE)
                            .find(text)?.value ?: text.ifBlank { "Chapter" }
                        chapter_number = chapterNumber(name, url)
                        date_upload = Regex("""(\d{2}/\d{2}/\d{4})""").find(text)
                            ?.groupValues?.get(1)?.let { parseDate(it, "dd/MM/yyyy") } ?: 0L
                    }
                }.distinctBy { it.url }
                    .sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter / no chapters — ${manga.url}")
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDoc(baseUrl + chapter.url)
        val urls = doc.select(".chapter-img img, img.chapter-img, .entry-content img")
            .mapNotNull { img ->
                abs(img.attr("data-src").ifBlank { img.attr("src") })
            }
            .filter { !it.contains("banner", true) && !it.endsWith(".gif", true) }
            .distinct()
        if (urls.isEmpty()) throw IOException("Tidak ada halaman gambar / no pages — ${chapter.url}")
        return urls.mapIndexed { index, imageUrl -> Page(index, getChapterUrl(chapter), imageUrl) }
    }

    protected suspend fun fetchDoc(url: String): Document {
        val body = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        if (body.isBlank()) throw IOException("Respons kosong / empty response — $url")
        val doc = Jsoup.parse(body, url)
        if (doc.title().contains("Just a moment", true) || body.contains("cf-challenge", true)) {
            throw IOException("Cloudflare challenge — buka situs di WebView dulu / open the site in WebView first: $url")
        }
        return doc
    }

    protected fun abs(url: String?): String? = when {
        url.isNullOrBlank() -> null
        url.startsWith("http") -> url
        url.startsWith("//") -> "https:$url"
        url.startsWith("/") -> baseUrl + url
        else -> "$baseUrl/$url"
    }

    protected fun pathOf(url: String): String =
        url.removePrefix(baseUrl).ifBlank { "/" }

    protected fun parseStatus(text: String): Int = when {
        text.contains("ongoing", true) || text.contains("berjalan", true) -> SManga.ONGOING
        text.contains("complet", true) || text.contains("tamat", true) ||
            text.contains("finished", true) -> SManga.COMPLETED
        text.contains("hiatus", true) -> SManga.ON_HIATUS
        text.contains("cancel", true) || text.contains("dropped", true) -> SManga.CANCELLED
        else -> SManga.UNKNOWN
    }

    protected fun chapterNumber(name: String, url: String): Float =
        Regex("""chapter[- ]?(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
            .find(url)?.groupValues?.get(1)?.toFloatOrNull()
            ?: Regex("""(\d+(?:\.\d+)?)""").find(name)?.groupValues?.get(1)?.toFloatOrNull()
            ?: -1f

    protected fun parseDate(text: String, pattern: String): Long = try {
        SimpleDateFormat(pattern, Locale("id", "ID")).parse(text.trim())?.time ?: 0L
    } catch (e: Exception) {
        0L
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    companion object {
    }
}
