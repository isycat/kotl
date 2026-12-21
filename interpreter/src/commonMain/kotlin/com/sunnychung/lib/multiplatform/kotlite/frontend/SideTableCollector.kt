package com.sunnychung.lib.multiplatform.kotlite.frontend

import com.sunnychung.lib.multiplatform.kotlite.model.ASTNode
import com.sunnychung.lib.multiplatform.kotlite.model.AsOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.AssignmentNode
import com.sunnychung.lib.multiplatform.kotlite.model.BinaryOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.BindingEffect
import com.sunnychung.lib.multiplatform.kotlite.model.BlockNode
import com.sunnychung.lib.multiplatform.kotlite.model.BooleanNode
import com.sunnychung.lib.multiplatform.kotlite.model.BreakNode
import com.sunnychung.lib.multiplatform.kotlite.model.CallableReferenceNode
import com.sunnychung.lib.multiplatform.kotlite.model.CallableType
import com.sunnychung.lib.multiplatform.kotlite.model.CatchNode
import com.sunnychung.lib.multiplatform.kotlite.model.CharNode
import com.sunnychung.lib.multiplatform.kotlite.model.ClassDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.ClassInstanceInitializerNode
import com.sunnychung.lib.multiplatform.kotlite.model.ClassMemberReferenceNode
import com.sunnychung.lib.multiplatform.kotlite.model.ClassModifier
import com.sunnychung.lib.multiplatform.kotlite.model.ClassParameterNode
import com.sunnychung.lib.multiplatform.kotlite.model.ClassPrimaryConstructorNode
import com.sunnychung.lib.multiplatform.kotlite.model.ContinueNode
import com.sunnychung.lib.multiplatform.kotlite.model.DeclarationsNode
import com.sunnychung.lib.multiplatform.kotlite.model.DestructuringDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.DoWhileNode
import com.sunnychung.lib.multiplatform.kotlite.model.DoubleNode
import com.sunnychung.lib.multiplatform.kotlite.model.FloatNode
import com.sunnychung.lib.multiplatform.kotlite.model.UIntNode
import com.sunnychung.lib.multiplatform.kotlite.model.ULongNode
import com.sunnychung.lib.multiplatform.kotlite.model.ElvisOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.EnumEntryNode
import com.sunnychung.lib.multiplatform.kotlite.model.ForNode
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionCallArgumentNode
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionCallNode
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionModifier
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionTypeNode
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionValueParameterModifier
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionValueParameterNode
import com.sunnychung.lib.multiplatform.kotlite.model.IfNode
import com.sunnychung.lib.multiplatform.kotlite.model.ImportDirectiveNode
import com.sunnychung.lib.multiplatform.kotlite.model.IndexOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.InfixFunctionCallNode
import com.sunnychung.lib.multiplatform.kotlite.model.IntegerNode
import com.sunnychung.lib.multiplatform.kotlite.model.KPropertyNode
import com.sunnychung.lib.multiplatform.kotlite.model.KotlinFileNode
import com.sunnychung.lib.multiplatform.kotlite.model.LabelNode
import com.sunnychung.lib.multiplatform.kotlite.model.LambdaLiteralNode
import com.sunnychung.lib.multiplatform.kotlite.model.LongNode
import com.sunnychung.lib.multiplatform.kotlite.model.ModuleProgramNode
import com.sunnychung.lib.multiplatform.kotlite.model.NavigationNode
import com.sunnychung.lib.multiplatform.kotlite.model.NullNode
import com.sunnychung.lib.multiplatform.kotlite.model.PackageHeaderNode
import com.sunnychung.lib.multiplatform.kotlite.model.PropertyAccessorsNode
import com.sunnychung.lib.multiplatform.kotlite.model.PropertyDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.PropertyModifier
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
import com.sunnychung.lib.multiplatform.kotlite.model.TypeParameterNode
import com.sunnychung.lib.multiplatform.kotlite.model.UnaryOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.ValueNode
import com.sunnychung.lib.multiplatform.kotlite.model.ValueParameterDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.VariableReferenceNode
import com.sunnychung.lib.multiplatform.kotlite.model.VisibilityModifier
import com.sunnychung.lib.multiplatform.kotlite.model.WhenConditionNode
import com.sunnychung.lib.multiplatform.kotlite.model.WhenEntryNode
import com.sunnychung.lib.multiplatform.kotlite.model.WhenNode
import com.sunnychung.lib.multiplatform.kotlite.model.WhenSubjectNode
import com.sunnychung.lib.multiplatform.kotlite.model.WhileNode
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CORE_REGISTRY_ID
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CallSiteRecord
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CaptureRecord
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedModuleRecord
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedProgramView
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.DeclarationKind
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.DeclarationRecord
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.FeatureRegistry
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ImplicitOpKind
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ImplicitOpRecord
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.RequirementsRecord
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceSpan
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SymbolVisibility
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.TOOLING_API_VERSION

/**
 * On-demand build/tooling visitor over a [CheckedProgram]. Never invoked during live
 * `KotliteInterpreter` script execution.
 *
 * Computes immutable `tooling.v1` side tables: declarations, resolved call sites (with real
 * type-parameter substitutions), implicit operations, lambda captures, and compacted `core-1`
 * requirements.
 */
internal object SideTableCollector {

    private class ReadOnlyList<E>(private val backing: List<E>) : AbstractList<E>() {
        override val size: Int get() = backing.size
        override fun get(index: Int): E = backing[index]
    }

    private class ReadOnlySet<E>(private val backing: Set<E>) : AbstractSet<E>() {
        override val size: Int get() = backing.size
        override fun contains(element: E): Boolean = backing.contains(element)
        override fun iterator(): Iterator<E> = object : Iterator<E> {
            private val it = backing.iterator()
            override fun hasNext(): Boolean = it.hasNext()
            override fun next(): E = it.next()
        }
    }

    private class ReadOnlyMap<K, V>(private val backing: Map<K, V>) : AbstractMap<K, V>() {
        override val entries: Set<Map.Entry<K, V>> = ReadOnlySet(backing.entries)
        override fun get(key: K): V? = backing[key]
        override fun containsKey(key: K): Boolean = backing.containsKey(key)
    }

    private fun <E> freezeList(items: List<E>): List<E> = if (items.isEmpty()) emptyList() else ReadOnlyList(items.toList())
    private fun <E> freezeSet(items: Set<E>): Set<E> = if (items.isEmpty()) emptySet() else ReadOnlySet(items.toSet())
    private fun <K, V> freezeMap(items: Map<K, V>): Map<K, V> = if (items.isEmpty()) emptyMap() else ReadOnlyMap(LinkedHashMap(items))

    private class DeclAccumulator(
        val id: String,
        val moduleId: String,
        val packageName: String,
        val file: String,
        val name: String,
        val kind: DeclarationKind,
        val visibility: SymbolVisibility,
        val signature: String,
        val returnType: String?,
        val span: SourceSpan,
    ) {
        val directReferences = LinkedHashSet<String>()
        val rawFeatures = LinkedHashSet<String>()
        val directApiIds = LinkedHashSet<String>()
        val directCapabilities = LinkedHashSet<String>()
        val unknownFacts = LinkedHashSet<String>()
    }

