package com.sunnychung.lib.multiplatform.kotlite.frontend

import com.sunnychung.lib.multiplatform.kotlite.extension.resolveGenericParameterTypeArguments
import com.sunnychung.lib.multiplatform.kotlite.model.ASTNode
import com.sunnychung.lib.multiplatform.kotlite.model.AsOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.AssignmentNode
import com.sunnychung.lib.multiplatform.kotlite.model.BinaryOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.BlockNode
import com.sunnychung.lib.multiplatform.kotlite.model.BooleanNode
import com.sunnychung.lib.multiplatform.kotlite.model.BreakNode
import com.sunnychung.lib.multiplatform.kotlite.model.CallableReferenceNode
import com.sunnychung.lib.multiplatform.kotlite.model.CallableType
import com.sunnychung.lib.multiplatform.kotlite.model.CatchNode
import com.sunnychung.lib.multiplatform.kotlite.model.CharNode
import com.sunnychung.lib.multiplatform.kotlite.model.ClassDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.ClassModifier
import com.sunnychung.lib.multiplatform.kotlite.model.ConstructorDelegationKind
import com.sunnychung.lib.multiplatform.kotlite.model.ContinueNode
import com.sunnychung.lib.multiplatform.kotlite.model.DeclarationsNode
import com.sunnychung.lib.multiplatform.kotlite.model.DestructuringDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.DoWhileNode
import com.sunnychung.lib.multiplatform.kotlite.model.DoubleNode
import com.sunnychung.lib.multiplatform.kotlite.model.ElvisOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.FloatNode
import com.sunnychung.lib.multiplatform.kotlite.model.ForNode
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionBodyFormat
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionCallArgumentNode
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionCallNode
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionTypeNode
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionValueParameterModifier
import com.sunnychung.lib.multiplatform.kotlite.model.IfNode
import com.sunnychung.lib.multiplatform.kotlite.model.IndexOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.InfixFunctionCallNode
import com.sunnychung.lib.multiplatform.kotlite.model.IntegerNode
import com.sunnychung.lib.multiplatform.kotlite.model.KotlinFileNode
import com.sunnychung.lib.multiplatform.kotlite.model.LambdaLiteralNode
import com.sunnychung.lib.multiplatform.kotlite.model.LongNode
import com.sunnychung.lib.multiplatform.kotlite.model.ModuleProgramNode
import com.sunnychung.lib.multiplatform.kotlite.model.NavigationNode
import com.sunnychung.lib.multiplatform.kotlite.model.NullNode
import com.sunnychung.lib.multiplatform.kotlite.model.PropertyDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.ReturnNode
import com.sunnychung.lib.multiplatform.kotlite.model.ScriptNode
import com.sunnychung.lib.multiplatform.kotlite.model.SecondaryConstructorNode
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.StringLiteralNode
import com.sunnychung.lib.multiplatform.kotlite.model.StringNode
import com.sunnychung.lib.multiplatform.kotlite.model.ThrowNode
import com.sunnychung.lib.multiplatform.kotlite.model.TryNode
import com.sunnychung.lib.multiplatform.kotlite.model.TypeAliasDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.TypeNode
import com.sunnychung.lib.multiplatform.kotlite.model.UIntNode
import com.sunnychung.lib.multiplatform.kotlite.model.ULongNode
import com.sunnychung.lib.multiplatform.kotlite.model.UnaryOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.VariableReferenceNode
import com.sunnychung.lib.multiplatform.kotlite.model.VisibilityModifier
import com.sunnychung.lib.multiplatform.kotlite.model.WhenConditionNode
import com.sunnychung.lib.multiplatform.kotlite.model.WhenNode
import com.sunnychung.lib.multiplatform.kotlite.model.WhileNode
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedArgV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedAsOpV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedAssignV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedBinaryOpV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedBlockExprV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedBlockStmtV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedBlockV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedBooleanLiteralV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedBreakV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedCallV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedCatchV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedCharLiteralV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedClassParamV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedClassV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedContinueV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedDoWhileV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedDoubleLiteralV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedElvisV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedExprStmtV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedExprV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedFloatLiteralV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedForV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedForVarV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedFunctionV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedIfV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedIndexOpV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedInfixOpV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedIntLiteralV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedLambdaV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedLongLiteralV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedNavigationV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedNullLiteralV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedParamV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedProgramGraphV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedPropertyV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedReturnV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedStmtV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedStringLiteralV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedStringTemplateV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedThrowV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedTryV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedTypeParamV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedTypeV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedUIntLiteralV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedULongLiteralV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedUnaryOpV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedUnsupportedExprV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedUnsupportedStmtV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedVarDeclV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedVarRefV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedWhenConditionV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedWhenEntryV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedWhenV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedWhileV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.DeclarationKind
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceSpan
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SymbolVisibility
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.TOOLING_API_VERSION

/**
 * On-demand exporter converting a checked frontend [CheckedProgram] into an immutable
 * [CheckedProgramGraphV1]. Never called during live `KotliteInterpreter` script execution.
 */
