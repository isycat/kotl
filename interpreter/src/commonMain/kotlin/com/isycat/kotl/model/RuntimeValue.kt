package com.isycat.kotl.model

import com.isycat.kotl.Interpreter

/**
 * Runtime object interface for non-primitive Kotl values (`ClassInstance`, `DelegatedValue`,
 * `LambdaValue`, and internal semantic placeholders).
 *
 * Kotlin primitives (`Int`, `Long`, `Short`, `Byte`, `UByte`, `UShort`, `UInt`, `ULong`,
 * `Float`, `Double`, `Boolean`, `Char`, `String`), `Unit`, and `null` are represented directly
 * as native Kotlin values without any wrapper class.
 */
sealed interface RuntimeValue {
    fun type(): DataType

    fun convertToString(isCallCustomFunction: Boolean): String = convertToString()
    fun convertToString(): String
}

class LambdaValue(
    val value: LambdaLiteralNode,
    private val resolvedType: FunctionType,
    val symbolRefs: SymbolTable,
    internal val interpreter: Interpreter,
) : RuntimeValue {
    internal val runHandle: RunHandle = interpreter.runHandle

    override fun type() = resolvedType

    override fun convertToString() = "Lambda()"

    fun execute(arguments: Array<Any?>): Any? =
        unwrapAnnotated(
            interpreter.runReentry(runHandle, value.position) {
                interpreter.evalFunctionCallValue(
                    arguments = arguments,
                    typeArguments = emptyArray(),
                    callPosition = value.position,
                    functionNode = value,
                    extraScopeParameters = emptyMap(),
                    extraTypeResolutions = emptyList(),
                    extraSymbols = symbolRefs,
                )
            },
        )

    fun execute(arguments: Array<Any?>, receiver: Any?): Any? =
        unwrapAnnotated(executeRaw(arguments, receiver))

    internal fun executeRaw(arguments: Array<Any?>, receiver: Any?): Any? =
        interpreter.runReentry(runHandle, value.position) {
            interpreter.evalClassMemberAnyFunctionCall(
                position = value.position,
                subject = receiver,
                function = value,
                arguments = arguments,
                typeArguments = emptyArray(),
                extraSymbols = symbolRefs,
            )
        }
}

internal fun findType(typeName: String, value1: Any?, value2: Any?, rootSymbolTable: SymbolTable): ObjectType {
    val t1 = runtimeTypeOf(value1, rootSymbolTable)
    val t2 = runtimeTypeOf(value2, rootSymbolTable)
    val type = if (t1.name == typeName) {
        t1
    } else if (t2.name == typeName) {
        t2
    } else {
        throw RuntimeException("Type $typeName not found")
    }
    return type as ObjectType
}
