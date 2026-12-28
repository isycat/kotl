package com.isycat.kotl.model

import com.isycat.kotl.Interpreter
import com.isycat.kotl.annotation.ModifyByAnalyzer
import com.isycat.kotl.error.CannotInferTypeException
import com.isycat.kotl.error.SemanticException
import com.isycat.kotl.extension.emptyToNull
import com.isycat.kotl.extension.resolveGenericParameterType
import kotlin.random.Random

fun generateId() = Random.nextInt()

sealed interface ASTNode {
    val position: SourcePosition
    fun toMermaid(): String
}

enum class VisibilityModifier {
    PUBLIC,
    INTERNAL,
    PRIVATE,
    PROTECTED,
}

data class IntegerNode(override val position: SourcePosition, val value: Int, val radix: Int = 10) : ASTNode {
    internal val annotated: AnnotatedNumber = AnnotatedNumber(value, literal = position)
    override fun toMermaid(): String {
        return "${generateId()}[\"Integer ${value}\"]\n"
    }
}

data class FloatNode(override val position: SourcePosition, val value: Float) : ASTNode {
    internal val annotated: AnnotatedNumber = AnnotatedNumber(value, literal = position)
    override fun toMermaid(): String {
        return "${generateId()}[\"Float ${value}\"]\n"
    }
}

data class DoubleNode(override val position: SourcePosition, val value: Double) : ASTNode {
    internal val annotated: AnnotatedNumber = AnnotatedNumber(value, literal = position)
    override fun toMermaid(): String {
        return "${generateId()}[\"Double ${value}\"]\n"
    }
}

data class LongNode(override val position: SourcePosition, val value: Long, val radix: Int = 10, val hasExplicitLongSuffix: Boolean = false) : ASTNode {
    internal val annotated: AnnotatedNumber = AnnotatedNumber(value, literal = position)
    override fun toMermaid(): String {
        return "${generateId()}[\"Long ${value}\"]\n"
    }
}

data class UIntNode(override val position: SourcePosition, val value: UInt, val radix: Int = 10) : ASTNode {
    internal val annotated: AnnotatedNumber = AnnotatedNumber(value, literal = position)
    override fun toMermaid(): String {
        return "${generateId()}[\"UInt ${value}\"]\n"
    }
}

data class ULongNode(override val position: SourcePosition, val value: ULong, val radix: Int = 10) : ASTNode {
    internal val annotated: AnnotatedNumber = AnnotatedNumber(value, literal = position)
    override fun toMermaid(): String {
        return "${generateId()}[\"ULong ${value}\"]\n"
    }
}

data class BooleanNode(override val position: SourcePosition, val value: Boolean) : ASTNode {
    override fun toMermaid(): String {
        return "${generateId()}[\"Boolean ${value}\"]\n"
    }
}

data class ValueNode(override val position: SourcePosition, val value: Any?) : ASTNode {
    override fun toMermaid(): String {
        return "${generateId()}[\"Value ${value}\"]\n"
    }
}

data object NullNode : ASTNode {
    override val position: SourcePosition
        get() = SourcePosition("", 1, 1)
    override fun toMermaid(): String {
        return "${generateId()}[\"Null\"]\n"
    }
}

data class BinaryOpNode(override val position: SourcePosition, val node1: ASTNode, val node2: ASTNode, val operator: String, @ModifyByAnalyzer var type: TypeNode? = null,) : ASTNode {
    @ModifyByAnalyzer var hasFunctionCall: Boolean? = null
    @ModifyByAnalyzer var call: FunctionCallNode? = null
    @ModifyByAnalyzer var isIeeeEquality: Boolean = false

    override fun toMermaid(): String {
        val self = "${generateId()}[\"Binary Op ${operator}\"]"
        return "$self-->${node1.toMermaid()}\n$self-->${node2.toMermaid()}\n"
    }
}

data class UnaryOpNode(override val position: SourcePosition, var node: ASTNode?, val operator: String, @ModifyByAnalyzer var type: TypeNode? = null,) : ASTNode {
    /** The operator function a `+`, `-`, `!`, `++` or `--` calls on a value of a class that declares one. */
    @ModifyByAnalyzer var call: FunctionCallNode? = null
    /** The `set` operator call when `++` / `--` targets an `IndexOpNode`, enabling single evaluation of receiver and indices. */
    @ModifyByAnalyzer var indexAssignCall: FunctionCallNode? = null

    override fun toMermaid(): String {
        val self = "${generateId()}[\"Unary Op ${operator}\"]"
        return "$self-->${node?.toMermaid()}\n"
    }
}

data class ScriptNode(override val position: SourcePosition, val nodes: List<ASTNode>) : ASTNode {
    override fun toMermaid(): String {
        val self = "${generateId()}[\"Script\"]"
        return nodes.map { "$self-->${it.toMermaid()}\n" }.joinToString("\n")
    }
}

enum class TypeVariance {
    INVARIANT,
    OUT,
    IN,
}

/**
 *
 * @param position This value is only useful when the type is invalid and error detail is needed.
 * Most of the time it can be set to `SourcePosition.NONE`.
 */
open class TypeNode(
    override val position: SourcePosition,
    val name: String,
    val arguments: List<TypeNode>?,
    val isNullable: Boolean,
    @ModifyByAnalyzer var transformedRefName: String? = null,
    val variance: TypeVariance = TypeVariance.INVARIANT,
) : ASTNode {
    init {
        if (arguments?.isEmpty() == true) {
            throw IllegalArgumentException("empty argument")
        }
        if (name == "Function" && this !is FunctionTypeNode) {
            throw IllegalArgumentException("function type node should be a FunctionTypeNode instance")
        }
    }

    val nameWithNullable: String get() = "$name${if (isNullable) "?" else ""}"

    open fun descriptiveName(): String {
        val varPrefix = when (variance) {
            TypeVariance.OUT -> "out "
            TypeVariance.IN -> "in "
            TypeVariance.INVARIANT -> ""
        }
        return "$varPrefix$name${arguments?.let { "<${it.joinToString(", ") { it.descriptiveName() }}>" } ?: ""}${if (isNullable) "?" else ""}"
    }

    override fun toMermaid(): String {
        val self = "${generateId()}[\"Type $name${if (isNullable) " ?" else ""}\"]"
        return "$self\n" + (arguments?.joinToString("") { "$self-->${it.toMermaid()}\n" } ?: "")
    }

    open fun copy(isNullable: Boolean) = TypeNode(
        position = position,
        name = name,
        arguments = arguments,
        isNullable = isNullable,
        transformedRefName = transformedRefName,
        variance = variance,
    )

    open fun withVariance(variance: TypeVariance): TypeNode = if (this.variance == variance) {
        this
    } else {
        TypeNode(
            position = position,
            name = name,
            arguments = arguments,
            isNullable = isNullable,
            transformedRefName = transformedRefName,
            variance = variance,
        )
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TypeNode) return false

        val myName = transformedRefName ?: name
        val otherName = other.transformedRefName ?: other.name
        if (myName != otherName) return false
        if (arguments != other.arguments) return false
        if (isNullable != other.isNullable) return false
        if (variance != other.variance) return false

        return true
    }

    override fun hashCode(): Int {
        var result = (transformedRefName ?: name).hashCode()
        result = 31 * result + (arguments?.hashCode() ?: 0)
        result = 31 * result + isNullable.hashCode()
        result = 31 * result + variance.hashCode()
        return result
    }

    override fun toString(): String = descriptiveName()

    companion object {
        val IGNORE = TypeNode(SourcePosition.NONE, "<Ignore>", null, false)

        fun createRepeatedTypeNode(actualTypeName: String): TypeNode {
            return TypeNode(
                position = SourcePosition.NONE,
                name = "<Repeated>",
                arguments = listOf(TypeNode(
                    position = SourcePosition.NONE,
                    name = actualTypeName,
                    arguments = null,
                    isNullable = false,
                )),
                isNullable = false,
            )
        }
    }
}