internal object CheckedBodyExporter {

    fun export(program: CheckedProgram): CheckedProgramGraphV1 = Exporter(program).run()

    private class Exporter(private val program: CheckedProgram) {
        private val env = program.executionEnvironment
        private val functions = mutableListOf<CheckedFunctionV1>()
        private val properties = mutableListOf<CheckedPropertyV1>()
        private val classes = mutableListOf<CheckedClassV1>()
        private val scriptStatements = mutableListOf<CheckedStmtV1>()

        private val idByTransformedRef = LinkedHashMap<String, String>()
        private val memberIdByOwnerAndRef = LinkedHashMap<String, String>()
        private val interfaceFqns = HashSet<String>()
        private val classFqns = HashSet<String>()
        private val typeAliasesByFqn = LinkedHashMap<String, TypeAliasDeclarationNode>()
        private val typeAliasesBySimpleName = LinkedHashMap<String, TypeAliasDeclarationNode>()
        private val activeTypeParams = mutableListOf<Set<String>>()

        private fun collectTypeAliases(node: ASTNode) {
            when (node) {
                is TypeAliasDeclarationNode -> {
                    typeAliasesByFqn[node.fullQualifiedName] = node
                    if (node.name !in typeAliasesBySimpleName) {
                        typeAliasesBySimpleName[node.name] = node
                    }
                }
                is DeclarationsNode -> node.nodes.forEach(::collectTypeAliases)
                else -> {}
            }
        }

        private fun isActiveTypeParam(name: String): Boolean {
            for (i in activeTypeParams.indices) {
                if (name in activeTypeParams[i]) return true
            }
            return false
        }

        private inline fun <T> withTypeParams(params: List<com.sunnychung.lib.multiplatform.kotlite.model.TypeParameterNode>, block: () -> T): T {
            if (params.isEmpty()) return block()
            activeTypeParams.add(params.map { it.name }.toSet())
            return try {
                block()
            } finally {
                activeTypeParams.removeAt(activeTypeParams.lastIndex)
            }
        }

        fun run(): CheckedProgramGraphV1 {
            val view = SideTableCollector.collect(program)
            for (decl in view.declarations) {
                val fqn = if (decl.packageName.isEmpty()) decl.name else "${decl.packageName}.${decl.name}"
                when (decl.kind) {
                    DeclarationKind.INTERFACE -> interfaceFqns += fqn
                    DeclarationKind.CLASS, DeclarationKind.OBJECT -> classFqns += fqn
                    else -> {}
                }
            }

            when (val root = program.rootNode) {
                is ScriptNode -> root.nodes.forEach(::collectTypeAliases)
                is ModuleProgramNode -> {
                    for (file in root.files) {
                        file.declarations.forEach(::collectTypeAliases)
                    }
                }
                else -> {}
            }

            when (val root = program.rootNode) {
                is ScriptNode -> root.nodes.forEach { preindexNode(it, "<script>", "", null) }
                is ModuleProgramNode -> {
                    for (file in root.files) {
                        file.declarations.forEach { preindexNode(it, file.moduleId, file.packageName, null) }
                    }
                }
                else -> {}
            }

            var exportedEntryExpr: CheckedExprV1? = null
            when (val root = program.rootNode) {
                is ScriptNode -> {
                    root.nodes.forEach { exportTopLevelDecl(it, "<script>", "", recordScriptStmt = true) }
                }
                is ModuleProgramNode -> {
                    val propOrderMap = LinkedHashMap<PropertyDeclarationNode, Int>()
                    root.orderedTopLevelInitializers.forEachIndexed { idx, initNode ->
                        if (initNode is PropertyDeclarationNode) {
                            propOrderMap[initNode] = idx
                        }
                    }
                    val filePropOrder = LinkedHashMap<CheckedPropertyV1, Int>()
                    for (file: KotlinFileNode in root.files) {
                        for (decl in file.declarations) {
                            val before = properties.size
                            exportTopLevelDecl(decl, file.moduleId, file.packageName, recordScriptStmt = false)
                            if (decl is PropertyDeclarationNode && properties.size > before) {
                                filePropOrder[properties.last()] = propOrderMap[decl] ?: Int.MAX_VALUE
                            } else if (decl is DeclarationsNode && decl.nodes.size == 2 && decl.nodes[1] is PropertyDeclarationNode && properties.size > before) {
                                filePropOrder[properties.last()] = propOrderMap[decl.nodes[1] as PropertyDeclarationNode] ?: Int.MAX_VALUE
                            }
                        }
                    }
                    if (filePropOrder.isNotEmpty()) {
                        properties.sortBy { filePropOrder[it] ?: Int.MAX_VALUE }
                    }
                    exportedEntryExpr = root.entryExpression?.let(::exportExpr)
                }
                else -> {
                    exportedEntryExpr = exportExpr(root)
                }
            }

            return CheckedProgramGraphV1(
                apiVersion = TOOLING_API_VERSION,
                programView = view,
                functions = functions.toList(),
                properties = properties.toList(),
                classes = classes.toList(),
                scriptStatements = scriptStatements.toList(),
                entryExpression = exportedEntryExpr,
            )
        }

