package eu.kanade.tachiyomi.multisrc.genericen

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList

/**
 * Filters for the generic English engine.
 *
 * Deliberately minimal: genre/status/type values are site-specific on
 * every theme family this engine covers (Madara genre slugs, MangaThemesia
 * numeric term IDs, custom-site query params), and a filter that silently
 * does nothing -- or worse, filters wrong -- is worse than no filter.
 * Only Sort is offered; it is honoured when the search query is blank
 * (the Browse tab), by running the matching listing strategies.
 * A non-blank query always goes through the site's own search.
 */
internal class SortFilter : Filter.Select<String>(
    "Sort",
    arrayOf("Popular", "Latest", "A-Z"),
    0, // Popular
) {
    val value: String get() = arrayOf("popular", "latest", "az")[state]
}

internal fun genericEnFilters(): FilterList = FilterList(
    SortFilter(),
)
