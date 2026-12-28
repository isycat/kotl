package com.isycat.kotl.stdlib.collections

import com.isycat.kotl.model.DataType
import com.isycat.kotl.model.DelegatedValue
import com.isycat.kotl.model.ProvidedClassDefinition
import com.isycat.kotl.model.RuntimeValue
import com.isycat.kotl.model.SourcePosition
import com.isycat.kotl.model.SymbolTable
import com.isycat.kotl.model.TypeParameter

fun MutableMapValue(value: MutableMap<RuntimeValue, RuntimeValue>, keyType: DataType, valueType: DataType, symbolTable: SymbolTable)
    = DelegatedValue<MutableMap<RuntimeValue, RuntimeValue>>(value, MutableMapClass.clazz, listOf(keyType, valueType), symbolTable)

object MutableMapClass {
    val clazz = ProvidedClassDefinition(
        fullQualifiedName = "MutableMap",
        typeParameters = listOf(
            TypeParameter(name = "K", typeUpperBound = null),
            TypeParameter(name = "V", typeUpperBound = null)
        ),
        isInstanceCreationAllowed = false,
        primaryConstructorParameters = emptyList(),
        constructInstance = { _, _, _ -> throw UnsupportedOperationException() },
        superClassInvocationString = "Map<K, V>()",
        position = SourcePosition("Collections", 1, 1),
    )
}
