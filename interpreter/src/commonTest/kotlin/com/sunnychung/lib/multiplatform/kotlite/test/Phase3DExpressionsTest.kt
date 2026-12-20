package com.sunnychung.lib.multiplatform.kotlite.test

import com.sunnychung.lib.multiplatform.kotlite.Interpreter
import com.sunnychung.lib.multiplatform.kotlite.Parser
import com.sunnychung.lib.multiplatform.kotlite.SemanticAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.error.ParseException
import com.sunnychung.lib.multiplatform.kotlite.error.SemanticException
import com.sunnychung.lib.multiplatform.kotlite.lexer.Lexer
import com.sunnychung.lib.multiplatform.kotlite.model.BooleanValue
import com.sunnychung.lib.multiplatform.kotlite.model.ByteValue
import com.sunnychung.lib.multiplatform.kotlite.model.CharValue
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionParameter
import com.sunnychung.lib.multiplatform.kotlite.model.DelegatedValue
import com.sunnychung.lib.multiplatform.kotlite.model.DoubleValue
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.FloatValue
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionModifier
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.IteratorValue
import com.sunnychung.lib.multiplatform.kotlite.model.KotlinValueHolder
import com.sunnychung.lib.multiplatform.kotlite.model.LongValue
import com.sunnychung.lib.multiplatform.kotlite.model.ProvidedClassDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.RuntimeValue
import com.sunnychung.lib.multiplatform.kotlite.model.ShortValue
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import com.sunnychung.lib.multiplatform.kotlite.model.TypeParameter
import com.sunnychung.lib.multiplatform.kotlite.model.UIntValue
import com.sunnychung.lib.multiplatform.kotlite.model.ULongValue
import com.sunnychung.lib.multiplatform.kotlite.model.UnitValue
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Phase 3D · Expressions conformance, tooling (SideTableCollector + CheckedBodyExporter),
 * and counterexample tests across JVM and Wasm/d8.
 */
class Phase3DExpressionsTest {

    private fun evalScript(code: String, env: ExecutionEnvironment = ExecutionEnvironment.sandboxed()): Interpreter {
        val ast = Parser(Lexer("phase3d.kt", code)).script()
        SemanticAnalyzer(ast, env).analyze()
        return Interpreter(ast, env).also { it.eval() }
    }

    private fun assertSemanticFail(code: String, env: ExecutionEnvironment = ExecutionEnvironment.sandboxed(), expectedSubstring: String? = null) {
        val ex = assertFailsWith<SemanticException> {
            val ast = Parser(Lexer("phase3d_err.kt", code)).script()
            SemanticAnalyzer(ast, env).analyze()
        }
        if (expectedSubstring != null) {
            assertTrue(
                ex.message.orEmpty().contains(expectedSubstring, ignoreCase = true),
                "Expected SemanticException containing '$expectedSubstring', got: ${ex.message}",
            )
        }
    }

    private fun assertParseOrSemanticFail(code: String, env: ExecutionEnvironment = ExecutionEnvironment.sandboxed()) {
        val err = assertFailsWith<Throwable> {
            val ast = Parser(Lexer("phase3d_err.kt", code)).script()
            SemanticAnalyzer(ast, env).analyze()
        }
        assertTrue(
            err is ParseException || err is SemanticException,
            "Expected ParseException or SemanticException, got ${err::class.simpleName}: ${err.message}",
        )
    }

