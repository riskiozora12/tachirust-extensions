#!/usr/bin/env bash
# Build all extension modules in chunks (28 Dec 2026: 3008 modules).
# One assembleRelease over every project OOMs the Gradle daemon while
# configuring; configure-on-demand + 150-project chunks keeps heap sane.
set -euo pipefail
chmod +x gradlew
python3 - <<'PY' > /tmp/chunks.txt
import re
projects = []
for line in open("settings.gradle.kts"):
    m = re.match(r'include\("(:src:[^"]+)"\)', line.strip())
    if m:
        projects.append(m.group(1))
print(f"# {len(projects)} projects", flush=True)
for i in range(0, len(projects), 150):
    print(" ".join(f"{p}:assembleRelease" for p in projects[i:i+150]))
PY
grep -v '^#' /tmp/chunks.txt | while read -r tasks; do
  echo "=== chunk: $(echo "$tasks" | wc -w) projects ==="
  # shellcheck disable=SC2086
  ./gradlew --configure-on-demand $tasks --stacktrace
done
echo "ALL CHUNKS BUILT"
