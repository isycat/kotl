package com.sunnychung.lib.multiplatform.kotlite.test

import com.sunnychung.lib.multiplatform.kotlite.Interpreter
import com.sunnychung.lib.multiplatform.kotlite.Parser
import com.sunnychung.lib.multiplatform.kotlite.SemanticAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.error.ExecutionLimitException
import com.sunnychung.lib.multiplatform.kotlite.error.LimitKind
import com.sunnychung.lib.multiplatform.kotlite.error.SemanticException
import com.sunnychung.lib.multiplatform.kotlite.lexer.Lexer
import com.sunnychung.lib.multiplatform.kotlite.model.BooleanValue
import com.sunnychung.lib.multiplatform.kotlite.model.DoubleValue
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.GlobalProperty
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.LongValue
import com.sunnychung.lib.multiplatform.kotlite.model.SandboxPolicy
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedDoWhileV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedForV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedWhileV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InterpreterOptimizationRegressionTest {

    private fun evalScript(code: String, env: ExecutionEnvironment = ExecutionEnvironment()): Interpreter {
        val ast = Parser(Lexer("opt_test.kt", code)).script()
        SemanticAnalyzer(ast, env).analyze()
        return Interpreter(ast, env).also { it.eval() }
    }

    @Test
    fun checkedBodyExporterPreservesLoopLabels() {
        val code = """
            fun <T> listOf(vararg xs: T): List<T> = xs
            fun loops(): Int {
                var sum = 0
                outer@ while (sum < 3) {
                    sum++
                    break@outer
                }
                doLoop@ do {
                    sum++
                    break@doLoop
                } while (sum < 10)
                forLoop@ for (i in listOf(1, 2, 3, 4)) {
                    if (i == 2) continue@forLoop
                    sum += i
                }
                while (false) { }
                return sum
            }
            val res = loops()
        """.trimIndent()

        val graph = KotlFrontendV1.exportScriptGraph(SourceUnit("labels.kt", code), ExecutionEnvironment.sandboxed())
        val loopsFn = graph.functions.single { it.name == "loops" }
        val stmts = loopsFn.body!!.statements
        val whileStmts = stmts.filterIsInstance<CheckedWhileV1>()
        val doWhileStmts = stmts.filterIsInstance<CheckedDoWhileV1>()
        val forStmts = stmts.filterIsInstance<CheckedForV1>()

        assertEquals(2, whileStmts.size)
        assertEquals("outer", whileStmts[0].label)
        assertNull(whileStmts[1].label)
        assertEquals(1, doWhileStmts.size)
        assertEquals("doLoop", doWhileStmts[0].label)
        assertEquals(1, forStmts.size)
        assertEquals("forLoop", forStmts[0].label)

        val interp = evalScript(code)
        assertEquals(10, (interp.callStack.currentSymbolTable().findPropertyByDeclaredName("res") as IntValue).value)
    }

    @Test
    fun checkedBodyExporterExpandsTypeAliasesAndRespectsTypeParameterShadowing() {
        val code = """
            class Box<V>(val value: V)
            typealias Score = Int
            typealias Points = Score
            typealias MaybePoints = Points?
            typealias ScoreBox = Box<Score>
            typealias PairBox<A> = Box<A>
            typealias Reducer = (Score, Score) -> Points
            typealias T = String

            fun addScores(a: Score, b: Points, opt: MaybePoints, box: ScoreBox, gen: PairBox<MaybePoints>, fn: Reducer): Score {
                return fn(a, b) + (opt ?: 0) + box.value + (gen.value ?: 0)
            }

            fun <T> identity(x: T): T = x
        """.trimIndent()

        val graph = KotlFrontendV1.exportScriptGraph(SourceUnit("aliases.kt", code), ExecutionEnvironment.sandboxed())
        val addFn = graph.functions.single { it.name == "addScores" }
        assertEquals("Int", addFn.returnType.descriptiveName())
        assertEquals("Int", addFn.parameters[0].type.descriptiveName())
        assertEquals("Int", addFn.parameters[1].type.descriptiveName())
        assertEquals("Int?", addFn.parameters[2].type.descriptiveName())
        assertEquals("Box<Int>", addFn.parameters[3].type.descriptiveName())
        assertEquals("Box<Int?>", addFn.parameters[4].type.descriptiveName())
        assertTrue(addFn.parameters[5].type.isFunctionType)
        assertEquals("(Int, Int) -> Int", addFn.parameters[5].type.descriptiveName())

        // Generic type parameter `T` MUST shadow top-level `typealias T = String`
        val idFn = graph.functions.single { it.name == "identity" }
        assertEquals("T", idFn.parameters[0].type.descriptiveName())
        assertEquals("T", idFn.returnType.descriptiveName())
    }

    @Test
    fun forLoopClosureCaptureIsolationAndNonCapturingFastPath() {
        val code = """
            fun <T> listOf(vararg xs: T): List<T> = xs
            class FnBag {
                var f1: (() -> Int)? = null
                var f2: (() -> Int)? = null
                var f3: (() -> Int)? = null
                var f4: (() -> Int)? = null
                var f5: (() -> Int)? = null
                fun put(idx: Int, fn: () -> Int) {
                    if (idx == 1) f1 = fn
                    else if (idx == 2) f2 = fn
                    else if (idx == 3) f3 = fn
                    else if (idx == 4) f4 = fn
                    else if (idx == 5) f5 = fn
                }
                fun sum(): Int =
                    (f1?.invoke() ?: 0) + (f2?.invoke() ?: 0) + (f3?.invoke() ?: 0) + (f4?.invoke() ?: 0) + (f5?.invoke() ?: 0)
            }

            // Declaration-free body capturing loop variable `i` directly
            val bag1 = FnBag()
            for (i in listOf(1, 2, 3, 4, 5)) {
                bag1.put(i) { i }
            }
            val capturedSum = bag1.sum()

            // Body with local `val` and conditional capturing both `i` and `doubled`
            val bag2 = FnBag()
            for (i in listOf(1, 2, 3, 4)) {
                val doubled = i * 2
                if (i > 0) {
                    bag2.put(i) { i + doubled }
                }
            }
            val nestedSum = bag2.sum()

            var fastSum = 0
            for (k in listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)) {
                fastSum += k
            }
        """.trimIndent()

        val interp = evalScript(code)
        val st = interp.callStack.currentSymbolTable()
        assertEquals(15, (st.findPropertyByDeclaredName("capturedSum") as IntValue).value)
        assertEquals(30, (st.findPropertyByDeclaredName("nestedSum") as IntValue).value)
        assertEquals(55, (st.findPropertyByDeclaredName("fastSum") as IntValue).value)

        // Ensure non-capturing empty for-loop over builtin iterator still charges steps every iteration
        val stepCode = """
            fun <T> listOf(vararg xs: T): List<T> = xs
            val xs = listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)
            var r = 0
            while (r < 50) {
                for (i in xs) { }
                r++
            }
        """.trimIndent()
        val stepPolicy = SandboxPolicy.trusted().narrow {
            steps = 200L
            timeoutMillis = 10_000L
        }
        val ex = assertFailsWith<ExecutionLimitException> {
            evalScript(stepCode, ExecutionEnvironment.trusted(stepPolicy))
        }
        assertEquals(LimitKind.STEPS, ex.kind)
    }

    @Test
    fun pooledControlFlowExceptionsSurviveNestedTryFinallyAndReset() {
        val code = """
            fun <T> listOf(vararg xs: T): List<T> = xs
            var sideEffects = 0
            fun helperReturns(x: Int): Int {
                if (x > 0) return x * 2
                return -1
            }
            fun returnWithHelperInFinally(x: Int): Int {
                try {
                    return x + 10
                } finally {
                    sideEffects += helperReturns(x)
                }
            }
            fun returnOverriddenInFinally(x: Int): Int {
                try {
                    return x + 10
                } finally {
                    sideEffects += 1
                    return x + 100
                }
            }
            fun breakAndContinueLoop(): Int {
                var acc = 0
                val nums = listOf(1, 2, 3, 4, 5)
                outer@ for (i in nums) {
                    for (j in nums) {
                        if (j == 2) continue
                        if (j == 4) break
                        if (i == 4 && j == 3) break@outer
                        acc += i * 10 + j
                    }
                }
                return acc
            }
            val r1 = returnWithHelperInFinally(5)
            val r2 = returnOverriddenInFinally(5)
            val r3 = breakAndContinueLoop()
            val se = sideEffects
        """.trimIndent()

        val ast = Parser(Lexer("cf.kt", code)).script()
        val env = ExecutionEnvironment()
        SemanticAnalyzer(ast, env).analyze()
        val interp = Interpreter(ast, env)

        repeat(2) {
            interp.eval()
            val st = interp.callStack.currentSymbolTable()
            assertEquals(15, (st.findPropertyByDeclaredName("r1") as IntValue).value)
            assertEquals(105, (st.findPropertyByDeclaredName("r2") as IntValue).value)
            assertEquals(173, (st.findPropertyByDeclaredName("r3") as IntValue).value)
            assertEquals(11, (st.findPropertyByDeclaredName("se") as IntValue).value)
            interp.reset()
        }
    }

    @Test
    fun pooledTailRecPreservesClosureCaptureIsolationAndDeepStackBudget() {
        val code = """
            class FnBag {
                var f1: (() -> Int)? = null
                var f2: (() -> Int)? = null
                var f3: (() -> Int)? = null
                var f4: (() -> Int)? = null
                fun put(idx: Int, fn: () -> Int) {
                    if (idx == 1) f1 = fn
                    else if (idx == 2) f2 = fn
                    else if (idx == 3) f3 = fn
                    else if (idx == 4) f4 = fn
                }
                fun sum(): Int =
                    (f1?.invoke() ?: 0) + (f2?.invoke() ?: 0) + (f3?.invoke() ?: 0) + (f4?.invoke() ?: 0)
            }
            val bag = FnBag()
            tailrec fun collectTail(n: Int): Int {
                if (n <= 0) return 0
                bag.put(n) { n }
                return collectTail(n - 1)
            }
            collectTail(4)
            val capSum = bag.sum()

            tailrec fun deepSum(n: Int, acc: Long = 0L): Long =
                if (n <= 0) acc else deepSum(n - 1, acc + n)
            val deep = deepSum(5000)
        """.trimIndent()

        val policy = SandboxPolicy.trusted().narrow {
            callDepth = 12
            steps = 2_000_000L
            timeoutMillis = 60_000L
        }
        val interp = evalScript(code, ExecutionEnvironment.trusted(policy))
        val st = interp.callStack.currentSymbolTable()
        assertEquals(10, (st.findPropertyByDeclaredName("capSum") as IntValue).value)
        assertEquals(12_502_500L, (st.findPropertyByDeclaredName("deep") as LongValue).value)
    }

    @Test
    fun primitivePoolsNeverAliasLiteralsOrDefinitions() {
        val code = """
            val a = 1
            val b = 1
            val c = -5
            val computed = a + b
            val d1 = 2.5
            val d2 = d1 * 1.0
            val l1 = 10L
            val lComp = l1 + 5L
            val flag = true && (a == b)
        """.trimIndent()

        val interp = evalScript(code)
        val st = interp.callStack.currentSymbolTable()
        val a = st.findPropertyByDeclaredName("a") as IntValue
        val b = st.findPropertyByDeclaredName("b") as IntValue
        val c = st.findPropertyByDeclaredName("c") as IntValue
        val computed = st.findPropertyByDeclaredName("computed") as IntValue
        val d1 = st.findPropertyByDeclaredName("d1") as DoubleValue
        val d2 = st.findPropertyByDeclaredName("d2") as DoubleValue
        val l1 = st.findPropertyByDeclaredName("l1") as LongValue
        val lComp = st.findPropertyByDeclaredName("lComp") as LongValue
        val flag = st.findPropertyByDeclaredName("flag") as BooleanValue

        val aLit = assertNotNull(a.literal)
        val bLit = assertNotNull(b.literal)
        assertNotEquals(aLit.index, bLit.index)
        assertNotNull(c.literal)
        assertNull(computed.literal)
        assertEquals(2, computed.value)
        assertNotNull(d1.literal)
        assertNull(d2.literal)
        assertEquals(2.5, d2.value)
        assertNotNull(l1.literal)
        assertNull(lComp.literal)
        assertEquals(15L, lComp.value)
        assertTrue(flag.value)
    }

    @Test
    fun anyParentSingletonAndGlobalShadowingAndImmutableGlobalProperty() {
        val code = """
            var g = 100
            class Node(val v: Int) {
                fun selfPlus(x: Int): Int {
                    var g = x
                    g += 1
                    g++
                    return v + g
                }
                fun superStr(): String = super.toString()
            }
            val n1 = Node(10)
            val n2 = Node(20)
            val r1 = n1.selfPlus(5)
            val r2 = n2.selfPlus(7)
            val gAfter = g
            val s1 = n1.superStr()
            val s2 = n2.superStr()
            val eqDiff = n1.equals(n2)
            val eqSame = n1.equals(n1)
        """.trimIndent()

        val interp = evalScript(code)
        val st = interp.callStack.currentSymbolTable()
        assertEquals(17, (st.findPropertyByDeclaredName("r1") as IntValue).value)
        assertEquals(29, (st.findPropertyByDeclaredName("r2") as IntValue).value)
        assertEquals(100, (st.findPropertyByDeclaredName("gAfter") as IntValue).value)
        assertTrue((st.findPropertyByDeclaredName("s1") as StringValue).value.isNotEmpty())
        assertTrue((st.findPropertyByDeclaredName("s2") as StringValue).value.isNotEmpty())
        assertEquals(false, (st.findPropertyByDeclaredName("eqDiff") as BooleanValue).value)
        assertEquals(true, (st.findPropertyByDeclaredName("eqSame") as BooleanValue).value)

        // Ensure immutable GlobalProperty still rejects assignment in SemanticAnalyzer
        val env = ExecutionEnvironment().apply {
            registerGlobalProperty(
                GlobalProperty(
                    position = SourcePosition.NONE,
                    declaredName = "READ_ONLY_CONST",
                    type = "Int",
                    isMutable = false,
                    getter = { IntValue(42, it.symbolTable()) },
                ),
            )
        }
        assertFailsWith<SemanticException> {
            val ast = Parser(Lexer("ro.kt", "READ_ONLY_CONST = 99")).script()
            SemanticAnalyzer(ast, env).analyze()
        }
    }

    @Test
    fun genericFunctionCallingParameterizedClassMemberResolvesLiveTypeArgument() {
        val code = """
            interface BoxBase<X> {
                fun read(): X
            }
            interface LeftBox<A> : BoxBase<A> {}
            interface RightBox<B> : BoxBase<B> {}
            class DiamondBox<T>(val item: T) : LeftBox<T>, RightBox<T> {
                override fun read(): T = item
            }
            fun <T> unwrapDiamond(box: DiamondBox<T>): T = box.read()
            fun <T> unwrapViaBase(box: BoxBase<T>): T = box.read()

            val intBox = DiamondBox<Int>(42)
            val strBox = DiamondBox<String>("hello")
            val rInt: Int = unwrapDiamond<Int>(intBox)
            val rStr: String = unwrapDiamond<String>(strBox)
            val bInt: Int = unwrapViaBase<Int>(intBox)
            val bStr: String = unwrapViaBase<String>(strBox)
        """.trimIndent()

        val interp = evalScript(code)
        val st = interp.callStack.currentSymbolTable()
        assertEquals(42, (st.findPropertyByDeclaredName("rInt") as IntValue).value)
        assertEquals("hello", (st.findPropertyByDeclaredName("rStr") as StringValue).value)
        assertEquals(42, (st.findPropertyByDeclaredName("bInt") as IntValue).value)
        assertEquals("hello", (st.findPropertyByDeclaredName("bStr") as StringValue).value)
    }

    @Test
    fun tryCatchReturnWithFinallyDoesNotExhaustPooledReturnExceptions() {
        val code = """
            var finallyRuns = 0
            fun catchReturnThenFinallyOverride(i: Int): Int {
                try {
                    throw Exception("boom")
                } catch (e: Exception) {
                    return i + 1
                } finally {
                    finallyRuns += 1
                    return i + 100
                }
            }
            fun catchReturnThenFinallyNormal(i: Int): Int {
                try {
                    throw Exception("boom")
                } catch (e: Exception) {
                    return i + 10
                } finally {
                    finallyRuns += 1
                }
            }
            var sum = 0
            var k = 0
            while (k < 20) {
                sum += catchReturnThenFinallyOverride(k) + catchReturnThenFinallyNormal(k)
                k++
            }
            val totalSum = sum
            val totalFinally = finallyRuns
        """.trimIndent()

        val interp = evalScript(code)
        val st = interp.callStack.currentSymbolTable()
        assertEquals(2580, (st.findPropertyByDeclaredName("totalSum") as IntValue).value)
        assertEquals(40, (st.findPropertyByDeclaredName("totalFinally") as IntValue).value)

        // L1: revokeHandles clears cached Any parent singleton cleanly
        interp.revokeHandles()
        interp.reset()
        interp.eval()
        val stAfter = interp.callStack.currentSymbolTable()
        assertEquals(2580, (stAfter.findPropertyByDeclaredName("totalSum") as IntValue).value)
        assertEquals(40, (stAfter.findPropertyByDeclaredName("totalFinally") as IntValue).value)
    }
}
