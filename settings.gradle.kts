pluginManagement {
    includeBuild("build-logic")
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
    }
}

rootProject.name = "copiloto-libre"

include(":app")
include(":core:common")
include(":core:designsystem")
include(":core:config")
include(":core:database")
include(":core:audio")
include(":core:ml")
include(":core:ml-native")
include(":core:domain")
include(":core:platform")
include(":feature:driving")
include(":feature:enrollment")
include(":feature:settings")
include(":feature:diagnostics")
