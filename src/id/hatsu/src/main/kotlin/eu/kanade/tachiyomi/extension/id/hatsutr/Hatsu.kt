package eu.kanade.tachiyomi.extension.id.hatsutr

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
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Hatsu (https://new.hatsu.to): Nuxt site: listing/search via /api/public/library/search (sortBy popular|updated, 21/page), detail chapters /manga/<slug>/chapter-N from __NUXT_DATA__, reader images cdn.hatsu.id. Ecchi/adult genres present -> MIXED.
 * versionId = 2 so the source ID differs from any Keiyoushi source of
 * the same name/lang. Own extension + site logo icon.
 */
class Hatsu : HttpSource() {
    init { HostLock.verify() }

    override val name = "Hatsu"
    override val baseUrl = "https://new.hatsu.to"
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

    // Listing/search use the site's own library API (the /library
    // page calls it client-side): 21 titles/page, total ~11841,
    // sortBy=popular|updated. The old homepage-SSR listing was a
    // single page (PAGED=false) so Terbaru mentok at the homepage
    // cards (user screenshot 29 Dec 2026, 6 titles). Verified live
    // 29 Dec 2026: popular/updated pages 1-3 all differ.
    override suspend fun getPopularManga(page: Int): MangasPage =
        libraryListing(page, "popular", "", "")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        libraryListing(page, "updated", "", "")

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        var includes = emptyList<String>()
        var excludes = emptyList<String>()
        var sort = "popular"
        var status = ""
        var type = ""
        filters.forEach { filter ->
            when (filter) {
                is GenreGroup -> {
                    includes = filter.state
                        .filter {
                            it.state == Filter.TriState.STATE_INCLUDE
                        }.map { it.name }
                    excludes = filter.state
                        .filter {
                            it.state == Filter.TriState.STATE_EXCLUDE
                        }.map { it.name }
                }
                is SortFilter -> sort = filter.value
                is StatusFilter -> status = filter.value
                is TypeFilter -> type = filter.value
                else -> Unit
            }
        }
        val firstSlug = GENRES.firstOrNull {
            it.first.equals(includes.firstOrNull(), true)
        }?.second.orEmpty()
        return libraryListing(
            page, sort, query.trim(), firstSlug, status, type,
            includes, excludes,
        )
    }

    private suspend fun libraryListing(
        page: Int,
        sortBy: String,
        query: String,
        genreSlug: String,
        status: String = "",
        type: String = "",
        includes: List<String> = emptyList(),
        excludes: List<String> = emptyList(),
    ): MangasPage {
        if (query.isNotBlank() && query.length < 3) {
            // Site search ignores queries under 3 chars and would
            // return the whole catalogue; say so instead.
            throw IOException("Pencarian minimal 3 huruf / search needs at least 3 characters")
        }
        val builder = "$baseUrl/api/public/library/search".toHttpUrl().newBuilder()
            .addQueryParameter("page", page.toString())
            .addQueryParameter("sortBy", sortBy)
            .addQueryParameter("sort", "desc")
        if (query.isNotBlank()) builder.addQueryParameter("query", query)
        if (genreSlug.isNotBlank()) {
            genreId(genreSlug)?.let { builder.addQueryParameter("genre", it) }
        }
        if (status.isNotBlank()) builder.addQueryParameter("status", status)
        if (type.isNotBlank()) builder.addQueryParameter("type", type)
        val json = fetchJson(builder.build().toString())
        val data = json.optJSONObject("data")
            ?: throw IOException("Respons API tidak dikenal / unexpected API response")
        val mangas = data.optJSONArray("mangas") ?: JSONArray()
        val items = mutableListOf<SManga>()
        for (i in 0 until mangas.length()) {
            val obj = mangas.optJSONObject(i) ?: continue
            val slug = obj.optText("slug").orEmpty().trim()
            val title = obj.optText("title").orEmpty().trim()
            if (slug.isBlank() || title.isBlank()) continue
            val genres = obj.optJSONObject("metadata")?.optJSONArray("genre")
            val genreNames = mutableListOf<String>()
            if (genres != null) {
                for (j in 0 until genres.length()) {
                    genres.optJSONObject(j)?.optText("name")?.trim()
                        ?.takeIf { it.isNotBlank() }?.let { genreNames += it }
                }
            }
            items += SManga.create().apply {
                url = "/manga/$slug"
                this.title = title
                thumbnail_url = obj.optText("featuredImage").orEmpty().trim()
                    .takeIf { it.startsWith("http") }
                description = obj.optText("description")?.trim()?.takeIf { it.isNotBlank() }
                genre = genreNames.joinToString().takeIf { it.isNotBlank() }
                initialized = false
            }
        }
        val total = data.optInt("total", items.size)
        // Multi-genre AND client (31 Dec 2026): server repeat =
        // OR, jadi genre pertama server-side, sisa include +
        // exclude dari metadata.genre item. Halaman bisa pendek.
        val filtered = if (includes.size > 1 || excludes.isNotEmpty()) {
            items.filter { item ->
                val names = item.genre.orEmpty().split(",")
                    .map { it.trim() }
                includes.all { inc ->
                    names.any { it.equals(inc, true) }
                } && excludes.none { exc ->
                    names.any { it.equals(exc, true) }
                }
            }
        } else {
            items
        }
        return MangasPage(filtered, page * PAGE_SIZE < total)
    }

    /** Genre filter needs the site genre id, resolved by slug. */
    private suspend fun genreId(slug: String): String? {
        val json = runCatching { fetchJson("$baseUrl/api/user/genres") }.getOrNull()
            ?: return null
        val all = json.optJSONObject("data")?.optJSONArray("allGenres") ?: return null
        for (i in 0 until all.length()) {
            val obj = all.optJSONObject(i) ?: continue
            if (obj.optText("slug")?.trim() == slug) {
                return obj.optText("id")?.trim()?.takeIf { it.isNotBlank() }
            }
        }
        return null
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
        // The detail DOM only renders the newest ~32 chapters (virtual
        // scroll) and Jsoup glues .cnum/.cdate/.views spans together
        // ("Chapter 9272 bulan lalu 👁 123", date parsed as 9272
        // months -> year 1964; user screenshot 29 Dec 2026). The
        // __NUXT_DATA__ payload carries every chapter with a clean
        // number + ISO createdAt, so read chapters from there first.
        parseNuxtChapters(doc, seriesSlug).takeIf { it.isNotEmpty() }?.let { return it }
        val chapters = doc.select("a[href]").mapNotNull { a ->
            val href = a.absUrl("href").ifBlank { a.attr("href").trim() }
            if (!CHAPTER_REGEX.containsMatchIn(href)) return@mapNotNull null
            // Detail pages also link other series' chapters (recommendations).
            if (seriesSlug.isNotBlank() && seriesSlug !in href) return@mapNotNull null
            val number = (NUMBER_REGEX.find(href)?.groupValues?.get(1)
                ?: NUMBER_REGEX.find(a.selectFirst(".cnum")?.text().orEmpty())?.groupValues?.get(1))
                ?.replace(Regex("""^(\d+)-(\d+)$"""), "$1.$2")?.toFloatOrNull() ?: -1f
            // Skip "Mulai dari Awal" / "Chapter Terbaru" shortcut anchors:
            // they duplicate chapter 1 / the latest chapter and would win
            // distinctBy with a nameless entry.
            val cnum = a.selectFirst(".cnum")?.text()?.trim().orEmpty()
            if (cnum.isBlank() && a.text().contains("chapter", true) &&
                NUMBER_REGEX.find(a.text()) == null
            ) {
                return@mapNotNull null
            }
            val name = if (number >= 0) {
                "Chapter ${formatNumber(number)}"
            } else {
                cnum.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            }
            // Proper chapter rows (.cnum/.cdate) must win distinctBy
            // over shortcut anchors to the same chapter URL.
            (cnum.isNotBlank()) to SChapter.create().apply {
                url = pathOf(href)
                this.name = name
                chapter_number = number
                date_upload = parseRelativeDate(
                    a.selectFirst(".cdate")?.text().orEmpty(),
                )
            }
        }.sortedByDescending { it.first }
            .map { it.second }
            .distinctBy { it.url }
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

    /**
     * Chapters from the Nuxt devalue payload (`#__NUXT_DATA__`): a flat
     * JSON array where dict values / list items are indices into the
     * same array. The manga object (slug == series slug) holds
     * chapters -> {chapters: [chapter indices], count, hasMore}; each
     * chapter object has number + createdAt. Verified live 29 Dec 2026
     * on Magic Emperor: 963 chapters, 954 down to 1, fractional
     * numbers included (781.5 -> /chapter-781.5).
     */
    private fun parseNuxtChapters(doc: Document, seriesSlug: String): List<SChapter> {
        if (seriesSlug.isBlank()) return emptyList()
        val payloadText = doc.selectFirst("script#__NUXT_DATA__")?.data()?.trim().orEmpty()
        if (payloadText.isBlank()) return emptyList()
        val payload = runCatching { JSONArray(payloadText) }.getOrNull() ?: return emptyList()
        fun resolve(value: Any?): Any? =
            if (value is Number) payload.opt(value.toInt()) else value
        fun field(obj: JSONObject, key: String): Any? = resolve(obj.opt(key))

        var chapterList: JSONArray? = null
        for (i in 0 until payload.length()) {
            val obj = payload.optJSONObject(i) ?: continue
            if (!obj.has("slug") || !obj.has("chapters")) continue
            if (field(obj, "slug")?.toString() != seriesSlug) continue
            val chaptersObj = field(obj, "chapters") as? JSONObject ?: continue
            chapterList = field(chaptersObj, "chapters") as? JSONArray
            if (chapterList != null) break
        }
        val list = chapterList ?: return emptyList()
        val chapters = mutableListOf<SChapter>()
        for (i in 0 until list.length()) {
            val obj = resolve(list.opt(i)) as? JSONObject ?: continue
            val number = (field(obj, "number") as? Number)?.toFloat() ?: continue
            if (number < 0) continue
            chapters += SChapter.create().apply {
                url = "/manga/$seriesSlug/chapter-${formatNumber(number)}"
                name = "Chapter ${formatNumber(number)}"
                chapter_number = number
                date_upload = parseIsoDate(field(obj, "createdAt")?.toString().orEmpty())
            }
        }
        return chapters.distinctBy { it.url }
            .sortedByDescending { it.chapter_number }
    }

    private fun parseIsoDate(text: String): Long {
        if (text.isBlank()) return 0L
        for (pattern in listOf("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'")) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.ROOT)
                    .apply { timeZone = TimeZone.getTimeZone("UTC") }
                    .parse(text)?.time
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return 0L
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
        const val PAGE_HOST = "cdn.hatsu.id"
        const val PAGE_SIZE = 21
        const val SINGLE_CHAPTER = false
        val CHAPTER_REGEX = Regex("""/manga/[^/]+/chapter-[^/]+/?$""")
        val NUMBER_REGEX = Regex("""(?:chapter[-/ ]?|ch\.?\s*)([\d]+(?:[.-][\d]+)?)""", RegexOption.IGNORE_CASE)
        val RELATIVE_REGEX = Regex(
            """(\d+)\s*(seconds?|minutes?|hours?|days?|weeks?|months?|years?|detik|menit|jam|hari|minggu|bulan|tahun)\b""",
        )
        val IMAGE_URL_REGEX = Regex("""https?://[^\s"'\\]+\.(?:jpg|jpeg|png|webp|avif)(?:\?[^\s"'\\]*)?""")
        private val SORT_NAMES = arrayOf("Populer", "Terbaru", "Rating", "A-Z")
        private val SORT_VALUES = arrayOf("popular", "updated", "rating", "title")
        private val STATUS_NAMES = arrayOf("Semua", "Ongoing", "Completed")
        private val STATUS_VALUES = arrayOf("", "ONGOING", "COMPLETED")
        private val TYPE_NAMES = arrayOf("Semua", "Manga", "Manhwa", "Manhua")
        private val TYPE_VALUES = arrayOf("", "MANGA", "MANHWA", "MANHUA")
        // Full genre list from /api/user/genres, live 29 Dec 2026.
        val GENRES: List<Pair<String, String>> = listOf("4-Koma" to "4-koma", "Academy" to "academy", "Action" to "action", "Adaptation" to "adaptation", "Adult" to "adult", "Adventure" to "adventure", "Animals" to "animals", "Anthology" to "anthology", "Antihero" to "antihero", "apocalypse" to "apocalypse", "Award Winning" to "award-winning", "Beasts" to "beasts", "Bodyswap" to "bodyswap", "Boys' Love" to "boys-love", "Bully" to "bully", "Cartoon" to "cartoon", "Comedy" to "comedy", "Comic" to "comic", "Cooking" to "cooking", "Crime" to "crime", "Crossdressing" to "crossdressing", "Dance" to "dance", "Dark Fantasy" to "dark-fantasy", "Delinquent" to "delinquent", "Delinquents" to "delinquents", "Dementia" to "dementia", "Demographic" to "demographic", "Demon" to "demon", "Demons" to "demons", "Doujinshi" to "doujinshi", "Drama" to "drama", "Dungeons" to "dungeons", "Ecchi" to "ecchi", "Entertainment" to "entertainment", "Erotica" to "erotica", "Fan-Colored" to "fan-colored", "Fantas" to "fantas", "Fantasy" to "fantasy", "Fetish" to "fetish", "Format" to "format", "Full Color" to "full-color", "Fusion Fantasy" to "fusion-fantasy", "Game" to "game", "Game Transmigration (Isekai" to "game-transmigration-isekai", "Games" to "games", "Gang" to "gang", "Gender Bender" to "gender-bender", "Genderswap" to "genderswap", "Ghosts" to "ghosts", "Girls" to "girls", "Girls' Love" to "girls-love", "gore" to "gore", "gorre" to "gorre", "Gyaru" to "gyaru", "Harem" to "harem", "Hentai" to "hentai", "Hero" to "hero", "Historical" to "historical", "Horror" to "horror", "Imageset" to "imageset", "Incest" to "incest", "Isekai" to "isekai", "Josei" to "josei", "Josei(W)" to "joseiw", "Kids" to "kids", "Leveling" to "leveling", "Life" to "life", "Loli" to "loli", "Lolicon" to "lolicon", "Long Strip" to "long-strip", "Mafia" to "mafia", "Magi" to "magi", "Magic" to "magic", "Magical Girls" to "magical-girls", "Manhwa" to "manhwa", "Martial Art" to "martial-art", "Martial Arts" to "martial-arts", "Mature" to "mature", "Mecha" to "mecha", "Medical" to "medical", "Military" to "military", "Mirror" to "mirror", "Modern" to "modern", "Monster Girls" to "monster-girls", "Monsters" to "monsters", "Murim" to "murim", "Music" to "music", "Mystery" to "mystery", "Necromancer" to "necromancer", "Ninja" to "ninja", "Non-human" to "non-human", "of" to "of", "Office Workers" to "office-workers", "Official Colored" to "official-colored", "One-Shot" to "one-shot", "Oneshot" to "oneshot", "Overpowered" to "overpowered", "Parody" to "parody", "Pets" to "pets", "Philosophical" to "philosophical", "Police" to "police", "Post-Apocalyptic" to "post-apocalyptic", "Project" to "project", "Psychological" to "psychological", "Regression" to "regression", "Reincarnation" to "reincarnation", "Revenge" to "revenge", "Reverse Harem" to "reverse-harem", "Reverse Isekai" to "reverse-isekai", "Romance" to "romance", "Royalty" to "royalty", "Sakisaka" to "sakisaka", "School" to "school", "School Life" to "school-life", "Sci-fi" to "sci-fi", "Seine" to "seine", "Seinen" to "seinen", "Seinen(M)" to "seinenm", "Seinin" to "seinin", "Sexual Violence" to "sexual-violence", "Shota" to "shota", "Shotacon" to "shotacon", "Shoujo" to "shoujo", "Shoujo Ai" to "shoujo-ai", "Shoujo(G)" to "shoujog", "Shoune" to "shoune", "Shounen" to "shounen", "Shounen Ai" to "shounen-ai", "Shounen(B)" to "shounenb", "Shounn" to "shounn", "Showbiz" to "showbiz", "Slice" to "slice", "Slice of Life" to "slice-of-life", "Smut" to "smut", "Space" to "space", "Sport" to "sport", "Sports" to "sports", "Suggestive" to "suggestive", "Super Power" to "super-power", "Superhero" to "superhero", "Supernatura" to "supernatura", "Supernatural" to "supernatural", "Supranatural" to "supranatural", "Survival" to "survival", "System" to "system", "Themes" to "themes", "Thriller" to "thriller", "Time Travel" to "time-travel", "Traditional Games" to "traditional-games", "Tragedy" to "tragedy", "Transmigration" to "transmigration", "Vampire" to "vampire", "Vampires" to "vampires", "Video Games" to "video-games", "Villainess" to "villainess", "Violence" to "violence", "Virtual Reality" to "virtual-reality", "Web Comic" to "web-comic", "Webtoon" to "webtoon", "Webtoons" to "webtoons", "Wuxia" to "wuxia", "Xianxia" to "xianxia", "Xuanhuan" to "xuanhuan", "Yaoi" to "yaoi", "Yuri" to "yuri", "Zombies" to "zombies", "\u5bc2\u3057\u304c\u308a\u5c4b\u306e\u3080\u307c\u3046\u3073\u30cb\u30e3\u30f3\u30b3" to "\u5bc2\u3057\u304b\u308a\u5c4b\u306e\u3080\u307b\u3046\u3072\u30cb\u30e3\u30f3\u30b3")
    }
}
