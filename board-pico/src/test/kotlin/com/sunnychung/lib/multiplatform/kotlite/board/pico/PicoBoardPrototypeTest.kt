package com.sunnychung.lib.multiplatform.kotlite.board.pico

import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.BoardEvent
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.BoardInputScript
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.DifferentialTester
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.ExecutionOutcome
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.ToolchainDiscovery
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PicoBoardPrototypeTest {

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

    private val blinkWithUnusedLibraryModules: List<ModuleUnit> = listOf(
        ModuleUnit(
            moduleId = "unrelated_dsp_lib",
            sources = listOf(
                SourceUnit(
                    path = "dsp/Filters.kt",
                    code = """
                    package dsp

                    val FILTER_BIAS: Int = 4096

                    fun movingAverage(buf: IntArray): Int {
                        var sum = 0
                        for (i in 0 until buf.size) {
                            sum += buf[i]
                        }
                        return (sum + FILTER_BIAS) / buf.size
                    }

                    fun clampRange(x: Int, lo: Int, hi: Int): Int =
                        if (x < lo) lo else if (x > hi) hi else x

                    fun unusedFloatScale(x: Double): Double = x * 1.41421356
                    """.trimIndent(),
                ),
            ),
        ),
        ModuleUnit(
            moduleId = "app",
            dependencies = listOf("unrelated_dsp_lib"),
            sources = listOf(
                SourceUnit(
                    path = "app/Blink.kt",
                    code = """
                    package app

                    import dsp.movingAverage
                    import dsp.clampRange
                    import dsp.FILTER_BIAS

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

    private fun assertValidYamlFraming(yaml: String, label: String) {
        val bytes = yaml.toByteArray(StandardCharsets.UTF_8)
        assertTrue(yaml.startsWith("---\n"), "$label must start with '---\\n'")
        assertFalse(bytes.any { it == '\r'.code.toByte() }, "$label must be LF-only (no CR)")
        val tail = bytes.takeLast(4).map { it.toInt() and 0xFF }
        assertEquals(listOf(0x2e, 0x2e, 0x2e, 0x0a), tail, "$label must end with exact bytes 2e 2e 2e 0a")
    }

    @Test
    fun simulatorAndDesktopGccAndClangUbsanProduceIdenticalTracesForBlinkAndAdcThreshold() {
        val adcSmokeModules = listOf(
            ModuleUnit(
                moduleId = "app",
                sources = listOf(
                    SourceUnit(
                        path = "app/AdcBlink.kt",
                        code = """
                        package app

                        val LED_PIN: Int = 25
                        val ADC_THRESHOLD: Int = 2048

                        fun computePeriodMs(sample: Int): Int =
                            if (sample >= ADC_THRESHOLD) 100 else 300

                        fun main() {
                            gpioInit(LED_PIN, true)
                            var state = false
                            while (true) {
                                val sample = adcRead(0)
                                state = !state
                                gpioSet(LED_PIN, state)
                                sleepMs(computePeriodMs(sample))
                            }
                        }
                        """.trimIndent(),
                    ),
                ),
            ),
        )
        val inputs = BoardInputScript(
            adcSamplesByChannel = mapOf(0 to listOf(512, 2500, 1800, 3900, 2048)),
            maxSleeps = 5,
        )

        val sim = PicoSimulator.simulate(adcSmokeModules, inputs = inputs)
        val diff = DifferentialTester.runAndVerify(
            modules = adcSmokeModules,
            inputs = inputs,
            intrinsics = Rp2040BoardProfile.allowedIntrinsics,
            unitName = "pico_adc_smoke",
        )

        assertEquals(sim.outcome, diff.interpreterOutcome)
        assertNotNull(diff.gccRun)
        assertNotNull(diff.ubsanRun)
        assertEquals(sim.outcome, diff.gccRun!!.outcome)
        assertEquals(sim.outcome, diff.ubsanRun!!.outcome)

        val stopped = sim.outcome as ExecutionOutcome.StoppedByLimit
        assertEquals(1 + 5 * 3, stopped.events.size)
        assertEquals(BoardEvent.GpioInit(25, true), stopped.events[0])
        assertEquals(BoardEvent.SleepMs(300, 300), stopped.events[3])
        assertEquals(BoardEvent.SleepMs(100, 400), stopped.events[6])
        assertEquals(300 + 100 + 300 + 100 + 100, sim.finalTicksMs)
    }

    @Test
    fun tier1CortexM0PlusCrossCompileAndLinkComparesKotlVsMatchedCAndProvesZeroUnusedLibraryDelta() {
        val toolchains = ToolchainDiscovery.discover()
        assertTrue(toolchains.hasThumbV6mTier1, "Expected Clang + ld.lld for Cortex-M0+ Thumb-1 Tier 1 on this host")

        val dirClean = Files.createTempDirectory("kotl-pico-clean-")
        val dirUnusedLib = Files.createTempDirectory("kotl-pico-unused-lib-")
        try {
            val cleanBuild = PicoFirmwareBuilder.build(
                modules = minimalBlinkModules,
                outputDir = dirClean,
                baselineCSource = PicoFirmwareBuilder.MATCHED_BASELINE_BLINK_C,
                toolchains = toolchains,
            )
            val unusedLibBuild = PicoFirmwareBuilder.build(
                modules = blinkWithUnusedLibraryModules,
                outputDir = dirUnusedLib,
                baselineCSource = PicoFirmwareBuilder.MATCHED_BASELINE_BLINK_C,
                toolchains = toolchains,
            )

            val t1Clean = assertNotNull(cleanBuild.tier1)
            val t1Unused = assertNotNull(unusedLibBuild.tier1)
            val baseElf = assertNotNull(t1Clean.baselineElfAnalysis)
            val baseObj = assertNotNull(t1Clean.baselineObjectAnalysis)
            val kotlElf = t1Clean.kotlElfAnalysis
            val kotlObj = t1Clean.kotlObjectAnalysis
            val unusedElf = t1Unused.kotlElfAnalysis

            // 1. Verify real ARM ELF32 Cortex-M0+ Thumb-1 machine & RP2040 FLASH entry
            assertEquals(40, kotlElf.machine) // EM_ARM
            assertTrue(kotlElf.entryAddress >= Rp2040BoardProfile.FLASH_ORIGIN)
            assertTrue(kotlElf.textBytes > 0)
            assertTrue(kotlElf.totalLoadableBytes > 0)
            assertTrue(baseElf.textBytes > 0)

            // 2. Verify ZERO malloc/free/printf/soft-float (__aeabi_f*, __aeabi_d*) symbols in blink ELF!
            assertTrue(t1Clean.kotlForbiddenSymbols.isEmpty(), "Forbidden symbols in Kotl ELF: ${t1Clean.kotlForbiddenSymbols}")
            assertTrue(t1Clean.baselineForbiddenSymbols.isEmpty(), "Forbidden symbols in C baseline ELF: ${t1Clean.baselineForbiddenSymbols}")
            assertTrue(kotlElf.undefinedSymbols.isEmpty(), "Linked RP2040 ELF must have zero undefined symbols: ${kotlElf.undefinedSymbols}")
            assertTrue(baseElf.undefinedSymbols.isEmpty(), "Linked baseline ELF must have zero undefined symbols: ${baseElf.undefinedSymbols}")

            // 3. Verify LLVM `.stack_sizes` frames decoded cleanly AND unused runtime hooks were GC'd (H2)!
            assertTrue(kotlElf.stackFrames.any { it.functionName == "kotl_main" }, "Expected kotl_main in .stack_sizes: ${kotlElf.stackFrames}")
            assertTrue(baseElf.stackFrames.any { it.functionName == "kotl_main" }, "Expected kotl_main in baseline .stack_sizes: ${baseElf.stackFrames}")
            val unusedRuntimeHooks = setOf("kotl_board_adc_read", "kotl_board_gpio_get", "kotl_board_ticks_ms")
            val elfSymNames = kotlElf.definedSymbols.map { it.name }.toSet()
            val elfStackNames = kotlElf.stackFrames.map { it.functionName }.toSet()
            for (hook in unusedRuntimeHooks) {
                assertFalse(hook in elfSymNames, "Unused runtime hook '$hook' should be GC'd from minimal blink ELF")
                assertFalse(hook in elfStackNames, "Unused runtime hook '$hook' should not remain in .stack_sizes")
            }

            // 4. CRITICAL SIZE GATE: Adding unused import + unrelated multi-function library -> EXACT 0-BYTE LOADABLE DELTA!
            assertEquals(kotlElf.textBytes, unusedElf.textBytes, "textBytes delta must be 0")
            assertEquals(kotlElf.rodataBytes, unusedElf.rodataBytes, "rodataBytes delta must be 0")
            assertEquals(kotlElf.dataBytes, unusedElf.dataBytes, "dataBytes delta must be 0")
            assertEquals(kotlElf.bssBytes, unusedElf.bssBytes, "bssBytes delta must be 0")
            assertEquals(kotlElf.totalLoadableBytes, unusedElf.totalLoadableBytes, "totalLoadableBytes delta must be 0")
            assertFalse(unusedElf.definedSymbols.any { it.name.contains("movingAverage") || it.name.contains("clampRange") || it.name.contains("FILTER_BIAS") })
            assertTrue(unusedLibBuild.emittedUnit.symbolManifestYaml.contains("movingAverage"))
            assertTrue(unusedLibBuild.emittedUnit.symbolManifestYaml.contains("pruned_symbols:"))

            // 5. Verify generated Pico SDK 1.5.0 CMake project & honest Tier 2 / hardware YAML framing
            assertTrue(Files.isRegularFile(cleanBuild.cmakeListsPath))
            assertTrue(Files.isRegularFile(cleanBuild.picoSdkImportPath))
            assertTrue(Files.isRegularFile(cleanBuild.runtimeCPath))
            assertTrue(Files.isRegularFile(t1Clean.kotlMapPath))
            val cmakeText = String(Files.readAllBytes(cleanBuild.cmakeListsPath), StandardCharsets.UTF_8)
            assertTrue(cmakeText.contains("pico_sdk_init()"))
            assertTrue(cmakeText.contains("kotl_app"))
            assertTrue(cmakeText.contains("baseline_c_blink"))

            assertValidYamlFraming(cleanBuild.toolchainStatusYaml, "pico-toolchain-status.yaml")
            assertValidYamlFraming(cleanBuild.buildReportYaml, "pico-build-report.yaml")
            assertValidYamlFraming(cleanBuild.emittedUnit.sourceMapYaml, "kotl_app.sourcemap.yaml")
            assertValidYamlFraming(cleanBuild.emittedUnit.symbolManifestYaml, "kotl_app.symbols.yaml")
            assertTrue(cleanBuild.toolchainStatusYaml.contains("hardware_rp2040_trace: pending_hardware"))
            if (toolchains.armNoneEabiGcc == null) {
                assertEquals("unavailable", cleanBuild.tier2.status)
                assertTrue(cleanBuild.toolchainStatusYaml.contains("tier2_pico_sdk_link:"))
                assertTrue(cleanBuild.toolchainStatusYaml.contains("unavailable"))
            }

            // Print exact verified Cortex-M0+ Thumb-1 measurements to test stdout for inspection & reporting!
            println(
                """
                |=== RP2040 Cortex-M0+ Thumb-1 Tier 1 Measurements ===
                |Kotl kotl_app.o:       text=${kotlObj.textBytes}B rodata=${kotlObj.rodataBytes}B data=${kotlObj.dataBytes}B bss=${kotlObj.bssBytes}B stack=${kotlObj.stackFrames}
                |Baseline baseline.o:   text=${baseObj.textBytes}B rodata=${baseObj.rodataBytes}B data=${baseObj.dataBytes}B bss=${baseObj.bssBytes}B stack=${baseObj.stackFrames}
                |Kotl kotl_app.elf:     text=${kotlElf.textBytes}B rodata=${kotlElf.rodataBytes}B data=${kotlElf.dataBytes}B bss=${kotlElf.bssBytes}B loadable=${kotlElf.totalLoadableBytes}B stack=${kotlElf.stackFrames}
                |Baseline baseline.elf: text=${baseElf.textBytes}B rodata=${baseElf.rodataBytes}B data=${baseElf.dataBytes}B bss=${baseElf.bssBytes}B loadable=${baseElf.totalLoadableBytes}B stack=${baseElf.stackFrames}
                |Kotl+UnusedLib .elf:   text=${unusedElf.textBytes}B rodata=${unusedElf.rodataBytes}B data=${unusedElf.dataBytes}B bss=${unusedElf.bssBytes}B loadable=${unusedElf.totalLoadableBytes}B delta=${unusedElf.totalLoadableBytes - kotlElf.totalLoadableBytes}B
                |Tier 2 status:         ${cleanBuild.tier2.status} (${cleanBuild.tier2.reason})
                """.trimMargin()
            )
        } finally {
            dirClean.toFile().deleteRecursively()
            dirUnusedLib.toFile().deleteRecursively()
        }
    }

    @Test
    fun tier1CortexM0PlusBuildsIntArrayWindowedAdcAppWithZeroHeapOrLibcExternalSymbols() {
        val toolchains = ToolchainDiscovery.discover()
        assertTrue(toolchains.hasThumbV6mTier1)
        val windowedModules = listOf(
            ModuleUnit(
                moduleId = "app",
                sources = listOf(
                    SourceUnit(
                        path = "app/WindowedAdc.kt",
                        code = """
                        package app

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
                                gpioSet(25, avg >= 2048)
                                sleepMs(100)
                            }
                        }
                        """.trimIndent(),
                    ),
                ),
            ),
        )

        val dir = Files.createTempDirectory("kotl-pico-windowed-")
        try {
            val build = PicoFirmwareBuilder.build(
                modules = windowedModules,
                outputDir = dir,
                baselineCSource = null,
                toolchains = toolchains,
            )
            val t1 = assertNotNull(build.tier1)
            assertTrue(t1.kotlForbiddenSymbols.isEmpty(), "Forbidden symbols: ${t1.kotlForbiddenSymbols}")
            assertTrue(t1.kotlElfAnalysis.undefinedSymbols.isEmpty(), "Undefined symbols in ELF: ${t1.kotlElfAnalysis.undefinedSymbols}")
            assertFalse(
                t1.kotlObjectAnalysis.undefinedSymbols.any { it.name.contains("memset") || it.name.contains("memclr") },
                "Zero-init loop must remain freestanding without external memset/__aeabi_memclr4: ${t1.kotlObjectAnalysis.undefinedSymbols}",
            )
            assertTrue(t1.kotlElfAnalysis.stackFrames.any { it.functionName == "kotl_main" && it.stackBytes >= 16 })
            println(
                "WindowedAdc .elf: text=${t1.kotlElfAnalysis.textBytes}B rodata=${t1.kotlElfAnalysis.rodataBytes}B " +
                    "data=${t1.kotlElfAnalysis.dataBytes}B bss=${t1.kotlElfAnalysis.bssBytes}B " +
                    "loadable=${t1.kotlElfAnalysis.totalLoadableBytes}B stack=${t1.kotlElfAnalysis.stackFrames}"
            )
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun h2AndH7ElfAnalyzerDecodesSharedTextStackSizesViaRelocationsAndRejectsCorruptElfs() {
        // H2: Compile two functions WITHOUT -ffunction-sections so both share `.text`, verifying
        // `ThumbV6mElfAnalyzer` resolves exact function names via `.rel.stack_sizes` (R_ARM_ABS32)!
        val toolchains = ToolchainDiscovery.discover()
        assertTrue(toolchains.hasThumbV6mTier1)
        val clang = toolchains.clang!!
        val dir = Files.createTempDirectory("kotl-elf-rel-test-")
        try {
            val src = dir.resolve("shared_text.c")
            val obj = dir.resolve("shared_text.o")
            Files.write(
                src,
                """
                #include <stdint.h>
                int32_t fn_alpha(int32_t x) {
                    volatile int32_t buf[4];
                    buf[x & 3] = x;
                    return buf[0] + buf[3];
                }
                int32_t fn_beta(int32_t x) {
                    volatile int32_t buf[8];
                    buf[x & 7] = x;
                    return buf[0] + buf[7];
                }
                """.trimIndent().toByteArray(StandardCharsets.UTF_8),
            )
            val res = ToolchainDiscovery.runProcess(
                command = listOf(
                    clang.path.toString(),
                    "--target=thumbv6m-none-eabi",
                    "-mcpu=cortex-m0plus",
                    "-mthumb",
                    "-ffreestanding",
                    "-std=c11",
                    "-Os",
                    "-fstack-size-section",
                    "-Wall", "-Wextra", "-Werror",
                    "-c", src.toString(),
                    "-o", obj.toString(),
                ),
                workingDir = dir,
                prependPathDirs = clang.extraPathDirs,
            )
            assertEquals(0, res.exitCode, "Shared-text compile failed: ${res.stderr}")
            val analysis = ThumbV6mElfAnalyzer.analyze(obj)
            val byName = analysis.stackFrames.associateBy { it.functionName }
            assertTrue("fn_alpha" in byName, "Expected fn_alpha in ${analysis.stackFrames}")
            assertTrue("fn_beta" in byName, "Expected fn_beta in ${analysis.stackFrames}")
            assertTrue(byName.getValue("fn_alpha").stackBytes >= 16)
            assertTrue(byName.getValue("fn_beta").stackBytes >= 32)
            assertTrue(byName.getValue("fn_beta").stackBytes > byName.getValue("fn_alpha").stackBytes)

            // H7: Truncated / corrupt ELF binaries fail closed with IllegalArgumentException
            val validBytes = Files.readAllBytes(obj)
            assertFailsWith<IllegalArgumentException> { ThumbV6mElfAnalyzer.analyze(ByteArray(16)) }
            assertFailsWith<IllegalArgumentException> { ThumbV6mElfAnalyzer.analyze(validBytes.copyOf(validBytes.size / 2)) }
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
