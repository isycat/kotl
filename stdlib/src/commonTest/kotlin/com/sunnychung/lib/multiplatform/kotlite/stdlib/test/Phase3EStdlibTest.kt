package com.sunnychung.lib.multiplatform.kotlite.stdlib.test

import com.sunnychung.lib.multiplatform.kotlite.Interpreter
import com.sunnychung.lib.multiplatform.kotlite.Parser
import com.sunnychung.lib.multiplatform.kotlite.SemanticAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.error.EvaluateRuntimeException
import com.sunnychung.lib.multiplatform.kotlite.error.ExecutionLimitException
import com.sunnychung.lib.multiplatform.kotlite.error.LimitKind
import com.sunnychung.lib.multiplatform.kotlite.lexer.Lexer
import com.sunnychung.lib.multiplatform.kotlite.model.BooleanValue
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.LongValue
import com.sunnychung.lib.multiplatform.kotlite.model.SandboxPolicy
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Phase 3E `:stdlib` additions (`StringBuilder`, `Result` / `runCatching`) and reconciled
 * stdlib bug fixes (`ClosedRange`/`OpenEndRange` on `IntRange`/`LongRange`, `C.onEach` on
 * `IntRange`/`PrimitiveIterable`, and `nullaware` `sortedBy`/`binarySearch`) across JVM & Wasm/d8.
 */
class Phase3EStdlibTest {

    private fun evalStdlib(
        code: String,
        policy: SandboxPolicy = SandboxPolicy.defaults(),
    ): Interpreter {
        val env = ExecutionEnvironment.sandboxed(policy) {
            install(AllStdLibModules(outputToConsoleFunction = {}))
        }
        val ast = Parser(Lexer("phase3e_stdlib.kt", code)).script()
        SemanticAnalyzer(ast, env).analyze()
        return Interpreter(ast, env).also { it.eval() }
    }

    private fun Interpreter.readVar(name: String) =
        symbolTable().findPropertyByDeclaredName(name)

    // =========================================================================
    // 1. Metered StringBuilder
    // =========================================================================

    @Test
    fun stringBuilderOperationsAndCustomToString() {
        val code = """
            class Tag(val name: String) {
                override fun toString(): String = "[" + name + "]"
            }

            val sb = StringBuilder()
            val empty0 = sb.isEmpty()
            val notEmpty0 = sb.isNotEmpty()
            sb.append("hello").append(' ').append(42).append(' ').append(null).append(' ').append(Tag("ok"))
            val len1 = sb.length
            val notEmpty1 = sb.isNotEmpty()
            val s1 = sb.toString()
            val interp1 = "${'$'}sb"

            sb.clear()
            val emptyAfterClear = sb.isEmpty()
            sb.appendLine("line1").appendLine().appendLine(99)
            val s2 = sb.toString()

            val sbCap = StringBuilder(32).append("cap").toString()
            val sbInit = StringBuilder("init:").append("done").toString()
        """.trimIndent()

        val interp = evalStdlib(code)
        val st = interp.symbolTable()
        assertEquals(true, (st.findPropertyByDeclaredName("empty0") as BooleanValue).value)
        assertEquals(false, (st.findPropertyByDeclaredName("notEmpty0") as BooleanValue).value)
        assertEquals("hello 42 null [ok]".length, (st.findPropertyByDeclaredName("len1") as IntValue).value)
        assertEquals(true, (st.findPropertyByDeclaredName("notEmpty1") as BooleanValue).value)
        assertEquals("hello 42 null [ok]", (st.findPropertyByDeclaredName("s1") as StringValue).value)
        assertEquals("hello 42 null [ok]", (st.findPropertyByDeclaredName("interp1") as StringValue).value)
        assertEquals(true, (st.findPropertyByDeclaredName("emptyAfterClear") as BooleanValue).value)
        assertEquals("line1\n\n99\n", (st.findPropertyByDeclaredName("s2") as StringValue).value)
        assertEquals("cap", (st.findPropertyByDeclaredName("sbCap") as StringValue).value)
        assertEquals("init:done", (st.findPropertyByDeclaredName("sbInit") as StringValue).value)
    }

