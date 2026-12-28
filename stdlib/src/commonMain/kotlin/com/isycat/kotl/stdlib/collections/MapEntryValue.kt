package com.isycat.kotl.stdlib.collections

import com.isycat.kotl.model.CustomFunctionDefinition
import com.isycat.kotl.model.DataType
import com.isycat.kotl.model.FunctionModifier
import com.isycat.kotl.model.DelegatedValue
import com.isycat.kotl.model.ProvidedClassDefinition
import com.isycat.kotl.model.RuntimeValue
import com.isycat.kotl.model.SourcePosition
import com.isycat.kotl.model.SymbolTable
import com.isycat.kotl.model.TypeParameter

fun MapEntryValue(value: Map.Entry<RuntimeValue, RuntimeValue>, keyType: DataType, valueType: DataType, symbolTable: SymbolTable)
    = DelegatedValue<Map.Entry<RuntimeValue, RuntimeValue>>(value, MapEntryClass.clazz, listOf(keyType, valueType), symbolTable)

object MapEntryClass {
    val clazz = ProvidedClassDefinition(
        fullQualifiedName = "MapEntry",
        typeParameters = listOf(
            TypeParameter(name = "K", typeUpperBound = null),
            TypeParameter(name = "V", typeUpperBound = null)
        ),
        isInstanceCreationAllowed = false,
        primaryConstructorParameters = emptyList(),
        constructInstance = { _, _, _ -> throw UnsupportedOperationException() },
        position = SourcePosition("Collections", 1, 1),
    )

    /** `for ((key, value) in map)`: the operators a destructuring of an entry calls. */
    val components = listOf("K" to { entry: Map.Entry<RuntimeValue, RuntimeValue> -> entry.key }, "V" to { entry: Map.Entry<RuntimeValue, RuntimeValue> -> entry.value })
        .mapIndexed { index, (type, part) ->
            CustomFunctionDefinition(
                receiverType = "MapEntry<K, V>",
                functionName = "component${index + 1}",
                returnType = type,
                parameterTypes = emptyList(),
                typeParameters = listOf(TypeParameter(name = "K", typeUpperBound = null), TypeParameter(name = "V", typeUpperBound = null)),
                modifiers = setOf(FunctionModifier.operator),
                executable = { _, subject, _, _ ->
                    @Suppress("UNCHECKED_CAST")
                    part((subject as DelegatedValue<Map.Entry<RuntimeValue, RuntimeValue>>).value)
                },
                position = SourcePosition("Collections", 1, 1),
            )
        }
}
