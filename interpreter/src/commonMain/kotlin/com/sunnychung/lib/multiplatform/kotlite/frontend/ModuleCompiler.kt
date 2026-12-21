package com.sunnychung.lib.multiplatform.kotlite.frontend

import com.sunnychung.lib.multiplatform.kotlite.Parser
import com.sunnychung.lib.multiplatform.kotlite.SemanticAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.error.SemanticException
import com.sunnychung.lib.multiplatform.kotlite.lexer.Lexer
import com.sunnychung.lib.multiplatform.kotlite.model.ASTNode
import com.sunnychung.lib.multiplatform.kotlite.model.AsOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.AssignmentNode
import com.sunnychung.lib.multiplatform.kotlite.model.BinaryOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.BlockNode
import com.sunnychung.lib.multiplatform.kotlite.model.CallableReferenceNode
import com.sunnychung.lib.multiplatform.kotlite.model.CallableType
import com.sunnychung.lib.multiplatform.kotlite.model.ClassDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.ClassDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.ClassInstanceInitializerNode
import com.sunnychung.lib.multiplatform.kotlite.model.ClassModifier
import com.sunnychung.lib.multiplatform.kotlite.model.DataType
import com.sunnychung.lib.multiplatform.kotlite.model.DeclarationsNode
import com.sunnychung.lib.multiplatform.kotlite.model.DestructuringDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.DoWhileNode
import com.sunnychung.lib.multiplatform.kotlite.model.ElvisOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.ExtensionFunctionLookupResult
import com.sunnychung.lib.multiplatform.kotlite.model.ExtensionProperty
import com.sunnychung.lib.multiplatform.kotlite.model.FindCallableResult
import com.sunnychung.lib.multiplatform.kotlite.model.ForNode
import com.sunnychung.lib.multiplatform.kotlite.model.FrontendBudgetTracker
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionBodyFormat
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionCallArgumentInfo
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionCallNode
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionModifier
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionTypeNode
import com.sunnychung.lib.multiplatform.kotlite.model.IfNode
import com.sunnychung.lib.multiplatform.kotlite.model.IndexOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.InfixFunctionCallNode
import com.sunnychung.lib.multiplatform.kotlite.model.KotlinFileNode
import com.sunnychung.lib.multiplatform.kotlite.model.LambdaLiteralNode
import com.sunnychung.lib.multiplatform.kotlite.model.ModuleProgramNode
import com.sunnychung.lib.multiplatform.kotlite.model.NavigationNode
import com.sunnychung.lib.multiplatform.kotlite.model.ObjectType
import com.sunnychung.lib.multiplatform.kotlite.model.PropertyDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.PropertyModifier
import com.sunnychung.lib.multiplatform.kotlite.model.PropertyType
import com.sunnychung.lib.multiplatform.kotlite.model.SecondaryConstructorNode
import com.sunnychung.lib.multiplatform.kotlite.model.ReturnNode
import com.sunnychung.lib.multiplatform.kotlite.model.ScopeType
import com.sunnychung.lib.multiplatform.kotlite.model.SearchFunctionModifier
import com.sunnychung.lib.multiplatform.kotlite.model.SemanticAnalyzerSymbolTable
import com.sunnychung.lib.multiplatform.kotlite.model.SemanticDummyRuntimeValue
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.StringNode
import com.sunnychung.lib.multiplatform.kotlite.model.SymbolTable
import com.sunnychung.lib.multiplatform.kotlite.model.ThrowNode
import com.sunnychung.lib.multiplatform.kotlite.model.TryNode
import com.sunnychung.lib.multiplatform.kotlite.model.TypeAliasDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.TypeNode
import com.sunnychung.lib.multiplatform.kotlite.model.UnaryOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.UserTypeAliasDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.VariableReferenceNode
import com.sunnychung.lib.multiplatform.kotlite.model.VisibilityModifier
import com.sunnychung.lib.multiplatform.kotlite.model.WhenNode
import com.sunnychung.lib.multiplatform.kotlite.model.WhileNode
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckMode
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.LiteralDependencyRecord
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.NegativeLookupRecord

/**
 * Multi-file Kotlin module compiler implementing packages, imports, aliases, star imports,
 * visibility (`public`, `internal`, `private`, `protected`), forward references, recursive
 * inference cycle detection, shared frontend budgets, and deterministic top-level
 * initialization ordering.
 */
internal object ModuleCompiler {

    private class FileRecord(
        val moduleId: String,
        val moduleOrder: Int,
        val fileOrder: Int,
        val path: String,
        val packageName: String,
        val fileNode: KotlinFileNode,
    ) {
        lateinit var scope: ModuleFileSymbolTable
    }

    private sealed class TopLevelEntry(
        val moduleId: String,
        val moduleOrder: Int,
        val file: FileRecord,
        val declOrder: Int,
        val packageName: String,
        val name: String,
        val visibility: VisibilityModifier,
        val position: SourcePosition,
    ) {
        val fqName: String get() = if (packageName.isEmpty()) name else "$packageName.$name"
        val ownerLabel: String
            get() = if (visibility == VisibilityModifier.PRIVATE) file.path else "module '$moduleId'"

        fun isVisibleFrom(consumerFile: FileRecord, consumerVisibleModules: Set<String>): Boolean {
            if (moduleId !in consumerVisibleModules) return false
            return when (visibility) {
                VisibilityModifier.PUBLIC -> true
                VisibilityModifier.INTERNAL -> moduleId == consumerFile.moduleId
                VisibilityModifier.PRIVATE -> file === consumerFile
                VisibilityModifier.PROTECTED -> false
            }
        }
    }

    private class ClassEntry(
        file: FileRecord,
        declOrder: Int,
        val node: ClassDeclarationNode,
        val canonicalFqn: String,
        val isObjectClass: Boolean,
    ) : TopLevelEntry(
        moduleId = file.moduleId,
        moduleOrder = file.moduleOrder,
        file = file,
        declOrder = declOrder,
        packageName = file.packageName,
        name = node.name,
        visibility = node.visibility,
        position = node.position,
    ) {
        val companionName: String = node.declarations
            .filterIsInstance<ClassDeclarationNode>()
            .firstOrNull { it.isCompanionObject }
            ?.name ?: "Companion"
        val companionCanonicalFqn: String get() = "$canonicalFqn.$companionName"
        lateinit var classDefinition: ClassDefinition
        lateinit var nullableDefinition: ClassDefinition
        lateinit var companionDefinition: ClassDefinition
        var nullableCompanionDefinition: ClassDefinition? = null
        var enumEntriesExtension: ExtensionProperty? = null
        var analyzed: Boolean = false
    }

    private class TypeAliasEntry(
        file: FileRecord,
        declOrder: Int,
        val node: TypeAliasDeclarationNode,
        val canonicalFqn: String,
    ) : TopLevelEntry(
        moduleId = file.moduleId,
        moduleOrder = file.moduleOrder,
        file = file,
        declOrder = declOrder,
        packageName = file.packageName,
        name = node.name,
        visibility = node.visibility,
        position = node.position,
    ) {
        val definition: UserTypeAliasDefinition = UserTypeAliasDefinition(
            name = node.name,
            fullQualifiedName = canonicalFqn,
            typeParameters = node.typeParameters,
            targetType = node.targetType,
            visibility = node.visibility,
            declaringModuleId = file.moduleId,
            declaringFile = file.path,
        )
        var analyzed: Boolean = false
    }

    private class FunctionEntry(
        file: FileRecord,
        declOrder: Int,
        val node: FunctionDeclarationNode,
        val canonicalTransformedName: String,
    ) : TopLevelEntry(
        moduleId = file.moduleId,
        moduleOrder = file.moduleOrder,
        file = file,
        declOrder = declOrder,
        packageName = file.packageName,
        name = node.name,
        visibility = node.visibility,
        position = node.position,
    ) {
        val isExtension: Boolean get() = node.receiver != null
        var analyzed: Boolean = false
    }

    private class PropertyEntry(
        file: FileRecord,
        declOrder: Int,
        val node: PropertyDeclarationNode,
        val canonicalTransformedName: String,
        val isObjectInstance: Boolean = false,
        val objectClassEntry: ClassEntry? = null,
    ) : TopLevelEntry(
        moduleId = file.moduleId,
        moduleOrder = file.moduleOrder,
        file = file,
        declOrder = declOrder,
        packageName = file.packageName,
        name = node.name,
        visibility = node.visibility,
        position = node.position,
    ) {
        val isExtension: Boolean get() = node.receiver != null
        var propertyType: PropertyType? = null
        var analyzed: Boolean = false
    }

