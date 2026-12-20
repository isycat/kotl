package com.sunnychung.lib.multiplatform.kotlite.model

import com.sunnychung.lib.multiplatform.kotlite.Parser
import com.sunnychung.lib.multiplatform.kotlite.error.DuplicateIdentifierException
import com.sunnychung.lib.multiplatform.kotlite.error.SemanticException
import com.sunnychung.lib.multiplatform.kotlite.error.UnknownTypeException
import com.sunnychung.lib.multiplatform.kotlite.error.IdentifierClassifier
import com.sunnychung.lib.multiplatform.kotlite.extension.resolveGenericParameterTypeArguments
import com.sunnychung.lib.multiplatform.kotlite.extension.resolveGenericParameterTypeToUpperBound
import com.sunnychung.lib.multiplatform.kotlite.lexer.Lexer
import com.sunnychung.lib.multiplatform.kotlite.log
import com.sunnychung.lib.multiplatform.kotlite.util.ClassMemberResolver

data class UserTypeAliasDefinition(
    val name: String,
    val fullQualifiedName: String,
    val typeParameters: List<TypeParameterNode>,
    val targetType: TypeNode,
    var declaringScope: SymbolTable? = null,
    val visibility: VisibilityModifier = VisibilityModifier.PUBLIC,
    val declaringModuleId: String? = null,
    val declaringFile: String? = null,
    val position: SourcePosition = SourcePosition.NONE,
)

/** Extracts the element type of an array type when used with the spread operator (`*arr`), or null if not a non-null array. */
internal fun spreadElementType(arrayType: DataType, symbolTable: SymbolTable): DataType? {
    if (arrayType.isNullable) return null
    return when (arrayType.name) {
        "Array" -> (arrayType as? ObjectType)?.arguments?.firstOrNull()
        "IntArray" -> symbolTable.IntType
        "ByteArray" -> symbolTable.ByteType
        "ShortArray" -> symbolTable.ShortType
        "LongArray" -> symbolTable.LongType
        "FloatArray" -> symbolTable.FloatType
        "DoubleArray" -> symbolTable.DoubleType
        "BooleanArray" -> symbolTable.BooleanType
        "CharArray" -> symbolTable.CharType
        "UByteArray" -> symbolTable.UByteType
        "UShortArray" -> symbolTable.UShortType
        "UIntArray" -> symbolTable.UIntType
        "ULongArray" -> symbolTable.ULongType
        else -> null
    }
}

