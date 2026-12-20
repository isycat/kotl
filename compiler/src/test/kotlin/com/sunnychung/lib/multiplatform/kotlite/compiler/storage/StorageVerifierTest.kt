package com.sunnychung.lib.multiplatform.kotlite.compiler.storage

import com.sunnychung.lib.multiplatform.kotlite.compiler.IntrinsicContract
import com.sunnychung.lib.multiplatform.kotlite.compiler.IntrinsicDeclarations
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrArraySlot
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrAtom
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrBlock
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrExpr
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrFunction
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrLocal
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrModule
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrParam
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrStmt
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrTempDecl
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrTerminator
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrType
import com.sunnychung.lib.multiplatform.kotlite.compiler.KotlCompilerPipeline
import com.sunnychung.lib.multiplatform.kotlite.compiler.StandardBoardIntrinsics
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceSpan
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StorageVerifierTest {

    private fun span(file: String = "Test.kt", line: Int = 1, col: Int = 1): SourceSpan =
        SourceSpan(file, line, col, line, col + 1)

    private fun embeddedCheckEnv(): ExecutionEnvironment =
        ExecutionEnvironment.trusted {
            install(AllStdLibModules { })
            IntrinsicDeclarations.registerForChecking(this, StandardBoardIntrinsics.ALL)
        }

    private fun compileKotl(code: String, filename: String = "Main.kt"): IrModule {
        val graph = KotlFrontendV1.exportModuleGraph(
            modules = listOf(ModuleUnit("app", listOf(SourceUnit(filename, code)))),
            environment = embeddedCheckEnv(),
        )
        return KotlCompilerPipeline.compile(graph).module
    }

    @Test
    fun pollingLoopIntArray64IsVerifiedAsReusableIterationScratchAndPassesIndependentValidator() {
        val module = compileKotl(
            """
            package app

            fun sumSamples(buf: IntArray): Int {
                var acc = 0
                for (i in 0 until buf.size) {
                    acc += buf[i]
                }
                return acc
            }

            fun main() {
                gpioInit(25, true)
                while (true) {
                    val samples = IntArray(64)
                    for (i in 0 until samples.size) {
                        samples[i] = adcRead(0)
                    }
                    val total = sumSamples(samples)
                    gpioSet(25, total > 1000)
                    sleepMs(50)
                }
            }
            """.trimIndent(),
            filename = "SensorLoop.kt",
        )

        val flags = listOf("-Os", "-fstack-size-section")
        val budgets = StorageBudgetConfig(compilerFlags = flags)
        val result = StorageAnalyzer.analyze(module, budgets = budgets, compilerFlags = flags)
        assertTrue(result.passed, "Expected polling loop IntArray(64) to pass, diagnostics=${result.diagnostics}")
        val plan = assertNotNull(result.plan)

        val arrAlloc = plan.allocations.single { it.siteId.contains("slot_0") }
        assertEquals(StorageScopeKind.ITERATION_SCRATCH, arrAlloc.scope)
        assertEquals(256L, arrAlloc.sizeBytes)
        assertEquals(4L, arrAlloc.alignmentBytes)
        assertEquals(0L, arrAlloc.offsetBytes)
        assertTrue(arrAlloc.zeroInitializedOnReuse, "Loop scratch must preserve fresh zero-initialization")
        assertNotNull(arrAlloc.reusableSlotGroup)
        assertEquals(256L, plan.peakScratchBytes)
        assertTrue(plan.obligationsVerified)

        // All three obligations satisfied on every per-site report
        assertTrue(result.siteReports.isNotEmpty())
        for (sr in result.siteReports) {
            assertTrue(sr.obligations.allSatisfied, "Site ${sr.origin.siteId} obligations failed: ${sr.obligations}")
            assertTrue(sr.obligations.safeAccess.satisfied)
            assertTrue(sr.obligations.reclamation.satisfied)
            assertTrue(sr.obligations.capacity.satisfied)
        }

        // Independent StoragePlanValidator must verify cleanly
        val validation = StoragePlanValidator.validate(module, plan, budgets = budgets, compilerFlags = flags)
        assertTrue(validation.passed, "Independent validator failed: ${validation.diagnostics}")
    }

    @Test
    fun multiFunctionCallGraphExactCapacityPassesAndOneByteOverFailsClosedWithXmm012() {
        val module = compileKotl(
            """
            package app

            val SCALE: Int = 3
            var lastTotal: Int = 0

            fun accumulate(buf: IntArray, factor: Int): Int {
                var sum = 0
                for (i in 0 until buf.size) {
                    sum += buf[i] * factor
                }
                return sum
            }

            fun main(): Int {
                val frame = IntArray(8)
                for (i in 0 until frame.size) {
                    frame[i] = i + 1
                }
                val res = accumulate(frame, SCALE)
                lastTotal = res
                return res
            }
            """.trimIndent(),
            filename = "BudgetCheck.kt",
        )

        // First measure exact requirements
        val baseline = StorageAnalyzer.analyze(module)
        assertTrue(baseline.passed, "Baseline failed: ${baseline.diagnostics}")
        val bp = assertNotNull(baseline.plan)
        assertTrue(bp.peakStaticBytes == 8L, "Expected 2 Int globals = 8B static, got ${bp.peakStaticBytes}")
        assertTrue(bp.maxEstimatedIrFrameBytes >= 32L)

        // EXACT capacity budgets (== required bytes) MUST PASS!
        val exactTotalRam = bp.peakStaticBytes + bp.maxEstimatedIrFrameBytes
        val exactBudgets = StorageBudgetConfig(
            maxStaticRamBytes = bp.peakStaticBytes,
            maxScratchBytes = bp.peakScratchBytes,
            maxStackBytes = bp.maxEstimatedIrFrameBytes,
            maxTotalRamBytes = exactTotalRam,
        )
        val exactRes = StorageAnalyzer.analyze(module, budgets = exactBudgets)
        assertTrue(exactRes.passed, "Exact capacity (== budget) must PASS: ${exactRes.diagnostics}")
        val exactPlan = assertNotNull(exactRes.plan)
        val exactVal = StoragePlanValidator.validate(module, exactPlan, budgets = exactBudgets)
        assertTrue(exactVal.passed, "Independent validator exact capacity must PASS: ${exactVal.diagnostics}")

        // +1 byte over static RAM budget MUST FAIL with KOTL-XMM-012!
        val overStatic = StorageAnalyzer.analyze(
            module,
            budgets = exactBudgets.copy(maxStaticRamBytes = bp.peakStaticBytes - 1L),
        )
        assertFalse(overStatic.passed)
        assertTrue(overStatic.diagnostics.any { it.code == "KOTL-XMM-012" }, "Expected KOTL-XMM-012: ${overStatic.diagnostics}")

        // +1 byte over stack budget MUST FAIL with KOTL-XMM-012!
        val overStack = StorageAnalyzer.analyze(
            module,
            budgets = exactBudgets.copy(maxStackBytes = bp.maxEstimatedIrFrameBytes - 1L),
        )
        assertFalse(overStack.passed)
        assertTrue(overStack.diagnostics.any { it.code == "KOTL-XMM-012" }, "Expected KOTL-XMM-012: ${overStack.diagnostics}")

        // +1 byte over total RAM budget MUST FAIL with KOTL-XMM-012!
        val overTotal = StorageAnalyzer.analyze(
            module,
            budgets = exactBudgets.copy(maxTotalRamBytes = exactTotalRam - 1L),
        )
        assertFalse(overTotal.passed)
        assertTrue(overTotal.diagnostics.any { it.code == "KOTL-XMM-012" }, "Expected KOTL-XMM-012: ${overTotal.diagnostics}")
    }

    @Test
    fun callerProvidedResultSlotPassesWithoutSilentCopyWhileReturningLocalFrameRejectsXmm004() {
        val spAlloc = span("Maker.kt", 4)
        val spRet = span("Maker.kt", 6)
        val makerFn = IrFunction(
            id = "app.makeFrame",
            kotlinName = "makeFrame",
            moduleId = "app",
            packageName = "app",
            params = emptyList(),
            returnType = IrType.IntArray(4),
            locals = emptyList(),
            temps = listOf(IrTempDecl(0, IrType.IntArray(4))),
            arraySlots = listOf(IrArraySlot(0, 4, spAlloc)),
            blocks = listOf(
                IrBlock(
                    id = 0,
                    label = "entry",
                    statements = listOf(
                        IrStmt.AllocIntArray(slotId = 0, length = 4, destTempId = 0, span = spAlloc),
                    ),
                    terminator = IrTerminator.Return(IrAtom.TempRef(0, IrType.IntArray(4)), spRet),
                )
            ),
            isEntry = false,
            span = span("Maker.kt", 3),
        )
        val mainFn = IrFunction(
            id = "app.main",
            kotlinName = "main",
            moduleId = "app",
            packageName = "app",
            params = emptyList(),
            returnType = IrType.UNIT,
            locals = emptyList(),
            temps = listOf(IrTempDecl(0, IrType.IntArray(4))),
            arraySlots = emptyList(),
            blocks = listOf(
                IrBlock(
                    id = 0,
                    label = "entry",
                    statements = listOf(
                        IrStmt.Call("app.makeFrame", emptyList(), destTempId = 0, returnType = IrType.IntArray(4), span = span("Maker.kt", 10)),
                    ),
                    terminator = IrTerminator.Return(null, span("Maker.kt", 11)),
                )
            ),
            isEntry = true,
            span = span("Maker.kt", 9),
        )
        val module = IrModule(
            entryFunctionId = "app.main",
            functions = listOf(makerFn, mainFn),
            globals = emptyList(),
            intrinsics = emptyList(),
            noFloat = true,
        )

        // Without caller-provided result slot -> MUST FAIL CLOSED with KOTL-XMM-004!
        val escaped = StorageAnalyzer.analyze(module)
        assertFalse(escaped.passed)
        assertNull(escaped.plan)
        val diag = escaped.diagnostics.firstOrNull { it.code == "KOTL-XMM-004" }
        assertNotNull(diag, "Expected KOTL-XMM-004 escape diagnostic, got ${escaped.diagnostics}")
        assertEquals(listOf("main", "makeFrame"), diag.callPath)
        assertTrue(diag.format().contains("KOTL-XMM-004"))
        assertTrue(diag.format().contains("call path: main -> makeFrame"))

        // With explicit CALLER_SLOT contract -> PASSES, materializes caller-owned slot on app.main, and validator agrees!
        val callerSlotRes = StorageAnalyzer.analyze(module, callerSlotFunctions = setOf("app.makeFrame"))
        assertTrue(callerSlotRes.passed, "Expected CALLER_SLOT to pass: ${callerSlotRes.diagnostics}")
        val plan = assertNotNull(callerSlotRes.plan)
        val calleeSlot = plan.allocations.single { it.siteId == "alloc:app.makeFrame:slot_0" }
        val callerMatSlot = plan.allocations.single { it.siteId == "callslot:app.main:b0_s0" }
        assertEquals(StorageScopeKind.CALLER_SLOT, calleeSlot.scope)
        assertFalse(calleeSlot.inFunctionFrame)
        assertEquals(StorageScopeKind.CALLER_SLOT, callerMatSlot.scope)
        assertTrue(callerMatSlot.inFunctionFrame)
        assertEquals(16L, callerMatSlot.sizeBytes)
        assertTrue(plan.maxEstimatedIrFrameBytes >= 16L)
        val valid = StoragePlanValidator.validate(module, plan, callerSlotFunctions = setOf("app.makeFrame"))
        assertTrue(valid.passed, "Independent validator failed on CALLER_SLOT: ${valid.diagnostics}")
    }

    @Test
    fun negativeFixture1InvalidEscapeMatchesSpecCounterexampleFormatXmm004() {
        // Matches design spec lines 413-420: main -> poll -> enqueue stores loop-allocated frame in Controller.pending
        val module = EffectModule(
            entryFunctionId = "app.main",
            globals = listOf(
                EffectGlobal("Controller.pending", sizeBytes = 128L, alignmentBytes = 4L, span = span("readings.kt", 4)),
            ),
            functions = listOf(
                EffectFunction(
                    id = "app.enqueue",
                    name = "enqueue",
                    paramNames = listOf("frame"),
                    blocks = listOf(
                        EffectBlock(
                            id = 0,
                            label = "entry",
                            ops = listOf(
                                EffectOp.StoreGlobal("Controller.pending", "frame", span("readings.kt", 17)),
                            ),
                            terminator = EffectTerminator.Return(null, span("readings.kt", 18)),
                        ),
                    ),
                    span = span("readings.kt", 16),
                ),
                EffectFunction(
                    id = "app.poll",
                    name = "poll",
                    paramNames = emptyList(),
                    blocks = listOf(
                        EffectBlock(
                            id = 0,
                            label = "loop_body",
                            ops = listOf(
                                EffectOp.Alloc(
                                    siteId = "frame_alloc",
                                    destVar = "frame",
                                    scope = StorageScopeKind.LOCAL_FRAME,
                                    elementCount = 128L,
                                    elementPayloadMaxBytes = 1L,
                                    alignmentBytes = 1L,
                                    description = "ByteArray(128)",
                                    span = span("readings.kt", 14),
                                ),
                                EffectOp.Call("app.enqueue", listOf("frame"), destVar = null, span = span("readings.kt", 15)),
                            ),
                            terminator = EffectTerminator.Goto(0, span("readings.kt", 15)),
                        ),
                    ),
                    span = span("readings.kt", 12),
                ),
                EffectFunction(
                    id = "app.main",
                    name = "main",
                    paramNames = emptyList(),
                    blocks = listOf(
                        EffectBlock(
                            id = 0,
                            label = "entry",
                            ops = listOf(
                                EffectOp.Call("app.poll", emptyList(), destVar = null, span = span("readings.kt", 9)),
                            ),
                            terminator = EffectTerminator.Return(null, span("readings.kt", 10)),
                        ),
                    ),
                    isEntry = true,
                    span = span("readings.kt", 8),
                ),
            ),
        )

        val res = AliasAndEffectEngine.analyze(module)
        assertFalse(res.analysis.passed)
        assertNull(res.analysis.plan)
        val d = res.analysis.diagnostics.firstOrNull { it.code == "KOTL-XMM-004" }
        assertNotNull(d, "Expected KOTL-XMM-004, got ${res.analysis.diagnostics}")
        val formatted = d.format()
        assertTrue(formatted.startsWith("KOTL-XMM-004  readings.kt:15"), "Unexpected header: $formatted")
        assertTrue(formatted.contains("ByteArray(128) at readings.kt:14"), "Missing origin detail: $formatted")
        assertTrue(formatted.contains("call path: main -> poll -> enqueue"), "Missing call path: $formatted")
        assertNotNull(d.remediationHint)
    }

    @Test
    fun negativeFixture2OverwrittenCallbackWithoutReleaseRejectsXmm006WhileDeregisteredAndSyncClosuresPass() {
        // Negative: registering callback #2 on 'uart_rx' overwrites callback #1 retaining buf1 without release proof!
        val badModule = EffectModule(
            entryFunctionId = "app.main",
            globals = listOf(
                EffectGlobal("rx_buf_a", sizeBytes = 64L, span = span("Uart.kt", 3)),
                EffectGlobal("rx_buf_b", sizeBytes = 64L, span = span("Uart.kt", 4)),
            ),
            functions = listOf(
                EffectFunction(
                    id = "app.main",
                    name = "main",
                    paramNames = emptyList(),
                    blocks = listOf(
                        EffectBlock(
                            id = 0,
                            label = "entry",
                            ops = listOf(
                                EffectOp.LoadGlobal("bufA", "rx_buf_a", span("Uart.kt", 7)),
                                EffectOp.LoadGlobal("bufB", "rx_buf_b", span("Uart.kt", 8)),
                                EffectOp.RegisterCallback(
                                    slotId = "uart_rx",
                                    callbackName = "onRxFirst",
                                    slotOwnerScope = StorageScopeKind.STATIC_STARTUP,
                                    capturedVars = listOf("bufA"),
                                    retainedBufferVars = listOf("bufA"),
                                    span = span("Uart.kt", 9),
                                ),
                                // Overwrites active registration without deregistration or release proof!
                                EffectOp.RegisterCallback(
                                    slotId = "uart_rx",
                                    callbackName = "onRxSecond",
                                    slotOwnerScope = StorageScopeKind.STATIC_STARTUP,
                                    capturedVars = listOf("bufB"),
                                    retainedBufferVars = listOf("bufB"),
                                    previousReleaseProven = false,
                                    span = span("Uart.kt", 11),
                                ),
                            ),
                            terminator = EffectTerminator.Return(null, span("Uart.kt", 12)),
                        ),
                    ),
                    isEntry = true,
                    span = span("Uart.kt", 6),
                ),
            ),
        )

        val badRes = AliasAndEffectEngine.analyze(badModule)
        assertFalse(badRes.analysis.passed)
        assertTrue(badRes.analysis.diagnostics.any { it.code == "KOTL-XMM-006" }, "Expected KOTL-XMM-006: ${badRes.analysis.diagnostics}")

        // Positive: DeregisterCallback before replacement + synchronous closure mutating shared cell + mutable alias identity
        val goodModule = EffectModule(
            entryFunctionId = "app.main",
            globals = listOf(
                EffectGlobal("rx_buf_a", sizeBytes = 64L, span = span("Uart.kt", 3)),
                EffectGlobal("rx_buf_b", sizeBytes = 64L, span = span("Uart.kt", 4)),
            ),
            functions = listOf(
                EffectFunction(
                    id = "app.main",
                    name = "main",
                    paramNames = emptyList(),
                    blocks = listOf(
                        EffectBlock(
                            id = 0,
                            label = "entry",
                            ops = listOf(
                                EffectOp.Alloc("arr_a", "a", StorageScopeKind.LOCAL_FRAME, elementCount = 4L, elementPayloadMaxBytes = 4L, mutable = true, span = span("Uart.kt", 6)),
                                EffectOp.Alias("b", "a", span("Uart.kt", 7)),
                                EffectOp.Write("a", span("Uart.kt", 8)),
                                EffectOp.Read("b", span("Uart.kt", 9)),
                                EffectOp.CreateCapturedCell("sum_cell", "sum", StorageScopeKind.LOCAL_FRAME, sizeBytes = 4L, mutable = true, span = span("Uart.kt", 10)),
                                EffectOp.InvokeSyncClosure("forEach_sum", listOf("sum"), mutatesCaptures = true, span = span("Uart.kt", 11)),
                                EffectOp.LoadGlobal("bufA", "rx_buf_a", span("Uart.kt", 12)),
                                EffectOp.LoadGlobal("bufB", "rx_buf_b", span("Uart.kt", 13)),
                                EffectOp.RegisterCallback("uart_rx", "onRxFirst", StorageScopeKind.STATIC_STARTUP, listOf("bufA"), span = span("Uart.kt", 14)),
                                EffectOp.DeregisterCallback("uart_rx", span = span("Uart.kt", 15)),
                                EffectOp.RegisterCallback("uart_rx", "onRxSecond", StorageScopeKind.STATIC_STARTUP, listOf("bufB"), span = span("Uart.kt", 16)),
                            ),
                            terminator = EffectTerminator.Return(null, span("Uart.kt", 17)),
                        ),
                    ),
                    isEntry = true,
                    span = span("Uart.kt", 5),
                ),
            ),
        )
        val goodRes = AliasAndEffectEngine.analyze(goodModule)
        assertTrue(goodRes.analysis.passed, "Expected deregistered callback + sync closure to pass: ${goodRes.analysis.diagnostics}")
        // Mutable alias identity preserved: both `a` and `b` alias `arr_a`!
        assertEquals(setOf("a", "b"), goodRes.aliasedMutableSites["arr_a"])
    }

    @Test
    fun negativeFixture3CrossLifetimeCycleRejectsXmm007WhileIntraFrameCyclePasses() {
        // Negative: cycle between STATIC_STARTUP global object and LOCAL_FRAME node without common bounded owner!
        val crossCycle = EffectModule(
            entryFunctionId = "app.main",
            globals = listOf(
                EffectGlobal("rootNode", sizeBytes = 16L, span = span("Graph.kt", 2)),
            ),
            functions = listOf(
                EffectFunction(
                    id = "app.main",
                    name = "main",
                    paramNames = emptyList(),
                    blocks = listOf(
                        EffectBlock(
                            id = 0,
                            label = "entry",
                            ops = listOf(
                                EffectOp.LoadGlobal("root", "rootNode", span("Graph.kt", 5)),
                                EffectOp.Alloc("local_node", "tmp", StorageScopeKind.LOCAL_FRAME, elementCount = 1L, elementPayloadMaxBytes = 16L, span = span("Graph.kt", 6)),
                                EffectOp.FieldStore("root", "child", "tmp", span("Graph.kt", 7)),
                                EffectOp.FieldStore("tmp", "parent", "root", span("Graph.kt", 8)),
                            ),
                            terminator = EffectTerminator.Return(null, span("Graph.kt", 9)),
                        ),
                    ),
                    isEntry = true,
                    span = span("Graph.kt", 4),
                ),
            ),
        )
        val badRes = AliasAndEffectEngine.analyze(crossCycle)
        assertFalse(badRes.analysis.passed)
        assertTrue(badRes.analysis.diagnostics.any { it.code == "KOTL-XMM-007" }, "Expected KOTL-XMM-007: ${badRes.analysis.diagnostics}")

        // Positive: cycle entirely within ONE frame (reclaimed together on scope exit) -> PASSES!
        val intraCycle = EffectModule(
            entryFunctionId = "app.main",
            functions = listOf(
                EffectFunction(
                    id = "app.main",
                    name = "main",
                    paramNames = emptyList(),
                    blocks = listOf(
                        EffectBlock(
                            id = 0,
                            label = "entry",
                            ops = listOf(
                                EffectOp.Alloc("nodeA", "a", StorageScopeKind.LOCAL_FRAME, elementCount = 1L, elementPayloadMaxBytes = 16L, span = span("Graph.kt", 12)),
                                EffectOp.Alloc("nodeB", "b", StorageScopeKind.LOCAL_FRAME, elementCount = 1L, elementPayloadMaxBytes = 16L, span = span("Graph.kt", 13)),
                                EffectOp.FieldStore("a", "next", "b", span("Graph.kt", 14)),
                                EffectOp.FieldStore("b", "prev", "a", span("Graph.kt", 15)),
                            ),
                            terminator = EffectTerminator.Return(null, span("Graph.kt", 16)),
                        ),
                    ),
                    isEntry = true,
                    span = span("Graph.kt", 11),
                ),
            ),
        )
        val goodRes = AliasAndEffectEngine.analyze(intraCycle)
        assertTrue(goodRes.analysis.passed, "Expected intra-frame cycle to pass: ${goodRes.analysis.diagnostics}")
        assertEquals(1, goodRes.detectedIntraFrameCycles.size)
        assertEquals(setOf("nodeA", "nodeB"), goodRes.detectedIntraFrameCycles.single().toSet())
    }

    @Test
    fun negativeFixture4ForgottenReplaceableSlotOnFailureAndCancelPathsRejectsXmm008() {
        // Negative: releases slot on normal path, but FORGETS to release on FaultExit and CancelExit!
        val leakyModule = EffectModule(
            entryFunctionId = "app.sendPacket",
            functions = listOf(
                EffectFunction(
                    id = "app.sendPacket",
                    name = "sendPacket",
                    paramNames = emptyList(),
                    blocks = listOf(
                        EffectBlock(
                            id = 0,
                            label = "acquire",
                            ops = listOf(
                                EffectOp.AcquireSlot("tx_slot_0", poolId = "tx_pool", maxLive = 2, span = span("Radio.kt", 10)),
                            ),
                            terminator = EffectTerminator.Branch(trueBlockId = 1, falseBlockId = 2, span = span("Radio.kt", 11)),
                        ),
                        EffectBlock(
                            id = 1,
                            label = "ok_branch",
                            ops = listOf(
                                EffectOp.ReleaseSlot("tx_slot_0", span = span("Radio.kt", 13)),
                            ),
                            terminator = EffectTerminator.Return(null, span("Radio.kt", 14)),
                        ),
                        EffectBlock(
                            id = 2,
                            label = "err_split",
                            ops = emptyList(),
                            terminator = EffectTerminator.Branch(trueBlockId = 3, falseBlockId = 4, span = span("Radio.kt", 16)),
                        ),
                        EffectBlock(
                            id = 3,
                            label = "fault_without_release",
                            ops = emptyList(),
                            terminator = EffectTerminator.FaultExit("crc_error", span = span("Radio.kt", 17)),
                        ),
                        EffectBlock(
                            id = 4,
                            label = "cancel_without_release",
                            ops = emptyList(),
                            terminator = EffectTerminator.CancelExit("timeout_cancelled", span = span("Radio.kt", 19)),
                        ),
                    ),
                    isEntry = true,
                    span = span("Radio.kt", 9),
                ),
            ),
        )
        val leakyRes = AliasAndEffectEngine.analyze(leakyModule)
        assertFalse(leakyRes.analysis.passed)
        val xmm008 = leakyRes.analysis.diagnostics.filter { it.code == "KOTL-XMM-008" }
        assertTrue(xmm008.size >= 2, "Expected KOTL-XMM-008 on both fault and cancel paths, got $xmm008")
        assertTrue(xmm008.any { it.summary.contains("failure") })
        assertTrue(xmm008.any { it.summary.contains("cancellation") })

        // Positive: releasing on normal, fault, AND cancel paths passes cleanly!
        val cleanModule = leakyModule.copy(
            functions = listOf(
                leakyModule.functions.single().copy(
                    blocks = leakyModule.functions.single().blocks.map { blk ->
                        if (blk.id == 3 || blk.id == 4) {
                            blk.copy(ops = listOf(EffectOp.ReleaseSlot("tx_slot_0", span("Radio.kt", blk.terminator.span.line))))
                        } else blk
                    },
                )
            )
        )
        val cleanRes = AliasAndEffectEngine.analyze(cleanModule)
        assertTrue(cleanRes.analysis.passed, "Expected slot released on all paths to pass: ${cleanRes.analysis.diagnostics}")
    }

    @Test
    fun negativeFixture5NestedUnboundedPayloadRejectsXmm009WhileBoundedNestedPayloadPasses() {
        // Negative: List<String> of 8 strings with NO per-string byte length bound!
        val unboundedNested = EffectModule(
            entryFunctionId = "app.main",
            functions = listOf(
                EffectFunction(
                    id = "app.main",
                    name = "main",
                    paramNames = emptyList(),
                    blocks = listOf(
                        EffectBlock(
                            id = 0,
                            label = "entry",
                            ops = listOf(
                                EffectOp.Alloc(
                                    siteId = "labels_list",
                                    destVar = "labels",
                                    scope = StorageScopeKind.LOCAL_FRAME,
                                    elementCount = 8L,
                                    elementHeaderBytes = 8L,
                                    elementPayloadMaxBytes = null, // unbounded string length!
                                    hasVariablePayload = true,
                                    headerBytes = 16L,
                                    alignmentBytes = 4L,
                                    description = "List<String>(8)",
                                    span = span("Labels.kt", 6),
                                ),
                            ),
                            terminator = EffectTerminator.Return(null, span("Labels.kt", 7)),
                        ),
                    ),
                    isEntry = true,
                    span = span("Labels.kt", 5),
                ),
            ),
        )
        val badRes = AliasAndEffectEngine.analyze(unboundedNested)
        assertFalse(badRes.analysis.passed)
        assertTrue(badRes.analysis.diagnostics.any { it.code == "KOTL-XMM-009" }, "Expected KOTL-XMM-009: ${badRes.analysis.diagnostics}")

        // Positive: bounded per-string max payload = 32 bytes -> exact checked size = 16 + 8*(8+32) = 336B!
        val boundedNested = EffectModule(
            entryFunctionId = "app.main",
            functions = listOf(
                EffectFunction(
                    id = "app.main",
                    name = "main",
                    paramNames = emptyList(),
                    blocks = listOf(
                        EffectBlock(
                            id = 0,
                            label = "entry",
                            ops = listOf(
                                EffectOp.Alloc(
                                    siteId = "labels_list",
                                    destVar = "labels",
                                    scope = StorageScopeKind.LOCAL_FRAME,
                                    elementCount = 8L,
                                    elementHeaderBytes = 8L,
                                    elementPayloadMaxBytes = 32L,
                                    hasVariablePayload = true,
                                    headerBytes = 16L,
                                    alignmentBytes = 4L,
                                    description = "BoundedList<String[32]>(8)",
                                    span = span("Labels.kt", 6),
                                ),
                            ),
                            terminator = EffectTerminator.Return(null, span("Labels.kt", 7)),
                        ),
                    ),
                    isEntry = true,
                    span = span("Labels.kt", 5),
                ),
            ),
        )
        val goodRes = AliasAndEffectEngine.analyze(boundedNested)
        assertTrue(goodRes.analysis.passed, "Expected bounded nested payload to pass: ${goodRes.analysis.diagnostics}")
        val alloc = goodRes.analysis.siteReports.single().origin
        assertEquals(8L, alloc.elementCount)
        assertEquals(256L, alloc.transitivePayloadBytes)
        assertEquals(336L, alloc.totalBytes)
    }

    @Test
    fun negativeFixture6OpaqueCallUnmodeledNativeAllocationAndRecursionRejectXmm001Xmm002Xmm003() {
        // 1. Opaque / unresolved call -> KOTL-XMM-001
        val opaqueIr = IrModule(
            entryFunctionId = "app.main",
            functions = listOf(
                IrFunction(
                    id = "app.main",
                    kotlinName = "main",
                    moduleId = "app",
                    packageName = "app",
                    params = emptyList(),
                    returnType = IrType.UNIT,
                    locals = emptyList(),
                    temps = emptyList(),
                    arraySlots = emptyList(),
                    blocks = listOf(
                        IrBlock(
                            id = 0,
                            label = "entry",
                            statements = listOf(
                                IrStmt.Call("unknown.dynamicDispatch", emptyList(), null, IrType.UNIT, span("Dyn.kt", 4)),
                            ),
                            terminator = IrTerminator.Return(null, span("Dyn.kt", 5)),
                        ),
                    ),
                    isEntry = true,
                    span = span("Dyn.kt", 3),
                ),
            ),
            globals = emptyList(),
            intrinsics = emptyList(),
            noFloat = true,
        )
        val opaqueRes = StorageAnalyzer.analyze(opaqueIr)
        assertFalse(opaqueRes.passed)
        assertTrue(opaqueRes.diagnostics.any { it.code == "KOTL-XMM-001" })

        // 2. Unmodeled native binding & native heap allocator -> KOTL-XMM-002
        val nativeHeapIntrinsic = IntrinsicContract(
            id = "vendor.mallocBuf",
            kotlinName = "mallocBuf",
            cSymbol = "vendor_malloc_buf",
            paramTypes = listOf(IrType.I32),
            returnType = IrType.I32,
        )
        val nativeIr = IrModule(
            entryFunctionId = "app.main",
            functions = listOf(
                IrFunction(
                    id = "app.main",
                    kotlinName = "main",
                    moduleId = "app",
                    packageName = "app",
                    params = emptyList(),
                    returnType = IrType.UNIT,
                    locals = emptyList(),
                    temps = listOf(IrTempDecl(0, IrType.I32)),
                    arraySlots = emptyList(),
                    blocks = listOf(
                        IrBlock(
                            id = 0,
                            label = "entry",
                            statements = listOf(
                                IrStmt.IntrinsicCall("vendor.mallocBuf", listOf(IrAtom.ConstI32(64)), 0, IrType.I32, span("Native.kt", 5)),
                            ),
                            terminator = IrTerminator.Return(null, span("Native.kt", 6)),
                        ),
                    ),
                    isEntry = true,
                    span = span("Native.kt", 4),
                ),
            ),
            globals = emptyList(),
            intrinsics = listOf(nativeHeapIntrinsic),
            noFloat = true,
        )
        // Missing contract -> KOTL-XMM-002
        val unmodeledRes = StorageAnalyzer.analyze(nativeIr, contracts = StandardStorageContracts.ALL)
        assertFalse(unmodeledRes.passed)
        assertTrue(unmodeledRes.diagnostics.any { it.code == "KOTL-XMM-002" })

        // Contract with allocatesNativeHeap = true -> KOTL-XMM-002
        val heapContract = StorageBindingContract(
            bindingId = "vendor.mallocBuf",
            cSymbol = "vendor_malloc_buf",
            paramModes = listOf(ParamAccessMode.READ),
            allocatesNativeHeap = true,
            modeled = true,
        )
        val heapRes = StorageAnalyzer.analyze(nativeIr, contracts = StandardStorageContracts.ALL + ("vendor.mallocBuf" to heapContract))
        assertFalse(heapRes.passed)
        assertTrue(heapRes.diagnostics.any { it.code == "KOTL-XMM-002" })

        // 3. Mutual recursion without tailrec -> KOTL-XMM-003
        val recIr = IrModule(
            entryFunctionId = "app.main",
            functions = listOf(
                IrFunction(
                    id = "app.main",
                    kotlinName = "main",
                    moduleId = "app",
                    packageName = "app",
                    params = emptyList(),
                    returnType = IrType.UNIT,
                    locals = emptyList(),
                    temps = emptyList(),
                    arraySlots = emptyList(),
                    blocks = listOf(
                        IrBlock(0, "entry", listOf(IrStmt.Call("app.ping", emptyList(), null, IrType.UNIT, span("Rec.kt", 3))), IrTerminator.Return(null, span("Rec.kt", 4))),
                    ),
                    isEntry = true,
                    span = span("Rec.kt", 2),
                ),
                IrFunction(
                    id = "app.ping",
                    kotlinName = "ping",
                    moduleId = "app",
                    packageName = "app",
                    params = emptyList(),
                    returnType = IrType.UNIT,
                    locals = emptyList(),
                    temps = emptyList(),
                    arraySlots = emptyList(),
                    blocks = listOf(
                        IrBlock(0, "entry", listOf(IrStmt.Call("app.pong", emptyList(), null, IrType.UNIT, span("Rec.kt", 7))), IrTerminator.Return(null, span("Rec.kt", 8))),
                    ),
                    isEntry = false,
                    span = span("Rec.kt", 6),
                ),
                IrFunction(
                    id = "app.pong",
                    kotlinName = "pong",
                    moduleId = "app",
                    packageName = "app",
                    params = emptyList(),
                    returnType = IrType.UNIT,
                    locals = emptyList(),
                    temps = emptyList(),
                    arraySlots = emptyList(),
                    blocks = listOf(
                        IrBlock(0, "entry", listOf(IrStmt.Call("app.ping", emptyList(), null, IrType.UNIT, span("Rec.kt", 11))), IrTerminator.Return(null, span("Rec.kt", 12))),
                    ),
                    isEntry = false,
                    span = span("Rec.kt", 10),
                ),
            ),
            globals = emptyList(),
            intrinsics = emptyList(),
            noFloat = true,
        )
        val recRes = StorageAnalyzer.analyze(recIr)
        assertFalse(recRes.passed)
        assertTrue(recRes.diagnostics.any { it.code == "KOTL-XMM-003" })
    }

    @Test
    fun negativeFixture7OverlappingLiveSlotAndAllCorruptedPlanTampersFailClosedInIndependentValidator() {
        val module = compileKotl(
            """
            package app

            fun main(): Int {
                val a = IntArray(4)
                val b = IntArray(4)
                a[0] = 10
                b[0] = 20
                return a[0] + b[0]
            }
            """.trimIndent(),
            filename = "TwoArrays.kt",
        )

        val flags = listOf("-Os", "-fstack-size-section")
        val budgets = StorageBudgetConfig(compilerFlags = flags)
        val analysis = StorageAnalyzer.analyze(module, budgets = budgets, compilerFlags = flags)
        assertTrue(analysis.passed, "Valid two-array program failed: ${analysis.diagnostics}")
        val validPlan = assertNotNull(analysis.plan)
        assertTrue(StoragePlanValidator.validate(module, validPlan, budgets, compilerFlags = flags).passed)

        val arrAllocs = validPlan.allocations.filter { it.siteId.contains("slot_") }
        assertEquals(2, arrAllocs.size)

        // Helper to resign plan hash when specifically testing structural checks independent of SHA-256!
        fun resign(p: StoragePlan): StoragePlan =
            p.copy(planFingerprintSha256 = StorageFingerprints.computePlanFingerprint(p))

        // 1. Overlapping live slot (both unsigned AND re-signed!) -> MUST FAIL with KOTL-XMM-024!
        val overlapAllocs = validPlan.allocations.map { alloc ->
            if (alloc.siteId == arrAllocs[1].siteId) alloc.copy(offsetBytes = arrAllocs[0].offsetBytes) else alloc
        }
        val overlappingPlanResigned = resign(validPlan.copy(allocations = overlapAllocs))
        val overlapVal = StoragePlanValidator.validate(module, overlappingPlanResigned, budgets, compilerFlags = flags)
        assertFalse(overlapVal.passed)
        assertTrue(overlapVal.diagnostics.any { it.code == "KOTL-XMM-024" }, "Expected KOTL-XMM-024 overlap: ${overlapVal.diagnostics}")

        // 2. Tampered offset WITHOUT re-signing -> KOTL-XMM-020 + KOTL-XMM-024
        val tamperedOffsetPlan = validPlan.copy(allocations = overlapAllocs)
        val tamperedOffsetVal = StoragePlanValidator.validate(module, tamperedOffsetPlan, budgets, compilerFlags = flags)
        assertFalse(tamperedOffsetVal.passed)
        assertTrue(tamperedOffsetVal.diagnostics.any { it.code == "KOTL-XMM-020" })
        assertTrue(tamperedOffsetVal.diagnostics.any { it.code == "KOTL-XMM-024" })

        // 3. Misaligned offset (offset = +2 for 4-byte aligned IntArray) -> KOTL-XMM-024
        val misalignedAllocs = validPlan.allocations.map { alloc ->
            if (alloc.siteId == arrAllocs[0].siteId) alloc.copy(offsetBytes = alloc.offsetBytes + 2L) else alloc
        }
        val misalignedVal = StoragePlanValidator.validate(module, resign(validPlan.copy(allocations = misalignedAllocs)), budgets, compilerFlags = flags)
        assertFalse(misalignedVal.passed)
        assertTrue(misalignedVal.diagnostics.any { it.code == "KOTL-XMM-024" }, "Expected misaligned KOTL-XMM-024: ${misalignedVal.diagnostics}")

        // 4. Mutated/shrunk size (12 bytes instead of 16 bytes for IntArray(4)) -> KOTL-XMM-024
        val shrunkAllocs = validPlan.allocations.map { alloc ->
            if (alloc.siteId == arrAllocs[0].siteId) alloc.copy(sizeBytes = 12L) else alloc
        }
        val shrunkVal = StoragePlanValidator.validate(module, resign(validPlan.copy(allocations = shrunkAllocs)), budgets, compilerFlags = flags)
        assertFalse(shrunkVal.passed)
        assertTrue(shrunkVal.diagnostics.any { it.code == "KOTL-XMM-024" }, "Expected under-sized KOTL-XMM-024: ${shrunkVal.diagnostics}")

        // 5. Altered irFingerprintSha256 -> KOTL-XMM-021
        val badIrFp = resign(validPlan.copy(irFingerprintSha256 = "0".repeat(64)))
        val badIrVal = StoragePlanValidator.validate(module, badIrFp, budgets, compilerFlags = flags)
        assertFalse(badIrVal.passed)
        assertTrue(badIrVal.diagnostics.any { it.code == "KOTL-XMM-021" })

        // 6. Altered compilerFlagsFingerprint (validating against -O2 instead of -Os) -> KOTL-XMM-023
        val badFlagsVal = StoragePlanValidator.validate(module, validPlan, budgets, compilerFlags = listOf("-O2", "-fstack-size-section"))
        assertFalse(badFlagsVal.passed)
        assertTrue(badFlagsVal.diagnostics.any { it.code == "KOTL-XMM-023" })

        // 7. Truncated/missing allocation site -> KOTL-XMM-024
        val truncatedPlan = resign(validPlan.copy(allocations = validPlan.allocations.dropLast(1)))
        val truncatedVal = StoragePlanValidator.validate(module, truncatedPlan, budgets, compilerFlags = flags)
        assertFalse(truncatedVal.passed)
        assertTrue(truncatedVal.diagnostics.any { it.code == "KOTL-XMM-024" }, "Expected missing-site KOTL-XMM-024: ${truncatedVal.diagnostics}")
    }

    @Test
    fun checkedArithmeticOverflowRejectsXmm010AndAnalysisContextLimitWidensAndRejectsXmm011() {
        // 1. Checked arithmetic overflow -> KOTL-XMM-010
        val overflowModule = EffectModule(
            entryFunctionId = "app.main",
            functions = listOf(
                EffectFunction(
                    id = "app.main",
                    name = "main",
                    paramNames = emptyList(),
                    blocks = listOf(
                        EffectBlock(
                            id = 0,
                            label = "entry",
                            ops = listOf(
                                EffectOp.Alloc(
                                    siteId = "huge_arr",
                                    destVar = "huge",
                                    scope = StorageScopeKind.LOCAL_FRAME,
                                    elementCount = Long.MAX_VALUE / 2L,
                                    elementPayloadMaxBytes = 8L,
                                    alignmentBytes = 8L,
                                    span = span("Overflow.kt", 4),
                                ),
                            ),
                            terminator = EffectTerminator.Return(null, span("Overflow.kt", 5)),
                        ),
                    ),
                    isEntry = true,
                    span = span("Overflow.kt", 3),
                ),
            ),
        )
        val overflowRes = AliasAndEffectEngine.analyze(overflowModule)
        assertFalse(overflowRes.analysis.passed)
        assertTrue(overflowRes.analysis.diagnostics.any { it.code == "KOTL-XMM-010" }, "Expected KOTL-XMM-010: ${overflowRes.analysis.diagnostics}")

        // 2. Context-limit widening -> KOTL-XMM-011
        val polyCalls = (1..6).map { idx ->
            EffectOp.Call("app.helper", listOf("v$idx"), destVar = null, contextTag = "ctx_$idx", span = span("Poly.kt", 10 + idx))
        }
        val polyModule = EffectModule(
            entryFunctionId = "app.main",
            functions = listOf(
                EffectFunction(
                    id = "app.helper",
                    name = "helper",
                    paramNames = listOf("x"),
                    blocks = listOf(EffectBlock(0, "entry", emptyList(), EffectTerminator.Return(null, span("Poly.kt", 4)))),
                    span = span("Poly.kt", 3),
                ),
                EffectFunction(
                    id = "app.main",
                    name = "main",
                    paramNames = emptyList(),
                    blocks = listOf(EffectBlock(0, "entry", polyCalls, EffectTerminator.Return(null, span("Poly.kt", 20)))),
                    isEntry = true,
                    span = span("Poly.kt", 9),
                ),
            ),
        )
        val limitedRes = AliasAndEffectEngine.analyze(
            polyModule,
            budgets = StorageBudgetConfig(maxContextsPerFunction = 3),
        )
        assertFalse(limitedRes.analysis.passed)
        assertTrue(limitedRes.analysis.diagnostics.any { it.code == "KOTL-XMM-011" }, "Expected KOTL-XMM-011: ${limitedRes.analysis.diagnostics}")
    }

    @Test
    fun loopBackEdgeEscapeOfArrayReferenceRejectsXmm004InIrAnalyzer() {
        // Hand-constructed IR where an array allocated inside a loop is saved into a local
        // that is STILL READ before re-assignment on the next loop iteration (escaping across back-edge!).
        val spLoop = span("LoopLeak.kt", 8)
        val spAlloc = span("LoopLeak.kt", 10)
        val fn = IrFunction(
            id = "app.main",
            kotlinName = "main",
            moduleId = "app",
            packageName = "app",
            params = listOf(IrParam(0, "n", "n", IrType.I32, span("LoopLeak.kt", 3))),
            returnType = IrType.I32,
            locals = listOf(
                IrLocal(0, "prev", "prev", IrType.IntArray(4), isMutable = true, span = span("LoopLeak.kt", 5)),
                IrLocal(1, "acc", "acc", IrType.I32, isMutable = true, span = span("LoopLeak.kt", 6)),
            ),
            temps = listOf(
                IrTempDecl(0, IrType.IntArray(4)),
                IrTempDecl(1, IrType.I32),
                IrTempDecl(2, IrType.I32),
            ),
            arraySlots = listOf(IrArraySlot(0, 4, spAlloc)),
            blocks = listOf(
                IrBlock(
                    id = 0,
                    label = "init",
                    statements = listOf(
                        IrStmt.StoreLocal(1, IrAtom.ConstI32(0), span("LoopLeak.kt", 6)),
                    ),
                    terminator = IrTerminator.Goto(1, spLoop),
                ),
                IrBlock(
                    id = 1,
                    label = "loop_body",
                    statements = listOf(
                        // Re-allocates slot 0 while local `prev` (pointing to slot 0 from iteration k-1) is still live after this point!
                        IrStmt.AllocIntArray(slotId = 0, length = 4, destTempId = 0, span = spAlloc),
                        IrStmt.EvalTemp(1, IrType.I32, IrExpr.ArrayGet(IrAtom.LocalRef(0, "prev", IrType.IntArray(4)), IrAtom.ConstI32(0), span("LoopLeak.kt", 11)), span("LoopLeak.kt", 11)),
                        IrStmt.StoreLocal(0, IrAtom.TempRef(0, IrType.IntArray(4)), span("LoopLeak.kt", 12)),
                        IrStmt.StoreLocal(1, IrAtom.TempRef(1, IrType.I32), span("LoopLeak.kt", 13)),
                    ),
                    terminator = IrTerminator.Goto(1, span("LoopLeak.kt", 14)),
                ),
            ),
            isEntry = true,
            span = span("LoopLeak.kt", 3),
        )
        val module = IrModule("app.main", listOf(fn), emptyList(), emptyList(), noFloat = true)
        val res = StorageAnalyzer.analyze(module)
        assertFalse(res.passed)
        assertTrue(res.diagnostics.any { it.code == "KOTL-XMM-004" }, "Expected KOTL-XMM-004 back-edge leak: ${res.diagnostics}")
    }
}
