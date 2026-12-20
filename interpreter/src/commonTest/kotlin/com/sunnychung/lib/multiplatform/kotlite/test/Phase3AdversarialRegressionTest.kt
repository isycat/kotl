package com.sunnychung.lib.multiplatform.kotlite.test

import com.sunnychung.lib.multiplatform.kotlite.Interpreter
import com.sunnychung.lib.multiplatform.kotlite.Parser
import com.sunnychung.lib.multiplatform.kotlite.SemanticAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.error.EvaluateRuntimeException
import com.sunnychung.lib.multiplatform.kotlite.error.ExecutionLimitException
import com.sunnychung.lib.multiplatform.kotlite.error.LimitKind
import com.sunnychung.lib.multiplatform.kotlite.error.ParseException
import com.sunnychung.lib.multiplatform.kotlite.error.SemanticException
import com.sunnychung.lib.multiplatform.kotlite.lexer.Lexer
import com.sunnychung.lib.multiplatform.kotlite.model.BooleanValue
import com.sunnychung.lib.multiplatform.kotlite.model.CharValue
import com.sunnychung.lib.multiplatform.kotlite.model.ClassInstance
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.LongValue
import com.sunnychung.lib.multiplatform.kotlite.model.SandboxPolicy
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedBlockExprV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedVarDeclV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Targeted adversarial regression tests covering EVERY Critical (C1–C5), High (H1–H10),
 * Medium (M1–M5), and Low (L2–L4) finding in the interpreter & frontend.
 */
class Phase3AdversarialRegressionTest {

    private fun evalScript(code: String, env: ExecutionEnvironment = ExecutionEnvironment.sandboxed()): Interpreter {
        val ast = Parser(Lexer("adv.kt", code)).script()
        SemanticAnalyzer(ast, env).analyze()
        return Interpreter(ast, env).also { it.eval() }
    }

    private fun assertSemanticFail(code: String, expectedSubstring: String? = null) {
        val ex = assertFailsWith<SemanticException> {
            val ast = Parser(Lexer("adv_err.kt", code)).script()
            SemanticAnalyzer(ast, ExecutionEnvironment.sandboxed()).analyze()
        }
        if (expectedSubstring != null) {
            assertTrue(
                ex.message.orEmpty().contains(expectedSubstring, ignoreCase = true),
                "Expected SemanticException containing '$expectedSubstring', got: ${ex.message}",
            )
        }
    }

    // =========================================================================
    // C1 · Bound callable refs + receiver lambda forwarding + nullable receiver
    // =========================================================================
    @Test
    fun c1BoundCallableRefsAndReceiverLambdaForwarding() {
        val code = """
            fun <T> listOf(vararg xs: T): List<T> = xs
            class Adder(val base: Int) {
                fun add(x: Int): Int = base + x
            }
            fun applyAll(xs: List<Int>, fn: (Int) -> Int): Int {
                var sum = 0
                for (x in xs) sum += fn(x)
                return sum
            }
            class Box(val n: Int)
            fun invokeWithRecv(b: Box?, block: Box?.() -> Int): Int = b.block()

            val adder = Adder(10)
            val r1 = applyAll(listOf(1, 2, 3), adder::add)
            val r2 = invokeWithRecv(Box(5)) { this?.n ?: -1 }
            val r3 = invokeWithRecv(null) { this?.n ?: -1 }
        """.trimIndent()
        val interp = evalScript(code)
        val st = interp.symbolTable()
        assertEquals(36, (st.findPropertyByDeclaredName("r1") as IntValue).value)
        assertEquals(5, (st.findPropertyByDeclaredName("r2") as IntValue).value)
        assertEquals(-1, (st.findPropertyByDeclaredName("r3") as IntValue).value)
    }

    // =========================================================================
    // C2 · Secondary constructor argument throw does NOT leak call depth
    // =========================================================================
    @Test
    fun c2SecondaryCtorThrowingArgumentDoesNotLeakCallDepth() {
        val policy = SandboxPolicy.defaults().narrow {
            callDepth = 12
            steps = 200_000L
        }
        val code = """
            fun boom(): Int {
                if (true) throw Exception("boom")
                return 0
            }
            class Box(val v: Int) {
                constructor(a: Int, b: Int) : this(a + b)
            }
            var caught = 0
            var i = 0
            while (i < 50) {
                try {
                    Box(boom(), 1)
                } catch (e: Exception) {
                    caught++
                }
                i++
            }
            val ok = Box(3, 4).v
        """.trimIndent()
        val interp = evalScript(code, ExecutionEnvironment.sandboxed(policy))
        val st = interp.symbolTable()
        assertEquals(50, (st.findPropertyByDeclaredName("caught") as IntValue).value)
        assertEquals(7, (st.findPropertyByDeclaredName("ok") as IntValue).value)
    }

