package com.sunnychung.lib.multiplatform.kotlite.model

/**
 * ExecutionEnvironment is stateful. Need to pass the same ExecutionEnvironment instance into both
 * SemanticAnalyzer and Interpreter.
 *
 * An application that runs many programs registers its library once, in one environment, and gives each program an
 * environment of its own with [forProgram]: that shares the library rather than registering it again, and keeps what
 * analysing the program records, so programs never see each other's declarations.
 */
class ExecutionEnvironment private constructor(
    private val functionRegistrationFilter: (CustomFunctionDefinition) -> Boolean,
    private val extensionPropertyRegistrationFilter: (ExtensionProperty) -> Boolean,
    private val globalPropertyRegistrationFilter: (GlobalProperty) -> Boolean,
    private val classRegistrationFilter: (String) -> Boolean,
    val limits: ExecutionLimits,
    library: ExecutionEnvironment?,
) {
    constructor(
        functionRegistrationFilter: (CustomFunctionDefinition) -> Boolean = { true },
        extensionPropertyRegistrationFilter: (ExtensionProperty) -> Boolean = { true },
        globalPropertyRegistrationFilter: (GlobalProperty) -> Boolean = { true },
        classRegistrationFilter: (String) -> Boolean = { true },
        limits: ExecutionLimits = ExecutionLimits.NONE,
    ) : this(functionRegistrationFilter, extensionPropertyRegistrationFilter, globalPropertyRegistrationFilter, classRegistrationFilter, limits, null)

    private val builtinFunctions: MutableList<CustomFunctionDeclarationNode> = library?.builtinFunctions?.toMutableList() ?: mutableListOf()
    private val extensionProperties: MutableList<ExtensionProperty> = library?.extensionProperties?.toMutableList() ?: mutableListOf()
    private val globalProperties: MutableList<GlobalProperty> = library?.globalProperties?.toMutableList() ?: mutableListOf()
    private val providedClasses: MutableList<ProvidedClassDefinition> = library?.providedClasses?.toMutableList() ?: mutableListOf()
    private val initiallyProvidedClasses: MutableList<ProvidedClassDefinition> = library?.initiallyProvidedClasses?.toMutableList() ?: mutableListOf()

    /** Global properties of one program, named after everything the library registers so they never renumber it. */
    private val programGlobalProperties: MutableList<GlobalProperty> = mutableListOf()

    private val generatedMapping: MutableMap<MappingKey, AnalyzedMapping> = mutableMapOf()
    private val specialFunctionLookupCache: MutableMap<MappingKey, FunctionDeclarationNode> = mutableMapOf()

    init {
        if (library == null) registerBaseLibrary()
    }

    /**
     * An environment for one program: the limits, classes, functions and properties registered here, shared rather
     * than registered again, and [globalProperties] of the program's own. What analysing the program records (the
     * mappings of the classes it declares) is kept in the new environment only.
     */
    fun forProgram(globalProperties: List<GlobalProperty> = emptyList()): ExecutionEnvironment =
        ExecutionEnvironment(
            functionRegistrationFilter,
            extensionPropertyRegistrationFilter,
            globalPropertyRegistrationFilter,
            classRegistrationFilter,
            limits,
            library = this,
        ).also { program -> program.programGlobalProperties += globalProperties.filter(globalPropertyRegistrationFilter) }

    internal fun getProgramGlobalProperties(): List<GlobalProperty> = programGlobalProperties.toList()

    private fun registerBaseLibrary() {
        registerInitClass(AnyClass.clazz)
        registerInitClass(ComparableInterface.interfaze)

        registerClass(PairClass.clazz)
        PairClass.properties.forEach {
            registerExtensionProperty(it)
        }

        registerClass(KPropertyClass.clazz)
        KPropertyClass.properties.forEach {
            registerExtensionProperty(it)
        }

        registerInitClass(ThrowableValue.clazz)
        ThrowableValue.properties.forEach {
            registerExtensionProperty(it)
        }
        ThrowableValue.functions.forEach {
            registerFunction(it)
        }
        registerClass(ExceptionValue.clazz)
        registerClass(NullPointerExceptionValue.clazz)
        registerClass(TypeCastExceptionValue.clazz)

        registerClass(IteratorClass.clazz)
        IteratorClass.functions.forEach {
            registerFunction(it)
        }

        registerClass(IterableInterface.clazz)
        IterableInterface.functions.forEach {
            registerFunction(it)
        }

        registerClass(PrimitiveIteratorClass.clazz)
        PrimitiveIteratorClass.functions.forEach {
            registerFunction(it)
        }

        registerClass(PrimitiveIterableInterface.clazz)
        PrimitiveIterableInterface.functions.forEach {
            registerFunction(it)
        }
        
        registerClass(CollectionInterface.collectionClazz)
        registerClass(ListClass.clazz)
    }

    fun registerFunction(function: CustomFunctionDefinition) {
        if (functionRegistrationFilter(function)) {
            builtinFunctions += function.let {
                CustomFunctionDeclarationNode(it)
            }
        }
    }

    fun registerExtensionProperty(property: ExtensionProperty) {
        if (extensionPropertyRegistrationFilter(property)) {
            extensionProperties += property
        }
    }

    fun registerGlobalProperty(property: GlobalProperty) {
        if (globalPropertyRegistrationFilter(property)) {
            globalProperties += property
        }
    }

    fun registerClass(clazz: ProvidedClassDefinition) {
        if (classRegistrationFilter(clazz.fullQualifiedName)) {
            providedClasses += clazz
        }
    }

    fun registerInitClass(clazz: ProvidedClassDefinition) {
        if (classRegistrationFilter(clazz.fullQualifiedName)) {
            initiallyProvidedClasses += clazz
        }
    }

    fun getBuiltinFunctions(topmostSymbolTable: SymbolTable): List<CustomFunctionDeclarationNode> {
        return builtinFunctions.toList()
    }

    fun getExtensionProperties(topmostSymbolTable: SymbolTable): List<ExtensionProperty> {
        return extensionProperties.toList()
    }

    fun getGlobalProperties(topmostSymbolTable: SymbolTable): List<GlobalProperty> {
        return globalProperties.toList()
    }

    fun getBuiltinClasses(topmostSymbolTable: SymbolTable): List<ClassDefinition> {
        return initiallyProvidedClasses.filter { classRegistrationFilter(it.fullQualifiedName) }
            .flatMap {
                listOf(
                    it.copyClassDefinition(),
                    it.copyNullableClassDefinition(),
                    it.copyCompanionClassDefinition(),
                )
            } +
                listOf("Int", "Double", "Long", "Boolean", "String", "Char", "Byte", "Unit", "Nothing", "Function", "Class").flatMap { className ->
                    if (!classRegistrationFilter(className)) return@flatMap emptyList()
                    fun createTypeParameters(typeName: String): List<TypeParameterNode> {
                        return when (typeName) {
                            "Class" -> listOf(
                                TypeParameterNode(
                                    SourcePosition.BUILTIN,
                                    "T",
                                    TypeNode(SourcePosition.NONE, "Any", null, false)
                                )
                            )

                            else -> emptyList()
                        }
                    }

                    val interfaces = when (className) {
                        in setOf("Int", "Double", "Long", "Boolean", "String", "Char") -> {
                            listOf(
                                TypeNode(
                                    position = SourcePosition.BUILTIN,
                                    name = "Comparable",
                                    arguments = listOf(
                                        TypeNode(
                                            position = SourcePosition.BUILTIN,
                                            name = className,
                                            arguments = null,
                                            isNullable = false,
                                        )
                                    ),
                                    isNullable = false,
                                ) to ComparableInterface.memberFunctions.map {
                                    CustomFunctionDeclarationNode(
                                        it.copy(
                                            modifiers = setOf(
                                                // Intentionally drop "operator" modifier to lessen performance penalty.
                                                // Otherwise, it won't pass LoopTest.
                                                // FunctionModifier.operator,
                                                FunctionModifier.open,
                                                FunctionModifier.override,
                                            ),
                                            parameterTypes = listOf(
                                                CustomFunctionParameter(name = "other", type = className)
                                            ),
                                        )
                                    )
                                }
                            )
                        }

                        else -> emptyList()
                    }
                    listOf(
                        ClassDefinition(
                            currentScope = topmostSymbolTable,
                            name = className,
                            modifiers = emptySet(),
                            typeParameters = createTypeParameters(className),
                            isInstanceCreationAllowed = false,
                            orderedInitializersAndPropertyDeclarations = emptyList(),
                            declarations = emptyList(),
                            rawMemberProperties = emptyList(),
                            memberFunctions = interfaces.flatMap { it.second },
                            superInterfaceTypes = interfaces.map { it.first },
                            primaryConstructor = null,
                        ),
                        ClassDefinition(
                            currentScope = topmostSymbolTable,
                            name = "$className?",
                            modifiers = emptySet(),
                            typeParameters = createTypeParameters(className),
                            isInstanceCreationAllowed = false,
                            orderedInitializersAndPropertyDeclarations = emptyList(),
                            declarations = emptyList(),
                            rawMemberProperties = emptyList(),
                            memberFunctions = emptyList(),
                            primaryConstructor = null,
                        ),
                        ClassDefinition(
                            currentScope = topmostSymbolTable,
                            name = "$className.Companion",
                            modifiers = emptySet(),
                            typeParameters = createTypeParameters(className),
                            isInstanceCreationAllowed = false,
                            orderedInitializersAndPropertyDeclarations = emptyList(),
                            declarations = emptyList(),
                            rawMemberProperties = emptyList(),
                            memberFunctions = emptyList(),
                            primaryConstructor = null,
                        ),
                    )
                } +
                providedClasses.filter { classRegistrationFilter(it.fullQualifiedName) }
                    .flatMap {
                        listOf(
                            it.copyClassDefinition(),
                            it.copyNullableClassDefinition(),
                            it.copyCompanionClassDefinition(),
                        )
                    }
    }

    internal fun registerGeneratedMapping(type: SymbolType, receiverType: String?, parentName: String? = null, name: String, transformedName: String) {
        val key = MappingKey(type = type, receiverType = receiverType, parentName = parentName, name = name)
        generatedMapping[key] = AnalyzedMapping(key = key, transformedName = transformedName)
    }

    internal fun findGeneratedMapping(type: SymbolType, receiverType: String?, parentName: String? = null, name: String): AnalyzedMapping {
        val key = MappingKey(type = type, receiverType = receiverType, name = name, parentName = parentName)
        return generatedMapping[key]
            ?: throw RuntimeException("$type ${receiverType?.let { "$it." }}${parentName?.let { "$it." }}$name is not analyzed")
    }

    internal fun registerSpecialFunction(type: SymbolType, receiverType: String?, parentName: String? = null, name: String, function: FunctionDeclarationNode) {
        val key = MappingKey(type = type, receiverType = receiverType, parentName = parentName, name = name)
        specialFunctionLookupCache[key] = function
    }

    internal fun findNullableSpecialFunction(type: SymbolType, receiverType: String?, parentName: String? = null, name: String): FunctionDeclarationNode? {
        val key = MappingKey(type = type, receiverType = receiverType, name = name, parentName = parentName)
        return specialFunctionLookupCache[key]
    }

    internal fun findSpecialFunction(type: SymbolType, receiverType: String?, parentName: String? = null, name: String): FunctionDeclarationNode {
        return findNullableSpecialFunction(
            type = type,
            receiverType = receiverType,
            parentName = parentName,
            name = name
        )
            ?: throw RuntimeException("Function cache of $type ${receiverType?.let { "$it." }}${parentName?.let { "$it." }}$name is not found")
    }


    fun install(module: LibraryModule) {
        module.classes.forEach {
            registerClass(it)
        }
        module.properties.forEach {
            registerExtensionProperty(it)
        }
        module.globalProperties.forEach {
            registerGlobalProperty(it)
        }
        module.functions.forEach {
            registerFunction(it)
        }
    }

    internal data class MappingKey(val type: SymbolType, val receiverType: String?, val parentName: String? = null, val name: String)
    internal data class AnalyzedMapping(val key: MappingKey, val transformedName: String)

    internal enum class SymbolType {
        Function, ExtensionFunction, Property, ExtensionProperty, ValueParameter
    }
}
