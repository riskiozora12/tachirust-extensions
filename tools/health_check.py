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
import concurrent.futures, sys, urllib.parse, urllib.request, urllib.error
sys.path.insert(0, __file__.rsplit("/tools/", 1)[0])
from tools.common import find_extensions
from tools.generate_index import CATALOG_LANGS, DISABLED_MODULES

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


def probe_url(base_url):
    """MangaDex via API only for the real host (audit A6-15: substring
    match let mangadex.org.evil.example pass as OK). Path/query in
    baseUrl is preserved, never mangled by appending '/'."""
    host = urllib.parse.urlsplit(base_url).hostname or ""
    if host == "mangadex.org" or host.endswith(".mangadex.org"):
        return "https://api.mangadex.org/manga?limit=1"
    return base_url.rstrip("/") + "/"


def _probe(item):
    lang, name, base_url = item
    url = probe_url(base_url)
    try:
        req = urllib.request.Request(url, headers={
            "User-Agent": "Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36"})
        with urllib.request.urlopen(req, timeout=10) as r:
            code = r.status
            body = r.read(65536).decode("utf-8", "replace")
    except urllib.error.HTTPError as e:
        code = e.code
        try:
            body = e.read(65536).decode("utf-8", "replace")
        except Exception:
            body = ""
    except Exception as e:
        return (lang, name, "FAIL", type(e).__name__, url)
    return (lang, name, classify(code, body), code, url)


def main():
    # Audit A6-15/G-06: sequential 20s probes over ~1600 baseUrls could
    # exceed the 6h job limit and lose the whole report. Bounded pool,
    # 10s timeout, flushed lines; exit 1 only on FAIL (WARN is alive).
    seen, items = set(), []
    for m in find_extensions():
        if m["lang"] not in CATALOG_LANGS:
            continue  # disabled from catalog (29 Dec 2026)
        if (m["lang"], m["slug"]) in DISABLED_MODULES:
            continue  # disabled module (30 Dec 2026)
        for src in m["sources"]:
            if src["baseUrl"] in seen:
                continue
            seen.add(src["baseUrl"])
            items.append((src["lang"], src["name"], src["baseUrl"]))
    bad = warn = 0
    with concurrent.futures.ThreadPoolExecutor(max_workers=16) as pool:
        for lang, name, verdict, code, url in pool.map(_probe, items):
            if verdict == "FAIL":
                bad += 1
            elif verdict == "WARN":
                warn += 1
            label = {"OK": "OK", "WARN": "WARN bot-protection/content",
                     "FAIL": "FAIL"}[verdict]
            print(lang, name, label, code, url, flush=True)
    print(f"total={len(seen)} fail={bad} warn={warn}", flush=True)
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())

# 22 Indonesian sources added 27 Dec 2026 (Aman/Campuran/Dewasa packs).