    private class ModuleFileSymbolTable(
        val file: FileRecord,
        val visibleModules: Set<String>,
        parentScope: SemanticAnalyzerSymbolTable,
        private val ensureFunctionReady: (FunctionEntry) -> Unit,
        private val ensurePropertyReady: (PropertyEntry) -> Unit,
    ) : SemanticAnalyzerSymbolTable(
        scopeLevel = 1,
        scopeName = ":file:${file.moduleId}:${file.path}",
        scopeType = ScopeType.Script,
        parentScope = parentScope,
    ) {
        override val hasCustomClassLookup: Boolean get() = true

        // Explicit, layered maps: localName -> entries (higher precedence wins)
        val sameFileClasses = mutableMapOf<String, ClassEntry>()
        val explicitClasses = mutableMapOf<String, ClassEntry>()
        val explicitBuiltinClasses = mutableMapOf<String, ClassDefinition>()
        val samePkgClasses = mutableMapOf<String, ClassEntry>()
        val starClasses = mutableMapOf<String, MutableList<ClassEntry>>()

        val sameFileFunctions = mutableMapOf<String, MutableList<FunctionEntry>>()
        val explicitFunctions = mutableMapOf<String, MutableList<FunctionEntry>>()
        val explicitBuiltinFunctions = mutableMapOf<String, MutableList<FunctionDeclarationNode>>()
        val samePkgFunctions = mutableMapOf<String, MutableList<FunctionEntry>>()
        val starFunctions = mutableMapOf<String, MutableList<FunctionEntry>>()

        val sameFileExtFunctions = mutableListOf<FunctionEntry>()
        val explicitExtFunctions = mutableListOf<Pair<String, FunctionEntry>>() // localName -> entry
        val samePkgExtFunctions = mutableListOf<FunctionEntry>()
        val starExtFunctions = mutableListOf<FunctionEntry>()

        val sameFileProperties = mutableMapOf<String, PropertyEntry>()
        val explicitProperties = mutableMapOf<String, PropertyEntry>()
        val samePkgProperties = mutableMapOf<String, PropertyEntry>()
        val starProperties = mutableMapOf<String, MutableList<PropertyEntry>>()

        val sameFileExtProperties = mutableListOf<PropertyEntry>()
        val explicitExtProperties = mutableListOf<Pair<String, PropertyEntry>>()
        val samePkgExtProperties = mutableListOf<PropertyEntry>()
        val starExtProperties = mutableListOf<PropertyEntry>()

        // Accessible classes keyed strictly by canonical / package-qualified FQN
        val accessibleClassesByCanonicalFqn = mutableMapOf<String, ClassEntry>()
        val accessibleClassesByPackageFqn = mutableMapOf<String, ClassEntry>()

        // TypeAliases layered maps
        val sameFileTypeAliases = mutableMapOf<String, TypeAliasEntry>()
        val explicitTypeAliases = mutableMapOf<String, TypeAliasEntry>()
        val samePkgTypeAliases = mutableMapOf<String, TypeAliasEntry>()
        val starTypeAliases = mutableMapOf<String, MutableList<TypeAliasEntry>>()
        val accessibleTypeAliasesByCanonicalFqn = mutableMapOf<String, TypeAliasEntry>()
        val accessibleTypeAliasesByPackageFqn = mutableMapOf<String, TypeAliasEntry>()

        // Optional ambiguity tracking (used by entryExpression synthetic scope)
        val ambiguousClassNames = mutableMapOf<String, MutableList<String>>()
        val ambiguousTypeAliasNames = mutableMapOf<String, MutableList<String>>()
        val ambiguousPropertyNames = mutableMapOf<String, MutableList<String>>()

        private fun lookupTypeAliasEntry(name: String): TypeAliasEntry? {
            if ('.' in name || '$' in name) {
                accessibleTypeAliasesByCanonicalFqn[name]?.let { return it }
                accessibleTypeAliasesByPackageFqn[name]?.let { return it }
            }
            sameFileTypeAliases[name]?.let { return it }
            explicitTypeAliases[name]?.let { return it }
            ambiguousTypeAliasNames[name]?.let { candidates ->
                throw SemanticException(
                    SourcePosition.NONE,
                    "Ambiguous typealias `$name`: ${candidates.distinct().sorted().joinToString(", ")}",
                )
            }
            samePkgTypeAliases[name]?.let { return it }
            val stars = starTypeAliases[name]
            if (!stars.isNullOrEmpty()) {
                val distinct = stars.distinctBy { it.canonicalFqn }
                if (distinct.size > 1) {
                    throw SemanticException(
                        SourcePosition.NONE,
                        "Ambiguous typealias `$name` from star imports: ${distinct.map { it.fqName }.sorted().joinToString(", ")}",
                    )
                }
                return distinct.single()
            }
            return accessibleTypeAliasesByCanonicalFqn[name]
        }

        override fun findUserTypeAlias(name: String, isThisScopeOnly: Boolean): Pair<UserTypeAliasDefinition, SymbolTable>? {
            super.findUserTypeAlias(name, isThisScopeOnly = true)?.let { return it }
            lookupTypeAliasEntry(name)?.let { return it.definition to this }
            return if (isThisScopeOnly) null else parentScope?.findUserTypeAlias(name, isThisScopeOnly)
        }

        private fun lookupClassEntry(name: String): ClassEntry? {
            // 1. Canonical mangled FQN or dotted package FQN
            if ('.' in name || '$' in name) {
                accessibleClassesByCanonicalFqn[name]?.let { return it }
                accessibleClassesByPackageFqn[name]?.let { return it }
            }
            // 2. Layered lexical precedence: same-file > explicit import > same-package > star import
            sameFileClasses[name]?.let { return it }
            explicitClasses[name]?.let { return it }
            ambiguousClassNames[name]?.let { candidates ->
                throw SemanticException(
                    SourcePosition.NONE,
                    "Ambiguous class `$name`: ${candidates.distinct().sorted().joinToString(", ")}",
                )
            }
            samePkgClasses[name]?.let { return it }
            val stars = starClasses[name]
            if (!stars.isNullOrEmpty()) {
                val distinct = stars.distinctBy { it.canonicalFqn }
                if (distinct.size > 1) {
                    throw SemanticException(
                        SourcePosition.NONE,
                        "Ambiguous class `$name` from star imports: ${distinct.map { it.fqName }.sorted().joinToString(", ")}",
                    )
                }
                return distinct.single()
            }
            // 3. Fallback to canonical FQN (root-package classes only when not shadowed by Layers 1-4)
            return accessibleClassesByCanonicalFqn[name]
        }

        private fun lookupPropertyEntry(name: String): PropertyEntry? {
            sameFileProperties[name]?.let { return it }
            explicitProperties[name]?.let { return it }
            ambiguousPropertyNames[name]?.let { candidates ->
                throw SemanticException(
                    SourcePosition.NONE,
                    "Ambiguous property `$name`: ${candidates.distinct().sorted().joinToString(", ")}",
                )
            }
            samePkgProperties[name]?.let { return it }
            val stars = starProperties[name]
            if (!stars.isNullOrEmpty()) {
                val distinct = stars.distinctBy { it.canonicalTransformedName }
                if (distinct.size > 1) {
                    throw SemanticException(
                        SourcePosition.NONE,
                        "Ambiguous property `$name` from star imports: ${distinct.map { it.fqName }.sorted().joinToString(", ")}",
                    )
                }
                return distinct.single()
            }
            return null
        }

        private fun materializeProperty(localName: String, entry: PropertyEntry): PropertyType {
            if (entry.propertyType == null) {
                ensurePropertyReady(entry)
            }
            val propType = entry.propertyType
                ?: throw SemanticException(entry.position, "Could not resolve type for property `${entry.name}`")
            if (!super.hasProperty(localName, isThisScopeOnly = true)) {
                putPropertyRaw(localName, propType, entry.canonicalTransformedName)
                assign(localName, SemanticDummyRuntimeValue(propType.type))
            }
            return propType
        }

        override fun findClass(fullQualifiedName: String, isThisScopeOnly: Boolean): Pair<ClassDefinition, SymbolTable>? {
            super.findClass(fullQualifiedName, isThisScopeOnly = true)?.let { return it }
            explicitBuiltinClasses[fullQualifiedName]?.let { return it to this }
            if (fullQualifiedName.endsWith("?")) {
                val base = fullQualifiedName.removeSuffix("?")
                lookupClassEntry(base)?.let { return it.nullableDefinition to this }
                val dotIdx = base.lastIndexOf('.')
                if (dotIdx > 0) {
                    val outer = base.substring(0, dotIdx)
                    val suffix = base.substring(dotIdx + 1)
                    lookupClassEntry(outer)?.let { ce ->
                        if (suffix == ce.companionName && ce.nullableCompanionDefinition != null) {
                            return ce.nullableCompanionDefinition!! to this
                        }
                    }
                }
            } else {
                lookupClassEntry(fullQualifiedName)?.let { return it.classDefinition to this }
                val dotIdx = fullQualifiedName.lastIndexOf('.')
                if (dotIdx > 0) {
                    val outer = fullQualifiedName.substring(0, dotIdx)
                    val suffix = fullQualifiedName.substring(dotIdx + 1)
                    lookupClassEntry(outer)?.let { ce ->
                        if (suffix == ce.companionName) return ce.companionDefinition to this
                    }
                }
            }
            return if (isThisScopeOnly) null else parentScope?.findClass(fullQualifiedName)
        }

        override fun hasProperty(name: String, isThisScopeOnly: Boolean): Boolean {
            if (super.hasProperty(name, isThisScopeOnly = true)) return true
            val entry = lookupPropertyEntry(name)
            if (entry != null) {
                materializeProperty(name, entry)
                return true
            }
            return if (isThisScopeOnly) false else (parentScope?.hasProperty(name) ?: false)
        }

        override fun getPropertyTypeOrNull(name: String, isThisScopeOnly: Boolean): Pair<PropertyType, SymbolTable>? {
            super.getPropertyTypeOrNull(name, isThisScopeOnly = true)?.let { return it }
            val entry = lookupPropertyEntry(name)
            if (entry != null) {
                val propType = materializeProperty(name, entry)
                return propType to this
            }
            return if (isThisScopeOnly) null else parentScope?.getPropertyTypeOrNull(name)
        }

        override fun findFunctionsByOriginalName(
            originalName: String,
            isThisScopeOnly: Boolean,
        ): List<Pair<FunctionDeclarationNode, SymbolTable>> {
            val result = mutableListOf<Pair<FunctionDeclarationNode, SymbolTable>>()
            val seen = HashSet<String>()

            fun addEntries(entries: List<FunctionEntry>?) {
                if (entries == null) return
                for (entry in entries) {
                    if (seen.add(entry.canonicalTransformedName)) {
                        ensureFunctionReady(entry)
                        result += entry.node to this
                    }
                }
            }

            addEntries(sameFileFunctions[originalName])
            val hasExplicit = !explicitFunctions[originalName].isNullOrEmpty() || !explicitBuiltinFunctions[originalName].isNullOrEmpty()
            addEntries(explicitFunctions[originalName])
            explicitBuiltinFunctions[originalName]?.forEach { fn ->
                val ref = fn.transformedRefName ?: fn.name
                if (seen.add(ref)) result += fn to this
            }
            addEntries(samePkgFunctions[originalName])
            // In Kotlin, explicit imports shadow star-imported functions of the same name.
            if (!hasExplicit) {
                addEntries(starFunctions[originalName])
            }

            if (!isThisScopeOnly) {
                (parentScope as? SemanticAnalyzerSymbolTable)
                    ?.findFunctionsByOriginalName(originalName, isThisScopeOnly = false)
                    ?.let { result += it }
            }
            return result
        }

        private fun findFileExtensionFunctions(
            receiverType: DataType,
            functionName: String,
        ): List<ExtensionFunctionLookupResult> {
            val result = mutableListOf<ExtensionFunctionLookupResult>()
            val seen = HashSet<String>()

            fun consider(entry: FunctionEntry, localName: String) {
                if (localName != functionName) return
                if (!seen.add(entry.canonicalTransformedName)) return
                val recvNode = entry.node.receiver ?: return
                // Resolve extension receiver in the DECLARING file's scope (never the consumer's scope!).
                val declaringScope = entry.file.scope
                val declaredRecv = runCatching {
                    val tempScope = if (entry.node.typeParameters.isNotEmpty()) {
                        SemanticAnalyzerSymbolTable(declaringScope.scopeLevel + 1, "<ext-check>", ScopeType.ExtraWrap, declaringScope).also { s ->
                            entry.node.typeParameters.forEach { tp ->
                                s.declareTypeAlias(tp.position, tp.name, tp.typeUpperBound)
                            }
                        }
                    } else declaringScope
                    tempScope.typeNodeToDataType(recvNode)
                }.getOrNull() ?: return
                val receiverChain = listOf(receiverType) + ((receiverType as? ObjectType)?.superTypes ?: emptyList())
                val matches = receiverChain.any { candidate ->
                    declaredRecv.name == candidate.name && (!candidate.isNullable || declaredRecv.isNullable) ||
                        declaredRecv.isConvertibleFrom(candidate)
                }
                if (matches) {
                    ensureFunctionReady(entry)
                    result += ExtensionFunctionLookupResult(entry.node, receiverType, this)
                }
            }

            sameFileExtFunctions.forEach { consider(it, it.name) }
            val hadExplicit = explicitExtFunctions.any { it.first == functionName }
            explicitExtFunctions.forEach { (alias, entry) -> consider(entry, alias) }
            samePkgExtFunctions.forEach { consider(it, it.name) }
            if (!hadExplicit) {
                starExtFunctions.forEach { consider(it, it.name) }
            }
            return result
        }

        override fun findExtensionFunctionsIncludingSuperClasses(
            receiverType: DataType,
            functionName: String,
            isThisScopeOnly: Boolean,
        ): List<ExtensionFunctionLookupResult> {
            val result = mutableListOf<ExtensionFunctionLookupResult>()
            result += findFileExtensionFunctions(receiverType, functionName)
            result += super.findExtensionFunctions(receiverType, functionName, isThisScopeOnly = true).map {
                ExtensionFunctionLookupResult(it.first, receiverType, it.second)
            }
            if (!isThisScopeOnly) {
                (parentScope as? SemanticAnalyzerSymbolTable)
                    ?.findExtensionFunctionsIncludingSuperClasses(receiverType, functionName, isThisScopeOnly = false)
                    ?.let { result += it }
            }
            return result
        }

        override fun findExtensionFunctions(
            receiverType: DataType,
            functionName: String,
            isThisScopeOnly: Boolean,
        ): List<Pair<FunctionDeclarationNode, SymbolTable>> {
            val fromFile = findFileExtensionFunctions(receiverType, functionName)
                .map { it.function to it.symbolTable }
            val fromSelfAndParents = super.findExtensionFunctions(receiverType, functionName, isThisScopeOnly)
            return fromFile + fromSelfAndParents
        }

        override fun findExtensionPropertyByDeclaration(
            resolvedReceiver: TypeNode,
            declaredName: String,
            isThisScopeOnly: Boolean,
        ): Pair<String, ExtensionProperty>? {
            super.findExtensionPropertyByDeclaration(resolvedReceiver, declaredName, isThisScopeOnly = true)?.let { return it }
            val dotIdx = resolvedReceiver.name.lastIndexOf('.')
            if (dotIdx > 0) {
                val base = resolvedReceiver.name.substring(0, dotIdx)
                val suffix = resolvedReceiver.name.substring(dotIdx + 1)
                val entry = lookupClassEntry(base)
                val ext = if (entry != null && suffix == entry.companionName) entry.enumEntriesExtension else null
                if (ext != null && ext.declaredName == declaredName) {
                    return ext.transformedName!! to ext
                }
            }
            fun matchExtProp(entry: PropertyEntry, localName: String): Pair<String, ExtensionProperty>? {
                if (localName != declaredName) return null
                ensurePropertyReady(entry)
                val ext = entry.node.extension?.property ?: return null
                val recv = ext.receiverType ?: return null
                val recvCanon = recv.transformedRefName ?: recv.name
                val targetCanon = resolvedReceiver.transformedRefName ?: resolvedReceiver.name
                if (recvCanon == targetCanon && (!resolvedReceiver.isNullable || recv.isNullable)) {
                    return ext.transformedName!! to ext
                }
                return null
            }
            for (pe in sameFileExtProperties) matchExtProp(pe, pe.name)?.let { return it }
            for ((alias, pe) in explicitExtProperties) matchExtProp(pe, alias)?.let { return it }
            for (pe in samePkgExtProperties) matchExtProp(pe, pe.name)?.let { return it }
            val starMatches = starExtProperties.mapNotNull { matchExtProp(it, it.name) }.distinctBy { it.first }
            if (starMatches.size > 1) {
                throw SemanticException(SourcePosition.NONE, "Ambiguous extension property `$declaredName` from star imports")
            }
            starMatches.singleOrNull()?.let { return it }
            return if (isThisScopeOnly) null else parentScope?.findExtensionPropertyByDeclaration(resolvedReceiver, declaredName, isThisScopeOnly)
        }
    }

