package com.sunnychung.lib.multiplatform.kotlite.test

import com.sunnychung.lib.multiplatform.kotlite.Interpreter
import com.sunnychung.lib.multiplatform.kotlite.Parser
import com.sunnychung.lib.multiplatform.kotlite.SemanticAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.error.ExecutionLimitException
import com.sunnychung.lib.multiplatform.kotlite.error.LimitKind
import com.sunnychung.lib.multiplatform.kotlite.error.ParseException
import com.sunnychung.lib.multiplatform.kotlite.error.SemanticException
import com.sunnychung.lib.multiplatform.kotlite.lexer.Lexer
import com.sunnychung.lib.multiplatform.kotlite.model.BooleanValue
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.LongValue
import com.sunnychung.lib.multiplatform.kotlite.model.SandboxPolicy
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Phase 3E · Later Parity conformance, tooling (SideTableCollector + CheckedBodyExporter),
 * and required counterexample tests across JVM and Wasm/d8.
 */
class Phase3ELaterParityTest {

    private fun evalScript(code: String, env: ExecutionEnvironment = ExecutionEnvironment.sandboxed()): Interpreter {
        val ast = Parser(Lexer("phase3e.kt", code)).script()
        SemanticAnalyzer(ast, env).analyze()
        return Interpreter(ast, env).also { it.eval() }
    }

    private fun assertSemanticFail(code: String, expectedSubstring: String? = null) {
        val ex = assertFailsWith<SemanticException> {
            val ast = Parser(Lexer("phase3e_err.kt", code)).script()
            SemanticAnalyzer(ast, ExecutionEnvironment.sandboxed()).analyze()
        }
        if (expectedSubstring != null) {
            assertTrue(
                ex.message.orEmpty().contains(expectedSubstring, ignoreCase = true),
                "Expected SemanticException containing '$expectedSubstring', got: ${ex.message}",
            )
        }
    }

    private fun assertParseOrSemanticFail(code: String) {
        val err = assertFailsWith<Throwable> {
            val ast = Parser(Lexer("phase3e_err.kt", code)).script()
            SemanticAnalyzer(ast, ExecutionEnvironment.sandboxed()).analyze()
        }
        assertTrue(
            err is ParseException || err is SemanticException,
            "Expected ParseException or SemanticException, got ${err::class.simpleName}: ${err.message}",
        )
    }

    // =========================================================================
    // 1. value class
    // =========================================================================

    @Test
    fun valueClassBasicsEqualityMethodsInterfacesAndSideTable() {
        val code = """
            interface Printable {
                fun render(): String
            }

            value class UserId(val raw: Int) : Printable {
                val doubled: Int get() = raw * 2
                override fun render(): String = "id:" + raw
            }

            value class Label(val text: String?)

            val a = UserId(7)
            val b = UserId(7)
            val c = UserId(8)
            val eqSame = (a == b)
            val eqDiff = (a == c)
            val neqDiff = (a != c)
            val hashSame = (a.hashCode() == b.hashCode())
            val strA = a.toString()
            val dbl = a.doubled
            val rendered = a.render()
            val lblNull = Label(null)
            val lblEq = (lblNull == Label(null))
            val lblHash = lblNull.hashCode()
        """.trimIndent()

        val interp = evalScript(code)
        assertEquals(true, (interp.callStack.currentSymbolTable().findPropertyByDeclaredName("eqSame") as BooleanValue).value)
        assertEquals(false, (interp.callStack.currentSymbolTable().findPropertyByDeclaredName("eqDiff") as BooleanValue).value)
        assertEquals(true, (interp.callStack.currentSymbolTable().findPropertyByDeclaredName("neqDiff") as BooleanValue).value)
        assertEquals(true, (interp.callStack.currentSymbolTable().findPropertyByDeclaredName("hashSame") as BooleanValue).value)
        assertEquals("UserId(raw=7)", (interp.callStack.currentSymbolTable().findPropertyByDeclaredName("strA") as StringValue).value)
        assertEquals(14, (interp.callStack.currentSymbolTable().findPropertyByDeclaredName("dbl") as IntValue).value)
        assertEquals("id:7", (interp.callStack.currentSymbolTable().findPropertyByDeclaredName("rendered") as StringValue).value)
        assertEquals(true, (interp.callStack.currentSymbolTable().findPropertyByDeclaredName("lblEq") as BooleanValue).value)
        assertEquals(0, (interp.callStack.currentSymbolTable().findPropertyByDeclaredName("lblHash") as IntValue).value)

        val view = KotlFrontendV1.checkScript(SourceUnit("vc.kt", code), ExecutionEnvironment.sandboxed())
        assertTrue("syntax.value-class" in view.requirements.features, "Expected syntax.value-class in ${view.requirements.features}")
        val graph = KotlFrontendV1.exportScriptGraph(SourceUnit("vc.kt", code), ExecutionEnvironment.sandboxed())
        assertTrue(graph.classes.any { it.name == "UserId" })
    }

