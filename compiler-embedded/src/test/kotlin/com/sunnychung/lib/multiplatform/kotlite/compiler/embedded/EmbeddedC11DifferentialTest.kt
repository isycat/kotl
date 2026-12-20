package com.sunnychung.lib.multiplatform.kotlite.compiler.embedded

import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import java.nio.charset.StandardCharsets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class EmbeddedC11DifferentialTest {

    private fun singleModule(code: String, path: String = "Main.kt"): List<ModuleUnit> =
        listOf(ModuleUnit("app", listOf(SourceUnit(path, code))))

    private fun assertValidYamlFraming(yaml: String, label: String) {
        val bytes = yaml.toByteArray(StandardCharsets.UTF_8)
        assertTrue(yaml.startsWith("---\n"), "$label must start with '---\\n'")
        assertFalse(bytes.any { it == '\r'.code.toByte() }, "$label must be LF-only (no CR)")
        assertTrue(bytes.size >= 4, "$label too short")
        val tail = bytes.takeLast(4).map { it.toInt() and 0xFF }
        assertEquals(listOf(0x2e, 0x2e, 0x2e, 0x0a), tail, "$label must end with exact bytes 2e 2e 2e 0a")
    }

    @Test
    fun fixedWidthArithmeticEdgeCasesMatchAcrossInterpreterGccAndClangUbsan() {
        val toolchains = ToolchainDiscovery.discover()
        assertTrue(toolchains.hasDesktopGcc, "Expected GCC to be available on this host")
        assertTrue(toolchains.hasDesktopUbsan, "Expected Clang UBSan to be available on this host")

        val result = DifferentialTester.runAndVerify(
            modules = singleModule(
                """
                package app

                fun main(): Int {
                    val imin = Int.MIN_VALUE
                    val imax = Int.MAX_VALUE

                    // Signed wrapping addition, subtraction, multiplication, negation (zero C UB!)
                    val wrapAdd = imax + 1
                    val wrapSub = imin - 1
                    val wrapNeg = -imin
                    val wrapMul = imax * 3

                    // Division & remainder at INT32_MIN / -1 (zero SIGFPE / UB!)
                    val divMin = imin / -1
                    val remMin = imin % -1
                    val negDiv = -17 / 5
                    val negRem = -17 % 5

                    // Oversized, negative, arithmetic & logical shifts
                    val shlBig = -1 shl 33
                    val shlNeg = 1 shl -1
                    val shrNeg = -8 shr 1
                    val shrMin = imin shr 31
                    val ushrNeg = -1 ushr 1
                    val ushrBig = -1 ushr 33
                    val invVal = 0.inv()

                    traceEvent(1, wrapAdd)
                    traceEvent(2, wrapSub)
                    traceEvent(3, wrapNeg)
                    traceEvent(4, wrapMul)
                    traceEvent(5, divMin)
                    traceEvent(6, remMin)
                    traceEvent(7, negDiv)
                    traceEvent(8, negRem)
                    traceEvent(9, shlBig)
                    traceEvent(10, shlNeg)
                    traceEvent(11, shrNeg)
                    traceEvent(12, shrMin)
                    traceEvent(13, ushrNeg)
                    traceEvent(14, ushrBig)
                    traceEvent(15, invVal)

                    return (wrapAdd xor wrapSub) + (divMin xor remMin) + (shrNeg + ushrNeg + shlBig)
                }
                """.trimIndent(),
            ),
            toolchains = toolchains,
        )

        val gccRun = assertNotNull(result.gccRun)
        val ubsanRun = assertNotNull(result.ubsanRun)
        assertEquals(0, gccRun.exitCode)
        assertEquals(0, ubsanRun.exitCode)
        val returned = result.interpreterOutcome as ExecutionOutcome.Returned
        assertEquals(15, returned.events.size)
        assertEquals(BoardEvent.Trace(1, Int.MIN_VALUE), returned.events[0])
        assertEquals(BoardEvent.Trace(2, Int.MAX_VALUE), returned.events[1])
        assertEquals(BoardEvent.Trace(3, Int.MIN_VALUE), returned.events[2])
        assertEquals(BoardEvent.Trace(5, Int.MIN_VALUE), returned.events[4])
        assertEquals(BoardEvent.Trace(6, 0), returned.events[5])
        assertEquals(BoardEvent.Trace(11, -4), returned.events[10])
        assertEquals(BoardEvent.Trace(12, -1), returned.events[11])
        assertEquals(BoardEvent.Trace(13, Int.MAX_VALUE), returned.events[12])
        assertValidYamlFraming(result.emittedUnit.sourceMapYaml, "sourceMapYaml")
        assertValidYamlFraming(result.emittedUnit.symbolManifestYaml, "symbolManifestYaml")
        assertFalse(result.emittedUnit.cSource.contains("<stdlib.h>"))
        assertFalse(result.emittedUnit.cSource.contains("<stdio.h>"))
        assertFalse(result.emittedUnit.cSource.contains("malloc"))
    }

    @Test
    fun longAndUnsigned64BitOperationsAndConversionsMatchInterpreterGccAndUbsan() {
        val result = DifferentialTester.runAndVerify(
            modules = singleModule(
                """
                package app

                fun main(): Int {
                    val lmin: Long = Long.MIN_VALUE
                    val lmax: Long = Long.MAX_VALUE
                    val lWrap = lmax + 1L
                    val lDiv = lmin / -1L
                    val lRem = lmin % -1L
                    val lShr = (-16L shr 2)
                    val lUshr = (-1L ushr 63)

                    val u1: UInt = 0xFFFF_FFFFu
                    val u2: UInt = u1 + 1u
                    val uDiv: UInt = u1 / 2u
                    val uShr: UInt = u1 shr 1

                    val ul1: ULong = 0xFFFF_FFFF_FFFF_FFFFuL
                    val ul2: ULong = ul1 / 3uL
                    val signExt: ULong = (-1).toULong()
                    val zeroExt: Long = u1.toLong()

                    val ok = (lWrap == lmin) &&
                        (lDiv == lmin) &&
                        (lRem == 0L) &&
                        (lShr == -4L) &&
                        (lUshr == 1L) &&
                        (u2 == 0u) &&
                        (uDiv == 0x7FFF_FFFFu) &&
                        (uShr == 0x7FFF_FFFFu) &&
                        (ul2 == 0x5555_5555_5555_5555uL) &&
                        (signExt == ul1) &&
                        (zeroExt == 4294967295L)

                    traceEvent(1, lDiv.toInt())
                    traceEvent(2, uDiv.toInt())
                    traceEvent(3, (ul2 and 0xFFFFuL).toInt())
                    return if (ok) 1 else 0
                }
                """.trimIndent(),
            ),
        )
        val ret = result.interpreterOutcome as ExecutionOutcome.Returned
        assertEquals(1, ret.value)
        assertNotNull(result.gccRun)
        assertNotNull(result.ubsanRun)
    }

    @Test
    fun strictLeftToRightSideEffectEvaluationOrderAndShortCircuiting() {
        val result = DifferentialTester.runAndVerify(
            modules = singleModule(
                """
                package app

                var seq: Int = 0

                fun bump(tag: Int): Int {
                    seq = seq * 10 + tag
                    traceEvent(100, tag)
                    return tag
                }

                fun check(tag: Int, res: Boolean): Boolean {
                    traceEvent(200, tag)
                    return res
                }

                fun combine(a: Int, b: Int, c: Int): Int = a * 100 + b * 10 + c

                fun main(): Int {
                    val v1 = combine(bump(1), bump(2) + bump(3), bump(4))
                    // Short-circuit &&: check(2, true) MUST NOT run
                    val scAnd = check(1, false) && check(2, true)
                    // Short-circuit ||: check(4, false) MUST NOT run
                    val scOr = check(3, true) || check(4, false)
                    // Non-short-circuiting Boolean `and` / `or` MUST evaluate both sides left-to-right!
                    val eagerAnd = check(5, false) and check(6, true)
                    val eagerOr = check(7, true) or check(8, false)
                    var mut = 10
                    val orderCheck = mut + (mut++) + (++mut)
                    traceEvent(300, orderCheck)
                    val bits = (if (scAnd) 1 else 0) + (if (scOr) 2 else 0) + (if (eagerAnd) 4 else 0) + (if (eagerOr) 8 else 0)
                    return v1 + seq + orderCheck + bits
                }
                """.trimIndent(),
            ),
        )

        val ret = result.interpreterOutcome as ExecutionOutcome.Returned
        val traceTags = ret.events.filterIsInstance<BoardEvent.Trace>()
        // Verify exact event ordering: bump 1,2,3,4, then check 1 (skip 2), check 3 (skip 4), check 5,6,7,8!
        assertEquals(
            listOf(
                BoardEvent.Trace(100, 1),
                BoardEvent.Trace(100, 2),
                BoardEvent.Trace(100, 3),
                BoardEvent.Trace(100, 4),
                BoardEvent.Trace(200, 1),
                BoardEvent.Trace(200, 3),
                BoardEvent.Trace(200, 5),
                BoardEvent.Trace(200, 6),
                BoardEvent.Trace(200, 7),
                BoardEvent.Trace(200, 8),
                BoardEvent.Trace(300, 32),
            ),
            traceTags,
        )
        assertNotNull(result.gccRun)
        assertNotNull(result.ubsanRun)
    }

    @Test
    fun intArrayZeroReinitializationInLoopsAliasingAndCalleeMutation() {
        val result = DifferentialTester.runAndVerify(
            modules = singleModule(
                """
                package app

                fun mutateSlice(xs: IntArray, idx: Int, delta: Int) {
                    xs[idx] += delta
                }

                fun sumSlice(xs: IntArray): Int {
                    var total = 0
                    for (i in 0 until xs.size) {
                        total += xs[i]
                    }
                    return total
                }

                fun main(): Int {
                    var grand = 0
                    for (round in 0 until 4) {
                        // Must be freshly zero-initialized on EVERY loop iteration!
                        val buf = IntArray(4)
                        val alias = buf
                        // Verify slot started at 0 before mutating
                        traceEvent(round, buf[0] + buf[3])
                        alias[0] = round + 1
                        mutateSlice(buf, 0, 10)
                        mutateSlice(alias, 3, round * 2)
                        grand += sumSlice(buf) + buf[0]
                    }
                    // Also test zero-length IntArray(0)
                    val empty = IntArray(0)
                    return grand + empty.size
                }
                """.trimIndent(),
            ),
        )

        val ret = result.interpreterOutcome as ExecutionOutcome.Returned
        // Every iteration MUST observe buf[0] + buf[3] == 0 right after IntArray(4)!
        assertEquals(
            listOf(
                BoardEvent.Trace(0, 0),
                BoardEvent.Trace(1, 0),
                BoardEvent.Trace(2, 0),
                BoardEvent.Trace(3, 0),
            ),
            ret.events,
        )
        assertNotNull(result.gccRun)
        assertNotNull(result.ubsanRun)
    }

    @Test
    fun nonConstantGpioBlinkPollingLoopMatchesInterpreterTraceEventForEvent() {
        val inputs = BoardInputScript(
            adcSamplesByChannel = mapOf(0 to listOf(100, 3000, 200, 3500, 4000, 50)),
            maxSleeps = 6,
        )
        val result = DifferentialTester.runAndVerify(
            modules = singleModule(
                """
                package app

                val LED_PIN: Int = 25

                fun computeDelayMs(sample: Int, toggleCount: Int): Int {
                    val base = if (sample >= 2048) 120 else 250
                    return base + ((toggleCount and 3) * 15)
                }

                fun main() {
                    gpioInit(LED_PIN, true)
                    var ledOn = false
                    var count = 0
                    while (true) {
                        val sample = adcRead(0)
                        ledOn = !ledOn
                        gpioSet(LED_PIN, ledOn)
                        val delay = computeDelayMs(sample, count)
                        count++
                        sleepMs(delay)
                    }
                }
                """.trimIndent(),
            ),
            inputs = inputs,
        )

        val stopped = result.interpreterOutcome as ExecutionOutcome.StoppedByLimit
        assertEquals(1 + 6 * 3, stopped.events.size) // 1 gpioInit + 6 * (adcRead + gpioSet + sleepMs)
        assertEquals(BoardEvent.GpioInit(25, true), stopped.events[0])
        assertEquals(BoardEvent.AdcRead(0, 100), stopped.events[1])
        assertEquals(BoardEvent.GpioWrite(25, true), stopped.events[2])
        assertEquals(BoardEvent.SleepMs(250, 250), stopped.events[3])
        assertNotNull(result.gccRun)
        assertNotNull(result.ubsanRun)
    }

    @Test
    fun divisionByZeroAndOutOfBoundsProduceSourceMappedTerminalFaults() {
        val divRes = DifferentialTester.runAndVerify(
            modules = singleModule(
                """
                package app

                fun safeDivide(a: Int, b: Int): Int {
                    traceEvent(1, a)
                    return a / b
                }

                fun main(): Int = safeDivide(42, 0)
                """.trimIndent(),
                path = "DivFault.kt",
            ),
        )
        val gccDiv = divRes.gccRun!!.outcome as ExecutionOutcome.Faulted
        val ubsanDiv = divRes.ubsanRun!!.outcome as ExecutionOutcome.Faulted
        assertEquals(FaultCategory.DIV_BY_ZERO, gccDiv.category)
        assertEquals("DivFault.kt", gccDiv.file)
        assertEquals(5, gccDiv.line)
        assertEquals(gccDiv, ubsanDiv)

        val oobRes = DifferentialTester.runAndVerify(
            modules = singleModule(
                """
                package app

                fun main(): Int {
                    val a = IntArray(3)
                    traceEvent(2, a.size)
                    return a[3]
                }
                """.trimIndent(),
                path = "OobFault.kt",
            ),
        )
        val gccOob = oobRes.gccRun!!.outcome as ExecutionOutcome.Faulted
        val ubsanOob = oobRes.ubsanRun!!.outcome as ExecutionOutcome.Faulted
        assertEquals(FaultCategory.INDEX_OUT_OF_BOUNDS, gccOob.category)
        assertEquals("OobFault.kt", gccOob.file)
        assertEquals(6, gccOob.line)
        assertEquals(gccOob, ubsanOob)
    }

    @Test
    fun unusedImportsAndUnrelatedLibraryProduceZeroEmittedCFunctions() {
        val modules = listOf(
            ModuleUnit(
                moduleId = "unrelated_lib",
                sources = listOf(
                    SourceUnit(
                        path = "unrelated/MathLib.kt",
                        code = """
                        package unrelated

                        val DEAD_TABLE_SEED: Int = 777
                        fun deadFactorialIter(n: Int): Int {
                            var r = 1
                            for (i in 1..n) { r *= i }
                            return r + DEAD_TABLE_SEED
                        }
                        fun deadFloatMath(x: Double): Double = x * 2.71828
                        """.trimIndent(),
                    ),
                ),
            ),
            ModuleUnit(
                moduleId = "app",
                dependencies = listOf("unrelated_lib"),
                sources = listOf(
                    SourceUnit(
                        path = "app/Minimal.kt",
                        code = """
                        package app

                        import unrelated.deadFactorialIter
                        import unrelated.DEAD_TABLE_SEED

                        fun main(): Int = 123
                        """.trimIndent(),
                    ),
                ),
            ),
        )
        val result = DifferentialTester.runAndVerify(modules)
        val emitted = result.emittedUnit
        assertEquals(setOf("app#app.main()"), emitted.cSymbolByFunctionId.keys)
        assertTrue(emitted.cSymbolByGlobalId.isEmpty())
        assertFalse(emitted.cSource.contains("deadFactorialIter"))
        assertFalse(emitted.cSource.contains("deadFloatMath"))
        assertFalse(emitted.cSource.contains("DEAD_TABLE_SEED"))
        assertTrue(emitted.symbolManifestYaml.contains("deadFactorialIter"))
        assertTrue(emitted.symbolManifestYaml.contains("pruned_symbols:"))
        assertValidYamlFraming(emitted.symbolManifestYaml, "symbolManifestYaml")
        assertValidYamlFraming(emitted.sourceMapYaml, "sourceMapYaml")
    }

    @Test
    fun inclusiveRangeAtIntMaxAndNonConstantGlobalInitializerMatchInterpreterGccAndUbsan() {
        val result = DifferentialTester.runAndVerify(
            modules = singleModule(
                """
                package app

                fun computeSeed(x: Int): Int = (x shl 2) + 3

                val INIT_BASE: Int = computeSeed(5)
                var accum: Int = INIT_BASE

                fun main(): Int {
                    var steps = 0
                    for (i in (Int.MAX_VALUE - 2)..Int.MAX_VALUE) {
                        traceEvent(1, i)
                        steps++
                    }
                    accum += steps
                    return accum
                }
                """.trimIndent(),
            ),
        )
        val ret = result.interpreterOutcome as ExecutionOutcome.Returned
        assertEquals(26, ret.value) // (5 << 2) + 3 + 3 = 26
        assertEquals(
            listOf(
                BoardEvent.Trace(1, Int.MAX_VALUE - 2),
                BoardEvent.Trace(1, Int.MAX_VALUE - 1),
                BoardEvent.Trace(1, Int.MAX_VALUE),
            ),
            ret.events,
        )
        assertNotNull(result.gccRun)
        assertNotNull(result.ubsanRun)
    }

    @Test
    fun c1DefaultParametersEvaluateInIsolatedCalleeScopeNotCallerScope() {
        val result = DifferentialTester.runAndVerify(
            modules = singleModule(
                """
                package app

                val x: Int = 100

                fun callee(a: Int = 10, b: Int = a + x): Int = a * 1000 + b

                fun main(): Int {
                    val x = 1
                    val a = 9
                    val r1 = callee(5)
                    val r2 = callee()
                    return r1 + r2 + x + a
                }
                """.trimIndent(),
            ),
        )
        val ret = result.interpreterOutcome as ExecutionOutcome.Returned
        // r1 = 5*1000 + (5 + 100) = 5105
        // r2 = 10*1000 + (10 + 100) = 10110
        // total = 5105 + 10110 + 1 + 9 = 15225
        assertEquals(15225, ret.value)
        assertNotNull(result.gccRun)
        assertNotNull(result.ubsanRun)
    }

    @Test
    fun c2QualifiedGlobalShadowedByLocalOrParameterResolvesStrictlyByRefName() {
        val result = DifferentialTester.runAndVerify(
            modules = singleModule(
                """
                package app

                var x: Int = 99

                fun withParamShadow(x: Int): Int = x + app.x

                fun main(): Int {
                    val x = 1
                    val s1 = x + app.x
                    app.x = 50
                    val s2 = withParamShadow(7)
                    return s1 * 1000 + s2
                }
                """.trimIndent(),
            ),
        )
        val ret = result.interpreterOutcome as ExecutionOutcome.Returned
        // s1 = 1 + 99 = 100; s2 = 7 + 50 = 57 -> 100057
        assertEquals(100057, ret.value)
        assertNotNull(result.gccRun)
        assertNotNull(result.ubsanRun)
    }

    @Test
    fun c5NamedArgumentsOnIntrinsicsAndIntArraySetPreserveOrderAndMapping() {
        val result = DifferentialTester.runAndVerify(
            modules = singleModule(
                """
                package app

                fun emitTag(tag: Int, v: Int): Int {
                    traceEvent(value = v, tag = tag)
                    return v
                }

                fun emitBool(tag: Int, b: Boolean): Boolean {
                    traceEvent(tag = tag, value = if (b) 1 else 0)
                    return b
                }

                fun main(): Int {
                    gpioInit(output = emitBool(1, true), pin = emitTag(2, 25))
                    gpioSet(high = emitBool(3, true), pin = emitTag(4, 25))
                    val arr = IntArray(4)
                    arr.set(value = emitTag(5, 77), index = emitTag(6, 2))
                    return arr.get(index = 2)
                }
                """.trimIndent(),
            ),
        )
        val ret = result.interpreterOutcome as ExecutionOutcome.Returned
        assertEquals(77, ret.value)
        assertEquals(
            listOf(
                BoardEvent.Trace(1, 1),
                BoardEvent.Trace(2, 25),
                BoardEvent.GpioInit(25, true),
                BoardEvent.Trace(3, 1),
                BoardEvent.Trace(4, 25),
                BoardEvent.GpioWrite(25, true),
                BoardEvent.Trace(5, 77),
                BoardEvent.Trace(6, 2),
            ),
            ret.events,
        )
        assertNotNull(result.gccRun)
        assertNotNull(result.ubsanRun)
    }

    @Test
    fun h1H5H6M2M6DiscardedValuesImpureGlobalsTopologicalVarsPrivateFilesAndNegativeLiterals() {
        // 1. H1 + H6 + M6: Discarded non-Unit calls, unused locals, mixed-type if/when statements, dead IntArray after return, negative C11 constants
        val res1 = DifferentialTester.runAndVerify(
            modules = singleModule(
                """
                package app

                val NEG_CONST: Int = -42
                val NEG_LONG_CONST: Long = -10000000000L

                fun compute(x: Int): Int {
                    traceEvent(1, x)
                    return x * -3
                }

                fun earlyDead(): Int {
                    val unusedLocal = -42
                    adcRead(0)
                    compute(-5)
                    if (true) {
                        compute(2)
                    } else {
                        traceEvent(9, 9)
                    }
                    when (1) {
                        1 -> compute(3)
                        else -> traceEvent(8, 8)
                    }
                    return NEG_CONST + (NEG_LONG_CONST % 7L).toInt()
                    val deadArr = IntArray(4)
                    return deadArr[0]
                }

                fun main(): Int = earlyDead()
                """.trimIndent(),
            ),
            inputs = BoardInputScript(adcSamplesByChannel = mapOf(0 to listOf(Int.MIN_VALUE, -7))),
        )
        assertEquals(-42 + (-10000000000L % 7L).toInt(), (res1.interpreterOutcome as ExecutionOutcome.Returned).value)
        assertTrue(res1.emittedUnit.cSource.contains("(-INT32_C(42))"))
        assertTrue(res1.emittedUnit.cSource.contains("(-INT64_C(10000000000))"))
        assertFalse(res1.emittedUnit.cSource.contains("INT32_C(-"))
        assertFalse(res1.emittedUnit.cSource.contains("INT64_C(-"))
        assertNotNull(res1.gccRun)
        assertNotNull(res1.ubsanRun)

        // 2. H5: Unreferenced impure global initializer + topological ordering where earlier init mutates later `var`
        val res2 = DifferentialTester.runAndVerify(
            modules = singleModule(
                """
                package app

                var logCount: Int = 0
                var laterVar: Int = 0

                fun firstInit(): Int {
                    logCount++
                    traceEvent(10, logCount)
                    laterVar = 999
                    return logCount
                }

                val UNREFERENCED_IMPURE: Int = firstInit()
                var overwrittenAfter: Int = 7

                fun secondInit(): Int {
                    overwrittenAfter = 55
                    traceEvent(20, overwrittenAfter)
                    return 1
                }

                val ALSO_IMPURE: Int = secondInit()

                fun main(): Int = logCount * 1000 + laterVar + overwrittenAfter
                """.trimIndent(),
            ),
        )
        assertEquals(1 * 1000 + 999 + 55, (res2.interpreterOutcome as ExecutionOutcome.Returned).value)
        assertNotNull(res2.gccRun)
        assertNotNull(res2.ubsanRun)

        // 3. M2: Same-package private top-level functions & globals in two files match across interpreter, GCC, and UBSan
        val res3 = DifferentialTester.runAndVerify(
            modules = listOf(
                ModuleUnit(
                    moduleId = "app",
                    sources = listOf(
                        SourceUnit("f1.kt", "package p\nprivate val SEED: Int = 11\nprivate fun secret(): Int = SEED * 2\nfun one(): Int = secret()"),
                        SourceUnit("f2.kt", "package p\nprivate val SEED: Int = 33\nprivate fun secret(): Int = SEED * 3\nfun two(): Int = secret()"),
                        SourceUnit("main.kt", "package p\nfun main(): Int = one() + two()"),
                    ),
                )
            ),
        )
        assertEquals(22 + 99, (res3.interpreterOutcome as ExecutionOutcome.Returned).value)
        assertNotNull(res3.gccRun)
        assertNotNull(res3.ubsanRun)

        // 4. L2 + L4: unitName validation & DEL (0x7F) YAML escaping
        val badNameErr = kotlin.runCatching { C11EmitOptions(unitName = "../evil;rm") }.exceptionOrNull()
        assertTrue(badNameErr is IllegalArgumentException)
        val delYaml = Yaml12Writer.emit(YamlVal.Map.of("del" to YamlVal.Str("a\u007fb")))
        assertTrue(delYaml.contains("\\u007f"), "Expected DEL 0x7F to be escaped as \\u007f: $delYaml")
        assertValidYamlFraming(delYaml, "delYaml")
    }
}
