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
| Luvyaa | Indonesia | MIXED | https://v7.luvyaa.co |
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

## English sources (all, 28 Dec 2026)

609 English sources added at owner order from the Keiyoushi catalog (604 English) plus Cursed/Yuzono extras (E-Hentai, Hitomi, NHentai, Pururin, Hentai20, Hentai2Read); MangaDex English was already here. Each has its own extension APK + site icon, host-locked to TachiRust, on a shared generic multi-theme engine. Site-specific breakage is fixed per report.

| Source | Language | Content | Site |
|---|---|---|---|
| 18 Porn Comic | English | NSFW | https://18porncomic.com |
| 1Manga.co | English | MIXED | https://1manga.co |
| 3Hentai | English | NSFW | https://3hentai.net |
| 4PornComic | English | NSFW | https://4porncomic.com |
| 8Muses (unoriginal) | English | NSFW | https://8muses.xxx |
| AchyManga | English | MIXED | https://achymanga.online |
| Aethon Webcomics | English | SAFE | https://aethonwebcomics.com |
| Ahri Gallery | English | NSFW | https://ahri-gallery.com |
| Akaza Scans | English | SAFE | https://akazascans.org |
| Akuma | English | NSFW | https://akuma.moe |
| AllManga | English | MIXED | https://mkissa.to |
| AllPornComic | English | NSFW | https://allporncomic.com |
| AllPornComic.io | English | NSFW | https://allporncomic.io |
| Alpha Manga | English | SAFE | https://www.alpha-manga.com |
| AP Comics | English | NSFW | https://apcomics.org |
| Aqua Manga | English | SAFE | https://aquamanga.io |
| Arc-Relight | English | SAFE | https://arc-relight.com |
| Arena Scans | English | MIXED | https://arenascan.com |
| Arknights Comics | English | SAFE | https://arknights.global |
| Art Lapsa | English | MIXED | https://artlapsa.com |
| Arven Scans | English | SAFE | https://arventoons.com |
| AsmHentai | English | NSFW | https://asmhentai.com |
| Asmodeus Scans | English | MIXED | https://asmotoon.com |
| Assorted Scans | English | SAFE | https://assortedscans.com |
| Aster Scans | English | SAFE | https://asterscans.com |
| Asura Scans | English | SAFE | https://asurascans.com |
| Asuratoons (unoriginal) | English | NSFW | https://www.asuratoons.info |
| Athrea Scans | English | MIXED | https://athreascans.com |
| Atsumaru | English | MIXED | https://atsu.moe |
| Aurora | English | SAFE | https://comicaurora.com |
| Babes Rater | English | NSFW | https://babesrater.com |
| BabeSource | English | NSFW | https://babesource.com |
| Baetoon | English | SAFE | https://baetoon.com |
| Bakaloli | English | MIXED | https://bakaloli.eu |
| Bakkin | English | SAFE | https://bakkin.moe/reader |
| Bakkin Self-hosted | English | SAFE | https://127.0.0.1 |
| BatCave | English | SAFE | https://batcave.biz |
| Battle In 5 Seconds After Meeting | English | SAFE | https://www.deatte5.com |
| Bbato | English | MIXED | https://bato1.co.uk |
| BookWalker | English | MIXED | https://bookwalker.com |
| Borat Scans | English | SAFE | https://boratscans.com |
| BrainRotComics | English | SAFE | https://brainrotcomics.com |
| Broccoli Soup | English | SAFE | https://politeandgood.com |
| Bun Manga | English | SAFE | https://bunmanga.com |
| Buttsmithy | English | NSFW | https://incase.buttsmithy.com |
| CapybaraTranslator | English | MIXED | https://capybaratranslator.com |
| CartoonPorn | English | NSFW | https://cartoonporn.to |
| Cathexis | English | NSFW | https://www.cathexis.world |
| Character Design References | English | SAFE | https://characterdesignreferences.com |
| Chikari | English | MIXED | https://chikari.moe |
| Cin.blue | English | NSFW | https://cin.blue |
| ClanManhwa | English | MIXED | https://www.clanmanhwa.com |
| Clone Manga | English | SAFE | https://manga.clone-army.org |
| CloudInsect | English | SAFE | https://cloudinsect.com |
| Clown Corps | English | SAFE | https://clowncorps.net |
| Cocomic | English | MIXED | https://cocomic.co |
| CODA | English | SAFE | https://coda-cj.jp |
| Coffee Manga (Unoriginal) | English | MIXED | https://coffeemanga.net |
| Collected Curios | English | SAFE | https://www.collectedcurios.com |
| Colorized Mangas | English | SAFE | https://colorizedmangas.com |
| Comic Asura | English | MIXED | https://comicasura.net |
| Comic Fury | English | MIXED | https://comicfury.com |
| ComicHubFree | English | SAFE | https://comichubfree.com |
| Comici Manga | English | SAFE | https://manga.comici.jp |
| ComicLand | English | MIXED | https://comicland.org |
| Comico.moe | English | MIXED | https://comico.moe |
| Comics Kingdom | English | SAFE | https://wp.comicskingdom.com |
| Comikey | English | SAFE | https://comikey.com |
| Comivex | English | SAFE | https://comivex.com |
| Comix | English | MIXED | https://comix.li |
| Comizy | English | MIXED | https://comizy.io |
| Commit Strip | English | SAFE | https://www.commitstrip.com |
| Complex Bowler | English | SAFE | https://complexbowler.neocities.org |
| Coolmic | English | MIXED | https://coolmic.me |
| Crunchyroll Manga | English | MIXED | https://www.crunchyroll.com |
| Cubari | English | SAFE | https://cubari.moe |
| Cucumber Manga | English | NSFW | https://cucumbermanga.com |
| Cutie Comics | English | NSFW | https://cutiecomics.com |
| Cyanide & Happiness | English | SAFE | https://explosm.net |
| Cyrisia | English | MIXED | https://cyrisia.com |
| D9 Comics | English | SAFE | https://d9comics.com |
| Danke fürs Lesen | English | MIXED | https://danke.moe |
| Dark Legacy Comics | English | SAFE | https://www.darklegacycomics.com |
| Dark Science | English | SAFE | https://dresdencodak.com |
| Darths & Droids | English | SAFE | https://www.darthsanddroids.net |
| Dashtoon | English | MIXED | https://dashtoon.com |
| DC Universe Infinite | English | SAFE | https://www.dcuniverseinfinite.com |
| Death Toll Scans | English | SAFE | https://reader.deathtollscans.net |
| Decadence Scans | English | MIXED | https://reader.decadencescans.com |
| DesireScans | English | NSFW | https://desirescans.com |
| Digimon Web | English | SAFE | https://digimon.net |
| Digital Comic Museum | English | SAFE | https://digitalcomicmuseum.com |
| Diva Scans | English | MIXED | https://divascans.org |
| DLsite | English | NSFW | https://www.dlsite.com |
| DokiBL | English | NSFW | https://dokibl.com |
| Doro Toons | English | NSFW | https://dorotoons.com |
| Doujin.io - J18 | English | NSFW | https://doujin.io |
| Doujins | English | NSFW | https://doujins.com |
| Dragon Ball Multiverse | English | SAFE | https://www.dragonball-multiverse.com |
| DragonTea | English | SAFE | https://dragontea.ink |
| Drake Scans | English | SAFE | https://drakecomic.net |
| Dream-Manga | English | MIXED | https://dream-manga.com |
| Dynasty Scans | English | MIXED | https://dynasty-scans.com |
| E-Hentai | English | NSFW | https://e-hentai.org |
| EAHentai | English | NSFW | https://eahentai.com |
| EbookRenta | English | MIXED | https://www.ebookrenta.com |
| Eggplants | English | NSFW | https://eggplants.net |
| Eggporncomics | English | NSFW | https://eggporncomics.com |
| El Goonish Shive | English | SAFE | https://www.egscomics.com |
| Elan School | English | SAFE | https://elan.school |
| Elf Toon | English | SAFE | https://elftoon.net |
| emaqi | English | MIXED | https://emaqi.com |
| Eris Scans | English | NSFW | https://erisscans.com |
| Ero18x | English | NSFW | https://ero18x.com |
| Erofus | English | NSFW | https://www.erofus.com |
| Eva Scans | English | SAFE | https://evascans.net |
| Existential Comics | English | SAFE | https://existentialcomics.com |
| Extra Fabulous Comics | English | MIXED | https://www.extrafabulouscomics.com |
| EZmanga | English | SAFE | https://ezmanga.org |
| Fairies vs Tentacles | English | NSFW | https://eldrikdgt.com |
| Fanon | English | SAFE | https://www.fanon.co |
| Fastest Manga | English | SAFE | https://www.fastestmanga.com/en |
| Flame Comics | English | SAFE | https://flamecomics.xyz |
| Free Adult Comix | English | NSFW | https://freeadultcomix.com |
| Frieren Online | English | SAFE | https://www.frieren.online |
| Fropi | English | MIXED | https://fropi.net |
| FSI Comics | English | NSFW | https://fsicomics.com |
| Futapo | English | NSFW | https://futapo.com |
| GakaMangas | English | SAFE | https://gakamangas.com |
| GalaxyDegenScans | English | MIXED | https://gdscans.com |
| Gallery Epic | English | NSFW | https://galleryepic.com |
| GEDE Comix | English | NSFW | https://gedecomix.com |
| Gensura | English | NSFW | https://gensura.net |
| Genz Toons | English | SAFE | https://genztoons.net |
| GirlsTop | English | NSFW | https://en.girlstop.info |
| GlobalComix | English | MIXED | https://globalcomix.com |
| GoComics | English | SAFE | https://www.gocomics.com |
| Goda | English | SAFE | https://manhuascans.org |
| Gone with the Blastwave | English | SAFE | https://www.blastwave-comic.com |
| Gourmet Scans | English | MIXED | https://gourmetsupremacy.com |
| Grim Scans | English | SAFE | https://grimscans.com |
| Grrl Power Comic | English | SAFE | https://www.grrlpowercomic.com |
| Gunnerkrigg Court | English | SAFE | https://www.gunnerkrigg.com |
| Guya | English | SAFE | https://guya.cubari.moe |
| Hachirumi | English | MIXED | https://hachirumi.com |
| HariManga.co.uk | English | MIXED | https://www.harimanga.co.uk |
| HariManga.us.com | English | MIXED | https://www.harimanga.us.com |
| HD Porn Comics | English | NSFW | https://hdporncomics.com |
| Hentai Desi | English | NSFW | https://hentaidesi.com |
| Hentai.yoga | English | NSFW | https://hentai.yoga |
| Hentai1.io | English | NSFW | https://hentai1.io |
| Hentai18 | English | NSFW | https://hentai18.net |
| Hentai20 | English | NSFW | https://hentai20.io |
| Hentai20 (Unoriginal) | English | NSFW | https://hentai20.lol |
| Hentai20.ink (unoriginal) | English | NSFW | https://www.hentai20.ink |
| Hentai2Read | English | NSFW | https://hentai2read.com |
| Hentai4Free | English | NSFW | https://hentai4free.net |
| HentaiClap | English | NSFW | https://hentaiclap.com |
| HentaiDad | English | NSFW | https://hentaidad.com |
| HentaiDeck | English | NSFW | https://hentaideck.com |
| HentaiEnvy | English | NSFW | https://hentaienvy.com |
| HentaiEra | English | NSFW | https://hentaiera.com |
| HentaiFC | English | NSFW | https://hentaifc.com |
| HentaiForce | English | NSFW | https://hentaiforce.net |
| HentaiFox | English | NSFW | https://hentaifox.com |
| HentaiFull | English | NSFW | https://hentaifull.net |
| HentaiHand | English | NSFW | https://hentaihand.com |
| HentaiHere | English | NSFW | https://hentaihere.com |
| HentaiKisu | English | NSFW | https://hentaikisu.com |
| HentaiKun | English | NSFW | https://hentaikun.com |
| HentaiNexus | English | NSFW | https://hentainexus.com |
| HentaiPill | English | NSFW | https://hentaipill.com |
| HentaiRead | English | NSFW | https://hentairead.com |
| HentaiRead.io | English | NSFW | https://hentairead.io |
| HentaiRox | English | NSFW | https://hentairox.com |
| HentaiRun | English | NSFW | https://hentairun.com |
| HentaiTnT | English | NSFW | https://hentaitnt.net |
| HentaiXComic | English | NSFW | https://hentaixcomic.com |
| HentaiXDickgirl | English | NSFW | https://hentaixdickgirl.com |
| HentaiXYuri | English | NSFW | https://hentaixyuri.com |
| HentaiZap | English | NSFW | https://hentaizap.com |
| Hentara | English | NSFW | https://hentara.com |
| Hiperdex | English | MIXED | https://hiperdex.tv |
| Hitomi | English | NSFW | https://hitomi.la |
| Hive Scans | English | SAFE | https://hivetoons.org |
| Hiveworks Comics | English | SAFE | https://hiveworkscomics.com |
| HM2D | English | NSFW | https://doujindistrict.com |
| HOLONOMETRIA | English | SAFE | https://holoearth.com |
| Honeytoon | English | MIXED | https://honeytoon.com |
| Honkai Impact 3rd | English | SAFE | https://manga.honkaiimpact3.com |
| HotComics | English | NSFW | https://hotcomics.io |
| Hunlight Comics | English | MIXED | https://hunlightcomics.com |
| Hyakuro Translations | English | MIXED | https://hyakuro.net |
| HYPERCOMIC | English | SAFE | https://play.hypercomic.io |
| I Roved Out | English | NSFW | https://www.irovedout.com |
| ILikeComix | English | NSFW | https://ilikecomix.com |
| IMHentai | English | NSFW | https://imhentai.xxx |
| Infinite-Scan | English | SAFE | https://www.infinite-scan.com |
| InfinityScans | English | MIXED | https://infinityscans.org |
| Inkora | English | MIXED | https://inkora.spacely.tech |
| INKR | English | MIXED | https://comics.inkr.com |
| Inkwell | English | MIXED | https://inkwelt.xyz |
| Iro Manga | English | SAFE | https://iromanga.com |
| J-Novel | English | SAFE | https://j-novel.club |
| Jago Dibuja | English | SAFE | https://jagodibuja.com |
| K Manga | English | SAFE | https://kmanga.kodansha.com |
| Kaiji Manga Online | English | SAFE | https://w9.kaijimanga.com |
| Kaizen Scan | English | NSFW | https://kaizenscan.com |
| KaliScan.org (unoriginal) | English | MIXED | https://kaliscan.org |
| KaliScans.org (unoriginal) | English | MIXED | https://kaliscans.org |
| Kappa Beast | English | MIXED | https://kappabeast.com |
| Karh Scans | English | SAFE | https://karh.org |
| Kayn Scans | English | SAFE | https://kaynscans.com |
| Keenspot TwoKinds | English | SAFE | https://twokinds.keenspot.com |
| Kemono Café | English | MIXED | https://kemono.cafe |
| Ken Scans | English | SAFE | https://kencomics.com |
| Kensscan | English | MIXED | https://kensscan.com |
| KeroScans | English | MIXED | https://keroscans.net |
| Kewn Scans | English | SAFE | https://kewnscans.org |
| KillSixBillionDemons | English | SAFE | https://killsixbilliondemons.com |
| King of Shojo | English | MIXED | https://kingofshojo.com |
| KingComiX | English | NSFW | https://kingcomix.com |
| Kissmanga.in | English | MIXED | https://kissmanga.in |
| Kitsune Dawn | English | MIXED | https://kitsunedawn.com |
| Kodansha | English | MIXED | https://kodansha.us |
| KokoMangas | English | MIXED | https://kokomangas.com |
| Komix | English | MIXED | https://komix.to |
| Kotokotek | English | NSFW | https://kotokotek.wixsite.com |
| KSGroupScans | English | MIXED | https://ksgroupscans.com |
| Kun Manga Online | English | MIXED | https://www.kunmanga.online |
| KunManga.co.uk | English | MIXED | https://www.kunmanga.co.uk |
| KuraManga | English | MIXED | https://kuramanga.com |
| Lagoon Scans | English | SAFE | https://lagoonscans.net |
| Lazy Monki Scans | English | MIXED | https://lazy-monki-scans.netlify.app |
| League of Legends | English | SAFE | https://universe.leagueoflegends.com/en_us/comic |
| Lector Hentai | English | NSFW | https://lectorhentai.com |
| Leslie&Victims | English | SAFE | https://leslie-victims.pages.dev |
| Lezhin Comics | English | MIXED | https://www.lezhinus.com |
| Lgbtics | English | NSFW | https://lgbtics.com |
| LGBToon | English | NSFW | https://lgbtoon.com |
| LHTranslation | English | SAFE | https://lhtranslation.net |
| LikeMangas (unoriginal) | English | MIXED | https://likemangas.org |
| Lily Manga | English | MIXED | https://lilymanga.net |
| LinkManga | English | MIXED | https://linkmanga.com |
| Loading Artist | English | SAFE | https://loadingartist.com |
| LoLoBun | English | SAFE | https://www.lolobun.com |
| Lovesjane Scans | English | SAFE | https://lovesjane.site |
| Lua Scans | English | SAFE | https://luacomic.org |
| Luminare Translations | English | SAFE | https://luminaretranslations.com |
| Luna Toons | English | NSFW | https://lunatoons.net |
| Lunar Manga | English | MIXED | https://lunarx.cz |
| Luscious | English | NSFW | https://www.luscious.net |
| LuxManga | English | SAFE | https://luxmanhwa.com |
| Madara Scans | English | SAFE | https://madarascans.net |
| MadaraDex | English | MIXED | https://madaradex.org |
| Madokami | English | SAFE | https://manga.madokami.al |
| Magical Translators | English | SAFE | https://mahoushoujobu.com |
| Magus Manga | English | SAFE | https://magustoon.org |
| Mahouirexnohentaikarte | English | NSFW | https://mahouirexnohentaikarte.com |
| Manga 18x | English | NSFW | https://manga18x.net |
| Manga Ball | English | MIXED | https://mangaball.net |
| Manga Club | English | SAFE | https://www.mangaclub.net |
| Manga Dass | English | MIXED | https://mangadass.com |
| Manga Demon | English | SAFE | https://demonicscans.org |
| Manga District | English | MIXED | https://mangadistrict.com |
| Manga Drama | English | NSFW | https://mangadrama.com |
| Manga Eclipse | English | SAFE | https://mangaeclipse.com |
| Manga Lotus (unoriginal) | English | NSFW | https://mangalotus.com |
| Manga Million | English | SAFE | https://mangamillion.shueisha.co.jp |
| Manga MTL | English | MIXED | https://mtlmanga.org |
| Manga Multi | English | SAFE | https://www.mangamulti.com |
| Manga Omega | English | SAFE | https://mangaomega.com |
| MANGA Plus by SHUEISHA | English | SAFE | https://mangaplus.shueisha.co.jp |
| MANGA Plus Creators by SHUEISHA | English | SAFE | https://mangaplus-creators.jp |
| MANGA Plus TV (unoriginal) | English | MIXED | https://mangaplus.shueisha.tv |
| Manga Trend | English | SAFE | https://mangatrend.org |
| Manga UP! | English | SAFE | https://global.manga-up.com |
| Manga-Bay | English | MIXED | https://manga-bay.biz |
| Manga.uno | English | MIXED | https://manga.uno |
| Manga18.Club | English | NSFW | https://manga18.club |
| Manga18.me | English | NSFW | https://manga18.me |
| Manga18Free | English | NSFW | https://manga18free.com |
| Manga18fx | English | NSFW | https://manga18fx.com |
| Mangabat | English | MIXED | https://www.mangabats.com |
| MangaBlaze | English | MIXED | https://mangablaze.com |
| MangaBolt | English | SAFE | https://mangabolt.com |
| MangaCherri | English | SAFE | https://mangacherri.com |
| Mangack | English | SAFE | https://mangack.com |
| MangaCloud | English | SAFE | https://mangacloud.org |
| MangaDE | English | MIXED | https://mangade.io |
| MangaDNA | English | MIXED | https://mangadna.com |
| MangaDot | English | MIXED | https://mangadot.to |
| MangaFast | English | NSFW | https://mangafast.to |
| MangaFire | English | MIXED | https://mangafire.to |
| Mangaforfree.com | English | NSFW | https://mangaforfree.com |
| MangaForFree.net | English | NSFW | https://mangaforfree.net |
| MangaFox | English | MIXED | https://fanfox.net |
| MangaFox.fun | English | MIXED | https://mangafox.fun |
| Mangafreak | English | MIXED | https://ww3.mangafreak.me |
| MangaGeko | English | MIXED | https://www.mgeko.cc |
| MangaGG | English | MIXED | https://mangagg.com |
| Mangago | English | MIXED | https://www.mangago.me |
| Mangahere | English | MIXED | https://www.mangahere.cc |
| MangaHere.onl | English | MIXED | https://mangahere.onl |
| MangaHome | English | MIXED | https://www.mangahome.com |
| MangaHub | English | MIXED | https://mangahub.io |
| MangaK | English | MIXED | https://mangak.io |
| Mangakakalot | English | MIXED | https://www.mangagoku.com |
| Mangakakalot.fun | English | MIXED | https://mangakakalot.fun |
| MangaKatana | English | MIXED | https://mangakatana.com |
| MangaLix | English | MIXED | https://mangalix.com |
| MangaMachina | English | MIXED | https://mangamachina.com |
| MangaManiacs | English | NSFW | https://mangamaniacs.org |
| MangaMelon | English | MIXED | https://mangamelon.com |
| MangaMikan (unoriginal) | English | SAFE | https://mangamikan.com |
| Mangamo | English | SAFE | https://www.mangamo.com |
| Manganato | English | MIXED | https://www.saiyanmanga.com |
| MangaNel | English | MIXED | https://manganel.me |
| MangaNow | English | MIXED | https://manganow.to |
| MangaOnline.fun | English | MIXED | https://mangaonline.fun |
| MangaOwl.io (unoriginal) | English | MIXED | https://mangaowl.io |
| MangaPanda.onl | English | MIXED | https://mangapanda.onl |
| MangaPark.tv (unoriginal) | English | NSFW | https://mangapark.tv |
| MangaPill | English | MIXED | https://mangapill.com |
| MangaPlaza | English | MIXED | https://mangaplaza.com |
| MangaRead.org | English | MIXED | https://www.mangaread.org |
| MangaReader.site | English | MIXED | https://mangareader.site |
| Mangastash | English | MIXED | https://mangastash.org |
| Mangasushi | English | SAFE | https://mangasushi.org |
| MangaTaro | English | MIXED | https://mangataro.org |
| Mangatellers | English | SAFE | https://reader.mangatellers.gr |
| MangaToday | English | MIXED | https://mangatoday.fun |
| MangaToon (Limited) | English | SAFE | https://mangatoon.mobi |
| Mangatown | English | MIXED | https://www.mangatown.com |
| MangaYi | English | SAFE | https://mangayi.com |
| Mango | English | SAFE | https://127.0.0.1:9000 |
| Manhua Plus | English | SAFE | https://manhuaplus.com |
| ManhuaHot | English | SAFE | https://manhuahot.com |
| Manhuanext | English | SAFE | https://manhuanext.com |
| ManhuaPlus (Unoriginal) | English | SAFE | https://manhuaplus.org |
| ManhuaPlus.top | English | SAFE | https://manhuaplus.top |
| Manhuarm | English | MIXED | https://manhuarmtl.com |
| ManhuaTop | English | MIXED | https://manhuatop.org |
| ManhuaUS (Unoriginal) | English | SAFE | https://manhuaus.club |
| Manhwa Comics | English | NSFW | https://manhwacomics.com |
| Manhwa Reads | English | MIXED | https://manhwareads.com |
| Manhwa Toon | English | MIXED | https://www.manhwatoon.com |
| Manhwa Toons | English | MIXED | https://www.manhwatoons.com |
| Manhwa18 | English | NSFW | https://manhwa18.com |
| Manhwa18.cc | English | NSFW | https://manhwa18.cc |
| Manhwa18.Net | English | NSFW | https://manhwa18.net |
| Manhwa18.today | English | NSFW | https://www.manhwa18.today |
| Manhwa18Dash | English | NSFW | https://manhwa18dash.com |
| Manhwa18TX | English | MIXED | https://manhwa18tx.com |
| Manhwa210 | English | NSFW | https://manhwa210.com |
| Manhwa68 | English | NSFW | https://manhwa68.com |
| ManhwaBuddy | English | MIXED | https://manhwabuddy.com |
| ManhwaClub.net | English | NSFW | https://manhwaclub.net |
| Manhwaddict | English | MIXED | https://manhwaddict.com |
| ManhwaDen | English | NSFW | https://www.manhwaden.com |
| ManhwaFan | English | MIXED | https://www.manhwafan.com |
| ManhwaGalaxy | English | MIXED | https://manhwagalaxy.com |
| ManhwaH | English | NSFW | https://manhwah.com |
| ManhwaHub.to | English | NSFW | https://manhwahub.to |
| Manhwalike | English | NSFW | https://manhwato.com |
| ManhwaOnline | English | MIXED | https://manhwaonline.org |
| ManhwaRead | English | MIXED | https://manhwaread.com |
| Manhwatop | English | MIXED | https://manhwatop.com |
| ManhwaUS | English | NSFW | https://manhwaus.net |
| ManhwaX (unoriginal) | English | NSFW | https://manhwax.pro |
| ManhwaZ | English | MIXED | https://manhwaz.cc |
| ManhwaZone | English | MIXED | https://manhwazone.com |
| Manta | English | MIXED | https://manta.net/en |
| MayoTune | English | SAFE | https://mayochuu.xyz |
| Megatokyo | English | SAFE | https://megatokyo.com |
| Mehgazone | English | NSFW | https://mehgazone.com |
| MeiToon | English | SAFE | https://meitoon.org |
| Mgread.io | English | MIXED | https://mgread.io |
| Milftoon | English | NSFW | https://milftoon.xxx |
| Mist Scans | English | MIXED | https://mistscans.to |
| MLBB Lore Comics | English | SAFE | https://play.mobilelegends.com |
| Monochrome Custom | English | SAFE | https://monochromecms.netlify.app |
| Monochrome Scans | English | SAFE | https://manga.d34d.one |
| Multporn | English | NSFW | https://multporn.net |
| MurimScan | English | MIXED | https://www.murimscans.site |
| MyAdultComics | English | NSFW | https://myadultcomics.com |
| MyHentaiComics | English | NSFW | https://myhentaicomics.com |
| MyHentaiGallery | English | NSFW | https://myhentaigallery.com |
| MyMangaList | English | MIXED | https://www5.mymangalist.org |
| MyReadingComic | English | NSFW | https://myreadingcomic.com |
| MyReadingManga | English | NSFW | https://myreadingmanga.info |
| Myth Toons | English | NSFW | https://mythtoons.org |
| NamiComi | English | SAFE | https://namicomi.com |
| Neon Ichiban | English | MIXED | https://neonichiban.com |
| NexComic | English | MIXED | https://nexcomic.com |
| NHentai | English | NSFW | https://nhentai.net |
| nHentai.com (unoriginal) | English | NSFW | https://nhentai.com |
| NHentai.to | English | NSFW | https://nhentai.to |
| NHentai.website | English | NSFW | https://nhentai.website |
| NHentai.xxx | English | NSFW | https://nhentai.xxx |
| Niadd | English | MIXED | https://www.niadd.com |
| NineHentai | English | NSFW | https://9hentai.so |
| Ninko Comics | English | SAFE | https://ninkocomics.com |
| Nortverse | English | NSFW | https://nortverse.com |
| Novatoon | English | SAFE | https://novatoon.com |
| NovelCool | English | MIXED | https://www.novelcool.com |
| NovelCrow | English | NSFW | https://novelcrow.com |
| NovelDex | English | NSFW | https://noveldex.io |
| Nuvia Toon | English | SAFE | https://nuviatoon.org |
| Nux Scans | English | SAFE | https://nuxscans-comics.blogspot.com |
| Nyanu Kafe | English | SAFE | https://nyanukafe.com |
| Nyrax Manga | English | SAFE | https://nyraxmanga.com |
| Nyx Scans | English | SAFE | https://nyxscans.com |
| O Translations | English | SAFE | https://otl.moe |
| OceComic | English | MIXED | https://ocecomic.com |
| OctopusManga | English | NSFW | https://octopusmanga.com |
| Oglaf | English | NSFW | https://www.oglaf.com |
| Oh Joy Sex Toy | English | NSFW | https://www.ohjoysextoy.com |
| Omega Scans | English | NSFW | https://omegascans.org |
| Omoi | English | MIXED | https://www.omoi.com |
| One Piece Fans | English | SAFE | https://one-piece-fans2.com |
| One Punch Man Online | English | SAFE | https://w21.1punchman.com |
| OneManga.info | English | MIXED | https://onemanga.info |
| OniSaga | English | MIXED | https://onisaga.com |
| Only The Best Hentai | English | NSFW | https://onlythebesthentai.com |
| Oppai Stream | English | MIXED | https://read.oppai.stream |
| Orchisasia | English | NSFW | https://www.orchisasia.org |
| Orion Scans | English | SAFE | https://orion-scans.com |
| OriYami | English | SAFE | https://oriyami.com |
| PALScans | English | SAFE | https://palscans.org |
| PandaChaika | English | NSFW | https://panda.chaika.moe |
| Paradise Scans | English | NSFW | https://paradisescans.com |
| Paritehaber | English | NSFW | https://www.paritehaber.com |
| Patch Friday | English | SAFE | https://patchfriday.com |
| Petrotechsociety | English | NSFW | https://www.petrotechsociety.org |
| Philia Scans | English | SAFE | https://philiascans.org |
| Pixiv | English | MIXED | https://www.pixiv.net |
| Plumics | English | SAFE | https://plumics.com |
| PornComix | English | NSFW | https://bestporncomix.com |
| Pornhwa.me | English | NSFW | https://pornhwa.me |
| Pornhwa.pro | English | NSFW | https://pornhwa.pro |
| Pornhwa18 | English | NSFW | https://pornhwa18.com |
| PornhwaDB Reader | English | NSFW | https://pornhwareader.com |
| Pornhwaz | English | NSFW | https://www.pornhwaz.com |
| PornPics | English | NSFW | https://www.pornpics.com |
| Pururin | English | NSFW | https://pururin.me |
| QiScans | English | SAFE | https://qimanga.com |
| Qtoon (unoriginal) | English | MIXED | https://qtoon.org |
| Questionable Content | English | SAFE | https://www.questionablecontent.net |
| Rackus | English | SAFE | https://rackusreads.com |
| Rage Scans | English | SAFE | https://ragescans.com |
| Randowiz | English | SAFE | https://randowis.com |
| Raven Scans | English | MIXED | https://ravenscans.org |
| Read Attack on Titan Shingeki no Kyojin Manga | English | SAFE | https://ww13.readsnk.com |
| Read Berserk Manga | English | SAFE | https://readberserk.com |
| Read Black Clover Manga Online | English | SAFE | https://readblackclover.com |
| Read Bleach Manga Online | English | SAFE | https://ww8.readbleachmanga.com |
| Read Blue Lock Manga Online | English | SAFE | https://ww3.bluelockread.com |
| Read Chainsaw Man Manga Online | English | NSFW | https://ww7.readchainsawman.com |
| Read Comics Online | English | SAFE | https://readcomicsonline.ru |
| Read Fairy Tail & Edens Zero Manga Online | English | SAFE | https://ww9.readfairytail.com |
| Read Horimiya Online | English | SAFE | https://read-horimiya.online |
| Read Ichi the Witch Manga Online | English | SAFE | https://ww2.readichithewitch.com |
| Read Jujutsu Kaisen Manga Online | English | SAFE | https://ww7.readjujutsukaisen.com |
| Read Kagurabachi Manga Online | English | SAFE | https://ww2.readkagurabachimanga.com |
| Read Kingdom Manga Online | English | SAFE | https://ww6.readkingdom.com |
| Read Maid Sama Manga Online | English | SAFE | https://w14.maid-sama.com |
| Read Nanatsu no Taizai 7 Deadly Sins Manga Online | English | SAFE | https://ww8.read7deadlysins.com |
| Read One Piece Manga Online | English | SAFE | https://ww13.readonepiece.com |
| Read One-Punch Man Manga Online | English | SAFE | https://ww7.readopm.com |
| Read Sakamoto Days Manga Online | English | SAFE | https://ww3.readsakadays.com |
| Read Solo Leveling Manga Manhwa Online | English | SAFE | https://ww5.readsololeveling.org |
| Read The Beginning After The End Manga Online | English | SAFE | https://w22.thebeginningaftertheendmanga.com |
| Read The Exiled Heavy Knight Manga Online | English | SAFE | https://w4.theexiledheavyknight.com |
| Read Tokyo Ghoul Re & Tokyo Ghoul Manga Online | English | SAFE | https://ww12.tokyoghoulre.com |
| Read Vagabond Manga | English | SAFE | https://readbagabondo.com |
| ReadComicsOnline.lol | English | SAFE | https://readcomicsonline.lol |
| ReadManga18 | English | NSFW | https://readmanga18.com |
| Real Life Comics | English | SAFE | https://reallifecomics.com |
| ReiManga | English | MIXED | https://reimanga.net |
| Reinbach Art | English | NSFW | https://reinbachart.com |
| Renascans | English | SAFE | https://renascans.net |
| Revival Scans | English | NSFW | https://www.revivalscans.com |
| Rinko Comics | English | SAFE | https://rinkocomics.com |
| RitharScans | English | SAFE | https://ritharscans.com |
| RokariComics | English | SAFE | https://rokaricomics.com |
| Rolia Scan | English | MIXED | https://roliascan.com |
| Rose Squad Scans | English | NSFW | https://rosesquadscans.aishiteru.org |
| Ruby Comics | English | NSFW | https://rubycomics.net |
| Rule34Comic | English | NSFW | https://rule34comic.party |
| RuriDragon Manga Online | English | SAFE | https://w2.ruridragon.com |
| S2Manga | English | MIXED | https://s2read.com |
| Sabrina Online | English | SAFE | https://www.sabrina-online.com |
| SACACHISPA | English | MIXED | https://sacachispa.site |
| Sana Scans | English | SAFE | https://sanascans.com |
| Sandra and Woo | English | SAFE | https://www.sandraandwoo.com |
| Saturday Morning Breakfast Comics | English | SAFE | https://smbc-comics.com |
| Say Comics | English | MIXED | https://saycomic.com |
| SayManhwa | English | MIXED | https://saymanhwa.net |
| Schale Scans | English | MIXED | https://www.schalescans.com |
| Schlock Mercenary | English | SAFE | https://www.schlockmercenary.com |
| Scythe Scans | English | SAFE | https://scythescans.com |
| Seinagi | English | MIXED | https://reader.seinagi.org.es |
| SeraphicDeviltry | English | NSFW | https://seraphic-deviltry.com |
| Setsu Scans | English | SAFE | https://setsuscans.com |
| SexKomix2 | English | NSFW | https://sexkomix2.com |
| SilentQuill | English | MIXED | https://silentquill.net |
| Simply Hentai | English | NSFW | https://www.simply-hentai.com |
| Siren Scans | English | SAFE | https://sirenscans.net |
| Sleepy Translations | English | SAFE | https://sleepytranslations.com |
| Snafu Comics | English | SAFE | https://www.snafu-comics.com |
| Solar and Sundry | English | SAFE | https://sas-api.fly.dev |
| Spider Scans | English | MIXED | https://spiderscans.xyz |
| SpyFakku | English | NSFW | https://hentalk.pw |
| StoneScape | English | SAFE | https://stonescape.xyz |
| Sunshine Butterfly Scans | English | NSFW | https://wings.sbs |
| SUPER MEGA | English | SAFE | https://www.supermegacomics.com |
| Swarm | English | MIXED | https://swarm.ws |
| SwordMangas | English | SAFE | https://swordmangas.com |
| Swords Comic | English | SAFE | https://swordscomic.com |
| Tailspace | English | NSFW | https://tailspace.com |
| Tapas | English | MIXED | https://tapas.io |
| Tappytoon | English | MIXED | https://www.tappytoon.com/en |
| TCB Scans | English | SAFE | https://tcbonepiecechapters.com |
| Team Shadowi | English | MIXED | https://www.teamshadowi.org |
| Temple Scan | English | NSFW | https://templecomic.com |
| The Blank | English | NSFW | https://theblank.net |
| The Draw Play | English | SAFE | https://www.thedrawplay.com |
| The Duck Webcomics | English | MIXED | https://www.theduckwebcomics.com |
| The Far Side | English | SAFE | https://www.thefarside.com |
| The Girl from Random Chatting Manga Online | English | SAFE | https://thegirlfromrandomchatting.com |
| The Hentai | English | NSFW | https://en.thehentai.net |
| The Interpretation of Shadows | English | SAFE | https://tioscomic.com |
| The Library of Ohara | English | SAFE | https://thelibraryofohara.com |
| The Order Of The Stick (OOTS) | English | SAFE | https://www.giantitp.com |
| The Property of Hate | English | SAFE | https://jolleycomics.com |
| The Wandering Inn | English | SAFE | https://webcomic.wanderinginn.com |
| Thunder Scans | English | SAFE | https://en-thunderscans.com |
| Tidal Scans | English | MIXED | https://tidalscans.com |
| TimelessToons | English | MIXED | https://timelesstoons.net |
| Tinyview | English | MIXED | https://tinyview.com |
| Toomics | English | NSFW | https://global.toomics.com |
| Toon Hub | English | MIXED | https://toon-hub.com |
| Toondex | English | NSFW | https://toondex.xyz |
| ToonGod | English | MIXED | https://www.toongod.org |
| ToonGod (Unoriginal) | English | MIXED | https://toongod.cc |
| ToonGrab | English | SAFE | https://toongrab.com |
| ToonHey | English | NSFW | https://toonhey.net |
| Toonily | English | MIXED | https://toonily.com |
| Toonizy | English | MIXED | https://toonizy.com |
| Toonkotsu | English | MIXED | https://toonkotsu.com |
| ToonLook | English | NSFW | https://toonlook.com |
| ToonSpace | English | NSFW | https://toon.space |
| Toonsutra | English | SAFE | https://www.toonsutra.com |
| ToonTop | English | NSFW | https://toontop.io |
| Top Manhua | English | MIXED | https://mangatop.org |
| TopManga | English | MIXED | https://topmanga.world |
| TopManhua.fan | English | MIXED | https://www.topmanhua.fan |
| Toptoon | English | NSFW | https://global.toptoon.com |
| Tower Of God Manga Online | English | SAFE | https://w85.thetowerofgod.com |
| Transfusions | English | NSFW | https://transfusionscomic.com |
| TritiniaScans | English | SAFE | https://tritinia.org |
| Tsuki Comics | English | SAFE | https://tsukicomics.com |
| Uncensored Manga | English | NSFW | https://uncensoredmanga.com |
| Valir Scans | English | SAFE | https://valirscans.org |
| vgperson | English | SAFE | https://vgperson.com |
| Vinnie Veritas - CCC | English | SAFE | https://ccc.vinnieveritas.com |
| Violet Scans | English | SAFE | https://violetmanga.com |
| Vision Haze | English | SAFE | https://www.visionhaze.com |
| Vixen Logic | English | NSFW | https://www.vixenlogic.com |
| VIZ Manga | English | SAFE | https://www.viz.com |
| VIZ Shonen Jump | English | SAFE | https://www.viz.com |
| Vortex Scans | English | SAFE | https://vortexscans.org |
| VoyceMe | English | SAFE | https://www.voyce.me |
| VyvyManga | English | MIXED | https://mangavyvy.net |
| W Porn Comics | English | NSFW | https://wporncomics.com |
| War For Rayuba | English | SAFE | https://xrabohrok.github.io/WarMap/# |
| Webcomics | English | SAFE | https://webcomicsapp.com |
| Webdex Scans | English | SAFE | https://webdexscans.com |
| Webnex | English | MIXED | https://webnex.cc |
| WebNovel | English | SAFE | https://www.webnovel.com |
| Webtoon Hentai (unoriginal) | English | NSFW | https://webtoonhentai.org |
| WebtoonLib | English | MIXED | https://webtoonlib.to |
| Webtoons.com | English | SAFE | https://www.webtoons.com |
| WebtoonScan | English | NSFW | https://webtoonscan.org |
| WebtoonXYZ | English | MIXED | https://www.webtoon.xyz |
| Weeb Central | English | MIXED | https://weebcentral.com |
| Wildtoon | English | NSFW | https://wildtoon.com |
| Writer Scans | English | SAFE | https://writerscans.com |
| XCOMIC | English | MIXED | https://xcomic.me |
| xkcd | English | SAFE | https://xkcd.com |
| XlecX | English | NSFW | https://xlecx.one |
| XoManga | English | MIXED | https://www.xomanga.site |
| XOXO Comics | English | SAFE | https://xoxocomic.com |
| XYZ Comics | English | NSFW | https://xyzcomics.com |
| YakshaComics | English | SAFE | https://yakshacomics.com |
| Yaoi Manga Online | English | NSFW | https://yaoimangaonline.com |
| Yaoi.me | English | NSFW | https://yaoi.me |
| Yaoihub | English | NSFW | https://yaoihub.me |
| YaoiScan | English | MIXED | https://yaoiscan.com |
| YaoiScan (Unoriginal) | English | MIXED | https://yaoiscan.me |
| Yiff Comics (unoriginal) | English | NSFW | https://yiff-comics.com |
| YSK Comics | English | SAFE | https://www.ysk-comics.com |
| Yurivan | English | MIXED | https://www.yurivan.com |
| Zazamanga | English | MIXED | https://www.zazamanga.com |
| ZinManga.art | English | MIXED | https://www.zinmanga.art |
| Zinmanga.net | English | MIXED | https://www.zinmanga.net |
| ZipComic | English | SAFE | https://www.zipcomic.com |
| 小黄书 | English | NSFW | https://en.xchina.co |

