package com.sunnychung.lib.multiplatform.kotlite.model

import com.sunnychung.lib.multiplatform.kotlite.Interpreter
import com.sunnychung.lib.multiplatform.kotlite.Parser
import com.sunnychung.lib.multiplatform.kotlite.lexer.Lexer

/**
 * The type this string writes. Always a new node, never a shared one: the analyzer records what it resolves on type nodes.
 * A library declares thousands of plain names (`Int`, `T`, `String?`), which need no parser.
 */
fun String.toTypeNode(filename: String): TypeNode {
    val name = removeSuffix("?")
    if (name.isPlainTypeName()) {
        return TypeNode(SourcePosition(filename, 1, 1), name, null, isNullable = name.length < length)
    }
    return Parser(Lexer(filename, this))
        .type(isParseDottedIdentifiers = true, isIncludeLastIdentifierAsTypeName = true)
}

private fun String.isPlainTypeName(): Boolean =
    isNotEmpty() && this[0] in 'A'..'Z' && all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' }

class CustomFunctionDeclarationNode(
    private val def: CustomFunctionDefinition,
    position: SourcePosition? = null,
    name: String? = null,
    receiver: TypeNode? = null,
    returnType: TypeNode? = null,
    typeParameters: List<TypeParameterNode>? = null,
    valueParameters: List<FunctionValueParameterNode>? = null,
    modifiers: Set<FunctionModifier>? = null,
    body: BlockNode? = null,
    transformedRefName: String? = null,
) : FunctionDeclarationNode(
    position = position ?: def.position,
    name = name ?: def.functionName,
    receiver = receiver ?: def.receiverType?.toTypeNode(def.position.filename),
    declaredReturnType = returnType ?: def.returnType.toTypeNode(def.position.filename),
    typeParameters = typeParameters ?: def.typeParameters.map {
        TypeParameterNode(def.position, it.name, it.typeUpperBound?.toTypeNode(def.position.filename))
    },
    valueParameters = valueParameters ?: def.parameterTypes.map {
        FunctionValueParameterNode(
            position = def.position,
            name = it.name,
            declaredType = it.type.toTypeNode(def.position.filename),
            defaultValue = it.defaultValueExpression?.let { Parser(Lexer(def.position.filename, it)).expression() },
            modifiers = if (it.modifiers.isEmpty()) emptySet() else with(Parser(Lexer("", ""))) { it.modifiers.toFunctionValueParameterModifiers() }
        )
    },
    declaredModifiers = modifiers ?: def.modifiers,
    body = body ?: BlockNode(emptyList(), SourcePosition(def.position.filename, 1, 1), ScopeType.Function, FunctionBodyFormat.Block, def.returnType.toTypeNode(def.position.filename)),
    transformedRefName = transformedRefName,
) {
    internal val definition: CustomFunctionDefinition get() = def
    internal val hasDefaultParameters: Boolean = this.valueParameters.any { it.defaultValue != null }

    override fun execute(interpreter: Interpreter, receiver: RuntimeValue?, arguments: List<RuntimeValue>, typeArguments: Map<String, DataType>): RuntimeValue {
        return def.executable(interpreter, receiver, arguments, typeArguments)
    }

    override fun copy(
        name: String,
        receiver: TypeNode?,
        declaredReturnType: TypeNode?,
        typeParameters: List<TypeParameterNode>,
        valueParameters: List<FunctionValueParameterNode>,
        modifiers: Set<FunctionModifier>,
        body: BlockNode?,
        transformedRefName: String?,
        inferredReturnType: TypeNode?,
    ): FunctionDeclarationNode {
        if (this::class != CustomFunctionDeclarationNode::class) {
            throw UnsupportedOperationException("Copying subclasses is not supported")
        }
        return CustomFunctionDeclarationNode(
            def/*.copy(
                receiverType = receiver,
            )*/,
            name = name,
            receiver = receiver,
            returnType = declaredReturnType,
            typeParameters = typeParameters,
            valueParameters = valueParameters,
            modifiers = modifiers,
            body = body,
            transformedRefName = transformedRefName
        )
    }
}
