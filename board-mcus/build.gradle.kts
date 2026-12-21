plugins {
    kotlin("jvm")
}

description = "Kotl Drop CTRL (ATSAMD51J18A, STM32F303) and dittoKEYS keyboard MCU board profiles, bootloader checks, and CI export"

apply(from = rootProject.file("gradle/publishing.gradle.kts"))

kotlin {
    jvmToolchain(21)
}

dependencies {
    api(project(":compiler"))
    api(project(":compiler-embedded"))
    api(project(":board-pico"))
    api(project(":board-esp32"))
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

val exportOutDirProp = providers.gradleProperty("kotl.ciExportDir")
    .orElse(layout.buildDirectory.dir("embedded-ci-export").map { it.asFile.absolutePath })

tasks.register<JavaExec>("exportEmbeddedCiProjects") {
    description = "Exports Kotl-compiled Tier 1 ELFs and Tier 2 Pico SDK / ESP-IDF projects for online CI builds and Unicorn/QEMU emulation"
    dependsOn(tasks.named("jar"))
    classpath(sourceSets.main.get().runtimeClasspath)
    mainClass.set("com.sunnychung.lib.multiplatform.kotlite.board.mcus.ExportEmbeddedCiProjectsMainKt")
    val outProp = exportOutDirProp
    argumentProviders.add(CommandLineArgumentProvider { listOf(outProp.get()) })
}
