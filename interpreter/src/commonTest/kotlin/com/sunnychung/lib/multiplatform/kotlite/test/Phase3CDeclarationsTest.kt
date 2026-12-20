package com.sunnychung.lib.multiplatform.kotlite.test

import com.sunnychung.lib.multiplatform.kotlite.Interpreter
import com.sunnychung.lib.multiplatform.kotlite.KotliteInterpreter
import com.sunnychung.lib.multiplatform.kotlite.Parser
import com.sunnychung.lib.multiplatform.kotlite.SemanticAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.error.EvaluateRuntimeException
import com.sunnychung.lib.multiplatform.kotlite.error.ParseException
import com.sunnychung.lib.multiplatform.kotlite.error.SemanticException
import com.sunnychung.lib.multiplatform.kotlite.lexer.Lexer
import com.sunnychung.lib.multiplatform.kotlite.model.BooleanValue
import com.sunnychung.lib.multiplatform.kotlite.model.CharValue
import com.sunnychung.lib.multiplatform.kotlite.model.DoubleValue
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.FloatValue
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.LongValue
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import com.sunnychung.lib.multiplatform.kotlite.model.UIntValue
import com.sunnychung.lib.multiplatform.kotlite.model.ULongValue
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.DeclarationKind
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.LiteralDependencyKind
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Phase 3C · Declarations conformance, tooling (SideTableCollector + CheckedBodyExporter),
 * and counterexample tests across JVM and Wasm/d8.
 */
class Phase3CDeclarationsTest {

    private fun evalScript(code: String, env: ExecutionEnvironment = ExecutionEnvironment.sandboxed()): Interpreter {
        val parser = Parser(Lexer("phase3c.kt", code))
        val ast = parser.script()
        SemanticAnalyzer(ast, env).analyze()
        return Interpreter(ast, env).also { it.eval() }
    }

    private fun assertSemanticFail(code: String, expectedSubstring: String? = null) {
        val ex = assertFailsWith<SemanticException> {
            val ast = Parser(Lexer("phase3c_err.kt", code)).script()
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
            val ast = Parser(Lexer("phase3c_err.kt", code)).script()
            SemanticAnalyzer(ast, ExecutionEnvironment.sandboxed()).analyze()
        }
        assertTrue(
            err is ParseException || err is SemanticException,
            "Expected ParseException or SemanticException, got ${err::class.simpleName}: ${err.message}",
        )
    }

    // =========================================================================
    // 1. const val
    // =========================================================================

    @Test
    fun constValTopLevelObjectCompanionFoldingAndLiteralsRead() {
        val code = """
            const val BASE: Int = 10
            const val SHIFTED = (BASE shl 2) + 5
            const val NEG = -SHIFTED
            const val LONG_C = 100L * 3L - 1L
            const val DBL_C = 1.5 + 2.25
            const val FLT_C = 2.0f * 3.5f
            const val UINT_C = 10u + 5u
            const val ULONG_C = 100uL + 23uL
            const val BOOL_C = (BASE < 20) && !(BASE == 0)
            const val CHAR_C = 'Z'
            const val STR_C = "base=" + BASE + ",shifted=${'$'}SHIFTED,sum=${'$'}{BASE + 1}"

            object Config {
                const val PORT = 8080
                const val LABEL = "p:${'$'}PORT"
            }

            class Service {
                companion object {
                    const val VERSION = 3
                    const val TAG = "v${'$'}VERSION"
                }
                fun info(): String = "${'$'}TAG:${'$'}{Config.LABEL}:${'$'}SHIFTED"
            }

            val outNeg = NEG
            val outLong = LONG_C
            val outDbl = DBL_C
            val outFlt = FLT_C
            val outUInt = UINT_C
            val outULong = ULONG_C
            val outBool = BOOL_C
            val outChar = CHAR_C
            val outStr = STR_C
            val outInfo = Service().info()
            val outPort = Config.PORT
            val outVer = Service.VERSION
        """.trimIndent()

        val env = ExecutionEnvironment.sandboxed()
        val parser = Parser(Lexer("const_val.kt", code))
        val ast = parser.script()
        val analyzer = SemanticAnalyzer(ast, env)
        analyzer.analyze()

        // Every folded numeric literal offset MUST be in literalsRead so stale folded values are invalidated on edit!
        for (litText in listOf("10", "2", "5", "100L", "3L", "1L", "1.5", "2.25", "8080")) {
            val offset = code.indexOf(litText)
            assertTrue(offset >= 0, "Sanity: could not locate literal '$litText'")
            assertTrue(
                offset in analyzer.literalsRead,
                "Folded numeric literal '$litText' at offset $offset MUST be recorded in analyzer.literalsRead",
            )
        }

        // Verify SideTableCollector records syntax.const-val + CONSTANT_FOLD dependencies, and CheckedBodyExporter works.
        val view = KotlFrontendV1.checkScript(SourceUnit("const_val.kt", code), env)
        assertTrue("syntax.const-val" in view.requirements.features, "Expected syntax.const-val feature")
        val foldedOffsets = view.literalDependencies
            .filter { it.kind == LiteralDependencyKind.CONSTANT_FOLD }
            .map { it.offset }
            .toSet()
        assertTrue(code.indexOf("10") in foldedOffsets, "Expected CONSTANT_FOLD dependency for '10'")
        assertTrue(code.indexOf("8080") in foldedOffsets, "Expected CONSTANT_FOLD dependency for '8080'")
        assertTrue(KotlFrontendV1.exportScriptGraph(SourceUnit("const_val.kt", code), env).programView.declarations.isNotEmpty())

        val interp = Interpreter(ast, env).also { it.eval() }
        val st = interp.callStack.currentSymbolTable()
        assertEquals(-45, (st.findPropertyByDeclaredName("outNeg") as IntValue).value)
        assertEquals(299L, (st.findPropertyByDeclaredName("outLong") as LongValue).value)
        assertEquals(3.75, (st.findPropertyByDeclaredName("outDbl") as DoubleValue).value)
        assertEquals(7.0f, (st.findPropertyByDeclaredName("outFlt") as FloatValue).value)
        assertEquals(15u, (st.findPropertyByDeclaredName("outUInt") as UIntValue).value)
        assertEquals(123uL, (st.findPropertyByDeclaredName("outULong") as ULongValue).value)
        assertEquals(true, (st.findPropertyByDeclaredName("outBool") as BooleanValue).value)
        assertEquals('Z', (st.findPropertyByDeclaredName("outChar") as CharValue).value)
        assertEquals("base=10,shifted=45,sum=11", (st.findPropertyByDeclaredName("outStr") as StringValue).value)
        assertEquals("v3:p:8080:45", (st.findPropertyByDeclaredName("outInfo") as StringValue).value)
        assertEquals(8080, (st.findPropertyByDeclaredName("outPort") as IntValue).value)
        assertEquals(3, (st.findPropertyByDeclaredName("outVer") as IntValue).value)
    }

