package com.sunnychung.lib.multiplatform.kotlite.compiler

import com.sunnychung.lib.multiplatform.kotlite.compiler.registry.OperationCost
import com.sunnychung.lib.multiplatform.kotlite.compiler.registry.OperationLoweringKind
import com.sunnychung.lib.multiplatform.kotlite.compiler.registry.StdlibOperationRegistry
import com.sunnychung.lib.multiplatform.kotlite.compiler.registry.StdlibOrigin
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StandardStorageContracts
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageBudgetConfig
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageDiagnosticCodes
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageFingerprints
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StoragePlan
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StoragePlanValidator
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.MemoryExplicitnessPolicy
import com.sunnychung.lib.multiplatform.kotlite.model.XmmIntrinsics
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceSpan
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class XmmCompilerAndStorageTest {

    private fun span(file: String = "XmmTest.kt", line: Int = 1, col: Int = 1): SourceSpan =
        SourceSpan(file, line, col, line, col + 1)

    private fun embeddedCheckEnv(): ExecutionEnvironment =
        ExecutionEnvironment.trusted {
            install(AllStdLibModules { })
            IntrinsicDeclarations.registerForChecking(this, StandardBoardIntrinsics.ALL)
        }

    private fun compileKotl(
        code: String,
        profile: LoweringProfile = LoweringProfile.PHASE7_IDIOMATIC,
        config: LoweringConfig = LoweringConfig(
            allowFloatingPoint = false,
            intrinsics = StandardBoardIntrinsics.ALL,
            entryFunctionName = "main",
            pruneUnreachableBeforeLowering = true,
            profile = profile,
        ),
        filename: String = "Main.kt",
    ): CompiledIrResult {
        val graph = KotlFrontendV1.exportModuleGraph(
            modules = listOf(ModuleUnit("app", listOf(SourceUnit(filename, code)))),
            environment = embeddedCheckEnv(),
        )
        return KotlCompilerPipeline.compile(graph, config)
    }

    private fun verifyStorageAndPlan(
        module: IrModule,
        budgets: StorageBudgetConfig = StorageBudgetConfig(),
        compilerFlags: List<String> = budgets.compilerFlags,
    ): StoragePlan {
        val analysis = StorageAnalyzer.analyze(
            module = module,
            budgets = budgets,
            contracts = StandardStorageContracts.ALL,
            compilerFlags = compilerFlags,
        )
        assertTrue(
            analysis.passed,
            "StorageAnalyzer failed:\n${analysis.diagnostics.joinToString("\n") { it.format() }}",
        )
        val plan = assertNotNull(analysis.plan)
        val validation = StoragePlanValidator.validate(
            module = module,
            plan = plan,
            budgets = budgets,
            contracts = StandardStorageContracts.ALL,
            compilerFlags = compilerFlags,
        )
        assertTrue(
            validation.passed,
            "Independent StoragePlanValidator failed:\n${validation.diagnostics.joinToString("\n") { it.format() }}",
        )
        return plan
    }

    @Test
    fun registryRegistersAllFourXmmIntrinsicsWithDirectIntrinsicZeroHeapContracts() {
        val reg = StdlibOperationRegistry.V1
        for (id in XmmIntrinsics.ALL_IDS) {
            val entry = assertNotNull(reg.findByApiId(id), "Missing XMM intrinsic '$id' in StdlibOperationRegistry.V1")
            assertEquals(StdlibOrigin.HANDWRITTEN_MODULE, entry.origin)
            assertEquals("XmmIntrinsics", entry.moduleName)
            assertEquals(null, entry.ownerType)
            assertEquals(OperationCost.CONSTANT, entry.workCost)
            assertEquals(OperationLoweringKind.DIRECT_INTRINSIC, entry.loweringKind)
            assertFalse(entry.storageContract.allocatesNativeHeap)
            assertFalse(entry.storageContract.mayFault)
            assertTrue(entry.storageContract.modeled)
        }
    }

    @Test
    fun lowersAllFourXmmIntrinsicsInPhase5AndPhase7IncludingNestedReclaimSharedMutableBorrowAndEarlyExits() {
        // 1. Phase 5 minimal profile: reclaim (value + Unit + nested + early break/continue/return),
        //    borrow (explicit param + implicit `it` + mutable IntArray), surrender(v), surrender(v) { }
        val phase5Code = """
            package app

            fun sumBuf(buf: IntArray): Int {
                var acc = 0
                for (i in 0 until buf.size) {
                    acc += buf[i]
                }
                return acc
            }

            fun earlyExitInReclaim(limit: Int): Int {
                var acc = 0
                for (i in 0 until limit) {
                    val v = reclaim {
                        val tmp = IntArray(4)
                        tmp[0] = i + 1
                        if (limit > 100) return -1
                        if (i == 1) return@reclaim 0
                        var localSum = 0
                        for (j in 0 until 4) {
                            if (j == 1) continue
                            if (j == 3) break
                            tmp[j] = i + j
                            localSum += tmp[j]
                        }
                        borrow(tmp) { b ->
                            if (limit < 0) return -2
                            b[1] = b[0] * 2
                            borrow(b) { it[0] + it[1] + localSum }
                        }
                    }
                    acc += v
                }
                val owned = IntArray(2)
                owned[0] = acc
                val moved = surrender(owned)
                val finalTotal = surrender(moved) { s ->
                    s[1] = 5
                    sumBuf(s)
                }
                return finalTotal
            }

            fun main(): Int {
                var out = 0
                reclaim {
                    val outer = IntArray(4)
                    outer[0] = 7
                    reclaim {
                        val inner = IntArray(2)
                        inner[0] = 3
                        out += inner[0]
                    }
                    out += outer[0]
                }
                return out + earlyExitInReclaim(5)
            }
        """.trimIndent()

        val p5Compiled = compileKotl(phase5Code, profile = LoweringProfile.PHASE5_MINIMAL)
        val p5Stmts = p5Compiled.module.functions.flatMap { fn -> fn.blocks.flatMap { it.statements } }
        assertTrue(p5Stmts.any { it is IrStmt.EnterReclaimScope }, "Expected EnterReclaimScope in Phase 5 IR")
        assertTrue(p5Stmts.any { it is IrStmt.ExitReclaimScope }, "Expected ExitReclaimScope in Phase 5 IR")
        assertTrue(p5Stmts.any { it is IrStmt.BeginBorrow }, "Expected BeginBorrow in Phase 5 IR")
        assertTrue(p5Stmts.any { it is IrStmt.EndBorrow }, "Expected EndBorrow in Phase 5 IR")
        assertTrue(p5Stmts.any { it is IrStmt.SurrenderValue }, "Expected SurrenderValue in Phase 5 IR")
        verifyStorageAndPlan(p5Compiled.module)

        // 2. Phase 7 idiomatic profile: mutable class, immutable data class, nested reclaim,
        //    shared mutable borrow, expression surrender, and scoped surrender.
        val phase7Code = """
            package app

            class Counter(var value: Int)
            data class Snapshot(val total: Int, val tag: Int)

            var latest: Snapshot = Snapshot(0, 0)

            fun bump(c: Counter, delta: Int) {
                c.value += delta
            }

            fun main(): Int {
                var acc = 0
                for (step in 0 until 3) {
                    val stepVal = reclaim {
                        val buf = IntArray(4)
                        for (j in 0 until buf.size) {
                            buf[j] = step + j
                        }
                        val c = Counter(0)
                        reclaim {
                            val scratch = IntArray(2)
                            scratch[0] = buf[0]
                            scratch[1] = buf[3]
                            borrow(c) { first ->
                                borrow(c) { second ->
                                    bump(first, scratch[0])
                                    second.value += scratch[1]
                                }
                            }
                        }
                        c.value
                    }
                    acc += stepVal
                }
                val snap = Snapshot(acc, 1)
                val moved = surrender(snap)
                surrender(moved) { s ->
                    latest = s
                }
                return latest.total + latest.tag
            }
        """.trimIndent()

        val p7Compiled = compileKotl(phase7Code, profile = LoweringProfile.PHASE7_IDIOMATIC)
        verifyStorageAndPlan(p7Compiled.module)
    }

    @Test
    fun userDefinedFunctionsNamedReclaimBorrowSurrenderLowerAsOrdinaryUserFunctions() {
        val code = """
            package app

            fun reclaim(x: Int): Int = x + 100
            fun borrow(a: Int, b: Int): Int = a * 10 + b
            fun surrender(v: Int): Int = v - 1

            fun main(): Int {
                val a = reclaim(5)
                val b = borrow(a, 7)
                return surrender(b)
            }
        """.trimIndent()

        val compiled = compileKotl(code, profile = LoweringProfile.PHASE7_IDIOMATIC)
        val fnNames = compiled.module.functions.map { it.kotlinName }.toSet()
        assertTrue("reclaim" in fnNames, "User function 'reclaim' must be lowered as a regular function")
        assertTrue("borrow" in fnNames, "User function 'borrow' must be lowered as a regular function")
        assertTrue("surrender" in fnNames, "User function 'surrender' must be lowered as a regular function")

        val allStmts = compiled.module.functions.flatMap { fn -> fn.blocks.flatMap { it.statements } }
        assertFalse(allStmts.any { it is IrStmt.EnterReclaimScope }, "User 'reclaim' must not emit EnterReclaimScope")
        assertFalse(allStmts.any { it is IrStmt.ExitReclaimScope }, "User 'reclaim' must not emit ExitReclaimScope")
        assertFalse(allStmts.any { it is IrStmt.BeginBorrow }, "User 'borrow' must not emit BeginBorrow")
        assertFalse(allStmts.any { it is IrStmt.EndBorrow }, "User 'borrow' must not emit EndBorrow")
        assertFalse(allStmts.any { it is IrStmt.SurrenderValue }, "User 'surrender' must not emit SurrenderValue")

        verifyStorageAndPlan(compiled.module)
    }

    @Test
    fun zeroOverheadStoragePlanEquivalenceBetweenInferredAndExplicitPrograms() {
        val inferredCode = """
            package app

            class Accumulator(var sum: Int, var count: Int)
            data class Reading(val sum: Int, val batches: Int)

            var latestReading: Reading = Reading(0, 0)

            fun foldWindow(buf: IntArray, acc: Accumulator) {
                for (i in 0 until buf.size) {
                    acc.sum += buf[i]
                    acc.count += 1
                }
            }

            fun runWindow(buf: IntArray, acc: Accumulator): Int {
                foldWindow(buf, acc)
                return acc.sum
            }

            fun main(): Int {
                var total = 0
                for (iter in 0 until 4) {
                    val buf = IntArray(8)
                    for (i in 0 until buf.size) {
                        buf[i] = iter + i
                    }
                    val acc = Accumulator(0, 0)
                    val stepSum = runWindow(buf, acc)
                    total += stepSum
                }
                val r = Reading(total, 4)
                latestReading = r
                return latestReading.sum
            }
        """.trimIndent()

        val explicitCode = """
            package app

            class Accumulator(var sum: Int, var count: Int)
            data class Reading(val sum: Int, val batches: Int)

            var latestReading: Reading = Reading(0, 0)

            fun foldWindow(buf: IntArray, acc: Accumulator) {
                for (i in 0 until buf.size) {
                    acc.sum += buf[i]
                    acc.count += 1
                }
            }

            fun runWindow(buf: IntArray, acc: Accumulator): Int {
                return borrow(buf) { b ->
                    borrow(acc) { a ->
                        foldWindow(b, a)
                        a.sum
                    }
                }
            }

            fun main(): Int {
                var total = 0
                for (iter in 0 until 4) {
                    val stepSum = reclaim {
                        val buf = IntArray(8)
                        for (i in 0 until buf.size) {
                            buf[i] = iter + i
                        }
                        val acc = Accumulator(0, 0)
                        borrow(buf) { b ->
                            borrow(acc) { a ->
                                runWindow(b, a)
                            }
                        }
                    }
                    total += stepSum
                }
                val r = Reading(total, 4)
                surrender(r) { moved ->
                    latestReading = moved
                }
                return latestReading.sum
            }
        """.trimIndent()

        val inferredIr = compileKotl(inferredCode).module
        val explicitIr = compileKotl(explicitCode).module

        val inferredPlan = verifyStorageAndPlan(inferredIr)
        val explicitPlan = verifyStorageAndPlan(explicitIr)

        assertEquals(inferredPlan.peakStaticBytes, explicitPlan.peakStaticBytes, "Static RAM must be identical")
        assertEquals(inferredPlan.peakScratchBytes, explicitPlan.peakScratchBytes, "Scratch RAM must be identical")
        assertEquals(inferredPlan.maxEstimatedIrFrameBytes, explicitPlan.maxEstimatedIrFrameBytes, "Stack frame estimate must be identical")
        assertEquals(inferredPlan.allocations.size, explicitPlan.allocations.size, "Planned allocation count must be identical")
        assertEquals(
            inferredPlan.regions.map { Triple(it.name, it.kind, it.sizeBytes) },
            explicitPlan.regions.map { Triple(it.name, it.kind, it.sizeBytes) },
            "Planned regions and byte sizes must be identical",
        )
        assertEquals(
            inferredPlan.allocations.map { listOf(it.siteId, it.scope, it.region, it.offsetBytes, it.sizeBytes, it.alignmentBytes, it.reusableSlotGroup) },
            explicitPlan.allocations.map { listOf(it.siteId, it.scope, it.region, it.offsetBytes, it.sizeBytes, it.alignmentBytes, it.reusableSlotGroup) },
            "Per-site StoragePlan layout must be identical",
        )
    }

    @Test
    fun irLevelXmm201RejectsReclaimScopeEscapeIntoDmaGlobalAndReturn() {
        // 1. Source -> IR -> StorageAnalyzer: formatted string inside reclaim passed to PINNED_DMA intrinsic
        val dmaEscapeCode = """
            package app

            fun main() {
                val x = 42
                reclaim {
                    val msg = "v=${'$'}x"
                    dmaSendString(msg)
                }
            }
        """.trimIndent()
        val dmaIr = compileKotl(dmaEscapeCode).module
        val dmaRes = StorageAnalyzer.analyze(dmaIr, contracts = StandardStorageContracts.ALL)
        assertFalse(dmaRes.passed)
        assertTrue(
            dmaRes.diagnostics.any { it.code == StorageDiagnosticCodes.RECLAIM_SCOPE_ESCAPE },
            "Expected KOTL-XMM-201 for reclaim-scoped string passed to DMA, got: ${dmaRes.diagnostics}",
        )

        // 2. Direct IR: EnterReclaimScope -> AllocIntArray -> ExitReclaimScope -> Return(t0)
        val sp = span("ReclaimReturn.kt", 5, 1)
        val returnEscapeModule = IrModule(
            entryFunctionId = "app#main()",
            functions = listOf(
                IrFunction(
                    id = "app#main()",
                    kotlinName = "main",
                    moduleId = "app",
                    packageName = "app",
                    params = emptyList(),
                    returnType = IrType.UNIT,
                    locals = emptyList(),
                    temps = listOf(IrTempDecl(0, IrType.IntArray(4))),
                    arraySlots = emptyList(),
                    blocks = listOf(
                        IrBlock(
                            id = 0,
                            label = "entry",
                            statements = listOf(
                                IrStmt.Call("app#leak()", emptyList(), 0, IrType.IntArray(4), sp),
                            ),
                            terminator = IrTerminator.Return(null, sp),
                        ),
                    ),
                    isEntry = true,
                    span = sp,
                ),
                IrFunction(
                    id = "app#leak()",
                    kotlinName = "leak",
                    moduleId = "app",
                    packageName = "app",
                    params = emptyList(),
                    returnType = IrType.IntArray(4),
                    locals = emptyList(),
                    temps = listOf(IrTempDecl(0, IrType.IntArray(4))),
                    arraySlots = listOf(IrArraySlot(0, 4, sp)),
                    blocks = listOf(
                        IrBlock(
                            id = 0,
                            label = "entry",
                            statements = listOf(
                                IrStmt.EnterReclaimScope(0, sp),
                                IrStmt.AllocIntArray(0, 4, 0, sp),
                                IrStmt.ExitReclaimScope(0, sp),
                            ),
                            terminator = IrTerminator.Return(IrAtom.TempRef(0, IrType.IntArray(4)), sp),
                        ),
                    ),
                    isEntry = false,
                    span = sp,
                    callerSlotReturn = IrCallerSlotReturn.IntArraySlot(0, 4),
                ),
            ),
            globals = emptyList(),
            intrinsics = emptyList(),
            noFloat = true,
            callerSlotFunctionIds = setOf("app#leak()"),
        )
        IrVerifier.verify(returnEscapeModule)
        val retRes = StorageAnalyzer.analyze(returnEscapeModule, callerSlotFunctions = setOf("app#leak()"))
        assertFalse(retRes.passed)
        assertTrue(
            retRes.diagnostics.any { it.code == StorageDiagnosticCodes.RECLAIM_SCOPE_ESCAPE },
            "Expected KOTL-XMM-201 for returning reclaim-scoped array, got: ${retRes.diagnostics}",
        )

        // 3. Direct IR: EnterReclaimScope -> FormatString -> StoreGlobal -> ExitReclaimScope
        val globalEscapeModule = IrModule(
            entryFunctionId = "app#main()",
            functions = listOf(
                IrFunction(
                    id = "app#main()",
                    kotlinName = "main",
                    moduleId = "app",
                    packageName = "app",
                    params = emptyList(),
                    returnType = IrType.UNIT,
                    locals = emptyList(),
                    temps = listOf(IrTempDecl(0, IrType.StrView(8))),
                    arraySlots = emptyList(),
                    byteBufSlots = listOf(IrByteBufSlot(0, 8, sp)),
                    blocks = listOf(
                        IrBlock(
                            id = 0,
                            label = "entry",
                            statements = listOf(
                                IrStmt.EnterReclaimScope(0, sp),
                                IrStmt.FormatString(0, 8, listOf(IrAtom.ConstI32(7)), 0, sp),
                                IrStmt.StoreGlobal("app#g", IrAtom.TempRef(0, IrType.StrView(8)), sp),
                                IrStmt.ExitReclaimScope(0, sp),
                            ),
                            terminator = IrTerminator.Return(null, sp),
                        ),
                    ),
                    isEntry = true,
                    span = sp,
                ),
            ),
            globals = listOf(
                IrGlobal("app#g", "g", "app", "app", IrType.StrView(), isMutable = true, constantInit = null, initFunctionId = null, span = sp),
            ),
            intrinsics = emptyList(),
            noFloat = true,
        )
        IrVerifier.verify(globalEscapeModule)
        val globRes = StorageAnalyzer.analyze(globalEscapeModule)
        assertFalse(globRes.passed)
        assertTrue(
            globRes.diagnostics.any { it.code == StorageDiagnosticCodes.RECLAIM_SCOPE_ESCAPE },
            "Expected KOTL-XMM-201 for storing reclaim-scoped buffer into global, got: ${globRes.diagnostics}",
        )
    }

    @Test
    fun irLevelXmm202Xmm203Xmm204RejectBorrowEscapeAndSurrenderOrInvalidationWhileBorrowed() {
        val sp = span("BorrowChecks.kt", 10, 1)

        // 1. KOTL-XMM-202: storing actively borrowed StrView into global
        val borrowEscapeMod = IrModule(
            entryFunctionId = "app#main()",
            functions = listOf(
                IrFunction(
                    id = "app#main()",
                    kotlinName = "main",
                    moduleId = "app",
                    packageName = "app",
                    params = emptyList(),
                    returnType = IrType.UNIT,
                    locals = emptyList(),
                    temps = emptyList(),
                    arraySlots = emptyList(),
                    blocks = listOf(
                        IrBlock(
                            id = 0,
                            label = "entry",
                            statements = listOf(
                                IrStmt.Call("app#helper(String)", listOf(IrAtom.ConstStr(0, 2)), null, IrType.UNIT, sp),
                            ),
                            terminator = IrTerminator.Return(null, sp),
                        ),
                    ),
                    isEntry = true,
                    span = sp,
                ),
                IrFunction(
                    id = "app#helper(String)",
                    kotlinName = "helper",
                    moduleId = "app",
                    packageName = "app",
                    params = listOf(IrParam(0, "msg", "msg", IrType.StrView(16), sp)),
                    returnType = IrType.UNIT,
                    locals = emptyList(),
                    temps = emptyList(),
                    arraySlots = emptyList(),
                    blocks = listOf(
                        IrBlock(
                            id = 0,
                            label = "entry",
                            statements = listOf(
                                IrStmt.BeginBorrow(0, IrAtom.ParamRef(0, "msg", IrType.StrView(16)), sp),
                                IrStmt.StoreGlobal("app#saved", IrAtom.ParamRef(0, "msg", IrType.StrView(16)), sp),
                                IrStmt.EndBorrow(0, sp),
                            ),
                            terminator = IrTerminator.Return(null, sp),
                        ),
                    ),
                    isEntry = false,
                    span = sp,
                ),
            ),
            globals = listOf(
                IrGlobal("app#saved", "saved", "app", "app", IrType.StrView(), isMutable = true, constantInit = null, initFunctionId = null, span = sp),
            ),
            intrinsics = emptyList(),
            noFloat = true,
            stringLiterals = listOf(IrStringLiteral(0, listOf('h'.code.toByte(), 'i'.code.toByte()), "hi")),
        )
        IrVerifier.verify(borrowEscapeMod)
        val escRes = StorageAnalyzer.analyze(borrowEscapeMod)
        assertFalse(escRes.passed)
        assertTrue(
            escRes.diagnostics.any { it.code == StorageDiagnosticCodes.BORROW_SCOPE_ESCAPE },
            "Expected KOTL-XMM-202 for escaping active borrow to global, got: ${escRes.diagnostics}",
        )

        // 2. KOTL-XMM-203: passing actively borrowed reference to SurrenderValue
        val borrowSurrenderMod = IrModule(
            entryFunctionId = "app#main()",
            functions = listOf(
                IrFunction(
                    id = "app#main()",
                    kotlinName = "main",
                    moduleId = "app",
                    packageName = "app",
                    params = emptyList(),
                    returnType = IrType.UNIT,
                    locals = emptyList(),
                    temps = emptyList(),
                    arraySlots = emptyList(),
                    blocks = listOf(
                        IrBlock(
                            id = 0,
                            label = "entry",
                            statements = listOf(
                                IrStmt.Call("app#helper(String)", listOf(IrAtom.ConstStr(0, 2)), null, IrType.UNIT, sp),
                            ),
                            terminator = IrTerminator.Return(null, sp),
                        ),
                    ),
                    isEntry = true,
                    span = sp,
                ),
                IrFunction(
                    id = "app#helper(String)",
                    kotlinName = "helper",
                    moduleId = "app",
                    packageName = "app",
                    params = listOf(IrParam(0, "msg", "msg", IrType.StrView(16), sp)),
                    returnType = IrType.UNIT,
                    locals = emptyList(),
                    temps = emptyList(),
                    arraySlots = emptyList(),
                    blocks = listOf(
                        IrBlock(
                            id = 0,
                            label = "entry",
                            statements = listOf(
                                IrStmt.BeginBorrow(0, IrAtom.ParamRef(0, "msg", IrType.StrView(16)), sp),
                                IrStmt.SurrenderValue(IrAtom.ParamRef(0, "msg", IrType.StrView(16)), sp),
                                IrStmt.EndBorrow(0, sp),
                            ),
                            terminator = IrTerminator.Return(null, sp),
                        ),
                    ),
                    isEntry = false,
                    span = sp,
                ),
            ),
            globals = emptyList(),
            intrinsics = emptyList(),
            noFloat = true,
            stringLiterals = listOf(IrStringLiteral(0, listOf('h'.code.toByte(), 'i'.code.toByte()), "hi")),
        )
        IrVerifier.verify(borrowSurrenderMod)
        val surRes = StorageAnalyzer.analyze(borrowSurrenderMod)
        assertFalse(surRes.passed)
        assertTrue(
            surRes.diagnostics.any { it.code == StorageDiagnosticCodes.SURRENDER_OF_BORROWED },
            "Expected KOTL-XMM-203 for surrendering actively borrowed value, got: ${surRes.diagnostics}",
        )

        // 3. KOTL-XMM-204: loop back-edge reallocating/invalidating a storage slot while an active borrow remains open
        val borrowInvalidationMod = IrModule(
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
                            statements = listOf(
                                IrStmt.Call("app#helper(Boolean)", listOf(IrAtom.ConstBool(true)), 0, IrType.I32, sp),
                            ),
                            terminator = IrTerminator.Return(IrAtom.TempRef(0, IrType.I32), sp),
                        ),
                    ),
                    isEntry = true,
                    span = sp,
                ),
                IrFunction(
                    id = "app#helper(Boolean)",
                    kotlinName = "helper",
                    moduleId = "app",
                    packageName = "app",
                    params = listOf(IrParam(0, "cond", "cond", IrType.BOOL, sp)),
                    returnType = IrType.I32,
                    locals = emptyList(),
                    temps = listOf(IrTempDecl(0, IrType.IntArray(4))),
                    arraySlots = listOf(IrArraySlot(0, 4, sp)),
                    blocks = listOf(
                        IrBlock(
                            id = 0,
                            label = "entry",
                            statements = emptyList(),
                            terminator = IrTerminator.Goto(1, sp),
                        ),
                        IrBlock(
                            id = 1,
                            label = "loop",
                            statements = listOf(
                                IrStmt.AllocIntArray(0, 4, 0, sp),
                                IrStmt.BeginBorrow(0, IrAtom.TempRef(0, IrType.IntArray(4)), sp),
                            ),
                            terminator = IrTerminator.Branch(IrAtom.ParamRef(0, "cond", IrType.BOOL), 1, 2, sp),
                        ),
                        IrBlock(
                            id = 2,
                            label = "exit",
                            statements = listOf(
                                IrStmt.EndBorrow(0, sp),
                            ),
                            terminator = IrTerminator.Return(IrAtom.ConstI32(0), sp),
                        ),
                    ),
                    isEntry = false,
                    span = sp,
                ),
            ),
            globals = emptyList(),
            intrinsics = emptyList(),
            noFloat = true,
        )
        IrVerifier.verify(borrowInvalidationMod)
        val invRes = StorageAnalyzer.analyze(borrowInvalidationMod)
        assertFalse(invRes.passed)
        assertTrue(
            invRes.diagnostics.any { it.code == StorageDiagnosticCodes.INVALIDATION_OF_BORROWED },
            "Expected KOTL-XMM-204 for invalidating actively borrowed slot, got: ${invRes.diagnostics}",
        )
    }

    @Test
    fun compilerFlagsAndBudgetPolicyEnforceXmm101Xmm102Xmm103AndPassWhenExplicit() {
        val flaggedConfig = LoweringConfig().withCompilerFlags(
            listOf(
                MemoryExplicitnessPolicy.FLAG_REQUIRE_EXPLICIT_RECLAIM,
                MemoryExplicitnessPolicy.FLAG_REQUIRE_EXPLICIT_BORROW,
                MemoryExplicitnessPolicy.FLAG_REQUIRE_EXPLICIT_SURRENDER,
            ),
        )
        assertEquals(MemoryExplicitnessPolicy.STRICT_ALL, flaggedConfig.memoryExplicitness)

        // Budget fingerprint must incorporate memoryExplicitness
        val defaultBudgets = StorageBudgetConfig()
        val strictBudgets = StorageBudgetConfig(memoryExplicitness = MemoryExplicitnessPolicy.STRICT_ALL)
        assertNotEquals(
            StorageFingerprints.budgetFingerprint(defaultBudgets),
            StorageFingerprints.budgetFingerprint(strictBudgets),
        )

        val inferredCode = """
            package app

            data class Reading(val total: Int, val count: Int)
            var latest: Reading = Reading(0, 0)

            fun sumBuf(buf: IntArray): Int {
                var acc = 0
                for (i in 0 until buf.size) {
                    acc += buf[i]
                }
                return acc
            }

            fun forwardSum(shared: IntArray): Int {
                return sumBuf(shared)
            }

            fun main(): Int {
                var acc = 0
                for (step in 0 until 3) {
                    val tmp = IntArray(4)
                    for (i in 0 until tmp.size) tmp[i] = step + i
                    acc += forwardSum(tmp)
                }
                val r = Reading(acc, 3)
                latest = r
                return latest.total
            }
        """.trimIndent()

        val explicitCode = """
            package app

            data class Reading(val total: Int, val count: Int)
            var latest: Reading = Reading(0, 0)

            fun sumBuf(buf: IntArray): Int {
                var acc = 0
                for (i in 0 until buf.size) {
                    acc += buf[i]
                }
                return acc
            }

            fun forwardSum(shared: IntArray): Int {
                return borrow(shared) { b -> sumBuf(b) }
            }

            fun main(): Int {
                var acc = 0
                for (step in 0 until 3) {
                    val v = reclaim {
                        val tmp = IntArray(4)
                        for (i in 0 until tmp.size) tmp[i] = step + i
                        borrow(tmp) { b -> forwardSum(b) }
                    }
                    acc += v
                }
                val r = Reading(acc, 3)
                latest = surrender(r)
                return latest.total
            }
        """.trimIndent()

        val inferredIr = compileKotl(inferredCode).module
        val explicitIr = compileKotl(explicitCode).module

        // Default policy allows inferred program cleanly
        val defaultInferredPlan = verifyStorageAndPlan(inferredIr, defaultBudgets)

        // Independent StoragePlanValidator rejects validating an inferred plan under STRICT_ALL!
        val forgedStrictVal = StoragePlanValidator.validate(inferredIr, defaultInferredPlan, strictBudgets)
        assertFalse(forgedStrictVal.passed)
        assertTrue(
            forgedStrictVal.diagnostics.any { it.code == StorageDiagnosticCodes.EXPLICIT_RECLAIM_REQUIRED },
            "Independent StoragePlanValidator must enforce KOTL-XMM-102 under STRICT_ALL: ${forgedStrictVal.diagnostics}",
        )

        // Independent per-flag checks on inferred program
        val reclaimOnly = StorageAnalyzer.analyze(
            inferredIr,
            budgets = StorageBudgetConfig(
                memoryExplicitness = MemoryExplicitnessPolicy.fromCompilerFlags(
                    listOf(MemoryExplicitnessPolicy.FLAG_REQUIRE_EXPLICIT_RECLAIM),
                ),
            ),
        )
        assertFalse(reclaimOnly.passed)
        assertTrue(reclaimOnly.diagnostics.any { it.code == StorageDiagnosticCodes.EXPLICIT_RECLAIM_REQUIRED })

        val borrowOnly = StorageAnalyzer.analyze(
            inferredIr,
            budgets = StorageBudgetConfig(
                memoryExplicitness = MemoryExplicitnessPolicy.fromCompilerFlags(
                    listOf(MemoryExplicitnessPolicy.FLAG_REQUIRE_EXPLICIT_BORROW),
                ),
            ),
        )
        assertFalse(borrowOnly.passed)
        assertTrue(borrowOnly.diagnostics.any { it.code == StorageDiagnosticCodes.EXPLICIT_BORROW_REQUIRED })

        val surrenderOnly = StorageAnalyzer.analyze(
            inferredIr,
            budgets = StorageBudgetConfig(
                memoryExplicitness = MemoryExplicitnessPolicy.fromCompilerFlags(
                    listOf(MemoryExplicitnessPolicy.FLAG_REQUIRE_EXPLICIT_SURRENDER),
                ),
            ),
        )
        assertFalse(surrenderOnly.passed)
        assertTrue(surrenderOnly.diagnostics.any { it.code == StorageDiagnosticCodes.EXPLICIT_SURRENDER_REQUIRED })

        // Combined -Xkotl-require-explicit-memory rejects inferred with all three codes (101, 102, 103)
        val combinedFlags = listOf(MemoryExplicitnessPolicy.FLAG_REQUIRE_EXPLICIT_MEMORY)
        val strictInferred = StorageAnalyzer.analyze(
            inferredIr,
            budgets = StorageBudgetConfig(compilerFlags = combinedFlags),
            compilerFlags = combinedFlags,
        )
        assertFalse(strictInferred.passed)
        val codes = strictInferred.diagnostics.map { it.code }.toSet()
        assertTrue(StorageDiagnosticCodes.EXPLICIT_SURRENDER_REQUIRED in codes, "Expected KOTL-XMM-101 in $codes")
        assertTrue(StorageDiagnosticCodes.EXPLICIT_RECLAIM_REQUIRED in codes, "Expected KOTL-XMM-102 in $codes")
        assertTrue(StorageDiagnosticCodes.EXPLICIT_BORROW_REQUIRED in codes, "Expected KOTL-XMM-103 in $codes")

        // Explicit variant PASSES both StorageAnalyzer and independent StoragePlanValidator under STRICT_ALL!
        verifyStorageAndPlan(explicitIr, strictBudgets)
        verifyStorageAndPlan(
            explicitIr,
            budgets = StorageBudgetConfig(compilerFlags = combinedFlags),
            compilerFlags = combinedFlags,
        )
    }

    @Test
    fun irLevelXmm202RejectsBorrowEscapeThroughLocalAndPostEndBorrowUseWhileAllowingOwnerAfterEndBorrow() {
        // Regression test for C8-compiler: borrow origins propagate through StoreLocal/EvalTemp/AssignTemp/FieldSet/AllocStruct
        // and reject both escaping into outer locals and reading borrow-derived bindings after EndBorrow.
        val sp = span("BorrowLocalEscape.kt", 12, 1)
        val boxStructId = "app#Box"
        val boxType = IrType.StructRef(boxStructId)
        val boxDef = IrStructDef(
            id = boxStructId,
            kotlinName = "Box",
            fqn = "app.Box",
            moduleId = "app",
            isData = false,
            hasMutableFields = true,
            fields = listOf(IrStructField(0, "v", "v", IrType.I32, isMutable = true, span = sp)),
            span = sp,
        )

        // 1. Escape into pre-existing outer local `leaked = b` + post-EndBorrow read of `leaked` -> KOTL-XMM-202!
        val outerEscapeMod = IrModule(
            entryFunctionId = "app#main()",
            functions = listOf(
                IrFunction(
                    id = "app#main()",
                    kotlinName = "main",
                    moduleId = "app",
                    packageName = "app",
                    params = emptyList(),
                    returnType = IrType.I32,
                    locals = listOf(
                        IrLocal(0, "box", "box", boxType, isMutable = false, span = sp),
                        IrLocal(1, "leaked", "leaked", boxType, isMutable = true, span = sp),
                    ),
                    temps = listOf(
                        IrTempDecl(0, boxType),
                        IrTempDecl(1, boxType),
                        IrTempDecl(2, IrType.I32),
                    ),
                    arraySlots = emptyList(),
                    structSlots = listOf(
                        IrStructSlot(0, boxStructId, sp),
                        IrStructSlot(1, boxStructId, sp),
                    ),
                    blocks = listOf(
                        IrBlock(
                            id = 0,
                            label = "entry",
                            statements = listOf(
                                IrStmt.AllocStruct(0, boxStructId, listOf(IrAtom.ConstI32(1)), 0, sp),
                                IrStmt.StoreLocal(0, IrAtom.TempRef(0, boxType), sp),
                                IrStmt.AllocStruct(1, boxStructId, listOf(IrAtom.ConstI32(0)), 1, sp),
                                IrStmt.StoreLocal(1, IrAtom.TempRef(1, boxType), sp),
                                IrStmt.BeginBorrow(0, IrAtom.LocalRef(0, "box", boxType), sp),
                                IrStmt.StoreLocal(1, IrAtom.LocalRef(0, "box", boxType), sp),
                                IrStmt.EndBorrow(0, sp),
                                IrStmt.EvalTemp(2, IrType.I32, IrExpr.FieldGet(IrAtom.LocalRef(1, "leaked", boxType), boxStructId, 0, IrType.I32, sp), sp),
                            ),
                            terminator = IrTerminator.Return(IrAtom.TempRef(2, IrType.I32), sp),
                        ),
                    ),
                    isEntry = true,
                    span = sp,
                ),
            ),
            globals = emptyList(),
            intrinsics = emptyList(),
            noFloat = true,
            structs = listOf(boxDef),
        )
        IrVerifier.verify(outerEscapeMod)
        val escRes = StorageAnalyzer.analyze(outerEscapeMod)
        assertFalse(escRes.passed, "Expected borrow escape via outer local to fail")
        assertTrue(
            escRes.diagnostics.any { it.code == StorageDiagnosticCodes.BORROW_SCOPE_ESCAPE },
            "Expected KOTL-XMM-202 for borrow escape through local, got: ${escRes.diagnostics}",
        )

        // 2. Borrow-local alias read AFTER EndBorrow -> KOTL-XMM-202!
        val postEndUseMod = IrModule(
            entryFunctionId = "app#main()",
            functions = listOf(
                IrFunction(
                    id = "app#main()",
                    kotlinName = "main",
                    moduleId = "app",
                    packageName = "app",
                    params = emptyList(),
                    returnType = IrType.I32,
                    locals = listOf(
                        IrLocal(0, "box", "box", boxType, isMutable = false, span = sp),
                        IrLocal(1, "alias", "alias", boxType, isMutable = false, span = sp),
                    ),
                    temps = listOf(
                        IrTempDecl(0, boxType),
                        IrTempDecl(1, IrType.I32),
                    ),
                    arraySlots = emptyList(),
                    structSlots = listOf(IrStructSlot(0, boxStructId, sp)),
                    blocks = listOf(
                        IrBlock(
                            id = 0,
                            label = "entry",
                            statements = listOf(
                                IrStmt.AllocStruct(0, boxStructId, listOf(IrAtom.ConstI32(42)), 0, sp),
                                IrStmt.StoreLocal(0, IrAtom.TempRef(0, boxType), sp),
                                IrStmt.BeginBorrow(0, IrAtom.LocalRef(0, "box", boxType), sp),
                                IrStmt.StoreLocal(1, IrAtom.LocalRef(0, "box", boxType), sp),
                                IrStmt.EndBorrow(0, sp),
                                IrStmt.EvalTemp(1, IrType.I32, IrExpr.FieldGet(IrAtom.LocalRef(1, "alias", boxType), boxStructId, 0, IrType.I32, sp), sp),
                            ),
                            terminator = IrTerminator.Return(IrAtom.TempRef(1, IrType.I32), sp),
                        ),
                    ),
                    isEntry = true,
                    span = sp,
                ),
            ),
            globals = emptyList(),
            intrinsics = emptyList(),
            noFloat = true,
            structs = listOf(boxDef),
        )
        IrVerifier.verify(postEndUseMod)
        val postEndRes = StorageAnalyzer.analyze(postEndUseMod)
        assertFalse(postEndRes.passed, "Expected post-EndBorrow read of borrow-scoped alias to fail")
        assertTrue(
            postEndRes.diagnostics.any { it.code == StorageDiagnosticCodes.BORROW_SCOPE_ESCAPE },
            "Expected KOTL-XMM-202 for post-EndBorrow read, got: ${postEndRes.diagnostics}",
        )

        // 3. Control: reading the ORIGINAL owner `box` after EndBorrow MUST pass cleanly!
        val validOwnerMod = IrModule(
            entryFunctionId = "app#main()",
            functions = listOf(
                IrFunction(
                    id = "app#main()",
                    kotlinName = "main",
                    moduleId = "app",
                    packageName = "app",
                    params = emptyList(),
                    returnType = IrType.I32,
                    locals = listOf(IrLocal(0, "box", "box", boxType, isMutable = false, span = sp)),
                    temps = listOf(IrTempDecl(0, boxType), IrTempDecl(1, IrType.I32)),
                    arraySlots = emptyList(),
                    structSlots = listOf(IrStructSlot(0, boxStructId, sp)),
                    blocks = listOf(
                        IrBlock(
                            id = 0,
                            label = "entry",
                            statements = listOf(
                                IrStmt.AllocStruct(0, boxStructId, listOf(IrAtom.ConstI32(42)), 0, sp),
                                IrStmt.StoreLocal(0, IrAtom.TempRef(0, boxType), sp),
                                IrStmt.BeginBorrow(0, IrAtom.LocalRef(0, "box", boxType), sp),
                                IrStmt.EndBorrow(0, sp),
                                IrStmt.EvalTemp(1, IrType.I32, IrExpr.FieldGet(IrAtom.LocalRef(0, "box", boxType), boxStructId, 0, IrType.I32, sp), sp),
                            ),
                            terminator = IrTerminator.Return(IrAtom.TempRef(1, IrType.I32), sp),
                        ),
                    ),
                    isEntry = true,
                    span = sp,
                ),
            ),
            globals = emptyList(),
            intrinsics = emptyList(),
            noFloat = true,
            structs = listOf(boxDef),
        )
        IrVerifier.verify(validOwnerMod)
        verifyStorageAndPlan(validOwnerMod)
    }

    @Test
    fun irLevelC10EnforcesCallerSlotReclaimEscapeXmm206Xmm207AndAllowsIndependentReclaimReturn() {
        val sp = span("C10Checks.kt", 15, 1)
        val arrType = IrType.IntArray(4)

        // 1a. Non-scalar Call (StructVal) stored into global inside reclaim -> KOTL-XMM-201!
        val msgStructId = "app#Msg"
        val msgValType = IrType.StructVal(msgStructId)
        val msgDef = IrStructDef(
            id = msgStructId,
            kotlinName = "Msg",
            fqn = "app.Msg",
            moduleId = "app",
            isData = true,
            hasMutableFields = false,
            fields = listOf(IrStructField(0, "code", "code", IrType.I32, isMutable = false, span = sp)),
            span = sp,
        )
        val globalCallEscapeMod = IrModule(
            entryFunctionId = "app#main()",
            functions = listOf(
                IrFunction(
                    id = "app#main()",
                    kotlinName = "main",
                    moduleId = "app",
                    packageName = "app",
                    params = emptyList(),
                    returnType = IrType.UNIT,
                    locals = emptyList(),
                    temps = listOf(IrTempDecl(0, msgValType)),
                    arraySlots = emptyList(),
                    blocks = listOf(
                        IrBlock(
                            id = 0,
                            label = "entry",
                            statements = listOf(
                                IrStmt.EnterReclaimScope(0, sp),
                                IrStmt.Call("app#receiveMsg()", emptyList(), 0, msgValType, sp),
                                IrStmt.StoreGlobal("app#retained", IrAtom.TempRef(0, msgValType), sp),
                                IrStmt.ExitReclaimScope(0, sp),
                            ),
                            terminator = IrTerminator.Return(null, sp),
                        ),
                    ),
                    isEntry = true,
                    span = sp,
                ),
                IrFunction(
                    id = "app#receiveMsg()",
                    kotlinName = "receiveMsg",
                    moduleId = "app",
                    packageName = "app",
                    params = emptyList(),
                    returnType = msgValType,
                    locals = emptyList(),
                    temps = listOf(IrTempDecl(0, msgValType)),
                    arraySlots = emptyList(),
                    blocks = listOf(
                        IrBlock(
                            id = 0,
                            label = "entry",
                            statements = listOf(
                                IrStmt.EvalTemp(0, msgValType, IrExpr.ConstructStructVal(msgStructId, listOf(IrAtom.ConstI32(9)), sp), sp),
                            ),
                            terminator = IrTerminator.Return(IrAtom.TempRef(0, msgValType), sp),
                        ),
                    ),
                    isEntry = false,
                    span = sp,
                ),
            ),
            globals = listOf(
                IrGlobal("app#retained", "retained", "app", "app", msgValType, isMutable = true, constantInit = null, initFunctionId = null, span = sp),
            ),
            intrinsics = emptyList(),
            noFloat = true,
            structs = listOf(msgDef),
        )
        IrVerifier.verify(globalCallEscapeMod)
        val globCallRes = StorageAnalyzer.analyze(globalCallEscapeMod)
        assertFalse(globCallRes.passed, "Expected non-scalar Call return stored to global inside reclaim to fail")
        assertTrue(
            globCallRes.diagnostics.any { it.code == StorageDiagnosticCodes.RECLAIM_SCOPE_ESCAPE },
            "Expected KOTL-XMM-201 for non-scalar Call escape into global inside reclaim, got: ${globCallRes.diagnostics}",
        )

        // 1b. CALLER_SLOT IntArray Call saved inside reclaim and read after ExitReclaimScope -> KOTL-XMM-201!
        val callerSlotEscapeMod = IrModule(
            entryFunctionId = "app#main()",
            functions = listOf(
                IrFunction(
                    id = "app#main()",
                    kotlinName = "main",
                    moduleId = "app",
                    packageName = "app",
                    params = emptyList(),
                    returnType = IrType.I32,
                    locals = listOf(IrLocal(0, "saved", "saved", arrType, isMutable = false, span = sp)),
                    temps = listOf(IrTempDecl(0, arrType), IrTempDecl(1, IrType.I32)),
                    arraySlots = emptyList(),
                    blocks = listOf(
                        IrBlock(
                            id = 0,
                            label = "entry",
                            statements = listOf(
                                IrStmt.EnterReclaimScope(0, sp),
                                IrStmt.Call("app#receive()", emptyList(), 0, arrType, sp),
                                IrStmt.StoreLocal(0, IrAtom.TempRef(0, arrType), sp),
                                IrStmt.ExitReclaimScope(0, sp),
                                IrStmt.EvalTemp(1, IrType.I32, IrExpr.ArrayGet(IrAtom.LocalRef(0, "saved", arrType), IrAtom.ConstI32(0), sp), sp),
                            ),
                            terminator = IrTerminator.Return(IrAtom.TempRef(1, IrType.I32), sp),
                        ),
                    ),
                    isEntry = true,
                    span = sp,
                ),
                IrFunction(
                    id = "app#receive()",
                    kotlinName = "receive",
                    moduleId = "app",
                    packageName = "app",
                    params = emptyList(),
                    returnType = arrType,
                    locals = emptyList(),
                    temps = listOf(IrTempDecl(0, arrType)),
                    arraySlots = listOf(IrArraySlot(0, 4, sp)),
                    blocks = listOf(
                        IrBlock(
                            id = 0,
                            label = "entry",
                            statements = listOf(IrStmt.AllocIntArray(0, 4, 0, sp)),
                            terminator = IrTerminator.Return(IrAtom.TempRef(0, arrType), sp),
                        ),
                    ),
                    isEntry = false,
                    span = sp,
                    callerSlotReturn = IrCallerSlotReturn.IntArraySlot(0, 4),
                ),
            ),
            globals = emptyList(),
            intrinsics = emptyList(),
            noFloat = true,
            callerSlotFunctionIds = setOf("app#receive()"),
        )
        IrVerifier.verify(callerSlotEscapeMod)
        val callSlotRes = StorageAnalyzer.analyze(callerSlotEscapeMod, callerSlotFunctions = setOf("app#receive()"))
        assertFalse(callSlotRes.passed, "Expected CALLER_SLOT return escaping reclaim to fail")
        assertTrue(
            callSlotRes.diagnostics.any { it.code == StorageDiagnosticCodes.RECLAIM_SCOPE_ESCAPE },
            "Expected KOTL-XMM-201 for CALLER_SLOT escape past ExitReclaimScope, got: ${callSlotRes.diagnostics}",
        )

        // 2. KOTL-XMM-206: use-after-surrender and double-surrender rejected!
        val useAfterSurrenderMod = IrModule(
            entryFunctionId = "app#main()",
            functions = listOf(
                IrFunction(
                    id = "app#main()",
                    kotlinName = "main",
                    moduleId = "app",
                    packageName = "app",
                    params = emptyList(),
                    returnType = IrType.I32,
                    locals = listOf(
                        IrLocal(0, "owned", "owned", arrType, isMutable = false, span = sp),
                        IrLocal(1, "moved", "moved", arrType, isMutable = false, span = sp),
                    ),
                    temps = listOf(
                        IrTempDecl(0, arrType),
                        IrTempDecl(1, arrType),
                        IrTempDecl(2, IrType.I32),
                    ),
                    arraySlots = listOf(IrArraySlot(0, 4, sp)),
                    blocks = listOf(
                        IrBlock(
                            id = 0,
                            label = "entry",
                            statements = listOf(
                                IrStmt.AllocIntArray(0, 4, 0, sp),
                                IrStmt.StoreLocal(0, IrAtom.TempRef(0, arrType), sp),
                                IrStmt.SurrenderValue(IrAtom.LocalRef(0, "owned", arrType), sp),
                                IrStmt.AssignTemp(1, arrType, IrAtom.LocalRef(0, "owned", arrType), sp),
                                IrStmt.StoreLocal(1, IrAtom.TempRef(1, arrType), sp),
                                IrStmt.EvalTemp(2, IrType.I32, IrExpr.ArrayGet(IrAtom.LocalRef(0, "owned", arrType), IrAtom.ConstI32(0), sp), sp),
                            ),
                            terminator = IrTerminator.Return(IrAtom.TempRef(2, IrType.I32), sp),
                        ),
                    ),
                    isEntry = true,
                    span = sp,
                ),
            ),
            globals = emptyList(),
            intrinsics = emptyList(),
            noFloat = true,
        )
        IrVerifier.verify(useAfterSurrenderMod)
        val uasRes = StorageAnalyzer.analyze(useAfterSurrenderMod)
        assertFalse(uasRes.passed, "Expected use-after-surrender to fail")
        assertTrue(
            uasRes.diagnostics.any { it.code == StorageDiagnosticCodes.USE_AFTER_SURRENDER },
            "Expected KOTL-XMM-206 for use-after-surrender, got: ${uasRes.diagnostics}",
        )

        // 3. KOTL-XMM-207: surviving alias pointing to surrendered storage read after surrender -> rejected!
        val liveAliasMod = IrModule(
            entryFunctionId = "app#main()",
            functions = listOf(
                IrFunction(
                    id = "app#main()",
                    kotlinName = "main",
                    moduleId = "app",
                    packageName = "app",
                    params = emptyList(),
                    returnType = IrType.I32,
                    locals = listOf(
                        IrLocal(0, "owned", "owned", arrType, isMutable = false, span = sp),
                        IrLocal(1, "alias", "alias", arrType, isMutable = false, span = sp),
                        IrLocal(2, "moved", "moved", arrType, isMutable = false, span = sp),
                    ),
                    temps = listOf(
                        IrTempDecl(0, arrType),
                        IrTempDecl(1, arrType),
                        IrTempDecl(2, IrType.I32),
                    ),
                    arraySlots = listOf(IrArraySlot(0, 4, sp)),
                    blocks = listOf(
                        IrBlock(
                            id = 0,
                            label = "entry",
                            statements = listOf(
                                IrStmt.AllocIntArray(0, 4, 0, sp),
                                IrStmt.StoreLocal(0, IrAtom.TempRef(0, arrType), sp),
                                IrStmt.StoreLocal(1, IrAtom.LocalRef(0, "owned", arrType), sp),
                                IrStmt.SurrenderValue(IrAtom.LocalRef(0, "owned", arrType), sp),
                                IrStmt.AssignTemp(1, arrType, IrAtom.LocalRef(0, "owned", arrType), sp),
                                IrStmt.StoreLocal(2, IrAtom.TempRef(1, arrType), sp),
                                IrStmt.EvalTemp(2, IrType.I32, IrExpr.ArrayGet(IrAtom.LocalRef(1, "alias", arrType), IrAtom.ConstI32(0), sp), sp),
                            ),
                            terminator = IrTerminator.Return(IrAtom.TempRef(2, IrType.I32), sp),
                        ),
                    ),
                    isEntry = true,
                    span = sp,
                ),
            ),
            globals = emptyList(),
            intrinsics = emptyList(),
            noFloat = true,
        )
        IrVerifier.verify(liveAliasMod)
        val aliasRes = StorageAnalyzer.analyze(liveAliasMod)
        assertFalse(aliasRes.passed, "Expected live alias read after surrender to fail")
        assertTrue(
            aliasRes.diagnostics.any { it.code == StorageDiagnosticCodes.SURRENDER_WITH_LIVE_ALIAS },
            "Expected KOTL-XMM-207 for live alias read after surrender, got: ${aliasRes.diagnostics}",
        )

        // 4. Direct independent return `val c = reclaim { IntArray(4) }` and
        //    `val c2 = reclaim { val j = parseJson(); parseIndependentConfig(j) }` MUST pass end-to-end!
        val independentReturnCode = """
            package app

            fun parseJson(): IntArray {
                val raw = IntArray(4)
                raw[0] = 11
                return raw
            }

            fun parseIndependentConfig(j: IntArray): IntArray {
                val cfg = IntArray(2)
                cfg[0] = j[0] + 1
                return cfg
            }

            fun main(): Int {
                val c1 = reclaim { IntArray(4) }
                c1[0] = 5
                val c2 = reclaim {
                    val j = parseJson()
                    parseIndependentConfig(j)
                }
                return c1[0] + c2[0]
            }
        """.trimIndent()
        val compiledIndependent = compileKotl(independentReturnCode)
        val indAnalysis = StorageAnalyzer.analyze(
            module = compiledIndependent.module,
            contracts = StandardStorageContracts.ALL,
            callerSlotFunctions = compiledIndependent.module.callerSlotFunctionIds,
        )
        assertTrue(
            indAnalysis.passed,
            "Independent direct return from reclaim { } must pass StorageAnalyzer: ${indAnalysis.diagnostics}",
        )
        val indPlan = assertNotNull(indAnalysis.plan)
        val indVal = StoragePlanValidator.validate(
            module = compiledIndependent.module,
            plan = indPlan,
            contracts = StandardStorageContracts.ALL,
            callerSlotFunctions = compiledIndependent.module.callerSlotFunctionIds,
        )
        assertTrue(
            indVal.passed,
            "Independent direct return from reclaim { } must pass StoragePlanValidator: ${indVal.diagnostics}",
        )
    }
}
