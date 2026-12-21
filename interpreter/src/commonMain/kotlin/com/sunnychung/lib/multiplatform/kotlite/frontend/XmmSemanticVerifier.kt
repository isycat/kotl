package com.sunnychung.lib.multiplatform.kotlite.frontend

import com.sunnychung.lib.multiplatform.kotlite.error.SemanticException
import com.sunnychung.lib.multiplatform.kotlite.model.ASTNode
import com.sunnychung.lib.multiplatform.kotlite.model.AsOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.AssignmentNode
import com.sunnychung.lib.multiplatform.kotlite.model.BinaryOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.BlockNode
import com.sunnychung.lib.multiplatform.kotlite.model.BreakNode
import com.sunnychung.lib.multiplatform.kotlite.model.CallableReferenceNode
import com.sunnychung.lib.multiplatform.kotlite.model.CallableType
import com.sunnychung.lib.multiplatform.kotlite.model.ClassDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.ClassInstanceInitializerNode
import com.sunnychung.lib.multiplatform.kotlite.model.ContinueNode
import com.sunnychung.lib.multiplatform.kotlite.model.DeclarationsNode
import com.sunnychung.lib.multiplatform.kotlite.model.DestructuringDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.DoWhileNode
import com.sunnychung.lib.multiplatform.kotlite.model.ElvisOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.ForNode
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionCallNode
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.IfNode
import com.sunnychung.lib.multiplatform.kotlite.model.IndexOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.InfixFunctionCallNode
import com.sunnychung.lib.multiplatform.kotlite.model.KotlinFileNode
import com.sunnychung.lib.multiplatform.kotlite.model.LambdaLiteralNode
import com.sunnychung.lib.multiplatform.kotlite.model.MemoryExplicitnessPolicy
import com.sunnychung.lib.multiplatform.kotlite.model.ModuleProgramNode
import com.sunnychung.lib.multiplatform.kotlite.model.NavigationNode
import com.sunnychung.lib.multiplatform.kotlite.model.NullNode
import com.sunnychung.lib.multiplatform.kotlite.model.PropertyDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.ReturnNode
import com.sunnychung.lib.multiplatform.kotlite.model.ScriptNode
import com.sunnychung.lib.multiplatform.kotlite.model.SecondaryConstructorNode
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.StringNode
import com.sunnychung.lib.multiplatform.kotlite.model.ThrowNode
import com.sunnychung.lib.multiplatform.kotlite.model.TryNode
import com.sunnychung.lib.multiplatform.kotlite.model.TypeNode
import com.sunnychung.lib.multiplatform.kotlite.model.UnaryOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.VariableReferenceNode
import com.sunnychung.lib.multiplatform.kotlite.model.WhenNode
import com.sunnychung.lib.multiplatform.kotlite.model.WhileNode
import com.sunnychung.lib.multiplatform.kotlite.model.XmmIntrinsics
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.FunctionMemoryEffectV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.MemoryAccessKind
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ParameterMemoryEffectV1

/**
 * Semantic verifier and memory-effect inference engine for Extreme Memory Management (XMM).
 *
 * Enforces all lifetime, borrowing, ownership-transfer, last-use liveness, path-sensitive join,
 * and configurable explicitness rules (`KOTL-XMM-101..103`, `KOTL-XMM-201..208`) at analysis time
 * with zero runtime bookkeeping in the interpreter.
 *
 * Recognition uses strictly resolved declaration identity (`env.findXmmIntrinsicId(...)`), never
 * simple identifier matching. Ordinary scripts that neither invoke `kotl.xmm.*` intrinsics nor
 * enable explicitness policies skip this pass completely.
 */
internal object XmmSemanticVerifier {

    private val PRIMITIVE_VALUE_TYPE_NAMES: Set<String> = setOf(
        "Int", "Long", "Short", "Byte",
        "UInt", "ULong", "UShort", "UByte",
        "Float", "Double", "Boolean", "Char",
        "Unit", "Nothing",
    )

    private val PRIMITIVE_ELEMENT_CONTAINER_NAMES: Set<String> = setOf(
        "IntArray", "LongArray", "ShortArray", "ByteArray",
        "UIntArray", "ULongArray", "UShortArray", "UByteArray",
        "FloatArray", "DoubleArray", "BooleanArray", "CharArray",
        "String",
    )

    private val MUTATING_METHOD_NAMES: Set<String> = setOf(
        "add", "addAll", "put", "putAll", "set", "remove", "removeAt", "removeFirst", "removeLast",
        "clear", "fill", "sort", "sortBy", "reverse", "shuffle", "enqueue", "push", "append",
        "normalize", "reset", "configure",
        "nextBits", "nextInt", "nextLong", "nextBoolean", "nextDouble", "nextFloat",
        "nextBytes", "nextUInt", "nextULong", "nextUBytes",
    )

    private val RETAINING_METHOD_NAMES: Set<String> = setOf(
        "add", "addAll", "put", "putAll", "set", "enqueue", "push", "store", "retain",
        "register", "configure", "offer",
    )

    private val CONSUMING_METHOD_NAMES: Set<String> = setOf(
        "enqueue", "transmit", "consume", "takeOwnership", "configure", "submit",
    )

    private enum class OwnershipKind {
        OWNED,
        BORROWED,
        SURRENDERED,
        MAYBE_SURRENDERED,
    }

    private data class BindingState(
        val refName: String,
        val displayName: String,
        val isPrimitive: Boolean,
        val isSharedOrParam: Boolean,
        val declReclaimDepth: Int,
        val declBorrowDepth: Int = 0,
        val allocReclaimDepth: Int,
        val ownership: OwnershipKind,
        val borrowOriginDepth: Int = -1,
        val activeBorrows: Int = 0,
        val aliasRoots: Set<String> = emptySet(),
        val surrenderedAt: SourcePosition? = null,
    )

    private data class ExprProvenance(
        val isPrimitive: Boolean,
        val allocReclaimDepth: Int = 0,
        val borrowedDepth: Int = -1,
        val directBindingRef: String? = null,
        val aliasRoots: Set<String> = emptySet(),
        val isExplicitSurrender: Boolean = false,
        val isExplicitBorrowParam: Boolean = false,
        val isFreshAllocation: Boolean = false,
        val fromReclaimLocalBinding: Boolean = false,
    ) {
        companion object {
            val PRIMITIVE = ExprProvenance(isPrimitive = true)
            val OUTER_OWNED = ExprProvenance(isPrimitive = false, allocReclaimDepth = 0)
        }
    }

    private data class InternalFnSummary(
        val refName: String,
        val fnNode: FunctionDeclarationNode,
        val paramNames: List<String>,
        val paramRefs: List<String>,
        val paramAccess: MutableMap<String, MemoryAccessKind> = LinkedHashMap(),
        val paramRetained: MutableMap<String, Boolean> = LinkedHashMap(),
        val paramConsumed: MutableMap<String, Boolean> = LinkedHashMap(),
        val returnAliases: LinkedHashSet<String> = LinkedHashSet(),
        var writesReceiver: Boolean = false,
        var returnsFreshAllocation: Boolean = false,
    ) {
        fun toPublic(functionId: String): FunctionMemoryEffectV1 {
            val params = LinkedHashMap<String, ParameterMemoryEffectV1>(paramNames.size)
            for (name in paramNames) {
                params[name] = ParameterMemoryEffectV1(
                    name = name,
                    access = paramAccess[name] ?: MemoryAccessKind.NONE,
                    retained = paramRetained[name] == true,
                    consumed = paramConsumed[name] == true,
                )
            }
            return FunctionMemoryEffectV1(
                functionId = functionId,
                parameters = params,
                returnAliases = returnAliases.sorted(),
            )
        }
    }

    private fun baseTypeName(type: TypeNode?): String? {
        if (type == null) return null
        val raw = type.name.substringAfterLast('.').removeSuffix("?")
        return raw.ifEmpty { null }
    }

    private fun isPrimitiveType(type: TypeNode?): Boolean {
        val name = baseTypeName(type) ?: return false
        return name in PRIMITIVE_VALUE_TYPE_NAMES
    }

    private fun exprTypeNode(node: ASTNode?): TypeNode? = when (node) {
        is VariableReferenceNode -> node.type
        is FunctionCallNode -> node.returnType
        is NavigationNode -> node.type
        is BinaryOpNode -> node.type
        is UnaryOpNode -> node.type
        is IndexOpNode -> node.type
        is IfNode -> node.type
        is WhenNode -> node.type
        is ElvisOpNode -> node.type
        is AsOpNode -> node.type
        is InfixFunctionCallNode -> node.type
        is BlockNode -> node.returnType
        is NullNode -> null
        is StringNode -> TypeNode(node.position, "String", null, false)
        else -> null
    }

    private fun isExprPrimitive(node: ASTNode?): Boolean {
        if (node == null) return true
        if (node is NullNode) return false
        val t = exprTypeNode(node)
        if (t != null) return isPrimitiveType(t)
        return when (node) {
            is com.sunnychung.lib.multiplatform.kotlite.model.IntegerNode,
            is com.sunnychung.lib.multiplatform.kotlite.model.LongNode,
            is com.sunnychung.lib.multiplatform.kotlite.model.FloatNode,
            is com.sunnychung.lib.multiplatform.kotlite.model.DoubleNode,
            is com.sunnychung.lib.multiplatform.kotlite.model.UIntNode,
            is com.sunnychung.lib.multiplatform.kotlite.model.ULongNode,
            is com.sunnychung.lib.multiplatform.kotlite.model.BooleanNode,
            is com.sunnychung.lib.multiplatform.kotlite.model.CharNode,
            -> true
            is IndexOpNode -> baseTypeName(exprTypeNode(node.subject)) in PRIMITIVE_ELEMENT_CONTAINER_NAMES
            else -> false
        }
    }

    /**
     * Entry point called from `FrontendCompiler` and `ModuleCompiler` right after semantic analysis.
     * Throws [SemanticException] carrying an explicit `KOTL-XMM-*` diagnostic on any violation.
     */
    fun verify(
        rootNode: ASTNode,
        env: ExecutionEnvironment,
        policy: MemoryExplicitnessPolicy = env.policy.memoryExplicitness,
        applicationFilePaths: Set<String>? = null,
    ) {
        val summaries = inferSummariesInternal(rootNode, env)
        val verifier = Session(
            env = env,
            policy = policy,
            summariesByRef = summaries.byRef,
            summariesBySimpleName = summaries.bySimpleName,
            applicationFilePaths = applicationFilePaths,
        )
        verifier.verifyRoot(rootNode)
    }

    /**
     * Computes deterministic function memory-effect summaries for tooling & manifest export.
     */
    fun inferMemoryEffects(
        rootNode: ASTNode,
        env: ExecutionEnvironment,
        idByTransformedRef: Map<String, String>,
        memberIdByOwnerAndRef: Map<String, String>,
    ): Map<String, FunctionMemoryEffectV1> {
        val inferred = inferSummariesInternal(rootNode, env)
        val out = LinkedHashMap<String, FunctionMemoryEffectV1>()
        for ((ref, summary) in inferred.byRef) {
            val owner = inferred.ownerByRef[ref]
            val canonicalId = if (owner != null) {
                memberIdByOwnerAndRef["$owner::$ref"] ?: "$owner.${summary.fnNode.name}"
            } else {
                idByTransformedRef[ref] ?: summary.fnNode.name
            }
            out[canonicalId] = summary.toPublic(canonicalId)
        }
        return out
    }

    private data class InferredSummaries(
        val byRef: Map<String, InternalFnSummary>,
        val bySimpleName: Map<String, List<InternalFnSummary>>,
        val ownerByRef: Map<String, String>,
    )