/** Compile-time folded value of a `const val` declaration. */
sealed interface ConstFoldedValue {
    data class ConstByte(val value: Byte) : ConstFoldedValue
    data class ConstShort(val value: Short) : ConstFoldedValue
    data class ConstInt(val value: Int) : ConstFoldedValue
    data class ConstLong(val value: Long) : ConstFoldedValue
    data class ConstFloat(val value: Float) : ConstFoldedValue
    data class ConstDouble(val value: Double) : ConstFoldedValue
    data class ConstUByte(val value: UByte) : ConstFoldedValue
    data class ConstUShort(val value: UShort) : ConstFoldedValue
    data class ConstUInt(val value: UInt) : ConstFoldedValue
    data class ConstULong(val value: ULong) : ConstFoldedValue
    data class ConstBoolean(val value: Boolean) : ConstFoldedValue
    data class ConstChar(val value: Char) : ConstFoldedValue
    data class ConstString(val value: String) : ConstFoldedValue
}

data class TypeAliasDeclarationNode(
    override val position: SourcePosition,
    val name: String,
    val typeParameters: List<TypeParameterNode>,
    val targetType: TypeNode,
    val visibility: VisibilityModifier = VisibilityModifier.PUBLIC,
    @ModifyByAnalyzer var fullQualifiedName: String = name,
) : ASTNode {
    override fun toMermaid(): String = "${generateId()}[\"TypeAlias `$name`\"]"
}

data class PropertyDeclarationNode(
    override val position: SourcePosition,
    val name: String,
    val declaredModifiers: Set<PropertyModifier>,
    val typeParameters: List<TypeParameterNode>,
    val receiver: TypeNode?,
    val declaredType: TypeNode?,
    val isMutable: Boolean,
    val initialValue: ASTNode?,
    val accessors: PropertyAccessorsNode? = null,
    @ModifyByAnalyzer var transformedRefName: String? = null,
    @ModifyByAnalyzer var inferredType: TypeNode? = null,
    @ModifyByAnalyzer val inferredModifiers: MutableSet<PropertyModifier> = mutableSetOf(),
    /** What the property is delegated to, written after `by`. */
    val delegate: ASTNode? = null,
    @ModifyByAnalyzer var delegation: PropertyDelegation? = null,
    /** A script's extension property, `val Int.twice: Int get() = this * 2`: its accessors as extension functions. */
    @ModifyByAnalyzer var extension: ScriptExtensionProperty? = null,
    val visibility: VisibilityModifier = VisibilityModifier.PUBLIC,
) : ASTNode {
    @ModifyByAnalyzer var hasBackingField: Boolean = false
    @ModifyByAnalyzer var backingFieldTransformedName: String? = null
    @ModifyByAnalyzer var foldedConstValue: ConstFoldedValue? = null
    @ModifyByAnalyzer var isAbstractInterfaceProperty: Boolean = false
    val type: TypeNode
        get() = declaredType ?: inferredType ?: throw SemanticException(position, "Could not infer type for property `$name`")
    val modifiers: Set<PropertyModifier>
        get() = declaredModifiers + inferredModifiers
    override fun toMermaid(): String {
        val self = "${generateId()}[\"Property Node `$name`\"]"
        return "$self\n" +
                (receiver?.let { "$self-- receiver type -->${it.toMermaid()}\n" } ?: "") +
                (declaredType?.let { "$self-- declared type -->${it.toMermaid()}\n" } ?: "") +
                (inferredType?.let { "$self-- inferred type -->${it.toMermaid()}\n" } ?: "") +
                (initialValue?.let { "$self-- initial value -->${it.toMermaid()}\n" } ?: "")
    }
}

/**
 * How a delegated property works, as the analyzer resolves it: [holder] keeps the delegate (or what its
 * `provideDelegate` operator gives) in a property no script can name; reading the property evaluates [getValue], the
 * delegate's `getValue` operator, and writing it passes the value through [assigned] to [setValue].
 */
class PropertyDelegation(
    val holder: PropertyDeclarationNode,
    val getValue: FunctionCallNode,
    val assigned: PropertyDeclarationNode?,
    val setValue: FunctionCallNode?,
)

/**
 * `val (a, b) = value`: [holder] keeps the value in a property no script can name, and each of [parts] is a property
 * initialised with the holder's `componentN()`; a `_` declares nothing.
 */
/** Declarations one written declaration stands for, in the scope it is written in: `object X` is a class and its instance. */
data class DeclarationsNode(override val position: SourcePosition, val nodes: List<ASTNode>) : ASTNode {
    override fun toMermaid(): String = "${generateId()}[\"Declarations\"]"
}

data class DestructuringDeclarationNode(
    override val position: SourcePosition,
    val holder: PropertyDeclarationNode,
    val parts: List<PropertyDeclarationNode>,
) : ASTNode {
    override fun toMermaid(): String = "${generateId()}[\"Destructuring `${parts.joinToString { it.name }}`\"]"
}

/**
 * `::name` or `Type::name`: a reference to a function or a property, which the analyzer reads as the lambda Kotlin
 * defines it to be ([lambda]).
 */
data class CallableReferenceNode(
    override val position: SourcePosition,
    val receiver: TypeNode?,
    val name: String,
    @ModifyByAnalyzer var lambda: LambdaLiteralNode? = null,
    val boundReceiver: ASTNode? = null,
    @ModifyByAnalyzer var expectedFunctionType: FunctionTypeNode? = null,
) : ASTNode {
    @ModifyByAnalyzer var boundReceiverCapturedRef: String? = null
    @ModifyByAnalyzer var resolvedUnboundReceiver: TypeNode? = null
    override fun toMermaid(): String = "${generateId()}[\"Reference `${receiver?.name.orEmpty()}::$name`\"]"
}

