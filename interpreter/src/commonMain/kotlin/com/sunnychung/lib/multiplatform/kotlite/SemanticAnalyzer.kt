package com.sunnychung.lib.multiplatform.kotlite

import com.sunnychung.lib.multiplatform.kotlite.error.CannotInferTypeException
import com.sunnychung.lib.multiplatform.kotlite.error.IdentifierClassifier
import com.sunnychung.lib.multiplatform.kotlite.error.OperatorMismatchException
import com.sunnychung.lib.multiplatform.kotlite.error.UnknownTypeException
import com.sunnychung.lib.multiplatform.kotlite.error.SemanticException
import com.sunnychung.lib.multiplatform.kotlite.error.TypeMismatchException
import com.sunnychung.lib.multiplatform.kotlite.extension.emptyToNull
import com.sunnychung.lib.multiplatform.kotlite.extension.isValidNumericLiteralCoercion
import com.sunnychung.lib.multiplatform.kotlite.extension.resolveGenericParameterType
import com.sunnychung.lib.multiplatform.kotlite.extension.resolveGenericParameterTypeArguments
import com.sunnychung.lib.multiplatform.kotlite.extension.resolveGenericParameterTypeToUpperBound
import com.sunnychung.lib.multiplatform.kotlite.extension.unboxRepeatedType
import com.sunnychung.lib.multiplatform.kotlite.extension.unboxTypeParameterType
import com.sunnychung.lib.multiplatform.kotlite.frontend.PackageMemberResolver
import com.sunnychung.lib.multiplatform.kotlite.model.ASTNode
import com.sunnychung.lib.multiplatform.kotlite.model.ImportDirectiveNode
import com.sunnychung.lib.multiplatform.kotlite.model.KotlinFileNode
import com.sunnychung.lib.multiplatform.kotlite.model.ModuleProgramNode
import com.sunnychung.lib.multiplatform.kotlite.model.PackageHeaderNode
import com.sunnychung.lib.multiplatform.kotlite.model.VisibilityModifier
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.LiteralDependencyKind
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.LiteralDependencyRecord
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.LookupKind
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.NegativeLookupRecord
import com.sunnychung.lib.multiplatform.kotlite.model.AnyType
import com.sunnychung.lib.multiplatform.kotlite.model.AsOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.AssignmentNode
import com.sunnychung.lib.multiplatform.kotlite.model.BinaryOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.BlockNode
import com.sunnychung.lib.multiplatform.kotlite.model.BooleanNode
import com.sunnychung.lib.multiplatform.kotlite.model.BreakNode
import com.sunnychung.lib.multiplatform.kotlite.model.CallableType
import com.sunnychung.lib.multiplatform.kotlite.model.CatchNode
import com.sunnychung.lib.multiplatform.kotlite.model.CharNode
import com.sunnychung.lib.multiplatform.kotlite.model.ClassDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.ClassDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.ClassInstance
import com.sunnychung.lib.multiplatform.kotlite.model.ClassInstanceInitializerNode
import com.sunnychung.lib.multiplatform.kotlite.model.ClassMemberReferenceNode
import com.sunnychung.lib.multiplatform.kotlite.model.ClassModifier
import com.sunnychung.lib.multiplatform.kotlite.model.ClassParameterNode
import com.sunnychung.lib.multiplatform.kotlite.model.ClassPrimaryConstructorNode
import com.sunnychung.lib.multiplatform.kotlite.model.ClassTypeNode
import com.sunnychung.lib.multiplatform.kotlite.model.ContinueNode
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionParameter
import com.sunnychung.lib.multiplatform.kotlite.model.DataType
import com.sunnychung.lib.multiplatform.kotlite.model.DoWhileNode
import com.sunnychung.lib.multiplatform.kotlite.model.DoubleNode
import com.sunnychung.lib.multiplatform.kotlite.model.FloatNode
import com.sunnychung.lib.multiplatform.kotlite.model.UIntNode
import com.sunnychung.lib.multiplatform.kotlite.model.ULongNode
import com.sunnychung.lib.multiplatform.kotlite.model.isNonNullFloatingType
import com.sunnychung.lib.multiplatform.kotlite.model.isNonNullUnsignedType
import com.sunnychung.lib.multiplatform.kotlite.model.ElvisOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.EnumEntryNode
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.ExtensionProperty
import com.sunnychung.lib.multiplatform.kotlite.model.TypeParameter
import com.sunnychung.lib.multiplatform.kotlite.model.ScriptExtensionProperty
import com.sunnychung.lib.multiplatform.kotlite.model.FindCallableResult
import com.sunnychung.lib.multiplatform.kotlite.model.ForNode
import com.sunnychung.lib.multiplatform.kotlite.model.FrontendBudgetTracker
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionBodyFormat
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionCallArgumentInfo
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionCallArgumentNode
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionCallNode
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionModifier
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionType
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionTypeNode
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionValueParameterModifier
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionValueParameterNode
import com.sunnychung.lib.multiplatform.kotlite.model.GlobalProperty
import com.sunnychung.lib.multiplatform.kotlite.model.IfNode
import com.sunnychung.lib.multiplatform.kotlite.model.IndexOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.InfixFunctionCallNode
import com.sunnychung.lib.multiplatform.kotlite.model.IntegerNode
import com.sunnychung.lib.multiplatform.kotlite.model.LabelNode
import com.sunnychung.lib.multiplatform.kotlite.model.LambdaLiteralNode
import com.sunnychung.lib.multiplatform.kotlite.model.LongNode
import com.sunnychung.lib.multiplatform.kotlite.model.NavigationNode
import com.sunnychung.lib.multiplatform.kotlite.model.NothingType
import com.sunnychung.lib.multiplatform.kotlite.model.NullNode
import com.sunnychung.lib.multiplatform.kotlite.model.CallableReferenceNode
import com.sunnychung.lib.multiplatform.kotlite.model.DeclarationsNode
import com.sunnychung.lib.multiplatform.kotlite.model.DestructuringDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.argumentParameters
import com.sunnychung.lib.multiplatform.kotlite.model.varargIndexOf
import com.sunnychung.lib.multiplatform.kotlite.model.KPropertyNode
import com.sunnychung.lib.multiplatform.kotlite.model.KPropertyClass
import com.sunnychung.lib.multiplatform.kotlite.model.PropertyDelegation
import com.sunnychung.lib.multiplatform.kotlite.model.ObjectType
import com.sunnychung.lib.multiplatform.kotlite.model.PrimitiveType
import com.sunnychung.lib.multiplatform.kotlite.model.PrimitiveTypeName
import com.sunnychung.lib.multiplatform.kotlite.model.PropertyAccessorsNode
import com.sunnychung.lib.multiplatform.kotlite.model.PropertyDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.PropertyModifier
import com.sunnychung.lib.multiplatform.kotlite.model.PropertyOwnerInfo
import com.sunnychung.lib.multiplatform.kotlite.model.RepeatedType
import com.sunnychung.lib.multiplatform.kotlite.model.ReturnNode
import com.sunnychung.lib.multiplatform.kotlite.model.ScopeType
import com.sunnychung.lib.multiplatform.kotlite.model.ScopeType.Companion.isLoop
import com.sunnychung.lib.multiplatform.kotlite.model.ScriptNode
import com.sunnychung.lib.multiplatform.kotlite.model.SearchFunctionModifier
import com.sunnychung.lib.multiplatform.kotlite.model.SemanticAnalyzerSymbolTable
import com.sunnychung.lib.multiplatform.kotlite.model.SemanticDummyRuntimeValue
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.StringLiteralNode
import com.sunnychung.lib.multiplatform.kotlite.model.StringNode
import com.sunnychung.lib.multiplatform.kotlite.model.SymbolReferenceSet
import com.sunnychung.lib.multiplatform.kotlite.model.SymbolTable
import com.sunnychung.lib.multiplatform.kotlite.model.SymbolTableTypeVisitCache
import com.sunnychung.lib.multiplatform.kotlite.model.ThrowNode
import com.sunnychung.lib.multiplatform.kotlite.model.TryNode
import com.sunnychung.lib.multiplatform.kotlite.model.TypeNode
import com.sunnychung.lib.multiplatform.kotlite.model.TypeParameterNode
import com.sunnychung.lib.multiplatform.kotlite.model.TypeParameterType
import com.sunnychung.lib.multiplatform.kotlite.model.UnaryOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.UnitType
import com.sunnychung.lib.multiplatform.kotlite.model.ValueNode
import com.sunnychung.lib.multiplatform.kotlite.model.ValueParameterDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.VariableReferenceNode
import com.sunnychung.lib.multiplatform.kotlite.model.WhenConditionNode
import com.sunnychung.lib.multiplatform.kotlite.model.WhenEntryNode
import com.sunnychung.lib.multiplatform.kotlite.model.WhenNode
import com.sunnychung.lib.multiplatform.kotlite.model.WhenSubjectNode
import com.sunnychung.lib.multiplatform.kotlite.model.WhileNode
import com.sunnychung.lib.multiplatform.kotlite.model.isNonNullIntegralType
import com.sunnychung.lib.multiplatform.kotlite.model.isNonNullNumberType
import com.sunnychung.lib.multiplatform.kotlite.model.isNonNullNumberTypeOrByte
import com.sunnychung.lib.multiplatform.kotlite.model.typeUpperBoundOrAny
import com.sunnychung.lib.multiplatform.kotlite.util.ClassMemberResolver
import com.sunnychung.lib.multiplatform.kotlite.util.ClassSemanticAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.util.FunctionAndTypes

open class SemanticAnalyzer(val rootNode: ASTNode, val executionEnvironment: ExecutionEnvironment) {
    val builtinSymbolTable = SemanticAnalyzerSymbolTable(scopeLevel = 0, scopeName = ":builtin", scopeType = ScopeType.Script, parentScope = null)
    val symbolTable = SemanticAnalyzerSymbolTable(scopeLevel = 1, scopeName = ":global", scopeType = ScopeType.Script, parentScope = builtinSymbolTable)
    var currentScope = builtinSymbolTable
    var functionDefIndex = 0
    var variableDefIndex = 0
    val symbolRecorders = mutableListOf<SymbolReferenceSet>()

    private var frontendBudget: FrontendBudgetTracker? =
        executionEnvironment.policy.frontendLimits.takeIf { !it.isUnlimited }?.let { FrontendBudgetTracker(it) }
    internal var enforceFrontendBudget: Boolean = false

    internal fun attachSharedFrontendBudget(tracker: FrontendBudgetTracker?) {
        if (tracker != null) {
            frontendBudget = tracker
        }
    }

    // Optional frontend / module-mode hooks. Always null/empty on the live script path.
    internal var activeModuleId: String? = null
    internal var activeFilePath: String? = null
    internal var packageResolver: PackageMemberResolver? = null
    internal var negativeLookupRecorder: ((NegativeLookupRecord) -> Unit)? = null
    internal var literalDependencyRecorder: ((LiteralDependencyRecord) -> Unit)? = null
    internal var onClassFinalized: ((ClassDeclarationNode, ClassDefinition) -> Unit)? = null
    internal var allowReplacePredeclaredClass: Boolean = false
    internal val enclosingClassStack = ArrayDeque<ClassDefinition>()
    internal val literalsReadByFile = mutableMapOf<String, MutableSet<Int>>()

    private fun buildLexicalScopePath(): String {
        val parts = ArrayList<String>(4)
        var s: SymbolTable? = currentScope
        while (s != null && s.scopeLevel > 0) {
            if (s.scopeName != "func") {
                parts.add("${s.scopeName}@${s.scopeLevel}")
            }
            s = s.parentScope
        }
        parts.reverse()
        return if (parts.isEmpty()) ":global" else parts.joinToString("/")
    }

    internal fun recordNegativeLookup(
        kind: LookupKind,
        receiverType: String?,
        name: String,
        winningTargetId: String?,
    ) {
        val recorder = negativeLookupRecorder ?: return
        recorder(
            NegativeLookupRecord(
                file = activeFilePath ?: rootNode.position.filename,
                scopeId = buildLexicalScopePath(),
                kind = kind,
                receiverType = receiverType,
                name = name,
                winningTargetId = winningTargetId,
            )
        )
    }

    private fun extractDottedNavigationChain(node: NavigationNode): List<String>? {
        val segments = ArrayList<String>(4)
        var cur: ASTNode = node
        while (cur is NavigationNode) {
            if (cur.operator != ".") return null
            segments.add(cur.member.name)
            cur = cur.subject
        }
        if (cur !is VariableReferenceNode) return null
        segments.add(cur.variableName)
        segments.reverse()
        return segments
    }

    private fun isShadowedLocalOrSymbol(rootName: String): Boolean =
        currentScope.hasProperty(rootName) || currentScope.findClass(rootName) != null

    internal fun checkClassVisibility(position: SourcePosition, clazz: ClassDefinition) {
        when (clazz.visibility) {
            VisibilityModifier.PUBLIC -> return
            VisibilityModifier.INTERNAL -> {
                if (activeModuleId != null && clazz.declaringModuleId != null && activeModuleId != clazz.declaringModuleId) {
                    throw SemanticException(position, "Cannot access '${clazz.fullQualifiedName}': it is internal in module '${clazz.declaringModuleId}'")
                }
            }
            VisibilityModifier.PRIVATE -> {
                if (activeFilePath != null && clazz.declaringFile != null && activeFilePath != clazz.declaringFile) {
                    throw SemanticException(position, "Cannot access '${clazz.fullQualifiedName}': it is private in '${clazz.declaringFile}'")
                }
            }
            VisibilityModifier.PROTECTED -> {
                if (enclosingClassStack.none { it.isSubclassOf(clazz) }) {
                    throw SemanticException(position, "Cannot access '${clazz.fullQualifiedName}': it is protected")
                }
            }
        }
    }

    internal fun checkDataTypeVisibility(position: SourcePosition, dataType: DataType) {
        when (dataType) {
            is ObjectType -> {
                checkClassVisibility(position, dataType.clazz)
                for (arg in dataType.arguments) {
                    checkDataTypeVisibility(position, arg)
                }
            }
            is FunctionType -> {
                dataType.receiverType?.let { checkDataTypeVisibility(position, it) }
                for (arg in dataType.arguments) {
                    checkDataTypeVisibility(position, arg)
                }
                checkDataTypeVisibility(position, dataType.returnType)
            }
            else -> {}
        }
    }

    internal fun isMemberVisibleFromCurrentContext(
        visibility: VisibilityModifier,
        declaringClass: ClassDefinition,
        receiverClass: ClassDefinition? = null,
    ): Boolean = when (visibility) {
        VisibilityModifier.PUBLIC -> true
        VisibilityModifier.INTERNAL ->
            activeModuleId == null || declaringClass.declaringModuleId == null || activeModuleId == declaringClass.declaringModuleId
        VisibilityModifier.PRIVATE ->
            enclosingClassStack.any { it.fullQualifiedName == declaringClass.fullQualifiedName }
        VisibilityModifier.PROTECTED ->
            enclosingClassStack.any { enc ->
                enc.isSubclassOf(declaringClass) && (receiverClass == null || receiverClass.isSubclassOf(enc))
            }
    }

    internal fun checkMemberVisibility(
        position: SourcePosition,
        memberName: String,
        visibility: VisibilityModifier,
        declaringClass: ClassDefinition,
        receiverClass: ClassDefinition? = null,
    ) {
        if (isMemberVisibleFromCurrentContext(visibility, declaringClass, receiverClass)) return
        when (visibility) {
            VisibilityModifier.PUBLIC -> return
            VisibilityModifier.INTERNAL ->
                throw SemanticException(position, "Cannot access '$memberName' on '${declaringClass.fullQualifiedName}': it is internal in module '${declaringClass.declaringModuleId}'")
            VisibilityModifier.PRIVATE ->
                throw SemanticException(position, "Cannot access '$memberName': it is private in '${declaringClass.fullQualifiedName}'")
            VisibilityModifier.PROTECTED ->
                throw SemanticException(position, "Cannot access '$memberName': it is protected in '${declaringClass.fullQualifiedName}'")
        }
    }

    /** The types stable variables are known to have where the analysis is, by transformed name: Kotlin's smart casts. */
    private var smartCasts: Map<String, TypeNode> = emptyMap()

    private inline fun <R> narrowed(casts: Map<String, TypeNode>, block: () -> R): R {
        if (casts.isEmpty()) return block()
        val before = smartCasts
        smartCasts = before + casts
        try {
            return block()
        } finally {
            smartCasts = before
        }
    }

    /** What [condition] says of stable variables' types where it holds, and where it does not. */
    private fun factsOf(condition: ASTNode?): Pair<Map<String, TypeNode>, Map<String, TypeNode>> {
        val none = emptyMap<String, TypeNode>()
        return when {
            condition is InfixFunctionCallNode && (condition.functionName == "is" || condition.functionName == "!is") -> {
                val name = stableName(condition.node1)
                val type = condition.node2 as? TypeNode
                if (name == null || type == null) {
                    none to none
                } else if (condition.functionName == "is") {
                    mapOf(name to type) to none
                } else {
                    none to mapOf(name to type)
                }
            }
            condition is BinaryOpNode && (condition.operator == "==" || condition.operator == "!=") -> {
                val variable = when {
                    condition.node2 == NullNode -> condition.node1
                    condition.node1 == NullNode -> condition.node2
                    else -> null
                }
                val name = variable?.let(::stableName)
                val type = variable?.type()?.takeIf { it.isNullable }?.copy(isNullable = false)
                if (name == null || type == null) {
                    none to none
                } else if (condition.operator == "!=") {
                    mapOf(name to type) to none
                } else {
                    none to mapOf(name to type)
                }
            }
            condition is BinaryOpNode && condition.operator == "&&" -> (factsOf(condition.node1).first + factsOf(condition.node2).first) to none
            condition is BinaryOpNode && condition.operator == "||" -> none to (factsOf(condition.node1).second + factsOf(condition.node2).second)
            condition is UnaryOpNode && condition.operator == "!" -> factsOf(condition.node).let { (whenTrue, whenFalse) -> whenFalse to whenTrue }
            else -> none to none
        }
    }

    /** The transformed name of [node] where it reads a variable a smart cast holds for: a `val` or a parameter. */
    private fun stableName(node: ASTNode): String? {
        if (node !is VariableReferenceNode || node.variableName == "this" || node.variableName == "super") return null
        val name = node.transformedRefName ?: return null
        val property = currentScope.getPropertyTypeOrNull(node.variableName)?.first ?: return null
        return name.takeIf { !property.isMutable }
    }

    /** Whether [block] always leaves where it is, by `return`, `throw`, `break` or `continue`. */
    private fun BlockNode.jumps(): Boolean = statements.lastOrNull().let { it is ReturnNode || it is ThrowNode || it is BreakNode || it is ContinueNode }

    /** The builders whose lambdas are being read, innermost last: see [BuilderInference]. */
    private val builderInferences = mutableListOf<BuilderInference>()

    private val literalsReadSet = mutableSetOf<Int>()

    /**
     * The source offsets of the number literals whose value, not only whose type, the analysis depended on, such as an
     * `Int` literal assigned to a `Byte`. An analysis can run again with other literal values (see [Interpreter]) only
     * while these literals keep theirs.
     */
    val literalsRead: Set<Int> get() = literalsReadSet

    /** Notes that whether [value] fits [subjectType] depends on the value or target width of the literal it is, if it is one. */
    private fun readLiteralAssignedTo(value: ASTNode?, subjectType: DataType) {
        val targetName = (subjectType as? PrimitiveType)?.typeName ?: return
        val isSignedCoerced = targetName == PrimitiveTypeName.Byte || targetName == PrimitiveTypeName.Short || targetName == PrimitiveTypeName.Long
        val isUnsignedCoerced = targetName == PrimitiveTypeName.UByte || targetName == PrimitiveTypeName.UShort || targetName == PrimitiveTypeName.ULong
        if (!isSignedCoerced && !isUnsignedCoerced) return
        val literal = if (isSignedCoerced) {
            (value as? UnaryOpNode)?.takeIf { it.operator == "+" || it.operator == "-" }?.node ?: value
        } else {
            value
        }
        val pos = when {
            isSignedCoerced && literal is IntegerNode -> literal.position
            isUnsignedCoerced && literal is UIntNode -> literal.position
            else -> null
        } ?: return
        literalsReadSet += pos.index
        val file = activeFilePath ?: pos.filename
        if (file.isNotEmpty()) {
            literalsReadByFile.getOrPut(file) { mutableSetOf() } += pos.index
        }
        val kind = if (targetName == PrimitiveTypeName.Long || targetName == PrimitiveTypeName.ULong) {
            LiteralDependencyKind.TYPE_COERCION
        } else {
            LiteralDependencyKind.RANGE_CHECK
        }
        literalDependencyRecorder?.invoke(
            LiteralDependencyRecord(
                file = file,
                offset = pos.index,
                kind = kind,
                targetType = targetName.name,
            )
        )
    }

    // a cache of common types for optimization. not a must to use them
    val typeRegistry = listOf(
        TypeNode(SourcePosition.NONE, "Any", null, false),
        TypeNode(SourcePosition.NONE, "Byte", null, false),
        TypeNode(SourcePosition.NONE, "Short", null, false),
        TypeNode(SourcePosition.NONE, "Int", null, false),
        TypeNode(SourcePosition.NONE, "Long", null, false),
        TypeNode(SourcePosition.NONE, "Float", null, false),
        TypeNode(SourcePosition.NONE, "Double", null, false),
        TypeNode(SourcePosition.NONE, "UByte", null, false),
        TypeNode(SourcePosition.NONE, "UShort", null, false),
        TypeNode(SourcePosition.NONE, "UInt", null, false),
        TypeNode(SourcePosition.NONE, "ULong", null, false),
        TypeNode(SourcePosition.NONE, "Boolean", null, false),
        TypeNode(SourcePosition.NONE, "String", null, false),
        TypeNode(SourcePosition.NONE, "Char", null, false),
        TypeNode(SourcePosition.NONE, "Unit", null, false),
        TypeNode(SourcePosition.NONE, "Throwable", null, false),
    )
        .flatMap {
            listOf(
                it.name to it,
                "${it.name}?" to it.copy(isNullable = true),
            )
        }
        .let { it + listOf(
            "Null" to TypeNode(SourcePosition.NONE, "Nothing", null, true),
            "Nothing" to TypeNode(SourcePosition.NONE, "Nothing", null, false),
        ) }
        .toMap()

    val supportedOperatorFunctionNames = setOf(
        "unaryPlus",
        "unaryMinus",
        "not",
        "get",
        "set",
        "hasNext",
        "next",
        "iterator",
        "plus",
        "minus",
        "times",
        "div",
        "rem",
        "plusAssign",
        "minusAssign",
        "timesAssign",
        "divAssign",
        "remAssign",
        "compareTo",
        "contains",
        "rangeTo",
        "rangeUntil",
        "getValue",
        "setValue",
        "provideDelegate",
    )

    fun ExtensionProperty.generateTransformedName() {
        this.transformedName = "EP//${this.receiver}/${this.declaredName}/${++functionDefIndex}"
    }

    fun GlobalProperty.generateTransformedName() {
        // the format needs to be friendly to `SymbolTable.findTransformedNameByDeclaredName`
        this.transformedName = "${this.declaredName}/-${++functionDefIndex}"
    }

    init {
        val prepared = executionEnvironment.builtinsForAnalysis
        if (prepared != null) {
            // A program made from a library starts from the library's built-ins as analysed once.
            builtinSymbolTable.declareAllOf(prepared.table)
            builtinSymbolTable.init()
            functionDefIndex = prepared.functionDefIndex
            variableDefIndex = prepared.variableDefIndex
        } else {
            declareBuiltins()
        }
        // A program's own global properties come last, so they never renumber what the library registered.
        executionEnvironment.getProgramGlobalProperties().forEach {
            it.attachToSemanticAnalyzer(this)
            builtinSymbolTable.putPropertyHolder(it.declaredName, it.isMutable, it.accessor)
        }

        symbolTable.init()
        builtinSymbolTable.openTypeCache()

        currentScope = symbolTable
    }

    private fun declareBuiltins() {
        val classes = mutableListOf<ClassDefinition>()
        executionEnvironment.getBuiltinClasses(builtinSymbolTable).forEach {
            builtinSymbolTable.declareClass(SourcePosition.BUILTIN, it)
            it.attachToSemanticAnalyzer(this, isReady = false) // make "ObjectType" resolvable
            classes += it
        }
        builtinSymbolTable.init()

        executionEnvironment.getGlobalProperties(builtinSymbolTable).forEach {
            it.attachToSemanticAnalyzer(this)
            builtinSymbolTable.putPropertyHolder(it.declaredName, it.isMutable, it.accessor)
        }

        executionEnvironment.getExtensionProperties(builtinSymbolTable).forEach {
            it.generateTransformedName()
            builtinSymbolTable.declareExtensionProperty(SourcePosition.BUILTIN, it.transformedName!!, it)
        }
        val libFunctions = executionEnvironment.getBuiltinFunctions(builtinSymbolTable)
        libFunctions.forEach {
            log.d { "Install lib function ${it.receiver?.let { "$it." } ?: ""}${it.name}" }
            it.visit()
        }
        classes.forEach { // do this again after registering functions to make the post-resolution logic works
            it.attachToSemanticAnalyzer(this, isReady = true)
        }
    }

    fun TypeNode.toNullable() = if (isNullable) {
        this
    } else {
        typeRegistry["$name?"] ?: this.copy(isNullable = true)
    }