    /** Minimal array environment matching `:stdlib`'s Array / primitive / unsigned array runtime representations. */
    private fun envWithArrays(): ExecutionEnvironment = ExecutionEnvironment().apply {
        val pos = SourcePosition("TestArrays", 1, 1)
        fun mkClass(name: String, tps: List<TypeParameter> = emptyList()) = ProvidedClassDefinition(
            fullQualifiedName = name,
            typeParameters = tps,
            isInstanceCreationAllowed = false,
            primaryConstructorParameters = emptyList(),
            constructInstance = { _, _, _ -> throw UnsupportedOperationException() },
            position = pos,
        )
        val arrayCls = mkClass("Array", listOf(TypeParameter("T", null)))
        val intArrCls = mkClass("IntArray")
        val longArrCls = mkClass("LongArray")
        val dblArrCls = mkClass("DoubleArray")
        val fltArrCls = mkClass("FloatArray")
        val byteArrCls = mkClass("ByteArray")
        val shortArrCls = mkClass("ShortArray")
        val boolArrCls = mkClass("BooleanArray")
        val charArrCls = mkClass("CharArray")
        val uintArrCls = mkClass("UIntArray")
        val ulongArrCls = mkClass("ULongArray")
        listOf(
            arrayCls, intArrCls, longArrCls, dblArrCls, fltArrCls,
            byteArrCls, shortArrCls, boolArrCls, charArrCls, uintArrCls, ulongArrCls,
        ).forEach { registerClass(it) }

        registerFunction(
            CustomFunctionDefinition(
                position = pos,
                receiverType = null,
                functionName = "arrayOf",
                typeParameters = listOf(TypeParameter("T", null)),
                returnType = "Array<T>",
                parameterTypes = listOf(CustomFunctionParameter("elements", "T", modifiers = setOf("vararg"))),
                executable = { interp, _, args, typeArgs ->
                    @Suppress("UNCHECKED_CAST")
                    val elems = (args[0] as KotlinValueHolder<List<RuntimeValue>>).value
                    DelegatedValue(elems.toTypedArray(), arrayCls, listOf(typeArgs["T"]!!), interp.symbolTable())
                },
            ),
        )
        registerFunction(
            CustomFunctionDefinition(
                position = pos,
                receiverType = null,
                functionName = "intArrayOf",
                returnType = "IntArray",
                parameterTypes = listOf(CustomFunctionParameter("elements", "Int", modifiers = setOf("vararg"))),
                executable = { interp, _, args, _ ->
                    @Suppress("UNCHECKED_CAST")
                    val elems = (args[0] as KotlinValueHolder<List<RuntimeValue>>).value
                    DelegatedValue(IntArray(elems.size) { (elems[it] as IntValue).value }, intArrCls, emptyList(), interp.symbolTable())
                },
            ),
        )
        registerFunction(
            CustomFunctionDefinition(
                position = pos,
                receiverType = "IntArray",
                functionName = "get",
                returnType = "Int",
                parameterTypes = listOf(CustomFunctionParameter("index", "Int")),
                modifiers = setOf(FunctionModifier.operator),
                executable = { interp, receiver, args, _ ->
                    val arr = (receiver as KotlinValueHolder<*>).value as IntArray
                    IntValue(arr[(args[0] as IntValue).value], interp.symbolTable())
                },
            ),
        )
        registerFunction(
            CustomFunctionDefinition(
                position = pos,
                receiverType = "IntArray",
                functionName = "set",
                returnType = "Unit",
                parameterTypes = listOf(CustomFunctionParameter("index", "Int"), CustomFunctionParameter("value", "Int")),
                modifiers = setOf(FunctionModifier.operator),
                executable = { _, receiver, args, _ ->
                    val arr = (receiver as KotlinValueHolder<*>).value as IntArray
                    arr[(args[0] as IntValue).value] = (args[1] as IntValue).value
                    UnitValue
                },
            ),
        )
        registerFunction(
            CustomFunctionDefinition(
                position = pos,
                receiverType = null,
                functionName = "longArrayOf",
                returnType = "LongArray",
                parameterTypes = listOf(CustomFunctionParameter("elements", "Long", modifiers = setOf("vararg"))),
                executable = { interp, _, args, _ ->
                    @Suppress("UNCHECKED_CAST")
                    val elems = (args[0] as KotlinValueHolder<List<RuntimeValue>>).value
                    DelegatedValue(LongArray(elems.size) { (elems[it] as LongValue).value }, longArrCls, emptyList(), interp.symbolTable())
                },
            ),
        )
        registerFunction(
            CustomFunctionDefinition(
                position = pos,
                receiverType = null,
                functionName = "doubleArrayOf",
                returnType = "DoubleArray",
                parameterTypes = listOf(CustomFunctionParameter("elements", "Double", modifiers = setOf("vararg"))),
                executable = { interp, _, args, _ ->
                    @Suppress("UNCHECKED_CAST")
                    val elems = (args[0] as KotlinValueHolder<List<RuntimeValue>>).value
                    DelegatedValue(DoubleArray(elems.size) { (elems[it] as DoubleValue).value }, dblArrCls, emptyList(), interp.symbolTable())
                },
            ),
        )
        registerFunction(
            CustomFunctionDefinition(
                position = pos,
                receiverType = null,
                functionName = "floatArrayOf",
                returnType = "FloatArray",
                parameterTypes = listOf(CustomFunctionParameter("elements", "Float", modifiers = setOf("vararg"))),
                executable = { interp, _, args, _ ->
                    @Suppress("UNCHECKED_CAST")
                    val elems = (args[0] as KotlinValueHolder<List<RuntimeValue>>).value
                    DelegatedValue(FloatArray(elems.size) { (elems[it] as FloatValue).value }, fltArrCls, emptyList(), interp.symbolTable())
                },
            ),
        )
        registerFunction(
            CustomFunctionDefinition(
                position = pos,
                receiverType = null,
                functionName = "byteArrayOf",
                returnType = "ByteArray",
                parameterTypes = listOf(CustomFunctionParameter("elements", "Byte", modifiers = setOf("vararg"))),
                executable = { interp, _, args, _ ->
                    @Suppress("UNCHECKED_CAST")
                    val elems = (args[0] as KotlinValueHolder<List<RuntimeValue>>).value
                    DelegatedValue(ByteArray(elems.size) { (elems[it] as ByteValue).value }, byteArrCls, emptyList(), interp.symbolTable())
                },
            ),
        )
        registerFunction(
            CustomFunctionDefinition(
                position = pos,
                receiverType = null,
                functionName = "shortArrayOf",
                returnType = "ShortArray",
                parameterTypes = listOf(CustomFunctionParameter("elements", "Short", modifiers = setOf("vararg"))),
                executable = { interp, _, args, _ ->
                    @Suppress("UNCHECKED_CAST")
                    val elems = (args[0] as KotlinValueHolder<List<RuntimeValue>>).value
                    DelegatedValue(ShortArray(elems.size) { (elems[it] as ShortValue).value }, shortArrCls, emptyList(), interp.symbolTable())
                },
            ),
        )
        registerFunction(
            CustomFunctionDefinition(
                position = pos,
                receiverType = null,
                functionName = "booleanArrayOf",
                returnType = "BooleanArray",
                parameterTypes = listOf(CustomFunctionParameter("elements", "Boolean", modifiers = setOf("vararg"))),
                executable = { interp, _, args, _ ->
                    @Suppress("UNCHECKED_CAST")
                    val elems = (args[0] as KotlinValueHolder<List<RuntimeValue>>).value
                    DelegatedValue(BooleanArray(elems.size) { (elems[it] as BooleanValue).value }, boolArrCls, emptyList(), interp.symbolTable())
                },
            ),
        )
        registerFunction(
            CustomFunctionDefinition(
                position = pos,
                receiverType = null,
                functionName = "charArrayOf",
                returnType = "CharArray",
                parameterTypes = listOf(CustomFunctionParameter("elements", "Char", modifiers = setOf("vararg"))),
                executable = { interp, _, args, _ ->
                    @Suppress("UNCHECKED_CAST")
                    val elems = (args[0] as KotlinValueHolder<List<RuntimeValue>>).value
                    DelegatedValue(CharArray(elems.size) { (elems[it] as CharValue).value }, charArrCls, emptyList(), interp.symbolTable())
                },
            ),
        )
        // Unsigned array storage wrapper mimicking :stdlib's UIntArrayStorage / ULongArrayStorage (tested via `iterator()`)
        class TestUIntStorage(val data: IntArray)
        class TestULongStorage(val data: LongArray)
        registerFunction(
            CustomFunctionDefinition(
                position = pos,
                receiverType = null,
                functionName = "uintArrayOf",
                returnType = "UIntArray",
                parameterTypes = listOf(CustomFunctionParameter("elements", "UInt", modifiers = setOf("vararg"))),
                executable = { interp, _, args, _ ->
                    @Suppress("UNCHECKED_CAST")
                    val elems = (args[0] as KotlinValueHolder<List<RuntimeValue>>).value
                    DelegatedValue(TestUIntStorage(IntArray(elems.size) { (elems[it] as UIntValue).value.toInt() }), uintArrCls, emptyList(), interp.symbolTable())
                },
            ),
        )
        registerFunction(
            CustomFunctionDefinition(
                position = pos,
                receiverType = "UIntArray",
                functionName = "iterator",
                returnType = "Iterator<UInt>",
                parameterTypes = emptyList(),
                modifiers = setOf(FunctionModifier.operator),
                executable = { interp, receiver, _, _ ->
                    val data = ((receiver as KotlinValueHolder<*>).value as TestUIntStorage).data
                    val st = interp.symbolTable()
                    val iter = object : Iterator<RuntimeValue> {
                        var i = 0
                        override fun hasNext(): Boolean = i < data.size
                        override fun next(): RuntimeValue = UIntValue(data[i++].toUInt(), st)
                    }
                    IteratorValue(iter, st.UIntType, st)
                },
            ),
        )
        registerFunction(
            CustomFunctionDefinition(
                position = pos,
                receiverType = null,
                functionName = "ulongArrayOf",
                returnType = "ULongArray",
                parameterTypes = listOf(CustomFunctionParameter("elements", "ULong", modifiers = setOf("vararg"))),
                executable = { interp, _, args, _ ->
                    @Suppress("UNCHECKED_CAST")
                    val elems = (args[0] as KotlinValueHolder<List<RuntimeValue>>).value
                    DelegatedValue(TestULongStorage(LongArray(elems.size) { (elems[it] as ULongValue).value.toLong() }), ulongArrCls, emptyList(), interp.symbolTable())
                },
            ),
        )
        registerFunction(
            CustomFunctionDefinition(
                position = pos,
                receiverType = "ULongArray",
                functionName = "iterator",
                returnType = "Iterator<ULong>",
                parameterTypes = emptyList(),
                modifiers = setOf(FunctionModifier.operator),
                executable = { interp, receiver, _, _ ->
                    val data = ((receiver as KotlinValueHolder<*>).value as TestULongStorage).data
                    val st = interp.symbolTable()
                    val iter = object : Iterator<RuntimeValue> {
                        var i = 0
                        override fun hasNext(): Boolean = i < data.size
                        override fun next(): RuntimeValue = ULongValue(data[i++].toULong(), st)
                    }
                    IteratorValue(iter, st.ULongType, st)
                },
            ),
        )
    }

