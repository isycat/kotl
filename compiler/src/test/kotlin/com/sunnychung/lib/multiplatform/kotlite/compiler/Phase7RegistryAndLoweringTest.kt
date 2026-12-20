package com.sunnychung.lib.multiplatform.kotlite.compiler

import com.sunnychung.lib.multiplatform.kotlite.compiler.registry.OperationLoweringKind
import com.sunnychung.lib.multiplatform.kotlite.compiler.registry.STDLIB_REGISTRY_VERSION
import com.sunnychung.lib.multiplatform.kotlite.compiler.registry.StdlibOperationRegistry
import com.sunnychung.lib.multiplatform.kotlite.compiler.registry.StdlibOrigin
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StandardStorageContracts
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageBudgetConfig
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageDiagnosticCodes
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StoragePlanValidator
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class Phase7RegistryAndLoweringTest {

    private fun checkEnv(
        intrinsics: List<IntrinsicContract> = StandardBoardIntrinsics.ALL,
    ): ExecutionEnvironment = ExecutionEnvironment.trusted {
        install(AllStdLibModules { })
        IntrinsicDeclarations.registerForChecking(this, intrinsics)
    }

    private fun compilePhase7(
        code: String,
        entry: String = "main",
        config: LoweringConfig = LoweringConfig(
            allowFloatingPoint = false,
            intrinsics = StandardBoardIntrinsics.ALL,
            entryFunctionName = entry,
            pruneUnreachableBeforeLowering = true,
            profile = LoweringProfile.PHASE7_IDIOMATIC,
        ),
    ): CompiledIrResult {
        val mod = ModuleUnit(
            moduleId = "app",
            sources = listOf(SourceUnit("Main.kt", code)),
        )
        val graph = KotlFrontendV1.exportModuleGraph(listOf(mod), checkEnv(config.intrinsics))
        return KotlCompilerPipeline.compile(graph, config)
    }

    private fun verifyStorage(
        compiled: CompiledIrResult,
        budgets: StorageBudgetConfig = StorageBudgetConfig(),
    ) = StorageAnalyzer.analyze(
        module = compiled.module,
        budgets = budgets,
        contracts = StandardStorageContracts.ALL,
    ).also { res ->
        if (res.passed && res.plan != null) {
            val valRes = StoragePlanValidator.validate(
                module = compiled.module,
                plan = res.plan,
                budgets = budgets,
                contracts = StandardStorageContracts.ALL,
            )
            assertTrue(
                valRes.passed,
                "Independent StoragePlanValidator failed:\n${valRes.diagnostics.joinToString("\n") { it.format() }}"
            )
        }
    }

    @Test
    fun stdlibOperationRegistryIsVersionedImmutableAndCoversGeneratedAndHandwrittenModules() {
        val reg = StdlibOperationRegistry.V1
        assertEquals(1, STDLIB_REGISTRY_VERSION)
        assertEquals(1, reg.version)
        assertEquals(64, reg.fingerprintSha256.length)
        assertEquals(reg.fingerprintSha256, StdlibOperationRegistry.V1.fingerprintSha256)

        val generated = reg.entries.filter { it.origin == StdlibOrigin.GENERATED_HEADER }
        val handwritten = reg.entries.filter { it.origin == StdlibOrigin.HANDWRITTEN_MODULE }
        assertTrue(generated.isNotEmpty(), "Registry must cover :stdlib-generator headers")
        assertTrue(handwritten.isNotEmpty(), "Registry must cover handwritten stdlib modules")

        // Verify key generated & handwritten operations are registered with semantics and contracts
        val takeEntry = assertNotNull(reg.resolveOrNull(null, "Sequence", "take", listOf("Int")))
        assertEquals(OperationLoweringKind.FUSED_SEQUENCE_STAGE, takeEntry.loweringKind)
        assertTrue("IllegalArgumentException" in takeEntry.interpreterSemantics)
        assertTrue(takeEntry.storageContract.mayFault)

        val asSeq = assertNotNull(reg.resolveOrNull(null, "IntArray", "asSequence", emptyList()))
        assertEquals(OperationLoweringKind.FUSED_SEQUENCE_SOURCE, asSeq.loweringKind)
        assertEquals(StdlibOrigin.HANDWRITTEN_MODULE, asSeq.origin)

        val countEntry = assertNotNull(reg.resolveOrNull(null, "Sequence", "count", emptyList()))
        assertEquals(OperationLoweringKind.FUSED_SEQUENCE_TERMINAL, countEntry.loweringKind)

        val strLen = assertNotNull(reg.resolveOrNull(null, "String", "length", emptyList()))
        assertEquals(OperationLoweringKind.BOUNDED_STRING_OP, strLen.loweringKind)

        val printlnEntry = assertNotNull(reg.resolveOrNull(null, null, "println", listOf("Any?")))
        assertEquals(OperationLoweringKind.INTERPRETER_ONLY_REJECT, printlnEntry.loweringKind)

        // Calling an interpreter-only operation fails closed with KOTL-IR-INTERPRETER-ONLY-OP
        val exInterp = assertFailsWith<IrLoweringException> {
            compilePhase7(
                """
                fun main(): Int {
                    println("hello")
                    return 0
                }
                """.trimIndent()
            )
        }
        assertTrue(
            exInterp.errors.any { it.code == "KOTL-IR-INTERPRETER-ONLY-OP" },
            "Expected KOTL-IR-INTERPRETER-ONLY-OP, got: ${exInterp.errors}"
        )

        // Unregistered operation fails closed with KOTL-IR-UNREGISTERED-OP (zero reflection fallback!)
        val emptyReg = StdlibOperationRegistry.of(version = 1, entries = emptyList())
        val exUnreg = assertFailsWith<IrLoweringException> {
            compilePhase7(
                code = """
                fun main(): Int {
                    val a = IntArray(4)
                    return a.asSequence().count()
                }
                """.trimIndent(),
                config = LoweringConfig(
                    allowFloatingPoint = false,
                    intrinsics = StandardBoardIntrinsics.ALL,
                    entryFunctionName = "main",
                    pruneUnreachableBeforeLowering = true,
                    profile = LoweringProfile.PHASE7_IDIOMATIC,
                    operationRegistry = emptyReg,
                ),
            )
        }
        assertTrue(
            exUnreg.errors.any { it.code == "KOTL-IR-UNREGISTERED-OP" },
            "Expected KOTL-IR-UNREGISTERED-OP with zero host reflection fallback, got: ${exUnreg.errors}"
        )
    }

    @Test
    fun directExtensionFunctionsLowerWithReceiverParamAndPruneUnused() {
        val compiled = compilePhase7(
            """
            fun Int.clamp(lo: Int, hi: Int): Int =
                if (this < lo) lo else if (this > hi) hi else this

            fun IntArray.sumPositive(): Int {
                var acc = 0
                for (i in 0 until this.size) {
                    if (this[i] > 0) acc += this[i]
                }
                return acc
            }

            fun Int.unusedFloatingExt(): Double = this.toDouble() * 1.5

            fun main(): Int {
                val arr = IntArray(4)
                arr[0] = -3
                arr[1] = 10.clamp(0, 5)
                arr[2] = (-2).clamp(0, 5)
                arr[3] = 4
                return arr.sumPositive()
            }
            """.trimIndent()
        )
        val clampFn = assertNotNull(compiled.module.functions.firstOrNull { it.kotlinName == "clamp" })
        assertEquals(3, clampFn.params.size)
        assertEquals("__this", clampFn.params[0].name)
        assertTrue(compiled.module.functions.none { it.kotlinName == "unusedFloatingExt" })
        assertTrue(compiled.prunedSymbols.any { it.kotlinName == "unusedFloatingExt" })

        val storage = verifyStorage(compiled)
        assertTrue(storage.passed, storage.diagnostics.joinToString("\n") { it.format() })
    }

    @Test
    fun classesStructsOperatorsAndMutableAliasingLowerAndVerifyStorage() {
        val compiled = compilePhase7(
            """
            data class Vec2(val x: Int, val y: Int) {
                operator fun plus(other: Vec2): Vec2 = Vec2(x + other.x, y + other.y)
                operator fun unaryMinus(): Vec2 = Vec2(-x, -y)
            }

            class Counter(var count: Int) {
                fun add(delta: Int) {
                    count = count + delta
                }
            }

            fun main(): Int {
                val v = Vec2(3, 4) + (-Vec2(1, 2))
                val a = Counter(v.x + v.y)
                val b = a
                a.add(10)
                return b.count
            }
            """.trimIndent()
        )
        val vecDef = assertNotNull(compiled.module.structs.firstOrNull { it.kotlinName == "Vec2" })
        assertFalse(vecDef.hasMutableFields)
        val counterDef = assertNotNull(compiled.module.structs.firstOrNull { it.kotlinName == "Counter" })
        assertTrue(counterDef.hasMutableFields)

        val storage = verifyStorage(compiled)
        assertTrue(storage.passed, storage.diagnostics.joinToString("\n") { it.format() })
        assertTrue(storage.plan!!.allocations.any { it.siteId.startsWith("structalloc:") })
    }

    @Test
    fun nullableLoweringPreservesAllBitPatternsAndSupportsElvisSafeCallBangBangSmartCast() {
        val compiled = compilePhase7(
            """
            data class PairVal(val a: Int, val b: Int)

            fun maybeMin(flag: Boolean): Int? = if (flag) -2147483647 - 1 else null

            fun main(): Int {
                val x: Int? = maybeMin(true)
                val y: Int? = maybeMin(false)
                val s1 = if (x != null) x else 0
                val s2 = y ?: 42
                val p: PairVal? = PairVal(10, 20)
                val s3 = p?.a ?: 0
                val s4 = x!!
                return (if (s1 == s4) 1 else 0) + s2 + s3
            }
            """.trimIndent()
        )
        val maybeMinFn = assertNotNull(compiled.module.functions.firstOrNull { it.kotlinName == "maybeMin" })
        assertEquals(IrType.Nullable(IrType.I32), maybeMinFn.returnType)

        val mainFn = compiled.module.functions.first { it.isEntry }
        val allExprs = mainFn.blocks.flatMap { it.statements }.filterIsInstance<IrStmt.EvalTemp>().map { it.expr }
        assertTrue(allExprs.any { it is IrExpr.IsNull })
        assertTrue(allExprs.any { it is IrExpr.UnwrapNullable && it.checked })
        assertTrue(allExprs.any { it is IrExpr.UnwrapNullable && !it.checked })

        val storage = verifyStorage(compiled)
        assertTrue(storage.passed, storage.diagnostics.joinToString("\n") { it.format() })
    }

    @Test
    fun specializedGenericsMonomorphizeDeduplicateAndPruneUninstantiated() {
        val compiled = compilePhase7(
            """
            fun <T> pick(cond: Boolean, a: T, b: T): T = if (cond) a else b
            fun <T> applyTwice(x: T, f: (T) -> T): T = f(f(x))
            fun <T> unusedGeneric(x: T): T = x

            fun main(): Int {
                val p1 = pick(true, 10, 20)
                val p2 = pick(false, 3, 4)
                val b1 = pick(true, true, false)
                val doubled = applyTwice(p1 + p2) { it + 5 }
                return if (b1) doubled else 0
            }
            """.trimIndent()
        )
        val pickSpecs = compiled.module.functions.filter { it.kotlinName == "pick" }
        assertEquals(
            2,
            pickSpecs.size,
            "Expected exactly 2 deduplicated specializations of pick (Int and Boolean), got: ${pickSpecs.map { it.id }}"
        )
        assertTrue(compiled.module.functions.none { it.kotlinName == "unusedGeneric" })

        val storage = verifyStorage(compiled)
        assertTrue(storage.passed, storage.diagnostics.joinToString("\n") { it.format() })
    }

    @Test
    fun callerOwnedReturnSlotsVerifyInStorageAnalyzerAndPlanValidator() {
        val compiled = compilePhase7(
            """
            class Box(var v: Int)

            fun makeSamples(seed: Int): IntArray {
                val a = IntArray(4)
                a[0] = seed
                a[1] = seed + 1
                a[2] = seed + 2
                a[3] = seed + 3
                return a
            }

            fun makeBox(v: Int): Box = Box(v)

            fun main(): Int {
                val arr = makeSamples(10)
                val b = makeBox(arr[3])
                b.v = b.v + arr[0]
                return b.v
            }
            """.trimIndent()
        )
        val makeSamplesFn = assertNotNull(compiled.module.functions.firstOrNull { it.kotlinName == "makeSamples" })
        val makeBoxFn = assertNotNull(compiled.module.functions.firstOrNull { it.kotlinName == "makeBox" })
        assertTrue(makeSamplesFn.callerSlotReturn is IrCallerSlotReturn.IntArraySlot)
        assertTrue(makeBoxFn.callerSlotReturn is IrCallerSlotReturn.StructSlot)
        assertTrue(makeSamplesFn.id in compiled.module.callerSlotFunctionIds)
        assertTrue(makeBoxFn.id in compiled.module.callerSlotFunctionIds)

        val storage = verifyStorage(compiled)
        assertTrue(storage.passed, storage.diagnostics.joinToString("\n") { it.format() })
        val plan = assertNotNull(storage.plan)
        assertTrue(plan.allocations.any { it.siteId.startsWith("callslot:") })
    }

    @Test
    fun threeTierClosuresVerifyValidAndRejectOverwrittenAndEscapingCallbacks() {
        // Valid Tier 2 (shared mutable cell across two lambdas) + Tier 3 (register -> dispatch -> clear -> re-register)
        val validCompiled = compilePhase7(
            """
            var globalHits = 0

            fun runPair(f: () -> Unit, g: () -> Unit) {
                f()
                g()
            }

            fun main(): Int {
                var acc = 1
                runPair({ acc = acc + 10 }, { acc = acc * 2 })
                val step = 3
                registerHandler { globalHits = globalHits + step }
                dispatchHandler()
                clearHandler()
                registerHandler { globalHits = globalHits + 7 }
                dispatchHandler()
                clearHandler()
                return acc + globalHits
            }
            """.trimIndent()
        )
        val validStorage = verifyStorage(validCompiled)
        assertTrue(validStorage.passed, validStorage.diagnostics.joinToString("\n") { it.format() })

        // Negative 1: Overwriting registered callback without clearHandler -> KOTL-XMM-006!
        val overwriteCompiled = compilePhase7(
            """
            var globalHits = 0
            fun main(): Int {
                registerHandler { globalHits = globalHits + 1 }
                registerHandler { globalHits = globalHits + 2 }
                dispatchHandler()
                return globalHits
            }
            """.trimIndent()
        )
        val overwriteStorage = StorageAnalyzer.analyze(overwriteCompiled.module)
        assertFalse(overwriteStorage.passed, "Overwritten un-deregistered callback must fail closed!")
        assertTrue(
            overwriteStorage.diagnostics.any { it.code == StorageDiagnosticCodes.OVERWRITTEN_CALLBACK_RETENTION },
            "Expected KOTL-XMM-006, got: ${overwriteStorage.diagnostics}"
        )

        // Negative 2: Escaping frame capture into registered callback -> KOTL-XMM-004!
        val escapeCompiled = compilePhase7(
            """
            fun installBad() {
                var localAcc = 0
                registerHandler { localAcc = localAcc + 1 }
            }
            fun main(): Int {
                installBad()
                dispatchHandler()
                clearHandler()
                return 0
            }
            """.trimIndent()
        )
        val escapeStorage = StorageAnalyzer.analyze(escapeCompiled.module)
        assertFalse(escapeStorage.passed, "Escaping frame capture in registered callback must fail closed!")
        assertTrue(
            escapeStorage.diagnostics.any { it.code == StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE },
            "Expected KOTL-XMM-004, got: ${escapeStorage.diagnostics}"
        )
    }

    @Test
    fun sequencesVerifyFusedZeroSlotsAndRejectEscapingSequenceAndUnboundedToIntArray() {
        val fused = compilePhase7(
            """
            fun countAbove(samples: IntArray, threshold: Int): Int =
                samples.asSequence().filter { it > threshold }.take(8).count()

            fun main(): Int {
                val s = IntArray(16)
                s[0] = 3000
                return countAbove(s, 2048)
            }
            """.trimIndent()
        )
        val countAboveFn = assertNotNull(fused.module.functions.firstOrNull { it.kotlinName == "countAbove" })
        assertTrue(countAboveFn.arraySlots.isEmpty(), "Fused sequence pipeline must allocate ZERO array slots!")
        assertTrue(countAboveFn.structSlots.isEmpty(), "Fused sequence pipeline must allocate ZERO struct/iterator slots!")
        val storage = verifyStorage(fused)
        assertTrue(storage.passed, storage.diagnostics.joinToString("\n") { it.format() })

        // Negative 1: Escaping lazy Sequence over local IntArray -> KOTL-XMM-004!
        val escEx = assertFailsWith<IrLoweringException> {
            compilePhase7(
                """
                fun leaky(): Sequence<Int> {
                    val local = IntArray(4)
                    return local.asSequence().filter { it > 0 }
                }
                fun main(): Int = leaky().count()
                """.trimIndent()
            )
        }
        assertTrue(
            escEx.errors.any { it.code == StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE },
            "Expected KOTL-XMM-004 for escaping Sequence, got: ${escEx.errors}"
        )

        // Negative 2: Unbounded toIntArray() without proven upper bound -> KOTL-XMM-005!
        val unbEx = assertFailsWith<IrLoweringException> {
            compilePhase7(
                """
                fun unbounded(a: IntArray): Int {
                    val out = a.asSequence().filter { it > 0 }.toIntArray()
                    return out.size
                }
                fun main(): Int = unbounded(IntArray(4))
                """.trimIndent()
            )
        }
        assertTrue(
            unbEx.errors.any { it.code == StorageDiagnosticCodes.UNBOUNDED_ALLOCATION },
            "Expected KOTL-XMM-005 for unbounded toIntArray(), got: ${unbEx.errors}"
        )
    }

    @Test
    fun boundedStringsVerifyTemplatesAndRejectTruncationAndDmaLocalBuffers() {
        val valid = compilePhase7(
            """
            fun main() {
                val n = 42
                val msg = "hits=${'$'}n"
                writeLog(msg)
            }
            """.trimIndent()
        )
        val validStorage = verifyStorage(valid)
        assertTrue(validStorage.passed, validStorage.diagnostics.joinToString("\n") { it.format() })
        assertTrue(validStorage.plan!!.allocations.any { it.siteId.startsWith("sbuf:") })

        // Negative 1: Formatted string exceeding writeLog's outputMaxBytes (64B) -> KOTL-XMM-014!
        val overCap = compilePhase7(
            """
            fun main() {
                val n = 123
                val msg = "012345678901234567890123456789012345678901234567890123456789=${'$'}n"
                writeLog(msg)
            }
            """.trimIndent()
        )
        val overCapStorage = StorageAnalyzer.analyze(overCap.module)
        assertFalse(overCapStorage.passed, "String exceeding writeLog outputMaxBytes must fail closed (no implicit truncation)!")
        assertTrue(
            overCapStorage.diagnostics.any { it.code == StorageDiagnosticCodes.STRING_OUTPUT_CAPACITY_EXCEEDED },
            "Expected KOTL-XMM-014, got: ${overCapStorage.diagnostics}"
        )

        // Negative 2: Local formatted string buffer passed to DMA binding -> KOTL-XMM-004 + KOTL-XMM-013!
        val dmaLocal = compilePhase7(
            """
            fun main() {
                val v = 99
                val msg = "dma=${'$'}v"
                dmaSendString(msg)
            }
            """.trimIndent()
        )
        val dmaStorage = StorageAnalyzer.analyze(dmaLocal.module)
        assertFalse(dmaStorage.passed, "Passing local formatted string buffer to DMA must fail closed!")
        assertTrue(
            dmaStorage.diagnostics.any { it.code == StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE },
            "Expected KOTL-XMM-004, got: ${dmaStorage.diagnostics}"
        )
        assertTrue(
            dmaStorage.diagnostics.any { it.code == StorageDiagnosticCodes.ALIAS_OR_RETENTION_CONTRACT_VIOLATION },
            "Expected KOTL-XMM-013, got: ${dmaStorage.diagnostics}"
        )

        // Negative 3: Returning local formatted string from helper -> KOTL-XMM-004!
        val retLocal = compilePhase7(
            """
            fun fmt(x: Int): String = "x=${'$'}x"
            fun main() {
                writeLog(fmt(5))
            }
            """.trimIndent()
        )
        val retLocalStorage = StorageAnalyzer.analyze(retLocal.module)
        assertFalse(retLocalStorage.passed, "Returning local formatted string buffer must fail closed!")
        assertTrue(
            retLocalStorage.diagnostics.any { it.code == StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE },
            "Expected KOTL-XMM-004, got: ${retLocalStorage.diagnostics}"
        )
    }
}
