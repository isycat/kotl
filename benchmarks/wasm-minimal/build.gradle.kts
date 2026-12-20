import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

// Minimal-host Wasm binary depending ONLY on :interpreter (no :stdlib, no benchmark harness) for exact Wasm size tracking.
plugins {
    kotlin("multiplatform")
}

kotlin {
    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        d8()
        binaries.executable()
    }

    sourceSets {
        commonMain.dependencies {
            implementation(project(":interpreter"))
        }
    }
}