    fun DataType.toTypeNode(): TypeNode =
        if (this is NothingType) {
            typeRegistry["Null"]!!
        } else if (this !is ObjectType && this !is FunctionType && this !is TypeParameterType) {
            typeRegistry["$name${if (isNullable) "?" else ""}"]!!
        } else if (this is FunctionType) {
            FunctionTypeNode(
                position = SourcePosition.NONE,
                parameterTypes = arguments.map { it.toTypeNode() },
                returnType = returnType.toTypeNode(),
                isNullable = isNullable,
            )
        } else if (this is ObjectType) {
            TypeNode(SourcePosition.NONE, name, arguments.map { it.toTypeNode() }.emptyToNull(), isNullable)
        } else {
            TypeNode(SourcePosition.NONE, name, null, isNullable)
        }

    fun TypeNode.toDataType(): DataType {
        return try {
            currentScope.assertToDataType(this)
        } catch (e: SemanticException) {
            throw e
        } catch (e: UnknownTypeException) {
            throw SemanticException(position, e.message.orEmpty() + didYouMean(e.typeName, currentScope.typeNames()), e)
        } catch (e: RuntimeException) {
//            e.printStackTrace()
            throw SemanticException(position, e.message ?: e.toString(), e)
        }
    }

    fun TypeNode.unboxClassTypeAsCompanion() = if (this is ClassTypeNode) {
        TypeNode(position, "${this.clazz.name}.Companion", this.clazz.arguments, false)
    } else {
        this
    }

    fun DataType.resolveTypeParameterAsUpperBound(): DataType {
        var subjectType = this
        while (subjectType is TypeParameterType) {
            if (subjectType == subjectType.upperBound) {
                throw RuntimeException("subjectType upper bound is itself")
            }
            subjectType = subjectType.upperBound
        }
        return subjectType
    }

    protected fun isLocalAndNotCurrentScope(scopeLevel: Int): Boolean {
        return scopeLevel > 1 && scopeLevel <= (symbolRecorders.lastOrNull()?.scopeLevel ?: currentScope.scopeLevel)
    }

    fun temporarilySwitchToScopeAndRun(scope: SemanticAnalyzerSymbolTable, executable: () -> Unit) {
        val oldScope = currentScope
        currentScope = scope
        try {
            executable()
        } finally {
            currentScope = oldScope
        }
    }

    fun operatorToFunctionName(operator: String) = when (operator) {
        "+" -> "plus"
        "-" -> "minus"
        "*" -> "times"
        "/" -> "div"
        "%" -> "rem"
        "+=" -> "plusAssign"
        "-=" -> "minusAssign"
        "*=" -> "timesAssign"
        "/=" -> "divAssign"
        "%=" -> "remAssign"
        "<", ">", "<=", ">=" -> "compareTo"
        ".." -> "rangeTo"
        "..<" -> "rangeUntil"
        else -> null
    }

    data class Modifier(
        /**
         * This would skip visiting lambdas.
         */
        val isSkipGenerics: Boolean = false,
    )

    fun ASTNode.visit(modifier: Modifier = Modifier()) {
        val budget = if (enforceFrontendBudget) frontendBudget else null
        if (budget != null) {
            budget.chargeAnalysisWork(1L, position)
            budget.enterNesting(position)
        }
        try {
            visitDispatch(modifier = modifier)
        } finally {
            budget?.exitNesting()
        }
    }

    private fun ASTNode.visitDispatch(modifier: Modifier = Modifier()) {
        when (this) {
            is AssignmentNode -> this.visit(modifier = modifier)
            is BinaryOpNode -> this.visit(modifier = modifier)
            is FunctionDeclarationNode -> this.visit(modifier = modifier)
            is FunctionValueParameterNode -> TODO() //this.visit(modifier = modifier)
            is IntegerNode -> {}
            is LongNode -> {}
            is FloatNode -> {}
            is DoubleNode -> {}
            is UIntNode -> {}
            is ULongNode -> {}
            is BooleanNode -> {}
            is NullNode -> {}
            is KPropertyNode -> {}
            is DestructuringDeclarationNode -> {
                holder.visit(modifier = modifier)
                parts.forEach { it.visit(modifier = modifier) }
            }
            is DeclarationsNode -> nodes.forEach { it.visit(modifier = modifier) }
            is CallableReferenceNode -> lambdaOf(this).visit(modifier = modifier)
            is PropertyDeclarationNode -> this.visit(modifier = modifier)
            is ScriptNode -> this.visit(modifier = modifier)
            is TypeNode -> this.visit(modifier = modifier)
            is TypeParameterNode -> TODO()
            is UnaryOpNode -> this.visit(modifier = modifier)
            is VariableReferenceNode -> this.visit(modifier = modifier)
            is FunctionCallArgumentNode -> this.visit(modifier = modifier)
            is FunctionCallNode -> this.visit(modifier = modifier)
            is BlockNode -> this.visit(modifier = modifier)
            is ReturnNode -> this.visit(modifier = modifier)
            is BreakNode -> this.visit(modifier = modifier)
            is ContinueNode -> this.visit(modifier = modifier)
            is IfNode -> this.visit(modifier = modifier)
            is WhileNode -> this.visit(modifier = modifier)
            is DoWhileNode -> this.visit(modifier = modifier)
            is ClassDeclarationNode -> this.visit(modifier = modifier)
            is ClassInstanceInitializerNode -> this.visit(modifier = modifier)
            is ClassMemberReferenceNode -> { /* TODO */ }
            is ClassParameterNode -> this.visit(modifier = modifier)
            is ClassPrimaryConstructorNode -> this.visit(modifier = modifier)
            is NavigationNode -> this.visit(modifier = modifier)
            is IndexOpNode -> this.visit(modifier = modifier)
            is PropertyAccessorsNode -> TODO()
            is ValueNode -> {}
            is StringLiteralNode -> {}
            is StringNode -> this.visit(modifier = modifier)
            is LambdaLiteralNode -> this.visit(modifier = modifier)
            is CharNode -> {}
            is AsOpNode -> this.visit(modifier = modifier)
            is InfixFunctionCallNode -> this.visit(modifier = modifier)
            is ElvisOpNode -> this.visit(modifier = modifier)
            is ThrowNode -> this.visit(modifier = modifier)
            is CatchNode -> this.visit(modifier = modifier)
            is TryNode -> this.visit(modifier = modifier)
            is WhenConditionNode -> this.visit(modifier = modifier)
            is WhenEntryNode -> this.visit(modifier = modifier)
            is WhenNode -> this.visit(modifier = modifier)
            is WhenSubjectNode -> this.visit(modifier = modifier)
            is LabelNode -> TODO()
            is EnumEntryNode -> this.visit(modifier = modifier)
            is ForNode -> this.visit(modifier = modifier)
            is ValueParameterDeclarationNode -> this.visit(modifier = modifier)
            is PackageHeaderNode, is ImportDirectiveNode, is KotlinFileNode, is ModuleProgramNode -> {}
        }
    }

    fun checkPropertyReadAccess(accessNode: ASTNode, name: String): Int {
        if (!currentScope.hasProperty(name)) {
            throw SemanticException(accessNode.position, "`$name` is not declared" + didYouMean(name, currentScope.declaredNames()))
        }
        var scope: SymbolTable = currentScope
        while (!scope.hasProperty(name, isThisScopeOnly = true)) {
            scope = scope.parentScope!!
        }
        return scope.scopeLevel
    }

    fun checkPropertyReadAccessAndGetScopeLevelAndTransformedName(accessNode: ASTNode, name: String): Pair<Int, String> {
        if (!currentScope.hasProperty(name)) {
            throw SemanticException(accessNode.position, "`$name` is not declared" + didYouMean(name, currentScope.declaredNames()))
        }
        var scope: SymbolTable = currentScope
        while (!scope.hasProperty(name, isThisScopeOnly = true)) {
            scope = scope.parentScope!!
        }
        return scope.scopeLevel to
                (scope.transformedSymbolsByDeclaredName[IdentifierClassifier.Property to name]
                    ?: throw SemanticException(
                        accessNode.position,
                        "Transformed symbol of property `$name` cannot be found"
                    )
                )
    }

    /**
     * This method is stateful and modifies data.
     */
    fun checkPropertyWriteAccess(accessNode: ASTNode, name: String): Int {
        if (!currentScope.hasProperty(name)) {
            throw SemanticException(accessNode.position, "`$name` is not declared" + didYouMean(name, currentScope.declaredNames()))
        }
        var scope: SymbolTable = currentScope
        while (!scope.hasProperty(name, isThisScopeOnly = true)) {
            scope = scope.parentScope!!
        }

        val propertyType = scope.getPropertyType(name).first
        if (!propertyType.isMutable && scope.hasAssignedInThisScope(name)) {
            throw SemanticException(accessNode.position, "`$name` is a `val`, which cannot be reassigned: declare it with `var`")
        }
        scope.assign(name, SemanticDummyRuntimeValue(propertyType.type))

        return scope.scopeLevel
    }

    fun findExtensionFunction(receiverType: DataType, functionName: String): FunctionDeclarationNode? {
//        return if (receiverType is ObjectType) {
//            val clazz = receiverType.clazz
//            currentScope.findExtensionFunction("${clazz.fullQualifiedName}/${functionName}")
//        } else {
//            currentScope.findExtensionFunction("${receiverType.name}/${functionName}")
//        }
        return currentScope.findExtensionFunctions(receiverType, functionName).firstOrNull()?.first
    }

    fun ScriptNode.visit(modifier: Modifier = Modifier()) {
        nodes.forEach { it.visit(modifier = modifier) }
    }

    fun TypeNode.visit(modifier: Modifier = Modifier()) {
        val resolved = try {
            currentScope.typeNodeToDataType(this)
        } catch (e: UnknownTypeException) {
            throw SemanticException(position, e.message.orEmpty() + didYouMean(e.typeName, currentScope.typeNames()))
        } catch (e: RuntimeException) {
            throw SemanticException(position, e.message ?: e.toString() ?: "")
        }
            ?: throw SemanticException(position, "Unknown type `${this.descriptiveName()}`")
        checkDataTypeVisibility(position, resolved)
        if (resolved is ObjectType) {
            recordNegativeLookup(LookupKind.CLASS, null, name, resolved.clazz.fullQualifiedName)
        } else {
            recordNegativeLookup(LookupKind.CLASS, null, name, resolved.name)
        }
    }

    fun UnaryOpNode.visit(modifier: Modifier = Modifier()) {
        node!!.visit(modifier = modifier)
        if (operator in setOf("pre++", "pre--", "post++", "post--") && node is VariableReferenceNode) {
            checkPropertyWriteAccess(this, (node as VariableReferenceNode).variableName)
        }
        val functionName = UNARY_OPERATOR_FUNCTIONS[operator]
        if (functionName != null) {
            val subjectType = node!!.type(ResolveTypeModifier(isSkipGenerics = true))
            val subjectDataType = subjectType.toDataType().unboxTypeParameterType().unboxRepeatedType(currentScope)
            val isBuiltinUnary = when (operator) {
                "+", "-" -> subjectDataType.isNonNullNumberType()
                "!" -> subjectDataType.`is`(PrimitiveTypeName.Boolean, isNullable = false)
                else -> false
            }
            if (!isBuiltinUnary) {
                if (currentScope.findMatchingCallables(
                        currentSymbolTable = currentScope,
                        originalName = functionName,
                        receiverType = subjectDataType,
                        arguments = emptyList(),
                        modifierFilter = SearchFunctionModifier.OperatorFunctionOnly,
                    ).isNotEmpty()
                ) {
                    call = FunctionCallNode(
                        function = NavigationNode(position, node!!, ".", ClassMemberReferenceNode(position, functionName)),
                        arguments = emptyList(),
                        declaredTypeArguments = emptyList(),
                        position = position,
                        modifierFilter = SearchFunctionModifier.OperatorFunctionOnly,
                    ).also { it.visit(modifier = modifier) }
                } else {
                    throw SemanticException(position, "Unary operator `$operator` is not applicable to type `${subjectDataType.descriptiveName}`")
                }
            }
        } else if (operator in setOf("pre++", "pre--", "post++", "post--")) {
            val subjectDataType = node!!.type(ResolveTypeModifier(isSkipGenerics = true)).toDataType().unboxTypeParameterType().unboxRepeatedType(currentScope)
            if (!subjectDataType.isNonNullNumberType() && !subjectDataType.isNonNullUnsignedType() && !subjectDataType.`is`(PrimitiveTypeName.Char, isNullable = false)) {
                throw SemanticException(position, "Operator `$operator` is not applicable to type `${subjectDataType.descriptiveName}`")
            }
        }
    }

    fun BinaryOpNode.visit(modifier: Modifier = Modifier()) {
        if (hasFunctionCall != null) {
            return
        }

        node1.visit(modifier = modifier)
        // `x != null && x > 0`: the right of `&&` is read where the left holds, of `||` where it does not.
        val casts = when (operator) {
            "&&" -> factsOf(node1).first
            "||" -> factsOf(node1).second
            else -> emptyMap()
        }
        narrowed(casts) { node2.visit(modifier = modifier) }
        val functionName = if (operator in setOf("+", "-", "*", "/", "%", "<", ">", "<=", ">=", "..", "..<")) {
            operatorToFunctionName(operator)
        } else null
        val node1Type = node1.type(ResolveTypeModifier(isSkipGenerics = true)).toDataType()
        val node2Type = node2.type(ResolveTypeModifier(isSkipGenerics = true)).toDataType()
        if (functionName != null && currentScope.findMatchingCallables(
                currentSymbolTable = currentScope,
                originalName = functionName,
                receiverType = node1Type,
                arguments = listOf(FunctionCallArgumentInfo(name = null, type = node2Type)),
                modifierFilter = SearchFunctionModifier.OperatorFunctionOnly,
            ).isNotEmpty()
        ) {
            call = FunctionCallNode(
                function = NavigationNode(position, node1, ".", ClassMemberReferenceNode(position, functionName)),
                arguments = listOf(FunctionCallArgumentNode(position = node2.position, index = 0, value = node2)),
                declaredTypeArguments = emptyList(),
                position = position,
                modifierFilter = SearchFunctionModifier.OperatorFunctionOnly,
            ).also { it.visit(modifier = modifier) }
            hasFunctionCall = true
        } else {
            hasFunctionCall = false
        }
        type()
    }

    /**
     * Quoted from Kotlin official documentation:
     *
     * For the assignment operations, for example a += b, the compiler performs the following steps:
     *
     *     If the function from the right column is available:
     *
     *         If the corresponding binary function (that means plus() for plusAssign()) is available too, a is a mutable variable, and the return type of plus is a subtype of the type of a, report an error (ambiguity).
     *
     *         Make sure its return type is Unit, and report an error otherwise.
     *
     *         Generate code for a.plusAssign(b).
     *
     *     Otherwise, try to generate code for a = a + b (this includes a type check: the type of a + b must be a subtype of a).
     */
    fun AssignmentNode.visit(modifier: Modifier = Modifier()) {
        if (subject !is VariableReferenceNode && subject !is NavigationNode && subject !is IndexOpNode) {
            throw SemanticException(position, "$subject cannot be assigned")
        }

        fun visitSubject(isRead: Boolean, isWrite: Boolean) {
            when (subject) {
                is VariableReferenceNode -> {
                    if (isRead) {
                        subject.visit(modifier = modifier)
                    }
                    if (isWrite) {
                        val variableName = subject.variableName
                        val l = checkPropertyWriteAccess(this, variableName)
                        if (transformedRefName == null) {
                            transformedRefName = "$variableName/$l"
                        }
                    }
                }
                is NavigationNode -> {
                    if (isWrite) {
                        subject.visit(modifier = modifier, isCheckWriteAccess = true)
                    }
                }
                is IndexOpNode -> {
                    subject.visit(modifier = modifier, isWriteOnly = isWrite && operator == "=")
                    if (isWrite) {
                        assignFunctionCall = FunctionCallNode(
                            /**
                             * e.g. `x[0] = v`, subject == x[0], subject.subject == x
                             */
                            function = NavigationNode(
                                position,
                                subject.subject,
                                ".",
                                ClassMemberReferenceNode(position, "set")
                            ),
                            arguments = subject.arguments.mapIndexed { index, it ->
                                FunctionCallArgumentNode(position = it.position, index = index, value = it)
                            } + listOf(
                                FunctionCallArgumentNode(
                                    position = value.position,
                                    index = subject.arguments.size,
                                    value = value
                                )
                            ),
                            declaredTypeArguments = emptyList(),
                            position = position,
                            modifierFilter = SearchFunctionModifier.OperatorFunctionOnly,
                        )
                        assignFunctionCall!!.visit(modifier)
                    }
                }
                else -> throw SemanticException(position, "$subject cannot be assigned")
            }
        }
        if (operator == "=" && subject is IndexOpNode) {
            subject.visit(modifier = modifier, isWriteOnly = true)
            value.visit(modifier = modifier)
            assignFunctionCall = FunctionCallNode(
                function = NavigationNode(
                    position,
                    subject.subject,
                    ".",
                    ClassMemberReferenceNode(position, "set")
                ),
                arguments = subject.arguments.mapIndexed { index, it ->
                    FunctionCallArgumentNode(position = it.position, index = index, value = it)
                } + listOf(
                    FunctionCallArgumentNode(
                        position = value.position,
                        index = subject.arguments.size,
                        value = value
                    )
                ),
                declaredTypeArguments = emptyList(),
                position = position,
                modifierFilter = SearchFunctionModifier.OperatorFunctionOnly,
            )
            assignFunctionCall!!.visit(modifier)
            return
        }
        if (operator == "=") {
            visitSubject(isRead = true, isWrite = true)
        } else {
            visitSubject(isRead = true, isWrite = false)
        }
        val subjectRawType = subject.type()
        val subjectType = subjectRawType.toDataType()

        if (operator == "=" && subjectRawType is FunctionTypeNode && value is LambdaLiteralNode) {
            value.parameterTypesUpperBound = subjectRawType.parameterTypes
            value.returnTypeUpperBound = subjectRawType.returnType
            value.receiverType = subjectRawType.receiverType
        }
        if (operator == "=") expect(value, subjectRawType)

        value.visit(modifier = modifier)
        val valueType = value.type().toDataType()

        val preAssignOperator = operator.removeSuffix("=")
        val preAssignFunctionName = operatorToFunctionName(preAssignOperator)
        val operatorFunctionName = operatorToFunctionName(operator)
        var isPreAssignFunctionAvailable = false

        val subjectTypeWithErasedGenerics = (subjectType as? ObjectType)?.asTypeWithErasedTypeParameters(currentScope) ?: subjectType

        if (operator in setOf("+=", "-=", "*=", "/=", "%=")) {
            isPreAssignFunctionAvailable = currentScope.findMatchingCallables(
                currentSymbolTable = currentScope,
                originalName = preAssignFunctionName!!,
                receiverType = subjectTypeWithErasedGenerics,
                arguments = listOf(FunctionCallArgumentInfo(name = null, type = valueType)),
                modifierFilter = SearchFunctionModifier(
                    typeFilter = SearchFunctionModifier.Type.OperatorFunctionOnly,
                    returnType = subjectTypeWithErasedGenerics
                ),
            ).isNotEmpty()

            if (currentScope.findMatchingCallables(
                    currentSymbolTable = currentScope,
                    originalName = operatorFunctionName!!,
                    receiverType = subjectTypeWithErasedGenerics,
                    arguments = listOf(FunctionCallArgumentInfo(name = null, type = valueType)),
                    modifierFilter = SearchFunctionModifier(
                        typeFilter = SearchFunctionModifier.Type.OperatorFunctionOnly,
                        returnType = UnitType()
                    ),
                ).isNotEmpty()
            ) {
                if (isPreAssignFunctionAvailable) {
                    // TODO check for whether `subject` is mutable before throwing exception
                    throw SemanticException(position, "Both `$operatorFunctionName` and `$preAssignFunctionName` operator functions are available. The call is ambiguous.")
                }
                wholeFunctionCall = FunctionCallNode(
                    function = NavigationNode(position, subject, ".", ClassMemberReferenceNode(position, operatorFunctionName)),
                    arguments = listOf(FunctionCallArgumentNode(position = value.position, index = 0, value = value)),
                    declaredTypeArguments = emptyList(),
                    position = position,
                    modifierFilter = SearchFunctionModifier(
                        typeFilter = SearchFunctionModifier.Type.OperatorFunctionOnly,
                        returnType = UnitType()
                    ),
                ).also { it.visit(modifier = modifier) }
                return // the subject can be immutable
            }
        }

        // check for subject is mutable
        if (operator != "=") {
            visitSubject(isRead = false, isWrite = true)
        }

        if (operator in setOf("+=", "-=", "*=", "/=", "%=")) {
            if (isPreAssignFunctionAvailable) {
                preAssignFunctionCall = FunctionCallNode(
                    function = NavigationNode(position, subject, ".", ClassMemberReferenceNode(position, preAssignFunctionName!!)),
                    arguments = listOf(FunctionCallArgumentNode(position = value.position, index = 0, value = value)),
                    declaredTypeArguments = emptyList(),
                    position = position,
                    modifierFilter = SearchFunctionModifier.OperatorFunctionOnly,
                ).also { it.visit(modifier = modifier) }
                return
            }

            if (operator == "+=" && subjectType isPrimitiveTypeOf PrimitiveTypeName.String) {
                return // string can concat anything
            }
            if (subjectType.isNonNullUnsignedType()) {
                if (!valueType.isNonNullUnsignedType()) {
                    throw TypeMismatchException(position, "non-null unsigned number type", valueType.nameWithNullable)
                }
                if (subjectType isPrimitiveTypeOf PrimitiveTypeName.ULong) {
                    return
                }
                if (subjectType isPrimitiveTypeOf PrimitiveTypeName.UInt && !(valueType isPrimitiveTypeOf PrimitiveTypeName.ULong)) {
                    return
                }
                throw TypeMismatchException(value.start(), subjectType.nameWithNullable, if (valueType isPrimitiveTypeOf PrimitiveTypeName.ULong) "ULong" else "UInt")
            }
            if (!subjectType.isNonNullNumberType()) {
                throw SemanticException(position, "Missing `$operatorFunctionName` or `$preAssignFunctionName` operator function for type ${subjectType.descriptiveName}")
            }
            if (!valueType.isNonNullNumberType()) {
                throw TypeMismatchException(position, "non-null number type", valueType.nameWithNullable)
            }
            if (subjectType isPrimitiveTypeOf PrimitiveTypeName.Double) {
                return // ok
            }
            if (subjectType isPrimitiveTypeOf PrimitiveTypeName.Float && !(valueType isPrimitiveTypeOf PrimitiveTypeName.Double)) {
                return // ok
            }
            if (subjectType isPrimitiveTypeOf PrimitiveTypeName.Long && valueType.isNonNullIntegralType()) {
                return // ok
            }
            if (subjectType isPrimitiveTypeOf PrimitiveTypeName.Int && valueType.isNonNullIntegralType() && !(valueType isPrimitiveTypeOf PrimitiveTypeName.Long)) {
                return // ok
            }
            // Byte/Short arithmetic widens to Int in Kotlin and cannot compound-assign back to Byte/Short.
            if (subjectType isPrimitiveTypeOf PrimitiveTypeName.Byte || subjectType isPrimitiveTypeOf PrimitiveTypeName.Short) {
                throw TypeMismatchException(value.start(), subjectType.nameWithNullable, "Int")
            }
        }

        readLiteralAssignedTo(value, subjectType)
        if (isValidNumericLiteralCoercion(value, subjectType)) {
            return
        }

        if (!subjectType.isAssignableFrom(valueType)) {
            throw TypeMismatchException(value.start(), subjectType.nameWithNullable, valueType.nameWithNullable)
        }
    }

    fun evaluateAndRegisterReturnType(node: ASTNode) {
        fun setOfAllTypeNodes(type: TypeNode): Set<TypeNode> {
            return mutableSetOf(type) + (type.arguments?.flatMap { setOfAllTypeNodes(it) } ?: emptyList())
        }

        val type = node.type()
        if (symbolRecorders.isNotEmpty()) {
            val symbols = symbolRecorders.last()
            val typesToResolve = setOfAllTypeNodes(type)
            typesToResolve.forEach {
                val find = currentScope.findClass(it.name)
                if (find != null && isLocalAndNotCurrentScope(find.second.scopeLevel)) {
                    symbols.classes += find.first.fullQualifiedName
                } else {
                    val find = currentScope.findTypeAlias(it.name)
                    if (find != null && isLocalAndNotCurrentScope(find.second.scopeLevel)) {
                        symbols.typeAlias += it.name
                    }
                }
            }
        }
    }

