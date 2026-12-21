package com.sunnychung.lib.multiplatform.kotlite.gradle

import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.ApprovedModuleBundle
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.CheckMethod
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.CheckResultStatus
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.CheckScope
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.CompatibilityProfiles
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.ExpectedComponentBinding
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.IndexMetrics
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.ManifestHashes
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.ManifestValidator
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Phase 4C & 4D integration tests: publication workflow, configuration-cache reuse, UP-TO-DATE /
 * zero archive opens on rerun, single-body edit invalidation, offline mode, Gradle dependency
 * locking, reproducible byte-identical metadata, and concurrent included-build isolation.
 */
class KotlGradlePluginCachingAndPublishingTest {

    @Test
    fun publishesVerifiedKotlSidecarAlongsideSourcesAndProducesByteIdenticalReproducibleMetadata() {
        KotlTestKitSupport.withTempWorkspace("kotl-pub-repro") { root ->
            val publishRepo1 = File(root, "repo1").apply { mkdirs() }
            val publishRepo2 = File(root, "repo2").apply { mkdirs() }

            fun createLib(dir: File, targetRepo: File) {
                dir.mkdirs()
                File(dir, "settings.gradle.kts").writeText("rootProject.name = \"cleanmath\"\n", Charsets.UTF_8)
                File(dir, "build.gradle.kts").writeText(
                    """
                    plugins {
                        `java-library`
                        `maven-publish`
                        id("com.isycat.kotl")
                    }
                    group = "com.example"
                    version = "1.2.3"
                    java {
                        withSourcesJar()
                    }
                    tasks.named<org.gradle.jvm.tasks.Jar>("sourcesJar") {
                        from("src/main/kotlin")
                    }
                    kotl {
                        compatibility {
                            interpreter("sandbox-v1") {
                                testSnippet("cleanmath.doubleIt(21)")
                            }
                        }
                    }
                    publishing {
                        publications {
                            create<MavenPublication>("maven") {
                                from(components["java"])
                            }
                        }
                        repositories {
                            maven {
                                name = "localTest"
                                url = uri("${KotlTestKitSupport.repoUriLiteral(targetRepo)}")
                            }
                        }
                    }
                    """.trimIndent() + "\n",
                    Charsets.UTF_8,
                )
                KotlTestKitSupport.writeKotlinFile(
                    dir,
                    "src/main/kotlin/cleanmath/Math.kt",
                    "package cleanmath\n\nfun doubleIt(x: Int): Int = x * 2\n",
                )
            }

            val lib1 = File(root, "lib1")
            val lib2 = File(root, "lib2")
            createLib(lib1, publishRepo1)
            createLib(lib2, publishRepo2)

            val res1 = KotlTestKitSupport.runSuccess(lib1, "publishMavenPublicationToLocalTestRepository", "--configuration-cache")
            assertEquals(TaskOutcome.SUCCESS, res1.task(":verifyKotlCompatibility")?.outcome)
            assertEquals(TaskOutcome.SUCCESS, res1.task(":generateKotlMetadata")?.outcome)

            val res2 = KotlTestKitSupport.runSuccess(lib2, "publishMavenPublicationToLocalTestRepository", "--configuration-cache")
            assertEquals(TaskOutcome.SUCCESS, res2.task(":verifyKotlCompatibility")?.outcome)

            val pubDir1 = File(publishRepo1, "com/example/cleanmath/1.2.3")
            val pubDir2 = File(publishRepo2, "com/example/cleanmath/1.2.3")
            val jar1 = File(pubDir1, "cleanmath-1.2.3.jar")
            val sources1 = File(pubDir1, "cleanmath-1.2.3-sources.jar")
            val meta1 = File(pubDir1, "cleanmath-1.2.3-kotl.yaml")
            val meta2 = File(pubDir2, "cleanmath-1.2.3-kotl.yaml")
            val gmm1 = File(pubDir1, "cleanmath-1.2.3.module")

            // Ordinary binary publication artifacts are preserved alongside the Kotl sidecar!
            assertTrue(jar1.isFile, "Expected ordinary binary JAR to be published")
            assertTrue(sources1.isFile, "Expected sources JAR to be published")
            assertTrue(meta1.isFile, "Expected kotl.yaml sidecar to be published")
            assertTrue(meta2.isFile, "Expected second build kotl.yaml sidecar to be published")
            assertTrue(gmm1.isFile, "PUB-4: expected Gradle Module Metadata (.module) to be published")
            assertTrue("kotlMetadataElements" in gmm1.readText(Charsets.UTF_8), "PUB-4: .module must expose optional kotlMetadataElements variant")

            // Byte-for-byte reproducible metadata ending in 2e 2e 2e 0a!
            val bytes1 = meta1.readBytes()
            val bytes2 = meta2.readBytes()
            assertContentEquals(bytes1, bytes2, "Metadata from independent clean builds must be byte-identical")
            assertContentEquals(
                byteArrayOf(0x2E, 0x2E, 0x2E, 0x0A),
                bytes1.copyOfRange(bytes1.size - 4, bytes1.size),
            )

            // Validate published sidecar against bundled schema AND exact published sources JAR SHA-256!
            val parsed = ManifestValidator.parseAndValidate(
                bytes = bytes1,
                expectedBinding = ExpectedComponentBinding(
                    coordinates = "com.example:cleanmath:1.2.3",
                    variant = "jvm-sources",
                    archiveSha256 = ManifestHashes.sha256Hex(sources1.readBytes()),
                ),
            )
            assertEquals(1, parsed.checks.size)
            val check = parsed.checks.single()
            assertEquals("sandbox-v1", check.profile)
            assertEquals(CheckScope.PUBLIC_API, check.scope)
            assertEquals(CheckMethod.STATIC_AND_EXECUTED, check.method)
            assertEquals(CheckResultStatus.PASSED, check.result)
        }
    }

