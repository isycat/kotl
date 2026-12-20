package com.sunnychung.lib.multiplatform.kotlite.compiler

import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StandardStorageContracts
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageBudgetConfig
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageDiagnosticCodes
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageFingerprints
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StoragePlan
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StoragePlanValidator
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceSpan
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Adversarial regression tests covering every Critical (C1-C5), High (H2, H5),
 * Medium (M5, M6, M7), and Low (L1-L5) finding in `:compiler` and `:compiler.storage`.
 */
class Phase7AdversarialSecurityTest {

    private fun checkEnv(
        intrinsics: List<IntrinsicContract> = StandardBoardIntrinsics.ALL,
    ): ExecutionEnvironment = ExecutionEnvironment.trusted {
        install(AllStdLibModules { })
        IntrinsicDeclarations.registerForChecking(this, intrinsics)
    }

    private fun compilePhase7(
        code: String,
        entry: String = "main",
        config: LoweringConfig = LoweringConfig(
            allowFloatingPoint = false,
            intrinsics = StandardBoardIntrinsics.ALL,
            entryFunctionName = entry,
            pruneUnreachableBeforeLowering = true,
            profile = LoweringProfile.PHASE7_IDIOMATIC,
        ),
    ): CompiledIrResult {
        val mod = ModuleUnit(
            moduleId = "app",
            sources = listOf(SourceUnit("Main.kt", code)),
        )
        val graph = KotlFrontendV1.exportModuleGraph(listOf(mod), checkEnv(config.intrinsics))
        return KotlCompilerPipeline.compile(graph, config)
    }

    /**
     * Forges and cryptographically re-signs a minimal StoragePlan for [module] so we can prove
     * [StoragePlanValidator] independently rejects unsafe IR with [expectedCode] even if an
     * attacker bypasses [StorageAnalyzer] and forges valid fingerprints!
     */
    private fun validateForgedSignedPlan(
        module: IrModule,
        budgets: StorageBudgetConfig = StorageBudgetConfig(),
    ) = StoragePlanValidator.validate(
        module = module,
        plan = run {
            val base = StoragePlan(
                planVersion = 1,
                irFingerprintSha256 = StorageFingerprints.irFingerprintSha256(module),
                targetProfileSha256 = StorageFingerprints.targetProfileSha256(budgets),
                contractsFingerprint = StorageFingerprints.contractsFingerprint(StandardStorageContracts.ALL),
                compilerFlagsFingerprint = StorageFingerprints.compilerFlagsFingerprint(budgets.compilerFlags),
                planFingerprintSha256 = "",
                obligationsVerified = true,
                regions = emptyList(),
                allocations = emptyList(),
                callGraphEdges = emptyList(),
                functionSummaries = emptyMap(),
                peakStaticBytes = 0L,
                peakScratchBytes = 0L,
                maxEstimatedIrFrameBytes = 0L,
            )
            base.copy(planFingerprintSha256 = StorageFingerprints.computePlanFingerprint(base))
        },
        budgets = budgets,
        contracts = StandardStorageContracts.ALL,
    )

    private fun assertRejectedByBothAnalyzerAndValidator(
        module: IrModule,
        expectedCode: String,
        label: String,
        budgets: StorageBudgetConfig = StorageBudgetConfig(),
    ) {
        val analyzed = StorageAnalyzer.analyze(
            module = module,
            budgets = budgets,
            contracts = StandardStorageContracts.ALL,
        )
        assertFalse(analyzed.passed, "[$label] StorageAnalyzer MUST fail closed, but passed!")
        assertTrue(
            analyzed.diagnostics.any { it.code == expectedCode },
            "[$label] Expected StorageAnalyzer $expectedCode, got: ${analyzed.diagnostics.map { "${it.code}: ${it.summary}" }}",
        )

        val validated = validateForgedSignedPlan(module, budgets)
        assertFalse(validated.passed, "[$label] Independent StoragePlanValidator MUST fail closed on forged plan!")
        assertTrue(
            validated.diagnostics.any { it.code == expectedCode },
            "[$label] Expected StoragePlanValidator $expectedCode, got: ${validated.diagnostics.map { "${it.code}: ${it.summary}" }}",
        )
    }