    fun PropertyDeclarationNode.visit(
        modifier: Modifier = Modifier(),
        isVisitInitialValue: Boolean = true,
        isClassProperty: Boolean = false,
        scopeLevel: Int = currentScope.scopeLevel,
        isPredeclaredTopLevel: Boolean = false,
    ) {
        if (delegate != null) {
            visitDelegated(modifier, isClassProperty, isPredeclaredTopLevel)
            return
        }
        if (receiver != null && accessors != null && !isClassProperty) {
            visitExtension(modifier)
            return
        }
        if (declaredModifiers.contains(PropertyModifier.override)) {
            inferredModifiers += PropertyModifier.open
        }
        if (isVisitInitialValue) {
            if (declaredType is FunctionTypeNode && initialValue is LambdaLiteralNode) {
                initialValue.parameterTypesUpperBound = declaredType.parameterTypes
                initialValue.returnTypeUpperBound = declaredType.returnType
                initialValue.receiverType = declaredType.receiverType
            }
            expect(initialValue, declaredType)
            initialValue?.visit(modifier = modifier)
            requireValue(initialValue)
        }
        if (!isPredeclaredTopLevel && currentScope.hasProperty(name = name, isThisScopeOnly = true)) {
            throw SemanticException(position, "`$name` is already declared")
        }
        if (!isClassProperty && accessors != null) {
            throw SemanticException(position, "Only class member properties can define custom accessors")
        }
        if (isVisitInitialValue && accessors != null) {
            accessors.getter?.visit(modifier = modifier)
            accessors.setter?.visit(modifier = modifier)
        }
        if (initialValue != null) {
            val valueType = initialValue.type().toDataType()
            if (declaredType == null) {
                inferredType = initialValue.type()
            }
            val subjectType = type.toDataType()
            readLiteralAssignedTo(initialValue, subjectType)
            if (isValidNumericLiteralCoercion(initialValue, subjectType)) {
                // ok
            } else if (!subjectType.isAssignableFrom(valueType) && subjectType != valueType) {
                throw TypeMismatchException(initialValue.start(), subjectType.descriptiveName, valueType.descriptiveName)
            }
        } else if (declaredType == null) {
            // `val x get() = 3`: the getter, an expression, gives the type.
            inferredType = accessors?.getter?.inferredReturnType
                ?: throw SemanticException(position, "Type cannot be inferred for property `$name`")
        }
        if (!isPredeclaredTopLevel) {
            currentScope.declareProperty(position = position, name = name, type = type, isMutable = isMutable)
            if (initialValue != null) {
                if (accessors != null) {
                    throw SemanticException(position, "Property `$name` with an initial value cannot have custom accessors")
                }

                currentScope.assign(name, SemanticDummyRuntimeValue(currentScope.getPropertyType(name).first.type))
            }
            transformedRefName = "$name/${++variableDefIndex}"
            currentScope.registerTransformedSymbol(position, IdentifierClassifier.Property, transformedRefName!!, name)
        } else {
            if (initialValue != null && accessors != null) {
                throw SemanticException(position, "Property `$name` with an initial value cannot have custom accessors")
            }
            if (transformedRefName == null) {
                transformedRefName = "$name/${++variableDefIndex}"
            }
        }

        evaluateAndRegisterReturnType(this)
    }

    /**
     * `val Int.twice: Int get() = this * 2`, a script's extension property: its getter, and setter for a `var`, are
     * extension functions of the receiver, and the property, found as the provided ones are, calls them.
     */
    private fun PropertyDeclarationNode.visitExtension(modifier: Modifier) {
        val receiver = receiver!!
        val type = declaredType ?: throw SemanticException(position, "Extension property `$name` must declare its type")
        if (initialValue != null) throw SemanticException(position, "Extension property `$name` cannot have an initial value")
        val getterBody = accessors!!.getter?.body ?: throw SemanticException(position, "Extension property `$name` must have a getter")
        if (isMutable && accessors.setter == null) throw SemanticException(position, "Extension property `$name` must have a setter")
        val getter = FunctionDeclarationNode(
            position = position,
            name = "get-$name",
            receiver = receiver,
            declaredReturnType = type,
            valueParameters = emptyList(),
            body = getterBody,
            typeParameters = typeParameters,
        )
        getter.visit(modifier = modifier)
        val setter = accessors.setter?.let { written ->
            FunctionDeclarationNode(
                position = written.position,
                name = "set-$name",
                receiver = receiver,
                declaredReturnType = TypeNode(written.position, "Unit", null, false),
                valueParameters = written.valueParameters.map { it.copy(declaredType = it.declaredType ?: type) },
                body = written.body,
                typeParameters = typeParameters,
            ).also { it.visit(modifier = modifier) }
        }
        fun typeArgumentsOf(typeArgs: Map<String, DataType>): Array<TypeNode> =
            typeParameters.map { typeArgs[it.name]?.toTypeNode() ?: TypeNode(position, "Any", null, true) }.toTypedArray()
        val property = ExtensionProperty(
            declaredName = name,
            typeParameters = typeParameters.map { TypeParameter(it.name, it.typeUpperBound?.descriptiveName()) },
            receiver = receiver.descriptiveName(),
            type = type.descriptiveName(),
            getter = { interpreter, subject, typeArgs ->
                interpreter.evalClassMemberAnyFunctionCall(position, subject, getter, emptyArray(), typeArgumentsOf(typeArgs))
            },
            setter = setter?.let { function ->
                { interpreter, subject, value, typeArgs ->
                    interpreter.evalClassMemberAnyFunctionCall(position, subject, function, arrayOf(value), typeArgumentsOf(typeArgs))
                }
            },
        )
        property.generateTransformedName()
        currentScope.declareExtensionProperty(position, property.transformedName!!, property)
        extension = ScriptExtensionProperty(getter, setter, property)
    }

    /**
     * `val name by delegate`, as Kotlin defines it: the delegate, or what its `provideDelegate(thisRef, property)`
     * operator gives where it has one, is kept in a property no script can name; reading the property calls that
     * object's `getValue(thisRef, property)` operator, and writing a `var` calls `setValue(thisRef, property, value)`.
     * The property's type is what `getValue` returns, unless one is declared.
     */
    private fun PropertyDeclarationNode.visitDelegated(modifier: Modifier, isClassProperty: Boolean, isPredeclaredTopLevel: Boolean = false) {
        if (isClassProperty || receiver != null) {
            throw SemanticException(position, "Only top-level and local properties can be delegated")
        }
        if (!isPredeclaredTopLevel && currentScope.hasProperty(name = name, isThisScopeOnly = true)) {
            throw SemanticException(position, "`$name` is already declared")
        }
        val delegate = delegate!!
        delegate.visit(modifier = modifier)
        val property = KPropertyNode(position, name)
        fun call(subject: ASTNode, operator: String, vararg extra: ASTNode) = FunctionCallNode(
            function = NavigationNode(position, subject, ".", ClassMemberReferenceNode(position, operator)),
            arguments = (listOf(NullNode, property) + extra).mapIndexed { index, value ->
                FunctionCallArgumentNode(position = position, index = index, value = value)
            },
            declaredTypeArguments = emptyList(),
            position = position,
            modifierFilter = SearchFunctionModifier.OperatorFunctionOnly,
        )
        val delegateType = delegate.type().toDataType()
        val isProvided = currentScope.findMatchingCallables(
            currentSymbolTable = currentScope,
            originalName = "provideDelegate",
            receiverType = (delegateType as? ObjectType)?.asTypeWithErasedTypeParameters(currentScope) ?: delegateType,
            arguments = listOf(NullNode, property).map { FunctionCallArgumentInfo(name = null, type = it.type().toDataType()) },
            modifierFilter = SearchFunctionModifier.OperatorFunctionOnly,
        ).isNotEmpty()
        val holder = PropertyDeclarationNode(
            position = position,
            name = "$name\$delegate",
            declaredModifiers = emptySet(),
            typeParameters = emptyList(),
            receiver = null,
            declaredType = null,
            isMutable = false,
            initialValue = if (isProvided) call(delegate, "provideDelegate") else delegate,
        )
        // The delegate expression is visited once, here; the holder visits only the provideDelegate call around it.
        holder.visit(modifier = modifier, isVisitInitialValue = isProvided)
        if (!isProvided) holder.inferredType = delegate.type()
        val getValue = call(VariableReferenceNode(position, holder.name), "getValue").also { it.visit(modifier = modifier) }
        val valueType = getValue.type()
        if (declaredType != null) {
            val subjectType = declaredType.toDataType()
            if (!subjectType.isAssignableFrom(valueType.toDataType())) {
                throw TypeMismatchException(position, subjectType.descriptiveName, valueType.toDataType().descriptiveName)
            }
        } else {
            inferredType = valueType
        }
        val assigned = if (isMutable) {
            PropertyDeclarationNode(
                position = position,
                name = "$name\$value",
                declaredModifiers = emptySet(),
                typeParameters = emptyList(),
                receiver = null,
                declaredType = type,
                isMutable = true,
                initialValue = null,
            ).also { it.visit(modifier = modifier) }
        } else {
            null
        }
        val setValue = assigned?.let {
            call(VariableReferenceNode(position, holder.name), "setValue", VariableReferenceNode(position, it.name))
                .also { setter -> setter.visit(modifier = modifier) }
        }
        delegation = PropertyDelegation(holder = holder, getValue = getValue, assigned = assigned, setValue = setValue)

        if (!isPredeclaredTopLevel) {
            currentScope.declareProperty(position = position, name = name, type = type, isMutable = isMutable)
            currentScope.assign(name, SemanticDummyRuntimeValue(currentScope.getPropertyType(name).first.type))
            transformedRefName = "$name/${++variableDefIndex}"
            currentScope.registerTransformedSymbol(position, IdentifierClassifier.Property, transformedRefName!!, name)
        } else if (transformedRefName == null) {
            transformedRefName = "$name/${++variableDefIndex}"
        }
        evaluateAndRegisterReturnType(this)
    }

    /**
     * A reference as the lambda Kotlin defines it: `::f` is `{ a, b -> f(a, b) }`, `T::f` is `{ t, a -> t.f(a) }`, and
     * `T::p` is `{ t -> t.p }`. The function must be the only one of its name; a parameter whose type names a type
     * parameter of the function is inferred from where the reference is used, as a lambda's would be.
     */
    private fun lambdaOf(reference: CallableReferenceNode): LambdaLiteralNode = reference.lambda ?: with(reference) {
        val functions = if (receiver == null) {
            currentScope.findFunctionsByOriginalName(name).map { it.first }
        } else {
            // The lookup throws where the type has no function of the name: then the name is a property's.
            runCatching { currentScope.findFunctionOrExtensionFunctionIncludingSuperclassesByDeclaredName(receiver!!, name).toList() }
                .getOrDefault(emptyList())
        }.distinct()
        if (functions.size > 1) {
            throw SemanticException(position, "`$name` has ${functions.size} overloads, and a reference to one of them is not supported yet")
        }
        val function = functions.singleOrNull()
        if (function == null && receiver == null) {
            throw SemanticException(position, "Function `$name` is not declared")
        }
        val typeParameters = function?.typeParameters.orEmpty().map { it.name }.toSet()
        fun TypeNode.namesTypeParameter(): Boolean = name in typeParameters || arguments.orEmpty().any { it.namesTypeParameter() }
        val subject = receiver?.let { FunctionValueParameterNode(position, "receiver$${position.index}", it, null, emptySet()) }
        val parameters = function?.valueParameters.orEmpty().mapIndexed { index, parameter ->
            FunctionValueParameterNode(
                position = position,
                name = "argument$${position.index}$$index",
                declaredType = parameter.declaredType?.takeUnless { it.namesTypeParameter() },
                defaultValue = null,
                modifiers = emptySet(),
            )
        }
        val target: ASTNode = subject?.let {
            NavigationNode(position, VariableReferenceNode(position, it.name), ".", ClassMemberReferenceNode(position, name))
        } ?: VariableReferenceNode(position, name)
        val body = if (function == null) {
            target
        } else {
            FunctionCallNode(
                function = target,
                arguments = parameters.mapIndexed { index, it -> FunctionCallArgumentNode(position, index, value = VariableReferenceNode(position, it.name)) },
                declaredTypeArguments = emptyList(),
                position = position,
            )
        }
        LambdaLiteralNode(
            position = position,
            declaredValueParameters = listOfNotNull(subject) + parameters,
            body = BlockNode(listOf(body), position, ScopeType.FunctionBlock, FunctionBodyFormat.Lambda),
            label = null,
        ).also { lambda = it }
    }

    fun VariableReferenceNode.visit(modifier: Modifier = Modifier()) {
        if (!currentScope.hasProperty(variableName)) {
            currentScope.findClass(variableName)?.let { (clazz, _) ->
                checkClassVisibility(position, clazz)
                recordNegativeLookup(LookupKind.CLASS, null, variableName, clazz.fullQualifiedName)
                return
            }
        }
        val (l, transformedName) = checkPropertyReadAccessAndGetScopeLevelAndTransformedName(this, variableName)
        recordNegativeLookup(LookupKind.PROPERTY, null, variableName, transformedName)
        if (variableName != "this" && variableName != "super" && transformedRefName == null) {
            transformedRefName = transformedName
            currentScope.findPropertyOwner(transformedRefName!!)?.let {
                ownerRef = it
            }
            if (symbolRecorders.isNotEmpty() && isLocalAndNotCurrentScope(l)) {
                val symbols = symbolRecorders.last()
                symbols.properties += ownerRef?.ownerRefName ?: transformedRefName!!
            }
        } else if (variableName == "this" || variableName == "super") {
            if (symbolRecorders.isNotEmpty() && isLocalAndNotCurrentScope(l)) {
                val symbols = symbolRecorders.last()
                symbols.properties += variableName
            }
        }
        // A smart cast: where a condition says what a stable variable is, it is read as that.
        val smartCastType = smartCasts[transformedName]
        type = smartCastType
        if (smartCastType != null) {
            isSmartCast = true
        }

        evaluateAndRegisterReturnType(this)
    }

    fun pushScope(scopeName: String, scopeType: ScopeType, returnType: DataType? = null, overrideScopeLevel: Int = currentScope.scopeLevel + 1) {
        currentScope = SemanticAnalyzerSymbolTable(
            scopeLevel = overrideScopeLevel,
            scopeName = scopeName,
            scopeType = scopeType,
            returnType = returnType,
            parentScope = currentScope
        )
    }

    fun pushScope(scope: SemanticAnalyzerSymbolTable) {
        scope.parentScope = currentScope
        currentScope = scope
    }

    fun popScope() {
        currentScope = currentScope.parentScope!! as SemanticAnalyzerSymbolTable
    }

    fun FunctionDeclarationNode.visit(
        modifier: Modifier = Modifier(),
        isClassMemberFunction: Boolean = false,
        isPredeclaredTopLevel: Boolean = false,
    ) {
        val previousScope = currentScope
        var additionalScopeCount = 0
        var variantsOfThis = mutableListOf<FunctionDeclarationNode>()

        if (FunctionModifier.nullaware in modifiers) {
            throw UnsupportedOperationException("The modifier `nullaware` is not for runtime use")
        }

        // A function has at most one vararg parameter, in any position; the parameters after it are passed by name.
        val varargParameters = valueParameters.filter { it.modifiers.contains(FunctionValueParameterModifier.vararg) }
        if (varargParameters.size > 1) {
            throw SemanticException(varargParameters[1].position, "A function can have only one vararg parameter")
        }
        val varargParameter = varargParameters.firstOrNull()
        val isVararg = varargParameter != null
        if (varargParameter?.defaultValue != null) {
            throw SemanticException(varargParameter.defaultValue!!.position, "Vararg value argument with a default value is not supported")
        }
        this.isVararg = isVararg

        if (FunctionModifier.override in declaredModifiers || FunctionModifier.abstract in declaredModifiers) {
            inferredModifiers += FunctionModifier.open
        }

        if (modifiers.contains(FunctionModifier.operator)) {
            if (!isClassMemberFunction && receiver == null) {
                throw SemanticException(position, "Operator functions are only allowed as a class member or as an extension function")
            }
            if (name !in supportedOperatorFunctionNames && !COMPONENT_FUNCTION.matches(name)) {
                throw SemanticException(position, "`$name` is not a supported operator function name. Supported names are: ${supportedOperatorFunctionNames.joinToString(", ")}")
            }
            when (name) {
                "compareTo" -> {
                    if (valueParameters.size != 1) {
                        throw SemanticException(position, "Operator function `$name` must have exactly one value parameter")
                    }
                    if (returnType != typeRegistry["Int"]) {
                        throw SemanticException(position, "Operator function `$name` must return Int")
                    }
                }
                "contains" -> {
                    if (returnType != typeRegistry["Boolean"]) {
                        throw SemanticException(position, "Operator function `$name` must return Boolean")
                    }
                }
            }
        }
        if (FunctionModifier.infix in modifiers) {
            if (isVararg) {
                throw SemanticException(position, "Infix function cannot accept variable number of arguments")
            }
            if (valueParameters.size != 1) {
                throw SemanticException(position, "Infix function must have a single value parameter")
            }
            if (!isClassMemberFunction && receiver == null) {
                throw SemanticException(position, "Infix function must be member functions or extension functions")
            }
            if (valueParameters.first().defaultValue != null) {
                throw SemanticException(position, "Infix function cannot contain a value parameter with default value")
            }
        }

        pushScope(
            scopeName = name,
            scopeType = ScopeType.ExtraWrap,
        )
        ++additionalScopeCount

        typeParameters.forEach {
            currentScope.declareTypeAlias(position, it.name, it.typeUpperBound)
        }

        pushScope(
            scopeName = name,
            scopeType = ScopeType.Function,
            returnType = declaredReturnType?.resolveGenericParameterType(typeParameters)?.toDataType()
                ?: typeRegistry["Any?"]!!.toDataType(),
        )
        ++additionalScopeCount

        val visitValueParameters = {
            valueParameters.forEach {
                it.visit(modifier = modifier, functionDeclarationNode = this, isDeclareProperty = it !== varargParameter)
                if ((it.type as? FunctionTypeNode)?.receiverType != null) {
                    val type = it.type as FunctionTypeNode
                    currentScope.declareExtensionFunction(
                        position = position,
                        name = "${receiver?.descriptiveName() ?: "-"}/$name/${(it.type as FunctionTypeNode).receiverType!!.descriptiveName()}/${it.name}",
                        node = FunctionDeclarationNode(
                            position = it.position,
                            name = it.name,
                            receiver = type.receiverType,
                            declaredReturnType = type.returnType,
                            valueParameters = (type.parameterTypes ?: emptyList()).map {
                                FunctionValueParameterNode(
                                    position = it.position,
                                    name = "",
                                    declaredType = it,
                                    defaultValue = null,
                                    modifiers = emptySet(),
                                )
                            },
                            body = null,
                            transformedRefName = "${receiver?.descriptiveName() ?: "-"}/$name/${(it.type as FunctionTypeNode).receiverType!!.descriptiveName()}/${it.name}/${++functionDefIndex}"
                        )//.also { it.visit(modifier = modifier) }
                            .also { type.extensionFunctionRefName = it.transformedRefName }
                    )
                }
            }
            if (varargParameter != null) {
                with(varargParameter) {
                    if ((type as? FunctionTypeNode)?.receiverType != null) {
                        throw SemanticException(position, "vararg parameter cannot be a function type with a receiver")
                    }
                    val type = this@visit.resolveGenericParameterType(this).let {
                        TypeNode(position, "List", listOf(it), false)
                    }
                    currentScope.declareProperty(position = position, name = name, type = type, isMutable = false)
                    currentScope.assign(
                        name,
                        SemanticDummyRuntimeValue(currentScope.typeNodeToPropertyType(type, false)!!.type)
                    )
                    generateTransformedName()
                    currentScope.registerTransformedSymbol(position, IdentifierClassifier.Property, transformedRefName!!, name)
                }
            }
        }

        if (receiver == null) {
            visitValueParameters()

            if (!isPredeclaredTopLevel) {
                previousScope.declareFunction(position, name, this)
                if (transformedRefName == null) { // class declaration can assign transformedRefName
                    transformedRefName = "$name/${++functionDefIndex}"
                }
                previousScope.registerTransformedSymbol(position, IdentifierClassifier.Function, transformedRefName!!, name)
            } else if (transformedRefName == null) {
                transformedRefName = "$name/${++functionDefIndex}"
            }
        } else {
            copyReceiverIntoCurrentScope(
                position = position,
                receiver = receiver,
                typeParameters = typeParameters,
            )

            pushScope("$name(valueParameters)", ScopeType.FunctionParameters)
            ++additionalScopeCount

            // overwrite receiver's type parameters with same name
            typeParameters.forEach {
                currentScope.declareTypeAlias(position, it.name, it.typeUpperBound)
                currentScope.declareTypeAliasResolution(
                    position,
                    it.name,
                    TypeParameterType(
                        name = it.name,
                        isNullable = false,
                        upperBound = previousScope.typeNodeToDataType(it.typeUpperBoundOrAny())
                            ?: currentScope.assertToDataType(it.typeUpperBoundOrAny()),
                    )
                )
            }

            visitValueParameters()

            if (!isPredeclaredTopLevel) {
                // 1. setting `transformedRefName` must be before `this.copy()`.
                // 2. `transformedRefName` should be identical among these extension functions, because
                //    only one implementation would be registered in Interpreter.
                transformedRefName = "${receiver.descriptiveName()}/$name/${++functionDefIndex}"
                previousScope.declareExtensionFunction(position, "${receiver.name}/$name", this.copy(receiver = receiver.copy(isNullable = false)).also { variantsOfThis += it })

                if (receiver.isNullable) {
                    previousScope.declareExtensionFunction(position, "${receiver.name}?/$name", this)
                }
            } else if (transformedRefName == null) {
                transformedRefName = "${receiver.descriptiveName()}/$name/${++functionDefIndex}"
            }
        }

        if (body != null) {
            if (body.format == FunctionBodyFormat.Expression) {
                expect(body.statements.singleOrNull(), declaredReturnType)
            }
            body.visit(modifier = modifier)
            if (body.format == FunctionBodyFormat.Expression) requireValue(body.statements.lastOrNull())

            // TODO check for return statement

            val valueType = body.type().toDataType()
            if (declaredReturnType == null && body.format == FunctionBodyFormat.Expression) {
                inferredReturnType = body.type()
                variantsOfThis.forEach { it.inferredReturnType = inferredReturnType }
            } else {
                val subjectType = returnType.resolveGenericParameterType(typeParameters).toDataType()
                if (subjectType !is UnitType && !subjectType.isAssignableFrom(valueType)) {
                    val returned = if (body.format == FunctionBodyFormat.Expression) body.statements.lastOrNull()?.start() else null
                    throw TypeMismatchException(returned ?: position, subjectType.nameWithNullable, valueType.nameWithNullable)
                }
            }
        }

        while (additionalScopeCount-- > 0) {
            popScope()
        }

        evaluateAndRegisterReturnType(this)
    }

    private fun copyReceiverIntoCurrentScope(position: SourcePosition, receiver: TypeNode, typeParameters: List<TypeParameterNode>) {
        val resolvedReceiver = receiver.resolveGenericParameterTypeToUpperBound(typeParameters, isResolveRootOnly = true)
        val typeNode = resolvedReceiver.let {
            currentScope.findTypeAlias(it.nameWithNullable)?.first?.toTypeNode() ?: it
        }
        currentScope.declareProperty(position = position, name = "this", type = receiver, isMutable = false)
        currentScope.registerTransformedSymbol(position, IdentifierClassifier.Property, "this", "this")
        val clazz = currentScope.findClass(typeNode.name)?.first
            ?: throw SemanticException(position, "Class `${typeNode.descriptiveName()}` not found")
        val receiverIdentifier = typeNode.resolveGenericParameterTypeToUpperBound(typeParameters).descriptiveName()
        if (clazz.superClass != null) {
            val superClassTypeResolutions = ClassMemberResolver.create(currentScope, clazz, typeNode.arguments)!!
                .let {
                    it.genericResolutionsByTypeName[clazz.fullQualifiedName]!!
                }
            val superClassType = TypeNode(
                SourcePosition.NONE,
                clazz.superClass!!.fullQualifiedName,
                clazz.superClass!!.typeParameters.map { tp -> superClassTypeResolutions[tp.name]!! }.emptyToNull(),
                isNullable = false,
            )
            currentScope.declareProperty(position = position, name = "super", type = superClassType, isMutable = false)
            currentScope.registerTransformedSymbol(position, IdentifierClassifier.Property, "super", "super")
        }
        if (!typeNode.isNullable) {
            clazz.typeParameters.forEachIndexed { index, it ->
                currentScope.declareTypeAlias(position, it.name, it.typeUpperBound)
                if ((typeNode.arguments?.get(index) ?: throw SemanticException(
                        position,
                        "Missing receiver type argument $index"
                    )).name != "*"
                ) {
                    currentScope.declareTypeAliasResolution(position, it.name, typeNode.arguments!![index])
                }
            }
            clazz.getAllMemberPropertiesExcludingCustomAccessors().forEach {
                val visAndOwner = clazz.findMemberPropertyVisibility(it.key)
                if (visAndOwner != null && !isMemberVisibleFromCurrentContext(visAndOwner.first, visAndOwner.second, clazz)) {
                    return@forEach
                }
                currentScope.declareProperty(
                    position = position,
                    name = it.key,
                    type = it.value.type.toTypeNode(),
                    isMutable = it.value.isMutable
                )
                val transformedName = clazz.findMemberPropertyTransformedName(it.key)
                    ?: throw SemanticException(position, "Cannot find transformed property of `${it.key}`")
                currentScope.registerTransformedSymbol(
                    position = position,
                    identifierClassifier = IdentifierClassifier.Property,
                    transformedName = transformedName,
                    originalName = it.key,
                )
                currentScope.declarePropertyOwner(
                    name = transformedName, // "${it.key}/${currentScope.scopeLevel}",
                    owner = "this/$receiverIdentifier", //"this/${receiver.descriptiveName()}",
                )
            }
            clazz.getAllMemberFunctions().forEach {
                if (it.value.visibility != VisibilityModifier.PUBLIC) {
                    val declaringClass = clazz.findMemberFunctionDeclaringClass(it.value.transformedRefName ?: "")?.second ?: clazz
                    if (!isMemberVisibleFromCurrentContext(it.value.visibility, declaringClass, clazz)) {
                        return@forEach
                    }
                }
                currentScope.declareFunction(position = position, name = it.key, node = it.value)
                currentScope.declareFunctionOwner(
                    name = it.key,
                    function = it.value,
                    owner = "this" /*"this/${receiver.descriptiveName()}"*/
                )
            }
        }
        currentScope.findExtensionPropertyByReceiver(typeNode.resolveGenericParameterTypeToUpperBound(clazz.typeParameters))
            .forEach {
                currentScope.declareProperty(
                    position = position,
                    name = it.second.declaredName,
                    type = it.second.typeNode!!,
                    isMutable = it.second.setter != null
                )
                currentScope.registerTransformedSymbol(
                    position = position,
                    identifierClassifier = IdentifierClassifier.Property,
                    transformedName = it.second.transformedName!!,
                    originalName = it.second.declaredName,
                )
                currentScope.declarePropertyOwner(
                    name = it.second.transformedName!!, //"${it.second.declaredName}/${currentScope.scopeLevel}",
                    owner = "this/$receiverIdentifier",
                    extensionPropertyRef = it.first,
                )
            }
    }

