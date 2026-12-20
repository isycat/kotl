package com.sunnychung.lib.multiplatform.kotlite.tooling.v1

/**
 * Narrow, immutable, explicitly versioned checked-body IR snapshot exported by `:interpreter`
 * for downstream native compilers (`:compiler`, `:compiler-embedded`, `:board-pico`, storage
 * verification, and library lowering).
 *
 * Strictly contains immutable Kotlin stdlib & `tooling.v1` value types — zero mutable AST nodes,
 * symbol tables, `ClassDefinition`, or `RuntimeValue` references ever cross module boundaries.
 * Never constructed during live `KotliteInterpreter` script execution.
 */
data class CheckedProgramGraphV1(
    val apiVersion: Int = TOOLING_API_VERSION,
    val programView: CheckedProgramView,
    val functions: List<CheckedFunctionV1>,
    val properties: List<CheckedPropertyV1>,
    val classes: List<CheckedClassV1>,
    val scriptStatements: List<CheckedStmtV1>,
    val entryExpression: CheckedExprV1?,
)

/** Resolved static type representation in `tooling.v1`. */
data class CheckedTypeV1(
    val name: String,
    val arguments: List<CheckedTypeV1> = emptyList(),
    val isNullable: Boolean = false,
    val isFunctionType: Boolean = false,
    val receiverType: CheckedTypeV1? = null,
    val parameterTypes: List<CheckedTypeV1> = emptyList(),
    val returnType: CheckedTypeV1? = null,
) {
    fun descriptiveName(): String {
        if (isFunctionType) {
            val recv = receiverType?.let { "${it.descriptiveName()}." }.orEmpty()
            val params = parameterTypes.joinToString(", ") { it.descriptiveName() }
            val ret = returnType?.descriptiveName() ?: "Unit"
            val core = "$recv($params) -> $ret"
            return if (isNullable) "($core)?" else core
        }
        val args = if (arguments.isEmpty()) "" else arguments.joinToString(", ", "<", ">") { it.descriptiveName() }
        return "$name$args${if (isNullable) "?" else ""}"
    }

    companion object {
        val UNKNOWN: CheckedTypeV1 = CheckedTypeV1("<Unknown>")
        val UNIT: CheckedTypeV1 = CheckedTypeV1("Unit")
        val INT: CheckedTypeV1 = CheckedTypeV1("Int")
        val LONG: CheckedTypeV1 = CheckedTypeV1("Long")
        val FLOAT: CheckedTypeV1 = CheckedTypeV1("Float")
        val DOUBLE: CheckedTypeV1 = CheckedTypeV1("Double")
        val UINT: CheckedTypeV1 = CheckedTypeV1("UInt")
        val ULONG: CheckedTypeV1 = CheckedTypeV1("ULong")
        val BOOLEAN: CheckedTypeV1 = CheckedTypeV1("Boolean")
        val CHAR: CheckedTypeV1 = CheckedTypeV1("Char")
        val STRING: CheckedTypeV1 = CheckedTypeV1("String")
        val NOTHING_NULLABLE: CheckedTypeV1 = CheckedTypeV1("Nothing", isNullable = true)
    }
}

data class CheckedTypeParamV1(
    val name: String,
    val upperBound: CheckedTypeV1?,
)

data class CheckedParamV1(
    val name: String,
    val transformedRefName: String,
    val type: CheckedTypeV1,
    val defaultValue: CheckedExprV1?,
    val isVararg: Boolean,
    val span: SourceSpan,
)

data class CheckedClassParamV1(
    val name: String,
    val transformedRefName: String,
    val type: CheckedTypeV1,
    val isProperty: Boolean,
    val isMutable: Boolean,
    val defaultValue: CheckedExprV1?,
    val visibility: SymbolVisibility,
    val span: SourceSpan,
)

