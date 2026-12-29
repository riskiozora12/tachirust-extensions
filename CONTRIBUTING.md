# Contributing

Catalog languages are `all`, `en`, `id` only (owner order 29 Dec 2026:
other-language code is kept in the repo, disabled from the catalog).
One source per extension APK, each with its own site-logo icon.

1. Scaffold: `python3 tools/new_source.py en mysite --name "My Site" --base-url https://example.com`
   (lang must be all, en or id).
2. Copy `build.gradle.kts`, `src/main/AndroidManifest.xml` and `icon.png` from
   `src/en/mangadex`, adjust package/class names.
3. Implement the source against extensions-lib **1.6** (suspend API). Prefer an
   official public API when the site has one. Shared code for en+id goes in
   `lib-multisrc/<name>/`, thin per-language classes in `src/<lang>/<name>/`.
4. Register the module in `settings.gradle.kts`.
5. Bump `versionCode` in `extension.json` on every user-visible change. Never change
   a published package name or source name/language/versionId — that orphans users'
   libraries.
6. Run before opening a PR:

```bash
python3 -m unittest discover -s tests -v
python3 tools/validate.py
# compile only the module you changed, never the whole catalog:
MODULES_FILE=<(echo :src:en:mysite) bash tools/build_chunks.sh
```

Rules: no embedded credentials or cookies, no anti-bot solver, no scraping behind a
login wall, respect the site's rate limits and terms, safe/suggestive content by
default, mark `contentWarning` honestly in `extension.json` and the manifest.
