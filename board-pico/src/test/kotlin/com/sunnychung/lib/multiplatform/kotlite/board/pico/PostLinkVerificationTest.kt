package com.sunnychung.lib.multiplatform.kotlite.board.pico

import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.ToolchainDiscovery
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StandardStorageContracts
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageBudgetConfig
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageFingerprints
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StoragePlanValidator
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PostLinkVerificationTest {

    private val minimalBlinkModules: List<ModuleUnit> = listOf(
        ModuleUnit(
            moduleId = "app",
            sources = listOf(
                SourceUnit(
                    path = "app/Blink.kt",
                    code = """
                    package app

                    fun main() {
                        val ledPin = 25
                        gpioInit(ledPin, true)
                        var ledOn = false
                        var step = 0
                        while (true) {
                            ledOn = !ledOn
                            gpioSet(ledPin, ledOn)
                            val delayMs = 100 + ((step and 3) * 50)
                            step++
                            sleepMs(delayMs)
                        }
                    }
                    """.trimIndent(),
                ),
            ),
        ),
    )

    private val windowedAdcModules: List<ModuleUnit> = listOf(
        ModuleUnit(
            moduleId = "app",
            sources = listOf(
                SourceUnit(
                    path = "app/WindowedAdc.kt",
                    code = """
                    package app

                    var lastAvg: Int = 0

                    fun sumWindow(samples: IntArray): Int {
                        var total = 0
                        for (i in 0 until samples.size) {
                            total += samples[i]
                        }
                        return total
                    }

                    fun main() {
                        gpioInit(25, true)
                        while (true) {
                            val buf = IntArray(4)
                            for (i in 0 until buf.size) {
                                buf[i] = adcRead(0)
                            }
                            val avg = sumWindow(buf) shr 2
                            lastAvg = avg
                            gpioSet(25, avg >= 2048)
                            sleepMs(100)
                        }
                    }
                    """.trimIndent(),
                ),
            ),
        ),
    )

    private fun assertValidYamlFraming(yaml: String, label: String) {
        val bytes = yaml.toByteArray(StandardCharsets.UTF_8)
        assertTrue(yaml.startsWith("---\n"), "$label must start with '---\\n'")
        assertFalse(bytes.any { it == '\r'.code.toByte() }, "$label must be LF-only (no CR)")
        val tail = bytes.takeLast(4).map { it.toInt() and 0xFF }
        assertEquals(listOf(0x2e, 0x2e, 0x2e, 0x0a), tail, "$label must end with exact bytes 2e 2e 2e 0a")
    }

    @Test
    fun endToEndRp2040Tier1PostLinkVerificationPassesForMinimalBlinkAndWindowedIntArray4AdcApp() {
        val toolchains = ToolchainDiscovery.discover()
        assertTrue(toolchains.hasThumbV6mTier1, "Expected Clang + ld.lld for RP2040 Cortex-M0+ Tier 1")

        val dirBlink = Files.createTempDirectory("kotl-p6-blink-")
        val dirWindowed = Files.createTempDirectory("kotl-p6-windowed-")
        try {
            // 1. Minimal Blink
            val blinkBuild = PicoFirmwareBuilder.build(
                modules = minimalBlinkModules,
                outputDir = dirBlink,
                toolchains = toolchains,
            )
            val blinkT1 = assertNotNull(blinkBuild.tier1)
            val blinkIr = assertNotNull(blinkBuild.compiledIr).module
            val blinkBudgets = StorageBudgetConfig(compilerFlags = blinkBuild.actualClangFlags)
            val blinkAnalysis = StorageAnalyzer.analyze(
                module = blinkIr,
                budgets = blinkBudgets,
                contracts = StandardStorageContracts.RP2040_CORE,
                compilerFlags = blinkBuild.actualClangFlags,
            )
            assertTrue(blinkAnalysis.passed, "Blink storage analysis failed: ${blinkAnalysis.diagnostics}")
            val blinkPlan = assertNotNull(blinkAnalysis.plan)
            assertTrue(
                StoragePlanValidator.validate(
                    blinkIr,
                    blinkPlan,
                    budgets = blinkBudgets,
                    contracts = StandardStorageContracts.RP2040_CORE,
                    compilerFlags = blinkBuild.actualClangFlags,
                ).passed
            )

            val blinkPost = PostLinkEvidenceVerifier.verify(
                module = blinkIr,
                emittedUnit = blinkBuild.emittedUnit,
                plan = blinkPlan,
                elfPath = blinkT1.kotlElfPath,
                mapPath = blinkT1.kotlMapPath,
                actualCompilerFlags = blinkBuild.actualClangFlags,
                budgets = blinkBudgets,
                contracts = StandardStorageContracts.RP2040_CORE,
                siteReports = blinkAnalysis.siteReports,
            )
            assertTrue(blinkPost.passed, "Blink post-link verification failed: ${blinkPost.diagnostics}")
            val blinkLedger = assertNotNull(blinkPost.ledger)
            assertEquals(blinkLedger.textBytes + blinkLedger.rodataBytes + blinkLedger.dataInitFlashBytes, blinkLedger.totalFlashBytes)
            assertEquals(
                blinkLedger.staticDataRamBytes +
                    blinkLedger.zeroedBssRamBytes +
                    blinkLedger.dedicatedScratchBytes +
                    blinkLedger.mainStackReservedBytes +
                    blinkLedger.isrStackReservedBytes +
                    blinkLedger.boardReservedRamBytes,
                blinkLedger.totalRamReservedBytes,
            )
            assertEquals(0L, blinkLedger.dedicatedScratchBytes)
            assertTrue(blinkLedger.mainStackPeakBytes >= 32L, "Peak stack must include ISR overhead + frames")
            assertTrue(blinkLedger.verifiedKotlStorage.isNotEmpty())
            assertTrue(blinkLedger.trustedIntegrationAssumptions.isNotEmpty())
            assertTrue(blinkLedger.unverifiedExternalBehavior.isNotEmpty())
            assertTrue(blinkPost.parsedMapSections.any { it.name == ".text" })
            assertValidYamlFraming(blinkPost.yamlReport, "blink post-link YAML")
            assertTrue(blinkPost.humanReport.contains("Status: VERIFIED"))

            // 2. Windowed IntArray(4) ADC App
            val winBuild = PicoFirmwareBuilder.build(
                modules = windowedAdcModules,
                outputDir = dirWindowed,
                toolchains = toolchains,
            )
            val winT1 = assertNotNull(winBuild.tier1)
            val winIr = assertNotNull(winBuild.compiledIr).module
            val winBudgets = StorageBudgetConfig(compilerFlags = winBuild.actualClangFlags)
            val winAnalysis = StorageAnalyzer.analyze(
                module = winIr,
                budgets = winBudgets,
                contracts = StandardStorageContracts.RP2040_CORE,
                compilerFlags = winBuild.actualClangFlags,
            )
            assertTrue(winAnalysis.passed, "WindowedAdc analysis failed: ${winAnalysis.diagnostics}")
            val winPlan = assertNotNull(winAnalysis.plan)

            val winPost = PostLinkEvidenceVerifier.verify(
                module = winIr,
                emittedUnit = winBuild.emittedUnit,
                plan = winPlan,
                elfPath = winT1.kotlElfPath,
                mapPath = winT1.kotlMapPath,
                actualCompilerFlags = winBuild.actualClangFlags,
                budgets = winBudgets,
                contracts = StandardStorageContracts.RP2040_CORE,
                siteReports = winAnalysis.siteReports,
            )
            assertTrue(winPost.passed, "WindowedAdc post-link verification failed: ${winPost.diagnostics}")
            val winLedger = assertNotNull(winPost.ledger)
            // Frame-resident IntArray(4) is inside kotl_main's .stack_sizes -> MUST NOT be double-counted in dedicatedScratchBytes!
            assertEquals(0L, winLedger.dedicatedScratchBytes)
            assertTrue(winLedger.mainStackPeakBytes > blinkLedger.mainStackPeakBytes || winPost.functionStackSizes.getValue("kotl_main") >= 16L)
            assertEquals(
                winLedger.staticDataRamBytes +
                    winLedger.zeroedBssRamBytes +
                    winLedger.dedicatedScratchBytes +
                    winLedger.mainStackReservedBytes +
                    winLedger.isrStackReservedBytes +
                    winLedger.boardReservedRamBytes,
                winLedger.totalRamReservedBytes,
            )
            assertValidYamlFraming(winPost.yamlReport, "windowed-adc post-link YAML")

            println(
                """
                |=== Phase 6 Post-Link RP2040 Tier 1 Evidence ===
                |Blink:       flash=${blinkLedger.totalFlashBytes}B (text=${blinkLedger.textBytes}B rodata=${blinkLedger.rodataBytes}B data=${blinkLedger.dataInitFlashBytes}B) ram_reserved=${blinkLedger.totalRamReservedBytes}B (data=${blinkLedger.staticDataRamBytes}B bss=${blinkLedger.zeroedBssRamBytes}B scratch=${blinkLedger.dedicatedScratchBytes}B main_stack_peak=${blinkLedger.mainStackPeakBytes}B/${blinkLedger.mainStackReservedBytes}B) worst_path=${blinkPost.worstCaseStackPath?.path} frames=${blinkPost.functionStackSizes}
                |WindowedAdc: flash=${winLedger.totalFlashBytes}B (text=${winLedger.textBytes}B rodata=${winLedger.rodataBytes}B data=${winLedger.dataInitFlashBytes}B) ram_reserved=${winLedger.totalRamReservedBytes}B (data=${winLedger.staticDataRamBytes}B bss=${winLedger.zeroedBssRamBytes}B scratch=${winLedger.dedicatedScratchBytes}B main_stack_peak=${winLedger.mainStackPeakBytes}B/${winLedger.mainStackReservedBytes}B) worst_path=${winPost.worstCaseStackPath?.path} frames=${winPost.functionStackSizes}
                """.trimMargin()
            )
        } finally {
            dirBlink.toFile().deleteRecursively()
            dirWindowed.toFile().deleteRecursively()
        }
    }

    @Test
    fun optimizationFlagChangeFromOsToO2RejectsStalePlanXmm030UntilRevalidated() {
        val toolchains = ToolchainDiscovery.discover()
        assertTrue(toolchains.hasThumbV6mTier1)

        val dirO2 = Files.createTempDirectory("kotl-p6-o2-")
        try {
            val osFlags = Rp2040BoardProfile.clangThumbV6mFlags
            val o2Flags = osFlags.map { if (it == "-Os") "-O2" else it }
            assertTrue("-O2" in o2Flags && "-Os" !in o2Flags)

            // Build real Tier 1 RP2040 ELF using -O2!
            val o2Build = PicoFirmwareBuilder.build(
                modules = windowedAdcModules,
                outputDir = dirO2,
                toolchains = toolchains,
                clangFlagsOverride = o2Flags,
            )
            val o2T1 = assertNotNull(o2Build.tier1)
            val ir = assertNotNull(o2Build.compiledIr).module

            // Supply a StoragePlan computed for -Os!
            val osBudgets = StorageBudgetConfig(compilerFlags = osFlags)
            val osPlan = StorageAnalyzer.analyze(
                module = ir,
                budgets = osBudgets,
                contracts = StandardStorageContracts.RP2040_CORE,
                compilerFlags = osFlags,
            ).requirePassed()

            // Post-link verifier MUST REJECT stale -Os plan against -O2 ELF with KOTL-XMM-030!
            val staleRes = PostLinkEvidenceVerifier.verify(
                module = ir,
                emittedUnit = o2Build.emittedUnit,
                plan = osPlan,
                elfPath = o2T1.kotlElfPath,
                mapPath = o2T1.kotlMapPath,
                actualCompilerFlags = o2Flags,
                budgets = StorageBudgetConfig(compilerFlags = o2Flags),
                contracts = StandardStorageContracts.RP2040_CORE,
            )
            assertFalse(staleRes.passed)
            assertTrue(
                staleRes.diagnostics.any { it.code == "KOTL-XMM-030" },
                "Expected KOTL-XMM-030 for -O2 build with -Os plan, got ${staleRes.diagnostics}",
            )

            // Re-analyze & revalidate for -O2 -> MUST PASS!
            val o2Budgets = StorageBudgetConfig(compilerFlags = o2Flags)
            val o2Plan = StorageAnalyzer.analyze(
                module = ir,
                budgets = o2Budgets,
                contracts = StandardStorageContracts.RP2040_CORE,
                compilerFlags = o2Flags,
            ).requirePassed()

            val freshRes = PostLinkEvidenceVerifier.verify(
                module = ir,
                emittedUnit = o2Build.emittedUnit,
                plan = o2Plan,
                elfPath = o2T1.kotlElfPath,
                mapPath = o2T1.kotlMapPath,
                actualCompilerFlags = o2Flags,
                budgets = o2Budgets,
                contracts = StandardStorageContracts.RP2040_CORE,
            )
            assertTrue(freshRes.passed, "Expected revalidated -O2 build to pass: ${freshRes.diagnostics}")
        } finally {
            dirO2.toFile().deleteRecursively()
        }
    }

    @Test
    fun missingStackSizesSectionFailsClosedWithXmm031() {
        val toolchains = ToolchainDiscovery.discover()
        assertTrue(toolchains.hasThumbV6mTier1)

        val dirNoStack = Files.createTempDirectory("kotl-p6-nostacksizes-")
        try {
            val flagsWithoutStackSizes = Rp2040BoardProfile.clangThumbV6mFlags.filter { it != "-fstack-size-section" }
            val build = PicoFirmwareBuilder.build(
                modules = minimalBlinkModules,
                outputDir = dirNoStack,
                toolchains = toolchains,
                clangFlagsOverride = flagsWithoutStackSizes,
            )
            val t1 = assertNotNull(build.tier1)
            val ir = assertNotNull(build.compiledIr).module
            assertTrue(t1.kotlElfAnalysis.stackFrames.isEmpty(), "Expected stripped/missing .stack_sizes")

            val budgets = StorageBudgetConfig(compilerFlags = flagsWithoutStackSizes)
            val plan = StorageAnalyzer.analyze(
                module = ir,
                budgets = budgets,
                contracts = StandardStorageContracts.RP2040_CORE,
                compilerFlags = flagsWithoutStackSizes,
            ).requirePassed()

            val post = PostLinkEvidenceVerifier.verify(
                module = ir,
                emittedUnit = build.emittedUnit,
                plan = plan,
                elfPath = t1.kotlElfPath,
                mapPath = t1.kotlMapPath,
                actualCompilerFlags = flagsWithoutStackSizes,
                budgets = budgets,
                contracts = StandardStorageContracts.RP2040_CORE,
            )
            assertFalse(post.passed)
            assertTrue(
                post.diagnostics.any { it.code == "KOTL-XMM-031" },
                "Expected KOTL-XMM-031 missing stack evidence, got ${post.diagnostics}",
            )
        } finally {
            dirNoStack.toFile().deleteRecursively()
        }
    }

    @Test
    fun exactStackAndRamBudgetsPassWhileOneByteOverAndCorruptedPlanFailClosed() {
        val toolchains = ToolchainDiscovery.discover()
        assertTrue(toolchains.hasThumbV6mTier1)

        val dir = Files.createTempDirectory("kotl-p6-exact-")
        try {
            val build = PicoFirmwareBuilder.build(
                modules = windowedAdcModules,
                outputDir = dir,
                toolchains = toolchains,
            )
            val t1 = assertNotNull(build.tier1)
            val ir = assertNotNull(build.compiledIr).module
            val budgets = StorageBudgetConfig(compilerFlags = build.actualClangFlags)
            val plan = StorageAnalyzer.analyze(
                module = ir,
                budgets = budgets,
                contracts = StandardStorageContracts.RP2040_CORE,
                compilerFlags = build.actualClangFlags,
            ).requirePassed()

            val baseRes = PostLinkEvidenceVerifier.verify(
                module = ir,
                emittedUnit = build.emittedUnit,
                plan = plan,
                elfPath = t1.kotlElfPath,
                mapPath = t1.kotlMapPath,
                actualCompilerFlags = build.actualClangFlags,
                budgets = budgets,
                contracts = StandardStorageContracts.RP2040_CORE,
            )
            assertTrue(baseRes.passed, "Base post-link verification failed: ${baseRes.diagnostics}")
            val baseLedger = assertNotNull(baseRes.ledger)
            val exactMainStack = baseLedger.mainStackPeakBytes

            // 1. Exact main stack reservation (== peak) PASSES!
            val exactStackPolicy = PostLinkPolicy(
                mainStackReservationBytes = exactMainStack,
            )
            val exactStackRes = PostLinkEvidenceVerifier.verify(
                module = ir,
                emittedUnit = build.emittedUnit,
                plan = plan,
                elfPath = t1.kotlElfPath,
                mapPath = t1.kotlMapPath,
                actualCompilerFlags = build.actualClangFlags,
                budgets = budgets,
                contracts = StandardStorageContracts.RP2040_CORE,
                policy = exactStackPolicy,
            )
            assertTrue(exactStackRes.passed, "Exact mainStackReservationBytes (== $exactMainStack) must PASS: ${exactStackRes.diagnostics}")

            // 2. +1 byte over main stack reservation (reservation = peak - 1) FAILS CLOSED with KOTL-XMM-033!
            val overStackRes = PostLinkEvidenceVerifier.verify(
                module = ir,
                emittedUnit = build.emittedUnit,
                plan = plan,
                elfPath = t1.kotlElfPath,
                mapPath = t1.kotlMapPath,
                actualCompilerFlags = build.actualClangFlags,
                budgets = budgets,
                contracts = StandardStorageContracts.RP2040_CORE,
                policy = exactStackPolicy.copy(mainStackReservationBytes = exactMainStack - 1L),
            )
            assertFalse(overStackRes.passed)
            assertTrue(overStackRes.diagnostics.any { it.code == "KOTL-XMM-033" }, "Expected KOTL-XMM-033: ${overStackRes.diagnostics}")

            // 3. Exact SRAM budget (with separate ISR stack reservation configured!) vs +1 byte over (KOTL-XMM-034)
            val separateIsrPolicy = PostLinkPolicy(
                mainStackReservationBytes = exactMainStack,
                isrStackReservationBytes = 256L,
                isrEntryOverheadBytes = 32L,
                maxNestedIsrDepth = 2,
                isrHandlerMaxStackBytes = 64L,
            )
            val sepRes = PostLinkEvidenceVerifier.verify(
                module = ir,
                emittedUnit = build.emittedUnit,
                plan = plan,
                elfPath = t1.kotlElfPath,
                mapPath = t1.kotlMapPath,
                actualCompilerFlags = build.actualClangFlags,
                budgets = budgets,
                contracts = StandardStorageContracts.RP2040_CORE,
                policy = separateIsrPolicy,
            )
            assertTrue(sepRes.passed, "Separate ISR stack policy failed: ${sepRes.diagnostics}")
            val sepLedger = assertNotNull(sepRes.ledger)
            assertEquals(192L, sepLedger.isrStackPeakBytes) // (32 + 64) * 2 = 192B
            val exactSram = sepLedger.totalRamReservedBytes

            val exactRamRes = PostLinkEvidenceVerifier.verify(
                module = ir,
                emittedUnit = build.emittedUnit,
                plan = plan,
                elfPath = t1.kotlElfPath,
                mapPath = t1.kotlMapPath,
                actualCompilerFlags = build.actualClangFlags,
                budgets = budgets,
                contracts = StandardStorageContracts.RP2040_CORE,
                policy = separateIsrPolicy.copy(sramSizeBytes = exactSram),
            )
            assertTrue(exactRamRes.passed, "Exact SRAM budget ($exactSram B) must PASS: ${exactRamRes.diagnostics}")

            val overRamRes = PostLinkEvidenceVerifier.verify(
                module = ir,
                emittedUnit = build.emittedUnit,
                plan = plan,
                elfPath = t1.kotlElfPath,
                mapPath = t1.kotlMapPath,
                actualCompilerFlags = build.actualClangFlags,
                budgets = budgets,
                contracts = StandardStorageContracts.RP2040_CORE,
                policy = separateIsrPolicy.copy(sramSizeBytes = exactSram - 1L),
            )
            assertFalse(overRamRes.passed)
            assertTrue(overRamRes.diagnostics.any { it.code == "KOTL-XMM-034" }, "Expected KOTL-XMM-034: ${overRamRes.diagnostics}")

            // 4. Corrupted/modified StoragePlan passed to PostLinkEvidenceVerifier -> FAILS CLOSED!
            val corruptedAllocs = plan.allocations.map {
                if (it.siteId.contains("slot_")) it.copy(offsetBytes = it.offsetBytes + 2L) else it
            }
            val corruptedPlan = plan.copy(allocations = corruptedAllocs)
            val corruptPost = PostLinkEvidenceVerifier.verify(
                module = ir,
                emittedUnit = build.emittedUnit,
                plan = corruptedPlan,
                elfPath = t1.kotlElfPath,
                mapPath = t1.kotlMapPath,
                actualCompilerFlags = build.actualClangFlags,
                budgets = budgets,
                contracts = StandardStorageContracts.RP2040_CORE,
            )
            assertFalse(corruptPost.passed)
            assertTrue(corruptPost.diagnostics.any { it.code == "KOTL-XMM-030" })
            assertTrue(corruptPost.diagnostics.any { it.code == "KOTL-XMM-024" })

            // Even if an attacker re-signs the corrupted misaligned plan hash -> still FAILS CLOSED with KOTL-XMM-024!
            val resignedCorrupt = corruptedPlan.copy(
                planFingerprintSha256 = StorageFingerprints.computePlanFingerprint(corruptedPlan),
            )
            val resignedPost = PostLinkEvidenceVerifier.verify(
                module = ir,
                emittedUnit = build.emittedUnit,
                plan = resignedCorrupt,
                elfPath = t1.kotlElfPath,
                mapPath = t1.kotlMapPath,
                actualCompilerFlags = build.actualClangFlags,
                budgets = budgets,
                contracts = StandardStorageContracts.RP2040_CORE,
            )
            assertFalse(resignedPost.passed)
            assertTrue(resignedPost.diagnostics.any { it.code == "KOTL-XMM-024" })
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun c3AndH4AdversarialPostLinkRejectsSwappedElfStaleOsElfLtoMissingMapUnmappedStackAndUnaccountedSymbol() {
        val toolchains = ToolchainDiscovery.discover()
        assertTrue(toolchains.hasThumbV6mTier1)

        val dirBlink = Files.createTempDirectory("kotl-adv-blink-")
        val dirWinOs = Files.createTempDirectory("kotl-adv-win-os-")
        try {
            val blinkBuild = PicoFirmwareBuilder.build(
                modules = minimalBlinkModules,
                outputDir = dirBlink,
                toolchains = toolchains,
            )
            val winOsBuild = PicoFirmwareBuilder.build(
                modules = windowedAdcModules,
                outputDir = dirWinOs,
                toolchains = toolchains,
            )
            val blinkT1 = assertNotNull(blinkBuild.tier1)
            val winT1 = assertNotNull(winOsBuild.tier1)
            val winIr = assertNotNull(winOsBuild.compiledIr).module

            // Verify .note.kotl.build is present, non-allocatable, and adds 0 loadable Flash/RAM bytes!
            val blinkMeta = assertNotNull(blinkT1.kotlElfAnalysis.kotlBuildMetadata, "Expected .note.kotl.build metadata in Blink ELF")
            assertFalse(blinkMeta.isAllocatable, ".note.kotl.build must be non-allocatable (SHF_ALLOC == 0)")
            assertEquals(
                blinkT1.kotlElfAnalysis.textBytes + blinkT1.kotlElfAnalysis.rodataBytes + blinkT1.kotlElfAnalysis.dataBytes + blinkT1.kotlElfAnalysis.bssBytes,
                blinkT1.kotlElfAnalysis.totalLoadableBytes,
                "Blink loadable bytes must come solely from allocatable sections (0B metadata overhead)",
            )
            assertTrue(
                blinkT1.kotlElfAnalysis.totalLoadableBytes in 128L..384L,
                "Blink loadable bytes out of expected range: ${blinkT1.kotlElfAnalysis.totalLoadableBytes}B",
            )
            assertTrue(
                winT1.kotlElfAnalysis.totalLoadableBytes in 192L..512L,
                "WindowedAdc loadable bytes out of expected range: ${winT1.kotlElfAnalysis.totalLoadableBytes}B",
            )

            val osFlags = winOsBuild.actualClangFlags
            val osBudgets = StorageBudgetConfig(compilerFlags = osFlags)
            val winOsPlan = StorageAnalyzer.analyze(
                module = winIr,
                budgets = osBudgets,
                contracts = StandardStorageContracts.RP2040_CORE,
                compilerFlags = osFlags,
            ).requirePassed()

            // Verify ARMv6-M STKALIGN default (36B -> 40B aligned): WindowedAdc main_stack_peak == kotl_main frame + 40B (STKALIGN ISR).
            val winVerified = PostLinkEvidenceVerifier.verify(
                module = winIr,
                emittedUnit = winOsBuild.emittedUnit,
                plan = winOsPlan,
                elfPath = winT1.kotlElfPath,
                mapPath = winT1.kotlMapPath,
                actualCompilerFlags = osFlags,
                budgets = osBudgets,
                contracts = StandardStorageContracts.RP2040_CORE,
            )
            assertTrue(winVerified.passed, "Baseline WindowedAdc verification failed: ${winVerified.diagnostics}")
            val worstPath = assertNotNull(winVerified.worstCaseStackPath)
            assertEquals(40L, worstPath.isrOverheadBytes, "Expected 40B ARMv6-M STKALIGN ISR overhead")
            val expectedWinPeak = worstPath.alignedFrameBytes + 40L
            assertEquals(expectedWinPeak, winVerified.ledger!!.mainStackPeakBytes, "Expected worst-case call-path frames + 40B ARMv6-M STKALIGN ISR overhead")

            // C3 Attack 1: Pass BLINK's ELF with WINDOWED ADC's IR + StoragePlan -> REJECTED (KOTL-XMM-030)!
            val swappedElfRes = PostLinkEvidenceVerifier.verify(
                module = winIr,
                emittedUnit = winOsBuild.emittedUnit,
                plan = winOsPlan,
                elfPath = blinkT1.kotlElfPath,
                mapPath = blinkT1.kotlMapPath,
                actualCompilerFlags = osFlags,
                budgets = osBudgets,
                contracts = StandardStorageContracts.RP2040_CORE,
            )
            assertFalse(swappedElfRes.passed, "Swapped Blink ELF with WindowedAdc plan MUST fail closed")
            assertTrue(swappedElfRes.diagnostics.any { it.code == "KOTL-XMM-030" }, "Expected KOTL-XMM-030: ${swappedElfRes.diagnostics}")

            // C3 Attack 2: Pass STALE -Os ELF with FRESHLY RE-GENERATED -O2 StoragePlan + -O2 flags -> REJECTED (KOTL-XMM-030)!
            val o2Flags = osFlags.map { if (it == "-Os") "-O2" else it }
            val o2Budgets = StorageBudgetConfig(compilerFlags = o2Flags)
            val winO2Plan = StorageAnalyzer.analyze(
                module = winIr,
                budgets = o2Budgets,
                contracts = StandardStorageContracts.RP2040_CORE,
                compilerFlags = o2Flags,
            ).requirePassed()
            val staleElfRes = PostLinkEvidenceVerifier.verify(
                module = winIr,
                emittedUnit = winOsBuild.emittedUnit,
                plan = winO2Plan,
                elfPath = winT1.kotlElfPath, // compiled with -Os, NOT -O2!
                mapPath = winT1.kotlMapPath,
                actualCompilerFlags = o2Flags,
                budgets = o2Budgets,
                contracts = StandardStorageContracts.RP2040_CORE,
            )
            assertFalse(staleElfRes.passed, "Stale -Os ELF with re-generated -O2 plan MUST fail closed via .note.kotl.build")
            assertTrue(staleElfRes.diagnostics.any { it.code == "KOTL-XMM-030" }, "Expected KOTL-XMM-030: ${staleElfRes.diagnostics}")

            // C3 Attack 3: -flto flag passed -> REJECTED fail-closed (KOTL-XMM-030)!
            val ltoFlags = osFlags + "-flto"
            val ltoBudgets = StorageBudgetConfig(compilerFlags = ltoFlags)
            val ltoPlan = StorageAnalyzer.analyze(winIr, budgets = ltoBudgets, contracts = StandardStorageContracts.RP2040_CORE, compilerFlags = ltoFlags).requirePassed()
            val ltoRes = PostLinkEvidenceVerifier.verify(
                module = winIr,
                emittedUnit = winOsBuild.emittedUnit,
                plan = ltoPlan,
                elfPath = winT1.kotlElfPath,
                mapPath = winT1.kotlMapPath,
                actualCompilerFlags = ltoFlags,
                budgets = ltoBudgets,
                contracts = StandardStorageContracts.RP2040_CORE,
            )
            assertFalse(ltoRes.passed, "-flto must fail closed in strict post-link mode")
            assertTrue(ltoRes.diagnostics.any { it.code == "KOTL-XMM-030" })

            // C3 Attack 4: Missing --Map file under strict default policy -> REJECTED (KOTL-XMM-034)!
            val noMapRes = PostLinkEvidenceVerifier.verify(
                module = winIr,
                emittedUnit = winOsBuild.emittedUnit,
                plan = winOsPlan,
                elfPath = winT1.kotlElfPath,
                mapPath = null,
                actualCompilerFlags = osFlags,
                budgets = osBudgets,
                contracts = StandardStorageContracts.RP2040_CORE,
            )
            assertFalse(noMapRes.passed, "Missing --Map must fail closed")
            assertTrue(noMapRes.diagnostics.any { it.code == "KOTL-XMM-034" })

            // C3 + H4 Attack 5: Unmapped .stack_sizes record AND unaccounted compiler-cloned function symbol -> REJECTED (KOTL-XMM-031)!
            val mapText = String(Files.readAllBytes(winT1.kotlMapPath), StandardCharsets.UTF_8)
            val elfWithUnmappedAndClone = winT1.kotlElfAnalysis.copy(
                definedSymbols = winT1.kotlElfAnalysis.definedSymbols + ElfSymbolInfo(
                    name = "kotl_main.constprop.0",
                    value = Rp2040BoardProfile.FLASH_ORIGIN + 0x100L,
                    size = 16L,
                    bind = 0,
                    type = 2, // STT_FUNC
                    sectionIndex = 1,
                    sectionName = ".text",
                ),
                stackFrames = winT1.kotlElfAnalysis.stackFrames + ElfStackFrameInfo(
                    functionName = "func_0x10000100",
                    functionAddress = Rp2040BoardProfile.FLASH_ORIGIN + 0x100L,
                    stackBytes = 24L,
                    resolvedSymbol = false,
                ),
            )
            val unmappedRes = PostLinkEvidenceVerifier.verify(
                module = winIr,
                emittedUnit = winOsBuild.emittedUnit,
                plan = winOsPlan,
                elfAnalysis = elfWithUnmappedAndClone,
                linkerMapText = mapText,
                actualCompilerFlags = osFlags,
                budgets = osBudgets,
                contracts = StandardStorageContracts.RP2040_CORE,
            )
            assertFalse(unmappedRes.passed, "Unmapped .stack_sizes & unaccounted cloned function must fail closed")
            assertTrue(unmappedRes.diagnostics.count { it.code == "KOTL-XMM-031" } >= 2, "Expected >=2 KOTL-XMM-031 diagnostics: ${unmappedRes.diagnostics}")

            // M3 Attack 6: Newlib allocator symbol `_sbrk` linked in ELF -> REJECTED (KOTL-XMM-032)!
            val elfWithSbrk = winT1.kotlElfAnalysis.copy(
                definedSymbols = winT1.kotlElfAnalysis.definedSymbols + ElfSymbolInfo(
                    name = "_sbrk",
                    value = Rp2040BoardProfile.FLASH_ORIGIN + 0x120L,
                    size = 16L,
                    bind = 1,
                    type = 2,
                    sectionIndex = 1,
                    sectionName = ".text",
                ),
            )
            val sbrkRes = PostLinkEvidenceVerifier.verify(
                module = winIr,
                emittedUnit = winOsBuild.emittedUnit,
                plan = winOsPlan,
                elfAnalysis = elfWithSbrk,
                linkerMapText = mapText,
                actualCompilerFlags = osFlags,
                budgets = osBudgets,
                contracts = StandardStorageContracts.RP2040_CORE,
            )
            assertFalse(sbrkRes.passed, "Newlib allocator _sbrk must be rejected")
            assertTrue(sbrkRes.diagnostics.any { it.code == "KOTL-XMM-032" })

            // H4 Attack 7: Corrupt `.stack_sizes` ULEB128 setting bit 63 (overflowing signed Long) -> ThumbV6mElfAnalyzer rejects!
            val elfBytes = Files.readAllBytes(winT1.kotlElfPath).copyOf()
            val stackSec = winT1.kotlElfAnalysis.sections.firstOrNull { it.name == ".stack_sizes" }
            assertNotNull(stackSec)
            assertTrue(stackSec.size >= 14L || elfBytes.size > stackSec.offset.toInt() + 14)
            // Overwrite first `.stack_sizes` record payload with non-tombstone addr + 10-byte ULEB128 setting bit 63 (0x80..0x80 0x01)
            val off = stackSec.offset.toInt()
            if (stackSec.size >= 14L) {
                elfBytes[off] = 0x01
                elfBytes[off + 1] = 0x00
                elfBytes[off + 2] = 0x00
                elfBytes[off + 3] = 0x10 // 0x10000001
                for (k in 0 until 9) elfBytes[off + 4 + k] = 0x80.toByte()
                elfBytes[off + 13] = 0x01.toByte() // bit 63 = 1 -> > Long.MAX_VALUE!
                var threw = false
                try {
                    ThumbV6mElfAnalyzer.analyze(elfBytes)
                } catch (_: IllegalArgumentException) {
                    threw = true
                }
                assertTrue(threw, "ULEB128 setting bit 63 must fail closed with IllegalArgumentException")
            }
        } finally {
            dirBlink.toFile().deleteRecursively()
            dirWinOs.toFile().deleteRecursively()
        }
    }
}