    fun compile(
        modules: List<ModuleUnit>,
        executionEnvironment: ExecutionEnvironment,
        entryExpression: String? = null,
        recordSideTableInputs: Boolean = false,
    ): CheckedProgram {
        if (modules.isEmpty()) {
            throw SemanticException(SourcePosition.NONE, "At least one module is required")
        }

        val programEnv = executionEnvironment.isolateForScript?.invoke() ?: executionEnvironment
        val frontendLimits = programEnv.policy.frontendLimits
        val sharedBudget = frontendLimits.takeIf { !it.isUnlimited }?.let { FrontendBudgetTracker(it) }

        // 0. Validate module graph & compute topological order
        val moduleById = LinkedHashMap<String, ModuleUnit>(modules.size)
        for (m in modules) {
            if (m.moduleId.isBlank()) {
                throw SemanticException(SourcePosition.NONE, "Module id must not be blank")
            }
            if (moduleById.containsKey(m.moduleId)) {
                throw SemanticException(SourcePosition.NONE, "Duplicate module id '${m.moduleId}'")
            }
            val seenPaths = HashSet<String>(m.sources.size)
            for (s in m.sources) {
                if (s.path.isBlank()) {
                    throw SemanticException(SourcePosition.NONE, "Source path must not be blank in module '${m.moduleId}'")
                }
                if (!seenPaths.add(s.path)) {
                    throw SemanticException(SourcePosition.NONE, "Duplicate source path '${s.path}' in module '${m.moduleId}'")
                }
            }
            moduleById[m.moduleId] = m
        }
        for (m in modules) {
            for (dep in m.dependencies) {
                if (dep !in moduleById) {
                    throw SemanticException(SourcePosition.NONE, "Module '${m.moduleId}' depends on unknown module '$dep'")
                }
                if (dep == m.moduleId) {
                    throw SemanticException(SourcePosition.NONE, "Cyclic module dependency detected: ${m.moduleId} -> ${m.moduleId}")
                }
            }
        }
        val orderedModules = topologicalSortModules(modules, moduleById)
        val moduleOrderIndex = orderedModules.withIndex().associate { it.value.moduleId to it.index }
        val transitiveVisibleModules = computeTransitiveModules(orderedModules, moduleById)

        // 1. Parse every Kotlin source file under a single shared FrontendBudgetTracker
        val allFiles = mutableListOf<FileRecord>()
        val allLiteralPositions = mutableSetOf<Int>()
        val literalPositionsByFile = LinkedHashMap<String, Set<Int>>()
        val sourceTextsByFile = LinkedHashMap<String, String>()
        var globalFileIdx = 0
        for (mod in orderedModules) {
            val modOrder = moduleOrderIndex.getValue(mod.moduleId)
            for (src in mod.sources) {
                val lexer = Lexer(filename = src.path, code = src.code).also { l ->
                    sharedBudget?.let { l.attachFrontendBudget(it) }
                }
                val parser = Parser(lexer = lexer)
                val fileNode = parser.kotlinFile(moduleId = mod.moduleId, path = src.path)
                val fileLiterals = parser.literalPositions.toSet()
                allLiteralPositions += fileLiterals
                literalPositionsByFile[src.path] = fileLiterals
                sourceTextsByFile[src.path] = src.code
                allFiles += FileRecord(
                    moduleId = mod.moduleId,
                    moduleOrder = modOrder,
                    fileOrder = globalFileIdx++,
                    path = src.path,
                    packageName = fileNode.packageName,
                    fileNode = fileNode,
                )
            }
        }

        val dummyRoot = ModuleProgramNode(
            position = allFiles.firstOrNull()?.fileNode?.position ?: SourcePosition.NONE,
            files = allFiles.map { it.fileNode },
            declarationNodes = emptyList(),
            orderedTopLevelInitializers = emptyList(),
        )
        val analyzer = SemanticAnalyzer(rootNode = dummyRoot, executionEnvironment = programEnv)
        analyzer.attachSharedFrontendBudget(sharedBudget)
        val literalDeps = if (recordSideTableInputs) mutableListOf<LiteralDependencyRecord>() else null
        val negLookups = if (recordSideTableInputs) mutableListOf<NegativeLookupRecord>() else null
        if (recordSideTableInputs) {
            analyzer.literalDependencyRecorder = { literalDeps!!.add(it) }
            analyzer.negativeLookupRecorder = { negLookups!!.add(it) }
        }
        analyzer.allowReplacePredeclaredClass = true

        // 2. Inventory top-level declarations, reject invalid top-level visibility & impersonation
        val classEntries = mutableListOf<ClassEntry>()
        val typeAliasEntries = mutableListOf<TypeAliasEntry>()
        val functionEntries = mutableListOf<FunctionEntry>()
        val propertyEntries = mutableListOf<PropertyEntry>()
        val allEntries = mutableListOf<TopLevelEntry>()
        val claimedClassFqns = HashSet<String>()

        fun checkTopLevelVisibility(pos: SourcePosition, name: String, vis: VisibilityModifier) {
            if (vis == VisibilityModifier.PROTECTED) {
                throw SemanticException(pos, "Modifier 'protected' is not applicable to top-level declaration '$name'")
            }
        }

        fun checkBuiltinImpersonation(pos: SourcePosition, pkg: String, className: String) {
            if ((pkg.isEmpty() || pkg == "kotlin") && analyzer.builtinSymbolTable.findClass(className, isThisScopeOnly = true) != null) {
                throw SemanticException(pos, "Cannot declare top-level class '$className' in package '${pkg.ifEmpty { "<root>" }}': conflicts with built-in type")
            }
        }

        for (file in allFiles) {
            var declIdx = 0
            val pkgPrefix = if (file.packageName.isEmpty()) "" else "${file.packageName}."

            fun registerClass(node: ClassDeclarationNode, isObjectClass: Boolean): ClassEntry {
                checkTopLevelVisibility(node.position, node.name, node.visibility)
                checkBuiltinImpersonation(node.position, file.packageName, node.name)
                val baseFqn = "$pkgPrefix${node.name}"
                val canonicalFqn = when (node.visibility) {
                    VisibilityModifier.PRIVATE -> "$baseFqn\$private${file.fileOrder}"
                    VisibilityModifier.INTERNAL -> "$baseFqn\$internal\$${file.moduleId}"
                    else -> if (claimedClassFqns.add(baseFqn)) baseFqn else "$baseFqn\$mod\$${file.moduleId}"
                }
                node.fullQualifiedName = canonicalFqn
                val entry = ClassEntry(
                    file = file,
                    declOrder = declIdx++,
                    node = node,
                    canonicalFqn = canonicalFqn,
                    isObjectClass = isObjectClass,
                )
                classEntries += entry
                allEntries += entry
                return entry
            }

            fun registerProperty(node: PropertyDeclarationNode, isObjectInstance: Boolean = false, objClass: ClassEntry? = null): PropertyEntry {
                checkTopLevelVisibility(node.position, node.name, node.visibility)
                val visTag = when (node.visibility) {
                    VisibilityModifier.PRIVATE -> "private${file.fileOrder}\$"
                    VisibilityModifier.INTERNAL -> "internal_${file.moduleId}\$"
                    else -> ""
                }
                val transformed = "$pkgPrefix$visTag${node.name}/${++analyzer.variableDefIndex}"
                node.transformedRefName = transformed
                if (isObjectInstance && objClass != null) {
                    node.declaredType?.transformedRefName = objClass.canonicalFqn
                }
                val entry = PropertyEntry(
                    file = file,
                    declOrder = declIdx++,
                    node = node,
                    canonicalTransformedName = transformed,
                    isObjectInstance = isObjectInstance,
                    objectClassEntry = objClass,
                )
                propertyEntries += entry
                allEntries += entry
                return entry
            }

            fun registerFunction(node: FunctionDeclarationNode): FunctionEntry {
                checkTopLevelVisibility(node.position, node.name, node.visibility)
                val visTag = when (node.visibility) {
                    VisibilityModifier.PRIVATE -> "private${file.fileOrder}\$"
                    VisibilityModifier.INTERNAL -> "internal_${file.moduleId}\$"
                    else -> ""
                }
                val recvPrefix = node.receiver?.let { "${it.descriptiveName()}/" }.orEmpty()
                val transformed = "$recvPrefix$pkgPrefix$visTag${node.name}/${++analyzer.functionDefIndex}"
                node.transformedRefName = transformed
                val entry = FunctionEntry(
                    file = file,
                    declOrder = declIdx++,
                    node = node,
                    canonicalTransformedName = transformed,
                )
                functionEntries += entry
                allEntries += entry
                return entry
            }

            fun registerTypeAlias(node: TypeAliasDeclarationNode): TypeAliasEntry {
                checkTopLevelVisibility(node.position, node.name, node.visibility)
                checkBuiltinImpersonation(node.position, file.packageName, node.name)
                val baseFqn = "$pkgPrefix${node.name}"
                val canonicalFqn = when (node.visibility) {
                    VisibilityModifier.PRIVATE -> "$baseFqn\$private${file.fileOrder}"
                    VisibilityModifier.INTERNAL -> "$baseFqn\$internal\$${file.moduleId}"
                    else -> if (claimedClassFqns.add(baseFqn)) baseFqn else "$baseFqn\$mod\$${file.moduleId}"
                }
                node.fullQualifiedName = canonicalFqn
                val entry = TypeAliasEntry(
                    file = file,
                    declOrder = declIdx++,
                    node = node,
                    canonicalFqn = canonicalFqn,
                )
                typeAliasEntries += entry
                allEntries += entry
                return entry
            }

            for (decl in file.fileNode.declarations) {
                when (decl) {
                    is ClassDeclarationNode -> registerClass(decl, isObjectClass = false)
                    is TypeAliasDeclarationNode -> registerTypeAlias(decl)
                    is DeclarationsNode -> {
                        val clazz = decl.nodes.filterIsInstance<ClassDeclarationNode>().singleOrNull()
                        val inst = decl.nodes.filterIsInstance<PropertyDeclarationNode>().singleOrNull()
                        if (clazz != null && inst != null) {
                            val ce = registerClass(clazz, isObjectClass = true)
                            registerProperty(inst, isObjectInstance = true, objClass = ce)
                        } else {
                            for (sub in decl.nodes) {
                                when (sub) {
                                    is ClassDeclarationNode -> registerClass(sub, isObjectClass = false)
                                    is TypeAliasDeclarationNode -> registerTypeAlias(sub)
                                    is PropertyDeclarationNode -> registerProperty(sub)
                                    is FunctionDeclarationNode -> registerFunction(sub)
                                    else -> throw SemanticException(sub.position, "Unsupported top-level declaration in module file")
                                }
                            }
                        }
                    }
                    is FunctionDeclarationNode -> registerFunction(decl)
                    is PropertyDeclarationNode -> registerProperty(decl)
                    else -> throw SemanticException(decl.position, "Unsupported top-level declaration in module file '${file.path}'")
                }
            }
        }

        // Check class, typealias & property conflicts early (functions checked after header types resolve)
        validateClassAndPropertyConflicts(classEntries, typeAliasEntries, propertyEntries, transitiveVisibleModules)

        // Pre-create shell ClassDefinitions so cross-file & mutual type references resolve immediately
        for (ce in classEntries) {
            val baseModifiers = ce.node.declaredModifiers.toMutableSet().apply {
                if (ClassModifier.abstract in this) add(ClassModifier.open)
                if (ce.node.isInterface) {
                    add(ClassModifier.open)
                    add(ClassModifier.abstract)
                }
            }
            val explicitComp = ce.node.declarations.filterIsInstance<ClassDeclarationNode>().firstOrNull { it.isCompanionObject }
            ce.classDefinition = ClassDefinition(
                currentScope = analyzer.builtinSymbolTable,
                name = ce.node.name,
                fullQualifiedName = ce.canonicalFqn,
                isInterface = ce.node.isInterface,
                isInstanceCreationAllowed = !ce.node.isInterface,
                modifiers = baseModifiers,
                typeParameters = ce.node.typeParameters,
                orderedInitializersAndPropertyDeclarations = emptyList(),
                declarations = ce.node.declarations.filter { !(it is ClassDeclarationNode && it.isCompanionObject) },
                rawMemberProperties = emptyList(),
                memberFunctions = ce.node.declarations.filterIsInstance<FunctionDeclarationNode>(),
                primaryConstructor = ce.node.primaryConstructor,
                visibility = ce.visibility,
                declaringModuleId = ce.moduleId,
                declaringFile = ce.file.path,
                isSealed = ce.node.isSealed,
                isObject = ce.isObjectClass,
                isValue = ce.node.isValue,
                isFunInterface = ce.node.isFunInterface,
            ).also { cd ->
                cd.secondaryConstructors += ce.node.declarations.filterIsInstance<SecondaryConstructorNode>()
                if (ce.node.isFunInterface) {
                    val absFns = ce.node.declarations.filterIsInstance<FunctionDeclarationNode>().filter { it.receiver == null && it.body == null }
                    if (absFns.size == 1) cd.samMethod = absFns.single()
                }
            }
            ce.nullableDefinition = ClassDefinition(
                currentScope = analyzer.builtinSymbolTable,
                name = "${ce.node.name}?",
                fullQualifiedName = "${ce.canonicalFqn}?",
                isInterface = ce.node.isInterface,
                isInstanceCreationAllowed = false,
                modifiers = emptySet(),
                typeParameters = ce.node.typeParameters,
                orderedInitializersAndPropertyDeclarations = emptyList(),
                declarations = emptyList(),
                rawMemberProperties = emptyList(),
                memberFunctions = emptyList(),
                primaryConstructor = null,
                visibility = ce.visibility,
                declaringModuleId = ce.moduleId,
                declaringFile = ce.file.path,
                isSealed = ce.node.isSealed,
                isObject = ce.isObjectClass,
                isValue = ce.node.isValue,
                isFunInterface = ce.node.isFunInterface,
            )
            ce.companionDefinition = ClassDefinition(
                currentScope = analyzer.builtinSymbolTable,
                name = "${ce.node.name}.${ce.companionName}",
                fullQualifiedName = ce.companionCanonicalFqn,
                isInterface = false,
                isInstanceCreationAllowed = false,
                modifiers = emptySet(),
                typeParameters = emptyList(),
                orderedInitializersAndPropertyDeclarations = emptyList(),
                declarations = explicitComp?.declarations ?: emptyList(),
                rawMemberProperties = emptyList(),
                memberFunctions = explicitComp?.declarations?.filterIsInstance<FunctionDeclarationNode>() ?: emptyList(),
                primaryConstructor = null,
                visibility = explicitComp?.visibility ?: ce.visibility,
                declaringModuleId = ce.moduleId,
                declaringFile = ce.file.path,
                isObject = true,
                isCompanionObject = true,
            ).also { it.enclosingClassFqn = ce.canonicalFqn }
            ce.classDefinition.companionObject = ce.companionDefinition
            ce.classDefinition.companionObjectName = ce.companionName
        }

        // Demand-driven inference stacks to detect recursive type inference cycles
        val inferringFunctions = ArrayList<FunctionEntry>()
        val inferringProperties = ArrayList<PropertyEntry>()

        lateinit var ensureFunctionReady: (FunctionEntry) -> Unit
        lateinit var ensurePropertyReady: (PropertyEntry) -> Unit

        fun <R> inFileContext(file: FileRecord, block: () -> R): R {
            val prevScope = analyzer.currentScope
            val prevMod = analyzer.activeModuleId
            val prevFile = analyzer.activeFilePath
            val prevPkg = analyzer.packageResolver
            analyzer.currentScope = file.scope
            analyzer.activeModuleId = file.moduleId
            analyzer.activeFilePath = file.path
            analyzer.packageResolver = makePackageResolver(
                file = file,
                visibleModules = transitiveVisibleModules.getValue(file.moduleId),
                allEntries = allEntries,
                analyzer = analyzer,
                ensureFunctionReady = { ensureFunctionReady(it) },
                ensurePropertyReady = { ensurePropertyReady(it) },
            )
            return try {
                block()
            } finally {
                analyzer.currentScope = prevScope
                analyzer.activeModuleId = prevMod
                analyzer.activeFilePath = prevFile
                analyzer.packageResolver = prevPkg
            }
        }

        ensureFunctionReady = { entry ->
            if (!entry.analyzed && entry.node.declaredReturnType == null && entry.node.inferredReturnType == null) {
                if (entry.node.body?.format == FunctionBodyFormat.Expression) {
                    val cycleIdx = inferringFunctions.indexOf(entry)
                    if (cycleIdx >= 0) {
                        val cycleNames = (inferringFunctions.subList(cycleIdx, inferringFunctions.size) + entry)
                            .joinToString(" -> ") { it.fqName }
                        throw SemanticException(
                            entry.position,
                            "Recursive type inference cycle involving function `${entry.name}` ($cycleNames): specify an explicit return type",
                        )
                    }
                    inferringFunctions.add(entry)
                    try {
                        inFileContext(entry.file) {
                            with(analyzer) {
                                entry.node.visit(isPredeclaredTopLevel = true)
                            }
                        }
                        entry.analyzed = true
                    } finally {
                        inferringFunctions.removeAt(inferringFunctions.lastIndex)
                    }
                }
            }
        }

        ensurePropertyReady = { entry ->
            if (entry.isExtension) {
                if (!entry.analyzed) {
                    inFileContext(entry.file) {
                        with(analyzer) {
                            entry.node.visit(isPredeclaredTopLevel = true)
                        }
                    }
                    entry.analyzed = true
                }
            } else if (entry.propertyType == null) {
                val declType = entry.node.declaredType
                if (declType != null && entry.node.delegate == null && PropertyModifier.const !in entry.node.declaredModifiers) {
                    inFileContext(entry.file) {
                        val dataType = entry.file.scope.assertToDataType(declType)
                        entry.propertyType = PropertyType(dataType, entry.node.isMutable)
                    }
                } else {
                    val cycleIdx = inferringProperties.indexOf(entry)
                    if (cycleIdx >= 0) {
                        val cycleNames = (inferringProperties.subList(cycleIdx, inferringProperties.size) + entry)
                            .joinToString(" -> ") { it.fqName }
                        throw SemanticException(
                            entry.position,
                            "Recursive type inference cycle involving property `${entry.name}` ($cycleNames): specify an explicit type",
                        )
                    }
                    inferringProperties.add(entry)
                    try {
                        inFileContext(entry.file) {
                            with(analyzer) {
                                entry.node.visit(isPredeclaredTopLevel = true)
                            }
                            val dataType = entry.file.scope.assertToDataType(entry.node.type)
                            entry.propertyType = PropertyType(dataType, entry.node.isMutable)
                        }
                        entry.analyzed = true
                    } finally {
                        inferringProperties.removeAt(inferringProperties.lastIndex)
                    }
                }
            }
        }

        // 3. Build per-file lexical scopes and validate imports
        val entriesByPackage = allEntries.groupBy { it.packageName }
        for (file in allFiles) {
            val visibleMods = transitiveVisibleModules.getValue(file.moduleId)
            val fileScope = ModuleFileSymbolTable(
                file = file,
                visibleModules = visibleMods,
                parentScope = analyzer.builtinSymbolTable,
                ensureFunctionReady = ensureFunctionReady,
                ensurePropertyReady = ensurePropertyReady,
            )
            file.scope = fileScope

            val visiblePackages = HashSet<String>()
            for (otherFile in allFiles) {
                if (otherFile.moduleId in visibleMods && otherFile.packageName.isNotEmpty()) {
                    visiblePackages += otherFile.packageName
                }
            }
            for (ce in classEntries) {
                if (ce.isVisibleFrom(file, visibleMods)) {
                    fileScope.accessibleClassesByCanonicalFqn[ce.canonicalFqn] = ce
                    if (ce.visibility != VisibilityModifier.PRIVATE && ce.packageName.isNotEmpty()) {
                        fileScope.accessibleClassesByPackageFqn[ce.fqName] = ce
                    }
                }
            }
            for (tae in typeAliasEntries) {
                if (tae.isVisibleFrom(file, visibleMods)) {
                    fileScope.accessibleTypeAliasesByCanonicalFqn[tae.canonicalFqn] = tae
                    if (tae.visibility != VisibilityModifier.PRIVATE && tae.packageName.isNotEmpty()) {
                        fileScope.accessibleTypeAliasesByPackageFqn[tae.fqName] = tae
                    }
                }
            }

            // Layer 1: Same-file declarations
            for (entry in allEntries) {
                if (entry.file !== file) continue
                when (entry) {
                    is ClassEntry -> fileScope.sameFileClasses[entry.name] = entry
                    is TypeAliasEntry -> {
                        entry.definition.declaringScope = fileScope
                        fileScope.sameFileTypeAliases[entry.name] = entry
                    }
                    is PropertyEntry -> {
                        if (entry.isExtension) fileScope.sameFileExtProperties += entry
                        else fileScope.sameFileProperties[entry.name] = entry
                    }
                    is FunctionEntry -> {
                        if (entry.isExtension) fileScope.sameFileExtFunctions += entry
                        else fileScope.sameFileFunctions.getOrPut(entry.name) { mutableListOf() } += entry
                    }
                }
            }

            // Layer 3: Same-package declarations from other files in visible modules
            for (entry in entriesByPackage[file.packageName].orEmpty()) {
                if (entry.file === file) continue
                if (!entry.isVisibleFrom(file, visibleMods)) continue
                when (entry) {
                    is ClassEntry -> fileScope.samePkgClasses[entry.name] = entry
                    is TypeAliasEntry -> fileScope.samePkgTypeAliases[entry.name] = entry
                    is PropertyEntry -> {
                        if (entry.isExtension) fileScope.samePkgExtProperties += entry
                        else fileScope.samePkgProperties[entry.name] = entry
                    }
                    is FunctionEntry -> {
                        if (entry.isExtension) fileScope.samePkgExtFunctions += entry
                        else fileScope.samePkgFunctions.getOrPut(entry.name) { mutableListOf() } += entry
                    }
                }
            }

            // Layer 2 & 4: Validate and register imports
            for (imp in file.fileNode.imports) {
                if (imp.isStar) {
                    val pkg = imp.fqName
                    if (pkg !in visiblePackages && pkg != "kotlin" && !pkg.startsWith("kotlin.")) {
                        throw SemanticException(imp.position, "Unresolved star import '${imp.fqName}.*'")
                    }
                    for (entry in entriesByPackage[pkg].orEmpty()) {
                        if (!entry.isVisibleFrom(file, visibleMods)) continue
                        when (entry) {
                            is ClassEntry -> fileScope.starClasses.getOrPut(entry.name) { mutableListOf() } += entry
                            is TypeAliasEntry -> fileScope.starTypeAliases.getOrPut(entry.name) { mutableListOf() } += entry
                            is PropertyEntry -> {
                                if (entry.isExtension) fileScope.starExtProperties += entry
                                else fileScope.starProperties.getOrPut(entry.name) { mutableListOf() } += entry
                            }
                            is FunctionEntry -> {
                                if (entry.isExtension) fileScope.starExtFunctions += entry
                                else fileScope.starFunctions.getOrPut(entry.name) { mutableListOf() } += entry
                            }
                        }
                    }
                } else {
                    val pkg = imp.fqPath.dropLast(1).joinToString(".")
                    val targetName = imp.fqPath.last()
                    val localName = imp.importedSimpleName
                    val allMatching = entriesByPackage[pkg].orEmpty().filter { it.name == targetName }
                    val accessible = allMatching.filter { it.isVisibleFrom(file, visibleMods) }
                    if (accessible.isEmpty()) {
                        val inaccessible = allMatching.firstOrNull { it.moduleId in visibleMods }
                        if (inaccessible != null) {
                            throw SemanticException(
                                imp.position,
                                "Cannot import '${imp.fqName}': it is ${inaccessible.visibility.name.lowercase()} in ${inaccessible.ownerLabel}",
                            )
                        }
                        if (pkg == "kotlin" || pkg.startsWith("kotlin.")) {
                            val builtinClass = analyzer.builtinSymbolTable.findClass(targetName, isThisScopeOnly = true)?.first
                            val builtinFns = analyzer.builtinSymbolTable.findFunctionsByOriginalName(targetName, isThisScopeOnly = true).map { it.first }
                            if (builtinClass != null || builtinFns.isNotEmpty()) {
                                if (imp.alias != null) {
                                    if (builtinClass != null) {
                                        fileScope.explicitBuiltinClasses[localName] = builtinClass
                                    }
                                    if (builtinFns.isNotEmpty()) {
                                        fileScope.explicitBuiltinFunctions.getOrPut(localName) { mutableListOf() }.addAll(builtinFns)
                                    }
                                }
                                continue
                            }
                        }
                        throw SemanticException(imp.position, "Unresolved import '${imp.fqName}'")
                    }

                    for (entry in accessible) {
                        when (entry) {
                            is ClassEntry -> {
                                val existing = fileScope.explicitClasses[localName]
                                if (existing != null && existing.canonicalFqn != entry.canonicalFqn) {
                                    throw SemanticException(
                                        imp.position,
                                        "Conflicting import for '$localName': '${existing.fqName}' and '${entry.fqName}'",
                                    )
                                }
                                fileScope.explicitClasses[localName] = entry
                            }
                            is TypeAliasEntry -> {
                                val existing = fileScope.explicitTypeAliases[localName]
                                if (existing != null && existing.canonicalFqn != entry.canonicalFqn) {
                                    throw SemanticException(
                                        imp.position,
                                        "Conflicting import for '$localName': '${existing.fqName}' and '${entry.fqName}'",
                                    )
                                }
                                fileScope.explicitTypeAliases[localName] = entry
                            }
                            is PropertyEntry -> {
                                if (entry.isExtension) {
                                    fileScope.explicitExtProperties += localName to entry
                                } else {
                                    val existing = fileScope.explicitProperties[localName]
                                    if (existing != null && existing.canonicalTransformedName != entry.canonicalTransformedName) {
                                        throw SemanticException(
                                            imp.position,
                                            "Conflicting import for '$localName': '${existing.fqName}' and '${entry.fqName}'",
                                        )
                                    }
                                    fileScope.explicitProperties[localName] = entry
                                }
                            }
                            is FunctionEntry -> {
                                if (entry.isExtension) {
                                    fileScope.explicitExtFunctions += localName to entry
                                } else {
                                    fileScope.explicitFunctions.getOrPut(localName) { mutableListOf() } += entry
                                }
                            }
                        }
                    }
                }
            }
        }

        // Enforce frontend budgets across all semantic passes in module mode
        analyzer.enforceFrontendBudget = true
        try {
            // 3b. Pre-resolve all declaration header TypeNodes in their DECLARING file's scope
            //     so cross-package forward calls, extension receivers, and conflict checks use canonical FQNs.
            fun stampTypeNode(type: TypeNode?, scope: SemanticAnalyzerSymbolTable, localTypeParams: Set<String>) {
                if (type == null) return
                if (type is FunctionTypeNode) {
                    stampTypeNode(type.receiverType, scope, localTypeParams)
                    type.parameterTypes?.forEach { stampTypeNode(it, scope, localTypeParams) }
                    stampTypeNode(type.returnType, scope, localTypeParams)
                    return
                }
                type.arguments?.forEach { stampTypeNode(it, scope, localTypeParams) }
                if (type.name == "*" || type.name in localTypeParams) return
                val lookup = type.transformedRefName ?: type.name
                val resolvedAlias = scope.findUserTypeAlias(lookup)?.first
                if (resolvedAlias != null) {
                    if (resolvedAlias.fullQualifiedName != type.name) {
                        type.transformedRefName = resolvedAlias.fullQualifiedName
                    }
                    return
                }
                val resolved = scope.findClass(lookup)?.first
                if (resolved != null && resolved.fullQualifiedName != type.name) {
                    type.transformedRefName = resolved.fullQualifiedName
                }
            }

            for (tae in typeAliasEntries) {
                val tpNames = tae.node.typeParameters.map { it.name }.toSet()
                tae.node.typeParameters.forEach { stampTypeNode(it.typeUpperBound, tae.file.scope, tpNames) }
                stampTypeNode(tae.node.targetType, tae.file.scope, tpNames)
            }
            for (ce in classEntries) {
                val tpNames = ce.node.typeParameters.map { it.name }.toSet()
                ce.node.typeParameters.forEach { stampTypeNode(it.typeUpperBound, ce.file.scope, tpNames) }
                ce.node.superInvocations?.forEach { inv ->
                    when (inv) {
                        is FunctionCallNode -> stampTypeNode(inv.function as? TypeNode, ce.file.scope, tpNames)
                        is TypeNode -> stampTypeNode(inv, ce.file.scope, tpNames)
                        else -> {}
                    }
                }
                ce.node.primaryConstructor?.parameters?.forEach { p ->
                    stampTypeNode(p.parameter.declaredType, ce.file.scope, tpNames)
                }
                fun stampMemberDecls(decls: List<ASTNode>) {
                    for (member in decls) {
                        when (member) {
                            is PropertyDeclarationNode -> stampTypeNode(member.declaredType, ce.file.scope, tpNames)
                            is FunctionDeclarationNode -> {
                                val fnTp = tpNames + member.typeParameters.map { it.name }
                                member.typeParameters.forEach { stampTypeNode(it.typeUpperBound, ce.file.scope, fnTp) }
                                stampTypeNode(member.receiver, ce.file.scope, fnTp)
                                member.valueParameters.forEach { stampTypeNode(it.declaredType, ce.file.scope, fnTp) }
                                stampTypeNode(member.declaredReturnType, ce.file.scope, fnTp)
                            }
                            is SecondaryConstructorNode -> {
                                member.valueParameters.forEach { stampTypeNode(it.declaredType, ce.file.scope, tpNames) }
                            }
                            is ClassDeclarationNode -> if (member.isCompanionObject) {
                                member.superInvocations?.forEach { inv ->
                                    when (inv) {
                                        is FunctionCallNode -> stampTypeNode(inv.function as? TypeNode, ce.file.scope, tpNames)
                                        is TypeNode -> stampTypeNode(inv, ce.file.scope, tpNames)
                                        else -> {}
                                    }
                                }
                                stampMemberDecls(member.declarations)
                            }
                            else -> {}
                        }
                    }
                }
                stampMemberDecls(ce.node.declarations)
            }
            for (fe in functionEntries) {
                val fnTp = fe.node.typeParameters.map { it.name }.toSet()
                fe.node.typeParameters.forEach { stampTypeNode(it.typeUpperBound, fe.file.scope, fnTp) }
                stampTypeNode(fe.node.receiver, fe.file.scope, fnTp)
                fe.node.valueParameters.forEach { stampTypeNode(it.declaredType, fe.file.scope, fnTp) }
                stampTypeNode(fe.node.declaredReturnType, fe.file.scope, fnTp)
            }
            for (pe in propertyEntries) {
                val pTp = pe.node.typeParameters.map { it.name }.toSet()
                stampTypeNode(pe.node.receiver, pe.file.scope, pTp)
                stampTypeNode(pe.node.declaredType, pe.file.scope, pTp)
            }

            // Now validate function signature conflicts using canonical resolved parameter types
            validateFunctionConflicts(functionEntries, transitiveVisibleModules)

            // Pre-initialize shell ClassDefinitions' member functions so mutual cross-class method calls resolve
            for (ce in classEntries) {
                inFileContext(ce.file) {
                    val shellScope = ce.file.scope
                    ce.classDefinition.memberFunctionsForSA = ce.node.declarations
                        .filterIsInstance<FunctionDeclarationNode>()
                        .filter { it.receiver == null }
                        .associateBy { fn ->
                            if (fn.transformedRefName == null) {
                                fn.transformedRefName = "${fn.name}//" + fn.valueParameters.joinToString("/") { it.type.transformedRefName ?: it.type.name }
                            }
                            fn.transformedRefName!!
                        }
                    // Pre-register declared-type constructor properties on shells for forward member property reads
                    ce.node.primaryConstructor?.parameters
                        ?.filter { it.isProperty && it.parameter.declaredType != null }
                        ?.forEach { cp ->
                            val p = cp.parameter
                            runCatching {
                                ce.classDefinition.addProperty(
                                    shellScope,
                                    PropertyDeclarationNode(
                                        position = p.position,
                                        name = p.name,
                                        declaredModifiers = cp.modifiers,
                                        typeParameters = emptyList(),
                                        receiver = null,
                                        declaredType = p.declaredType,
                                        isMutable = cp.isMutable,
                                        initialValue = null,
                                        visibility = cp.visibility,
                                    )
                                )
                            }
                        }
                }
            }

            // Validate typealiases (cycles, arity, visibility, unknown types) before class analysis
            for (tae in typeAliasEntries) {
                analyzer.preRegisteredTypeAliases += tae.node
                inFileContext(tae.file) {
                    with(analyzer) {
                        tae.node.visit()
                    }
                }
                tae.analyzed = true
            }

            // Pre-index direct sealed subtypes across files so exhaustiveness checks see all subclasses regardless of analysis order
            val classEntryByFqn = classEntries.associateBy { it.canonicalFqn }
            val classEntryByCompanionFqn = classEntries.associateBy { it.companionCanonicalFqn }
            val sealedSubEntriesByParentFqn = mutableMapOf<String, MutableList<ClassEntry>>()
            for (ce in classEntries) {
                ce.node.superInvocations?.forEach { inv ->
                    val typeNode = when (inv) {
                        is FunctionCallNode -> inv.function as? TypeNode
                        is TypeNode -> inv
                        else -> null
                    } ?: return@forEach
                    val expanded = runCatching { ce.file.scope.expandUserTypeAlias(typeNode) }.getOrDefault(typeNode)
                    val resolvedClass = ce.file.scope.findClass(expanded.transformedRefName ?: expanded.name)?.first ?: return@forEach
                    val parentEntry = classEntryByFqn[resolvedClass.fullQualifiedName] ?: return@forEach
                    if (parentEntry.node.isSealed) {
                        sealedSubEntriesByParentFqn.getOrPut(parentEntry.canonicalFqn) { mutableListOf() } += ce
                    }
                }
            }
            for ((parentFqn, subEntries) in sealedSubEntriesByParentFqn) {
                val parentDef = classEntryByFqn[parentFqn]?.classDefinition ?: continue
                subEntries.forEach { subCe ->
                    if (parentDef.directSealedSubtypes.none { it.fullQualifiedName == subCe.canonicalFqn }) {
                        parentDef.directSealedSubtypes += subCe.classDefinition
                    }
                }
            }

            // Pre-resolve shell `samMethod` for `fun interface` including inherited superinterface abstract methods
            for (ce in classEntries) {
                if (!ce.node.isFunInterface || ce.classDefinition.samMethod != null) continue
                val visitedIfaces = linkedSetOf<ClassEntry>()
                val queue = ArrayDeque<ClassEntry>()
                queue.addLast(ce)
                while (queue.isNotEmpty()) {
                    val cur = queue.removeFirst()
                    if (!visitedIfaces.add(cur)) continue
                    cur.node.superInvocations?.forEach { inv ->
                        val tn = (inv as? TypeNode) ?: return@forEach
                        val expanded = runCatching { cur.file.scope.expandUserTypeAlias(tn) }.getOrDefault(tn)
                        val resolved = cur.file.scope.findClass(expanded.transformedRefName ?: expanded.name)?.first ?: return@forEach
                        val supEntry = classEntryByFqn[resolved.fullQualifiedName] ?: return@forEach
                        if (supEntry.node.isInterface) queue.addLast(supEntry)
                    }
                }
                val methodsBySig = linkedMapOf<String, MutableList<Pair<ClassEntry, FunctionDeclarationNode>>>()
                for (ifaceEntry in visitedIfaces) {
                    for (fn in ifaceEntry.node.declarations.filterIsInstance<FunctionDeclarationNode>()) {
                        if (fn.receiver != null) continue
                        val pSig = fn.valueParameters.joinToString(",") { p ->
                            (p.declaredType ?: runCatching { p.type }.getOrNull())?.descriptiveName().orEmpty()
                        }
                        methodsBySig.getOrPut("${fn.name}($pSig)") { mutableListOf() } += ifaceEntry to fn
                    }
                }
                val absMethods = mutableListOf<FunctionDeclarationNode>()
                for ((_, list) in methodsBySig) {
                    val hasConcrete = list.any { (_, fn) -> FunctionModifier.abstract !in fn.modifiers && fn.body != null }
                    if (!hasConcrete) {
                        absMethods += list.first().second
                    }
                }
                if (absMethods.size == 1) {
                    ce.classDefinition.samMethod = absMethods.single()
                }
            }

            // Hook class finalization keyed by canonical FQN (never mutable data-class hashCode)
            analyzer.onClassFinalized = { declNode, finalizedDef ->
                val ce = classEntryByFqn[declNode.fullQualifiedName]
                if (ce != null) {
                    ce.classDefinition = finalizedDef
                    ce.file.scope.findClass("${ce.canonicalFqn}?", isThisScopeOnly = true)?.first?.let {
                        ce.nullableDefinition = it
                    }
                    ce.file.scope.findClass(ce.companionCanonicalFqn, isThisScopeOnly = true)?.first?.let {
                        ce.companionDefinition = it
                    }
                    if (ClassModifier.enum in declNode.modifiers) {
                        ce.file.scope.findExtensionPropertyByDeclaration(
                            TypeNode(SourcePosition.NONE, ce.companionCanonicalFqn, null, false),
                            "entries",
                            isThisScopeOnly = true,
                        )?.second?.let {
                            ce.enumEntriesExtension = it
                        }
                    }
                    // Preserve pre-indexed sealed subtypes onto finalized sealed ClassDefinition
                    if (finalizedDef.isSealed) {
                        sealedSubEntriesByParentFqn[ce.canonicalFqn]?.forEach { subCe ->
                            if (finalizedDef.directSealedSubtypes.none { it.fullQualifiedName == subCe.canonicalFqn }) {
                                finalizedDef.directSealedSubtypes += subCe.classDefinition
                            }
                        }
                    }
                    // Replace shell reference in any sealed parents with this finalized ClassDefinition
                    sealedSubEntriesByParentFqn.forEach { (parentFqn, subs) ->
                        if (subs.any { it.canonicalFqn == ce.canonicalFqn }) {
                            val parentDef = classEntryByFqn[parentFqn]?.classDefinition
                            if (parentDef != null) {
                                val idx = parentDef.directSealedSubtypes.indexOfFirst { it.fullQualifiedName == ce.canonicalFqn }
                                if (idx >= 0) {
                                    parentDef.directSealedSubtypes[idx] = finalizedDef
                                } else {
                                    parentDef.directSealedSubtypes += finalizedDef
                                }
                            }
                        }
                    }
                } else if (declNode.isCompanionObject) {
                    val ownerCe = classEntryByCompanionFqn[declNode.fullQualifiedName]
                    if (ownerCe != null) {
                        ownerCe.companionDefinition = finalizedDef
                        ownerCe.classDefinition.companionObject = finalizedDef
                        ownerCe.classDefinition.companionObjectName = ownerCe.companionName
                        ownerCe.file.scope.findClass("${ownerCe.companionCanonicalFqn}?", isThisScopeOnly = true)?.first?.let {
                            ownerCe.nullableCompanionDefinition = it
                        }
                    }
                }
            }

            // 4. Sort classes by inheritance order and reject inheritance cycles
            val orderedClasses = topologicalSortClasses(classEntries)

            // 5. Analyze classes in inheritance order, then extension properties, functions, and top-level properties
            for (ce in orderedClasses) {
                if (ce.analyzed) continue
                inFileContext(ce.file) {
                    with(analyzer) {
                        ce.node.visit()
                    }
                }
                ce.analyzed = true
            }

            for (pe in propertyEntries) {
                if (pe.isExtension && !pe.analyzed) {
                    ensurePropertyReady(pe)
                }
            }

            for (fe in functionEntries) {
                if (fe.analyzed) continue
                inFileContext(fe.file) {
                    with(analyzer) {
                        fe.node.visit(isPredeclaredTopLevel = true)
                    }
                }
                fe.analyzed = true
            }

            for (pe in propertyEntries) {
                if (pe.analyzed) continue
                inFileContext(pe.file) {
                    with(analyzer) {
                        pe.node.visit(isPredeclaredTopLevel = true)
                    }
                    if (!pe.isExtension && pe.propertyType == null) {
                        pe.propertyType = PropertyType(
                            pe.file.scope.assertToDataType(pe.node.type),
                            pe.node.isMutable,
                        )
                    }
                }
                pe.analyzed = true
            }

            // 6. Compute deterministic top-level initialization order & reject cycles
            val nonExtProperties = propertyEntries.filter { !it.isExtension }
            val orderedTopLevelProps = computeTopLevelInitOrder(nonExtProperties, functionEntries, orderedClasses)

            // 7. Optionally analyze entry expression
            val analyzedEntryExpr = if (entryExpression != null) {
                val appModule = orderedModules.last()
                val appVisibleMods = transitiveVisibleModules.getValue(appModule.moduleId)
                val syntheticFile = FileRecord(
                    moduleId = appModule.moduleId,
                    moduleOrder = orderedModules.size,
                    fileOrder = globalFileIdx,
                    path = "<entry>",
                    packageName = "",
                    fileNode = KotlinFileNode(SourcePosition.NONE, appModule.moduleId, "<entry>", null, emptyList(), emptyList()),
                )
                val entryScope = ModuleFileSymbolTable(
                    file = syntheticFile,
                    visibleModules = appVisibleMods,
                    parentScope = analyzer.builtinSymbolTable,
                    ensureFunctionReady = {},
                    ensurePropertyReady = {},
                )
                syntheticFile.scope = entryScope
                for (ce in classEntries) {
                    if (ce.isVisibleFrom(syntheticFile, appVisibleMods)) {
                        entryScope.accessibleClassesByCanonicalFqn[ce.canonicalFqn] = ce
                        if (ce.visibility != VisibilityModifier.PRIVATE && ce.packageName.isNotEmpty()) {
                            entryScope.accessibleClassesByPackageFqn[ce.fqName] = ce
                        }
                        if (ce.moduleId == appModule.moduleId && ce.visibility == VisibilityModifier.PUBLIC) {
                            val existing = entryScope.samePkgClasses[ce.name]
                            if (existing != null && existing.canonicalFqn != ce.canonicalFqn) {
                                entryScope.ambiguousClassNames.getOrPut(ce.name) { mutableListOf(existing.fqName) }.add(ce.fqName)
                            } else {
                                entryScope.samePkgClasses[ce.name] = ce
                            }
                        }
                    }
                }
                for (tae in typeAliasEntries) {
                    if (tae.isVisibleFrom(syntheticFile, appVisibleMods)) {
                        entryScope.accessibleTypeAliasesByCanonicalFqn[tae.canonicalFqn] = tae
                        if (tae.visibility != VisibilityModifier.PRIVATE && tae.packageName.isNotEmpty()) {
                            entryScope.accessibleTypeAliasesByPackageFqn[tae.fqName] = tae
                        }
                        if (tae.moduleId == appModule.moduleId && tae.visibility == VisibilityModifier.PUBLIC) {
                            val existing = entryScope.samePkgTypeAliases[tae.name]
                            if (existing != null && existing.canonicalFqn != tae.canonicalFqn) {
                                entryScope.ambiguousTypeAliasNames.getOrPut(tae.name) { mutableListOf(existing.fqName) }.add(tae.fqName)
                            } else {
                                entryScope.samePkgTypeAliases[tae.name] = tae
                            }
                        }
                    }
                }
                for (fe in functionEntries) {
                    if (fe.moduleId == appModule.moduleId && fe.visibility == VisibilityModifier.PUBLIC) {
                        if (fe.isExtension) entryScope.samePkgExtFunctions += fe
                        else entryScope.samePkgFunctions.getOrPut(fe.name) { mutableListOf() } += fe
                    }
                }
                for (pe in propertyEntries) {
                    if (pe.moduleId == appModule.moduleId && pe.visibility == VisibilityModifier.PUBLIC) {
                        if (pe.isExtension) {
                            entryScope.samePkgExtProperties += pe
                        } else {
                            val existing = entryScope.samePkgProperties[pe.name]
                            if (existing != null && existing.canonicalTransformedName != pe.canonicalTransformedName) {
                                entryScope.ambiguousPropertyNames.getOrPut(pe.name) { mutableListOf(existing.fqName) }.add(pe.fqName)
                            } else {
                                entryScope.samePkgProperties[pe.name] = pe
                            }
                        }
                    }
                }
                val entryLexer = Lexer(filename = "<entry>", code = entryExpression).also { l ->
                    sharedBudget?.let { l.attachFrontendBudget(it) }
                }
                val entryParser = Parser(lexer = entryLexer)
                val exprAst = entryParser.expression()
                val entryLiterals = entryParser.literalPositions.toSet()
                allLiteralPositions += entryLiterals
                literalPositionsByFile["<entry>"] = entryLiterals
                inFileContext(syntheticFile) {
                    with(analyzer) {
                        exprAst.visit()
                    }
                }
                exprAst
            } else null

            // 8. Build ModuleProgramNode (declarations first, then ordered top-level initializers)
            val declarationNodes = buildList<ASTNode> {
                typeAliasEntries.forEach { add(it.node) }
                orderedClasses.forEach { add(it.node) }
                functionEntries.forEach { add(it.node) }
                propertyEntries.filter { it.isExtension }.forEach { add(it.node) }
            }
            val orderedInitializers = orderedTopLevelProps.map { it.node }
            val programNode = ModuleProgramNode(
                position = allFiles.firstOrNull()?.fileNode?.position ?: SourcePosition.NONE,
                files = allFiles.map { it.fileNode },
                declarationNodes = declarationNodes,
                orderedTopLevelInitializers = orderedInitializers,
                entryExpression = analyzedEntryExpr,
            )

            val initOrderByModule = orderedTopLevelProps.groupBy { it.moduleId }
            val filesByModule = allFiles.groupBy { it.moduleId }
            val moduleInfos = orderedModules.map { mod ->
                val modFiles = filesByModule[mod.moduleId].orEmpty()
                CheckedModuleInfo(
                    moduleId = mod.moduleId,
                    files = modFiles.map { it.path },
                    packages = modFiles.map { it.packageName }.filter { it.isNotEmpty() }.distinct().sorted(),
                    dependencies = mod.dependencies,
                    topLevelInitOrder = initOrderByModule[mod.moduleId].orEmpty().map { it.fqName },
                )
            }

            if (analyzer.hasXmmIntrinsicCalls || programEnv.policy.memoryExplicitness.anyRequired) {
                val dependedOnIds = HashSet<String>(modules.size)
                for (mod in modules) {
                    dependedOnIds.addAll(mod.dependencies)
                }
                val rootConsumerModules = modules.filter { it.moduleId !in dependedOnIds }
                val lastCallerModule = modules.lastOrNull()
                val baseAppFiles = when {
                    lastCallerModule != null && lastCallerModule.moduleId !in dependedOnIds ->
                        filesByModule[lastCallerModule.moduleId].orEmpty().map { it.path }.toSet()
                    rootConsumerModules.isNotEmpty() ->
                        rootConsumerModules.flatMap { mod ->
                            filesByModule[mod.moduleId].orEmpty().map { it.path }
                        }.toSet()
                    else ->
                        orderedModules.lastOrNull()?.let { appMod ->
                            filesByModule[appMod.moduleId].orEmpty().map { it.path }.toSet()
                        }
                }
                val appFiles = if (baseAppFiles != null && entryExpression != null) {
                    baseAppFiles + "<entry>"
                } else {
                    baseAppFiles
                }
                XmmSemanticVerifier.verify(
                    rootNode = programNode,
                    env = programEnv,
                    applicationFilePaths = appFiles,
                )
            }

            return CheckedProgram(
                mode = CheckMode.MODULE_GRAPH,
                rootNode = programNode,
                executionEnvironment = programEnv,
                literalPositions = allLiteralPositions.toSet(),
                literalsRead = analyzer.literalsRead.toSet(),
                literalPositionsByFile = literalPositionsByFile.mapValues { it.value.toSet() },
                literalsReadByFile = analyzer.literalsReadByFile.mapValues { it.value.toSet() },
                literalDependencies = literalDeps ?: emptyList(),
                negativeLookups = negLookups ?: emptyList(),
                modules = moduleInfos,
                sourceTextsByFile = sourceTextsByFile,
            )
        } finally {
            analyzer.enforceFrontendBudget = false
        }
    }

