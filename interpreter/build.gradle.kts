import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

// The interpreter: lexer, parser, semantic analyser and evaluator, in common code for JVM, Wasm and Kotlin/Native.
plugins {
    kotlin("multiplatform")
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
        // Match Linux/macOS's 8 MB default thread stack so debug test binaries don't hit Windows' 1 MB PE stack limit during recursion tests.
        binaries.all {
            linkerOpts("-Wl,--stack,8388608")
        }
    }
    macosArm64()
    macosX64()
    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonMain.dependencies {
            implementation("co.touchlab:kermit:2.0.4")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

apply(from = rootProject.file("gradle/publishing.gradle.kts"))
