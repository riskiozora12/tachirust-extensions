"""Audit AE P3 parser regressions (29 Dec 2026), string-seam style."""
import os, unittest
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
def read(lib, name):
    with open(os.path.join(ROOT, "lib-multisrc", lib, "src/main/kotlin/eu/kanade/tachiyomi/multisrc", lib, name), encoding="utf-8") as f:
        return f.read()
class P3Test(unittest.TestCase):
    def test_hasnext_exact_page(self):  # MED-1
        for lib, name in [("eggporncomics","EggporncomicsSource.kt"),
                          ("eahentai","EaHentaiSource.kt"),
                          ("artlapsa","ArtLapsaSource.kt"),
                          ("inkwell","InkwellSource.kt")]:
            src = read(lib, name)
            self.assertNotIn("page=${page + 1}", src, lib)
            self.assertIn("mangas.isNotEmpty() && hasNext", src, lib)
    def test_genre_filter_present(self):  # MED-6
        # FlameComics checklist multi 31 Dec 2026: GenreGroup
        # CheckBox AND client menggantikan selectedGenre satu.
        self.assertIn("GenreGroup", read("flamecomics", "FlameComicsSource.kt"))
        # DoujinIoJ18 checklist multi 31 Dec 2026: GenreGroup
        # CheckBox tags array AND menggantikan selectedGenre.
        self.assertIn("GenreGroup", read("doujinioj18", "DoujinIoJ18Source.kt"))
        # Fropi checklist multi 31 Dec 2026: GenreGroup
        # CheckBox AND client menggantikan selectedGenre.
        self.assertIn("GenreGroup", read("fropi", "FropiSource.kt"))
        # HentaiHand checklist multi 31 Dec 2026: GenreGroup
        # CheckBox top-60 tag OR menggantikan selectedGenre.
        self.assertIn("GenreGroup", read("hentaihand", "HentaiHandSource.kt"))
    def test_hentaihand_no_query_hijack(self):  # MED-6/7
        src = read("hentaihand", "HentaiHandSource.kt")
        self.assertNotIn("lookupExact(query)", src)
    def test_fropi_string_number_not_dropped(self):  # MED-5
        src = read("fropi", "FropiSource.kt")
        self.assertNotIn("if (number < 0) continue", src)
    def test_chapters_sorted(self):  # MED-3
        for lib, name in [("inkwell","InkwellSource.kt"),
                          ("bbato","BbatoSource.kt"),
                          ("flamecomics","FlameComicsSource.kt"),
                          ("decadencescans","DecadenceScansSource.kt")]:
            self.assertIn("sortedByDescending", read(lib, name), lib)
if __name__ == "__main__":
    unittest.main()