data class CheckedFunctionV1(
    val id: String,
    val transformedRefName: String,
    val moduleId: String,
    val packageName: String,
    val name: String,
    val receiverType: CheckedTypeV1?,
    val typeParameters: List<CheckedTypeParamV1>,
    val parameters: List<CheckedParamV1>,
    val returnType: CheckedTypeV1,
    val modifiers: Set<String>,
    val visibility: SymbolVisibility,
    val isExpressionBody: Boolean,
    val body: CheckedBlockV1?,
    val span: SourceSpan,
)

data class CheckedPropertyV1(
    val id: String,
    val transformedRefName: String,
    val moduleId: String,
    val packageName: String,
    val name: String,
    val receiverType: CheckedTypeV1?,
    val type: CheckedTypeV1,
    val isMutable: Boolean,
    val modifiers: Set<String>,
    val visibility: SymbolVisibility,
    val initialValue: CheckedExprV1?,
    val hasCustomAccessor: Boolean,
    val hasDelegate: Boolean,
    val span: SourceSpan,
)

data class CheckedClassV1(
    val id: String,
    val fqn: String,
    val name: String,
    val moduleId: String,
    val packageName: String,
    val isInterface: Boolean,
    val isData: Boolean,
    val isSealed: Boolean,
    val isEnum: Boolean,
    val isAbstract: Boolean,
    val isOpen: Boolean,
    val isObject: Boolean,
    val visibility: SymbolVisibility,
    val typeParameters: List<CheckedTypeParamV1>,
    val primaryConstructorParams: List<CheckedClassParamV1>,
    val superClassFqn: String?,
    val superInterfaceFqns: List<String>,
    val properties: List<CheckedPropertyV1>,
    val methods: List<CheckedFunctionV1>,
    val enumEntries: List<String>,
    val span: SourceSpan,
)

data class CheckedBlockV1(
    val statements: List<CheckedStmtV1>,
    val returnType: CheckedTypeV1,
    val isExpressionBody: Boolean,
    val span: SourceSpan,
)

data class CheckedForVarV1(
    val name: String,
    val transformedRefName: String,
    val type: CheckedTypeV1,
    val span: SourceSpan,
)

data class CheckedArgV1(
    val index: Int,
    val name: String?,
    val value: CheckedExprV1,
    val span: SourceSpan,
)

data class CheckedWhenConditionV1(
    val testKind: String,
    val isNegated: Boolean,
    val expression: CheckedExprV1?,
    val targetType: CheckedTypeV1?,
    val call: CheckedCallV1?,
    val span: SourceSpan,
)

data class CheckedWhenEntryV1(
    val isElse: Boolean,
    val conditions: List<CheckedWhenConditionV1>,
    val body: CheckedBlockV1,
    val span: SourceSpan,
)

data class CheckedCatchV1(
    val varName: String,
    val varTransformedRefName: String,
    val catchType: CheckedTypeV1,
    val body: CheckedBlockV1,
    val span: SourceSpan,
)

sealed interface CheckedStmtV1 {
    val span: SourceSpan
}

data class CheckedVarDeclV1(
    val name: String,
    val transformedRefName: String,
    val type: CheckedTypeV1,
    val isMutable: Boolean,
    val initialValue: CheckedExprV1?,
    override val span: SourceSpan,
) : CheckedStmtV1

data class CheckedAssignV1(
    val target: CheckedExprV1,
    val operator: String,
    val value: CheckedExprV1,
    val wholeCall: CheckedCallV1?,
    val preAssignCall: CheckedCallV1?,
    val assignCall: CheckedCallV1?,
    override val span: SourceSpan,
) : CheckedStmtV1

data class CheckedReturnV1(
    val value: CheckedExprV1?,
    val label: String,
    override val span: SourceSpan,
) : CheckedStmtV1

data class CheckedBreakV1(
    val label: String,
    override val span: SourceSpan,
) : CheckedStmtV1

data class CheckedContinueV1(
    val label: String,
    override val span: SourceSpan,
) : CheckedStmtV1

