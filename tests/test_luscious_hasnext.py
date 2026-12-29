import json, os, unittest

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


class LusciousHasNextTest(unittest.TestCase):
    def test_luscious_latest_has_next_20261229(self):
        # Regression 29 Dec 2026 (random sample verification): the de
        # language list serves 29 cards/page, so hasNext=size>=30 was
        # always false and Terbaru stopped on page 1 even though the
        # site links page/2/ (29 distinct cards there too, verified
        # live via impit + phone proxy). hasNext must trust the
        # site's next-page link.
        with open(os.path.join(
                ROOT, "lib-multisrc/luscious/src/main/kotlin/eu/kanade/"
                      "tachiyomi/multisrc/luscious/LusciousSource.kt")) as f:
            src = f.read()
        self.assertIn('a[href*=\\"page/${page + 1}/\\"]', src)
        self.assertNotIn(
            "MangasPage(mangas, mangas.size >= PAGE_SIZE)", src)
        with open(os.path.join(
                ROOT, "src/de/luscious/extension.json")) as f:
            meta = json.load(f)
        self.assertGreaterEqual(meta["versionCode"], 3)


if __name__ == "__main__":
    unittest.main()
