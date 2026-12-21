plugins {
    kotlin("jvm")
    `java-gradle-plugin`
}

description = "Kotl Gradle plugin for automatic source dependency resolution, compatibility verification, manifest publishing, and embedded firmware builds"

apply(from = rootProject.file("gradle/publishing.gradle.kts"))

kotlin {
    jvmToolchain(21)
}

gradlePlugin {
    plugins {
        register("kotl") {
            id = "com.isycat.kotl"
            implementationClass = "com.sunnychung.lib.multiplatform.kotlite.gradle.KotlGradlePlugin"
            displayName = "Kotl Automatic Source Dependency & Compatibility Plugin"
            description = "Resolves Kotlin source dependencies, verifies Kotl compatibility profiles, publishes verified Kotl YAML manifests, and builds verified embedded firmware."
        }
    }
}

dependencies {
    implementation(project(":source-index"))
    implementation(project(":interpreter"))
    implementation(project(":stdlib"))
    implementation(project(":board-pico"))
    implementation(project(":board-esp32"))
    implementation(project(":board-mcus"))

    testImplementation(gradleTestKit())
    testImplementation(kotlin("test-junit5"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
