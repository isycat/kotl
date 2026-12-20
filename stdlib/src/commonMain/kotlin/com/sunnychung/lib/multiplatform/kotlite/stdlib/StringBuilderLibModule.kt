package com.sunnychung.lib.multiplatform.kotlite.stdlib

import com.sunnychung.lib.multiplatform.kotlite.Interpreter
import com.sunnychung.lib.multiplatform.kotlite.model.BooleanValue
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionParameter
import com.sunnychung.lib.multiplatform.kotlite.model.DelegatedValue
import com.sunnychung.lib.multiplatform.kotlite.model.ExtensionProperty
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionModifier
import com.sunnychung.lib.multiplatform.kotlite.model.GlobalProperty
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.KotlinValueHolder
import com.sunnychung.lib.multiplatform.kotlite.model.LibraryModule
import com.sunnychung.lib.multiplatform.kotlite.model.NullValue
import com.sunnychung.lib.multiplatform.kotlite.model.ProvidedClassDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.RuntimeValue
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import com.sunnychung.lib.multiplatform.kotlite.model.SymbolTable

private val SB_POS = SourcePosition("StringBuilder", 1, 1)

fun StringBuilderValue(value: StringBuilder, symbolTable: SymbolTable): DelegatedValue<StringBuilder> =
    DelegatedValue(value, StringBuilderClass.clazz, emptyList(), symbolTable)

object StringBuilderClass {
    val clazz: ProvidedClassDefinition = ProvidedClassDefinition(
        fullQualifiedName = "StringBuilder",
        typeParameters = emptyList(),
        isInstanceCreationAllowed = true,
        primaryConstructorParameters = emptyList(),
        constructInstance = { interpreter, _, _ ->
            interpreter.chargeAllocation(16L, 2L, 48L)
            StringBuilderValue(StringBuilder(), interpreter.symbolTable())
        },
        functions = listOf(
            CustomFunctionDefinition(
                position = SB_POS,
                receiverType = null,
                functionName = "toString",
                returnType = "String",
                modifiers = setOf(FunctionModifier.override),
                parameterTypes = emptyList(),
                executable = { interpreter, receiver, _, _ ->
                    val sb = (receiver as KotlinValueHolder<*>).value as StringBuilder
                    val len = sb.length.toLong()
                    interpreter.chargeAllocationWithLength(
                        totalLength = len,
                        addedCount = len,
                        elementBytes = 2L,
                        headerBytes = 40L,
                    )
                    StringValue(sb.toString(), interpreter.symbolTable())
                },
            ),
        ),
        position = SB_POS,
    )
}

/**
 * Metered `StringBuilder` stdlib module. Every constructor, `append`, `appendLine`, and `toString`
 * precharges both `maxCollectionLength` and `maxAllocationBytes` BEFORE mutating or allocating.
 */
class StringBuilderLibModule : LibraryModule("StringBuilder") {
    private fun unwrapSb(receiver: RuntimeValue?): StringBuilder =
        (receiver as KotlinValueHolder<*>).value as StringBuilder

    private fun renderArg(value: RuntimeValue): String =
        if (value === NullValue) "null" else value.convertToString()

    private fun prechargeGrowth(interpreter: Interpreter, sb: StringBuilder, addedChars: Long) {
        val totalLen = sb.length.toLong() + addedChars
        interpreter.chargeAllocationWithLength(
            totalLength = totalLen,
            addedCount = addedChars,
            elementBytes = 2L,
            headerBytes = 0L,
        )
    }

    override val classes: List<ProvidedClassDefinition> = listOf(StringBuilderClass.clazz)

    override val globalProperties: List<GlobalProperty> = emptyList()

    override val properties: List<ExtensionProperty> = listOf(
        ExtensionProperty(
            declaredName = "length",
            receiver = "StringBuilder",
            type = "Int",
            getter = { interpreter, receiver, _ ->
                IntValue(unwrapSb(receiver).length, interpreter.symbolTable())
            },
        ),
    )

