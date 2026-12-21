package com.sunnychung.lib.multiplatform.kotlite.model

/**
 * Standard-library Extreme Memory Management (XMM) compiler-recognized intrinsics:
 *
 * - `inline fun <R> reclaim(block: () -> R): R`
 * - `inline fun <T, R> borrow(value: T, block: (T) -> R): R`
 * - `fun <T> surrender(value: T): T`
 * - `inline fun <T, R> surrender(value: T, block: (T) -> R): R`
 *
 * Recognition in semantic analysis, tooling, and the embedded compiler uses strictly the
 * resolved declaration's canonical [BindingContract.id] (`kotl.xmm.*`) — never simple names —
 * so user-defined functions named `reclaim`, `borrow`, or `surrender` never acquire intrinsic
 * semantics accidentally.
 *
 * Interpreter execution requires zero runtime ownership tables, zero reference counters,
 * zero borrow-tracking wrappers, and zero extra object headers.
 */
object XmmIntrinsics {
    const val RECLAIM_ID: String = "kotl.xmm.reclaim"
    const val BORROW_ID: String = "kotl.xmm.borrow"
    const val SURRENDER_ID: String = "kotl.xmm.surrender"
    const val SURRENDER_SCOPED_ID: String = "kotl.xmm.surrender.scoped"

    val ALL_IDS: Set<String> = setOf(
        RECLAIM_ID,
        BORROW_ID,
        SURRENDER_ID,
        SURRENDER_SCOPED_ID,
    )

    val RECLAIM: CustomFunctionDefinition = CustomFunctionDefinition(
        position = SourcePosition.BUILTIN,
        receiverType = null,
        functionName = "reclaim",
        returnType = "R",
        typeParameters = listOf(TypeParameter(name = "R", typeUpperBound = null)),
        parameterTypes = listOf(CustomFunctionParameter(name = "block", type = "() -> R")),
        modifiers = setOf(FunctionModifier.inline),
        executable = { _, _, args, _ ->
            (args[0] as LambdaValue).execute(emptyArray())
        },
    ).withContract(
        BindingContract(
            id = RECLAIM_ID,
            version = 1,
            effects = setOf(BindingEffect.PURE),
            interruptible = true,
            retainsArguments = false,
            sandboxDisposition = SandboxDisposition.ALLOWED,
        ),
    )

    val BORROW: CustomFunctionDefinition = CustomFunctionDefinition(
        position = SourcePosition.BUILTIN,
        receiverType = null,
        functionName = "borrow",
        returnType = "R",
        typeParameters = listOf(
            TypeParameter(name = "T", typeUpperBound = null),
            TypeParameter(name = "R", typeUpperBound = null),
        ),
        parameterTypes = listOf(
            CustomFunctionParameter(name = "value", type = "T"),
            CustomFunctionParameter(name = "block", type = "(T) -> R"),
        ),
        modifiers = setOf(FunctionModifier.inline),
        executable = { _, _, args, _ ->
            (args[1] as LambdaValue).execute(arrayOf(args[0]))
        },
    ).withContract(
        BindingContract(
            id = BORROW_ID,
            version = 1,
            effects = setOf(BindingEffect.PURE),
            interruptible = true,
            retainsArguments = false,
            sandboxDisposition = SandboxDisposition.ALLOWED,
        ),
    )

    val SURRENDER: CustomFunctionDefinition = CustomFunctionDefinition(
        position = SourcePosition.BUILTIN,
        receiverType = null,
        functionName = "surrender",
        returnType = "T",
        typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = null)),
        parameterTypes = listOf(CustomFunctionParameter(name = "value", type = "T")),
        modifiers = emptySet(),
        executable = { _, _, args, _ ->
            args[0]
        },
    ).withContract(
        BindingContract(
            id = SURRENDER_ID,
            version = 1,
            effects = setOf(BindingEffect.PURE),
            interruptible = true,
            retainsArguments = false,
            sandboxDisposition = SandboxDisposition.ALLOWED,
        ),
    )

    val SURRENDER_SCOPED: CustomFunctionDefinition = CustomFunctionDefinition(
        position = SourcePosition.BUILTIN,
        receiverType = null,
        functionName = "surrender",
        returnType = "R",
        typeParameters = listOf(
            TypeParameter(name = "T", typeUpperBound = null),
            TypeParameter(name = "R", typeUpperBound = null),
        ),
        parameterTypes = listOf(
            CustomFunctionParameter(name = "value", type = "T"),
            CustomFunctionParameter(name = "block", type = "(T) -> R"),
        ),
        modifiers = setOf(FunctionModifier.inline),
        executable = { _, _, args, _ ->
            (args[1] as LambdaValue).execute(arrayOf(args[0]))
        },
    ).withContract(
        BindingContract(
            id = SURRENDER_SCOPED_ID,
            version = 1,
            effects = setOf(BindingEffect.PURE),
            interruptible = true,
            retainsArguments = false,
            sandboxDisposition = SandboxDisposition.ALLOWED,
        ),
    )

    val functions: List<CustomFunctionDefinition> = listOf(
        RECLAIM,
        BORROW,
        SURRENDER,
        SURRENDER_SCOPED,
    )

    fun isXmmIntrinsicId(contractId: String?): Boolean = contractId != null && contractId in ALL_IDS
}
