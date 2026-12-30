package eu.kanade.tachiyomi.multisrc.saymanhwa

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
import java.util.TimeZone

/**
 * SayManhwa (https://saymanhwa.net) dedicated parser, 29 Dec 2026.
 *
 * User screenshot 29 Dec 2026 09:13 WITA: Terbaru and Jelajahi
 * showed the identical list (generic engine read the homepage
 * sections for both), Populer presumably the same. The site is
 * server-rendered with its own routes per language, verified
 * live 29 Dec 2026 via impit_tls + phone proxy:
 * - Latest: /<lang>/latest?page=N, 24 article.series-card,
 *   63 pages (en). Popular: /<lang>/popular?page=N, 24 cards,
 *   different order (dirty-talk first vs absolute-hypnosis),
 *   10 pages (en). Page 2 differs from page 1.
 * - Search: /<lang>/series?q=<query> (header-search form).
 * - Genre filter: ?genre=<slug> on latest/popular (catalog
 *   filter form), verified genre=romance returns 24 cards.
 *   30 Dec 2026: list pruned to the 125 genres on the live
 *   /en/genres index (was 269 incl. other-language/junk slugs
 *   and 10 Indonesian labels); genre=mafia returns the same
 *   single series as /en/genres/mafia, genre=action 24 cards
 *   (9/24 overlap with unfiltered latest).
 * - Detail: /<lang>/series/<slug>, h1 title, JSON-LD author/
 *   genre/description/cover, status in .series-v72-meta rows,
 *   ALL chapters in one page as a.series-v72-chapter-row with
 *   data-chapter-number + time[datetime] (85 rows verified).
 *   Rows with .chapter-mini-lock are VIP-only: kept, marked
 *   with a lock in the name; the reader error says so honestly
 *   when no page images come back.
 * - Reader: img page images on img*.manhwabuddy.com (14 pages
 *   verified chapter 1, HTTP 200 image/jpeg), alt "... page N".
 * Site language codes: en es pt-br zh-cn ar zh-tw id fr vi th
 * de fil ja. versionId = 2, host-locked, own icon.
 */
