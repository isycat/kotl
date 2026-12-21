package com.sunnychung.lib.multiplatform.kotlite.board.pico

import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.DifferentialTester
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.DiscoveredToolchains
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.ToolchainDiscovery
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StandardStorageContracts
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageBudgetConfig
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StoragePlanValidator
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RandomRp2040FirmwareTest {

    private val toolchains: DiscoveredToolchains by lazy { ToolchainDiscovery.discover() }

    @Test
    fun seededRandomLinksCleanlyOnBareMetalRp2040WithoutLibgccOrHeap() {
        val modules = listOf(
            ModuleUnit(
                moduleId = "app",
                sources = listOf(
                    SourceUnit(
                        path = "Main.kt",
                        code = """
                            import kotlin.random.Random

                            fun main() {
                                val rng = Random(42)
                                for (i in 0 until 4) {
                                    val a = rng.nextInt(100)
                                    val b = rng.nextInt(16)
                                    val c = rng.nextLong(1000L)
                                    writeLed((a + b + c.toInt()) % 2 == 0)
                                    sleepMs(10)
                                }
                            }
                        """.trimIndent() + "\n",
                    ),
                ),
            ),
        )

        val sim = PicoSimulator.simulate(
            modules = modules,
            verifyCompilerSlice = true,
        )
        val diff = DifferentialTester.runAndVerify(
            modules = modules,
            intrinsics = Rp2040BoardProfile.allowedIntrinsics,
            toolchains = toolchains,
            unitName = "kotl_rp2040_random",
        )
        assertEquals(sim.outcome, diff.interpreterOutcome)

        val tempDir = Files.createTempDirectory("kotl-random-rp2040-")
        try {
            val fw = PicoFirmwareBuilder.build(
                modules = modules,
                outputDir = tempDir,
                toolchains = toolchains,
            )
            val ir = assertNotNull(fw.compiledIr).module
            val budgets = StorageBudgetConfig(compilerFlags = fw.actualClangFlags)
            val storage = StorageAnalyzer.analyze(
                module = ir,
                budgets = budgets,
                contracts = StandardStorageContracts.RP2040_CORE,
                callerSlotFunctions = ir.callerSlotFunctionIds,
            )
            val plan = storage.requirePassed()
            StoragePlanValidator.validate(
                module = ir,
                plan = plan,
                budgets = budgets,
                contracts = StandardStorageContracts.RP2040_CORE,
                callerSlotFunctions = ir.callerSlotFunctionIds,
            ).requireValid()

            val tier1 = assertNotNull(fw.tier1, "Clang + ld.lld Tier 1 RP2040 ELF must be built")
            assertTrue(
                tier1.kotlForbiddenSymbols.isEmpty(),
                "RP2040 Random ELF must have zero forbidden symbols: ${tier1.kotlForbiddenSymbols}",
            )
            val postLink = PostLinkEvidenceVerifier.verify(
                module = ir,
                emittedUnit = fw.emittedUnit,
                plan = plan,
                elfPath = tier1.kotlElfPath,
                mapPath = tier1.kotlMapPath,
                actualCompilerFlags = fw.actualClangFlags,
                budgets = budgets,
                contracts = StandardStorageContracts.RP2040_CORE,
                siteReports = storage.siteReports,
            )
            assertTrue(
                postLink.passed,
                "RP2040 PostLink verification failed:\n${postLink.diagnostics.joinToString("\n") { it.format() }}",
            )
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }
}