    @Test
    fun valueClassCounterexamples() {
        // Required counterexample: identity equality === / !== rejected at compile time!
        assertSemanticFail(
            """
                value class Meter(val m: Int)
                val a = Meter(5)
                val b = Meter(5)
                val bad = (a === b)
            """.trimIndent(),
            "identity equality",
        )
        assertSemanticFail(
            """
                value class Meter(val m: Int)
                val a: Meter? = Meter(5)
                val bad = (a !== null)
            """.trimIndent(),
            "identity equality",
        )
        // 0 params rejected
        assertSemanticFail("value class Empty()", "exactly one")
        // >1 params rejected
        assertSemanticFail("value class Two(val a: Int, val b: Int)", "exactly one")
        // var param rejected
        assertSemanticFail("value class Mut(var x: Int)", "val")
        // non-property param rejected
        assertSemanticFail("value class NonProp(x: Int)", "val")
        // extra backing-field property in body rejected
        assertSemanticFail("value class Extra(val x: Int) { val y: Int = 1 }", "backing field")
        // open / abstract / data / sealed / enum value class rejected
        assertSemanticFail("open value class OpenVal(val x: Int)", "open")
        assertSemanticFail("abstract value class AbsVal(val x: Int)", "abstract")
        assertSemanticFail("data value class DataVal(val x: Int)", "data")
        assertSemanticFail("sealed value class SealedVal(val x: Int)", "sealed")
        assertSemanticFail("enum value class EnumVal(val x: Int) { A(1) }", "enum")
        // superclass rejected
        assertSemanticFail(
            """
                open class Base(val x: Int)
                value class Sub(val y: Int) : Base(y)
            """.trimIndent(),
            "cannot extend",
        )
    }

    // =========================================================================
    // 2. tailrec fun
    // =========================================================================

