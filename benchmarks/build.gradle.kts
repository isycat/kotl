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
        jvmMain.dependencies {
            implementation(project(":compiler"))
            implementation(project(":compiler-embedded"))
        }
        jvmTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

val jvmRuntimeClasspath = configurations.named("jvmRuntimeClasspath")
val jvmMainJar = tasks.named("jvmJar")
val inventoryFile = layout.projectDirectory.file("../doc/design/operation-inventory.yaml")
val featureMatrixYamlFile = layout.projectDirectory.file("../doc/design/feature-matrix.yaml")
val featureMatrixMdFile = layout.projectDirectory.file("../doc/design/feature-matrix.md")

val generateOperationInventory = tasks.register<JavaExec>("generateOperationInventory") {
    description = "Generates doc/design/operation-inventory.yaml from live :interpreter and :stdlib modules"
    dependsOn(jvmMainJar)
    classpath(jvmMainJar, jvmRuntimeClasspath)
    mainClass.set("benchmarks.OperationInventoryMainKt")
    outputs.file(inventoryFile)
    val target = inventoryFile
    argumentProviders.add(CommandLineArgumentProvider { listOf(target.asFile.absolutePath) })
}

val generateFeatureMatrix = tasks.register<JavaExec>("generateFeatureMatrix") {
    description = "Executes all core-1 feature fixtures against interpreter and firmware compiler and writes doc/design/feature-matrix.{yaml,md}"
    dependsOn(jvmMainJar)
    classpath(jvmMainJar, jvmRuntimeClasspath)
    mainClass.set("benchmarks.FeatureMatrixMainKt")
    outputs.files(featureMatrixYamlFile, featureMatrixMdFile)
    val yamlTarget = featureMatrixYamlFile
    val mdTarget = featureMatrixMdFile
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(yamlTarget.asFile.absolutePath, mdTarget.asFile.absolutePath)
    })
}

tasks.named<Test>("jvmTest") {
    inputs.file(inventoryFile)
    inputs.file(featureMatrixYamlFile)
    inputs.file(featureMatrixMdFile)
    mustRunAfter(generateOperationInventory, generateFeatureMatrix)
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