    /**
     * The type of the lambda [navigation]'s member property holds, when the member is such a property and no function of
     * that name is there to call: `box.f(x)` calls what `box.f` holds, as Kotlin calls a property of a function type.
     */
    private fun heldLambdaType(navigation: NavigationNode, modifier: Modifier): FunctionTypeNode? = runCatching {
        val subjectType = navigation.subject.type().toDataType().let { if (navigation.operator == "?.") it.copyOf(isNullable = false) else it }
        val clazz = currentScope.findClass(subjectType.resolveTypeParameterAsUpperBound().nameWithNullable)?.first ?: return@runCatching null
        val name = navigation.member.name
        if (clazz.findMemberPropertyWithoutAccessor(name) == null || clazz.findMemberFunctionsByDeclaredName(name).isNotEmpty()) return@runCatching null
        navigation.visit(modifier = modifier)
        (navigation.type() as? FunctionTypeNode)?.takeIf { !it.isNullable }
    }.getOrNull()

    /**
     * The builder inference of a call whose open type parameters [open] only a receiver lambda's receiver mentions, as
     * `MutableList<E>` of `buildList`, or null when it has none.
     */
    private fun FunctionCallNode.builderInferenceOf(open: Set<String>, parameters: List<Any>, mapped: List<Int>): BuilderInference? {
        if (open.isEmpty()) return null
        val receiver = lambdaTypes(parameters, mapped).firstNotNullOfOrNull { type -> type.receiverType?.takeIf { it.mentionsAny(open) } }
            ?: return null
        return BuilderInference(receiver, open)
    }

    /**
     * Kotlin's builder inference: a builder's lambda is read with its receiver's open type parameters at their bounds,
     * `MutableList<Any?>` for `buildList`, and each call it makes on that receiver, `add(1)`, says through its declared
     * parameters what the open type parameters are: `E` is `Int`. Calls on another receiver say nothing.
     */
    private inner class BuilderInference(private val receiver: TypeNode, private val open: Set<String>) {
        private val calls = mutableListOf<Pair<FunctionCallNode, FindCallableResult>>()

        fun record(call: FunctionCallNode, navigation: NavigationNode, subjectType: DataType, resolution: FindCallableResult) {
            val subject = navigation.subject
            if (subject !is VariableReferenceNode || subject.variableName != "this" || subjectType.name != receiver.name) return
            if (calls.none { it.first === call }) calls += call to resolution
        }

        fun solve(): Map<String, TypeNode> {
            val solved = mutableMapOf<String, TypeNode>()
            calls.forEach { (call, resolution) ->
                val function = resolution.definition as? FunctionDeclarationNode ?: return@forEach
                val declaredReceiver = function.receiver ?: resolution.receiverType ?: return@forEach
                val calleeOpen = function.typeParameters.map { it.name }.toSet()
                // The callee's receiver, `MutableCollection<T>`, as the builder's receiver sees it: `MutableCollection<E>`.
                val callee = mutableMapOf<String, TypeNode>()
                unify(declaredReceiver, receiverAs(declaredReceiver.name) ?: return@forEach, calleeOpen, callee)
                if (call.arguments.any { it.name != null }) return@forEach
                call.arguments.forEachIndexed { i, argument ->
                    if (argument.value is LambdaLiteralNode || argument.value is CallableReferenceNode) return@forEachIndexed
                    val parameter = function.valueParameters.getOrNull(i) ?: return@forEachIndexed
                    if (FunctionValueParameterModifier.vararg in parameter.modifiers) return@forEachIndexed
                    val declared = parameter.type.resolveGenericParameterTypeArguments(callee)
                    unify(declared, argument.type(), open, solved)
                }
            }
            return solved
        }

        /** The builder's receiver as its supertype [className], in terms of the open type parameters. */
        private fun receiverAs(className: String): TypeNode? {
            val clazz = currentScope.findClass(receiver.name)?.first ?: return null
            val resolutions = ClassMemberResolver.create(currentScope, clazz, receiver.arguments)?.genericResolutionsByTypeName ?: return null
            val target = currentScope.findClass(className)?.first ?: return null
            val arguments = resolutions[target.fullQualifiedName] ?: return null
            return TypeNode(SourcePosition.NONE, className, target.typeParameters.map { arguments[it.name] ?: return null }.emptyToNull(), false)
        }

        /** What [declared], naming [names], is where [actual] is given for it, added to [into]. */
        private fun unify(declared: TypeNode, actual: TypeNode, names: Set<String>, into: MutableMap<String, TypeNode>) {
            if (declared.name in names) {
                val given = if (declared.isNullable && actual.isNullable) actual.copy(isNullable = false) else actual
                into[declared.name] = into[declared.name]?.let { superTypeOf(it, given) } ?: given
                return
            }
            val seen = if (declared.name == actual.name) {
                actual
            } else {
                (actual.toDataType() as? ObjectType)?.findSuperType(declared.name)?.toTypeNode() ?: return
            }
            declared.arguments?.zip(seen.arguments.orEmpty())?.forEach { (d, a) -> unify(d, a, names, into) }
        }
    }

    /** Gives a generic call written where a type is expected that type, to infer what its own arguments leave open. */
    private fun expect(node: ASTNode?, type: TypeNode?) {
        if (node is FunctionCallNode && node.declaredTypeArguments.isEmpty() && type != null && !(type.name == "Unit" && !type.isNullable)) {
            node.expectedType = type
        }
    }

    private fun TypeNode.mentionsAny(names: Set<String>): Boolean = names.isNotEmpty() && (
        name in names || arguments.orEmpty().any { it.mentionsAny(names) } ||
            (this is FunctionTypeNode && receiverType?.mentionsAny(names) == true)
        )

    /**
     * Whether a call's lambdas cannot be typed before its expected type is known: a type parameter neither its arguments
     * nor its receiver resolved types a lambda's parameters (`compareBy { it.size }`), or no lambda's result can give it
     * (`naturalOrder()`). One a lambda's result gives, `R` of `map { it * 2 }`, is inferred as ever.
     */
    private fun FunctionCallNode.isWaitingForExpectedType(
        typeParameters: List<TypeParameterNode>,
        resolved: Map<String, TypeNode>,
        parameters: List<Any>,
        mapped: List<Int>,
    ): Boolean {
        if (expectedType != null || declaredTypeArguments.isNotEmpty()) return false
        val lambdas = lambdaTypes(parameters, mapped)
        return typeParameters.any { it.name !in resolved && lambdas.leaveToExpectedType(it.name) }
    }

    /** The function types of the call's parameters that take a lambda or a reference. */
    private fun FunctionCallNode.lambdaTypes(parameters: List<Any>, mapped: List<Int>): List<FunctionTypeNode> = arguments.indices
        .filter { arguments[it].value is LambdaLiteralNode || arguments[it].value is CallableReferenceNode }
        .mapNotNull { (parameters[mapped[it]] as? FunctionValueParameterNode)?.type as? FunctionTypeNode }

    /** Whether the expected type gives the type parameter [name]: it types a lambda's parameters, or no lambda's result gives it. */
    private fun List<FunctionTypeNode>.leaveToExpectedType(name: String): Boolean {
        val names = setOf(name)
        val typesLambda = any { type -> type.parameterTypes.orEmpty().any { it.mentionsAny(names) } || type.receiverType?.mentionsAny(names) == true }
        return typesLambda || none { it.returnType?.mentionsAny(names) == true }
    }

    /**
     * Kotlin's choice among overloads that differ only in what a function-type parameter returns, as `sumOf { it * 2 }`
     * and `sumOf { it * 2.0 }`: the lambda argument, its parameters typed as every candidate types them, returns one
     * type, and the candidate declaring exactly that return type is the one called, or else the only one it converts
     * to. [typeArgumentsOf] gives what a candidate's type parameters are known to be before its arguments are read.
     * Candidates that differ otherwise, or that leave the lambda's parameters untyped, are returned as they are.
     */
    private fun FunctionCallNode.byLambdaReturnType(
        candidates: List<FindCallableResult>,
        modifier: Modifier,
        typeArgumentsOf: (FindCallableResult) -> Map<String, TypeNode>,
    ): List<FindCallableResult> {
        if (candidates.size < 2 || arguments.any { it.name != null }) return candidates
        val at = arguments.indexOfLast { it.value is LambdaLiteralNode || it.value is CallableReferenceNode }
        if (at < 0) return candidates
        val declared = candidates.map { candidate ->
            if (candidate.arguments.size != arguments.size) return candidates
            val type = when (val parameter = candidate.arguments[at]) {
                is FunctionValueParameterNode -> parameter.type
                is TypeNode -> parameter
                is DataType -> parameter.toTypeNode()
                else -> return candidates
            }
            val resolved = type.resolveGenericParameterTypeArguments(typeArgumentsOf(candidate)) as? FunctionTypeNode ?: return candidates
            val unresolved = candidate.typeParameters.map { it.name }.toSet()
            fun TypeNode.isOpen(): Boolean = name in unresolved || arguments.orEmpty().any { it.isOpen() }
            if (resolved.parameterTypes.orEmpty().any { it.isOpen() } || resolved.receiverType?.isOpen() == true) return candidates
            resolved
        }
        fun FunctionTypeNode.parametersWritten() = parameterTypes.orEmpty().map { it.descriptiveName() } + listOfNotNull(receiverType?.descriptiveName())
        if (declared.map { it.parametersWritten() }.distinct().size != 1) return candidates

        val value = arguments[at].value
        val lambda = (value as? LambdaLiteralNode) ?: lambdaOf(value as CallableReferenceNode)
        lambda.parameterTypesUpperBound = declared.first().parameterTypes
        lambda.returnTypeUpperBound = null
        lambda.receiverType = declared.first().receiverType
        lambda.visit(modifier = modifier.copy(isSkipGenerics = false))
        val returned = (lambda.type() as FunctionTypeNode).returnType ?: return candidates

        val exact = candidates.filterIndexed { i, _ -> declared[i].returnType?.descriptiveName() == returned.descriptiveName() }
        if (exact.size == 1) return exact
        val returnedType = returned.toDataType()
        val converting = candidates.filterIndexed { i, _ ->
            runCatching { declared[i].returnType?.toDataType()?.isConvertibleFrom(returnedType) == true }.getOrDefault(false)
        }
        if (converting.size == 1) return converting
        // A return type still naming the candidate's own type parameters, `Iterable<R>` against `Sequence<R>`, is told
        // apart by its class: the lambda's result is of that class or a subclass of it.
        val ofClass = candidates.filterIndexed { i, _ ->
            declared[i].returnType?.let { type -> type.name == returned.name || (returnedType as? ObjectType)?.findSuperType(type.name) != null } == true
        }
        return if (ofClass.size == 1) ofClass else candidates
    }

