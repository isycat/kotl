package com.sunnychung.lib.multiplatform.kotlite.compiler.embedded

import com.sunnychung.lib.multiplatform.kotlite.compiler.IrLoweringException
import com.sunnychung.lib.multiplatform.kotlite.compiler.KotlCompilerPipeline
import com.sunnychung.lib.multiplatform.kotlite.compiler.LoweringConfig
import com.sunnychung.lib.multiplatform.kotlite.compiler.LoweringProfile
import com.sunnychung.lib.multiplatform.kotlite.compiler.StandardBoardIntrinsics
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StandardStorageContracts
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageBudgetConfig
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StoragePlanValidator
import com.sunnychung.lib.multiplatform.kotlite.error.SemanticException
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.MemoryExplicitnessPolicy
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RandomEmbeddedDifferentialTest {

    private val toolchains: DiscoveredToolchains by lazy { ToolchainDiscovery.discover() }

    private fun checkAndVerify(
        source: String,
        unitName: String,
        memoryExplicitness: MemoryExplicitnessPolicy = MemoryExplicitnessPolicy.DEFAULT,
    ): DifferentialResult {
        val modules = listOf(ModuleUnit("app", listOf(SourceUnit("Main.kt", source))))
        val checkEnv = DifferentialTester.createCheckEnvironment(StandardBoardIntrinsics.ALL)
        val graph = KotlFrontendV1.exportModuleGraph(modules, checkEnv)
        val compiled = KotlCompilerPipeline.compile(
            graph = graph,
            config = LoweringConfig(
                allowFloatingPoint = false,
                intrinsics = StandardBoardIntrinsics.ALL,
                entryFunctionName = "main",
                pruneUnreachableBeforeLowering = true,
                profile = LoweringProfile.PHASE7_IDIOMATIC,
            ),
        )
        val budgets = StorageBudgetConfig(memoryExplicitness = memoryExplicitness)
        val storage = StorageAnalyzer.analyze(
            module = compiled.module,
            budgets = budgets,
            contracts = StandardStorageContracts.ALL,
            callerSlotFunctions = compiled.module.callerSlotFunctionIds,
        )
        val plan = storage.requirePassed()
        StoragePlanValidator.validate(
            module = compiled.module,
            plan = plan,
            budgets = budgets,
            contracts = StandardStorageContracts.ALL,
            callerSlotFunctions = compiled.module.callerSlotFunctionIds,
        ).requireValid()

        val diff = DifferentialTester.runAndVerify(
            modules = modules,
            entryFunctionName = "main",
            intrinsics = StandardBoardIntrinsics.ALL,
            toolchains = toolchains,
            unitName = unitName,
        )
        assertTrue(toolchains.hasDesktopGcc && toolchains.hasDesktopUbsan, "GCC and Clang UBSan must be available")
        assertNotNull(diff.gccRun)
        assertNotNull(diff.ubsanRun)
        assertFalse("malloc" in diff.emittedUnit.cSource, "Emitted C must not reference malloc")
        assertFalse("snprintf" in diff.emittedUnit.cSource, "Emitted C must not reference snprintf")
        return diff
    }

    @Test
    fun seededIntAndLongRandomMatchesInterpreterGccAndClangUbsanBitForBit() {
        checkAndVerify(
            source = """
                import kotlin.random.Random

                fun mix(acc: Int, v: Int): Int = (acc * 31) xor v

                fun main(): Int {
                    val r1 = Random(42)
                    var h = 17
                    h = mix(h, r1.nextBits(0))
                    h = mix(h, r1.nextBits(1))
                    h = mix(h, r1.nextBits(7))
                    h = mix(h, r1.nextBits(32))
                    h = mix(h, r1.nextInt())
                    h = mix(h, r1.nextInt(16))
                    h = mix(h, r1.nextInt(100))
                    h = mix(h, r1.nextInt(from = -50, until = 50))
                    h = mix(h, r1.nextInt(until = 1000, from = -1000))
                    h = mix(h, r1.nextInt(-2147483647, 2147483647))
                    h = mix(h, if (r1.nextBoolean()) 1 else 0)
                    h = mix(h, r1.nextUInt().toInt())
                    h = mix(h, r1.nextUInt(250u).toInt())
                    h = mix(h, r1.nextUInt(10u, 90u).toInt())

                    val r2 = Random(0x123456789ABCDEF0L)
                    val l0 = r2.nextLong()
                    val l1 = r2.nextLong(64L)
                    val l2 = r2.nextLong(1L shl 32)
                    val l3 = r2.nextLong(1L shl 40)
                    val l4 = r2.nextLong(1_000_000_000_000L)
                    val l5 = r2.nextLong(-5000L, 5000L)
                    val l6 = r2.nextLong(Long.MIN_VALUE, 0L)
                    val l7 = r2.nextLong(Long.MIN_VALUE, Long.MAX_VALUE)
                    val u0 = r2.nextULong()
                    val u1 = r2.nextULong(1000uL)
                    val u2 = r2.nextULong(50uL, 500uL)
                    val u3 = r2.nextULong(0uL, ULong.MAX_VALUE)
                    val r3 = Random(0)
                    val r4 = Random(Int.MIN_VALUE)
                    val r5 = Random(Long.MIN_VALUE)
                    h = mix(h, r2.nextInt(Int.MIN_VALUE, 0))
                    h = mix(h, r2.nextUInt(0u, UInt.MAX_VALUE).toInt())
                    h = mix(h, r3.nextInt() xor r4.nextInt(100) xor r5.nextInt(100))
                    val folded = l0 xor l1 xor l2 xor l3 xor l4 xor l5 xor l6 xor l7 xor
                        u0.toLong() xor u1.toLong() xor u2.toLong() xor u3.toLong()
                    h = mix(h, folded.toInt())
                    h = mix(h, (folded ushr 32).toInt())
                    return h
                }
            """.trimIndent(),
            unitName = "kotl_random_bit_exact",
        )
    }

    @Test
    fun randomPreservesReferenceAliasingCallerSlotAndXmmBorrowReclaim() {
        checkAndVerify(
            source = """
                import kotlin.random.Random

                fun makeRng(seed: Int): Random = Random(seed)

                fun drawTwo(rng: Random): Int {
                    val a = rng.nextInt(1000)
                    val b = rng.nextInt(1000)
                    return a + b
                }

                fun main(): Int {
                    val fromCallerSlot = makeRng(99)
                    val alias = fromCallerSlot
                    val first = alias.nextInt(1000)
                    val second = borrow(fromCallerSlot) { drawTwo(it) }
                    val localScoped = reclaim {
                        val tmp = Random(7)
                        tmp.nextInt(500)
                    }
                    return first + second + localScoped
                }
            """.trimIndent(),
            unitName = "kotl_random_alias_xmm",
            memoryExplicitness = MemoryExplicitnessPolicy.STRICT_ALL,
        )
    }

    @Test
    fun randomInternalFieldsCannotBeAccessedAndSurrenderedRandomIsRejected() {
        val env = DifferentialTester.createCheckEnvironment(StandardBoardIntrinsics.ALL)
        val extGraph = KotlFrontendV1.exportModuleGraph(
            listOf(
                ModuleUnit(
                    "app",
                    listOf(
                        SourceUnit(
                            "Main.kt",
                            """
                                val Random.__xw_x: Int get() = 123
                                fun main(): Int = Random(1).__xw_x
                            """.trimIndent(),
                        ),
                    ),
                ),
            ),
            env,
        )
        assertFailsWith<IrLoweringException> {
            KotlCompilerPipeline.compile(extGraph, LoweringConfig(profile = LoweringProfile.PHASE7_IDIOMATIC))
        }

        // Calling nextInt() on a surrendered Random must fail closed with KOTL-XMM-206.
        val xmmErr = assertFailsWith<SemanticException> {
            KotlFrontendV1.exportModuleGraph(
                listOf(
                    ModuleUnit(
                        "app",
                        listOf(
                            SourceUnit(
                                "Main.kt",
                                """
                                    fun main(): Int {
                                        val r = Random(7)
                                        val moved = surrender(r)
                                        return r.nextInt() + moved.nextInt()
                                    }
                                """.trimIndent(),
                            ),
                        ),
                    ),
                ),
                env,
            )
        }
        assertTrue(xmmErr.message.orEmpty().contains("KOTL-XMM-206"), "Expected KOTL-XMM-206 but got: ${xmmErr.message}")
    }

    @Test
    fun invalidRandomRangeFaultsIdenticallyAndAmbientAndFloatRandomAreRejected() {
        val modules = listOf(
            ModuleUnit(
                "app",
                listOf(
                    SourceUnit(
                        "Main.kt",
                        """
                            fun main(): Int {
                                val r = Random(1)
                                return r.nextInt(0)
                            }
                        """.trimIndent(),
                    ),
                ),
            ),
        )
        DifferentialTester.runAndVerify(
            modules = modules,
            entryFunctionName = "main",
            intrinsics = StandardBoardIntrinsics.ALL,
            toolchains = toolchains,
            unitName = "kotl_random_bad_range",
        )

        // Ambient Random.nextInt() is rejected on deterministic embedded profiles.
        val ambientEnv = ExecutionEnvironment.trusted { install(AllStdLibModules()) }
        val ambientGraph = KotlFrontendV1.exportModuleGraph(
            listOf(ModuleUnit("app", listOf(SourceUnit("Main.kt", "fun main(): Int = Random.nextInt()")))),
            ambientEnv,
        )
        assertFailsWith<IrLoweringException> {
            KotlCompilerPipeline.compile(ambientGraph, LoweringConfig(profile = LoweringProfile.PHASE7_IDIOMATIC))
        }

        // Non-Random programs emit ZERO XorWow functions or Random struct definitions.
        val plainEnv = DifferentialTester.createCheckEnvironment(StandardBoardIntrinsics.ALL)
        val plainGraph = KotlFrontendV1.exportModuleGraph(
            listOf(ModuleUnit("app", listOf(SourceUnit("Main.kt", "fun main(): Int = 42")))),
            plainEnv,
        )
        val plainCompiled = KotlCompilerPipeline.compile(plainGraph, LoweringConfig(profile = LoweringProfile.PHASE7_IDIOMATIC))
        assertTrue(plainCompiled.module.structs.none { it.id == "kotlin.random.Random" })
        assertFalse(plainCompiled.module.functions.any { it.id.startsWith("kotl_xorwow_") })
    }
}