        private fun spanOf(pos: SourcePosition): SourceSpan {
            val file = pos.filename.ifEmpty { "<script>" }
            val start = pos.index.coerceAtLeast(0)
            val fileLen = program.sourceTextsByFile[file]?.length ?: start
            val end = (start + 1).coerceAtMost(fileLen.coerceAtLeast(start))
            return SourceSpan(
                file = file,
                line = pos.lineNum.coerceAtLeast(1),
                col = pos.col.coerceAtLeast(1),
                startOffset = start,
                endOffset = end,
            )
        }

        private fun visOf(v: VisibilityModifier): SymbolVisibility = when (v) {
            VisibilityModifier.PUBLIC -> SymbolVisibility.PUBLIC
            VisibilityModifier.INTERNAL -> SymbolVisibility.INTERNAL
            VisibilityModifier.PRIVATE -> SymbolVisibility.PRIVATE
            VisibilityModifier.PROTECTED -> SymbolVisibility.PROTECTED
        }

        private fun typeOf(t: TypeNode?): CheckedTypeV1 = typeOf(t, mutableSetOf())

        private fun typeOf(t: TypeNode?, seenAliases: MutableSet<String>): CheckedTypeV1 {
            if (t == null) return CheckedTypeV1.UNKNOWN
            if (t is FunctionTypeNode) {
                return CheckedTypeV1(
                    name = "Function",
                    arguments = emptyList(),
                    isNullable = t.isNullable,
                    isFunctionType = true,
                    receiverType = t.receiverType?.let { typeOf(it, seenAliases) },
                    parameterTypes = t.parameterTypes?.map { typeOf(it, seenAliases) }.orEmpty(),
                    returnType = t.returnType?.let { typeOf(it, seenAliases) } ?: CheckedTypeV1.UNIT,
                )
            }
            val lookupName = t.transformedRefName ?: t.name
            val alias = if (t.name != "*" && t.name != "<Repeated>" && !isActiveTypeParam(t.name)) {
                (t.transformedRefName?.let { typeAliasesByFqn[it] })
                    ?: typeAliasesByFqn[t.name]
                    ?: if (t.transformedRefName == null) typeAliasesBySimpleName[t.name] else null
            } else {
                null
            }
            if (alias != null && (t.arguments?.size ?: 0) == alias.typeParameters.size && seenAliases.add(alias.fullQualifiedName)) {
                return try {
                    val substituted = if (alias.typeParameters.isNotEmpty()) {
                        val argMap = alias.typeParameters.mapIndexed { i, tp -> tp.name to t.arguments!![i] }.toMap()
                        alias.targetType.resolveGenericParameterTypeArguments(argMap)
                    } else {
                        alias.targetType
                    }
                    val merged = if (t.isNullable && !substituted.isNullable) {
                        substituted.copy(isNullable = true)
                    } else {
                        substituted
                    }
                    typeOf(merged, seenAliases)
                } finally {
                    seenAliases.remove(alias.fullQualifiedName)
                }
            }
            return CheckedTypeV1(
                name = lookupName,
                arguments = t.arguments?.map { typeOf(it, seenAliases) }.orEmpty(),
                isNullable = t.isNullable,
            )
        }

        private fun canonicalTypeSig(t: TypeNode?): String = typeOf(t).descriptiveName()

        private fun declIdPrefix(moduleId: String, pkg: String): String =
            if (pkg.isEmpty()) "$moduleId#" else "$moduleId#$pkg."

        private fun functionId(moduleId: String, pkg: String, ownerClass: String?, fn: FunctionDeclarationNode): String {
            val prefix = declIdPrefix(moduleId, pkg)
            val recv = fn.receiver?.let { "${canonicalTypeSig(it)}." }.orEmpty()
            val owner = ownerClass?.let { "$it." }.orEmpty()
            val params = fn.valueParameters.joinToString(",") {
                val pType = runCatching { it.type }.getOrNull()
                canonicalTypeSig(pType)
            }
            return "$prefix$owner$recv${fn.name}($params)"
        }

        private fun propertyId(moduleId: String, pkg: String, ownerClass: String?, prop: PropertyDeclarationNode): String {
            val prefix = declIdPrefix(moduleId, pkg)
            val recv = prop.receiver?.let { "${canonicalTypeSig(it)}." }.orEmpty()
            val owner = ownerClass?.let { "$it." }.orEmpty()
            return "$prefix$owner$recv${prop.name}"
        }

        private fun classId(moduleId: String, pkg: String, cls: ClassDeclarationNode): String =
            "${declIdPrefix(moduleId, pkg)}${cls.name}"

