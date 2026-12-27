#!/usr/bin/env python3
"""Report-only health check, one GET per unique source baseUrl.

MangaDex is probed through its API (HEAD/GET homepage is a false alarm).
403/429 from a site means bot protection, not death: WARN, not FAIL.
FAIL is DNS/timeout/5xx/404 only, so a dead source is visible weekly
without the whole check crying wolf over Cloudflare.
"""
import sys, urllib.request, urllib.error
sys.path.insert(0, __file__.rsplit("/tools/", 1)[0])
from tools.common import find_extensions

bad = warn = 0
seen = set()
for m in find_extensions():
    for s in m["sources"]:
        if s["baseUrl"] in seen:
            continue
        seen.add(s["baseUrl"])
        url = ("https://api.mangadex.org/manga?limit=1"
               if "mangadex.org" in s["baseUrl"] else s["baseUrl"] + "/")
        try:
            req = urllib.request.Request(url, headers={
                "User-Agent": "Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36"})
            with urllib.request.urlopen(req, timeout=20) as r:
                code = r.status
            print(s["lang"], s["name"], "OK", code, url)
        except urllib.error.HTTPError as e:
            if e.code in (401, 403, 429):
                warn += 1
                print(s["lang"], s["name"], "WARN bot-protection", e.code, url)
            else:
                bad += 1
                print(s["lang"], s["name"], "FAIL", e.code, url)
        except Exception as e:
            bad += 1
            print(s["lang"], s["name"], "FAIL", type(e).__name__, url)
print(f"total={len(seen)} fail={bad} warn={warn}")
sys.exit(1 if bad else 0)

# 22 Indonesian sources added 27 Dec 2026 (Aman/Campuran/Dewasa packs).