    fun FunctionCallNode.visit(modifier: Modifier = Modifier(), isSkipConstructionSecurityCheck: Boolean = false, isSuperClassInvocation: Boolean = false) {
        arguments.forEachIndexed { i, _ ->
            arguments.forEachIndexed { j, _ ->
                if (i < j && arguments[i].name != null && arguments[j].name != null && arguments[i].name == arguments[j].name) {
                    throw SemanticException(arguments[j].position, "Duplicated argument ${arguments[i].name}")
                }
            }
        }

        if (modifierFilter == null) {
            modifierFilter = SearchFunctionModifier.NoRestriction
        }

        pushScope("func", ScopeType.Function)

        // visit argument must before evaluating type
        arguments.forEach {
            (it.value as? FunctionCallNode)?.isArgument = true
            it.visit(modifier = modifier.copy(isSkipGenerics = true))
            requireValue(it.value)
        }

        class FunctionInfo(val valueParameters: List<Any>, val typeParameters: List<TypeParameterNode>, val receiverType: TypeNode?, val returnType: TypeNode)

        var extraTypeResolutions = emptyMap<String, TypeNode>()

        val functionArgumentAndReturnTypeDeclarations = when (function) {
            is VariableReferenceNode /* f(x) or constructor */, is TypeNode /* Superclass constructor */ -> {
                val functionName = when (function) {
                    is VariableReferenceNode -> function.variableName
                    is TypeNode -> function.name
                    else -> throw UnsupportedOperationException()
                }
                val resolutions = currentScope.findMatchingCallables(
                    currentSymbolTable = currentScope,
                    originalName = functionName,
                    receiverType = null,
                    arguments = arguments.map { FunctionCallArgumentInfo(it.name, it.type(ResolveTypeModifier(isSkipGenerics = true)).toDataType()) },
                    modifierFilter = if (function is TypeNode) SearchFunctionModifier.ConstructorOnly else modifierFilter!!,
                ).also {
                    if (enforceFrontendBudget) frontendBudget?.chargeAnalysisWork(it.size.toLong() + 1L, position)
                }.let { byLambdaReturnType(it, modifier) { mutableMapOf() } }
                if (resolutions.isEmpty() && function is VariableReferenceNode && currentScope.hasProperty("this")) {
                    recordNegativeLookup(LookupKind.FUNCTION, null, functionName, null)
                    // An extension function of the implicit receiver, as `add(1)` in `buildList<Int> { add(1) }`: analysed
                    // as `this.add(1)`, and called so, as a member called without `this` is.
                    val member = ClassMemberReferenceNode(function.position, function.variableName)
                    val explicit = copy(function = NavigationNode(function.position, VariableReferenceNode(function.position, "this"), ".", member))
                    popScope()
                    explicit.visit(modifier, isSkipConstructionSecurityCheck, isSuperClassInvocation)
                    function.ownerRef = PropertyOwnerInfo("this")
                    returnType = explicit.returnType
                    functionRefName = explicit.functionRefName
                    callableType = explicit.callableType
                    isSpecialFunction = explicit.isSpecialFunction
                    inferredTypeArguments = explicit.inferredTypeArguments
                    evaluateAndRegisterReturnType(this)
                    return
                }
                if (resolutions.size > 1) {
                    throw SemanticException(position, "Ambiguous function call for `${functionName}`. ${resolutions.size} candidates match:\n${resolutions.joinToString("") { "- ${it.toDisplayableSignature()}\n" }}")
                }
                val resolution = resolutions.firstOrNull()
                    ?: throw noMatchingCall(function.position, functionName, null, null, modifierFilter!!)
                if (function is VariableReferenceNode) {
                    function.ownerRef = resolution.owner?.let { PropertyOwnerInfo(it) }
                }
                functionRefName = resolution.transformedName
                callableType = resolution.type

                if (callableType == CallableType.Constructor) {
                    val clazz = resolution.definition as ClassDefinition
                    checkClassVisibility(position, clazz)
                    if (!isSkipConstructionSecurityCheck) {
                        if ((isSuperClassInvocation && !clazz.isInstanceCreationAllowed) || (!isSuperClassInvocation && !clazz.isInstanceCreationByUserAllowed())) {
                            throw SemanticException(
                                position,
                                "Instances of class ${clazz.fullQualifiedName} cannot be created directly via constructor"
                            )
                        }
                    }
                } else if (callableType == CallableType.ClassMemberFunction && resolution.definition is FunctionDeclarationNode) {
                    val ownerClass = resolution.owner?.removePrefix("this/")?.let { currentScope.findClass(it)?.first }
                        ?: enclosingClassStack.lastOrNull()
                    if (ownerClass != null) {
                        val declaringClass = ownerClass.findMemberFunctionDeclaringClass(resolution.transformedName)?.second ?: ownerClass
                        resolvedOwnerTypeName = declaringClass.fullQualifiedName
                        if (resolution.definition.visibility != VisibilityModifier.PUBLIC) {
                            checkMemberVisibility(position, resolution.definition.name, resolution.definition.visibility, declaringClass, ownerClass)
                        }
                    }
                }
                recordNegativeLookup(
                    kind = if (callableType == CallableType.Constructor) LookupKind.CLASS else LookupKind.FUNCTION,
                    receiverType = null,
                    name = functionName,
                    winningTargetId = resolution.transformedName,
                )

                if (symbolRecorders.isNotEmpty() && isLocalAndNotCurrentScope(resolution.scope.scopeLevel)) {
                    val symbols = symbolRecorders.last()
                    when (resolution.type) {
                        CallableType.Function, CallableType.Property -> {
                            if (resolution.owner == null) {
                                symbols.functions += resolution.transformedName
                            } else {
                                symbols.properties += resolution.owner
                            }
                        }

                        CallableType.Constructor -> {
                            symbols.classes += (resolution.definition as ClassDefinition).fullQualifiedName
                        }

                        CallableType.ExtensionFunction -> {}
                        CallableType.ClassMemberFunction -> {}
                    }
                }

                FunctionInfo(
                    valueParameters = resolution.arguments,
                    typeParameters = resolution.typeParameters,
                    receiverType = null,
                    returnType = resolution.returnType.let {
                        if (callableType == CallableType.Constructor) {
                            TypeNode(SourcePosition.NONE, it.name, resolution.typeParameters.map {
                                TypeNode(SourcePosition.NONE, it.name, null, false)
                            }.emptyToNull(), false)
                        } else {
                            it
                        }
                    }
                )
            }

            is NavigationNode -> {
                val pkgResolver = packageResolver
                val pkgChain = if (pkgResolver != null) extractDottedNavigationChain(function) else null
                val pkgPrefix = if (pkgChain != null && pkgChain.size >= 2 && !isShadowedLocalOrSymbol(pkgChain.first())) {
                    val prefix = pkgChain.dropLast(1)
                    if (pkgResolver!!.isPackagePrefix(prefix)) prefix.joinToString(".") else null
                } else null
                if (pkgPrefix != null) {
                    recordNegativeLookup(LookupKind.PROPERTY, null, pkgChain!!.first(), null)
                    val targetName = pkgChain.last()
                    val argInfos = arguments.map { FunctionCallArgumentInfo(it.name, it.type(ResolveTypeModifier(isSkipGenerics = true)).toDataType()) }
                    val resolutions = pkgResolver!!.resolveQualifiedCallables(
                        packageName = pkgPrefix,
                        name = targetName,
                        currentSymbolTable = currentScope,
                        arguments = argInfos,
                        modifierFilter = modifierFilter!!,
                        position = function.member.position,
                    ).let { byLambdaReturnType(it, modifier) { mutableMapOf() } }
                    if (resolutions.size > 1) {
                        throw SemanticException(position, "Ambiguous function call for `$pkgPrefix.$targetName`. ${resolutions.size} candidates match:\n${resolutions.joinToString("") { "- ${it.toDisplayableSignature()}\n" }}")
                    }
                    val resolution = resolutions.firstOrNull()
                        ?: throw SemanticException(function.member.position, "Unresolved qualified call `$pkgPrefix.$targetName`")
                    function.resolvedPackageTarget = VariableReferenceNode(function.member.position, targetName)
                    functionRefName = resolution.transformedName
                    callableType = resolution.type
                    if (callableType == CallableType.Constructor) {
                        val clazz = resolution.definition as ClassDefinition
                        checkClassVisibility(position, clazz)
                        if (!isSkipConstructionSecurityCheck && !clazz.isInstanceCreationByUserAllowed()) {
                            throw SemanticException(position, "Instances of class ${clazz.fullQualifiedName} cannot be created directly via constructor")
                        }
                    }
                    recordNegativeLookup(
                        kind = if (callableType == CallableType.Constructor) LookupKind.CLASS else LookupKind.FUNCTION,
                        receiverType = null,
                        name = "$pkgPrefix.$targetName",
                        winningTargetId = resolution.transformedName,
                    )
                    FunctionInfo(
                        valueParameters = resolution.arguments,
                        typeParameters = resolution.typeParameters,
                        receiverType = null,
                        returnType = resolution.returnType.let {
                            if (callableType == CallableType.Constructor) {
                                TypeNode(SourcePosition.NONE, it.name, resolution.typeParameters.map {
                                    TypeNode(SourcePosition.NONE, it.name, null, false)
                                }.emptyToNull(), false)
                            } else {
                                it
                            }
                        }
                    )
                } else {
                // `box.f(x)`, `f` a property holding a lambda and no function of the name: the property read, and what it holds called.
                val held = try {
                    /*val receiverType =*/ function.visit(modifier = modifier, IdentifierClassifier.Function)
                    null
                } catch (failure: SemanticException) {
                    heldLambdaType(function, modifier) ?: throw failure
                }
//                val lookupReceiverTypes = listOf(receiverType)
                val receiverType = function.subject.type().unboxClassTypeAsCompanion().toDataType()
                val lookupReceiverTypes = if (!receiverType.isNullable || function.operator == ".") {
                    listOf(receiverType)
                } else { // operator == "?." && receiverType.isNullable
                    listOf(
                        function.subject.type().copy(isNullable = false).toDataType(),
                        function.subject.type().copy(isNullable = true).toDataType(),
                    )
                }

                // What the subject's type says the candidate's type parameters are, before its arguments are read.
                fun receiverTypeArgumentsOf(resolution: FindCallableResult, isThroughSuperTypes: Boolean = false): MutableMap<String, TypeNode> {
                    val subjectType = function.subject.type().toDataType() as? ObjectType ?: return mutableMapOf()
                    val namedTypeArguments = subjectType.clazz.typeParameters.mapIndexed { index, it ->
                        it.name to subjectType.arguments[index].toTypeNode()
                    }.toMap().toMutableMap()

                    // the subject value itself can be a type argument as well. it has a higher priority. try to resolve it.
                    fun resolve(typeParameterName: String, declaredReceiverType: TypeNode, actualReceiverType: TypeNode) {
                        if (typeParameterName == declaredReceiverType.name) {
                            namedTypeArguments[typeParameterName] = if (declaredReceiverType.isNullable && actualReceiverType.isNullable) {
                                actualReceiverType.copy(isNullable = false)
                            } else {
                                actualReceiverType
                            }
                            return
                        }
                        if (declaredReceiverType.arguments?.size == actualReceiverType.arguments?.size) {
                            declaredReceiverType.arguments?.forEachIndexed { index, it ->
                                resolve(typeParameterName, it, actualReceiverType.arguments!![index])
                            }
                        }
                    }
                    val subjectTypeNode = subjectType.toTypeNode()
                    // `IntRange` for `PrimitiveIterable<T>`: the receiver as the declared type sees it.
                    val declaredName = resolution.receiverType?.name
                    val receiverTypeNode = if (isThroughSuperTypes && declaredName != null && declaredName != subjectType.name) {
                        subjectType.findSuperType(declaredName)?.toTypeNode() ?: subjectTypeNode
                    } else {
                        subjectTypeNode
                    }
                    resolution.typeParameters.forEach {
                        if (it.name == resolution.receiverType?.name) {
                            namedTypeArguments[it.name] = subjectTypeNode.let {
                                if (resolution.receiverType.isNullable || function.operator == "?.") {
                                    it.copy(isNullable = false)
                                } else {
                                    it
                                }
                            }
                        }
                        resolution.receiverType?.let { declaredReceiverType ->
                            resolve(it.name, declaredReceiverType, receiverTypeNode)
                        }
                    }
                    return namedTypeArguments
                }

                val resolutions = lookupReceiverTypes.flatMap {
                    currentScope.findMatchingCallables(
                        currentSymbolTable = currentScope,
                        originalName = function.member.name,
                        receiverType = it,
                        arguments = arguments.map { FunctionCallArgumentInfo(it.name, it.type(ResolveTypeModifier(isSkipGenerics = true)).toDataType()) },
                        modifierFilter = modifierFilter!!,
                    )
                }.distinctBy { // distinct again because results of searching non-nullable and nullable types may duplicate
                    if (it.type == CallableType.ExtensionFunction) {
                        it.transformedName
                    } else {
                        it.signature
                    }
                }.let { byLambdaReturnType(it, modifier) { candidate -> receiverTypeArgumentsOf(candidate, isThroughSuperTypes = true) } }
                if (resolutions.size > 1) {
                    throw SemanticException(position, "Ambiguous function call for `${function.member.name}`. ${resolutions.size} candidates match:\n${resolutions.joinToString("") { "- ${it.toDisplayableSignature()}\n" }}")
                }
                if (held != null) {
                    recordNegativeLookup(LookupKind.FUNCTION, receiverType.descriptiveName, function.member.name, null)
                    callableType = CallableType.Property
                    FunctionInfo(valueParameters = held.parameterTypes.orEmpty(), typeParameters = emptyList(), receiverType = null, returnType = held.returnType!!)
                } else {
                val resolution = resolutions.firstOrNull()
                    ?: throw noMatchingCall(function.member.position, function.member.name, receiverType, function.subject, modifierFilter!!)
                builderInferences.lastOrNull()?.record(this, function, receiverType, resolution)

                if (function.subject is VariableReferenceNode && function.subject.variableName == "super") {
                    if (resolution.definition is FunctionDeclarationNode && FunctionModifier.abstract in resolution.definition.modifiers) {
                        throw SemanticException(function.member.position, "Cannot direct access abstract members")
                    }
                }

                functionRefName = resolution.transformedName
                callableType = resolution.type
                isSpecialFunction = resolution.isSpecialFunction
                if (callableType == CallableType.ClassMemberFunction) {
                    val nonNullRecv = receiverType.copyOf(isNullable = false).resolveTypeParameterAsUpperBound()
                    val recvClass = currentScope.findClass(nonNullRecv.nameWithNullable)?.first
                    val declaringClass = recvClass?.findMemberFunctionDeclaringClass(resolution.transformedName)?.second ?: recvClass
                    resolvedOwnerTypeName = declaringClass?.fullQualifiedName ?: recvClass?.fullQualifiedName
                    if (resolution.definition is FunctionDeclarationNode && resolution.definition.visibility != VisibilityModifier.PUBLIC && declaringClass != null) {
                        checkMemberVisibility(function.member.position, resolution.definition.name, resolution.definition.visibility, declaringClass, recvClass)
                    }
                }
                recordNegativeLookup(
                    kind = if (callableType == CallableType.ExtensionFunction) LookupKind.EXTENSION_FUNCTION else LookupKind.FUNCTION,
                    receiverType = receiverType.descriptiveName,
                    name = function.member.name,
                    winningTargetId = resolution.transformedName,
                )

                /**
                 * Return type must be nullable if:
                 * - Callable returns nullable type
                 * - receiver is nullable and operator is "?."
                 */

                val returnType = resolution.returnType.let {
                    var r = if (receiverType.isNullable && function.operator == "?.") {
                        it.copy(isNullable = true)
                    } else {
                        it
                    }
                    val subjectType = function.subject.type().toDataType()
                    log.v { "functionRefName=$functionRefName; subjectType=${subjectType::class.simpleName} ${subjectType.descriptiveName}; receiverType = ${receiverType.descriptiveName}" }
                    if (subjectType is ObjectType) {
                        // use the subject value to resolve type parameters of the subject type
                        val namedTypeArguments = receiverTypeArgumentsOf(resolution)

                        if (namedTypeArguments.isNotEmpty()) {
                            extraTypeResolutions = namedTypeArguments
                            r = it.resolveGenericParameterTypeArguments(namedTypeArguments).let {
                                // TODO refactor this duplicate code
                                // to make sure the return type of this expression is nullable if it should
                                if (receiverType.isNullable && function.operator == "?.") {
                                    it.copy(isNullable = true)
                                } else {
                                    it
                                }
                            }
                        }
                        log.v { "functionRefName=$functionRefName; r=${r.descriptiveName()}" }
                    }
                    r
                }

                if (symbolRecorders.isNotEmpty() && isLocalAndNotCurrentScope(resolution.scope.scopeLevel)) {
                    val symbols = symbolRecorders.last()
                    when (resolution.type) {
                        CallableType.Function, CallableType.Property, CallableType.Constructor, CallableType.ClassMemberFunction -> {}

                        CallableType.ExtensionFunction -> {
                            symbols.extensionFunctions += resolution.transformedName
                        }
                    }
                }

                FunctionInfo(
                    valueParameters = resolution.arguments,
                    typeParameters = resolution.typeParameters,
                    receiverType = resolution.receiverType,
                    returnType = returnType
                )
                }
                }
            }

            else -> { // including `{ ... }()`, `f!!()`, etc.
                function.visit(modifier = modifier)
                val type = function.type()
                if (type is FunctionTypeNode) { // function's return type is FunctionTypeNode
                    if (!type.isNullable) {
                        FunctionInfo(
                            valueParameters = type.parameterTypes!!,
                            typeParameters = emptyList(),
                            receiverType = null,
                            returnType = type.returnType!!
                        )
                    } else {
                        throw SemanticException(position, "${type.descriptiveName()} is not callable")
                    }
                } else {
                    throw SemanticException(position, "${type.descriptiveName()} is not callable")
                }
            }
        }

        // Validate call arguments against declared arguments
        // Check for missing mandatory arguments, extra arguments, duplicated arguments and mismatch data types
//        if (arguments.size > functionArgumentDeclarations.size) {
//            throw SemanticException("Too much arguments. At most ${functionArgumentDeclarations.size} are accepted.")
//        }

        val parameterNodes = functionArgumentAndReturnTypeDeclarations.valueParameters.map { it as? FunctionValueParameterNode }
        val varargIndex = if (parameterNodes.all { it != null }) varargIndexOf(parameterNodes.filterNotNull()) else -1

        if (declaredTypeArguments.isNotEmpty() && functionArgumentAndReturnTypeDeclarations.typeParameters.size != declaredTypeArguments.size) {
            throw SemanticException(position, "Number of type arguments does not match with number of type parameters of the matched callable")
        }

        declaredTypeArguments.forEach {
            it.visit(modifier = modifier)
        }

        functionArgumentAndReturnTypeDeclarations.typeParameters.forEach {
            currentScope.declareTypeAlias(it.position, it.name, it.typeUpperBound)
        }

        var typeArgumentByName = functionArgumentAndReturnTypeDeclarations.typeParameters
            .let { typeParameters ->
                if (typeArguments.isNotEmpty()) {
                    typeParameters.mapIndexed { index, tp ->
                        tp.name to typeArguments[index]
                    }.toMap()
                } else {
                    emptyMap()
                }
            }

        class ArgumentInfo(val type: DataType, val isOptional: Boolean, val name: String?)
        fun evaluateArguments() = functionArgumentAndReturnTypeDeclarations.valueParameters.map {
            when (it) {
                is DataType -> ArgumentInfo(it, false, null)
                is TypeNode -> ArgumentInfo(it.toDataType(), false, null)
                is FunctionValueParameterNode -> ArgumentInfo(
                    type = if (typeArgumentByName.isEmpty()) {
                        it.type.resolveGenericParameterTypeToUpperBound(
                            functionArgumentAndReturnTypeDeclarations.typeParameters +
                                extraTypeResolutions.map { TypeParameterNode(it.value.position, it.key, it.value) }
                        ) // note the order
                            .toDataType()
                    } else {
                        it.type.resolveGenericParameterTypeArguments(extraTypeResolutions + typeArgumentByName).toDataType() // note the order
                    },
                    isOptional = it.defaultValue != null,
                    name = it.name
                )
                else -> throw UnsupportedOperationException("Unknown internal class ${it::class.simpleName}")
            }
        }
        var argumentInfos = evaluateArguments()
//        val mandatoryArgumentIndexes = argumentInfos.indices.filter { !argumentInfos[it].isOptional }
//
        // callArgumentMappedIndexes[index of `arguments`] = index of matched argument
        val callArgumentMappedIndexes = argumentParameters(
            argumentNames = arguments.map { it.name },
            isLastArgumentLambda = arguments.lastOrNull()?.type(ResolveTypeModifier(isSkipGenerics = true)) is FunctionTypeNode,
            parameterNames = argumentInfos.map { it.name.orEmpty() },
            varargIndex = varargIndex,
        ).toList().onEachIndexed { i, parameter ->
            if (parameter < 0) throw SemanticException(arguments[i].position, "Argument ${arguments[i].name} not found")
        }
//        if (callArgumentMappedIndexes.distinct().size < callArgumentMappedIndexes.size) {
//            throw SemanticException("There are duplicated arguments")
//        }
//        val missingIndexes = mandatoryArgumentIndexes.filter { i -> callArgumentMappedIndexes.none { it == i } }
//        if (missingIndexes.isNotEmpty()) {
//            throw SemanticException("Missing mandatory arguments for index $missingIndexes")
//        }

        val typeParameters = functionArgumentAndReturnTypeDeclarations.typeParameters
        if (typeParameters.isNotEmpty()) {
            resolvedTypeParameterNames = typeParameters.map { it.name }
        }
        val tpUpperBounds = typeParameters.associate { it.name to (it.typeUpperBound?.toDataType() ?: AnyType(isNullable = true)) }
        var tpResolutions = mutableMapOf<String, TypeNode>()
        fun inferTypeArgumentsFromOtherArguments(isSkipGenerics: Boolean) {
            if (declaredTypeArguments.isEmpty() && functionArgumentAndReturnTypeDeclarations.typeParameters.isNotEmpty()) {
                // infer type arguments from value arguments

                fun inferNestedTypeArgument(resolvedArgumentTypeName: String) {
                    if (tpUpperBounds[resolvedArgumentTypeName] !is ObjectType) return

                    var t: DataType? = currentScope.assertToDataType(tpResolutions[resolvedArgumentTypeName]!!)
//                    while (t is ObjectType && t.name != tpUpperBounds[resolvedArgumentTypeName]!!.name) {
//                        t = t.superType
//                    }
                    if (t is ObjectType && t.name != tpUpperBounds[resolvedArgumentTypeName]!!.name) {
                        t = t.findSuperType(tpUpperBounds[resolvedArgumentTypeName]!!.name)
                    }
                    if (t == null) {
                        return
                    }
                    (tpUpperBounds[resolvedArgumentTypeName] as? ObjectType)?.arguments?.forEachIndexed { i, it ->
                        if (tpUpperBounds.containsKey(it.name)) {
                            val argument = (t as ObjectType).arguments[i]
                            if (argument is RepeatedType && argument.actualType == null) {
                                return@forEachIndexed
                            }
                            val resolvedArgumentType = argument.toTypeNode()
                            tpResolutions[it.name] = superTypeOf(tpResolutions[it.name] ?: resolvedArgumentType, resolvedArgumentType)
                        }
                    }
                }

                fun inferTypeArgumentFromOtherArgument(parameterType: TypeNode, argumentType: TypeNode) {
                    if (tpUpperBounds.containsKey(parameterType.name)) {
                        val argumentType = if (parameterType.isNullable && argumentType.isNullable) {
                            argumentType.copy(isNullable = false)
                        } else {
                            argumentType
                        }
                        tpResolutions[parameterType.name] =
                            superTypeOf(tpResolutions.getOrElse(parameterType.name) { argumentType }, argumentType)
                        inferNestedTypeArgument(parameterType.name)
                    } /*else if (parameterType.arguments?.any { tpUpperBounds.containsKey(it.name) } == true) {
                        parameterType.arguments.withIndex().filter { tpUpperBounds.containsKey(it.value.name) }
                            .forEach {
                                val tp = it.value.name
                                val argType = (argumentType.arguments ?: return@forEach)[it.index]
                                tpResolutions[tp] = superTypeOf(tpResolutions.getOrElse(tp) { argType }, argType)
                                inferNestedTypeArgument(tp)
                            }
                    }*/
                    parameterType.arguments?.withIndex()
                        ?.forEach {
                            inferTypeArgumentFromOtherArgument(it.value, (argumentType.arguments ?: return@forEach)[it.index])
                        }
                }

                arguments.forEachIndexed { i, callArg ->
                    val parameterType =
                        functionArgumentAndReturnTypeDeclarations.valueParameters[callArgumentMappedIndexes[i]].let { vp ->
                            when (vp) {
                                is DataType -> vp.toTypeNode()
                                is TypeNode -> vp
                                is FunctionValueParameterNode -> vp.type
                                else -> throw UnsupportedOperationException("Unknown internal class ${vp::class.simpleName}")
                            }
                        }
                    // A call waiting for its expected type has none of its own yet to give.
                    if (isSkipGenerics && (callArg.value as? FunctionCallNode)?.isAwaitingExpectedType == true) return@forEachIndexed
                    val argumentType = callArg.type(ResolveTypeModifier(isSkipGenerics = isSkipGenerics))
                    inferTypeArgumentFromOtherArgument(parameterType = parameterType, argumentType = argumentType)
                }
                if (functionArgumentAndReturnTypeDeclarations.receiverType != null) {
                    val parameterType = functionArgumentAndReturnTypeDeclarations.receiverType
                    val argumentType =
                        (function as NavigationNode).subject.type(ResolveTypeModifier(isSkipGenerics = isSkipGenerics))
                            .let {
                                if (function.operator == "?.") {
                                    it.copy(isNullable = false)
                                } else {
                                    it
                                }
                            }

                    var type = argumentType.toDataType() as? ObjectType
                    if (functionArgumentAndReturnTypeDeclarations.receiverType.name !in tpUpperBounds) { // not the case of `fun <T> T.f()`
                        if (type != null && type.name != parameterType.name) {
                            type = type.findSuperType(parameterType.name)
                        }
                    }

                    if (type != null) {
                        inferTypeArgumentFromOtherArgument(parameterType = parameterType, argumentType = type.toTypeNode())
                    }
                }
                // check at this point would miss generic lambda resolution
//            if (tpResolutions.size != tpUpperBounds.size) {
//                val missing = tpUpperBounds.map { it.key }.toSet() - tpResolutions.map { it.key }.toSet()
//                throw CannotInferTypeException("type: ${missing.joinToString(", ")}")
//            }
//            if (tpUpperBounds.any {
//                    !it.value.isAssignableFrom(tpResolutions[it.key]!!.toDataType())
//                }) throw SemanticException("Given value arguments are out of bound of type parameters")

                // What the arguments and the receiver leave open, the type where the result goes may say, as Kotlin
                // infers `T` of `compareBy<T>` in `sortedWith(compareBy { it.size })`.
                // A type parameter a lambda's result gives is left to that lambda, `R` of `firstNotNullOf { ... }`.
                val declaredReturnType = functionArgumentAndReturnTypeDeclarations.returnType
                val expected = expectedType
                if (expected != null && expected.name != "Any" && declaredReturnType != null &&
                    (declaredReturnType.name == expected.name || declaredReturnType.name in tpUpperBounds)
                ) {
                    val known = tpResolutions.toMap()
                    val lambdas = lambdaTypes(functionArgumentAndReturnTypeDeclarations.valueParameters, callArgumentMappedIndexes)
                    inferTypeArgumentFromOtherArgument(parameterType = declaredReturnType, argumentType = expected)
                    tpResolutions.keys.retainAll { it in known || lambdas.leaveToExpectedType(it) }
                    tpResolutions.putAll(known)
                }

                inferredTypeArguments = functionArgumentAndReturnTypeDeclarations.typeParameters.map { tp ->
                    tpResolutions[tp.name]
                }
                typeArgumentByName = tpResolutions
            }
        }
        isAwaitingExpectedType = false
        inferTypeArgumentsFromOtherArguments(isSkipGenerics = true)
        argumentInfos = evaluateArguments() // update upper bounds of generic lambda

        if (modifier.isSkipGenerics && isArgument &&
            isWaitingForExpectedType(typeParameters, tpResolutions, functionArgumentAndReturnTypeDeclarations.valueParameters, callArgumentMappedIndexes)
        ) {
            // An argument of a call not resolved yet: that call gives the expected type, and visits this one again.
            isAwaitingExpectedType = true
            returnType = functionArgumentAndReturnTypeDeclarations.returnType!!
                .resolveGenericParameterTypeArguments(extraTypeResolutions + tpResolutions)
                .resolveGenericParameterTypeToUpperBound(typeParameters.map { TypeParameterNode(it.position, it.name, null) })
            popScope()
            return
        }

//        if (typeArguments.size != functionArgumentAndReturnTypeDeclarations.typeParameters.size) {
//            throw SemanticException("Number of type arguments does not match with number of type parameters of the matched callable")
//        }

        val openTypeParameters = typeParameters.map { it.name }.toSet() - typeArgumentByName.keys - extraTypeResolutions.keys
        arguments.forEachIndexed { i, callArgument ->
            val parameter = functionArgumentAndReturnTypeDeclarations.valueParameters[callArgumentMappedIndexes[i]]
            if (parameter is FunctionValueParameterNode && callArgumentMappedIndexes[i] != varargIndex && !parameter.type.mentionsAny(openTypeParameters)) {
                expect(callArgument.value, argumentInfos[callArgumentMappedIndexes[i]].type.toTypeNode())
            }
        }

        arguments.forEachIndexed { i, callArgument ->
            val functionArgumentType = argumentInfos[callArgumentMappedIndexes[i]].type
            // A reference is the lambda it stands for, and is given the same expected types.
            val lambdaArgument = (callArgument.value as? LambdaLiteralNode) ?: (callArgument.value as? CallableReferenceNode)?.let { lambdaOf(it) }
            if (lambdaArgument != null && functionArgumentType is FunctionType) {
                if (lambdaArgument.valueParameters.size != functionArgumentType.arguments.size && !(lambdaArgument.valueParameters.isEmpty() && functionArgumentType.arguments.size == 1)) {
                    throw SemanticException(callArgument.position, lambdaTakes(lambdaArgument.valueParameters.size, functionArgumentType.arguments.size))
                }
                lambdaArgument.parameterTypesUpperBound = functionArgumentType.arguments.map {
                    it.toTypeNode()
                }
                lambdaArgument.returnTypeUpperBound = functionArgumentType.returnType.toTypeNode()
                lambdaArgument.receiverType = functionArgumentType.receiverType?.toTypeNode()
            }
        }

        // A type parameter only a receiver lambda's receiver mentions is inferred from what the lambda does with that
        // receiver, as Kotlin's builder inference: `E` of `buildList { add(1) }` from `add`.
        val builder = if (declaredTypeArguments.isEmpty()) {
            builderInferenceOf(typeParameters.map { it.name }.toSet() - tpResolutions.keys, functionArgumentAndReturnTypeDeclarations.valueParameters, callArgumentMappedIndexes)
        } else {
            null
        }
        builder?.let { builderInferences += it }

        // revisit to resolve generic lambda type parameters
        // visit argument must before evaluating type
        try {
            arguments.forEach {
                it.visit(modifier = modifier.copy(isSkipGenerics = false))
            }
        } finally {
            builder?.let { builderInferences.removeLast() }
        }
        builder?.solve()?.forEach { (name, type) -> if (name !in tpResolutions) tpResolutions[name] = type }

        // use resolved type parameters in generic lambda arguments to resolve function type parameters
        inferTypeArgumentsFromOtherArguments(isSkipGenerics = false)
        argumentInfos = evaluateArguments()

        // check for mismatch generic parameters
        arguments.forEachIndexed { i, callArgument ->
            val functionArgumentType = argumentInfos[callArgumentMappedIndexes[i]].type
            if (!functionArgumentType.isConvertibleFrom(callArgument.type().toDataType())) {
                throw SemanticException(callArgument.position, "Call argument's type ${callArgument.type().descriptiveName()} cannot be mapped to type ${argumentInfos[callArgumentMappedIndexes[i]].type.descriptiveName}")
            }
        }

        if (typeArguments.size != typeParameters.size) {
            val missing = (typeParameters.indices - (inferredTypeArguments?.withIndex()?.filter { it.value != null }?.map { it.index }?.toSet() ?: emptySet())).map { typeParameters[it].name }
            throw CannotInferTypeException(position, "type: ${missing.joinToString(", ")}")
        }
        tpResolutions = typeArguments.mapIndexed { index, t ->
            typeParameters[index].name to t
        }.toMap().toMutableMap()
        tpUpperBounds.forEach {
            if (!it.value.isConvertibleFrom(tpResolutions[it.key]!!.toDataType())) {
                throw SemanticException(position, "Provided value arguments type ${tpResolutions[it.key]!!.toDataType().descriptiveName} are out of upper bound ${it.value.descriptiveName} of type parameter ${it.key}")
            }
        }
        log.v { "$functionRefName tpResolutions = ${tpResolutions.entries.joinToString(", ") { "${it.key} = ${it.value.descriptiveName()}" }}" }


        returnType = functionArgumentAndReturnTypeDeclarations.returnType!!.let { returnType ->
            if (callableType == CallableType.Constructor &&
                declaredTypeArguments.isEmpty() &&
                typeArgumentByName.any { it.key == returnType.name && returnType.arguments?.any { a -> a.name == it.key } == true }
                ) {
                /** not supported until {@link TypeInferenceTest#functionWithClassNameIsSameAsTypeParameterNameNested} is fixed */
                throw CannotInferTypeException(position, "type: " + typeArgumentByName.filter { it.key == returnType.name && returnType.arguments?.any { a -> a.name == it.key } == true }.keys.first())
            }

            if (callableType != CallableType.Constructor || declaredTypeArguments.isEmpty()) {
                returnType.resolveGenericParameterTypeArguments(typeArgumentByName)
            } else {
                /**
                 * not resolving generic parameters in order to support this case:
                 * ```
                 *   class T<T>
                 *   val o: T<T<T<Int>>> = T<T<T<Int>>>()
                 * ```
                 */
                TypeNode(returnType.position, returnType.name, typeArguments.emptyToNull(), false)
            }
        }

        log.d { "Function call $functionRefName returns ${returnType!!.descriptiveName()}" }

        popScope()

        // record types if there is any enclosing lambda
        evaluateAndRegisterReturnType(this)
    }

    fun FunctionValueParameterNode.generateTransformedName() {
        if (transformedRefName != null) return
        transformedRefName = "$name/${++variableDefIndex}" //"$name/${currentScope.scopeLevel}"
    }

    fun FunctionValueParameterNode.visit(modifier: Modifier = Modifier(), functionDeclarationNode: FunctionDeclarationNode?, isDeclareProperty: Boolean = true, overrideTransformedName: String? = null) {
        if (defaultValue is LambdaLiteralNode && type is FunctionTypeNode) {
            defaultValue.parameterTypesUpperBound = (type as FunctionTypeNode).parameterTypes
        }
        defaultValue?.visit(modifier = modifier)
        if (currentScope.hasProperty(name = name, isThisScopeOnly = true)) {
            throw SemanticException(position, "`$name` is already declared")
        }
        if (defaultValue != null) {
            val valueType = defaultValue.type().toDataType()
            val subjectType = type.toDataType()
            if (!subjectType.isAssignableFrom(valueType)) {
                throw TypeMismatchException(defaultValue.start(), subjectType.nameWithNullable, valueType.nameWithNullable)
            }
        }
        if (declaredType == null && inferredType == null) {
            throw SemanticException(position, "Cannot infer lambda parameter type")
        }
        if (isDeclareProperty) {
            val type = functionDeclarationNode?.resolveGenericParameterType(this) ?: type
            currentScope.declareProperty(position = position, name = name, type = type, isMutable = false)
            currentScope.assign(
                name,
                SemanticDummyRuntimeValue(currentScope.typeNodeToPropertyType(type, false)!!.type)
            )
            if (overrideTransformedName == null) {
                generateTransformedName()
            } else {
                transformedRefName = overrideTransformedName
            }
            currentScope.registerTransformedSymbol(position, IdentifierClassifier.Property, transformedRefName!!, name)
        }
    }

    fun FunctionCallArgumentNode.visit(modifier: Modifier = Modifier()) {
        value.visit(modifier = modifier)
    }

    fun BlockNode.visit(modifier: Modifier = Modifier()) {
        pushScope(
            scopeName = "<block>",
            scopeType = if (type == ScopeType.Function) ScopeType.FunctionBlock else type,
        )
        val castsBefore = smartCasts

        statements.forEachIndexed { i, it ->
            if (returnTypeUpperBound is FunctionTypeNode && i == statements.lastIndex && it is LambdaLiteralNode) {
                val returnTypeUpperBound = returnTypeUpperBound as FunctionTypeNode
                it.parameterTypesUpperBound = returnTypeUpperBound.parameterTypes
                it.returnTypeUpperBound = returnTypeUpperBound.returnType
            }
            if (i == statements.lastIndex) expect(it, returnTypeUpperBound)
            it.visit(modifier = modifier)
            // `if (x == null) return`: what follows is read where the condition does not hold.
            if (it is IfNode && it.falseBlock == null && it.trueBlock?.jumps() == true) {
                smartCasts = smartCasts + factsOf(it.condition).second
            }
        }

        returnType = type()
        smartCasts = castsBefore

        popScope()
    }

    fun ReturnNode.visit(modifier: Modifier = Modifier()) {
        var s: SymbolTable = currentScope
        while (s.scopeType != ScopeType.Function) {
            if (s.scopeType == ScopeType.Script || s.parentScope == null) {
                throw SemanticException(position, "`return` statement should be within a function")
            }
            if (s.scopeType == ScopeType.Closure) {
                if (returnToLabel.isEmpty()) {
                    throw SemanticException(position, "Direct `return` statement cannot live inside a lambda")
                } else {
                    if (s.scopeName != "$returnToLabel@") {
                        throw SemanticException(position, "Return label `$returnToLabel` does not match the enclosing lambda label")
                    }
                    break
                }
            }
            s = s.parentScope!!
        }
        if (returnToLabel.isNotEmpty() && s.scopeType != ScopeType.Closure) {
            throw SemanticException(position, "Return label `$returnToLabel` not found")
        }
        // TODO block return in lambda
        // s.scopeType == ScopeType.Function
        val declaredReturnType = s.returnType
        if (declaredReturnType is FunctionType && value is LambdaLiteralNode) {
            value.parameterTypesUpperBound = declaredReturnType.arguments.map { it.toTypeNode() }
            value.returnTypeUpperBound = declaredReturnType.returnType.toTypeNode()
        }
        expect(value, declaredReturnType?.toTypeNode())

        value?.visit(modifier = modifier)
        requireValue(value)
        val valueType = value?.type()?.toDataType() ?: UnitType()
        if (declaredReturnType != null && !declaredReturnType.isAssignableFrom(valueType)) {
            throw TypeMismatchException(value?.start() ?: position, s.returnType!!.descriptiveName, valueType.descriptiveName)
        }
    }

