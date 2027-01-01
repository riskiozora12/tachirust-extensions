#!/usr/bin/env python3
"""Generate the published catalog (branch `repo`) from built APKs.

Outputs modern index.json plus legacy index.min.json + repo.json so both
new and old clients can add this store.

Owner order 29 Dec 2026: jangan hapus kode -- other-language modules
stay in the repo (still validated), but are DISABLED from the catalog.
Only all/en/id are published, in the same single catalog (not split).
"""
import argparse, html, json, os, re, shutil, sys, zipfile
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from tools.common import ROOT, apk_name, find_extensions, source_id

BASE = "https://raw.githubusercontent.com/riskiozora12/tachirust-extensions/repo"

# Catalog languages (29 Dec 2026). Code for other languages is kept
# in src/ and still validated; it is simply not published.
CATALOG_LANGS = {"all", "en", "id"}

# Disabled modules (30 Dec 2026 owner order): code kept in repo,
# removed from published catalog. Installed copies need manual
# uninstall on the phone.
DISABLED_MODULES = {("en", "toonhub"), ("en", "tinyview"), ("en", "theinterpretationofshadows"), ("en", "theorderofthestickoots"), ("en", "thepropertyofhate"), ("en", "thewanderinginn"), ("en", "thunderscans"), ("en", "tidalscans"), ("en", "thefarside"), ("en", "thegirlfromrandomchattingmangaonline"), ("en", "thedrawplay"), ("en", "theduckwebcomics"), ("en", "teamshadowi"), ("en", "templescan"), ("en", "theblank"), ("en", "tappytoon"), ("en", "tcbscans"), ("en", "tailspace"), ("en", "supermega"), ("en", "swordmangas"), ("en", "swordscomic"), ("en", "schlockmercenary"), ("en", "seinagi"), ("en", "seraphicdeviltry"), ("en", "setsuscans"), ("en", "sandraandwoo"), ("en", "saturdaymorningbreakfastcomics"), ("en", "s2manga"), ("en", "sabrinaonline"), ("en", "ruridragonmangaonline"), ("en", "rosesquadscans"), ("en", "reallifecomics"), ("en", "renascans"), ("en", "manhwazone"), ("en", "mayotune"), ("en", "mangaomega"), ("en", "mangatrend"), ("en", "mangacloud"), ("en", "mangade"), ("en", "mangamtl"), ("en", "lhtranslation"), ("en", "lilymanga"), ("en", "komix"), ("en", "kotokotek"), ("en", "kingcomix"), ("en", "kissmangain"), ("en", "kodansha"), ("en", "kmanga"), ("en", "kaizenscan"), ("en", "hivescans"), ("en", "honeytoon"), ("en", "infinitescan"), ("en", "inkora"), ("en", "inkr"), ("en", "hentaixyuri"), ("en", "harimangacouk"), ("en", "harimangauscom"), ("en", "hdporncomics"), ("en", "dreammanga"), ("en", "elftoon"), ("en", "toptoon"), ("en", "uncensoredmanga"), ("en", "violetscans"), ("en", "yakshacomics"), ("en", "yurivan"),
                    ("en", "zazamanga"), ("en", "zipcomic"),
                    ("en", "paradisescans"), ("en", "xyzcomics"),
                    ("id", "klikmanga"), ("en", "girlstop"), ("en", "hachirumi"), ("en", "hunlightcomics"), ("en", "hypercomic"), ("en", "iromanga"), ("en", "kappabeast"), ("en", "kuramanga"), ("en", "lezhincomics"), ("en", "lolobun"), ("en", "meitoon"), ("en", "randowiz"), ("en", "reinbachart"), ("en", "snafucomics"), ("en", "solarandsundry"), ("en", "sunshinebutterflyscans")}  # 1 Jan 2027 owner order: disabled, code kept

def _verify_apk(path):
    """Fail closed on a corrupt/reused APK (audit A6-03): a real APK is a
    zip carrying a binary manifest and at least one dex. Package/version/
    signer identity is checked in publish.yml by tools/verify_apks.py."""
    if not zipfile.is_zipfile(path):
        raise SystemExit(f"not a valid APK (zip): {path}")
    with zipfile.ZipFile(path) as z:
        names = z.namelist()
    if "AndroidManifest.xml" not in names or not any(
            re.fullmatch(r"classes\d*\.dex", n) for n in names):
        raise SystemExit(f"APK missing manifest/dex: {path}")


