package com.isycat.kotl.model

import com.isycat.kotl.lexer.BuiltinFilename

fun IterableValue(value: Iterable<Any?>, typeArgument: DataType, symbolTable: SymbolTable)
    = DelegatedValue<Iterable<Any?>>(value, IterableInterface.clazz, listOf(typeArgument), symbolTable)

object IterableInterface {
    val clazz = ProvidedClassDefinition(
        fullQualifiedName = "Iterable",
        isInterface = true,
        typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = null)),
        isInstanceCreationAllowed = false,
        primaryConstructorParameters = emptyList(),
        constructInstance = { _, _, _ -> throw UnsupportedOperationException() },
        position = SourcePosition(BuiltinFilename.BUILTIN, 1, 1),
    )

    val functions = listOf(
        CustomFunctionDefinition(
            receiverType = "Iterable<T>",
            functionName = "iterator",
            returnType = "Iterator<T>",
            parameterTypes = emptyList(),
            typeParameters = listOf(
                TypeParameter(name = "T", typeUpperBound = null),
            ),
            executable = { interpreter, receiver, _, typeArgs ->
                @Suppress("UNCHECKED_CAST")
                val delegatedValue = (receiver as DelegatedValue<*>).value as Iterable<Any?>
                IteratorValue(delegatedValue.iterator(), typeArgs["T"]!!, interpreter.symbolTable())
            },
            position = SourcePosition(BuiltinFilename.BUILTIN, 1, 1),
        ),
    )
}
