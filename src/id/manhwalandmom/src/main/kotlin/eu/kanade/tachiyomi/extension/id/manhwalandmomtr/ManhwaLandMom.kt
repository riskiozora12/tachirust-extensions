package eu.kanade.tachiyomi.extension.id.manhwalandmomtr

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
import java.util.Locale

/**
 * ManhwaLand.mom (link.manhwaland.land is the reading site itself, no
 * redirect): Indonesian NSFW WordPress source, custom "manhwaindo"
 * theme. Live-tested 27 Dec 2026:
 *  - Explore: GET /explore/?sort=views|modified|title|date&page via
 *    /explore/page/N/, genre[]=<slug> checkboxes from the filter form,
 *    cards a.bm-card.series[href=/series/<slug>/] + .bm-cover img +
 *    .bm-card__title (12 per page, 589 pages)
 *  - Search: GET /?s=<query> (same cards)
 *  - Detail: h1.bm-series__title, og:image cover, .bm-synopsis__body,
 *    .bm-meta dt/dd (Penulis), a[href*=/genres/], chapters
 *    a.bm-chitem[href=/<slug>-chapter-<n>/] with relative dates
 *  - Reader: chapter post images on imgx-land.gmbr.pro (9 proven)
 * Icon: text logo (site logo is plain text, favicon is the WordPress
 * default). versionId = 2.
 */
class ManhwaLandMom : HttpSource() {
    init { HostLock.verify() }

    override val name = "ManhwaLand.mom"
    override val baseUrl = "https://link.manhwaland.land"
    override val lang = "id"
    override val supportsLatest = true
    override val versionId = 2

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
    private class GenreFilter(name: String) : Filter.TriState(name)
    private class GenreGroup(genres: List<String>) :
        Filter.Group<GenreFilter>("Genre", genres.map { GenreFilter(it) })

    override fun getFilterList(): FilterList = FilterList(SortFilter(), StatusFilter(), TypeFilter(), GenreGroup(GENRES))

