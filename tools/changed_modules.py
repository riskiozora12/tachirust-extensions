#!/usr/bin/env python3
"""Plan an incremental catalog publish (28 Dec 2026).

Before this, every publish rebuilt all 2,427 extension APKs in 10 shards,
even when one extension changed. This planner maps a git diff (changed
file paths, one per line) to the exact set of modules that must rebuild:

- src/<lang>/<slug>/**          -> that module (if it still exists;
                                    a deleted module needs no build, the
                                    regenerated index drops it)
- lib-multisrc/<lib>/**         -> every module whose build.gradle.kts
                                    depends on project(":lib-multisrc:<lib>")
                                    (hostlock is used by all, so it is
                                    effectively a full build)
- root build files that change every APK (build.gradle.kts, gradle/**,
  gradle.properties, tools/common.py, tools/build_chunks.sh)
                                 -> full build
- everything else (README, tests, workflow files, index/validate
  tooling, settings.gradle.kts include lines for added/removed
  modules)                      -> no APK rebuild; the index is
                                    regenerated on every publish anyway

Usage: git diff --name-only BASE HEAD | python3 tools/changed_modules.py
Prints JSON: {"full": bool, "reason": str, "modules": [":src:en:x", ...],
              "removed": ["src/en/x", ...], "total": N}
"""
import json, os, re, sys
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from tools.common import ROOT, find_extensions

FULL_PATHS = {"build.gradle.kts", "gradle.properties",
              "tools/common.py", "tools/build_chunks.sh"}
FULL_PREFIXES = ("gradle/",)
DEP_RE = re.compile(r'project\(":lib-multisrc:([a-z0-9]+)"\)')


def module_deps(root=ROOT):
    """Map lib name -> set of module projects depending on it, plus all modules."""
    dependents, modules = {}, {}
    for m in find_extensions(root):
        project = f":src:{m['lang']}:{m['slug']}"
        modules[(m["lang"], m["slug"])] = project
        gradle = os.path.join(m["_dir"], "build.gradle.kts")
        try:
            with open(gradle, encoding="utf-8") as f:
                text = f.read()
        except OSError:
            continue
        for lib in DEP_RE.findall(text):
            dependents.setdefault(lib, set()).add(project)
    return dependents, modules


def plan(changed_files, root=ROOT):
    dependents, modules = module_deps(root)
    build, removed, full_reason = set(), set(), None
    for raw in changed_files:
        path = raw.strip().strip('"')
        if not path:
            continue
        if path in FULL_PATHS or path.startswith(FULL_PREFIXES):
            full_reason = f"{path} changes every APK"
            continue
        parts = path.split("/")
        if len(parts) >= 3 and parts[0] == "src":
            key = (parts[1], parts[2])
            if key in modules:
                build.add(modules[key])
            else:
                removed.add(f"src/{parts[1]}/{parts[2]}")
        elif len(parts) >= 2 and parts[0] == "lib-multisrc":
            build |= dependents.get(parts[1], set())
        # else: docs/tests/workflows/index tooling -> no APK rebuild
    if full_reason:
        return {"full": True, "reason": full_reason,
                "modules": sorted(modules.values()),
                "removed": sorted(removed), "total": len(modules)}
    return {"full": False, "reason": "incremental",
            "modules": sorted(build), "removed": sorted(removed),
            "total": len(modules)}


if __name__ == "__main__":
    files = sys.argv[1:] or sys.stdin.read().splitlines()
    result = plan(files)
    print(json.dumps(result))
    print(f"plan: {'FULL' if result['full'] else 'incremental'} "
          f"({result['reason']}): build {len(result['modules'])} of "
          f"{result['total']} modules, removed {len(result['removed'])}",
          file=sys.stderr)