    @Test
    fun constValWorksAcrossModuleFiles() {
        val env = ExecutionEnvironment.sandboxed()
        val modules = listOf(
            ModuleUnit(
                "m",
                listOf(
                    SourceUnit(
                        "consts.kt",
                        """
                            package cfg
                            const val BASE = 20
                            object Limits {
                                const val MAX = BASE * 2 + 2
                            }
                        """.trimIndent(),
                    ),
                    SourceUnit(
                        "use.kt",
                        """
                            package app
                            import cfg.BASE
                            import cfg.Limits
                            const val DERIVED = BASE + Limits.MAX
                            fun answer(): Int = DERIVED
                        """.trimIndent(),
                    ),
                ),
            ),
        )
        val view = KotlFrontendV1.checkModules(modules, env, entryExpression = "app.answer()")
        assertTrue("syntax.const-val" in view.requirements.features)
        assertTrue(KotlFrontendV1.exportModuleGraph(modules, env, entryExpression = "app.answer()").programView.declarations.isNotEmpty())
        val res = KotlFrontendV1.createModuleInterpreter(modules, env, entryExpression = "app.answer()").eval() as IntValue
        assertEquals(62, res.value)
    }

    @Test
    fun constValCounterexamplesRejected() {
        // const var is illegal
        assertParseOrSemanticFail("const var X = 1")
        // non-constant initializer (function call)
        assertSemanticFail("fun getVal(): Int = 1\nconst val X = getVal()")
        // referencing non-const val
        assertSemanticFail("val a = 1\nconst val X = a + 1")
        // Any type forbidden
        assertSemanticFail("const val X: Any = 1")
        // Nullable type forbidden
        assertSemanticFail("const val X: Int? = 1")
        assertSemanticFail("const val X: String? = \"hi\"")
        // const val inside function forbidden
        assertParseOrSemanticFail("fun f() { const val X = 1 }")
        // const val inside regular class (outside companion) forbidden
        assertSemanticFail("class C { const val X = 1 }")
        // const val without initializer forbidden
        assertSemanticFail("const val X: Int")
        // division by zero during constant folding
        assertSemanticFail("const val X = 10 / 0")
    }

    // =========================================================================
    // 2. typealias
    // =========================================================================