    // =========================================================================
    // 1. Implicit lambda labels & trailing lambda label fix
    // =========================================================================

    @Test
    fun implicitAndExplicitTrailingLambdaLabels() {
        val code = """
            fun each(n: Int, action: (Int) -> Unit) {
                var i = 1
                while (i <= n) {
                    action(i)
                    i += 1
                }
            }

            fun mapSum(n: Int, transform: (Int) -> Int): Int {
                var sum = 0
                var i = 1
                while (i <= n) {
                    sum += transform(i)
                    i += 1
                }
                return sum
            }

            fun runOnce(block: () -> Int): Int = block()

            // Implicit label `return@each`
            var sumSkipping3 = 0
            each(5) { x ->
                if (x == 3) return@each
                sumSkipping3 += x
            }

            // Implicit label with value `return@mapSum expr`
            val mapped = mapSum(4) { x ->
                if (x == 2) return@mapSum 100
                x
            }

            // Explicit trailing lambda label `myLoop@{ ... }`
            val explicitTrailing = runOnce myLoop@{
                return@myLoop 42
            }

            // Explicit standalone lambda label
            val calc: (Int) -> Int = calc@{ x ->
                if (x < 0) return@calc 0
                x * 3
            }
            val standaloneRes = calc(-5) + calc(7)
        """.trimIndent()

        val env = ExecutionEnvironment.sandboxed()
        assertTrue(KotlFrontendV1.exportScriptGraph(SourceUnit("lambda_labels.kt", code), env).programView.declarations.isNotEmpty())

        val st = evalScript(code, env).callStack.currentSymbolTable()
        assertEquals(12, (st.findPropertyByDeclaredName("sumSkipping3") as IntValue).value) // 1+2+4+5
        assertEquals(108, (st.findPropertyByDeclaredName("mapped") as IntValue).value) // 1+100+3+4
        assertEquals(42, (st.findPropertyByDeclaredName("explicitTrailing") as IntValue).value)
        assertEquals(21, (st.findPropertyByDeclaredName("standaloneRes") as IntValue).value)
    }

