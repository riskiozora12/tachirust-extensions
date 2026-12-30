package eu.kanade.tachiyomi.multisrc.apcomics

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.FormBody
import okhttp3.Headers
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLEncoder

/**
 * AP Comics (https://apcomics.org) dedicated Madara parser,
 * 29 Dec 2026. Upstream Keiyoushi Apcomics is a Madara source.
 *
 * User screenshot 29 Dec 2026: "Sinful Lust" showed 14 chapters that
 * were CHAPTER-1 of many different artists. Cause proven live
 * (impit_tls): the Madara detail page renders no chapter list, only
 * an empty #manga-chapters-holder loaded by AJAX, while the sidebar
 * "latest releases" widget links other series' chapters. The generic
 * engine scanned those widget anchors and returned them as this
 * series' chapters (15 foreign chapter links, 0 own on the detail
 * page). The real list is POST <manga>/ajax/chapters/ (14 own
 * chapters for Sinful Lust, verified live). This parser therefore
 * takes chapters ONLY from that AJAX list and additionally keeps
 * only URLs under the series' own slug, so a widget can never leak
 * in again.
 *
 * Listing: /manga/?m_orderby=views|latest, /manga/page/N/,
 * .page-item-detail cards. Search: /?s=<q>&post_type=wp-manga.
 * Detail: .post-title h1, .summary_image img, .description-summary,
 * .author-content/.artist-content/.genres-content ("Updating" is the
 * site's empty value and is dropped). Reader: .reading-content img
 * (data-src, verified live: 188 pages on Sinful Lust chapter 7).
 * No desktop UA override, so WebView Cloudflare clearance stays valid.
 * versionId = 2, host-locked, own icon.
 */
abstract class ApComicsSource : HttpSource() {
    init { HostLock.verify() }

    override val name = "AP Comics"
    override val lang = "en"
    override val baseUrl = "https://apcomics.org"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    override suspend fun getPopularManga(page: Int): MangasPage =
        listing(page, "views")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listing(page, "latest")

    // Filter lengkap web (31 Dec 2026): advanced search Madara
    // genre[] checkbox multi (milf+mother AND=214, OR=471 terbukti),
    // status[], adult, author/artist/release, sort arsip.
    private class GenreCheck(name: String, val slug: String) :
        Filter.CheckBox(name)