    @Test
    fun typealiasSimpleGenericFunctionNullabilityCtorIsAsAndModules() {
        val code = """
            class Point(val x: Int, val y: Int)
            class Box<T>(val value: T)

            typealias Score = Int
            typealias OptInt = Int?
            typealias Pt = Point
            typealias PairOf<T> = Pair<T, T>
            typealias IntPair<V> = Pair<Int, V>
            typealias IntBox = Box<Int>
            typealias Reducer = (Int, Int) -> Int

            fun addScores(a: Score, b: Score, op: Reducer): Score = op(a, b)

            val s: Score = addScores(10, 32) { a, b -> a + b }
            val n1: OptInt? = null
            val n2: OptInt = 7
            val p = Pt(3, 4)
            val isPt = (p as Any) is Pt
            val castPt = (p as Any) as Pt
            val pp: PairOf<Int> = PairOf(11, 22)
            val ip: IntPair<String> = IntPair(5, "ok")
            val ib: IntBox = IntBox(99)
            val total = s + (n1 ?: 0) + (n2 ?: 0) + castPt.x + castPt.y + pp.first + pp.second + ip.first + ib.value
            val tag = ip.second
        """.trimIndent()

        val env = ExecutionEnvironment.sandboxed()
        val view = KotlFrontendV1.checkScript(SourceUnit("alias.kt", code), env)
        assertTrue("syntax.typealias" in view.requirements.features, "Expected syntax.typealias feature")
        assertTrue(
            view.declarations.any { it.kind == DeclarationKind.TYPEALIAS && it.name == "PairOf" },
            "Expected DeclarationKind.TYPEALIAS for PairOf",
        )
        assertTrue(KotlFrontendV1.exportScriptGraph(SourceUnit("alias.kt", code), env).programView.declarations.isNotEmpty())

        val interp = evalScript(code, env)
        val st = interp.callStack.currentSymbolTable()
        assertEquals(true, (st.findPropertyByDeclaredName("isPt") as BooleanValue).value)
        // 42 + 0 + 7 + 3 + 4 + 11 + 22 + 5 + 99 = 193
        assertEquals(193, (st.findPropertyByDeclaredName("total") as IntValue).value)
        assertEquals("ok", (st.findPropertyByDeclaredName("tag") as StringValue).value)
    }

    @Test
    fun typealiasAcrossModulesAndVisibilityEnforced() {
        val env = ExecutionEnvironment.sandboxed()
        val okModules = listOf(
            ModuleUnit(
                "lib",
                listOf(
                    SourceUnit(
                        "types.kt",
                        """
                            package lib
                            class Vec(val x: Int, val y: Int)
                            typealias Vec2 = Vec
                            private typealias SecretVec = Vec
                            internal typealias InternalVec = Vec
                            fun makeSecret(): Int = SecretVec(2, 3).x
                        """.trimIndent(),
                    ),
                ),
            ),
            ModuleUnit(
                "app",
                dependencies = listOf("lib"),
                sources = listOf(
                    SourceUnit(
                        "main.kt",
                        """
                            package app
                            import lib.Vec2
                            import lib.makeSecret
                            fun run(): Int {
                                val v: Vec2 = Vec2(10, 30)
                                return v.x + v.y + makeSecret()
                            }
                        """.trimIndent(),
                    ),
                ),
            ),
        )
        val res = KotlFrontendV1.createModuleInterpreter(okModules, env, entryExpression = "app.run()").eval() as IntValue
        assertEquals(42, res.value)

        // Private typealias denied across files
        val privateViolation = listOf(
            ModuleUnit(
                "m",
                listOf(
                    SourceUnit("a.kt", "package p\nclass C\nprivate typealias Hidden = C"),
                    SourceUnit("b.kt", "package p\nfun bad(x: Hidden) {}"),
                ),
            ),
        )
        assertFailsWith<SemanticException> { KotlFrontendV1.checkModules(privateViolation, env) }

        // Internal typealias denied across modules
        val internalViolation = listOf(
            ModuleUnit("modA", listOf(SourceUnit("a.kt", "package p\nclass C\ninternal typealias ModOnly = C"))),
            ModuleUnit("modB", dependencies = listOf("modA"), sources = listOf(SourceUnit("b.kt", "package q\nimport p.ModOnly\nfun bad(x: ModOnly) {}"))),
        )
        assertFailsWith<SemanticException> { KotlFrontendV1.checkModules(internalViolation, env) }
    }

    @Test
    fun typealiasCounterexamplesRejected() {
        // Direct cycle
        assertSemanticFail("typealias A = A\nval x: A? = null")
        // Mutual cycle
        assertSemanticFail("typealias A = B\ntypealias B = A\nval x: A? = null")
        // Transitive cycle
        assertSemanticFail("typealias A = B\ntypealias B = C\ntypealias C = A\nval x: A? = null")
        // Wrong type-arg arity (too many)
        assertSemanticFail("typealias PairOf<T> = Pair<T, T>\nval p: PairOf<Int, Int>? = null")
        // Wrong type-arg arity (missing / bare generic alias)
        assertSemanticFail("typealias PairOf<T> = Pair<T, T>\nval p: PairOf? = null")
        // Extra type args on non-generic alias
        assertSemanticFail("typealias Score = Int\nval s: Score<Int>? = null")
        // Local typealias inside function forbidden
        assertParseOrSemanticFail("fun f() { typealias Local = Int }")
        // Nested typealias inside class forbidden
        assertParseOrSemanticFail("class C { typealias Inner = Int }")
    }

