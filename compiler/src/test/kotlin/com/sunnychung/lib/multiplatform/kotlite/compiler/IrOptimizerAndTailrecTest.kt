package com.sunnychung.lib.multiplatform.kotlite.compiler

import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StandardStorageContracts
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageBudgetConfig
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageFingerprints
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StoragePlanValidator
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.MemoryExplicitnessPolicy
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceSpan
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class IrOptimizerAndTailrecTest {

    private fun checkEnv(): ExecutionEnvironment = ExecutionEnvironment.trusted {
        install(AllStdLibModules { })
        IntrinsicDeclarations.registerForChecking(this, StandardBoardIntrinsics.ALL)
    }

    private fun compilePhase7(code: String): CompiledIrResult {
        val mod = ModuleUnit(
            moduleId = "app",
            sources = listOf(SourceUnit("Main.kt", code)),
        )
        val graph = KotlFrontendV1.exportModuleGraph(listOf(mod), checkEnv())
        val compiled = KotlCompilerPipeline.compile(
            graph = graph,
            config = LoweringConfig(
                allowFloatingPoint = false,
                intrinsics = StandardBoardIntrinsics.ALL,
                entryFunctionName = "main",
                pruneUnreachableBeforeLowering = true,
                profile = LoweringProfile.PHASE7_IDIOMATIC,
            ),
        )
        val storage = StorageAnalyzer.analyze(
            module = compiled.module,
            contracts = StandardStorageContracts.ALL,
        )
        assertTrue(storage.passed, storage.diagnostics.joinToString("\n") { it.format() })
        val plan = assertNotNull(storage.plan)
        val validated = StoragePlanValidator.validate(
            module = compiled.module,
            plan = plan,
            contracts = StandardStorageContracts.ALL,
        )
        assertTrue(validated.passed, validated.diagnostics.joinToString("\n") { it.format() })
        return compiled
    }

    @Test
    fun constantFoldingPreservesKotlinWrappingAndNeverFoldsDivByZero() {
        val compiled = compilePhase7(
            """
            fun folded(): Int {
                val wrap = 2147483647 + 1
                val minDiv = wrap / -1
                val minRem = wrap % -1
                val shift = (1 shl 33) + (16 shr 34)
                return if (minDiv == wrap && minRem == 0) shift else -1
            }

            fun divZero(x: Int): Int = x / 0

            fun main(): Int {
                val a = folded()
                return if (ticksMs() == -999999) divZero(a) else a
            }
            """.trimIndent(),
        )

        val foldedFn = compiled.module.functions.single { it.kotlinName == "folded" }
        assertEquals(1, foldedFn.blocks.size, "Dead branch in folded() must collapse to 1 block")
        val retTerm = foldedFn.blocks.single().terminator as IrTerminator.Return
        assertEquals(IrAtom.ConstI32(6), retTerm.value)

        val divZeroFn = compiled.module.functions.single { it.kotlinName == "divZero" }
        val divExprs = divZeroFn.blocks.flatMap { it.statements }
            .filterIsInstance<IrStmt.EvalTemp>()
            .map { it.expr }
            .filterIsInstance<IrExpr.Binary>()
            .filter { it.op == IrBinaryOp.DIV }
        assertEquals(1, divExprs.size, "Division by zero must NEVER be folded away")
    }

    @Test
    fun arrayLenFoldsOnAllocIntArrayButNeverOnSliceView() {
        val compiled = compilePhase7(
            """
            fun main(): Int {
                val raw = IntArray(8) { it * 2 }
                val filtered = raw.filter { it > ticksMs() }
                return raw.size + filtered.size
            }
            """.trimIndent(),
        )
        val mainFn = compiled.module.functions.single { it.isEntry }
        val arrayLens = mainFn.blocks.flatMap { it.statements }
            .filterIsInstance<IrStmt.EvalTemp>()
            .map { it.expr }
            .filterIsInstance<IrExpr.ArrayLen>()
        // `raw.size` folds to ConstI32(8), while `filtered.size` (SliceView) MUST remain an ArrayLen!
        assertEquals(1, arrayLens.size, "SliceView length must NOT be constant-folded to upper bound")
    }

    @Test
    fun checkElimProvesBoundsNullAndSkipZeroInitSoundly() {
        val compiled = compilePhase7(
            """
            fun fullInitAndSum(): Int {
                val a = IntArray(12) { it + 1 }
                var sum = 0
                for (i in 0 until a.size) {
                    sum += a[i]
                }
                return sum + a[0]
            }

            fun partialConditionalWrite(flag: Boolean): Int {
                val b = IntArray(8)
                for (i in 0 until 8) {
                    if (flag) {
                        b[i] = i
                    }
                }
                return b[3]
            }

            fun earlyBreakWrite(): Int {
                val c = IntArray(8)
                for (i in 0 until 8) {
                    if (i == 4) break
                    c[i] = i
                }
                return c[7]
            }

            fun dominatedNonNull(x: Int?): Int {
                return if (x != null) x!! + 1 else 0
            }

            fun main(): Int {
                val t = ticksMs()
                val r1 = fullInitAndSum()
                val r2 = partialConditionalWrite(t > 0)
                val r3 = earlyBreakWrite()
                val r4 = dominatedNonNull(if (t >= 0) t else null)
                return r1 + r2 + r3 + r4
            }
            """.trimIndent(),
        )

        val fullFn = compiled.module.functions.single { it.kotlinName == "fullInitAndSum" }
        val fullAllocs = fullFn.blocks.flatMap { it.statements }.filterIsInstance<IrStmt.AllocIntArray>()
        assertTrue(fullAllocs.isNotEmpty() && fullAllocs.all { it.skipZeroInit }, "Full 0..len-1 init loop must set skipZeroInit=true")
        val fullGets = fullFn.blocks.flatMap { it.statements }.filterIsInstance<IrStmt.EvalTemp>().map { it.expr }.filterIsInstance<IrExpr.ArrayGet>()
        val fullSets = fullFn.blocks.flatMap { it.statements }.filterIsInstance<IrStmt.ArraySet>()
        assertTrue(fullGets.isNotEmpty() && fullGets.none { it.boundsChecked }, "In-bounds reads must have boundsChecked=false")
        assertTrue(fullSets.isNotEmpty() && fullSets.none { it.boundsChecked }, "In-bounds writes must have boundsChecked=false")

        val partialFn = compiled.module.functions.single { it.kotlinName == "partialConditionalWrite" }
        val partialAlloc = partialFn.blocks.flatMap { it.statements }.filterIsInstance<IrStmt.AllocIntArray>().single()
        assertFalse(partialAlloc.skipZeroInit, "Conditional write loop must NOT set skipZeroInit=true")

        val breakFn = compiled.module.functions.single { it.kotlinName == "earlyBreakWrite" }
        val breakAlloc = breakFn.blocks.flatMap { it.statements }.filterIsInstance<IrStmt.AllocIntArray>().single()
        assertFalse(breakAlloc.skipZeroInit, "Loop with early break must NOT set skipZeroInit=true")

        val nnFn = compiled.module.functions.single { it.kotlinName == "dominatedNonNull" }
        val unwraps = nnFn.blocks.flatMap { it.statements }.filterIsInstance<IrStmt.EvalTemp>().map { it.expr }.filterIsInstance<IrExpr.UnwrapNullable>()
        assertTrue(unwraps.none { it.checked }, "Dominated non-null unwrap must have checked=false")
    }

    @Test
    fun tailrecLowersSelfTailRecursionToLoopAndRejectsNonTailRecursion() {
        val compiled = compilePhase7(
            """
            tailrec fun gcd(a: Int, b: Int): Int {
                return if (b == 0) a else gcd(b, a % b)
            }

            tailrec fun countdown(n: Int) {
                if (n <= 0) return
                traceEvent(1, n)
                countdown(n - 1)
            }

            fun main(): Int {
                countdown(3)
                return gcd(1071, 462)
            }
            """.trimIndent(),
        )
        val gcdFn = compiled.module.functions.single { it.kotlinName == "gcd" }
        val gcdCalls = gcdFn.blocks.flatMap { it.statements }.filterIsInstance<IrStmt.Call>()
        assertTrue(gcdCalls.isEmpty(), "tailrec gcd must lower to a loop with zero self-calls")

        val cdFn = compiled.module.functions.single { it.kotlinName == "countdown" }
        val cdCalls = cdFn.blocks.flatMap { it.statements }.filterIsInstance<IrStmt.Call>()
        assertTrue(cdCalls.isEmpty(), "Unit tailrec countdown must lower to a loop with zero self-calls")

        // Non-tail recursion on `tailrec` is rejected by frontend semantic analysis, and non-tailrec recursion fails closed with KOTL-IR-RECURSION!
        val badTailrecMod = ModuleUnit(
            moduleId = "app",
            sources = listOf(
                SourceUnit(
                    "BadTailrec.kt",
                    """
                    tailrec fun badFact(n: Int): Int = if (n <= 1) 1 else n * badFact(n - 1)
                    fun main(): Int = badFact(5)
                    """.trimIndent(),
                ),
            ),
        )
        assertFailsWith<Exception> {
            val badGraph = KotlFrontendV1.exportModuleGraph(listOf(badTailrecMod), checkEnv())
            KotlCompilerPipeline.compile(badGraph)
        }

        val badRecMod = ModuleUnit(
            moduleId = "app",
            sources = listOf(
                SourceUnit(
                    "BadRec.kt",
                    """
                    fun badRec(n: Int): Int = if (n <= 1) 1 else n * badRec(n - 1)
                    fun main(): Int = badRec(5)
                    """.trimIndent(),
                ),
            ),
        )
        val badRecGraph = KotlFrontendV1.exportModuleGraph(listOf(badRecMod), checkEnv())
        val err = assertFailsWith<IrLoweringException> {
            KotlCompilerPipeline.compile(badRecGraph)
        }
        assertTrue(err.errors.any { it.code == "KOTL-IR-RECURSION" }, "Expected KOTL-IR-RECURSION, got ${err.errors}")
    }

    @Test
    fun integerWhenLowersToIrTerminatorSwitchAndDeduplicatesKeys() {
        val compiled = compilePhase7(
            """
            fun classify(x: Int): Int = when (x) {
                1, 2 -> 10
                2 -> 999
                -5 -> 20
                else -> 30
            }

            fun main(): Int = classify(ticksMs())
            """.trimIndent(),
        )
        val fn = compiled.module.functions.single { it.kotlinName == "classify" }
        val switches = fn.blocks.map { it.terminator }.filterIsInstance<IrTerminator.Switch>()
        assertEquals(1, switches.size, "Integer when with >=2 distinct constant cases must emit IrTerminator.Switch")
        val keys = switches.single().cases.map { it.first }
        assertEquals(listOf(1L, 2L, -5L), keys, "Duplicate case key 2 must follow first-match-wins without duplicate C case")
    }

    @Test
    fun tier2ReadOnlyCapturedVarAvoidsMutCellPromotion() {
        val compiled = compilePhase7(
            """
            fun applyTwice(x: Int, f: (Int) -> Int): Int = f(f(x))

            fun readOnlyCapture(seed: Int): Int {
                var bias = seed + 3
                return applyTwice(10) { it + bias }
            }

            fun mutatedCapture(seed: Int): Int {
                var acc = seed
                val r = applyTwice(10) {
                    acc += 1
                    it + acc
                }
                return r + acc
            }

            fun main(): Int {
                val t = ticksMs()
                return readOnlyCapture(t) + mutatedCapture(t)
            }
            """.trimIndent(),
        )
        val roFn = compiled.module.functions.single { it.kotlinName == "readOnlyCapture" }
        val roAddrOf = roFn.blocks.flatMap { it.statements }
            .filterIsInstance<IrStmt.EvalTemp>()
            .map { it.expr }
            .filterIsInstance<IrExpr.AddrOfLocal>()
        assertTrue(roAddrOf.isEmpty(), "Read-only captured var must NOT be promoted to MutCell")

        val mutFn = compiled.module.functions.single { it.kotlinName == "mutatedCapture" }
        val mutAddrOf = mutFn.blocks.flatMap { it.statements }
            .filterIsInstance<IrStmt.EvalTemp>()
            .map { it.expr }
            .filterIsInstance<IrExpr.AddrOfLocal>()
        assertTrue(mutAddrOf.isNotEmpty(), "Mutated captured var must still use MutCell")
    }

    @Test
    fun irFingerprintIncludesCheckElimFlagsAndSwitchTerminator() {
        val sp = SourceSpan("Test.kt", 1, 1, 1, 10)
        fun moduleWith(boundsChecked: Boolean, skipZeroInit: Boolean, switchTerm: Boolean): IrModule {
            val arrT = IrType.IntArray(4)
            val term = if (switchTerm) {
                IrTerminator.Switch(IrAtom.ParamRef(0, "x", IrType.I32), listOf(1L to 1, 2L to 1), 1, sp)
            } else {
                IrTerminator.Goto(1, sp)
            }
            val fn = IrFunction(
                id = "app#main",
                kotlinName = "main",
                moduleId = "app",
                packageName = "",
                params = listOf(IrParam(0, "x", "x", IrType.I32, sp)),
                returnType = IrType.I32,
                locals = emptyList(),
                temps = listOf(IrTempDecl(0, arrT), IrTempDecl(1, IrType.I32)),
                arraySlots = listOf(IrArraySlot(0, 4, sp)),
                blocks = listOf(
                    IrBlock(
                        0,
                        "entry",
                        listOf(
                            IrStmt.AllocIntArray(0, 4, 0, sp, skipZeroInit = skipZeroInit),
                            IrStmt.ArraySet(IrAtom.TempRef(0, arrT), IrAtom.ConstI32(0), IrAtom.ConstI32(7), sp, boundsChecked = boundsChecked),
                        ),
                        term,
                    ),
                    IrBlock(
                        1,
                        "exit",
                        listOf(
                            IrStmt.EvalTemp(1, IrType.I32, IrExpr.ArrayGet(IrAtom.TempRef(0, arrT), IrAtom.ConstI32(0), sp, boundsChecked = boundsChecked), sp),
                        ),
                        IrTerminator.Return(IrAtom.TempRef(1, IrType.I32), sp),
                    ),
                ),
                isEntry = true,
                isSyntheticInitializer = false,
                span = sp,
            )
            return IrModule("app#main", listOf(fn), emptyList(), emptyList(), noFloat = true)
        }

        val base = StorageFingerprints.irFingerprintSha256(moduleWith(boundsChecked = true, skipZeroInit = false, switchTerm = false))
        val diffBounds = StorageFingerprints.irFingerprintSha256(moduleWith(boundsChecked = false, skipZeroInit = false, switchTerm = false))
        val diffZero = StorageFingerprints.irFingerprintSha256(moduleWith(boundsChecked = true, skipZeroInit = true, switchTerm = false))
        val diffSwitch = StorageFingerprints.irFingerprintSha256(moduleWith(boundsChecked = true, skipZeroInit = false, switchTerm = true))

        assertNotEquals(base, diffBounds)
        assertNotEquals(base, diffZero)
        assertNotEquals(base, diffSwitch)
    }

    @Test
    fun checkElimPreservesChecksAcrossMutableArrayReassignmentAndStaleConditionSnapshots() {
        // Regression tests for C6:
        // 1) Stale nullable check snapshot (`val ok = (x != null); x = replacement; if (ok) x!!`)
        // 2) Stale bounds check snapshot (`val ok = (i >= 0 && i < arr.size); i = mutated; if (ok) arr[i]`)
        // 3) Same-block mutated index after upper-bound snapshot
        val compiled = compilePhase7(
            """
            fun staleNullSnapshot(init: Int?, replacement: Int?): Int {
                var x: Int? = init
                val ok = (x != null)
                x = replacement
                return if (ok) x!! else 0
            }

            fun staleBoundsSnapshot(arr: IntArray, start: Int, mutated: Int): Int {
                var i = start
                val ok = (i >= 0 && i < arr.size)
                i = mutated
                return if (ok) arr[i] else -1
            }

            fun staleUpperBoundSameBlock(arr: IntArray, mutated: Int): Int {
                var i = 0
                val ok = (i < arr.size)
                i = mutated
                return if (ok && i >= 0) arr[i] else -1
            }

            fun main(): Int {
                val t = ticksMs()
                val buf = IntArray(4)
                buf[0] = 1
                val r1 = staleNullSnapshot(if (t >= 0) t else null, if (t > 100) null else 1)
                val r2 = staleBoundsSnapshot(buf, 0, if (t > 100) 999999 else 0)
                val r3 = staleUpperBoundSameBlock(buf, if (t > 100) 999999 else 0)
                return r1 + r2 + r3
            }
            """.trimIndent(),
        )

        val staleNullFn = compiled.module.functions.single { it.kotlinName == "staleNullSnapshot" }
        val staleUnwraps = staleNullFn.blocks.flatMap { it.statements }
            .filterIsInstance<IrStmt.EvalTemp>().map { it.expr }.filterIsInstance<IrExpr.UnwrapNullable>()
        assertTrue(staleUnwraps.isNotEmpty() && staleUnwraps.all { it.checked }, "Stale nullable snapshot must stay checked=true")

        val staleBoundsFn = compiled.module.functions.single { it.kotlinName == "staleBoundsSnapshot" }
        val staleBoundsGets = staleBoundsFn.blocks.flatMap { it.statements }
            .filterIsInstance<IrStmt.EvalTemp>().map { it.expr }.filterIsInstance<IrExpr.ArrayGet>()
        assertTrue(staleBoundsGets.isNotEmpty() && staleBoundsGets.all { it.boundsChecked }, "Stale bounds snapshot must stay boundsChecked=true")

        val staleSameBlkFn = compiled.module.functions.single { it.kotlinName == "staleUpperBoundSameBlock" }
        val staleSameBlkGets = staleSameBlkFn.blocks.flatMap { it.statements }
            .filterIsInstance<IrStmt.EvalTemp>().map { it.expr }.filterIsInstance<IrExpr.ArrayGet>()
        assertTrue(staleSameBlkGets.isNotEmpty() && staleSameBlkGets.all { it.boundsChecked }, "Same-block mutated index after upper-bound snapshot must stay boundsChecked=true")

        // 4) Direct-IR defense-in-depth C6: mutable IntArray local reassigned after `arr.size > 0`
        //    and inside a `while (i < arr.size)` loop MUST keep boundsChecked = true!
        val sp = SourceSpan("C6DirectIr.kt", 1, 1, 1, 10)
        val dynArrT = IrType.IntArray(null)
        val mutArrBranchFn = IrFunction(
            id = "app#mutArrBranch",
            kotlinName = "mutArrBranch",
            moduleId = "app",
            packageName = "",
            params = listOf(
                IrParam(0, "a", "a", dynArrT, sp),
                IrParam(1, "b", "b", dynArrT, sp),
                IrParam(2, "flag", "flag", IrType.BOOL, sp),
            ),
            returnType = IrType.I32,
            locals = listOf(IrLocal(0, "arr", "arr", dynArrT, isMutable = true, span = sp)),
            temps = listOf(
                IrTempDecl(0, IrType.I32),
                IrTempDecl(1, IrType.BOOL),
                IrTempDecl(2, IrType.I32),
            ),
            arraySlots = emptyList(),
            blocks = listOf(
                IrBlock(
                    id = 0,
                    label = "entry",
                    statements = listOf(
                        IrStmt.StoreLocal(0, IrAtom.ParamRef(0, "a", dynArrT), sp),
                        IrStmt.EvalTemp(0, IrType.I32, IrExpr.ArrayLen(IrAtom.LocalRef(0, "arr", dynArrT), sp), sp),
                        IrStmt.EvalTemp(1, IrType.BOOL, IrExpr.Binary(IrBinaryOp.GT, IrAtom.TempRef(0, IrType.I32), IrAtom.ConstI32(0), IrType.BOOL, sp), sp),
                    ),
                    terminator = IrTerminator.Branch(IrAtom.TempRef(1, IrType.BOOL), 1, 4, sp),
                ),
                IrBlock(
                    id = 1,
                    label = "in_bounds_outer",
                    statements = emptyList(),
                    terminator = IrTerminator.Branch(IrAtom.ParamRef(2, "flag", IrType.BOOL), 2, 3, sp),
                ),
                IrBlock(
                    id = 2,
                    label = "reassign",
                    statements = listOf(IrStmt.StoreLocal(0, IrAtom.ParamRef(1, "b", dynArrT), sp)),
                    terminator = IrTerminator.Goto(3, sp),
                ),
                IrBlock(
                    id = 3,
                    label = "read",
                    statements = listOf(
                        IrStmt.EvalTemp(2, IrType.I32, IrExpr.ArrayGet(IrAtom.LocalRef(0, "arr", dynArrT), IrAtom.ConstI32(0), sp, boundsChecked = true), sp),
                    ),
                    terminator = IrTerminator.Return(IrAtom.TempRef(2, IrType.I32), sp),
                ),
                IrBlock(
                    id = 4,
                    label = "fallback",
                    statements = emptyList(),
                    terminator = IrTerminator.Return(IrAtom.ConstI32(-1), sp),
                ),
            ),
            isEntry = true,
            span = sp,
        )
        val mutArrLoopFn = IrFunction(
            id = "app#mutArrLoop",
            kotlinName = "mutArrLoop",
            moduleId = "app",
            packageName = "",
            params = listOf(
                IrParam(0, "a", "a", dynArrT, sp),
                IrParam(1, "b", "b", dynArrT, sp),
                IrParam(2, "flag", "flag", IrType.BOOL, sp),
            ),
            returnType = IrType.I32,
            locals = listOf(
                IrLocal(0, "arr", "arr", dynArrT, isMutable = true, span = sp),
                IrLocal(1, "i", "i", IrType.I32, isMutable = true, span = sp),
                IrLocal(2, "sum", "sum", IrType.I32, isMutable = true, span = sp),
            ),
            temps = listOf(
                IrTempDecl(0, IrType.I32),
                IrTempDecl(1, IrType.BOOL),
                IrTempDecl(2, IrType.I32),
                IrTempDecl(3, IrType.I32),
                IrTempDecl(4, IrType.I32),
            ),
            arraySlots = emptyList(),
            blocks = listOf(
                IrBlock(
                    id = 0,
                    label = "entry",
                    statements = listOf(
                        IrStmt.StoreLocal(0, IrAtom.ParamRef(0, "a", dynArrT), sp),
                        IrStmt.StoreLocal(1, IrAtom.ConstI32(0), sp),
                        IrStmt.StoreLocal(2, IrAtom.ConstI32(0), sp),
                    ),
                    terminator = IrTerminator.Goto(1, sp),
                ),
                IrBlock(
                    id = 1,
                    label = "hdr",
                    statements = listOf(
                        IrStmt.EvalTemp(0, IrType.I32, IrExpr.ArrayLen(IrAtom.LocalRef(0, "arr", dynArrT), sp), sp),
                        IrStmt.EvalTemp(1, IrType.BOOL, IrExpr.Binary(IrBinaryOp.LT, IrAtom.LocalRef(1, "i", IrType.I32), IrAtom.TempRef(0, IrType.I32), IrType.BOOL, sp), sp),
                    ),
                    terminator = IrTerminator.Branch(IrAtom.TempRef(1, IrType.BOOL), 2, 5, sp),
                ),
                IrBlock(
                    id = 2,
                    label = "body_chk",
                    statements = emptyList(),
                    terminator = IrTerminator.Branch(IrAtom.ParamRef(2, "flag", IrType.BOOL), 3, 4, sp),
                ),
                IrBlock(
                    id = 3,
                    label = "body_reassign",
                    statements = listOf(IrStmt.StoreLocal(0, IrAtom.ParamRef(1, "b", dynArrT), sp)),
                    terminator = IrTerminator.Goto(4, sp),
                ),
                IrBlock(
                    id = 4,
                    label = "body_read",
                    statements = listOf(
                        IrStmt.EvalTemp(2, IrType.I32, IrExpr.ArrayGet(IrAtom.LocalRef(0, "arr", dynArrT), IrAtom.LocalRef(1, "i", IrType.I32), sp, boundsChecked = true), sp),
                        IrStmt.EvalTemp(3, IrType.I32, IrExpr.Binary(IrBinaryOp.ADD, IrAtom.LocalRef(2, "sum", IrType.I32), IrAtom.TempRef(2, IrType.I32), IrType.I32, sp), sp),
                        IrStmt.StoreLocal(2, IrAtom.TempRef(3, IrType.I32), sp),
                        IrStmt.EvalTemp(4, IrType.I32, IrExpr.Binary(IrBinaryOp.ADD, IrAtom.LocalRef(1, "i", IrType.I32), IrAtom.ConstI32(1), IrType.I32, sp), sp),
                        IrStmt.StoreLocal(1, IrAtom.TempRef(4, IrType.I32), sp),
                    ),
                    terminator = IrTerminator.Goto(1, sp),
                ),
                IrBlock(
                    id = 5,
                    label = "exit",
                    statements = emptyList(),
                    terminator = IrTerminator.Return(IrAtom.LocalRef(2, "sum", IrType.I32), sp),
                ),
            ),
            isEntry = false,
            span = sp,
        )
        val optC6 = IrOptimizer.optimize(
            IrModule("app#mutArrBranch", listOf(mutArrBranchFn, mutArrLoopFn), emptyList(), emptyList(), noFloat = true)
        )
        val optBranchGets = optC6.functions.single { it.kotlinName == "mutArrBranch" }
            .blocks.flatMap { it.statements }
            .filterIsInstance<IrStmt.EvalTemp>().map { it.expr }.filterIsInstance<IrExpr.ArrayGet>()
        assertTrue(optBranchGets.isNotEmpty() && optBranchGets.all { it.boundsChecked }, "Mutable array reassigned after size check must stay boundsChecked=true")

        val optLoopGets = optC6.functions.single { it.kotlinName == "mutArrLoop" }
            .blocks.flatMap { it.statements }
            .filterIsInstance<IrStmt.EvalTemp>().map { it.expr }.filterIsInstance<IrExpr.ArrayGet>()
        assertTrue(optLoopGets.isNotEmpty() && optLoopGets.all { it.boundsChecked }, "Mutable array reassigned inside loop must stay boundsChecked=true")
    }

    @Test
    fun canSkipZeroInitRejectsMutableArrayAliasOverwriteInInitLoop() {
        // Regression test for C7: overwriting a mutable local holding a fresh IntArray in the init loop
        // must NEVER set skipZeroInit = true.
        val sp = SourceSpan("C7DirectIr.kt", 1, 1, 1, 10)
        val dynArrT = IrType.IntArray(null)
        val fixedArrT = IrType.IntArray(8)
        val fn = IrFunction(
            id = "app#mutableArrOverwriteLoop",
            kotlinName = "mutableArrOverwriteLoop",
            moduleId = "app",
            packageName = "",
            params = listOf(IrParam(0, "other", "other", dynArrT, sp)),
            returnType = IrType.I32,
            locals = listOf(
                IrLocal(0, "a", "a", dynArrT, isMutable = true, span = sp),
                IrLocal(1, "i", "i", IrType.I32, isMutable = true, span = sp),
            ),
            temps = listOf(
                IrTempDecl(0, fixedArrT),
                IrTempDecl(1, IrType.BOOL),
                IrTempDecl(2, IrType.I32),
                IrTempDecl(3, IrType.I32),
            ),
            arraySlots = listOf(IrArraySlot(0, 8, sp)),
            blocks = listOf(
                IrBlock(
                    id = 0,
                    label = "alloc",
                    statements = listOf(
                        IrStmt.AllocIntArray(0, 8, 0, sp, skipZeroInit = false),
                        IrStmt.StoreLocal(0, IrAtom.TempRef(0, fixedArrT), sp),
                        IrStmt.StoreLocal(1, IrAtom.ConstI32(0), sp),
                    ),
                    terminator = IrTerminator.Goto(1, sp),
                ),
                IrBlock(
                    id = 1,
                    label = "hdr",
                    statements = listOf(
                        IrStmt.EvalTemp(1, IrType.BOOL, IrExpr.Binary(IrBinaryOp.LT, IrAtom.LocalRef(1, "i", IrType.I32), IrAtom.ConstI32(8), IrType.BOOL, sp), sp),
                    ),
                    terminator = IrTerminator.Branch(IrAtom.TempRef(1, IrType.BOOL), 2, 3, sp),
                ),
                IrBlock(
                    id = 2,
                    label = "body",
                    statements = listOf(
                        IrStmt.StoreLocal(0, IrAtom.ParamRef(0, "other", dynArrT), sp),
                        IrStmt.ArraySet(IrAtom.LocalRef(0, "a", dynArrT), IrAtom.LocalRef(1, "i", IrType.I32), IrAtom.LocalRef(1, "i", IrType.I32), sp),
                        IrStmt.EvalTemp(2, IrType.I32, IrExpr.Binary(IrBinaryOp.ADD, IrAtom.LocalRef(1, "i", IrType.I32), IrAtom.ConstI32(1), IrType.I32, sp), sp),
                        IrStmt.StoreLocal(1, IrAtom.TempRef(2, IrType.I32), sp),
                    ),
                    terminator = IrTerminator.Goto(1, sp),
                ),
                IrBlock(
                    id = 3,
                    label = "exit",
                    statements = listOf(
                        IrStmt.EvalTemp(3, IrType.I32, IrExpr.ArrayGet(IrAtom.TempRef(0, fixedArrT), IrAtom.ConstI32(0), sp), sp),
                    ),
                    terminator = IrTerminator.Return(IrAtom.TempRef(3, IrType.I32), sp),
                ),
            ),
            isEntry = true,
            span = sp,
        )
        val optMod = IrOptimizer.optimize(IrModule("app#mutableArrOverwriteLoop", listOf(fn), emptyList(), emptyList(), noFloat = true))
        val allocs = optMod.functions.single().blocks.flatMap { it.statements }.filterIsInstance<IrStmt.AllocIntArray>()
        assertEquals(1, allocs.size)
        assertFalse(allocs.single().skipZeroInit, "Mutable array local overwritten inside init loop must NOT set skipZeroInit=true")
    }

    @Test
    fun tailrecInsideReclaimEmitsExitReclaimScopeAcrossGotoChainBeforeBackEdge() {
        // Regression test for H3: tailrec self-call inside `reclaim { ... }` + `borrow(...) { ... }`
        // where `EndBorrow` / `ExitReclaimScope` sit on a downstream `Goto` merge block MUST emit ALL
        // collected scope exits in order before the back-edge `Goto(oldEntryId)`.
        val sp = SourceSpan("H3Tailrec.kt", 1, 1, 1, 10)
        val arrT = IrType.IntArray(4)
        val tailrecId = "app#sumCountdownInReclaim(Int,Int)"
        val rawTailrecFn = IrFunction(
            id = tailrecId,
            kotlinName = "sumCountdownInReclaim",
            moduleId = "app",
            packageName = "app",
            params = listOf(
                IrParam(0, "n", "n", IrType.I32, sp),
                IrParam(1, "acc", "acc", IrType.I32, sp),
            ),
            returnType = IrType.I32,
            locals = emptyList(),
            temps = listOf(
                IrTempDecl(0, arrT),
                IrTempDecl(1, IrType.BOOL),
                IrTempDecl(2, IrType.I32),
                IrTempDecl(3, IrType.I32),
                IrTempDecl(4, IrType.I32),
                IrTempDecl(5, IrType.I32),
                IrTempDecl(6, IrType.I32),
            ),
            arraySlots = listOf(IrArraySlot(0, 4, sp)),
            blocks = listOf(
                IrBlock(
                    id = 0,
                    label = "entry",
                    statements = listOf(
                        IrStmt.EnterReclaimScope(0, sp),
                        IrStmt.AllocIntArray(0, 4, 0, sp),
                        IrStmt.ArraySet(IrAtom.TempRef(0, arrT), IrAtom.ConstI32(0), IrAtom.ParamRef(0, "n", IrType.I32), sp),
                        IrStmt.BeginBorrow(0, IrAtom.TempRef(0, arrT), sp),
                        IrStmt.EvalTemp(1, IrType.BOOL, IrExpr.Binary(IrBinaryOp.LE, IrAtom.ParamRef(0, "n", IrType.I32), IrAtom.ConstI32(0), IrType.BOOL, sp), sp),
                    ),
                    terminator = IrTerminator.Branch(IrAtom.TempRef(1, IrType.BOOL), 1, 2, sp),
                ),
                IrBlock(
                    id = 1,
                    label = "base",
                    statements = listOf(
                        IrStmt.AssignTemp(6, IrType.I32, IrAtom.ParamRef(1, "acc", IrType.I32), sp),
                    ),
                    terminator = IrTerminator.Goto(3, sp),
                ),
                IrBlock(
                    id = 2,
                    label = "rec",
                    statements = listOf(
                        IrStmt.EvalTemp(2, IrType.I32, IrExpr.Binary(IrBinaryOp.SUB, IrAtom.ParamRef(0, "n", IrType.I32), IrAtom.ConstI32(1), IrType.I32, sp), sp),
                        IrStmt.EvalTemp(3, IrType.I32, IrExpr.ArrayGet(IrAtom.TempRef(0, arrT), IrAtom.ConstI32(0), sp), sp),
                        IrStmt.EvalTemp(4, IrType.I32, IrExpr.Binary(IrBinaryOp.ADD, IrAtom.ParamRef(1, "acc", IrType.I32), IrAtom.TempRef(3, IrType.I32), IrType.I32, sp), sp),
                        IrStmt.Call(tailrecId, listOf(IrAtom.TempRef(2, IrType.I32), IrAtom.TempRef(4, IrType.I32)), 5, IrType.I32, sp),
                        IrStmt.AssignTemp(6, IrType.I32, IrAtom.TempRef(5, IrType.I32), sp),
                    ),
                    terminator = IrTerminator.Goto(3, sp),
                ),
                IrBlock(
                    id = 3,
                    label = "merge",
                    statements = listOf(
                        IrStmt.EndBorrow(0, sp),
                        IrStmt.ExitReclaimScope(0, sp),
                    ),
                    terminator = IrTerminator.Return(IrAtom.TempRef(6, IrType.I32), sp),
                ),
            ),
            isEntry = false,
            span = sp,
        )

        val loweredFn = FrontendToIrLowerer.lowerTailrecFunction(rawTailrecFn)
        val calls = loweredFn.blocks.flatMap { it.statements }.filterIsInstance<IrStmt.Call>()
        assertTrue(calls.isEmpty(), "tailrec inside reclaim/borrow must lower to a loop with zero self-calls")

        val exitStmts = loweredFn.blocks.flatMap { it.statements }.filterIsInstance<IrStmt.ExitReclaimScope>()
        val endBorrowStmts = loweredFn.blocks.flatMap { it.statements }.filterIsInstance<IrStmt.EndBorrow>()
        assertEquals(2, exitStmts.size, "Expected ExitReclaimScope on both base-case return and tailrec back-edge, got ${exitStmts.size}")
        assertEquals(2, endBorrowStmts.size, "Expected EndBorrow on both base-case return and tailrec back-edge, got ${endBorrowStmts.size}")

        val recBlock = loweredFn.blocks.single { it.id == 2 }
        assertTrue(recBlock.terminator is IrTerminator.Goto && (recBlock.terminator as IrTerminator.Goto).targetBlockId == 0)
        assertTrue(recBlock.statements.takeLast(2)[0] is IrStmt.EndBorrow, "Expected EndBorrow before ExitReclaimScope on back-edge")
        assertTrue(recBlock.statements.takeLast(2)[1] is IrStmt.ExitReclaimScope, "Expected ExitReclaimScope immediately before back-edge Goto")

        val mainFn = IrFunction(
            id = "app#main()",
            kotlinName = "main",
            moduleId = "app",
            packageName = "app",
            params = emptyList(),
            returnType = IrType.I32,
            locals = emptyList(),
            temps = listOf(IrTempDecl(0, IrType.I32)),
            arraySlots = emptyList(),
            blocks = listOf(
                IrBlock(
                    id = 0,
                    label = "entry",
                    statements = listOf(
                        IrStmt.Call(tailrecId, listOf(IrAtom.ConstI32(5), IrAtom.ConstI32(0)), 0, IrType.I32, sp),
                    ),
                    terminator = IrTerminator.Return(IrAtom.TempRef(0, IrType.I32), sp),
                ),
            ),
            isEntry = true,
            span = sp,
        )
        val module = IrModule("app#main()", listOf(mainFn, loweredFn), emptyList(), emptyList(), noFloat = true)
        IrVerifier.verify(module)

        // Verify strict explicit-reclaim storage analysis & plan validation BOTH pass (no KOTL-XMM-102 or KOTL-XMM-204)!
        val strictBudgets = StorageBudgetConfig(
            memoryExplicitness = MemoryExplicitnessPolicy.of(requireExplicitReclaim = true),
        )
        val analysis = StorageAnalyzer.analyze(module, budgets = strictBudgets, contracts = StandardStorageContracts.ALL)
        assertTrue(analysis.passed, "Expected tailrec-in-reclaim to pass strict reclaim verification: ${analysis.diagnostics}")
        val plan = assertNotNull(analysis.plan)
        val validated = StoragePlanValidator.validate(module, plan, budgets = strictBudgets, contracts = StandardStorageContracts.ALL)
        assertTrue(validated.passed, "Expected StoragePlanValidator to pass tailrec-in-reclaim: ${validated.diagnostics}")
    }
}
