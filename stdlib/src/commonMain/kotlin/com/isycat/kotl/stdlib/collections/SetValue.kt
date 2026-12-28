package com.isycat.kotl.stdlib.collections

import com.isycat.kotl.model.DataType
import com.isycat.kotl.model.DelegatedValue
import com.isycat.kotl.model.ProvidedClassDefinition
import com.isycat.kotl.model.RuntimeValue
import com.isycat.kotl.model.SourcePosition
import com.isycat.kotl.model.SymbolTable
import com.isycat.kotl.model.TypeParameter

fun SetValue(value: Set<RuntimeValue>, typeArgument: DataType, symbolTable: SymbolTable)
    = DelegatedValue<Set<RuntimeValue>>(value, SetClass.clazz, listOf(typeArgument), symbolTable)

object SetClass {
    val clazz = ProvidedClassDefinition(
        fullQualifiedName = "Set",
        typeParameters = listOf(
            TypeParameter(name = "T", typeUpperBound = null),
        ),
        isInstanceCreationAllowed = false,
        primaryConstructorParameters = emptyList(),
        constructInstance = { _, _, _ -> throw UnsupportedOperationException() },
        superInterfaceTypeNames = listOf("Collection<T>"),
        position = SourcePosition("Collections", 1, 1),
    )
}
