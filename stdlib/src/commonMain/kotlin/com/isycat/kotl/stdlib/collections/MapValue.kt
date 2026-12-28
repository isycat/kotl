package com.isycat.kotl.stdlib.collections

import com.isycat.kotl.model.DataType
import com.isycat.kotl.model.DelegatedValue
import com.isycat.kotl.model.ProvidedClassDefinition
import com.isycat.kotl.model.SourcePosition
import com.isycat.kotl.model.SymbolTable
import com.isycat.kotl.model.TypeParameter

fun MapValue(value: Map<Any?, Any?>, keyType: DataType, valueType: DataType, symbolTable: SymbolTable)
    = DelegatedValue<Map<Any?, Any?>>(value, MapClass.clazz, listOf(keyType, valueType), symbolTable)

object MapClass {
    val clazz = ProvidedClassDefinition(
        fullQualifiedName = "Map",
        typeParameters = listOf(
            TypeParameter(name = "K", typeUpperBound = null),
            TypeParameter(name = "V", typeUpperBound = null)
        ),
        isInstanceCreationAllowed = false,
        primaryConstructorParameters = emptyList(),
        constructInstance = { _, _, _ -> throw UnsupportedOperationException() },
        position = SourcePosition("Collections", 1, 1),
    )
}
