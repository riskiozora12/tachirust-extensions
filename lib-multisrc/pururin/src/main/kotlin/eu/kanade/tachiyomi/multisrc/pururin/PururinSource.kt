package eu.kanade.tachiyomi.multisrc.pururin

import eu.kanade.tachiyomi.multisrc.hostlock.HostLock
import eu.kanade.tachiyomi.multisrc.hostlock.awaitSuccessRetry

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Headers
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLEncoder

/**
 * Pururin (https://pururin.me) dedicated parser, 28 Dec 2026.
 *
 * The all-languages batch pointed the 3 modules (all/en/ja) at
 * the generic engine, which picked a chapter link from another
 * gallery on the detail page, so the reader reported "no page
 * images found" (user screenshot 28 Dec 2026, "The Price of
 * Sin"). Markup verified live the same day via impit_tls
 * through the phone proxy (VM egress times out on this host):
 *  - Cards: a.card-gallery href /gallery/<id>/<slug>, cover
 *    img.card-img-top https://i.pururin.me/<hash>/cover.jpg,
 *    title .meta .title h2 (20-25 cards/page). Related-gallery
 *    sidebars are not card-gallery, so they never leak in.
 *  - Latest: /browse/tags/language/<id>/<name>?page=N newest
 *    first (site languages are only english 13010 and
 *    japanese 13011, matching the module languages); "all"
 *    uses the homepage /?page=N.
 *  - Popular: same language path with sort=most-popular;
 *    "all" uses /browse?sort=most-popular&page=N.
 *  - Search: /search?q=<query>&page=N (site search form;
 *    global, no per-language flag verified).
 *  - Detail: h1 span[itemprop=name], img.cover cover.jpg,
 *    tag links /browse/tags/<kind>/<id>/<slug> (artist/circle/
 *    parody/content/language/...), span[itemprop=numberOfPages].
 *  - Reader: one gallery = one chapter; detail embeds every
 *    thumb <cover-dir>/<n>t.jpg and /read/<id>/01/<slug> serves
 *    <cover-dir>/1.jpg, so page URLs are synthesized as
 *    <cover-dir>/<i>.jpg for i=1..N (102.jpg of the 102-page
 *    screenshot gallery verified HTTP 200).
 * No desktop UA override: the app/WebView mobile UA stays.
 * versionId = 2, host-locked, own icon per module.
 */
