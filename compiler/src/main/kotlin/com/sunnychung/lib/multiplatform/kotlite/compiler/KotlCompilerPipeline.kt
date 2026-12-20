package com.sunnychung.lib.multiplatform.kotlite.compiler

import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedProgramGraphV1

/**
 * Complete front-to-verified-IR compilation result from `:compiler`.
 */
data class CompiledIrResult(
    val module: IrModule,
    val retainedSymbols: List<IrSymbolDecision>,
    val prunedSymbols: List<IrSymbolDecision>,
)

/**
 * Convenience pipeline chaining [FrontendToIrLowerer] -> [ReachabilityPruner] -> [IrVerifier].
 */
object KotlCompilerPipeline {

    fun compile(
        graph: CheckedProgramGraphV1,
        config: LoweringConfig = LoweringConfig(
            pruneUnreachableBeforeLowering = true,
            profile = LoweringProfile.PHASE7_IDIOMATIC,
        ),
    ): CompiledIrResult {
        val rawModule = FrontendToIrLowerer.lower(graph, config)
        val pruned = ReachabilityPruner.prune(rawModule, setOf(rawModule.entryFunctionId))
        IrVerifier.verify(pruned.module, maxStaticArrayLength = config.maxStaticArrayLength)
        return CompiledIrResult(
            module = pruned.module,
            retainedSymbols = pruned.retainedSymbols,
            prunedSymbols = pruned.prunedSymbols,
        )
    }
}
