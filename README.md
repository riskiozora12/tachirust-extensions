# TachiRust Extensions

Extension repository for **TachiRust**, focused on **English (`en`) and Indonesian (`id`) sources only**.
Repositori extension untuk **TachiRust**, fokus **sumber English (`en`) dan Indonesia (`id`) saja**.

## Add this store / Tambahkan store ini

In TachiRust: Settings → Browse → Extension stores → Add store, then paste:

```
https://raw.githubusercontent.com/riskiozora12/tachirust-extensions/repo/index.json
```

Legacy clients can use:

```
https://raw.githubusercontent.com/riskiozora12/tachirust-extensions/repo/index.min.json
```

## Why this store / Keunggulan

- **Light / Ringan**: no bundled libraries (host-provided API only), R8 minify +
  resource shrinking, shared theme parsers (MangaThemesia, ZeistManga, ZManga) so one codebase serves many Indonesian sources.
- **Genre detection / Deteksi genre**: full genre + theme tri-state filters
  (include/exclude), format filters (long strip/webtoon, full color, web comic,
  4-koma, oneshot, ...), origin filter for every form — manga, manhwa, manhua,
  English comic, Indonesian comic — plus status, demographic and sorting.
- **Fast updates / Cepat terupdate**: latest feed cached only 30 seconds, details
  and chapter lists fetched in parallel, long chapter lists paged concurrently,
  browsing cached briefly so the API is not hammered, optional data-saver images.
- **English + Indonesian only**: enforced by validation, so every source here is
  maintained for these two languages instead of rotting in a huge catalog.

## Sources / Sumber

| Source | Language | Content | Site |
|---|---|---|---|
| MangaDex (TachiRust) | English | MIXED | https://mangadex.org |
| Astral Scans | Indonesia | MIXED | https://astralscans.site |
| APKOMIK | Indonesia | SAFE | https://01.apkomik.com |
| Aarlas | Indonesia | MIXED | https://www.arlas.online |
| CrotPedia | Indonesia | NSFW | https://crotpedia.net |
| Dojing.net | Indonesia | NSFW | https://dojing.net |
| IniOtaku | Indonesia | MIXED | https://www.iniotaku2.com |
| Kanzenin | Indonesia | NSFW | https://kanzenin.info |
| Komik Dewasak | Indonesia | NSFW | https://komikdewasa.mom |
| Komikindo | Indonesia | NSFW | https://komikindo.blog |
| Komikmu | Indonesia | NSFW | https://komikmu.top |
| KomikRemaja | Indonesia | NSFW | https://komikremaja.art |
| KumaPoi | Indonesia | NSFW | https://kumapoi.cc |
| Kiryuu | Indonesia | MIXED | https://v8.kiryuu.to |
| KomikAsia | Indonesia | MIXED | https://komikasia.com |
| Komik Station | Indonesia | SAFE | https://komikstation.org |
| Komiktap | Indonesia | NSFW | https://komiktap.info |
| LepoyTL | Indonesia | SAFE | https://www.lepoytl.my.id |
| Lightsaber Scanlation | Indonesia | NSFW | https://lsscanlation.blogspot.com |
| Maid - Manga | Indonesia | MIXED | https://www.maid.my.id |
| MangaDex (TachiRust) | Indonesia | MIXED | https://mangadex.org |
| Mangapoi | Indonesia | NSFW | https://mangapoi.io |
| Mangasusu | Indonesia | NSFW | https://mangasusuku.com |
| Manhwa List | Indonesia | SAFE | https://m1.manhwalist.my.id |
| Mihentai | Indonesia | NSFW | https://mihentai.net |
| NgamenKomik | Indonesia | SAFE | https://ngamenkomik05.blogspot.com |
| Ngomik | Indonesia | SAFE | https://02.ngomik.cc |
| Noromax | Indonesia | NSFW | https://noromax02.my.id |
| ReYume | Indonesia | SAFE | https://www.re-yume.my.id |
| Rosyscans | Indonesia | MIXED | https://rosyscans.com |
| Sasangeyou | Indonesia | NSFW | https://sasangeyou.net |
| Shiro Doujin | Indonesia | NSFW | https://shirodoujin.com |
| ShiyuraSub | Indonesia | SAFE | https://shiyurasub.blogspot.com |

| Doujinku | Indonesia | NSFW | https://doujinku.org |
| Kombatch | Indonesia | NSFW | https://kombatch.cc |
| Komik Dewasa Art | Indonesia | NSFW | https://komikdewasa.art |
| Luvyaa | Indonesia | MIXED | https://v6.luvyaa.co |
| Manga Can | Indonesia | MIXED | https://mangacanblog.com |
| ManhwaDesu | Indonesia | NSFW | https://manhwadesu.email |
| ManhwaLand.baby | Indonesia | NSFW | https://www.manhwaland.baby |
| VoraToon | Indonesia | SAFE | https://voratoon.co |
| West Manga | Indonesia | MIXED | https://v1.westmanga.my |

Every source is its own extension APK with its own site-logo icon (wajib icon semua sumber).
The old bundled Indonesia Aman/Campuran/Dewasa packages were replaced by these per-source
extensions on 27 Dec 2026 — uninstall the three old packages, then install the sources you want;
source IDs are unchanged, so library entries keep working.

Extensions are system-installed APKs, never embedded in the app. Updates go through the
system installer. Extension adalah APK terpasang di sistem, tidak dibenamkan di aplikasi.

## How this repo is organised / Struktur

```
src/en/<source>/     English extension modules
src/id/<source>/     Indonesian extension modules
lib-multisrc/        Shared source implementations (one codebase, en + id)
tools/               validate.py, generate_index.py, new_source.py, health_check.py
tests/               Unit tests for the tooling
.github/workflows/   CI, catalog publishing, weekly source health check
```

The published catalog lives on the `repo` branch (`index.json`, legacy
`index.min.json` + `repo.json`, `apk/`, `icon/`), generated by CI from signed APKs.
No APK or signing key is committed to `main`.

## Build locally / Build lokal

```bash
python3 -m unittest discover -s tests -v
python3 tools/validate.py
./gradlew assembleRelease
```

Without signing secrets the release build falls back to the debug key for local
testing only. Published APKs are signed in CI with the repository key; the catalog
carries its SHA-256 fingerprint so the app can verify trust.

## Add a source / Tambah sumber

See [CONTRIBUTING.md](CONTRIBUTING.md) and [docs/adding-a-source.md](docs/adding-a-source.md).

## Support / Dukungan

Donations: https://saweria.co/Riskiozora

## Licence

Apache License 2.0. This project is not affiliated with MangaDex. Content belongs to
its respective owners; takedown requests via GitHub issues.