    // =========================================================================
    // C1: ConstructStructVal & FieldGet origin laundering + loop back-edge
    // =========================================================================
    @Test
    fun c1StringBearingDataClassIsStructRefAndCannotReturnFormattedLocalBuffer() {
        val code = """
            data class Msg(val s: String)
            fun bad(n: Int): Msg = Msg("n=${'$'}n")
            fun main() {
                val m = bad(42)
                writeLog(m.s)
            }
        """.trimIndent()
        val compiled = compilePhase7(code)
        // C1: Msg contains StrView -> MUST be StructRef (not StructVal!)
        val badFn = compiled.module.functions.single { it.kotlinName == "bad" }
        assertTrue(
            badFn.returnType is IrType.StructRef,
            "Msg(val s: String) must be lowered as StructRef, got ${badFn.returnType}",
        )
        // Returning Msg("n=$n") stores local sbuf into CALLER_SLOT struct -> KOTL-XMM-004 in BOTH analyzer & validator!
        assertRejectedByBothAnalyzerAndValidator(
            compiled.module,
            StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
            "C1-Msg-return",
        )
    }

    @Test
    fun c1FieldGetPropagatesStoredLocalStringOriginAndRejectsEscapeAndLoopSurvival() {
        // 1. FieldGet laundering: `val h = Holder("n=$n"); return h.s`
        val fieldGetEscape = compilePhase7(
            """
            class Holder(var s: String)
            fun bad(n: Int): String {
                val h = Holder("n=${'$'}n")
                return h.s
            }
            fun main() {
                writeLog(bad(7))
            }
            """.trimIndent(),
        )
        assertRejectedByBothAnalyzerAndValidator(
            fieldGetEscape.module,
            StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
            "C1-FieldGet-escape",
        )

        // 2. Loop back-edge survival via FieldSet into outer Holder:
        val loopSurvival = compilePhase7(
            """
            class Holder(var s: String)
            fun main() {
                val h = Holder("init")
                for (i in 0 until 3) {
                    h.s = "i=${'$'}i"
                }
                writeLog(h.s)
            }
            """.trimIndent(),
        )
        assertRejectedByBothAnalyzerAndValidator(
            loopSurvival.module,
            StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
            "C1-Loop-Holder-survival",
        )
    }

    @Test
    fun c1RawIrConstructStructValWithStrViewStillFailsClosedInAnalyzerAndValidator() {
        // Defense-in-depth: even if hand-crafted IR constructs a StructVal holding a StrView from FormatString,
        // BOTH StorageAnalyzer and StoragePlanValidator track ConstructStructVal origins and reject escape!
        val sp = SourceSpan("raw.kt", 1, 1, 0, 1)
        val msgStruct = IrStructDef(
            id = "raw.Msg",
            kotlinName = "Msg",
            fqn = "raw.Msg",
            moduleId = "app",
            isData = true,
            hasMutableFields = false,
            fields = listOf(IrStructField(0, "s", "s", IrType.StrView(), false, sp)),
            span = sp,
        )
        val badFn = IrFunction(
            id = "app.bad",
            kotlinName = "bad",
            moduleId = "app",
            packageName = "app",
            params = listOf(IrParam(0, "n", "n", IrType.I32, sp)),
            returnType = IrType.StructVal("raw.Msg"),
            isEntry = false,
            isSyntheticInitializer = false,
            locals = emptyList(),
            temps = listOf(
                IrTempDecl(0, IrType.StrView(11)),
                IrTempDecl(1, IrType.StructVal("raw.Msg")),
            ),
            arraySlots = emptyList(),
            byteBufSlots = listOf(IrByteBufSlot(0, 11, sp)),
            blocks = listOf(
                IrBlock(
                    id = 0,
                    label = "entry",
                    statements = listOf(
                        IrStmt.FormatString(0, 11, listOf(IrAtom.ParamRef(0, "n", IrType.I32)), 0, sp),
                        IrStmt.EvalTemp(
                            1,
                            IrType.StructVal("raw.Msg"),
                            IrExpr.ConstructStructVal("raw.Msg", listOf(IrAtom.TempRef(0, IrType.StrView(11))), sp),
                            sp,
                        ),
                    ),
                    terminator = IrTerminator.Return(IrAtom.TempRef(1, IrType.StructVal("raw.Msg")), sp),
                ),
            ),
            span = sp,
        )
        val mainFn = IrFunction(
            id = "app.main",
            kotlinName = "main",
            moduleId = "app",
            packageName = "app",
            params = emptyList(),
            returnType = IrType.UNIT,
            isEntry = true,
            isSyntheticInitializer = false,
            locals = emptyList(),
            temps = listOf(IrTempDecl(0, IrType.StructVal("raw.Msg"))),
            arraySlots = emptyList(),
            blocks = listOf(
                IrBlock(
                    id = 0,
                    label = "entry",
                    statements = listOf(
                        IrStmt.Call("app.bad", listOf(IrAtom.ConstI32(42)), 0, IrType.StructVal("raw.Msg"), sp),
                    ),
                    terminator = IrTerminator.Return(null, sp),
                ),
            ),
            span = sp,
        )
        val rawMod = IrModule(
            entryFunctionId = "app.main",
            functions = listOf(badFn, mainFn),
            globals = emptyList(),
            intrinsics = emptyList(),
            noFloat = true,
            structs = listOf(msgStruct),
        )
        IrVerifier.verify(rawMod)
        assertRejectedByBothAnalyzerAndValidator(
            rawMod,
            StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
            "C1-Raw-ConstructStructVal",
        )
    }

