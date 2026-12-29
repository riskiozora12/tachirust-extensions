"""Audit AE generic-engine regressions (29 Dec 2026). String-seam tests
in the repo's existing style: each needle is the fix, each banned
pattern is the audited bug."""
import os, unittest

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def read(rel):
    with open(os.path.join(ROOT, rel), encoding="utf-8") as f:
        return f.read()


GE = ("lib-multisrc/genericen/src/main/kotlin/eu/kanade/tachiyomi/"
      "multisrc/genericen/GenericEnSource.kt")
MT = ("lib-multisrc/mangathemesia/src/main/kotlin/eu/kanade/tachiyomi/"
      "multisrc/mangathemesia/MangaThemesiaSource.kt")
ZEIST = ("lib-multisrc/zeistmanga/src/main/kotlin/eu/kanade/tachiyomi/"
         "multisrc/zeistmanga/ZeistMangaSource.kt")
ZM = ("lib-multisrc/zmanga/src/main/kotlin/eu/kanade/tachiyomi/"
      "multisrc/zmanga/ZMangaSource.kt")
ARSIP = ("lib-multisrc/arsipbab/src/main/kotlin/eu/kanade/tachiyomi/"
         "multisrc/arsipbab/ArsipBabSource.kt")


class GenericEnTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.src = read(GE)

    def test_accept_language_follows_lang(self):  # A6-06
        self.assertIn("acceptLanguage()", self.src)
        self.assertNotIn('.set("Accept-Language", "en-US,en;q=0.9")', self.src)

    def test_basepath_no_double_prefix(self):  # A6-05
        self.assertIn("basePath", self.src)
        self.assertIn("absoluteUrl", self.src)

    def test_search_relevance_and_cache_reset(self):  # C3-13/D6-2
        self.assertIn("queryTokens", self.src)
        self.assertIn("onWinner(-1)", self.src)

    def test_dedupe_normalized_anchor_cap(self):  # GE-3
        self.assertIn("normalizeUrlKey", self.src)
        self.assertIn("byUrl.size >= 1000", self.src)

    def test_status_word_boundary_plural_labels(self):  # A6-09
        self.assertIn('"authors" -> "author"', self.src)
        self.assertIn('t.startsWith("belum")', self.src)

    def test_chapter_merge_slug_boundary(self):  # A6-08
        self.assertIn('seg.startsWith("$slug-chapter"', self.src)
        self.assertNotIn("it.url.contains(slug, ignoreCase = true)", self.src)

    def test_reader_largest_candidate(self):  # A6-07
        self.assertIn("knownImages.size >= 3", self.src)
        self.assertIn("distinctConsecutive", self.src)

    def test_date_strict_quantized(self):  # DATE-1/2
        self.assertIn("isLenient = false", self.src)
        self.assertIn("dayStart", self.src)

    def test_srcset_width_descriptor(self):  # A6-20
        self.assertIn("srcsetUrl", self.src)


class HostlockTest(unittest.TestCase):
    def test_challenge_on_403_503(self):  # G-01
        src = read("lib-multisrc/hostlock/src/main/kotlin/eu/kanade/"
                   "tachiyomi/multisrc/hostlock/HttpRetry.kt")
        self.assertIn("peekBody", src)
        self.assertIn("Cloudflare challenge", src)

    def test_naisho_cache_bounded(self):  # G-07
        src = read("lib-multisrc/naisho/src/main/kotlin/eu/kanade/"
                   "tachiyomi/multisrc/naisho/NaishoSource.kt")
        self.assertIn("removeEldestEntry", src)


if __name__ == "__main__":
    unittest.main()
