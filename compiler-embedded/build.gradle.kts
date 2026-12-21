plugins {
    kotlin("jvm")
}

description = "Kotl zero-overhead freestanding C11 code generator, differential test harness, and YAML 1.2 storage/source-map reports"

apply(from = rootProject.file("gradle/publishing.gradle.kts"))

kotlin {
    jvmToolchain(21)
}

dependencies {
    api(project(":compiler"))
    implementation(project(":interpreter"))
    implementation(project(":stdlib"))

    testImplementation(kotlin("test-junit5"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
