#!/usr/bin/env python3
"""Bump every module whose versionCode is not above the live catalog.

Run immediately before an owner-ordered publish when shared libs
(hostlock/genericen/...) changed: collected lib fixes do not bump
~1900 dependents per commit, so this one mechanical pass makes
tools/check_bumps.py pass and users actually receive the fix.
Usage: bump_unbumped.py <prev-catalog-index.json>
"""
import json, os, sys
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from tools.common import find_extensions
from tools.generate_index import CATALOG_LANGS, DISABLED_MODULES

def main():
    prev = {e["packageName"]: e["versionCode"]
            for e in json.load(open(sys.argv[1]))["extensionList"]["extensions"]}
    bumped = 0
    for m in find_extensions():
        if m["lang"] not in CATALOG_LANGS:
            continue  # disabled from catalog: never bump
        if (m["lang"], m["slug"]) in DISABLED_MODULES:
            continue  # disabled module (30 Dec 2026)
        old = prev.get(m["pkg"])
        if old is not None and m["versionCode"] <= old:
            meta = {k: v for k, v in m.items() if not k.startswith("_")}
            meta["versionCode"] = old + 1
            with open(m["_meta_path"], "w", encoding="utf-8") as f:
                json.dump(meta, f, indent=2, ensure_ascii=False)
                f.write("\n")
            bumped += 1
    print(f"bumped {bumped} module(s) above live catalog")

if __name__ == "__main__":
    main()
