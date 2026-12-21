plugins {
    kotlin("jvm")
}

description = "Kotl RP2040 and RP2350 (Arm Cortex-M33 & RISC-V Hazard3) board profiles, simulator, and post-link verifier"

apply(from = rootProject.file("gradle/publishing.gradle.kts"))

kotlin {
    jvmToolchain(21)
}

dependencies {
    api(project(":compiler"))
    api(project(":compiler-embedded"))
    implementation(project(":interpreter"))

    testImplementation(kotlin("test-junit5"))
    testImplementation(project(":source-index"))
    testImplementation(project(":stdlib"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

val updateBaselinesProp = providers.systemProperty("kotl.updateBaselines")

tasks.withType<Test> {
    useJUnitPlatform()
    if (updateBaselinesProp.isPresent) {
        systemProperty("kotl.updateBaselines", updateBaselinesProp.get())
    }
}
