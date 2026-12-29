package eu.kanade.tachiyomi.extension.id.hwagotr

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
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.util.Locale

/**
 * Hwago (https://01.hwago.com): Astro SSR: /browse?page=N&q=&genre=&sort=popular (all 200, q/genre proven to change results), detail /comic/<slug>, reader /read/<slug>/chapter-N pages hwg.imgsvr.my.id (200). Uncensored/adult titles -> MIXED.
 * versionId = 2 so the source ID differs from any Keiyoushi source of
 * the same name/lang. Own extension + site logo icon.
 */
class Hwago : HttpSource() {
    init { HostLock.verify() }

    override val name = "Hwago"
    override val baseUrl = "https://01.hwago.com"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")

    // ------------------------------------------------------------- HTTP

    private suspend fun fetchDocument(url: String): Document {
        val response = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry()
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        response.use {
            if (!it.isSuccessful) throw IOException("HTTP ${it.code} — $url")
            val html = it.body.string()
            if (html.isBlank()) throw IOException("Respons kosong / empty response — $url")
            if (html.contains("Just a moment", true) || html.contains("cf-challenge", true) ||
                html.contains("Attention Required", true)
            ) {
                throw IOException(
                    "Cloudflare challenge — buka situs di browser dulu / " +
                        "open the site in a browser first: $url",
                )
            }
            return Jsoup.parse(html, url)
        }
    }

    private suspend fun fetchJson(url: String): JSONObject {
        val response = try {
            client.newCall(GET(url, headers)).awaitSuccessRetry()
        } catch (e: Exception) {
            throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
        }
        response.use {
            if (!it.isSuccessful) throw IOException("HTTP ${it.code} — $url")
            return try {
                JSONObject(it.body.string())
            } catch (e: Exception) {
                throw IOException("Respons bukan JSON / non-JSON response — $url", e)
            }
        }
    }

    // ------------------------------------------------------------- lists

    override suspend fun getPopularManga(page: Int): MangasPage = listing(page, POPULAR_URL, "", "")

