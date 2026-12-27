pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://www.jitpack.io")
    }
}
rootProject.name = "tachirust-extensions"
include(":lib-multisrc:mangadex")
include(":lib-multisrc:mangathemesia")
include(":lib-multisrc:zeistmanga")
include(":lib-multisrc:zmanga")
include(":src:en:mangadex")
include(":src:id:mangadex")
include(":src:id:komikstation")
include(":src:id:manhwalist")
include(":src:id:ngomik")
include(":src:id:reyume")
include(":src:id:lepoytl")
include(":src:id:ngamenkomik")
include(":src:id:shiyurasub")
include(":src:id:rosyscans")
include(":src:id:aarlas")
include(":src:id:iniotaku")
include(":src:id:maidmanga")
include(":src:id:dojing")
include(":src:id:kanzenin")
include(":src:id:komikdewasak")
include(":src:id:komikindo")
include(":src:id:komiktap")
include(":src:id:mihentai")
include(":src:id:sasangeyou")
include(":src:id:lightsaber")
include(":src:id:crotpedia")
include(":src:id:mangapoi")
include(":src:id:shirodoujin")
include(":src:id:komikmu")
include(":src:id:noromax")
include(":src:id:mangasusu")
include(":src:id:komikremaja")
include(":src:id:apkomik")