    // =========================================================================
    // 3. Interface properties, default methods & conflicting defaults
    // =========================================================================

    @Test
    fun interfacePropertiesDefaultMethodsAndSuperDisambiguation() {
        val code = """
            interface Named {
                val id: Int
                var nickname: String
                val label: String
                    get() = "${'$'}{nickname}#${'$'}id"
                fun describe(): String = "Named(${'$'}label)"
                fun prefix(): String {
                    return "[${'$'}id]"
                }
            }

            class User(override val id: Int, override var nickname: String) : Named

            interface Left {
                val tag: String get() = "L"
                fun greet(): String = "hello-L"
            }

            interface Right {
                val tag: String get() = "R"
                fun greet(): String = "hello-R"
            }

            class Combined : Left, Right {
                override val tag: String
                    get() = super<Left>.tag + "+" + super<Right>.tag
                override fun greet(): String = super<Left>.greet() + "/" + super<Right>.greet()
            }

            // Diamond inheritance: single concrete provider in Root -> NO conflict!
            interface Root {
                val weight: Int get() = 7
                fun ping(): Int = 100
            }
            interface BranchA : Root
            interface BranchB : Root
            class Diamond : BranchA, BranchB

            val u: Named = User(42, "ada")
            val desc1 = u.describe()
            u.nickname = "grace"
            val desc2 = u.prefix() + ":" + u.label
            val c = Combined()
            val cTag = c.tag
            val cGreet = c.greet()
            val d = Diamond()
            val dSum = d.weight + d.ping()
        """.trimIndent()

        val env = ExecutionEnvironment.sandboxed()
        assertTrue(KotlFrontendV1.exportScriptGraph(SourceUnit("iface.kt", code), env).programView.declarations.isNotEmpty())

        val st = evalScript(code, env).callStack.currentSymbolTable()
        assertEquals("Named(ada#42)", (st.findPropertyByDeclaredName("desc1") as StringValue).value)
        assertEquals("[42]:grace#42", (st.findPropertyByDeclaredName("desc2") as StringValue).value)
        assertEquals("L+R", (st.findPropertyByDeclaredName("cTag") as StringValue).value)
        assertEquals("hello-L/hello-R", (st.findPropertyByDeclaredName("cGreet") as StringValue).value)
        assertEquals(107, (st.findPropertyByDeclaredName("dSum") as IntValue).value)
    }

    @Test
    fun interfaceCounterexamplesRejected() {
        // Concrete class does not implement abstract interface property
        assertSemanticFail(
            """
                interface HasId { val id: Int }
                class Missing : HasId
            """.trimIndent(),
            expectedSubstring = "abstract",
        )
        // Concrete class does not implement abstract interface method
        assertSemanticFail(
            """
                interface Runner { fun run(): Int }
                class Lazy : Runner
            """.trimIndent(),
            expectedSubstring = "abstract",
        )
        // Conflicting concrete default methods without explicit override
        assertSemanticFail(
            """
                interface A { fun greet(): String = "A" }
                interface B { fun greet(): String = "B" }
                class C : A, B
            """.trimIndent(),
            expectedSubstring = "conflicting defaults",
        )
        // Conflicting concrete default properties without explicit override
        assertSemanticFail(
            """
                interface A { val x: Int get() = 1 }
                interface B { val x: Int get() = 2 }
                class C : A, B
            """.trimIndent(),
            expectedSubstring = "conflicting defaults",
        )
        // Conflicting concrete default vs abstract interface method without explicit override
        assertSemanticFail(
            """
                interface A { fun f(): Int = 1 }
                interface B { fun f(): Int }
                class C : A, B
            """.trimIndent(),
            expectedSubstring = "conflicting defaults",
        )
        // Interface property cannot have initializer
        assertSemanticFail("interface A { val x: Int = 1 }")
        // Interface property getter cannot reference backing `field`
        assertSemanticFail("interface A { val x: Int get() = field }")
    }

    // =========================================================================
    // 4. companion object [Name] { ... }
    // =========================================================================