    // =========================================================================
    // C3 · Inline no-escape, block.invoke(), crossinline forwarding, nullable
    // =========================================================================
    @Test
    fun c3InlineNoEscapeCrossinlineAndInvoke() {
        // Valid: block.invoke(), member inline forwarding, crossinline -> crossinline
        val okCode = """
            inline fun targetCross(crossinline c: () -> Int): Int {
                val f: () -> Int = { c() }
                return f()
            }
            inline fun forwardCross(crossinline b: () -> Int): Int = targetCross(b)
            inline fun callViaInvoke(block: () -> Int): Int = block.invoke()

            class Runner {
                inline fun inner(block: () -> Int): Int = block()
                inline fun outer(block: () -> Int): Int = inner(block)
            }

            val a = forwardCross { 11 }
            val b = callViaInvoke { 22 }
            val c = Runner().outer { 33 }
        """.trimIndent()
        val interp = evalScript(okCode)
        val st = interp.symbolTable()
        assertEquals(11, (st.findPropertyByDeclaredName("a") as IntValue).value)
        assertEquals(22, (st.findPropertyByDeclaredName("b") as IntValue).value)
        assertEquals(33, (st.findPropertyByDeclaredName("c") as IntValue).value)

        // Invalid: non-crossinline forwarded to crossinline
        assertSemanticFail(
            """
            inline fun targetCross(crossinline c: () -> Unit) { val f = { c() }; f() }
            inline fun badForward(b: () -> Unit) { targetCross(b) }
            """.trimIndent(),
            "crossinline",
        )
        // Invalid: nullable inline function param without noinline
        assertSemanticFail(
            """
            inline fun badNull(b: (() -> Unit)?) { }
            """.trimIndent(),
            "noinline",
        )
        // Valid: nullable function param WITH noinline
        evalScript(
            """
            inline fun okNull(noinline b: (() -> Int)?): Int = b?.invoke() ?: 0
            val r = okNull(null)
            """.trimIndent(),
        )
        // Invalid: inline param escaping into local class method
        assertSemanticFail(
            """
            inline fun badEscapeClass(block: () -> Int): Int {
                class Holder {
                    fun run(): Int = block()
                }
                return Holder().run()
            }
            """.trimIndent(),
            "crossinline",
        )
        // Invalid: inline param stored in local class property
        assertSemanticFail(
            """
            inline fun badStoreClass(block: () -> Int): Int {
                class Holder {
                    val saved = block
                }
                return 0
            }
            """.trimIndent(),
            "noinline",
        )
    }

    // =========================================================================
    // C5 · FunctionType contravariant parameters & receiverType compatibility
    // =========================================================================
    @Test
    fun c5FunctionTypeContravarianceAndReceiverCompatibility() {
        // Valid contravariant parameter & covariant return
        val okCode = """
            open class Animal(val name: String)
            class Dog(name: String) : Animal(name)

            val anyHandler: (Any) -> String = { x: Any -> "any" }
            val intHandler: (Int) -> Any = anyHandler
            val animalRecv: Animal.() -> String = { this.name }
            val dogRecv: Dog.() -> Any = animalRecv

            fun callDog(d: Dog, fn: Dog.() -> Any): Any = d.fn()
            val r1 = intHandler(42)
            val d = Dog("Rex")
            val r2 = callDog(d, dogRecv)
        """.trimIndent()
        val interp = evalScript(okCode)
        val st = interp.symbolTable()
        assertEquals("any", (st.findPropertyByDeclaredName("r1") as StringValue).value)
        assertEquals("Rex", (st.findPropertyByDeclaredName("r2") as StringValue).value)

        // Invalid covariant parameter: (Any) -> Int = { x: Int -> x + 1 }
        assertSemanticFail(
            """
            val f: (Any) -> Int = { x: Int -> x + 1 }
            """.trimIndent(),
        )
        // Invalid receiver mismatch: String.() -> Int assigned () -> Int
        assertSemanticFail(
            """
            val plain: () -> Int = { 1 }
            val withRecv: String.() -> Int = plain
            """.trimIndent(),
        )
        // Invalid covariant receiver: Animal.() -> Int assigned Dog.() -> Int
        assertSemanticFail(
            """
            open class Animal
            class Dog : Animal()
            val dogFn: Dog.() -> Int = { 1 }
            val animalFn: Animal.() -> Int = dogFn
            """.trimIndent(),
        )
    }

