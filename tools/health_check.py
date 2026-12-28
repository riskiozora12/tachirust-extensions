#!/usr/bin/env python3
"""Report-only health check, one GET per unique source baseUrl.

MangaDex is probed through its API (HEAD/GET homepage is a false alarm).
403/429 from a site means bot protection, not death: WARN, not FAIL.
FAIL is DNS/timeout/5xx/404 only, so a dead source is visible weekly
without the whole check crying wolf over Cloudflare.

28 Dec 2026 (audit EXT-B1-013): status alone lied -- a 200 can be a
Cloudflare challenge, a parked/for-sale page, or an empty shell.
classify() also reads the first chunk of body: challenge/parked
markers on a 200 are WARN (site alive, bot-walled), an empty body is
FAIL.
"""
import sys, urllib.request, urllib.error
sys.path.insert(0, __file__.rsplit("/tools/", 1)[0])
from tools.common import find_extensions

CHALLENGE_MARKERS = (
    "just a moment", "cf-challenge", "attention required",
    "checking your browser", "verify you are human",
    "domain is for sale", "parked domain", "buy this domain",
)


def classify(status, body):
    """OK / WARN (alive but bot-walled) / FAIL (dead) for one probe."""
    text = (body or "").lower()
    if status in (401, 403, 429):
        return "WARN"
    if status >= 500 or status == 404:
        return "FAIL"
    if status != 200:
        return "WARN"
    if not text.strip():
        return "FAIL"
    if any(marker in text for marker in CHALLENGE_MARKERS):
        return "WARN"
    return "OK"


def main():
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
                    body = r.read(65536).decode("utf-8", "replace")
            except urllib.error.HTTPError as e:
                code = e.code
                try:
                    body = e.read(65536).decode("utf-8", "replace")
                except Exception:
                    body = ""
            except Exception as e:
                bad += 1
                print(s["lang"], s["name"], "FAIL", type(e).__name__, url)
                continue
            verdict = classify(code, body)
            if verdict == "FAIL":
                bad += 1
            elif verdict == "WARN":
                warn += 1
            label = {"OK": "OK", "WARN": "WARN bot-protection/content",
                     "FAIL": "FAIL"}[verdict]
            print(s["lang"], s["name"], label, code, url)
    print(f"total={len(seen)} fail={bad} warn={warn}")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())

# 22 Indonesian sources added 27 Dec 2026 (Aman/Campuran/Dewasa packs).