    private fun inferSummariesInternal(rootNode: ASTNode, env: ExecutionEnvironment): InferredSummaries {
        val byRef = LinkedHashMap<String, InternalFnSummary>()
        val bySimple = LinkedHashMap<String, MutableList<InternalFnSummary>>()
        val ownerByRef = LinkedHashMap<String, String>()

        fun collectFns(node: ASTNode?, ownerFqn: String?) {
            if (node == null) return
            when (node) {
                is ScriptNode -> node.nodes.forEach { collectFns(it, ownerFqn) }
                is ModuleProgramNode -> node.files.forEach { collectFns(it, null) }
                is KotlinFileNode -> node.declarations.forEach { collectFns(it, null) }
                is DeclarationsNode -> node.nodes.forEach { collectFns(it, ownerFqn) }
                is ClassDeclarationNode -> {
                    val fqn = node.fullQualifiedName.ifEmpty { node.name }
                    node.declarations.forEach { collectFns(it, fqn) }
                }
                is FunctionDeclarationNode -> {
                    val ref = node.transformedRefName ?: node.name
                    val pNames = node.valueParameters.map { it.name }
                    val pRefs = node.valueParameters.map { it.transformedRefName ?: it.name }
                    val summary = InternalFnSummary(
                        refName = ref,
                        fnNode = node,
                        paramNames = pNames,
                        paramRefs = pRefs,
                    )
                    byRef[ref] = summary
                    bySimple.getOrPut(node.name) { ArrayList() }.add(summary)
                    if (ownerFqn != null) ownerByRef[ref] = ownerFqn
                }
                else -> {}
            }
        }
        collectFns(rootNode, null)

        // Fixed-point propagation over user function bodies (bounded iterations, converges fast)
        val maxIters = (byRef.size + 2).coerceAtMost(12)
        for (iter in 0 until maxIters) {
            var changed = false
            for (summary in byRef.values) {
                val body = summary.fnNode.body ?: continue
                val paramNameByRef = LinkedHashMap<String, String>()
                val paramNameSet = LinkedHashSet<String>(summary.paramNames.size)
                summary.paramRefs.forEachIndexed { idx, ref ->
                    val pName = summary.paramNames[idx]
                    paramNameByRef[ref] = pName
                    paramNameSet.add(pName)
                }
                val hasReceiver = ownerByRef[summary.refName] != null || summary.fnNode.receiver != null

                // Track local aliases of parameters (and `this`) inside this function
                val aliasToParamPath = LinkedHashMap<String, MutableSet<String>>()
                for ((ref, name) in paramNameByRef) {
                    aliasToParamPath[ref] = linkedSetOf(name)
                }

                fun markAccess(pName: String, kind: MemoryAccessKind) {
                    if (pName !in paramNameSet) return
                    val cur = summary.paramAccess[pName] ?: MemoryAccessKind.NONE
                    if (kind == MemoryAccessKind.WRITE && cur != MemoryAccessKind.WRITE) {
                        summary.paramAccess[pName] = MemoryAccessKind.WRITE
                        changed = true
                    } else if (kind == MemoryAccessKind.READ && cur == MemoryAccessKind.NONE) {
                        summary.paramAccess[pName] = MemoryAccessKind.READ
                        changed = true
                    }
                }

                fun markRetained(pName: String) {
                    if (pName !in paramNameSet) return
                    if (summary.paramRetained[pName] != true) {
                        summary.paramRetained[pName] = true
                        changed = true
                    }
                    markAccess(pName, MemoryAccessKind.READ)
                }

                fun markConsumed(pName: String) {
                    if (pName !in paramNameSet) return
                    if (summary.paramConsumed[pName] != true) {
                        summary.paramConsumed[pName] = true
                        changed = true
                    }
                    markAccess(pName, MemoryAccessKind.READ)
                }

                fun markWritesReceiver() {
                    if (hasReceiver && !summary.writesReceiver) {
                        summary.writesReceiver = true
                        changed = true
                    }
                }

                fun isThisRef(expr: ASTNode?): Boolean = when (expr) {
                    is VariableReferenceNode -> expr.variableName == "this" || expr.variableName == "super"
                    is AsOpNode -> isThisRef(expr.expression)
                    is UnaryOpNode -> if (expr.operator == "!!") isThisRef(expr.node) else false
                    else -> false
                }

                fun isThisFieldRef(expr: ASTNode?): Boolean = when (expr) {
                    is VariableReferenceNode -> expr.ownerRef?.ownerRefName?.startsWith("this") == true
                    is NavigationNode -> isThisRef(expr.subject) || isThisFieldRef(expr.subject)
                    is IndexOpNode -> isThisRef(expr.subject) || isThisFieldRef(expr.subject)
                    else -> false
                }

                fun resolveParamPaths(expr: ASTNode?): Set<String> = when (expr) {
                    null -> emptySet()
                    is VariableReferenceNode -> {
                        val ref = expr.transformedRefName
                        val fromAlias = ref?.let { aliasToParamPath[it] }
                        if (!fromAlias.isNullOrEmpty()) {
                            fromAlias
                        } else if (hasReceiver && (expr.variableName == "this" || expr.variableName == "super")) {
                            setOf("this")
                        } else if (hasReceiver && expr.ownerRef?.ownerRefName?.startsWith("this") == true) {
                            setOf("this.${expr.variableName}")
                        } else {
                            emptySet()
                        }
                    }
                    is NavigationNode -> {
                        val bases = resolveParamPaths(expr.subject)
                        val member = expr.member.name
                        if (bases.isEmpty() || member.isEmpty()) emptySet()
                        else bases.mapTo(LinkedHashSet()) { "$it.$member" }
                    }
                    is IndexOpNode -> if (isExprPrimitive(expr)) emptySet() else resolveParamPaths(expr.subject)
                    is BlockNode -> resolveParamPaths(expr.statements.lastOrNull())
                    is IfNode -> {
                        val out = LinkedHashSet<String>()
                        out.addAll(resolveParamPaths(expr.trueBlock))
                        out.addAll(resolveParamPaths(expr.falseBlock))
                        out
                    }
                    is WhenNode -> {
                        val out = LinkedHashSet<String>()
                        for (e in expr.entries) {
                            out.addAll(resolveParamPaths(e.body))
                        }
                        out
                    }
                    is ElvisOpNode -> {
                        val out = LinkedHashSet<String>()
                        out.addAll(resolveParamPaths(expr.primaryNode))
                        out.addAll(resolveParamPaths(expr.fallbackNode))
                        out
                    }
                    is AsOpNode -> {
                        if (isPrimitiveType(expr.type)) emptySet() else resolveParamPaths(expr.expression)
                    }
                    is UnaryOpNode -> {
                        if (expr.operator == "!!") resolveParamPaths(expr.node) else emptySet()
                    }
                    is InfixFunctionCallNode -> {
                        if (isExprPrimitive(expr)) {
                            emptySet()
                        } else if (expr.call != null) {
                            resolveParamPaths(expr.call)
                        } else {
                            val out = LinkedHashSet<String>()
                            if (!isExprPrimitive(expr.node1)) out.addAll(resolveParamPaths(expr.node1))
                            if (!isExprPrimitive(expr.node2)) out.addAll(resolveParamPaths(expr.node2))
                            out
                        }
                    }
                    is FunctionCallNode -> {
                        val xmm = env.findXmmIntrinsicId(expr.functionRefName)
                        when (xmm) {
                            XmmIntrinsics.SURRENDER_ID -> {
                                if (expr.arguments.size == 1) resolveParamPaths(expr.arguments[0].value) else emptySet()
                            }
                            XmmIntrinsics.RECLAIM_ID -> {
                                val lam = expr.arguments.firstOrNull()?.value as? LambdaLiteralNode
                                resolveParamPaths(lam?.body)
                            }
                            XmmIntrinsics.BORROW_ID, XmmIntrinsics.SURRENDER_SCOPED_ID -> {
                                val lam = expr.arguments.getOrNull(1)?.value as? LambdaLiteralNode
                                resolveParamPaths(lam?.body)
                            }
                            else -> {
                                if (isExprPrimitive(expr)) {
                                    emptySet()
                                } else {
                                    val callee = expr.functionRefName?.let { byRef[it] }
                                    if (callee != null) {
                                        if (callee.returnAliases.isEmpty()) {
                                            emptySet()
                                        } else {
                                            val out = LinkedHashSet<String>()
                                            for (alias in callee.returnAliases) {
                                                val rootParam = alias.substringBefore('.')
                                                val suffix = alias.removePrefix(rootParam)
                                                if (rootParam == "this") {
                                                    val recvExpr = (expr.function as? NavigationNode)?.subject
                                                    val recvPaths = if (recvExpr != null) {
                                                        resolveParamPaths(recvExpr)
                                                    } else if (hasReceiver) {
                                                        setOf("this")
                                                    } else {
                                                        emptySet()
                                                    }
                                                    for (rp in recvPaths) out.add(rp + suffix)
                                                } else {
                                                    val idx = callee.paramNames.indexOf(rootParam)
                                                    if (idx in expr.arguments.indices) {
                                                        for (ap in resolveParamPaths(expr.arguments[idx].value)) {
                                                            out.add(ap + suffix)
                                                        }
                                                    }
                                                }
                                            }
                                            out
                                        }
                                    } else {
                                        // Constructor or opaque non-primitive call: conservatively propagate non-primitive args/receiver
                                        val out = LinkedHashSet<String>()
                                        if (expr.function is NavigationNode && expr.function.resolvedPackageTarget == null) {
                                            if (!isExprPrimitive(expr.function.subject)) {
                                                out.addAll(resolveParamPaths(expr.function.subject))
                                            }
                                        }
                                        for (arg in expr.arguments) {
                                            if (!isExprPrimitive(arg.value)) {
                                                out.addAll(resolveParamPaths(arg.value))
                                            }
                                        }
                                        out
                                    }
                                }
                            }
                        }
                    }
                    else -> emptySet()
                }

                fun resolveParamRoots(expr: ASTNode?): Set<String> {
                    val paths = resolveParamPaths(expr)
                    if (paths.isEmpty()) return emptySet()
                    val out = LinkedHashSet<String>()
                    for (p in paths) {
                        val root = p.substringBefore('.')
                        if (root in paramNameSet) out.add(root)
                    }
                    return out
                }

                fun exprMayAllocate(expr: ASTNode?): Boolean = when (expr) {
                    null -> false
                    is BlockNode -> exprMayAllocate(expr.statements.lastOrNull())
                    is IfNode -> exprMayAllocate(expr.trueBlock) || exprMayAllocate(expr.falseBlock)
                    is WhenNode -> expr.entries.any { exprMayAllocate(it.body) }
                    is ElvisOpNode -> exprMayAllocate(expr.primaryNode) || exprMayAllocate(expr.fallbackNode)
                    is AsOpNode -> !isPrimitiveType(expr.type) && exprMayAllocate(expr.expression)
                    is UnaryOpNode -> expr.operator == "!!" && exprMayAllocate(expr.node)
                    is LambdaLiteralNode -> true
                    is StringNode -> expr.nodes.size > 1
                    is InfixFunctionCallNode -> !isExprPrimitive(expr) && (expr.call?.let { exprMayAllocate(it) } ?: true)
                    is FunctionCallNode -> {
                        if (isExprPrimitive(expr)) {
                            false
                        } else {
                            val xmm = env.findXmmIntrinsicId(expr.functionRefName)
                            when (xmm) {
                                XmmIntrinsics.SURRENDER_ID -> false
                                XmmIntrinsics.RECLAIM_ID -> exprMayAllocate((expr.arguments.firstOrNull()?.value as? LambdaLiteralNode)?.body)
                                XmmIntrinsics.BORROW_ID, XmmIntrinsics.SURRENDER_SCOPED_ID ->
                                    exprMayAllocate((expr.arguments.getOrNull(1)?.value as? LambdaLiteralNode)?.body)
                                else -> {
                                    val callee = expr.functionRefName?.let { byRef[it] }
                                    callee == null || callee.returnsFreshAllocation || callee.returnAliases.isEmpty()
                                }
                            }
                        }
                    }
                    else -> false
                }

                fun scanExpr(n: ASTNode?, inLambda: Boolean) {
                    if (n == null) return
                    when (n) {
                        is BlockNode -> n.statements.forEach { scanExpr(it, inLambda) }
                        is PropertyDeclarationNode -> {
                            scanExpr(n.initialValue, inLambda)
                            val rhsPaths = resolveParamPaths(n.initialValue)
                            if (rhsPaths.isNotEmpty() && n.transformedRefName != null) {
                                aliasToParamPath.getOrPut(n.transformedRefName!!) { LinkedHashSet() }.addAll(rhsPaths)
                            }
                        }
                        is VariableReferenceNode -> {
                            for (p in resolveParamRoots(n)) {
                                markAccess(p, MemoryAccessKind.READ)
                                if (inLambda) markRetained(p)
                            }
                        }
                        is AssignmentNode -> {
                            // Writing through param.field = ... or param[i] = ... marks WRITE; writing `this` fields marks writesReceiver
                            when (val subj = n.subject) {
                                is NavigationNode -> {
                                    val lhsRoots = resolveParamRoots(subj.subject)
                                    for (p in lhsRoots) markAccess(p, MemoryAccessKind.WRITE)
                                    if (isThisRef(subj.subject) || isThisFieldRef(subj.subject)) {
                                        markWritesReceiver()
                                    }
                                    // Assigning a non-primitive parameter reference into a field of another object retains it!
                                    if (!isExprPrimitive(n.value)) {
                                        for (rhsP in resolveParamRoots(n.value)) {
                                            if (rhsP !in lhsRoots) {
                                                markRetained(rhsP)
                                            }
                                        }
                                    }
                                }
                                is IndexOpNode -> {
                                    for (p in resolveParamRoots(subj.subject)) markAccess(p, MemoryAccessKind.WRITE)
                                    if (isThisRef(subj.subject) || isThisFieldRef(subj.subject)) {
                                        markWritesReceiver()
                                    }
                                    if (!isExprPrimitive(n.value)) {
                                        for (rhsP in resolveParamRoots(n.value)) markRetained(rhsP)
                                    }
                                }
                                is VariableReferenceNode -> {
                                    // Assigning a non-primitive parameter reference into a global or member property of `this` retains it!
                                    if (subj.ownerRef?.ownerRefName?.startsWith("this") == true) {
                                        markWritesReceiver()
                                    }
                                    if (subj.isGlobal || subj.ownerRef != null) {
                                        if (!isExprPrimitive(n.value)) {
                                            for (rhsP in resolveParamRoots(n.value)) markRetained(rhsP)
                                        }
                                    } else if (subj.transformedRefName != null) {
                                        if (!isExprPrimitive(n.value)) {
                                            val rhsPaths = resolveParamPaths(n.value)
                                            if (rhsPaths.isNotEmpty()) {
                                                aliasToParamPath.getOrPut(subj.transformedRefName!!) { LinkedHashSet() }.addAll(rhsPaths)
                                            }
                                        }
                                    }
                                }
                                else -> {}
                            }
                            scanExpr(n.subject, inLambda)
                            scanExpr(n.value, inLambda)
                        }
                        is ReturnNode -> {
                            scanExpr(n.value, inLambda)
                            if (!isExprPrimitive(n.value)) {
                                for (retPath in resolveParamPaths(n.value)) {
                                    if (summary.returnAliases.add(retPath)) changed = true
                                    val root = retPath.substringBefore('.')
                                    markAccess(root, MemoryAccessKind.READ)
                                }
                                if (exprMayAllocate(n.value) && !summary.returnsFreshAllocation) {
                                    summary.returnsFreshAllocation = true
                                    changed = true
                                }
                            }
                        }
                        is FunctionCallNode -> {
                            val xmm = env.findXmmIntrinsicId(n.functionRefName)
                            when (xmm) {
                                XmmIntrinsics.SURRENDER_ID -> {
                                    val arg = n.arguments.firstOrNull()?.value
                                    for (p in resolveParamRoots(arg)) markConsumed(p)
                                    scanExpr(arg, inLambda)
                                }
                                XmmIntrinsics.SURRENDER_SCOPED_ID -> {
                                    val arg = n.arguments.firstOrNull()?.value
                                    for (p in resolveParamRoots(arg)) markConsumed(p)
                                    scanExpr(arg, inLambda)
                                    val lam = n.arguments.getOrNull(1)?.value as? LambdaLiteralNode
                                    if (lam != null) {
                                        val lp = (lam.declaredValueParameters.firstOrNull() ?: lam.valueParameterIt)?.transformedRefName
                                        val argPaths = resolveParamPaths(arg)
                                        if (lp != null && argPaths.isNotEmpty()) {
                                            aliasToParamPath.getOrPut(lp) { LinkedHashSet() }.addAll(argPaths)
                                        }
                                        scanExpr(lam.body, inLambda)
                                    }
                                }
                                XmmIntrinsics.BORROW_ID -> {
                                    val arg = n.arguments.firstOrNull()?.value
                                    for (p in resolveParamRoots(arg)) markAccess(p, MemoryAccessKind.READ)
                                    val lam = n.arguments.getOrNull(1)?.value as? LambdaLiteralNode
                                    if (lam != null) {
                                        val lp = (lam.declaredValueParameters.firstOrNull() ?: lam.valueParameterIt)?.transformedRefName
                                        val argPaths = resolveParamPaths(arg)
                                        if (lp != null && argPaths.isNotEmpty()) {
                                            aliasToParamPath.getOrPut(lp) { LinkedHashSet() }.addAll(argPaths)
                                        }
                                        scanExpr(lam.body, inLambda)
                                    }
                                }
                                XmmIntrinsics.RECLAIM_ID -> {
                                    val lam = n.arguments.firstOrNull()?.value as? LambdaLiteralNode
                                    if (lam != null) scanExpr(lam.body, inLambda)
                                }
                                else -> {
                                    val callee = n.functionRefName?.let { byRef[it] }
                                    val memberName = (n.function as? NavigationNode)?.member?.name
                                        ?: (n.function as? VariableReferenceNode)?.variableName
                                    val mutatesReceiver = memberName in MUTATING_METHOD_NAMES || callee?.writesReceiver == true
                                    if (n.function is NavigationNode) {
                                        for (recvParam in resolveParamRoots(n.function.subject)) {
                                            if (mutatesReceiver) {
                                                markAccess(recvParam, MemoryAccessKind.WRITE)
                                            } else {
                                                markAccess(recvParam, MemoryAccessKind.READ)
                                            }
                                        }
                                        if (mutatesReceiver && (isThisRef(n.function.subject) || isThisFieldRef(n.function.subject))) {
                                            markWritesReceiver()
                                        }
                                        scanExpr(n.function.subject, inLambda)
                                    } else if (n.function is VariableReferenceNode &&
                                        mutatesReceiver &&
                                        (n.function.ownerRef?.ownerRefName?.startsWith("this") == true || n.callableType == CallableType.ClassMemberFunction)
                                    ) {
                                        markWritesReceiver()
                                    }
                                    val contract = n.functionRefName?.let { env.snapshotBindingContracts()[it] }
                                    n.arguments.forEachIndexed { idx, arg ->
                                        for (argParam in resolveParamRoots(arg.value)) {
                                            if (callee != null && idx in callee.paramNames.indices) {
                                                val cpName = callee.paramNames[idx]
                                                callee.paramAccess[cpName]?.let { markAccess(argParam, it) }
                                                if (callee.paramRetained[cpName] == true) markRetained(argParam)
                                                if (callee.paramConsumed[cpName] == true) markConsumed(argParam)
                                            } else {
                                                markAccess(argParam, MemoryAccessKind.READ)
                                                if (contract?.retainsArguments == true || memberName in RETAINING_METHOD_NAMES) {
                                                    markRetained(argParam)
                                                }
                                                if (memberName in CONSUMING_METHOD_NAMES) {
                                                    markConsumed(argParam)
                                                }
                                            }
                                        }
                                        scanExpr(arg.value, inLambda)
                                    }
                                }
                            }
                        }
                        is NavigationNode -> {
                            for (p in resolveParamRoots(n.subject)) markAccess(p, MemoryAccessKind.READ)
                            scanExpr(n.subject, inLambda)
                        }
                        is BinaryOpNode -> { scanExpr(n.node1, inLambda); scanExpr(n.node2, inLambda) }
                        is UnaryOpNode -> {
                            if (n.operator.contains("++") || n.operator.contains("--")) {
                                if (isThisFieldRef(n.node)) markWritesReceiver()
                                for (p in resolveParamRoots(n.node)) markAccess(p, MemoryAccessKind.WRITE)
                            }
                            scanExpr(n.node, inLambda)
                        }
                        is IndexOpNode -> {
                            for (p in resolveParamRoots(n.subject)) markAccess(p, MemoryAccessKind.READ)
                            scanExpr(n.subject, inLambda)
                            n.arguments.forEach { scanExpr(it, inLambda) }
                        }
                        is IfNode -> { scanExpr(n.condition, inLambda); scanExpr(n.trueBlock, inLambda); scanExpr(n.falseBlock, inLambda) }
                        is WhenNode -> {
                            scanExpr(n.subject?.value, inLambda)
                            n.entries.forEach { e ->
                                e.conditions.forEach { c -> scanExpr(c.expression, inLambda) }
                                scanExpr(e.body, inLambda)
                            }
                        }
                        is WhileNode -> { scanExpr(n.condition, inLambda); scanExpr(n.body, inLambda) }
                        is DoWhileNode -> { scanExpr(n.body, inLambda); scanExpr(n.condition, inLambda) }
                        is ForNode -> { scanExpr(n.subject, inLambda); scanExpr(n.body, inLambda) }
                        is TryNode -> {
                            scanExpr(n.mainBlock, inLambda)
                            n.catchBlocks.forEach { scanExpr(it.block, inLambda) }
                            scanExpr(n.finallyBlock, inLambda)
                        }
                        is ThrowNode -> scanExpr(n.value, inLambda)
                        is ElvisOpNode -> { scanExpr(n.primaryNode, inLambda); scanExpr(n.fallbackNode, inLambda) }
                        is AsOpNode -> scanExpr(n.expression, inLambda)
                        is InfixFunctionCallNode -> {
                            if (n.call != null) {
                                scanExpr(n.call, inLambda)
                            } else {
                                scanExpr(n.node1, inLambda)
                                scanExpr(n.node2, inLambda)
                            }
                        }
                        is LambdaLiteralNode -> scanExpr(n.body, true)
                        is StringNode -> n.nodes.forEach { scanExpr(it, inLambda) }
                        else -> {}
                    }
                }

                // Scan statements FIRST so `aliasToParamPath` is populated before evaluating implicit expression-body returns
                scanExpr(body, false)

                val lastStmt = body.statements.lastOrNull()
                if (lastStmt != null && lastStmt !is ReturnNode && !isExprPrimitive(lastStmt)) {
                    for (retPath in resolveParamPaths(lastStmt)) {
                        if (summary.returnAliases.add(retPath)) changed = true
                    }
                    if (exprMayAllocate(lastStmt) && !summary.returnsFreshAllocation) {
                        summary.returnsFreshAllocation = true
                        changed = true
                    }
                }
            }
            if (!changed) break
        }
        return InferredSummaries(byRef, bySimple, ownerByRef)
    }

