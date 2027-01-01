import json, os, sys, tempfile, unittest
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from tools.common import apk_name, find_extensions, source_id
from tools.generate_index import CATALOG_LANGS, DISABLED_MODULES, build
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

    def test_stdlib_not_bundled_or_obfuscated(self):
        # Regression 27 Dec 2026: kotlin-stdlib was bundled as an
        # implementation dependency, so R8 renamed
        # kotlin.coroutines.Continuation to a single letter. The suspend
        # overrides then no longer matched the host signatures
        # (getPopularManga(I Lm;) vs (I Lkotlin/coroutines/Continuation;)),
        # the host default ran instead, and Populer showed
        # "UnsupportedOperationException: null". Stdlib must stay
        # compileOnly (host provides it) and kotlin/kotlinx names kept.
        root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
        props = open(os.path.join(root, "gradle.properties")).read()
        self.assertIn("kotlin.stdlib.default.dependency=false", props)
        for rel in ("lib-multisrc/mangadex/build.gradle.kts",
                    "src/en/mangadex/build.gradle.kts",
                    ):
            gradle = open(os.path.join(root, rel)).read()
            self.assertIn('compileOnly(kotlin("stdlib"))', gradle, rel)
        for lang in ("en", "all"):
            rules = open(os.path.join(
                root, f"src/{lang}/mangadex/proguard-rules.pro")).read()
            self.assertIn("-keep class kotlin.**", rules)
            self.assertIn("-keep class kotlinx.**", rules)

    def test_only_en_and_id(self):
        # 29 Dec 2026 owner order: jangan hapus kode, nonaktifkan
        # bahasa lain dari katalog, sisakan all/en/id, katalog
        # tetap satu. Code keeps every language; catalog does not.
        langs = {m["lang"] for m in find_extensions()}
        self.assertTrue({"en", "id", "es", "ja", "pt-BR", "all"} <= langs)
        self.assertGreater(len(langs), 70)
        self.assertEqual(CATALOG_LANGS, {"all", "en", "id"})
        catalog = [m for m in find_extensions()
                   if m["lang"] in CATALOG_LANGS
                   and (m["lang"], m["slug"]) not in DISABLED_MODULES]
        self.assertEqual({m["lang"] for m in catalog}, CATALOG_LANGS)
        self.assertGreater(len(catalog), 400)
        self.assertLess(len(catalog), len(find_extensions()))
        self.assertEqual(DISABLED_MODULES,
                         {("en", "toonhub"), ("en", "tinyview"), ("en", "theinterpretationofshadows"), ("en", "theorderofthestickoots"), ("en", "thepropertyofhate"), ("en", "thewanderinginn"), ("en", "thunderscans"), ("en", "tidalscans"), ("en", "thefarside"), ("en", "thegirlfromrandomchattingmangaonline"), ("en", "thedrawplay"), ("en", "theduckwebcomics"), ("en", "teamshadowi"), ("en", "templescan"), ("en", "theblank"), ("en", "tappytoon"), ("en", "tcbscans"), ("en", "tailspace"), ("en", "supermega"), ("en", "swordmangas"), ("en", "swordscomic"), ("en", "schlockmercenary"), ("en", "seinagi"), ("en", "seraphicdeviltry"), ("en", "setsuscans"), ("en", "sandraandwoo"), ("en", "saturdaymorningbreakfastcomics"), ("en", "s2manga"), ("en", "sabrinaonline"), ("en", "ruridragonmangaonline"), ("en", "rosesquadscans"), ("en", "reallifecomics"), ("en", "renascans"), ("en", "manhwazone"), ("en", "mayotune"), ("en", "mangaomega"), ("en", "mangatrend"), ("en", "mangacloud"), ("en", "mangade"), ("en", "mangamtl"), ("en", "lhtranslation"), ("en", "lilymanga"), ("en", "komix"), ("en", "kotokotek"), ("en", "kingcomix"), ("en", "kissmangain"), ("en", "kodansha"), ("en", "kmanga"), ("en", "kaizenscan"), ("en", "hivescans"), ("en", "honeytoon"), ("en", "infinitescan"), ("en", "inkora"), ("en", "inkr"), ("en", "hentaixyuri"), ("en", "dreammanga"), ("en", "harimangacouk"), ("en", "harimangauscom"), ("en", "hdporncomics"), ("en", "elftoon"), ("en", "toptoon"), ("en", "uncensoredmanga"), ("en", "violetscans"), ("en", "yakshacomics"), ("en", "yurivan"),
                          ("en", "zazamanga"),
                          ("en", "zipcomic"),
                          ("en", "paradisescans"),
                          ("en", "xyzcomics"),
                          ("id", "klikmanga"),
                          ("en", "girlstop"),
                          ("en", "hachirumi"),
                          ("en", "hunlightcomics"),
                          ("en", "hypercomic"),
                          ("en", "iromanga"),
                          ("en", "kappabeast"),
                          ("en", "kuramanga"),
                          ("en", "lezhincomics"),
                          ("en", "lolobun"),
                          ("en", "meitoon"),
                          ("en", "randowiz"),
                          ("en", "reinbachart"),
                          ("en", "snafucomics"),
                          ("en", "solarandsundry"),
                          ("en", "sunshinebutterflyscans")})
        self.assertFalse({(m["lang"], m["slug"]) for m in catalog}
                         & DISABLED_MODULES)

    def test_generate_index(self):
        with tempfile.TemporaryDirectory() as td:
            apk_dir, out = os.path.join(td, "apks"), os.path.join(td, "repo")
            os.makedirs(apk_dir)
            import zipfile
            for m in find_extensions():
                with zipfile.ZipFile(os.path.join(apk_dir, apk_name(m)), "w") as z:
                    z.writestr("AndroidManifest.xml", b"\x03\x00")
                    z.writestr("classes.dex", b"dex")
            catalog = [m for m in find_extensions()
                       if m["lang"] in CATALOG_LANGS
                       and (m["lang"], m["slug"]) not in DISABLED_MODULES]
            self.assertEqual(build(apk_dir, out, "ab" * 32), len(catalog))
            store = json.load(open(os.path.join(out, "index.json")))
            self.assertEqual(len(store["extensionList"]["extensions"]), len(catalog))
            legacy = json.load(open(os.path.join(out, "index.min.json")))
            self.assertEqual({e["lang"] for e in legacy}, CATALOG_LANGS)
            self.assertTrue(os.path.isfile(os.path.join(out, "repo.json")))

    def test_audit_fixes_165(self):
        root = os.path.join(os.path.dirname(__file__), "..")
        src = open(os.path.join(root, "lib-multisrc/mangadex/src/main/kotlin/"
            "eu/kanade/tachiyomi/multisrc/mangadex/MangaDexSource.kt")).read()
        self.assertIn('"dataSaver"', src)          # at-home JSON key
        self.assertIn("[External] ", src)          # external chapters marked
        self.assertIn("excludedTagsMode", src)
        self.assertNotIn("obj.keys()", src)        # no arbitrary fallback
        filters = open(os.path.join(root, "lib-multisrc/mangadex/src/main/kotlin/"
            "eu/kanade/tachiyomi/multisrc/mangadex/Filters.kt")).read()
        self.assertIn('"Gore"', filters)
        self.assertIn('"Sexual Violence"', filters)
        health = open(os.path.join(root, "tools/health_check.py")).read()
        self.assertNotIn('method="HEAD"', health)

    def test_every_source_has_own_icon(self):
        # 27 Dec 2026: user wajib icon semua sumber. Host shows the
        # extension icon for all sources in an APK, so each source is its
        # own extension with its site logo; no generic/shared icons.
        exts = find_extensions()
        # Count grows as sources are added (29 on 27 Dec 2026 with APKOMIK,
        # 30 with Kiryuu); icon rules below are the real invariant.
        self.assertGreaterEqual(len(exts), 29)
        for m in exts:
            self.assertEqual(len(m["sources"]), 1, m["pkg"])
            self.assertTrue(os.path.getsize(os.path.join(m["_dir"], "icon.png")) > 500, m["pkg"])

    def test_ur_tested_sources_20261227(self):
        # 27 Dec 2026: 12 failed ID sources retested via UR exit. Astral
        # Scans chapters load only via admin-ajax get_chapters (no server
        # rows); KumaPoi (Kombatch successor) has a public JSON API.
        root = os.path.join(os.path.dirname(__file__), "..")
        themesia = open(os.path.join(root, "lib-multisrc/mangathemesia/src/main/kotlin/"
            "eu/kanade/tachiyomi/multisrc/mangathemesia/MangaThemesiaSource.kt")).read()
        self.assertIn('"get_chapters"', themesia)
        self.assertIn("admin-ajax.php", themesia)
        kuma = open(os.path.join(root, "src/id/kumopoi/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/kumopoitr/KumoPoi.kt")).read()
        for needle in ("api.kumopoi.com/api/v1", "/comics", "/chapters?limit=", '"genre"'):
            self.assertIn(needle, kuma)
        slugs = {m["slug"] for m in find_extensions()}

    def test_westmanga_source_20261227(self):
        # 27 Dec 2026: West Manga JSON API needs the X-WM-Visit token
        # from /api/visit-token; endpoints decoded from the site bundle.
        root = os.path.join(os.path.dirname(__file__), "..")
        west = open(os.path.join(root, "src/id/westmanga/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/westmangatr/WestManga.kt")).read()
        for needle in ("/api/visit-token", "X-WM-Visit", "/api/contents",
                       "/api/comic/", "/api/v/", '"genre[]"',
                       # Regression 27 Dec 2026: default Tachiyomi UA
                       # got Cloudflare HTTP 403 on the phone.
                       "Chrome/131.0.0.0 Mobile Safari", "Sec-Fetch-Mode"):
            self.assertIn(needle, west)
        slugs = {m["slug"] for m in find_extensions()}
        self.assertIn("westmanga", slugs)

    def test_webcomics_lazy_cover_payload_20261229(self):
        # User screenshot 29 Dec 2026: covers blank in Terbaru.
        # Only first 3 cards are eager <img>; other 15 lazy cards
        # carry data:image/svg placeholder src. Real cover for
        # every card is in Nuxt payload keyed by book id
        # (18/18 verified live id/en, cover HTTP 200).
        root = os.path.join(os.path.dirname(__file__), "..")
        source = open(os.path.join(root,
            "lib-multisrc/webcomics/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/webcomics/WebcomicsSource.kt")).read()
        self.assertIn("COVER_REGEX", source)
        self.assertIn("payloadCovers[href.substringAfterLast", source)
        self.assertIn('startsWith("http")', source)
        wc = [m for m in find_extensions() if m["slug"] == "webcomics"]
        self.assertEqual(len(wc), 5)
        for meta in wc:
            self.assertGreaterEqual(meta["versionCode"], 3)

    def test_webcomics_cover_regex_java_valid_20261229(self):
        # User screenshot 29 Dec 2026: extension fails to load,
        # PatternSyntaxException missing closing bracket. In Java
        # [^"\] never closes (nested [0-9a-f] class), so the whole
        # source class dies at init. Fixed class excludes quote
        # and backslash: [^"\\].
        root = os.path.join(os.path.dirname(__file__), "..")
        source = open(os.path.join(root,
            "lib-multisrc/webcomics/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/webcomics/WebcomicsSource.kt")).read()
        self.assertNotIn(r'[^"\]', source)
        self.assertIn(r'[^"\\]', source)
        wc = [m for m in find_extensions() if m["slug"] == "webcomics"]
        self.assertEqual(len(wc), 5)
        for meta in wc:
            self.assertGreaterEqual(meta["versionCode"], 4)


    def test_webtoons_class_package_matches_pkg(self):
        # Regression 27 Dec 2026: pkg ...id.webtoonstr but class package
        # ...id.webtoontr (missing s) -> ClassNotFoundException on device.
        # validate() now checks every manifest class exists in-module.
        root = os.path.join(os.path.dirname(__file__), "..")
        kt = open(os.path.join(root, "src/id/webtoons/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/webtoonstr/Webtoons.kt")).read()
        self.assertIn("package eu.kanade.tachiyomi.extension.id.webtoonstr", kt)
        self.assertEqual(validate(), [])

    def test_zeist_textarea_reader_20261227(self):
        # Regression 27 Dec 2026: ReYume chapter images sit inside a
        # hidden <textarea id="zeist-raw-data"> as raw HTML, so element
        # selectors found nothing ("tidak ada gambar halaman").
        root = os.path.join(os.path.dirname(__file__), "..")
        zeist = open(os.path.join(root, "lib-multisrc/zeistmanga/src/main/kotlin/"
            "eu/kanade/tachiyomi/multisrc/zeistmanga/ZeistMangaSource.kt")).read()
        self.assertIn("zeist-raw-data", zeist)
        self.assertIn("parseBodyFragment", zeist)
        # v1.6.2 still failed on-device: the reader script's comment
        # contains a literal "<textarea>" before the real element, so a
        # regex over raw HTML captured from that fake tag and the real
        # images stayed nested as text. Textareas must come from the DOM.
        self.assertIn('doc.select("textarea")', zeist)
        self.assertNotIn("<textarea[^>]*>", zeist)

    def test_kiryuu_search_advanced_20261227(self):
        # Regression 27 Dec 2026: archive ?search_term= matches any word
        # and sorts by popularity, so exact long titles were buried past
        # page 1 and migration found no alternative for any Kiryuu title.
        # Search must use the site's advanced_search AJAX (exact phrase),
        # with apostrophe-variant + shortened-phrase retries.
        root = os.path.join(os.path.dirname(__file__), "..")
        kiryuu = open(os.path.join(root, "src/id/kiryuu/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/kiryuutr/Kiryuu.kt")).read()
        for needle in ("action=advanced_search", "action=get_nonce",
                       "queryVariants", "genre_exclude", '"updated"'):
            self.assertIn(needle, kiryuu)
        # The broken archive search must not be the primary search path:
        # search_term may only remain in the fallback browseUrl.
        self.assertEqual(kiryuu.count('"search_term"'), 1)

    def test_kiryuu_no_fake_series_card_20261229(self):
        # Regression 29 Dec 2026: Terbaru first card was a fake "Series"
        # card with the site logo. DETAIL_REGEX accepted any segment
        # after /manga/, so the archive URL itself
        # (/manga/?orderby=date, reached via 175 href="#" filter anchors
        # plus the pagination "1" anchor) grouped into one fake title.
        # Detail URLs must be a bare slug, cards must come from the
        # #search-results grid when present, and reserved slugs / "#"
        # anchors must never become titles.
        root = os.path.join(os.path.dirname(__file__), "..")
        kiryuu = open(os.path.join(root, "src/id/kiryuu/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/kiryuutr/Kiryuu.kt")).read()
        self.assertIn(r"/manga/[a-z0-9][a-z0-9-]*/", kiryuu)
        self.assertNotIn(r"DETAIL_REGEX = Regex(\"\"\"https://v8\\.kiryuu\\.to/manga/[^/]+", kiryuu)
        self.assertIn("#search-results", kiryuu)
        self.assertIn("RESERVED_SLUGS", kiryuu)
        self.assertIn('startsWith("#")', kiryuu)

    def test_manhwadesu_generic_reader_20261227(self):
        # Regression 27 Dec 2026: ManhwaDesu detail/chapters parsed on
        # the phone but reader was empty (md-* theme, no matched
        # #readerarea/ts_reader images). Shared parser must keep the
        # generic fallback scan + relative ts_reader URL resolving.
        root = os.path.join(os.path.dirname(__file__), "..")
        src = open(os.path.join(root, "lib-multisrc/mangathemesia/src/main/kotlin/"
            "eu/kanade/tachiyomi/multisrc/mangathemesia/MangaThemesiaSource.kt")).read()
        for needle in ("genericReaderImages", ".md-reader img",
                       "resolveImageUrl", "isPageImage", "IMAGE_URL_REGEX"):
            self.assertIn(needle, src)
        meta = [m for m in find_extensions() if m["slug"] == "manhwadesu"][0]
        self.assertGreaterEqual(meta["versionCode"], 2)

    def test_doujinku_ts_reader_variants_20261227(self):
        # Regression 27 Dec 2026: Doujinku detail/chapters parsed on the
        # phone but reader was empty ("no page images ts_reader/
        # #readerarea"). MangaThemesia variants hide ts_reader in a
        # base64 data: script, omit the trailing semicolon, or key the
        # array "imageUrls"; #readerarea is JS-filled from that script.
        root = os.path.join(os.path.dirname(__file__), "..")
        src = open(os.path.join(root, "lib-multisrc/mangathemesia/src/main/kotlin/"
            "eu/kanade/tachiyomi/multisrc/mangathemesia/MangaThemesiaSource.kt")).read()
        for needle in ("extractBalancedJson", "IMAGE_LIST_REGEX",
                       "imageUrls", "data-cfsrc", "Base64.decode",
                       'src.startsWith("data:")'):
            self.assertIn(needle, src)
        # The old regex required a trailing semicolon; it must be gone.
        self.assertNotIn("TS_READER_REGEX", src)
        meta = [m for m in find_extensions() if m["slug"] == "doujinku"][0]
        self.assertGreaterEqual(meta["versionCode"], 2)

    def test_manhwalist_empty_chapter_list_20261227(self):
        # Regression 27 Dec 2026: Manhwa List series posted before its
        # first chapter has an empty #chapterlist ul; throwing there
        # failed the whole detail update (status/genre unknown + toast).
        # Server-rendered lists opt in via emptyChapterListIsValid.
        root = os.path.join(os.path.dirname(__file__), "..")
        src = open(os.path.join(root, "lib-multisrc/mangathemesia/src/main/kotlin/"
            "eu/kanade/tachiyomi/multisrc/mangathemesia/MangaThemesiaSource.kt")).read()
        self.assertIn("emptyChapterListIsValid", src)
        self.assertIn("hasChapterContainer", src)
        ml = open(os.path.join(root, "src/id/manhwalist/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/manhwalisttr/ManhwaList.kt")).read()
        self.assertIn("emptyChapterListIsValid = true", ml)
        meta = [m for m in find_extensions() if m["slug"] == "manhwalist"][0]
        self.assertGreaterEqual(meta["versionCode"], 2)

    def test_host_lock_all_extensions_20261227(self):
        # Owner order 27 Dec 2026: extensions only run in our own app
        # (package + signing certificate). Every module bundles hostlock
        # and every HttpSource subclass verifies in init.
        root = os.path.join(os.path.dirname(__file__), "..")
        lock = open(os.path.join(root, "lib-multisrc/hostlock/src/main/kotlin/"
            "eu/kanade/tachiyomi/multisrc/hostlock/HostLock.kt")).read()
        self.assertIn("eu.kanade.tachiyomi.sy.rust", lock)
        self.assertIn("GET_SIGNING_CERTIFICATES", lock)
        # 27 Dec 2026 night: every extension showed "Tidak dimuat" on
        # the phone after the host lock shipped. The host registers
        # Application in Injekt (the canonical keiyoushi pattern);
        # Context is not guaranteed in the shipped build, so verify()
        # must ask for Application. Certificates must be collected
        # from every path (history + contents signers + legacy
        # GET_SIGNATURES), not one branch that can come back empty.
        self.assertIn("Injekt.get<Application>()", lock)
        self.assertNotIn("Injekt.get<Context>()", lock)
        self.assertIn("apkContentsSigners", lock)
        self.assertIn("signingCertificateHistory", lock)
        self.assertIn("GET_SIGNATURES", lock)
        # Real release cert fingerprint (openssl, tachiris.apk); the
        # first shipped hash was wrong and rejected the real host.
        self.assertIn("4f302b088a3019e3fafe3183c0121521270f96d231d7b343af0c030508b610d8", lock)
        self.assertNotIn("ad707eed", lock)
        import glob as _glob
        for gradle in _glob.glob(os.path.join(root, "src/*/*/build.gradle.kts")):
            self.assertIn(":lib-multisrc:hostlock", open(gradle).read(), gradle)
        for kt in _glob.glob(os.path.join(root, "src/**/*.kt"), recursive=True) + \
                _glob.glob(os.path.join(root, "lib-multisrc/*/src/**/*.kt"), recursive=True):
            if "hostlock" in kt:
                continue
            body = open(kt).read()
            if ": HttpSource" in body:
                self.assertIn("HostLock.verify()", body, kt)

    def test_mgkomik_search_archive_20261227(self):
        # Regression 27 Dec 2026 night (user screenshot): MG Komik
        # Terbaru 404'd on /manga/?status=&type=&order=update&page=1
        # while the website worked. The site is a custom theme, not
        # MangaThemesia: browse/search lives at /search/?order=latest
        # (24 article.card/page), detail /komik/{slug}/, reader
        # .rd-pages img. Live-verified via phone proxy + cfbypass.
        root = os.path.join(os.path.dirname(__file__), "..")
        src = open(os.path.join(root, "src/id/mgkomik/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/mgkomiktr/MgKomik.kt")).read()
        self.assertNotIn("MangaThemesiaSource", src)
        self.assertIn('"$baseUrl/search/"', src)
        self.assertIn('addQueryParameter("genres[]", it)', src)
        self.assertIn('doc.select("article.card")', src)
        self.assertIn('doc.select(".rd-pages img, .rd-page img")', src)
        meta = [m for m in find_extensions() if m["slug"] == "mgkomik"][0]
        self.assertGreaterEqual(meta["versionCode"], 5)

    def test_ryukomik_no_referer_cover_hotlink_20261227(self):
        # Regression 27 Dec 2026 night (user screenshot): Ryukomik
        # covers were partly empty — only the webp cover loaded.
        # Covers are on v8.kiryuu.to; live probe: jpg/png cover URLs
        # return 403 / connection closed with Referer ryukomik.com,
        # 200 with no Referer or kiryuu Referer, webp passes either
        # way. The site loads covers referrerPolicy="no-referrer".
        # The host reuses source headers for thumbnails, so the
        # extension must not set a Referer header at all.
        root = os.path.join(os.path.dirname(__file__), "..")
        src = open(os.path.join(root, "src/id/ryukomik/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/ryukomiktr/Ryukomik.kt")).read()
        self.assertNotIn('.set("Referer"', src)
        self.assertNotIn('.add("Referer"', src)
        meta = [m for m in find_extensions() if m["slug"] == "ryukomik"][0]
        self.assertGreaterEqual(meta["versionCode"], 5)

    def test_manhwalandmom_reader_area_20261227(self):
        # Regression 27 Dec 2026 night (user screenshot): ManhwaLand.mom
        # chapter showed "Tidak ada halaman gambar". Live HTML of
        # ibu-mertuaku-...-chapter-1 has 25 page imgs inside
        # div.reader-area > p; the old selectors (.entry-content,
        # .bm-reader, article, .post-content) matched 0.
        root = os.path.join(os.path.dirname(__file__), "..")
        src = open(os.path.join(root, "src/id/manhwalandmom/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/manhwalandmomtr/ManhwaLandMom.kt")).read()
        self.assertIn(".reader-area img", src)
        self.assertIn("manga-images", src)
        meta = [m for m in find_extensions() if m["slug"] == "manhwalandmom"][0]
        self.assertGreaterEqual(meta["versionCode"], 5)


    def test_mirrorkomik_listchap_reader_20261227(self):
        # Regression 27 Dec 2026 night (user screenshot): MirrorKomik
        # reader showed UnknownFormatException, 2/2 pages. Real pages
        # are not in the chapter HTML: #readerarea only holds an SVG
        # loader (plus an ad banner in .entry-content), and the site
        # JS (thischs) fetches GET /chapter/listchap,<token> where the
        # token is #thisch's data-token, returning a JSON array of
        # page image URLs with ad entries mixed in (bookmark-dulu,
        # pasang-iklan, random png). Live-proven 27 Dec 2026 on
        # Genius Blinker ch.1/5/108: numbered pages 001..N, ads have
        # no page-number filename pattern.
        root = os.path.join(os.path.dirname(__file__), "..")
        src = open(os.path.join(root, "src/id/mirrorkomik/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/mirrorkomiktr/MirrorKomik.kt")).read()
        self.assertIn("listchap,", src)
        self.assertIn('selectFirst("#thisch")', src)
        self.assertIn("data-token", src)
        self.assertIn("X-Requested-With", src)
        self.assertIn("pasang-iklan", src)
        self.assertIn("bookmark-dulu", src)
        self.assertIn(".svg", src)
        meta = [m for m in find_extensions() if m["slug"] == "mirrorkomik"][0]
        self.assertGreaterEqual(meta["versionCode"], 5)

    def test_mirrorkomik_no_ad_fallback_20261227(self):
        # Regression 27 Dec 2026 23:55 WITA (user screenshot, Genius
        # Blinker ch.6): reader still showed the PASANG IKLAN banner
        # as page 1/2 + UnknownFormatException. Live simulation of
        # the v1.6.5 listchap logic on ch.6 gives 19 real webp pages
        # and no ad, so the 2-page ad result can only come from the
        # DOM fallback (.entry-content img holds the ad banner) or a
        # stale cached page list. The fallback must never serve ads:
        # no .entry-content selector, and when a listchap token
        # exists an empty/failed listchap errors honestly instead of
        # falling through to DOM images.
        root = os.path.join(os.path.dirname(__file__), "..")
        src = open(os.path.join(root, "src/id/mirrorkomik/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/mirrorkomiktr/MirrorKomik.kt")).read()
        self.assertNotIn(".entry-content img", src)
        self.assertIn("cdngue", src)
        self.assertIn("lazyload.gif", src)
        meta = [m for m in find_extensions() if m["slug"] == "mirrorkomik"][0]
        self.assertGreaterEqual(meta["versionCode"], 6)

    def test_mirrorkomik_popular_not_empty_search_20261228(self):
        # Regression 28 Dec 2026 00:22 WITA (user screenshot):
        # Populer showed HTTP error 500 on /cari?s= . Reproduced
        # live: empty search is HTTP 500 on the site itself, while
        # the homepage is 200 with "Popular Today"
        # (.bixbox.hothome .bsx, 5 cards) and "Serial Populer
        # Mingguan" (#wpop-items .serieslist.pop li, 18 ranked).
        # Popular must parse those homepage sections, never the
        # empty-search route.
        root = os.path.join(os.path.dirname(__file__), "..")
        src = open(os.path.join(root, "src/id/mirrorkomik/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/mirrorkomiktr/MirrorKomik.kt")).read()
        self.assertNotIn('fetchDocument("$baseUrl/cari?s=")', src)
        self.assertIn(".bixbox.hothome .bsx", src)
        self.assertIn("#wpop-items .serieslist.pop li", src)
        meta = [m for m in find_extensions() if m["slug"] == "mirrorkomik"][0]
        self.assertGreaterEqual(meta["versionCode"], 8)

    def test_komikindoid_placeholder_alt_title_20261227(self):
        # Regression 27 Dec 2026 night (user screenshots 23:37 +
        # 23:59 WITA): titles showed "Belum ada Gambar", then after
        # the title fix detail still showed 0 bab + cover kosong.
        # Root cause: komikindo.to is only an SEO front — no
        # chapters on its detail pages ("Mulai Baca" links out to
        # s1.komikindo.cv/#chapter_list) and placeholder covers.
        # Real site s1.komikindo.cv: article.k3-card with real
        # covers, /komik-populer/, /genres/{slug}/, #chapter_list
        # /{slug}-chapter-{n}/, reader /media/... halaman N.
        root = os.path.join(os.path.dirname(__file__), "..")
        src = open(os.path.join(root, "src/id/komikindoid/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/komikindoidtr/KomikIndoID.kt")).read()
        self.assertIn('selectFirst("h3, h2")', src)
        self.assertIn("Belum ada Gambar", src)
        self.assertIn("belum-ada-gambar", src)
        self.assertIn('baseUrl = "https://s1.komikindo.cv"', src)
        self.assertNotIn('baseUrl = "https://komikindo.to"', src)
        self.assertIn("article.k3-card", src)
        self.assertIn("/komik-populer/", src)
        self.assertIn('"$baseUrl/genres/$genre/"', src)
        self.assertIn("#chapter_list", src)
        self.assertIn("/media/", src)
        self.assertIn("halaman", src)
        meta = [m for m in find_extensions() if m["slug"] == "komikindoid"][0]
        self.assertGreaterEqual(meta["versionCode"], 6)
        self.assertEqual(meta["sources"][0]["baseUrl"],
                         "https://s1.komikindo.cv")


    def test_kumopoi_api_reader_pow_20261227(self):
        # Regression 27 Dec 2026 night (user screenshot): KumoPoi list
        # showed "Tidak ada komik ditemukan". beta.kumopoi.com is a
        # Next.js app: /comics HTML has no comic cards (JS-rendered),
        # so the guessed SSR parser always found 0. Real routes proven
        # live via residential IP: api.kumopoi.com/api/v1/comics
        # (sort/page/limit/search/type/status/genre slugs), detail
        # /comics/{slug}, chapters /comics/{slug}/chapters?limit=1300,
        # reader = GET /api/reader/challenge + SHA-256 PoW nonce +
        # POST /api/reader/manifest, images /api/reader/media?token=
        # which 403 without Sec-Fetch image/no-cors/same-origin while
        # challenge/manifest 403 without empty/cors/same-origin.
        # Dummy honeypot pages must be rejected.
        root = os.path.join(os.path.dirname(__file__), "..")
        src = open(os.path.join(root, "src/id/kumopoi/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/kumopoitr/KumoPoi.kt")).read()
        self.assertIn("api.kumopoi.com/api/v1", src)
        self.assertIn('"$apiUrl/comics"', src)
        self.assertIn("/chapters?limit=1300", src)
        self.assertIn("/api/reader/challenge", src)
        self.assertIn("/api/reader/manifest", src)
        self.assertIn("/api/reader/media?token=", src)
        self.assertIn("solvePow", src)
        self.assertIn('startsWith("dummy")', src)
        self.assertIn('.set("Sec-Fetch-Dest", "image")', src)
        self.assertIn('.set("Sec-Fetch-Dest", "empty")', src)
        self.assertNotIn("DETAIL_REGEX", src)
        meta = [m for m in find_extensions() if m["slug"] == "kumopoi"][0]
        self.assertGreaterEqual(meta["versionCode"], 5)

    def test_kumopoi_reader_referer_gate_20261229(self):
        # Regression 29 Dec 2026 (user screenshot): reader failed
        # HTTP 403 beta.kumopoi.com/api/reader/challenge while detail
        # and chapter list worked. Proven live via residential IP:
        # challenge/manifest now 403 {"success":false,"message":
        # "Forbidden"} unless Referer is a comic/chapter page
        # (/comic/<slug>...); Referer site root or /comics -> 403,
        # chapter URL -> 200 challenge, PoW + manifest -> 25 pages
        # for Oni Shigoki chapter 1. Media images are loaded by the
        # host with source headers, so an interceptor must rewrite
        # their Referer to the chapter page too.
        root = os.path.join(os.path.dirname(__file__), "..")
        src = open(os.path.join(root, "src/id/kumopoi/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/kumopoitr/KumoPoi.kt")).read()
        self.assertIn("apiHeaders(getChapterUrl(chapter))", src)
        self.assertIn("lastReaderReferer", src)
        self.assertIn("/api/reader/media", src)
        self.assertIn("addInterceptor", src)
        meta = [m for m in find_extensions() if m["slug"] == "kumopoi"][0]
        self.assertGreaterEqual(meta["versionCode"], 7)

    def test_kumopoi_genre_chips_split_20261229(self):
        # Regression 29 Dec 2026 (user): KumoPoi genre chips merged
        # like Kombatch. The app splits genre chips on ", ", so a
        # genre name that is itself comma-joined without a space
        # ("Adult,Big Breast") renders as one chip. genreChips must
        # split every name on ",", trim, drop blanks/"N/A", dedupe,
        # and rejoin explicitly with ", " in list and detail, the
        # same normalization as Kombatch genreChips.
        root = os.path.join(os.path.dirname(__file__), "..")
        src = open(os.path.join(root, "src/id/kumopoi/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/kumopoitr/KumoPoi.kt")).read()
        self.assertIn("private fun genreChips(", src)
        self.assertIn('flatMap { it.split(",") }', src)
        self.assertIn('joinToString(", ")', src)
        self.assertIn('"N/A"', src)
        self.assertEqual(src.count("genre = genreChips("), 2)
        meta = [m for m in find_extensions() if m["slug"] == "kumopoi"][0]
        self.assertGreaterEqual(meta["versionCode"], 8)

    def test_kaguya_api_reader_pow_20261227(self):
        # Regression 27 Dec 2026 night (user screenshots): Kaguya
        # chapter list showed a fake "Baca Sekarang" chapter (the CTA
        # button shares chapter 1.1's URL and won distinctBy), dirty
        # names ("Chapter 6 114 1 minggu" = number+views+relative
        # date), and the reader showed 5 ad/logo images scraped from
        # the Next.js payload (settings/announcement+logo) instead of
        # the comic. Kaguya is the same Next.js platform as KumoPoi:
        # tsuki.kaguya.re/api/v1/comics (+/{slug}, /{slug}/chapters?
        # limit=1300, clean "Chapter {number}" names), reader =
        # GET /api/reader/challenge + SHA-256 PoW + POST
        # /api/reader/manifest -> 18 real pages for Saikai ch 1.1,
        # images /api/reader/media?token=. Proven live via
        # residential IP: Referer must start with {baseUrl}/comic/
        # (root Referer = 403 on challenge AND media), challenge/
        # manifest need Sec-Fetch empty/cors, media needs
        # image/no-cors, manifest sets the media session cookie.
        root = os.path.join(os.path.dirname(__file__), "..")
        src = open(os.path.join(root, "src/id/kaguya/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/kaguyatr/Kaguya.kt")).read()
        self.assertIn("tsuki.kaguya.re/api/v1", src)
        self.assertIn('"$apiUrl/comics"', src)
        self.assertIn("/chapters?limit=1300", src)
        self.assertIn('ifBlank { "Chapter $number" }', src)
        self.assertIn("/api/reader/challenge", src)
        self.assertIn("/api/reader/manifest", src)
        self.assertIn("/api/reader/media?token=", src)
        self.assertIn("solvePow", src)
        self.assertIn('startsWith("dummy")', src)
        self.assertIn('.set("Referer", "$baseUrl/comic/")', src)
        self.assertIn('.set("Sec-Fetch-Dest", "image")', src)
        self.assertIn('.set("Sec-Fetch-Dest", "empty")', src)
        self.assertNotIn("DETAIL_REGEX", src)
        self.assertNotIn("IMAGE_URL_REGEX", src)
        meta = [m for m in find_extensions() if m["slug"] == "kaguya"][0]
        self.assertGreaterEqual(meta["versionCode"], 5)

    def test_komikzoid_colorlibanime_not_mangathemesia_20261227(self):
        # Regression 27 Dec 2026 night (user screenshot): Komikzoid
        # Terbaru showed "no titles parsed (selector .bsx)" on
        # /manga/?order=update. The site is a custom Colorlib-Anime
        # theme, not MangaThemesia: list /manga?page&sort&search with
        # .product__item cards (a.img-link, h5, .set-bg[data-setbg]),
        # detail .anime__details__content, chapters
        # .anime__details__episodes a, reader .read-img > img.
        # Cloudflare blocks the VM on every route, so the phone test
        # is the live proof; this test pins the structure.
        root = os.path.join(os.path.dirname(__file__), "..")
        src = open(os.path.join(root, "src/id/komikzoid/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/komikzoidtr/Komikzoid.kt")).read()
        self.assertIn(".product__item", src)
        self.assertIn("a.img-link", src)
        self.assertIn("data-setbg", src)
        self.assertIn(".anime__details__content", src)
        self.assertIn(".anime__details__episodes a", src)
        self.assertIn(".read-img > img", src)
        self.assertIn('addQueryParameter("sort"', src)
        self.assertIn('addQueryParameter("search"', src)
        self.assertNotIn("MangaThemesiaSource", src)
        gradle = open(os.path.join(
            root, "src/id/komikzoid/build.gradle.kts")).read()
        self.assertNotIn("lib-multisrc:mangathemesia", gradle)
        meta = [m for m in find_extensions() if m["slug"] == "komikzoid"][0]
        self.assertGreaterEqual(meta["versionCode"], 5)


    def test_holotoon_age_consent_20261227(self):
        # Regression 27 Dec 2026 night (user screenshot): Holotoon detail
        # showed "0 bab / no chapters parsed". Detail /comic/<slug> is
        # behind an age gate (302 -> /age-gate) until POST
        # /api/age-consent sets the holo_age_ok cookie; the extension
        # parsed the gate page. fetchDocument must post consent itself
        # and retry once.
        root = os.path.join(os.path.dirname(__file__), "..")
        src = open(os.path.join(root, "src/id/holotoon/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/holotoontr/Holotoon.kt")).read()
        self.assertIn("/api/age-consent", src)
        self.assertIn("postAgeConsent", src)
        self.assertIn("ageConsentDone", src)
        meta = [m for m in find_extensions() if m["slug"] == "holotoon"][0]
        self.assertGreaterEqual(meta["versionCode"], 5)

    def test_hatsu_library_api_paging_20261229(self):
        # Regression 29 Dec 2026 (user screenshot): Hatsu Terbaru
        # mentok at 6 titles after the 1.6.7 update. Listing read
        # the homepage SSR as a single page (PAGED=false). The site
        # library API paginates 21/page, total ~11841, sortBy
        # popular|updated; verified live pages 1-3 differ for both.
        root = os.path.join(os.path.dirname(__file__), "..")
        src = open(os.path.join(root, "src/id/hatsu/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/hatsutr/Hatsu.kt")).read()
        self.assertIn("/api/public/library/search", src)
        self.assertIn('libraryListing(page, "popular"', src)
        self.assertIn('libraryListing(page, "updated"', src)
        self.assertIn("page * PAGE_SIZE < total", src)
        self.assertNotIn("PAGED = false", src)
        self.assertNotIn("CLIENT_HOME", src)
        meta = [m for m in find_extensions() if m["slug"] == "hatsu"][0]
        self.assertGreaterEqual(meta["versionCode"], 8)

    def test_hatsu_chapter_name_date_all_chapters_20261229(self):
        # Regression 29 Dec 2026 06:48 WITA (user screenshot): Hatsu
        # chapter names glued with relative date + views ("Chapter
        # 9272 bulan lalu \U0001f441 123"), dates parsed as 9272 months
        # (year 1964-69), 920 chapters missing. Cause: detail DOM
        # renders only newest ~32 chapters (virtual scroll) and
        # Jsoup glues .cnum/.cdate/.views spans. Fix: read every
        # chapter (number + ISO createdAt) from the __NUXT_DATA__
        # devalue payload; DOM fallback uses .cnum/.cdate separately
        # and clean "Chapter N" names. Verified live 29 Dec 2026:
        # Magic Emperor 963 chapters 954..1 incl. 781.5, homepage
        # 46 titles, genre/action 24, reader ch.1 65 pages,
        # ch.954 7 pages.
        root = os.path.join(os.path.dirname(__file__), "..")
        src = open(os.path.join(root, "src/id/hatsu/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/hatsutr/Hatsu.kt")).read()
        for needle in ("__NUXT_DATA__", "parseNuxtChapters",
                       'selectFirst(".cnum")', 'selectFirst(".cdate")',
                       "parseIsoDate"):
            self.assertIn(needle, src)
        meta = [m for m in find_extensions() if m["slug"] == "hatsu"][0]
        self.assertGreaterEqual(meta["versionCode"], 7)


    def test_soulscans_genre_no_type_20261229(self):
        # Regression 29 Dec 2026 09:06 WITA (user screenshot): Path of
        # the Shaman genres showed Shounen, Historical, Action,
        # Adventure, Fantasy, Martial Arts, MANGA. The six are the
        # site API genres verbatim; MANGA is comic_subtype (series
        # type) the parser appended to genre in detail and browse.
        # Fix: genre only from genres[]/primary_genre, type names
        # filtered, deduped. Verified live detail API 29 Dec 2026.
        root = os.path.join(os.path.dirname(__file__), "..")
        src = open(os.path.join(root, "src/id/soulscans/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/soulscanstr/SoulScans.kt")).read()
        for line in src.splitlines():
            if "created.genre" in line:
                self.assertNotIn("comic_subtype", line)
        self.assertIn("TYPE_NAMES", src)
        meta = [m for m in find_extensions() if m["slug"] == "soulscans"][0]
        self.assertGreaterEqual(meta["versionCode"], 6)


    def test_komikav_dead_cover_fallback_20261227(self):
        # Regression 27 Dec 2026 night (user screenshot): Komik AV
        # covers partly blank (Childhood Friend, To Save Seven,
        # Martial Peak, Keep A Low Profile) while s1.imgkomik.xyz
        # covers showed. Live proof: cdn*.manhwature.com cover files
        # are gone (404 direct and via i0.wp.com), s3.imgkomik.xyz
        # signed covers answer 502, cdn.imgkomik.xyz/komikcast03.com
        # serves HTML. Dead covers are replaced from the Shinigami
        # catalogue on exact normalised title/alternative-title
        # match (19/26 dead latest+popular covers repaired live).
        root = os.path.join(os.path.dirname(__file__), "..")
        src = open(os.path.join(root, "src/id/komikav/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/komikavtr/KomikAv.kt")).read()
        self.assertIn("repairDeadCovers", src)
        self.assertIn('"manhwature.com" in lower', src)
        self.assertIn('"://s3.imgkomik.xyz/" in lower', src)
        self.assertIn('"imgkomik.xyz/komikcast03.com/" in lower', src)
        self.assertIn("api.shinigami.io/v1/manga/list", src)
        self.assertIn("alternative_title", src)
        self.assertIn("cover_portrait_url", src)
        self.assertIn("normalizeTitle(candidate) == wanted", src)
        meta = [m for m in find_extensions() if m["slug"] == "komikav"][0]
        self.assertGreaterEqual(meta["versionCode"], 5)

    def test_doujindesu_enc_resp_decrypt_20261227(self):
        # Regression 27 Dec 2026 night (user screenshot): Doujindesu
        # Terbaru/Jelajahi both "Hasil tidak ditemukan". The API
        # answers {"_enc_resp_": "<hex>"} and the old parser threw
        # instead of decrypting. The SPA bundle carries the scheme:
        # hourly key from a salt (hash + LCG), XOR stream, then
        # decodeURIComponent + JSON.parse. Decrypted payload is a
        # top-level array (cover_url, chapters[], manga_genres[]),
        # pagination is limit/offset with x-total-count, reader
        # images are content_urls[] (signed, Referer required).
        root = os.path.join(os.path.dirname(__file__), "..")
        src = open(os.path.join(root, "src/id/doujindesu/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/doujindesutr/Doujindesu.kt")).read()
        self.assertIn("_enc_resp_", src)
        self.assertIn("decryptEncResp", src)
        self.assertIn("doujindesu-scrapers-cannot-read-this-super-secret-salt-2026-v2", src)
        self.assertIn("1664525", src)
        self.assertIn("1013904223", src)
        self.assertIn("3600000", src)
        self.assertIn("URLDecoder.decode", src)
        self.assertIn('"cover_url"', src)
        self.assertIn('"content_urls"', src)
        self.assertIn('addQueryParameter("offset"', src)
        self.assertIn('addQueryParameter("genre"', src)
        self.assertNotIn("terenkripsi untuk klien non-browser", src)
        meta = [m for m in find_extensions() if m["slug"] == "doujindesu"][0]
        self.assertGreaterEqual(meta["versionCode"], 5)


    def test_bacami_custom_theme_20261227(self):
        # Regression 27 Dec 2026 night (user screenshot): Bacami
        # Populer showed "Tidak ada judul ditemukan (selector .bsx)"
        # on /komik/?order=popular. The site is a custom theme, not
        # MangaThemesia: /komik/ is the detail prefix (archive 301s
        # to /komik-baru/), browse is /custom-search/orderby/
        # popular|latest|title|views/ with article.genre-card,
        # search /search/{q}/, detail /komik/{slug}/ with
        # .chapter-item a.ch-link, reader imageUrls in the
        # configReader script. Live-verified via phone proxy.
        root = os.path.join(os.path.dirname(__file__), "..")
        src = open(os.path.join(root, "src/id/bacami/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/bacamitr/Bacami.kt")).read()
        self.assertNotIn("MangaThemesiaSource", src)
        self.assertIn("/custom-search/", src)
        self.assertIn('doc.select("article.genre-card")', src)
        self.assertIn("imageUrls", src)
        self.assertIn('doc.select(".chapter-item a.ch-link")', src)
        meta = [m for m in find_extensions() if m["slug"] == "bacami"][0]
        self.assertGreaterEqual(meta["versionCode"], 5)


    def test_ainzscans_cover_host_rewrite_20261227(self):
        # Regression 27 Dec 2026 night (user screenshot): every
        # Ainz Scans cover was empty in Terbaru/Jelajahi. The API
        # returns poster_image_url on api.ainzscans01.com /
        # adminv2.ainzscans01.com (some http://); those hosts cut
        # the connection for image loads (live-probed: remote end
        # closed, all UA/Referer variants). The site itself serves
        # the same /api/uploads/... path from v1.ainzscans.uk
        # (detail og:image), answering 200 image/jpeg|webp, so
        # covers must be rewritten to baseUrl. Older wp-content
        # covers (2/60 sampled) keep their original URL.
        root = os.path.join(os.path.dirname(__file__), "..")
        src = open(os.path.join(root, "src/id/ainzscans/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/ainzscanstr/AinzScans.kt")).read()
        self.assertIn("private fun coverUrl", src)
        self.assertIn('url.indexOf("/api/uploads/")', src)
        self.assertIn("baseUrl + url.substring(idx)", src)
        self.assertIn("thumbnail_url = coverUrl(", src)
        meta = [m for m in find_extensions() if m["slug"] == "ainzscans"][0]
        self.assertGreaterEqual(meta["versionCode"], 5)

    def test_holotoon_reader_sec_ch_ua_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Holotoon reader
        # failed "Gagal untuk menembus Cloudflare" even after opening
        # WebView, while browse/detail worked. Live-probed via phone
        # proxy: /read/... answers 403 "Just a moment" to plain
        # requests, Accept-only and Sec-Fetch-only still 403, but
        # adding the sec-ch-ua client hint alone flips it to 200
        # (60 panels). The extension must send a Chrome-Android UA
        # plus sec-ch-ua client hints. Reader pages are the
        # /image/comic/ panels only (header/footer/cover/ads are not
        # pages); novel chapters are article.novel-content text and
        # must error honestly instead of returning cover/footer.
        root = os.path.join(os.path.dirname(__file__), "..")
        src = open(os.path.join(root, "src/id/holotoon/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/holotoontr/Holotoon.kt")).read()
        self.assertIn('"sec-ch-ua"', src)
        self.assertIn('"sec-ch-ua-mobile"', src)
        self.assertIn('"sec-ch-ua-platform"', src)
        self.assertIn("Chrome/131.0.0.0 Mobile Safari/537.36", src)
        self.assertIn("/image/comic/", src)
        self.assertIn("novel-content", src)
        meta = [m for m in find_extensions() if m["slug"] == "holotoon"][0]
        self.assertGreaterEqual(meta["versionCode"], 6)

    def test_holotoon_api_reader_20261228(self):
        # Batch C 28 Dec 2026: /read/... HTML is behind a Cloudflare
        # rule (403 "Just a moment" for plain clients on both VM and
        # phone-proxy egress; sec-ch-ua hint flips it to 200), but
        # /api/reader/<slug>/chapter-N is not challenged at all and
        # returns pages[].imagePath; it only needs the age-consent
        # cookie (403 age_consent_required without it, 429 when
        # hammered). API is primary, HTML reader stays as fallback.
        root = os.path.join(os.path.dirname(__file__), "..")
        src = open(os.path.join(root, "src/id/holotoon/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/holotoontr/Holotoon.kt")).read()
        self.assertIn("/api/reader/", src)
        self.assertIn("age_consent_required", src)
        self.assertIn("imagePath", src)
        self.assertIn("https://holo.imgsvr.my.id", src)
        self.assertIn("apiPageList(chapter, url)", src)
        meta = [m for m in find_extensions() if m["slug"] == "holotoon"][0]
        self.assertGreaterEqual(meta["versionCode"], 7)