    private fun topologicalSortModules(
        modules: List<ModuleUnit>,
        moduleById: Map<String, ModuleUnit>,
    ): List<ModuleUnit> {
        val state = HashMap<String, Int>(modules.size)
        val stack = ArrayList<String>()
        val result = ArrayList<ModuleUnit>(modules.size)

        fun dfs(id: String) {
            when (state[id] ?: 0) {
                2 -> return
                1 -> {
                    val start = stack.indexOf(id)
                    val cycle = (stack.subList(start, stack.size) + id).joinToString(" -> ")
                    throw SemanticException(SourcePosition.NONE, "Cyclic module dependency detected: $cycle")
                }
            }
            state[id] = 1
            stack.add(id)
            val mod = moduleById.getValue(id)
            for (dep in mod.dependencies) {
                dfs(dep)
            }
            stack.removeAt(stack.lastIndex)
            state[id] = 2
            result.add(mod)
        }

        for (mod in modules) {
            if ((state[mod.moduleId] ?: 0) == 0) {
                dfs(mod.moduleId)
            }
        }
        return result
    }

    private fun computeTransitiveModules(
        orderedModules: List<ModuleUnit>,
        moduleById: Map<String, ModuleUnit>,
    ): Map<String, Set<String>> {
        val result = HashMap<String, Set<String>>(orderedModules.size)
        for (mod in orderedModules) {
            val visible = LinkedHashSet<String>()
            visible.add(mod.moduleId)
            for (dep in mod.dependencies) {
                visible.addAll(result.getValue(dep))
            }
            result[mod.moduleId] = visible
        }
        return result
    }

