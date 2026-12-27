#!/usr/bin/env python3
"""Generate the published catalog (branch `repo`) from built APKs.

Outputs modern index.json plus legacy index.min.json + repo.json so both
new and old clients can add this store.
"""
import argparse, html, json, os, shutil, sys
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from tools.common import apk_name, find_extensions, source_id

BASE = "https://raw.githubusercontent.com/riskiozora12/tachirust-extensions/repo"

def build(apk_dir, out_dir, fingerprint):
    exts = find_extensions()
    os.makedirs(os.path.join(out_dir, "apk"), exist_ok=True)
    os.makedirs(os.path.join(out_dir, "icon"), exist_ok=True)
    modern, legacy = [], []
    for m in exts:
        apk = apk_name(m)
        src_apk = os.path.join(apk_dir, apk)
        if not os.path.isfile(src_apk):
            raise SystemExit(f"missing built apk: {src_apk}")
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
            "nsfw": 1 if m["contentWarning"] == "NSFW" else 0,
            "sources": [{"id": s["id"], "lang": s["language"], "name": s["name"],
                         "baseUrl": s["homeUrl"]} for s in sources],
        })
    store = {
        "name": "TachiRust Extensions", "badgeLabel": "TachiRust",
        "signingKey": fingerprint,
        "contact": {"website": "https://github.com/riskiozora12/tachirust-extensions"},
        "iconUrl": f"{BASE}/icon/eu.kanade.tachiyomi.extension.en.mangadextr.png",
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