    @Test
    fun companionObjectDefaultCustomUnqualifiedMutableStateAndResetIsolation() {
        val code = """
            interface Maker<T> {
                fun make(v: Int): T
            }

            class Widget(val v: Int) {
                companion object Factory : Maker<Widget> {
                    var createdCount: Int = 0
                    private val secretOffset: Int = 100
                    override fun make(v: Int): Widget {
                        createdCount += 1
                        return Widget(v + secretOffset)
                    }
                    fun bump(): Int {
                        createdCount += 10
                        return createdCount
                    }
                }
                val fromUnqualifiedInit: Int = secretOffset + v
                fun readPrivateFromInstance(): Int = secretOffset + bump()
            }

            class Counter {
                companion object {
                    var count: Int = 0
                    fun inc(): Int {
                        count += 1
                        return count
                    }
                }
                fun next(): Int = inc()
            }

            val w1 = Widget.make(1)
            val w2 = Widget.Factory.make(2)
            val countAfter2 = Widget.createdCount
            val countViaFactory = Widget.Factory.createdCount
            val instRead = w1.readPrivateFromInstance()
            val c1 = Counter.inc()
            val c2 = Counter.Companion.inc()
            val c3 = Counter().next()
            val finalCounter = Counter.count
            val initVal = w2.fromUnqualifiedInit
        """.trimIndent()

        val env = ExecutionEnvironment.sandboxed()
        val view = KotlFrontendV1.checkScript(SourceUnit("companion.kt", code), env)
        assertTrue("syntax.companion-object" in view.requirements.features, "Expected syntax.companion-object feature")
        assertTrue(KotlFrontendV1.exportScriptGraph(SourceUnit("companion.kt", code), env).programView.declarations.isNotEmpty())

        val ast = Parser(Lexer("companion.kt", code)).script()
        SemanticAnalyzer(ast, env).analyze()
        val interp = Interpreter(ast, env)

        // Run #1
        interp.eval()
        run {
            val st = interp.callStack.currentSymbolTable()
            assertEquals(2, (st.findPropertyByDeclaredName("countAfter2") as IntValue).value)
            assertEquals(2, (st.findPropertyByDeclaredName("countViaFactory") as IntValue).value)
            assertEquals(112, (st.findPropertyByDeclaredName("instRead") as IntValue).value)
            assertEquals(1, (st.findPropertyByDeclaredName("c1") as IntValue).value)
            assertEquals(2, (st.findPropertyByDeclaredName("c2") as IntValue).value)
            assertEquals(3, (st.findPropertyByDeclaredName("c3") as IntValue).value)
            assertEquals(3, (st.findPropertyByDeclaredName("finalCounter") as IntValue).value)
            assertEquals(202, (st.findPropertyByDeclaredName("initVal") as IntValue).value)
        }

        // Run #2 after Interpreter.reset(): companion mutable state MUST NOT leak across runs!
        interp.reset()
        interp.eval()
        run {
            val st = interp.callStack.currentSymbolTable()
            assertEquals(2, (st.findPropertyByDeclaredName("countAfter2") as IntValue).value)
            assertEquals(3, (st.findPropertyByDeclaredName("finalCounter") as IntValue).value)
        }
    }

    @Test
    fun companionObjectAcrossModulesAndVisibility() {
        val env = ExecutionEnvironment.sandboxed()
        val modules = listOf(
            ModuleUnit(
                "m",
                listOf(
                    SourceUnit(
                        "a.kt",
                        """
                            package p
                            class Token(val n: Int) {
                                companion object Builder {
                                    var issued: Int = 0
                                    private val seed: Int = 7
                                    fun next(): Token {
                                        issued += 1
                                        return Token(issued * 10 + seed)
                                    }
                                }
                            }
                        """.trimIndent(),
                    ),
                    SourceUnit(
                        "b.kt",
                        """
                            package q
                            import p.Token
                            fun run(): Int {
                                val t1 = Token.next()
                                val t2 = Token.Builder.next()
                                return t1.n + t2.n + Token.issued
                            }
                        """.trimIndent(),
                    ),
                ),
            ),
        )
        // t1.n = 17, t2.n = 27, issued = 2 -> 46
        val res = KotlFrontendV1.createModuleInterpreter(modules, env, entryExpression = "q.run()").eval() as IntValue
        assertEquals(46, res.value)

        // Private companion member denied across files
        val privateErr = listOf(
            ModuleUnit(
                "m",
                listOf(
                    SourceUnit("a.kt", "package p\nclass C { companion object { private val hidden = 1 } }"),
                    SourceUnit("b.kt", "package p\nfun bad(): Int = C.hidden"),
                ),
            ),
        )
        assertFailsWith<SemanticException> { KotlFrontendV1.checkModules(privateErr, env) }
    }

    @Test
    fun companionObjectCounterexamplesRejected() {
        // More than one companion object in a class
        assertParseOrSemanticFail(
            """
                class C {
                    companion object A
                    companion object B
                }
            """.trimIndent(),
        )
        // Companion object at top-level
        assertParseOrSemanticFail("companion object Top { val x = 1 }")
        // Companion object inside an object
        assertParseOrSemanticFail("object O { companion object Inner { val x = 1 } }")
        // Accessing .Companion when custom name was specified
        assertSemanticFail(
            """
                class C {
                    companion object Factory { val x = 1 }
                }
                val a = C.Companion.x
            """.trimIndent(),
        )
        // Accessing private companion member from outside enclosing class
        assertSemanticFail(
            """
                class C {
                    companion object {
                        private val secret = 42
                    }
                }
                val leaked = C.secret
            """.trimIndent(),
        )
    }

