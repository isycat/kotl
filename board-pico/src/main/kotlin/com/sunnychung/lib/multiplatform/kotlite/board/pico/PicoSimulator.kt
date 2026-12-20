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
    val profileSha256: String,
    val outcome: ExecutionOutcome,
    val events: List<BoardEvent>,
    val finalTicksMs: Int,
    val compiledIr: CompiledIrResult?,
)

/**
 * Deterministic RP2040 / RP2350 Pico simulator driven by the SAME [BoardTargetDefinition] used
 * by [PicoFirmwareBuilder] and [PostLinkEvidenceVerifier].
 *
 * Executes checked Kotl programs via `KotlFrontendV1.createModuleInterpreter` with fake GPIO pins,
 * scripted ADC channels, monotonic fake clock, hardware watchdog timer, and clean reset isolation.
 *
 * Host interpreter memory usage never certifies physical target RAM, timing, or interrupt safety;
 * this simulator verifies functional board-contract behavior and produces replayable traces for
 * desktop C and hardware comparison.
 */
object PicoSimulator {

    fun simulate(
        modules: List<ModuleUnit>,
        inputs: BoardInputScript = BoardInputScript(maxSleeps = 6),
        entryFunctionName: String = "main",
        entryCallExpr: String = "$entryFunctionName()",
        verifyCompilerSlice: Boolean = true,
        sequenceLoweringMode: SequenceLoweringMode = SequenceLoweringMode.FUSED,
        profile: BoardTargetDefinition = Rp2040BoardProfile.DEFINITION,
    ): PicoSimulationResult {
        val compiledIr = if (verifyCompilerSlice) {
            val checkEnv = DifferentialTester.createCheckEnvironment(profile.allowedIntrinsics)
            val graph = KotlFrontendV1.exportModuleGraph(modules, checkEnv)
            KotlCompilerPipeline.compile(
                graph = graph,
                config = LoweringConfig(
                    allowFloatingPoint = !profile.noFloat,
                    intrinsics = profile.allowedIntrinsics,
                    entryFunctionName = entryFunctionName,
                    pruneUnreachableBeforeLowering = true,
                    profile = LoweringProfile.PHASE7_IDIOMATIC,
                    sequenceLoweringMode = sequenceLoweringMode,
                    maxStaticArrayLength = profile.maxStaticArrayLength,
                ),
            )
        } else null

        val outcome = DifferentialTester.runInInterpreter(
            modules = modules,
            entryCallExpr = entryCallExpr,
            inputs = inputs,
            intrinsics = profile.allowedIntrinsics,
        )
        val events = when (outcome) {
            is ExecutionOutcome.Returned -> outcome.events
            is ExecutionOutcome.StoppedByLimit -> outcome.events
            is ExecutionOutcome.Faulted -> outcome.events
        }
        val finalTicks = events.filterIsInstance<BoardEvent.SleepMs>().lastOrNull()?.ticksMs ?: 0
        return PicoSimulationResult(
            boardId = profile.boardId,
            profileSha256 = profile.profileSha256,
            outcome = outcome,
            events = events,
            finalTicksMs = finalTicks,
            compiledIr = compiledIr,
        )
    }

    /**
     * Simulates multiple cold-boot / watchdog-reset cycles on completely fresh board state
     * (re-initializing globals, timers, GPIO, ADC, watchdog, and callback slots on each reset).
     */
    fun simulateResetSequence(
        modules: List<ModuleUnit>,
        resetRuns: List<BoardInputScript>,
        entryFunctionName: String = "main",
        entryCallExpr: String = "$entryFunctionName()",
        profile: BoardTargetDefinition = Rp2040BoardProfile.DEFINITION,
    ): List<PicoSimulationResult> = resetRuns.mapIndexed { idx, script ->
        simulate(
            modules = modules,
            inputs = script,
            entryFunctionName = entryFunctionName,
            entryCallExpr = entryCallExpr,
            verifyCompilerSlice = idx == 0,
            profile = profile,
        )
    }
}
