package com.sunnychung.lib.multiplatform.kotlite.model

import com.sunnychung.lib.multiplatform.kotlite.lexer.BuiltinFilename

private val BUILTIN = SourcePosition(BuiltinFilename.BUILTIN, 1, 1)

/** `componentN` of a built-in class: the operator a destructuring calls for the value's [index]th part (from 0). */
private fun component(index: Int, receiver: String, returns: String, typeParameters: List<String>, part: (RuntimeValue) -> RuntimeValue) =
    CustomFunctionDefinition(
        receiverType = receiver,
        functionName = "component${index + 1}",
        returnType = returns,
        parameterTypes = emptyList(),
        typeParameters = typeParameters.map { TypeParameter(name = it, typeUpperBound = null) },
        modifiers = setOf(FunctionModifier.operator),
        executable = { _, subject, _, _ -> part(subject!!) },
        position = BUILTIN,
    )

/** `val (a, b) = pair`. */
object PairComponents {
    @Suppress("UNCHECKED_CAST")
    private fun pair(value: RuntimeValue) = (value as DelegatedValue<Pair<RuntimeValue, RuntimeValue>>).value

    val functions = listOf(
        component(0, "Pair<A, B>", "A", listOf("A", "B")) { pair(it).first },
        component(1, "Pair<A, B>", "B", listOf("A", "B")) { pair(it).second },
    )
}

fun IndexedValueValue(index: Int, value: RuntimeValue, typeArgument: DataType, symbolTable: SymbolTable) =
    DelegatedValue(index to value, IndexedValueClass.clazz, listOf(typeArgument), symbolTable)

/** `IndexedValue<T>`: an element of a list with its index, as `withIndex()` gives them: `for ((i, x) in xs.withIndex())`. */
object IndexedValueClass {
    val clazz = ProvidedClassDefinition(
        fullQualifiedName = "IndexedValue",
        typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = null)),
        isInstanceCreationAllowed = false,
        primaryConstructorParameters = emptyList(),
        constructInstance = { _, _, _ -> throw UnsupportedOperationException("An IndexedValue is made by withIndex()") },
        position = BUILTIN,
    )

    @Suppress("UNCHECKED_CAST")
    private fun indexed(value: RuntimeValue) = (value as DelegatedValue<Pair<Int, RuntimeValue>>).value

    val properties = listOf(
        ExtensionProperty("index", listOf(TypeParameter("T", null)), "IndexedValue<T>", "Int", getter = { interpreter, receiver, _ ->
            IntValue(indexed(receiver).first, interpreter.symbolTable())
        }),
        ExtensionProperty("value", listOf(TypeParameter("T", null)), "IndexedValue<T>", "T", getter = { _, receiver, _ ->
            indexed(receiver).second
        }),
    )

    val functions = listOf(
        CustomFunctionDefinition(
            receiverType = "IndexedValue<T>",
            functionName = "component1",
            returnType = "Int",
            parameterTypes = emptyList(),
            typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = null)),
            modifiers = setOf(FunctionModifier.operator),
            executable = { interpreter, subject, _, _ -> IntValue(indexed(subject!!).first, interpreter.symbolTable()) },
            position = BUILTIN,
        ),
        component(1, "IndexedValue<T>", "T", listOf("T")) { indexed(it).second },
        CustomFunctionDefinition(
            receiverType = "List<T>",
            functionName = "withIndex",
            returnType = "List<IndexedValue<T>>",
            parameterTypes = emptyList(),
            typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = null)),
            executable = { interpreter, subject, _, typeArguments ->
                @Suppress("UNCHECKED_CAST")
                val list = (subject as DelegatedValue<List<RuntimeValue>>).value
                val element = typeArguments.getValue("T")
                val table = interpreter.symbolTable()
                ListValue(
                    list.mapIndexed { index, value -> IndexedValueValue(index, value, element, table) },
                    table.assertToDataType(TypeNode(BUILTIN, "IndexedValue", listOf(element.toTypeNode()), false)),
                    table,
                )
            },
            position = BUILTIN,
        ),
    )
}
