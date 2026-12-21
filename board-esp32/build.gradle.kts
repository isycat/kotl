plugins {
    kotlin("jvm")
}

description = "Kotl ESP32-C3 and ESP32-C6 (ESP-IDF v5.3.2 RISC-V) component generator, reconnect simulator, and application-only verifier"

apply(from = rootProject.file("gradle/publishing.gradle.kts"))

kotlin {
    jvmToolchain(21)
}

dependencies {
    api(project(":compiler"))
    api(project(":compiler-embedded"))
    implementation(project(":board-pico"))
    implementation(project(":interpreter"))
    implementation(project(":stdlib"))

    testImplementation(kotlin("test-junit5"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

val updateBaselinesProp = providers.systemProperty("kotl.updateBaselines")

tasks.withType<Test> {
    useJUnitPlatform()
    if (updateBaselinesProp.isPresent) {
        systemProperty("kotl.updateBaselines", updateBaselinesProp.get())
    }
}