    override val functions: List<CustomFunctionDefinition> = listOf(
        CustomFunctionDefinition(
            receiverType = null,
            functionName = "StringBuilder",
            returnType = "StringBuilder",
            parameterTypes = listOf(CustomFunctionParameter(name = "capacity", type = "Int")),
            executable = { interpreter, _, args, _ ->
                val cap = (args[0] as IntValue).value
                if (cap < 0) {
                    throw IllegalArgumentException("StringBuilder capacity cannot be negative: $cap")
                }
                interpreter.chargeAllocationWithLength(
                    totalLength = cap.toLong(),
                    addedCount = cap.toLong(),
                    elementBytes = 2L,
                    headerBytes = 48L,
                )
                StringBuilderValue(StringBuilder(cap), interpreter.symbolTable())
            },
            position = SB_POS,
        ),
        CustomFunctionDefinition(
            receiverType = null,
            functionName = "StringBuilder",
            returnType = "StringBuilder",
            parameterTypes = listOf(CustomFunctionParameter(name = "content", type = "String")),
            executable = { interpreter, _, args, _ ->
                val content = (args[0] as StringValue).value
                val len = content.length.toLong()
                interpreter.chargeAllocationWithLength(
                    totalLength = len,
                    addedCount = len,
                    elementBytes = 2L,
                    headerBytes = 48L,
                )
                StringBuilderValue(StringBuilder(content), interpreter.symbolTable())
            },
            position = SB_POS,
        ),
        CustomFunctionDefinition(
            receiverType = "StringBuilder",
            functionName = "append",
            returnType = "StringBuilder",
            parameterTypes = listOf(CustomFunctionParameter(name = "value", type = "Any?")),
            executable = { interpreter, receiver, args, _ ->
                val sb = unwrapSb(receiver)
                val text = renderArg(args[0])
                prechargeGrowth(interpreter, sb, text.length.toLong())
                sb.append(text)
                receiver!!
            },
            position = SB_POS,
        ),
        CustomFunctionDefinition(
            receiverType = "StringBuilder",
            functionName = "appendLine",
            returnType = "StringBuilder",
            parameterTypes = emptyList(),
            executable = { interpreter, receiver, _, _ ->
                val sb = unwrapSb(receiver)
                prechargeGrowth(interpreter, sb, 1L)
                sb.append('\n')
                receiver!!
            },
            position = SB_POS,
        ),
        CustomFunctionDefinition(
            receiverType = "StringBuilder",
            functionName = "appendLine",
            returnType = "StringBuilder",
            parameterTypes = listOf(CustomFunctionParameter(name = "value", type = "Any?")),
            executable = { interpreter, receiver, args, _ ->
                val sb = unwrapSb(receiver)
                val text = renderArg(args[0])
                prechargeGrowth(interpreter, sb, text.length.toLong() + 1L)
                sb.append(text).append('\n')
                receiver!!
            },
            position = SB_POS,
        ),
        CustomFunctionDefinition(
            receiverType = "StringBuilder",
            functionName = "isEmpty",
            returnType = "Boolean",
            parameterTypes = emptyList(),
            executable = { interpreter, receiver, _, _ ->
                BooleanValue(unwrapSb(receiver).isEmpty(), interpreter.symbolTable())
            },
            position = SB_POS,
        ),
        CustomFunctionDefinition(
            receiverType = "StringBuilder",
            functionName = "isNotEmpty",
            returnType = "Boolean",
            parameterTypes = emptyList(),
            executable = { interpreter, receiver, _, _ ->
                BooleanValue(unwrapSb(receiver).isNotEmpty(), interpreter.symbolTable())
            },
            position = SB_POS,
        ),
        CustomFunctionDefinition(
            receiverType = "StringBuilder",
            functionName = "clear",
            returnType = "StringBuilder",
            parameterTypes = emptyList(),
            executable = { _, receiver, _, _ ->
                unwrapSb(receiver).clear()
                receiver!!
            },
            position = SB_POS,
        ),
    )
}
