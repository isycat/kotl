package com.sunnychung.lib.multiplatform.kotlite.test.frontend

import com.sunnychung.lib.multiplatform.kotlite.Interpreter
import com.sunnychung.lib.multiplatform.kotlite.KotliteInterpreter
import com.sunnychung.lib.multiplatform.kotlite.Parser
import com.sunnychung.lib.multiplatform.kotlite.SemanticAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.error.ParseException
import com.sunnychung.lib.multiplatform.kotlite.error.SemanticException
import com.sunnychung.lib.multiplatform.kotlite.lexer.Lexer
import com.sunnychung.lib.multiplatform.kotlite.model.BooleanValue
import com.sunnychung.lib.multiplatform.kotlite.model.ByteValue
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.LongValue
import com.sunnychung.lib.multiplatform.kotlite.model.SandboxPolicy
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckMode
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.DeclarationKind
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ImplicitOpKind
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.LiteralDependencyKind
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SymbolVisibility
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class Phase2FrontendAndModulesTest {

    // -------------------------------------------------------------------------
    // 1. Phase 2 bug fixes: literalsRead, literalPositions rollback, soft keywords, generics
    // -------------------------------------------------------------------------

    @Test
    fun longLiteralCoercionRecordedInLiteralsReadAndPreserves64BitOverride() {
        val code = """
            val x: Long = 4
            var y: Long = 10
            y = 7
            x + y
        """.trimIndent()
        val env = ExecutionEnvironment.sandboxed()
        val parser = Parser(Lexer("long.kt", code))
        val ast = parser.script()
        val analyzer = SemanticAnalyzer(ast, env)
        analyzer.analyze()

        val offset4 = code.indexOf("4")
        val offset10 = code.indexOf("10")
        val offset7 = code.indexOf("7")
        assertTrue(offset4 in analyzer.literalsRead, "Expected Long-coerced literal '4' in literalsRead")
        assertTrue(offset10 in analyzer.literalsRead, "Expected Long-coerced literal '10' in literalsRead")
        assertTrue(offset7 in analyzer.literalsRead, "Expected Long-coerced literal '7' in literalsRead")

        // Verify 64-bit override does not truncate to Int
        val bigValue = 5_000_000_000L
        val result = Interpreter(ast, env, literals = mapOf(offset4 to bigValue)).eval() as LongValue
        assertEquals(bigValue + 7L, result.value)

        // Verify fresh parse agrees with direct evaluation
        val fresh = KotliteInterpreter("long_fresh.kt", code, env).eval() as LongValue
        assertEquals(11L, fresh.value)
    }

    @Test
    fun byteAssignmentSupportsNegativeMinAndRejectsOutOfRangeRuntimeOverride() {
        val code = """
            var b: Byte = 12
            b = -128
            b
        """.trimIndent()
        val env = ExecutionEnvironment.sandboxed()
        val parser = Parser(Lexer("byte.kt", code))
        val ast = parser.script()
        val analyzer = SemanticAnalyzer(ast, env)
        analyzer.analyze()

        val offset12 = code.indexOf("12")
        val offset128 = code.indexOf("128")
        assertTrue(offset12 in analyzer.literalsRead)
        assertTrue(offset128 in analyzer.literalsRead)

        val ok = Interpreter(ast, env).eval() as ByteValue
        assertEquals((-128).toByte(), ok.value)

        // Overriding '12' to 200 (out of Byte range) must fail at runtime rather than silently wrapping
        assertFailsWith<Throwable> {
            Interpreter(ast, env, literals = mapOf(offset12 to 200)).eval()
        }
    }

    @Test
    fun parserBacktrackingRollsBackLiteralPositions() {
        // Parenthesized expression with literals triggers functionType/type backtracking
        val code = """
            val a = (1 + 2) * (3 + 4)
            val f: (Int) -> Int = { x -> x + 5 }
            a + f(6)
        """.trimIndent()
        val parser = Parser(Lexer("backtrack.kt", code))
        val ast = parser.script()
        val env = ExecutionEnvironment.sandboxed()
        SemanticAnalyzer(ast, env).analyze()

        val expectedOffsets = listOf("1", "2", "3", "4", "5", "6").map { code.indexOf(it) }.toSet()
        assertEquals(expectedOffsets, parser.literalPositions)
        assertEquals(32, (Interpreter(ast, env).eval() as IntValue).value)
    }

    @Test
    fun genericFunctionTypeSubstitutionAndSoftKeywordParameters() {
        val code = """
            class Holder<A, B>(val first: A, val second: B)
            fun checksum(data: Int, open: Int, inner: Int): Int = data + open + inner
            val h = Holder<() -> Int, () -> Int>({ 10 }, { 20 })
            h.first() + h.second() + checksum(1, 2, 3)
        """.trimIndent()
        val env = ExecutionEnvironment.sandboxed()
        val res = KotliteInterpreter("gen_soft.kt", code, env).eval() as IntValue
        assertEquals(36, res.value)
    }

    // -------------------------------------------------------------------------
    // 2. Multi-file module compilation and in-memory interpretation
    // -------------------------------------------------------------------------

    @Test
    fun twoFileLibraryInterpretedInMemoryWithoutClassloaderOrGradle() {
        val env = ExecutionEnvironment.sandboxed()
        val modules = listOf(
            ModuleUnit(
                moduleId = "geometry",
                sources = listOf(
                    SourceUnit(
                        path = "geometry/Clamp.kt",
                        code = """
                            package geometry

                            fun clamp(x: Int, lo: Int = 0, hi: Int = 100): Int =
                                if (x < lo) lo else if (x > hi) hi else x
                        """.trimIndent(),
                    ),
                    SourceUnit(
                        path = "geometry/Point.kt",
                        code = """
                            package geometry

                            class Point(val x: Int, val y: Int) {
                                fun clampedMagnitude(): Int = clamp(x) + clamp(y)
                            }
                        """.trimIndent(),
                    ),
                ),
            ),
            ModuleUnit(
                moduleId = "app",
                dependencies = listOf("geometry"),
                sources = listOf(
                    SourceUnit(
                        path = "app/Main.kt",
                        code = """
                            package app

                            import geometry.Point
                            import geometry.clamp as limit

                            fun run(): Int {
                                val p = Point(-5, 42)
                                return p.clampedMagnitude() + limit(150)
                            }
                        """.trimIndent(),
                    ),
                ),
            ),
        )

        val interp = KotlFrontendV1.createModuleInterpreter(modules, env, entryExpression = "run()")
        assertEquals(142, (interp.eval() as IntValue).value)
    }

    @Test
    fun packagesImportsAliasesStarImportsAndQualifiedReferences() {
        val env = ExecutionEnvironment.sandboxed()
        val modules = listOf(
            ModuleUnit(
                moduleId = "lib",
                sources = listOf(
                    SourceUnit(
                        path = "alpha/Box.kt",
                        code = """
                            package alpha

                            val BASE: Int = 10
                            class Box(val v: Int)
                            fun compute(b: Box): Int = b.v + BASE
                        """.trimIndent(),
                    ),
                    SourceUnit(
                        path = "beta/Box.kt",
                        code = """
                            package beta

                            val BASE: Int = 100
                            class Box(val v: Int)
                            fun compute(b: Box): Int = b.v + BASE
                        """.trimIndent(),
                    ),
                    SourceUnit(
                        path = "app/Use.kt",
                        code = """
                            package app

                            import alpha.Box as AlphaBox
                            import alpha.compute as alphaCompute
                            import beta.*

                            fun test(): Int {
                                val a: AlphaBox = AlphaBox(5)
                                val b: Box = Box(7)
                                val q: alpha.Box = alpha.Box(3)
                                return alphaCompute(a) + compute(b) + alpha.compute(q) + alpha.BASE + BASE
                            }
                        """.trimIndent(),
                    ),
                ),
            ),
        )

        val interp = KotlFrontendV1.createModuleInterpreter(modules, env, entryExpression = "app.test()")
        // (5+10) + (7+100) + (3+10) + 10 + 100 = 15 + 107 + 13 + 110 = 245
        assertEquals(245, (interp.eval() as IntValue).value)
    }

    @Test
    fun ambiguousStarImportIsRejectedNamingCandidates() {
        val env = ExecutionEnvironment.sandboxed()
        val modules = listOf(
            ModuleUnit(
                moduleId = "m",
                sources = listOf(
                    SourceUnit("a.kt", "package a\nclass Thing(val x: Int)"),
                    SourceUnit("b.kt", "package b\nclass Thing(val x: Int)"),
                    SourceUnit(
                        "c.kt",
                        """
                            package c
                            import a.*
                            import b.*
                            fun make(): Thing = Thing(1)
                        """.trimIndent(),
                    ),
                ),
            ),
        )
        val err = assertFailsWith<SemanticException> {
            KotlFrontendV1.checkModules(modules, env)
        }
        assertTrue(err.message.orEmpty().contains("Ambiguous"), "Expected ambiguity error, got: ${err.message}")
        assertTrue(err.message.orEmpty().contains("a.Thing") && err.message.orEmpty().contains("b.Thing"))
    }

    @Test
    fun conflictingDeclarationsAcrossModulesRejected() {
        val env = ExecutionEnvironment.sandboxed()
        val modules = listOf(
            ModuleUnit("lib1", listOf(SourceUnit("a.kt", "package shared\nfun dup(): Int = 1"))),
            ModuleUnit("lib2", listOf(SourceUnit("b.kt", "package shared\nfun dup(): Int = 2")), dependencies = listOf("lib1")),
        )
        val err = assertFailsWith<SemanticException> {
            KotlFrontendV1.checkModules(modules, env)
        }
        assertTrue(err.message.orEmpty().contains("Conflicting"), "Got: ${err.message}")
    }

    @Test
    fun cyclicModuleDependenciesRejected() {
        val env = ExecutionEnvironment.sandboxed()
        val modules = listOf(
            ModuleUnit("a", listOf(SourceUnit("a.kt", "package a\nfun fa(): Int = 1")), dependencies = listOf("b")),
            ModuleUnit("b", listOf(SourceUnit("b.kt", "package b\nfun fb(): Int = 2")), dependencies = listOf("a")),
        )
        val err = assertFailsWith<SemanticException> {
            KotlFrontendV1.checkModules(modules, env)
        }
        assertTrue(err.message.orEmpty().contains("Cyclic module dependency"), "Got: ${err.message}")
    }

    @Test
    fun visibilityRulesEnforcedForPrivateInternalAndProtected() {
        val env = ExecutionEnvironment.sandboxed()

        // 1. Same-named private top-level declarations in separate files coexist cleanly
        val okPrivate = listOf(
            ModuleUnit(
                "m",
                listOf(
                    SourceUnit("f1.kt", "package p\nprivate fun secret(): Int = 10\nfun fromOne(): Int = secret()"),
                    SourceUnit("f2.kt", "package p\nprivate fun secret(): Int = 20\nfun fromTwo(): Int = secret()"),
                ),
            ),
        )
        val okInterp = KotlFrontendV1.createModuleInterpreter(okPrivate, env, entryExpression = "p.fromOne() + p.fromTwo()")
        assertEquals(30, (okInterp.eval() as IntValue).value)

        // 2. Importing private declaration across files fails
        assertFailsWith<SemanticException> {
            KotlFrontendV1.checkModules(
                listOf(
                    ModuleUnit(
                        "m",
                        listOf(
                            SourceUnit("f1.kt", "package p\nprivate fun secret(): Int = 10"),
                            SourceUnit("f2.kt", "package q\nimport p.secret\nfun use(): Int = secret()"),
                        ),
                    ),
                ),
                env,
            )
        }

        // 3. internal works across files in same module, rejected across module boundary
        val okInternal = listOf(
            ModuleUnit(
                "lib",
                listOf(
                    SourceUnit("a.kt", "package p\ninternal fun helper(): Int = 7"),
                    SourceUnit("b.kt", "package q\nimport p.helper\nfun exposed(): Int = helper()"),
                ),
            ),
        )
        assertEquals(7, (KotlFrontendV1.createModuleInterpreter(okInternal, env, entryExpression = "q.exposed()").eval() as IntValue).value)

        assertFailsWith<SemanticException> {
            KotlFrontendV1.checkModules(
                listOf(
                    ModuleUnit("lib", listOf(SourceUnit("a.kt", "package p\ninternal fun helper(): Int = 7"))),
                    ModuleUnit("app", listOf(SourceUnit("b.kt", "package app\nimport p.helper\nfun bad(): Int = helper()")), dependencies = listOf("lib")),
                ),
                env,
            )
        }

        // 4. protected forbidden on top-level declaration
        assertFailsWith<SemanticException> {
            KotlFrontendV1.checkModules(
                listOf(ModuleUnit("m", listOf(SourceUnit("a.kt", "package p\nprotected fun nope(): Int = 1")))),
                env,
            )
        }

        // 5. Class member private/protected enforcement
        val memberVisOk = listOf(
            ModuleUnit(
                "m",
                listOf(
                    SourceUnit(
                        "cls.kt",
                        """
                            package p
                            open class Base(private val priv: Int, protected val prot: Int) {
                                fun readPriv(): Int = priv
                            }
                            class Sub(x: Int, y: Int) : Base(x, y) {
                                fun readProt(): Int = prot + readPriv()
                            }
                        """.trimIndent(),
                    ),
                ),
            ),
        )
        assertEquals(15, (KotlFrontendV1.createModuleInterpreter(memberVisOk, env, entryExpression = "p.Sub(10, 5).readProt()").eval() as IntValue).value)

        // External read of private member fails
        assertFailsWith<SemanticException> {
            KotlFrontendV1.checkModules(
                listOf(
                    ModuleUnit(
                        "m",
                        listOf(
                            SourceUnit(
                                "cls.kt",
                                """
                                    package p
                                    class Vault(private val pin: Int)
                                    fun steal(v: Vault): Int = v.pin
                                """.trimIndent(),
                            ),
                        ),
                    ),
                ),
                env,
            )
        }

        // External read of protected member fails
        assertFailsWith<SemanticException> {
            KotlFrontendV1.checkModules(
                listOf(
                    ModuleUnit(
                        "m",
                        listOf(
                            SourceUnit(
                                "cls.kt",
                                """
                                    package p
                                    open class Base(protected val secret: Int)
                                    fun leak(b: Base): Int = b.secret
                                """.trimIndent(),
                            ),
                        ),
                    ),
                ),
                env,
            )
        }
    }

    @Test
    fun forwardReferencesMutualRecursionAndRecursiveInferenceCycleDetection() {
        val env = ExecutionEnvironment.sandboxed()

        // Mutual recursion across files + forward class references
        val mutual = listOf(
            ModuleUnit(
                "m",
                listOf(
                    SourceUnit(
                        "a.kt",
                        """
                            package p
                            class NodeA(val b: NodeB?)
                            fun isEven(n: Int): Boolean = if (n == 0) true else isOdd(n - 1)
                        """.trimIndent(),
                    ),
                    SourceUnit(
                        "b.kt",
                        """
                            package p
                            class NodeB(val a: NodeA?)
                            fun isOdd(n: Int): Boolean = if (n == 0) false else isEven(n - 1)
                        """.trimIndent(),
                    ),
                ),
            ),
        )
        assertEquals(true, (KotlFrontendV1.createModuleInterpreter(mutual, env, entryExpression = "p.isEven(6)").eval() as BooleanValue).value)

        // Recursive type inference cycle without explicit return type must fail cleanly
        val cycleErr = assertFailsWith<SemanticException> {
            KotlFrontendV1.checkModules(
                listOf(
                    ModuleUnit(
                        "m",
                        listOf(
                            SourceUnit("a.kt", "package p\nfun a() = b()"),
                            SourceUnit("b.kt", "package p\nfun b() = a()"),
                        ),
                    ),
                ),
                env,
            )
        }
        assertTrue(cycleErr.message.orEmpty().contains("Recursive type inference cycle"), "Got: ${cycleErr.message}")
    }

    @Test
    fun crossFileTopLevelInitOrderAndCycleDetection() {
        val env = ExecutionEnvironment.sandboxed()

        // File 1 depends on File 2 directly and indirectly through a function
        val ordered = listOf(
            ModuleUnit(
                "m",
                listOf(
                    SourceUnit(
                        "first.kt",
                        """
                            package p
                            val derived: Int = getBase() + 1
                            fun answer(): Int = derived
                        """.trimIndent(),
                    ),
                    SourceUnit(
                        "second.kt",
                        """
                            package p
                            fun getBase(): Int = base * 2
                            val base: Int = 20
                        """.trimIndent(),
                    ),
                ),
            ),
        )
        val view = KotlFrontendV1.checkModules(ordered, env)
        assertEquals(listOf("p.base", "p.derived"), view.modules.single().topLevelInitOrder)
        assertEquals(41, (KotlFrontendV1.createModuleInterpreter(ordered, env, entryExpression = "p.answer()").eval() as IntValue).value)

        // Direct initialization cycle must fail
        val directCycle = assertFailsWith<SemanticException> {
            KotlFrontendV1.checkModules(
                listOf(
                    ModuleUnit(
                        "m",
                        listOf(
                            SourceUnit("a.kt", "package p\nval a: Int = b"),
                            SourceUnit("b.kt", "package p\nval b: Int = a"),
                        ),
                    ),
                ),
                env,
            )
        }
        assertTrue(directCycle.message.orEmpty().contains("initialization cycle"), "Got: ${directCycle.message}")

        // Indirect initialization cycle through helper function must fail
        val indirectCycle = assertFailsWith<SemanticException> {
            KotlFrontendV1.checkModules(
                listOf(
                    ModuleUnit(
                        "m",
                        listOf(
                            SourceUnit("a.kt", "package p\nfun readB(): Int = b\nval a: Int = readB()"),
                            SourceUnit("b.kt", "package p\nval b: Int = a"),
                        ),
                    ),
                ),
                env,
            )
        }
        assertTrue(indirectCycle.message.orEmpty().contains("initialization cycle"), "Got: ${indirectCycle.message}")
    }

    @Test
    fun moduleFilesRejectBareTopLevelStatements() {
        val env = ExecutionEnvironment.sandboxed()
        assertFailsWith<ParseException> {
            KotlFrontendV1.checkModules(
                listOf(ModuleUnit("m", listOf(SourceUnit("bad.kt", "package p\n1 + 2")))),
                env,
            )
        }
    }

    // -------------------------------------------------------------------------
    // 3. Side tables, core-1 requirements, negative lookups, fingerprints
    // -------------------------------------------------------------------------

    @Test
    fun baselineClampProducesEmptyNonBaselineFeaturesAndUnknowns() {
        val env = ExecutionEnvironment.sandboxed()
        val view = KotlFrontendV1.checkScript(
            SourceUnit("clamp.kt", "fun clamp(x: Int): Int = if (x < 0) 0 else x"),
            env,
        )
        assertEquals(CheckMode.SCRIPT, view.mode)
        assertEquals("core-1", view.registryId)
        assertEquals(emptyList(), view.requirements.features)
        assertEquals(emptyList(), view.requirements.apiIds)
        assertEquals(emptyList(), view.requirements.capabilities)
        assertEquals(emptyList(), view.requirements.unknown)
        val decl = view.declarations.single()
        assertEquals(DeclarationKind.FUNCTION, decl.kind)
        assertEquals("clamp", decl.name)
        assertEquals(SymbolVisibility.PUBLIC, decl.visibility)
        assertEquals(emptyList(), decl.directFeatures)
    }

    @Test
    fun sideTablesRecordCallSitesCapturesImplicitOpsLiteralDepsAndNegativeLookups() {
        val env = ExecutionEnvironment.sandboxed()
        val code = """
            val limit: Long = 5
            fun makeAdder(): (Long) -> Long {
                var factor: Long = 2
                return { x -> x + limit + factor }
            }
            fun fact(n: Int): Int = if (n <= 1) 1 else n * fact(n - 1)
            val msg = "fact=${'$'}{fact(4)}"
        """.trimIndent()
        val view = KotlFrontendV1.checkScript(SourceUnit("rich.kt", code), env)

        assertTrue("types.long" in view.requirements.features)
        assertTrue("types.string" in view.requirements.features)
        assertTrue("syntax.string-template" in view.requirements.features)
        assertTrue("calls.lambda" in view.requirements.features)
        assertTrue("calls.capturing-lambda" in view.requirements.features)
        assertTrue("calls.recursion" in view.requirements.features)

        assertTrue(view.callSites.any { it.targetId.contains("fact") })
        assertTrue(view.implicitOperations.any { it.kind == ImplicitOpKind.STRING_CONVERSION })
        assertTrue(view.captures.any { it.isMutable }, "Expected mutable local lambda capture to be recorded")
        assertTrue(view.literalDependencies.any { it.kind == LiteralDependencyKind.TYPE_COERCION && it.targetType == "Long" })
        assertTrue(view.negativeLookups.isNotEmpty(), "Expected negative lookup records for overload invalidation")
    }

    @Test
    fun environmentAndSurfaceFingerprintsChangeWithHostFilters() {
        val env1 = ExecutionEnvironment.sandboxed(SandboxPolicy.defaults())
        val env2 = ExecutionEnvironment.sandboxed(SandboxPolicy.defaults().narrow { steps = 500 })
        val v1 = KotlFrontendV1.checkScript(SourceUnit("a.kt", "fun f(x: Int): Int = x + 1"), env1)
        val v2 = KotlFrontendV1.checkScript(SourceUnit("a.kt", "fun f(x: Int): Int = x + 1"), env2)
        assertNotEquals(v1.environmentFingerprint, v2.environmentFingerprint)
        assertEquals(v1.surfaceFingerprint, v2.surfaceFingerprint)
    }

    // -------------------------------------------------------------------------
    // 4. Adversarial review regression tests (C1-C7, H1-H7, M1-M5)
    // -------------------------------------------------------------------------

    @Test
    fun c1MemberVisibilityBlocksSubclassPrivateExtensionAndInvalidProtectedReceiver() {
        val env = ExecutionEnvironment.sandboxed()

        // Subclass unqualified read of superclass private member must fail
        assertFailsWith<SemanticException> {
            KotlFrontendV1.checkModules(
                listOf(
                    ModuleUnit(
                        "m",
                        listOf(
                            SourceUnit(
                                "cls.kt",
                                """
                                    package p
                                    open class Base(private val secret: Int)
                                    class Sub(x: Int) : Base(x) {
                                        fun steal(): Int = secret
                                    }
                                """.trimIndent(),
                            ),
                        ),
                    ),
                ),
                env,
            )
        }

        // External extension function must not access receiver's private member
        assertFailsWith<SemanticException> {
            KotlFrontendV1.checkModules(
                listOf(
                    ModuleUnit(
                        "m",
                        listOf(
                            SourceUnit("a.kt", "package p\nclass Vault(private val pin: Int)"),
                            SourceUnit("b.kt", "package p\nfun Vault.steal(): Int = pin"),
                        ),
                    ),
                ),
                env,
            )
        }

        // Protected member cannot be read via a Base-typed parameter inside Sub
        assertFailsWith<SemanticException> {
            KotlFrontendV1.checkModules(
                listOf(
                    ModuleUnit(
                        "m",
                        listOf(
                            SourceUnit(
                                "cls.kt",
                                """
                                    package p
                                    open class Base(protected val prot: Int)
                                    class Sub(x: Int) : Base(x) {
                                        fun leak(other: Base): Int = other.prot
                                    }
                                """.trimIndent(),
                            ),
                        ),
                    ),
                ),
                env,
            )
        }

        // Safe-call to private method on same-class nullable receiver succeeds
        val safePriv = listOf(
            ModuleUnit(
                "m",
                listOf(
                    SourceUnit(
                        "vault.kt",
                        """
                            package p
                            class Vault(private val pin: Int) {
                                private fun secret(): Int = pin
                                fun readOther(other: Vault?): Int = other?.secret() ?: 0
                            }
                        """.trimIndent(),
                    ),
                ),
            ),
        )
        assertEquals(99, (KotlFrontendV1.createModuleInterpreter(safePriv, env, entryExpression = "p.Vault(1).readOther(p.Vault(99))").eval() as IntValue).value)
    }

    @Test
    fun c2AmbiguousStarImportedFunctionsAreRejectedInsteadOfSilentlyDropped() {
        val env = ExecutionEnvironment.sandboxed()
        val modules = listOf(
            ModuleUnit(
                "m",
                listOf(
                    SourceUnit("a.kt", "package a\nfun dup(x: Int): Int = x + 1"),
                    SourceUnit("b.kt", "package b\nfun dup(x: Int): Int = x + 2"),
                    SourceUnit(
                        "c.kt",
                        """
                            package c
                            import a.*
                            import b.*
                            fun call(): Int = dup(5)
                        """.trimIndent(),
                    ),
                ),
            ),
        )
        val err = assertFailsWith<SemanticException> {
            KotlFrontendV1.checkModules(modules, env)
        }
        assertTrue(err.message.orEmpty().contains("Ambiguous"), "Expected ambiguous function error, got: ${err.message}")
    }

    @Test
    fun c3InterfaceInNamedPackageAndC4GenericsAndNullAssertionWorkAtRuntime() {
        val env = ExecutionEnvironment.sandboxed()
        val modules = listOf(
            ModuleUnit(
                "m",
                listOf(
                    SourceUnit(
                        "iface.kt",
                        """
                            package p
                            interface Scorable {
                                fun score(): Int
                            }
                            class Item(val v: Int) : Scorable {
                                override fun score(): Int = v * 2
                            }
                            class Holder<T>(val item: T?)
                        """.trimIndent(),
                    ),
                    SourceUnit(
                        "use.kt",
                        """
                            package q
                            import p.Holder
                            import p.Item
                            import p.Scorable
                            fun run(): Int {
                                val h: Holder<Item> = Holder(Item(21))
                                val s: Scorable = h.item!!
                                return s.score()
                            }
                        """.trimIndent(),
                    ),
                ),
            ),
        )
        assertEquals(42, (KotlFrontendV1.createModuleInterpreter(modules, env, entryExpression = "q.run()").eval() as IntValue).value)
    }

    @Test
    fun c5ModuleCompilerEnforcesSharedFrontendLimits() {
        val tight = ExecutionEnvironment.sandboxed(
            SandboxPolicy.defaults().narrow {
                frontendLimits = frontendLimits.narrow {
                    maxSourceBytes = 80
                }
            }
        )
        val modules = listOf(
            ModuleUnit(
                "m",
                listOf(
                    SourceUnit("a.kt", "package p\nfun f1(x: Int): Int = x + 1000000"),
                    SourceUnit("b.kt", "package p\nfun f2(x: Int): Int = x + 2000000"),
                ),
            ),
        )
        assertFailsWith<com.sunnychung.lib.multiplatform.kotlite.error.ExecutionLimitException> {
            KotlFrontendV1.checkModules(modules, tight)
        }
    }

    @Test
    fun c6InternalClassesWithSamePackageAndNameInDifferentModulesDoNotCollide() {
        val env = ExecutionEnvironment.sandboxed()
        val modules = listOf(
            ModuleUnit(
                "modA",
                listOf(
                    SourceUnit("a.kt", "package shared\ninternal class Helper(val v: Int)\nfun fromA(): Int = Helper(10).v"),
                ),
            ),
            ModuleUnit(
                "modB",
                dependencies = listOf("modA"),
                sources = listOf(
                    SourceUnit("b.kt", "package shared\ninternal class Helper(val v: Int)\nfun fromB(): Int = Helper(32).v + fromA()"),
                ),
            ),
        )
        assertEquals(42, (KotlFrontendV1.createModuleInterpreter(modules, env, entryExpression = "shared.fromB()").eval() as IntValue).value)
    }

    @Test
    fun h1RootPackageDoesNotShadowNamedPackageAndH2MutualClassMethodsAndH5EnumPropsAndH6CtorInitOrder() {
        val env = ExecutionEnvironment.sandboxed()
        val modules = listOf(
            ModuleUnit(
                "m",
                listOf(
                    SourceUnit("root.kt", "class Box(val v: Int)"),
                    SourceUnit(
                        "named.kt",
                        """
                            package p
                            class Box(val v: Int)
                            class A {
                                fun callB(b: B): Int = b.value()
                            }
                            class B {
                                fun value(): Int = 11
                            }
                            enum class Color(val code: Int) {
                                RED(1),
                                BLUE(2),
                            }
                            class Holder {
                                val captured: Int = baseValue
                            }
                            val holder: Holder = Holder()
                            val baseValue: Int = 29
                            fun test(): Int = Box(1).v + A().callB(B()) + Color.RED.code + holder.captured
                        """.trimIndent(),
                    ),
                ),
            ),
        )
        // 1 + 11 + 1 + 29 = 42
        assertEquals(42, (KotlFrontendV1.createModuleInterpreter(modules, env, entryExpression = "p.test()").eval() as IntValue).value)
    }

    @Test
    fun h4DistinctClassMethodsDoNotTriggerFalseRecursionAndH7MultilineSoftModifierStillParses() {
        val env = ExecutionEnvironment.sandboxed()
        val code = """
            data class Point(val x: Int)
            sealed class Shape
            class A { fun work(): Int = 1 }
            class B { fun work(a: A): Int = a.work() }
            val data = 10
            data
            val y = 20
            B().work(A()) + data + y
        """.trimIndent()
        val view = KotlFrontendV1.checkScript(SourceUnit("h4h7.kt", code), env)
        assertTrue("syntax.data-class" in view.requirements.features)
        assertTrue("syntax.sealed-class" in view.requirements.features)
        assertFalse("calls.recursion" in view.requirements.features, "Distinct A.work/B.work must not trigger false recursion")
        assertEquals(31, (KotliteInterpreter("h4h7.kt", code, env).eval() as IntValue).value)
    }
}
