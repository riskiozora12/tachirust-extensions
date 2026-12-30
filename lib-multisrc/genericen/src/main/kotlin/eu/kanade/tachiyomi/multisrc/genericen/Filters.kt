package eu.kanade.tachiyomi.multisrc.genericen

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList

/**
 * Filters for the generic English engine.
 *
 * Gelombang 4 (30 Dec 2026, koreksi user: "filternya kaya sama
 * semua yg english, genrenya gak sesuai web"): the old standard
 * ~100-slug genre list shown identically on every site is GONE.
 * Genre options now come from the site itself -- genre links /
 * filter-form values harvested from its own pages (see
 * GenericEnSource.extractGenres / fetchSiteGenres), or a per-module
 * hardcoded real list (genreList) for sites where discovery cannot
 * see them. A site whose genres cannot be discovered shows no
 * invented genres: the Genre select holds only "Any" until the
 * site's own list loads.
 *
 * Genre values: "/path/" = exact genre archive href on the site,
 * "form:<slug>" = MangaThemesia filter-form value, anything else
 * = legacy slug resolved through genreRoute / standard archives.
 */
internal class SortFilter : Filter.Select<String>(
    "Sort",
    arrayOf("Popular", "Latest", "A-Z"),
    0,
) {
    val value: String get() = arrayOf("popular", "latest", "az")[state]
}

// Genre checklist multi-select (user absolute rule 31 Dec 2026:
// checklist, never single-choice dropdown). Include-only CheckBox:
// most themes have no server exclude. Multi consumption routes in
// GenericEnSource.filteredBrowse, proven per family 31 Dec 2026
// (Madara advanced genre[]+op=1 AND, Themesia/manganova genre[]
// AND, ?genre= repeat AND on kewn/mangapill).
internal class GenreCheck(name: String, val value: String) :
    Filter.CheckBox(name)

internal class GenreGroup(
    genres: List<Pair<String, String>>,
) : Filter.Group<GenreCheck>(
    "Genre",
    genres.map { GenreCheck(it.first, it.second) },
) {
    val values: List<String>
        get() = state.filter { it.state }.map { it.value }
}

internal class StatusFilter : Filter.Select<String>(
    "Status",
    arrayOf("Any", "Ongoing", "Completed", "Hiatus"),
    0,
) {
    val value: String? get() = arrayOf(null, "ongoing", "completed", "hiatus")[state]
}

internal class TypeFilter : Filter.Select<String>(
    "Type",
    arrayOf("Any", "Manga", "Manhwa", "Manhua", "Comic", "Novel"),
    0,
) {
    val value: String? get() =
        arrayOf(null, "manga", "manhwa", "manhua", "comic", "novel")[state]
}

internal fun genericEnFilters(
    genres: List<Pair<String, String>>?,
): FilterList {
    return if (genres.isNullOrEmpty()) {
        FilterList(
            SortFilter(),
            Filter.Header("Genre dimuat dari situs / loading site genres — tutup & buka lagi filter"),
            GenreGroup(emptyList()),
            StatusFilter(),
            TypeFilter(),
        )
    } else {
        FilterList(
            SortFilter(),
            GenreGroup(genres),
            StatusFilter(),
            TypeFilter(),
        )
    }
}
