package com.isycat.kotl.model

import com.isycat.kotl.lexer.BuiltinFilename

fun PrimitiveIteratorValue(value: Iterator<Any>, typeArgument: DataType, symbolTable: SymbolTable)
    = DelegatedValue<Iterator<Any>>(value, PrimitiveIteratorClass.clazz, listOf(typeArgument), symbolTable)

object PrimitiveIteratorClass {
    val clazz = ProvidedClassDefinition(
        fullQualifiedName = "PrimitiveIterator",
        typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = null)),
        isInterface = true,
        isInstanceCreationAllowed = false,
        primaryConstructorParameters = emptyList(),
        constructInstance = { _, _, _ -> throw UnsupportedOperationException() },
        superInterfaceTypeNames = listOf("Iterator<T>"),
        position = SourcePosition(BuiltinFilename.BUILTIN, 1, 1),
    )

    val functions = listOf(
        CustomFunctionDefinition(
            receiverType = "PrimitiveIterator<T>",
            functionName = "hasNext",
            returnType = "Boolean",
            parameterTypes = emptyList(),
            typeParameters = listOf(
                TypeParameter(name = "T", typeUpperBound = null),
            ),
            modifiers = setOf(FunctionModifier.operator),
            executable = { _, receiver, _, _ ->
                @Suppress("UNCHECKED_CAST")
                (receiver as DelegatedValue<Iterator<Any>>).value.hasNext()
            },
            position = SourcePosition(BuiltinFilename.BUILTIN, 1, 1),
        ),
        CustomFunctionDefinition(
            receiverType = "PrimitiveIterator<T>",
            functionName = "next",
            returnType = "T",
            parameterTypes = emptyList(),
            typeParameters = listOf(
                TypeParameter(name = "T", typeUpperBound = null),
            ),
            modifiers = setOf(FunctionModifier.operator),
            executable = { _, receiver, _, _ ->
                @Suppress("UNCHECKED_CAST")
                (receiver as DelegatedValue<Iterator<Any>>).value.next()
            },
            position = SourcePosition(BuiltinFilename.BUILTIN, 1, 1),
        ),
    )
}