    fun collect(program: CheckedProgram): CheckedProgramView {
        val env = program.executionEnvironment
        val contractsByKey = env.snapshotBindingContracts()
        val registry = FeatureRegistry.CORE_1

        val declarations = mutableListOf<DeclarationRecord>()
        val callSites = mutableListOf<CallSiteRecord>()
        val implicitOps = mutableListOf<ImplicitOpRecord>()
        val captures = mutableListOf<CaptureRecord>()

        val globalRawFeatures = LinkedHashSet<String>()
        val globalApiIds = LinkedHashSet<String>()
        val globalCapabilities = LinkedHashSet<String>()
        val globalUnknowns = LinkedHashSet<String>()

        val moduleRawFeatures = LinkedHashMap<String, LinkedHashSet<String>>()
        val moduleApiIds = LinkedHashMap<String, LinkedHashSet<String>>()
        val moduleCapabilities = LinkedHashMap<String, LinkedHashSet<String>>()
        val moduleUnknowns = LinkedHashMap<String, LinkedHashSet<String>>()

        // Map top-level transformedRefName -> canonical DeclarationRecord ID
        val idByTransformedRef = LinkedHashMap<String, String>()
        // Map "${ownerFqn}::${transformedRefName}" -> canonical member DeclarationRecord ID (no cross-class collisions)
        val memberIdByOwnerAndRef = LinkedHashMap<String, String>()
        // Map "${ownerFqn}.${propName}" -> canonical member property DeclarationRecord ID
        val memberPropIdByOwnerAndName = LinkedHashMap<String, String>()
        // Map local variable transformedRefName -> isMutable (for lambda capture records)
        val mutabilityByRef = LinkedHashMap<String, Boolean>()

        var callSiteCounter = 0

        fun spanOf(pos: SourcePosition): SourceSpan {
            val file = pos.filename.ifEmpty { "<script>" }
            val start = pos.index.coerceAtLeast(0)
            val fileLen = program.sourceTextsByFile[file]?.length ?: start
            val end = (start + 1).coerceAtMost(fileLen.coerceAtLeast(start))
            return SourceSpan(
                file = file,
                line = pos.lineNum,
                col = pos.col,
                startOffset = start,
                endOffset = end,
            )
        }

        fun mapVisibility(v: VisibilityModifier): SymbolVisibility = when (v) {
            VisibilityModifier.PUBLIC -> SymbolVisibility.PUBLIC
            VisibilityModifier.INTERNAL -> SymbolVisibility.INTERNAL
            VisibilityModifier.PRIVATE -> SymbolVisibility.PRIVATE
            VisibilityModifier.PROTECTED -> SymbolVisibility.PROTECTED
        }

        fun canonicalTypeName(t: TypeNode): String = buildString {
            append(t.transformedRefName ?: t.name)
            t.arguments?.let { args ->
                append('<').append(args.joinToString(",") { canonicalTypeName(it) }).append('>')
            }
            if (t.isNullable) append('?')
        }

        fun classDeclId(pkg: String, clazz: ClassDeclarationNode): String =
            if (clazz.fullQualifiedName.isNotEmpty()) clazz.fullQualifiedName
            else if (pkg.isEmpty()) clazz.name else "$pkg.${clazz.name}"

        fun functionDeclId(pkg: String, filePath: String, ownerClassFqn: String?, fn: FunctionDeclarationNode): String {
            val prefix = buildString {
                if (ownerClassFqn != null) {
                    append(ownerClassFqn).append('.')
                } else {
                    if (pkg.isNotEmpty()) append(pkg).append('.')
                    if (fn.visibility == VisibilityModifier.PRIVATE) append(filePath).append("#private.")
                }
                fn.receiver?.let { append(canonicalTypeName(it)).append('.') }
            }
            val params = fn.valueParameters.joinToString(",") { canonicalTypeName(it.type) }
            return "$prefix${fn.name}($params)"
        }

        fun propertyDeclId(pkg: String, filePath: String, ownerClassFqn: String?, prop: PropertyDeclarationNode): String {
            val prefix = buildString {
                if (ownerClassFqn != null) {
                    append(ownerClassFqn).append('.')
                } else {
                    if (pkg.isNotEmpty()) append(pkg).append('.')
                    if (prop.visibility == VisibilityModifier.PRIVATE) append(filePath).append("#private.")
                }
                prop.receiver?.let { append(canonicalTypeName(it)).append('.') }
            }
            return "$prefix${prop.name}"
        }

        // Pre-index all user declaration transformedRefNames -> canonical IDs
        fun preIndexDecl(moduleId: String, pkg: String, filePath: String, ownerClassFqn: String?, node: ASTNode) {
            when (node) {
                is ClassDeclarationNode -> {
                    val cid = classDeclId(pkg, node)
                    idByTransformedRef[node.fullQualifiedName] = cid
                    node.primaryConstructor?.parameters?.forEach { p ->
                        p.parameter.transformedRefName?.let { ref ->
                            mutabilityByRef[ref] = p.isMutable
                            if (p.isProperty) {
                                val pid = "$cid.${p.parameter.name}"
                                idByTransformedRef[ref] = pid
                                memberPropIdByOwnerAndName["$cid.${p.parameter.name}"] = pid
                            }
                        }
                    }
                    node.declarations.forEach { preIndexDecl(moduleId, pkg, filePath, cid, it) }
                }
                is DeclarationsNode -> node.nodes.forEach { preIndexDecl(moduleId, pkg, filePath, ownerClassFqn, it) }
                is TypeAliasDeclarationNode -> {
                    val tid = if (node.fullQualifiedName.isNotEmpty()) node.fullQualifiedName
                    else if (pkg.isEmpty()) node.name else "$pkg.${node.name}"
                    idByTransformedRef[node.fullQualifiedName] = tid
                }
                is FunctionDeclarationNode -> {
                    val fid = functionDeclId(pkg, filePath, ownerClassFqn, node)
                    if (ownerClassFqn != null) {
                        node.transformedRefName?.let { ref -> memberIdByOwnerAndRef["$ownerClassFqn::$ref"] = fid }
                    } else {
                        node.transformedRefName?.let { idByTransformedRef[it] = fid }
                    }
                }
                is PropertyDeclarationNode -> {
                    val pid = propertyDeclId(pkg, filePath, ownerClassFqn, node)
                    node.transformedRefName?.let { ref ->
                        idByTransformedRef[ref] = pid
                        mutabilityByRef[ref] = node.isMutable
                    }
                    if (ownerClassFqn != null) {
                        memberPropIdByOwnerAndName["$ownerClassFqn.${node.name}"] = pid
                    }
                    node.extension?.property?.transformedName?.let { idByTransformedRef[it] = pid }
                }
                else -> {}
            }
        }

        when (val root = program.rootNode) {
            is ModuleProgramNode -> {
                for (file in root.files) {
                    file.declarations.forEach { preIndexDecl(file.moduleId, file.packageName, file.path, null, it) }
                }
            }
            is ScriptNode -> {
                val scriptFile = root.position.filename.ifEmpty { "<script>" }
                root.nodes.forEach { preIndexDecl("<script>", "", scriptFile, null, it) }
            }
            else -> {}
        }

        val directCallEdges = LinkedHashMap<String, MutableSet<String>>()

        fun addFeature(acc: DeclAccumulator?, moduleId: String, featureId: String) {
            if (registry.descriptor(featureId) != null) {
                acc?.rawFeatures?.add(featureId)
                globalRawFeatures.add(featureId)
                moduleRawFeatures.getOrPut(moduleId) { LinkedHashSet() }.add(featureId)
            }
        }

        fun addContractEffects(acc: DeclAccumulator?, moduleId: String, apiId: String?, contract: com.sunnychung.lib.multiplatform.kotlite.model.BindingContract?) {
            val resolvedApiId = contract?.id ?: apiId
            if (resolvedApiId != null) {
                acc?.directApiIds?.add(resolvedApiId)
                globalApiIds.add(resolvedApiId)
                moduleApiIds.getOrPut(moduleId) { LinkedHashSet() }.add(resolvedApiId)
            }
            if (contract != null) {
                for (effect in contract.effects) {
                    if (effect != BindingEffect.PURE) {
                        acc?.directCapabilities?.add(effect.name)
                        globalCapabilities.add(effect.name)
                        moduleCapabilities.getOrPut(moduleId) { LinkedHashSet() }.add(effect.name)
                    }
                }
            }
        }

        fun addApiAndCapabilities(acc: DeclAccumulator?, moduleId: String, targetRef: String, ownerClassName: String? = null, memberName: String? = null) {
            if (ownerClassName != null && memberName != null) {
                val memberApi = env.findBuiltinClassMemberApiId(ownerClassName, memberName)
                val memberContract = env.findBuiltinClassMemberContract(ownerClassName, memberName)
                if (memberApi != null || memberContract != null) {
                    addContractEffects(acc, moduleId, memberApi, memberContract)
                    return
                }
            }
            val apiId = env.findBuiltinApiId(targetRef)
            val contract = contractsByKey[targetRef] ?: apiId?.let { contractsByKey[it] }
            addContractEffects(acc, moduleId, apiId, contract)
        }

        fun recordTypeFeatures(type: TypeNode?, acc: DeclAccumulator?, moduleId: String) {
            if (type == null) return
            if (type.isNullable) {
                addFeature(acc, moduleId, "types.nullable")
            }
            if (type is FunctionTypeNode) {
                addFeature(acc, moduleId, "types.function-types")
                recordTypeFeatures(type.receiverType, acc, moduleId)
                type.parameterTypes?.forEach { recordTypeFeatures(it, acc, moduleId) }
                recordTypeFeatures(type.returnType, acc, moduleId)
                return
            }
            when (type.name) {
                "Byte" -> addFeature(acc, moduleId, "types.byte")
                "Short" -> addFeature(acc, moduleId, "types.short")
                "Long" -> addFeature(acc, moduleId, "types.long")
                "Float" -> addFeature(acc, moduleId, "types.float")
                "Double" -> addFeature(acc, moduleId, "types.double")
                "Char" -> addFeature(acc, moduleId, "types.char")
                "String" -> addFeature(acc, moduleId, "types.string")
                "UByte" -> addFeature(acc, moduleId, "types.ubyte")
                "UShort" -> addFeature(acc, moduleId, "types.ushort")
                "UInt" -> addFeature(acc, moduleId, "types.uint")
                "ULong" -> addFeature(acc, moduleId, "types.ulong")
                "Array" -> addFeature(acc, moduleId, "types.array")
                "IntArray" -> addFeature(acc, moduleId, "types.int-array")
                "ByteArray" -> addFeature(acc, moduleId, "types.byte-array")
                "ShortArray", "LongArray", "FloatArray", "DoubleArray", "BooleanArray", "CharArray" ->
                    addFeature(acc, moduleId, "types.primitive-array")
                "UByteArray", "UShortArray", "UIntArray", "ULongArray" ->
                    addFeature(acc, moduleId, "types.unsigned-array")
            }
            val args = type.arguments
            if (!args.isNullOrEmpty()) {
                addFeature(acc, moduleId, "types.generics")
                args.forEach { recordTypeFeatures(it, acc, moduleId) }
            }
        }

        fun exprStaticTypeName(node: ASTNode): String? = when (node) {
            is IntegerNode -> "Int"
            is BooleanNode -> "Boolean"
            is LongNode -> "Long"
            is FloatNode -> "Float"
            is DoubleNode -> "Double"
            is UIntNode -> "UInt"
            is ULongNode -> "ULong"
            is CharNode -> "Char"
            is StringNode, is StringLiteralNode -> "String"
            is NullNode -> "Nothing?"
            is VariableReferenceNode -> node.type?.let { it.transformedRefName ?: it.name }
            is FunctionCallNode -> node.returnType?.let { it.transformedRefName ?: it.name }
            is NavigationNode -> node.type?.let { it.transformedRefName ?: it.name }
            is BinaryOpNode -> node.type?.let { it.transformedRefName ?: it.name }
            is UnaryOpNode -> node.type?.let { it.transformedRefName ?: it.name }
            is AsOpNode -> node.type.let { it.transformedRefName ?: it.name }
            else -> null
        }

        fun walkExprOrStmt(node: ASTNode?, acc: DeclAccumulator?, moduleId: String, callerId: String) {
            if (node == null) return
            when (node) {
                is IntegerNode -> {
                    if (node.radix == 16) addFeature(acc, moduleId, "syntax.hex-literal")
                    else if (node.radix == 2) addFeature(acc, moduleId, "syntax.binary-literal")
                }
                is BooleanNode, is ValueNode -> {}
                is LongNode -> {
                    addFeature(acc, moduleId, "types.long")
                    if (node.radix == 16) addFeature(acc, moduleId, "syntax.hex-literal")
                    else if (node.radix == 2) addFeature(acc, moduleId, "syntax.binary-literal")
                }
                is FloatNode -> addFeature(acc, moduleId, "types.float")
                is DoubleNode -> addFeature(acc, moduleId, "types.double")
                is UIntNode -> {
                    addFeature(acc, moduleId, "types.uint")
                    if (node.radix == 16) addFeature(acc, moduleId, "syntax.hex-literal")
                    else if (node.radix == 2) addFeature(acc, moduleId, "syntax.binary-literal")
                }
                is ULongNode -> {
                    addFeature(acc, moduleId, "types.ulong")
                    if (node.radix == 16) addFeature(acc, moduleId, "syntax.hex-literal")
                    else if (node.radix == 2) addFeature(acc, moduleId, "syntax.binary-literal")
                }
                is CharNode -> addFeature(acc, moduleId, "types.char")
                is StringLiteralNode -> addFeature(acc, moduleId, "types.string")
                is StringNode -> {
                    addFeature(acc, moduleId, "types.string")
                    val hasInterpolation = node.nodes.any { it !is StringLiteralNode }
                    if (hasInterpolation) {
                        addFeature(acc, moduleId, "syntax.string-template")
                        for (part in node.nodes) {
                            if (part !is StringLiteralNode) {
                                implicitOps += ImplicitOpRecord(
                                    callerDeclarationId = callerId,
                                    kind = ImplicitOpKind.STRING_CONVERSION,
                                    targetId = "Any?.toString()",
                                    span = spanOf(part.position),
                                )
                            }
                        }
                    }
                    node.nodes.forEach { walkExprOrStmt(it, acc, moduleId, callerId) }
                }
                is NullNode -> addFeature(acc, moduleId, "types.nullable")
                is KPropertyNode -> addFeature(acc, moduleId, "syntax.delegation")
                is TypeNode -> recordTypeFeatures(node, acc, moduleId)
                is VariableReferenceNode -> {
                    if (node.isSmartCast) {
                        addFeature(acc, moduleId, "checks.smart-cast")
                    }
                    val ref = node.transformedRefName
                    if (ref != null) {
                        val canonical = idByTransformedRef[ref]
                        if (canonical != null && canonical != callerId) {
                            acc?.directReferences?.add(canonical)
                        } else {
                            addApiAndCapabilities(acc, moduleId, ref)
                        }
                    }
                }
                is NavigationNode -> {
                    if (node.operator == "?.") {
                        addFeature(acc, moduleId, "types.nullable")
                    }
                    node.resolvedPackageTarget?.let { target ->
                        walkExprOrStmt(target, acc, moduleId, callerId)
                        return
                    }
                    walkExprOrStmt(node.subject, acc, moduleId, callerId)
                    if (node.memberType == NavigationNode.MemberType.Direct) {
                        val subjType = exprStaticTypeName(node.subject)
                        if (subjType != null) {
                            val memberPropId = memberPropIdByOwnerAndName["$subjType.${node.member.name}"]
                            if (memberPropId != null) {
                                acc?.directReferences?.add(memberPropId)
                                implicitOps += ImplicitOpRecord(
                                    callerDeclarationId = callerId,
                                    kind = ImplicitOpKind.PROPERTY_GET,
                                    targetId = memberPropId,
                                    span = spanOf(node.member.position),
                                )
                            }
                        }
                    }
                    node.transformedRefName?.let { extRef ->
                        val canonical = idByTransformedRef[extRef]
                        if (canonical != null) {
                            acc?.directReferences?.add(canonical)
                        } else {
                            addApiAndCapabilities(acc, moduleId, extRef)
                        }
                    }
                }
                is FunctionCallNode -> {
                    node.operatorInvokeCall?.let { invokeCall ->
                        addFeature(acc, moduleId, "calls.operator-invoke")
                        walkExprOrStmt(invokeCall, acc, moduleId, callerId)
                        return
                    }
                    if (node.arguments.any { it.name != null }) {
                        addFeature(acc, moduleId, "syntax.named-arguments")
                    }
                    if (node.arguments.any { it.isSpread }) {
                        addFeature(acc, moduleId, "syntax.spread")
                    }
                    if (node.declaredTypeArguments.isNotEmpty() || !node.inferredTypeArguments.isNullOrEmpty()) {
                        addFeature(acc, moduleId, "types.generics")
                    }
                    val targetRef = node.functionRefName
                    if (targetRef != null) {
                        val ownerType = node.resolvedOwnerTypeName
                        val memberName = (node.function as? NavigationNode)?.member?.name
                            ?: (node.function as? VariableReferenceNode)?.variableName
                        if (memberName in setOf("shl", "shr", "ushr")) {
                            addFeature(acc, moduleId, "calls.shifts")
                        } else if (memberName in setOf("and", "or", "xor", "inv")) {
                            addFeature(acc, moduleId, "calls.bitwise")
                        }
                        val userMemberTargetId = if (node.callableType == CallableType.ClassMemberFunction && ownerType != null) {
                            memberIdByOwnerAndRef["$ownerType::$targetRef"]
                        } else null
                        val userTopTargetId = if (node.callableType != CallableType.ClassMemberFunction) {
                            idByTransformedRef[targetRef]
                        } else null
                        val resolvedUserTargetId = userMemberTargetId ?: userTopTargetId
                        val builtinApiId = if (resolvedUserTargetId == null) {
                            if (node.callableType == CallableType.ClassMemberFunction && ownerType != null && memberName != null) {
                                env.findBuiltinClassMemberApiId(ownerType, memberName) ?: "$ownerType.$memberName"
                            } else {
                                env.findBuiltinApiId(targetRef)
                            }
                        } else null
                        val targetId = resolvedUserTargetId ?: builtinApiId ?: targetRef

                        val paramNames = node.resolvedTypeParameterNames
                        val substitutions = LinkedHashMap<String, String>()
                        node.declaredTypeArguments.forEachIndexed { i, t ->
                            val key = paramNames?.getOrNull(i) ?: "T$i"
                            substitutions[key] = canonicalTypeName(t)
                        }
                        if (substitutions.isEmpty()) {
                            node.inferredTypeArguments?.forEachIndexed { i, t ->
                                if (t != null) {
                                    val key = paramNames?.getOrNull(i) ?: "T$i"
                                    substitutions[key] = canonicalTypeName(t)
                                }
                            }
                        }
                        callSites += CallSiteRecord(
                            id = "call#${++callSiteCounter}",
                            callerDeclarationId = callerId,
                            targetId = targetId,
                            targetKind = node.callableType?.name ?: "UNKNOWN",
                            typeSubstitutions = freezeMap(substitutions),
                            span = spanOf(node.position),
                        )
                        if (resolvedUserTargetId != null) {
                            acc?.directReferences?.add(resolvedUserTargetId)
                            directCallEdges.getOrPut(callerId) { mutableSetOf() }.add(resolvedUserTargetId)
                        } else {
                            when (builtinApiId) {
                                com.sunnychung.lib.multiplatform.kotlite.model.XmmIntrinsics.RECLAIM_ID ->
                                    addFeature(acc, moduleId, "memory.reclaim")
                                com.sunnychung.lib.multiplatform.kotlite.model.XmmIntrinsics.BORROW_ID ->
                                    addFeature(acc, moduleId, "memory.borrow")
                                com.sunnychung.lib.multiplatform.kotlite.model.XmmIntrinsics.SURRENDER_ID,
                                com.sunnychung.lib.multiplatform.kotlite.model.XmmIntrinsics.SURRENDER_SCOPED_ID ->
                                    addFeature(acc, moduleId, "memory.surrender")
                            }
                            addApiAndCapabilities(acc, moduleId, targetRef, ownerType, memberName)
                        }
                    }
                    if (node.function is NavigationNode && node.function.resolvedPackageTarget == null) {
                        walkExprOrStmt(node.function.subject, acc, moduleId, callerId)
                    } else if (node.function !is VariableReferenceNode && node.function !is TypeNode && node.function !is NavigationNode) {
                        walkExprOrStmt(node.function, acc, moduleId, callerId)
                    }
                    node.declaredTypeArguments.forEach { recordTypeFeatures(it, acc, moduleId) }
                    node.arguments.forEach { walkExprOrStmt(it.value, acc, moduleId, callerId) }
                    recordTypeFeatures(node.returnType, acc, moduleId)
                }
                is BinaryOpNode -> {
                    node.call?.let { opCall ->
                        addFeature(acc, moduleId, "calls.operator-overloading")
                        val opKind = when (node.operator) {
                            "<", ">", "<=", ">=" -> ImplicitOpKind.COMPARE_TO
                            else -> ImplicitOpKind.OPERATOR_CALL
                        }
                        val targetRef = opCall.functionRefName ?: node.operator
                        val targetId = opCall.resolvedOwnerTypeName?.let { memberIdByOwnerAndRef["$it::$targetRef"] }
                            ?: idByTransformedRef[targetRef]
                            ?: env.findBuiltinApiId(targetRef)
                            ?: targetRef
                        implicitOps += ImplicitOpRecord(
                            callerDeclarationId = callerId,
                            kind = opKind,
                            targetId = targetId,
                            span = spanOf(node.position),
                        )
                        walkExprOrStmt(opCall, acc, moduleId, callerId)
                        return
                    }
                    if (node.operator == "===" || node.operator == "!==") {
                        addFeature(acc, moduleId, "checks.identity-equality")
                    }
                    if (node.operator == "==" || node.operator == "!=") {
                        val t1 = exprStaticTypeName(node.node1)
                        val t2 = exprStaticTypeName(node.node2)
                        val isBaselineComparison = (t1 == null || t1 in BASELINE_PRIMITIVES) && (t2 == null || t2 in BASELINE_PRIMITIVES)
                        if (!isBaselineComparison && t1 != "Nothing?" && t2 != "Nothing?") {
                            val owner = t1?.takeIf { it !in BASELINE_PRIMITIVES } ?: t2 ?: "Any"
                            implicitOps += ImplicitOpRecord(
                                callerDeclarationId = callerId,
                                kind = ImplicitOpKind.EQUALS,
                                targetId = "$owner.equals(Any?)",
                                span = spanOf(node.position),
                            )
                        }
                    }
                    walkExprOrStmt(node.node1, acc, moduleId, callerId)
                    walkExprOrStmt(node.node2, acc, moduleId, callerId)
                    recordTypeFeatures(node.type, acc, moduleId)
                }
                is UnaryOpNode -> {
                    if (node.operator == "!!") {
                        addFeature(acc, moduleId, "checks.null-assertion")
                    }
                    fun walkIndexAssignIfPresent() {
                        node.indexAssignCall?.let { setCall ->
                            addFeature(acc, moduleId, "calls.operator-overloading")
                            val setRef = setCall.functionRefName ?: "set"
                            val setTargetId = setCall.resolvedOwnerTypeName?.let { memberIdByOwnerAndRef["$it::$setRef"] }
                                ?: idByTransformedRef[setRef]
                                ?: env.findBuiltinApiId(setRef)
                                ?: setRef
                            implicitOps += ImplicitOpRecord(
                                callerDeclarationId = callerId,
                                kind = ImplicitOpKind.OPERATOR_CALL,
                                targetId = setTargetId,
                                span = spanOf(node.position),
                            )
                            walkExprOrStmt(setCall, acc, moduleId, callerId)
                        }
                    }
                    node.call?.let { opCall ->
                        addFeature(acc, moduleId, "calls.operator-overloading")
                        val targetRef = opCall.functionRefName ?: node.operator
                        val targetId = opCall.resolvedOwnerTypeName?.let { memberIdByOwnerAndRef["$it::$targetRef"] }
                            ?: idByTransformedRef[targetRef]
                            ?: env.findBuiltinApiId(targetRef)
                            ?: targetRef
                        implicitOps += ImplicitOpRecord(
                            callerDeclarationId = callerId,
                            kind = ImplicitOpKind.OPERATOR_CALL,
                            targetId = targetId,
                            span = spanOf(node.position),
                        )
                        walkExprOrStmt(opCall, acc, moduleId, callerId)
                        walkIndexAssignIfPresent()
                        return
                    }
                    walkExprOrStmt(node.node, acc, moduleId, callerId)
                    walkIndexAssignIfPresent()
                    recordTypeFeatures(node.type, acc, moduleId)
                }
                is IndexOpNode -> {
                    addFeature(acc, moduleId, "calls.operator-overloading")
                    node.call?.let { opCall ->
                        val targetRef = opCall.functionRefName ?: "get"
                        val targetId = opCall.resolvedOwnerTypeName?.let { memberIdByOwnerAndRef["$it::$targetRef"] }
                            ?: idByTransformedRef[targetRef]
                            ?: env.findBuiltinApiId(targetRef)
                            ?: targetRef
                        implicitOps += ImplicitOpRecord(
                            callerDeclarationId = callerId,
                            kind = ImplicitOpKind.OPERATOR_CALL,
                            targetId = targetId,
                            span = spanOf(node.position),
                        )
                        walkExprOrStmt(opCall, acc, moduleId, callerId)
                        return
                    }
                    walkExprOrStmt(node.subject, acc, moduleId, callerId)
                    node.arguments.forEach { walkExprOrStmt(it, acc, moduleId, callerId) }
                }
                is InfixFunctionCallNode -> {
                    if (node.functionName !in setOf("is", "!is", "in", "!in")) {
                        addFeature(acc, moduleId, "calls.infix")
                    }
                    if (node.functionName in setOf("shl", "shr", "ushr")) {
                        addFeature(acc, moduleId, "calls.shifts")
                    } else if (node.functionName in setOf("and", "or", "xor")) {
                        addFeature(acc, moduleId, "calls.bitwise")
                    }
                    if (node.call != null) {
                        walkExprOrStmt(node.call, acc, moduleId, callerId)
                        return
                    }
                    walkExprOrStmt(node.node1, acc, moduleId, callerId)
                    walkExprOrStmt(node.node2, acc, moduleId, callerId)
                }
                is ElvisOpNode -> {
                    addFeature(acc, moduleId, "types.nullable")
                    walkExprOrStmt(node.primaryNode, acc, moduleId, callerId)
                    walkExprOrStmt(node.fallbackNode, acc, moduleId, callerId)
                }
                is AsOpNode -> {
                    addFeature(acc, moduleId, "checks.type-cast")
                    if (node.isNullable) addFeature(acc, moduleId, "types.nullable")
                    walkExprOrStmt(node.expression, acc, moduleId, callerId)
                    recordTypeFeatures(node.type, acc, moduleId)
                }
                is AssignmentNode -> {
                    node.wholeFunctionCall?.let { opCall ->
                        addFeature(acc, moduleId, "calls.operator-overloading")
                        val targetRef = opCall.functionRefName ?: node.operator
                        implicitOps += ImplicitOpRecord(
                            callerDeclarationId = callerId,
                            kind = ImplicitOpKind.OPERATOR_CALL,
                            targetId = opCall.resolvedOwnerTypeName?.let { memberIdByOwnerAndRef["$it::$targetRef"] }
                                ?: idByTransformedRef[targetRef]
                                ?: env.findBuiltinApiId(targetRef)
                                ?: targetRef,
                            span = spanOf(node.position),
                        )
                        walkExprOrStmt(opCall, acc, moduleId, callerId)
                        return
                    }
                    var walkedSubjectAndValue = false
                    node.preAssignFunctionCall?.let { opCall ->
                        addFeature(acc, moduleId, "calls.operator-overloading")
                        val targetRef = opCall.functionRefName ?: node.operator
                        implicitOps += ImplicitOpRecord(
                            callerDeclarationId = callerId,
                            kind = ImplicitOpKind.OPERATOR_CALL,
                            targetId = opCall.resolvedOwnerTypeName?.let { memberIdByOwnerAndRef["$it::$targetRef"] }
                                ?: idByTransformedRef[targetRef]
                                ?: env.findBuiltinApiId(targetRef)
                                ?: targetRef,
                            span = spanOf(node.position),
                        )
                        walkExprOrStmt(opCall, acc, moduleId, callerId)
                        walkedSubjectAndValue = true
                    }
                    node.assignFunctionCall?.let { opCall ->
                        addFeature(acc, moduleId, "calls.operator-overloading")
                        val targetRef = opCall.functionRefName ?: "set"
                        implicitOps += ImplicitOpRecord(
                            callerDeclarationId = callerId,
                            kind = ImplicitOpKind.OPERATOR_CALL,
                            targetId = opCall.resolvedOwnerTypeName?.let { memberIdByOwnerAndRef["$it::$targetRef"] }
                                ?: idByTransformedRef[targetRef]
                                ?: env.findBuiltinApiId(targetRef)
                                ?: targetRef,
                            span = spanOf(node.position),
                        )
                        walkExprOrStmt(opCall, acc, moduleId, callerId)
                        if (node.operator != "=") {
                            (node.subject as? IndexOpNode)?.call?.let { getCall ->
                                walkExprOrStmt(getCall, acc, moduleId, callerId)
                            }
                            if (!walkedSubjectAndValue) {
                                walkExprOrStmt(node.value, acc, moduleId, callerId)
                            }
                        }
                        return
                    }
                    if (!walkedSubjectAndValue) {
                        walkExprOrStmt(node.subject, acc, moduleId, callerId)
                        walkExprOrStmt(node.value, acc, moduleId, callerId)
                    }
                }
                is LambdaLiteralNode -> {
                    addFeature(acc, moduleId, "calls.lambda")
                    if (node.label != null) addFeature(acc, moduleId, "syntax.labels")
                    val refs = node.accessedRefs
                    if (refs != null && (refs.properties.isNotEmpty() || refs.functions.isNotEmpty() || refs.extensionFunctions.isNotEmpty())) {
                        addFeature(acc, moduleId, "calls.capturing-lambda")
                        for (propRef in refs.properties) {
                            captures += CaptureRecord(
                                ownerDeclarationId = callerId,
                                lambdaSpan = spanOf(node.position),
                                capturedSymbolId = idByTransformedRef[propRef] ?: propRef,
                                isMutable = mutabilityByRef[propRef] ?: false,
                            )
                        }
                    }
                    node.valueParameters.forEach { vp ->
                        vp.transformedRefName?.let { mutabilityByRef[it] = false }
                        recordTypeFeatures(vp.declaredType ?: vp.inferredType, acc, moduleId)
                    }
                    walkExprOrStmt(node.body, acc, moduleId, callerId)
                }
                is CallableReferenceNode -> {
                    addFeature(acc, moduleId, "calls.callable-reference")
                    recordTypeFeatures(node.receiver ?: node.resolvedUnboundReceiver, acc, moduleId)
                    if (node.boundReceiver != null && node.resolvedUnboundReceiver == null) {
                        walkExprOrStmt(node.boundReceiver, acc, moduleId, callerId)
                    }
                    walkExprOrStmt(node.lambda, acc, moduleId, callerId)
                }
                is BlockNode -> node.statements.forEach { walkExprOrStmt(it, acc, moduleId, callerId) }
                is ReturnNode -> {
                    if (node.returnToLabel.isNotEmpty()) addFeature(acc, moduleId, "syntax.labels")
                    walkExprOrStmt(node.value, acc, moduleId, callerId)
                }
                is BreakNode -> {
                    if (node.returnToLabel.isNotEmpty()) addFeature(acc, moduleId, "syntax.labels")
                }
                is ContinueNode -> {
                    if (node.returnToLabel.isNotEmpty()) addFeature(acc, moduleId, "syntax.labels")
                }
                is IfNode -> {
                    walkExprOrStmt(node.condition, acc, moduleId, callerId)
                    walkExprOrStmt(node.trueBlock, acc, moduleId, callerId)
                    walkExprOrStmt(node.falseBlock, acc, moduleId, callerId)
                }
                is WhileNode -> {
                    if (node.label != null) addFeature(acc, moduleId, "syntax.labels")
                    walkExprOrStmt(node.condition, acc, moduleId, callerId)
                    walkExprOrStmt(node.body, acc, moduleId, callerId)
                }
                is DoWhileNode -> {
                    if (node.label != null) addFeature(acc, moduleId, "syntax.labels")
                    walkExprOrStmt(node.body, acc, moduleId, callerId)
                    walkExprOrStmt(node.condition, acc, moduleId, callerId)
                }
                is ForNode -> {
                    if (node.label != null) addFeature(acc, moduleId, "syntax.labels")
                    implicitOps += ImplicitOpRecord(
                        callerDeclarationId = callerId,
                        kind = ImplicitOpKind.ITERATOR,
                        targetId = "iterator()",
                        span = spanOf(node.subject.position),
                    )
                    walkExprOrStmt(node.subject, acc, moduleId, callerId)
                    node.variables.forEach { v ->
                        v.transformedRefName?.let { mutabilityByRef[it] = false }
                        recordTypeFeatures(v.declaredType ?: v.inferredType, acc, moduleId)
                    }
                    walkExprOrStmt(node.body, acc, moduleId, callerId)
                }
                is WhenNode -> {
                    addFeature(acc, moduleId, "syntax.when")
                    node.subject?.let { subj ->
                        subj.valueTransformedRefName?.let { mutabilityByRef[it] = false }
                        walkExprOrStmt(subj.value, acc, moduleId, callerId)
                        recordTypeFeatures(subj.declaredType ?: subj.type, acc, moduleId)
                    }
                    node.entries.forEach { entry ->
                        entry.conditions.forEach { cond ->
                            cond.call?.let { walkExprOrStmt(it, acc, moduleId, callerId) }
                            walkExprOrStmt(cond.expression, acc, moduleId, callerId)
                        }
                        walkExprOrStmt(entry.body, acc, moduleId, callerId)
                    }
                }
                is TryNode -> {
                    addFeature(acc, moduleId, "syntax.try-catch")
                    walkExprOrStmt(node.mainBlock, acc, moduleId, callerId)
                    node.catchBlocks.forEach { c ->
                        c.valueTransformedRefName?.let { mutabilityByRef[it] = false }
                        recordTypeFeatures(c.catchType, acc, moduleId)
                        walkExprOrStmt(c.block, acc, moduleId, callerId)
                    }
                    walkExprOrStmt(node.finallyBlock, acc, moduleId, callerId)
                }
                is ThrowNode -> {
                    addFeature(acc, moduleId, "syntax.try-catch")
                    walkExprOrStmt(node.value, acc, moduleId, callerId)
                }
                is PropertyDeclarationNode -> {
                    node.transformedRefName?.let { mutabilityByRef[it] = node.isMutable }
                    if (PropertyModifier.const in node.declaredModifiers) {
                        addFeature(acc, moduleId, "syntax.const-val")
                    }
                    recordTypeFeatures(node.declaredType ?: node.inferredType, acc, moduleId)
                    if (node.delegate != null) {
                        addFeature(acc, moduleId, "syntax.delegation")
                        node.delegation?.let { del ->
                            implicitOps += ImplicitOpRecord(
                                callerDeclarationId = callerId,
                                kind = ImplicitOpKind.DELEGATE_GET,
                                targetId = del.getValue.functionRefName ?: "getValue",
                                span = spanOf(node.position),
                            )
                            del.setValue?.let { sv ->
                                implicitOps += ImplicitOpRecord(
                                    callerDeclarationId = callerId,
                                    kind = ImplicitOpKind.DELEGATE_SET,
                                    targetId = sv.functionRefName ?: "setValue",
                                    span = spanOf(node.position),
                                )
                            }
                        }
                        walkExprOrStmt(node.delegate, acc, moduleId, callerId)
                    } else {
                        walkExprOrStmt(node.initialValue, acc, moduleId, callerId)
                    }
                    node.accessors?.getter?.let { walkExprOrStmt(it.body, acc, moduleId, callerId) }
                    node.accessors?.setter?.let { walkExprOrStmt(it.body, acc, moduleId, callerId) }
                }
                is TypeAliasDeclarationNode -> {
                    addFeature(acc, moduleId, "syntax.typealias")
                    if (node.typeParameters.isNotEmpty()) {
                        addFeature(acc, moduleId, "types.generics")
                    }
                    recordTypeFeatures(node.targetType, acc, moduleId)
                }
                is DestructuringDeclarationNode -> {
                    addFeature(acc, moduleId, "syntax.destructuring")
                    walkExprOrStmt(node.holder, acc, moduleId, callerId)
                    node.parts.forEachIndexed { idx, part ->
                        implicitOps += ImplicitOpRecord(
                            callerDeclarationId = callerId,
                            kind = ImplicitOpKind.DESTRUCTURING_COMPONENT,
                            targetId = "component${idx + 1}",
                            span = spanOf(part.position),
                        )
                        walkExprOrStmt(part, acc, moduleId, callerId)
                    }
                }
                is FunctionDeclarationNode -> {
                    if (FunctionModifier.tailrec in node.modifiers) {
                        addFeature(acc, moduleId, "calls.tailrec")
                    }
                    if (FunctionModifier.inline in node.modifiers) {
                        addFeature(acc, moduleId, "calls.inline")
                    }
                    node.valueParameters.forEach { vp ->
                        vp.transformedRefName?.let { mutabilityByRef[it] = false }
                        recordTypeFeatures(vp.declaredType ?: vp.inferredType, acc, moduleId)
                        if (vp.defaultValue != null) {
                            addFeature(acc, moduleId, "syntax.default-arguments")
                            walkExprOrStmt(vp.defaultValue, acc, moduleId, callerId)
                        }
                        if (FunctionValueParameterModifier.vararg in vp.modifiers) {
                            addFeature(acc, moduleId, "syntax.vararg")
                        }
                    }
                    walkExprOrStmt(node.body, acc, moduleId, callerId)
                }
                is ClassDeclarationNode -> {
                    when {
                        node.isCompanionObject -> addFeature(acc, moduleId, "syntax.companion-object")
                        node.isFunInterface -> addFeature(acc, moduleId, "syntax.fun-interface")
                        node.isInterface -> addFeature(acc, moduleId, "syntax.interface")
                        node.isValue -> addFeature(acc, moduleId, "syntax.value-class")
                        else -> addFeature(acc, moduleId, "syntax.class")
                    }
                    node.declarations.forEach { walkExprOrStmt(it, acc, moduleId, callerId) }
                }
                is SecondaryConstructorNode -> {
                    addFeature(acc, moduleId, "syntax.secondary-constructor")
                    if (node.visibility != VisibilityModifier.PUBLIC) {
                        addFeature(acc, moduleId, "syntax.visibility")
                    }
                    node.valueParameters.forEach { vp ->
                        vp.transformedRefName?.let { mutabilityByRef[it] = false }
                        recordTypeFeatures(vp.declaredType ?: vp.inferredType, acc, moduleId)
                        if (vp.defaultValue != null) {
                            addFeature(acc, moduleId, "syntax.default-arguments")
                            walkExprOrStmt(vp.defaultValue, acc, moduleId, callerId)
                        }
                        if (FunctionValueParameterModifier.vararg in vp.modifiers) {
                            addFeature(acc, moduleId, "syntax.vararg")
                        }
                    }
                    node.delegatedCall?.let { walkExprOrStmt(it, acc, moduleId, callerId) }
                        ?: node.delegationArguments.forEach { walkExprOrStmt(it.value, acc, moduleId, callerId) }
                    walkExprOrStmt(node.body, acc, moduleId, callerId)
                }
                is DeclarationsNode -> node.nodes.forEach { walkExprOrStmt(it, acc, moduleId, callerId) }
                is ClassInstanceInitializerNode -> walkExprOrStmt(node.block, acc, moduleId, callerId)
                is FunctionCallArgumentNode -> walkExprOrStmt(node.value, acc, moduleId, callerId)
                is CatchNode -> walkExprOrStmt(node.block, acc, moduleId, callerId)
                is WhenConditionNode -> walkExprOrStmt(node.expression, acc, moduleId, callerId)
                is WhenEntryNode -> walkExprOrStmt(node.body, acc, moduleId, callerId)
                is WhenSubjectNode -> walkExprOrStmt(node.value, acc, moduleId, callerId)
                is EnumEntryNode -> node.call?.let { walkExprOrStmt(it, acc, moduleId, callerId) }
                is ClassParameterNode, is ClassPrimaryConstructorNode, is ClassMemberReferenceNode,
                is FunctionValueParameterNode, is LabelNode, is PropertyAccessorsNode,
                is TypeParameterNode, is ValueParameterDeclarationNode,
                is PackageHeaderNode, is ImportDirectiveNode, is KotlinFileNode,
                is ScriptNode, is ModuleProgramNode -> {}
            }
        }

        val declAccumulators = mutableListOf<DeclAccumulator>()

        fun processTopLevelOrMemberDecl(
            moduleId: String,
            pkg: String,
            filePath: String,
            ownerClassFqn: String?,
            node: ASTNode,
            isObjectClass: Boolean = false,
        ) {
            when (node) {
                is DeclarationsNode -> {
                    val clazz = node.nodes.filterIsInstance<ClassDeclarationNode>().singleOrNull()
                    val inst = node.nodes.filterIsInstance<PropertyDeclarationNode>().singleOrNull()
                    if (clazz != null && inst != null) {
                        processTopLevelOrMemberDecl(moduleId, pkg, filePath, ownerClassFqn, clazz, isObjectClass = true)
                    } else {
                        node.nodes.forEach { processTopLevelOrMemberDecl(moduleId, pkg, filePath, ownerClassFqn, it) }
                    }
                }
                is TypeAliasDeclarationNode -> {
                    val tid = if (node.fullQualifiedName.isNotEmpty()) node.fullQualifiedName
                    else if (pkg.isEmpty()) node.name else "$pkg.${node.name}"
                    val typeParams = if (node.typeParameters.isEmpty()) "" else "<${node.typeParameters.joinToString(",") { it.name }}>"
                    val targetStr = canonicalTypeName(node.targetType)
                    val acc = DeclAccumulator(
                        id = tid,
                        moduleId = moduleId,
                        packageName = pkg,
                        file = filePath,
                        name = node.name,
                        kind = DeclarationKind.TYPEALIAS,
                        visibility = mapVisibility(node.visibility),
                        signature = "typealias $tid$typeParams = $targetStr",
                        returnType = targetStr,
                        span = spanOf(node.position),
                    )
                    declAccumulators += acc
                    addFeature(acc, moduleId, "syntax.typealias")
                    if (node.visibility != VisibilityModifier.PUBLIC) {
                        addFeature(acc, moduleId, "syntax.visibility")
                    }
                    if (node.typeParameters.isNotEmpty()) {
                        addFeature(acc, moduleId, "types.generics")
                        node.typeParameters.forEach { recordTypeFeatures(it.typeUpperBound, acc, moduleId) }
                    }
                    recordTypeFeatures(node.targetType, acc, moduleId)
                }
                is ClassDeclarationNode -> {
                    val cid = classDeclId(pkg, node)
                    val kind = when {
                        isObjectClass || node.isCompanionObject || node.isObject -> DeclarationKind.OBJECT
                        node.isInterface -> DeclarationKind.INTERFACE
                        ClassModifier.enum in node.modifiers -> DeclarationKind.ENUM_CLASS
                        else -> DeclarationKind.CLASS
                    }
                    val typeParams = if (node.typeParameters.isEmpty()) "" else "<${node.typeParameters.joinToString(",") { it.name }}>"
                    val acc = DeclAccumulator(
                        id = cid,
                        moduleId = moduleId,
                        packageName = pkg,
                        file = filePath,
                        name = node.name,
                        kind = kind,
                        visibility = mapVisibility(node.visibility),
                        signature = "${kind.name.lowercase()} $cid$typeParams",
                        returnType = cid,
                        span = spanOf(node.position),
                    )
                    declAccumulators += acc
                    when {
                        node.isCompanionObject -> addFeature(acc, moduleId, "syntax.companion-object")
                        isObjectClass || node.isObject -> addFeature(acc, moduleId, "syntax.object")
                        node.isInterface -> {
                            if (node.isFunInterface) addFeature(acc, moduleId, "syntax.fun-interface")
                            else addFeature(acc, moduleId, "syntax.interface")
                            if (node.isSealed) addFeature(acc, moduleId, "syntax.sealed-class")
                        }
                        ClassModifier.enum in node.modifiers -> addFeature(acc, moduleId, "syntax.enum-class")
                        node.isData -> addFeature(acc, moduleId, "syntax.data-class")
                        node.isValue -> addFeature(acc, moduleId, "syntax.value-class")
                        node.isSealed -> addFeature(acc, moduleId, "syntax.sealed-class")
                        else -> addFeature(acc, moduleId, "syntax.class")
                    }
                    if (node.visibility != VisibilityModifier.PUBLIC) {
                        addFeature(acc, moduleId, "syntax.visibility")
                    }
                    if (node.typeParameters.isNotEmpty()) {
                        addFeature(acc, moduleId, "types.generics")
                        node.typeParameters.forEach { recordTypeFeatures(it.typeUpperBound, acc, moduleId) }
                    }
                    node.primaryConstructor?.parameters?.forEach { p ->
                        if (p.visibility != VisibilityModifier.PUBLIC) addFeature(acc, moduleId, "syntax.visibility")
                        val paramType = p.parameter.declaredType ?: p.parameter.inferredType
                        recordTypeFeatures(paramType, acc, moduleId)
                        if (p.parameter.defaultValue != null) {
                            addFeature(acc, moduleId, "syntax.default-arguments")
                            walkExprOrStmt(p.parameter.defaultValue, acc, moduleId, cid)
                        }
                        if (p.isProperty) {
                            val propId = "$cid.${p.parameter.name}"
                            val propTypeStr = paramType?.let { canonicalTypeName(it) }
                            val pAcc = DeclAccumulator(
                                id = propId,
                                moduleId = moduleId,
                                packageName = pkg,
                                file = filePath,
                                name = p.parameter.name,
                                kind = DeclarationKind.PROPERTY,
                                visibility = mapVisibility(p.visibility),
                                signature = "${if (p.isMutable) "var" else "val"} ${p.parameter.name}${propTypeStr?.let { ": $it" }.orEmpty()}",
                                returnType = propTypeStr,
                                span = spanOf(p.parameter.position),
                            )
                            if (p.visibility != VisibilityModifier.PUBLIC) addFeature(pAcc, moduleId, "syntax.visibility")
                            recordTypeFeatures(paramType, pAcc, moduleId)
                            declAccumulators += pAcc
                        }
                    }
                    node.superInvocations?.forEach { walkExprOrStmt(it, acc, moduleId, cid) }
                    node.enumEntries.forEach { walkExprOrStmt(it, acc, moduleId, cid) }
                    node.declarations.forEach { member ->
                        when (member) {
                            is FunctionDeclarationNode, is PropertyDeclarationNode, is ClassDeclarationNode -> {
                                processTopLevelOrMemberDecl(moduleId, pkg, filePath, cid, member)
                            }
                            else -> walkExprOrStmt(member, acc, moduleId, cid)
                        }
                    }
                }
                is FunctionDeclarationNode -> {
                    val fid = functionDeclId(pkg, filePath, ownerClassFqn, node)
                    val retTypeStr = runCatching { canonicalTypeName(node.returnType) }.getOrNull()
                    val sig = buildString {
                        append("fun ")
                        if (node.typeParameters.isNotEmpty()) {
                            append('<').append(node.typeParameters.joinToString(",") { it.name }).append("> ")
                        }
                        node.receiver?.let { append(canonicalTypeName(it)).append('.') }
                        append(node.name)
                        append('(')
                        append(node.valueParameters.joinToString(", ") { "${it.name}: ${canonicalTypeName(it.type)}" })
                        append(')')
                        if (retTypeStr != null) append(": ").append(retTypeStr)
                    }
                    val acc = DeclAccumulator(
                        id = fid,
                        moduleId = moduleId,
                        packageName = pkg,
                        file = filePath,
                        name = node.name,
                        kind = DeclarationKind.FUNCTION,
                        visibility = mapVisibility(node.visibility),
                        signature = sig,
                        returnType = retTypeStr,
                        span = spanOf(node.position),
                    )
                    declAccumulators += acc
                    if (node.visibility != VisibilityModifier.PUBLIC) {
                        addFeature(acc, moduleId, "syntax.visibility")
                    }
                    if (node.receiver != null) {
                        addFeature(acc, moduleId, "syntax.extension-function")
                        recordTypeFeatures(node.receiver, acc, moduleId)
                    }
                    if (node.typeParameters.isNotEmpty()) {
                        addFeature(acc, moduleId, "types.generics")
                        node.typeParameters.forEach { recordTypeFeatures(it.typeUpperBound, acc, moduleId) }
                    }
                    if (FunctionModifier.operator in node.modifiers) {
                        addFeature(acc, moduleId, "calls.operator-overloading")
                        if (node.name == "invoke") {
                            addFeature(acc, moduleId, "calls.operator-invoke")
                        }
                    }
                    if (FunctionModifier.infix in node.modifiers) {
                        addFeature(acc, moduleId, "calls.infix")
                    }
                    if (FunctionModifier.tailrec in node.modifiers) {
                        addFeature(acc, moduleId, "calls.tailrec")
                    }
                    if (FunctionModifier.inline in node.modifiers) {
                        addFeature(acc, moduleId, "calls.inline")
                    }
                    node.valueParameters.forEach { vp ->
                        vp.transformedRefName?.let { mutabilityByRef[it] = false }
                        recordTypeFeatures(vp.declaredType ?: vp.inferredType, acc, moduleId)
                        if (vp.defaultValue != null) {
                            addFeature(acc, moduleId, "syntax.default-arguments")
                            walkExprOrStmt(vp.defaultValue, acc, moduleId, fid)
                        }
                        if (FunctionValueParameterModifier.vararg in vp.modifiers) {
                            addFeature(acc, moduleId, "syntax.vararg")
                        }
                    }
                    recordTypeFeatures(node.declaredReturnType ?: node.inferredReturnType, acc, moduleId)
                    walkExprOrStmt(node.body, acc, moduleId, fid)
                }
                is PropertyDeclarationNode -> {
                    val pid = propertyDeclId(pkg, filePath, ownerClassFqn, node)
                    val typeStr = runCatching { canonicalTypeName(node.type) }.getOrNull()
                    val sig = "${if (node.isMutable) "var" else "val"} ${node.receiver?.let { "${canonicalTypeName(it)}." }.orEmpty()}${node.name}${typeStr?.let { ": $it" }.orEmpty()}"
                    val acc = DeclAccumulator(
                        id = pid,
                        moduleId = moduleId,
                        packageName = pkg,
                        file = filePath,
                        name = node.name,
                        kind = DeclarationKind.PROPERTY,
                        visibility = mapVisibility(node.visibility),
                        signature = sig,
                        returnType = typeStr,
                        span = spanOf(node.position),
                    )
                    declAccumulators += acc
                    if (PropertyModifier.const in node.declaredModifiers) {
                        addFeature(acc, moduleId, "syntax.const-val")
                    }
                    if (node.visibility != VisibilityModifier.PUBLIC) {
                        addFeature(acc, moduleId, "syntax.visibility")
                    }
                    if (node.receiver != null) {
                        addFeature(acc, moduleId, "syntax.extension-property")
                        recordTypeFeatures(node.receiver, acc, moduleId)
                    }
                    recordTypeFeatures(node.declaredType ?: node.inferredType, acc, moduleId)
                    if (node.delegate != null) {
                        addFeature(acc, moduleId, "syntax.delegation")
                        node.delegation?.let { del ->
                            implicitOps += ImplicitOpRecord(
                                callerDeclarationId = pid,
                                kind = ImplicitOpKind.DELEGATE_GET,
                                targetId = del.getValue.functionRefName ?: "getValue",
                                span = spanOf(node.position),
                            )
                            del.setValue?.let { sv ->
                                implicitOps += ImplicitOpRecord(
                                    callerDeclarationId = pid,
                                    kind = ImplicitOpKind.DELEGATE_SET,
                                    targetId = sv.functionRefName ?: "setValue",
                                    span = spanOf(node.position),
                                )
                            }
                        }
                        walkExprOrStmt(node.delegate, acc, moduleId, pid)
                    } else {
                        walkExprOrStmt(node.initialValue, acc, moduleId, pid)
                    }
                    node.accessors?.getter?.let { walkExprOrStmt(it.body, acc, moduleId, pid) }
                    node.accessors?.setter?.let { walkExprOrStmt(it.body, acc, moduleId, pid) }
                }
                else -> {
                    walkExprOrStmt(node, null, moduleId, "<script>")
                }
            }
        }

        when (val root = program.rootNode) {
            is ModuleProgramNode -> {
                for (file in root.files) {
                    if (file.packageHeader != null || file.imports.isNotEmpty()) {
                        addFeature(null, file.moduleId, "syntax.packages-imports")
                    }
                    for (decl in file.declarations) {
                        processTopLevelOrMemberDecl(file.moduleId, file.packageName, file.path, null, decl)
                    }
                }
                root.entryExpression?.let { walkExprOrStmt(it, null, root.files.lastOrNull()?.moduleId ?: "<entry>", "<entry>") }
            }
            is ScriptNode -> {
                val scriptFile = root.position.filename.ifEmpty { "<script>" }
                for (stmt in root.nodes) {
                    when (stmt) {
                        is ClassDeclarationNode, is DeclarationsNode, is FunctionDeclarationNode, is PropertyDeclarationNode, is TypeAliasDeclarationNode -> {
                            processTopLevelOrMemberDecl("<script>", "", scriptFile, null, stmt)
                        }
                        else -> walkExprOrStmt(stmt, null, "<script>", "<script>")
                    }
                }
            }
            else -> {
                walkExprOrStmt(root, null, "<script>", "<script>")
            }
        }

        // Detect direct & mutual recursion across declarations
        val recursiveIds = findRecursiveDeclarations(directCallEdges)
        for (acc in declAccumulators) {
            if (acc.id in recursiveIds) {
                addFeature(acc, acc.moduleId, "calls.recursion")
            }
        }

        for (acc in declAccumulators) {
            val compactedFeatures = registry.expand(registry.compact(acc.rawFeatures))
            declarations += DeclarationRecord(
                id = acc.id,
                moduleId = acc.moduleId,
                packageName = acc.packageName,
                file = acc.file,
                name = acc.name,
                kind = acc.kind,
                visibility = acc.visibility,
                signature = acc.signature,
                returnType = acc.returnType,
                span = acc.span,
                directReferences = freezeList(acc.directReferences.sorted()),
                directFeatures = freezeList(compactedFeatures),
                directApiIds = freezeList(acc.directApiIds.sorted()),
                directCapabilities = freezeList(acc.directCapabilities.sorted()),
                unknownFacts = freezeList(acc.unknownFacts.sorted()),
            )
        }

        val moduleRecords = program.modules.map { info ->
            val mFeatures = registry.expand(registry.compact(moduleRawFeatures[info.moduleId].orEmpty()))
            CheckedModuleRecord(
                moduleId = info.moduleId,
                files = freezeList(info.files),
                packages = freezeList(info.packages),
                dependencies = freezeList(info.dependencies),
                topLevelInitOrder = freezeList(info.topLevelInitOrder),
                requirements = RequirementsRecord(
                    registryId = CORE_REGISTRY_ID,
                    features = freezeList(mFeatures),
                    apiIds = freezeList(moduleApiIds[info.moduleId].orEmpty().sorted()),
                    capabilities = freezeList(moduleCapabilities[info.moduleId].orEmpty().sorted()),
                    unknown = freezeList(moduleUnknowns[info.moduleId].orEmpty().sorted()),
                ),
            )
        }

        val programRequirements = RequirementsRecord(
            registryId = CORE_REGISTRY_ID,
            features = freezeList(registry.expand(registry.compact(globalRawFeatures))),
            apiIds = freezeList(globalApiIds.sorted()),
            capabilities = freezeList(globalCapabilities.sorted()),
            unknown = freezeList(globalUnknowns.sorted()),
        )

        val inferredMemoryEffects = XmmSemanticVerifier.inferMemoryEffects(
            rootNode = program.rootNode,
            env = env,
            idByTransformedRef = idByTransformedRef,
            memberIdByOwnerAndRef = memberIdByOwnerAndRef,
        )

        return CheckedProgramView(
            apiVersion = TOOLING_API_VERSION,
            mode = program.mode,
            registryId = CORE_REGISTRY_ID,
            environmentFingerprint = env.policyFingerprint,
            surfaceFingerprint = env.surfaceFingerprint,
            modules = freezeList(moduleRecords),
            declarations = freezeList(declarations),
            callSites = freezeList(callSites),
            implicitOperations = freezeList(implicitOps),
            captures = freezeList(captures),
            literalPositions = freezeSet(program.literalPositions),
            literalsRead = freezeSet(program.literalsRead),
            literalPositionsByFile = freezeMap(program.literalPositionsByFile.mapValues { freezeSet(it.value) }),
            literalsReadByFile = freezeMap(program.literalsReadByFile.mapValues { freezeSet(it.value) }),
            literalDependencies = freezeList(program.literalDependencies),
            negativeLookups = freezeList(program.negativeLookups),
            requirements = programRequirements,
            diagnostics = emptyList(),
            memoryEffects = freezeMap(inferredMemoryEffects),
        )
    }

    private fun findRecursiveDeclarations(edges: Map<String, Set<String>>): Set<String> {
        val recursive = HashSet<String>()
        for (start in edges.keys) {
            val visited = HashSet<String>()
            val queue = ArrayDeque<String>()
            for (next in edges[start].orEmpty()) {
                if (next == start) {
                    recursive += start
                    break
                }
                if (visited.add(next)) queue.addLast(next)
            }
            if (start in recursive) continue
            while (queue.isNotEmpty()) {
                val cur = queue.removeFirst()
                for (next in edges[cur].orEmpty()) {
                    if (next == start) {
                        recursive += start
                        queue.clear()
                        break
                    }
                    if (visited.add(next)) queue.addLast(next)
                }
            }
        }
        return recursive
    }

    private val BASELINE_PRIMITIVES = setOf("Int", "Boolean", "Unit")
}
