package com.sunnychung.lib.multiplatform.kotlite.gradle

import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.ApprovedModuleBundle
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.CompatibilityProfiles
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.ManifestHashes
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Shared disposable file-backed Maven repository and TestKit helpers. */
internal object KotlTestKitSupport {

    fun withTempWorkspace(prefix: String, block: (File) -> Unit) {
        val dir = Files.createTempDirectory(prefix).toFile()
        try {
            block(dir)
        } finally {
            runCatching { dir.deleteRecursively() }
        }
    }

    fun writeZipBytes(entries: List<Pair<String, ByteArray>>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((path, data) in entries) {
                val entry = ZipEntry(path).apply { time = 0L }
                zos.putNextEntry(entry)
                zos.write(data)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    /** Publishes a POM-only Maven module into [repoDir] (with optional `-sources.jar` and optional `-kotl.yaml`). */
    fun publishMavenModule(
        repoDir: File,
        group: String,
        artifact: String,
        version: String,
        dependencies: List<Triple<String, String, String>> = emptyList(),
        sourcesZipBytes: ByteArray? = null,
        binaryJarBytes: ByteArray = writeZipBytes(listOf("META-INF/MANIFEST.MF" to "Manifest-Version: 1.0\n".toByteArray())),
        kotlSidecarBytes: ByteArray? = null,
    ): File {
        val dir = File(repoDir, "${group.replace('.', '/')}/$artifact/$version").apply { mkdirs() }
        val depsXml = if (dependencies.isEmpty()) {
            ""
        } else {
            buildString {
                append("  <dependencies>\n")
                for ((dg, da, dv) in dependencies) {
                    append("    <dependency>\n")
                    append("      <groupId>").append(dg).append("</groupId>\n")
                    append("      <artifactId>").append(da).append("</artifactId>\n")
                    append("      <version>").append(dv).append("</version>\n")
                    append("      <scope>compile</scope>\n")
                    append("    </dependency>\n")
                }
                append("  </dependencies>\n")
            }
        }
        val pom = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            append("<project xmlns=\"http://maven.apache.org/POM/4.0.0\">\n")
            append("  <modelVersion>4.0.0</modelVersion>\n")
            append("  <groupId>").append(group).append("</groupId>\n")
            append("  <artifactId>").append(artifact).append("</artifactId>\n")
            append("  <version>").append(version).append("</version>\n")
            append(depsXml)
            append("</project>\n")
        }
        File(dir, "$artifact-$version.pom").writeText(pom, Charsets.UTF_8)
        File(dir, "$artifact-$version.jar").writeBytes(binaryJarBytes)
        if (sourcesZipBytes != null) {
            File(dir, "$artifact-$version-sources.jar").writeBytes(sourcesZipBytes)
        }
        if (kotlSidecarBytes != null) {
            File(dir, "$artifact-$version-kotl.yaml").writeBytes(kotlSidecarBytes)
        }
        return dir
    }

    fun writeKotlinFile(projectDir: File, relativePath: String, content: String): File {
        val f = File(projectDir, relativePath)
        f.parentFile.mkdirs()
        f.writeText(content, Charsets.UTF_8)
        return f
    }

    fun runner(projectDir: File, vararg args: String): GradleRunner =
        GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments(*args, "--stacktrace")

    fun runSuccess(projectDir: File, vararg args: String): BuildResult =
        runner(projectDir, *args).build()

    fun runFailure(projectDir: File, vararg args: String): BuildResult =
        runner(projectDir, *args).buildAndFail()

    fun repoUriLiteral(repoDir: File): String = repoDir.toURI().toString()
}

/**
 * End-to-end Gradle TestKit integration suite covering all 9 local repository fixtures from the
 * Phase 4 specification using disposable file-backed Maven repositories.
 */
class KotlGradlePluginFixturesTest {

