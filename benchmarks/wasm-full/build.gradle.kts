import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

// Full-host Wasm binary (:interpreter + :stdlib, no benchmark harness) for isolated Wasm size tracking.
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
            implementation(project(":stdlib"))
        }
    }
}