/** The `KProperty` a delegate's operators receive for the property [name]. */
data class KPropertyNode(override val position: SourcePosition, val name: String) : ASTNode {
    override fun toMermaid(): String = "${generateId()}[\"KProperty `$name`\"]"
}

data class AssignmentNode(val subject: ASTNode, val operator: String, val value: ASTNode, @ModifyByAnalyzer @Deprecated("To be removed") var transformedRefName: String? = null) : ASTNode {
    /**
     * Used to replace the call of the operator, e.g. "+=".
     */
    @ModifyByAnalyzer var wholeFunctionCall: FunctionCallNode? = null

    /**
     * Only used when wholeFunctionCall is null. Used to replace the call of the operator excluding assignment, e.g. "+".
     */
    @ModifyByAnalyzer var preAssignFunctionCall: FunctionCallNode? = null

    /**
     * Only used when wholeFunctionCall is null. Used to replace the call of the assignment, e.g. "=".
     */
    @ModifyByAnalyzer var assignFunctionCall: FunctionCallNode? = null

    override val position: SourcePosition get() = subject.position

    override fun toMermaid(): String {
        val self = "${generateId()}[\"Assignment Node `$operator`\"]"
        return "$self-- subject -->${subject.toMermaid()}\n" +
                "$self-- value -->${value.toMermaid()}\n"
    }
}

open class VariableReferenceNode(
    override val position: SourcePosition,
    val variableName: String,
    @ModifyByAnalyzer var transformedRefName: String? = null,
    @ModifyByAnalyzer var ownerRef: PropertyOwnerInfo? = null,
    @ModifyByAnalyzer var type: TypeNode? = null,
    val superQualifier: TypeNode? = null,
) : ASTNode {
    @ModifyByAnalyzer var isSmartCast: Boolean = false
    @ModifyByAnalyzer var isGlobal: Boolean = false
    override fun toMermaid(): String = "${generateId()}[\"Variable Reference Node `$variableName`\"]"
}

/**
 * Member names are the exact identifiers in Kotlin code
 */
enum class FunctionModifier {
    operator, open, override, abstract, infix, nullaware, tailrec, inline
}

enum class FunctionValueParameterModifier {
    vararg, crossinline, noinline
}

enum class ClassModifier {
    open, enum, abstract
}

enum class PropertyModifier {
    open, override, const, lateinit, abstract
}

data class FunctionValueParameterNode(override val position: SourcePosition, val name: String, val declaredType: TypeNode?, val defaultValue: ASTNode?, val modifiers: Set<FunctionValueParameterModifier>, @ModifyByAnalyzer var transformedRefName: String? = null) : ASTNode {
    @ModifyByAnalyzer
    var inferredType: TypeNode? = null
    val type: TypeNode get() = declaredType ?: inferredType
        ?: throw CannotInferTypeException(position, "function value parameter type $name")

    override fun toMermaid(): String {
        val self = "${generateId()}[\"Function Value Parameter Node `$name` modifiers=[${modifiers.joinToString(", ")}] \"]"
        return "$self\n" + (if (declaredType != null) "$self-- declared type -->${declaredType.toMermaid()}\n" else "") +
                if (defaultValue != null) "$self-->${defaultValue.toMermaid()}\n" else ""
    }
}

data class BlockNode(
    val statements: List<ASTNode>,
    override val position: SourcePosition,
    val type: ScopeType,
    val format: FunctionBodyFormat,
    @ModifyByAnalyzer var returnType: TypeNode? = null,
    @ModifyByAnalyzer var returnTypeUpperBound: TypeNode? = null,
) : ASTNode {
    private var _hasDirectDeclarations: Byte = -1
    private var _containsCapturingConstruct: Byte = -1

    val hasDirectDeclarations: Boolean
        get() {
            val cached = _hasDirectDeclarations.toInt()
            if (cached >= 0) return cached == 1
            var found = false
            for (i in statements.indices) {
                val s = statements[i]
                if (s is PropertyDeclarationNode ||
                    s is DestructuringDeclarationNode ||
                    s is DeclarationsNode ||
                    s is FunctionDeclarationNode ||
                    s is ClassDeclarationNode ||
                    s is TypeAliasDeclarationNode
                ) {
                    found = true
                    break
                }
            }
            _hasDirectDeclarations = if (found) 1 else 0
            return found
        }

    internal val containsCapturingConstruct: Boolean
        get() {
            val cached = _containsCapturingConstruct.toInt()
            if (cached >= 0) return cached == 1
            var found = false
            for (i in statements.indices) {
                if (astContainsCapturingConstruct(statements[i])) {
                    found = true
                    break
                }
            }
            _containsCapturingConstruct = if (found) 1 else 0
            return found
        }

    override fun toMermaid(): String {
        val self = "${generateId()}[\"Block Node\"]"
        return statements.joinToString("") { "$self-->${it.toMermaid()}\n" }
    }
}

interface CallableNode {
    val position: SourcePosition
    val valueParameters: List<FunctionValueParameterNode>
    val typeParameters: List<TypeParameterNode>
    val returnType: TypeNode
    val receiverType: TypeNode?
    val name: String?
    val labelName: String?
    val varargIndex: Int

    fun execute(interpreter: Interpreter, receiver: Any?, arguments: List<Any?>, typeArguments: Map<String, DataType>): Any?
}

open class FunctionDeclarationNode(
    override val position: SourcePosition,
    override val name: String,
    val receiver: TypeNode? = null,
    val declaredReturnType: TypeNode?,
    override val valueParameters: List<FunctionValueParameterNode>,
    val body: BlockNode?,
    override val typeParameters: List<TypeParameterNode> = emptyList(),
    val extraTypeParameters: List<TypeParameterNode> = emptyList(), // for ad-hoc extension functions only. these type parameters have no type argument to resolve.
    val declaredModifiers: Set<FunctionModifier> = emptySet(),
    @ModifyByAnalyzer var transformedRefName: String? = null,
    @ModifyByAnalyzer var inferredReturnType: TypeNode? = null,
    @ModifyByAnalyzer var isVararg: Boolean = false,
    @ModifyByAnalyzer val inferredModifiers: MutableSet<FunctionModifier> = mutableSetOf(),
    val visibility: VisibilityModifier = VisibilityModifier.PUBLIC,
) : ASTNode, CallableNode {
    override val returnType: TypeNode
        get() = declaredReturnType ?: inferredReturnType ?: throw CannotInferTypeException(position, "return type of function $name")
    val modifiers: Set<FunctionModifier>
        get() = declaredModifiers + inferredModifiers

    override val receiverType: TypeNode?
        get() = receiver

    override val labelName: String?
        get() = null

    override val varargIndex: Int = varargIndexOf(valueParameters)

    override fun toMermaid(): String {
        val self = "${generateId()}[\"Function Node `$name` modifiers=[${modifiers.joinToString(", ")}]\"]"
        return (declaredReturnType?.let { "$self-- type -->${it.toMermaid()}\n" } ?: "") +
                (receiver?.let { "$self-- receiver -->${it.toMermaid()}\n" } ?: "") +
                (body?.let { "$self--body-->${it.toMermaid()}\n" } ?: "")
    }

    fun resolveGenericParameterType(parameter: FunctionValueParameterNode): TypeNode {
        return parameter.type.resolveGenericParameterType(typeParameters)
    }

    override fun execute(interpreter: Interpreter, receiver: Any?, arguments: List<Any?>, typeArguments: Map<String, DataType>): Any? {
        val fnBody = body ?: throw RuntimeException("This function is not implemented")
        with (interpreter) {
            return fnBody.eval()
        }
    }

    open fun copy(
        name: String = this.name,
        receiver: TypeNode? = this.receiver,
        declaredReturnType: TypeNode? = this.declaredReturnType,
        typeParameters: List<TypeParameterNode> = this.typeParameters,
        valueParameters: List<FunctionValueParameterNode> = this.valueParameters,
        modifiers: Set<FunctionModifier> = this.modifiers,
        body: BlockNode? = this.body,
        transformedRefName: String? = this.transformedRefName,
        inferredReturnType: TypeNode? = this.inferredReturnType,
    ): FunctionDeclarationNode {
        if (this::class != FunctionDeclarationNode::class) {
            throw UnsupportedOperationException("Copying subclasses is not supported")
        }
        return FunctionDeclarationNode(
            position = position,
            name = name,
            receiver = receiver,
            declaredReturnType = declaredReturnType,
            typeParameters = typeParameters,
            valueParameters = valueParameters,
            declaredModifiers = modifiers,
            body = body,
            transformedRefName = transformedRefName,
            inferredReturnType = inferredReturnType,
            visibility = visibility,
        )
    }


}

