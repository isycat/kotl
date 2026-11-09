package com.sunnychung.lib.multiplatform.kotlite.stdlib.collections

import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.DataType
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionModifier
import com.sunnychung.lib.multiplatform.kotlite.model.DelegatedValue
import com.sunnychung.lib.multiplatform.kotlite.model.ProvidedClassDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.RuntimeValue
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.SymbolTable
import com.sunnychung.lib.multiplatform.kotlite.model.TypeParameter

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
