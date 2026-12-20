package com.sunnychung.lib.multiplatform.kotlite.compiler.embedded

import com.sunnychung.lib.multiplatform.kotlite.compiler.KotlCompilerPipeline
import com.sunnychung.lib.multiplatform.kotlite.compiler.LoweringConfig
import com.sunnychung.lib.multiplatform.kotlite.compiler.LoweringProfile
import com.sunnychung.lib.multiplatform.kotlite.compiler.SequenceLoweringMode
import com.sunnychung.lib.multiplatform.kotlite.compiler.StandardBoardIntrinsics
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StandardStorageContracts
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StoragePlanValidator
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class Phase7IdiomaticDifferentialTest {

    private val toolchains: DiscoveredToolchains by lazy { ToolchainDiscovery.discover() }

    private fun runDiffAndVerifyStorage(
        code: String,
        unitName: String,
        inputs: BoardInputScript = BoardInputScript(),
        sequenceLoweringMode: SequenceLoweringMode = SequenceLoweringMode.FUSED,
    ): DifferentialResult {
        val mod = ModuleUnit(moduleId = "app", sources = listOf(SourceUnit("Main.kt", code)))
        val checkEnv = DifferentialTester.createCheckEnvironment(StandardBoardIntrinsics.ALL)
        val graph = KotlFrontendV1.exportModuleGraph(listOf(mod), checkEnv)
        val compiled = KotlCompilerPipeline.compile(
            graph = graph,
            config = LoweringConfig(
                allowFloatingPoint = false,
                intrinsics = StandardBoardIntrinsics.ALL,
                entryFunctionName = "main",
                pruneUnreachableBeforeLowering = true,
                profile = LoweringProfile.PHASE7_IDIOMATIC,
                sequenceLoweringMode = sequenceLoweringMode,
            ),
        )
        val storage = StorageAnalyzer.analyze(
            module = compiled.module,
            contracts = StandardStorageContracts.ALL,
        )
        assertTrue(storage.passed, "StorageAnalyzer failed:\n${storage.diagnostics.joinToString("\n") { it.format() }}")
        val plan = assertNotNull(storage.plan)
        val validated = StoragePlanValidator.validate(
            module = compiled.module,
            plan = plan,
            contracts = StandardStorageContracts.ALL,
        )
        assertTrue(validated.passed, "StoragePlanValidator failed:\n${validated.diagnostics.joinToString("\n") { it.format() }}")

        val diff = DifferentialTester.runAndVerify(
            modules = listOf(mod),
            inputs = inputs,
            intrinsics = StandardBoardIntrinsics.ALL,
            toolchains = toolchains,
            unitName = unitName,
            sequenceLoweringMode = sequenceLoweringMode,
        )
        assertTrue(toolchains.hasDesktopGcc && toolchains.hasDesktopUbsan, "GCC and Clang UBSan must be available")
        assertNotNull(diff.gccRun)
        assertNotNull(diff.ubsanRun)
        assertFalse("malloc" in diff.emittedUnit.cSource, "Emitted C must not reference malloc")
        assertFalse("snprintf" in diff.emittedUnit.cSource, "Emitted C must not reference snprintf")
        assertFalse("printf" in diff.emittedUnit.cSource, "Emitted C must not reference printf")
        return diff
    }

    @Test
    fun directExtensionFunctionsMatchInterpreterGccAndUbsan() {
        val diff = runDiffAndVerifyStorage(
            code = """
            fun Int.clamp(lo: Int, hi: Int): Int =
                if (this < lo) lo else if (this > hi) hi else this

            fun IntArray.sumPositive(): Int {
                var s = 0
                for (i in 0 until this.size) {
                    if (this[i] > 0) s += this[i]
                }
                return s
            }

            fun main(): Int {
                val a = IntArray(5)
                a[0] = (-10).clamp(-4, 10)
                a[1] = 100.clamp(0, 25)
                a[2] = 7.clamp(0, 25)
                a[3] = (-1).clamp(0, 25)
                a[4] = 8
                return a.sumPositive() + a[0]
            }
            """.trimIndent(),
            unitName = "p7_ext",
        )
        assertEquals(ExecutionOutcome.Returned(36, emptyList()), diff.interpreterOutcome)
    }

    @Test
    fun classesStructsOperatorsAndMutableReferenceAliasingMatchInterpreterGccAndUbsan() {
        val diff = runDiffAndVerifyStorage(
            code = """
            data class Vec2(val x: Int, val y: Int) {
                operator fun plus(other: Vec2): Vec2 = Vec2(x + other.x, y + other.y)
                operator fun minus(other: Vec2): Vec2 = Vec2(x - other.x, y - other.y)
                operator fun times(scale: Int): Vec2 = Vec2(x * scale, y * scale)
                operator fun unaryMinus(): Vec2 = Vec2(-x, -y)
                operator fun compareTo(other: Vec2): Int = (x + y) - (other.x + other.y)
            }

            class Counter(var count: Int) {
                fun bump(d: Int) { count = count + d }
                operator fun get(offset: Int): Int = count + offset
                operator fun set(offset: Int, v: Int) { count = v - offset }
            }

            fun main(): Int {
                val v1 = Vec2(2, 3) * 4 + Vec2(1, -1) - (-Vec2(1, 1))
                val cmp = if (v1 > Vec2(5, 5)) 1 else 0
                val a = Counter(10)
                val b = a // mutable reference alias!
                a.count = 3
                val seenThroughB = b.count // MUST be 3!
                b.bump(7)
                a[2] = 25 // sets count = 23
                val viaGet = b[5] // 28
                return v1.x * 1000 + v1.y * 100 + cmp * 10 + seenThroughB + viaGet
            }
            """.trimIndent(),
            unitName = "p7_classes",
        )
        // v1 = (8,12) + (1,-1) - (-1,-1) = (10, 12); cmp = 1; seenThroughB = 3; viaGet = 28 -> 10000 + 1200 + 10 + 3 + 28 = 11241
        assertEquals(ExecutionOutcome.Returned(11241, emptyList()), diff.interpreterOutcome)
    }

    @Test
    fun nullableScalarAndStructPreserveMinValueShortCircuitElvisAndSafeCallAndTrapBangBang() {
        val diff = runDiffAndVerifyStorage(
            code = """
            data class Sample(val v: Int)

            fun mk(kind: Int): Int? = when (kind) {
                0 -> -2147483647 - 1
                1 -> 0
                else -> null
            }

            fun fallback(tag: Int): Int {
                traceEvent(tag, 99)
                return tag * 10
            }

            fun mkBool(kind: Int): Boolean? = when (kind) {
                0 -> false
                1 -> true
                else -> null
            }

            fun main(): Int {
                val minOpt: Int? = mk(0)
                val zeroOpt: Int? = mk(1)
                val nullOpt: Int? = mk(2)
                val fBool: Boolean? = mkBool(0)

                // Short-circuit Elvis: fallback(1) and fallback(2) MUST NOT execute!
                val a = minOpt ?: fallback(1)
                val b = zeroOpt ?: fallback(2)
                val c = nullOpt ?: fallback(3) // MUST execute fallback(3) -> 30

                // Safe-call short-circuit:
                val sNull: Sample? = null
                val sLive: Sample? = Sample(7)
                val sc1 = sNull?.v ?: fallback(4) // executes fallback(4) -> 40
                val sc2 = sLive?.v ?: fallback(5) // does NOT execute fallback(5) -> 7

                // Smart cast + preserve false & Int.MIN_VALUE
                val minOk = if (minOpt != null && minOpt == (-2147483647 - 1)) 1 else 0
                val boolOk = if (fBool != null && !fBool) 1 else 0
                val bang = zeroOpt!!
                return minOk * 1000 + boolOk * 100 + c + sc1 + sc2 + b + bang + (if (a == (-2147483647 - 1)) 1 else 0)
            }
            """.trimIndent(),
            unitName = "p7_nullable_ok",
        )
        assertEquals(
            ExecutionOutcome.Returned(
                1178,
                listOf(BoardEvent.Trace(3, 99), BoardEvent.Trace(4, 99)),
            ),
            diff.interpreterOutcome,
        )

        // !! on null traps FaultCategory.NULL_POINTER identically in interpreter, GCC, and Clang UBSan!
        val trapDiff = runDiffAndVerifyStorage(
            code = """
            fun getNull(): Int? = null
            fun main(): Int {
                traceEvent(1, 1)
                val x = getNull()
                return x!!
            }
            """.trimIndent(),
            unitName = "p7_nullable_npe",
        )
        val faulted = trapDiff.interpreterOutcome as ExecutionOutcome.Faulted
        assertEquals(FaultCategory.NULL_POINTER, faulted.category)
        assertEquals(listOf(BoardEvent.Trace(1, 1)), faulted.events)
    }

    @Test
    fun monomorphizedGenericsAndCallerSlotReturnsMatchInterpreterGccAndUbsan() {
        val diff = runDiffAndVerifyStorage(
            code = """
            class Accum(var total: Int)

            fun <T> pick(cond: Boolean, a: T, b: T): T = if (cond) a else b
            fun <T> applyTwice(x: T, f: (T) -> T): T = f(f(x))

            fun makeSeqArray(base: Int): IntArray {
                val arr = IntArray(4)
                for (i in 0 until arr.size) arr[i] = base + i * 2
                return arr
            }

            fun makeAccum(init: Int): Accum = Accum(init)

            fun main(): Int {
                var sum = 0
                for (round in 0 until 3) {
                    val buf = makeSeqArray(round * 10)
                    val acc = makeAccum(buf[0] + buf[3])
                    val chosen = pick(round % 2 == 0, acc.total, buf[1])
                    val bumped = applyTwice(chosen) { it + 3 }
                    val flag = pick(round > 0, true, false)
                    sum += if (flag) bumped else chosen
                }
                return sum
            }
            """.trimIndent(),
            unitName = "p7_gen_cslot",
        )
        // round 0: buf=[0,2,4,6], acc=6, chosen=6, flag=false -> 6
        // round 1: buf=[10,12,14,16], acc=26, chosen=12, bumped=18, flag=true -> 18
        // round 2: buf=[20,22,24,26], acc=46, chosen=46, bumped=52, flag=true -> 52
        // total = 6 + 18 + 52 = 76
        assertEquals(ExecutionOutcome.Returned(76, emptyList()), diff.interpreterOutcome)
    }

    @Test
    fun threeTierClosuresIncludingTwoLambdasSharingMutableLocalCellMatchInterpreterGccAndUbsan() {
        val diff = runDiffAndVerifyStorage(
            code = """
            var cbState = 0

            fun applyInt(x: Int, f: (Int) -> Int): Int = f(x)

            fun invokeBoth(a: () -> Unit, b: () -> Unit) {
                a()
                b()
                a()
            }

            fun main(): Int {
                // Tier 1: non-capturing lambda
                val t1 = applyInt(7) { it * 3 }

                // Tier 2: TWO lambdas sharing the SAME mutable local `var acc`!
                var acc = 2
                invokeBoth(
                    { acc = acc + 5; traceEvent(1, acc) },
                    { acc = acc * 2; traceEvent(2, acc) }
                )
                // Sequence: acc=2 -> a(): 7 -> b(): 14 -> a(): 19

                // Tier 3: bounded registered callback with immutable value capture & clearHandler
                val delta = 11
                registerHandler { cbState = cbState + delta; traceEvent(3, cbState) }
                dispatchHandler()
                dispatchHandler()
                clearHandler()
                dispatchHandler() // cleared -> no-op!
                registerHandler { cbState = cbState + 100; traceEvent(4, cbState) }
                dispatchHandler()
                clearHandler()

                return t1 + acc + cbState
            }
            """.trimIndent(),
            unitName = "p7_closures",
        )
        // t1=21, acc=19, cbState=11+11+100=122 => 162
        assertEquals(
            ExecutionOutcome.Returned(
                162,
                listOf(
                    BoardEvent.Trace(1, 7),
                    BoardEvent.Trace(2, 14),
                    BoardEvent.Trace(1, 19),
                    BoardEvent.Trace(3, 11),
                    BoardEvent.Trace(3, 22),
                    BoardEvent.Trace(4, 122),
                ),
            ),
            diff.interpreterOutcome,
        )
    }

    @Test
    fun sequencesMatchAcrossInterpreterFusedAndReferenceUnfusedIncludingFaultsAndEagerOrder() {
        val pipelineCode = """
            fun runPipelines(): Int {
                val samples = IntArray(10)
                for (i in 0 until samples.size) samples[i] = i - 2 // -2,-1,0,1,2,3,4,5,6,7

                // Reusable local Sequence val traversed twice!
                val positives = samples.asSequence().filter { it > 0 }
                val cAll = positives.count() // 7
                val s3 = positives.map { it * 10 }.take(3).sum() // 10+20+30 = 60
                val cPred = samples.asSequence().drop(2).count { it % 2 == 0 } // 0,2,4,6 -> 4
                val f1 = samples.asSequence().filter { it > 4 }.first() // 5
                val fNull = samples.asSequence().filter { it > 100 }.firstOrNull() ?: -7 // -7
                val hasSix = if (samples.asSequence().any { it == 6 }) 1 else 0 // 1
                val allPos = if (positives.all { it > 0 }) 1 else 0 // 1

                var forEachAcc = 0
                samples.asSequence().filter { it > 3 }.take(2).forEach { forEachAcc += it } // 4+5 = 9

                val arrOut = samples.asSequence().filter { it > 0 }.map { it * 2 }.take(3).toIntArray() // [2,4,6]
                val arrSum = arrOut[0] + arrOut[1] + arrOut[2] + arrOut.size // 2+4+6+3 = 15

                // Lazy short-circuit trace: stops immediately on 2nd match!
                val lazyCount = samples.asSequence()
                    .filter {
                        traceEvent(10, it)
                        it > 0
                    }
                    .take(2)
                    .count()

                // Eager IntArray ops: MUST evaluate ALL filter steps before ANY map step!
                val small = IntArray(3)
                small[0] = -1; small[1] = 2; small[2] = 5
                val eagerSum = small
                    .filter { traceEvent(20, it); it > 0 }
                    .map { traceEvent(21, it); it * 10 }
                    .sum() // 20 + 50 = 70

                return cAll + s3 + cPred + f1 + fNull + hasSix + allPos + forEachAcc + arrSum + lazyCount + eagerSum
            }
            fun main(): Int = runPipelines()
        """.trimIndent()

        val fused = runDiffAndVerifyStorage(pipelineCode, "p7_seq_fused", sequenceLoweringMode = SequenceLoweringMode.FUSED)
        val unfused = runDiffAndVerifyStorage(pipelineCode, "p7_seq_unfused", sequenceLoweringMode = SequenceLoweringMode.REFERENCE_UNFUSED)
        assertEquals(fused.interpreterOutcome, unfused.interpreterOutcome)
        assertEquals(fused.gccRun!!.outcome, unfused.gccRun!!.outcome)
        assertEquals(fused.ubsanRun!!.outcome, unfused.ubsanRun!!.outcome)

        val ret = fused.interpreterOutcome as ExecutionOutcome.Returned
        // 7 + 60 + 4 + 5 - 7 + 1 + 1 + 9 + 15 + 2 + 70 = 167
        assertEquals(167, ret.value)
        // Verify lazy stopped right after element 2 (-2,-1,0,1,2 -> 5 events) AND eager ran all three tag-20 BEFORE both tag-21!
        assertEquals(
            listOf(
                BoardEvent.Trace(10, -2),
                BoardEvent.Trace(10, -1),
                BoardEvent.Trace(10, 0),
                BoardEvent.Trace(10, 1),
                BoardEvent.Trace(10, 2),
                BoardEvent.Trace(20, -1),
                BoardEvent.Trace(20, 2),
                BoardEvent.Trace(20, 5),
                BoardEvent.Trace(21, 2),
                BoardEvent.Trace(21, 5),
            ),
            ret.events,
        )

        // Negative take(-1) traps ILLEGAL_ARGUMENT identically in interpreter, FUSED, and REFERENCE_UNFUSED!
        val negTakeCode = """
            fun main(): Int {
                val a = IntArray(4)
                return a.asSequence().take(-1).count()
            }
        """.trimIndent()
        val fNeg = runDiffAndVerifyStorage(negTakeCode, "p7_take_neg_f", sequenceLoweringMode = SequenceLoweringMode.FUSED)
        val uNeg = runDiffAndVerifyStorage(negTakeCode, "p7_take_neg_u", sequenceLoweringMode = SequenceLoweringMode.REFERENCE_UNFUSED)
        assertEquals(FaultCategory.ILLEGAL_ARGUMENT, (fNeg.interpreterOutcome as ExecutionOutcome.Faulted).category)
        assertEquals(fNeg.gccRun!!.outcome, uNeg.gccRun!!.outcome)

        // Empty first() traps NO_SUCH_ELEMENT identically in interpreter, FUSED, and REFERENCE_UNFUSED!
        val emptyFirstCode = """
            fun main(): Int {
                val a = IntArray(4)
                return a.asSequence().filter { it > 99 }.first()
            }
        """.trimIndent()
        val fEmpty = runDiffAndVerifyStorage(emptyFirstCode, "p7_first_empty_f", sequenceLoweringMode = SequenceLoweringMode.FUSED)
        val uEmpty = runDiffAndVerifyStorage(emptyFirstCode, "p7_first_empty_u", sequenceLoweringMode = SequenceLoweringMode.REFERENCE_UNFUSED)
        assertEquals(FaultCategory.NO_SUCH_ELEMENT, (fEmpty.interpreterOutcome as ExecutionOutcome.Faulted).category)
        assertEquals(fEmpty.gccRun!!.outcome, uEmpty.gccRun!!.outcome)
    }

    @Test
    fun boundedStringsUnicodeTemplatesAndDirectWriteLogMatchInterpreterGccAndUbsan() {
        val diff = runDiffAndVerifyStorage(
            code = """
            fun main(): Int {
                val lit = "hello"
                val eq1 = if (lit == "hello") 1 else 0
                val ne1 = if (lit != "world") 1 else 0
                val asciiLen = lit.length // 5

                // Multi-byte UTF-8 Unicode: µ (2B, 1 UTF-16), Ω (2B, 1 UTF-16), € (3B, 1 UTF-16), 😀 (4B, 2 UTF-16)
                val sym = "µΩ€😀"
                val uniLen = sym.length // 5 UTF-16 code units!

                // Mutable input formatted into stack template buffer + writeLog
                var v = 42
                val m1 = "µV=${'$'}v"
                writeLog(m1)
                v = -2147483647 - 1
                val m2 = "min=${'$'}v"
                writeLog(m2)
                val opt: Int? = null
                val m3 = "opt=${'$'}opt:${'$'}{v < 0}"
                writeLog(m3)

                val tplEq = if (m1 == "µV=42") 1 else 0
                return eq1 * 1000 + ne1 * 100 + tplEq * 10 + asciiLen + uniLen
            }
            """.trimIndent(),
            unitName = "p7_strings",
        )
        assertEquals(
            ExecutionOutcome.Returned(
                1120,
                listOf(
                    BoardEvent.LogOutput("µV=42"),
                    BoardEvent.LogOutput("min=-2147483648"),
                    BoardEvent.LogOutput("opt=null:true"),
                ),
            ),
            diff.interpreterOutcome,
        )
    }
}
