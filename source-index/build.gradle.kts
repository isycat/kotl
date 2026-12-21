plugins {
    kotlin("jvm")
}

description = "Kotl source dependency indexer, YAML 1.2 compatibility manifest validator, and selective reachability verifier"

apply(from = rootProject.file("gradle/publishing.gradle.kts"))

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(project(":interpreter"))
    implementation(project(":stdlib"))

    testImplementation(kotlin("test-junit5"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