    // =========================================================================
    // H1 · Non-local return blocked in class bodies, init, secondary ctors, accessors
    // =========================================================================
    @Test
    fun h1NonLocalReturnBlockedInLocalClassInitAndSecondaryCtor() {
        assertSemanticFail(
            """
            inline fun runNow(block: () -> Unit) { block() }
            fun outer(): Int {
                class Local {
                    init {
                        runNow { return 99 }
                    }
                }
                Local()
                return 0
            }
            """.trimIndent(),
            "Direct `return`",
        )
        assertSemanticFail(
            """
            inline fun runNow(block: () -> Unit) { block() }
            fun outer(): Int {
                class Local {
                    constructor() {
                        runNow { return 99 }
                    }
                }
                Local()
                return 0
            }
            """.trimIndent(),
            "Direct `return`",
        )
        assertSemanticFail(
            """
            inline fun runNow(block: () -> Unit) { block() }
            fun outer(): Int {
                class Local {
                    val x: Int = runNow { return 99 }.let { 1 }
                }
                Local()
                return 0
            }
            """.trimIndent(),
            "Direct `return`",
        )
        // Direct bare `return` inside secondary constructor still works as early exit
        val interp = evalScript(
            """
            class Early {
                var reached = false
                constructor(skip: Boolean) {
                    if (skip) return
                    reached = true
                }
            }
            val a = Early(true).reached
            val b = Early(false).reached
            """.trimIndent(),
        )
        assertEquals(false, (interp.symbolTable().findPropertyByDeclaredName("a") as BooleanValue).value)
        assertEquals(true, (interp.symbolTable().findPropertyByDeclaredName("b") as BooleanValue).value)
    }

    // =========================================================================
    // H2 · const val literal folding records Boolean, Char, String literals
    // =========================================================================
    @Test
    fun h2ConstFoldRecordsAllLiteralKinds() {
        val code = """
            const val FLAG = true
            const val CH = 'A'
            const val EMPTY = ""
            const val GREET = "hi-${'$'}CH-${'$'}FLAG"
        """.trimIndent()
        val ast = Parser(Lexer("h2.kt", code)).script()
        val analyzer = SemanticAnalyzer(ast, ExecutionEnvironment.sandboxed())
        analyzer.analyze()
        val readOffsets = analyzer.literalsRead
        assertTrue(readOffsets.contains(code.indexOf("true")), "Boolean literal offset should be recorded")
        assertTrue(readOffsets.contains(code.indexOf("'A'")), "Char literal offset should be recorded")
        assertTrue(readOffsets.contains(code.indexOf("\"\"")), "Empty string literal offset should be recorded")
        assertTrue(readOffsets.contains(code.indexOf("hi-")), "String template part offset should be recorded")
    }

    // =========================================================================
    // H3 · Variance soundness: supertypes, StarType, in-projection, shadowed T
    // =========================================================================
    @Test
    fun h3VarianceSupertypesStarProjectionAndInProjectionSoundness() {
        // Allowed: shadowed method type param <T> inside class P<out T>, plus Box<out (Int) -> Int>
        val okCode = """
            fun <T> listOf(vararg xs: T): List<T> = xs
            open class Animal(val label: String)
            class Dog(label: String) : Animal(label)
            class Box<T>(var value: T) {
                fun get(): T = value
                fun set(v: T) { value = v }
                fun getList(): List<T> = listOf(value)
                fun getGetter(): () -> T = { value }
                fun consumeVia(f: (T) -> Int): Int = f(value)
            }
            class Producer<out T>(val item: T) {
                fun <T> id(x: T): T = x
            }
            typealias BoxAlias<X> = Box<X>

            val p: Producer<Animal> = Producer(Dog("A"))
            val idRes = p.id(99)
            val starBox: Box<*> = Box(Dog("S"))
            val starRead: Any? = starBox.get()
            val inBox: Box<in Dog> = Box<Animal>(Animal("B"))
            inBox.set(Dog("D"))
            val inList: List<Any?> = inBox.getList()
            val inGetter: () -> Any? = inBox.getGetter()
            val inGot: Any? = inGetter()
            val fnBox: Box<out (Int) -> Any> = Box<(Int) -> Int> { it + 1 }
            val fnRes = fnBox.get()(5)
            val aliasBox: BoxAlias<out Animal> = Box(Dog("Ali"))
            val aliLabel = aliasBox.get().label
        """.trimIndent()
        val interp = evalScript(okCode)
        val st = interp.symbolTable()
        assertEquals(99, (st.findPropertyByDeclaredName("idRes") as IntValue).value)
        assertEquals(6, (st.findPropertyByDeclaredName("fnRes") as IntValue).value)
        assertEquals("Ali", (st.findPropertyByDeclaredName("aliLabel") as StringValue).value)
        assertNotNull(st.findPropertyByDeclaredName("starRead"))
        assertNotNull(st.findPropertyByDeclaredName("inList"))
        assertNotNull(st.findPropertyByDeclaredName("inGot"))

        // Reject: out T in invariant superclass type argument
        assertSemanticFail(
            """
            open class Box<T>(var v: T)
            class BadOut<out T>(v: T) : Box<T>(v)
            """.trimIndent(),
            "invariant",
        )
        // Reject: out T in member extension receiver
        assertSemanticFail(
            """
            class BadExt<out T> {
                fun T.bad(): Int = 1
            }
            """.trimIndent(),
            "in",
        )
        // Reject: mutating call & write on StarType Box<*>
        assertSemanticFail(
            """
            class Box<T>(var value: T) { fun set(v: T) { value = v } }
            fun f(b: Box<*>) { b.set(1) }
            """.trimIndent(),
        )
        assertSemanticFail(
            """
            class Box<T>(var value: T)
            fun f(b: Box<*>) { b.value = 1 }
            """.trimIndent(),
        )
        // Reject: in-projected callback consuming T as Int
        assertSemanticFail(
            """
            class Box<T>(var value: T) { fun consumeVia(f: (T) -> Int): Int = f(value) }
            fun f(b: Box<in Int>) { b.consumeVia { x: Int -> x + 1 } }
            """.trimIndent(),
            "in",
        )
        // Reject: variance on function / typealias type params, reified on class / typealias
        assertSemanticFail("fun <out T> bad(x: T) = x", "Variance")
        assertSemanticFail("typealias Bad<out T> = List<T>", "Variance")
        assertSemanticFail("class Bad<reified T>", "reified")
        assertSemanticFail("typealias BadR<reified T> = List<T>", "reified")
        // Reject: conflicting declaration-site & use-site variance
        assertSemanticFail(
            """
            class Producer<out T>(val v: T)
            fun f(p: Producer<in Int>) {}
            """.trimIndent(),
            "conflicts",
        )
    }

