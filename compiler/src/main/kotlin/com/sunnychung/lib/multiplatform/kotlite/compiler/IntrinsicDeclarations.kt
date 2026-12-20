package com.sunnychung.lib.multiplatform.kotlite.compiler

import com.sunnychung.lib.multiplatform.kotlite.model.BooleanValue
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionParameter
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.LongValue
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.UIntValue
import com.sunnychung.lib.multiplatform.kotlite.model.ULongValue
import com.sunnychung.lib.multiplatform.kotlite.model.UnitValue

/**
 * Registers allowlisted [IntrinsicContract] signatures into an [ExecutionEnvironment] strictly via
 * its public registration API so `KotlFrontendV1` can typecheck programs targeting native boards.
 */
object IntrinsicDeclarations {

    private val INTRINSIC_POS = SourcePosition("<board-intrinsics>", 1, 1)

    fun registerForChecking(
        env: ExecutionEnvironment,
        intrinsics: List<IntrinsicContract> = StandardBoardIntrinsics.ALL,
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
                    executable = { interpreter, _, _, _ ->
                        val st = interpreter.symbolTable()
                        when (contract.returnType) {
                            IrType.I32 -> IntValue(0, st)
                            IrType.I64 -> LongValue(0L, st)
                            IrType.U32 -> UIntValue(0u, st)
                            IrType.U64 -> ULongValue(0uL, st)
                            IrType.BOOL -> BooleanValue(false, st)
                            IrType.UNIT, IrType.VOID -> UnitValue
                            is IrType.IntArray -> error("Check-only intrinsic '${contract.kotlinName}' cannot be executed directly")
                        }
                    },
                )
            )
        }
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
    }
}
