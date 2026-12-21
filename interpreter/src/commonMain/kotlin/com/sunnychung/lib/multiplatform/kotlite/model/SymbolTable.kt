package com.sunnychung.lib.multiplatform.kotlite.model

import com.sunnychung.lib.multiplatform.kotlite.Parser
import com.sunnychung.lib.multiplatform.kotlite.error.DuplicateIdentifierException
import com.sunnychung.lib.multiplatform.kotlite.error.IdentifierClassifier
import com.sunnychung.lib.multiplatform.kotlite.error.SemanticException
import com.sunnychung.lib.multiplatform.kotlite.error.UnknownTypeException
import com.sunnychung.lib.multiplatform.kotlite.extension.resolveGenericParameterTypeArguments
import com.sunnychung.lib.multiplatform.kotlite.extension.resolveGenericParameterTypeToUpperBound
import com.sunnychung.lib.multiplatform.kotlite.lexer.Lexer
import com.sunnychung.lib.multiplatform.kotlite.logD
import com.sunnychung.lib.multiplatform.kotlite.logV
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

internal data class ResolverCacheKey(
    val clazz: ClassDefinition,
    val typeArguments: List<TypeNode>,
)

internal data class RuntimeTypeCacheKey(
    val clazz: ClassDefinition,
    val typeArguments: List<DataType>,
)

/**
 * State shared across an entire scope tree and allocated ONLY once for the level-0 root scope.
 * Keeps child scopes (every function call, block, loop, and closure) tiny and fast to allocate.
 */
internal class RootScopeState {
    var primitivesInitialized: Boolean = false
    lateinit var intType: PrimitiveType
    lateinit var longType: PrimitiveType
    lateinit var doubleType: PrimitiveType
    lateinit var booleanType: PrimitiveType
    lateinit var stringType: PrimitiveType
    lateinit var charType: PrimitiveType
    lateinit var byteType: PrimitiveType
    lateinit var shortType: PrimitiveType
    lateinit var floatType: PrimitiveType
    lateinit var uByteType: PrimitiveType
    lateinit var uShortType: PrimitiveType
    lateinit var uIntType: PrimitiveType
    lateinit var uLongType: PrimitiveType
    lateinit var nullableIntType: PrimitiveType
    lateinit var nullableLongType: PrimitiveType
    lateinit var nullableDoubleType: PrimitiveType
    lateinit var nullableBooleanType: PrimitiveType
    lateinit var nullableStringType: PrimitiveType
    lateinit var nullableCharType: PrimitiveType
    lateinit var nullableByteType: PrimitiveType
    lateinit var nullableShortType: PrimitiveType
    lateinit var nullableFloatType: PrimitiveType
    lateinit var nullableUByteType: PrimitiveType
    lateinit var nullableUShortType: PrimitiveType
    lateinit var nullableUIntType: PrimitiveType
    lateinit var nullableULongType: PrimitiveType

    /**
     * Types made of built-in classes alone, resolved, by how they are written, with the classes their names found:
     * `List<Int>` resolves alike wherever it is written, and resolving builds the class's whole hierarchy.
     */
    val resolvedBuiltinTypes = HashMap<String, Pair<List<ClassDefinition>, DataType>>()
    var isTypeCacheOpen: Boolean = false
    val builtinResolvers = HashMap<ClassDefinition, ClassMemberResolver>()
    val parameterizedResolvers = HashMap<ResolverCacheKey, ClassMemberResolver>()
    val runtimeMemberResolvers = HashMap<RuntimeTypeCacheKey, ClassMemberResolver>()
    val runtimeObjectTypes = HashMap<RuntimeTypeCacheKey, ObjectType>()

    var hasAnyTypeAliasDeclared: Boolean = false
    var hasAnyUserTypeAliasDeclared: Boolean = false

    // Lazy pools for computed primitive values (NEVER used when literal != null or definition != null)
    var trueValue: BooleanValue? = null
    var falseValue: BooleanValue? = null
    var intPool: Array<IntValue?>? = null
    var longPool: Array<LongValue?>? = null
    var charPool: Array<CharValue?>? = null

