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

/**
 * End-to-end differential tests (`:interpreter` == GCC == Clang UBSan + StorageAnalyzer +
 * StoragePlanValidator) validating zero-overhead idiomatic C11 codegen, structured control flow,
 * bounds/zero-init elimination, constant-divisor specialization, `tailrec`, unboxed scalar structs,
 * and 4B NULL-pointer niche for `Nullable(StructRef)`.
 */
class IdiomaticC11CodegenTest {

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
        assertFalse("malloc" in diff.emittedUnit.cSource)
        assertFalse("snprintf" in diff.emittedUnit.cSource)
        return diff
    }

    @Test
    fun idiomaticLoopsEmitCleanWhileUncheckedIndexingAndOmitZeroInit() {
        val diff = runDiffAndVerifyStorage(
            code = """
            fun main(): Int {
                val arr = IntArray(16) { i -> adcRead(0) + i * 3 }
                var sum = 0
                for (i in arr.indices) {
                    sum += arr[i]
                }
                for (x in arr) {
                    sum += x
                }
                return sum
            }
            """.trimIndent(),
            unitName = "idiom_loops_unchecked",
            inputs = BoardInputScript(adcSamplesByChannel = mapOf(0 to List(16) { it + 10 })),
        )
        val c = diff.emittedUnit.cSource
        assertTrue("while (" in c, "Loops must emit structured while:\n$c")
        assertFalse("kotl_zero_i32" in diff.emittedUnit.emittedHelperSymbols, "Full-overwrite IntArray must skip kotl_zero_i32")
        assertFalse("kotl_i32_array_get" in diff.emittedUnit.emittedHelperSymbols, "In-bounds reads must avoid kotl_i32_array_get")
        assertFalse("kotl_i32_array_set" in diff.emittedUnit.emittedHelperSymbols, "In-bounds writes must avoid kotl_i32_array_set")
        assertFalse("goto bb_" in c, "Structured loops should emit zero goto bb_N:\n$c")
    }

    @Test
    fun integerWhenEmitsStructuredCSwitchAndMatchesInterpreter() {
        val diff = runDiffAndVerifyStorage(
            code = """
            fun decode(code: Int): Int = when (code) {
                -2, -1 -> 100
                0 -> 200
                1, 2, 3 -> 300
                42 -> 420
                else -> code * 5
            }

            fun main(): Int {
                return decode(-2) + decode(-1) + decode(0) + decode(2) + decode(42) + decode(7)
            }
            """.trimIndent(),
            unitName = "idiom_switch",
        )
        assertEquals(ExecutionOutcome.Returned(1155, emptyList()), diff.interpreterOutcome)
        val c = diff.emittedUnit.cSource
        assertTrue("switch (" in c, "Integer when must emit C switch:\n$c")
        assertTrue("case INT32_C(42):" in c, "Switch must emit typed C case labels:\n$c")
    }

    @Test
    fun constantDivisorSpecializationAvoidsHelpersAndHandlesIntMinEdgeCases() {
        val diff = runDiffAndVerifyStorage(
            code = """
            fun compute(x: Int, u: UInt): Int {
                val q1 = x / 7
                val r1 = x % 7
                val qNeg = x / -1
                val rNeg = x % -1
                val uq = (u / 5u).toInt()
                val ur = (u % 5u).toInt()
                return q1 + r1 + qNeg + rNeg + uq + ur
            }

            fun main(): Int {
                val minVal = -2147483647 - 1
                val a = compute(minVal, 123u)
                val b = compute(-99, 4294967295u)
                return a xor b
            }
            """.trimIndent(),
            unitName = "idiom_const_div",
        )
        assertFalse("kotl_div_i32" in diff.emittedUnit.emittedHelperSymbols, "Constant non-zero divisor must not emit kotl_div_i32")
        assertFalse("kotl_rem_i32" in diff.emittedUnit.emittedHelperSymbols, "Constant non-zero divisor must not emit kotl_rem_i32")
        assertFalse("kotl_div_u32" in diff.emittedUnit.emittedHelperSymbols, "Constant non-zero unsigned divisor must not emit kotl_div_u32")
        assertFalse("kotl_rem_u32" in diff.emittedUnit.emittedHelperSymbols, "Constant non-zero unsigned divisor must not emit kotl_rem_u32")
    }

    @Test
    fun tailrecGcdAndDeepLoopCompileToZeroStackIterationAndMatchInterpreter() {
        val diff = runDiffAndVerifyStorage(
            code = """
            tailrec fun gcd(a: Int, b: Int): Int {
                return if (b == 0) a else gcd(b, a % b)
            }

            tailrec fun sumDown(n: Int, acc: Int): Int {
                return if (n <= 0) acc else sumDown(n - 1, acc + n)
            }

            fun main(): Int {
                return gcd(46368, 28657) + sumDown(500, 0)
            }
            """.trimIndent(),
            unitName = "idiom_tailrec",
        )
        assertEquals(ExecutionOutcome.Returned(1 + 125250, emptyList()), diff.interpreterOutcome)
    }

    @Test
    fun unboxedScalarStructValAndNullableStructRefNicheMatchInterpreter() {
        val diff = runDiffAndVerifyStorage(
            code = """
            data class Meter(val reading: Int)
            class Counter(var value: Int)

            fun readMeter(a: Meter, b: Meter): Int {
                val eq = if (a == b) 10 else 0
                return a.reading + b.reading + eq
            }

            fun main(): Int {
                val m1 = Meter(15)
                val m2 = Meter(15)
                val c1 = Counter(4)
                val maybe1: Counter? = if (ticksMs() >= 0) c1 else null
                val maybe2: Counter? = if (ticksMs() < 0) c1 else null
                val v1 = if (maybe1 != null) {
                    maybe1.value += 6
                    maybe1.value
                } else {
                    0
                }
                val v2 = maybe2?.value ?: 3
                val sameNull = if (maybe2 == null) 1 else 0
                return readMeter(m1, m2) + v1 + v2 + sameNull
            }
            """.trimIndent(),
            unitName = "idiom_unbox_niche",
        )
        assertEquals(ExecutionOutcome.Returned(40 + 10 + 3 + 1, emptyList()), diff.interpreterOutcome)
        val h = diff.emittedUnit.headerSource
        assertTrue(Regex("typedef int32_t kotl_struct_\\d+_Meter_t;").containsMatchIn(h), "Single-field scalar Meter must unbox:\n$h")
        assertTrue(Regex("typedef kotl_struct_\\d+_Counter_t \\* kotl_opt_sref_\\d+_t;").containsMatchIn(h), "Counter? must use NULL-pointer niche:\n$h")
    }

    @Test
    fun fusedSequenceTakeCountAndFirstMatchInterpreter() {
        val diff = runDiffAndVerifyStorage(
            code = """
            fun main(): Int {
                val samples = IntArray(12) { it + 1 }
                val c1 = samples.asSequence().filter { it % 2 == 0 }.take(3).count()
                val c0 = samples.asSequence().filter { it > 0 }.take(0).count()
                val f1 = samples.asSequence().filter { it > 7 }.first()
                val f2 = samples.asSequence().filter { it > 100 }.firstOrNull() ?: -1
                return c1 * 100 + c0 * 10 + f1 + f2
            }
            """.trimIndent(),
            unitName = "idiom_seq_fused",
            sequenceLoweringMode = SequenceLoweringMode.FUSED,
        )
        assertEquals(ExecutionOutcome.Returned(300 + 0 + 8 - 1, emptyList()), diff.interpreterOutcome)
    }

    @Test
    fun switchInsideWhileWithLabeledBreakCompilesCleanlyUnderGccAndUbsan() {
        val diff = runDiffAndVerifyStorage(
            code = """
            fun main(): Int {
                var acc = 0
                var i = 0
                outer@ while (i < 10) {
                    i += 1
                    when (i) {
                        2, 4 -> acc += 10
                        6 -> break@outer
                        else -> acc += i
                    }
                }
                return acc
            }
            """.trimIndent(),
            unitName = "idiom_switch_in_while",
        )
        // i=1:+1, i=2:+10, i=3:+3, i=4:+10, i=5:+5, i=6:break -> 29
        assertEquals(ExecutionOutcome.Returned(29, emptyList()), diff.interpreterOutcome)
        val c = diff.emittedUnit.cSource
        assertTrue("while (" in c && "switch (" in c, "Must emit nested switch inside while:\n$c")
    }
}
