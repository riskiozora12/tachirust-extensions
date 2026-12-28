#!/usr/bin/env bash
# Build extension modules in chunks (28 Dec 2026: 3008 modules).
# One assembleRelease over every project OOMs the Gradle daemon while
# configuring; configure-on-demand + 150-project chunks keeps heap sane.
# SHARD/TOTAL split the module list for parallel matrix jobs.
# MODULES_FILE (one :src:lang:slug per line, from tools/changed_modules.py)
# restricts the build to changed modules only (incremental publish,
# 28 Dec 2026); unset means every module.
set -euo pipefail
chmod +x gradlew
SHARD="${SHARD:-0}" TOTAL="${TOTAL:-1}" MODULES_FILE="${MODULES_FILE:-}" python3 - <<'PY' > /tmp/chunks.txt
import os, re
shard, total = int(os.environ["SHARD"]), int(os.environ["TOTAL"])
projects = []
for line in open("settings.gradle.kts"):
    m = re.match(r'include\("(:src:[^"]+)"\)', line.strip())
    if m:
        projects.append(m.group(1))
modules_file = os.environ.get("MODULES_FILE", "")
if modules_file:
    wanted = [l.strip() for l in open(modules_file) if l.strip()]
    unknown = [p for p in wanted if p not in projects]
    if unknown:
        raise SystemExit(f"MODULES_FILE has projects not in settings: {unknown}")
    projects = wanted
mine = projects[shard::total]
print(f"# shard {shard}/{total}: {len(mine)} of {len(projects)} projects", flush=True)
for i in range(0, len(mine), 150):
    print(" ".join(f"{p}:assembleRelease" for p in mine[i:i+150]))
PY
head -1 /tmp/chunks.txt
grep -v '^#' /tmp/chunks.txt | while read -r tasks; do
  echo "=== chunk: $(echo "$tasks" | wc -w) projects ==="
  # shellcheck disable=SC2086
  ./gradlew --configure-on-demand $tasks --stacktrace
done
# Collect this shard's APKs flat with catalog names.
MODULES_FILE="${MODULES_FILE:-}" python3 - <<'PY'
import glob, os, shutil, sys
sys.path.insert(0, ".")
from tools.common import apk_name, find_extensions
os.makedirs("dist-apks", exist_ok=True)
built = glob.glob("src/*/*/build/outputs/apk/release/*.apk")
wanted = None
if os.environ.get("MODULES_FILE"):
    wanted = {l.strip() for l in open(os.environ["MODULES_FILE"]) if l.strip()}
count = 0
for m in find_extensions():
    if wanted is not None and f":src:{m['lang']}:{m['slug']}" not in wanted:
        continue
    match = [b for b in built if f"/{m['lang']}/{m['slug']}/" in b]
    if len(match) == 1:
        shutil.copyfile(match[0], os.path.join("dist-apks", apk_name(m)))
        count += 1
print(f"collected {count} APKs")
PY
echo "SHARD BUILT"