data class FunctionCallArgumentNode(
    override val position: SourcePosition,
    val index: Int,
    val name: String? = null,
    val value: ASTNode,
    val isSpread: Boolean = false,
) : ASTNode {
    override fun toMermaid(): String {
        val self = "${generateId()}[\"Function Argument Node #$index `$name`\"]"
        return "$self-->${value.toMermaid()}\n"
    }
}

data class FunctionCallNode(
    val function: ASTNode,
    val arguments: List<FunctionCallArgumentNode>,
    val declaredTypeArguments: List<TypeNode>,
    override val position: SourcePosition,
    val isSuperclassConstruction: Boolean = false,
    @ModifyByAnalyzer var returnType: TypeNode? = null,
    @ModifyByAnalyzer var functionRefName: String? = null,
    @ModifyByAnalyzer var callableType: CallableType? = null,
    @ModifyByAnalyzer var isSpecialFunction: Boolean? = null,
    @ModifyByAnalyzer var inferredTypeArguments: List<TypeNode?>? = null,
    @ModifyByAnalyzer var modifierFilter: SearchFunctionModifier? = null,
    /** The type where the call's result goes, as `Comparator<P>` for `compareBy { it.size }` in `sortedWith(...)`. */
    @ModifyByAnalyzer var expectedType: TypeNode? = null,
    /** Whether the analysis waits for [expectedType] to type the call's lambdas: the call is an argument of another. */
    @ModifyByAnalyzer var isAwaitingExpectedType: Boolean = false,
    /** Whether the call is itself an argument of another call, which can give it an expected type. */
    @ModifyByAnalyzer var isArgument: Boolean = false,
) : ASTNode {
    /** Declaring class FQN for resolved class member function calls (used on demand by tooling). */
    @ModifyByAnalyzer var resolvedOwnerTypeName: String? = null
    /** Type parameter names for resolved generic call targets (used on demand by tooling). */
    @ModifyByAnalyzer var resolvedTypeParameterNames: List<String>? = null
    /** Lowered `operator fun invoke(...)` call when calling a non-function object/value. */
    @ModifyByAnalyzer var operatorInvokeCall: FunctionCallNode? = null
    /** Expanded target class type arguments when constructing a generic class via a `typealias`. */
    @ModifyByAnalyzer var resolvedClassTypeArguments: List<TypeNode>? = null
    /** True when this call is a direct tail-recursive call inside a `tailrec fun`. */
    @ModifyByAnalyzer var isTailRecursiveCall: Boolean = false
    /** True when this call is a `fun interface` SAM conversion (`Name { ... }`). */
    @ModifyByAnalyzer var isSamConversion: Boolean = false
    /** Target `SecondaryConstructorNode` when calling a secondary constructor. */
    @ModifyByAnalyzer var resolvedSecondaryConstructor: SecondaryConstructorNode? = null
    /** Scope where the resolved callable lives (stamped during semantic analysis). */
    @ModifyByAnalyzer var targetScopeKind: TargetScopeKind = TargetScopeKind.UNKNOWN
    val hasNamedOrSpreadArgs: Boolean = arguments.any { it.name != null || it.isSpread }
    val typeArguments: List<TypeNode>
        get() {
            if (declaredTypeArguments.isNotEmpty()) return declaredTypeArguments
            val inferred = inferredTypeArguments ?: return emptyList()
            val nonNullArgs = inferred.filterNotNull()
            return if (nonNullArgs.size != inferred.size) emptyList() else nonNullArgs
        }

    enum class TargetScopeKind {
        UNKNOWN,
        BUILTIN,
        GLOBAL,
        LOCAL,
    }
    override fun toMermaid(): String {
        val self = "${generateId()}[\"Function Call\"]"
        return "$self-- function -->${function.toMermaid()}\n" +
                declaredTypeArguments.withIndex().joinToString("") { "$self-- \"type argument [${it.index}]\" -->${it.value.toMermaid()}\n" } +
                arguments.withIndex().joinToString("") { "$self-- \"argument[${it.index}]\" -->${it.value.toMermaid()}\n" }
    }
}

data class ReturnNode(override val position: SourcePosition, val value: ASTNode?, val returnToLabel: String, @ModifyByAnalyzer var returnToAddress: String) : ASTNode {
    override fun toMermaid(): String {
        val self = "${generateId()}[\"Return Node `$returnToLabel`\"]"
        return "$self${if (value != null) "-->${value.toMermaid()}" else "" }\n"
    }
}

data class ContinueNode(override val position: SourcePosition, val returnToLabel: String, @ModifyByAnalyzer var returnToAddress: String) : ASTNode {
    override fun toMermaid(): String {
        val self = "${generateId()}[\"Continue Node `$returnToLabel`\"]"
        return self
    }
}

data class BreakNode(override val position: SourcePosition, val returnToLabel: String, @ModifyByAnalyzer var returnToAddress: String) : ASTNode {
    override fun toMermaid(): String {
        val self = "${generateId()}[\"Break Node `$returnToLabel`\"]"
        return self
    }
}

