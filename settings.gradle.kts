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
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // Only the USB (UVC) camera library is pulled from JitPack.
        maven("https://jitpack.io") {
            content { includeGroupByRegex("com\\.github\\.jiangdongguo.*") }
        }
    }
}

rootProject.name = "Fpv-agroguardian"
include(":app")
 