    @Test
    fun lambdaLabelCounterexamplesRejected() {
        // Bare non-local `return` inside non-inline lambda returning value
        assertSemanticFail(
            """
                fun runIt(f: () -> Unit) { f() }
                fun outer(): Int {
                    runIt { return 1 }
                    return 2
                }
            """.trimIndent(),
        )
        // Bare `return` inside non-inline lambda in Unit function
        assertSemanticFail(
            """
                fun runIt(f: () -> Unit) { f() }
                fun outer() {
                    runIt { return }
                }
            """.trimIndent(),
        )
        // Mismatched implicit/explicit label
        assertSemanticFail(
            """
                fun runIt(f: () -> Unit) { f() }
                val u = runIt { return@wrong }
            """.trimIndent(),
        )
        // Jumping to outer lambda label from inner lambda
        assertSemanticFail(
            """
                fun runIt(f: () -> Unit) { f() }
                val u = runIt outer@{
                    runIt {
                        return@outer
                    }
                }
            """.trimIndent(),
        )
    }

    // =========================================================================
    // 2. Labelled loops (`label@ while/do/for`, `break@label`, `continue@label`)
    // =========================================================================

    @Test
    fun labelledForWhileDoWhileBreakAndContinue() {
        val code = """
            fun list(vararg values: Int): List<Int> = values
            var forTrace = ""
            outer@ for (i in list(1, 2, 3)) {
                for (j in list(1, 2, 3)) {
                    if (i == 2 && j == 2) continue@outer
                    if (i == 3 && j == 2) break@outer
                    forTrace += "${'$'}i${'$'}j,"
                }
            }

            var whileSum = 0
            var wi = 0
            wOuter@ while (wi < 4) {
                wi += 1
                var wj = 0
                wInner@ while (wj < 4) {
                    wj += 1
                    if (wj == 2) continue@wInner
                    if (wi == 3 && wj == 3) break@wOuter
                    whileSum += wi * 10 + wj
                }
            }

            var doCount = 0
            var di = 0
            dOuter@ do {
                di += 1
                var dj = 0
                do {
                    dj += 1
                    if (di == 2 && dj == 2) continue@dOuter
                    if (di == 3 && dj == 2) break@dOuter
                    doCount += 1
                } while (dj < 3)
            } while (di < 4)
        """.trimIndent()

        val env = ExecutionEnvironment.sandboxed()
        val view = KotlFrontendV1.checkScript(SourceUnit("labelled_loops.kt", code), env)
        assertTrue("syntax.labels" in view.requirements.features, "Expected syntax.labels feature")
        assertTrue(KotlFrontendV1.exportScriptGraph(SourceUnit("labelled_loops.kt", code), env).programView.declarations.isNotEmpty())

        val st = evalScript(code, env).callStack.currentSymbolTable()
        // i=1: 11,12,13; i=2: 21 (continue@outer at j=2); i=3: 31 (break@outer at j=2)
        assertEquals("11,12,13,21,31,", (st.findPropertyByDeclaredName("forTrace") as StringValue).value)
        // wi=1: 11+13+14=38; wi=2: 21+23+24=68; wi=3: 31 (break@wOuter at wj=3) -> 38+68+31=137
        assertEquals(137, (st.findPropertyByDeclaredName("whileSum") as IntValue).value)
        // di=1: 3; di=2: 1 (continue@dOuter at dj=2); di=3: 1 (break@dOuter at dj=2) -> 5
        assertEquals(5, (st.findPropertyByDeclaredName("doCount") as IntValue).value)
    }

