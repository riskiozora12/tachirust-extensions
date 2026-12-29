"""Incremental publish planner tests (28 Dec 2026).

One fixed extension must rebuild only itself, not all 2,427.
"""
import json, os, sys, tempfile, unittest
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from tools.changed_modules import plan


def make_module(root, lang, slug, libs=()):
    d = os.path.join(root, "src", lang, slug)
    os.makedirs(d)
    with open(os.path.join(d, "extension.json"), "w") as f:
        json.dump({"name": slug, "slug": slug, "lang": lang,
                   "pkg": f"eu.kanade.tachiyomi.extension.{lang}.{slug}tr",
                   "versionCode": 1, "libVersion": "1.6",
                   "contentWarning": "NSFW", "sources": []}, f)
    deps = "\n".join(
        f'    implementation(project(":lib-multisrc:{lib}"))' for lib in libs)
    with open(os.path.join(d, "build.gradle.kts"), "w") as f:
        f.write("dependencies {\n" + deps + "\n}\n")


class PlanTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = self.tmp.name
        make_module(self.root, "en", "alpha", ["hostlock", "sharedlib"])
        make_module(self.root, "all", "alpha", ["hostlock", "sharedlib"])
        make_module(self.root, "en", "beta", ["hostlock"])
        make_module(self.root, "id", "gamma", ["hostlock"])

    def tearDown(self):
        self.tmp.cleanup()

    def test_one_module_changed_builds_only_it(self):
        p = plan(["src/en/alpha/src/main/kotlin/Alpha.kt",
                  "src/en/alpha/extension.json",
                  "settings.gradle.kts"], self.root)
        self.assertFalse(p["full"])
        self.assertEqual(p["modules"], [":src:en:alpha"])
        self.assertEqual(p["total"], 4)

    def test_deleted_module_builds_nothing(self):
        p = plan(["src/en/gone/extension.json",
                  "src/en/gone/build.gradle.kts",
                  "settings.gradle.kts"], self.root)
        self.assertFalse(p["full"])
        self.assertEqual(p["modules"], [])
        self.assertEqual(p["removed"], ["src/en/gone"])

    def test_shared_lib_rebuilds_dependents_only(self):
        p = plan(["lib-multisrc/sharedlib/src/main/kotlin/Shared.kt"], self.root)
        self.assertFalse(p["full"])
        self.assertEqual(p["modules"], [":src:all:alpha", ":src:en:alpha"])

    def test_hostlock_rebuilds_everything(self):
        p = plan(["lib-multisrc/hostlock/src/main/kotlin/HostLock.kt"], self.root)
        self.assertEqual(len(p["modules"]), 4)

    def test_build_tooling_change_is_full(self):
        for path in ["build.gradle.kts", "gradle/libs.versions.toml",
                     "gradle.properties", "tools/common.py",
                     "tools/build_chunks.sh"]:
            p = plan([path], self.root)
            self.assertTrue(p["full"], path)
            self.assertEqual(len(p["modules"]), 4, path)

    def test_disabled_language_never_planned(self):
        # 29 Dec 2026: other-language code stays, disabled from
        # catalog -- changing it builds nothing, counts nothing,
        # and is not "removed" (no publish triggered by it).
        make_module(self.root, "es", "alpha", ["hostlock", "sharedlib"])
        p = plan(["src/es/alpha/src/main/kotlin/Alpha.kt"], self.root)
        self.assertEqual(p["modules"], [])
        self.assertEqual(p["removed"], [])
        self.assertEqual(p["total"], 4)
        p = plan(["lib-multisrc/sharedlib/src/main/kotlin/Shared.kt"],
                 self.root)
        self.assertEqual(p["modules"], [":src:all:alpha", ":src:en:alpha"])
        p = plan(["build.gradle.kts"], self.root)
        self.assertTrue(p["full"])
        self.assertEqual(len(p["modules"]), 4)

    def test_no_relevant_change_builds_nothing(self):
        p = plan(["README.md", "tests/test_tools.py"], self.root)
        self.assertFalse(p["full"])
        self.assertEqual(p["modules"], [])
        self.assertEqual(p["removed"], [])
        self.assertFalse(p["index_only"])

    def test_index_tooling_change_publishes_without_rebuild(self):
        # Audit G-NEW-001: generate_index-only fix must still publish.
        p = plan(["tools/generate_index.py"], self.root)
        self.assertEqual(p["modules"], [])
        self.assertTrue(p["index_only"])


if __name__ == "__main__":
    unittest.main()