    override suspend fun getPopularManga(page: Int): MangasPage = explore(page, "views")
    override suspend fun getLatestUpdates(page: Int): MangasPage = explore(page, "modified")

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val included = mutableListOf<String>()
        val excluded = mutableSetOf<String>()
        var sort = "modified"; var status = ""; var type = ""
        filters.forEach { filter ->
            when (filter) {
                is SortFilter -> if (filter.value.isNotBlank()) sort = filter.value
                is StatusFilter -> status = filter.value
                is TypeFilter -> type = filter.value
            else -> Unit
            }
            if (filter is GenreGroup) {
                filter.state.forEach { genre ->
                    when (genre.state) {
                        Filter.TriState.STATE_INCLUDE -> included += genre.name
                        Filter.TriState.STATE_EXCLUDE -> excluded += genre.name.lowercase(Locale.ROOT)
                    }
                }
            }
        }
        if (query.isNotBlank() && included.isEmpty() && status.isBlank() && type.isBlank()) {
            val builder = "$baseUrl/".toHttpUrl().newBuilder().addQueryParameter("s", query)
            if (page > 1) builder.addQueryParameter("paged", page.toString())
            return parseCards(fetchDocument(builder.build().toString()), page, excluded, query)
        }
        // EXT17-01: genre + query combine (genre server-side, title client-side)
        return explore(page, sort, included, excluded, query, status, type)
    }

    private suspend fun explore(
        page: Int,
        sort: String,
        genres: List<String> = emptyList(),
        excluded: Set<String> = emptySet(),
        query: String = "",
        status: String = "",
        type: String = "",
    ): MangasPage {
        val path = if (page > 1) "$baseUrl/explore/page/$page/" else "$baseUrl/explore/"
        val builder = path.toHttpUrl().newBuilder().addQueryParameter("sort", sort)
        genres.forEach { builder.addQueryParameter("genre[]", slug(it)) }
        if (status.isNotBlank()) builder.addQueryParameter("status", status)
        if (type.isNotBlank()) builder.addQueryParameter("type", type)
        return parseCards(fetchDocument(builder.build().toString()), page, excluded, query)
    }

    private fun parseCards(doc: Document, page: Int, excluded: Set<String>, query: String = ""): MangasPage {
        val rawCount = doc.select("a.bm-card.series[href*=/series/]").size
        val mangas = doc.select("a.bm-card.series[href*=/series/]").mapNotNull { card ->
            val href = card.absUrl("href").ifBlank { card.attr("href") }
            val title = card.selectFirst(".bm-card__title")?.text()?.trim()
                ?: card.selectFirst("img")?.attr("alt")?.trim()
                ?: return@mapNotNull null
            if (title.isBlank()) return@mapNotNull null
            val genres = card.select(".bm-badge").map { it.text().trim() }
            if (genres.any { it.lowercase(Locale.ROOT) in excluded }) return@mapNotNull null
            if (query.isNotBlank() && !title.contains(query.trim(), true)) return@mapNotNull null
            SManga.create().also { created ->
                created.url = pathOf(href)
                created.title = title
                created.thumbnail_url = card.selectFirst("img")?.let { imgUrl(it.absUrl("src").ifBlank { it.attr("src") }) }
                created.genre = genres.filter { it.isNotBlank() }.joinToString().ifBlank { null }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && query.isBlank() && excluded.isEmpty()) {
            throw IOException("Tidak ada komik ditemukan / no manga parsed (a.bm-card) — $baseUrl/explore/")
        }
        // EXT17-06: hasNext from raw page, not client-filtered count
        val hasNext = doc.selectFirst("a[href*=/explore/page/${page + 1}/], .pagination a.next") != null ||
            rawCount >= 12
        return MangasPage(mangas, hasNext)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val url = baseUrl + manga.url
        val doc = fetchDocument(url)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = doc.selectFirst("h1.bm-series__title, h1")?.text()?.trim()
                    ?.ifBlank { null } ?: manga.title
                created.thumbnail_url = doc.selectFirst("meta[property=og:image]")?.attr("content")
                    ?.let { imgUrl(it) } ?: manga.thumbnail_url
                created.author = doc.select(".bm-meta dt").firstOrNull {
                    it.text().contains("Penulis", true) || it.text().contains("Author", true)
                }?.nextElementSibling()?.text()?.trim()?.ifBlank { null }
                created.description = doc.selectFirst(".bm-synopsis__body")?.text()?.trim()?.ifBlank { null }
                created.genre = doc.select("a[href*=/genres/]").map { it.text().trim() }
                    .filter { it.isNotBlank() }.distinct().joinToString().ifBlank { null }
                created.status = SManga.UNKNOWN
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            doc.select("a.bm-chitem[href]").mapNotNull { link ->
                val href = link.absUrl("href").ifBlank { link.attr("href") }
                val name = link.selectFirst(".bm-chitem__name")?.text()?.trim()
                    ?: link.text().trim().lines().firstOrNull()?.trim()
                    ?: return@mapNotNull null
                if (name.isBlank()) return@mapNotNull null
                SChapter.create().also { created ->
                    created.url = pathOf(href)
                    created.name = name
                    created.chapter_number = CHAPTER_REGEX.find(name)?.groupValues?.get(1)?.toFloatOrNull() ?: -1f
                    created.date_upload = parseRelativeDate(link.selectFirst(".bm-chitem__time")?.text())
                }
            }.distinctBy { it.url }.sortedByDescending { it.chapter_number }
        } else {
            chapters
        }
        if (fetchChapters && chapterList.isEmpty()) {
            throw IOException("Tidak ada chapter ditemukan / no chapters parsed (a.bm-chitem) — $url")
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter)
        val doc = fetchDocument(url)
        // Reader container is div.reader-area (proven 27 Dec 2026 night,
        // user screenshot "no page images" on Ibu Mertuaku chapter 1:
        // 25 page imgs imgx-land.gmbr.pro/.../chapter-1/N.jpeg inside
        // .reader-area > p, while .entry-content/.bm-reader/article/
        // .post-content matched 0). Fallback: any manga-images page img
        // on the page, excluding the series thumbnail and ad banners.
        fun pageImages(selector: String): List<String> = doc.select(selector)
            .mapNotNull { img ->
                listOf("src", "data-src", "data-lazy-src")
                    .firstNotNullOfOrNull { attr -> img.absUrl(attr).ifBlank { img.attr(attr) }.ifBlank { null } }
                    ?.let { imgUrl(it) }
            }
            .filter { it.contains("gmbr.pro") || it.contains("/uploads/") }
            .filterNot { it.contains("thumbnail") }
            .distinct()
        val images = pageImages(
            ".reader-area img, .entry-content img, .bm-reader img, article img, .post-content img",
        ).ifEmpty {
            pageImages("img[src*=/manga-images/], img[data-src*=/manga-images/]")
        }
        if (images.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — $url")
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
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

    private fun pathOf(href: String): String =
        href.removePrefix(baseUrl).ifBlank { "/" }.let { if (it.startsWith("/")) it else "/$it" }

    private fun imgUrl(url: String): String? = when {
        url.isBlank() || url.startsWith("data:") -> null
        url.startsWith("//") -> "https:$url"
        url.startsWith("http://") -> "https://" + url.removePrefix("http://")
        url.startsWith("/") -> baseUrl + url
        else -> url
    }

    private fun slug(name: String): String =
        name.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-')

    private fun parseRelativeDate(text: String?): Long {
        if (text.isNullOrBlank()) return 0L
        val amount = Regex("(\\d+)").find(text)?.groupValues?.get(1)?.toLongOrNull() ?: return 0L
        val day = 86_400_000L
        val ago = when {
            text.contains("menit", true) || text.contains("minute", true) -> amount * 60_000L
            text.contains("jam", true) || text.contains("hour", true) -> amount * 3_600_000L
            text.contains("hari", true) || text.contains("day", true) -> amount * day
            text.contains("minggu", true) || text.contains("week", true) -> amount * 7 * day
            text.contains("bulan", true) || text.contains("month", true) -> amount * 30 * day
            text.contains("tahun", true) || text.contains("year", true) -> amount * 365 * day
            else -> return 0L
        }
        return System.currentTimeMillis() - ago
    }

    companion object {
        private val CHAPTER_REGEX = Regex("(\\d+(?:\\.\\d+)?)")
        private val SORT_NAMES = arrayOf("Terbaru", "Populer", "A-Z", "Seri Baru")
        private val SORT_VALUES = arrayOf("modified", "views", "title", "date")
        private val STATUS_NAMES = arrayOf("Semua", "Ongoing", "Completed", "Hiatus")
        private val STATUS_VALUES = arrayOf("", "Ongoing", "Completed", "Hiatus")
        private val TYPE_NAMES = arrayOf("Semua", "Manga", "Manhwa", "Manhua", "Comic", "Novel")
        private val TYPE_VALUES = arrayOf("", "Manga", "Manhwa", "Manhua", "Comic", "Novel")
        // Full genre list from /explore/ form, live 29 Dec 2026.
        private val GENRES = listOf("3D", "Action", "Adaptation", "Adik Kakak", "Adult", "Adventure", "Affair", "Age Gap", "Age Progression", "Age Regression", "Aggressive Wife", "Ahegao", "Aliens", "All The Way Through", "Amputee", "Anal", "Animals", "Anorexia", "Anthology", "Apron", "Artist CG", "Aunt", "B.B.W.", "Bald", "Bdsm", "Beasts", "Beauty Mark", "Bestiality", "Big Areolae", "Big Ass", "Big Breast", "Big Breasts", "Big Cock", "Big Dick", "Big Penis", "Bigbreast", "Bike Shorts", "Bikini", "Birth", "Bisexual", "Blackmail", "Blindfold", "Bloody", "Bloomers", "Blowjob", "Blowjob Face", "Body Swap", "Bodysuit", "Bondage", "boys", "Brutal Sex", "Bukkake", "Business Suit", "Busty", "Cheating", "Cheating/Infidelity", "Chef MC", "Childhood Friends", "Cohabitation", "Collar", "College life", "Color", "Comedy", "Condom", "Contest winning", "Cooking", "Corruption", "Cousin", "Creampie", "Crime", "Crossdressing", "Cunnilingus", "Curse", "Daily Sex", "Dark Skin", "Daughter", "Deepthroat", "Defloration", "Delinquents", "Demon", "Demon Girl", "Demons", "Dick Growth", "DILF", "Domination", "Double Penetration", "Doujin", "Doujinshi", "Drama", "Drugs", "Drunk", "Dungeons", "Ecchi", "Education", "Elf", "Emotional Sex", "Emotionless Sex", "Emperor&#039;s Daughter", "Erotis Berat", "Exhibitionism", "Eyepatch", "Fakku", "Fantasi", "Fantasy", "Females Only", "Femdom", "Fetish", "Fetishes", "Fffm foursome", "Ffm threesome", "Filming", "Fingering", "Foot", "Footjob", "Friend&#039;s Mom", "Full Color", "Furry", "Futanari", "Gangbang", "Garter Belt", "Gender Bender", "Genderswap", "Ghost", "Ghosts", "Glasses", "Gore", "Group", "Group Humiliation", "Guro", "Gyaru", "Hairy", "Handjob", "Hardsex", "Harem", "hegao", "Hentai", "Hidden Desire", "Hijab", "Hipnotis", "Historical", "Horns", "Horror", "Housewife", "Huge boobs", "Huge Breast", "Huge Breasts", "Huge Penis", "Humiliation", "Hypnosis", "Ibu dan Anak", "Impregnant", "Impregnation", "Incest", "Inflation", "Insect", "Inseki", "Inverted Nipples", "Invisible", "Isekai", "Island Setting", "Josei", "Josei(W)", "Kemomi", "Kemomimi", "Kimono", "Kissing", "Komedi", "Komik Indo", "Kuudere", "Lactation", "Leotard", "Licking", "Lingerie", "Loli", "Lolicon", "Lolipai", "Madloki", "Magic", "Maid", "Males Only", "Manga", "Manhwa", "Manhwa Original", "Mantap", "Married Woman", "Martial Arts", "Massage", "Masturbation", "Mating Press", "Mature", "Medical", "Miko", "Milf", "Military", "Mind Break", "Mind Control", "Mindbreak", "Minigirl", "Miniguy", "Mirror", "Missy", "Mmf Threesome", "Mom", "Mom And Son", "Money", "Monster", "Monster Girl", "Monster Girls", "Monsters", "Month", "Mother", "Mother And Daughter", "Mother-in-law", "Motion", "Multi-work Series", "Multiple Girls", "Muscle", "Music", "Musscle", "Mystery", "Nakadashi", "Nakadashi Stocking", "Naruto", "Necrophilia", "Netorare", "Niece", "Nipple Fuck", "Non-human", "Ntr", "Nurse", "Obsessive Male Lead", "Office", "Office Workers", "Office/Luxury Cafe Setting", "Oil Play", "Ojousama", "Old Man", "Omegaverse", "Original", "Osananajimi", "oujinshi", "Oyakodon", "Paizuri", "Pantyhose", "Parody", "Pesta Seks", "Police", "Ponytail", "Possession", "Pregnant", "Prostitusi", "Prostitution", "Psychological", "Rape", "Regression", "Reincarnation", "Revenge", "Reverse Harem", "Rimjob", "Robot", "rofan", "Romance", "Romance Mesum", "Romantic", "Royal Family", "Royalty", "Runaway", "Scat", "School", "School Girl", "School girl uniform", "School gym uniform", "School Life", "School Uniform", "Schoolgirl", "Sci-Fi", "Seduction", "Seinen", "Seinen(M)", "Seks Keluarga", "Sex Parody", "Sex Toys", "Shemale", "Short Hair", "Shota", "Shotacon", "Shoujo ai", "Shoujo(G)", "Shounen", "Shounen ai", "Shounen(B)", "Showbiz", "Sister", "Slave", "Sleeping", "Slice of Life", "Slime", "Small Breast", "Smut", "Snuff", "Sole Femae", "Sole Female", "Sole Male", "Sole Male Multiple Females", "Spanking", "Sports", "Stepmom", "Stepmother", "Stocking", "Stockings", "Story Arc", "Sumata", "Super Power", "Supernatural", "Survival", "Sweating", "Swimsuit", "Tankoubon", "Tanlines", "Teacher", "Tentacles", "Threesome", "Thriller", "Tomboy", "Tomgirl", "Toon", "Torture", "Tower Climbing", "Tragedy", "Transmigration", "Twins", "Twintails", "Ugly Bastard", "Uncensored", "Uncesored", "Uniform", "Unusual Pupils", "Vanilla", "Video Games", "Violence", "Virgin", "Virginity", "Webtoon", "Widow", "Wife", "X-Ray", "Yakuzas", "Yandere", "Yaoi", "Yaoi(BL)", "Yuri", "Yuri(GL)", "Zombies")
    }
}
