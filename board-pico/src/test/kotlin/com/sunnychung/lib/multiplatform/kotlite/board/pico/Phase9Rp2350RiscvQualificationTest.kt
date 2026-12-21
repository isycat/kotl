package com.sunnychung.lib.multiplatform.kotlite.board.pico

import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.DiscoveredToolchains
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.ToolchainDiscovery
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageDiagnosticCodes
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class Phase9Rp2350RiscvQualificationTest {

    private val toolchains: DiscoveredToolchains by lazy { ToolchainDiscovery.discover() }

    private fun assertStrictYaml12(yaml: String, label: String) {
        val bytes = yaml.toByteArray(StandardCharsets.UTF_8)
        assertTrue(yaml.startsWith("---\n"), "$label must start with '---\\n'")
        assertFalse(bytes.any { it == '\r'.code.toByte() }, "$label must be LF-only (no CR)")
        val tail = bytes.takeLast(4).map { it.toInt() and 0xFF }
        assertEquals(listOf(0x2e, 0x2e, 0x2e, 0x0a), tail, "$label must end with exact bytes 2e 2e 2e 0a")
    }

    private fun repoRoot(): Path {
        var cur = Paths.get("").toAbsolutePath().normalize()
        while (cur.parent != null && !Files.isRegularFile(cur.resolve("settings.gradle.kts"))) {
            cur = cur.parent
        }
        return cur
    }

    @Test
    fun rp2350RiscvHazard3ProfileIsDistinctAndRejectsArmElfs() {
        val rv = Rp2350RiscvBoardProfile.DEFINITION
        val arm = Rp2350ArmBoardProfile.DEFINITION
        val rp2040 = Rp2040BoardProfile.DEFINITION

        assertEquals("rp2350-pico2-riscv", rv.boardId)
        assertEquals("RP2350", rv.chip)
        assertEquals("riscv32-unknown-none-elf", rv.targetTriple)
        assertEquals("rv32imac", rv.cpu)
        assertEquals(ThumbV6mElfAnalyzer.EM_RISCV, rv.elfMachine)
        assertEquals(16L, rv.stackAlignmentBytes)
        assertEquals(144L, rv.isrEntryOverheadBytes)
        assertEquals(2, rv.maxNestedIsrDepth)
        assertEquals(4L * 1024L * 1024L, rv.flashSizeBytes)
        assertEquals(520L * 1024L, rv.sramSizeBytes)
        assertNotEquals(arm.profileSha256, rv.profileSha256)
        assertNotEquals(rp2040.profileSha256, rv.profileSha256)

        val mod = listOf(
            ModuleUnit(
                moduleId = "app",
                sources = listOf(
                    SourceUnit(
                        "app/Main.kt",
                        "package app\nfun main() { val b = IntArray(4); b[0] = readAdc(); writeLed(b[0] > 2048) }\n",
                    ),
                ),
            ),
        )
        val dRv = Files.createTempDirectory("kotl-p9-2350rv-")
        val dArm = Files.createTempDirectory("kotl-p9-2350arm-")
        try {
            val fwRv = PicoFirmwareBuilder.build(modules = mod, outputDir = dRv, toolchains = toolchains, profile = rv)
            val fwArm = PicoFirmwareBuilder.build(modules = mod, outputDir = dArm, toolchains = toolchains, profile = arm)

            val cmakeRv = Files.readString(fwRv.cmakeListsPath)
            assertTrue("set(PICO_PLATFORM rp2350-riscv)" in cmakeRv)
            assertTrue("set(PICO_BOARD pico2)" in cmakeRv)
            val rtRv = Files.readString(fwRv.runtimeCPath)
            assertTrue("0xD0000018u" in rtRv)
            assertTrue("* 1000u;" in rtRv)
            assertFalse("kotl_rp2350_vectors" in rtRv)
            assertTrue("tier1_riscv32_clang_lld: verified" in fwRv.toolchainStatusYaml)

            val irRv = assertNotNull(fwRv.compiledIr).module
            val budgetsRv = rv.toStorageBudgetConfig(fwRv.actualClangFlags)
            val planRv = StorageAnalyzer.analyze(
                module = irRv,
                budgets = budgetsRv,
                contracts = rv.storageContracts,
                compilerFlags = fwRv.actualClangFlags,
                callerSlotFunctions = irRv.callerSlotFunctionIds,
            ).requirePassed()
            val t1Rv = assertNotNull(fwRv.tier1)
            val t1Arm = assertNotNull(fwArm.tier1)
            assertEquals(ThumbV6mElfAnalyzer.EM_RISCV, t1Rv.kotlElfAnalysis.machine)

            val ok = PostLinkEvidenceVerifier.verify(
                module = irRv,
                emittedUnit = fwRv.emittedUnit,
                plan = planRv,
                elfPath = t1Rv.kotlElfPath,
                mapPath = t1Rv.kotlMapPath,
                actualCompilerFlags = fwRv.actualClangFlags,
                budgets = budgetsRv,
                contracts = rv.storageContracts,
                policy = rv.toPostLinkPolicy(),
                kotlObjectAnalysis = t1Rv.kotlObjectAnalysis,
            )
            assertTrue(ok.passed, "RP2350 RISC-V WHOLE_IMAGE_STRICT failed: ${ok.diagnostics}")

            // Swapping an ARM Cortex-M33 ELF into RP2350 RISC-V verification MUST fail closed!
            val armSwapped = PostLinkEvidenceVerifier.verify(
                module = irRv,
                emittedUnit = fwRv.emittedUnit,
                plan = planRv,
                elfPath = t1Arm.kotlElfPath,
                mapPath = t1Arm.kotlMapPath,
                actualCompilerFlags = fwRv.actualClangFlags,
                budgets = budgetsRv,
                contracts = rv.storageContracts,
                policy = rv.toPostLinkPolicy(),
                kotlObjectAnalysis = t1Arm.kotlObjectAnalysis,
            )
            assertFalse(armSwapped.passed)
            assertTrue(armSwapped.diagnostics.any { it.code == StorageDiagnosticCodes.POST_LINK_ELF_OR_SYMBOL_VIOLATION })
        } finally {
            dRv.toFile().deleteRecursively()
            dArm.toFile().deleteRecursively()
        }
    }

    @Test
    fun rp2350RiscvFourMatchedCBaselinesStrictVerificationAndArchivedReport() {
        val suite = Rp2040QualificationRunner.runQualification(
            profile = Rp2350RiscvBoardProfile.DEFINITION,
            toolchains = toolchains,
        )
        assertEquals("rp2350-pico2-riscv", suite.profile.boardId)
        assertEquals(4, suite.baselines.size)
        assertStrictYaml12(suite.reportYaml, "phase9-rp2350-riscv-qualification.yaml")

        for (b in suite.baselines) {
            assertTrue(b.differentialParityVerified, "Parity failed on ${b.id}")
            assertTrue(b.wholeImageStrictPassed, "Strict post-link failed on ${b.id}")
            assertEquals(0L, b.unusedLibraryDeltaBytes, "Unused library Flash delta must be 0 on ${b.id}")
            assertEquals(0L, b.unusedLibraryMemDeltaBytes, "Unused library RAM delta must be 0 on ${b.id}")
            assertTrue(b.forbiddenSymbols.isEmpty(), "Forbidden symbols on ${b.id}: ${b.forbiddenSymbols}")
            assertTrue(b.mainStackPeakBytes >= 288L, "RP2350 RISC-V peak stack must include 2x144B RV32 trap frames on ${b.id}")
            println(
                "RP2350_RISCV_BASELINE[${b.id}]: kotl=${b.kotlTotalLoadableBytes}B c=${b.baselineTotalLoadableBytes}B " +
                    "delta=${b.loadableDeltaBytes}B unusedDelta=${b.unusedLibraryDeltaBytes}B/${b.unusedLibraryMemDeltaBytes}B " +
                    "peakStack=${b.mainStackPeakBytes}B",
            )
        }

        val target = repoRoot().resolve("doc/design/baselines/phase9-rp2350-riscv-qualification.yaml")
        if (System.getProperty("kotl.updateBaselines") == "true") {
            Files.createDirectories(target.parent)
            Files.write(target, suite.reportYaml.toByteArray(StandardCharsets.UTF_8))
        } else if (Files.isRegularFile(target)) {
            val archived = Files.readString(target, StandardCharsets.UTF_8)
            assertStrictYaml12(archived, "committed phase9-rp2350-riscv-qualification.yaml")
            assertTrue(suite.profile.profileSha256 in archived)
        }
    }
}