## All languages (28 Dec 2026)

2298 more sources in 150 languages added at owner order (semua bahasa; paid sources kept) from the Keiyoushi catalog, on the shared generic multi-theme engine, each own APK + site icon, host-locked to TachiRust. Counts: es 223, ja 221, pt-BR 176, tr 132, all 131, fr 128, zh 125, vi 112, ar 92, th 86, ko 75, ru 73, it 53, de 49, id 37, pt 25, uk 25, pl 21, hu 17, cs 17, zh-Hant 17, hi 14, nl 13, bg 13, zh-Hans 13, ca 12, es-419 12, da 11, el 11, fi 10, he 10, ro 10, other 9, jv 8, ceb 8, bn 8, fil 8, ms 8, sr 8, sv 8, la 8, eo 7, fa 7, no 7, ta 7, mn 7, sk 7, et 6, lt 6, my 6, ga 5, eu 5, hr 5, sq 5, sl 5, tl 5, is 5, ml 5, ne 5, be 5, ka 5, te 5, ur 4, kn 4, af 4, gu 4, mr 4, az 3, cv 3, kk 3, uz 3, km 3, zu 3, gl 3, lv 3, si 3, am 2, gn 2, hy 2, ig 2, lb 2, lo 2, mg 2, mi 2, mk 2, mt 2, ny 2, sd 2, sm 2, sn 2, sw 2, yo 2, zh-tw 2, mo 2, sh 2, ss 2, co 1, br 1, vec 1, lmo 1, zh-TW 1, ko-KR 1, es-MX 1, zh-CN 1, es-AR 1, zh-HK 1, as 1, bho 1, bo 1, cnr 1, cy 1, doi 1, dv 1, ee 1, haw 1, hmn 1, ilo 1, kok 1, lg 1, ln 1, lus 1, mai 1, mni 1, mww 1, nso 1, or 1, pa 1, qu 1, ro-MD 1, rw 1, sa 1, ts 1, xh 1, yi 1, tk 1, to 1, ti 1, tg 1, so 1, st 1, rm 1, ps 1, ky 1, ku 1, ha 1, ht 1, fo 1, bs 1, ab 1, none 1.