    // =========================================================================
    // C2: Caller-materialized callslot_* lives in caller frame (rank 1), NOT CALLER_SLOT (rank 3)!
    // =========================================================================
    @Test
    fun c2CallerMaterializedSlotCannotEscapeIntoParamFieldOrReturnedHolder() {
        val leakIntoParam = compilePhase7(
            """
            class Counter(var x: Int)
            class Holder(var c: Counter)
            fun makeCounter(): Counter = Counter(1)
            fun leak(h: Holder) {
                h.c = makeCounter()
            }
            fun main(): Int {
                val h = Holder(Counter(0))
                leak(h)
                return h.c.x
            }
            """.trimIndent(),
        )
        assertRejectedByBothAnalyzerAndValidator(
            leakIntoParam.module,
            StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
            "C2-leak-param-field",
        )

        val leakViaReturnedHolder = compilePhase7(
            """
            class Counter(var x: Int)
            class Holder(var c: Counter)
            fun makeCounter(): Counter = Counter(1)
            fun makeHolder(): Holder {
                val c = makeCounter()
                return Holder(c)
            }
            fun main(): Int {
                val h = makeHolder()
                return h.c.x
            }
            """.trimIndent(),
        )
        assertRejectedByBothAnalyzerAndValidator(
            leakViaReturnedHolder.module,
            StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
            "C2-makeHolder-return",
        )
    }

    // =========================================================================
    // C3: Interprocedural FieldSet retention & independent validator check
    // =========================================================================
    @Test
    fun c3InterproceduralFieldSetRetentionFailsClosedInAnalyzerAndForgedPlanValidator() {
        val compiled = compilePhase7(
            """
            class Holder(var s: String)
            fun put(h: Holder, v: String) {
                h.s = v
            }
            fun corrupt(h: Holder) {
                val n = 42
                put(h, "n=${'$'}n")
            }
            fun main() {
                val h = Holder("ok")
                corrupt(h)
                writeLog(h.s)
            }
            """.trimIndent(),
        )
        assertRejectedByBothAnalyzerAndValidator(
            compiled.module,
            StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
            "C3-interprocedural-FieldSet",
        )
    }

    // =========================================================================
    // C4: StoreCell / LoadCell points-to, retention & escape verification
    // =========================================================================
    @Test
    fun c4StoreCellEscapeThroughCapturingClosureFailsClosedInAnalyzerAndValidator() {
        val compiled = compilePhase7(
            """
            fun produce(sink: (String) -> Unit) {
                val n = 42
                sink("n=${'$'}n")
            }
            fun main() {
                var saved = ""
                produce { saved = it }
                writeLog(saved)
            }
            """.trimIndent(),
        )
        assertRejectedByBothAnalyzerAndValidator(
            compiled.module,
            StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
            "C4-StoreCell-escape",
        )
    }

