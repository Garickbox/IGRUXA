pluginManagement {
    repositories {
        maven { url = uri("https://jitpack.io") }
        maven { url = uri("https://maven-central-eu.storage-download.googleapis.com/maven2/") }
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories {
        maven {
            url = uri("https://jitpack.io")
            content {
                includeGroupByRegex("com\\.github\\..*")
            }
        }
        maven {
            url = uri("https://maven-central-eu.storage-download.googleapis.com/maven2/")
        }
        google()
        mavenCentral {
            content {
                excludeGroupByRegex("com\\.github\\..*")
            }
        }
    }
}

rootProject.name = "IGRUXA"
include(":app", ":tv")