    @Test
    fun labelledLoopCounterexamplesRejected() {
        // Unknown label on break / continue
        assertSemanticFail("while (true) { break@missing }")
        assertSemanticFail("while (true) { continue@missing }")
        // Crossing lambda boundary with break@outer / continue@outer
        assertSemanticFail(
            """
                fun list(vararg values: Int): List<Int> = values
                fun runIt(f: () -> Unit) { f() }
                outer@ for (i in list(1, 2, 3)) {
                    runIt { break@outer }
                }
            """.trimIndent(),
        )
        assertSemanticFail(
            """
                fun runIt(f: () -> Unit) { f() }
                outer@ while (true) {
                    runIt { continue@outer }
                }
            """.trimIndent(),
        )
        // Unlabelled break inside a lambda inside a loop
        assertSemanticFail(
            """
                fun list(vararg values: Int): List<Int> = values
                fun runIt(f: () -> Unit) { f() }
                for (i in list(1, 2, 3)) {
                    runIt { break }
                }
            """.trimIndent(),
        )
    }

    // =========================================================================
    // 3. operator fun invoke, operator fun inc, operator fun dec
    // =========================================================================

    @Test
    fun operatorFunInvokeMemberExtensionCompanionAndChained() {
        val code = """
            class Adder(val base: Int) {
                operator fun invoke(x: Int): Int = base + x
                operator fun invoke(x: Int, y: Int): Int = base + x + y
            }

            class Holder(val adder: Adder)

            class Multiplier(val k: Int)
            operator fun Multiplier.invoke(x: Int): Int = k * x

            class Factory {
                companion object {
                    operator fun invoke(n: Int): Adder = Adder(n * 10)
                }
            }

            fun makeAdder(b: Int): Adder = Adder(b)

            val a = Adder(5)
            val r1 = a(3)
            val r2 = a(3, 4)
            val h = Holder(Adder(20))
            val r3 = h.adder(7)
            val r4 = makeAdder(100)(23)
            val m = Multiplier(6)
            val r5 = m(7)
            val r6 = Factory(4)(2) // Factory.invoke(4) -> Adder(40) -> invoke(2) -> 42
        """.trimIndent()

        val env = ExecutionEnvironment.sandboxed()
        val view = KotlFrontendV1.checkScript(SourceUnit("op_invoke.kt", code), env)
        assertTrue("calls.operator-invoke" in view.requirements.features, "Expected calls.operator-invoke feature")
        assertTrue(KotlFrontendV1.exportScriptGraph(SourceUnit("op_invoke.kt", code), env).programView.declarations.isNotEmpty())

        val st = evalScript(code, env).callStack.currentSymbolTable()
        assertEquals(8, (st.findPropertyByDeclaredName("r1") as IntValue).value)
        assertEquals(12, (st.findPropertyByDeclaredName("r2") as IntValue).value)
        assertEquals(27, (st.findPropertyByDeclaredName("r3") as IntValue).value)
        assertEquals(123, (st.findPropertyByDeclaredName("r4") as IntValue).value)
        assertEquals(42, (st.findPropertyByDeclaredName("r5") as IntValue).value)
        assertEquals(42, (st.findPropertyByDeclaredName("r6") as IntValue).value)
    }

    @Test
    fun operatorFunIncAndDecPrePostMemberExtensionAndIndexed() {
        val code = """
            open class Step(val v: Int) {
                operator fun inc(): Step = Step(v + 2)
                operator fun dec(): Step = Step(v - 2)
            }

            class Tag(val n: Int)
            operator fun Tag.inc(): Tag = Tag(n + 10)
            operator fun Tag.dec(): Tag = Tag(n - 10)

            class StepBox(var item: Step) {
                operator fun get(i: Int): Step = item
                operator fun set(i: Int, s: Step) { item = s }
            }

            var s = Step(10)
            val postIncOld = (s++).v
            val postIncNew = s.v
            val preIncNew = (++s).v
            val postDecOld = (s--).v
            val preDecNew = (--s).v

            var t = Tag(5)
            val tPre = (++t).n
            val tPost = (t--).n
            val tFinal = t.n

            val box = StepBox(Step(100))
            val propPre = (++box.item).v
            val idxPost = (box[0]++).v
            val idxFinal = box.item.v
        """.trimIndent()

        val st = evalScript(code).callStack.currentSymbolTable()
        assertEquals(10, (st.findPropertyByDeclaredName("postIncOld") as IntValue).value)
        assertEquals(12, (st.findPropertyByDeclaredName("postIncNew") as IntValue).value)
        assertEquals(14, (st.findPropertyByDeclaredName("preIncNew") as IntValue).value)
        assertEquals(14, (st.findPropertyByDeclaredName("postDecOld") as IntValue).value)
        assertEquals(10, (st.findPropertyByDeclaredName("preDecNew") as IntValue).value)
        assertEquals(15, (st.findPropertyByDeclaredName("tPre") as IntValue).value)
        assertEquals(15, (st.findPropertyByDeclaredName("tPost") as IntValue).value)
        assertEquals(5, (st.findPropertyByDeclaredName("tFinal") as IntValue).value)
        assertEquals(102, (st.findPropertyByDeclaredName("propPre") as IntValue).value)
        assertEquals(102, (st.findPropertyByDeclaredName("idxPost") as IntValue).value)
        assertEquals(104, (st.findPropertyByDeclaredName("idxFinal") as IntValue).value)
    }

