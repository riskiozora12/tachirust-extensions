#!/usr/bin/env python3
"""Scaffold a new source module (catalog langs all/en/id only).

Audit AE 29 Dec 2026 (A6-16/G-NEW-003): validate lang/slug/base-url
before writing anything (a ../ slug wrote outside src/), derive a
PKG_RE-safe package segment for hyphenated langs (pt-BR -> ptbr,
es-419 -> es), and let the caller state contentWarning instead of
silently scaffolding every source as SAFE.
"""
import argparse, json, os, re, sys
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from tools.common import ALLOWED_LANGS, PKG_RE, ROOT, SLUG_RE
from tools.generate_index import CATALOG_LANGS

ap = argparse.ArgumentParser()
ap.add_argument("lang")
ap.add_argument("slug")
ap.add_argument("--name", required=True)
ap.add_argument("--base-url", required=True)
ap.add_argument("--content-warning", default="SAFE",
                choices=["SAFE", "MIXED", "NSFW"])
a = ap.parse_args()
if a.lang not in ALLOWED_LANGS:
    raise SystemExit(f"lang not allowed: {a.lang!r}")
if a.lang not in CATALOG_LANGS:
    raise SystemExit(f"lang {a.lang!r} is disabled from the catalog "
                     "(all/en/id only, 29 Dec 2026); not scaffolding")
if not SLUG_RE.match(a.slug):
    raise SystemExit(f"bad slug (^[a-z0-9]+$): {a.slug!r}")
if not a.base_url.startswith("https://"):
    raise SystemExit("base-url must start with https://")
lang_pkg = re.sub(r"[^a-z]", "", a.lang.lower())
pkg = f"eu.kanade.tachiyomi.extension.{lang_pkg}.{a.slug}tr"
if not PKG_RE.match(pkg):
    raise SystemExit(f"derived pkg fails PKG_RE: {pkg}")
base = os.path.join(ROOT, "src", a.lang, a.slug)
if os.path.exists(base):
    raise SystemExit(f"already exists: {base}")
os.makedirs(os.path.join(base, "src/main/kotlin/eu/kanade/tachiyomi/extension",
                         lang_pkg, a.slug + "tr"), exist_ok=True)
meta = {"name": a.name, "slug": a.slug, "pkg": pkg, "lang": a.lang,
        "versionCode": 1, "libVersion": "1.6",
        "contentWarning": a.content_warning,
        "sources": [{"name": a.name, "lang": a.lang, "baseUrl": a.base_url,
                     "versionId": 2}]}
with open(os.path.join(base, "extension.json"), "w", encoding="utf-8") as f:
    json.dump(meta, f, indent=2); f.write("\n")
print("created", base)
print("next: copy build.gradle.kts + AndroidManifest.xml + icon.png from a "
      "similar module, implement the source class, register the module in "
      "settings.gradle.kts, run tools/validate.py (a module without the "
      "rest of the template fails validation on purpose)")
