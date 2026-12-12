pluginManagement {
    includeBuild("gradle/build-logic")
    repositories {
        google()
        // FORK -->
        maven(url = "https://maven-central.storage-download.googleapis.com/maven2")
        // <-- FORK
        mavenCentral()
        gradlePluginPortal()
        maven(url = "https://www.jitpack.io")
    }
}

dependencyResolutionManagement {
    versionCatalogs {
        create("mihonx") {
            from(files("gradle/mihon.versions.toml"))
        }
        // FORK -->
        create("fork") {
            from(files("gradle/fork.versions.toml"))
        }
        // <-- FORK
    }

    @Suppress("UnstableApiUsage")
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)

    @Suppress("UnstableApiUsage")
    repositories {
        google()
        // FORK -->
        maven(url = "https://maven-central.storage-download.googleapis.com/maven2")
        // <-- FORK
        mavenCentral()
        maven(url = "https://www.jitpack.io")
    }
}

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

rootProject.name = "Mihon"
include(":app")
include(":baseline-profile")
include(":core-metadata")
include(":core:archive")
include(":core:common")
include(":core:metro")
include(":core:navigation")
include(":data")
include(":domain")
include(":i18n")
// FORK -->
include(":i18n-fork")
include(":sync")
// <-- FORK
include(":icons:custom-material-symbols")
include(":icons:material-symbols")
include(":icons:simple-icons")
include(":presentation-core")
include(":presentation-widget")
include(":source-api")
include(":source-local")
include(":telemetry")
