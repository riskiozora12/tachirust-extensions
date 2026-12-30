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
from tools.generate_index import CATALOG_LANGS, DISABLED_MODULES

FULL_PATHS = {"build.gradle.kts", "gradle.properties",
              "tools/common.py", "tools/build_chunks.sh"}
FULL_PREFIXES = ("gradle/",)
# Audit AE 29 Dec 2026 (G-NEW-001): index/tooling-only changes rebuild no
# APK but MUST still publish, or a generate_index fix never reaches the
# catalog until some unrelated module changes.
INDEX_PATHS = {"tools/generate_index.py", "tools/validate.py",
               "tools/changed_modules.py", "tools/health_check.py",
               "tools/new_source.py", "tools/verify_apks.py",
               "tools/check_bumps.py", "tools/mass_bump_dependents.py",
               "tools/bump_unbumped.py", "settings.gradle.kts",
               ".github/workflows/publish.yml"}
# Audit AE (C3-06/A6-02/G-NEW-002): validator accepts spaced declarations
# and hyphen/underscore lib names; the planner must read the same forms,
# plus imports of a multisrc lib that gradle forgot to declare.
DEP_RE = re.compile(r'project\(\s*":lib-multisrc:([\w-]+)"\s*\)')
IMPORT_RE = re.compile(r'multisrc\.([a-z0-9]+)\.')


def _lib_key(name):
    # Lib dirs may be hyphenated while the Kotlin package segment is not
    # (lib-multisrc/shared-lib vs multisrc.sharedlib).
    return re.sub(r"[^a-z0-9]", "", name.lower())


def module_deps(root=ROOT):
    """Map lib name -> catalog module projects depending on it.

    Only CATALOG_LANGS modules are planned/built; other-language
    code stays in the repo, disabled from the catalog
    (29 Dec 2026), so it is never rebuilt or bumped.
    """
    dependents, modules = {}, {}
    for m in find_extensions(root):
        if m["lang"] not in CATALOG_LANGS:
            continue
        if (m["lang"], m["slug"]) in DISABLED_MODULES:
            continue  # disabled module: code kept, never published
        project = f":src:{m['lang']}:{m['slug']}"
        modules[(m["lang"], m["slug"])] = project
        gradle = os.path.join(m["_dir"], "build.gradle.kts")
        libs = set()
        try:
            with open(gradle, encoding="utf-8") as f:
                libs |= set(DEP_RE.findall(f.read()))
        except OSError:
            pass
        for dirpath, _dirs, files in os.walk(m["_dir"]):
            for fn in files:
                if fn.endswith(".kt"):
                    try:
                        with open(os.path.join(dirpath, fn), encoding="utf-8") as f:
                            libs |= set(IMPORT_RE.findall(f.read()))
                    except OSError:
                        pass
        for lib in libs:
            dependents.setdefault(_lib_key(lib), set()).add(project)
    return dependents, modules


def lib_dependents(root=ROOT):
    """lib -> libs that depend on it (transitive propagation, C3-06)."""
    out = {}
    lib_root = os.path.join(root, "lib-multisrc")
    if os.path.isdir(lib_root):
        for lib in sorted(os.listdir(lib_root)):
            gradle = os.path.join(lib_root, lib, "build.gradle.kts")
            if not os.path.isfile(gradle):
                continue
            with open(gradle, encoding="utf-8") as f:
                for dep in DEP_RE.findall(f.read()):
                    out.setdefault(_lib_key(dep), set()).add(_lib_key(lib))
    return out


def plan(changed_files, root=ROOT):
    dependents, modules = module_deps(root)
    lib_deps = lib_dependents(root)
    build, removed, full_reason = set(), set(), None
    index_only = False
    # Accept `git diff --name-status -M` lines (R100\told\tnew) as well as
    # plain --name-only paths: a rename OUT of src/ must count as removed
    # (C3-06), which --name-only hides by printing only the destination.
    paths = []
    for raw in changed_files:
        line = raw.strip().strip('"')
        if not line:
            continue
        if "\t" in line:
            paths.extend(p.strip().strip('"') for p in line.split("\t")[1:])
        elif " -> " in line:
            paths.extend(p.strip() for p in line.split(" -> "))
        else:
            paths.append(line)
    for path in paths:
        if path in INDEX_PATHS:
            index_only = True
            continue
        if path in FULL_PATHS or path.startswith(FULL_PREFIXES):
            full_reason = f"{path} changes every APK"
            continue
        parts = path.split("/")
        if len(parts) >= 3 and parts[0] == "src":
            if parts[1] not in CATALOG_LANGS:
                continue  # disabled language: code kept, never published
            key = (parts[1], parts[2])
            if key in DISABLED_MODULES:
                removed.add(f"src/{parts[1]}/{parts[2]}")
                continue
            if key in modules:
                build.add(modules[key])
            else:
                removed.add(f"src/{parts[1]}/{parts[2]}")
        elif len(parts) >= 2 and parts[0] == "lib-multisrc":
            # Transitive: lib -> libs depending on it -> their modules.
            seen, queue = set(), [_lib_key(parts[1])]
            while queue:
                lib = queue.pop()
                if lib in seen:
                    continue
                seen.add(lib)
                build |= dependents.get(lib, set())
                queue.extend(lib_deps.get(lib, set()))
        # else: docs/tests/workflows -> no APK rebuild, no index change
    if full_reason:
        return {"full": True, "reason": full_reason,
                "modules": sorted(modules.values()),
                "removed": sorted(removed), "total": len(modules),
                "index_only": index_only}
    return {"full": False, "reason": "incremental",
            "modules": sorted(build), "removed": sorted(removed),
            "total": len(modules), "index_only": index_only}


if __name__ == "__main__":
    files = sys.argv[1:] or sys.stdin.read().splitlines()
    result = plan(files)
    print(json.dumps(result))
    print(f"plan: {'FULL' if result['full'] else 'incremental'} "
          f"({result['reason']}): build {len(result['modules'])} of "
          f"{result['total']} modules, removed {len(result['removed'])}",
          file=sys.stderr)
