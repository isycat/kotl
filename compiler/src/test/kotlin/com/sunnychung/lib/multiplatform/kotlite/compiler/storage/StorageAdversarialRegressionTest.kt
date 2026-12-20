package com.sunnychung.lib.multiplatform.kotlite.compiler.storage

import com.sunnychung.lib.multiplatform.kotlite.compiler.IntrinsicContract
import com.sunnychung.lib.multiplatform.kotlite.compiler.IntrinsicDeclarations
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrArraySlot
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrAtom
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrBlock
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrExpr
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrFaultKind
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrFunction
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrGlobal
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
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Adversarial regression tests covering EVERY soundness finding (C1, C2, C4, C5, H1, H2, H3, M1, M2, M3).
 */
class StorageAdversarialRegressionTest {

    private fun span(file: String = "Adv.kt", line: Int = 1, col: Int = 1): SourceSpan =
        SourceSpan(file, line, col, line, col + 1)

    private fun resign(plan: StoragePlan): StoragePlan =
        plan.copy(planFingerprintSha256 = StorageFingerprints.computePlanFingerprint(plan))

    private fun embeddedCheckEnv(): ExecutionEnvironment =
        ExecutionEnvironment.trusted {
            install(AllStdLibModules { })
            IntrinsicDeclarations.registerForChecking(this, StandardBoardIntrinsics.ALL)
        }

    private fun compileKotl(code: String, filename: String = "Adv.kt"): IrModule {
        val graph = KotlFrontendV1.exportModuleGraph(
            modules = listOf(ModuleUnit("app", listOf(SourceUnit(filename, code)))),
            environment = embeddedCheckEnv(),
        )
        return KotlCompilerPipeline.compile(graph).module
    }

    @Test
    fun c1ResignedMaliciousIrPlansAreAllRejectedByIndependentValidator() {
        val module = compileKotl(
            """
            package app

            var gCounter: Int = 1

            fun helper(arr: IntArray): Int = arr[0] + gCounter

            fun main(): Int {
                var acc = 0
                var i = 0
                while (i < 4) {
                    val tmp = IntArray(8)
                    tmp[0] = i
                    acc += helper(tmp)
                    i++
                }
                gCounter = acc
                return acc
            }
            """.trimIndent(),
            filename = "MaliciousPlan.kt",
        )

        val budgets = StorageBudgetConfig()
        val validPlan = StorageAnalyzer.analyze(module, budgets = budgets).requirePassed()
        assertTrue(StoragePlanValidator.validate(module, validPlan, budgets = budgets).passed)

        // Attack 1: Zeroed peak metrics (re-signed!)
        val zeroedPeaks = resign(
            validPlan.copy(
                peakStaticBytes = 0L,
                peakScratchBytes = 0L,
                maxEstimatedIrFrameBytes = 0L,
            )
        )
        val r1 = StoragePlanValidator.validate(module, zeroedPeaks, budgets = budgets)
        assertFalse(r1.passed, "Re-signed zeroed peaks must be rejected")
        assertTrue(r1.diagnostics.any { it.code == "KOTL-XMM-025" })

        // Attack 2: Forged huge region.capacityLimitBytes (re-signed!)
        val hugeCapRegions = validPlan.regions.map { it.copy(capacityLimitBytes = Long.MAX_VALUE / 4L) }
        val r2 = StoragePlanValidator.validate(module, resign(validPlan.copy(regions = hugeCapRegions)), budgets = budgets)
        assertFalse(r2.passed, "Re-signed inflated region.capacityLimitBytes must be rejected")
        assertTrue(r2.diagnostics.any { it.code == "KOTL-XMM-025" })

        // Attack 3: Empty / forged callGraphEdges (re-signed!)
        val r3 = StoragePlanValidator.validate(module, resign(validPlan.copy(callGraphEdges = emptyList())), budgets = budgets)
        assertFalse(r3.passed, "Re-signed empty callGraphEdges must be rejected")
        assertTrue(r3.diagnostics.any { it.code == "KOTL-XMM-025" })

        // Attack 4: Forged scope LOCAL_FRAME on static global (re-signed!)
        val forgedGlobalAllocs = validPlan.allocations.map { a ->
            if (a.siteId.startsWith("global:")) a.copy(scope = StorageScopeKind.LOCAL_FRAME) else a
        }
        val r4 = StoragePlanValidator.validate(module, resign(validPlan.copy(allocations = forgedGlobalAllocs)), budgets = budgets)
        assertFalse(r4.passed, "Re-signed forged scope on global must be rejected")
        assertTrue(r4.diagnostics.any { it.code == "KOTL-XMM-024" })

        // Attack 5: Fabricated extra unmapped region (re-signed!)
        val fabricatedRegion = PlannedRegion(
            name = "shadow_region",
            kind = StorageRegionKind.STATIC_DATA,
            ownerFunctionId = null,
            sizeBytes = 64L,
            alignmentBytes = 4L,
            capacityLimitBytes = 64L,
            inFunctionFrame = false,
        )
        val r5 = StoragePlanValidator.validate(module, resign(validPlan.copy(regions = validPlan.regions + fabricatedRegion)), budgets = budgets)
        assertFalse(r5.passed, "Re-signed fabricated unmapped region must be rejected")
        assertTrue(r5.diagnostics.any { it.code == "KOTL-XMM-024" })

        // Attack 6: Fabricated extra allocation site (re-signed!)
        val fakeAlloc = validPlan.allocations.first().copy(siteId = "alloc:fake:slot_99")
        val r6 = StoragePlanValidator.validate(module, resign(validPlan.copy(allocations = validPlan.allocations + fakeAlloc)), budgets = budgets)
        assertFalse(r6.passed, "Re-signed fabricated allocation site must be rejected")
        assertTrue(r6.diagnostics.any { it.code == "KOTL-XMM-024" })
    }

