package com.isycat.kotl.stdlib.range

import com.isycat.kotl.model.DelegatedValue
import com.isycat.kotl.model.ProvidedClassDefinition
import com.isycat.kotl.model.SourcePosition
import com.isycat.kotl.model.SymbolTable

fun IntRangeValue(value: IntRange, symbolTable: SymbolTable)
    = DelegatedValue(value, IntRangeClass.clazz, emptyList(), symbolTable)

object IntRangeClass {
    val clazz = ProvidedClassDefinition(
        fullQualifiedName = "IntRange",
        typeParameters = emptyList(),
        isInstanceCreationAllowed = false,
        primaryConstructorParameters = emptyList(),
        constructInstance = { _, _, _ -> throw UnsupportedOperationException() },
        superInterfaceTypeNames = listOf("ClosedRange<Int>", "OpenEndRange<Int>"),
        superClassInvocationString = "IntProgression()",
        position = SourcePosition("Range", 1, 1),
    )
}
