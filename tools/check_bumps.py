#!/usr/bin/env python3
"""Publish guard: rebuilt modules must bump versionCode (audit G-05).

The app only offers an update when versionCode grows. A lib fix whose
dependents keep their old versionCode rebuilds APKs under the same
catalog name and users never receive it -- silently. Before publish,
every module in the plan that already exists in the live catalog must
have a strictly greater versionCode; new modules pass. Run
tools/mass_bump_dependents.py <lib>... first when a shared lib changed.

Usage: check_bumps.py <prev-catalog-index.json> <modules.txt>
Exit 1 listing every unbumped module (fail loud, publish nothing).
"""
import json, os, sys
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from tools.common import find_extensions


def unbumped(prev_index, modules, exts=None):
    prev = {e["packageName"]: e["versionCode"]
            for e in prev_index["extensionList"]["extensions"]}
    by_proj = {f":src:{m['lang']}:{m['slug']}": m
               for m in (exts if exts is not None else find_extensions())}
    bad = []
    for proj in modules:
        m = by_proj.get(proj)
        if m is None:
            bad.append(f"{proj}: not a current module")
        elif m["pkg"] in prev and m["versionCode"] <= prev[m["pkg"]]:
            bad.append(f"{proj} ({m['pkg']}): versionCode {m['versionCode']} "
                       f"<= catalog {prev[m['pkg']]}; bump before publish")
    return bad


def main():
    prev = json.load(open(sys.argv[1]))
    modules = [l.strip() for l in open(sys.argv[2]) if l.strip()]
    bad = unbumped(prev, modules)
    for b in bad:
        print("ERROR", b)
    print(f"check_bumps: {len(modules)} module(s), {len(bad)} unbumped")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
