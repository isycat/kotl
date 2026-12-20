package com.sunnychung.lib.multiplatform.kotlite.stdlib.test

import com.sunnychung.lib.multiplatform.kotlite.Interpreter
import com.sunnychung.lib.multiplatform.kotlite.Parser
import com.sunnychung.lib.multiplatform.kotlite.SemanticAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.error.ExecutionLimitException
import com.sunnychung.lib.multiplatform.kotlite.error.LimitKind
import com.sunnychung.lib.multiplatform.kotlite.lexer.Lexer
import com.sunnychung.lib.multiplatform.kotlite.model.BooleanValue
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.KotlinValueHolder
import com.sunnychung.lib.multiplatform.kotlite.model.SandboxPolicy
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Targeted adversarial regression tests for `:stdlib` findings:
 * C1, C2, C4, H10a, H10b, and L1.
 */
class Phase3StdlibAdversarialTest {

    private fun evalStdlib(
        code: String,
        policy: SandboxPolicy = SandboxPolicy.defaults(),
    ): Interpreter {
        val env = ExecutionEnvironment.sandboxed(policy) {
            install(AllStdLibModules(outputToConsoleFunction = {}))
        }
        val ast = Parser(Lexer("adv_stdlib.kt", code)).script()
        SemanticAnalyzer(ast, env).analyze()
        return Interpreter(ast, env).also { it.eval() }
    }

    @Test
    fun c1BoundCallableRefsInStdlibAndNullableReceiverRunCatching() {
        val code = """
            class Adder(val delta: Int) {
                fun add(x: Int): Int = x + delta
            }
            class Service(val factor: Int) {
                fun compute(): Int = factor * 7
            }

            val adder = Adder(10)
            val svc = Service(6)

            val mapped = listOf(1, 2, 3).map(adder::add).joinToString(",")
            val rc1 = runCatching(svc::compute).getOrDefault(-1)
            val rc2 = Result.success(5).map(adder::add).getOrDefault(-1)
            val rcNull = (null as String?).runCatching { isNullOrEmpty() }.getOrDefault(false)
            val rcNonNull = ("hi" as String?).runCatching { isNullOrEmpty() }.getOrDefault(true)
        """.trimIndent()
        val interp = evalStdlib(code)
        val st = interp.symbolTable()
        assertEquals("11,12,13", (st.findPropertyByDeclaredName("mapped") as StringValue).value)
        assertEquals(42, (st.findPropertyByDeclaredName("rc1") as IntValue).value)
        assertEquals(15, (st.findPropertyByDeclaredName("rc2") as IntValue).value)
        assertEquals(true, (st.findPropertyByDeclaredName("rcNull") as BooleanValue).value)
        assertEquals(false, (st.findPropertyByDeclaredName("rcNonNull") as BooleanValue).value)
    }

    @Test
    fun c2SecondaryCtorErrorInsideRepeatRunCatchingDoesNotLeakCallDepth() {
        val policy = SandboxPolicy.defaults().narrow {
            callDepth = 16
            steps = 500_000L
        }
        val code = """
            fun boom(): Int {
                if (true) error("boom")
                return 0
            }
            class C(val x: Int) {
                constructor(a: Int, b: Int) : this(a + b)
            }
            var failures = 0
            repeat(80) {
                val r = runCatching { C(boom(), 1) }
                if (r.isFailure) failures++
            }
            val ok = C(2, 3).x
        """.trimIndent()
        val interp = evalStdlib(code, policy)
        val st = interp.symbolTable()
        assertEquals(80, (st.findPropertyByDeclaredName("failures") as IntValue).value)
        assertEquals(5, (st.findPropertyByDeclaredName("ok") as IntValue).value)
    }

    @Test
    fun c4ResultFailureAcceptsScriptExceptionSubclass() {
        val code = """
            class MyErr(val code: Int, msg: String) : Exception(msg)
            val res = Result.failure<Int>(MyErr(404, "not found"))
            val ex = res.exceptionOrNull()
            val msg = ex?.message ?: ""
            val isMyErr = ex is MyErr
            val errCode = (ex as MyErr).code
        """.trimIndent()
        val interp = evalStdlib(code)
        val st = interp.symbolTable()
        assertEquals("not found", (st.findPropertyByDeclaredName("msg") as StringValue).value)
        assertEquals(true, (st.findPropertyByDeclaredName("isMyErr") as BooleanValue).value)
        assertEquals(404, (st.findPropertyByDeclaredName("errCode") as IntValue).value)
    }