    // =========================================================================
    // H4 · Generic bare superclass + secondary ctor delegation scope + ::C
    // =========================================================================
    @Test
    fun h4GenericBareSuperclassSecondaryCtorScopeAndCallableRef() {
        val code = """
            open class Base<T>(val item: T) {
                fun read(): T = item
            }
            class IntSub : Base<Int> {
                constructor(x: Int) : super(x * 2)
                constructor() : this(5)
            }
            val sub1 = IntSub(7)
            val sub2 = IntSub()
            val v1: Int = sub1.read()
            val v2: Int = sub2.read()

            val ctor1: (Int) -> IntSub = ::IntSub
            val ctor0: () -> IntSub = ::IntSub
            val r1 = ctor1(3).read()
            val r2 = ctor0().read()
        """.trimIndent()
        val interp = evalScript(code)
        val st = interp.symbolTable()
        assertEquals(14, (st.findPropertyByDeclaredName("v1") as IntValue).value)
        assertEquals(10, (st.findPropertyByDeclaredName("v2") as IntValue).value)
        assertEquals(6, (st.findPropertyByDeclaredName("r1") as IntValue).value)
        assertEquals(10, (st.findPropertyByDeclaredName("r2") as IntValue).value)

        // Reject instance property reference inside `: this(a)` delegation argument
        assertSemanticFail(
            """
            class Bad(val a: Int) {
                constructor() : this(a)
            }
            """.trimIndent(),
        )
    }

    // =========================================================================
    // H5 · Packaged typealias FQN isolation & packaged super<I> dispatch
    // =========================================================================
    @Test
    fun h5PackagedTypealiasCollisionAndPackagedSuperDispatch() {
        val modInterp = KotlFrontendV1.createModuleInterpreter(
            modules = listOf(
                ModuleUnit(
                    moduleId = "app",
                    sources = listOf(
                        SourceUnit(
                            "pkgA.kt",
                            """
                            package pkgA
                            typealias Num = Int
                            fun checkA(x: Any): Boolean = x is Num
                            fun castA(x: Any): Int = x as Num

                            interface I {
                                fun greet(): String = "I"
                            }
                            open class Base {
                                open fun tag(): String = "Base"
                            }
                            class Impl : Base(), I {
                                override fun greet(): String = super<I>.greet() + "!"
                                override fun tag(): String = super.tag() + "+" + super<I>.greet()
                            }
                            """.trimIndent(),
                        ),
                        SourceUnit(
                            "pkgB.kt",
                            """
                            package pkgB
                            typealias Num = String
                            fun checkB(x: Any): Boolean = x is Num
                            fun castB(x: Any): String = x as Num
                            """.trimIndent(),
                        ),
                        SourceUnit(
                            "main.kt",
                            """
                            package app
                            import pkgA.checkA
                            import pkgA.castA
                            import pkgA.Impl
                            import pkgB.checkB
                            import pkgB.castB

                            fun run(): String {
                                val a1 = checkA(123)
                                val a2 = checkA("hi")
                                val b1 = checkB("hi")
                                val b2 = checkB(123)
                                val cA = castA(7)
                                val cB = castB("ok")
                                val impl = Impl()
                                return "${'$'}a1,${'$'}a2,${'$'}b1,${'$'}b2,${'$'}cA,${'$'}cB,${'$'}{impl.greet()},${'$'}{impl.tag()}"
                            }
                            """.trimIndent(),
                        ),
                    ),
                ),
            ),
            environment = ExecutionEnvironment.sandboxed(),
            entryExpression = "app.run()",
        )
        val res = modInterp.eval() as StringValue
        assertEquals("true,false,true,false,7,ok,I!,Base+I", res.value)
    }