    // =========================================================================
    // 5. Backing `field`
    // =========================================================================

    @Test
    fun backingFieldInClassAndTopLevelAndSetterBypassedOnInit() {
        val code = """
            var setterCalls = 0

            class Meter {
                val doubled: Int = 21
                    get() = field * 2

                var clamped: Int = -5 // initializer writes backing field directly WITHOUT calling setter!
                    get() = field
                    set(v) {
                        setterCalls += 1
                        if (v >= 0) {
                            field = v
                        }
                    }

                var inferred = 10
                    set(v) {
                        field = v + 1
                    }
            }

            var topSetterCalls = 0
            var topVal: Int = 100
                get() = field + 1
                set(v) {
                    topSetterCalls += 1
                    field = v * 2
                }

            // Statement `get()` on next line after property MUST NOT be misparsed as getter!
            fun get(): Int = 777
            val plain = 5
            val nextCall = get()

            val m = Meter()
            val initSetterCalls = setterCalls
            val initClamped = m.clamped
            m.clamped = -10
            val afterNeg = m.clamped
            m.clamped = 30
            val afterPos = m.clamped
            val afterSetterCalls = setterCalls
            val d = m.doubled
            m.inferred = 40
            val inf = m.inferred

            val topInitCalls = topSetterCalls
            val topBefore = topVal
            topVal = 25
            val topAfter = topVal
            val topCallsAfter = topSetterCalls
        """.trimIndent()

        val env = ExecutionEnvironment.sandboxed()
        assertTrue(KotlFrontendV1.exportScriptGraph(SourceUnit("field.kt", code), env).programView.declarations.isNotEmpty())

        val st = evalScript(code, env).callStack.currentSymbolTable()
        assertEquals(0, (st.findPropertyByDeclaredName("initSetterCalls") as IntValue).value)
        assertEquals(-5, (st.findPropertyByDeclaredName("initClamped") as IntValue).value)
        assertEquals(-5, (st.findPropertyByDeclaredName("afterNeg") as IntValue).value)
        assertEquals(30, (st.findPropertyByDeclaredName("afterPos") as IntValue).value)
        assertEquals(2, (st.findPropertyByDeclaredName("afterSetterCalls") as IntValue).value)
        assertEquals(42, (st.findPropertyByDeclaredName("d") as IntValue).value)
        assertEquals(41, (st.findPropertyByDeclaredName("inf") as IntValue).value)
        assertEquals(0, (st.findPropertyByDeclaredName("topInitCalls") as IntValue).value)
        assertEquals(101, (st.findPropertyByDeclaredName("topBefore") as IntValue).value)
        assertEquals(51, (st.findPropertyByDeclaredName("topAfter") as IntValue).value)
        assertEquals(1, (st.findPropertyByDeclaredName("topCallsAfter") as IntValue).value)
        assertEquals(777, (st.findPropertyByDeclaredName("nextCall") as IntValue).value)
    }

    @Test
    fun backingFieldCounterexamplesRejected() {
        // Writing to `field` inside a getter is illegal
        assertSemanticFail(
            """
                class C {
                    var x: Int = 1
                        get() {
                            field = 2
                            return field
                        }
                }
            """.trimIndent(),
        )
        // Computed property without initializer has no backing field
        assertSemanticFail(
            """
                class C {
                    val x: Int
                        get() = field
                }
            """.trimIndent(),
        )
        // Computed top-level val without initializer has no backing field
        assertSemanticFail(
            """
                val x: Int
                    get() = field
            """.trimIndent(),
        )
        // Extension property cannot have backing field
        assertSemanticFail(
            """
                val Int.bad: Int
                    get() = field
            """.trimIndent(),
        )
        // val cannot have a setter
        assertSemanticFail(
            """
                class C {
                    val x: Int = 1
                        set(v) { field = v }
                }
            """.trimIndent(),
        )
    }

    // =========================================================================
    // 6. lateinit var
    // =========================================================================

