package com.isycat.kotl.stdlib.range

import com.isycat.kotl.model.ClassModifier
import com.isycat.kotl.model.DelegatedValue
import com.isycat.kotl.model.ProvidedClassDefinition
import com.isycat.kotl.model.SourcePosition
import com.isycat.kotl.model.SymbolTable

fun IntProgressionValue(value: IntProgression, symbolTable: SymbolTable)
    = DelegatedValue(value, IntProgressionClass.clazz, emptyList(), symbolTable)

object IntProgressionClass {
    val clazz = ProvidedClassDefinition(
        fullQualifiedName = "IntProgression",
        typeParameters = emptyList(),
        modifiers = setOf(ClassModifier.open),
        isInstanceCreationAllowed = false,
        primaryConstructorParameters = emptyList(),
        constructInstance = { _, _, _ -> throw UnsupportedOperationException() },
        superInterfaceTypeNames = listOf("PrimitiveIterable<Int>"),
        position = SourcePosition("Range", 1, 1),
    )
}
