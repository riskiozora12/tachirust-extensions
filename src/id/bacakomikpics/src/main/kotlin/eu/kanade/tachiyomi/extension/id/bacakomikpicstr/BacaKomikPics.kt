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

    private class GenreFilter : Filter.Select<String>("Genre", GENRE_NAMES) {
        val value: String get() = GENRE_VALUES[state]
    }

    private class SortFilter : Filter.Select<String>("Urutan", SORT_NAMES) {
        val value: String get() = SORT_VALUES[state]
    }

    override fun getFilterList(): FilterList = FilterList(SortFilter(), GenreFilter())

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
        val genre = filters.filterIsInstance<GenreFilter>()
            .firstOrNull()?.value.orEmpty()
        val sort = filters.filterIsInstance<SortFilter>()
            .firstOrNull()?.value.orEmpty()
        return restList(page, query.trim(), genre, sort)
    }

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
        private val GENRE_NAMES = arrayOf("Semua", "192.2k nakadashi", "3D", "Absurd", "Acting", "Action", "Adik Kakak", "Adult", "Adventure", "Age Gap", "Age Progression", "Age Regression", "Ahegao", "AI Art", "AI Generated", "Alcohol", "Aliens", "America", "Amnesia", "Anal", "Anal Impregnation", "Anal Intercourse", "Anecdote", "Animal Characteristics", "Animal Hybrid", "Animal Transformation", "Animal Urges", "Animated", "Anime", "Anorexia", "Anthologies", "anthology", "Apartment Life", "Apparel Bukkake", "Apron", "Aristocracy", "Armpit", "Armpit Fetish", "Armpit Fuck", "Armpit Licking", "Armpit Licking Sumata", "Arranged Marriage", "Art School", "artbook", "artistcg", "Asphyxiation / Smothering", "Assjob", "Aunt", "Autofellatio", "Average Guy", "Axed", "Bad Boy", "Bad Man", "Bald", "Ball Sucking", "Bandages", "Bar", "Based On A Novel", "Based on a Web Novel", "Based on Another Work", "Bathhouse", "bathing room", "BBM", "BBM / Fat Guy", "BBW", "BBW / Chubby / Fat Woman", "BDSM", "Beach", "Beauty Mark", "Beautymark", "Bender", "Bestiality", "Betrayal", "Big Areolae", "Big Ass", "big balls", "Big Breas", "Big Breast", "Big Breasts", "Big Cock", "Big Lips", "Big Nipples", "Big Penis", "Big Tits", "Bigbreast", "Bike Shorts", "Bikini", "Billiards", "Birth", "Bisexua", "Bisexual", "BL", "Blackmail", "Blindfold", "Blonde Gal", "Bloomers", "Blowjob", "Blowjob Face", "Blowjob MILF", "Body Modification", "Body Swap", "Body Swapping", "Body Writing", "Bodystocking", "Bodysuit", "bon", "Bondage", "Booty", "Borderline H", "Boss-Employee Relationship", "Bowjob", "Breast Expansion", "Breast Feeding", "Bride", "Brothel", "Brutal Sex", "Bukkake", "Bully", "Bullying", "Bunny Girl", "Burping", "Business Suit", "Busty", "Cafe", "Camping", "Cartoon", "Catgirl", "Celeb", "Centaurs", "CEOs", "Cervix Penetration", "Chastity Belt", "Cheaters", "Cheating", "Chikan", "Childhood Friend", "Childhood Friend/Female Friend", "Childhood Friends", "Childhood Promise", "Chinese Dress", "chloroform", "Christmas", "Christmas / Xmas", "Chubby", "Classic Manga", "classroom", "Clit Stimulation", "Closed Eye", "closed eyes", "Clothed Female Nude Male", "clothed male nude female", "Clothed Paizuri", "Cohabitation", "Collar", "Collar / Choker", "Collection of Stories", "College", "Comedy", "Comic", "Comics", "Coming of Age", "Compilation", "Condom", "Contemporary Fantasy", "Contract Lovers", "Convenience Store", "Cooking", "Corruption", "Cosplay", "Cosplaying", "Costume", "Cougar", "Countryside", "Cousin", "Cowgirl", "Cowman", "Coworkers", "Cows", "Crazy Women", "Creampie", "Crime", "Criminals", "Crossdressing", "Crotch Tattoo", "Crush", "Crying", "Cum Swap", "Cumflation", "Cunnilingus", "Dancing", "Dark Comedy", "Dark Nipples", "Dark Skin", "Daughter", "Daughter Father", "Deal with the Devil", "Death of a Loved One", "Debt", "Decensored", "Deepthroat", "Defloration", "Delicious Milfs", "Delinquents", "Delivery", "Demon Fingering", "Demon Girl", "Demon Girl / Succubus", "Demon King", "Demons", "Desert", "Detectives", "Dickgirl on Female", "Dickgirl On Male", "Dildo", "DILF", "Domination", "Double Penetration", "Double Vaginal", "Doujin", "Doujinsh", "Doujinshi", "Drama", "Drama / Fantasy / Romance", "Drama Mature", "Drugs", "Drunk", "Dysfunctional Families", "Ecchi", "Elf", "Elves", "Emotional Abuse", "Emotionless", "Emotionless Sex", "Emotionless Sexx", "Enema", "Europe", "Exhibitionism", "Explicit Sex", "Exposed Clothing", "extraneous ads", "Eye-covering Bang", "Eyemask", "Facesitting", "Facial Hair", "Family", "Family Trip", "Fantasi", "Fantasy", "Fantasy World", "Far East", "Farting", "Fat Guy", "Fat Woman", "Fated Lovers", "Father", "Father-Daughter Relationship", "Females Only", "Femdom", "Feminization", "Fetish", "FFF Threesome", "FFM Threesome", "FFT Threesome", "Filming", "Fingering", "First Love", "First Person Perspective", "First Time", "Fishing", "Fishnets", "Fisting", "Focus Anal", "focus blowjob", "Foot Licking", "Football", "Footjob", "Forbidden Love", "Forced", "Forest", "Fox Girl", "Freckles", "Friends", "Friends To Lover", "Friendzone", "Frustrated", "full censorship", "Full Color", "Fundoshi", "Furry", "Futanari", "Futanarization", "Fxckbuddy", "Gag", "Gal", "Gambling", "Game", "Game World", "Gamer", "Gangbang", "Gaping", "Garter Belt", "Gende Bender", "Gender Bender", "Gender Change", "Genital Piercing", "Genre(s) Ahegao", "Ghost", "Ghosts", "giantess", "GL", "Glasses", "Global Release", "Glory Hole", "Gloves", "Goblin", "Gokkun", "Gore", "Grand Daughter", "Grandmother", "Granny", "Group", "Group Play", "Group Sex", "Guns", "Guro", "Gyaru", "Gyaru-OH", "Gym", "gymshorts", "Hair Buns", "Hairy", "Hairy Armpit", "hairy armpits", "halo", "Hand to Hand Combat", "Handjob", "Handjob/Paizuri", "Hardcore", "Hardsex", "Harem", "Harness", "Heart Pupils", "Heartwarming", "Heavy Erotica", "hegao", "Hentai", "Hidden Sex", "High Heels", "High Stakes Games", "Hijab", "Historical", "Hometown Adventures", "hood", "Horns", "Horror", "Horse Girl", "Hot Girls", "Hot Pants", "Hotels and Inns", "HouseWife", "Huge Ass", "Huge Breast", "Huge Breasts", "Huge Penis", "Human Cattle", "Human Pets", "Humiliating", "Humiliation", "i", "i Big Breasts", "i Filming", "Idol", "ig Breasts", "Image CG", "Image Set", "Impregnation", "Incest", "Independence Day", "Infidelity", "infirmary", "Inflation", "Inseki", "Intercourse", "Interracial", "Interspecies Relationship", "Inverted Nipples", "Invisible", "Isekai", "Isolated Society", "Japanese", "Japanese Webtoon", "Japanese Webtoons", "Josei", "k multiple orgasms", "Kemomimi", "Kemonomimi", "Kemonomimi / Animal Ears", "Kidnapping", "Kimono", "Kissing", "kodomo doushi", "kodomo only", "Komik Indo", "Kunoichi", "l Oyakodon", "lact", "Lactation", "large insertions", "latex", "Leash", "Leg Lock", "legjob", "Leotard", "Lesbi", "Lewd", "Lifestyle Change", "Lingerie", "Living Together", "Locked Up", "Loli", "Lolicon", "Lolipai", "Loneliness", "long tongue", "Love Confession", "Love Hate", "Love Triangle", "Low Lolicon", "Low Shotacon", "low smegma", "Mafia", "Magic", "magical girl", "Mahiro Oyama", "Maid", "Maids", "Makeup", "Males Only", "Manga", "Manhwa", "Manipulative", "Marriage", "Married", "Married Life", "Married Woman", "Martial Art", "Martial Arts", "Masked Face", "Massage", "Master-Servant Relationship", "Masturbation", "Mature", "Mature Romance", "Medical", "Mercenaries", "Mesuiki", "Mihari Oyama", "Miko", "MILF", "MILF Muscle", "Military", "Milking", "Mind Break", "Mind Control", "Mind Games", "miniguy", "Minotaur", "Mistery", "MMF", "MMF Threesome", "Mom And Son", "Monster", "Monster Girl", "Monster Girls", "Monsters", "Moral Degeneration", "Mosaic Censorship", "Mother", "Mother Role", "Mother-Daughter", "Mother-Son", "Motion", "Mouth Mask", "Mouthmask", "Multi-Girls", "Multi-work Serie", "Multi-work Series", "MultiMouth Blowjob", "Multiple Orgasms", "multiple pairings", "Multiple Paizuri", "Multiple Rounds", "Muscle", "Music", "Mystery", "Nakadash", "Nakadashi", "Navel Fuck", "Necro", "Neighbors", "Nephew", "Netorare", "Netorase", "Netori", "Niece", "Nipple Birth", "Nipple Fuck", "Nipple Piercing", "Nipple Stimulation", "No Penetration", "No Text", "Nobility", "Nonhuman", "Novel", "NTR", "Nudity", "Nun", "Nurse", "Obsessive Love", "OEL", "Office", "oil", "Old Lady", "Old Man", "Older Woman", "On Campus", "One Shot", "One-Night Stand", "Onsen", "oppai loli", "Opposites Attract", "Orc", "orgasm denial", "Orgy", "Orphans", "Otaku Culture", "Outcast", "Outdoors", "Oyakodon", "Painted Nails", "Paizuri", "Panty Shots", "Pantyhose", "Parody", "Part Timer", "Party", "Past Memories", "pasties", "Person in a Strange World", "Pet Play", "Petite", "Phone Sex", "Physical Abuse", "Physical Fitness", "Piercing", "Pig Man", "Piss Drinking", "Pixie Cut", "Play or Die", "Playboys", "Police", "Ponytail", "Possession", "Possessive Lovers", "Pregnan", "Pregnancy", "Pregnant", "Pretty Boy", "Prison", "Prolapse", "Prostitute", "Prostitution", "Psychological", "Psychopaths", "Pubic Hair", "Public", "Public Sex", "public use", "R*pe", "randoseru", "rape", "Raw Sex", "Red Light", "Reincarnation", "Remake", "Restaurants", "Revenge", "Reverse", "Reverse Harem", "Reverse Prostitution", "Rimjob", "Rivalries", "Robot", "Romance", "Romantic", "Roommates", "Rough", "rough translation", "Royalty", "Ryona", "Sadistic", "sagging breasts", "Salaryman", "scanmark", "Scar", "Scat", "School", "School Girl", "school gym uniform", "School Life", "School Uniform", "Schoolboy Uniform", "Schoolgirl", "Schoolgirl Uniform", "Sci-fi", "Secret Affair", "Secret Identity", "Secret Relationship", "Seduction", "Seinen", "Sex Adventure", "Sex Toy", "Sex Toys", "Sexual Abuse", "Sexual Content", "Sexually", "Sexually Frustrated", "Shaved Head", "Shemale", "Shibari", "Shimaidon", "Short Hair", "Short Story", "Shota", "Shotacon", "Shounen", "Showbiz", "Siblings", "Single Parent", "Sister", "Sisters", "Situationship", "Skin Suit", "Slave", "Slavery-ish", "Sleep", "Sleeping", "Slice of Life", "Small Breast", "Small Breasts", "Small Penis", "Smalldom", "Smegma", "Smell", "Smut", "Snuff", "Social Gap", "Sol Male", "Sole Dickgirl", "Sole Female", "Sole Male", "Solo Action", "Son", "Soushuuhen", "Spanking", "Speculum", "Split Personality", "Sport", "Sports", "Squirting", "ssbbw", "Stalkers", "Star-Crossed Lovers", "Steamy", "Step Family", "Stepbrother", "Stepmom", "Stepmother", "Stepsister", "stirrup legwear", "Stocking", "Stockings", "Stomach Deformation", "Story Arc", "Strap-On", "Strip X", "Student", "Student-Teacher Relationship", "Suicide", "Sumata", "Superhero", "Superheroine", "Supernatural", "Superpowers", "Survival", "suspended", "Sweat", "Sweating", "Sweet Romance", "Swimsuit", "Swinger", "Swinging", "Swordplay", "t Sole Female", "Tail", "Tall Girl", "Tall Man", "Tankoubon", "Tanlines", "Tanpa Text", "Teacher", "Teacher-Student", "Teachers", "Teaching", "Teen", "Tennis", "Tentacles", "Textless", "Threesome", "Thriller", "Tickling", "Time Stop", "Time Travel", "Titfuck", "Tomboy", "Tomgirl", "Torture", "Touhou Parody", "Tournaments", "Toys", "Tracksuit", "Tragedy", "Transfer Students", "transformation", "Transported to Another World", "Trauma", "Travel", "Tribadism", "Tsundere", "Tutor", "Tutors", "Twins", "Twintails", "unbirth", "Uncensored", "Uncle", "Unexpected Heat", "Uniform", "Unrequited Love", "Unusual Pupils", "Urethra Insertion", "Urination", "Vaginal Birth", "Valentine's Day", "Vanilla", "Variant Set", "Very Long Hair", "Violence", "Virgin", "Virgin Loss", "Virginity", "Virginity Loss", "vore", "Voyeurism", "Waitress", "Webtoon", "Webtoons", "Weight Gain", "Western", "Wholesome", "Widow", "Widower", "Work Life", "X-Ray", "Yandere", "Yaoi", "Yuri", "zenra")
        private val GENRE_VALUES = arrayOf("", "793", "28", "377", "688", "45", "247", "3", "49", "296", "409", "553", "50", "477", "122", "503", "665", "526", "676", "82", "788", "402", "666", "546", "694", "597", "598", "569", "465", "263", "667", "797", "523", "736", "183", "627", "730", "748", "418", "555", "759", "648", "681", "780", "776", "550", "269", "114", "572", "324", "646", "567", "504", "194", "557", "411", "524", "622", "628", "629", "683", "796", "276", "378", "163", "471", "145", "499", "273", "214", "186", "256", "579", "206", "85", "770", "232", "74", "229", "224", "588", "577", "89", "669", "215", "155", "95", "601", "326", "803", "57", "93", "34", "174", "297", "218", "75", "419", "607", "330", "171", "638", "731", "635", "261", "664", "51", "187", "649", "521", "264", "254", "172", "581", "715", "225", "426", "384", "451", "428", "754", "132", "188", "599", "485", "467", "541", "689", "695", "603", "468", "644", "480", "35", "403", "288", "291", "306", "663", "583", "805", "332", "457", "455", "631", "784", "391", "616", "772", "743", "768", "278", "307", "90", "536", "354", "486", "7", "558", "684", "706", "421", "105", "670", "623", "385", "542", "732", "252", "420", "443", "345", "346", "180", "371", "589", "343", "609", "478", "268", "654", "699", "52", "392", "325", "370", "262", "606", "43", "525", "700", "321", "118", "83", "801", "636", "336", "690", "275", "189", "54", "604", "656", "605", "238", "193", "511", "630", "474", "491", "655", "366", "494", "197", "154", "495", "119", "739", "33", "810", "15", "19", "458", "446", "131", "107", "543", "20", "165", "720", "460", "290", "195", "236", "658", "508", "53", "308", "259", "799", "612", "437", "257", "415", "333", "492", "246", "56", "671", "650", "552", "611", "456", "672", "329", "802", "181", "40", "544", "314", "520", "379", "507", "87", "65", "339", "578", "496", "487", "545", "643", "659", "792", "574", "376", "86", "363", "452", "488", "397", "459", "309", "322", "517", "661", "769", "69", "617", "199", "156", "367", "340", "357", "266", "602", "32", "315", "316", "227", "424", "76", "234", "64", "169", "435", "614", "235", "349", "767", "445", "77", "351", "466", "358", "408", "745", "10", "331", "436", "303", "78", "347", "348", "701", "327", "157", "473", "337", "778", "647", "177", "740", "795", "774", "702", "73", "298", "386", "249", "18", "433", "747", "713", "502", "794", "216", "393", "632", "568", "4", "135", "481", "783", "166", "72", "532", "489", "738", "527", "305", "744", "158", "258", "422", "580", "600", "497", "141", "741", "811", "752", "746", "284", "88", "432", "123", "506", "518", "334", "818", "639", "42", "427", "287", "696", "112", "201", "191", "697", "500", "444", "534", "67", "808", "59", "394", "576", "677", "162", "274", "761", "762", "31", "613", "804", "756", "159", "800", "816", "441", "283", "809", "60", "25", "498", "509", "79", "310", "678", "657", "318", "210", "512", "771", "522", "364", "311", "540", "556", "790", "725", "479", "785", "368", "130", "707", "554", "244", "226", "209", "365", "490", "510", "461", "285", "175", "208", "407", "513", "624", "61", "21", "724", "584", "721", "170", "369", "300", "27", "281", "729", "640", "134", "117", "562", "764", "590", "29", "505", "373", "239", "167", "204", "475", "722", "401", "271", "113", "304", "621", "549", "570", "812", "438", "757", "219", "213", "359", "390", "814", "440", "292", "120", "680", "192", "751", "36", "758", "152", "615", "382", "217", "372", "211", "115", "642", "160", "429", "374", "735", "111", "563", "651", "531", "12", "312", "593", "196", "652", "482", "352", "806", "472", "147", "302", "323", "528", "708", "389", "779", "353", "685", "791", "470", "637", "668", "653", "515", "84", "575", "44", "714", "106", "14", "387", "519", "673", "817", "533", "716", "361", "737", "516", "514", "430", "582", "753", "380", "679", "709", "476", "207", "223", "691", "250", "733", "68", "710", "703", "641", "619", "55", "46", "626", "529", "91", "355", "813", "462", "775", "781", "293", "717", "571", "483", "682", "260", "819", "341", "299", "142", "317", "469", "22", "230", "692", "453", "760", "564", "551", "328", "773", "362", "763", "594", "245", "242", "749", "777", "26", "121", "270", "267", "279", "203", "286", "711", "538", "294", "17", "127", "704", "62", "350", "313", "660", "454", "442", "241", "645", "416", "319", "610", "608", "221", "220", "693", "686", "539", "110", "335", "342", "591", "449", "634", "383", "137", "24", "94", "535", "128", "439", "463", "464", "16", "153", "712", "243", "412", "139", "126", "559", "560", "404", "742", "734", "674", "448", "173", "320", "798", "718", "675", "620", "405", "662", "493", "338", "585", "782", "80", "253", "425", "41", "566", "63", "399", "719", "726", "164", "13", "537", "30", "447", "388", "787", "295", "148", "501", "108", "116", "280", "723", "251", "360", "289", "595", "395", "184", "8", "81", "400", "789", "727", "233", "413", "248", "547", "231", "705", "750", "356", "565", "561", "182", "212", "272", "255", "698", "618", "398", "11", "807", "786", "687", "592", "406", "596", "548", "423", "728", "124", "161", "765", "6", "381", "586", "228", "573", "138", "434", "530", "755", "587", "190", "431", "396", "625", "301", "265", "66", "282", "766", "414", "633", "70", "484", "410", "450", "375", "109", "417", "344", "151", "143", "92", "58", "815")
    }
}
