pluginManagement {
    includeBuild("build-logic")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        google()
        mavenCentral()
    }
}

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

rootProject.name = "not-infuse"

include(":app")
include(":quest")
include(":core:model")
include(":core:diagnostics")
include(":core:party")
include(":core:plex")
include(":core:jellyfin")
include(":core:playback")
include(":core:downloads")
include(":core:designsystem")
include(":core:tvhome")
include(":feature:onboarding")
include(":feature:home")
include(":feature:downloads")
include(":feature:settings")

include(":feature:details")
include(":feature:player")
include(":feature:library")
include(":feature:livetv")
include(":feature:search")
include(":feature:collection")
include(":feature:person")

include(":tools:probe")