        private fun preindexNode(node: ASTNode, moduleId: String, pkg: String, ownerClassFqn: String?) {
            when (node) {
                is DeclarationsNode -> node.nodes.forEach { preindexNode(it, moduleId, pkg, ownerClassFqn) }
                is FunctionDeclarationNode -> {
                    val id = functionId(moduleId, pkg, ownerClassFqn, node)
                    val ref = node.transformedRefName ?: node.name
                    if (ownerClassFqn != null) {
                        memberIdByOwnerAndRef["$ownerClassFqn::$ref"] = id
                    } else {
                        idByTransformedRef[ref] = id
                    }
                }
                is PropertyDeclarationNode -> {
                    val id = propertyId(moduleId, pkg, ownerClassFqn, node)
                    val ref = node.transformedRefName ?: node.name
                    if (ownerClassFqn == null) {
                        idByTransformedRef[ref] = id
                    }
                }
                is ClassDeclarationNode -> {
                    val id = classId(moduleId, pkg, node)
                    idByTransformedRef[node.fullQualifiedName] = id
                    node.declarations.forEach { preindexNode(it, moduleId, pkg, node.fullQualifiedName) }
                }
                else -> {}
            }
        }

        private fun exportExpr(node: ASTNode): CheckedExprV1 {
            val sp = spanOf(node.position)
            return when (node) {
                is IntegerNode -> CheckedIntLiteralV1(node.value, node.radix, span = sp)
                is LongNode -> CheckedLongLiteralV1(node.value, node.radix, span = sp)
                is FloatNode -> CheckedFloatLiteralV1(node.value, span = sp)
                is DoubleNode -> CheckedDoubleLiteralV1(node.value, span = sp)
                is UIntNode -> CheckedUIntLiteralV1(node.value, node.radix, span = sp)
                is ULongNode -> CheckedULongLiteralV1(node.value, node.radix, span = sp)
                is BooleanNode -> CheckedBooleanLiteralV1(node.value, span = sp)
                is CharNode -> CheckedCharLiteralV1(node.value, span = sp)
                is StringLiteralNode -> CheckedStringLiteralV1(node.content, span = sp)
                is StringNode -> CheckedStringTemplateV1(node.nodes.map(::exportExpr), span = sp)
                is NullNode -> CheckedNullLiteralV1(span = sp)
                is VariableReferenceNode -> CheckedVarRefV1(
                    name = node.variableName,
                    transformedRefName = node.transformedRefName ?: node.variableName,
                    ownerClassFqn = node.ownerRef?.ownerRefName,
                    isPropertyOfThis = node.ownerRef != null,
                    type = typeOf(node.type),
                    span = sp,
                )
                is UnaryOpNode -> CheckedUnaryOpV1(
                    operator = node.operator,
                    operand = node.node?.let(::exportExpr) ?: CheckedUnsupportedExprV1("NullUnaryOperand", node.operator, span = sp),
                    operatorCall = node.call?.let(::exportCall),
                    type = typeOf(node.type),
                    span = sp,
                )
                is BinaryOpNode -> CheckedBinaryOpV1(
                    operator = node.operator,
                    left = exportExpr(node.node1),
                    right = exportExpr(node.node2),
                    operatorCall = node.call?.let(::exportCall),
                    isIeeeEquality = node.isIeeeEquality,
                    type = typeOf(node.type),
                    span = sp,
                )
                is InfixFunctionCallNode -> {
                    val isTypeTest = node.functionName == "is" || node.functionName == "!is"
                    CheckedInfixOpV1(
                        name = node.functionName,
                        left = exportExpr(node.node1),
                        right = if (isTypeTest) null else exportExpr(node.node2),
                        targetType = if (isTypeTest) typeOf(node.node2 as? TypeNode) else null,
                        call = node.call?.let(::exportCall),
                        type = typeOf(node.type),
                        span = sp,
                    )
                }
                is ElvisOpNode -> CheckedElvisV1(
                    primary = exportExpr(node.primaryNode),
                    fallback = exportExpr(node.fallbackNode),
                    type = typeOf(node.type),
                    span = sp,
                )
                is AsOpNode -> CheckedAsOpV1(
                    expression = exportExpr(node.expression),
                    targetType = typeOf(node.type),
                    isSafe = node.isNullable,
                    type = typeOf(node.type.copy(isNullable = node.type.isNullable || node.isNullable)),
                    span = sp,
                )
                is IndexOpNode -> CheckedIndexOpV1(
                    subject = exportExpr(node.subject),
                    indices = node.arguments.map(::exportExpr),
                    getCall = node.call?.let(::exportCall),
                    type = typeOf(node.type ?: node.call?.returnType),
                    span = sp,
                )
                is NavigationNode -> {
                    val resolvedPkg = node.resolvedPackageTarget
                    if (resolvedPkg != null) {
                        exportExpr(resolvedPkg)
                    } else {
                        CheckedNavigationV1(
                            subject = exportExpr(node.subject),
                            memberName = node.member.name,
                            memberTransformedRefName = node.transformedRefName ?: node.member.transformedRefName,
                            operator = node.operator,
                            memberKind = node.memberType?.name ?: "Direct",
                            type = typeOf(node.type),
                            span = sp,
                        )
                    }
                }
                is FunctionCallNode -> exportCall(node)
                is IfNode -> CheckedIfV1(
                    condition = exportExpr(node.condition),
                    trueBlock = node.trueBlock?.let(::exportBlock),
                    falseBlock = node.falseBlock?.let(::exportBlock),
                    type = typeOf(node.type),
                    span = sp,
                )
                is WhenNode -> CheckedWhenV1(
                    subjectVarName = node.subject?.valueName,
                    subjectTransformedRefName = node.subject?.valueTransformedRefName,
                    subjectExpr = node.subject?.value?.let(::exportExpr),
                    entries = node.entries.map { entry ->
                        CheckedWhenEntryV1(
                            isElse = entry.isElseCondition(),
                            conditions = entry.conditions.map { cond ->
                                val isTypeTest = cond.testType == WhenConditionNode.TestType.TypeTest
                                CheckedWhenConditionV1(
                                    testKind = cond.testType.name,
                                    isNegated = cond.isNegateResult,
                                    expression = if (isTypeTest) null else exportExpr(cond.expression),
                                    targetType = if (isTypeTest) typeOf(cond.expression as? TypeNode) else null,
                                    call = cond.call?.let(::exportCall),
                                    span = spanOf(cond.position),
                                )
                            },
                            body = exportBlock(entry.body),
                            span = spanOf(entry.position),
                        )
                    },
                    type = typeOf(node.type),
                    span = sp,
                )
                is LambdaLiteralNode -> CheckedLambdaV1(
                    parameters = node.valueParameters.map { p ->
                        CheckedParamV1(
                            name = p.name,
                            transformedRefName = p.transformedRefName ?: p.name,
                            type = typeOf(runCatching { p.type }.getOrNull()),
                            defaultValue = p.defaultValue?.let(::exportExpr),
                            isVararg = FunctionValueParameterModifier.vararg in p.modifiers,
                            span = spanOf(p.position),
                        )
                    },
                    body = exportBlock(node.body),
                    capturedRefs = node.accessedRefs?.properties?.sorted().orEmpty(),
                    label = node.labelName,
                    type = typeOf(node.type),
                    span = sp,
                )
                is CallableReferenceNode -> {
                    val lowered = node.lambda
                    if (lowered != null) {
                        val lambdaExpr = exportExpr(lowered)
                        val bound = node.boundReceiver
                        val capturedRef = node.boundReceiverCapturedRef
                        if (bound != null && capturedRef != null) {
                            val boundExported = exportExpr(bound)
                            CheckedBlockExprV1(
                                block = CheckedBlockV1(
                                    statements = listOf(
                                        CheckedVarDeclV1(
                                            name = capturedRef,
                                            transformedRefName = capturedRef,
                                            type = boundExported.type,
                                            isMutable = false,
                                            initialValue = boundExported,
                                            span = spanOf(bound.position),
                                        ),
                                        CheckedExprStmtV1(lambdaExpr, sp),
                                    ),
                                    returnType = lambdaExpr.type,
                                    isExpressionBody = true,
                                    span = sp,
                                ),
                                type = lambdaExpr.type,
                                span = sp,
                            )
                        } else {
                            lambdaExpr
                        }
                    } else {
                        CheckedUnsupportedExprV1("CallableReference", "${(node.receiver ?: node.resolvedUnboundReceiver)?.name.orEmpty()}::${node.name}", span = sp)
                    }
                }
                is ThrowNode -> CheckedThrowV1(exportExpr(node.value), span = sp)
                is TryNode -> CheckedTryV1(
                    mainBlock = exportBlock(node.mainBlock),
                    catches = node.catchBlocks.map { c: CatchNode ->
                        CheckedCatchV1(
                            varName = c.valueName,
                            varTransformedRefName = c.valueTransformedRefName ?: c.valueName,
                            catchType = typeOf(c.catchType),
                            body = exportBlock(c.block),
                            span = spanOf(c.position),
                        )
                    },
                    finallyBlock = node.finallyBlock?.let(::exportBlock),
                    type = typeOf(node.type),
                    span = sp,
                )
                is BlockNode -> {
                    val blk = exportBlock(node)
                    CheckedBlockExprV1(blk, blk.returnType, sp)
                }
                else -> CheckedUnsupportedExprV1(
                    nodeKind = node::class.simpleName ?: "UnknownAST",
                    detail = "Unsupported expression AST node",
                    span = sp,
                )
            }
        }

