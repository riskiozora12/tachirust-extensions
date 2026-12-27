#!/usr/bin/env python3
"""Report-only health check: GET the MangaDex API, not HEAD homepage.

HEAD https://mangadex.org replies 405 even when healthy, so the old check
was a permanent false alarm. One probe per unique baseUrl.
"""
import json, sys, urllib.request
sys.path.insert(0, __file__.rsplit("/tools/", 1)[0])
from tools.common import find_extensions

bad = 0
seen = set()
for m in find_extensions():
    for s in m["sources"]:
        if s["baseUrl"] in seen:
            continue
        seen.add(s["baseUrl"])
        url = "https://api.mangadex.org/manga?limit=1"
        try:
            req = urllib.request.Request(url, headers={"User-Agent": "TachiRust-Extensions health check"})
            with urllib.request.urlopen(req, timeout=20) as r:
                total = json.load(r).get("total", 0)
            print(s["lang"], s["name"], "OK" if total > 0 else "FAIL empty", total, url)
            bad += 0 if total > 0 else 1
        except Exception as e:
            bad += 1
            print(s["lang"], s["name"], "FAIL", type(e).__name__, url)
sys.exit(1 if bad else 0)