abstract class SayManhwaSource(
    override val lang: String,
    private val siteLang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "SayManhwa"
    override val baseUrl = "https://saymanhwa.net"
    override val supportsLatest = true
    override val versionId = 2

    // No UA override: app UA must match WebView UA (see genericen).
    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "$siteLang,en;q=0.8")

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing("/$siteLang/popular?page=$page", page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing("/$siteLang/latest?page=$page", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        // Checklist 31 Dec 2026: genre form situs 269 opsi
        // (kode lama 125 dari indeks; sekarang lengkap form).
        // Server genre= satu saja (koma 0, repeat=terakhir),
        // jadi multi = gabungan/OR tiap genre, label jujur.
        // Sort/chapters gabung tiap fetch. Query teks rute
        // /series terpisah: genre+query error terlihat.
        val genres = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.values.orEmpty()
        val sort = filters.filterIsInstance<SortFilter>()
            .firstOrNull()?.value ?: "latest"
        val chapters = filters.filterIsInstance<ChaptersFilter>()
            .firstOrNull()?.value.orEmpty()
        if (query.isNotBlank()) {
            if (genres.isNotEmpty()) {
                throw IOException(
                    "Kosongkan pencarian untuk memakai filter " +
                        "genre / clear search to use genre filter",
                )
            }
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
                .replace("+", "%20")
            val path = "/$siteLang/series?q=$encoded" +
                if (page > 1) "&page=$page" else ""
            return listing(path, page, emptyIsError = false)
        }
        if (genres.size > 12) {
            throw IOException(
                "Maksimal 12 genre sekaligus / max 12 genres",
            )
        }
        val targets = if (genres.isEmpty()) listOf("") else genres
        val mangas = mutableListOf<SManga>()
        var hasNext = false
        for (genre in targets) {
            val params = mutableListOf<String>()
            if (genre.isNotBlank()) params += "genre=$genre"
            if (chapters.isNotBlank()) params += "chapters=$chapters"
            params += "page=$page"
            val result = listing(
                "/$siteLang/$sort?" + params.joinToString("&"),
                page,
                emptyIsError = false,
            )
            mangas += result.mangas
            if (result.hasNextPage) hasNext = true
        }
        val deduped = mangas.distinctBy { it.url }
        if (deduped.isEmpty() && page == 1 && genres.isEmpty()) {
            throw IOException("Daftar kosong / empty list — $name")
        }
        return MangasPage(deduped, deduped.isNotEmpty() && hasNext)
    }

    override fun getFilterList(): FilterList = FilterList(
        eu.kanade.tachiyomi.source.model.Filter.Header(
            "Genre tercentang digabung (OR); situs hanya " +
                "mendukung satu genre per permintaan",
        ),
        SortFilter(), ChaptersFilter(), GenreGroup(),
    )


    private class SortFilter : Filter.Select<String>(
        "Urutan",
        arrayOf("Terbaru", "Populer", "Completed"),
    ) {
        val value: String get() = arrayOf("latest", "popular", "completed")[state]
    }

    private class ChaptersFilter : Filter.Select<String>(
        "Jumlah Chapter",
        arrayOf("Semua", "Di bawah 50", "50-100", "Di atas 100"),
    ) {
        val value: String get() = arrayOf("", "under50", "50-100", "over100")[state]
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
            "3D" to "3d", "3D Anime" to "3d-anime", "Academy" to "academy",
            "Acting" to "acting", "Action" to "action", "Acton" to "acton",
            "Adaptation" to "adaptation", "Adapted to Anime" to "adapted-to-anime", "Adult" to "adult",
            "Adventure" to "adventure", "adventure.comedy" to "adventure-comedy", "Adventurer" to "adventurer",
            "AI Art" to "ai-art", "Aliens" to "aliens", "ANIMALS" to "animals",
            "Animation" to "animation", "Another chance" to "another-chance", "Apocalypse" to "apocalypse",
            "Award Winning" to "award-winning", "Based On A Novel" to "based-on-a-novel", "Based on Another Work" to "based-on-another-work",
            "Beasts" to "beasts", "BL" to "bl", "BL Uncensored" to "bl-uncensored",
            "Blood" to "blood", "Borderline H" to "borderline-h", "Bully" to "bully",
            "business" to "business", "Cheat" to "cheat", "Cheat system" to "cheat-system",
            "Cheat Systems" to "cheat-systems", "Childhood Friends" to "childhood-friends", "Click Here to Load All Chapters" to "click-here-to-load-all-chapters",
            "Cohabitation" to "cohabitation", "Collection of Stories" to "collection-of-stories", "Comedy" to "comedy",
            "Comedy Harem Mature Romance" to "comedy-harem-mature-romance", "Comic" to "comic", "Comics" to "comics",
            "Coming Soon" to "coming-soon", "Conspiracy" to "conspiracy", "Cooking" to "cooking",
            "Coworkers" to "coworkers", "Crazy MC" to "crazy-mc", "Crime" to "crime",
            "Crossdressing" to "crossdressing", "Cultivation" to "cultivation", "d Returner" to "d-returner",
            "Death Flag" to "death-flag", "DELINQUENT" to "delinquent", "Delinquents" to "delinquents",
            "Demon" to "demon", "Demons" to "demons", "Detectives" to "detectives",
            "Doujinshi" to "doujinshi", "Dragon" to "dragon", "Drama" to "drama",
            "Drama Ecchi Mystery Romance" to "drama-ecchi-mystery-romance", "Drama Fantasy Romance" to "drama-fantasy-romance", "Drama Gender Bender Seinen Supernatural" to "drama-gender-bender-seinen-supernatural",
            "Drama Harem Romance" to "drama-harem-romance", "Drama Harem Romance Mature" to "drama-harem-romance-mature", "Drama Harem Romance School Life" to "drama-harem-romance-school-life",
            "Drama Mature Romance" to "drama-mature-romance", "Drama Mature Romance Sci-Fi" to "drama-mature-romance-sci-fi", "Drama Romance Harem Mature" to "drama-romance-harem-mature",
            "Drama Romance Mature" to "drama-romance-mature", "Drama Romance Mature Smut" to "drama-romance-mature-smut", "Drama Romance School Life" to "drama-romance-school-life",
            "Drama Romance Smut Mature" to "drama-romance-smut-mature", "Dungeon" to "dungeon", "Dungeons" to "dungeons",
            "Ecchi" to "ecchi", "ecchi Fantasy" to "ecchi-fantasy", "Employee" to "employee",
            "Explicit Sex" to "explicit-sex", "Family" to "family", "Fantasy" to "fantasy",
            "Fantasy Harem" to "fantasy-harem", "Fetish" to "fetish", "Fight" to "fight",
            "Fighting" to "fighting", "Full Color" to "full-color", "future era" to "future-era",
            "G0re" to "g0re", "Game" to "game", "Gaming" to "gaming",
            "Gangs" to "gangs", "Gangster" to "gangster", "Gender Bender" to "gender-bender",
            "genderswap" to "genderswap", "Genius MC" to "genius-mc", "Ghosts" to "ghosts",
            "Girl Love" to "girl-love", "Gisaeng" to "gisaeng", "GL" to "gl",
            "GORE" to "gore", "Gyaru" to "gyaru", "Harem" to "harem",
            "Hentai Anime" to "hentai-anime", "High Fantasy" to "high-fantasy", "High Stakes Game" to "high-stakes-game",
            "Historical" to "historical", "History" to "history", "Horror" to "horror",
            "Hunter" to "hunter", "Hunters" to "hunters", "Incest" to "incest",
            "Isekai" to "isekai", "Japanese Webtoons" to "japanese-webtoons", "Josei" to "josei",
            "Kids" to "kids", "L0LI" to "l0li", "ladies" to "ladies",
            "Light Novels" to "light-novels", "LOLI" to "loli", "Long Strip" to "long-strip",
            "Mafia" to "mafia", "Maga" to "maga", "Magic" to "magic",
            "MAGIC ISEKAI" to "magic-isekai", "Magical Girl" to "magical-girl", "Magical Girls" to "magical-girls",
            "Manga Adaptation" to "manga-adaptation", "Mangaa" to "mangaa", "mangatoon" to "mangatoon",
            "Manhua" to "manhua", "Manhwa" to "manhwa", "manwha" to "manwha",
            "Martial Arts" to "martial-arts", "Mature" to "mature", "Mature Romance" to "mature-romance",
            "Mature woman" to "mature-woman", "MC" to "mc", "Mecha" to "mecha",
            "Medical" to "medical", "Medical System" to "medical-system", "Medicaldrama" to "medicaldrama",
            "Milf" to "milf", "Military" to "military", "Money" to "money",
            "Monster" to "monster", "Monster Girls" to "monster-girls", "Monster Tamer" to "monster-tamer",
            "Monsters" to "monsters", "MONSTERS ACTION" to "monsters-action", "Motion" to "motion",
            "Murim" to "murim", "Music" to "music", "Mystery" to "mystery",
            "Necromancer" to "necromancer", "Necromancy" to "necromancy", "Ninja" to "ninja",
            "NTR" to "ntr", "Nudity" to "nudity", "OEL" to "oel",
            "Office" to "office", "Office Politics" to "office-politics", "Office Workers" to "office-workers",
            "One Shot" to "one-shot", "OP" to "op", "OP MC" to "op-mc",
            "Otherworld" to "otherworld", "Overpowere" to "overpowere", "Overpowered" to "overpowered",
            "Parody Anime" to "parody-anime", "Person in a Strange World" to "person-in-a-strange-world", "Philosophical" to "philosophical",
            "Police" to "police", "political" to "political", "Politics" to "politics",
            "Possession" to "possession", "Post apocalyptic" to "post-apocalyptic", "Psychological" to "psychological",
            "R-18" to "r-18", "R-8" to "r-8", "Raw" to "raw",
            "Read Chapter 1" to "read-chapter-1", "Rebirth" to "rebirth", "Regression" to "regression",
            "Reincarnated in the Future" to "reincarnated-in-the-future", "Reincarnation" to "reincarnation", "Return" to "return",
            "Returned" to "returned", "Returner" to "returner", "Revenge" to "revenge",
            "Reverse Harem" to "reverse-harem", "Reverse Time" to "reverse-time", "Romance" to "romance",
            "Royal family" to "royal-family", "Royalty" to "royalty", "Ruthless Protagonist" to "ruthless-protagonist",
            "S3XU@L V10L3NC3" to "s3xu-l-v10l3nc3", "Sage" to "sage", "Salaryman" to "salaryman",
            "Samurai" to "samurai", "School" to "school", "School Life" to "school-life",
            "Sci-Fi" to "sci-fi", "Seinen" to "seinen", "Sexual Abuse" to "sexual-abuse",
            "Sexual Content" to "sexual-content", "SEXUAL VIOLENCE" to "sexual-violence", "SHOTA" to "shota",
            "Shoujo" to "shoujo", "Shoujo-ai" to "shoujo-ai", "Shoune" to "shoune",
            "Shounen" to "shounen", "Shounen-ai" to "shounen-ai", "Shounen(B)" to "shounen-b",
            "Si-fi" to "si-fi", "Siblings" to "siblings", "Slice of Life" to "slice-of-life",
            "Smart MC" to "smart-mc", "Smut" to "smut", "Sports" to "sports",
            "Story" to "story", "SUGGESTIVE" to "suggestive", "Super Power" to "super-power",
            "SUPERHERO" to "superhero", "Superheroes" to "superheroes", "SUPERNATURA" to "supernatura",
            "Supernatural" to "supernatural", "Superpower" to "superpower", "superpowers" to "superpowers",
            "Superpowers System" to "superpowers-system", "Survival" to "survival", "Sword" to "sword",
            "Sword and Magic" to "sword-and-magic", "system" to "system", "Systems" to "systems",
            "Tamer" to "tamer", "teacher" to "teacher", "Terror" to "terror",
            "Thriller" to "thriller", "Time Travel" to "time-travel", "Tower" to "tower",
            "Tragedy" to "tragedy", "Transfer Students" to "transfer-students", "Transmigrating" to "transmigrating",
            "Traverse" to "traverse", "Uncensored" to "uncensored", "Uncensored Anime" to "uncensored-anime",
            "Uncensored Manhwa" to "uncensored-manhwa", "Unparalleled" to "unparalleled", "Urban Fantasy" to "urban-fantasy",
            "Vampire" to "vampire", "Vampires" to "vampires", "Vi0lence" to "vi0lence",
            "Video Game" to "video-game", "VIDEO GAMES" to "video-games", "Villain" to "villain",
            "Villainess" to "villainess", "Violence" to "violence", "Virtual" to "virtual",
            "Virtual Reality" to "virtual-reality", "VRMMO" to "vrmmo", "Weak-to-Strong" to "weak-to-strong",
            "Web Comic" to "web-comic", "Web Novels" to "web-novels", "Webtoon" to "webtoon",
            "Webtoons" to "webtoons", "Western" to "western", "Work Life" to "work-life",
            "Wuxia" to "wuxia", "Xuanhuan" to "xuanhuan", "Yaoi" to "yaoi",
            "Yuri" to "yuri", "Zombies" to "zombies",
        ),
    )


    private suspend fun listing(
        path: String,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = doc.select("article.series-card").mapNotNull { card ->
            val link = card.selectFirst("h2 a[href]")
                ?: card.selectFirst("a.series-card-cover[href]")
                ?: return@mapNotNull null
            val url = normalizeUrl(link.attr("href"))
            if (!MANGA_REGEX.matches(url)) return@mapNotNull null
            val title = link.text().trim()
                .ifBlank {
                    card.selectFirst("img")?.attr("alt")
                        ?.removeSuffix(" cover")?.trim().orEmpty()
                }
                .takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = url
                manga.thumbnail_url = coverUrl(card.selectFirst("img"))
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException("Daftar kosong / empty list — $baseUrl$path")
        }
        val hasNext = doc.select("a[href]").any { a ->
            a.attr("href").contains("page=${page + 1}")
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
        val doc = fetchDocument(baseUrl + manga.url)
        val title = doc.selectFirst("h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException(
                "Judul tidak ditemukan / title not found — ${manga.url}",
            )
        val details = if (fetchDetails) {
            val ld = doc.selectFirst("script[type=application/ld+json]")
                ?.data().orEmpty()
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url =
                    doc.selectFirst("meta[property=og:image]")
                        ?.attr("content")?.takeIf { it.startsWith("http") }
                        ?: manga.thumbnail_url
                created.author = ldNames(ld, "author")
                created.artist = ldNames(ld, "creator")
                created.genre = doc.select("a[href*=/genres/]")
                    .map { it.text().trim() }
                    .filter { it.isNotBlank() }
                    .distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.description =
                    doc.selectFirst("meta[property=og:description]")
                        ?.attr("content")?.trim()
                        ?.takeIf { it.isNotBlank() }
                created.status = statusOf(doc)
                created.initialized = true
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select("a.series-v72-chapter-row[data-chapter-number]")
                .mapNotNull { row ->
                    val url = normalizeUrl(row.attr("href"))
                    if (!CHAPTER_REGEX.matches(url)) return@mapNotNull null
                    val number = row.attr("data-chapter-number")
                        .toFloatOrNull() ?: -1f
                    val locked = row.selectFirst(".chapter-mini-lock") != null
                    val label = row.selectFirst(".series-chapter-number-text")
                        ?.text()?.trim()?.takeIf { it.isNotBlank() }
                        ?: "Chapter ${formatNumber(number)}"
                    SChapter.create().also { chapter ->
                        chapter.url = url
                        chapter.name = if (locked) "🔒 $label" else label
                        chapter.chapter_number = number
                        chapter.date_upload = parseDate(
                            row.selectFirst("time[datetime]")
                                ?.attr("datetime"),
                        )
                    }
                }.distinctBy { it.url }
                .sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val doc = fetchDocument(url)
        val images = doc.select("img[src]")
            .mapNotNull { img ->
                val src = img.absUrl("src")
                if (!src.startsWith("http")) return@mapNotNull null
                val alt = img.attr("alt")
                val number = PAGE_ALT_REGEX.find(alt)
                    ?.groupValues?.get(1)?.toIntOrNull()
                    ?: return@mapNotNull null
                if (!src.contains("/chapters/")) return@mapNotNull null
                number to src
            }
            .distinctBy { it.second }
            .sortedBy { it.first }
            .map { it.second }
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — bab " +
                    "ini mungkin khusus VIP, buka di WebView dan " +
                    "login / this chapter may be VIP-only, open it " +
                    "in WebView and log in: $url",
            )
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun coverUrl(img: org.jsoup.nodes.Element?): String? =
        img?.absUrl("src")?.takeIf { it.startsWith("http") }
            ?: img?.absUrl("data-src")?.takeIf { it.startsWith("http") }

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl).substringBefore("?")
            .trimEnd('/')
        return if (path.startsWith("/")) path else "/$path"
    }

    private fun statusOf(doc: Document): Int {
        val text = doc.select(".series-v72-meta-row")
            .joinToString(" ") { it.text() }.lowercase()
        return when {
            "completed" in text || "selesai" in text -> SManga.COMPLETED
            "ongoing" in text || "berlanjut" in text -> SManga.ONGOING
            "hiatus" in text -> SManga.ON_HIATUS
            "cancelled" in text || "canceled" in text ||
                "dropped" in text -> SManga.CANCELLED
            else -> SManga.UNKNOWN
        }
    }

    private fun ldNames(ld: String, key: String): String? {
        val block = Regex(""""$key"\s*:\s*\[(.*?)]""", RegexOption.DOT_MATCHES_ALL)
            .find(ld)?.groupValues?.get(1) ?: return null
        return Regex(""""name"\s*:\s*"([^"]+)"""")
            .findAll(block).map { it.groupValues[1].trim() }
            .filter { it.isNotBlank() }.distinct().joinToString()
            .takeIf { it.isNotBlank() }
    }

    private fun formatNumber(number: Float): String =
        if (number % 1f == 0f) number.toInt().toString() else number.toString()

    private fun parseDate(value: String?): Long {
        val text = value?.trim().orEmpty()
        if (text.isBlank()) return 0L
        for (pattern in DATE_PATTERNS) {
            try {
                val format = SimpleDateFormat(pattern, Locale.US)
                format.timeZone = TimeZone.getTimeZone("UTC")
                return format.parse(text)?.time ?: continue
            } catch (e: Exception) {
                // try next pattern
            }
        }
        return 0L
    }

    private suspend fun fetchDocument(url: String): Document {
        val doc = try {
            val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
                .use { it.body.string() }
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
        val title = doc.title().lowercase()
        if ("just a moment" in title ||
            doc.selectFirst("form[action*=challenge]") != null
        ) {
            throw IOException(
                "Cloudflare meminta verifikasi / verification " +
                    "required — buka SayManhwa di WebView sekali, " +
                    "lalu kembali dan coba lagi / open SayManhwa " +
                    "in WebView once, then retry: $baseUrl",
            )
        }
        return doc
    }

    companion object {
        private val MANGA_REGEX =
            Regex("""/[a-z\-]+/series/[a-z0-9][a-z0-9\-]*""")
        private val CHAPTER_REGEX =
            Regex("""/[a-z\-]+/series/[a-z0-9][a-z0-9\-]*/chapter-[0-9]+(?:\.[0-9]+)?""")
        private val PAGE_ALT_REGEX = Regex("""(?i)page\s*(\d+)""")
        private val DATE_PATTERNS = listOf(
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd",
        )
    }
}