        private fun exportCall(node: FunctionCallNode): CheckedCallV1 {
            node.operatorInvokeCall?.let { return exportCall(it) }
            val sp = spanOf(node.position)
            val targetRef = node.functionRefName
            val ownerType = node.resolvedOwnerTypeName
            val nav = node.function as? NavigationNode
            val isPkgNav = nav?.resolvedPackageTarget != null
            val safeCall = nav?.operator == "?." && !isPkgNav
            val receiverExpr = when {
                nav != null && !isPkgNav -> exportExpr(nav.subject)
                else -> null
            }
            val fnName = when {
                nav != null -> nav.member.name
                node.function is VariableReferenceNode -> node.function.variableName
                node.function is TypeNode -> node.function.name
                node.function is FunctionDeclarationNode -> node.function.name
                else -> targetRef ?: "<call>"
            }
            val userMemberTargetId = if (node.callableType == CallableType.ClassMemberFunction && ownerType != null && targetRef != null) {
                memberIdByOwnerAndRef["$ownerType::$targetRef"]
            } else null
            val userTopTargetId = if (node.callableType != CallableType.ClassMemberFunction && targetRef != null) {
                idByTransformedRef[targetRef]
            } else null
            val builtinApiId = if (userMemberTargetId == null && userTopTargetId == null && targetRef != null) {
                if (node.callableType == CallableType.ClassMemberFunction && ownerType != null) {
                    env.findBuiltinClassMemberApiId(ownerType, fnName) ?: "$ownerType.$fnName"
                } else {
                    env.findBuiltinApiId(targetRef)
                }
            } else null
            val targetId = userMemberTargetId ?: userTopTargetId ?: builtinApiId ?: targetRef

            val typeArgs = if (node.declaredTypeArguments.isNotEmpty()) {
                node.declaredTypeArguments.map(::typeOf)
            } else {
                node.inferredTypeArguments?.map { typeOf(it) }.orEmpty()
            }

            return CheckedCallV1(
                calleeKind = node.callableType?.name ?: "UNKNOWN",
                targetId = targetId,
                functionName = fnName,
                transformedRefName = targetRef,
                receiver = receiverExpr,
                ownerTypeName = ownerType,
                safeCall = safeCall,
                arguments = node.arguments.map { arg: FunctionCallArgumentNode ->
                    CheckedArgV1(
                        index = arg.index,
                        name = arg.name,
                        value = exportExpr(arg.value),
                        span = spanOf(arg.position),
                    )
                },
                typeArguments = typeArgs,
                isSpecialFunction = node.isSpecialFunction == true,
                type = typeOf(node.returnType),
                span = sp,
            )
        }

