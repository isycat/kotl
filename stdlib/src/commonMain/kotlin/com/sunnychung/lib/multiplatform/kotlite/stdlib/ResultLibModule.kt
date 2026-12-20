package com.sunnychung.lib.multiplatform.kotlite.stdlib

import com.sunnychung.lib.multiplatform.kotlite.model.AnyType
import com.sunnychung.lib.multiplatform.kotlite.model.BooleanValue
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionParameter
import com.sunnychung.lib.multiplatform.kotlite.model.DataType
import com.sunnychung.lib.multiplatform.kotlite.model.DelegatedValue
import com.sunnychung.lib.multiplatform.kotlite.model.ExtensionProperty
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionModifier
import com.sunnychung.lib.multiplatform.kotlite.model.GlobalProperty
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.KotlinValueHolder
import com.sunnychung.lib.multiplatform.kotlite.model.LambdaValue
import com.sunnychung.lib.multiplatform.kotlite.model.LibraryModule
import com.sunnychung.lib.multiplatform.kotlite.model.NullValue
import com.sunnychung.lib.multiplatform.kotlite.model.ProvidedClassDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.RuntimeValue
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import com.sunnychung.lib.multiplatform.kotlite.model.SymbolTable
import com.sunnychung.lib.multiplatform.kotlite.model.ThrowableValue
import com.sunnychung.lib.multiplatform.kotlite.model.TypeParameter

private val RESULT_POS = SourcePosition("Result", 1, 1)

class ResultStorage(
    val value: RuntimeValue?,
    val exception: ThrowableValue?,
) {
    val isSuccess: Boolean get() = exception == null
    val isFailure: Boolean get() = exception != null
}

fun ResultValue(storage: ResultStorage, elementType: DataType, symbolTable: SymbolTable) =
    DelegatedValue(storage, ResultClass.clazz, listOf(elementType), symbolTable)

object ResultClass {
    val clazz = ProvidedClassDefinition(
        fullQualifiedName = "Result",
        typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = null)),
        isInstanceCreationAllowed = false,
        primaryConstructorParameters = emptyList(),
        constructInstance = { _, _, _ -> throw UnsupportedOperationException() },
        functions = listOf(
            CustomFunctionDefinition(
                position = RESULT_POS,
                receiverType = null,
                functionName = "toString",
                returnType = "String",
                modifiers = setOf(FunctionModifier.override),
                parameterTypes = emptyList(),
                executable = { interpreter, receiver, _, _ ->
                    val s = (receiver as KotlinValueHolder<*>).value as ResultStorage
                    val text = if (s.isSuccess) {
                        val vStr = if (s.value === NullValue || s.value == null) "null" else s.value.convertToString()
                        interpreter.chargeAllocation(vStr.length.toLong() + 9L, 2L, 40L)
                        "Success($vStr)"
                    } else {
                        val exStr = s.exception!!.convertToString()
                        interpreter.chargeAllocation(exStr.length.toLong() + 9L, 2L, 40L)
                        "Failure($exStr)"
                    }
                    StringValue(text, interpreter.symbolTable())
                },
            ),
            CustomFunctionDefinition(
                position = RESULT_POS,
                receiverType = null,
                functionName = "equals",
                returnType = "Boolean",
                modifiers = setOf(FunctionModifier.override),
                parameterTypes = listOf(CustomFunctionParameter(name = "other", type = "Any?")),
                executable = { interpreter, receiver, args, _ ->
                    val a = (receiver as KotlinValueHolder<*>).value as ResultStorage
                    val b = (args[0] as? KotlinValueHolder<*>)?.value as? ResultStorage
                    val eq = b != null && a.isSuccess == b.isSuccess &&
                        if (a.isSuccess) a.value == b.value else a.exception == b.exception
                    BooleanValue(eq, interpreter.symbolTable())
                },
            ),
            CustomFunctionDefinition(
                position = RESULT_POS,
                receiverType = null,
                functionName = "hashCode",
                returnType = "Int",
                modifiers = setOf(FunctionModifier.override),
                parameterTypes = emptyList(),
                executable = { interpreter, receiver, _, _ ->
                    val s = (receiver as KotlinValueHolder<*>).value as ResultStorage
                    val h = if (s.isSuccess) s.value.hashCode() else (31 * s.exception.hashCode() + 1)
                    IntValue(h, interpreter.symbolTable())
                },
            ),
        ),
        position = RESULT_POS,
    )
}

