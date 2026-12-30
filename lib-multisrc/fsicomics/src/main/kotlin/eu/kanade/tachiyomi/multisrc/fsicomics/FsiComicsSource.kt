package eu.kanade.tachiyomi.multisrc.fsicomics

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry
import eu.kanade.tachiyomi.multisrc.hostlock.optText
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Headers
import org.json.JSONArray
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * FSI Comics dedicated parser, 29 Dec 2026.
 *
 * User screenshot: Latest empty, the generic engine probed
 * WordPress archive routes (/series/?page=1 -> 404).
 * fsicomics.com and its es/pt/fr/it/de subdomains are
 * WordPress with the Foxiz theme; one post is one
 * chapter/gallery. Verified live 29 Dec 2026 (impit_tls timed
 * out from the VM egress, phone proxy HTTP 200):
 *  - Latest/search: WP REST GET /wp-json/wp/v2/posts
 *    ?per_page=22&page=N&_embed=wp:featuredmedia (cover from
 *    _embedded.wp:featuredmedia[0].source_url, pagination from
 *    the X-WP-TotalPages header; search adds &search=<q>,
 *    "natural instinct" = 20 posts). REST has no views
 *    orderby (400 rest_invalid_param), so Popular reuses
 *    Latest instead of inventing an order.
 *  - Detail: h1 title, og:image cover, meta description,
 *    genres from a[rel=tag] plus .p-categories a, and the
 *    series chapter rail .fsi-cc-ch-opt-txt with #N numbers
 *    when the post belongs to a series (Parinam Chapter 2
 *    listed chapters 1-2); otherwise one gallery chapter.
 *  - Reader: figure.wp-block-image img full-size uploads
 *    (113 pages on that post); related-post thumbnails are
 *    .p-wrap cards, not wp-block-image, so they stay out.
 * No desktop UA override: the app/WebView mobile UA stays.
 * versionId = 2, host-locked, own icon per module.
 */
