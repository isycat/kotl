package com.isycat.kotl.stdlib.range

import com.isycat.kotl.model.DelegatedValue
import com.isycat.kotl.model.ProvidedClassDefinition
import com.isycat.kotl.model.SourcePosition
import com.isycat.kotl.model.SymbolTable

fun LongRangeValue(value: LongRange, symbolTable: SymbolTable)
    = DelegatedValue(value, LongRangeClass.clazz, emptyList(), symbolTable)

object LongRangeClass {
    val clazz = ProvidedClassDefinition(
        fullQualifiedName = "LongRange",
        typeParameters = emptyList(),
        isInstanceCreationAllowed = false,
        primaryConstructorParameters = emptyList(),
        constructInstance = { _, _, _ -> throw UnsupportedOperationException() },
        superInterfaceTypeNames = listOf("ClosedRange<Long>", "OpenEndRange<Long>"),
        superClassInvocationString = "LongProgression()",
        position = SourcePosition("Range", 1, 1),
    )
}