    @Test
    fun stringBuilderCounterexamplesNegativeCapacityAndOomPrecharge() {
        // Negative capacity rejected cleanly as script IllegalArgumentException
        assertFailsWith<EvaluateRuntimeException> {
            evalStdlib("val bad = StringBuilder(-5)")
        }

        // Huge capacity precharged BEFORE allocation -> fails with ExecutionLimitException!
        val smallPolicy = SandboxPolicy.defaults().narrow {
            allocationBytes = 1024L
            maxCollectionLength = 256
            steps = 100_000L
            timeoutMillis = 5_000L
        }
        val capEx = assertFailsWith<ExecutionLimitException> {
            evalStdlib("val huge = StringBuilder(1000000)", smallPolicy)
        }
        assertTrue(capEx.kind == LimitKind.COLLECTION_LENGTH || capEx.kind == LimitKind.ALLOCATION_BYTES)

        // Runaway append loop hits precharge limit BEFORE OOM
        val growEx = assertFailsWith<ExecutionLimitException> {
            evalStdlib(
                """
                    val sb = StringBuilder("abcdefghij")
                    var i = 0
                    while (i < 50) {
                        sb.append(sb.toString())
                        i++
                    }
                """.trimIndent(),
                smallPolicy,
            )
        }
        assertTrue(growEx.kind == LimitKind.COLLECTION_LENGTH || growEx.kind == LimitKind.ALLOCATION_BYTES)
    }

    // =========================================================================
    // 2. Result<T> & runCatching
    // =========================================================================

    @Test
    fun resultAndRunCatchingSuccessFailureTransformations() {
        val code = """
            val ok = runCatching { 21 * 2 }
            val okSuccess = ok.isSuccess
            val okFailure = ok.isFailure
            val okOrNull = ok.getOrNull() ?: -1
            val okOrDef = ok.getOrDefault(0)
            val okOrElse = ok.getOrElse { -99 }
            val okExNull = ok.exceptionOrNull() == null
            val okMapped = ok.map { it + 8 }.getOrDefault(0)
            val okFolded = ok.fold({ "val=" + it }, { "err" })
            val okStr = ok.toString()

            val fail: Result<Int> = runCatching {
                throw Exception("boom")
                1
            }
            val failSuccess = fail.isSuccess
            val failFailure = fail.isFailure
            val failOrNull = fail.getOrNull() == null
            val failOrDef = fail.getOrDefault(99)
            val failMsg = fail.exceptionOrNull()?.message ?: ""
            val failOrElse = fail.getOrElse { (it.message ?: "").length }
            val failMappedIsFail = fail.map { it * 2 }.isFailure
            val failFolded = fail.fold({ "val=" + it }, { "err=" + (it.message ?: "") })

            val divZero = runCatching { 10 / 0 }
            val divZeroFailed = divZero.isFailure

            val recvOk = 7.runCatching { this * 6 }.getOrDefault(0)
            val directOk = Result.success(123)
            val directOkEq = (directOk == Result.success(123))
            val directFail = Result.failure<Int>(Exception("nope"))
            val directFailMsg = directFail.exceptionOrNull()?.message ?: ""
        """.trimIndent()

        val interp = evalStdlib(code)
        val st = interp.symbolTable()
        assertEquals(true, (st.findPropertyByDeclaredName("okSuccess") as BooleanValue).value)
        assertEquals(false, (st.findPropertyByDeclaredName("okFailure") as BooleanValue).value)
        assertEquals(42, (st.findPropertyByDeclaredName("okOrNull") as IntValue).value)
        assertEquals(42, (st.findPropertyByDeclaredName("okOrDef") as IntValue).value)
        assertEquals(42, (st.findPropertyByDeclaredName("okOrElse") as IntValue).value)
        assertEquals(true, (st.findPropertyByDeclaredName("okExNull") as BooleanValue).value)
        assertEquals(50, (st.findPropertyByDeclaredName("okMapped") as IntValue).value)
        assertEquals("val=42", (st.findPropertyByDeclaredName("okFolded") as StringValue).value)
        assertEquals("Success(42)", (st.findPropertyByDeclaredName("okStr") as StringValue).value)

        assertEquals(false, (st.findPropertyByDeclaredName("failSuccess") as BooleanValue).value)
        assertEquals(true, (st.findPropertyByDeclaredName("failFailure") as BooleanValue).value)
        assertEquals(true, (st.findPropertyByDeclaredName("failOrNull") as BooleanValue).value)
        assertEquals(99, (st.findPropertyByDeclaredName("failOrDef") as IntValue).value)
        assertEquals("boom", (st.findPropertyByDeclaredName("failMsg") as StringValue).value)
        assertEquals(4, (st.findPropertyByDeclaredName("failOrElse") as IntValue).value)
        assertEquals(true, (st.findPropertyByDeclaredName("failMappedIsFail") as BooleanValue).value)
        assertEquals("err=boom", (st.findPropertyByDeclaredName("failFolded") as StringValue).value)

        assertEquals(true, (st.findPropertyByDeclaredName("divZeroFailed") as BooleanValue).value)
        assertEquals(42, (st.findPropertyByDeclaredName("recvOk") as IntValue).value)
        assertEquals(true, (st.findPropertyByDeclaredName("directOkEq") as BooleanValue).value)
        assertEquals("nope", (st.findPropertyByDeclaredName("directFailMsg") as StringValue).value)
    }