    // =========================================================================
    // C5: DispatchCallback, global init callbacks & sound interprocedural KOTL-XMM-006
    // =========================================================================
    @Test
    fun c5HandlerNestedRegistrationConditionalClearRegisterThenClearAndGlobalInitAllFailClosed() {
        // 1. Handler body nested registerHandler capturing handler-local `x`!
        val nestedHandler = compilePhase7(
            """
            var g = 0
            fun main() {
                registerHandler {
                    var x = 1
                    registerHandler { x += 1; g += x }
                }
                dispatchHandler()
                dispatchHandler()
            }
            """.trimIndent(),
        )
        // Must fail closed with KOTL-XMM-004 (escaping handler local) and/or KOTL-XMM-006 (un-cleared overwrite)
        val nestedAnalyzed = StorageAnalyzer.analyze(nestedHandler.module, contracts = StandardStorageContracts.ALL)
        assertFalse(nestedAnalyzed.passed, "C5a: nested handler registration must fail closed")
        assertTrue(
            nestedAnalyzed.diagnostics.any {
                it.code == StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE ||
                    it.code == StorageDiagnosticCodes.OVERWRITTEN_CALLBACK_RETENTION
            },
            "C5a: expected KOTL-XMM-004 or KOTL-XMM-006, got ${nestedAnalyzed.diagnostics}",
        )
        val nestedVal = validateForgedSignedPlan(nestedHandler.module)
        assertFalse(nestedVal.passed, "C5a: validator must reject nested handler registration")
        assertTrue(
            nestedVal.diagnostics.any {
                it.code == StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE ||
                    it.code == StorageDiagnosticCodes.OVERWRITTEN_CALLBACK_RETENTION
            },
            "C5a: validator expected KOTL-XMM-004 or KOTL-XMM-006, got ${nestedVal.diagnostics}",
        )

        // 2. Conditional clear before register when already active -> KOTL-XMM-006!
        val condClear = compilePhase7(
            """
            var g = 0
            fun maybeReplace(c: Boolean) {
                if (c) clearHandler()
                registerHandler { g += 2 }
            }
            fun main() {
                registerHandler { g += 1 }
                maybeReplace(false)
                dispatchHandler()
            }
            """.trimIndent(),
        )
        assertRejectedByBothAnalyzerAndValidator(
            condClear.module,
            StorageDiagnosticCodes.OVERWRITTEN_CALLBACK_RETENTION,
            "C5b-conditional-clear",
        )

        // 3. Register-then-clear helper called while already active -> KOTL-XMM-006!
        val regThenClear = compilePhase7(
            """
            var g = 0
            fun tempReg() {
                registerHandler { g += 2 }
                clearHandler()
            }
            fun main() {
                registerHandler { g += 1 }
                tempReg()
            }
            """.trimIndent(),
        )
        assertRejectedByBothAnalyzerAndValidator(
            regThenClear.module,
            StorageDiagnosticCodes.OVERWRITTEN_CALLBACK_RETENTION,
            "C5c-register-then-clear",
        )

        // 4. Global initializer registering callback + main registering without clearHandler() -> KOTL-XMM-006!
        val globalInitCb = compilePhase7(
            """
            var g = 0
            fun bootInit(): Int {
                registerHandler { g += 1 }
                return 1
            }
            val bootToken = bootInit()
            fun main() {
                registerHandler { g += bootToken }
                dispatchHandler()
            }
            """.trimIndent(),
        )
        assertRejectedByBothAnalyzerAndValidator(
            globalInitCb.module,
            StorageDiagnosticCodes.OVERWRITTEN_CALLBACK_RETENTION,
            "C5d-global-init-callback",
        )

        // 5. Positive control: unconditional clearHandler() before registerHandler() MUST PASS!
        val safeReplace = compilePhase7(
            """
            var g = 0
            fun safeReplace() {
                clearHandler()
                registerHandler { g += 2 }
            }
            fun main(): Int {
                registerHandler { g += 1 }
                safeReplace()
                dispatchHandler()
                clearHandler()
                return g
            }
            """.trimIndent(),
        )
        val okRes = StorageAnalyzer.analyze(safeReplace.module, contracts = StandardStorageContracts.ALL)
        assertTrue(okRes.passed, "C5 positive control must pass: ${okRes.diagnostics}")
        val okVal = StoragePlanValidator.validate(safeReplace.module, assertNotNull(okRes.plan), contracts = StandardStorageContracts.ALL)
        assertTrue(okVal.passed, "C5 positive control validator must pass: ${okVal.diagnostics}")
    }

    // =========================================================================
    // H2: Forward-order StructVal vs StructRef fixed-point classification
    // =========================================================================
    @Test
    fun h2ForwardOrderDataClassReferencingArrayBearingDataClassClassifiesBothAsStructRef() {
        val compiled = compilePhase7(
            """
            data class A(val b: B)
            data class B(val arr: IntArray)
            fun main(): Int {
                val arr = IntArray(3)
                arr[0] = 10
                val b = B(arr)
                val a = A(b)
                return a.b.arr[0]
            }
            """.trimIndent(),
        )
        val mainFn = compiled.module.functions.single { it.isEntry }
        val allocStructs = mainFn.blocks.flatMap { it.statements }.filterIsInstance<IrStmt.AllocStruct>()
        val structIds = allocStructs.map { it.structId }.toSet()
        assertEquals(2, structIds.size, "Both A and B must be lowered as StructRef via AllocStruct, got $allocStructs")
        val res = StorageAnalyzer.analyze(compiled.module, contracts = StandardStorageContracts.ALL)
        assertTrue(res.passed, "Expected H2 storage verification to pass: ${res.diagnostics}")
        val vRes = StoragePlanValidator.validate(compiled.module, assertNotNull(res.plan), contracts = StandardStorageContracts.ALL)
        assertTrue(vRes.passed, "Expected H2 validator to pass: ${vRes.diagnostics}")
    }

