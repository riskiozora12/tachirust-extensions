"""Audit AE Indonesia parser regressions (29 Dec 2026), string-seam."""
import glob
import os
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def read(slug):
    paths = glob.glob(os.path.join(ROOT, "src/id", slug, "**/*.kt"), recursive=True)
    assert paths, slug
    with open(paths[0], encoding="utf-8") as f:
        return f.read()


class IndonesiaTest(unittest.TestCase):
    def test_mirrorkomik_paging_and_chapter_decimal(self):  # P11-201/216
        src = read("mirrorkomik")
        self.assertIn("/page/$page", src)
        self.assertIn(r"chapter-(\\d+)-(\\d+)", src)
        self.assertIn("MangasPage(mangas, hasNext)", src)

    def test_query_plus_genre_not_dropped(self):  # EXT-9.4/P11-210
        for slug in ["areakomik", "komikdoujin", "bacakomik",
                     "manhwaindo", "mirrorkomik", "softkomik",
                     "pixhentai", "ryukomik", "thrivemoe"]:
            self.assertIn("manga.title.contains(query", read(slug), slug)

        self.assertIn("it.title.contains(query", read("komikindoid"))
        self.assertIn("it.title.contains(query", read("komikucom"))
        self.assertIn("it.title.contains(query", read("comicaso"))

    def test_extra_genres_and_exclude_collected(self):  # EXT-9.8/P7-112
        for slug in ["hentaicrot", "holotoon", "ikiru", "roseveil",
                     "shinigami", "ryukomik", "siikomik", "soulscans",
                     "themanga", "thrivemoe", "kombatch", "sektedoujin",
                     "wurmz", "yukomik", "softkomik", "pixhentai"]:
            src = read(slug)
            self.assertIn("STATE_EXCLUDE", src, slug)
            self.assertTrue(
                "included.drop(1)" in src or "extraGenres" in src, slug)

    def test_genre_not_type(self):  # P7-114
        self.assertNotIn('taxonomyNames(item, "Format")', read("shinigami"))
        self.assertNotIn("comic_subtype", read("roseveil").split("created.genre")[1][:200])
        self.assertNotIn('selectFirst("span.type-badge")', read("wurmz"))
        self.assertNotIn("substringBefore('/')", read("yukomik").split("created.genre")[1][:200])
        self.assertNotIn('genreChips(item.optText("genres"), item.optText("type"))',
                         read("kombatch"))

    def test_popular_distinct(self):  # EXT-9.3
        self.assertIn("Populer Hari Ini", read("softkomik"))
        self.assertIn("comment_count", read("komiknextgonline"))
        self.assertIn("orderby=comment_count", read("hentaicrot"))

    def test_filters_and_dates(self):  # EXT-9.5/9.6
        self.assertIn("GenreFilter", read("bacakomikpics"))
        self.assertIn("GenreFilter", read("komikzoid"))
        self.assertIn("parseChapterDate", read("komikzoid"))
        self.assertIn("parseChapterDate", read("komikindoid"))

    def test_riztranslation_all_pages(self):  # P7-105
        self.assertIn("apiPage <= 50", read("riztranslation"))

    def test_status_not_all_completed(self):  # EXT-9.10
        self.assertNotIn("SManga.COMPLETED", read("pixhentai"))
        self.assertNotIn('"Komik Anak"', read("komiknextgonline"))


if __name__ == "__main__":
    unittest.main()