data class IfNode(override val position: SourcePosition, val condition: ASTNode, val trueBlock: BlockNode?, val falseBlock: BlockNode?, @ModifyByAnalyzer var type: TypeNode? = null,) : ASTNode {
    override fun toMermaid(): String {
        val self = "${generateId()}[\"If Node\"]"
        return "$self-- condition -->${condition.toMermaid()}\n" +
                (if (trueBlock != null) "$self-- true -->${trueBlock.toMermaid()}\n" else "") +
                (if (falseBlock != null) "$self-- false -->${falseBlock.toMermaid()}\n" else "")
    }
}

data class WhileNode(override val position: SourcePosition, val condition: ASTNode, val body: BlockNode?, val label: LabelNode? = null) : ASTNode {
    override fun toMermaid(): String {
        val self = "${generateId()}[\"While Node\"]"
        return "$self-- condition -->${condition.toMermaid()}\n" +
                "$self-- body -->${body?.toMermaid() ?: self}\n"
    }
}

data class DoWhileNode(override val position: SourcePosition, val condition: ASTNode, val body: BlockNode?, val label: LabelNode? = null) : ASTNode {
    override fun toMermaid(): String {
        val self = "${generateId()}[\"Do-While Node\"]"
        return "$self-- condition -->${condition.toMermaid()}\n" +
                "$self-- body -->${body?.toMermaid() ?: self}\n"
    }
}

data class ClassParameterNode(
    override val position: SourcePosition,
    val isProperty: Boolean,
    val isMutable: Boolean,
    val modifiers: Set<PropertyModifier>,
    val parameter: FunctionValueParameterNode,

    /**
     * Used when this is a non-property class constructor parameter, where this parameter will have
     * TWO transformedRefName:
     * 1. While resolving default values of other constructor parameters (the one inside FunctionValueParameterNode is used)
     * 2. While resolving initializers and default values of property declarations inside class body (this field is used)
     */
    @ModifyByAnalyzer var transformedRefNameInBody: String? = null,
    val visibility: VisibilityModifier = VisibilityModifier.PUBLIC,
) : ASTNode {
    override fun toMermaid(): String {
        val self = "${generateId()}[\"Class Primary Constructor Parameter Node isProperty=$isProperty isMutable=$isMutable\"]"
        return "$self-->${parameter.toMermaid()}\n"
    }
}

data class ClassPrimaryConstructorNode(override val position: SourcePosition, val parameters: List<ClassParameterNode>) : ASTNode {
    override fun toMermaid(): String {
        val self = "${generateId()}[\"Class Primary Constructor Node\"]"
        return "$self\n" +
                parameters.joinToString("") { "$self-->${it.toMermaid()}\n" }
    }
}

enum class ConstructorDelegationKind {
    NONE,
    THIS,
    SUPER,
}

data class SecondaryConstructorNode(
    override val position: SourcePosition,
    val valueParameters: List<FunctionValueParameterNode>,
    val delegationKind: ConstructorDelegationKind,
    val delegationArguments: List<FunctionCallArgumentNode>,
    val body: BlockNode?,
    val visibility: VisibilityModifier = VisibilityModifier.PUBLIC,
) : ASTNode {
    @ModifyByAnalyzer var transformedRefName: String? = null
    @ModifyByAnalyzer var delegatedCall: FunctionCallNode? = null

    override fun toMermaid(): String {
        val self = "${generateId()}[\"Secondary Constructor Node\"]"
        return "$self\n" +
            valueParameters.joinToString("") { "$self-- param -->${it.toMermaid()}\n" } +
            (body?.let { "$self-- body -->${it.toMermaid()}\n" } ?: "")
    }
}

data class ClassInstanceInitializerNode(override val position: SourcePosition, val block: BlockNode) : ASTNode {
    override fun toMermaid(): String {
        return "${generateId()}[\"Class Init Node\"]-->${block.toMermaid()}\n"
    }
}

data class ClassDeclarationNode(
    override val position: SourcePosition,
    val name: String,
    val isInterface: Boolean, // TODO change to enum
    val declaredModifiers: Set<ClassModifier>,
    val typeParameters: List<TypeParameterNode>,
    val primaryConstructor: ClassPrimaryConstructorNode?,
    val superInvocations: List<ASTNode>?,
    val declarations: List<ASTNode>,
    val enumEntries: List<EnumEntryNode> = emptyList(),
    @ModifyByAnalyzer var fullQualifiedName: String = name,
    val visibility: VisibilityModifier = VisibilityModifier.PUBLIC,
    val isData: Boolean = false,
    val isSealed: Boolean = false,
    val isObject: Boolean = false,
    val isCompanionObject: Boolean = false,
    val isValue: Boolean = false,
    val isFunInterface: Boolean = false,
) : ASTNode {
    @ModifyByAnalyzer val inferredModifiers: MutableSet<ClassModifier> = mutableSetOf()
    val modifiers: Set<ClassModifier>
        get() = declaredModifiers + inferredModifiers

    override fun toMermaid(): String {
        val self = "${generateId()}[\"${if (!isInterface) "Class" else "Interface"} Declaration Node `$name` modifiers=[${modifiers.joinToString(", ")}]\"]"
        return "$self\n" +
                (primaryConstructor?.let { "$self-- primary constructor -->${it.toMermaid()}\n" } ?: "") +
                (superInvocations?.joinToString("") { "$self--super-->${it.toMermaid()}\n" } ?: "") +
                declarations.joinToString("") { "$self-->${it.toMermaid()}\n" }
    }
}

data class ClassMemberReferenceNode(override val position: SourcePosition, val name: String, @ModifyByAnalyzer var transformedRefName: String? = null) : ASTNode {
    override fun toMermaid(): String = "${generateId()}[\"Class Member Reference Node `$name`\"]"
}

data class NavigationNode(
    override val position: SourcePosition,
    val subject: ASTNode,
    val operator: String,
    val member: ClassMemberReferenceNode,
    @ModifyByAnalyzer var type: TypeNode? = null, // data type
    @ModifyByAnalyzer var memberType: MemberType? = null,
    @ModifyByAnalyzer var transformedRefName: String? = null, // for extension property use
    @ModifyByAnalyzer var resolvedPackageTarget: ASTNode? = null, // for package-qualified module references
) : ASTNode {
    @ModifyByAnalyzer var companionClassFqn: String? = null
    override fun toMermaid(): String {
        val self = "${generateId()}[\"Navigation Node\"]"
        return "$self-- subject -->${subject.toMermaid()}\n" +
                "$self-- access -->${member.toMermaid()}\n"
    }

    enum class MemberType {
        Direct, Extension, Enum, Companion
    }
}

class PropertyAccessorsNode(
    override val position: SourcePosition,
    /** The property's type as written; none where an expression-bodied getter gives it, `val x get() = 3`. */
    val type: TypeNode?,
    val getter: FunctionDeclarationNode?,
    val setter: FunctionDeclarationNode?,
) : ASTNode {
    @ModifyByAnalyzer var hasBackingField: Boolean = false
    @ModifyByAnalyzer var resolvedType: TypeNode? = null
    override fun toMermaid(): String {
        val self = "${generateId()}[\"Navigation Node\"]"
        return "$self\n${getter?.let {"$self-- getter -->${it.toMermaid()}\n"} ?: ""}\n" +
                (setter?.let {"$self-- setter -->${it.toMermaid()}\n"} ?: "")
    }
}