abstract class FsiComicsSource(
    override val baseUrl: String,
    override val lang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "FSI Comics"
    override val supportsLatest = true
    override val versionId = 2

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    // Gelombang 2: Popular asli hanya section "Trending This
    // Month" homepage (12 judul); wp-json tanpa data views.
    override suspend fun getPopularManga(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val (body, _) = fetchText("$baseUrl/")
        val doc = Jsoup.parse(body, baseUrl)
        val mangas = mutableListOf<SManga>()
        var inTrending = false
        for (el in doc.body().allElements) {
            val tag = el.tagName()
            if (tag in listOf("h1", "h2", "h3", "h4")) {
                val text = el.text().trim()
                if (text.contains("Trending", true)) inTrending = true
                else if (inTrending && text.isNotEmpty()) inTrending = false
                continue
            }
            if (!inTrending || tag != "a") continue
            val href = el.attr("abs:href").removePrefix(baseUrl)
                .substringBefore('?')
            if (!href.matches(Regex("/[^/]+/")) ||
                href.contains("porn-comics-video") ||
                href in listOf("/", "/category/", "/tag/")
            ) continue
            val title = el.text().trim()
                .ifEmpty { el.selectFirst("img")?.attr("alt")?.trim().orEmpty() }
            if (title.isEmpty()) continue
            mangas += SManga.create().also { manga ->
                manga.title = title
                manga.url = href
                manga.thumbnail_url = el.selectFirst("img")
                    ?.attr("abs:src")?.ifEmpty { null }
            }
        }
        val items = mangas.distinctBy { it.url }
        if (items.isEmpty()) {
            throw IOException(
                "Section Trending tidak ditemukan / no Trending section — " +
                    "buka di WebView: $baseUrl/",
            )
        }
        return MangasPage(items, false)
    }

    // Gelombang 3: kategori WP asli (riset3).
    private class CategoryFilter :
        eu.kanade.tachiyomi.source.model.Filter.Select<String>(
            "Category",
            arrayOf(
            "All", "Various Western", "Various Hentai Manga", "Nude Gallery",
            "Porn Video", "Indian Porn Videos", "QuantumAI", "Seiren",
            "Milftoon", "JABComix", "SquarePeg3D", "Indian Porn Photos",
            "BlackAdder", "Mature3DComics", "Y3DF || Your3DFantasy", "3D Porn Comics",
            "Crazy Dad 3D", "Other Porn Photos", "Savita Bhabhi English", "AiASAG",
            "Savita Bhabhi Hindi", "TAB109", "CrazyXXX3DWorld", "Silk Route | Ira Raman",
            "Velamma English", "3DZen", "Velamma Hindi", "Sexy3DComics by Gonzo",
            "Tian3D", "AI8 Uploads", "Maxsmeagol", "Naughty Fam",
            "SedesDiS", "Savita Bhabhi Videos", "Lost Family", "Tlameteotl",
            "Velamma Tamil", "Hell Village", "Mom's Help", "Family Sins",
            "Croc", "Rro.lled", "Mini Comics", "Tom Reynolds",
            "AWE-SOME-Ryan", "Father In Law At Home", "AI Generated", "Eris3D",
            "Doctor Brandie", "EMK3D", "Scyxar Studios", "BlackNWhiteComics",
            "Neko Plus", "Vixensville Canon Story", "Alison Hale", "JoyboyAI",
            "RawlyRawls", "DollStudio", "Rose Blue 3D", "Foster Mother",
            "LoseKorntrol", "My Neighbors Widow", "The Simpsons", "3DK-X",
            "DarkLord", "Super Melons", "Tufos", "Brown Shoes",
            "Laliberte", "VGer", "Harafung", "Amanda",
            "Renderpixel", "Kizaru3D", "NandoF", "The New Neighbors",
            "Nonsane", "Pinup And Artwork", "The Nerd Stallion", "Lexx228",
            "Mr.FOXX", "WC | TF", "Emma's Corruption", "Lite Comics",
            "Nanakusa Amane", "Sleepy Gimp", "Mandelas", "Nenet3DX",
            "Au Naturel", "Pirates of the Coal Sack", "Artworks", "Juan",
            "MeowWithMe", "Just for You", "Peter Mittsuru", "The Hillbilly Farm",
            "JDSeal", "Sandlust", "Dashole", "Dionysos || FantasyErotic",
            "Various AI", "KennyComix", "Aunt, Cousins And Co.", "DaCreat0r",
            "Forbidden Desire", "Rudy Saki", "Serge3DX", "Other Porn Videos",
            "Antalore42", "EPOCH", "Madison", "Jay Marvel",
            "Leticia Latex", "Minazuki Mikka", "Mynkx", "Pedro Voss",
            "Father Love", "KAOS Comics", "Sirius Majikthise", "The Missus Ring",
            "The Shepherd's Wife", "Pegasus Smith", "PigKing3D", "The Grandma",
            "Gammer", "Big Black Cocks", "AaronTempleArt", "House Of Mom Joana",
            "Yamamoto", "CrazySky3D", "Forbidden Love", "FTL",
            "James McKenzie", "Remakes", "SexGazer", "Hiiragi Popura",
            "Totempole", "Kinkymation", "Neighborhood", "Nun Isabella",
            "Redoxa", "TRAPLust", "Caroline", "LBW",
            "Sindy Anna Jones", "YTSnow", "ZeeAll", "CrazyDad3D Hindi",
            "Gansoman", "Melissa N.", "Mr Cookie Comics", "Santo Fabbro",
            "SneakyBastard", "The Prince", "Bacchus Comics", "Drah Navlag",
            "Juna Juna Juice", "Lednah", "MaksenbergArt", "Mother Desire Forbidden",
            "NotAvailableXXX", "Utpala Varna", "Jared999D", "Miranda",
            "OrangeMaru", "XXX Apartments English", "Gammer Butterface", "Icstor",
            "JL78", "TGLulu", "XXX Apartments Hindi", "ZettoNSFW",
            "Alexander", "DarkFaust", "Immoral Desires", "Indian TG Stories",
            "Kira Hiroyoshi", "ScarlettAnn", "Timmy's Hard Life", "Ugaromix",
            "AICaptain", "ChocoHaze", "Deathstrike2", "Love Me Tender",
            "Miss Rita English", "Queltza", "Savita Bhabhi Telugu", "ST-9Pol",
            "The Omega Rabbit", "Casey Kane", "Incognitymous", "Queen Azalea",
            "Rara8", "Teamwork", "VCP", "Velamma Dreams English",
            "Beetlebomb", "Cassanta", "JMoz Comix", "Louise",
            "Miss Rita Hindi",
        ),
        ) {
        val value: String?
            get() = listOf<String?>(
                null, "2733", "4895", "248",
                "976", "977", "2931", "2857",
                "1785", "2174", "3057", "682",
                "3150", "1709", "3225", "247",
                "1251", "680", "232", "3208",
                "312", "3422", "3292", "1582",
                "373", "3591", "378", "3371",
                "3327", "2798", "2889", "2456",
                "2714", "321", "1659", "3279",
                "3282", "1666", "1496", "1640",
                "2544", "2804", "3113", "5564",
                "3307", "1644", "2328", "3237",
                "1401", "3058", "3295", "2759",
                "3672", "2843", "2616", "2883",
                "4824", "3939", "2122", "1443",
                "2087", "2129", "2705", "4005",
                "4393", "3928", "5569", "2189",
                "4097", "4437", "3930", "1467",
                "3517", "2391", "2285", "2272",
                "4060", "2385", "2664", "2498",
                "1684", "2380", "2271", "2478",
                "4501", "2311", "3780", "3396",
                "1500", "2643", "1635", "1672",
                "3550", "1708", "4264", "2535",
                "3548", "2206", "3689", "2986",
                "2881", "4316", "2598", "2745",
                "2728", "3929", "4106", "978",
                "2269", "3285", "1442", "2746",
                "2973", "3563", "3125", "6441",
                "1667", "2996", "7353", "2509",
                "1608", "1499", "1658", "1315",
                "1660", "3100", "2815", "2700",
                "3580", "4167", "1361", "4331",
                "3454", "4882", "4042", "3801",
                "5971", "6207", "2235", "2731",
                "5819", "4435", "2836", "2736",
                "5393", "4946", "5443", "4056",
                "4775", "5815", "6452", "4039",
                "2375", "1663", "5798", "4255",
                "3502", "2839", "3204", "1366",
                "4070", "3395", "2669", "2729",
                "4458", "1359", "1662", "7133",
                "3736", "6778", "1360", "3489",
                "2649", "2864", "1542", "3270",
                "4732", "3911", "2255", "4130",
                "2855", "3304", "2755", "1312",
                "421", "4421", "3363", "2159",
                "3031", "5370", "1567", "1313",
                "3768", "1692", "3996", "1336",
                "2980", "3185", "6854", "2492",
                "430",
            )
                .getOrNull(state)
    }
    override fun getFilterList(): FilterList =
        FilterList(CategoryFilter())

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        fetchPosts(page, null)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage = fetchPosts(
        page,
        query.trim().ifEmpty { null },
        filters.filterIsInstance<CategoryFilter>()
            .firstOrNull()?.value,
    )

    private suspend fun fetchPosts(
        page: Int,
        query: String?,
        category: String? = null,
    ): MangasPage {
        val search = query?.let {
            "&search=" + URLEncoder.encode(it, "UTF-8")
        }.orEmpty() + (category?.let { "&categories=$it" }.orEmpty())
        val url = "$baseUrl/wp-json/wp/v2/posts?per_page=22&page=$page" +
            "&_embed=wp:featuredmedia" +
            "&_fields=id,slug,link,title,date,_links,_embedded" + search
        val (body, totalPages) = fetchText(url)
        val posts = try {
            JSONArray(body)
        } catch (e: Exception) {
            throw IOException(
                "Tidak ada judul ditemukan / no titles — $url", e,
            )
        }
        val mangas = (0 until posts.length()).mapNotNull { index ->
            val post = posts.optJSONObject(index) ?: return@mapNotNull null
            val slug = post.optText("slug") ?: return@mapNotNull null
            val title = post.optJSONObject("title")?.optText("rendered")
                ?.let { Jsoup.parse(it).text().trim() }
                ?.ifEmpty { null } ?: return@mapNotNull null
            val cover = post.optJSONObject("_embedded")
                ?.optJSONArray("wp:featuredmedia")
                ?.optJSONObject(0)?.optText("source_url")
            SManga.create().also { manga ->
                manga.title = title
                manga.url = "/$slug/"
                manga.thumbnail_url = cover
            }
        }.distinctBy { it.url }
        if (mangas.isEmpty() && page == 1) {
            throw IOException(
                "Tidak ada judul ditemukan / no titles — $url",
            )
        }
        return MangasPage(mangas, page < totalPages)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) {
            return SMangaUpdate(manga, chapters)
        }
        val document = fetchDocument(baseUrl + manga.url)
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = document.selectFirst("h1")?.text()?.trim()
                    ?.ifEmpty { null } ?: manga.title
                created.thumbnail_url = document
                    .selectFirst("meta[property=og:image]")
                    ?.attr("content")?.trim()?.ifEmpty { null }
                    ?: manga.thumbnail_url
                created.status = SManga.COMPLETED
                val genres = (
                    document.select("a[rel=tag]") +
                        document.select(".p-categories a")
                    ).map { it.text().trim() }
                    .filter { it.isNotEmpty() }
                created.genre = genres.distinct().joinToString()
                    .ifEmpty { null }
                created.description = document
                    .selectFirst("meta[name=description]")
                    ?.attr("content")?.trim()?.ifEmpty { null }
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            parseChapters(document, manga)
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    private fun parseChapters(
        document: Document,
        manga: SManga,
    ): List<SChapter> {
        val series = document.select("a:has(.fsi-cc-ch-opt-txt)")
            .mapNotNull { link ->
                val path = link.attr("abs:href").removePrefix(baseUrl)
                    .substringBefore('?')
                if (!POST_PATH_REGEX.matches(path)) {
                    return@mapNotNull null
                }
                val name = link.selectFirst(".fsi-cc-ch-opt-txt")
                    ?.text()?.trim()?.ifEmpty { null }
                    ?: return@mapNotNull null
                val number = link.selectFirst(".fsi-cc-ch-num")
                    ?.text()?.trim()?.removePrefix("#")
                    ?.toFloatOrNull()
                    ?: CHAPTER_NUMBER_REGEX.find(name)
                        ?.groupValues?.get(1)?.toFloatOrNull()
                    ?: -1f
                SChapter.create().also { chapter ->
                    chapter.url = path
                    chapter.name = name
                    chapter.chapter_number = number
                    if (path == manga.url) {
                        chapter.date_upload = publishedTime(document)
                    }
                }
            }.distinctBy { it.url }
        if (series.isNotEmpty()) {
            return series.sortedByDescending { it.chapter_number }
        }
        val pages = pageImages(document)
        if (pages.isEmpty()) {
            throw IOException(
                "Tidak ada bab ditemukan / no chapters — " +
                    baseUrl + manga.url,
            )
        }
        return listOf(
            SChapter.create().also { chapter ->
                chapter.url = manga.url
                chapter.name = "Gallery (${pages.size} pages)"
                chapter.chapter_number = CHAPTER_NUMBER_REGEX
                    .find(manga.title)?.groupValues?.get(1)
                    ?.toFloatOrNull() ?: 1f
                chapter.date_upload = publishedTime(document)
            },
        )
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = baseUrl + chapter.url
        val document = fetchDocument(url)
        val images = pageImages(document)
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — $url",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, url, imageUrl)
        }
    }

    private fun pageImages(document: Document): List<String> =
        document.select("figure.wp-block-image img")
            .map { it.attr("abs:src") }
            .filter { it.contains("/wp-content/uploads/") }
            .distinct()

    private fun publishedTime(document: Document): Long {
        val raw = document
            .selectFirst("meta[property=article:published_time]")
            ?.attr("content")?.trim().orEmpty()
        return try {
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.ROOT)
                .parse(raw)?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private suspend fun fetchDocument(url: String): Document =
        Jsoup.parse(fetchText(url).first, url)

    /** Returns body text and X-WP-TotalPages (0 when absent). */
    private suspend fun fetchText(url: String): Pair<String, Int> = try {
        client.newCall(GET(url, headers)).awaitSuccessRetry().use { resp ->
            val totalPages = resp.header("X-WP-TotalPages")
                ?.toIntOrNull() ?: 0
            val body = resp.body.string()
            if (body.contains("<title>Just a moment", true)) {
                throw IOException(
                    "Situs minta verifikasi / verification " +
                        "required — buka di WebView dulu: $url",
                )
            }
            body to totalPages
        }
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException(
            "HTTP gagal / request failed: ${e.message} — $url", e,
        )
    }

    companion object {
        private val POST_PATH_REGEX = """/[^/?]+/""".toRegex()
        private val CHAPTER_NUMBER_REGEX =
            """(?i)chapter\s+(\d+(?:\.\d+)?)""".toRegex()
    }
}
