package com.isycat.kotl.stdlib.collections

import com.isycat.kotl.model.DataType
import com.isycat.kotl.model.DelegatedValue
import com.isycat.kotl.model.ProvidedClassDefinition
import com.isycat.kotl.model.RuntimeValue
import com.isycat.kotl.model.SourcePosition
import com.isycat.kotl.model.SymbolTable
import com.isycat.kotl.model.TypeParameter

fun MutableListValue(value: MutableList<RuntimeValue>, typeArgument: DataType, symbolTable: SymbolTable)
    = DelegatedValue<MutableList<RuntimeValue>>(value, MutableListClass.clazz, listOf(typeArgument), symbolTable)

object MutableListClass {
    val clazz = ProvidedClassDefinition(
        fullQualifiedName = "MutableList",
        typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = null)),
        isInstanceCreationAllowed = false,
        primaryConstructorParameters = emptyList(),
        constructInstance = { _, _, _ -> throw UnsupportedOperationException() },
        superInterfaceTypeNames = listOf("MutableCollection<T>"),
        superClassInvocationString = "List<T>()",
        position = SourcePosition("Collections", 1, 1),
    )
}
