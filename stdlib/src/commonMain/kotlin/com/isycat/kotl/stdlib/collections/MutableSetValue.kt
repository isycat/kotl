package com.isycat.kotl.stdlib.collections

import com.isycat.kotl.model.DataType
import com.isycat.kotl.model.DelegatedValue
import com.isycat.kotl.model.ProvidedClassDefinition
import com.isycat.kotl.model.RuntimeValue
import com.isycat.kotl.model.SourcePosition
import com.isycat.kotl.model.SymbolTable
import com.isycat.kotl.model.TypeParameter

fun MutableSetValue(value: MutableSet<RuntimeValue>, typeArgument: DataType, symbolTable: SymbolTable)
    = DelegatedValue<MutableSet<RuntimeValue>>(value, MutableSetClass.clazz, listOf(typeArgument), symbolTable)

object MutableSetClass {
    val clazz = ProvidedClassDefinition(
        fullQualifiedName = "MutableSet",
        typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = null)),
        isInstanceCreationAllowed = false,
        primaryConstructorParameters = emptyList(),
        constructInstance = { _, _, _ -> throw UnsupportedOperationException() },
        superInterfaceTypeNames = listOf("MutableCollection<T>"),
        superClassInvocationString = "Set<T>()",
        position = SourcePosition("Collections", 1, 1),
    )
}