    @Test
    fun lateinitVarClassObjectTopLevelLocalAndUninitializedError() {
        val okCode = """
            class Box(val n: Int)
            class Holder {
                lateinit var name: String
                lateinit var box: Box
                fun init(s: String, b: Box) {
                    name = s
                    box = b
                }
            }
            object GlobalState {
                lateinit var tag: String
            }
            lateinit var topStr: String

            fun localTest(): String {
                lateinit var localMsg: String
                localMsg = "local-ok"
                return localMsg
            }

            val h = Holder()
            h.init("kotl", Box(7))
            GlobalState.tag = "obj-ok"
            topStr = "top-ok"
            val result = h.name + ":" + h.box.n + ":" + GlobalState.tag + ":" + topStr + ":" + localTest()
        """.trimIndent()

        val st = evalScript(okCode).callStack.currentSymbolTable()
        assertEquals("kotl:7:obj-ok:top-ok:local-ok", (st.findPropertyByDeclaredName("result") as StringValue).value)

        // Reading uninitialized lateinit member throws EvaluateRuntimeException with clear message
        val errMember = assertFailsWith<EvaluateRuntimeException> {
            evalScript(
                """
                    class C {
                        lateinit var msg: String
                    }
                    val x = C().msg
                """.trimIndent(),
            )
        }
        assertTrue(
            errMember.error.message.orEmpty().contains("lateinit property `msg` has not been initialized"),
            "Unexpected error message: ${errMember.error.message}",
        )

        // Reading uninitialized top-level lateinit throws EvaluateRuntimeException
        val errTop = assertFailsWith<EvaluateRuntimeException> {
            evalScript(
                """
                    lateinit var title: String
                    val x = title
                """.trimIndent(),
            )
        }
        assertTrue(
            errTop.error.message.orEmpty().contains("lateinit property `title` has not been initialized"),
            "Unexpected error message: ${errTop.error.message}",
        )
    }

    @Test
    fun lateinitVarCounterexamplesRejected() {
        // lateinit val forbidden
        assertSemanticFail("lateinit val s: String")
        // Nullable type forbidden
        assertSemanticFail("lateinit var s: String?")
        // Primitive & unsigned types forbidden
        for (prim in listOf("Int", "Long", "Short", "Byte", "Float", "Double", "Boolean", "Char", "UByte", "UShort", "UInt", "ULong")) {
            assertSemanticFail("lateinit var p: $prim")
        }
        // Initializer forbidden
        assertSemanticFail("lateinit var s: String = \"abc\"")
        // Custom accessor forbidden
        assertSemanticFail(
            """
                class C {
                    lateinit var s: String
                        get() = field
                }
            """.trimIndent(),
        )
    }

    // =========================================================================
    // 7. Sealed & enum & Boolean `when` exhaustiveness
    // =========================================================================

    @Test
    fun exhaustiveWhenOnBooleanEnumSealedNestedSealedAndNullable() {
        val code = """
            enum class Dir { N, S, E, W }

            sealed class Expr
            class Num(val v: Int) : Expr()
            object Zero : Expr()
            sealed class BinOp : Expr()
            class Add(val a: Int, val b: Int) : BinOp()
            class Mul(val a: Int, val b: Int) : BinOp()

            sealed interface Result
            class Ok(val v: Int) : Result
            object Err : Result

            fun evalBool(b: Boolean): Int = when (b) {
                true -> 1
                false -> 0
            }

            fun evalNullableBool(b: Boolean?): Int = when (b) {
                true -> 1
                false -> 2
                null -> 3
            }

            fun evalDir(d: Dir): Int = when (d) {
                Dir.N -> 1
                Dir.S -> 2
                Dir.E -> 3
                Dir.W -> 4
            }

            fun evalNullableDir(d: Dir?): Int = when (d) {
                Dir.N -> 10
                Dir.S -> 20
                Dir.E -> 30
                Dir.W -> 40
                null -> -1
            }

            fun evalExprLeaves(e: Expr): Int = when (e) {
                is Num -> e.v
                Zero -> 0
                is Add -> e.a + e.b
                is Mul -> e.a * e.b
            }

            fun evalExprCollapsed(e: Expr): Int = when (e) {
                is Num -> e.v
                is Zero -> 0
                is BinOp -> 99
            }

            fun evalNullableResult(r: Result?): Int = when (r) {
                is Ok -> r.v
                Err -> -10
                null -> -20
            }

            val r1 = evalBool(true) + evalBool(false)
            val r2 = evalNullableBool(null) + evalNullableBool(false)
            val r3 = evalDir(Dir.W) + evalNullableDir(null)
            val r4 = evalExprLeaves(Num(5)) + evalExprLeaves(Zero) + evalExprLeaves(Add(2, 3)) + evalExprLeaves(Mul(4, 5))
            val r5 = evalExprCollapsed(Mul(1, 2))
            val r6 = evalNullableResult(Ok(7)) + evalNullableResult(Err) + evalNullableResult(null)
        """.trimIndent()

        val env = ExecutionEnvironment.sandboxed()
        val view = KotlFrontendV1.checkScript(SourceUnit("when_exh.kt", code), env)
        assertTrue("syntax.sealed-class" in view.requirements.features)
        assertTrue(KotlFrontendV1.exportScriptGraph(SourceUnit("when_exh.kt", code), env).programView.declarations.isNotEmpty())

        val st = evalScript(code, env).callStack.currentSymbolTable()
        assertEquals(1, (st.findPropertyByDeclaredName("r1") as IntValue).value)
        assertEquals(5, (st.findPropertyByDeclaredName("r2") as IntValue).value)
        assertEquals(3, (st.findPropertyByDeclaredName("r3") as IntValue).value)
        assertEquals(30, (st.findPropertyByDeclaredName("r4") as IntValue).value)
        assertEquals(99, (st.findPropertyByDeclaredName("r5") as IntValue).value)
        assertEquals(-23, (st.findPropertyByDeclaredName("r6") as IntValue).value)
    }