    @Test
    fun c1ResignedEmptyOrForgedEffectModulePlanIsRejectedByValidateEffectPlan() {
        val mod = EffectModule(
            entryFunctionId = "app.main",
            globals = listOf(EffectGlobal("state", sizeBytes = 32L, span = span("Eff.kt", 2))),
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
                                EffectOp.Alloc("buf0", "b", StorageScopeKind.LOCAL_FRAME, elementCount = 16L, elementPayloadMaxBytes = 4L, span = span("Eff.kt", 5)),
                                EffectOp.Read("b", span("Eff.kt", 6)),
                            ),
                            terminator = EffectTerminator.Return(null, span("Eff.kt", 7)),
                        ),
                    ),
                    isEntry = true,
                    span = span("Eff.kt", 4),
                ),
            ),
        )
        val budgets = StorageBudgetConfig()
        val validPlan = AliasAndEffectEngine.analyze(mod, budgets = budgets).analysis.requirePassed()
        assertTrue(StoragePlanValidator.validateEffectPlan(mod, validPlan, budgets = budgets).passed)

        // Attack: completely empty re-signed plan!
        val emptyPlan = resign(
            validPlan.copy(
                regions = emptyList(),
                allocations = emptyList(),
                peakStaticBytes = 0L,
                peakScratchBytes = 0L,
                maxEstimatedIrFrameBytes = 0L,
            )
        )
        val res = StoragePlanValidator.validateEffectPlan(mod, emptyPlan, budgets = budgets)
        assertFalse(res.passed, "Re-signed empty EffectModule plan must fail closed")
        assertTrue(res.diagnostics.any { it.code == "KOTL-XMM-024" })
        assertTrue(res.diagnostics.any { it.code == "KOTL-XMM-025" })
    }

    @Test
    fun c2BranchReturnAliasAndPinnedDmaWrapperAndFieldStoreParamRetentionAllFailClosed() {
        // 1. IR: `fun pick(cond: Boolean, x: IntArray, y: IntArray): IntArray = if (cond) x else y`
        //    Then `main` allocates local `a`, calls `val r = pick(flag, a, safeParam)`, and escapes `r` into return!
        //    Old single-pass summary overwrote `t0` with branch-2's alias and dropped `param:1`!
        val pickFn = IrFunction(
            id = "app.pick",
            kotlinName = "pick",
            moduleId = "app",
            packageName = "app",
            params = listOf(
                IrParam(0, "cond", "cond", IrType.BOOL, span("Pick.kt", 3)),
                IrParam(1, "x", "x", IrType.IntArray(4), span("Pick.kt", 3)),
                IrParam(2, "y", "y", IrType.IntArray(4), span("Pick.kt", 3)),
            ),
            returnType = IrType.IntArray(4),
            locals = listOf(IrLocal(0, "res", "res", IrType.IntArray(4), isMutable = true, span = span("Pick.kt", 4))),
            temps = emptyList(),
            arraySlots = emptyList(),
            blocks = listOf(
                IrBlock(0, "entry", emptyList(), IrTerminator.Branch(IrAtom.ParamRef(0, "cond", IrType.BOOL), 1, 2, span("Pick.kt", 5))),
                IrBlock(1, "then_b", listOf(IrStmt.StoreLocal(0, IrAtom.ParamRef(1, "x", IrType.IntArray(4)), span("Pick.kt", 6))), IrTerminator.Goto(3, span("Pick.kt", 6))),
                IrBlock(2, "else_b", listOf(IrStmt.StoreLocal(0, IrAtom.ParamRef(2, "y", IrType.IntArray(4)), span("Pick.kt", 7))), IrTerminator.Goto(3, span("Pick.kt", 7))),
                IrBlock(3, "join", emptyList(), IrTerminator.Return(IrAtom.LocalRef(0, "res", IrType.IntArray(4)), span("Pick.kt", 8))),
            ),
            isEntry = false,
            span = span("Pick.kt", 3),
        )
        val mainFn = IrFunction(
            id = "app.main",
            kotlinName = "main",
            moduleId = "app",
            packageName = "app",
            params = listOf(IrParam(0, "safe", "safe", IrType.IntArray(4), span("Pick.kt", 11))),
            returnType = IrType.IntArray(4),
            locals = emptyList(),
            temps = listOf(IrTempDecl(0, IrType.IntArray(4)), IrTempDecl(1, IrType.IntArray(4))),
            arraySlots = listOf(IrArraySlot(0, 4, span("Pick.kt", 12))),
            blocks = listOf(
                IrBlock(
                    id = 0,
                    label = "entry",
                    statements = listOf(
                        IrStmt.AllocIntArray(0, 4, destTempId = 0, span = span("Pick.kt", 12)),
                        IrStmt.Call(
                            targetFunctionId = "app.pick",
                            args = listOf(IrAtom.ConstBool(true), IrAtom.TempRef(0, IrType.IntArray(4)), IrAtom.ParamRef(0, "safe", IrType.IntArray(4))),
                            destTempId = 1,
                            returnType = IrType.IntArray(4),
                            span = span("Pick.kt", 13),
                        ),
                    ),
                    terminator = IrTerminator.Return(IrAtom.TempRef(1, IrType.IntArray(4)), span("Pick.kt", 14)),
                ),
            ),
            isEntry = true,
            span = span("Pick.kt", 11),
        )
        val pickModule = IrModule("app.main", listOf(pickFn, mainFn), emptyList(), emptyList(), noFloat = true)
        val pickRes = StorageAnalyzer.analyze(pickModule)
        assertFalse(pickRes.passed, "Monotone branch summary must preserve param:1 alias and catch local escape!")
        assertTrue(pickRes.diagnostics.any { it.code == "KOTL-XMM-004" && it.siteId == "alloc:app.main:slot_0" })
        // M2: Verify the escaping site report explicitly marks safeAccess=FAIL and reclamation=FAIL!
        val escapedReport = pickRes.siteReports.single { it.origin.siteId == "alloc:app.main:slot_0" }
        assertFalse(escapedReport.obligations.safeAccess.satisfied, "Escaping site must mark safeAccess FAIL")
        assertFalse(escapedReport.obligations.reclamation.satisfied, "Escaping site must mark reclamation FAIL")

        // 2. 1-line wrapper around a PINNED_DMA binding (where retainedParamIndices is empty, ONLY paramModes has PINNED_DMA!)
        val dmaIntr = IntrinsicContract(
            id = "board.dmaSend",
            kotlinName = "dmaSend",
            cSymbol = "kotl_board_dma_send",
            paramTypes = listOf(IrType.IntArray()),
            returnType = IrType.UNIT,
        )
        val dmaContract = StorageBindingContract(
            bindingId = "board.dmaSend",
            cSymbol = "kotl_board_dma_send",
            paramModes = listOf(ParamAccessMode.PINNED_DMA),
            retainedParamIndices = emptySet(), // intentionally relies strictly on ParamAccessMode.PINNED_DMA!
            requiresCompletionProof = true,
            modeled = true,
        )
        val wrapperFn = IrFunction(
            id = "app.sendWrap",
            kotlinName = "sendWrap",
            moduleId = "app",
            packageName = "app",
            params = listOf(IrParam(0, "buf", "buf", IrType.IntArray(), span("Dma.kt", 3))),
            returnType = IrType.UNIT,
            locals = emptyList(),
            temps = emptyList(),
            arraySlots = emptyList(),
            blocks = listOf(
                IrBlock(
                    id = 0,
                    label = "entry",
                    statements = listOf(
                        IrStmt.IntrinsicCall("board.dmaSend", listOf(IrAtom.ParamRef(0, "buf", IrType.IntArray())), null, IrType.UNIT, span("Dma.kt", 4)),
                    ),
                    terminator = IrTerminator.Return(null, span("Dma.kt", 5)),
                ),
            ),
            isEntry = false,
            span = span("Dma.kt", 3),
        )
        val dmaMain = IrFunction(
            id = "app.main",
            kotlinName = "main",
            moduleId = "app",
            packageName = "app",
            params = emptyList(),
            returnType = IrType.UNIT,
            locals = emptyList(),
            temps = listOf(IrTempDecl(0, IrType.IntArray(4))),
            arraySlots = listOf(IrArraySlot(0, 4, span("Dma.kt", 8))),
            blocks = listOf(
                IrBlock(
                    id = 0,
                    label = "entry",
                    statements = listOf(
                        IrStmt.AllocIntArray(0, 4, destTempId = 0, span = span("Dma.kt", 8)),
                        IrStmt.Call("app.sendWrap", listOf(IrAtom.TempRef(0, IrType.IntArray(4))), null, IrType.UNIT, span("Dma.kt", 9)),
                    ),
                    terminator = IrTerminator.Return(null, span("Dma.kt", 10)),
                ),
            ),
            isEntry = true,
            span = span("Dma.kt", 7),
        )
        val dmaModule = IrModule("app.main", listOf(wrapperFn, dmaMain), emptyList(), listOf(dmaIntr), noFloat = true)
        val dmaContracts = StandardStorageContracts.ALL + ("board.dmaSend" to dmaContract)
        val dmaRes = StorageAnalyzer.analyze(dmaModule, contracts = dmaContracts)
        assertFalse(dmaRes.passed)
        assertTrue(dmaRes.diagnostics.any { it.code == "KOTL-XMM-004" && it.siteId == "alloc:app.main:slot_0" }, "Wrapper must propagate PINNED_DMA retention: ${dmaRes.diagnostics}")
        assertTrue(dmaRes.diagnostics.any { it.code == "KOTL-XMM-013" }, "requiresCompletionProof must fail closed: ${dmaRes.diagnostics}")

        // 3. EffectModule: `fun enqueue(q, frame) { q.head = frame }` propagates param1 retention via FieldStore into param0!
        val fieldRetMod = EffectModule(
            entryFunctionId = "app.main",
            globals = listOf(EffectGlobal("globalQueue", sizeBytes = 16L, span = span("Queue.kt", 2))),
            functions = listOf(
                EffectFunction(
                    id = "app.enqueue",
                    name = "enqueue",
                    paramNames = listOf("q", "frame"),
                    blocks = listOf(
                        EffectBlock(
                            id = 0,
                            label = "entry",
                            ops = listOf(EffectOp.FieldStore("q", "head", "frame", span("Queue.kt", 5))),
                            terminator = EffectTerminator.Return(null, span("Queue.kt", 6)),
                        ),
                    ),
                    span = span("Queue.kt", 4),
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
                                EffectOp.LoadGlobal("gq", "globalQueue", span("Queue.kt", 9)),
                                EffectOp.Alloc("local_frame", "f", StorageScopeKind.LOCAL_FRAME, elementCount = 16L, elementPayloadMaxBytes = 1L, span = span("Queue.kt", 10)),
                                EffectOp.Call("app.enqueue", listOf("gq", "f"), destVar = null, span = span("Queue.kt", 11)),
                            ),
                            terminator = EffectTerminator.Return(null, span("Queue.kt", 12)),
                        ),
                    ),
                    isEntry = true,
                    span = span("Queue.kt", 8),
                ),
            ),
        )
        val fieldRetRes = AliasAndEffectEngine.analyze(fieldRetMod)
        assertFalse(fieldRetRes.analysis.passed, "FieldStore param retention through enqueue(q, frame) must reject local frame")
        assertTrue(fieldRetRes.analysis.diagnostics.any { it.code == "KOTL-XMM-004" && it.siteId == "local_frame" })
    }

    @Test
    fun c5CallerSlotRejectsMixedParamAliasReturnLoopAllocAndCallerSideEscape() {
        // 1. Mixed return: `if (cond) param0 else IntArray(4)` in CALLER_SLOT callee -> REJECTED!
        val mixedCallee = IrFunction(
            id = "app.mixedMake",
            kotlinName = "mixedMake",
            moduleId = "app",
            packageName = "app",
            params = listOf(
                IrParam(0, "cond", "cond", IrType.BOOL, span("CS.kt", 3)),
                IrParam(1, "fallback", "fallback", IrType.IntArray(4), span("CS.kt", 3)),
            ),
            returnType = IrType.IntArray(4),
            locals = listOf(IrLocal(0, "out", "out", IrType.IntArray(4), isMutable = true, span = span("CS.kt", 4))),
            temps = listOf(IrTempDecl(0, IrType.IntArray(4))),
            arraySlots = listOf(IrArraySlot(0, 4, span("CS.kt", 5))),
            blocks = listOf(
                IrBlock(0, "entry", emptyList(), IrTerminator.Branch(IrAtom.ParamRef(0, "cond", IrType.BOOL), 1, 2, span("CS.kt", 5))),
                IrBlock(
                    1,
                    "alloc_b",
                    listOf(
                        IrStmt.AllocIntArray(0, 4, 0, span("CS.kt", 6)),
                        IrStmt.StoreLocal(0, IrAtom.TempRef(0, IrType.IntArray(4)), span("CS.kt", 6)),
                    ),
                    IrTerminator.Goto(3, span("CS.kt", 6)),
                ),
                IrBlock(2, "param_b", listOf(IrStmt.StoreLocal(0, IrAtom.ParamRef(1, "fallback", IrType.IntArray(4)), span("CS.kt", 7))), IrTerminator.Goto(3, span("CS.kt", 7))),
                IrBlock(3, "join", emptyList(), IrTerminator.Return(IrAtom.LocalRef(0, "out", IrType.IntArray(4)), span("CS.kt", 8))),
            ),
            isEntry = false,
            span = span("CS.kt", 3),
        )
        val mixedMain = IrFunction(
            id = "app.main",
            kotlinName = "main",
            moduleId = "app",
            packageName = "app",
            params = listOf(IrParam(0, "ext", "ext", IrType.IntArray(4), span("CS.kt", 11))),
            returnType = IrType.UNIT,
            locals = emptyList(),
            temps = listOf(IrTempDecl(0, IrType.IntArray(4))),
            arraySlots = emptyList(),
            blocks = listOf(
                IrBlock(
                    0,
                    "entry",
                    listOf(IrStmt.Call("app.mixedMake", listOf(IrAtom.ConstBool(true), IrAtom.ParamRef(0, "ext", IrType.IntArray(4))), 0, IrType.IntArray(4), span("CS.kt", 12))),
                    IrTerminator.Return(null, span("CS.kt", 13)),
                ),
            ),
            isEntry = true,
            span = span("CS.kt", 11),
        )
        val mixedRes = StorageAnalyzer.analyze(
            IrModule("app.main", listOf(mixedCallee, mixedMain), emptyList(), emptyList(), noFloat = true),
            callerSlotFunctions = setOf("app.mixedMake"),
        )
        assertFalse(mixedRes.passed, "Mixed param/alloc CALLER_SLOT return must be rejected")
        assertTrue(mixedRes.diagnostics.any { it.code == "KOTL-XMM-004" })

        // 2. Caller escaping a CALLER_SLOT result into a static global -> REJECTED!
        val cleanCallee = IrFunction(
            id = "app.make4",
            kotlinName = "make4",
            moduleId = "app",
            packageName = "app",
            params = emptyList(),
            returnType = IrType.IntArray(4),
            locals = emptyList(),
            temps = listOf(IrTempDecl(0, IrType.IntArray(4))),
            arraySlots = listOf(IrArraySlot(0, 4, span("CS2.kt", 4))),
            blocks = listOf(
                IrBlock(0, "entry", listOf(IrStmt.AllocIntArray(0, 4, 0, span("CS2.kt", 4))), IrTerminator.Return(IrAtom.TempRef(0, IrType.IntArray(4)), span("CS2.kt", 5))),
            ),
            isEntry = false,
            span = span("CS2.kt", 3),
        )
        val escapingCaller = IrFunction(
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
                    0,
                    "entry",
                    listOf(
                        IrStmt.Call("app.make4", emptyList(), 0, IrType.IntArray(4), span("CS2.kt", 9)),
                        IrStmt.StoreGlobal("app.leaked", IrAtom.TempRef(0, IrType.IntArray(4)), span("CS2.kt", 10)),
                    ),
                    IrTerminator.Return(null, span("CS2.kt", 11)),
                ),
            ),
            isEntry = true,
            span = span("CS2.kt", 8),
        )
        val leakedGlobal = IrGlobal("app.leaked", "leaked", "app", "app", IrType.IntArray(4), isMutable = true, constantInit = null, initFunctionId = null, span = span("CS2.kt", 1))
        val escRes = StorageAnalyzer.analyze(
            IrModule("app.main", listOf(cleanCallee, escapingCaller), listOf(leakedGlobal), emptyList(), noFloat = true),
            callerSlotFunctions = setOf("app.make4"),
        )
        assertFalse(escRes.passed, "Escaping CALLER_SLOT result into global must fail closed")
        assertTrue(escRes.diagnostics.any { it.code == "KOTL-XMM-004" && it.siteId == "callslot:app.main:b0_s0" })
    }

    @Test
    fun h1IrreducibleTwoEntryLoopClassifiesAllocAsIterationScratchAndCatchesBackEdgeEscape() {
        // Classic irreducible CFG: entry(0) -> Branch(1, 2); 1 -> Branch(2, 3); 2 -> Goto(1); 3 -> Return
        val fn = IrFunction(
            id = "app.main",
            kotlinName = "main",
            moduleId = "app",
            packageName = "app",
            params = listOf(IrParam(0, "c", "c", IrType.BOOL, span("Irred.kt", 2))),
            returnType = IrType.I32,
            locals = listOf(IrLocal(0, "sum", "sum", IrType.I32, isMutable = true, span = span("Irred.kt", 3))),
            temps = listOf(IrTempDecl(0, IrType.IntArray(4)), IrTempDecl(1, IrType.I32)),
            arraySlots = listOf(IrArraySlot(0, 4, span("Irred.kt", 5))),
            blocks = listOf(
                IrBlock(0, "entry", listOf(IrStmt.StoreLocal(0, IrAtom.ConstI32(0), span("Irred.kt", 3))), IrTerminator.Branch(IrAtom.ParamRef(0, "c", IrType.BOOL), 1, 2, span("Irred.kt", 4))),
                IrBlock(
                    1,
                    "loop_a",
                    listOf(
                        IrStmt.AllocIntArray(0, 4, 0, span("Irred.kt", 5)),
                        IrStmt.EvalTemp(1, IrType.I32, IrExpr.ArrayGet(IrAtom.TempRef(0, IrType.IntArray(4)), IrAtom.ConstI32(0), span("Irred.kt", 6)), span("Irred.kt", 6)),
                        IrStmt.StoreLocal(0, IrAtom.TempRef(1, IrType.I32), span("Irred.kt", 6)),
                    ),
                    IrTerminator.Branch(IrAtom.ParamRef(0, "c", IrType.BOOL), 2, 3, span("Irred.kt", 7)),
                ),
                IrBlock(2, "loop_b", emptyList(), IrTerminator.Goto(1, span("Irred.kt", 8))),
                IrBlock(3, "exit", emptyList(), IrTerminator.Return(IrAtom.LocalRef(0, "sum", IrType.I32), span("Irred.kt", 9))),
            ),
            isEntry = true,
            span = span("Irred.kt", 2),
        )
        val mod = IrModule("app.main", listOf(fn), emptyList(), emptyList(), noFloat = true)
        val res = StorageAnalyzer.analyze(mod)
        assertTrue(res.passed, "Irreducible loop with clean scratch must pass: ${res.diagnostics}")
        val plan = assertNotNull(res.plan)
        val alloc = plan.allocations.single { it.siteId == "alloc:app.main:slot_0" }
        assertEquals(StorageScopeKind.ITERATION_SCRATCH, alloc.scope, "Tarjan SCC must detect irreducible loop as ITERATION_SCRATCH")
        assertTrue(StoragePlanValidator.validate(mod, plan).passed)
    }

    @Test
    fun h2AllSevenAliasAndEffectEngineFixesVerified() {
        // 1. 3-slot scratch packing overlap bug fix: A=[0..10] 16B, B=[0..2] 16B, C=[4..10] 32B inside a loop!
        //    A and B are live together (A@0..16, B@16..32); C overlaps A in time, so C CANNOT be placed at offset 0
        //    even if B is disjoint! C can go at offset 16 (range 16..48, disjoint from A's 0..16 and B's time [0..2])!
        val threeSlotMod = EffectModule(
            entryFunctionId = "app.main",
            functions = listOf(
                EffectFunction(
                    id = "app.main",
                    name = "main",
                    paramNames = emptyList(),
                    blocks = listOf(
                        EffectBlock(
                            id = 0,
                            label = "loop",
                            ops = listOf(
                                EffectOp.Alloc("slotA", "a", StorageScopeKind.LOCAL_FRAME, elementCount = 4L, elementPayloadMaxBytes = 4L, span = span("Pack.kt", 3)),
                                EffectOp.Alloc("slotB", "b", StorageScopeKind.LOCAL_FRAME, elementCount = 4L, elementPayloadMaxBytes = 4L, span = span("Pack.kt", 4)),
                                EffectOp.Read("b", span("Pack.kt", 5)), // B dies here
                                EffectOp.Alloc("slotC", "c", StorageScopeKind.LOCAL_FRAME, elementCount = 8L, elementPayloadMaxBytes = 4L, span = span("Pack.kt", 6)),
                                EffectOp.Read("a", span("Pack.kt", 7)), // A still live alongside C!
                                EffectOp.Read("c", span("Pack.kt", 8)),
                            ),
                            terminator = EffectTerminator.Branch(0, 1, span("Pack.kt", 9)),
                        ),
                        EffectBlock(1, "exit", emptyList(), EffectTerminator.Return(null, span("Pack.kt", 10))),
                    ),
                    isEntry = true,
                    span = span("Pack.kt", 2),
                ),
            ),
        )
        val packRes = AliasAndEffectEngine.analyze(threeSlotMod)
        assertTrue(packRes.analysis.passed, "3-slot packing must succeed cleanly: ${packRes.analysis.diagnostics}")
        val packPlan = assertNotNull(packRes.analysis.plan)
        val pA = packPlan.allocations.single { it.siteId == "slotA" }
        val pC = packPlan.allocations.single { it.siteId == "slotC" }
        val aEnd = pA.offsetBytes + pA.sizeBytes
        val cEnd = pC.offsetBytes + pC.sizeBytes
        assertFalse(pA.offsetBytes < cEnd && pC.offsetBytes < aEnd, "Simultaneously live slotA and slotC must NEVER overlap in bytes!")
        assertTrue(StoragePlanValidator.validateEffectPlan(threeSlotMod, packPlan).passed)

        // 2. Same-function FieldStore escape (ITERATION_SCRATCH stored into same-function LOCAL_FRAME object) -> KOTL-XMM-004!
        val sameFnFieldMod = EffectModule(
            entryFunctionId = "app.main",
            functions = listOf(
                EffectFunction(
                    id = "app.main",
                    name = "main",
                    paramNames = emptyList(),
                    blocks = listOf(
                        EffectBlock(
                            id = 0,
                            label = "outer",
                            ops = listOf(EffectOp.Alloc("holder", "h", StorageScopeKind.LOCAL_FRAME, elementCount = 1L, elementPayloadMaxBytes = 16L, span = span("SF.kt", 3))),
                            terminator = EffectTerminator.Goto(1, span("SF.kt", 4)),
                        ),
                        EffectBlock(
                            id = 1,
                            label = "loop",
                            ops = listOf(
                                EffectOp.Alloc("iter_buf", "tmp", StorageScopeKind.LOCAL_FRAME, elementCount = 4L, elementPayloadMaxBytes = 4L, span = span("SF.kt", 5)),
                                EffectOp.FieldStore("h", "last", "tmp", span("SF.kt", 6)),
                            ),
                            terminator = EffectTerminator.Branch(1, 2, span("SF.kt", 7)),
                        ),
                        EffectBlock(2, "exit", listOf(EffectOp.Read("h", span("SF.kt", 8))), EffectTerminator.Return(null, span("SF.kt", 9))),
                    ),
                    isEntry = true,
                    span = span("SF.kt", 2),
                ),
            ),
        )
        val sfRes = AliasAndEffectEngine.analyze(sameFnFieldMod)
        assertFalse(sfRes.analysis.passed, "Same-function ITERATION_SCRATCH -> LOCAL_FRAME FieldStore must be rejected")
        assertTrue(sfRes.analysis.diagnostics.any { it.code == "KOTL-XMM-004" && it.siteId == "iter_buf" })

        // 3. Interprocedural overwritten callback (helper1 registers 'rx', helper2 overwrites 'rx' without deregister) -> KOTL-XMM-006!
        val interCbMod = EffectModule(
            entryFunctionId = "app.main",
            globals = listOf(EffectGlobal("buf", sizeBytes = 32L, span = span("Cb.kt", 1))),
            functions = listOf(
                EffectFunction(
                    id = "app.reg1",
                    name = "reg1",
                    paramNames = emptyList(),
                    blocks = listOf(
                        EffectBlock(
                            0,
                            "e",
                            listOf(
                                EffectOp.LoadGlobal("b", "buf", span("Cb.kt", 4)),
                                EffectOp.RegisterCallback("rx", "cb1", StorageScopeKind.STATIC_STARTUP, listOf("b"), span = span("Cb.kt", 5)),
                            ),
                            EffectTerminator.Return(null, span("Cb.kt", 6)),
                        ),
                    ),
                    span = span("Cb.kt", 3),
                ),
                EffectFunction(
                    id = "app.reg2",
                    name = "reg2",
                    paramNames = emptyList(),
                    blocks = listOf(
                        EffectBlock(
                            0,
                            "e",
                            listOf(
                                EffectOp.LoadGlobal("b", "buf", span("Cb.kt", 9)),
                                EffectOp.RegisterCallback("rx", "cb2", StorageScopeKind.STATIC_STARTUP, listOf("b"), span = span("Cb.kt", 10)),
                            ),
                            EffectTerminator.Return(null, span("Cb.kt", 11)),
                        ),
                    ),
                    span = span("Cb.kt", 8),
                ),
                EffectFunction(
                    id = "app.main",
                    name = "main",
                    paramNames = emptyList(),
                    blocks = listOf(
                        EffectBlock(
                            0,
                            "e",
                            listOf(
                                EffectOp.Call("app.reg1", emptyList(), null, span = span("Cb.kt", 14)),
                                EffectOp.Call("app.reg2", emptyList(), null, span = span("Cb.kt", 15)),
                            ),
                            EffectTerminator.Return(null, span("Cb.kt", 16)),
                        ),
                    ),
                    isEntry = true,
                    span = span("Cb.kt", 13),
                ),
            ),
        )
        val interCbRes = AliasAndEffectEngine.analyze(interCbMod)
        assertFalse(interCbRes.analysis.passed, "Interprocedural overwritten callback must fail closed")
        assertTrue(interCbRes.analysis.diagnostics.any { it.code == "KOTL-XMM-006" })

        // 4. Conditional double-release / release of unheld slot (`if (c) acquire(s)` then `release(s)`) -> KOTL-XMM-008!
        val condRelMod = EffectModule(
            entryFunctionId = "app.main",
            functions = listOf(
                EffectFunction(
                    id = "app.main",
                    name = "main",
                    paramNames = emptyList(),
                    blocks = listOf(
                        EffectBlock(0, "entry", emptyList(), EffectTerminator.Branch(1, 2, span("Rel.kt", 3))),
                        EffectBlock(1, "acq", listOf(EffectOp.AcquireSlot("s0", "pool", 2, span("Rel.kt", 4))), EffectTerminator.Goto(2, span("Rel.kt", 5))),
                        EffectBlock(2, "join", listOf(EffectOp.ReleaseSlot("s0", span("Rel.kt", 6))), EffectTerminator.Return(null, span("Rel.kt", 7))),
                    ),
                    isEntry = true,
                    span = span("Rel.kt", 2),
                ),
            ),
        )
        val condRelRes = AliasAndEffectEngine.analyze(condRelMod)
        assertFalse(condRelRes.analysis.passed, "Releasing conditionally acquired slot must fail closed")
        assertTrue(condRelRes.analysis.diagnostics.any { it.code == "KOTL-XMM-008" })

        // 5. Monotone joinStates convergence: two branches acquire slot at distinct spans, join into loop -> converges without KOTL-XMM-011!
        val monoMod = EffectModule(
            entryFunctionId = "app.main",
            functions = listOf(
                EffectFunction(
                    id = "app.main",
                    name = "main",
                    paramNames = emptyList(),
                    blocks = listOf(
                        EffectBlock(0, "entry", emptyList(), EffectTerminator.Branch(1, 2, span("Mono.kt", 3))),
                        EffectBlock(1, "b1", listOf(EffectOp.AcquireSlot("h", "p", 2, span("Mono.kt", 4))), EffectTerminator.Goto(3, span("Mono.kt", 5))),
                        EffectBlock(2, "b2", listOf(EffectOp.AcquireSlot("h", "p", 2, span("Mono.kt", 6))), EffectTerminator.Goto(3, span("Mono.kt", 7))),
                        EffectBlock(3, "loop", emptyList(), EffectTerminator.Branch(3, 4, span("Mono.kt", 8))),
                        EffectBlock(4, "exit", listOf(EffectOp.ReleaseSlot("h", span("Mono.kt", 9))), EffectTerminator.Return(null, span("Mono.kt", 10))),
                    ),
                    isEntry = true,
                    span = span("Mono.kt", 2),
                ),
            ),
        )
        val monoRes = AliasAndEffectEngine.analyze(monoMod, budgets = StorageBudgetConfig(maxFixpointIterations = 12))
        assertTrue(monoRes.analysis.passed, "Monotone joinStates must converge cleanly without oscillation: ${monoRes.analysis.diagnostics}")

        // 6. Inner-loop vs outer-loop reference cycle -> distinct loop SCC commonOwnerGroup -> KOTL-XMM-007!
        val nestedLoopCycle = EffectModule(
            entryFunctionId = "app.main",
            functions = listOf(
                EffectFunction(
                    id = "app.main",
                    name = "main",
                    paramNames = emptyList(),
                    blocks = listOf(
                        EffectBlock(0, "outer_hdr", listOf(EffectOp.Alloc("outer_obj", "o", StorageScopeKind.LOCAL_FRAME, elementCount = 1L, elementPayloadMaxBytes = 8L, span = span("Nest.kt", 3))), EffectTerminator.Goto(1, span("Nest.kt", 4))),
                        EffectBlock(
                            1,
                            "inner_hdr",
                            listOf(
                                EffectOp.Alloc("inner_obj", "i", StorageScopeKind.LOCAL_FRAME, elementCount = 1L, elementPayloadMaxBytes = 8L, span = span("Nest.kt", 5)),
                                EffectOp.FieldStore("o", "child", "i", span("Nest.kt", 6)),
                                EffectOp.FieldStore("i", "parent", "o", span("Nest.kt", 7)),
                            ),
                            EffectTerminator.Branch(1, 2, span("Nest.kt", 8)),
                        ),
                        EffectBlock(2, "outer_tail", emptyList(), EffectTerminator.Branch(0, 3, span("Nest.kt", 9))),
                        EffectBlock(3, "exit", emptyList(), EffectTerminator.Return(null, span("Nest.kt", 10))),
                    ),
                    isEntry = true,
                    span = span("Nest.kt", 2),
                ),
            ),
        )
        val nestedCycleRes = AliasAndEffectEngine.analyze(nestedLoopCycle)
        assertFalse(nestedCycleRes.analysis.passed, "Inner-loop vs outer-loop reference cycle must be rejected as cross-lifetime")
        assertTrue(nestedCycleRes.analysis.diagnostics.any { it.code == "KOTL-XMM-007" }, "Expected KOTL-XMM-007: ${nestedCycleRes.analysis.diagnostics}")

        // 7. Effect backward-liveness loop-carried alias survival (`prev` read after next iteration's Alloc) -> KOTL-XMM-004!
        val loopCarryMod = EffectModule(
            entryFunctionId = "app.main",
            functions = listOf(
                EffectFunction(
                    id = "app.main",
                    name = "main",
                    paramNames = emptyList(),
                    blocks = listOf(
                        EffectBlock(
                            0,
                            "loop",
                            listOf(
                                EffectOp.Alloc("iter_slot", "cur", StorageScopeKind.LOCAL_FRAME, elementCount = 4L, elementPayloadMaxBytes = 4L, span = span("Carry.kt", 4)),
                                EffectOp.Read("prev", span("Carry.kt", 5)),
                                EffectOp.Alias("prev", "cur", span("Carry.kt", 6)),
                            ),
                            EffectTerminator.Branch(0, 1, span("Carry.kt", 7)),
                        ),
                        EffectBlock(1, "exit", emptyList(), EffectTerminator.Return(null, span("Carry.kt", 8))),
                    ),
                    isEntry = true,
                    span = span("Carry.kt", 2),
                ),
            ),
        )
        val loopCarryRes = AliasAndEffectEngine.analyze(loopCarryMod)
        assertFalse(loopCarryRes.analysis.passed, "Effect loop-carried alias surviving across Alloc must fail closed")
        assertTrue(loopCarryRes.analysis.diagnostics.any { it.code == "KOTL-XMM-004" && it.siteId == "iter_slot" })
    }

    @Test
    fun h3TransitivePeakScratchSumsCallerAndCalleeAndM1FingerprintsAvoidCollisions() {
        val mod = compileKotl(
            """
            package app

            fun innerWork(): Int {
                var s = 0
                var k = 0
                while (k < 2) {
                    val b = IntArray(32) // 128 bytes scratch
                    b[0] = k
                    s += b[0]
                    k++
                }
                return s
            }

            fun main(): Int {
                var acc = 0
                var i = 0
                while (i < 2) {
                    val a = IntArray(16) // 64 bytes scratch
                    a[0] = innerWork()
                    acc += a[0]
                    i++
                }
                return acc
            }
            """.trimIndent(),
            filename = "TransScratch.kt",
        )
        val base = StorageAnalyzer.analyze(mod).requirePassed()
        // Transitive scratch = 64 (main) + 128 (innerWork) = 192 bytes!
        assertEquals(192L, base.peakScratchBytes, "Transitive peakScratchBytes must sum caller (64B) + callee (128B) = 192B")
        val exactOk = StorageAnalyzer.analyze(mod, budgets = StorageBudgetConfig(maxScratchBytes = 192L))
        assertTrue(exactOk.passed)
        val overBy1 = StorageAnalyzer.analyze(mod, budgets = StorageBudgetConfig(maxScratchBytes = 191L))
        assertFalse(overBy1.passed)
        assertTrue(overBy1.diagnostics.any { it.code == "KOTL-XMM-012" })

        // M1: Collision-free fingerprinting detects Fault.detail & SourceSpan differences!
        val f1 = IrFunction("app.main", "main", "app", "app", emptyList(), IrType.UNIT, emptyList(), emptyList(), emptyList(), listOf(IrBlock(0, "e", emptyList(), IrTerminator.Fault(IrFaultKind.UNREACHABLE, "reason_A", span("A.kt", 1)))), isEntry = true, span = span("A.kt", 1))
        val f2 = IrFunction("app.main", "main", "app", "app", emptyList(), IrType.UNIT, emptyList(), emptyList(), emptyList(), listOf(IrBlock(0, "e", emptyList(), IrTerminator.Fault(IrFaultKind.UNREACHABLE, "reason_B", span("A.kt", 1)))), isEntry = true, span = span("A.kt", 1))
        assertNotEquals(
            StorageFingerprints.irFingerprintSha256(IrModule("app.main", listOf(f1), emptyList(), emptyList(), true)),
            StorageFingerprints.irFingerprintSha256(IrModule("app.main", listOf(f2), emptyList(), emptyList(), true)),
        )
    }
}