    @Test
    fun configurationCacheReuseUpToDateSingleEditInvalidationOfflineAndDependencyLocking() {
        KotlTestKitSupport.withTempWorkspace("kotl-phase4d") { root ->
            val repo = File(root, "repo").apply { mkdirs() }
            val appDir = File(root, "app").apply { mkdirs() }

            KotlTestKitSupport.publishMavenModule(
                repoDir = repo,
                group = "com.example",
                artifact = "util",
                version = "1.0.0",
                sourcesZipBytes = KotlTestKitSupport.writeZipBytes(
                    listOf("util/Calc.kt" to "package util\nfun inc(x: Int): Int = x + 1\n".toByteArray())
                ),
            )

            File(appDir, "settings.gradle.kts").writeText("rootProject.name = \"cached-app\"\n", Charsets.UTF_8)
            File(appDir, "build.gradle.kts").writeText(
                """
                plugins {
                    id("com.isycat.kotl")
                }
                group = "com.test"
                version = "1.0.0"
                dependencyLocking {
                    lockAllConfigurations()
                }
                repositories {
                    maven {
                        url = uri("${KotlTestKitSupport.repoUriLiteral(repo)}")
                    }
                }
                dependencies {
                    kotlImplementation("com.example:util:1.0.0")
                }
                kotl {
                    profile("sandbox-v1")
                    sourceVerification {
                        requireLockOrDigests.set(true)
                    }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            val file1 = KotlTestKitSupport.writeKotlinFile(
                appDir,
                "src/main/kotlin/app/One.kt",
                "package app\nimport util.inc\nfun one(): Int = inc(10)\n",
            )
            val file2 = KotlTestKitSupport.writeKotlinFile(
                appDir,
                "src/main/kotlin/app/Two.kt",
                "package app\nfun two(): Int = 2\n",
            )

            // Without lockfile and without trustedArchiveDigests, requireLockOrDigests must fail
            val noLockFail = KotlTestKitSupport.runFailure(appDir, "checkKotlSandboxV1")
            assertTrue(noLockFail.output.contains("gradle.lockfile"), noLockFail.output)

            // An empty gradle.lockfile MUST ALSO fail (must actually lock com.example:util:1.0.0!)
            File(appDir, "gradle.lockfile").writeText("# empty lockfile\nempty=kotlResolvable\n", Charsets.UTF_8)
            val emptyLockFail = KotlTestKitSupport.runFailure(appDir, "checkKotlSandboxV1")
            assertTrue(
                emptyLockFail.output.contains("gradle.lockfile") || emptyLockFail.output.contains("com.example:util:1.0.0"),
                emptyLockFail.output,
            )
            File(appDir, "gradle.lockfile").delete()

            // Write Gradle lockfile, then run with --configuration-cache
            KotlTestKitSupport.runSuccess(appDir, "dependencies", "--write-locks")
            assertTrue(File(appDir, "gradle.lockfile").isFile, "Expected gradle.lockfile to be written")

            val run1 = KotlTestKitSupport.runSuccess(appDir, "checkKotlSandboxV1", "--configuration-cache")
            assertEquals(TaskOutcome.SUCCESS, run1.task(":indexKotlSources")?.outcome)
            assertEquals(TaskOutcome.SUCCESS, run1.task(":checkKotlSandboxV1")?.outcome)
            val m1 = IndexMetrics.parse(File(appDir, "build/kotl/index/metrics.yaml").readBytes())
            assertEquals(1, m1.archivesOpened)
            assertTrue(m1.bytesRead > 0)

            // Run 2 (no changes): Configuration cache reused + tasks UP-TO-DATE!
            val run2 = KotlTestKitSupport.runSuccess(appDir, "checkKotlSandboxV1", "--configuration-cache")
            assertTrue(run2.output.contains("Reusing configuration cache"), "Expected CC reuse:\n${run2.output}")
            assertEquals(TaskOutcome.UP_TO_DATE, run2.task(":indexKotlSources")?.outcome)
            assertEquals(TaskOutcome.UP_TO_DATE, run2.task(":checkKotlSandboxV1")?.outcome)

            // Run 3 (--offline --rerun-tasks): LocalIndexCache avoids re-opening unchanged archive (`archivesOpened == 0`)!
            val run3 = KotlTestKitSupport.runSuccess(appDir, "checkKotlSandboxV1", "--offline", "--rerun-tasks")
            assertEquals(TaskOutcome.SUCCESS, run3.task(":checkKotlSandboxV1")?.outcome)
            val m3 = IndexMetrics.parse(File(appDir, "build/kotl/index/metrics.yaml").readBytes())
            assertEquals(0, m3.archivesOpened, "Unchanged archive must not be reopened on rerun")

            // Run 4: Single-body edit in Two.kt -> only Two.kt re-scanned, unchanged archive stays closed, updated bundle executes!
            file2.writeText("package app\nfun two(): Int = 99\n", Charsets.UTF_8)
            val run4 = KotlTestKitSupport.runSuccess(appDir, "checkKotlSandboxV1", "--offline", "--configuration-cache")
            assertEquals(TaskOutcome.SUCCESS, run4.task(":checkKotlSandboxV1")?.outcome)
            val m4 = IndexMetrics.parse(File(appDir, "build/kotl/index/metrics.yaml").readBytes())
            assertEquals(0, m4.archivesOpened, "Dependency archive must not reopen on local file edit")
            assertEquals(1, m4.filesScanned, "Only the single modified local file should be re-scanned")

            val bundle = ApprovedModuleBundle.parse(File(appDir, "build/kotl/checks/sandbox-v1/approved-bundle.yaml").readBytes())
            assertEquals(99, (bundle.createInterpreter(CompatibilityProfiles.SANDBOX_V1, "two()").eval() as IntValue).value)
            assertTrue(file1.isFile)
        }
    }

    @Test
    fun concurrentIncludedBuildsIsolateOutputsUnderLayoutBuildDirectory() {
        KotlTestKitSupport.withTempWorkspace("kotl-concurrent-inc") { root ->
            val sharedLib = File(root, "shared-lib").apply { mkdirs() }
            File(sharedLib, "settings.gradle.kts").writeText(
                """
                rootProject.name = "shared-lib"
                generateSequence(gradle) { it.parent }.last().takeIf { it !== gradle }?.startParameter?.let { start ->
                    val rootDir = (start.projectDir ?: start.currentDir).canonicalFile
                    val folder = "build/included-by/${"$"}{rootDir.name}-${"$"}{"%08x".format(rootDir.path.hashCode())}"
                    gradle.beforeProject { layout.buildDirectory.set(layout.projectDirectory.dir(folder)) }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            val pluginCpFiles = GradleRunner.create().withPluginClasspath().pluginClasspath
                .joinToString(", ") { "\"${it.absolutePath.replace("\\", "/")}\"" }
            File(sharedLib, "build.gradle.kts").writeText(
                """
                buildscript {
                    dependencies {
                        classpath(files($pluginCpFiles))
                    }
                }
                apply(plugin = "com.isycat.kotl")
                group = "com.shared"
                version = "1.0.0"
                extensions.configure(com.sunnychung.lib.multiplatform.kotlite.gradle.KotlExtension::class.java) {
                    compatibility {
                        interpreter("sandbox-v1")
                    }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            KotlTestKitSupport.writeKotlinFile(
                sharedLib,
                "src/main/kotlin/shared/Helper.kt",
                "package shared\nfun triple(x: Int): Int = x * 3\n",
            )

            fun createParent(name: String, multiplier: Int): File {
                val dir = File(root, name).apply { mkdirs() }
                val sharedPath = sharedLib.absolutePath.replace("\\", "/")
                File(dir, "settings.gradle.kts").writeText(
                    """
                    rootProject.name = "$name"
                    includeBuild("$sharedPath")
                    """.trimIndent() + "\n",
                    Charsets.UTF_8,
                )
                File(dir, "build.gradle.kts").writeText(
                    """
                    plugins {
                        id("com.isycat.kotl")
                    }
                    group = "com.parent"
                    version = "1.0.0"
                    tasks.register("verifyIncluded") {
                        dependsOn(gradle.includedBuild("shared-lib").task(":generateKotlMetadata"))
                    }
                    """.trimIndent() + "\n",
                    Charsets.UTF_8,
                )
                KotlTestKitSupport.writeKotlinFile(
                    dir,
                    "src/main/kotlin/parent/Main.kt",
                    "package parent\nfun run$multiplier(): Int = $multiplier\n",
                )
                return dir
            }

            val parentA = createParent("parent-a", 1)
            val parentB = createParent("parent-b", 2)

            val pool = Executors.newFixedThreadPool(2)
            try {
                val fA = pool.submit(Callable { KotlTestKitSupport.runSuccess(parentA, "verifyIncluded") })
                val fB = pool.submit(Callable { KotlTestKitSupport.runSuccess(parentB, "verifyIncluded") })
                assertEquals(TaskOutcome.SUCCESS, fA.get().task(":verifyIncluded")?.outcome)
                assertEquals(TaskOutcome.SUCCESS, fB.get().task(":verifyIncluded")?.outcome)
            } finally {
                pool.shutdownNow()
            }

            // Confirm BOTH isolated build/included-by/<parent>-<hash> directories received their own metadata!
            val includedByDir = File(sharedLib, "build/included-by")
            val isolatedDirs = includedByDir.listFiles()?.filter { it.isDirectory }.orEmpty()
            assertEquals(2, isolatedDirs.size, "Expected 2 isolated included-build output folders in $includedByDir")
            for (d in isolatedDirs) {
                val meta = File(d, "kotl/metadata/shared-lib-1.0.0-kotl.yaml")
                assertTrue(meta.isFile, "Expected isolated metadata file at $meta")
                ManifestValidator.parseAndValidate(meta.readBytes())
            }
        }
    }

    @Test
    fun supportsGeneratedKotlinSourceTaskWithBuiltByOnCleanBuildAndConfigurationCache() {
        KotlTestKitSupport.withTempWorkspace("kotl-gen-src") { root ->
            val appDir = File(root, "app").apply { mkdirs() }
            File(appDir, "settings.gradle.kts").writeText("rootProject.name = \"gen-app\"\n", Charsets.UTF_8)
            File(appDir, "build.gradle.kts").writeText(
                """
                plugins {
                    id("com.isycat.kotl")
                }
                group = "com.test"
                version = "1.0.0"

                abstract class GenerateKotlSourcesTask : DefaultTask() {
                    @get:OutputDirectory
                    abstract val outDir: DirectoryProperty

                    @TaskAction
                    fun generate() {
                        val file = outDir.file("gen/Generated.kt").get().asFile
                        file.parentFile.mkdirs()
                        file.writeText("package gen\nfun generatedValue(): Int = 88\n", Charsets.UTF_8)
                    }
                }

                val genTask = tasks.register<GenerateKotlSourcesTask>("generateSources") {
                    outDir.set(layout.buildDirectory.dir("generated/kotl"))
                }

                kotl {
                    sourceDirectories.from(layout.projectDirectory.dir("src/main/kotlin"), genTask)
                    profile("sandbox-v1")
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            KotlTestKitSupport.writeKotlinFile(
                appDir,
                "src/main/kotlin/app/Main.kt",
                "package app\nimport gen.generatedValue\nfun answer(): Int = generatedValue() + 2\n",
            )

            // Clean build: generateSources MUST run automatically via builtBy before indexKotlSources & checkKotlSandboxV1!
            val run1 = KotlTestKitSupport.runSuccess(appDir, "checkKotlSandboxV1", "--configuration-cache")
            assertEquals(TaskOutcome.SUCCESS, run1.task(":generateSources")?.outcome)
            assertEquals(TaskOutcome.SUCCESS, run1.task(":checkKotlSandboxV1")?.outcome)

            val bundle = ApprovedModuleBundle.parse(
                File(appDir, "build/kotl/checks/sandbox-v1/approved-bundle.yaml").readBytes()
            )
            assertEquals(90, (bundle.createInterpreter(CompatibilityProfiles.SANDBOX_V1, "answer()").eval() as IntValue).value)

            // Second run reuses configuration cache and stays UP-TO-DATE!
            val run2 = KotlTestKitSupport.runSuccess(appDir, "checkKotlSandboxV1", "--configuration-cache")
            assertTrue(run2.output.contains("Reusing configuration cache"), run2.output)
            assertEquals(TaskOutcome.UP_TO_DATE, run2.task(":checkKotlSandboxV1")?.outcome)
        }
    }

    @Test
    fun multiPublicationProjectAttachesSidecarOnlyToConfiguredPublicationNames() {
        KotlTestKitSupport.withTempWorkspace("kotl-multipub") { root ->
            val publishRepo = File(root, "repo").apply { mkdirs() }
            val libDir = File(root, "lib").apply { mkdirs() }

            File(libDir, "settings.gradle.kts").writeText("rootProject.name = \"multi\"\n", Charsets.UTF_8)
            File(libDir, "build.gradle.kts").writeText(
                """
                plugins {
                    `maven-publish`
                    id("com.isycat.kotl")
                }
                group = "com.example"
                version = "1.0.0"
                kotl {
                    compatibility {
                        interpreter("sandbox-v1")
                        publicationNames.set(setOf("jvmPub"))
                    }
                }
                publishing {
                    publications {
                        create<MavenPublication>("jvmPub") {
                            artifactId = "multi-jvm"
                            artifact(tasks.named("kotlSourcesJar"))
                        }
                        create<MavenPublication>("otherPub") {
                            artifactId = "multi-other"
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
                "src/main/kotlin/multi/Api.kt",
                "package multi\nfun ping(): Int = 1\n",
            )

            val res = KotlTestKitSupport.runSuccess(libDir, "publishAllPublicationsToLocalTestRepository", "--configuration-cache")
            assertEquals(TaskOutcome.SUCCESS, res.task(":verifyKotlCompatibility")?.outcome)

            val jvmSidecar = File(publishRepo, "com/example/multi-jvm/1.0.0/multi-jvm-1.0.0-kotl.yaml")
            val otherSidecar = File(publishRepo, "com/example/multi-other/1.0.0/multi-other-1.0.0-kotl.yaml")
            assertTrue(jvmSidecar.isFile, "Expected kotl.yaml attached to selected publication 'jvmPub'")
            assertTrue(!otherSidecar.exists(), "kotl.yaml must NOT pollute unselected publication 'otherPub'")
            val jvmSidecarText = jvmSidecar.readText(Charsets.UTF_8)
            assertTrue("coordinates: \"com.example:multi-jvm:1.0.0\"" in jvmSidecarText, "PUB-3: multi-pub sidecar must carry exact publication coordinates:\n$jvmSidecarText")

            // SEC-1: Publishing ONLY the unselected publication 'otherPub' must NOT trigger verifyKotlCompatibility!
            val otherOnly = KotlTestKitSupport.runSuccess(libDir, "publishOtherPubPublicationToLocalTestRepository", "--configuration-cache")
            assertTrue(
                otherOnly.task(":verifyKotlCompatibility") == null,
                "SEC-1: unselected publication 'otherPub' must not be gated by verifyKotlCompatibility",
            )

            // DSL: printKotlPolicy must emit strict LF-only YAML 1.2 terminated with 2e 2e 2e 0a
            val policyRes = KotlTestKitSupport.runSuccess(libDir, "printKotlPolicy", "--configuration-cache")
            assertEquals(TaskOutcome.SUCCESS, policyRes.task(":printKotlPolicy")?.outcome)
            val policyFile = File(libDir, "build/kotl/resolved-policy.yaml")
            assertTrue(policyFile.isFile, "Expected build/kotl/resolved-policy.yaml")
            val policyBytes = policyFile.readBytes()
            assertContentEquals(byteArrayOf(0x2E, 0x2E, 0x2E, 0x0A), policyBytes.copyOfRange(policyBytes.size - 4, policyBytes.size))
        }
    }
}
