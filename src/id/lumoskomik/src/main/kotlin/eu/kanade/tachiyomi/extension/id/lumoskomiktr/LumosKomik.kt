package eu.kanade.tachiyomi.extension.id.lumoskomiktr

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
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale

/**
 * LumosKomik: Astro SSR: /browse?page&q&genre, detail /comic/{slug}, chapter /read/{slug}/chapter-{n} (200).
 * Custom HttpSource (SSR HTML), live-tested via curl Chrome UA 27 Dec 2026
 * where reachable. versionId = 2. Own extension + site logo icon
 * (logo lumoskomik.com/assets/lumos-logo.webp (imgsvr site-icon 403)).
 */
class LumosKomik : HttpSource() {
    init { HostLock.verify() }

    override val name = "LumosKomik"
    override val baseUrl = "https://01.lumosgg.top"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    // No mutable mode flag (race between tabs, audit EXT-B1-005
    // pattern, 28 Dec 2026); mode is a parameter where it matters.

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")


    private class SortFilter : Filter.Select<String>("Urutan", SORT_NAMES) {
        val value: String get() = SORT_VALUES[state]
    }
    private class StatusFilter : Filter.Select<String>("Status", STATUS_NAMES) {
        val value: String get() = STATUS_VALUES[state]
    }
    private class TypeFilter : Filter.Select<String>("Tipe", TYPE_NAMES) {
        val value: String get() = TYPE_VALUES[state]
    }
        private val GENRE_NAMES = arrayOf("Semua", "4-Koma", "Action", "Adaptation", "Adult", "Adventure", "Age Gap", "Ahegao", "Aliens", "Animals", "Anthology", "BDSM", "Bald", "Bara(ML)", "Based on a Novel", "Bbw", "Beasts", "Big Areolae", "Big Ass", "Big Breasts", "Blackmail", "Bloody", "Blowjob", "Bodyswap", "Boys", "Boys&#39; Love", "Bunny girl", "Cars", "Cheating", "Cheating/Infidelity", "Childhood Friends", "College life", "Comedy", "Comic", "Contest winning", "Cooking", "Crime", "Crossdressing", "Dark Fantasy", "Delinquents", "Dementia", "Demon", "Demons", "Dilf", "Doujinshi", "Drama", "Dungeons", "Ecchi", "Emperor&#39;s daughter", "Entertainment", "Explicit Sex", "Family", "Fan-Colored", "Fantas", "Fantasy", "Femdom", "Fetish", "Fight", "Fighting", "Finance", "Full Color", "Furry", "Game", "Gender Bender", "Genderswap", "Ghosts", "Girls", "Girls&#39; Love", "Glasses", "Gore", "Group", "Gyaru", "Harem", "Harlequin", "Hentai", "Hero", "Hidden Power", "Historical", "Horror", "Hotpants", "Huge breasts", "Impregnant", "Incest", "Isekai", "Josei", "Josei(W)", "Kids", "Knight", "Kodomo(Kid)", "Latest", "Loli", "Lolicon", "Long Strip", "MILF", "Magic", "Magical Girls", "Manga", "Manhua", "Manhwa", "Martial Art", "Martial Arts", "Mature", "Mecha", "Medical", "Military", "Monster", "Monster Girls", "Monsters", "Murim", "Music", "Mystery", "Mythology", "Nakadashi", "Necromancer", "Netorare", "Netorare/NTR", "Ninja", "Non-human", "Office", "Office Workers", "Omegaverse", "One-Shot", "Oneshot", "Overpowered Protagonist", "Parody", "Philosophical", "Police", "Post-Apocalyptic", "Pregnant", "Psychological", "Regression", "Reincarnation", "Return", "Returner", "Revenge", "Reverse Harem", "Reverse Isekai", "Rofan", "Romance", "Royal family", "Royalty", "SM/BDSM/SUB-DOM", "Samurai", "School", "School Life", "School girl uniform", "Sci-Fi", "Seinen", "Seinen(M)", "Seinin", "Sexual Violence", "Shotacon", "Shoujo", "Shoujo ai", "Shoujo(G)", "Shounen", "Shounen ai", "Shounen(B)", "Showbiz", "Silver &amp; Golden", "Slice of Life", "Smut", "Sole Female", "Sole Male", "Space", "Sport", "Sports", "Sports Growth", "Super Power", "Superhero", "Supernatural", "Supranatural", "Survival", "System", "Thick eyebrows", "Thriller", "Time Travel", "Tower", "Tower Climbing", "Toys", "Traditional Games", "Tragedy", "Transmigration", "Ugly Bastard", "Vampire", "Vampires", "Video Games", "Villainess", "Violence", "Virgin", "Virtual Reality", "Web Comic", "Webtoon", "Webtoons", "Wuxia", "Xianxia", "Xuanhuan", "Yakuzas", "Yaoi", "Yaoi(BL)", "Yuri", "Yuri(GL)", "Zombies", "apocalypse", "hairy", "tess")
        private val GENRE_VALUES = arrayOf("", "4-koma", "action", "adaptation", "adult", "adventure", "age gap", "ahegao", "aliens", "animals", "anthology", "bdsm", "bald", "bara(ml)", "based on a novel", "bbw", "beasts", "big areolae", "big ass", "big breasts", "blackmail", "bloody", "blowjob", "bodyswap", "boys", "boys' love", "bunny girl", "cars", "cheating", "cheating/infidelity", "childhood friends", "college life", "comedy", "comic", "contest winning", "cooking", "crime", "crossdressing", "dark fantasy", "delinquents", "dementia", "demon", "demons", "dilf", "doujinshi", "drama", "dungeons", "ecchi", "emperor's daughter", "entertainment", "explicit sex", "family", "fan-colored", "fantas", "fantasy", "femdom", "fetish", "fight", "fighting", "finance", "full color", "furry", "game", "gender bender", "genderswap", "ghosts", "girls", "girls' love", "glasses", "gore", "group", "gyaru", "harem", "harlequin", "hentai", "hero", "hidden power", "historical", "horror", "hotpants", "huge breasts", "impregnant", "incest", "isekai", "josei", "josei(w)", "kids", "knight", "kodomo(kid)", "latest", "loli", "lolicon", "long strip", "milf", "magic", "magical girls", "manga", "manhua", "manhwa", "martial art", "martial arts", "mature", "mecha", "medical", "military", "monster", "monster girls", "monsters", "murim", "music", "mystery", "mythology", "nakadashi", "necromancer", "netorare", "netorare/ntr", "ninja", "non-human", "office", "office workers", "omegaverse", "one-shot", "oneshot", "overpowered protagonist", "parody", "philosophical", "police", "post-apocalyptic", "pregnant", "psychological", "regression", "reincarnation", "return", "returner", "revenge", "reverse harem", "reverse isekai", "rofan", "romance", "royal family", "royalty", "sm/bdsm/sub-dom", "samurai", "school", "school life", "school girl uniform", "sci-fi", "seinen", "seinen(m)", "seinin", "sexual violence", "shotacon", "shoujo", "shoujo ai", "shoujo(g)", "shounen", "shounen ai", "shounen(b)", "showbiz", "silver &amp; golden", "slice of life", "smut", "sole female", "sole male", "space", "sport", "sports", "sports growth", "super power", "superhero", "supernatural", "supranatural", "survival", "system", "thick eyebrows", "thriller", "time travel", "tower", "tower climbing", "toys", "traditional games", "tragedy", "transmigration", "ugly bastard", "vampire", "vampires", "video games", "villainess", "violence", "virgin", "virtual reality", "web comic", "webtoon", "webtoons", "wuxia", "xianxia", "xuanhuan", "yakuzas", "yaoi", "yaoi(bl)", "yuri", "yuri(gl)", "zombies", "apocalypse", "hairy", "tess")
    }

    override fun getFilterList(): FilterList = FilterList(SortFilter(), StatusFilter(), TypeFilter(), GenreFilter())

    override suspend fun getPopularManga(page: Int): MangasPage {
        // Site sort: /browse?sort=popular differs from sort=latest
        // (live 29 Dec 2026); both used to call plain browse, so
        // Populer/Terbaru/Jelajahi were identical (user screenshot).
        return browse(page, "", "", "popular")
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        return browse(page, "", "", "latest")
    }

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        var genre = ""; var sort = "latest"; var status = ""; var type = ""
        filters.forEach { when (it) {
            is GenreFilter -> genre = it.value
            is SortFilter -> if (it.value.isNotBlank()) sort = it.value
            is StatusFilter -> status = it.value
            is TypeFilter -> type = it.value
            else -> Unit
        } }
        return browse(page, query, genre, sort, status, type)
    }

    private fun listUrl(page: Int, query: String, genre: String, sort: String, status: String = "", type: String = ""): String {
        val b = "$baseUrl/browse".toHttpUrl().newBuilder().addQueryParameter("page", page.toString())
            .addQueryParameter("sort", sort)
        if (query.isNotBlank()) b.addQueryParameter("q", query)
        if (genre.isNotBlank()) b.addQueryParameter("genre", genre)
        if (status.isNotBlank()) b.addQueryParameter("status", status)
        if (type.isNotBlank()) b.addQueryParameter("type", type)
        return b.build().toString()
    }

    private suspend fun browse(page: Int, query: String, genre: String, sort: String, status: String = "", type: String = ""): MangasPage {
        val doc = fetchDocument(listUrl(page, query, genre, sort, status, type))
        val mangas = parseCards(doc)
        if (mangas.isEmpty() && page == 1) {
            throw IOException("Tidak ada komik ditemukan / no manga found — $name")
        }
        val hasNext = mangas.isNotEmpty() && doc.select("a[href]").any { a ->
            val href = a.attr("href")
            href.contains("/page/${page + 1}") || href.contains("page=${page + 1}") ||
                a.text().contains("Berikutnya", true) || a.text().equals("Next", true)
        }
        return MangasPage(mangas, hasNext)
    }

    private fun parseCards(doc: Document): List<SManga> {
        val seen = mutableSetOf<String>()
        val result = mutableListOf<SManga>()
        for (a in doc.select("a[href]")) {
            val path = pathOf(a.attr("abs:href").ifBlank { a.attr("href") })
            if (!DETAIL_REGEX.matches(path)) continue
            val slug = path.trim('/').substringAfterLast('/')
            if (RESERVED_REGEX.matches(slug)) continue
            if (!seen.add(path)) continue
            val img = a.selectFirst("img") ?: a.parents().take(3)
                .firstNotNullOfOrNull { it.selectFirst("img") }
            val title = cleanTitle(
                img?.attr("alt")?.ifBlank { null }
                    ?: a.attr("title").ifBlank { null }
                    ?: a.text(),
            )
            if (title.isBlank()) continue
            result += SManga.create().apply {
                url = path
                this.title = title
                thumbnail_url = img?.let { imageUrl(it) }
            }
        }
        return result
    }

    private fun cleanTitle(raw: String): String {
        var t = raw.replace(Regex("\\s+"), " ").trim()
        t = t.removePrefix("Komik ").removePrefix("Baca ")
        // Card text often appends chapter/rating info after the title.
        t = t.split(Regex("(?i)\\bchapter\\s+\\d")).first().trim()
        return t
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(baseUrl + manga.url)
        val details = if (fetchDetails) {
            SManga.create().apply {
                url = manga.url
                title = doc.select("h1").map { it.text().trim() }
                    .firstOrNull { it.isNotBlank() && !it.equals(name, true) }
                    ?.let { cleanTitle(it) } ?: manga.title
                thumbnail_url = doc.selectFirst("meta[property=og:image]")?.attr("content")
                    ?.ifBlank { null }
                    ?: doc.select("img").firstOrNull {
                        val s = imageUrl(it) ?: ""
                        s.isNotBlank() && !PAGE_EXCLUDE.containsMatchIn(s)
                    }?.let { imageUrl(it) }
                    ?: manga.thumbnail_url
                val metaDesc = doc.selectFirst("meta[name=description]")?.attr("content")
                    ?.trim().orEmpty()
                val bodyDesc = doc.select("p").map { it.text().trim() }
                    .filter { it.length > 80 }.maxByOrNull { it.length }.orEmpty()
                description = bodyDesc.ifBlank { metaDesc }.ifBlank { null }
                genre = doc.select("a[href]").filter { a ->
                    val h = a.attr("href")
                    (h.contains("genre", true) || h.contains("/tag", true)) &&
                        a.text().trim().length in 2..30
                }.map { it.text().trim() }.distinct().joinToString().ifBlank { null }
                val text = doc.body()?.text().orEmpty()
                author = Regex("(?i)(?:penulis|author|pengarang)\\s*[:：]\\s*([^·|]{2,60})")
                    .find(text)?.groupValues?.get(1)?.trim()?.ifBlank { null }
                status = when {
                    text.contains("Completed", true) || text.contains("Tamat", true) -> SManga.COMPLETED
                    text.contains("Hiatus", true) -> SManga.ON_HIATUS
                    text.contains("Ongoing", true) || text.contains("Berjalan", true) ||
                        text.contains("Sedang Berjalan", true) -> SManga.ONGOING
                    else -> SManga.UNKNOWN
                }
                initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) parseChapters(doc, manga.url) else chapters
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter ditemukan / no chapters — ${manga.url}")
        }
        return SMangaUpdate(details, chapterList)
    }

    private fun parseChapters(doc: Document, mangaUrl: String): List<SChapter> {
        val slug = mangaUrl.trim('/').substringAfterLast('/')
        val seen = mutableSetOf<String>()
        val result = mutableListOf<SChapter>()
        for (a in doc.select("a[href]")) {
            val path = pathOf(a.attr("abs:href").ifBlank { a.attr("href") })
            if (!CHAPTER_REGEX.matches(path)) continue
            // Only this title's chapters (drops honeypot/recommendations).
            if (slug.isNotBlank() && !path.startsWith("/read/$slug/")) continue
            if (!seen.add(path)) continue
            val number = Regex("(?i)chapter[- ](\\d+(?:\\.\\d+)?)").find(path)
                ?.groupValues?.get(1)?.toFloatOrNull() ?: -1f
            // Row text merges views + relative date ("Chapter 9 56
            // 6 bulan lalu", user screenshot 29 Dec 2026); the clean
            // name is the heading span, date is the relative text.
            val heading = a.selectFirst("span.text-heading")?.text()?.trim().orEmpty()
            val rowText = a.text().replace(Regex("\\s+"), " ").trim()
            result += SChapter.create().apply {
                url = path
                name = when {
                    heading.contains("chapter", true) && heading.length <= 60 -> heading
                    number >= 0 -> "Chapter " + trimNumber(number)
                    else -> "Chapter"
                }
                chapter_number = number
                date_upload = parseRelativeDate(rowText)
            }
        }
        return result.sortedByDescending { it.chapter_number }
    }

    private fun parseRelativeDate(text: String): Long {
        val now = System.currentTimeMillis()
        if (text.contains("baru saja", true)) return now
        val m = Regex("(\\d+)\\s*(menit|jam|hari|minggu|bulan|tahun)\\s+lalu", RegexOption.IGNORE_CASE)
            .find(text) ?: return 0L
        val n = m.groupValues[1].toLongOrNull() ?: return 0L
        val unitMs = when (m.groupValues[2].lowercase(Locale.ROOT)) {
            "menit" -> 60_000L
            "jam" -> 3_600_000L
            "hari" -> 86_400_000L
            "minggu" -> 7 * 86_400_000L
            "bulan" -> 30 * 86_400_000L
            else -> 365 * 86_400_000L
        }
        return now - n * unitMs
    }

    private fun trimNumber(n: Float): String =
        if (n % 1f == 0f) n.toInt().toString() else n.toString()

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        val urls = doc.select("img").mapNotNull { imageUrl(it) }
            .filter { it.startsWith("http") && !PAGE_EXCLUDE.containsMatchIn(it) }
            .distinct()
        if (urls.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        return urls.mapIndexed { index, imageUrl -> Page(index, getChapterUrl(chapter), imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document {
        val body = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry().use { it.body.string() }
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        return Jsoup.parse(body, url)
    }

    private fun imageUrl(img: Element): String? {
        val candidates = listOf(
            img.attr("abs:data-src"), img.attr("abs:data-lazy-src"),
            img.attr("abs:src"),
            img.attr("srcset").split(",").firstOrNull()?.trim()?.substringBefore(" ")
                ?.let { if (it.startsWith("http")) it else baseUrl + it } ?: "",
        )
        return candidates.firstOrNull {
            it.isNotBlank() && !it.startsWith("data:") &&
                !it.contains("logo", true) && !it.contains("avatar", true)
        }
    }

    private fun pathOf(url: String): String {
        val noQuery = url.substringBefore("?").substringBefore("#")
        return if (noQuery.startsWith("http")) {
            "/" + noQuery.removePrefix("https://").removePrefix("http://")
                .substringAfter("/", "")
        } else {
            noQuery
        }
    }

    private fun enc(text: String): String =
        URLEncoder.encode(text, "UTF-8").replace("+", "%20")

    companion object {
        private val DETAIL_REGEX = Regex("^/comic/[^/]+$")
        private val CHAPTER_REGEX = Regex("^/read/[^/]+/chapter-[^/]+$")
        private val RESERVED_REGEX = Regex("(?i)honeypot-trap.*")
        private val PAGE_EXCLUDE = Regex("(?i)logo|avatar|ads|ai-u|ibb\\.co|slot|chapter-footer")
        private val SORT_NAMES = arrayOf("Terbaru", "Populer", "Rating", "A-Z")
        private val SORT_VALUES = arrayOf("latest", "popular", "rating", "az")
        private val STATUS_NAMES = arrayOf("Semua", "Ongoing", "Completed", "Hiatus")
        private val STATUS_VALUES = arrayOf("", "ongoing", "completed", "hiatus")
        private val TYPE_NAMES = arrayOf("Semua", "Manga", "Manhwa", "Manhua")
        private val TYPE_VALUES = arrayOf("", "manga", "manhwa", "manhua")
        // Full genre list from /browse data-bf-genre-name, live 29 Dec 2026.
        private val GENRE_NAMES = arrayOf("Semua", "4-Koma", "Action", "Adaptation", "Adult", "Adventure", "Age Gap", "Ahegao", "Aliens", "Animals", "Anthology", "BDSM", "Bald", "Bara(ML)", "Based on a Novel", "Bbw", "Beasts", "Big Areolae", "Big Ass", "Big Breasts", "Blackmail", "Bloody", "Blowjob", "Bodyswap", "Boys", "Boys&#39; Love", "Bunny girl", "Cars", "Cheating", "Cheating/Infidelity", "Childhood Friends", "College life", "Comedy", "Comic", "Contest winning", "Cooking", "Crime", "Crossdressing", "Dark Fantasy", "Delinquents", "Dementia", "Demon", "Demons", "Dilf", "Doujinshi", "Drama", "Dungeons", "Ecchi", "Emperor&#39;s daughter", "Entertainment", "Explicit Sex", "Family", "Fan-Colored", "Fantas", "Fantasy", "Femdom", "Fetish", "Fight", "Fighting", "Finance", "Full Color", "Furry", "Game", "Gender Bender", "Genderswap", "Ghosts", "Girls", "Girls&#39; Love", "Glasses", "Gore", "Group", "Gyaru", "Harem", "Harlequin", "Hentai", "Hero", "Hidden Power", "Historical", "Horror", "Hotpants", "Huge breasts", "Impregnant", "Incest", "Isekai", "Josei", "Josei(W)", "Kids", "Knight", "Kodomo(Kid)", "Latest", "Loli", "Lolicon", "Long Strip", "MILF", "Magic", "Magical Girls", "Manga", "Manhua", "Manhwa", "Martial Art", "Martial Arts", "Mature", "Mecha", "Medical", "Military", "Monster", "Monster Girls", "Monsters", "Murim", "Music", "Mystery", "Mythology", "Nakadashi", "Necromancer", "Netorare", "Netorare/NTR", "Ninja", "Non-human", "Office", "Office Workers", "Omegaverse", "One-Shot", "Oneshot", "Overpowered Protagonist", "Parody", "Philosophical", "Police", "Post-Apocalyptic", "Pregnant", "Psychological", "Regression", "Reincarnation", "Return", "Returner", "Revenge", "Reverse Harem", "Reverse Isekai", "Rofan", "Romance", "Royal family", "Royalty", "SM/BDSM/SUB-DOM", "Samurai", "School", "School Life", "School girl uniform", "Sci-Fi", "Seinen", "Seinen(M)", "Seinin", "Sexual Violence", "Shotacon", "Shoujo", "Shoujo ai", "Shoujo(G)", "Shounen", "Shounen ai", "Shounen(B)", "Showbiz", "Silver &amp; Golden", "Slice of Life", "Smut", "Sole Female", "Sole Male", "Space", "Sport", "Sports", "Sports Growth", "Super Power", "Superhero", "Supernatural", "Supranatural", "Survival", "System", "Thick eyebrows", "Thriller", "Time Travel", "Tower", "Tower Climbing", "Toys", "Traditional Games", "Tragedy", "Transmigration", "Ugly Bastard", "Vampire", "Vampires", "Video Games", "Villainess", "Violence", "Virgin", "Virtual Reality", "Web Comic", "Webtoon", "Webtoons", "Wuxia", "Xianxia", "Xuanhuan", "Yakuzas", "Yaoi", "Yaoi(BL)", "Yuri", "Yuri(GL)", "Zombies", "apocalypse", "hairy", "tess")
        private val GENRE_VALUES = arrayOf("", "4-koma", "action", "adaptation", "adult", "adventure", "age gap", "ahegao", "aliens", "animals", "anthology", "bdsm", "bald", "bara(ml)", "based on a novel", "bbw", "beasts", "big areolae", "big ass", "big breasts", "blackmail", "bloody", "blowjob", "bodyswap", "boys", "boys' love", "bunny girl", "cars", "cheating", "cheating/infidelity", "childhood friends", "college life", "comedy", "comic", "contest winning", "cooking", "crime", "crossdressing", "dark fantasy", "delinquents", "dementia", "demon", "demons", "dilf", "doujinshi", "drama", "dungeons", "ecchi", "emperor's daughter", "entertainment", "explicit sex", "family", "fan-colored", "fantas", "fantasy", "femdom", "fetish", "fight", "fighting", "finance", "full color", "furry", "game", "gender bender", "genderswap", "ghosts", "girls", "girls' love", "glasses", "gore", "group", "gyaru", "harem", "harlequin", "hentai", "hero", "hidden power", "historical", "horror", "hotpants", "huge breasts", "impregnant", "incest", "isekai", "josei", "josei(w)", "kids", "knight", "kodomo(kid)", "latest", "loli", "lolicon", "long strip", "milf", "magic", "magical girls", "manga", "manhua", "manhwa", "martial art", "martial arts", "mature", "mecha", "medical", "military", "monster", "monster girls", "monsters", "murim", "music", "mystery", "mythology", "nakadashi", "necromancer", "netorare", "netorare/ntr", "ninja", "non-human", "office", "office workers", "omegaverse", "one-shot", "oneshot", "overpowered protagonist", "parody", "philosophical", "police", "post-apocalyptic", "pregnant", "psychological", "regression", "reincarnation", "return", "returner", "revenge", "reverse harem", "reverse isekai", "rofan", "romance", "royal family", "royalty", "sm/bdsm/sub-dom", "samurai", "school", "school life", "school girl uniform", "sci-fi", "seinen", "seinen(m)", "seinin", "sexual violence", "shotacon", "shoujo", "shoujo ai", "shoujo(g)", "shounen", "shounen ai", "shounen(b)", "showbiz", "silver &amp; golden", "slice of life", "smut", "sole female", "sole male", "space", "sport", "sports", "sports growth", "super power", "superhero", "supernatural", "supranatural", "survival", "system", "thick eyebrows", "thriller", "time travel", "tower", "tower climbing", "toys", "traditional games", "tragedy", "transmigration", "ugly bastard", "vampire", "vampires", "video games", "villainess", "violence", "virgin", "virtual reality", "web comic", "webtoon", "webtoons", "wuxia", "xianxia", "xuanhuan", "yakuzas", "yaoi", "yaoi(bl)", "yuri", "yuri(gl)", "zombies", "apocalypse", "hairy", "tess")
    }
}