    private fun canCoexistInAnyModule(
        a: TopLevelEntry,
        b: TopLevelEntry,
        transitiveVisibleModules: Map<String, Set<String>>,
    ): Boolean {
        if (a.visibility == VisibilityModifier.PRIVATE || b.visibility == VisibilityModifier.PRIVATE) {
            return a.file === b.file
        }
        if (a.moduleId == b.moduleId) return true
        if (a.visibility == VisibilityModifier.INTERNAL && b.visibility == VisibilityModifier.INTERNAL) {
            return false
        }
        val aSeesB = b.moduleId in transitiveVisibleModules.getValue(a.moduleId) && b.visibility == VisibilityModifier.PUBLIC
        val bSeesA = a.moduleId in transitiveVisibleModules.getValue(b.moduleId) && a.visibility == VisibilityModifier.PUBLIC
        if (aSeesB || bSeesA) return true
        return transitiveVisibleModules.values.any { visible ->
            a.moduleId in visible && b.moduleId in visible &&
                a.visibility == VisibilityModifier.PUBLIC && b.visibility == VisibilityModifier.PUBLIC
        }
    }

    private fun validateClassAndPropertyConflicts(
        classEntries: List<ClassEntry>,
        typeAliasEntries: List<TypeAliasEntry>,
        propertyEntries: List<PropertyEntry>,
        transitiveVisibleModules: Map<String, Set<String>>,
    ) {
        val typeEntries: List<TopLevelEntry> = classEntries + typeAliasEntries
        for ((_, group) in typeEntries.groupBy { it.packageName to it.name }) {
            for (i in group.indices) {
                for (j in i + 1 until group.size) {
                    val a = group[i]
                    val b = group[j]
                    if (canCoexistInAnyModule(a, b, transitiveVisibleModules)) {
                        val kind = if (b is TypeAliasEntry) "typealias" else "class"
                        throw SemanticException(
                            b.position,
                            "Conflicting $kind declaration '${b.fqName}' (also declared in ${a.file.path}, module '${a.moduleId}')",
                        )
                    }
                }
            }
        }

        for ((_, group) in propertyEntries.filter { !it.isExtension }.groupBy { it.packageName to it.name }) {
            for (i in group.indices) {
                for (j in i + 1 until group.size) {
                    val a = group[i]
                    val b = group[j]
                    if (canCoexistInAnyModule(a, b, transitiveVisibleModules)) {
                        throw SemanticException(
                            b.position,
                            "Conflicting property declaration '${b.fqName}' (also declared in ${a.file.path}, module '${a.moduleId}')",
                        )
                    }
                }
            }
        }
    }