    @Test
    fun tailrecDeepRecursionConstantStackDepthAndExtensions() {
        val code = """
            tailrec fun sumTo(n: Long, acc: Long = 0L): Long {
                if (n <= 0L) return acc
                return sumTo(n - 1L, acc + n)
            }

            tailrec fun gcd(a: Int, b: Int): Int = when (b) {
                0 -> a
                else -> gcd(b, a % b)
            }

            tailrec fun Int.countdownSum(acc: Int = 0): Int =
                if (this <= 0) acc else (this - 1).countdownSum(acc + this)

            class Node(val value: Int) {
                var next: Node? = null
                tailrec fun total(acc: Int = 0): Int =
                    if (next == null) acc + value else next!!.total(acc + value)
            }

            val deep = sumTo(10000L, 0L)
            val g = gcd(1071, 462)
            val ext = 100.countdownSum()
            var head: Node? = null
            var i = 1
            while (i <= 200) {
                val n = Node(i)
                n.next = head
                head = n
                i++
            }
            val listSum = head!!.total()
        """.trimIndent()

        // Tiny callDepth (16) proves tailrec runs iteratively without growing callStack!
        // Use trusted(policy) so the explicit 60s timeoutMillis is not clamped down to SandboxPolicy.defaults()'s 5s
        // on slower unoptimized targets (e.g. iosSimulatorArm64) while still enforcing callDepth = 16 and steps = 2_000_000.
        val policy = SandboxPolicy.trusted().narrow {
            steps = 2_000_000L
            callDepth = 16
            evaluatorDepth = 512
            allocationBytes = 16L * 1024L * 1024L
            maxCollectionLength = 100_000
            timeoutMillis = 60_000L
        }
        val interp = evalScript(code, ExecutionEnvironment.trusted(policy))
        assertEquals(50005000L, (interp.callStack.currentSymbolTable().findPropertyByDeclaredName("deep") as LongValue).value)
        assertEquals(21, (interp.callStack.currentSymbolTable().findPropertyByDeclaredName("g") as IntValue).value)
        assertEquals(5050, (interp.callStack.currentSymbolTable().findPropertyByDeclaredName("ext") as IntValue).value)
        assertEquals(20100, (interp.callStack.currentSymbolTable().findPropertyByDeclaredName("listSum") as IntValue).value)

        val view = KotlFrontendV1.checkScript(SourceUnit("tr.kt", code), ExecutionEnvironment.sandboxed())
        assertTrue("calls.tailrec" in view.requirements.features)
        KotlFrontendV1.exportScriptGraph(SourceUnit("tr.kt", code), ExecutionEnvironment.sandboxed())
    }

    @Test
    fun tailrecCounterexamplesStepLimitAndNonTailRejected() {
        // Infinite tailrec MUST still abort cleanly when step budget is exceeded!
        val spinCode = """
            tailrec fun spin(n: Int): Int = spin(n + 1)
            val x = spin(0)
        """.trimIndent()
        val tightPolicy = SandboxPolicy.defaults().narrow {
            steps = 500L
            callDepth = 16
            timeoutMillis = 5_000L
        }
        val limitEx = assertFailsWith<ExecutionLimitException> {
            evalScript(spinCode, ExecutionEnvironment.sandboxed(tightPolicy))
        }
        assertEquals(LimitKind.STEPS, limitEx.kind)

        // Non-tail arithmetic surrounding call rejected
        assertSemanticFail(
            """
                tailrec fun bad(n: Int): Int = if (n <= 0) 0 else 1 + bad(n - 1)
            """.trimIndent(),
            "not in tail position",
        )
        // Tail call inside try/finally rejected!
        assertSemanticFail(
            """
                tailrec fun badTry(n: Int): Int {
                    if (n <= 0) return 0
                    try {
                        return badTry(n - 1)
                    } finally {
                        val cleanup = 1
                    }
                }
            """.trimIndent(),
            "not in tail position",
        )
        // open / abstract tailrec rejected
        assertSemanticFail(
            """
                open class A {
                    open tailrec fun f(n: Int): Int = if (n <= 0) 0 else f(n - 1)
                }
            """.trimIndent(),
            "open",
        )
        assertSemanticFail(
            """
                abstract class A {
                    abstract tailrec fun f(n: Int): Int
                }
            """.trimIndent(),
            "abstract",
        )
        // tailrec with no recursive call rejected
        assertSemanticFail(
            """
                tailrec fun notRec(n: Int): Int = n + 1
            """.trimIndent(),
            "no tail-recursive call",
        )
    }

    // =========================================================================
    // 3. inline / crossinline / noinline / reified
    // =========================================================================