class MegaUpdate20261228Test(unittest.TestCase):

    def test_fropi_dedicated_parser_20261229(self):
        # Regression 29 Dec 2026 06:17 WITA (user screenshot):
        # Fropi chapter names had the date glued on ("Chapter 90
        # 07.12.2026"), every date showed today, 83 of 93 chapters
        # missing. Generic engine scraped the Next.js detail page
        # whose SSR renders only the newest ~10 chapter cards.
        # Dedicated parser on the site JSON API: /api/v1/series
        # (sort=popularity|updated, q=, cursor), /api/v1/series/
        # <slug>, /chapters cursor-followed (93 live, ch.90
        # publishedAt 2026-12-07), reader /chapters/<id> pages
        # (21 live). CDN needs fropi.net Referer (403 without).
        src = self.read(
            "lib-multisrc/fropi/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/fropi/FropiSource.kt")
        for needle in ("HostLock.verify()", "/api/v1/series",
                       "sort=popularity", "sort=updated",
                       "nextCursor", "publishedAt", '"pages"',
                       '"Chapter " + formatNumber'):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions() if m["slug"] == "fropi"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/en/fropi/build.gradle.kts")
        self.assertIn("lib-multisrc:fropi", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_eggporncomics_dedicated_parser_20261229(self):
        # Regression 29 Dec 2026 (user screenshot): Latest empty,
        # generic engine probed WordPress /series/?page=1 -> 404.
        # eggporncomics.com is a custom Yii gallery site: listing
        # /latest-comics?page=N cards .grid-item .preview
        # a[href^=/comics/] .name + thumb300_ cover, search POST
        # /search?page=N SearchForm[query], detail gallery thumbs
        # /images/postImg/<id>/thumb300_<n>.webp, reader full image
        # is the same path without thumb300_ (verified live via
        # impit_tls + phone proxy: latest 20 cards, search "lucy"
        # 20 cards + page 2, detail 14 pages, big gallery 110
        # thumbs, full image HTTP 200). No popular listing exists
        # on the site, so Popular reuses /latest-comics.
        src = self.read(
            "lib-multisrc/eggporncomics/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/eggporncomics/EggporncomicsSource.kt")
        for needle in ("HostLock.verify()", "/latest-comics?page=",
                       ".grid-item", ".preview a[href^=/comics/]",
                       "SearchForm[query]", "thumb300_",
                       "a[href*=/comics-tag/]"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "eggporncomics"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/en/eggporncomics/build.gradle.kts")
        self.assertIn("lib-multisrc:eggporncomics", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)


    """Mega update 28 Dec 2026 (audit tiga laporan §2/§5).

    Seam: tools.validate()/health_check.classify() behaviour plus the
    same source-grep regression style the rest of this file uses for
    Kotlin that only compiles in CI.
    """

    ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

    def read(self, rel):
        return open(os.path.join(self.ROOT, rel), encoding="utf-8").read()

    def test_komikdewasak_archive_komik_20261229(self):
        # Regression 29 Dec 2026 06:32 WITA (user screenshot):
        # Popular stuck at 5 titles, no next page. Module used the
        # MangaThemesia default archive /manga/, but komikdewasa.mom
        # archive is /komik/; /manga/?order=popular redirects to one
        # series page whose 5 recommendation cards were parsed, with
        # no pagination. Verified live 29 Dec 2026 via phone proxy:
        # /komik/?order=popular&page=1 and page=2 each 20 .bsx cards
        # + a.next.page-numbers (250 pages), order=update 20 cards,
        # search 10 cards, detail 107 chapters, reader #readerarea
        # noscript page images.
        src = self.read(
            "src/id/komikdewasak/src/main/kotlin/eu/kanade/"
            "tachiyomi/extension/id/komikdewasaktr/KomikDewasak.kt")
        self.assertIn('archivePath = "komik"', src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "komikdewasak"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 6)

    def test_komikdewasak_reader_ads_20261229(self):
        # Regression 29 Dec 2026 16:22 WITA (user screenshot): slot
        # banners inside the reader pages. komikdewasa.mom wraps
        # #readerarea in sponsor blocks (go.linksaya.com, Biolink,
        # .gif banners) inside the article body, so the shared
        # generic reader scan returned pages + ads and won the
        # largest-list pick. Real pages live under
        # /uploads/manga-images/ (verified live: 16/18/31 pages on
        # three chapters, ads excluded). Fix is scoped to this
        # module only; the shared lib is untouched.
        src = self.read(
            "src/id/komikdewasak/src/main/kotlin/eu/kanade/"
            "tachiyomi/extension/id/komikdewasaktr/KomikDewasak.kt")
        self.assertIn("override suspend fun getPageList", src)
        self.assertIn("/uploads/manga-images/", src)
        self.assertIn("go.linksaya.com", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "komikdewasak"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 8)


    def test_gensura_dedicated_parser_20261229(self):
        # Regression 29 Dec 2026 06:19 WITA (user screenshot):
        # Gensura detail 0 chapters. Generic engine on a Django
        # mangareader gallery site: pages at /manga/<slug>/<n>/,
        # no chapter links. Dedicated parser: /newest/,
        # /most-popular/, /search/?q=, one Gallery chapter,
        # reader from detail -t.webp thumbnails stripped to full.
        # Verified live 29 Dec 2026: newest 42 cards, search
        # "b-kyuu" 6, screenshot title 94 pages, cover/page 200.
        src = self.read(
            "lib-multisrc/gensura/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/gensura/GensuraSource.kt")
        for needle in ("HostLock.verify()", "most-popular",
                       "newest", "search/?q=", "-t.webp",
                       "Gallery ("):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions() if m["slug"] == "gensura"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/en/gensura/build.gradle.kts")
        self.assertIn("lib-multisrc:gensura", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def kt_files(self):
        import glob as _glob
        return (_glob.glob(os.path.join(self.ROOT, "src/**/*.kt"), recursive=True)
                + _glob.glob(os.path.join(self.ROOT, "lib-multisrc/**/*.kt"), recursive=True))

    def test_mangathemesia_search_uses_paged(self):
        # EXT-B1-001: WordPress search paginates with "paged"; "page"
        # made search page 2+ repeat page 1 on all 26 themesia sources.
        src = self.read("lib-multisrc/mangathemesia/src/main/kotlin/eu/kanade/"
                        "tachiyomi/multisrc/mangathemesia/MangaThemesiaSource.kt")
        search = src.split("getSearchManga")[1].split("private fun browseUrl")[0]
        # AE P14-701: query+filter goes through browseUrl; plain query
        # search still uses WP "paged" (in search or its helper).
        self.assertIn('addQueryParameter("paged"', src)
        self.assertNotIn('addQueryParameter("page"', search)

    def test_shared_opttext_no_raw_optstring(self):
        # optString on explicit JSON null yields the text "null" on the
        # owner's Android 11 (CosmicScans 0-chapter bug). One shared
        # optText in the hostlock lib (every extension bundles it);
        # raw optString anywhere else is banned by the validator.
        helper = self.read("lib-multisrc/hostlock/src/main/kotlin/eu/kanade/"
                           "tachiyomi/multisrc/hostlock/JsonText.kt")
        self.assertIn("fun JSONObject.optText", helper)
        self.assertIn("isNull(key)", helper)
        self.assertIn('!= "null"', helper)
        for kt in self.kt_files():
            if kt.endswith("hostlock/JsonText.kt"):
                continue
            self.assertNotIn(".optString(", self.read(os.path.relpath(kt, self.ROOT)), kt)

    def test_scaffold_version_id_2(self):
        self.assertIn('"versionId": 2', self.read("tools/new_source.py"))

    def test_shared_retry_5xx_429(self):
        helper = self.read("lib-multisrc/hostlock/src/main/kotlin/eu/kanade/"
                           "tachiyomi/multisrc/hostlock/HttpRetry.kt")
        self.assertIn("awaitSuccessRetry", helper)
        self.assertIn("Retry-After", helper)
        for code in ("429", "500", "502", "503", "504"):
            self.assertIn(code, helper)
        # Only idempotent reads retry; a POST must never be replayed.
        self.assertIn('"GET"', helper)
        for kt in self.kt_files():
            if "/hostlock/" in kt:
                continue
            self.assertNotIn(".awaitSuccess()", self.read(os.path.relpath(kt, self.ROOT)), kt)

    def test_health_check_reads_content(self):
        from tools.health_check import classify
        # A 200 that is a Cloudflare challenge / parked page is not OK.
        self.assertEqual(classify(200, "<title>Just a moment...</title>"), "WARN")
        self.assertEqual(classify(200, "cf-challenge"), "WARN")
        self.assertEqual(classify(200, ""), "FAIL")
        self.assertEqual(classify(200, "<html><body>komik</body></html>"), "OK")
        self.assertEqual(classify(403, "blocked"), "WARN")
        self.assertEqual(classify(429, "slow down"), "WARN")
        self.assertEqual(classify(503, "down"), "FAIL")
        self.assertEqual(classify(404, "gone"), "FAIL")

    def _fixture(self, td, kt_body, settings=True, gradle_extra=""):
        """Minimal one-extension repo that validate(root) can judge."""
        import struct as _struct
        mod = os.path.join(td, "src", "id", "fixture")
        os.makedirs(os.path.join(mod, "src/main/kotlin/eu/kanade/tachiyomi/extension/id/fixturetr"))
        for dpi in ("mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"):
            os.makedirs(os.path.join(mod, "src/main/res", f"mipmap-{dpi}"))
            open(os.path.join(mod, "src/main/res", f"mipmap-{dpi}", "ic_launcher.png"), "wb").write(b"x")
        png = b"\x89PNG\r\n\x1a\n" + b"\x00" * 8 + _struct.pack(">II", 256, 256) + b"\x00" * 32
        open(os.path.join(mod, "icon.png"), "wb").write(png)
        json.dump({"name": "Fixture", "slug": "fixture",
                   "pkg": "eu.kanade.tachiyomi.extension.id.fixturetr",
                   "lang": "id", "versionCode": 1, "libVersion": "1.6",
                   "contentWarning": "SAFE",
                   "sources": [{"name": "Fixture", "lang": "id",
                                "baseUrl": "https://example.com", "versionId": 2}]},
                  open(os.path.join(mod, "extension.json"), "w"))
        open(os.path.join(mod, "build.gradle.kts"), "w").write(
            'dependencies { implementation(project(":lib-multisrc:hostlock")) }\n' + gradle_extra)
        open(os.path.join(mod, "src/main/AndroidManifest.xml"), "w").write(
            '<manifest xmlns:android="http://schemas.android.com/apk/res/android">'
            '<uses-feature android:name="tachiyomi.extension" />'
            '<meta-data android:name="tachiyomi.extension.class" android:value=".Fixture" />'
            '<meta-data android:name="tachiyomix.extensionLib" android:value="1.6" />'
            '<meta-data android:name="tachiyomix.contentWarning" android:value="0" /></manifest>')
        open(os.path.join(mod, "src/main/kotlin/eu/kanade/tachiyomi/extension/id/fixturetr/Fixture.kt"), "w").write(
            "package eu.kanade.tachiyomi.extension.id.fixturetr\n" + kt_body)
        if settings:
            open(os.path.join(td, "settings.gradle.kts"), "w").write(
                'include(":lib-multisrc:hostlock")\ninclude(":src:id:fixture")\n')
        lib = os.path.join(td, "lib-multisrc/hostlock")
        os.makedirs(lib, exist_ok=True)
        return td

    def test_validator_hostlock_not_comment_grep(self):
        # EXT-B1-007: "// HostLock.verify()" in a comment must not pass,
        # and a module missing from settings.gradle.kts must fail
        # (EXT-B1-009) instead of silently never building.
        with tempfile.TemporaryDirectory() as td:
            self._fixture(td, "class Fixture { init { HostLock.verify() } }\n")
            self.assertEqual(validate(td), [])
        with tempfile.TemporaryDirectory() as td:
            self._fixture(td, "// HostLock.verify()\nclass Fixture\n")
            self.assertTrue(any("host lock" in e for e in validate(td)), validate(td))
        with tempfile.TemporaryDirectory() as td:
            self._fixture(td, "class Fixture { init { HostLock.verify() } }\n",
                          settings=False)
            open(os.path.join(td, "settings.gradle.kts"), "w").write(
                'include(":lib-multisrc:hostlock")\n')
            self.assertTrue(any("settings" in e for e in validate(td)), validate(td))
        with tempfile.TemporaryDirectory() as td:
            # Raw optString in code fails; mentioning it in a comment is fine.
            self._fixture(td, "class Fixture { init { HostLock.verify() } "
                              "fun f(o: org.json.JSONObject) = o.optString(\"x\") }\n")
            self.assertTrue(any("optString" in e for e in validate(td)), validate(td))
        with tempfile.TemporaryDirectory() as td:
            self._fixture(td, "// never use optString here\n"
                              "class Fixture { init { HostLock.verify() } }\n")
            self.assertEqual(validate(td), [])

    def test_thrivemoe_popular_fallback_20261228(self):
        # Live 28 Dec 2026 (impit): home __NEXT_DATA__ terpopuler=[]
        # and terbaru=[], only thrive=[10 titles]; /search res=[]
        # even for an existing title and /genre/<slug> 404s. Popular
        # threw "empty popular list" and Jelajahi showed no results
        # (user screenshots). Popular must fall back to the thrive
        # list, search must fall back to local title matching, and
        # genre must fall back to detail tags + rec[] tags instead
        # of the dead site routes.
        src = self.read("src/id/thrivemoe/src/main/kotlin/eu/kanade/"
                        "tachiyomi/extension/id/thrivemoetr/ThriveMoe.kt")
        for needle in ("homeMangas", "genreFallback", "rec"):
            self.assertIn(needle, src)
        self.assertNotIn('throw IOException("Daftar populer kosong', src)

    def test_sektekomik_colorlib_grid_20261228(self):
        # Regression 28 Dec 2026 (user screenshots): Sekte Komik
        # Populer/Terbaru/Jelajahi all empty ("Tidak ada hasil" on
        # /manga). First build guessed a sektedoujin-style API plus
        # generic anchor cards; real site is Colorlib-Anime: grid
        # cards .col-6 .product__item, title in h5 link text, cover
        # in .set-bg[data-setbg] (no img), chapters
        # /manga/{slug}/ch/{n}, reader .read-img img. Live via
        # cfbypass: old logic 0 titles/0 chapters on real HTML, new
        # logic 24 cards with covers, 972 chapters, 65 reader pages.
        src = self.read("src/id/sektekomik/src/main/kotlin/eu/kanade/"
                        "tachiyomi/extension/id/sektekomiktr/SekteKomik.kt")
        for needle in (".col-6 .product__item", "data-setbg",
                       ".anime__details__episodes a.chapter-item",
                       ".read-img img", 'addQueryParameter("categorie"',
                       'addQueryParameter("search"', "/ch/(["):
            self.assertIn(needle, src)
        self.assertNotIn("/api/latest", src)
        self.assertNotIn("parseCards", src)
        meta = [m for m in find_extensions() if m["slug"] == "sektekomik"][0]
        self.assertGreaterEqual(meta["versionCode"], 6)



    def test_mirrorkomik_maintenance_landing_20261228(self):
        # Regression 28 Dec 2026 08:36 WITA (user screenshots, Agen
        # Rahasia Kelas SSS Xv1 ch.1 + Tokyo Kinoko ch.1): reader
        # toast "Tidak ada halaman gambar (listchap)". Live proof:
        # mirrorkomik.info 302-redirects every non-homepage path
        # (detail/chapter/list-update/cari/genre/listchap) to the
        # mirrorkomik.id "Pusat Link Alternatif" landing page, from
        # VM egress, phone-proxy residential IP and a real browser;
        # mirrorinkomik.my.id + mirrorku.my.id redirect the same.
        # OkHttp follows the redirect (200), so the reader parsed
        # the landing page, found no #thisch token and reported
        # empty pages. fetchDocument/listchap must detect the
        # landing page and error honestly as site maintenance.
        src = self.read("src/id/mirrorkomik/src/main/kotlin/eu/kanade/"
                        "tachiyomi/extension/id/mirrorkomiktr/MirrorKomik.kt")
        self.assertIn("Pusat Link Alternatif", src)
        self.assertIn("isLandingPage", src)
        self.assertIn("isLandingBody", src)
        self.assertIn("sedang maintenance", src)
        meta = [m for m in find_extensions() if m["slug"] == "mirrorkomik"][0]
        self.assertGreaterEqual(meta["versionCode"], 10)

    def test_luvyaa_v7_migration_20261228(self):
        # Regression 28 Dec 2026 (user screenshots): v6 site shut
        # down ("Luvyaa versi lama sudah tutup"), everything moved
        # to v7 Astro site; old MangaThemesia parser found no .bsx
        # cards. v7: /komik catalog cards article.catalog-grid-item,
        # /cari?q= search, detail /komik/<id>, chapters /baca/<id>,
        # reader /api/v1/chapters/<id>/images with tile-scrambled
        # pages (v2 grid / v1 strips) descrambled in an interceptor,
        # locked chapters 403 LOCKED_CHAPTER with site message.
        src = self.read("src/id/luvyaa/src/main/kotlin/eu/kanade/"
                        "tachiyomi/extension/id/luvyaatr/Luvyaa.kt")
        for needle in ("https://v7.luvyaa.co",
                       "article.catalog-grid-item",
                       "/api/v1/chapters/",
                       "x-view-ctx",
                       "LOCKED_CHAPTER",
                       "CHALLENGE_REQUIRED",
                       "descramble",
                       "1831565813",
                       "comic-synopsis-text"):
            self.assertIn(needle, src)
        self.assertNotIn("v6.luvyaa.co", src)
        self.assertNotIn("MangaThemesiaSource", src)
        meta = [m for m in find_extensions() if m["slug"] == "luvyaa"][0]
        self.assertGreaterEqual(meta["versionCode"], 6)
        self.assertEqual(meta["sources"][0]["baseUrl"],
                         "https://v7.luvyaa.co")

    def test_sektedoujin_genre_split_20261228(self):
        # Regression 28 Dec 2026 (user screenshot, A Game of Desire):
        # detail genre chip showed "Adult,Fantasy,Mature,Seinen,Smut"
        # as ONE chip. API sends genres comma-joined WITHOUT spaces;
        # the app splits genre chips on ", ", so the raw string must
        # be split on "," and rejoined with ", " (list + detail).
        src = self.read("src/id/sektedoujin/src/main/kotlin/eu/kanade/"
                        "tachiyomi/extension/id/sektedoujintr/SekteDoujin.kt")
        self.assertIn("private fun genreList", src)
        self.assertGreaterEqual(src.count("genreList("), 3)
        self.assertNotIn('listOf(item.optText("genres")', src)
        self.assertNotIn("created.genre = listOf(", src)
        meta = [m for m in find_extensions() if m["slug"] == "sektedoujin"][0]
        self.assertGreaterEqual(meta["versionCode"], 6)

    def test_english_all_sources_20261228(self):
        # 28 Dec 2026 owner order: ALL English sources from Keiyoushi
        # (604 en) + Cursed extras (E-Hentai/Hitomi/NHentai/Pururin/
        # Hentai20/Hentai2Read); MangaDex en already existed.
        exts = find_extensions()
        en = [m for m in exts if m["lang"] == "en"]
        # Owner-ordered deletions 28 Dec 2026 (furry/futanari/yaoi/
        # Read-<title>/League etc., then hundreds more by name all
        # afternoon) dropped en 610 -> 447 and total below 2700,
        # which broke Publish catalog validate. Floors keep
        # headroom for further owner deletions while still
        # catching a catastrophic accidental wipe.
        self.assertGreaterEqual(len(en), 350)
        names = {m["sources"][0]["name"] for m in en}
        for needle in ("Asura Scans", "MangaFire", "E-Hentai", "NHentai",
                       "Hitomi", "Hentai2Read"):
            self.assertIn(needle, names)
        generic = self.read(
            "lib-multisrc/genericen/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/genericen/GenericEnSource.kt")
        self.assertIn("HostLock.verify()", generic)
        self.assertIn("m_orderby", generic)
        self.assertIn("ts_reader", generic)
        self.assertGreaterEqual(len(exts), 2000)

    def test_ehentai_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): E-Hentai Terbaru
        # and Jelajahi both "Hasil tidak ditemukan". All 17 language
        # modules used the generic engine (Madara/MangaThemesia
        # cards), which matches nothing in E-Hentai's table.itg
        # markup. Dedicated lib-multisrc/ehentai parser, live via
        # impit: /popular 60 cards with covers (data-src, src is a
        # data: placeholder), language:english search 25 cards,
        # gallery #gn/#taglist/#gdt /s/ links, reader #img.
        src = self.read(
            "lib-multisrc/ehentai/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/ehentai/EHentaiSource.kt")
        for needle in ("HostLock.verify()", ".itg > tbody > tr",
                       ".gl3c > a", "data-src", "language:",
                       "a#unext", "#taglist", "#gdt a[href*=/s/]",
                       'selectFirst("#img")', "getImageUrl"):
            self.assertIn(needle, src)
        eh = [m for m in find_extensions() if m["slug"] == "ehentai"]
        self.assertEqual(len(eh), 17)
        for meta in eh:
            self.assertGreaterEqual(meta["versionCode"], 2)
            gradle = self.read(
                f"src/{meta['lang']}/ehentai/build.gradle.kts")
            self.assertIn("lib-multisrc:ehentai", gradle)
            self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_ehentai_other_none_language_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): E-Hentai "other"
        # Terbaru "Tidak ada hasil — language:other". Live via impit:
        # language:other and language:none both "No hits found" (no
        # such tags); language:english/speechless 25 cards. "other"
        # must query translated minus the 15 known languages (25
        # cards, mostly ukrainian etc.), "none" = speechless.
        src = self.read(
            "lib-multisrc/ehentai/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/ehentai/EHentaiSource.kt")
        self.assertIn('"other" ->', src)
        self.assertIn("language:translated", src)
        self.assertIn("-language:english", src)
        self.assertIn('"none" -> "language:speechless"', src)
        self.assertNotIn('"language:$languageTag"', src)
        for lang in ("other", "none"):
            meta = json.loads(self.read(
                f"src/{lang}/ehentai/extension.json"))
            self.assertGreaterEqual(meta["versionCode"], 3)

    def test_luscious_album_chapter_20261228(self):
        # Regression 28 Dec 2026 (user screenshot, Christmas Special):
        # detail showed "0 bab / Tidak ada bab yang ditemukan". All 12
        # language modules used the generic engine, which looks for
        # chapter anchors; a Luscious album IS the chapter (picture
        # grid /pictures/album/... links, ?page=N pagination, thumbs
        # .315x0/.320x0 upgraded to .640x0). Dedicated parser in
        # lib-multisrc/luscious, verified live via impit + phone proxy.
        src = self.read(
            "lib-multisrc/luscious/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/luscious/LusciousSource.kt")
        for needle in ("HostLock.verify()", "albumCardOuterLink",
                       "/pictures/album/", "?page=", ".640x0.",
                       "search_query", "/languages/", "pictures"):
            self.assertIn(needle, src)
        lu = [m for m in find_extensions() if m["slug"] == "luscious"]
        self.assertEqual(len(lu), 12)
        for meta in lu:
            self.assertGreaterEqual(meta["versionCode"], 2)
            gradle = self.read(
                f"src/{meta['lang']}/luscious/build.gradle.kts")
            self.assertIn("lib-multisrc:luscious", gradle)
            self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_webcomics_nuxt_routes_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Terbaru empty,
        # generic engine tried /series/?page=1 -> HTTP 404. Webcomics
        # is a Nuxt site: /<lang>/genres/all/all/hottest|newest/<page>
        # (localized redirects), cards a[href=/<lang>/<genre>/<slug>/
        # <24hex>] with .home-card-title, chapters page
        # /<lang>/chapters/<slug>/<id>, reader payload filenames
        # *_cpImg.webp on imgg.mangaina.com. Dedicated parser in
        # lib-multisrc/webcomics, verified live via impit_tls.
        src = self.read(
            "lib-multisrc/webcomics/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/webcomics/WebcomicsSource.kt")
        for needle in ("HostLock.verify()", "genres/all/all/hottest",
                       "genres/all/all/newest", "home-card-title",
                       "/chapters/", "_cpImg", "imgg.mangaina.com",
                       "search?q="):
            self.assertIn(needle, src)
        wc = [m for m in find_extensions() if m["slug"] == "webcomics"]
        self.assertEqual(len(wc), 5)
        for meta in wc:
            self.assertGreaterEqual(meta["versionCode"], 2)
            gradle = self.read(
                f"src/{meta['lang']}/webcomics/build.gradle.kts")
            self.assertIn("lib-multisrc:webcomics", gradle)
            self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_manga18_club_me_reader_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Manga18.Club
        # chapter -> "no page images found", blank cover, unknown
        # author. Live check (scrapling_tls + phone proxy): page
        # URLs exist only as base64 slides_p_path array injected
        # into .chapter_boxImages (48 pages, cdn.manga18.club);
        # detail info is .detail_listInfo .item > .info_label +
        # .info_value; cover is .detail_avatar img (og:image host
        # azmin.* dead). Manga18.me reader is .read-content img
        # (40 pages), also unmatched before.
        src = self.read(
            "lib-multisrc/genericen/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/genericen/GenericEnSource.kt")
        for needle in ("slides_p_path", "SLIDES_PATH_REGEX",
                       "parseSlidesPath", ".read-content img",
                       ".chapter_boxImages img", ".detail_avatar img",
                       ".detail_listInfo .item", ".info_label",
                       ".info_value"):
            self.assertIn(needle, src)
        for slug, count in (("manga18club", 1), ("manga18me", 2)):
            metas = [m for m in find_extensions() if m["slug"] == slug]
            self.assertEqual(len(metas), count, slug)
            for meta in metas:
                self.assertGreaterEqual(meta["versionCode"], 2, slug)

    def test_mangabolt_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): MangaBolt Jelajahi
        # "Hasil tidak ditemukan", detail Fairy Tail 0 bab HTTP 429.
        # Generic engine probes 8 WordPress URLs before homepage on a
        # custom site (/directory, /recent, /series/<id>/<slug>,
        # /chapters/<id>), tripping rate limit; detail then 429s.
        # Dedicated parser, live via impit_tls: featured cards home,
        # .series-card directory/search, .release-row recent,
        # li[data-chapter-entry] chapters, figure.page-slot reader.
        src = self.read(
            "lib-multisrc/mangabolt/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/mangabolt/MangaBoltSource.kt")
        for needle in ("HostLock.verify()", "featured-card",
                       ".series-card", ".release-row", "/directory",
                       "/recent", "data-chapter-entry",
                       "figure.page-slot", "series-description"):
            self.assertIn(needle, src)
        self.assertNotIn('addQueryParameter("m_orderby"', src)
        metas = [m for m in find_extensions() if m["slug"] == "mangabolt"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/en/mangabolt/build.gradle.kts")
        self.assertIn("lib-multisrc:mangabolt", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_4khd_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): 4KHD Terbaru
        # "no titles parsed", last error HTTP 404 /series/?page=1.
        # 4KHD is a plain WordPress photo-album site, not a manga
        # theme: cards are li.wp-block-post linking
        # /content/<yy>/<slug>.html (generic CARD_SELECTORS and the
        # /manga|series|... anchor fallback match none of them, so
        # even the homepage strategy parsed 0 titles). Live via
        # impit_tls: latest = /[/page/N] (12 cards), popular =
        # /pages/popular[/page/N], search = /search/<q>[/page/N]
        # (?s= 302-redirects there), detail title is
        # .wp-block-post-title (h1 is the site logo), one album =
        # one chapter, reader images .entry-content img split over
        # WP sub-pages <post>.html/2../4 (20+20+20+13 = 73 photos).
        src = self.read(
            "lib-multisrc/fourkhd/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/fourkhd/FourKhdSource.kt")
        for needle in ("HostLock.verify()", "li.wp-block-post",
                       "/pages/popular", "/search/",
                       ".wp-block-post-title", ".entry-content img",
                       ".page-links a.page-numbers"):
            self.assertIn(needle, src)
        self.assertNotIn('addQueryParameter("m_orderby"', src)
        metas = [m for m in find_extensions() if m["slug"] == "4khd"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/4khd/build.gradle.kts")
        self.assertIn("lib-multisrc:fourkhd", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_enam_sumber_indo_20261228(self):
        # with data-start chapter offsets + sequential
        # /img/img{id}_{page}.webp pages; doujinmanhwa JSON API
        # /api/public-comics + /api/public-comic?slug=;
        # komikdoujin .komik-card /series/ + /chapter/;
        # webkomikdewasa MangaThemesia .bsx + ts_reader (generic).
        want = {
            "indokomik": "https://indokomik.com",
            "webkomikdewasa": "https://webkomikdewasa.top",
            "komikdoujin": "https://komikdoujin.com",
            "doujinmanhwa": "https://www.doujinmanhwa.com",
        }
        metas = {m["slug"]: m for m in find_extensions()
                 if m["slug"] in want and m["lang"] == "id"}
        self.assertEqual(sorted(metas), sorted(want))
        for slug, base in want.items():
            self.assertEqual(metas[slug]["sources"][0]["baseUrl"], base)
            self.assertEqual(metas[slug]["sources"][0]["versionId"], 2)
        arsip = self.read(
            "lib-multisrc/arsipbab/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/arsipbab/ArsipBabSource.kt")
        self.assertIn("data-start", arsip)
        self.assertIn("numberOfPages", arsip)
        doujin = self.read(
            "src/id/doujinmanhwa/src/main/kotlin/eu/kanade/tachiyomi/"
            "extension/id/doujinmanhwatr/DoujinManhwa.kt")
        self.assertIn("/api/public-comics", doujin)
        self.assertIn("/api/public-comic?slug=", doujin)

    def test_3hentai_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): 3Hentai Terbaru/
        # Jelajahi listed series pages ("Serie .hack", covers mostly
        # missing) and detail showed "0 bab". All 28 language modules
        # used the generic engine, which knows Madara/MangaThemesia
        # cards only. 3hentai.net markup verified live via impit:
        # .doujin-col cards (a.cover /d/<id>, img data-src thumb.jpg,
        # .title), popular = homepage /<page>, latest =
        # /language/<name>/<page> newest-first, search
        # /search?q=language:<name> <query>&page=N, detail h1 +
        # .tag-container fields + Pages + time[datetime], reader
        # thumbs #thumbnail-gallery Nt.jpg -> full N.jpg.
        src = self.read(
            "lib-multisrc/s3hentai/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/s3hentai/S3HentaiSource.kt")
        for needle in ("HostLock.verify()", ".doujin-col", "a.cover",
                       "data-src", "/language/", "language:",
                       ".tag-container", "#thumbnail-gallery",
                       "t.jpg", "Gallery ("):
            self.assertIn(needle, src)
        mods = [m for m in find_extensions() if m["slug"] == "3hentai"]
        self.assertEqual(len(mods), 28)
        for meta in mods:
            self.assertGreaterEqual(meta["versionCode"], 2)
            gradle = self.read(
                f"src/{meta['lang']}/3hentai/build.gradle.kts")
            self.assertIn("lib-multisrc:s3hentai", gradle)
            self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_allporncomicsco_flag_badge_title_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): AllPornComics.co
        # grid titles were just flag emoji (US/India). Madara cards
        # put a language badge anchor FIRST inside the h3:
        # <a href="/comic-tag/english/"><span
        # class="manga-title-badges"><span class="text">FLAG</span>
        # </span></a> then the real title anchor. parseCard took
        # selectFirst("h3 a") = the badge, and cleanTitle accepted
        # the flag (4 UTF-16 units, not junk-listed). Fix: skip
        # badge anchors when picking the card title and reject
        # emoji/symbol-only titles in cleanTitle; bump the module
        # so the phone gets the fixed engine.
        generic = self.read(
            "lib-multisrc/genericen/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/genericen/GenericEnSource.kt")
        self.assertIn("manga-title-badges", generic)
        self.assertIn("isLetterOrDigit", generic)
        metas = [m for m in find_extensions()
                 if m["slug"] == "allporncomicsco"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)



    def test_buondua_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Buon Dua Terbaru
        # "no titles parsed", last error HTTP 404 /series/?page=1.
        # Buon Dua is a Joomla photo-album site, not a manga theme:
        # cards are .items-row (.item-thumb img + .page-header a),
        # latest = /?start=N, popular = /hot?start=N, search =
        # /?search=<q>&start=N (20 cards/page, verified live via
        # impit_tls). One album = one chapter; reader images are
        # .article-fulltext img split over ?page=1..14 (272 photos),
        # related .items-row cards on the detail page excluded.
        src = self.read(
            "lib-multisrc/buondua/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/buondua/BuonDuaSource.kt")
        for needle in ("HostLock.verify()", ".items-row",
                       ".article-fulltext img", "/hot", "start=",
                       "search=", "Album ("):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions() if m["slug"] == "buondua"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/buondua/build.gradle.kts")
        self.assertIn("lib-multisrc:buondua", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)



    def test_asmhentai_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): AsmHentai Terbaru
        # "no titles parsed", last error HTTP 404 /series/?page=1.
        # asmhentai.com is a gallery site, not Madara/MangaThemesia:
        # cards are .preview_item (a /g/<id>/, img.lazy data-src
        # //images.asmhentai.com/.../thumb.jpg, h2.caption), latest =
        # /language/<name>/?page=N (english/japanese/chinese, the
        # module languages), popular = homepage /?page=N, search =
        # /search/?q=<language>, <query> (comma-separated terms,
        # verified live via impit_tls). Detail: h1 + .tags rows +
        # "Pages: N", cover.jpg; one gallery = one chapter; detail
        # only embeds 10 thumbs, so reader synthesizes
        # <base>/<i>.jpg for i=1..N from the first thumb URL
        # (181.jpg of a 181-page gallery verified HTTP 200).
        src = self.read(
            "lib-multisrc/asmhentai/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/asmhentai/AsmHentaiSource.kt")
        for needle in ("HostLock.verify()", ".preview_item",
                       "h2.caption", "/language/", "/search/?q=",
                       "Pages:", "Gallery ("):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions() if m["slug"] == "asmhentai"]
        self.assertEqual(len(metas), 4)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 2, meta["lang"])
            gradle = self.read(
                f"src/{meta['lang']}/asmhentai/build.gradle.kts")
            self.assertIn("lib-multisrc:asmhentai", gradle, meta["lang"])
            self.assertNotIn("lib-multisrc:genericen", gradle, meta["lang"])


    def test_imhentai_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): IMHentai Terbaru/
        # Jelajahi titles all read "Doujinshi" with flag covers.
        # The 8 modules used the generic engine, which took the
        # card's category link (.thumb_cat) as title and the
        # language flag img as cover. imhentai.xxx is a gallery
        # site: cards .thumb, real title h2.gallery_title a
        # (/gallery/<id>/), cover .inner_thumb img.lazy data-src
        # thumb.jpg. Latest = /language/<name>/?page=N (english/
        # japanese/spanish/french/korean/german/russian = module
        # langs), popular = /popular?page=N, search =
        # /search/?key=<q> with per-language flags en/jp/es/fr/
        # kr/de/ru (verified live via scrapling_tls + phone
        # proxy; VM egress times out, Cloudflare challenge).
        # Detail: h1, cover.jpg, .galleries_info rows, "Pages: N";
        # one gallery = one chapter; detail embeds 10 thumbs
        # (<n>t.jpg), reader synthesizes <base>/<i>.jpg 1..N
        # (37.jpg of a 37-page gallery verified HTTP 200).
        src = self.read(
            "lib-multisrc/imhentai/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/imhentai/ImHentaiSource.kt")
        for needle in ("HostLock.verify()", ".thumb",
                       "h2.gallery_title", ".inner_thumb",
                       "/language/", "/popular", "/search/?key=",
                       "Pages:", "Gallery ("):
            self.assertIn(needle, src)
        self.assertNotIn("thumb_cat", src)
        metas = [m for m in find_extensions() if m["slug"] == "imhentai"]
        self.assertEqual(len(metas), 8)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 2, meta["lang"])
            gradle = self.read(
                f"src/{meta['lang']}/imhentai/build.gradle.kts")
            self.assertIn("lib-multisrc:imhentai", gradle, meta["lang"])
            self.assertNotIn("lib-multisrc:genericen", gradle, meta["lang"])


    def test_hentairox_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): HentaiRox Terbaru
        # and Jelajahi showed only two covers titled "Doujinshi" and
        # "Western". The generic engine took the category heading
        # (h3.hr-home-card__cat) as the title; the real title is
        # h2.hr-home-card__title / h2.hr-gallery-card__title linking
        # /gallery/<id>/. Markup verified live via impit_tls +
        # scrapling_tls: latest = /language/<english|japanese>/,
        # popular = /language/<name>/popular/, search =
        # /search/?key=<language>, <query> (comma terms), detail
        # .hr-gallery-metadata + .hr-gallery-pages "N pages", reader
        # /g/<id>/<page>/ with #readerImg (full image extension is
        # not derivable from the .jpg thumb: verified .webp), so
        # getImageUrl resolves it lazily.
        src = self.read(
            "lib-multisrc/hentairox/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/hentairox/HentaiRoxSource.kt")
        for needle in ("HostLock.verify()", ".hr-gallery-card",
                       ".hr-home-card", "__title", "/language/",
                       "/popular/", "/search/?key=",
                       ".hr-gallery-pages", "getImageUrl",
                       "#readerImg", "Gallery ("):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions() if m["slug"] == "hentairox"]
        self.assertEqual(len(metas), 3)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 2, meta["lang"])
            gradle = self.read(
                f"src/{meta['lang']}/hentairox/build.gradle.kts")
            self.assertIn("lib-multisrc:hentairox", gradle, meta["lang"])
            self.assertNotIn("lib-multisrc:genericen", gradle, meta["lang"])

    def test_cosplayrule34_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): CosplayRule34
        # Terbaru listed, but detail showed "0 bab" and the next
        # list page toasted "Hasil tidak ditemukan". The module
        # used the generic engine; cosplayrule34.com is a gallery
        # site: .grid-item cards (onclick /post/<id>, cover in
        # background-image, title link, photo-count badge),
        # latest = /?page=N, popular = /top?page=N, search =
        # /search/<q>?page=N, detail h1 + og:image/og:description
        # with "N leaked photos", reader images
        # /images/a/<...>/<n>.webp paginated 2/page in HTML, so
        # pages are synthesized 1..N (verified live: 64.webp 200,
        # 65.webp 404 for post 104067). One post = one chapter.
        src = self.read(
            "src/all/cosplayrule34/src/main/kotlin/eu/kanade/"
            "tachiyomi/extension/all/cosplayrule34tr/"
            "Cosplayrule34.kt")
        for needle in ("HostLock.verify()", ".grid-item",
                       "background-image", "/post/", "/top",
                       "/search/", "?page=", "og:image",
                       "leaked photos", "Album ("):
            self.assertIn(needle, src)
        self.assertNotIn("GenericEnSource", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "cosplayrule34"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/cosplayrule34/build.gradle.kts")
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_comick_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Comick
        # (Unoriginal) Terbaru "no titles parsed", last error
        # HTTP 404 /series/?page=1. comick.live is a custom
        # Laravel/Alpine app, no WordPress themes: popular =
        # /api/comics/top?day=30&type=follow, latest = embedded
        # sv-data recent_add on /home, search = /api/search
        # (Cloudflare-challenged from VM; honest WebView error),
        # detail = embedded comic-data JSON on /comic/<slug>,
        # chapters = /api/comics/<slug>/chapter-list?page=N,
        # reader = /api/comics/<slug>/<hid>-chapter-<chap>-<lang>
        # chapter.images[].url (CDN needs Referer).
        src = self.read(
            "lib-multisrc/comick/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/comick/ComickSource.kt")
        for needle in ("HostLock.verify()", "/api/comics/top",
                       "type=follow", "sv-data", "recent_add",
                       "/api/search", "comic-data", "chapter-list",
                       "images", "Referer"):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "comickunoriginal"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/comickunoriginal/build.gradle.kts")
        self.assertIn("lib-multisrc:comick", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_elitebabes_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Elite Babes
        # Terbaru "no titles parsed", last error HTTP 404
        # /series/?page=1. elitebabes.com is a WordPress photo-
        # album site (masonry theme), not a manga theme: cards
        # ul.list-gallery li figure a[href=/<slug>/] on
        # /sort/popular/ + /sort/newest/ (mpage/N pagination),
        # search /search/post/<q>/, detail h1 + tags, reader
        # ul.list-gallery.static a[href=cdn...jpg] full-size.
        src = self.read(
            "lib-multisrc/elitebabes/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/elitebabes/EliteBabesSource.kt")
        for needle in ("HostLock.verify()", "/sort/popular",
                       "/sort/newest", "mpage", "/search/post/",
                       "list-gallery", "static"):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "elitebabes"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/elitebabes/build.gradle.kts")
        self.assertIn("lib-multisrc:elitebabes", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_foamgirl_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshots): FoamGirl
        # Terbaru showed only the 2 featured-slider albums
        # (Bomi/Lenti) then endless loading, and album detail
        # "[LE] LERB-112B: Lenti (49 photos)" had 0 chapters.
        # FoamGirl is a WordPress CX-UDY photo-album site, not a
        # manga theme: real cards are li.i_list a.meta-title
        # linking /<id>.html (cover img.waitpic data-original),
        # which the generic engine misses (it matched only the
        # header slider). Live via impit_tls: latest = /[/page/N]
        # (20 cards, 2639 pages), search = /?s=<q> (Lenti: 6
        # cards), detail h1 in .item_title with "(90P)" count in
        # span.post_title_topimg, one album = one chapter, reader
        # images #image_div img split 15/page over sub-pages
        # /<id>_2.html../<id>_6.html (90 photos), linked from
        # .nav-links.page_imges a.page-numbers.
        src = self.read(
            "lib-multisrc/foamgirl/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/foamgirl/FoamGirlSource.kt")
        for needle in ("HostLock.verify()", "li.i_list",
                       "a.meta-title", "data-original",
                       ".item_title h1", "post_title_topimg",
                       "#image_div img",
                       ".nav-links.page_imges a.page-numbers"):
            self.assertIn(needle, src)
        self.assertNotIn('addQueryParameter("m_orderby"', src)
        metas = [m for m in find_extensions() if m["slug"] == "foamgirl"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/foamgirl/build.gradle.kts")
        self.assertIn("lib-multisrc:foamgirl", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)



    def test_hentaienvy_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): HentaiEnvy detail
        # showed "0 bab / Tidak ada bab yang ditemukan" for a gallery
        # with 75 pages. All 8 language modules used the generic
        # engine (Madara/MangaThemesia only). Markup verified live
        # via impit_tls: .hnv-gallery-card cards (/gallery/<id>/,
        # .hnv-gallery-card__title a, thumb.jpg cover), latest =
        # /language/<name>/?page=N, popular = homepage /?page=N,
        # search = /search/?key=<q>&page=N, detail h1#gallery-title
        # + .hnv-gallery-entity-group fields + Pages, reader
        # /g/<id>/1/ with #readerPagesJson + data-reader-image-base
        # (page ext per entry, e.g. 75.webp verified HTTP 200).
        src = self.read(
            "lib-multisrc/hentaienvy/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/hentaienvy/HentaiEnvySource.kt")
        for needle in ("HostLock.verify()", ".hnv-gallery-card",
                       ".hnv-gallery-card__title", "/language/",
                       "/search/?key=", "#gallery-title",
                       ".hnv-gallery-entity-group", "readerPagesJson",
                       "data-reader-image-base", "Gallery ("):
            self.assertIn(needle, src)
        self.assertNotIn('addQueryParameter("m_orderby"', src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "hentaienvy"]
        self.assertEqual(len(metas), 8)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 2)
            gradle = self.read(
                f"src/{meta['lang']}/hentaienvy/build.gradle.kts")
            self.assertIn("lib-multisrc:hentaienvy", gradle)
            self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_hentaiclap_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): HentaiClap grid
        # titles were the category ("Artist CG", "Western") and
        # detail showed "0 bab". Card markup puts category h3
        # before the real title a[href^=/gallery/] h2, and the
        # generic engine finds no chapter links. Live via
        # impit_tls: cards .thumb, latest /language/<name>/,
        # popular /language/<name>/popular/, search
        # /search/?key=<q> (global, language: term unsupported),
        # detail h1 + .gt_right_info rows, thumbs #thumbs_container
        # .gb_thumb Nt.jpg but full page extension varies
        # (1.jpg vs 10.webp), so reader reads /read/<id>/<n>/.
        src = self.read(
            "lib-multisrc/hentaiclap/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/hentaiclap/HentaiClapSource.kt")
        for needle in ("HostLock.verify()", '".thumb"',
                       'a[href^=/gallery/] h2', "/popular/",
                       "/search/?key=", ".gt_right_info",
                       "#thumbs_container .gb_thumb a",
                       "/read/"):
            self.assertIn(needle, src)
        self.assertNotIn('addQueryParameter("m_orderby"', src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "hentaiclap"]
        self.assertEqual(len(metas), 8)
        for m in metas:
            self.assertGreaterEqual(m["versionCode"], 2)
            gradle = self.read(
                f"src/{m['lang']}/hentaiclap/build.gradle.kts")
            self.assertIn("lib-multisrc:hentaiclap", gradle)
            self.assertNotIn("lib-multisrc:genericen", gradle)



    def test_hentainame_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Hentai.name
        # Terbaru/Jelajahi showed a single "Last Searches" card
        # with no cover. The all module used the generic engine
        # (Madara/MangaThemesia probes), which matched a homepage
        # sidebar link instead of galleries. Markup verified live
        # 28 Dec 2026 via phone proxy (VM egress + impit/scrapling/
        # alveria/cfbypass all hit Cloudflare; /new/ answered 200
        # with a mobile UA): cards div.gallery a.cover -> /g/<id>/,
        # .caption title, poster_1.webp cover, latest = /new/?p=N
        # (50/page, a.next), search = /search/<q-dashes>/?sort=
        # popular&p=N, detail #bigcontainer h1 + #cover img
        # poster.webp + #info .field-name rows + "N pages" +
        # #info time, reader pages synthesized <cover-dir>/<n>.webp
        # (1.webp and last page verified HTTP 200).
        src = self.read(
            "lib-multisrc/hentainame/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/hentainame/HentaiNameSource.kt")
        for needle in ("HostLock.verify()", "div.gallery",
                       "a.cover", ".caption", "/new/?p=",
                       "/search/", "sort=popular", "#bigcontainer",
                       "#cover img", ".field-name", "a.next",
                       "Gallery ("):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "hentainame"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/hentainame/build.gradle.kts")
        self.assertIn("lib-multisrc:hentainame", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)



    def test_hentaifox_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): HentaiFox detail
        # showed "0 bab" / "Tidak ada bab yang ditemukan". All five
        # modules used the generic engine, which knows no chapter
        # list on this gallery site. Markup verified live via
        # impit_tls: cards .thumb h2.g_title a[href=/gallery/<id>/]
        # cover img data-src thumb.jpg; latest =
        # /language/<name>[/pag/N/] (japanese verified, 20 cards),
        # popular = homepage[/page/2/|/pag/N/], search =
        # /search/?q=<query>&page=N; detail h1 + .cover img
        # cover.jpg + ul.tags/languages/categories a.tag_btn +
        # load_pages hidden input (147 on the sample), one gallery
        # = one chapter; reader /g/<id>/1/ img#gimg data-src
        # .../1.webp, pages synthesized 1..load_pages (page 147
        # reader verified same .webp pattern; detail only embeds
        # the first 10 thumbs, rest behind load_all JS).
        src = self.read(
            "lib-multisrc/hentaifox/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/hentaifox/HentaiFoxSource.kt")
        for needle in ("HostLock.verify()", ".thumb", ".g_title",
                       "/language/", "/search/?q=", ".cover img",
                       "load_pages", "img#gimg", "Gallery ("):
            self.assertIn(needle, src)
        self.assertNotIn('addQueryParameter("m_orderby"', src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "hentaifox"]
        self.assertEqual(len(metas), 5)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 2)
        for lang in ("all", "en", "ja", "zh", "ko"):
            gradle = self.read(f"src/{lang}/hentaifox/build.gradle.kts")
            self.assertIn("lib-multisrc:hentaifox", gradle)
            self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_hentaihand_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): HentaiHand
        # detail loads (title/cover/description) but "0 bab".
        # hentaihand.com is a JSON-API gallery site, not a manga
        # theme: the generic engine has no chapter links to find.
        # API shape verified from upstream Keiyoushi multisrc
        # theme (site itself is hard-Cloudflare from VM + phone
        # proxy, impit/scrapling/alveria all 403 "Just a moment";
        # on the phone the generic listing already loaded, so
        # WebView clearance + same UA reaches the API too):
        # GET /api/comics?page=&sort=popularity|uploaded_at
        # &languages[-1]=<id> -> {data:[{slug,title,image_url}],
        # next_page_url}; GET /api/comics/<slug> -> detail +
        # single gallery chapter; GET /api/comics/<slug>/images
        # -> {images:[{page,source_url}]}. Language ids per
        # module from upstream factory (en=2,27 id=38 ja=3,29...).
        src = self.read(
            "lib-multisrc/hentaihand/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/hentaihand/HentaiHandSource.kt")
        for needle in ("HostLock.verify()", "/api/comics",
                       "sort", "popularity", "uploaded_at",
                       "languages[", "/images", "source_url",
                       "next_page_url", "Gallery ("):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "hentaihand"]
        self.assertEqual(len(metas), 33)
        for m in metas:
            self.assertGreaterEqual(m["versionCode"], 2)
        gradle = self.read("src/en/hentaihand/build.gradle.kts")
        self.assertIn("lib-multisrc:hentaihand", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_cosplaytele_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): CosplayTele
        # Terbaru "no titles parsed", last error HTTP 404
        # /series/?page=1. cosplaytele.com is a WordPress cosplay
        # gallery blog, not a manga theme: cards .col.post-item
        # (h5.post-title a + img.wp-post-image, /page/N/), popular
        # = /24-hours/ top-view page, search = /?s=<q>
        # (+/page/N/?s=<q>), one post = one chapter, reader =
        # .entry-content img.attachment-full (73 photos live,
        # related-post thumbnails excluded by the class).
        src = self.read(
            "lib-multisrc/cosplaytele/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/cosplaytele/CosplayTeleSource.kt")
        for needle in ("HostLock.verify()", ".col.post-item",
                       "h5.post-title", "wp-post-image",
                       "/24-hours/", "/page/", "?s=",
                       "img.attachment-full", "Album ("):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "cosplaytele"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/cosplaytele/build.gradle.kts")
        self.assertIn("lib-multisrc:cosplaytele", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_cosplayrule34_dedicated_parser_20261228_dup2(self):
        # Regression 28 Dec 2026 (user screenshot): CosplayRule34
        # Terbaru listed, but detail showed "0 bab" and the next
        # list page toasted "Hasil tidak ditemukan". The module
        # used the generic engine; cosplayrule34.com is a gallery
        # site: .grid-item cards (onclick /post/<id>, cover in
        # background-image, title link, photo-count badge),
        # latest = /?page=N, popular = /top?page=N, search =
        # /search/<q>?page=N, detail h1 + og:image/og:description
        # with "N leaked photos", reader images
        # /images/a/<...>/<n>.webp paginated 2/page in HTML, so
        # pages are synthesized 1..N (verified live: 64.webp 200,
        # 65.webp 404 for post 104067). One post = one chapter.
        src = self.read(
            "src/all/cosplayrule34/src/main/kotlin/eu/kanade/"
            "tachiyomi/extension/all/cosplayrule34tr/"
            "Cosplayrule34.kt")
        for needle in ("HostLock.verify()", ".grid-item",
                       "background-image", "/post/", "/top",
                       "/search/", "?page=", "og:image",
                       "leaked photos", "Album ("):
            self.assertIn(needle, src)
        self.assertNotIn("GenericEnSource", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "cosplayrule34"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/cosplayrule34/build.gradle.kts")
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_comick_dedicated_parser_20261228_dup2(self):
        # Regression 28 Dec 2026 (user screenshot): Comick
        # (Unoriginal) Terbaru "no titles parsed", last error
        # HTTP 404 /series/?page=1. comick.live is a custom
        # Laravel/Alpine app, no WordPress themes: popular =
        # /api/comics/top?day=30&type=follow, latest = embedded
        # sv-data recent_add on /home, search = /api/search
        # (Cloudflare-challenged from VM; honest WebView error),
        # detail = embedded comic-data JSON on /comic/<slug>,
        # chapters = /api/comics/<slug>/chapter-list?page=N,
        # reader = /api/comics/<slug>/<hid>-chapter-<chap>-<lang>
        # chapter.images[].url (CDN needs Referer).
        src = self.read(
            "lib-multisrc/comick/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/comick/ComickSource.kt")
        for needle in ("HostLock.verify()", "/api/comics/top",
                       "type=follow", "sv-data", "recent_add",
                       "/api/search", "comic-data", "chapter-list",
                       "images", "Referer"):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "comickunoriginal"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/comickunoriginal/build.gradle.kts")
        self.assertIn("lib-multisrc:comick", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_elitebabes_dedicated_parser_20261228_dup2(self):
        # Regression 28 Dec 2026 (user screenshot): Elite Babes
        # Terbaru "no titles parsed", last error HTTP 404
        # /series/?page=1. elitebabes.com is a WordPress photo-
        # album site (masonry theme), not a manga theme: cards
        # ul.list-gallery li figure a[href=/<slug>/] on
        # /sort/popular/ + /sort/newest/ (mpage/N pagination),
        # search /search/post/<q>/, detail h1 + tags, reader
        # ul.list-gallery.static a[href=cdn...jpg] full-size.
        src = self.read(
            "lib-multisrc/elitebabes/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/elitebabes/EliteBabesSource.kt")
        for needle in ("HostLock.verify()", "/sort/popular",
                       "/sort/newest", "mpage", "/search/post/",
                       "list-gallery", "static"):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "elitebabes"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/elitebabes/build.gradle.kts")
        self.assertIn("lib-multisrc:elitebabes", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_doujiva_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Doujiva detail
        # loaded (55-page doujinshi) but "0 bab / Tidak ada bab
        # yang ditemukan". Doujiva is a Next.js gallery site:
        # chapters are /manga/<slug>/read/<id> anchors labelled
        # "Read" (single doujinshi) or "Ch. N <date>" (manhwa
        # series, 262 chapters sampled), plus ?page=N thumbnail
        # links the generic chapter selectors do not match.
        # Reader DOM holds 1 img (doujinshi, paginated) or all
        # imgs (manhwa); full page URLs cdn.doujiva.com/<slug>/
        # chapter-N/NNN.webp are in the RSC payload, filtered by
        # the DOM img's chapter segment (manhwa payload carries
        # every chapter's pages). Listing: /?page=N latest
        # (Latest Uploads section on page 1), /?sort=popular-all
        # popular, /search?q= search; cards a[href^=/manga/]
        # with h3/p title and cover.thumb.webp (flag img ignored).
        src = self.read(
            "lib-multisrc/doujiva/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/doujiva/DoujivaSource.kt")
        for needle in ("HostLock.verify()", "sort=popular-all",
                       "/search?q=", "Latest Uploads", "/read/",
                       "cdn.doujiva.com", "chapter-"):
            self.assertIn(needle, src)
        self.assertNotIn('addQueryParameter("m_orderby"', src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "doujiva"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/doujiva/build.gradle.kts")
        self.assertIn("lib-multisrc:doujiva", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_everiaclub_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Everia.club
        # Terbaru/Jelajahi showed only 1 album. The site is a
        # WordPress photo-album grid (.rt-grid-item cards, 30 per
        # page, /page/N pagination, total 1708 pages) that the
        # generic engine barely parses. Verified live via
        # impit_tls: latest = /[/page/N], search = /?s=<q>,
        # detail title h2.entry-title, cover og:image, reader
        # .entry-content img split over WP sub-pages linked from
        # .page-links a.post-page-numbers. No popular endpoint
        # exists on the site, so Popular reuses the latest grid.
        src = self.read(
            "lib-multisrc/everiaclub/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/everiaclub/EveriaClubSource.kt")
        for needle in ("HostLock.verify()", ".rt-grid-item",
                       "/page/", "?s=", "h2.entry-title",
                       "og:image", ".entry-content img",
                       ".page-links a.post-page-numbers"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "everiaclub"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/everiaclub/build.gradle.kts")
        self.assertIn("lib-multisrc:everiaclub", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)



    def test_everiaclubunoriginal_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): EveriaClub
        # (unoriginal) Terbaru "no titles parsed", last error
        # HTTP 404 /series/?page=1. everiaclub.com is a photo-
        # album site, not a manga theme: cards are div.leftp
        # linking /kk<id>b<title> with lazy cover img
        # data-original on files.pursue.cc, which the generic
        # engine matches nowhere. Live via impit_tls: latest
        # /?page=N (50 cards), search /search.php?keyword=
        # (+&page=N), detail h1 title + .mainleft img.lazy
        # photos (15 sampled) + .end .tags genres; one album
        # = one chapter.
        src = self.read(
            "lib-multisrc/everiaclubunoriginal/src/main/kotlin/"
            "eu/kanade/tachiyomi/multisrc/everiaclubunoriginal/"
            "EveriaClubUnoriginalSource.kt")
        for needle in ("HostLock.verify()", "div.leftp",
                       "/search.php?keyword=", "data-original",
                       ".mainleft img.lazy", ".end .tags"):
            self.assertIn(needle, src)
        self.assertNotIn('addQueryParameter("m_orderby"', src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "everiaclubunoriginal"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read(
            "src/all/everiaclubunoriginal/build.gradle.kts")
        self.assertIn("lib-multisrc:everiaclubunoriginal", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)



    def test_femjoyhunter_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Femjoy Hunter
        # Terbaru "no titles parsed", last error HTTP 404
        # /series/?page=1. femjoyhunter.com is a WordPress
        # photo-album site (masonry theme, same family as
        # Elite Babes), not a manga theme: album cards are
        # ul.list-gallery li figure a[href=/<slug>/][title],
        # which the generic engine matches nowhere. Live via
        # impit_tls: latest /sort/newest/[/mpage/N/] (20 cards),
        # popular /sort/popular/, search /search/post/<q>/
        # (?s= 301s there), detail h1 + /model/ + /tag/ links,
        # reader a[data-fancybox=images] with largest size in
        # data-srcset (16 photos sampled); one album = chapter.
        src = self.read(
            "lib-multisrc/femjoyhunter/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/femjoyhunter/FemjoyHunterSource.kt")
        for needle in ("HostLock.verify()",
                       "ul.list-gallery:not(.static)",
                       "/sort/newest/", "/sort/popular/",
                       "/search/post/", "mpage/",
                       "a[data-fancybox=images]", "data-srcset",
                       "/model/", "/tag/"):
            self.assertIn(needle, src)
        self.assertNotIn('addQueryParameter("m_orderby"', src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "femjoyhunter"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/femjoyhunter/build.gradle.kts")
        self.assertIn("lib-multisrc:femjoyhunter", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_ftvhunter_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): FTV Hunter
        # Terbaru "no titles parsed", last error HTTP 404
        # /series/?page=1. WordPress photo-album site (masonry
        # theme, same family as Femjoy Hunter/Elite Babes), not
        # a manga theme: cards ul.list-gallery li figure
        # a[href=/<slug>/][title]. Live via impit_tls: latest
        # /sort/newest/[/mpage/N/], popular /sort/popular/,
        # search /search/post/<q>/[/mpage/N/], detail h1 +
        # /model/ + /tag/, reader a[data-fancybox=images]
        # largest in data-srcset (20 photos sampled); video
        # albums have no photos -> honest error.
        src = self.read(
            "lib-multisrc/ftvhunter/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/ftvhunter/FtvHunterSource.kt")
        for needle in ("HostLock.verify()",
                       "ul.list-gallery:not(.static)",
                       "/sort/newest/", "/sort/popular/",
                       "/search/post/", "mpage/",
                       "a[data-fancybox=images]", "data-srcset",
                       "/model/", "/tag/"):
            self.assertIn(needle, src)
        self.assertNotIn('addQueryParameter("m_orderby"', src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "ftvhunter"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/ftvhunter/build.gradle.kts")
        self.assertIn("lib-multisrc:ftvhunter", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_foamgirl_dedicated_parser_20261228_dup2(self):
        # Regression 28 Dec 2026 (user screenshots): FoamGirl
        # Terbaru showed only the 2 featured-slider albums
        # (Bomi/Lenti) then endless loading, and album detail
        # "[LE] LERB-112B: Lenti (49 photos)" had 0 chapters.
        # FoamGirl is a WordPress CX-UDY photo-album site, not a
        # manga theme: real cards are li.i_list a.meta-title
        # linking /<id>.html (cover img.waitpic data-original),
        # which the generic engine misses (it matched only the
        # header slider). Live via impit_tls: latest = /[/page/N]
        # (20 cards, 2639 pages), search = /?s=<q> (Lenti: 6
        # cards), detail h1 in .item_title with "(90P)" count in
        # span.post_title_topimg, one album = one chapter, reader
        # images #image_div img split 15/page over sub-pages
        # /<id>_2.html../<id>_6.html (90 photos), linked from
        # .nav-links.page_imges a.page-numbers.
        src = self.read(
            "lib-multisrc/foamgirl/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/foamgirl/FoamGirlSource.kt")
        for needle in ("HostLock.verify()", "li.i_list",
                       "a.meta-title", "data-original",
                       ".item_title h1", "post_title_topimg",
                       "#image_div img",
                       ".nav-links.page_imges a.page-numbers"):
            self.assertIn(needle, src)
        self.assertNotIn('addQueryParameter("m_orderby"', src)
        metas = [m for m in find_extensions() if m["slug"] == "foamgirl"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/foamgirl/build.gradle.kts")
        self.assertIn("lib-multisrc:foamgirl", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_hentaicosplay_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Hentai Cosplay
        # Terbaru "no titles parsed", last error HTTP 404
        # /series/?page=1. It is a photo-gallery site, not a manga
        # theme: cards are .image-list-item linking /image/<slug>/
        # (cover p=160x200 webp, title .image-list-item-title).
        # Live via impit_tls: latest = /search/[/page/N] ("New
        # Images", 32 cards, dates 2026/12/28 first), popular =
        # /ranking/[/page/N], search = /search/keyword/<q>[/page/N]
        # (Frieren: 28 cards, 41 pages), detail title #title h2,
        # tags #detail_tag a, one gallery = one chapter, reader
        # full-size webp anchors #display_image_detail
        # a[data-modal-gallery-image-item] (48 photos sampled).
        src = self.read(
            "lib-multisrc/hentaicosplay/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/hentaicosplay/HentaiCosplaySource.kt")
        for needle in ("HostLock.verify()", ".image-list-item",
                       "/search/keyword/", "/ranking/",
                       "#title h2", "#detail_tag a",
                       "#display_image_detail"):
            self.assertIn(needle, src)
        self.assertNotIn('addQueryParameter("m_orderby"', src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "hentaicosplay"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/hentaicosplay/build.gradle.kts")
        self.assertIn("lib-multisrc:hentaicosplay", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)




    def test_hentaicosplay_mobile_template_20261228(self):
        # Regression 28 Dec 2026 22:54 WITA (user screenshot):
        # Populer "Daftar kosong" on /ranking/ even though desktop
        # impit_tls saw 32 cards. Cause: the site serves a mobile
        # template to the app WebView UA - cards are
        # #entry_list li > a (cover .content_img img, title img
        # alt), detail title #right_sidebar h3, reader anchors
        # #detail_list a[data-modal-gallery-image-item]. Verified
        # live with mobile UA: ranking/latest 22 cards, search
        # frieren 20, detail 54 photos.
        src = self.read(
            "lib-multisrc/hentaicosplay/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/hentaicosplay/HentaiCosplaySource.kt")
        for needle in ("#entry_list", ".content_img",
                       "#detail_list", "#right_sidebar h3"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "hentaicosplay"]
        self.assertGreaterEqual(metas[0]["versionCode"], 3)

    def test_gaoqingpao_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Gaoqingpao
        # detail opened (cover/title ok) but "0 bab / Tidak ada
        # bab yang ditemukan". WordPress photo-album site: detail
        # HTML carries only ONE preview img in .entry-content and
        # no chapter links, so the generic engine synthesizes no
        # chapter. Full album lives in WP REST content.rendered
        # (g100786 "(123P)" = 123 /images/...webp, last image
        # verified HTTP 200 webp). Live via scrapling_tls
        # (impit 403 from VM egress): latest = /[/page/N] 30
        # li.item cards, search = /?s=<q>, detail .entry-title,
        # one album = one chapter, reader = REST
        # /wp-json/wp/v2/posts/<id> images on img.gaoqingpao.com.
        src = self.read(
            "lib-multisrc/gaoqingpao/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/gaoqingpao/GaoqingpaoSource.kt")
        for needle in ("HostLock.verify()", "li.item",
                       ".item-title a", ".item-category",
                       ".entry-title", "/wp-json/wp/v2/posts/",
                       "img.gaoqingpao.com"):
            self.assertIn(needle, src)
        self.assertNotIn('addQueryParameter("m_orderby"', src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "gaoqingpao"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/gaoqingpao/build.gradle.kts")
        self.assertIn("lib-multisrc:gaoqingpao", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_hentaipaw_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): HentaiPaw Terbaru
        # "no titles parsed", last error HTTP 404 /series/?page=1.
        # hentaipaw.com is a Next.js gallery site, not
        # Madara/MangaThemesia: cards a.group -> /articles/<id>,
        # cover cdn.imagedeliveries.com/<id>/thumbnails/cover.webp,
        # title in div[title]. Latest = /?page=N (homepage "New"
        # section; page 1 also carries 10 Daily Ranking cards that
        # must be skipped), popular = /articles/rank/?t=daily&page=N,
        # search = /articles/search?keyword=<q>&page=N (30/page,
        # verified live via impit_tls + phone proxy; VM egress gets
        # Cloudflare WAF). Detail: h1 + #article-tag-information
        # rows + thumbnails/<n>.webp preview; one gallery = one
        # chapter; reader /viewer?articleId=<id>&page=1 embeds all
        # page URLs cdn.imagedeliveries.com/<id>/<hash>/<n>.webp in
        # the RSC payload (30 pages verified in order).
        src = self.read(
            "lib-multisrc/hentaipaw/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/hentaipaw/HentaiPawSource.kt")
        for needle in ("HostLock.verify()", "a.group",
                       "/articles/", "/articles/rank/",
                       "/articles/search?keyword=",
                       "#article-tag-information", "/viewer?articleId=",
                       "imagedeliveries", "Gallery ("):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions() if m["slug"] == "hentaipaw"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/hentaipaw/build.gradle.kts")
        self.assertIn("lib-multisrc:hentaipaw", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_hentaiera_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshots): HentaiEra grid
        # titles were the category ("Artist CG"/"Western") and
        # detail showed "0 bab". Generic engine takes the first
        # heading anchor in each .thumb card, which is the
        # /category/ link, and knows no chapter list here.
        # hentaiera.com markup verified live via impit_tls: cards
        # .thumb h2.gallery_title a /gallery/<id>/ + img data-src
        # thumb.jpg, latest = /?page=N or /language/<name>/?page=N,
        # popular = /search/?key=&pp=1, search = /search/?key=<q>,
        # detail h1 + .galleries_info rows + #pages_btn count,
        # reader .gthumb img Nt.jpg -> full N.jpg (view page
        # verified). One gallery = one chapter.
        src = self.read(
            "lib-multisrc/hentaiera/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/hentaiera/HentaiEraSource.kt")
        for needle in ("HostLock.verify()", ".thumb",
                       "h2.gallery_title a", "/gallery/",
                       "/language/", "pp=1", "/search/?key=",
                       ".galleries_info", ".gthumb", "t.jpg",
                       "Gallery ("):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "hentaiera"]
        self.assertEqual(len(metas), 8)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 2, meta["lang"])
            gradle = self.read(
                f"src/{meta['lang']}/hentaiera/build.gradle.kts")
            self.assertIn("lib-multisrc:hentaiera", gradle, meta["lang"])
            self.assertNotIn("lib-multisrc:genericen", gradle, meta["lang"])



    def test_hentaienvy_dedicated_parser_20261228_dup2(self):
        # Regression 28 Dec 2026 (user screenshot): HentaiEnvy detail
        # showed "0 bab / Tidak ada bab yang ditemukan" for a gallery
        # with 75 pages. All 8 language modules used the generic
        # engine (Madara/MangaThemesia only). Markup verified live
        # via impit_tls: .hnv-gallery-card cards (/gallery/<id>/,
        # .hnv-gallery-card__title a, thumb.jpg cover), latest =
        # /language/<name>/?page=N, popular = homepage /?page=N,
        # search = /search/?key=<q>&page=N, detail h1#gallery-title
        # + .hnv-gallery-entity-group fields + Pages, reader
        # /g/<id>/1/ with #readerPagesJson + data-reader-image-base
        # (page ext per entry, e.g. 75.webp verified HTTP 200).
        src = self.read(
            "lib-multisrc/hentaienvy/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/hentaienvy/HentaiEnvySource.kt")
        for needle in ("HostLock.verify()", ".hnv-gallery-card",
                       ".hnv-gallery-card__title", "/language/",
                       "/search/?key=", "#gallery-title",
                       ".hnv-gallery-entity-group", "readerPagesJson",
                       "data-reader-image-base", "Gallery ("):
            self.assertIn(needle, src)
        self.assertNotIn('addQueryParameter("m_orderby"', src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "hentaienvy"]
        self.assertEqual(len(metas), 8)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 2)
            gradle = self.read(
                f"src/{meta['lang']}/hentaienvy/build.gradle.kts")
            self.assertIn("lib-multisrc:hentaienvy", gradle)
            self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_hentaiclap_dedicated_parser_20261228_dup2(self):
        # Regression 28 Dec 2026 (user screenshot): HentaiClap grid
        # titles were the category ("Artist CG", "Western") and
        # detail showed "0 bab". Card markup puts category h3
        # before the real title a[href^=/gallery/] h2, and the
        # generic engine finds no chapter links. Live via
        # impit_tls: cards .thumb, latest /language/<name>/,
        # popular /language/<name>/popular/, search
        # /search/?key=<q> (global, language: term unsupported),
        # detail h1 + .gt_right_info rows, thumbs #thumbs_container
        # .gb_thumb Nt.jpg but full page extension varies
        # (1.jpg vs 10.webp), so reader reads /read/<id>/<n>/.
        src = self.read(
            "lib-multisrc/hentaiclap/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/hentaiclap/HentaiClapSource.kt")
        for needle in ("HostLock.verify()", '".thumb"',
                       'a[href^=/gallery/] h2', "/popular/",
                       "/search/?key=", ".gt_right_info",
                       "#thumbs_container .gb_thumb a",
                       "/read/"):
            self.assertIn(needle, src)
        self.assertNotIn('addQueryParameter("m_orderby"', src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "hentaiclap"]
        self.assertEqual(len(metas), 8)
        for m in metas:
            self.assertGreaterEqual(m["versionCode"], 2)
            gradle = self.read(
                f"src/{m['lang']}/hentaiclap/build.gradle.kts")
            self.assertIn("lib-multisrc:hentaiclap", gradle)
            self.assertNotIn("lib-multisrc:genericen", gradle)



    def test_hentainame_dedicated_parser_20261228_dup2(self):
        # Regression 28 Dec 2026 (user screenshot): Hentai.name
        # Terbaru/Jelajahi showed a single "Last Searches" card
        # with no cover. The all module used the generic engine
        # (Madara/MangaThemesia probes), which matched a homepage
        # sidebar link instead of galleries. Markup verified live
        # 28 Dec 2026 via phone proxy (VM egress + impit/scrapling/
        # alveria/cfbypass all hit Cloudflare; /new/ answered 200
        # with a mobile UA): cards div.gallery a.cover -> /g/<id>/,
        # .caption title, poster_1.webp cover, latest = /new/?p=N
        # (50/page, a.next), search = /search/<q-dashes>/?sort=
        # popular&p=N, detail #bigcontainer h1 + #cover img
        # poster.webp + #info .field-name rows + "N pages" +
        # #info time, reader pages synthesized <cover-dir>/<n>.webp
        # (1.webp and last page verified HTTP 200).
        src = self.read(
            "lib-multisrc/hentainame/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/hentainame/HentaiNameSource.kt")
        for needle in ("HostLock.verify()", "div.gallery",
                       "a.cover", ".caption", "/new/?p=",
                       "/search/", "sort=popular", "#bigcontainer",
                       "#cover img", ".field-name", "a.next",
                       "Gallery ("):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "hentainame"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/hentainame/build.gradle.kts")
        self.assertIn("lib-multisrc:hentainame", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)



    def test_hentaifox_dedicated_parser_20261228_dup2(self):
        # Regression 28 Dec 2026 (user screenshot): HentaiFox detail
        # showed "0 bab" / "Tidak ada bab yang ditemukan". All five
        # modules used the generic engine, which knows no chapter
        # list on this gallery site. Markup verified live via
        # impit_tls: cards .thumb h2.g_title a[href=/gallery/<id>/]
        # cover img data-src thumb.jpg; latest =
        # /language/<name>[/pag/N/] (japanese verified, 20 cards),
        # popular = homepage[/page/2/|/pag/N/], search =
        # /search/?q=<query>&page=N; detail h1 + .cover img
        # cover.jpg + ul.tags/languages/categories a.tag_btn +
        # load_pages hidden input (147 on the sample), one gallery
        # = one chapter; reader /g/<id>/1/ img#gimg data-src
        # .../1.webp, pages synthesized 1..load_pages (page 147
        # reader verified same .webp pattern; detail only embeds
        # the first 10 thumbs, rest behind load_all JS).
        src = self.read(
            "lib-multisrc/hentaifox/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/hentaifox/HentaiFoxSource.kt")
        for needle in ("HostLock.verify()", ".thumb", ".g_title",
                       "/language/", "/search/?q=", ".cover img",
                       "load_pages", "img#gimg", "Gallery ("):
            self.assertIn(needle, src)
        self.assertNotIn('addQueryParameter("m_orderby"', src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "hentaifox"]
        self.assertEqual(len(metas), 5)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 2)
        for lang in ("all", "en", "ja", "zh", "ko"):
            gradle = self.read(f"src/{lang}/hentaifox/build.gradle.kts")
            self.assertIn("lib-multisrc:hentaifox", gradle)
            self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_joymiihub_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Joymii Hub
        # Terbaru "no titles parsed", last error HTTP 404
        # /series/?page=1. joymiihub.com is a WordPress
        # photo-album site (masonry theme, same family as
        # Elite Babes), not a manga theme: cards
        # ul.list-gallery li figure a[href=/<slug>/] on
        # /sort/popular/ + /sort/newest/ (mpage/N pagination),
        # search /search/post/<q>/, detail h1 + model/tag,
        # reader ul.list-gallery.static (non-slider) a[href]
        # full-size cdn jpg.
        src = self.read(
            "lib-multisrc/joymiihub/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/joymiihub/JoymiiHubSource.kt")
        for needle in ("HostLock.verify()", "/sort/popular",
                       "/sort/newest", "mpage", "/search/post/",
                       "list-gallery", "static", "slider"):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "joymiihub"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/joymiihub/build.gradle.kts")
        self.assertIn("lib-multisrc:joymiihub", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_hentaihand_dedicated_parser_20261228_dup2(self):
        # Regression 28 Dec 2026 (user screenshot): HentaiHand
        # detail loads (title/cover/description) but "0 bab".
        # hentaihand.com is a JSON-API gallery site, not a manga
        # theme: the generic engine has no chapter links to find.
        # API shape verified from upstream Keiyoushi multisrc
        # theme (site itself is hard-Cloudflare from VM + phone
        # proxy, impit/scrapling/alveria all 403 "Just a moment";
        # on the phone the generic listing already loaded, so
        # WebView clearance + same UA reaches the API too):
        # GET /api/comics?page=&sort=popularity|uploaded_at
        # &languages[-1]=<id> -> {data:[{slug,title,image_url}],
        # next_page_url}; GET /api/comics/<slug> -> detail +
        # single gallery chapter; GET /api/comics/<slug>/images
        # -> {images:[{page,source_url}]}. Language ids per
        # module from upstream factory (en=2,27 id=38 ja=3,29...).
        src = self.read(
            "lib-multisrc/hentaihand/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/hentaihand/HentaiHandSource.kt")
        for needle in ("HostLock.verify()", "/api/comics",
                       "sort", "popularity", "uploaded_at",
                       "languages[", "/images", "source_url",
                       "next_page_url", "Gallery ("):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "hentaihand"]
        self.assertEqual(len(metas), 33)
        for m in metas:
            self.assertGreaterEqual(m["versionCode"], 2)
        gradle = self.read("src/en/hentaihand/build.gradle.kts")
        self.assertIn("lib-multisrc:hentaihand", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)
    def test_jjcos_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): JJCOS
        # Terbaru "no titles parsed", last error HTTP 404
        # /series/?page=1. jjcos.com is a static Gridea
        # photo-album blog, not a manga theme: cards
        # article.custom-article (figure.img-box cover,
        # h3.fh5co-article-title) on / + /page/N/ (20/page),
        # search over the Gridea /api/ index the site's own
        # search uses, detail h1.fh5co-article-title + tag
        # links, reader #post-content img.
        src = self.read(
            "lib-multisrc/jjcos/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/jjcos/JjcosSource.kt")
        for needle in ("HostLock.verify()", "custom-article",
                       "/page/", "/api/", "post-content",
                       "fh5co-article-title"):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "jjcos"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/jjcos/build.gradle.kts")
        self.assertIn("lib-multisrc:jjcos", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)



    def test_hotleak_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Hotleak detail
        # loaded (Mackenzie Jones) but "0 bab". hotleak.vip is a
        # creator photo/video site, not a manga theme: listing
        # cards article.movie-item a[href=/<username>] on /hot and
        # /creators (?page=N), search /search?search=<q>, detail
        # /<username>/photo with "Photos (866)" count and
        # .light-gallery-item[data-src] full images (48/page);
        # later pages via ajax GET /<username>?page=N&type=photos
        # with X-Requested-With returning JSON banner paths.
        src = self.read(
            "lib-multisrc/hotleak/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/hotleak/HotleakSource.kt")
        for needle in ("HostLock.verify()", "/hot", "/creators",
                       "/search?search=", "movie-item",
                       "light-gallery-item", "data-src",
                       "type=photos", "X-Requested-With", "banner"):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "hotleak"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/hotleak/build.gradle.kts")
        self.assertIn("lib-multisrc:hotleak", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)



    def test_allmanga_dedicated_parser_20261229(self):
        # Regression 29 Dec 2026 05:41 WITA (user screenshot):
        # AllManga Terbaru empty, generic engine probed Madara/
        # MangaThemesia URLs on mkissa.to (JS site). Dedicated
        # parser adapted from upstream Keiyoushi AllManga
        # (src/en/allanime, Apache-2.0): GraphQL api.mkissa.net,
        # x-build-id, queryPopular/mangas/manga+episodeInfos,
        # chapterPages AES-GCM "tobeparsed" + signed aaReq lane k9.
        # Verified live 29 Dec 2026: Popular/Latest/detail 200,
        # signed pages decrypted 37 URLs, cover 200. Turnstile
        # NEED_CAPTCHA is not automated: honest WebView error.
        src = self.read(
            "lib-multisrc/allmanga/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/allmanga/AllMangaSource.kt")
        for needle in ("HostLock.verify()", "api.mkissa.net",
                       "x-build-id", "queryPopular", "episodeInfos",
                       "chapterPages", "tobeparsed", "aaReq",
                       "NEED_CAPTCHA", "WebView",
                       "availableChaptersDetail"):
            self.assertIn(needle, src)
        self.assertNotIn('addQueryParameter("m_orderby"', src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "allmanga"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/en/allmanga/build.gradle.kts")
        self.assertIn("lib-multisrc:allmanga", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_akuma_thumbnail_covers_20261228(self):
        # Regression 28 Dec 2026 22:12 WITA (user screenshot): Akuma
        # Populer listed titles but every cover was a placeholder.
        # The default "minimal" listing carries no thumbnails at all;
        # covers only come from the site's thumbnail view, switched
        # by POST view=3 with the CSRF token (upstream Keiyoushi
        # Akuma does the same). Verified live via Alveria + phone
        # proxy: POST view=3 -> 60 items, 60 overlay-title, 60 img
        # covers on s2.akuma.moe, cover loads 247x350 in browser.
        src = self.read(
            "lib-multisrc/akuma/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/akuma/AkumaSource.kt")
        for needle in ('"view"', '"3"', "csrf-token", "X-CSRF-TOKEN",
                       "X-Requested-With", "overlay-title", "POST("):
            self.assertIn(needle, src)
        ak = [m for m in find_extensions() if m["slug"] == "akuma"]
        self.assertEqual(len(ak), 27)
        for meta in ak:
            self.assertGreaterEqual(meta["versionCode"], 3, meta["lang"])

    def test_koakuma_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Koakuma Terbaru
        # "no titles parsed". The module used the generic engine,
        # but koakuma.moe is a gallery site behind an adult-age
        # page (POST /age sets __Host-prefs {"adult":true}) and
        # Anubis; cards are article[data-gallery-card] /g/<id>.
        # Markup verified live via impit_tls + phone proxy
        # (homepage 77 cards) and upstream Keiyoushi source for
        # detail/reader selectors (browse/popular/search, detail
        # #gallery-title/#gallery-tags, reader /g/<id>/read/1
        # a[data-reader-preview][data-src]). Anubis/Turnstile are
        # NOT automated: honest WebView error instead.
        src = self.read(
            "lib-multisrc/koakuma/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/koakuma/KoakumaSource.kt")
        for needle in ("HostLock.verify()", "__Host-prefs",
                       "article[data-gallery-card]", "/browse",
                       "/popular", "#gallery-title", "#gallery-tags",
                       "a[data-reader-preview][data-src]",
                       "/read/1", "WebView"):
            self.assertIn(needle, src)
        self.assertNotIn('addQueryParameter("m_orderby"', src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "koakuma"]
        self.assertEqual(len(metas), 1)
        meta = metas[0]
        self.assertGreaterEqual(meta["versionCode"], 3)
        # 28 Dec 2026 22:47 WITA: Terbaru hit Anubis on /browse
        # while WebView homepage worked. Homepage is not behind
        # Anubis, so Popular/Latest fall back to its sections;
        # detail/search errors must say tap a gallery in WebView
        # (home alone earns no Anubis cookie).
        for needle in ("aria-labelledby=$homeSection",
                       '"popular-title"', '"latest-title"',
                       "ketuk satu galeri"):
            self.assertIn(needle, src)
        gradle = self.read("src/all/koakuma/build.gradle.kts")
        self.assertIn("lib-multisrc:koakuma", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_hentailoop_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): HentaiLoop
        # detail loaded but "0 bab / Tidak ada bab yang
        # ditemukan". hentailoop.com is a custom WordPress
        # gallery theme: cards div.manga-card (Latest /page/N/),
        # div.best-card ("The Best" widget, Popular), search is
        # POST admin-ajax action=nativeSearch (the ?s= page has
        # no server-rendered results), detail h1 + .manga-thumb
        # cover + .manga-term-name/content rows + "Pages: N",
        # reader read/p/N/ with full images
        # iN.hentailoop.com/<yyyy>/<mm>/<slug>-page-N.jpg
        # (page 30/30 and 41/41 verified HTTP 200, 42 = 404).
        src = self.read(
            "lib-multisrc/hentailoop/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/hentailoop/HentaiLoopSource.kt")
        for needle in ("HostLock.verify()", "div.manga-card",
                       "div.best-card", "nativeSearch",
                       "admin-ajax.php", "manga-term-name",
                       "Pages:", "-page-", "read/p/1/"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "hentailoop"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/hentailoop/build.gradle.kts")
        self.assertIn("lib-multisrc:hentailoop", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)



    def test_hitomi_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Hitomi Terbaru
        # "no titles parsed", last error HTTP 403 /series/?page=1.
        # All 26 language modules used the generic engine; Hitomi
        # is a JS gallery site: lists are .nozomi files (big-endian
        # int32 ids, Range-paged 25/page) on
        # ltn.gold-usergeneratedcontent.net, latest =
        # index-<language>.nozomi, popular =
        # popular/today-<language>.nozomi, cards =
        # galleryblock/<id>.html (h1.lillie, img.lazyload
        # webpbigtn), detail/reader = galleries/<id>.js
        # galleryinfo files, reader URLs built from live gg.js
        # (gg.b + gg.m case set, webp on w<1+m>; constructed URL
        # verified HTTP 200). Search resolves terms to
        # tag/female:<term>-<language>.nozomi etc. Verified live
        # via impit_tls + phone proxy.
        src = self.read(
            "lib-multisrc/hitomi/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/hitomi/HitomiSource.kt")
        for needle in ("HostLock.verify()", ".nozomi",
                       "index-$languageName", "popular/today-",
                       "galleryblock/", "h1.lillie", "galleries/",
                       "gg.js", "tag/female:", "Gallery ("):
            self.assertIn(needle, src)
        self.assertNotIn("genericen", src)
        metas = [m for m in find_extensions() if m["slug"] == "hitomi"]
        self.assertEqual(len(metas), 26)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 2, meta["lang"])
            gradle = self.read(
                f"src/{meta['lang']}/hitomi/build.gradle.kts")
            self.assertIn("lib-multisrc:hitomi", gradle, meta["lang"])
            self.assertNotIn("lib-multisrc:genericen", gradle, meta["lang"])



    def test_hitomi_id_reader_subdomain_20261229(self):
        # Regression 29 Dec 2026 06:46 WITA (user screenshot):
        # Hitomi (ID) reader HTTP 404 page 2/26, WebView
        # w2.gold-usergeneratedcontent.net 503. Gallery 4380962
        # page 2 hash ...adb3 -> g=987, in the gg.js case set.
        # gg.m(g): o defaults to 1, cases set o = 0, subdomain
        # = 1 + o, so case hashes are on w1, rest on w2. Parser
        # had it inverted (w2.../987/<hash>.webp 404 live, w1
        # same path 206 image/webp via impit_tls + phone
        # proxy). female:/male: search prefixes live under
        # tag/ (tag/female:maid-indonesian 206, female/maid
        # 404). Only id module bumped (1.6.3); shared lib fix
        # reaches other languages on their next bump.
        src = self.read(
            "lib-multisrc/hitomi/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/hitomi/HitomiSource.kt")
        self.assertIn("val sub = if (g in gg.cases) 1 else 2", src)
        self.assertNotIn("1 + if (g in gg.cases) 1 else 0", src)
        self.assertIn('"tag/$area:', src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "hitomi" and m["lang"] == "id"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 3)

    def test_mangadex_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): MangaDex Populer
        # "no titles parsed (popular; tried: Madara views, ...,
        # homepage)". Only en/id used the dedicated api.mangadex.org
        # parser; the other 60 language modules added in the
        # all-languages batch still used the
        # generic Madara/MangaThemesia engine, which cannot parse
        # MangaDex at all. Every MangaDex module must use the API
        # parser, with MangaDex language-code mapping (es-419 ->
        # es-la, pt-BR -> pt-br, zh-Hans -> zh, zh-Hant -> zh-hk,
        # fil -> tl) and no language filter for "all". Name +
        # versionId stay as shipped (generic modules: "MangaDex"/2,
        # en/id: "MangaDex (TachiRust)"/1) so source IDs do not move.
        src = self.read(
            "lib-multisrc/mangadex/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/mangadex/MangaDexSource.kt")
        for needle in ("HostLock.verify()", "api.mangadex.org",
                       '"es-la"', '"pt-br"', '"zh-hk"', '"tl"',
                       "availableTranslatedLanguage[]",
                       "translatedLanguage[]", "/at-home/server/"):
            self.assertIn(needle, src)
        self.assertNotIn('addQueryParameter("m_orderby"', src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "mangadex"]
        # en + all (All added, id deleted 29 Dec 2026 at owner order;
        # "all" sends no language filter, see apiLang above).
        self.assertEqual(len(metas), 2)
        for meta in metas:
            gradle = self.read(
                f"src/{meta['lang']}/{meta['slug']}/build.gradle.kts")
            self.assertIn("lib-multisrc:mangadex", gradle,
                          f"{meta['lang']}/{meta['slug']}")
            self.assertNotIn("lib-multisrc:genericen", gradle,
                             f"{meta['lang']}/{meta['slug']}")
            self.assertGreaterEqual(meta["versionCode"], 2,
                                    f"{meta['lang']}/{meta['slug']}")


    def test_onisaga_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshots): OniSaga
        # Terbaru showed only 5 titles and Populer loaded
        # forever, titles glued with "No cover on file ...".
        # onisaga.com is a custom app (new site Nov 2026) with
        # its own RPC API; the generic engine scraped the
        # homepage spotlight only. Dedicated parser on the
        # site API (upstream Keiyoushi all/onisaga v9 shape):
        # POST /api/rpc/catalog/browse {json:{limit,q,languages,
        # sort,cursor}} -> items[] {slug,title,coverUrl} +
        # nextCursor (signed cursor paging, cached per listing);
        # detail/chapters POST /api/rpc/account/titleView
        # {slug,lang,stream,chapters:all,order:desc,cc};
        # reader POST /api/rpc/account/readerView
        # {slug,releaseId} -> bootstrap.manifest.pages[].url
        # (signed /api/media/ urls). Age confirmation cookie
        # via POST /api/age-confirmation. No UA override so
        # the WebView Cloudflare clearance stays valid;
        # Cloudflare 403 gets an honest WebView error.
        src = self.read(
            "lib-multisrc/onisaga/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/onisaga/OniSagaSource.kt")
        for needle in ("HostLock.verify()", "catalog/browse",
                       "account/titleView", "account/readerView",
                       "nextCursor", "coverUrl", "age-confirmation",
                       "Just a moment", "WebView"):
            self.assertIn(needle, src)
        self.assertNotIn("Windows NT", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "onisaga"]
        self.assertEqual(len(metas), 8)
        for m in metas:
            self.assertGreaterEqual(m["versionCode"], 2)
            gradle = self.read(
                f"src/{m['lang']}/onisaga/build.gradle.kts")
            self.assertIn("lib-multisrc:onisaga", gradle)
            self.assertNotIn("lib-multisrc:genericen", gradle)



    def test_onlyhaven_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): OnlyHaven
        # Terbaru "no titles parsed", last error HTTP 404
        # /series/?page=1. cum.st is a SvelteKit SPA with a
        # public JSON API, not a manga theme: latest/search
        # /api/v1/posts?o=&n=50&compact=1&sort=recent&type=media
        # (+&q=), popular /api/v1/posts/popular?...&period=day,
        # detail /api/v1/<service>/user/<creatorId>/post/<id>,
        # cover img.cum.st/thumbnail/<sha256>/preview.webp,
        # reader cdn.cum.st/media/<sha256>/original.jpg.
        src = self.read(
            "lib-multisrc/onlyhaven/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/onlyhaven/OnlyHavenSource.kt")
        for needle in ("HostLock.verify()", "/api/v1/posts",
                       "/api/v1/posts/popular", "period=day",
                       "sort=recent", "thumbnail/", "preview.webp",
                       "cdn.cum.st/media/", "original"):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        self.assertNotIn("Windows NT", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "onlyhaven"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/onlyhaven/build.gradle.kts")
        self.assertIn("lib-multisrc:onlyhaven", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_rokuhentai_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Roku Hentai
        # Terbaru "no titles parsed", last error HTTP 404
        # /series/?page=1. rokuhentai.com is a custom gallery site,
        # not a manga theme: cards .site-manga-card linking /<id>
        # (details) and /<id>/0 (reader), cover
        # /_images/cover-thumbnails/<id>.jpg, caption "N images".
        # Verified live via impit_tls + proxy HP: latest = /
        # (24 cards), cursor pagination /?p=<last-id> (noscript
        # NEXT), search = /?q=<query> (tag syntax kind:/language:/
        # tag: per /help), detail .site-manga-info (cover
        # /_images/covers/<id>.jpg, .mdc-chip__text tags), one
        # gallery = one chapter, reader /<id>/0 carries every
        # /_images/pages/<id>/<n>.jpg (183 on the sampled gallery).
        # No popular endpoint, so Popular = Latest.
        src = self.read(
            "lib-multisrc/rokuhentai/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/rokuhentai/RokuHentaiSource.kt")
        for needle in ("HostLock.verify()", ".site-manga-card",
                       ".site-manga-card__title--primary",
                       "site-search-noscript", "/?q=",
                       ".site-manga-info", ".mdc-chip__text",
                       "/_images/pages/", ".site-reader__image"):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions() if m["slug"] == "rokuhentai"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/rokuhentai/build.gradle.kts")
        self.assertIn("lib-multisrc:rokuhentai", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_pururin_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Pururin detail
        # "The Price of Sin" showed a chapter from another gallery
        # and reader "no page images found". The 3 modules
        # (all/en/ja) used the generic engine; pururin.me is a
        # gallery site: cards a.card-gallery (/gallery/<id>/<slug>,
        # img.card-img-top cover.jpg, .meta .title h2), latest =
        # /browse/tags/language/<id>/<name> (english 13010,
        # japanese 13011; all = homepage /?page=N), popular =
        # /browse?sort=most-popular&page=N, search =
        # /search?q=<query>&page=N. Detail: h1 span[itemprop=name],
        # img.cover, tag links /browse/tags/<kind>/<id>/<slug>,
        # span[itemprop=numberOfPages]; one gallery = one chapter;
        # reader synthesizes <cover-dir>/<i>.jpg 1..N (102.jpg of
        # the 102-page screenshot gallery verified HTTP 200 via
        # impit_tls + phone proxy; VM egress times out).
        src = self.read(
            "lib-multisrc/pururin/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/pururin/PururinSource.kt")
        for needle in ("HostLock.verify()", "a.card-gallery",
                       "card-img-top", "sort=most-popular",
                       "/browse/tags/language/", "/search?q=",
                       "numberOfPages", "Gallery ("):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions() if m["slug"] == "pururin"]
        self.assertEqual(len(metas), 3)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 2, meta["lang"])
            gradle = self.read(
                f"src/{meta['lang']}/pururin/build.gradle.kts")
            self.assertIn("lib-multisrc:pururin", gradle, meta["lang"])
            self.assertNotIn("lib-multisrc:genericen", gradle, meta["lang"])

    def test_naisho_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Naisho Terbaru
        # CloudflareException even though WebView opens the site.
        # Two causes: (1) generic engine isCloudflareChallenge
        # matched "challenge-platform" in the CF JSD beacon script
        # (/cdn-cgi/challenge-platform/scripts/jsd/main.js) that
        # normal Naisho pages carry -- false positive; (2) Naisho
        # is a Laravel Livewire gallery site, cards are lazy:
        # /g post-grid __lazyLoad dispatch posts-loaded items,
        # loadMore cursor paging, search /g?search=, popular
        # /trending island __lazyLoadIsland fragment cards,
        # detail /g/<slug> SSR, reader /g/<slug>/1 pages JSON.
        # Verified live 28 Dec 2026 via scrapling_tls.
        src = self.read(
            "lib-multisrc/naisho/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/naisho/NaishoSource.kt")
        for needle in ("HostLock.verify()", "__lazyLoad",
                       "__lazyLoadIsland", "posts-loaded", "loadMore",
                       "post-grid", "X-CSRF-TOKEN", "Gallery ("):
            self.assertIn(needle, src)
        generic = self.read(
            "lib-multisrc/genericen/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/genericen/GenericEnSource.kt")
        self.assertIn("challenge-platform/scripts/jsd", generic)
        metas = [m for m in find_extensions() if m["slug"] == "naisho"]
        self.assertEqual(len(metas), 1)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 2, meta["lang"])
            gradle = self.read(
                f"src/{meta['lang']}/naisho/build.gradle.kts")
            self.assertIn("lib-multisrc:naisho", gradle, meta["lang"])
            self.assertNotIn("lib-multisrc:genericen", gradle, meta["lang"])


    def test_pornsticky_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): PornSticky
        # Terbaru "no titles parsed", last error HTTP 404
        # pornsticky.com/series/?page=1. The module used the
        # generic engine probing Madara/MangaThemesia URLs;
        # pornsticky.com is a photo-gallery site whose homepage
        # is a category grid. Real galleries are
        # #container li a[href^=/pics/<slug>-<id>/] cards
        # (img data-src cdni.pornsticky.com/460/...), listing
        # /search/<slug>/ + /search/<slug>/<page>/ (160/page,
        # next link .pagination a.next; unknown slug = HTTP 410),
        # detail h1 + a.person author + [data-related] genres,
        # one gallery = one chapter, reader a.ss-image href
        # cdni.../1280/...jpg (16 photos on sampled gallery,
        # image HTTP 200 via impit_tls + phone proxy; VM egress
        # times out on this host). No latest/popular endpoint
        # exists (/recent/, /popular/, /latest/, /top/ all 404),
        # so both use the broad /search/porn/ listing.
        src = self.read(
            "lib-multisrc/pornsticky/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/pornsticky/PornStickySource.kt")
        for needle in ("HostLock.verify()", "/search/porn/",
                       "/pics/", "ss-image", "data-related",
                       "a.person", "Album ("):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "pornsticky"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/pornsticky/build.gradle.kts")
        self.assertIn("lib-multisrc:pornsticky", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)



    def test_simplycosplay_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Simply Cosplay
        # detail "Chainsaw Man" loaded but "0 bab". Site is a
        # Next.js photo-set gallery: listing cards a.th ->
        # /sets/<slug> on /sets (new) and /sets?sort=hot, search
        # /search?q=, detail h1 + persona/tags, reader thumbnails
        # img[alt^=Image] srcset up to 1440w. Generic engine
        # matched /series/<slug> collection pages, which have no
        # chapter anchors. Old /series/ entries become chapters
        # = their set cards.
        src = self.read(
            "lib-multisrc/simplycosplay/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/simplycosplay/"
            "SimplyCosplaySource.kt")
        for needle in ("HostLock.verify()", "/sets?sort=hot",
                       "/search?q=", "a.th", "/sets/",
                       "Album ("):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "simplycosplay"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/simplycosplay/build.gradle.kts")
        self.assertIn("lib-multisrc:simplycosplay", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)



    def test_pandachaika_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): PandaChaika
        # Terbaru "no titles parsed", last error HTTP 404
        # /series/?page=1. panda.chaika.moe is a zip-archive
        # backup site, not a manga theme. Verified live via
        # impit_tls + phone proxy (VM egress times out): cover
        # cards .as-card (a.as-card-title /archive/<id>/,
        # img.as-card-cover thumb2.jpg, 48/page) on
        # /search/?view=cover with sort=public_date (latest) /
        # sort=rating (popular), title= search, tags=
        # language:english (12771) / language:japanese (53);
        # indonesian/chinese tags have no results, so id/zh/all
        # stay unfiltered. Detail JSON /api/?archive=<id>
        # (title/filecount/tags). Reader: archive-images API is
        # auth-only, so pages come from the public zip download
        # via HTTP Range: central directory maps entries
        # (stored, method 0 verified), an image interceptor
        # range-fetches one entry and inflates method 8. The
        # extensions API has no getImage() override (compile
        # error in Publish run 52302484716), so never re-add it.
        src = self.read(
            "lib-multisrc/pandachaika/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/pandachaika/PandaChaikaSource.kt")
        for needle in ("HostLock.verify()", ".as-card",
                       "a.as-card-title", "view=cover",
                       "sort=public_date", "sort=rating",
                       "language:english", "/api/?archive=",
                       "/download/", "Range", "Gallery (",
                       "imageInterceptor", "pc1:"):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "pandachaika"]
        self.assertEqual(len(metas), 5)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 2,
                                    meta["lang"])
            gradle = self.read(
                f"src/{meta['lang']}/pandachaika/build.gradle.kts")
            self.assertIn("lib-multisrc:pandachaika", gradle,
                          meta["lang"])
            self.assertNotIn("lib-multisrc:genericen", gradle,
                             meta["lang"])


    def test_xarthunter_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): XArt Hunter
        # Terbaru "no titles parsed", last error HTTP 404
        # /series/?page=1. xarthunter.com is a WordPress
        # photo-album site (masonry theme, same family as
        # Femjoy Hunter), not a manga theme: album cards are
        # ul.list-gallery li figure a[href=/<slug>/][title],
        # which the generic engine matches nowhere. Live via
        # impit_tls + phone proxy: latest /sort/newest/
        # [/mpage/N/] (20 cards), popular /sort/popular/,
        # search /search/post/<q>/, detail h1 + /tag/ links,
        # reader a[data-fancybox=images] with largest size in
        # data-srcset (16 photos sampled); one album = chapter.
        src = self.read(
            "lib-multisrc/xarthunter/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/xarthunter/XArtHunterSource.kt")
        for needle in ("HostLock.verify()",
                       "ul.list-gallery:not(.static)",
                       "/sort/newest/", "/sort/popular/",
                       "/search/post/", "mpage/",
                       "a[data-fancybox=images]", "data-srcset",
                       "/model/", "/tag/"):
            self.assertIn(needle, src)
        self.assertNotIn('addQueryParameter("m_orderby"', src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "xarthunter"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/xarthunter/build.gradle.kts")
        self.assertIn("lib-multisrc:xarthunter", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_photos18_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Photos18 detail
        # "[LE] LERB-241" loaded but "0 bab / Tidak ada bab yang
        # ditemukan", cover was the site logo. photos18.com is a
        # Yii photo-gallery site, not a manga theme: cards
        # #videos .card -> /v/<id> (100/page, ?page=N&per-page=100),
        # latest /sort/created, popular /sort/views, search
        # /q/<query> (the /?q= form), detail h1.title + breadcrumb
        # category, reader #content .imgHolder
        # a[data-fancybox=gallery] -> img.photos18.com/...avif
        # (49 photos on the sampled album, all on one page).
        src = self.read(
            "lib-multisrc/photos18/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/photos18/Photos18Source.kt")
        for needle in ("HostLock.verify()", "/sort/created",
                       "/sort/views", "/q/", "per-page=100",
                       "imgHolder", "data-fancybox",
                       "Album ("):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        self.assertNotIn("Windows NT", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "photos18"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/photos18/build.gradle.kts")
        self.assertIn("lib-multisrc:photos18", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_hentairun_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): HentaiRun
        # Terbaru "no titles parsed", last error HTTP 404
        # /series/?page=1. hentairun.com is a Next.js gallery
        # site, not Madara/MangaThemesia: cards are
        # a[href=/gallery/<id>/] with thumb.jpg cover + title,
        # latest = /language/<name>/[/page/N/] (english/spanish/
        # french/german/japanese/korean verified live via
        # impit_tls/scrapling_tls; russian mapped by same pattern),
        # popular = homepage [/page/N/], search = /search/?q=<q>.
        # Detail: h1 + og:image cover.jpg + /tag/ /artist/
        # /category/ rows + "Pages: N"; one gallery = one
        # chapter; reader pages synthesized <base>/<i>.webp
        # from cover base (/view/<id>/1/ and /5/ of a 5-page
        # gallery verified live serving 1.webp and 5.webp).
        src = self.read(
            "lib-multisrc/hentairun/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/hentairun/HentaiRunSource.kt")
        for needle in ("HostLock.verify()", "/gallery/",
                       "thumb.jpg", "/language/", "/search/?q=",
                       "Pages:", "Gallery (", ".webp",
                       "og:image"):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "hentairun"]
        self.assertEqual(len(metas), 8)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 2,
                                    meta["lang"])
            gradle = self.read(
                f"src/{meta['lang']}/hentairun/build.gradle.kts")
            self.assertIn("lib-multisrc:hentairun", gradle,
                          meta["lang"])
            self.assertNotIn("lib-multisrc:genericen", gradle,
                             meta["lang"])


    def test_hentaizap_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): HentaiZap (es)
        # Terbaru/Jelajahi showed only 2-3 titles and opening one
        # gave "Language: spanish - (80,463) results", 0 bab.
        # The 8 modules used the generic engine, which took the
        # card's category/language links as titles. hentaizap.com
        # is a gallery site: cards .hz-gallery-card, real title
        # .hz-gallery-card__title a (/gallery/<id>/), cover
        # .hz-gallery-card__cover img thumb.jpg (30/home, 24-25
        # per language/search page, verified live via
        # impit_tls/scrapling_tls). Latest/popular/search =
        # /search/?filter=yes&lt=1|pp=1[&key=<q>] plus the
        # per-language flag en/jp/es/fr/kr/de/ru (es search =
        # 25/25 spanish cards). Detail: h1#gallery-title,
        # .hz-gallery-entity-group rows, "Pages: N", cover.jpg;
        # one gallery = one chapter; detail embeds only 10
        # thumbs (<n>t.jpg), reader /g/<id>/1/ serves <n>.webp,
        # so synthesize 1..N .webp (45.webp of a 45-page gallery
        # verified 206, 46.webp 404).
        src = self.read(
            "lib-multisrc/hentaizap/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/hentaizap/HentaiZapSource.kt")
        for needle in ("HostLock.verify()", ".hz-gallery-card",
                       ".hz-gallery-card__title", "/search/?",
                       "filter=yes", "Pages:", "Gallery (",
                       ".webp"):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "hentaizap"]
        self.assertEqual(len(metas), 8)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 2,
                                    meta["lang"])
            gradle = self.read(
                f"src/{meta['lang']}/hentaizap/build.gradle.kts")
            self.assertIn("lib-multisrc:hentaizap", gradle,
                          meta["lang"])
            self.assertNotIn("lib-multisrc:genericen", gradle,
                             meta["lang"])


    def test_misskon_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): MissKon album
        # "[Bimilstory] Hayun Vol.18 Sexy Cop X-File (120 photos
        # + 3 videos)" detail had 0 chapters. misskon.com is a
        # WordPress Sahifa photo-album site, not a manga theme:
        # cards article.item-list h2.post-box-title a linking
        # /<postid>-<slug>/, detail h1.post-title, preview
        # images .entry img data-src on kul.misskon.com split
        # over post sub-pages /2/ /3/ (.page-link
        # a.post-page-numbers), no chapter links. Live via
        # impit_tls (phone proxy; VM egress times out) +
        # scrapling_tls: latest /[/page/N/] 20 cards, popular
        # /trending/ 20 li.ltp-item, search /?s=<q> 20 cards
        # (page N: /page/N/?s=<q>), reader WP REST
        # /wp-json/wp/v2/posts/<id> content.rendered holds all
        # 36 preview images in one request (last verified 206
        # image/webp); full album is download-only on the site.
        src = self.read(
            "lib-multisrc/misskon/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/misskon/MissKonSource.kt")
        for needle in ("HostLock.verify()",
                       "article.item-list",
                       "h2.post-box-title",
                       "li.ltp-item",
                       "/trending/",
                       "h1.post-title",
                       ".post-tag",
                       "/wp-json/wp/v2/posts/",
                       "a.post-page-numbers",
                       "Album"):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "misskon"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/misskon/build.gradle.kts")
        self.assertIn("lib-multisrc:misskon", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_nhentai_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): NHentai Terbaru
        # "no titles parsed", last error HTTP 404
        # nhentai.net/series/?page=1. All 4 modules (en/all/ja/zh)
        # used the generic engine probing Madara/MangaThemesia URLs;
        # nhentai.net is a gallery site with an official API v2
        # (verified live 28 Dec 2026 via impit_tls + phone proxy;
        # VM egress times out): GET /api/v2/galleries?page=N
        # (25/page, result[] id/english_title/japanese_title/
        # thumbnail galleries/<media>/thumb.webp/num_pages),
        # /api/v2/search?query=language:<name> latest,
        # sort=popular-today for Popular (query=* for "all"),
        # /api/v2/galleries/<id> detail (title{}, cover/thumbnail
        # path, typed tags, upload_date epoch, pages[].path).
        # Thumbs/covers on t.nhentai.net, pages on i.nhentai.net.
        # One gallery = one chapter.
        src = self.read(
            "lib-multisrc/nhentai/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/nhentai/NhentaiSource.kt")
        for needle in ("HostLock.verify()", "/api/v2/galleries",
                       "/api/v2/search", "language:",
                       "popular-today", "t.nhentai.net",
                       "i.nhentai.net", "english_title",
                       "japanese_title", "upload_date",
                       "Gallery ("):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        mods = [m for m in find_extensions() if m["slug"] == "nhentai"]
        self.assertEqual(len(mods), 4)
        for meta in mods:
            self.assertGreaterEqual(meta["versionCode"], 2)
            gradle = self.read(
                f"src/{meta['lang']}/nhentai/build.gradle.kts")
            self.assertIn("lib-multisrc:nhentai", gradle)
            self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_nakedpics_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshots): NakedPics
        # Terbaru listed category cards (Japanese/Teen/Chinese/
        # Beautiful) and detail "Teen Nude Pics" had 0 bab.
        # hotnakedwomen.com homepage is a category grid; real
        # galleries are .grid-item a[href^=/gals/] on /recent/
        # (Latest) and /popular/ (Popular), 30/page, infinite
        # scroll JSON ?cat=<cid>&limit=N&offset=M returning
        # [{g_url,desc,t_url_460,gid}]; search /search/<slug>/
        # (CID = slug, same JSON pagination); detail h1 +
        # .grid-item.thumb a[href=cdni.../1280/...jpg] reader,
        # /tags/ + /models/ + /channels/ genre/author links.
        src = self.read(
            "lib-multisrc/nakedpics/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/nakedpics/NakedPicsSource.kt")
        for needle in ("HostLock.verify()", "/recent/", "/popular/",
                       "/search/", "?cat=", "offset=", "g_url",
                       "t_url_460", "grid-item", "/gals/",
                       "Album ("):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "nakedpics"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/nakedpics/build.gradle.kts")
        self.assertIn("lib-multisrc:nakedpics", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)




    def test_mitaku_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Mitaku post
        # detail filled (title/cover/Cosplayer info) but 0 bab.
        # Mitaku is a WordPress cosplay-album site, not a manga
        # theme: no chapter links exist on a post, so the generic
        # engine made no chapter. Upstream Keiyoushi Mitaku
        # (Cloudflare site, real HTML not fetchable from VM):
        # cards div.article-container article (title a[title],
        # cover img), listing /page/N, search /page/N?s=<q>,
        # next div.wp-pagenavi a.page.larger, detail article h1
        # + og:image + span.cat-links/tag-links + .entry-content
        # info lines (author = Cosplayer), one post = one
        # "Gallery" chapter (video-only posts named as such),
        # reader a.msacwl-img-link data-mfp-src/href.
        src = self.read(
            "lib-multisrc/mitaku/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/mitaku/MitakuSource.kt")
        for needle in ("HostLock.verify()",
                       "div.article-container article",
                       "div.wp-pagenavi a.page.larger",
                       "a.msacwl-img-link", "data-mfp-src",
                       "span.cat-links a", "Cosplayer",
                       "Gallery", "(Video)"):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "mitaku"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/mitaku/build.gradle.kts")
        self.assertIn("lib-multisrc:mitaku", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_nhentaito_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): NHentai.to
        # Terbaru "no titles parsed", last error HTTP 404
        # /series/?page=1. nhentai.to is a gallery site (classic
        # nhentai markup), not Madara/MangaThemesia: cards
        # .gallery a.cover /g/<id>/ + .caption, cover img
        # data-src/src supercdn.site thumb.webp; latest =
        # /language/<name>?page=N (english/japanese/chinese/
        # korean, the module languages), all = /go?page=N
        # (.index-latest only, Popular Now row excluded),
        # popular = /popular?page=N, search = /search/?q=
        # <language> <query> (plain term; "language:english"
        # verified empty live via scrapling_tls + phone proxy).
        # Detail: #info h1, #cover img cover.webp, #tags
        # .tag-container labels + .name values, Pages: N; one
        # gallery = one chapter; reader thumbs
        # .gallerythumb img.lazyload data-src .../<n>t.webp ->
        # full .../<n>.webp (1.webp/28.webp verified HTTP 206).
        src = self.read(
            "lib-multisrc/nhentaito/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/nhentaito/NhentaiToSource.kt")
        for needle in ("HostLock.verify()", ".gallery",
                       ".index-latest", ".caption", "/language/",
                       "/popular", "/search/?q=", "/go?page=",
                       "#tags .tag-container", "Gallery ("):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "nhentaito"]
        self.assertEqual(len(metas), 5)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 2, meta["lang"])
            gradle = self.read(
                f"src/{meta['lang']}/nhentaito/build.gradle.kts")
            self.assertIn("lib-multisrc:nhentaito", gradle, meta["lang"])
            self.assertNotIn("lib-multisrc:genericen", gradle, meta["lang"])


    def test_nhentaixxx_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): NHentai.xxx
        # Terbaru "no titles parsed", last error HTTP 404
        # /series/?page=1. nhentai.xxx is a gallery site, not
        # Madara/MangaThemesia: cards .gallery_item a /g/<id>/ +
        # .caption, cover img.lazy data-src nhentaimg thumb.jpg,
        # data-languages ids en=1/ja=2/zh=3. Latest =
        # /language/<name>/?page=N, all = homepage New Uploads;
        # popular = /language/<name>/popular/?page=N, all =
        # homepage Popular Now; search = /search/?key=<query>
        # (site search is unfiltered, language modules filter
        # client-side by data-languages). Detail: h1, cover.jpg,
        # li.tags labels + .tag_name values, Pages: N; one
        # gallery = one chapter; reader page 1 #fimg data-src
        # .../1.webp gives the image pattern, synthesized 1..N
        # (916.webp of a 916-page gallery verified HTTP 200).
        src = self.read(
            "lib-multisrc/nhentaixxx/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/nhentaixxx/NhentaiXxxSource.kt")
        for needle in ("HostLock.verify()", ".gallery_item",
                       ".caption", "data-languages", "/language/",
                       "/popular/", "/search/?key=", "li.tags",
                       "#fimg", "Gallery ("):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "nhentaixxx"]
        self.assertEqual(len(metas), 4)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 2, meta["lang"])
            gradle = self.read(
                f"src/{meta['lang']}/nhentaixxx/build.gradle.kts")
            self.assertIn("lib-multisrc:nhentaixxx", gradle, meta["lang"])
            self.assertNotIn("lib-multisrc:genericen", gradle, meta["lang"])


    def test_ososedki_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): OSOSEDKI
        # album detail opened (title/description correct) but
        # showed "0 bab / Tidak ada bab yang ditemukan" and no
        # cover. ososedki.com is a photo-album site, not a
        # manga theme: cards are article.gallery-item
        # a.gallery-link (/photos/<owner>_<id>, h3 title, cover
        # img.gallery-img /images/albums/...), which the generic
        # engine only partly matched and album pages have no
        # chapter links. Live via scrapling_tls + phone proxy
        # (impit_tls timed out from VM egress): latest =
        # /?page=N (24 cards, 2569 pages), popular = /top?page=N
        # (24 cards), search = /search?q=<q>&page=N (24 cards),
        # detail h1 "(N leaked photos)", model/cosplay/fandom
        # links, one album = one chapter, reader
        # a[data-gallery=album] hrefs /images/a/1280/.../N.webp
        # in lexicographic filename order (1,10,11..) so pages
        # must be sorted numerically (39 photos sampled, image
        # 39.webp verified HTTP 200 image/webp).
        src = self.read(
            "lib-multisrc/ososedki/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/ososedki/OsosedkiSource.kt")
        for needle in ("HostLock.verify()", "article.gallery-item",
                       "a.gallery-link", "img.gallery-img",
                       "/top", "/search?q=",
                       "a[data-gallery=album]", "Album ("):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "ososedki"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/ososedki/build.gradle.kts")
        self.assertIn("lib-multisrc:ososedki", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_nsfwalbum_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): NSFWalbum
        # Terbaru "no titles parsed", last error HTTP 404
        # /series/?page=1. nsfwalbum.com is a JS photo-album
        # search engine, not a manga theme: the homepage shell
        # has no cards, listings load from
        # /backend.php?&queryString=<q>&prev_items=4&p=N
        # (q empty = newest, q=search=<text> = search; empty
        # body = end/no results), cards figure.video_figure
        # with .video_name a[href=/album/<id>] title and
        # img.thumbPhoto cover (31-32 cards/page sampled).
        # Album page is server-rendered: .gallery_name h6
        # title, .models studio/model links, img.albumPhoto
        # data-src/data-lz thumbs (226 sampled), one album =
        # one chapter. Full images by thumb transform, each
        # verified HTTP 200 live: image.imx.to/u/t/ -> /u/i/,
        # i.imx.to/t/ -> /i/, tN.pixhost.cc/thumbs/ ->
        # imgN.pixhost.cc/images/; unknown hosts resolve
        # lazily via iframe_image.php spirit + backend.php
        # photo JSON. No popular endpoint: Popular = newest.
        src = self.read(
            "lib-multisrc/nsfwalbum/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/nsfwalbum/NsfwAlbumSource.kt")
        for needle in ("HostLock.verify()", "backend.php",
                       "queryString", "prev_items", "video_name",
                       "thumbPhoto", "albumPhoto", "gallery_name",
                       "/u/i/", "pixhost", "iframe_image.php",
                       "Album ("):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        self.assertNotIn("Windows NT", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "nsfwalbum"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/nsfwalbum/build.gradle.kts")
        self.assertIn("lib-multisrc:nsfwalbum", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_onlyhaven_dedicated_parser_20261228_dup2(self):
        # Regression 28 Dec 2026 (user screenshot): OnlyHaven
        # Terbaru "no titles parsed", last error HTTP 404
        # /series/?page=1. cum.st is a SvelteKit SPA with a
        # public JSON API, not a manga theme: latest/search
        # /api/v1/posts?o=&n=50&compact=1&sort=recent&type=media
        # (+&q=), popular /api/v1/posts/popular?...&period=day,
        # detail /api/v1/<service>/user/<creatorId>/post/<id>,
        # cover img.cum.st/thumbnail/<sha256>/preview.webp,
        # reader cdn.cum.st/media/<sha256>/original.jpg.
        src = self.read(
            "lib-multisrc/onlyhaven/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/onlyhaven/OnlyHavenSource.kt")
        for needle in ("HostLock.verify()", "/api/v1/posts",
                       "/api/v1/posts/popular", "period=day",
                       "sort=recent", "thumbnail/", "preview.webp",
                       "cdn.cum.st/media/", "original"):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        self.assertNotIn("Windows NT", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "onlyhaven"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/onlyhaven/build.gradle.kts")
        self.assertIn("lib-multisrc:onlyhaven", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_onisaga_dedicated_parser_20261228_dup2(self):
        # Regression 28 Dec 2026 (user screenshots): OniSaga
        # Terbaru showed only 5 titles and Populer loaded
        # forever, titles glued with "No cover on file ...".
        # onisaga.com is a custom app (new site Nov 2026) with
        # its own RPC API; the generic engine scraped the
        # homepage spotlight only. Dedicated parser on the
        # site API (upstream Keiyoushi all/onisaga v9 shape):
        # POST /api/rpc/catalog/browse {json:{limit,q,languages,
        # sort,cursor}} -> items[] {slug,title,coverUrl} +
        # nextCursor (signed cursor paging, cached per listing);
        # detail/chapters POST /api/rpc/account/titleView
        # {slug,lang,stream,chapters:all,order:desc,cc};
        # reader POST /api/rpc/account/readerView
        # {slug,releaseId} -> bootstrap.manifest.pages[].url
        # (signed /api/media/ urls). Age confirmation cookie
        # via POST /api/age-confirmation. No UA override so
        # the WebView Cloudflare clearance stays valid;
        # Cloudflare 403 gets an honest WebView error.
        src = self.read(
            "lib-multisrc/onisaga/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/onisaga/OniSagaSource.kt")
        for needle in ("HostLock.verify()", "catalog/browse",
                       "account/titleView", "account/readerView",
                       "nextCursor", "coverUrl", "age-confirmation",
                       "Just a moment", "WebView"):
            self.assertIn(needle, src)
        self.assertNotIn("Windows NT", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "onisaga"]
        self.assertEqual(len(metas), 8)
        for m in metas:
            self.assertGreaterEqual(m["versionCode"], 2)
            gradle = self.read(
                f"src/{m['lang']}/onisaga/build.gradle.kts")
            self.assertIn("lib-multisrc:onisaga", gradle)
            self.assertNotIn("lib-multisrc:genericen", gradle)



    def test_rokuhentai_dedicated_parser_20261228_dup2(self):
        # Regression 28 Dec 2026 (user screenshot): Roku Hentai
        # Terbaru "no titles parsed", last error HTTP 404
        # /series/?page=1. rokuhentai.com is a custom gallery site,
        # not a manga theme: cards .site-manga-card linking /<id>
        # (details) and /<id>/0 (reader), cover
        # /_images/cover-thumbnails/<id>.jpg, caption "N images".
        # Verified live via impit_tls + proxy HP: latest = /
        # (24 cards), cursor pagination /?p=<last-id> (noscript
        # NEXT), search = /?q=<query> (tag syntax kind:/language:/
        # tag: per /help), detail .site-manga-info (cover
        # /_images/covers/<id>.jpg, .mdc-chip__text tags), one
        # gallery = one chapter, reader /<id>/0 carries every
        # /_images/pages/<id>/<n>.jpg (183 on the sampled gallery).
        # No popular endpoint, so Popular = Latest.
        src = self.read(
            "lib-multisrc/rokuhentai/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/rokuhentai/RokuHentaiSource.kt")
        for needle in ("HostLock.verify()", ".site-manga-card",
                       ".site-manga-card__title--primary",
                       "site-search-noscript", "/?q=",
                       ".site-manga-info", ".mdc-chip__text",
                       "/_images/pages/", ".site-reader__image"):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions() if m["slug"] == "rokuhentai"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/rokuhentai/build.gradle.kts")
        self.assertIn("lib-multisrc:rokuhentai", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_rokuhentai_precursor_beacon_not_challenge_20261228(self):
        # Regression 28 Dec 2026 22:37 WITA (user screenshot):
        # Populer "Cloudflare meminta verifikasi" while the site
        # opened fine in WebView. Normal pages carry the
        # /cdn-cgi/challenge-platform/scripts/precursor beacon
        # after clearance; the parser's bare "challenge-platform"
        # substring check threw before parsing cards. Live home
        # verified 200 with .site-manga-card + precursor beacon.
        src = self.read(
            "lib-multisrc/rokuhentai/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/rokuhentai/RokuHentaiSource.kt")
        self.assertIn("isChallengePage(body)", src)
        self.assertIn("challenge-platform/scripts/precursor", src)
        self.assertIn("challenge-platform/scripts/jsd", src)
        self.assertNotIn('body.contains("challenge-platform")', src)
        metas = [m for m in find_extensions() if m["slug"] == "rokuhentai"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 3)

    def test_pururin_dedicated_parser_20261228_dup2(self):
        # Regression 28 Dec 2026 (user screenshot): Pururin detail
        # "The Price of Sin" showed a chapter from another gallery
        # and reader "no page images found". The 3 modules
        # (all/en/ja) used the generic engine; pururin.me is a
        # gallery site: cards a.card-gallery (/gallery/<id>/<slug>,
        # img.card-img-top cover.jpg, .meta .title h2), latest =
        # /browse/tags/language/<id>/<name> (english 13010,
        # japanese 13011; all = homepage /?page=N), popular =
        # /browse?sort=most-popular&page=N, search =
        # /search?q=<query>&page=N. Detail: h1 span[itemprop=name],
        # img.cover, tag links /browse/tags/<kind>/<id>/<slug>,
        # span[itemprop=numberOfPages]; one gallery = one chapter;
        # reader synthesizes <cover-dir>/<i>.jpg 1..N (102.jpg of
        # the 102-page screenshot gallery verified HTTP 200 via
        # impit_tls + phone proxy; VM egress times out).
        src = self.read(
            "lib-multisrc/pururin/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/pururin/PururinSource.kt")
        for needle in ("HostLock.verify()", "a.card-gallery",
                       "card-img-top", "sort=most-popular",
                       "/browse/tags/language/", "/search?q=",
                       "numberOfPages", "Gallery ("):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions() if m["slug"] == "pururin"]
        self.assertEqual(len(metas), 3)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 2, meta["lang"])
            gradle = self.read(
                f"src/{meta['lang']}/pururin/build.gradle.kts")
            self.assertIn("lib-multisrc:pururin", gradle, meta["lang"])
            self.assertNotIn("lib-multisrc:genericen", gradle, meta["lang"])

    def test_naisho_dedicated_parser_20261228_dup2(self):
        # Regression 28 Dec 2026 (user screenshot): Naisho Terbaru
        # CloudflareException even though WebView opens the site.
        # Two causes: (1) generic engine isCloudflareChallenge
        # matched "challenge-platform" in the CF JSD beacon script
        # (/cdn-cgi/challenge-platform/scripts/jsd/main.js) that
        # normal Naisho pages carry -- false positive; (2) Naisho
        # is a Laravel Livewire gallery site, cards are lazy:
        # /g post-grid __lazyLoad dispatch posts-loaded items,
        # loadMore cursor paging, search /g?search=, popular
        # /trending island __lazyLoadIsland fragment cards,
        # detail /g/<slug> SSR, reader /g/<slug>/1 pages JSON.
        # Verified live 28 Dec 2026 via scrapling_tls.
        src = self.read(
            "lib-multisrc/naisho/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/naisho/NaishoSource.kt")
        for needle in ("HostLock.verify()", "__lazyLoad",
                       "__lazyLoadIsland", "posts-loaded", "loadMore",
                       "post-grid", "X-CSRF-TOKEN", "Gallery ("):
            self.assertIn(needle, src)
        generic = self.read(
            "lib-multisrc/genericen/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/genericen/GenericEnSource.kt")
        self.assertIn("challenge-platform/scripts/jsd", generic)
        metas = [m for m in find_extensions() if m["slug"] == "naisho"]
        self.assertEqual(len(metas), 1)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 2, meta["lang"])
            gradle = self.read(
                f"src/{meta['lang']}/naisho/build.gradle.kts")
            self.assertIn("lib-multisrc:naisho", gradle, meta["lang"])
            self.assertNotIn("lib-multisrc:genericen", gradle, meta["lang"])


    def test_pornsticky_dedicated_parser_20261228_dup2(self):
        # Regression 28 Dec 2026 (user screenshot): PornSticky
        # Terbaru "no titles parsed", last error HTTP 404
        # pornsticky.com/series/?page=1. The module used the
        # generic engine probing Madara/MangaThemesia URLs;
        # pornsticky.com is a photo-gallery site whose homepage
        # is a category grid. Real galleries are
        # #container li a[href^=/pics/<slug>-<id>/] cards
        # (img data-src cdni.pornsticky.com/460/...), listing
        # /search/<slug>/ + /search/<slug>/<page>/ (160/page,
        # next link .pagination a.next; unknown slug = HTTP 410),
        # detail h1 + a.person author + [data-related] genres,
        # one gallery = one chapter, reader a.ss-image href
        # cdni.../1280/...jpg (16 photos on sampled gallery,
        # image HTTP 200 via impit_tls + phone proxy; VM egress
        # times out on this host). No latest/popular endpoint
        # exists (/recent/, /popular/, /latest/, /top/ all 404),
        # so both use the broad /search/porn/ listing.
        src = self.read(
            "lib-multisrc/pornsticky/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/pornsticky/PornStickySource.kt")
        for needle in ("HostLock.verify()", "/search/porn/",
                       "/pics/", "ss-image", "data-related",
                       "a.person", "Album ("):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "pornsticky"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/pornsticky/build.gradle.kts")
        self.assertIn("lib-multisrc:pornsticky", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)



    def test_simplycosplay_dedicated_parser_20261228_dup2(self):
        # Regression 28 Dec 2026 (user screenshot): Simply Cosplay
        # detail "Chainsaw Man" loaded but "0 bab". Site is a
        # Next.js photo-set gallery: listing cards a.th ->
        # /sets/<slug> on /sets (new) and /sets?sort=hot, search
        # /search?q=, detail h1 + persona/tags, reader thumbnails
        # img[alt^=Image] srcset up to 1440w. Generic engine
        # matched /series/<slug> collection pages, which have no
        # chapter anchors. Old /series/ entries become chapters
        # = their set cards.
        src = self.read(
            "lib-multisrc/simplycosplay/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/simplycosplay/"
            "SimplyCosplaySource.kt")
        for needle in ("HostLock.verify()", "/sets?sort=hot",
                       "/search?q=", "a.th", "/sets/",
                       "Album ("):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "simplycosplay"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/simplycosplay/build.gradle.kts")
        self.assertIn("lib-multisrc:simplycosplay", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)



    def test_pandachaika_dedicated_parser_20261228_dup2(self):
        # Regression 28 Dec 2026 (user screenshot): PandaChaika
        # Terbaru "no titles parsed", last error HTTP 404
        # /series/?page=1. panda.chaika.moe is a zip-archive
        # backup site, not a manga theme. Verified live via
        # impit_tls + phone proxy (VM egress times out): cover
        # cards .as-card (a.as-card-title /archive/<id>/,
        # img.as-card-cover thumb2.jpg, 48/page) on
        # /search/?view=cover with sort=public_date (latest) /
        # sort=rating (popular), title= search, tags=
        # language:english (12771) / language:japanese (53);
        # indonesian/chinese tags have no results, so id/zh/all
        # stay unfiltered. Detail JSON /api/?archive=<id>
        # (title/filecount/tags). Reader: archive-images API is
        # auth-only, so pages come from the public zip download
        # via HTTP Range: central directory maps entries
        # (stored, method 0 verified), an image interceptor
        # range-fetches one entry and inflates method 8. The
        # extensions API has no getImage() override (compile
        # error in Publish run 52302484716), so never re-add it.
        src = self.read(
            "lib-multisrc/pandachaika/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/pandachaika/PandaChaikaSource.kt")
        for needle in ("HostLock.verify()", ".as-card",
                       "a.as-card-title", "view=cover",
                       "sort=public_date", "sort=rating",
                       "language:english", "/api/?archive=",
                       "/download/", "Range", "Gallery (",
                       "imageInterceptor", "pc1:"):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "pandachaika"]
        self.assertEqual(len(metas), 5)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 2,
                                    meta["lang"])
            gradle = self.read(
                f"src/{meta['lang']}/pandachaika/build.gradle.kts")
            self.assertIn("lib-multisrc:pandachaika", gradle,
                          meta["lang"])
            self.assertNotIn("lib-multisrc:genericen", gradle,
                             meta["lang"])


    def test_xarthunter_dedicated_parser_20261228_dup2(self):
        # Regression 28 Dec 2026 (user screenshot): XArt Hunter
        # Terbaru "no titles parsed", last error HTTP 404
        # /series/?page=1. xarthunter.com is a WordPress
        # photo-album site (masonry theme, same family as
        # Femjoy Hunter), not a manga theme: album cards are
        # ul.list-gallery li figure a[href=/<slug>/][title],
        # which the generic engine matches nowhere. Live via
        # impit_tls + phone proxy: latest /sort/newest/
        # [/mpage/N/] (20 cards), popular /sort/popular/,
        # search /search/post/<q>/, detail h1 + /tag/ links,
        # reader a[data-fancybox=images] with largest size in
        # data-srcset (16 photos sampled); one album = chapter.
        src = self.read(
            "lib-multisrc/xarthunter/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/xarthunter/XArtHunterSource.kt")
        for needle in ("HostLock.verify()",
                       "ul.list-gallery:not(.static)",
                       "/sort/newest/", "/sort/popular/",
                       "/search/post/", "mpage/",
                       "a[data-fancybox=images]", "data-srcset",
                       "/model/", "/tag/"):
            self.assertIn(needle, src)
        self.assertNotIn('addQueryParameter("m_orderby"', src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "xarthunter"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/xarthunter/build.gradle.kts")
        self.assertIn("lib-multisrc:xarthunter", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_photos18_dedicated_parser_20261228_dup2(self):
        # Regression 28 Dec 2026 (user screenshot): Photos18 detail
        # "[LE] LERB-241" loaded but "0 bab / Tidak ada bab yang
        # ditemukan", cover was the site logo. photos18.com is a
        # Yii photo-gallery site, not a manga theme: cards
        # #videos .card -> /v/<id> (100/page, ?page=N&per-page=100),
        # latest /sort/created, popular /sort/views, search
        # /q/<query> (the /?q= form), detail h1.title + breadcrumb
        # category, reader #content .imgHolder
        # a[data-fancybox=gallery] -> img.photos18.com/...avif
        # (49 photos on the sampled album, all on one page).
        src = self.read(
            "lib-multisrc/photos18/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/photos18/Photos18Source.kt")
        for needle in ("HostLock.verify()", "/sort/created",
                       "/sort/views", "/q/", "per-page=100",
                       "imgHolder", "data-fancybox",
                       "Album ("):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        self.assertNotIn("Windows NT", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "photos18"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/photos18/build.gradle.kts")
        self.assertIn("lib-multisrc:photos18", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_xiutaku_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Xiutaku Terbaru
        # "no titles parsed", last error HTTP 404 /series/?page=1.
        # xiutaku.com is a photo-album site (Buon Dua family), not
        # a manga theme: cards are .items-row (.item-thumb img +
        # .page-header a href /<id>), latest = /?start=N, popular =
        # /hot?start=N, search = /?search=<q>&start=N (20 cards/
        # page, verified live via impit_tls + phone proxy; VM
        # egress times out on this host). One album = one chapter;
        # reader images are .article-fulltext img split over
        # ?page=1..5 (90 photos on the sampled album), related
        # .items-row cards on the detail page excluded.
        src = self.read(
            "lib-multisrc/xiutaku/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/xiutaku/XiutakuSource.kt")
        for needle in ("HostLock.verify()", ".items-row",
                       ".article-fulltext img", "/hot", "start=",
                       "search=", "Album"):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        self.assertNotIn("Windows NT", src)
        metas = [m for m in find_extensions() if m["slug"] == "xiutaku"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/xiutaku/build.gradle.kts")
        self.assertIn("lib-multisrc:xiutaku", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_toonlook_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): ToonLook detail
        # loaded with 84 chapters but reader said "Tidak ada
        # halaman gambar / no page images found". Mangora theme:
        # chapter HTML has no page <img>; pages live in inline
        # chapterData JSON (base https://img.toonlook.com/images/
        # <lang>/<mangaId>/<chapterDir>, data = base64 JSON
        # [{src,w,h}]) and each page image is strip-scrambled
        # (imageScramble stripHeight 500, salt
        # toonlook-mangora-scramble-v1, seed SHA-256 of
        # salt|strip|lang/manga/chapter/file, mulberry32
        # Fisher-Yates) -- descrambled in an interceptor, proven
        # on Skillful Hands ch.1 page 1 (720x5000, 13 pages).
        # Cards .manga-item, popular /top-manhwa/, latest
        # /manhwa/?sortby=latest, search /?s=<q>, detail h1 +
        # .manga-genres a + .manga-status__label, chapters
        # a[href*=-chapter-] deduped (Read First/Last excluded).
        # zh module uses /zh prefix (images/zh verified live).
        src = self.read(
            "lib-multisrc/toonlook/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/toonlook/ToonLookSource.kt")
        for needle in ("HostLock.verify()", ".manga-item",
                       "/top-manhwa/", "sortby=latest", "?s=",
                       ".manga-genres", "chapterData",
                       "img.toonlook.com", "imageScramble",
                       "toonlook-mangora-scramble-v1",
                       "descramble", "mulberry32",
                       "data-reader-boundary"):
            self.assertIn(needle, src)
        self.assertNotIn("Windows NT", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "toonlook"]
        self.assertEqual(len(metas), 3)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 2)
            gradle = self.read(
                f"src/{meta['lang']}/toonlook/build.gradle.kts")
            self.assertIn("lib-multisrc:toonlook", gradle)
            self.assertNotIn("lib-multisrc:genericen", gradle)



    def test_projectsuki_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshots): Project Suki
        # Terbaru listed titles (with "new" badge glued into titles)
        # then "Hasil tidak ditemukan" on scroll, and Chapter 113
        # reader showed 1/1 (only the credit image). Site is a
        # custom FoOlSlide-like app (/book/<id>, /read/<book>/
        # <chapter>/<page>), not WordPress: homepage .item cards =
        # Latest Chapters (30, no pagination), .trending = popular,
        # search /search?q=&page=<0-based> .browse h4 cards, detail
        # h2[itemprop=title] + .strong label rows + chapter table
        # a[href^=/read/], reader .strip-reader first image plus
        # POST /callpage {bookid,chapterid,first:true} JSON src
        # with the remaining page images (ch 113 = 26 pages live).
        src = self.read(
            "lib-multisrc/projectsuki/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/projectsuki/ProjectSukiSource.kt")
        for needle in ("HostLock.verify()", ".item", ".trending",
                       "/search?q=", ".browse", "itemprop",
                       "/callpage", "strip-reader", "chapterid"):
            self.assertIn(needle, src)
        self.assertNotIn("Windows NT", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "projectsuki"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/projectsuki/build.gradle.kts")
        self.assertIn("lib-multisrc:projectsuki", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_v2ph_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): V2PH detail
        # loaded (title/cover/description) but "0 bab". v2ph.com
        # is a photo-album site, not a manga theme: cards are
        # div.card a.media-cover[href=/album/<slug>] + h6 title,
        # latest = empty search /search/?page=N (16 cards),
        # popular = homepage Featured Albums section (12),
        # search = /search/?q=<q>&page=N, detail h1 + dl
        # Vendor/Model/Tags/Date/Photos, reader img.album-photo
        # cdn.v2ph.com/photos/*.jpg (first 10 free; ?page=2+
        # is login-gated, never bypassed).
        src = self.read(
            "lib-multisrc/v2ph/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/v2ph/V2PhSource.kt")
        for needle in ("HostLock.verify()", "media-cover",
                       "featured-albums-title", "/search/?",
                       "album-photo", "cdn.v2ph.com/photos"):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "v2ph"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/v2ph/build.gradle.kts")
        self.assertIn("lib-multisrc:v2ph", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_xasiatalbums_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): XAsiat Albums
        # detail loaded (title/cover/description) but "0 bab".
        # xasiat.com is a KVS tube site, not a manga theme:
        # listings come from the async block endpoint
        # /albums/?mode=async&function=get_block&block_id=
        # list_albums_common_albums_list&from=N&sort_by=...
        # (12/page, cards .list-albums .item a[href*=/albums/]),
        # search block list_albums_albums_list_search_result on
        # /search/search/ with from_albums, detail .entry-title
        # + og:image/og:description + .info-content tag links,
        # reader a[href*=/get_image/] full images (href ends
        # .jpg/ with trailing slash). One album = one chapter.
        # Site is hard-Cloudflare from VM and phone proxy; on
        # the phone listing/detail already load, so no UA
        # override (WebView clearance must stay valid) and
        # X-Requested-With only on HTML requests, not images.
        src = self.read(
            "lib-multisrc/xasiatalbums/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/xasiatalbums/XAsiatAlbumsSource.kt")
        for needle in ("HostLock.verify()",
                       "list_albums_common_albums_list",
                       "list_albums_albums_list_search_result",
                       "mode=async", "function=get_block",
                       "from_albums", "album_viewed_week",
                       "post_date", ".list-albums .item",
                       ".entry-title", ".info-content",
                       "/get_image/", "X-Requested-With"):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "xasiatalbums"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/xasiatalbums/build.gradle.kts")
        self.assertIn("lib-multisrc:xasiatalbums", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_yabai_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Yabai Terbaru
        # "no titles parsed", last error HTTP 404 /series/?page=1.
        # yabai.si is a Laravel + Inertia gallery behind
        # DDoS-Guard, not a manga theme: listings are
        # POST /g {cat,lng,qry,tag,cursor} with X-Inertia +
        # X-Inertia-Version + X-XSRF-TOKEN (tokens from the
        # homepage), detail GET /g/<slug>, reader
        # GET /g/<slug>/read (props.pages.data.list root/code/
        # head/hash/rand/type). Structure follows the upstream
        # Keiyoushi Yabai source (Apache-2.0); the site itself
        # is DDoS-Guard-blocked from VM and phone proxy, so no
        # UA override (WebView clearance must stay valid) and
        # the __ddg2_ cookie check is kept. One gallery = one
        # chapter.
        src = self.read(
            "lib-multisrc/yabai/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/yabai/YabaiSource.kt")
        for needle in ("HostLock.verify()", "X-Inertia",
                       "X-Inertia-Version", "X-XSRF-TOKEN",
                       "/g", "post_list", "next_cursor",
                       "/read", "__ddg2_",
                       "check.ddos-guard.net"):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "yabai"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/yabai/build.gradle.kts")
        self.assertIn("lib-multisrc:yabai", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)



    def test_naisho_wire_selectors_unescaped_20261228(self):
        # Regression 28 Dec 2026 evening (user screenshot): Terbaru
        # "post-grid missing -- https://naisho.moe/g" on the phone
        # while /g served wire:name="post-grid" and WebView opened
        # /home fine. Cause: Jsoup selectors escaped the colon
        # ([wire\\:name=...]) and matched nothing. Upstream
        # Keiyoushi Naisho (Apache-2.0) selects unescaped
        # [wire:name=post-grid]; also X-Livewire: 1 and _token in
        # the Livewire payload. Verified live: /g + search 24
        # items, loadMore 24, /trending 18 cards, detail/reader.
        src = self.read(
            "lib-multisrc/naisho/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/naisho/NaishoSource.kt")
        for needle in ("[wire:name=post-grid]",
                       "[wire:name=pages::trending]",
                       "div[wire:key^=post-]",
                       '\"X-Livewire\", \"1\"', '\"_token\"'):
            self.assertIn(needle, src)
        self.assertNotIn("wire\\\\:", src)
        metas = [m for m in find_extensions() if m["slug"] == "naisho"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 3)

    def test_18porncomic_new_badge_not_title_20261229(self):
        # Regression 29 Dec 2026 (user screenshot): Populer every
        # title "New", cover red NEW placeholder. Homepage cards
        # (.story_item) carry a badge <img alt="New" src=/new.gif>
        # inside .mg_chapter; the generic engine took the badge as
        # title+cover. Dedicated parser: title .mg_name a, cover
        # .story_images img, badge rejected. Live via impit_tls:
        # popular /list-manga?order_by=views, latest
        # order_by=lastest (site typo), search ?search=<q>,
        # /list-manga/<page> pagination, 20 cards/page; detail
        # .detail_name h1 + .chapter_box a.chapter_num; reader
        # slides_p_path base64 page URLs.
        src = self.read(
            "lib-multisrc/18porncomic/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/s18porncomic/PornComic18Source.kt")
        for needle in ("HostLock.verify()", ".story_item",
                       ".mg_name a", ".story_images img",
                       "new.gif", "order_by=views",
                       "order_by=lastest", "search=",
                       "/list-manga", ".detail_name h1",
                       "a.chapter_num", "slides_p_path"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "18porncomic"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/en/18porncomic/build.gradle.kts")
        self.assertIn("lib-multisrc:18porncomic", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)




    def test_chikari_dedicated_parser_20261229(self):
        # Regression 29 Dec 2026 (user screenshot): Terbaru "no
        # titles parsed" from the generic engine. chikari.moe is a
        # SvelteKit SPA with no cards in listing HTML. Dedicated
        # parser adapted from upstream Keiyoushi Chikari
        # (Apache-2.0), verified live via impit_tls + curl:
        # /api/series?sort=popular|updated&type=manga|manhwa|manhua
        # &content_rating=...&limit=36&offset=N (36 cards, search
        # "solo" -> Solo Leveling), detail /api/series/<slug>,
        # chapters /chapters?order=desc&limit=200 (per-scanlator
        # ?scan= rows), reader /chapters/<number> pages[].
        # HTTP 429 challenge_required = honest WebView error,
        # Turnstile never automated; requests spaced 2s.
        src = self.read(
            "lib-multisrc/chikari/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/chikari/ChikariSource.kt")
        for needle in ("HostLock.verify()", "/api/series",
                       '"sort"', '"updated"', '"popular"',
                       "content_rating", "challenge_required",
                       "/chapters", '"scan"', "cover_url",
                       "alt_titles", "ContentRatingFilter",
                       "GenreFilter"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "chikari"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/en/chikari/build.gradle.kts")
        self.assertIn("lib-multisrc:chikari", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_alphamanga_dedicated_parser_20261229(self):
        # Regression 29 Dec 2026 (user screenshot): Alpha Manga
        # Terbaru "no titles parsed" from the generic engine
        # (empty response on the series archive page).
        # alpha-manga.com is the official Alpha Manga site
        # (Vue/Laravel), not a WordPress manga theme. Verified
        # live via impit_tls 29 Dec 2026: latest/search JSON
        # /manga/search.json?page=&query= (20/page, total 105,
        # has_more), Popular = homepage "Trending" section
        # cards, detail /manga/<id> with chapter-list
        # :initial-episodes JSON (free/unlock), reader
        # /manga/<id>/<episode> viewer-manga-horizontal
        # v-bind:pages signed webp URLs ("first"/"last" markers
        # skipped); unlock episodes show an unlock form instead
        # of pages and must error honestly (WebView), never fake.
        src = self.read(
            "lib-multisrc/alphamanga/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/alphamanga/AlphaMangaSource.kt")
        for needle in ("HostLock.verify()", "/manga/search.json",
                       "Trending", "initial-episodes",
                       "viewer-manga-horizontal", "unlock"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "alphamanga"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/en/alphamanga/build.gradle.kts")
        self.assertIn("lib-multisrc:alphamanga", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_artlapsa_dedicated_parser_20261229(self):
        # Regression 29 Dec 2026 (user screenshot): detail 38
        # chapters but reader "no page images found" on
        # artlapsa.com/read/<uuid>. Generic engine looked for page
        # img tags; this Keyoapp/Livewire site embeds reader pages
        # as escaped JSON in x-data immersiveReader JSON.parse
        # (56 pages live via impit_tls on the screenshot chapter).
        # Adapted from upstream Keiyoushi ArtLapsa/KeyoappLivewire
        # (Apache-2.0): popular /search?sort=popular, latest
        # /latest, search /search?title= (100-char cap), cards
        # main#main-content [wire:key*=serie], paid/upcoming
        # chapters excluded.
        src = self.read(
            "lib-multisrc/artlapsa/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/artlapsa/ArtLapsaSource.kt")
        for needle in ("HostLock.verify()", "immersiveReader",
                       "JSON.parse('", "sort=popular", "/latest?page=",
                       "title=", "take(100)",
                       "main#main-content [wire:key*=serie]",
                       "img[alt$=' cover']", "#chapters",
                       "star-circle"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions() if m["slug"] == "artlapsa"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/en/artlapsa/build.gradle.kts")
        self.assertIn("lib-multisrc:artlapsa", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_comicland_dedicated_parser_20261229(self):
        # Regression 29 Dec 2026 05:58 WITA (user screenshot):
        # ComicLand Terbaru empty, generic engine probed Madara/
        # MangaThemesia URLs on comicland.org (React SPA). Dedicated
        # parser on the site JSON API found in its JS bundle:
        # api.comicland.org/api/comics (Terbaru), /comics/popular,
        # /comic/search?q=, /comic/detail?slug=,
        # /chapter/pages_by_index?slug=&index=. Verified live
        # 29 Dec 2026: list/popular/search/detail 45 chapters,
        # reader pages + cover HTTP 200 on cdn.comicland.org.
        src = self.read(
            "lib-multisrc/comicland/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/comicland/ComicLandSource.kt")
        for needle in ("HostLock.verify()", "api.comicland.org/api",
                       "/comics/popular", "/comic/search",
                       "/comic/detail?slug=",
                       "/chapter/pages_by_index",
                       "cover_url", "chapter_index"):
            self.assertIn(needle, src)
        self.assertNotIn('addQueryParameter("m_orderby"', src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "comicland"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/en/comicland/build.gradle.kts")
        self.assertIn("lib-multisrc:comicland", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_dankefrslesen_dedicated_parser_20261229(self):
        # Regression 29 Dec 2026 06:03 WITA (user screenshot):
        # Terbaru empty, generic engine probing ended at
        # /manga/ 404 on danke.moe. Site is Guya (upstream
        # Keiyoushi Guya multisrc, Apache-2.0): JSON API
        # /api/get_all_series/ (656 series, last_updated) and
        # /api/series/<slug>/ (chapters groups pages).
        # Live 29 Dec 2026: latest Rentarou's Family first,
        # 100 Girlfriends detail 308 chapters, reader page
        # /media/manga/<slug>/chapters/<folder>/<group>/<file>
        # HTTP 206, cover 206.
        src = self.read(
            "lib-multisrc/dankefrslesen/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/dankefrslesen/DankeSource.kt")
        for needle in ("HostLock.verify()", "/api/get_all_series/",
                       "/api/series/", "last_updated", "is_public",
                       "/media/manga/", "/chapters/", "release_date"):
            self.assertIn(needle, src)
        self.assertNotIn('addQueryParameter("m_orderby"', src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "dankefrslesen"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/en/dankefrslesen/build.gradle.kts")
        self.assertIn("lib-multisrc:dankefrslesen", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_decadencescans_dedicated_parser_20261229(self):
        # Regression 29 Dec 2026 06:04 WITA (user screenshot):
        # detail showed only 2 chapters "Read First/Read Last" and
        # reader 1/1 page. Generic engine took the Madara
        # Read First/Last buttons as chapters; reader default is
        # paged style (1 of 30). Dedicated Madara parser: chapters
        # only from POST <manga>/ajax/chapters/ li.wp-manga-chapter
        # under the manga's own slug, reader ?style=list
        # img.wp-manga-chapter-img. Verified live 29 Dec 2026 via
        # impit_tls: Sexy Tanaka-san 25 chapters, chapter 10C
        # reader 30 pages, listing 10 cards/page.
        src = self.read(
            "lib-multisrc/decadencescans/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/decadencescans/DecadenceScansSource.kt")
        for needle in ("HostLock.verify()", "ajax/chapters/",
                       "li.wp-manga-chapter", "style=list",
                       "img.wp-manga-chapter-img", ".page-item-detail",
                       "m_orderby=views", "m_orderby=latest",
                       "post_type=wp-manga"):
            self.assertIn(needle, src)
        self.assertNotIn("Read First", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "decadencescans"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/en/decadencescans/build.gradle.kts")
        self.assertIn("lib-multisrc:decadencescans", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)



    def test_fsicomics_dedicated_parser_20261229(self):
        # Regression 29 Dec 2026 06:17 WITA (user screenshot):
        # Terbaru empty, generic engine probed /series/?page=1
        # -> 404. fsicomics.com (+ es/pt/fr/it/de subdomains) is
        # WordPress/Foxiz: one post = one chapter/gallery.
        # Listing/search via WP REST /wp-json/wp/v2/posts
        # (per_page=22, search=, _embed=wp:featuredmedia cover,
        # X-WP-TotalPages pagination; no views orderby exists,
        # so Popular reuses Latest), detail h1 + og:image +
        # a[rel=tag] + series chapters .fsi-cc-ch-opt-txt/#N,
        # reader figure.wp-block-image img (verified live via
        # impit_tls timeout from VM, phone proxy 200: latest
        # REST cards + cover, search "natural instinct" 20
        # total, detail Parinam Chapter 2 with 2 series
        # chapters, reader 113 pages).
        src = self.read(
            "lib-multisrc/fsicomics/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/fsicomics/FsiComicsSource.kt")
        for needle in ("HostLock.verify()", "/wp-json/wp/v2/posts",
                       "_embed=wp:featuredmedia", "X-WP-TotalPages",
                       "fsi-cc-ch-opt-txt", "figure.wp-block-image img",
                       "a[rel=tag]", "Just a moment"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "fsicomics"]
        self.assertEqual(len(metas), 6)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 2)
            gradle = self.read(
                f"src/{meta['lang']}/fsicomics/build.gradle.kts")
            self.assertIn("lib-multisrc:fsicomics", gradle)
            self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_inkwell_dedicated_parser_20261229(self):
        # Regression 29 Dec 2026 06:40 WITA (user screenshot):
        # chapter names "Chapter 2723m ago" (relative time glued
        # to the name, number parsed as 2723, 2696 chapters
        # "missing", every date "Hari Ini"). Generic engine took
        # the whole anchor text; inkwelt.xyz is Next.js and the
        # name/time are separate spans. Dedicated parser reads
        # the RSC payload chapters array (id/name/number/
        # scanlator/uploadedAt epoch) so names stay clean,
        # numbers come from "Chapter N" in the name (the payload
        # number field is the group number on e.g. Berserk
        # "Group 2 Chapter 386"), and dates are real.
        # Verified live 29 Dec 2026 via impit_tls + phone proxy
        # (VM egress timed out): home order=new/order=hot #latest
        # section 60 cards, search q=sotsugyou, detail
        # /title/118294 27 chapters Chapter 27..1 uploadedAt
        # epoch, Berserk /title/161 405 chapters (SSR shows
        # 100), reader /read/1313639 60 pages /api/img/p/.
        src = self.read(
            "lib-multisrc/inkwell/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/inkwell/InkwellSource.kt")
        for needle in ("HostLock.verify()", "inkwelt.xyz",
                       "order=hot", "order=new", "#latest",
                       "/search?lang=", "comic-card",
                       "/title/", "/read/", "/api/img/p/",
                       "uploadedAt", "scanlator",
                       "chapter-panel"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "inkwell"]
        self.assertEqual(len(metas), 2)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 2)
            gradle = self.read(
                f"src/{meta['lang']}/inkwell/build.gradle.kts")
            self.assertIn("lib-multisrc:inkwell", gradle)
            self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_doujinmanhwa_genre_filter_20261229(self):
        # Regression 29 Dec 2026 06:50 WITA (user screenshot):
        # DoujinManhwa filter sheet had no genre to pick. The
        # public catalogue API (/api/public-comics, 2884 titles
        # live via impit_tls + phone proxy) carries genres[] on
        # every title (284 distinct; Harem 1030, MILF+Full Color
        # 280, Action 109), so genre search is possible locally:
        # TriState genre group, include = AND, exclude = NOT,
        # applied in getSearchManga over the cached catalogue.
        src = self.read(
            "src/id/doujinmanhwa/src/main/kotlin/eu/kanade/"
            "tachiyomi/extension/id/doujinmanhwatr/DoujinManhwa.kt")
        for needle in ("getFilterList", "GenreFilter",
                       "Filter.TriState", "STATE_INCLUDE",
                       "STATE_EXCLUDE", '"genres"',
                       '"Harem"', '"MILF"', '"Full Color"'):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "doujinmanhwa"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)


    def test_ahrigallery_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Ahri Gallery
        # Terbaru "no titles parsed", last error HTTP 404
        # /series/?page=1. ahri-gallery.com is a gallery site
        # (route=comic/list, .gallery-group cards 100/page,
        # route=comic/article&comic_id=&c_id= detail with tag table,
        # route=comic/reader with Image_List/IMAGE_SERVER/
        # IMAGE_FOLDER JS), not Madara/MangaThemesia. Search =
        # search_key, popular = sort=fav, language per module via
        # lang_filter cookie. One gallery = one chapter.
        src = self.read(
            "lib-multisrc/ahrigallery/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/ahrigallery/AhriGallerySource.kt")
        for needle in ("HostLock.verify()", "route=comic/list",
                       ".gallery-group", "search_key", "sort=fav",
                       "lang_filter", "route=comic/reader",
                       "Image_List", "IMAGE_SERVER", "IMAGE_FOLDER",
                       "Gallery ("):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions() if m["slug"] == "ahrigallery"]
        self.assertEqual(len(metas), 16)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 2, meta["lang"])
            gradle = self.read(
                f"src/{meta['lang']}/ahrigallery/build.gradle.kts")
            self.assertIn("lib-multisrc:ahrigallery", gradle, meta["lang"])
            self.assertNotIn("lib-multisrc:genericen", gradle, meta["lang"])

    def test_akuma_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Akuma Terbaru
        # showed one coverless entry, then "Hasil tidak ditemukan".
        # All 27 language modules used the generic engine; Akuma is
        # a gallery site (ul.post-loop .title a -> /g/{id}, 60/page,
        # cursor pagination, ?q=language:{tag}; detail entry-cover
        # + info-list Pages; reader /g/{id}/{page}
        # #image-container img). Verified live via Alveria + phone
        # proxy (plain fetch gets DDoS-Guard 403).
        src = self.read(
            "lib-multisrc/akuma/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/akuma/AkumaSource.kt")
        for needle in ("HostLock.verify()", "ul.post-loop",
                       ".title a", "language:", "cursor",
                       "entry-cover", "info-list", "page-loop",
                       "getImageUrl", "Gallery (", "DDoS-Guard"):
            self.assertIn(needle, src)
        ak = [m for m in find_extensions() if m["slug"] == "akuma"]
        self.assertEqual(len(ak), 27)
        for meta in ak:
            self.assertGreaterEqual(meta["versionCode"], 2)
            gradle = self.read(
                f"src/{meta['lang']}/akuma/build.gradle.kts")
            self.assertIn("lib-multisrc:akuma", gradle)
            self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_cinblue_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Cin.blue Terbaru
        # "no titles parsed", last error HTTP 404 /series/?page=1.
        # cin.blue is a Next.js gallery site, not Madara/MangaThemesia.
        # Its own JSON API (found in the site JS chunk, verified live
        # via impit_tls + curl): same.yui.pw/api/v6/search/<q>/<page>/
        # <sort> (popular/date, language:english|japanese|chinese for
        # the module languages, "-" for all) and /book/<id> with
        # title/cover/tags/images.pages[].t (page image verified 200).
        # One gallery = one chapter.
        src = self.read(
            "lib-multisrc/cinblue/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/cinblue/CinBlueSource.kt")
        for needle in ("HostLock.verify()", "same.yui.pw/api/v6",
                       "/search/", "/book/", "language:", "Gallery ("):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions() if m["slug"] == "cinblue"]
        self.assertEqual(len(metas), 4)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 2, meta["lang"])
            gradle = self.read(
                f"src/{meta['lang']}/cinblue/build.gradle.kts")
            self.assertIn("lib-multisrc:cinblue", gradle, meta["lang"])
            self.assertNotIn("lib-multisrc:genericen", gradle, meta["lang"])

    def test_airibox_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Airibox Terbaru
        # "no titles parsed", last error HTTP 404 /series/?page=1.
        # airibox.top is a plain WordPress photo-album blog
        # (twentytwentyfive), not a manga theme: cards are
        # li.wp-block-post in the main ul.wp-block-post-template
        # (.wp-block-post-title a + first .entry-content img as
        # cover, 10/page, /page/N/, 21 pages live; the latest-posts
        # widget reuses the card markup and must be excluded or an
        # empty search returns fake results), search = /?s=<q>
        # (+/page/N/?s=<q>), one post = one chapter, reader =
        # .entry-content img (305-740 photos/post live). No
        # popularity data exists, so Popular = newest.
        src = self.read(
            "lib-multisrc/airibox/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/airibox/AiriboxSource.kt")
        for needle in ("HostLock.verify()", "li.wp-block-post",
                       "ul.wp-block-post-template",
                       "wp-container-core-post-template",
                       ".wp-block-post-title", ".entry-content img",
                       "/page/", "?s=", "Album"):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions() if m["slug"] == "airibox"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/airibox/build.gradle.kts")
        self.assertIn("lib-multisrc:airibox", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_metarthunter_dedicated_parser_20261228(self):
        # Regression 28 Dec 2026 (user screenshot): Metart Hunter
        # Terbaru "no titles parsed", last error HTTP 404
        # /series/?page=1. metarthunter.com is a WordPress
        # photo-album site (masonry theme, same family as
        # Femjoy Hunter/Elite Babes), not a manga theme: cards
        # ul.list-gallery li figure a[href=/<slug>/][title].
        # Live via impit_tls + phone proxy: latest
        # /sort/newest/[/mpage/N/] (20 cards), popular
        # /sort/popular/, search /search/post/<q>/[/mpage/N/]
        # (100 cards sampled), detail h1 + /model/ + /tag/,
        # reader a[data-fancybox=images] largest in
        # data-srcset (18 photos sampled, image HTTP 206);
        # one album = one chapter.
        src = self.read(
            "lib-multisrc/metarthunter/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/metarthunter/MetartHunterSource.kt")
        for needle in ("HostLock.verify()",
                       "ul.list-gallery:not(.static)",
                       "/sort/newest/", "/sort/popular/",
                       "/search/post/", "mpage/",
                       "a[data-fancybox=images]", "data-srcset",
                       "/model/", "/tag/"):
            self.assertIn(needle, src)
        self.assertNotIn('addQueryParameter("m_orderby"', src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "metarthunter"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/metarthunter/build.gradle.kts")
        self.assertIn("lib-multisrc:metarthunter", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_8musesunoriginal_dedicated_parser_20261229(self):
        # Regression 29 Dec 2026 (user screenshot): 8Muses
        # (unoriginal) Terbaru generic titles (Adopted/Artwork
        # repeated), detail 0 chapters. Generic engine guessed
        # WordPress routes on this Next.js gallery site. Titles
        # are the site's real album titles; duplicate titles get
        # slug number appended. Live via impit_tls: /comics 36
        # article.comic-card, /comics/page/N (112), search
        # /?s=<q> single page, detail /comics/<slug> issue links
        # /comics/<slug>/issue-N/read, reader
        # .reader-scroll-stack img.
        src = self.read(
            "lib-multisrc/s8musesunoriginal/src/main/kotlin/eu/"
            "kanade/tachiyomi/multisrc/s8musesunoriginal/"
            "EightMusesUnoriginalSource.kt")
        for needle in ("HostLock.verify()", "article.comic-card",
                       "/comics/page/", "/?s=", "issue-",
                       ".reader-scroll-stack img", "displayTitle",
                       "unwrapNextImage"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "8musesunoriginal"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/en/8musesunoriginal/build.gradle.kts")
        self.assertIn("lib-multisrc:s8musesunoriginal", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_crotpedia_members_only_reader_20261229(self):
        # Regression 29 Dec 2026 06:52 WITA (user screenshot):
        # reader "tidak ada gambar halaman" for Sexy Say Aaah
        # ch.1. That chapter is members-only: anonymous GET
        # 302 -> /login/ (Bride Maid ch.6 too; ch.5 open with
        # 37 .reader-area pages, ch.7 open), no lock marker on
        # detail. Shared ZManga reader parsed the login page
        # and blamed missing images. Dedicated parser detects
        # the login landing and tells the user to log in via
        # WebView first; listing/search/detail proven live
        # 16/16/1 cards, detail 1 chapter (impit_tls + proxy).
        src = self.read(
            "lib-multisrc/crotpedia/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/crotpedia/CrotPediaSource.kt")
        for needle in ("HostLock.verify()", "ZMangaSource",
                       ".reader-area img", "/login",
                       "login khusus member", "WebView"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "crotpedia"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 6)
        gradle = self.read("src/id/crotpedia/build.gradle.kts")
        self.assertIn("lib-multisrc:crotpedia", gradle)
        self.assertIn("lib-multisrc:zmanga", gradle)


    def test_apcomics_chapters_own_slug_only_20261229(self):
        # Regression 29 Dec 2026 (user screenshot): AP Comics
        # "Sinful Lust" showed 14 chapters that were CHAPTER-1 of
        # many different artists. Madara detail page renders no
        # chapter list (empty #manga-chapters-holder, AJAX-loaded)
        # but its sidebar latest-releases widget links other
        # series; the generic engine scanned those (live via
        # impit_tls: 15 foreign chapter links, 0 own). Dedicated
        # parser takes chapters ONLY from POST
        # <manga>/ajax/chapters/ filtered to the series slug
        # (live: 14 own chapters). Listing /manga/?m_orderby=
        # views|latest .page-item-detail, search
        # /?s=&post_type=wp-manga, reader .reading-content img.
        src = self.read(
            "lib-multisrc/apcomics/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/apcomics/ApComicsSource.kt")
        for needle in ("HostLock.verify()", "/ajax/chapters/",
                       "li.wp-manga-chapter a[href]",
                       '"/manga/$slug/"', ".page-item-detail",
                       "m_orderby=", "post_type=wp-manga",
                       ".reading-content img"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "apcomics"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/en/apcomics/build.gradle.kts")
        self.assertIn("lib-multisrc:apcomics", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_erisscans_dedicated_parser_20261229(self):
        # Regression 29 Dec 2026 (user screenshot): reader "no page
        # images found" on /chapter/663b2e1e47a-663b2f9329c/ and
        # blank cover. erisscans.com (cdn.meowing.org family)
        # renders covers as background-image divs and reader pages
        # as img.myImage[uid] placeholders loaded from
        # cdn.meowing.org/uploads/<uid>; the generic engine found
        # neither. Live: Trending 6, Latest Updates 12, library
        # 401 cards, detail 12 chapters (11-12 locked c=100),
        # reader 12 pages.
        src = self.read(
            "lib-multisrc/erisscans/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/erisscans/ErisScansSource.kt")
        for needle in ("HostLock.verify()", '"Trending"',
                       '"Latest Updates"', "/series/",
                       "button[id][title]", "background-image",
                       "a[href^=/chapter/][title]",
                       "img.myImage[uid]",
                       "https://cdn.meowing.org/uploads/"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "erisscans"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/en/erisscans/build.gradle.kts")
        self.assertIn("lib-multisrc:erisscans", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_baetoon_dedicated_parser_20261229(self):
        # Regression 29 Dec 2026 (user screenshot): detail showed
        # 0 chapters. Baetoon is a Next.js site; generic engine
        # probing found no chapters. Upstream Keiyoushi Baetoon
        # (Apache-2.0) uses /api/titles/search (sort=most-view /
        # lastest-updates, text=), detail chapters grouped by
        # source; live API /api/titles/<id> gave 155 chapters and
        # /api/chapters/<id> 87 pages for Afterlife Diner ch.150.
        src = self.read(
            "lib-multisrc/baetoon/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/baetoon/BaetoonSource.kt")
        for needle in ("HostLock.verify()", "/api/titles/search",
                       "most-view", "lastest-updates",
                       "/api/titles/", "/api/chapters/",
                       "distinctBy { it.optText(\"sourceName\") }",
                       "coverNormal", "pages"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions() if m["slug"] == "baetoon"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/en/baetoon/build.gradle.kts")
        self.assertIn("lib-multisrc:baetoon", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_flamecomics_dedicated_parser_20261229(self):
        # Regression 29 Dec 2026 (user screenshot): Latest showed
        # every series 4x, most covers blank. Generic engine
        # scraped the Next.js HTML, where each card links
        # /series/<id> 3x and covers hide in /_next/image URLs.
        # flamecomics.xyz embeds __NEXT_DATA__ JSON: /browse
        # series[] (168, popularityRank, cover filename), /latest
        # allSeries[], detail series+chapters[] (token), reader
        # chapter.images{}. Cover = cdn.flamecomics.xyz/uploads/
        # images/series/<id>/<cover>?<last_edit> (verified live
        # via phone proxy: browse/latest 168 series, detail
        # series/2 321 chapters, reader 14 pages, cover 200).
        src = self.read(
            "lib-multisrc/flamecomics/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/flamecomics/FlameComicsSource.kt")
        for needle in ("HostLock.verify()", "__NEXT_DATA__",
                       "popularityRank", "allSeries",
                       "cdn.flamecomics.xyz/uploads/images/series/",
                       "distinctBy { it.url }", "\"images\"",
                       "release_date"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "flamecomics"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/en/flamecomics/build.gradle.kts")
        self.assertIn("lib-multisrc:flamecomics", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_dreammanga_dedicated_parser_20261229(self):
        # Regression 29 Dec 2026 (user screenshot): Latest titles
        # became dates ("28.12.2026 of"), detail title carried the
        # chapter ("Contract Admission - Chapter 34") and only
        # 1 chapter showed. dream-manga.com redirects to
        # read.dream-manga.com (DLE): homepage li.latest cards
        # (.latest__title a = clean series title, chapter link
        # /reader/<id>/<ch> carries the date), Popular shelf
        # [data-shelf-panel=popular] a.poster, search /search/<q>
        # .readed cards, detail chapters in __DATA__ JSON
        # (47 chapters live for Contract Admission), reader
        # img.reader__item cut at .chapter-separator (88 pages
        # chapter 1, next chapter appended after separator).
        src = self.read(
            "lib-multisrc/dreammanga/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/dreammanga/DreamMangaSource.kt")
        for needle in ("HostLock.verify()", "read.dream-manga.com",
                       "li.latest", ".latest__title a",
                       "data-shelf-panel=popular", "a.poster",
                       "/search/", ".readed__title a", "__DATA__",
                       "chapter-separator", "img.reader__item",
                       ".page__text", ".page__tags a"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "dreammanga"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/en/dreammanga/build.gradle.kts")
        self.assertIn("lib-multisrc:dreammanga", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_kombatch_genre_chips_split_20261229(self):
        # Regression 29 Dec 2026 06:34 WITA (user screenshot):
        # detail genres merged into one chip
        # "Adult,Ahegao,Femdom,..." plus a useless "N/A" chip.
        # The kumapoi.cc API returns genres comma-joined with NO
        # space after the comma (verified live via impit_tls +
        # phone proxy: /api/series/dosukebe-bijin-yonshimai-
        # harem-ni-youkoso genres="Adult,Ahegao,Femdom,Harem,
        # Mature,Romance,School Girl,Threesome", type=Doujinshi,
        # released=N/A, 6 chapters; latest 30 items/169 pages,
        # search Dosukebe 30, reader ch.6 = 27 images). The app
        # splits genre chips on ", ", so the parser must split
        # on "," itself, trim, drop blanks/"N/A", dedupe, and
        # rejoin with ", " in both list and detail.
        src = self.read(
            "src/id/kombatch/src/main/kotlin/eu/kanade/tachiyomi/"
            "extension/id/kombatchtr/Kombatch.kt")
        for needle in ("genreChips(", 'split(",")',
                       'joinToString(", ")'):
            self.assertIn(needle, src)
        self.assertNotIn(
            'listOf(item.optText("genres")', src)
        self.assertNotIn(
            'series.optText("genres").orEmpty(),', src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "kombatch"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 6)


    def test_emaqi_dedicated_parser_20261229(self):
        # Regression 29 Dec 2026 06:11 WITA (user screenshot):
        # detail showed "no chapters found". emaqi.com is an
        # official Next.js store; generic engine found no chapter
        # links because volumes/chapters live only in the escaped
        # RSC payload ("volumes":[...],"chapters":[...]).
        # Live via impit_tls + phone proxy: /top/ranking popular,
        # /top/new latest (164 cards), /search?q=knight (40),
        # screenshot title 3 volumes, EXCEL SAGA 144 chapters
        # (1-3 free). Web reader needs login/Premium/app, so
        # locked entries are marked and reader errors honestly.
        src = self.read(
            "lib-multisrc/emaqi/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/emaqi/EmaqiSource.kt")
        for needle in ("HostLock.verify()", "/top/ranking",
                       "/top/new", "/search?q=",
                       "a[href^=/manga/]", "_next/image",
                       "volumes", "chapters", "chapterNumber",
                       "volumeNumber", "WebView"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "emaqi"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/en/emaqi/build.gradle.kts")
        self.assertIn("lib-multisrc:emaqi", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_doujinioj18_dedicated_parser_20261229(self):
        # Regression 29 Dec 2026 06:06 WITA (user screenshot):
        # Terbaru empty, generic engine probing WordPress URLs.
        # doujin.io is a Laravel + Vue SPA (empty shell); API read
        # from site JS chunks and verified live: popular GET
        # /api/mangas/popular (10), latest POST /api/mangas/newest
        # {limit:20,offset} (20), search POST /api/mangas/search
        # (3 for "trolls"), detail /api/mangas/<optimus_id>,
        # chapters /api/chapters?manga_id= (1 chapter, 69 pages).
        # Reader manifest is 401 for guests ("Join to Read" free
        # login), so it errors honestly asking WebView login and
        # parses readingOrder when logged in. POSTs need the
        # Laravel CSRF token (X-CSRF-TOKEN, 419 refresh once).
        src = self.read(
            "lib-multisrc/doujinioj18/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/doujinioj18/DoujinIoJ18Source.kt")
        for needle in ("HostLock.verify()", "/api/mangas/popular",
                       "/api/mangas/newest", "/api/mangas/search",
                       "/api/chapters?manga_id=", "/manifest",
                       "X-CSRF-TOKEN", "HTTP 419", "HTTP 401",
                       "optimus_id", "readingOrder", "WebView"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "doujinioj18"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/en/doujinioj18/build.gradle.kts")
        self.assertIn("lib-multisrc:doujinioj18", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_hwago_chapter_name_clean_20261229(self):
        # Regression 29 Dec 2026 06:43 WITA (user screenshot):
        # chapter names "Chapter 28 60 3 bulan lalu" (view count +
        # relative date stuck to name), "Chapter Pertama" with no
        # number. Anchor text is "Chapter <n> <views> <date>";
        # name rebuilt as "Chapter <n>" from URL number, dated
        # list anchor wins dedup over Pertama/Terbaru shortcuts.
        # Live 29 Dec 2026 via impit+phone proxy: latest/popular
        # 25 cards, search "endless" 10, Endless Yearning detail
        # chapters 43..22, reader ch37 19 pages, ch22 25 pages,
        # image HTTP 200.
        src = self.read(
            "src/id/hwago/src/main/kotlin/eu/kanade/tachiyomi/"
            "extension/id/hwagotr/Hwago.kt")
        for needle in ("Chapter ${formatNumber(number)}",
                       "RELATIVE_REGEX.containsMatchIn"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions() if m["slug"] == "hwago"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 6)

    def test_hentaihand_indonesian_empty_20261229(self):
        # Regression 29 Dec 2026 06:47 WITA (user screenshot):
        # HentaiHand Indonesian Latest "tidak ada hasil", user
        # asked whether Indonesian exists on the site at all.
        # Language ids match upstream Keiyoushi factory exactly
        # (id=38), site is hard-Cloudflare from VM + phone proxy
        # (impit/scrapling/alveria/cfbypass all Just a moment),
        # so on an empty first page the parser resolves the id
        # live via /api/languages (upstream LookupFilter uri)
        # and retries once if it moved; same id = honest
        # "bahasa Indonesia kosong di situsnya" message.
        src = self.read(
            "lib-multisrc/hentaihand/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/hentaihand/HentaiHandSource.kt")
        for needle in ("/api/languages", "resolveLanguageIds",
                       "LANGUAGE_SEARCH_TERMS", "allowLangRetry",
                       "bahasa Indonesia kosong",
                       '"id" to listOf(38)'):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "hentaihand"]
        self.assertEqual(len(metas), 33)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 3)

    def test_indokomik_dedicated_parser_20261229(self):
        # Regression 29 Dec 2026 06:42 WITA (user screenshot):
        # Terbaru empty list. indokomik.com changed listing
        # markup: homepage .row cards split cover (a.row__pic,
        # img alt="") and title (a.row__t) into separate anchors,
        # /populer a.card title sits in span.card__t with empty
        # img alt. The shared ArsipBab engine required cover+title
        # in one anchor, dropping every card (simulated on live
        # HTML: old 0, new 12 Terbaru / 30 Populer via impit_tls
        # phone proxy; VM egress times out). Dedicated parser:
        # .row + a.card + same-slug pairing fallback, latest
        # /?page=N 12/page, populer single page, detail
        # data-start chapters + numberOfPages, reader sequential
        # /img/img{id}_{page}.webp. Search /search?query= is
        # behind the site JS browser check (429) -- honest
        # WebView error, never automated.
        src = self.read(
            "lib-multisrc/indokomik/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/indokomik/IndokomikSource.kt")
        for needle in ("HostLock.verify()", "a.row__t", "a.row__pic",
                       "a.card", ".card__t", "/populer", "data-start",
                       "numberOfPages", "Checking your browser",
                       "LATEST_PAGE_SIZE"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "indokomik"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/id/indokomik/build.gradle.kts")
        self.assertIn("lib-multisrc:indokomik", gradle)
        self.assertNotIn("lib-multisrc:arsipbab", gradle)

    def test_galaxydegenscans_dedicated_parser_20261229(self):
        # Regression 29 Dec 2026 06:18 WITA (user screenshot):
        # detail showed only 2 chapters "Read First/Read Last",
        # 38 missing. Generic engine took the Madara first/last
        # buttons as chapters. Dedicated Madara parser: chapters
        # only from POST <manga>/ajax/chapters/ li.wp-manga-chapter
        # under the manga's own slug, reader ?style=list
        # img.wp-manga-chapter-img. Verified live 29 Dec 2026 via
        # impit_tls + phone proxy: rhxs 45 chapters, ch-41 reader
        # 38 pages, listing 10 cards/page.
        src = self.read(
            "lib-multisrc/galaxydegenscans/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/galaxydegenscans/"
            "GalaxyDegenScansSource.kt")
        for needle in ("HostLock.verify()", "ajax/chapters/",
                       "li.wp-manga-chapter", "style=list",
                       "img.wp-manga-chapter-img", ".page-item-detail",
                       "m_orderby=views", "m_orderby=latest",
                       "post_type=wp-manga", "gdscans.com"):
            self.assertIn(needle, src)
        self.assertNotIn("Read First", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "galaxydegenscans"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/en/galaxydegenscans/build.gradle.kts")
        self.assertIn("lib-multisrc:galaxydegenscans", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_erofus_dedicated_parser_20261229(self):
        # Regression 29 Dec 2026 (user screenshot): detail
        # "TabooLicious.xxx Comics" showed 0 chapters; generic
        # engine probed WordPress routes on a nested-album
        # gallery. Live via impit_tls + phone proxy: latest/
        # popular/search cards a.a-click, category 15 series,
        # issue reader 13 pages, /thumb/ -> /medium/ full image.
        src = self.read(
            "lib-multisrc/erofus/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/erofus/ErofusSource.kt")
        for needle in ("HostLock.verify()", "a.a-click",
                       ".thumbnail-title", "sort=recent",
                       "sort=viewed", "search=", "sort=az",
                       "/pic/", "/thumb/", "/medium/",
                       "collectSubAlbums", "collectPictures"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions() if m["slug"] == "erofus"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/en/erofus/build.gradle.kts")
        self.assertIn("lib-multisrc:erofus", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_ahrigallery_dedicated_parser_20261228_dup2(self):
        # Regression 28 Dec 2026 (user screenshot): Ahri Gallery
        # Terbaru "no titles parsed", last error HTTP 404
        # /series/?page=1. ahri-gallery.com is a gallery site
        # (route=comic/list, .gallery-group cards 100/page,
        # route=comic/article&comic_id=&c_id= detail with tag table,
        # route=comic/reader with Image_List/IMAGE_SERVER/
        # IMAGE_FOLDER JS), not Madara/MangaThemesia. Search =
        # search_key, popular = sort=fav, language per module via
        # lang_filter cookie. One gallery = one chapter.
        src = self.read(
            "lib-multisrc/ahrigallery/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/ahrigallery/AhriGallerySource.kt")
        for needle in ("HostLock.verify()", "route=comic/list",
                       ".gallery-group", "search_key", "sort=fav",
                       "lang_filter", "route=comic/reader",
                       "Image_List", "IMAGE_SERVER", "IMAGE_FOLDER",
                       "Gallery ("):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions() if m["slug"] == "ahrigallery"]
        self.assertEqual(len(metas), 16)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 2, meta["lang"])
            gradle = self.read(
                f"src/{meta['lang']}/ahrigallery/build.gradle.kts")
            self.assertIn("lib-multisrc:ahrigallery", gradle, meta["lang"])
            self.assertNotIn("lib-multisrc:genericen", gradle, meta["lang"])

    def test_akuma_dedicated_parser_20261228_dup2(self):
        # Regression 28 Dec 2026 (user screenshot): Akuma Terbaru
        # showed one coverless entry, then "Hasil tidak ditemukan".
        # All 27 language modules used the generic engine; Akuma is
        # a gallery site (ul.post-loop .title a -> /g/{id}, 60/page,
        # cursor pagination, ?q=language:{tag}; detail entry-cover
        # + info-list Pages; reader /g/{id}/{page}
        # #image-container img). Verified live via Alveria + phone
        # proxy (plain fetch gets DDoS-Guard 403).
        src = self.read(
            "lib-multisrc/akuma/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/akuma/AkumaSource.kt")
        for needle in ("HostLock.verify()", "ul.post-loop",
                       ".title a", "language:", "cursor",
                       "entry-cover", "info-list", "page-loop",
                       "getImageUrl", "Gallery (", "DDoS-Guard"):
            self.assertIn(needle, src)
        ak = [m for m in find_extensions() if m["slug"] == "akuma"]
        self.assertEqual(len(ak), 27)
        for meta in ak:
            self.assertGreaterEqual(meta["versionCode"], 2)
            gradle = self.read(
                f"src/{meta['lang']}/akuma/build.gradle.kts")
            self.assertIn("lib-multisrc:akuma", gradle)
            self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_cinblue_dedicated_parser_20261228_dup2(self):
        # Regression 28 Dec 2026 (user screenshot): Cin.blue Terbaru
        # "no titles parsed", last error HTTP 404 /series/?page=1.
        # cin.blue is a Next.js gallery site, not Madara/MangaThemesia.
        # Its own JSON API (found in the site JS chunk, verified live
        # via impit_tls + curl): same.yui.pw/api/v6/search/<q>/<page>/
        # <sort> (popular/date, language:english|japanese|chinese for
        # the module languages, "-" for all) and /book/<id> with
        # title/cover/tags/images.pages[].t (page image verified 200).
        # One gallery = one chapter.
        src = self.read(
            "lib-multisrc/cinblue/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/cinblue/CinBlueSource.kt")
        for needle in ("HostLock.verify()", "same.yui.pw/api/v6",
                       "/search/", "/book/", "language:", "Gallery ("):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions() if m["slug"] == "cinblue"]
        self.assertEqual(len(metas), 4)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 2, meta["lang"])
            gradle = self.read(
                f"src/{meta['lang']}/cinblue/build.gradle.kts")
            self.assertIn("lib-multisrc:cinblue", gradle, meta["lang"])
            self.assertNotIn("lib-multisrc:genericen", gradle, meta["lang"])

    def test_airibox_dedicated_parser_20261228_dup2(self):
        # Regression 28 Dec 2026 (user screenshot): Airibox Terbaru
        # "no titles parsed", last error HTTP 404 /series/?page=1.
        # airibox.top is a plain WordPress photo-album blog
        # (twentytwentyfive), not a manga theme: cards are
        # li.wp-block-post in the main ul.wp-block-post-template
        # (.wp-block-post-title a + first .entry-content img as
        # cover, 10/page, /page/N/, 21 pages live; the latest-posts
        # widget reuses the card markup and must be excluded or an
        # empty search returns fake results), search = /?s=<q>
        # (+/page/N/?s=<q>), one post = one chapter, reader =
        # .entry-content img (305-740 photos/post live). No
        # popularity data exists, so Popular = newest.
        src = self.read(
            "lib-multisrc/airibox/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/airibox/AiriboxSource.kt")
        for needle in ("HostLock.verify()", "li.wp-block-post",
                       "ul.wp-block-post-template",
                       "wp-container-core-post-template",
                       ".wp-block-post-title", ".entry-content img",
                       "/page/", "?s=", "Album"):
            self.assertIn(needle, src)
        self.assertNotIn("/series/", src)
        metas = [m for m in find_extensions() if m["slug"] == "airibox"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/airibox/build.gradle.kts")
        self.assertIn("lib-multisrc:airibox", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_metarthunter_dedicated_parser_20261228_dup2(self):
        # Regression 28 Dec 2026 (user screenshot): Metart Hunter
        # Terbaru "no titles parsed", last error HTTP 404
        # /series/?page=1. metarthunter.com is a WordPress
        # photo-album site (masonry theme, same family as
        # Femjoy Hunter/Elite Babes), not a manga theme: cards
        # ul.list-gallery li figure a[href=/<slug>/][title].
        # Live via impit_tls + phone proxy: latest
        # /sort/newest/[/mpage/N/] (20 cards), popular
        # /sort/popular/, search /search/post/<q>/[/mpage/N/]
        # (100 cards sampled), detail h1 + /model/ + /tag/,
        # reader a[data-fancybox=images] largest in
        # data-srcset (18 photos sampled, image HTTP 206);
        # one album = one chapter.
        src = self.read(
            "lib-multisrc/metarthunter/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/metarthunter/MetartHunterSource.kt")
        for needle in ("HostLock.verify()",
                       "ul.list-gallery:not(.static)",
                       "/sort/newest/", "/sort/popular/",
                       "/search/post/", "mpage/",
                       "a[data-fancybox=images]", "data-srcset",
                       "/model/", "/tag/"):
            self.assertIn(needle, src)
        self.assertNotIn('addQueryParameter("m_orderby"', src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "metarthunter"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/all/metarthunter/build.gradle.kts")
        self.assertIn("lib-multisrc:metarthunter", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_8musesunoriginal_dedicated_parser_20261229_dup2(self):
        # Regression 29 Dec 2026 (user screenshot): 8Muses
        # (unoriginal) Terbaru generic titles (Adopted/Artwork
        # repeated), detail 0 chapters. Generic engine guessed
        # WordPress routes on this Next.js gallery site. Titles
        # are the site's real album titles; duplicate titles get
        # slug number appended. Live via impit_tls: /comics 36
        # article.comic-card, /comics/page/N (112), search
        # /?s=<q> single page, detail /comics/<slug> issue links
        # /comics/<slug>/issue-N/read, reader
        # .reader-scroll-stack img.
        src = self.read(
            "lib-multisrc/s8musesunoriginal/src/main/kotlin/eu/"
            "kanade/tachiyomi/multisrc/s8musesunoriginal/"
            "EightMusesUnoriginalSource.kt")
        for needle in ("HostLock.verify()", "article.comic-card",
                       "/comics/page/", "/?s=", "issue-",
                       ".reader-scroll-stack img", "displayTitle",
                       "unwrapNextImage"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "8musesunoriginal"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/en/8musesunoriginal/build.gradle.kts")
        self.assertIn("lib-multisrc:s8musesunoriginal", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)



    def test_comicasura_dedicated_parser_20261229(self):
        # Regression 29 Dec 2026 (user screenshot): Terbaru empty,
        # last error HTTP 404 /series/?page=1. comicasura.net has
        # no WordPress routes; live via impit_tls: latest
        # /advanced-search?sort=latest, popular sort=bookmark,
        # search name=, grid cards 15/page, detail 413 chapters
        # on Nano Machine, reader 101 pages on chapter 1.
        src = self.read(
            "lib-multisrc/comicasura/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/comicasura/ComicAsuraSource.kt")
        for needle in ("HostLock.verify()", "sort=latest",
                       "sort=bookmark", "name=$q",
                       "div.grid > a[href*=/manga/]",
                       "h1.comic-title-content", "/chapter-",
                       "2xstorage.com", "/thumb/"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions() if m["slug"] == "comicasura"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/en/comicasura/build.gradle.kts")
        self.assertIn("lib-multisrc:comicasura", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_asurascans_dedicated_parser_20261229(self):
        src = self.read(
            "lib-multisrc/asurascans/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/asurascans/AsuraScansSource.kt")
        for needle in ("HostLock.verify()", "/browse/comics",
                       "sort=popular", "search=", "/chapter/",
                       "asura-images/chapters"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "asurascans"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/en/asurascans/build.gradle.kts")
        self.assertIn("lib-multisrc:asurascans", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_ezmanga_dedicated_parser_20261229(self):
        # Regression 29 Dec 2026 06:14 WITA (user screenshot):
        # chapter names glued with dates ("Chapter 37 Aug 16 2"),
        # 29 chapters missing, numberless "Read First", all dates
        # today. Generic engine scraped the Angular series page.
        # Dedicated parser on the site API (upstream Keiyoushi
        # EZmanga/EZManhwa, Apache-2.0): vapi.ezmanga.org/api/v1
        # /series?sort=latest|popular, /series/search?q=,
        # /series/<slug>, /series/<slug>/chapters (all pages,
        # number + becameFreeAt/createdAt), reader images[].
        # Verified live via impit_tls + phone proxy: screenshot
        # title 60 chapters, ch.37 clean name dated 2026-08-16,
        # locked 49-60 marked, reader ch.37 10 pages HTTP 200.
        src = self.read(
            "lib-multisrc/ezmanga/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/ezmanga/EzmangaSource.kt")
        for needle in ("HostLock.verify()",
                       "vapi.ezmanga.org/api/v1",
                       "sort=popular", "sort=latest",
                       "/series/search", "/chapters?page=",
                       "becameFreeAt", "requiresPurchase",
                       "chapter_number"):
            self.assertIn(needle, src)
        self.assertNotIn('name = "Read First"', src)
        metas = [m for m in find_extensions() if m["slug"] == "ezmanga"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/en/ezmanga/build.gradle.kts")
        self.assertIn("lib-multisrc:ezmanga", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_freeadultcomix_dedicated_parser_20261229(self):
        # Regression 29 Dec 2026 06:16 WITA (user screenshot):
        # Terbaru empty, generic engine probed /series/?page=1
        # -> 404. freeadultcomix.com is WordPress tema-fotos
        # gallery theme, each post one gallery: cards
        # ul.videos li .video-conteudo (a.titulo,
        # img.thumb.wp-post-image), Latest / + /page/N/ (es:
        # /category/spanish/), no popular sort on site so
        # Popular = same archive, search /?s= + /page/N/?s=,
        # detail h1 + og:image + .post-tags a, one Gallery
        # chapter, reader figure.dgwt-jg-item > a (verified
        # live via impit_tls + phone proxy: latest/es/search
        # 24 cards, detail Art Class 3, reader 117 pages).
        src = self.read(
            "lib-multisrc/freeadultcomix/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/freeadultcomix/"
            "FreeAdultComixSource.kt")
        for needle in ("HostLock.verify()", "ul.videos li .video-conteudo",
                       "a.titulo", "img.thumb.wp-post-image",
                       "/category/spanish/", "/?s=",
                       "figure.dgwt-jg-item > a[href]",
                       ".post-tags a", "og:image", "Just a moment"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "freeadultcomix"]
        self.assertEqual(len(metas), 2)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 2)
            gradle = self.read(
                f"src/{meta['lang']}/freeadultcomix/build.gradle.kts")
            self.assertIn("lib-multisrc:freeadultcomix", gradle)
            self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_comix_dedicated_parser_20261229(self):
        # Regression 29 Dec 2026 06:00 WITA (user screenshot):
        # Comix Terbaru empty, generic engine probed Madara/
        # MangaThemesia URLs on comix.li (JS app) and died on
        # /series/?page=1 (404). Dedicated parser: home/title
        # initial-data JSON (trending 50 Popular, hot latest 31,
        # full detail), search/chapters/reader from the rendered
        # page in a hidden WebView. Verified live 29 Dec 2026:
        # home + title 200, cover 200.
        src = self.read(
            "lib-multisrc/comix/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/comix/ComixSource.kt")
        for needle in ("HostLock.verify()", "initial-data",
                       "trending", "chapter_updated_at",
                       "renderAndExtract", "-chapter-"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions() if m["slug"] == "comix"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 2)
        gradle = self.read("src/en/comix/build.gradle.kts")
        self.assertIn("lib-multisrc:comix", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)

    def test_xcomic_dedicated_parser_20261229(self):
        # Regression 29 Dec 2026 (user screenshot): Popular stuck
        # at 5 titles + "Hasil tidak ditemukan", detail Tutor's
        # Efforts 9 of 124 chapters, all dates "Hari Ini".
        # Generic engine guessed WordPress routes on this Qwik
        # SSR aggregator. xcomic.me: /search?sortby=field_follow
        # (Popular) / field_update (Latest) / word=<q>, page=N,
        # 48 cards; detail /title/<id> "Sources N" grid, chapters
        # on /source/<id> rows with time[data-time]; reader
        # /chapter/<id> "imageUrls" in Qwik state. Verified live
        # via phone proxy: 48 cards/page, Tutor's Efforts merged
        # 124 chapters across 9 sources, reader 122 pages.
        src = self.read(
            "lib-multisrc/xcomic/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/xcomic/XComicSource.kt")
        for needle in ("HostLock.verify()", "field_follow",
                       "field_update", "imageUrls", "data-time",
                       "/source/", "distinctBy { it.url }"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "xcomic"]
        self.assertGreaterEqual(len(metas), 1)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 2)
        gradle = self.read("src/en/xcomic/build.gradle.kts")
        self.assertIn("lib-multisrc:xcomic", gradle)
        self.assertNotIn("lib-multisrc:genericen", gradle)


    def test_inkwell_genre_filter_dedupe_20261229(self):
        # Regression 29 Dec 2026 09:00 WITA (user screenshot):
        # filter sheet had no genre, and the same series was
        # listed twice ("A Regressor's Tale of Cultivation"
        # /title/4709 vs "The Regressor's Tale..." /title/13324,
        # same cover, same latest Ch. 44). The site browse
        # select lists 43 genres and takes repeated genre=
        # params (AND), verified live via impit_tls: genre=
        # Action and genre=Action&genre=Romance both return
        # filtered 24-card pages, genre=Martial+Arts works.
        # Cards dedupe on article-stripped normalized title
        # plus latest-chapter label.
        src = self.read(
            "lib-multisrc/inkwell/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/inkwell/InkwellSource.kt")
        for needle in ("GenreGroup", "Filter.CheckBox",
                       "&genre=", "normalizeTitle",
                       '"Martial Arts"', '"Wuxia"'):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "inkwell"]
        self.assertEqual(len(metas), 2)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 3)

    def test_siikomik_catalog_api_all_chapters_20261229(self):
        # Regression 29 Dec 2026 (user screenshot): Terbaru stuck
        # after 24 titles, chapters missing. Old parser read the
        # SSR /komik/ page only (hasNext=false, Popular=Latest)
        # and the rendered chapter <a> list, which omits locked
        # chapters. Site API /api/v1/comic?limit=24&sort=latest|
        # popular&cursor=offset:<n> pages properly; detail RSC
        # initialChapters carries every chapter incl. locked.
        # Verified live: latest/popular p1-p3 24 each, 72 unique,
        # search "love" 10 total, Tears on a Withered Flower 133
        # chapters (was 132), Villain Properly 48 (was 47),
        # locked reader detected instead of cover-as-page.
        src = self.read(
            "src/id/siikomik/src/main/kotlin/eu/kanade/tachiyomi/"
            "extension/id/siikomiktr/Siikomik.kt")
        for needle in ("HostLock.verify()", "/api/v1/comic",
                       "cursor", "offset:", "initialChapters",
                       "nextCursor", "isLockedChapter"):
            self.assertIn(needle, src)
        self.assertIn("offset:${(page - 1) * PAGE_SIZE}", src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "siikomik"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 6)

    def test_sektedoujin_popular_not_latest_20261229(self):
        # Regression 29 Dec 2026 09:13 WITA (user screenshot): Popular,
        # Latest and Jelajahi showed identical lists because
        # getPopularManga called the same /api/latest browse. The site
        # has no paginated popular endpoint (sort params ignored,
        # verified live); its popular order is /api/bootstrap
        # popularToday (views desc: wireless-onahole 58k first), then
        # catalogue chunks re-sorted by views for paging.
        src = self.read(
            "src/id/sektedoujin/src/main/kotlin/eu/kanade/tachiyomi/"
            "extension/id/sektedoujintr/SekteDoujin.kt")
        for needle in ("popularToday", "ensurePopularPool",
                       'sortedByDescending { it.optInt("views", 0) }'):
            self.assertIn(needle, src)
        self.assertNotIn(
            "getPopularManga(page: Int): MangasPage = browse(page)", src)
        metas = [m for m in find_extensions() if m["slug"] == "sektedoujin"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 7)


    def test_audit3_parser_high_fixes_20261229(self):
        # Audit putaran 3 parser HIGH-1..5 (29 Dec 2026), live
        # verified same day: fropi popular/latest/search 24,
        # detail, chapters 50+cursor, reader 21 pages;
        # 6 providers (MangaDex 189 en chapters, ch.141 from
        # several scanlators is real), reader direct/Atsu 15
        # pages (proxy open 502 from VM egress); comix home
        # trending 50 + latest 31 and detail via Scrapling +
        # phone proxy (Cloudflare 403 from VM), chapter URL
        # /title/<hid>-<slug>/<id>-chapter-<n> from
        # first/latestChapterUrl, search/chapters/reader stay
        # WebView-rendered; bbato popular 30 rank, latest/
        # search 20 cards, detail 20 own-slug chapters, reader
        # 97 pages; crotpedia latest/popular 16 cards, search
        # bride-maid, detail 7 chapters, open reader pages,
        # login page carries banner images and an open reader
        # contains a .login-register widget.
        cases = {
            "fropi": (
                "lib-multisrc/fropi/src/main/kotlin/eu/kanade/"
                "tachiyomi/multisrc/fropi/FropiSource.kt",
                ("listingCache", "LISTING_TTL_MS",
                 "MangasPage(emptyList(), false)"),
                1, 3,
            ),
            "comix": (
                "lib-multisrc/comix/src/main/kotlin/eu/kanade/"
                "tachiyomi/multisrc/comix/ComixSource.kt",
                ("ownPrefix", "startsWith(own)"),
                1, 3,
            ),
            "bbato": (
                "lib-multisrc/bbato/src/main/kotlin/eu/kanade/"
                "tachiyomi/multisrc/bbato/BbatoSource.kt",
                ("ownSlug", '"/read/$ownSlug/"'),
                1, 3,
            ),
            "crotpedia": (
                "lib-multisrc/crotpedia/src/main/kotlin/eu/kanade/"
                "tachiyomi/multisrc/crotpedia/CrotPediaSource.kt",
                ("finalPath.endsWith", "readerImages",
                 "form#loginform"),
                1, 7,
            ),
        }
        for slug, (rel, needles, count, min_code) in cases.items():
            src = self.read(rel)
            for needle in needles:
                self.assertIn(needle, src, f"{slug}: {needle}")
            metas = [m for m in find_extensions()
                     if m["slug"] == slug]
            self.assertEqual(len(metas), count, slug)
            for meta in metas:
                self.assertGreaterEqual(
                    meta["versionCode"], min_code, slug)


    def test_pixhentai_popular_not_latest_20261229(self):
        # Regression 29 Dec 2026 09:17 WITA (user screenshot):
        # Terbaru/Jelajahi identical because getPopularManga and
        # getLatestUpdates both fetched the homepage list. Site has
        # no views counter; WP orderby=comment_count is its real
        # most-commented order (verified live: popular p1/p2 differ
        # from latest, 8 cards/page, next link present). Search
        # articles lack blog-entry, cards match article.entry.
        src = self.read(
            "src/id/pixhentai/src/main/kotlin/eu/kanade/tachiyomi/"
            "extension/id/pixhentaitr/PixHentai.kt")
        for needle in ("orderby=comment_count&order=desc",
                       "fetchList(popularUrl(page))",
                       'doc.select("article.entry")'):
            self.assertIn(needle, src)
        self.assertNotIn(
            "getPopularManga(page: Int): MangasPage = "
            "fetchList(listUrl(page))", src)
        metas = [m for m in find_extensions() if m["slug"] == "pixhentai"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 6)

    def test_p7_indonesia_pagination_20261229(self):
        # Regression P7-101/102/103/106 (audit putaran 7, 29 Dec 2026):
        # /api/search (genre = display name), KomikAv cumulative
        # ?page=N SSR (18/page), Webtoons full-list pages client-sliced
        # reachable catalog (/all, /list/* 404) client-paged.
        av = self.read(
            "src/id/komikav/src/main/kotlin/eu/kanade/tachiyomi/"
            "extension/id/komikavtr/KomikAv.kt")
        self.assertIn("?page={page}", av)
        self.assertIn("drop((page - 1) * PAGE_SIZE)", av)
        self.assertIn("const val PAGE_SIZE = 18", av)
        wt = self.read(
            "src/id/webtoons/src/main/kotlin/eu/kanade/tachiyomi/"
            "extension/id/webtoonstr/Webtoons.kt")
        self.assertIn("drop((page - 1) * PAGE_SIZE)", wt)
        # Webtoons checklist OR 31 Dec 2026: cabang canvas
        # eksplisit serverPaged, original gabung+slice lokal.
        self.assertIn("serverPaged = true", wt)
        miko = self.read(
            "src/id/mikoroku/src/main/kotlin/eu/kanade/tachiyomi/"
            "extension/id/mikorokutr/MikoRoku.kt")
        self.assertIn("distinctBy { it.url }", miko)
        self.assertNotIn("distinctBy { it.chapter_number }", miko)
        self.assertNotIn("startIndex <= 501", miko)
        self.assertIn("titleMatches(entryTitle, title)", miko)
        self.assertIn("PART_REGEX", miko)


    def test_asmori_chapter_name_date_20261229(self):
        # Regression 29 Dec 2026 10:09 WITA (user screenshot): nama bab
        # kegabung tanggal "Chapter 12421/12/2026" karena
        # .series-chapter-name = <strong>Chapter 124</strong><small>21/12/2026</small>
        # tanpa spasi. Live: detail 125 bab, nama strong bersih,
        # tanggal asli data-date, Populer/Terbaru beda 24/page,
        # cari ketemu, reader 14 halaman.
        src = self.read(
            "src/id/asmori/src/main/kotlin/eu/kanade/tachiyomi/"
            "extension/id/asmoritr/Asmori.kt")
        for needle in (".series-chapter-name strong", "data-date",
                       "date_upload"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions() if m["slug"] == "asmori"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 6)

    def test_westmanga_paginator_per_page_20261229(self):
        root = os.path.join(os.path.dirname(__file__), "..")
        west = open(os.path.join(root, "src/id/westmanga/src/main/kotlin/"
            "eu/kanade/tachiyomi/extension/id/westmangatr/WestManga.kt")).read()
        self.assertIn('optJSONObject("paginator")', west)
        self.assertIn("PER_PAGE = 25", west)

    def test_mikoroku_stub_filter_paging_20261229(self):
        # Regression 29 Dec 2026 11:20 WITA: Terbaru looked stuck;
        # catalog has 19/113 metadata-less stubs (no title) that were
        # sliced into pages then dropped, page 2 showed only 11.
        # Live after filter: 85 titles, Latest/Popular 30/30/25,
        # search kanojo 2, detail feed chapters, reader 39 images.
        src = self.read(
            "src/id/mikoroku/src/main/kotlin/eu/kanade/tachiyomi/"
            "extension/id/mikorokutr/MikoRoku.kt")
        for needle in ("metadata-less stubs", "PART_REGEX",
                       "distinctBy { it.url }"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions() if m["slug"] == "mikoroku"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 7)

    def test_xcomic_genre_filter_20261229(self):
        # Regression 29 Dec 2026 (user screenshot): no genre
        # filter. Site URL builder uses genres_in/genres_ex
        # comma slugs (128 genres from _categorys state),
        # query + genre combine. Verified live via phone
        # proxy: romance 48/page p2 different, action+word
        # solo 47, exclude romance changes results.
        src = self.read(
            "lib-multisrc/xcomic/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/xcomic/XComicSource.kt")
        for needle in ("genres_in", "genres_ex", "getFilterList",
                       "Filter.TriState", '"Action" to "action"',
                       '"Romance" to "romance"'):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "xcomic"]
        self.assertGreaterEqual(len(metas), 1)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 3)



    def test_mangaball_genre_filter_20261229(self):
        # Regression 29 Dec 2026 (user screenshot): Manga Ball
        # filter sheet had no genre. Site genre group = 36 tags
        # (ids from mangaball.net/genres); search-advanced takes
        # tags=<id> comma-AND and exclude_tags=<id>. Verified
        # live via impit+phone proxy: Action 16500/160633 en,
        # Action+Romance 3439, exclude Action 144133,
        # keyword "one piece"+Action 14, genre p1/p2 24 differ.
        src = self.read(
            "lib-multisrc/mangaball/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/mangaball/MangaBallSource.kt")
        for needle in ("getFilterList", "Filter.TriState",
                       "&tags=", "&exclude_tags=",
                       '"Action" to "685146c5f3ed681c80f257e3"',
                       '"Romance" to "685148cf15e8b86aae68e4db"'):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "mangaball"]
        self.assertEqual(len(metas), 42)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 4)


    def test_3hentai_genre_checkbox_20261229(self):
        # Regression 29 Dec 2026 (user screenshot): 3Hentai genre
        # filter was a bare text box. Now TriState checkbox group,
        # top 100 tags from 3hentai.net/tags-popular; site syntax
        # tag:"full color" / -tag:"full color" verified live via
        # impit (25 cards, also with language + second tag).
        src = self.read(
            "lib-multisrc/s3hentai/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/s3hentai/S3HentaiSource.kt")
        for needle in ("GenreFilter", "Filter.TriState",
                       'tag:\\"', "-tag:", '"full color"'):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions()
                 if m["slug"] == "3hentai" and m["lang"] in ("all", "en", "id")]
        self.assertEqual(len(metas), 3)
        for meta in metas:
            self.assertGreaterEqual(meta["versionCode"], 4)


    def test_genre_checkbox_batch_20261229(self):
        # Regression 29 Dec 2026 (user screenshots/reports):
        # Akuma/Hitomi genre was a bare text box; CrotPedia,
        # Indokomik, Kanzenin, Kombatch, Komik Dewasak, Komik
        # Station, KomikDoujin, KomikIndo, KomikIndo.id genre
        # lists did not match detail tags. HentaiHand Indonesia
        # deleted (all/en kept).
        checks = [
            ("lib-multisrc/akuma/src/main/kotlin/eu/kanade/"
             "tachiyomi/multisrc/akuma/AkumaSource.kt",
             ("CategoryFilter", "GenreFilter", "Filter.TriState",
              'female:\\"', "-female:")),
            ("lib-multisrc/hitomi/src/main/kotlin/eu/kanade/"
             "tachiyomi/multisrc/hitomi/HitomiSource.kt",
             ("GenreFilter", "Filter.TriState", "excludeTags")),
            ("lib-multisrc/crotpedia/src/main/kotlin/eu/kanade/"
             "tachiyomi/multisrc/crotpedia/CrotPediaSource.kt",
             ("genreList", '"Milf" to "milf"')),
            ("lib-multisrc/arsipbab/src/main/kotlin/eu/kanade/"
             "tachiyomi/multisrc/arsipbab/ArsipBabSource.kt",
             ('"Milf" to "milf"', "/page/$page")),
        ]
        for path, needles in checks:
            src = self.read(path)
            for needle in needles:
                self.assertIn(needle, src, path)
        metas = {(m["lang"], m["slug"]): m for m in find_extensions()}
        self.assertNotIn(("id", "hentaihand"), metas)
        self.assertIn(("all", "hentaihand"), metas)
        self.assertIn(("en", "hentaihand"), metas)
        for key in (("all","akuma"),("en","akuma"),("id","akuma"),
                    ("id","crotpedia"),("id","hitomi"),
                    ("id","indokomik"),("id","kanzenin"),
                    ("id","kombatch"),("id","komikdewasak"),
                    ("id","komikstation"),("id","komikdoujin"),
                    ("id","komikindo"),("id","komikindoid")):
            self.assertIn(key, metas)


    def test_filter_lengkap_chapter_urut_20261229(self):
        # Filter lengkap Indonesia + chapter urut benar
        # (29 Dec 2026): Shinigami sort/status/tipe, ZManga
        # sort/status/tipe, Indokomik genre situs asli,
        # chapter descending tidak kebalik/acak.
        checks = [
            ("src/id/shinigami/src/main/kotlin/eu/kanade/"
             "tachiyomi/extension/id/shinigamitr/Shinigami.kt",
             ("SortFilter", "StatusFilter", "TypeFilter",
              '"format"', "sortedByDescending")),
            ("lib-multisrc/zmanga/src/main/kotlin/eu/kanade/"
             "tachiyomi/multisrc/zmanga/ZMangaSource.kt",
             ("SortFilter", "StatusFilter", "TypeFilter",
              "sortedByDescending")),
            ("lib-multisrc/indokomik/src/main/kotlin/eu/kanade/"
             "tachiyomi/multisrc/indokomik/IndokomikSource.kt",
             ("SortFilter", "StatusFilter", "TypeFilter",
              '"Milf" to "milf"', "/page/$page",
              "sortedByDescending")),
            ("lib-multisrc/mangathemesia/src/main/kotlin/eu/"
             "kanade/tachiyomi/multisrc/mangathemesia/"
             "MangaThemesiaSource.kt",
             ("sortedByDescending",)),
        ]
        for path, needles in checks:
            src = self.read(path)
            for needle in needles:
                self.assertIn(needle, src, path)

    def test_id_az_filter_batch_20261229(self):
        # Regression 29 Dec 2026 (user: semua extension Indonesia
        # A-Z filter+genre lengkap sesuai web, chapter urut):
        # genre-only filters gained sort/status/type where the site
        # proves them; genre lists replaced with site lists.
        root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
        def read(rel):
            return open(os.path.join(root, rel)).read()
        checks = [
            ("src/id/komikucom/src/main/kotlin/eu/kanade/tachiyomi/"
             "extension/id/komikucomtr/KomikuCom.kt",
             ("SortFilter", "StatusFilter", "TypeFilter")),
            ("src/id/lumoskomik/src/main/kotlin/eu/kanade/tachiyomi/"
             "extension/id/lumoskomiktr/LumosKomik.kt",
             ("SortFilter", "data-bf-genre-name")),
            ("src/id/hatsu/src/main/kotlin/eu/kanade/tachiyomi/"
             "extension/id/hatsutr/Hatsu.kt",
             ("SortFilter", "/api/user/genres")),
            ("lib-multisrc/mangaball/src/main/kotlin/eu/kanade/"
             "tachiyomi/multisrc/mangaball/MangaBallSource.kt",
             ("SortFilter", "StatusFilter",
              "sortedByDescending { it.chapter_number }")),
            ("lib-multisrc/saymanhwa/src/main/kotlin/eu/kanade/"
             "tachiyomi/multisrc/saymanhwa/SayManhwaSource.kt",
             ("SortFilter", "ChaptersFilter")),
            ("lib-multisrc/zeistmanga/src/main/kotlin/eu/kanade/"
             "tachiyomi/multisrc/zeistmanga/ZeistMangaSource.kt",
             ("StatusFilter", "TypeFilter",
              "sortedByDescending { it.chapter_number }")),
        ]
        for path, needles in checks:
            src = read(path)
            for needle in needles:
                self.assertIn(needle, src, path)


if __name__ == "__main__":
    unittest.main()

    def test_narasininja_hasnext_search_20261229(self):
        # Regression 29 Dec 2026 09:22 WITA (user screenshot): Terbaru
        # mentok. Empty JS-filled #pagination-container.hpage defeats
        # the shared hasNext fallback; live p1/p2/p3 21 cards differ,
        # Populer differs, /search/<q>?page=N 20/page.
        src = self.read(
            "src/id/narasininja/src/main/kotlin/eu/kanade/tachiyomi/"
            "extension/id/narasininjatr/NarasiNinja.kt")
        for needle in ("getLatestUpdates", "withHasNext", "/search/"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions() if m["slug"] == "narasininja"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 6)

    def test_saymanhwa_dedicated_parser_20261229(self):
        # Regression 29 Dec 2026 09:13 WITA (user screenshot):
        # Terbaru/Jelajahi identical (generic homepage sections).
        # Dedicated routes /<lang>/latest vs /<lang>/popular
        # (24 cards each, different order, paging), search
        # /<lang>/series?q=, genre ?genre=, all chapters on
        # detail a.series-v72-chapter-row (85 verified), reader
        # manhwabuddy page images (14 verified).
        src = self.read(
            "lib-multisrc/saymanhwa/src/main/kotlin/eu/kanade/"
            "tachiyomi/multisrc/saymanhwa/SayManhwaSource.kt")
        for needle in ("/popular?page=", "/latest?page=",
                       "article.series-card",
                       "a.series-v72-chapter-row",
                       "chapter-mini-lock", "?genre="):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions() if m["slug"] == "saymanhwa"]
        self.assertEqual(len(metas), 13)
        for m in metas:
            self.assertGreaterEqual(m["versionCode"], 2)

    def test_lumoskomik_sort_chapter_name_date_20261229(self):
        # Regression 29 Dec 2026 09:57 WITA (user screenshot): Terbaru
        # sama Jelajahi (Popular=Latest plain browse), nama bab
        # kegabung "Chapter 9 56 6 bulan lalu", tanggal Hari Ini.
        # Live: sort=popular/latest 25/page differ, p2 differs,
        # detail Absolute Regression 134 chapters, heading span clean,
        # relative date parsed.
        src = self.read(
            "src/id/lumoskomik/src/main/kotlin/eu/kanade/tachiyomi/"
            "extension/id/lumoskomiktr/LumosKomik.kt")
        for needle in ('"popular"', '"latest"', "text-heading",
                       "parseRelativeDate", "date_upload"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions() if m["slug"] == "lumoskomik"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 6)

    def test_kombatch_popular_not_latest_20261229(self):
        # Regression 29 Dec 2026 10:05 WITA (user screenshot):
        # Terbaru sama Jelajahi karena Popular dan Latest sama-sama
        # browse() /api/latest. Situs tidak punya endpoint populer
        # (sort/order diabaikan, /api/popular 404); urutan populer
        # situs dari /api/bootstrap popularToday, lanjut katalog
        # diurut views desc, paging 30. Live: pool 291/10 halaman,
        # p1 mulai Kelas Rahasia, p2 beda tanpa overlap, cari
        # counselor 2 hasil, detail 2 bab, reader 32 halaman.
        src = self.read(
            "src/id/kombatch/src/main/kotlin/eu/kanade/tachiyomi/"
            "extension/id/kombatchtr/Kombatch.kt")
        self.assertIn("getPopularManga(page: Int): MangasPage = popular(page)", src)
        self.assertIn("getLatestUpdates(page: Int): MangasPage = browse(page)", src)
        for needle in ("popularToday", "sortedByDescending", "POPULAR_CACHE_MS"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions() if m["slug"] == "kombatch"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 7)

    def test_komikav_chapter_name_date_20261229(self):
        # Regression 29 Dec 2026 10:05 WITA (user screenshot): nama bab
        # kegabung "Chapter 28 3 bln lalu", tanggal Hari Ini, Terbaru
        # mentok, cover kosong sebagian. Live: ?page=N kumulatif
        # 18/halaman, detail Nano Machine 346 bab tanggal mgg/bln/thn,
        # reader 33 halaman 200.
        src = self.read(
            "src/id/komikav/src/main/kotlin/eu/kanade/tachiyomi/"
            "extension/id/komikavtr/KomikAv.kt")
        for needle in ("?page={page}", "PAGE_SIZE = 18", "bln", "mgg",
                       "thn", "RELATIVE_SUFFIX_REGEX", "repairDeadCovers"):
            self.assertIn(needle, src)
        metas = [m for m in find_extensions() if m["slug"] == "komikav"]
        self.assertEqual(len(metas), 1)
        self.assertGreaterEqual(metas[0]["versionCode"], 8)


