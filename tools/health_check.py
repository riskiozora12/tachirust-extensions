#!/usr/bin/env python3
"""Report-only reachability check for every source home page."""
import sys, urllib.request
sys.path.insert(0, __file__.rsplit("/tools/", 1)[0])
from tools.common import find_extensions

bad = 0
for m in find_extensions():
    for s in m["sources"]:
        try:
            req = urllib.request.Request(s["baseUrl"], method="HEAD",
                                         headers={"User-Agent": "TachiRust-Extensions health check"})
            with urllib.request.urlopen(req, timeout=20) as r:
                print(s["lang"], s["name"], r.status, s["baseUrl"])
        except Exception as e:
            bad += 1
            print(s["lang"], s["name"], "FAIL", type(e).__name__, s["baseUrl"])
sys.exit(1 if bad else 0)
