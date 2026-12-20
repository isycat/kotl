package com.sunnychung.lib.multiplatform.kotlite.board.pico

import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.BoardInputScript
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.DifferentialTester
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.DiscoveredToolchains
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.ExecutionOutcome
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.ToolchainDiscovery
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageDiagnosticCodes
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StoragePlanValidator
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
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

class Phase9Rp2350QualificationTest {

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
    fun rp2350ArmProfileIsDistinctFromRp2040AndRejectsRp2040AndRiscvElfs() {
        val rp2350 = Rp2350ArmBoardProfile.DEFINITION
        val rp2040 = Rp2040BoardProfile.DEFINITION

        assertEquals("rp2350-pico2-arm", rp2350.boardId)
        assertEquals("RP2350", rp2350.chip)
        assertEquals("thumbv8m.main-none-eabi", rp2350.targetTriple)
        assertEquals("cortex-m33", rp2350.cpu)
        assertEquals("2.0.0", rp2350.sdkVersion)
        assertEquals(4L * 1024L * 1024L, rp2350.flashSizeBytes)
        assertEquals(520L * 1024L, rp2350.sramSizeBytes)
        assertEquals(2, rp2350.maxNestedIsrDepth)
        assertEquals(40L, rp2350.isrEntryOverheadBytes)
        assertTrue(Rp2350ArmBoardProfile.RISCV_HAZARD3_STATUS.contains("separate-riscv32"))
        assertNotEquals(rp2040.profileSha256, rp2350.profileSha256)

        val mod = listOf(
            ModuleUnit(
                moduleId = "app",
                sources = listOf(
                    SourceUnit(
                        "app/Main.kt",
                        "package app\nfun main() { val b = IntArray(4); b[0] = readAdc(); writeLed(b[0] > 2048) }\n",
                    ),
                ),
            ),
        )
        val d2040 = Files.createTempDirectory("kotl-p9-2040-")
        val d2350 = Files.createTempDirectory("kotl-p9-2350-")
        try {
            val fw2040 = PicoFirmwareBuilder.build(modules = mod, outputDir = d2040, toolchains = toolchains, profile = rp2040)
            val fw2350 = PicoFirmwareBuilder.build(modules = mod, outputDir = d2350, toolchains = toolchains, profile = rp2350)

            // Verify Tier 2 CMake sets RP2350 Arm platform & pico2 board cleanly
            val cmake2350 = Files.readString(fw2350.cmakeListsPath)
            assertTrue("set(PICO_PLATFORM rp2350-arm-s)" in cmake2350)
            assertTrue("set(PICO_BOARD pico2)" in cmake2350)
            val rt2350 = Files.readString(fw2350.runtimeCPath)
            // C3 + M2: Verify exact RP2350 Datasheet §3.1.11 SIO GPIO offsets, TIMER0/ADC/WATCHDOG bases, and 1000u ticks/ms!
            assertTrue("0xD0000018u" in rt2350, "Expected RP2350 SIO_GPIO_OUT_SET 0xD0000018u")
            assertTrue("0xD0000020u" in rt2350, "Expected RP2350 SIO_GPIO_OUT_CLR 0xD0000020u")
            assertTrue("0xD0000038u" in rt2350, "Expected RP2350 SIO_GPIO_OE_SET 0xD0000038u")
            assertTrue("0xD0000040u" in rt2350, "Expected RP2350 SIO_GPIO_OE_CLR 0xD0000040u")
            assertTrue("0x400B0028u" in rt2350, "Expected RP2350 TIMER0_TIMERAWL MMIO address")
            assertTrue("0x400A0000u" in rt2350, "Expected RP2350 ADC_CS MMIO address")
            assertTrue("0x400D8000u" in rt2350, "Expected RP2350 WATCHDOG_CTRL MMIO address")
            assertTrue("* 1000u;" in rt2350, "Expected RP2350 1000 ticks/ms watchdog reload (no RP2040-E1 2x multiplier)")
            assertTrue("kotl_rp2350_vectors" in rt2350)
            assertTrue("tier1_thumbv8m_clang_lld: verified" in fw2350.toolchainStatusYaml)
            assertTrue("hardware_rp2350_trace: pending_hardware" in fw2350.toolchainStatusYaml)

            val ir2350 = assertNotNull(fw2350.compiledIr).module
            val budgets2350 = rp2350.toStorageBudgetConfig(fw2350.actualClangFlags)
            val plan2350 = StorageAnalyzer.analyze(
                module = ir2350,
                budgets = budgets2350,
                contracts = rp2350.storageContracts,
                compilerFlags = fw2350.actualClangFlags,
                callerSlotFunctions = ir2350.callerSlotFunctionIds,
            ).requirePassed()
            val t1Rp2350 = assertNotNull(fw2350.tier1)
            val t1Rp2040 = assertNotNull(fw2040.tier1)

            // Genuine RP2350 Cortex-M33 ELF passes WHOLE_IMAGE_STRICT!
            val ok = PostLinkEvidenceVerifier.verify(
                module = ir2350,
                emittedUnit = fw2350.emittedUnit,
                plan = plan2350,
                elfPath = t1Rp2350.kotlElfPath,
                mapPath = t1Rp2350.kotlMapPath,
                actualCompilerFlags = fw2350.actualClangFlags,
                budgets = budgets2350,
                contracts = rp2350.storageContracts,
                policy = rp2350.toPostLinkPolicy(),
                kotlObjectAnalysis = t1Rp2350.kotlObjectAnalysis,
            )
            assertTrue(ok.passed, "RP2350 Arm ELF failed post-link: ${ok.diagnostics}")
            // Verify ARMv8-M nested ISR overhead: 40B * 2 levels = 80B!
            val worstPath = assertNotNull(ok.worstCaseStackPath)
            assertEquals(80L, worstPath.isrOverheadBytes, "Expected 40B x 2 nested ARMv8-M ISR overhead = 80B")

            // Cross-profile attack 1: RP2040 Cortex-M0+ ELF passed to RP2350 Arm verifier -> REJECTED (KOTL-XMM-030)!
            val crossProfile = PostLinkEvidenceVerifier.verify(
                module = ir2350,
                emittedUnit = fw2350.emittedUnit,
                plan = plan2350,
                elfPath = t1Rp2040.kotlElfPath,
                mapPath = t1Rp2040.kotlMapPath,
                actualCompilerFlags = fw2350.actualClangFlags,
                budgets = budgets2350,
                contracts = rp2350.storageContracts,
                policy = rp2350.toPostLinkPolicy(),
            )
            assertFalse(crossProfile.passed, "RP2040 ELF must be rejected under RP2350 Arm profile")
            assertTrue(crossProfile.diagnostics.any { it.code == StorageDiagnosticCodes.POST_LINK_STALE_PLAN })

            // Cross-ABI attack 2: RISC-V Hazard3 ELF (EM_RISCV = 243) passed to RP2350 Arm verifier -> REJECTED (KOTL-XMM-032)!
            val riscvElf = t1Rp2350.kotlElfAnalysis.copy(machine = ThumbV6mElfAnalyzer.EM_RISCV)
            val riscvRejected = PostLinkEvidenceVerifier.verify(
                module = ir2350,
                emittedUnit = fw2350.emittedUnit,
                plan = plan2350,
                elfAnalysis = riscvElf,
                linkerMapText = Files.readString(t1Rp2350.kotlMapPath),
                actualCompilerFlags = fw2350.actualClangFlags,
                budgets = budgets2350,
                contracts = rp2350.storageContracts,
                policy = rp2350.toPostLinkPolicy(),
            )
            assertFalse(riscvRejected.passed, "RISC-V ELF must be rejected under RP2350 Arm profile")
            assertTrue(riscvRejected.diagnostics.any { it.code == StorageDiagnosticCodes.POST_LINK_ELF_OR_SYMBOL_VIOLATION })
        } finally {
            d2040.toFile().deleteRecursively()
            d2350.toFile().deleteRecursively()
        }
    }

