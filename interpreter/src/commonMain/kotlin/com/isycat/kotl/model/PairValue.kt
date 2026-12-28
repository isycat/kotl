package com.isycat.kotl.model

import com.isycat.kotl.lexer.BuiltinFilename

fun PairValue(value: Pair<Any?, Any?>, typeA: DataType, typeB: DataType, symbolTable: SymbolTable) : DelegatedValue<Pair<Any?, Any?>>
    = DelegatedValue<Pair<Any?, Any?>>(value, PairClass.clazz, listOf(typeA, typeB), symbolTable)

object PairClass {
    val clazz = ProvidedClassDefinition(
        fullQualifiedName = "Pair",
        typeParameters = listOf(
            TypeParameter(name = "A", typeUpperBound = null),
            TypeParameter(name = "B", typeUpperBound = null)
        ),
        isInstanceCreationAllowed = true,
        primaryConstructorParameters = listOf(
            CustomFunctionParameter("first", "A"),
            CustomFunctionParameter("second", "B"),
        ),
        constructInstance = { interpreter, callArguments, _ ->
            val st = interpreter.symbolTable()
            PairValue(
                Pair(callArguments[0], callArguments[1]),
                runtimeTypeOf(callArguments[0], st),
                runtimeTypeOf(callArguments[1], st),
                st,
            )
        },
        position = SourcePosition(BuiltinFilename.BUILTIN, 1, 1),
    )

    val properties = listOf(Property.first, Property.second)

    object Property {
        val first = ExtensionProperty(
            "first",
            listOf(
                TypeParameter("A", null),
                TypeParameter("B", null),
            ),
            "Pair<A, B>",
            "A",
            getter = { _, receiver, _ ->
                @Suppress("UNCHECKED_CAST")
                (receiver as DelegatedValue<Pair<Any?, Any?>>).value.first
            },
        )

        val second = ExtensionProperty(
            "second",
            listOf(
                TypeParameter("A", null),
                TypeParameter("B", null),
            ),
            "Pair<A, B>",
            "B",
            getter = { _, receiver, _ ->
                @Suppress("UNCHECKED_CAST")
                (receiver as DelegatedValue<Pair<Any?, Any?>>).value.second
            },
        )
    }
}