    // =========================================================================
    // H5: Eager IntArray.map non-Int rejection & non-numeric Sequence.sum rejection
    // =========================================================================
    @Test
    fun h5EagerIntArrayMapRejectsNonIntTransform() {
        val ex = assertFailsWith<IrLoweringException> {
            compilePhase7(
                """
                fun main(): Int {
                    val a = IntArray(3)
                    return a.map { it.toLong() }.size
                }
                """.trimIndent(),
            )
        }
        assertTrue(
            ex.errors.any { it.code == "KOTL-IR-MAP-ELEM-TYPE" },
            "Expected KOTL-IR-MAP-ELEM-TYPE, got ${ex.errors}",
        )
    }

    // =========================================================================
    // M5: User-declared data class equals/toString overrides fail closed
    // =========================================================================
    @Test
    fun m5UserDeclaredDataClassEqualsAndToStringOverridesFailClosed() {
        val eqEx = assertFailsWith<IrLoweringException> {
            compilePhase7(
                """
                data class BadEq(val x: Int) {
                    override fun equals(other: Any?): Boolean = false
                }
                fun main(): Int {
                    val a = BadEq(1)
                    val b = BadEq(1)
                    return if (a == b) 1 else 0
                }
                """.trimIndent(),
            )
        }
        assertTrue(
            eqEx.errors.any { it.code == "KOTL-IR-DATACLASS-OVERRIDE" },
            "Expected KOTL-IR-DATACLASS-OVERRIDE for custom equals, got ${eqEx.errors}",
        )

        val strEx = assertFailsWith<IrLoweringException> {
            compilePhase7(
                """
                data class BadStr(val x: Int) {
                    override fun toString(): String = "custom"
                }
                fun main(): Int = BadStr(1).x
                """.trimIndent(),
            )
        }
        assertTrue(
            strEx.errors.any { it.code == "KOTL-IR-DATACLASS-OVERRIDE" },
            "Expected KOTL-IR-DATACLASS-OVERRIDE for custom toString, got ${strEx.errors}",
        )
    }

    // =========================================================================
    // M6: Call-graph post-order lowering propagates CALLER_SLOT fixed lengths regardless of order
    // =========================================================================
    @Test
    fun m6ReverseFileOrderCallersSeeRefinedCallerSlotArrayLength() {
        val compiled = compilePhase7(
            """
            fun caller(): Int {
                val a = makeFour()
                val b = a.map { it + 1 }
                return b.size
            }
            fun makeFour(): IntArray = IntArray(4)
            fun main(): Int = caller()
            """.trimIndent(),
        )
        val makeFour = compiled.module.functions.single { it.kotlinName == "makeFour" }
        assertEquals(IrCallerSlotReturn.IntArraySlot(0, 4), makeFour.callerSlotReturn)
        val res = StorageAnalyzer.analyze(compiled.module, contracts = StandardStorageContracts.ALL)
        assertTrue(res.passed, "M6 reverse-order caller should pass storage verification: ${res.diagnostics}")
        val vRes = StoragePlanValidator.validate(compiled.module, assertNotNull(res.plan), contracts = StandardStorageContracts.ALL)
        assertTrue(vRes.passed, "M6 validator should pass: ${vRes.diagnostics}")
    }

    // =========================================================================
    // M7 + L2: Nullable string bounds, helper return bounds, and mutable String locals (KOTL-XMM-014)
    // =========================================================================
    @Test
    fun m7AndL2NullableReturnAndMutableStringBoundsEnforceOutputCapacityXmm014() {
        // 1. Helper returning >64B string literal
        val longReturn = compilePhase7(
            """
            fun longMsg(): String = "0123456789012345678901234567890123456789012345678901234567890123456789"
            fun main() {
                writeLog(longMsg())
            }
            """.trimIndent(),
        )
        assertRejectedByBothAnalyzerAndValidator(
            longReturn.module,
            StorageDiagnosticCodes.STRING_OUTPUT_CAPACITY_EXCEEDED,
            "M7-return-bound",
        )

        // 2. Nullable String holding >64B formatted template passed via `!!`
        val nullableLong = compilePhase7(
            """
            fun main() {
                val n = 42
                val s: String? = "012345678901234567890123456789012345678901234567890123456789-${'$'}n"
                writeLog(s!!)
            }
            """.trimIndent(),
        )
        assertRejectedByBothAnalyzerAndValidator(
            nullableLong.module,
            StorageDiagnosticCodes.STRING_OUTPUT_CAPACITY_EXCEEDED,
            "M7-nullable-bound",
        )

        // 3. L2: Mutable `var s = "ok"` reassigned to >64B string MUST NOT cache 2B bound!
        val mutableReassign = compilePhase7(
            """
            fun main() {
                var s = "ok"
                s = "012345678901234567890123456789012345678901234567890123456789012345"
                writeLog(s)
            }
            """.trimIndent(),
        )
        assertRejectedByBothAnalyzerAndValidator(
            mutableReassign.module,
            StorageDiagnosticCodes.STRING_OUTPUT_CAPACITY_EXCEEDED,
            "L2-mutable-var-string",
        )
    }