class StringLiteralNode(override val position: SourcePosition, val content: String) : ASTNode {
    override fun toMermaid(): String = "${generateId()}[\"String Node `$content`\"]"
}

class StringFieldIdentifierNode(override val position: SourcePosition, fieldIdentifier: String) : VariableReferenceNode(position, fieldIdentifier) {
    override fun toMermaid(): String = "${generateId()}[\"String Field Identifier Node `$variableName`\"]"
}

class StringNode(
    override val position: SourcePosition,
    val nodes: List<ASTNode>
) : ASTNode {
    override fun toMermaid(): String {
        val self = "${generateId()}[\"String Node\"]"
        return "$self\n${nodes.joinToString("") {"$self-->${it.toMermaid()}\n"}}"
    }
}

data class LambdaLiteralNode(
    override val position: SourcePosition,
    val declaredValueParameters: List<FunctionValueParameterNode>,
    val body: BlockNode,
    val label: LabelNode?,
    @ModifyByAnalyzer var type: FunctionTypeNode? = null,
    @ModifyByAnalyzer var accessedRefs: SymbolReferenceSet? = null,
    @ModifyByAnalyzer var parameterTypesUpperBound: List<TypeNode>? = null,
    @ModifyByAnalyzer var returnTypeUpperBound: TypeNode? = null,
    @ModifyByAnalyzer override var receiverType: TypeNode? = null,
) : ASTNode, CallableNode {
    @ModifyByAnalyzer var valueParameterIt: FunctionValueParameterNode? = null
    @ModifyByAnalyzer var implicitLabel: String? = null
    @ModifyByAnalyzer var allowNonLocalReturn: Boolean = false

    override val labelName: String?
        get() = label?.label ?: implicitLabel

    override val varargIndex: Int = varargIndexOf(declaredValueParameters)

    override val typeParameters: List<TypeParameterNode> = emptyList()
    override val valueParameters: List<FunctionValueParameterNode>
        get() = if (declaredValueParameters.isEmpty() && parameterTypesUpperBound?.size == 1) {
            if (valueParameterIt == null) {
                valueParameterIt = FunctionValueParameterNode(
                    position = position,
                    name = "it",
                    declaredType = parameterTypesUpperBound!!.first(),
                    defaultValue = null,
                    modifiers = emptySet()
                )
            }
            listOf(valueParameterIt!!)
        } else {
            declaredValueParameters
        }

    override val returnType: TypeNode
        get() = type!!.returnType!!

    override val name: String?
        get() = null

    override fun toMermaid(): String {
        val self = "${generateId()}[\"Lambda Node\"]"
        return valueParameters.joinToString("") { "$self-- parameter -->${it.toMermaid() }\n" } +
                "$self-->${body.toMermaid()}\n"
    }

    override fun execute(interpreter: Interpreter, receiver: Any?, arguments: List<Any?>, typeArguments: Map<String, DataType>): Any? {
        return interpreter.evalBlockChecked(body)
    }
}

class FunctionTypeNode(
    override val position: SourcePosition,
    val receiverType: TypeNode? = null,
    val parameterTypes: List<TypeNode>?,
    val returnType: TypeNode?,
    isNullable: Boolean,
    @ModifyByAnalyzer var extensionFunctionRefName: String? = null,
    variance: TypeVariance = TypeVariance.INVARIANT,
) : TypeNode(position, "Function", parameterTypes?.let { p -> returnType?.let { r -> p + r } }, isNullable, variance = variance) {

    override fun descriptiveName(): String {
        var s = "(${parameterTypes?.joinToString(", ") { it.descriptiveName() } ?: "?"}) -> ${returnType?.descriptiveName() ?: "?"}"
        if (isNullable) s = "($s)?"
        val varPrefix = when (variance) {
            TypeVariance.OUT -> "out "
            TypeVariance.IN -> "in "
            TypeVariance.INVARIANT -> ""
        }
        return "$varPrefix$s"
    }

    override fun copy(isNullable: Boolean): FunctionTypeNode {
        return FunctionTypeNode(
            position = position,
            receiverType = receiverType,
            parameterTypes = parameterTypes,
            returnType = returnType,
            isNullable = isNullable,
            extensionFunctionRefName = extensionFunctionRefName,
            variance = variance,
        )
    }

    override fun withVariance(variance: TypeVariance): FunctionTypeNode = if (this.variance == variance) {
        this
    } else {
        FunctionTypeNode(
            position = position,
            receiverType = receiverType,
            parameterTypes = parameterTypes,
            returnType = returnType,
            isNullable = isNullable,
            extensionFunctionRefName = extensionFunctionRefName,
            variance = variance,
        )
    }

    override fun toMermaid(): String {
        val self = "${generateId()}[\"Function Type $name${if (isNullable) " ?" else ""}\"]"
        return "$self\n" +
                (receiverType?.let { "$self- -receiver -->${it.toMermaid()}" } ?: "") +
                parameterTypes!!.joinToString("") { "$self-- parameter -->${it.toMermaid()}\n" } +
                "$self-- return -->${returnType!!.toMermaid()}"
    }
}

class ClassTypeNode(val clazz: TypeNode) : TypeNode(clazz.position, "Class", listOf(clazz), false)

class CharNode(override val position: SourcePosition, val value: Char) : ASTNode {
    override fun toMermaid(): String = "${generateId()}[\"Char Node `$value` (${value.code})\"]"
}

class AsOpNode(override val position: SourcePosition, val isNullable: Boolean, val expression: ASTNode, val type: TypeNode) : ASTNode {
    override fun toMermaid(): String {
        val self = "${generateId()}[\"As${if (isNullable) "?" else ""} Node\"]"
        return "$self-- expr -->${expression.toMermaid()}\n" +
                "$self-- type -->${type.toMermaid()}"
    }
}

class TypeParameterNode(
    override val position: SourcePosition,
    val name: String,
    val typeUpperBound: TypeNode?,
    val variance: TypeVariance = TypeVariance.INVARIANT,
    val isReified: Boolean = false,
) : ASTNode {
    override fun toMermaid(): String = "${generateId()}[\"Type Parameter Node `$name`\"]" +
        (typeUpperBound?.let { "--type upper bound -->${it.toMermaid()}" } ?: "")
}
fun TypeParameterNode.typeUpperBoundOrAny() = typeUpperBound ?: TypeNode(position, "Any", null, true)

class IndexOpNode(override val position: SourcePosition, val subject: ASTNode, val arguments: List<ASTNode>): ASTNode {
    @ModifyByAnalyzer var hasFunctionCall: Boolean? = null
    @ModifyByAnalyzer var call: FunctionCallNode? = null
    @ModifyByAnalyzer var type: TypeNode? = null

