package com.sunnychung.lib.multiplatform.kotlite.stdlib.regex

import com.sunnychung.lib.multiplatform.kotlite.model.BindingContract
import com.sunnychung.lib.multiplatform.kotlite.model.BindingEffect
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionParameter
import com.sunnychung.lib.multiplatform.kotlite.model.DelegatedValue
import com.sunnychung.lib.multiplatform.kotlite.model.ProvidedClassDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.SandboxDisposition
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import com.sunnychung.lib.multiplatform.kotlite.model.SymbolTable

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