    private class GenreGroup : Filter.Group<GenreCheck>(
        "Genre",
        listOf(
            "3d" to "3d", "Adult" to "adult", "Ahegao" to "ahegao",
            "Anal" to "anal", "Anime" to "anime", "apron" to "apron",
            "Aunt" to "aunt", "bald" to "bald", "BatGirl" to "batgirl",
            "BBC" to "bbc", "bbm" to "bbm", "bbw" to "bbw",
            "bdsm" to "bdsm", "beauty" to "beauty", "bestiality" to "bestiality",
            "big areolae" to "big-areolae", "Big Ass" to "big-ass", "Big Breasts" to "big-breasts",
            "Big Nipples" to "big-nipples", "Big Penis" to "big-penis", "Big Tits" to "big-tits",
            "Bikini" to "bikini", "blackmail" to "blackmail", "blowjob" to "blowjob",
            "body swap" to "body-swap", "Bondage" to "bondage", "Breast Feeding" to "breast-feeding",
            "brother" to "brother", "Bunny Girl" to "bunny-girl", "business suit" to "business-suit",
            "Cartoon" to "cartoon", "CAT GIRL" to "cat-girl", "catgirl" to "catgirl",
            "cervix penetration" to "cervix-penetration", "Cheating" to "cheating", "Clone" to "clone",
            "Coach" to "coach", "collar" to "collar", "Comedy" to "comedy",
            "condom" to "condom", "corruption" to "corruption", "cosplaying" to "cosplaying",
            "cousin" to "cousin", "CowGirl" to "cowgirl", "Cunnilingus" to "cunnilingus",
            "dark nipples" to "dark-nipples", "Dark skin" to "dark-skin", "Daughter" to "daughter",
            "Demon Girl" to "demon-girl", "DILF" to "dilf", "Domination Loss" to "domination-loss",
            "Doujinshi" to "doujinshi", "Dragon" to "dragon", "Drama" to "drama",
            "Ecchi" to "ecchi", "Elf" to "elf", "emotionless sex" to "emotionless-sex",
            "Family" to "family", "Fantasy" to "fantasy", "Females Only" to "females-only",
            "ffm threesome" to "ffm-threesome", "Filming" to "filming", "Fingering" to "fingering",
            "Footjob" to "footjob", "Fox Girl" to "fox-girl", "Full censorship" to "full-censorship",
            "Full color" to "full-color", "Furry" to "furry", "futanari" to "futanari",
            "Gangbang" to "gangbang", "gender change" to "gender-change", "Ghost" to "ghost",
            "Glasses" to "glasses", "Goblin" to "goblin", "Group" to "group",
            "Gyaru" to "gyaru", "Gyatu" to "gyatu", "Hairy" to "hairy",
            "Hairy Armpits" to "hairy-armpits", "Halo" to "halo", "HandJob" to "handjob",
            "Harem" to "harem", "Hentai" to "hentai", "Horns" to "horns",
            "Horse" to "horse", "Horse Girl" to "horse-girl", "hot paints" to "hot-paints",
            "Huge breast" to "huge-breast", "Huge Penis" to "huge-penis", "Impregnation" to "impregnation",
            "Incest" to "incest", "Inflation" to "inflation", "Interracial" to "interracial",
            "interrfacial" to "interrfacial", "Inverted Nipples" to "inverted-nipples", "Kemonomini" to "kemonomini",
            "Kissing" to "kissing", "Lactation" to "lactation", "Leg Lock" to "leg-lock",
            "lingerie" to "lingerie", "Live action" to "live-action", "Lizard Girl" to "lizard-girl",
            "Maid" to "maid", "Manga" to "manga", "Manhua" to "manhua",
            "Manhwa" to "manhwa", "Martial Arts" to "martial-arts", "Masturbation" to "masturbation",
            "Mature" to "mature", "Midget" to "midget", "MILF" to "milf",
            "Milking" to "milking", "mind break" to "mind-break", "Mind control" to "mind-control",
            "mmf threesome" to "mmf-threesome", "Monster" to "monster", "Monster Girl" to "monster-girl",
            "Mosaic Censorship" to "mosaic-censorship", "Mother" to "mother", "Muscle" to "muscle",
            "Mystery" to "mystery", "Nakadashi" to "nakadashi", "NETORARE" to "netorare",
            "Netorase" to "netorase", "Niece" to "niece", "nipple stimulation" to "nipple-stimulation",
            "Novel" to "novel", "Nun" to "nun", "Nurse" to "nurse",
            "One shot" to "one-shot", "oni" to "oni", "Orc" to "orc",
            "Paizuri" to "paizuri", "Pig" to "pig", "pokemon" to "pokemon",
            "Ponytail" to "ponytail", "pregnant" to "pregnant", "Prostitution" to "prostitution",
            "Rape" to "rape", "Robot" to "robot", "Romance" to "romance",
            "schoolboy uniform" to "schoolboy-uniform", "schoolgirl uniform" to "schoolgirl-uniform", "Seinen" to "seinen",
            "sex toys" to "sex-toys", "SHEEP GIRL" to "sheep-girl", "Shemale" to "shemale",
            "Shoujo" to "shoujo", "Sister" to "sister", "Smell" to "smell",
            "Smut" to "smut", "Sole Female" to "sole-female", "Sole male" to "sole-male",
            "Squirting" to "squirting", "Stockings" to "stockings", "Story arc" to "story-arc",
            "Supernatural" to "supernatural", "Sweating" to "sweating", "swimsuit" to "swimsuit",
            "Tail" to "tail", "tail plug" to "tail-plug", "Tall girl" to "tall-girl",
            "Tall man" to "tall-man", "Teacher" to "teacher", "tracksuit" to "tracksuit",
            "Tutor" to "tutor", "twins" to "twins", "twintails" to "twintails",
            "unusual pupils" to "unusual-pupils", "urination" to "urination", "Vanilla" to "vanilla",
            "Virginity" to "virginity", "Vtuber" to "vtuber", "Webtoon" to "webtoon",
            "Western" to "western", "Widow" to "widow", "Wings" to "wings",
            "Wolf girl" to "wolf-girl", "X-ray" to "x-ray", "Yandere" to "yandere",
            "Yaoi" to "yaoi", "yuri" to "yuri",
        ).map { GenreCheck(it.first, it.second) },
    )

    private class GenreOpFilter : Filter.Select<String>(
        "Genre Match",
        arrayOf("All selected (AND)", "Any selected (OR)"),
    ) {
        val value: String get() = arrayOf("1", "")[state]
    }

    private class StatusCheck(name: String, val value: String) :
        Filter.CheckBox(name)

    private class StatusGroup : Filter.Group<StatusCheck>(
        "Status",
        listOf(
            "Ongoing" to "on-going", "Completed" to "end",
            "Canceled" to "canceled", "On Hold" to "on-hold",
            "Upcoming" to "upcoming",
        ).map { StatusCheck(it.first, it.second) },
    )

