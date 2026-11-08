import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

// The interpreter: lexer, parser, semantic analyser and evaluator, in common code for the JVM and the browser (Wasm).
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

    sourceSets {
        commonMain.dependencies {
            implementation("co.touchlab:kermit:2.0.4")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}
