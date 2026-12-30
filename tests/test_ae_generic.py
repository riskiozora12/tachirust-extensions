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


class MangaThemesiaTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.src = read(MT)

    def test_query_keeps_filters(self):  # P14-701
        self.assertIn("hasActiveFilter", self.src)

    def test_zero_chapters_keep_details(self):  # P14-702
        self.assertNotIn("Tidak ada chapter ditemukan", self.src)

    def test_status_pending_belum_tamat(self):  # P14-705
        self.assertIn("belum tamat", self.src)
        self.assertNotIn('text.contains("end", true)', self.src)

    def test_genre_cache_not_poisoned(self):  # P11-211
        self.assertIn("if (fetched.isNotEmpty()) genreValueCache = fetched", self.src)

    def test_dup_guard_ordered_per_key(self):  # P11-204
        self.assertIn("listingStates", self.src)
        self.assertNotIn("urls == lastListingUrls", self.src)

    def test_bab_number_and_srcset(self):  # P11-215/P14-703
        self.assertIn("|bab)", self.src)
        self.assertIn("widestSrcset", self.src)


class ZeistTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.src = read(ZEIST)

    def test_genre_series_and_labels(self):  # Z-1 + checklist 31 Dec 2026
        # Multi-genre checklist: all checked labels AND in feed path.
        self.assertIn("genres + listOfNotNull(", self.src)
        self.assertIn("Filter.Group<GenreCheck>", self.src)

    def test_total_missing_pages_on(self):  # Z-2/P14-708
        self.assertIn("raw >= PAGE_SIZE", self.src)
        self.assertIn("raw < FEED_PAGE_SIZE", self.src)

    def test_quoted_label_and_bab(self):  # P11-212/P11-215
        self.assertIn('label:\\"', self.src)
        self.assertIn("|bab)", self.src)


class ZMangaTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.src = read(ZM)

    def test_largest_candidates(self):  # ZM-1/P14-706
        self.assertIn("candidates.maxByOrNull { it.size }", self.src)
        self.assertIn("P14-706", self.src)

    def test_archive_end_not_error(self):  # P11-202
        self.assertNotIn("arsip genre", self.src)

    def test_belum_tamat(self):  # P14-705
        self.assertIn("Belum Tamat", self.src)


class ArsipBabTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.src = read(ARSIP)

    def test_hasnext_beyond_page(self):  # P7-104
        self.assertIn("linked > page", self.src)
        self.assertNotIn('href.contains("page=")', self.src)

    def test_date_upload_filled(self):  # P14-711
        self.assertIn("date_upload = parseChapterDate(label)", self.src)

    def test_genre_filter(self):  # P11-213
        self.assertIn("selectedGenre", self.src)


if __name__ == "__main__":
    unittest.main()