    fun checkBreakOrContinueScope(statement: ASTNode) {
        var s: SymbolTable = currentScope
        while (!s.scopeType.isLoop()) {
            if (s.scopeType in setOf(ScopeType.Script, ScopeType.Function) || s.parentScope == null) {
                throw SemanticException(statement.position, "`break` statement should be within a loop")
            }
            s = s.parentScope!!
        }
    }

    fun BreakNode.visit(modifier: Modifier = Modifier()) {
        checkBreakOrContinueScope(this)
    }

    fun ContinueNode.visit(modifier: Modifier = Modifier()) {
        checkBreakOrContinueScope(this)
    }

    fun IfNode.visit(modifier: Modifier = Modifier()) {
        condition.visit(modifier = modifier)
        val (whenTrue, whenFalse) = factsOf(condition)
        narrowed(whenTrue) { trueBlock?.visit(modifier = modifier) }
        narrowed(whenFalse) { falseBlock?.visit(modifier = modifier) }
    }

    fun WhileNode.visit(modifier: Modifier = Modifier()) {
        condition.visit(modifier = modifier)
        body?.visit(modifier = modifier)
    }

    fun DoWhileNode.visit(modifier: Modifier = Modifier()) {
        condition.visit(modifier = modifier)
        body?.visit(modifier = modifier)
    }

    fun NavigationNode.visit(modifier: Modifier = Modifier(), lookupType: IdentifierClassifier = IdentifierClassifier.Property, isCheckWriteAccess: Boolean = false): DataType {
        val pkgResolver = packageResolver
        if (pkgResolver != null && lookupType == IdentifierClassifier.Property) {
            val chain = extractDottedNavigationChain(this)
            if (chain != null && chain.size >= 2 && !isShadowedLocalOrSymbol(chain.first())) {
                val prefix = chain.dropLast(1)
                if (pkgResolver.isPackagePrefix(prefix)) {
                    recordNegativeLookup(LookupKind.PROPERTY, null, chain.first(), null)
                    val pkgName = prefix.joinToString(".")
                    val memberName = chain.last()
                    pkgResolver.resolveQualifiedProperty(pkgName, memberName, member.position)?.let { prop ->
                        if (isCheckWriteAccess && !prop.isMutable) {
                            throw SemanticException(position, "`$memberName` is a `val`, which cannot be reassigned: declare it with `var`")
                        }
                        val ref = VariableReferenceNode(member.position, memberName, transformedRefName = prop.transformedName, type = prop.typeNode)
                        resolvedPackageTarget = ref
                        type = prop.typeNode
                        recordNegativeLookup(LookupKind.PROPERTY, null, "$pkgName.$memberName", prop.transformedName)
                        return prop.dataType
                    }
                    pkgResolver.resolveQualifiedClass(pkgName, memberName, member.position)?.let { clazz ->
                        checkClassVisibility(member.position, clazz)
                        val classTypeNode = ClassTypeNode(TypeNode(member.position, clazz.fullQualifiedName, null, false))
                        val ref = VariableReferenceNode(member.position, memberName, type = classTypeNode)
                        resolvedPackageTarget = ref
                        type = classTypeNode
                        recordNegativeLookup(LookupKind.CLASS, null, "$pkgName.$memberName", clazz.fullQualifiedName)
                        return classTypeNode.unboxClassTypeAsCompanion().toDataType()
                    }
                    if (pkgResolver.isPackagePrefix(chain)) {
                        type = TypeNode(member.position, "<package:${chain.joinToString(".")}>", null, false)
                        return UnitType()
                    }
                    throw SemanticException(member.position, "Unresolved qualified reference `$pkgName.$memberName`")
                }
            }
        }
        subject.visit(modifier = modifier)

        member.visit(modifier = modifier)

        // find member
        val subjectType = subject.type().unboxClassTypeAsCompanion().toDataType()
        log.v { "NavigationNode pos=${position} member=${member.name} subjectType = ${subjectType.descriptiveName} ${subjectType.nameWithNullable} ${subjectType.isNullable}" }
        val subjectTypesToSearch = if (operator == "?." && subjectType.isNullable) {
            listOf(subjectType.copyOf(isNullable = false), subjectType)
        } else {
            listOf(subjectType)
        }

        val memberName = member.name

        for (subjectType in subjectTypesToSearch) {
            val clazz = subjectType.resolveTypeParameterAsUpperBound().nameWithNullable
                .let {
                    currentScope.findClass(it)
                        ?: throw RuntimeException("Cannot find class `$it`")
                }
                .first
            if (lookupType == IdentifierClassifier.Property) {
                clazz.findMemberPropertyWithoutAccessor(memberName)?.let { property ->
                    clazz.findMemberPropertyVisibility(memberName)?.let { (vis, declClass) ->
                        checkMemberVisibility(member.position, memberName, vis, declClass, clazz)
                    }
                    if (isCheckWriteAccess && !property.isMutable) {
                        throw SemanticException(position, "`$memberName` is a `val`, which cannot be reassigned: declare it with `var`")
                    }
                    memberType = NavigationNode.MemberType.Direct
                    recordNegativeLookup(LookupKind.PROPERTY, subjectType.descriptiveName, memberName, "${clazz.fullQualifiedName}.$memberName")
                    return subjectType
                }
                clazz.findMemberPropertyCustomAccessor(memberName)?.let { accessor ->
                    clazz.findMemberPropertyVisibility(memberName)?.let { (vis, declClass) ->
                        checkMemberVisibility(member.position, memberName, vis, declClass, clazz)
                    }
                    if (isCheckWriteAccess) {
                        if (accessor.setter == null) {
                            throw SemanticException(position, "Setter for `$memberName` is not declared")
                        }
                    } else if (accessor.getter == null) {
                        throw SemanticException(position, "Getter for `$memberName` is not declared")
                    }
                    memberType = NavigationNode.MemberType.Direct
                    recordNegativeLookup(LookupKind.PROPERTY, subjectType.descriptiveName, memberName, "${clazz.fullQualifiedName}.$memberName")
                    return subjectType
                }
                if (clazz.fullQualifiedName.endsWith(".Companion") && !subjectType.isNullable) {
                    val originalClassName = clazz.fullQualifiedName.removeSuffix(".Companion")
                    val originalClass = currentScope.findClass(originalClassName)?.first
                        ?: throw RuntimeException("Cannot find class $originalClassName")

                    if (ClassModifier.enum in originalClass.modifiers && originalClass.enumValues.containsKey(memberName)) {
                        memberType = NavigationNode.MemberType.Enum
                        return subjectType
                    }
                }
                val resolvedSubjectType = subjectType.toTypeNode()
//                .let {
//                    if (subject is ClassInstance) {
//                        it.resolveGenericParameterTypeArguments(subject.typeArgumentByName.mapValues { it.value.toTypeNode() })
//                    } else {
//                        it
//                    }
//                }
                currentScope.findExtensionPropertyByDeclarationIncludingSuperClasses(resolvedSubjectType, memberName)
                    ?.let {
                        if (isCheckWriteAccess && it.second.setter == null) {
                            throw SemanticException(position, "Setter for `$memberName` is not declared")
                        } else if (!isCheckWriteAccess && it.second.getter == null) {
                            throw SemanticException(position, "Getter for `$memberName` is not declared")
                        }
                        transformedRefName = it.first
                        memberType = NavigationNode.MemberType.Extension
                        recordNegativeLookup(LookupKind.EXTENSION_PROPERTY, subjectType.descriptiveName, memberName, it.first)
                        return subjectType
                    }
            } else {
                if (clazz.findMemberFunctionsByDeclaredName(memberName).isNotEmpty()) {
                    memberType = NavigationNode.MemberType.Direct
                    return subjectType
                }
                if (currentScope.findExtensionFunctionsIncludingSuperClasses(subjectType, memberName).isNotEmpty()) {
                    memberType = NavigationNode.MemberType.Extension
                    return subjectType
                }
            }
        }
        if (subjectType.isNullable && operator == ".") {
            val nonNull = subjectType.copyOf(isNullable = false)
            val clazz = currentScope.findClass(nonNull.resolveTypeParameterAsUpperBound().nameWithNullable)?.first
            if (memberName in currentScope.memberNamesOf(nonNull, clazz)) {
                throw SemanticException(member.position, mayBeNull(subject, "?.$memberName"))
            }
        }
        val clazz = currentScope.findClass(subjectType.resolveTypeParameterAsUpperBound().nameWithNullable)?.first
        throw SemanticException(
            member.position,
            "`${subjectType.descriptiveName}` has no member `$memberName`" + didYouMean(memberName, currentScope.memberNamesOf(subjectType, clazz)),
        )
    }

    /** "This lambda takes 2 parameters, but is given 1", where a lambda's parameters do not match what it is given. */
    private fun lambdaTakes(written: Int, given: Int): String {
        fun parameters(count: Int) = if (count == 1) "1 parameter" else "$count parameters"
        return "This lambda takes ${parameters(written)}, but is given $given"
    }

    /** "`s` may be null: write `s?.length`, ...", where [subject], which may be null, is read with [access]. */
    private fun mayBeNull(subject: ASTNode, access: String): String {
        val name = (subject as? VariableReferenceNode)?.variableName
        return if (name != null) {
            "`$name` may be null: write `$name$access`, or check that `$name` is not null first"
        } else {
            "This may be null: write `$access`, or check that it is not null first"
        }
    }

    /** "; did you mean `box`?", where one of [names] is a slip of the keys from [name]; otherwise nothing. */
    private fun didYouMean(name: String, names: Collection<String>): String {
        val most = if (name.length <= 3) 1 else 2
        return names.asSequence()
            .filter { it != name && it.firstOrNull()?.isLetter() == true && it.all { c -> c.isLetterOrDigit() || c == '_' } }
            .map { it to editDistance(name.lowercase(), it.lowercase()) }
            .filter { (_, distance) -> distance <= most }
            .minWithOrNull(compareBy<Pair<String, Int>> { it.second }.thenBy { it.first })
            ?.let { "; did you mean `${it.first}`?" }
            .orEmpty()
    }

    private fun editDistance(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val current = IntArray(b.length + 1)
            current[0] = i
            for (j in 1..b.length) {
                current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            previous = current
        }
        return previous[b.length]
    }

    /** `(width: Length, depth: Length)`: what [callable] takes, as a script writes a call to it. */
    private fun takes(callable: FindCallableResult): String = callable.arguments.joinToString(", ", "(", ")") {
        when (it) {
            is FunctionValueParameterNode -> {
                val vararg = if (FunctionValueParameterModifier.vararg in it.modifiers) "vararg " else ""
                "$vararg${it.name}: ${it.type.descriptiveName()}"
            }
            is DataType -> it.descriptiveName
            else -> it.toString()
        }
    }

    /**
     * Why no callable [name] takes the arguments of this call: nothing of that name is declared, or it is a value and not
     * a function, or each one of that name takes something else. Where one argument alone is amiss, that argument is the
     * place; otherwise [namePosition], the name's.
     */
    private fun FunctionCallNode.noMatchingCall(
        namePosition: SourcePosition,
        name: String,
        receiverType: DataType?,
        receiver: ASTNode?,
        modifierFilter: SearchFunctionModifier,
    ): SemanticException {
        val given = arguments.map { FunctionCallArgumentInfo(it.name, it.type(ResolveTypeModifier(isSkipGenerics = true)).toDataType()) }
        val candidates = currentScope.findCallablesNamed(currentScope, name, receiverType, modifierFilter)
        if (candidates.isEmpty()) {
            if (receiverType != null && receiver != null && receiverType.isNullable) {
                val nonNull = receiverType.copyOf(isNullable = false)
                if (currentScope.findCallablesNamed(currentScope, name, nonNull, modifierFilter).isNotEmpty()) {
                    return SemanticException(namePosition, mayBeNull(receiver, "?.$name(...)"))
                }
            }
            if (receiverType != null) {
                val clazz = currentScope.findClass(receiverType.resolveTypeParameterAsUpperBound().nameWithNullable)?.first
                return SemanticException(
                    namePosition,
                    "`${receiverType.descriptiveName}` has no function `$name`" + didYouMean(name, currentScope.memberNamesOf(receiverType, clazz)),
                )
            }
            currentScope.getPropertyTypeOrNull(name)?.let { (property, _) ->
                return SemanticException(namePosition, "`$name` is a value of type `${property.type.descriptiveName}`, not a function")
            }
            return SemanticException(namePosition, "`$name` is not declared" + didYouMean(name, currentScope.declaredNames()))
        }
        val single = candidates.singleOrNull()
        val parameters = single?.arguments?.filterIsInstance<FunctionValueParameterNode>()?.takeIf { it.size == single.arguments.size }
        if (single != null && parameters != null) {
            arguments.firstOrNull { argument -> argument.name != null && parameters.none { it.name == argument.name } }?.let { unknown ->
                return SemanticException(unknown.position, "`$name` has no parameter `${unknown.name}`: it takes ${takes(single)}")
            }
            val varargIndex = varargIndexOf(parameters)
            val mapped = argumentParameters(
                argumentNames = given.map { it.name },
                isLastArgumentLambda = given.lastOrNull()?.type is FunctionType,
                parameterNames = parameters.map { it.name },
                varargIndex = varargIndex,
            )
            val isComplete = (varargIndex >= 0 || arguments.size <= parameters.size) && mapped.none { it < 0 } &&
                parameters.indices.all { p -> p == varargIndex || parameters[p].defaultValue != null || p in mapped }
            // The one argument the function does not take, where its type is known without the call's type arguments.
            val amiss = if (!isComplete) emptyList() else arguments.indices.filter { i ->
                val expected = runCatching { currentScope.typeNodeToDataType(parameters[mapped[i]].type) }.getOrNull()
                expected != null && given[i].type !is FunctionType && !expected.isConvertibleFrom(given[i].type)
            }
            amiss.singleOrNull()?.let { i ->
                val parameter = parameters[mapped[i]]
                val expected = parameter.type.descriptiveName()
                val actual = given[i].type.descriptiveName
                return TypeMismatchException(
                    position = arguments[i].value.start(),
                    expected = expected,
                    actual = actual,
                    detail = "`$name` takes `$expected` as `${parameter.name}`, not `$actual`",
                )
            }
        }
        val shown = candidates.take(4).joinToString(" or ") { takes(it) } + if (candidates.size > 4) " or others" else ""
        val written = given.joinToString(", ", "(", ")") { argument ->
            (argument.name?.let { "$it = " } ?: "") + if (argument.type is FunctionType) "{ ... }" else argument.type.descriptiveName
        }
        return SemanticException(namePosition, "`$name` takes $shown, not $written")
    }

    /** Where [this] expression starts: its leftmost part, as `a` in `a + b`. */
    private fun ASTNode.start(): SourcePosition = when (this) {
        is BinaryOpNode -> node1.start()
        is NavigationNode -> subject.start()
        is FunctionCallNode -> function.start()
        is IndexOpNode -> subject.start()
        is InfixFunctionCallNode -> node1.start()
        is ElvisOpNode -> primaryNode.start()
        is AsOpNode -> expression.start()
        else -> position
    }

    /** Refuses `if` without `else` where its value is read: Kotlin gives it none where its condition is false. */
    private fun requireValue(node: ASTNode?) {
        if (node is IfNode && node.falseBlock == null) {
            throw SemanticException(node.position, "An `if` that gives a value needs an `else` branch")
        }
    }

    fun IndexOpNode.visit(modifier: Modifier = Modifier(), isWriteOnly: Boolean = false) {
        if (hasFunctionCall != null) {
            return
        }
        if (isWriteOnly) {
            subject.visit(modifier)
            arguments.forEach { arg ->
                arg.visit(modifier)
                arg.type()
            }
            hasFunctionCall = false
        } else {
            hasFunctionCall = true
            call = FunctionCallNode(
                function = NavigationNode(position, subject, ".", ClassMemberReferenceNode(position, "get")),
                arguments = arguments.mapIndexed { index, it -> FunctionCallArgumentNode(it.position, index = index, value = it) },
                declaredTypeArguments = emptyList(),
                position = position,
                modifierFilter = SearchFunctionModifier.OperatorFunctionOnly,
            )
            call!!.visit(modifier)
        }
    }

