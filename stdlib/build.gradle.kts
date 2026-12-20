import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

// The standard library scripts can install: delegations to Kotlin's own, generated from the declarations in
// src/kotlinheader by :stdlib-generator, and the hand-written classes they use.
plugins {
    kotlin("multiplatform")
}

val generator by configurations.creating

dependencies {
    generator(project(":stdlib-generator"))
}

val headers = layout.projectDirectory.dir("src/kotlinheader")
val generated = layout.buildDirectory.dir("generated/stdlib")

val generateStdlib by tasks.registering(JavaExec::class) {
    description = "Writes the standard library's delegations from the declarations in src/kotlinheader"
    classpath = generator
    mainClass.set("com.sunnychung.lib.multiplatform.kotlite.stdlib.generator.GenerateKt")
    val (from, to) = headers to generated
    inputs.dir(from)
    outputs.dir(to)
    argumentProviders.add(CommandLineArgumentProvider { listOf(from.asFile.absolutePath, to.get().asFile.absolutePath) })
}

kotlin {
    jvmToolchain(21)
    jvm()

    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        d8()
    }

    linuxX64()
    linuxArm64()
    mingwX64 {
        binaries.all {
            linkerOpts("-Wl,--stack,8388608")
        }
    }
    macosArm64()
    macosX64()
    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonMain {
            kotlin.srcDir(generateStdlib)
            dependencies {
                implementation(project(":interpreter"))
                implementation("co.touchlab:kermit:2.0.4")
            }
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

apply(from = rootProject.file("gradle/publishing.gradle.kts"))
