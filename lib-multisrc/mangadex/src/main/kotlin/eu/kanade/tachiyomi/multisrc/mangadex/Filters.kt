package eu.kanade.tachiyomi.multisrc.mangadex

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList

/** Genre, theme, format, origin and status filters for MangaDex search. */
internal data class Tag(val name: String, val id: String)

internal class TagFilter(name: String, val tag: Tag) : Filter.TriState(name)
internal class TagGroup(name: String, tags: List<Tag>) :
    Filter.Group<TagFilter>(name, tags.map { TagFilter(it.name, it) })

internal class SortFilter : Filter.Select<String>(
    "Sort / Urutkan",
    arrayOf("Relevance", "Latest update", "Most followed", "Highest rated", "Newest", "Title A-Z"),
)
internal class StatusFilter : Filter.Select<String>(
    "Status",
    arrayOf("All", "Ongoing", "Completed", "Hiatus", "Cancelled"),
)
internal class OriginFilter : Filter.Select<String>(
    "Origin / Asal",
    arrayOf("All forms", "Manga (Japanese)", "Manhwa (Korean)", "Manhua (Chinese)", "Comic (English)", "Komik (Indonesia)"),
)
internal class DemographicFilter : Filter.Select<String>(
    "Demographic",
    arrayOf("All", "Shounen", "Shoujo", "Seinen", "Josei"),
)

