import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

plugins {
    kotlin("multiplatform")
}

kotlin {
    jvmToolchain(21)
    jvm()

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
        jvmTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

val jvmRuntimeClasspath = configurations.named("jvmRuntimeClasspath")
val jvmMainJar = tasks.named("jvmJar")
val inventoryFile = layout.projectDirectory.file("../doc/design/operation-inventory.yaml")

val generateOperationInventory = tasks.register<JavaExec>("generateOperationInventory") {
    description = "Generates doc/design/operation-inventory.yaml from live :interpreter and :stdlib modules"
    dependsOn(jvmMainJar)
    classpath(jvmMainJar, jvmRuntimeClasspath)
    mainClass.set("benchmarks.OperationInventoryMainKt")
    outputs.file(inventoryFile)
    val target = inventoryFile
    argumentProviders.add(CommandLineArgumentProvider { listOf(target.asFile.absolutePath) })
}

tasks.named<Test>("jvmTest") {
    inputs.file(inventoryFile)
    mustRunAfter(generateOperationInventory)
}

tasks.register<JavaExec>("runJvmBenchmarks") {
    description = "Runs the 5-process JVM benchmark suite and writes raw + summary measurements"
    dependsOn(jvmMainJar)
    classpath(jvmMainJar, jvmRuntimeClasspath)
    mainClass.set("benchmarks.JvmBenchmarkMainKt")
    val outFile = layout.buildDirectory.file("reports/benchmarks/jvm-baseline.yaml")
    outputs.file(outFile)
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(
            "--mode=driver",
            "--processes=5",
            "--warmup=50",
            "--init-warmup=5",
            "--iterations=35",
            "--out=${outFile.get().asFile.absolutePath}",
        )
    })
}
