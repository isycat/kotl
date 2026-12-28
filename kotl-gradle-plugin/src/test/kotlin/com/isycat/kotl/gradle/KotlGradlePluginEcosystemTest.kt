package com.isycat.kotl.gradle

import com.isycat.kotl.compiler.embedded.ToolchainDiscovery
import com.isycat.kotl.sourceindex.ApprovedModuleBundle
import com.isycat.kotl.sourceindex.ArchiveLimits
import com.isycat.kotl.sourceindex.BundledModule
import com.isycat.kotl.sourceindex.BundledSource
import com.isycat.kotl.sourceindex.CheckResultStatus
import com.isycat.kotl.sourceindex.LocalIndexCache
import com.isycat.kotl.sourceindex.ManifestHashes
import com.isycat.kotl.sourceindex.ManifestValidator
import com.isycat.kotl.sourceindex.MetricsCollector
import org.gradle.api.GradleException
import org.gradle.testkit.runner.TaskOutcome
import java.io.File
import java.net.URLClassLoader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * End-to-end Gradle TestKit & unit suite proving all 6 ecosystem capabilities:
 * 1. Build-time zero-YAML Kotlin bundle codegen + real Kotlin compilation & runtime execution with ONLY `:interpreter` + `:stdlib`.
 * 2. Full `core-1` Gradle feature & limit policy DSL, monotonic narrowing, and configuration-time validation.
 * 3. Per-target resolvable dependency graphs (`kotlCommon*`, `kotlInterpreted*`, `kotlEmbedded*`, `kotlRp2040*`, `com.isycat.kotl.application` `implementation`, Kotl-only `project(":lib")`).
 * 4. KMP `commonMain` + shared-ancestor source priority, pure KMP `kotlin-metadata` resolution, explicit `kotl-sources` variant, and consumer local substitutions.
 * 5. Publication `compatibility { common(); embedded { ... } }` with conditional assumptions.
 * 6. All 6 `:board-mcus` Drop CTRL / dittoKEYS targets wired into Gradle + `printKotlPolicy`.
 */
class KotlGradlePluginEcosystemTest {

    @Test
    fun bundleCodegenEscapesControlCharsSplitsLargeUtf8WithoutBreakingSurrogatesAndRejectsInjection() {
        // Surrogate-pair emoji + escaping + >20 KB source to force multi-chunk buildString emission
        val header = "val weird = \"quote\\\" slash\\\\ dollar\$foo\\n\\r\\t\\b\u0000\u2028\u2029🚀\"\n"
        val bigPayload = header + "val pad = \"" + "🚀a".repeat(6000) + "\"\n"
        assertTrue(bigPayload.toByteArray(Charsets.UTF_8).size > KotlBundleCodegen.MAX_LITERAL_UTF8_BYTES)

        val chunks = KotlBundleCodegen.splitUtf8SafeChunks(bigPayload, KotlBundleCodegen.MAX_LITERAL_UTF8_BYTES)
        assertTrue(chunks.size >= 2, "Expected multi-chunk split, got ${chunks.size}")
        assertEquals(bigPayload, chunks.joinToString(""), "Chunked string must roundtrip verbatim")
        for (c in chunks) {
            assertTrue(c.toByteArray(Charsets.UTF_8).size <= KotlBundleCodegen.MAX_LITERAL_UTF8_BYTES)
            assertFalse(c.first().isLowSurrogate(), "Chunk must never start with dangling low surrogate")
            assertFalse(c.last().isHighSurrogate(), "Chunk must never end with dangling high surrogate")
        }

        val sha = ManifestHashes.sha256Hex(bigPayload)
        val bundle = ApprovedModuleBundle(
            profileId = "sandbox-v1",
            profileSha256 = "a".repeat(64),
            environmentFingerprint = "env-fp",
            graphSha256 = "b".repeat(64),
            modules = listOf(
                BundledModule(
                    moduleId = "com.example:big:1.0.0",
                    variant = "common-sources",
                    archiveSha256 = "c".repeat(64),
                    sourceSets = listOf("commonMain"),
                    selectionReason = "kmp-common-source-set",
                    dependencies = emptyList(),
                    licenses = emptyList(),
                    sources = listOf(BundledSource(path = "Big.kt", sha256 = sha, code = bigPayload)),
                )
            ),
        )
        val emitted = KotlBundleCodegen.emitKotlinSource(bundle, "com.acme.gen", "BigBundle")
        assertTrue("kotlin.text.buildString(" in emitted, "Large source should emit chunked buildString")
        assertTrue("package com.acme.gen" in emitted)
        assertTrue("object BigBundle" in emitted)
        assertFalse("sourceindex" in emitted)
        assertFalse("StrictYaml" in emitted)
        assertFalse("\r\n" in emitted, "Generated Kotlin source must use LF line endings")

        // Reject keyword / underscore / code-injection identifiers fail-closed
        assertFailsWith<GradleException> { KotlBundleCodegen.emitKotlinSource(bundle, "com.object.bad", "Ok") }
        assertFailsWith<GradleException> { KotlBundleCodegen.emitKotlinSource(bundle, "com._.bad", "Ok") }
        assertFailsWith<GradleException> { KotlBundleCodegen.emitKotlinSource(bundle, "com.ok", "_") }
        assertFailsWith<GradleException> { KotlBundleCodegen.emitKotlinSource(bundle, "com.ok", "___") }
        assertFailsWith<GradleException> { KotlBundleCodegen.emitKotlinSource(bundle, "com.ok", "Bad; fun evil() {}") }
        assertFailsWith<GradleException> { KotlBundleCodegen.emitKotlinSource(bundle, "com.ok", "class") }

        // Emitted code uses fully qualified types so generatedClassName = "String" cannot shadow kotlin.String
        val shadowed = KotlBundleCodegen.emitKotlinSource(bundle, "com.acme.gen", "String")
        assertTrue("const val PROFILE_ID: kotlin.String =" in shadowed)
        assertTrue("kotlin.collections.List<com.isycat.kotl.tooling.v1.ModuleUnit>" in shadowed)
    }

