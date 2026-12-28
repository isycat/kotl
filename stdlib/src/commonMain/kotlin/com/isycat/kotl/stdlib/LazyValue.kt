package com.isycat.kotl.stdlib

import com.isycat.kotl.model.BooleanValue
import com.isycat.kotl.model.CustomFunctionDefinition
import com.isycat.kotl.model.CustomFunctionParameter
import com.isycat.kotl.model.DelegatedValue
import com.isycat.kotl.model.ExtensionProperty
import com.isycat.kotl.model.FunctionModifier
import com.isycat.kotl.model.LambdaValue
import com.isycat.kotl.model.ProvidedClassDefinition
import com.isycat.kotl.model.RuntimeValue
import com.isycat.kotl.model.SourcePosition
import com.isycat.kotl.model.TypeParameter

private val POSITION = SourcePosition("Core", 1, 1)

/** What a `lazy { ... }` holds: its initializer, run once, at the first read, then released to avoid pinning the interpreter. */
class LazyBox(initializer: LambdaValue) {
    private var initializer: LambdaValue? = initializer
    private var computed: RuntimeValue? = null
    private var evaluating: Boolean = false

    val isInitialized: Boolean get() = computed != null

    val value: RuntimeValue
        get() {
            computed?.let { return it }
            if (evaluating) {
                throw IllegalStateException("Recursive lazy initialization")
            }
            val init = initializer ?: throw IllegalStateException("Lazy initializer missing")
            evaluating = true
            return try {
                init.execute(arrayOf()).also {
                    computed = it
                    initializer = null
                }
            } finally {
                evaluating = false
            }
        }
}

/** Kotlin's `lazy { ... }` and its `Lazy<T>`: a delegate whose value is computed at the first read and kept. */
object LazyClass {
    val clazz = ProvidedClassDefinition(
        fullQualifiedName = "Lazy",
        typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = null)),
        isInstanceCreationAllowed = false,
        primaryConstructorParameters = emptyList(),
        constructInstance = { _, _, _ -> throw UnsupportedOperationException() },
        position = POSITION,
    )

    @Suppress("UNCHECKED_CAST")
    private fun boxOf(value: RuntimeValue?): LazyBox = (value as DelegatedValue<LazyBox>).value

    private val T = listOf(TypeParameter(name = "T", typeUpperBound = null))

    val functions: List<CustomFunctionDefinition> = listOf(
        CustomFunctionDefinition(
            position = POSITION,
            receiverType = null,
            functionName = "lazy",
            returnType = "Lazy<T>",
            typeParameters = T,
            parameterTypes = listOf(CustomFunctionParameter("initializer", "() -> T")),
            executable = { interpreter, _, args, typeArgs ->
                DelegatedValue(LazyBox(args[0] as LambdaValue), clazz, listOf(typeArgs["T"]!!), interpreter.symbolTable())
            },
        ),
        CustomFunctionDefinition(
            position = POSITION,
            receiverType = "Lazy<T>",
            functionName = "getValue",
            returnType = "T",
            typeParameters = T,
            parameterTypes = listOf(CustomFunctionParameter("thisRef", "Any?"), CustomFunctionParameter("property", "KProperty<*>")),
            modifiers = setOf(FunctionModifier.operator),
            executable = { _, receiver, _, _ -> boxOf(receiver).value },
        ),
        CustomFunctionDefinition(
            position = POSITION,
            receiverType = "Lazy<T>",
            functionName = "isInitialized",
            returnType = "Boolean",
            typeParameters = T,
            parameterTypes = emptyList(),
            executable = { interpreter, receiver, _, _ -> BooleanValue(boxOf(receiver).isInitialized, interpreter.symbolTable()) },
        ),
    )

    val properties: List<ExtensionProperty> = listOf(
        ExtensionProperty(declaredName = "value", typeParameters = T, receiver = "Lazy<T>", type = "T", getter = { _, receiver, _ -> boxOf(receiver).value }),
    )
}
