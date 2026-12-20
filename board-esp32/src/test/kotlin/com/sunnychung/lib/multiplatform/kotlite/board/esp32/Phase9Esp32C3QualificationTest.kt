package com.sunnychung.lib.multiplatform.kotlite.board.esp32

import com.sunnychung.lib.multiplatform.kotlite.board.pico.ElfSymbolInfo
import com.sunnychung.lib.multiplatform.kotlite.board.pico.EvidenceScope
import com.sunnychung.lib.multiplatform.kotlite.board.pico.PostLinkEvidenceVerifier
import com.sunnychung.lib.multiplatform.kotlite.board.pico.ThumbV6mElfAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.DiscoveredToolchains
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.ToolchainDiscovery
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageDiagnosticCodes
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

class Phase9Esp32C3QualificationTest {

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

    private fun esp32TelemetryAppModule(): ModuleUnit = ModuleUnit(
        moduleId = "app",
        sources = listOf(
            SourceUnit(
                path = "app/Esp32Telemetry.kt",
                code = """
                    package app

                    var cbDispatches = 0
                    var reconnectCycles = 0
                    var enqueuedOk = 0
                    var backpressureDrops = 0
                    var drainRecoveries = 0

                    fun main(): Int {
                        val statusLedPin = 8
                        val initWeight = 1
                        val reconnectWeight = 1
                        var sampleSeq = 0

                        registerHandler { cbDispatches += initWeight }

                        for (iter in 0 until 160) {
                            val ev = netPollEvent()
                            if (ev == 2) {
                                clearHandler()
                                gpioSet(statusLedPin, false)
                                if (wifiReconnect()) {
                                    reconnectCycles += 1
                                    gpioSet(statusLedPin, true)
                                    registerHandler { cbDispatches += reconnectWeight }
                                    dispatchHandler()
                                }
                            } else if (ev == 4) {
                                drainRecoveries += 1
                                dispatchHandler()
                                traceEvent(40, netQueueDepth())
                            } else if (ev == 3) {
                                dispatchHandler()
                                sampleSeq += 1
                                if (netTryEnqueue(1, sampleSeq)) {
                                    enqueuedOk += 1
                                } else {
                                    backpressureDrops += 1
                                }
                                if (netTryEnqueue(2, sampleSeq + 1000)) {
                                    enqueuedOk += 1
                                } else {
                                    backpressureDrops += 1
                                }
                            } else {
                                if (wifiConnected()) {
                                    dispatchHandler()
                                    if (netTryEnqueue(3, iter)) {
                                        enqueuedOk += 1
                                    } else {
                                        backpressureDrops += 1
                                    }
                                }
                            }
                            if ((iter and 7) == 0) {
                                watchdogFeed()
                            }
                            sleepMs(10)
                        }

                        clearHandler()
                        traceEvent(98, ticksMs())
                        traceEvent(99, cbDispatches)
                        return cbDispatches
                    }
                """.trimIndent() + "\n",
            ),
        ),
    )

    private fun unusedDspAndFloatModule(): ModuleUnit = ModuleUnit(
        moduleId = "unrelated_esp32_dsp_lib",
        sources = listOf(
            SourceUnit(
                path = "dsp/UnusedEsp32Lib.kt",
                code = """
                    package dsp

                    val UNUSED_FILTER_GAIN: Int = 8192

                    fun unusedMovingSum(buf: IntArray): Int {
                        var acc = 0
                        for (i in 0 until buf.size) {
                            acc += buf[i]
                        }
                        return acc + UNUSED_FILTER_GAIN
                    }

                    fun unusedFloatScale(x: Double): Double = x * 1.41421356
                """.trimIndent() + "\n",
            ),
        ),
    )