    fun ClassDeclarationNode.visit(modifier: Modifier = Modifier()) {
        val fullQualifiedClassName = fullQualifiedName
        val classType = TypeNode(
            position = position,
            name = fullQualifiedClassName,
            arguments = typeParameters.map { TypeNode(it.position, it.name, null, false) }.emptyToNull(),
            isNullable = false,
        )

        val declarationScope = currentScope

        if (ClassModifier.enum in modifiers) {
            if (ClassModifier.open in modifiers) {
                throw SemanticException(position, "An enum class cannot be applied with an 'open' modifier")
            }
            if (!superInvocations.isNullOrEmpty()) {
                throw SemanticException(position, "Enum class cannot inherit classes or interfaces")
            }
        }
        if (ClassModifier.abstract in modifiers) {
            inferredModifiers += ClassModifier.open
        }
        if (isInterface) {
            val unsupportedModifiers = modifiers - setOf(ClassModifier.abstract, ClassModifier.open)
            if (unsupportedModifiers.isNotEmpty()) {
                throw SemanticException(position, "Modifiers ${unsupportedModifiers.joinToString(", ")} are not applicable to interfaces")
            }
            inferredModifiers += ClassModifier.open
            inferredModifiers += ClassModifier.abstract
        }

        // Declare nullable class type
        val nullableClassDef = ClassDefinition(
            currentScope = currentScope,
            name = "$name?",
            fullQualifiedName = "$fullQualifiedClassName?",
            isInterface = isInterface,
            modifiers = emptySet(),
            typeParameters = typeParameters,
            isInstanceCreationAllowed = false,
            orderedInitializersAndPropertyDeclarations = emptyList(),
            declarations = emptyList(),
            rawMemberProperties = emptyList(),
            memberFunctions = emptyList(),
            primaryConstructor = null,
            visibility = visibility,
            declaringModuleId = activeModuleId,
            declaringFile = activeFilePath,
        ).also { it.attachToSemanticAnalyzer(this@SemanticAnalyzer) }
        if (allowReplacePredeclaredClass) {
            declarationScope.putClassAlias(nullableClassDef.fullQualifiedName, nullableClassDef)
        } else {
            declarationScope.declareClass(position, nullableClassDef)
        }

        // Declare companion object
        val companionClassDef = ClassDefinition(
            currentScope = currentScope,
            name = "$name.Companion",
            fullQualifiedName = "$fullQualifiedClassName.Companion",
            modifiers = emptySet(),
            typeParameters = emptyList(),
            isInstanceCreationAllowed = false,
            orderedInitializersAndPropertyDeclarations = emptyList(),
            declarations = emptyList(),
            rawMemberProperties = emptyList(),
            memberFunctions = buildList {
                if (ClassModifier.enum in modifiers) {
                    add(CustomFunctionDeclarationNode(CustomFunctionDefinition(
                        position = position,
                        receiverType = "$fullQualifiedClassName.Companion",
                        functionName = "valueOf",
                        returnType = classType.descriptiveName(),
                        parameterTypes = listOf(CustomFunctionParameter("value", "String")),
                        executable = { interpreter, receiver, args, typeArgs ->
                            throw NotImplementedError()
                        }
                    )))
                }
            },
            primaryConstructor = null,
            visibility = visibility,
            declaringModuleId = activeModuleId,
            declaringFile = activeFilePath,
        ).also { it.attachToSemanticAnalyzer(this@SemanticAnalyzer) }
        if (allowReplacePredeclaredClass) {
            declarationScope.putClassAlias(companionClassDef.fullQualifiedName, companionClassDef)
        } else {
            declarationScope.declareClass(position, companionClassDef)
        }

        if (ClassModifier.enum in modifiers) {
            ExtensionProperty(
                declaredName = "entries",
                receiver = "$fullQualifiedClassName.Companion",
                type = "List<${classType.descriptiveName()}>",
                getter = { _, _, _ -> throw NotImplementedError() }
            ).also {
                it.generateTransformedName()
                declarationScope.declareExtensionProperty(position, it.transformedName!!, it)
                executionEnvironment.registerGeneratedMapping(
                    type = ExecutionEnvironment.SymbolType.ExtensionProperty,
                    receiverType = it.receiver,
                    name = it.declaredName,
                    transformedName = it.transformedName!!,
                )
            }
        }

        pushScope(name, ScopeType.Class)
        // copy this class's type parameter to superclass scope, so that
        // generic types in superclass can be resolved when it returns to this class.
        // declared type parameters here will be overwritten in this class's scope
        typeParameters.forEach {
            currentScope.declareTypeAlias(it.position, it.name, it.typeUpperBound)
        }

        val interfaceInvocations: List<TypeNode>
        val superClassInvocation: FunctionCallNode?
        if (isInterface) {
            superInvocations?.firstOrNull { it is FunctionCallNode }
                ?.let {
                    throw SemanticException(it.position, "Interface cannot inherit a class")
                }
            interfaceInvocations = superInvocations?.filterIsInstance<TypeNode>() ?: emptyList()
            superClassInvocation = null
        } else {
            val superClassInvocations = superInvocations?.filterIsInstance<FunctionCallNode>()
            if ((superClassInvocations?.size ?: 0) > 1) {
                throw SemanticException(superClassInvocations!![1].position, "A class can only inherit at most one other class")
            }
            interfaceInvocations = superInvocations?.filterIsInstance<TypeNode>() ?: emptyList()
            superClassInvocation = superClassInvocations?.firstOrNull()
        }

        pushScope(name, ScopeType.Class)
        val superClassScope = currentScope
        val superClass = (superClassInvocation?.function as? TypeNode)
            ?.let { typeNode ->
                val resolved = declarationScope.findClass(typeNode.transformedRefName ?: typeNode.name)
                    ?: throw SemanticException(typeNode.position, "Super class `${typeNode.name}` not found")
                if (typeNode.transformedRefName == null && resolved.first.fullQualifiedName != typeNode.name) {
                    typeNode.transformedRefName = resolved.first.fullQualifiedName
                }
                checkClassVisibility(typeNode.position, resolved.first)
                resolved
            }
            ?.first
            ?.also { if (it.isInterface) throw SemanticException(superClassInvocation!!.position, "Interface cannot be constructed") }
        if (superClass != null && ClassModifier.open !in superClass.modifiers) {
            throw SemanticException(superClassInvocation!!.position, "A class can only extend from an open class")
        }
        val superInterfaces = interfaceInvocations.map {
            val clazz = currentScope.findClass(it.transformedRefName ?: it.name)?.first
                ?: throw SemanticException(it.position, "Interface ${it.name} cannot be found")
            if (it.transformedRefName == null && clazz.fullQualifiedName != it.name) {
                it.transformedRefName = clazz.fullQualifiedName
            }
            checkClassVisibility(it.position, clazz)
            if (!clazz.isInterface) {
                throw SemanticException(it.position, "${it.name} is not an interface")
            }
            clazz
        }
        val superClassProperties = superClass?.getAllMemberProperties()

        fun checkForOverriddenProperties(property: PropertyDeclarationNode) {
            if (superClassProperties?.containsKey(property.name) == true) {
                if (PropertyModifier.override !in property.modifiers) {
                    throw SemanticException(property.position, "A property cannot override anything without the `override` modifier")
                }
                if (superClass.findDeclarations { _, it ->
                    it is PropertyDeclarationNode && it.name == property.name
                }.any { PropertyModifier.open !in (it as PropertyDeclarationNode).modifiers }) {
                    throw SemanticException(property.position, "A property can only override another property marked as `open`")
                }
            } else {
                if (PropertyModifier.override in property.modifiers) {
                    throw SemanticException(property.position, "Property `${property.name}` overrides nothing")
                }
            }
        }

        pushScope(name, ScopeType.Class)
        run {
            var numExtraSuperScopes = 0

            typeParameters.forEach {
                currentScope.declareTypeAlias(it.position, it.name, it.typeUpperBound)
            }
            primaryConstructor?.visit(modifier = modifier)
            superClassInvocation?.visit(modifier = modifier, isSuperClassInvocation = true)

            val currentClassScope = currentScope

            if (superClassInvocation != null) {
                popScope()

                val type = superClassInvocation.type()
                val superClassMemberResolver = ClassMemberResolver.create(superClassScope, superClass!!, type.arguments ?: emptyList())
                superClassMemberResolver?.forEachSuperClassesFromRoot { index, clazz, typeResolutions, typeUpperBounds ->
                    pushScope(clazz.fullQualifiedName, ScopeType.Class)
                    ++numExtraSuperScopes
                    val hiddenProps = clazz.getDeclaredPropertiesInThisClass().keys.filterTo(mutableSetOf()) { propName ->
                        val vis = clazz.findMemberPropertyVisibility(propName, inThisClassOnly = true)?.first ?: VisibilityModifier.PUBLIC
                        vis == VisibilityModifier.PRIVATE ||
                            (vis == VisibilityModifier.INTERNAL && activeModuleId != null && clazz.declaringModuleId != null && activeModuleId != clazz.declaringModuleId)
                    }
                    val hiddenFuncs = clazz.getMemberFunctionsDeclaredInThisClass().values.mapNotNullTo(mutableSetOf()) { fn ->
                        val hidden = fn.visibility == VisibilityModifier.PRIVATE ||
                            (fn.visibility == VisibilityModifier.INTERNAL && activeModuleId != null && clazz.declaringModuleId != null && activeModuleId != clazz.declaringModuleId)
                        if (hidden) fn.transformedRefName else null
                    }
                    clazz.currentScope?.let {
                        currentScope.mergeDeclarationsFrom(
                            position = position,
                            other = it,
                            typeAliasResolution = typeResolutions,
                            hiddenPropertyNames = hiddenProps,
                            hiddenFunctionTransformedNames = hiddenFuncs,
                        )
                    }
                    log.d { "scope [$index]. ${clazz.fullQualifiedName}" }
                    currentScope.printSymbolTableStack()
                }

                // "push" `currentClassScope` to the top
                pushScope(currentClassScope)
            }

            if (isInterface) {
                if (primaryConstructor != null) {
                    throw SemanticException(primaryConstructor.position, "Interface cannot have a constructor")
                }
                declarations.forEach {
                    when (it) {
                        is FunctionDeclarationNode -> if (it.body != null) {
                            throw SemanticException(it.position, "Concrete functions in interfaces are not supported")
                        } else {
                            it.inferredModifiers += FunctionModifier.abstract
                            it.inferredModifiers += FunctionModifier.open
                        }
                        is PropertyDeclarationNode -> throw SemanticException(it.position, "Properties in interfaces are not supported")
                        else -> throw SemanticException(it.position, "Declarations other than abstract functions in interfaces are not supported")
                    }
                }
            }

            val nonPropertyArguments = primaryConstructor?.parameters
                ?.filter { !it.isProperty }
            primaryConstructor?.parameters?.forEach {
                currentScope.undeclareProperty(it.parameter.name)
                currentScope.unregisterTransformedSymbol(IdentifierClassifier.Property, it.parameter.transformedRefName!!, it.parameter.name)
            }
            primaryConstructor?.parameters
                ?.filter { it.isProperty }
                ?.forEach {
                    val p = it.parameter
                    currentScope.declareProperty(position = p.position, name = p.name, type = p.type, isMutable = it.isMutable)
                    currentScope.registerTransformedSymbol(
                        position = p.position,
                        identifierClassifier = IdentifierClassifier.Property,
                        transformedName = p.transformedRefName!!,
                        originalName = p.name
                    )
                    currentScope.assign(p.name, SemanticDummyRuntimeValue(currentScope.getPropertyType(p.name).first.type))
                }

            val classDefinition = ClassDefinition(
                currentScope = currentScope!!,
                name = name,
                fullQualifiedName = fullQualifiedName,
                isInterface = isInterface,
                modifiers = modifiers,
                typeParameters = typeParameters,
                isInstanceCreationAllowed = !isInterface,
                primaryConstructor = primaryConstructor,
                rawMemberProperties = primaryConstructor?.parameters
                    ?.filter { it.isProperty }
                    ?.map {
                        val p = it.parameter
                        PropertyDeclarationNode(
                            position = p.position,
                            name = p.name,
                            declaredModifiers = it.modifiers,
                            typeParameters = emptyList(),
                            receiver = classType,
                            declaredType = p.type,
                            isMutable = it.isMutable,
                            initialValue = p.defaultValue,
                            transformedRefName = p.transformedRefName,
                            visibility = it.visibility,
                        ).also { checkForOverriddenProperties(it) }
                    } ?: emptyList() /* intentionally exclude non-constructor property declarations, in order to allow inferring types */,
                memberFunctions = declarations
                    .filterIsInstance<FunctionDeclarationNode>(),
                orderedInitializersAndPropertyDeclarations = declarations
                    .filter { it is ClassInstanceInitializerNode || it is PropertyDeclarationNode },
                declarations = declarations,
                superClassInvocation = superClassInvocation,
                superClass = superClass,
                superInterfaceTypes = interfaceInvocations,
                superInterfaces = superInterfaces,
                visibility = visibility,
                declaringModuleId = activeModuleId,
                declaringFile = activeFilePath,
            )
            if (allowReplacePredeclaredClass) {
                declarationScope.putClassAlias(classDefinition.fullQualifiedName, classDefinition)
            } else {
                declarationScope.declareClass(position, classDefinition)
            }
            classDefinition.attachToSemanticAnalyzer(this@SemanticAnalyzer)
            onClassFinalized?.invoke(this, classDefinition)
            enclosingClassStack.addLast(classDefinition)
            try {

            // define an empty class for ClassMemberResolver's use to resolve functions from superclasses and
            // interfaces, not to resolve members from current class
            val emptyClassDefinition = classDefinition.copyAsEmptyClass()
            val classMemberResolver = ClassMemberResolver.create(currentScope, emptyClassDefinition, null)

            // typeParameters.map { it.typeUpperBound ?: TypeNode("Any", null, true) }.emptyToNull()
            val pseudoTypeArguments = typeParameters.map { TypeNode(it.position, it.name, null, false) }.emptyToNull()
            currentScope.declareProperty(position, "this", TypeNode(SourcePosition.NONE, name, pseudoTypeArguments, false), false)
//            currentScope.registerTransformedSymbol(position, IdentifierClassifier.Property, "this", "this")
            currentScope.declareProperty(position, "this/${fullQualifiedClassName}", TypeNode(SourcePosition.NONE, name, pseudoTypeArguments, false), false)
            currentScope.registerTransformedSymbol(position, IdentifierClassifier.Property, "this/${fullQualifiedClassName}", "this")

            classDefinition.superClassInvocation?.let { superClassInvocation ->
                currentScope.declareProperty(position, "super", superClassInvocation.type(), false)
                currentScope.registerTransformedSymbol(position, IdentifierClassifier.Property, "super", "super")
            }

            primaryConstructor?.parameters
                ?.filter { it.isProperty }
                ?.map { it.parameter }
                ?.forEach { currentScope.declarePropertyOwner(it.transformedRefName!!, "this/$fullQualifiedClassName") }
            declarations.filter { it is ClassInstanceInitializerNode || it is PropertyDeclarationNode }
                .forEach {
                    pushScope("init-property", ScopeType.ClassInitializer)
                    nonPropertyArguments?.forEach {
                        val parameterForClassBody = it.parameter.copy()
                        parameterForClassBody.visit(modifier = modifier, null /* TODO support generic class */, overrideTransformedName = it.parameter.transformedRefName)
                        it.transformedRefNameInBody = parameterForClassBody.transformedRefName
                    }
                    pushScope("init-property-inner", ScopeType.ClassInitializer)
                    if (it is PropertyDeclarationNode) {
                        it.visit(modifier = modifier, isClassProperty = true)
                    } else {
                        it.visit(modifier = modifier)
                    }
                    popScope()
                    popScope()
                    if (it is PropertyDeclarationNode) {
                        it.visit(modifier = modifier, isVisitInitialValue = false, isClassProperty = true)
                        checkForOverriddenProperties(it)
                        currentScope.declarePropertyOwner(it.transformedRefName!!, "this/$fullQualifiedClassName")
                        classDefinition.addProperty(currentScope, it)
                    }
                }

            declarations.filterIsInstance<FunctionDeclarationNode>()
                .forEach {
//                    it.transformedRefName = "${it.name}/${++functionDefIndex}"
//                    if (it.transformedRefName == null) {
//                        it.transformedRefName = it.toSignature(currentScope)
//                    }
                    currentScope.declareFunctionOwner(it.name, it, "this/$fullQualifiedClassName")
                }

            declarations.filterIsInstance<FunctionDeclarationNode>()
                .forEach { thisFunc ->
                    // TODO these are duplicating with ClassSemanticAnalyzer and ClassDefinition. Refactor these
                    val superClassFunctions = classMemberResolver?.findMemberFunctionsAndExactTypesByDeclaredName(thisFunc.name) ?: emptyMap()
                    val identicalSuperClassFunctions: Collection<FunctionAndTypes> = superClassFunctions.filter {
                        it.value.resolvedValueParameterTypes.size == thisFunc.valueParameters.size
                            && it.value.resolvedValueParameterTypes.withIndex().all {
                                it.value.type == thisFunc.valueParameters[it.index].type
                            }
                    }.values

                    thisFunc.visit(modifier = modifier, isClassMemberFunction = true)

                    // check type after type inference
                    identicalSuperClassFunctions.forEach { superFunc ->
                        if (currentScope.assertToDataType(thisFunc.returnType) != currentScope.assertToDataType(superFunc.resolvedReturnType)) {
                            throw SemanticException(thisFunc.position, "Return type of function `${thisFunc.name}` `${thisFunc.returnType.descriptiveName()}` is not the same as the overridden one `${superFunc.resolvedReturnType.descriptiveName()}`")
                        }
                    }
                }

            ClassSemanticAnalyzer(symbolTable = currentScope, position = position, classDefinition = classDefinition)
                .check()

            // enum
            val knownEnumNames = mutableSetOf<String>()
            enumEntries.forEach {
                if (knownEnumNames.contains(it.name)) {
                    throw SemanticException(it.position, "Enum entry `${it.name}` for class `${classDefinition.fullQualifiedName}` is duplicated")
                }
                it.visit(modifier = modifier, classDefinition.fullQualifiedName)
                knownEnumNames += it.name
            }
            classDefinition.enumValues = enumEntries.associate {
                it.name to ClassInstance(currentScope, classDefinition.fullQualifiedName, classDefinition, emptyList())
            }
            } finally {
                enclosingClassStack.removeLast()
            }

            (1..numExtraSuperScopes).forEach { popScope() }
        }
        popScope()
        popScope()
        popScope()

        if (currentScope !== declarationScope) {
            throw RuntimeException("Original scope is not restored")
        }
    }

    fun ClassPrimaryConstructorNode.visit(modifier: Modifier = Modifier()) {
        parameters.forEach { it.visit(modifier = modifier) }
    }

    fun ClassParameterNode.visit(modifier: Modifier = Modifier()) {
        parameter.visit(modifier = modifier, null /* TODO generic class */)
    }

    fun ClassInstanceInitializerNode.visit(modifier: Modifier = Modifier()) {
        block.visit(modifier = modifier)
    }

    fun ClassMemberReferenceNode.visit(modifier: Modifier = Modifier()) {
        // TODO check for write access
        // check for existence and return error
        try {
            val l = checkPropertyReadAccess(this, name)
            if (transformedRefName == null) {
                transformedRefName = "$name/$l"
            }
        } catch (_: SemanticException) {}
    }

    fun StringNode.visit(modifier: Modifier = Modifier()) {
        nodes.forEach { it.visit(modifier = modifier) }
    }

    private fun LambdaLiteralNode.isCoercedToUnit() = returnTypeUpperBound?.let { it.name == "Unit" && !it.isNullable } == true

    fun LambdaLiteralNode.visit(modifier: Modifier = Modifier()) {
//        val type = type() as FunctionTypeNode

        if (modifier.isSkipGenerics) return
        type = null // typed anew under the expected types of this visit

        symbolRecorders += SymbolReferenceSet(scopeLevel = currentScope.scopeLevel)
        pushScope(
            scopeName = label?.label?.let { "$it@" } ?: "<lambda>",
            scopeType = ScopeType.Closure,
            returnType = returnTypeUpperBound?.toDataType() //type.returnType.toDataType(),
        )

        if (parameterTypesUpperBound != null) {
            if (valueParameters.size != parameterTypesUpperBound!!.size) {
                throw SemanticException(position, lambdaTakes(valueParameters.size, parameterTypesUpperBound!!.size))
            }
            valueParameters.forEachIndexed { i, lambdaParameterNode ->
                if (lambdaParameterNode.declaredType == null) {
                    lambdaParameterNode.inferredType = parameterTypesUpperBound!![i]
                }
            }
        }

        if (receiverType != null) {
            copyReceiverIntoCurrentScope(position = position, receiver = receiverType!!, typeParameters = emptyList())
        }

        valueParameters.forEach {
            if (it.name != "_") {
                it.visit(modifier = modifier, null)
            }
        }
        // TODO provide receiver to scope if exists

        body.returnTypeUpperBound = returnTypeUpperBound
        body.visit(modifier = modifier)

        // A lambda expected to return `Unit` returns `Unit` whatever its last expression is, as in Kotlin.
        if (!isCoercedToUnit() && returnTypeUpperBound?.toDataType()?.isConvertibleFrom(body.type().toDataType()) == false) {
            throw SemanticException(position, "Lambda return type ${body.type().descriptiveName()} cannot be converted to ${returnTypeUpperBound!!.descriptiveName()}")
        }

        popScope()
        this.accessedRefs = symbolRecorders.removeLast()
        if (symbolRecorders.isNotEmpty()) {
            val symbols = symbolRecorders.last()
            symbols.properties += this.accessedRefs!!.properties
                .filter {
                    currentScope.findTransformedSymbol(IdentifierClassifier.Property, it)?.second?.scopeLevel?.let {
                        isLocalAndNotCurrentScope(it)
                    } ?: false
                }
            symbols.functions += this.accessedRefs!!.functions
                .filter {
                    currentScope.findTransformedSymbol(IdentifierClassifier.Function, it)?.second?.scopeLevel?.let {
                        isLocalAndNotCurrentScope(it)
                    } ?: false
                }
            symbols.extensionFunctions += this.accessedRefs!!.extensionFunctions
                .filter {
                    currentScope.findTransformedSymbol(IdentifierClassifier.Function, it)?.second?.scopeLevel?.let {
                        isLocalAndNotCurrentScope(it)
                    } ?: false
                }
            symbols.classes += this.accessedRefs!!.classes
            symbols.typeAlias += this.accessedRefs!!.typeAlias
        }
        type()
    }

    fun AsOpNode.visit(modifier: Modifier = Modifier()) {
        this.expression.visit(modifier = modifier)
        this.type.visit(modifier = modifier)
    }

    fun assertInOperatorCall(modifier: Modifier = Modifier(), position: SourcePosition, subject: ASTNode, iterable: ASTNode): FunctionCallNode {
        val type1 = subject.type().toDataType()
        val type2 = iterable.type().toDataType()

        if (currentScope.findMatchingCallables(
                currentSymbolTable = currentScope,
                originalName = "contains",
                receiverType = type2,
                arguments = listOf(FunctionCallArgumentInfo(name = null, type = type1)),
                modifierFilter = SearchFunctionModifier.OperatorFunctionOnly,
            ).isNotEmpty()
        ) {
            return FunctionCallNode(
                function = NavigationNode(position, iterable, ".", ClassMemberReferenceNode(position, "contains")),
                arguments = listOf(FunctionCallArgumentNode(position = subject.position, index = 0, value = subject)),
                declaredTypeArguments = emptyList(),
                position = position,
                modifierFilter = SearchFunctionModifier.OperatorFunctionOnly,
            ).also { it.visit(modifier = modifier) }
        } else {
            throw SemanticException(position, "Operator function `contains` for type ${type2.descriptiveName} not found.")
        }
    }

    fun InfixFunctionCallNode.visit(modifier: Modifier = Modifier()) {
        this.node1.visit(modifier = modifier)
        this.node2.visit(modifier = modifier)

        when (functionName) {
            in setOf("to", "is", "!is") -> {}
            in setOf("in", "!in") -> {
                call = assertInOperatorCall(modifier = modifier, position = position, subject = node1, iterable = node2)
            }
            else -> {
                val type1 = node1.type().toDataType()
                val type2 = node2.type().toDataType()

                if (currentScope.findMatchingCallables(
                        currentSymbolTable = currentScope,
                        originalName = functionName,
                        receiverType = type1,
                        arguments = listOf(FunctionCallArgumentInfo(name = null, type = type2)),
                        modifierFilter = SearchFunctionModifier.InfixFunctionOnly,
                    ).isNotEmpty()
                ) {
                    call = FunctionCallNode(
                        function = NavigationNode(position, node1, ".", ClassMemberReferenceNode(position, functionName)),
                        arguments = listOf(FunctionCallArgumentNode(position = node2.position, index = 0, value = node2)),
                        declaredTypeArguments = emptyList(),
                        position = position,
                        modifierFilter = SearchFunctionModifier.InfixFunctionOnly,
                    ).also { it.visit(modifier = modifier) }
                } else if (resolveBuiltinBitwiseInfixType(functionName, type1, type2) != null) {
                    // Built-in Kotlin bitwise/shift infix operation on primitive integers/booleans.
                } else {
                    throw SemanticException(position, "Infix function `$functionName` for type ${type1.descriptiveName} not found.")
                }
            }
        }

        type()
    }

    fun ElvisOpNode.visit(modifier: Modifier = Modifier()) {
        this.primaryNode.visit(modifier = modifier)
        this.fallbackNode.visit(modifier = modifier)

        type()
    }

    fun ThrowNode.visit(modifier: Modifier = Modifier()) {
        this.value.visit(modifier = modifier)
        val type = this.value.type()
        if (!typeRegistry["Throwable"]!!.toDataType().isAssignableFrom(type.toDataType())) {
            throw SemanticException(value.position, "Expression type ${type.descriptiveName()} is not a throwable value")
        }
    }

    fun CatchNode.visit(modifier: Modifier = Modifier()) {
        if (!typeRegistry["Throwable"]!!.toDataType().isAssignableFrom(catchType.toDataType())) {
            throw SemanticException(catchType.position, "${catchType.descriptiveName()} is not a throwable value")
        }

        pushScope(
            scopeName = "<catch>",
            scopeType = ScopeType.ExtraWrap,
            returnType = null,
        )

        if (valueName != "_") {
            currentScope.declareProperty(position = position, name = valueName, type = catchType, isMutable = false)
            currentScope.assign(
                name = valueName,
                value = SemanticDummyRuntimeValue(currentScope.typeNodeToPropertyType(catchType, false)!!.type)
            )
            valueTransformedRefName = "$valueName/${currentScope.scopeLevel}"
            currentScope.registerTransformedSymbol(
                position = position,
                identifierClassifier = IdentifierClassifier.Property,
                transformedName = valueTransformedRefName!!,
                originalName = valueName
            )
        }

        this.block.visit(modifier = modifier)
        type()

        popScope()
    }

    fun TryNode.visit(modifier: Modifier = Modifier()) {
        mainBlock.visit(modifier = modifier)
        catchBlocks.forEach { it.visit(modifier = modifier) }
        finallyBlock?.visit(modifier = modifier)

        type()
    }

    fun WhenSubjectNode.visit(modifier: Modifier = Modifier()) {
        value.visit(modifier = modifier)
        val valueType = value.type()
        if (declaredType != null && !declaredType.toDataType().isAssignableFrom(valueType.toDataType())) {
            throw TypeMismatchException(declaredType.position, declaredType.descriptiveName(), valueType.descriptiveName())
        }
        type = declaredType ?: valueType

        if (hasValueDeclaration()) {
            currentScope.declareProperty(position = position, name = valueName!!, type = type!!, isMutable = false)
            currentScope.assign(
                name = valueName,
                value = SemanticDummyRuntimeValue(currentScope.typeNodeToPropertyType(type!!, false)!!.type)
            )
            valueTransformedRefName = "$valueName/${currentScope.scopeLevel}"
            currentScope.registerTransformedSymbol(
                position = position,
                identifierClassifier = IdentifierClassifier.Property,
                transformedName = valueTransformedRefName!!,
                originalName = valueName
            )
        }
    }

    fun WhenConditionNode.visit(modifier: Modifier = Modifier(), subject: ASTNode?) {
        expression.visit(modifier = modifier)
        val expressionType = expression.type()
        val isWithoutSubject = subject == null

        if (isWithoutSubject) {
            if (testType != WhenConditionNode.TestType.Regular) {
                throw SemanticException(expression.position, "Only boolean expression is allowed in a `when` expression without subject")
            }
            if (!typeRegistry["Boolean"]!!.toDataType().isAssignableFrom(expressionType.toDataType())) {
                throw SemanticException(expression.position, "Only boolean expression is allowed in a `when` expression without subject")
            }
        }

        if (testType == WhenConditionNode.TestType.TypeTest && expression !is TypeNode) {
            throw SemanticException(expression.position, "`is` must be followed by a type")
        }

        if (testType == WhenConditionNode.TestType.RangeTest) {
            call = assertInOperatorCall(
                modifier = modifier,
                position = position,
                subject = subject!!,
                iterable = expression
            )
        }

        type = expressionType
    }

    fun WhenEntryNode.visit(modifier: Modifier = Modifier(), subject: ASTNode?) {
        if (subject == null && conditions.size > 1) {
            throw SemanticException(position, "Use '||' instead of commas in when-condition for 'when' without argument")
        }
        conditions.forEach { it.visit(modifier = modifier, subject = subject) }

        body.visit(modifier = modifier)
        bodyType = body.type()
    }

    fun WhenNode.visit(modifier: Modifier = Modifier()) {
        pushScope(
            scopeName = "<when>",
            scopeType = ScopeType.WhenOuter,
            returnType = null,
        )

        subject?.visit(modifier = modifier)

        val numOfElse = entries.count { it.isElseCondition() }
        if (numOfElse < 1) {
            throw SemanticException(position, "A `when` needs an `else` branch: add `else -> ...`")
        }
        if (numOfElse > 1) {
            throw SemanticException(position, "`when` expression can only contain one `else` branch")
        }
        val elseIndex = entries.indexOfFirst { it.isElseCondition() }
        if (elseIndex != entries.lastIndex) {
            throw SemanticException(entries[elseIndex].position, "`else` branch must be the last branch of a `when` expression")
        }

        // An entry is read where its condition holds and the earlier entries' did not: `is Int -> x * 2` reads `x` as an Int.
        val subjectName = subject?.let { it.valueTransformedRefName ?: stableName(it.value) }
        var earlier = emptyMap<String, TypeNode>()
        entries.forEach { entry ->
            val condition = entry.conditions.singleOrNull()
            val casts = when {
                condition == null -> emptyMap()
                subject == null -> factsOf(condition.expression).first
                condition.testType == WhenConditionNode.TestType.TypeTest && !condition.isNegateResult && subjectName != null ->
                    (condition.expression as? TypeNode)?.let { mapOf(subjectName to it) }.orEmpty()
                else -> emptyMap()
            }
            narrowed(earlier + casts) { entry.visit(modifier = modifier, subject = subject) }
            if (subject == null && condition != null) earlier = earlier + factsOf(condition.expression).second
        }

        // there is at least 1 else branch, so there is at least 1 branch
        type = superTypeOf(*entries.map { it.bodyType }.toTypedArray())

        popScope()
    }

    fun EnumEntryNode.visit(modifier: Modifier = Modifier(), className: String = "") {
        if (className.isEmpty()) throw RuntimeException("Missing className")
        call = FunctionCallNode(
            function = VariableReferenceNode(SourcePosition.NONE, className),
            arguments = arguments,
            declaredTypeArguments = emptyList(),
            position = position,
            isSuperclassConstruction = false,
        ).also { it.visit(modifier = modifier, isSkipConstructionSecurityCheck = true) }
    }

    fun ForNode.visit(modifier: Modifier = Modifier()) {
        subject.visit(modifier = modifier)
        val subjectType = subject.type().toDataType()

        pushScope(
            scopeName = "<for>",
            scopeType = ScopeType.For,
            returnType = null,
        )

        currentScope.declareProperty(subject.position, "#subject", subjectType.toTypeNode(), false)
        currentScope.registerTransformedSymbol(subject.position, IdentifierClassifier.Property, "#subject", "#subject")
        currentScope.assign("#subject", SemanticDummyRuntimeValue(subjectType))

        val call = FunctionCallNode(
            function = NavigationNode(
                position,
                VariableReferenceNode(position, "#subject"),
                ".",
                ClassMemberReferenceNode(position, "iterator")
            ),
            arguments = emptyList(),
            declaredTypeArguments = emptyList(),
            position = position,
            callableType = CallableType.ExtensionFunction,
        )
        call.visit(modifier = modifier)

        val returnType = call.returnType!!.toDataType()
        val iteratorType = TypeNode(SourcePosition.NONE, "Iterator", listOf(TypeNode(SourcePosition.NONE, "*", null, false)), false).toDataType()
        if (!iteratorType.isAssignableFrom(returnType)) {
            throw SemanticException(subject.position, "Expression in a for-loop is required to have an `iterator()` method with a return type of Iterator<T>")
        }

        val iteratingType = (returnType as ObjectType).arguments.first()

        variables.forEach { it.visit(modifier = modifier, iteratingType = iteratingType) } // TODO don't hardcode one iterating type
        body.visit(modifier = modifier)
        popScope()
    }

    fun ValueParameterDeclarationNode.visit(modifier: Modifier = Modifier(), iteratingType: DataType) {
        if (declaredType != null) {
            if (!declaredType.toDataType().isAssignableFrom(iteratingType)) {
                throw TypeMismatchException(position, iteratingType.descriptiveName, declaredType.descriptiveName())
            }
        } else {
            inferredType = iteratingType.toTypeNode()
        }

        currentScope.declareProperty(position = position, name = name, type = type, isMutable = false)
        currentScope.assign(
            name = name,
            value = SemanticDummyRuntimeValue(currentScope.typeNodeToPropertyType(type, false)!!.type)
        )
        transformedRefName = "$name/${currentScope.scopeLevel}"
        currentScope.registerTransformedSymbol(
            position = position,
            identifierClassifier = IdentifierClassifier.Property,
            transformedName = transformedRefName!!,
            originalName = name
        )
    }