    @Test
    fun exhaustiveWhenAcrossSamePackageModuleFiles() {
        val env = ExecutionEnvironment.sandboxed()
        val modules = listOf(
            ModuleUnit(
                "m",
                listOf(
                    SourceUnit(
                        "base.kt",
                        """
                            package shapes
                            sealed class Shape
                            class Circle(val r: Int) : Shape()
                        """.trimIndent(),
                    ),
                    SourceUnit(
                        "more.kt",
                        """
                            package shapes
                            class Square(val s: Int) : Shape()
                            fun score(sh: Shape): Int = when (sh) {
                                is Circle -> sh.r * 2
                                is Square -> sh.s * 4
                            }
                        """.trimIndent(),
                    ),
                ),
            ),
        )
        val res = KotlFrontendV1.createModuleInterpreter(modules, env, entryExpression = "shapes.score(shapes.Circle(5)) + shapes.score(shapes.Square(3))").eval() as IntValue
        assertEquals(22, res.value)

        // Missing subclass from another same-package file MUST be caught!
        val missingCaseModules = listOf(
            ModuleUnit(
                "m",
                listOf(
                    SourceUnit("base.kt", "package shapes\nsealed class Shape\nclass Circle : Shape()"),
                    SourceUnit(
                        "more.kt",
                        """
                            package shapes
                            class Square : Shape()
                            fun score(sh: Shape): Int = when (sh) {
                                is Circle -> 1
                            }
                        """.trimIndent(),
                    ),
                ),
            ),
        )
        val err = assertFailsWith<SemanticException> { KotlFrontendV1.checkModules(missingCaseModules, env) }
        assertTrue(err.message.orEmpty().contains("Square"), "Expected missing 'Square' in message, got: ${err.message}")
    }

    @Test
    fun nonExhaustiveWhenCounterexamplesNameMissingCases() {
        // Boolean missing false
        assertSemanticFail(
            """
                fun f(b: Boolean): Int = when (b) {
                    true -> 1
                }
            """.trimIndent(),
            expectedSubstring = "false",
        )
        // Nullable Boolean missing null
        assertSemanticFail(
            """
                fun f(b: Boolean?): Int = when (b) {
                    true -> 1
                    false -> 0
                }
            """.trimIndent(),
            expectedSubstring = "null",
        )
        // Enum missing GREEN
        assertSemanticFail(
            """
                enum class Color { RED, GREEN, BLUE }
                fun f(c: Color): Int = when (c) {
                    Color.RED -> 1
                    Color.BLUE -> 3
                }
            """.trimIndent(),
            expectedSubstring = "GREEN",
        )
        // Nullable Enum missing null
        assertSemanticFail(
            """
                enum class Bit { ZERO, ONE }
                fun f(b: Bit?): Int = when (b) {
                    Bit.ZERO -> 0
                    Bit.ONE -> 1
                }
            """.trimIndent(),
            expectedSubstring = "null",
        )
        // Sealed class missing subclass Sub
        assertSemanticFail(
            """
                sealed class Op
                class Add : Op()
                class Sub : Op()
                fun f(op: Op): Int = when (op) {
                    is Add -> 1
                }
            """.trimIndent(),
            expectedSubstring = "Sub",
        )
        // Nested sealed hierarchy missing leaf Mul
        assertSemanticFail(
            """
                sealed class Expr
                class Num : Expr()
                sealed class Bin : Expr()
                class Add : Bin()
                class Mul : Bin()
                fun f(e: Expr): Int = when (e) {
                    is Num -> 1
                    is Add -> 2
                }
            """.trimIndent(),
            expectedSubstring = "Mul",
        )
        // Nullable sealed missing null
        assertSemanticFail(
            """
                sealed class Opt
                class Some : Opt()
                object None : Opt()
                fun f(o: Opt?): Int = when (o) {
                    is Some -> 1
                    None -> 0
                }
            """.trimIndent(),
            expectedSubstring = "null",
        )
        // Open / primitive Int without else still fails
        assertSemanticFail(
            """
                fun f(x: Int): Int = when (x) {
                    1 -> 10
                    2 -> 20
                }
            """.trimIndent(),
        )
    }
}
