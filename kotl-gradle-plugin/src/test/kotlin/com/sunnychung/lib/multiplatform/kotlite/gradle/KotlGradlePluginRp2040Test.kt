package com.sunnychung.lib.multiplatform.kotlite.gradle

import com.sunnychung.lib.multiplatform.kotlite.sourceindex.ManifestHashes
import org.gradle.testkit.runner.TaskOutcome
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Phase 8 Gradle TestKit qualification suite for `:kotl-gradle-plugin` RP2040 support:
 * 1. Verifies normal `check`, `build`, `publishToMavenLocal`, and `buildKotlRp2040` NEVER
 *    schedule or execute `flashKotlPico` or write into a configured BOOTSEL volume.
 * 2. Verifies clean locked/digest-pinned `:buildKotlRp2040` and a second `--offline` clean
 *    build in a separate directory produce byte-identical RP2040 C/header/YAML artifacts,
 *    enforce strict LF-only YAML 1.2 framing (`2e 2e 2e 0a`), prune unused JVM-only library
 *    code, and invalidate fingerprints on source edits.
 * 3. Verifies explicit `:flashKotlPico` BOOTSEL volume (`INFO_UF2.TXT`), UF2 magic, `dryRun`,
 *    and exact byte-parity flashing behavior.
 */
class KotlGradlePluginRp2040Test {

