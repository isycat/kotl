package com.sunnychung.lib.multiplatform.kotlite.model

import com.sunnychung.lib.multiplatform.kotlite.lexer.BuiltinFilename

/** The property [name] as a delegate's `getValue`, `setValue` and `provideDelegate` operators receive it. */
fun KPropertyValue(name: String, symbolTable: SymbolTable): DelegatedValue<String> =
    DelegatedValue(name, KPropertyClass.clazz, listOf(symbolTable.assertToDataType(KPropertyClass.VALUE_TYPE)), symbolTable)

/** `KProperty<V>`: a property, as delegation passes it to the delegate. A script reads its `name`. */
object KPropertyClass {
    internal val VALUE_TYPE = TypeNode(SourcePosition.BUILTIN, "Any", null, true)

    val clazz = ProvidedClassDefinition(
        fullQualifiedName = "KProperty",
        typeParameters = listOf(TypeParameter(name = "V", typeUpperBound = null)),
        isInstanceCreationAllowed = false,
        primaryConstructorParameters = emptyList(),
        constructInstance = { _, _, _ -> throw UnsupportedOperationException("A KProperty is made by delegation") },
        position = SourcePosition(BuiltinFilename.BUILTIN, 1, 1),
    )

    val properties = listOf(
        ExtensionProperty(
            declaredName = "name",
            typeParameters = listOf(TypeParameter("V", null)),
            receiver = "KProperty<V>",
            type = "String",
            getter = { interpreter, receiver, _ ->
                @Suppress("UNCHECKED_CAST")
                StringValue((receiver as DelegatedValue<String>).value, interpreter.symbolTable())
            },
        ),
    )
}
