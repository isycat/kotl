plugins {
    kotlin("jvm")
    `java-gradle-plugin`
}

kotlin {
    jvmToolchain(21)
}

gradlePlugin {
    plugins {
        register("kotl") {
            id = "com.isycat.kotl"
            implementationClass = "com.sunnychung.lib.multiplatform.kotlite.gradle.KotlGradlePlugin"
            displayName = "Kotl Automatic Source Dependency & Compatibility Plugin"
            description = "Resolves Kotlin source dependencies, verifies Kotl compatibility profiles, and publishes verified Kotl YAML manifests."
        }
    }
}

dependencies {
    implementation(project(":source-index"))
    implementation(project(":interpreter"))
    implementation(project(":stdlib"))
    implementation(project(":board-pico"))

    testImplementation(gradleTestKit())
    testImplementation(kotlin("test-junit5"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
