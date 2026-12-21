package com.sunnychung.lib.multiplatform.kotlite.board.pico

import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.BoardEvent
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.BoardInputScript
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.DifferentialTester
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.DiscoveredToolchains
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.ExecutionOutcome
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.ToolchainDiscovery
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StandardStorageContracts
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageBudgetConfig
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StoragePlanValidator
import com.sunnychung.lib.multiplatform.kotlite.model.MemoryExplicitnessPolicy
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class XmmRp2040EquivalenceTest {

    private val toolchains: DiscoveredToolchains by lazy { ToolchainDiscovery.discover() }

    private val inferredSource: String = """
        package app

        class Accumulator(var sum: Int, var count: Int)
        data class BatchSummary(val sum: Int, val count: Int)

        var lastSummary: BatchSummary = BatchSummary(0, 0)

        fun accumulateWindow(samples: IntArray, acc: Accumulator, threshold: Int) {
            for (i in 0 until samples.size) {
                val v = samples[i]
                if (v > threshold) {
                    acc.sum += v
                    acc.count += 1
                }
            }
        }

        fun evaluateBatch(samples: IntArray, acc: Accumulator): Int {
            accumulateWindow(samples, acc, 2048)
            return acc.count
        }

        fun main() {
            var totalHigh = 0
            for (batch in 0 until 4) {
                val window = IntArray(8)
                for (i in 0 until window.size) {
                    window[i] = readAdc()
                }
                val acc = Accumulator(0, 0)
                val hits = evaluateBatch(window, acc)
                totalHigh += hits
                writeLed(hits >= 3)
                sleepMs(10)
            }
            val summary = BatchSummary(totalHigh, 4)
            lastSummary = summary
            writeLed(lastSummary.sum >= 6)
        }
    """.trimIndent() + "\n"

    private val explicitSource: String = """
        package app

        class Accumulator(var sum: Int, var count: Int)
        data class BatchSummary(val sum: Int, val count: Int)

        var lastSummary: BatchSummary = BatchSummary(0, 0)

        fun accumulateWindow(samples: IntArray, acc: Accumulator, threshold: Int) {
            for (i in 0 until samples.size) {
                val v = samples[i]
                if (v > threshold) {
                    acc.sum += v
                    acc.count += 1
                }
            }
        }

        fun evaluateBatch(samples: IntArray, acc: Accumulator): Int {
            return borrow(samples) { s ->
                borrow(acc) { a ->
                    accumulateWindow(s, a, 2048)
                    a.count
                }
            }
        }

        fun main() {
            var totalHigh = 0
            for (batch in 0 until 4) {
                val hits = reclaim {
                    val window = IntArray(8)
                    for (i in 0 until window.size) {
                        window[i] = readAdc()
                    }
                    val acc = Accumulator(0, 0)
                    borrow(window) { w ->
                        borrow(acc) { a ->
                            evaluateBatch(w, a)
                        }
                    }
                }
                totalHigh += hits
                writeLed(hits >= 3)
                sleepMs(10)
            }
            val summary = BatchSummary(totalHigh, 4)
            lastSummary = surrender(summary)
            writeLed(lastSummary.sum >= 6)
        }
    """.trimIndent() + "\n"

    @Test
    fun inferredAndExplicitXmmProgramsProduceIdenticalOutputsStoragePlansC11AndRp2040ElfSizes() {
        val inferredModules = listOf(ModuleUnit("app", listOf(SourceUnit("app/Main.kt", inferredSource))))
        val explicitModules = listOf(ModuleUnit("app", listOf(SourceUnit("app/Main.kt", explicitSource))))

        // 4 batches x 8 ADC samples: hits = [1, 4, 3, 0] -> LEDs = [false, true, true, false], totalHigh = 8 >= 6 -> final LED true
        val adcSamples = listOf(
            // Batch 0: 1 sample > 2048 (boundary 2048 does NOT count!)
            2048, 2500, 1000, 500, 1024, 1500, 2000, 100,
            // Batch 1: 4 samples > 2048
            3000, 3100, 2049, 4000, 1000, 2048, 500, 0,
            // Batch 2: 3 samples > 2048
            2050, 100, 2060, 200, 2070, 300, 400, 500,
            // Batch 3: 0 samples > 2048
            0, 100, 500, 1000, 1500, 2000, 2047, 2048,
        )
        val inputScript = BoardInputScript(
            adcSamplesByChannel = mapOf(0 to adcSamples),
        )

        // 1. RP2040 Simulator (:interpreter) equivalence
        val inferredSim = PicoSimulator.simulate(
            modules = inferredModules,
            inputs = inputScript,
            verifyCompilerSlice = true,
        )
        val explicitSim = PicoSimulator.simulate(
            modules = explicitModules,
            inputs = inputScript,
            verifyCompilerSlice = true,
        )
        assertEquals(inferredSim.outcome, explicitSim.outcome, "Simulator outcomes must match identically")
        val simReturned = inferredSim.outcome as ExecutionOutcome.Returned
        val ledWrites = simReturned.events.filterIsInstance<BoardEvent.GpioWrite>().map { it.high }
        assertEquals(listOf(false, true, true, false, true), ledWrites)

        // 2. Desktop C (GCC + Clang UBSan) differential equivalence against :interpreter for BOTH variants
        val inferredDiff = DifferentialTester.runAndVerify(
            modules = inferredModules,
            inputs = inputScript,
            intrinsics = Rp2040BoardProfile.allowedIntrinsics,
            toolchains = toolchains,
            unitName = "kotl_xmm_inferred",
        )
        val explicitDiff = DifferentialTester.runAndVerify(
            modules = explicitModules,
            inputs = inputScript,
            intrinsics = Rp2040BoardProfile.allowedIntrinsics,
            toolchains = toolchains,
            unitName = "kotl_xmm_explicit",
        )
        assertEquals(inferredDiff.interpreterOutcome, explicitDiff.interpreterOutcome)
        if (inferredDiff.gccRun != null && explicitDiff.gccRun != null) {
            assertEquals(inferredDiff.gccRun!!.outcome, explicitDiff.gccRun!!.outcome)
        }
        if (inferredDiff.ubsanRun != null && explicitDiff.ubsanRun != null) {
            assertEquals(inferredDiff.ubsanRun!!.outcome, explicitDiff.ubsanRun!!.outcome)
        }

        // 3. Build RP2040 firmware artifacts + verify identical StoragePlan, identical emitted C11, and identical ELF section sizes
        val tempDir = Files.createTempDirectory("kotl-xmm-rp2040-equiv-")
        try {
            val inferredFw = PicoFirmwareBuilder.build(
                modules = inferredModules,
                outputDir = tempDir.resolve("inferred"),
                toolchains = toolchains,
            )
            val explicitFw = PicoFirmwareBuilder.build(
                modules = explicitModules,
                outputDir = tempDir.resolve("explicit"),
                toolchains = toolchains,
            )

            // Zero-overhead C11 emission: emitted C11 runtime code must be byte-for-byte identical!
            assertEquals(
                inferredFw.emittedUnit.cSource,
                explicitFw.emittedUnit.cSource,
                "Explicit reclaim/borrow/surrender must emit byte-for-byte identical C11 runtime code (0-byte overhead)",
            )
            assertFalse("malloc" in explicitFw.emittedUnit.cSource)
            assertFalse("free(" in explicitFw.emittedUnit.cSource)

            val inferredIr = assertNotNull(inferredFw.compiledIr).module
            val explicitIr = assertNotNull(explicitFw.compiledIr).module

            // Identical StoragePlan static RAM, scratch RAM, and stack estimates under RP2040 budgets
            val rp2040Budgets = StorageBudgetConfig(compilerFlags = inferredFw.actualClangFlags)
            val inferredStorage = StorageAnalyzer.analyze(
                module = inferredIr,
                budgets = rp2040Budgets,
                contracts = StandardStorageContracts.RP2040_CORE,
            )
            val explicitStorage = StorageAnalyzer.analyze(
                module = explicitIr,
                budgets = rp2040Budgets,
                contracts = StandardStorageContracts.RP2040_CORE,
            )
            assertTrue(inferredStorage.passed, "Inferred StorageAnalyzer failed: ${inferredStorage.diagnostics}")
            assertTrue(explicitStorage.passed, "Explicit StorageAnalyzer failed: ${explicitStorage.diagnostics}")

            val inferredPlan = assertNotNull(inferredStorage.plan)
            val explicitPlan = assertNotNull(explicitStorage.plan)
            assertEquals(inferredPlan.peakStaticBytes, explicitPlan.peakStaticBytes)
            assertEquals(inferredPlan.peakScratchBytes, explicitPlan.peakScratchBytes)
            assertEquals(inferredPlan.maxEstimatedIrFrameBytes, explicitPlan.maxEstimatedIrFrameBytes)
            assertEquals(inferredPlan.allocations.size, explicitPlan.allocations.size)
            assertEquals(
                inferredPlan.regions.map { Triple(it.name, it.kind, it.sizeBytes) },
                explicitPlan.regions.map { Triple(it.name, it.kind, it.sizeBytes) },
            )

            assertTrue(
                StoragePlanValidator.validate(inferredIr, inferredPlan, rp2040Budgets, StandardStorageContracts.RP2040_CORE).passed,
            )
            assertTrue(
                StoragePlanValidator.validate(explicitIr, explicitPlan, rp2040Budgets, StandardStorageContracts.RP2040_CORE).passed,
            )

            // Explicit variant ALSO passes strict XMM explicitness policy (STRICT_ALL) with identical plan metrics!
            val strictBudgets = rp2040Budgets.copy(memoryExplicitness = MemoryExplicitnessPolicy.STRICT_ALL)
            val strictExplicitStorage = StorageAnalyzer.analyze(
                module = explicitIr,
                budgets = strictBudgets,
                contracts = StandardStorageContracts.RP2040_CORE,
            )
            assertTrue(
                strictExplicitStorage.passed,
                "Explicit variant must pass STRICT_ALL:\n${strictExplicitStorage.diagnostics.joinToString("\n") { it.format() }}",
            )
            val strictPlan = assertNotNull(strictExplicitStorage.plan)
            assertEquals(inferredPlan.peakStaticBytes, strictPlan.peakStaticBytes)
            assertEquals(inferredPlan.peakScratchBytes, strictPlan.peakScratchBytes)
            assertEquals(inferredPlan.maxEstimatedIrFrameBytes, strictPlan.maxEstimatedIrFrameBytes)
            assertTrue(
                StoragePlanValidator.validate(explicitIr, strictPlan, strictBudgets, StandardStorageContracts.RP2040_CORE).passed,
            )

            // Real RP2040 Cortex-M0+ Thumb-1 Tier 1 ELF equivalence (0-byte overhead across .text/.rodata/.data/.bss + stack!)
            val infTier1 = inferredFw.tier1
            val expTier1 = explicitFw.tier1
            if (infTier1 != null && expTier1 != null) {
                assertTrue(infTier1.kotlForbiddenSymbols.isEmpty(), "Inferred ELF forbidden symbols: ${infTier1.kotlForbiddenSymbols}")
                assertTrue(expTier1.kotlForbiddenSymbols.isEmpty(), "Explicit ELF forbidden symbols: ${expTier1.kotlForbiddenSymbols}")

                assertEquals(infTier1.kotlElfAnalysis.textBytes, expTier1.kotlElfAnalysis.textBytes, "RP2040 .text bytes must be identical")
                assertEquals(infTier1.kotlElfAnalysis.rodataBytes, expTier1.kotlElfAnalysis.rodataBytes, "RP2040 .rodata bytes must be identical")
                assertEquals(infTier1.kotlElfAnalysis.dataBytes, expTier1.kotlElfAnalysis.dataBytes, "RP2040 .data bytes must be identical")
                assertEquals(infTier1.kotlElfAnalysis.bssBytes, expTier1.kotlElfAnalysis.bssBytes, "RP2040 .bss bytes must be identical")

                val infPostLink = PostLinkEvidenceVerifier.verify(
                    module = inferredIr,
                    emittedUnit = inferredFw.emittedUnit,
                    plan = inferredPlan,
                    elfPath = infTier1.kotlElfPath,
                    mapPath = infTier1.kotlMapPath,
                    actualCompilerFlags = inferredFw.actualClangFlags,
                    budgets = rp2040Budgets,
                    contracts = StandardStorageContracts.RP2040_CORE,
                    siteReports = inferredStorage.siteReports,
                )
                val expPostLink = PostLinkEvidenceVerifier.verify(
                    module = explicitIr,
                    emittedUnit = explicitFw.emittedUnit,
                    plan = explicitPlan,
                    elfPath = expTier1.kotlElfPath,
                    mapPath = expTier1.kotlMapPath,
                    actualCompilerFlags = explicitFw.actualClangFlags,
                    budgets = rp2040Budgets,
                    contracts = StandardStorageContracts.RP2040_CORE,
                    siteReports = explicitStorage.siteReports,
                )
                assertTrue(infPostLink.passed, "Inferred PostLink failed: ${infPostLink.diagnostics}")
                assertTrue(expPostLink.passed, "Explicit PostLink failed: ${expPostLink.diagnostics}")
                assertEquals(
                    assertNotNull(infPostLink.ledger).mainStackPeakBytes,
                    assertNotNull(expPostLink.ledger).mainStackPeakBytes,
                    "RP2040 measured peak stack must be identical",
                )
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }
}