    private fun createValidRp2040Uf2Bytes(): ByteArray {
        val block = ByteArray(512)
        val buf = ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0, 0x0A324655) // UF2 magicStart0 ("UF2\n")
        buf.putInt(4, 0x9E5D5157.toInt()) // UF2 magicStart1
        buf.putInt(8, 0x00002000) // flags: familyID present
        buf.putInt(12, 0x10000000) // RP2040 XIP flash start
        buf.putInt(16, 256) // payload size
        buf.putInt(20, 0) // blockNo
        buf.putInt(24, 1) // numBlocks
        buf.putInt(28, 0xE48BFF56.toInt()) // RP2040 UF2 family ID
        for (i in 0 until 256) {
            block[32 + i] = ((i * 7 + 3) and 0xFF).toByte()
        }
        buf.putInt(508, 0x0AB16F30) // UF2 magicEnd
        return block
    }

    private fun assertStrictYaml12File(file: File) {
        assertTrue(file.isFile, "Expected YAML file at ${file.path}")
        val bytes = file.readBytes()
        val text = bytes.toString(Charsets.UTF_8)
        assertTrue(text.startsWith("---\n"), "YAML file '${file.name}' must start with '---\\n'")
        assertFalse(bytes.any { it == '\r'.code.toByte() }, "YAML file '${file.name}' must be LF-only (no CR)")
        assertTrue(bytes.size >= 4, "YAML file '${file.name}' too short")
        assertContentEquals(
            byteArrayOf(0x2E, 0x2E, 0x2E, 0x0A),
            bytes.copyOfRange(bytes.size - 4, bytes.size),
            "YAML file '${file.name}' must end with exact bytes 2e 2e 2e 0a",
        )
    }

    private fun extractYamlScalar(yamlText: String, key: String): String {
        val prefix = "$key:"
        val line = yamlText.lineSequence().firstOrNull { it.startsWith(prefix) }
        assertNotNull(line, "Expected key '$key' in YAML:\n$yamlText")
        return line.removePrefix(prefix).trim().removeSurrounding("\"")
    }

    @Test
    fun normalBuildCheckAndPublishNeverScheduleOrExecuteFlashKotlPico() {
        KotlTestKitSupport.withTempWorkspace("kotl-rp2040-no-auto-flash") { root ->
            val mockBootselDir = File(root, "mock-bootsel").apply { mkdirs() }
            File(mockBootselDir, "INFO_UF2.TXT").writeText(
                "UF2 Bootloader v3.0\nModel: Raspberry Pi RP2\nBoard-ID: RPI-RP2\n",
                Charsets.UTF_8,
            )
            val prebuiltUf2 = File(root, "prebuilt/kotl_app.uf2").apply {
                parentFile.mkdirs()
                writeBytes(createValidRp2040Uf2Bytes())
            }
            val localM2 = File(root, "local-m2").apply { mkdirs() }

            val appDir = File(root, "pico-app").apply { mkdirs() }
            File(appDir, "settings.gradle.kts").writeText("rootProject.name = \"pico-app\"\n", Charsets.UTF_8)
            val uf2Path = prebuiltUf2.absolutePath.replace("\\", "/")
            val mountPath = mockBootselDir.absolutePath.replace("\\", "/")
            File(appDir, "build.gradle.kts").writeText(
                """
                plugins {
                    `java-library`
                    `maven-publish`
                    id("com.isycat.kotl")
                }
                group = "com.example"
                version = "1.0.0"
                kotl {
                    embedded {
                        rp2040 {
                            entryFunction.set("main")
                            evidenceScope.set("whole-image-strict")
                            uf2File.set(file("$uf2Path"))
                            mountDirectory.set(file("$mountPath"))
                            dryRun.set(false)
                        }
                    }
                }
                publishing {
                    publications {
                        create<MavenPublication>("maven") {
                            from(components["java"])
                        }
                    }
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )
            KotlTestKitSupport.writeKotlinFile(
                appDir,
                "src/main/kotlin/app/Main.kt",
                """
                package app

                fun main() {
                    gpioInit(25, true)
                    gpioSet(25, readAdc() > 2048)
                    sleepMs(50)
                }
                """.trimIndent() + "\n",
            )

            val checkRes = KotlTestKitSupport.runSuccess(appDir, "check", "--configuration-cache")
            assertNull(checkRes.task(":flashKotlPico"), "'check' must never schedule flashKotlPico")

            val buildRes = KotlTestKitSupport.runSuccess(appDir, "build", "--configuration-cache")
            assertNull(buildRes.task(":flashKotlPico"), "'build' must never schedule flashKotlPico")

            val pubRes = KotlTestKitSupport.runSuccess(
                appDir,
                "publishToMavenLocal",
                "-Dmaven.repo.local=${localM2.absolutePath}",
                "--configuration-cache",
            )
            assertNull(pubRes.task(":flashKotlPico"), "'publishToMavenLocal' must never schedule flashKotlPico")

            val rp2040Res = KotlTestKitSupport.runSuccess(appDir, "buildKotlRp2040", "--configuration-cache")
            assertEquals(TaskOutcome.SUCCESS, rp2040Res.task(":buildKotlRp2040")?.outcome)
            assertNull(rp2040Res.task(":flashKotlPico"), "'buildKotlRp2040' must never schedule flashKotlPico")

            val bootselEntries = mockBootselDir.listFiles()?.map { it.name }?.sorted().orEmpty()
            assertEquals(
                listOf("INFO_UF2.TXT"),
                bootselEntries,
                "Normal lifecycle, publish, and buildKotlRp2040 must copy zero UF2 files into BOOTSEL volume",
            )
            assertFalse(
                File(appDir, "build/kotl/rp2040-flash/flash-receipt.yaml").exists(),
                "No flash receipt should be created unless flashKotlPico is explicitly invoked",
            )
        }
    }

    @Test
    fun cleanLockedBuildAndSecondOfflineBuildProduceByteIdenticalRp2040Artifacts() {
        KotlTestKitSupport.withTempWorkspace("kotl-rp2040-repro") { root ->
            val repo = File(root, "repo").apply { mkdirs() }
            val sensorSourcesBytes = KotlTestKitSupport.writeZipBytes(
                listOf(
                    "sensor/SensorStats.kt" to """
                        package sensor

                        fun countAbove(samples: IntArray, threshold: Int): Int =
                            samples.asSequence().filter { it > threshold }.take(8).count()

                        fun dumpToDisk(file: java.io.File) {
                            file.writeText("x")
                        }
                    """.trimIndent().plus("\n").toByteArray(Charsets.UTF_8),
                )
            )
            val sensorSha256 = ManifestHashes.sha256Hex(sensorSourcesBytes)
            KotlTestKitSupport.publishMavenModule(
                repoDir = repo,
                group = "com.example",
                artifact = "sensor",
                version = "1.0.0",
                sourcesZipBytes = sensorSourcesBytes,
            )

            val mainKotlinV1 = """
                package app

                import sensor.countAbove

                fun main() {
                    val samples = IntArray(64)
                    while (true) {
                        for (i in 0 until samples.size) samples[i] = readAdc()
                        writeLed(countAbove(samples, 2048) >= 4)
                    }
                }
            """.trimIndent() + "\n"

            fun setupSensorApp(projectDir: File) {
                projectDir.mkdirs()
                File(projectDir, "settings.gradle.kts").writeText(
                    "rootProject.name = \"rp2040-sensor-app\"\n",
                    Charsets.UTF_8,
                )
                File(projectDir, "build.gradle.kts").writeText(
                    """
                    plugins {
                        id("com.isycat.kotl")
                    }
                    group = "com.example"
                    version = "1.0.0"
                    repositories {
                        maven {
                            url = uri("${KotlTestKitSupport.repoUriLiteral(repo)}")
                        }
                    }
                    dependencies {
                        kotlImplementation("com.example:sensor:1.0.0")
                    }
                    kotl {
                        sourceVerification {
                            requireLockOrDigests.set(true)
                            trustDigest("com.example:sensor:1.0.0", "$sensorSha256")
                        }
                        embedded {
                            rp2040 {
                                entryFunction.set("main")
                                evidenceScope.set("whole-image-strict")
                            }
                        }
                    }
                    """.trimIndent() + "\n",
                    Charsets.UTF_8,
                )
                KotlTestKitSupport.writeKotlinFile(projectDir, "src/main/kotlin/app/Main.kt", mainKotlinV1)
            }

            val project1 = File(root, "clean-build-one")
            val project2 = File(root, "clean-build-two-offline")
            setupSensorApp(project1)
            setupSensorApp(project2)

            val run1 = KotlTestKitSupport.runSuccess(project1, ":buildKotlRp2040", "--configuration-cache")
            assertEquals(TaskOutcome.SUCCESS, run1.task(":buildKotlRp2040")?.outcome)

            val run2 = KotlTestKitSupport.runSuccess(project2, ":buildKotlRp2040", "--offline", "--configuration-cache")
            assertEquals(TaskOutcome.SUCCESS, run2.task(":buildKotlRp2040")?.outcome)

            val out1 = File(project1, "build/kotl/rp2040")
            val out2 = File(project2, "build/kotl/rp2040")

            val expectedIdentical = listOf(
                "kotl_app.c",
                "kotl_app.h",
                "storage-report.yaml",
                "rp2040-qualification-evidence.yaml",
            )
            for (name in expectedIdentical) {
                val f1 = File(out1, name)
                val f2 = File(out2, name)
                assertTrue(f1.isFile, "Missing build 1 artifact: $name")
                assertTrue(f2.isFile, "Missing build 2 artifact: $name")
                assertContentEquals(
                    f1.readBytes(),
                    f2.readBytes(),
                    "Artifact '$name' must be byte-for-byte identical between clean online and offline builds",
                )
            }

            val yamlFiles1 = out1.listFiles()?.filter { it.isFile && it.name.endsWith(".yaml") }.orEmpty()
            assertTrue(yamlFiles1.isNotEmpty(), "Expected YAML artifacts in ${out1.path}")
            for (yf in yamlFiles1) {
                assertStrictYaml12File(yf)
            }
            val yamlFiles2 = out2.listFiles()?.filter { it.isFile && it.name.endsWith(".yaml") }.orEmpty()
            for (yf in yamlFiles2) {
                assertStrictYaml12File(yf)
            }

            val emittedC = File(out1, "kotl_app.c").readText(Charsets.UTF_8)
            assertFalse("dumpToDisk" in emittedC, "Unused JVM-only dumpToDisk must be excluded from emitted C")
            assertFalse("malloc" in emittedC, "Emitted RP2040 C must never call malloc")

            val evidence1Text = File(out1, "rp2040-qualification-evidence.yaml").readText(Charsets.UTF_8)
            assertEquals("rp2040-pico", extractYamlScalar(evidence1Text, "board_id"))
            assertEquals("whole-image-strict", extractYamlScalar(evidence1Text, "evidence_scope"))
            val irSha1 = extractYamlScalar(evidence1Text, "ir_sha256")
            val planSha1 = extractYamlScalar(evidence1Text, "storage_plan_sha256")
            assertEquals(64, irSha1.length)
            assertEquals(64, planSha1.length)
            assertEquals(64, extractYamlScalar(evidence1Text, "profile_sha256").length)
            assertEquals(64, extractYamlScalar(evidence1Text, "contracts_sha256").length)
            assertEquals(64, extractYamlScalar(evidence1Text, "compiler_flags_sha256").length)
            assertEquals("locked-or-digest-pinned", extractYamlScalar(evidence1Text, "dependency_pinning_policy"))
            assertEquals("true", extractYamlScalar(evidence1Text, "tier1_verified"))
            assertTrue(File(out1, "post-link-report.yaml").isFile, "Expected post-link-report.yaml when Tier 1 is verified")
            assertTrue(evidence1Text.contains("tier2_status:"), evidence1Text)

            // Modifying Main.kt MUST invalidate and change both ir_sha256 and storage_plan_sha256!
            KotlTestKitSupport.writeKotlinFile(
                project1,
                "src/main/kotlin/app/Main.kt",
                """
                package app

                import sensor.countAbove

                fun main() {
                    val samples = IntArray(32)
                    while (true) {
                        for (i in 0 until samples.size) samples[i] = readAdc()
                        writeLed(countAbove(samples, 1024) >= 2)
                    }
                }
                """.trimIndent() + "\n",
            )
            val run3 = KotlTestKitSupport.runSuccess(project1, ":buildKotlRp2040", "--offline", "--configuration-cache")
            assertEquals(TaskOutcome.SUCCESS, run3.task(":buildKotlRp2040")?.outcome)

            val evidence3File = File(out1, "rp2040-qualification-evidence.yaml")
            assertStrictYaml12File(evidence3File)
            val evidence3Text = evidence3File.readText(Charsets.UTF_8)
            val irSha3 = extractYamlScalar(evidence3Text, "ir_sha256")
            val planSha3 = extractYamlScalar(evidence3Text, "storage_plan_sha256")
            assertNotEquals(irSha1, irSha3, "Editing Main.kt must change ir_sha256")
            assertNotEquals(planSha1, planSha3, "Editing Main.kt must change storage_plan_sha256")
        }
    }

    @Test
    fun explicitFlashKotlPicoValidatesBootselVolumeUf2MagicAndDryRun() {
        KotlTestKitSupport.withTempWorkspace("kotl-rp2040-flash") { root ->
            val appDir = File(root, "app").apply { mkdirs() }
            File(appDir, "settings.gradle.kts").writeText("rootProject.name = \"flash-test\"\n", Charsets.UTF_8)

            val unverifiedDir = File(root, "unverified-dir").apply { mkdirs() }
            val wrongBoardDir = File(root, "wrong-board-dir").apply { mkdirs() }
            File(wrongBoardDir, "INFO_UF2.TXT").writeText("Board-ID: OTHER-MCU\n", Charsets.UTF_8)

            val bootselDir = File(root, "bootsel-rp2040").apply { mkdirs() }
            File(bootselDir, "INFO_UF2.TXT").writeText(
                "UF2 Bootloader v3.0\nModel: Raspberry Pi RP2040\nBoard-ID: RPI-RP2\n",
                Charsets.UTF_8,
            )

            val badUf2 = File(root, "artifacts/not_a_uf2.uf2").apply {
                parentFile.mkdirs()
                writeBytes(ByteArray(512) { 0x42 })
            }
            val validUf2Bytes = createValidRp2040Uf2Bytes()
            val validUf2Sha256 = ManifestHashes.sha256Hex(validUf2Bytes)
            val validUf2 = File(root, "artifacts/kotl_app.uf2").apply {
                parentFile.mkdirs()
                writeBytes(validUf2Bytes)
            }

            fun writeFlashConfig(uf2: File, mount: File, dryRun: Boolean) {
                val uf2Path = uf2.absolutePath.replace("\\", "/")
                val mountPath = mount.absolutePath.replace("\\", "/")
                File(appDir, "build.gradle.kts").writeText(
                    """
                    plugins {
                        id("com.isycat.kotl")
                    }
                    group = "com.example"
                    version = "1.0.0"
                    kotl {
                        embedded {
                            rp2040 {
                                uf2File.set(file("$uf2Path"))
                                mountDirectory.set(file("$mountPath"))
                                dryRun.set($dryRun)
                            }
                        }
                    }
                    """.trimIndent() + "\n",
                    Charsets.UTF_8,
                )
            }

            // 1. Rejects directory missing INFO_UF2.TXT
            writeFlashConfig(uf2 = validUf2, mount = unverifiedDir, dryRun = false)
            val missingInfoFail = KotlTestKitSupport.runFailure(appDir, ":flashKotlPico")
            assertTrue(missingInfoFail.output.contains("INFO_UF2.TXT"), missingInfoFail.output)
            assertFalse(File(unverifiedDir, validUf2.name).exists(), "Must not copy UF2 to directory without INFO_UF2.TXT")

            // 2. Rejects INFO_UF2.TXT that does not identify RP2040 / RPI-RP2
            writeFlashConfig(uf2 = validUf2, mount = wrongBoardDir, dryRun = false)
            val wrongBoardFail = KotlTestKitSupport.runFailure(appDir, ":flashKotlPico")
            assertTrue(
                wrongBoardFail.output.contains("RP2040") || wrongBoardFail.output.contains("RPI-RP2"),
                wrongBoardFail.output,
            )
            assertFalse(File(wrongBoardDir, validUf2.name).exists(), "Must not copy UF2 to non-RP2040 volume")

            // 3. Rejects non-UF2 file (invalid magic bytes), bad magicEnd, wrong MCU family ID, and unsafe filenames!
            writeFlashConfig(uf2 = badUf2, mount = bootselDir, dryRun = false)
            val badMagicFail = KotlTestKitSupport.runFailure(appDir, ":flashKotlPico")
            assertTrue(
                badMagicFail.output.contains("UF2") || badMagicFail.output.contains("magic"),
                badMagicFail.output,
            )
            assertFalse(File(bootselDir, badUf2.name).exists(), "Must not copy invalid UF2 into BOOTSEL volume")

            // C2: Rejects UF2 with corrupted magicEnd (0x0AB16F30)
            val badEndBytes = createValidRp2040Uf2Bytes().also {
                ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(508, 0xDEADBEEF.toInt())
            }
            val badEndUf2 = File(root, "artifacts/bad_end.uf2").apply { writeBytes(badEndBytes) }
            writeFlashConfig(uf2 = badEndUf2, mount = bootselDir, dryRun = false)
            val badEndFail = KotlTestKitSupport.runFailure(appDir, ":flashKotlPico")
            assertTrue(badEndFail.output.contains("magic"), badEndFail.output)
            assertFalse(File(bootselDir, badEndUf2.name).exists())

            // C2: Rejects wrong-MCU familyID (e.g. ESP32-S3 instead of RP2040 0xE48BFF56)
            val wrongMcuBytes = createValidRp2040Uf2Bytes().also {
                ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(28, 0xC47E5767.toInt())
            }
            val wrongMcuUf2 = File(root, "artifacts/wrong_mcu.uf2").apply { writeBytes(wrongMcuBytes) }
            writeFlashConfig(uf2 = wrongMcuUf2, mount = bootselDir, dryRun = false)
            val wrongMcuFail = KotlTestKitSupport.runFailure(appDir, ":flashKotlPico")
            assertTrue(wrongMcuFail.output.contains("wrong-MCU") || wrongMcuFail.output.contains("familyID"), wrongMcuFail.output)
            assertFalse(File(bootselDir, wrongMcuUf2.name).exists())

            // C2: Rejects non-.uf2 filename (e.g. INFO_UF2.TXT overwrite attempt)
            val spoofNameUf2 = File(root, "artifacts/INFO_UF2.TXT").apply { writeBytes(validUf2Bytes) }
            writeFlashConfig(uf2 = spoofNameUf2, mount = bootselDir, dryRun = false)
            val spoofNameFail = KotlTestKitSupport.runFailure(appDir, ":flashKotlPico")
            assertTrue(spoofNameFail.output.contains("unsafe UF2 filename"), spoofNameFail.output)

            // L3: Missing UF2 produces clear actionable Tier 2 guidance message
            val missingUf2 = File(root, "artifacts/does_not_exist.uf2")
            writeFlashConfig(uf2 = missingUf2, mount = bootselDir, dryRun = false)
            val missingUf2Fail = KotlTestKitSupport.runFailure(appDir, ":flashKotlPico")
            assertTrue(missingUf2Fail.output.contains("Tier 2 Pico SDK UF2"), missingUf2Fail.output)

            // 4. Succeeds in dryRun = true WITHOUT copying UF2 into BOOTSEL dir
            writeFlashConfig(uf2 = validUf2, mount = bootselDir, dryRun = true)
            val dryRunRes = KotlTestKitSupport.runSuccess(appDir, ":flashKotlPico", "--configuration-cache")
            assertEquals(TaskOutcome.SUCCESS, dryRunRes.task(":flashKotlPico")?.outcome)
            assertFalse(
                File(bootselDir, validUf2.name).exists(),
                "dryRun = true must NOT copy UF2 into BOOTSEL directory",
            )
            val receiptFile = File(appDir, "build/kotl/rp2040-flash/flash-receipt.yaml")
            assertStrictYaml12File(receiptFile)
            val dryReceipt = receiptFile.readText(Charsets.UTF_8)
            assertEquals("dry-run-validated", extractYamlScalar(dryReceipt, "action"))
            assertEquals("true", extractYamlScalar(dryReceipt, "dry_run"))
            assertEquals(validUf2Sha256, extractYamlScalar(dryReceipt, "uf2_sha256"))

            // 5. Succeeds with dryRun = false, copying valid UF2 with exact byte parity
            writeFlashConfig(uf2 = validUf2, mount = bootselDir, dryRun = false)
            val flashRes = KotlTestKitSupport.runSuccess(appDir, ":flashKotlPico", "--configuration-cache")
            assertEquals(TaskOutcome.SUCCESS, flashRes.task(":flashKotlPico")?.outcome)
            val flashedFile = File(bootselDir, validUf2.name)
            assertTrue(flashedFile.isFile, "Expected UF2 to be copied into BOOTSEL directory")
            assertContentEquals(
                validUf2Bytes,
                flashedFile.readBytes(),
                "Flashed UF2 bytes must match source UF2 byte-for-byte",
            )
            assertStrictYaml12File(receiptFile)
            val flashReceipt = receiptFile.readText(Charsets.UTF_8)
            assertEquals("flashed", extractYamlScalar(flashReceipt, "action"))
            assertEquals("false", extractYamlScalar(flashReceipt, "dry_run"))
            assertEquals(validUf2Sha256, extractYamlScalar(flashReceipt, "uf2_sha256"))
        }
    }
}