    // =========================================================================
    // L1: String.isEmpty / isNotEmpty uses O(1) StrByteLen (not O(N) StrUtf16Len)
    // =========================================================================
    @Test
    fun l1StringIsEmptyUsesO1StrByteLenNotStrUtf16Len() {
        val compiled = compilePhase7(
            """
            fun check(s: String): Int = if (s.isEmpty()) 0 else if (s.isNotEmpty()) 1 else 2
            fun main(): Int = check("abc") + check("")
            """.trimIndent(),
        )
        val exprs = compiled.module.functions.flatMap { it.blocks }.flatMap { it.statements }
            .filterIsInstance<IrStmt.EvalTemp>().map { it.expr }
        assertTrue(exprs.any { it is IrExpr.StrByteLen }, "Expected StrByteLen for isEmpty/isNotEmpty")
        assertFalse(exprs.any { it is IrExpr.StrUtf16Len }, "isEmpty/isNotEmpty must NOT emit StrUtf16Len")
    }

    // =========================================================================
    // L3: REFERENCE_UNFUSED toIntArray() enforces maxStaticArrayLength (KOTL-XMM-012)
    // =========================================================================
    @Test
    fun l3ReferenceUnfusedToIntArrayEnforcesMaxStaticArrayLength() {
        val ex = assertFailsWith<IrLoweringException> {
            compilePhase7(
                code = """
                    fun main(): Int {
                        val a = IntArray(8)
                        val out = a.asSequence().take(6).toIntArray()
                        return out.size
                    }
                """.trimIndent(),
                config = LoweringConfig(
                    allowFloatingPoint = false,
                    intrinsics = StandardBoardIntrinsics.ALL,
                    maxStaticArrayLength = 5,
                    entryFunctionName = "main",
                    pruneUnreachableBeforeLowering = true,
                    profile = LoweringProfile.PHASE7_IDIOMATIC,
                    sequenceLoweringMode = SequenceLoweringMode.REFERENCE_UNFUSED,
                ),
            )
        }
        assertTrue(
            ex.errors.any { it.code == StorageDiagnosticCodes.STORAGE_CAPACITY_EXCEEDED || it.code == "KOTL-IR-ARRAY-TOO-LARGE" },
            "Expected KOTL-XMM-012 / KOTL-IR-ARRAY-TOO-LARGE, got ${ex.errors}",
        )

        // Specifically when source array fits (param IntArray without fixed len) but take(6) > maxStaticArrayLength(5):
        val ex2 = assertFailsWith<IrLoweringException> {
            compilePhase7(
                code = """
                    fun shrink(a: IntArray): Int {
                        val out = a.asSequence().take(6).toIntArray()
                        return out.size
                    }
                    fun main(): Int = shrink(IntArray(4))
                """.trimIndent(),
                config = LoweringConfig(
                    allowFloatingPoint = false,
                    intrinsics = StandardBoardIntrinsics.ALL,
                    maxStaticArrayLength = 5,
                    entryFunctionName = "main",
                    pruneUnreachableBeforeLowering = true,
                    profile = LoweringProfile.PHASE7_IDIOMATIC,
                    sequenceLoweringMode = SequenceLoweringMode.REFERENCE_UNFUSED,
                ),
            )
        }
        assertTrue(
            ex2.errors.any { it.code == StorageDiagnosticCodes.STORAGE_CAPACITY_EXCEEDED },
            "L3: Expected KOTL-XMM-012 in REFERENCE_UNFUSED toIntArray(), got ${ex2.errors}",
        )
    }

