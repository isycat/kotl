plugins {
    kotlin("jvm")
}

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

tasks.withType<Test> {
    useJUnitPlatform()
    System.getProperty("kotl.updateBaselines")?.let { systemProperty("kotl.updateBaselines", it) }
}
