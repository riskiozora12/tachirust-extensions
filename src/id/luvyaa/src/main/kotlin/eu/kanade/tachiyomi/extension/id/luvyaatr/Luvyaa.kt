package eu.kanade.tachiyomi.extension.id.luvyaatr

import eu.kanade.tachiyomi.multisrc.hostlock.optText

import android.util.Base64
import eu.kanade.tachiyomi.multisrc.mangathemesia.MangaThemesiaSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.io.IOException

/**
 * Luvyaa: Indonesian MIXED MangaThemesia source with an encrypted reader
 * config (#lv-rc data-p/data-s, reversed-base64 + XOR, same scheme the
 * site's own reader JS uses). Cloudflare-challenged from the build VM
 * 27 Dec 2026 (web exists; user tests on phone). Premium/early-access
 * chapters stay locked server-side and error honestly. Own extension +
 * site logo icon.
 */
class Luvyaa : MangaThemesiaSource("Luvyaa", "https://v6.luvyaa.co") {

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        if (query.isBlank()) return super.getSearchManga(page, query, filters)
        // This site's search form is /?s=<query> (no post_type), paged /page/N/.
        val builder = "$baseUrl/".toHttpUrl().newBuilder()
        if (page > 1) builder.addPathSegments("page/$page")
        builder.addQueryParameter("s", query)
        return fetchMangaPage(builder.build().toString(), page, emptyIsError = false)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter)
        val doc = fetchDocument(url)
        val reader = doc.selectFirst("#lv-rc")
            ?: return super.getPageList(chapter)
        val payload = reader.attr("data-p")
        val key = reader.attr("data-s")
        if (payload.isBlank() || key.isBlank()) {
            throw IOException("Reader terenkripsi tidak lengkap / encrypted reader config missing — $url")
        }
        val json = try {
            JSONObject(decryptConfig(payload, key))
        } catch (e: Exception) {
            throw IOException("Gagal dekripsi reader / reader decrypt failed — $url", e)
        }
        val sources = json.optJSONArray("sources")
        val images = mutableListOf<String>()
        if (sources != null) {
            for (i in 0 until sources.length()) {
                val arr = sources.optJSONObject(i)?.optJSONArray("images") ?: continue
                for (j in 0 until arr.length()) {
                    arr.optText(j).orEmpty().trim().takeIf { it.startsWith("http") }?.let { images += it }
                }
                if (images.isNotEmpty()) break
            }
        }
        if (images.isEmpty()) {
            throw IOException("Tidak ada halaman gambar / no page images (chapter terkunci?) — $url")
        }
        return images.distinct().mapIndexed { index, imageUrl -> Page(index, url, imageUrl) }
    }

    private fun decryptConfig(payload: String, key: String): String {
        val data = Base64.decode(payload.reversed(), Base64.DEFAULT)
        val keyBytes = Base64.decode(key.reversed(), Base64.DEFAULT)
        if (keyBytes.isNotEmpty()) {
            for (i in data.indices) {
                data[i] = (data[i].toInt() xor keyBytes[i % keyBytes.size].toInt()).toByte()
            }
        }
        for (i in data.indices) {
            data[i] = (data[i].toInt() xor ((i * 31) and 0xFF)).toByte()
        }
        return data.decodeToString()
    }
}