    @Test
    fun operatorInvokeIncDecCounterexamplesRejected() {
        // Missing `operator` modifier on invoke
        assertSemanticFail(
            """
                class C { fun invoke(x: Int): Int = x }
                val y = C()(1)
            """.trimIndent(),
        )
        // `inc` with incompatible return type
        assertSemanticFail(
            """
                class Bad { operator fun inc(): String = "no" }
                var b = Bad()
                val x = ++b
            """.trimIndent(),
        )
        // `inc` with parameters
        assertSemanticFail(
            """
                class Bad { operator fun inc(step: Int): Bad = this }
                var b = Bad()
                val x = ++b
            """.trimIndent(),
        )
        // `++` on immutable val
        assertSemanticFail(
            """
                class Step(val v: Int) { operator fun inc(): Step = Step(v + 1) }
                val s = Step(1)
                val x = ++s
            """.trimIndent(),
        )
    }

    // =========================================================================
    // 4. Spread operator `*`
    // =========================================================================

    @Test
    fun spreadOperatorOnGenericPrimitiveAndUnsignedArrays() {
        val env = envWithArrays()
        val code = """
            fun sumInt(vararg xs: Int): Int {
                var acc = 0
                for (x in xs) acc = acc * 10 + x
                return acc
            }
            fun sumLong(vararg xs: Long): Long {
                var acc = 0L
                for (x in xs) acc += x
                return acc
            }
            fun sumDouble(vararg xs: Double): Double {
                var acc = 0.0
                for (x in xs) acc += x
                return acc
            }
            fun sumFloat(vararg xs: Float): Float {
                var acc = 0.0f
                for (x in xs) acc += x
                return acc
            }
            fun countBytes(vararg xs: Byte): Int {
                var c = 0
                for (x in xs) c += x
                return c
            }
            fun countShorts(vararg xs: Short): Int {
                var c = 0
                for (x in xs) c += x
                return c
            }
            fun countTrue(vararg xs: Boolean): Int {
                var c = 0
                for (x in xs) if (x) c += 1
                return c
            }
            fun joinChars(vararg xs: Char): String {
                var s = ""
                for (x in xs) s += x
                return s
            }
            fun sumUInt(vararg xs: UInt): UInt {
                var acc = 0u
                for (x in xs) acc += x
                return acc
            }
            fun sumULong(vararg xs: ULong): ULong {
                var acc = 0uL
                for (x in xs) acc += x
                return acc
            }
            fun <T> joinGeneric(vararg xs: T): String {
                var s = ""
                for (x in xs) s += "${'$'}x,"
                return s
            }

            val a = intArrayOf(2, 3)
            val b = intArrayOf(5, 6)
            val emptyI = intArrayOf()
            val rMixed = sumInt(1, *a, 4, *b, *emptyI, 7)
            val rLong = sumLong(*longArrayOf(10L, 20L), 30L)
            val rDbl = sumDouble(*doubleArrayOf(1.5, 2.5))
            val rFlt = sumFloat(*floatArrayOf(1.5f, 3.5f))
            val b1: Byte = 1
            val b2: Byte = 2
            val b3: Byte = 3
            val s1: Short = 10
            val s2: Short = 20
            val rByte = countBytes(*byteArrayOf(b1, b2, b3))
            val rShort = countShorts(*shortArrayOf(s1, s2))
            val rBool = countTrue(*booleanArrayOf(true, false, true), true)
            val rChar = joinChars('a', *charArrayOf('b', 'c'), 'd')
            val rUInt = sumUInt(1u, *uintArrayOf(2u, 3u), 4u)
            val rULong = sumULong(*ulongArrayOf(10uL, 20uL), 12uL)
            val strArr = arrayOf("x", "y")
            val rGen = joinGeneric("w", *strArr, "z")
        """.trimIndent()

        val view = KotlFrontendV1.checkScript(SourceUnit("spread.kt", code), env)
        assertTrue("syntax.spread" in view.requirements.features, "Expected syntax.spread feature")
        assertTrue(KotlFrontendV1.exportScriptGraph(SourceUnit("spread.kt", code), env).programView.declarations.isNotEmpty())

        val st = evalScript(code, env).callStack.currentSymbolTable()
        assertEquals(1234567, (st.findPropertyByDeclaredName("rMixed") as IntValue).value)
        assertEquals(60L, (st.findPropertyByDeclaredName("rLong") as LongValue).value)
        assertEquals(4.0, (st.findPropertyByDeclaredName("rDbl") as DoubleValue).value)
        assertEquals(5.0f, (st.findPropertyByDeclaredName("rFlt") as FloatValue).value)
        assertEquals(6, (st.findPropertyByDeclaredName("rByte") as IntValue).value)
        assertEquals(30, (st.findPropertyByDeclaredName("rShort") as IntValue).value)
        assertEquals(3, (st.findPropertyByDeclaredName("rBool") as IntValue).value)
        assertEquals("abcd", (st.findPropertyByDeclaredName("rChar") as StringValue).value)
        assertEquals(10u, (st.findPropertyByDeclaredName("rUInt") as UIntValue).value)
        assertEquals(42uL, (st.findPropertyByDeclaredName("rULong") as ULongValue).value)
        assertEquals("w,x,y,z,", (st.findPropertyByDeclaredName("rGen") as StringValue).value)
    }

