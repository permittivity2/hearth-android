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
        // hearth-chat-core (the chat's end-to-end encryption): put here by tools/fetch-chat-core.sh, checked against
        // third_party/hearth-chat-core.pin; only that one group is ever looked for here
        maven {
            url = uri("third_party/maven")
            content { includeGroup("com.silverliningsllc.hearth") }
        }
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
