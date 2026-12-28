package com.isycat.kotl.model

class AnyClass {

    companion object {
        val memberFunctions = listOf(
            CustomFunctionDefinition(
                position = SourcePosition.BUILTIN,
                receiverType = null,
                functionName = "equals",
                returnType = "Boolean",
                // Intentionally drop "operator" modifier to lessen performance penalty
                // Otherwise, it won't pass LoopTest.
                modifiers = setOf(/*FunctionModifier.operator,*/ FunctionModifier.open),
                parameterTypes = listOf(CustomFunctionParameter(name = "other", type = "Any?")),
                executable = exe@ { _, receiver, args, _ ->
                    val other = args[0]
                    if (receiver is ClassInstance) { // prevent infinite loop of `equals()` calls
                        receiver === other
                    } else {
                        receiver == other
                    }
                }
            ),
            CustomFunctionDefinition(
                position = SourcePosition.BUILTIN,
                receiverType = null,
                functionName = "hashCode",
                returnType = "Int",
                modifiers = setOf(FunctionModifier.open),
                parameterTypes = emptyList(),
                executable = exe@ { _, receiver, _, _ ->
                    if (receiver is ClassInstance) { // prevent infinite loop
                        receiver.originalHashCode()
                    } else {
                        receiver.hashCode()
                    }
                }
            ),
            CustomFunctionDefinition(
                position = SourcePosition.BUILTIN,
                receiverType = null,
                functionName = "toString",
                returnType = "String",
                modifiers = setOf(FunctionModifier.open),
                parameterTypes = emptyList(),
                executable = exe@ { _, receiver, _, _ ->
                    kotlToString(receiver, isCallCustomFunction = false)
                }
            ),
        )

        val clazz: ProvidedClassDefinition = ProvidedClassDefinition(
            fullQualifiedName = "Any",
            typeParameters = emptyList(),
            modifiers = setOf(ClassModifier.open),
            isInstanceCreationAllowed = true,
            primaryConstructorParameters = emptyList(),
            constructInstance = { interpreter, _, _ -> ClassInstance(
                currentScope = interpreter.symbolTable(),
                fullClassName = "Any",
                clazz = interpreter.symbolTable().findClass("Any")!!.first,
                typeArguments = emptyList(),
            ) },
            functions = memberFunctions,
            position = SourcePosition.BUILTIN,
        )
    }
}