    override fun toMermaid(): String {
        val self = "${generateId()}[\"Index Op Node\"]"
        return "$self-- subject -->${subject.toMermaid()}\n" +
                arguments.mapIndexed { index, it ->
                    "$self-- \"argument[$index]\" -->${it.toMermaid()}"
                }.joinToString("\n")
    }
}

data class InfixFunctionCallNode(
    override val position: SourcePosition,
    val node1: ASTNode,
    val node2: ASTNode,
    val functionName: String,
    @ModifyByAnalyzer var type: TypeNode? = null,
) : ASTNode {
    @ModifyByAnalyzer var call: FunctionCallNode? = null
    override fun toMermaid(): String {
        val self = "${generateId()}[\"Infix Function Call ${functionName}\"]"
        return "$self-->${node1.toMermaid()}\n$self-->${node2.toMermaid()}\n"
    }
}

data class ElvisOpNode(
    override val position: SourcePosition,
    val primaryNode: ASTNode,
    val fallbackNode: ASTNode,
    @ModifyByAnalyzer var type: TypeNode? = null,
) : ASTNode {
    override fun toMermaid(): String {
        val self = "${generateId()}[\"Elvis Op\"]"
        return "$self--primary-->${primaryNode.toMermaid()}\n$self--fallback-->${fallbackNode.toMermaid()}\n"
    }
}

data class ThrowNode(override val position: SourcePosition, val value: ASTNode) : ASTNode {
    override fun toMermaid(): String {
        val self = "${generateId()}[\"Throw\"]"
        return "$self-->${value.toMermaid()}"
    }
}

data class TryNode(
    override val position: SourcePosition,
    val mainBlock: BlockNode,
    val catchBlocks: List<CatchNode>,
    val finallyBlock: BlockNode?,
    @ModifyByAnalyzer var type: TypeNode? = null,
) : ASTNode {
    override fun toMermaid(): String {
        val self = "${generateId()}[\"Try\"]"
        return "$self--exec-->${mainBlock.toMermaid()}" +
                catchBlocks.withIndex().joinToString { "\n$self-- \"catch[${it.index}]\" -->${it.value.toMermaid()}" } +
                (finallyBlock?.let { "\n$self--finally-->${it.toMermaid()}" } ?: "")
    }
}

data class CatchNode(
    override val position: SourcePosition,
    val valueName: String,
    val catchType: TypeNode,
    val block: BlockNode,
    @ModifyByAnalyzer var type: TypeNode? = null,
) : ASTNode {
    @ModifyByAnalyzer var valueTransformedRefName: String? = null

    override fun toMermaid(): String {
        val self = "${generateId()}[\"Catch (val `$valueName`)\"]"
        return "$self--type-->${catchType.toMermaid()}" +
                "$self--exec-->${block.toMermaid()}"
    }
}

data class WhenSubjectNode(
    override val position: SourcePosition,
    val valueName: String?,
    val declaredType: TypeNode?,
    val value: ASTNode,
    @ModifyByAnalyzer var valueTransformedRefName: String? = null,
    @ModifyByAnalyzer var type: TypeNode? = null,
) : ASTNode {
    fun hasValueDeclaration(): Boolean = valueName != null

    override fun toMermaid(): String {
        val self = "${generateId()}[\"When subject${valueName?.let { " (val `$valueName`)" } ?: ""}\"]"
        return "$self--expr-->${value.toMermaid()}" +
                (declaredType?.let { "\n$self--type-->${it.toMermaid()}" } ?: "")
    }
}

data class WhenConditionNode(
    override val position: SourcePosition,
    val testType: TestType,
    val isNegateResult: Boolean,
    val expression: ASTNode,
    @ModifyByAnalyzer var type: TypeNode? = null,
) : ASTNode {
    @ModifyByAnalyzer var call: FunctionCallNode? = null

    enum class TestType {
        RangeTest, TypeTest, Regular
    }

    override fun toMermaid(): String {
        val self = "${generateId()}[\"When condition; type = $testType\"]"
        return "$self--expr-->${expression.toMermaid()}"
    }
}

data class WhenEntryNode(
    override val position: SourcePosition,
    val conditions: List<WhenConditionNode>,
    val body: BlockNode,
    @ModifyByAnalyzer var bodyType: TypeNode? = null,
) : ASTNode {
    fun isElseCondition(): Boolean = conditions.isEmpty()

    override fun toMermaid(): String {
        val self = "${generateId()}[\"When entry\"]"
        return "$self--expr-->${body.toMermaid()}" +
            conditions.joinToString { "\n$self-->${it.toMermaid()}" }
    }
}

data class WhenNode(
    override val position: SourcePosition,
    val subject: WhenSubjectNode?,
    val entries: List<WhenEntryNode>,
    @ModifyByAnalyzer var type: TypeNode? = null,
) : ASTNode {
    override fun toMermaid(): String {
        val self = "${generateId()}[\"When\"]"
        return entries.withIndex().joinToString("\n") { "$self-- \"entry[${it.index}]\" -->${it.value.toMermaid()}" } +
            (subject?.let { "\n$self--subject-->${it.toMermaid()}" } ?: "")
    }
}

data class LabelNode(
    override val position: SourcePosition,
    val label: String,
) : ASTNode {
    override fun toMermaid(): String {
        val self = "${generateId()}[\"Label '$label'\"]"
        return self
    }
}

data class EnumEntryNode(
    override val position: SourcePosition,
    val name: String,
    val arguments: List<FunctionCallArgumentNode>,
) : ASTNode {
    @ModifyByAnalyzer var call: FunctionCallNode? = null
    override fun toMermaid(): String {
        val self = "${generateId()}[\"Enum '$name'\"]"
        return self + arguments.withIndex().joinToString {
            "\n$self-- \"arg[${it.index}]\" -->${it.value.toMermaid()}"
        }
    }
}

data class ValueParameterDeclarationNode(
    override val position: SourcePosition,
    val name: String,
    val declaredType: TypeNode?,
    @ModifyByAnalyzer var transformedRefName: String? = null,
) : ASTNode {
    @ModifyByAnalyzer
    var inferredType: TypeNode? = null
    val type: TypeNode
        get() = declaredType ?: inferredType
            ?: throw CannotInferTypeException(position, "value parameter type $name")

    override fun toMermaid(): String {
        val self = "${generateId()}[\"Value Parameter '$name'\"]"
        return self + declaredType?.let {
            "\n$self--type-->${it.toMermaid()}"
        }
    }
}

data class ForNode(
    override val position: SourcePosition,
    val variables: List<ValueParameterDeclarationNode>,
    val subject: ASTNode,
    val body: BlockNode,
    val label: LabelNode? = null,
) : ASTNode {
    override fun toMermaid(): String {
        val self = "${generateId()}[\"For\"]"
        return self +
            subject.let { "\n$self--subject-->${it.toMermaid()}" } +
            body.let { "\n$self--body-->${it.toMermaid()}" } +
            variables.withIndex().joinToString("") { "\n$self-- \"var[${it.index}]\" -->${it.value.toMermaid()}" }
    }
}

