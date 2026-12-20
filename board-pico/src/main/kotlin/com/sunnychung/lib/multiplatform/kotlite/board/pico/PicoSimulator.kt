package com.sunnychung.lib.multiplatform.kotlite.board.pico

import com.sunnychung.lib.multiplatform.kotlite.compiler.CompiledIrResult
import com.sunnychung.lib.multiplatform.kotlite.compiler.KotlCompilerPipeline
import com.sunnychung.lib.multiplatform.kotlite.compiler.LoweringConfig
import com.sunnychung.lib.multiplatform.kotlite.compiler.LoweringProfile
import com.sunnychung.lib.multiplatform.kotlite.compiler.SequenceLoweringMode
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.BoardEvent
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.BoardInputScript
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.DifferentialTester
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.ExecutionOutcome
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit

data class PicoSimulationResult(
    val boardId: String,
    val outcome: ExecutionOutcome,
    val events: List<BoardEvent>,
    val finalTicksMs: Int,
    val compiledIr: CompiledIrResult?,
)

/**
 * Deterministic RP2040 Pico simulator executing checked Kotl programs via
 * `KotlFrontendV1.createModuleInterpreter` with fake GPIO pins, scripted ADC channels,
 * monotonic fake clock, and a bounded stop condition.
 *
 * Host interpreter memory usage never certifies RP2040 RAM, timing, or interrupt safety;
 * this simulator verifies functional board-contract behavior and produces replayable traces
 * for desktop C and future physical RP2040 hardware comparison.
 */
object PicoSimulator {

    fun simulate(
        modules: List<ModuleUnit>,
        inputs: BoardInputScript = BoardInputScript(maxSleeps = 6),
        entryFunctionName: String = "main",
        entryCallExpr: String = "$entryFunctionName()",
        verifyCompilerSlice: Boolean = true,
        sequenceLoweringMode: SequenceLoweringMode = SequenceLoweringMode.FUSED,
    ): PicoSimulationResult {
        val compiledIr = if (verifyCompilerSlice) {
            val checkEnv = DifferentialTester.createCheckEnvironment(Rp2040BoardProfile.allowedIntrinsics)
            val graph = KotlFrontendV1.exportModuleGraph(modules, checkEnv)
            KotlCompilerPipeline.compile(
                graph = graph,
                config = LoweringConfig(
                    allowFloatingPoint = !Rp2040BoardProfile.NO_FLOAT,
                    intrinsics = Rp2040BoardProfile.allowedIntrinsics,
                    entryFunctionName = entryFunctionName,
                    pruneUnreachableBeforeLowering = true,
                    profile = LoweringProfile.PHASE7_IDIOMATIC,
                    sequenceLoweringMode = sequenceLoweringMode,
                ),
            )
        } else null

        val outcome = DifferentialTester.runInInterpreter(
            modules = modules,
            entryCallExpr = entryCallExpr,
            inputs = inputs,
            intrinsics = Rp2040BoardProfile.allowedIntrinsics,
        )
        val events = when (outcome) {
            is ExecutionOutcome.Returned -> outcome.events
            is ExecutionOutcome.StoppedByLimit -> outcome.events
            is ExecutionOutcome.Faulted -> outcome.events
        }
        val finalTicks = events.filterIsInstance<BoardEvent.SleepMs>().lastOrNull()?.ticksMs ?: 0
        return PicoSimulationResult(
            boardId = Rp2040BoardProfile.BOARD_ID,
            outcome = outcome,
            events = events,
            finalTicksMs = finalTicks,
            compiledIr = compiledIr,
        )
    }
}
