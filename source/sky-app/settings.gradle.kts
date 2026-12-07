pluginManagement {
    includeBuild("build-logic")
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

rootProject.name = "planetarium-sky"

// Core architecture modules (PLAN.md Section 3)
include(":app")
include(":kernel")
include(":kernel:compat")
include(":plugin-api")
include(":plugin-loader")
include(":capabilities:security")
include(":capabilities:storage")
include(":capabilities:permission")
include(":capabilities:media")
include(":capabilities:scheduler")
include(":capabilities:notify")
include(":capabilities:network")
include(":default-assets")

// Auto-discover compile-time plugins under plugins/plugin-*
val pluginsRoot = file("plugins")
if (pluginsRoot.isDirectory) {
    pluginsRoot.listFiles()
        ?.filter { it.isDirectory && it.name.startsWith("plugin-") && File(it, "build.gradle.kts").isFile }
        ?.sortedBy { it.name }
        ?.forEach { dir ->
            include(":plugins:${dir.name}")
        }
}
