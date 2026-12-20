package com.sunnychung.lib.multiplatform.kotlite.board.pico

import com.sunnychung.lib.multiplatform.kotlite.compiler.KotlCompilerPipeline
import com.sunnychung.lib.multiplatform.kotlite.compiler.LoweringConfig
import com.sunnychung.lib.multiplatform.kotlite.compiler.LoweringProfile
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.BoardEvent
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.BoardInputScript
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.DifferentialTester
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.DiscoveredToolchains
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.ExecutionOutcome
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.FaultCategory
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.StorageReportWriter
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.ToolchainDiscovery
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StandardStorageContracts
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageDiagnosticCodes
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StoragePlanValidator
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.ApprovedModuleBundle
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.CompatibilityProfiles
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.IndexedModuleInput
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.ManifestHashes
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.ReachabilityVerifier
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.SourceFileEntry
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.TolerantKotlinScanner
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.VerificationMode
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class Phase8Rp2040QualificationTest {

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
    fun singlePinnedRp2040ProfileDrivesSimulatorBuilderAndPostLinkVerifier() {
        val def = Rp2040BoardProfile.DEFINITION
        assertEquals("rp2040-pico", def.boardId)
        assertEquals("RP2040", def.chip)
        assertEquals("Raspberry Pi Pico", def.boardName)
        assertEquals("core0-single-core", def.supportedCore)
        assertEquals("pico-sdk", def.sdkName)
        assertEquals("1.5.0", def.sdkVersion)
        assertEquals("thumbv6m-none-eabi", def.targetTriple)
        assertEquals("cortex-m0plus", def.cpu)
        assertEquals(0x1000_0000L, def.flashOrigin)
        assertEquals(2L * 1024L * 1024L, def.flashSizeBytes)
        assertEquals(0x2000_0000L, def.sramOrigin)
        assertEquals(264L * 1024L, def.sramSizeBytes)
        assertEquals("_start", def.resetEntry)
        assertEquals("kotl_init_globals", def.globalInitEntry)
        assertEquals("kotl_main", def.applicationEntry)
        assertEquals(8192L, def.mainStackReservationBytes)
        assertEquals(4096L, def.boardReservedRamBytes)
        assertTrue(def.noFloat)

        // Mutating ANY pinned field MUST produce a different profileSha256
        val changedReservation = def.copy(boardReservedRamBytes = def.boardReservedRamBytes + 64L)
        assertNotEquals(def.profileSha256, changedReservation.profileSha256)
        assertNotEquals(def.toStorageBudgetConfig().targetProfileId, changedReservation.toStorageBudgetConfig().targetProfileId)

        val mod = listOf(
            ModuleUnit(
                moduleId = "app",
                sources = listOf(
                    SourceUnit(
                        "app/Main.kt",
                        """
                            package app
                            fun main() {
                                gpioInit(25, true)
                                gpioSet(25, readAdc() > 2048)
                                sleepMs(50)
                            }
                        """.trimIndent() + "\n",
                    ),
                ),
            ),
        )
        val sim = PicoSimulator.simulate(
            modules = mod,
            inputs = BoardInputScript(adcSamplesByChannel = mapOf(0 to listOf(3000)), maxSleeps = 1),
            profile = def,
        )
        assertEquals(def.boardId, sim.boardId)
        assertEquals(def.profileSha256, sim.profileSha256)

        val outDir = Files.createTempDirectory("kotl-p8-profile-")
        try {
            val fw = PicoFirmwareBuilder.build(modules = mod, outputDir = outDir, toolchains = toolchains, profile = def)
            assertEquals(def.profileSha256, fw.profile.profileSha256)
            assertTrue(fw.toolchainStatusYaml.contains("profile_sha256: \"${def.profileSha256}\"") || fw.toolchainStatusYaml.contains("profile_sha256: ${def.profileSha256}"))
            val t1 = assertNotNull(fw.tier1)
            val elfMeta = assertNotNull(t1.kotlElfAnalysis.kotlBuildMetadata)
            assertEquals(def.profileSha256, elfMeta.profileSha256)
        } finally {
            outDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun sensorQualificationCoversZeroThreeFourEightSixtyFourThresholdEqualityAndRepeatedBatchesWithoutAccumulation() {
        val sensorLib = ModuleUnit(
            moduleId = "com.example:sensor:1.0.0",
            sources = listOf(
                SourceUnit(
                    "sensor/SensorStats.kt",
                    """
                        package sensor
                        fun countAbove(samples: IntArray, threshold: Int): Int =
                            samples.asSequence().filter { it > threshold }.take(8).count()
                    """.trimIndent() + "\n",
                ),
            ),
        )
        val appMod = ModuleUnit(
            moduleId = "app",
            dependencies = listOf("com.example:sensor:1.0.0"),
            sources = listOf(
                SourceUnit(
                    "app/Main.kt",
                    """
                        package app
                        import sensor.countAbove

                        fun main() {
                            gpioInit(25, true)
                            val samples = IntArray(64)
                            while (true) {
                                for (i in 0 until samples.size) samples[i] = readAdc()
                                writeLed(countAbove(samples, 2048) >= 4)
                                sleepMs(20)
                            }
                        }
                    """.trimIndent() + "\n",
                ),
            ),
        )
        val modules = listOf(sensorLib, appMod)

        // Repeated multi-batch sequence exercising:
        //  0 qualifying (with 64 exact threshold == 2048 values!),
        //  3 qualifying (+ 61 at 2048 -> must stay OFF),
        //  4 qualifying (exact activation threshold -> ON),
        //  8 qualifying (take(8) saturation -> ON),
        // 64 qualifying (all high -> ON),
        //  0 qualifying again (proves LED turns back OFF with zero accumulation across batches!),
        //  3 qualifying again (proves zero residual count accumulation across batches!)
        val batchSpecs = listOf(
            0 to false,
            3 to false,
            4 to true,
            8 to true,
            64 to true,
            0 to false,
            3 to false,
        )
        val allSamples = batchSpecs.flatMap { (qualifying, _) ->
            List(64) { idx ->
                if (idx < qualifying) 2049 + idx else 2048 // exact 2048 MUST NOT qualify for `it > 2048`!
            }
        }
        val script = BoardInputScript(
            adcSamplesByChannel = mapOf(0 to allSamples),
            maxSleeps = batchSpecs.size,
        )

        val sim = PicoSimulator.simulate(modules = modules, inputs = script, profile = Rp2040BoardProfile.DEFINITION)
        val simStop = sim.outcome as ExecutionOutcome.StoppedByLimit

        // Assert exact GPIO init + per-batch (64 ADC reads + 1 LED write + 1 sleepMs(20)) ordering
        val expected = buildList {
            add(BoardEvent.GpioInit(25, true))
            var ticks = 0
            for ((bIdx, pair) in batchSpecs.withIndex()) {
                val base = bIdx * 64
                for (i in 0 until 64) {
                    add(BoardEvent.AdcRead(0, allSamples[base + i]))
                }
                add(BoardEvent.GpioWrite(25, pair.second))
                ticks += 20
                add(BoardEvent.SleepMs(20, ticks))
            }
        }
        assertEquals(expected, simStop.events)
        assertEquals(batchSpecs.size * 64, simStop.events.count { it is BoardEvent.AdcRead })
        assertEquals(batchSpecs.size, simStop.events.count { it is BoardEvent.GpioWrite })
        assertEquals(batchSpecs.size * 20, sim.finalTicksMs)

        // Verify exact parity in Desktop GCC and Clang UBSan!
        val diff = DifferentialTester.runAndVerify(
            modules = modules,
            inputs = script,
            intrinsics = Rp2040BoardProfile.allowedIntrinsics,
            toolchains = toolchains,
            unitName = "p8_sensor_batches",
        )
        assertEquals(simStop, assertNotNull(diff.gccRun).outcome)
        assertEquals(simStop, assertNotNull(diff.ubsanRun).outcome)
    }

    @Test
    fun applicationOnlyVsWholeImageStrictScopeComparisonAndReleaseBlockingGates() {
        val mod = listOf(
            ModuleUnit(
                moduleId = "app",
                sources = listOf(
                    SourceUnit(
                        "app/Main.kt",
                        """
                            package app
                            fun main() {
                                val buf = IntArray(8)
                                for (i in 0 until buf.size) buf[i] = readAdc()
                                writeLed(buf[0] > 2048)
                            }
                        """.trimIndent() + "\n",
                    ),
                ),
            ),
        )
        val outDir = Files.createTempDirectory("kotl-p8-scopes-")
        try {
            val fw = PicoFirmwareBuilder.build(modules = mod, outputDir = outDir, toolchains = toolchains)
            val ir = assertNotNull(fw.compiledIr).module
            val budgets = Rp2040BoardProfile.DEFINITION.toStorageBudgetConfig(fw.actualClangFlags)
            val storageRes = StorageAnalyzer.analyze(ir, budgets, Rp2040BoardProfile.DEFINITION.storageContracts)
            val plan = storageRes.requirePassed()
            val t1 = assertNotNull(fw.tier1)
            val mapText = Files.readString(t1.kotlMapPath)

            // 1. Clean Tier 1 ELF passes WHOLE_IMAGE_STRICT!
            val strictPass = PostLinkEvidenceVerifier.verify(
                module = ir,
                emittedUnit = fw.emittedUnit,
                plan = plan,
                elfAnalysis = t1.kotlElfAnalysis,
                linkerMapText = mapText,
                actualCompilerFlags = fw.actualClangFlags,
                budgets = budgets,
                contracts = Rp2040BoardProfile.DEFINITION.storageContracts,
                policy = Rp2040BoardProfile.DEFINITION.toPostLinkPolicy(evidenceScope = EvidenceScope.WHOLE_IMAGE_STRICT),
                siteReports = storageRes.siteReports,
            )
            assertTrue(strictPass.passed, "Clean Tier 1 ELF should pass WHOLE_IMAGE_STRICT: ${strictPass.diagnostics}")
            assertEquals("whole-image-strict", strictPass.ledger!!.evidenceScope)
            assertStrictYaml12(strictPass.yamlReport, "strictPass.yamlReport")

            // 2. Claiming WHOLE_IMAGE_STRICT while excluding external components -> BLOCKED!
            val invalidStrict = PostLinkEvidenceVerifier.verify(
                module = ir,
                emittedUnit = fw.emittedUnit,
                plan = plan,
                elfAnalysis = t1.kotlElfAnalysis,
                linkerMapText = mapText,
                actualCompilerFlags = fw.actualClangFlags,
                budgets = budgets,
                contracts = Rp2040BoardProfile.DEFINITION.storageContracts,
                policy = Rp2040BoardProfile.DEFINITION.toPostLinkPolicy(
                    evidenceScope = EvidenceScope.WHOLE_IMAGE_STRICT,
                    excludedExternalComponents = listOf("pico_stdlib 1.5.0"),
                ),
                siteReports = storageRes.siteReports,
            )
            assertFalse(invalidStrict.passed, "WHOLE_IMAGE_STRICT must reject excludedExternalComponents")
            assertTrue(invalidStrict.diagnostics.any { it.code == StorageDiagnosticCodes.POST_LINK_ELF_OR_SYMBOL_VIOLATION })

            // 3. Inject an unexplained SDK heap symbol (`malloc`) and an external SDK helper (`pico_sdk_init_clocks`):
            val textSecIdx = t1.kotlElfAnalysis.sections.first { it.name == ".text" }.index
            val sdkHeapSym = ElfSymbolInfo("pico_malloc", 0x10000800L, 24L, 1, 2, textSecIdx, ".text")
            val sdkInitSym = ElfSymbolInfo("pico_sdk_init_clocks", 0x10000820L, 32L, 1, 2, textSecIdx, ".text")
            val elfWithSdk = t1.kotlElfAnalysis.copy(
                definedSymbols = t1.kotlElfAnalysis.definedSymbols + listOf(sdkHeapSym, sdkInitSym),
            )

            // Under WHOLE_IMAGE_STRICT -> BLOCKED on both forbidden SDK heap symbol AND unaccounted SDK code!
            val strictBlocked = PostLinkEvidenceVerifier.verify(
                module = ir,
                emittedUnit = fw.emittedUnit,
                plan = plan,
                elfAnalysis = elfWithSdk,
                linkerMapText = mapText,
                actualCompilerFlags = fw.actualClangFlags,
                budgets = budgets,
                contracts = Rp2040BoardProfile.DEFINITION.storageContracts,
                policy = Rp2040BoardProfile.DEFINITION.toPostLinkPolicy(evidenceScope = EvidenceScope.WHOLE_IMAGE_STRICT),
                siteReports = storageRes.siteReports,
            )
            assertFalse(strictBlocked.passed, "WHOLE_IMAGE_STRICT must block unexplained SDK heap/code symbols")
            assertTrue(strictBlocked.diagnostics.any { it.code == StorageDiagnosticCodes.POST_LINK_ELF_OR_SYMBOL_VIOLATION && "pico_malloc" in it.summary })
            assertTrue(strictBlocked.diagnostics.any { it.code == StorageDiagnosticCodes.POST_LINK_MISSING_STACK_EVIDENCE && "pico_sdk_init_clocks" in it.summary })

            // Under APPLICATION_ONLY naming `pico_stdlib` + prefix `pico_` -> Kotl app passes while SDK symbols are explicitly reported as UNVERIFIED external!
            val appOnly = PostLinkEvidenceVerifier.verify(
                module = ir,
                emittedUnit = fw.emittedUnit,
                plan = plan,
                elfAnalysis = elfWithSdk,
                linkerMapText = mapText,
                actualCompilerFlags = fw.actualClangFlags,
                budgets = budgets,
                contracts = Rp2040BoardProfile.DEFINITION.storageContracts,
                policy = Rp2040BoardProfile.DEFINITION.toPostLinkPolicy(
                    evidenceScope = EvidenceScope.APPLICATION_ONLY,
                    excludedExternalComponents = listOf("pico_stdlib 1.5.0"),
                    excludedExternalSymbolPrefixes = setOf("pico_"),
                ),
                siteReports = storageRes.siteReports,
            )
            assertTrue(appOnly.passed, "APPLICATION_ONLY should verify Kotl code while separating named SDK symbols: ${appOnly.diagnostics}")
            val appLedger = assertNotNull(appOnly.ledger)
            assertEquals("application-only", appLedger.evidenceScope)
            assertTrue(appLedger.unverifiedExternalBehavior.any { "pico_stdlib 1.5.0" in it })
            assertTrue(appLedger.unverifiedExternalBehavior.any { "pico_malloc" in it })
            assertTrue(appLedger.unverifiedExternalBehavior.any { "does NOT certify whole-image" in it })

            // 4. C1: Wildcard/blank/kotl_/soft-float prefixes MUST be rejected immediately by PostLinkPolicy!
            assertFailsWith<IllegalArgumentException> {
                Rp2040BoardProfile.DEFINITION.toPostLinkPolicy(
                    evidenceScope = EvidenceScope.APPLICATION_ONLY,
                    excludedExternalComponents = listOf("pico_stdlib 1.5.0"),
                    excludedExternalSymbolPrefixes = setOf(""),
                )
            }
            assertFailsWith<IllegalArgumentException> {
                Rp2040BoardProfile.DEFINITION.toPostLinkPolicy(
                    evidenceScope = EvidenceScope.APPLICATION_ONLY,
                    excludedExternalComponents = listOf("pico_stdlib 1.5.0"),
                    excludedExternalSymbolPrefixes = setOf("kotl_"),
                )
            }
            assertFailsWith<IllegalArgumentException> {
                Rp2040BoardProfile.DEFINITION.toPostLinkPolicy(
                    evidenceScope = EvidenceScope.APPLICATION_ONLY,
                    excludedExternalComponents = listOf("pico_stdlib 1.5.0"),
                    excludedExternalSymbolPrefixes = setOf("__aeabi_f"),
                )
            }
            assertFailsWith<IllegalArgumentException> {
                Rp2040BoardProfile.DEFINITION.toPostLinkPolicy(
                    evidenceScope = EvidenceScope.APPLICATION_ONLY,
                    excludedExternalComponents = listOf("   "),
                    excludedExternalSymbolPrefixes = setOf("pico_"),
                )
            }

            // APPLICATION_ONLY MUST STILL reject direct `malloc` and Kotl object (.o) referencing `pico_malloc`!
            val directHeapElf = t1.kotlElfAnalysis.copy(
                definedSymbols = t1.kotlElfAnalysis.definedSymbols + ElfSymbolInfo("malloc", 0x10000900L, 16L, 1, 2, textSecIdx, ".text"),
            )
            val appOnlyRejectsDirectHeap = PostLinkEvidenceVerifier.verify(
                module = ir,
                emittedUnit = fw.emittedUnit,
                plan = plan,
                elfAnalysis = directHeapElf,
                linkerMapText = mapText,
                actualCompilerFlags = fw.actualClangFlags,
                budgets = budgets,
                contracts = Rp2040BoardProfile.DEFINITION.storageContracts,
                policy = Rp2040BoardProfile.DEFINITION.toPostLinkPolicy(
                    evidenceScope = EvidenceScope.APPLICATION_ONLY,
                    excludedExternalComponents = listOf("pico_stdlib 1.5.0"),
                    excludedExternalSymbolPrefixes = setOf("pico_"),
                ),
                siteReports = storageRes.siteReports,
            )
            assertFalse(appOnlyRejectsDirectHeap.passed, "Unexplained malloc must still fail APPLICATION_ONLY")

            val rogueKotlObj = t1.kotlObjectAnalysis.copy(
                undefinedSymbols = t1.kotlObjectAnalysis.undefinedSymbols + ElfSymbolInfo("pico_malloc", 0L, 0L, 1, 2, 0, null),
            )
            val appOnlyRejectsKotlObjHeap = PostLinkEvidenceVerifier.verify(
                module = ir,
                emittedUnit = fw.emittedUnit,
                plan = plan,
                elfAnalysis = elfWithSdk,
                linkerMapText = mapText,
                actualCompilerFlags = fw.actualClangFlags,
                budgets = budgets,
                contracts = Rp2040BoardProfile.DEFINITION.storageContracts,
                policy = Rp2040BoardProfile.DEFINITION.toPostLinkPolicy(
                    evidenceScope = EvidenceScope.APPLICATION_ONLY,
                    excludedExternalComponents = listOf("pico_stdlib 1.5.0"),
                    excludedExternalSymbolPrefixes = setOf("pico_"),
                ),
                siteReports = storageRes.siteReports,
                kotlObjectAnalysis = rogueKotlObj,
            )
            assertFalse(appOnlyRejectsKotlObjHeap.passed, "C1: Direct pico_malloc reference in kotl_app.o must fail even under APPLICATION_ONLY")

            // M1: Wrong ELF e_machine must return structured KOTL-XMM-032 rather than crashing with IAE
            val wrongMachineElf = t1.kotlElfAnalysis.copy(machine = ThumbV6mElfAnalyzer.EM_RISCV)
            val wrongMachineRes = PostLinkEvidenceVerifier.verify(
                module = ir,
                emittedUnit = fw.emittedUnit,
                plan = plan,
                elfAnalysis = wrongMachineElf,
                linkerMapText = mapText,
                actualCompilerFlags = fw.actualClangFlags,
                budgets = budgets,
                contracts = Rp2040BoardProfile.DEFINITION.storageContracts,
                policy = Rp2040BoardProfile.DEFINITION.toPostLinkPolicy(),
                siteReports = storageRes.siteReports,
            )
            assertFalse(wrongMachineRes.passed)
            assertTrue(wrongMachineRes.diagnostics.any { it.code == StorageDiagnosticCodes.POST_LINK_ELF_OR_SYMBOL_VIOLATION })

            // 5. Unknown indirect call target MUST block qualification!
            val indirectBlocked = PostLinkEvidenceVerifier.verify(
                module = ir,
                emittedUnit = fw.emittedUnit,
                plan = plan,
                elfAnalysis = t1.kotlElfAnalysis,
                linkerMapText = mapText,
                actualCompilerFlags = fw.actualClangFlags,
                budgets = budgets,
                contracts = Rp2040BoardProfile.DEFINITION.storageContracts,
                policy = Rp2040BoardProfile.DEFINITION.toPostLinkPolicy(
                    evidenceScope = EvidenceScope.WHOLE_IMAGE_STRICT,
                    unknownIndirectCallTargets = setOf("sdk_irq_dispatch_fnptr"),
                ),
                siteReports = storageRes.siteReports,
            )
            assertFalse(indirectBlocked.passed, "Unknown indirect call target must block release qualification")
            assertTrue(indirectBlocked.diagnostics.any { it.code == StorageDiagnosticCodes.POST_LINK_MISSING_STACK_EVIDENCE && "sdk_irq_dispatch_fnptr" in it.summary })
        } finally {
            outDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun watchdogFeedTimeoutInvalidArgAndCleanResetBehaviorMatchAcrossSimulatorGccUbsanAndTier1Elf() {
        // 1. Healthy watchdog loop feeding before timeout passes across Simulator + GCC + Clang UBSan + Tier 1 ELF!
        val healthyWdt = listOf(
            ModuleUnit(
                moduleId = "app",
                sources = listOf(
                    SourceUnit(
                        "app/WatchdogHealthy.kt",
                        """
                            package app
                            var bootTicks = 0
                            fun main() {
                                watchdogEnable(250)
                                bootTicks = 1
                                for (i in 0 until 4) {
                                    writeLed((i and 1) == 0)
                                    sleepMs(100)
                                    watchdogFeed()
                                    bootTicks += 1
                                }
                            }
                        """.trimIndent() + "\n",
                    ),
                ),
            ),
        )
        val healthyDiff = DifferentialTester.runAndVerify(
            modules = healthyWdt,
            inputs = BoardInputScript(),
            intrinsics = Rp2040BoardProfile.allowedIntrinsics,
            toolchains = toolchains,
            unitName = "p8_wdt_healthy",
        )
        val healthyOut = healthyDiff.interpreterOutcome as ExecutionOutcome.Returned
        assertEquals(1, healthyOut.events.count { it is BoardEvent.WatchdogEnable })
        assertEquals(4, healthyOut.events.count { it is BoardEvent.WatchdogFeed })

        // Verify Tier 1 Cortex-M0+ ELF build + strict post-link passes when watchdog intrinsics (incl. mayFault) are used!
        val wdtDir = Files.createTempDirectory("kotl-p8-wdt-elf-")
        try {
            val fw = PicoFirmwareBuilder.build(modules = healthyWdt, outputDir = wdtDir, toolchains = toolchains)
            val ir = assertNotNull(fw.compiledIr).module
            val budgets = Rp2040BoardProfile.DEFINITION.toStorageBudgetConfig(fw.actualClangFlags)
            val storageRes = StorageAnalyzer.analyze(ir, budgets, Rp2040BoardProfile.DEFINITION.storageContracts)
            val plan = storageRes.requirePassed()
            val t1 = assertNotNull(fw.tier1)
            val postLink = PostLinkEvidenceVerifier.verify(
                module = ir,
                emittedUnit = fw.emittedUnit,
                plan = plan,
                elfPath = t1.kotlElfPath,
                mapPath = t1.kotlMapPath,
                actualCompilerFlags = fw.actualClangFlags,
                budgets = budgets,
                contracts = Rp2040BoardProfile.DEFINITION.storageContracts,
                policy = Rp2040BoardProfile.DEFINITION.toPostLinkPolicy(evidenceScope = EvidenceScope.WHOLE_IMAGE_STRICT),
                siteReports = storageRes.siteReports,
            )
            assertTrue(postLink.passed, "Watchdog Tier 1 ELF failed post-link: ${postLink.diagnostics}")
            assertTrue(t1.kotlForbiddenSymbols.isEmpty())
            val runtimeSrc = Files.readString(fw.runtimeCPath)
            assertTrue("watchdog_enable" in runtimeSrc)
            assertTrue("watchdog_update" in runtimeSrc)
        } finally {
            wdtDir.toFile().deleteRecursively()
        }

        // 2. Stalled loop missing watchdogFeed() triggers WATCHDOG_TIMEOUT identically in Simulator, GCC, and Clang UBSan!
        val stalledWdt = listOf(
            ModuleUnit(
                moduleId = "app",
                sources = listOf(
                    SourceUnit(
                        "app/WatchdogStalled.kt",
                        """
                            package app
                            fun main() {
                                watchdogEnable(150)
                                sleepMs(100)
                                sleepMs(100) // elapsed 200ms >= 150ms without feed -> WATCHDOG_TIMEOUT!
                                writeLed(true) // unreachable
                            }
                        """.trimIndent() + "\n",
                    ),
                ),
            ),
        )
        val stalledDiff = DifferentialTester.runAndVerify(
            modules = stalledWdt,
            inputs = BoardInputScript(),
            intrinsics = Rp2040BoardProfile.allowedIntrinsics,
            toolchains = toolchains,
            unitName = "p8_wdt_stalled",
        )
        val stalledFault = stalledDiff.interpreterOutcome as ExecutionOutcome.Faulted
        assertEquals(FaultCategory.WATCHDOG_TIMEOUT, stalledFault.category)
        assertTrue(stalledFault.events.none { it is BoardEvent.GpioWrite }, "Stalled code after watchdog timeout must not execute")

        // 3. Invalid watchdog timeout (0 or > 8388 ms RP2040 hardware max) -> ILLEGAL_ARGUMENT identically across all runtimes!
        //    Max boundary (8388 ms) MUST be accepted!
        val maxBoundaryWdt = listOf(
            ModuleUnit(
                moduleId = "app",
                sources = listOf(
                    SourceUnit("app/MaxWdt.kt", "package app\nfun main() { watchdogEnable(8388); sleepMs(100); watchdogFeed() }\n"),
                ),
            ),
        )
        val maxWdtDiff = DifferentialTester.runAndVerify(
            modules = maxBoundaryWdt,
            inputs = BoardInputScript(),
            intrinsics = Rp2040BoardProfile.allowedIntrinsics,
            toolchains = toolchains,
            unitName = "p8_wdt_max_8388",
        )
        assertTrue(maxWdtDiff.interpreterOutcome is ExecutionOutcome.Returned)

        for (badMs in listOf(0, 8389)) {
            val badArgWdt = listOf(
                ModuleUnit(
                    moduleId = "app",
                    sources = listOf(
                        SourceUnit("app/BadWdt.kt", "package app\nfun main() { watchdogEnable($badMs) }\n"),
                    ),
                ),
            )
            val badArgDiff = DifferentialTester.runAndVerify(
                modules = badArgWdt,
                inputs = BoardInputScript(),
                intrinsics = Rp2040BoardProfile.allowedIntrinsics,
                toolchains = toolchains,
                unitName = "p8_wdt_badarg_$badMs",
            )
            assertEquals(FaultCategory.ILLEGAL_ARGUMENT, (badArgDiff.interpreterOutcome as ExecutionOutcome.Faulted).category)
        }

        // 4. Reset isolation: running across two cold resets starts with fresh globals, fresh clock, and zero stale callbacks!
        val resetApp = listOf(
            ModuleUnit(
                moduleId = "app",
                sources = listOf(
                    SourceUnit(
                        "app/ResetCycle.kt",
                        """
                            package app
                            var counter = 0
                            fun main() {
                                counter += 1
                                registerHandler { counter += 10 }
                                dispatchHandler()
                                clearHandler()
                                writeLed(counter == 11 && ticksMs() == 0)
                                sleepMs(50)
                            }
                        """.trimIndent() + "\n",
                    ),
                ),
            ),
        )
        val resetResults = PicoSimulator.simulateResetSequence(
            modules = resetApp,
            resetRuns = listOf(BoardInputScript(), BoardInputScript()),
            profile = Rp2040BoardProfile.DEFINITION,
        )
        assertEquals(2, resetResults.size)
        for (res in resetResults) {
            val ret = res.outcome as ExecutionOutcome.Returned
            assertEquals(listOf(BoardEvent.GpioWrite(25, true), BoardEvent.SleepMs(50, 50)), ret.events)
        }
    }

    @Test
    fun allFourMatchedCBaselinesPassQualificationWithZeroUnusedLibDeltaAndPortableSizeBounds() {
        val summary = Rp2040QualificationRunner.runQualification(
            profile = Rp2040BoardProfile.DEFINITION,
            toolchains = toolchains,
        )
        assertEquals(4, summary.baselines.size)
        assertEquals(
            listOf("blink", "scalar-arithmetic", "bounded-callbacks", "sequence-pipeline"),
            summary.baselines.map { it.id },
        )
        assertStrictYaml12(summary.reportYaml, "phase8 qualification reportYaml")
        assertTrue("physical_hardware_trace: pending_hardware" in summary.reportYaml)

        for (b in summary.baselines) {
            assertTrue(b.differentialParityVerified, "Differential parity failed for ${b.id}")
            assertTrue(b.wholeImageStrictPassed, "WHOLE_IMAGE_STRICT failed for ${b.id}")
            assertTrue(b.forbiddenSymbols.isEmpty(), "Forbidden symbols in ${b.id}: ${b.forbiddenSymbols}")
            assertEquals(0L, b.unusedLibraryDeltaBytes, "Unused library must add 0 Flash/loadable bytes for ${b.id}")
            assertEquals(0L, b.unusedLibraryMemDeltaBytes, "M5: Unused library must add 0 RAM/.bss bytes for ${b.id}")
            assertTrue(b.sourceMapEntryCount > 0, "Source map entries must be emitted for ${b.id}")
            assertTrue(b.linkerMapSectionCount > 0, "Linker map sections must be parsed for ${b.id}")
            assertTrue(b.functionStackSizes.isNotEmpty(), ".stack_sizes must be recorded for ${b.id}")
            assertTrue(b.mainStackPeakBytes <= Rp2040BoardProfile.MAIN_STACK_RESERVATION_BYTES)
            // CI-portable relative bound (never hardcodes exact Clang-version byte counts!)
            assertTrue(
                b.kotlTotalLoadableBytes <= b.baselineTotalLoadableBytes * 3L + 256L,
                "Kotl ELF size (${b.kotlTotalLoadableBytes}B) too large vs matched C (${b.baselineTotalLoadableBytes}B) for ${b.id}",
            )
            println(
                "RP2040_BASELINE[${b.id}]: kotl=${b.kotlTotalLoadableBytes}B(text=${b.kotlTextBytes}B) " +
                    "c=${b.baselineTotalLoadableBytes}B(text=${b.baselineTextBytes}B) " +
                    "delta=${b.loadableDeltaBytes}B unusedDelta=${b.unusedLibraryDeltaBytes}B " +
                    "peakStack=${b.mainStackPeakBytes}B path=${b.worstStackPath}"
            )
        }

        // Blink parity invariant across Clang versions (within tiny register-allocation variance)
        val blink = summary.baselines.first { it.id == "blink" }
        assertTrue(
            kotlin.math.abs(blink.loadableDeltaBytes) <= 64L,
            "Blink Kotl vs matched C loadable delta unexpectedly large: ${blink.loadableDeltaBytes}B",
        )

        // Update or verify committed baseline archive (M5: verify framing + deterministic digests!)
        val target = repoRoot().resolve("doc/design/baselines/phase8-rp2040-qualification.yaml")
        if (System.getProperty("kotl.updateBaselines") == "true") {
            Files.createDirectories(target.parent)
            Files.write(target, summary.reportYaml.toByteArray(StandardCharsets.UTF_8))
        } else {
            assertTrue(Files.isRegularFile(target), "Missing committed baseline archive: $target")
            val archivedYaml = Files.readString(target, StandardCharsets.UTF_8)
            assertStrictYaml12(archivedYaml, "committed phase8-rp2040-qualification.yaml")
            assertTrue(
                Rp2040BoardProfile.DEFINITION.profileSha256 in archivedYaml,
                "Committed phase8-rp2040-qualification.yaml profile_sha256 drifted from Rp2040BoardProfile.DEFINITION",
            )
            for (b in summary.baselines) {
                assertTrue(b.irSha256 in archivedYaml, "Committed baseline missing ir_sha256 for ${b.id}")
                assertTrue(b.storagePlanSha256 in archivedYaml, "Committed baseline missing storage_plan_sha256 for ${b.id}")
            }
        }
    }

    @Test
    fun changesToSourceProfileContractsOrToolchainFlagsInvalidatePostLinkEvidence() {
        val modV1 = listOf(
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
        val modV2 = listOf(
            ModuleUnit(
                moduleId = "app",
                sources = listOf(
                    SourceUnit(
                        "app/Main.kt",
                        "package app\nfun main() { val b = IntArray(4); b[0] = readAdc(); writeLed(b[0] > 1024) }\n",
                    ),
                ),
            ),
        )
        val d1 = Files.createTempDirectory("kotl-p8-inv-1-")
        val d2 = Files.createTempDirectory("kotl-p8-inv-2-")
        try {
            val def = Rp2040BoardProfile.DEFINITION
            val fw1 = PicoFirmwareBuilder.build(modules = modV1, outputDir = d1, toolchains = toolchains, profile = def)
            val fw2 = PicoFirmwareBuilder.build(modules = modV2, outputDir = d2, toolchains = toolchains, profile = def)

            val ir1 = assertNotNull(fw1.compiledIr).module
            val ir2 = assertNotNull(fw2.compiledIr).module
            val budgets1 = def.toStorageBudgetConfig(fw1.actualClangFlags)
            val plan1 = StorageAnalyzer.analyze(ir1, budgets1, def.storageContracts).requirePassed()
            val t1 = assertNotNull(fw1.tier1)
            val map1 = Files.readString(t1.kotlMapPath)

            // Baseline passes
            assertTrue(
                PostLinkEvidenceVerifier.verify(
                    module = ir1,
                    emittedUnit = fw1.emittedUnit,
                    plan = plan1,
                    elfAnalysis = t1.kotlElfAnalysis,
                    linkerMapText = map1,
                    actualCompilerFlags = fw1.actualClangFlags,
                    budgets = budgets1,
                    contracts = def.storageContracts,
                    policy = def.toPostLinkPolicy(),
                ).passed,
            )

            // 1. Source change invalidates IR & ELF evidence (KOTL-XMM-030)
            val srcInvalid = PostLinkEvidenceVerifier.verify(
                module = ir2,
                emittedUnit = fw2.emittedUnit,
                plan = plan1,
                elfAnalysis = t1.kotlElfAnalysis,
                linkerMapText = map1,
                actualCompilerFlags = fw1.actualClangFlags,
                budgets = budgets1,
                contracts = def.storageContracts,
                policy = def.toPostLinkPolicy(),
            )
            assertFalse(srcInvalid.passed)
            assertTrue(srcInvalid.diagnostics.any { it.code == StorageDiagnosticCodes.POST_LINK_STALE_PLAN })

            // 2. Target profile change invalidates evidence (KOTL-XMM-030)
            val alteredProfile = def.copy(boardReservedRamBytes = def.boardReservedRamBytes + 128L)
            val profileInvalid = PostLinkEvidenceVerifier.verify(
                module = ir1,
                emittedUnit = fw1.emittedUnit,
                plan = plan1,
                elfAnalysis = t1.kotlElfAnalysis,
                linkerMapText = map1,
                actualCompilerFlags = fw1.actualClangFlags,
                budgets = alteredProfile.toStorageBudgetConfig(fw1.actualClangFlags),
                contracts = alteredProfile.storageContracts,
                policy = alteredProfile.toPostLinkPolicy(),
            )
            assertFalse(profileInvalid.passed)
            assertTrue(profileInvalid.diagnostics.any { it.code == StorageDiagnosticCodes.POST_LINK_STALE_PLAN })

            // 3. Runtime contract change invalidates evidence (KOTL-XMM-030) — even if StoragePlan is regenerated without rebuilding ELF (H1)!
            val alteredContracts = def.storageContracts.toMutableMap().apply {
                val old = getValue(StandardStorageContracts.READ_ADC.bindingId)
                put(old.bindingId, old.copy(stackBytes = old.stackBytes + 16L))
            }
            val alteredContractProfile = def.copy(storageContracts = alteredContracts)
            assertNotEquals(def.profileSha256, alteredContractProfile.profileSha256, "H1: Contract change must change profileSha256")
            val contractInvalid = PostLinkEvidenceVerifier.verify(
                module = ir1,
                emittedUnit = fw1.emittedUnit,
                plan = plan1,
                elfAnalysis = t1.kotlElfAnalysis,
                linkerMapText = map1,
                actualCompilerFlags = fw1.actualClangFlags,
                budgets = budgets1,
                contracts = alteredContracts,
                policy = def.toPostLinkPolicy(),
            )
            assertFalse(contractInvalid.passed)
            assertTrue(contractInvalid.diagnostics.any { it.code == StorageDiagnosticCodes.POST_LINK_STALE_PLAN })

            val regeneratedPlanWithOldElf = StorageAnalyzer.analyze(
                module = ir1,
                budgets = alteredContractProfile.toStorageBudgetConfig(fw1.actualClangFlags),
                contracts = alteredContracts,
            ).requirePassed()
            val staleElfAfterContractEdit = PostLinkEvidenceVerifier.verify(
                module = ir1,
                emittedUnit = fw1.emittedUnit,
                plan = regeneratedPlanWithOldElf,
                elfAnalysis = t1.kotlElfAnalysis,
                linkerMapText = map1,
                actualCompilerFlags = fw1.actualClangFlags,
                budgets = alteredContractProfile.toStorageBudgetConfig(fw1.actualClangFlags),
                contracts = alteredContracts,
                policy = alteredContractProfile.toPostLinkPolicy(),
            )
            assertFalse(staleElfAfterContractEdit.passed, "H1: Stale ELF must be rejected after contract change even with regenerated plan!")
            assertTrue(staleElfAfterContractEdit.diagnostics.any { it.code == StorageDiagnosticCodes.POST_LINK_STALE_PLAN })

            // 4. Toolchain compiler flags change (-Os -> -O2) invalidates evidence (KOTL-XMM-030)
            val o2Flags = fw1.actualClangFlags.map { if (it == "-Os") "-O2" else it }
            val flagInvalid = PostLinkEvidenceVerifier.verify(
                module = ir1,
                emittedUnit = fw1.emittedUnit,
                plan = plan1,
                elfAnalysis = t1.kotlElfAnalysis,
                linkerMapText = map1,
                actualCompilerFlags = o2Flags,
                budgets = def.toStorageBudgetConfig(o2Flags),
                contracts = def.storageContracts,
                policy = def.toPostLinkPolicy(),
            )
            assertFalse(flagInvalid.passed)
            assertTrue(flagInvalid.diagnostics.any { it.code == StorageDiagnosticCodes.POST_LINK_STALE_PLAN })
        } finally {
            d1.toFile().deleteRecursively()
            d2.toFile().deleteRecursively()
        }
    }

    @Test
    fun cleanBuildsProduceByteIdenticalEmittedCSourceAndStoragePlanFingerprints() {
        val spec = Rp2040QualificationRunner.standardBaselines().first { it.id == "sequence-pipeline" }
        val d1 = Files.createTempDirectory("kotl-p8-repro-1-")
        val d2 = Files.createTempDirectory("kotl-p8-repro-2-")
        try {
            val b1 = PicoFirmwareBuilder.build(modules = spec.modules, outputDir = d1, toolchains = toolchains)
            val b2 = PicoFirmwareBuilder.build(modules = spec.modules, outputDir = d2, toolchains = toolchains)

            assertEquals(b1.emittedUnit.cSource, b2.emittedUnit.cSource)
            assertEquals(b1.emittedUnit.headerSource, b2.emittedUnit.headerSource)
            assertEquals(b1.emittedUnit.sourceMapYaml, b2.emittedUnit.sourceMapYaml)
            assertEquals(b1.emittedUnit.symbolManifestYaml, b2.emittedUnit.symbolManifestYaml)
            assertEquals(b1.buildReportYaml, b2.buildReportYaml)

            val budgets = Rp2040BoardProfile.DEFINITION.toStorageBudgetConfig(b1.actualClangFlags)
            val p1 = StorageAnalyzer.analyze(b1.compiledIr!!.module, budgets, Rp2040BoardProfile.DEFINITION.storageContracts).requirePassed()
            val p2 = StorageAnalyzer.analyze(b2.compiledIr!!.module, budgets, Rp2040BoardProfile.DEFINITION.storageContracts).requirePassed()
            assertEquals(p1.planFingerprintSha256, p2.planFingerprintSha256)
        } finally {
            d1.toFile().deleteRecursively()
            d2.toFile().deleteRecursively()
        }
    }

    @Test
    fun publicMinimalExamplePassesAndRejectedEscapingExampleProducesKOTLXMM004() {
        val exDir = repoRoot().resolve("doc/examples/rp2040-sensor")
        assertTrue(Files.isDirectory(exDir), "Missing example directory $exDir")

        // 1. Minimal example passes selective :source-index verification (excluding unused JVM-only dumpToDisk)
        //    -> ApprovedModuleBundle -> Simulator -> StorageAnalyzer -> Tier 1 ELF -> PostLinkEvidenceVerifier!
        val libCode = Files.readString(exDir.resolve("sensor-lib/SensorStats.kt"), StandardCharsets.UTF_8).replace("\r\n", "\n")
        val appCode = Files.readString(exDir.resolve("app/Main.kt"), StandardCharsets.UTF_8).replace("\r\n", "\n")

        fun indexInline(moduleId: String, files: Map<String, String>, deps: List<String> = emptyList()): IndexedModuleInput {
            val entries = files.entries.sortedBy { it.key }.map { (p, txt) ->
                val bytes = txt.toByteArray(StandardCharsets.UTF_8)
                SourceFileEntry(p, "main", bytes, txt, ManifestHashes.sha256Hex(bytes))
            }
            return IndexedModuleInput(
                moduleId = moduleId,
                variant = "project-sources",
                archiveSha256 = ManifestHashes.sha256Hex(entries.joinToString("|") { "${it.path}:${it.sha256}" }),
                sourceSets = listOf("main"),
                selectionReason = "example-source",
                dependencies = deps,
                files = entries,
                scannedFiles = entries.map { TolerantKotlinScanner.scan(moduleId, it.path, it.text, it.sha256) },
            )
        }

        val boardStubId = ":rp2040-board-stubs"
        val boardStubs = indexInline(
            boardStubId,
            mapOf("app/BoardStubs.kt" to "package app\nfun readAdc(): Int = 0\nfun writeLed(on: Boolean) {}\n"),
        )
        val sensorIndexed = indexInline("com.example:sensor:1.0.0", mapOf("sensor/SensorStats.kt" to libCode))
        val appIndexed = indexInline(":app", mapOf("app/Main.kt" to appCode), listOf("com.example:sensor:1.0.0", boardStubId))
        val sel = ReachabilityVerifier.verifyConsumption(
            consumerModuleId = ":app",
            modules = listOf(sensorIndexed, boardStubs, appIndexed),
            profile = CompatibilityProfiles.SANDBOX_V1,
            mode = VerificationMode.SELECTIVE,
        )
        assertTrue(sel.success, "Example selective verification failed: ${sel.diagnostics}")
        assertTrue(sel.excludedDeclarationIds.any { "dumpToDisk" in it }, "Expected dumpToDisk excluded")
        val bundle = ApprovedModuleBundle.parse(assertNotNull(sel.approvedBundle).serializeBytes())
        val modules = bundle.toModuleUnits().filter { it.moduleId != boardStubId }.map { u ->
            u.copy(dependencies = u.dependencies.filter { it != boardStubId })
        }

        val outDir = Files.createTempDirectory("kotl-p8-example-")
        try {
            val fw = PicoFirmwareBuilder.build(modules = modules, outputDir = outDir, toolchains = toolchains)
            val ir = assertNotNull(fw.compiledIr).module
            val budgets = Rp2040BoardProfile.DEFINITION.toStorageBudgetConfig(fw.actualClangFlags)
            val storageRes = StorageAnalyzer.analyze(ir, budgets, Rp2040BoardProfile.DEFINITION.storageContracts)
            val plan = storageRes.requirePassed()
            val t1 = assertNotNull(fw.tier1)
            val postLink = PostLinkEvidenceVerifier.verify(
                module = ir,
                emittedUnit = fw.emittedUnit,
                plan = plan,
                elfPath = t1.kotlElfPath,
                mapPath = t1.kotlMapPath,
                actualCompilerFlags = fw.actualClangFlags,
                budgets = budgets,
                contracts = Rp2040BoardProfile.DEFINITION.storageContracts,
                policy = Rp2040BoardProfile.DEFINITION.toPostLinkPolicy(),
                siteReports = storageRes.siteReports,
            )
            assertTrue(postLink.passed, "Public minimal example failed post-link: ${postLink.diagnostics}")
        } finally {
            outDir.toFile().deleteRecursively()
        }

        // 2. Rejected example MUST fail StorageAnalyzer with KOTL-XMM-004 and match archived diagnostics!
        val rejCode = Files.readString(exDir.resolve("rejected/EscapingFrame.kt"), StandardCharsets.UTF_8).replace("\r\n", "\n")
        val rejModules = listOf(
            ModuleUnit("app", listOf(SourceUnit("rejected/EscapingFrame.kt", rejCode))),
        )
        val checkEnv = DifferentialTester.createCheckEnvironment(Rp2040BoardProfile.allowedIntrinsics)
        val graph = KotlFrontendV1.exportModuleGraph(rejModules, checkEnv)
        val compiled = KotlCompilerPipeline.compile(
            graph = graph,
            config = LoweringConfig(
                allowFloatingPoint = false,
                intrinsics = Rp2040BoardProfile.allowedIntrinsics,
                entryFunctionName = "main",
                pruneUnreachableBeforeLowering = true,
                profile = LoweringProfile.PHASE7_IDIOMATIC,
            ),
        )
        val budgets = Rp2040BoardProfile.DEFINITION.toStorageBudgetConfig()
        val rejAnalysis = StorageAnalyzer.analyze(
            module = compiled.module,
            budgets = budgets,
            contracts = Rp2040BoardProfile.DEFINITION.storageContracts,
        )
        assertFalse(rejAnalysis.passed, "Rejected escaping example must fail storage verification!")
        assertTrue(
            rejAnalysis.diagnostics.any { it.code == StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE },
            "Expected KOTL-XMM-004, got ${rejAnalysis.diagnostics}",
        )
        val humanDiag = StorageReportWriter.formatHumanReport(
            title = "Kotl RP2040 Rejected Example (EscapingFrame.kt)",
            result = rejAnalysis,
        )
        val yamlReport = StorageReportWriter.emitYamlReport(
            passed = rejAnalysis.passed,
            plan = rejAnalysis.plan,
            siteReports = rejAnalysis.siteReports,
            diagnostics = rejAnalysis.diagnostics,
        )
        assertStrictYaml12(yamlReport, "rejected expected-report.yaml")

        val diagFile = exDir.resolve("rejected/expected-diagnostic.txt")
        val yamlFile = exDir.resolve("rejected/expected-report.yaml")
        if (System.getProperty("kotl.updateBaselines") == "true") {
            Files.write(diagFile, humanDiag.toByteArray(StandardCharsets.UTF_8))
            Files.write(yamlFile, yamlReport.toByteArray(StandardCharsets.UTF_8))
        } else {
            assertTrue(Files.isRegularFile(diagFile), "Missing archived $diagFile")
            assertTrue(Files.isRegularFile(yamlFile), "Missing archived $yamlFile")
            val archivedDiag = Files.readString(diagFile, StandardCharsets.UTF_8).replace("\r\n", "\n")
            val archivedYaml = Files.readString(yamlFile, StandardCharsets.UTF_8)
            assertStrictYaml12(archivedYaml, "archived expected-report.yaml")
            assertEquals(humanDiag, archivedDiag, "Archived rejected diagnostic drifted from live StorageAnalyzer output!")
            assertEquals(yamlReport, archivedYaml, "Archived rejected YAML report drifted from live StorageAnalyzer output!")
        }
    }
}
