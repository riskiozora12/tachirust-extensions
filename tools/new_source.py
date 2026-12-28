#!/usr/bin/env python3
"""Scaffold a new English or Indonesian source module."""
import argparse, json, os, sys
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from tools.common import ROOT

ap = argparse.ArgumentParser()
ap.add_argument("lang", choices=["en", "id"])
ap.add_argument("slug")
ap.add_argument("--name", required=True)
ap.add_argument("--base-url", required=True)
a = ap.parse_args()
base = os.path.join(ROOT, "src", a.lang, a.slug)
if os.path.exists(base):
    raise SystemExit(f"already exists: {base}")
os.makedirs(os.path.join(base, "src/main/kotlin"), exist_ok=True)
meta = {"name": a.name, "slug": a.slug,
        "pkg": f"eu.kanade.tachiyomi.extension.{a.lang}.{a.slug}",
        "lang": a.lang, "versionCode": 1, "libVersion": "1.6",
        "contentWarning": "SAFE",
        "sources": [{"name": a.name, "lang": a.lang, "baseUrl": a.base_url, "versionId": 2}]}
with open(os.path.join(base, "extension.json"), "w", encoding="utf-8") as f:
    json.dump(meta, f, indent=2); f.write("\n")
print("created", base)
print("next: copy build.gradle.kts + AndroidManifest.xml + icon.png from src/en/mangadex,")
print("implement the source class, register the module in settings.gradle.kts, run tools/validate.py")
