"""Audit AE tooling regressions (29 Dec 2026): planner, validator,
generate_index, health, bump guard. Fixture repos in tmpdirs; expected
values are literals from the audit findings, not recomputed logic."""
import json, os, sys, tempfile, unittest, zipfile
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from tools.changed_modules import plan
from tools.check_bumps import unbumped
from tools.generate_index import build
from tools.health_check import probe_url
from tools.validate import validate


def module(root, lang, slug, libs=(), cw="SAFE", vc=1, manifest_cw=None,
           gradle_extra="", kt="class X : GenericEnSource(\"X\", \"https://x.example\", \"en\") { init { HostLock.verify() } }",
           meta_extra=None):
    d = os.path.join(root, "src", lang, slug)
    os.makedirs(os.path.join(d, "src/main/kotlin"), exist_ok=True)
    os.makedirs(os.path.join(d, "src/main"), exist_ok=True)
    meta = {"name": slug, "slug": slug,
            "pkg": f"eu.kanade.tachiyomi.extension.{lang}.{slug}tr",
            "lang": lang, "versionCode": vc, "libVersion": "1.6",
            "contentWarning": cw,
            "sources": [{"name": "X", "lang": lang,
                         "baseUrl": "https://x.example", "versionId": 2}]}
    if meta_extra:
        meta.update(meta_extra)
    with open(os.path.join(d, "extension.json"), "w") as f:
        json.dump(meta, f)
    deps = "\n".join(f'    implementation(project(":lib-multisrc:{l}"))'
                     for l in libs)
    with open(os.path.join(d, "build.gradle.kts"), "w") as f:
        f.write("dependencies {\n" + deps + "\n}\n" + gradle_extra +
                "\ntasks { generateIcon }\n")
    with open(os.path.join(d, "src/main/AndroidManifest.xml"), "w") as f:
        f.write(f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android">
<uses-feature android:name="tachiyomi.extension" />
<application>
<meta-data android:value=".X" android:name="tachiyomi.extension.class" />
<meta-data android:name="tachiyomix.extensionLib" android:value="1.6" />
<meta-data android:name="tachiyomix.contentWarning" android:value="{manifest_cw if manifest_cw is not None else {'SAFE': '0', 'MIXED': '1', 'NSFW': '2'}[cw]}" />
</application></manifest>''')
    with open(os.path.join(d, "src/main/kotlin/X.kt"), "w") as f:
        f.write(f"package eu.kanade.tachiyomi.extension.{lang}.{slug}tr\n" + kt + "\n")
    # 256x256 PNG header only; validator checks magic + IHDR size.
    import struct
    png = (b"\x89PNG\r\n\x1a\n" + b"\x00\x00\x00\rIHDR" +
           struct.pack(">II", 256, 256) + b"\x08\x06\x00\x00\x00" +
           slug.encode().ljust(16, b"0"))
    with open(os.path.join(d, "icon.png"), "wb") as f:
        f.write(png)
    return d


def settings(root, includes):
    with open(os.path.join(root, "settings.gradle.kts"), "w") as f:
        for inc in includes:
            f.write(f'include("{inc}")\n')


class PlannerTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = self.tmp.name
        module(self.root, "en", "alpha", ["hostlock", "shared-lib"])
        module(self.root, "en", "beta", ["hostlock"],
               kt="import eu.kanade.tachiyomi.multisrc.sharedlib.Foo\n"
                  "class X : Foo() { init { HostLock.verify() } }")
        # spaced declaration (A6-02)
        d = module(self.root, "en", "gamma", ["hostlock"])
        with open(os.path.join(d, "build.gradle.kts"), "a") as f:
            f.write('dependencies { implementation(project( ":lib-multisrc:shared-lib" )) }\n')
        os.makedirs(os.path.join(self.root, "lib-multisrc/shared-lib"))
        os.makedirs(os.path.join(self.root, "lib-multisrc/wrapperlib"))
        with open(os.path.join(self.root, "lib-multisrc/wrapperlib/build.gradle.kts"), "w") as f:
            f.write('dependencies { implementation(project(":lib-multisrc:shared-lib")) }\n')
        module(self.root, "en", "delta", ["hostlock", "wrapperlib"])

    def tearDown(self):
        self.tmp.cleanup()

    def test_hyphen_spaced_import_transitive_dependents(self):
        p = plan(["lib-multisrc/shared-lib/X.kt"], self.root)
        self.assertEqual(p["modules"], [":src:en:alpha", ":src:en:beta",
                                        ":src:en:delta", ":src:en:gamma"])

    def test_rename_out_is_removed(self):
        p = plan(["R100\tsrc/en/gone/X.kt\tdocs/X.kt"], self.root)
        self.assertEqual(p["removed"], ["src/en/gone"])
        self.assertEqual(p["modules"], [])


class ValidateTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = self.tmp.name
        os.makedirs(os.path.join(self.root, "lib-multisrc/hostlock"))
        os.makedirs(os.path.join(self.root, "lib-multisrc/genericen/src/main/kotlin"), exist_ok=True)
        with open(os.path.join(self.root, "lib-multisrc/genericen/src/main/kotlin/G.kt"), "w") as f:
            f.write("open class GenericEnSource { init { HostLock.verify() } }\n")

    def tearDown(self):
        self.tmp.cleanup()

    def base(self, **kw):
        module(self.root, "en", "alpha", ["hostlock", "genericen"], **kw)
        settings(self.root, [":src:en:alpha", ":lib-multisrc:hostlock",
                             ":lib-multisrc:genericen"])
        return validate(self.root)

    def test_clean_module_passes(self):
        self.assertEqual(self.base(), [])

    def test_bacami_cw_mismatch_caught(self):
        errs = self.base(cw="MIXED", manifest_cw="0")
        self.assertTrue(any("contentWarning" in e for e in errs), errs)

    def test_module_without_meta_is_error_not_invisible(self):
        self.base()
        os.makedirs(os.path.join(self.root, "src/en/ghost"))
        errs = validate(self.root)
        self.assertTrue(any("without extension.json" in e for e in errs), errs)

    def test_malformed_meta_is_error_not_crash(self):
        self.base()
        with open(os.path.join(self.root, "src/en/alpha/extension.json"), "w") as f:
            f.write("{broken")
        errs = validate(self.root)
        self.assertTrue(any("malformed" in e for e in errs), errs)

    def test_bool_version_code_rejected(self):
        errs = self.base(meta_extra={"versionCode": True})
        self.assertTrue(any("versionCode" in e for e in errs), errs)

    def test_dead_verify_and_unextended_lib_rejected(self):
        errs = self.base(kt="class X { fun dead() { HostLock.verify() } }")
        self.assertTrue(any("host lock" in e for e in errs), errs)

    def test_extra_dependency_rejected(self):
        errs = self.base(gradle_extra='dependencies { implementation("evil:lib:1") }\n')
        self.assertTrue(any("allowlist" in e for e in errs), errs)

    def test_empty_settings_fail_closed(self):
        self.base()
        settings(self.root, [])
        errs = validate(self.root)
        self.assertTrue(any("settings" in e for e in errs), errs)


class GenerateTest(unittest.TestCase):
    def test_mixed_legacy_nsfw_and_fake_apk_rejected(self):
        with tempfile.TemporaryDirectory() as root:
            module(root, "en", "alpha", ["hostlock"], cw="MIXED")
            apk_dir, out = os.path.join(root, "apks"), os.path.join(root, "out")
            os.makedirs(apk_dir)
            name = "tachiyomi-en.alpha-v1.6.1.apk"
            with open(os.path.join(apk_dir, name), "wb") as f:
                f.write(b"not a zip")
            with self.assertRaises(SystemExit):
                build(apk_dir, out, "ab" * 32, root=root)
            with zipfile.ZipFile(os.path.join(apk_dir, name), "w") as z:
                z.writestr("AndroidManifest.xml", b"\x03\x00")
                z.writestr("classes.dex", b"dex")
            # stale file from a previous catalog must be dropped
            os.makedirs(os.path.join(out, "apk"), exist_ok=True)
            open(os.path.join(out, "apk/stale-old.apk"), "wb").write(b"x")
            self.assertEqual(build(apk_dir, out, "ab" * 32, root=root), 1)
            legacy = json.load(open(os.path.join(out, "index.min.json")))
            self.assertEqual(legacy[0]["nsfw"], 1)
            self.assertFalse(os.path.exists(os.path.join(out, "apk/stale-old.apk")))
            with self.assertRaises(SystemExit):
                build(apk_dir, out, "zz-not-hex", root=root)


class CatalogLangsTest(unittest.TestCase):
    def test_disabled_language_not_in_catalog(self):
        # 29 Dec 2026: es code kept in repo, disabled from catalog;
        # build needs no APK for it and drops its stale APK.
        with tempfile.TemporaryDirectory() as root:
            module(root, "en", "alpha", ["hostlock"])
            module(root, "es", "beta", ["hostlock"])
            apk_dir, out = os.path.join(root, "apks"), os.path.join(root, "out")
            os.makedirs(apk_dir)
            for name in ("tachiyomi-en.alpha-v1.6.1.apk",
                         "tachiyomi-es.beta-v1.6.1.apk"):
                with zipfile.ZipFile(os.path.join(apk_dir, name), "w") as z:
                    z.writestr("AndroidManifest.xml", b"\x03\x00")
                    z.writestr("classes.dex", b"dex")
            self.assertEqual(build(apk_dir, out, "ab" * 32, root=root), 1)
            legacy = json.load(open(os.path.join(out, "index.min.json")))
            self.assertEqual([e["lang"] for e in legacy], ["en"])
            self.assertEqual(os.listdir(os.path.join(out, "apk")),
                             ["tachiyomi-en.alpha-v1.6.1.apk"])


class MiscTest(unittest.TestCase):
    def test_health_probe_url_host_exact(self):
        self.assertEqual(probe_url("https://mangadex.org"),
                         "https://api.mangadex.org/manga?limit=1")
        self.assertEqual(probe_url("https://mangadex.org.evil.example"),
                         "https://mangadex.org.evil.example/")
        self.assertEqual(probe_url("https://site.example/en"),
                         "https://site.example/en/")

    def test_bump_guard(self):
        prev = {"extensionList": {"extensions": [
            {"packageName": "eu.kanade.tachiyomi.extension.en.alphatr",
             "versionCode": 5}]}}
        exts = [{"lang": "en", "slug": "alpha",
                 "pkg": "eu.kanade.tachiyomi.extension.en.alphatr",
                 "versionCode": 5},
                {"lang": "en", "slug": "new",
                 "pkg": "eu.kanade.tachiyomi.extension.en.newtr",
                 "versionCode": 1}]
        bad = unbumped(prev, [":src:en:alpha", ":src:en:new"], exts)
        self.assertEqual(len(bad), 1)
        self.assertIn("alpha", bad[0])


if __name__ == "__main__":
    unittest.main()