/**
 * Kotlin `Result<T>` and `runCatching` stdlib module.
 *
 * Security invariant: `runCatching` delegates to `Interpreter.runScriptCatching`, which NEVER
 * catches `ExecutionLimitException`, `NormalControlFlowException`, `InterpreterInvariantError`,
 * host fatal errors, or sticky aborted invocations.
 */
class ResultLibModule : LibraryModule("Result") {
    private fun unwrapResult(receiver: RuntimeValue?): ResultStorage =
        (receiver as KotlinValueHolder<*>).value as ResultStorage

    override val classes: List<ProvidedClassDefinition> = listOf(ResultClass.clazz)

    override val globalProperties: List<GlobalProperty> = emptyList()

    override val properties: List<ExtensionProperty> = listOf(
        ExtensionProperty(
            declaredName = "isSuccess",
            typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = null)),
            receiver = "Result<T>",
            type = "Boolean",
            getter = { interpreter, receiver, _ ->
                BooleanValue(unwrapResult(receiver).isSuccess, interpreter.symbolTable())
            },
        ),
        ExtensionProperty(
            declaredName = "isFailure",
            typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = null)),
            receiver = "Result<T>",
            type = "Boolean",
            getter = { interpreter, receiver, _ ->
                BooleanValue(unwrapResult(receiver).isFailure, interpreter.symbolTable())
            },
        ),
    )

    override val functions: List<CustomFunctionDefinition> = listOf(
        CustomFunctionDefinition(
            receiverType = "Result.Companion",
            functionName = "success",
            returnType = "Result<T>",
            typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = null)),
            parameterTypes = listOf(CustomFunctionParameter(name = "value", type = "T")),
            executable = { interpreter, _, args, typeArgs ->
                interpreter.chargeAllocation(1L, 16L, 48L)
                val elemType = typeArgs["T"] ?: args[0].type()
                ResultValue(ResultStorage(value = args[0], exception = null), elemType, interpreter.symbolTable())
            },
            position = RESULT_POS,
        ),
        CustomFunctionDefinition(
            receiverType = "Result.Companion",
            functionName = "failure",
            returnType = "Result<T>",
            typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = null)),
            parameterTypes = listOf(CustomFunctionParameter(name = "exception", type = "Throwable")),
            executable = { interpreter, _, args, typeArgs ->
                interpreter.chargeAllocation(1L, 16L, 48L)
                val elemType = typeArgs["T"] ?: AnyType(isNullable = true)
                val exVal = interpreter.asThrowableValue(args[0])
                ResultValue(ResultStorage(value = null, exception = exVal), elemType, interpreter.symbolTable())
            },
            position = RESULT_POS,
        ),
        CustomFunctionDefinition(
            receiverType = null,
            functionName = "runCatching",
            returnType = "Result<R>",
            typeParameters = listOf(TypeParameter(name = "R", typeUpperBound = null)),
            parameterTypes = listOf(CustomFunctionParameter(name = "block", type = "() -> R")),
            executable = { interpreter, _, args, typeArgs ->
                val block = args[0] as LambdaValue
                val rType = typeArgs["R"] ?: AnyType(isNullable = true)
                val st = interpreter.symbolTable()
                interpreter.runScriptCatching(
                    onSuccess = { v ->
                        interpreter.chargeAllocation(1L, 16L, 48L)
                        ResultValue(ResultStorage(value = v, exception = null), rType, st)
                    },
                    onFailure = { ex ->
                        interpreter.chargeAllocation(1L, 16L, 48L)
                        ResultValue(ResultStorage(value = null, exception = ex), rType, st)
                    },
                ) {
                    block.execute(emptyArray())
                }
            },
            position = RESULT_POS,
        ),
        CustomFunctionDefinition(
            receiverType = "T",
            functionName = "runCatching",
            returnType = "Result<R>",
            typeParameters = listOf(
                TypeParameter(name = "T", typeUpperBound = null),
                TypeParameter(name = "R", typeUpperBound = null),
            ),
            parameterTypes = listOf(CustomFunctionParameter(name = "block", type = "T.() -> R")),
            executable = { interpreter, receiver, args, typeArgs ->
                val block = args[0] as LambdaValue
                val rType = typeArgs["R"] ?: AnyType(isNullable = true)
                val st = interpreter.symbolTable()
                interpreter.runScriptCatching(
                    onSuccess = { v ->
                        interpreter.chargeAllocation(1L, 16L, 48L)
                        ResultValue(ResultStorage(value = v, exception = null), rType, st)
                    },
                    onFailure = { ex ->
                        interpreter.chargeAllocation(1L, 16L, 48L)
                        ResultValue(ResultStorage(value = null, exception = ex), rType, st)
                    },
                ) {
                    block.execute(emptyArray(), receiver = receiver!!)
                }
            },
            position = RESULT_POS,
        ),
        CustomFunctionDefinition(
            receiverType = "Result<T>",
            functionName = "getOrNull",
            returnType = "T?",
            typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = null)),
            parameterTypes = emptyList(),
            executable = { _, receiver, _, _ ->
                val s = unwrapResult(receiver)
                if (s.isSuccess) s.value ?: NullValue else NullValue
            },
            position = RESULT_POS,
        ),
        CustomFunctionDefinition(
            receiverType = "Result<T>",
            functionName = "exceptionOrNull",
            returnType = "Throwable?",
            typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = null)),
            parameterTypes = emptyList(),
            executable = { _, receiver, _, _ ->
                unwrapResult(receiver).exception ?: NullValue
            },
            position = RESULT_POS,
        ),
        CustomFunctionDefinition(
            receiverType = "Result<T>",
            functionName = "getOrThrow",
            returnType = "T",
            typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = null)),
            parameterTypes = emptyList(),
            executable = { interpreter, receiver, _, _ ->
                val s = unwrapResult(receiver)
                if (s.isSuccess) {
                    s.value ?: NullValue
                } else {
                    interpreter.rethrowScriptException(s.exception!!)
                }
            },
            position = RESULT_POS,
        ),
        CustomFunctionDefinition(
            receiverType = "Result<T>",
            functionName = "getOrDefault",
            returnType = "T",
            typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = null)),
            parameterTypes = listOf(CustomFunctionParameter(name = "defaultValue", type = "T")),
            executable = { _, receiver, args, _ ->
                val s = unwrapResult(receiver)
                if (s.isSuccess) s.value ?: NullValue else args[0]
            },
            position = RESULT_POS,
        ),
        CustomFunctionDefinition(
            receiverType = "Result<T>",
            functionName = "getOrElse",
            returnType = "T",
            typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = null)),
            parameterTypes = listOf(CustomFunctionParameter(name = "onFailure", type = "(Throwable) -> T")),
            executable = { _, receiver, args, _ ->
                val s = unwrapResult(receiver)
                if (s.isSuccess) {
                    s.value ?: NullValue
                } else {
                    (args[0] as LambdaValue).execute(arrayOf(s.exception!!))
                }
            },
            position = RESULT_POS,
        ),
        CustomFunctionDefinition(
            receiverType = "Result<T>",
            functionName = "map",
            returnType = "Result<R>",
            typeParameters = listOf(
                TypeParameter(name = "T", typeUpperBound = null),
                TypeParameter(name = "R", typeUpperBound = null),
            ),
            parameterTypes = listOf(CustomFunctionParameter(name = "transform", type = "(T) -> R")),
            executable = { interpreter, receiver, args, typeArgs ->
                val s = unwrapResult(receiver)
                val rType = typeArgs["R"] ?: AnyType(isNullable = true)
                val st = interpreter.symbolTable()
                interpreter.chargeAllocation(1L, 16L, 48L)
                if (s.isSuccess) {
                    val mapped = (args[0] as LambdaValue).execute(arrayOf(s.value ?: NullValue))
                    ResultValue(ResultStorage(value = mapped, exception = null), rType, st)
                } else {
                    ResultValue(ResultStorage(value = null, exception = s.exception!!), rType, st)
                }
            },
            position = RESULT_POS,
        ),
        CustomFunctionDefinition(
            receiverType = "Result<T>",
            functionName = "fold",
            returnType = "R",
            typeParameters = listOf(
                TypeParameter(name = "T", typeUpperBound = null),
                TypeParameter(name = "R", typeUpperBound = null),
            ),
            parameterTypes = listOf(
                CustomFunctionParameter(name = "onSuccess", type = "(T) -> R"),
                CustomFunctionParameter(name = "onFailure", type = "(Throwable) -> R"),
            ),
            executable = { _, receiver, args, _ ->
                val s = unwrapResult(receiver)
                if (s.isSuccess) {
                    (args[0] as LambdaValue).execute(arrayOf(s.value ?: NullValue))
                } else {
                    (args[1] as LambdaValue).execute(arrayOf(s.exception!!))
                }
            },
            position = RESULT_POS,
        ),
    )
}