    @Test
    fun h10aUnsignedSortPrechargeContentToStringPrechargeIeeeAndRevokedIterator() {
        // 1. Unsigned array boxing sort precharges maxAllocationBytes
        val tightAlloc = SandboxPolicy.defaults().narrow {
            allocationBytes = 4_000L
            steps = 500_000L
        }
        val sortEx = assertFailsWith<ExecutionLimitException> {
            evalStdlib(
                """
                val u = UByteArray(500) { (it % 250).toUByte() }
                u.sort()
                """.trimIndent(),
                tightAlloc,
            )
        }
        assertEquals(LimitKind.ALLOCATION_BYTES, sortEx.kind)

        // 2. Primitive LongArray contentToString precharges realistic 24 chars/element
        val longStrEx = assertFailsWith<ExecutionLimitException> {
            evalStdlib(
                """
                val a = LongArray(200) { Long.MAX_VALUE }
                val s = a.contentToString()
                """.trimIndent(),
                tightAlloc,
            )
        }
        assertEquals(LimitKind.ALLOCATION_BYTES, longStrEx.kind)

        // 3. Array<String> of empty strings still charges ", " separator in contentToString
        val emptyStrArrEx = assertFailsWith<ExecutionLimitException> {
            evalStdlib(
                """
                val a = Array(1500) { "" }
                val s = a.contentToString()
                """.trimIndent(),
                SandboxPolicy.defaults().narrow {
                    allocationBytes = 15_000L
                    steps = 500_000L
                },
            )
        }
        assertEquals(LimitKind.ALLOCATION_BYTES, emptyStrArrEx.kind)

        // 4. FloatArray / DoubleArray IEEE 754 contains & indexOf
        val ieeeCode = """
            val da = doubleArrayOf(-0.0, 0.0 / 0.0, 2.5)
            val fa = floatArrayOf(-0.0f, 0.0f / 0.0f, 1.5f)
            val dHasZero = da.contains(0.0)
            val dIdxZero = da.indexOf(0.0)
            val dHasNan = da.contains(0.0 / 0.0)
            val dIdxNan = da.indexOf(0.0 / 0.0)
            val fHasZero = fa.contains(0.0f)
            val fIdxZero = fa.indexOf(0.0f)
            val fHasNan = fa.contains(0.0f / 0.0f)
            val fIdxNan = fa.indexOf(0.0f / 0.0f)
        """.trimIndent()
        val ieeeInterp = evalStdlib(ieeeCode)
        val st = ieeeInterp.symbolTable()
        assertEquals(true, (st.findPropertyByDeclaredName("dHasZero") as BooleanValue).value)
        assertEquals(0, (st.findPropertyByDeclaredName("dIdxZero") as IntValue).value)
        assertEquals(false, (st.findPropertyByDeclaredName("dHasNan") as BooleanValue).value)
        assertEquals(-1, (st.findPropertyByDeclaredName("dIdxNan") as IntValue).value)
        assertEquals(true, (st.findPropertyByDeclaredName("fHasZero") as BooleanValue).value)
        assertEquals(0, (st.findPropertyByDeclaredName("fIdxZero") as IntValue).value)
        assertEquals(false, (st.findPropertyByDeclaredName("fHasNan") as BooleanValue).value)
        assertEquals(-1, (st.findPropertyByDeclaredName("fIdxNan") as IntValue).value)

        // 5. Revoked RunHandle on array iterator
        val env = ExecutionEnvironment.sandboxed {
            install(AllStdLibModules(outputToConsoleFunction = {}))
        }
        val ast = Parser(Lexer("iter_rev.kt", "val it = intArrayOf(1, 2, 3).iterator()")).script()
        SemanticAnalyzer(ast, env).analyze()
        val interp = Interpreter(ast, env)
        interp.eval()
        val iterVal = interp.symbolTable().findPropertyByDeclaredName("it") as KotlinValueHolder<*>
        interp.revokeHandles()
        val revEx = assertFailsWith<ExecutionLimitException> {
            interp.withInvocation {
                (iterVal.value as Iterator<*>).hasNext()
            }
        }
        assertEquals(LimitKind.REVOKED_HANDLE, revEx.kind)
    }

    @Test
    fun h10bSafeOnEachWorksWhenRangeUpcastToIterableAny() {
        val code = """
            val seen = mutableListOf<String>()
            val r1: Iterable<Int> = 1..3
            r1.onEach { seen.add(it.toString()) }
            val r2 = ((4..5) as Iterable<Any>)
            r2.onEach { seen.add(it.toString()) }
            val r3: Iterable<Long> = 6L..7L
            r3.onEach { seen.add(it.toString()) }
            val out = seen.joinToString("-")
        """.trimIndent()
        val interp = evalStdlib(code)
        assertEquals("1-2-3-4-5-6-7", (interp.symbolTable().findPropertyByDeclaredName("out") as StringValue).value)
    }

    @Test
    fun l1ResultToStringPrechargesAllocationBeforeConcat() {
        val ex = assertFailsWith<ExecutionLimitException> {
            evalStdlib(
                """
                val sb = StringBuilder()
                var i = 0
                while (i < 500) {
                    sb.append("abcdefghij")
                    i++
                }
                val big = sb.toString()
                val res = Result.success(big)
                val s = res.toString()
                """.trimIndent(),
                SandboxPolicy.defaults().narrow {
                    allocationBytes = 24_000L
                    steps = 500_000L
                },
            )
        }
        assertEquals(LimitKind.ALLOCATION_BYTES, ex.kind)
        assertTrue(ex.message.orEmpty().isNotEmpty())
    }
}
