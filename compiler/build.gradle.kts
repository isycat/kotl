plugins {
    kotlin("jvm")
}

description = "Kotl ahead-of-time IR lowerer, reachability pruner, IR optimizer, verifier, and static KOTL-XMM storage analyzer"

apply(from = rootProject.file("gradle/publishing.gradle.kts"))

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(project(":interpreter"))

    testImplementation(project(":stdlib"))
    testImplementation(kotlin("test-junit5"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
