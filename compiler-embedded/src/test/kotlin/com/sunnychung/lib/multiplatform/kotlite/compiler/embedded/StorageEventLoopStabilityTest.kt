package com.sunnychung.lib.multiplatform.kotlite.compiler.embedded

import com.sunnychung.lib.multiplatform.kotlite.compiler.KotlCompilerPipeline
import com.sunnychung.lib.multiplatform.kotlite.compiler.LoweringConfig
import com.sunnychung.lib.multiplatform.kotlite.compiler.StandardBoardIntrinsics
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageBudgetConfig
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StoragePlanValidator
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageScopeKind
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import java.nio.charset.StandardCharsets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class StorageEventLoopStabilityTest {

    @Test
    fun longRunningEventLoop250IterationsVerifiesReusableScratchStableLiveSetAndMatchesInterpreterGccAndUbsan() {
        val modules = listOf(
            ModuleUnit(
                moduleId = "app",
                sources = listOf(
                    SourceUnit(
                        path = "app/EventLoop250.kt",
                        code = """
                        package app

                        fun processWindow(buf: IntArray, seed: Int): Int {
                            // Verify fresh zero-initialization on every single loop iteration!
                            var preSum = 0
                            for (i in 0 until buf.size) {
                                preSum += buf[i]
                            }
                            if (preSum != 0) {
                                return -999
                            }
                            for (i in 0 until buf.size) {
                                buf[i] = (seed + i) and 0xFF
                            }
                            var total = 0
                            for (i in 0 until buf.size) {
                                total += buf[i]
                            }
                            return total
                        }

                        fun main() {
                            gpioInit(25, true)
                            var iter = 0
                            while (true) {
                                val scratch = IntArray(64)
                                val sample = adcRead(0)
                                val total = processWindow(scratch, sample + iter)
                                gpioSet(25, (total and 1) == 0)
                                traceEvent(iter, total)
                                iter++
                                sleepMs(10)
                            }
                        }
                        """.trimIndent(),
                    ),
                ),
            ),
        )

        // 1. Verify storage plan + independent validator + human & YAML reports
        val checkEnv = DifferentialTester.createCheckEnvironment(StandardBoardIntrinsics.ALL)
        val graph = KotlFrontendV1.exportModuleGraph(modules, checkEnv)
        val compiled = KotlCompilerPipeline.compile(
            graph = graph,
            config = LoweringConfig(
                allowFloatingPoint = false,
                intrinsics = StandardBoardIntrinsics.ALL,
                pruneUnreachableBeforeLowering = true,
            ),
        )
        val flags = listOf("-std=c11", "-Os", "-Wall", "-Wextra", "-Werror")
        val budgets = StorageBudgetConfig(compilerFlags = flags)
        val analysis = StorageAnalyzer.analyze(compiled.module, budgets = budgets, compilerFlags = flags)
        assertTrue(analysis.passed, "Long-running loop storage analysis failed: ${analysis.diagnostics}")
        val plan = assertNotNull(analysis.plan)
        val scratchAlloc = plan.allocations.single { it.siteId.contains("slot_0") }
        assertEquals(StorageScopeKind.ITERATION_SCRATCH, scratchAlloc.scope)
        assertEquals(256L, scratchAlloc.sizeBytes)
        assertTrue(scratchAlloc.zeroInitializedOnReuse)

        val validation = StoragePlanValidator.validate(compiled.module, plan, budgets = budgets, compilerFlags = flags)
        assertTrue(validation.passed, "Independent validator failed: ${validation.diagnostics}")

        val human = StorageReportWriter.formatHumanReport("EventLoop250", analysis)
        val yaml = StorageReportWriter.emitYamlReport(analysis)
        assertTrue(human.contains("Status: VERIFIED"))
        assertTrue(human.contains("ITERATION_SCRATCH"))
        assertTrue(yaml.startsWith("---\n"))
        val yamlBytes = yaml.toByteArray(StandardCharsets.UTF_8)
        assertFalse(yamlBytes.any { it == '\r'.code.toByte() }, "YAML must be LF-only")
        assertEquals(listOf(0x2e, 0x2e, 0x2e, 0x0a), yamlBytes.takeLast(4).map { it.toInt() and 0xFF })

        // 2. Execute 250 iterations differentially across :interpreter, GCC, and Clang UBSan!
        val adcTrace = List(250) { i -> (i * 37) and 0xFFF }
        val diff = DifferentialTester.runAndVerify(
            modules = modules,
            inputs = BoardInputScript(
                adcSamplesByChannel = mapOf(0 to adcTrace),
                maxSleeps = 250,
            ),
            intrinsics = StandardBoardIntrinsics.ALL,
            unitName = "kotl_event_loop_250",
        )
        val stopped = diff.interpreterOutcome as ExecutionOutcome.StoppedByLimit
        val traces = stopped.events.filterIsInstance<BoardEvent.Trace>()
        assertEquals(250, traces.size)
        // Every single iteration saw fresh zero-initialized IntArray(64) (never -999)!
        assertTrue(traces.all { it.value > 0 }, "Expected fresh zero-initialization across all 250 iterations")
        val gccRun = assertNotNull(diff.gccRun)
        val ubsanRun = assertNotNull(diff.ubsanRun)
        assertEquals(diff.interpreterOutcome, gccRun.outcome)
        assertEquals(diff.interpreterOutcome, ubsanRun.outcome)
    }
}
