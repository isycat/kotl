// The playground page: kotl, and Kotlin checked by K2, in dittoCODE's editor in the browser. A build of its own, which
// kotl's never includes: it takes the published editor (com.isycat:ditto-ide), and nothing of kotl depends on that.
rootProject.name = "kotl-playground"

pluginManagement {
    repositories {
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        exclusiveContent {
            forRepository { maven("https://repo.isycat.com") }
            filter { includeGroupAndSubgroups("com.isycat") }
        }
        // Compose's AndroidX libraries are on Google's repository only.
        exclusiveContent {
            forRepository { google() }
            filter { includeGroupByRegex("""androidx\..*""") }
        }
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}