    /**
     * Collects all variable `transformedRefName` reads/writes inside an AST subtree (used for exact
     * last-use liveness computation over sequential statement lists).
     */
    private fun collectReferencedVars(node: ASTNode?, out: MutableSet<String>) {
        if (node == null) return
        when (node) {
            is VariableReferenceNode -> node.transformedRefName?.let { out.add(it) }
            is BlockNode -> node.statements.forEach { collectReferencedVars(it, out) }
            is PropertyDeclarationNode -> collectReferencedVars(node.initialValue, out)
            is AssignmentNode -> {
                collectReferencedVars(node.subject, out)
                collectReferencedVars(node.value, out)
            }
            is FunctionCallNode -> {
                if (node.function is NavigationNode) collectReferencedVars(node.function.subject, out)
                else if (node.function !is VariableReferenceNode && node.function !is TypeNode) collectReferencedVars(node.function, out)
                node.arguments.forEach { collectReferencedVars(it.value, out) }
            }
            is NavigationNode -> {
                collectReferencedVars(node.subject, out)
            }
            is BinaryOpNode -> { collectReferencedVars(node.node1, out); collectReferencedVars(node.node2, out) }
            is UnaryOpNode -> collectReferencedVars(node.node, out)
            is IndexOpNode -> {
                collectReferencedVars(node.subject, out)
                node.arguments.forEach { collectReferencedVars(it, out) }
            }
            is IfNode -> {
                collectReferencedVars(node.condition, out)
                collectReferencedVars(node.trueBlock, out)
                collectReferencedVars(node.falseBlock, out)
            }
            is WhenNode -> {
                collectReferencedVars(node.subject?.value, out)
                node.entries.forEach { e ->
                    e.conditions.forEach { c -> collectReferencedVars(c.expression, out) }
                    collectReferencedVars(e.body, out)
                }
            }
            is WhileNode -> { collectReferencedVars(node.condition, out); collectReferencedVars(node.body, out) }
            is DoWhileNode -> { collectReferencedVars(node.body, out); collectReferencedVars(node.condition, out) }
            is ForNode -> { collectReferencedVars(node.subject, out); collectReferencedVars(node.body, out) }
            is TryNode -> {
                collectReferencedVars(node.mainBlock, out)
                node.catchBlocks.forEach { collectReferencedVars(it.block, out) }
                collectReferencedVars(node.finallyBlock, out)
            }
            is ReturnNode -> collectReferencedVars(node.value, out)
            is ThrowNode -> collectReferencedVars(node.value, out)
            is ElvisOpNode -> { collectReferencedVars(node.primaryNode, out); collectReferencedVars(node.fallbackNode, out) }
            is AsOpNode -> collectReferencedVars(node.expression, out)
            is InfixFunctionCallNode -> { collectReferencedVars(node.node1, out); collectReferencedVars(node.node2, out) }
            is LambdaLiteralNode -> collectReferencedVars(node.body, out)
            is StringNode -> node.nodes.forEach { collectReferencedVars(it, out) }
            is DestructuringDeclarationNode -> {
                collectReferencedVars(node.holder, out)
                node.parts.forEach { collectReferencedVars(it, out) }
            }
            is CallableReferenceNode -> collectReferencedVars(node.boundReceiver, out)
            else -> {}
        }
    }