    private fun validateFunctionConflicts(
        functionEntries: List<FunctionEntry>,
        transitiveVisibleModules: Map<String, Set<String>>,
    ) {
        fun canonicalTypeKey(t: TypeNode): String = buildString {
            append(t.transformedRefName ?: t.name)
            t.arguments?.let { args ->
                append('<').append(args.joinToString(",") { canonicalTypeKey(it) }).append('>')
            }
            if (t.isNullable) append('?')
        }

        val funcsByKey = functionEntries.groupBy { fn ->
            val recv = fn.node.receiver?.let { canonicalTypeKey(it) }.orEmpty()
            val params = fn.node.valueParameters.joinToString(",") { canonicalTypeKey(it.type) }
            "${fn.packageName}|$recv|${fn.name}|($params)"
        }
        for ((_, group) in funcsByKey) {
            for (i in group.indices) {
                for (j in i + 1 until group.size) {
                    val a = group[i]
                    val b = group[j]
                    if (canCoexistInAnyModule(a, b, transitiveVisibleModules)) {
                        throw SemanticException(
                            b.position,
                            "Conflicting function declaration '${b.fqName}' with identical signature (also declared in ${a.file.path}, module '${a.moduleId}')",
                        )
                    }
                }
            }
        }
    }

    private fun topologicalSortClasses(classEntries: List<ClassEntry>): List<ClassEntry> {
        val byFqn = classEntries.associateBy { it.canonicalFqn }
        val state = HashMap<ClassEntry, Int>(classEntries.size)
        val stack = ArrayList<ClassEntry>()
        val result = ArrayList<ClassEntry>(classEntries.size)

        fun resolveSuperEntries(ce: ClassEntry): List<ClassEntry> {
            val supers = ce.node.superInvocations ?: return emptyList()
            val deps = mutableListOf<ClassEntry>()
            for (inv in supers) {
                val typeNode = when (inv) {
                    is FunctionCallNode -> inv.function as? TypeNode
                    is TypeNode -> inv
                    else -> null
                } ?: continue
                val expanded = runCatching { ce.file.scope.expandUserTypeAlias(typeNode) }.getOrDefault(typeNode)
                val resolvedClass = ce.file.scope.findClass(expanded.transformedRefName ?: expanded.name)?.first ?: continue
                byFqn[resolvedClass.fullQualifiedName]?.let { deps += it }
            }
            return deps
        }

        fun dfs(ce: ClassEntry) {
            when (state[ce] ?: 0) {
                2 -> return
                1 -> {
                    val start = stack.indexOf(ce)
                    val cycle = (stack.subList(start, stack.size) + ce).joinToString(" -> ") { it.fqName }
                    throw SemanticException(ce.position, "Cyclic class inheritance detected: $cycle")
                }
            }
            state[ce] = 1
            stack.add(ce)
            for (sup in resolveSuperEntries(ce)) {
                dfs(sup)
            }
            stack.removeAt(stack.lastIndex)
            state[ce] = 2
            result.add(ce)
        }

        for (ce in classEntries) {
            if ((state[ce] ?: 0) == 0) {
                dfs(ce)
            }
        }
        return result
    }

