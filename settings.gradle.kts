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
include(":src:id:idaman")
include(":src:id:idcampuran")
include(":src:id:iddewasa")