    @Test
    fun spreadOperatorCounterexamplesRejected() {
        val env = envWithArrays()
        // Spread on non-vararg parameter
        assertSemanticFail("fun f(x: Int) {}\nval a = intArrayOf(1)\nf(*a)", env)
        // Spread on non-array (Int)
        assertSemanticFail("fun f(vararg xs: Int) {}\nf(*1)", env)
        // Spread on nullable array
        assertSemanticFail("fun f(vararg xs: Int) {}\nval a: IntArray? = intArrayOf(1)\nf(*a)", env)
        // Spread with mismatched element type
        assertSemanticFail("fun f(vararg xs: Int) {}\nval a = arrayOf(\"hi\")\nf(*a)", env)
    }

    // =========================================================================
    // 5. Callable references (bound `expr::name`, constructor `::MyClass`, overloaded `::fn`)
    // =========================================================================

    @Test
    fun callableReferencesBoundSingleEvalConstructorAndOverloadDisambiguation() {
        val code = """
            var evalCount = 0
            class Counter(var value: Int) {
                fun add(d: Int): Int {
                    value += d
                    return value
                }
                fun fmt(x: Int): String = "i:${'$'}x:${'$'}value"
                fun fmt(s: String): String = "s:${'$'}s:${'$'}value"
            }

            fun getCounter(): Counter {
                evalCount += 1
                return Counter(10)
            }

            class Point(val x: Int, val y: Int)
            typealias Pt = Point
            class Box<T>(val item: T)

            fun over(x: Int): String = "int:${'$'}x"
            fun over(s: String): String = "str:${'$'}s"
            fun over(a: Int, b: Int): String = "pair:${'$'}a+${'$'}b"

            typealias IntToStr = (Int) -> String
            fun applyInt(f: (Int) -> String): String = f(9)
            fun pickOver(): (String) -> String = ::over

            // Bound method reference: getCounter() MUST be evaluated EXACTLY ONCE!
            val boundAdd: (Int) -> Int = getCounter()::add
            val evalAfterCreate = evalCount
            val b1 = boundAdd(5)   // 15
            val b2 = boundAdd(7)   // 22
            val evalAfterCalls = evalCount

            // Bound property reference: getCounter() MUST be evaluated EXACTLY ONCE!
            val cRef = Counter(100)
            var propFetchCount = 0
            fun getCRef(): Counter {
                propFetchCount += 1
                return cRef
            }
            val boundProp: () -> Int = getCRef()::value
            val p1 = boundProp()
            cRef.value = 250
            val p2 = boundProp()
            val propFetches = propFetchCount

            // Constructor references (direct, typealias, generic)
            val mkPoint = ::Point
            val pt1 = mkPoint(3, 4)
            val mkPtAlias = ::Pt
            val pt2 = mkPtAlias(5, 6)
            val mkIntBox: (Int) -> Box<Int> = ::Box
            val bx = mkIntBox(88)

            // Overloaded top-level, typealias-typed, parameter-typed, return-typed, bound & unbound member refs
            val fInt: IntToStr = ::over
            val fPair: (Int, Int) -> String = ::over
            val fStr = pickOver()
            val cObj = Counter(1)
            val boundOverInt: (Int) -> String = cObj::fmt
            val boundOverStr: (String) -> String = cObj::fmt
            val unboundOverInt: (Counter, Int) -> String = Counter::fmt
            val unboundOverStr: (Counter, String) -> String = Counter::fmt

            val outOver = fInt(1) + "|" + fStr("a") + "|" + fPair(2, 3) + "|" + applyInt(::over)
            val outMemberOver = boundOverInt(4) + "|" + boundOverStr("z") + "|" + unboundOverInt(cObj, 5) + "|" + unboundOverStr(cObj, "q")
            val ptSum = pt1.x + pt1.y + pt2.x + pt2.y + bx.item
        """.trimIndent()

        val env = ExecutionEnvironment.sandboxed()
        assertTrue(KotlFrontendV1.exportScriptGraph(SourceUnit("callable_refs.kt", code), env).programView.declarations.isNotEmpty())

        val st = evalScript(code, env).callStack.currentSymbolTable()
        assertEquals(1, (st.findPropertyByDeclaredName("evalAfterCreate") as IntValue).value)
        assertEquals(1, (st.findPropertyByDeclaredName("evalAfterCalls") as IntValue).value)
        assertEquals(15, (st.findPropertyByDeclaredName("b1") as IntValue).value)
        assertEquals(22, (st.findPropertyByDeclaredName("b2") as IntValue).value)
        assertEquals(100, (st.findPropertyByDeclaredName("p1") as IntValue).value)
        assertEquals(250, (st.findPropertyByDeclaredName("p2") as IntValue).value)
        assertEquals(1, (st.findPropertyByDeclaredName("propFetches") as IntValue).value)
        assertEquals(106, (st.findPropertyByDeclaredName("ptSum") as IntValue).value)
        assertEquals("int:1|str:a|pair:2+3|int:9", (st.findPropertyByDeclaredName("outOver") as StringValue).value)
        assertEquals("i:4:1|s:z:1|i:5:1|s:q:1", (st.findPropertyByDeclaredName("outMemberOver") as StringValue).value)
    }

