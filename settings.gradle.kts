pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
    plugins {
        kotlin("multiplatform") version "2.4.21"
        kotlin("jvm") version "2.4.21"
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

rootProject.name = "kotl"

// When another build includes this one, its outputs go to build/included-by/<including build's folder>-<path hash>/
// so builds that run at the same time never write the same files.
generateSequence(gradle) { it.parent }.last().takeIf { it !== gradle }?.startParameter?.let { start ->
    val root = (start.projectDir ?: start.currentDir).canonicalFile
    val folder = "build/included-by/${root.name}-${"%08x".format(root.path.hashCode())}"
    gradle.beforeProject { layout.buildDirectory.set(layout.projectDirectory.dir(folder)) }
}

include(":interpreter")
include(":stdlib")
include(":stdlib-generator")
include(":source-index")
include(":kotl-gradle-plugin")
include(":compiler")
include(":compiler-embedded")
include(":board-pico")
include(":board-esp32")
include(":board-mcus")

// Local/CI verification and benchmark harnesses: excluded when another build includes kotl via includeBuild.
if (gradle.parent == null) {
    include(":benchmarks")
    include(":benchmarks:wasm-minimal")
    include(":benchmarks:wasm-full")
}
