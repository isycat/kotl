package com.sunnychung.lib.multiplatform.kotlite.compiler

import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StandardStorageContracts
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageFingerprints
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
}
