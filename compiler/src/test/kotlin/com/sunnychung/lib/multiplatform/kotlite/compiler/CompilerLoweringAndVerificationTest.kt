package com.sunnychung.lib.multiplatform.kotlite.compiler

import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceSpan
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CompilerLoweringAndVerificationTest {

    private fun embeddedCheckEnv(): ExecutionEnvironment =
        ExecutionEnvironment.trusted {
            install(AllStdLibModules { })
            IntrinsicDeclarations.registerForChecking(this, StandardBoardIntrinsics.ALL)
        }

    private fun exportModule(
        code: String,
        filename: String = "Main.kt",
    ) = KotlFrontendV1.exportModuleGraph(
        modules = listOf(ModuleUnit("app", listOf(SourceUnit(filename, code)))),
        environment = embeddedCheckEnv(),
    )

    @Test
    fun lowersFullPhase5AllowlistSliceAndVerifiesCleanly() {
        val graph = exportModule(
            """
            package app

            val LED_PIN: Int = 25
            var counter: Int = 0

            fun fillAndSum(buf: IntArray, scale: Int): Int {
                for (i in 0 until buf.size) {
                    buf[i] = (i + 1) * scale
                }
                var sum = 0
                for (i in 0..buf.lastIndex) {
                    sum += buf[i]
                }
                return sum
            }

            fun classify(x: Int): Int = when (x) {
                0 -> 10
                1, 2 -> 20
                else -> if (x > 2 && x < 100) (x shl 1) xor 3 else (x ushr 1) and 0xFF
            }

            fun main(): Int {
                gpioInit(LED_PIN, true)
                val arr = IntArray(4)
                val total = fillAndSum(arr, 2)
                var acc = 0
                var k = 0
                while (k < 3) {
                    k++
                    if (k == 2) continue
                    acc += classify(k)
                }
                var d = 0
                do {
                    d++
                } while (d < 2)
                counter = total + acc + d
                gpioSet(LED_PIN, (counter and 1) == 0)
                return counter
            }
            """.trimIndent(),
        )

        val compiled = KotlCompilerPipeline.compile(graph)
        assertEquals("main", compiled.module.functions.single { it.isEntry }.kotlinName)
        assertEquals(3, compiled.module.functions.size)
        assertEquals(2, compiled.module.globals.size)
        assertEquals(setOf("board.gpioInit", "board.gpioSet"), compiled.module.intrinsics.map { it.id }.toSet())
        assertTrue(compiled.module.noFloat)
        // Verify IntArray slot was recorded with exact static length 4.
        val mainFn = compiled.module.functions.single { it.isEntry }
        assertEquals(listOf(4), mainFn.arraySlots.map { it.length })
    }

    @Test
    fun lowersInfinitePollingLoopCleanly() {
        val graph = exportModule(
            """
            package app

            fun main() {
                val pin = 25
                gpioInit(pin, true)
                var on = false
                while (true) {
                    on = !on
                    gpioSet(pin, on)
                    sleepMs(250)
                }
            }
            """.trimIndent(),
        )
        val compiled = KotlCompilerPipeline.compile(graph)
        val mainFn = compiled.module.functions.single { it.isEntry }
        assertEquals(IrType.UNIT, mainFn.returnType)
        assertEquals(
            setOf("board.gpioInit", "board.gpioSet", "board.sleepMs"),
            compiled.module.intrinsics.map { it.id }.toSet(),
        )
    }

    @Test
    fun preservesExplicitLeftToRightEvaluationOrderInFlatStatements() {
        val graph = exportModule(
            """
            package app

            fun step(tag: Int): Int {
                traceEvent(tag, tag * 10)
                return tag
            }

            fun combine(a: Int, b: Int, c: Int): Int = a * 100 + b * 10 + c

            fun main(): Int {
                return combine(step(1), step(2) + step(3), step(4))
            }
            """.trimIndent(),
        )
        val compiled = KotlCompilerPipeline.compile(graph)
        val mainFn = compiled.module.functions.single { it.isEntry }
        val calls = mainFn.blocks.flatMap { it.statements }.filterIsInstance<IrStmt.Call>()
        // Expect 4 sequenced calls to step(1), step(2), step(3), step(4), followed by combine(...)!
        assertEquals(5, calls.size)
        val stepArgs = calls.take(4).map { (it.args.single() as IrAtom.ConstI32).value }
        assertEquals(listOf(1, 2, 3, 4), stepArgs)
        assertTrue(calls.last().targetFunctionId.contains("combine"))
        // And combine's arguments are strictly flat atomic TempRefs (zero nested expressions!).
        assertTrue(calls.last().args.all { it is IrAtom.TempRef })
    }

    @Test
    fun rejectsFloatsAndDoublesUnderNoFloatProfile() {
        val floatGraph = exportModule("package app\nfun main(): Int {\n val f = 1.5f\n return 0\n}")
        val floatErr = assertFailsWith<IrLoweringException> {
            FrontendToIrLowerer.lower(floatGraph)
        }
        assertTrue(floatErr.errors.any { it.code == "KOTL-IR-NO-FLOAT" && it.file == "Main.kt" && it.line == 3 })

        val doubleGraph = exportModule("package app\nfun main(): Int {\n val d = 2.5\n return 0\n}")
        val doubleErr = assertFailsWith<IrLoweringException> {
            FrontendToIrLowerer.lower(doubleGraph)
        }
        assertTrue(doubleErr.errors.any { it.code == "KOTL-IR-NO-FLOAT" && it.line == 3 })
    }

    @Test
    fun rejectsDisallowedStdlibCallsClassesStringsListsTryThrowLambdasNullableAndDynamicArray() {
        // 1. Disallowed stdlib call (println)
        val printlnGraph = exportModule("package app\nfun main() { println(42) }")
        val printlnErr = assertFailsWith<IrLoweringException> { FrontendToIrLowerer.lower(printlnGraph) }
        assertTrue(printlnErr.errors.any { it.code == "KOTL-IR-DISALLOWED-CALL" })

        // 2. Lists (listOf)
        val listGraph = exportModule("package app\nfun main(): Int { val xs = listOf(1, 2); return xs.size }")
        val listErr = assertFailsWith<IrLoweringException> { FrontendToIrLowerer.lower(listGraph) }
        assertTrue(listErr.errors.isNotEmpty())

        // 3. Classes
        val classGraph = exportModule("package app\nclass Box(val x: Int)\nfun main(): Int = Box(5).x")
        val classErr = assertFailsWith<IrLoweringException> { FrontendToIrLowerer.lower(classGraph) }
        assertTrue(classErr.errors.any { it.code == "KOTL-IR-CLASS-UNSUPPORTED" })

        // 4. Strings
        val strGraph = exportModule("package app\nfun main(): Int { val s = \"hi\"; return 0 }")
        val strErr = assertFailsWith<IrLoweringException> { FrontendToIrLowerer.lower(strGraph) }
        assertTrue(strErr.errors.any { it.code == "KOTL-IR-DISALLOWED-TYPE" || it.code == "KOTL-IR-STRING-UNSUPPORTED" })

        // 5. Try/catch & throw
        val tryGraph = exportModule("package app\nfun main(): Int = try { 1 } catch (e: Exception) { 2 }")
        val tryErr = assertFailsWith<IrLoweringException> { FrontendToIrLowerer.lower(tryGraph) }
        assertTrue(tryErr.errors.any { it.code == "KOTL-IR-TRY-UNSUPPORTED" })

        val throwGraph = exportModule("package app\nfun main() { throw Exception(\"boom\") }")
        val throwErr = assertFailsWith<IrLoweringException> { FrontendToIrLowerer.lower(throwGraph) }
        assertTrue(throwErr.errors.any { it.code == "KOTL-IR-THROW-UNSUPPORTED" })

        // 6. Nullable references
        val nullGraph = exportModule("package app\nfun main(): Int { val x: Int? = null; return 0 }")
        val nullErr = assertFailsWith<IrLoweringException> { FrontendToIrLowerer.lower(nullGraph) }
        assertTrue(nullErr.errors.any { it.code == "KOTL-IR-NULLABLE" })

        // 7. Lambda / closure (IntArray initializer lambda)
        val lambdaGraph = exportModule("package app\nfun main(): Int { val a = IntArray(4) { it * 2 }; return a[0] }")
        val lambdaErr = assertFailsWith<IrLoweringException> { FrontendToIrLowerer.lower(lambdaGraph) }
        assertTrue(lambdaErr.errors.any { it.code == "KOTL-IR-ARRAY-CTOR" })

        // 8. Dynamic non-constant IntArray size
        val dynArrGraph = exportModule("package app\nfun make(n: Int): Int { val a = IntArray(n); return a.size }\nfun main(): Int = make(4)")
        val dynArrErr = assertFailsWith<IrLoweringException> { FrontendToIrLowerer.lower(dynArrGraph) }
        assertTrue(dynArrErr.errors.any { it.code == "KOTL-IR-DYNAMIC-ARRAY-SIZE" })

        // 9. Returning IntArray from function (local stack escape)
        val escapeGraph = exportModule("package app\nfun leak(): IntArray = IntArray(4)\nfun main(): Int = leak()[0]")
        val escapeErr = assertFailsWith<IrLoweringException> { FrontendToIrLowerer.lower(escapeGraph) }
        assertTrue(escapeErr.errors.any { it.code == "KOTL-IR-ARRAY-ESCAPE" })
    }

    @Test
    fun rejectsDirectAndMutualRecursion() {
        val directGraph = exportModule(
            """
            package app
            fun fact(n: Int): Int = if (n <= 1) 1 else n * fact(n - 1)
            fun main(): Int = fact(5)
            """.trimIndent(),
        )
        val directErr = assertFailsWith<IrLoweringException> { FrontendToIrLowerer.lower(directGraph) }
        assertTrue(directErr.errors.any { it.code == "KOTL-IR-RECURSION" })

        val mutualGraph = exportModule(
            """
            package app
            fun isEven(n: Int): Boolean = if (n == 0) true else isOdd(n - 1)
            fun isOdd(n: Int): Boolean = if (n == 0) false else isEven(n - 1)
            fun main(): Int = if (isEven(4)) 1 else 0
            """.trimIndent(),
        )
        val mutualErr = assertFailsWith<IrLoweringException> { FrontendToIrLowerer.lower(mutualGraph) }
        assertTrue(mutualErr.errors.any { it.code == "KOTL-IR-RECURSION" })
    }

    @Test
    fun reachabilityPrunerEliminatesUnusedFunctionsGlobalsAndUnrelatedLibraries() {
        val modules = listOf(
            ModuleUnit(
                moduleId = "unused_lib",
                sources = listOf(
                    SourceUnit(
                        path = "unused_lib/Heavy.kt",
                        code = """
                        package unused.lib

                        val HEAVY_SEED: Int = 999
                        fun helperA(x: Int): Int = x * 3 + HEAVY_SEED
                        fun helperB(x: Int): Int = helperA(x) + helperA(x + 1)
                        fun helperWithFloat(x: Double): Double = x * 3.14
                        """.trimIndent(),
                    ),
                ),
            ),
            ModuleUnit(
                moduleId = "app",
                dependencies = listOf("unused_lib"),
                sources = listOf(
                    SourceUnit(
                        path = "app/Main.kt",
                        code = """
                        package app

                        import unused.lib.helperB
                        import unused.lib.HEAVY_SEED

                        val USED_CONST: Int = 7
                        val UNUSED_LOCAL_GLOBAL: Int = 123

                        fun usedHelper(x: Int): Int = x + USED_CONST
                        fun deadLocalHelper(x: Int): Int = x * UNUSED_LOCAL_GLOBAL

                        fun main(): Int = usedHelper(5)
                        """.trimIndent(),
                    ),
                ),
            ),
        )
        val graph = KotlFrontendV1.exportModuleGraph(modules, embeddedCheckEnv())
        val compiled = KotlCompilerPipeline.compile(graph)

        val retainedFnNames = compiled.module.functions.map { it.kotlinName }.toSet()
        assertEquals(setOf("main", "usedHelper"), retainedFnNames)
        assertEquals(setOf("USED_CONST"), compiled.module.globals.map { it.kotlinName }.toSet())
        assertTrue(compiled.module.intrinsics.isEmpty())

        val prunedNames = compiled.prunedSymbols.map { it.kotlinName }.toSet()
        assertTrue("helperA" in prunedNames)
        assertTrue("helperB" in prunedNames)
        assertTrue("helperWithFloat" in prunedNames)
        assertTrue("HEAVY_SEED" in prunedNames)
        assertTrue("deadLocalHelper" in prunedNames)
        assertTrue("UNUSED_LOCAL_GLOBAL" in prunedNames)
        assertFalse(compiled.module.functions.any { it.moduleId == "unused_lib" })
        assertFalse(compiled.module.globals.any { it.moduleId == "unused_lib" })
    }

    @Test
    fun irVerifierCatchesUndefinedTempTypeMismatchAndInjectedRecursion() {
        val sp = SourceSpan("Manual.kt", 1, 1, 0, 1)

        // 1. Use of temp before definition
        val undefTempMod = IrModule(
            entryFunctionId = "app#main()",
            functions = listOf(
                IrFunction(
                    id = "app#main()",
                    kotlinName = "main",
                    moduleId = "app",
                    packageName = "app",
                    params = emptyList(),
                    returnType = IrType.I32,
                    locals = emptyList(),
                    temps = listOf(IrTempDecl(0, IrType.I32)),
                    arraySlots = emptyList(),
                    blocks = listOf(
                        IrBlock(
                            id = 0,
                            label = "entry",
                            statements = emptyList(),
                            terminator = IrTerminator.Return(IrAtom.TempRef(0, IrType.I32), sp),
                        )
                    ),
                    isEntry = true,
                    span = sp,
                )
            ),
            globals = emptyList(),
            intrinsics = emptyList(),
            noFloat = true,
        )
        val err1 = assertFailsWith<IrVerificationException> { IrVerifier.verify(undefTempMod) }
        assertTrue(err1.errors.any { it.code == "KOTL-IRV-UNDEF-TEMP" })

        // 2. Binary op type mismatch (I32 + BOOL)
        val badTypeMod = undefTempMod.copy(
            functions = listOf(
                undefTempMod.functions.single().copy(
                    blocks = listOf(
                        IrBlock(
                            id = 0,
                            label = "entry",
                            statements = listOf(
                                IrStmt.EvalTemp(
                                    tempId = 0,
                                    type = IrType.I32,
                                    expr = IrExpr.Binary(IrBinaryOp.ADD, IrAtom.ConstI32(1), IrAtom.ConstBool(true), IrType.I32, sp),
                                    span = sp,
                                )
                            ),
                            terminator = IrTerminator.Return(IrAtom.TempRef(0, IrType.I32), sp),
                        )
                    )
                )
            )
        )
        val err2 = assertFailsWith<IrVerificationException> { IrVerifier.verify(badTypeMod) }
        assertTrue(err2.errors.any { it.code == "KOTL-IRV-BINARY-TYPE" })

        // 3. Injected direct recursion cycle
        val recMod = undefTempMod.copy(
            functions = listOf(
                undefTempMod.functions.single().copy(
                    blocks = listOf(
                        IrBlock(
                            id = 0,
                            label = "entry",
                            statements = listOf(
                                IrStmt.Call(
                                    targetFunctionId = "app#main()",
                                    args = emptyList(),
                                    destTempId = 0,
                                    returnType = IrType.I32,
                                    span = sp,
                                )
                            ),
                            terminator = IrTerminator.Return(IrAtom.TempRef(0, IrType.I32), sp),
                        )
                    )
                )
            )
        )
        val err3 = assertFailsWith<IrVerificationException> { IrVerifier.verify(recMod) }
        assertTrue(err3.errors.any { it.code == "KOTL-IRV-RECURSION" })
    }

    @Test
    fun lowersScriptGraphModeAndPrunesUnusedGlobalInitializers() {
        val scriptGraph = KotlFrontendV1.exportScriptGraph(
            source = SourceUnit(
                path = "ScriptSmoke.kt",
                code = """
                val seed: Int = 10
                fun helper(x: Int): Int = x + seed
                fun unusedHelper(x: Int): Int = x * 99
                helper(32)
                """.trimIndent(),
            ),
            environment = embeddedCheckEnv(),
        )
        val compiled = KotlCompilerPipeline.compile(scriptGraph)
        assertEquals(setOf("main", "helper"), compiled.module.functions.map { it.kotlinName }.toSet())
        assertEquals(setOf("seed"), compiled.module.globals.map { it.kotlinName }.toSet())
        assertTrue(compiled.prunedSymbols.any { it.kotlinName == "unusedHelper" })
    }

    @Test
    fun rejectsMutableIntArrayLocalsAndReassignmentInLowererAndVerifier() {
        // C3: Lowerer rejects `var a = IntArray(4)` to prevent cross-iteration aliasing
        val varArrGraph = exportModule(
            """
            package app
            fun main(): Int {
                var ref = IntArray(4)
                for (i in 0 until 2) {
                    val tmp = IntArray(4)
                    tmp[0] = i
                    ref = tmp
                }
                return ref[0]
            }
            """.trimIndent(),
        )
        val err = assertFailsWith<IrLoweringException> { FrontendToIrLowerer.lower(varArrGraph) }
        assertTrue(err.errors.any { it.code == "KOTL-IR-ARRAY-REASSIGN" })

        // C3: IrVerifier independently rejects an injected second StoreLocal to an IntArray local
        val sp = SourceSpan("Manual.kt", 1, 1, 0, 1)
        val arrType = IrType.IntArray(4)
        val badMod = IrModule(
            entryFunctionId = "app#main()",
            functions = listOf(
                IrFunction(
                    id = "app#main()",
                    kotlinName = "main",
                    moduleId = "app",
                    packageName = "app",
                    params = emptyList(),
                    returnType = IrType.I32,
                    locals = listOf(IrLocal(0, "a", "a", arrType, isMutable = false, span = sp)),
                    temps = listOf(IrTempDecl(0, arrType), IrTempDecl(1, arrType)),
                    arraySlots = listOf(IrArraySlot(0, 4, sp), IrArraySlot(1, 4, sp)),
                    blocks = listOf(
                        IrBlock(
                            id = 0,
                            label = "entry",
                            statements = listOf(
                                IrStmt.AllocIntArray(0, 4, 0, sp),
                                IrStmt.StoreLocal(0, IrAtom.TempRef(0, arrType), sp),
                                IrStmt.AllocIntArray(1, 4, 1, sp),
                                IrStmt.StoreLocal(0, IrAtom.TempRef(1, arrType), sp),
                            ),
                            terminator = IrTerminator.Return(IrAtom.ConstI32(0), sp),
                        )
                    ),
                    isEntry = true,
                    span = sp,
                )
            ),
            globals = emptyList(),
            intrinsics = emptyList(),
            noFloat = true,
        )
        val vErr = assertFailsWith<IrVerificationException> { IrVerifier.verify(badMod) }
        assertTrue(vErr.errors.any { it.code == "KOTL-IRV-ARRAY-REASSIGN" })
    }

    @Test
    fun rejectsParameterizedEntryFunctionInLowererAndVerifier() {
        // H3: Entry function with parameters must fail closed in lowerer and verifier
        val graph = exportModule("package app\nfun main(arg: Int): Int = arg + 1")
        val err = assertFailsWith<IrLoweringException> { FrontendToIrLowerer.lower(graph) }
        assertTrue(err.errors.any { it.code == "KOTL-IR-ENTRY-PARAMS" })

        val sp = SourceSpan("Manual.kt", 1, 1, 0, 1)
        val badMod = IrModule(
            entryFunctionId = "app#main(Int)",
            functions = listOf(
                IrFunction(
                    id = "app#main(Int)",
                    kotlinName = "main",
                    moduleId = "app",
                    packageName = "app",
                    params = listOf(IrParam(0, "x", "x", IrType.I32, sp)),
                    returnType = IrType.I32,
                    locals = emptyList(),
                    temps = emptyList(),
                    arraySlots = emptyList(),
                    blocks = listOf(
                        IrBlock(0, "entry", emptyList(), IrTerminator.Return(IrAtom.ParamRef(0, "x", IrType.I32), sp))
                    ),
                    isEntry = true,
                    span = sp,
                )
            ),
            globals = emptyList(),
            intrinsics = emptyList(),
            noFloat = true,
        )
        val vErr = assertFailsWith<IrVerificationException> { IrVerifier.verify(badMod) }
        assertTrue(vErr.errors.any { it.code == "KOTL-IRV-ENTRY-PARAMS" })
    }

    @Test
    fun rejectsMixedIntLongEqualityAndUserInfixOverload() {
        // H4: Mixed Int == Long rejected fail-closed
        val eqGraph = exportModule(
            """
            package app
            fun main(): Int {
                val a: Int = 1
                val b: Long = 1L
                return if (a == b) 1 else 0
            }
            """.trimIndent(),
        )
        val eqErr = assertFailsWith<IrLoweringException> { FrontendToIrLowerer.lower(eqGraph) }
        assertTrue(eqErr.errors.any { it.code == "KOTL-IR-BINARY-TYPES" })

        // M3: User-defined infix overload named `and` must be rejected (never silently lowered to bitwise and)
        val infixGraph = exportModule(
            """
            package app
            infix fun Int.and(other: Int): Int = this + other
            fun main(): Int = 1 and 2
            """.trimIndent(),
        )
        val infixErr = assertFailsWith<IrLoweringException> { FrontendToIrLowerer.lower(infixGraph) }
        assertTrue(infixErr.errors.any { it.code == "KOTL-IR-INFIX-OVERLOAD" || it.code == "KOTL-IR-EXT-FN" })
    }

    @Test
    fun lowersMixedTypeStatementIfWhenAndRetainsImpureUnreferencedGlobalsAndDisambiguatesPrivateDecls() {
        // H6: Statement-position if/when with mixed branch types (Int vs Unit -> Any) lowers cleanly
        val mixedStmtGraph = exportModule(
            """
            package app
            fun compute(x: Int): Int = x + 1
            fun main(): Int {
                var r = 0
                if (r == 0) {
                    compute(10)
                } else {
                    traceEvent(1, 2)
                }
                when (r) {
                    0 -> compute(20)
                    else -> traceEvent(3, 4)
                }
                return r
            }
            """.trimIndent(),
        )
        val compiledMixed = KotlCompilerPipeline.compile(mixedStmtGraph)
        assertEquals(2, compiledMixed.module.functions.size)

        // H5: Unreferenced global with impure initializer in active module MUST be retained!
        val impureGlobalGraph = exportModule(
            """
            package app
            var sideEffectCount: Int = 0
            fun bump(): Int {
                sideEffectCount++
                return sideEffectCount
            }
            val UNUSED_IMPURE: Int = bump()
            fun main(): Int = sideEffectCount
            """.trimIndent(),
        )
        val compiledImpure = KotlCompilerPipeline.compile(impureGlobalGraph)
        assertTrue(compiledImpure.module.globals.any { it.kotlinName == "UNUSED_IMPURE" })
        assertTrue(compiledImpure.module.functions.any { it.kotlinName == "bump" })

        // M2: Same-package private top-level functions across two files coexist with distinct IR IDs!
        val privGraph = KotlFrontendV1.exportModuleGraph(
            modules = listOf(
                ModuleUnit(
                    moduleId = "app",
                    sources = listOf(
                        SourceUnit("f1.kt", "package p\nprivate val B: Int = 10\nprivate fun secret(): Int = B\nfun fromOne(): Int = secret()"),
                        SourceUnit("f2.kt", "package p\nprivate val B: Int = 20\nprivate fun secret(): Int = B\nfun fromTwo(): Int = secret()"),
                        SourceUnit("main.kt", "package p\nfun main(): Int = fromOne() + fromTwo()"),
                    ),
                )
            ),
            environment = embeddedCheckEnv(),
        )
        val compiledPriv = KotlCompilerPipeline.compile(privGraph)
        assertEquals(2, compiledPriv.module.functions.count { it.kotlinName == "secret" })
        assertEquals(2, compiledPriv.module.globals.count { it.kotlinName == "B" })
    }

    @Test
    fun irVerifierEnforcesM1HardeningChecks() {
        val sp = SourceSpan("Manual.kt", 1, 1, 0, 1)

        // 1. Non-constant atom in global.constantInit rejected
        val badGlobalConst = IrModule(
            entryFunctionId = "app#main()",
            functions = listOf(
                IrFunction("app#main()", "main", "app", "app", emptyList(), IrType.I32, emptyList(), emptyList(), emptyList(),
                    listOf(IrBlock(0, "entry", emptyList(), IrTerminator.Return(IrAtom.ConstI32(0), sp))),
                    isEntry = true, span = sp),
            ),
            globals = listOf(
                IrGlobal("app#g", "g", "app", "app", IrType.I32, false, constantInit = IrAtom.TempRef(0, IrType.I32), initFunctionId = null, span = sp)
            ),
            intrinsics = emptyList(),
            noFloat = true,
        )
        val e1 = assertFailsWith<IrVerificationException> { IrVerifier.verify(badGlobalConst) }
        assertTrue(e1.errors.any { it.code == "KOTL-IRV-GLOBAL-CONST-ATOM" })

        // 2. Unreachable dead block rejected
        val deadBlockMod = IrModule(
            entryFunctionId = "app#main()",
            functions = listOf(
                IrFunction("app#main()", "main", "app", "app", emptyList(), IrType.I32, emptyList(), emptyList(), emptyList(),
                    listOf(
                        IrBlock(0, "entry", emptyList(), IrTerminator.Return(IrAtom.ConstI32(1), sp)),
                        IrBlock(1, "dead", emptyList(), IrTerminator.Return(IrAtom.ConstI32(2), sp)),
                    ),
                    isEntry = true, span = sp),
            ),
            globals = emptyList(),
            intrinsics = emptyList(),
            noFloat = true,
        )
        val e2 = assertFailsWith<IrVerificationException> { IrVerifier.verify(deadBlockMod) }
        assertTrue(e2.errors.any { it.code == "KOTL-IRV-UNREACHABLE-BLOCK" })

        // 3. Non-contiguous temp ID rejected & exact IntArray type mismatch in TempRef rejected
        val badIndexAndType = IrModule(
            entryFunctionId = "app#main()",
            functions = listOf(
                IrFunction("app#main()", "main", "app", "app", emptyList(), IrType.I32, emptyList(),
                    listOf(IrTempDecl(5, IrType.IntArray(4))),
                    listOf(IrArraySlot(0, 4, sp)),
                    listOf(
                        IrBlock(0, "entry", listOf(
                            IrStmt.AllocIntArray(0, 4, 5, sp),
                        ), IrTerminator.Return(IrAtom.ConstI32(0), sp))
                    ),
                    isEntry = true, span = sp),
            ),
            globals = emptyList(),
            intrinsics = emptyList(),
            noFloat = true,
        )
        val e3 = assertFailsWith<IrVerificationException> { IrVerifier.verify(badIndexAndType) }
        assertTrue(e3.errors.any { it.code == "KOTL-IRV-TEMP-INDEX" })
    }
}