    // =========================================================================
    // L4: IrVerifier validates RegisterCallback handlerTag/arity/types & Nullable(StructRef/IntArray) returns
    // =========================================================================
    @Test
    fun l4IrVerifierRejectsInvalidCallbackTagArityAndNullableRefReturns() {
        val sp = SourceSpan("v.kt", 1, 1, 0, 1)
        val handlerFn = IrFunction(
            id = "cb.h1",
            kotlinName = "h1",
            moduleId = "app",
            packageName = "app",
            params = listOf(IrParam(0, "c0", "c0", IrType.I32, sp)),
            returnType = IrType.UNIT,
            isEntry = false,
            isSyntheticInitializer = false,
            locals = emptyList(),
            temps = emptyList(),
            arraySlots = emptyList(),
            blocks = listOf(IrBlock(0, "entry", emptyList(), IrTerminator.Return(null, sp))),
            span = sp,
        )
        val slot = IrCallbackSlot(
            slotId = "default",
            handlers = listOf(IrCallbackHandlerEntry(tag = 1, handlerFunctionId = "cb.h1", capturedParamTypes = listOf(IrType.I32), span = sp)),
            span = sp,
        )

        // 1. Bad handlerTag (99 != 1)
        val badTagMod = IrModule(
            entryFunctionId = "app.main",
            functions = listOf(
                handlerFn,
                IrFunction(
                    id = "app.main", kotlinName = "main", moduleId = "app", packageName = "app",
                    params = emptyList(), returnType = IrType.UNIT, isEntry = true, isSyntheticInitializer = false,
                    locals = emptyList(), temps = emptyList(), arraySlots = emptyList(),
                    blocks = listOf(
                        IrBlock(
                            0, "entry",
                            listOf(IrStmt.RegisterCallback("default", 99, "cb.h1", listOf(IrAtom.ConstI32(1)), emptyList(), sp)),
                            IrTerminator.Return(null, sp),
                        ),
                    ),
                    span = sp,
                ),
            ),
            globals = emptyList(), intrinsics = emptyList(), noFloat = true, callbackSlots = listOf(slot),
        )
        val tagErr = assertFailsWith<IrVerificationException> { IrVerifier.verify(badTagMod) }
        assertTrue(tagErr.errors.any { it.code == "KOTL-IRV-CALLBACK-TAG" }, "Got ${tagErr.errors}")

        // 2. Wrong capture arity (0 != 1)
        val badArityMod = badTagMod.copy(
            functions = listOf(
                handlerFn,
                badTagMod.functions[1].copy(
                    blocks = listOf(
                        IrBlock(
                            0, "entry",
                            listOf(IrStmt.RegisterCallback("default", 1, "cb.h1", emptyList(), emptyList(), sp)),
                            IrTerminator.Return(null, sp),
                        ),
                    ),
                ),
            ),
        )
        val arityErr = assertFailsWith<IrVerificationException> { IrVerifier.verify(badArityMod) }
        assertTrue(arityErr.errors.any { it.code == "KOTL-IRV-CALLBACK-ARITY" }, "Got ${arityErr.errors}")

        // 3. Wrong capture type (BOOL != I32)
        val badCapTypeMod = badTagMod.copy(
            functions = listOf(
                handlerFn,
                badTagMod.functions[1].copy(
                    blocks = listOf(
                        IrBlock(
                            0, "entry",
                            listOf(IrStmt.RegisterCallback("default", 1, "cb.h1", listOf(IrAtom.ConstBool(true)), emptyList(), sp)),
                            IrTerminator.Return(null, sp),
                        ),
                    ),
                ),
            ),
        )
        val capErr = assertFailsWith<IrVerificationException> { IrVerifier.verify(badCapTypeMod) }
        assertTrue(capErr.errors.any { it.code == "KOTL-IRV-CALLBACK-CAPTYPE" }, "Got ${capErr.errors}")

        // 4. Returning Nullable(IntArray) or Nullable(StructRef) fails closed
        val badNullArrFn = IrFunction(
            id = "app.main", kotlinName = "main", moduleId = "app", packageName = "app",
            params = emptyList(), returnType = IrType.Nullable(IrType.IntArray()), isEntry = true, isSyntheticInitializer = false,
            locals = emptyList(), temps = emptyList(), arraySlots = emptyList(),
            blocks = listOf(IrBlock(0, "entry", emptyList(), IrTerminator.Return(IrAtom.ConstNull(IrType.IntArray()), sp))),
            span = sp,
        )
        val nullArrErr = assertFailsWith<IrVerificationException> {
            IrVerifier.verify(IrModule("app.main", listOf(badNullArrFn), emptyList(), emptyList(), true))
        }
        assertTrue(nullArrErr.errors.any { it.code == "KOTL-IRV-ARRAY-RETURN" }, "Got ${nullArrErr.errors}")
    }