    fun clearPerRunCaches(rootScope: SymbolTable) {
        parameterizedResolvers.clear()
        runtimeMemberResolvers.clear()
        runtimeObjectTypes.clear()
        hasAnyTypeAliasDeclared = rootScope.hasDirectTypeAlias()
        hasAnyUserTypeAliasDeclared = rootScope.userTypeAliases?.isNotEmpty() == true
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

    private var _propertyDeclarations: MutableMap<String, PropertyType>? = null
    private var _propertyValues: MutableMap<String, RuntimeValueAccessor>? = null
    private var _propertyOwners: MutableMap<String, PropertyOwnerInfo>? = null // only use in SemanticAnalyzer
    private var _functionOwners: MutableMap<String, String>? = null // only use in SemanticAnalyzer
    private var _transformedSymbols: MutableMap<Pair<IdentifierClassifier, String>, String>? = null // only use in SemanticAnalyzer. transformed name -> original name
    private var _transformedSymbolsByDeclaredName: MutableMap<Pair<IdentifierClassifier, String>, String>? = null // only use in SemanticAnalyzer. original name -> transformed name

    protected var functionDeclarations: MutableMap<String, FunctionDeclarationNode>? = null
    protected var extensionFunctionDeclarations: MutableMap<String, Pair<DataType, FunctionDeclarationNode>>? = null
    protected var extensionProperties: MutableMap<String, ExtensionProperty>? = null

    private var _classDeclarations: MutableMap<String, ClassDefinition>? = null
    private var _typeAlias: MutableMap<String, DataType>? = null
    private var _typeAliasResolution: MutableMap<String, DataType>? = null
    internal var userTypeAliases: MutableMap<String, UserTypeAliasDefinition>? = null
        private set

    internal val propertyValues: Map<String, RuntimeValueAccessor>
        get() = _propertyValues ?: emptyMap()

    internal val transformedSymbolsByDeclaredName: Map<Pair<IdentifierClassifier, String>, String>
        get() = _transformedSymbolsByDeclaredName ?: emptyMap()

    protected open val hasCustomClassLookup: Boolean get() = false
    protected open val hasCustomAliasLookup: Boolean get() = false

    private fun ensurePropertyDeclarations(): MutableMap<String, PropertyType> =
        _propertyDeclarations ?: HashMap<String, PropertyType>(4).also { _propertyDeclarations = it }

    private fun ensurePropertyValues(): MutableMap<String, RuntimeValueAccessor> =
        _propertyValues ?: HashMap<String, RuntimeValueAccessor>(4).also { _propertyValues = it }

    private fun ensurePropertyOwners(): MutableMap<String, PropertyOwnerInfo> =
        _propertyOwners ?: HashMap<String, PropertyOwnerInfo>(4).also { _propertyOwners = it }

    private fun ensureFunctionOwners(): MutableMap<String, String> =
        _functionOwners ?: HashMap<String, String>(4).also { _functionOwners = it }

    private fun ensureTransformedSymbols(): MutableMap<Pair<IdentifierClassifier, String>, String> =
        _transformedSymbols ?: HashMap<Pair<IdentifierClassifier, String>, String>(4).also { _transformedSymbols = it }

    private fun ensureTransformedSymbolsByDeclaredName(): MutableMap<Pair<IdentifierClassifier, String>, String> =
        _transformedSymbolsByDeclaredName ?: HashMap<Pair<IdentifierClassifier, String>, String>(4).also { _transformedSymbolsByDeclaredName = it }

    private fun ensureFunctionDeclarations(): MutableMap<String, FunctionDeclarationNode> =
        functionDeclarations ?: HashMap<String, FunctionDeclarationNode>(4).also { functionDeclarations = it }

    private fun ensureExtensionFunctionDeclarations(): MutableMap<String, Pair<DataType, FunctionDeclarationNode>> =
        extensionFunctionDeclarations ?: HashMap<String, Pair<DataType, FunctionDeclarationNode>>(4).also { extensionFunctionDeclarations = it }

    private fun ensureExtensionProperties(): MutableMap<String, ExtensionProperty> =
        extensionProperties ?: HashMap<String, ExtensionProperty>(4).also { extensionProperties = it }

    private fun ensureClassDeclarations(): MutableMap<String, ClassDefinition> =
        _classDeclarations ?: HashMap<String, ClassDefinition>(4).also { _classDeclarations = it }

    private fun ensureTypeAlias(): MutableMap<String, DataType> =
        _typeAlias ?: HashMap<String, DataType>(4).also { _typeAlias = it }

    private fun ensureTypeAliasResolution(): MutableMap<String, DataType> =
        _typeAliasResolution ?: HashMap<String, DataType>(4).also { _typeAliasResolution = it }

    private fun ensureUserTypeAliases(): MutableMap<String, UserTypeAliasDefinition> =
        userTypeAliases ?: HashMap<String, UserTypeAliasDefinition>(4).also { userTypeAliases = it }

    internal fun hasDirectTypeAlias(): Boolean = _typeAlias?.isNotEmpty() == true

    /**
     * Declares here everything [other] declares, sharing the declared things themselves: how a library's built-ins,
     * analysed once, are given to each program's own table. Every declaration map above is copied; one added to this
     * class must be added here too.
     */
    internal fun declareAllOf(other: SymbolTable) {
        other._propertyDeclarations?.let { if (it.isNotEmpty()) ensurePropertyDeclarations().putAll(it) }
        other._propertyValues?.let { if (it.isNotEmpty()) ensurePropertyValues().putAll(it) }
        other._propertyOwners?.let { if (it.isNotEmpty()) ensurePropertyOwners().putAll(it) }
        other._functionOwners?.let { if (it.isNotEmpty()) ensureFunctionOwners().putAll(it) }
        other._transformedSymbols?.let { if (it.isNotEmpty()) ensureTransformedSymbols().putAll(it) }
        other._transformedSymbolsByDeclaredName?.let { if (it.isNotEmpty()) ensureTransformedSymbolsByDeclaredName().putAll(it) }
        other.functionDeclarations?.let { if (it.isNotEmpty()) ensureFunctionDeclarations().putAll(it) }
        other.extensionFunctionDeclarations?.let { if (it.isNotEmpty()) ensureExtensionFunctionDeclarations().putAll(it) }
        other.extensionProperties?.let { if (it.isNotEmpty()) ensureExtensionProperties().putAll(it) }
        other._classDeclarations?.let { if (it.isNotEmpty()) ensureClassDeclarations().putAll(it) }
        other._typeAlias?.let {
            if (it.isNotEmpty()) {
                ensureTypeAlias().putAll(it)
                rootState?.hasAnyTypeAliasDeclared = true
            }
        }
        other._typeAliasResolution?.let { if (it.isNotEmpty()) ensureTypeAliasResolution().putAll(it) }
        other.userTypeAliases?.let {
            if (it.isNotEmpty()) {
                ensureUserTypeAliases().putAll(it)
                rootState?.hasAnyUserTypeAliasDeclared = true
            }
        }
    }

    internal lateinit var rootScope: SymbolTable
    internal var rootState: RootScopeState? = if (scopeLevel == 0) RootScopeState() else null
        private set

    private fun hasRootScope() = ::rootScope.isInitialized
    val AnyType get() = ANY_TYPE
    val IntType: PrimitiveType get() = rootState!!.intType
    val LongType: PrimitiveType get() = rootState!!.longType
    val DoubleType: PrimitiveType get() = rootState!!.doubleType
    val BooleanType: PrimitiveType get() = rootState!!.booleanType
    val StringType: PrimitiveType get() = rootState!!.stringType
    val CharType: PrimitiveType get() = rootState!!.charType
    val ByteType: PrimitiveType get() = rootState!!.byteType
    val ShortType: PrimitiveType get() = rootState!!.shortType
    val FloatType: PrimitiveType get() = rootState!!.floatType
    val UByteType: PrimitiveType get() = rootState!!.uByteType
    val UShortType: PrimitiveType get() = rootState!!.uShortType
    val UIntType: PrimitiveType get() = rootState!!.uIntType
    val ULongType: PrimitiveType get() = rootState!!.uLongType
    val NullableIntType: PrimitiveType get() = rootState!!.nullableIntType
    val NullableLongType: PrimitiveType get() = rootState!!.nullableLongType
    val NullableDoubleType: PrimitiveType get() = rootState!!.nullableDoubleType
    val NullableBooleanType: PrimitiveType get() = rootState!!.nullableBooleanType
    val NullableStringType: PrimitiveType get() = rootState!!.nullableStringType
    val NullableCharType: PrimitiveType get() = rootState!!.nullableCharType
    val NullableByteType: PrimitiveType get() = rootState!!.nullableByteType
    val NullableShortType: PrimitiveType get() = rootState!!.nullableShortType
    val NullableFloatType: PrimitiveType get() = rootState!!.nullableFloatType
    val NullableUByteType: PrimitiveType get() = rootState!!.nullableUByteType
    val NullableUShortType: PrimitiveType get() = rootState!!.nullableUShortType
    val NullableUIntType: PrimitiveType get() = rootState!!.nullableUIntType
    val NullableULongType: PrimitiveType get() = rootState!!.nullableULongType

    /** Returns a pooled [BooleanValue] for this root scope. */
    internal fun booleanValue(value: Boolean): BooleanValue {
        val rs = rootState!!
        return if (value) {
            rs.trueValue ?: BooleanValue(true, rootScope).also { rs.trueValue = it }
        } else {
            rs.falseValue ?: BooleanValue(false, rootScope).also { rs.falseValue = it }
        }
    }

    /** Returns a pooled computed [IntValue] (`literal == null`) for `-128..1023`, or a fresh instance otherwise. */
    internal fun intValue(value: Int): IntValue {
        if (value in -128..1023) {
            val rs = rootState!!
            val pool = rs.intPool ?: arrayOfNulls<IntValue>(1152).also { rs.intPool = it }
            val idx = value + 128
            return pool[idx] ?: IntValue(value, rootScope).also { pool[idx] = it }
        }
        return IntValue(value, rootScope)
    }

    /** Returns a pooled computed [LongValue] (`literal == null`) for `-16..255`, or a fresh instance otherwise. */
    internal fun longValue(value: Long): LongValue {
        if (value in -16L..255L) {
            val rs = rootState!!
            val pool = rs.longPool ?: arrayOfNulls<LongValue>(272).also { rs.longPool = it }
            val idx = (value + 16L).toInt()
            return pool[idx] ?: LongValue(value, rootScope).also { pool[idx] = it }
        }
        return LongValue(value, rootScope)
    }

    /** Returns a pooled [CharValue] for ASCII `0..127`, or a fresh instance otherwise. */
    internal fun charValue(value: Char): CharValue {
        val code = value.code
        if (code in 0..127) {
            val rs = rootState!!
            val pool = rs.charPool ?: arrayOfNulls<CharValue>(128).also { rs.charPool = it }
            return pool[code] ?: CharValue(value, rootScope).also { pool[code] = it }
        }
        return CharValue(value, rootScope)
    }

    protected fun initPrimitiveTypes() {
        fun getPrimitiveClass(typeName: PrimitiveTypeName, isNullable: Boolean): ClassDefinition {
            return rootScope.findClassDef("${typeName.name}${if (isNullable) "?" else ""}", isThisScopeOnly = true)
                ?: throw RuntimeException("Cannot find class ${typeName.name}")
        }

        fun getPrimitiveType(typeName: PrimitiveTypeName, isNullable: Boolean): PrimitiveType {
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
            val rs = rootState!!
            rs.intType = getPrimitiveType(PrimitiveTypeName.Int, isNullable = false)
            rs.longType = getPrimitiveType(PrimitiveTypeName.Long, isNullable = false)
            rs.doubleType = getPrimitiveType(PrimitiveTypeName.Double, isNullable = false)
            rs.booleanType = getPrimitiveType(PrimitiveTypeName.Boolean, isNullable = false)
            rs.stringType = getPrimitiveType(PrimitiveTypeName.String, isNullable = false)
            rs.charType = getPrimitiveType(PrimitiveTypeName.Char, isNullable = false)
            rs.byteType = getPrimitiveType(PrimitiveTypeName.Byte, isNullable = false)
            rs.shortType = getPrimitiveType(PrimitiveTypeName.Short, isNullable = false)
            rs.floatType = getPrimitiveType(PrimitiveTypeName.Float, isNullable = false)
            rs.uByteType = getPrimitiveType(PrimitiveTypeName.UByte, isNullable = false)
            rs.uShortType = getPrimitiveType(PrimitiveTypeName.UShort, isNullable = false)
            rs.uIntType = getPrimitiveType(PrimitiveTypeName.UInt, isNullable = false)
            rs.uLongType = getPrimitiveType(PrimitiveTypeName.ULong, isNullable = false)
            rs.nullableIntType = getPrimitiveType(PrimitiveTypeName.Int, isNullable = true)
            rs.nullableLongType = getPrimitiveType(PrimitiveTypeName.Long, isNullable = true)
            rs.nullableDoubleType = getPrimitiveType(PrimitiveTypeName.Double, isNullable = true)
            rs.nullableBooleanType = getPrimitiveType(PrimitiveTypeName.Boolean, isNullable = true)
            rs.nullableStringType = getPrimitiveType(PrimitiveTypeName.String, isNullable = true)
            rs.nullableCharType = getPrimitiveType(PrimitiveTypeName.Char, isNullable = true)
            rs.nullableByteType = getPrimitiveType(PrimitiveTypeName.Byte, isNullable = true)
            rs.nullableShortType = getPrimitiveType(PrimitiveTypeName.Short, isNullable = true)
            rs.nullableFloatType = getPrimitiveType(PrimitiveTypeName.Float, isNullable = true)
            rs.nullableUByteType = getPrimitiveType(PrimitiveTypeName.UByte, isNullable = true)
            rs.nullableUShortType = getPrimitiveType(PrimitiveTypeName.UShort, isNullable = true)
            rs.nullableUIntType = getPrimitiveType(PrimitiveTypeName.UInt, isNullable = true)
            rs.nullableULongType = getPrimitiveType(PrimitiveTypeName.ULong, isNullable = true)
            rs.primitivesInitialized = true
        }
    }

    init {
        if (scopeLevel == 0) {
            rootScope = this
        } else if (parentScope != null) {
            // The root of a table is its parent's root, known already; finding it walked the whole chain.
            val p = parentScope!!
            rootScope = if (p.hasRootScope()) p.rootScope else findScope(0)
            rootState = rootScope.rootState
        }
    }

    open fun init() {
        initPrimitiveTypes()
    }

    fun declareProperty(position: SourcePosition, name: String, type: TypeNode, isMutable: Boolean) {
        if (hasProperty(name = name, true)) {
            throw DuplicateIdentifierException(position = position, name = name, classifier = IdentifierClassifier.Property)
        }

        logD { "declareProperty($position, $name, ${type.descriptiveName()}, $isMutable)" }
        val dataType = typeNodeToDataType(type)
            ?: throw SemanticException(position, "Unknown type ${type.name}")
        ensurePropertyDeclarations()[name] = PropertyType(type = dataType, isMutable = isMutable)
    }

    internal fun declareProperty(position: SourcePosition, name: String, dataType: DataType, isMutable: Boolean) {
        if (_propertyDeclarations?.containsKey(name) == true) {
            throw DuplicateIdentifierException(position = position, name = name, classifier = IdentifierClassifier.Property)
        }
        ensurePropertyDeclarations()[name] = PropertyType(type = dataType, isMutable = isMutable)
    }

    internal fun declareAndAssignProperty(
        position: SourcePosition,
        name: String,
        dataType: DataType,
        isMutable: Boolean,
        value: RuntimeValue,
    ): RuntimeValueHolder {
        val valMap = ensurePropertyValues()
        if (valMap.containsKey(name) || _propertyDeclarations?.containsKey(name) == true) {
            throw DuplicateIdentifierException(position = position, name = name, classifier = IdentifierClassifier.Property)
        }
        val valueType = value.type()
        if (dataType !== valueType && !dataType.isCastableFrom(valueType) && dataType != valueType) {
            throw RuntimeException("Expected type ${dataType.descriptiveName} but actual type is ${valueType.descriptiveName}")
        }
        val holder = RuntimeValueHolder(dataType, isMutable, value)
        valMap[name] = holder
        return holder
    }

    open fun findTypeAlias(name: String): Pair<DataType, SymbolTable>? {
        var scope: SymbolTable? = this
        while (scope != null) {
            if (scope !== this && scope.hasCustomAliasLookup) {
                return scope.findTypeAlias(name)
            }
            scope._typeAlias?.get(name)?.let { return it to scope }
            scope = scope.parentScope
        }
        return null
    }

    open fun findUserTypeAlias(name: String, isThisScopeOnly: Boolean = false): Pair<UserTypeAliasDefinition, SymbolTable>? {
        var scope: SymbolTable? = this
        while (scope != null) {
            if (scope !== this && scope.hasCustomAliasLookup) {
                return scope.findUserTypeAlias(name, isThisScopeOnly)
            }
            scope.userTypeAliases?.get(name)?.let { return it to scope }
            if (isThisScopeOnly) return null
            scope = scope.parentScope
        }
        return null
    }

    private fun hasAnyAliasForName(name: String): Boolean {
        val rs = rootState
        if (!hasCustomAliasLookup && rs != null && !rs.hasAnyTypeAliasDeclared && !rs.hasAnyUserTypeAliasDeclared) {
            return false
        }
        var scope: SymbolTable? = this
        while (scope != null) {
            if (scope.hasCustomAliasLookup) {
                if (scope.findTypeAlias(name) != null || scope.findUserTypeAlias(name, isThisScopeOnly = true) != null) {
                    return true
                }
            } else {
                if (scope._typeAlias?.containsKey(name) == true) return true
                if (scope.userTypeAliases?.containsKey(name) == true) return true
            }
            scope = scope.parentScope
        }
        return false
    }

    fun declareUserTypeAlias(position: SourcePosition, alias: UserTypeAliasDefinition) {
        val map = ensureUserTypeAliases()
        if (map.containsKey(alias.name) || _classDeclarations?.containsKey(alias.name) == true) {
            throw DuplicateIdentifierException(position, alias.name, IdentifierClassifier.TypeAlias)
        }
        map[alias.name] = alias
        if (alias.fullQualifiedName != alias.name) {
            map[alias.fullQualifiedName] = alias
        }
        rootState?.hasAnyUserTypeAliasDeclared = true
    }

    internal fun putUserTypeAlias(localName: String, alias: UserTypeAliasDefinition) {
        ensureUserTypeAliases()[localName] = alias
        rootState?.hasAnyUserTypeAliasDeclared = true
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
        if (!hasCustomAliasLookup && rootState?.hasAnyUserTypeAliasDeclared == false) {
            return type
        }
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
        val map = ensureTypeAlias()
        if (map.containsKey(name) || map.containsKey("$name?")) {
            throw DuplicateIdentifierException(position, name, IdentifierClassifier.TypeAlias)
        }
        val typeUpperBound = typeUpperBound ?: TypeNode(SourcePosition.NONE, "Any", null, true)
        map[name] = SymbolTableTypeVisitCache(name).let { cache ->
            referenceSymbolTable.typeNodeToDataType(typeUpperBound, visitCache = cache)!!
                .also { result -> cache.postVisit(name, result) }
        }
        map["$name?"] = SymbolTableTypeVisitCache("$name?").let { cache ->
            referenceSymbolTable.typeNodeToDataType(typeUpperBound.copy(isNullable = true), visitCache = cache)!!
                .also { result -> cache.postVisit("$name?", result) }
        }
        rootState?.hasAnyTypeAliasDeclared = true
    }

    fun declareTypeAliasResolution(position: SourcePosition, name: String, type: TypeNode, referenceSymbolTable: SymbolTable = this) {
        if (findTypeAlias(name) == null || findTypeAlias("$name?") == null) {
            throw RuntimeException("Type alias $name not found")
        }
        val map = ensureTypeAliasResolution()
        if (map.containsKey(name) || map.containsKey("$name?")) {
            throw DuplicateIdentifierException(position, name, IdentifierClassifier.TypeResolution)
        }
        logD { "declareTypeAliasResolution1($position, $name, ${type.descriptiveName()})" }
        map[name] = referenceSymbolTable.assertToDataType(type)
        map["$name?"] = referenceSymbolTable.assertToDataType(type.copy(isNullable = true))
    }

    fun declareTypeAliasResolution(position: SourcePosition, name: String, type: DataType) {
        if (findTypeAlias(name) == null || findTypeAlias("$name?") == null) {
            throw RuntimeException("Type alias $name not found")
        }
        val map = ensureTypeAliasResolution()
        if (map.containsKey(name) || map.containsKey("$name?")) {
            throw DuplicateIdentifierException(position, name, IdentifierClassifier.TypeResolution)
        }
        logD { "declareTypeAliasResolution2($position, $name, ${type.descriptiveName})" }
        map[name] = type
        map["$name?"] = type.copyOf(isNullable = true)
    }

    internal fun replaceTypeAliasResolution(name: String, type: DataType) {
        val map = ensureTypeAliasResolution()
        map[name] = type
        map["$name?"] = type.copyOf(isNullable = true)
    }

    fun findTypeAliasResolution(name: String): DataType? {
        var scope: SymbolTable? = this
        while (scope != null) {
            scope._typeAliasResolution?.get(name)?.let { return it }
            scope = scope.parentScope
        }
        return null
    }

    fun assertToDataType(type: TypeNode, visitCache: SymbolTableTypeVisitCache? = null): DataType {
        val isCacheCreator = visitCache != null && visitCache.isEmpty

        return typeNodeToDataType(type, visitCache)
            ?.also {
                if (isCacheCreator) {
                    visitCache!!.throwErrorIfThereIsUnprocessedRepeatedType()
                }
            }
            ?: throw UnknownTypeException(type.descriptiveName())
    }

    /** The resolver of built-in [clazz]'s members, made once per root scope once the type cache is open. */
    internal fun builtinResolver(clazz: ClassDefinition, make: () -> ClassMemberResolver): ClassMemberResolver {
        val rs = rootState ?: return make()
        if (!rs.isTypeCacheOpen) return make()
        return rs.builtinResolvers.getOrPut(clazz, make)
    }

    /**
     * Returns true if [type] or any of its nested type arguments (including function-type
     * receiver, parameter, and return types) resolves through an active type parameter or
     * user typealias visible from this scope.
     */
    internal fun containsScopedTypeParamOrAlias(type: TypeNode): Boolean {
        val rs = rootState
        if (!hasCustomAliasLookup && rs != null && !rs.hasAnyTypeAliasDeclared && !rs.hasAnyUserTypeAliasDeclared) {
            return false
        }
        fun check(t: TypeNode): Boolean {
            if (t is FunctionTypeNode) {
                if (t.receiverType != null && check(t.receiverType)) return true
                t.parameterTypes?.forEach { if (check(it)) return true }
                if (t.returnType != null && check(t.returnType)) return true
                return false
            }
            val name = t.name
            if (name != "*" && name != "<Repeated>" && name != TypeNode.IGNORE.name) {
                if (hasAnyAliasForName(name) || hasAnyAliasForName("$name?")) return true
                val ref = t.transformedRefName
                if (ref != null && ref != name && (hasAnyAliasForName(ref) || hasAnyAliasForName("$ref?"))) return true
            }
            val args = t.arguments
            if (args != null) {
                for (i in args.indices) {
                    if (check(args[i])) return true
                }
            }
            return false
        }
        return check(type)
    }

    internal fun containsScopedTypeParamOrAlias(typeArguments: List<TypeNode>?): Boolean {
        if (typeArguments.isNullOrEmpty()) return false
        val rs = rootState
        if (!hasCustomAliasLookup && rs != null && !rs.hasAnyTypeAliasDeclared && !rs.hasAnyUserTypeAliasDeclared) {
            return false
        }
        for (i in typeArguments.indices) {
            if (containsScopedTypeParamOrAlias(typeArguments[i])) return true
        }
        return false
    }

    /** Cached resolver for `(clazz, typeArguments)` on the root scope once the type cache is open. */
    internal fun parameterizedResolver(
        clazz: ClassDefinition,
        typeArguments: List<TypeNode>,
        make: () -> ClassMemberResolver,
    ): ClassMemberResolver {
        val rs = rootState ?: return make()
        if (!rs.isTypeCacheOpen || containsScopedTypeParamOrAlias(typeArguments)) return make()
        return rs.parameterizedResolvers.getOrPut(ResolverCacheKey(clazz, typeArguments), make)
    }

    /** Runtime resolver cached by concrete `(clazz, DataType arguments)` on the root scope; cleared on reset. */
    internal fun runtimeMemberResolver(
        clazz: ClassDefinition,
        typeArguments: List<DataType>,
        make: () -> ClassMemberResolver,
    ): ClassMemberResolver {
        val rs = rootState ?: return make()
        if (!rs.isTypeCacheOpen) return make()
        return rs.runtimeMemberResolvers.getOrPut(RuntimeTypeCacheKey(clazz, typeArguments), make)
    }

    /** Runtime [ObjectType] cached by concrete `(clazz, DataType arguments)` on the root scope; cleared on reset. */
    internal fun runtimeObjectType(
        clazz: ClassDefinition,
        typeArguments: List<DataType>,
        make: () -> ObjectType,
    ): ObjectType {
        val rs = rootState ?: return make()
        if (!rs.isTypeCacheOpen) return make()
        return rs.runtimeObjectTypes.getOrPut(RuntimeTypeCacheKey(clazz, typeArguments), make)
    }

    internal fun clearPerRunCaches() {
        rootState?.clearPerRunCaches(rootScope)
    }

    /** Lets this root scope keep resolved built-in types: its built-in classes are complete. */
    internal fun openTypeCache() {
        rootState?.isTypeCacheOpen = true
    }

    /** The classes [type]'s names find, in order, where every one is a built-in class and none a type parameter. */
    private fun builtinClassesOf(type: TypeNode, into: MutableList<ClassDefinition>): Boolean {
        if (type is FunctionTypeNode) return false
        if (type.name == "*") return true
        val lookupName = type.transformedRefName ?: type.name
        if (hasAnyAliasForName(lookupName)) return false
        if (type.transformedRefName != null && hasAnyAliasForName(type.name)) return false
        val (clazz, scope) = findClass(lookupName) ?: return false
        if (scope.scopeLevel != 0) return false
        into += clazz
        val args = type.arguments ?: return true
        for (i in args.indices) {
            if (!builtinClassesOf(args[i], into)) return false
        }
        return true
    }

    fun typeNodeToDataType(type: TypeNode, visitCache: SymbolTableTypeVisitCache? = null): DataType? {
        val cacheEmpty = visitCache == null || visitCache.isEmpty
        val rs = rootState
        if (cacheEmpty && type !is FunctionTypeNode && type.arguments == null) {
            if (rs != null && rs.primitivesInitialized && type.transformedRefName == null) {
                val prim = type.toPrimitiveDataType(this)
                if (prim != null && !hasAnyAliasForName(type.name)) {
                    return prim
                }
            }
            if (rs != null && rs.isTypeCacheOpen && type.name != "*" && type.name != "<Repeated>") {
                val lookupName = type.transformedRefName ?: type.name
                if (!hasAnyAliasForName(lookupName) && (type.transformedRefName == null || !hasAnyAliasForName(type.name))) {
                    val clazz = findClassDef(lookupName)
                    if (clazz != null && clazz.typeParameters.isEmpty()) {
                        val cached = if (type.isNullable) clazz.cachedNullableType else clazz.cachedNonNullableType
                        if (cached != null) return cached
                        if (clazz.isInInterpreter) {
                            val resolved = resolveObjectType(clazz, null, type.isNullable, visitCache = null)
                            if (type.isNullable) {
                                clazz.cachedNullableType = resolved
                            } else {
                                clazz.cachedNonNullableType = resolved
                            }
                            return resolved
                        }
                    }
                }
            }
        }
        if (!cacheEmpty || rs == null || !rs.isTypeCacheOpen) {
            return resolveTypeNodeWithAutoCache(type, visitCache)
        }
        val classes = ArrayList<ClassDefinition>(2)
        if (!builtinClassesOf(type, classes)) return resolveTypeNodeWithAutoCache(type, visitCache)
        val key = type.descriptiveName()
        rs.resolvedBuiltinTypes[key]?.let { (found, resolved) ->
            if (found.size == classes.size && found.indices.all { found[it] === classes[it] }) return resolved
        }
        return resolveTypeNodeWithAutoCache(type, visitCache)?.also { rs.resolvedBuiltinTypes[key] = classes to it }
    }

    private fun resolveTypeNodeWithAutoCache(type: TypeNode, visitCache: SymbolTableTypeVisitCache?): DataType? {
        if (visitCache != null) {
            return resolveTypeNode(type, visitCache)
        }
        val created = SymbolTableTypeVisitCache()
        return resolveTypeNode(type, created)?.also {
            created.throwErrorIfThereIsUnprocessedRepeatedType()
        }
    }

    private fun resolveTypeNode(type: TypeNode, visitCache: SymbolTableTypeVisitCache): DataType? {
        if (type.name == "*") {
            return StarType // TODO: additional validations of use of type *?
        }

        if (type.name == "<Repeated>") {
            return RepeatedType(type.arguments!!.first().name, type.arguments!!.first().name.endsWith("?"))
        }

        if (visitCache.isVisited(type)) {
            return RepeatedType(type.descriptiveName(), type.isNullable).also {
                visitCache.postVisit(type, it)
            }
        }

        if (hasCustomAliasLookup || rootState?.hasAnyTypeAliasDeclared != false) {
            val aliasKey = if (type.isNullable) "${type.name}?" else type.name
            val alias = findTypeAlias(aliasKey)
            if (alias != null) {
                return (findTypeAliasResolution(aliasKey)
                    ?: TypeParameterType(type.name, type.isNullable, alias.first)).also {
                    visitCache.postVisit(type, it)
                }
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
        val clazz = findClassDef(lookupName) ?: return null
        if (type.transformedRefName == null && clazz.fullQualifiedName != type.name) {
            type.transformedRefName = clazz.fullQualifiedName
        }
        // validate type arguments
        // TODO optimize so that we don't have to validate every time
        if (clazz.typeParameters.size != (type.arguments?.size ?: 0)) {
            throw RuntimeException("Number of type arguments (${type.arguments?.size ?: 0}) does not match with number of type parameters ${clazz.typeParameters.size} of class ${clazz.fullQualifiedName}")
        }
        val typeArgs = type.arguments
        if (typeArgs != null && typeArgs.isNotEmpty()) {
            val typeArgumentMap = clazz.typeParameters.withIndex().associate { it.value.name to typeArgs[it.index] }
            typeArgs.forEachIndexed { index, it ->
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

                val upperBound = clazz.typeParameters[index].typeUpperBound?.resolveGenericParameterTypeArguments(typeArgumentMap) ?: TypeNode(SourcePosition.NONE, "Any", null, true)
                if (!(typeNodeToDataType(upperBound, visitCache.copy()) ?: return null).isAssignableFrom(typeNodeToDataType(it, visitCache.copy()) ?: return null)) {
                    throw RuntimeException("Type argument ${it.descriptiveName()} is out of bound (${upperBound.descriptiveName()})")
                }
            }
        }

        val inputType = type
        val resolved = resolveObjectType(clazz, typeArgs, type.isNullable, visitCache = visitCache)
        if (resolved.clazz != clazz) {
            throw RuntimeException("genericResolver.genericResolutions is wrong")
        }

        return resolved.also { visitCache.postVisit(inputType, it) }
    }

    fun resolveObjectType(
        clazz: ClassDefinition,
        typeArguments: List<TypeNode>?,
        isNullable: Boolean,
        upToIndex: Int = -1,
        visitCache: SymbolTableTypeVisitCache? = null,
    ): ObjectType {
        val rs = rootState
        if (typeArguments.isNullOrEmpty() && clazz.typeParameters.isEmpty() && (visitCache == null || visitCache.isEmpty) && rs != null && rs.isTypeCacheOpen && clazz.isInInterpreter) {
            val cached = if (isNullable) clazz.cachedNullableType else clazz.cachedNonNullableType
            if (cached != null) return cached
        }
        val effectiveArgs = if (typeArguments.isNullOrEmpty() && clazz.typeParameters.isEmpty()) null else typeArguments ?: emptyList()
        val genericResolver = ClassMemberResolver.create(this, clazz, effectiveArgs)!!
        val effectiveCache = visitCache ?: SymbolTableTypeVisitCache()

        fun resolve(type: ClassDefinition, cache: SymbolTableTypeVisitCache): ObjectType {
            val resolution = genericResolver.genericResolutionsByTypeName[type.fullQualifiedName]!!
            cache.preVisit(type)
            val argVariances = if (type.typeParameters.isEmpty()) {
                emptyList()
            } else {
                type.typeParameters.map { tp ->
                    resolution[tp.name]?.variance ?: TypeVariance.INVARIANT
                }
            }
            val resolvedArgs = if (type.typeParameters.isEmpty()) {
                emptyList()
            } else {
                type.typeParameters.map { tp ->
                    val argument = resolution[tp.name]!!
                    assertToDataType(argument, cache.copy())
                }
            }
            val resolvedSuperTypes: List<ObjectType> = if (type.superClass == null && type.superInterfaces.isEmpty()) {
                emptyList()
            } else {
                (listOfNotNull(type.superClass) + type.superInterfaces)
                    .flatMap {
                        if (cache.isVisited(it)) {
                            return@flatMap emptyList()
                        }
                        logV { "resolve ${it.fullQualifiedName} from ${type.fullQualifiedName}" }
                        val superType = resolve(it, cache.copy())
                        logV { "superType ${superType.descriptiveName} with super types ${superType.superTypes}" }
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
                    .values.toList()
            }
            return ObjectType(
                clazz = type,
                arguments = resolvedArgs,
                isNullable = isNullable,
                superTypes = resolvedSuperTypes,
                argumentVariances = if (argVariances.any { it != TypeVariance.INVARIANT }) argVariances else emptyList(),
            ).also {
                cache.postVisit(type, it)
            }
        }

        val isCacheCreator = visitCache == null || effectiveCache.isEmpty

        return resolve(clazz, effectiveCache).also { result ->
            if (isCacheCreator) {
                effectiveCache.throwErrorIfThereIsUnprocessedRepeatedType()
            }
            if (typeArguments.isNullOrEmpty() && clazz.typeParameters.isEmpty() && rs != null && rs.isTypeCacheOpen && clazz.isInInterpreter) {
                if (isNullable) {
                    clazz.cachedNullableType = result
                } else {
                    clazz.cachedNonNullableType = result
                }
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
        _propertyDeclarations?.remove(name)
        _propertyValues?.remove(name)
    }

    fun undeclarePropertyByDeclaredName(declaredName: String) {
        undeclareProperty(findTransformedNameByDeclaredName(declaredName))
    }

    /**
     * Only use in SemanticAnalyzer
     */
    fun declarePropertyOwner(name: String, owner: String, extensionPropertyRef: String? = null) {
        logD { "declarePropertyOwner($name, $owner, $extensionPropertyRef)" }
        ensurePropertyOwners()[name] = PropertyOwnerInfo(ownerRefName = owner, extensionPropertyRef = extensionPropertyRef)
    }

    /**
     * Only use in SemanticAnalyzer
     */
    fun declareFunctionOwner(name: String, function: FunctionDeclarationNode, owner: String) {
        ensureFunctionOwners()[functionNameTransform(name, function)] = owner
    }

    /**
     * Only use in SemanticAnalyzer
     *
     * @param name use transformed name
     */
    fun findPropertyOwner(name: String): PropertyOwnerInfo? {
        var scope: SymbolTable? = this
        while (scope != null) {
            val map = scope._propertyOwners
            if (map != null && map.containsKey(name)) {
                return map[name]
            }
            scope = scope.parentScope
        }
        return null
    }

    /**
     * Only use in SemanticAnalyzer
     */
    fun findFunctionOwner(name: String): String? {
        var scope: SymbolTable? = this
        while (scope != null) {
            val map = scope._functionOwners
            if (map != null && map.containsKey(name)) {
                return map[name]
            }
            scope = scope.parentScope
        }
        return null
    }

    fun assign(name: String, value: RuntimeValue): Boolean {
        var scope: SymbolTable? = this
        while (scope != null) {
            val existing = scope._propertyValues?.get(name)
            if (existing != null) {
                if (existing is RuntimeValueHolder) {
                    existing.assign(value = value)
                } else {
                    val valueType = value.type()
                    val propType = existing.type
                    if (propType !== valueType && !propType.isCastableFrom(valueType) && propType != valueType) {
                        throw RuntimeException("Expected type ${propType.descriptiveName} but actual type is ${valueType.descriptiveName}")
                    }
                    existing.assign(value = value)
                }
                return true
            }
            val propType = scope._propertyDeclarations?.get(name)
            if (propType != null) {
                val valueType = value.type()
                if (propType.type !== valueType && !propType.type.isCastableFrom(valueType) && propType.type != valueType) {
                    throw RuntimeException("Expected type ${propType.type.descriptiveName} but actual type is ${valueType.descriptiveName}")
                }
                val holder = RuntimeValueHolder(propType.type, propType.isMutable, value)
                scope.ensurePropertyValues()[name] = holder
                return true
            }
            scope = scope.parentScope
        }
        throw RuntimeException("The variable `$name` has not been declared")
    }

    fun hasAssignedInThisScope(name: String): Boolean {
        return _propertyValues?.get(name) != null
    }

    open fun getPropertyTypeOrNull(name: String, isThisScopeOnly: Boolean = false): Pair<PropertyType, SymbolTable>? {
        val local = _propertyDeclarations?.get(name)
            ?: _propertyValues?.get(name)?.let { PropertyType(it.type, (it as? RuntimeValueHolder)?.isMutable ?: true) }
        return (local?.let { it to this }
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
        var scope: SymbolTable? = this
        while (scope != null) {
            val holder = scope._propertyValues?.get(name)
            if (holder != null) {
                return holder.read()
            }
            if (scope._propertyDeclarations?.containsKey(name) == true) {
                // `var w: Int` read before it is given a value: a failure of the script, where it reads it.
                throw IllegalStateException("`${name.substringBefore('/')}` has no value yet: give it one before reading it")
            }
            if (isThisScopeOnly) break
            scope = scope.parentScope
        }
        throw RuntimeException("The variable `$name` has not been declared")
    }

    fun putPropertyHolder(name: String, isMutable: Boolean, holder: RuntimeValueAccessor) {
        val valMap = ensurePropertyValues()
        if (valMap.containsKey(name)) {
            throw RuntimeException("Property `$name` has already been defined")
        }
        ensurePropertyDeclarations()[name] = PropertyType(holder.type, isMutable)
        valMap[name] = holder
    }

    internal fun putRuntimePropertyHolder(name: String, holder: RuntimeValueAccessor) {
        val valMap = ensurePropertyValues()
        if (valMap.containsKey(name) || _propertyDeclarations?.containsKey(name) == true) {
            throw RuntimeException("Property `$name` has already been defined")
        }
        valMap[name] = holder
    }

    internal fun replacePropertyHolder(name: String, isMutable: Boolean, holder: RuntimeValueAccessor) {
        ensurePropertyValues()[name] = holder
    }

    fun getPropertyHolder(name: String, isThisScopeOnly: Boolean = false): RuntimeValueAccessor {
        var scope: SymbolTable? = this
        while (scope != null) {
            scope._propertyValues?.get(name)?.let { return it }
            if (isThisScopeOnly) break
            scope = scope.parentScope
        }
        throw RuntimeException("The variable `$name` has not been declared")
    }

    internal fun getPropertyHolderOrNull(name: String, isThisScopeOnly: Boolean = false): RuntimeValueAccessor? {
        var scope: SymbolTable? = this
        while (scope != null) {
            scope._propertyValues?.get(name)?.let { return it }
            if (isThisScopeOnly) return null
            scope = scope.parentScope
        }
        return null
    }

    /** The names a script can write here: of the properties, functions and classes declared in this scope or around it. */
    fun declaredNames(): Set<String> = buildSet {
        var scope: SymbolTable? = this@SymbolTable
        while (scope != null) {
            scope._propertyDeclarations?.keys?.mapTo(this) { it.substringBefore('/') }
            scope._propertyValues?.keys?.mapTo(this) { it.substringBefore('/') }
            scope.functionDeclarations?.values?.mapTo(this) { it.name }
            scope._classDeclarations?.keys?.mapTo(this) { it.substringAfterLast('.') }
            scope = scope.parentScope
        }
    }

    /** The names of the types a script can write here: of its classes and type aliases. */
    fun typeNames(): Set<String> = buildSet {
        var scope: SymbolTable? = this@SymbolTable
        while (scope != null) {
            scope._classDeclarations?.keys?.mapTo(this) { it.substringAfterLast('.') }
            scope._typeAlias?.keys?.filterTo(this) { !it.endsWith("?") }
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
            scope.extensionFunctionDeclarations?.values
                ?.filter { (receiver, _) -> runCatching { receiver.isConvertibleFrom(type) }.getOrDefault(false) }
                ?.mapTo(this) { it.second.name }
            scope.extensionProperties?.values
                ?.filter { property ->
                    runCatching { property.receiverType?.let { typeNodeToDataType(it) }?.isConvertibleFrom(type) == true }.getOrDefault(false)
                }
                ?.mapTo(this) { it.declaredName }
            scope = scope.parentScope
        }
    }

    open fun hasProperty(name: String, isThisScopeOnly: Boolean = false): Boolean {
        val thisScopeResult = (_propertyValues?.containsKey(name) == true) || (_propertyDeclarations?.containsKey(name) == true)
        if (isThisScopeOnly) {
            return thisScopeResult
        }
        return thisScopeResult || (parentScope?.hasProperty(name) ?: false)
    }

    fun declareFunction(position: SourcePosition, name: String, node: FunctionDeclarationNode): String {
        val functionSignature = functionNameTransform(name = name, function = node)
        val map = ensureFunctionDeclarations()
        if (map.containsKey(functionSignature)) {
            throw DuplicateIdentifierException(position = position, name = name, classifier = IdentifierClassifier.Function)
        }
        map[functionSignature] = node
        return functionSignature
    }

    fun findFunction(name: String, isThisScopeOnly: Boolean = false): Pair<FunctionDeclarationNode, SymbolTable>? {
        var scope: SymbolTable? = this
        while (scope != null) {
            scope.functionDeclarations?.get(name)?.let { return it to scope }
            if (isThisScopeOnly) return null
            scope = scope.parentScope
        }
        return null
    }

    internal fun findFunctionNode(name: String, isThisScopeOnly: Boolean = false): FunctionDeclarationNode? {
        var scope: SymbolTable? = this
        while (scope != null) {
            scope.functionDeclarations?.get(name)?.let { return it }
            if (isThisScopeOnly) return null
            scope = scope.parentScope
        }
        return null
    }

    fun declareExtensionFunction(position: SourcePosition, name: String, node: FunctionDeclarationNode, receiverType: DataType? = null): String {
        val functionSignature = functionNameTransform(name = name, function = node)
        val map = ensureExtensionFunctionDeclarations()
        if (map.containsKey(functionSignature)) {
            throw DuplicateIdentifierException(position = position, name = name, classifier = IdentifierClassifier.Function)
        }
        logV { "declareExtensionFunction($position, $name, ${node.receiver?.let { "$it." } ?: ""}${node.name})" }
        val resolvedReceiverType = receiverType ?: run {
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
        map[functionSignature] = resolvedReceiverType to node
        return functionSignature
    }

    fun findExtensionFunction(transformedName: String, isThisScopeOnly: Boolean = false): FunctionDeclarationNode? {
        var scope: SymbolTable? = this
        while (scope != null) {
            scope.extensionFunctionDeclarations?.get(transformedName)?.let { return it.second }
            if (isThisScopeOnly) return null
            scope = scope.parentScope
        }
        return null
    }

    fun findExtensionFunctionWithReceiver(transformedName: String, isThisScopeOnly: Boolean = false): Pair<DataType, FunctionDeclarationNode>? {
        var scope: SymbolTable? = this
        while (scope != null) {
            scope.extensionFunctionDeclarations?.get(transformedName)?.let { return it }
            if (isThisScopeOnly) return null
            scope = scope.parentScope
        }
        return null
    }

    fun findExtensionFunctionsByDeclaredName(receiver: TypeNode, declaredName: String, isThisScopeOnly: Boolean = false): Collection<FunctionDeclarationNode> {
        val local = extensionFunctionDeclarations?.filter { it.value.first.name == receiver.name && it.value.second.name == declaredName }?.values?.map { it.second }
            ?: emptyList()
        return local +
            (Unit.takeIf { !isThisScopeOnly }?.let { parentScope?.findExtensionFunctionsByDeclaredName(receiver, declaredName, isThisScopeOnly) } ?: emptyList())
    }

    fun declareExtensionProperty(position: SourcePosition, transformedName: String, extensionProperty: ExtensionProperty) {
        val map = ensureExtensionProperties()
        if (map.containsKey(transformedName)) {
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
        val receiverClass = findClassDef(receiverType.name) ?: throw RuntimeException("Class `${receiverType.name}` not found")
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
        if (map.any {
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
        map[transformedName] = extensionProperty
    }

    fun findExtensionProperty(name: String, isThisScopeOnly: Boolean = false): ExtensionProperty? {
        var scope: SymbolTable? = this
        while (scope != null) {
            scope.extensionProperties?.get(name)?.let { return it }
            if (isThisScopeOnly) return null
            scope = scope.parentScope
        }
        return null
    }

    /**
     * @param resolvedReceiver resolved means there is no generic type parameter
     */
    open fun findExtensionPropertyByDeclaration(resolvedReceiver: TypeNode, declaredName: String, isThisScopeOnly: Boolean = false): Pair<String, ExtensionProperty>? {
        val local = extensionProperties?.asSequence()
            ?.filter {
                it.value.receiverType!!.name == resolvedReceiver.name &&
                        (!resolvedReceiver.isNullable || it.value.receiverType!!.isNullable) &&
                        it.value.declaredName == declaredName
            }
            // Here assumes at most 3 same-name extension properties declared: exact type or Any? or Any. exact type one has higher precedence
            ?.let {
                it.firstOrNull { it.value.receiverType!!.descriptiveName() == resolvedReceiver.descriptiveName() }
                    ?: it.firstOrNull()
            }
            ?.toPair()
        return local
            ?: Unit.takeIf { !isThisScopeOnly }?.let { parentScope?.findExtensionPropertyByDeclaration(resolvedReceiver, declaredName, isThisScopeOnly) }
    }

    /**
     * @param resolvedReceiver resolved means there is no generic type parameter
     */
    fun findExtensionPropertyByReceiver(resolvedReceiver: TypeNode, isThisScopeOnly: Boolean = false): List<Pair<String, ExtensionProperty>> {
        val local = extensionProperties
            ?.asSequence()
            ?.filter { it.value.receiverType!!.name == resolvedReceiver.name && (resolvedReceiver.isNullable || !it.value.receiverType!!.isNullable) }
            ?.map { it.toPair() }
            ?.groupBy { it.second.declaredName }
            // Here assumes at most 3 same-name extension properties declared: exact type or Any? or Any. exact type one has higher precedence
            ?.mapValues { it.value.firstOrNull { it.second.receiverType!!.descriptiveName() == resolvedReceiver.descriptiveName() } ?: it.value.first() }
            ?.map { it.value }
            ?.toList()
            ?: emptyList()
        return local +
            (Unit.takeIf { !isThisScopeOnly }?.let { parentScope?.findExtensionPropertyByReceiver(resolvedReceiver, isThisScopeOnly) }
                ?: emptyList())
    }

    fun findTransformedNameByDeclaredName(declaredName: String): String =
        _propertyValues!!.keys.firstOrNull { it.substring(0 ..< it.lastIndexOf('/')) == declaredName }!!

    fun findPropertyByDeclaredName(declaredName: String): RuntimeValue? {
        return findTransformedNameByDeclaredName(declaredName)
            .let { transformedName -> _propertyValues?.get(transformedName)?.read() }
    }

    fun declareClass(position: SourcePosition, classDefinition: ClassDefinition) {
        if (findClassDef(classDefinition.fullQualifiedName) != null) {
            throw DuplicateIdentifierException(position = position, name = classDefinition.fullQualifiedName, classifier = IdentifierClassifier.Class)
        }
        ensureClassDeclarations()[classDefinition.fullQualifiedName] = classDefinition
    }

    internal fun putClassAlias(aliasName: String, classDefinition: ClassDefinition) {
        ensureClassDeclarations()[aliasName] = classDefinition
    }

    internal fun putPropertyRaw(name: String, propertyType: PropertyType, transformedName: String) {
        ensurePropertyDeclarations()[name] = propertyType
        ensureTransformedSymbols()[IdentifierClassifier.Property to transformedName] = name
        ensureTransformedSymbolsByDeclaredName()[IdentifierClassifier.Property to name] = transformedName
    }

    open fun findClass(fullQualifiedName: String, isThisScopeOnly: Boolean = false): Pair<ClassDefinition, SymbolTable>? {
        var scope: SymbolTable? = this
        while (scope != null) {
            if (scope !== this && scope.hasCustomClassLookup) {
                return scope.findClass(fullQualifiedName, isThisScopeOnly)
            }
            scope._classDeclarations?.get(fullQualifiedName)?.let { return it to scope }
            if (isThisScopeOnly) return null
            scope = scope.parentScope
        }
        return null
    }

    internal fun findClassDef(fullQualifiedName: String, isThisScopeOnly: Boolean = false): ClassDefinition? {
        var scope: SymbolTable? = this
        while (scope != null) {
            if (scope.hasCustomClassLookup) {
                return scope.findClass(fullQualifiedName, isThisScopeOnly)?.first
            }
            scope._classDeclarations?.get(fullQualifiedName)?.let { return it }
            if (isThisScopeOnly) return null
            scope = scope.parentScope
        }
        return null
    }

    open fun functionNameTransform(name: String, function: FunctionDeclarationNode): String {
        return name
    }

    fun findRuntimeZeroArgFunction(receiverType: DataType, declaredName: String): FunctionDeclarationNode? {
        val typeName = receiverType.name
        findClassDef(typeName)?.findMemberFunctionsByDeclaredName(declaredName)?.values
            ?.firstOrNull { it.valueParameters.isEmpty() }
            ?.let { return it }
        var cur: SymbolTable? = this
        while (cur != null) {
            cur.extensionFunctionDeclarations?.values?.firstOrNull { (_, fn) ->
                fn.name == declaredName && fn.valueParameters.isEmpty() && fn.receiver?.name == typeName
            }?.second?.let { return it }
            cur = cur.parentScope
        }
        return null
    }

    // this is expensive
    fun findFunctionOrExtensionFunctionIncludingSuperclassesByDeclaredName(receiver: TypeNode, declaredName: String): Collection<FunctionDeclarationNode> {
        val expandedReceiver = expandUserTypeAlias(receiver)
        val clazz = findClassDef(expandedReceiver.transformedRefName ?: expandedReceiver.name)!!
        clazz.findMemberFunctionsByDeclaredName(declaredName).values
            .also {
                if (it.isNotEmpty()) {
                    return it
                }
            }

        val type: DataType = assertToDataType(expandedReceiver)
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
        val ts = ensureTransformedSymbols()
        if (ts.containsKey(key) || (isReverseTransformNeeded(identifierClassifier) && _transformedSymbolsByDeclaredName?.containsKey(identifierClassifier to originalName) == true)) {
            throw DuplicateIdentifierException(position, transformedName, identifierClassifier)
        }
        ts[key] = originalName
        if (isReverseTransformNeeded(identifierClassifier)) {
            ensureTransformedSymbolsByDeclaredName()[identifierClassifier to originalName] = transformedName
        }
    }

    internal fun unregisterTransformedSymbol(identifierClassifier: IdentifierClassifier, transformedName: String, originalName: String): Boolean {
        val key = identifierClassifier to transformedName
        var scope: SymbolTable? = this
        while (scope != null) {
            val ts = scope._transformedSymbols
            if (ts != null && ts.containsKey(key)) {
                ts.remove(key)
                if (isReverseTransformNeeded(identifierClassifier)) {
                    scope._transformedSymbolsByDeclaredName?.remove(identifierClassifier to originalName)
                        ?: throw RuntimeException("$identifierClassifier orig $originalName not found")
                }
                return true
            }
            scope = scope.parentScope
        }
        throw RuntimeException("$identifierClassifier $transformedName not found")
    }

    fun findTransformedSymbol(identifierClassifier: IdentifierClassifier, transformedName: String): Pair<String, SymbolTable>? {
        val key = identifierClassifier to transformedName
        var scope: SymbolTable? = this
        while (scope != null) {
            scope._transformedSymbols?.get(key)?.let { return it to scope }
            scope = scope.parentScope
        }
        return null
    }

    fun listTypeAliasInThisScope(): List<TypeParameterNode> {
        val map = _typeAlias ?: return emptyList()
        return map.map {
            TypeParameterNode(SourcePosition.NONE, it.key, it.value.toTypeNode())
        }
    }

    fun listTypeAliasInAllScopes(): List<TypeParameterNode> {
        return listTypeAliasInThisScope() + (parentScope?.listTypeAliasInAllScopes() ?: emptyList())
    }

    fun listTypeAliasResolutionInThisScope(): Map<String, DataType> {
        return _typeAliasResolution ?: emptyMap()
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
        logD { "Merge from other SymbolTable" }
        other._propertyValues?.forEach {
            putRuntimePropertyHolder(it.key, it.value)
        }
        other.functionDeclarations?.forEach {
            declareFunction(position, it.key, it.value)
        }
        other._classDeclarations?.forEach {
            declareClass(position, it.value)
        }
        other._typeAlias
            ?.filterKeys { !it.endsWith('?') }
            ?.forEach {
                if (_typeAlias?.containsKey(it.key) != true) {
                    declareTypeAlias(position, it.key, it.value.toTypeNode())
                }
            }
        other._typeAliasResolution
            ?.filterKeys { !it.endsWith('?') }
            ?.forEach {
                if (_typeAliasResolution?.containsKey(it.key) != true) {
                    declareTypeAliasResolution(position, it.key, it.value)
                }
            }
        other.extensionFunctionDeclarations?.forEach {
            declareExtensionFunction(position, it.key, it.value.second)
        }
    }

    fun mergeDeclarationsFrom(
        position: SourcePosition,
        other: SymbolTable,
        typeAliasResolution: Map<String, TypeNode>,
        hiddenPropertyNames: Set<String> = emptySet(),
        hiddenFunctionTransformedNames: Set<String> = emptySet(),
    ) {
        logD { "Merge declarations from other SymbolTable" }
        other._typeAlias
            ?.filterKeys { !it.endsWith('?') }
            ?.forEach {
                // TODO handle conflicts with existing scope, e.g. generic functions
                declareTypeAlias(position, it.key, it.value.toTypeNode())
                typeAliasResolution[it.key]?.let { resolution ->
                    declareTypeAliasResolution(position, it.key, resolution)
                }
            }
        other._propertyDeclarations?.forEach {
            if (it.key !in hiddenPropertyNames) {
                declareProperty(position, it.key, it.value.type.toTypeNode(), it.value.isMutable)
            }
        }
        other.extensionFunctionDeclarations?.forEach {
            declareExtensionFunction(position, it.key, it.value.second)
        }
        other.extensionProperties?.forEach {
            declareExtensionProperty(position, it.key, it.value)
        }
        other.functionDeclarations?.forEach {
            if (it.value.transformedRefName !in hiddenFunctionTransformedNames) {
                declareFunction(position, it.key, it.value)
            }
        }
        other._classDeclarations?.forEach {
            declareClass(position, it.value)
        }
        other._propertyOwners?.forEach {
            val origName = other._transformedSymbols?.get(IdentifierClassifier.Property to it.key)
            if (origName == null || origName !in hiddenPropertyNames) {
                declarePropertyOwner(it.key, it.value.ownerRefName, it.value.extensionPropertyRef)
            }
        }
        other._functionOwners?.forEach {
            val fn = other.functionDeclarations?.get(it.key)
            if (fn == null || fn.transformedRefName !in hiddenFunctionTransformedNames) {
                ensureFunctionOwners()[it.key] = it.value
            }
        }
        other._transformedSymbols?.forEach {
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
        logD {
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
                "functionDeclarations = ${functionDeclarations ?: emptyMap()}\n" +
                "propertyDeclarations = ${_propertyDeclarations ?: emptyMap()}\n" +
                "propertyValues = ${_propertyValues ?: emptyMap()}"
    }
}
