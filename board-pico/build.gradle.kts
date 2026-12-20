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
