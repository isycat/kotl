import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.targets.wasm.binaryen.BinaryenEnvSpec
import org.jetbrains.kotlin.gradle.targets.wasm.binaryen.BinaryenPlugin
import org.jetbrains.kotlin.gradle.targets.wasm.d8.D8EnvSpec
import org.jetbrains.kotlin.gradle.targets.wasm.d8.D8Plugin

plugins {
    kotlin("multiplatform") apply false
    kotlin("jvm") apply false
}

/** Tools Kotlin downloads for the build (V8, which runs the Wasm tests), kept in the build's own folder. */
val tools = layout.buildDirectory.dir("tools")

subprojects {
    group = "com.isycat.kotl"
    version = providers.gradleProperty("publishVersion").orElse("0.1.0-SNAPSHOT").get()

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        maxHeapSize = "1g"
        // A failure's whole message goes to the log: compiler and sanitizer output is only in the message.
        testLogging { exceptionFormat = TestExceptionFormat.FULL }
    }

    @OptIn(ExperimentalWasmDsl::class)
    plugins.withType<D8Plugin> { the<D8EnvSpec>().installationDirectory.set(tools.map { it.dir("d8") }) }

    @OptIn(ExperimentalWasmDsl::class)
    plugins.withType<BinaryenPlugin> { the<BinaryenEnvSpec>().installationDirectory.set(tools.map { it.dir("binaryen") }) }
}
