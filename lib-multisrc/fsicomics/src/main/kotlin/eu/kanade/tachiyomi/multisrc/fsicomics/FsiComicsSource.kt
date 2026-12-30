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


    private class CategoryGroup : CheckGroup(
        "Category",
        listOf(
            "Various Western" to "2733", "Various Hentai Manga" to "4895", "Nude Gallery" to "248",
            "Porn Video" to "976", "Indian Porn Videos" to "977", "QuantumAI" to "2931",
            "Seiren" to "2857", "Milftoon" to "1785", "JABComix" to "2174",
            "SquarePeg3D" to "3057", "Indian Porn Photos" to "682", "BlackAdder" to "3150",
            "Mature3DComics" to "1709", "Y3DF || Your3DFantasy" to "3225", "3D Porn Comics" to "247",
            "Crazy Dad 3D" to "1251", "Other Porn Photos" to "680", "Savita Bhabhi English" to "232",
            "AiASAG" to "3208", "Savita Bhabhi Hindi" to "312", "TAB109" to "3422",
            "CrazyXXX3DWorld" to "3292", "Silk Route | Ira Raman" to "1582", "Velamma English" to "373",
            "3DZen" to "3591", "Velamma Hindi" to "378", "Sexy3DComics by Gonzo" to "3371",
            "Tian3D" to "3327", "AI8 Uploads" to "2798", "Maxsmeagol" to "2889",
            "Naughty Fam" to "2456", "SedesDiS" to "2714", "Savita Bhabhi Videos" to "321",
            "Lost Family" to "1659", "Tlameteotl" to "3279", "Velamma Tamil" to "3282",
            "Hell Village" to "1666", "Mom's Help" to "1496", "Family Sins" to "1640",
            "Croc" to "2544", "Rro.lled" to "2804", "Mini Comics" to "3113",
            "Tom Reynolds" to "5564", "AWE-SOME-Ryan" to "3307", "Father In Law At Home" to "1644",
            "AI Generated" to "2328", "Eris3D" to "3237", "Doctor Brandie" to "1401",
            "EMK3D" to "3058", "Scyxar Studios" to "3295", "BlackNWhiteComics" to "2759",
            "Neko Plus" to "3672", "Vixensville Canon Story" to "2843", "Alison Hale" to "2616",
            "JoyboyAI" to "2883", "RawlyRawls" to "4824", "DollStudio" to "3939",
            "Rose Blue 3D" to "2122", "Foster Mother" to "1443", "LoseKorntrol" to "2087",
            "My Neighbors Widow" to "2129", "The Simpsons" to "2705", "3DK-X" to "4005",
            "DarkLord" to "4393", "Super Melons" to "3928", "Tufos" to "5569",
            "Brown Shoes" to "2189", "Laliberte" to "4097", "VGer" to "4437",
            "Harafung" to "3930", "Amanda" to "1467", "Renderpixel" to "3517",
            "Kizaru3D" to "2391", "NandoF" to "2285", "The New Neighbors" to "2272",
            "Nonsane" to "4060", "Pinup And Artwork" to "2385", "The Nerd Stallion" to "2664",
            "Lexx228" to "2498", "Mr.FOXX" to "1684", "WC | TF" to "2380",
            "Emma's Corruption" to "2271", "Lite Comics" to "2478", "Nanakusa Amane" to "4501",
            "Sleepy Gimp" to "2311", "Mandelas" to "3780", "Nenet3DX" to "3396",
            "Au Naturel" to "1500", "Pirates of the Coal Sack" to "2643", "Artworks" to "1635",
            "Juan" to "1672", "MeowWithMe" to "3550", "Just for You" to "1708",
            "Peter Mittsuru" to "4264", "The Hillbilly Farm" to "2535", "JDSeal" to "3548",
            "Sandlust" to "2206", "Dashole" to "3689", "Dionysos || FantasyErotic" to "2986",
            "Various AI" to "2881", "KennyComix" to "4316", "Aunt, Cousins And Co." to "2598",
            "DaCreat0r" to "2745", "Forbidden Desire" to "2728", "Rudy Saki" to "3929",
            "Serge3DX" to "4106", "Other Porn Videos" to "978", "Antalore42" to "2269",
            "EPOCH" to "3285", "Madison" to "1442", "Jay Marvel" to "2746",
            "Leticia Latex" to "2973", "Minazuki Mikka" to "3563", "Mynkx" to "3125",
            "Pedro Voss" to "6441", "Father Love" to "1667", "KAOS Comics" to "2996",
            "Sirius Majikthise" to "7353", "The Missus Ring" to "2509", "The Shepherd's Wife" to "1608",
            "Pegasus Smith" to "1499", "PigKing3D" to "1658", "The Grandma" to "1315",
            "Gammer" to "1660", "Big Black Cocks" to "3100", "AaronTempleArt" to "2815",
            "House Of Mom Joana" to "2700", "Yamamoto" to "3580", "CrazySky3D" to "4167",
            "Forbidden Love" to "1361", "FTL" to "4331", "James McKenzie" to "3454",
            "Remakes" to "4882", "SexGazer" to "4042", "Hiiragi Popura" to "3801",
            "Totempole" to "5971", "Kinkymation" to "6207", "Neighborhood" to "2235",
            "Nun Isabella" to "2731", "Redoxa" to "5819", "TRAPLust" to "4435",
            "Caroline" to "2836", "LBW" to "2736", "Sindy Anna Jones" to "5393",
            "YTSnow" to "4946", "ZeeAll" to "5443", "CrazyDad3D Hindi" to "4056",
            "Gansoman" to "4775", "Melissa N." to "5815", "Mr Cookie Comics" to "6452",
            "Santo Fabbro" to "4039", "SneakyBastard" to "2375", "The Prince" to "1663",
            "Bacchus Comics" to "5798", "Drah Navlag" to "4255", "Juna Juna Juice" to "3502",
            "Lednah" to "2839", "MaksenbergArt" to "3204", "Mother Desire Forbidden" to "1366",
            "NotAvailableXXX" to "4070", "Utpala Varna" to "3395", "Jared999D" to "2669",
            "Miranda" to "2729", "OrangeMaru" to "4458", "XXX Apartments English" to "1359",
            "Gammer Butterface" to "1662", "Icstor" to "7133", "JL78" to "3736",
            "TGLulu" to "6778", "XXX Apartments Hindi" to "1360", "ZettoNSFW" to "3489",
            "Alexander" to "2649", "DarkFaust" to "2864", "Immoral Desires" to "1542",
            "Indian TG Stories" to "3270", "Kira Hiroyoshi" to "4732", "ScarlettAnn" to "3911",
            "Timmy's Hard Life" to "2255", "Ugaromix" to "4130", "AICaptain" to "2855",
            "ChocoHaze" to "3304", "Deathstrike2" to "2755", "Love Me Tender" to "1312",
            "Miss Rita English" to "421", "Queltza" to "4421", "Savita Bhabhi Telugu" to "3363",
            "ST-9Pol" to "2159", "The Omega Rabbit" to "3031", "Casey Kane" to "5370",
            "Incognitymous" to "1567", "Queen Azalea" to "1313", "Rara8" to "3768",
            "Teamwork" to "1692", "VCP" to "3996", "Velamma Dreams English" to "1336",
            "Beetlebomb" to "2980", "Cassanta" to "3185", "JMoz Comix" to "6854",
            "Louise" to "2492", "Miss Rita Hindi" to "430",
        ),
    )

    override fun getFilterList(): FilterList =
        FilterList(
            eu.kanade.tachiyomi.source.model.Filter.Header(
                "Multi kategori: pindai maks 800 post terbaru " +
                    "gabungan, post harus memuat semua kategori",
            ),
            CategoryGroup(),
        )


    override suspend fun getLatestUpdates(page: Int): MangasPage =
        fetchPosts(page, null)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        // Checklist AND 31 Dec 2026: WP REST categories=koma
        // adalah OR, post memuat field categories, jadi
        // pindai hasil OR (per_page=100, maks 8 halaman,
        // cache 10 menit) dan saring post yang memuat semua
        // kategori tercentang. Query search gabung server.
        val categories = filters.filterIsInstance<CategoryGroup>()
            .firstOrNull()?.values.orEmpty()
        val q = query.trim().ifEmpty { null }
        if (categories.size <= 1) {
            return fetchPosts(page, q, categories.firstOrNull())
        }
        val key = (categories + q.orEmpty()).joinToString("|")
        val now = System.currentTimeMillis()
        val cached = intersectCache
        val all = if (cached != null && cached.first == key &&
            now - cached.third < 600_000L
        ) {
            cached.second
        } else {
            val wanted = categories.mapNotNull { it.toIntOrNull() }
                .toSet()
            val collected = mutableListOf<SManga>()
            var p = 1
            while (p <= 8) {
                val search = q?.let {
                    "&search=" + URLEncoder.encode(it, "UTF-8")
                }.orEmpty() +
                    "&categories=" + categories.joinToString(",")
                val url = "$baseUrl/wp-json/wp/v2/posts" +
                    "?per_page=100&page=$p" +
                    "&_embed=wp:featuredmedia" +
                    "&_fields=id,slug,link,title,date,categories" +
                    ",_links,_embedded" + search
                val (body, totalPages) = fetchText(url)
                val posts = try {
                    JSONArray(body)
                } catch (e: Exception) {
                    break
                }
                if (posts.length() == 0) break
                collected += (0 until posts.length())
                    .mapNotNull { index ->
                        val post = posts.optJSONObject(index)
                            ?: return@mapNotNull null
                        val postCats = post.optJSONArray("categories")
                        val catIds = if (postCats == null) {
                            emptySet()
                        } else {
                            (0 until postCats.length())
                                .map { postCats.optInt(it) }.toSet()
                        }
                        if (!catIds.containsAll(wanted)) {
                            return@mapNotNull null
                        }
                        val slug = post.optText("slug")
                            ?: return@mapNotNull null
                        val title = post.optJSONObject("title")
                            ?.optText("rendered")
                            ?.let { Jsoup.parse(it).text().trim() }
                            ?.ifEmpty { null }
                            ?: return@mapNotNull null
                        val cover = post.optJSONObject("_embedded")
                            ?.optJSONArray("wp:featuredmedia")
                            ?.optJSONObject(0)?.optText("source_url")
                        SManga.create().also { manga ->
                            manga.title = title
                            manga.url = "/$slug/"
                            manga.thumbnail_url = cover
                        }
                    }
                if (p >= totalPages) break
                p++
            }
            val deduped = collected.distinctBy { it.url }
            intersectCache = Triple(key, deduped, now)
            deduped
        }
        val from = (page - 1) * 22
        if (from >= all.size) return MangasPage(emptyList(), false)
        val slice = all.subList(from, minOf(from + 22, all.size))
        return MangasPage(slice, from + 22 < all.size)
    }

    private var intersectCache: Triple<String, List<SManga>, Long>? = null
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
