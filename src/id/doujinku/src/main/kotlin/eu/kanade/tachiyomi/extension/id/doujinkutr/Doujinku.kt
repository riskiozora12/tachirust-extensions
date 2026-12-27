package eu.kanade.tachiyomi.extension.id.doujinkutr

import eu.kanade.tachiyomi.multisrc.mangathemesia.MangaThemesiaSource

/** Doujinku: Indonesian NSFW MangaThemesia source. Cloudflare-challenged from the build VM 27 Dec 2026 (web exists; user tests on phone). Own extension + site logo icon. Reader fix v1.6.2: shared parser now
 * decodes base64 ts_reader scripts / no-semicolon / imageUrls variants
 * (reader was empty on the phone 27 Dec 2026). */
class Doujinku : MangaThemesiaSource("Doujinku", "https://doujinku.org")
