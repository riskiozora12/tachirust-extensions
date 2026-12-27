package eu.kanade.tachiyomi.extension.id.mangacantr

import eu.kanade.tachiyomi.multisrc.mangathemesia.MangaThemesiaSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import java.util.Locale

/**
 * Manga Can: Indonesian MIXED MangaThemesia variant whose archive lives at
 * the site root (no /manga/ directory), search is /cari/<query>/<page>.html
 * and reader images are div.images img / img.ts-main-image (handled in the
 * shared parser). Cloudflare-challenged from the build VM 27 Dec 2026
 * (web exists; user tests on phone). Own extension + site logo icon.
 */
class MangaCan : MangaThemesiaSource("Manga Can", "https://mangacanblog.com", archivePath = "") {

    override val supportsLatest = false

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        if (query.isBlank()) return super.getSearchManga(page, query, filters)
        val slug = query.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), "-")
        return fetchMangaPage("$baseUrl/cari/$slug/$page.html", page, emptyIsError = false)
    }
}
