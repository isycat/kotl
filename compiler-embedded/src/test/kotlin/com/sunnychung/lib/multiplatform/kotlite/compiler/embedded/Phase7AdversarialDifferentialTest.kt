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
 * End-to-end differential regression tests (`:interpreter` == GCC 9.2.0 == Clang 21.1.6 UBSan +
 * StorageAnalyzer + StoragePlanValidator) covering High (H1, H3, H4, H5, H6), Medium (M1-M5),
 * and Low (L1) review findings.
 */
class Phase7AdversarialDifferentialTest {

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
        return diff
    }

    // =========================================================================
    // H1: Nullable struct field typedef ordering (`Outer(val a: Inner?)`)
    // =========================================================================
    @Test
    fun h1NullableStructFieldTypedefCompilesCleanlyInGccAndClangUbsan() {
        val diff = runDiffAndVerifyStorage(
            code = """
            data class Inner(val x: Int)
            data class Outer(val a: Inner?, val b: Int)

            fun main(): Int {
                val o1 = Outer(Inner(19), 3)
                val o2 = Outer(null, 7)
                val v1 = o1.a?.x ?: -1
                val v2 = o2.a?.x ?: 100
                return v1 + o1.b + v2 + o2.b
            }
            """.trimIndent(),
            unitName = "p7_adv_h1_opt_struct_field",
        )
        assertEquals(ExecutionOutcome.Returned(129, emptyList()), diff.interpreterOutcome)
    }

    // =========================================================================
    // H3: Multi-handler callback slot emits C `union` matching MAX static RAM sizing
    // =========================================================================
    @Test
    fun h3MultiHandlerCallbackSlotUsesCUnionAndMatchesInterpreter() {
        val diff = runDiffAndVerifyStorage(
            code = """
            var acc = 0
            fun main(): Int {
                val k1 = 10
                val k2 = 20L
                registerHandler {
                    acc += k1
                }
                dispatchHandler()
                clearHandler()
                registerHandler {
                    acc += k1 + k2.toInt()
                }
                dispatchHandler()
                clearHandler()
                return acc
            }
            """.trimIndent(),
            unitName = "p7_adv_h3_cb_union",
        )
        assertEquals(ExecutionOutcome.Returned(40, emptyList()), diff.interpreterOutcome)
        assertTrue("static union {" in diff.emittedUnit.cSource, "Expected C union for multi-handler callback captures:\n${diff.emittedUnit.cSource}")
        assertTrue("kotl_cb_default_cap;" in diff.emittedUnit.cSource)
    }

    // =========================================================================
    // H4: Exact emittedHelperSymbols & helperCallEdges exported on EmittedC11Unit
    // =========================================================================
    @Test
    fun h4EmittedC11UnitExportsExactHelperSymbolsAndHelperCallEdges() {
        val diff = runDiffAndVerifyStorage(
            code = """
            fun main(): Int {
                val a = 42
                val b = 100000000000L
                val s = "a=${'$'}a,b=${'$'}b"
                writeLog(s)
                val d = ticksMs() + 7
                val q = a / d
                return q
            }
            """.trimIndent(),
            unitName = "p7_adv_h4_helpers",
        )
        val unit = diff.emittedUnit
        assertTrue("kotl_fmt_i32" in unit.emittedHelperSymbols, "Got ${unit.emittedHelperSymbols}")
        assertTrue("kotl_fmt_u32" in unit.emittedHelperSymbols, "Got ${unit.emittedHelperSymbols}")
        assertTrue("kotl_fmt_i64" in unit.emittedHelperSymbols, "Got ${unit.emittedHelperSymbols}")
        assertTrue("kotl_fmt_u64" in unit.emittedHelperSymbols, "Got ${unit.emittedHelperSymbols}")
        assertTrue("kotl_div_i32" in unit.emittedHelperSymbols, "Got ${unit.emittedHelperSymbols}")
        assertTrue("kotl_fmt_u32" in unit.helperCallEdges["kotl_fmt_i32"].orEmpty(), "Missing kotl_fmt_i32 -> kotl_fmt_u32")
        assertTrue("kotl_fmt_u64" in unit.helperCallEdges["kotl_fmt_i64"].orEmpty(), "Missing kotl_fmt_i64 -> kotl_fmt_u64")
        assertTrue("kotl_fmt_u32" in unit.helperCallEdges["kotl_fmt_u64"].orEmpty(), "Missing kotl_fmt_u64 -> kotl_fmt_u32")
        assertTrue("kotl_fault" in unit.helperCallEdges["kotl_div_i32"].orEmpty(), "Missing kotl_div_i32 -> kotl_fault")
        assertFalse("kotl_fmt_fake" in unit.emittedHelperSymbols)
    }

    // =========================================================================
    // H5: StructVal sequence elements (.first() / .firstOrNull()) in FUSED + REFERENCE_UNFUSED, plus UInt/ULong sum()
    // =========================================================================
    @Test
    fun h5StructSequenceElementsAndLongSumMatchAcrossFusedUnfusedAndInterpreter() {
        val code = """
            data class Vec2(val x: Int, val y: Int)

            fun main(): Int {
                val arr = IntArray(4) { i -> i + 1 }
                val firstVec = arr.asSequence().filter { it >= 2 }.map { Vec2(it, it * 10) }.first()
                val hitOpt = arr.asSequence().filter { it == 3 }.map { Vec2(it, it * 5) }.firstOrNull()
                val missOpt = arr.asSequence().filter { it > 99 }.map { Vec2(it, it) }.firstOrNull()
                val i64Sum = arr.asSequence().map { it.toLong() * 100L }.sum()
                val missX = missOpt?.x ?: 7
                return firstVec.x * 1000 + firstVec.y + (hitOpt?.y ?: 0) + missX + i64Sum.toInt()
            }
        """.trimIndent()
        val fused = runDiffAndVerifyStorage(code, "p7_adv_h5_fused", sequenceLoweringMode = SequenceLoweringMode.FUSED)
        val unfused = runDiffAndVerifyStorage(code, "p7_adv_h5_unfused", sequenceLoweringMode = SequenceLoweringMode.REFERENCE_UNFUSED)
        // firstVec=(2,20)->2020, hitOpt=(3,15)->15, missX=7, i64Sum=1000 => 3042
        assertEquals(ExecutionOutcome.Returned(3042, emptyList()), fused.interpreterOutcome)
        assertEquals(fused.interpreterOutcome, unfused.interpreterOutcome)
    }

    // =========================================================================
    // H6: Long type param names (<Elem>), 2-char class name (Pt), Nothing? refinement, nested generics, inline-param capture
    // =========================================================================
    @Test
    fun h6GenericMonomorphizationHandlesLongTypeParamNamesTwoCharStructsNullRefinementAndNestedCaptures() {
        val diff = runDiffAndVerifyStorage(
            code = """
            data class Pt(val x: Int, val y: Int)

            fun <Elem> id(v: Elem): Elem = v
            fun <OuterT> wrapId(v: OuterT): OuterT = id(v)
            fun <Item> pick(cond: Boolean, a: Item, b: Item): Item = if (cond) a else b
            fun applyTwice(x: Int, f: (Int) -> Int): Int = f(f(x))

            fun main(): Int {
                val p = wrapId(Pt(4, 6))
                val s1 = pick(true, null, "hi")
                val s2 = pick(false, null, "hi")
                val l1 = s1?.length ?: 10
                val l2 = s2?.length ?: 20
                var acc = 0
                val xs = IntArray(3) { i -> i + 1 }
                xs.forEach { delta ->
                    acc += applyTwice(1) { it + delta }
                }
                // delta=1: 1+1+1=3; delta=2: 1+2+2=5; delta=3: 1+3+3=7 => acc=15
                // p.x+p.y=10, l1=10, l2=2 => 10 + 10 + 2 + 15 = 37
                return p.x + p.y + l1 + l2 + acc
            }
            """.trimIndent(),
            unitName = "p7_adv_h6_generics",
        )
        assertEquals(ExecutionOutcome.Returned(37, emptyList()), diff.interpreterOutcome)
    }

    // =========================================================================
    // M1: Unit safe-call + Elvis (`c?.bump(1) ?: fallback()`), bare `null ?: "hi"`, generic safe-call
    // =========================================================================
    @Test
    fun m1UnitSafeCallElvisAndBareNullElvisMatchInterpreter() {
        val diff = runDiffAndVerifyStorage(
            code = """
            class Counter(var n: Int) {
                fun bump(d: Int) {
                    n += d
                    traceEvent(1, n)
                }
            }

            fun fallback(tag: Int) {
                traceEvent(tag, -1)
            }

            fun main(): Int {
                val live: Counter? = Counter(5)
                val dead: Counter? = null
                live?.bump(3) ?: fallback(10)
                dead?.bump(3) ?: fallback(20)
                val s = null ?: "hello"
                return (live?.n ?: 0) + s.length
            }
            """.trimIndent(),
            unitName = "p7_adv_m1_unit_safecall",
        )
        assertEquals(
            ExecutionOutcome.Returned(
                13,
                listOf(BoardEvent.Trace(1, 8), BoardEvent.Trace(20, -1)),
            ),
            diff.interpreterOutcome,
        )
    }

    // =========================================================================
    // M2: Member method default parameter referencing `this` property
    // =========================================================================
    @Test
    fun m2MemberDefaultParameterReferencingThisPropertyMatchesInterpreter() {
        val diff = runDiffAndVerifyStorage(
            code = """
            class Adder(val base: Int) {
                fun add(delta: Int = base): Int = base + delta
            }

            fun main(): Int {
                val a = Adder(7)
                return a.add() * 100 + a.add(3)
            }
            """.trimIndent(),
            unitName = "p7_adv_m2_this_default",
        )
        assertEquals(ExecutionOutcome.Returned(1410, emptyList()), diff.interpreterOutcome)
    }

    // =========================================================================
    // M3: Side-effecting compound assignment evaluates target receiver/index ONCE!
    // =========================================================================
    @Test
    fun m3CompoundAssignEvaluatesSideEffectingTargetExactlyOnce() {
        // 1. Differential test (`:interpreter` == GCC == Clang UBSan) for pure targets across
        //    property `preAssignCall`, custom `operator fun get/set` `preAssignCall`, and `IntArray[i] +=`
        val diff = runDiffAndVerifyStorage(
            code = """
            data class Vec2(val x: Int, val y: Int) {
                operator fun plus(o: Vec2): Vec2 = Vec2(x + o.x, y + o.y)
            }
            class Box(var v: Vec2)
            class VecStore(var a: Vec2, var b: Vec2) {
                operator fun get(i: Int): Vec2 = if (i == 0) a else b
                operator fun set(i: Int, nv: Vec2) {
                    if (i == 0) a = nv else b = nv
                }
            }
            fun main(): Int {
                val arr = IntArray(2) { 10 }
                arr[0] += 5
                val box = Box(Vec2(1, 2))
                box.v += Vec2(3, 4)
                val store = VecStore(Vec2(10, 20), Vec2(1, 1))
                store[0] += Vec2(3, 4)
                store.b += Vec2(5, 6)
                return arr[0] * 1000 + (box.v.x + box.v.y) * 100 + store.a.x + store.a.y + store.b.x + store.b.y
            }
            """.trimIndent(),
            unitName = "p7_adv_m3_diff",
        )
        // arr[0]=15 -> 15000; box.v=(4,6)->10*100=1000; store.a=(13,24)->37; store.b=(6,7)->13 => 16050
        assertEquals(ExecutionOutcome.Returned(16050, emptyList()), diff.interpreterOutcome)

        // 2. Side-effecting targets (`box.fresh().v += Vec2(1, 2)`, `store[nextIdx()] += Vec2(3, 4)`,
        //    `arr[nextArrIdx()] += 5`): prove C11 backend (both GCC 9.2.0 and Clang 21.1.6 UBSan)
        //    evaluates every compound-assignment receiver/index EXACTLY ONCE (standard Kotlin semantics)!
        val sideEffectCode = """
            data class Vec2(val x: Int, val y: Int) {
                operator fun plus(o: Vec2): Vec2 {
                    traceEvent(10, x + o.x)
                    traceEvent(11, y + o.y)
                    return Vec2(x + o.x, y + o.y)
                }
            }
            class Box(var v: Vec2)
            class VecStore(var a: Vec2, var b: Vec2) {
                operator fun get(i: Int): Vec2 = if (i == 0) a else b
                operator fun set(i: Int, nv: Vec2) {
                    if (i == 0) a = nv else b = nv
                }
            }
            var boxCalls = 0
            var idxCalls = 0
            var arrIdxCalls = 0
            fun Box.fresh(): Box {
                boxCalls += 1
                traceEvent(1, boxCalls)
                return Box(v)
            }
            fun nextIdx(): Int {
                idxCalls += 1
                traceEvent(2, idxCalls)
                return 0
            }
            fun nextArrIdx(): Int {
                arrIdxCalls += 1
                traceEvent(3, arrIdxCalls)
                return 1
            }
            fun main(): Int {
                val box = Box(Vec2(10, 20))
                box.fresh().v += Vec2(1, 2)
                val store = VecStore(Vec2(10, 20), Vec2(1, 1))
                store[nextIdx()] += Vec2(3, 4)
                val arr = IntArray(2) { 5 }
                arr[nextArrIdx()] += 7
                return boxCalls * 100000 + idxCalls * 10000 + arrIdxCalls * 1000 + (store.a.x + store.a.y) + arr[1]
            }
        """.trimIndent()
        val mod = ModuleUnit("app", listOf(SourceUnit("Main.kt", sideEffectCode)))
        val graph = KotlFrontendV1.exportModuleGraph(listOf(mod), DifferentialTester.createCheckEnvironment(StandardBoardIntrinsics.ALL))
        val compiled = KotlCompilerPipeline.compile(
            graph,
            LoweringConfig(
                allowFloatingPoint = false,
                intrinsics = StandardBoardIntrinsics.ALL,
                entryFunctionName = "main",
                pruneUnreachableBeforeLowering = true,
                profile = LoweringProfile.PHASE7_IDIOMATIC,
            ),
        )
        val storage = StorageAnalyzer.analyze(compiled.module, contracts = StandardStorageContracts.ALL)
        assertTrue(storage.passed, "M3 storage failed: ${storage.diagnostics}")
        val valRes = StoragePlanValidator.validate(compiled.module, assertNotNull(storage.plan), contracts = StandardStorageContracts.ALL)
        assertTrue(valRes.passed, "M3 validator failed: ${valRes.diagnostics}")
        val emitted = C11Emitter.emit(compiled, C11EmitOptions(unitName = "p7_adv_m3_single_eval"))
        // boxCalls=1 (100000), idxCalls=1 (10000), arrIdxCalls=1 (1000), store.a=13+24=37, arr[1]=12 -> 111049
        val expected = ExecutionOutcome.Returned(
            111049,
            listOf(
                BoardEvent.Trace(1, 1),
                BoardEvent.Trace(10, 11),
                BoardEvent.Trace(11, 22),
                BoardEvent.Trace(2, 1),
                BoardEvent.Trace(10, 13),
                BoardEvent.Trace(11, 24),
                BoardEvent.Trace(3, 1),
            ),
        )
        val gccRun = DesktopCRunner.compileAndRun(emitted, DesktopCompilerMode.GCC, BoardInputScript(), toolchains)
        val ubsanRun = DesktopCRunner.compileAndRun(emitted, DesktopCompilerMode.CLANG_UBSAN, BoardInputScript(), toolchains)
        assertEquals(expected, gccRun.outcome, "GCC must evaluate side-effecting compound-assign targets exactly once!")
        assertEquals(expected, ubsanRun.outcome, "Clang UBSan must evaluate side-effecting compound-assign targets exactly once!")
    }

    // =========================================================================
    // M4: Labeled returns inside nested inline lambdas (`outer@` / `inner@`)
    // =========================================================================
    @Test
    fun m4LabeledReturnsInsideNestedInlineLambdasMatchInterpreter() {
        val diff = runDiffAndVerifyStorage(
            code = """
            fun main(): Int {
                val arr = IntArray(5) { i -> i + 1 }
                var sum = 0
                arr.forEach(outer@ { x ->
                    if (x == 3) return@outer
                    val m = arr.asSequence().filter(inner@ { y ->
                        if (y == 2) return@inner false
                        y <= x
                    }).count()
                    sum += m
                })
                // x=1: {1}->1; x=2: {1}->1; x=3: skipped; x=4: {1,3,4}->3; x=5: {1,3,4,5}->4 => 9
                return sum
            }
            """.trimIndent(),
            unitName = "p7_adv_m4_labeled_return",
        )
        assertEquals(ExecutionOutcome.Returned(9, emptyList()), diff.interpreterOutcome)
    }

    // =========================================================================
    // M5: `data class Packet(val id: Int, val buf: IntArray)` structural `==`
    // =========================================================================
    @Test
    fun m5DataClassWithIntArrayFieldSupportsStructuralEqualityWithReferenceIdentityArray() {
        val diff = runDiffAndVerifyStorage(
            code = """
            data class Packet(val id: Int, val buf: IntArray)

            fun main(): Int {
                val a = IntArray(2) { i -> i + 1 }
                val b = IntArray(2) { i -> i + 1 }
                val p1 = Packet(7, a)
                val p2 = Packet(7, a)
                val p3 = Packet(7, b)
                val p4 = Packet(8, a)
                var score = 0
                if (p1 == p2) score += 1
                if (p1 != p3) score += 10
                if (p1 != p4) score += 100
                return score
            }
            """.trimIndent(),
            unitName = "p7_adv_m5_packet_eq",
        )
        assertEquals(ExecutionOutcome.Returned(111, emptyList()), diff.interpreterOutcome)
    }

    // =========================================================================
    // L1: String.isEmpty / isNotEmpty matches Unicode strings with O(1) byte_len (zero kotl_str_utf16_len)
    // =========================================================================
    @Test
    fun l1StringIsEmptyAndIsNotEmptyUseO1ByteLenAndMatchInterpreter() {
        val diff = runDiffAndVerifyStorage(
            code = """
            fun main(): Int {
                val empty = ""
                val micro = "µ"
                var s = 0
                if (empty.isEmpty()) s += 1
                if (!empty.isNotEmpty()) s += 10
                if (!micro.isEmpty()) s += 100
                if (micro.isNotEmpty()) s += 1000
                return s
            }
            """.trimIndent(),
            unitName = "p7_adv_l1_str_isempty",
        )
        assertEquals(ExecutionOutcome.Returned(1111, emptyList()), diff.interpreterOutcome)
        assertFalse("kotl_str_utf16_len" in diff.emittedUnit.cSource, "O(1) isEmpty/isNotEmpty must not emit kotl_str_utf16_len")
    }
}