data class CheckedWhileV1(
    val condition: CheckedExprV1,
    val body: CheckedBlockV1?,
    val label: String? = null,
    override val span: SourceSpan,
) : CheckedStmtV1

data class CheckedDoWhileV1(
    val condition: CheckedExprV1,
    val body: CheckedBlockV1?,
    val label: String? = null,
    override val span: SourceSpan,
) : CheckedStmtV1

data class CheckedForV1(
    val variables: List<CheckedForVarV1>,
    val subject: CheckedExprV1,
    val body: CheckedBlockV1,
    val label: String? = null,
    override val span: SourceSpan,
) : CheckedStmtV1

data class CheckedExprStmtV1(
    val expr: CheckedExprV1,
    override val span: SourceSpan,
) : CheckedStmtV1

data class CheckedBlockStmtV1(
    val block: CheckedBlockV1,
    override val span: SourceSpan,
) : CheckedStmtV1

data class CheckedUnsupportedStmtV1(
    val nodeKind: String,
    val detail: String,
    override val span: SourceSpan,
) : CheckedStmtV1

sealed interface CheckedExprV1 {
    val type: CheckedTypeV1
    val span: SourceSpan
}

data class CheckedIntLiteralV1(
    val value: Int,
    val radix: Int,
    override val type: CheckedTypeV1 = CheckedTypeV1.INT,
    override val span: SourceSpan,
) : CheckedExprV1

data class CheckedLongLiteralV1(
    val value: Long,
    val radix: Int,
    override val type: CheckedTypeV1 = CheckedTypeV1.LONG,
    override val span: SourceSpan,
) : CheckedExprV1

data class CheckedFloatLiteralV1(
    val value: Float,
    override val type: CheckedTypeV1 = CheckedTypeV1.FLOAT,
    override val span: SourceSpan,
) : CheckedExprV1

data class CheckedDoubleLiteralV1(
    val value: Double,
    override val type: CheckedTypeV1 = CheckedTypeV1.DOUBLE,
    override val span: SourceSpan,
) : CheckedExprV1

data class CheckedUIntLiteralV1(
    val value: UInt,
    val radix: Int,
    override val type: CheckedTypeV1 = CheckedTypeV1.UINT,
    override val span: SourceSpan,
) : CheckedExprV1

data class CheckedULongLiteralV1(
    val value: ULong,
    val radix: Int,
    override val type: CheckedTypeV1 = CheckedTypeV1.ULONG,
    override val span: SourceSpan,
) : CheckedExprV1

data class CheckedBooleanLiteralV1(
    val value: Boolean,
    override val type: CheckedTypeV1 = CheckedTypeV1.BOOLEAN,
    override val span: SourceSpan,
) : CheckedExprV1

data class CheckedCharLiteralV1(
    val value: Char,
    override val type: CheckedTypeV1 = CheckedTypeV1.CHAR,
    override val span: SourceSpan,
) : CheckedExprV1

data class CheckedStringLiteralV1(
    val value: String,
    override val type: CheckedTypeV1 = CheckedTypeV1.STRING,
    override val span: SourceSpan,
) : CheckedExprV1

data class CheckedStringTemplateV1(
    val parts: List<CheckedExprV1>,
    override val type: CheckedTypeV1 = CheckedTypeV1.STRING,
    override val span: SourceSpan,
) : CheckedExprV1

data class CheckedNullLiteralV1(
    override val type: CheckedTypeV1 = CheckedTypeV1.NOTHING_NULLABLE,
    override val span: SourceSpan,
) : CheckedExprV1

data class CheckedVarRefV1(
    val name: String,
    val transformedRefName: String,
    val ownerClassFqn: String?,
    val isPropertyOfThis: Boolean,
    override val type: CheckedTypeV1,
    override val span: SourceSpan,
) : CheckedExprV1

data class CheckedUnaryOpV1(
    val operator: String,
    val operand: CheckedExprV1,
    val operatorCall: CheckedCallV1?,
    override val type: CheckedTypeV1,
    override val span: SourceSpan,
) : CheckedExprV1