    @Test
    fun zeroYamlGeneratedBundleCompilesAndExecutesInKotlinJvmAppWithOnlyInterpreterAndStdlib() {
        val interpJar = File(com.isycat.kotl.Interpreter::class.java.protectionDomain.codeSource.location.toURI())
        val stdlibJar = File(com.isycat.kotl.stdlib.AllStdLibModules::class.java.protectionDomain.codeSource.location.toURI())
        assertTrue(interpJar.exists() && stdlibJar.exists(), "Expected :interpreter and :stdlib artifacts on test classpath")

        KotlTestKitSupport.withTempWorkspace("kotl-zero-yaml-e2e") { root ->
            val repo = File(root, "repo").apply { mkdirs() }
            // Unlabelled (duck-typed!) Kotlin library with a portable function + unrelated JVM-only File function!
            val geomZip = KotlTestKitSupport.writeZipBytes(
                listOf(
                    "geom/Math.kt" to """
                        package geom
                        fun clamp(x: Int, lo: Int, hi: Int): Int =
                            if (x < lo) lo else if (x > hi) hi else x
                        fun exportToDisk(path: String, file: java.io.File) {
                            file.writeText(path)
                        }
                    """.trimIndent().plus("\n").toByteArray(Charsets.UTF_8)
                )
            )
            KotlTestKitSupport.publishMavenModule(repo, "com.example", "geom", "1.2.0", sourcesZipBytes = geomZip)

            val appDir = File(root, "host-app").apply { mkdirs() }
            File(appDir, "settings.gradle.kts").writeText(
                """
                pluginManagement {
                    repositories {
                        gradlePluginPortal()
                        mavenCentral()
                    }
                }
                rootProject.name = "host-app"
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            val interpLit = interpJar.absolutePath.replace("\\", "\\\\")
            val stdlibLit = stdlibJar.absolutePath.replace("\\", "\\\\")
            File(appDir, "build.gradle.kts").writeText(
                """
                plugins {
                    kotlin("jvm") version "2.4.21"
                    id("com.isycat.kotl")
                }
                group = "com.acme"
                version = "1.0.0"
                repositories {
                    mavenCentral()
                    maven { url = uri("${KotlTestKitSupport.repoUriLiteral(repo)}") }
                }
                dependencies {
                    // Runtime host depends ONLY on :interpreter + :stdlib (NO :source-index, NO YAML parser!)
                    implementation(files("$interpLit", "$stdlibLit"))
                    kotlImplementation("com.example:geom:1.2.0")
                }
                kotl {
                    sourceDirectories.from(file("src/kotl"))
                    profile("sandbox-v1") {
                        generatedPackage.set("com.acme.kotl.gen")
                        generatedClassName.set("AppKotlBundle")
                    }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )

            // Kotl script module calling the unlabelled Maven dependency's portable `clamp`
            KotlTestKitSupport.writeKotlinFile(
                appDir,
                "src/kotl/app/Script.kt",
                """
                package app
                import geom.clamp
                fun compute(x: Int): Int = clamp(x * 3, 10, 50)
                """.trimIndent() + "\n",
            )

            // Real Kotlin JVM host code importing the AUTO-WIRED generated `AppKotlBundle`!
            KotlTestKitSupport.writeKotlinFile(
                appDir,
                "src/main/kotlin/com/acme/HostRunner.kt",
                """
                package com.acme

                import com.acme.kotl.gen.AppKotlBundle
                import com.isycat.kotl.model.ExecutionEnvironment
                import com.isycat.kotl.stdlib.AllStdLibModules

                object HostRunner {
                    @JvmStatic
                    fun runCase(input: Int): Int {
                        val env = ExecutionEnvironment.sandboxed {
                            install(AllStdLibModules())
                        }
                        return AppKotlBundle.eval(env, "app.compute(${'$'}input)") as Int
                    }
                }
                """.trimIndent() + "\n",
            )

            // Running `jar` compiles HostRunner.kt which depends on AUTO-WIRED `generateKotlBundleSandboxV1` -> `checkKotlSandboxV1`!
            val first = KotlTestKitSupport.runSuccess(appDir, "jar", "--configuration-cache")
            assertEquals(TaskOutcome.SUCCESS, first.task(":checkKotlSandboxV1")?.outcome)
            assertEquals(TaskOutcome.SUCCESS, first.task(":generateKotlBundleSandboxV1")?.outcome)
            assertEquals(TaskOutcome.SUCCESS, first.task(":compileKotlin")?.outcome)

            // Verify generated Kotlin source has ZERO YAML / source-index / Gradle imports
            val generatedKt = File(appDir, "build/generated/kotl/bundle/sandbox-v1/com/acme/kotl/gen/AppKotlBundle.kt")
            assertTrue(generatedKt.isFile, "Expected generated Kotlin bundle at ${generatedKt.path}")
            val generatedText = generatedKt.readText(Charsets.UTF_8)
            assertFalse("sourceindex" in generatedText)
            assertFalse("StrictYaml" in generatedText)
            assertFalse("org.gradle" in generatedText)

            // Second run with the same task verifies configuration-cache reuse & UP-TO-DATE!
            val second = KotlTestKitSupport.runSuccess(appDir, "jar", "--configuration-cache")
            assertEquals(TaskOutcome.UP_TO_DATE, second.task(":generateKotlBundleSandboxV1")?.outcome)
            assertTrue("Configuration cache entry reused" in second.output, second.output)

            // Actually load the compiled host-app JAR using ONLY host-app + :interpreter + :stdlib (+ interpreter's logger/kotlin-stdlib, NO :source-index/YAML/Gradle!)
            val appJar = File(appDir, "build/libs/host-app-1.0.0.jar")
            assertTrue(appJar.isFile)
            val runtimeUrls = buildList {
                add(appJar.toURI().toURL())
                add(interpJar.toURI().toURL())
                add(stdlibJar.toURI().toURL())
                add(Unit::class.java.protectionDomain.codeSource.location)
                // Add transitive logging/runtime jars used by :interpreter (explicitly excluding source-index/gradle/compiler)
                val cp = System.getProperty("java.class.path").split(File.pathSeparator)
                for (entry in cp) {
                    val lower = entry.lowercase()
                    if ("kermit" in lower || "kotlin-stdlib" in lower || "kotl-interpreter" in lower) {
                        add(File(entry).toURI().toURL())
                    }
                }
            }.distinct().toTypedArray()
            URLClassLoader(
                runtimeUrls,
                ClassLoader.getPlatformClassLoader(),
            ).use { cl ->
                // Confirm `:source-index` is NOT on this runtime classloader!
                assertFailsWith<ClassNotFoundException> {
                    cl.loadClass("com.isycat.kotl.sourceindex.StrictYaml12")
                }
                val runnerCls = cl.loadClass("com.acme.HostRunner")
                val runCase = runnerCls.getMethod("runCase", Int::class.javaPrimitiveType)
                assertEquals(10, runCase.invoke(null, 2))   // clamp(6, 10, 50) = 10
                assertEquals(30, runCase.invoke(null, 10))  // clamp(30, 10, 50) = 30
                assertEquals(50, runCase.invoke(null, 99))  // clamp(297, 10, 50) = 50
            }
        }
    }

    @Test
    fun fullFeatureAndLimitPolicyDslEnforcesNarrowingAndRejectsUnknownIdsOrWideningAtConfigTime() {
        KotlTestKitSupport.withTempWorkspace("kotl-policy-dsl") { root ->
            File(root, "settings.gradle.kts").writeText("rootProject.name = \"policy-app\"\n", Charsets.UTF_8)
            val buildFile = File(root, "build.gradle.kts")

            // 1. Unknown feature ID fails at configuration time
            buildFile.writeText(
                """
                plugins { id("com.isycat.kotl") }
                kotl {
                    features {
                        deny("types.made_up_feature")
                    }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            val unknownRes = KotlTestKitSupport.runFailure(root, "printKotlPolicy")
            assertTrue("Unknown Kotl feature ID 'types.made_up_feature'" in unknownRes.output, unknownRes.output)

            // 2. Child widening parent feature fails at configuration time
            buildFile.writeText(
                """
                plugins { id("com.isycat.kotl") }
                kotl {
                    features {
                        unsigned.set(false)
                    }
                    profile("sandbox-v1") {
                        features {
                            unsigned.set(true)
                        }
                    }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            val widenRes = KotlTestKitSupport.runFailure(root, "printKotlPolicy")
            assertTrue("Policy widening violation" in widenRes.output, widenRes.output)

            // 3. Conflicting embedded sublimit (stackBytes > applicationRamBytes) fails at configuration time
            buildFile.writeText(
                """
                plugins { id("com.isycat.kotl") }
                kotl {
                    embedded {
                        rp2040 {
                            limits {
                                stackBytes.set(64L * 1024L)
                                applicationRamBytes.set(32L * 1024L)
                            }
                        }
                    }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            val sublimitRes = KotlTestKitSupport.runFailure(root, "printKotlPolicy")
            assertTrue("stackBytes" in sublimitRes.output && "exceeds applicationRamBytes" in sublimitRes.output, sublimitRes.output)

            // 4. Negative limit fails at configuration time
            buildFile.writeText(
                """
                plugins { id("com.isycat.kotl") }
                kotl {
                    limits {
                        steps.set(-10L)
                    }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            val negRes = KotlTestKitSupport.runFailure(root, "printKotlPolicy")
            assertTrue("must be positive" in negRes.output, negRes.output)

            // 5. Monotonic limit narrowing + feature denial enforced on BOTH interpreter profile AND single-module RP2040!
            buildFile.writeText(
                """
                plugins { id("com.isycat.kotl") }
                group = "com.example"
                version = "1.0.0"
                kotl {
                    limits {
                        steps.set(50_000L)
                        callDepth.set(32)
                    }
                    features {
                        deny("types.uint")
                    }
                    profile("sandbox-v1") {
                        limits {
                            steps.set(250_000L) // wider than parent 50_000 -> monotonically clamped to 50_000
                        }
                    }
                    profile("tight") {
                        baseProfile.set("sandbox-v1")
                        limits {
                            steps.set(10_000L) // narrower than parent -> wins
                        }
                    }
                    embedded {
                        rp2040 {
                            requireTier1PostLink.set(false)
                        }
                    }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            val src = KotlTestKitSupport.writeKotlinFile(
                root,
                "src/main/kotlin/app/Main.kt",
                """
                package app
                fun checkUint(): Boolean {
                    val x: UInt = 1u
                    return x > 0u
                }
                """.trimIndent() + "\n",
            )

            val policyOut = KotlTestKitSupport.runSuccess(root, "printKotlPolicy", "--configuration-cache")
            val policyYaml = File(root, "build/kotl/resolved-policy.yaml").readText(Charsets.UTF_8)
            assertTrue(policyYaml.startsWith("---\n") && policyYaml.endsWith("\n...\n"), policyYaml)
            // Parent ceiling 50000 kept for sandbox-v1, narrowed to 10000 for tight!
            assertTrue("steps: 50000" in policyYaml, policyYaml)
            assertTrue("steps: 10000" in policyYaml, policyYaml)
            assertTrue("types.uint" in policyYaml, policyYaml)
            // All 6 board-mcus targets appear in printKotlPolicy
            for (boardKey in listOf("drop_ctrl_v1", "drop_ctrl_v2", "gmmk_pro_rev1", "gmmk_pro_rev2", "ak820_pro", "ak820_pro_radio")) {
                assertTrue("$boardKey:" in policyYaml, "Expected $boardKey in resolved-policy.yaml:\n$policyYaml")
            }

            // `types.uint` denied at root -> checkKotlSandboxV1 must fail with types.uint!
            val profileDenied = KotlTestKitSupport.runFailure(root, "checkKotlSandboxV1")
            assertTrue("types.uint" in profileDenied.output, profileDenied.output)

            // Same `types.uint` denial enforced on single-module buildKotlRp2040!
            src.writeText(
                """
                package app
                fun main() {
                    val x: UInt = 1u
                    writeLed(x > 0u)
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            val rp2040Denied = KotlTestKitSupport.runFailure(root, "buildKotlRp2040")
            assertTrue("types.uint" in rp2040Denied.output, rp2040Denied.output)

            // Removing UInt passes!
            src.writeText(
                """
                package app
                fun main() {
                    val x: Int = 1
                    writeLed(x > 0)
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            assertEquals(TaskOutcome.SUCCESS, KotlTestKitSupport.runSuccess(root, "buildKotlRp2040").task(":buildKotlRp2040")?.outcome)
        }
    }

    @Test
    fun kotlApplicationPluginPerTargetBucketsAndKotlOnlySiblingProjectIsolateInterpretedAndEmbeddedDeps() {
        KotlTestKitSupport.withTempWorkspace("kotl-per-target-buckets") { root ->
            val repo = File(root, "repo").apply { mkdirs() }

            // Interpreted-only library using Double (would be rejected on no-float RP2040 if it leaked!)
            val interpOnlyZip = KotlTestKitSupport.writeZipBytes(
                listOf("interp/Scale.kt" to "package interp\nfun scaleHalf(x: Int): Double = x * 0.5\n".toByteArray(Charsets.UTF_8))
            )
            KotlTestKitSupport.publishMavenModule(repo, "com.example", "interp-only", "1.0.0", sourcesZipBytes = interpOnlyZip)

            // Embedded-only library
            val embOnlyZip = KotlTestKitSupport.writeZipBytes(
                listOf("emb/Filter.kt" to "package emb\nfun threshold(v: Int): Boolean = v >= 4\n".toByteArray(Charsets.UTF_8))
            )
            KotlTestKitSupport.publishMavenModule(repo, "com.example", "emb-only", "1.0.0", sourcesZipBytes = embOnlyZip)

            File(root, "settings.gradle.kts").writeText(
                """
                rootProject.name = "multi-kotl"
                include(":shared-lib", ":app")
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )

            // Pure Kotl-only sibling library project (NO java or kotlin("jvm") plugin!)
            val libDir = File(root, "shared-lib").apply { mkdirs() }
            File(libDir, "build.gradle.kts").writeText(
                """
                plugins { id("com.isycat.kotl") }
                group = "com.example"
                version = "1.0.0"
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            KotlTestKitSupport.writeKotlinFile(
                libDir,
                "src/main/kotlin/shared/Core.kt",
                "package shared\nfun addBase(x: Int): Int = x + 3\n",
            )

            // Kotl application using `com.isycat.kotl.application` (standard `implementation` bucket!)
            val appDir = File(root, "app").apply { mkdirs() }
            File(appDir, "build.gradle.kts").writeText(
                """
                plugins { id("com.isycat.kotl.application") }
                group = "com.example"
                version = "1.0.0"
                repositories {
                    maven { url = uri("${KotlTestKitSupport.repoUriLiteral(repo)}") }
                }
                dependencies {
                    implementation(project(":shared-lib"))
                    kotlInterpretedImplementation("com.example:interp-only:1.0.0")
                    kotlRp2040Implementation("com.example:emb-only:1.0.0")
                }
                kotl {
                    profile("sandbox-v1") {
                        entryExpression.set("interp.scaleHalf(shared.addBase(5))")
                    }
                    embedded {
                        rp2040 {
                            requireTier1PostLink.set(false)
                        }
                    }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            KotlTestKitSupport.writeKotlinFile(
                appDir,
                "src/main/kotlin/app/Fw.kt",
                """
                package app
                import shared.addBase
                fun runShared(n: Int): Int = addBase(n)
                """.trimIndent() + "\n",
            )

            // 1. checkKotlSandboxV1 sees :shared-lib + interp-only (and NOT emb-only!)
            val checkRes = KotlTestKitSupport.runSuccess(root, ":app:checkKotlSandboxV1", "--configuration-cache")
            assertEquals(TaskOutcome.SUCCESS, checkRes.task(":app:checkKotlSandboxV1")?.outcome)
            val provText = File(appDir, "build/kotl/checks/sandbox-v1/provenance-lock.yaml").readText(Charsets.UTF_8)
            assertTrue(":shared-lib" in provText, provText)
            assertTrue("com.example:interp-only:1.0.0" in provText, provText)
            assertFalse("com.example:emb-only:1.0.0" in provText, "Embedded-only dep must not leak into interpreted graph:\n$provText")

            // 2. Replace app source with RP2040 entry calling :shared-lib + emb-only and verify buildKotlRp2040!
            KotlTestKitSupport.writeKotlinFile(
                appDir,
                "src/main/kotlin/app/Fw.kt",
                """
                package app
                import shared.addBase
                import emb.threshold
                fun main() {
                    writeLed(threshold(addBase(readAdc())))
                }
                """.trimIndent() + "\n",
            )
            val rpRes = KotlTestKitSupport.runSuccess(root, ":app:buildKotlRp2040", "--configuration-cache")
            assertEquals(TaskOutcome.SUCCESS, rpRes.task(":app:buildKotlRp2040")?.outcome)
        }
    }

    @Test
    fun kmpCommonMainPriorityExplicitKotlSourcesVariantPureKmpMetadataAndLocalSubstitutionWorkEndToEnd() {
        // Part A: Direct priority verification on KotlSourceResolver (explicit kotl-sources > KMP commonMain > JVM)
        KotlTestKitSupport.withTempWorkspace("kotl-kmp-priority") { tmp ->
            val kotlJar = File(tmp, "lib-kotl.jar").apply {
                writeBytes(KotlTestKitSupport.writeZipBytes(listOf("kotlMain/p/Api.kt" to "package p\nfun v() = 1\n".toByteArray())))
            }
            val kmpCommonJar = File(tmp, "lib-common.jar").apply {
                val meta = """{"projectStructure":{"sourceSets":[{"name":"commonMain","dependsOn":[]},{"name":"sharedMain","dependsOn":["commonMain"]},{"name":"jvmMain","dependsOn":["commonMain"]}]}}"""
                writeBytes(
                    KotlTestKitSupport.writeZipBytes(
                        listOf(
                            "META-INF/kotlin-project-structure-metadata.json" to meta.toByteArray(),
                            "commonMain/p/Api.kt" to "package p\nfun v() = 2\n".toByteArray(),
                            "jvmMain/p/JvmOnly.kt" to "package p\nfun bad(f: java.io.File) = f\n".toByteArray(),
                        )
                    )
                )
            }
            val jvmOnlyJar = File(tmp, "lib-jvm.jar").apply {
                writeBytes(KotlTestKitSupport.writeZipBytes(listOf("p/Api.kt" to "package p\nfun v() = 3\n".toByteArray())))
            }
            val localSubDir = File(tmp, "local-sub").apply {
                mkdirs()
                File(this, "p/Api.kt").apply {
                    parentFile.mkdirs()
                    writeText("package p\nfun v() = 99\n", Charsets.UTF_8)
                }
            }

            val comp = ResolvedComponentSnapshot(
                id = "com.example:kmp:1.0.0",
                group = "com.example",
                name = "kmp",
                version = "1.0.0",
                isProject = false,
                projectPath = null,
                variantName = "metadataApiElements",
                attributes = emptyMap(),
                capabilities = emptyList(),
                dependencyIds = emptyList(),
            )
            val graph = ResolvedGraphSnapshot(
                rootId = ":",
                components = listOf(
                    ResolvedComponentSnapshot(":", "root", "root", "1.0", true, ":", "default", emptyMap(), emptyList(), listOf(comp.id)),
                    comp,
                ),
                unresolvedDependencies = emptyList(),
            )
            val cache = LocalIndexCache(File(tmp, "cache"))
            val emptyMap = ResolvedArtifactMapSnapshot(emptyMap(), emptyMap())
            val jvmMap = ResolvedArtifactMapSnapshot(mapOf(comp.id to listOf(jvmOnlyJar.absolutePath)), mapOf(comp.id to "jvmSourcesElements"))
            val genericMap = ResolvedArtifactMapSnapshot(mapOf(comp.id to listOf(kmpCommonJar.absolutePath)), mapOf(comp.id to "sourcesElements"))
            val kotlMap = ResolvedArtifactMapSnapshot(mapOf(comp.id to listOf(kotlJar.absolutePath)), mapOf(comp.id to "kotlSourcesElements"))

            // 1. KMP commonMain (genericMap) MUST beat JVM-only (jvmMap) and exclude jvmMain!
            val (kmpMods, kmpProv) = KotlSourceResolver.resolveAndIndexDependencies(
                graph = graph,
                kotlSourcesMap = emptyMap,
                jvmSourcesMap = jvmMap,
                genericSourcesMap = genericMap,
                projectSourcesMap = emptyMap,
                sidecarViewMap = emptyMap,
                mavenRepoUrls = emptyList(),
                offlineMode = true,
                trustedArchiveDigests = emptyMap(),
                requireLockOrDigests = false,
                lockedCoordinates = emptySet(),
                archiveLimits = ArchiveLimits.DEFAULT,
                cacheDir = File(tmp, "cache"),
                cache = cache,
                metrics = MetricsCollector(),
            )
            assertEquals("gradle-artifact-view-kmp-common-sources", kmpProv.single().sourceResolutionMethod)
            assertEquals("common-sources", kmpProv.single().selectedVariant)
            assertEquals(listOf("commonMain"), kmpMods.single().sourceSets)
            assertTrue(kmpMods.single().files.none { "JvmOnly.kt" in it.path })

            // 2. Explicit kotl-sources variant MUST beat KMP commonMain and JVM!
            val (kotlMods, kotlProv) = KotlSourceResolver.resolveAndIndexDependencies(
                graph = graph,
                kotlSourcesMap = kotlMap,
                jvmSourcesMap = jvmMap,
                genericSourcesMap = genericMap,
                projectSourcesMap = emptyMap,
                sidecarViewMap = emptyMap,
                mavenRepoUrls = emptyList(),
                offlineMode = true,
                trustedArchiveDigests = emptyMap(),
                requireLockOrDigests = false,
                lockedCoordinates = emptySet(),
                archiveLimits = ArchiveLimits.DEFAULT,
                cacheDir = File(tmp, "cache"),
                cache = cache,
                metrics = MetricsCollector(),
            )
            assertEquals("gradle-artifact-view-kotl-sources", kotlProv.single().sourceResolutionMethod)
            assertEquals("kotl-sources", kotlProv.single().selectedVariant)
            assertEquals(listOf("kotlMain"), kotlMods.single().sourceSets)

            // 3. Consumer-pinned local substitution MUST override external coordinate and record provenance!
            val (subMods, subProv) = KotlSourceResolver.resolveAndIndexDependencies(
                graph = graph,
                kotlSourcesMap = kotlMap,
                jvmSourcesMap = jvmMap,
                genericSourcesMap = genericMap,
                projectSourcesMap = emptyMap,
                sidecarViewMap = emptyMap,
                mavenRepoUrls = emptyList(),
                offlineMode = true,
                trustedArchiveDigests = emptyMap(),
                requireLockOrDigests = false,
                lockedCoordinates = emptySet(),
                archiveLimits = ArchiveLimits.DEFAULT,
                cacheDir = File(tmp, "cache"),
                cache = cache,
                metrics = MetricsCollector(),
                localSubstitutions = mapOf("com.example:kmp" to localSubDir.absolutePath),
            )
            assertEquals("consumer-local-substitution", subProv.single().sourceResolutionMethod)
            assertTrue(subMods.single().files.single().text.contains("fun v() = 99"))
        }

        // Part B: Pure KMP metadata-only Maven publication (GMM with ONLY Usage=kotlin-metadata, NO java-runtime!)
        KotlTestKitSupport.withTempWorkspace("kotl-pure-kmp-gmm") { root ->
            val repo = File(root, "repo").apply { mkdirs() }
            val modDir = File(repo, "com/example/purekmp/1.0.0").apply { mkdirs() }
            val metaJson = """{"projectStructure":{"sourceSets":[{"name":"commonMain","dependsOn":[]}]}}"""
            val sourcesZip = KotlTestKitSupport.writeZipBytes(
                listOf(
                    "META-INF/kotlin-project-structure-metadata.json" to metaJson.toByteArray(Charsets.UTF_8),
                    "commonMain/purekmp/Util.kt" to "package purekmp\nfun doubleIt(x: Int): Int = x * 2\n".toByteArray(Charsets.UTF_8),
                )
            )
            val emptyMetaJar = KotlTestKitSupport.writeZipBytes(
                listOf("META-INF/MANIFEST.MF" to "Manifest-Version: 1.0\n".toByteArray(Charsets.UTF_8))
            )
            File(modDir, "purekmp-1.0.0.jar").writeBytes(emptyMetaJar)
            File(modDir, "purekmp-1.0.0-sources.jar").writeBytes(sourcesZip)
            // POM with Gradle Module Metadata marker
            File(modDir, "purekmp-1.0.0.pom").writeText(
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <!-- do_not_remove: published-with-gradle-metadata -->
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>purekmp</artifactId>
                  <version>1.0.0</version>
                </project>
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            // Pure KMP Gradle Module Metadata with ONLY kotlin-metadata + sourcesElements (NO java-runtime!)
            File(modDir, "purekmp-1.0.0.module").writeText(
                """
                {
                  "formatVersion": "1.1",
                  "component": {
                    "group": "com.example",
                    "module": "purekmp",
                    "version": "1.0.0"
                  },
                  "variants": [
                    {
                      "name": "metadataApiElements",
                      "attributes": {
                        "org.gradle.category": "library",
                        "org.gradle.usage": "kotlin-metadata"
                      },
                      "files": [
                        {
                          "name": "purekmp-1.0.0.jar",
                          "url": "purekmp-1.0.0.jar",
                          "size": ${emptyMetaJar.size}
                        }
                      ]
                    },
                    {
                      "name": "metadataSourcesElements",
                      "attributes": {
                        "org.gradle.category": "documentation",
                        "org.gradle.dependency.bundling": "external",
                        "org.gradle.docstype": "sources",
                        "org.gradle.usage": "kotlin-metadata"
                      },
                      "files": [
                        {
                          "name": "purekmp-1.0.0-sources.jar",
                          "url": "purekmp-1.0.0-sources.jar",
                          "size": ${sourcesZip.size}
                        }
                      ]
                    }
                  ]
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )

            File(root, "settings.gradle.kts").writeText("rootProject.name = \"kmp-consumer\"\n", Charsets.UTF_8)
            File(root, "build.gradle.kts").writeText(
                """
                plugins { id("com.isycat.kotl.application") }
                group = "com.acme"
                version = "1.0.0"
                repositories {
                    maven { url = uri("${KotlTestKitSupport.repoUriLiteral(repo)}") }
                }
                dependencies {
                    implementation("com.example:purekmp:1.0.0")
                }
                kotl {
                    profile("sandbox-v1") {
                        entryExpression.set("purekmp.doubleIt(21)")
                    }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            KotlTestKitSupport.writeKotlinFile(root, "src/main/kotlin/app/App.kt", "package app\nfun ok() = 1\n")

            val res = KotlTestKitSupport.runSuccess(root, "checkKotlSandboxV1", "--configuration-cache")
            assertEquals(TaskOutcome.SUCCESS, res.task(":checkKotlSandboxV1")?.outcome)
            val prov = File(root, "build/kotl/checks/sandbox-v1/provenance-lock.yaml").readText(Charsets.UTF_8)
            assertTrue("gradle-artifact-view-kmp-common-sources" in prov, prov)
            assertTrue("commonMain" in prov, prov)
        }
    }

    @Test
    fun publicationCompatibilitySupportsCommonAndConditionalEmbeddedPromises() {
        KotlTestKitSupport.withTempWorkspace("kotl-pub-common-embedded") { root ->
            File(root, "settings.gradle.kts").writeText("rootProject.name = \"portable-dsp\"\n", Charsets.UTF_8)
            File(root, "build.gradle.kts").writeText(
                """
                plugins { id("com.isycat.kotl") }
                group = "com.example"
                version = "1.0.0"
                kotl {
                    compatibility {
                        common()
                        embedded {
                            requireBinding("readAdc")
                            requireInputBound("samples.size <= 64")
                        }
                    }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            val src = KotlTestKitSupport.writeKotlinFile(
                root,
                "src/main/kotlin/dsp/Filter.kt",
                "package dsp\nfun clampU8(x: Int): Int = if (x < 0) 0 else if (x > 255) 255 else x\n",
            )

            val ok = KotlTestKitSupport.runSuccess(root, "generateKotlMetadata", "--configuration-cache")
            assertEquals(TaskOutcome.SUCCESS, ok.task(":verifyKotlCompatibility")?.outcome)
            assertEquals(TaskOutcome.SUCCESS, ok.task(":generateKotlMetadata")?.outcome)

            val metaFile = File(root, "build/kotl/metadata/portable-dsp-1.0.0-kotl.yaml")
            val parsed = ManifestValidator.parseAndValidate(metaFile.readBytes())
            val commonCheck = parsed.checks.firstOrNull { it.profile == "common-v1" }
            val embeddedCheck = parsed.checks.firstOrNull { it.profile == "embedded-strict-v1" }
            assertNotNull(commonCheck)
            assertNotNull(embeddedCheck)
            assertEquals(CheckResultStatus.PASSED, commonCheck.result)
            assertEquals(CheckResultStatus.CONDITIONAL, embeddedCheck.result)
            assertTrue("binding:readAdc" in embeddedCheck.assumptions)
            assertTrue("input-bound:samples.size <= 64" in embeddedCheck.assumptions)
            assertTrue("requires-final-link-storage-and-stack-verification" in embeddedCheck.assumptions)

            // Adding Double must fail the `embedded` strict no-float promise!
            src.writeText("package dsp\nfun badFloat(x: Double): Double = x * 2.0\n", Charsets.UTF_8)
            val failed = KotlTestKitSupport.runFailure(root, "verifyKotlCompatibility")
            assertTrue("types.double" in failed.output, failed.output)
        }
    }

    @Test
    fun keyboardMcuGradleTasksBuildDropCtrlV2WithUf2AndAk820ProRadioWithMavenDependency() {
        val hasTier1 = ToolchainDiscovery.discover().hasThumbV6mTier1
        KotlTestKitSupport.withTempWorkspace("kotl-board-mcus-gradle") { root ->
            val repo = File(root, "repo").apply { mkdirs() }
            val keymapZip = KotlTestKitSupport.writeZipBytes(
                listOf(
                    "keymap/Debounce.kt" to """
                        package keymap
                        fun activeCount(mask: Int): Int {
                            var m = mask
                            var c = 0
                            var b = 0
                            while (b < 8) {
                                if ((m and 1) != 0) c++
                                m = m ushr 1
                                b++
                            }
                            return c
                        }
                        fun dumpDebugCsv(file: java.io.File) {
                            file.writeText("unused")
                        }
                    """.trimIndent().plus("\n").toByteArray(Charsets.UTF_8)
                )
            )
            KotlTestKitSupport.publishMavenModule(repo, "com.example", "keymap-utils", "1.0.0", sourcesZipBytes = keymapZip)

            File(root, "settings.gradle.kts").writeText("rootProject.name = \"kbd-fw\"\n", Charsets.UTF_8)
            File(root, "build.gradle.kts").writeText(
                """
                plugins { id("com.isycat.kotl") }
                group = "com.example"
                version = "1.0.0"
                repositories {
                    maven { url = uri("${KotlTestKitSupport.repoUriLiteral(repo)}") }
                }
                dependencies {
                    kotlCommonImplementation("com.example:keymap-utils:1.0.0")
                }
                kotl {
                    embedded {
                        dropCtrlV2 {
                            requireTier1PostLink.set($hasTier1)
                        }
                        ak820ProRadio {
                            requireTier1PostLink.set($hasTier1)
                        }
                    }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )

            KotlTestKitSupport.writeKotlinFile(
                root,
                "src/main/kotlin/kbd/Firmware.kt",
                """
                package kbd
                import keymap.activeCount
                fun main(): Int {
                    val mask = matrixScanRow(0)
                    val pressed = activeCount(mask)
                    if (pressed > 0) {
                        hidSendReport(0, 4, 0)
                    }
                    watchdogFeed()
                    return pressed
                }
                """.trimIndent() + "\n",
            )

            val res = KotlTestKitSupport.runSuccess(
                root,
                "buildKotlDropCtrlV2",
                "buildKotlAk820ProRadio",
                "--configuration-cache",
            )
            assertEquals(TaskOutcome.SUCCESS, res.task(":buildKotlDropCtrlV2")?.outcome)
            assertEquals(TaskOutcome.SUCCESS, res.task(":buildKotlAk820ProRadio")?.outcome)

            val dropDir = File(root, "build/kotl/drop-ctrl-v2")
            val dropEv = File(dropDir, "drop-ctrl-v2-stm32f303-qualification-evidence.yaml").readText(Charsets.UTF_8)
            assertTrue(dropEv.startsWith("---\n") && dropEv.endsWith("\n...\n"), dropEv)
            assertTrue("chip: STM32F303" in dropEv, dropEv)
            assertTrue("bootloader: tinyuf2-stm32f3" in dropEv, dropEv)

            val radioDir = File(root, "build/kotl/ak820-pro-radio")
            val radioEv = File(radioDir, "ak820-pro-ch582f-qualification-evidence.yaml").readText(Charsets.UTF_8)
            assertTrue(radioEv.startsWith("---\n") && radioEv.endsWith("\n...\n"), radioEv)
            assertTrue("chip: CH582F" in radioEv, radioEv)

            if (hasTier1) {
                assertTrue(File(dropDir, "kotl_app.elf").isFile)
                assertTrue(File(dropDir, "drop-ctrl-v2-stm32f303.bin").isFile)
                assertTrue(File(dropDir, "drop-ctrl-v2-stm32f303.uf2").isFile, "Drop CTRL v2 must emit TinyUF2 .uf2")
                assertTrue("tier1_verified: true" in dropEv, dropEv)
                assertTrue("bootloader_verified: true" in dropEv, dropEv)
                assertTrue("uf2_emitted: true" in dropEv, dropEv)

                assertTrue(File(radioDir, "kotl_app.elf").isFile)
                assertTrue(File(radioDir, "ak820-pro-ch582f.bin").isFile)
                assertTrue("tier1_verified: true" in radioEv, radioEv)
                assertTrue("bootloader_verified: true" in radioEv, radioEv)
            }
        }
    }

    @Test
    fun adversarialReviewRegressionsCoverDisjointAllowlistsReverseImpliesMultiTargetKmpAndImplicitProfileSafety() {
        // C1 & C2 & H4 & L3: Disjoint allowlist NEVER fails open, deny(recursion) blocks despite tailrec implies,
        // deny(baseline.int) fails at config time, profile("..") fails, child memory=false widening fails!
        KotlTestKitSupport.withTempWorkspace("kotl-review-reg") { root ->
            File(root, "settings.gradle.kts").writeText("rootProject.name = \"reg-app\"\n", Charsets.UTF_8)
            val buildFile = File(root, "build.gradle.kts")

            // C2: Cannot deny baseline feature
            buildFile.writeText(
                """
                plugins { id("com.isycat.kotl") }
                kotl { features { deny("baseline.int") } }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            assertTrue("Cannot deny baseline" in KotlTestKitSupport.runFailure(root, "printKotlPolicy").output)

            // H4: profile("..") rejected at config time
            buildFile.writeText(
                """
                plugins { id("com.isycat.kotl") }
                kotl { profile("..") {} }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            assertTrue("Invalid Kotl profile name" in KotlTestKitSupport.runFailure(root, "printKotlPolicy").output)

            // L3: Child disabling parent XMM memory requirement rejected at config time
            buildFile.writeText(
                """
                plugins { id("com.isycat.kotl") }
                kotl {
                    memory { requireExplicitReclaim.set(true) }
                    profile("sandbox-v1") { memory { requireExplicitReclaim.set(false) } }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            assertTrue("Policy widening violation" in KotlTestKitSupport.runFailure(root, "printKotlPolicy").output)

            // C1 + C2: Disjoint allowlist ("types.uint" intersect "types.long" == emptySet) MUST block types.double (never fail open!)
            // AND recursion.set(false) MUST block recursive function despite calls.tailrec -> calls.recursion implies edge!
            buildFile.writeText(
                """
                plugins { id("com.isycat.kotl") }
                group = "com.example"
                version = "1.0.0"
                kotl {
                    features {
                        allow("types.uint")
                    }
                    profile("disjoint") {
                        baseProfile.set("sandbox-v1")
                        features {
                            allow("types.long")
                        }
                    }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            val src = KotlTestKitSupport.writeKotlinFile(
                root,
                "src/main/kotlin/p/Test.kt",
                "package p\nfun f(x: Double): Double = x + 1.0\n",
            )
            val disjointFail = KotlTestKitSupport.runFailure(root, "checkKotlDisjoint")
            assertTrue("types.double" in disjointFail.output, disjointFail.output)

            // C2: recursion.set(false) must reject recursion even when calls.tailrec is in base profile!
            buildFile.writeText(
                """
                plugins { id("com.isycat.kotl") }
                group = "com.example"
                version = "1.0.0"
                kotl {
                    profile("norec") {
                        baseProfile.set("sandbox-v1")
                        features {
                            recursion.set(false)
                        }
                    }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            src.writeText("package p\nfun fact(n: Int): Int = if (n <= 1) 1 else n * fact(n - 1)\n", Charsets.UTF_8)
            val recFail = KotlTestKitSupport.runFailure(root, "checkKotlNorec")
            assertTrue("calls.recursion" in recFail.output, recFail.output)
        }

        // H1: Multi-target KMP GMM with BOTH metadataSourcesElements (kotlin-metadata) AND jvmSourcesElements (java-runtime)
        // MUST select commonMain (NOT fall back to jvmMain due to AmbiguousVariantSelectionException)!
        KotlTestKitSupport.withTempWorkspace("kotl-multitarget-kmp") { root ->
            val repo = File(root, "repo").apply { mkdirs() }
            val modDir = File(repo, "com/example/multikmp/1.0.0").apply { mkdirs() }
            val metaJson = """{"projectStructure":{"sourceSets":[{"name":"commonMain","dependsOn":[]},{"name":"jvmMain","dependsOn":["commonMain"]}]}}"""
            val commonSourcesZip = KotlTestKitSupport.writeZipBytes(
                listOf(
                    "META-INF/kotlin-project-structure-metadata.json" to metaJson.toByteArray(Charsets.UTF_8),
                    "commonMain/mk/Api.kt" to "package mk\nfun answer(): Int = 42\n".toByteArray(Charsets.UTF_8),
                )
            )
            val jvmSourcesZip = KotlTestKitSupport.writeZipBytes(
                listOf("mk/Api.kt" to "package mk\nfun answer(): Int = java.io.File(\"/bad\").name.length\n".toByteArray(Charsets.UTF_8))
            )
            val emptyJar = KotlTestKitSupport.writeZipBytes(listOf("META-INF/MANIFEST.MF" to "Manifest-Version: 1.0\n".toByteArray()))
            File(modDir, "multikmp-1.0.0.jar").writeBytes(emptyJar)
            File(modDir, "multikmp-1.0.0-common-sources.jar").writeBytes(commonSourcesZip)
            File(modDir, "multikmp-1.0.0-jvm-sources.jar").writeBytes(jvmSourcesZip)
            File(modDir, "multikmp-1.0.0.pom").writeText(
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <!-- do_not_remove: published-with-gradle-metadata -->
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>multikmp</artifactId>
                  <version>1.0.0</version>
                </project>
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            File(modDir, "multikmp-1.0.0.module").writeText(
                """
                {
                  "formatVersion": "1.1",
                  "component": { "group": "com.example", "module": "multikmp", "version": "1.0.0" },
                  "variants": [
                    {
                      "name": "metadataApiElements",
                      "attributes": { "org.gradle.category": "library", "org.gradle.usage": "kotlin-metadata" },
                      "files": [{ "name": "multikmp-1.0.0.jar", "url": "multikmp-1.0.0.jar", "size": ${emptyJar.size} }]
                    },
                    {
                      "name": "jvmRuntimeElements",
                      "attributes": { "org.gradle.category": "library", "org.gradle.usage": "java-runtime" },
                      "files": [{ "name": "multikmp-1.0.0.jar", "url": "multikmp-1.0.0.jar", "size": ${emptyJar.size} }]
                    },
                    {
                      "name": "metadataSourcesElements",
                      "attributes": { "org.gradle.category": "documentation", "org.gradle.dependency.bundling": "external", "org.gradle.docstype": "sources", "org.gradle.usage": "kotlin-metadata" },
                      "files": [{ "name": "multikmp-1.0.0-common-sources.jar", "url": "multikmp-1.0.0-common-sources.jar", "size": ${commonSourcesZip.size} }]
                    },
                    {
                      "name": "jvmSourcesElements",
                      "attributes": { "org.gradle.category": "documentation", "org.gradle.dependency.bundling": "external", "org.gradle.docstype": "sources", "org.gradle.usage": "java-runtime" },
                      "files": [{ "name": "multikmp-1.0.0-jvm-sources.jar", "url": "multikmp-1.0.0-jvm-sources.jar", "size": ${jvmSourcesZip.size} }]
                    }
                  ]
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            File(root, "settings.gradle.kts").writeText("rootProject.name = \"multi-kmp-app\"\n", Charsets.UTF_8)
            File(root, "build.gradle.kts").writeText(
                """
                plugins { id("com.isycat.kotl.application") }
                repositories { maven { url = uri("${KotlTestKitSupport.repoUriLiteral(repo)}") } }
                dependencies { implementation("com.example:multikmp:1.0.0") }
                kotl { profile("sandbox-v1") { entryExpression.set("mk.answer()") } }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            KotlTestKitSupport.writeKotlinFile(root, "src/main/kotlin/app/A.kt", "package app\nfun ok() = 1\n")

            val res = KotlTestKitSupport.runSuccess(root, "checkKotlSandboxV1", "--configuration-cache")
            assertEquals(TaskOutcome.SUCCESS, res.task(":checkKotlSandboxV1")?.outcome)
            val prov = File(root, "build/kotl/checks/sandbox-v1/provenance-lock.yaml").readText(Charsets.UTF_8)
            assertTrue("gradle-artifact-view-kmp-common-sources" in prov, prov)
            assertTrue("commonMain" in prov, prov)
        }

        // C3: Kotlin/JVM library applying com.isycat.kotl WITHOUT explicit profile(...) and WITHOUT :interpreter
        // MUST compile & jar cleanly without auto-wiring KotlSandboxV1Modules.kt!
        KotlTestKitSupport.withTempWorkspace("kotl-implicit-profile-lib") { root ->
            File(root, "settings.gradle.kts").writeText(
                """
                pluginManagement { repositories { gradlePluginPortal(); mavenCentral() } }
                rootProject.name = "plain-jvm-lib"
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            File(root, "build.gradle.kts").writeText(
                """
                plugins {
                    kotlin("jvm") version "2.4.21"
                    id("com.isycat.kotl")
                }
                repositories { mavenCentral() }
                kotl {
                    compatibility {
                        common()
                    }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            KotlTestKitSupport.writeKotlinFile(root, "src/main/kotlin/lib/Pure.kt", "package lib\nfun add(a: Int, b: Int) = a + b\n")

            val jarRes = KotlTestKitSupport.runSuccess(root, "jar", "--configuration-cache")
            assertEquals(TaskOutcome.SUCCESS, jarRes.task(":compileKotlin")?.outcome)
            assertEquals(null, jarRes.task(":generateKotlBundleSandboxV1"))
        }
    }
}