        private fun exportBlock(block: BlockNode): CheckedBlockV1 {
            return CheckedBlockV1(
                statements = block.statements.flatMap(::exportStmtList),
                returnType = typeOf(block.returnType),
                isExpressionBody = block.format == FunctionBodyFormat.Expression,
                span = spanOf(block.position),
            )
        }

        private fun exportStmtList(node: ASTNode): List<CheckedStmtV1> {
            val sp = spanOf(node.position)
            return when (node) {
                is PropertyDeclarationNode -> listOf(
                    CheckedVarDeclV1(
                        name = node.name,
                        transformedRefName = node.transformedRefName ?: node.name,
                        type = typeOf(runCatching { node.type }.getOrNull()),
                        isMutable = node.isMutable,
                        initialValue = node.initialValue?.let(::exportExpr),
                        span = sp,
                    )
                )
                is DestructuringDeclarationNode -> {
                    val out = mutableListOf<CheckedStmtV1>()
                    out += exportStmtList(node.holder)
                    node.parts.forEach { out += exportStmtList(it) }
                    out
                }
                is AssignmentNode -> listOf(
                    CheckedAssignV1(
                        target = exportExpr(node.subject),
                        operator = node.operator,
                        value = exportExpr(node.value),
                        wholeCall = node.wholeFunctionCall?.let(::exportCall),
                        preAssignCall = node.preAssignFunctionCall?.let(::exportCall),
                        assignCall = node.assignFunctionCall?.let(::exportCall),
                        span = sp,
                    )
                )
                is ReturnNode -> listOf(
                    CheckedReturnV1(
                        value = node.value?.let(::exportExpr),
                        label = node.returnToLabel,
                        span = sp,
                    )
                )
                is BreakNode -> listOf(CheckedBreakV1(label = node.returnToLabel, span = sp))
                is ContinueNode -> listOf(CheckedContinueV1(label = node.returnToLabel, span = sp))
                is WhileNode -> listOf(
                    CheckedWhileV1(
                        condition = exportExpr(node.condition),
                        body = node.body?.let(::exportBlock),
                        label = node.label?.label,
                        span = sp,
                    )
                )
                is DoWhileNode -> listOf(
                    CheckedDoWhileV1(
                        condition = exportExpr(node.condition),
                        body = node.body?.let(::exportBlock),
                        label = node.label?.label,
                        span = sp,
                    )
                )
                is ForNode -> listOf(
                    CheckedForV1(
                        variables = node.variables.map { v ->
                            CheckedForVarV1(
                                name = v.name,
                                transformedRefName = v.transformedRefName ?: v.name,
                                type = typeOf(runCatching { v.type }.getOrNull()),
                                span = spanOf(v.position),
                            )
                        },
                        subject = exportExpr(node.subject),
                        body = exportBlock(node.body),
                        label = node.label?.label,
                        span = sp,
                    )
                )
                is BlockNode -> listOf(CheckedBlockStmtV1(exportBlock(node), sp))
                is TypeAliasDeclarationNode -> emptyList()
                is FunctionDeclarationNode, is ClassDeclarationNode, is DeclarationsNode -> listOf(
                    CheckedUnsupportedStmtV1(
                        nodeKind = node::class.simpleName ?: "LocalDeclaration",
                        detail = "Local declaration inside block",
                        span = sp,
                    )
                )
                else -> listOf(CheckedExprStmtV1(exportExpr(node), sp))
            }
        }