    @Test
    fun callableReferenceCounterexamplesRejected() {
        // Overloaded function ref without expected type is ambiguous
        assertSemanticFail(
            """
                fun f(x: Int): Int = x
                fun f(s: String): String = s
                val g = ::f
            """.trimIndent(),
        )
        // Overloaded function ref with non-matching expected type
        assertSemanticFail(
            """
                fun f(x: Int): Int = x
                fun f(s: String): String = s
                val g: (Boolean) -> Int = ::f
            """.trimIndent(),
        )
        // Abstract class / interface constructor reference forbidden
        assertSemanticFail("abstract class Base\nval c = ::Base")
        assertSemanticFail("interface I\nval c = ::I")
    }

    // =========================================================================
    // 6. Single evaluation of side-effecting receivers & indices on compound updates
    // =========================================================================

    @Test
    fun singleEvaluationLeftToRightOnIndexAndPropertyUpdates() {
        val env = envWithArrays()
        val code = """
            var log = ""
            val arr = intArrayOf(10, 20, 30)

            fun getArr(): IntArray {
                log += "A"
                return arr
            }
            fun nextIdx(i: Int): Int {
                log += "I${'$'}i"
                return i
            }
            fun getVal(v: Int): Int {
                log += "V${'$'}v"
                return v
            }

            // 1. Simple index assignment: getArr()[nextIdx(0)] = getVal(100)
            getArr()[nextIdx(0)] = getVal(100)
            val trace1 = log
            log = ""

            // 2. Compound index assignment: getArr()[nextIdx(1)] += getVal(5)
            getArr()[nextIdx(1)] += getVal(5)
            val trace2 = log
            log = ""

            // 3. Post-increment index: getArr()[nextIdx(2)]++
            val oldIdx2 = getArr()[nextIdx(2)]++
            val trace3 = log
            log = ""

            // 4. Pre-decrement index: --getArr()[nextIdx(2)]
            val newIdx2 = --getArr()[nextIdx(2)]
            val trace4 = log
            log = ""

            // 5. Property updates on side-effecting receiver
            class Box(var prop: Int)
            val box = Box(50)
            fun getObj(): Box {
                log += "O"
                return box
            }

            getObj().prop = getVal(60)
            val trace5 = log
            log = ""

            getObj().prop += getVal(7)
            val trace6 = log
            log = ""

            val oldProp = getObj().prop++
            val trace7 = log
            log = ""

            val newProp = ++getObj().prop
            val trace8 = log
            log = ""

            // 6. Custom indexed class with operator fun plusAssign
            class Bag(var total: Int) {
                operator fun plusAssign(d: Int) { total += d }
            }
            class Bags(val b: Bag) {
                operator fun get(i: Int): Bag = b
                operator fun set(i: Int, v: Bag) {}
            }
            val bags = Bags(Bag(5))
            fun getBags(): Bags {
                log += "B"
                return bags
            }
            getBags()[nextIdx(0)] += getVal(9)
            val trace9 = log

            val a0 = arr[0]
            val a1 = arr[1]
            val a2 = arr[2]
            val finalProp = box.prop
            val bagTotal = bags.b.total
        """.trimIndent()

        val st = evalScript(code, env).callStack.currentSymbolTable()
        assertEquals("AI0V100", (st.findPropertyByDeclaredName("trace1") as StringValue).value)
        assertEquals("AI1V5", (st.findPropertyByDeclaredName("trace2") as StringValue).value)
        assertEquals("AI2", (st.findPropertyByDeclaredName("trace3") as StringValue).value)
        assertEquals("AI2", (st.findPropertyByDeclaredName("trace4") as StringValue).value)
        assertEquals("OV60", (st.findPropertyByDeclaredName("trace5") as StringValue).value)
        assertEquals("OV7", (st.findPropertyByDeclaredName("trace6") as StringValue).value)
        assertEquals("O", (st.findPropertyByDeclaredName("trace7") as StringValue).value)
        assertEquals("O", (st.findPropertyByDeclaredName("trace8") as StringValue).value)
        assertEquals("BI0V9", (st.findPropertyByDeclaredName("trace9") as StringValue).value)

        assertEquals(100, (st.findPropertyByDeclaredName("a0") as IntValue).value)
        assertEquals(25, (st.findPropertyByDeclaredName("a1") as IntValue).value)
        assertEquals(30, (st.findPropertyByDeclaredName("oldIdx2") as IntValue).value)
        assertEquals(30, (st.findPropertyByDeclaredName("newIdx2") as IntValue).value)
        assertEquals(30, (st.findPropertyByDeclaredName("a2") as IntValue).value)
        assertEquals(67, (st.findPropertyByDeclaredName("oldProp") as IntValue).value)
        assertEquals(69, (st.findPropertyByDeclaredName("newProp") as IntValue).value)
        assertEquals(69, (st.findPropertyByDeclaredName("finalProp") as IntValue).value)
        assertEquals(14, (st.findPropertyByDeclaredName("bagTotal") as IntValue).value)
    }
}