data class PackageHeaderNode(
    override val position: SourcePosition,
    val segments: List<String>,
) : ASTNode {
    val fqName: String get() = segments.joinToString(".")
    override fun toMermaid(): String = "${generateId()}[\"Package $fqName\"]"
}

data class ImportDirectiveNode(
    override val position: SourcePosition,
    val fqPath: List<String>,
    val isStar: Boolean,
    val alias: String?,
) : ASTNode {
    val fqName: String get() = fqPath.joinToString(".")
    val importedSimpleName: String get() = alias ?: fqPath.last()
    override fun toMermaid(): String = "${generateId()}[\"Import $fqName${if (isStar) ".*" else ""}${alias?.let { " as $it" }.orEmpty()}\"]"
}

data class KotlinFileNode(
    override val position: SourcePosition,
    val moduleId: String,
    val path: String,
    val packageHeader: PackageHeaderNode?,
    val imports: List<ImportDirectiveNode>,
    val declarations: List<ASTNode>,
) : ASTNode {
    val packageName: String get() = packageHeader?.fqName.orEmpty()
    override fun toMermaid(): String = "${generateId()}[\"KotlinFile $moduleId:$path\"]"
}

data class ModuleProgramNode(
    override val position: SourcePosition,
    val files: List<KotlinFileNode>,
    val declarationNodes: List<ASTNode>,
    val orderedTopLevelInitializers: List<ASTNode>,
    val entryExpression: ASTNode? = null,
) : ASTNode {
    override fun toMermaid(): String = "${generateId()}[\"ModuleProgram (${files.size} files)\"]"
}

internal fun astContainsCapturingConstruct(node: ASTNode?): Boolean {
    if (node == null) return false
    return when (node) {
        is LambdaLiteralNode,
        is CallableReferenceNode,
        is ClassDeclarationNode,
        is FunctionDeclarationNode -> true
        is BlockNode -> node.containsCapturingConstruct
        is BinaryOpNode ->
            astContainsCapturingConstruct(node.node1) ||
                astContainsCapturingConstruct(node.node2) ||
                astContainsCapturingConstruct(node.call)
        is UnaryOpNode ->
            astContainsCapturingConstruct(node.node) ||
                astContainsCapturingConstruct(node.call) ||
                astContainsCapturingConstruct(node.indexAssignCall)
        is AssignmentNode ->
            astContainsCapturingConstruct(node.subject) ||
                astContainsCapturingConstruct(node.value) ||
                astContainsCapturingConstruct(node.wholeFunctionCall) ||
                astContainsCapturingConstruct(node.preAssignFunctionCall) ||
                astContainsCapturingConstruct(node.assignFunctionCall)
        is PropertyDeclarationNode ->
            node.accessors != null ||
                node.delegation != null ||
                node.extension != null ||
                astContainsCapturingConstruct(node.initialValue) ||
                astContainsCapturingConstruct(node.delegate)
        is DestructuringDeclarationNode ->
            astContainsCapturingConstruct(node.holder) ||
                node.parts.any { astContainsCapturingConstruct(it) }
        is DeclarationsNode -> node.nodes.any { astContainsCapturingConstruct(it) }
        is FunctionCallNode ->
            astContainsCapturingConstruct(node.operatorInvokeCall) ||
                astContainsCapturingConstruct(node.function) ||
                node.arguments.any { astContainsCapturingConstruct(it.value) }
        is ReturnNode -> astContainsCapturingConstruct(node.value)
        is IfNode ->
            astContainsCapturingConstruct(node.condition) ||
                astContainsCapturingConstruct(node.trueBlock) ||
                astContainsCapturingConstruct(node.falseBlock)
        is WhileNode ->
            astContainsCapturingConstruct(node.condition) ||
                astContainsCapturingConstruct(node.body)
        is DoWhileNode ->
            astContainsCapturingConstruct(node.condition) ||
                astContainsCapturingConstruct(node.body)
        is ForNode ->
            astContainsCapturingConstruct(node.subject) ||
                node.body.containsCapturingConstruct
        is NavigationNode ->
            astContainsCapturingConstruct(node.resolvedPackageTarget) ||
                astContainsCapturingConstruct(node.subject)
        is StringNode -> node.nodes.any { astContainsCapturingConstruct(it) }
        is AsOpNode -> astContainsCapturingConstruct(node.expression)
        is IndexOpNode ->
            astContainsCapturingConstruct(node.subject) ||
                node.arguments.any { astContainsCapturingConstruct(it) } ||
                astContainsCapturingConstruct(node.call)
        is InfixFunctionCallNode ->
            astContainsCapturingConstruct(node.node1) ||
                astContainsCapturingConstruct(node.node2) ||
                astContainsCapturingConstruct(node.call)
        is ElvisOpNode ->
            astContainsCapturingConstruct(node.primaryNode) ||
                astContainsCapturingConstruct(node.fallbackNode)
        is ThrowNode -> astContainsCapturingConstruct(node.value)
        is TryNode ->
            node.mainBlock.containsCapturingConstruct ||
                node.catchBlocks.any { it.block.containsCapturingConstruct } ||
                (node.finallyBlock?.containsCapturingConstruct == true)
        is WhenNode ->
            astContainsCapturingConstruct(node.subject?.value) ||
                node.entries.any { entry ->
                    entry.body.containsCapturingConstruct ||
                        entry.conditions.any { cond ->
                            astContainsCapturingConstruct(cond.expression) ||
                                astContainsCapturingConstruct(cond.call)
                        }
                }
        is ScriptNode -> node.nodes.any { astContainsCapturingConstruct(it) }
        is IntegerNode,
        is LongNode,
        is FloatNode,
        is DoubleNode,
        is UIntNode,
        is ULongNode,
        is BooleanNode,
        is CharNode,
        is StringLiteralNode,
        is NullNode,
        is ValueNode,
        is VariableReferenceNode,
        is ClassMemberReferenceNode,
        is TypeNode,
        is BreakNode,
        is ContinueNode,
        is KPropertyNode,
        is LabelNode,
        is TypeParameterNode,
        is TypeAliasDeclarationNode,
        is ValueParameterDeclarationNode,
        is PackageHeaderNode,
        is ImportDirectiveNode,
        is KotlinFileNode,
        is ModuleProgramNode,
        is EnumEntryNode,
        is ClassInstanceInitializerNode,
        is ClassParameterNode,
        is ClassPrimaryConstructorNode,
        is SecondaryConstructorNode,
        is PropertyAccessorsNode,
        is FunctionValueParameterNode,
        is FunctionCallArgumentNode,
        is CatchNode,
        is WhenConditionNode,
        is WhenEntryNode,
        is WhenSubjectNode -> false
    }
}
