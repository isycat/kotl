plugins {
    kotlin("jvm")
}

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

tasks.withType<Test> {
    useJUnitPlatform()
    System.getProperty("kotl.updateBaselines")?.let { systemProperty("kotl.updateBaselines", it) }
}
