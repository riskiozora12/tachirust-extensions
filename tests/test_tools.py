import json, os, sys, tempfile, unittest
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from tools.common import apk_name, find_extensions, source_id
from tools.generate_index import build
from tools.validate import validate

class ToolsTest(unittest.TestCase):
    def test_source_id_stable_and_positive(self):
        self.assertEqual(source_id("MangaDex", "en"), source_id("mangadex", "en"))
        self.assertGreater(source_id("MangaDex", "en"), 0)
        self.assertNotEqual(source_id("MangaDex", "en"), source_id("MangaDex", "id"))

    def test_repo_validates(self):
        self.assertEqual(validate(), [])

    def test_mangadex_single_user_agent(self):
        # Regression 27 Dec 2026: add("User-Agent") sent two UA headers
        # (host browser UA + ours) and MangaDex replied 400, so Terbaru
        # and Jelajahi showed "Hasil tidak ditemukan". Must stay set().
        root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
        src = open(os.path.join(
            root, "lib-multisrc/mangadex/src/main/kotlin/eu/kanade/"
                  "tachiyomi/multisrc/mangadex/MangaDexSource.kt")).read()
        self.assertIn('.set("User-Agent"', src)
        self.assertNotIn('.add("User-Agent"', src)

    def test_only_en_and_id(self):
        self.assertEqual({m["lang"] for m in find_extensions()}, {"en", "id"})

    def test_generate_index(self):
        with tempfile.TemporaryDirectory() as td:
            apk_dir, out = os.path.join(td, "apks"), os.path.join(td, "repo")
            os.makedirs(apk_dir)
            for m in find_extensions():
                open(os.path.join(apk_dir, apk_name(m)), "wb").write(b"PK fake")
            self.assertEqual(build(apk_dir, out, "ab" * 32), 2)
            store = json.load(open(os.path.join(out, "index.json")))
            self.assertEqual(len(store["extensionList"]["extensions"]), 2)
            legacy = json.load(open(os.path.join(out, "index.min.json")))
            self.assertEqual({e["lang"] for e in legacy}, {"en", "id"})
            self.assertTrue(os.path.isfile(os.path.join(out, "repo.json")))

if __name__ == "__main__":
    unittest.main()