    @Test
    fun esp32c3ProfileAndResourceBudgetEnforceEspIdfByteUnitsCapabilitiesAndRefuseWholeImageClaim() {
        val def = Esp32C3BoardProfile.DEFINITION
        assertEquals("esp32c3-devkitm1", def.boardId)
        assertEquals("ESP32-C3", def.chip)
        assertEquals("ESP32-C3-DevKitM-1", def.boardName)
        assertEquals("riscv32-single-core", def.supportedCore)
        assertEquals("esp-idf", def.sdkName)
        assertEquals("v5.3.2", def.sdkVersion)
        assertEquals("riscv32-unknown-none-elf", def.targetTriple)
        assertEquals("rv32imc", def.cpu)
        assertEquals("ilp32-little-endian-rv32imc", def.abi)
        assertEquals(ThumbV6mElfAnalyzer.EM_RISCV, def.elfMachine)
        assertEquals(243, def.elfMachine)
        assertTrue(def.noFloat)
        assertEquals(16L, def.stackAlignmentBytes)
        assertEquals(144L, def.isrEntryOverheadBytes)
        assertEquals(0x4200_0000L, def.flashOrigin)
        assertEquals(4L * 1024L * 1024L, def.flashSizeBytes)
        assertEquals(0x3FC8_0000L, def.sramOrigin)
        assertEquals(384L * 1024L, def.sramSizeBytes)
        assertEquals(65_536L, def.boardReservedRamBytes)
        assertFalse(def.allowWholeImageStrict)
        assertEquals(1, def.dmaBanks.size)
        assertEquals("ESP32C3_INTERNAL_DMA_SRAM", def.dmaBanks[0].name)
        assertEquals(0x3FC8_0000L, def.dmaBanks[0].startAddr)
        assertEquals(384L * 1024L, def.dmaBanks[0].sizeBytes)

        // Mutating any pinned field changes profileSha256
        assertNotEquals(def.profileSha256, def.copy(isrEntryOverheadBytes = 160L).profileSha256)
        assertNotEquals(def.profileSha256, def.copy(allowWholeImageStrict = true).profileSha256)

        // Memory capabilities: MALLOC_CAP_SPIRAM MUST be 0 (ESP32-C3 has no PSRAM!)
        val memCaps = Esp32MemoryCapabilitiesBudget()
        assertEquals(0L, memCaps.spiramBytes)
        assertEquals(409_600L, memCaps.internalSramTotalBytes)
        assertEquals(327_680L, memCaps.internalDramAvailableBytes)
        assertEquals(131_072L, memCaps.dmaCapablePoolBytes)
        assertFailsWith<IllegalArgumentException> {
            Esp32MemoryCapabilitiesBudget(spiramBytes = 4096L)
        }
        assertFailsWith<IllegalArgumentException> {
            Esp32MemoryCapabilitiesBudget(dmaCapablePoolBytes = 400_000L)
        }
        assertFailsWith<IllegalArgumentException> {
            Esp32MemoryCapabilitiesBudget(internalDramAvailableBytes = 500_000L)
        }

        // Task stack budget: enforces ESP-IDF BYTES (not vanilla FreeRTOS words), peak + margin + trap, 16-byte alignment
        val smallBudget = EspIdfTaskStackBudget.computeForVerifiedPeak(192L)
        assertEquals(StackDepthUnit.ESP_IDF_BYTES, smallBudget.sdkUnits)
        assertEquals(2048L, smallBudget.configuredTaskStackBytes)
        assertEquals(0L, smallBudget.configuredTaskStackBytes % 16L)

        val largerBudget = EspIdfTaskStackBudget.computeForVerifiedPeak(1024L)
        assertEquals(2704L, largerBudget.configuredTaskStackBytes) // 1024 + 1536 + 144 = 2704 (already 16B aligned)
        assertEquals(0L, largerBudget.configuredTaskStackBytes % 16L)

        // Reject vanilla FreeRTOS word units
        assertFailsWith<IllegalArgumentException> {
            EspIdfTaskStackBudget(
                verifiedKotlPeakStackBytes = 128L,
                configuredTaskStackBytes = 2048L,
                sdkUnits = StackDepthUnit.VANILLA_FREERTOS_WORDS,
            )
        }
        // Reject task stack below minimum or below verified peak + margin + RV32 trap
        assertFailsWith<IllegalArgumentException> {
            EspIdfTaskStackBudget(
                verifiedKotlPeakStackBytes = 128L,
                configuredTaskStackBytes = 1024L,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            EspIdfTaskStackBudget.computeForVerifiedPeak(
                verifiedKotlPeakStackBytes = 1024L,
                configuredTaskStackBytes = 2048L, // < 2704 B required!
            )
        }
        // Reject non-16-byte-aligned task stack
        assertFailsWith<IllegalArgumentException> {
            EspIdfTaskStackBudget(
                verifiedKotlPeakStackBytes = 128L,
                configuredTaskStackBytes = 2056L,
            )
        }

        // External SDK heap accounting NEVER claims whole-image leak freedom
        val sdkHeap = Esp32ExternalSdkHeapAccounting()
        assertFalse(sdkHeap.wholeImageLeakFreedomClaimed)
        assertFailsWith<IllegalArgumentException> {
            Esp32ExternalSdkHeapAccounting(wholeImageLeakFreedomClaimed = true)
        }

        // Subsystem accounting fits in internal DRAM, checks MALLOC_CAP_DMA pool, avoids queue double-counting, and FAILS CLOSED on overflow
        val validAccounting = Esp32SubsystemAccounting(
            kotlStaticRamBytes = 512L,
            taskStackBudget = smallBudget,
            maxDriverCallbackSlots = 0,
            boundedEventQueueCapacity = 16,
            queueIncludedInStaticRam = true,
        )
        assertEquals(8L, validAccounting.eventQueueEntryBytes)
        assertEquals(128L, validAccounting.boundedEventQueueBytes)
        assertEquals(384L, validAccounting.kotlNonQueueStaticRamBytes)
        assertTrue(validAccounting.dramHeadroomBytes > 0L)
        assertTrue(validAccounting.dmaPoolHeadroomBytes >= 0L)
        assertTrue(validAccounting.totalWifiDmaBuffersBytes <= memCaps.dmaCapablePoolBytes)
        assertTrue(validAccounting.totalAccountedDramBytes <= memCaps.internalDramAvailableBytes)
        assertFailsWith<IllegalArgumentException> {
            Esp32SubsystemAccounting(
                kotlStaticRamBytes = 250_000L, // overflows 320 KiB internal DRAM once stacks+Wi-Fi+lwIP+SDK heap are added
                taskStackBudget = smallBudget,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            Esp32SubsystemAccounting(
                kotlStaticRamBytes = 512L,
                taskStackBudget = smallBudget,
                wifiTxBuffersBytes = 100_000L, // overflows 128 KiB MALLOC_CAP_DMA pool (H2)
            )
        }

        // CRITICAL (C2): Both Esp32C3BoardProfile AND BoardTargetDefinition MUST refuse EvidenceScope.WHOLE_IMAGE_STRICT!
        assertFailsWith<IllegalArgumentException> {
            Esp32C3BoardProfile.toPostLinkPolicy(EvidenceScope.WHOLE_IMAGE_STRICT)
        }
        assertFailsWith<IllegalArgumentException> {
            Esp32C3BoardProfile.DEFINITION.toPostLinkPolicy(EvidenceScope.WHOLE_IMAGE_STRICT)
        }
        val defDefaultPolicy = Esp32C3BoardProfile.DEFINITION.toPostLinkPolicy(
            excludedExternalComponents = listOf("freertos (ESP-IDF v5.3.2)"),
        )
        assertEquals(EvidenceScope.APPLICATION_ONLY, defDefaultPolicy.evidenceScope)
        val appOnlyPolicy = Esp32C3BoardProfile.toPostLinkPolicy(EvidenceScope.APPLICATION_ONLY)
        assertEquals(EvidenceScope.APPLICATION_ONLY, appOnlyPolicy.evidenceScope)
        assertEquals(ThumbV6mElfAnalyzer.EM_RISCV, appOnlyPolicy.expectedElfMachine)
        assertTrue(appOnlyPolicy.excludedExternalComponents.any { it.startsWith("freertos") })
        assertTrue(appOnlyPolicy.excludedExternalComponents.any { it.startsWith("esp_wifi") })
        assertTrue(appOnlyPolicy.excludedExternalComponents.any { it.startsWith("lwip") })
        assertTrue(appOnlyPolicy.excludedExternalComponents.any { it.startsWith("newlib-nano") })
    }

    @Test
    fun reconnectsRepeatedCallbacksAndBackpressureUnderLoadMatchAcrossInterpreterGccAndClangUbsan() {
        val appModules = listOf(esp32TelemetryAppModule())
        // Pattern: [MSG_RX, DISCONNECTED, MSG_RX, NONE, MSG_RX] repeated 40x (200 events)
        // With 160 polls and drainEveryPolls=11: ~29 disconnect/reconnect cycles, 160 callback dispatches,
        // repeated bounded queue saturation (cap=4) + backpressure rejection + drain recovery!
        val eventPattern = listOf(
            Esp32NetEventCode.MSG_RX,
            Esp32NetEventCode.DISCONNECTED,
            Esp32NetEventCode.MSG_RX,
            Esp32NetEventCode.NONE,
            Esp32NetEventCode.MSG_RX,
        )
        val scriptedEvents = List(40) { eventPattern }.flatten()
        val script = Esp32LoadScript(
            queueCapacity = 4,
            drainEveryPolls = 11,
            events = scriptedEvents,
            maxPolls = 0,
            initialWifiConnected = true,
        )

        val diff = Esp32ReconnectSimulator.runAndVerify(
            modules = appModules,
            script = script,
            toolchains = toolchains,
            unitName = "p9_esp32c3_reconnect_load",
        )

        val interpRet = diff.interpreterOutcome as Esp32ExecutionOutcome.Returned
        val cbDispatches = interpRet.value as Int
        assertTrue(cbDispatches >= 100, "Expected >= 100 repeated callback dispatches, got $cbDispatches")
        assertTrue(diff.metrics.reconnectCount >= 25, "Expected >= 25 disconnect/reconnect cycles, got ${diff.metrics.reconnectCount}")
        assertTrue(diff.metrics.enqueuedCount > 0, "Expected non-zero successful enqueues")
        assertTrue(diff.metrics.backpressureRejectCount > 0, "Expected non-zero bounded queue backpressure rejections")
        assertTrue(diff.metrics.drainCount > 0, "Expected non-zero periodic queue drain recoveries")
        assertEquals(script.queueCapacity, diff.metrics.maxObservedQueueDepth, "Queue depth must saturate at capacity without exceeding it")
        assertTrue(
            interpRet.events.filterIsInstance<Esp32Event.NetEnqueued>().all { it.queueDepth in 1..script.queueCapacity },
            "Every NetEnqueued depth must remain strictly within 1..queueCapacity",
        )
        assertTrue(
            interpRet.events.filterIsInstance<Esp32Event.NetBackpressureReject>().all { it.queueDepth == script.queueCapacity },
            "Every NetBackpressureReject must occur strictly at queueCapacity",
        )
        assertTrue(diff.metrics.watchdogFeedCount >= 20, "Expected periodic watchdog feeds during telemetry loop")

        // Verify exact event parity across Desktop GCC and Desktop Clang UBSan when toolchains are present
        if (toolchains.hasDesktopGcc) {
            val gccRun = assertNotNull(diff.gccRun)
            assertEquals(diff.interpreterOutcome, gccRun.outcome, "Desktop GCC trace diverged from interpreter")
        }
        if (toolchains.hasDesktopUbsan) {
            val ubsanRun = assertNotNull(diff.ubsanRun)
            assertEquals(diff.interpreterOutcome, ubsanRun.outcome, "Desktop Clang UBSan trace diverged from interpreter")
            assertTrue(ubsanRun.rawStderr.isBlank(), "Clang UBSan stderr must be clean")
        }

        // Verify bounded callback slot storage plan passed with zero leaks (1 static callback slot)
        assertTrue(diff.storagePlan.obligationsVerified)
        assertEquals(1, diff.compiledIr.module.callbackSlots.size)
        println(
            "ESP32C3_LOAD_TEST: dispatches=$cbDispatches reconnects=${diff.metrics.reconnectCount} " +
                "enqueued=${diff.metrics.enqueuedCount} bpRejects=${diff.metrics.backpressureRejectCount} " +
                "drains=${diff.metrics.drainCount} maxDepth=${diff.metrics.maxObservedQueueDepth}/${script.queueCapacity}",
        )
    }

    @Test
    fun espIdfComponentGenerationAndRealRiscv32Tier1ElfVerificationWithZeroUnusedLibDelta() {
        val appMod = esp32TelemetryAppModule()
        val unusedLib = unusedDspAndFloatModule()
        val modules = listOf(appMod)
        val modulesWithUnused = listOf(
            unusedLib,
            appMod.copy(dependencies = appMod.dependencies + unusedLib.moduleId),
        )

        val loadScript = Esp32LoadScript(
            queueCapacity = 4,
            drainEveryPolls = 11,
            events = List(40) {
                listOf(
                    Esp32NetEventCode.MSG_RX,
                    Esp32NetEventCode.DISCONNECTED,
                    Esp32NetEventCode.MSG_RX,
                    Esp32NetEventCode.NONE,
                    Esp32NetEventCode.MSG_RX,
                )
            }.flatten(),
            maxPolls = 0,
            initialWifiConnected = true,
        )
        val diff = Esp32ReconnectSimulator.runAndVerify(
            modules = modules,
            script = loadScript,
            toolchains = toolchains,
            unitName = "p9_esp32c3_component_diff",
        )

        // C1: Missing Tier 1 Clang + ld.lld must FAIL CLOSED and leave zero unverified artifacts on disk!
        val missingDir = Files.createTempDirectory("kotl-p9-esp32c3-failclosed-")
        try {
            val missingTc = DiscoveredToolchains(
                hostOs = "test-no-clang",
                gcc = null,
                clang = null,
                ldLld = null,
                llvmAr = null,
                cmake = null,
                armNoneEabiGcc = null,
                picoSdkPath = null,
            )
            assertFailsWith<IllegalStateException> {
                Esp32ComponentBuilder.build(
                    modules = modules,
                    outputDir = missingDir,
                    toolchains = missingTc,
                    requireTier1PostLink = true,
                )
            }
            assertFalse(Files.exists(missingDir.resolve("components")), "Fail-closed build must not leave components/ on disk")
            assertFalse(Files.exists(missingDir.resolve("esp32c3-qualification-report.yaml")), "Fail-closed build must not leave report on disk")
        } finally {
            missingDir.toFile().deleteRecursively()
        }

        val outDir = Files.createTempDirectory("kotl-p9-esp32c3-")
        try {
            val build = Esp32ComponentBuilder.build(
                modules = modules,
                outputDir = outDir,
                unusedLibraryModules = modulesWithUnused,
                toolchains = toolchains,
                boundedQueueCapacity = 16,
                differentialResult = diff,
            )

            // 1. Verify ESP-IDF v5.3.2 component files & _Static_assert byte-unit task configuration
            assertTrue(Files.isRegularFile(build.cmakeListsPath))
            assertTrue(Files.isRegularFile(build.kconfigPath))
            assertTrue(Files.isRegularFile(build.headerPath))
            assertTrue(Files.isRegularFile(build.appCPath))
            assertTrue(Files.isRegularFile(build.runtimeCPath))
            assertTrue(Files.isRegularFile(build.taskCPath))
            assertTrue(Files.isRegularFile(build.qualificationReportPath))

            val cmake = Files.readString(build.cmakeListsPath, StandardCharsets.UTF_8)
            assertTrue(
                """idf_component_register(SRCS "kotl_app.c" "kotl_esp32_runtime.c" "kotl_esp32_task.c" INCLUDE_DIRS "include" REQUIRES freertos esp_system esp_wifi esp_netif esp_event driver esp_timer)""" in cmake,
                "Expected exact ESP-IDF idf_component_register declaration (including esp_system) in CMakeLists.txt",
            )

            val kconfig = Files.readString(build.kconfigPath, StandardCharsets.UTF_8)
            assertTrue("config KOTL_APP_TASK_STACK_BYTES" in kconfig)
            assertTrue("config KOTL_APP_TASK_PRIORITY" in kconfig)
            assertTrue("config KOTL_NET_QUEUE_CAPACITY" in kconfig)
            assertTrue("BYTES" in kconfig)

            val runtimeC = Files.readString(build.runtimeCPath, StandardCharsets.UTF_8)
            assertTrue("#ifdef ESP_PLATFORM" in runtimeC)
            val sdkconfigIdx = runtimeC.indexOf("#include \"sdkconfig.h\"")
            val queueCapIfndefIdx = runtimeC.indexOf("#ifndef CONFIG_KOTL_NET_QUEUE_CAPACITY")
            assertTrue(sdkconfigIdx in 0 until queueCapIfndefIdx, "sdkconfig.h must be included before CONFIG_KOTL_NET_QUEUE_CAPACITY fallback (C4)")
            assertTrue("esp_wifi_connect()" in runtimeC)
            assertTrue("kotl_esp32_post_event(" in runtimeC)
            assertTrue("kotl_esp32_net_try_dequeue(" in runtimeC)
            assertTrue(".note.kotl.build" in runtimeC)

            assertEquals(1, build.subsystemAccounting.maxDriverCallbackSlots)
            assertEquals(8L, build.subsystemAccounting.eventQueueEntryBytes)
            assertTrue(build.subsystemAccounting.queueIncludedInStaticRam)

            val taskC = Files.readString(build.taskCPath, StandardCharsets.UTF_8)
            assertTrue("xTaskCreate(" in taskC)
            assertTrue("KOTL_APP_TASK_STACK_BYTES," in taskC)
            assertTrue("_Static_assert(KOTL_APP_TASK_STACK_BYTES >= KOTL_VERIFIED_PEAK_STACK_BYTES" in taskC)
            assertTrue("_Static_assert((KOTL_APP_TASK_STACK_BYTES % 16u) == 0u" in taskC)

            // 2. Verify REAL RISC-V rv32imc Tier 1 ELF32, SHT_RELA .stack_sizes, 0 forbidden symbols, 0 unused-lib delta
            val t1 = assertNotNull(build.tier1, "Tier 1 Clang + ld.lld required for ESP32-C3 RV32IMC verification")
            assertEquals(ThumbV6mElfAnalyzer.EM_RISCV, t1.kotlObjectAnalysis.machine)
            assertEquals(ThumbV6mElfAnalyzer.EM_RISCV, t1.kotlElfAnalysis.machine)
            assertEquals(243, t1.kotlElfAnalysis.machine)

            // Both ET_REL (SHT_RELA R_RISCV_32) and ET_EXEC .stack_sizes decode cleanly with resolved symbols!
            assertTrue(t1.kotlObjectAnalysis.stackFrames.isNotEmpty(), "kotl_app.o must contain decoded SHT_RELA .stack_sizes")
            assertTrue(t1.kotlObjectAnalysis.stackFrames.all { it.resolvedSymbol }, "All kotl_app.o .stack_sizes must resolve")
            assertTrue(t1.kotlObjectAnalysis.stackFrames.any { it.functionName == "kotl_main" })
            assertTrue(t1.kotlElfAnalysis.stackFrames.isNotEmpty(), "kotl_app.elf must contain decoded linked .stack_sizes")
            assertTrue(t1.kotlElfAnalysis.stackFrames.all { it.resolvedSymbol }, "All kotl_app.elf .stack_sizes must resolve")
            assertTrue(t1.kotlElfAnalysis.stackFrames.any { it.functionName == "_start" })
            assertTrue(t1.kotlElfAnalysis.stackFrames.any { it.functionName == "kotl_main" })

            // Zero forbidden heap/allocator/RISC-V soft-float symbols in BOTH kotl_app.o and kotl_app.elf!
            assertTrue(t1.kotlObjectForbiddenSymbols.isEmpty(), "Forbidden symbols in kotl_app.o: ${t1.kotlObjectForbiddenSymbols}")
            assertTrue(t1.kotlElfForbiddenSymbols.isEmpty(), "Forbidden symbols in kotl_app.elf: ${t1.kotlElfForbiddenSymbols}")

            // Zero unused-library Flash AND RAM delta!
            assertEquals(0L, t1.unusedLibraryDeltaBytes, "Unused library must add 0 Flash/loadable bytes on RV32IMC")
            assertEquals(0L, t1.unusedLibraryMemDeltaBytes, "Unused library must add 0 RAM/.bss bytes on RV32IMC")

            // PostLinkEvidenceVerifier passed strictly under APPLICATION_ONLY naming all ESP-IDF SDK components
            assertTrue(t1.postLinkResult.passed, "ESP32-C3 APPLICATION_ONLY post-link failed: ${t1.postLinkResult.diagnostics}")
            val ledger = assertNotNull(t1.postLinkResult.ledger)
            assertEquals(EvidenceScope.APPLICATION_ONLY.wireValue, ledger.evidenceScope)
            assertTrue(ledger.unverifiedExternalBehavior.any { "freertos (ESP-IDF v5.3.2)" in it })
            assertTrue(ledger.unverifiedExternalBehavior.any { "esp_wifi (ESP-IDF v5.3.2)" in it })
            assertTrue(ledger.unverifiedExternalBehavior.any { "lwip (ESP-IDF v5.3.2)" in it })
            assertTrue(ledger.unverifiedExternalBehavior.any { "newlib-nano (ESP-IDF v5.3.2)" in it })
            assertTrue(ledger.unverifiedExternalBehavior.any { "does NOT certify whole-image" in it })

            // 3. Verify APPLICATION_ONLY separation vs fail-closed rules on real RV32IMC ELF:
            val ir = build.compiledIr.module
            val budgets = build.profile.toStorageBudgetConfig(build.actualClangFlags)
            val mapText = Files.readString(t1.kotlMapPath, StandardCharsets.UTF_8)
            val textSecIdx = t1.kotlElfAnalysis.sections.first { it.name == ".text" }.index
            val appPolicy = Esp32C3BoardProfile.toPostLinkPolicy(EvidenceScope.APPLICATION_ONLY)

            // 3a. Injecting ESP-IDF SDK `pvPortMalloc` + `esp_wifi_init` separates them into unverifiedExternalBehavior
            val elfWithEspSdk = t1.kotlElfAnalysis.copy(
                definedSymbols = t1.kotlElfAnalysis.definedSymbols + listOf(
                    ElfSymbolInfo("pvPortMalloc", 0x4200_2000L, 48L, 1, 2, textSecIdx, ".text"),
                    ElfSymbolInfo("esp_wifi_init", 0x4200_2040L, 64L, 1, 2, textSecIdx, ".text"),
                ),
            )
            val sdkSeparated = PostLinkEvidenceVerifier.verify(
                module = ir,
                emittedUnit = build.emittedUnit,
                plan = build.storagePlan,
                elfAnalysis = elfWithEspSdk,
                linkerMapText = mapText,
                actualCompilerFlags = build.actualClangFlags,
                budgets = budgets,
                contracts = build.profile.storageContracts,
                policy = appPolicy,
                callerSlotFunctions = ir.callerSlotFunctionIds,
                kotlObjectAnalysis = t1.kotlObjectAnalysis,
            )
            assertTrue(sdkSeparated.passed, "ESP-IDF SDK symbols should separate cleanly under APPLICATION_ONLY: ${sdkSeparated.diagnostics}")
            val sdkLedger = assertNotNull(sdkSeparated.ledger)
            assertTrue(sdkLedger.unverifiedExternalBehavior.any { "pvPortMalloc" in it })
            assertTrue(sdkLedger.unverifiedExternalBehavior.any { "esp_wifi_init" in it })

            // 3b. Direct `malloc` in linked ELF MUST FAIL CLOSED even under APPLICATION_ONLY!
            val elfWithMalloc = t1.kotlElfAnalysis.copy(
                definedSymbols = t1.kotlElfAnalysis.definedSymbols +
                    ElfSymbolInfo("malloc", 0x4200_2100L, 32L, 1, 2, textSecIdx, ".text"),
            )
            val mallocRejected = PostLinkEvidenceVerifier.verify(
                module = ir,
                emittedUnit = build.emittedUnit,
                plan = build.storagePlan,
                elfAnalysis = elfWithMalloc,
                linkerMapText = mapText,
                actualCompilerFlags = build.actualClangFlags,
                budgets = budgets,
                contracts = build.profile.storageContracts,
                policy = appPolicy,
                callerSlotFunctions = ir.callerSlotFunctionIds,
                kotlObjectAnalysis = t1.kotlObjectAnalysis,
            )
            assertFalse(mallocRejected.passed, "Direct malloc must FAIL CLOSED under ESP32-C3 APPLICATION_ONLY")
            assertTrue(mallocRejected.diagnostics.any { it.code == StorageDiagnosticCodes.POST_LINK_ELF_OR_SYMBOL_VIOLATION && "malloc" in it.summary })

            // 3c. Direct `heap_caps_malloc` in `kotl_app.o` MUST FAIL CLOSED even under APPLICATION_ONLY!
            val rogueKotlObj = t1.kotlObjectAnalysis.copy(
                undefinedSymbols = t1.kotlObjectAnalysis.undefinedSymbols +
                    ElfSymbolInfo("heap_caps_malloc", 0L, 0L, 1, 2, 0, null),
            )
            val objHeapRejected = PostLinkEvidenceVerifier.verify(
                module = ir,
                emittedUnit = build.emittedUnit,
                plan = build.storagePlan,
                elfAnalysis = elfWithEspSdk,
                linkerMapText = mapText,
                actualCompilerFlags = build.actualClangFlags,
                budgets = budgets,
                contracts = build.profile.storageContracts,
                policy = appPolicy,
                callerSlotFunctions = ir.callerSlotFunctionIds,
                kotlObjectAnalysis = rogueKotlObj,
            )
            assertFalse(objHeapRejected.passed, "kotl_app.o referencing heap_caps_malloc must FAIL CLOSED even under APPLICATION_ONLY")
            assertTrue(objHeapRejected.diagnostics.any { it.code == StorageDiagnosticCodes.POST_LINK_ELF_OR_SYMBOL_VIOLATION && "heap_caps_malloc" in it.summary })

            // 3d. RISC-V soft-float helper (`__addsf3`) MUST FAIL CLOSED!
            val softFloatElf = t1.kotlElfAnalysis.copy(
                definedSymbols = t1.kotlElfAnalysis.definedSymbols +
                    ElfSymbolInfo("__addsf3", 0x4200_2200L, 32L, 1, 2, textSecIdx, ".text"),
            )
            val softFloatRejected = PostLinkEvidenceVerifier.verify(
                module = ir,
                emittedUnit = build.emittedUnit,
                plan = build.storagePlan,
                elfAnalysis = softFloatElf,
                linkerMapText = mapText,
                actualCompilerFlags = build.actualClangFlags,
                budgets = budgets,
                contracts = build.profile.storageContracts,
                policy = appPolicy,
                callerSlotFunctions = ir.callerSlotFunctionIds,
                kotlObjectAnalysis = t1.kotlObjectAnalysis,
            )
            assertFalse(softFloatRejected.passed, "RISC-V soft-float symbol __addsf3 must FAIL CLOSED")
            assertTrue(softFloatRejected.diagnostics.any { it.code == StorageDiagnosticCodes.POST_LINK_ELF_OR_SYMBOL_VIOLATION && "__addsf3" in it.summary })

            // 4. Verify strict LF-only YAML 1.2 framing (2e 2e 2e 0a) and honest status fields
            assertStrictYaml12(build.qualificationReportYaml, "esp32c3-qualification-report.yaml")
            assertTrue("evidence_scope: application-only" in build.qualificationReportYaml)
            assertTrue("whole_image_leak_freedom_claimed: false" in build.qualificationReportYaml)
            assertTrue("sdk_units: esp-idf-bytes" in build.qualificationReportYaml)
            assertTrue("MALLOC_CAP_SPIRAM: 0" in build.qualificationReportYaml)
            assertTrue("forbidden_symbols: []" in build.qualificationReportYaml)
            assertTrue("physical_esp32c3_hardware_trace: pending_hardware" in build.qualificationReportYaml)
            if (build.tier2.status == "unavailable") {
                assertTrue(
                    "tier2_esp_idf_build: unavailable (ESP-IDF v5.3.2 idf.py / IDF_PATH not found)" in build.qualificationReportYaml,
                    "Expected honest unavailable ESP-IDF Tier 2 report line",
                )
            }

            println(
                "ESP32C3_RV32IMC_ELF: text=${t1.kotlElfAnalysis.textBytes}B rodata=${t1.kotlElfAnalysis.rodataBytes}B " +
                    "data=${t1.kotlElfAnalysis.dataBytes}B bss=${t1.kotlElfAnalysis.bssBytes}B " +
                    "unusedDelta=${t1.unusedLibraryDeltaBytes}B/${t1.unusedLibraryMemDeltaBytes}B " +
                    "peakStack=${ledger.mainStackPeakBytes}B taskStack=${build.taskStackBudget.configuredTaskStackBytes}B(${build.taskStackBudget.sdkUnits.wireValue})",
            )

            // 5. Update or verify committed baseline archive (H4: fail closed if baseline file is missing!)
            val target = repoRoot().resolve("doc/design/baselines/phase9-esp32c3-qualification.yaml")
            if (System.getProperty("kotl.updateBaselines") == "true") {
                Files.createDirectories(target.parent)
                Files.write(target, build.qualificationReportYaml.toByteArray(StandardCharsets.UTF_8))
            } else {
                assertTrue(Files.isRegularFile(target), "Missing committed ESP32-C3 baseline archive: $target")
                val archived = Files.readString(target, StandardCharsets.UTF_8)
                assertStrictYaml12(archived, "committed phase9-esp32c3-qualification.yaml")
                assertTrue(build.profile.profileSha256 in archived, "Committed ESP32-C3 baseline profile_sha256 drifted")
                assertTrue(build.storagePlan.irFingerprintSha256 in archived, "Committed ESP32-C3 baseline missing ir_sha256")
                assertTrue(build.storagePlan.planFingerprintSha256 in archived, "Committed ESP32-C3 baseline missing storage_plan_sha256")
            }
        } finally {
            outDir.toFile().deleteRecursively()
        }
    }
}
