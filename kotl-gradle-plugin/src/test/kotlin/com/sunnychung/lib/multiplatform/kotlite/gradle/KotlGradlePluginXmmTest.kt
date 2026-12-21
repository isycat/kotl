package com.sunnychung.lib.multiplatform.kotlite.gradle

import com.sunnychung.lib.multiplatform.kotlite.sourceindex.MANIFEST_FORMAT_VERSION_V2
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.ManifestHashes
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.ManifestValidator
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * End-to-end Gradle TestKit verification for the Extreme Memory Management (XMM) addendum:
 * - `kotl { profile("...") { memory { ... } } }` enforcement on `checkKotl<Profile>`
 * - `kotl { embedded { memory { ... } } }` enforcement on `buildKotlRp2040` and `printKotlPolicy`
 * - Automatic v2 manifest `memory:` metadata publication via `verifyKotlCompatibility` & `generateKotlMetadata`
 */
class KotlGradlePluginXmmTest {

    @Test
    fun profileMemoryPolicyEnforcesExplicitReclaimAndPassesWhenExplicitWithConfigurationCache() {
        KotlTestKitSupport.withTempWorkspace("kotl-xmm-profile") { root ->
            File(root, "settings.gradle.kts").writeText("rootProject.name = \"xmm-app\"\n", Charsets.UTF_8)
            File(root, "build.gradle.kts").writeText(
                """
                plugins {
                    id("com.isycat.kotl")
                }
                group = "com.example"
                version = "1.0.0"
                kotl {
                    profile("sandbox-v1") {
                        memory {
                            requireExplicitReclaim = true
                        }
                    }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )

            val srcFile = File(root, "src/main/kotlin/app/LoopAlloc.kt").apply { parentFile.mkdirs() }
            srcFile.writeText(
                """
                package app
                class Frame(val n: Int)
                fun process(): Int {
                    var sum = 0
                    var i = 0
                    while (i < 4) {
                        val f = Frame(i)
                        sum += f.n
                        i++
                    }
                    return sum
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )

            // 1. Implicit loop allocation must fail with KOTL-XMM-102
            val failed = GradleRunner.create()
                .withProjectDir(root)
                .withPluginClasspath()
                .withArguments("checkKotlSandboxV1", "--configuration-cache", "--stacktrace")
                .buildAndFail()
            assertTrue(
                "KOTL-XMM-102" in failed.output,
                "Expected KOTL-XMM-102 in Gradle failure output, got:\n${failed.output}",
            )

            // 2. Adding explicit reclaim { } must pass with configuration-cache reuse
            srcFile.writeText(
                """
                package app
                class Frame(val n: Int)
                fun process(): Int {
                    var sum = 0
                    var i = 0
                    while (i < 4) {
                        sum += reclaim {
                            val f = Frame(i)
                            f.n
                        }
                        i++
                    }
                    return sum
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            val passed = GradleRunner.create()
                .withProjectDir(root)
                .withPluginClasspath()
                .withArguments("checkKotlSandboxV1", "--configuration-cache")
                .build()
            assertEquals(TaskOutcome.SUCCESS, passed.task(":checkKotlSandboxV1")?.outcome)
        }
    }

    @Test
    fun embeddedMemoryDslEnforcesRp2040ExplicitReclaimAndPublishesV2MemoryMetadata() {
        KotlTestKitSupport.withTempWorkspace("kotl-xmm-embedded-pub") { root ->
            File(root, "settings.gradle.kts").writeText("rootProject.name = \"xmm-fw\"\n", Charsets.UTF_8)
            File(root, "build.gradle.kts").writeText(
                """
                plugins {
                    id("com.isycat.kotl")
                }
                group = "com.example"
                version = "2.0.0"
                kotl {
                    compatibility {
                        interpreter("sandbox-v1")
                    }
                    embedded {
                        memory {
                            requireExplicitReclaim = true
                            requireExplicitBorrow = false
                            requireExplicitSurrender = true
                        }
                        rp2040 {
                            requireTier1PostLink = false
                        }
                    }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )

            val srcFile = File(root, "src/main/kotlin/fw/App.kt").apply { parentFile.mkdirs() }
            srcFile.writeText(
                """
                package fw
                class Packet(var v: Int)
                fun normalize(packet: Packet) {
                    packet.v = packet.v + 1
                }
                fun main() {
                    var i = 0
                    while (i < 2) {
                        val scratch = IntArray(4)
                        scratch[0] = i
                        writeLed(scratch[0] > 0)
                        i++
                    }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )

            // 1. printKotlPolicy reflects configured XMM flags
            val policyRes = GradleRunner.create()
                .withProjectDir(root)
                .withPluginClasspath()
                .withArguments("printKotlPolicy", "--configuration-cache")
                .build()
            assertEquals(TaskOutcome.SUCCESS, policyRes.task(":printKotlPolicy")?.outcome)
            val policyYaml = File(root, "build/kotl/resolved-policy.yaml").readText(Charsets.UTF_8)
            assertTrue("require_explicit_reclaim: true" in policyYaml, policyYaml)
            assertTrue("require_explicit_borrow: false" in policyYaml, policyYaml)
            assertTrue("require_explicit_surrender: true" in policyYaml, policyYaml)

            // 2. buildKotlRp2040 must reject implicit loop IntArray allocation with KOTL-XMM-102
            val failedRp = GradleRunner.create()
                .withProjectDir(root)
                .withPluginClasspath()
                .withArguments("buildKotlRp2040", "--configuration-cache")
                .buildAndFail()
            assertTrue(
                "KOTL-XMM-102" in failedRp.output,
                "Expected KOTL-XMM-102 from buildKotlRp2040, got:\n${failedRp.output}",
            )

            // 3. Explicit reclaim { } passes buildKotlRp2040
            srcFile.writeText(
                """
                package fw
                class Packet(var v: Int)
                fun normalize(packet: Packet) {
                    packet.v = packet.v + 1
                }
                fun main() {
                    var i = 0
                    while (i < 2) {
                        val flag = reclaim {
                            val scratch = IntArray(4)
                            scratch[0] = i
                            scratch[0] > 0
                        }
                        writeLed(flag)
                        i++
                    }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            val passedRp = GradleRunner.create()
                .withProjectDir(root)
                .withPluginClasspath()
                .withArguments("buildKotlRp2040", "--configuration-cache")
                .build()
            assertEquals(TaskOutcome.SUCCESS, passedRp.task(":buildKotlRp2040")?.outcome)

            // 4. Publication metadata emits valid v2 manifest with automatically inferred memory effects!
            srcFile.writeText(
                """
                package fw
                class Packet(var v: Int)
                fun normalize(packet: Packet) {
                    packet.v = packet.v + 1
                }
                fun checksum(data: Packet): Int = data.v * 2
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            val pubRes = GradleRunner.create()
                .withProjectDir(root)
                .withPluginClasspath()
                .withArguments("generateKotlMetadata", "--configuration-cache")
                .build()
            assertEquals(TaskOutcome.SUCCESS, pubRes.task(":generateKotlMetadata")?.outcome)
            val metadataFile = File(root, "build/kotl/metadata/xmm-fw-2.0.0-kotl.yaml")
            assertTrue(metadataFile.isFile, "Expected generated kotl metadata at $metadataFile")
            val bytes = metadataFile.readBytes()
            val manifest = ManifestValidator.parseAndValidate(bytes)
            assertEquals(MANIFEST_FORMAT_VERSION_V2, manifest.format)
            val memory = assertNotNull(manifest.memory, "Expected v2 manifest memory metadata")
            val normEff = assertNotNull(memory.functions["fw.normalize(fw.Packet)"])
            assertEquals("write", normEff.parameters["packet"]?.access)
            assertEquals(false, normEff.parameters["packet"]?.retained)
            assertEquals(false, normEff.parameters["packet"]?.consumed)
            val chkEff = assertNotNull(memory.functions["fw.checksum(fw.Packet)"])
            assertEquals("read", chkEff.parameters["data"]?.access)
        }
    }

    @Test
    fun embeddedFeatureAndLimitGuardsEsp32ManifestVerificationAndPolicySnapshot() {
        // Regression tests for H5 & M2:
        // 1) printKotlPolicy includes per-target limits, features, per-target memory overrides, and configured profiles
        // 2) features { recursion = true } rejected fail-closed on RP2040
        // 3) Invalid ESP32 limits { stackBytes = 512L } rejected fail-closed
        // 4) BuildKotlEsp32Task verifies dependency manifest hints and rejects tampered manifests
        KotlTestKitSupport.withTempWorkspace("kotl-h5-m2-guards") { root ->
            val repo = File(root, "repo").apply { mkdirs() }
            val depCode = "package dep\nfun helper(): Int = 7\n"
            val depZip = KotlTestKitSupport.writeZipBytes(listOf("dep/Helper.kt" to depCode.toByteArray(Charsets.UTF_8)))
            val tamperedYaml = """
                ---
                format: 1
                registry: "core-1"
                producer:
                  compiler: "forged"
                  language: "kotl-1"
                component:
                  coordinates: "com.example:tampered-esp-dep:1.0.0"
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
                  - path: "dep/Helper.kt"
                    sha256: "${ManifestHashes.sha256Hex(depCode)}"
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
                artifact = "tampered-esp-dep",
                version = "1.0.0",
                sourcesZipBytes = depZip,
                kotlSidecarBytes = tamperedYaml.toByteArray(Charsets.UTF_8),
            )

            // 1. Policy snapshot & RP2040 features.recursion = true guard
            val proj1 = File(root, "proj-policy-and-features").apply { mkdirs() }
            File(proj1, "settings.gradle.kts").writeText("rootProject.name = \"policy-app\"\n", Charsets.UTF_8)
            val buildFile1 = File(proj1, "build.gradle.kts")
            buildFile1.writeText(
                """
                plugins {
                    id("com.isycat.kotl")
                }
                group = "com.example"
                version = "1.0.0"
                kotl {
                    profile("sandbox-v1") {
                        memory {
                            requireExplicitBorrow = true
                        }
                    }
                    embedded {
                        rp2040 {
                            requireTier1PostLink = false
                            limits {
                                stackBytes = 4096L
                                applicationRamBytes = 131072L
                            }
                            features {
                                recursion = false
                                exceptions = false
                                floatingPoint = false
                            }
                            memory {
                                requireExplicitReclaim = true
                            }
                        }
                        esp32c3 {
                            requireTier1PostLink = false
                            limits {
                                stackBytes = 4096L
                            }
                        }
                    }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            KotlTestKitSupport.writeKotlinFile(
                proj1,
                "src/main/kotlin/app/Main.kt",
                "package app\nfun main() { }\n",
            )

            val policyRes = KotlTestKitSupport.runSuccess(proj1, "printKotlPolicy", "--configuration-cache")
            assertEquals(TaskOutcome.SUCCESS, policyRes.task(":printKotlPolicy")?.outcome)
            val policyText = File(proj1, "build/kotl/resolved-policy.yaml").readText(Charsets.UTF_8)
            assertTrue("profiles:" in policyText, policyText)
            assertTrue("sandbox-v1:" in policyText, policyText)
            assertTrue("limits:" in policyText, policyText)
            assertTrue("stack_bytes: 4096" in policyText, policyText)
            assertTrue("application_ram_bytes: 131072" in policyText, policyText)
            assertTrue("features:" in policyText, policyText)
            assertTrue("recursion: false" in policyText, policyText)
            assertTrue("exceptions: false" in policyText, policyText)
            assertTrue("floating_point: false" in policyText, policyText)

            // 2. Enabling features.recursion = true on RP2040 fails closed
            buildFile1.writeText(
                """
                plugins {
                    id("com.isycat.kotl")
                }
                group = "com.example"
                version = "1.0.0"
                kotl {
                    embedded {
                        rp2040 {
                            requireTier1PostLink = false
                            features {
                                recursion = true
                            }
                        }
                    }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            val recFail = KotlTestKitSupport.runFailure(proj1, "buildKotlRp2040")
            assertTrue(
                "features.recursion = true" in recFail.output,
                "Expected fail-closed recursion feature error, got:\n${recFail.output}",
            )

            // 3. Invalid ESP32 limits { stackBytes = 512L } fails closed
            buildFile1.writeText(
                """
                plugins {
                    id("com.isycat.kotl")
                }
                group = "com.example"
                version = "1.0.0"
                kotl {
                    embedded {
                        esp32c3 {
                            requireTier1PostLink = false
                            limits {
                                stackBytes = 512L
                            }
                        }
                    }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            val espLimitFail = KotlTestKitSupport.runFailure(proj1, "buildKotlEsp32C3")
            assertTrue(
                "limits.stackBytes" in espLimitFail.output,
                "Expected fail-closed ESP32 stackBytes limit error, got:\n${espLimitFail.output}",
            )

            // 4. BuildKotlEsp32Task verifies manifest hints and rejects tampered sidecar manifest!
            val projEsp = File(root, "proj-esp-tampered").apply { mkdirs() }
            File(projEsp, "settings.gradle.kts").writeText("rootProject.name = \"esp-tampered\"\n", Charsets.UTF_8)
            File(projEsp, "build.gradle.kts").writeText(
                """
                plugins {
                    id("com.isycat.kotl")
                }
                group = "com.example"
                version = "1.0.0"
                repositories {
                    maven { url = uri("${KotlTestKitSupport.repoUriLiteral(repo)}") }
                }
                dependencies {
                    kotlImplementation("com.example:tampered-esp-dep:1.0.0")
                }
                kotl {
                    embedded {
                        esp32c3 {
                            requireTier1PostLink = false
                        }
                    }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            KotlTestKitSupport.writeKotlinFile(
                projEsp,
                "src/main/kotlin/app/Main.kt",
                "package app\nimport dep.helper\nfun main() { val v = helper(); if (v > 0) { } }\n",
            )
            val espTamperedFail = KotlTestKitSupport.runFailure(projEsp, "buildKotlEsp32C3")
            assertTrue(
                "MANIFEST_INTEGRITY_FAILURE" in espTamperedFail.output,
                "Expected BuildKotlEsp32Task to reject tampered manifest with MANIFEST_INTEGRITY_FAILURE, got:\n${espTamperedFail.output}",
            )
        }
    }
}