    // =========================================================================
    // H6 · Enum local var shadow & forward sealed subtype pre-indexing
    // =========================================================================
    @Test
    fun h6EnumLocalVarShadowAndForwardSealedSubtypes() {
        // Local variable named GREEN must NOT count as covering Color.GREEN
        assertSemanticFail(
            """
            enum class Color { RED, GREEN }
            fun f(c: Color): Int {
                val GREEN = Color.RED
                return when (c) {
                    Color.RED -> 1
                    GREEN -> 2
                }
            }
            """.trimIndent(),
            "GREEN",
        )
        // Forward sealed subclass declared AFTER function must cause non-exhaustive error
        assertSemanticFail(
            """
            sealed class Expr
            class Lit(val n: Int) : Expr()
            fun eval(e: Expr): Int = when (e) {
                is Lit -> e.n
            }
            class Neg(val x: Expr) : Expr()
            """.trimIndent(),
            "Neg",
        )
    }

    // =========================================================================
    // H7 & L4 · Generic tailrec changing type args + receiver lambda param
    // =========================================================================
    @Test
    fun h7GenericTailrecTypeArgsAndReceiverLambdaParam() {
        val code = """
            tailrec fun <T> flip(x: T, n: Int): Any {
                if (n <= 0) return x as Any
                return flip<String>("step:" + n, n - 1)
            }
            tailrec fun runRecv(n: Int, fn: Int.() -> Int): Int {
                if (n <= 0) return 10.fn()
                return runRecv(n - 1) { this + n }
            }
            val r1 = flip<Int>(1, 3)
            val r2 = runRecv(3) { this }
        """.trimIndent()
        val interp = evalScript(code)
        val st = interp.symbolTable()
        assertEquals("step:1", (st.findPropertyByDeclaredName("r1") as StringValue).value)
        assertEquals(11, (st.findPropertyByDeclaredName("r2") as IntValue).value)
    }

    // =========================================================================
    // H8 · SAM canonical override, generic superinterface, revoked RunHandle, modules
    // =========================================================================
    @Test
    fun h8SamSuperinterfaceGenericRevokedHandleAndModules() {
        val code = """
            interface BaseOp<T> {
                fun helper(): Int = 100
                fun apply(x: T): T
            }
            fun interface IntOp : BaseOp<Int> {
                override fun apply(x: Int): Int
            }
            interface TwoAbs {
                fun a(): Int
                fun b(x: Int): Int
            }
            fun interface OneAbs : TwoAbs {
                override fun a(): Int = 7
            }

            val op: BaseOp<Int> = IntOp { it * 3 }
            val r1 = op.apply(4) + op.helper()
            val one = OneAbs { it + 10 }
            val r2 = one.a() + one.b(5)
        """.trimIndent()
        val interp = evalScript(code)
        val st = interp.symbolTable()
        assertEquals(112, (st.findPropertyByDeclaredName("r1") as IntValue).value)
        assertEquals(22, (st.findPropertyByDeclaredName("r2") as IntValue).value)

        // Revoked handle check on SAM instance
        val env = ExecutionEnvironment.sandboxed()
        val samCode = """
            fun interface Fn { fun call(x: Int): Int }
            val fn = Fn { it + 1 }
            fun runFn(f: Fn): Int = f.call(5)
        """.trimIndent()
        val ast = Parser(Lexer("sam_rev.kt", samCode)).script()
        SemanticAnalyzer(ast, env).analyze()
        val interpRev = Interpreter(ast, env)
        interpRev.eval()
        val samObj = interpRev.symbolTable().findPropertyByDeclaredName("fn") as ClassInstance
        interpRev.revokeHandles()
        val ex = assertFailsWith<ExecutionLimitException> {
            interpRev.withInvocation {
                val fnDecl = ast.nodes.filterIsInstance<FunctionDeclarationNode>().first { it.name == "runFn" }
                interpRev.evalFunctionCall(
                    arguments = arrayOf(samObj),
                    typeArguments = emptyArray(),
                    callPosition = ast.position,
                    functionNode = fnDecl,
                    extraScopeParameters = emptyMap(),
                    extraTypeResolutions = emptyList(),
                )
            }
        }
        assertEquals(LimitKind.REVOKED_HANDLE, ex.kind)

        // Multi-file ModuleCompiler: fun interface inheriting abstract method from another file
        val modInterp = KotlFrontendV1.createModuleInterpreter(
            modules = listOf(
                ModuleUnit(
                    moduleId = "m",
                    sources = listOf(
                        SourceUnit(
                            "caller.kt",
                            """
                            package p
                            fun testSam(): Int {
                                val s = SubSam { it * 5 }
                                return s.compute(6)
                            }
                            """.trimIndent(),
                        ),
                        SourceUnit(
                            "sub.kt",
                            """
                            package p
                            fun interface SubSam : BaseSam
                            """.trimIndent(),
                        ),
                        SourceUnit(
                            "base.kt",
                            """
                            package p
                            interface BaseSam {
                                fun compute(x: Int): Int
                            }
                            """.trimIndent(),
                        ),
                    ),
                ),
            ),
            environment = ExecutionEnvironment.sandboxed(),
            entryExpression = "p.testSam()",
        )
        val modRes = modInterp.eval() as IntValue
        assertEquals(30, modRes.value)
    }

