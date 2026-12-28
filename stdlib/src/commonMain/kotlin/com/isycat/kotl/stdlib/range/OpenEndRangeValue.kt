package com.isycat.kotl.stdlib.range

import com.isycat.kotl.model.ComparableRuntimeValue
import com.isycat.kotl.model.DataType
import com.isycat.kotl.model.DelegatedValue
import com.isycat.kotl.model.ProvidedClassDefinition
import com.isycat.kotl.model.SourcePosition
import com.isycat.kotl.model.SymbolTable
import com.isycat.kotl.model.TypeParameter

fun OpenEndRangeValue(value: OpenEndRange<ComparableRuntimeValue<Comparable<Any>, Any>>, valueType: DataType, symbolTable: SymbolTable)
    = DelegatedValue(value, OpenEndRangeClass.clazz, listOf(valueType), symbolTable)

object OpenEndRangeClass {
    val clazz = ProvidedClassDefinition(
        fullQualifiedName = "OpenEndRange",
        typeParameters = listOf(
            TypeParameter(name = "T", typeUpperBound = "Comparable<T>"),
        ),
        isInstanceCreationAllowed = false,
        isInterface = true,
        primaryConstructorParameters = emptyList(),
        constructInstance = { _, _, _ -> throw UnsupportedOperationException() },
        position = SourcePosition("Range", 1, 1),
    )
}