    @Test
    fun runCatchingCannotSwallowExecutionLimitException() {
        val tight = SandboxPolicy.defaults().narrow {
            steps = 300L
            timeoutMillis = 5_000L
        }
        val ex = assertFailsWith<ExecutionLimitException> {
            evalStdlib(
                """
                    val escaped = runCatching {
                        while (true) {}
                        1
                    }
                """.trimIndent(),
                tight,
            )
        }
        assertEquals(LimitKind.STEPS, ex.kind)
    }

    // =========================================================================
    // 3. Reconciled :stdlib bug fixes
    // =========================================================================

    @Test
    fun closedRangeAndOpenEndRangeOnIntRangeLongRangeAndStrings() {
        val code = """
            fun inspectClosedInt(r: ClosedRange<Int>): String =
                "" + r.start + ".." + r.endInclusive + ":" + (3 in r) + ":" + (6 in r) + ":" + r.isEmpty()

            fun inspectOpenInt(r: OpenEndRange<Int>): String =
                "" + r.start + "..<" + r.endExclusive + ":" + (4 in r) + ":" + (5 in r) + ":" + r.isEmpty()

            fun inspectClosedLong(r: ClosedRange<Long>): String =
                "" + r.start + ".." + r.endInclusive + ":" + (15L in r) + ":" + (25L in r) + ":" + r.isEmpty()

            fun inspectOpenLong(r: OpenEndRange<Long>): String =
                "" + r.start + "..<" + r.endExclusive + ":" + (19L in r) + ":" + (20L in r) + ":" + r.isEmpty()

            val ci = inspectClosedInt(1..5)
            val ciEmpty = inspectClosedInt(5..1)
            val oi = inspectOpenInt(1..<5)
            val cl = inspectClosedLong(10L..20L)
            val ol = inspectOpenLong(10L..<20L)

            val strClosed: ClosedRange<String> = "a".."d"
            val strClosedOk = (strClosed.start == "a") && (strClosed.endInclusive == "d") && ("c" in strClosed) && !("z" in strClosed)
            val strOpen: OpenEndRange<String> = "a"..<"d"
            val strOpenOk = (strOpen.start == "a") && (strOpen.endExclusive == "d") && ("c" in strOpen) && !("d" in strOpen)
        """.trimIndent()

        val interp = evalStdlib(code)
        val st = interp.symbolTable()
        assertEquals("1..5:true:false:false", (st.findPropertyByDeclaredName("ci") as StringValue).value)
        assertEquals("5..1:false:false:true", (st.findPropertyByDeclaredName("ciEmpty") as StringValue).value)
        assertEquals("1..<5:true:false:false", (st.findPropertyByDeclaredName("oi") as StringValue).value)
        assertEquals("10..20:true:false:false", (st.findPropertyByDeclaredName("cl") as StringValue).value)
        assertEquals("10..<20:true:false:false", (st.findPropertyByDeclaredName("ol") as StringValue).value)
        assertEquals(true, (st.findPropertyByDeclaredName("strClosedOk") as BooleanValue).value)
        assertEquals(true, (st.findPropertyByDeclaredName("strOpenOk") as BooleanValue).value)
    }