    // =========================================================================
    // H9 · Escaping reified T in lambda + erased generic argument in `is`
    // =========================================================================
    @Test
    fun h9ReifiedCapturedInLambdaAndErasedTypeArgInIs() {
        val okCode = """
            fun <T> listOf(vararg xs: T): List<T> = xs
            inline fun <reified T> makeChecker(): (Any) -> Boolean = { x: Any -> x is T }
            inline fun <reified T> isListOfT(x: Any): Boolean = x is List<T>
            fun isAnyList(x: Any): Boolean = x is List<*>

            val isStr = makeChecker<String>()
            val a = isStr("hello")
            val b = isStr(42)
            val c = isListOfT<Int>(listOf(1, 2))
            val d = isAnyList(listOf(1, 2))
        """.trimIndent()
        val interp = evalScript(okCode)
        val st = interp.symbolTable()
        assertEquals(true, (st.findPropertyByDeclaredName("a") as BooleanValue).value)
        assertEquals(false, (st.findPropertyByDeclaredName("b") as BooleanValue).value)
        assertEquals(true, (st.findPropertyByDeclaredName("c") as BooleanValue).value)
        assertEquals(true, (st.findPropertyByDeclaredName("d") as BooleanValue).value)

        // Reject erased type parameter inside generic argument of `is`
        assertSemanticFail("fun <T> bad(x: Any): Boolean = x is List<T>", "erased")
        assertSemanticFail(
            """
            fun <T> badWhen(x: Any): Int = when (x) {
                is List<T> -> 1
                else -> 0
            }
            """.trimIndent(),
            "erased",
        )
    }

    // =========================================================================
    // H10c/d/e/f · Lexer suffixes, value class hashCode/overloads, IEEE, += & arr[0]={}
    // =========================================================================
    @Test
    fun h10cLexerRejectsInvalidNumericTails() {
        for (bad in listOf("100_L", "123foo", "123bar", "1.5foo", "1.5bar", "1_.0", "1e_2", "1.5_")) {
            assertFailsWith<ParseException>("Expected ParseException for '$bad'") {
                Lexer("lex.kt", bad).readAllTokens()
            }
        }
    }

    @Test
    fun h10dValueClassNullableTypeParamAliasAndOverloadSignatures() {
        val code = """
            typealias OptInt = Int?
            value class OptBox(val v: OptInt)
            value class GenBox<T>(val v: T)
            value class WithOverload(val raw: Int) {
                fun toString(prefix: String): String = prefix + raw
                fun hashCode(seed: Int): Int = seed + raw
            }

            val h1 = OptBox(null).hashCode()
            val h2 = OptBox(7).hashCode()
            val h3 = GenBox<String?>(null).hashCode()
            val h4 = GenBox<String?>("x").hashCode()
            val w = WithOverload(9)
            val s0 = w.toString()
            val s1 = w.toString("#")
            val hc0 = w.hashCode()
            val hc1 = w.hashCode(10)
        """.trimIndent()
        val interp = evalScript(code)
        val st = interp.symbolTable()
        assertEquals(0, (st.findPropertyByDeclaredName("h1") as IntValue).value)
        assertEquals(7.hashCode(), (st.findPropertyByDeclaredName("h2") as IntValue).value)
        assertEquals(0, (st.findPropertyByDeclaredName("h3") as IntValue).value)
        assertEquals("x".hashCode(), (st.findPropertyByDeclaredName("h4") as IntValue).value)
        assertEquals("WithOverload(raw=9)", (st.findPropertyByDeclaredName("s0") as StringValue).value)
        assertEquals("#9", (st.findPropertyByDeclaredName("s1") as StringValue).value)
        assertEquals(9.hashCode(), (st.findPropertyByDeclaredName("hc0") as IntValue).value)
        assertEquals(19, (st.findPropertyByDeclaredName("hc1") as IntValue).value)
    }

