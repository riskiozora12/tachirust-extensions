# Adding a source

A source module is one installable extension APK:

```
src/<lang>/<slug>/  (catalog lang: all, en or id; other-language
                      code is retained but disabled from catalog)
  extension.json        name, pkg, lang, versionCode, libVersion, contentWarning, sources[]
  build.gradle.kts      reads extension.json; signing from env or keystore.properties
  icon.png              256x256 catalog icon
  src/main/AndroidManifest.xml
  src/main/kotlin/eu/kanade/tachiyomi/extension/<lang>/<slug>tr/<Class>.kt
  src/main/res/mipmap-*/ic_launcher.png
```

Manifest requirements (checked by `tools/validate.py` and the app loader):

- `<uses-feature android:name="tachiyomi.extension" />`
- meta-data `tachiyomi.extension.class` = `.YourClass` (a `Source` or `SourceFactory`)
- meta-data `tachiyomix.extensionLib` = `1.6`
- meta-data `tachiyomix.contentWarning`: 0 safe, 1 mixed, 2 NSFW (must match extension.json; validator cross-checks)

Package names are `eu.kanade.tachiyomi.extension.<lang>.<slug>tr` (hyphenated langs collapse: pt-BR -> ptbr) — the `eu.kanade`
prefix is required for extension compatibility. Source IDs are derived from
`name/lang/versionId` (MD5), exactly like the host app; the catalog generator
computes the same IDs, and validation rejects duplicates.

Shared implementations live in `lib-multisrc/<slug>/` so English and Indonesian
variants share one codebase and only differ by the language passed in.
