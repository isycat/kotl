package com.sunnychung.lib.multiplatform.kotlite.board.mcus

import com.sunnychung.lib.multiplatform.kotlite.board.pico.ThumbV6mElfAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.DiscoveredToolchains
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.ToolchainDiscovery
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class KeyboardMcuQualificationTest {

    private val toolchains: DiscoveredToolchains by lazy { ToolchainDiscovery.discover() }

    private fun assertStrictYaml12(yaml: String, label: String) {
        val bytes = yaml.toByteArray(StandardCharsets.UTF_8)
        assertTrue(yaml.startsWith("---\n"), "$label must start with '---\\n'")
        assertFalse(bytes.any { it == '\r'.code.toByte() }, "$label must be LF-only (no CR)")
        val tail = bytes.takeLast(4).map { it.toInt() and 0xFF }
        assertEquals(listOf(0x2e, 0x2e, 0x2e, 0x0a), tail, "$label must end with exact bytes 2e 2e 2e 0a")
    }

    private fun repoRoot(): Path {
        var cur = Paths.get("").toAbsolutePath().normalize()
        while (cur.parent != null && !Files.isRegularFile(cur.resolve("settings.gradle.kts"))) {
            cur = cur.parent
        }
        return cur
    }

    @Test
    fun allDropCtrlAndDittoKeysMcuProfilesAreDistinctAndAccuratelyPinned() {
        val all = KeyboardMcuProfiles.ALL
        assertEquals(6, all.size)
        assertEquals(6, all.map { it.definition.boardId }.toSet().size)
        assertEquals(6, all.map { it.definition.profileSha256 }.toSet().size)

        // Drop CTRL v1: ATSAMD51J18A behind 16 KiB Massdrop SAM-BA bootloader + 16 KiB storage tail
        val ctrlV1 = KeyboardMcuProfiles.DROP_CTRL_V1_SAMD51J18A
        assertEquals("ATSAMD51J18A", ctrlV1.definition.chip)
        assertEquals(0x0000_4000L, ctrlV1.bootloader.appFlashOrigin)
        assertEquals(0x0003_C000L, ctrlV1.bootloader.appFlashCeiling)
        assertEquals(128L * 1024L, ctrlV1.definition.sramSizeBytes)
        assertEquals(0x04D8, ctrlV1.bootloader.usbVid)
        assertEquals(0xEED2, ctrlV1.bootloader.usbPid)

        // Drop CTRL v2: STM32F303 behind 16 KiB TinyUF2 bootloader with familyID 0x6B846188
        val ctrlV2 = KeyboardMcuProfiles.DROP_CTRL_V2_STM32F303
        assertEquals("STM32F303", ctrlV2.definition.chip)
        assertEquals(0x0800_4000L, ctrlV2.bootloader.appFlashOrigin)
        assertEquals(0x6B84_6188L, ctrlV2.bootloader.uf2FamilyId)
        assertEquals(40L * 1024L, ctrlV2.definition.sramSizeBytes)

        // GMMK Pro rev1 (STM32F303xC) vs rev2 (WB32F3G71)
        val gmmk1 = KeyboardMcuProfiles.GMMK_PRO_REV1_STM32F303
        val gmmk2 = KeyboardMcuProfiles.GMMK_PRO_REV2_WB32F3G71
        assertEquals(0x0800_0000L, gmmk1.bootloader.appFlashOrigin)
        assertEquals("cortex-m3", gmmk2.definition.cpu)
        assertNotEquals(gmmk1.definition.profileSha256, gmmk2.definition.profileSha256)

        // AK820 Pro main (SN32F290 Cortex-M0) + BLE radio (CH582F RISC-V RV32IMAC)
        val sn32 = KeyboardMcuProfiles.AK820_PRO_SN32F290
        val ch582 = KeyboardMcuProfiles.AK820_PRO_CH582F
        assertEquals(ThumbV6mElfAnalyzer.EM_ARM, sn32.definition.elfMachine)
        assertEquals(ThumbV6mElfAnalyzer.EM_RISCV, ch582.definition.elfMachine)
    }

    @Test
    fun allSixKeyboardMcusCompileLinkPassStrictPostLinkBootloaderChecksAndZeroUnusedLibDelta() {
        val results = mutableListOf<KeyboardMcuBuildResult>()
        val rootTmp = Files.createTempDirectory("kotl-board-mcus-")
        try {
            for (target in KeyboardMcuProfiles.ALL) {
                val dir = rootTmp.resolve(target.definition.boardId)
                val res = KeyboardMcuFirmwareBuilder.buildAndVerify(
                    target = target,
                    outputDir = dir,
                    toolchains = toolchains,
                )
                results += res

                assertEquals(target.definition.elfMachine, res.kotlElfAnalysis.machine)
                assertTrue(res.forbiddenSymbols.isEmpty(), "Forbidden symbols on ${target.definition.boardId}: ${res.forbiddenSymbols}")
                assertTrue(res.postLinkResult.passed, "WHOLE_IMAGE_STRICT failed on ${target.definition.boardId}: ${res.postLinkResult.diagnostics}")
                assertTrue(res.bootloaderCheck.passed, "Bootloader check failed on ${target.definition.boardId}: ${res.bootloaderCheck.errors}")
                assertEquals(0L, res.unusedLibraryDeltaBytes, "Unused lib Flash delta != 0 on ${target.definition.boardId}")
                assertEquals(0L, res.unusedLibraryMemDeltaBytes, "Unused lib RAM delta != 0 on ${target.definition.boardId}")

                if (target.bootloader.uf2FamilyId != null) {
                    val uf2 = assertNotNull(res.uf2Path)
                    assertTrue(Files.isRegularFile(uf2))
                    assertTrue((res.bootloaderCheck.uf2BlockCount ?: 0) >= 1)
                }

                println(
                    "KBD_MCU[${target.definition.boardId} (${target.definition.chip}/${target.definition.cpu})]: " +
                        "kotl=${res.kotlElfAnalysis.totalLoadableBytes}B c=${res.baselineElfAnalysis.totalLoadableBytes}B " +
                        "delta=${res.kotlMinusBaselineLoadableBytes}B unusedDelta=${res.unusedLibraryDeltaBytes}B/${res.unusedLibraryMemDeltaBytes}B " +
                        "stackPeak=${res.postLinkResult.ledger?.mainStackPeakBytes}B",
                )
            }

            // Negative bootloader test: corrupted SAMD51 SP & even Reset PC must be rejected!
            val badImage = ByteArray(64)
            badImage[0] = 3 // unaligned SP
            val badCheck = BootloaderImageVerifier.verifyRawImage(badImage, KeyboardMcuProfiles.DROP_CTRL_V1_SAMD51J18A)
            assertFalse(badCheck.passed)
            assertTrue(badCheck.errors.any { "Invalid initial SP" in it })
            assertTrue(badCheck.errors.any { "Invalid ARM Thumb reset vector" in it })

            val reportYaml = KeyboardMcuFirmwareBuilder.renderSuiteReportYaml(results, toolchains)
            assertStrictYaml12(reportYaml, "phase9-keyboard-mcus-qualification.yaml")

            val targetFile = repoRoot().resolve("doc/design/baselines/phase9-keyboard-mcus-qualification.yaml")
            if (System.getProperty("kotl.updateBaselines") == "true") {
                Files.createDirectories(targetFile.parent)
                Files.write(targetFile, reportYaml.toByteArray(StandardCharsets.UTF_8))
            } else if (Files.isRegularFile(targetFile)) {
                val archived = Files.readString(targetFile, StandardCharsets.UTF_8)
                assertStrictYaml12(archived, "committed phase9-keyboard-mcus-qualification.yaml")
                for (r in results) {
                    assertTrue(r.target.definition.profileSha256 in archived)
                }
            }
        } finally {
            rootTmp.toFile().deleteRecursively()
        }
    }
}