    // =========================================================================
    // L5: ReachabilityPruner prunes unreachable callback handlers + FQN struct resolution
    // =========================================================================
    @Test
    fun l5ReachabilityPrunerPrunesUnregisteredCallbackHandlersAndResolvesCrossPackageStructsByFqn() {
        val sp = SourceSpan("p.kt", 1, 1, 0, 1)
        val deadHandler = IrFunction(
            id = "cb.dead", kotlinName = "dead", moduleId = "app", packageName = "app",
            params = emptyList(), returnType = IrType.UNIT, isEntry = false, isSyntheticInitializer = false,
            locals = emptyList(), temps = emptyList(), arraySlots = emptyList(),
            blocks = listOf(IrBlock(0, "entry", emptyList(), IrTerminator.Return(null, sp))), span = sp,
        )
        val liveHandler = IrFunction(
            id = "cb.live", kotlinName = "live", moduleId = "app", packageName = "app",
            params = emptyList(), returnType = IrType.UNIT, isEntry = false, isSyntheticInitializer = false,
            locals = emptyList(), temps = emptyList(), arraySlots = emptyList(),
            blocks = listOf(IrBlock(0, "entry", emptyList(), IrTerminator.Return(null, sp))), span = sp,
        )
        val deadRegistrar = IrFunction(
            id = "app.deadReg", kotlinName = "deadReg", moduleId = "app", packageName = "app",
            params = emptyList(), returnType = IrType.UNIT, isEntry = false, isSyntheticInitializer = false,
            locals = emptyList(), temps = emptyList(), arraySlots = emptyList(),
            blocks = listOf(
                IrBlock(
                    0, "entry",
                    listOf(IrStmt.RegisterCallback("default", 2, "cb.dead", emptyList(), emptyList(), sp)),
                    IrTerminator.Return(null, sp),
                ),
            ),
            span = sp,
        )
        val mainFn = IrFunction(
            id = "app.main", kotlinName = "main", moduleId = "app", packageName = "app",
            params = emptyList(), returnType = IrType.UNIT, isEntry = true, isSyntheticInitializer = false,
            locals = emptyList(), temps = emptyList(), arraySlots = emptyList(),
            blocks = listOf(
                IrBlock(
                    0, "entry",
                    listOf(
                        IrStmt.RegisterCallback("default", 1, "cb.live", emptyList(), emptyList(), sp),
                        IrStmt.DispatchCallback("default", sp),
                    ),
                    IrTerminator.Return(null, sp),
                ),
            ),
            span = sp,
        )
        val mod = IrModule(
            entryFunctionId = "app.main",
            functions = listOf(deadHandler, liveHandler, deadRegistrar, mainFn),
            globals = emptyList(),
            intrinsics = emptyList(),
            noFloat = true,
            callbackSlots = listOf(
                IrCallbackSlot(
                    slotId = "default",
                    handlers = listOf(
                        IrCallbackHandlerEntry(1, "cb.live", emptyList(), sp),
                        IrCallbackHandlerEntry(2, "cb.dead", emptyList(), sp),
                    ),
                    span = sp,
                ),
            ),
        )
        val pruned = ReachabilityPruner.prune(mod)
        val keptIds = pruned.module.functions.map { it.id }.toSet()
        assertTrue("cb.live" in keptIds, "Reachable callback handler must be kept")
        assertFalse("cb.dead" in keptIds, "Unreachable callback handler must be pruned even when DispatchCallback is reachable!")
        assertEquals(listOf(1), pruned.module.callbackSlots.single().handlers.map { it.tag })

        // Cross-package same simple name `Box` resolved cleanly via FQN!
        val modA = ModuleUnit("pkgA", listOf(SourceUnit("A.kt", "package pkgA\ndata class Box(val a: Int)\nfun mkA(): Box = Box(10)")))
        val modB = ModuleUnit("pkgB", listOf(SourceUnit("B.kt", "package pkgB\ndata class Box(val b: Int, val c: Int)\nfun mkB(): Box = Box(20, 30)")))
        val modApp = ModuleUnit(
            "app",
            listOf(
                SourceUnit(
                    "Main.kt",
                    """
                    package app
                    import pkgA.mkA
                    import pkgB.mkB
                    fun main(): Int = mkA().a + mkB().b + mkB().c
                    """.trimIndent(),
                ),
            ),
            dependencies = listOf("pkgA", "pkgB"),
        )
        val graph = KotlFrontendV1.exportModuleGraph(listOf(modA, modB, modApp), checkEnv())
        val multiCompiled = KotlCompilerPipeline.compile(
            graph,
            LoweringConfig(
                allowFloatingPoint = false,
                intrinsics = StandardBoardIntrinsics.ALL,
                entryFunctionName = "main",
                pruneUnreachableBeforeLowering = true,
                profile = LoweringProfile.PHASE7_IDIOMATIC,
            ),
        )
        assertEquals(2, multiCompiled.module.structs.size, "Both pkgA.Box and pkgB.Box must coexist without collision")
    }
}
