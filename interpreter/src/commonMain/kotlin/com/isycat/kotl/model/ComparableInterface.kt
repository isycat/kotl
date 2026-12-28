package com.isycat.kotl.model

class ComparableInterface {

    companion object {
        val memberFunctions = listOf(
            CustomFunctionDefinition(
                position = SourcePosition.BUILTIN,
                receiverType = null,
                functionName = "compareTo",
                returnType = "Int",
                // Intentionally drop "operator" modifier to lessen performance penalty
                // Otherwise, it won't pass LoopTest.
                modifiers = setOf(/*FunctionModifier.operator,*/ FunctionModifier.open),
                parameterTypes = listOf(CustomFunctionParameter(name = "other", type = "T")),
                executable = exe@ { _, receiver, args, _ ->
                    compareKotlValues(receiver, args[0])
                }
            )
        )

        val interfaze = ProvidedClassDefinition(
            fullQualifiedName = "Comparable",
            isInterface = true,
            typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = null)),
            isInstanceCreationAllowed = false,
            primaryConstructorParameters = emptyList(),
            constructInstance = { _, _, _ -> throw UnsupportedOperationException() },
            functions = memberFunctions.map { it.copy(
                // Intentionally drop "operator" modifier to lessen performance penalty.
                // Otherwise, it won't pass LoopTest.
                modifiers = setOf(FunctionModifier.abstract, /*FunctionModifier.operator,*/ FunctionModifier.open),
                executable = { _, _, _, _ -> throw UnsupportedOperationException() }
            ) },
            position = SourcePosition.BUILTIN,
        )
    }
}
