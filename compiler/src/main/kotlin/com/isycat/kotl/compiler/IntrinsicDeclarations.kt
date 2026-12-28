package com.isycat.kotl.compiler

import com.isycat.kotl.model.CustomFunctionDefinition
import com.isycat.kotl.model.CustomFunctionParameter
import com.isycat.kotl.model.ExecutionEnvironment
import com.isycat.kotl.model.SourcePosition

/**
 * Registers allowlisted [IntrinsicContract] signatures and Phase 7 bounded callback/collection
 * helper signatures into an [ExecutionEnvironment] strictly via its public registration API so
 * `KotlFrontendV1` can typecheck programs targeting native boards.
 */
object IntrinsicDeclarations {

    private val INTRINSIC_POS = SourcePosition("<board-intrinsics>", 1, 1)

    fun registerForChecking(
        env: ExecutionEnvironment,
        intrinsics: List<IntrinsicContract> = StandardBoardIntrinsics.ALL,
        includePhase7Helpers: Boolean = true,
    ) {
        for (contract in intrinsics) {
            env.registerFunction(
                CustomFunctionDefinition(
                    position = INTRINSIC_POS,
                    receiverType = null,
                    functionName = contract.kotlinName,
                    returnType = kotlinTypeName(contract.returnType),
                    parameterTypes = contract.paramTypes.mapIndexed { idx, t ->
                        CustomFunctionParameter(contract.paramNames[idx], kotlinTypeName(t))
                    },
                    executable = { _, _, _, _ ->
                        when (contract.returnType) {
                            IrType.I32 -> 0
                            IrType.I64 -> 0L
                            IrType.U32 -> 0u
                            IrType.U64 -> 0uL
                            IrType.BOOL -> false
                            is IrType.StrView -> ""
                            is IrType.Nullable -> null
                            IrType.UNIT, IrType.VOID -> Unit
                            is IrType.IntArray,
                            is IrType.StructVal,
                            is IrType.StructRef,
                            is IrType.MutCell,
                            -> error("Check-only intrinsic '${contract.kotlinName}' cannot be executed directly")
                        }
                    },
                )
            )
        }
        if (includePhase7Helpers) {
            registerPhase7CheckingHelpers(env)
        }
    }

    /**
     * Registers check-only signatures for Phase 7 bounded registered callbacks
     * (`registerHandler`, `dispatchHandler`, `clearHandler`) and `Sequence<Int>.toIntArray()` /
     * `List<Int>.toIntArray()` so Kotl frontend typechecking works without altering `:stdlib`.
     */
    fun registerPhase7CheckingHelpers(env: ExecutionEnvironment) {
        env.registerFunction(
            CustomFunctionDefinition(
                position = INTRINSIC_POS,
                receiverType = null,
                functionName = "registerHandler",
                returnType = "Unit",
                parameterTypes = listOf(CustomFunctionParameter("handler", "() -> Unit")),
                executable = { _, _, _, _ -> Unit },
            )
        )
        env.registerFunction(
            CustomFunctionDefinition(
                position = INTRINSIC_POS,
                receiverType = null,
                functionName = "dispatchHandler",
                returnType = "Unit",
                parameterTypes = emptyList(),
                executable = { _, _, _, _ -> Unit },
            )
        )
        env.registerFunction(
            CustomFunctionDefinition(
                position = INTRINSIC_POS,
                receiverType = null,
                functionName = "clearHandler",
                returnType = "Unit",
                parameterTypes = emptyList(),
                executable = { _, _, _, _ -> Unit },
            )
        )
        env.registerFunction(
            CustomFunctionDefinition(
                position = INTRINSIC_POS,
                receiverType = "Sequence<Int>",
                functionName = "toIntArray",
                returnType = "IntArray",
                parameterTypes = emptyList(),
                executable = { _, _, _, _ -> error("Check-only Sequence<Int>.toIntArray() cannot execute without runtime binding") },
            )
        )
        env.registerFunction(
            CustomFunctionDefinition(
                position = INTRINSIC_POS,
                receiverType = "List<Int>",
                functionName = "toIntArray",
                returnType = "IntArray",
                parameterTypes = emptyList(),
                executable = { _, _, _, _ -> error("Check-only List<Int>.toIntArray() cannot execute without runtime binding") },
            )
        )
    }

    fun kotlinTypeName(type: IrType): String = when (type) {
        IrType.I32 -> "Int"
        IrType.I64 -> "Long"
        IrType.U32 -> "UInt"
        IrType.U64 -> "ULong"
        IrType.BOOL -> "Boolean"
        IrType.UNIT -> "Unit"
        IrType.VOID -> "Nothing"
        is IrType.IntArray -> "IntArray"
        is IrType.StrView -> "String"
        is IrType.Nullable -> "${kotlinTypeName(type.inner)}?"
        is IrType.StructVal -> type.structId.substringAfterLast('.')
        is IrType.StructRef -> type.structId.substringAfterLast('.')
        is IrType.MutCell -> kotlinTypeName(type.inner)
    }
}
