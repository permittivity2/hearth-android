pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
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

rootProject.name = "hearth-android"
include(":app")
include(":core:api")
include(":core:auth")
include(":core:ui")
include(":core:cache")
include(":feature:mail")
include(":feature:drive")
include(":feature:notes")
include(":feature:chat")
include(":feature:contacts")
include(":feature:calendar")