    @Test
    fun inlineNonLocalReturnCrossinlineNoinlineAndReified() {
        val code = """
            var finallyRan = 0

            inline fun runInline(block: () -> Unit) {
                try {
                    block()
                } finally {
                    finallyRan++
                }
            }

            inline fun runNested(block: () -> Unit) {
                runInline {
                    block()
                }
            }

            fun findOverTen(a: Int, b: Int, c: Int): Int {
                runNested {
                    if (a > 10) return a
                    if (b > 10) return b
                    if (c > 10) return c
                }
                return -1
            }

            fun invokeLater(fn: () -> Int): Int = fn()

            inline fun withNoinline(noinline f: () -> Int): () -> Int {
                val stored = f
                return stored
            }

            inline fun withCrossinline(crossinline f: () -> Int): Int {
                return invokeLater { f() + 10 }
            }

            open class Animal(val name: String)
            class Dog(name: String) : Animal(name)
            class Cat(name: String) : Animal(name)

            inline fun <reified T> isType(x: Any?): Boolean = x is T
            inline fun <reified T> isNotType(x: Any?): Boolean = x !is T
            inline fun <reified T> castOrNull(x: Any?): T? = x as? T
            inline fun <reified T> whenCheck(x: Any?): String = when (x) {
                is T -> "matched"
                else -> "other"
            }

            val found = findOverTen(3, 42, 99)
            val saved = withNoinline { 77 }
            val savedRes = saved()
            val crossRes = withCrossinline { 5 }

            val d: Animal = Dog("Rex")
            val isDog = isType<Dog>(d)
            val isCat = isType<Cat>(d)
            val notCat = isNotType<Cat>(d)
            val isStr = isType<String>("hi")
            val isNullStr = isType<String?>(null)
            val isNonNullStr = isType<String>(null)
            val asDog = castOrNull<Dog>(d)?.name ?: "none"
            val asCat = castOrNull<Cat>(d)?.name ?: "none"
            val whenDog = whenCheck<Dog>(d)
            val whenCat = whenCheck<Cat>(d)
        """.trimIndent()

        val interp = evalScript(code)
        val st = interp.callStack.currentSymbolTable()
        assertEquals(42, (st.findPropertyByDeclaredName("found") as IntValue).value)
        assertEquals(1, (st.findPropertyByDeclaredName("finallyRan") as IntValue).value)
        assertEquals(77, (st.findPropertyByDeclaredName("savedRes") as IntValue).value)
        assertEquals(15, (st.findPropertyByDeclaredName("crossRes") as IntValue).value)
        assertEquals(true, (st.findPropertyByDeclaredName("isDog") as BooleanValue).value)
        assertEquals(false, (st.findPropertyByDeclaredName("isCat") as BooleanValue).value)
        assertEquals(true, (st.findPropertyByDeclaredName("notCat") as BooleanValue).value)
        assertEquals(true, (st.findPropertyByDeclaredName("isStr") as BooleanValue).value)
        assertEquals(true, (st.findPropertyByDeclaredName("isNullStr") as BooleanValue).value)
        assertEquals(false, (st.findPropertyByDeclaredName("isNonNullStr") as BooleanValue).value)
        assertEquals("Rex", (st.findPropertyByDeclaredName("asDog") as StringValue).value)
        assertEquals("none", (st.findPropertyByDeclaredName("asCat") as StringValue).value)
        assertEquals("matched", (st.findPropertyByDeclaredName("whenDog") as StringValue).value)
        assertEquals("other", (st.findPropertyByDeclaredName("whenCat") as StringValue).value)

        val view = KotlFrontendV1.checkScript(SourceUnit("inl.kt", code), ExecutionEnvironment.sandboxed())
        assertTrue("calls.inline" in view.requirements.features)
        KotlFrontendV1.exportScriptGraph(SourceUnit("inl.kt", code), ExecutionEnvironment.sandboxed())
    }