    @Test
    fun rp2350NumericAlignmentInterruptAndDmaBankPlacementVerifyCleanly() {
        val rp2350 = Rp2350ArmBoardProfile.DEFINITION
        // Exercise 32-bit/64-bit signed & unsigned arithmetic, shifts, 8-byte aligned structs & IntArray
        val numericMod = listOf(
            ModuleUnit(
                moduleId = "app",
                sources = listOf(
                    SourceUnit(
                        "app/NumericAlign.kt",
                        """
                            package app

                            data class Packet64(val tag: Int, val wide: Long, val flag: Boolean)

                            var lastMixed: Long = 0L
                            var lastSum: Int = 0

                            fun mix64(a: Long, b: ULong, c: UInt): Long {
                                val shifted = (a shl 3) xor (a ushr 2)
                                val uPart = ((b shr 1) + c.toULong()).toLong()
                                return shifted + uPart
                            }

                            fun main() {
                                val samples = IntArray(8)
                                val p = Packet64(7, mix64(0x123456789L, 0x0F0F0F0FuL, 42u), true)
                                registerHandler {
                                    lastMixed = lastMixed + p.wide
                                    lastSum = lastSum + p.tag
                                }
                                for (i in 0 until samples.size) {
                                    samples[i] = readAdc() + (p.wide.toInt() and 0xFF)
                                }
                                dispatchHandler()
                                clearHandler()
                                val total = samples[0] + samples[7] + lastSum
                                writeLed(p.flag && total > 0 && lastMixed != 0L)
                            }
                        """.trimIndent() + "\n",
                    ),
                ),
            ),
        )

        val script = BoardInputScript(
            adcSamplesByChannel = mapOf(0 to List(8) { 1000 + it * 100 }),
            maxLedWrites = 1,
        )
        val sim = PicoSimulator.simulate(modules = numericMod, inputs = script, profile = rp2350)
        val diff = DifferentialTester.runAndVerify(
            modules = numericMod,
            inputs = script,
            intrinsics = rp2350.allowedIntrinsics,
            toolchains = toolchains,
            unitName = "p9_rp2350_num_align",
        )
        assertEquals(sim.outcome, assertNotNull(diff.gccRun).outcome)
        assertEquals(sim.outcome, assertNotNull(diff.ubsanRun).outcome)
        assertTrue(sim.outcome is ExecutionOutcome.StoppedByLimit)

        val outDir = Files.createTempDirectory("kotl-p9-rp2350-dma-")
        try {
            val fw = PicoFirmwareBuilder.build(modules = numericMod, outputDir = outDir, toolchains = toolchains, profile = rp2350)
            val ir = assertNotNull(fw.compiledIr).module
            val budgets = rp2350.toStorageBudgetConfig(fw.actualClangFlags)
            val storageRes = StorageAnalyzer.analyze(
                module = ir,
                budgets = budgets,
                contracts = rp2350.storageContracts,
                compilerFlags = fw.actualClangFlags,
                callerSlotFunctions = ir.callerSlotFunctionIds,
            )
            val plan = storageRes.requirePassed()
            StoragePlanValidator.validate(
                module = ir,
                plan = plan,
                budgets = budgets,
                contracts = rp2350.storageContracts,
                compilerFlags = fw.actualClangFlags,
                callerSlotFunctions = ir.callerSlotFunctionIds,
            ).requireValid()

            val t1 = assertNotNull(fw.tier1)
            assertTrue(t1.kotlForbiddenSymbols.isEmpty(), "RP2350 numeric ELF must have 0 forbidden symbols: ${t1.kotlForbiddenSymbols}")
            assertTrue(t1.kotlElfAnalysis.bssBytes >= 8L, "Expected non-empty 8-byte aligned .bss section in RP2350 ELF, got ${t1.kotlElfAnalysis.bssBytes}B")

            // Verify `.bss` (containing lastMixed, lastSum, and callback slot) resides inside RP2350 DMA-accessible SRAM bank [0x20000000..0x20080000)!
            val dmaPass = PostLinkEvidenceVerifier.verify(
                module = ir,
                emittedUnit = fw.emittedUnit,
                plan = plan,
                elfPath = t1.kotlElfPath,
                mapPath = t1.kotlMapPath,
                actualCompilerFlags = fw.actualClangFlags,
                budgets = budgets,
                contracts = rp2350.storageContracts,
                policy = rp2350.toPostLinkPolicy(dmaBufferSections = setOf(".bss")),
                siteReports = storageRes.siteReports,
                callerSlotFunctions = ir.callerSlotFunctionIds,
                kotlObjectAnalysis = t1.kotlObjectAnalysis,
            )
            assertTrue(dmaPass.passed, "RP2350 DMA bank placement failed: ${dmaPass.diagnostics}")

            // Negative DMA bank check: restricting DMA bank away from `.bss` VMA MUST fail closed (KOTL-XMM-034)!
            val badDmaPolicy = rp2350.toPostLinkPolicy(dmaBufferSections = setOf(".bss")).copy(
                dmaBanks = listOf(DmaBankRange("RP2350_SCRATCH_ONLY", 0x2008_0000L, 8L * 1024L)),
            )
            val dmaReject = PostLinkEvidenceVerifier.verify(
                module = ir,
                emittedUnit = fw.emittedUnit,
                plan = plan,
                elfPath = t1.kotlElfPath,
                mapPath = t1.kotlMapPath,
                actualCompilerFlags = fw.actualClangFlags,
                budgets = budgets,
                contracts = rp2350.storageContracts,
                policy = badDmaPolicy,
                siteReports = storageRes.siteReports,
                kotlObjectAnalysis = t1.kotlObjectAnalysis,
            )
            assertFalse(dmaReject.passed, "DMA buffer outside allowed RP2350 DMA bank must fail closed")
            assertTrue(dmaReject.diagnostics.any { it.code == StorageDiagnosticCodes.POST_LINK_REGION_OR_ALIGNMENT_VIOLATION })
        } finally {
            outDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun allFourMatchedCBaselinesPassQualificationOnRp2350ArmCortexM33() {
        val rp2350 = Rp2350ArmBoardProfile.DEFINITION
        val summary = Rp2040QualificationRunner.runQualification(
            profile = rp2350,
            toolchains = toolchains,
        )
        assertEquals(4, summary.baselines.size)
        assertStrictYaml12(summary.reportYaml, "phase9-rp2350-arm-qualification.yaml")
        assertTrue("board_id: rp2350-pico2-arm" in summary.reportYaml)
        assertTrue("cpu: cortex-m33" in summary.reportYaml)
        assertTrue("physical_hardware_trace: pending_hardware" in summary.reportYaml)

        for (b in summary.baselines) {
            assertTrue(b.differentialParityVerified, "RP2350 differential parity failed for ${b.id}")
            assertTrue(b.wholeImageStrictPassed, "RP2350 WHOLE_IMAGE_STRICT failed for ${b.id}")
            assertTrue(b.forbiddenSymbols.isEmpty(), "RP2350 forbidden symbols in ${b.id}: ${b.forbiddenSymbols}")
            assertEquals(0L, b.unusedLibraryDeltaBytes, "RP2350 unused-lib Flash delta must be 0 for ${b.id}")
            assertEquals(0L, b.unusedLibraryMemDeltaBytes, "RP2350 unused-lib RAM delta must be 0 for ${b.id}")
            assertTrue(b.mainStackPeakBytes >= 80L, "Expected >= 80B ARMv8-M 2-level nested ISR overhead for ${b.id}")
            assertTrue(b.mainStackPeakBytes <= rp2350.mainStackReservationBytes)
            assertTrue(
                b.kotlTotalLoadableBytes <= b.baselineTotalLoadableBytes * 3L + 256L,
                "RP2350 Kotl ELF (${b.kotlTotalLoadableBytes}B) too large vs C (${b.baselineTotalLoadableBytes}B) for ${b.id}",
            )
            println(
                "RP2350_ARM_BASELINE[${b.id}]: kotl=${b.kotlTotalLoadableBytes}B(text=${b.kotlTextBytes}B) " +
                    "c=${b.baselineTotalLoadableBytes}B(text=${b.baselineTextBytes}B) " +
                    "delta=${b.loadableDeltaBytes}B unusedDelta=${b.unusedLibraryDeltaBytes}B/${b.unusedLibraryMemDeltaBytes}B " +
                    "peakStack=${b.mainStackPeakBytes}B path=${b.worstStackPath}"
            )
        }

        val target = repoRoot().resolve("doc/design/baselines/phase9-rp2350-arm-qualification.yaml")
        if (System.getProperty("kotl.updateBaselines") == "true") {
            Files.createDirectories(target.parent)
            Files.write(target, summary.reportYaml.toByteArray(StandardCharsets.UTF_8))
        } else {
            assertTrue(Files.isRegularFile(target), "Missing committed RP2350 baseline archive: $target")
            val archived = Files.readString(target, StandardCharsets.UTF_8)
            assertStrictYaml12(archived, "committed phase9-rp2350-arm-qualification.yaml")
            assertTrue(rp2350.profileSha256 in archived, "Committed RP2350 baseline profile_sha256 drifted")
            for (b in summary.baselines) {
                assertTrue(b.irSha256 in archived, "Committed RP2350 baseline missing ir_sha256 for ${b.id}")
                assertTrue(b.storagePlanSha256 in archived, "Committed RP2350 baseline missing storage_plan_sha256 for ${b.id}")
            }
        }
    }
}