    private fun setupConsumerProject(
        projectDir: File,
        repoDir: File,
        dependenciesBlock: String,
        extraKotlBlock: String = "",
        appKotlin: String,
    ) {
        File(projectDir, "settings.gradle.kts").writeText("rootProject.name = \"consumer\"\n", Charsets.UTF_8)
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins {
                id("com.isycat.kotl")
            }
            group = "com.test"
            version = "1.0.0"
            repositories {
                maven {
                    url = uri("${KotlTestKitSupport.repoUriLiteral(repoDir)}")
                }
            }
            dependencies {
                $dependenciesBlock
            }
            kotl {
                profile("sandbox-v1")
                $extraKotlBlock
            }
            """.trimIndent() + "\n",
            Charsets.UTF_8,
        )
        KotlTestKitSupport.writeKotlinFile(projectDir, "src/main/kotlin/app/App.kt", appKotlin)
    }

    @Test
    fun fixture1_plainKotlinWithoutMetadataPassesCachesAndRunsOffline() {
        KotlTestKitSupport.withTempWorkspace("kotl-fix1") { root ->
            val repo = File(root, "repo").apply { mkdirs() }
            val appDir = File(root, "app").apply { mkdirs() }

            KotlTestKitSupport.publishMavenModule(
                repoDir = repo,
                group = "com.example",
                artifact = "plain",
                version = "1.0.0",
                sourcesZipBytes = KotlTestKitSupport.writeZipBytes(
                    listOf("math/Ops.kt" to "package math\nfun add(a: Int, b: Int): Int = a + b\n".toByteArray())
                ),
            )
            setupConsumerProject(
                projectDir = appDir,
                repoDir = repo,
                dependenciesBlock = """kotlImplementation("com.example:plain:1.0.0")""",
                appKotlin = "package app\nimport math.add\nfun runApp(): Int = add(19, 23)\n",
            )

            val result = KotlTestKitSupport.runSuccess(appDir, "checkKotlSandboxV1")
            assertEquals(TaskOutcome.SUCCESS, result.task(":checkKotlSandboxV1")?.outcome)

            val bundleFile = File(appDir, "build/kotl/checks/sandbox-v1/approved-bundle.yaml")
            assertTrue(bundleFile.isFile, "Expected offline ApprovedModuleBundle to be emitted")
            val bundle = ApprovedModuleBundle.parse(bundleFile.readBytes())
            val interp = bundle.createInterpreter(CompatibilityProfiles.SANDBOX_V1, entryExpression = "runApp()")
            assertEquals(42, (interp.eval() as IntValue).value)
        }
    }

    @Test
    fun fixture2_pomOnlyClassifierAndTransitiveVersionConflictResolvesExactGradleSelectedVersion() {
        KotlTestKitSupport.withTempWorkspace("kotl-fix2") { root ->
            val repo = File(root, "repo").apply { mkdirs() }
            val appDir = File(root, "app").apply { mkdirs() }

            KotlTestKitSupport.publishMavenModule(
                repoDir = repo,
                group = "com.example",
                artifact = "core",
                version = "1.0.0",
                sourcesZipBytes = KotlTestKitSupport.writeZipBytes(
                    listOf("core/Ver.kt" to "package core\nfun versionCode(): Int = 100\n".toByteArray())
                ),
            )
            KotlTestKitSupport.publishMavenModule(
                repoDir = repo,
                group = "com.example",
                artifact = "core",
                version = "2.0.0",
                sourcesZipBytes = KotlTestKitSupport.writeZipBytes(
                    listOf("core/Ver.kt" to "package core\nfun versionCode(): Int = 200\n".toByteArray())
                ),
            )
            KotlTestKitSupport.publishMavenModule(
                repoDir = repo,
                group = "com.example",
                artifact = "mid",
                version = "1.0.0",
                dependencies = listOf(Triple("com.example", "core", "1.0.0")),
                sourcesZipBytes = KotlTestKitSupport.writeZipBytes(
                    listOf("mid/Mid.kt" to "package mid\nimport core.versionCode\nfun readVer(): Int = versionCode() + 1\n".toByteArray())
                ),
            )

            setupConsumerProject(
                projectDir = appDir,
                repoDir = repo,
                dependenciesBlock = """
                    kotlImplementation("com.example:mid:1.0.0")
                    kotlImplementation("com.example:core:2.0.0")
                """.trimIndent(),
                appKotlin = "package app\nimport mid.readVer\nfun answer(): Int = readVer()\n",
            )

            val result = KotlTestKitSupport.runSuccess(appDir, "checkKotlSandboxV1")
            assertEquals(TaskOutcome.SUCCESS, result.task(":checkKotlSandboxV1")?.outcome)

            val provenance = File(appDir, "build/kotl/checks/sandbox-v1/provenance-lock.yaml").readText()
            assertTrue(provenance.contains("com.example:core:2.0.0"), "Expected resolved version 2.0.0 in provenance:\n$provenance")
            assertFalse(provenance.contains("com.example:core:1.0.0"), "Conflict-loser 1.0.0 must not be selected")

            val bundle = ApprovedModuleBundle.parse(File(appDir, "build/kotl/checks/sandbox-v1/approved-bundle.yaml").readBytes())
            val out = bundle.createInterpreter(CompatibilityProfiles.SANDBOX_V1, entryExpression = "answer()").eval() as IntValue
            assertEquals(201, out.value)
        }
    }

    @Test
    fun fixture3_portableClampSucceedsSelectivelyWhileWholeLibraryPromiseFails() {
        KotlTestKitSupport.withTempWorkspace("kotl-fix3") { root ->
            val repo = File(root, "repo").apply { mkdirs() }
            val appDir = File(root, "app").apply { mkdirs() }
            val libDir = File(root, "lib").apply { mkdirs() }
            val geometrySrc =
                "package geometry\n\nfun clamp(x: Int): Int = if (x < 0) 0 else x\n\nfun save(x: Int, file: java.io.File) {\n    file.writeText(x.toString())\n}\n"

            KotlTestKitSupport.publishMavenModule(
                repoDir = repo,
                group = "com.example",
                artifact = "geometry",
                version = "1.2.0",
                sourcesZipBytes = KotlTestKitSupport.writeZipBytes(
                    listOf("geometry/Example.kt" to geometrySrc.toByteArray())
                ),
            )
            setupConsumerProject(
                projectDir = appDir,
                repoDir = repo,
                dependenciesBlock = """kotlImplementation("com.example:geometry:1.2.0")""",
                appKotlin = "package app\nimport geometry.clamp\nfun runClamp(): Int = clamp(-9) + clamp(5)\n",
            )

            // Selective consumer import of `clamp` succeeds!
            val consumerRes = KotlTestKitSupport.runSuccess(appDir, "checkKotlSandboxV1")
            assertEquals(TaskOutcome.SUCCESS, consumerRes.task(":checkKotlSandboxV1")?.outcome)
            val bundle = ApprovedModuleBundle.parse(File(appDir, "build/kotl/checks/sandbox-v1/approved-bundle.yaml").readBytes())
            assertEquals(5, (bundle.createInterpreter(CompatibilityProfiles.SANDBOX_V1, "runClamp()").eval() as IntValue).value)

            // Whole-library interpreter promise MUST fail!
            File(libDir, "settings.gradle.kts").writeText("rootProject.name = \"geometry\"\n", Charsets.UTF_8)
            File(libDir, "build.gradle.kts").writeText(
                """
                plugins {
                    id("com.isycat.kotl")
                }
                group = "com.example"
                version = "1.2.0"
                kotl {
                    compatibility {
                        interpreter("sandbox-v1")
                    }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            KotlTestKitSupport.writeKotlinFile(libDir, "src/main/kotlin/geometry/Example.kt", geometrySrc)

            val libFail = KotlTestKitSupport.runFailure(libDir, "verifyKotlCompatibility")
            assertTrue(libFail.output.contains("Kotl publication compatibility verification failed"))

            // Narrow selected-api promise covering ONLY `clamp` succeeds and produces validated metadata!
            File(libDir, "build.gradle.kts").writeText(
                """
                plugins {
                    id("com.isycat.kotl")
                }
                group = "com.example"
                version = "1.2.0"
                kotl {
                    compatibility {
                        selectedApi("sandbox-v1", listOf("com.example:geometry:1.2.0#geometry.clamp(kotlin.Int)"))
                    }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            val libSelectedOk = KotlTestKitSupport.runSuccess(libDir, "generateKotlMetadata")
            assertEquals(TaskOutcome.SUCCESS, libSelectedOk.task(":generateKotlMetadata")?.outcome)
            assertTrue(File(libDir, "build/kotl/metadata/geometry-1.2.0-kotl.yaml").isFile)
        }
    }

    @Test
    fun fixture4_competingOverloadAndJvmInitializerFailWithoutFalseSuccess() {
        KotlTestKitSupport.withTempWorkspace("kotl-fix4") { root ->
            val repo = File(root, "repo").apply { mkdirs() }

            // 4a: competing overload
            KotlTestKitSupport.publishMavenModule(
                repoDir = repo,
                group = "com.example",
                artifact = "overloaded",
                version = "1.0.0",
                sourcesZipBytes = KotlTestKitSupport.writeZipBytes(
                    listOf(
                        "geometry/Clamp.kt" to """
                            package geometry
                            fun clamp(x: Int): Int = if (x < 0) 0 else x
                            fun clamp(x: java.io.File): Int = 0
                        """.trimIndent().toByteArray()
                    )
                ),
            )
            val app1 = File(root, "app1").apply { mkdirs() }
            setupConsumerProject(
                projectDir = app1,
                repoDir = repo,
                dependenciesBlock = """kotlImplementation("com.example:overloaded:1.0.0")""",
                appKotlin = "package app\nimport geometry.clamp\nfun v(): Int = clamp(1)\n",
            )
            val fail1 = KotlTestKitSupport.runFailure(app1, "checkKotlSandboxV1")
            assertTrue(fail1.output.contains("Kotl compatibility check failed"))

            // 4b: relevant top-level JVM initializer
            KotlTestKitSupport.publishMavenModule(
                repoDir = repo,
                group = "com.example",
                artifact = "withinit",
                version = "1.0.0",
                sourcesZipBytes = KotlTestKitSupport.writeZipBytes(
                    listOf(
                        "geometry/Clamp.kt" to """
                            package geometry
                            val log = java.io.File("x")
                            fun clamp(x: Int): Int = if (x < 0) 0 else x
                        """.trimIndent().toByteArray()
                    )
                ),
            )
            val app2 = File(root, "app2").apply { mkdirs() }
            setupConsumerProject(
                projectDir = app2,
                repoDir = repo,
                dependenciesBlock = """kotlImplementation("com.example:withinit:1.0.0")""",
                appKotlin = "package app\nimport geometry.clamp\nfun v(): Int = clamp(1)\n",
            )
            val fail2 = KotlTestKitSupport.runFailure(app2, "checkKotlSandboxV1")
            assertTrue(fail2.output.contains("Kotl compatibility check failed"))
        }
    }

    @Test
    fun fixture5_kmpCommonMissingActualFailsNamingUnresolvedDeclaration() {
        KotlTestKitSupport.withTempWorkspace("kotl-fix5") { root ->
            val repo = File(root, "repo").apply { mkdirs() }
            val appDir = File(root, "app").apply { mkdirs() }

            KotlTestKitSupport.publishMavenModule(
                repoDir = repo,
                group = "com.example",
                artifact = "kmplib",
                version = "1.0.0",
                sourcesZipBytes = KotlTestKitSupport.writeZipBytes(
                    listOf(
                        "commonMain/kotlin/kmp/Api.kt" to "package kmp\nexpect fun platformName(): String\n".toByteArray(),
                        "jvmMain/kotlin/kmp/JvmApi.kt" to "package kmp\nactual fun platformName(): String = \"jvm\"\n".toByteArray(),
                    )
                ),
            )
            setupConsumerProject(
                projectDir = appDir,
                repoDir = repo,
                dependenciesBlock = """kotlImplementation("com.example:kmplib:1.0.0")""",
                appKotlin = "package app\nimport kmp.platformName\nfun name(): String = platformName()\n",
            )

            val fail = KotlTestKitSupport.runFailure(appDir, "checkKotlSandboxV1")
            assertTrue(fail.output.contains("UNRESOLVED_EXPECT"), "Expected UNRESOLVED_EXPECT in output:\n${fail.output}")
            assertTrue(fail.output.contains("platformName"), "Expected unresolved declaration name in output:\n${fail.output}")
        }
    }

    @Test
    fun fixture6_jarOnlyAndTrustedDigestMismatchFailWithoutSilentFallback() {
        KotlTestKitSupport.withTempWorkspace("kotl-fix6") { root ->
            val repo = File(root, "repo").apply { mkdirs() }

            // 6a: JAR-only (no -sources.jar published)
            KotlTestKitSupport.publishMavenModule(
                repoDir = repo,
                group = "com.example",
                artifact = "jaronly",
                version = "1.0.0",
                sourcesZipBytes = null,
            )
            val app1 = File(root, "app1").apply { mkdirs() }
            setupConsumerProject(
                projectDir = app1,
                repoDir = repo,
                dependenciesBlock = """kotlImplementation("com.example:jaronly:1.0.0")""",
                appKotlin = "package app\nfun ok(): Int = 1\n",
            )
            val failJar = KotlTestKitSupport.runFailure(app1, "checkKotlSandboxV1")
            assertTrue(failJar.output.contains("MISSING_SOURCE"), "Expected MISSING_SOURCE:\n${failJar.output}")

            // 6b: Trusted digest mismatch
            val validZip = KotlTestKitSupport.writeZipBytes(
                listOf("m/Ok.kt" to "package m\nfun ok(): Int = 1\n".toByteArray())
            )
            KotlTestKitSupport.publishMavenModule(
                repoDir = repo,
                group = "com.example",
                artifact = "pinned",
                version = "1.0.0",
                sourcesZipBytes = validZip,
            )
            val app2 = File(root, "app2").apply { mkdirs() }
            setupConsumerProject(
                projectDir = app2,
                repoDir = repo,
                dependenciesBlock = """kotlImplementation("com.example:pinned:1.0.0")""",
                extraKotlBlock = """
                    sourceVerification {
                        trustDigest("com.example:pinned:1.0.0", "${"f".repeat(64)}")
                    }
                """.trimIndent(),
                appKotlin = "package app\nimport m.ok\nfun runApp(): Int = ok()\n",
            )
            val failDigest = KotlTestKitSupport.runFailure(app2, "checkKotlSandboxV1")
            assertTrue(failDigest.output.contains("Trusted archive SHA-256 mismatch"), failDigest.output)
        }
    }

    @Test
    fun fixture7_forgedOrMalformedManifestHintReanalyzesOrRejectsUnderIntegrityPolicy() {
        KotlTestKitSupport.withTempWorkspace("kotl-fix7") { root ->
            val repo = File(root, "repo").apply { mkdirs() }
            val code = "package m\nfun ok(): Int = 7\n"
            val zip = KotlTestKitSupport.writeZipBytes(listOf("m/Ok.kt" to code.toByteArray()))

            // 7a: Forged digest in -kotl.yaml sidecar -> rejected under strict integrity policy
            val forgedYaml = """
                ---
                format: 1
                registry: "core-1"
                producer:
                  compiler: "forged"
                  language: "kotl-1"
                component:
                  coordinates: "com.example:forged:1.0.0"
                  variant: "jvm-sources"
                  sourceSets:
                    - "main"
                  archiveSha256: "${"0".repeat(64)}"
                status: "checked"
                requirements:
                  features: []
                  apiIds: []
                  capabilities: []
                  unknown: []
                dependencies: []
                files:
                  - path: "m/Ok.kt"
                    sha256: "${ManifestHashes.sha256Hex(code)}"
                    status: "checked"
                    requirements:
                      features: []
                      apiIds: []
                      capabilities: []
                      unknown: []
                    declarations: []
                checks: []
                ...
            """.trimIndent() + "\n"
            KotlTestKitSupport.publishMavenModule(
                repoDir = repo,
                group = "com.example",
                artifact = "forged",
                version = "1.0.0",
                sourcesZipBytes = zip,
                kotlSidecarBytes = forgedYaml.toByteArray(Charsets.UTF_8),
            )
            val appStrict = File(root, "app-strict").apply { mkdirs() }
            setupConsumerProject(
                projectDir = appStrict,
                repoDir = repo,
                dependenciesBlock = """kotlImplementation("com.example:forged:1.0.0")""",
                appKotlin = "package app\nimport m.ok\nfun runApp(): Int = ok()\n",
            )
            val failStrict = KotlTestKitSupport.runFailure(appStrict, "checkKotlSandboxV1")
            assertTrue(failStrict.output.contains("MANIFEST_INTEGRITY_FAILURE"), failStrict.output)

            // 7b: Malformed optional YAML sidecar (missing terminator) -> ignored safely & source reanalyzed
            KotlTestKitSupport.publishMavenModule(
                repoDir = repo,
                group = "com.example",
                artifact = "malformedhint",
                version = "1.0.0",
                sourcesZipBytes = zip,
                kotlSidecarBytes = "---\nformat: 1\n".toByteArray(Charsets.UTF_8),
            )
            val appFallback = File(root, "app-fallback").apply { mkdirs() }
            setupConsumerProject(
                projectDir = appFallback,
                repoDir = repo,
                dependenciesBlock = """kotlImplementation("com.example:malformedhint:1.0.0")""",
                appKotlin = "package app\nimport m.ok\nfun runApp(): Int = ok()\n",
            )
            val okFallback = KotlTestKitSupport.runSuccess(appFallback, "checkKotlSandboxV1")
            assertEquals(TaskOutcome.SUCCESS, okFallback.task(":checkKotlSandboxV1")?.outcome)
            val report = File(appFallback, "build/kotl/checks/sandbox-v1/report.yaml").readText()
            assertTrue(report.contains("MANIFEST_HINT_IGNORED"), report)
        }
    }

    @Test
    fun fixture8_malformedArchivePathAndExpansionBombFailBoundedBeforeUse() {
        KotlTestKitSupport.withTempWorkspace("kotl-fix8") { root ->
            val repo = File(root, "repo").apply { mkdirs() }

            // 8a: Path traversal entry
            KotlTestKitSupport.publishMavenModule(
                repoDir = repo,
                group = "com.example",
                artifact = "traversal",
                version = "1.0.0",
                sourcesZipBytes = KotlTestKitSupport.writeZipBytes(
                    listOf("../escape.kt" to "fun evil() = 1\n".toByteArray())
                ),
            )
            val app1 = File(root, "app1").apply { mkdirs() }
            setupConsumerProject(
                projectDir = app1,
                repoDir = repo,
                dependenciesBlock = """kotlImplementation("com.example:traversal:1.0.0")""",
                appKotlin = "package app\nfun ok(): Int = 1\n",
            )
            val failTraversal = KotlTestKitSupport.runFailure(app1, "checkKotlSandboxV1")
            assertTrue(failTraversal.output.contains("Unsafe path traversal"), failTraversal.output)

            // 8b: Expansion ratio bomb
            val bombBytes = KotlTestKitSupport.writeZipBytes(
                listOf("Bomb.kt" to ByteArray(512 * 1024) { ' '.code.toByte() })
            )
            KotlTestKitSupport.publishMavenModule(
                repoDir = repo,
                group = "com.example",
                artifact = "bomb",
                version = "1.0.0",
                sourcesZipBytes = bombBytes,
            )
            val app2 = File(root, "app2").apply { mkdirs() }
            setupConsumerProject(
                projectDir = app2,
                repoDir = repo,
                dependenciesBlock = """kotlImplementation("com.example:bomb:1.0.0")""",
                extraKotlBlock = """
                    sourceVerification {
                        maxExpansionRatio.set(50.0)
                    }
                """.trimIndent(),
                appKotlin = "package app\nfun ok(): Int = 1\n",
            )
            val failBomb = KotlTestKitSupport.runFailure(app2, "checkKotlSandboxV1")
            assertTrue(failBomb.output.contains("expansion ratio"), failBomb.output)
        }
    }

    @Test
    fun fixture9_defaultParameterExpressionFailureBlocksPublicationBeforeUpload() {
        KotlTestKitSupport.withTempWorkspace("kotl-fix9") { root ->
            val publishRepo = File(root, "published-repo").apply { mkdirs() }
            val libDir = File(root, "badlib").apply { mkdirs() }

            File(libDir, "settings.gradle.kts").writeText("rootProject.name = \"badlib\"\n", Charsets.UTF_8)
            File(libDir, "build.gradle.kts").writeText(
                """
                plugins {
                    id("com.isycat.kotl")
                    `maven-publish`
                }
                group = "com.example"
                version = "1.0.0"
                kotl {
                    compatibility {
                        interpreter("sandbox-v1")
                    }
                }
                publishing {
                    publications {
                        create<MavenPublication>("maven") {
                            artifact(tasks.named("kotlSourcesJar"))
                        }
                    }
                    repositories {
                        maven {
                            name = "localTest"
                            url = uri("${KotlTestKitSupport.repoUriLiteral(publishRepo)}")
                        }
                    }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            KotlTestKitSupport.writeKotlinFile(
                libDir,
                "src/main/kotlin/demo/Api.kt",
                "package demo\nfun f(x: Int = java.io.File(\"a\").hashCode()): Int = x\n",
            )

            val fail = KotlTestKitSupport.runFailure(libDir, "publishMavenPublicationToLocalTestRepository")
            assertTrue(fail.output.contains("Kotl publication compatibility verification failed"), fail.output)

            // CRITICAL: ZERO artifacts may be uploaded to the repository!
            val uploadedFiles = publishRepo.walkTopDown().filter { it.isFile }.toList()
            assertTrue(uploadedFiles.isEmpty(), "No artifacts may be uploaded on broken promise, found: $uploadedFiles")
        }
    }
}