open class SymbolTable(
    val scopeLevel: Int,
    val scopeName: String,
    val scopeType: ScopeType,
    var parentScope: SymbolTable?,
    val returnType: DataType? = null,
    val isInitOnCreate: Boolean = true,
) {
    init {
        // A table being made cannot be among its parent's ancestors, so only the immediate cycle can occur here; a
        // walk up the whole chain on every scope (every call, every block) cost more than the scope itself.
        if (parentScope == this) {
            throw RuntimeException("There is an immediate cycle in symbol table hierarchy")
        }
    }

    private val propertyDeclarations = mutableMapOf<String, PropertyType>()
    internal val propertyValues = mutableMapOf<String, RuntimeValueAccessor>()
    internal val propertyOwners = mutableMapOf<String, PropertyOwnerInfo>() // only use in SemanticAnalyzer
    internal val functionOwners = mutableMapOf<String, String>() // only use in SemanticAnalyzer
    internal val transformedSymbols = mutableMapOf<Pair<IdentifierClassifier, String>, String>() // only use in SemanticAnalyzer. transformed name -> original name
    internal val transformedSymbolsByDeclaredName = mutableMapOf<Pair<IdentifierClassifier, String>, String>() // only use in SemanticAnalyzer. original name -> transformed name

    protected val functionDeclarations = mutableMapOf<String, FunctionDeclarationNode>()
    protected val extensionFunctionDeclarations = mutableMapOf<String, Pair<DataType, FunctionDeclarationNode>>()
    protected val extensionProperties = mutableMapOf<String, ExtensionProperty>()

    private val classDeclarations = mutableMapOf<String, ClassDefinition>()
    private val typeAlias = mutableMapOf<String, DataType>()
    private val typeAliasResolution = mutableMapOf<String, DataType>()
    internal var userTypeAliases: MutableMap<String, UserTypeAliasDefinition>? = null
        private set

    private fun ensureUserTypeAliases(): MutableMap<String, UserTypeAliasDefinition> =
        userTypeAliases ?: mutableMapOf<String, UserTypeAliasDefinition>().also { userTypeAliases = it }

    /**
     * Declares here everything [other] declares, sharing the declared things themselves: how a library's built-ins,
     * analysed once, are given to each program's own table. Every declaration map above is copied; one added to this
     * class must be added here too.
     */
    internal fun declareAllOf(other: SymbolTable) {
        propertyDeclarations.putAll(other.propertyDeclarations)
        propertyValues.putAll(other.propertyValues)
        propertyOwners.putAll(other.propertyOwners)
        functionOwners.putAll(other.functionOwners)
        transformedSymbols.putAll(other.transformedSymbols)
        transformedSymbolsByDeclaredName.putAll(other.transformedSymbolsByDeclaredName)
        functionDeclarations.putAll(other.functionDeclarations)
        extensionFunctionDeclarations.putAll(other.extensionFunctionDeclarations)
        extensionProperties.putAll(other.extensionProperties)
        classDeclarations.putAll(other.classDeclarations)
        typeAlias.putAll(other.typeAlias)
        typeAliasResolution.putAll(other.typeAliasResolution)
        other.userTypeAliases?.let { if (it.isNotEmpty()) ensureUserTypeAliases().putAll(it) }
    }

    internal lateinit var rootScope: SymbolTable

    private fun hasRootScope() = ::rootScope.isInitialized
    val AnyType get() = AnyType()
    private lateinit var ownIntType: PrimitiveType
    val IntType: PrimitiveType get() = rootScope.ownIntType
    private lateinit var ownLongType: PrimitiveType
    val LongType: PrimitiveType get() = rootScope.ownLongType
    private lateinit var ownDoubleType: PrimitiveType
    val DoubleType: PrimitiveType get() = rootScope.ownDoubleType
    private lateinit var ownBooleanType: PrimitiveType
    val BooleanType: PrimitiveType get() = rootScope.ownBooleanType
    private lateinit var ownStringType: PrimitiveType
    val StringType: PrimitiveType get() = rootScope.ownStringType
    private lateinit var ownCharType: PrimitiveType
    val CharType: PrimitiveType get() = rootScope.ownCharType
    private lateinit var ownByteType: PrimitiveType
    val ByteType: PrimitiveType get() = rootScope.ownByteType
    private lateinit var ownShortType: PrimitiveType
    val ShortType: PrimitiveType get() = rootScope.ownShortType
    private lateinit var ownFloatType: PrimitiveType
    val FloatType: PrimitiveType get() = rootScope.ownFloatType
    private lateinit var ownUByteType: PrimitiveType
    val UByteType: PrimitiveType get() = rootScope.ownUByteType
    private lateinit var ownUShortType: PrimitiveType
    val UShortType: PrimitiveType get() = rootScope.ownUShortType
    private lateinit var ownUIntType: PrimitiveType
    val UIntType: PrimitiveType get() = rootScope.ownUIntType
    private lateinit var ownULongType: PrimitiveType
    val ULongType: PrimitiveType get() = rootScope.ownULongType
    private lateinit var ownNullableIntType: PrimitiveType
    val NullableIntType: PrimitiveType get() = rootScope.ownNullableIntType
    private lateinit var ownNullableLongType: PrimitiveType
    val NullableLongType: PrimitiveType get() = rootScope.ownNullableLongType
    private lateinit var ownNullableDoubleType: PrimitiveType
    val NullableDoubleType: PrimitiveType get() = rootScope.ownNullableDoubleType
    private lateinit var ownNullableBooleanType: PrimitiveType
    val NullableBooleanType: PrimitiveType get() = rootScope.ownNullableBooleanType
    private lateinit var ownNullableStringType: PrimitiveType
    val NullableStringType: PrimitiveType get() = rootScope.ownNullableStringType
    private lateinit var ownNullableCharType: PrimitiveType
    val NullableCharType: PrimitiveType get() = rootScope.ownNullableCharType
    private lateinit var ownNullableByteType: PrimitiveType
    val NullableByteType: PrimitiveType get() = rootScope.ownNullableByteType
    private lateinit var ownNullableShortType: PrimitiveType
    val NullableShortType: PrimitiveType get() = rootScope.ownNullableShortType
    private lateinit var ownNullableFloatType: PrimitiveType
    val NullableFloatType: PrimitiveType get() = rootScope.ownNullableFloatType
    private lateinit var ownNullableUByteType: PrimitiveType
    val NullableUByteType: PrimitiveType get() = rootScope.ownNullableUByteType
    private lateinit var ownNullableUShortType: PrimitiveType
    val NullableUShortType: PrimitiveType get() = rootScope.ownNullableUShortType
    private lateinit var ownNullableUIntType: PrimitiveType
    val NullableUIntType: PrimitiveType get() = rootScope.ownNullableUIntType
    private lateinit var ownNullableULongType: PrimitiveType
    val NullableULongType: PrimitiveType get() = rootScope.ownNullableULongType

    protected fun initPrimitiveTypes() {
        fun getPrimitiveClass(typeName: PrimitiveTypeName, isNullable: Boolean): ClassDefinition {
            return rootScope.findClass("${typeName.name}${if (isNullable) "?" else ""}", isThisScopeOnly = true)?.first
                ?: throw RuntimeException("Cannot find class ${typeName.name}")
        }

        fun getPrimitiveType(typeName: PrimitiveTypeName, isNullable: Boolean) : PrimitiveType {
            val nonNullableClass = getPrimitiveClass(typeName, isNullable = false)
            val nullableClass = getPrimitiveClass(typeName, isNullable = true)
            return PrimitiveType(
                typeName = typeName,
                isNullable = isNullable,
                nonNullableClass = nonNullableClass,
                nullableClass = nullableClass,
                superTypes = rootScope.resolveObjectType(
                    clazz = nonNullableClass,
                    typeArguments = null,
                    isNullable = isNullable,
                ).superTypes
            )
        }

        if (scopeLevel == 0) {
            ownIntType = getPrimitiveType(PrimitiveTypeName.Int, isNullable = false)
            ownLongType = getPrimitiveType(PrimitiveTypeName.Long, isNullable = false)
            ownDoubleType = getPrimitiveType(PrimitiveTypeName.Double, isNullable = false)
            ownBooleanType = getPrimitiveType(PrimitiveTypeName.Boolean, isNullable = false)
            ownStringType = getPrimitiveType(PrimitiveTypeName.String, isNullable = false)
            ownCharType = getPrimitiveType(PrimitiveTypeName.Char, isNullable = false)
            ownByteType = getPrimitiveType(PrimitiveTypeName.Byte, isNullable = false)
            ownShortType = getPrimitiveType(PrimitiveTypeName.Short, isNullable = false)
            ownFloatType = getPrimitiveType(PrimitiveTypeName.Float, isNullable = false)
            ownUByteType = getPrimitiveType(PrimitiveTypeName.UByte, isNullable = false)
            ownUShortType = getPrimitiveType(PrimitiveTypeName.UShort, isNullable = false)
            ownUIntType = getPrimitiveType(PrimitiveTypeName.UInt, isNullable = false)
            ownULongType = getPrimitiveType(PrimitiveTypeName.ULong, isNullable = false)
            ownNullableIntType = getPrimitiveType(PrimitiveTypeName.Int, isNullable = true)
            ownNullableLongType = getPrimitiveType(PrimitiveTypeName.Long, isNullable = true)
            ownNullableDoubleType = getPrimitiveType(PrimitiveTypeName.Double, isNullable = true)
            ownNullableBooleanType = getPrimitiveType(PrimitiveTypeName.Boolean, isNullable = true)
            ownNullableStringType = getPrimitiveType(PrimitiveTypeName.String, isNullable = true)
            ownNullableCharType = getPrimitiveType(PrimitiveTypeName.Char, isNullable = true)
            ownNullableByteType = getPrimitiveType(PrimitiveTypeName.Byte, isNullable = true)
            ownNullableShortType = getPrimitiveType(PrimitiveTypeName.Short, isNullable = true)
            ownNullableFloatType = getPrimitiveType(PrimitiveTypeName.Float, isNullable = true)
            ownNullableUByteType = getPrimitiveType(PrimitiveTypeName.UByte, isNullable = true)
            ownNullableUShortType = getPrimitiveType(PrimitiveTypeName.UShort, isNullable = true)
            ownNullableUIntType = getPrimitiveType(PrimitiveTypeName.UInt, isNullable = true)
            ownNullableULongType = getPrimitiveType(PrimitiveTypeName.ULong, isNullable = true)
        }
    }

    init {
        if (parentScope != null || scopeLevel == 0) {
            // The root of a table is its parent's root, known already; finding it walked the whole chain.
            rootScope = parentScope?.takeIf { scopeLevel != 0 && it.hasRootScope() }?.rootScope ?: findScope(0)

            if (isInitOnCreate && scopeLevel > 1) { // user scopes
                init()
            }
        }
    }

    open fun init() {
        initPrimitiveTypes()
    }

    fun declareProperty(position: SourcePosition, name: String, type: TypeNode, isMutable: Boolean) {
        if (hasProperty(name = name, true)) {
            throw DuplicateIdentifierException(position = position, name = name, classifier = IdentifierClassifier.Property)
        }

        log.d { "declareProperty($position, $name, ${type.descriptiveName()}, $isMutable)" }
        propertyDeclarations[name] = typeNodeToPropertyType(type = type, isMutable = isMutable)
            ?: throw SemanticException(position, "Unknown type ${type.name}")
    }

    open fun findTypeAlias(name: String): Pair<DataType, SymbolTable>? {
        return typeAlias[name]?.let { it to this } ?: parentScope?.findTypeAlias(name)
    }

    open fun findUserTypeAlias(name: String, isThisScopeOnly: Boolean = false): Pair<UserTypeAliasDefinition, SymbolTable>? {
        return userTypeAliases?.get(name)?.let { it to this }
            ?: Unit.takeIf { !isThisScopeOnly }?.let { parentScope?.findUserTypeAlias(name, isThisScopeOnly) }
    }

    fun declareUserTypeAlias(position: SourcePosition, alias: UserTypeAliasDefinition) {
        val map = ensureUserTypeAliases()
        if (map.containsKey(alias.name) || classDeclarations.containsKey(alias.name)) {
            throw DuplicateIdentifierException(position, alias.name, IdentifierClassifier.TypeAlias)
        }
        map[alias.name] = alias
        if (alias.fullQualifiedName != alias.name) {
            map[alias.fullQualifiedName] = alias
        }
    }

    internal fun putUserTypeAlias(localName: String, alias: UserTypeAliasDefinition) {
        ensureUserTypeAliases()[localName] = alias
    }

    /**
     * Expands user-defined `typealias` references in [type], performing arity validation,
     * generic parameter substitution, nullability merging, and cycle detection.
     */
    fun expandUserTypeAlias(
        type: TypeNode,
        seen: MutableSet<String> = mutableSetOf(),
        protectedTypeParams: Set<String> = emptySet(),
    ): TypeNode {
        if (type is FunctionTypeNode) {
            val newRecv = type.receiverType?.let { expandUserTypeAlias(it, seen, protectedTypeParams) }
            val newParams = type.parameterTypes?.map { expandUserTypeAlias(it, seen, protectedTypeParams) }
            val newRet = type.returnType?.let { expandUserTypeAlias(it, seen, protectedTypeParams) }
            if (newRecv === type.receiverType && newParams == type.parameterTypes && newRet === type.returnType) {
                return type
            }
            return FunctionTypeNode(
                position = type.position,
                receiverType = newRecv,
                parameterTypes = newParams,
                returnType = newRet,
                isNullable = type.isNullable,
                extensionFunctionRefName = type.extensionFunctionRefName,
                variance = type.variance,
            )
        }
        if (type.name == "*" || type.name == "<Repeated>" || type.name == TypeNode.IGNORE.name || type.name in protectedTypeParams) {
            return type
        }
        // Generic type parameters in scope shadow outer user typealiases.
        if (findTypeAlias(type.name) != null || findTypeAlias("${type.name}?") != null) {
            return type
        }
        val lookupName = type.transformedRefName ?: type.name
        val found = findUserTypeAlias(lookupName)
            ?: if (type.transformedRefName != null) findUserTypeAlias(type.name) else null
        if (found == null) {
            val args = type.arguments ?: return type
            val newArgs = args.map { expandUserTypeAlias(it, seen, protectedTypeParams) }
            return if (newArgs == args) type else TypeNode(type.position, type.name, newArgs, type.isNullable, type.transformedRefName, variance = type.variance)
        }
        val alias = found.first
        if (type.transformedRefName == null) {
            type.transformedRefName = alias.fullQualifiedName
        }
        if (!seen.add(alias.fullQualifiedName)) {
            throw SemanticException(type.position, "Cyclic typealias detected involving `${alias.name}`")
        }
        return try {
            val expectedCount = alias.typeParameters.size
            val actualCount = type.arguments?.size ?: 0
            if (actualCount != expectedCount) {
                throw SemanticException(
                    type.position,
                    "Typealias `${alias.name}` expects $expectedCount type argument(s), but $actualCount provided"
                )
            }
            val expandedArgs = type.arguments?.map { expandUserTypeAlias(it, seen, protectedTypeParams) }.orEmpty()
            val substituted = if (alias.typeParameters.isNotEmpty()) {
                val argMap = alias.typeParameters.mapIndexed { i, tp -> tp.name to expandedArgs[i] }.toMap()
                alias.targetType.resolveGenericParameterTypeArguments(argMap)
            } else {
                alias.targetType
            }
            val merged = if (type.isNullable && !substituted.isNullable) {
                substituted.copy(isNullable = true)
            } else {
                substituted
            }
            val result = (alias.declaringScope ?: this).expandUserTypeAlias(merged, seen, protectedTypeParams)
            if (type.variance != TypeVariance.INVARIANT) result.withVariance(type.variance) else result
        } finally {
            seen.remove(alias.fullQualifiedName)
        }
    }

    /**
     * Expands [alias]'s target type while preserving [alias]'s own type parameters as placeholders,
     * returning the resolved target class and target TypeNode if constructible.
     */
    fun expandUserTypeAliasForConstructor(alias: UserTypeAliasDefinition): Pair<ClassDefinition, TypeNode>? {
        val ownTpNames = alias.typeParameters.map { it.name }.toSet()
        val scope = alias.declaringScope ?: this
        val expanded = scope.expandUserTypeAlias(
            type = alias.targetType,
            seen = mutableSetOf(alias.fullQualifiedName),
            protectedTypeParams = ownTpNames,
        )
        if (expanded is FunctionTypeNode || expanded.isNullable) return null
        val targetClass = scope.findClass(expanded.transformedRefName ?: expanded.name)?.first
            ?: findClass(expanded.transformedRefName ?: expanded.name)?.first
            ?: return null
        return targetClass to expanded
    }

    fun declareTypeAlias(position: SourcePosition, name: String, typeUpperBound: TypeNode?, referenceSymbolTable: SymbolTable = this) {
        if (typeAlias.containsKey(name) || typeAlias.containsKey("$name?")) {
            throw DuplicateIdentifierException(position, name, IdentifierClassifier.TypeAlias)
        }
        val typeUpperBound = typeUpperBound ?: TypeNode(SourcePosition.NONE, "Any", null, true)
        typeAlias[name] = SymbolTableTypeVisitCache(name).let { cache ->
            referenceSymbolTable.typeNodeToDataType(typeUpperBound, visitCache = cache)!!
                .also { result -> cache.postVisit(name, result) }
        }
        typeAlias["$name?"] = SymbolTableTypeVisitCache("$name?").let { cache ->
            referenceSymbolTable.typeNodeToDataType(typeUpperBound.copy(isNullable = true), visitCache = cache)!!
                .also { result -> cache.postVisit("$name?", result) }
        }
    }

    fun declareTypeAliasResolution(position: SourcePosition, name: String, type: TypeNode, referenceSymbolTable: SymbolTable = this) {
        if (findTypeAlias(name) == null || findTypeAlias("$name?") == null) {
            throw RuntimeException("Type alias $name not found")
        }
        if (typeAliasResolution.containsKey(name) || typeAliasResolution.containsKey("$name?")) {
            throw DuplicateIdentifierException(position, name, IdentifierClassifier.TypeResolution)
        }
        log.d { "declareTypeAliasResolution1($position, $name, ${type.descriptiveName()})" }
        typeAliasResolution[name] = referenceSymbolTable.assertToDataType(type)
        typeAliasResolution["$name?"] = referenceSymbolTable.assertToDataType(type.copy(isNullable = true))
    }

    fun declareTypeAliasResolution(position: SourcePosition, name: String, type: DataType) {
        if (findTypeAlias(name) == null || findTypeAlias("$name?") == null) {
            throw RuntimeException("Type alias $name not found")
        }
        if (typeAliasResolution.containsKey(name) || typeAliasResolution.containsKey("$name?")) {
            throw DuplicateIdentifierException(position, name, IdentifierClassifier.TypeResolution)
        }
        log.d { "declareTypeAliasResolution2($position, $name, ${type.descriptiveName})" }
        typeAliasResolution[name] = type
        typeAliasResolution["$name?"] = type.copyOf(isNullable = true)
    }

    internal fun replaceTypeAliasResolution(name: String, type: DataType) {
        typeAliasResolution[name] = type
        typeAliasResolution["$name?"] = type.copyOf(isNullable = true)
    }

    fun findTypeAliasResolution(name: String): DataType? {
        return typeAliasResolution[name] ?: parentScope?.findTypeAliasResolution(name)
    }

    fun assertToDataType(type: TypeNode, visitCache: SymbolTableTypeVisitCache = SymbolTableTypeVisitCache()): DataType {
        val isCacheCreator = visitCache.isEmpty

        return typeNodeToDataType(type, visitCache)
            ?.also {
                if (isCacheCreator) {
                    visitCache.throwErrorIfThereIsUnprocessedRepeatedType()
                }
            }
            ?: throw UnknownTypeException(type.descriptiveName())
    }

    /**
     * Types made of built-in classes alone, resolved, by how they are written, with the classes their names found:
     * `List<Int>` resolves alike wherever it is written, and resolving builds the class's whole hierarchy. Kept in the
     * root scope, opened by [openTypeCache] once the built-ins are complete; a hit is used only where the names find
     * the same classes.
     */
    private val resolvedBuiltinTypes = HashMap<String, Pair<List<ClassDefinition>, DataType>>()

    private var isTypeCacheOpen = false

    private val builtinResolvers = HashMap<ClassDefinition, ClassMemberResolver>()

    /** The resolver of built-in [clazz]'s members, made once per root scope once the type cache is open. */
    internal fun builtinResolver(clazz: ClassDefinition, make: () -> ClassMemberResolver): ClassMemberResolver {
        if (!hasRootScope() || !rootScope.isTypeCacheOpen) return make()
        return rootScope.builtinResolvers.getOrPut(clazz, make)
    }

    /** Lets this root scope keep resolved built-in types: its built-in classes are complete. */
    internal fun openTypeCache() {
        isTypeCacheOpen = true
    }

    /** The classes [type]'s names find, in order, where every one is a built-in class and none a type parameter. */
    private fun builtinClassesOf(type: TypeNode, into: MutableList<ClassDefinition>): Boolean {
        if (type is FunctionTypeNode) return false
        if (type.name == "*") return true
        val lookupName = type.transformedRefName ?: type.name
        if (findTypeAlias(lookupName) != null || findTypeAlias("$lookupName?") != null) return false
        if (findUserTypeAlias(lookupName) != null) return false
        val (clazz, scope) = findClass(lookupName) ?: return false
        if (scope.scopeLevel != 0) return false
        into += clazz
        return type.arguments.orEmpty().all { builtinClassesOf(it, into) }
    }

    fun typeNodeToDataType(type: TypeNode, visitCache: SymbolTableTypeVisitCache = SymbolTableTypeVisitCache()): DataType? {
        if (!visitCache.isEmpty || !hasRootScope() || !rootScope.isTypeCacheOpen) return resolveTypeNode(type, visitCache)
        val classes = ArrayList<ClassDefinition>(2)
        if (!builtinClassesOf(type, classes)) return resolveTypeNode(type, visitCache)
        val key = type.descriptiveName()
        rootScope.resolvedBuiltinTypes[key]?.let { (found, resolved) ->
            if (found.size == classes.size && found.indices.all { found[it] === classes[it] }) return resolved
        }
        return resolveTypeNode(type, visitCache)?.also { rootScope.resolvedBuiltinTypes[key] = classes to it }
    }

    private fun resolveTypeNode(type: TypeNode, visitCache: SymbolTableTypeVisitCache): DataType? {
        if (type.name == "*") {
            return StarType // TODO: additional validations of use of type *?
        }

        if (type.name == "<Repeated>") {
//            return assertToDataType(type.arguments!!.first(), visitCache)
            return RepeatedType(type.arguments!!.first().name, type.arguments!!.first().name.endsWith("?"))
        }

        if (visitCache.isVisited(type)) {
            return RepeatedType(type.descriptiveName(), type.isNullable).also {
                visitCache.postVisit(type, it)
            }
        }

        val alias = findTypeAlias("${type.name}${if (type.isNullable) "?" else ""}")
        if (alias != null) {
            return (findTypeAliasResolution("${type.name}${if (type.isNullable) "?" else ""}")
                ?: TypeParameterType(type.name, type.isNullable, alias.first)).also {
                visitCache.postVisit(type, it)
            }
        }
        val expandedType = expandUserTypeAlias(type)
        if (expandedType !== type) {
            return resolveTypeNode(expandedType, visitCache)
        }
        if (type is FunctionTypeNode) {
            return FunctionType(
                arguments = type.parameterTypes?.map { typeNodeToDataType(it) ?: UnresolvedType } ?: listOf(UnresolvedType),
                returnType = type.returnType?.let { typeNodeToDataType(it) } ?: UnresolvedType,
                isNullable = type.isNullable,
                receiverType = type.receiverType?.let { typeNodeToDataType(it) ?: UnresolvedType },
            )
        }
        type.toPrimitiveDataType(rootScope)?.let { return it }

        val lookupName = type.transformedRefName ?: type.name
        val clazz = findClass(lookupName)?.first ?: return null
        if (type.transformedRefName == null && clazz.fullQualifiedName != type.name) {
            type.transformedRefName = clazz.fullQualifiedName
        }
        // validate type arguments
        // TODO optimize so that we don't have to validate every time
        if (clazz.typeParameters.size != (type.arguments?.size ?: 0)) {
            throw RuntimeException("Number of type arguments (${type.arguments?.size ?: 0}) does not match with number of type parameters ${clazz.typeParameters.size} of class ${clazz.fullQualifiedName}")
        }
        val typeArgumentMap = clazz.typeParameters.withIndex().associate { it.value.name to type.arguments!![it.index] }
        type.arguments?.forEachIndexed { index, it ->
            if (it.name == TypeNode.IGNORE.name || it.name == "*") {
                return@forEachIndexed
            }

            val declVar = clazz.typeParameters[index].variance
            if (it.variance != TypeVariance.INVARIANT && declVar != TypeVariance.INVARIANT && it.variance != declVar) {
                throw SemanticException(
                    it.position,
                    "Projection `${it.variance.name.lowercase()}` conflicts with declaration-site `${declVar.name.lowercase()}` variance of type parameter `${clazz.typeParameters[index].name}` in `${clazz.fullQualifiedName}`",
                )
            }

            // TODO refactor this repeated logic
            val upperBound = clazz.typeParameters[index].typeUpperBound?.resolveGenericParameterTypeArguments(typeArgumentMap) ?: TypeNode(SourcePosition.NONE, "Any", null, true)
            if (!(typeNodeToDataType(upperBound, visitCache.copy()) ?: return null).isAssignableFrom(typeNodeToDataType(it, visitCache.copy()) ?: return null)) {
                throw RuntimeException("Type argument ${it.descriptiveName()} is out of bound (${upperBound.descriptiveName()})")
            }
        }

        val inputType = type
        val type = resolveObjectType(clazz, type.arguments, type.isNullable, visitCache = visitCache)
        if (type!!.clazz != clazz) {
            throw RuntimeException("genericResolver.genericResolutions is wrong")
        }

        return type.also { visitCache.postVisit(inputType, it) }
//        return ObjectType(
//            clazz = clazz,
//            arguments = type.arguments?.map { assertToDataType(it) } ?: emptyList(),
//            isNullable = type.isNullable
//        )
    }

    fun resolveObjectType(clazz: ClassDefinition, typeArguments: List<TypeNode>?, isNullable: Boolean, upToIndex: Int = -1, visitCache: SymbolTableTypeVisitCache = SymbolTableTypeVisitCache()): ObjectType {
        val genericResolver = ClassMemberResolver.create(this, clazz, typeArguments ?: emptyList())!!
//        var superType: ObjectType? = null
//        genericResolver.genericResolutions.forEachIndexed { index, resolutions ->
//            if (upToIndex >= 0 && index > upToIndex) return superType
//            val clazz = resolutions.first
//            superType = ObjectType(
//                clazz = clazz,
//                arguments = clazz.typeParameters.map { tp ->
//                    val argument = resolutions.second[tp.name]!!
//                    assertToDataType(argument)
//                },
//                isNullable = isNullable,
//                superType = superType
//            )
//        }
//        return superType

//        val visitedTypes = mutableSetOf<String>()

        fun resolve(type: ClassDefinition, visitCache: SymbolTableTypeVisitCache): ObjectType {
            val resolution = genericResolver.genericResolutionsByTypeName[type.fullQualifiedName]!!
            visitCache.preVisit(type)
//            log.v { "resolve visit ${type.name}" }
//            log.v { "resolve visited = ${visitedTypes}" }
            val argVariances = type.typeParameters.map { tp ->
                resolution[tp.name]?.variance ?: TypeVariance.INVARIANT
            }
            return ObjectType(
                clazz = type,
                arguments = type.typeParameters.map { tp ->
                    val argument = resolution[tp.name]!!
                    assertToDataType(argument, visitCache.copy())
                },
                isNullable = isNullable,
                superTypes = (listOfNotNull(type.superClass) + type.superInterfaces)
                    .flatMap {
                        if (visitCache.isVisited(it)) {
                            return@flatMap emptyList()
                        }
                        log.v { "resolve ${it.fullQualifiedName} from ${type.fullQualifiedName}" }
                        val superType = resolve(it, visitCache.copy())
                        log.v { "superType ${superType.descriptiveName} with super types ${superType.superTypes}" }
                        listOf(superType) + superType.superTypes
                     }
                    .groupBy { it.name }
                    .mapValues {
                        it.value.indices.forEach { i ->
                            if (i > 0) {
                                if (it.value[i].arguments != it.value[i - 1].arguments) {
                                    throw RuntimeException("Type arguments of repeated type ${it.key} are not consistent -- ${it.value[i].arguments} VS ${it.value[i - 1].arguments}")
                                }
                            }
                        }
                        it.value.first()
                    }
                    .values.toList(),
                argumentVariances = if (argVariances.any { it != TypeVariance.INVARIANT }) argVariances else emptyList(),
            ).also {
                visitCache.postVisit(type, it)
            }
        }

        val isCacheCreator = visitCache.isEmpty

        return resolve(clazz, visitCache).also {
            if (isCacheCreator) {
                visitCache.throwErrorIfThereIsUnprocessedRepeatedType()
            }
        }
    }

    fun typeNodeToPropertyType(type: TypeNode, isMutable: Boolean): PropertyType? {
        val dataType = typeNodeToDataType(type) ?: return null
        return PropertyType(type = dataType, isMutable = isMutable)
    }

    fun undeclareProperty(name: String) {
        if (!hasProperty(name = name, true)) {
            throw RuntimeException("No such property `$name`")
        }
        propertyDeclarations.remove(name)
        propertyValues.remove(name)
    }

    fun undeclarePropertyByDeclaredName(declaredName: String) {
        undeclareProperty(findTransformedNameByDeclaredName(declaredName))
    }

    /**
     * Only use in SemanticAnalyzer
     */
    fun declarePropertyOwner(name: String, owner: String, extensionPropertyRef: String? = null) {
        log.d { "declarePropertyOwner($name, $owner, $extensionPropertyRef)" }
        propertyOwners[name] = PropertyOwnerInfo(ownerRefName = owner, extensionPropertyRef = extensionPropertyRef)
    }

    /**
     * Only use in SemanticAnalyzer
     */
    fun declareFunctionOwner(name: String, function: FunctionDeclarationNode, owner: String) {
        functionOwners[functionNameTransform(name, function)] = owner
    }

    /**
     * Only use in SemanticAnalyzer
     *
     * @param name use transformed name
     */
    fun findPropertyOwner(name: String): PropertyOwnerInfo? {
        if (propertyOwners.containsKey(name)) {
            return propertyOwners[name]
        } else {
            return parentScope?.findPropertyOwner(name)
        }
    }

    /**
     * Only use in SemanticAnalyzer
     */
    fun findFunctionOwner(name: String): String? {
        if (functionOwners.containsKey(name)) {
            return functionOwners[name]
        } else {
            return parentScope?.findFunctionOwner(name)
        }
    }

    fun assign(name: String, value: RuntimeValue): Boolean {
        if (propertyDeclarations.containsKey(name)) {
            val type = propertyDeclarations[name]!!
//            if (!type.isMutable && propertyValues.containsKey(name)) {
//                throw RuntimeException("val cannot be reassigned")
//            }
            if (!type.type.isCastableFrom(value.type()) && type.type != value.type()) {
                throw RuntimeException("Expected type ${type.type.descriptiveName} but actual type is ${value.type().descriptiveName}")
            }
            propertyValues.getOrPut(name) { RuntimeValueHolder(type.type, type.isMutable, null) }.assign(value = value)
            return true
        } else if (parentScope?.assign(name, value) == true) {
            return true
        } else {
            throw RuntimeException("The variable `$name` has not been declared")
        }
    }

    fun hasAssignedInThisScope(name: String): Boolean {
        return propertyValues[name] != null
    }

    open fun getPropertyTypeOrNull(name: String, isThisScopeOnly: Boolean = false): Pair<PropertyType, SymbolTable>? {
        return (propertyDeclarations[name]?.let { it to this }
            ?: Unit.takeIf { !isThisScopeOnly }?.let { parentScope?.getPropertyTypeOrNull(name) })
            ?.let { result ->
                if (result.first.type is TypeParameterType) {
                    findTypeAliasResolution(result.first.type.name)?.let {
                        return@let PropertyType(it, result.first.isMutable) to result.second
                    }
                }
                result
            }
    }

    fun getPropertyType(name: String, isThisScopeOnly: Boolean = false): Pair<PropertyType, SymbolTable> {
        return getPropertyTypeOrNull(name = name, isThisScopeOnly = isThisScopeOnly)
            ?: throw RuntimeException("The variable `$name` has not been declared")
    }

    fun read(name: String, isThisScopeOnly: Boolean = false): RuntimeValue {
        if (propertyValues[name] == null && propertyDeclarations.containsKey(name)) {
            // `var w: Int` read before it is given a value: a failure of the script, where it reads it.
            throw IllegalStateException("`${name.substringBefore('/')}` has no value yet: give it one before reading it")
        }
        return propertyValues[name]?.read()
            ?: Unit.takeIf { !isThisScopeOnly }?.let { parentScope?.read(name) }
            ?: throw RuntimeException("The variable `$name` has not been declared")
    }

    fun putPropertyHolder(name: String, isMutable: Boolean, holder: RuntimeValueAccessor) {
        if (propertyValues.containsKey(name)) {
            throw RuntimeException("Property `$name` has already been defined")
        }
        propertyDeclarations[name] = PropertyType(holder.type, isMutable)
        propertyValues[name] = holder
    }

    internal fun replacePropertyHolder(name: String, isMutable: Boolean, holder: RuntimeValueAccessor) {
        propertyDeclarations[name] = PropertyType(holder.type, isMutable)
        propertyValues[name] = holder
    }

    fun getPropertyHolder(name: String, isThisScopeOnly: Boolean = false): RuntimeValueAccessor {
        return propertyValues[name]
            ?: Unit.takeIf { !isThisScopeOnly }?.let { parentScope?.getPropertyHolder(name) }
            ?: throw RuntimeException("The variable `$name` has not been declared")
    }

    /** The names a script can write here: of the properties, functions and classes declared in this scope or around it. */
    fun declaredNames(): Set<String> = buildSet {
        var scope: SymbolTable? = this@SymbolTable
        while (scope != null) {
            scope.propertyDeclarations.keys.mapTo(this) { it.substringBefore('/') }
            scope.functionDeclarations.values.mapTo(this) { it.name }
            scope.classDeclarations.keys.mapTo(this) { it.substringAfterLast('.') }
            scope = scope.parentScope
        }
    }

    /** The names of the types a script can write here: of its classes and type aliases. */
    fun typeNames(): Set<String> = buildSet {
        var scope: SymbolTable? = this@SymbolTable
        while (scope != null) {
            scope.classDeclarations.keys.mapTo(this) { it.substringAfterLast('.') }
            scope.typeAlias.keys.filterTo(this) { !it.endsWith("?") }
            scope.userTypeAliases?.keys?.mapTo(this) { it.substringAfterLast('.') }
            scope = scope.parentScope
        }
    }

    /** The names of what a value of [type], of class [clazz], has here: its class's members and its extensions. */
    fun memberNamesOf(type: DataType, clazz: ClassDefinition?): Set<String> = buildSet {
        var member = clazz
        while (member != null) {
            member.memberFunctionsMap.values.mapTo(this) { it.name }
            addAll(member.getAllMemberProperties().keys)
            member = member.superClass
        }
        clazz?.getAllSuperInterfaces()?.forEach { iface ->
            iface.memberFunctionsMap.values.mapTo(this) { it.name }
            addAll(iface.getAllMemberProperties().keys)
        }
        var scope: SymbolTable? = this@SymbolTable
        while (scope != null) {
            scope.extensionFunctionDeclarations.values
                .filter { (receiver, _) -> runCatching { receiver.isConvertibleFrom(type) }.getOrDefault(false) }
                .mapTo(this) { it.second.name }
            scope.extensionProperties.values
                .filter { property ->
                    runCatching { property.receiverType?.let { typeNodeToDataType(it) }?.isConvertibleFrom(type) == true }.getOrDefault(false)
                }
                .mapTo(this) { it.declaredName }
            scope = scope.parentScope
        }
    }

    open fun hasProperty(name: String, isThisScopeOnly: Boolean = false): Boolean {
        val thisScopeResult = propertyDeclarations.containsKey(name)
        if (isThisScopeOnly) {
            return thisScopeResult
        }
        return thisScopeResult || (parentScope?.hasProperty(name) ?: false)
    }

    fun declareFunction(position: SourcePosition, name: String, node: FunctionDeclarationNode): String {
        val functionSignature = functionNameTransform(name = name, function = node)
        if (functionDeclarations.containsKey(functionSignature)) {
            throw DuplicateIdentifierException(position = position, name = name, classifier = IdentifierClassifier.Function)
        }
//        log.v(Exception()) { "Register $functionSignature at $scopeLevel" }
        functionDeclarations[functionSignature] = node
        return functionSignature
    }

    fun findFunction(name: String, isThisScopeOnly: Boolean = false): Pair<FunctionDeclarationNode, SymbolTable>? {
        return functionDeclarations[name]?.let { it  to this }
            ?: Unit.takeIf { !isThisScopeOnly }?.let { parentScope?.findFunction(name) }
    }

    fun declareExtensionFunction(position: SourcePosition, name: String, node: FunctionDeclarationNode, receiverType: DataType? = null): String {
        val functionSignature = functionNameTransform(name = name, function = node)
        if (extensionFunctionDeclarations.containsKey(functionSignature)) {
            throw DuplicateIdentifierException(position = position, name = name, classifier = IdentifierClassifier.Function)
        }
        log.v { "declareExtensionFunction($position, $name, ${node.receiver?.let { "$it." } ?: ""}${node.name})" }
        val receiverType = receiverType ?: run {
            val dedicatedSymbolTable = if (node.typeParameters.isNotEmpty()) {
                createTempSymbolTable().also { symbolTable ->
                    node.typeParameters.forEach {
                        symbolTable.declareTypeAlias(it.position, it.name, it.typeUpperBound)
                    }
                }
            } else {
                this
            }
            dedicatedSymbolTable.assertToDataType(
                node.receiverType ?: throw RuntimeException("Extension function `$name` has no receiver")
            )
        }
        extensionFunctionDeclarations[functionSignature] = receiverType to node
        return functionSignature
    }

    fun findExtensionFunction(transformedName: String, isThisScopeOnly: Boolean = false): FunctionDeclarationNode? {
        return findExtensionFunctionWithReceiver(transformedName, isThisScopeOnly)?.let { it.second }
    }

    fun findExtensionFunctionWithReceiver(transformedName: String, isThisScopeOnly: Boolean = false): Pair<DataType, FunctionDeclarationNode>? {
        return extensionFunctionDeclarations[transformedName]
            ?: Unit.takeIf { !isThisScopeOnly }?.let { parentScope?.findExtensionFunctionWithReceiver(transformedName) }
    }

    fun findExtensionFunctionsByDeclaredName(receiver: TypeNode, declaredName: String, isThisScopeOnly: Boolean = false): Collection<FunctionDeclarationNode> {
        return extensionFunctionDeclarations.filter { it.value.first.name == receiver.name && it.value.second.name == declaredName }.values.map { it.second } + // TODO handle generics
            (Unit.takeIf { !isThisScopeOnly }?.let { parentScope?.findExtensionFunctionsByDeclaredName(receiver, declaredName, isThisScopeOnly) } ?: emptyList())
    }

    fun declareExtensionProperty(position: SourcePosition, transformedName: String, extensionProperty: ExtensionProperty) {
        if (extensionProperties.containsKey(transformedName)) {
            throw DuplicateIdentifierException(position = position, name = transformedName, classifier = IdentifierClassifier.Property)
        }
        if (extensionProperty.typeNode == null) {
            Parser(Lexer(position.filename, extensionProperty.type)).type().also { type ->
                extensionProperty.typeNode = type
            }
        }
        if (extensionProperty.receiverType == null) {
            extensionProperty.receiverType = extensionProperty.receiver.toTypeNode("")
        }
        val receiverType = extensionProperty.receiverType!!
        val receiverClass = findClass(receiverType.name)?.first ?: throw RuntimeException("Class `${receiverType.name}` not found")
        if (receiverClass.typeParameters.size != (receiverType.arguments?.size ?: 0)) {
            throw RuntimeException("Number of type parameters of class `${receiverType.name}` mismatch")
        }
        val extensionTypeParameters = extensionProperty.typeParameters.toTypeParameterNodes()
        if (receiverClass.typeParameters.isNotEmpty()) {
            val tempSymbolTable = createTempSymbolTable()
            extensionTypeParameters.forEach {
                tempSymbolTable.declareTypeAlias(it.position, it.name, it.typeUpperBound)
            }
            receiverClass.typeParameters.forEachIndexed { index, tp ->
                if (!tempSymbolTable.assertToDataType(tp.typeUpperBoundOrAny()).isAssignableFrom(
                        tempSymbolTable.assertToDataType(
                            receiverType.arguments!![index]
                                .resolveGenericParameterTypeToUpperBound(extensionTypeParameters)
                        )
                )) {
                    throw RuntimeException("Provided type parameter `${tp.name}` of the class `${receiverType.name}` is out of bound (Upper bound: `${tp.typeUpperBoundOrAny().descriptiveName()}`)")
                }
            }
        }
        if (receiverClass.findMemberPropertyTransformedName(extensionProperty.declaredName) != null) {
            throw DuplicateIdentifierException(position = position, name = extensionProperty.declaredName, classifier = IdentifierClassifier.Property)
        }
        val resolvedReceiverType = extensionProperty.receiverType!!.resolveGenericParameterTypeToUpperBound(extensionTypeParameters)
        if (extensionProperties.any {
            val existingResolvedReceiverType = it.value.receiverType!!.resolveGenericParameterTypeToUpperBound(it.value.typeParameters.toTypeParameterNodes())
            existingResolvedReceiverType.name == resolvedReceiverType.name &&
            existingResolvedReceiverType.arguments?.withIndex()?.all {
                it.value.name == resolvedReceiverType.arguments!![it.index].name &&
                it.value.isNullable == resolvedReceiverType.arguments!![it.index].isNullable
            } != false &&
            it.value.declaredName == extensionProperty.declaredName
        }) {
            throw DuplicateIdentifierException(position = position, name = extensionProperty.declaredName, classifier = IdentifierClassifier.Property)
        }
        extensionProperties[transformedName] = extensionProperty
    }

    fun findExtensionProperty(name: String, isThisScopeOnly: Boolean = false): ExtensionProperty? {
        return extensionProperties[name]
            ?: Unit.takeIf { !isThisScopeOnly }?.let { parentScope?.findExtensionProperty(name) }
    }

    /**
     * @param resolvedReceiver resolved means there is no generic type parameter
     */
    open fun findExtensionPropertyByDeclaration(resolvedReceiver: TypeNode, declaredName: String, isThisScopeOnly: Boolean = false): Pair<String, ExtensionProperty>? {
        return extensionProperties.asSequence()
            .filter {
                it.value.receiverType!!.name == resolvedReceiver.name &&
                        (!resolvedReceiver.isNullable || it.value.receiverType!!.isNullable) &&
                        it.value.declaredName == declaredName
            }
            // Here assumes at most 3 same-name extension properties declared: exact type or Any? or Any. exact type one has higher precedence
            .let {
                it.firstOrNull { it.value.receiverType!!.descriptiveName() == resolvedReceiver.descriptiveName() }
                    ?: it.firstOrNull()
            }
            ?.toPair()
            ?: Unit.takeIf { !isThisScopeOnly }?.let { parentScope?.findExtensionPropertyByDeclaration(resolvedReceiver, declaredName, isThisScopeOnly) }
    }

    /**
     * @param resolvedReceiver resolved means there is no generic type parameter
     */
    fun findExtensionPropertyByReceiver(resolvedReceiver: TypeNode, isThisScopeOnly: Boolean = false): List<Pair<String, ExtensionProperty>> {
        return extensionProperties
            .asSequence()
            .filter { it.value.receiverType!!.name == resolvedReceiver.name && (resolvedReceiver.isNullable || !it.value.receiverType!!.isNullable) }
            .map { it.toPair() }
            .groupBy { it.second.declaredName }
            // Here assumes at most 3 same-name extension properties declared: exact type or Any? or Any. exact type one has higher precedence
            .mapValues { it.value.firstOrNull { it.second.receiverType!!.descriptiveName() == resolvedReceiver.descriptiveName() } ?: it.value.first() }
            .map { it.value }
            .toList() +
            (Unit.takeIf { !isThisScopeOnly }?.let { parentScope?.findExtensionPropertyByReceiver(resolvedReceiver, isThisScopeOnly) }
                ?: emptyList())
    }

    fun findTransformedNameByDeclaredName(declaredName: String): String
        = propertyValues.keys.firstOrNull { it.substring(0 ..< it.lastIndexOf('/')) == declaredName }!!

    fun findPropertyByDeclaredName(declaredName: String): RuntimeValue? {
        return findTransformedNameByDeclaredName(declaredName)
            .let { transformedName -> propertyValues[transformedName]?.read() }
    }

    fun declareClass(position: SourcePosition, classDefinition: ClassDefinition) {
        if (findClass(classDefinition.fullQualifiedName) != null) {
            throw DuplicateIdentifierException(position = position, name = classDefinition.fullQualifiedName, classifier = IdentifierClassifier.Class)
        }
        classDeclarations[classDefinition.fullQualifiedName] = classDefinition
    }

    internal fun putClassAlias(aliasName: String, classDefinition: ClassDefinition) {
        classDeclarations[aliasName] = classDefinition
    }

    internal fun putPropertyRaw(name: String, propertyType: PropertyType, transformedName: String) {
        propertyDeclarations[name] = propertyType
        transformedSymbols[IdentifierClassifier.Property to transformedName] = name
        transformedSymbolsByDeclaredName[IdentifierClassifier.Property to name] = transformedName
    }

    open fun findClass(fullQualifiedName: String, isThisScopeOnly: Boolean = false): Pair<ClassDefinition, SymbolTable>? {
        return if (classDeclarations.containsKey(fullQualifiedName)) {
            classDeclarations[fullQualifiedName]!! to this
        } else if (!isThisScopeOnly) {
            parentScope?.findClass(fullQualifiedName)
        } else {
            null
        }
    }

    open fun functionNameTransform(name: String, function: FunctionDeclarationNode): String {
        return name
    }

    fun findRuntimeZeroArgFunction(receiverType: DataType, declaredName: String): FunctionDeclarationNode? {
        val typeName = receiverType.name
        findClass(typeName)?.first?.findMemberFunctionsByDeclaredName(declaredName)?.values
            ?.firstOrNull { it.valueParameters.isEmpty() }
            ?.let { return it }
        var cur: SymbolTable? = this
        while (cur != null) {
            cur.extensionFunctionDeclarations.values.firstOrNull { (_, fn) ->
                fn.name == declaredName && fn.valueParameters.isEmpty() && fn.receiver?.name == typeName
            }?.second?.let { return it }
            cur = cur.parentScope
        }
        return null
    }

    // this is expensive
    fun findFunctionOrExtensionFunctionIncludingSuperclassesByDeclaredName(receiver: TypeNode, declaredName: String): Collection<FunctionDeclarationNode> {
        val expandedReceiver = expandUserTypeAlias(receiver)
        val clazz = findClass(expandedReceiver.transformedRefName ?: expandedReceiver.name)!!.first
        clazz.findMemberFunctionsByDeclaredName(declaredName).values
            .also {
                if (it.isNotEmpty()) {
                    return it
                }
            }

        var type: DataType = assertToDataType(expandedReceiver)
        (listOf(type) + ((type as? ObjectType)?.superTypes ?: emptyList())).forEach { t ->
            findExtensionFunctionsByDeclaredName(t.toTypeNode(), declaredName).also {
                if (it.isNotEmpty()) {
                    return it
                }
            }
        }

        throw RuntimeException("Function $declaredName for receiver ${receiver.descriptiveName()} not found")
    }

    private fun isReverseTransformNeeded(identifierClassifier: IdentifierClassifier): Boolean =
        when (identifierClassifier) {
            IdentifierClassifier.Property, IdentifierClassifier.Class, IdentifierClassifier.TypeAlias -> true
            IdentifierClassifier.Function, IdentifierClassifier.TypeResolution -> false
        }

    internal fun registerTransformedSymbol(position: SourcePosition, identifierClassifier: IdentifierClassifier, transformedName: String, originalName: String) {
        val key = identifierClassifier to transformedName
        if (transformedSymbols.containsKey(key) || (isReverseTransformNeeded(identifierClassifier) && transformedSymbolsByDeclaredName.containsKey(identifierClassifier to originalName))) {
            throw DuplicateIdentifierException(position, transformedName, identifierClassifier)
        }
        transformedSymbols[key] = originalName
        if (isReverseTransformNeeded(identifierClassifier)) {
            transformedSymbolsByDeclaredName[identifierClassifier to originalName] = transformedName
        }
    }

    internal fun unregisterTransformedSymbol(identifierClassifier: IdentifierClassifier, transformedName: String, originalName: String): Boolean {
        val key = identifierClassifier to transformedName
        return if (transformedSymbols.containsKey(key)) {
            transformedSymbols.remove(key)
            if (isReverseTransformNeeded(identifierClassifier)) {
                transformedSymbolsByDeclaredName.remove(identifierClassifier to originalName).also {
                    if (it == null) {
                        throw RuntimeException("$identifierClassifier orig $originalName not found")
                    }
                }
            }
            true
        } else if (parentScope?.unregisterTransformedSymbol(identifierClassifier, transformedName, originalName) == true) {
            true
        } else {
            throw RuntimeException("$identifierClassifier $transformedName not found")
        }
    }

    fun findTransformedSymbol(identifierClassifier: IdentifierClassifier, transformedName: String): Pair<String, SymbolTable>? {
        val key = identifierClassifier to transformedName
        return transformedSymbols[key]?.let { it to this }
            ?: parentScope?.findTransformedSymbol(identifierClassifier, transformedName) // TODO optimize to pass key directly
    }

    fun listTypeAliasInThisScope(): List<TypeParameterNode> {
        return typeAlias.map {
            TypeParameterNode(SourcePosition.NONE, it.key, it.value.toTypeNode())
        }
    }

    fun listTypeAliasInAllScopes(): List<TypeParameterNode> {
        return listTypeAliasInThisScope() + (parentScope?.listTypeAliasInAllScopes() ?: emptyList())
    }

    fun listTypeAliasResolutionInThisScope(): Map<String, DataType> {
        return typeAliasResolution
    }

    fun findScope(level: Int): SymbolTable {
        if (level > scopeLevel) {
            throw RuntimeException("Cannot find scope with level $level")
        }
        var scope: SymbolTable? = this
        while (scope != null && scope.scopeLevel != level) {
            scope = scope.parentScope
        }
        if (scope != null) {
            return scope
        } else {
            throw RuntimeException("Cannot find scope with level $level")
        }
    }

    fun mergeFrom(position: SourcePosition, other: SymbolTable) { // this is only involved in runtime
        log.d { "Merge from other SymbolTable" }
        other.propertyValues.forEach {
            putPropertyHolder(it.key, false /* TODO review */, it.value)
        }
        other.functionDeclarations.forEach {
            declareFunction(position, it.key, it.value)
        }
        other.classDeclarations.forEach {
            declareClass(position, it.value)
        }
        other.typeAlias
            .filterKeys { !it.endsWith('?') }
            .forEach {
                if (!typeAlias.containsKey(it.key)) {
                    declareTypeAlias(position, it.key, it.value.toTypeNode())
                }
            }
        other.typeAliasResolution
            .filterKeys { !it.endsWith('?') }
            .forEach {
                if (!typeAliasResolution.containsKey(it.key)) {
                    declareTypeAliasResolution(position, it.key, it.value)
                }
            }
        other.extensionFunctionDeclarations.forEach {
            declareExtensionFunction(position, it.key, it.value.second)
        }
//        this.transformedSymbols += other.transformedSymbols
    }

    fun mergeDeclarationsFrom(
        position: SourcePosition,
        other: SymbolTable,
        typeAliasResolution: Map<String, TypeNode>,
        hiddenPropertyNames: Set<String> = emptySet(),
        hiddenFunctionTransformedNames: Set<String> = emptySet(),
    ) {
        log.d { "Merge declarations from other SymbolTable" }
        other.typeAlias
            .filterKeys { !it.endsWith('?') }
            .forEach {
                // TODO handle conflicts with existing scope, e.g. generic functions
                declareTypeAlias(position, it.key, it.value.toTypeNode())
                typeAliasResolution[it.key]?.let { resolution ->
                    declareTypeAliasResolution(position, it.key, resolution)
                }
            }
        other.propertyDeclarations.forEach {
            if (it.key !in hiddenPropertyNames) {
                declareProperty(position, it.key, it.value.type.toTypeNode(), it.value.isMutable)
            }
        }
        other.extensionFunctionDeclarations.forEach {
            declareExtensionFunction(position, it.key, it.value.second)
        }
        other.extensionProperties.forEach {
            declareExtensionProperty(position, it.key, it.value)
        }
        other.functionDeclarations.forEach {
            if (it.value.transformedRefName !in hiddenFunctionTransformedNames) {
                declareFunction(position, it.key, it.value)
            }
        }
        other.classDeclarations.forEach {
            declareClass(position, it.value)
        }
        other.propertyOwners.forEach {
            val origName = other.transformedSymbols[IdentifierClassifier.Property to it.key]
            if (origName == null || origName !in hiddenPropertyNames) {
                declarePropertyOwner(it.key, it.value.ownerRefName, it.value.extensionPropertyRef)
            }
        }
        other.functionOwners.forEach {
            val fn = other.functionDeclarations[it.key]
            if (fn == null || fn.transformedRefName !in hiddenFunctionTransformedNames) {
                functionOwners[it.key] = it.value
            }
        }
        other.transformedSymbols.forEach {
            val skip = (it.key.first == IdentifierClassifier.Property && it.value in hiddenPropertyNames) ||
                (it.key.first == IdentifierClassifier.Function && it.key.second in hiddenFunctionTransformedNames)
            if (!skip) {
                registerTransformedSymbol(SourcePosition.NONE, it.key.first, it.key.second, it.value)
            }
        }
    }

    /**
     * The returned new symbol table is not added to the Call Stack.
     */
    private fun createTempSymbolTable(): SymbolTable {
        return SymbolTable(
            scopeLevel = scopeLevel + 1,
            scopeName = "<temp>",
            scopeType = ScopeType.ExtraWrap,
            parentScope = this
        )
    }

    fun printSymbolTableStack() {
        log.d {
            buildString {
                var table: SymbolTable? = this@SymbolTable
                while (table != null) {
                    if (isNotEmpty()) {
                        append(" --> ")
                    }
                    append("[l=${table.scopeLevel}, name=${table.scopeName}, type=${table.scopeType}]")
                    table = table.parentScope
                }
            }
        }
    }

    override fun toString(): String {
        return "scopeLevel = $scopeLevel\n" +
                "functionDeclarations = $functionDeclarations\n" +
                "propertyDeclarations = $propertyDeclarations\n" +
                "propertyValues = $propertyValues"
    }

}
