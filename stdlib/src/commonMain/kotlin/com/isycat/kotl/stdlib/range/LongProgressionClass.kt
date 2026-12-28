package com.isycat.kotl.stdlib.range

import com.isycat.kotl.model.ClassModifier
import com.isycat.kotl.model.DelegatedValue
import com.isycat.kotl.model.ProvidedClassDefinition
import com.isycat.kotl.model.SourcePosition
import com.isycat.kotl.model.SymbolTable

fun LongProgressionValue(value: LongProgression, symbolTable: SymbolTable)
    = DelegatedValue(value, LongProgressionClass.clazz, emptyList(), symbolTable)

object LongProgressionClass {
    val clazz = ProvidedClassDefinition(
        fullQualifiedName = "LongProgression",
        typeParameters = emptyList(),
        modifiers = setOf(ClassModifier.open),
        isInstanceCreationAllowed = false,
        primaryConstructorParameters = emptyList(),
        constructInstance = { _, _, _ -> throw UnsupportedOperationException() },
        superInterfaceTypeNames = listOf("PrimitiveIterable<Long>"),
        position = SourcePosition("Range", 1, 1),
    )
}
