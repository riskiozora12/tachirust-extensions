package eu.kanade.tachiyomi.multisrc.hentaihand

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
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * HentaiHand (https://hentaihand.com) dedicated parser, 28 Dec 2026.
 *
 * The all-languages batch pointed all 34 modules at the generic
 * engine: listing/detail loaded on the phone but detail showed
 * "0 bab" (user screenshot 28 Dec 2026), because the site is a
 * JSON-API gallery, not a manga theme with chapter links.
 * API shape verified from the upstream Keiyoushi multisrc theme
 * the same day; the site itself is hard-Cloudflare from the VM
 * and from the phone proxy (impit/scrapling/alveria all 403
 * "Just a moment"), but on the phone the generic listing already
 * loaded, so WebView clearance + the same mobile UA reaches the
 * API too. No desktop UA override, one request per screen:
 *  - Popular: GET /api/comics?page=N&sort=popularity&order=desc
 *    &duration=all&languages[-1]=<id>...
 *  - Latest: same with sort=uploaded_at.
 *  - Search: same endpoint with q=<query>; an exact tag/artist/
 *    character name resolves to its id first (genre tap), because
 *    a bare q search can 500 on this API family.
 *  - List response: {data:[{slug,title,image_url,...}],
 *    next_page_url}.
 *  - Detail: GET /api/comics/<slug> (artists/authors/tags/...);
 *    one gallery = one chapter "Gallery (N pages)".
 *  - Reader: GET /api/comics/<slug>/images ->
 *    {images:[{page,source_url}]}.
 * Language ids per module from the upstream factory mapping
 * (en=2,27 id=38 ja=3,29 zh=1,50 ...); "all" sends no filter.
 * 29 Dec 2026 (user screenshot): Indonesian Latest came back
 * empty on the phone ("tidak ada hasil") and the user asked
 * whether Indonesian exists on the site at all. The mapping
 * above matches upstream exactly, so either the site has no
 * Indonesian galleries under id 38 or the id moved. On an
 * empty first page the parser now resolves the language id
 * live via GET /api/languages?q=<name> (the upstream
 * LookupFilter uri) and retries once if it differs; if it is
 * the same id, the error says plainly that this language is
 * empty on the site instead of a bare "no results".
 * versionId = 2, host-locked, own icon per module.
 */
abstract class HentaiHandSource(
    override val lang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "HentaiHand"
    override val baseUrl = "https://hentaihand.com"
    override val supportsLatest = true
    override val versionId = 2

    private val languageIds: List<Int> = LANGUAGE_IDS[lang].orEmpty()

    // Exact tag/artist/character name -> "uri:id", "" = no match.
    private val lookupCache = mutableMapOf<String, String>()

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")
        .set("X-Requested-With", "XMLHttpRequest")
        .set("Accept", "application/json")

    override suspend fun getPopularManga(page: Int): MangasPage =
        listPage(page, sort = "popularity", query = null)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listPage(page, sort = "uploaded_at", query = null)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val trimmed = query.trim()
        var sort = "uploaded_at"
        val tagNames = mutableListOf<String>()
        filters.forEach { filter ->
            when (filter) {
                is SortFilter -> sort = filter.value
                is GenreGroup -> filter.state.forEach { tag ->
                    if (tag.state) tagNames += tag.name
                }
                else -> Unit
            }
        }
        if (trimmed.isBlank() && tagNames.isEmpty() &&
            sort == "uploaded_at"
        ) {
            return getLatestUpdates(page)
        }
        // Tag ids are never guessed: each checked name resolves
        // live via GET /api/tags?q=<name> (exact match, verified
        // 31 Dec 2026 via cfbypass+phone proxy). An unresolved
        // tag errors visibly instead of silently dropping it.
        // Multiple tags are OR on this site (proven 31 Dec 2026:
        // one tag 51438, another 37549, combined 83502), so the
        // group label says OR, not AND.
        val tagIds = tagNames.map { name ->
            lookupExact(name, listOf("tags"))?.second
                ?: throw IOException(
                    "Tag tidak ditemukan di situs / tag not " +
                        "found on site: $name",
                )
        }
        return listPage(
            page, sort = sort,
            query = trimmed.takeIf { it.isNotBlank() },
            tagIds = tagIds,
            emptyIsError = false,
        )
    }

    private class SortFilter : Filter.Select<String>(
        "Sort",
        arrayOf("Latest", "Popular"),
    ) {
        val value: String
            get() = if (state == 1) "popularity" else "uploaded_at"
    }

    private class TagCheckBox(name: String) : Filter.CheckBox(name)

    private class GenreGroup : Filter.Group<TagCheckBox>(
        "Genre / Tag (OR)",
        TOP_TAGS.map { TagCheckBox(it) },
    )

    override fun getFilterList(): FilterList = FilterList(
        Filter.Header(
            "Tag teratas situs, gabungan OR (bukan AND) / " +
                "top site tags, combined with OR (not AND)",
        ),
        SortFilter(),
        Filter.Separator(),
        GenreGroup(),
    )

    private fun resolveUrl(raw: String?): String? {
        val url = raw?.trim()?.ifEmpty { null } ?: return null
        return when {
            url.startsWith("http") -> url
            url.startsWith("//") -> "https:$url"
            url.startsWith("/") -> baseUrl + url
            else -> "$baseUrl/$url"
        }
    }

    private suspend fun listPage(
        page: Int,
        sort: String?,
        query: String?,
        langIds: List<Int> = languageIds,
        allowLangRetry: Boolean = true,
        tagIds: List<String> = emptyList(),
        emptyIsError: Boolean = true,
    ): MangasPage {
        val url = "$baseUrl/api/comics".toHttpUrl().newBuilder()
            .addQueryParameter("page", page.toString())
            .addQueryParameter("order", "desc")
            .addQueryParameter("duration", "all")
        if (sort != null) url.addQueryParameter("sort", sort)
        langIds.forEachIndexed { index, id ->
            url.addQueryParameter("languages[${-index - 1}]", id.toString())
        }
        if (query != null) {
            url.addQueryParameter("q", query)
        }
        tagIds.forEachIndexed { index, id ->
            url.addQueryParameter("tags[$index]", id)
        }
        val json = fetchJson(url.build().toString())
        val mangas = parseList(json.optJSONArray("data"))
        if (mangas.isEmpty()) {
            if (page == 1) {
                // Empty language filter: the hardcoded id may
                // have moved on the site. Resolve it live once
                // and retry; same id means the language really
                // has no galleries there (Indonesian, 29 Dec
                // 2026 screenshot), so say that plainly.
                if (allowLangRetry && langIds.isNotEmpty()) {
                    val resolved = resolveLanguageIds()
                    if (resolved.isNotEmpty() && resolved != langIds) {
                        return listPage(
                            page, sort, query, resolved,
                            allowLangRetry = false,
                            tagIds = tagIds,
                            emptyIsError = emptyIsError,
                        )
                    }
                }
                if (!emptyIsError) return MangasPage(emptyList(), false)
                throw IOException(emptyMessage(query))
            }
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, json.optText("next_page_url") != null)
    }

    private var resolvedLangIds: List<Int>? = null

    /**
     * Live language ids for this module's language from
     * GET /api/languages?q=<name> -> {data:[{id,name}]}, the
     * same lookup uri the upstream LanguagesFilter uses.
     * Empty list when the site knows no such language or the
     * lookup fails (the honest empty message then applies).
     */
    private suspend fun resolveLanguageIds(): List<Int> {
        resolvedLangIds?.let { return it }
        val terms = LANGUAGE_SEARCH_TERMS[lang].orEmpty()
        val found = mutableListOf<Int>()
        for (term in terms) {
            val url = "$baseUrl/api/languages".toHttpUrl().newBuilder()
                .addQueryParameter("q", term)
                .build()
            val results = try {
                fetchJson(url.toString()).optJSONArray("data")
            } catch (e: Exception) {
                null
            } ?: continue
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val itemName = item.optText("name")?.lowercase()
                    ?: continue
                if (terms.any { itemName == it || itemName.startsWith("$it ") || itemName.startsWith("$it (") }) {
                    val id = item.optInt("id", -1)
                    if (id >= 0 && id !in found) found += id
                }
            }
            if (found.isNotEmpty()) break
        }
        resolvedLangIds = found
        return found
    }

    private fun emptyMessage(query: String?): String {
        val suffix = query?.let { ": $it" } ?: ""
        return if (lang == "id") {
            "Tidak ada hasil — HentaiHand bahasa Indonesia kosong " +
                "di situsnya, coba modul English atau All$suffix"
        } else if (languageIds.isNotEmpty()) {
            "Tidak ada hasil / no results — $name ($lang) kosong " +
                "di situsnya / empty on the site, try English or All$suffix"
        } else {
            "Tidak ada hasil / no results — $name$suffix"
        }
    }

    private fun parseList(data: JSONArray?): List<SManga> {
        if (data == null) return emptyList()
        return (0 until data.length()).mapNotNull { i ->
            val item = data.optJSONObject(i) ?: return@mapNotNull null
            val slug = item.optText("slug") ?: return@mapNotNull null
            val title = item.optText("title") ?: return@mapNotNull null
            SManga.create().also { manga ->
                manga.title = title
                manga.url = "/en/comic/$slug"
                manga.thumbnail_url = resolveUrl(item.optText("image_url"))
            }
        }.distinctBy { it.url }
    }

    /** Exact tag/artist/character name -> (uri, id), else null. */
    private suspend fun lookupExact(
        query: String,
        uris: List<String> = listOf("tags", "artists", "characters"),
    ): Pair<String, String>? {
        val key = query.lowercase()
        lookupCache[key]?.let { cached ->
            if (cached.isEmpty()) return null
            val parts = cached.split(":", limit = 2)
            return parts[0] to parts[1]
        }
        var failed = false
        for (uri in uris) {
            val url = "$baseUrl/api/$uri".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .build()
            val results = try {
                fetchJson(url.toString()).optJSONArray("data")
            } catch (e: Exception) {
                failed = true
                null
            } ?: continue
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                if (item.optText("name").equals(query, ignoreCase = true)) {
                    val id = item.optInt("id", -1)
                    if (id >= 0) {
                        lookupCache[key] = "$uri:$id"
                        return uri to id.toString()
                    }
                }
            }
        }
        if (!failed) lookupCache[key] = ""
        return null
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val slug = slugOf(manga.url)
        val json = fetchJson("$baseUrl/api/comics/$slug")
        val title = json.optText("title")
            ?: throw IOException("Galeri tidak ditemukan / gallery not found — ${manga.url}")
        val pages = json.optInt("pages", -1).takeIf { it > 0 }
        val details = if (fetchDetails) {
            val artists = names(json.optJSONArray("artists"))
            val authors = names(json.optJSONArray("authors"))
            val genres = listOfNotNull(
                names(json.optJSONArray("tags")),
                names(json.optJSONArray("relationships")),
            ).flatMap { it.split(", ") }.distinct()
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = resolveUrl(json.optText("image_url"))
                    ?: manga.thumbnail_url
                created.artist = artists
                created.author = authors ?: artists
                created.genre = genres.joinToString()
                    .takeIf { it.isNotBlank() }
                created.description = listOfNotNull(
                    json.optText("description"),
                    json.optText("alternative_title")
                        ?.let { "Alternative: $it" },
                    json.optJSONObject("category")?.optText("name")
                        ?.let { "Category: $it" },
                    json.optJSONObject("language")?.optText("name")
                        ?.let { "Language: $it" },
                    names(json.optJSONArray("parodies"))
                        ?.let { "Parodies: $it" },
                    names(json.optJSONArray("characters"))
                        ?.let { "Characters: $it" },
                    names(json.optJSONArray("groups"))
                        ?.let { "Groups: $it" },
                    pages?.let { "$it pages" },
                ).joinToString("\n\n").takeIf { it.isNotBlank() }
                created.status = when (json.optText("status")) {
                    "ongoing", "onhold" -> SManga.ONGOING
                    else -> SManga.COMPLETED
                }
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = slug
                    chapter.name = if (pages != null) {
                        "Gallery ($pages pages)"
                    } else {
                        "Gallery"
                    }
                    chapter.chapter_number = 1f
                    chapter.date_upload = parseDate(
                        json.optText("updated_at")
                            ?: json.optText("added_at"),
                    )
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val slug = slugOf(chapter.url)
        val json = fetchJson("$baseUrl/api/comics/$slug/images")
        val images = json.optJSONArray("images")
            ?: throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        val pages = (0 until images.length()).mapNotNull { i ->
            val item = images.optJSONObject(i) ?: return@mapNotNull null
            val imageUrl = resolveUrl(item.optText("source_url"))
                ?: return@mapNotNull null
            item.optInt("page", i + 1) to imageUrl
        }.sortedBy { it.first }.distinctBy { it.second }
        if (pages.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        return pages.mapIndexed { index, (_, imageUrl) ->
            Page(index, "$baseUrl/en/comic/$slug", imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        "$baseUrl/en/comic/${slugOf(chapter.url)}"

    private fun slugOf(url: String): String =
        url.removePrefix(baseUrl)
            .substringAfter("/en/comic/", url.removePrefix(baseUrl))
            .trim('/')
            .substringBefore('/')

    private fun names(array: JSONArray?): String? {
        if (array == null) return null
        val values = (0 until array.length()).mapNotNull { i ->
            array.optJSONObject(i)?.optText("name")
        }
        return values.joinToString().takeIf { it.isNotBlank() }
    }

    private fun parseDate(date: String?): Long {
        if (date == null) return 0L
        if (date.contains("day")) {
            val days = date.filter { it.isDigit() }.toIntOrNull() ?: return 0L
            return Calendar.getInstance().apply {
                add(Calendar.DATE, -days)
            }.timeInMillis
        }
        return try {
            SimpleDateFormat("yyyy-MM-dd", Locale.US)
                .parse(date.take(10))?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    private suspend fun fetchJson(url: String): JSONObject = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        JSONObject(body)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("HTTP gagal / request failed: ${e.message} — $url", e)
    }

    companion object {
        // Top-60 tags verbatim from https://hentaihand.com
        // /en/tags page 1 (live via cfbypass Camoucat + phone
        // proxy 31 Dec 2026, counts descending). Names only;
        // ids resolve at runtime via /api/tags?q=<name>.
        private val TOP_TAGS = listOf(
            "Big Breasts",
            "Sole Female",
            "Sole Male",
            "Group",
            "Anal",
            "Nakadashi",
            "Blowjob",
            "Stockings",
            "Schoolgirl Uniform",
            "Glasses",
            "Full Color",
            "Yaoi",
            "Mosaic Censorship",
            "Rape",
            "Ahegao",
            "Milf",
            "Bondage",
            "Incest",
            "Dark Skin",
            "Males Only",
            "Multi-Work Series",
            "X-Ray",
            "Paizuri",
            "Netorare",
            "Futanari",
            "Sex Toys",
            "Double Penetration",
            "Defloration",
            "Tankoubon",
            "Ffm Threesome",
            "Yuri",
            "Swimsuit",
            "Twintails",
            "Femdom",
            "Big Penis",
            "Impregnation",
            "Ponytail",
            "Cheating",
            "Hairy",
            "Dilf",
            "Collar",
            "Full Censorship",
            "Big Ass",
            "Kemonomimi",
            "Anal Intercourse",
            "Muscle",
            "Kissing",
            "Pantyhose",
            "Bbm",
            "Sister",
            "Tentacles",
            "Masturbation",
            "Bikini",
            "Mind Control",
            "xxx comics",
            "porn comicis",
            "comics porn",
            "comic hentai",
            "sex comics",
            "hdporncomic",
        )

        // Module lang -> hentaihand.com language ids, from the
        // upstream Keiyoushi factory mapping (28 Dec 2026).
        // "all" has no entry on purpose (no language filter).
        private val LANGUAGE_IDS = mapOf(
            "ja" to listOf(3, 29),
            "en" to listOf(2, 27),
            "zh" to listOf(1, 50),
            "bg" to listOf(4),
            "ceb" to listOf(5, 44),
            "other" to listOf(6),
            "tl" to listOf(7, 55),
            "ar" to listOf(8, 49),
            "el" to listOf(9),
            "sr" to listOf(10),
            "jv" to listOf(11, 51),
            "uk" to listOf(12, 46),
            "tr" to listOf(13, 41),
            "fi" to listOf(14, 54),
            "la" to listOf(15),
            "mn" to listOf(16),
            "eo" to listOf(17, 47),
            "sk" to listOf(18),
            "cs" to listOf(19, 52),
            "ko" to listOf(30, 39),
            "ru" to listOf(31),
            "it" to listOf(32),
            "es" to listOf(33, 37),
            "pt-BR" to listOf(34),
            "th" to listOf(35, 40),
            "fr" to listOf(36),
            "id" to listOf(38),
            "vi" to listOf(42),
            "de" to listOf(43),
            "pl" to listOf(45),
            "hu" to listOf(48),
            "nl" to listOf(53),
            "hi" to listOf(56),
        )

        // Module lang -> names to look up on /api/languages
        // when the hardcoded ids above return an empty list.
        private val LANGUAGE_SEARCH_TERMS = mapOf(
            "ja" to listOf("japanese"),
            "en" to listOf("english"),
            "zh" to listOf("chinese"),
            "bg" to listOf("bulgarian"),
            "ceb" to listOf("cebuano"),
            "other" to listOf("other"),
            "tl" to listOf("tagalog", "filipino"),
            "ar" to listOf("arabic"),
            "el" to listOf("greek"),
            "sr" to listOf("serbian"),
            "jv" to listOf("javanese"),
            "uk" to listOf("ukrainian"),
            "tr" to listOf("turkish"),
            "fi" to listOf("finnish"),
            "la" to listOf("latin"),
            "mn" to listOf("mongolian"),
            "eo" to listOf("esperanto"),
            "sk" to listOf("slovak"),
            "cs" to listOf("czech"),
            "ko" to listOf("korean"),
            "ru" to listOf("russian"),
            "it" to listOf("italian"),
            "es" to listOf("spanish"),
            "pt-BR" to listOf("portuguese"),
            "th" to listOf("thai"),
            "fr" to listOf("french"),
            "id" to listOf("indonesian", "bahasa indonesia", "indonesia"),
            "vi" to listOf("vietnamese"),
            "de" to listOf("german"),
            "pl" to listOf("polish"),
            "hu" to listOf("hungarian"),
            "nl" to listOf("dutch"),
            "hi" to listOf("hindi"),
        )
    }
}