| Source | Language | Content | Site |
|---|---|---|---|
| MangaDot | ab | MIXED | https://mangadot.to |
| Manga Million | af | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | af | MIXED | https://mangadex.org |
| MangaDot | af | MIXED | https://mangadot.to |
| XCOMIC | af | MIXED | https://xcomic.me |
| 3Hentai | all | NSFW | https://3hentai.net |
| 4KHD | all | NSFW | https://www.4khd.com |
| Ahri Gallery | all | NSFW | https://ahri-gallery.com |
| Airibox | all | NSFW | https://airibox.top |
| Akuma | all | NSFW | https://akuma.moe |
| AllPornComics.co | all | NSFW | https://allporncomics.co |
| AsmHentai | all | NSFW | https://asmhentai.com |
| BaoBua | all | NSFW | https://baobua.net |
| Bara Manga Online | all | NSFW | https://baramangaonline.com |
| BookOrbit | all | SAFE | https://127.0.0.1:3000 |
| Buon Dua | all | NSFW | https://buondua.com |
| Cin.blue | all | NSFW | https://cin.blue |
| Comic Fury | all | MIXED | https://comicfury.com |
| Comic Growl | all | SAFE | https://comic-growl.com |
| Comick (Unoriginal) | all | MIXED | https://comick.live |
| Coomer | all | NSFW | https://coomer.st |
| CosplayRule34 | all | NSFW | https://cosplayrule34.com |
| CosplayTele | all | NSFW | https://cosplaytele.com |
| Cubari | all | SAFE | https://cubari.moe |
| Danbooru | all | NSFW | https://danbooru.donmai.us |
| DB New Hope | all | SAFE | https://dbnewhope.com |
| DeviantArt | all | MIXED | https://www.deviantart.com |
| DouDouDoujin | all | MIXED | https://doudoudoujin.com |
| Doujiva | all | NSFW | https://doujiva.com |
| e621 | all | NSFW | https://e621.net |
| Elite Babes | all | NSFW | https://www.elitebabes.com |
| Everia.club | all | NSFW | https://everia.club |
| EveriaClub (unoriginal) | all | NSFW | https://www.everiaclub.com |
| Femjoy Hunter | all | NSFW | https://www.femjoyhunter.com |
| FoamGirl | all | NSFW | https://foamgirl.net |
| FTV Hunter | all | NSFW | https://www.ftvhunter.com |
| Gaoqingpao | all | NSFW | https://www.gaoqingpao.com |
| Gelbooru | all | NSFW | https://gelbooru.com |
| Google Drive | all | MIXED | https://drive.google.com |
| Grabber Zone | all | SAFE | https://grabber.zone |
| Hentai Cosplay | all | NSFW | https://hentai-cosplay-xxx.com |
| Hentai Image | all | NSFW | https://hentai-img.com |
| Hentai.name | all | NSFW | https://www.hentai.name |
| Hentai20.ink (unoriginal) | all | NSFW | https://www.hentai20.ink |
| HentaiClap | all | NSFW | https://hentaiclap.com |
| HentaiEnvy | all | NSFW | https://hentaienvy.com |
| HentaiEra | all | NSFW | https://hentaiera.com |
| HentaiFox | all | NSFW | https://hentaifox.com |
| HentaiHand | all | NSFW | https://hentaihand.com |
| HentaiLoop | all | NSFW | https://hentailoop.com |
| HentaiPaw | all | NSFW | https://hentaipaw.com |
| HentaiRox | all | NSFW | https://hentairox.com |
| HentaiRun | all | NSFW | https://hentairun.com |
| HentaiZap | all | NSFW | https://hentaizap.com |
| History of Hyrule | all | MIXED | https://historyofhyrule.com |
| Hitomi | all | NSFW | https://hitomi.la |
| HNI-Scantrad | all | SAFE | https://hni-scantrad.net |
| Hotleak | all | NSFW | https://hotleak.vip |
| I Think I Like You | all | MIXED | https://ithinkilikeyou.net |
| IMHentai | all | NSFW | https://imhentai.xxx |
| IndianManga | all | MIXED | https://indianmanga.com |
| Internet Archive | all | MIXED | https://archive.org |
| Jellyfin | all | SAFE | https://127.0.0.1:8096 |
| JJCOS | all | NSFW | https://jjcos.com |
| Joymii Hub | all | NSFW | https://www.joymiihub.com |
| Junmeitu | all | NSFW | https://meijuntu.com |
| Kemono | all | NSFW | https://kemono.cr |
| Kiutaku | all | NSFW | https://kiutaku.com |
| Koakuma | all | NSFW | https://koakuma.moe |
| Kodoku Studio | all | MIXED | https://kodokustudio.com |
| Komga | all | SAFE | https://127.0.0.1:25600 |
| Komga (2) | all | SAFE | https://127.0.0.1:25600 |
| Komga (3) | all | SAFE | https://127.0.0.1:25600 |
| Kusowanka | all | NSFW | https://kusowanka.com |
| LANraragi (1) | all | SAFE | https://127.0.0.1:3000 |
| LANraragi (2) | all | SAFE | https://127.0.0.1:3000 |
| Lemoon | all | MIXED | https://lemoon.io |
| Lunar Manga | all | MIXED | https://lunarx.cz |
| Luscious | all | NSFW | https://www.luscious.net |
| Manga Lotus (unoriginal) | all | NSFW | https://mangalotus.com |
| Manga18.me | all | NSFW | https://manga18.me |
| Manga18fx | all | NSFW | https://manga18fx.com |
| MangaCrazy | all | NSFW | https://mangacrazy.net |
| MangaDex | all | MIXED | https://mangadex.org |
| MangaDNA | all | MIXED | https://mangadna.com |
| MangaDraft | all | SAFE | https://www.mangadraft.com |
| MangaForFree.net | all | NSFW | https://mangaforfree.net |
| Manhwa-raw | all | NSFW | https://manhwa-raw.com |
| Manhwa18.cc | all | NSFW | https://manhwa18.cc |
| Metart Hunter | all | NSFW | https://www.metarthunter.com |
| MissKon | all | NSFW | https://misskon.com |
| Mitaku | all | NSFW | https://mitaku.net |
| Naisho | all | NSFW | https://naisho.moe |
| NakedPics | all | NSFW | https://hotnakedwomen.com |
| Network Share | all | SAFE | https://127.0.0.1 |
| Network Share (2) | all | SAFE | https://127.0.0.1 |
| Network Share (3) | all | SAFE | https://127.0.0.1 |
| NHentai | all | NSFW | https://nhentai.net |
| nHentai Yaoi | all | NSFW | https://nhentaiyaoi.com |
| nHentai.com (unoriginal) | all | NSFW | https://nhentai.com |
| NHentai.to | all | NSFW | https://nhentai.to |
| NHentai.xxx | all | NSFW | https://nhentai.xxx |
| NSFWalbum | all | NSFW | https://nsfwalbum.com |
| OniSaga | all | MIXED | https://onisaga.com |
| OnlyHaven | all | NSFW | https://cum.st |
| OSOSEDKI | all | NSFW | https://ososedki.com |
| PandaChaika | all | NSFW | https://panda.chaika.moe |
| Pawchive | all | NSFW | https://pawchive.pw |
| Pepper&Carrot | all | SAFE | https://www.peppercarrot.com |
| Photos18 | all | NSFW | https://www.photos18.com |
| Playmate Hunter | all | NSFW | https://pmatehunter.com |
| PornSticky | all | NSFW | https://pornsticky.com |
| Project Suki | all | SAFE | https://projectsuki.com |
| Pururin | all | NSFW | https://pururin.me |
| Roku Hentai | all | NSFW | https://rokuhentai.com |
| Rule34 | all | NSFW | https://rule34.xxx |
| Sankaku Complex | all | NSFW | https://sankaku.app |
| Seanime | all | MIXED | https://127.0.0.1:43211 |
| Simply Cosplay | all | NSFW | https://www.simply-cosplay.com |
| StashApp | all | NSFW | https://localhost:9999 |
| Susunova | all | NSFW | https://susunova.xyz |
| SxyPix | all | NSFW | https://www.sxypix.com |
| Taddy INK (Webtoons) | all | SAFE | https://taddy.org |
| ToonLook | all | NSFW | https://toonlook.com |
| Twicomi | all | MIXED | https://twicomi.com |
| V2PH | all | NSFW | https://www.v2ph.com |
| XArt Hunter | all | NSFW | https://www.xarthunter.com |
| XAsiat Albums | all | NSFW | https://www.xasiat.com |
| XCOMIC | all | MIXED | https://xcomic.me |
| Xiutaku | all | NSFW | https://xiutaku.com |
| Yabai | all | NSFW | https://yabai.si |
| Yaoi Haven Reborn | all | NSFW | https://yaoihavenreborn.com |
| Yaoi Manga Online | all | NSFW | https://yaoimangaonline.com |
| YesPornPics | all | NSFW | https://yespornpics.com |
| ZealPlane | all | SAFE | https://www.zealplane.com |
| 杂志迷 | all | SAFE | https://www.zazhimi.net |
| Manga Million | am | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | am | MIXED | https://mangadot.to |
| 3Hentai | ar | NSFW | https://3hentai.net |
| Akuma | ar | NSFW | https://akuma.moe |
| Alkhariqun | ar | SAFE | https://skrolls.alkhariqun.com |
| Anyone Manga | ar | SAFE | https://anyonemanga.com |
| ArabManhwa | ar | NSFW | https://arabmanhwa.com |
| Arabtaku | ar | NSFW | https://arabtaku.com |
| ArbxComix | ar | NSFW | https://arbxcomix.com |
| ARESManga | ar | MIXED | https://fl-ares.com |
| AriaToon | ar | SAFE | https://ariatoon.com |
| Azora | ar | SAFE | https://azorafly.com |
| CloudInsect | ar | SAFE | https://cloudinsect.com |
| Comic Verse | ar | SAFE | https://arcomixverse.blogspot.com |
| Comico.moe | ar | MIXED | https://comico.moe |
| ComicsGate | ar | SAFE | https://www.comicsgate.net |
| Despair Manga | ar | SAFE | https://despair-world.com |
| Dilar | ar | SAFE | https://dilar.tube |
| Dragon Ball Multiverse | ar | SAFE | https://www.dragonball-multiverse.com |
| Duskoryvile | ar | MIXED | https://duskoryvile.com |
| Empire Webtoon | ar | NSFW | https://webtoonempire-bl.com |
| EShadow | ar | SAFE | https://shadowss.net |
| Fastest Manga | ar | SAFE | https://www.fastestmanga.com/ar |
| GlobalComix | ar | MIXED | https://globalcomix.com |
| Goon Scans | ar | NSFW | https://goonscans.org |
| HentaiHand | ar | NSFW | https://hentaihand.com |
| Hijala | ar | SAFE | https://hijala.com |
| Hitomi | ar | NSFW | https://hitomi.la |
| Hizo Manga | ar | SAFE | https://hizomanga.net |
| Karh Scans | ar | SAFE | https://karh.org |
| Kawii Manga | ar | SAFE | https://kawaiimanga.org |
| Lava Scans | ar | SAFE | https://lavascans.com |
| Loner Translations | ar | SAFE | https://loner-tl.blogspot.com |
| Manga Ai Land | ar | SAFE | https://manga-ai-land.blogspot.com |
| Manga Ball | ar | MIXED | https://mangaball.net |
| Manga Club | ar | SAFE | https://www.mangaclub.net |
| Manga Million | ar | SAFE | https://mangamillion.shueisha.co.jp |
| Manga Multi | ar | SAFE | https://www.mangamulti.com |
| Manga Origin | ar | SAFE | https://teammangaorigin.blogspot.com |
| Manga Starz | ar | SAFE | https://starzmanga.org |
| Manga Tales | ar | SAFE | https://www.mangatales.com |
| MangaCloud | ar | SAFE | https://mangacloud.online |
| MangaDar | ar | SAFE | https://mangadar.com |
| MangaDex | ar | MIXED | https://mangadex.org |
| MangaDot | ar | MIXED | https://mangadot.to |
| MangaHub | ar | NSFW | https://mangaxhentai.com |
| MangaLionz | ar | SAFE | https://manga-lionz.org |
| Mangarabi | ar | SAFE | https://mangarabi.com |
| MangaSpark | ar | SAFE | https://sparkmanga.net |
| MangaSwat | ar | SAFE | https://meshmanga.com |
| MangaTek | ar | SAFE | https://mangatek.com |
| MangaTik | ar | SAFE | https://mangatik.com |
| MangaTime | ar | SAFE | https://mangatime.org |
| MangaToon (Limited) | ar | SAFE | https://ar.mangatoon.mobi |
| MangaTuk | ar | MIXED | https://mangatuk.com |
| Manhatok | ar | SAFE | https://manhatok.blogspot.com |
| Manhuarm | ar | MIXED | https://manhuarmtl.com |
| Murim | ar | SAFE | https://murim-manga.blogspot.com |
| MyReadingManga | ar | NSFW | https://myreadingmanga.info |
| NamiComi | ar | SAFE | https://namicomi.com |
| nHentai.com (unoriginal) | ar | NSFW | https://nhentai.com |
| Niji Translations | ar | SAFE | https://niji-translations.com |
| Oduto | ar | SAFE | https://nb19u.blogspot.com |
| Paradise BL | ar | NSFW | https://paradise-bl.com |
| Peach BL | ar | MIXED | https://peach-bl.com |
| ProComic | ar | MIXED | https://procomic.pro |
| REUO MANGA | ar | SAFE | https://mgadoji.blogspot.com |
| Rocks Manga | ar | SAFE | https://rocksmanga.com |
| Say Comics | ar | MIXED | https://saycomic.com |
| SayManhwa | ar | MIXED | https://saymanhwa.net |
| StellarSaber | ar | SAFE | https://stellarsaber.pro |
| Team X | ar | SAFE | https://fareeqx.com |
| The Library of Ohara | ar | SAFE | https://thelibraryofohara.com |
| ToonSpace | ar | NSFW | https://toon.space |
| XCOMIC | ar | MIXED | https://xcomic.me |
| XSano Manga | ar | SAFE | https://www.xsano-manga.com |
| Yaoi.me | ar | NSFW | https://yaoi.me |
| Yokai | ar | SAFE | https://yokai-team.blogspot.com |
| Yona Bar | ar | NSFW | https://yonaber.com |
| YSK Comics | ar | SAFE | https://www.ysk-comics.com |
| Yuri Moon Sub | ar | NSFW | https://yurimoonsub.blogspot.com |
| آر هنتاي | ar | NSFW | https://arhentai.net |
| أريا مانجا | ar | SAFE | https://ar.kenmanga.com |
| شبكة كونان العربية | ar | SAFE | https://manga.detectiveconanar.com |
| عرب تونز | ar | NSFW | https://arabtoons.net |
| مانجا العاشق | ar | SAFE | https://3asq.online |
| مانجا اون لاين | ar | SAFE | https://www.onma.me |
| مانجا باب | ar | NSFW | https://mangabab.com |
| مانجا ليك | ar | SAFE | https://mangaleknet.com |
| مانجا لينك | ar | SAFE | https://link-manga.net |
| مانغا عربي | ar | MIXED | https://mangaar.com |
| هنتاي العرب | ar | NSFW | https://arabshentai.com |
| هنتاي سلاير | ar | NSFW | https://hentaislayer.net |
| هنتاي ليك | ar | NSFW | https://hentailek.com |
| Manga Million | as | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | az | MIXED | https://mangadex.org |
| MangaDot | az | MIXED | https://mangadot.to |
| XCOMIC | az | MIXED | https://xcomic.me |
| Anibel | be | SAFE | https://anibel.net |
| Manga Million | be | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | be | MIXED | https://mangadex.org |
| MangaDot | be | MIXED | https://mangadot.to |
| XCOMIC | be | MIXED | https://xcomic.me |
| 3Hentai | bg | NSFW | https://3hentai.net |
| Comico.moe | bg | MIXED | https://comico.moe |
| Dragon Ball Multiverse | bg | SAFE | https://www.dragonball-multiverse.com |
| GlobalComix | bg | MIXED | https://globalcomix.com |
| HentaiHand | bg | NSFW | https://hentaihand.com |
| Manga Ball | bg | MIXED | https://mangaball.net |
| Manga Million | bg | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | bg | MIXED | https://mangadex.org |
| MangaDot | bg | MIXED | https://mangadot.to |
| NamiComi | bg | SAFE | https://namicomi.com |
| nHentai.com (unoriginal) | bg | NSFW | https://nhentai.com |
| Utsukushii | bg | SAFE | https://utsukushii-bg.com |
| XCOMIC | bg | MIXED | https://xcomic.me |
| Manga Million | bho | SAFE | https://mangamillion.shueisha.co.jp |
| Bangla Manga | bn | MIXED | https://www.banglamanga.com |
| Comico.moe | bn | MIXED | https://comico.moe |
| GlobalComix | bn | MIXED | https://globalcomix.com |
| Manga Ball | bn | MIXED | https://mangaball.net |
| MangaDex | bn | MIXED | https://mangadex.org |
| MangaDot | bn | MIXED | https://mangadot.to |
| Toonsutra | bn | SAFE | https://www.toonsutra.com |
| XCOMIC | bn | MIXED | https://xcomic.me |
| Manga Million | bo | SAFE | https://mangamillion.shueisha.co.jp |
| Dragon Ball Multiverse | br | SAFE | https://www.dragonball-multiverse.com |
| MangaDot | bs | MIXED | https://mangadot.to |
| Akuma | ca | NSFW | https://akuma.moe |
| Comico.moe | ca | MIXED | https://comico.moe |
| Dragon Ball Multiverse | ca | SAFE | https://www.dragonball-multiverse.com |
| Fansubs.cat | ca | SAFE | https://manga.fansubs.cat |
| Hentai.cat | ca | NSFW | https://manga.hentai.cat |
| Hitomi | ca | NSFW | https://hitomi.la |
| Manga Ball | ca | MIXED | https://mangaball.net |
| Manga Million | ca | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | ca | MIXED | https://mangadex.org |
| MangaDot | ca | MIXED | https://mangadot.to |
| NamiComi | ca | SAFE | https://namicomi.com |
| XCOMIC | ca | MIXED | https://xcomic.me |
| 3Hentai | ceb | NSFW | https://3hentai.net |
| Akuma | ceb | NSFW | https://akuma.moe |
| HentaiHand | ceb | NSFW | https://hentaihand.com |
| Hitomi | ceb | NSFW | https://hitomi.la |
| Manga Million | ceb | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | ceb | MIXED | https://mangadot.to |
| nHentai.com (unoriginal) | ceb | NSFW | https://nhentai.com |
| XCOMIC | ceb | MIXED | https://xcomic.me |
| Manga Million | cnr | SAFE | https://mangamillion.shueisha.co.jp |
| Dragon Ball Multiverse | co | SAFE | https://www.dragonball-multiverse.com |
| 3Hentai | cs | NSFW | https://3hentai.net |
| Akuma | cs | NSFW | https://akuma.moe |
| Comico.moe | cs | MIXED | https://comico.moe |
| Evil production | cs | NSFW | https://evil-manga.eu |
| GlobalComix | cs | MIXED | https://globalcomix.com |
| HentaiHand | cs | NSFW | https://hentaihand.com |
| Hitomi | cs | NSFW | https://hitomi.la |
| League of Legends | cs | SAFE | https://universe.leagueoflegends.com/cs_cz/comic |
| Manga Ball | cs | MIXED | https://mangaball.net |
| Manga Boomers | cs | MIXED | https://manga-boomers.cz |
| Manga Million | cs | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | cs | MIXED | https://mangadex.org |
| MangaDot | cs | MIXED | https://mangadot.to |
| NamiComi | cs | SAFE | https://namicomi.com |
| nHentai.com (unoriginal) | cs | NSFW | https://nhentai.com |
| XCOMIC | cs | MIXED | https://xcomic.me |
| Yaoi.me | cs | NSFW | https://yaoi.me |
| MangaDex | cv | MIXED | https://mangadex.org |
| MangaDot | cv | MIXED | https://mangadot.to |
| XCOMIC | cv | MIXED | https://xcomic.me |
| Manga Million | cy | SAFE | https://mangamillion.shueisha.co.jp |
| Akuma | da | NSFW | https://akuma.moe |
| Comico.moe | da | MIXED | https://comico.moe |
| Dragon Ball Multiverse | da | SAFE | https://www.dragonball-multiverse.com |
| GlobalComix | da | MIXED | https://globalcomix.com |
| Hitomi | da | NSFW | https://hitomi.la |
| Manga Ball | da | MIXED | https://mangaball.net |
| Manga Million | da | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | da | MIXED | https://mangadex.org |
| MangaDot | da | MIXED | https://mangadot.to |
| NamiComi | da | SAFE | https://namicomi.com |
| XCOMIC | da | MIXED | https://xcomic.me |
| 3Hentai | de | NSFW | https://3hentai.net |
| Ahri Gallery | de | NSFW | https://ahri-gallery.com |
| Akuma | de | NSFW | https://akuma.moe |
| Comic Fury | de | MIXED | https://comicfury.com |
| Comico.moe | de | MIXED | https://comico.moe |
| Dragon Ball Multiverse | de | SAFE | https://www.dragonball-multiverse.com |
| E-Hentai | de | NSFW | https://e-hentai.org |
| FSI Comics | de | NSFW | https://de.fsicomics.com |
| GlobalComix | de | MIXED | https://globalcomix.com |
| HentaiClap | de | NSFW | https://hentaiclap.com |
| HentaiEnvy | de | NSFW | https://hentaienvy.com |
| HentaiEra | de | NSFW | https://hentaiera.com |
| HentaiHand | de | NSFW | https://hentaihand.com |
| HentaiRun | de | NSFW | https://hentairun.com |
| HentaiZap | de | NSFW | https://hentaizap.com |
| Hitomi | de | NSFW | https://hitomi.la |
| Honeytoon | de | MIXED | https://honeytoon.com |
| HotComics | de | NSFW | https://hotcomics.io |
| IMHentai | de | NSFW | https://imhentai.xxx |
| League of Legends | de | SAFE | https://universe.leagueoflegends.com/de_de/comic |
| Lezhin | de | MIXED | https://www.lezhinde.com |
| Luscious | de | NSFW | https://www.luscious.net |
| Manga Ball | de | MIXED | https://mangaball.net |
| Manga Club | de | SAFE | https://www.mangaclub.net |
| Manga Million | de | SAFE | https://mangamillion.shueisha.co.jp |
| MANGA Plus by SHUEISHA | de | SAFE | https://mangaplus.shueisha.co.jp |
| Manga Tube | de | SAFE | https://manga-tube.me |
| MangaDex | de | MIXED | https://mangadex.org |
| MangaDot | de | MIXED | https://mangadot.to |
| MangaToon (Limited) | de | SAFE | https://de.mangatoon.mobi |
| MyReadingManga | de | NSFW | https://myreadingmanga.info |
| NamiComi | de | SAFE | https://namicomi.com |
| Niadd | de | MIXED | https://de.niadd.com |
| NovelCool | de | MIXED | https://de.novelcool.com |
| OnePiece-Tube | de | SAFE | https://onepiece.tube |
| PALScans | de | SAFE | https://palscans.org |
| PornPics | de | NSFW | https://www.pornpics.com |
| Sandra und Woo | de | SAFE | https://www.sandraandwoo.com |
| Say Comics | de | MIXED | https://saycomic.com |
| SayManhwa | de | MIXED | https://saymanhwa.net |
| SexKomix2 | de | NSFW | https://sexkomix2.com |
| Simply Hentai | de | NSFW | https://www.simply-hentai.com |
| Tappytoon | de | MIXED | https://www.tappytoon.com/de |
| Toomics | de | NSFW | https://global.toomics.com |
| ToonSpace | de | NSFW | https://toon.space |
| W Porn Comics | de | NSFW | https://de.wporncomics.com |
| Webtoons.com | de | SAFE | https://www.webtoons.com |
| XCOMIC | de | MIXED | https://xcomic.me |
| Yaoi.me | de | NSFW | https://yaoi.me |
| Manga Million | doi | SAFE | https://mangamillion.shueisha.co.jp |
| Manga Million | dv | SAFE | https://mangamillion.shueisha.co.jp |
| Manga Million | ee | SAFE | https://mangamillion.shueisha.co.jp |
| Comico.moe | el | MIXED | https://comico.moe |
| Dragon Ball Multiverse | el | SAFE | https://www.dragonball-multiverse.com |
| GlobalComix | el | MIXED | https://globalcomix.com |
| HentaiHand | el | NSFW | https://hentaihand.com |
| League of Legends | el | SAFE | https://universe.leagueoflegends.com/el_gr/comic |
| Manga Ball | el | MIXED | https://mangaball.net |
| Manga Million | el | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | el | MIXED | https://mangadex.org |
| MangaDot | el | MIXED | https://mangadot.to |
| nHentai.com (unoriginal) | el | NSFW | https://nhentai.com |
| XCOMIC | el | MIXED | https://xcomic.me |
| Akuma | eo | NSFW | https://akuma.moe |
| HentaiHand | eo | NSFW | https://hentaihand.com |
| Hitomi | eo | NSFW | https://hitomi.la |
| MangaDex | eo | MIXED | https://mangadex.org |
| MangaDot | eo | MIXED | https://mangadot.to |
| nHentai.com (unoriginal) | eo | NSFW | https://nhentai.com |
| XCOMIC | eo | MIXED | https://xcomic.me |
| 3Hentai | es | NSFW | https://3hentai.net |
| AchyManga | es | MIXED | https://achymanga.online |
| Aedex | es | NSFW | https://aedexnox.com |
| Ahri Gallery | es | NSFW | https://ahri-gallery.com |
| AKAYA | es | MIXED | https://akaya.io |
| Akuma | es | NSFW | https://akuma.moe |
| AnimeBbg | es | MIXED | https://animebbg.net |
| AnzManga | es | SAFE | https://www.anzmanga25.com |
| ApollComics | es | NSFW | https://apollcomics.es |
| Aquellos Que Traducen Scan | es | SAFE | https://aquellosquetraducen.com |
| Asia Lotus | es | NSFW | https://asialotuss.com |
| BarManga | es | MIXED | https://archiviumbar.com |
| Bega Translation | es | MIXED | https://begatranslation.com |
| Bloom Scans | es | MIXED | https://bloomscans.com |
| BokugenTranslation | es | SAFE | https://bokugents.com |
| Bymichi Scan | es | NSFW | https://bymichiby.com |
| Capibara Comic | es | MIXED | https://capibaracomic.com |
| Capibara Comics (ComicFury) | es | MIXED | https://capibaracomics.thecomicseries.com |
| CapibaraTraductor | es | MIXED | https://capibaratraductor.com |
| Catharsis World | es | MIXED | https://newcatharsis.dig-it.info |
| Catoons | es | NSFW | https://cattoons.org |
| Celestial Moon | es | MIXED | https://lecturacelestialmoon.site |
| Cerberus Series | es | SAFE | https://legionscans.com/wp |
| ChoChoX | es | NSFW | https://chochox.com |
| CloudInsect | es | SAFE | https://cloudinsect.com |
| Code Arc Mangas | es | NSFW | https://mangas.codearctraducciones.com |
| Colorcito Scan | es | NSFW | https://coloresito.site |
| Colorcito Toons | es | NSFW | https://colorcitotoons.site |
| Comic Fury | es | MIXED | https://comicfury.com |
| Comico.moe | es | MIXED | https://comico.moe |
| Comics Kingdom | es | SAFE | https://wp.comicskingdom.com |
| Comics18 | es | NSFW | https://comics18.org |
| Comikey | es | SAFE | https://comikey.com |
| D9 Comics | es | SAFE | https://d9comics.com |
| Dark Room Fansub | es | NSFW | https://lector-darkroomfansub.blogspot.com |
| Dat-Gar Scan | es | SAFE | https://datgarscanlation.blogspot.com |
| DLsite | es | NSFW | https://www.dlsite.com |
| DoujinHentai | es | NSFW | https://doujinhentai.net |
| DoujinsHell | es | NSFW | https://doujinshell.net |
| Dragon Ball Multiverse | es | SAFE | https://www.dragonball-multiverse.com |
| DragonTranslation.org | es | MIXED | https://dragontranslation.org |
| Dynasty | es | MIXED | https://manhuako.net |
| E-Hentai | es | NSFW | https://e-hentai.org |
| EchoManga | es | MIXED | https://echomanga.net |
| El Shonen Semanal | es | SAFE | https://mangas.shonensemanal.cc |
| El Vosque | es | SAFE | https://elvosque.es |
| Emperor Scan | es | MIXED | https://imperiomanhwa.com |
| EnchiladaScan | es | SAFE | https://enchiladascan.github.io/enchiladaweb |
| EternalMangas | es | MIXED | https://eternalmangas.org |
| Falco Scan | es | NSFW | https://falcoscan.net |
| FokaScans | es | SAFE | https://fokascans.pages.dev |
| Free Adult Comix | es | NSFW | https://freeadultcomix.com |
| FSI Comics | es | NSFW | https://es.fsicomics.com |
| Gcomics | es | SAFE | https://gcomics.online |
| GlobalComix | es | MIXED | https://globalcomix.com |
| GoComics | es | SAFE | https://www.gocomics.com |
| Hades no Fansub | es | MIXED | https://lectorhades.latamtoon.com |
| HeavenManga | es | MIXED | https://heavenmanga.com |
| HentaiClap | es | NSFW | https://hentaiclap.com |
| HentaiEnvy | es | NSFW | https://hentaienvy.com |
| HentaiEra | es | NSFW | https://hentaiera.com |
| HentaiHand | es | NSFW | https://hentaihand.com |
| HentaiMode | es | NSFW | https://hentaimode.com |
| HentaiRun | es | NSFW | https://hentairun.com |
| HentaiZap | es | NSFW | https://hentaizap.com |
| Hibon BL Scanlation | es | MIXED | https://hibon-bl.blogspot.com |
| Hitomi | es | NSFW | https://hitomi.la |
| HManga | es | NSFW | https://hmanga.asia |
| HOMOcdrs | es | MIXED | https://hmcdrscan.site |
| Honeytoon | es | MIXED | https://honeytoon.com |
| House Of Otakus | es | MIXED | https://houseofotakusv2.xyz |
| Ichijou Translations | es | SAFE | https://ichijoutranslations.com |
| Ikigai Mangas | es | MIXED | https://visualikigai.cmpunjabrashancard.pk |
| Ikuhentai | es | NSFW | https://ikuhentai.net |
| IMHentai | es | NSFW | https://imhentai.xxx |
| InManga | es | SAFE | https://inmanga.com |
| Inmortal Scan | es | SAFE | https://scan-inmortal.com |
| InsanosScan | es | SAFE | https://insanoslibrary.com |
| Inventario Oculto | es | SAFE | https://inventariooculto.com |
| JabraScan | es | MIXED | https://jabrascan.net |
| Jago Dibuja | es | SAFE | https://jagodibuja.com |
| Jeaz Scans | es | SAFE | https://lectorhub.j5z.xyz |
| JenTranslation | es | NSFW | https://jentranslation11.blogspot.com |
| Kaktustoon | es | SAFE | https://kaktustoon.com |
| Kazoku Den | es | SAFE | https://www.kazokuden.com |
| Kokkokutei Scan KT | es | MIXED | https://kokkokuteisukyankt.blogspot.com |
| Komiwa | es | MIXED | https://www.komiwa.net |
| Kumanga | es | MIXED | https://www.kumanga.com |
| League of Legends | es | SAFE | https://universe.leagueoflegends.com/es_es/comic |
| Lector Asteria | es | MIXED | https://visor.chifa-tong.online |
| Lector Hentai | es | NSFW | https://lectorhentai.com |
| LectorJPG | es | MIXED | https://visorjpg.lat |
| LectorManga.lat | es | MIXED | https://lector-mangas.lat |
| LectorTMO (unoriginal) | es | MIXED | https://lectortmo.vip |
| LectorTmo.online (unoriginal) | es | MIXED | https://lectortmo.online |
| LectorXD | es | SAFE | https://lectorxd.com |
| LeerCapitulo | es | SAFE | https://www.leercapitulo.co |
| LeerMangaEsp | es | MIXED | https://mangalect.org |
| LeerManhwas | es | NSFW | https://leermanhwas.com |
| Lezhin | es | MIXED | https://www.lezhin.es |
| lHentai (unoriginal) | es | NSFW | https://lhentai.com |
| Loco Rabia Zine | es | SAFE | https://locorabia.myportfolio.com |
| Lolivault | es | NSFW | https://lector.lolivault.net |
| Luscious | es | NSFW | https://www.luscious.net |
| Magical Translators | es | SAFE | https://mahoushoujobu.com |
| Manga  TV | es | MIXED | https://mangatv.net |
| Manga Ball | es | MIXED | https://mangaball.net |
| Manga Club | es | SAFE | https://www.mangaclub.net |
| Manga Crab | es | SAFE | https://es.mangacrab.org |
| Manga Million | es | SAFE | https://mangamillion.shueisha.co.jp |
| Manga Mukai | es | MIXED | https://mangamukai.com |
| Manga Multi | es | SAFE | https://www.mangamulti.com |
| Manga Omega | es | SAFE | https://mangaomega.com |
| MANGA Plus by SHUEISHA | es | SAFE | https://mangaplus.shueisha.co.jp |
| MANGA Plus Creators by SHUEISHA | es | SAFE | https://mangaplus-creators.jp |
| MangaDex | es | MIXED | https://mangadex.org |
| MangaDot | es | MIXED | https://mangadot.to |
| MangaFire | es | MIXED | https://mangafire.to |
| MangaKo | es | MIXED | https://mangako.xyz |
| MangaMachina | es | MIXED | https://mangamachina.com |
| MangaOni | es | MIXED | https://manga-oni.com |
| Mangas No Sekai | es | SAFE | https://mangasnosekai.com |
| Mangas Sin Censura | es | NSFW | https://mangasincensura.com |
| Mangas.in | es | MIXED | https://m440.in |
| MangaToon (Limited) | es | SAFE | https://mangatoon.mobi |
| MangaVault | es | MIXED | https://mangavault.lat |
| MangoLibreria | es | MIXED | https://lectorfenix.com |
| Manhuarm | es | MIXED | https://manhuarmtl.com |
| Manhwa-Latino | es | MIXED | https://manhwa-latino.com |
| ManhwaOnline | es | NSFW | https://manhwa-online.com |
| ManhwaShot | es | MIXED | https://manhwashot.lat |
| ManhwaWeb | es | MIXED | https://manhwaweb.com |
| Manta | es | MIXED | https://manta.net/es |
| Mantraz Scan | es | MIXED | https://mantrazscanss.lat |
| Marmota | es | SAFE | https://marmota.me |
| MegaBanana | es | SAFE | https://megabanana.mx |
| Melapela Comics | es | NSFW | https://melapelacomics.com |
| Menudo-Fansub | es | SAFE | https://www.menudo-fansub.com |
| MHScans | es | SAFE | https://mhscans.com |
| Miau Scan | es | MIXED | https://leer.lectovela.com |
| Minus Creators | es | MIXED | https://minuscreators.com |
| Monopoly Scan | es | SAFE | https://monopolymanhua.com |
| Mundo Manhwa | es | NSFW | https://mundomanhwa.com |
| MyReadingManga | es | NSFW | https://myreadingmanga.info |
| NamiComi | es | SAFE | https://namicomi.com |
| Nanase Project | es | MIXED | https://nanaseproject.com |
| NekoScans | es | MIXED | https://nekoproject.org |
| NexusScanlation | es | NSFW | https://nexusscanlation.com |
| Niadd | es | MIXED | https://es.niadd.com |
| Nora no Fansub | es | SAFE | https://www.noranofansub.com |
| Novelas Chafas | es | MIXED | https://novelasmaschafas.blogspot.com |
| NovelCool | es | MIXED | https://es.novelcool.com |
| Olympus Scanlation | es | SAFE | https://olympusxyz.com |
| Omniscient Scan | es | SAFE | https://omniscan.site |
| One Piece Fans | es | SAFE | https://one-piece-fans2.com |
| ONF MANGAS | es | MIXED | https://onfmangas.com |
| OniSaga | es | MIXED | https://onisaga.com |
| Orcku Mangas | es | NSFW | https://orckumangas.com |
| Platinum Lily Scan | es | MIXED | https://platinumlilyscan.com |
| Plot Twist No Fansub | es | MIXED | https://plotnofansub.com |
| Plumics | es | SAFE | https://plumics.com |
| PornPics | es | NSFW | https://www.pornpics.com |
| Pzykosis666HFansub | es | NSFW | https://lector.pzykosis666hfansub.com |
| Qtoon (unoriginal) | es | MIXED | https://qtoon.org |
| Ragna Scans | es | SAFE | https://lector.ragnascan.xyz |
| Ragnarok Scanlation | es | SAFE | https://ragnarokscanlation.org |
| Rakuen Translations | es | SAFE | https://rakuentranslations.com |
| Ranoa | es | SAFE | https://www.ranoa.lat |
| RavenManga | es | SAFE | https://raventard.xyz |
| RDManhua | es | MIXED | https://rdmanhua.com |
| Reizu Comics | es | NSFW | https://reizucomics.com |
| RichtoScan | es | SAFE | https://r1.richtoon.top |
| Ritto | es | MIXED | https://ritto.cc |
| Rncalation | es | MIXED | https://rncalation.online |
| Say Comics | es | MIXED | https://saycomic.com |
| SayManhwa | es | MIXED | https://saymanhwa.net |
| Seinagi | es | MIXED | https://online.seinagi.org.es |
| Seinagi Adulto | es | MIXED | https://adulto.seinagi.org.es |
| SeraphicDeviltry | es | NSFW | https://spanish.seraphic-deviltry.com |
| SexKomix2 | es | NSFW | https://sexkomix2.com |
| Shadow Manga | es | MIXED | https://shademanga.com |
| Shadow Manga (+18) | es | MIXED | https://shademanga.com |
| Simply Hentai | es | NSFW | https://www.simply-hentai.com |
| Sinergia sin control | es | SAFE | https://sinergiasincontrol.blogspot.com |
| SkyMangas | es | MIXED | https://skymangas.com |
| Spicy Scan | es | MIXED | https://spicyseries.com |
| SpnManga | es | MIXED | https://www.spnmanga.com |
| Submanhwa | es | MIXED | https://submanhwa.com |
| Swarm | es | MIXED | https://swarm.ws |
| SwordMangas | es | SAFE | https://swordmangas.com |
| Taurus Fansub | es | SAFE | https://lectortaurus.com |
| The Library of Ohara | es | SAFE | https://thelibraryofohara.com |
| TMOHentai (unoriginal) | es | NSFW | https://tmohentai.app |
| TmoManhwa | es | NSFW | https://tmomanhwa.com |
| Toomics | es | NSFW | https://global.toomics.com |
| Toon-es | es | NSFW | https://toon-es.com |
| ToonSpace | es | NSFW | https://toon.space |
| Toonsutra | es | SAFE | https://www.toonsutra.com |
| TopComicPorno | es | NSFW | https://topcomicporno.com |
| TopComicPorno.net | es | NSFW | https://topcomicporno.net |
| Traducciones Moonlight | es | MIXED | https://traduccionesmoonlight.com |
| Tv y Manga | es | SAFE | https://tvymanga3.com |
| Uchuujin Projects | es | MIXED | https://uchuujinmangas.com |
| UnderTranslations | es | SAFE | https://undertranslations.com |
| VCP | es | NSFW | https://vercomicsporno.com |
| Ver Manhwas | es | NSFW | https://vermanhwa.com |
| Vinnie Veritas - CCC | es | SAFE | https://ccc.vinnieveritas.com |
| VisorManga (unoriginal) | es | MIXED | https://visormanga.com |
| VMP | es | NSFW | https://vermangasporno.com |
| W Porn Comics | es | NSFW | https://es.wporncomics.com |
| Webcomics | es | SAFE | https://webcomicsapp.com |
| Webtoons.com | es | SAFE | https://www.webtoons.com |
| XCOMIC | es | MIXED | https://xcomic.me |
| xkcd | es | SAFE | https://es.xkcd.com |
| Yaoi Manga Online | es | NSFW | https://yaoimangaonline.com |
| Yaoi.me | es | NSFW | https://yaoi.me |
| Yupmanga | es | MIXED | https://www.yupmanga.com |
| Yuri-Online | es | MIXED | https://yuri-online.com |
| YuriIsland | es | MIXED | https://yuri-island.com |
| ZonaTMO.net (unoriginal) | es | MIXED | https://zonatmo.net |
| ZonaTMO.org (unoriginal) | es | MIXED | https://zonatmo.org |
| Zonatmo.to (unoriginal) | es | MIXED | https://zonatmo.to |
| 小黄书 | es | NSFW | https://es.xchina.co |
| Comico.moe | es-419 | MIXED | https://comico.moe |
| Dragon Ball Multiverse | es-419 | SAFE | https://www.dragonball-multiverse.com |
| League of Legends | es-419 | SAFE | https://universe.leagueoflegends.com/es_mx/comic |
| MangaDex | es-419 | MIXED | https://mangadex.org |
| MangaDot | es-419 | MIXED | https://mangadot.to |
| MangaFire | es-419 | MIXED | https://mangafire.to |
| NamiComi | es-419 | SAFE | https://namicomi.com |
| OniSaga | es-419 | MIXED | https://onisaga.com |
| Swarm | es-419 | MIXED | https://swarm.ws |
| Toomics | es-419 | NSFW | https://global.toomics.com |
| XCOMIC | es-419 | MIXED | https://xcomic.me |
| Yaoi.me | es-419 | NSFW | https://yaoi.me |
| Manga Million | es-AR | SAFE | https://mangamillion.shueisha.co.jp |
| Manga Million | es-MX | SAFE | https://mangamillion.shueisha.co.jp |
| Akuma | et | NSFW | https://akuma.moe |
| Hitomi | et | NSFW | https://hitomi.la |
| Manga Million | et | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | et | MIXED | https://mangadex.org |
| MangaDot | et | MIXED | https://mangadot.to |
| XCOMIC | et | MIXED | https://xcomic.me |
| Dragon Ball Multiverse | eu | SAFE | https://www.dragonball-multiverse.com |
| Manga Million | eu | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | eu | MIXED | https://mangadex.org |
| MangaDot | eu | MIXED | https://mangadot.to |
| XCOMIC | eu | MIXED | https://xcomic.me |
| Comico.moe | fa | MIXED | https://comico.moe |
| GlobalComix | fa | MIXED | https://globalcomix.com |
| Manga Ball | fa | MIXED | https://mangaball.net |
| MangaDex | fa | MIXED | https://mangadex.org |
| MangaDot | fa | MIXED | https://mangadot.to |
| XCOMIC | fa | MIXED | https://xcomic.me |
| Yaoi.me | fa | NSFW | https://yaoi.me |
| Comic Fury | fi | MIXED | https://comicfury.com |
| Comico.moe | fi | MIXED | https://comico.moe |
| Dragon Ball Multiverse | fi | SAFE | https://www.dragonball-multiverse.com |
| GlobalComix | fi | MIXED | https://globalcomix.com |
| HentaiHand | fi | NSFW | https://hentaihand.com |
| Manga Ball | fi | MIXED | https://mangaball.net |
| Manga Million | fi | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | fi | MIXED | https://mangadex.org |
| MangaDot | fi | MIXED | https://mangadot.to |
| XCOMIC | fi | MIXED | https://xcomic.me |
| Comico.moe | fil | MIXED | https://comico.moe |
| Dragon Ball Multiverse | fil | SAFE | https://www.dragonball-multiverse.com |
| GlobalComix | fil | MIXED | https://globalcomix.com |
| MangaDex | fil | MIXED | https://mangadex.org |
| NamiComi | fil | SAFE | https://namicomi.com |
| Say Comics | fil | MIXED | https://saycomic.com |
| SayManhwa | fil | MIXED | https://saymanhwa.net |
| XCOMIC | fil | MIXED | https://xcomic.me |
| MangaDot | fo | MIXED | https://mangadot.to |
| 3Hentai | fr | NSFW | https://3hentai.net |
| Ahri Gallery | fr | NSFW | https://ahri-gallery.com |
| Akuma | fr | NSFW | https://akuma.moe |
| AnimeSama | fr | SAFE | https://anime-sama.tv |
| Aniverse | fr | MIXED | https://aniverse.fr |
| AralosBD | fr | SAFE | https://aralosbd.fr |
| AstralManga | fr | MIXED | https://astral-manga.fr |
| Banchan Scan | fr | MIXED | https://banchanscan.fr |
| BDplus | fr | MIXED | https://bdplus.cc |
| BigSolo | fr | SAFE | https://bigsolo.org |
| Black Army | fr | MIXED | https://blackarmy.fr |
| Blossom Scans | fr | SAFE | https://blossom-scans.fr |
| Blue Solo | fr | SAFE | https://bluesolo.org |
| ChaosTrad | fr | SAFE | https://chaostrad.fr |
| CloudInsect | fr | SAFE | https://cloudinsect.com |
| Comic Fury | fr | MIXED | https://comicfury.com |
| Comico.moe | fr | MIXED | https://comico.moe |
| Comics Tracker | fr | MIXED | https://comics-tracker.net |
| Commit Strip | fr | SAFE | https://www.commitstrip.com |
| CrunchyScan (unoriginal) | fr | MIXED | https://crunchyscan.st |
| Dassou Scan | fr | SAFE | https://dassouscan.com |
| DLsite | fr | NSFW | https://www.dlsite.com |
| Dragon Ball Multiverse | fr | SAFE | https://www.dragonball-multiverse.com |
| Dragon Ball Multiverse Parody | fr | SAFE | https://www.dragonball-multiverse.com |
| E-Hentai | fr | NSFW | https://e-hentai.org |
| Epsilon Scan | fr | NSFW | https://epsilonscan.to |
| FMTEAM | fr | SAFE | https://fmteam.fr |
| FSI Comics | fr | NSFW | https://fr.fsicomics.com |
| FuryoSquad | fr | SAFE | https://www.furyosociety.com |
| GlobalComix | fr | MIXED | https://globalcomix.com |
| Hana Book | fr | NSFW | https://www.hana-book.fr |
| Hentai Origines | fr | NSFW | https://hentai-origines.com |
| Hentai Scan Reader | fr | NSFW | https://hentai.scanreader.net |
| Hentai-Scantrad | fr | NSFW | https://hentai-scantrad.org |
| HentaiClap | fr | NSFW | https://hentaiclap.com |
| HentaiEnvy | fr | NSFW | https://hentaienvy.com |
| HentaiEra | fr | NSFW | https://hentaiera.com |
| HentaiHand | fr | NSFW | https://hentaihand.com |
| HentaiRun | fr | NSFW | https://hentairun.com |
| HentaiZap | fr | NSFW | https://hentaizap.com |
| HentaiZone | fr | NSFW | https://hentaizone.xyz |
| HentaiZone (Beta) | fr | NSFW | https://beta.hentaizone.xyz |
| Hitomi | fr | NSFW | https://hitomi.la |
| Honeytoon | fr | MIXED | https://honeytoon.com |
| Hot Manga | fr | NSFW | https://www.hot-manga.fr |
| IMHentai | fr | NSFW | https://imhentai.xxx |
| Japscan | fr | SAFE | https://www.japscan.foo |
| Japscan (unoriginal) | fr | MIXED | https://japscan.st |
| Kana Konoha (unoriginal) | fr | MIXED | https://kana-konoha.st |
| Komiko | fr | SAFE | https://www.komiko.io |
| LanorTrad | fr | SAFE | https://lanortrad.com |
| League of Legends | fr | SAFE | https://universe.leagueoflegends.com/fr_fr/comic |
| Lector Hentai | fr | NSFW | https://lectorhentai.com |
| Lelmanga | fr | SAFE | https://www.lelmanga.com |
| Lelscan-VF | fr | SAFE | https://www.lelscanfr.com |
| Lelscan.net (unoriginal) | fr | SAFE | https://lelscan.net |
| Les Poroiniens | fr | MIXED | https://lesporoiniens.org |
| Lezhin | fr | MIXED | https://www.lezhinfr.com |
| Luscious | fr | NSFW | https://www.luscious.net |
| Ma Brute | fr | NSFW | https://mabrute.com |
| Manga Ball | fr | MIXED | https://mangaball.net |
| Manga Club | fr | SAFE | https://www.mangaclub.net |
| Manga Million | fr | SAFE | https://mangamillion.shueisha.co.jp |
| Manga Multi | fr | SAFE | https://www.mangamulti.com |
| MANGA Plus by SHUEISHA | fr | SAFE | https://mangaplus.shueisha.co.jp |
| Manga-Corporation | fr | SAFE | https://manga-corporation.com |
| Manga-Scantrad | fr | MIXED | https://manga-scantrad.com |
| MangaDex | fr | MIXED | https://mangadex.org |
| MangaDot | fr | MIXED | https://mangadot.to |
| Mangadraft (unoriginal) | fr | MIXED | https://mangadraft.st |
| MangaFire | fr | MIXED | https://mangafire.to |
| MangaHub.fr | fr | MIXED | https://mangahub.fr |
| Mangakawaii | fr | SAFE | https://www.mangakawaii.fr |
| MangaMoins | fr | SAFE | https://mangamoins.com |
| MangaNova | fr | SAFE | https://www.manga-nova.com |
| Mangaplexe | fr | NSFW | https://www.mangaplexe.com |
| Mangas Kaï | fr | SAFE | https://mangaskai.com |
| Mangas Origines (unoriginal) | fr | MIXED | https://mangas-origines.st |
| MangaToon (Limited) | fr | SAFE | https://fr.mangatoon.mobi |
| Manhuarm | fr | MIXED | https://manhuarmtl.com |
| Mugiwara-no Streaming | fr | MIXED | https://www.mugiwara-no-streaming.com |
| NamiComi | fr | SAFE | https://namicomi.com |
| Nebula Scans | fr | SAFE | https://nebula-scans.com |
| Niadd | fr | MIXED | https://fr.niadd.com |
| Noble Scans | fr | NSFW | https://noble-scans.com |
| NovelCool | fr | MIXED | https://fr.novelcool.com |
| OniSaga | fr | MIXED | https://onisaga.com |
| Only Yaoi Scan Trad | fr | MIXED | https://yaoi.only-yuri-scan-trad.fr |
| Only Yuri Scan Trad | fr | MIXED | https://only-yuri-scan-trad.fr |
| Ono | fr | MIXED | https://www.ono.live |
| Onvatrad | fr | NSFW | https://onvatrad.net |
| Ortega Scans | fr | NSFW | https://ortegascans.fr |
| Pantheon Scan | fr | MIXED | https://pantheon-scan.com |
| Plumics | fr | SAFE | https://plumics.com |
| PornPics | fr | NSFW | https://www.pornpics.com |
| Poseidon Scans | fr | SAFE | https://poseidon-scans.net |
| Punk Records | fr | SAFE | https://punkrecordz.com |
| Qtoon (unoriginal) | fr | MIXED | https://qtoon.org |
| Rimu Scans | fr | SAFE | https://rimucomics.com |
| Say Comics | fr | MIXED | https://saycomic.com |
| SayManhwa | fr | MIXED | https://saymanhwa.net |
| Scan Reader | fr | SAFE | https://scanreader.net |
| Scan VF | fr | SAFE | https://www.scan-vf.net |
| Scan-Manga | fr | MIXED | https://m.scan-manga.com |
| ScanR | fr | MIXED | https://teamscanr.fr |
| Scantrad Union | fr | SAFE | https://scantrad-union.com |
| Simply Hentai | fr | NSFW | https://www.simply-hentai.com |
| Soft Epsilon Scan | fr | MIXED | https://epsilonsoft.to |
| Solaris Scans | fr | MIXED | https://solaris-scans.fr |
| Sushi-Scan | fr | MIXED | https://sushiscan.net |
| Sushiscan (unoriginal) | fr | MIXED | https://sushiscan.st |
| Swarm | fr | MIXED | https://swarm.ws |
| Tappytoon | fr | MIXED | https://www.tappytoon.com/fr |
| The Library of Ohara | fr | SAFE | https://thelibraryofohara.com |
| Toomics | fr | NSFW | https://global.toomics.com |
| Toon FR | fr | NSFW | https://toonfr.com |
| Toonaki | fr | SAFE | https://toonaki.com |
| Toonkr | fr | NSFW | https://toonkr.org |
| ToonSpace | fr | NSFW | https://toon.space |
| Twatt | fr | MIXED | https://twatt.fr |
| Univers Otaku (unoriginal) | fr | MIXED | https://univers-otaku.st |
| Webcomics | fr | SAFE | https://webcomicsapp.com |
| Webtoons.com | fr | SAFE | https://www.webtoons.com |
| X-Manga | fr | NSFW | https://x-manga.org |
| XCOMIC | fr | MIXED | https://xcomic.me |
| xkcd | fr | SAFE | https://xkcd.lapin.org |
| Yaoi.me | fr | NSFW | https://yaoi.me |
| Yurei Scan | fr | MIXED | https://yurei-scan.fr |
| Dragon Ball Multiverse | ga | SAFE | https://www.dragonball-multiverse.com |
| Manga Million | ga | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | ga | MIXED | https://mangadex.org |
| MangaDot | ga | MIXED | https://mangadot.to |
| XCOMIC | ga | MIXED | https://xcomic.me |
| Manga Million | gl | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | gl | MIXED | https://mangadot.to |
| XCOMIC | gl | MIXED | https://xcomic.me |
| Manga Million | gn | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | gn | MIXED | https://mangadot.to |
| Manga Million | gu | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | gu | MIXED | https://mangadot.to |
| Toonsutra | gu | SAFE | https://www.toonsutra.com |
| XCOMIC | gu | MIXED | https://xcomic.me |
| MangaDot | ha | MIXED | https://mangadot.to |
| Manga Million | haw | SAFE | https://mangamillion.shueisha.co.jp |
| Comico.moe | he | MIXED | https://comico.moe |
| Dragon Ball Multiverse | he | SAFE | https://www.dragonball-multiverse.com |
| GlobalComix | he | MIXED | https://globalcomix.com |
| Manga Ball | he | MIXED | https://mangaball.net |
| Manga Million | he | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | he | MIXED | https://mangadex.org |
| MangaDot | he | MIXED | https://mangadot.to |
| MangaShelf | he | SAFE | https://mangashelf.co.il |
| NamiComi | he | SAFE | https://namicomi.com |
| XCOMIC | he | MIXED | https://xcomic.me |
| Akuma | hi | NSFW | https://akuma.moe |
| Comico.moe | hi | MIXED | https://comico.moe |
| GlobalComix | hi | MIXED | https://globalcomix.com |
| HentaiHand | hi | NSFW | https://hentaihand.com |
| Hitomi | hi | NSFW | https://hitomi.la |
| IndiManga | hi | MIXED | https://indimanga.in |
| Manga Ball | hi | MIXED | https://mangaball.net |
| Manga Million | hi | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | hi | MIXED | https://mangadex.org |
| MangaDot | hi | MIXED | https://mangadot.to |
| NamiComi | hi | SAFE | https://namicomi.com |
| Read Hindi Manga | hi | MIXED | https://readhindimanga.app |
| Toonsutra | hi | SAFE | https://www.toonsutra.com |
| XCOMIC | hi | MIXED | https://xcomic.me |
| Manga Million | hmn | SAFE | https://mangamillion.shueisha.co.jp |
| Dragon Ball Multiverse | hr | SAFE | https://www.dragonball-multiverse.com |
| Manga Million | hr | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | hr | MIXED | https://mangadex.org |
| MangaDot | hr | MIXED | https://mangadot.to |
| XCOMIC | hr | MIXED | https://xcomic.me |
| MangaDot | ht | MIXED | https://mangadot.to |
| 3Hentai | hu | NSFW | https://3hentai.net |
| Ahri Gallery | hu | NSFW | https://ahri-gallery.com |
| Akuma | hu | NSFW | https://akuma.moe |
| Comico.moe | hu | MIXED | https://comico.moe |
| Dragon Ball Multiverse | hu | SAFE | https://www.dragonball-multiverse.com |
| E-Hentai | hu | NSFW | https://e-hentai.org |
| GlobalComix | hu | MIXED | https://globalcomix.com |
| HentaiHand | hu | NSFW | https://hentaihand.com |
| Hitomi | hu | NSFW | https://hitomi.la |
| League of Legends | hu | SAFE | https://universe.leagueoflegends.com/hu_hu/comic |
| Manga Ball | hu | MIXED | https://mangaball.net |
| Manga Million | hu | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | hu | MIXED | https://mangadex.org |
| MangaDot | hu | MIXED | https://mangadot.to |
| NamiComi | hu | SAFE | https://namicomi.com |
| XCOMIC | hu | MIXED | https://xcomic.me |
| Yaoi.me | hu | NSFW | https://yaoi.me |
| Manga Million | hy | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | hy | MIXED | https://mangadot.to |
| 3Hentai | id | NSFW | https://3hentai.net |
| Akuma | id | NSFW | https://akuma.moe |
| CGBUM | id | MIXED | https://cgbum.com |
| Comico.moe | id | MIXED | https://comico.moe |
| Comikey | id | SAFE | https://comikey.com |
| DLsite | id | NSFW | https://www.dlsite.com |
| GlobalComix | id | MIXED | https://globalcomix.com |
| HentaiHand | id | NSFW | https://hentaihand.com |
| Hitomi | id | NSFW | https://hitomi.la |
| HOLONOMETRIA | id | SAFE | https://holoearth.com |
| Inkwell | id | MIXED | https://inkwelt.xyz |
| Kuro Manga | id | SAFE | https://kuromanga.id |
| Lunar Manga | id | MIXED | https://lunarx.cz |
| Manga Ball | id | MIXED | https://mangaball.net |
| Manga Club | id | SAFE | https://www.mangaclub.net |
| Manga Million | id | SAFE | https://mangamillion.shueisha.co.jp |
| MANGA Plus by SHUEISHA | id | SAFE | https://mangaplus.shueisha.co.jp |
| MANGA Plus TV (unoriginal) | id | MIXED | https://mangaplus.shueisha.tv |
| MangaDex | id | MIXED | https://mangadex.org |
| MangaDot | id | MIXED | https://mangadot.to |
| MangaToon (Limited) | id | SAFE | https://mangatoon.mobi |
| Manhuarm | id | MIXED | https://manhuarmtl.com |
| ManhwaLand.baby (unoriginal) | id | NSFW | https://www.manhwaland.baby |
| MyReadingManga | id | NSFW | https://myreadingmanga.info |
| NamiComi | id | SAFE | https://namicomi.com |
| Ngomik (unoriginal) | id | SAFE | https://02.ngomik.cc |
| PandaChaika | id | NSFW | https://panda.chaika.moe |
| Pramramadhan | id | MIXED | https://01.pramramadhan.my.id |
| Say Comics | id | MIXED | https://saycomic.com |
| SayManhwa | id | MIXED | https://saymanhwa.net |
| Story About Us | id | NSFW | https://storyabout-us.com |
| Swarm | id | MIXED | https://swarm.ws |
| The Library of Ohara | id | SAFE | https://thelibraryofohara.com |
| Toonsutra | id | SAFE | https://www.toonsutra.com |
| Webcomics | id | SAFE | https://webcomicsapp.com |
| XCOMIC | id | MIXED | https://xcomic.me |
| Yaoi.me | id | NSFW | https://yaoi.me |
| Manga Million | ig | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | ig | MIXED | https://mangadot.to |
| Manga Million | ilo | SAFE | https://mangamillion.shueisha.co.jp |
| 3Hentai | is | NSFW | https://3hentai.net |
| Manga Ball | is | MIXED | https://mangaball.net |
| Manga Million | is | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | is | MIXED | https://mangadot.to |
| XCOMIC | is | MIXED | https://xcomic.me |
| 3Hentai | it | NSFW | https://3hentai.net |
| Ahri Gallery | it | NSFW | https://ahri-gallery.com |
| Akuma | it | NSFW | https://akuma.moe |
| Anime GDR Club | it | SAFE | https://www.agcscanlation.it |
| AnimeShinigami | it | SAFE | https://www.animeshinigami.com |
| Beyond The Ataraxia | it | MIXED | https://www.beyondtheataraxia.com |
| Comic Fury | it | MIXED | https://comicfury.com |
| Comico.moe | it | MIXED | https://comico.moe |
| DDT Team | it | SAFE | https://ddt.hastateam.com |
| Dragon Ball Multiverse | it | SAFE | https://www.dragonball-multiverse.com |
| E-Hentai | it | NSFW | https://e-hentai.org |
| FSI Comics | it | NSFW | https://it.fsicomics.com |
| GlobalComix | it | MIXED | https://globalcomix.com |
| GTO The Great Site | it | SAFE | https://reader.gtothegreatsite.net |
| Hasta Team | it | SAFE | https://reader.hastateam.com |
| Hentai ITA | it | NSFW | https://hentai-ita.net |
| Hentai Zone | it | NSFW | https://hentaizone.me |
| HentaiArchive | it | NSFW | https://www.hentai-archive.com |
| HentaiFantasy | it | NSFW | https://hentaifantasy.it |
| HentaiHand | it | NSFW | https://hentaihand.com |
| Hitomi | it | NSFW | https://hitomi.la |
| Honeytoon | it | MIXED | https://honeytoon.com |
| Juin Jutsu Team Reader | it | SAFE | https://www.juinjutsureader.ovh |
| League of Legends | it | SAFE | https://universe.leagueoflegends.com/it_it/comic |
| LupiTeam | it | SAFE | https://lupiteam.net |
| Luscious | it | NSFW | https://www.luscious.net |
| Manga Ball | it | MIXED | https://mangaball.net |
| Manga Million | it | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | it | MIXED | https://mangadex.org |
| MangaDot | it | MIXED | https://mangadot.to |
| MangaTaro | it | MIXED | https://mangataro.org |
| MangaToon (Limited) | it | SAFE | https://it.mangatoon.mobi |
| Mangaworld | it | SAFE | https://www.mangaworld.me |
| MangaworldAdult | it | NSFW | https://www.mangaworldadult.org |
| Manhuarm | it | MIXED | https://manhuarmtl.com |
| MyReadingManga | it | NSFW | https://myreadingmanga.info |
| NamiComi | it | SAFE | https://namicomi.com |
| Niadd | it | MIXED | https://it.niadd.com |
| NIFTeam | it | SAFE | https://read-nifteam.info |
| NovelCool | it | MIXED | https://it.novelcool.com |
| PelaTeam | it | SAFE | https://pelateam.org |
| Phoenix Scans | it | SAFE | https://www.phoenixscans.com |
| PornPics | it | NSFW | https://www.pornpics.com |
| Shinobi Scans | it | SAFE | https://shinobiscans.com |
| Simply Hentai | it | NSFW | https://www.simply-hentai.com |
| The Library of Ohara | it | SAFE | https://thelibraryofohara.com |
| Toomics | it | NSFW | https://global.toomics.com |
| ToonSpace | it | NSFW | https://toon.space |
| TuttoAnimeManga | it | SAFE | https://tuttoanimemanga.net |
| Walpurgi Scan | it | SAFE | https://www.walpurgiscan.it |
| XCOMIC | it | MIXED | https://xcomic.me |
| Yaoi.me | it | NSFW | https://yaoi.me |
| ZeurelScan | it | SAFE | https://www.zeurelscan.com |
| 3Hentai | ja | NSFW | https://3hentai.net |
| Ahri Gallery | ja | NSFW | https://ahri-gallery.com |
| Akuma | ja | NSFW | https://akuma.moe |
| Alphapolis | ja | MIXED | https://www.alphapolis.co.jp |
| Ameba Manga | ja | MIXED | https://dokusho-ojikan.jp |
| Asacomi | ja | SAFE | https://asacomi.jp |
| AsmHentai | ja | NSFW | https://asmhentai.com |
| Beltoon | ja | NSFW | https://www.beltoon.jp |
| Bibibi Comic | ja | SAFE | https://bibibi-comic.com |
| Big Comics | ja | MIXED | https://bigcomics.jp |
| Booklista Studio | ja | SAFE | https://studio.booklista.co.jp |
| BookLive | ja | MIXED | https://booklive.jp |
| BookWalker Japan | ja | MIXED | https://bookwalker.jp |
| C'moA | ja | MIXED | https://www.cmoa.jp |
| Champion Cross | ja | SAFE | https://championcross.jp |
| Ciao Plus | ja | SAFE | https://ciao.shogakukan.co.jp |
| Cin.blue | ja | NSFW | https://cin.blue |
| CloudInsect | ja | SAFE | https://cloudinsect.com |
| CODA | ja | SAFE | https://coda-cj.jp |
| Comic Action | ja | SAFE | https://comic-action.com |
| Comic Boost | ja | SAFE | https://comic-boost.com |
| Comic Border | ja | SAFE | https://comicborder.com |
| Comic Days | ja | SAFE | https://comic-days.com |
| Comic Earth Star | ja | SAFE | https://comic-earthstar.com |
| Comic Festa | ja | MIXED | https://comic.iowl.jp |
| Comic Fury | ja | MIXED | https://comicfury.com |
| COMIC FUZ | ja | MIXED | https://comic-fuz.com |
| Comic Gardo | ja | SAFE | https://comic-gardo.com |
| Comic Grast | ja | SAFE | https://novema.jp |
| Comic Nettai | ja | SAFE | https://www.comicnettai.com |
| Comic Ogyaaa | ja | SAFE | https://comic-ogyaaa.com |
| Comic Pash | ja | SAFE | https://comicpash.jp |
| Comic Ride | ja | SAFE | https://comicride.jp |
| Comic Room Base | ja | SAFE | https://comic-room-base.com |
| Comic Ryu | ja | MIXED | https://comic-ryu.jp |
| Comic Seasons | ja | SAFE | https://comic-seasons.com |
| Comic Trail | ja | SAFE | https://comic-trail.com |
| Comic Y-OURs | ja | SAFE | https://comic-y-ours.com |
| Comico.moe | ja | MIXED | https://comico.moe |
| Comirela | ja | SAFE | https://comirela.com |
| Corocoro Online | ja | SAFE | https://www.corocoro.jp |
| Corona EX | ja | SAFE | https://to-corona-ex.com |
| CyComi | ja | SAFE | https://cycomi.com |
| DAYS NEO | ja | SAFE | https://daysneo.com |
| Digimon Web | ja | SAFE | https://digimon.net |
| DLsite | ja | NSFW | https://www.dlsite.com |
| DMM | ja | MIXED | https://book.dmm.com |
| Docomo | ja | SAFE | https://dbook.docomo.ne.jp |
| Dokiraw | ja | MIXED | https://dokiraw.site |
| Dragon Ball Multiverse | ja | SAFE | https://www.dragonball-multiverse.com |
| DreComi+ | ja | MIXED | https://drecomi-plus.jp |
| E-Hentai | ja | NSFW | https://e-hentai.org |
| eBookJapan | ja | MIXED | https://ebookjapan.yahoo.co.jp |
| FANZA | ja | MIXED | https://book.dmm.co.jp |
| Feel Web | ja | SAFE | https://feelweb.jp |
| FireCross | ja | SAFE | https://firecross.jp |
| Flower Comics | ja | SAFE | https://flowercomics.jp |
| FOD | ja | MIXED | https://manga.fod.fujitv.co.jp |
| G-Comi | ja | MIXED | https://g-comi.jp |
| Gangan Online | ja | SAFE | https://www.ganganonline.com |
| GANMA! | ja | SAFE | https://ganma.jp |
| GlobalComix | ja | MIXED | https://globalcomix.com |
| Goraku Web | ja | MIXED | https://gorakuweb.com |
| Hachiraw | ja | MIXED | https://hachiraw.net |
| Hakusensha e-net | ja | MIXED | https://www.hakusensha-e.net |
| Hana To Yume+ | ja | SAFE | https://hanayume.com |
| HAYA Comic | ja | SAFE | https://hayacomic.jp |
| Hentai-One | ja | NSFW | https://hentai-one.com |
| HentaiClap | ja | NSFW | https://hentaiclap.com |
| HentaiEnvy | ja | NSFW | https://hentaienvy.com |
| HentaiEra | ja | NSFW | https://hentaiera.com |
| HentaiFox | ja | NSFW | https://hentaifox.com |
| HentaiHand | ja | NSFW | https://hentaihand.com |
| HentaiRox | ja | NSFW | https://hentairox.com |
| HentaiRun | ja | NSFW | https://hentairun.com |
| HentaiZap | ja | NSFW | https://hentaizap.com |
| HERO'S Web | ja | SAFE | https://heros-web.com |
| Hitomi | ja | NSFW | https://hitomi.la |
| HOLONOMETRIA | ja | SAFE | https://holoearth.com |
| Honto | ja | MIXED | https://honto.jp |
| Ichicomi | ja | SAFE | https://ichicomi.com |
| Idol. gravureprincess .date | ja | NSFW | https://idol.gravureprincess.date |
| IMHentai | ja | NSFW | https://imhentai.xxx |
| J-N Books | ja | SAFE | https://comic.j-nbooks.jp |
| Jestful | ja | MIXED | https://jestful.net |
| Jmanga | ja | MIXED | https://jmanga.review |
| Jmanga.at | ja | MIXED | https://jmanga.at |
| Jump Rookie! | ja | SAFE | https://rookie.shonenjump.com |
| Jump Toon | ja | MIXED | https://jumptoon.com |
| KimiComi | ja | SAFE | https://kimicomi.com |
| Kiraboshi | ja | MIXED | https://kirapo.jp |
| KissLove | ja | MIXED | https://klz9.com |
| KissRaw | ja | MIXED | https://kissraw.com |
| Klmanga | ja | MIXED | https://klmanga.bond |
| Klto9 | ja | MIXED | https://klto9.com |
| Kmansin09 | ja | SAFE | https://kmansin09.top |
| Kumaraw | ja | MIXED | https://kumaraw.com |
| Kurage Bunch | ja | MIXED | https://kuragebunch.com |
| League of Legends | ja | SAFE | https://universe.leagueoflegends.com/ja_jp/comic |
| Lezhin Comics | ja | MIXED | https://lezhin.jp |
| Line Manga | ja | MIXED | https://manga.line.me |
| Love4u | ja | MIXED | https://love4u.net |
| Lunar Manga | ja | MIXED | https://lunarx.cz |
| Luscious | ja | NSFW | https://www.luscious.net |
| Magazine Pocket | ja | SAFE | https://pocket.shonenmagazine.com |
| MAGCOMI | ja | SAFE | https://magcomi.com |
| MagKan | ja | SAFE | https://kansai.mag-garden.co.jp |
| Manga Ball | ja | MIXED | https://mangaball.net |
| Manga Kingdom | ja | MIXED | https://comic.k-manga.jp |
| Manga Koma | ja | NSFW | https://mangakoma01.top |
| Manga Lotus (unoriginal) | ja | NSFW | https://mangalotus.com |
| Manga One | ja | SAFE | https://manga-one.com |
| MANGA Plus TV (unoriginal) | ja | MIXED | https://mangaplus.shueisha.tv |
| Manga Rw | ja | MIXED | https://mangarw.com |
| Manga Saison | ja | MIXED | https://mechacomi.jp |
| Manga SPA | ja | MIXED | https://mangaspa.nikkan-spa.jp |
| Manga Time Square | ja | SAFE | https://mangatime-square.com |
| Manga UP! (Japan) | ja | SAFE | https://www.manga-up.com |
| Manga Zegra | ja | SAFE | https://manga-zegra.com |
| Manga-5 | ja | SAFE | https://manga-5.com |
| Manga-Park | ja | MIXED | https://manga-park.com |
| Manga1000 | ja | MIXED | https://hachiraw.win |
| MangaBang Comics | ja | SAFE | https://comics.manga-bang.com |
| MangaBox | ja | MIXED | https://www.mangabox.me |
| MangaBu | ja | SAFE | https://mangabu.jp |
| MangaDex | ja | MIXED | https://mangadex.org |
| MangaDot | ja | MIXED | https://mangadot.to |
| MangaFire | ja | MIXED | https://mangafire.to |
| MangaKuro | ja | MIXED | https://mangakuro.net |
| Mangalt | ja | SAFE | https://mangalt.jp |
| MangaMee | ja | SAFE | https://manga-mee.jp |
| MangaMeets | ja | SAFE | https://manga-meets.jp |
| MangaNo | ja | SAFE | https://manga-no.com |
| MangaRaw | ja | MIXED | https://mangaraw.co.uk |
| Mangaraw.ai | ja | MIXED | https://mangaraw.ai |
| Mangaraw.best | ja | MIXED | https://mangaraw.best |
| Mangaraw.ink | ja | MIXED | https://mangaraw.ink |
| MangaRawJP | ja | MIXED | https://mangarawjp.net |
| Mangaruu | ja | MIXED | https://mangaruu.com |
| MayoTune | ja | SAFE | https://mayochuu.xyz |
| Mecha Comic | ja | MIXED | https://mechacomic.jp |
| Mokuro | ja | MIXED | https://mokuro.moe |
| momon:GA | ja | NSFW | https://momon-ga.la |
| Music Book Japan | ja | MIXED | https://music-book.jp |
| MyReadingManga | ja | NSFW | https://myreadingmanga.info |
| Nami Comic | ja | MIXED | https://namicomic.jp |
| NamiComi | ja | SAFE | https://namicomi.com |
| NHentai | ja | NSFW | https://nhentai.net |
| nHentai.com (unoriginal) | ja | NSFW | https://nhentai.com |
| NHentai.to | ja | NSFW | https://nhentai.to |
| NHentai.website | ja | NSFW | https://nhentai.website |
| NHentai.xxx | ja | NSFW | https://nhentai.xxx |
| Nicomanga | ja | MIXED | https://nicomanga.com |
| Nicovideo Seiga | ja | SAFE | https://sp.manga.nicovideo.jp |
| NihonKuni | ja | MIXED | https://nihonkuni.com |
| Nikkangecchan | ja | SAFE | https://nikkangecchan.jp |
| Ohta Web Comic | ja | MIXED | https://webcomic.ohtabooks.com |
| OniSaga | ja | MIXED | https://onisaga.com |
| Our Feel | ja | SAFE | https://ourfeel.jp |
| PandaChaika | ja | NSFW | https://panda.chaika.moe |
| Pash Up! | ja | SAFE | https://pash-up.jp |
| PiaComic | ja | MIXED | https://piacomic.jp |
| Piccoma | ja | MIXED | https://piccoma.com |
| PIE COMICS | ja | SAFE | https://comics.pie.co.jp |
| Pixiv | ja | MIXED | https://www.pixiv.net |
| Pixivコミック | ja | MIXED | https://comic.pixiv.net |
| PornPics | ja | NSFW | https://www.pornpics.com |
| Pururin | ja | NSFW | https://pururin.me |
| Raw Otaku | ja | MIXED | https://rawotaku.com |
| Raw UwU | ja | MIXED | https://rawuwu.net |
| Raw1001 | ja | MIXED | https://raw1001.net |
| Raw18 | ja | NSFW | https://raw18.moe |
| RawBaka | ja | MIXED | https://rawbaka.site |
| Rawdevart.art | ja | MIXED | https://rawdevart.art |
| Rawfree | ja | MIXED | https://rawfree.mobi |
| RawINU | ja | MIXED | https://rawinu.com |
| Rawkuma | ja | MIXED | https://rawkuma.net |
| RawLazy | ja | MIXED | https://rawlazy.io |
| RawSakura | ja | MIXED | https://rawsakura.org |
| Reader Store | ja | MIXED | https://ebookstore.sony.jp |
| RimacomiPlus | ja | SAFE | https://rimacomiplus.jp |
| Say Comics | ja | MIXED | https://saycomic.com |
| SayManhwa | ja | MIXED | https://saymanhwa.net |
| Sen Manga | ja | MIXED | https://raw.senmanga.com |
| Shonen Jump+ | ja | SAFE | https://shonenjumpplus.com |
| Simply Hentai | ja | NSFW | https://www.simply-hentai.com |
| Sokuyomi | ja | MIXED | https://sokuyomi.jp |
| SoraRaw | ja | MIXED | https://soraraw.com |
| SpoilerPlus | ja | MIXED | https://spoilerplus.sc |
| SpoilerPlus (unoriginal) | ja | MIXED | https://spoilerplus.ac |
| Sugo Comics | ja | MIXED | https://nadeshiko-shoten.jp |
| Sunday Web Every | ja | MIXED | https://www.sunday-webry.com |
| Syosetu (Unoriginal) | ja | MIXED | https://syosetu.pink |
| TakeComic | ja | SAFE | https://takecomic.jp |
| Tonari no Young Jump | ja | SAFE | https://tonarinoyj.jp |
| Toomics | ja | NSFW | https://global.toomics.com |
| ToonSpace | ja | NSFW | https://toon.space |
| Torch Comics | ja | SAFE | https://to-ti.in |
| Twi4 | ja | SAFE | https://sai-zen-sen.jp/comics/twi4 |
| U-NEXT | ja | MIXED | https://video.unext.jp |
| WeLoveManga | ja | MIXED | https://weloma.net |
| XCOMIC | ja | MIXED | https://xcomic.me |
| Yaoi Manga Online | ja | NSFW | https://yaoimangaonline.com |
| Yaoi.me | ja | NSFW | https://yaoi.me |
| Yomonga | ja | SAFE | https://www.yomonga.com |
| Young Animal | ja | MIXED | https://younganimal.com |
| Young Champion | ja | MIXED | https://youngchampion.jp |
| Young Jump+ | ja | SAFE | https://ynjn.jp |
| Zebrack | ja | MIXED | https://zebrack-comic.shueisha.co.jp |
| Zenon | ja | SAFE | https://comic-zenon.com |
| Zerosum Online | ja | SAFE | https://zerosumonline.com |
| がうがうモンスター＋ | ja | SAFE | https://gaugau.futabanet.jp |
| やわらかスピリッツ | ja | MIXED | https://yawaspi.com |
| カドコミ | ja | MIXED | https://comic-walker.com |
| ヌキブックス | ja | NSFW | https://nukibooks.com |
| マンガほっと | ja | MIXED | https://web.mangahot.jp |
| マンガ図書館Z | ja | SAFE | https://www.mangaz.com |
| ヤンマガ（グラビア） | ja | MIXED | https://yanmaga.jp |
| ヤンマガ（マンガ） | ja | MIXED | https://yanmaga.jp |
| ワンパンマン | ja | SAFE | https://galaxyheavyblow.web.fc2.com |
| 電脳マヴォ | ja | MIXED | https://mavo.takekuma.jp |
| 3Hentai | jv | NSFW | https://3hentai.net |
| Akuma | jv | NSFW | https://akuma.moe |
| HentaiHand | jv | NSFW | https://hentaihand.com |
| Hitomi | jv | NSFW | https://hitomi.la |
| MangaDex | jv | MIXED | https://mangadex.org |
| MangaDot | jv | MIXED | https://mangadot.to |
| nHentai.com (unoriginal) | jv | NSFW | https://nhentai.com |
| XCOMIC | jv | MIXED | https://xcomic.me |
| Manga Million | ka | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | ka | MIXED | https://mangadex.org |
| MangaDot | ka | MIXED | https://mangadot.to |
| Manraku | ka | MIXED | https://manraku.ge |
| XCOMIC | ka | MIXED | https://xcomic.me |
| MangaDex | kk | MIXED | https://mangadex.org |
| MangaDot | kk | MIXED | https://mangadot.to |
| XCOMIC | kk | MIXED | https://xcomic.me |
| Manga Million | km | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | km | MIXED | https://mangadot.to |
| XCOMIC | km | MIXED | https://xcomic.me |
| Manga Ball | kn | MIXED | https://mangaball.net |
| Manga Million | kn | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | kn | MIXED | https://mangadot.to |
| Toonsutra | kn | SAFE | https://www.toonsutra.com |
| 11toon | ko | MIXED | https://www.11toon.com |
| 3Hentai | ko | NSFW | https://3hentai.net |
| Ahri Gallery | ko | NSFW | https://ahri-gallery.com |
| Akuma | ko | NSFW | https://akuma.moe |
| Anytoon | ko | MIXED | https://m.anytoon.co.kr |
| Bomtoon | ko | NSFW | https://www.bomtoon.com |
| CloudInsect | ko | SAFE | https://cloudinsect.com |
| Comico.moe | ko | MIXED | https://comico.moe |
| Cookmana | ko | NSFW | https://cookmana12.com |
| DLsite | ko | NSFW | https://www.dlsite.com |
| Dragon Ball Multiverse | ko | SAFE | https://www.dragonball-multiverse.com |
| E-Hentai | ko | NSFW | https://e-hentai.org |
| GlobalComix | ko | MIXED | https://globalcomix.com |
| GoodToon | ko | MIXED | https://www.goodtoon018.com |
| Hentai20.ink (unoriginal) | ko | NSFW | https://www.hentai20.ink |
| HentaiClap | ko | NSFW | https://hentaiclap.com |
| HentaiEnvy | ko | NSFW | https://hentaienvy.com |
| HentaiEra | ko | NSFW | https://hentaiera.com |
| HentaiFox | ko | NSFW | https://hentaifox.com |
| HentaiHand | ko | NSFW | https://hentaihand.com |
| HentaiRun | ko | NSFW | https://hentairun.com |
| HentaiZap | ko | NSFW | https://hentaizap.com |
| Hitomi | ko | NSFW | https://hitomi.la |
| IMHentai | ko | NSFW | https://imhentai.xxx |
| KakaoPage | ko | MIXED | https://page.kakao.com |
| League of Legends | ko | SAFE | https://universe.leagueoflegends.com/ko_kr/comic |
| Lezhin Comics | ko | MIXED | https://www.lezhin.com |
| Luscious | ko | NSFW | https://www.luscious.net |
| Manga Ball | ko | MIXED | https://mangaball.net |
| Manga Lotus (unoriginal) | ko | NSFW | https://mangalotus.com |
| MangaDex | ko | MIXED | https://mangadex.org |
| MangaDot | ko | MIXED | https://mangadot.to |
| MangaForFree.net | ko | NSFW | https://mangaforfree.net |
| Manhwa18.cc | ko | NSFW | https://manhwa18.cc |
| ManhwaClub.net | ko | NSFW | https://manhwaclub.net |
| Mcomics | ko | MIXED | https://www.mcomics.co.kr |
| MooToon | ko | MIXED | https://m.mootoon.co.kr |
| Mr. Blue | ko | MIXED | https://m.mrblue.com |
| MyReadingManga | ko | NSFW | https://myreadingmanga.info |
| NamiComi | ko | SAFE | https://namicomi.com |
| Naver Webtoon | ko | SAFE | https://comic.naver.com |
| Naver Webtoon Best Challenge | ko | SAFE | https://comic.naver.com |
| Naver Webtoon Challenge | ko | SAFE | https://comic.naver.com |
| Newtoki (SBXH) | ko | MIXED | https://sbxh9.com |
| NewXToon | ko | MIXED | https://newxtoon5.com |
| NHentai.to | ko | NSFW | https://nhentai.to |
| PandaToons | ko | MIXED | https://pandatoons.com |
| Pixiv | ko | MIXED | https://www.pixiv.net |
| Qtoon | ko | MIXED | https://m.qtoon.co.kr |
| RawDEX | ko | NSFW | https://rawdex.net |
| RidiBooks | ko | MIXED | https://ridibooks.com |
| Simply Hentai | ko | NSFW | https://www.simply-hentai.com |
| Swarm | ko | MIXED | https://swarm.ws |
| Toomics | ko | NSFW | https://global.toomics.com |
| Toomics Korea | ko | MIXED | https://m.toomics.com |
| Toonkor | ko | MIXED | https://019.toonkor.net |
| ToonSpace | ko | NSFW | https://toon.space |
| Toptoon | ko | MIXED | https://toptoon.com |
| XCOMIC | ko | MIXED | https://xcomic.me |
| Yaoi Manga Online | ko | NSFW | https://yaoimangaonline.com |
| Yaoi.me | ko | NSFW | https://yaoi.me |
| 小黄书 | ko | NSFW | https://kr.xchina.co |
| 고래툰 (unoriginal) | ko | MIXED | https://010.grtoon.com |
| 나미툰 | ko | MIXED | https://namee134.asia |
| 뉴툰 (unoriginal) | ko | MIXED | https://newtoon336.asia |
| 늑대닷컴 - 만화책 | ko | MIXED | https://wfwf567.com |
| 늑대닷컴 - 웹툰 | ko | MIXED | https://wfwf567.com |
| 뚜툰 | ko | MIXED | https://ddtoon36.com |
| 마나코 | ko | MIXED | https://012.manakor.com |
| 마루마루 | ko | MIXED | https://marumaru112.com |
| 망가24 | ko | NSFW | https://ko.manga24.net |
| 망가토끼 | ko | NSFW | https://mg.mangatoki2.com |
| 블랙툰 | ko | MIXED | https://001.blacktoon573.com |
| 짭툰 | ko | MIXED | https://www.jjaptoon011.com |
| 코믹툰툰 (unoriginal) | ko | MIXED | https://comictt12.com |
| Manga Million | ko-KR | SAFE | https://mangamillion.shueisha.co.jp |
| Manga Million | kok | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | ku | MIXED | https://mangadot.to |
| MangaDot | ky | MIXED | https://mangadot.to |
| 3Hentai | la | NSFW | https://3hentai.net |
| Dragon Ball Multiverse | la | SAFE | https://www.dragonball-multiverse.com |
| HentaiHand | la | NSFW | https://hentaihand.com |
| Manga Million | la | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | la | MIXED | https://mangadex.org |
| MangaDot | la | MIXED | https://mangadot.to |
| nHentai.com (unoriginal) | la | NSFW | https://nhentai.com |
| XCOMIC | la | MIXED | https://xcomic.me |
| Manga Million | lb | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | lb | MIXED | https://mangadot.to |
| Manga Million | lg | SAFE | https://mangamillion.shueisha.co.jp |
| Dragon Ball Multiverse | lmo | SAFE | https://www.dragonball-multiverse.com |
| Manga Million | ln | SAFE | https://mangamillion.shueisha.co.jp |
| Manga Million | lo | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | lo | MIXED | https://mangadot.to |
| Comico.moe | lt | MIXED | https://comico.moe |
| Dragon Ball Multiverse | lt | SAFE | https://www.dragonball-multiverse.com |
| Manga Million | lt | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | lt | MIXED | https://mangadex.org |
| MangaDot | lt | MIXED | https://mangadot.to |
| XCOMIC | lt | MIXED | https://xcomic.me |
| Manga Million | lus | SAFE | https://mangamillion.shueisha.co.jp |
| Manga Million | lv | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | lv | MIXED | https://mangadot.to |
| XCOMIC | lv | MIXED | https://xcomic.me |
| Manga Million | mai | SAFE | https://mangamillion.shueisha.co.jp |
| Manga Million | mg | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | mg | MIXED | https://mangadot.to |
| Manga Million | mi | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | mi | MIXED | https://mangadot.to |
| Manga Million | mk | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | mk | MIXED | https://mangadot.to |
| Manga Ball | ml | MIXED | https://mangaball.net |
| Manga Million | ml | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | ml | MIXED | https://mangadot.to |
| Toonsutra | ml | SAFE | https://www.toonsutra.com |
| XCOMIC | ml | MIXED | https://xcomic.me |
| HentaiHand | mn | NSFW | https://hentaihand.com |
| Manga Million | mn | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | mn | MIXED | https://mangadex.org |
| MangaDot | mn | MIXED | https://mangadot.to |
| nHentai.com (unoriginal) | mn | NSFW | https://nhentai.com |
| XCOMIC | mn | MIXED | https://xcomic.me |
| Yaoi.me | mn | NSFW | https://yaoi.me |
| Manga Million | mni | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | mo | MIXED | https://mangadot.to |
| XCOMIC | mo | MIXED | https://xcomic.me |
| Manga Million | mr | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | mr | MIXED | https://mangadot.to |
| Toonsutra | mr | SAFE | https://www.toonsutra.com |
| XCOMIC | mr | MIXED | https://xcomic.me |
| Comico.moe | ms | MIXED | https://comico.moe |
| GlobalComix | ms | MIXED | https://globalcomix.com |
| Manga Ball | ms | MIXED | https://mangaball.net |
| Manga Million | ms | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | ms | MIXED | https://mangadex.org |
| MangaDot | ms | MIXED | https://mangadot.to |
| NamiComi | ms | SAFE | https://namicomi.com |
| XCOMIC | ms | MIXED | https://xcomic.me |
| Manga Million | mt | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | mt | MIXED | https://mangadot.to |
| Manga Million | mww | SAFE | https://mangamillion.shueisha.co.jp |
| 3Hentai | my | NSFW | https://3hentai.net |
| Comico.moe | my | MIXED | https://comico.moe |
| Manga Million | my | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | my | MIXED | https://mangadex.org |
| MangaDot | my | MIXED | https://mangadot.to |
| XCOMIC | my | MIXED | https://xcomic.me |
| Manga Ball | ne | MIXED | https://mangaball.net |
| Manga Million | ne | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | ne | MIXED | https://mangadex.org |
| MangaDot | ne | MIXED | https://mangadot.to |
| XCOMIC | ne | MIXED | https://xcomic.me |
| 3Hentai | nl | NSFW | https://3hentai.net |
| Ahri Gallery | nl | NSFW | https://ahri-gallery.com |
| Akuma | nl | NSFW | https://akuma.moe |
| Comico.moe | nl | MIXED | https://comico.moe |
| Dragon Ball Multiverse | nl | SAFE | https://www.dragonball-multiverse.com |
| E-Hentai | nl | NSFW | https://e-hentai.org |
| GlobalComix | nl | MIXED | https://globalcomix.com |
| HentaiHand | nl | NSFW | https://hentaihand.com |
| Manga Ball | nl | MIXED | https://mangaball.net |
| Manga Million | nl | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | nl | MIXED | https://mangadex.org |
| MangaDot | nl | MIXED | https://mangadot.to |
| XCOMIC | nl | MIXED | https://xcomic.me |
| Comico.moe | no | MIXED | https://comico.moe |
| Dragon Ball Multiverse | no | SAFE | https://www.dragonball-multiverse.com |
| Manga Ball | no | MIXED | https://mangaball.net |
| Manga Million | no | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | no | MIXED | https://mangadex.org |
| MangaDot | no | MIXED | https://mangadot.to |
| XCOMIC | no | MIXED | https://xcomic.me |
| E-Hentai | none | NSFW | https://e-hentai.org |
| Manga Million | nso | SAFE | https://mangamillion.shueisha.co.jp |
| Manga Million | ny | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | ny | MIXED | https://mangadot.to |
| Manga Million | or | SAFE | https://mangamillion.shueisha.co.jp |
| Comic Fury | other | MIXED | https://comicfury.com |
| Comic Fury (No Text) | other | MIXED | https://comicfury.com |
| Cubari | other | SAFE | https://cubari.moe |
| E-Hentai | other | NSFW | https://e-hentai.org |
| FoolSlide Customizable | other | SAFE | https://127.0.0.1 |
| HentaiHand | other | NSFW | https://hentaihand.com |
| Luscious | other | NSFW | https://www.luscious.net |
| nHentai.com (unoriginal) | other | NSFW | https://nhentai.com |
| XCOMIC | other | MIXED | https://xcomic.me |
| Manga Million | pa | SAFE | https://mangamillion.shueisha.co.jp |
| 3Hentai | pl | NSFW | https://3hentai.net |
| Ahri Gallery | pl | NSFW | https://ahri-gallery.com |
| Akuma | pl | NSFW | https://akuma.moe |
| Comic Fury | pl | MIXED | https://comicfury.com |
| Comico.moe | pl | MIXED | https://comico.moe |
| Dragon Ball Multiverse | pl | SAFE | https://www.dragonball-multiverse.com |
| E-Hentai | pl | NSFW | https://e-hentai.org |
| GlobalComix | pl | MIXED | https://globalcomix.com |
| HentaiHand | pl | NSFW | https://hentaihand.com |
| Hitomi | pl | NSFW | https://hitomi.la |
| League of Legends | pl | SAFE | https://universe.leagueoflegends.com/pl_pl/comic |
| Magical Translators | pl | SAFE | https://mahoushoujobu.com |
| Manga Ball | pl | MIXED | https://mangaball.net |
| Manga Million | pl | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | pl | MIXED | https://mangadex.org |
| MangaDot | pl | MIXED | https://mangadot.to |
| NamiComi | pl | SAFE | https://namicomi.com |
| Simply Hentai | pl | NSFW | https://www.simply-hentai.com |
| Swarm | pl | MIXED | https://swarm.ws |
| XCOMIC | pl | MIXED | https://xcomic.me |
| Yaoi.me | pl | NSFW | https://yaoi.me |
| MangaDot | ps | MIXED | https://mangadot.to |
| 3Hentai | pt | NSFW | https://3hentai.net |
| Akuma | pt | NSFW | https://akuma.moe |
| BenDezOmniHero | pt | SAFE | https://bendezomnihero.blogspot.com |
| Comico.moe | pt | MIXED | https://comico.moe |
| Dragon Ball Multiverse | pt | SAFE | https://www.dragonball-multiverse.com |
| GlobalComix | pt | MIXED | https://globalcomix.com |
| Hentai Comics | pt | NSFW | https://hentaicomics.biz |
| Hentai Fusion | pt | NSFW | https://hentaifusion.me |
| Hentai Kai | pt | NSFW | https://hentaikai.com |
| Hitomi | pt | NSFW | https://hitomi.la |
| Manga Million | pt | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | pt | MIXED | https://mangadex.org |
| MangaDot | pt | MIXED | https://mangadot.to |
| MangaFire | pt | MIXED | https://mangafire.to |
| NamiComi | pt | SAFE | https://namicomi.com |
| OniSaga | pt | MIXED | https://onisaga.com |
| Revistas e Quadrinhos | pt | NSFW | https://revistasequadrinhos.com |
| Say Comics | pt | MIXED | https://saycomic.com |
| SayManhwa | pt | MIXED | https://saymanhwa.net |
| SexKomix2 | pt | NSFW | https://sexkomix2.com |
| ToonSpace | pt | NSFW | https://toon.space |
| Toonsutra | pt | SAFE | https://www.toonsutra.com |
| Webcomics | pt | SAFE | https://webcomicsapp.com |
| XCOMIC | pt | MIXED | https://xcomic.me |
| Yaoi.me | pt | NSFW | https://yaoi.me |
| Acervo Hentai | pt-BR | NSFW | https://acervohentai.com |
| AcervoEremita | pt-BR | MIXED | https://acervoeremita.com |
| Ahri Gallery | pt-BR | NSFW | https://ahri-gallery.com |
| Akaito Mangás | pt-BR | MIXED | https://akaitomangas.com |
| Amuy | pt-BR | MIXED | https://apenasmaisumyaoi.com |
| AnimeXNovel | pt-BR | SAFE | https://www.animexnovel.com |
| Animy | pt-BR | MIXED | https://animy.net |
| Apenas Uma Fã | pt-BR | SAFE | https://apenasuma-fa.blogspot.com |
| Argos Comics | pt-BR | SAFE | https://aniargos.com |
| Argos Scan | pt-BR | SAFE | https://argoscomics.online |
| Arthur Scan | pt-BR | SAFE | https://arthurscan.xyz |
| Astratoons | pt-BR | SAFE | https://astratoons.com |
| Bakai | pt-BR | NSFW | https://bakai.org |
| Baozinho | pt-BR | MIXED | https://baozinho.com |
| Black Paradise | pt-BR | NSFW | https://blackparadiseyaoi.com |
| Blackout Comics | pt-BR | NSFW | https://blackoutcomics.com |
| Blitz Toons | pt-BR | MIXED | https://blitztoons.com |
| Boruto Explorer | pt-BR | SAFE | https://leitor.borutoexplorer.com.br |
| BR Yaoi | pt-BR | NSFW | https://bryaoi.com |
| Brasil Hentai | pt-BR | NSFW | https://brasilhentai.com |
| BRScans | pt-BR | MIXED | https://brscans.vercel.app |
| Café com Yaoi | pt-BR | MIXED | https://cafecomyaoi.com.br |
| Capitoons | pt-BR | SAFE | https://capitoons.com |
| CapivaraTradutor | pt-BR | MIXED | https://capivaratradutor.com |
| Cerise Scan | pt-BR | MIXED | https://loverstoon.net |
| CloudInsect | pt-BR | SAFE | https://cloudinsect.com |
| Comic Fury | pt-BR | MIXED | https://comicfury.com |
| Comico.moe | pt-BR | MIXED | https://comico.moe |
| Comikey | pt-BR | SAFE | https://comikey.com |
| Comikey Brasil | pt-BR | SAFE | https://br.comikey.com |
| Coven Scan | pt-BR | NSFW | https://covendasbruxonas.com |
| D9 Comics | pt-BR | SAFE | https://d9comics.com |
| DLsite | pt-BR | NSFW | https://www.dlsite.com |
| Dragon Ball Multiverse | pt-BR | SAFE | https://www.dragonball-multiverse.com |
| Drope Scan | pt-BR | SAFE | https://beta.dropescan.com |
| Duo Scans | pt-BR | SAFE | https://duoscanlators.blogspot.com |
| E-Hentai | pt-BR | NSFW | https://e-hentai.org |
| Ego Toons | pt-BR | MIXED | https://egotoons.com |
| Euphoria Scan | pt-BR | NSFW | https://euphoriascan.com |
| ExHentai.net.br | pt-BR | NSFW | https://exhentai.net.br |
| Fenix Project | pt-BR | NSFW | https://fenixproject.website |
| Fleur Blanche | pt-BR | NSFW | https://squadxfbs.com |
| Fliptru | pt-BR | NSFW | https://fliptru.com.br |
| FlowerManga.net | pt-BR | MIXED | https://flowermangas.net |
| FSI Comics | pt-BR | NSFW | https://pt.fsicomics.com |
| Funktoon | pt-BR | MIXED | https://funktoon.com |
| GALAX Scans | pt-BR | MIXED | https://galaxscanlator.blogspot.com |
| Geass Comics | pt-BR | MIXED | https://geasscomics.xyz |
| Gibiverso | pt-BR | SAFE | https://gibiverso.com |
| GlobalComix | pt-BR | MIXED | https://globalcomix.com |
| Hanami Heaven | pt-BR | NSFW | https://hanamiheaven.org |
| Hanmokku Scan | pt-BR | MIXED | https://hanmokkuscan.blogspot.com |
| Hentai da Tia | pt-BR | NSFW | https://hentaidatia.com |
| Hentai Season | pt-BR | NSFW | https://hentaiseason.com |
| Hentai Teca | pt-BR | NSFW | https://hentaiteca.online |
| Hentai Teca.net | pt-BR | NSFW | https://hentaiteca.net |
| Hentai Tokyo | pt-BR | NSFW | https://hentaitokyo.net |
| Hentai Yaoi | pt-BR | NSFW | https://hentaiyaoi.net |
| HentaiHand | pt-BR | NSFW | https://hentaihand.com |
| Hipercool | pt-BR | NSFW | https://lerhentais.com |
| Hipertoon | pt-BR | MIXED | https://hipertoon.com |
| Honeytoon | pt-BR | MIXED | https://honeytoon.com |
| Hora Hentai | pt-BR | NSFW | https://horahentai.com |
| Hot Cabaret Scan | pt-BR | MIXED | https://hotcabaretscan.com |
| HQ de Sexo | pt-BR | NSFW | https://www.hqdesexo.com |
| HQ Now! | pt-BR | SAFE | https://www.hq-now.com |
| Hunters Scan | pt-BR | MIXED | https://readhunters.xyz |
| Inkapk | pt-BR | NSFW | https://inka.noveltraduz.com |
| Instahentai | pt-BR | NSFW | https://instahentai.com |
| Kaktustoon | pt-BR | SAFE | https://kaktustoon.com |
| Kami Sama Explorer | pt-BR | SAFE | https://leitor.kamisama.com.br |
| KariKari | pt-BR | MIXED | https://karikari.app |
| KuroMangas | pt-BR | SAFE | https://kuromangas.com |
| Lapkzone | pt-BR | NSFW | https://lapkzone.com |
| League of Legends | pt-BR | SAFE | https://universe.leagueoflegends.com/pt_br/comic |
| Lector Hentai | pt-BR | NSFW | https://lectorhentai.com |
| Leitor de Mangas | pt-BR | MIXED | https://leitordemangas.com |
| Leitor Reverse | pt-BR | SAFE | https://leitorreverse.blogspot.com |
| Leitura Mangá | pt-BR | MIXED | https://leituramanga.net |
| Ler 999 | pt-BR | SAFE | https://ler999.blogspot.com |
| Little Tyrant | pt-BR | MIXED | https://tiraninha.world |
| Lura Toon | pt-BR | MIXED | https://luratoons.net |
| Luscious | pt-BR | NSFW | https://www.luscious.net |
| Lycan Toons | pt-BR | SAFE | https://lycantoons.com |
| Maid Scan | pt-BR | MIXED | https://empreguetes.wtf |
| Manga Ball | pt-BR | MIXED | https://mangaball.net |
| Manga Club | pt-BR | SAFE | https://www.mangaclub.net |
| Manga Livre Blog | pt-BR | SAFE | https://mangalivre.blog |
| Manga Livre.to | pt-BR | MIXED | https://mangalivre.to |
| Manga Million | pt-BR | SAFE | https://mangamillion.shueisha.co.jp |
| Manga Multi | pt-BR | SAFE | https://www.mangamulti.com |
| Manga NXY | pt-BR | MIXED | https://manganyx.com |
| Manga Online | pt-BR | MIXED | https://mangabr.blog |
| MANGA Plus by SHUEISHA | pt-BR | SAFE | https://mangaplus.shueisha.co.jp |
| Manga Stop | pt-BR | MIXED | https://mangastop.net |
| MangaDash | pt-BR | MIXED | https://mangadash.net |
| MangaDex | pt-BR | MIXED | https://mangadex.org |
| MangaDot | pt-BR | MIXED | https://mangadot.to |
| MangaFire | pt-BR | MIXED | https://mangafire.to |
| MangaFlix | pt-BR | MIXED | https://mangaflix.net |
| Mangas Brasuka | pt-BR | MIXED | https://mangasbrasuka.org |
| MangaTaro | pt-BR | MIXED | https://mangataro.org |
| MangaToon (Limited) | pt-BR | SAFE | https://mangatoon.mobi |
| ManGeek | pt-BR | MIXED | https://mangeek.app |
| Mango Toons | pt-BR | SAFE | https://mangotoons.com |
| Manhastro | pt-BR | NSFW | https://manhastro.net |
| Manhuarm | pt-BR | MIXED | https://manhuarmtl.com |
| Mediocre Toons | pt-BR | MIXED | https://laranjatoons.com |
| MegaHentai | pt-BR | NSFW | https://megahentai.biz |
| Miau Scan | pt-BR | MIXED | https://leer.lectovela.com |
| MiniTwo Scan | pt-BR | MIXED | https://minitwoscan.com |
| Monte Tai | pt-BR | SAFE | https://montetaiscanlator.xyz |
| MR Tenzus | pt-BR | NSFW | https://mrtenzus.com |
| Mugiwaras Oficial | pt-BR | MIXED | https://mugiwarasoficial.org |
| Muito Hentai | pt-BR | NSFW | https://www.muitohentai.com |
| Mundo Hentai | pt-BR | NSFW | https://mundohentaioficial.com |
| MyReadingManga | pt-BR | NSFW | https://myreadingmanga.info |
| NamiComi | pt-BR | SAFE | https://namicomi.com |
| Nebulosa Scan | pt-BR | MIXED | https://nebulosascan.com |
| Nexus Mangás | pt-BR | MIXED | https://www.nexusmangas.com |
| Nexus Toons | pt-BR | MIXED | https://nexustoons.com |
| Niadd | pt-BR | MIXED | https://br.niadd.com |
| Ninja Scan | pt-BR | SAFE | https://ninjacomics.xyz |
| Nocturne Summer | pt-BR | MIXED | https://nocfsb.com |
| NovelCool | pt-BR | MIXED | https://br.novelcool.com |
| NoxManga | pt-BR | MIXED | https://noxmangas.org |
| OneReader | pt-BR | MIXED | https://onereader.net |
| OniSaga | pt-BR | MIXED | https://onisaga.com |
| PALScans | pt-BR | SAFE | https://palscans.org |
| Panda Suki | pt-BR | MIXED | https://pandasuki.net |
| Pink Rosa | pt-BR | SAFE | https://scanpinkrosa.blogspot.com |
| Pink Sea Unicorn | pt-BR | NSFW | https://psunicorn.com |
| PizzariaScan | pt-BR | MIXED | https://pizzariacomics.com |
| Pluma Comics | pt-BR | SAFE | https://plumacomics.cloud |
| Point Zero Toons | pt-BR | SAFE | https://kitsuneyako.com |
| Portal Yaoi | pt-BR | NSFW | https://portalyaoi.com |
| Qtoon (unoriginal) | pt-BR | MIXED | https://qtoon.org |
| Quadrinhos de Sexo | pt-BR | NSFW | https://www.quadrinhosdesexo.com |
| RF Dragon Scan | pt-BR | SAFE | https://rfdragonscan.net |
| Risentoons | pt-BR | MIXED | https://risentoons.xyz |
| Roxinha | pt-BR | MIXED | https://roxinha.online |
| Sagrado Império da Britannia | pt-BR | SAFE | https://imperiodabritannia.net |
| Saikai Scan | pt-BR | SAFE | https://housesaikai.net |
| Sakura Mangás | pt-BR | NSFW | https://sakuramangas.org |
| Shirai Scans | pt-BR | MIXED | https://shiraixis.space |
| Solo Scanlator | pt-BR | SAFE | https://solooscan.blogspot.com |
| SpectralX | pt-BR | NSFW | https://spectralx.site |
| Super Ecchi | pt-BR | NSFW | https://superecchi.com |
| Super Hentai | pt-BR | NSFW | https://superhentai.blog |
| SuperHQ | pt-BR | NSFW | https://www.superhq.net |
| Swarm | pt-BR | MIXED | https://swarm.ws |
| Taimu Mangas | pt-BR | MIXED | https://beta.taimumangas.com |
| Taiyō | pt-BR | MIXED | https://taiyo.moe |
| Tankou Hentai | pt-BR | NSFW | https://tankouhentai.com |
| Tao Sect | pt-BR | MIXED | https://taosect.com |
| Temaki mangás | pt-BR | NSFW | https://temakimangas.blogspot.com |
| The Hentai | pt-BR | NSFW | https://thehentai.net |
| Tia Manhwa | pt-BR | NSFW | https://tiamanhwa.com |
| Timeline Comics | pt-BR | MIXED | https://timelinecomics.blogspot.com |
| Toomics | pt-BR | NSFW | https://global.toomics.com |
| ToonBr | pt-BR | SAFE | https://beta.toonbr.com |
| ToonLivre | pt-BR | MIXED | https://toonlivre.net |
| Traduções do Lipe | pt-BR | SAFE | https://traducoesdolipe.blogspot.com |
| Tsundoku Traduções | pt-BR | MIXED | https://tsundoku.com.br |
| Universo Hentai | pt-BR | NSFW | https://universohentai.com |
| Vegitoons | pt-BR | MIXED | https://vegitoons.black |
| Verdinha | pt-BR | MIXED | https://verdinha.wtf |
| W Porn Comics | pt-BR | NSFW | https://pt.wporncomics.com |
| XCOMIC | pt-BR | MIXED | https://xcomic.me |
| XXX Yaoi | pt-BR | NSFW | https://3xyaoi.com |
| Yaoi Fan Club | pt-BR | MIXED | https://yaoifanclub.com |
| Yaoi.me | pt-BR | NSFW | https://yaoi.me |
| Yomu Comics | pt-BR | MIXED | https://yomu.com.br |
| Yomu Mangás | pt-BR | MIXED | https://yomumangas.com |
| Yuri on Air | pt-BR | MIXED | https://yurionair.top |
| ZettaHQ | pt-BR | NSFW | https://zettahq.com |
| Manga Million | qu | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | rm | MIXED | https://mangadot.to |
| Comico.moe | ro | MIXED | https://comico.moe |
| Dragon Ball Multiverse | ro | SAFE | https://www.dragonball-multiverse.com |
| GlobalComix | ro | MIXED | https://globalcomix.com |
| League of Legends | ro | SAFE | https://universe.leagueoflegends.com/ro_ro/comic |
| Manga Ball | ro | MIXED | https://mangaball.net |
| Manga Million | ro | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | ro | MIXED | https://mangadex.org |
| MangaDot | ro | MIXED | https://mangadot.to |
| RoManga | ro | MIXED | https://reader.romanga.ro |
| XCOMIC | ro | MIXED | https://xcomic.me |
| Manga Million | ro-MD | SAFE | https://mangamillion.shueisha.co.jp |
| 3Hentai | ru | NSFW | https://3hentai.net |
| AComics | ru | MIXED | https://acomics.ru |
| Ahri Gallery | ru | NSFW | https://ahri-gallery.com |
| Akuma | ru | NSFW | https://akuma.moe |
| AllHentai | ru | NSFW | https://20.allhen.online |
| AstraManga | ru | SAFE | https://astramanga.org |
| CloudInsect | ru | SAFE | https://cloudinsect.com |
| Com-X | ru | SAFE | https://ru.com-x.life |
| Comic Fury | ru | MIXED | https://comicfury.com |
| Comico.moe | ru | MIXED | https://comico.moe |
| Desu | ru | MIXED | https://desu.uno |
| Dragon Ball Multiverse | ru | SAFE | https://www.dragonball-multiverse.com |
| E-Hentai | ru | NSFW | https://e-hentai.org |
| GlobalComix | ru | MIXED | https://globalcomix.com |
| HenChan | ru | NSFW | https://xxl.hentaichan.live |
| HentaiClap | ru | NSFW | https://hentaiclap.com |
| HentaiEnvy | ru | NSFW | https://hentaienvy.com |
| HentaiEra | ru | NSFW | https://hentaiera.com |
| HentaiHand | ru | NSFW | https://hentaihand.com |
| HentaiLib | ru | NSFW | https://hentailib.me |
| HentaiRun | ru | NSFW | https://hentairun.com |
| HentaiZap | ru | NSFW | https://hentaizap.com |
| Hitomi | ru | NSFW | https://hitomi.la |
| IMHentai | ru | NSFW | https://imhentai.xxx |
| InkStory | ru | SAFE | https://inkstory.net |
| League of Legends | ru | SAFE | https://universe.leagueoflegends.com/ru_ru/comic |
| Lector Hentai | ru | NSFW | https://lectorhentai.com |
| Manga Ball | ru | MIXED | https://mangaball.net |
| Manga Club | ru | SAFE | https://www.mangaclub.net |
| Manga Million | ru | SAFE | https://mangamillion.shueisha.co.jp |
| Manga Multi | ru | SAFE | https://www.mangamulti.com |
| MANGA Plus by SHUEISHA | ru | SAFE | https://mangaplus.shueisha.co.jp |
| Manga-shi | ru | MIXED | https://manga-shi.org |
| MangaBuff | ru | MIXED | https://mangabuff.ru |
| MangaChan | ru | MIXED | https://im.manga-chan.me |
| MangaDex | ru | MIXED | https://mangadex.org |
| MangaDot | ru | MIXED | https://mangadot.to |
| Mangahub | ru | MIXED | https://mangahub.ru |
| MangaLib | ru | MIXED | https://mangalib.me |
| MangaLove | ru | SAFE | https://mangalove.ru |
| MangaMen | ru | SAFE | https://mangamen.com |
| MangaPoisk | ru | MIXED | https://mangapoisk.dev |
| MintManga | ru | MIXED | https://2.mintmanga.one |
| MyReadingManga | ru | NSFW | https://myreadingmanga.info |
| NamiComi | ru | SAFE | https://namicomi.com |
| Niadd | ru | MIXED | https://ru.niadd.com |
| NineGrid | ru | SAFE | https://9grid.cc |
| NovelCool | ru | MIXED | https://ru.novelcool.com |
| Nude-Moon | ru | NSFW | https://nude-moon.org |
| PornPics | ru | NSFW | https://www.pornpics.com |
| PureManga | ru | MIXED | https://v1.puremanga.me |
| ReadManga | ru | SAFE | https://a.zazaza.me |
| Rutoki | ru | MIXED | https://rutoki.com |
| SeiManga | ru | MIXED | https://1.seimanga.me |
| SelfManga | ru | SAFE | https://1.selfmanga.live |
| Senkognito | ru | NSFW | https://senkuro.me |
| Senkuro | ru | SAFE | https://senkuro.me |
| SexKomix2 | ru | NSFW | https://sexkomix2.com |
| Simply Hentai | ru | NSFW | https://www.simply-hentai.com |
| SlashLib | ru | MIXED | https://v2.shlib.life |
| Swarm | ru | MIXED | https://swarm.ws |
| Tomilo-lib | ru | MIXED | https://tomilo-lib.ru |
| ToonSpace | ru | NSFW | https://toon.space |
| UniComics | ru | SAFE | https://unicomics.ru |
| Usagi | ru | SAFE | https://web.usagi.one |
| WaManga | ru | MIXED | https://wamanga.ru |
| Web Fandom | ru | SAFE | https://webfandom.ru |
| WebOfComics | ru | MIXED | https://webofcomics.top |
| XCOMIC | ru | MIXED | https://xcomic.me |
| xkcd | ru | SAFE | https://xkcd.ru |
| YagamiProject | ru | SAFE | https://read.yagami.me |
| Yaoi.me | ru | NSFW | https://yaoi.me |
| YaoiChan | ru | NSFW | https://yaoi-chan.me |
| Manga Million | rw | SAFE | https://mangamillion.shueisha.co.jp |
| Manga Million | sa | SAFE | https://mangamillion.shueisha.co.jp |
| Manga Million | sd | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | sd | MIXED | https://mangadot.to |
| MangaDot | sh | MIXED | https://mangadot.to |
| XCOMIC | sh | MIXED | https://xcomic.me |
| Manga Million | si | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | si | MIXED | https://mangadot.to |
| XCOMIC | si | MIXED | https://xcomic.me |
| HentaiHand | sk | NSFW | https://hentaihand.com |
| Manga Ball | sk | MIXED | https://mangaball.net |
| Manga Million | sk | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | sk | MIXED | https://mangadex.org |
| MangaDot | sk | MIXED | https://mangadot.to |
| nHentai.com (unoriginal) | sk | NSFW | https://nhentai.com |
| XCOMIC | sk | MIXED | https://xcomic.me |
| GlobalComix | sl | MIXED | https://globalcomix.com |
| Manga Ball | sl | MIXED | https://mangaball.net |
| Manga Million | sl | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | sl | MIXED | https://mangadot.to |
| XCOMIC | sl | MIXED | https://xcomic.me |
| Manga Million | sm | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | sm | MIXED | https://mangadot.to |
| Manga Million | sn | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | sn | MIXED | https://mangadot.to |
| MangaDot | so | MIXED | https://mangadot.to |
| GlobalComix | sq | MIXED | https://globalcomix.com |
| Manga Ball | sq | MIXED | https://mangaball.net |
| MangaDex | sq | MIXED | https://mangadex.org |
| MangaDot | sq | MIXED | https://mangadot.to |
| XCOMIC | sq | MIXED | https://xcomic.me |
| Comico.moe | sr | MIXED | https://comico.moe |
| HentaiHand | sr | NSFW | https://hentaihand.com |
| Manga Ball | sr | MIXED | https://mangaball.net |
| Manga Million | sr | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | sr | MIXED | https://mangadex.org |
| MangaDot | sr | MIXED | https://mangadot.to |
| nHentai.com (unoriginal) | sr | NSFW | https://nhentai.com |
| XCOMIC | sr | MIXED | https://xcomic.me |
| MangaDot | ss | MIXED | https://mangadot.to |
| XCOMIC | ss | MIXED | https://xcomic.me |
| MangaDot | st | MIXED | https://mangadot.to |
| Comico.moe | sv | MIXED | https://comico.moe |
| Dragon Ball Multiverse | sv | SAFE | https://www.dragonball-multiverse.com |
| GlobalComix | sv | MIXED | https://globalcomix.com |
| Manga Ball | sv | MIXED | https://mangaball.net |
| Manga Million | sv | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | sv | MIXED | https://mangadex.org |
| MangaDot | sv | MIXED | https://mangadot.to |
| XCOMIC | sv | MIXED | https://xcomic.me |
| Manga Million | sw | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | sw | MIXED | https://mangadot.to |
| GlobalComix | ta | MIXED | https://globalcomix.com |
| Manga Ball | ta | MIXED | https://mangaball.net |
| Manga Million | ta | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | ta | MIXED | https://mangadex.org |
| MangaDot | ta | MIXED | https://mangadot.to |
| Toonsutra | ta | SAFE | https://www.toonsutra.com |
| XCOMIC | ta | MIXED | https://xcomic.me |
| Manga Million | te | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDex | te | MIXED | https://mangadex.org |
| MangaDot | te | MIXED | https://mangadot.to |
| Toonsutra | te | SAFE | https://www.toonsutra.com |
| XCOMIC | te | MIXED | https://xcomic.me |
| MangaDot | tg | MIXED | https://mangadot.to |
| 108Read | th | NSFW | https://www.108read.com |
| 1668Manga | th | MIXED | https://1668manga.com |
| 3Hentai | th | NSFW | https://3hentai.net |
| Ahri Gallery | th | NSFW | https://ahri-gallery.com |
| BocchiManga | th | MIXED | https://bocchi-manga.blogspot.com |
| Bully Manga | th | MIXED | https://bully-manga.com |
| Cat300 | th | NSFW | https://cat-300.com |
| ComicGo | th | MIXED | https://comicgo.to |
| Comico.moe | th | MIXED | https://comico.moe |
| DLsite | th | NSFW | https://www.dlsite.com |
| Doodmanga | th | SAFE | https://www.doodmanga.com |
| Doujin Moon | th | NSFW | https://doujinmoon.com |
| Doujin-Lc | th | NSFW | https://doujin-lc.net |
| Doujin69 | th | NSFW | https://doujin69.com |
| DoujinB | th | NSFW | https://doujinb.com |
| Doujinx-H | th | NSFW | https://doujinx-h.com |
| DoujinZa | th | NSFW | https://doujinza.com |
| E-Hentai | th | NSFW | https://e-hentai.org |
| Ecchi-Doujin | th | NSFW | https://ecchi-doujin.com |
| Fin Manga | th | MIXED | https://www.fin-manga.com |
| Flash-Manga | th | SAFE | https://www.flash-manga.net |
| GlobalComix | th | MIXED | https://globalcomix.com |
| Go Manga | th | MIXED | https://www.go-mangax.com |
| God-Doujin | th | NSFW | https://god-doujin.com |
| GodhMan | th | NSFW | https://www.godhman.net |
| HaremManga | th | MIXED | https://www.haremmanga.net |
| HentaiHand | th | NSFW | https://hentaihand.com |
| HentaiThai | th | NSFW | https://hentaithai.com |
| HentaiThai.net | th | NSFW | https://hentaithai.net |
| Inu Manga | th | MIXED | https://www.inu-manga.net |
| KingsManga | th | MIXED | https://www.kingsmanga.net |
| KuroToon | th | NSFW | https://kurotoon.com |
| Lezhin | th | MIXED | https://www.lezhinth.com |
| Luscious | th | NSFW | https://www.luscious.net |
| Manga Ball | th | MIXED | https://mangaball.net |
| Manga Million | th | SAFE | https://mangamillion.shueisha.co.jp |
| MANGA Plus by SHUEISHA | th | SAFE | https://mangaplus.shueisha.co.jp |
| MANGA Plus TV (unoriginal) | th | MIXED | https://mangaplus.shueisha.tv |
| MANGA-D | th | SAFE | https://manga-d.com |
| Manga-Lc | th | MIXED | https://manga-lc.net |
| Manga-Neko | th | MIXED | https://manga-neko.com |
| Manga-TH.Net | th | NSFW | https://manga-th.net |
| Manga168 | th | MIXED | https://manga168x.com |
| MangaBlackCat | th | MIXED | https://mangablackcat.com |
| MangaDex | th | MIXED | https://mangadex.org |
| MangaDot | th | MIXED | https://mangadot.to |
| MangaIsekaiThai | th | MIXED | https://www.mangaisekaithai.net |
| MangaKimi | th | MIXED | https://www.mangakimi.com |
| Mangastep | th | MIXED | https://mangastep.com |
| MangaSuper | th | MIXED | https://mangasuper.com |
| MangaThaiPlus | th | MIXED | https://mangathaiplus.com |
| MangaToon (Limited) | th | SAFE | https://mangatoon.mobi |
| ManhuaBug | th | SAFE | https://www.manhuabug.com |
| ManhuaThai | th | SAFE | https://www.manhuathai.com |
| ManhwaBreakup | th | SAFE | https://www.manhwabreakup.com |
| MikuDoujin | th | NSFW | https://miku-doujin.com |
| NamiComi | th | SAFE | https://namicomi.com |
| Nano-Manga | th | MIXED | https://nano-manga.com |
| Neko Hentai | th | NSFW | https://neko-hentai.net |
| Nekopost | th | MIXED | https://www.nekopost.net |
| Niceoppai | th | MIXED | https://www.niceoppai.net |
| NTR-Manga | th | NSFW | https://www.ntr-manga.net |
| OreManga | th | MIXED | https://www.oremanga.net |
| Ranker-Manga | th | MIXED | https://www.ranker-manga.com |
| ReadRealm | th | SAFE | https://readrealm.co |
| ReadToon | th | MIXED | https://readtoon.com |
| ReaperTrans | th | MIXED | https://reapertrans.com |
| Say Comics | th | MIXED | https://saycomic.com |
| SayManhwa | th | MIXED | https://saymanhwa.net |
| SingManga | th | SAFE | https://www.sing-manga.com |
| Slow Manga | th | MIXED | https://www.slowmanga.net |
| Speed Manga | th | MIXED | https://speed-manga.com |
| Swarm | th | MIXED | https://swarm.ws |
| Tanuki-Manga | th | MIXED | https://www.tanuki-manga.net |
| ThaiManga | th | MIXED | https://www.thaimanga.net |
| Toomics | th | NSFW | https://global.toomics.com |
| ToomTam-Manga | th | MIXED | https://toomtam-manga.com |
| ToonHunter | th | NSFW | https://toonhunter.com |
| Toonjai | th | MIXED | https://toonjai.com |
| Up-Manga | th | MIXED | https://www.up-manga.com |
| Webtoons.com | th | SAFE | https://www.webtoons.com |
| WhyToon | th | MIXED | https://whytoon.com |
| XCOMIC | th | MIXED | https://xcomic.me |
| Yaoi.me | th | NSFW | https://yaoi.me |
| ดองมังงะ | th | SAFE | https://dongmanga.com |
| สดใสเมะ | th | MIXED | https://www.xn--l3c0azab5a2gta.com |
| MangaDot | ti | MIXED | https://mangadot.to |
| MangaDot | tk | MIXED | https://mangadot.to |
| 3Hentai | tl | NSFW | https://3hentai.net |
| HentaiHand | tl | NSFW | https://hentaihand.com |
| Manga Million | tl | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | tl | MIXED | https://mangadot.to |
| nHentai.com (unoriginal) | tl | NSFW | https://nhentai.com |
| MangaDot | to | MIXED | https://mangadot.to |
| 3Hentai | tr | NSFW | https://3hentai.net |
| Adonis Fansub | tr | SAFE | https://manga.adonisfansub.com |
| AeroToon | tr | SAFE | https://aerotoon.vercel.app |
| AesirScans | tr | SAFE | https://www.aesirscans.site |
| Afrodit Scans | tr | SAFE | https://afroditscans.com |
| AfterToon | tr | SAFE | https://aftertoon.com |
| Ailura Scans | tr | MIXED | https://ailurascans.com |
| Akuma | tr | NSFW | https://akuma.moe |
| Amanga Planet | tr | MIXED | https://www.amangaplanet.com.tr |
| Anikiga | tr | SAFE | https://anikiga.com |
| ArazNovel | tr | SAFE | https://manga.araznovel.com |
| Arcura Fansub | tr | MIXED | https://arcurafansub.com |
| AstreaScans | tr | MIXED | https://astreascans.com |
| Averis Fansub | tr | NSFW | https://averisfansub.site |
| Comico.moe | tr | MIXED | https://comico.moe |
| DiamondFansub | tr | SAFE | https://diamondfansub.com |
| Dragon Ball Multiverse | tr | SAFE | https://www.dragonball-multiverse.com |
| Duck Scans | tr | SAFE | https://duckscans.com |
| DxD Fansub | tr | MIXED | https://dxdfansub.com |
| Elder Manga | tr | SAFE | https://eldermanga.com |
| Eski Mangalar | tr | SAFE | https://eskimangalar.com |
| FaichiSubs | tr | SAFE | https://faichisubs.com |
| Fastest Manga | tr | SAFE | https://www.fastestmanga.com/tr |
| Flores Scans | tr | SAFE | https://floresscans.com |
| gafeland | tr | SAFE | https://gafeland.com |
| Gaiatoon | tr | SAFE | https://gaiatoon.com |
| GhosToon | tr | MIXED | https://ghostoon.com |
| GlobalComix | tr | MIXED | https://globalcomix.com |
| Gölge Bahçesi | tr | SAFE | https://golgebahcesi.com |
| Hattori Manga | tr | NSFW | https://hattorimanga.net |
| Hattori Scans | tr | SAFE | https://hattoriscans.com |
| Hayalistic | tr | SAFE | https://hayalistic.online |
| HentaiHand | tr | NSFW | https://hentaihand.com |
| Hitomi | tr | NSFW | https://hitomi.la |
| Holy Scans | tr | NSFW | https://holyscans.com.tr |
| Kairatoon | tr | MIXED | https://kairatoon.net |
| Kaktustoon | tr | SAFE | https://kaktustoon.com |
| KazeScans | tr | SAFE | https://www.kazescans.com |
| Koreli Manga | tr | SAFE | https://korelimanga.com |
| Koreli Scans | tr | SAFE | https://www.nabicix.com |
| Kuroi Manga | tr | NSFW | https://www.kuroimanga.site |
| Lavinia Fansub | tr | NSFW | https://laviniafansub.my |
| League of Legends | tr | SAFE | https://universe.leagueoflegends.com/tr_tr/comic |
| Lethe Scans | tr | MIXED | https://www.lethescans.com |
| Limon Manga | tr | SAFE | https://limonmanga.com |
| Luna Scans | tr | NSFW | https://tuhafscans.com |
| Manga Bahçesi | tr | MIXED | https://mangabahcesi.com |
| Manga Ball | tr | MIXED | https://mangaball.net |
| Manga Diyarı | tr | SAFE | https://mangadiyari.com |
| Manga Kulesi | tr | SAFE | https://mangakulesi.com |
| Manga Kusu | tr | SAFE | https://mangakusu.com |
| Manga Kütüphanem | tr | SAFE | https://mangakutuphanem.com |
| Manga Million | tr | SAFE | https://mangamillion.shueisha.co.jp |
| Manga Multi | tr | SAFE | https://www.mangamulti.com |
| Manga Portalı | tr | SAFE | https://www.mangaportali.com |
| Manga Ruhu | tr | SAFE | https://ruhmanga.net |
| Manga Tepesi | tr | MIXED | https://mangatepesi.com |
| Manga-TR | tr | MIXED | https://manga-tr.com |
| MangaciX | tr | MIXED | https://mangacix.net |
| MangaDenizi | tr | MIXED | https://mangadenizi.net |
| MangaDex | tr | MIXED | https://mangadex.org |
| MangaDot | tr | MIXED | https://mangadot.to |
| Mangadusleri | tr | NSFW | https://mangadusleri.mom |
| MangaMAC | tr | SAFE | https://mangamac.com |
| MangaTilkisi | tr | SAFE | https://www.tilkiscans.com |
| MangaWOW | tr | SAFE | https://mangawow.org |
| MangaWT | tr | SAFE | https://mangawt.com |
| Mangitto | tr | NSFW | https://mangtto.com |
| Merlin Manga | tr | MIXED | https://merlinmanga.com |
| Merlin Scans | tr | SAFE | https://merlintoon.net |
| Merlin Shoujo | tr | SAFE | https://merlinshoujo.com |
| Mikrokosmos Fansub | tr | NSFW | https://mikrokosmos.fans |
| MilaSub | tr | MIXED | https://millascan.com |
| Minda Fansub | tr | NSFW | https://mindafansub.nl |
| Mono Manga | tr | MIXED | https://monomanga.com.tr |
| Moon Daisy Scans | tr | NSFW | https://moondaisyscans.xyz |
| MyReadingManga | tr | NSFW | https://myreadingmanga.info |
| Nairatoon | tr | NSFW | https://nairatoon.com |
| NamiComi | tr | SAFE | https://namicomi.com |
| Nemesisscans | tr | MIXED | https://nemesisscans.com |
| nHentai.com (unoriginal) | tr | NSFW | https://nhentai.com |
| Nirvana Manga | tr | SAFE | https://nirvanamanga.com |
| Nivera Fansub | tr | MIXED | https://niverafansub.dev |
| Nona Fansub | tr | MIXED | https://nonafansub.com |
| Nox Subs | tr | MIXED | https://noxsubs.net |
| Oblivion Scans | tr | NSFW | https://oblivionscans.com |
| OkuScans | tr | MIXED | https://okuscans.com |
| OkuToon | tr | MIXED | https://okutoon.net |
| Opiatoon | tr | NSFW | https://opiatoon.shop |
| Ori Manga | tr | SAFE | https://orimanga.net |
| OtakuAngel | tr | MIXED | https://otakuangel.com |
| Outcats Scans | tr | NSFW | https://outcatscans.net |
| Paradox Scans | tr | SAFE | https://paradoxscans.com |
| Pati Manga | tr | SAFE | https://www.patimanga.com |
| Piescans | tr | MIXED | https://piescans.com |
| Ragnar Scans | tr | SAFE | https://ragnarscans2.com |
| Raindrop Fansub | tr | SAFE | https://www.raindropteamfan.com |
| Rüya Manga | tr | SAFE | https://www.ruyamanga2.com |
| Safi Çizgi | tr | SAFE | https://saficizgi.com |
| Saç Güzellik | tr | SAFE | https://www.sacguzellik.com |
| Seitoon | tr | SAFE | https://seitoon.com.tr |
| Serein Scan | tr | SAFE | https://sereinscan.com |
| Shadow Çeviri | tr | SAFE | https://shadowceviri.blogspot.com |
| Shijie Scans | tr | SAFE | https://shijiescans.com |
| Siyah Melek | tr | NSFW | https://siyahmelek.help |
| Slept Manga | tr | SAFE | https://sleptmanga.com.tr |
| SNSCOEUR | tr | MIXED | https://snscoeurturkey.blogspot.com |
| Stray Fansub | tr | NSFW | https://strayfansub.buzz |
| SummerToon | tr | SAFE | https://summertoons.xyz |
| Sunset Manga | tr | MIXED | https://sunsetscans.com.tr |
| Swarm | tr | MIXED | https://swarm.ws |
| Tarot Scans | tr | SAFE | https://www.tarotscans.com |
| Tempest Manga | tr | MIXED | https://mangatempest.com |
| Tenshi Manga | tr | SAFE | https://tenshimanga.com |
| TonizuToon | tr | MIXED | https://tonizu.top |
| ToonSpace | tr | NSFW | https://toon.space |
| Toontaku | tr | SAFE | https://toontaku.com |
| Tortuga Ceviri | tr | SAFE | https://tortugaceviri.com |
| TrManga | tr | MIXED | https://trmanga.com |
| Türkçe Manga | tr | MIXED | https://turkcemanga.com |
| Türkçe Manga Oku | tr | SAFE | https://trmangaoku.com |
| Uzay Manga | tr | SAFE | https://uzaymanga.com |
| Webtoon Hatti | tr | SAFE | https://webtoonhatti.club |
| Webtoonia | tr | NSFW | https://webtoonia.fun |
| WebtoonOku | tr | SAFE | https://webtoonoku.org |
| XCOMIC | tr | MIXED | https://xcomic.me |
| Xiaoaitoon | tr | NSFW | https://xiaoaitoon.org.tr |
| Yaoi Flix | tr | NSFW | https://yaoiflix.nl |
| Yaoi Manga Oku | tr | NSFW | https://yaoimangaoku.net |
| Yaoi.me | tr | NSFW | https://yaoi.me |
| Zenith Scans | tr | SAFE | https://zenithscans.com |
| Ücra Çizgi Roman | tr | SAFE | https://www.ucracizgiroman.com |
| Manga Million | ts | SAFE | https://mangamillion.shueisha.co.jp |
| 3Hentai | uk | NSFW | https://3hentai.net |
| Akuma | uk | NSFW | https://akuma.moe |
| Comico.moe | uk | MIXED | https://comico.moe |
| ComixTopia | uk | MIXED | https://comixtopia.in.ua |
| DGManga | uk | MIXED | https://dgmanga.app |
| Faust | uk | MIXED | https://faust-web.com |
| GlobalComix | uk | MIXED | https://globalcomix.com |
| HentaiHand | uk | NSFW | https://hentaihand.com |
| HentaiUkr | uk | NSFW | https://hentaiukr.com |
| Hitomi | uk | NSFW | https://hitomi.la |
| HoneyManga | uk | MIXED | https://honey-manga.com.ua |
| Manga Ball | uk | MIXED | https://mangaball.net |
| Manga Million | uk | SAFE | https://mangamillion.shueisha.co.jp |
| MANGA/in/UA | uk | MIXED | https://manga.in.ua |
| MangaDex | uk | MIXED | https://mangadex.org |
| MangaDot | uk | MIXED | https://mangadot.to |
| Mangarama | uk | SAFE | https://mangarama.com.ua |
| MangaShelter | uk | NSFW | https://mangashelter.com |
| NamiComi | uk | SAFE | https://namicomi.com |
| nHentai.com (unoriginal) | uk | NSFW | https://nhentai.com |
| ToonSpace | uk | NSFW | https://toon.space |
| UAManga | uk | MIXED | https://uamanga.com |
| XCOMIC | uk | MIXED | https://xcomic.me |
| Yaoi.me | uk | NSFW | https://yaoi.me |
| Zenko | uk | MIXED | https://zenko.online |
| GlobalComix | ur | MIXED | https://globalcomix.com |
| MangaDex | ur | MIXED | https://mangadex.org |
| MangaDot | ur | MIXED | https://mangadot.to |
| XCOMIC | ur | MIXED | https://xcomic.me |
| MangaDex | uz | MIXED | https://mangadex.org |
| MangaDot | uz | MIXED | https://mangadot.to |
| XCOMIC | uz | MIXED | https://xcomic.me |
| Dragon Ball Multiverse | vec | SAFE | https://www.dragonball-multiverse.com |
| 3Hentai | vi | NSFW | https://3hentai.net |
| Ahri Gallery | vi | NSFW | https://ahri-gallery.com |
| Akuma | vi | NSFW | https://akuma.moe |
| Ariverse | vi | MIXED | https://arigl.xyz |
| CBHentai | vi | NSFW | https://2tencb.pro |
| Comico.moe | vi | MIXED | https://comico.moe |
| CoTruyenDay | vi | SAFE | https://cotruyenday1.com |
| CuuTruyen | vi | MIXED | https://cuutruyen.net |
| CuuTruyen (unoriginal) | vi | MIXED | https://cuutruyen.moe |
| DamCoNuong | vi | NSFW | https://damconuong.cafe |
| DaoMeoDen | vi | MIXED | https://daomeoden.net |
| DeDe | vi | NSFW | https://www.dede.city |
| DLsite | vi | NSFW | https://www.dlsite.com |
| DocTruyen3Q | vi | MIXED | https://doctruyen3qhub.co |
| DocTruyen5s | vi | SAFE | https://manga.io.vn |
| Dưa Leo Truyện | vi | NSFW | https://dualeotruyenil.com |
| E-Hentai | vi | NSFW | https://e-hentai.org |
| FapManga | vi | NSFW | https://fapmanga.com |
| FastScan | vi | SAFE | https://fastscan.org |
| GlobalComix | vi | MIXED | https://globalcomix.com |
| Goc Truyen Tranh Vui | vi | SAFE | https://goctruyentranhvui41.com |
| HentaiBox | vi | NSFW | https://hentaibox.top |
| HentaiHand | vi | NSFW | https://hentaihand.com |
| HentaiVNReal | vi | NSFW | https://hentaivnreal.com |
| HentaiVNx | vi | NSFW | https://www.hentaivnx.com |
| Hitomi | vi | NSFW | https://hitomi.la |
| HongTraTeam | vi | MIXED | https://hongtrateam.com |
| Học Viện 2Ten | vi | NSFW | https://hv2tcomics.net |
| Jelly Comics | vi | NSFW | https://jellycomics.online |
| KhoTruyen | vi | MIXED | https://khotruyen.site |
| KiraKira | vi | SAFE | https://truyenkira.net |
| L'orange Team | vi | NSFW | https://lorangeteam.art |
| LavibitWindroom | vi | MIXED | https://lavibitwindroomgl.fun |
| LeesinComic | vi | MIXED | https://leesincomic.com |
| LoppyToon | vi | MIXED | https://loppytoonn.com |
| LuotTruyen | vi | MIXED | https://luottruyen999.com |
| Luvaholic | vi | SAFE | https://luvaholic.website |
| LuvEvaLand | vi | MIXED | https://luvevalandn1.co |
| LXManga | vi | NSFW | https://lxmanga.top |
| LxManga.org (unoriginal) | vi | NSFW | https://lxmanga.org |
| Manga Ball | vi | MIXED | https://mangaball.net |
| Manga Million | vi | SAFE | https://mangamillion.shueisha.co.jp |
| MANGA Plus by SHUEISHA | vi | SAFE | https://mangaplus.shueisha.co.jp |
| MANGA Plus TV (unoriginal) | vi | MIXED | https://mangaplus.shueisha.tv |
| MangaDex | vi | MIXED | https://mangadex.org |
| MangaDot | vi | MIXED | https://mangadot.to |
| MangaMori | vi | SAFE | https://mangamori.dev |
| MangaToon (Limited) | vi | SAFE | https://mangatoon.mobi |
| ManhuaVN | vi | SAFE | https://manhuavn2.com |
| MeDamTruyen | vi | MIXED | https://saytongtaii.site |
| MeHentai | vi | NSFW | https://mehentai.live |
| MeoSSS | vi | MIXED | https://meosss.com |
| MeoSua | vi | MIXED | https://meosua.org |
| MiMi | vi | NSFW | https://mimihentai.moe |
| MiMiHentai | vi | NSFW | https://mimihentai.net |
| MinoTruyen Comics | vi | MIXED | https://minotruyenv5.xyz |
| MinoTruyen Hentai | vi | MIXED | https://minotruyenv5.xyz |
| MinoTruyen Manga | vi | MIXED | https://minotruyenv5.xyz |
| MoeTruyen | vi | MIXED | https://moetruyen.net |
| MToon | vi | MIXED | https://mtoon.win |
| MyReadingManga | vi | NSFW | https://myreadingmanga.info |
| NavyTeam | vi | MIXED | https://navyteams.com |
| NetTruyenCO (unoriginal) | vi | SAFE | https://nettruyenar.com |
| NetTruyenS (unoriginal) | vi | MIXED | https://nettruyen17s.com |
| NetTruyenViet (unoriginal) | vi | SAFE | https://nettruyenviet10.com |
| NetTruyenX (unoriginal) | vi | SAFE | https://nettruyenx.net |
| NetTruyenZZ (unoriginal) | vi | MIXED | https://nettruyen.com.co |
| NhatTruyen | vi | SAFE | https://nhattruyenqq.com |
| Otakusic | vi | MIXED | https://otakusic.com |
| Panomic | vi | MIXED | https://panomic.online |
| QuaDaoCute | vi | MIXED | https://qadcuteo.cc |
| Roads Team | vi | NSFW | https://nhaduong.com |
| Rùa Hấp Chanh Dây | vi | MIXED | https://ruahapchanhday2.com |
| SangChanhTeam | vi | SAFE | https://sangchanhteam.com |
| Sany Team | vi | NSFW | https://teamsany.com |
| Say Comics | vi | MIXED | https://saycomic.com |
| SayHentai | vi | NSFW | https://sayhentai.cx |
| SayManhwa | vi | MIXED | https://saymanhwa.net |
| Seikowo | vi | MIXED | https://seikowo-app.blogspot.com |
| SinhSieuSao | vi | NSFW | https://sinhsieusao.com |
| SoaiCaComic | vi | MIXED | https://soaicacomic2.top |
| SuicaoDex | vi | MIXED | https://suicaodex.com |
| Swarm | vi | MIXED | https://swarm.ws |
| Team Lạnh Lùng | vi | MIXED | https://lanhlungteam3.top |
| TeleTruyen | vi | MIXED | https://teletruyen.com |
| TheGioiTruyen | vi | SAFE | https://thegioitruyen.vn |
| ThienThaiTruyen | vi | NSFW | https://thienthaitruyen17.com |
| Top Truyen | vi | MIXED | https://www.toptruyenzone15.com |
| Truyen18 | vi | NSFW | https://truyen18.co |
| TruyenGGVN | vi | SAFE | https://truyenggvn.com |
| TruyenHentaiz | vi | NSFW | https://truyenhentaiz.net |
| TruyenQQ | vi | SAFE | https://truyenqqko.com |
| TruyenQQ VN | vi | MIXED | https://truyenqq.com.vn |
| TruyenTranh3Q | vi | MIXED | https://truyentranh3q.org |
| TruyenTuoiTho | vi | SAFE | https://truyentuoitho.com |
| TruyenTVN | vi | NSFW | https://truyentvn.net |
| Truyện Hentai 18+ | vi | NSFW | https://truyenhentai18.net |
| Truyện tranh đam mỹ | vi | NSFW | https://truyentranhdammy.site |
| TuiTruyen | vi | SAFE | https://tuitruyen.top |
| TuLinhTruyen | vi | SAFE | https://api.tulinh.workers.dev |
| TuSachXinhXinh | vi | MIXED | https://tusachxinhxinh12.online |
| VietManhwa | vi | NSFW | https://vietmanhwa.org |
| ViHentai | vi | NSFW | https://vi-hentai.moe |
| VinaHentai | vi | NSFW | https://vinahentai.love |
| ViTruyen | vi | SAFE | https://vitruyen1.com |
| ViViComi | vi | MIXED | https://vivicomi21.info |
| XCOMIC | vi | MIXED | https://xcomic.me |
| Yaoi.me | vi | NSFW | https://yaoi.me |
| YuriGarden | vi | MIXED | https://yurigarden.moe |
| YuriNeko | vi | MIXED | https://yurinekoz.com |
| ZetTruyen | vi | MIXED | https://www.zettruyen6.com |
| Ưng Tỷ Comics | vi | MIXED | https://ungtycomics.net |
| Manga Million | xh | SAFE | https://mangamillion.shueisha.co.jp |
| Manga Million | yi | SAFE | https://mangamillion.shueisha.co.jp |
| Manga Million | yo | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | yo | MIXED | https://mangadot.to |
| 177漫畫 | zh | NSFW | https://www.177pica.com |
| 18漫画 | zh | MIXED | https://18mh.org |
| 3Hentai | zh | NSFW | https://3hentai.net |
| 90漫画网 | zh | MIXED | https://www.90mh.cc |
| 92漫画 | zh | MIXED | https://www.92mh.com |
| ACGN | zh | SAFE | https://comic.acgn.cc |
| Ahri Gallery | zh | NSFW | https://ahri-gallery.com |
| Akuma | zh | NSFW | https://akuma.moe |
| AsmHentai | zh | NSFW | https://asmhentai.com |
| Bomtoon | zh | NSFW | https://www.bomtoon.tw |
| Cartoon18 | zh | NSFW | https://www.cartoon18.com |
| Cin.blue | zh | NSFW | https://cin.blue |
| CloudInsect | zh | SAFE | https://cloudinsect.com |
| CManhua | zh | MIXED | https://cmanhua.com |
| CODA | zh | SAFE | https://coda-cj.jp |
| Comic Fury | zh | MIXED | https://comicfury.com |
| Digimon Web | zh | SAFE | https://digimon.net |
| Dragon Ball Multiverse | zh | SAFE | https://www.dragonball-multiverse.com |
| E-Hentai | zh | NSFW | https://e-hentai.org |
| Gallery Epic | zh | NSFW | https://galleryepic.com |
| GoDa漫画 | zh | SAFE | https://baozimh.org |
| H-Comic | zh | NSFW | https://h-comic.com |
| Hanime1.me | zh | NSFW | https://hanimeone.me |
| HANMAN18 | zh | NSFW | https://hanman18.com |
| HentaiFox | zh | NSFW | https://hentaifox.com |
| HentaiHand | zh | NSFW | https://hentaihand.com |
| Hikarinagi | zh | MIXED | https://www.hikarinagi.org |
| Hitomi | zh | NSFW | https://hitomi.la |
| JComic | zh | NSFW | https://jcomic.net |
| Komiic | zh | MIXED | https://komiic.com |
| Luscious | zh | NSFW | https://www.luscious.net |
| Manga Ball | zh | MIXED | https://mangaball.net |
| Manga Lotus (unoriginal) | zh | NSFW | https://mangalotus.com |
| Manga Xiao Si | zh | NSFW | https://www.jjmhw2.top |
| Mangabz | zh | SAFE | https://mangabz.com |
| MangaDot | zh | MIXED | https://mangadot.to |
| MangaToon (Limited) | zh | SAFE | https://mangatoon.mobi |
| Manwame | zh | MIXED | https://manwame.com |
| MOJOIN | zh | MIXED | https://mojoin.com |
| MyComic | zh | MIXED | https://mycomic.com |
| MyReadingManga | zh | NSFW | https://myreadingmanga.info |
| NHentai | zh | NSFW | https://nhentai.net |
| nHentai.com (unoriginal) | zh | NSFW | https://nhentai.com |
| NHentai.to | zh | NSFW | https://nhentai.to |
| NHentai.website | zh | NSFW | https://nhentai.website |
| NHentai.xxx | zh | NSFW | https://nhentai.xxx |
| PandaChaika | zh | NSFW | https://panda.chaika.moe |
| Pixiv | zh | MIXED | https://www.pixiv.net |
| PornPics | zh | NSFW | https://www.pornpics.com |
| Rehanman | zh | NSFW | https://rehanman.com |
| Simply Hentai | zh | NSFW | https://www.simply-hentai.com |
| Swarm | zh | MIXED | https://swarm.ws |
| TIBIU漫画 | zh | NSFW | https://comic.tibiu.net |
| ToonLook | zh | NSFW | https://toonlook.com |
| ToonSpace | zh | NSFW | https://toon.space |
| TOPTOON頂通 | zh | MIXED | https://www.toptoon.net |
| Utifa | zh | MIXED | https://bx.yaimer.com |
| vomic | zh | SAFE | https://vomicmh.com |
| W漫画 | zh | MIXED | https://www.wmanhua.com |
| XCOMIC | zh | MIXED | https://xcomic.me |
| xkcd | zh | SAFE | https://xkcd.tw |
| Yaoi Manga Online | zh | NSFW | https://yaoimangaonline.com |
| Yaoi.me | zh | NSFW | https://yaoi.me |
| zero搬运网 | zh | MIXED | https://www.zerobyw33.com |
| 《崩坏3》IP站 | zh | SAFE | https://comic.bh3.com |
| 一本漫画 | zh | NSFW | https://www.yibenmanhua.com |
| 优酷漫画 | zh | MIXED | https://www.ykmh.net |
| 六漫画 | zh | MIXED | https://www.liumanhua.com |
| 再漫画 | zh | SAFE | https://manhua.zaimanhua.com |
| 动漫屋 | zh | MIXED | https://www.dm5.com |
| 包子漫画 | zh | SAFE | https://cn.baozimh.com |
| 咕咚漫画 | zh | MIXED | https://www.kutoon.com |
| 哔咔漫画 | zh | NSFW | https://manhuabika.com |
| 哔咔漫画 (unoriginal) | zh | SAFE | https://m.bikamanhua.com |
| 哔哩哔哩漫画 | zh | SAFE | https://manga.bilibili.com |
| 喵趣漫画 | zh | SAFE | https://www.miaoqumh.org |
| 嗶哩漫畫 | zh | MIXED | https://www.bilimanga.net |
| 国漫吧 | zh | MIXED | https://www.guoman8.cc |
| 奇漫屋 | zh | MIXED | https://www.qimanwu.app |
| 如漫画 | zh | SAFE | https://m.rumanhua2.com |
| 如漫画 (unoriginal) | zh | SAFE | https://m.rumanhua.org |
| 嬉皮漫畫 | zh | MIXED | https://m.hipmh.com |
| 巴卡漫画 | zh | NSFW | https://miwumh.com |
| 布丁漫画 | zh | MIXED | https://hxy4.com |
| 我爱漫画 | zh | SAFE | https://www.woimh.com |
| 拷貝漫畫 | zh | MIXED | https://www.mangacopy.com |
| 来漫画 | zh | SAFE | https://www.laimanhua88.com |
| 東立 | zh | MIXED | https://ebook.tongli.com.tw |
| 极速漫画 | zh | MIXED | https://www.1kkk.com |
| 泰拉记事社 | zh | SAFE | https://comic.hypergryph.com |
| 漫客栈 | zh | SAFE | https://www.mkzhan.com |
| 漫小肆韓漫 | zh | NSFW | https://ikanmh.xyz |
| 漫本 | zh | SAFE | https://www.manben.com |
| 漫漫漫画 | zh | SAFE | https://www.manmanapp.com |
| 漫画1234 | zh | SAFE | https://m.wmh1234.com |
| 漫画160 | zh | SAFE | https://www.mh160mh.com |
| 漫画manga | zh | MIXED | https://www.mh03.com |
| 漫画人 | zh | MIXED | https://mangaapi.manhuaren.com |
| 漫画屋 | zh | SAFE | https://www.mhua5.com |
| 漫画柜 | zh | MIXED | https://www.manhuagui.com |
| 漫画社 | zh | MIXED | https://www.311s.com |
| 漫畫狗 | zh | MIXED | https://dogemanga.com |
| 漫神 | zh | MIXED | https://manshen.mikeno.xyz |
| 漫蛙 | zh | MIXED | https://manwa.me |
| 漫蛙漫画 | zh | MIXED | https://manwacx.cc |
| 無限動漫 | zh | SAFE | https://www.8comic.com |
| 熱辣漫畫 | zh | MIXED | https://m.2024manga.com |
| 爱看漫 | zh | NSFW | https://ymcdnyfqdapp.ikmmh.com |
| 瓜子漫画 | zh | SAFE | https://www.guazimanhua.com |
| 看漫画 | zh | SAFE | https://www.kanman.com |
| 禁漫天堂 | zh | NSFW | https://18comic.vip |
| 秀色女神 | zh | NSFW | https://m.xsnvshen.com |
| 米卡插画 | zh | MIXED | https://mikagogo.com |
| 紳士漫畫 | zh | NSFW | https://www.cloudwn.shop |
| 绅士会所 | zh | MIXED | https://www.hentaiclub.net |
| 肉漫屋 | zh | NSFW | https://rouman5.com |
| 艾米漫画 | zh | MIXED | https://www.aymry.com |
| 花咔漫畫 | zh | NSFW | https://app.huakacomic.com |
| 花火漫画 | zh | MIXED | https://uhkvqrxmcapgtpspglrp.moedot.net |
| 读漫屋 | zh | SAFE | https://m.dumanwu1.com |
| 野蛮漫画 | zh | MIXED | https://yemancomic.com |
| 顶漫画 | zh | MIXED | https://www.dingmanhua.com |
| 香香腐宅 | zh | NSFW | https://boylove.cc |
| 鸟鸟韩漫 | zh | NSFW | https://nnhanman.xyz |
| 龙禁漫 | zh | NSFW | https://long52.com |
| Manga Million | zh-CN | SAFE | https://mangamillion.shueisha.co.jp |
| Manga Million | zh-HK | SAFE | https://mangamillion.shueisha.co.jp |
| Comico.moe | zh-Hans | MIXED | https://comico.moe |
| DLsite | zh-Hans | NSFW | https://www.dlsite.com |
| Dongman Manhua | zh-Hans | SAFE | https://www.dongmanmanhua.cn |
| GlobalComix | zh-Hans | MIXED | https://globalcomix.com |
| MangaDex | zh-Hans | MIXED | https://mangadex.org |
| NamiComi | zh-Hans | SAFE | https://namicomi.com |
| Say Comics | zh-Hans | MIXED | https://saycomic.com |
| SayManhwa | zh-Hans | MIXED | https://saymanhwa.net |
| Toomics | zh-Hans | NSFW | https://global.toomics.com |
| 小黄书 | zh-Hans | NSFW | https://xchina.co |
| 快看漫画 | zh-Hans | SAFE | https://www.kuaikanmanhua.com |
| 爱奇艺叭嗒 | zh-Hans | SAFE | https://bud.m.iqiyi.com |
| 腾讯动漫 | zh-Hans | MIXED | https://m.ac.qq.com |
| BookWalker Taiwan | zh-Hant | MIXED | https://www.bookwalker.com.tw |
| CCC追漫台 | zh-Hant | SAFE | https://www.creative-comic.tw |
| CloudInsect | zh-Hant | SAFE | https://cloudinsect.com |
| Comico.moe | zh-Hant | MIXED | https://comico.moe |
| DLsite | zh-Hant | NSFW | https://www.dlsite.com |
| MangaDex | zh-Hant | MIXED | https://mangadex.org |
| MangaDot | zh-Hant | MIXED | https://mangadot.to |
| NamiComi | zh-Hant | SAFE | https://namicomi.com |
| NoyAcg | zh-Hant | MIXED | https://api.noyteam.online |
| Renta! | zh-Hant | MIXED | https://tw.myrenta.com |
| Say Comics | zh-Hant | MIXED | https://saycomic.com |
| SayManhwa | zh-Hant | MIXED | https://saymanhwa.net |
| Toomics | zh-Hant | NSFW | https://global.toomics.com |
| Webtoons.com | zh-Hant | SAFE | https://www.webtoons.com |
| XCOMIC | zh-Hant | MIXED | https://xcomic.me |
| 咕咚漫畫 | zh-Hant | MIXED | https://www.kutoon.com |
| 小黄书 | zh-Hant | NSFW | https://tw.xchina.co |
| Manga Million | zh-TW | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | zh-tw | MIXED | https://mangadot.to |
| Pixiv | zh-tw | MIXED | https://www.pixiv.net |
| Manga Million | zu | SAFE | https://mangamillion.shueisha.co.jp |
| MangaDot | zu | MIXED | https://mangadot.to |
| XCOMIC | zu | MIXED | https://xcomic.me |