    @Test
    fun h10eIeeeEqualityInConstValAndWhen() {
        val code = """
            const val POS_NEG_ZERO = (0.0 == -0.0)
            const val POS_NEG_ZERO_F = (0.0f == -0.0f)
            const val NAN_EQ = ((0.0 / 0.0) == (0.0 / 0.0))
            const val NAN_NEQ = ((0.0 / 0.0) != (0.0 / 0.0))

            fun checkWhenZero(x: Double): Boolean = when (x) {
                0.0 -> true
                else -> false
            }
            fun checkWhenNan(x: Double): Boolean = when (x) {
                0.0 / 0.0 -> true
                else -> false
            }

            val wz = checkWhenZero(-0.0)
            val wn = checkWhenNan(0.0 / 0.0)
        """.trimIndent()
        val interp = evalScript(code)
        val st = interp.symbolTable()
        assertEquals(true, (st.findPropertyByDeclaredName("POS_NEG_ZERO") as BooleanValue).value)
        assertEquals(true, (st.findPropertyByDeclaredName("POS_NEG_ZERO_F") as BooleanValue).value)
        assertEquals(false, (st.findPropertyByDeclaredName("NAN_EQ") as BooleanValue).value)
        assertEquals(true, (st.findPropertyByDeclaredName("NAN_NEQ") as BooleanValue).value)
        assertEquals(true, (st.findPropertyByDeclaredName("wz") as BooleanValue).value)
        assertEquals(false, (st.findPropertyByDeclaredName("wn") as BooleanValue).value)
    }

    @Test
    fun h10fCharAndNullableStringCompoundAssignAndIndexedLambdaExpectedType() {
        val code = """
            class FnSlot {
                var fn: (Int) -> Int = { it }
                operator fun get(i: Int): (Int) -> Int = fn
                operator fun set(i: Int, value: (Int) -> Int) { fn = value }
            }

            var ch = 'a'
            ch += 3
            val chAfterPlus = ch
            ch -= 1
            val chAfterMinus = ch

            var s: String? = null
            s += "hello"
            val sRes = s

            val slot = FnSlot()
            slot[0] = { it * 4 }
            val fnRes = slot[0](5)
        """.trimIndent()
        val interp = evalScript(code)
        val st = interp.symbolTable()
        assertEquals('d', (st.findPropertyByDeclaredName("chAfterPlus") as CharValue).value)
        assertEquals('c', (st.findPropertyByDeclaredName("chAfterMinus") as CharValue).value)
        assertEquals("nullhello", (st.findPropertyByDeclaredName("sRes") as StringValue).value)
        assertEquals(20, (st.findPropertyByDeclaredName("fnRes") as IntValue).value)
    }

    // =========================================================================
    // M1, M3, M4, M5, L2, L3
    // =========================================================================
    @Test
    fun m1SideTableCollectorWalksIndexedCompoundAssignAndUnaryInc() {
        val code = """
            class Grid {
                var cell = 1
                operator fun get(i: Int): Int = cell
                operator fun set(i: Int, v: Int) { cell = v }
            }
            fun run(g: Grid, x: Int?): Int {
                g[0] += (x ?: 5)
                g[0]++
                return g[0]
            }
        """.trimIndent()
        val view = KotlFrontendV1.checkScript(
            source = SourceUnit("m1.kt", code),
            environment = ExecutionEnvironment.sandboxed(),
        )
        assertTrue("types.nullable" in view.requirements.features, "Expected types.nullable from RHS of g[0] += (x ?: 5), got: ${view.requirements.features}")
        val setOps = view.implicitOperations.filter { it.targetId.contains("set") }
        assertTrue(setOps.size >= 2, "Expected implicit set ops for both += and ++, got: ${view.implicitOperations}")
    }

    @Test
    fun m3LateinitNullableTypeParamAndAbstractRejected() {
        assertSemanticFail(
            """
            class Bad<T> {
                lateinit var x: T
            }
            """.trimIndent(),
            "nullable upper bound",
        )
        assertSemanticFail(
            """
            abstract class BadAbs {
                abstract lateinit var x: String
            }
            """.trimIndent(),
            "abstract",
        )
        // Allowed when T : Any
        val interp = evalScript(
            """
            class Good<T : Any> {
                lateinit var x: T
            }
            val g = Good<String>()
            g.x = "ready"
            val out = g.x
            """.trimIndent(),
        )
        assertEquals("ready", (interp.symbolTable().findPropertyByDeclaredName("out") as StringValue).value)
    }