        private fun exportFunction(fn: FunctionDeclarationNode, moduleId: String, pkg: String, ownerClassFqn: String?): CheckedFunctionV1 =
            withTypeParams(fn.typeParameters) {
                val id = functionId(moduleId, pkg, ownerClassFqn, fn)
                CheckedFunctionV1(
                    id = id,
                    transformedRefName = fn.transformedRefName ?: fn.name,
                    moduleId = moduleId,
                    packageName = pkg,
                    name = fn.name,
                    receiverType = fn.receiver?.let(::typeOf),
                    typeParameters = fn.typeParameters.map { CheckedTypeParamV1(it.name, it.typeUpperBound?.let(::typeOf)) },
                    parameters = fn.valueParameters.map { p ->
                        CheckedParamV1(
                            name = p.name,
                            transformedRefName = p.transformedRefName ?: p.name,
                            type = typeOf(runCatching { p.type }.getOrNull()),
                            defaultValue = p.defaultValue?.let(::exportExpr),
                            isVararg = FunctionValueParameterModifier.vararg in p.modifiers,
                            span = spanOf(p.position),
                        )
                    },
                    returnType = typeOf(runCatching { fn.returnType }.getOrNull() ?: fn.declaredReturnType),
                    modifiers = fn.modifiers.map { it.name }.toSet(),
                    visibility = visOf(fn.visibility),
                    isExpressionBody = fn.body?.format == FunctionBodyFormat.Expression,
                    body = fn.body?.let(::exportBlock),
                    span = spanOf(fn.position),
                )
            }

        private fun exportProperty(prop: PropertyDeclarationNode, moduleId: String, pkg: String, ownerClassFqn: String?): CheckedPropertyV1 {
            val id = propertyId(moduleId, pkg, ownerClassFqn, prop)
            return CheckedPropertyV1(
                id = id,
                transformedRefName = prop.transformedRefName ?: prop.name,
                moduleId = moduleId,
                packageName = pkg,
                name = prop.name,
                receiverType = prop.receiver?.let(::typeOf),
                type = typeOf(runCatching { prop.type }.getOrNull()),
                isMutable = prop.isMutable,
                modifiers = prop.modifiers.map { it.name }.toSet(),
                visibility = visOf(prop.visibility),
                initialValue = prop.initialValue?.let(::exportExpr),
                hasCustomAccessor = prop.accessors != null,
                hasDelegate = prop.delegate != null || prop.delegation != null,
                span = spanOf(prop.position),
            )
        }

