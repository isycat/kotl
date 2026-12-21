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
import com.sunnychung.lib.multiplatform.kotlite.model.XmmIntrinsics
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
import com.sunnychung.lib.multiplatform.kotlite.model.ConstructorDelegationKind
import com.sunnychung.lib.multiplatform.kotlite.model.ClassTypeNode
import com.sunnychung.lib.multiplatform.kotlite.model.ConstFoldedValue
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
import com.sunnychung.lib.multiplatform.kotlite.model.SecondaryConstructorNode
import com.sunnychung.lib.multiplatform.kotlite.model.SearchFunctionModifier
import com.sunnychung.lib.multiplatform.kotlite.model.SemanticAnalyzerSymbolTable
import com.sunnychung.lib.multiplatform.kotlite.model.SemanticDummyRuntimeValue
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.StarType
import com.sunnychung.lib.multiplatform.kotlite.model.StringFieldIdentifierNode
import com.sunnychung.lib.multiplatform.kotlite.model.StringLiteralNode
import com.sunnychung.lib.multiplatform.kotlite.model.StringNode
import com.sunnychung.lib.multiplatform.kotlite.model.SymbolReferenceSet
import com.sunnychung.lib.multiplatform.kotlite.model.SymbolTable
import com.sunnychung.lib.multiplatform.kotlite.model.SymbolTableTypeVisitCache
import com.sunnychung.lib.multiplatform.kotlite.model.ThrowNode
import com.sunnychung.lib.multiplatform.kotlite.model.TryNode
import com.sunnychung.lib.multiplatform.kotlite.model.TypeAliasDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.TypeNode
import com.sunnychung.lib.multiplatform.kotlite.model.TypeParameterNode
import com.sunnychung.lib.multiplatform.kotlite.model.TypeParameterType
import com.sunnychung.lib.multiplatform.kotlite.model.TypeVariance
import com.sunnychung.lib.multiplatform.kotlite.model.UnaryOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.UnitType
import com.sunnychung.lib.multiplatform.kotlite.model.UserTypeAliasDefinition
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
import com.sunnychung.lib.multiplatform.kotlite.model.spreadElementType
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
    internal var hasXmmIntrinsicCalls: Boolean = false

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
    internal val constValuesByRef = mutableMapOf<String, ConstFoldedValue>()
    internal val constValuesByMember = mutableMapOf<Pair<String, String>, ConstFoldedValue>()
    internal val preRegisteredTypeAliases = mutableSetOf<TypeAliasDeclarationNode>()
    private var forbidBackingFieldPropertyName: String? = null
    private val lambdaReturnTypesStack = ArrayDeque<MutableList<TypeNode>>()
    private data class ClosureReturnFrame(val scope: SymbolTable, val label: String?, val allowCrossReturn: Boolean, val returnTypes: MutableList<TypeNode>)
    private val closureReturnFrames = ArrayDeque<ClosureReturnFrame>()
    private val pendingSealedSubtypesByParent = mutableMapOf<String, MutableList<String>>()
    private val pendingSealedParentNames = mutableSetOf<String>()
    private val activeReifiedTypeParams = mutableSetOf<String>()
    private data class NonLocalReturnFrame(val returnAddress: String?, val returnType: DataType?, val allowed: Boolean)
    private val nonLocalReturnStack = ArrayDeque<NonLocalReturnFrame>()

    init {
        val charger: () -> Unit = {
            if (enforceFrontendBudget) {
                frontendBudget?.chargeAnalysisWork(1L, SourcePosition.NONE)
            }
        }
        builtinSymbolTable.analysisWorkCharger = charger
        symbolTable.analysisWorkCharger = charger
    }

    private fun checkTailrecFunction(fn: FunctionDeclarationNode) {
        if (FunctionModifier.abstract in fn.modifiers || fn.body == null) {
            throw SemanticException(fn.position, "`tailrec` modifier is not applicable to abstract functions")
        }
        val enclosingClass = enclosingClassStack.lastOrNull()
        val isEffectivelyOpen = FunctionModifier.open in fn.declaredModifiers ||
            (FunctionModifier.open in fn.modifiers && (enclosingClass == null || ClassModifier.open in enclosingClass.modifiers))
        if (isEffectivelyOpen) {
            throw SemanticException(fn.position, "`tailrec` modifier is not applicable to `open` functions")
        }
        val selfRef = fn.transformedRefName ?: return
        var tailCallCount = 0

        fun isDirectSelfCall(call: FunctionCallNode): Boolean {
            if (call.functionRefName != selfRef) return false
            return when (val target = call.function) {
                is VariableReferenceNode -> target.ownerRef == null || target.ownerRef!!.ownerRefName.startsWith("this")
                is NavigationNode -> target.operator == "."
                else -> false
            }
        }

        fun walk(node: ASTNode?, inTailPos: Boolean, canReturnTail: Boolean) {
            if (node == null) return
            when (node) {
                is BlockNode -> {
                    node.statements.forEachIndexed { i, stmt ->
                        walk(stmt, inTailPos && i == node.statements.lastIndex, canReturnTail)
                    }
                }
                is ReturnNode -> {
                    if (node.returnToLabel.isEmpty() && canReturnTail) {
                        walk(node.value, inTailPos = true, canReturnTail = true)
                    } else {
                        walk(node.value, inTailPos = false, canReturnTail = false)
                    }
                }
                is IfNode -> {
                    walk(node.condition, inTailPos = false, canReturnTail = false)
                    walk(node.trueBlock, inTailPos = inTailPos, canReturnTail = canReturnTail)
                    walk(node.falseBlock, inTailPos = inTailPos, canReturnTail = canReturnTail)
                }
                is WhenNode -> {
                    walk(node.subject?.value, inTailPos = false, canReturnTail = false)
                    node.entries.forEach { entry ->
                        entry.conditions.forEach { walk(it.expression, inTailPos = false, canReturnTail = false) }
                        walk(entry.body, inTailPos = inTailPos, canReturnTail = canReturnTail)
                    }
                }
                is TryNode -> {
                    // Calls inside try/catch/finally are NEVER in tail position!
                    walk(node.mainBlock, inTailPos = false, canReturnTail = false)
                    node.catchBlocks.forEach { walk(it.block, inTailPos = false, canReturnTail = false) }
                    walk(node.finallyBlock, inTailPos = false, canReturnTail = false)
                }
                is FunctionCallNode -> {
                    node.arguments.forEach { walk(it.value, inTailPos = false, canReturnTail = false) }
                    if (node.function is NavigationNode) {
                        walk(node.function.subject, inTailPos = false, canReturnTail = false)
                    } else if (node.function !is VariableReferenceNode && node.function !is TypeNode) {
                        walk(node.function, inTailPos = false, canReturnTail = false)
                    }
                    if (node.operatorInvokeCall != null) {
                        walk(node.operatorInvokeCall, inTailPos = false, canReturnTail = false)
                    }
                    if (isDirectSelfCall(node)) {
                        if (!inTailPos) {
                            throw SemanticException(node.position, "Recursive call to `tailrec` function `${fn.name}` is not in tail position")
                        }
                        node.isTailRecursiveCall = true
                        tailCallCount++
                    }
                }
                is BinaryOpNode -> {
                    walk(node.node1, false, false)
                    walk(node.node2, false, false)
                }
                is UnaryOpNode -> walk(node.node, false, false)
                is ElvisOpNode -> {
                    walk(node.primaryNode, false, false)
                    walk(node.fallbackNode, false, false)
                }
                is AssignmentNode -> {
                    walk(node.subject, false, false)
                    walk(node.value, false, false)
                }
                is PropertyDeclarationNode -> {
                    walk(node.initialValue, false, false)
                    walk(node.delegate, false, false)
                }
                is DestructuringDeclarationNode -> walk(node.holder.initialValue, false, false)
                is DeclarationsNode -> node.nodes.forEach { walk(it, false, false) }
                is WhileNode -> {
                    walk(node.condition, false, false)
                    walk(node.body, false, canReturnTail)
                }
                is DoWhileNode -> {
                    walk(node.body, false, canReturnTail)
                    walk(node.condition, false, false)
                }
                is ForNode -> {
                    walk(node.subject, false, false)
                    walk(node.body, false, canReturnTail)
                }
                is NavigationNode -> walk(node.subject, false, false)
                is IndexOpNode -> {
                    walk(node.subject, false, false)
                    node.arguments.forEach { walk(it, false, false) }
                }
                is InfixFunctionCallNode -> {
                    walk(node.node1, false, false)
                    walk(node.node2, false, false)
                }
                is AsOpNode -> walk(node.expression, false, false)
                is ThrowNode -> walk(node.value, false, false)
                is StringNode -> node.nodes.forEach { walk(it, false, false) }
                is LambdaLiteralNode -> walk(node.body, false, false)
                is FunctionDeclarationNode -> walk(node.body, false, false)
                else -> {}
            }
        }

        walk(fn.body, inTailPos = true, canReturnTail = true)
        if (tailCallCount == 0) {
            throw SemanticException(fn.position, "`tailrec` function `${fn.name}` contains no tail-recursive call")
        }
    }

    private fun checkInlineParamNoEscape(fn: FunctionDeclarationNode) {
        val inlineParamRefs = mutableMapOf<String, FunctionValueParameterNode>()
        for (p in fn.valueParameters) {
            val expanded = runCatching { currentScope.expandUserTypeAlias(p.type) }.getOrDefault(p.type)
            if (expanded is FunctionTypeNode && FunctionValueParameterModifier.noinline !in p.modifiers) {
                p.transformedRefName?.let { inlineParamRefs[it] = p }
            }
        }
        if (inlineParamRefs.isEmpty()) return

        fun checkNode(node: ASTNode?, insideNonInlineLambda: Boolean) {
            if (node == null) return
            when (node) {
                is VariableReferenceNode -> {
                    val param = node.transformedRefName?.let { inlineParamRefs[it] }
                    if (param != null) {
                        throw SemanticException(
                            node.position,
                            "Illegal usage of inline-parameter `${param.name}`. Add `noinline` modifier to the parameter declaration",
                        )
                    }
                }
                is FunctionCallNode -> {
                    if (node.operatorInvokeCall != null) {
                        checkNode(node.operatorInvokeCall, insideNonInlineLambda)
                        return
                    }
                    // Direct call `p(...)` or `p.invoke(...)`: allowed if not inside a non-inline lambda (or if `p` is crossinline, allowed in any lambda!)
                    val calleeRef = when (val f = node.function) {
                        is VariableReferenceNode -> f
                        is NavigationNode -> if (f.member.name == "invoke") f.subject as? VariableReferenceNode else null
                        else -> null
                    }
                    val calleeRefName = when (node.function) {
                        is NavigationNode -> calleeRef?.transformedRefName
                        else -> node.functionRefName ?: calleeRef?.transformedRefName
                    }
                    val calleeParam = calleeRefName?.let { inlineParamRefs[it] }
                    if (calleeParam != null) {
                        if (insideNonInlineLambda && FunctionValueParameterModifier.crossinline !in calleeParam.modifiers) {
                            throw SemanticException(
                                calleeRef?.position ?: node.position,
                                "Can't inline `${calleeParam.name}` here: it may contain non-local returns. Add `crossinline` modifier to parameter declaration `${calleeParam.name}`",
                            )
                        }
                    } else {
                        checkNode(node.function, insideNonInlineLambda)
                    }

                    // Check arguments: passing an inline param to another inline fun's non-noinline parameter is allowed!
                    val targetFn = node.functionRefName?.let { ref ->
                        val origName = when (val f = node.function) {
                            is VariableReferenceNode -> f.variableName
                            is NavigationNode -> f.member.name
                            else -> null
                        }
                        var found: FunctionDeclarationNode? = origName?.let { name ->
                            currentScope.findFunctionsByOriginalName(name).firstOrNull { it.first.transformedRefName == ref }?.first
                        }
                        var cur: SymbolTable? = currentScope
                        while (cur != null && found == null) {
                            found = cur.findFunction(ref)?.first
                                ?: (cur as? SemanticAnalyzerSymbolTable)?.let { sast ->
                                    origName?.let { name ->
                                        sast.findFunctionsByOriginalName(name).firstOrNull { it.first.transformedRefName == ref }?.first
                                    }
                                }
                                ?: cur.findExtensionFunction(ref)
                            cur = cur.parentScope
                        }
                        if (found == null) {
                            val ownerClazz = node.resolvedOwnerTypeName?.let { currentScope.findClass(it)?.first }
                            found = ownerClazz?.findMemberFunctionByTransformedName(ref)
                                ?: ownerClazz?.findMemberFunctionWithEnclosingTypeNameByTransformedNameLinearSearch(ref)?.first
                        }
                        if (found == null) {
                            for (enc in enclosingClassStack) {
                                val m = enc.findMemberFunctionByTransformedName(ref)
                                    ?: enc.findMemberFunctionWithEnclosingTypeNameByTransformedNameLinearSearch(ref)?.first
                                if (m != null) {
                                    found = m
                                    break
                                }
                            }
                        }
                        found
                    }
                    val isTargetInline = targetFn != null && FunctionModifier.inline in targetFn.modifiers
                    node.arguments.forEachIndexed { idx, arg ->
                        val argRef = arg.value as? VariableReferenceNode
                        val argParam = argRef?.transformedRefName?.let { inlineParamRefs[it] }
                        if (argParam != null && isTargetInline && targetFn != null) {
                            val targetParam = if (arg.name != null) {
                                targetFn.valueParameters.firstOrNull { it.name == arg.name }
                            } else {
                                targetFn.valueParameters.getOrNull(idx)
                            }
                            if (targetParam != null && FunctionValueParameterModifier.noinline !in targetParam.modifiers) {
                                // Forwarding a non-crossinline inline param into a crossinline param (or from inside a non-inline lambda) is illegal because it may contain non-local returns!
                                if ((insideNonInlineLambda || FunctionValueParameterModifier.crossinline in targetParam.modifiers) &&
                                    FunctionValueParameterModifier.crossinline !in argParam.modifiers
                                ) {
                                    throw SemanticException(
                                        argRef.position,
                                        "Can't inline `${argParam.name}` here: it may contain non-local returns. Add `crossinline` modifier to parameter declaration `${argParam.name}`",
                                    )
                                }
                                return@forEachIndexed
                            }
                        }
                        val argInNonInlineLambda = if (arg.value is LambdaLiteralNode) {
                            insideNonInlineLambda || !arg.value.allowNonLocalReturn
                        } else {
                            insideNonInlineLambda
                        }
                        checkNode(arg.value, argInNonInlineLambda)
                    }
                }
                is LambdaLiteralNode -> {
                    val nowNonInline = insideNonInlineLambda || !node.allowNonLocalReturn
                    checkNode(node.body, nowNonInline)
                }
                is BlockNode -> node.statements.forEach { checkNode(it, insideNonInlineLambda) }
                is ReturnNode -> checkNode(node.value, insideNonInlineLambda)
                is IfNode -> {
                    checkNode(node.condition, insideNonInlineLambda)
                    checkNode(node.trueBlock, insideNonInlineLambda)
                    checkNode(node.falseBlock, insideNonInlineLambda)
                }
                is WhenNode -> {
                    checkNode(node.subject?.value, insideNonInlineLambda)
                    node.entries.forEach { entry ->
                        entry.conditions.forEach { checkNode(it.expression, insideNonInlineLambda) }
                        checkNode(entry.body, insideNonInlineLambda)
                    }
                }
                is WhileNode -> {
                    checkNode(node.condition, insideNonInlineLambda)
                    checkNode(node.body, insideNonInlineLambda)
                }
                is DoWhileNode -> {
                    checkNode(node.body, insideNonInlineLambda)
                    checkNode(node.condition, insideNonInlineLambda)
                }
                is ForNode -> {
                    checkNode(node.subject, insideNonInlineLambda)
                    checkNode(node.body, insideNonInlineLambda)
                }
                is TryNode -> {
                    checkNode(node.mainBlock, insideNonInlineLambda)
                    node.catchBlocks.forEach { checkNode(it.block, insideNonInlineLambda) }
                    checkNode(node.finallyBlock, insideNonInlineLambda)
                }
                is BinaryOpNode -> {
                    checkNode(node.node1, insideNonInlineLambda)
                    checkNode(node.node2, insideNonInlineLambda)
                }
                is UnaryOpNode -> checkNode(node.node, insideNonInlineLambda)
                is ElvisOpNode -> {
                    checkNode(node.primaryNode, insideNonInlineLambda)
                    checkNode(node.fallbackNode, insideNonInlineLambda)
                }
                is AssignmentNode -> {
                    checkNode(node.subject, insideNonInlineLambda)
                    checkNode(node.value, insideNonInlineLambda)
                }
                is PropertyDeclarationNode -> {
                    checkNode(node.initialValue, insideNonInlineLambda)
                    checkNode(node.delegate, insideNonInlineLambda)
                    node.accessors?.getter?.let { checkNode(it.body, true) }
                    node.accessors?.setter?.let { checkNode(it.body, true) }
                }
                is DestructuringDeclarationNode -> checkNode(node.holder.initialValue, insideNonInlineLambda)
                is DeclarationsNode -> node.nodes.forEach { checkNode(it, insideNonInlineLambda) }
                is NavigationNode -> checkNode(node.subject, insideNonInlineLambda)
                is IndexOpNode -> {
                    checkNode(node.subject, insideNonInlineLambda)
                    node.arguments.forEach { checkNode(it, insideNonInlineLambda) }
                }
                is InfixFunctionCallNode -> {
                    checkNode(node.node1, insideNonInlineLambda)
                    checkNode(node.node2, insideNonInlineLambda)
                }
                is AsOpNode -> checkNode(node.expression, insideNonInlineLambda)
                is ThrowNode -> checkNode(node.value, insideNonInlineLambda)
                is StringNode -> node.nodes.forEach { checkNode(it, insideNonInlineLambda) }
                is CallableReferenceNode -> checkNode(node.boundReceiver, insideNonInlineLambda)
                is FunctionDeclarationNode -> {
                    node.valueParameters.forEach { checkNode(it.defaultValue, true) }
                    checkNode(node.body, true)
                }
                is ClassDeclarationNode -> {
                    node.primaryConstructor?.parameters?.forEach { checkNode(it.parameter.defaultValue, true) }
                    node.superInvocations?.forEach { checkNode(it, true) }
                    node.enumEntries.forEach { entry -> entry.arguments.forEach { checkNode(it.value, true) } }
                    node.declarations.forEach { checkNode(it, true) }
                }
                is ClassInstanceInitializerNode -> checkNode(node.block, true)
                is SecondaryConstructorNode -> {
                    node.valueParameters.forEach { checkNode(it.defaultValue, true) }
                    node.delegationArguments.forEach { checkNode(it.value, true) }
                    checkNode(node.body, true)
                }
                else -> {}
            }
        }

        checkNode(fn.body, insideNonInlineLambda = false)
    }

    private fun flipVariance(v: TypeVariance): TypeVariance = when (v) {
        TypeVariance.OUT -> TypeVariance.IN
        TypeVariance.IN -> TypeVariance.OUT
        TypeVariance.INVARIANT -> TypeVariance.INVARIANT
    }

    private fun composeVariance(outer: TypeVariance, inner: TypeVariance): TypeVariance = when {
        outer == TypeVariance.INVARIANT || inner == TypeVariance.INVARIANT -> TypeVariance.INVARIANT
        outer == inner -> TypeVariance.OUT
        else -> TypeVariance.IN
    }

    private fun checkDeclarationSiteVariance(clazz: ClassDefinition) {
        val declaredVarianceByName = clazz.typeParameters
            .filter { it.variance != TypeVariance.INVARIANT }
            .associate { it.name to it.variance }
        if (declaredVarianceByName.isEmpty()) return

        fun checkType(typeNode: TypeNode, pos: SourcePosition, positionVariance: TypeVariance, shadowed: Set<String> = emptySet()) {
            val expanded = runCatching { currentScope.expandUserTypeAlias(typeNode) }.getOrDefault(typeNode)
            if (expanded.name in shadowed) return
            val tpVar = declaredVarianceByName[expanded.name]
            if (tpVar != null) {
                if (positionVariance == TypeVariance.INVARIANT || tpVar != positionVariance) {
                    throw SemanticException(
                        pos,
                        "Type parameter `${expanded.name}` is declared as `${tpVar.name.lowercase()}` but occurs in `${positionVariance.name.lowercase()}` position",
                    )
                }
                return
            }
            if (expanded is FunctionTypeNode) {
                val flipped = flipVariance(positionVariance)
                expanded.receiverType?.let { checkType(it, pos, flipped, shadowed) }
                expanded.parameterTypes?.forEach { checkType(it, pos, flipped, shadowed) }
                expanded.returnType?.let { checkType(it, pos, positionVariance, shadowed) }
                return
            }
            val args = expanded.arguments ?: return
            val targetCls = currentScope.findClass(expanded.transformedRefName ?: expanded.name)?.first
            args.forEachIndexed { idx, arg ->
                if (arg.name == "*") return@forEachIndexed
                val declV = targetCls?.typeParameters?.getOrNull(idx)?.variance ?: TypeVariance.INVARIANT
                val useV = arg.variance
                val effV = if (useV != TypeVariance.INVARIANT) useV else declV
                checkType(arg, pos, composeVariance(positionVariance, effV), shadowed)
            }
        }

        // Check supertypes (always covariant position; never private)
        clazz.superClassInvocation?.let { inv ->
            val supCls = clazz.superClass
            val supArgs = inv.typeArguments
            if (supCls != null && supArgs.isNotEmpty()) {
                val supType = TypeNode(inv.position, supCls.fullQualifiedName, supArgs, false)
                checkType(supType, inv.position, TypeVariance.OUT)
            }
        }
        clazz.delegatedSuperTypeNode?.let { supType ->
            checkType(supType, supType.position, TypeVariance.OUT)
        }
        clazz.superInterfaceTypes.forEach { ifaceType ->
            checkType(ifaceType, ifaceType.position, TypeVariance.OUT)
        }

        // Check non-private primary constructor properties
        clazz.primaryConstructor?.parameters?.forEach { cp ->
            if (!cp.isProperty || cp.visibility == VisibilityModifier.PRIVATE) return@forEach
            val expectedPos = if (cp.isMutable) TypeVariance.INVARIANT else TypeVariance.OUT
            checkType(cp.parameter.type, cp.position, expectedPos)
        }
        // Check non-private body properties (including member extension receivers)
        clazz.declarations.filterIsInstance<PropertyDeclarationNode>().forEach { prop ->
            if (prop.visibility == VisibilityModifier.PRIVATE) return@forEach
            prop.receiver?.let { checkType(it, prop.position, TypeVariance.IN) }
            val expectedPos = if (prop.isMutable) TypeVariance.INVARIANT else TypeVariance.OUT
            checkType(prop.type, prop.position, expectedPos)
        }
        // Check non-private member functions (respecting shadowed method type parameters, checking bounds & extension receivers)
        clazz.declarations.filterIsInstance<FunctionDeclarationNode>().forEach { fn ->
            if (fn.visibility == VisibilityModifier.PRIVATE) return@forEach
            val fnShadowed = fn.typeParameters.map { it.name }.toSet()
            fn.typeParameters.forEach { tp ->
                tp.typeUpperBound?.let { checkType(it, tp.position, TypeVariance.IN, fnShadowed) }
            }
            fn.receiver?.let { checkType(it, fn.position, TypeVariance.IN, fnShadowed) }
            fn.valueParameters.forEach { vp ->
                checkType(vp.type, vp.position, TypeVariance.IN, fnShadowed)
            }
            checkType(fn.returnType, fn.position, TypeVariance.OUT, fnShadowed)
        }
    }

    private fun TypeNode.mentionsTypeParameterInPosition(
        targetNames: Set<String>,
        targetPosition: TypeVariance,
        currentPosition: TypeVariance = TypeVariance.OUT,
    ): Boolean {
        val expanded = runCatching { currentScope.expandUserTypeAlias(this) }.getOrDefault(this)
        if (expanded.name in targetNames) {
            return currentPosition == targetPosition || currentPosition == TypeVariance.INVARIANT
        }
        if (expanded is FunctionTypeNode) {
            val flipped = flipVariance(currentPosition)
            if (expanded.receiverType?.mentionsTypeParameterInPosition(targetNames, targetPosition, flipped) == true) return true
            if (expanded.parameterTypes?.any { it.mentionsTypeParameterInPosition(targetNames, targetPosition, flipped) } == true) return true
            if (expanded.returnType?.mentionsTypeParameterInPosition(targetNames, targetPosition, currentPosition) == true) return true
            return false
        }
        val args = expanded.arguments ?: return false
        val targetCls = currentScope.findClass(expanded.transformedRefName ?: expanded.name)?.first
        return args.withIndex().any { (idx, arg) ->
            if (arg.name == "*") false
            else {
                val declV = targetCls?.typeParameters?.getOrNull(idx)?.variance ?: TypeVariance.INVARIANT
                val effV = if (arg.variance != TypeVariance.INVARIANT) arg.variance else declV
                arg.mentionsTypeParameterInPosition(targetNames, targetPosition, composeVariance(currentPosition, effV))
            }
        }
    }

    private fun checkUseSiteProjectionCall(position: SourcePosition, receiverDataType: DataType, fn: FunctionDeclarationNode) {
        val objType = receiverDataType as? ObjectType ?: return
        val outProjectedParams = objType.clazz.typeParameters.mapIndexedNotNull { idx, tp ->
            if (objType.argumentVariances.getOrNull(idx) == TypeVariance.OUT) tp.name else null
        }.toSet()
        val starProjectedParams = objType.clazz.typeParameters.mapIndexedNotNull { idx, tp ->
            if (objType.arguments.getOrNull(idx) == StarType) tp.name else null
        }.toSet()
        val inProjectedParams = objType.clazz.typeParameters.mapIndexedNotNull { idx, tp ->
            if (objType.argumentVariances.getOrNull(idx) == TypeVariance.IN) tp.name else null
        }.toSet()
        if (outProjectedParams.isEmpty() && starProjectedParams.isEmpty() && inProjectedParams.isEmpty()) return
        for (vp in fn.valueParameters) {
            if (outProjectedParams.isNotEmpty() && vp.type.mentionsTypeParameterInPosition(outProjectedParams, TypeVariance.IN, TypeVariance.IN)) {
                throw SemanticException(
                    position,
                    "Type projection `out` prohibits calling `${fn.name}` with parameter `${vp.name}: ${vp.type.descriptiveName()}`",
                )
            }
            if (starProjectedParams.isNotEmpty() && vp.type.mentionsTypeParameterInPosition(starProjectedParams, TypeVariance.IN, TypeVariance.IN)) {
                throw SemanticException(
                    position,
                    "Star projection `*` prohibits calling `${fn.name}` with parameter `${vp.name}: ${vp.type.descriptiveName()}`",
                )
            }
            if (inProjectedParams.isNotEmpty() && vp.type.mentionsTypeParameterInPosition(inProjectedParams, TypeVariance.OUT, TypeVariance.IN)) {
                throw SemanticException(
                    position,
                    "Type projection `in` prohibits calling `${fn.name}` with parameter `${vp.name}: ${vp.type.descriptiveName()}`",
                )
            }
        }
    }

    private fun widenInProjectedType(
        receiverDataType: DataType,
        rawDeclaredType: TypeNode,
        resolvedType: TypeNode,
        shadowedTypeParams: Set<String> = emptySet(),
    ): TypeNode {
        val objType = receiverDataType as? ObjectType ?: return resolvedType
        val widenMap = mutableMapOf<String, TypeNode>()
        objType.clazz.typeParameters.forEachIndexed { idx, tp ->
            if (tp.name in shadowedTypeParams) return@forEachIndexed
            val v = objType.argumentVariances.getOrNull(idx) ?: TypeVariance.INVARIANT
            val arg = objType.arguments.getOrNull(idx)
            if (v == TypeVariance.IN) {
                widenMap[tp.name] = typeRegistry["Any?"]!!
            } else if (arg == StarType) {
                widenMap[tp.name] = tp.typeUpperBound ?: typeRegistry["Any?"]!!
            }
        }
        if (widenMap.isEmpty()) return resolvedType

        fun widen(raw: TypeNode, res: TypeNode, pos: TypeVariance): TypeNode {
            val rawExp = runCatching { currentScope.expandUserTypeAlias(raw) }.getOrDefault(raw)
            val widenedTarget = widenMap[rawExp.name]
            if (widenedTarget != null) {
                return if (pos == TypeVariance.OUT) {
                    if (rawExp.isNullable && !widenedTarget.isNullable) widenedTarget.copy(isNullable = true) else widenedTarget
                } else {
                    res
                }
            }
            if (rawExp is FunctionTypeNode && res is FunctionTypeNode) {
                val flipped = flipVariance(pos)
                val newRecv = if (rawExp.receiverType != null && res.receiverType != null) widen(rawExp.receiverType, res.receiverType, flipped) else res.receiverType
                val newParams = if (rawExp.parameterTypes != null && res.parameterTypes != null && rawExp.parameterTypes.size == res.parameterTypes.size) {
                    rawExp.parameterTypes.indices.map { i -> widen(rawExp.parameterTypes[i], res.parameterTypes[i], flipped) }
                } else res.parameterTypes
                val newRet = if (rawExp.returnType != null && res.returnType != null) widen(rawExp.returnType, res.returnType, pos) else res.returnType
                return FunctionTypeNode(
                    position = res.position,
                    receiverType = newRecv,
                    parameterTypes = newParams,
                    returnType = newRet,
                    isNullable = res.isNullable,
                    extensionFunctionRefName = res.extensionFunctionRefName,
                    variance = res.variance,
                )
            }
            val rawArgs = rawExp.arguments
            val resArgs = res.arguments
            if (rawArgs != null && resArgs != null && rawArgs.size == resArgs.size) {
                val targetCls = currentScope.findClass(rawExp.transformedRefName ?: rawExp.name)?.first
                val isReadOnlyCollectionCovariant = targetCls?.fullQualifiedName in setOf("List", "Iterable", "Collection", "Set", "Sequence")
                val newArgs = rawArgs.indices.map { i ->
                    val rArg = rawArgs[i]
                    val sArg = resArgs[i]
                    if (rArg.name == "*") sArg
                    else {
                        val declV = if (isReadOnlyCollectionCovariant && i == 0) {
                            TypeVariance.OUT
                        } else {
                            targetCls?.typeParameters?.getOrNull(i)?.variance ?: TypeVariance.INVARIANT
                        }
                        val effV = if (rArg.variance != TypeVariance.INVARIANT) rArg.variance else declV
                        val composed = composeVariance(pos, effV)
                        val rArgExp = runCatching { currentScope.expandUserTypeAlias(rArg) }.getOrDefault(rArg)
                        if (composed == TypeVariance.INVARIANT && pos == TypeVariance.OUT && widenMap.containsKey(rArgExp.name)) {
                            val wt = widenMap[rArgExp.name]!!
                            val widened = if (rArgExp.isNullable && !wt.isNullable) wt.copy(isNullable = true) else wt
                            widened.withVariance(TypeVariance.OUT)
                        } else {
                            widen(rArg, sArg, composed)
                        }
                    }
                }
                return if (newArgs == resArgs) res else TypeNode(res.position, res.name, newArgs, res.isNullable, res.transformedRefName, variance = res.variance)
            }
            return res
        }

        return widen(rawDeclaredType, resolvedType, TypeVariance.OUT)
    }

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

    internal fun checkUserTypeAliasVisibility(position: SourcePosition, alias: UserTypeAliasDefinition) {
        when (alias.visibility) {
            VisibilityModifier.PUBLIC -> return
            VisibilityModifier.INTERNAL -> {
                if (activeModuleId != null && alias.declaringModuleId != null && activeModuleId != alias.declaringModuleId) {
                    throw SemanticException(position, "Cannot access '${alias.fullQualifiedName}': it is internal in module '${alias.declaringModuleId}'")
                }
            }
            VisibilityModifier.PRIVATE -> {
                if (activeFilePath != null && alias.declaringFile != null && activeFilePath != alias.declaringFile) {
                    throw SemanticException(position, "Cannot access '${alias.fullQualifiedName}': it is private in '${alias.declaringFile}'")
                }
            }
            VisibilityModifier.PROTECTED -> return
        }
    }

    internal fun checkTypeNodeAliasVisibility(typeNode: TypeNode) {
        if (typeNode is FunctionTypeNode) {
            typeNode.receiverType?.let { checkTypeNodeAliasVisibility(it) }
            typeNode.parameterTypes?.forEach { checkTypeNodeAliasVisibility(it) }
            typeNode.returnType?.let { checkTypeNodeAliasVisibility(it) }
            return
        }
        val lookupName = typeNode.transformedRefName ?: typeNode.name
        val alias = currentScope.findUserTypeAlias(lookupName)?.first
            ?: if (typeNode.transformedRefName != null) currentScope.findUserTypeAlias(typeNode.name)?.first else null
        if (alias != null) {
            if (typeNode.transformedRefName == null) {
                typeNode.transformedRefName = alias.fullQualifiedName
            }
            checkUserTypeAliasVisibility(typeNode.position, alias)
            recordNegativeLookup(LookupKind.TYPEALIAS, null, typeNode.name, alias.fullQualifiedName)
        }
        typeNode.arguments?.forEach { checkTypeNodeAliasVisibility(it) }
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
            enclosingClassStack.any { enc ->
                enc.fullQualifiedName == declaringClass.fullQualifiedName ||
                    enc.companionObject?.fullQualifiedName == declaringClass.fullQualifiedName ||
                    enc.enclosingClassFqn == declaringClass.fullQualifiedName ||
                    declaringClass.enclosingClassFqn == enc.fullQualifiedName
            }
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

    private fun recordConstantFoldLiteral(position: SourcePosition, targetType: String) {
        if (position.index < 0) return
        literalsReadSet += position.index
        val file = activeFilePath ?: position.filename
        if (file.isNotEmpty()) {
            literalsReadByFile.getOrPut(file) { mutableSetOf() } += position.index
        }
        literalDependencyRecorder?.invoke(
            LiteralDependencyRecord(
                file = file,
                offset = position.index,
                kind = LiteralDependencyKind.CONSTANT_FOLD,
                targetType = targetType,
            )
        )
    }

    private fun constValueToString(v: ConstFoldedValue): String = when (v) {
        is ConstFoldedValue.ConstByte -> v.value.toString()
        is ConstFoldedValue.ConstShort -> v.value.toString()
        is ConstFoldedValue.ConstInt -> v.value.toString()
        is ConstFoldedValue.ConstLong -> v.value.toString()
        is ConstFoldedValue.ConstFloat -> v.value.toString()
        is ConstFoldedValue.ConstDouble -> v.value.toString()
        is ConstFoldedValue.ConstUByte -> v.value.toString()
        is ConstFoldedValue.ConstUShort -> v.value.toString()
        is ConstFoldedValue.ConstUInt -> v.value.toString()
        is ConstFoldedValue.ConstULong -> v.value.toString()
        is ConstFoldedValue.ConstBoolean -> v.value.toString()
        is ConstFoldedValue.ConstChar -> v.value.toString()
        is ConstFoldedValue.ConstString -> v.value
    }

    private fun evaluateConstExpression(node: ASTNode, targetType: DataType?): ConstFoldedValue {
        fun notConst(pos: SourcePosition = node.position): Nothing =
            throw SemanticException(pos, "Const `val` initializer should be a constant value")

        return when (node) {
            is IntegerNode -> {
                val targetName = (targetType as? PrimitiveType)?.typeName
                when (targetName) {
                    PrimitiveTypeName.Byte -> {
                        recordConstantFoldLiteral(node.position, "Byte")
                        ConstFoldedValue.ConstByte(node.value.toByte())
                    }
                    PrimitiveTypeName.Short -> {
                        recordConstantFoldLiteral(node.position, "Short")
                        ConstFoldedValue.ConstShort(node.value.toShort())
                    }
                    PrimitiveTypeName.Long -> {
                        recordConstantFoldLiteral(node.position, "Long")
                        ConstFoldedValue.ConstLong(node.value.toLong())
                    }
                    else -> {
                        recordConstantFoldLiteral(node.position, "Int")
                        ConstFoldedValue.ConstInt(node.value)
                    }
                }
            }
            is LongNode -> {
                recordConstantFoldLiteral(node.position, "Long")
                ConstFoldedValue.ConstLong(node.value)
            }
            is FloatNode -> {
                recordConstantFoldLiteral(node.position, "Float")
                ConstFoldedValue.ConstFloat(node.value)
            }
            is DoubleNode -> {
                recordConstantFoldLiteral(node.position, "Double")
                ConstFoldedValue.ConstDouble(node.value)
            }
            is UIntNode -> {
                val targetName = (targetType as? PrimitiveType)?.typeName
                when (targetName) {
                    PrimitiveTypeName.UByte -> {
                        recordConstantFoldLiteral(node.position, "UByte")
                        ConstFoldedValue.ConstUByte(node.value.toUByte())
                    }
                    PrimitiveTypeName.UShort -> {
                        recordConstantFoldLiteral(node.position, "UShort")
                        ConstFoldedValue.ConstUShort(node.value.toUShort())
                    }
                    PrimitiveTypeName.ULong -> {
                        recordConstantFoldLiteral(node.position, "ULong")
                        ConstFoldedValue.ConstULong(node.value.toULong())
                    }
                    else -> {
                        recordConstantFoldLiteral(node.position, "UInt")
                        ConstFoldedValue.ConstUInt(node.value)
                    }
                }
            }
            is ULongNode -> {
                recordConstantFoldLiteral(node.position, "ULong")
                ConstFoldedValue.ConstULong(node.value)
            }
            is BooleanNode -> {
                recordConstantFoldLiteral(node.position, "Boolean")
                ConstFoldedValue.ConstBoolean(node.value)
            }
            is CharNode -> {
                recordConstantFoldLiteral(node.position, "Char")
                ConstFoldedValue.ConstChar(node.value)
            }
            is StringLiteralNode -> {
                recordConstantFoldLiteral(node.position, "String")
                ConstFoldedValue.ConstString(node.content)
            }
            is StringNode -> {
                if (node.nodes.isEmpty()) {
                    recordConstantFoldLiteral(node.position, "String")
                }
                val sb = StringBuilder()
                for (part in node.nodes) {
                    if (part is StringLiteralNode) {
                        recordConstantFoldLiteral(part.position, "String")
                        sb.append(part.content)
                    } else {
                        sb.append(constValueToString(evaluateConstExpression(part, null)))
                    }
                }
                ConstFoldedValue.ConstString(sb.toString())
            }
            is VariableReferenceNode -> {
                val byRef = node.transformedRefName?.let { constValuesByRef[it] }
                if (byRef != null) return byRef
                val owner = node.ownerRef?.ownerRefName
                if (owner != null) {
                    val ownerFqn = owner.removePrefix("this/").removePrefix("companion/").removePrefix("companion-self/")
                    constValuesByMember[ownerFqn to node.variableName]?.let { return it }
                }
                notConst(node.position)
            }
            is NavigationNode -> {
                val pkgTarget = node.resolvedPackageTarget
                if (pkgTarget is VariableReferenceNode) {
                    pkgTarget.transformedRefName?.let { constValuesByRef[it] }?.let { return it }
                }
                if (node.operator == "." && node.memberType == NavigationNode.MemberType.Direct) {
                    val subjType = node.subject.type().unboxClassTypeAsCompanion().toDataType()
                    if (subjType is ObjectType) {
                        constValuesByMember[subjType.clazz.fullQualifiedName to node.member.name]?.let { return it }
                    }
                }
                notConst(node.position)
            }
            is UnaryOpNode -> {
                val inner = node.node ?: notConst(node.position)
                val targetName = (targetType as? PrimitiveType)?.typeName
                if (node.operator == "-" && inner is IntegerNode && targetName in setOf(PrimitiveTypeName.Byte, PrimitiveTypeName.Short, PrimitiveTypeName.Long)) {
                    val neg = -inner.value.toLong()
                    return when (targetName) {
                        PrimitiveTypeName.Byte -> {
                            recordConstantFoldLiteral(inner.position, "Byte")
                            ConstFoldedValue.ConstByte(neg.toByte())
                        }
                        PrimitiveTypeName.Short -> {
                            recordConstantFoldLiteral(inner.position, "Short")
                            ConstFoldedValue.ConstShort(neg.toShort())
                        }
                        else -> {
                            recordConstantFoldLiteral(inner.position, "Long")
                            ConstFoldedValue.ConstLong(neg)
                        }
                    }
                }
                if (node.operator == "+" && inner is IntegerNode && targetName in setOf(PrimitiveTypeName.Byte, PrimitiveTypeName.Short, PrimitiveTypeName.Long)) {
                    return evaluateConstExpression(inner, targetType)
                }
                val v = evaluateConstExpression(inner, null)
                when (node.operator) {
                    "+" -> when (v) {
                        is ConstFoldedValue.ConstByte -> ConstFoldedValue.ConstInt(+v.value)
                        is ConstFoldedValue.ConstShort -> ConstFoldedValue.ConstInt(+v.value)
                        is ConstFoldedValue.ConstInt -> ConstFoldedValue.ConstInt(+v.value)
                        is ConstFoldedValue.ConstLong -> ConstFoldedValue.ConstLong(+v.value)
                        is ConstFoldedValue.ConstFloat -> ConstFoldedValue.ConstFloat(+v.value)
                        is ConstFoldedValue.ConstDouble -> ConstFoldedValue.ConstDouble(+v.value)
                        else -> notConst(node.position)
                    }
                    "-" -> when (v) {
                        is ConstFoldedValue.ConstByte -> ConstFoldedValue.ConstInt(-v.value)
                        is ConstFoldedValue.ConstShort -> ConstFoldedValue.ConstInt(-v.value)
                        is ConstFoldedValue.ConstInt -> ConstFoldedValue.ConstInt(-v.value)
                        is ConstFoldedValue.ConstLong -> ConstFoldedValue.ConstLong(-v.value)
                        is ConstFoldedValue.ConstFloat -> ConstFoldedValue.ConstFloat(-v.value)
                        is ConstFoldedValue.ConstDouble -> ConstFoldedValue.ConstDouble(-v.value)
                        else -> notConst(node.position)
                    }
                    "!" -> when (v) {
                        is ConstFoldedValue.ConstBoolean -> ConstFoldedValue.ConstBoolean(!v.value)
                        else -> notConst(node.position)
                    }
                    else -> notConst(node.position)
                }
            }
            is BinaryOpNode -> {
                if (node.hasFunctionCall == true) notConst(node.position)
                val l = evaluateConstExpression(node.node1, null)
                val r = evaluateConstExpression(node.node2, null)
                fun asSignedDouble(v: ConstFoldedValue): Double? = when (v) {
                    is ConstFoldedValue.ConstByte -> v.value.toDouble()
                    is ConstFoldedValue.ConstShort -> v.value.toDouble()
                    is ConstFoldedValue.ConstInt -> v.value.toDouble()
                    is ConstFoldedValue.ConstLong -> v.value.toDouble()
                    is ConstFoldedValue.ConstFloat -> v.value.toDouble()
                    is ConstFoldedValue.ConstDouble -> v.value
                    else -> null
                }
                fun asSignedLong(v: ConstFoldedValue): Long? = when (v) {
                    is ConstFoldedValue.ConstByte -> v.value.toLong()
                    is ConstFoldedValue.ConstShort -> v.value.toLong()
                    is ConstFoldedValue.ConstInt -> v.value.toLong()
                    is ConstFoldedValue.ConstLong -> v.value
                    else -> null
                }
                fun asUnsignedULong(v: ConstFoldedValue): ULong? = when (v) {
                    is ConstFoldedValue.ConstUByte -> v.value.toULong()
                    is ConstFoldedValue.ConstUShort -> v.value.toULong()
                    is ConstFoldedValue.ConstUInt -> v.value.toULong()
                    is ConstFoldedValue.ConstULong -> v.value
                    else -> null
                }
                when (node.operator) {
                    "+", "-", "*", "/", "%" -> {
                        if (node.operator == "+" && (l is ConstFoldedValue.ConstString || r is ConstFoldedValue.ConstString)) {
                            ConstFoldedValue.ConstString(constValueToString(l) + constValueToString(r))
                        } else if (l is ConstFoldedValue.ConstChar && r is ConstFoldedValue.ConstInt && (node.operator == "+" || node.operator == "-")) {
                            ConstFoldedValue.ConstChar(if (node.operator == "+") l.value + r.value else l.value - r.value)
                        } else if (l is ConstFoldedValue.ConstChar && r is ConstFoldedValue.ConstChar && node.operator == "-") {
                            ConstFoldedValue.ConstInt(l.value - r.value)
                        } else if (asUnsignedULong(l) != null && asUnsignedULong(r) != null) {
                            val isULong = l is ConstFoldedValue.ConstULong || r is ConstFoldedValue.ConstULong
                            val lv = asUnsignedULong(l)!!
                            val rv = asUnsignedULong(r)!!
                            if ((node.operator == "/" || node.operator == "%") && rv == 0UL) {
                                throw SemanticException(node.position, "Division by zero in constant expression")
                            }
                            if (isULong) {
                                val res = when (node.operator) {
                                    "+" -> lv + rv; "-" -> lv - rv; "*" -> lv * rv; "/" -> lv / rv; else -> lv % rv
                                }
                                ConstFoldedValue.ConstULong(res)
                            } else {
                                val li = lv.toUInt(); val ri = rv.toUInt()
                                val res = when (node.operator) {
                                    "+" -> li + ri; "-" -> li - ri; "*" -> li * ri; "/" -> li / ri; else -> li % ri
                                }
                                ConstFoldedValue.ConstUInt(res)
                            }
                        } else if (asSignedDouble(l) != null && asSignedDouble(r) != null) {
                            when {
                                l is ConstFoldedValue.ConstDouble || r is ConstFoldedValue.ConstDouble -> {
                                    val lv = asSignedDouble(l)!!; val rv = asSignedDouble(r)!!
                                    val res = when (node.operator) {
                                        "+" -> lv + rv; "-" -> lv - rv; "*" -> lv * rv; "/" -> lv / rv; else -> lv % rv
                                    }
                                    ConstFoldedValue.ConstDouble(res)
                                }
                                l is ConstFoldedValue.ConstFloat || r is ConstFoldedValue.ConstFloat -> {
                                    val lv = asSignedDouble(l)!!.toFloat(); val rv = asSignedDouble(r)!!.toFloat()
                                    val res = when (node.operator) {
                                        "+" -> lv + rv; "-" -> lv - rv; "*" -> lv * rv; "/" -> lv / rv; else -> lv % rv
                                    }
                                    ConstFoldedValue.ConstFloat(res)
                                }
                                l is ConstFoldedValue.ConstLong || r is ConstFoldedValue.ConstLong -> {
                                    val lv = asSignedLong(l)!!; val rv = asSignedLong(r)!!
                                    if ((node.operator == "/" || node.operator == "%") && rv == 0L) {
                                        throw SemanticException(node.position, "Division by zero in constant expression")
                                    }
                                    val res = when (node.operator) {
                                        "+" -> lv + rv; "-" -> lv - rv; "*" -> lv * rv; "/" -> lv / rv; else -> lv % rv
                                    }
                                    ConstFoldedValue.ConstLong(res)
                                }
                                else -> {
                                    val lv = asSignedLong(l)!!.toInt(); val rv = asSignedLong(r)!!.toInt()
                                    if ((node.operator == "/" || node.operator == "%") && rv == 0) {
                                        throw SemanticException(node.position, "Division by zero in constant expression")
                                    }
                                    val res = when (node.operator) {
                                        "+" -> lv + rv; "-" -> lv - rv; "*" -> lv * rv; "/" -> lv / rv; else -> lv % rv
                                    }
                                    ConstFoldedValue.ConstInt(res)
                                }
                            }
                        } else notConst(node.position)
                    }
                    "&&", "||" -> {
                        if (l is ConstFoldedValue.ConstBoolean && r is ConstFoldedValue.ConstBoolean) {
                            ConstFoldedValue.ConstBoolean(if (node.operator == "&&") l.value && r.value else l.value || r.value)
                        } else notConst(node.position)
                    }
                    "<", "<=", ">", ">=" -> {
                        val cmp = when {
                            l is ConstFoldedValue.ConstString && r is ConstFoldedValue.ConstString -> l.value.compareTo(r.value)
                            l is ConstFoldedValue.ConstChar && r is ConstFoldedValue.ConstChar -> l.value.compareTo(r.value)
                            asUnsignedULong(l) != null && asUnsignedULong(r) != null -> asUnsignedULong(l)!!.compareTo(asUnsignedULong(r)!!)
                            l is ConstFoldedValue.ConstDouble || r is ConstFoldedValue.ConstDouble ||
                                l is ConstFoldedValue.ConstFloat || r is ConstFoldedValue.ConstFloat -> {
                                val lv = asSignedDouble(l) ?: notConst(node.position)
                                val rv = asSignedDouble(r) ?: notConst(node.position)
                                val res = when (node.operator) {
                                    "<" -> lv < rv; "<=" -> lv <= rv; ">" -> lv > rv; else -> lv >= rv
                                }
                                return ConstFoldedValue.ConstBoolean(res)
                            }
                            asSignedLong(l) != null && asSignedLong(r) != null -> asSignedLong(l)!!.compareTo(asSignedLong(r)!!)
                            else -> notConst(node.position)
                        }
                        ConstFoldedValue.ConstBoolean(when (node.operator) {
                            "<" -> cmp < 0; "<=" -> cmp <= 0; ">" -> cmp > 0; else -> cmp >= 0
                        })
                    }
                    "==", "!=" -> {
                        val eq = when {
                            l is ConstFoldedValue.ConstDouble || r is ConstFoldedValue.ConstDouble ||
                                l is ConstFoldedValue.ConstFloat || r is ConstFoldedValue.ConstFloat -> {
                                val lv: Double = asSignedDouble(l) ?: notConst(node.position)
                                val rv: Double = asSignedDouble(r) ?: notConst(node.position)
                                lv == rv
                            }
                            asSignedLong(l) != null && asSignedLong(r) != null -> asSignedLong(l) == asSignedLong(r)
                            asUnsignedULong(l) != null && asUnsignedULong(r) != null -> asUnsignedULong(l) == asUnsignedULong(r)
                            else -> l == r
                        }
                        ConstFoldedValue.ConstBoolean(if (node.operator == "==") eq else !eq)
                    }
                    else -> notConst(node.position)
                }
            }
            is InfixFunctionCallNode -> {
                if (node.call != null) notConst(node.position)
                val l = evaluateConstExpression(node.node1, null)
                val r = evaluateConstExpression(node.node2, null)
                when (node.functionName) {
                    "shl" -> when {
                        l is ConstFoldedValue.ConstInt && r is ConstFoldedValue.ConstInt -> ConstFoldedValue.ConstInt(l.value shl r.value)
                        l is ConstFoldedValue.ConstLong && r is ConstFoldedValue.ConstInt -> ConstFoldedValue.ConstLong(l.value shl r.value)
                        l is ConstFoldedValue.ConstUInt && r is ConstFoldedValue.ConstInt -> ConstFoldedValue.ConstUInt(l.value shl r.value)
                        l is ConstFoldedValue.ConstULong && r is ConstFoldedValue.ConstInt -> ConstFoldedValue.ConstULong(l.value shl r.value)
                        else -> notConst(node.position)
                    }
                    "shr" -> when {
                        l is ConstFoldedValue.ConstInt && r is ConstFoldedValue.ConstInt -> ConstFoldedValue.ConstInt(l.value shr r.value)
                        l is ConstFoldedValue.ConstLong && r is ConstFoldedValue.ConstInt -> ConstFoldedValue.ConstLong(l.value shr r.value)
                        l is ConstFoldedValue.ConstUInt && r is ConstFoldedValue.ConstInt -> ConstFoldedValue.ConstUInt(l.value shr r.value)
                        l is ConstFoldedValue.ConstULong && r is ConstFoldedValue.ConstInt -> ConstFoldedValue.ConstULong(l.value shr r.value)
                        else -> notConst(node.position)
                    }
                    "ushr" -> when {
                        l is ConstFoldedValue.ConstInt && r is ConstFoldedValue.ConstInt -> ConstFoldedValue.ConstInt(l.value ushr r.value)
                        l is ConstFoldedValue.ConstLong && r is ConstFoldedValue.ConstInt -> ConstFoldedValue.ConstLong(l.value ushr r.value)
                        else -> notConst(node.position)
                    }
                    "and" -> when {
                        l is ConstFoldedValue.ConstInt && r is ConstFoldedValue.ConstInt -> ConstFoldedValue.ConstInt(l.value and r.value)
                        l is ConstFoldedValue.ConstLong && r is ConstFoldedValue.ConstLong -> ConstFoldedValue.ConstLong(l.value and r.value)
                        l is ConstFoldedValue.ConstUByte && r is ConstFoldedValue.ConstUByte -> ConstFoldedValue.ConstUByte(l.value and r.value)
                        l is ConstFoldedValue.ConstUShort && r is ConstFoldedValue.ConstUShort -> ConstFoldedValue.ConstUShort(l.value and r.value)
                        l is ConstFoldedValue.ConstUInt && r is ConstFoldedValue.ConstUInt -> ConstFoldedValue.ConstUInt(l.value and r.value)
                        l is ConstFoldedValue.ConstULong && r is ConstFoldedValue.ConstULong -> ConstFoldedValue.ConstULong(l.value and r.value)
                        l is ConstFoldedValue.ConstBoolean && r is ConstFoldedValue.ConstBoolean -> ConstFoldedValue.ConstBoolean(l.value and r.value)
                        else -> notConst(node.position)
                    }
                    "or" -> when {
                        l is ConstFoldedValue.ConstInt && r is ConstFoldedValue.ConstInt -> ConstFoldedValue.ConstInt(l.value or r.value)
                        l is ConstFoldedValue.ConstLong && r is ConstFoldedValue.ConstLong -> ConstFoldedValue.ConstLong(l.value or r.value)
                        l is ConstFoldedValue.ConstUByte && r is ConstFoldedValue.ConstUByte -> ConstFoldedValue.ConstUByte(l.value or r.value)
                        l is ConstFoldedValue.ConstUShort && r is ConstFoldedValue.ConstUShort -> ConstFoldedValue.ConstUShort(l.value or r.value)
                        l is ConstFoldedValue.ConstUInt && r is ConstFoldedValue.ConstUInt -> ConstFoldedValue.ConstUInt(l.value or r.value)
                        l is ConstFoldedValue.ConstULong && r is ConstFoldedValue.ConstULong -> ConstFoldedValue.ConstULong(l.value or r.value)
                        l is ConstFoldedValue.ConstBoolean && r is ConstFoldedValue.ConstBoolean -> ConstFoldedValue.ConstBoolean(l.value or r.value)
                        else -> notConst(node.position)
                    }
                    "xor" -> when {
                        l is ConstFoldedValue.ConstInt && r is ConstFoldedValue.ConstInt -> ConstFoldedValue.ConstInt(l.value xor r.value)
                        l is ConstFoldedValue.ConstLong && r is ConstFoldedValue.ConstLong -> ConstFoldedValue.ConstLong(l.value xor r.value)
                        l is ConstFoldedValue.ConstUByte && r is ConstFoldedValue.ConstUByte -> ConstFoldedValue.ConstUByte(l.value xor r.value)
                        l is ConstFoldedValue.ConstUShort && r is ConstFoldedValue.ConstUShort -> ConstFoldedValue.ConstUShort(l.value xor r.value)
                        l is ConstFoldedValue.ConstUInt && r is ConstFoldedValue.ConstUInt -> ConstFoldedValue.ConstUInt(l.value xor r.value)
                        l is ConstFoldedValue.ConstULong && r is ConstFoldedValue.ConstULong -> ConstFoldedValue.ConstULong(l.value xor r.value)
                        l is ConstFoldedValue.ConstBoolean && r is ConstFoldedValue.ConstBoolean -> ConstFoldedValue.ConstBoolean(l.value xor r.value)
                        else -> notConst(node.position)
                    }
                    else -> notConst(node.position)
                }
            }
            is FunctionCallNode -> {
                val nav = node.function as? NavigationNode ?: notConst(node.position)
                if (nav.operator != ".") notConst(node.position)
                val recv = evaluateConstExpression(nav.subject, null)
                val m = nav.member.name
                if (node.arguments.isEmpty() && m == "inv") {
                    when (recv) {
                        is ConstFoldedValue.ConstInt -> ConstFoldedValue.ConstInt(recv.value.inv())
                        is ConstFoldedValue.ConstLong -> ConstFoldedValue.ConstLong(recv.value.inv())
                        is ConstFoldedValue.ConstUByte -> ConstFoldedValue.ConstUByte(recv.value.inv())
                        is ConstFoldedValue.ConstUShort -> ConstFoldedValue.ConstUShort(recv.value.inv())
                        is ConstFoldedValue.ConstUInt -> ConstFoldedValue.ConstUInt(recv.value.inv())
                        is ConstFoldedValue.ConstULong -> ConstFoldedValue.ConstULong(recv.value.inv())
                        else -> notConst(node.position)
                    }
                } else if (node.arguments.size == 1 && m in setOf("shl", "shr", "ushr", "and", "or", "xor")) {
                    evaluateConstExpression(
                        InfixFunctionCallNode(node.position, nav.subject, node.arguments[0].value, m),
                        null,
                    )
                } else {
                    notConst(node.position)
                }
            }
            else -> notConst(node.position)
        }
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
        "invoke",
        "inc",
        "dec",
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

    fun TypeNode.unboxClassTypeAsCompanion(): TypeNode {
        if (this !is ClassTypeNode) return this
        val cls = currentScope.findClass(this.clazz.name)?.first
        val compFqn = cls?.companionObject?.fullQualifiedName ?: "${this.clazz.name}.Companion"
        return TypeNode(position, compFqn, null, false)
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
            is TypeAliasDeclarationNode -> this.visit(modifier = modifier)
            is CallableReferenceNode -> {
                if (!modifier.isSkipGenerics) {
                    visitCallableReference(this, modifier)
                }
            }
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
            is SecondaryConstructorNode -> throw SemanticException(position, "Secondary constructor can only be declared inside a class")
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
        // Pre-register top-level typealiases so mutual typealias cycles are detected cleanly.
        nodes.filterIsInstance<TypeAliasDeclarationNode>().forEach { aliasNode ->
            val def = UserTypeAliasDefinition(
                name = aliasNode.name,
                fullQualifiedName = aliasNode.fullQualifiedName,
                typeParameters = aliasNode.typeParameters,
                targetType = aliasNode.targetType,
                declaringScope = currentScope,
                visibility = aliasNode.visibility,
                declaringModuleId = activeModuleId,
                declaringFile = activeFilePath,
            )
            currentScope.declareUserTypeAlias(aliasNode.position, def)
            preRegisteredTypeAliases += aliasNode
        }
        // Pre-index top-level sealed subclasses in script mode so `when` exhaustiveness sees subclasses declared later in the file.
        val topLevelClasses = nodes.flatMap { n ->
            when (n) {
                is ClassDeclarationNode -> listOf(n)
                is DeclarationsNode -> n.nodes.filterIsInstance<ClassDeclarationNode>()
                else -> emptyList()
            }
        }
        val sealedClassNames = topLevelClasses.filter { it.isSealed }.map { it.name }.toSet()
        pendingSealedParentNames += sealedClassNames
        for (cls in topLevelClasses) {
            cls.superInvocations?.forEach { inv ->
                val tn = when (inv) {
                    is FunctionCallNode -> inv.function as? TypeNode
                    is TypeNode -> inv
                    else -> null
                } ?: return@forEach
                if (tn.name in sealedClassNames) {
                    pendingSealedSubtypesByParent.getOrPut(tn.name) { mutableListOf() } += cls.name
                }
            }
        }
        nodes.forEach { it.visit(modifier = modifier) }
    }

    fun TypeAliasDeclarationNode.visit(modifier: Modifier = Modifier()) {
        if (currentScope.scopeLevel != 1 || currentScope.scopeType != ScopeType.Script || enclosingClassStack.isNotEmpty()) {
            throw SemanticException(position, "`typealias` is only allowed at top-level")
        }
        if (this !in preRegisteredTypeAliases && currentScope.findUserTypeAlias(fullQualifiedName, isThisScopeOnly = true) == null) {
            val def = UserTypeAliasDefinition(
                name = name,
                fullQualifiedName = fullQualifiedName,
                typeParameters = typeParameters,
                targetType = targetType,
                declaringScope = currentScope,
                visibility = visibility,
                declaringModuleId = activeModuleId,
                declaringFile = activeFilePath,
            )
            currentScope.declareUserTypeAlias(position, def)
        }
        val seenParams = mutableSetOf<String>()
        typeParameters.forEach { tp ->
            if (tp.variance != TypeVariance.INVARIANT) {
                throw SemanticException(tp.position, "Variance annotations (`in`/`out`) are not allowed on `typealias` type parameter `${tp.name}`")
            }
            if (tp.isReified) {
                throw SemanticException(tp.position, "`reified` modifier is only allowed on type parameters of `inline` functions")
            }
            if (!seenParams.add(tp.name)) {
                throw SemanticException(tp.position, "Duplicate type parameter `${tp.name}` in typealias `$name`")
            }
        }
        pushScope("typealias:$name", ScopeType.ExtraWrap)
        try {
            typeParameters.forEach { tp ->
                currentScope.declareTypeAlias(tp.position, tp.name, tp.typeUpperBound)
            }
            // Validate targetType expands cleanly (detects cycles, arity errors, unknown types, visibility).
            val expanded = currentScope.expandUserTypeAlias(
                targetType,
                seen = mutableSetOf(fullQualifiedName),
                protectedTypeParams = seenParams,
            )
            checkTypeNodeAliasVisibility(targetType)
            expanded.visit(modifier = modifier)
        } finally {
            popScope()
        }
    }

    fun TypeNode.visit(modifier: Modifier = Modifier()) {
        checkTypeNodeAliasVisibility(this)
        if (symbolRecorders.isNotEmpty()) {
            val symbols = symbolRecorders.last()
            fun recordTypeParams(t: TypeNode) {
                if (t is FunctionTypeNode) {
                    t.receiverType?.let { recordTypeParams(it) }
                    t.parameterTypes?.forEach { recordTypeParams(it) }
                    t.returnType?.let { recordTypeParams(it) }
                    return
                }
                val found = currentScope.findTypeAlias(t.name)
                if (found != null && isLocalAndNotCurrentScope(found.second.scopeLevel)) {
                    symbols.typeAlias += t.name
                }
                t.arguments?.forEach { recordTypeParams(it) }
            }
            recordTypeParams(this)
        }
        val resolved = toDataType()
        checkDataTypeVisibility(position, resolved)
        if (resolved is ObjectType) {
            recordNegativeLookup(LookupKind.CLASS, null, name, resolved.clazz.fullQualifiedName)
        } else {
            recordNegativeLookup(LookupKind.CLASS, null, name, resolved.name)
        }
    }

    fun UnaryOpNode.visit(modifier: Modifier = Modifier()) {
        val isIncDec = operator in setOf("pre++", "pre--", "post++", "post--")
        if (isIncDec) {
            when (val target = node) {
                is VariableReferenceNode -> {
                    target.visit(modifier = modifier)
                    checkPropertyWriteAccess(this, target.variableName)
                }
                is NavigationNode -> {
                    target.visit(modifier = modifier, isCheckWriteAccess = true)
                }
                is IndexOpNode -> {
                    target.visit(modifier = modifier, isWriteOnly = false)
                }
                else -> throw SemanticException(position, "Operator `$operator` requires a mutable variable, property, or indexed expression")
            }
        } else {
            node!!.visit(modifier = modifier)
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
        } else if (isIncDec) {
            val subjectDataType = node!!.type(ResolveTypeModifier(isSkipGenerics = true)).toDataType().unboxTypeParameterType().unboxRepeatedType(currentScope)
            val isBuiltinIncDec = subjectDataType.isNonNullNumberType() || subjectDataType.isNonNullUnsignedType() || subjectDataType.`is`(PrimitiveTypeName.Char, isNullable = false)
            if (!isBuiltinIncDec) {
                val opName = if (operator.endsWith("++")) "inc" else "dec"
                if (currentScope.findMatchingCallables(
                        currentSymbolTable = currentScope,
                        originalName = opName,
                        receiverType = subjectDataType,
                        arguments = emptyList(),
                        modifierFilter = SearchFunctionModifier.OperatorFunctionOnly,
                    ).isNotEmpty()
                ) {
                    call = FunctionCallNode(
                        function = NavigationNode(position, node!!, ".", ClassMemberReferenceNode(position, opName)),
                        arguments = emptyList(),
                        declaredTypeArguments = emptyList(),
                        position = position,
                        modifierFilter = SearchFunctionModifier.OperatorFunctionOnly,
                    ).also { it.visit(modifier = modifier) }
                    val incReturnType = call!!.type().toDataType()
                    if (!subjectDataType.isAssignableFrom(incReturnType)) {
                        throw TypeMismatchException(position, subjectDataType.descriptiveName, incReturnType.descriptiveName)
                    }
                } else {
                    throw SemanticException(position, "Operator `$operator` is not applicable to type `${subjectDataType.descriptiveName}`")
                }
            }
            if (node is IndexOpNode) {
                val targetIndex = node as IndexOpNode
                val writeValType = (call?.type() ?: targetIndex.type()).toDataType()
                indexAssignCall = FunctionCallNode(
                    function = NavigationNode(position, targetIndex.subject, ".", ClassMemberReferenceNode(position, "set")),
                    arguments = targetIndex.arguments.mapIndexed { idx, arg ->
                        FunctionCallArgumentNode(position = arg.position, index = idx, value = arg)
                    } + FunctionCallArgumentNode(
                        position = position,
                        index = targetIndex.arguments.size,
                        value = ValueNode(position, SemanticDummyRuntimeValue(writeValType)),
                    ),
                    declaredTypeArguments = emptyList(),
                    position = position,
                    modifierFilter = SearchFunctionModifier.OperatorFunctionOnly,
                ).also { it.visit(modifier = modifier) }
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

        fun visitSubject(isRead: Boolean, isWrite: Boolean, compoundWriteType: DataType? = null) {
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
                    } else if (isRead) {
                        subject.visit(modifier = modifier)
                    }
                }
                is IndexOpNode -> {
                    subject.visit(modifier = modifier, isWriteOnly = isWrite && operator == "=")
                    if (isWrite) {
                        val setValueArg = if (compoundWriteType != null) {
                            ValueNode(value.position, SemanticDummyRuntimeValue(compoundWriteType))
                        } else {
                            value
                        }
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
                                    value = setValueArg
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
        val subjectExpandedType = runCatching { currentScope.expandUserTypeAlias(subjectRawType) }.getOrDefault(subjectRawType)
        val subjectType = subjectRawType.toDataType()

        if (operator == "=" && subjectExpandedType is FunctionTypeNode && value is LambdaLiteralNode) {
            value.parameterTypesUpperBound = subjectExpandedType.parameterTypes
            value.returnTypeUpperBound = subjectExpandedType.returnType
            value.receiverType = subjectExpandedType.receiverType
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
            visitSubject(isRead = false, isWrite = true, compoundWriteType = subjectType)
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
                return // string (including String?) can concat anything
            }
            if ((operator == "+=" || operator == "-=") && subjectType.`is`(PrimitiveTypeName.Char, isNullable = false) && valueType.`is`(PrimitiveTypeName.Int, isNullable = false)) {
                return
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
        val isConst = PropertyModifier.const in declaredModifiers
        val isLateinit = PropertyModifier.lateinit in declaredModifiers
        val isTopLevel = isPredeclaredTopLevel || (!isClassProperty && currentScope.scopeLevel == 1 && currentScope.scopeType == ScopeType.Script && enclosingClassStack.isEmpty())

        if (isConst) {
            if (isMutable) {
                throw SemanticException(position, "`const` modifier is only allowed on `val` properties")
            }
            if (receiver != null) {
                throw SemanticException(position, "`const` property cannot be an extension property")
            }
            if (delegate != null) {
                throw SemanticException(position, "`const` property cannot have a delegate")
            }
            if (accessors != null) {
                throw SemanticException(position, "`const` property cannot have custom accessors")
            }
            if (initialValue == null) {
                throw SemanticException(position, "`const` property `$name` must be initialized")
            }
            if (isClassProperty) {
                val enc = enclosingClassStack.lastOrNull()
                if (enc == null || (!enc.isObject && !enc.isCompanionObject)) {
                    throw SemanticException(position, "`const val` is only allowed at top-level, inside an `object`, or inside a `companion object`")
                }
            } else if (!isTopLevel) {
                throw SemanticException(position, "`const val` is not allowed for local variables")
            }
        }

        if (isLateinit) {
            if (!isMutable) {
                throw SemanticException(position, "`lateinit` modifier is allowed only on mutable (`var`) properties")
            }
            if (isConst) {
                throw SemanticException(position, "`lateinit` cannot be combined with `const`")
            }
            if (receiver != null) {
                throw SemanticException(position, "`lateinit` is not allowed on extension properties")
            }
            if (initialValue != null) {
                throw SemanticException(position, "`lateinit` property `$name` cannot have an initializer")
            }
            if (delegate != null) {
                throw SemanticException(position, "`lateinit` property `$name` cannot have a delegate")
            }
            if (accessors != null) {
                throw SemanticException(position, "`lateinit` property `$name` cannot have custom accessors")
            }
            if (PropertyModifier.abstract in declaredModifiers || (isClassProperty && enclosingClassStack.lastOrNull()?.isInterface == true)) {
                throw SemanticException(position, "`lateinit` modifier is not allowed on abstract properties")
            }
            if (declaredType == null) {
                throw SemanticException(position, "`lateinit` property `$name` must specify an explicit type")
            }
            val dt = declaredType.toDataType()
            if (dt.isNullable) {
                throw SemanticException(position, "`lateinit` modifier is not allowed on properties of nullable types (`${dt.descriptiveName}`)")
            }
            if (dt is TypeParameterType && dt.upperBound.isNullable) {
                throw SemanticException(position, "`lateinit` modifier is not allowed on properties of type parameter `${dt.name}` with nullable upper bound")
            }
            if ((dt is PrimitiveType && dt.typeName != PrimitiveTypeName.String) || dt is UnitType || dt is NothingType) {
                throw SemanticException(position, "`lateinit` modifier is not allowed on properties of primitive type `${dt.descriptiveName}`")
            }
        }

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
        declaredType?.visit(modifier = modifier)
        val expandedDeclaredType = declaredType?.let { runCatching { currentScope.expandUserTypeAlias(it) }.getOrDefault(it) }
        if (isVisitInitialValue) {
            if (expandedDeclaredType is FunctionTypeNode && initialValue is LambdaLiteralNode) {
                initialValue.parameterTypesUpperBound = expandedDeclaredType.parameterTypes
                initialValue.returnTypeUpperBound = expandedDeclaredType.returnType
                initialValue.receiverType = expandedDeclaredType.receiverType
            }
            expect(initialValue, declaredType)
            initialValue?.visit(modifier = modifier)
            requireValue(initialValue)
        }
        if (!isPredeclaredTopLevel && currentScope.hasProperty(name = name, isThisScopeOnly = true)) {
            throw SemanticException(position, "`$name` is already declared")
        }
        if (!isClassProperty && !isTopLevel && accessors != null) {
            throw SemanticException(position, "Local variables cannot define custom accessors")
        }
        if (accessors != null && !isMutable && accessors.setter != null) {
            throw SemanticException(accessors.setter.position, "A `val` property cannot have a setter")
        }
        if (!isClassProperty && accessors != null && accessors.getter == null && initialValue == null) {
            throw SemanticException(position, "Top-level property `$name` with custom setter must have a getter or initializer")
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
            if (isConst) {
                if (subjectType !is PrimitiveType || subjectType.isNullable) {
                    throw SemanticException(position, "`const val` type must be a non-nullable primitive type or `String`, not `${subjectType.descriptiveName}`")
                }
                if (isVisitInitialValue) {
                    foldedConstValue = evaluateConstExpression(initialValue, subjectType)
                }
            }
        }

        val enclosingIsInterface = isClassProperty && enclosingClassStack.lastOrNull()?.isInterface == true
        if (isVisitInitialValue && accessors != null) {
            val shouldHaveBackingField = initialValue != null && !enclosingIsInterface && receiver == null
            hasBackingField = shouldHaveBackingField
            accessors.hasBackingField = shouldHaveBackingField
            if (shouldHaveBackingField) {
                val resolvedPropType = type
                accessors.resolvedType = resolvedPropType
                if (backingFieldTransformedName == null) {
                    backingFieldTransformedName = "field/${++variableDefIndex}"
                }
                val backingName = backingFieldTransformedName!!
                nonLocalReturnStack.addLast(NonLocalReturnFrame(null, null, allowed = false))
                try {
                accessors.getter?.let { getterFn ->
                    pushScope("<backing-field-get:$name>", ScopeType.ExtraWrap)
                    try {
                        currentScope.declareProperty(position, "field", resolvedPropType, isMutable = false)
                        currentScope.assign("field", SemanticDummyRuntimeValue(resolvedPropType.toDataType()))
                        currentScope.registerTransformedSymbol(position, IdentifierClassifier.Property, backingName, "field")
                        getterFn.visit(modifier = modifier)
                    } finally {
                        popScope()
                    }
                    val getterReturn = getterFn.returnType.toDataType()
                    val propDataType = resolvedPropType.toDataType()
                    if (!propDataType.isAssignableFrom(getterReturn) && propDataType != getterReturn) {
                        throw TypeMismatchException(getterFn.position, propDataType.descriptiveName, getterReturn.descriptiveName)
                    }
                }
                accessors.setter?.let { setterFn ->
                    setterFn.valueParameters.firstOrNull()?.let { param ->
                        if (param.declaredType == null) {
                            param.inferredType = resolvedPropType
                        } else {
                            val paramDt = param.declaredType.toDataType()
                            val propDt = resolvedPropType.toDataType()
                            if (paramDt != propDt) {
                                throw TypeMismatchException(param.position, propDt.descriptiveName, paramDt.descriptiveName)
                            }
                        }
                    }
                    pushScope("<backing-field-set:$name>", ScopeType.ExtraWrap)
                    try {
                        currentScope.declareProperty(position, "field", resolvedPropType, isMutable = true)
                        currentScope.assign("field", SemanticDummyRuntimeValue(resolvedPropType.toDataType()))
                        currentScope.registerTransformedSymbol(position, IdentifierClassifier.Property, backingName, "field")
                        setterFn.visit(modifier = modifier)
                    } finally {
                        popScope()
                    }
                }
                } finally {
                    nonLocalReturnStack.removeLast()
                }
            } else {
                val prevForbid = forbidBackingFieldPropertyName
                forbidBackingFieldPropertyName = name
                nonLocalReturnStack.addLast(NonLocalReturnFrame(null, null, allowed = false))
                try {
                    accessors.getter?.visit(modifier = modifier)
                    accessors.setter?.visit(modifier = modifier)
                } finally {
                    nonLocalReturnStack.removeLast()
                    forbidBackingFieldPropertyName = prevForbid
                }
                if (declaredType != null && accessors.getter != null) {
                    val getterReturn = accessors.getter.returnType.toDataType()
                    val propDataType = declaredType.toDataType()
                    if (!propDataType.isAssignableFrom(getterReturn) && propDataType != getterReturn) {
                        throw TypeMismatchException(accessors.getter.position, propDataType.descriptiveName, getterReturn.descriptiveName)
                    }
                }
            }
        }

        if (initialValue == null && declaredType == null) {
            // `val x get() = 3`: the getter, an expression, gives the type.
            inferredType = accessors?.getter?.inferredReturnType
                ?: accessors?.getter?.declaredReturnType
                ?: throw SemanticException(position, "Type cannot be inferred for property `$name`")
        }
        if (accessors != null && accessors.resolvedType == null) {
            accessors.resolvedType = type
        }
        if (!isPredeclaredTopLevel) {
            currentScope.declareProperty(position = position, name = name, type = type, isMutable = isMutable)
            if (initialValue != null) {
                currentScope.assign(name, SemanticDummyRuntimeValue(currentScope.getPropertyType(name).first.type))
            }
            transformedRefName = "$name/${++variableDefIndex}"
            currentScope.registerTransformedSymbol(position, IdentifierClassifier.Property, transformedRefName!!, name)
        } else {
            if (transformedRefName == null) {
                transformedRefName = "$name/${++variableDefIndex}"
            }
        }
        if (isConst && foldedConstValue != null && transformedRefName != null) {
            constValuesByRef[transformedRefName!!] = foldedConstValue!!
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
        val prevForbid = forbidBackingFieldPropertyName
        forbidBackingFieldPropertyName = name
        val getter = FunctionDeclarationNode(
            position = position,
            name = "get-$name",
            receiver = receiver,
            declaredReturnType = type,
            valueParameters = emptyList(),
            body = getterBody,
            typeParameters = typeParameters,
        )
        val setter: FunctionDeclarationNode?
        try {
            getter.visit(modifier = modifier)
            setter = accessors.setter?.let { written ->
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
        } finally {
            forbidBackingFieldPropertyName = prevForbid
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

    private fun visitCallableReference(reference: CallableReferenceNode, modifier: Modifier): LambdaLiteralNode {
        val lam = lambdaOf(reference)
        if (reference.expectedFunctionType != null) {
            expect(lam, reference.expectedFunctionType)
        }
        val capturedRef = reference.boundReceiverCapturedRef
        if (capturedRef != null) {
            val recvType = reference.boundReceiver!!.type()
            pushScope("<bound-ref>", ScopeType.ExtraWrap)
            try {
                currentScope.declareProperty(reference.position, capturedRef, recvType, isMutable = false)
                currentScope.assign(capturedRef, SemanticDummyRuntimeValue(recvType.toDataType()))
                currentScope.registerTransformedSymbol(reference.position, IdentifierClassifier.Property, capturedRef, capturedRef)
                lam.visit(modifier = modifier)
                lam.accessedRefs?.properties?.remove(capturedRef)
            } finally {
                popScope()
            }
        } else {
            lam.visit(modifier = modifier)
        }
        return lam
    }

    /**
     * A reference as the lambda Kotlin defines it:
     * - `::f` is `{ a, b -> f(a, b) }` (function or constructor `::MyClass`)
     * - `T::f` is `{ t, a -> t.f(a) }` and `T::p` is `{ t -> t.p }`
     * - `expr::f` is `{ a -> captured.f(a) }` and `expr::p` is `{ captured.p }` with `expr` evaluated once
     * Overloaded functions are disambiguated against [CallableReferenceNode.expectedFunctionType].
     */
    private fun lambdaOf(reference: CallableReferenceNode): LambdaLiteralNode = reference.lambda ?: with(reference) {
        // 1. Determine whether this reference is unbound (`Type::member`), bound (`expr::member`), or top-level (`::name`).
        var unboundReceiverType: TypeNode? = receiver
        var isBound = false
        var boundReceiverType: TypeNode? = null

        if (unboundReceiverType == null && boundReceiver != null) {
            val asTypeNode: TypeNode? = when {
                boundReceiver is VariableReferenceNode && !currentScope.hasProperty(boundReceiver.variableName) -> {
                    currentScope.findClass(boundReceiver.variableName)?.first?.let { clazz ->
                        checkClassVisibility(boundReceiver.position, clazz)
                        TypeNode(boundReceiver.position, clazz.fullQualifiedName, null, false)
                    } ?: currentScope.findUserTypeAlias(boundReceiver.variableName)?.first?.let { alias ->
                        checkUserTypeAliasVisibility(boundReceiver.position, alias)
                        if (alias.typeParameters.isNotEmpty()) {
                            throw SemanticException(boundReceiver.position, "Typealias `${alias.name}` requires ${alias.typeParameters.size} type argument(s)")
                        }
                        currentScope.expandUserTypeAlias(TypeNode(boundReceiver.position, alias.fullQualifiedName, null, false))
                    }
                }
                boundReceiver is NavigationNode -> {
                    val chain = extractDottedNavigationChain(boundReceiver)
                    if (chain != null && chain.size >= 2 && !isShadowedLocalOrSymbol(chain.first())) {
                        val pkgPrefix = chain.dropLast(1)
                        val member = chain.last()
                        val pkgClass = packageResolver?.takeIf { it.isPackagePrefix(pkgPrefix) }
                            ?.resolveQualifiedClass(pkgPrefix.joinToString("."), member, boundReceiver.position)
                        if (pkgClass != null && !pkgClass.isObject && !pkgClass.isCompanionObject) {
                            checkClassVisibility(boundReceiver.position, pkgClass)
                            TypeNode(boundReceiver.position, pkgClass.fullQualifiedName, null, false)
                        } else null
                    } else null
                }
                else -> null
            }
            if (asTypeNode != null) {
                unboundReceiverType = asTypeNode
                resolvedUnboundReceiver = asTypeNode
            } else {
                isBound = true
                boundReceiver.visit(modifier = Modifier())
                boundReceiverType = boundReceiver.type()
            }
        } else if (unboundReceiverType != null) {
            resolvedUnboundReceiver = unboundReceiverType
        }

        val effectiveReceiverType = unboundReceiverType ?: boundReceiverType

        // 2. Collect candidate callables (functions + optional constructor for `::ClassName`).
        data class CallableCandidate(
            val isConstructor: Boolean,
            val function: FunctionDeclarationNode? = null,
            val constructorClass: ClassDefinition? = null,
            val typeParameters: List<TypeParameterNode>,
            val valueParameters: List<FunctionValueParameterNode>,
            val returnType: TypeNode?,
        )

        val candidates = mutableListOf<CallableCandidate>()
        if (effectiveReceiverType == null) {
            currentScope.findFunctionsByOriginalName(name).map { it.first }.distinct().forEach { fn ->
                candidates += CallableCandidate(
                    isConstructor = false,
                    function = fn,
                    typeParameters = fn.typeParameters,
                    valueParameters = fn.valueParameters,
                    returnType = fn.declaredReturnType ?: fn.inferredReturnType,
                )
            }
            // Also check constructible class or typealias for `::MyClass` / `::MyAlias`
            val directClass = currentScope.findClass(name)?.first
            if (directClass != null) {
                if (directClass.isInstanceCreationByUserAllowed() && !directClass.isInterface && !directClass.isObject) {
                    checkClassVisibility(position, directClass)
                    val retType = TypeNode(
                        position,
                        directClass.fullQualifiedName,
                        directClass.typeParameters.map { TypeNode(it.position, it.name, null, false) }.emptyToNull(),
                        false,
                    )
                    if (directClass.primaryConstructor != null || directClass.secondaryConstructors.isEmpty()) {
                        candidates += CallableCandidate(
                            isConstructor = true,
                            constructorClass = directClass,
                            typeParameters = directClass.typeParameters,
                            valueParameters = directClass.primaryConstructor?.parameters?.map { it.parameter }.orEmpty(),
                            returnType = retType,
                        )
                    }
                    directClass.secondaryConstructors.forEach { sc ->
                        if (isMemberVisibleFromCurrentContext(sc.visibility, directClass, directClass)) {
                            candidates += CallableCandidate(
                                isConstructor = true,
                                constructorClass = directClass,
                                typeParameters = directClass.typeParameters,
                                valueParameters = sc.valueParameters,
                                returnType = retType,
                            )
                        }
                    }
                } else if (candidates.isEmpty()) {
                    throw SemanticException(position, "Cannot create constructor reference to `${directClass.fullQualifiedName}`")
                }
            } else {
                currentScope.findUserTypeAlias(name)?.first?.let { alias ->
                    checkUserTypeAliasVisibility(position, alias)
                    val expanded = currentScope.expandUserTypeAliasForConstructor(alias)
                    if (expanded != null && !expanded.second.isNullable && expanded.first.isInstanceCreationByUserAllowed() && !expanded.first.isInterface && !expanded.first.isObject) {
                        val (targetClass, targetType) = expanded
                        checkClassVisibility(position, targetClass)
                        val argMap = if (targetClass.typeParameters.isNotEmpty() && targetType.arguments != null && targetType.arguments.size == targetClass.typeParameters.size) {
                            targetClass.typeParameters.mapIndexed { i, tp -> tp.name to targetType.arguments[i] }.toMap()
                        } else emptyMap()
                        if (targetClass.primaryConstructor != null || targetClass.secondaryConstructors.isEmpty()) {
                            val substitutedParams = targetClass.primaryConstructor?.parameters?.map { cp ->
                                val origParam = cp.parameter
                                val subType = origParam.declaredType?.let { if (argMap.isNotEmpty()) it.resolveGenericParameterTypeArguments(argMap) else it }
                                origParam.copy(declaredType = subType)
                            }.orEmpty()
                            candidates += CallableCandidate(
                                isConstructor = true,
                                constructorClass = targetClass,
                                typeParameters = alias.typeParameters,
                                valueParameters = substitutedParams,
                                returnType = targetType,
                            )
                        }
                        targetClass.secondaryConstructors.forEach { sc ->
                            if (isMemberVisibleFromCurrentContext(sc.visibility, targetClass, targetClass)) {
                                val substitutedParams = sc.valueParameters.map { origParam ->
                                    val subType = origParam.declaredType?.let { if (argMap.isNotEmpty()) it.resolveGenericParameterTypeArguments(argMap) else it }
                                    origParam.copy(declaredType = subType)
                                }
                                candidates += CallableCandidate(
                                    isConstructor = true,
                                    constructorClass = targetClass,
                                    typeParameters = alias.typeParameters,
                                    valueParameters = substitutedParams,
                                    returnType = targetType,
                                )
                            }
                        }
                    } else if (candidates.isEmpty()) {
                        throw SemanticException(position, "Cannot create constructor reference to typealias `$name`")
                    }
                }
            }
        } else {
            val lookupRecv = effectiveReceiverType.unboxClassTypeAsCompanion()
            val funcs = runCatching {
                currentScope.findMemberAndExtensionFunctionsForCallableRef(lookupRecv, name)
            }.getOrDefault(emptyList())
            funcs.forEach { fn ->
                candidates += CallableCandidate(
                    isConstructor = false,
                    function = fn,
                    typeParameters = fn.typeParameters,
                    valueParameters = fn.valueParameters,
                    returnType = fn.declaredReturnType ?: fn.inferredReturnType,
                )
            }
        }

        // 3. Disambiguate overloads using expectedFunctionType when multiple candidates match.
        val chosen: CallableCandidate? = when {
            candidates.isEmpty() -> {
                if (effectiveReceiverType == null) {
                    throw SemanticException(position, "Function or class `$name` is not declared")
                }
                null // property reference: `Type::prop` or `expr::prop`
            }
            candidates.size == 1 -> candidates.single()
            else -> {
                val expected = expectedFunctionType
                if (expected == null || expected.parameterTypes == null) {
                    throw SemanticException(position, "Overload resolution ambiguity for `$name`: ${candidates.size} overloads exist; specify an expected function type")
                }
                val expectedArgNodes = if (unboundReceiverType != null && expected.receiverType == null) {
                    if (expected.parameterTypes.isEmpty()) {
                        throw SemanticException(position, "Expected function type `${expected.descriptiveName()}` must take receiver `${unboundReceiverType.descriptiveName()}` as first parameter")
                    }
                    expected.parameterTypes.drop(1)
                } else {
                    expected.parameterTypes
                }
                val expectedArgTypes = expectedArgNodes.map { it.toDataType() }
                val arityMatches = candidates.filter { it.valueParameters.size == expectedArgTypes.size }
                if (arityMatches.isEmpty()) {
                    throw SemanticException(position, "None of the ${candidates.size} overloads of `$name` matches expected function type `${expected.descriptiveName()}`")
                }
                fun candidateParamDataType(cand: CallableCandidate, index: Int): DataType? {
                    val tpNames = cand.typeParameters.map { it.name }.toSet()
                    val paramType = cand.valueParameters[index].declaredType ?: return null
                    fun TypeNode.hasTp(): Boolean = name in tpNames || arguments.orEmpty().any { it.hasTp() }
                    if (paramType.hasTp()) return null
                    return runCatching { paramType.toDataType() }.getOrNull()
                }
                val exactMatches = arityMatches.filter { cand ->
                    expectedArgTypes.indices.all { idx ->
                        val pType = candidateParamDataType(cand, idx)
                        pType == null || pType == expectedArgTypes[idx]
                    }
                }
                val assignableMatches = if (exactMatches.size == 1) exactMatches else {
                    val pool = exactMatches.ifEmpty { arityMatches }
                    pool.filter { cand ->
                        expectedArgTypes.indices.all { idx ->
                            val pType = candidateParamDataType(cand, idx)
                            pType == null || pType.isConvertibleFrom(expectedArgTypes[idx])
                        }
                    }
                }
                val finalMatches = if (assignableMatches.size <= 1 || expected.returnType == null) {
                    assignableMatches
                } else {
                    val expectedRet = runCatching { expected.returnType.toDataType() }.getOrNull()
                    if (expectedRet == null) assignableMatches else {
                        val retFiltered = assignableMatches.filter { cand ->
                            val candRet = cand.returnType?.let { runCatching { it.toDataType() }.getOrNull() }
                            candRet == null || expectedRet.isAssignableFrom(candRet)
                        }
                        retFiltered.ifEmpty { assignableMatches }
                    }
                }
                when (finalMatches.size) {
                    1 -> finalMatches.single()
                    0 -> throw SemanticException(position, "None of the ${candidates.size} overloads of `$name` matches expected function type `${expected.descriptiveName()}`")
                    else -> throw SemanticException(position, "Overload resolution ambiguity for `$name` with expected type `${expected.descriptiveName()}`")
                }
            }
        }

        // 4. Synthesize the backing LambdaLiteralNode.
        val typeParameters = chosen?.typeParameters.orEmpty().map { it.name }.toSet()
        fun TypeNode.namesTypeParameter(): Boolean = name in typeParameters || arguments.orEmpty().any { it.namesTypeParameter() }

        val subjectParam: FunctionValueParameterNode?
        val target: ASTNode
        if (isBound) {
            val capturedRef = boundReceiverCapturedRef ?: "boundRecv$${position.index}/${++variableDefIndex}".also {
                boundReceiverCapturedRef = it
            }
            subjectParam = null
            target = NavigationNode(position, VariableReferenceNode(position, capturedRef), ".", ClassMemberReferenceNode(position, name))
        } else if (unboundReceiverType != null) {
            subjectParam = FunctionValueParameterNode(position, "receiver$${position.index}", unboundReceiverType, null, emptySet())
            target = NavigationNode(position, VariableReferenceNode(position, subjectParam.name), ".", ClassMemberReferenceNode(position, name))
        } else {
            subjectParam = null
            target = VariableReferenceNode(position, name)
        }

        val expectedArgTypesForParams = expectedFunctionType?.parameterTypes?.let { pts ->
            if (unboundReceiverType != null && expectedFunctionType?.receiverType == null && pts.isNotEmpty()) {
                pts.drop(1)
            } else {
                pts
            }
        }
        val parameters = chosen?.valueParameters.orEmpty().mapIndexed { index, parameter ->
            FunctionValueParameterNode(
                position = position,
                name = "argument$${position.index}$$index",
                declaredType = parameter.declaredType?.takeUnless { it.namesTypeParameter() }
                    ?: expectedArgTypesForParams?.getOrNull(index),
                defaultValue = null,
                modifiers = emptySet(),
            )
        }
        val body = if (chosen == null) {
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
            declaredValueParameters = listOfNotNull(subjectParam) + parameters,
            body = BlockNode(listOf(body), position, ScopeType.FunctionBlock, FunctionBodyFormat.Lambda),
            label = null,
        ).also { lambda = it }
    }

    fun VariableReferenceNode.visit(modifier: Modifier = Modifier()) {
        if (variableName == "field" && forbidBackingFieldPropertyName != null && !currentScope.hasProperty("field", isThisScopeOnly = true)) {
            throw SemanticException(position, "Backing field is not available for property `$forbidBackingFieldPropertyName`")
        }
        if (variableName == "super" && superQualifier != null) {
            val enclosing = enclosingClassStack.lastOrNull()
                ?: throw SemanticException(position, "`super` can only be used inside a class or interface")
            superQualifier.visit(modifier = modifier)
            val qualDataType = superQualifier.toDataType()
            val qualClass = (qualDataType as? ObjectType)?.clazz
                ?: throw SemanticException(superQualifier.position, "`${superQualifier.descriptiveName()}` is not a supertype of `${enclosing.fullQualifiedName}`")
            val isDirectSuper = enclosing.superClass?.fullQualifiedName == qualClass.fullQualifiedName ||
                enclosing.superInterfaces.any { it.fullQualifiedName == qualClass.fullQualifiedName }
            if (!isDirectSuper) {
                throw SemanticException(superQualifier.position, "`${qualClass.fullQualifiedName}` is not a direct supertype of `${enclosing.fullQualifiedName}`")
            }
            val resolver = ClassMemberResolver.create(currentScope, enclosing, null)
            val resolvedArgs = if (qualClass.typeParameters.isNotEmpty()) {
                val map = resolver?.genericResolutionsByTypeName?.get(qualClass.fullQualifiedName)
                qualClass.typeParameters.map { tp -> map?.get(tp.name) ?: TypeNode(position, "Any", null, true) }
            } else null
            transformedRefName = "super"
            type = TypeNode(position, qualClass.fullQualifiedName, resolvedArgs, false)
            return
        }
        if (!currentScope.hasProperty(variableName)) {
            currentScope.findClass(variableName)?.let { (clazz, _) ->
                checkClassVisibility(position, clazz)
                recordNegativeLookup(LookupKind.CLASS, null, variableName, clazz.fullQualifiedName)
                return
            }
            currentScope.findUserTypeAlias(variableName)?.let { (alias, _) ->
                checkUserTypeAliasVisibility(position, alias)
                if (alias.typeParameters.isEmpty()) {
                    val expanded = currentScope.expandUserTypeAlias(TypeNode(position, alias.fullQualifiedName, null, false))
                    if (!expanded.isNullable) {
                        currentScope.findClass(expanded.transformedRefName ?: expanded.name)?.let { (clazz, _) ->
                            checkClassVisibility(position, clazz)
                            recordNegativeLookup(LookupKind.TYPEALIAS, null, variableName, alias.fullQualifiedName)
                            type = ClassTypeNode(TypeNode(position, clazz.fullQualifiedName, expanded.arguments, false))
                            return
                        }
                    }
                }
            }
        }
        val (l, transformedName) = checkPropertyReadAccessAndGetScopeLevelAndTransformedName(this, variableName)
        recordNegativeLookup(LookupKind.PROPERTY, null, variableName, transformedName)
        if (variableName != "this" && variableName != "super" && transformedRefName == null) {
            transformedRefName = transformedName
            currentScope.findPropertyOwner(transformedRefName!!)?.let {
                ownerRef = it
            }
            if (l <= 1 && ownerRef == null) {
                isGlobal = true
            }
            val ownerName = ownerRef?.ownerRefName
            val isCompanionSyntheticOwner = ownerName != null && (ownerName.startsWith("companion/") || ownerName.startsWith("companion-self/"))
            if (symbolRecorders.isNotEmpty() && isLocalAndNotCurrentScope(l) && !isCompanionSyntheticOwner) {
                val symbols = symbolRecorders.last()
                symbols.properties += ownerName ?: transformedRefName!!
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
                "inc", "dec" -> {
                    if (valueParameters.isNotEmpty()) {
                        throw SemanticException(position, "Operator function `$name` must have no parameters")
                    }
                    if (declaredReturnType != null && declaredReturnType == typeRegistry["Unit"]) {
                        throw SemanticException(position, "Operator function `$name` must return a non-Unit value")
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
        typeParameters.forEach { tp ->
            if (tp.variance != TypeVariance.INVARIANT) {
                throw SemanticException(tp.position, "Variance annotations (`in`/`out`) are not allowed on function type parameter `${tp.name}`")
            }
        }
        val isInlineFn = FunctionModifier.inline in modifiers
        if (!isInlineFn) {
            typeParameters.firstOrNull { it.isReified }?.let { tp ->
                throw SemanticException(tp.position, "Only type parameters of `inline` functions can be `reified`")
            }
            valueParameters.forEach { vp ->
                if (FunctionValueParameterModifier.crossinline in vp.modifiers) {
                    throw SemanticException(vp.position, "`crossinline` modifier is only allowed for parameters of `inline` functions")
                }
                if (FunctionValueParameterModifier.noinline in vp.modifiers) {
                    throw SemanticException(vp.position, "`noinline` modifier is only allowed for parameters of `inline` functions")
                }
            }
        } else {
            if (FunctionModifier.abstract in modifiers || body == null) {
                throw SemanticException(position, "`inline` modifier is not applicable to abstract functions")
            }
            if (FunctionModifier.open in modifiers || FunctionModifier.override in modifiers) {
                throw SemanticException(position, "`inline` modifier is not applicable to `open` or `override` functions")
            }
            valueParameters.forEach { vp ->
                val isCross = FunctionValueParameterModifier.crossinline in vp.modifiers
                val isNoInline = FunctionValueParameterModifier.noinline in vp.modifiers
                if (isCross && isNoInline) {
                    throw SemanticException(vp.position, "Parameter `${vp.name}` cannot be both `crossinline` and `noinline`")
                }
                val expanded = runCatching { currentScope.expandUserTypeAlias(vp.type) }.getOrDefault(vp.type)
                if (isCross || isNoInline) {
                    if (expanded !is FunctionTypeNode) {
                        throw SemanticException(vp.position, "Illegal usage of `${if (isCross) "crossinline" else "noinline"}` on non-function parameter `${vp.name}`")
                    }
                }
                if (expanded is FunctionTypeNode && expanded.isNullable && !isNoInline) {
                    throw SemanticException(vp.position, "Inline parameter `${vp.name}` cannot have nullable function type. Add `noinline` modifier to the parameter declaration")
                }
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
                val receiverNonNull = receiver!!
                val resolvedExtReceiver = runCatching { currentScope.expandUserTypeAlias(receiverNonNull) }.getOrDefault(receiverNonNull)
                // 1. setting `transformedRefName` must be before `this.copy()`.
                // 2. `transformedRefName` should be identical among these extension functions, because
                //    only one implementation would be registered in Interpreter.
                transformedRefName = "${resolvedExtReceiver.descriptiveName()}/$name/${++functionDefIndex}"
                previousScope.declareExtensionFunction(position, "${resolvedExtReceiver.name}/$name", this.copy(receiver = resolvedExtReceiver.copy(isNullable = false)).also { variantsOfThis += it })

                if (resolvedExtReceiver.isNullable) {
                    previousScope.declareExtensionFunction(position, "${resolvedExtReceiver.name}?/$name", this)
                }
            } else if (transformedRefName == null) {
                transformedRefName = "${receiver.descriptiveName()}/$name/${++functionDefIndex}"
            }
        }

        if (body != null) {
            val prevReified = activeReifiedTypeParams.toSet()
            if (isInlineFn) {
                typeParameters.filter { it.isReified }.forEach { activeReifiedTypeParams += it.name }
            }
            val fnRetDataType = declaredReturnType?.resolveGenericParameterType(typeParameters)?.toDataType()
            nonLocalReturnStack.addLast(NonLocalReturnFrame(transformedRefName, fnRetDataType, allowed = true))
            try {
                if (body.format == FunctionBodyFormat.Expression) {
                    expect(body.statements.singleOrNull(), declaredReturnType)
                }
                body.visit(modifier = modifier)
                if (body.format == FunctionBodyFormat.Expression) requireValue(body.statements.lastOrNull())
            } finally {
                nonLocalReturnStack.removeLast()
                activeReifiedTypeParams.clear()
                activeReifiedTypeParams.addAll(prevReified)
            }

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
            if (FunctionModifier.tailrec in modifiers) {
                checkTailrecFunction(this)
            }
            if (isInlineFn) {
                checkInlineParamNoEscape(this)
            }
        } else if (FunctionModifier.tailrec in modifiers) {
            throw SemanticException(position, "`tailrec` modifier is not applicable to abstract functions")
        }

        if (modifiers.contains(FunctionModifier.operator) && name in setOf("inc", "dec")) {
            if (returnType.resolveGenericParameterType(typeParameters).toDataType() is UnitType) {
                throw SemanticException(position, "Operator function `$name` must return a non-Unit value")
            }
        }

        while (additionalScopeCount-- > 0) {
            popScope()
        }

        evaluateAndRegisterReturnType(this)
    }

    private fun copyReceiverIntoCurrentScope(position: SourcePosition, receiver: TypeNode, typeParameters: List<TypeParameterNode>) {
        val expandedReceiver = runCatching { currentScope.expandUserTypeAlias(receiver) }.getOrDefault(receiver)
        val resolvedReceiver = expandedReceiver.resolveGenericParameterTypeToUpperBound(typeParameters, isResolveRootOnly = true)
        val typeNode = resolvedReceiver.let {
            currentScope.findTypeAlias(it.nameWithNullable)?.first?.toTypeNode() ?: it
        }.let { runCatching { currentScope.expandUserTypeAlias(it) }.getOrDefault(it) }
        currentScope.declareProperty(position = position, name = "this", type = expandedReceiver, isMutable = false)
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
            clazz.getAllMemberProperties().forEach {
                val accessor = clazz.findMemberPropertyCustomAccessor(it.key)
                if (accessor != null && accessor.getter == null && !accessor.hasBackingField) {
                    return@forEach
                }
                val visAndOwner = clazz.findMemberPropertyVisibility(it.key)
                if (visAndOwner != null && !isMemberVisibleFromCurrentContext(visAndOwner.first, visAndOwner.second, clazz)) {
                    return@forEach
                }
                val isPropMutable = if (accessor != null) {
                    it.value.isMutable && (accessor.setter != null || accessor.hasBackingField)
                } else {
                    it.value.isMutable
                }
                currentScope.declareProperty(
                    position = position,
                    name = it.key,
                    type = it.value.type.toTypeNode(),
                    isMutable = isPropMutable,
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

    /** Gives a generic call or callable reference written where a type is expected that type. */
    private fun expect(node: ASTNode?, type: TypeNode?) {
        if (type == null) return
        val expanded = runCatching { currentScope.expandUserTypeAlias(type) }.getOrDefault(type)
        if (node is FunctionCallNode && node.declaredTypeArguments.isEmpty() && !(expanded.name == "Unit" && !expanded.isNullable)) {
            node.expectedType = expanded
        } else if (node is CallableReferenceNode && expanded is FunctionTypeNode) {
            node.expectedFunctionType = expanded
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
        if (enforceFrontendBudget) frontendBudget?.chargeAnalysisWork(candidates.size.toLong(), position)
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
        if (value is CallableReferenceNode) {
            value.expectedFunctionType = FunctionTypeNode(
                position = declared.first().position,
                receiverType = declared.first().receiverType,
                parameterTypes = declared.first().parameterTypes,
                returnType = null,
                isNullable = false,
            )
        }
        val lambda = (value as? LambdaLiteralNode) ?: lambdaOf(value as CallableReferenceNode)
        lambda.parameterTypesUpperBound = declared.first().parameterTypes
        lambda.returnTypeUpperBound = null
        lambda.receiverType = declared.first().receiverType
        if (value is CallableReferenceNode) {
            visitCallableReference(value, modifier.copy(isSkipGenerics = false))
        } else {
            lambda.visit(modifier = modifier.copy(isSkipGenerics = false))
        }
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
        if (operatorInvokeCall != null) {
            operatorInvokeCall!!.visit(modifier = modifier)
            returnType = operatorInvokeCall!!.returnType
            functionRefName = operatorInvokeCall!!.functionRefName
            callableType = operatorInvokeCall!!.callableType
            isSpecialFunction = operatorInvokeCall!!.isSpecialFunction
            inferredTypeArguments = operatorInvokeCall!!.inferredTypeArguments
            resolvedOwnerTypeName = operatorInvokeCall!!.resolvedOwnerTypeName
            return
        }

        val implicitCalleeName = when (function) {
            is VariableReferenceNode -> function.variableName
            is NavigationNode -> function.member.name
            else -> null
        }
        if (implicitCalleeName != null) {
            arguments.forEach { arg ->
                val lam = arg.value as? LambdaLiteralNode
                if (lam != null && lam.label == null) {
                    lam.implicitLabel = implicitCalleeName
                }
            }
        }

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

        fun tryResolveOperatorInvoke(subjectExpr: ASTNode, alreadyVisited: Boolean): Boolean {
            if (modifierFilter != SearchFunctionModifier.NoRestriction) return false
            val subjDataType = runCatching {
                if (!alreadyVisited) {
                    subjectExpr.visit(modifier = modifier.copy(isSkipGenerics = false))
                }
                subjectExpr.type().unboxClassTypeAsCompanion().toDataType()
            }.getOrNull() ?: return false
            if (subjDataType is FunctionType || subjDataType is NothingType || subjDataType.name == "Null" || subjDataType.name == "Invalid") {
                return false
            }
            val invokeArgs = arguments.map {
                FunctionCallArgumentInfo(it.name, it.type(ResolveTypeModifier(isSkipGenerics = true)).toDataType(), isSpread = it.isSpread)
            }
            val invokeCandidates = try {
                currentScope.findMatchingCallables(
                    currentSymbolTable = currentScope,
                    originalName = "invoke",
                    receiverType = subjDataType,
                    arguments = invokeArgs,
                    modifierFilter = SearchFunctionModifier.OperatorFunctionOnly,
                )
            } catch (_: RuntimeException) {
                return false
            }
            if (invokeCandidates.isEmpty()) return false
            arguments.forEach { arg ->
                val lam = arg.value as? LambdaLiteralNode
                if (lam != null && lam.label == null) {
                    lam.implicitLabel = "invoke"
                }
            }
            popScope()
            val invokeCall = FunctionCallNode(
                function = NavigationNode(position, subjectExpr, ".", ClassMemberReferenceNode(position, "invoke")),
                arguments = arguments,
                declaredTypeArguments = declaredTypeArguments,
                position = position,
                modifierFilter = SearchFunctionModifier.OperatorFunctionOnly,
            ).also { it.expectedType = expectedType }
            invokeCall.visit(modifier = modifier)
            operatorInvokeCall = invokeCall
            returnType = invokeCall.returnType
            functionRefName = invokeCall.functionRefName
            callableType = invokeCall.callableType
            isSpecialFunction = invokeCall.isSpecialFunction
            inferredTypeArguments = invokeCall.inferredTypeArguments
            resolvedOwnerTypeName = invokeCall.resolvedOwnerTypeName
            evaluateAndRegisterReturnType(this)
            return true
        }

        class FunctionInfo(val valueParameters: List<Any>, val typeParameters: List<TypeParameterNode>, val receiverType: TypeNode?, val returnType: TypeNode)

        var extraTypeResolutions = emptyMap<String, TypeNode>()
        var resolvedAliasedTargetType: TypeNode? = null
        var matchedInlineFunction: FunctionDeclarationNode? = null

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
                    arguments = arguments.map { FunctionCallArgumentInfo(it.name, it.type(ResolveTypeModifier(isSkipGenerics = true)).toDataType(), isSpread = it.isSpread) },
                    modifierFilter = if (function is TypeNode) SearchFunctionModifier.ConstructorOnly else modifierFilter!!,
                ).also {
                    if (enforceFrontendBudget) frontendBudget?.chargeAnalysisWork(it.size.toLong() + 1L, position)
                }.let { byLambdaReturnType(it, modifier) { mutableMapOf() } }
                if (resolutions.isEmpty() && function is VariableReferenceNode) {
                    // Check `operator fun invoke` on a variable/property (or companion object if it's a class name)
                    if (currentScope.hasProperty(functionName) && tryResolveOperatorInvoke(function, alreadyVisited = false)) {
                        return
                    }
                    if (currentScope.hasProperty("this")) {
                        recordNegativeLookup(LookupKind.FUNCTION, null, functionName, null)
                        // An extension function of the implicit receiver, as `add(1)` in `buildList<Int> { add(1) }`: analysed
                        // as `this.add(1)`, and called so, as a member called without `this` is.
                        val member = ClassMemberReferenceNode(function.position, function.variableName)
                        val explicit = copy(function = NavigationNode(function.position, VariableReferenceNode(function.position, "this"), ".", member))
                        popScope()
                        explicit.visit(modifier, isSkipConstructionSecurityCheck, isSuperClassInvocation)
                        if (explicit.operatorInvokeCall != null) {
                            operatorInvokeCall = explicit.operatorInvokeCall
                        } else {
                            function.ownerRef = PropertyOwnerInfo("this")
                        }
                        returnType = explicit.returnType
                        functionRefName = explicit.functionRefName
                        callableType = explicit.callableType
                        targetScopeKind = explicit.targetScopeKind
                        isSpecialFunction = explicit.isSpecialFunction
                        inferredTypeArguments = explicit.inferredTypeArguments
                        resolvedOwnerTypeName = explicit.resolvedOwnerTypeName
                        evaluateAndRegisterReturnType(this)
                        return
                    }
                    if (currentScope.findClass(functionName) != null && tryResolveOperatorInvoke(function, alreadyVisited = false)) {
                        return
                    }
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
                targetScopeKind = when (resolution.scope.scopeLevel) {
                    0 -> FunctionCallNode.TargetScopeKind.BUILTIN
                    1 -> FunctionCallNode.TargetScopeKind.GLOBAL
                    else -> FunctionCallNode.TargetScopeKind.LOCAL
                }

                if (callableType == CallableType.Constructor) {
                    val clazz = resolution.definition as ClassDefinition
                    resolution.aliasedTypeAlias?.let { alias ->
                        checkUserTypeAliasVisibility(position, alias)
                    }
                    if (resolution.aliasedTargetType?.isNullable == true) {
                        throw SemanticException(position, "Cannot invoke constructor through nullable typealias `$functionName`")
                    }
                    resolvedAliasedTargetType = resolution.aliasedTargetType
                    checkClassVisibility(position, clazz)
                    if (resolution.isSamConversion) {
                        isSamConversion = true
                    } else if (resolution.secondaryConstructor != null) {
                        resolvedSecondaryConstructor = resolution.secondaryConstructor
                        if (resolution.secondaryConstructor.visibility != VisibilityModifier.PUBLIC) {
                            checkMemberVisibility(position, clazz.name, resolution.secondaryConstructor.visibility, clazz, clazz)
                        }
                        if (!isSkipConstructionSecurityCheck) {
                            if ((isSuperClassInvocation && !clazz.isInstanceCreationAllowed) || (!isSuperClassInvocation && !clazz.isInstanceCreationByUserAllowed())) {
                                throw SemanticException(
                                    position,
                                    "Instances of class ${clazz.fullQualifiedName} cannot be created directly via constructor"
                                )
                            }
                        }
                    } else if (!isSkipConstructionSecurityCheck) {
                        if ((isSuperClassInvocation && !clazz.isInstanceCreationAllowed) || (!isSuperClassInvocation && !clazz.isInstanceCreationByUserAllowed())) {
                            throw SemanticException(
                                position,
                                "Instances of class ${clazz.fullQualifiedName} cannot be created directly via constructor"
                            )
                        }
                    }
                } else {
                    val fnDef = resolution.definition as? FunctionDeclarationNode
                    if (fnDef is CustomFunctionDeclarationNode && XmmIntrinsics.isXmmIntrinsicId(fnDef.definition.contract?.id)) {
                        hasXmmIntrinsicCalls = true
                    }
                    if (fnDef != null && FunctionModifier.inline in fnDef.modifiers) {
                        matchedInlineFunction = fnDef
                    }
                    if (callableType == CallableType.ClassMemberFunction && fnDef != null) {
                        val ownerClass = resolution.owner?.removePrefix("this/")?.removePrefix("companion/")?.let { currentScope.findClass(it)?.first }
                            ?: enclosingClassStack.lastOrNull()
                        if (ownerClass != null) {
                            val declaringClass = ownerClass.findMemberFunctionDeclaringClass(resolution.transformedName)?.second ?: ownerClass
                            resolvedOwnerTypeName = declaringClass.fullQualifiedName
                            if (fnDef.visibility != VisibilityModifier.PUBLIC) {
                                checkMemberVisibility(position, fnDef.name, fnDef.visibility, declaringClass, ownerClass)
                            }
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
                        CallableType.Function -> {
                            if (resolution.owner == null) {
                                symbols.functions += resolution.transformedName
                            } else if (!resolution.owner.startsWith("companion/") && !resolution.owner.startsWith("companion-self/")) {
                                symbols.properties += resolution.owner
                            }
                        }

                        CallableType.Property -> {
                            if (resolution.owner == null) {
                                symbols.properties += resolution.transformedName
                            } else if (!resolution.owner.startsWith("companion/") && !resolution.owner.startsWith("companion-self/")) {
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
                            if (resolvedAliasedTargetType != null) {
                                resolvedAliasedTargetType!!
                            } else {
                                TypeNode(SourcePosition.NONE, it.name, resolution.typeParameters.map {
                                    TypeNode(SourcePosition.NONE, it.name, null, false)
                                }.emptyToNull(), false)
                            }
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
                    val argInfos = arguments.map { FunctionCallArgumentInfo(it.name, it.type(ResolveTypeModifier(isSkipGenerics = true)).toDataType(), isSpread = it.isSpread) }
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
                    targetScopeKind = when (resolution.scope.scopeLevel) {
                        0 -> FunctionCallNode.TargetScopeKind.BUILTIN
                        1 -> FunctionCallNode.TargetScopeKind.GLOBAL
                        else -> FunctionCallNode.TargetScopeKind.LOCAL
                    }
                    if (callableType == CallableType.Constructor) {
                        val clazz = resolution.definition as ClassDefinition
                        resolution.aliasedTypeAlias?.let { checkUserTypeAliasVisibility(position, it) }
                        if (resolution.aliasedTargetType?.isNullable == true) {
                            throw SemanticException(position, "Cannot invoke constructor through nullable typealias `$pkgPrefix.$targetName`")
                        }
                        resolvedAliasedTargetType = resolution.aliasedTargetType
                        checkClassVisibility(position, clazz)
                        if (resolution.isSamConversion) {
                            isSamConversion = true
                        } else {
                            if (resolution.secondaryConstructor != null) {
                                resolvedSecondaryConstructor = resolution.secondaryConstructor
                                if (resolution.secondaryConstructor.visibility != VisibilityModifier.PUBLIC) {
                                    checkMemberVisibility(position, clazz.name, resolution.secondaryConstructor.visibility, clazz, clazz)
                                }
                            }
                            if (!isSkipConstructionSecurityCheck && !clazz.isInstanceCreationByUserAllowed()) {
                                throw SemanticException(position, "Instances of class ${clazz.fullQualifiedName} cannot be created directly via constructor")
                            }
                        }
                    } else {
                        val fnDef = resolution.definition as? FunctionDeclarationNode
                        if (fnDef is CustomFunctionDeclarationNode && XmmIntrinsics.isXmmIntrinsicId(fnDef.definition.contract?.id)) {
                            hasXmmIntrinsicCalls = true
                        }
                        if (fnDef != null && FunctionModifier.inline in fnDef.modifiers) {
                            matchedInlineFunction = fnDef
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
                                if (resolvedAliasedTargetType != null) {
                                    resolvedAliasedTargetType!!
                                } else {
                                    TypeNode(SourcePosition.NONE, it.name, resolution.typeParameters.map {
                                        TypeNode(SourcePosition.NONE, it.name, null, false)
                                    }.emptyToNull(), false)
                                }
                            } else {
                                it
                            }
                        }
                    )
                } else {
                // Direct `.invoke(...)` / `?.invoke(...)` on a FunctionType value (e.g., `block.invoke()`, `b?.invoke()`)
                var directLambdaInvokeInfo: FunctionInfo? = null
                if (function.member.name == "invoke") {
                    val invokeNav = function
                    invokeNav.subject.visit(modifier = modifier)
                    val rawSubjType = invokeNav.subject.type()
                    val subjTypeNode = runCatching { currentScope.expandUserTypeAlias(rawSubjType) }.getOrDefault(rawSubjType)
                    if (subjTypeNode is FunctionTypeNode) {
                        if (subjTypeNode.isNullable && invokeNav.operator == ".") {
                            throw SemanticException(invokeNav.position, "Only safe (?.) or non-null asserted (!!.) calls are allowed on a nullable receiver of type ${subjTypeNode.descriptiveName()}")
                        }
                        invokeNav.member.visit(modifier = modifier)
                        invokeNav.memberType = NavigationNode.MemberType.Direct
                        invokeNav.type = subjTypeNode
                        callableType = CallableType.Property
                        val ret = subjTypeNode.returnType!!.let { r ->
                            if (invokeNav.operator == "?." && subjTypeNode.isNullable) r.copy(isNullable = true) else r
                        }
                        directLambdaInvokeInfo = FunctionInfo(
                            valueParameters = listOfNotNull(subjTypeNode.receiverType) + subjTypeNode.parameterTypes.orEmpty(),
                            typeParameters = emptyList(),
                            receiverType = null,
                            returnType = ret,
                        )
                    }
                }
                if (directLambdaInvokeInfo != null) {
                    directLambdaInvokeInfo
                } else {
                // `box.f(x)`, `f` a property holding a lambda or an object with `operator fun invoke`:
                val held = try {
                    /*val receiverType =*/ function.visit(modifier = modifier, IdentifierClassifier.Function)
                    null
                } catch (failure: SemanticException) {
                    heldLambdaType(function, modifier) ?: run {
                        val navNode = function as NavigationNode
                        navNode.type = null
                        navNode.memberType = null
                        if (tryResolveOperatorInvoke(navNode, alreadyVisited = false)) {
                            return
                        }
                        throw failure
                    }
                }
//                val lookupReceiverTypes = listOf(receiverType)
                val receiverType = function.subject.type().unboxClassTypeAsCompanion().toDataType()
                val receiverMayBeNull = receiverType.isNullable || (receiverType is TypeParameterType && receiverType.upperBound.isNullable)
                val lookupReceiverTypes = if (!receiverMayBeNull || function.operator == ".") {
                    listOf(receiverType)
                } else if (receiverType is TypeParameterType && !receiverType.isNullable) {
                    listOf(
                        receiverType.copy(upperBound = receiverType.upperBound.copyOf(isNullable = false)),
                        receiverType,
                    )
                } else { // operator == "?." && receiverType.isNullable
                    listOf(
                        function.subject.type().copy(isNullable = false).toDataType(),
                        function.subject.type().copy(isNullable = true).toDataType(),
                    )
                }

                // What the subject's type says the candidate's type parameters are, before its arguments are read.
                fun receiverTypeArgumentsOf(resolution: FindCallableResult, isThroughSuperTypes: Boolean = false): MutableMap<String, TypeNode> {
                    val subjectType = if (function.subject.type() is ClassTypeNode) {
                        receiverType
                    } else {
                        function.subject.type().toDataType()
                    } as? ObjectType ?: return mutableMapOf()
                    val methodTypeParamNames = resolution.typeParameters.map { it.name }.toSet()
                    val namedTypeArguments = subjectType.clazz.typeParameters.mapIndexedNotNull { index, it ->
                        if (it.name in methodTypeParamNames) null else it.name to subjectType.arguments[index].toTypeNode()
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
                        arguments = arguments.map { FunctionCallArgumentInfo(it.name, it.type(ResolveTypeModifier(isSkipGenerics = true)).toDataType(), isSpread = it.isSpread) },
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
                    if (resolution.definition is FunctionDeclarationNode && (FunctionModifier.abstract in resolution.definition.modifiers || resolution.definition.body == null)) {
                        throw SemanticException(function.member.position, "Cannot direct access abstract members")
                    }
                }

                functionRefName = resolution.transformedName
                callableType = resolution.type
                targetScopeKind = when (resolution.scope.scopeLevel) {
                    0 -> FunctionCallNode.TargetScopeKind.BUILTIN
                    1 -> FunctionCallNode.TargetScopeKind.GLOBAL
                    else -> FunctionCallNode.TargetScopeKind.LOCAL
                }
                isSpecialFunction = resolution.isSpecialFunction
                val navFnDef = resolution.definition as? FunctionDeclarationNode
                if (navFnDef != null && FunctionModifier.inline in navFnDef.modifiers) {
                    matchedInlineFunction = navFnDef
                }
                if (callableType == CallableType.ClassMemberFunction) {
                    val nonNullRecv = receiverType.copyOf(isNullable = false).resolveTypeParameterAsUpperBound()
                    val recvClass = currentScope.findClass(nonNullRecv.nameWithNullable)?.first
                    val declaringClass = recvClass?.findMemberFunctionDeclaringClass(resolution.transformedName)?.second ?: recvClass
                    resolvedOwnerTypeName = if (function.subject is VariableReferenceNode && function.subject.variableName == "super" && function.subject.superQualifier != null) {
                        recvClass?.fullQualifiedName ?: declaringClass?.fullQualifiedName
                    } else {
                        declaringClass?.fullQualifiedName ?: recvClass?.fullQualifiedName
                    }
                    if (navFnDef != null && navFnDef.visibility != VisibilityModifier.PUBLIC && declaringClass != null) {
                        checkMemberVisibility(function.member.position, navFnDef.name, navFnDef.visibility, declaringClass, recvClass)
                    }
                    if (navFnDef != null) {
                        checkUseSiteProjectionCall(position, nonNullRecv, navFnDef)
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
                    var r = if (receiverMayBeNull && function.operator == "?.") {
                        it.copy(isNullable = true)
                    } else {
                        it
                    }
                    val subjectType = if (function.subject.type() is ClassTypeNode) {
                        receiverType
                    } else {
                        function.subject.type().toDataType()
                    }
                    log.v { "functionRefName=$functionRefName; subjectType=${subjectType::class.simpleName} ${subjectType.descriptiveName}; receiverType = ${receiverType.descriptiveName}" }
                    if (subjectType is ObjectType) {
                        // use the subject value to resolve type parameters of the subject type
                        val namedTypeArguments = receiverTypeArgumentsOf(resolution)

                        if (namedTypeArguments.isNotEmpty()) {
                            extraTypeResolutions = namedTypeArguments
                            r = it.resolveGenericParameterTypeArguments(namedTypeArguments).let {
                                // TODO refactor this duplicate code
                                // to make sure the return type of this expression is nullable if it should
                                if (receiverMayBeNull && function.operator == "?.") {
                                    it.copy(isNullable = true)
                                } else {
                                    it
                                }
                            }
                        }
                        log.v { "functionRefName=$functionRefName; r=${r.descriptiveName()}" }
                        if (navFnDef != null) {
                            val shadowed = navFnDef.typeParameters.map { it.name }.toSet()
                            r = widenInProjectedType(subjectType, navFnDef.returnType, r, shadowed)
                        }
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
            }

            else -> { // including `{ ... }()`, `f!!()`, `getCallable()(x)`, etc.
                function.visit(modifier = modifier)
                val rawType = function.type()
                val type = runCatching { currentScope.expandUserTypeAlias(rawType) }.getOrDefault(rawType)
                if (type is FunctionTypeNode && !type.isNullable) { // function's return type is FunctionTypeNode
                    FunctionInfo(
                        valueParameters = type.parameterTypes!!,
                        typeParameters = emptyList(),
                        receiverType = null,
                        returnType = type.returnType!!
                    )
                } else if (tryResolveOperatorInvoke(function, alreadyVisited = true)) {
                    return
                } else {
                    throw SemanticException(position, "${rawType.descriptiveName()} is not callable")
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
                    if (t !is ObjectType) {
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
                        if (isSkipGenerics && argumentType.name == "Nothing") {
                            return
                        }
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
                    var argumentType = callArg.type(ResolveTypeModifier(isSkipGenerics = isSkipGenerics))
                    if (callArg.isSpread) {
                        val elemType = spreadElementType(argumentType.toDataType(), currentScope)
                            ?: throw SemanticException(callArg.position, "Spread operator `*` requires an array, not `${argumentType.descriptiveName()}`")
                        argumentType = elemType.toTypeNode()
                    }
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

                    var type = if (argumentType is ClassTypeNode) {
                        val baseClass = currentScope.findClass(argumentType.clazz.transformedRefName ?: argumentType.clazz.name)?.first
                        val compFqn = baseClass?.companionObject?.fullQualifiedName
                            ?: "${baseClass?.fullQualifiedName ?: argumentType.clazz.name}.Companion"
                        TypeNode(argumentType.position, compFqn, null, false).toDataType() as? ObjectType
                    } else {
                        argumentType.toDataType() as? ObjectType
                    }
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
            val refNode = callArgument.value as? CallableReferenceNode
            if (refNode != null && functionArgumentType is FunctionType) {
                refNode.expectedFunctionType = functionArgumentType.toTypeNode() as? FunctionTypeNode
            }
            val lambdaArgument = (callArgument.value as? LambdaLiteralNode) ?: refNode?.let { lambdaOf(it) }
            if (lambdaArgument != null && functionArgumentType is FunctionType) {
                if (lambdaArgument.valueParameters.size != functionArgumentType.arguments.size && !(lambdaArgument.valueParameters.isEmpty() && functionArgumentType.arguments.size == 1)) {
                    throw SemanticException(callArgument.position, lambdaTakes(lambdaArgument.valueParameters.size, functionArgumentType.arguments.size))
                }
                lambdaArgument.parameterTypesUpperBound = functionArgumentType.arguments.map {
                    it.toTypeNode()
                }
                lambdaArgument.returnTypeUpperBound = functionArgumentType.returnType.toTypeNode()
                lambdaArgument.receiverType = functionArgumentType.receiverType?.toTypeNode()
                if (matchedInlineFunction != null && callArgument.value is LambdaLiteralNode) {
                    val paramNode = functionArgumentAndReturnTypeDeclarations.valueParameters[callArgumentMappedIndexes[i]] as? FunctionValueParameterNode
                    if (paramNode != null &&
                        FunctionValueParameterModifier.noinline !in paramNode.modifiers &&
                        FunctionValueParameterModifier.crossinline !in paramNode.modifiers
                    ) {
                        callArgument.value.allowNonLocalReturn = true
                    }
                }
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

        // check for mismatch generic parameters and spread operator validity
        arguments.forEachIndexed { i, callArgument ->
            val mappedIdx = callArgumentMappedIndexes[i]
            val functionArgumentType = argumentInfos[mappedIdx].type
            if (callArgument.isSpread) {
                if (mappedIdx != varargIndex) {
                    throw SemanticException(callArgument.position, "Spread operator `*` can only be applied to a `vararg` parameter")
                }
                val actualSpreadType = callArgument.type().toDataType()
                val elemType = spreadElementType(actualSpreadType, currentScope)
                    ?: throw SemanticException(callArgument.position, "Spread operator `*` requires an array, not `${actualSpreadType.descriptiveName}`")
                if (!functionArgumentType.isConvertibleFrom(elemType)) {
                    throw SemanticException(callArgument.position, "Spread array element type `${elemType.descriptiveName}` cannot be mapped to type `${functionArgumentType.descriptiveName}`")
                }
            } else if (!functionArgumentType.isConvertibleFrom(callArgument.type().toDataType())) {
                throw SemanticException(callArgument.position, "Call argument's type ${callArgument.type().descriptiveName()} cannot be mapped to type ${argumentInfos[mappedIdx].type.descriptiveName}")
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
            if (resolvedAliasedTargetType != null) {
                val resolvedTarget = resolvedAliasedTargetType!!.resolveGenericParameterTypeArguments(typeArgumentByName)
                resolvedClassTypeArguments = resolvedTarget.arguments ?: emptyList()
                return@let resolvedTarget
            }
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
        val resolvedParamType = if (declaredType != null || inferredType != null) {
            runCatching { currentScope.expandUserTypeAlias(type) }.getOrDefault(type)
        } else null
        if (defaultValue is LambdaLiteralNode && resolvedParamType is FunctionTypeNode) {
            defaultValue.parameterTypesUpperBound = resolvedParamType.parameterTypes
            defaultValue.returnTypeUpperBound = resolvedParamType.returnType
            defaultValue.receiverType = resolvedParamType.receiverType
        }
        expect(defaultValue, resolvedParamType)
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
            val resolvedUpper = returnTypeUpperBound?.let { u -> runCatching { currentScope.expandUserTypeAlias(u) }.getOrDefault(u) }
            if (resolvedUpper is FunctionTypeNode && i == statements.lastIndex && it is LambdaLiteralNode) {
                it.parameterTypesUpperBound = resolvedUpper.parameterTypes
                it.returnTypeUpperBound = resolvedUpper.returnType
                it.receiverType = resolvedUpper.receiverType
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
        var isNonLocalToNamedFunction = false
        var matchedClosureFrame: ClosureReturnFrame? = null
        while (s.scopeType != ScopeType.Function || (s.scopeName == "func" && s.returnType == null)) {
            if (s.scopeType == ScopeType.Script || s.parentScope == null) {
                if (returnToLabel.isNotEmpty()) {
                    throw SemanticException(position, "Return label `$returnToLabel` not found")
                }
                throw SemanticException(position, "`return` statement should be within a function")
            }
            if (s.scopeType == ScopeType.Function && s.scopeName == "func" && s.returnType == null) {
                s = s.parentScope!!
                continue
            }
            if (s.scopeType == ScopeType.Closure) {
                if (returnToLabel.isEmpty()) {
                    val frame = nonLocalReturnStack.lastOrNull()
                    if (frame != null && frame.allowed && frame.returnAddress != null) {
                        isNonLocalToNamedFunction = true
                        this.returnToAddress = frame.returnAddress
                        // continue walking up past Closure scopes to the enclosing named Function scope
                    } else {
                        throw SemanticException(position, "Direct `return` statement cannot live inside a lambda")
                    }
                } else {
                    if (s.scopeName == "$returnToLabel@") {
                        matchedClosureFrame = closureReturnFrames.lastOrNull { it.scope === s }
                        break
                    }
                    val curClosure = closureReturnFrames.lastOrNull { it.scope === s }
                    if (curClosure != null && curClosure.allowCrossReturn) {
                        // Inner inline lambda: allow labeled return to propagate out to an enclosing labelled lambda
                        s = s.parentScope!!
                        continue
                    }
                    throw SemanticException(position, "Return label `$returnToLabel` does not match the enclosing lambda label")
                }
            }
            s = s.parentScope!!
        }
        if (returnToLabel.isNotEmpty() && s.scopeType != ScopeType.Closure) {
            throw SemanticException(position, "Return label `$returnToLabel` not found")
        }
        // TODO block return in lambda
        // s.scopeType == ScopeType.Function
        val declaredReturnType = if (isNonLocalToNamedFunction) {
            nonLocalReturnStack.lastOrNull()?.returnType ?: s.returnType
        } else {
            s.returnType
        }
        if (declaredReturnType is FunctionType && value is LambdaLiteralNode) {
            value.parameterTypesUpperBound = declaredReturnType.arguments.map { it.toTypeNode() }
            value.returnTypeUpperBound = declaredReturnType.returnType.toTypeNode()
            value.receiverType = declaredReturnType.receiverType?.toTypeNode()
        }
        expect(value, declaredReturnType?.toTypeNode())

        value?.visit(modifier = modifier)
        requireValue(value)
        val valueType = value?.type()?.toDataType() ?: UnitType()
        if (declaredReturnType != null && !declaredReturnType.isAssignableFrom(valueType)) {
            throw TypeMismatchException(value?.start() ?: position, declaredReturnType.descriptiveName, valueType.descriptiveName)
        }
        if (s.scopeType == ScopeType.Closure) {
            (matchedClosureFrame?.returnTypes ?: lambdaReturnTypesStack.lastOrNull())?.add(value?.type() ?: typeRegistry["Unit"]!!)
        }
    }

    fun checkBreakOrContinueScope(statement: ASTNode, targetLabel: String = "", keyword: String = "break") {
        var s: SymbolTable = currentScope
        if (targetLabel.isEmpty()) {
            while (!s.scopeType.isLoop()) {
                if (s.scopeType == ScopeType.Function && s.scopeName == "func" && s.returnType == null) {
                    s = s.parentScope!!
                    continue
                }
                if (s.scopeType in setOf(ScopeType.Script, ScopeType.Function, ScopeType.Closure) || s.parentScope == null) {
                    throw SemanticException(statement.position, "`$keyword` statement should be within a loop")
                }
                s = s.parentScope!!
            }
        } else {
            val expectedName = "$targetLabel@"
            while (true) {
                if (s.scopeType.isLoop() && s.scopeName == expectedName) {
                    return
                }
                if (s.scopeType == ScopeType.Function && s.scopeName == "func" && s.returnType == null) {
                    s = s.parentScope!!
                    continue
                }
                if (s.scopeType in setOf(ScopeType.Script, ScopeType.Function, ScopeType.Closure) || s.parentScope == null) {
                    throw SemanticException(statement.position, "Loop label `@$targetLabel` does not match any enclosing loop")
                }
                s = s.parentScope!!
            }
        }
    }

    fun BreakNode.visit(modifier: Modifier = Modifier()) {
        checkBreakOrContinueScope(this, returnToLabel, "break")
    }

    fun ContinueNode.visit(modifier: Modifier = Modifier()) {
        checkBreakOrContinueScope(this, returnToLabel, "continue")
    }

    fun IfNode.visit(modifier: Modifier = Modifier()) {
        condition.visit(modifier = modifier)
        val (whenTrue, whenFalse) = factsOf(condition)
        narrowed(whenTrue) { trueBlock?.visit(modifier = modifier) }
        narrowed(whenFalse) { falseBlock?.visit(modifier = modifier) }
    }

    fun WhileNode.visit(modifier: Modifier = Modifier()) {
        condition.visit(modifier = modifier)
        pushScope(
            scopeName = label?.label?.let { "$it@" } ?: "<while>",
            scopeType = ScopeType.While,
        )
        try {
            body?.visit(modifier = modifier)
        } finally {
            popScope()
        }
    }

    fun DoWhileNode.visit(modifier: Modifier = Modifier()) {
        pushScope(
            scopeName = label?.label?.let { "$it@" } ?: "<do-while>",
            scopeType = ScopeType.DoWhile,
        )
        try {
            body?.visit(modifier = modifier)
        } finally {
            popScope()
        }
        condition.visit(modifier = modifier)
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
                        val ref = VariableReferenceNode(member.position, memberName, transformedRefName = prop.transformedName, type = prop.typeNode).apply {
                            isGlobal = true
                        }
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

        // Explicit companion object access: `OuterClass.Companion` or `OuterClass.CustomName`
        val rawSubjectType = subject.type()
        val memberName = member.name
        if (rawSubjectType is ClassTypeNode && operator == ".") {
            val outerClass = currentScope.findClass(rawSubjectType.clazz.name)?.first
            if (outerClass != null) {
                val compDef = outerClass.companionObject
                    ?: currentScope.findClass("${outerClass.fullQualifiedName}.Companion")?.first
                val expectedCompName = outerClass.companionObjectName ?: "Companion"
                if (lookupType == IdentifierClassifier.Property && memberName == expectedCompName && compDef != null) {
                    if (isCheckWriteAccess) {
                        throw SemanticException(position, "Companion object `$memberName` cannot be reassigned")
                    }
                    if (compDef.visibility != VisibilityModifier.PUBLIC) {
                        checkMemberVisibility(member.position, memberName, compDef.visibility, outerClass, outerClass)
                    }
                    memberType = NavigationNode.MemberType.Companion
                    companionClassFqn = compDef.fullQualifiedName
                    type = TypeNode(position, compDef.fullQualifiedName, null, false)
                    return compDef.let { currentScope.assertToDataType(type!!) }
                }
            }
        }

        // find member
        val subjectType = rawSubjectType.unboxClassTypeAsCompanion().toDataType()
        log.v { "NavigationNode pos=${position} member=${member.name} subjectType = ${subjectType.descriptiveName} ${subjectType.nameWithNullable} ${subjectType.isNullable}" }
        val subjectMayBeNull = subjectType.isNullable ||
            (subjectType is TypeParameterType && subjectType.upperBound.isNullable)
        val subjectTypesToSearch = if (operator == "?." && subjectMayBeNull) {
            val nonNullSubject = when {
                subjectType.isNullable -> subjectType.copyOf(isNullable = false)
                subjectType is TypeParameterType -> subjectType.copy(upperBound = subjectType.upperBound.copyOf(isNullable = false))
                else -> subjectType
            }
            listOf(nonNullSubject, subjectType)
        } else {
            listOf(subjectType)
        }

        val isSuperAccess = subject is VariableReferenceNode && subject.variableName == "super"
        val outerClassForCompanionCheck = if (rawSubjectType is ClassTypeNode) {
            currentScope.findClass(rawSubjectType.clazz.name)?.first
        } else null

        for (subjectType in subjectTypesToSearch) {
            val clazz = subjectType.resolveTypeParameterAsUpperBound().nameWithNullable
                .let {
                    currentScope.findClass(it)
                        ?: throw RuntimeException("Cannot find class `$it`")
                }
                .first
            if (lookupType == IdentifierClassifier.Property) {
                clazz.findMemberPropertyWithoutAccessor(memberName)?.let { property ->
                    if (outerClassForCompanionCheck != null && clazz.visibility != VisibilityModifier.PUBLIC) {
                        checkMemberVisibility(member.position, memberName, clazz.visibility, outerClassForCompanionCheck, outerClassForCompanionCheck)
                    }
                    clazz.findMemberPropertyVisibility(memberName)?.let { (vis, declClass) ->
                        checkMemberVisibility(member.position, memberName, vis, declClass, clazz)
                    }
                    if (isSuperAccess && clazz.isAbstractProperty(memberName)) {
                        throw SemanticException(member.position, "Cannot direct access abstract property `$memberName`")
                    }
                    if (isCheckWriteAccess && !property.isMutable) {
                        throw SemanticException(position, "`$memberName` is a `val`, which cannot be reassigned: declare it with `var`")
                    }
                    if (isCheckWriteAccess && subjectType is ObjectType) {
                        val outParams = subjectType.clazz.typeParameters.mapIndexedNotNull { idx, tp ->
                            if (subjectType.argumentVariances.getOrNull(idx) == TypeVariance.OUT) tp.name else null
                        }.toSet()
                        val starParams = subjectType.clazz.typeParameters.mapIndexedNotNull { idx, tp ->
                            if (subjectType.arguments.getOrNull(idx) == StarType) tp.name else null
                        }.toSet()
                        val propTypeNode = property.type.toTypeNode()
                        if (outParams.isNotEmpty() && propTypeNode.mentionsTypeParameterInPosition(outParams, TypeVariance.IN, TypeVariance.INVARIANT)) {
                            throw SemanticException(position, "Type projection `out` prohibits assigning to property `$memberName`")
                        }
                        if (starParams.isNotEmpty() && propTypeNode.mentionsTypeParameterInPosition(starParams, TypeVariance.IN, TypeVariance.INVARIANT)) {
                            throw SemanticException(position, "Star projection `*` prohibits assigning to property `$memberName`")
                        }
                    }
                    memberType = NavigationNode.MemberType.Direct
                    recordNegativeLookup(LookupKind.PROPERTY, subjectType.descriptiveName, memberName, "${clazz.fullQualifiedName}.$memberName")
                    return subjectType
                }
                clazz.findMemberPropertyCustomAccessor(memberName)?.let { accessor ->
                    if (outerClassForCompanionCheck != null && clazz.visibility != VisibilityModifier.PUBLIC) {
                        checkMemberVisibility(member.position, memberName, clazz.visibility, outerClassForCompanionCheck, outerClassForCompanionCheck)
                    }
                    clazz.findMemberPropertyVisibility(memberName)?.let { (vis, declClass) ->
                        checkMemberVisibility(member.position, memberName, vis, declClass, clazz)
                    }
                    if (isSuperAccess && clazz.isAbstractProperty(memberName)) {
                        throw SemanticException(member.position, "Cannot direct access abstract property `$memberName`")
                    }
                    val propType = clazz.findMemberPropertyType(memberName)
                    if (isCheckWriteAccess) {
                        if (propType?.isMutable == false) {
                            throw SemanticException(position, "`$memberName` is a `val`, which cannot be reassigned: declare it with `var`")
                        }
                        if (accessor.setter == null && !accessor.hasBackingField) {
                            throw SemanticException(position, "Setter for `$memberName` is not declared")
                        }
                        if (subjectType is ObjectType) {
                            val outParams = subjectType.clazz.typeParameters.mapIndexedNotNull { idx, tp ->
                                if (subjectType.argumentVariances.getOrNull(idx) == TypeVariance.OUT) tp.name else null
                            }.toSet()
                            val starParams = subjectType.clazz.typeParameters.mapIndexedNotNull { idx, tp ->
                                if (subjectType.arguments.getOrNull(idx) == StarType) tp.name else null
                            }.toSet()
                            val propRaw = propType?.type?.toTypeNode()
                            if (outParams.isNotEmpty() && propRaw != null && propRaw.mentionsTypeParameterInPosition(outParams, TypeVariance.IN, TypeVariance.INVARIANT)) {
                                throw SemanticException(position, "Type projection `out` prohibits assigning to property `$memberName`")
                            }
                            if (starParams.isNotEmpty() && propRaw != null && propRaw.mentionsTypeParameterInPosition(starParams, TypeVariance.IN, TypeVariance.INVARIANT)) {
                                throw SemanticException(position, "Star projection `*` prohibits assigning to property `$memberName`")
                            }
                        }
                    } else if (accessor.getter == null && !accessor.hasBackingField) {
                        throw SemanticException(position, "Getter for `$memberName` is not declared")
                    }
                    memberType = NavigationNode.MemberType.Direct
                    recordNegativeLookup(LookupKind.PROPERTY, subjectType.descriptiveName, memberName, "${clazz.fullQualifiedName}.$memberName")
                    return subjectType
                }
                val enumOwnerName = clazz.enclosingClassFqn ?: clazz.fullQualifiedName.takeIf { it.endsWith(".Companion") }?.removeSuffix(".Companion")
                if (enumOwnerName != null && !subjectType.isNullable) {
                    val originalClass = currentScope.findClass(enumOwnerName)?.first
                        ?: throw RuntimeException("Cannot find class $enumOwnerName")

                    if (ClassModifier.enum in originalClass.modifiers && originalClass.enumValues.containsKey(memberName)) {
                        memberType = NavigationNode.MemberType.Enum
                        return subjectType
                    }
                }
                val resolvedSubjectType = subjectType.toTypeNode()
                currentScope.findExtensionPropertyByDeclarationIncludingSuperClasses(resolvedSubjectType, memberName)
                    ?.let {
                        if (outerClassForCompanionCheck != null && clazz.visibility != VisibilityModifier.PUBLIC) {
                            checkMemberVisibility(member.position, memberName, clazz.visibility, outerClassForCompanionCheck, outerClassForCompanionCheck)
                        }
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
                    if (outerClassForCompanionCheck != null && clazz.visibility != VisibilityModifier.PUBLIC) {
                        checkMemberVisibility(member.position, memberName, clazz.visibility, outerClassForCompanionCheck, outerClassForCompanionCheck)
                    }
                    memberType = NavigationNode.MemberType.Direct
                    return subjectType
                }
                if (currentScope.findExtensionFunctionsIncludingSuperClasses(subjectType, memberName).isNotEmpty()) {
                    if (outerClassForCompanionCheck != null && clazz.visibility != VisibilityModifier.PUBLIC) {
                        checkMemberVisibility(member.position, memberName, clazz.visibility, outerClassForCompanionCheck, outerClassForCompanionCheck)
                    }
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
        val given = arguments.map { FunctionCallArgumentInfo(it.name, it.type(ResolveTypeModifier(isSkipGenerics = true)).toDataType(), isSpread = it.isSpread) }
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
            arguments.forEachIndexed { i, arg ->
                if (arg.isSpread) {
                    if (mapped[i] != varargIndex) {
                        return SemanticException(arg.position, "Spread operator `*` can only be applied to a `vararg` parameter")
                    }
                    if (spreadElementType(given[i].type, currentScope) == null) {
                        return SemanticException(arg.position, "Spread operator `*` requires an array, not `${given[i].type.descriptiveName}`")
                    }
                }
            }
            val isComplete = (varargIndex >= 0 || arguments.size <= parameters.size) && mapped.none { it < 0 } &&
                parameters.indices.all { p -> p == varargIndex || parameters[p].defaultValue != null || p in mapped }
            // The one argument the function does not take, where its type is known without the call's type arguments.
            val amiss = if (!isComplete) emptyList() else arguments.indices.filter { i ->
                val expected = runCatching { currentScope.typeNodeToDataType(parameters[mapped[i]].type) }.getOrNull()
                val actualType = if (given[i].isSpread) spreadElementType(given[i].type, currentScope) ?: given[i].type else given[i].type
                expected != null && actualType !is FunctionType && !expected.isConvertibleFrom(actualType)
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
            (argument.name?.let { "$it = " } ?: "") + (if (argument.isSpread) "*" else "") + if (argument.type is FunctionType) "{ ... }" else argument.type.descriptiveName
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

    fun ClassDeclarationNode.visit(
        modifier: Modifier = Modifier(),
        isEnclosingCompanion: Boolean = false,
        enclosingClassFqnForCompanion: String? = null,
        companionSimpleName: String? = null,
    ) {
        if (isCompanionObject && !isEnclosingCompanion) {
            throw SemanticException(position, "`companion object` is only allowed inside a class or interface")
        }
        typeParameters.firstOrNull { it.isReified }?.let { tp ->
            throw SemanticException(tp.position, "`reified` modifier is only allowed on type parameters of `inline` functions")
        }

        val fullQualifiedClassName = fullQualifiedName
        val effectiveSimpleName = companionSimpleName ?: name
        val classType = TypeNode(
            position = position,
            name = fullQualifiedClassName,
            arguments = typeParameters.map { TypeNode(it.position, it.name, null, false) }.emptyToNull(),
            isNullable = false,
        )

        val declarationScope = currentScope

        val companionDecls = declarations.filter { it is ClassDeclarationNode && it.isCompanionObject }.map { it as ClassDeclarationNode }
        if (companionDecls.size > 1) {
            throw SemanticException(companionDecls[1].position, "Only one companion object is allowed per class")
        }
        if (isObject && companionDecls.isNotEmpty()) {
            throw SemanticException(companionDecls.first().position, "`companion object` is not allowed inside an `object`")
        }
        val explicitCompanion = companionDecls.singleOrNull()
        val nonCompanionDeclarations = declarations.filter { !(it is ClassDeclarationNode && it.isCompanionObject) }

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
        if (isValue) {
            if (isInterface) {
                throw SemanticException(position, "`value` modifier is not applicable to interfaces")
            }
            if (isObject || isCompanionObject) {
                throw SemanticException(position, "`value` modifier is not applicable to objects")
            }
            if (isData || isSealed || ClassModifier.open in modifiers || ClassModifier.abstract in modifiers || ClassModifier.enum in modifiers) {
                throw SemanticException(position, "`value class` cannot be combined with `open`, `abstract`, `enum`, `data`, or `sealed`")
            }
            val ctorParams = primaryConstructor?.parameters.orEmpty()
            if (ctorParams.size != 1 || !ctorParams[0].isProperty || ctorParams[0].isMutable) {
                throw SemanticException(position, "`value class` `$name` must have a primary constructor with exactly one `val` property")
            }
            if (FunctionValueParameterModifier.vararg in ctorParams[0].parameter.modifiers) {
                throw SemanticException(ctorParams[0].position, "`value class` `$name` primary constructor parameter cannot be `vararg`")
            }
        }
        primaryConstructor?.parameters?.firstOrNull { FunctionValueParameterModifier.vararg in it.parameter.modifiers }?.let { vp ->
            throw SemanticException(vp.position, "`vararg` in class primary constructor is not supported")
        }
        if (isFunInterface && !isInterface) {
            throw SemanticException(position, "`fun` modifier is only allowed on interfaces")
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
            name = "$effectiveSimpleName?",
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
            isSealed = isSealed,
            isObject = isObject,
            isCompanionObject = isCompanionObject,
            isValue = isValue,
            isFunInterface = isFunInterface,
        ).also { it.attachToSemanticAnalyzer(this@SemanticAnalyzer) }
        if (allowReplacePredeclaredClass) {
            declarationScope.putClassAlias(nullableClassDef.fullQualifiedName, nullableClassDef)
        } else {
            declarationScope.declareClass(position, nullableClassDef)
        }

        // Implicit empty companion object when no explicit `companion object` is declared (not for companion objects themselves)
        var implicitCompanionClassDef: ClassDefinition? = null
        if (!isEnclosingCompanion && explicitCompanion == null) {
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
                isObject = true,
                isCompanionObject = true,
            ).also {
                it.enclosingClassFqn = fullQualifiedClassName
                it.attachToSemanticAnalyzer(this@SemanticAnalyzer)
            }
            if (allowReplacePredeclaredClass) {
                declarationScope.putClassAlias(companionClassDef.fullQualifiedName, companionClassDef)
            } else {
                declarationScope.declareClass(position, companionClassDef)
            }
            implicitCompanionClassDef = companionClassDef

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
        }

        nonLocalReturnStack.addLast(NonLocalReturnFrame(null, null, allowed = false))
        try {
        pushScope(effectiveSimpleName, ScopeType.Class)
        // copy this class's type parameter to superclass scope, so that
        // generic types in superclass can be resolved when it returns to this class.
        // declared type parameters here will be overwritten in this class's scope
        typeParameters.forEach {
            currentScope.declareTypeAlias(it.position, it.name, it.typeUpperBound)
        }

        val hasSecondaryConstructors = nonCompanionDeclarations.any { it is SecondaryConstructorNode }
        var delegatedSuperClass: ClassDefinition? = null
        var delegatedSuperTypeNode: TypeNode? = null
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
            superClassInvocation = superClassInvocations?.firstOrNull()
            val rawTypeNodes = superInvocations?.filterIsInstance<TypeNode>() ?: emptyList()
            if (primaryConstructor == null && superClassInvocation == null && hasSecondaryConstructors) {
                val remainingInterfaces = mutableListOf<TypeNode>()
                for (tn in rawTypeNodes) {
                    val expanded = runCatching { currentScope.expandUserTypeAlias(tn) }.getOrDefault(tn)
                    val lookupName = expanded.transformedRefName ?: expanded.name
                    val resolvedCls = (declarationScope.findClass(lookupName) ?: currentScope.findClass(lookupName))?.first
                    if (resolvedCls != null && !resolvedCls.isInterface) {
                        if (delegatedSuperClass != null) {
                            throw SemanticException(tn.position, "A class can only inherit at most one other class")
                        }
                        checkTypeNodeAliasVisibility(tn)
                        if (expanded.isNullable) {
                            throw SemanticException(tn.position, "Super class `${tn.name}` cannot be nullable")
                        }
                        if (tn.transformedRefName == null) {
                            tn.transformedRefName = resolvedCls.fullQualifiedName
                        }
                        checkClassVisibility(tn.position, resolvedCls)
                        delegatedSuperClass = resolvedCls
                        delegatedSuperTypeNode = expanded
                    } else {
                        remainingInterfaces += tn
                    }
                }
                interfaceInvocations = remainingInterfaces
            } else {
                interfaceInvocations = rawTypeNodes
            }
        }

        pushScope(effectiveSimpleName, ScopeType.Class)
        val superClassScope = currentScope
        val superClass = delegatedSuperClass ?: (superClassInvocation?.function as? TypeNode)
            ?.let { typeNode ->
                checkTypeNodeAliasVisibility(typeNode)
                val expanded = currentScope.expandUserTypeAlias(typeNode)
                if (expanded.isNullable) {
                    throw SemanticException(typeNode.position, "Super class `${typeNode.name}` cannot be nullable")
                }
                val lookupName = expanded.transformedRefName ?: expanded.name
                val resolved = declarationScope.findClass(lookupName)
                    ?: currentScope.findClass(lookupName)
                    ?: throw SemanticException(typeNode.position, "Super class `${typeNode.name}` not found")
                if (typeNode.transformedRefName == null) {
                    typeNode.transformedRefName = resolved.first.fullQualifiedName
                }
                checkClassVisibility(typeNode.position, resolved.first)
                resolved
            }
            ?.first
            ?.also { if (it.isInterface) throw SemanticException(superClassInvocation!!.position, "Interface cannot be constructed") }
        if (superClass != null && isValue) {
            throw SemanticException((superClassInvocation ?: delegatedSuperTypeNode)!!.position, "`value class` `$name` cannot extend a superclass")
        }
        if (superClass != null && ClassModifier.open !in superClass.modifiers) {
            throw SemanticException((superClassInvocation ?: delegatedSuperTypeNode)!!.position, "A class can only extend from an open class")
        }
        val resolvedInterfaceInvocations = mutableListOf<TypeNode>()
        val superInterfaces = interfaceInvocations.map { rawTypeNode ->
            checkTypeNodeAliasVisibility(rawTypeNode)
            val expanded = currentScope.expandUserTypeAlias(rawTypeNode)
            if (expanded.isNullable) {
                throw SemanticException(rawTypeNode.position, "Super interface `${rawTypeNode.name}` cannot be nullable")
            }
            val lookupName = expanded.transformedRefName ?: expanded.name
            val clazz = currentScope.findClass(lookupName)?.first
                ?: throw SemanticException(rawTypeNode.position, "Interface ${rawTypeNode.name} cannot be found")
            val stamped = if (expanded === rawTypeNode) {
                if (rawTypeNode.transformedRefName == null && clazz.fullQualifiedName != rawTypeNode.name) {
                    rawTypeNode.transformedRefName = clazz.fullQualifiedName
                }
                rawTypeNode
            } else {
                TypeNode(expanded.position, expanded.name, expanded.arguments, expanded.isNullable, clazz.fullQualifiedName)
            }
            resolvedInterfaceInvocations += stamped
            checkClassVisibility(rawTypeNode.position, clazz)
            if (!clazz.isInterface) {
                throw SemanticException(rawTypeNode.position, "${rawTypeNode.name} is not an interface")
            }
            clazz
        }
        val allSuperProperties = buildMap {
            superClass?.getAllMemberProperties()?.let { putAll(it) }
            superInterfaces.forEach { iface ->
                iface.getAllMemberProperties().forEach { (k, v) ->
                    if (k !in this) this[k] = v
                }
            }
        }

        fun checkForOverriddenProperties(property: PropertyDeclarationNode) {
            val superProp = allSuperProperties[property.name]
            if (superProp != null) {
                if (PropertyModifier.override !in property.modifiers) {
                    throw SemanticException(property.position, "A property cannot override anything without the `override` modifier")
                }
                val superDecls = buildList {
                    superClass?.findDeclarations { _, it -> it is PropertyDeclarationNode && it.name == property.name }?.let { addAll(it) }
                    superInterfaces.forEach { iface ->
                        addAll(iface.findDeclarations { _, it -> it is PropertyDeclarationNode && it.name == property.name })
                    }
                }
                if (superDecls.any { decl ->
                    val propDecl = decl as PropertyDeclarationNode
                    PropertyModifier.open !in propDecl.modifiers && !propDecl.isAbstractInterfaceProperty
                }) {
                    throw SemanticException(property.position, "A property can only override another property marked as `open`")
                }
                val anySuperMutable = (listOfNotNull(superClass) + superInterfaces).any { sup ->
                    sup.getAllMemberProperties()[property.name]?.isMutable == true
                }
                if (anySuperMutable && !property.isMutable) {
                    throw SemanticException(property.position, "`val` property `${property.name}` cannot override `var` property")
                }
            } else {
                if (PropertyModifier.override in property.modifiers) {
                    throw SemanticException(property.position, "Property `${property.name}` overrides nothing")
                }
            }
        }

        pushScope(effectiveSimpleName, ScopeType.Class)
        run {
            var numExtraSuperScopes = 0

            typeParameters.forEach {
                currentScope.declareTypeAlias(it.position, it.name, it.typeUpperBound)
            }
            primaryConstructor?.visit(modifier = modifier)
            superClassInvocation?.visit(modifier = modifier, isSuperClassInvocation = true)

            val currentClassScope = currentScope

            if (superClassInvocation != null || delegatedSuperClass != null || superInterfaces.isNotEmpty()) {
                popScope()

                if (superClassInvocation != null || delegatedSuperClass != null) {
                    val superTypeArgs = superClassInvocation?.type()?.arguments ?: delegatedSuperTypeNode?.arguments ?: emptyList()
                    val superClassMemberResolver = ClassMemberResolver.create(superClassScope, superClass!!, superTypeArgs)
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
                }

                if (superInterfaces.isNotEmpty()) {
                    val allIfaces = mutableListOf<ClassDefinition>()
                    val seenIface = mutableSetOf<String>()
                    fun collectIfacesBaseFirst(iface: ClassDefinition) {
                        if (!seenIface.add(iface.fullQualifiedName)) return
                        iface.superInterfaces.forEach { collectIfacesBaseFirst(it) }
                        allIfaces += iface
                    }
                    superClass?.getAllSuperInterfaces()?.forEach { collectIfacesBaseFirst(it) }
                    superInterfaces.forEach { collectIfacesBaseFirst(it) }

                    val tempDef = ClassDefinition(
                        currentScope = superClassScope,
                        name = effectiveSimpleName,
                        fullQualifiedName = fullQualifiedClassName,
                        isInterface = isInterface,
                        modifiers = modifiers,
                        typeParameters = typeParameters,
                        isInstanceCreationAllowed = false,
                        primaryConstructor = null,
                        rawMemberProperties = emptyList(),
                        memberFunctions = emptyList(),
                        orderedInitializersAndPropertyDeclarations = emptyList(),
                        declarations = emptyList(),
                        superClassInvocation = superClassInvocation,
                        superClass = superClass,
                        superInterfaceTypes = resolvedInterfaceInvocations,
                        superInterfaces = superInterfaces,
                    ).also { it.superClassInvocation = superClassInvocation }
                    val ifaceResolver = ClassMemberResolver.create(superClassScope, tempDef, null)
                    for (iface in allIfaces) {
                        val ifaceScope = iface.currentScope ?: continue
                        val resolutions = ifaceResolver?.genericResolutionsByTypeName?.get(iface.fullQualifiedName) ?: emptyMap()
                        pushScope(iface.fullQualifiedName, ScopeType.Class)
                        ++numExtraSuperScopes
                        val hiddenProps = (iface.getDeclaredPropertiesInThisClass().keys.filter { propName ->
                            val vis = iface.findMemberPropertyVisibility(propName, inThisClassOnly = true)?.first ?: VisibilityModifier.PUBLIC
                            vis == VisibilityModifier.PRIVATE ||
                                (vis == VisibilityModifier.INTERNAL && activeModuleId != null && iface.declaringModuleId != null && activeModuleId != iface.declaringModuleId)
                        } + setOf("this", "this/${iface.fullQualifiedName}", "super")).toSet()
                        val hiddenFuncs = iface.getMemberFunctionsDeclaredInThisClass().values.mapNotNullTo(mutableSetOf()) { fn ->
                            val hidden = fn.visibility == VisibilityModifier.PRIVATE ||
                                (fn.visibility == VisibilityModifier.INTERNAL && activeModuleId != null && iface.declaringModuleId != null && activeModuleId != iface.declaringModuleId)
                            if (hidden) fn.transformedRefName else null
                        }
                        currentScope.mergeDeclarationsFrom(
                            position = position,
                            other = ifaceScope,
                            typeAliasResolution = resolutions,
                            hiddenPropertyNames = hiddenProps,
                            hiddenFunctionTransformedNames = hiddenFuncs,
                        )
                    }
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
                            if (FunctionModifier.abstract in it.declaredModifiers) {
                                throw SemanticException(it.position, "Abstract function `${it.name}` cannot have a body")
                            }
                            it.inferredModifiers += FunctionModifier.open
                        } else {
                            it.inferredModifiers += FunctionModifier.abstract
                            it.inferredModifiers += FunctionModifier.open
                        }
                        is PropertyDeclarationNode -> {
                            if (it.initialValue != null) {
                                throw SemanticException(it.position, "Property initializers are not allowed in interfaces")
                            }
                            if (it.delegate != null) {
                                throw SemanticException(it.position, "Delegated properties are not allowed in interfaces")
                            }
                            if (PropertyModifier.const in it.declaredModifiers) {
                                throw SemanticException(it.position, "`const val` is not allowed in interfaces")
                            }
                            if (PropertyModifier.lateinit in it.declaredModifiers) {
                                throw SemanticException(it.position, "`lateinit` is not allowed in interfaces")
                            }
                            it.inferredModifiers += PropertyModifier.open
                            if (it.accessors == null) {
                                it.inferredModifiers += PropertyModifier.abstract
                                it.isAbstractInterfaceProperty = true
                            } else {
                                if (PropertyModifier.abstract in it.declaredModifiers) {
                                    throw SemanticException(it.position, "Abstract property `${it.name}` cannot have custom accessors")
                                }
                                if (!it.isMutable && it.accessors.setter != null) {
                                    throw SemanticException(it.accessors.setter.position, "A `val` property cannot have a setter")
                                }
                                if (it.accessors.getter == null) {
                                    throw SemanticException(it.position, "Interface property `${it.name}` with custom accessors must have a getter")
                                }
                                if (it.isMutable && it.accessors.setter == null) {
                                    throw SemanticException(it.position, "Mutable interface property `${it.name}` with custom getter must also have a setter")
                                }
                            }
                        }
                        is ClassDeclarationNode -> {
                            if (!it.isCompanionObject) {
                                throw SemanticException(it.position, "Nested classes or interfaces inside interfaces are not supported")
                            }
                        }
                        else -> throw SemanticException(it.position, "Unsupported declaration inside interface")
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
                name = effectiveSimpleName,
                fullQualifiedName = fullQualifiedClassName,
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
                memberFunctions = nonCompanionDeclarations
                    .filterIsInstance<FunctionDeclarationNode>() + if (isEnclosingCompanion && enclosingClassFqnForCompanion != null) {
                    val encCls = declarationScope.findClass(enclosingClassFqnForCompanion)?.first
                    if (encCls != null && ClassModifier.enum in encCls.modifiers) {
                        listOf(CustomFunctionDeclarationNode(CustomFunctionDefinition(
                            position = position,
                            receiverType = fullQualifiedClassName,
                            functionName = "valueOf",
                            returnType = enclosingClassFqnForCompanion,
                            parameterTypes = listOf(CustomFunctionParameter("value", "String")),
                            executable = { _, _, _, _ -> throw NotImplementedError() }
                        )))
                    } else emptyList()
                } else emptyList(),
                orderedInitializersAndPropertyDeclarations = nonCompanionDeclarations
                    .filter { it is ClassInstanceInitializerNode || it is PropertyDeclarationNode },
                declarations = nonCompanionDeclarations,
                superClassInvocation = superClassInvocation,
                superClass = superClass,
                superInterfaceTypes = resolvedInterfaceInvocations,
                superInterfaces = superInterfaces,
                visibility = visibility,
                declaringModuleId = activeModuleId,
                declaringFile = activeFilePath,
                isSealed = isSealed,
                isObject = isObject,
                isCompanionObject = isCompanionObject,
                isValue = isValue,
                isFunInterface = isFunInterface,
            )
            classDefinition.enclosingClassFqn = enclosingClassFqnForCompanion
            classDefinition.delegatedSuperTypeNode = delegatedSuperTypeNode
            if (implicitCompanionClassDef != null) {
                classDefinition.companionObject = implicitCompanionClassDef
                classDefinition.companionObjectName = "Companion"
            }
            if (allowReplacePredeclaredClass) {
                declarationScope.putClassAlias(classDefinition.fullQualifiedName, classDefinition)
            } else {
                declarationScope.declareClass(position, classDefinition)
            }
            classDefinition.attachToSemanticAnalyzer(this@SemanticAnalyzer)
            if (superClass != null && superClass.isSealed) {
                if (superClass.directSealedSubtypes.none { it.fullQualifiedName == classDefinition.fullQualifiedName }) {
                    superClass.directSealedSubtypes += classDefinition
                }
            }
            superInterfaces.forEach { iface ->
                if (iface.isSealed && iface.directSealedSubtypes.none { it.fullQualifiedName == classDefinition.fullQualifiedName }) {
                    iface.directSealedSubtypes += classDefinition
                }
            }
            onClassFinalized?.invoke(this, classDefinition)
            enclosingClassStack.addLast(classDefinition)
            try {

            // enum entries registered before companion object so companion can reference enum entries
            if (ClassModifier.enum in modifiers && enumEntries.isNotEmpty()) {
                classDefinition.enumEntryNames = enumEntries.map { it.name }
                classDefinition.enumValues = enumEntries.associate {
                    it.name to ClassInstance(currentScope, classDefinition.fullQualifiedName, classDefinition, emptyList())
                }
            }

            // Analyze explicit `companion object` and expose its members to enclosing class scope
            if (explicitCompanion != null) {
                val compFqn = "$fullQualifiedClassName.${explicitCompanion.name}"
                explicitCompanion.fullQualifiedName = compFqn
                classDefinition.companionObjectName = explicitCompanion.name
                temporarilySwitchToScopeAndRun(declarationScope) {
                    explicitCompanion.visit(
                        modifier = modifier,
                        isEnclosingCompanion = true,
                        enclosingClassFqnForCompanion = fullQualifiedClassName,
                        companionSimpleName = "$name.${explicitCompanion.name}",
                    )
                }
                val compDef = declarationScope.findClass(compFqn)!!.first
                classDefinition.companionObject = compDef
                if (ClassModifier.enum in modifiers) {
                    ExtensionProperty(
                        declaredName = "entries",
                        receiver = compFqn,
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
                // Inject companion members into a scope directly below `currentClassScope` so enclosing class members shadow them
                popScope() // pop currentClassScope
                pushScope("companion:$compFqn", ScopeType.Class)
                ++numExtraSuperScopes
                val declaredCompProps = mutableSetOf<String>()
                compDef.getAllMemberProperties().forEach { (propName, propType) ->
                    val accessor = compDef.findMemberPropertyCustomAccessor(propName)
                    val isPropMutable = if (accessor != null) {
                        propType.isMutable && (accessor.setter != null || accessor.hasBackingField)
                    } else {
                        propType.isMutable
                    }
                    val transformedName = compDef.findMemberPropertyTransformedName(propName) ?: return@forEach
                    currentScope.declareProperty(position, propName, propType.type.toTypeNode(), isPropMutable)
                    currentScope.assign(propName, SemanticDummyRuntimeValue(propType.type))
                    currentScope.registerTransformedSymbol(position, IdentifierClassifier.Property, transformedName, propName)
                    currentScope.declarePropertyOwner(transformedName, "companion/$compFqn")
                    declaredCompProps += propName
                }
                compDef.getAllMemberFunctions().forEach { (fnName, fnNode) ->
                    currentScope.declareFunction(position, fnName, fnNode)
                    currentScope.declareFunctionOwner(fnName, fnNode, "companion/$compFqn")
                }
                if (explicitCompanion.name !in declaredCompProps) {
                    val compTypeNode = TypeNode(explicitCompanion.position, compFqn, null, false)
                    val selfRef = "companion-self/$compFqn"
                    currentScope.declareProperty(explicitCompanion.position, explicitCompanion.name, compTypeNode, isMutable = false)
                    currentScope.assign(explicitCompanion.name, SemanticDummyRuntimeValue(currentScope.assertToDataType(compTypeNode)))
                    currentScope.registerTransformedSymbol(explicitCompanion.position, IdentifierClassifier.Property, selfRef, explicitCompanion.name)
                    currentScope.declarePropertyOwner(selfRef, selfRef)
                }
                pushScope(currentClassScope)
            }

            // define an empty class for ClassMemberResolver's use to resolve functions from superclasses and
            // interfaces, not to resolve members from current class
            val emptyClassDefinition = classDefinition.copyAsEmptyClass()
            val classMemberResolver = ClassMemberResolver.create(currentScope, emptyClassDefinition, null)

            // typeParameters.map { it.typeUpperBound ?: TypeNode("Any", null, true) }.emptyToNull()
            val pseudoTypeArguments = typeParameters.map { TypeNode(it.position, it.name, null, false) }.emptyToNull()
            val thisTypeNode = TypeNode(SourcePosition.NONE, fullQualifiedClassName, pseudoTypeArguments, false)
            currentScope.declareProperty(position, "this", thisTypeNode, false)
//            currentScope.registerTransformedSymbol(position, IdentifierClassifier.Property, "this", "this")
            currentScope.declareProperty(position, "this/${fullQualifiedClassName}", thisTypeNode, false)
            currentScope.registerTransformedSymbol(position, IdentifierClassifier.Property, "this/${fullQualifiedClassName}", "this")

            val superTypeForScope = classDefinition.superClassInvocation?.type() ?: delegatedSuperTypeNode
            superTypeForScope?.let { st ->
                currentScope.declareProperty(position, "super", st, false)
                currentScope.registerTransformedSymbol(position, IdentifierClassifier.Property, "super", "super")
            }

            primaryConstructor?.parameters
                ?.filter { it.isProperty }
                ?.map { it.parameter }
                ?.forEach { currentScope.declarePropertyOwner(it.transformedRefName!!, "this/$fullQualifiedClassName") }
            nonCompanionDeclarations.filterIsInstance<TypeAliasDeclarationNode>().firstOrNull()?.let { ta ->
                throw SemanticException(ta.position, "Nested `typealias` inside a class or interface is not supported")
            }
            nonCompanionDeclarations.filter { it is ClassInstanceInitializerNode || it is PropertyDeclarationNode }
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
                        if (PropertyModifier.const in it.declaredModifiers && it.foldedConstValue != null) {
                            constValuesByRef[it.transformedRefName!!] = it.foldedConstValue!!
                            constValuesByMember[fullQualifiedClassName to it.name] = it.foldedConstValue!!
                        }
                    }
                }

            nonCompanionDeclarations.filterIsInstance<FunctionDeclarationNode>()
                .forEach {
                    currentScope.declareFunctionOwner(it.name, it, "this/$fullQualifiedClassName")
                }

            nonCompanionDeclarations.filterIsInstance<FunctionDeclarationNode>()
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

            if (isValue) {
                nonCompanionDeclarations.filterIsInstance<PropertyDeclarationNode>().forEach { prop ->
                    if (prop.hasBackingField || prop.initialValue != null || prop.delegate != null || PropertyModifier.lateinit in prop.declaredModifiers || prop.accessors == null) {
                        throw SemanticException(prop.position, "`value class` `$name` cannot have properties with backing fields (`${prop.name}`)")
                    }
                }
            }

            // Secondary constructors
            val secondaryCtors = nonCompanionDeclarations.filterIsInstance<SecondaryConstructorNode>()
            if (secondaryCtors.isNotEmpty()) {
                if (isInterface) {
                    throw SemanticException(secondaryCtors.first().position, "Interfaces cannot have constructors")
                }
                if (isObject || isCompanionObject) {
                    throw SemanticException(secondaryCtors.first().position, "Objects cannot have constructors")
                }
                fun withSecondaryCtorNoInstanceScope(scopeName: String, block: () -> Unit) {
                    temporarilySwitchToScopeAndRun(declarationScope) {
                        pushScope(scopeName, ScopeType.ExtraWrap)
                        try {
                            typeParameters.forEach { tp ->
                                currentScope.declareTypeAlias(tp.position, tp.name, tp.typeUpperBound)
                            }
                            val compDef = classDefinition.companionObject
                            if (compDef != null && explicitCompanion != null) {
                                val compFqn = compDef.fullQualifiedName
                                compDef.getAllMemberProperties().forEach { (propName, propType) ->
                                    val accessor = compDef.findMemberPropertyCustomAccessor(propName)
                                    val isPropMutable = if (accessor != null) propType.isMutable && (accessor.setter != null || accessor.hasBackingField) else propType.isMutable
                                    val transformedName = compDef.findMemberPropertyTransformedName(propName) ?: return@forEach
                                    currentScope.declareProperty(position, propName, propType.type.toTypeNode(), isPropMutable)
                                    currentScope.assign(propName, SemanticDummyRuntimeValue(propType.type))
                                    currentScope.registerTransformedSymbol(position, IdentifierClassifier.Property, transformedName, propName)
                                    currentScope.declarePropertyOwner(transformedName, "companion/$compFqn")
                                }
                                compDef.getAllMemberFunctions().forEach { (fnName, fnNode) ->
                                    currentScope.declareFunction(position, fnName, fnNode)
                                    currentScope.declareFunctionOwner(fnName, fnNode, "companion/$compFqn")
                                }
                            }
                            block()
                        } finally {
                            popScope()
                        }
                    }
                }
                fun bindVisitedSecondaryCtorParams(params: List<FunctionValueParameterNode>) {
                    params.forEach { vp ->
                        currentScope.declareProperty(vp.position, vp.name, vp.type, false)
                        currentScope.assign(vp.name, SemanticDummyRuntimeValue(vp.type.toDataType()))
                        currentScope.registerTransformedSymbol(vp.position, IdentifierClassifier.Property, vp.transformedRefName!!, vp.name)
                    }
                }
                secondaryCtors.forEachIndexed { idx, sc ->
                    sc.transformedRefName = "$fullQualifiedClassName#ctor$idx"
                    withSecondaryCtorNoInstanceScope("secondary-ctor-params-$idx") {
                        pushScope("secondary-ctor-params-inner-$idx", ScopeType.FunctionParameters)
                        try {
                            sc.valueParameters.forEach { vp -> vp.visit(modifier = modifier, functionDeclarationNode = null) }
                        } finally {
                            popScope()
                        }
                    }
                    classDefinition.secondaryConstructors += sc
                }
                secondaryCtors.forEachIndexed { idx, sc ->
                    if (primaryConstructor != null && sc.delegationKind != ConstructorDelegationKind.THIS) {
                        throw SemanticException(sc.position, "Primary constructor call expected: secondary constructor must delegate with `: this(...)`")
                    }
                    nonLocalReturnStack.addLast(NonLocalReturnFrame(null, null, allowed = false))
                    try {
                        withSecondaryCtorNoInstanceScope("secondary-ctor-delegation-$idx") {
                            pushScope("secondary-ctor-delegation-params-$idx", ScopeType.FunctionParameters)
                            try {
                                bindVisitedSecondaryCtorParams(sc.valueParameters)
                                if (primaryConstructor == null && sc.delegationKind == ConstructorDelegationKind.NONE && superClass != null && superClass.fullQualifiedName != "Any") {
                                    val supTypeArgs = delegatedSuperTypeNode?.arguments ?: emptyList()
                                    val implicitSuper = FunctionCallNode(
                                        function = TypeNode(sc.position, superClass.fullQualifiedName, supTypeArgs.emptyToNull(), false),
                                        arguments = emptyList(),
                                        declaredTypeArguments = supTypeArgs,
                                        position = sc.position,
                                        isSuperclassConstruction = true,
                                    )
                                    implicitSuper.visit(modifier = modifier, isSuperClassInvocation = true)
                                    sc.delegatedCall = implicitSuper
                                }
                                when (sc.delegationKind) {
                                    ConstructorDelegationKind.THIS -> {
                                        val call = FunctionCallNode(
                                            function = TypeNode(sc.position, fullQualifiedClassName, typeParameters.map { TypeNode(it.position, it.name, null, false) }.emptyToNull(), false),
                                            arguments = sc.delegationArguments,
                                            declaredTypeArguments = typeParameters.map { TypeNode(it.position, it.name, null, false) },
                                            position = sc.position,
                                            isSuperclassConstruction = true,
                                        )
                                        call.visit(modifier = modifier, isSkipConstructionSecurityCheck = true, isSuperClassInvocation = true)
                                        sc.delegatedCall = call
                                    }
                                    ConstructorDelegationKind.SUPER -> {
                                        if (superClass == null || superClass.fullQualifiedName == "Any") {
                                            if (sc.delegationArguments.isNotEmpty()) {
                                                throw SemanticException(sc.position, "`Any` constructor takes no arguments")
                                            }
                                        } else {
                                            val supTypeArgs = delegatedSuperTypeNode?.arguments ?: emptyList()
                                            val superCall = FunctionCallNode(
                                                function = TypeNode(sc.position, superClass.fullQualifiedName, supTypeArgs.emptyToNull(), false),
                                                arguments = sc.delegationArguments,
                                                declaredTypeArguments = supTypeArgs,
                                                position = sc.position,
                                                isSuperclassConstruction = true,
                                            )
                                            superCall.visit(modifier = modifier, isSuperClassInvocation = true)
                                            sc.delegatedCall = superCall
                                        }
                                    }
                                    ConstructorDelegationKind.NONE -> {}
                                }
                            } finally {
                                popScope()
                            }
                        }
                        pushScope("secondary-ctor-$idx", ScopeType.Function, returnType = typeRegistry["Unit"]!!.toDataType())
                        try {
                            bindVisitedSecondaryCtorParams(sc.valueParameters)
                            sc.body?.visit(modifier = modifier)
                        } finally {
                            popScope()
                        }
                    } finally {
                        nonLocalReturnStack.removeLast()
                    }
                }
                // Cycle detection on `this(...)` delegation graph across secondary constructors
                val state = mutableMapOf<SecondaryConstructorNode, Int>() // 0=unvisited, 1=visiting, 2=done
                fun dfs(sc: SecondaryConstructorNode) {
                    when (state[sc] ?: 0) {
                        2 -> return
                        1 -> throw SemanticException(sc.position, "Cyclic constructor delegation detected in class `$fullQualifiedClassName`")
                    }
                    state[sc] = 1
                    val next = sc.delegatedCall?.resolvedSecondaryConstructor
                    if (next != null) {
                        dfs(next)
                    }
                    state[sc] = 2
                }
                secondaryCtors.forEach { if ((state[it] ?: 0) == 0) dfs(it) }
            }

            if (isFunInterface) {
                val resolverForSam = ClassMemberResolver.create(currentScope, classDefinition, null)
                val allIfacesForSam = listOf(classDefinition) + classDefinition.getAllSuperInterfaces()
                val methodsBySig = linkedMapOf<String, MutableList<Pair<ClassDefinition, FunctionDeclarationNode>>>()
                for (iface in allIfacesForSam) {
                    for (fn in iface.getMemberFunctionsDeclaredInThisClass().values) {
                        val resolved = resolverForSam?.resolveTypes(fn, iface.fullQualifiedName)
                        val pSig = (resolved?.resolvedValueParameterTypes ?: fn.valueParameters).joinToString(",") { p ->
                            (p.declaredType ?: p.type).descriptiveName()
                        }
                        methodsBySig.getOrPut("${fn.name}($pSig)") { mutableListOf() } += iface to fn
                    }
                }
                val abstractMethods = mutableListOf<FunctionDeclarationNode>()
                for ((_, list) in methodsBySig) {
                    val maximal = list.filter { (o, _) ->
                        list.none { (other, _) -> other.fullQualifiedName != o.fullQualifiedName && other.isSubclassOf(o) }
                    }
                    if (maximal.all { (_, fn) -> FunctionModifier.abstract in fn.modifiers || fn.body == null }) {
                        abstractMethods += maximal.first().second
                    }
                }
                val hasAbstractProps = allIfacesForSam.any { iface ->
                    iface.getDeclaredMemberPropertyTypes().keys.any { iface.isAbstractProperty(it) }
                }
                if (hasAbstractProps) {
                    throw SemanticException(position, "Functional interface `$name` cannot declare abstract properties")
                }
                if (abstractMethods.size != 1) {
                    throw SemanticException(position, "Functional interface `$name` must have exactly one abstract method, found ${abstractMethods.size}")
                }
                classDefinition.samMethod = abstractMethods.single()
            }

            ClassSemanticAnalyzer(symbolTable = currentScope, position = position, classDefinition = classDefinition)
                .check()
            checkDeclarationSiteVariance(classDefinition)

            // enum
            val knownEnumNames = mutableSetOf<String>()
            enumEntries.forEach {
                if (knownEnumNames.contains(it.name)) {
                    throw SemanticException(it.position, "Enum entry `${it.name}` for class `${classDefinition.fullQualifiedName}` is duplicated")
                }
                it.visit(modifier = modifier, classDefinition.fullQualifiedName)
                knownEnumNames += it.name
            }
            classDefinition.enumEntryNames = enumEntries.map { it.name }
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
        } finally {
            nonLocalReturnStack.removeLast()
        }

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
        nonLocalReturnStack.addLast(NonLocalReturnFrame(null, null, allowed = false))
        try {
            block.visit(modifier = modifier)
        } finally {
            nonLocalReturnStack.removeLast()
        }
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
        val lambdaRetList = mutableListOf<TypeNode>()
        lambdaReturnTypesStack.addLast(lambdaRetList)
        val outerNlr = nonLocalReturnStack.lastOrNull()
        nonLocalReturnStack.addLast(
            if (allowNonLocalReturn && outerNlr != null && outerNlr.allowed) {
                outerNlr
            } else {
                NonLocalReturnFrame(null, null, allowed = false)
            }
        )
        pushScope(
            scopeName = labelName?.let { "$it@" } ?: "<lambda>",
            scopeType = ScopeType.Closure,
            returnType = returnTypeUpperBound?.toDataType() //type.returnType.toDataType(),
        )
        closureReturnFrames.addLast(ClosureReturnFrame(currentScope, labelName, allowNonLocalReturn, lambdaRetList))

        val returnedFromLabel: List<TypeNode>
        try {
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

            val effectiveBodyType = if (!isCoercedToUnit() && lambdaReturnTypesStack.last().isNotEmpty()) {
                val allRet = lambdaReturnTypesStack.last() + listOf(body.type())
                superTypeOf(*allRet.toTypedArray())
            } else {
                body.type()
            }
            if (!isCoercedToUnit() && returnTypeUpperBound?.toDataType()?.isConvertibleFrom(effectiveBodyType.toDataType()) == false) {
                throw SemanticException(position, "Lambda return type ${effectiveBodyType.descriptiveName()} cannot be converted to ${returnTypeUpperBound!!.descriptiveName()}")
            }
            body.returnType = effectiveBodyType
        } finally {
            closureReturnFrames.removeLast()
            returnedFromLabel = lambdaReturnTypesStack.removeLast()
            nonLocalReturnStack.removeLast()
            popScope()
        }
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

    private fun checkReifiedTypeTest(targetType: TypeNode) {
        val expanded = runCatching { currentScope.expandUserTypeAlias(targetType) }.getOrDefault(targetType)
        if (expanded.name == "*") return
        if (currentScope.findTypeAlias(expanded.name) != null && expanded.name !in activeReifiedTypeParams) {
            throw SemanticException(targetType.position, "Cannot check for instance of erased type `${expanded.name}` (use `inline fun <reified ${expanded.name}>`)")
        }
        if (expanded is FunctionTypeNode) {
            expanded.receiverType?.let { checkReifiedTypeTest(it) }
            expanded.parameterTypes?.forEach { checkReifiedTypeTest(it) }
            expanded.returnType?.let { checkReifiedTypeTest(it) }
            return
        }
        expanded.arguments?.forEach { checkReifiedTypeTest(it) }
    }

    fun InfixFunctionCallNode.visit(modifier: Modifier = Modifier()) {
        this.node1.visit(modifier = modifier)
        this.node2.visit(modifier = modifier)

        when (functionName) {
            "to" -> {}
            "is", "!is" -> {
                val targetType = node2 as? TypeNode
                if (targetType != null) {
                    checkReifiedTypeTest(targetType)
                }
            }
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

        if (testType == WhenConditionNode.TestType.TypeTest) {
            if (expression !is TypeNode) {
                throw SemanticException(expression.position, "`is` must be followed by a type")
            }
            checkReifiedTypeTest(expression)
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
        if (numOfElse > 1) {
            throw SemanticException(position, "`when` expression can only contain one `else` branch")
        }
        val elseIndex = entries.indexOfFirst { it.isElseCondition() }
        if (elseIndex != -1 && elseIndex != entries.lastIndex) {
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

        if (numOfElse < 1) {
            if (subject == null) {
                throw SemanticException(position, "A `when` needs an `else` branch: add `else -> ...`")
            }
            val subjectDataType = subject.type().toDataType().resolveTypeParameterAsUpperBound()
            val allPositiveConditions = entries.flatMap { it.conditions }.filter { !it.isNegateResult }
            var coversNull = allPositiveConditions.any {
                it.testType == WhenConditionNode.TestType.Regular && it.expression == NullNode
            }
            when {
                subjectDataType is PrimitiveType && subjectDataType.typeName == PrimitiveTypeName.Boolean -> {
                    val coversTrue = allPositiveConditions.any {
                        it.testType == WhenConditionNode.TestType.Regular && it.expression is BooleanNode && it.expression.value
                    }
                    val coversFalse = allPositiveConditions.any {
                        it.testType == WhenConditionNode.TestType.Regular && it.expression is BooleanNode && !it.expression.value
                    }
                    val missing = buildList {
                        if (!coversTrue) add("true")
                        if (!coversFalse) add("false")
                        if (subjectDataType.isNullable && !coversNull) add("null")
                    }
                    if (missing.isNotEmpty()) {
                        throw SemanticException(
                            position,
                            "Non-exhaustive `when` on `${subjectDataType.descriptiveName}`: missing branch(es) for ${missing.joinToString(", ")}, or add an `else` branch",
                        )
                    }
                }
                subjectDataType is ObjectType && ClassModifier.enum in subjectDataType.clazz.modifiers -> {
                    val enumClazz = subjectDataType.clazz
                    val requiredEntries = enumClazz.enumEntryNames.ifEmpty { enumClazz.enumValues.keys.toList() }
                    val covered = mutableSetOf<String>()
                    for (cond in allPositiveConditions) {
                        if (cond.testType == WhenConditionNode.TestType.Regular) {
                            when (val expr = cond.expression) {
                                is NavigationNode -> {
                                    if (expr.memberType == NavigationNode.MemberType.Enum) {
                                        val exprType = runCatching { expr.type().toDataType().copyOf(isNullable = false) }.getOrNull()
                                        if (exprType is ObjectType && exprType.clazz.fullQualifiedName == enumClazz.fullQualifiedName) {
                                            covered += expr.member.name
                                        }
                                    }
                                }
                                is VariableReferenceNode -> {
                                    val compFqn = enumClazz.companionObject?.fullQualifiedName
                                    val ownerName = expr.ownerRef?.ownerRefName
                                    if (compFqn != null && (ownerName == "companion/$compFqn" || ownerName == "this/$compFqn") && expr.variableName in requiredEntries) {
                                        val exprType = runCatching { expr.type().toDataType().copyOf(isNullable = false) }.getOrNull()
                                        if (exprType is ObjectType && exprType.clazz.fullQualifiedName == enumClazz.fullQualifiedName) {
                                            covered += expr.variableName
                                        }
                                    }
                                }
                                else -> {}
                            }
                        } else if (cond.testType == WhenConditionNode.TestType.TypeTest && cond.expression is TypeNode) {
                            val tested = runCatching { cond.expression.toDataType() }.getOrNull()
                            if (tested is ObjectType && enumClazz.isSubclassOf(tested.clazz)) {
                                covered += requiredEntries
                                if (tested.isNullable) coversNull = true
                            }
                        }
                    }
                    val missing = requiredEntries.filter { it !in covered } +
                        if (subjectDataType.isNullable && !coversNull) listOf("null") else emptyList()
                    if (missing.isNotEmpty()) {
                        throw SemanticException(
                            position,
                            "Non-exhaustive `when` on `${subjectDataType.descriptiveName}`: missing branch(es) for ${missing.joinToString(", ")}, or add an `else` branch",
                        )
                    }
                }
                subjectDataType is ObjectType && subjectDataType.clazz.isSealed -> {
                    val visitedSealed = mutableSetOf<String>()
                    val pendingMissingNames = mutableListOf<String>()
                    fun collectPendingLeaves(parentName: String, seenPending: MutableSet<String> = mutableSetOf()) {
                        if (!seenPending.add(parentName)) return
                        for (subName in pendingSealedSubtypesByParent[parentName].orEmpty()) {
                            if (subName in visitedSealed) continue
                            if (subName in pendingSealedParentNames) {
                                collectPendingLeaves(subName, seenPending)
                            } else {
                                pendingMissingNames += subName
                            }
                        }
                    }
                    fun collectLeafSubtypes(sealedClass: ClassDefinition): List<ClassDefinition> {
                        if (!visitedSealed.add(sealedClass.fullQualifiedName)) return emptyList()
                        visitedSealed += sealedClass.name
                        val leaves = mutableListOf<ClassDefinition>()
                        for (sub in sealedClass.directSealedSubtypes) {
                            if (sub.isSealed) {
                                leaves += collectLeafSubtypes(sub)
                            } else {
                                visitedSealed += sub.fullQualifiedName
                                visitedSealed += sub.name
                                leaves += sub
                            }
                        }
                        collectPendingLeaves(sealedClass.name)
                        return leaves
                    }
                    val requiredLeaves = collectLeafSubtypes(subjectDataType.clazz)
                    val coveredClasses = mutableListOf<ClassDefinition>()
                    for (cond in allPositiveConditions) {
                        when (cond.testType) {
                            WhenConditionNode.TestType.TypeTest -> {
                                val tn = cond.expression as? TypeNode ?: continue
                                val dt = runCatching { tn.toDataType() }.getOrNull() ?: continue
                                if (dt is ObjectType) {
                                    coveredClasses += dt.clazz
                                    if (dt.isNullable) coversNull = true
                                } else if (dt is AnyType) {
                                    coveredClasses += subjectDataType.clazz
                                    if (dt.isNullable) coversNull = true
                                }
                            }
                            WhenConditionNode.TestType.Regular -> {
                                if (cond.expression != NullNode) {
                                    val dt = runCatching { cond.expression.type().toDataType() }.getOrNull()
                                    if (dt is ObjectType && dt.clazz.isObject && !dt.isNullable) {
                                        coveredClasses += dt.clazz
                                    }
                                }
                            }
                            else -> {}
                        }
                    }
                    val subjectFullyCovered = coveredClasses.any { cov -> subjectDataType.clazz.isSubclassOf(cov) }
                    val missingPending = if (subjectFullyCovered) emptyList() else pendingMissingNames.distinct()
                    val missing = requiredLeaves.filter { leaf ->
                        coveredClasses.none { cov -> leaf.isSubclassOf(cov) }
                    }.map { it.name } + missingPending + if (subjectDataType.isNullable && !coversNull) listOf("null") else emptyList()
                    if (missing.isNotEmpty()) {
                        throw SemanticException(
                            position,
                            "Non-exhaustive `when` on `${subjectDataType.descriptiveName}`: missing branch(es) for ${missing.joinToString(", ")}, or add an `else` branch",
                        )
                    }
                }
                else -> {
                    throw SemanticException(position, "A `when` needs an `else` branch: add `else -> ...`")
                }
            }
        }

        type = if (entries.isEmpty()) {
            typeRegistry["Unit"]!!
        } else {
            superTypeOf(*entries.map { it.bodyType }.toTypedArray())
        }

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
            scopeName = label?.label?.let { "$it@" } ?: "<for>",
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
            is SecondaryConstructorNode -> typeRegistry["Unit"]!!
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
            is PropertyAccessorsNode -> this.type ?: this.resolvedType ?: getter!!.returnType
            is PropertyDeclarationNode -> typeRegistry["Unit"]!!
            is ReturnNode -> this.type(modifier = modifier)
            is ScriptNode -> TODO()
            is TypeAliasDeclarationNode -> typeRegistry["Unit"]!!
            is TypeNode -> this
            is TypeParameterNode -> TODO()
            is ValueNode -> value.type().toTypeNode()
            is KPropertyNode -> TypeNode(position, "KProperty", listOf(KPropertyClass.VALUE_TYPE), false)
            is DestructuringDeclarationNode -> typeRegistry["Unit"]!!
            is DeclarationsNode -> typeRegistry["Unit"]!!
            is CallableReferenceNode -> {
                if (modifier.isSkipGenerics) {
                    FunctionTypeNode(position = position, parameterTypes = null, returnType = null, isNullable = false)
                } else {
                    lambdaOf(this).type(modifier = modifier)
                }
            }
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
                    val v1 = (t1 as? ObjectType)?.clazz?.takeIf { it.isValue }
                    val v2 = (t2 as? ObjectType)?.clazz?.takeIf { it.isValue }
                    val vc = v1 ?: v2
                    if (vc != null) {
                        throw SemanticException(position, "Identity equality cannot be applied to value class `${vc.fullQualifiedName}`")
                    }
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
        val rawSubjectType = when(val type = subject.type(modifier = modifier)) {
            is FunctionTypeNode -> type.returnType
            is ClassTypeNode -> type.unboxClassTypeAsCompanion()
            else -> type
        } ?: return typeRegistry["Any"]!!
        val subjectType = runCatching { currentScope.expandUserTypeAlias(rawSubjectType) }.getOrDefault(rawSubjectType)
        var isNullCastNeeded: Boolean = false
        val subjectDataType = subjectType.toDataType()
        val subjectMayBeNull = subjectType.isNullable ||
            (subjectDataType is TypeParameterType && subjectDataType.upperBound.isNullable)
        val clazz = currentScope.findClass(
            subjectDataType.resolveTypeParameterAsUpperBound()
                .let {
                    if (operator == "?." && subjectMayBeNull) {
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
                    val rawDeclared = clazz.findMemberPropertyType(memberName)?.type?.toTypeNode()
                    return if (rawDeclared != null) widenInProjectedType(subjectType.toDataType(), rawDeclared, it.second) else it.second
                }
                resolver?.findMemberPropertyWithoutAccessorWithType(memberName)?.let {
                    val rawDeclared = clazz.findMemberPropertyType(memberName)?.type?.toTypeNode()
                    return if (rawDeclared != null) widenInProjectedType(subjectType.toDataType(), rawDeclared, it.second) else it.second
                }
                val enumOwnerName = clazz.enclosingClassFqn ?: clazz.fullQualifiedName.takeIf { it.endsWith(".Companion") }?.removeSuffix(".Companion")
                if (enumOwnerName != null && !subjectType.isNullable) {
                    val originalClass = currentScope.findClass(enumOwnerName)?.first
                        ?: throw RuntimeException("Cannot find class $enumOwnerName")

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
        operatorInvokeCall?.let { return it.type(modifier = modifier) }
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
        return FunctionTypeNode(position = position, receiverType = receiverType, parameterTypes = valueParameters.map { it.type(modifier = modifier) }, returnType = returnType, isNullable = false)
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