    @Test
    fun inlineCounterexamples() {
        // Non-local return inside crossinline lambda rejected
        assertSemanticFail(
            """
                inline fun runCross(crossinline block: () -> Unit) { block() }
                fun f(): Int {
                    runCross { return 1 }
                    return 0
                }
            """.trimIndent(),
            "Direct `return`",
        )
        // Non-local return inside noinline lambda rejected
        assertSemanticFail(
            """
                inline fun runNo(noinline block: () -> Unit) { block() }
                fun f(): Int {
                    runNo { return 1 }
                    return 0
                }
            """.trimIndent(),
            "Direct `return`",
        )
        // Non-local return inside regular non-inline lambda rejected
        assertSemanticFail(
            """
                fun runReg(block: () -> Unit) { block() }
                fun f(): Int {
                    runReg { return 1 }
                    return 0
                }
            """.trimIndent(),
            "Direct `return`",
        )
        // Ordinary inline lambda cannot escape via variable assignment
        assertSemanticFail(
            """
                inline fun escapeAssign(block: () -> Unit) {
                    val saved = block
                    saved()
                }
            """.trimIndent(),
            "noinline",
        )
        // Ordinary inline lambda cannot be returned
        assertSemanticFail(
            """
                inline fun escapeReturn(block: () -> Unit): () -> Unit = block
            """.trimIndent(),
            "noinline",
        )
        // Ordinary inline lambda cannot be passed to non-inline function
        assertSemanticFail(
            """
                fun sink(f: () -> Unit) { f() }
                inline fun escapePass(block: () -> Unit) { sink(block) }
            """.trimIndent(),
            "noinline",
        )
        // Ordinary (non-crossinline) inline lambda cannot be called inside a nested non-inline lambda
        assertSemanticFail(
            """
                fun later(f: () -> Unit) { f() }
                inline fun badNested(block: () -> Unit) {
                    later { block() }
                }
            """.trimIndent(),
            "crossinline",
        )
        // reified / crossinline / noinline on non-inline function rejected
        assertSemanticFail("fun <reified T> badReified(x: Any): Boolean = x is T", "reified")
        assertSemanticFail("fun badCross(crossinline f: () -> Unit) { f() }", "crossinline")
        assertSemanticFail("fun badNo(noinline f: () -> Unit) { f() }", "noinline")
        // `is T` on non-reified type parameter rejected
        assertSemanticFail("fun <T> badIs(x: Any): Boolean = x is T", "reified")
    }

    // =========================================================================
    // 4. Variance (in / out) & use-site projections
    // =========================================================================

    @Test
    fun varianceDeclarationSiteAndUseSiteProjections() {
        val code = """
            open class Animal(val kind: String)
            class Dog(val name: String) : Animal("dog")

            class Producer<out T>(val item: T) {
                fun get(): T = item
            }

            class Consumer<in T : Any>(var count: Int = 0) {
                fun accept(v: T) {
                    count++
                }
            }

            class Box<T>(var value: T) {
                fun get(): T = value
                fun set(v: T) { value = v }
            }

            fun copyDog(src: Box<out Animal>, dst: Box<in Dog>) {
                val a: Animal = src.get()
                if (a is Dog) {
                    dst.set(a)
                }
            }

            fun readFromIn(dst: Box<in Dog>): Any? = dst.get()

            val dogProd: Producer<Dog> = Producer(Dog("Buddy"))
            val animalProd: Producer<Animal> = dogProd
            val prodKind = animalProd.get().kind

            val animalCons: Consumer<Animal> = Consumer()
            val dogCons: Consumer<Dog> = animalCons
            dogCons.accept(Dog("Max"))
            val consRan = animalCons.count == 1

            val srcBox: Box<Dog> = Box(Dog("Luna"))
            val dstBox: Box<Animal> = Box(Animal("generic"))
            copyDog(srcBox, dstBox)
            val copiedKind = dstBox.get().kind
            val inReadNotNull = readFromIn(dstBox) != null
        """.trimIndent()

        val interp = evalScript(code)
        val st = interp.callStack.currentSymbolTable()
        assertEquals("dog", (st.findPropertyByDeclaredName("prodKind") as StringValue).value)
        assertEquals(true, (st.findPropertyByDeclaredName("consRan") as BooleanValue).value)
        assertEquals("dog", (st.findPropertyByDeclaredName("copiedKind") as StringValue).value)
        assertEquals(true, (st.findPropertyByDeclaredName("inReadNotNull") as BooleanValue).value)
    }