    override suspend fun getLatestUpdates(page: Int): MangasPage = listing(page, LATEST_URL, "", "")

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        var genre = ""
        var extraParams = ""
        filters.forEach { filter ->
            when (filter) {
                is SortFilter -> if (filter.value.isNotBlank()) {
                    extraParams += "&sort=${filter.value}"
                }
                is StatusFilter -> if (filter.value.isNotBlank()) {
                    extraParams += "&status=${filter.value}"
                }
                is TypeFilter -> if (filter.value.isNotBlank()) {
                    extraParams += "&type=${filter.value}"
                }
                else -> Unit
            }
            if (filter is GenreGroup) {
                genre = filter.state
                    .filter { it.state == Filter.TriState.STATE_INCLUDE }
                    .joinToString(",") { it.slug }
            }
        }
        val template = when {
            genre.isNotBlank() && GENRE_URL.isNotBlank() -> GENRE_URL
            query.isNotBlank() -> SEARCH_URL
            else -> POPULAR_URL
        }
        return listing(page, template + extraParams, query.trim(), genre)
    }

    private suspend fun listing(page: Int, template: String, query: String, genre: String): MangasPage {
        if (template.startsWith("API:")) return apiListing(page, template, query, genre)
        if (template == "CLIENT_HOME") {
            // Search page is client-rendered; filter the SSR homepage.
            if (page > 1) return MangasPage(emptyList(), false)
            val items = parseList(fetchDocument(POPULAR_URL))
                .filter { it.title.contains(query, ignoreCase = true) }
            return MangasPage(items, false)
        }
        val url = buildUrl(template, page, query, genre)
        val doc = fetchDocument(url)
        val rawItems = parseList(doc)
        var items = rawItems
        if (query.isNotBlank() && template == GENRE_URL) {
            items = items.filter { it.title.contains(query, ignoreCase = true) }
        }
        if (rawItems.isEmpty() && page == 1 && query.isBlank()) {
            throw IOException("Tidak ada judul ditemukan / no titles parsed — $url")
        }
        // EXT17-06: hasNext from raw page before client query filter
        val hasNext = PAGED && rawItems.isNotEmpty() && (
            doc.select("a[href]").any { a ->
                val href = a.attr("href")
                href.contains("page=${page + 1}") || href.contains("/page/${page + 1}")
            } || rawItems.size >= 20
            )
        return MangasPage(items, hasNext)
    }

    private fun buildUrl(template: String, page: Int, query: String, genre: String): String =
        template.replace("{page}", page.toString())
            .replace("{genre}", genre)
            .replace("{query}", URLEncoder.encode(query, "UTF-8").replace("+", "%20"))

    /** DreamTeams-style JSON API listing; unused templates never reach here. */
    private suspend fun apiListing(page: Int, template: String, query: String, genre: String): MangasPage {
        val sort = if (template == "API:latest") "latest" else "popular"
        val builder = "https://api.dreamteams.ink/api/search".toHttpUrl().newBuilder()
            .addQueryParameter("type", "COMIC")
            .addQueryParameter("sort", sort)
            .addQueryParameter("limit", "30")
            .addQueryParameter("page", page.toString())
        if (query.isNotBlank()) builder.addQueryParameter("q", query)
        if (genre.isNotBlank()) builder.addQueryParameter("genre", genre)
        val json = fetchJson(builder.build().toString())
        val data = json.optJSONArray("data") ?: json.optJSONArray("items")
        val items = mutableListOf<SManga>()
        if (data != null) {
            for (i in 0 until data.length()) {
                val obj = data.optJSONObject(i) ?: continue
                val slug = obj.optText("slug").orEmpty().trim()
                val title = obj.optText("title").orEmpty().trim()
                if (slug.isBlank() || title.isBlank()) continue
                items += SManga.create().apply {
                    url = "/comic/$slug"
                    this.title = title
                    thumbnail_url = obj.optText("poster_image_url").orEmpty().trim()
                        .takeIf { it.startsWith("http") }
                    initialized = false
                }
            }
        }
        val total = json.optInt("total", items.size)
        return MangasPage(items, page * 30 < total)
    }

    private fun parseList(doc: Document): List<SManga> {
        val byUrl = linkedMapOf<String, MutableList<Element>>()
        doc.select("a[href]").forEach { a ->
            val href = a.absUrl("href").ifBlank { a.attr("href").trim() }
            if (DETAIL_REGEX.containsMatchIn(href)) {
                byUrl.getOrPut(pathOf(href)) { mutableListOf() }.add(a)
            }
        }
        return byUrl.mapNotNull { (path, anchors) ->
            val alt = anchors.firstNotNullOfOrNull { a ->
                a.select("img").firstNotNullOfOrNull { img ->
                    img.attr("alt").trim().removePrefix("Cover ").takeIf { it.length > 2 }
                }
            }
            val text = anchors.map { it.text().trim() }
                .flatMap { it.lines() }
                .map { it.trim() }
                .filter {
                    it.length > 2 && !it.startsWith("Chapter", true) &&
                        !it.equals("Start Reading", true) && it.toFloatOrNull() == null
                }
                .maxByOrNull { it.length }
            val title = alt ?: text ?: return@mapNotNull null
            val cover = anchors.firstNotNullOfOrNull { a ->
                a.select("img").firstNotNullOfOrNull { imgUrl(it) }
            }
            SManga.create().apply {
                url = path
                this.title = title
                thumbnail_url = cover
                initialized = false
            }
        }
    }

    private fun imgUrl(img: Element): String? {
        val candidates = listOf(
            img.attr("abs:data-src"),
            img.attr("abs:data-lazy-src"),
            img.attr("abs:src"),
            img.attr("data-srcset").substringBefore(" ").trim(),
            img.attr("srcset").substringBefore(" ").trim(),
        )
        return candidates.firstOrNull { c ->
            c.isNotBlank() && !c.startsWith("data:") &&
                !c.endsWith(".svg", true) && "logo" !in c.lowercase(Locale.ROOT)
        }?.let { if (it.startsWith("//")) "https:$it" else it }
    }

    private fun pathOf(href: String): String = runCatching {
        val uri = URI(href.trim())
        buildString {
            append(uri.rawPath.ifBlank { "/" })
            uri.rawQuery?.let { append("?").append(it) }
        }
    }.getOrDefault(href.trim().removePrefix(baseUrl))

    // ------------------------------------------------------------- detail

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val url = getMangaUrl(manga)
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val doc = fetchDocument(url)
        val details = if (fetchDetails) parseDetails(doc, manga) else manga
        val chapterList = if (fetchChapters) parseChapters(doc, manga, url) else chapters
        return SMangaUpdate(details, chapterList)
    }

    private fun parseDetails(doc: Document, manga: SManga): SManga {
        val title = doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: manga.title
        val genres = doc.select("a[href*=/genre/], a[href*=/category/], a[href*=/tag/], a[href*=/tax/]")
            .map { it.text().trim() }
            .filter { it.isNotBlank() && it.length < 40 }
            .distinct()
        val description = doc.select("p").map { it.text().trim() }
            .filter { it.length > 60 }
            .maxByOrNull { it.length }
            ?: doc.selectFirst("meta[name=description]")?.attr("content")?.trim()
            ?: doc.selectFirst("meta[property=og:description]")?.attr("content")?.trim()
        val body = doc.body()?.text()?.lowercase(Locale.ROOT).orEmpty()
        return SManga.create().apply {
            url = manga.url
            this.title = title
            thumbnail_url = doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?.trim()?.takeIf { it.startsWith("http") } ?: manga.thumbnail_url
            author = null
            this.description = description?.takeIf { it.isNotBlank() }
            genre = genres.joinToString().takeIf { it.isNotBlank() }
            status = when {
                "completed" in body || "tamat" in body -> SManga.COMPLETED
                "hiatus" in body -> SManga.ON_HIATUS
                "ongoing" in body || "berjalan" in body -> SManga.ONGOING
                else -> SManga.UNKNOWN
            }
            initialized = true
        }
    }

    private fun parseChapters(doc: Document, manga: SManga, mangaUrl: String): List<SChapter> {
        val seriesSlug = manga.url.trim('/').substringAfterLast('/')
        // Anchor text is "Chapter <n> <views> <relative date>"
        // (e.g. "Chapter 28 60 3 bulan lalu"); shortcut anchors
        // "Chapter Pertama"/"Chapter Terbaru" point at the first/
        // latest chapter with no number or date. Rebuild the name
        // from the URL number and let the dated list anchor win
        // dedup so date_upload is real (29 Dec 2026 screenshot).
        val anchors = doc.select("a[href]").filter { a ->
            val href = a.absUrl("href").ifBlank { a.attr("href").trim() }
            CHAPTER_REGEX.containsMatchIn(href) &&
                (seriesSlug.isBlank() || seriesSlug in href)
        }.groupBy { a ->
            pathOf(a.absUrl("href").ifBlank { a.attr("href").trim() })
        }.values.map { group ->
            group.firstOrNull {
                RELATIVE_REGEX.containsMatchIn(it.text().lowercase(Locale.ROOT))
            } ?: group.first()
        }
        val chapters = anchors.mapNotNull { a ->
            val href = a.absUrl("href").ifBlank { a.attr("href").trim() }
            val number = (NUMBER_REGEX.find(href)?.groupValues?.get(1)
                ?: NUMBER_REGEX.find(a.text())?.groupValues?.get(1))
                ?.replace(Regex("""^(\d+)-(\d+)$"""), "$1.$2")?.toFloatOrNull() ?: -1f
            val name = if (number >= 0) {
                "Chapter ${formatNumber(number)}"
            } else {
                a.text().lines().map { it.trim() }
                    .firstOrNull { it.contains("chapter", true) && it.length < 80 }
                    ?: a.text().trim()
            }
            if (name.isBlank()) return@mapNotNull null
            SChapter.create().apply {
                url = pathOf(href)
                this.name = name
                chapter_number = number
                date_upload = parseRelativeDate(a.text())
            }
        }.distinctBy { it.url }
            .sortedByDescending { it.chapter_number }
        if (chapters.isNotEmpty()) return chapters
        if (SINGLE_CHAPTER) {
            return listOf(
                SChapter.create().apply {
                    url = manga.url
                    name = "Chapter 1"
                    chapter_number = 1f
                },
            )
        }
        throw IOException("Tidak ada chapter ditemukan / no chapters parsed — $mangaUrl")
    }

    private fun formatNumber(number: Float): String =
        if (number % 1f == 0f) number.toInt().toString() else number.toString()

    private fun parseRelativeDate(text: String, now: Long = System.currentTimeMillis()): Long {
        val clean = text.lowercase(Locale.ROOT)
        if (clean.contains("just now") || clean.contains("baru saja")) return now
        val match = RELATIVE_REGEX.find(clean) ?: return 0L
        val amount = match.groupValues[1].toLongOrNull() ?: return 0L
        val unitMs = when (match.groupValues[2]) {
            "second", "seconds", "detik" -> 1_000L
            "minute", "minutes", "menit" -> 60_000L
            "hour", "hours", "jam" -> 3_600_000L
            "day", "days", "hari" -> DAY_MS
            "week", "weeks", "minggu" -> 7 * DAY_MS
            "month", "months", "bulan" -> 30 * DAY_MS
            "year", "years", "tahun" -> 365 * DAY_MS
            else -> return 0L
        }
        return now - amount * unitMs
    }

    // ------------------------------------------------------------- reader

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter)
        val doc = fetchDocument(url)
        var images = doc.select("img").mapNotNull { imgUrl(it) }
            .filter { img ->
                val lower = img.lowercase(Locale.ROOT)
                !lower.endsWith(".gif") && "banner" !in lower && "avatar" !in lower &&
                    "gravatar" !in lower && "coming" !in lower && "-cover" !in lower &&
                    "/ads/" !in lower && "/cover/" !in lower && "histats" !in lower
            }
            .distinct()
        if (PAGE_HOST.isNotBlank()) {
            val hosted = images.filter { PAGE_HOST in it }
            if (hosted.isNotEmpty()) images = hosted
        }
        if (images.isEmpty()) {
            // Some readers keep page URLs only in the embedded JSON payload.
            images = IMAGE_URL_REGEX.findAll(doc.html()).map { it.value }
                .filter { PAGE_HOST.isBlank() || PAGE_HOST in it }
                .distinct().toList()
        }
        if (images.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — $url")
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String =
        if (manga.url.startsWith("http")) manga.url else baseUrl + manga.url

    override fun getChapterUrl(chapter: SChapter): String =
        if (chapter.url.startsWith("http")) chapter.url else baseUrl + chapter.url

    // ------------------------------------------------------------- filters

    override fun getFilterList(): FilterList = FilterList(SortFilter(), StatusFilter(), TypeFilter(), GenreGroup(GENRES))


    private class SortFilter : Filter.Select<String>("Urutan", SORT_NAMES) {
        val value: String get() = SORT_VALUES[state]
    }
    private class StatusFilter : Filter.Select<String>("Status", STATUS_NAMES) {
        val value: String get() = STATUS_VALUES[state]
    }
    private class TypeFilter : Filter.Select<String>("Tipe", TYPE_NAMES) {
        val value: String get() = TYPE_VALUES[state]
    }
    private class GenreFilter(name: String, val slug: String) : Filter.TriState(name)

    private class GenreGroup(genres: List<Pair<String, String>>) :
        Filter.Group<GenreFilter>("Genre", genres.map { (name, slug) -> GenreFilter(name, slug) })

    private companion object {
        const val DAY_MS = 86_400_000L
        const val POPULAR_URL = "https://01.hwago.com/browse?sort=popular&page={page}"
        const val LATEST_URL = "https://01.hwago.com/browse?page={page}"
        const val SEARCH_URL = "https://01.hwago.com/browse?q={query}&page={page}"
        const val GENRE_URL = "https://01.hwago.com/browse?genre={genre}&page={page}"
        const val PAGE_HOST = "hwg.imgsvr.my.id"
        const val PAGED = true
        const val SINGLE_CHAPTER = false
        val DETAIL_REGEX = Regex("""/comic/[^/]+/?$""")
        val CHAPTER_REGEX = Regex("""/read/[^/]+/chapter-[^/]+/?$""")
        val NUMBER_REGEX = Regex("""(?:chapter[-/ ]?|ch\.?\s*)([\d]+(?:[.-][\d]+)?)""", RegexOption.IGNORE_CASE)
        val RELATIVE_REGEX = Regex(
            """(\d+)\s*(seconds?|minutes?|hours?|days?|weeks?|months?|years?|detik|menit|jam|hari|minggu|bulan|tahun)\b""",
        )
        val IMAGE_URL_REGEX = Regex("""https?://[^\s"'\\]+\.(?:jpg|jpeg|png|webp|avif)(?:\?[^\s"'\\]*)?""")
        private val SORT_NAMES = arrayOf("Terbaru", "Populer", "Rating", "A-Z")
        private val SORT_VALUES = arrayOf("latest", "popular", "rating", "az")
        private val STATUS_NAMES = arrayOf("Semua", "Ongoing", "Completed", "Hiatus")
        private val STATUS_VALUES = arrayOf("", "ongoing", "completed", "hiatus")
        private val TYPE_NAMES = arrayOf("Semua", "Manga", "Manhwa", "Manhua")
        private val TYPE_VALUES = arrayOf("", "manga", "manhwa", "manhua")
        val GENRES: List<Pair<String, String>> = listOf("Action" to "action", "Adaptation" to "adaptation", "Adult" to "adult", "Adventure" to "adventure", "Age Gap" to "age-gap", "Ahegao" to "ahegao", "Aliens" to "aliens", "Animals" to "animals", "Anthology" to "anthology", "Bald" to "bald", "Baraml" to "baraml", "Bbw" to "bbw", "Bdsm" to "bdsm", "Beasts" to "beasts", "Big Areolae" to "big-areolae", "Big Ass" to "big-ass", "Big Breast" to "big-breast", "Big Breasts" to "big-breasts", "Big Dick" to "big-dick", "Big Penis" to "big-penis", "Blackmail" to "blackmail", "Blindfold" to "blindfold", "Bloody" to "bloody", "Blowjob" to "blowjob", "Bodyswap" to "bodyswap", "Bondage" to "bondage", "Boys" to "boys", "Boys Love" to "boys-love", "Bunny Girl" to "bunny-girl", "Cars" to "cars", "Cheating" to "cheating", "Cheatinginfidelity" to "cheatinginfidelity", "Childhood Friends" to "childhood-friends", "Collar" to "collar", "College Life" to "college-life", "Comedy" to "comedy", "Contest Winning" to "contest-winning", "Cooking" to "cooking", "Crime" to "crime", "Crossdressing" to "crossdressing", "Cunnilingus" to "cunnilingus", "Curse" to "curse", "Dark Skin" to "dark-skin", "Defloration" to "defloration", "Delinquents" to "delinquents", "Dementia" to "dementia", "Demon" to "demon", "Demons" to "demons", "Dilf" to "dilf", "Doujinshi" to "doujinshi", "Drama" to "drama", "Dungeons" to "dungeons", "Ecchi" to "ecchi", "Emperors Daughte" to "emperors-daughte", "Emperors Daughter" to "emperors-daughter", "Exhibitionism" to "exhibitionism", "Fan Colored" to "fan-colored", "Fantasy" to "fantasy", "Femdom" to "femdom", "Fetish" to "fetish", "Fight" to "fight", "Fingering" to "fingering", "Footjob" to "footjob", "Full Color" to "full-color", "Futanari" to "futanari", "Game" to "game", "Gender Bender" to "gender-bender", "Genderswap" to "genderswap", "Ghost" to "ghost", "Ghosts" to "ghosts", "Girls" to "girls", "Girls Love" to "girls-love", "Glasses" to "glasses", "Gore" to "gore", "Group" to "group", "Gyaru" to "gyaru", "Hairy" to "hairy", "Harem" to "harem", "Harlequin" to "harlequin", "Hentai" to "hentai", "Historical" to "historical", "Horror" to "horror", "Hotpants" to "hotpants", "Huge Breasts" to "huge-breasts", "Humiliation" to "humiliation", "Impregnant" to "impregnant", "Incest" to "incest", "Isekai" to "isekai", "Josei" to "josei", "Joseiw" to "joseiw", "Kemomimi" to "kemomimi", "Kids" to "kids", "Kodomokid" to "kodomokid", "Latest" to "latest", "Lingerie" to "lingerie", "Lolicon" to "lolicon", "Long Strip" to "long-strip", "Magic" to "magic", "Magical Girls" to "magical-girls", "Manga" to "manga", "Manhwa" to "manhwa", "Martial Arts" to "martial-arts", "Masturbation" to "masturbation", "Mature" to "mature", "Mecha" to "mecha", "Medical" to "medical", "Milf" to "milf", "Military" to "military", "Mind Control" to "mind-control", "Modern Romance" to "modern-romance", "Monster Girls" to "monster-girls", "Monsters" to "monsters", "Murim" to "murim", "Music" to "music", "Musyc" to "musyc", "Mystery" to "mystery", "Nakadashi" to "nakadashi", "Netorare" to "netorare", "Netorarentr" to "netorarentr", "Ninja" to "ninja", "Non Human" to "non-human", "Ntr" to "ntr", "Obsessive Male Lead" to "obsessive-male-lead", "Office Workers" to "office-workers", "Omegaverse" to "omegaverse", "One Shot" to "one-shot", "Oneshoot" to "oneshoot", "Oneshot" to "oneshot", "Paizuri" to "paizuri", "Parody" to "parody", "Philosophical" to "philosophical", "Police" to "police", "Possession" to "possession", "Post Apocalyptic" to "post-apocalyptic", "Pregnant" to "pregnant", "Psychological" to "psychological", "Rape" to "rape", "Regression" to "regression", "Reincarnation" to "reincarnation", "Revenge" to "revenge", "Reverse Harem" to "reverse-harem", "Reverse Isekai" to "reverse-isekai", "Rofan" to "rofan", "Romance" to "romance", "Royal Family" to "royal-family", "Royalty" to "royalty", "Runaway" to "runaway", "Samurai" to "samurai", "School" to "school", "School Girl Uniform" to "school-girl-uniform", "School Life" to "school-life", "Sci Fi" to "sci-fi", "Seinen" to "seinen", "Seinenm" to "seinenm", "Sex Toys" to "sex-toys", "Shotacon" to "shotacon", "Shoujo" to "shoujo", "Shoujo Ai" to "shoujo-ai", "Shoujog" to "shoujog", "Shounen" to "shounen", "Shounen Ai" to "shounen-ai", "Shounenb" to "shounenb", "Showbiz" to "showbiz", "Silver  Golden" to "silver--golden", "Slice Of Life" to "slice-of-life", "Small Breast" to "small-breast", "Smbdsmsub Dom" to "smbdsmsub-dom", "Smut" to "smut", "Sole Female" to "sole-female", "Sole Male" to "sole-male", "Space" to "space", "Sport" to "sport", "Sports" to "sports", "Stocking" to "stocking", "Story Arc" to "story-arc", "Sumata" to "sumata", "Super Power" to "super-power", "Superhero" to "superhero", "Supernatural" to "supernatural", "Supranatural" to "supranatural", "Survival" to "survival", "System" to "system", "Teacher" to "teacher", "Thick Eyebrows" to "thick-eyebrows", "Thriler" to "thriler", "Thriller" to "thriller", "Time Travel" to "time-travel", "Tomboy" to "tomboy", "Tower Climbing" to "tower-climbing", "Toys" to "toys", "Traditional Games" to "traditional-games", "Tragedy" to "tragedy", "Transmigration" to "transmigration", "Ugly Bastard" to "ugly-bastard", "Vampires" to "vampires", "Video Games" to "video-games", "Villainess" to "villainess", "Violence" to "violence", "Virgin" to "virgin", "Virginity" to "virginity", "Virtual Reality" to "virtual-reality", "Web Comic" to "web-comic", "Webtoon" to "webtoon", "Webtoons" to "webtoons", "Wuxia" to "wuxia", "X Ray" to "x-ray", "Xianxia" to "xianxia", "Xuanhuan" to "xuanhuan", "Yakuzas" to "yakuzas", "Yaoi" to "yaoi", "Yaoibl" to "yaoibl", "Yuri" to "yuri", "Yurigl" to "yurigl", "Zombies" to "zombies")
    }
}
