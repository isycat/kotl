package com.sunnychung.lib.multiplatform.kotlite.gradle

import com.sunnychung.lib.multiplatform.kotlite.sourceindex.MANIFEST_FORMAT_VERSION_V2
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
}