    @Test
    fun varianceCounterexamples() {
        // out T in method parameter position rejected
        assertSemanticFail(
            """
                class BadOut<out T> {
                    fun put(x: T) {}
                }
            """.trimIndent(),
            "out",
        )
        // out T in var property rejected
        assertSemanticFail(
            """
                class BadOutVar<out T>(var item: T)
            """.trimIndent(),
            "out",
        )
        // in T in method return position rejected
        assertSemanticFail(
            """
                class BadIn<in T> {
                    fun take(): T? = null
                }
            """.trimIndent(),
            "in",
        )
        // in T in val property rejected
        assertSemanticFail(
            """
                class BadInVal<in T>(val item: T)
            """.trimIndent(),
            "in",
        )
        // Reverse assignment Producer<Animal> -> Producer<Dog> rejected
        assertSemanticFail(
            """
                open class Animal
                class Dog : Animal()
                class Producer<out T>(val item: T)
                val ap: Producer<Animal> = Producer(Animal())
                val dp: Producer<Dog> = ap
            """.trimIndent(),
        )
        // Reverse assignment Consumer<Dog> -> Consumer<Animal> rejected
        assertSemanticFail(
            """
                open class Animal
                class Dog : Animal()
                class Consumer<in T> { fun accept(v: T) {} }
                val dc: Consumer<Dog> = Consumer()
                val ac: Consumer<Animal> = dc
            """.trimIndent(),
        )
        // Writing to Box<out Animal> via setter method or var property rejected
        assertSemanticFail(
            """
                open class Animal
                class Dog : Animal()
                class Box<T>(var value: T) { fun set(v: T) { value = v } }
                fun bad(b: Box<out Animal>) { b.set(Dog()) }
            """.trimIndent(),
            "out",
        )
        assertSemanticFail(
            """
                open class Animal
                class Dog : Animal()
                class Box<T>(var value: T)
                fun bad(b: Box<out Animal>) { b.value = Dog() }
            """.trimIndent(),
            "out",
        )
    }

    // =========================================================================
    // 5. fun interface (SAM conversion)
    // =========================================================================

    @Test
    fun funInterfaceSamConversionDefaultsTypeAliasAndModules() {
        val code = """
            fun interface IntPredicate {
                fun test(n: Int): Boolean
                fun negate(n: Int): Boolean = !test(n)
            }

            fun interface Mapper<A, B> {
                fun apply(x: A): B
            }

            typealias Pred = IntPredicate

            fun makeGreaterThan(threshold: Int): IntPredicate = IntPredicate { it > threshold }

            val isEven = IntPredicate { it % 2 == 0 }
            val p1 = isEven.test(4)
            val p2 = isEven.negate(4)
            val gt10 = makeGreaterThan(10)
            val p3 = gt10.test(15)
            val p4 = gt10.test(5)
            val viaAlias = Pred { x -> x == 7 }.test(7)
            val mapper = Mapper<Int, String> { n -> "n=" + n }
            val mapped = mapper.apply(9)
        """.trimIndent()

        val interp = evalScript(code)
        val st = interp.callStack.currentSymbolTable()
        assertEquals(true, (st.findPropertyByDeclaredName("p1") as BooleanValue).value)
        assertEquals(false, (st.findPropertyByDeclaredName("p2") as BooleanValue).value)
        assertEquals(true, (st.findPropertyByDeclaredName("p3") as BooleanValue).value)
        assertEquals(false, (st.findPropertyByDeclaredName("p4") as BooleanValue).value)
        assertEquals(true, (st.findPropertyByDeclaredName("viaAlias") as BooleanValue).value)
        assertEquals("n=9", (st.findPropertyByDeclaredName("mapped") as StringValue).value)

        val view = KotlFrontendV1.checkScript(SourceUnit("sam.kt", code), ExecutionEnvironment.sandboxed())
        assertTrue("syntax.fun-interface" in view.requirements.features)
        KotlFrontendV1.exportScriptGraph(SourceUnit("sam.kt", code), ExecutionEnvironment.sandboxed())

        // Also verify SAM works across multi-file modules!
        val modInterp = KotlFrontendV1.createModuleInterpreter(
            modules = listOf(
                ModuleUnit(
                    moduleId = "app",
                    sources = listOf(
                        SourceUnit("a.kt", "package demo\nfun interface Calc { fun compute(x: Int): Int }"),
                        SourceUnit("b.kt", "package demo\nval doubleCalc = Calc { it * 2 }\nval out = doubleCalc.compute(21)"),
                    ),
                ),
            ),
            environment = ExecutionEnvironment.sandboxed(),
            entryExpression = "demo.out",
        )
        val modVal = modInterp.eval() as IntValue
        assertEquals(42, modVal.value)
    }