    private fun computeTopLevelInitOrder(
        properties: List<PropertyEntry>,
        functions: List<FunctionEntry>,
        classes: List<ClassEntry>,
    ): List<PropertyEntry> {
        if (properties.isEmpty()) return emptyList()

        val propByRef = properties.associateBy { it.canonicalTransformedName }
        val callableReadProps = HashMap<String, MutableSet<String>>()
        val callableNextCalls = HashMap<String, MutableSet<String>>()
        val lambdaPropBodies = HashMap<String, LambdaLiteralNode>()

        for (pe in properties) {
            val init = pe.node.initialValue
            if (init is LambdaLiteralNode) {
                lambdaPropBodies[pe.canonicalTransformedName] = init
            }
        }

        fun collectRefs(node: ASTNode?, propReads: MutableSet<String>, callTargets: MutableSet<String>, skipDirectLambdaRoot: Boolean = false) {
            if (node == null) return
            if (skipDirectLambdaRoot && node is LambdaLiteralNode) return
            when (node) {
                is VariableReferenceNode -> {
                    node.transformedRefName?.let { ref ->
                        if (ref in propByRef) propReads += ref
                    }
                }
                is NavigationNode -> {
                    node.resolvedPackageTarget?.let { target ->
                        collectRefs(target, propReads, callTargets)
                        return
                    }
                    collectRefs(node.subject, propReads, callTargets)
                }
                is FunctionCallNode -> {
                    node.operatorInvokeCall?.let {
                        collectRefs(it, propReads, callTargets)
                        return
                    }
                    val ref = node.functionRefName
                    if (ref != null) {
                        when (node.callableType) {
                            CallableType.Property -> {
                                if (ref in propByRef) {
                                    propReads += ref
                                    if (ref in lambdaPropBodies) {
                                        callTargets += "lambda:$ref"
                                    }
                                }
                            }
                            CallableType.Constructor -> {
                                callTargets += "ctor:$ref"
                            }
                            CallableType.ClassMemberFunction -> {
                                val owner = node.resolvedOwnerTypeName
                                if (owner != null) callTargets += "member:$owner::$ref"
                                callTargets += "member::$ref"
                            }
                            else -> {
                                callTargets += "fn:$ref"
                            }
                        }
                    }
                    if (node.function is NavigationNode && node.function.resolvedPackageTarget == null) {
                        collectRefs(node.function.subject, propReads, callTargets)
                    } else if (node.function !is VariableReferenceNode && node.function !is TypeNode && node.function !is NavigationNode) {
                        collectRefs(node.function, propReads, callTargets)
                    }
                    node.arguments.forEach { collectRefs(it.value, propReads, callTargets) }
                }
                is BinaryOpNode -> {
                    node.call?.let { collectRefs(it, propReads, callTargets) }
                    collectRefs(node.node1, propReads, callTargets)
                    collectRefs(node.node2, propReads, callTargets)
                }
                is UnaryOpNode -> {
                    node.call?.let { collectRefs(it, propReads, callTargets) }
                    node.indexAssignCall?.let { collectRefs(it, propReads, callTargets) }
                    collectRefs(node.node, propReads, callTargets)
                }
                is AssignmentNode -> {
                    node.wholeFunctionCall?.let { collectRefs(it, propReads, callTargets) }
                    node.preAssignFunctionCall?.let { collectRefs(it, propReads, callTargets) }
                    node.assignFunctionCall?.let { collectRefs(it, propReads, callTargets) }
                    collectRefs(node.subject, propReads, callTargets)
                    collectRefs(node.value, propReads, callTargets)
                }
                is BlockNode -> node.statements.forEach { collectRefs(it, propReads, callTargets) }
                is ReturnNode -> collectRefs(node.value, propReads, callTargets)
                is IfNode -> {
                    collectRefs(node.condition, propReads, callTargets)
                    collectRefs(node.trueBlock, propReads, callTargets)
                    collectRefs(node.falseBlock, propReads, callTargets)
                }
                is WhileNode -> {
                    collectRefs(node.condition, propReads, callTargets)
                    collectRefs(node.body, propReads, callTargets)
                }
                is DoWhileNode -> {
                    collectRefs(node.body, propReads, callTargets)
                    collectRefs(node.condition, propReads, callTargets)
                }
                is ForNode -> {
                    collectRefs(node.subject, propReads, callTargets)
                    collectRefs(node.body, propReads, callTargets)
                }
                is WhenNode -> {
                    collectRefs(node.subject?.value, propReads, callTargets)
                    node.entries.forEach { entry ->
                        entry.conditions.forEach { cond ->
                            collectRefs(cond.call, propReads, callTargets)
                            collectRefs(cond.expression, propReads, callTargets)
                        }
                        collectRefs(entry.body, propReads, callTargets)
                    }
                }
                is TryNode -> {
                    collectRefs(node.mainBlock, propReads, callTargets)
                    node.catchBlocks.forEach { collectRefs(it.block, propReads, callTargets) }
                    collectRefs(node.finallyBlock, propReads, callTargets)
                }
                is ThrowNode -> collectRefs(node.value, propReads, callTargets)
                is PropertyDeclarationNode -> {
                    collectRefs(node.initialValue, propReads, callTargets, skipDirectLambdaRoot = true)
                    collectRefs(node.delegate, propReads, callTargets)
                }
                is DestructuringDeclarationNode -> collectRefs(node.holder.initialValue, propReads, callTargets)
                is IndexOpNode -> {
                    node.call?.let { collectRefs(it, propReads, callTargets) }
                    collectRefs(node.subject, propReads, callTargets)
                    node.arguments.forEach { collectRefs(it, propReads, callTargets) }
                }
                is InfixFunctionCallNode -> {
                    node.call?.let { collectRefs(it, propReads, callTargets) }
                    collectRefs(node.node1, propReads, callTargets)
                    collectRefs(node.node2, propReads, callTargets)
                }
                is ElvisOpNode -> {
                    collectRefs(node.primaryNode, propReads, callTargets)
                    collectRefs(node.fallbackNode, propReads, callTargets)
                }
                is AsOpNode -> collectRefs(node.expression, propReads, callTargets)
                is StringNode -> node.nodes.forEach { collectRefs(it, propReads, callTargets) }
                is LambdaLiteralNode -> collectRefs(node.body, propReads, callTargets)
                is CallableReferenceNode -> {
                    collectRefs(node.boundReceiver, propReads, callTargets)
                    collectRefs(node.lambda, propReads, callTargets)
                }
                is ClassInstanceInitializerNode -> collectRefs(node.block, propReads, callTargets)
                else -> {}
            }
        }

        // Index top-level functions (body + parameter defaults)
        for (fn in functions) {
            val reads = mutableSetOf<String>()
            val calls = mutableSetOf<String>()
            fn.node.valueParameters.forEach { collectRefs(it.defaultValue, reads, calls) }
            collectRefs(fn.node.body, reads, calls)
            callableReadProps["fn:${fn.canonicalTransformedName}"] = reads
            callableNextCalls["fn:${fn.canonicalTransformedName}"] = calls
        }

        // Index top-level lambda-typed property bodies (when invoked during another property's init)
        for ((ref, lambdaNode) in lambdaPropBodies) {
            val reads = mutableSetOf<String>()
            val calls = mutableSetOf<String>()
            collectRefs(lambdaNode.body, reads, calls)
            callableReadProps["lambda:$ref"] = reads
            callableNextCalls["lambda:$ref"] = calls
        }

        // Index class constructors (defaults + superInvocations + member inits) & member functions
        for (ce in classes) {
            val ctorReads = mutableSetOf<String>()
            val ctorCalls = mutableSetOf<String>()
            ce.node.primaryConstructor?.parameters?.forEach { collectRefs(it.parameter.defaultValue, ctorReads, ctorCalls) }
            ce.node.superInvocations?.forEach { collectRefs(it, ctorReads, ctorCalls) }
            for (member in ce.node.declarations) {
                when (member) {
                    is PropertyDeclarationNode -> collectRefs(member.initialValue, ctorReads, ctorCalls, skipDirectLambdaRoot = true)
                    is ClassInstanceInitializerNode -> collectRefs(member.block, ctorReads, ctorCalls)
                    is SecondaryConstructorNode -> {
                        member.valueParameters.forEach { collectRefs(it.defaultValue, ctorReads, ctorCalls) }
                        member.delegatedCall?.let { collectRefs(it, ctorReads, ctorCalls) }
                            ?: member.delegationArguments.forEach { collectRefs(it.value, ctorReads, ctorCalls) }
                        collectRefs(member.body, ctorReads, ctorCalls)
                    }
                    is FunctionDeclarationNode -> {
                        val mReads = mutableSetOf<String>()
                        val mCalls = mutableSetOf<String>()
                        member.valueParameters.forEach { collectRefs(it.defaultValue, mReads, mCalls) }
                        collectRefs(member.body, mReads, mCalls)
                        val ref = member.transformedRefName ?: member.name
                        callableReadProps["member:${ce.canonicalFqn}::$ref"] = mReads
                        callableNextCalls["member:${ce.canonicalFqn}::$ref"] = mCalls
                        callableReadProps.getOrPut("member::$ref") { mutableSetOf() } += mReads
                        callableNextCalls.getOrPut("member::$ref") { mutableSetOf() } += mCalls
                    }
                    else -> {}
                }
            }
            callableReadProps["ctor:${ce.canonicalFqn}"] = ctorReads
            callableNextCalls["ctor:${ce.canonicalFqn}"] = ctorCalls
        }

        val depsByProp = LinkedHashMap<PropertyEntry, LinkedHashSet<PropertyEntry>>(properties.size)
        for (pe in properties) {
            val directReads = mutableSetOf<String>()
            val directCalls = mutableSetOf<String>()
            collectRefs(pe.node.initialValue, directReads, directCalls, skipDirectLambdaRoot = true)
            collectRefs(pe.node.delegate, directReads, directCalls)
            if (pe.isObjectInstance && pe.objectClassEntry != null) {
                directCalls += "ctor:${pe.objectClassEntry.canonicalFqn}"
            }
            val visited = HashSet<String>()
            val queue = ArrayDeque<String>()
            directCalls.forEach { if (visited.add(it)) queue.addLast(it) }
            while (queue.isNotEmpty()) {
                val key = queue.removeFirst()
                callableReadProps[key]?.let { directReads += it }
                callableNextCalls[key]?.forEach { next ->
                    if (visited.add(next)) queue.addLast(next)
                }
            }
            val deps = LinkedHashSet<PropertyEntry>()
            for (readRef in directReads) {
                propByRef[readRef]?.let { deps += it }
            }
            depsByProp[pe] = deps
        }

        val propComparator = compareBy<PropertyEntry>({ it.moduleOrder }, { it.file.fileOrder }, { it.declOrder })
        val inDegree = HashMap<PropertyEntry, Int>(properties.size)
        val dependents = HashMap<PropertyEntry, MutableList<PropertyEntry>>(properties.size)
        for (pe in properties) {
            val deps = depsByProp.getValue(pe)
            inDegree[pe] = deps.size
            for (dep in deps) {
                dependents.getOrPut(dep) { mutableListOf() }.add(pe)
            }
        }

        val ready = properties.filter { inDegree.getValue(it) == 0 }.sortedWith(propComparator).toMutableList()
        val ordered = ArrayList<PropertyEntry>(properties.size)
        while (ready.isNotEmpty()) {
            val current = ready.removeAt(0)
            ordered.add(current)
            val unlocked = dependents[current] ?: continue
            var added = false
            for (dep in unlocked) {
                val nextDeg = inDegree.getValue(dep) - 1
                inDegree[dep] = nextDeg
                if (nextDeg == 0) {
                    ready.add(dep)
                    added = true
                }
            }
            if (added) {
                ready.sortWith(propComparator)
            }
        }

        if (ordered.size < properties.size) {
            val remaining = properties.filter { inDegree.getValue(it) > 0 }.toSet()
            val state = HashMap<PropertyEntry, Int>()
            val stack = ArrayList<PropertyEntry>()

            fun findCycle(p: PropertyEntry): List<PropertyEntry>? {
                when (state[p] ?: 0) {
                    2 -> return null
                    1 -> {
                        val start = stack.indexOf(p)
                        return stack.subList(start, stack.size) + p
                    }
                }
                state[p] = 1
                stack.add(p)
                for (dep in depsByProp.getValue(p)) {
                    if (dep in remaining) {
                        findCycle(dep)?.let { return it }
                    }
                }
                stack.removeAt(stack.lastIndex)
                state[p] = 2
                return null
            }

            val cycle = remaining.sortedWith(propComparator).firstNotNullOfOrNull { findCycle(it) }
                ?: remaining.sortedWith(propComparator)
            throw SemanticException(
                cycle.first().position,
                "Unsupported top-level initialization cycle: ${cycle.joinToString(" -> ") { it.fqName }}",
            )
        }

        return ordered
    }