internal val GENRE_TAGS = listOf(
        Tag("Action", "391b0423-d847-456f-aff0-8b0cfc03066b"),
        Tag("Adventure", "87cc87cd-a395-47af-b27a-93258283bbc6"),
        Tag("Aliens", "e64f6742-c834-471d-8d72-dd51fc02b835"),
        Tag("Animals", "3de8c75d-8ee3-48ff-98ee-e20a65c86451"),
        Tag("Boys' Love", "5920b825-4181-4a17-beeb-9918b0ff7a30"),
        Tag("Comedy", "4d32cc48-9f00-4cca-9b5a-a839f0764984"),
        Tag("Cooking", "ea2bc92d-1c26-4930-9b7c-d5c0dc1b6869"),
        Tag("Crime", "5ca48985-9a9d-4bd8-be29-80dc0303db72"),
        Tag("Crossdressing", "9ab53f92-3eed-4e9b-903a-917c86035ee3"),
        Tag("Delinquents", "da2d50ca-3018-4cc0-ac7a-6b7d472a29ea"),
        Tag("Demons", "39730448-9a5f-48a2-85b0-a70db87b1233"),
        Tag("Drama", "b9af3a63-f058-46de-a9a0-e0c13906197a"),
        Tag("Fantasy", "cdc58593-87dd-415e-bbc0-2ec27bf404cc"),
        Tag("Genderswap", "2bd2e8d0-f146-434a-9b51-fc9ff2c5fe6a"),
        Tag("Ghosts", "3bb26d85-09d5-4d2e-880c-c34b974339e9"),
        Tag("Girls' Love", "a3c67850-4684-404e-9b7f-c69850ee5da6"),
        Tag("Gyaru", "fad12b5e-68ba-460e-b933-9ae8318f5b65"),
        Tag("Harem", "aafb99c1-7f60-43fa-b75f-fc9502ce29c7"),
        Tag("Historical", "33771934-028e-4cb3-8744-691e866a923e"),
        Tag("Horror", "cdad7e68-1419-41dd-bdce-27753074a640"),
        Tag("Isekai", "ace04997-f6bd-436e-b261-779182193d3d"),
        Tag("Mafia", "85daba54-a71c-4554-8a28-9901a8b0afad"),
        Tag("Magic", "a1f53773-c69a-4ce5-8cab-fffcd90b1565"),
        Tag("Magical Girls", "81c836c9-914a-4eca-981a-560dad663e73"),
        Tag("Mahjong", "cb562697-929f-4d28-9d66-6d3995bf2592"),
        Tag("Martial Arts", "799c202e-7daa-44eb-9cf7-8a3c0441531e"),
        Tag("Mecha", "50880a9d-5440-4732-9afb-8f457127e836"),
        Tag("Medical", "c8cbe35b-1b2b-4a3f-9c37-db84c4514856"),
        Tag("Military", "ac72833b-c4e9-4878-b9db-6c8a4a99444a"),
        Tag("Monster Girls", "dd1f77c5-dea9-4e2b-97ae-224af09caf99"),
        Tag("Monsters", "36fd93ea-e8b8-445e-b836-358f02b3d33d"),
        Tag("Music", "f42fbf9e-188a-447b-9fdc-f19dc1e4d685"),
        Tag("Mystery", "ee968100-4191-4968-93d3-f82d72be7e46"),
        Tag("Ninja", "489dd859-9b61-4c37-af75-5b18e88daafc"),
        Tag("Office Workers", "92d6d951-ca5e-429c-ac78-451071cbf064"),
        Tag("Philosophical", "b1e97889-25b4-4258-b28b-cd7f4d28ea9b"),
        Tag("Police", "df33b754-73a3-4c54-80e6-1a74a8058539"),
        Tag("Post-Apocalyptic", "9467335a-1b83-4497-9231-765337a00b96"),
        Tag("Psychological", "3b60b75c-a2d7-4860-ab56-05f391bb889c"),
        Tag("Reincarnation", "0bc90acb-ccc1-44ca-a34a-b9f3a73259d0"),
        Tag("Reverse Harem", "65761a2a-415e-47f3-bef2-a9dababba7a6"),
        Tag("Romance", "423e2eae-a7a2-4a8b-ac03-a8351462d71d"),
        Tag("Samurai", "81183756-1453-4c81-aa9e-f6e1b63be016"),
        Tag("School Life", "caaa44eb-cd40-4177-b930-79d3ef2afe87"),
        Tag("Sci-Fi", "256c8bd9-4904-4360-bf4f-508a76d67183"),
        Tag("Slice of Life", "e5301a23-ebd9-49dd-a0cb-2add944c7fe9"),
        Tag("Sports", "69964a64-2f90-4d33-beeb-f3ed2875eb4c"),
        Tag("Superhero", "7064a261-a137-4d3a-8848-2d385de3a99c"),
        Tag("Supernatural", "eabc5b4c-6aff-42f3-b657-3e90cbd00b75"),
        Tag("Survival", "5fff9cde-849c-4d78-aab0-0d52b2ee1d25"),
        Tag("Thriller", "07251805-a27e-4d59-b488-f0bfbec15168"),
        Tag("Time Travel", "292e862b-2d17-4062-90a2-0356caa4ae27"),
        Tag("Traditional Games", "31932a7e-5b8e-49a6-9f12-2afa39dc544c"),
        Tag("Tragedy", "f8f62932-27da-4fe4-8ee1-6779a8c5edba"),
        Tag("Vampires", "d7d1730f-6eb0-4ba6-9437-602cac38664c"),
        Tag("Video Games", "9438db5a-7e2a-4ac0-b39e-e0d95a34b8a8"),
        Tag("Villainess", "d14322ac-4d6f-4e9b-afd9-629d5f4d8a41"),
        Tag("Virtual Reality", "8c86611e-fab7-4986-9dec-d1a2f44acdd5"),
        Tag("Wuxia", "acc803a4-c95a-4c22-86fc-eb6b582d82a2"),
        Tag("Zombies", "631ef465-9aba-4afb-b0fc-ea10efe274a8"),
        // Content tags (safe+suggestive relevant, excludable).
        // Incest/Loli/Shota intentionally omitted: outside content policy.
        Tag("Gore", "b29d6a3d-1569-4e7a-8caf-7557bc92cd5d"),
        Tag("Sexual Violence", "97893a4c-12af-4dac-b6be-0dffb353568e")
)
internal val FORMAT_TAGS = listOf(
        Tag("4-Koma", "b11fda93-8f1d-4bef-b2ed-8803d3733170"),
        Tag("Adaptation", "f4122d1c-3b44-44d0-9936-ff7502c39ad3"),
        Tag("Anthology", "51d83883-4103-437c-b4b1-731cb73d786c"),
        Tag("Award Winning", "0a39b5a1-b235-4886-a747-1d05d216532d"),
        Tag("Doujinshi", "b13b2a48-c720-44a9-9c77-39c9979373fb"),
        Tag("Fan Colored", "7b2ce280-79ef-4c09-9b58-12b7c23a9b78"),
        Tag("Full Color", "f5ba408b-0e7a-484d-8d49-4e9125ac96de"),
        Tag("Long Strip", "3e2b8dae-350e-4ab8-a8ce-016e844b9f0d"),
        Tag("Official Colored", "320831a8-4026-470b-94f6-8353740e6f04"),
        Tag("Oneshot", "0234a31e-a729-4e28-9d6a-3f87c4966b9e"),
        Tag("Self-Published", "891cf039-b895-47f0-9229-bef4c96eccd4"),
        Tag("Web Comic", "e197df38-d0e7-43b5-9b09-2842d0c326dd")
)

internal fun mangaDexFilters(): FilterList = FilterList(
    SortFilter(),
    StatusFilter(),
    OriginFilter(),
    DemographicFilter(),
    Filter.Separator(),
    TagGroup("Format (webtoon, long strip, full color, ...)", FORMAT_TAGS),
    TagGroup("Genre & theme / Genre & tema", GENRE_TAGS),
)