    @Test
    fun funInterfaceCounterexamplesAndMetering() {
        // 0 abstract methods rejected
        assertSemanticFail(
            """
                fun interface EmptySam {
                    fun ok(): Int = 1
                }
            """.trimIndent(),
            "exactly one abstract method",
        )
        // 2 abstract methods rejected
        assertSemanticFail(
            """
                fun interface TwoSam {
                    fun a(): Int
                    fun b(): Int
                }
            """.trimIndent(),
            "exactly one abstract method",
        )
        // Abstract property rejected
        assertSemanticFail(
            """
                fun interface PropSam {
                    val x: Int
                    fun a(): Int
                }
            """.trimIndent(),
            "abstract properties",
        )
        // `fun class` rejected at parse time
        assertParseOrSemanticFail("fun class NotAllowed { fun a() {} }")

        // Metering is preserved inside SAM lambda
        val infiniteSam = """
            fun interface Runner { fun run() }
            val r = Runner { while (true) {} }
            r.run()
        """.trimIndent()
        val tight = SandboxPolicy.defaults().narrow {
            steps = 200L
            timeoutMillis = 5_000L
        }
        val ex = assertFailsWith<ExecutionLimitException> {
            evalScript(infiniteSam, ExecutionEnvironment.sandboxed(tight))
        }
        assertEquals(LimitKind.STEPS, ex.kind)
    }

    // =========================================================================
    // 6. Secondary constructors
    // =========================================================================

    @Test
    fun secondaryConstructorsThisSuperDelegationInitOnceAndGenerics() {
        val code = """
            var trace = ""

            open class Base(val tag: String) {
                init { trace += "BaseInit:" + tag + ";" }
            }

            class Person(val name: String, val age: Int) : Base(name) {
                var note: String = "prop"
                init {
                    trace += "PersonInit:" + name + ":" + age + ";"
                }
                constructor(name: String) : this(name, 18) {
                    trace += "Sec1;"
                    note += ":sec1"
                }
                constructor() : this("anon") {
                    trace += "Sec0;"
                    note += ":sec0"
                }
            }

            class SubNoPrimary : Base {
                var extra: Int = 0
                init { trace += "SubInit;" }
                constructor(t: String, e: Int) : super(t) {
                    extra = e
                    trace += "SubSec:" + e + ";"
                }
                constructor(t: String) : this(t, 99) {
                    if (extra == 99) return
                    extra = -1
                }
            }

            class Holder<T>(val first: T, val second: T) {
                constructor(single: T) : this(single, single)
            }

            typealias P = Person

            val p = P()
            val t1 = trace
            trace = ""
            val s = SubNoPrimary("hello")
            val t2 = trace
            val h = Holder(42)
            val hSum = h.first + h.second
        """.trimIndent()

        val interp = evalScript(code)
        val st = interp.callStack.currentSymbolTable()
        assertEquals("BaseInit:anon;PersonInit:anon:18;Sec1;Sec0;", (st.findPropertyByDeclaredName("t1") as StringValue).value)
        assertEquals("BaseInit:hello;SubInit;SubSec:99;", (st.findPropertyByDeclaredName("t2") as StringValue).value)
        assertEquals(84, (st.findPropertyByDeclaredName("hSum") as IntValue).value)

        val view = KotlFrontendV1.checkScript(SourceUnit("sc.kt", code), ExecutionEnvironment.sandboxed())
        assertTrue("syntax.secondary-constructor" in view.requirements.features)
        KotlFrontendV1.exportScriptGraph(SourceUnit("sc.kt", code), ExecutionEnvironment.sandboxed())
    }

