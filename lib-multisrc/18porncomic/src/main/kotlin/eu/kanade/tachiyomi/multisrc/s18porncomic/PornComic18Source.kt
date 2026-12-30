package eu.kanade.tachiyomi.multisrc.s18porncomic

import android.util.Base64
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
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * 18 Porn Comic (https://18porncomic.com) dedicated parser,
 * 29 Dec 2026.
 *
 * User screenshot: Populer every title "New", cover the red
 * NEW placeholder. Homepage cards (.story_item) carry a badge
 * <img alt="New" src="https://18porncomic.com/new.gif"> inside
 * .mg_chapter, and the generic engine took that badge as the
 * title and cover. Here the title is .mg_name a and the cover
 * is .story_images img; the badge is rejected explicitly.
 *
 * Verified live 29 Dec 2026 via impit_tls:
 *  - Popular: /list-manga?order_by=views (20 cards),
 *    Latest: /list-manga?order_by=lastest (site typo),
 *    Search: /list-manga?search=<q>, pagination
 *    /list-manga/<page>?... .
 *  - Detail: /comic/<slug>, .detail_name h1, cover
 *    .detail_avatar img, author/artist/status/genres in
 *    .detail_listInfo, chapters .chapter_box a.chapter_num
 *    with dd-MM-yyyy dates.
 *  - Reader: /comic/<slug>/english carries slides_p_path,
 *    a JS array of base64 page image URLs.
 * versionId = 2, host-locked, own icon.
 */
abstract class PornComic18Source : HttpSource() {
    init { HostLock.verify() }

    override val name = "18 Porn Comic"
    override val lang = "en"
    override val baseUrl = "https://18porncomic.com"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA so any
    // Cloudflare clearance from WebView stays valid.
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "en-US,en;q=0.9")


    private class SortFilter : Filter.Select<String>(
        "Sort",
        arrayOf("Most Views", "Latest Release", "A-Z"),
    ) {
        val value: String
            get() = arrayOf("views", "lastest", "name")[state]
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

    private class SelectFilter(
        name: String,
        private val options: List<Pair<String, String>>,
    ) : eu.kanade.tachiyomi.source.model.Filter.Select<String>(
        name,
        options.map { it.first }.toTypedArray(),
    ) {
        val value: String get() = options[state].second
    }


    private class GenreGroup : CheckGroup(
        "Genre (gabungan)",
        listOf(
            "3D" to "3d", "4-Koma" to "4-koma", "Abortion" to "abortion",
            "Absorption" to "absorption", "Action" to "action", "Additional Eyes" to "additional-eyes",
            "Adventitious Mouth" to "adventitious-mouth", "Adventitious Penis" to "adventitious-penis", "Adventitious Vagina" to "adventitious-vagina",
            "Adventure" to "adventure", "Afro" to "afro", "Age Gap" to "age-gap",
            "Age Progression" to "age-progression", "Age Regression" to "age-regression", "Ahegao" to "ahegao",
            "Ai Generated" to "ai-generated", "Albino" to "albino", "Alien" to "alien",
            "Alien Girl" to "alien-girl", "All The Way Through" to "all-the-way-through", "Already Uploaded" to "already-uploaded",
            "Amputee" to "amputee", "Anal" to "anal", "Anal Birth" to "anal-birth",
            "Anal Intercourse" to "anal-intercourse", "Anal Prolapse" to "anal-prolapse", "Analphagia" to "analphagia",
            "Angel" to "angel", "Animal Ears" to "animal-ears", "Animal on Animal" to "animal-on-animal",
            "Animal On Furry" to "animal-on-furry", "Animated" to "animated", "Anime" to "anime",
            "Animegao" to "animegao", "Anorexic" to "anorexic", "Anthology" to "anthology",
            "Apparel Bukkake" to "apparel-bukkake", "Apron" to "apron", "Armpit Licking" to "armpit-licking",
            "Armpit Sex" to "armpit-sex", "Artbook" to "artbook", "Asphyxiation" to "asphyxiation",
            "Asphyxiation / Smothering" to "asphyxiation-smothering", "Ass Expansion" to "ass-expansion", "Assjob" to "assjob",
            "Aunt" to "aunt", "Autofellatio" to "autofellatio", "Autopaizuri" to "autopaizuri",
            "Bald" to "bald", "Ball Caressing" to "ball-caressing", "Ball Sucking" to "ball-sucking",
            "Ball-less Shemale" to "ball-less-shemale", "Balljob" to "balljob", "Balls Expansion" to "balls-expansion",
            "Bandages" to "bandages", "Bandaid" to "bandaid", "Bat Girl" to "bat-girl",
            "Bathing Room" to "bathing-room", "Bathroom Sex" to "bathroom-sex", "BBM" to "bbm",
            "BBM / Fat Guy" to "bbm-fat-guy", "BBW" to "bbw", "BBW / Chubby / Fat Woman" to "bbw-chubby-fat-woman",
            "BDSM" to "bdsm", "Beach" to "beach", "Beach Sex" to "beach-sex",
            "Bear" to "bear", "Bear Boy" to "bear-boy", "Bear Girl" to "bear-girl",
            "Beauty Mark" to "beauty-mark", "Bee Girl" to "bee-girl", "Bestiality" to "bestiality",
            "Bestiality / Zoophilia" to "bestiality-zoophilia", "Big Areola" to "big-areola", "Big Areolae" to "big-areolae",
            "Big Ass" to "big-ass", "Big Balls" to "big-balls", "Big Breasts" to "big-breasts",
            "Big Clit" to "big-clit", "Big Lips" to "big-lips", "Big Muscles" to "big-muscles",
            "Big Nipples" to "big-nipples", "Big Penis" to "big-penis", "Big Vagina" to "big-vagina",
            "Bike Shorts" to "bike-shorts", "Bikini" to "bikini", "Bird Girl" to "bird-girl",
            "Birth" to "birth", "Bisexual" to "bisexual", "Bite Mark" to "bite-mark",
            "Blackmail" to "blackmail", "Blind" to "blind", "Blindfold" to "blindfold",
            "Blood" to "blood", "Bloomers" to "bloomers", "Blow Job" to "blow-job",
            "Blowjob" to "blowjob", "Blowjob Face" to "blowjob-face", "Body Modification" to "body-modification",
            "Body Painting" to "body-painting", "Body Swap" to "body-swap", "Body Writing" to "body-writing",
            "BodyStocking" to "bodystocking", "Bodysuit" to "bodysuit", "Bondage" to "bondage",
            "Braces" to "braces", "Brain Fuck" to "brain-fuck", "Breast Expansion" to "breast-expansion",
            "Breast Feeding" to "breast-feeding", "Breast Reduction" to "breast-reduction", "Breast Sucking" to "breast-sucking",
            "Bride" to "bride", "Brother" to "brother", "Bukkake" to "bukkake",
            "Bull" to "bull", "Bunny Boy" to "bunny-boy", "Bunny Girl" to "bunny-girl",
            "Burping" to "burping", "Business Suit" to "business-suit", "Butler" to "butler",
            "Butt Plug" to "butt-plug", "Campus" to "campus", "Cannibalism" to "cannibalism",
            "Cartoon" to "cartoon", "Cashier" to "cashier", "Cat" to "cat",
            "Catboy" to "catboy", "Catfight" to "catfight", "Catgirl" to "catgirl",
            "CBT" to "cbt", "Centaur" to "centaur", "Cervix Penetration" to "cervix-penetration",
            "Cervix Prolapse" to "cervix-prolapse", "Chastity Belt" to "chastity-belt", "Cheating" to "cheating",
            "Cheerleader" to "cheerleader", "Chikan" to "chikan", "Chikan / Molestation" to "chikan-molestation",
            "Childhood Friend" to "childhood-friend", "Chinese Dress" to "chinese-dress", "Chloroform" to "chloroform",
            "Christmas" to "christmas", "Christmas / Xmas" to "christmas-xmas", "Clamp" to "clamp",
            "Classroom" to "classroom", "Clit Growth" to "clit-growth", "Clit Insertion" to "clit-insertion",
            "Clit Stimulation" to "clit-stimulation", "Clone" to "clone", "Closed Eyes" to "closed-eyes",
            "Clothed Female Naked Male" to "clothed-female-naked-male", "Clothed Female Nude Male" to "clothed-female-nude-male", "Clothed Male Nude Female" to "clothed-male-nude-female",
            "Clothed Paizuri" to "clothed-paizuri", "Clown" to "clown", "Coach" to "coach",
            "Cock Ring" to "cock-ring", "Cockphagia" to "cockphagia", "Cockslapping" to "cockslapping",
            "Collar" to "collar", "Collar / Choker" to "collar-choker", "Comedy" to "comedy",
            "Comic" to "comic", "Compilation" to "compilation", "Condom" to "condom",
            "Confinement" to "confinement", "Conjoined" to "conjoined", "Coprophagia" to "coprophagia",
            "Corpse" to "corpse", "Corruption" to "corruption", "Corset" to "corset",
            "Cosplay" to "cosplay", "Cosplaying" to "cosplaying", "Cousin" to "cousin",
            "Cow" to "cow", "Cow Girl" to "cow-girl", "Cowgirl" to "cowgirl",
            "Cowman" to "cowman", "Creampie" to "creampie", "Crime" to "crime",
            "Crossdressing" to "crossdressing", "Crotch Tattoo" to "crotch-tattoo", "Crotchless" to "crotchless",
            "Crown" to "crown", "Crying" to "crying", "Cum Bath" to "cum-bath",
            "Cum in Eye" to "cum-in-eye", "Cum Out Nose" to "cum-out-nose", "Cum Swap" to "cum-swap",
            "Cumflation" to "cumflation", "Cunnilingus" to "cunnilingus", "Cuntboy" to "cuntboy",
            "Cuntbusting" to "cuntbusting", "Dance" to "dance", "Dark Nipples" to "dark-nipples",
            "Dark Sclera" to "dark-sclera", "Dark Skin" to "dark-skin", "Daughter" to "daughter",
            "Deepthroat" to "deepthroat", "Deer" to "deer", "Deer Boy" to "deer-boy",
            "Deer Girl" to "deer-girl", "Defaced" to "defaced", "Defloration" to "defloration",
            "Demon" to "demon", "Demon / Devil" to "demon-devil", "Demon Boy" to "demon-boy",
            "Demon Girl" to "demon-girl", "Demon Girl / Succubus" to "demon-girl-succubus", "Denki Anma" to "denki-anma",
            "Detached Sleeves" to "detached-sleeves", "Devil" to "devil", "Diaper" to "diaper",
            "Dick Growth" to "dick-growth", "Dickgirl On Dickgirl" to "dickgirl-on-dickgirl", "Dickgirl On Female" to "dickgirl-on-female",
            "Dickgirl On Male" to "dickgirl-on-male", "Dickgirls Only" to "dickgirls-only", "Dicknipples" to "dicknipples",
            "Digital" to "digital", "DILF" to "dilf", "Dinosaur" to "dinosaur",
            "Dirty Old Man" to "dirty-old-man", "Dismantling" to "dismantling", "Dog" to "dog",
            "Dog Boy" to "dog-boy", "Dog Girl" to "dog-girl", "Doll" to "doll",
            "Doll Joints" to "doll-joints", "Dolphin" to "dolphin", "Domination Loss" to "domination-loss",
            "Donkey" to "donkey", "Double Anal" to "double-anal", "Double Blowjob" to "double-blowjob",
            "Double Penetration" to "double-penetration", "Double Vaginal" to "double-vaginal", "Dougi" to "dougi",
            "Dragon" to "dragon", "Drama" to "drama", "Drill Hair" to "drill-hair",
            "Drugs" to "drugs", "Drunk" to "drunk", "Ear Fuck" to "ear-fuck",
            "Eel" to "eel", "Egg Laying" to "egg-laying", "Eggs" to "eggs",
            "Elder Sister" to "elder-sister", "Electric Shocks" to "electric-shocks", "Elephant" to "elephant",
            "Elf" to "elf", "Emotionless Sex" to "emotionless-sex", "Enema" to "enema",
            "Exhibitionism" to "exhibitionism", "Exposed Clothing" to "exposed-clothing", "Extraneous Ads" to "extraneous-ads",
            "Eye Penetration" to "eye-penetration", "Eye-covering Bang" to "eye-covering-bang", "Eyemask" to "eyemask",
            "Eyepatch" to "eyepatch", "Facesitting" to "facesitting", "Facial Hair" to "facial-hair",
            "Fairy" to "fairy", "Family" to "family", "Fanny Packing" to "fanny-packing",
            "Fantasy" to "fantasy", "Farting" to "farting", "Father" to "father",
            "Female Friend" to "female-friend", "Female Professor" to "female-professor", "Females Only" to "females-only",
            "Femdom" to "femdom", "Feminization" to "feminization", "FFF Threesome" to "fff-threesome",
            "FFM Threesome" to "ffm-threesome", "FFT Threesome" to "fft-threesome", "Filming" to "filming",
            "Fingering" to "fingering", "First Person Perspective" to "first-person-perspective", "Fish" to "fish",
            "Fishnets" to "fishnets", "Fisting" to "fisting", "Focus Anal" to "focus-anal",
            "Focus Blowjob" to "focus-blowjob", "Focus Cunnilingus" to "focus-cunnilingus", "Focus Handjob" to "focus-handjob",
            "Focus Paizuri" to "focus-paizuri", "Food On Body" to "food-on-body", "Foot Insertion" to "foot-insertion",
            "Foot Licking" to "foot-licking", "Footjob" to "footjob", "Forbidden Content" to "forbidden-content",
            "Forced Exposure" to "forced-exposure", "Forniphilia" to "forniphilia", "Fox" to "fox",
            "Fox Boy" to "fox-boy", "Fox Girl" to "fox-girl", "Freckles" to "freckles",
            "Friends > Lovers" to "friends-gt-lovers", "Frog" to "frog", "Frog Boy" to "frog-boy",
            "Frog Girl" to "frog-girl", "Frottage" to "frottage", "Frotting" to "frotting",
            "Full Body Tattoo" to "full-body-tattoo", "Full Censorship" to "full-censorship", "Full Color" to "full-color",
            "Full Tour" to "full-tour", "Full-packaged Futanari" to "full-packaged-futanari", "Fundoshi" to "fundoshi",
            "Furry" to "furry", "Furry on Furry" to "furry-on-furry", "Futa on Female" to "futa-on-female",
            "Futa on Male" to "futa-on-male", "Futanari" to "futanari", "Futanari on Female" to "futanari-on-female",
            "Futanari on Futanari" to "futanari-on-futanari", "Futanari on Male" to "futanari-on-male", "Futanari Only" to "futanari-only",
            "Futanarization" to "futanarization", "Gag" to "gag", "Game" to "game",
            "Ganari Ryuu" to "ganari-ryuu", "Gang Rape" to "gang-rape", "Gangbang" to "gangbang",
            "Gaping" to "gaping", "Garter Belt" to "garter-belt", "Gasmask" to "gasmask",
            "Gender Bender" to "gender-bender", "Gender Change" to "gender-change", "Gender Morph" to "gender-morph",
            "Genital Piercing" to "genital-piercing", "Ghost" to "ghost", "Giant" to "giant",
            "Giant Sperm" to "giant-sperm", "Giantess" to "giantess", "Gigantic Breasts" to "gigantic-breasts",
            "Gijinka" to "gijinka", "Giraffe Girl" to "giraffe-girl", "Glasses" to "glasses",
            "Glory Hole" to "glory-hole", "Gloves" to "gloves", "Goat" to "goat",
            "Goblin" to "goblin", "Gokkun" to "gokkun", "Gorilla" to "gorilla",
            "Gossip" to "gossip", "Gothic" to "gothic", "Gothic Lolita" to "gothic-lolita",
            "Goudoushi" to "goudoushi", "Granddaughter" to "granddaughter", "Grandmother" to "grandmother",
            "Group" to "group", "Group Sex" to "group-sex", "Growth" to "growth",
            "Guro" to "guro", "Gyaru" to "gyaru", "Gyaru-OH" to "gyaru-oh",
            "Gym Storage Room" to "gym-storage-room", "Gymshorts" to "gymshorts", "Haigure" to "haigure",
            "Hair Buns" to "hair-buns", "Hairjob" to "hairjob", "Hairy" to "hairy",
            "Hairy Armpits" to "hairy-armpits", "Halo" to "halo", "Handicapped" to "handicapped",
            "Handjob" to "handjob", "Hanging" to "hanging", "Happy Sex" to "happy-sex",
            "Harem" to "harem", "Harness" to "harness", "Harpy" to "harpy",
            "Hat" to "hat", "Headless" to "headless", "Headphones" to "headphones",
            "Hentai" to "hentai", "Heterochromia" to "heterochromia", "Hidden Sex" to "hidden-sex",
            "Hidden Toy" to "hidden-toy", "High Heels" to "high-heels", "Hijab" to "hijab",
            "Historical" to "historical", "Hood" to "hood", "Horns" to "horns",
            "Horror" to "horror", "Horse" to "horse", "Horse Boy" to "horse-boy",
            "Horse Cock" to "horse-cock", "Horse Girl" to "horse-girl", "Hotpants" to "hotpants",
            "Huge Breasts" to "huge-breasts", "Huge Penis" to "huge-penis", "Human Cattle" to "human-cattle",
            "Human On Furry" to "human-on-furry", "Human Pet" to "human-pet", "Humiliation" to "humiliation",
            "Hyena Girl" to "hyena-girl", "Idol" to "idol", "Imouto" to "imouto",
            "Impregnation" to "impregnation", "Incest" to "incest", "Incomplete" to "incomplete",
            "Indian" to "indian", "Infantilism" to "infantilism", "Infirmary" to "infirmary",
            "Inflation" to "inflation", "Insect" to "insect", "Insect Boy" to "insect-boy",
            "Insect Girl" to "insect-girl", "Inseki" to "inseki", "Internal Urination" to "internal-urination",
            "Interracial" to "interracial", "Inverted Nipples" to "inverted-nipples", "Invisible" to "invisible",
            "Isekai" to "isekai", "Josei" to "josei", "Josou Seme" to "josou-seme",
            "Kangaroo" to "kangaroo", "Kappa" to "kappa", "Kemonomimi" to "kemonomimi",
            "Kigurumi Pajama" to "kigurumi-pajama", "Kimono" to "kimono", "Kindergarten Uniform" to "kindergarten-uniform",
            "Kissing" to "kissing", "Kneepit Sex" to "kneepit-sex", "Kneesocks" to "kneesocks",
            "Knight" to "knight", "Knotted Penis" to "knotted-penis", "Kodomo Doushi" to "kodomo-doushi",
            "Kodomo Only" to "kodomo-only", "Kunoichi" to "kunoichi", "Kuroneko" to "kuroneko",
            "Lab Coat" to "lab-coat", "Lactation" to "lactation", "Lamia" to "lamia",
            "Large Insertions" to "large-insertions", "Large Tattoo" to "large-tattoo", "Latex" to "latex",
            "Layer Cake" to "layer-cake", "Leash" to "leash", "Leg Lock" to "leg-lock",
            "Legjob" to "legjob", "Leotard" to "leotard", "Library" to "library",
            "Licking" to "licking", "Lingerie" to "lingerie", "Lion" to "lion",
            "Lioness" to "lioness", "Lipstick Mark" to "lipstick-mark", "Living Clothes" to "living-clothes",
            "Lizard Boy" to "lizard-boy", "Lizard Girl" to "lizard-girl", "Lizard Guy" to "lizard-guy",
            "Loli" to "loli", "Lolicon" to "lolicon", "Long Gloves" to "long-gloves",
            "Long Tongue" to "long-tongue", "Lotion" to "lotion", "Love Hotel" to "love-hotel",
            "Low Bestiality" to "low-bestiality", "Low Guro" to "low-guro", "Low Incest" to "low-incest",
            "Low Lolicon" to "low-lolicon", "Low Scat" to "low-scat", "Low Shotacon" to "low-shotacon",
            "Low Smegma" to "low-smegma", "Machine" to "machine", "Maggot" to "maggot",
            "Magic" to "magic", "Magical Girl" to "magical-girl", "Maid" to "maid",
            "Makeup" to "makeup", "Male On Dickgirl" to "male-on-dickgirl", "Male on Futanari" to "male-on-futanari",
            "Male Pregnancy" to "male-pregnancy", "Maledom" to "maledom", "Males Only" to "males-only",
            "Manhwa" to "manhwa", "Manhwa Porn" to "mature", "Mask" to "mask",
            "Masked Face" to "masked-face", "Masturbation" to "masturbation", "Mecha Boy" to "mecha-boy",
            "Mecha Girl" to "mecha-girl", "Megane Beam" to "megane-beam", "Menstruation" to "menstruation",
            "Mermaid" to "mermaid", "Merman" to "merman", "Mesugaki" to "mesugaki",
            "Mesuiki" to "mesuiki", "Metal Armor" to "metal-armor", "Midget" to "midget",
            "Miko" to "miko", "MILF" to "milf", "Military" to "military",
            "Milking" to "milking", "Mind Break" to "mind-break", "Mind Control" to "mind-control",
            "Minigirl" to "minigirl", "Miniguy" to "miniguy", "Minotaur" to "minotaur",
            "Missing Cover" to "missing-cover", "MMF Threesome" to "mmf-threesome", "MMM Threesome" to "mmm-threesome",
            "MMT Threesome" to "mmt-threesome", "Mojo" to "mojo", "Monkey" to "monkey",
            "Monkey Boy" to "monkey-boy", "Monkey Girl" to "monkey-girl", "Monoeye" to "monoeye",
            "Monster" to "monster", "Monster Girl" to "monster-girl", "Moral Degeneration" to "moral-degeneration",
            "Mosaic Censorship" to "mosaic-censorship", "Mother" to "mother", "Mouse" to "mouse",
            "Mouse Boy" to "mouse-boy", "Mouse Girl" to "mouse-girl", "Mouth Mask" to "mouth-mask",
            "Movie" to "movie", "MTF Threesome" to "mtf-threesome", "Multi-Work Series" to "multi-work-series",
            "Multimouth Blowjob" to "multimouth-blowjob", "Multipanel Sequence" to "multipanel-sequence", "Multiple Arms" to "multiple-arms",
            "Multiple Assjob" to "multiple-assjob", "Multiple Breasts" to "multiple-breasts", "Multiple Footjob" to "multiple-footjob",
            "Multiple Handjob" to "multiple-handjob", "Multiple Orgasms" to "multiple-orgasms", "Multiple Pairings" to "multiple-pairings",
            "Multiple Paizuri" to "multiple-paizuri", "Multiple Penises" to "multiple-penises", "Multiple Straddling" to "multiple-straddling",
            "Multiple Tails" to "multiple-tails", "Multiple Vaginas" to "multiple-vaginas", "Muscle" to "muscle",
            "Muscle Growth" to "muscle-growth", "Mushroom Girl" to "mushroom-girl", "Mute" to "mute",
            "Mystery" to "mystery", "Nakadashi" to "nakadashi", "Navel Birth" to "navel-birth",
            "Navel Fuck" to "navel-fuck", "Nazi" to "nazi", "Necrophilia" to "necrophilia",
            "Neighbour" to "neighbour", "Netorare" to "netorare", "Netorase" to "netorase",
            "Netori" to "netori", "Niece" to "niece", "Ninja" to "ninja",
            "Nipple Birth" to "nipple-birth", "Nipple Docking" to "nipple-docking", "Nipple Expansion" to "nipple-expansion",
            "Nipple Fuck" to "nipple-fuck", "Nipple Piercing" to "nipple-piercing", "Nipple Stimulation" to "nipple-stimulation",
            "Nipple Sucking" to "nipple-sucking", "No Penetration" to "no-penetration", "Non-H" to "non-h",
            "Non-h Imageset" to "non-h-imageset", "Non-nude" to "non-nude", "Nose Fuck" to "nose-fuck",
            "Nose Hook" to "nose-hook", "Novel" to "novel", "NTR" to "ntr",
            "Nudism" to "nudism", "Nudity Only" to "nudity-only", "Nun" to "nun",
            "Nurse" to "nurse", "Nyotaimori" to "nyotaimori", "Object Insertion Only" to "object-insertion-only",
            "Octopus" to "octopus", "Office" to "office", "Office Lady" to "office-lady",
            "Oil" to "oil", "Old Lady" to "old-lady", "Old Man" to "old-man",
            "Omorashi" to "omorashi", "Onahole" to "onahole", "Oni" to "oni",
            "Onsen" to "onsen", "Oppai Loli" to "oppai-loli", "Orc" to "orc",
            "Orgasm Denial" to "orgasm-denial", "Orgasm Torture" to "orgasm-torture", "Orgy" to "orgy",
            "Otokofutanari" to "otokofutanari", "Otter Girl" to "otter-girl", "Out of Order" to "out-of-order",
            "Outdoor" to "outdoor", "Oyakodon" to "oyakodon", "Painted Nails" to "painted-nails",
            "Paizuri" to "paizuri", "Panda Girl" to "panda-girl", "Panther" to "panther",
            "Pantyhose" to "pantyhose", "Pantyjob" to "pantyjob", "Parasite" to "parasite",
            "Pasties" to "pasties", "Pegasus" to "pegasus", "Pegging" to "pegging",
            "Penis Birth" to "penis-birth", "Penis Bumps" to "penis-bumps", "Penis Enlargement" to "penis-enlargement",
            "Penis Reduction" to "penis-reduction", "Personality Excretion" to "personality-excretion", "Petplay" to "petplay",
            "Petrification" to "petrification", "Pettanko" to "pettanko", "Phimosis" to "phimosis",
            "Phone Sex" to "phone-sex", "Piercing" to "piercing", "Pig" to "pig",
            "Pig Girl" to "pig-girl", "Pig Man" to "pig-man", "Pillory" to "pillory",
            "Pirate" to "pirate", "Piss Drinking" to "piss-drinking", "Pixie Cut" to "pixie-cut",
            "Plant Girl" to "plant-girl", "Pole Dancing" to "pole-dancing", "Policeman" to "policeman",
            "Policewoman" to "policewoman", "Ponygirl" to "ponygirl", "Ponytail" to "ponytail",
            "Poor Grammar" to "poor-grammar", "Poor Translation" to "poor-translation", "Porn Game" to "porn-game",
            "Possession" to "possession", "Pregnant" to "pregnant", "Prehensile Hair" to "prehensile-hair",
            "Priest" to "priest", "Princess" to "princess", "Principal" to "principal",
            "Prolapse" to "prolapse", "Property Tag" to "property-tag", "Prostate Massage" to "prostate-massage",
            "Prostitution" to "prostitution", "Psychological" to "psychological", "Pubic Stubble" to "pubic-stubble",
            "Public Use" to "public-use", "Rabbit" to "rabbit", "Raccoon Boy" to "raccoon-boy",
            "Raccoon Girl" to "raccoon-girl", "Race Queen" to "race-queen", "Racoon Boy" to "racoon-boy",
            "Racoon Girl" to "racoon-girl", "Randoseru" to "randoseru", "Rape" to "rape",
            "Real Doll" to "real-doll", "Redraw" to "redraw", "REPLACE WITH SHORT HAIR" to "replace-with-short-hair",
            "Replaced" to "replaced", "Reptile" to "reptile", "Retractable Penis" to "retractable-penis",
            "Retro" to "retro", "Revenge" to "revenge", "Reverse Harem" to "reverse-harem",
            "Reverse Netorare" to "reverse-netorare", "Reverse Rape" to "reverse-rape", "Reverse Spitroast" to "reverse-spitroast",
            "Rewrite" to "rewrite", "Rimjob" to "rimjob", "Robot" to "robot",
            "Robot Girl" to "robot-girl", "Romance" to "romance", "Rough Grammar" to "rough-grammar",
            "Rough Translation" to "rough-translation", "Ruined Orgasm" to "ruined-orgasm", "Ruko Kominato" to "ruko-kominato",
            "Ryona" to "ryona", "Sagging Breasts" to "sagging-breasts", "Saliva" to "saliva",
            "Sample" to "sample", "Sarashi" to "sarashi", "Sari" to "sari",
            "Sauna" to "sauna", "Scanmark" to "scanmark", "Scar" to "scar",
            "Scat" to "scat", "Scat Insertion" to "scat-insertion", "School Gym Uniform" to "school-gym-uniform",
            "School Life" to "school-life", "School Swimsuit" to "school-swimsuit", "School Uniform" to "school-uniform",
            "Schoolboy Uniform" to "schoolboy-uniform", "Schoolgirl Uniform" to "schoolgirl-uniform", "Sci-Fi" to "sci-fi",
            "Scrotal Lingerie" to "scrotal-lingerie", "Secret Relationship" to "secret-relationship", "Seinen" to "seinen",
            "Selfcest" to "selfcest", "Senior/Junior" to "senior-junior", "Sentou" to "sentou",
            "Sex Toys" to "sex-toys", "Shapening" to "shapening", "Shared Senses" to "shared-senses",
            "Shark" to "shark", "Shark Boy" to "shark-boy", "Shark Girl" to "shark-girl",
            "Shaved Head" to "shaved-head", "Shaving" to "shaving", "Sheep" to "sheep",
            "Sheep Boy" to "sheep-boy", "Sheep Girl" to "sheep-girl", "Shemale" to "shemale",
            "Shibari" to "shibari", "Shimaidon" to "shimaidon", "Shimapan" to "shimapan",
            "Short Hair" to "short-hair", "Shota" to "shota", "Shotacon" to "shotacon",
            "Shoujo" to "shoujo", "Shounen" to "shounen", "Shrinking" to "shrinking",
            "Sister" to "sister", "Sixty-Nine" to "sixty-nine", "Sketch Lines" to "sketch-lines",
            "Skinsuit" to "skinsuit", "Slave" to "slave", "Sleeping" to "sleeping",
            "Slice of Life" to "slice-of-life", "Slime" to "slime", "Slime Boy" to "slime-boy",
            "Slime Girl" to "slime-girl", "Slug" to "slug", "Slut" to "slut",
            "Small Breasts" to "small-breasts", "Small Penis" to "small-penis", "Smalldom" to "smalldom",
            "Smegma" to "smegma", "Smell" to "smell", "Smoking" to "smoking",
            "Snail Girl" to "snail-girl", "Snake" to "snake", "Snake Boy" to "snake-boy",
            "Snake Girl" to "snake-girl", "Snuff" to "snuff", "Sockjob" to "sockjob",
            "Softcore" to "softcore", "Sole" to "sole", "Sole Dickgirl" to "sole-dickgirl",
            "Sole Female" to "sole-female", "Sole Futanari" to "sole-futanari", "Sole Male" to "sole-male",
            "Sole Pussyboy" to "sole-pussyboy", "Solo Action" to "solo-action", "Soul Calibur" to "soul-calibur",
            "Soushuuhen" to "soushuuhen", "Spanking" to "spanking", "Spats" to "spats",
            "Speculum" to "speculum", "Speechless" to "speechless", "Spider" to "spider",
            "Spider Girl" to "spider-girl", "Spitroast" to "spitroast", "Split Tongue" to "split-tongue",
            "Sports" to "sports", "Squid Boy" to "squid-boy", "Squid Girl" to "squid-girl",
            "Squirrel Boy" to "squirrel-boy", "Squirrel Girl" to "squirrel-girl", "Squirting" to "squirting",
            "SSBBM" to "ssbbm", "SSBBW" to "ssbbw", "Stewardess" to "stewardess",
            "Stirrup Legwear" to "stirrup-legwear", "Stockings" to "stockings", "Stomach Deformation" to "stomach-deformation",
            "Story Arc" to "story-arc", "Straight Shota" to "straight-shota", "Straitjacket" to "straitjacket",
            "Strap-on" to "strap-on", "Stretching" to "stretching", "Stripping" to "stripping",
            "Stuck In Wall" to "stuck-in-wall", "Succubus" to "succubus", "Sumata" to "sumata",
            "Sundress" to "sundress", "Sunglasses" to "sunglasses", "Superhero" to "superhero",
            "Superheroine" to "superheroine", "Supernatural" to "supernatural", "Suspended" to "suspended",
            "Sweating" to "sweating", "Swimming Pool" to "swimming-pool", "Swimsuit" to "swimsuit",
            "Swinging" to "swinging", "Syringe" to "syringe", "Tabi Socks" to "tabi-socks",
            "Table Masturbation" to "table-masturbation", "Tail" to "tail", "Tail Plug" to "tail-plug",
            "Tailjob" to "tailjob", "Tailphagia" to "tailphagia", "Tall Girl" to "tall-girl",
            "Tall Man" to "tall-man", "Tankoubon" to "tankoubon", "Tanlines" to "tanlines",
            "Tattoo" to "tattoo", "Teacher" to "teacher", "Tentacles" to "tentacles",
            "Thick Eyebrows" to "thick-eyebrows", "Thigh High Boots" to "thigh-high-boots", "Threesome" to "threesome",
            "Thriller" to "thriller", "Tiara" to "tiara", "Tickling" to "tickling",
            "Tiger" to "tiger", "Tights" to "tights", "Time Stop" to "time-stop",
            "Toddlercon" to "toddlercon", "Tokusatsu" to "tokusatsu", "Tomboy" to "tomboy",
            "Tomgirl" to "tomgirl", "Tooth Brushing" to "tooth-brushing", "Torture" to "torture",
            "Tracksuit" to "tracksuit", "Tragedy" to "tragedy", "Trampling" to "trampling",
            "Transformation" to "transformation", "Transparent Clothing" to "transparent-clothing", "Trap" to "trap",
            "Tribadism" to "tribadism", "Triple Anal" to "triple-anal", "Triple Penetration" to "triple-penetration",
            "Triple Vaginal" to "triple-vaginal", "Tsundere" to "tsundere", "TTF Threesome" to "ttf-threesome",
            "TTM Threesome" to "ttm-threesome", "TTT Threesome" to "ttt-threesome", "Tube" to "tube",
            "Turtle" to "turtle", "Tutor" to "tutor", "TV Show" to "tv-show",
            "Twins" to "twins", "Twintails" to "twintails", "Ugly Bastard" to "ugly-bastard",
            "Unbirth" to "unbirth", "Uncensored" to "uncensored", "Uncle" to "uncle",
            "Underwater" to "underwater", "Underwater Sex" to "underwater-sex", "Unicorn" to "unicorn",
            "Unusual Eyebrows" to "unusual-eyebrows", "Unusual Insertions" to "unusual-insertions", "Unusual Pupils" to "unusual-pupils",
            "Unusual Teeth" to "unusual-teeth", "Updating" to "updating", "Urethra Insertion" to "urethra-insertion",
            "Urination" to "urination", "Vacbed" to "vacbed", "Vaginal Birth" to "vaginal-birth",
            "Vaginal Sticker" to "vaginal-sticker", "Vampire" to "vampire", "Vanilla" to "vanilla",
            "Variant Set" to "variant-set", "Very Long Hair" to "very-long-hair", "Video" to "video",
            "Violence" to "violence", "Virginity" to "virginity", "Vomit" to "vomit",
            "Vore" to "vore", "Voyeurism" to "voyeurism", "VTuber" to "vtuber",
            "Waiter" to "waiter", "Waitress" to "waitress", "Watermarked" to "watermarked",
            "Webtoon" to "webtoon", "Weight Gain" to "weight-gain", "Western" to "western",
            "Western Cg" to "western-cg", "Western Imageset" to "western-imageset", "Wet Clothes" to "wet-clothes",
            "Whip" to "whip", "Widow" to "widow", "Widower" to "widower",
            "Wingjob" to "wingjob", "Wings" to "wings", "Witch" to "witch",
            "Wolf" to "wolf", "Wolf Boy" to "wolf-boy", "Wolf Girl" to "wolf-girl",
            "Wooden Horse" to "wooden-horse", "Work Life" to "work-life", "Worm" to "worm",
            "Wormhole" to "wormhole", "Wrestling" to "wrestling", "X-RAY" to "x-ray",
            "Yandere" to "yandere", "Yaoi" to "yaoi", "Yuri" to "yuri",
            "Zebra" to "zebra", "Zombie" to "zombie",
        ),
    )

    override fun getFilterList(): FilterList = FilterList(
        eu.kanade.tachiyomi.source.model.Filter.Header(
            "Genre tercentang digabung (OR); situs hanya " +
                "mendukung satu genre per permintaan",
        ),
        SortFilter(),
        GenreGroup(),
    )


    override suspend fun getPopularManga(page: Int): MangasPage =
        listPage(page, "order_by=views")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listPage(page, "order_by=lastest")

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        // Checklist 31 Dec 2026: 896 genre arsip
        // /manga-list/<slug> satu saja (koma/plus 400),
        // multi = gabungan/OR tiap genre label jujur,
        // sort order_by gabung tiap fetch. Query teks +
        // genre error terlihat (search= tidak memfilter).
        val q = query.trim()
        val genres = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.values.orEmpty()
        val sort = filters.filterIsInstance<SortFilter>()
            .firstOrNull()?.value ?: "views"
        if (q.isNotBlank()) {
            if (genres.isNotEmpty()) {
                throw IOException(
                    "Kosongkan pencarian untuk memakai filter " +
                        "genre / clear search to use genre filter",
                )
            }
            return listPage(
                page,
                "search=" + URLEncoder.encode(q, "UTF-8"),
            )
        }
        if (genres.isEmpty()) {
            return listPage(page, "order_by=$sort")
        }
        if (genres.size > 12) {
            throw IOException(
                "Maksimal 12 genre sekaligus / max 12 genres",
            )
        }
        val mangas = mutableListOf<SManga>()
        var hasNext = false
        for (genre in genres) {
            val path = if (page > 1) {
                "/manga-list/$genre/$page"
            } else {
                "/manga-list/$genre"
            }
            val doc = fetchDocument("$baseUrl$path?order_by=$sort")
            mangas += parseCards(doc)
            if (doc.select("a[href]").any {
                    it.attr("href")
                        .contains("/manga-list/$genre/${page + 1}")
                }
            ) {
                hasNext = true
            }
        }
        val deduped = mangas.distinctBy { it.url }
        if (deduped.isEmpty() && page == 1) {
            throw IOException("Genre kosong / empty genre")
        }
        return MangasPage(deduped, deduped.isNotEmpty() && hasNext)
    }

    private suspend fun listPage(page: Int, params: String): MangasPage {
        val path = if (page > 1) "/list-manga/$page" else "/list-manga"
        val doc = fetchDocument("$baseUrl$path?$params")
        val mangas = parseCards(doc)
        if (mangas.isEmpty() && page == 1) {
            throw IOException(
                "Daftar kosong / empty list — buka situs di " +
                    "WebView dulu / open the site in WebView " +
                    "first: $baseUrl/",
            )
        }
        val hasNext = doc.select("a[href]").any {
            it.attr("href").contains("/list-manga/${page + 1}")
        }
        return MangasPage(mangas, hasNext)
    }

    private fun parseCards(doc: Document): List<SManga> =
        doc.select(".story_item").mapNotNull { card ->
            val titleLink = card.selectFirst(".mg_name a")
                ?: return@mapNotNull null
            val title = titleLink.text().trim()
            // The "New" badge (alt="New", /new.gif) is never a title.
            if (title.isBlank() || title.equals("New", true)) {
                return@mapNotNull null
            }
            val href = titleLink.attr("href")
            val url = href.substringAfter(baseUrl)
                .substringBefore("?").trimEnd('/')
            if (!url.startsWith("/comic/")) return@mapNotNull null
            val cover = card.selectFirst(".story_images img")
                ?.let { it.attr("src").ifBlank { it.attr("data-src") } }
                ?.takeIf { it.isNotBlank() && !it.contains("new.gif") }
                ?.replace("http://", "https://")
            SManga.create().also { manga ->
                manga.title = title
                manga.url = url
                manga.thumbnail_url = cover
            }
        }.distinctBy { it.url }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val title = doc.selectFirst(".detail_name h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() } ?: manga.title
        val info = mutableMapOf<String, String>()
        doc.select(".detail_listInfo .item").forEach { item ->
            val label = item.selectFirst(".info_label")?.text()
                ?.trim()?.lowercase(Locale.US).orEmpty()
            val value = item.selectFirst(".info_value")?.text()?.trim().orEmpty()
            if (label.isNotBlank() && value.isNotBlank()) info[label] = value
        }
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc
                    .selectFirst(".detail_avatar img")
                    ?.attr("src")?.replace("http://", "https://")
                    ?.takeIf { it.isNotBlank() }
                    ?: manga.thumbnail_url
                created.author = info["author"]
                    ?.takeIf { !it.equals("Updating", true) }
                created.artist = info["artist"]
                    ?.takeIf { !it.equals("Updating", true) }
                created.genre = doc
                    .select(".detail_listInfo a[href*=/manga-list/]")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.description = info["other name"]
                    ?.let { "Other name: $it" }
                created.status = when {
                    info["status"]?.contains("On Going", true) == true ->
                        SManga.ONGOING
                    info["status"]?.contains("Complete", true) == true ->
                        SManga.COMPLETED
                    else -> SManga.UNKNOWN
                }
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select(".chapter_box li").mapNotNull { li ->
                val link = li.selectFirst("a.chapter_num")
                    ?: return@mapNotNull null
                val href = link.attr("href")
                val url = href.substringAfter(baseUrl)
                    .substringBefore("?").trimEnd('/')
                if (!url.startsWith("/comic/")) return@mapNotNull null
                SChapter.create().also { chapter ->
                    chapter.url = url
                    chapter.name = link.text().trim()
                        .removePrefix("#").trim()
                        .ifBlank { "Chapter" }
                    chapter.date_upload = li.select(".chapter_info")
                        .firstOrNull()?.text()?.let { parseDate(it) } ?: 0L
                }
            }.distinctBy { it.url }.ifEmpty {
                throw IOException(
                    "Tidak ada chapter / no chapters found — " +
                        "${manga.url}",
                )
            }
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val doc = fetchDocument(url)
        val html = doc.html()
        val encoded = SLIDES_REGEX.find(html)?.groupValues?.get(1)
            ?.let { block ->
                QUOTED_REGEX.findAll(block).map { it.groupValues[1] }.toList()
            }.orEmpty()
        var images = encoded.mapNotNull { entry ->
            try {
                String(Base64.decode(entry, Base64.DEFAULT)).trim()
                    .takeIf { it.startsWith("http") }
            } catch (e: Exception) {
                null
            }
        }.distinct()
        if (images.isEmpty()) {
            images = doc.select(
                "#chapter_boxImages img, .image_story img, img.image-chapter",
            ).map { it.attr("src").ifBlank { it.attr("data-src") } }
                .filter { it.startsWith("http") }
                .distinct()
        }
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images found — " +
                    "buka chapter di WebView / open the chapter in " +
                    "WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, url, imageUrl.replace("http://", "https://"))
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun parseDate(text: String): Long = try {
        SimpleDateFormat("dd-MM-yyyy", Locale.US)
            .parse(text.trim())?.time ?: 0L
    } catch (e: Exception) {
        0L
    }

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        if (body.contains("Just a moment...")) {
            throw IOException(
                "Cloudflare meminta verifikasi — buka situs di " +
                    "WebView, selesaikan, lalu coba lagi / " +
                    "Cloudflare check, open the site in WebView " +
                    "first: $baseUrl/",
            )
        }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        if (e.message?.contains("HTTP 429") == true) {
            throw IOException(
                "Situs membatasi permintaan (HTTP 429) — tunggu " +
                    "sebentar lalu coba lagi / rate limited, wait " +
                    "and retry: $url",
                e,
            )
        }
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        private val GENRES: List<Pair<String, String>> = listOf(
            "3D" to "3d",
            "4-Koma" to "4-koma",
            "Abortion" to "abortion",
            "Absorption" to "absorption",
            "Action" to "action",
            "Additional Eyes" to "additional-eyes",
            "Adventitious Mouth" to "adventitious-mouth",
            "Adventitious Penis" to "adventitious-penis",
            "Adventitious Vagina" to "adventitious-vagina",
            "Adventure" to "adventure",
            "Afro" to "afro",
            "Age Gap" to "age-gap",
            "Age Progression" to "age-progression",
            "Age Regression" to "age-regression",
            "Ahegao" to "ahegao",
            "Ai Generated" to "ai-generated",
            "Albino" to "albino",
            "Alien" to "alien",
            "Alien Girl" to "alien-girl",
            "All The Way Through" to "all-the-way-through",
            "Already Uploaded" to "already-uploaded",
            "Amputee" to "amputee",
            "Anal" to "anal",
            "Anal Birth" to "anal-birth",
            "Anal Intercourse" to "anal-intercourse",
            "Anal Prolapse" to "anal-prolapse",
            "Analphagia" to "analphagia",
            "Angel" to "angel",
            "Animal Ears" to "animal-ears",
            "Animal on Animal" to "animal-on-animal",
            "Animal On Furry" to "animal-on-furry",
            "Animated" to "animated",
            "Anime" to "anime",
            "Animegao" to "animegao",
            "Anorexic" to "anorexic",
            "Anthology" to "anthology",
            "Apparel Bukkake" to "apparel-bukkake",
            "Apron" to "apron",
            "Armpit Licking" to "armpit-licking",
            "Armpit Sex" to "armpit-sex",
            "Artbook" to "artbook",
            "Asphyxiation" to "asphyxiation",
            "Asphyxiation / Smothering" to "asphyxiation-smothering",
            "Ass Expansion" to "ass-expansion",
            "Assjob" to "assjob",
            "Aunt" to "aunt",
            "Autofellatio" to "autofellatio",
            "Autopaizuri" to "autopaizuri",
            "Bald" to "bald",
            "Ball Caressing" to "ball-caressing",
            "Ball Sucking" to "ball-sucking",
            "Ball-less Shemale" to "ball-less-shemale",
            "Balljob" to "balljob",
            "Balls Expansion" to "balls-expansion",
            "Bandages" to "bandages",
            "Bandaid" to "bandaid",
            "Bat Girl" to "bat-girl",
            "Bathing Room" to "bathing-room",
            "Bathroom Sex" to "bathroom-sex",
            "BBM" to "bbm",
            "BBM / Fat Guy" to "bbm-fat-guy",
            "BBW" to "bbw",
            "BBW / Chubby / Fat Woman" to "bbw-chubby-fat-woman",
            "BDSM" to "bdsm",
            "Beach" to "beach",
            "Beach Sex" to "beach-sex",
            "Bear" to "bear",
            "Bear Boy" to "bear-boy",
            "Bear Girl" to "bear-girl",
            "Beauty Mark" to "beauty-mark",
            "Bee Girl" to "bee-girl",
            "Bestiality" to "bestiality",
            "Bestiality / Zoophilia" to "bestiality-zoophilia",
            "Big Areola" to "big-areola",
            "Big Areolae" to "big-areolae",
            "Big Ass" to "big-ass",
            "Big Balls" to "big-balls",
            "Big Breasts" to "big-breasts",
            "Big Clit" to "big-clit",
            "Big Lips" to "big-lips",
            "Big Muscles" to "big-muscles",
            "Big Nipples" to "big-nipples",
            "Big Penis" to "big-penis",
            "Big Vagina" to "big-vagina",
            "Bike Shorts" to "bike-shorts",
            "Bikini" to "bikini",
            "Bird Girl" to "bird-girl",
            "Birth" to "birth",
            "Bisexual" to "bisexual",
            "Bite Mark" to "bite-mark",
            "Blackmail" to "blackmail",
            "Blind" to "blind",
            "Blindfold" to "blindfold",
            "Blood" to "blood",
            "Bloomers" to "bloomers",
            "Blow Job" to "blow-job",
            "Blowjob" to "blowjob",
            "Blowjob Face" to "blowjob-face",
            "Body Modification" to "body-modification",
            "Body Painting" to "body-painting",
            "Body Swap" to "body-swap",
            "Body Writing" to "body-writing",
            "BodyStocking" to "bodystocking",
            "Bodysuit" to "bodysuit",
            "Bondage" to "bondage",
            "Braces" to "braces",
            "Brain Fuck" to "brain-fuck",
            "Breast Expansion" to "breast-expansion",
            "Breast Feeding" to "breast-feeding",
            "Breast Reduction" to "breast-reduction",
            "Breast Sucking" to "breast-sucking",
            "Bride" to "bride",
            "Brother" to "brother",
            "Bukkake" to "bukkake",
            "Bull" to "bull",
            "Bunny Boy" to "bunny-boy",
            "Bunny Girl" to "bunny-girl",
            "Burping" to "burping",
            "Business Suit" to "business-suit",
            "Butler" to "butler",
            "Butt Plug" to "butt-plug",
            "Campus" to "campus",
            "Cannibalism" to "cannibalism",
            "Cartoon" to "cartoon",
            "Cashier" to "cashier",
            "Cat" to "cat",
            "Catboy" to "catboy",
            "Catfight" to "catfight",
            "Catgirl" to "catgirl",
            "CBT" to "cbt",
            "Centaur" to "centaur",
            "Cervix Penetration" to "cervix-penetration",
            "Cervix Prolapse" to "cervix-prolapse",
            "Chastity Belt" to "chastity-belt",
            "Cheating" to "cheating",
            "Cheerleader" to "cheerleader",
            "Chikan" to "chikan",
            "Chikan / Molestation" to "chikan-molestation",
            "Childhood Friend" to "childhood-friend",
            "Chinese Dress" to "chinese-dress",
            "Chloroform" to "chloroform",
            "Christmas" to "christmas",
            "Christmas / Xmas" to "christmas-xmas",
            "Clamp" to "clamp",
            "Classroom" to "classroom",
            "Clit Growth" to "clit-growth",
            "Clit Insertion" to "clit-insertion",
            "Clit Stimulation" to "clit-stimulation",
            "Clone" to "clone",
            "Closed Eyes" to "closed-eyes",
            "Clothed Female Naked Male" to "clothed-female-naked-male",
            "Clothed Female Nude Male" to "clothed-female-nude-male",
            "Clothed Male Nude Female" to "clothed-male-nude-female",
            "Clothed Paizuri" to "clothed-paizuri",
            "Clown" to "clown",
            "Coach" to "coach",
            "Cock Ring" to "cock-ring",
            "Cockphagia" to "cockphagia",
            "Cockslapping" to "cockslapping",
            "Collar" to "collar",
            "Collar / Choker" to "collar-choker",
            "Comedy" to "comedy",
            "Comic" to "comic",
            "Compilation" to "compilation",
            "Condom" to "condom",
            "Confinement" to "confinement",
            "Conjoined" to "conjoined",
            "Coprophagia" to "coprophagia",
            "Corpse" to "corpse",
            "Corruption" to "corruption",
            "Corset" to "corset",
            "Cosplay" to "cosplay",
            "Cosplaying" to "cosplaying",
            "Cousin" to "cousin",
            "Cow" to "cow",
            "Cow Girl" to "cow-girl",
            "Cowgirl" to "cowgirl",
            "Cowman" to "cowman",
            "Creampie" to "creampie",
            "Crime" to "crime",
            "Crossdressing" to "crossdressing",
            "Crotch Tattoo" to "crotch-tattoo",
            "Crotchless" to "crotchless",
            "Crown" to "crown",
            "Crying" to "crying",
            "Cum Bath" to "cum-bath",
            "Cum in Eye" to "cum-in-eye",
            "Cum Out Nose" to "cum-out-nose",
            "Cum Swap" to "cum-swap",
            "Cumflation" to "cumflation",
            "Cunnilingus" to "cunnilingus",
            "Cuntboy" to "cuntboy",
            "Cuntbusting" to "cuntbusting",
            "Dance" to "dance",
            "Dark Nipples" to "dark-nipples",
            "Dark Sclera" to "dark-sclera",
            "Dark Skin" to "dark-skin",
            "Daughter" to "daughter",
            "Deepthroat" to "deepthroat",
            "Deer" to "deer",
            "Deer Boy" to "deer-boy",
            "Deer Girl" to "deer-girl",
            "Defaced" to "defaced",
            "Defloration" to "defloration",
            "Demon" to "demon",
            "Demon / Devil" to "demon-devil",
            "Demon Boy" to "demon-boy",
            "Demon Girl" to "demon-girl",
            "Demon Girl / Succubus" to "demon-girl-succubus",
            "Denki Anma" to "denki-anma",
            "Detached Sleeves" to "detached-sleeves",
            "Devil" to "devil",
            "Diaper" to "diaper",
            "Dick Growth" to "dick-growth",
            "Dickgirl On Dickgirl" to "dickgirl-on-dickgirl",
            "Dickgirl On Female" to "dickgirl-on-female",
            "Dickgirl On Male" to "dickgirl-on-male",
            "Dickgirls Only" to "dickgirls-only",
            "Dicknipples" to "dicknipples",
            "Digital" to "digital",
            "DILF" to "dilf",
            "Dinosaur" to "dinosaur",
            "Dirty Old Man" to "dirty-old-man",
            "Dismantling" to "dismantling",
            "Dog" to "dog",
            "Dog Boy" to "dog-boy",
            "Dog Girl" to "dog-girl",
            "Doll" to "doll",
            "Doll Joints" to "doll-joints",
            "Dolphin" to "dolphin",
            "Domination Loss" to "domination-loss",
            "Donkey" to "donkey",
            "Double Anal" to "double-anal",
            "Double Blowjob" to "double-blowjob",
            "Double Penetration" to "double-penetration",
            "Double Vaginal" to "double-vaginal",
            "Dougi" to "dougi",
            "Dragon" to "dragon",
            "Drama" to "drama",
            "Drill Hair" to "drill-hair",
            "Drugs" to "drugs",
            "Drunk" to "drunk",
            "Ear Fuck" to "ear-fuck",
            "Eel" to "eel",
            "Egg Laying" to "egg-laying",
            "Eggs" to "eggs",
            "Elder Sister" to "elder-sister",
            "Electric Shocks" to "electric-shocks",
            "Elephant" to "elephant",
            "Elf" to "elf",
            "Emotionless Sex" to "emotionless-sex",
            "Enema" to "enema",
            "Exhibitionism" to "exhibitionism",
            "Exposed Clothing" to "exposed-clothing",
            "Extraneous Ads" to "extraneous-ads",
            "Eye Penetration" to "eye-penetration",
            "Eye-covering Bang" to "eye-covering-bang",
            "Eyemask" to "eyemask",
            "Eyepatch" to "eyepatch",
            "Facesitting" to "facesitting",
            "Facial Hair" to "facial-hair",
            "Fairy" to "fairy",
            "Family" to "family",
            "Fanny Packing" to "fanny-packing",
            "Fantasy" to "fantasy",
            "Farting" to "farting",
            "Father" to "father",
            "Female Friend" to "female-friend",
            "Female Professor" to "female-professor",
            "Females Only" to "females-only",
            "Femdom" to "femdom",
            "Feminization" to "feminization",
            "FFF Threesome" to "fff-threesome",
            "FFM Threesome" to "ffm-threesome",
            "FFT Threesome" to "fft-threesome",
            "Filming" to "filming",
            "Fingering" to "fingering",
            "First Person Perspective" to "first-person-perspective",
            "Fish" to "fish",
            "Fishnets" to "fishnets",
            "Fisting" to "fisting",
            "Focus Anal" to "focus-anal",
            "Focus Blowjob" to "focus-blowjob",
            "Focus Cunnilingus" to "focus-cunnilingus",
            "Focus Handjob" to "focus-handjob",
            "Focus Paizuri" to "focus-paizuri",
            "Food On Body" to "food-on-body",
            "Foot Insertion" to "foot-insertion",
            "Foot Licking" to "foot-licking",
            "Footjob" to "footjob",
            "Forbidden Content" to "forbidden-content",
            "Forced Exposure" to "forced-exposure",
            "Forniphilia" to "forniphilia",
            "Fox" to "fox",
            "Fox Boy" to "fox-boy",
            "Fox Girl" to "fox-girl",
            "Freckles" to "freckles",
            "Friends > Lovers" to "friends-gt-lovers",
            "Frog" to "frog",
            "Frog Boy" to "frog-boy",
            "Frog Girl" to "frog-girl",
            "Frottage" to "frottage",
            "Frotting" to "frotting",
            "Full Body Tattoo" to "full-body-tattoo",
            "Full Censorship" to "full-censorship",
            "Full Color" to "full-color",
            "Full Tour" to "full-tour",
            "Full-packaged Futanari" to "full-packaged-futanari",
            "Fundoshi" to "fundoshi",
            "Furry" to "furry",
            "Furry on Furry" to "furry-on-furry",
            "Futa on Female" to "futa-on-female",
            "Futa on Male" to "futa-on-male",
            "Futanari" to "futanari",
            "Futanari on Female" to "futanari-on-female",
            "Futanari on Futanari" to "futanari-on-futanari",
            "Futanari on Male" to "futanari-on-male",
            "Futanari Only" to "futanari-only",
            "Futanarization" to "futanarization",
            "Gag" to "gag",
            "Game" to "game",
            "Ganari Ryuu" to "ganari-ryuu",
            "Gang Rape" to "gang-rape",
            "Gangbang" to "gangbang",
            "Gaping" to "gaping",
            "Garter Belt" to "garter-belt",
            "Gasmask" to "gasmask",
            "Gender Bender" to "gender-bender",
            "Gender Change" to "gender-change",
            "Gender Morph" to "gender-morph",
            "Genital Piercing" to "genital-piercing",
            "Ghost" to "ghost",
            "Giant" to "giant",
            "Giant Sperm" to "giant-sperm",
            "Giantess" to "giantess",
            "Gigantic Breasts" to "gigantic-breasts",
            "Gijinka" to "gijinka",
            "Giraffe Girl" to "giraffe-girl",
            "Glasses" to "glasses",
            "Glory Hole" to "glory-hole",
            "Gloves" to "gloves",
            "Goat" to "goat",
            "Goblin" to "goblin",
            "Gokkun" to "gokkun",
            "Gorilla" to "gorilla",
            "Gossip" to "gossip",
            "Gothic" to "gothic",
            "Gothic Lolita" to "gothic-lolita",
            "Goudoushi" to "goudoushi",
            "Granddaughter" to "granddaughter",
            "Grandmother" to "grandmother",
            "Group" to "group",
            "Group Sex" to "group-sex",
            "Growth" to "growth",
            "Guro" to "guro",
            "Gyaru" to "gyaru",
            "Gyaru-OH" to "gyaru-oh",
            "Gym Storage Room" to "gym-storage-room",
            "Gymshorts" to "gymshorts",
            "Haigure" to "haigure",
            "Hair Buns" to "hair-buns",
            "Hairjob" to "hairjob",
            "Hairy" to "hairy",
            "Hairy Armpits" to "hairy-armpits",
            "Halo" to "halo",
            "Handicapped" to "handicapped",
            "Handjob" to "handjob",
            "Hanging" to "hanging",
            "Happy Sex" to "happy-sex",
            "Harem" to "harem",
            "Harness" to "harness",
            "Harpy" to "harpy",
            "Hat" to "hat",
            "Headless" to "headless",
            "Headphones" to "headphones",
            "Hentai" to "hentai",
            "Heterochromia" to "heterochromia",
            "Hidden Sex" to "hidden-sex",
            "Hidden Toy" to "hidden-toy",
            "High Heels" to "high-heels",
            "Hijab" to "hijab",
            "Historical" to "historical",
            "Hood" to "hood",
            "Horns" to "horns",
            "Horror" to "horror",
            "Horse" to "horse",
            "Horse Boy" to "horse-boy",
            "Horse Cock" to "horse-cock",
            "Horse Girl" to "horse-girl",
            "Hotpants" to "hotpants",
            "Huge Breasts" to "huge-breasts",
            "Huge Penis" to "huge-penis",
            "Human Cattle" to "human-cattle",
            "Human On Furry" to "human-on-furry",
            "Human Pet" to "human-pet",
            "Humiliation" to "humiliation",
            "Hyena Girl" to "hyena-girl",
            "Idol" to "idol",
            "Imouto" to "imouto",
            "Impregnation" to "impregnation",
            "Incest" to "incest",
            "Incomplete" to "incomplete",
            "Indian" to "indian",
            "Infantilism" to "infantilism",
            "Infirmary" to "infirmary",
            "Inflation" to "inflation",
            "Insect" to "insect",
            "Insect Boy" to "insect-boy",
            "Insect Girl" to "insect-girl",
            "Inseki" to "inseki",
            "Internal Urination" to "internal-urination",
            "Interracial" to "interracial",
            "Inverted Nipples" to "inverted-nipples",
            "Invisible" to "invisible",
            "Isekai" to "isekai",
            "Josei" to "josei",
            "Josou Seme" to "josou-seme",
            "Kangaroo" to "kangaroo",
            "Kappa" to "kappa",
            "Kemonomimi" to "kemonomimi",
            "Kigurumi Pajama" to "kigurumi-pajama",
            "Kimono" to "kimono",
            "Kindergarten Uniform" to "kindergarten-uniform",
            "Kissing" to "kissing",
            "Kneepit Sex" to "kneepit-sex",
            "Kneesocks" to "kneesocks",
            "Knight" to "knight",
            "Knotted Penis" to "knotted-penis",
            "Kodomo Doushi" to "kodomo-doushi",
            "Kodomo Only" to "kodomo-only",
            "Kunoichi" to "kunoichi",
            "Kuroneko" to "kuroneko",
            "Lab Coat" to "lab-coat",
            "Lactation" to "lactation",
            "Lamia" to "lamia",
            "Large Insertions" to "large-insertions",
            "Large Tattoo" to "large-tattoo",
            "Latex" to "latex",
            "Layer Cake" to "layer-cake",
            "Leash" to "leash",
            "Leg Lock" to "leg-lock",
            "Legjob" to "legjob",
            "Leotard" to "leotard",
            "Library" to "library",
            "Licking" to "licking",
            "Lingerie" to "lingerie",
            "Lion" to "lion",
            "Lioness" to "lioness",
            "Lipstick Mark" to "lipstick-mark",
            "Living Clothes" to "living-clothes",
            "Lizard Boy" to "lizard-boy",
            "Lizard Girl" to "lizard-girl",
            "Lizard Guy" to "lizard-guy",
            "Loli" to "loli",
            "Lolicon" to "lolicon",
            "Long Gloves" to "long-gloves",
            "Long Tongue" to "long-tongue",
            "Lotion" to "lotion",
            "Love Hotel" to "love-hotel",
            "Low Bestiality" to "low-bestiality",
            "Low Guro" to "low-guro",
            "Low Incest" to "low-incest",
            "Low Lolicon" to "low-lolicon",
            "Low Scat" to "low-scat",
            "Low Shotacon" to "low-shotacon",
            "Low Smegma" to "low-smegma",
            "Machine" to "machine",
            "Maggot" to "maggot",
            "Magic" to "magic",
            "Magical Girl" to "magical-girl",
            "Maid" to "maid",
            "Makeup" to "makeup",
            "Male On Dickgirl" to "male-on-dickgirl",
            "Male on Futanari" to "male-on-futanari",
            "Male Pregnancy" to "male-pregnancy",
            "Maledom" to "maledom",
            "Males Only" to "males-only",
            "Manhwa" to "manhwa",
            "Manhwa Porn" to "mature",
            "Mask" to "mask",
            "Masked Face" to "masked-face",
            "Masturbation" to "masturbation",
            "Mecha Boy" to "mecha-boy",
            "Mecha Girl" to "mecha-girl",
            "Megane Beam" to "megane-beam",
            "Menstruation" to "menstruation",
            "Mermaid" to "mermaid",
            "Merman" to "merman",
            "Mesugaki" to "mesugaki",
            "Mesuiki" to "mesuiki",
            "Metal Armor" to "metal-armor",
            "Midget" to "midget",
            "Miko" to "miko",
            "MILF" to "milf",
            "Military" to "military",
            "Milking" to "milking",
            "Mind Break" to "mind-break",
            "Mind Control" to "mind-control",
            "Minigirl" to "minigirl",
            "Miniguy" to "miniguy",
            "Minotaur" to "minotaur",
            "Missing Cover" to "missing-cover",
            "MMF Threesome" to "mmf-threesome",
            "MMM Threesome" to "mmm-threesome",
            "MMT Threesome" to "mmt-threesome",
            "Mojo" to "mojo",
            "Monkey" to "monkey",
            "Monkey Boy" to "monkey-boy",
            "Monkey Girl" to "monkey-girl",
            "Monoeye" to "monoeye",
            "Monster" to "monster",
            "Monster Girl" to "monster-girl",
            "Moral Degeneration" to "moral-degeneration",
            "Mosaic Censorship" to "mosaic-censorship",
            "Mother" to "mother",
            "Mouse" to "mouse",
            "Mouse Boy" to "mouse-boy",
            "Mouse Girl" to "mouse-girl",
            "Mouth Mask" to "mouth-mask",
            "Movie" to "movie",
            "MTF Threesome" to "mtf-threesome",
            "Multi-Work Series" to "multi-work-series",
            "Multimouth Blowjob" to "multimouth-blowjob",
            "Multipanel Sequence" to "multipanel-sequence",
            "Multiple Arms" to "multiple-arms",
            "Multiple Assjob" to "multiple-assjob",
            "Multiple Breasts" to "multiple-breasts",
            "Multiple Footjob" to "multiple-footjob",
            "Multiple Handjob" to "multiple-handjob",
            "Multiple Orgasms" to "multiple-orgasms",
            "Multiple Pairings" to "multiple-pairings",
            "Multiple Paizuri" to "multiple-paizuri",
            "Multiple Penises" to "multiple-penises",
            "Multiple Straddling" to "multiple-straddling",
            "Multiple Tails" to "multiple-tails",
            "Multiple Vaginas" to "multiple-vaginas",
            "Muscle" to "muscle",
            "Muscle Growth" to "muscle-growth",
            "Mushroom Girl" to "mushroom-girl",
            "Mute" to "mute",
            "Mystery" to "mystery",
            "Nakadashi" to "nakadashi",
            "Navel Birth" to "navel-birth",
            "Navel Fuck" to "navel-fuck",
            "Nazi" to "nazi",
            "Necrophilia" to "necrophilia",
            "Neighbour" to "neighbour",
            "Netorare" to "netorare",
            "Netorase" to "netorase",
            "Netori" to "netori",
            "Niece" to "niece",
            "Ninja" to "ninja",
            "Nipple Birth" to "nipple-birth",
            "Nipple Docking" to "nipple-docking",
            "Nipple Expansion" to "nipple-expansion",
            "Nipple Fuck" to "nipple-fuck",
            "Nipple Piercing" to "nipple-piercing",
            "Nipple Stimulation" to "nipple-stimulation",
            "Nipple Sucking" to "nipple-sucking",
            "No Penetration" to "no-penetration",
            "Non-H" to "non-h",
            "Non-h Imageset" to "non-h-imageset",
            "Non-nude" to "non-nude",
            "Nose Fuck" to "nose-fuck",
            "Nose Hook" to "nose-hook",
            "Novel" to "novel",
            "NTR" to "ntr",
            "Nudism" to "nudism",
            "Nudity Only" to "nudity-only",
            "Nun" to "nun",
            "Nurse" to "nurse",
            "Nyotaimori" to "nyotaimori",
            "Object Insertion Only" to "object-insertion-only",
            "Octopus" to "octopus",
            "Office" to "office",
            "Office Lady" to "office-lady",
            "Oil" to "oil",
            "Old Lady" to "old-lady",
            "Old Man" to "old-man",
            "Omorashi" to "omorashi",
            "Onahole" to "onahole",
            "Oni" to "oni",
            "Onsen" to "onsen",
            "Oppai Loli" to "oppai-loli",
            "Orc" to "orc",
            "Orgasm Denial" to "orgasm-denial",
            "Orgasm Torture" to "orgasm-torture",
            "Orgy" to "orgy",
            "Otokofutanari" to "otokofutanari",
            "Otter Girl" to "otter-girl",
            "Out of Order" to "out-of-order",
            "Outdoor" to "outdoor",
            "Oyakodon" to "oyakodon",
            "Painted Nails" to "painted-nails",
            "Paizuri" to "paizuri",
            "Panda Girl" to "panda-girl",
            "Panther" to "panther",
            "Pantyhose" to "pantyhose",
            "Pantyjob" to "pantyjob",
            "Parasite" to "parasite",
            "Pasties" to "pasties",
            "Pegasus" to "pegasus",
            "Pegging" to "pegging",
            "Penis Birth" to "penis-birth",
            "Penis Bumps" to "penis-bumps",
            "Penis Enlargement" to "penis-enlargement",
            "Penis Reduction" to "penis-reduction",
            "Personality Excretion" to "personality-excretion",
            "Petplay" to "petplay",
            "Petrification" to "petrification",
            "Pettanko" to "pettanko",
            "Phimosis" to "phimosis",
            "Phone Sex" to "phone-sex",
            "Piercing" to "piercing",
            "Pig" to "pig",
            "Pig Girl" to "pig-girl",
            "Pig Man" to "pig-man",
            "Pillory" to "pillory",
            "Pirate" to "pirate",
            "Piss Drinking" to "piss-drinking",
            "Pixie Cut" to "pixie-cut",
            "Plant Girl" to "plant-girl",
            "Pole Dancing" to "pole-dancing",
            "Policeman" to "policeman",
            "Policewoman" to "policewoman",
            "Ponygirl" to "ponygirl",
            "Ponytail" to "ponytail",
            "Poor Grammar" to "poor-grammar",
            "Poor Translation" to "poor-translation",
            "Porn Game" to "porn-game",
            "Possession" to "possession",
            "Pregnant" to "pregnant",
            "Prehensile Hair" to "prehensile-hair",
            "Priest" to "priest",
            "Princess" to "princess",
            "Principal" to "principal",
            "Prolapse" to "prolapse",
            "Property Tag" to "property-tag",
            "Prostate Massage" to "prostate-massage",
            "Prostitution" to "prostitution",
            "Psychological" to "psychological",
            "Pubic Stubble" to "pubic-stubble",
            "Public Use" to "public-use",
            "Rabbit" to "rabbit",
            "Raccoon Boy" to "raccoon-boy",
            "Raccoon Girl" to "raccoon-girl",
            "Race Queen" to "race-queen",
            "Racoon Boy" to "racoon-boy",
            "Racoon Girl" to "racoon-girl",
            "Randoseru" to "randoseru",
            "Rape" to "rape",
            "Real Doll" to "real-doll",
            "Redraw" to "redraw",
            "REPLACE WITH SHORT HAIR" to "replace-with-short-hair",
            "Replaced" to "replaced",
            "Reptile" to "reptile",
            "Retractable Penis" to "retractable-penis",
            "Retro" to "retro",
            "Revenge" to "revenge",
            "Reverse Harem" to "reverse-harem",
            "Reverse Netorare" to "reverse-netorare",
            "Reverse Rape" to "reverse-rape",
            "Reverse Spitroast" to "reverse-spitroast",
            "Rewrite" to "rewrite",
            "Rimjob" to "rimjob",
            "Robot" to "robot",
            "Robot Girl" to "robot-girl",
            "Romance" to "romance",
            "Rough Grammar" to "rough-grammar",
            "Rough Translation" to "rough-translation",
            "Ruined Orgasm" to "ruined-orgasm",
            "Ruko Kominato" to "ruko-kominato",
            "Ryona" to "ryona",
            "Sagging Breasts" to "sagging-breasts",
            "Saliva" to "saliva",
            "Sample" to "sample",
            "Sarashi" to "sarashi",
            "Sari" to "sari",
            "Sauna" to "sauna",
            "Scanmark" to "scanmark",
            "Scar" to "scar",
            "Scat" to "scat",
            "Scat Insertion" to "scat-insertion",
            "School Gym Uniform" to "school-gym-uniform",
            "School Life" to "school-life",
            "School Swimsuit" to "school-swimsuit",
            "School Uniform" to "school-uniform",
            "Schoolboy Uniform" to "schoolboy-uniform",
            "Schoolgirl Uniform" to "schoolgirl-uniform",
            "Sci-Fi" to "sci-fi",
            "Scrotal Lingerie" to "scrotal-lingerie",
            "Secret Relationship" to "secret-relationship",
            "Seinen" to "seinen",
            "Selfcest" to "selfcest",
            "Senior/Junior" to "senior-junior",
            "Sentou" to "sentou",
            "Sex Toys" to "sex-toys",
            "Shapening" to "shapening",
            "Shared Senses" to "shared-senses",
            "Shark" to "shark",
            "Shark Boy" to "shark-boy",
            "Shark Girl" to "shark-girl",
            "Shaved Head" to "shaved-head",
            "Shaving" to "shaving",
            "Sheep" to "sheep",
            "Sheep Boy" to "sheep-boy",
            "Sheep Girl" to "sheep-girl",
            "Shemale" to "shemale",
            "Shibari" to "shibari",
            "Shimaidon" to "shimaidon",
            "Shimapan" to "shimapan",
            "Short Hair" to "short-hair",
            "Shota" to "shota",
            "Shotacon" to "shotacon",
            "Shoujo" to "shoujo",
            "Shounen" to "shounen",
            "Shrinking" to "shrinking",
            "Sister" to "sister",
            "Sixty-Nine" to "sixty-nine",
            "Sketch Lines" to "sketch-lines",
            "Skinsuit" to "skinsuit",
            "Slave" to "slave",
            "Sleeping" to "sleeping",
            "Slice of Life" to "slice-of-life",
            "Slime" to "slime",
            "Slime Boy" to "slime-boy",
            "Slime Girl" to "slime-girl",
            "Slug" to "slug",
            "Slut" to "slut",
            "Small Breasts" to "small-breasts",
            "Small Penis" to "small-penis",
            "Smalldom" to "smalldom",
            "Smegma" to "smegma",
            "Smell" to "smell",
            "Smoking" to "smoking",
            "Snail Girl" to "snail-girl",
            "Snake" to "snake",
            "Snake Boy" to "snake-boy",
            "Snake Girl" to "snake-girl",
            "Snuff" to "snuff",
            "Sockjob" to "sockjob",
            "Softcore" to "softcore",
            "Sole" to "sole",
            "Sole Dickgirl" to "sole-dickgirl",
            "Sole Female" to "sole-female",
            "Sole Futanari" to "sole-futanari",
            "Sole Male" to "sole-male",
            "Sole Pussyboy" to "sole-pussyboy",
            "Solo Action" to "solo-action",
            "Soul Calibur" to "soul-calibur",
            "Soushuuhen" to "soushuuhen",
            "Spanking" to "spanking",
            "Spats" to "spats",
            "Speculum" to "speculum",
            "Speechless" to "speechless",
            "Spider" to "spider",
            "Spider Girl" to "spider-girl",
            "Spitroast" to "spitroast",
            "Split Tongue" to "split-tongue",
            "Sports" to "sports",
            "Squid Boy" to "squid-boy",
            "Squid Girl" to "squid-girl",
            "Squirrel Boy" to "squirrel-boy",
            "Squirrel Girl" to "squirrel-girl",
            "Squirting" to "squirting",
            "SSBBM" to "ssbbm",
            "SSBBW" to "ssbbw",
            "Stewardess" to "stewardess",
            "Stirrup Legwear" to "stirrup-legwear",
            "Stockings" to "stockings",
            "Stomach Deformation" to "stomach-deformation",
            "Story Arc" to "story-arc",
            "Straight Shota" to "straight-shota",
            "Straitjacket" to "straitjacket",
            "Strap-on" to "strap-on",
            "Stretching" to "stretching",
            "Stripping" to "stripping",
            "Stuck In Wall" to "stuck-in-wall",
            "Succubus" to "succubus",
            "Sumata" to "sumata",
            "Sundress" to "sundress",
            "Sunglasses" to "sunglasses",
            "Superhero" to "superhero",
            "Superheroine" to "superheroine",
            "Supernatural" to "supernatural",
            "Suspended" to "suspended",
            "Sweating" to "sweating",
            "Swimming Pool" to "swimming-pool",
            "Swimsuit" to "swimsuit",
            "Swinging" to "swinging",
            "Syringe" to "syringe",
            "Tabi Socks" to "tabi-socks",
            "Table Masturbation" to "table-masturbation",
            "Tail" to "tail",
            "Tail Plug" to "tail-plug",
            "Tailjob" to "tailjob",
            "Tailphagia" to "tailphagia",
            "Tall Girl" to "tall-girl",
            "Tall Man" to "tall-man",
            "Tankoubon" to "tankoubon",
            "Tanlines" to "tanlines",
            "Tattoo" to "tattoo",
            "Teacher" to "teacher",
            "Tentacles" to "tentacles",
            "Thick Eyebrows" to "thick-eyebrows",
            "Thigh High Boots" to "thigh-high-boots",
            "Threesome" to "threesome",
            "Thriller" to "thriller",
            "Tiara" to "tiara",
            "Tickling" to "tickling",
            "Tiger" to "tiger",
            "Tights" to "tights",
            "Time Stop" to "time-stop",
            "Toddlercon" to "toddlercon",
            "Tokusatsu" to "tokusatsu",
            "Tomboy" to "tomboy",
            "Tomgirl" to "tomgirl",
            "Tooth Brushing" to "tooth-brushing",
            "Torture" to "torture",
            "Tracksuit" to "tracksuit",
            "Tragedy" to "tragedy",
            "Trampling" to "trampling",
            "Transformation" to "transformation",
            "Transparent Clothing" to "transparent-clothing",
            "Trap" to "trap",
            "Tribadism" to "tribadism",
            "Triple Anal" to "triple-anal",
            "Triple Penetration" to "triple-penetration",
            "Triple Vaginal" to "triple-vaginal",
            "Tsundere" to "tsundere",
            "TTF Threesome" to "ttf-threesome",
            "TTM Threesome" to "ttm-threesome",
            "TTT Threesome" to "ttt-threesome",
            "Tube" to "tube",
            "Turtle" to "turtle",
            "Tutor" to "tutor",
            "TV Show" to "tv-show",
            "Twins" to "twins",
            "Twintails" to "twintails",
            "Ugly Bastard" to "ugly-bastard",
            "Unbirth" to "unbirth",
            "Uncensored" to "uncensored",
            "Uncle" to "uncle",
            "Underwater" to "underwater",
            "Underwater Sex" to "underwater-sex",
            "Unicorn" to "unicorn",
            "Unusual Eyebrows" to "unusual-eyebrows",
            "Unusual Insertions" to "unusual-insertions",
            "Unusual Pupils" to "unusual-pupils",
            "Unusual Teeth" to "unusual-teeth",
            "Updating" to "updating",
            "Urethra Insertion" to "urethra-insertion",
            "Urination" to "urination",
            "Vacbed" to "vacbed",
            "Vaginal Birth" to "vaginal-birth",
            "Vaginal Sticker" to "vaginal-sticker",
            "Vampire" to "vampire",
            "Vanilla" to "vanilla",
            "Variant Set" to "variant-set",
            "Very Long Hair" to "very-long-hair",
            "Video" to "video",
            "Violence" to "violence",
            "Virginity" to "virginity",
            "Vomit" to "vomit",
            "Vore" to "vore",
            "Voyeurism" to "voyeurism",
            "VTuber" to "vtuber",
            "Waiter" to "waiter",
            "Waitress" to "waitress",
            "Watermarked" to "watermarked",
            "Webtoon" to "webtoon",
            "Weight Gain" to "weight-gain",
            "Western" to "western",
            "Western Cg" to "western-cg",
            "Western Imageset" to "western-imageset",
            "Wet Clothes" to "wet-clothes",
            "Whip" to "whip",
            "Widow" to "widow",
            "Widower" to "widower",
            "Wingjob" to "wingjob",
            "Wings" to "wings",
            "Witch" to "witch",
            "Wolf" to "wolf",
            "Wolf Boy" to "wolf-boy",
            "Wolf Girl" to "wolf-girl",
            "Wooden Horse" to "wooden-horse",
            "Work Life" to "work-life",
            "Worm" to "worm",
            "Wormhole" to "wormhole",
            "Wrestling" to "wrestling",
            "X-RAY" to "x-ray",
            "Yandere" to "yandere",
            "Yaoi" to "yaoi",
            "Yuri" to "yuri",
            "Zebra" to "zebra",
            "Zombie" to "zombie",
        )
        private val SLIDES_REGEX =
            Regex("""slides_p_path\s*=\s*\[(.*?)]""", RegexOption.DOT_MATCHES_ALL)
        private val QUOTED_REGEX = Regex(""""([^"]+)"""")
    }
}