abstract class PururinSource(
    override val lang: String,
) : HttpSource() {
    init { HostLock.verify() }

    override val name = "Pururin"
    override val baseUrl = "https://pururin.me"
    override val supportsLatest = true
    override val versionId = 2

    private val languagePath: String? = LANGUAGE_PATHS[lang]

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    // Gelombang 3 genre/kategori asli situs (riset3).
    private class CategoryFilter :
        eu.kanade.tachiyomi.source.model.Filter.Select<String>(
            "Tag",
            arrayOf(
            "All", "Abortion", "Absorption", "Age Progression",
            "Age Regression", "Ahegao", "Alien", "Alien Girl",
            "All The Way Through", "Amputee", "Anal", "Anal Birth",
            "Analphagia", "Angel", "Anorexic", "Anthology",
            "Apron", "Armpit Licking", "Armpit Sex", "Asphyxiation",
            "Ass Expansion", "Assjob", "Aunt", "Autofellatio",
            "Autopaizuri", "Bald", "Ball Sucking", "Balljob",
            "Balls Expansion", "Bandages", "Bat", "Bat Girl",
            "Bathroom Sex", "BBM", "BBW", "BDSM",
            "Beach Sex", "Bear", "Bear Boy", "Bear Girl",
            "Beauty Mark", "Bee Boy", "Bee Girl", "Bestiality",
            "Big Areolae", "Big Ass", "Big Balls", "Big Breasts",
            "Big Clit", "Big Lips", "Big Nipples", "Big Penis",
            "Big Vagina", "Bike Shorts", "Bikini", "Bisexual",
            "Blackmail", "Blind", "Blindfold", "Blood",
            "Bloomers", "Blowjob", "Blowjob Face", "Body Modification",
            "Body Painting", "Body Swap", "Body Writing", "Bodystocking",
            "Bodysuit", "Bondage", "Brain Fuck", "Breast Expansion",
            "Breast Feeding", "Bride", "Brother", "Bukkake",
            "Bull", "Bunny Boy", "Bunny Girl", "Business Suit",
            "Butler", "Cannibalism", "Cashier", "Cat",
            "Catboy", "Catfight", "Catgirl", "CBT",
            "Centaur", "Cervix Penetration", "Chastity Belt", "Cheating",
            "Cheerleader", "Cheetah", "Chikan", "Childhood Friend",
            "Chinese Dress", "Chloroform", "Christmas", "Clamp",
            "Clit Growth", "Clit Stimulation", "Closed Eyes", "Clothed Female Nude Male",
            "Clothed Male Nude Female", "Clothed Paizuri", "Coach", "Collar",
            "Comedy", "Condom", "Coprophagia", "Corruption",
            "Corset", "Cosplay", "Cousin", "Cow",
            "Cowgirl", "Cowman", "Crossdressing", "Crotch Tattoo",
            "Crown", "Crying", "Cum Bath", "Cum In Eye",
            "Cum Out Nose", "Cum Swap", "Cunnilingus", "Cuntboy",
            "Dark Nipples", "Dark Sclera", "Dark Skin", "Daughter",
            "Deepthroat", "Deer Boy", "Deer Girl", "Defloration",
            "Demon Boy", "Demon Girl", "Detached Sleeves", "Diaper",
            "Dicknipples", "DILF", "Dinosaur", "Dog",
            "Dog Boy", "Dog Girl", "Doll", "Dolphin",
            "Donkey", "Double Anal", "Double Blowjob", "Double Penetration",
            "Double Vaginal", "Dougi", "Dragon", "Drill Hair",
            "Drugs", "Drunk", "Ear Fuck", "Eel",
            "Egg Laying", "Elder Sister", "Electric Shocks", "Elephant",
            "Elf", "Emotionless Sex", "Enema", "Exhibitionism",
            "Exposed Clothing", "Eye Penetration", "Eye-covering Bang", "Eyemask",
            "Eyepatch", "Facesitting", "Facial Hair", "Fairy",
            "Farting", "Father", "Females Only", "Femdom",
            "Feminization", "FFF Threesome", "FFM Threesome", "FFT Threesome",
            "Filming", "Fingering", "First Person Perspective", "Fish",
            "Fishnets", "Fisting", "Foot Insertion", "Foot Licking",
            "Footjob", "Forniphilia", "Fox", "Fox Boy",
            "Fox Girl", "Freckles", "Frog", "Frog Boy",
            "Frog Girl", "Frottage", "Full Body Tattoo", "Full Color",
            "Fundoshi", "Furry", "Furry on Furry", "Futanari",
            "Futanari On Female", "Futanari On Futanari", "Futanari On Male", "Futanari Only",
            "Futanarization", "Gag", "Gang Rape", "Gaping",
            "Garter Belt", "Gasmask", "Gender Bender", "Ghost",
            "Giant", "Giantess", "Glasses", "Glory Hole",
            "Gloves", "Goat Boy", "Goblin", "Gokkun",
            "Gothic", "Granddaughter", "Grandfather", "Grandmother",
            "Group Sex", "Growth", "Guro", "Gyaru",
            "Gyaru-Oh", "Gymshorts", "Hair Buns", "Hairjob",
            "Hairy", "Hairy Armpits", "Halo", "Handicapped",
            "Handjob", "Happy Sex", "Harem", "Harpy",
            "Hat", "Headless", "Heterochromia", "Hidden Sex",
            "High Heels", "Hijab", "Horns", "Horse",
            "Horse Boy", "Horse Cock", "Horse Girl", "Hotpants",
            "Huge Breasts", "Huge Penis", "Human Cattle", "Human On Furry",
            "Humiliation", "Idol", "Imouto", "Impregnation",
            "Incest", "Incomplete", "Infantilism", "Inflation",
            "Insect", "Insect Boy", "Insect Girl", "Inseki",
            "Inverted Nipples", "Invisible", "Josou Seme", "Kangaroo Girl",
            "Kappa", "Kemonomimi", "Kimono", "Kissing",
            "Kneepit Sex", "Kneesocks", "Kunoichi", "Lab Coat",
            "Lactation", "Lamia", "Large Insertions", "Latex",
            "Layer Cake", "Leash", "Leg Lock", "Legjob",
            "Leotard", "Licking", "Lingerie", "Living Clothes",
            "Lizard Girl", "Lizard Guy", "Loli", "Long Gloves",
            "Long Tongue", "Love Hotel", "Machine", "Maggot",
            "Magical Girl", "Maid", "Male On Futanari", "Male Pregnancy",
            "Maledom", "Males Only", "Masked Face", "Masturbation",
            "Mecha Boy", "Mecha Girl", "Menstruation", "Mermaid",
            "Merman", "Mesugaki", "Mesuiki", "Metal Armor",
            "Midget", "Miko", "MILF", "Military",
            "Milking", "Mind Break", "Mind Control", "Minigirl",
            "Miniguy", "Minotaur", "MMF Threesome", "MMM Threesome",
            "MMT Threesome", "Mojo", "Monkey", "Monkey Girl",
            "Monoeye", "Monster", "Monster Girl", "Moral Degeneration",
            "Mother", "Mouse Boy", "Mouse Girl", "Mouth Mask",
            "MTF Threesome", "Multimouth Blowjob", "Multiple Arms", "Multiple Breasts",
            "Multiple Paizuri", "Multiple Penises", "Muscle", "Mute",
            "Nakadashi", "Navel Fuck", "Nazi", "Necrophilia",
            "Netorare", "Netori", "Niece", "Ninja",
            "Nipple Birth", "Nipple Expansion", "Nipple Fuck", "Nipple Stimulation",
            "No Penetration", "Non-H", "Nose Fuck", "Nose Hook",
            "Novel", "Nun", "Nurse", "Nyotaimori",
            "Octopus", "Office Lady", "Oil", "Old Lady",
            "Omorashi", "Onahole", "Oni", "Onsen",
            "Oppai Loli", "Orc", "Orgasm Denial", "Orgasm Torture",
            "Out Of Order", "Oyakodon", "Paizuri", "Panda Girl",
            "Pantyhose", "Pantyjob", "Parasite", "Pasties",
            "Pegging", "Penis Birth", "Penis Enlargement", "Personality Excretion",
            "Petplay",
        ),
        ) {
        val value: String?
            get() = listOf<String?>(
                null, "2196/abortion", "2035/absorption", "1877/age-progression",
                "1785/age-regression", "1591/ahegao", "1997/alien", "1881/alien-girl",
                "1959/all-the-way-through", "1624/amputee", "1576/anal", "2192/anal-birth",
                "30318/analphagia", "1732/angel", "2269/anorexic", "1542/anthology",
                "1643/apron", "1897/armpit-licking", "1855/armpit-sex", "1960/asphyxiation",
                "2152/ass-expansion", "1736/assjob", "1766/aunt", "1905/autofellatio",
                "2070/autopaizuri", "20638/bald", "2076/ball-sucking", "2236/balljob",
                "2036/balls-expansion", "1941/bandages", "34401/bat", "22781/bat-girl",
                "1958/bathroom-sex", "1606/bbm", "1681/bbw", "1815/bdsm",
                "2464/beach-sex", "2141/bear", "22652/bear-boy", "22650/bear-girl",
                "19256/beauty-mark", "31098/bee-boy", "2358/bee-girl", "1545/bestiality",
                "1904/big-areolae", "1714/big-ass", "2027/big-balls", "1539/big-breasts",
                "1781/big-clit", "2637/big-lips", "1804/big-nipples", "1693/big-penis",
                "2104/big-vagina", "1730/bike-shorts", "1544/bikini", "1944/bisexual",
                "1701/blackmail", "2003/blind", "1740/blindfold", "1689/blood",
                "1680/bloomers", "1571/blowjob", "2078/blowjob-face", "1753/body-modification",
                "1999/body-painting", "1870/body-swap", "1562/body-writing", "2230/bodystocking",
                "1678/bodysuit", "1617/bondage", "1674/brain-fuck", "1679/breast-expansion",
                "1649/breast-feeding", "1625/bride", "1676/brother", "1667/bukkake",
                "2377/bull", "2058/bunny-boy", "1581/bunny-girl", "1631/business-suit",
                "1939/butler", "1989/cannibalism", "2151/cashier", "1972/cat",
                "1659/catboy", "2067/catfight", "1634/catgirl", "1885/cbt",
                "1987/centaur", "1600/cervix-penetration", "1840/chastity-belt", "1698/cheating",
                "1848/cheerleader", "30079/cheetah", "1632/chikan", "2746/childhood-friend",
                "2011/chinese-dress", "1791/chloroform", "1896/christmas", "19130/clamp",
                "1782/clit-growth", "37076/clit-stimulation", "22854/closed-eyes", "18164/clothed-female-nude-male",
                "35211/clothed-male-nude-female", "22655/clothed-paizuri", "1942/coach", "1677/collar",
                "2300/comedy", "1586/condom", "26803/coprophagia", "1596/corruption",
                "1658/corset", "1971/cosplay", "1748/cousin", "2627/cow",
                "1908/cowgirl", "2140/cowman", "1578/crossdressing", "21140/crotch-tattoo",
                "2046/crown", "38030/crying", "2106/cum-bath", "1947/cum-in-eye",
                "1822/cum-out-nose", "1911/cum-swap", "1587/cunnilingus", "2246/cuntboy",
                "1950/dark-nipples", "18443/dark-sclera", "1564/dark-skin", "1554/daughter",
                "1710/deepthroat", "21297/deer-boy", "25789/deer-girl", "1639/defloration",
                "1738/demon-boy", "1569/demon-girl", "37916/detached-sleeves", "1981/diaper",
                "2107/dicknipples", "1551/dilf", "18574/dinosaur", "1546/dog",
                "1851/dog-boy", "1768/dog-girl", "1957/doll", "2155/dolphin",
                "33672/donkey", "1837/double-anal", "37330/double-blowjob", "1592/double-penetration",
                "1601/double-vaginal", "1872/dougi", "1650/dragon", "38774/drill-hair",
                "1722/drugs", "1749/drunk", "1961/ear-fuck", "2074/eel",
                "1895/egg-laying", "2749/elder-sister", "1948/electric-shocks", "2303/elephant",
                "1755/elf", "1669/emotionless-sex", "1812/enema", "1612/exhibitionism",
                "20114/exposed-clothing", "2438/eye-penetration", "37442/eye-covering-bang", "1687/eyemask",
                "1756/eyepatch", "1912/facesitting", "26946/facial-hair", "1898/fairy",
                "1949/farting", "1970/father", "1664/females-only", "1618/femdom",
                "1915/feminization", "30686/fff-threesome", "1584/ffm-threesome", "2007/fft-threesome",
                "1655/filming", "1708/fingering", "1907/first-person-perspective", "2083/fish",
                "22658/fishnets", "1654/fisting", "1721/foot-insertion", "1868/foot-licking",
                "1746/footjob", "1802/forniphilia", "2450/fox", "2015/fox-boy",
                "1820/fox-girl", "1890/freckles", "1974/frog", "34842/frog-boy",
                "22660/frog-girl", "1661/frottage", "1829/full-body-tattoo", "1540/full-color",
                "1752/fundoshi", "2554/furry", "24321/furry-on-furry", "1570/futanari",
                "2753/futanari-on-female", "1886/futanari-on-futanari", "1817/futanari-on-male", "19243/futanari-only",
                "39020/futanarization", "1728/gag", "38796/gang-rape", "1656/gaping",
                "1763/garter-belt", "2105/gasmask", "1552/gender-bender", "1945/ghost",
                "1992/giant", "1695/giantess", "1582/glasses", "1955/glory-hole",
                "22664/gloves", "27741/goat-boy", "1828/goblin", "1775/gokkun",
                "1810/gothic", "1936/granddaughter", "2159/grandfather", "2136/grandmother",
                "1575/group-sex", "2304/growth", "1623/guro", "1747/gyaru",
                "2288/gyaru-oh", "1863/gymshorts", "24194/hair-buns", "1894/hairjob",
                "1700/hairy", "1750/hairy-armpits", "39048/halo", "2002/handicapped",
                "1684/handjob", "2341/happy-sex", "1666/harem", "2021/harpy",
                "2741/hat", "33921/headless", "1703/heterochromia", "21192/hidden-sex",
                "39052/high-heels", "2347/hijab", "17670/horns", "1602/horse",
                "2623/horse-boy", "1988/horse-cock", "2575/horse-girl", "1713/hotpants",
                "1573/huge-breasts", "1962/huge-penis", "1867/human-cattle", "1850/human-on-furry",
                "1821/humiliation", "2752/idol", "2342/imouto", "1568/impregnation",
                "1548/incest", "1706/incomplete", "1980/infantilism", "1599/inflation",
                "2121/insect", "2706/insect-boy", "1611/insect-girl", "1717/inseki",
                "1682/inverted-nipples", "1547/invisible", "2748/josou-seme", "26524/kangaroo-girl",
                "2263/kappa", "2751/kemonomimi", "1795/kimono", "1589/kissing",
                "1769/kneepit-sex", "2173/kneesocks", "1854/kunoichi", "1657/lab-coat",
                "1641/lactation", "2234/lamia", "1719/large-insertions", "1841/latex",
                "1893/layer-cake", "25344/leash", "1943/leg-lock", "2216/legjob",
                "1757/leotard", "2754/licking", "1734/lingerie", "1940/living-clothes",
                "1727/lizard-girl", "2330/lizard-guy", "1556/loli", "33639/long-gloves",
                "1830/long-tongue", "2203/love-hotel", "1754/machine", "2402/maggot",
                "1807/magical-girl", "1705/maid", "1818/male-on-futanari", "30600/male-pregnancy",
                "2745/maledom", "1630/males-only", "1842/masked-face", "1595/masturbation",
                "2102/mecha-boy", "1874/mecha-girl", "2274/menstruation", "1845/mermaid",
                "2497/merman", "38787/mesugaki", "39424/mesuiki", "1724/metal-armor",
                "2075/midget", "1566/miko", "1640/milf", "1729/military",
                "1620/milking", "1594/mind-break", "1553/mind-control", "1891/minigirl",
                "1696/miniguy", "2212/minotaur", "1585/mmf-threesome", "30075/mmm-threesome",
                "2116/mmt-threesome", "21307/mojo", "2197/monkey", "2489/monkey-girl",
                "27412/monoeye", "1723/monster", "1608/monster-girl", "1889/moral-degeneration",
                "1642/mother", "24793/mouse-boy", "1861/mouse-girl", "38066/mouth-mask",
                "1663/mtf-threesome", "2139/multimouth-blowjob", "1935/multiple-arms", "2231/multiple-breasts",
                "1834/multiple-paizuri", "1876/multiple-penises", "1672/muscle", "2187/mute",
                "1557/nakadashi", "1932/navel-fuck", "1816/nazi", "2193/necrophilia",
                "1604/netorare", "2755/netori", "1921/niece", "1973/ninja",
                "2318/nipple-birth", "2126/nipple-expansion", "1751/nipple-fuck", "37802/nipple-stimulation",
                "25437/no-penetration", "1794/non-h", "2486/nose-fuck", "1811/nose-hook",
                "26927/novel", "1839/nun", "1809/nurse", "19013/nyotaimori",
                "2123/octopus", "2272/office-lady", "2038/oil", "2331/old-lady",
                "31211/omorashi", "1906/onahole", "1825/oni", "2461/onsen",
                "1827/oppai-loli", "1725/orc", "1792/orgasm-denial", "2506/orgasm-torture",
                "1784/out-of-order", "1646/oyakodon", "1567/paizuri", "26569/panda-girl",
                "1670/pantyhose", "1737/pantyjob", "1598/parasite", "1760/pasties",
                "1711/pegging", "30585/penis-birth", "1574/penis-enlargement", "36058/personality-excretion",
                "1561/petplay",
            )
                .getOrNull(state)
    }
    override fun getFilterList(): FilterList = FilterList(CategoryFilter())

    override suspend fun getPopularManga(page: Int): MangasPage {
        val language = languagePath
        val path = if (language != null) {
            "/browse/tags/language/$language?sort=most-popular&page=$page"
        } else {
            "/browse?sort=most-popular&page=$page"
        }
        return listPage(path, page)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val language = languagePath
            ?: return listPage(if (page <= 1) "/" else "/?page=$page", page)
        return listPage(
            "/browse/tags/language/$language?page=$page", page,
        )
    }

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        val tag = filters.filterIsInstance<CategoryFilter>()
            .firstOrNull()?.value
        if (tag != null) {
            if (query.isNotBlank()) {
                throw IOException(
                    "Kosongkan pencarian untuk memakai filter tag",
                )
            }
            return listPage(
                "/browse/tags/content/$tag?page=$page",
                page,
            )
        }
        if (query.isBlank()) return getLatestUpdates(page)
        val url = "$baseUrl/search?q=" +
            URLEncoder.encode(query.trim(), "UTF-8") +
            "&page=$page"
        val doc = fetchDocument(url)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException(
                    "Tidak ada hasil / no results — $name: $query",
                )
            }
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private suspend fun listPage(path: String, page: Int): MangasPage {
        val doc = fetchDocument(baseUrl + path)
        val mangas = parseList(doc)
        if (mangas.isEmpty()) {
            if (page == 1) {
                throw IOException(
                    "Daftar kosong / empty list — $name: $path",
                )
            }
            return MangasPage(emptyList(), false)
        }
        return MangasPage(mangas, hasNextPage(doc, page))
    }

    private fun parseList(doc: Document): List<SManga> =
        doc.select("a.card-gallery[href*=/gallery/]")
            .mapNotNull { card ->
                val href = card.attr("href").takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                val title = card.selectFirst(".meta .title h2")
                    ?.text()?.trim()?.takeIf { it.isNotBlank() }
                    ?: card.attr("title").trim()
                        .takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                SManga.create().also { manga ->
                    manga.title = title
                    manga.url = normalizeUrl(href)
                    manga.thumbnail_url = card
                        .selectFirst("img.card-img-top")
                        ?.attr("src")?.let { absoluteUrl(it) }
                }
            }.distinctBy { it.url }

    private fun hasNextPage(doc: Document, page: Int): Boolean {
        val lastPage = doc.selectFirst(".row-gallery")
            ?.attr("data-last-page")?.toIntOrNull()
        if (lastPage != null) return page < lastPage
        return doc.select("link[rel=next]").isNotEmpty()
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) {
            return SMangaUpdate(manga, chapters)
        }
        val doc = fetchDocument(baseUrl + manga.url)
        val title = doc.selectFirst("h1 span[itemprop=name]")
            ?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("h1")?.text()?.trim()
                ?.takeIf { it.isNotBlank() }
            ?: throw IOException(
                "Galeri tidak ditemukan / gallery not found — ${manga.url}",
            )
        val pages = doc.selectFirst("span[itemprop=numberOfPages]")
            ?.text()?.trim()?.toIntOrNull()
        val details = if (fetchDetails) {
            val tags = mutableListOf<String>()
            var artist: String? = null
            doc.select("a[href*=/browse/tags/]").forEach { link ->
                val kind = TAG_KIND_REGEX.find(link.attr("href"))
                    ?.groupValues?.get(1) ?: return@forEach
                val value = link.text().trim()
                if (value.isBlank()) return@forEach
                when (kind) {
                    "artist" -> artist = value
                    "language", "scanlator", "uploader",
                    "convention", "collection" -> Unit
                    else -> tags += value
                }
            }
            SManga.create().also { created ->
                created.url = manga.url
                created.title = title
                created.thumbnail_url = doc.selectFirst("img.cover")
                    ?.attr("src")?.let { absoluteUrl(it) }
                    ?: manga.thumbnail_url
                created.author = artist
                created.artist = artist
                created.genre = tags.distinct().joinToString()
                    .takeIf { it.isNotBlank() }
                created.description = doc
                    .selectFirst("meta[name=description]")
                    ?.attr("content")?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?: pages?.let { "$it pages" }
                created.status = SManga.COMPLETED
            }
        } else {
            manga
        }
        val chapterList = if (fetchChapters) {
            listOf(
                SChapter.create().also { chapter ->
                    chapter.url = manga.url
                    chapter.name = if (pages != null) {
                        "Gallery ($pages pages)"
                    } else {
                        "Gallery"
                    }
                    chapter.chapter_number = 1f
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(details, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val doc = fetchDocument(baseUrl + chapter.url)
        val pages = doc.selectFirst("span[itemprop=numberOfPages]")
            ?.text()?.trim()?.toIntOrNull()
        val cover = doc.selectFirst("img.cover")?.attr("src")
            ?.let { absoluteUrl(it) }
        // .../<hash>/cover.jpg -> .../<hash>/<i>.jpg full pages;
        // detail thumbs are <i>t.jpg in the same directory.
        val dir = cover?.substringBeforeLast('/', "")
            ?.takeIf { it.isNotBlank() }
        // Gelombang 2: detail memuat semua thumb asli (203/203);
        // parse itu utama, sintesis cover-dir hanya fallback.
        val thumbImages = doc.select("img[src*=/][src$='t.jpg']")
                .mapNotNull { img ->
                    img.attr("src").takeIf { it.isNotBlank() }
                        ?.let { absoluteUrl(it) }
                        ?.let { thumb ->
                            THUMB_REGEX.find(thumb)?.let { match ->
                                match.groupValues[1] +
                                    match.groupValues[2] + ".jpg"
                            }
                        }
                }.distinct()
        val images = when {
            thumbImages.isNotEmpty() &&
                (pages == null || thumbImages.size >= pages) -> thumbImages
            dir != null && pages != null && pages > 0 ->
                (1..pages).map { i -> "$dir/$i.jpg" }
            else -> doc.select("img[src*=/][src$='t.jpg']")
                .mapNotNull { img ->
                    img.attr("src").takeIf { it.isNotBlank() }
                        ?.let { absoluteUrl(it) }
                        ?.let { thumb ->
                            THUMB_REGEX.find(thumb)?.let { match ->
                                match.groupValues[1] +
                                    match.groupValues[2] + ".jpg"
                            }
                        }
                }.distinct()
        }
        if (images.isEmpty()) {
            throw IOException(
                "Tidak ada halaman gambar / no page images — ${chapter.url}",
            )
        }
        return images.mapIndexed { index, imageUrl ->
            Page(index, baseUrl + chapter.url, imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url
    override fun getChapterUrl(chapter: SChapter): String =
        baseUrl + chapter.url

    private fun normalizeUrl(href: String): String {
        val path = href.removePrefix(baseUrl)
        return if (path.startsWith("/")) path else "/$path"
    }

    private fun absoluteUrl(url: String): String? = when {
        url.startsWith("http") -> url
        url.startsWith("//") -> "https:$url"
        url.startsWith("/") -> baseUrl + url
        else -> null
    }

    private suspend fun fetchDocument(url: String): Document = try {
        val body = client.newCall(GET(url, headers)).awaitSuccessRetry()
            .use { it.body.string() }
        Jsoup.parse(body, url)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException(
            "HTTP gagal / request failed: ${e.message} — $url", e,
        )
    }

    companion object {
        private val TAG_KIND_REGEX =
            Regex("""/browse/tags/([a-z]+)/""")
        private val THUMB_REGEX = Regex("""^(.*/)(\d+)t\.jpg$""")

        // Module lang -> pururin.me language tag path (verified
        // live 28 Dec 2026; the site has only these two).
        // "all" has no entry on purpose.
        private val LANGUAGE_PATHS = mapOf(
            "en" to "13010/english",
            "ja" to "13011/japanese",
        )
    }
}