    private fun makePackageResolver(
        file: FileRecord,
        visibleModules: Set<String>,
        allEntries: List<TopLevelEntry>,
        analyzer: SemanticAnalyzer,
        ensureFunctionReady: (FunctionEntry) -> Unit,
        ensurePropertyReady: (PropertyEntry) -> Unit,
    ): PackageMemberResolver {
        val visibleEntries = allEntries.filter { it.moduleId in visibleModules && it.packageName.isNotEmpty() }
        val entriesByPkg = visibleEntries.groupBy { it.packageName }
        val packagePrefixes = HashSet<String>()
        for (pkg in entriesByPkg.keys) {
            val parts = pkg.split('.')
            for (i in 1..parts.size) {
                packagePrefixes += parts.subList(0, i).joinToString(".")
            }
        }

        return object : PackageMemberResolver {
            override fun isPackagePrefix(segments: List<String>): Boolean =
                segments.joinToString(".") in packagePrefixes

            override fun resolveQualifiedProperty(
                packageName: String,
                name: String,
                position: SourcePosition,
            ): ResolvedPackageProperty? {
                val matches = entriesByPkg[packageName].orEmpty()
                    .filterIsInstance<PropertyEntry>()
                    .filter { !it.isExtension && it.name == name }
                val accessible = matches.firstOrNull { it.isVisibleFrom(file, visibleModules) }
                if (accessible == null) {
                    val hidden = matches.firstOrNull()
                    if (hidden != null) {
                        throw SemanticException(
                            position,
                            "Cannot access '${hidden.fqName}': it is ${hidden.visibility.name.lowercase()} in ${hidden.ownerLabel}",
                        )
                    }
                    return null
                }
                ensurePropertyReady(accessible)
                val propType = accessible.propertyType
                    ?: throw SemanticException(position, "Could not resolve type for '${accessible.fqName}'")
                val typeNode = with(analyzer) { propType.type.toTypeNode() }
                return ResolvedPackageProperty(
                    transformedName = accessible.canonicalTransformedName,
                    typeNode = typeNode,
                    dataType = propType.type,
                    isMutable = propType.isMutable,
                )
            }

            override fun resolveQualifiedClass(
                packageName: String,
                name: String,
                position: SourcePosition,
            ): ClassDefinition? {
                val matches = entriesByPkg[packageName].orEmpty()
                    .filter { (it is ClassEntry || it is TypeAliasEntry) && it.name == name }
                val accessible = matches.firstOrNull { it.isVisibleFrom(file, visibleModules) }
                if (accessible == null) {
                    val hidden = matches.firstOrNull()
                    if (hidden != null) {
                        throw SemanticException(
                            position,
                            "Cannot access '${hidden.fqName}': it is ${hidden.visibility.name.lowercase()} in ${hidden.ownerLabel}",
                        )
                    }
                    return null
                }
                return when (accessible) {
                    is ClassEntry -> accessible.classDefinition
                    is TypeAliasEntry -> {
                        if (accessible.definition.typeParameters.isEmpty()) {
                            accessible.file.scope.expandUserTypeAliasForConstructor(accessible.definition)?.first
                        } else null
                    }
                    else -> null
                }
            }

            override fun resolveQualifiedCallables(
                packageName: String,
                name: String,
                currentSymbolTable: SymbolTable,
                arguments: List<FunctionCallArgumentInfo>,
                modifierFilter: SearchFunctionModifier,
                position: SourcePosition,
            ): List<FindCallableResult> {
                val pkgEntries = entriesByPkg[packageName].orEmpty().filter { it.name == name }
                val accessible = pkgEntries.filter { it.isVisibleFrom(file, visibleModules) }
                if (accessible.isEmpty()) {
                    val hidden = pkgEntries.firstOrNull()
                    if (hidden != null) {
                        throw SemanticException(
                            position,
                            "Cannot access '${hidden.fqName}': it is ${hidden.visibility.name.lowercase()} in ${hidden.ownerLabel}",
                        )
                    }
                    return emptyList()
                }
                val tempScope = SemanticAnalyzerSymbolTable(
                    scopeLevel = currentSymbolTable.scopeLevel + 1,
                    scopeName = "<pkg:$packageName>",
                    scopeType = ScopeType.ExtraWrap,
                    parentScope = null,
                ).also { it.rootScope = currentSymbolTable.rootScope }
                for (entry in accessible) {
                    when (entry) {
                        is FunctionEntry -> if (!entry.isExtension) {
                            ensureFunctionReady(entry)
                            tempScope.declareFunction(position, entry.name, entry.node)
                        }
                        is ClassEntry -> {
                            tempScope.putClassAlias(entry.name, entry.classDefinition)
                        }
                        is TypeAliasEntry -> {
                            tempScope.putUserTypeAlias(entry.name, entry.definition)
                        }
                        is PropertyEntry -> if (!entry.isExtension) {
                            ensurePropertyReady(entry)
                            val pt = entry.propertyType ?: continue
                            tempScope.putPropertyRaw(entry.name, pt, entry.canonicalTransformedName)
                        }
                    }
                }
                return tempScope.findMatchingCallables(
                    currentSymbolTable = currentSymbolTable,
                    originalName = name,
                    receiverType = null,
                    arguments = arguments,
                    modifierFilter = modifierFilter,
                )
            }
        }
    }
}