    @Test
    fun onEachWorksOnIntRangeLongRangeAndLists() {
        val code = """
            var intSum = 0
            val rInt = (1..4).onEach { intSum += it }
            val rIntSum = rInt.sum()

            var longSum = 0L
            val rLong = (10L..12L).onEach { longSum += it }
            val rLongFirst = rLong.first

            var listProd = 1
            val xs = listOf(2, 3, 5).onEach { listProd *= it }
            val xsSize = xs.size
        """.trimIndent()

        val interp = evalStdlib(code)
        val st = interp.symbolTable()
        assertEquals(10, (st.findPropertyByDeclaredName("intSum") as IntValue).value)
        assertEquals(10, (st.findPropertyByDeclaredName("rIntSum") as IntValue).value)
        assertEquals(33L, (st.findPropertyByDeclaredName("longSum") as LongValue).value)
        assertEquals(10L, (st.findPropertyByDeclaredName("rLongFirst") as LongValue).value)
        assertEquals(30, (st.findPropertyByDeclaredName("listProd") as IntValue).value)
        assertEquals(3, (st.findPropertyByDeclaredName("xsSize") as IntValue).value)
    }

    @Test
    fun nullAwareSortedBySortByAndBinarySearch() {
        val code = """
            val raw: List<Int?> = listOf(3, null, 1, 2)
            val ascList = raw.sortedBy { it }
            val asc = ascList.joinToString(",") { if (it == null) "null" else "${'$'}it" }
            val desc = raw.sortedByDescending { it }.joinToString(",") { if (it == null) "null" else "${'$'}it" }

            val mut: MutableList<Int?> = mutableListOf(4, null, 2, 1)
            mut.sortBy { it }
            val mutAsc = mut.joinToString(",") { if (it == null) "null" else "${'$'}it" }
            mut.sortByDescending { it }
            val mutDesc = mut.joinToString(",") { if (it == null) "null" else "${'$'}it" }

            val rangeSorted = (1..4).sortedBy { if (it == 2) null else -it }.joinToString(",")

            val sortedNulls: List<Int?> = listOf(null, 1, 3, 5)
            val idx3 = sortedNulls.binarySearch(3)
            val idxNull = sortedNulls.binarySearch(null)

            val words = listOf("a", "bb", "ccc")
            val idxBy = words.binarySearchBy(2) { if (it.length == 1) null else it.length }
            val idxByNull = words.binarySearchBy(null) { if (it.length == 1) null else it.length }
        """.trimIndent()

        val interp = evalStdlib(code)
        val st = interp.symbolTable()
        assertEquals("null,1,2,3", (st.findPropertyByDeclaredName("asc") as StringValue).value)
        assertEquals("3,2,1,null", (st.findPropertyByDeclaredName("desc") as StringValue).value)
        assertEquals("null,1,2,4", (st.findPropertyByDeclaredName("mutAsc") as StringValue).value)
        assertEquals("4,2,1,null", (st.findPropertyByDeclaredName("mutDesc") as StringValue).value)
        assertEquals("2,4,3,1", (st.findPropertyByDeclaredName("rangeSorted") as StringValue).value)
        assertEquals(2, (st.findPropertyByDeclaredName("idx3") as IntValue).value)
        assertEquals(0, (st.findPropertyByDeclaredName("idxNull") as IntValue).value)
        assertEquals(1, (st.findPropertyByDeclaredName("idxBy") as IntValue).value)
        assertEquals(0, (st.findPropertyByDeclaredName("idxByNull") as IntValue).value)
    }
}