        private fun exportClass(cls: ClassDeclarationNode, moduleId: String, pkg: String, isObject: Boolean): CheckedClassV1 =
            withTypeParams(cls.typeParameters) {
            val id = classId(moduleId, pkg, cls)
            val secondaryCtors = cls.declarations.filterIsInstance<SecondaryConstructorNode>()
            var superClassFqn = cls.superInvocations?.firstNotNullOfOrNull { sup ->
                (sup as? FunctionCallNode)?.let { (it.function as? TypeNode)?.let { t -> typeOf(t).name } }
            }
            val delegatedSuperFromCtor = secondaryCtors.firstNotNullOfOrNull { sc ->
                if (sc.delegationKind == ConstructorDelegationKind.SUPER || sc.delegationKind == ConstructorDelegationKind.NONE) {
                    (sc.delegatedCall?.function as? TypeNode)?.let { typeOf(it).name }
                } else null
            }
            val superInterfaceFqns = mutableListOf<String>()
            cls.superInvocations?.filterIsInstance<TypeNode>()?.forEach { t ->
                val fqn = typeOf(t).name
                val isBareSuperClass = !cls.isInterface && superClassFqn == null && (
                    fqn == delegatedSuperFromCtor ||
                        (fqn !in interfaceFqns && (fqn in classFqns || env.builtinsForAnalysis?.table?.findClass(fqn)?.first?.isInterface == false))
                    )
                if (isBareSuperClass) {
                    superClassFqn = fqn
                } else {
                    superInterfaceFqns += fqn
                }
            }
            val memberProps = cls.declarations.filterIsInstance<PropertyDeclarationNode>().map {
                exportProperty(it, moduleId, pkg, cls.fullQualifiedName)
            }
            val memberFns = cls.declarations.filterIsInstance<FunctionDeclarationNode>().map {
                exportFunction(it, moduleId, pkg, cls.fullQualifiedName)
            } + secondaryCtors.mapIndexed { idx, sc ->
                val params = sc.valueParameters.map { p ->
                    CheckedParamV1(
                        name = p.name,
                        transformedRefName = p.transformedRefName ?: p.name,
                        type = typeOf(runCatching { p.type }.getOrNull()),
                        defaultValue = p.defaultValue?.let(::exportExpr),
                        isVararg = FunctionValueParameterModifier.vararg in p.modifiers,
                        span = spanOf(p.position),
                    )
                }
                val paramSig = sc.valueParameters.joinToString(",") { canonicalTypeSig(runCatching { it.type }.getOrNull()) }
                val ctorBodyStmts = buildList {
                    sc.delegatedCall?.let { dc -> add(CheckedExprStmtV1(exportCall(dc), spanOf(dc.position))) }
                    sc.body?.let { b -> addAll(b.statements.flatMap(::exportStmtList)) }
                }
                CheckedFunctionV1(
                    id = "${declIdPrefix(moduleId, pkg)}${cls.fullQualifiedName}.<init>($paramSig)",
                    transformedRefName = sc.transformedRefName ?: "${cls.fullQualifiedName}#ctor$idx",
                    moduleId = moduleId,
                    packageName = pkg,
                    name = "<init>",
                    receiverType = null,
                    typeParameters = emptyList(),
                    parameters = params,
                    returnType = CheckedTypeV1(cls.fullQualifiedName, emptyList(), false),
                    modifiers = setOf("constructor"),
                    visibility = visOf(sc.visibility),
                    isExpressionBody = false,
                    body = CheckedBlockV1(
                        statements = ctorBodyStmts,
                        returnType = CheckedTypeV1.UNIT,
                        isExpressionBody = false,
                        span = spanOf(sc.position),
                    ),
                    span = spanOf(sc.position),
                )
            }
            cls.declarations.filterIsInstance<ClassDeclarationNode>().filter { it.isCompanionObject }.forEach { comp ->
                classes += exportClass(comp, moduleId, pkg, isObject = true)
            }
            CheckedClassV1(
                id = id,
                fqn = cls.fullQualifiedName,
                name = cls.name,
                moduleId = moduleId,
                packageName = pkg,
                isInterface = cls.isInterface,
                isData = cls.isData,
                isSealed = cls.isSealed,
                isEnum = ClassModifier.enum in cls.modifiers,
                isAbstract = ClassModifier.abstract in cls.modifiers,
                isOpen = ClassModifier.open in cls.modifiers,
                isObject = isObject,
                visibility = visOf(cls.visibility),
                typeParameters = cls.typeParameters.map { CheckedTypeParamV1(it.name, it.typeUpperBound?.let(::typeOf)) },
                primaryConstructorParams = cls.primaryConstructor?.parameters?.map { cp ->
                    CheckedClassParamV1(
                        name = cp.parameter.name,
                        transformedRefName = cp.parameter.transformedRefName ?: cp.parameter.name,
                        type = typeOf(runCatching { cp.parameter.type }.getOrNull()),
                        isProperty = cp.isProperty,
                        isMutable = cp.isMutable,
                        defaultValue = cp.parameter.defaultValue?.let(::exportExpr),
                        visibility = visOf(cp.visibility),
                        span = spanOf(cp.position),
                    )
                }.orEmpty(),
                superClassFqn = superClassFqn,
                superInterfaceFqns = superInterfaceFqns,
                properties = memberProps,
                methods = memberFns,
                enumEntries = cls.enumEntries.map { it.name },
                span = spanOf(cls.position),
            )
            }

        private fun exportTopLevelDecl(node: ASTNode, moduleId: String, pkg: String, recordScriptStmt: Boolean) {
            when (node) {
                is DeclarationsNode -> {
                    val isObjDecl = node.nodes.size == 2 && node.nodes[0] is ClassDeclarationNode && node.nodes[1] is PropertyDeclarationNode
                    if (isObjDecl) {
                        classes += exportClass(node.nodes[0] as ClassDeclarationNode, moduleId, pkg, isObject = true)
                        properties += exportProperty(node.nodes[1] as PropertyDeclarationNode, moduleId, pkg, null)
                    } else {
                        node.nodes.forEach { exportTopLevelDecl(it, moduleId, pkg, recordScriptStmt) }
                    }
                }
                is FunctionDeclarationNode -> functions += exportFunction(node, moduleId, pkg, null)
                is PropertyDeclarationNode -> {
                    properties += exportProperty(node, moduleId, pkg, null)
                    if (recordScriptStmt) {
                        scriptStatements += exportStmtList(node)
                    }
                }
                is ClassDeclarationNode -> classes += exportClass(node, moduleId, pkg, isObject = node.isObject || node.isCompanionObject)
                is TypeAliasDeclarationNode -> {}
                else -> if (recordScriptStmt) {
                    scriptStatements += exportStmtList(node)
                }
            }
        }
    }
}