    private class SortFilter : Filter.Select<String>(
        "Sort",
        arrayOf("Popular", "Latest", "A-Z", "Trending", "Rating", "New"),
    ) {
        val value: String get() = arrayOf(
            "views", "latest", "alphabet", "trending", "rating",
            "new-manga",
        )[state]
    }

    private class AdultFilter : Filter.Select<String>(
        "Adult",
        arrayOf("All", "None", "Only"),
    ) {
        val value: String? get() = arrayOf(null, "0", "1")[state]
    }

    private class AuthorFilter : Filter.Text("Author")
    private class ArtistFilter : Filter.Text("Artist")
    private class YearFilter : Filter.Text("Release Year")

    override fun getFilterList(): FilterList = FilterList(
        GenreGroup(), GenreOpFilter(), StatusGroup(), SortFilter(),
        AdultFilter(), AuthorFilter(), ArtistFilter(), YearFilter(),
    )

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val genres = filters.filterIsInstance<GenreGroup>()
            .firstOrNull()?.state?.filter { it.state }
            ?.map { it.slug }.orEmpty()
        val statuses = filters.filterIsInstance<StatusGroup>()
            .firstOrNull()?.state?.filter { it.state }
            ?.map { it.value }.orEmpty()
        val op = filters.filterIsInstance<GenreOpFilter>()
            .firstOrNull()?.value ?: "1"
        val sort = filters.filterIsInstance<SortFilter>()
            .firstOrNull()?.value ?: "views"
        val adult = filters.filterIsInstance<AdultFilter>()
            .firstOrNull()?.value
        val author = filters.filterIsInstance<AuthorFilter>()
            .firstOrNull()?.state?.trim().orEmpty()
        val artist = filters.filterIsInstance<ArtistFilter>()
            .firstOrNull()?.state?.trim().orEmpty()
        val year = filters.filterIsInstance<YearFilter>()
            .firstOrNull()?.state?.trim().orEmpty()
        val advanced = query.isNotBlank() || genres.size > 1 ||
            statuses.isNotEmpty() || adult != null ||
            author.isNotEmpty() || artist.isNotEmpty() ||
            year.isNotEmpty()
        if (!advanced) {
            val path = if (genres.size == 1) {
                if (page > 1) "/manga-genre/${genres[0]}/page/$page/"
                else "/manga-genre/${genres[0]}/"
            } else if (page > 1) "/manga/page/$page/" else "/manga/"
            val doc = fetchDocument("$baseUrl$path?m_orderby=$sort")
            return parseListing(doc, page)
        }
        val params = mutableListOf(
            "s" to query.trim(), "post_type" to "wp-manga",
        )
        genres.forEach { params += "genre[]" to it }
        if (genres.size > 1) params += "op" to op
        statuses.forEach { params += "status[]" to it }
        adult?.let { params += "adult" to it }
        if (author.isNotEmpty()) params += "author" to author
        if (artist.isNotEmpty()) params += "artist" to artist
        if (year.isNotEmpty()) params += "release" to year
        val qs = params.joinToString("&") {
            URLEncoder.encode(it.first, "UTF-8") + "=" +
                URLEncoder.encode(it.second, "UTF-8")
        }
        val path = if (page > 1) "/page/$page/" else "/"
        val doc = fetchDocument("$baseUrl$path?$qs")
        return parseListing(doc, page, emptyIsError = false)
    }

    private suspend fun listing(page: Int, orderBy: String): MangasPage {
        val path = if (page > 1) "/manga/page/$page/" else "/manga/"
        val doc = fetchDocument("$baseUrl$path?m_orderby=$orderBy")
        return parseListing(doc, page)
    }

    private fun parseListing(
        doc: Document,
        page: Int,
        emptyIsError: Boolean = true,
    ): MangasPage {
        val mangas = doc.select(".page-item-detail, .c-tabs-item").mapNotNull { card ->
            val link = card.selectFirst(".post-title a[href], .item-thumb a[href]")
                ?: return@mapNotNull null
            val href = link.absUrl("href").ifBlank { link.attr("href") }
            val title = link.attr("title").trim()
                .ifBlank { card.selectFirst(".post-title a")?.text()?.trim() }
                ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            if (!href.contains("/manga/")) return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = pathOf(href)
                manga.thumbnail_url = card.selectFirst(".item-thumb img")
                    ?.let { img ->
                        img.attr("data-src").trim()
                            .ifBlank { img.attr("src").trim() }
                            .takeIf { it.startsWith("http") }
                    }
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1 && emptyIsError) {
            throw IOException("Tidak ada judul / no titles — $name")
        }
        val hasNext = doc.selectFirst(
            "link[rel=next], .nav-links a.next, a.next.page-numbers",
        ) != null
        return MangasPage(mangas, hasNext)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val mangaUrl = getMangaUrl(manga)
        val details = if (fetchDetails) {
            val doc = fetchDocument(mangaUrl)
            SManga.create().also { created ->
                created.url = manga.url
                created.title = doc.selectFirst(".post-title h1")?.text()?.trim()
                    ?.takeIf { it.isNotBlank() } ?: manga.title
                created.thumbnail_url = doc.selectFirst(".summary_image img")
                    ?.let { img ->
                        img.attr("data-src").trim()
                            .ifBlank { img.attr("src").trim() }
                            .takeIf { it.startsWith("http") }
                    } ?: manga.thumbnail_url
                created.author = cleanField(doc.selectFirst(".author-content")?.text())
                created.artist = cleanField(doc.selectFirst(".artist-content")?.text())
                created.genre = cleanField(doc.selectFirst(".genres-content")?.text())
                created.description = doc
                    .selectFirst(".description-summary .summary__content")
                    ?.text()?.trim()?.takeIf { it.isNotBlank() }
                created.status = SManga.UNKNOWN
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            fetchChapters(mangaUrl)
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    /** Site's empty metadata value is the literal word "Updating". */
    private fun cleanField(text: String?): String? =
        text?.trim()?.takeIf { it.isNotBlank() && !it.equals("Updating", true) }

    /**
     * Chapters ONLY from POST <manga>/ajax/chapters/, filtered to the
     * series' own slug. Never scan the detail page: its sidebar widget
     * links other series (the 29 Dec 2026 Sinful Lust bug).
     */
    private suspend fun fetchChapters(mangaUrl: String): List<SChapter> {
        val slug = mangaUrl.trimEnd('/').substringAfterLast('/')
        val url = mangaUrl.trimEnd('/') + "/ajax/chapters/"
        val html = fetchHtml(url, FormBody.Builder().build(), referer = mangaUrl)
        val doc = Jsoup.parse(html, baseUrl)
        return doc.select("li.wp-manga-chapter a[href]").mapNotNull { anchor ->
            val href = anchor.absUrl("href").ifBlank { anchor.attr("href") }
            if (!href.contains("/manga/$slug/")) return@mapNotNull null
            val name = anchor.text().replace(WHITESPACE, " ").trim()
            if (name.isBlank()) return@mapNotNull null
            SChapter.create().also { chapter ->
                chapter.url = pathOf(href)
                chapter.name = name
                chapter.chapter_number = CHAPTER_NUMBER.find(name)
                    ?.groupValues?.get(1)?.toFloatOrNull() ?: -1f
                chapter.date_upload = 0L
            }
        }.distinctBy { it.url }
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter)
        val doc = fetchDocument(url)
        val images = doc.select(".reading-content img").mapNotNull { img ->
            img.attr("data-src").trim()
                .ifBlank { img.attr("src").trim() }
                .takeIf { it.startsWith("http") }
        }.distinct()
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — " +
                    "buka chapter di WebView / open the chapter in WebView: $url",
            )
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun pathOf(href: String): String =
        href.removePrefix(baseUrl).substringBefore('#')
            .let { if (it.startsWith("/")) it else "/$it" }

    private suspend fun fetchDocument(url: String): Document =
        Jsoup.parse(fetchHtml(url, null, referer = "$baseUrl/"), baseUrl)

    private suspend fun fetchHtml(
        url: String,
        body: FormBody?,
        referer: String,
    ): String {
        val requestHeaders = headers.newBuilder()
            .set("Referer", referer)
            .apply {
                if (body != null) set("X-Requested-With", "XMLHttpRequest")
            }
            .build()
        val request = if (body != null) {
            POST(url, requestHeaders, body)
        } else {
            GET(url, requestHeaders)
        }
        val html = client.newCall(request).awaitSuccessRetry()
            .use { it.body.string() }
        if (html.contains("Just a moment") &&
            html.contains("challenge-platform")
        ) {
            throw IOException(
                "Cloudflare meminta verifikasi / verification required — " +
                    "buka dalam WebView / open in WebView: $url",
            )
        }
        return html
    }

    companion object {
        private val WHITESPACE = Regex("\\s+")
        private val CHAPTER_NUMBER = Regex("(?i)chapter\\s*-?\\s*(\\d+(?:\\.\\d+)?)")
    }
}
