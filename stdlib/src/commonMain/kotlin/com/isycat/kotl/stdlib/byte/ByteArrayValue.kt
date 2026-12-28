package com.isycat.kotl.stdlib.byte

import com.isycat.kotl.model.DelegatedValue
import com.isycat.kotl.model.ProvidedClassDefinition
import com.isycat.kotl.model.SourcePosition
import com.isycat.kotl.model.SymbolTable

fun ByteArrayValue(value: ByteArray, symbolTable: SymbolTable)
    = DelegatedValue<ByteArray>(value, ByteArrayClass.clazz, emptyList(), symbolTable)

object ByteArrayClass {
    val clazz = ProvidedClassDefinition(
        fullQualifiedName = "ByteArray",
        typeParameters = emptyList(),
        isInstanceCreationAllowed = false,
        primaryConstructorParameters = emptyList(),
        constructInstance = { _, _, _ -> throw UnsupportedOperationException() },
        position = SourcePosition("Byte", 1, 1),
    )
}
