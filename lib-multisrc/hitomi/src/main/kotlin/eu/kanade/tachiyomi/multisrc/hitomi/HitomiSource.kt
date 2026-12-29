package eu.kanade.tachiyomi.multisrc.hitomi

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
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import okhttp3.Headers
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.IOException
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Hitomi (https://hitomi.la) dedicated parser, 28 Dec 2026.
 *
 * The all-languages batch pointed every language module at the
 * generic engine, which probes Madara/MangaThemesia URLs, so
 * Terbaru showed "no titles parsed", last error HTTP 403 on the
 * probed series archive (user screenshot 28 Dec 2026). Hitomi is
 * a JS gallery site; verified live the same day (impit_tls +
 * phone proxy for light checks):
 *  - Lists are .nozomi files on ltn.gold-usergeneratedcontent.net:
 *    big-endian int32 gallery ids, Range-paged 25/page exactly
 *    like galleryblock.js. Latest = index-<language>.nozomi,
 *    Popular = popular/today-<language>.nozomi (206 verified,
 *    incl. index-all / index-indonesian).
 *  - Each id's card is galleryblock/<id>.html: h1.lillie a title
 *    + href /<type>/<slug>-<language>-<id>.html, cover
 *    img.lazyload data-src //tn.../webpbigtn/<c>/<cc>/<hash>.webp.
 *  - Detail/reader data is galleries/<id>.js
 *    (var galleryinfo = {...files:[{name,hash,hasavif}]}).
 *  - Reader image URLs follow common.js url_from_hash +
 *    subdomain_from_url with gg.js fetched at runtime (gg.b and
 *    the gg.m case set rotate): webp on w<1+m>, avif on a<1+m>,
 *    original on <1+m>, path <gg.b><s(hash)>/<hash>.<ext> where
 *    s(hash) = int(hash[-1]+hash[-3..-2], 16). A constructed
 *    webp URL verified HTTP 200 image/webp.
 *  - Search is tag-based (the site's own search is a B-tree
 *    index): each term resolves to a nozomi file
 *    tag/female:<term>-<language>.nozomi (206 verified) with
 *    male:/tag/artist/series/character/group fallbacks, terms
 *    intersected. Prefixes female:/male:/artist:/series:/
 *    character:/group:/type: are honoured. No match is an
 *    honest error, never invented titles.
 * No desktop UA override: the app/WebView mobile UA stays.
 * versionId = 2, host-locked, own icon per module.
 */
abstract class HitomiSource(
    override val lang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "Hitomi"
    override val baseUrl = "https://hitomi.la"
    override val supportsLatest = true
    override val versionId = 2

    private val languageName: String = LANGUAGE_NAMES[lang] ?: "all"

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    // Genre checkbox (29 Dec 2026): filter was a bare text box.
    // Tag nozomi verified live: tag/female:big breasts-indonesian
    // .nozomi HTTP 200 via impit + phone proxy.
    private class GenreCheck(name: String) : Filter.TriState(name)

    private class GenreFilter : Filter.Group<GenreCheck>(
        "Genre / Tag",
        GENRE_TAGS.map { GenreCheck(it) },
    )

    private class TypeFilter : Filter.Select<String>(
        "Tipe", arrayOf("Semua", "Doujinshi", "Manga", "Artist CG", "Game CG", "Imageset"),
    ) {
        val value: String
            get() = arrayOf("", "type:doujinshi", "type:manga", "type:artist_cg", "type:game_cg", "type:imageset")[state]
    }

    private class SortFilter : Filter.Select<String>(
        "Sort", arrayOf("Terbaru", "Populer"),
    )

    override fun getFilterList(): FilterList =
        FilterList(SortFilter(), TypeFilter(), GenreFilter())

    override suspend fun getPopularManga(page: Int): MangasPage =
        nozomiPage("popular/today-$languageName.nozomi", page, fallbackToLatest = true)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        nozomiPage("index-$languageName.nozomi", page)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val checks = filters.filterIsInstance<GenreFilter>()
            .firstOrNull()?.state.orEmpty()
        val includeTags = checks
            .filter { it.state == Filter.TriState.STATE_INCLUDE }
            .map { "female:" + it.name.replace(' ', '_') }
        val excludeTags = checks
            .filter { it.state == Filter.TriState.STATE_EXCLUDE }
            .map { "female:" + it.name.replace(' ', '_') }
        val typeTerm = filters.filterIsInstance<TypeFilter>()
            .firstOrNull()?.value.orEmpty()
        val popular = filters.filterIsInstance<SortFilter>()
            .firstOrNull()?.state == 1
        val terms = query.trim().lowercase()
            .split(Regex("\\s+")).filter { it.isNotBlank() } + includeTags +
            listOfNotNull(typeTerm.ifBlank { null })
        if (terms.isEmpty() && excludeTags.isEmpty()) {
            return if (popular) getPopularManga(page) else getLatestUpdates(page)
        }
        val paths = terms.map { term ->
            resolveTermPath(term)
                ?: throw IOException(
                    "Tidak ada hasil / no results — $name: \"$term\" " +
                        "(pencarian Hitomi berbasis tag, coba kata tag " +
                        "mis. female:maid / artist:<nama>)",
                )
        }
        if (paths.size == 1 && excludeTags.isEmpty()) {
            return nozomiPage(paths[0], page)
        }
        // Intersect term id sets, newest (largest id) first.
        var ids: List<Int>? = null
        for (path in paths) {
            val termIds = fetchNozomiIds(path, null)
            ids = if (ids == null) {
                termIds
            } else {
                val keep = termIds.toHashSet()
                ids.filter { it in keep }
            }
            if (ids.isEmpty()) break
        }
        if (ids == null) {
            // Exclude-only: start from the language index. Refuse
            // the all-language index (huge) honestly.
            if (languageName == "all") {
                throw IOException(
                    "Pilih minimal satu genre include / pick at " +
                        "least one included genre — $name",
                )
            }
            ids = fetchNozomiIds("index-$languageName.nozomi", null)
        }
        var all = ids.sortedDescending()
        for (term in excludeTags) {
            val path = resolveTermPath(term) ?: continue
            val drop = fetchNozomiIds(path, null).toHashSet()
            all = all.filter { it !in drop }
        }
        if (all.isEmpty()) {
            if (page == 1) {
                throw IOException("Tidak ada hasil / no results — $name: $query")
            }
            return MangasPage(emptyList(), false)
        }
        val slice = all.drop((page - 1) * PAGE_SIZE).take(PAGE_SIZE)
        return MangasPage(fetchCards(slice), all.size > page * PAGE_SIZE)
    }

    /** First nozomi path that exists for a search term, or null. */
    private suspend fun resolveTermPath(term: String): String? {
        val clean = term.replace('_', ' ')
        val candidates = if (':' in clean) {
            val (area, value) = clean.split(':', limit = 2)
            // female:/male: live under tag/ (tag/female:maid-...,
            // verified 206; female/maid-... is 404, 29 Dec 2026).
            if (area == "female" || area == "male") {
                listOf("tag/$area:${encodeTerm(value)}-$languageName.nozomi")
            } else {
                listOf("$area/${encodeTerm(value)}-$languageName.nozomi")
            }
        } else {
            listOf(
                "tag/female:${encodeTerm(clean)}-$languageName.nozomi",
                "tag/male:${encodeTerm(clean)}-$languageName.nozomi",
                "tag/${encodeTerm(clean)}-$languageName.nozomi",
                "artist/${encodeTerm(clean)}-$languageName.nozomi",
                "series/${encodeTerm(clean)}-$languageName.nozomi",
                "character/${encodeTerm(clean)}-$languageName.nozomi",
                "group/${encodeTerm(clean)}-$languageName.nozomi",
            )
        }
        for (path in candidates) {
            // Probe existence with a 4-byte range request.
            val exists = try {
                fetchNozomiIds(path, 0..3).isNotEmpty()
            } catch (e: IOException) {
                if (e.message?.contains("HTTP 404") == true) false else throw e
            }
            if (exists) return path
        }
        return null
    }

    private fun encodeTerm(term: String): String =
        URLEncoder.encode(term, "UTF-8").replace("+", "%20")

    private suspend fun nozomiPage(
        path: String,
        page: Int,
        fallbackToLatest: Boolean = false,
    ): MangasPage {
        val start = (page - 1) * PAGE_SIZE * 4
        val end = start + PAGE_SIZE * 4 - 1
        val (ids, totalBytes) = try {
            fetchNozomi(path, start..end)
        } catch (e: IOException) {
            if (fallbackToLatest && e.message?.contains("HTTP 404") == true) {
                return getLatestUpdates(page)
            }
            throw e
        }
        if (ids.isEmpty()) {
            if (page == 1) throw IOException("Daftar kosong / empty list — $name: $path")
            return MangasPage(emptyList(), false)
        }
        val hasNext = totalBytes?.let { it > end + 1 } ?: (ids.size == PAGE_SIZE)
        return MangasPage(fetchCards(ids), hasNext)
    }

    private suspend fun fetchNozomiIds(path: String, range: IntRange?): List<Int> =
        fetchNozomi(path, range).first

    /** Returns ids + total file size from Content-Range when ranged. */
    private suspend fun fetchNozomi(
        path: String,
        range: IntRange?,
    ): Pair<List<Int>, Long?> {
        val requestHeaders = if (range != null) {
            headers.newBuilder()
                .set("Range", "bytes=${range.first}-${range.last}")
                .build()
        } else {
            headers
        }
        return client.newCall(GET("$LTN/$path", requestHeaders))
            .awaitSuccessRetry().use { response ->
                val bytes = response.body.bytes()
                val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
                val ids = (0 until bytes.size / 4).map { buffer.getInt(it * 4) }
                val total = response.header("Content-Range")
                    ?.substringAfter('/', "")?.toLongOrNull()
                ids to total
            }
    }

    private suspend fun fetchCards(ids: List<Int>): List<SManga> = coroutineScope {
        ids.chunked(5).flatMap { chunk ->
            chunk.map { id -> async { fetchCard(id) } }.map { it.await() }
        }.filterNotNull()
    }

    private suspend fun fetchCard(id: Int): SManga? {
        val html = try {
            fetchText("$LTN/galleryblock/$id.html")
        } catch (e: IOException) {
            if (e.message?.contains("HTTP 404") == true) return null
            throw e
        }
        val doc = Jsoup.parse(html, baseUrl)
        val link = doc.selectFirst("h1.lillie a[href]")
            ?: doc.selectFirst("a.lillie[href]")
            ?: return null
        val title = link.text().trim().takeIf { it.isNotBlank() } ?: return null
        return SManga.create().also { manga ->
            manga.title = title
            manga.url = link.attr("href").let {
                if (it.startsWith("/")) it else "/$it"
            }
            manga.thumbnail_url = doc.selectFirst("img.lazyload")
                ?.attr("data-src")?.let { absoluteUrl(it) }
        }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val info = fetchGalleryInfo(manga.url)
        val files = info.optJSONArray("files") ?: JSONArray()
        val details = if (fetchDetails) {
            SManga.create().also { created ->
                created.url = manga.url
                created.title = info.optText("title")
                    ?: manga.title
                created.thumbnail_url = files.optJSONObject(0)
                    ?.optText("hash")?.takeIf { it.length >= 3 }
                    ?.let { thumbnailUrl(it) } ?: manga.thumbnail_url
                created.author = names(info, "artists") ?: names(info, "groups")
                created.artist = names(info, "artists")
                created.genre = listOfNotNull(
                    info.optText("type"),
                    names(info, "parodys"),
                    names(info, "characters"),
                    tagNames(info),
                ).joinToString().takeIf { it.isNotBlank() }
                created.description = listOfNotNull(
                    info.optText("language_localname"),
                    "${files.length()} pages",
                    info.optText("date"),
                ).joinToString(" • ")
                created.status = SManga.COMPLETED
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url
                    chapter.name = "Gallery (${files.length()} pages)"
                    chapter.chapter_number = 1f
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val info = fetchGalleryInfo(chapter.url)
        val files = info.optJSONArray("files") ?: JSONArray()
        if (files.length() == 0) {
            throw IOException("Tidak ada halaman gambar / no page images — ${chapter.url}")
        }
        val gg = fetchGg()
        return (0 until files.length()).mapNotNull { i ->
            val file = files.optJSONObject(i) ?: return@mapNotNull null
            val hash = file.optText("hash")?.takeIf { it.length >= 3 }
                ?: return@mapNotNull null
            Page(i, baseUrl + chapter.url, imageUrl(file, hash, gg))
        }.also {
            if (it.isEmpty()) {
                throw IOException(
                    "Tidak ada halaman gambar / no page images — ${chapter.url}",
                )
            }
        }
    }

    /** common.js url_from_hash + subdomain_from_url, gg.js live. */
    private fun imageUrl(file: JSONObject, hash: String, gg: Gg): String {
        val g = (hash.takeLast(1) + hash.substring(hash.length - 3, hash.length - 1))
            .toInt(16)
        // gg.js gg.m(g): o defaults to 1, the case set sets o = 0;
        // subdomain is 1 + o, so case hashes live on w1/a1/1 and
        // the rest on w2/a2/2. Inverting this 404s every page
        // (user screenshot 29 Dec 2026, Hitomi ID reader 2/26:
        // w2.../987/<hash>.webp 404, w1 same path 206).
        val sub = if (g in gg.cases) 1 else 2
        val path = "${gg.b}$g/$hash"
        return when {
            // Absent haswebp = webp always generated (verified 200).
            !file.has("haswebp") || file.optInt("haswebp") == 1 ->
                "https://w$sub.$DOMAIN2/$path.webp"
            file.optInt("hasavif") == 1 ->
                "https://a$sub.$DOMAIN2/$path.avif"
            else -> {
                val ext = file.optText("name")?.substringAfterLast('.', "jpg") ?: "jpg"
                "https://$sub.$DOMAIN2/$path.$ext"
            }
        }
    }

    private fun thumbnailUrl(hash: String): String =
        "https://tn.$DOMAIN2/webpbigtn/${hash.takeLast(1)}/" +
            "${hash.substring(hash.length - 3, hash.length - 1)}/$hash.webp"

    private data class Gg(val b: String, val cases: Set<Int>)

    private suspend fun fetchGg(): Gg {
        val now = System.currentTimeMillis()
        cachedGg?.takeIf { now - it.second < 3_600_000 }?.let { return it.first }
        val js = fetchText("$LTN/gg.js")
        val b = Regex("""b:\s*'([^']+)'""").find(js)?.groupValues?.get(1)
            ?: throw IOException("gg.js tidak terbaca / unreadable — $name")
        val cases = Regex("""case\s+(\d+):""").findAll(js)
            .map { it.groupValues[1].toInt() }.toSet()
        return Gg(b, cases).also { cachedGg = it to now }
    }

    private suspend fun fetchGalleryInfo(url: String): JSONObject {
        val id = ID_REGEX.find(url)?.groupValues?.get(1)
            ?: throw IOException("ID galeri tidak ditemukan / no gallery id — $url")
        val js = fetchText("$LTN/galleries/$id.js")
        val json = js.substringAfter('{', "").let { "{$it" }
            .substringBeforeLast('}') + "}"
        return try {
            JSONObject(json)
        } catch (e: Exception) {
            throw IOException("Data galeri rusak / bad gallery data — $url", e)
        }
    }

    private fun names(info: JSONObject, key: String): String? {
        val array = info.optJSONArray(key) ?: return null
        return (0 until array.length()).mapNotNull { i ->
            array.optJSONObject(i)?.let {
                it.optText(key.dropLast(1))
                    ?: it.optText("name")
            }
        }.joinToString().takeIf { it.isNotBlank() }
    }

    private fun tagNames(info: JSONObject): String? {
        val array = info.optJSONArray("tags") ?: return null
        return (0 until array.length()).mapNotNull { i ->
            array.optJSONObject(i)?.optText("tag")
        }.joinToString().takeIf { it.isNotBlank() }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url

    private fun absoluteUrl(url: String): String? = when {
        url.startsWith("http") -> url
        url.startsWith("//") -> "https:$url"
        url.startsWith("/") -> baseUrl + url
        else -> null
    }

    private suspend fun fetchText(url: String): String =
        client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }

    companion object {
        val GENRE_TAGS = listOf("big breasts", "sole female", "blowjob", "nakadashi", "ahegao", "anal", "paizuri", "milf", "incest", "rape", "cheating", "netorare", "schoolgirl uniform", "maid", "nun", "nurse", "teacher", "mother", "sister", "daughter", "glasses", "stockings", "pantyhose", "swimsuit", "bikini", "lingerie", "apron", "kimono", "chinese dress", "bunny girl", "catgirl", "elf", "demon girl", "succubus", "futanari", "pregnant", "lactation", "bondage", "femdom", "footjob", "handjob", "fingering", "masturbation", "toys", "exhibitionism", "blackmail", "mind control", "corruption", "defloration", "group", "yuri", "big ass", "big nipples", "dark skin", "tanlines", "sweat", "smell", "facesitting", "cunnilingus", "deepthroat", "bukkake", "group sex")
        private const val DOMAIN2 = "gold-usergeneratedcontent.net"
        private const val LTN = "https://ltn.$DOMAIN2"
        private const val PAGE_SIZE = 25
        private val ID_REGEX = Regex("""-(\d+)\.html""")

        @Volatile
        private var cachedGg: Pair<Gg, Long>? = null

        // Module lang -> hitomi.la language name (language_support.js,
        // verified live 28 Dec 2026).
        private val LANGUAGE_NAMES = mapOf(
            "all" to "all",
            "ar" to "arabic",
            "ca" to "catalan",
            "ceb" to "cebuano",
            "cs" to "czech",
            "da" to "danish",
            "de" to "german",
            "en" to "english",
            "eo" to "esperanto",
            "es" to "spanish",
            "et" to "estonian",
            "fr" to "french",
            "hi" to "hindi",
            "hu" to "hungarian",
            "id" to "indonesian",
            "it" to "italian",
            "ja" to "japanese",
            "jv" to "javanese",
            "ko" to "korean",
            "pl" to "polish",
            "pt" to "portuguese",
            "ru" to "russian",
            "tr" to "turkish",
            "uk" to "ukrainian",
            "vi" to "vietnamese",
            "zh" to "chinese",
        )
    }
}
