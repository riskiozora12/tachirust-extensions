#!/usr/bin/env python3
"""Mass-bump dependents of changed shared libs, right before publish.

Owner strategy (29 Dec 2026): lib fixes (genericen/mangathemesia/...)
are collected WITHOUT bumping ~1900 dependents on every commit --
that would collide with every other collected fix. Immediately before
the owner-ordered publish, run this once per changed lib; it bumps
versionCode +1 in every dependent module's extension.json (declared
dep or multisrc import, transitive through other libs), so
tools/check_bumps.py passes and users actually receive the fix.

Usage: mass_bump_dependents.py genericen mangathemesia [--dry-run]
Prints one line per bumped module; commit the result as ONE mechanical
commit, then dispatch publish. Never run during collect.
"""
import json, os, sys
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from tools.changed_modules import lib_dependents, module_deps
from tools.common import ROOT, find_extensions


def dependents_of(libs, root=ROOT):
    dependents, _modules = module_deps(root)
    lib_deps = lib_dependents(root)
    seen, queue, projects = set(), list(libs), set()
    while queue:
        lib = queue.pop()
        if lib in seen:
            continue
        seen.add(lib)
        projects |= dependents.get(lib, set())
        queue.extend(lib_deps.get(lib, set()))
    return projects


def main():
    args = [a for a in sys.argv[1:] if a != "--dry-run"]
    dry = "--dry-run" in sys.argv
    if not args:
        raise SystemExit(__doc__)
    projects = dependents_of(args)
    by_proj = {f":src:{m['lang']}:{m['slug']}": m for m in find_extensions()}
    bumped = 0
    for proj in sorted(projects):
        m = by_proj.get(proj)
        if m is None:
            continue
        print(f"{proj}: {m['versionCode']} -> {m['versionCode'] + 1}")
        bumped += 1
        if not dry:
            meta = {k: v for k, v in m.items() if not k.startswith("_")}
            meta["versionCode"] = m["versionCode"] + 1
            with open(m["_meta_path"], "w", encoding="utf-8") as f:
                json.dump(meta, f, indent=2, ensure_ascii=False)
                f.write("\n")
    print(f"{'would bump' if dry else 'bumped'} {bumped} module(s) "
          f"for lib(s): {', '.join(args)}")


if __name__ == "__main__":
    main()
