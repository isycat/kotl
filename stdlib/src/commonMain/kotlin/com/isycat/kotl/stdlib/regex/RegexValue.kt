package com.isycat.kotl.stdlib.regex

import com.isycat.kotl.model.BindingContract
import com.isycat.kotl.model.BindingEffect
import com.isycat.kotl.model.CustomFunctionParameter
import com.isycat.kotl.model.DelegatedValue
import com.isycat.kotl.model.ProvidedClassDefinition
import com.isycat.kotl.model.SandboxDisposition
import com.isycat.kotl.model.SourcePosition
import com.isycat.kotl.model.StringValue
import com.isycat.kotl.model.SymbolTable

fun RegexValue(value: Regex, symbolTable: SymbolTable) : DelegatedValue<Regex>
    = DelegatedValue<Regex>(value, "Regex", RegexClass.clazz, symbolTable = symbolTable)

object RegexClass {
    private val REGEX_CONTRACT = BindingContract(
        id = "stdlib.regex.Regex",
        effects = setOf(BindingEffect.UNINTERRUPTIBLE),
        interruptible = false,
        sandboxDisposition = SandboxDisposition.DENIED,
    )

    val clazz = ProvidedClassDefinition(
        fullQualifiedName = "Regex",
        typeParameters = emptyList(),
        isInstanceCreationAllowed = true,
        primaryConstructorParameters = listOf(CustomFunctionParameter("value", "String")),
        constructInstance = { interpreter, callArguments, callPosition ->
            RegexValue(Regex((callArguments[0] as StringValue).value), interpreter.symbolTable())
        },
        position = SourcePosition("Regex", 1, 1),
    ).withContract(REGEX_CONTRACT)
}