def build(apk_dir, out_dir, fingerprint, root=None):
    if not re.fullmatch(r"[0-9a-fA-F]{64}", fingerprint or ""):
        raise SystemExit("fingerprint must be 64 hex chars (SHA-256)")
    exts = [m for m in find_extensions(root or ROOT)
            if m["lang"] in CATALOG_LANGS
            and (m["lang"], m["slug"]) not in DISABLED_MODULES]
    os.makedirs(os.path.join(out_dir, "apk"), exist_ok=True)
    os.makedirs(os.path.join(out_dir, "icon"), exist_ok=True)
    modern, legacy = [], []
    for m in exts:
        apk = apk_name(m)
        src_apk = os.path.join(apk_dir, apk)
        if not os.path.isfile(src_apk):
            raise SystemExit(f"missing built apk: {src_apk}")
        _verify_apk(src_apk)
        shutil.copyfile(src_apk, os.path.join(out_dir, "apk", apk))
        shutil.copyfile(os.path.join(m["_dir"], "icon.png"),
                        os.path.join(out_dir, "icon", m["pkg"] + ".png"))
        sources = [{
            "id": source_id(s["name"], s["lang"], s.get("versionId", 1)),
            "name": s["name"], "language": s["lang"], "homeUrl": s["baseUrl"],
        } for s in m["sources"]]
        modern.append({
            "name": m["name"], "packageName": m["pkg"],
            "resources": {"apkUrl": f"{BASE}/apk/{apk}",
                          "iconUrl": f"{BASE}/icon/{m['pkg']}.png"},
            "extensionLib": m["libVersion"], "versionCode": m["versionCode"],
            "versionName": f"{m['libVersion']}.{m['versionCode']}",
            "contentWarning": "CONTENT_WARNING_" + m["contentWarning"],
            "sources": sources,
        })
        legacy.append({
            "name": "Tachiyomi: " + m["name"], "pkg": m["pkg"], "apk": apk,
            "lang": m["lang"], "code": m["versionCode"],
            "version": f"{m['libVersion']}.{m['versionCode']}",
            "nsfw": 0 if m["contentWarning"] == "SAFE" else 1,
            "sources": [{"id": s["id"], "lang": s["language"], "name": s["name"],
                         "baseUrl": s["homeUrl"]} for s in sources],
        })
    # Audit A6-14: drop stale APKs/icons from a previous catalog in the
    # same out_dir, and never point iconUrl at a deleted module.
    keep_apk = {apk_name(m) for m in exts}
    keep_icon = {m["pkg"] + ".png" for m in exts}
    for sub, keep in (("apk", keep_apk), ("icon", keep_icon)):
        sub_dir = os.path.join(out_dir, sub)
        for fn in os.listdir(sub_dir):
            if fn not in keep:
                os.remove(os.path.join(sub_dir, fn))
    icon_pkg = ("eu.kanade.tachiyomi.extension.en.mangadextr"
                if any(m["pkg"] == "eu.kanade.tachiyomi.extension.en.mangadextr"
                       for m in exts)
                else (exts[0]["pkg"] if exts else ""))
    store = {
        "name": "TachiRust Extensions", "badgeLabel": "TachiRust",
        "signingKey": fingerprint,
        "contact": {"website": "https://github.com/riskiozora12/tachirust-extensions"},
        "iconUrl": f"{BASE}/icon/{icon_pkg}.png",
        "extensionList": {"extensions": modern},
    }
    with open(os.path.join(out_dir, "index.json"), "w", encoding="utf-8") as f:
        json.dump(store, f, indent=2, ensure_ascii=False); f.write("\n")
    with open(os.path.join(out_dir, "index.min.json"), "w", encoding="utf-8") as f:
        json.dump(legacy, f, separators=(",", ":"), ensure_ascii=False)
    repo_meta = {"meta": {
        "name": "TachiRust Extensions", "shortName": "TachiRust",
        "website": "https://github.com/riskiozora12/tachirust-extensions",
        "signingKeyFingerprint": fingerprint}}
    with open(os.path.join(out_dir, "repo.json"), "w", encoding="utf-8") as f:
        json.dump(repo_meta, f, indent=2); f.write("\n")
    rows = "".join(
        f'<li><a href="apk/{html.escape(e["apk"])}">{html.escape(e["name"])} '
        f'({html.escape(e["lang"])}) v{html.escape(e["version"])}</a></li>'
        for e in legacy)
    with open(os.path.join(out_dir, "index.html"), "w", encoding="utf-8") as f:
        f.write("<!doctype html><meta charset=utf-8><title>TachiRust Extensions</title>"
                f"<h1>TachiRust Extensions</h1><ul>{rows}</ul>\n")
    return len(modern)

if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk-dir", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--fingerprint", required=True)
    a = ap.parse_args()
    print("generated", build(a.apk_dir, a.out, a.fingerprint), "extension(s)")