    @Test
    fun secondaryConstructorCounterexamples() {
        // Missing `: this(...)` when primary constructor exists
        assertSemanticFail(
            """
                class A(val x: Int) {
                    constructor(s: String) {}
                }
            """.trimIndent(),
            "this",
        )
        // Direct cycle `constructor(x: Int) : this(x)`
        assertSemanticFail(
            """
                class Cycle1 {
                    constructor(x: Int) : this(x)
                }
            """.trimIndent(),
            "cyclic",
        )
        // Mutual cycle between two secondary constructors
        assertSemanticFail(
            """
                class Cycle2 {
                    constructor(x: Int) : this("s")
                    constructor(s: String) : this(1)
                }
            """.trimIndent(),
            "cyclic",
        )
        // Secondary constructor in interface rejected
        assertSemanticFail(
            """
                interface BadI {
                    constructor()
                }
            """.trimIndent(),
            "interface",
        )
        // Secondary constructor in object rejected
        assertSemanticFail(
            """
                object BadObj {
                    constructor()
                }
            """.trimIndent(),
            "object",
        )
        // No implicit 0-arg constructor when only parameterized secondary constructor exists
        assertSemanticFail(
            """
                class OnlySec {
                    constructor(x: Int)
                }
                val bad = OnlySec()
            """.trimIndent(),
        )
    }

    // =========================================================================
    // 7. Runaway overload search guard
    // =========================================================================

    @Test
    fun runawayOverloadSearchHitsFrontendBudgetCleanly() {
        // Deeply nested calls over an overloaded function family with tight maxAnalysisWork budget
        // MUST abort deterministically with ExecutionLimitException(LimitKind.FRONTEND_BUDGET)
        val decls = """
            fun f(x: Int): Int = x
            fun f(x: Long): Long = x
            fun f(x: Double): Double = x
            fun f(x: Float): Float = x
            fun f(x: String): String = x
            fun f(x: Boolean): Boolean = x
            fun f(x: Char): Char = x
            fun f(x: Short): Short = x
            fun f(x: Byte): Byte = x
            fun f(x: UByte): UByte = x
            fun f(x: UShort): UShort = x
            fun f(x: UInt): UInt = x
            fun f(x: ULong): ULong = x
            fun f(x: Int, y: Int): Int = x + y
            fun f(x: Int, y: Long): Int = x
            fun f(x: Int, y: Double): Int = x
            fun f(x: Int, y: String): Int = x
            fun f(x: Int, y: Boolean): Int = x
            fun f(x: Long, y: Int): Long = x
            fun f(x: Double, y: Int): Double = x
        """.trimIndent()
        val nestedCall = buildString {
            repeat(24) { append("f(") }
            append("1")
            repeat(24) { append(")") }
        }
        val code = "$decls\nval r = $nestedCall"
        val tightFrontend = SandboxPolicy.defaults().narrow {
            frontend {
                maxAnalysisWork = 250L
            }
        }
        val ex = assertFailsWith<ExecutionLimitException> {
            KotlFrontendV1.checkScript(SourceUnit("overload_bomb.kt", code), ExecutionEnvironment.sandboxed(tightFrontend))
        }
        assertEquals(LimitKind.FRONTEND_BUDGET, ex.kind)
    }
}