    fun analyze() {
        enforceFrontendBudget = true
        try {
            rootNode.visit()
        } finally {
            enforceFrontendBudget = false
        }
    }

    ////////////////////////////////////

    data class ResolveTypeModifier(val isSkipGenerics: Boolean = false)

    fun ASTNode.type(modifier: ResolveTypeModifier = ResolveTypeModifier())
        = when (this) {
            is AsOpNode -> this.type.copy(this.type.isNullable || this.isNullable)
            is AssignmentNode -> typeRegistry["Unit"]!!
            is BinaryOpNode -> this.type(modifier = modifier)
            is UnaryOpNode -> this.type(modifier = modifier)
            is BlockNode -> this.type(modifier = modifier)
            is BreakNode -> typeRegistry["Unit"]!!
            is ClassDeclarationNode -> typeRegistry["Unit"]!!
            is ClassInstanceInitializerNode -> TODO()
            is ClassMemberReferenceNode -> TODO()
            is ClassParameterNode -> TODO()
            is ClassPrimaryConstructorNode -> TODO()
            is ContinueNode -> typeRegistry["Unit"]!!
            is FunctionCallArgumentNode -> this.type(modifier = modifier)
            is FunctionCallNode -> this.type(modifier = modifier)
            is FunctionDeclarationNode -> typeRegistry["Unit"]!!
            is FunctionValueParameterNode -> type
            is IfNode -> this.type(modifier = modifier)
            is IndexOpNode -> this.type(modifier = modifier)
            is NavigationNode -> this.type(modifier = modifier)
            is PropertyAccessorsNode -> this.type ?: getter!!.returnType
            is PropertyDeclarationNode -> typeRegistry["Unit"]!!
            is ReturnNode -> this.type(modifier = modifier)
            is ScriptNode -> TODO()
            is TypeNode -> this
            is TypeParameterNode -> TODO()
            is ValueNode -> TODO()
            is KPropertyNode -> TypeNode(position, "KProperty", listOf(KPropertyClass.VALUE_TYPE), false)
            is DestructuringDeclarationNode -> typeRegistry["Unit"]!!
            is DeclarationsNode -> typeRegistry["Unit"]!!
            is CallableReferenceNode -> lambdaOf(this).type(modifier = modifier)
            is VariableReferenceNode -> this.type(modifier = modifier)
            is WhileNode -> typeRegistry["Unit"]!!
            is DoWhileNode -> typeRegistry["Unit"]!!

            is IntegerNode -> typeRegistry["Int"]!!
            is LongNode -> typeRegistry["Long"]!!
            is FloatNode -> typeRegistry["Float"]!!
            is DoubleNode -> typeRegistry["Double"]!!
            is UIntNode -> typeRegistry["UInt"]!!
            is ULongNode -> typeRegistry["ULong"]!!
            is BooleanNode -> typeRegistry["Boolean"]!!
            NullNode -> typeRegistry["Null"]!!
            is StringLiteralNode -> TODO()
            is StringNode -> typeRegistry["String"]!!
            is LambdaLiteralNode -> this.type(modifier = modifier)
            is CharNode -> typeRegistry["Char"]!!
            is InfixFunctionCallNode -> this.type(modifier = modifier)
            is ElvisOpNode -> this.type(modifier = modifier)
            is ThrowNode -> typeRegistry["Nothing"]!!
            is CatchNode -> this.type(modifier = modifier)
            is TryNode -> this.type(modifier = modifier)
            is WhenConditionNode -> TODO()
            is WhenEntryNode -> TODO()
            is WhenNode -> type!!
            is WhenSubjectNode -> this.type(modifier = modifier)
            is LabelNode -> TODO()
            is EnumEntryNode -> TODO()
            is ForNode -> typeRegistry["Unit"]!!
            is ValueParameterDeclarationNode -> TODO()
            is PackageHeaderNode, is ImportDirectiveNode, is KotlinFileNode, is ModuleProgramNode -> typeRegistry["Unit"]!!
    }

    fun BinaryOpNode.type(modifier: ResolveTypeModifier = ResolveTypeModifier()): TypeNode {
        type?.let { return it }

        val ot1 = node1.type(modifier = modifier).toDataType()
        val ot2 = node2.type(modifier = modifier).toDataType()
        val t1 = ot1.unboxTypeParameterType().unboxRepeatedType(currentScope)
        val t2 = ot2.unboxTypeParameterType().unboxRepeatedType(currentScope)

        fun throwError(): Nothing = throw OperatorMismatchException(position, operator, ot1.descriptiveName, ot2.descriptiveName)

        return when (operator) {
                "+", "-", "*", "/", "%" -> {
                    call?.type(modifier = modifier)?.also {
                        type = it
                        return it
                    }
                    if (operator == "+" && (t1 isPrimitiveTypeOf PrimitiveTypeName.String || t1 is NothingType || t2 isPrimitiveTypeOf PrimitiveTypeName.String || t2 is NothingType)) {
                        typeRegistry["String"]!!
                    } else if (t1.isNonNullNumberType() && t2.isNonNullNumberType()) {
                        when {
                            t1.`is`(PrimitiveTypeName.Double, isNullable = false) || t2.`is`(PrimitiveTypeName.Double, isNullable = false) ->
                                typeRegistry["Double"]!!
                            t1.`is`(PrimitiveTypeName.Float, isNullable = false) || t2.`is`(PrimitiveTypeName.Float, isNullable = false) ->
                                typeRegistry["Float"]!!
                            t1.`is`(PrimitiveTypeName.Long, isNullable = false) || t2.`is`(PrimitiveTypeName.Long, isNullable = false) ->
                                typeRegistry["Long"]!!
                            else ->
                                typeRegistry["Int"]!!
                        }
                    } else if (t1.isNonNullUnsignedType() && t2.isNonNullUnsignedType()) {
                        if (t1.`is`(PrimitiveTypeName.ULong, isNullable = false) || t2.`is`(PrimitiveTypeName.ULong, isNullable = false)) {
                            typeRegistry["ULong"]!!
                        } else {
                            typeRegistry["UInt"]!!
                        }
                    } else if ((operator == "+" || operator == "-") && t1 isPrimitiveTypeOf PrimitiveTypeName.Char && t2 isPrimitiveTypeOf PrimitiveTypeName.Int) {
                        typeRegistry["Char"]!!
                    } else if (operator == "-" && t1 isPrimitiveTypeOf PrimitiveTypeName.Char && t2 isPrimitiveTypeOf PrimitiveTypeName.Char) {
                        typeRegistry["Int"]!!
                    } else {
                        throwError()
                    }
                }

                "<", "<=", ">", ">=" -> {
                    if (
                        hasFunctionCall == true
                        || (t1.isNonNullNumberType() && t2.isNonNullNumberType())
                        || (t1.isNonNullUnsignedType() && t2.isNonNullUnsignedType())
                        || (t1 isPrimitiveTypeOf PrimitiveTypeName.String && t2 isPrimitiveTypeOf PrimitiveTypeName.String)
                        || (t1 isPrimitiveTypeOf PrimitiveTypeName.Char && t2 isPrimitiveTypeOf PrimitiveTypeName.Char)
                    ) {
                        typeRegistry["Boolean"]!!
                    } else if (!t1.isNullable && t1 is ObjectType) {
                        val comparableType = if (t1.name == "Comparable") {
                            t1
                        } else {
                            t1.findSuperType("Comparable") ?: throwError()
                        }
                        val comparableOtherType = comparableType.arguments.first().unboxRepeatedType(currentScope)
                        if (
                            comparableOtherType.isAssignableFrom(ot2)
                            || comparableOtherType.isAssignableFrom(t2)
                        ) {
                            typeRegistry["Boolean"]!!
                        } else {
                            throwError()
                        }
                    } else {
                        throwError()
                    }
                }

                "||", "&&" -> {
                    if (t1 isPrimitiveTypeOf PrimitiveTypeName.Boolean && t2 isPrimitiveTypeOf PrimitiveTypeName.Boolean) {
                        typeRegistry["Boolean"]!!
                    } else {
                        throwError()
                    }
                }

                "==", "!=" -> {
                    val isNullOrAny = t1 is NothingType || t2 is NothingType || t1 is AnyType || t2 is AnyType
                    if (!isNullOrAny) {
                        val p1 = (t1 as? PrimitiveType)?.typeName
                        val p2 = (t2 as? PrimitiveType)?.typeName
                        val s1 = t1.copyOf(isNullable = false).isNonNullNumberType()
                        val s2 = t2.copyOf(isNullable = false).isNonNullNumberType()
                        val u1 = t1.copyOf(isNullable = false).isNonNullUnsignedType()
                        val u2 = t2.copyOf(isNullable = false).isNonNullUnsignedType()
                        if ((s1 && u2) || (u1 && s2)) {
                            throwError()
                        }
                        if (p1 == PrimitiveTypeName.Byte && p2 != PrimitiveTypeName.Byte) throwError()
                        if (p2 == PrimitiveTypeName.Byte && p1 != PrimitiveTypeName.Byte) throwError()
                        if (p1 == PrimitiveTypeName.Short && p2 != PrimitiveTypeName.Short) throwError()
                        if (p2 == PrimitiveTypeName.Short && p1 != PrimitiveTypeName.Short) throwError()
                        if (u1 && u2 && p1 != p2) throwError()
                    }
                    val f1 = (t1 as? PrimitiveType)?.typeName.let { it == PrimitiveTypeName.Float || it == PrimitiveTypeName.Double }
                    val f2 = (t2 as? PrimitiveType)?.typeName.let { it == PrimitiveTypeName.Float || it == PrimitiveTypeName.Double }
                    if (f1 && f2) {
                        isIeeeEquality = true
                    }
                    typeRegistry["Boolean"]!!
                }

                "===", "!==" -> {
                    typeRegistry["Boolean"]!!
                }

                "..", "..<" -> {
                    call?.type(modifier = modifier)?.also {
                        type = it
                        return it
                    }
                    throwError()
                }

                else -> throwError()
            }.also {
                type = it
            }
    }

    fun UnaryOpNode.type(modifier: ResolveTypeModifier = ResolveTypeModifier()): TypeNode {
        type?.let { return it }
        call?.let { return it.type(modifier = modifier).also { type = it } }
        return if (operator == "!!") {
            node!!.type(modifier = modifier).copy(isNullable = false)
        } else {
            node!!.type(modifier = modifier).let {
                if ((it.name == "Byte" || it.name == "Short") && operator in setOf("+", "-")) {
                    TypeNode(it.position, "Int", it.arguments, it.isNullable)
                } else {
                    it
                }
            }
        }.also { type = it }
    }

    // e.g. `name()`, where name is a VariableReferenceNode
    fun VariableReferenceNode.type(modifier: ResolveTypeModifier = ResolveTypeModifier()) = type ?: (
            // A property of the name comes first, as an object's instance does before its class: `Config.count`.
            currentScope.getPropertyTypeOrNull(variableName)?.first?.type?.toTypeNode()
                ?: currentScope.findClass(variableName)?.let { ClassTypeNode(TypeNode(position, it.first.fullQualifiedName, null, false)) }
                ?: currentScope.findFunctionsByOriginalName(variableName).firstOrNull()?.let { FunctionTypeNode(position = it.first.position, parameterTypes = null, returnType = null, isNullable = false) }
                ?: currentScope.getPropertyType(variableName).first.type.toTypeNode()!!
            ).also { type = it }

    fun IndexOpNode.type(modifier: ResolveTypeModifier = ResolveTypeModifier()): TypeNode {
        return call!!.type(modifier = modifier)
    }

    fun NavigationNode.type(modifier: ResolveTypeModifier = ResolveTypeModifier(), lookupType: IdentifierClassifier = IdentifierClassifier.Property): TypeNode {
        resolvedPackageTarget?.let { return it.type(modifier = modifier) }
        type?.let { existing ->
            if (existing.name.startsWith("<package:") && existing.name.endsWith(">")) {
                val pkg = existing.name.removePrefix("<package:").removeSuffix(">")
                throw SemanticException(position, "Package `$pkg` cannot be used as a value")
            }
            return existing
        }
        val subjectType = when(val type = subject.type(modifier = modifier)) {
            is FunctionTypeNode -> type.returnType
            is ClassTypeNode -> type.unboxClassTypeAsCompanion()
            else -> type
        } ?: return typeRegistry["Any"]!!
        var isNullCastNeeded: Boolean = false
        val clazz = currentScope.findClass(
            subjectType.toDataType().resolveTypeParameterAsUpperBound()
                .let {
                    if (operator == "?." && subjectType.isNullable) {
                        isNullCastNeeded = true
                        it.copyOf(isNullable = false)
                    } else {
                        it
                    }
                }
                .nameWithNullable
        )?.first
            ?: throw SemanticException(position, "Unknown type `${subjectType.name}`")
        val memberName = member.name

        fun resolve(): TypeNode {
            fun TypeNode.resolveMemberType(): TypeNode {
                if (subjectType.arguments.isNullOrEmpty()) { // within class declaration
                    return this
                }
                return this.resolveGenericParameterTypeArguments(clazz.typeParameters.mapIndexed { index, it ->
                    it.name to subjectType.arguments!![index]
                }.toMap())
                // TODO find alias by class name
                // TODO resolve nested type parameters
//            val typeParameterType = currentScope.findTypeAlias(this.name) ?: return this
//            val typeParameterIndex = clazz.typeParameters.indexOfFirst { it.name == this.name }
//            if (typeParameterIndex < 0) throw RuntimeException("Cannot find type parameter $name")
//            val subjectArguments = subjectType.arguments ?: return this //throw RuntimeException("Missing type arguments")
//            return subjectArguments[typeParameterIndex]
            }

            val resolver = ClassMemberResolver.create(currentScope, clazz, subjectType.arguments)
            if (lookupType == IdentifierClassifier.Property) {
                /**
                 * As of Kotlin 1.9, resolution order is Companion Property > Enum Entry
                 */
                resolver?.findMemberPropertyCustomAccessorWithType(memberName)?.let {
                    return it.second
                }
                resolver?.findMemberPropertyWithoutAccessorWithType(memberName)?.let {
                    return it.second
                }
                if (clazz.fullQualifiedName.endsWith(".Companion") && !subjectType.isNullable) {
                    val originalClassName = clazz.fullQualifiedName.removeSuffix(".Companion")
                    val originalClass = currentScope.findClass(originalClassName)?.first
                        ?: throw RuntimeException("Cannot find class $originalClassName")

                    if (ClassModifier.enum in originalClass.modifiers && originalClass.enumValues.containsKey(memberName)) {
                        return TypeNode(
                            position = SourcePosition.NONE,
                            name = originalClass.fullQualifiedName,
                            arguments = null,
                            isNullable = false,
                        )
                    }
                }
                transformedRefName?.let {
                    currentScope.findExtensionProperty(it)
                }?.let {
                    return it.typeNode!!.resolveMemberType()
                }
            } else {
                resolver?.findMemberFunctionWithTypeByTransformedName(memberName)?.let {
                    return FunctionTypeNode(
                        position = it.function.position,
                        parameterTypes = emptyList(),
                        returnType = it.resolvedReturnType,
                        isNullable = false
                    )
                }
                findExtensionFunction(subjectType.toDataType(), memberName)?.let {
                    return FunctionTypeNode(
                        position = it.position,
                        parameterTypes = emptyList(),
                        returnType = it.returnType,
                        isNullable = false
                    ).resolveMemberType()
                }
            }
            throw SemanticException(position, "Could not find member `$memberName` for type ${clazz.fullQualifiedName}")
        }

        return resolve().let {
            val r = if (isNullCastNeeded) {
                it.copy(isNullable = true)
            } else {
                it
            }
            type = r
            r
        }
    }

    fun FunctionCallArgumentNode.type(modifier: ResolveTypeModifier = ResolveTypeModifier()): TypeNode {
        return this.value.type(modifier = modifier)
    }

    fun FunctionCallNode.type(modifier: ResolveTypeModifier = ResolveTypeModifier()): TypeNode {
        returnType?.let { return it }
        val functionType = when (function) {
            is NavigationNode -> {
                function.type(modifier = modifier, lookupType = IdentifierClassifier.Function)
            }
            else -> function.type(modifier = modifier)
        }.also {
            if (it is ClassTypeNode) {
                return it.clazz // return directly out to the enclosed function
            }
        }
        if (functionType !is FunctionTypeNode) {
            throw SemanticException(position, "Cannot invoke non-function expression")
        }
        return functionType.returnType!!
    }

    fun ReturnNode.type(modifier: ResolveTypeModifier = ResolveTypeModifier()): TypeNode {
        return value?.type(modifier = modifier) ?: typeRegistry["Unit"]!!
    }

    fun IfNode.type(modifier: ResolveTypeModifier = ResolveTypeModifier()): TypeNode {
        type?.let { return it }
        // Without `else`, an `if` is a statement, of no value: Unit, as in Kotlin.
        if (falseBlock == null) return typeRegistry["Unit"]!!.also { type = it }
        return superTypeOf(trueBlock?.type(modifier = modifier), falseBlock?.type(modifier = modifier))
            .also { type = it }
    }

    fun BlockNode.type(modifier: ResolveTypeModifier = ResolveTypeModifier()): TypeNode {
        returnType?.let { return it }
        return (statements.lastOrNull()?.type(modifier = modifier) ?: typeRegistry["Unit"]!!)
            .also { returnType = it }
    }

    fun LambdaLiteralNode.type(modifier: ResolveTypeModifier = ResolveTypeModifier()): TypeNode {
        if (modifier.isSkipGenerics) return FunctionTypeNode(position = position, parameterTypes = null, returnType = null, isNullable = false)
        type?.let { return it }
        val returnType = if (isCoercedToUnit()) returnTypeUpperBound else body.type()
        return FunctionTypeNode(position = position, parameterTypes = valueParameters.map { it.type(modifier = modifier) }, returnType = returnType, isNullable = false)
            .also { type = it }
    }

    private fun resolveBuiltinBitwiseInfixType(functionName: String, type1: DataType, type2: DataType): TypeNode? {
        val t1 = type1.unboxTypeParameterType().unboxRepeatedType(currentScope)
        val t2 = type2.unboxTypeParameterType().unboxRepeatedType(currentScope)
        if (t1 !is PrimitiveType || t2 !is PrimitiveType || t1.isNullable || t2.isNullable) return null
        return when (functionName) {
            "shl", "shr" -> if (t2.typeName == PrimitiveTypeName.Int && t1.typeName in setOf(
                    PrimitiveTypeName.Int, PrimitiveTypeName.Long, PrimitiveTypeName.UInt, PrimitiveTypeName.ULong
                )
            ) typeRegistry[t1.typeName.name] else null
            "ushr" -> if (t2.typeName == PrimitiveTypeName.Int && t1.typeName in setOf(
                    PrimitiveTypeName.Int, PrimitiveTypeName.Long
                )
            ) typeRegistry[t1.typeName.name] else null
            "and", "or", "xor" -> if (t1.typeName == t2.typeName && t1.typeName in setOf(
                    PrimitiveTypeName.Int, PrimitiveTypeName.Long,
                    PrimitiveTypeName.UByte, PrimitiveTypeName.UShort, PrimitiveTypeName.UInt, PrimitiveTypeName.ULong,
                    PrimitiveTypeName.Boolean,
                )
            ) typeRegistry[t1.typeName.name] else null
            else -> null
        }
    }

    fun InfixFunctionCallNode.type(modifier: ResolveTypeModifier = ResolveTypeModifier()): TypeNode {
        type?.let { return it }
        call?.let { it.type(modifier = modifier) }?.let {
            type = it
            return it
        }
        return when (functionName) {
            "to" -> TypeNode(SourcePosition.NONE, "Pair", arguments = listOf(node1.type(modifier), node2.type(modifier)), isNullable = false)
            "is", "!is" -> typeRegistry["Boolean"]!!
            else -> resolveBuiltinBitwiseInfixType(functionName, node1.type(modifier).toDataType(), node2.type(modifier).toDataType())
                ?: throw UnsupportedOperationException("Infix function `$functionName` not found")
        }.also { type = it }
    }

    fun ElvisOpNode.type(modifier: ResolveTypeModifier = ResolveTypeModifier()): TypeNode {
        type?.let { return it }
        val type1 = primaryNode.type(modifier = modifier).copy(isNullable = false)
        val type2 = fallbackNode.type(modifier = modifier)
        return if (type1.name == "Nothing") {
            type2
        } else {
            superTypeOf(type1.copy(isNullable = false), type2)
        }.also { type = it }
    }

    fun CatchNode.type(modifier: ResolveTypeModifier = ResolveTypeModifier()): TypeNode {
        type?.let { return it }
        type = block.type(modifier = modifier)
        return type!!
    }

    fun TryNode.type(modifier: ResolveTypeModifier = ResolveTypeModifier()): TypeNode {
        type?.let { return it }
        var type = mainBlock.type(modifier = modifier)
        catchBlocks.forEach {
            type = superTypeOf(type, it.type(modifier = modifier))
        }
        this.type = type
        return type
    }

    fun WhenSubjectNode.type(modifier: ResolveTypeModifier = ResolveTypeModifier()): TypeNode {
        type?.let { return it }
        return value.type(modifier = modifier).also { type = it }
    }

    fun superTypeOf(vararg types: TypeNode?): TypeNode {
        val types = types.filterNotNull()
            .map { it.unboxRepeatedType() }
        if (types.isEmpty()) throw IllegalArgumentException("superTypeOf input cannot be empty")

        fun superTypeTree(type: DataType): List<DataType> {
            val types = mutableListOf(type)
            if (type !is ObjectType) return types
//            var type: ObjectType = type
//            while (type.superType != null) {
//                type = type.superType!!
//                types += type
//            }
//            return types
            return types + type.superTypes
        }

        fun superTypeOf(type1: TypeNode, type2: TypeNode, visitCache: SymbolTableTypeVisitCache): TypeNode {
            if (type1 == type2) return type1
            if (type1.name == type2.name && (type1.isNullable || type2.isNullable)) {
                return type1.toNullable()
            }
            if (type1.name == "Nothing" && type2.name != type1.name) {
                return if (type1.isNullable) {
                    type2.toNullable()
                } else {
                    type2
                }
            }
            if (type2.name == "Nothing" && type2.name != type1.name) {
                return if (type2.isNullable) {
                    type1.toNullable()
                } else {
                    type1
                }
            }
            if (visitCache.isVisited(type1) || visitCache.isVisited(type2)) {
                return TypeNode(SourcePosition.NONE, "*", null, false)
            }
            visitCache.preVisit(type1)
            visitCache.preVisit(type2)

            val typeTree1 = superTypeTree(currentScope.assertToDataType(type1))
            val typeTree2 = superTypeTree(currentScope.assertToDataType(type2))
            val isNullable = type1.isNullable || type2.isNullable
            run {
                typeTree1.forEach { superType1 ->
                    typeTree2.forEach { superType2 ->
                        if (superType1.name == superType2.name && superType1.name != "Any") {
                            if (superType1 is ObjectType && superType2 is ObjectType) {
                                if (superType1.arguments.size != superType2.arguments.size) {
                                    return@run
                                }
                                return TypeNode(
                                    position = SourcePosition.NONE,
                                    name = superType1.name,
                                    arguments = superType1.arguments.mapIndexed { index, it ->
                                        superTypeOf(it.toTypeNode(), superType2.arguments[index].toTypeNode(), visitCache)
                                    }.emptyToNull(),
                                    isNullable = isNullable,
                                )
                            } else if (superType1 is FunctionType && superType2 is FunctionType) {
                                if (superType1.arguments.size != superType2.arguments.size) {
                                    return@run
                                }
                                return FunctionTypeNode(
                                    position = SourcePosition.NONE,
                                    parameterTypes = superType1.arguments.mapIndexed { index, it ->
                                        superTypeOf(it.toTypeNode(), superType2.arguments[index].toTypeNode(), visitCache)
                                    },
                                    returnType = superTypeOf(superType1.returnType.toTypeNode(), superType2.returnType.toTypeNode()),
                                    isNullable = isNullable,
                                )
                            } else if (superType1 == superType2) {
                                // types that are not objects nor functions have no type arguments
                                return TypeNode(SourcePosition.NONE, superType1.name, null, isNullable = isNullable)
                            }
                            return@run
                        }
                    }
                }
            }

            return typeRegistry["Any${if (type1.isNullable || type2.isNullable) "?" else ""}"]!!
        }

        val visitCache = SymbolTableTypeVisitCache()
        var type = types.first()
        types.drop(1)
            .forEach { type = superTypeOf(type, it, visitCache) }
        return type
    }
}

/** The operator functions unary `+`, `-` and `!` call on classes that declare them. */
private val UNARY_OPERATOR_FUNCTIONS = mapOf("+" to "unaryPlus", "-" to "unaryMinus", "!" to "not")

/** The types the interpreter applies unary operators to itself. */
private val BUILT_IN_UNARY_SUBJECTS = setOf("Int", "Long", "Double", "Byte", "Boolean")

/** `component1`, `component2` and so on: the operators a destructuring calls. */
private val COMPONENT_FUNCTION = Regex("component[1-9][0-9]*")