data class CheckedBinaryOpV1(
    val operator: String,
    val left: CheckedExprV1,
    val right: CheckedExprV1,
    val operatorCall: CheckedCallV1?,
    val isIeeeEquality: Boolean,
    override val type: CheckedTypeV1,
    override val span: SourceSpan,
) : CheckedExprV1

data class CheckedInfixOpV1(
    val name: String,
    val left: CheckedExprV1,
    val right: CheckedExprV1?,
    val targetType: CheckedTypeV1?,
    val call: CheckedCallV1?,
    override val type: CheckedTypeV1,
    override val span: SourceSpan,
) : CheckedExprV1

data class CheckedElvisV1(
    val primary: CheckedExprV1,
    val fallback: CheckedExprV1,
    override val type: CheckedTypeV1,
    override val span: SourceSpan,
) : CheckedExprV1

data class CheckedAsOpV1(
    val expression: CheckedExprV1,
    val targetType: CheckedTypeV1,
    val isSafe: Boolean,
    override val type: CheckedTypeV1,
    override val span: SourceSpan,
) : CheckedExprV1

data class CheckedIndexOpV1(
    val subject: CheckedExprV1,
    val indices: List<CheckedExprV1>,
    val getCall: CheckedCallV1?,
    override val type: CheckedTypeV1,
    override val span: SourceSpan,
) : CheckedExprV1

data class CheckedNavigationV1(
    val subject: CheckedExprV1,
    val memberName: String,
    val memberTransformedRefName: String?,
    val operator: String,
    val memberKind: String,
    override val type: CheckedTypeV1,
    override val span: SourceSpan,
) : CheckedExprV1

data class CheckedCallV1(
    val calleeKind: String,
    val targetId: String?,
    val functionName: String,
    val transformedRefName: String?,
    val receiver: CheckedExprV1?,
    val ownerTypeName: String?,
    val safeCall: Boolean,
    val arguments: List<CheckedArgV1>,
    val typeArguments: List<CheckedTypeV1>,
    val isSpecialFunction: Boolean,
    override val type: CheckedTypeV1,
    override val span: SourceSpan,
) : CheckedExprV1

data class CheckedIfV1(
    val condition: CheckedExprV1,
    val trueBlock: CheckedBlockV1?,
    val falseBlock: CheckedBlockV1?,
    override val type: CheckedTypeV1,
    override val span: SourceSpan,
) : CheckedExprV1

data class CheckedWhenV1(
    val subjectVarName: String?,
    val subjectTransformedRefName: String?,
    val subjectExpr: CheckedExprV1?,
    val entries: List<CheckedWhenEntryV1>,
    override val type: CheckedTypeV1,
    override val span: SourceSpan,
) : CheckedExprV1

data class CheckedLambdaV1(
    val parameters: List<CheckedParamV1>,
    val body: CheckedBlockV1,
    val capturedRefs: List<String>,
    val label: String?,
    override val type: CheckedTypeV1,
    override val span: SourceSpan,
) : CheckedExprV1

data class CheckedThrowV1(
    val value: CheckedExprV1,
    override val type: CheckedTypeV1 = CheckedTypeV1("Nothing"),
    override val span: SourceSpan,
) : CheckedExprV1

data class CheckedTryV1(
    val mainBlock: CheckedBlockV1,
    val catches: List<CheckedCatchV1>,
    val finallyBlock: CheckedBlockV1?,
    override val type: CheckedTypeV1,
    override val span: SourceSpan,
) : CheckedExprV1

data class CheckedBlockExprV1(
    val block: CheckedBlockV1,
    override val type: CheckedTypeV1,
    override val span: SourceSpan,
) : CheckedExprV1

data class CheckedUnsupportedExprV1(
    val nodeKind: String,
    val detail: String,
    override val type: CheckedTypeV1 = CheckedTypeV1.UNKNOWN,
    override val span: SourceSpan,
) : CheckedExprV1