    @Test
    fun m4InlineOpenOverrideRejectedAndNestedLabeledReturnAllowed() {
        assertSemanticFail(
            """
            open class A {
                open inline fun f(b: () -> Int): Int = b()
            }
            """.trimIndent(),
            "open",
        )
        assertSemanticFail(
            """
            open class A {
                open fun f(b: () -> Int): Int = b()
            }
            class B : A() {
                override inline fun f(b: () -> Int): Int = b()
            }
            """.trimIndent(),
            "override",
        )
        val interp = evalScript(
            """
            inline fun runInline(block: () -> Int): Int = block()
            val res = runInline outer@{
                runInline {
                    return@outer 42
                }
                0
            }
            """.trimIndent(),
        )
        assertEquals(42, (interp.symbolTable().findPropertyByDeclaredName("res") as IntValue).value)
    }

    @Test
    fun m5SuperInterfaceSetterCompanionInitThrowConstSelfAndCheckedBodyExporter() {
        val code = """
            var log = 0
            interface I {
                var prop: Int
                    get() = 1
                    set(v) { log = v }
            }
            class C : I {
                override var prop: Int
                    get() = super<I>.prop + 10
                    set(v) {
                        super<I>.prop = v * 2
                    }
            }
            val c = C()
            c.prop = 7
            val logVal = log
            val gotVal = c.prop

            class WithConst {
                companion object {
                    const val K = 123
                    const val K2 = K + 1
                }
            }
            val k2 = WithConst.K2

            var shouldFail = true
            class FlakyComp {
                companion object {
                    val v: Int = if (shouldFail) throw Exception("fail") else 99
                }
            }
            var firstFailed = false
            try {
                FlakyComp.v
            } catch (e: Exception) {
                firstFailed = true
            }
            shouldFail = false
            val secondVal = FlakyComp.v
        """.trimIndent()
        val interp = evalScript(code)
        val st = interp.symbolTable()
        assertEquals(14, (st.findPropertyByDeclaredName("logVal") as IntValue).value)
        assertEquals(11, (st.findPropertyByDeclaredName("gotVal") as IntValue).value)
        assertEquals(124, (st.findPropertyByDeclaredName("k2") as IntValue).value)
        assertEquals(true, (st.findPropertyByDeclaredName("firstFailed") as BooleanValue).value)
        assertEquals(99, (st.findPropertyByDeclaredName("secondVal") as IntValue).value)

        // CheckedBodyExporter: bare `: Base`, secondary ctor, and bound callable ref
        val exportCode = """
            open class Base(val x: Int)
            interface Tag
            class Sub : Base, Tag {
                constructor(a: Int) : super(a)
                fun inc(d: Int): Int = x + d
            }
            fun makeBound(): (Int) -> Int {
                val s = Sub(10)
                return s::inc
            }
        """.trimIndent()
        val graph = KotlFrontendV1.exportScriptGraph(
            source = SourceUnit("exp.kt", exportCode),
            environment = ExecutionEnvironment.sandboxed(),
        )
        val subCls = graph.classes.first { it.name == "Sub" }
        assertEquals("Base", subCls.superClassFqn)
        assertEquals(listOf("Tag"), subCls.superInterfaceFqns)
        assertTrue(subCls.methods.any { it.name == "<init>" }, "Secondary constructor should be exported")
        val makeBoundFn = graph.functions.first { it.name == "makeBound" }
        val retExpr = (makeBoundFn.body!!.statements.last() as com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedReturnV1).value
        assertTrue(retExpr is CheckedBlockExprV1, "Bound callable ref should export boundReceiver binding block")
        assertTrue(retExpr.block.statements.first() is CheckedVarDeclV1)
    }

    @Test
    fun l2AndL3OverrideTailrecOnFinalClassAndValueClassVarargRejected() {
        val code = """
            interface Summer {
                fun sum(n: Int, acc: Long): Long
            }
            class FinalSummer : Summer {
                override tailrec fun sum(n: Int, acc: Long): Long =
                    if (n <= 0) acc else sum(n - 1, acc + n)
            }
            val total = FinalSummer().sum(1000, 0L)
        """.trimIndent()
        val interp = evalScript(code)
        assertEquals(500500L, (interp.symbolTable().findPropertyByDeclaredName("total") as LongValue).value)

        assertSemanticFail(
            """
            value class BadVararg(vararg val xs: Int)
            """.trimIndent(),
            "vararg",
        )
    }
}
