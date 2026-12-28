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
