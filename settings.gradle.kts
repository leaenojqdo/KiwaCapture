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
        // Independent Maven Central mirror for KotlinX artifacts. The primary
        // Central endpoint intermittently returned "artifact not found" for
        // kotlinx-coroutines-android:1.10.2 in Actions despite successful
        // resolutions on earlier runs. Keep Maven Central as the normal fallback.
        maven {
            name = "MavenCentralGoogleMirrorKotlinX"
            url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
            content {
                includeGroup("org.jetbrains.kotlinx")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "KiwaCapture"
include(":app")
