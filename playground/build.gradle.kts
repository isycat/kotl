import org.gradle.kotlin.dsl.support.serviceOf
import org.gradle.api.tasks.util.PatternFilterable
import org.gradle.api.file.ArchiveOperations
import org.jetbrains.kotlin.gradle.targets.js.ir.DefaultIncrementalSyncTask

plugins {
    kotlin("multiplatform") version "2.4.21"
    kotlin("plugin.compose") version "2.4.21"
}

val editor = "0.12.0-SNAPSHOT"
val host = "0.34.0"
val kotl = "0.1.0-SNAPSHOT"
val compose = "1.13.0"
val skiko = "0.156.1"
// The compiler the editor analyses Kotlin with: its standard library for the browser must match.
val embeddedKotlin = "2.5.0"

kotlin {
    jvmToolchain(21)
    jvm()
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmJs {
        browser {
            commonWebpackConfig { outputFileName = "playground.js" }
            // The page's own code is what the runner's tests cover, on the JVM.
            testTask { enabled = false }
        }
        binaries.executable()
    }

    sourceSets {
        commonMain.dependencies {
            implementation("com.isycat.kotl:interpreter:$kotl")
            implementation("com.isycat.kotl:stdlib:$kotl")
            implementation("org.jetbrains.compose.runtime:runtime:$compose")
        }
        commonTest.dependencies { implementation(kotlin("test")) }
        wasmJsMain.dependencies {
            implementation("com.isycat:ditto-ide:$editor")
            implementation("com.isycat:ditto-ide-kotlin:$editor")
            implementation("com.isycat:toolkit-widgets:$host")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            implementation("org.jetbrains.compose.foundation:foundation:$compose")
            implementation("org.jetbrains.compose.ui:ui:$compose")
        }
    }
}

// Files the page serves out of published artifacts: Skiko's runtime, the editor's fonts and colours, the toolkit's symbols.
fun held(name: String, artifact: String) = configurations.create(name) { isCanBeConsumed = false; isTransitive = false }
    .also { dependencies.add(name, artifact) }

val archives = serviceOf<ArchiveOperations>()
fun Configuration.entries(select: PatternFilterable.() -> Unit) =
    files(elements.map { jars -> jars.map { archives.zipTree(it.asFile).matching(select) } })

val skikoFiles = held("skikoRuntime", "org.jetbrains.skiko:skiko-wasm-js:$skiko:skiko-runtime").entries { include("*.mjs", "*.wasm") }
tasks.withType<DefaultIncrementalSyncTask>().configureEach {
    if (name.startsWith("wasmJs") && "Executable" in name) from.from(skikoFiles)
}

val editorFiles = held("editorFiles", "com.isycat:ditto-ide-jvm:$editor").entries {
    include("ditto/ide/fonts/SourceCodePro-*.ttf", "ditto/ide/themes/isycat.icls", "ditto/ide/schemes/*.xml")
}
val symbols = held("symbolsFont", "com.isycat:toolkit-widgets-jvm:$host").entries { include("fonts/toolkit-symbols.ttf") }
tasks.named<ProcessResources>("wasmJsProcessResources") {
    from(editorFiles) { eachFile { path = path.removePrefix("ditto/ide/") }; includeEmptyDirs = false }
    from(symbols)
}

// The compiler the page runs: the published editor's analysis, and what it analyses Kotlin with.
val k2Editor by configurations.creating {
    isCanBeConsumed = false
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType.attribute, org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType.jvm)
    }
}
val k2Stdlib = held("k2Stdlib", "org.jetbrains.kotlin:kotlin-stdlib-wasm-js:$embeddedKotlin@klib")
// The analysis alone, which reads no Gradle build.
dependencies { k2Editor("com.isycat:ditto-ide-jvm:$editor") { exclude(group = "org.gradle") } }
tasks.register<Sync>("k2Libraries") {
    description = "Gathers the compiler's jars and its browser standard library in build/k2-libraries."
    from(k2Editor) {
        include("ditto-ide-jvm-*.jar", "kotlin-compiler-embeddable-*.jar", "kotlin-stdlib-*.jar", "kotlin-reflect-*.jar",
            "kotlin-script-runtime-*.jar", "kotlin-scripting-*.jar", "kotlin-assignment-*.jar", "kotlin-sam-with-*.jar",
            "kotlin-serialization-*.jar", "kotlinx-coroutines-core-jvm-*.jar", "annotations-*.jar",
            "kotlinx-serialization-core-jvm-*.jar", "kotlinx-serialization-json-jvm-*.jar")
    }
    from(k2Stdlib) { rename { "stdlib.klib" } }
    into(layout.buildDirectory.dir("k2-libraries"))
}