    private class Session(
        private val env: ExecutionEnvironment,
        private val policy: MemoryExplicitnessPolicy,
        private val summariesByRef: Map<String, InternalFnSummary>,
        private val summariesBySimpleName: Map<String, List<InternalFnSummary>>,
        private val applicationFilePaths: Set<String>?,
    ) {
        private val contracts = env.snapshotBindingContracts()
        private var currentFilePath: String = ""
        private var reclaimDepth: Int = 0
        private var borrowDepth: Int = 0
        private var loopDepth: Int = 0
        private var insideExplicitBorrowTargetRefs: ArrayDeque<Set<String>> = ArrayDeque()
        private var activeEnclosingBorrowDepth: Int = 0

        // Future live variable sets stacked across nested blocks so last-use analysis sees outer continuations!
        private val liveAfterStack = ArrayDeque<Set<String>>()

        // Control-flow path termination and loop break/continue state tracking (H1)
        private var pathTerminated: Boolean = false
        private var terminatedByReturnLabel: String? = null
        private val breakStatesStack = ArrayDeque<MutableList<Map<String, BindingState>>>()
        private val continueStatesStack = ArrayDeque<MutableList<Map<String, BindingState>>>()
        private val loopLabelsStack = ArrayDeque<String?>()

        private fun targetLoopIndex(label: String): Int {
            if (breakStatesStack.isEmpty()) return -1
            if (label.isEmpty()) return breakStatesStack.lastIndex
            for (i in loopLabelsStack.lastIndex downTo 0) {
                if (loopLabelsStack[i] == label) return i
            }
            return breakStatesStack.lastIndex
        }

        private fun explicitnessActiveForCurrentFile(): Boolean {
            if (!policy.anyRequired) return false
            if (policy.applyToDependencies || applicationFilePaths == null) return true
            return currentFilePath.isEmpty() || currentFilePath in applicationFilePaths
        }

        private fun isLiveAfterCurrentPoint(refName: String): Boolean {
            for (set in liveAfterStack) {
                if (refName in set) return true
            }
            return false
        }

        private fun xmmError(position: SourcePosition, code: String, summary: String, suggestion: String? = null): Nothing {
            val msg = buildString {
                append(code).append("  ").append(summary)
                if (suggestion != null) {
                    append("\nSuggested fix:\n    ").append(suggestion)
                }
            }
            throw SemanticException(position, msg)
        }

        fun verifyRoot(root: ASTNode) {
            when (root) {
                is ScriptNode -> {
                    val state = LinkedHashMap<String, BindingState>()
                    verifyStatementList(root.nodes, state)
                }
                is ModuleProgramNode -> {
                    val topState = LinkedHashMap<String, BindingState>()
                    for (file in root.files) {
                        currentFilePath = file.position.filename
                        for (decl in file.declarations) {
                            verifyDeclaration(decl, topState)
                        }
                    }
                    root.entryExpression?.let { expr ->
                        currentFilePath = expr.position.filename
                        verifyExpr(expr, topState, inSurrenderContext = false)
                    }
                }
                is KotlinFileNode -> {
                    currentFilePath = root.position.filename
                    val topState = LinkedHashMap<String, BindingState>()
                    for (decl in root.declarations) {
                        verifyDeclaration(decl, topState)
                    }
                }
                else -> {
                    val state = LinkedHashMap<String, BindingState>()
                    verifyExpr(root, state, inSurrenderContext = false)
                }
            }
        }

        private fun verifyDeclaration(node: ASTNode, enclosingState: MutableMap<String, BindingState>) {
            when (node) {
                is DeclarationsNode -> node.nodes.forEach { verifyDeclaration(it, enclosingState) }
                is ClassDeclarationNode -> {
                    node.declarations.forEach { verifyDeclaration(it, enclosingState) }
                }
                is ClassInstanceInitializerNode -> {
                    val savedTerm = pathTerminated
                    val savedTermLabel = terminatedByReturnLabel
                    pathTerminated = false
                    terminatedByReturnLabel = null
                    try {
                        val localState = copyState(enclosingState)
                        verifyBlock(node.block, localState)
                    } finally {
                        pathTerminated = savedTerm
                        terminatedByReturnLabel = savedTermLabel
                    }
                }
                is SecondaryConstructorNode -> {
                    val savedReclaim = reclaimDepth
                    val savedBorrow = borrowDepth
                    val savedLoop = loopDepth
                    val savedTerm = pathTerminated
                    val savedTermLabel = terminatedByReturnLabel
                    reclaimDepth = 0
                    borrowDepth = 0
                    loopDepth = 0
                    pathTerminated = false
                    terminatedByReturnLabel = null
                    try {
                        val localState = copyState(enclosingState)
                        for (p in node.valueParameters) {
                            val ref = p.transformedRefName ?: p.name
                            localState[ref] = BindingState(
                                refName = ref,
                                displayName = p.name,
                                isPrimitive = isPrimitiveType(p.declaredType ?: p.inferredType),
                                isSharedOrParam = true,
                                declReclaimDepth = 0,
                                declBorrowDepth = 0,
                                allocReclaimDepth = 0,
                                ownership = OwnershipKind.OWNED,
                            )
                        }
                        node.body?.let { verifyBlock(it, localState) }
                    } finally {
                        reclaimDepth = savedReclaim
                        borrowDepth = savedBorrow
                        loopDepth = savedLoop
                        pathTerminated = savedTerm
                        terminatedByReturnLabel = savedTermLabel
                    }
                }
                is FunctionDeclarationNode -> {
                    val savedReclaim = reclaimDepth
                    val savedBorrow = borrowDepth
                    val savedLoop = loopDepth
                    val savedTerm = pathTerminated
                    val savedTermLabel = terminatedByReturnLabel
                    reclaimDepth = 0
                    borrowDepth = 0
                    loopDepth = 0
                    pathTerminated = false
                    terminatedByReturnLabel = null
                    try {
                        val fnState = LinkedHashMap<String, BindingState>()
                        for (p in node.valueParameters) {
                            val ref = p.transformedRefName ?: p.name
                            fnState[ref] = BindingState(
                                refName = ref,
                                displayName = p.name,
                                isPrimitive = isPrimitiveType(p.declaredType ?: p.inferredType),
                                isSharedOrParam = true,
                                declReclaimDepth = 0,
                                declBorrowDepth = 0,
                                allocReclaimDepth = 0,
                                ownership = OwnershipKind.OWNED,
                            )
                        }
                        node.body?.let { verifyBlock(it, fnState) }
                    } finally {
                        reclaimDepth = savedReclaim
                        borrowDepth = savedBorrow
                        loopDepth = savedLoop
                        pathTerminated = savedTerm
                        terminatedByReturnLabel = savedTermLabel
                    }
                }
                is PropertyDeclarationNode -> {
                    verifyPropertyDecl(node, enclosingState, isTopLevel = true)
                }
                else -> verifyExpr(node, enclosingState, inSurrenderContext = false)
            }
        }

        private fun copyState(src: Map<String, BindingState>): LinkedHashMap<String, BindingState> =
            LinkedHashMap(src)

        private fun joinStates(
            a: Map<String, BindingState>,
            b: Map<String, BindingState>,
        ): LinkedHashMap<String, BindingState> {
            val out = LinkedHashMap<String, BindingState>()
            for ((ref, sa) in a) {
                val sb = b[ref]
                if (sb == null) {
                    out[ref] = sa
                } else {
                    val joinedOwnership = when {
                        sa.ownership == sb.ownership -> sa.ownership
                        sa.ownership == OwnershipKind.SURRENDERED || sb.ownership == OwnershipKind.SURRENDERED ||
                            sa.ownership == OwnershipKind.MAYBE_SURRENDERED || sb.ownership == OwnershipKind.MAYBE_SURRENDERED ->
                            OwnershipKind.MAYBE_SURRENDERED
                        sa.ownership == OwnershipKind.BORROWED || sb.ownership == OwnershipKind.BORROWED ->
                            OwnershipKind.BORROWED
                        else -> OwnershipKind.OWNED
                    }
                    out[ref] = sa.copy(
                        ownership = joinedOwnership,
                        allocReclaimDepth = maxOf(sa.allocReclaimDepth, sb.allocReclaimDepth),
                        borrowOriginDepth = maxOf(sa.borrowOriginDepth, sb.borrowOriginDepth),
                        activeBorrows = maxOf(sa.activeBorrows, sb.activeBorrows),
                        aliasRoots = sa.aliasRoots + sb.aliasRoots,
                        surrenderedAt = sa.surrenderedAt ?: sb.surrenderedAt,
                    )
                }
            }
            return out
        }

        private fun verifyBlock(block: BlockNode, state: MutableMap<String, BindingState>): ExprProvenance =
            verifyStatementList(block.statements, state)

        private fun verifyStatementList(
            stmts: List<ASTNode>,
            state: MutableMap<String, BindingState>,
        ): ExprProvenance {
            if (stmts.isEmpty()) return ExprProvenance.PRIMITIVE

            // Precompute exact backward live-after sets for every statement in this list
            val liveAfter = Array<Set<String>>(stmts.size) { emptySet() }
            val runningLive = LinkedHashSet<String>()
            for (i in stmts.lastIndex downTo 0) {
                liveAfter[i] = if (runningLive.isEmpty()) emptySet() else LinkedHashSet(runningLive)
                collectReferencedVars(stmts[i], runningLive)
            }

            var lastProv = ExprProvenance.PRIMITIVE
            var blockTerminated = false
            var blockTermLabel: String? = null
            for (i in stmts.indices) {
                liveAfterStack.addLast(liveAfter[i])
                try {
                    lastProv = verifyStmtOrExpr(stmts[i], state)
                } finally {
                    liveAfterStack.removeLast()
                }
                if (pathTerminated && !blockTerminated) {
                    blockTerminated = true
                    blockTermLabel = terminatedByReturnLabel
                }
            }
            if (blockTerminated) {
                pathTerminated = true
                terminatedByReturnLabel = blockTermLabel
            }
            return lastProv
        }

        private fun verifyStmtOrExpr(node: ASTNode, state: MutableMap<String, BindingState>): ExprProvenance =
            when (node) {
                is FunctionDeclarationNode,
                is ClassDeclarationNode,
                is DeclarationsNode,
                -> {
                    verifyDeclaration(node, state)
                    ExprProvenance.PRIMITIVE
                }
                is PropertyDeclarationNode -> {
                    verifyPropertyDecl(node, state, isTopLevel = false)
                    ExprProvenance.PRIMITIVE
                }
                is DestructuringDeclarationNode -> {
                    verifyPropertyDecl(node.holder, state, isTopLevel = false)
                    for (p in node.parts) {
                        verifyPropertyDecl(p, state, isTopLevel = false)
                    }
                    ExprProvenance.PRIMITIVE
                }
                else -> verifyExpr(node, state, inSurrenderContext = false)
            }

        private fun verifyPropertyDecl(
            node: PropertyDeclarationNode,
            state: MutableMap<String, BindingState>,
            isTopLevel: Boolean,
        ) {
            val initProv = if (node.initialValue != null) {
                verifyExpr(node.initialValue, state, inSurrenderContext = false)
            } else {
                ExprProvenance.PRIMITIVE
            }
            val ref = node.transformedRefName ?: node.name
            val prim = isPrimitiveType(node.declaredType ?: node.inferredType) ||
                (node.initialValue != null && initProv.isPrimitive && node.declaredType == null)

            if (!prim) {
                // Check explicit reclamation requirement when allocating temporary objects inside a loop
                if (explicitnessActiveForCurrentFile() &&
                    policy.requireExplicitReclaim &&
                    loopDepth > 0 &&
                    reclaimDepth == 0 &&
                    initProv.isFreshAllocation
                ) {
                    xmmError(
                        node.position,
                        "KOTL-XMM-102",
                        "Explicit reclamation boundary required for temporary allocation '${node.name}' inside loop",
                        "reclaim { val ${node.name} = ... }",
                    )
                }
                // Check explicit surrender when transferring an existing owned local into a new top-level/persistent binding
                if (isTopLevel &&
                    explicitnessActiveForCurrentFile() &&
                    policy.requireExplicitSurrender &&
                    initProv.directBindingRef != null &&
                    !initProv.isExplicitSurrender
                ) {
                    val src = state[initProv.directBindingRef]
                    if (src != null && !src.isPrimitive && src.ownership == OwnershipKind.OWNED) {
                        val fix = if (canLegallySurrender(src, state)) "surrender(${src.displayName})" else null
                        xmmError(
                            node.position,
                            "KOTL-XMM-101",
                            "Explicit ownership transfer required when storing '${src.displayName}' into '${node.name}'",
                            fix,
                        )
                    }
                }
            }

            val aliases = if (prim) {
                emptySet()
            } else {
                val roots = LinkedHashSet<String>()
                roots.addAll(initProv.aliasRoots)
                if (!initProv.isExplicitSurrender && initProv.directBindingRef != null) {
                    roots.add(initProv.directBindingRef)
                }
                roots
            }
            val allocDepth = if (prim) {
                0
            } else if (initProv.allocReclaimDepth > 0) {
                initProv.allocReclaimDepth
            } else if (initProv.isFreshAllocation) {
                reclaimDepth
            } else {
                0
            }
            state[ref] = BindingState(
                refName = ref,
                displayName = node.name,
                isPrimitive = prim,
                isSharedOrParam = isTopLevel,
                declReclaimDepth = if (isTopLevel) 0 else reclaimDepth,
                declBorrowDepth = if (isTopLevel) 0 else borrowDepth,
                allocReclaimDepth = allocDepth,
                ownership = if (!prim && initProv.borrowedDepth > 0) OwnershipKind.BORROWED else OwnershipKind.OWNED,
                borrowOriginDepth = if (prim) -1 else initProv.borrowedDepth,
                aliasRoots = aliases,
            )
        }

        private fun checkBindingUsable(refName: String, displayName: String, pos: SourcePosition, state: Map<String, BindingState>): BindingState? {
            val st = state[refName] ?: return null
            if (st.ownership == OwnershipKind.SURRENDERED || st.ownership == OwnershipKind.MAYBE_SURRENDERED) {
                val reason = if (st.ownership == OwnershipKind.MAYBE_SURRENDERED) {
                    "may have been surrendered on a preceding branch"
                } else {
                    "was already surrendered"
                }
                xmmError(
                    pos,
                    "KOTL-XMM-206",
                    "Cannot use '$displayName': binding $reason and has not been reassigned",
                )
            }
            return st
        }

        private fun canLegallySurrender(binding: BindingState, state: Map<String, BindingState>): Boolean {
            if (binding.isPrimitive) return true
            if (binding.ownership != OwnershipKind.OWNED) return false
            if (binding.activeBorrows > 0) return false
            return findSurvivingLiveAlias(binding.refName, state) == null
        }

        private fun findSurvivingLiveAlias(targetRef: String, state: Map<String, BindingState>): BindingState? {
            for ((aliasRef, aliasState) in state) {
                if (aliasRef == targetRef) continue
                if (aliasState.isPrimitive) continue
                if (aliasState.ownership == OwnershipKind.SURRENDERED) continue
                if (targetRef in aliasState.aliasRoots && isLiveAfterCurrentPoint(aliasRef)) {
                    return aliasState
                }
            }
            return null
        }

        private fun performSurrender(
            argNode: ASTNode,
            callPos: SourcePosition,
            state: MutableMap<String, BindingState>,
        ): Pair<BindingState?, ExprProvenance> {
            // Restrict surrender operand to identifiable local/param ownership locations (XMM §5)
            val varRef = argNode as? VariableReferenceNode
            if (varRef == null || varRef.ownerRef != null) {
                xmmError(
                    argNode.position,
                    "KOTL-XMM-205",
                    "surrender() operand must be an identifiable local or parameter binding; partial moves from fields or collection elements are not supported",
                )
            }
            val refName = varRef.transformedRefName ?: varRef.variableName
            val existing = state[refName]
            if (existing == null) {
                // Global or untracked primitive/immutable value
                val prim = isExprPrimitive(varRef)
                if (!prim && varRef.isGlobal) {
                    xmmError(
                        argNode.position,
                        "KOTL-XMM-205",
                        "Cannot surrender top-level/global storage '${varRef.variableName}' directly",
                    )
                }
                return null to ExprProvenance(
                    isPrimitive = prim,
                    allocReclaimDepth = 0,
                    isExplicitSurrender = true,
                )
            }

            if (existing.ownership == OwnershipKind.BORROWED) {
                xmmError(
                    argNode.position,
                    "KOTL-XMM-203",
                    "Cannot surrender borrowed reference '${existing.displayName}': a borrow does not carry transferable ownership",
                )
            }
            if (existing.ownership == OwnershipKind.SURRENDERED || existing.ownership == OwnershipKind.MAYBE_SURRENDERED) {
                xmmError(
                    argNode.position,
                    "KOTL-XMM-206",
                    "Cannot surrender '${existing.displayName}': binding is not definitely owned (already or conditionally surrendered)",
                )
            }
            if (existing.activeBorrows > 0) {
                xmmError(
                    argNode.position,
                    "KOTL-XMM-204",
                    "Cannot surrender '${existing.displayName}' while an active borrow references its storage",
                )
            }

            // Last-use liveness check: reject only if an alias derived from this binding remains LIVE after surrender!
            if (!existing.isPrimitive) {
                val liveAlias = findSurvivingLiveAlias(refName, state)
                if (liveAlias != null) {
                    xmmError(
                        argNode.position,
                        "KOTL-XMM-207",
                        "Cannot surrender '${existing.displayName}' while surviving alias '${liveAlias.displayName}' remains live",
                    )
                }
            }

            // Relinquish ownership on the original binding immediately
            state[refName] = existing.copy(
                ownership = OwnershipKind.SURRENDERED,
                surrenderedAt = callPos,
            )

            val prov = ExprProvenance(
                isPrimitive = existing.isPrimitive,
                allocReclaimDepth = existing.allocReclaimDepth,
                borrowedDepth = -1,
                directBindingRef = refName,
                aliasRoots = emptySet(),
                isExplicitSurrender = true,
                fromReclaimLocalBinding = existing.allocReclaimDepth > 0,
            )
            return existing to prov
        }

        private fun checkEscapeToOuterTarget(
            targetDeclReclaimDepth: Int,
            targetDeclBorrowDepth: Int,
            targetDisplay: String,
            rhs: ExprProvenance,
            pos: SourcePosition,
        ) {
            if (rhs.isPrimitive) return
            if (rhs.borrowedDepth > 0 && rhs.borrowedDepth > targetDeclBorrowDepth) {
                xmmError(
                    pos,
                    "KOTL-XMM-202",
                    "Borrowed reference cannot escape its borrow scope into '$targetDisplay'",
                )
            }
            if (rhs.allocReclaimDepth > targetDeclReclaimDepth) {
                xmmError(
                    pos,
                    "KOTL-XMM-201",
                    "Value allocated within reclaim scope cannot escape into outer storage '$targetDisplay'",
                )
            }
        }

        private fun mergeConservativeReturnProvenance(
            provs: List<ExprProvenance>,
            recvProv: ExprProvenance? = null,
        ): ExprProvenance {
            var maxReclaim = reclaimDepth
            var maxBorrow = -1
            val roots = LinkedHashSet<String>()
            var fromReclaimLocal = false

            fun absorb(p: ExprProvenance?) {
                if (p == null || p.isPrimitive) return
                maxReclaim = maxOf(maxReclaim, p.allocReclaimDepth)
                maxBorrow = maxOf(maxBorrow, p.borrowedDepth)
                if (!p.isExplicitSurrender) {
                    roots.addAll(p.aliasRoots)
                    p.directBindingRef?.let { roots.add(it) }
                }
                if (p.fromReclaimLocalBinding || (p.allocReclaimDepth > 0 && p.directBindingRef != null)) {
                    fromReclaimLocal = true
                }
            }

            absorb(recvProv)
            for (p in provs) {
                absorb(p)
            }

            return ExprProvenance(
                isPrimitive = false,
                allocReclaimDepth = maxReclaim,
                borrowedDepth = maxBorrow,
                aliasRoots = roots,
                isFreshAllocation = true,
                fromReclaimLocalBinding = fromReclaimLocal,
            )
        }

        private fun verifyExpr(
            node: ASTNode?,
            state: MutableMap<String, BindingState>,
            inSurrenderContext: Boolean,
        ): ExprProvenance {
            if (node == null) return ExprProvenance.PRIMITIVE
            return when (node) {
                is VariableReferenceNode -> {
                    val ref = node.transformedRefName ?: node.variableName
                    val st = checkBindingUsable(ref, node.variableName, node.position, state)
                    if (st != null) {
                        ExprProvenance(
                            isPrimitive = st.isPrimitive,
                            allocReclaimDepth = st.allocReclaimDepth,
                            borrowedDepth = if (st.ownership == OwnershipKind.BORROWED) st.borrowOriginDepth else -1,
                            directBindingRef = ref,
                            aliasRoots = st.aliasRoots + ref,
                            isExplicitBorrowParam = st.ownership == OwnershipKind.BORROWED,
                            fromReclaimLocalBinding = st.allocReclaimDepth > 0,
                        )
                    } else {
                        ExprProvenance(
                            isPrimitive = isExprPrimitive(node),
                            allocReclaimDepth = 0,
                        )
                    }
                }

                is BlockNode -> verifyBlock(node, state)

                is AssignmentNode -> verifyAssignment(node, state)

                is FunctionCallNode -> verifyFunctionCall(node, state, inSurrenderContext)

                is NavigationNode -> {
                    val subjProv = verifyExpr(node.subject, state, inSurrenderContext = false)
                    val memPrim = isExprPrimitive(node)
                    if (memPrim) {
                        ExprProvenance.PRIMITIVE
                    } else {
                        ExprProvenance(
                            isPrimitive = false,
                            allocReclaimDepth = subjProv.allocReclaimDepth,
                            borrowedDepth = subjProv.borrowedDepth,
                            directBindingRef = null,
                            aliasRoots = subjProv.aliasRoots,
                            fromReclaimLocalBinding = subjProv.fromReclaimLocalBinding,
                        )
                    }
                }

                is IndexOpNode -> {
                    val subjProv = verifyExpr(node.subject, state, inSurrenderContext = false)
                    node.arguments.forEach { verifyExpr(it, state, inSurrenderContext = false) }
                    if (isExprPrimitive(node)) {
                        ExprProvenance.PRIMITIVE
                    } else {
                        ExprProvenance(
                            isPrimitive = false,
                            allocReclaimDepth = subjProv.allocReclaimDepth,
                            borrowedDepth = subjProv.borrowedDepth,
                            aliasRoots = subjProv.aliasRoots,
                            fromReclaimLocalBinding = subjProv.fromReclaimLocalBinding,
                        )
                    }
                }

                is BinaryOpNode -> {
                    verifyExpr(node.node1, state, inSurrenderContext = false)
                    verifyExpr(node.node2, state, inSurrenderContext = false)
                    if (isExprPrimitive(node)) ExprProvenance.PRIMITIVE
                    else ExprProvenance(isPrimitive = false, allocReclaimDepth = reclaimDepth, isFreshAllocation = true)
                }

                is UnaryOpNode -> {
                    val inner = verifyExpr(node.node, state, inSurrenderContext = false)
                    if (node.operator == "!!") inner else if (isExprPrimitive(node)) ExprProvenance.PRIMITIVE else inner
                }

                is ElvisOpNode -> {
                    val p1 = verifyExpr(node.primaryNode, state, inSurrenderContext = false)
                    val savedTerm = pathTerminated
                    val savedTermLabel = terminatedByReturnLabel
                    val branchState = copyState(state)
                    pathTerminated = false
                    terminatedByReturnLabel = null
                    val p2 = verifyExpr(node.fallbackNode, branchState, inSurrenderContext = false)
                    val fallbackTerminated = pathTerminated
                    pathTerminated = savedTerm
                    terminatedByReturnLabel = savedTermLabel
                    if (!fallbackTerminated) {
                        val joined = joinStates(state, branchState)
                        state.clear()
                        state.putAll(joined)
                    }
                    if (fallbackTerminated) {
                        p1
                    } else {
                        ExprProvenance(
                            isPrimitive = p1.isPrimitive && p2.isPrimitive,
                            allocReclaimDepth = maxOf(p1.allocReclaimDepth, p2.allocReclaimDepth),
                            borrowedDepth = maxOf(p1.borrowedDepth, p2.borrowedDepth),
                            aliasRoots = p1.aliasRoots + p2.aliasRoots,
                            isFreshAllocation = p1.isFreshAllocation || p2.isFreshAllocation,
                            fromReclaimLocalBinding = p1.fromReclaimLocalBinding || p2.fromReclaimLocalBinding,
                        )
                    }
                }

                is AsOpNode -> {
                    val inner = verifyExpr(node.expression, state, inSurrenderContext = false)
                    if (isPrimitiveType(node.type)) ExprProvenance.PRIMITIVE else inner
                }

                is InfixFunctionCallNode -> {
                    val lowered = node.call
                    if (lowered != null) {
                        val res = verifyFunctionCall(lowered, state, inSurrenderContext)
                        if (isExprPrimitive(node)) ExprProvenance.PRIMITIVE else res
                    } else {
                        val p1 = verifyExpr(node.node1, state, inSurrenderContext = false)
                        val p2 = verifyExpr(node.node2, state, inSurrenderContext = false)
                        if (isExprPrimitive(node)) ExprProvenance.PRIMITIVE
                        else mergeConservativeReturnProvenance(listOf(p1, p2))
                    }
                }

                is IfNode -> {
                    verifyExpr(node.condition, state, inSurrenderContext = false)
                    val savedTerm = pathTerminated
                    val savedTermLabel = terminatedByReturnLabel

                    val trueState = copyState(state)
                    pathTerminated = false
                    terminatedByReturnLabel = null
                    val pTrue = verifyExpr(node.trueBlock, trueState, inSurrenderContext = false)
                    val trueTerminated = pathTerminated
                    val trueTermLabel = terminatedByReturnLabel

                    val falseState = copyState(state)
                    pathTerminated = false
                    terminatedByReturnLabel = null
                    val pFalse = if (node.falseBlock != null) {
                        verifyExpr(node.falseBlock, falseState, inSurrenderContext = false)
                    } else {
                        ExprProvenance.PRIMITIVE
                    }
                    val falseTerminated = pathTerminated
                    val falseTermLabel = terminatedByReturnLabel

                    when {
                        trueTerminated && falseTerminated -> {
                            val joined = joinStates(trueState, falseState)
                            state.clear()
                            state.putAll(joined)
                            pathTerminated = true
                            terminatedByReturnLabel = if (trueTermLabel == falseTermLabel) trueTermLabel else null
                        }
                        trueTerminated -> {
                            state.clear()
                            state.putAll(falseState)
                            pathTerminated = savedTerm
                            terminatedByReturnLabel = savedTermLabel
                        }
                        falseTerminated -> {
                            state.clear()
                            state.putAll(trueState)
                            pathTerminated = savedTerm
                            terminatedByReturnLabel = savedTermLabel
                        }
                        else -> {
                            val joined = joinStates(trueState, falseState)
                            state.clear()
                            state.putAll(joined)
                            pathTerminated = savedTerm
                            terminatedByReturnLabel = savedTermLabel
                        }
                    }

                    when {
                        trueTerminated && !falseTerminated -> pFalse
                        !trueTerminated && falseTerminated -> pTrue
                        else -> ExprProvenance(
                            isPrimitive = pTrue.isPrimitive && pFalse.isPrimitive,
                            allocReclaimDepth = maxOf(pTrue.allocReclaimDepth, pFalse.allocReclaimDepth),
                            borrowedDepth = maxOf(pTrue.borrowedDepth, pFalse.borrowedDepth),
                            aliasRoots = pTrue.aliasRoots + pFalse.aliasRoots,
                            isFreshAllocation = pTrue.isFreshAllocation || pFalse.isFreshAllocation,
                            fromReclaimLocalBinding = pTrue.fromReclaimLocalBinding || pFalse.fromReclaimLocalBinding,
                        )
                    }
                }

                is WhenNode -> {
                    node.subject?.let { subj ->
                        val sProv = verifyExpr(subj.value, state, inSurrenderContext = false)
                        subj.valueTransformedRefName?.let { sRef ->
                            val prim = isPrimitiveType(subj.declaredType ?: subj.type) || sProv.isPrimitive
                            state[sRef] = BindingState(
                                refName = sRef,
                                displayName = subj.valueName ?: "<when-subject>",
                                isPrimitive = prim,
                                isSharedOrParam = false,
                                declReclaimDepth = reclaimDepth,
                                declBorrowDepth = borrowDepth,
                                allocReclaimDepth = if (prim) 0 else sProv.allocReclaimDepth,
                                ownership = if (!prim && sProv.borrowedDepth > 0) OwnershipKind.BORROWED else OwnershipKind.OWNED,
                                borrowOriginDepth = if (prim) -1 else sProv.borrowedDepth,
                                aliasRoots = sProv.aliasRoots,
                            )
                        }
                    }
                    val savedTerm = pathTerminated
                    val savedTermLabel = terminatedByReturnLabel
                    val liveBranchStates = ArrayList<Map<String, BindingState>>()
                    val allBranchStates = ArrayList<Map<String, BindingState>>()
                    var hasElse = false
                    var mergedProv: ExprProvenance? = null
                    var allTermLabel: String? = null
                    var firstTerm = true
                    for (entry in node.entries) {
                        if (entry.conditions.isEmpty()) hasElse = true
                        val bState = copyState(state)
                        pathTerminated = false
                        terminatedByReturnLabel = null
                        for (c in entry.conditions) {
                            verifyExpr(c.expression, bState, inSurrenderContext = false)
                        }
                        val bp = verifyExpr(entry.body, bState, inSurrenderContext = false)
                        allBranchStates += bState
                        if (!pathTerminated) {
                            liveBranchStates += bState
                            mergedProv = if (mergedProv == null) bp else ExprProvenance(
                                isPrimitive = mergedProv.isPrimitive && bp.isPrimitive,
                                allocReclaimDepth = maxOf(mergedProv.allocReclaimDepth, bp.allocReclaimDepth),
                                borrowedDepth = maxOf(mergedProv.borrowedDepth, bp.borrowedDepth),
                                aliasRoots = mergedProv.aliasRoots + bp.aliasRoots,
                                isFreshAllocation = mergedProv.isFreshAllocation || bp.isFreshAllocation,
                                fromReclaimLocalBinding = mergedProv.fromReclaimLocalBinding || bp.fromReclaimLocalBinding,
                            )
                        } else {
                            if (firstTerm) {
                                allTermLabel = terminatedByReturnLabel
                                firstTerm = false
                            } else if (allTermLabel != terminatedByReturnLabel) {
                                allTermLabel = null
                            }
                        }
                    }
                    if (!hasElse) liveBranchStates += copyState(state)
                    if (liveBranchStates.isNotEmpty()) {
                        var acc = copyState(liveBranchStates[0])
                        for (i in 1 until liveBranchStates.size) {
                            acc = joinStates(acc, liveBranchStates[i])
                        }
                        state.clear()
                        state.putAll(acc)
                        pathTerminated = savedTerm
                        terminatedByReturnLabel = savedTermLabel
                    } else {
                        if (allBranchStates.isNotEmpty()) {
                            var acc = copyState(allBranchStates[0])
                            for (i in 1 until allBranchStates.size) {
                                acc = joinStates(acc, allBranchStates[i])
                            }
                            state.clear()
                            state.putAll(acc)
                        }
                        pathTerminated = true
                        terminatedByReturnLabel = allTermLabel
                    }
                    mergedProv ?: ExprProvenance.PRIMITIVE
                }

                is WhileNode -> verifyLoop(condition = node.condition, body = node.body, postCondition = false, label = node.label?.label, state = state)
                is DoWhileNode -> verifyLoop(condition = node.condition, body = node.body, postCondition = true, label = node.label?.label, state = state)
                is ForNode -> {
                    verifyExpr(node.subject, state, inSurrenderContext = false)
                    val preKeys = state.keys.toSet()
                    val savedTerm = pathTerminated
                    val savedTermLabel = terminatedByReturnLabel

                    val loopRefs = LinkedHashSet<String>()
                    collectReferencedVars(node.body, loopRefs)
                    val backEdgeLive = loopRefs.filterTo(LinkedHashSet()) { it in preKeys }

                    val breakStates = ArrayList<Map<String, BindingState>>()
                    val continueStates = ArrayList<Map<String, BindingState>>()

                    fun bindLoopVars(target: MutableMap<String, BindingState>) {
                        for (v in node.variables) {
                            val ref = v.transformedRefName ?: v.name
                            val prim = isPrimitiveType(v.declaredType ?: v.inferredType)
                            target[ref] = BindingState(
                                refName = ref,
                                displayName = v.name,
                                isPrimitive = prim,
                                isSharedOrParam = false,
                                declReclaimDepth = reclaimDepth,
                                declBorrowDepth = borrowDepth,
                                allocReclaimDepth = if (prim) 0 else reclaimDepth,
                                ownership = OwnershipKind.OWNED,
                            )
                        }
                    }

                    loopDepth++
                    liveAfterStack.addLast(backEdgeLive)
                    breakStatesStack.addLast(breakStates)
                    continueStatesStack.addLast(continueStates)
                    loopLabelsStack.addLast(node.label?.label)
                    try {
                        val headerState = copyState(state)
                        val iter1 = copyState(headerState)
                        bindLoopVars(iter1)
                        pathTerminated = false
                        terminatedByReturnLabel = null
                        verifyExpr(node.body, iter1, inSurrenderContext = false)
                        val bodyEndedNormally = !pathTerminated

                        val backEdgeCandidates = ArrayList<Map<String, BindingState>>()
                        if (bodyEndedNormally) backEdgeCandidates += iter1
                        backEdgeCandidates.addAll(continueStates)

                        var postHeaderState = headerState
                        if (backEdgeCandidates.isNotEmpty()) {
                            var backEdge = copyState(backEdgeCandidates[0])
                            for (i in 1 until backEdgeCandidates.size) {
                                backEdge = joinStates(backEdge, backEdgeCandidates[i])
                            }
                            val iter2Header = joinStates(headerState, backEdge)
                            val changedOnBackEdge = preKeys.any { k -> headerState[k] != iter2Header[k] }
                            if (changedOnBackEdge) {
                                val iter2 = copyState(iter2Header)
                                bindLoopVars(iter2)
                                pathTerminated = false
                                terminatedByReturnLabel = null
                                verifyExpr(node.body, iter2, inSurrenderContext = false)
                                val pass2EndedNormally = !pathTerminated
                                val pass2BackEdges = ArrayList<Map<String, BindingState>>()
                                if (pass2EndedNormally) pass2BackEdges += iter2
                                pass2BackEdges.addAll(continueStates)
                                if (pass2BackEdges.isNotEmpty()) {
                                    var acc2 = copyState(pass2BackEdges[0])
                                    for (i in 1 until pass2BackEdges.size) {
                                        acc2 = joinStates(acc2, pass2BackEdges[i])
                                    }
                                    postHeaderState = joinStates(iter2Header, acc2)
                                } else {
                                    postHeaderState = iter2Header
                                }
                            } else {
                                postHeaderState = iter2Header
                            }
                        }

                        val exitStates = ArrayList<Map<String, BindingState>>()
                        exitStates += postHeaderState
                        exitStates.addAll(breakStates)
                        var out = copyState(exitStates[0])
                        for (i in 1 until exitStates.size) {
                            out = joinStates(out, exitStates[i])
                        }
                        state.clear()
                        for (k in preKeys) {
                            out[k]?.let { state[k] = it }
                        }
                        pathTerminated = savedTerm
                        terminatedByReturnLabel = savedTermLabel
                    } finally {
                        loopLabelsStack.removeLast()
                        continueStatesStack.removeLast()
                        breakStatesStack.removeLast()
                        liveAfterStack.removeLast()
                        loopDepth--
                    }
                    ExprProvenance.PRIMITIVE
                }

                is TryNode -> {
                    val savedTerm = pathTerminated
                    val savedTermLabel = terminatedByReturnLabel

                    val preTry = copyState(state)
                    val mainState = copyState(state)

                    val catchAndFinallyRefs = LinkedHashSet<String>()
                    for (c in node.catchBlocks) {
                        collectReferencedVars(c.block, catchAndFinallyRefs)
                    }
                    collectReferencedVars(node.finallyBlock, catchAndFinallyRefs)

                    val finallyRefs = LinkedHashSet<String>()
                    collectReferencedVars(node.finallyBlock, finallyRefs)

                    pathTerminated = false
                    terminatedByReturnLabel = null
                    liveAfterStack.addLast(catchAndFinallyRefs)
                    val mainProv = try {
                        verifyBlock(node.mainBlock, mainState)
                    } finally {
                        liveAfterStack.removeLast()
                    }
                    val mainTerminated = pathTerminated
                    val mainTermLabel = terminatedByReturnLabel

                    // Exception could occur at ANY point in try; failure does NOT restore surrendered bindings (XMM §6)!
                    val failState = joinStates(preTry, mainState)
                    val liveExitStates = ArrayList<Map<String, BindingState>>()
                    val allExitStates = ArrayList<Map<String, BindingState>>()
                    if (!mainTerminated) {
                        liveExitStates += mainState
                    }
                    allExitStates += mainState

                    var allTerm = mainTerminated
                    var commonTermLabel = mainTermLabel

                    for (c in node.catchBlocks) {
                        val cState = copyState(failState)
                        c.valueTransformedRefName?.let { cRef ->
                            cState[cRef] = BindingState(
                                refName = cRef,
                                displayName = c.valueName,
                                isPrimitive = false,
                                isSharedOrParam = false,
                                declReclaimDepth = reclaimDepth,
                                declBorrowDepth = borrowDepth,
                                allocReclaimDepth = reclaimDepth,
                                ownership = OwnershipKind.OWNED,
                            )
                        }
                        pathTerminated = false
                        terminatedByReturnLabel = null
                        liveAfterStack.addLast(finallyRefs)
                        try {
                            verifyBlock(c.block, cState)
                        } finally {
                            liveAfterStack.removeLast()
                        }
                        allExitStates += cState
                        if (!pathTerminated) {
                            liveExitStates += cState
                            allTerm = false
                        } else if (allTerm && commonTermLabel != terminatedByReturnLabel) {
                            commonTermLabel = null
                        }
                    }

                    var afterTry = if (liveExitStates.isNotEmpty()) {
                        var acc = copyState(liveExitStates[0])
                        for (i in 1 until liveExitStates.size) {
                            acc = joinStates(acc, liveExitStates[i])
                        }
                        acc
                    } else {
                        var acc = copyState(allExitStates[0])
                        for (i in 1 until allExitStates.size) {
                            acc = joinStates(acc, allExitStates[i])
                        }
                        acc
                    }

                    var finallyTerminated = false
                    var finallyTermLabel: String? = null
                    if (node.finallyBlock != null) {
                        var finallyEntry = copyState(failState)
                        for (es in allExitStates) {
                            finallyEntry = joinStates(finallyEntry, es)
                        }
                        if (finallyEntry == afterTry) {
                            pathTerminated = false
                            terminatedByReturnLabel = null
                            verifyBlock(node.finallyBlock, afterTry)
                            finallyTerminated = pathTerminated
                            finallyTermLabel = terminatedByReturnLabel
                        } else {
                            pathTerminated = false
                            terminatedByReturnLabel = null
                            verifyBlock(node.finallyBlock, finallyEntry)
                            finallyTerminated = pathTerminated
                            finallyTermLabel = terminatedByReturnLabel
                            if (!finallyTerminated && liveExitStates.isNotEmpty()) {
                                pathTerminated = false
                                terminatedByReturnLabel = null
                                verifyBlock(node.finallyBlock, afterTry)
                            }
                        }
                    }

                    state.clear()
                    for (k in preTry.keys) {
                        afterTry[k]?.let { state[k] = it }
                    }
                    if (finallyTerminated) {
                        pathTerminated = true
                        terminatedByReturnLabel = finallyTermLabel
                    } else if (allTerm) {
                        pathTerminated = true
                        terminatedByReturnLabel = commonTermLabel
                    } else {
                        pathTerminated = savedTerm
                        terminatedByReturnLabel = savedTermLabel
                    }
                    mainProv
                }

                is ReturnNode -> {
                    val retProv = verifyExpr(node.value, state, inSurrenderContext = false)
                    if (!retProv.isPrimitive) {
                        if (retProv.borrowedDepth > 0) {
                            xmmError(
                                node.position,
                                "KOTL-XMM-202",
                                "Borrowed reference cannot escape its borrow scope via return",
                            )
                        }
                        if (reclaimDepth > 0 && retProv.allocReclaimDepth > 0) {
                            xmmError(
                                node.position,
                                "KOTL-XMM-201",
                                "Value allocated inside reclaim scope cannot escape via early return",
                            )
                        }
                    }
                    pathTerminated = true
                    terminatedByReturnLabel = node.returnToLabel.ifEmpty { null }
                    ExprProvenance.PRIMITIVE
                }

                is ThrowNode -> {
                    verifyExpr(node.value, state, inSurrenderContext = false)
                    pathTerminated = true
                    terminatedByReturnLabel = null
                    ExprProvenance.PRIMITIVE
                }

                is BreakNode -> {
                    val idx = targetLoopIndex(node.returnToLabel)
                    if (idx >= 0) {
                        breakStatesStack[idx].add(copyState(state))
                    }
                    pathTerminated = true
                    terminatedByReturnLabel = null
                    ExprProvenance.PRIMITIVE
                }

                is ContinueNode -> {
                    val idx = targetLoopIndex(node.returnToLabel)
                    if (idx >= 0) {
                        continueStatesStack[idx].add(copyState(state))
                    }
                    pathTerminated = true
                    terminatedByReturnLabel = null
                    ExprProvenance.PRIMITIVE
                }

                is LambdaLiteralNode -> verifyEscapingOrNestedLambda(node, state)

                is StringNode -> {
                    node.nodes.forEach { verifyExpr(it, state, inSurrenderContext = false) }
                    ExprProvenance(isPrimitive = false, allocReclaimDepth = reclaimDepth, isFreshAllocation = node.nodes.size > 1)
                }

                is CallableReferenceNode -> {
                    verifyExpr(node.boundReceiver, state, inSurrenderContext = false)
                    ExprProvenance.OUTER_OWNED
                }

                else -> ExprProvenance(isPrimitive = isExprPrimitive(node))
            }
        }

        private fun verifyLoop(
            condition: ASTNode,
            body: ASTNode?,
            postCondition: Boolean,
            label: String?,
            state: MutableMap<String, BindingState>,
        ): ExprProvenance {
            val preKeys = state.keys.toSet()
            val savedTerm = pathTerminated
            val savedTermLabel = terminatedByReturnLabel

            val loopRefs = LinkedHashSet<String>()
            collectReferencedVars(condition, loopRefs)
            collectReferencedVars(body, loopRefs)
            val backEdgeLive = loopRefs.filterTo(LinkedHashSet()) { it in preKeys }

            val breakStates = ArrayList<Map<String, BindingState>>()
            val continueStates = ArrayList<Map<String, BindingState>>()

            loopDepth++
            liveAfterStack.addLast(backEdgeLive)
            breakStatesStack.addLast(breakStates)
            continueStatesStack.addLast(continueStates)
            loopLabelsStack.addLast(label)
            try {
                val headerState = copyState(state)
                if (!postCondition) {
                    pathTerminated = false
                    terminatedByReturnLabel = null
                    verifyExpr(condition, headerState, inSurrenderContext = false)
                }

                val bodyState = copyState(headerState)
                pathTerminated = false
                terminatedByReturnLabel = null
                verifyExpr(body, bodyState, inSurrenderContext = false)
                val bodyEndedNormally = !pathTerminated

                val backEdgeCandidates = ArrayList<Map<String, BindingState>>()
                if (bodyEndedNormally) backEdgeCandidates += bodyState
                backEdgeCandidates.addAll(continueStates)

                var backEdgeState: LinkedHashMap<String, BindingState>? = null
                if (backEdgeCandidates.isNotEmpty()) {
                    var acc = copyState(backEdgeCandidates[0])
                    for (i in 1 until backEdgeCandidates.size) {
                        acc = joinStates(acc, backEdgeCandidates[i])
                    }
                    if (postCondition) {
                        pathTerminated = false
                        terminatedByReturnLabel = null
                        verifyExpr(condition, acc, inSurrenderContext = false)
                    }
                    backEdgeState = acc
                }

                var postHeaderState = headerState
                if (backEdgeState != null) {
                    val iter2Header = joinStates(headerState, backEdgeState)
                    val changedOnBackEdge = preKeys.any { k -> headerState[k] != iter2Header[k] }
                    if (changedOnBackEdge) {
                        val pass2CondState = copyState(iter2Header)
                        if (!postCondition) {
                            pathTerminated = false
                            terminatedByReturnLabel = null
                            verifyExpr(condition, pass2CondState, inSurrenderContext = false)
                        }
                        val pass2Body = copyState(pass2CondState)
                        pathTerminated = false
                        terminatedByReturnLabel = null
                        verifyExpr(body, pass2Body, inSurrenderContext = false)
                        val pass2EndedNormally = !pathTerminated
                        val pass2BackEdges = ArrayList<Map<String, BindingState>>()
                        if (pass2EndedNormally) pass2BackEdges += pass2Body
                        pass2BackEdges.addAll(continueStates)
                        if (pass2BackEdges.isNotEmpty()) {
                            var acc2 = copyState(pass2BackEdges[0])
                            for (i in 1 until pass2BackEdges.size) {
                                acc2 = joinStates(acc2, pass2BackEdges[i])
                            }
                            if (postCondition) {
                                pathTerminated = false
                                terminatedByReturnLabel = null
                                verifyExpr(condition, acc2, inSurrenderContext = false)
                            }
                            postHeaderState = joinStates(iter2Header, acc2)
                        } else {
                            postHeaderState = iter2Header
                        }
                    } else {
                        postHeaderState = iter2Header
                    }
                }

                val exitStates = ArrayList<Map<String, BindingState>>()
                if (!postCondition) {
                    exitStates += postHeaderState
                } else if (backEdgeState != null) {
                    exitStates += postHeaderState
                }
                exitStates.addAll(breakStates)

                if (exitStates.isNotEmpty()) {
                    var out = copyState(exitStates[0])
                    for (i in 1 until exitStates.size) {
                        out = joinStates(out, exitStates[i])
                    }
                    state.clear()
                    for (k in preKeys) {
                        out[k]?.let { state[k] = it }
                    }
                    pathTerminated = savedTerm
                    terminatedByReturnLabel = savedTermLabel
                } else {
                    pathTerminated = true
                    terminatedByReturnLabel = null
                }
            } finally {
                loopLabelsStack.removeLast()
                continueStatesStack.removeLast()
                breakStatesStack.removeLast()
                liveAfterStack.removeLast()
                loopDepth--
            }
            return ExprProvenance.PRIMITIVE
        }

        private fun verifyEscapingOrNestedLambda(
            lambda: LambdaLiteralNode,
            state: MutableMap<String, BindingState>,
        ): ExprProvenance {
            // Non-XMM lambda: check any captured variable is usable, not escaping borrow/reclaim, and honors explicit surrender if policy requires
            val params = lambda.declaredValueParameters.ifEmpty { listOfNotNull(lambda.valueParameterIt) }
            val paramRefs = params.map { it.transformedRefName ?: it.name }.toSet()
            val bodyRefs = LinkedHashSet<String>()
            collectReferencedVars(lambda.body, bodyRefs)
            val capturedRefs = LinkedHashSet<String>()
            capturedRefs.addAll(lambda.accessedRefs?.properties.orEmpty())
            for (r in bodyRefs) {
                if (r in state && r !in paramRefs) capturedRefs.add(r)
            }

            var maxReclaim = reclaimDepth
            var fromReclaimLocal = false
            val capAliasRoots = LinkedHashSet<String>()
            for (capRef in capturedRefs) {
                val st = state[capRef] ?: continue
                checkBindingUsable(capRef, st.displayName, lambda.position, state)
                if (!st.isPrimitive) {
                    if (st.ownership == OwnershipKind.BORROWED) {
                        xmmError(
                            lambda.position,
                            "KOTL-XMM-202",
                            "Closure cannot capture borrowed reference '${st.displayName}' beyond its borrow scope",
                        )
                    }
                    if (st.allocReclaimDepth > 0) {
                        maxReclaim = maxOf(maxReclaim, st.allocReclaimDepth)
                        fromReclaimLocal = true
                        xmmError(
                            lambda.position,
                            "KOTL-XMM-201",
                            "Closure cannot capture reclaim-scoped value '${st.displayName}'",
                        )
                    }
                    capAliasRoots.addAll(st.aliasRoots)
                    capAliasRoots.add(capRef)
                    if (explicitnessActiveForCurrentFile() &&
                        policy.requireExplicitSurrender &&
                        st.ownership == OwnershipKind.OWNED &&
                        !lambda.allowNonLocalReturn
                    ) {
                        xmmError(
                            lambda.position,
                            "KOTL-XMM-101",
                            "Explicit ownership control required for escaping closure capturing '${st.displayName}'",
                        )
                    }
                }
            }
            val savedTerm = pathTerminated
            val savedTermLabel = terminatedByReturnLabel
            pathTerminated = false
            terminatedByReturnLabel = null
            try {
                val lamState = copyState(state)
                for (p in params) {
                    val ref = p.transformedRefName ?: p.name
                    lamState[ref] = BindingState(
                        refName = ref,
                        displayName = p.name,
                        isPrimitive = isPrimitiveType(p.declaredType ?: p.inferredType),
                        isSharedOrParam = true,
                        declReclaimDepth = reclaimDepth,
                        declBorrowDepth = borrowDepth,
                        allocReclaimDepth = reclaimDepth,
                        ownership = OwnershipKind.OWNED,
                    )
                }
                verifyBlock(lambda.body, lamState)
            } finally {
                pathTerminated = savedTerm
                terminatedByReturnLabel = savedTermLabel
            }
            return ExprProvenance(
                isPrimitive = false,
                allocReclaimDepth = maxReclaim,
                aliasRoots = capAliasRoots,
                isFreshAllocation = true,
                fromReclaimLocalBinding = fromReclaimLocal,
            )
        }

        private fun verifyAssignment(
            node: AssignmentNode,
            state: MutableMap<String, BindingState>,
        ): ExprProvenance {
            val rhs = verifyExpr(node.value, state, inSurrenderContext = false)
            when (val subj = node.subject) {
                is VariableReferenceNode -> {
                    val ref = subj.transformedRefName ?: subj.variableName
                    val existing = state[ref]
                    if (existing != null) {
                        if (existing.activeBorrows > 0) {
                            xmmError(
                                node.position,
                                "KOTL-XMM-204",
                                "Cannot reassign '${existing.displayName}' while an active borrow references its storage",
                            )
                        }
                        if (!existing.isPrimitive && !rhs.isPrimitive) {
                            // Escape check: cannot store borrowed reference into outer variable, nor reclaim-scoped value into outer variable!
                            checkEscapeToOuterTarget(
                                existing.declReclaimDepth,
                                existing.declBorrowDepth,
                                existing.displayName,
                                rhs,
                                node.position,
                            )
                            // Explicit surrender check when storing an owned local into longer-lived/shared storage
                            if (explicitnessActiveForCurrentFile() &&
                                policy.requireExplicitSurrender &&
                                existing.isSharedOrParam &&
                                rhs.directBindingRef != null &&
                                !rhs.isExplicitSurrender
                            ) {
                                val src = state[rhs.directBindingRef]
                                if (src != null && !src.isPrimitive && src.ownership == OwnershipKind.OWNED) {
                                    val fix = if (canLegallySurrender(src, state)) "${existing.displayName} = surrender(${src.displayName})" else null
                                    xmmError(
                                        node.position,
                                        "KOTL-XMM-101",
                                        "Explicit ownership transfer required: '${existing.displayName}' retains ownership of '${src.displayName}'",
                                        fix,
                                    )
                                }
                            }
                        }
                        // Legal reassignment restores ownership to OWNED (unless RHS is itself a local borrow within same scope)
                        val newOwnership = if (!rhs.isPrimitive && rhs.borrowedDepth > 0) OwnershipKind.BORROWED else OwnershipKind.OWNED
                        state[ref] = existing.copy(
                            ownership = newOwnership,
                            allocReclaimDepth = if (rhs.isPrimitive) 0 else rhs.allocReclaimDepth,
                            borrowOriginDepth = if (rhs.isPrimitive) -1 else rhs.borrowedDepth,
                            aliasRoots = if (rhs.isPrimitive || rhs.isExplicitSurrender) emptySet() else rhs.aliasRoots,
                            surrenderedAt = null,
                        )
                    } else {
                        // Top-level/global or member field of `this`
                        checkEscapeToOuterTarget(0, 0, subj.variableName, rhs, node.position)
                        if (!rhs.isPrimitive &&
                            explicitnessActiveForCurrentFile() &&
                            policy.requireExplicitSurrender &&
                            rhs.directBindingRef != null &&
                            !rhs.isExplicitSurrender
                        ) {
                            val src = state[rhs.directBindingRef]
                            if (src != null && !src.isPrimitive && src.ownership == OwnershipKind.OWNED) {
                                val fix = if (canLegallySurrender(src, state)) "${subj.variableName} = surrender(${src.displayName})" else null
                                xmmError(
                                    node.position,
                                    "KOTL-XMM-101",
                                    "Explicit ownership transfer required: '${subj.variableName}' retains ownership of '${src.displayName}'",
                                    fix,
                                )
                            }
                        }
                    }
                }
                is NavigationNode -> {
                    val ownerProv = verifyExpr(subj.subject, state, inSurrenderContext = false)
                    val fieldName = subj.member.name.ifEmpty { "<field>" }
                    checkEscapeToOuterTarget(ownerProv.allocReclaimDepth, 0, fieldName, rhs, node.position)
                }
                is IndexOpNode -> {
                    val arrProv = verifyExpr(subj.subject, state, inSurrenderContext = false)
                    subj.arguments.forEach { verifyExpr(it, state, inSurrenderContext = false) }
                    checkEscapeToOuterTarget(arrProv.allocReclaimDepth, 0, "element", rhs, node.position)
                }
                else -> verifyExpr(subj, state, inSurrenderContext = false)
            }
            return ExprProvenance.PRIMITIVE
        }

        private fun verifyFunctionCall(
            node: FunctionCallNode,
            state: MutableMap<String, BindingState>,
            inSurrenderContext: Boolean,
        ): ExprProvenance {
            // Recognize XMM intrinsics STRICTLY by resolved declaration identity (`kotl.xmm.*`)!
            val xmmId = env.findXmmIntrinsicId(node.functionRefName)
            when (xmmId) {
                XmmIntrinsics.RECLAIM_ID -> return verifyReclaimCall(node, state)
                XmmIntrinsics.BORROW_ID -> return verifyBorrowCall(node, state)
                XmmIntrinsics.SURRENDER_ID -> return verifySurrenderExprCall(node, state)
                XmmIntrinsics.SURRENDER_SCOPED_ID -> return verifySurrenderScopedCall(node, state)
            }

            // Ordinary user / stdlib / constructor / method call
            val calleeSummary = node.functionRefName?.let { summariesByRef[it] }
            val contract = node.functionRefName?.let { contracts[it] }
            val memberName = (node.function as? NavigationNode)?.member?.name
                ?: (node.function as? VariableReferenceNode)?.variableName

            var recvProv: ExprProvenance? = null
            if (node.function is NavigationNode && node.function.resolvedPackageTarget == null) {
                recvProv = verifyExpr(node.function.subject, state, inSurrenderContext = false)
            } else if (node.function !is VariableReferenceNode && node.function !is TypeNode && node.function !is NavigationNode) {
                verifyExpr(node.function, state, inSurrenderContext = false)
            }

            val argProvs = ArrayList<ExprProvenance>(node.arguments.size)
            for ((idx, arg) in node.arguments.withIndex()) {
                val p = verifyExpr(arg.value, state, inSurrenderContext = false)
                argProvs += p

                val calleeParamName = calleeSummary?.paramNames?.getOrNull(idx)
                val paramRetained = if (calleeSummary != null) {
                    calleeParamName != null && calleeSummary.paramRetained[calleeParamName] == true
                } else {
                    contract?.retainsArguments == true || (contract == null && memberName in RETAINING_METHOD_NAMES)
                }
                val paramConsumed = if (calleeSummary != null) {
                    calleeParamName != null && calleeSummary.paramConsumed[calleeParamName] == true
                } else {
                    contract == null && memberName in CONSUMING_METHOD_NAMES
                }

                if (!p.isPrimitive) {
                    // Reject escaping borrowed reference into retaining/consuming call, and reject
                    // reclaim-scoped temporary escaping into a retaining receiver/callee.
                    val targetDepth = recvProv?.allocReclaimDepth ?: 0
                    if (paramRetained || paramConsumed) {
                        if (p.borrowedDepth > 0) {
                            xmmError(
                                arg.position,
                                if (paramConsumed) "KOTL-XMM-203" else "KOTL-XMM-202",
                                "Borrowed reference cannot be retained or consumed by '${memberName ?: "<call>"}'",
                            )
                        }
                        if (paramRetained && p.allocReclaimDepth > targetDepth) {
                            xmmError(
                                arg.position,
                                "KOTL-XMM-201",
                                "Value allocated inside reclaim scope cannot escape into retaining call '${memberName ?: "<call>"}'",
                            )
                        }
                    }

                    // Explicitness policy enforcement (`KOTL-XMM-101` surrender, `KOTL-XMM-103` borrow)
                    if (explicitnessActiveForCurrentFile() && p.directBindingRef != null) {
                        val binding = state[p.directBindingRef]
                        if (binding != null && !binding.isPrimitive) {
                            if (policy.requireExplicitSurrender &&
                                (paramRetained || paramConsumed) &&
                                !p.isExplicitSurrender &&
                                binding.ownership == OwnershipKind.OWNED
                            ) {
                                val fix = if (canLegallySurrender(binding, state)) {
                                    "${memberName ?: "call"}(surrender(${binding.displayName}))"
                                } else null
                                xmmError(
                                    arg.position,
                                    "KOTL-XMM-101",
                                    "Explicit ownership transfer required: '${memberName ?: "destination"}' retains or consumes '${binding.displayName}'",
                                    fix,
                                )
                            } else if (policy.requireExplicitBorrow &&
                                !paramRetained &&
                                !paramConsumed &&
                                !p.isExplicitSurrender &&
                                binding.isSharedOrParam &&
                                binding.ownership != OwnershipKind.BORROWED &&
                                insideExplicitBorrowTargetRefs.none { binding.refName in it }
                            ) {
                                xmmError(
                                    arg.position,
                                    "KOTL-XMM-103",
                                    "Explicit borrowing required for non-retaining access to shared storage '${binding.displayName}'",
                                    "borrow(${binding.displayName}) { ${memberName ?: "call"}(it) }",
                                )
                            }
                        }
                    }
                }
            }

            // Compute return provenance
            if (isExprPrimitive(node)) return ExprProvenance.PRIMITIVE
            if (calleeSummary != null) {
                if (calleeSummary.returnAliases.isNotEmpty()) {
                    var maxReclaim = if (calleeSummary.returnsFreshAllocation) reclaimDepth else 0
                    var maxBorrow = -1
                    val roots = LinkedHashSet<String>()
                    var fromReclaimLocal = false
                    for (alias in calleeSummary.returnAliases) {
                        val rootParam = alias.substringBefore('.')
                        val ap = if (rootParam == "this") {
                            recvProv
                        } else {
                            val pIdx = calleeSummary.paramNames.indexOf(rootParam)
                            if (pIdx in argProvs.indices) argProvs[pIdx] else null
                        }
                        if (ap != null && !ap.isPrimitive) {
                            maxReclaim = maxOf(maxReclaim, ap.allocReclaimDepth)
                            maxBorrow = maxOf(maxBorrow, ap.borrowedDepth)
                            if (!ap.isExplicitSurrender) {
                                roots.addAll(ap.aliasRoots)
                                ap.directBindingRef?.let { roots.add(it) }
                            }
                            if (ap.fromReclaimLocalBinding || (ap.allocReclaimDepth > 0 && ap.directBindingRef != null)) {
                                fromReclaimLocal = true
                            }
                        }
                    }
                    return ExprProvenance(
                        isPrimitive = false,
                        allocReclaimDepth = maxReclaim,
                        borrowedDepth = maxBorrow,
                        aliasRoots = roots,
                        isFreshAllocation = calleeSummary.returnsFreshAllocation,
                        fromReclaimLocalBinding = fromReclaimLocal,
                    )
                }
                // User function with a computed summary whose return value does not alias any parameter or receiver
                return ExprProvenance(
                    isPrimitive = false,
                    allocReclaimDepth = reclaimDepth,
                    isFreshAllocation = true,
                )
            }

            // Constructor call or opaque/stdlib call without a summary proving return independence:
            // conservatively propagate provenance from all non-primitive arguments and receiver.
            return mergeConservativeReturnProvenance(argProvs, recvProv)
        }

        private fun verifyReclaimCall(node: FunctionCallNode, state: MutableMap<String, BindingState>): ExprProvenance {
            val lam = node.arguments.singleOrNull()?.value as? LambdaLiteralNode
                ?: xmmError(node.position, "KOTL-XMM-208", "reclaim { } requires an inline synchronous lambda block")

            val enteredDepth = reclaimDepth + 1
            val savedTerm = pathTerminated
            val savedTermLabel = terminatedByReturnLabel
            reclaimDepth = enteredDepth
            pathTerminated = false
            terminatedByReturnLabel = null
            val innerState = copyState(state)
            val resultProv = try {
                verifyBlock(lam.body, innerState)
            } finally {
                reclaimDepth = enteredDepth - 1
            }
            if (pathTerminated && terminatedByReturnLabel != null && terminatedByReturnLabel == lam.labelName) {
                pathTerminated = savedTerm
                terminatedByReturnLabel = savedTermLabel
            } else if (!pathTerminated) {
                pathTerminated = savedTerm
                terminatedByReturnLabel = savedTermLabel
            }

            // Propagate state changes (e.g. surrenders or legal reassignments) to outer bindings only
            for (outerKey in state.keys.toList()) {
                innerState[outerKey]?.let { updated ->
                    state[outerKey] = updated
                }
            }

            // Independent values (primitives or values from outer scope or fresh independent return expression) are valid.
            // Returning a direct binding or alias belonging to this reclaim scope escapes its storage -> REJECT!
            if (!resultProv.isPrimitive && resultProv.fromReclaimLocalBinding && resultProv.allocReclaimDepth >= enteredDepth) {
                xmmError(
                    node.position,
                    "KOTL-XMM-201",
                    "Reference allocated inside reclaim { } cannot escape as the block's return value",
                )
            }
            if (!resultProv.isPrimitive && resultProv.borrowedDepth > borrowDepth) {
                xmmError(
                    node.position,
                    "KOTL-XMM-202",
                    "Borrowed reference cannot escape reclaim { } boundary",
                )
            }
            // Independent return value produced directly as reclaim result belongs to the outer scope;
            // preserve `fromReclaimLocalBinding` if it came from an enclosing outer reclaim scope!
            return if (resultProv.isPrimitive) {
                ExprProvenance.PRIMITIVE
            } else {
                val outReclaimDepth = minOf(resultProv.allocReclaimDepth, reclaimDepth)
                resultProv.copy(
                    allocReclaimDepth = outReclaimDepth,
                    fromReclaimLocalBinding = resultProv.fromReclaimLocalBinding && outReclaimDepth > 0,
                )
            }
        }

        private fun verifyBorrowCall(node: FunctionCallNode, state: MutableMap<String, BindingState>): ExprProvenance {
            if (node.arguments.size != 2) {
                xmmError(node.position, "KOTL-XMM-208", "borrow(value) { } requires a value and a synchronous lambda block")
            }
            val targetArg = node.arguments[0].value
            val lam = node.arguments[1].value as? LambdaLiteralNode
                ?: xmmError(node.position, "KOTL-XMM-208", "borrow(value) { } requires an inline synchronous lambda block")

            val targetProv = verifyExpr(targetArg, state, inSurrenderContext = false)
            val borrowedRef = targetProv.directBindingRef
            val pinnedRefs = LinkedHashSet<String>()
            if (borrowedRef != null && borrowedRef in state) {
                pinnedRefs += borrowedRef
                val cur = state.getValue(borrowedRef)
                state[borrowedRef] = cur.copy(activeBorrows = cur.activeBorrows + 1)
            }
            for (rootRef in targetProv.aliasRoots) {
                if (rootRef in state && pinnedRefs.add(rootRef)) {
                    val cur = state.getValue(rootRef)
                    state[rootRef] = cur.copy(activeBorrows = cur.activeBorrows + 1)
                }
            }

            val enteredBorrowDepth = borrowDepth + 1
            val savedTerm = pathTerminated
            val savedTermLabel = terminatedByReturnLabel
            val breakStarts = IntArray(breakStatesStack.size) { breakStatesStack[it].size }
            val continueStarts = IntArray(continueStatesStack.size) { continueStatesStack[it].size }
            borrowDepth = enteredBorrowDepth
            pathTerminated = false
            terminatedByReturnLabel = null
            insideExplicitBorrowTargetRefs.addLast(pinnedRefs)
            val innerState = copyState(state)
            val paramNode = lam.declaredValueParameters.firstOrNull() ?: lam.valueParameterIt
            val paramRef = paramNode?.transformedRefName ?: paramNode?.name
            val paramPrim = targetProv.isPrimitive || isPrimitiveType(paramNode?.declaredType ?: paramNode?.inferredType)
            if (paramNode != null && paramRef != null) {
                innerState[paramRef] = BindingState(
                    refName = paramRef,
                    displayName = paramNode.name,
                    isPrimitive = paramPrim,
                    isSharedOrParam = false,
                    declReclaimDepth = reclaimDepth,
                    declBorrowDepth = enteredBorrowDepth,
                    allocReclaimDepth = if (paramPrim) 0 else targetProv.allocReclaimDepth,
                    ownership = if (paramPrim) OwnershipKind.OWNED else OwnershipKind.BORROWED,
                    borrowOriginDepth = if (paramPrim) -1 else enteredBorrowDepth,
                    aliasRoots = if (paramPrim) emptySet() else (targetProv.aliasRoots + paramRef),
                )
            }

            val resultProv = try {
                verifyBlock(lam.body, innerState)
            } finally {
                insideExplicitBorrowTargetRefs.removeLast()
                borrowDepth = enteredBorrowDepth - 1
                // Release borrow pin counts on outer state and on any break/continue snapshots captured inside this borrow
                for (outerKey in state.keys.toList()) {
                    val updated = innerState[outerKey] ?: continue
                    val dec = if (outerKey in pinnedRefs) 1 else 0
                    state[outerKey] = updated.copy(activeBorrows = (updated.activeBorrows - dec).coerceAtLeast(0))
                }
                if (pinnedRefs.isNotEmpty()) {
                    fun releasePinsInSnapshots(stack: ArrayDeque<MutableList<Map<String, BindingState>>>, starts: IntArray) {
                        for (i in starts.indices) {
                            if (i >= stack.size) break
                            val list = stack[i]
                            for (j in starts[i] until list.size) {
                                val snap = list[j]
                                val adjusted = LinkedHashMap<String, BindingState>(snap.size)
                                for ((k, v) in snap) {
                                    adjusted[k] = if (k in pinnedRefs) {
                                        v.copy(activeBorrows = (v.activeBorrows - 1).coerceAtLeast(0))
                                    } else {
                                        v
                                    }
                                }
                                list[j] = adjusted
                            }
                        }
                    }
                    releasePinsInSnapshots(breakStatesStack, breakStarts)
                    releasePinsInSnapshots(continueStatesStack, continueStarts)
                }
            }
            if (pathTerminated && terminatedByReturnLabel != null && terminatedByReturnLabel == lam.labelName) {
                pathTerminated = savedTerm
                terminatedByReturnLabel = savedTermLabel
            } else if (!pathTerminated) {
                pathTerminated = savedTerm
                terminatedByReturnLabel = savedTermLabel
            }

            if (!resultProv.isPrimitive && resultProv.borrowedDepth >= enteredBorrowDepth) {
                xmmError(
                    node.position,
                    "KOTL-XMM-202",
                    "Borrowed reference cannot escape borrow(...) { } as its return value",
                )
            }
            return resultProv
        }

        private fun verifySurrenderExprCall(node: FunctionCallNode, state: MutableMap<String, BindingState>): ExprProvenance {
            if (node.arguments.size != 1) {
                xmmError(node.position, "KOTL-XMM-205", "surrender(value) requires exactly one argument")
            }
            val (_, prov) = performSurrender(node.arguments[0].value, node.position, state)
            return prov
        }

        private fun verifySurrenderScopedCall(node: FunctionCallNode, state: MutableMap<String, BindingState>): ExprProvenance {
            if (node.arguments.size != 2) {
                xmmError(node.position, "KOTL-XMM-208", "surrender(value) { } requires a value and a synchronous lambda block")
            }
            val lam = node.arguments[1].value as? LambdaLiteralNode
                ?: xmmError(node.position, "KOTL-XMM-208", "surrender(value) { } requires an inline synchronous lambda block")

            // Relinquish ownership on the original binding immediately when the operation begins (XMM §6)
            val (origBinding, surrenderedProv) = performSurrender(node.arguments[0].value, node.position, state)
            val innerState = copyState(state)
            val paramNode = lam.declaredValueParameters.firstOrNull() ?: lam.valueParameterIt
            val paramRef = paramNode?.transformedRefName ?: paramNode?.name
            val paramPrim = surrenderedProv.isPrimitive || isPrimitiveType(paramNode?.declaredType ?: paramNode?.inferredType)
            if (paramNode != null && paramRef != null) {
                innerState[paramRef] = BindingState(
                    refName = paramRef,
                    displayName = paramNode.name,
                    isPrimitive = paramPrim,
                    isSharedOrParam = false,
                    declReclaimDepth = reclaimDepth,
                    declBorrowDepth = borrowDepth,
                    allocReclaimDepth = if (paramPrim) 0 else surrenderedProv.allocReclaimDepth,
                    ownership = OwnershipKind.OWNED,
                    borrowOriginDepth = -1,
                    aliasRoots = emptySet(),
                )
            }

            val savedTerm = pathTerminated
            val savedTermLabel = terminatedByReturnLabel
            pathTerminated = false
            terminatedByReturnLabel = null
            val resultProv = verifyBlock(lam.body, innerState)
            if (pathTerminated && terminatedByReturnLabel != null && terminatedByReturnLabel == lam.labelName) {
                pathTerminated = savedTerm
                terminatedByReturnLabel = savedTermLabel
            } else if (!pathTerminated) {
                pathTerminated = savedTerm
                terminatedByReturnLabel = savedTermLabel
            }

            // Propagate outer changes (original binding remains SURRENDERED unless explicitly reassigned in block)
            for (outerKey in state.keys.toList()) {
                innerState[outerKey]?.let { state[outerKey] = it }
            }
            // Note: even if lam.body throws, TryNode joins preTry and mainState -> origBinding stays SURRENDERED/MAYBE_SURRENDERED!
            if (!resultProv.isPrimitive && resultProv.borrowedDepth > borrowDepth) {
                xmmError(
                    node.position,
                    "KOTL-XMM-202",
                    "Borrowed reference cannot escape surrender(...) { } block",
                )
            }
            // Keep original allocation reclaim depth if result came from the surrendered reclaim-scoped value
            val outReclaimDepth = if (origBinding != null && origBinding.allocReclaimDepth > reclaimDepth) {
                origBinding.allocReclaimDepth
            } else {
                resultProv.allocReclaimDepth
            }
            return resultProv.copy(allocReclaimDepth = outReclaimDepth)
        }
    }
}
