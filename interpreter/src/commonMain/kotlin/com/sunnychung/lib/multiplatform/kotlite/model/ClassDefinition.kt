package com.sunnychung.lib.multiplatform.kotlite.model

import com.sunnychung.lib.multiplatform.kotlite.Interpreter
import com.sunnychung.lib.multiplatform.kotlite.SemanticAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.error.SemanticException
import com.sunnychung.lib.multiplatform.kotlite.extension.emptyToNull
import com.sunnychung.lib.multiplatform.kotlite.extension.mergeIfNotExists
import com.sunnychung.lib.multiplatform.kotlite.util.ClassMemberResolver

/**
 * This class is stateful and may not survive after Semantic Analyzer.
 */
open class ClassDefinition(
    /**
     * For storing parsed declarations
     */
    internal val currentScope: SymbolTable?,

    val name: String,
    val fullQualifiedName: String = name, // TODO

    val isInterface: Boolean = false,

    /**
     * If it is an object class, no new instance can be created
     */
    val isInstanceCreationAllowed: Boolean,
    val modifiers: Set<ClassModifier>,

    val typeParameters: List<TypeParameterNode>,

    /**
     * Only contains ClassInstanceInitializerNode and PropertyDeclarationNode
     */
    val orderedInitializersAndPropertyDeclarations: List<ASTNode>,

    val declarations: List<ASTNode>,

    rawMemberProperties: List<PropertyDeclarationNode>,
    private val memberFunctions: List<FunctionDeclarationNode>,

    val primaryConstructor: ClassPrimaryConstructorNode?,
    val superInterfaceTypes: List<TypeNode> = emptyList(),
    superClassInvocation: FunctionCallNode? = null,
    var superClass: ClassDefinition? = null,
    var superInterfaces: List<ClassDefinition> = emptyList(),
    val visibility: VisibilityModifier = VisibilityModifier.PUBLIC,
    val declaringModuleId: String? = null,
    val declaringFile: String? = null,
    val isSealed: Boolean = false,
    val isObject: Boolean = false,
    val isCompanionObject: Boolean = false,
    val isValue: Boolean = false,
    val isFunInterface: Boolean = false,
) {
    var companionObject: ClassDefinition? = null
    var companionObjectName: String = "Companion"
    var enclosingClassFqn: String? = null
    val directSealedSubtypes: MutableList<ClassDefinition> = mutableListOf()
    var enumEntryNames: List<String> = emptyList()
    var samMethod: FunctionDeclarationNode? = null
    val secondaryConstructors: MutableList<SecondaryConstructorNode> = mutableListOf()
    var delegatedSuperTypeNode: TypeNode? = null
    private val declaredSuperClassInvocation = superClassInvocation
    var superClassInvocation: FunctionCallNode? = null

    private fun initSuperClass(symbolTable: SymbolTable, semanticAnalyzer: SemanticAnalyzer?) {
        if (
            superClass == null
            && declaredSuperClassInvocation == null
            && !isInterface
            && fullQualifiedName != "Any"
            && !fullQualifiedName.endsWith("?")
        ) {
//            superClass = (symbolTable.findClass("Any") ?: throw RuntimeException("Class `Any` not found")).first
            this.superClassInvocation = FunctionCallNode(
                function = TypeNode(
                    position = SourcePosition.BUILTIN,
                    name = "Any",
                    arguments = null,
                    isNullable = false,
                ),
                arguments = emptyList(),
                declaredTypeArguments = emptyList(),
                position = SourcePosition.BUILTIN,
                isSuperclassConstruction = true,
                callableType = CallableType.Constructor,
                functionRefName = "Any",
                returnType = TypeNode( // TypeNode cannot be reused
                    position = SourcePosition.BUILTIN,
                    name = "Any",
                    arguments = null,
                    isNullable = false,
                ),
            ).also {
                with (semanticAnalyzer ?: return@also) {
                    it.visit(isSuperClassInvocation = true)
                }
            }
            index = findIndex() + 1 // a super class is added, so tree index increases by 1
        } else if (this.superClassInvocation == null) {
            this.superClassInvocation = declaredSuperClassInvocation
        }
    }

    var enumValues: Map<String, ClassInstance> = emptyMap()

    internal var isInInterpreter = false
    internal var interpreter: Interpreter? = null
    internal var cachedNonNullableType: ObjectType? = null
    internal var cachedNullableType: ObjectType? = null
    private var _hasTypeParamsInHierarchy: Byte = -1 // -1 = unknown, 0 = false, 1 = true

    internal fun hasTypeParametersInHierarchy(): Boolean {
        val cached = _hasTypeParamsInHierarchy.toInt()
        if (isInInterpreter && cached >= 0) return cached == 1
        val res = computeHasTypeParametersInHierarchy()
        if (isInInterpreter) {
            _hasTypeParamsInHierarchy = if (res) 1 else 0
        }
        return res
    }

    private fun computeHasTypeParametersInHierarchy(): Boolean {
        if (typeParameters.isNotEmpty()) return true
        if (superClass?.computeHasTypeParametersInHierarchy() == true) return true
        for (i in superInterfaces.indices) {
            if (superInterfaces[i].computeHasTypeParametersInHierarchy()) return true
        }
        return false
    }

    internal var memberFunctionsForInterpreter: Map<String, FunctionDeclarationNode>? = null
    internal var memberFunctionsForSA: Map<String, FunctionDeclarationNode>? = null
    val memberFunctionsMap: Map<String, FunctionDeclarationNode>
        get() = if (isInInterpreter) {
            memberFunctionsForInterpreter ?: throw RuntimeException("memberFunctionsForInterpreter not initialized for type $fullQualifiedName")
        } else {
            memberFunctionsForSA ?: throw RuntimeException("memberFunctionsForSA not initialized for type $fullQualifiedName")
        }

    protected val specialFunctions = mutableMapOf<SpecialFunction.Name, SpecialFunction>()

    // only used if the class extends `Comparable<*>`
    var compareToFunctionNode: FunctionDeclarationNode? = null
    var compareToExec: ((subject: RuntimeValue, other: RuntimeValue) -> Int)? = null

    fun getSpecialFunction(name: SpecialFunction.Name): SpecialFunction? {
        return specialFunctions[name]
    }

    fun validateSuperClassesAndInterfaces() {
        if (isInterface) {
            if (superClass != null || superClassInvocation != null) {
                throw SemanticException(SourcePosition.NONE, "Interface cannot extend from a class")
            }
        }

        if (superClass != null && superClassInvocation == null && declarations.none { it is SecondaryConstructorNode }) {
            throw SemanticException(SourcePosition.NONE, "superClassInvocation for class `$fullQualifiedName` must be provided if there is a super class")
        } else if (superClass == null && superClassInvocation != null) {
            throw SemanticException(SourcePosition.NONE, "superClass must be provided if there is a super class invocation")
        } else if (superClass != null && superClassInvocation != null) {
            val superTypeNode = superClassInvocation!!.function as TypeNode
            val superLookupName = superTypeNode.transformedRefName ?: superTypeNode.name
            if (superClass!!.fullQualifiedName != superLookupName && superClass!!.name != superTypeNode.name) {
                throw SemanticException(SourcePosition.NONE, "superClass and superClassInvocation do not match -- ${superClass!!.fullQualifiedName} VS $superLookupName")
            }
        }

        superInterfaces.forEach { def ->
            superInterfaceTypes.singleOrNull { it.name in setOf(def.name, def.fullQualifiedName) || it.transformedRefName == def.fullQualifiedName }
                ?: throw SemanticException(SourcePosition.NONE, "Missing or repeated superInterfaceTypes on the super interface type ${def.fullQualifiedName}")
        }

        superInterfaceTypes.forEach { type ->
            val lookupName = type.transformedRefName ?: type.name
            superInterfaces.singleOrNull { it.fullQualifiedName == lookupName || it.name == type.name }
                ?: throw SemanticException(SourcePosition.NONE, "Missing or repeated superInterfaces on the super interface type ${type.name}")
        }

        if (superClass != null && superClass!!.isInterface) {
            throw SemanticException(SourcePosition.NONE, "superClass ${superClass!!.fullQualifiedName} is not a class but an interface")
        }

        superInterfaces.forEach { def ->
            if (!def.isInterface) {
                throw SemanticException(SourcePosition.NONE, "superInterfaces ${def.fullQualifiedName} is not an interface but a class")
            }
        }
    }

    // key = original name
    // does not include properties with custom accessors
    private val memberProperties: Map<String, PropertyType> = mutableMapOf()
    // key = original name
    private val memberPropertyTypes: Map<String, PropertyType> = mutableMapOf()
    // key = original name
    private val memberPropertyCustomAccessors: Map<String, PropertyAccessorsNode> = mutableMapOf()
    private val memberPropertyBackingFields: MutableMap<String, Pair<PropertyType, String>> = mutableMapOf()
    private val memberPropertyDeclarations: MutableMap<String, PropertyDeclarationNode> = mutableMapOf()
    private val abstractMemberPropertyNames: MutableSet<String> = mutableSetOf()
    private val lateinitPropertyNames: MutableSet<String> = mutableSetOf()
    private val memberTransformedNameToPropertyName: Map<String, String> = mutableMapOf()
    private val memberPropertyNameToTransformedName: Map<String, String> = mutableMapOf()
    private val memberPropertyVisibilities: MutableMap<String, VisibilityModifier> = mutableMapOf()

    private fun findIndex(): Int {
        if (superClass == null) return 0
        return superClass!!.findIndex() + 1
    }

    var index = findIndex()
        private set

    val isRealClass: Boolean
        get() = !isInterface
                && fullQualifiedName !in setOf("Function", "Function?")
                && !fullQualifiedName.endsWith("?")
                && !fullQualifiedName.endsWith(".Companion")

    init {
        rawMemberProperties.forEach { addProperty(currentScope, it) }
    }

    fun copyAsEmptyClass() = ClassDefinition(
        currentScope = currentScope,
        name = name,
        fullQualifiedName = fullQualifiedName,
        isInterface = isInterface,
        modifiers = modifiers,
        typeParameters = typeParameters,
        isInstanceCreationAllowed = isInstanceCreationAllowed,
        primaryConstructor = primaryConstructor,
        rawMemberProperties = emptyList(),
        memberFunctions = emptyList(),
        orderedInitializersAndPropertyDeclarations = emptyList(),
        declarations = emptyList(),
        superClassInvocation = superClassInvocation,
        superClass = superClass,
        superInterfaceTypes = superInterfaceTypes,
        superInterfaces = superInterfaces,
        visibility = visibility,
        declaringModuleId = declaringModuleId,
        declaringFile = declaringFile,
        isSealed = isSealed,
        isObject = isObject,
        isCompanionObject = isCompanionObject,
    ).also {
        it.memberFunctionsForSA = emptyMap()
        it.superClassInvocation = it.declaredSuperClassInvocation
        it.companionObject = companionObject
        it.companionObjectName = companionObjectName
        it.enclosingClassFqn = enclosingClassFqn
        it.delegatedSuperTypeNode = delegatedSuperTypeNode
    }

    /**
     * Calls to this function should be after the class is registered to `currentScope`
     */
    fun attachToSemanticAnalyzer(sa: SemanticAnalyzer, isReady: Boolean = true) {
        initSuperClass(sa.currentScope, sa)

        superClassInvocation?.function?.let { it as? TypeNode }?.let { it.transformedRefName ?: it.name }
            ?.also {
                superClass = sa.currentScope.findClass(it)?.first
                    ?: throw SemanticException(SourcePosition.NONE, "Cannot find class $it")
            }

        superInterfaces = superInterfaceTypes.map { sa.currentScope.findClass(it.transformedRefName ?: it.name)?.first ?: throw SemanticException(SourcePosition.NONE, "Cannot find interface $it") }

        validateSuperClassesAndInterfaces()

        val classMemberResolver = ClassMemberResolver.create(sa.currentScope, copyAsEmptyClass(), null)
        memberFunctionsForSA = memberFunctions.onEach { thisFunc ->
            with (sa) {
                // TODO these are duplicating with ClassSemanticAnalyzer and SemanticAnalyzer. Refactor these
                val superClassFunctions = classMemberResolver?.findMemberFunctionsAndExactTypesByDeclaredName(thisFunc.name) ?: emptyMap()
                var hasOverridden = false
                val identicalSuperClassFunctions = superClassFunctions.filter {
                    it.value.resolvedValueParameterTypes.size == thisFunc.valueParameters.size
                        && it.value.resolvedValueParameterTypes.withIndex().all {
                            it.value.type == thisFunc.valueParameters[it.index].type
                        }
                }.values
                identicalSuperClassFunctions.forEach { superFunc ->
                    if (FunctionModifier.open !in superFunc.function.modifiers) {
                        throw SemanticException(thisFunc.position, "A function cannot override another function not marked as `open`")
                    }
                    superFunc.function.transformedRefName?.let {
                        thisFunc.transformedRefName = it // reuse parent's transformedRefName to have less trouble in implementation
                    }
                }
                hasOverridden = identicalSuperClassFunctions.isNotEmpty()
                if (hasOverridden && FunctionModifier.override !in thisFunc.modifiers) {
                    throw SemanticException(thisFunc.position, "A function cannot override anything without the modifier `override`")
                }
                if (!hasOverridden && FunctionModifier.override in thisFunc.modifiers) {
                    throw SemanticException(thisFunc.position, "Function `${thisFunc.name}` of type `$fullQualifiedName` overrides nothing")
                }
                // --- end duplication

                if (thisFunc.transformedRefName == null) {
                    thisFunc.transformedRefName = thisFunc.toSignature(currentScope)
                }
                sa.executionEnvironment.registerGeneratedMapping(
                    type = ExecutionEnvironment.SymbolType.Function,
                    receiverType = fullQualifiedName,
                    name = thisFunc.name,
                    transformedName = thisFunc.transformedRefName!!,
                )

                thisFunc.valueParameters.forEach { p ->
                    if (p.transformedRefName == null) {
                        p.generateTransformedName()
                        executionEnvironment.registerGeneratedMapping(
                            type = ExecutionEnvironment.SymbolType.ValueParameter,
                            receiverType = fullQualifiedName,
                            parentName = thisFunc.name,
                            name = p.name,
                            transformedName = p.transformedRefName!!,
                        )
                    }
                }
            }
        }.associateBy { it.toSignature(sa.currentScope) }

        val symbolTable = sa.currentScope
        if (isReady && !isInterface && classMemberResolver?.containsSuperType("Comparable") == true) {
            val reference = classMemberResolver.genericResolutionsByTypeName["Comparable"]!!
            var callables = sa.currentScope.findMatchingCallables(
                currentSymbolTable = sa.currentScope,
                originalName = "compareTo",
                receiverType = symbolTable.assertToDataType(
                    TypeNode(
                        position = SourcePosition.NONE,
                        name = fullQualifiedName,
                        arguments = typeParameters.map {
                            TypeNode(SourcePosition.NONE, it.name, null, false)
                        }.emptyToNull(),
                        isNullable = false
                    )
                ),
                arguments = listOf(FunctionCallArgumentInfo(null, symbolTable.assertToDataType(reference.values.first()))),
                modifierFilter = SearchFunctionModifier.OperatorFunctionOnly, // prefer operator (extension) functions over normal member functions
            )
            if (callables.isEmpty()) {
                callables = sa.currentScope.findMatchingCallables(
                    currentSymbolTable = sa.currentScope,
                    originalName = "compareTo",
                    receiverType = symbolTable.assertToDataType(
                        TypeNode(
                            position = SourcePosition.NONE,
                            name = fullQualifiedName,
                            arguments = typeParameters.map {
                                TypeNode(SourcePosition.NONE, it.name, null, false)
                            }.emptyToNull(),
                            isNullable = false
                        )
                    ),
                    arguments = listOf(FunctionCallArgumentInfo(null, symbolTable.assertToDataType(reference.values.first()))),
                    modifierFilter = SearchFunctionModifier.NoRestriction,
                )
            }
            if (callables.isEmpty()) {
                throw SemanticException(SourcePosition.NONE, "`compareTo` function not found for type `$fullQualifiedName`")
            } else if (callables.size > 1) {
                throw SemanticException(SourcePosition.NONE, "Ambiguous `compareTo` functions for type `$fullQualifiedName`")
            }
            compareToFunctionNode = callables.single().definition as FunctionDeclarationNode
            sa.executionEnvironment.registerSpecialFunction(
                type = ExecutionEnvironment.SymbolType.Function,
                receiverType = fullQualifiedName,
                name = "compareTo",
                function = compareToFunctionNode!!,
            )
        }

        if (isReady && isRealClass) {
            symbolTable.declareTempTypeAlias(typeParameters.map { it.name to it.typeUpperBoundOrAny() })
            SpecialFunction.Name.entries.forEach { specialFunction ->
                var callables: List<FindCallableResult> = emptyList()

                specialFunction.acceptableValueParameterTypes.forEach { valueParameters ->
                    if (callables.isEmpty()) {
                        callables = sa.currentScope.findMatchingCallables(
                            currentSymbolTable = sa.currentScope,
                            originalName = specialFunction.functionName,
                            receiverType = symbolTable.assertToDataType(
                                TypeNode(
                                    position = SourcePosition.NONE,
                                    name = fullQualifiedName,
                                    arguments = typeParameters.map {
                                        TypeNode(SourcePosition.NONE, it.name, null, false)
                                    }.emptyToNull(),
                                    isNullable = false
                                )
                            ),
                            arguments = valueParameters.map {
                                FunctionCallArgumentInfo(
                                    null,
                                    symbolTable.assertToDataType(it)
                                )
                            },
                            modifierFilter = SearchFunctionModifier.NoRestriction,
                        )
                            .filter { it.receiverType?.name != "Any" }
                    }
                    if (callables.size > 1) {
                        throw SemanticException(SourcePosition.NONE, "Ambiguous `${specialFunction.functionName}` functions")
                    }
                }
                if (callables.isNotEmpty()) {
                    val function = callables.single().definition as FunctionDeclarationNode
                    specialFunctions[specialFunction] = SpecialFunction(function)
                    sa.executionEnvironment.registerSpecialFunction(
                        type = ExecutionEnvironment.SymbolType.Function,
                        receiverType = fullQualifiedName,
                        name = specialFunction.functionName,
                        function = function,
                    )
                }
            }
            symbolTable.popTempTypeAlias()
        }
    }

    fun attachToInterpreter(interpreter: Interpreter) {
        isInInterpreter = true
        this.interpreter = interpreter

        initSuperClass(interpreter.symbolTable(), null)

        superClassInvocation?.function?.let { it as? TypeNode }?.let { it.transformedRefName ?: it.name }
            ?.also { superClass = interpreter.symbolTable().findClass(it)?.first ?: throw SemanticException(SourcePosition.NONE, "Cannot find class $it") }

        superInterfaces = superInterfaceTypes.map { interpreter.symbolTable().findClass(it.transformedRefName ?: it.name)?.first ?: throw SemanticException(SourcePosition.NONE, "Cannot find interface $it") }

        memberFunctionsForInterpreter = memberFunctions.onEach {
            with(interpreter) {
                it.valueParameters.forEach { p ->
                    if (p.transformedRefName == null) {
                        p.transformedRefName = executionEnvironment.findGeneratedMapping(
                            type = ExecutionEnvironment.SymbolType.ValueParameter,
                            receiverType = fullQualifiedName,
                            parentName = it.name,
                            name = p.name,
                        ).transformedName
                    }
                }
                if (it.transformedRefName == null) {
                    it.transformedRefName = executionEnvironment.findGeneratedMapping(
                        type = ExecutionEnvironment.SymbolType.Function,
                        receiverType = fullQualifiedName,
                        name = it.name,
                    ).transformedName
                }
            }
        }.associateBy { it.transformedRefName!! }

        val classMemberResolver = ClassMemberResolver.create(interpreter.symbolTable(), copyAsEmptyClass(), null)

        if (compareToFunctionNode == null && !isInterface && classMemberResolver?.containsSuperType("Comparable") == true) {
            compareToFunctionNode = interpreter.executionEnvironment.findSpecialFunction(
                type = ExecutionEnvironment.SymbolType.Function,
                receiverType = fullQualifiedName,
                name = "compareTo",
            )
        }

        compareToExec = { subject, other ->
            with(interpreter) {
                val function = compareToFunctionNode ?: throw RuntimeException("`compareTo` function not found for type ${subject.type().descriptiveName}")
                FunctionCallNode(
                    function = function,
                    arguments = listOf(
                        FunctionCallArgumentNode(
                            position = SourcePosition.NONE,
                            index = 0,
                            value = ValueNode(SourcePosition.NONE, other)
                        )
                    ),
                    declaredTypeArguments = emptyList(),
                    position = SourcePosition("", 1, 1)
                ).evalClassMemberAnyFunctionCall(subject, function)
                    .let { (it as IntValue).value }
            }
        }

        if (!isInterface && isRealClass) {
            SpecialFunction.Name.entries.forEach { specialFunction ->
                interpreter.executionEnvironment.findNullableSpecialFunction(
                    type = ExecutionEnvironment.SymbolType.Function,
                    receiverType = fullQualifiedName,
                    name = specialFunction.functionName,
                )?.let { func ->
                    specialFunctions[specialFunction] = SpecialFunction(func)
                }
            }
        }
    }

    fun isInstanceCreationByUserAllowed() = isInstanceCreationAllowed && ClassModifier.abstract !in modifiers

    /**
     * Only for SemanticAnalyzer use during parsing class declarations.
     */
    internal fun addProperty(currentScope: SymbolTable?, it: PropertyDeclarationNode) {
        val type = (currentScope!!.typeNodeToPropertyType(
            it.type,
            it.isMutable
        ) ?: if (it.type.name in setOf(name, fullQualifiedName)) {
            val type = currentScope!!.resolveObjectType(this, this.typeParameters.map { TypeNode(it.position, it.name, null, false) }, it.type.isNullable, upToIndex = index - 1)
            PropertyType(type!!, it.isMutable)
        } else throw RuntimeException("Unknown type ${it.type.name}"))
        (memberPropertyTypes as MutableMap)[it.name] = type
        memberPropertyVisibilities[it.name] = it.visibility
        memberPropertyDeclarations[it.name] = it
        if (PropertyModifier.lateinit in it.modifiers) {
            lateinitPropertyNames += it.name
        }
        val isAbstractProp = PropertyModifier.abstract in it.modifiers ||
            it.isAbstractInterfaceProperty ||
            (isInterface && it.accessors == null)
        if (isAbstractProp) {
            abstractMemberPropertyNames += it.name
        }
        if (it.accessors == null) {
            (memberProperties as MutableMap)[it.name] = type
        } else {
            (memberPropertyCustomAccessors as MutableMap)[it.name] = it.accessors
            if (it.hasBackingField && it.backingFieldTransformedName != null) {
                memberPropertyBackingFields[it.name] = type to it.backingFieldTransformedName!!
            }
        }

        if (it.transformedRefName != null) {
            (memberTransformedNameToPropertyName as MutableMap)[it.transformedRefName!!] = it.name
            (memberPropertyNameToTransformedName as MutableMap)[it.name] = it.transformedRefName!!
        }
    }

    fun isAbstractProperty(declaredName: String): Boolean = declaredName in abstractMemberPropertyNames
    fun isLateinitProperty(declaredName: String): Boolean = declaredName in lateinitPropertyNames
    fun getDeclaredMemberPropertyDeclarations(): Map<String, PropertyDeclarationNode> = memberPropertyDeclarations
    fun getDeclaredMemberPropertyTypes(): Map<String, PropertyType> = memberPropertyTypes
    fun findMemberPropertyType(declaredName: String): PropertyType? = getAllMemberProperties()[declaredName]

    fun findMemberPropertyBackingField(declaredName: String, inThisClassOnly: Boolean = false): Pair<PropertyType, String>? =
        memberPropertyBackingFields[declaredName]
            ?: Unit.takeIf { !inThisClassOnly }?.let { superClass?.findMemberPropertyBackingField(declaredName, inThisClassOnly) }

    fun getAllSuperInterfaces(): List<ClassDefinition> {
        val result = mutableListOf<ClassDefinition>()
        val visited = mutableSetOf<String>()
        fun collect(cls: ClassDefinition) {
            cls.superClass?.let { collect(it) }
            cls.superInterfaces.forEach { iface ->
                if (visited.add(iface.fullQualifiedName)) {
                    result += iface
                    collect(iface)
                }
            }
        }
        collect(this)
        return result
    }

    /** Concrete custom accessors inherited from superInterfaces and not overridden in this class or superClass chain. */
    fun getInheritedInterfaceCustomAccessors(): Map<String, PropertyAccessorsNode> {
        val ownAndSuperClassProps = mutableSetOf<String>()
        var c: ClassDefinition? = this
        while (c != null) {
            ownAndSuperClassProps += c.memberPropertyTypes.keys
            c = c.superClass
        }
        val candidatesByProp = linkedMapOf<String, MutableList<Pair<ClassDefinition, PropertyAccessorsNode>>>()
        for (iface in getAllSuperInterfaces()) {
            for ((propName, accessor) in iface.memberPropertyCustomAccessors) {
                if (propName !in ownAndSuperClassProps && !iface.isAbstractProperty(propName)) {
                    candidatesByProp.getOrPut(propName) { mutableListOf() } += iface to accessor
                }
            }
        }
        val result = linkedMapOf<String, PropertyAccessorsNode>()
        for ((propName, candidates) in candidatesByProp) {
            val best = candidates.firstOrNull { (iface, _) ->
                candidates.none { (other, _) -> other.fullQualifiedName != iface.fullQualifiedName && other.isSubclassOf(iface) }
            } ?: candidates.first()
            result[propName] = best.second
        }
        return result
    }

    fun findInterfaceMemberPropertyDeclaredName(transformedName: String): String? {
        for (iface in getAllSuperInterfaces()) {
            iface.memberTransformedNameToPropertyName[transformedName]?.let { return it }
        }
        return null
    }


    /**
     * Key: Original declared name
     */
    fun getAllMemberPropertiesExcludingCustomAccessors(): Map<String, PropertyType> {
        var result = memberProperties
        if (superClass != null) {
            result = result mergeIfNotExists superClass!!.getAllMemberPropertiesExcludingCustomAccessors()
        }
        superInterfaces.forEach {
            result = result mergeIfNotExists it.getAllMemberPropertiesExcludingCustomAccessors()
        }
        return result
    }

    /**
     * Key: Original declared name
     */
    fun getAllMemberProperties(): Map<String, PropertyType> {
        var result = memberPropertyTypes
        if (superClass != null) {
            result = result mergeIfNotExists superClass!!.getAllMemberProperties()
        }
        superInterfaces.forEach {
            result = result mergeIfNotExists it.getAllMemberProperties()
        }
        return result
    }

    fun getDeclaredPropertiesInThisClass() = memberProperties
    fun getDeclaredPropertyAccessorsInThisClass() = memberPropertyCustomAccessors

    fun findMemberPropertyWithIndex(declaredName: String, inThisClassOnly: Boolean = false) : Pair<PropertyType, Int>? =
        memberPropertyTypes[declaredName]?.let { it to index } ?:
            Unit.takeIf { !inThisClassOnly }?.let {
                superClass?.findMemberPropertyWithIndex(declaredName, inThisClassOnly)
                    ?: superInterfaces.firstNotNullOfOrNull { it.findMemberPropertyWithIndex(declaredName, inThisClassOnly) }
            }

    fun findMemberProperty(declaredName: String, inThisClassOnly: Boolean = false) =
        findMemberPropertyWithIndex(declaredName, inThisClassOnly)?.first

    private fun findConcreteNonAccessorInClassChain(declaredName: String): Pair<PropertyType, String>? {
        if (declaredName in memberProperties && !isAbstractProperty(declaredName)) {
            return memberProperties[declaredName]!! to fullQualifiedName
        }
        if (declaredName in memberPropertyCustomAccessors) return null
        return superClass?.findConcreteNonAccessorInClassChain(declaredName)
    }

    private fun findBestInterfaceCustomAccessor(declaredName: String): Pair<PropertyAccessorsNode, ClassDefinition>? {
        val candidates = getAllSuperInterfaces().mapNotNull { iface ->
            iface.memberPropertyCustomAccessors[declaredName]?.takeIf { !iface.isAbstractProperty(declaredName) }?.let { it to iface }
        }
        if (candidates.isEmpty()) return null
        return candidates.firstOrNull { (_, iface) ->
            candidates.none { (_, other) -> other.fullQualifiedName != iface.fullQualifiedName && other.isSubclassOf(iface) }
        } ?: candidates.first()
    }

    fun findMemberPropertyWithoutAccessorWithIndex(declaredName: String, inThisClassOnly: Boolean = false): Pair<PropertyType, Int>? {
        memberProperties[declaredName]?.let { return it to index }
        if (declaredName in memberPropertyCustomAccessors) return null
        if (inThisClassOnly) return null
        superClass?.findConcreteNonAccessorInClassChain(declaredName)?.let {
            return superClass!!.findMemberPropertyWithoutAccessorWithIndex(declaredName, false)
        }
        if (findBestInterfaceCustomAccessor(declaredName) != null) return null
        return superClass?.findMemberPropertyWithoutAccessorWithIndex(declaredName, false)
            ?: superInterfaces.firstNotNullOfOrNull { it.findMemberPropertyWithoutAccessorWithIndex(declaredName, false) }
    }

    fun findMemberPropertyWithoutAccessorWithEnclosingTypeName(declaredName: String, inThisClassOnly: Boolean = false): Pair<PropertyType, String>? {
        memberProperties[declaredName]?.let { return it to fullQualifiedName }
        if (declaredName in memberPropertyCustomAccessors) return null
        if (inThisClassOnly) return null
        superClass?.findConcreteNonAccessorInClassChain(declaredName)?.let { return it }
        if (findBestInterfaceCustomAccessor(declaredName) != null) return null
        return superClass?.findMemberPropertyWithoutAccessorWithEnclosingTypeName(declaredName, false)
            ?: superInterfaces.firstNotNullOfOrNull { it.findMemberPropertyWithoutAccessorWithEnclosingTypeName(declaredName, false) }
    }

    fun findMemberPropertyWithoutAccessor(declaredName: String, inThisClassOnly: Boolean = false) =
        findMemberPropertyWithoutAccessorWithIndex(declaredName, inThisClassOnly)?.first

    fun findMemberPropertyCustomAccessorWithIndex(declaredName: String, inThisClassOnly: Boolean = false): Pair<PropertyAccessorsNode, Int>? {
        memberPropertyCustomAccessors[declaredName]?.let { return it to index }
        if (declaredName in memberProperties) return null
        if (inThisClassOnly) return null
        if (superClass?.findConcreteNonAccessorInClassChain(declaredName) != null) return null
        superClass?.findMemberPropertyCustomAccessorWithIndex(declaredName, false)?.let { return it }
        return findBestInterfaceCustomAccessor(declaredName)?.let { (acc, iface) -> acc to iface.index }
    }

    fun findMemberPropertyCustomAccessorWithEnclosingTypeName(declaredName: String, inThisClassOnly: Boolean = false): Pair<PropertyAccessorsNode, String>? {
        memberPropertyCustomAccessors[declaredName]?.let { return it to fullQualifiedName }
        if (declaredName in memberProperties) return null
        if (inThisClassOnly) return null
        if (superClass?.findConcreteNonAccessorInClassChain(declaredName) != null) return null
        superClass?.findMemberPropertyCustomAccessorWithEnclosingTypeName(declaredName, false)?.let { return it }
        return findBestInterfaceCustomAccessor(declaredName)?.let { (acc, iface) -> acc to iface.fullQualifiedName }
    }

    fun findMemberPropertyCustomAccessor(declaredName: String, inThisClassOnly: Boolean = false): PropertyAccessorsNode? =
        findMemberPropertyCustomAccessorWithIndex(declaredName, inThisClassOnly)?.first

    fun findMemberPropertyTransformedName(declaredName: String, inThisClassOnly: Boolean = false): String? =
        memberPropertyNameToTransformedName[declaredName] ?:
            Unit.takeIf { !inThisClassOnly }?.let {
                superClass?.findMemberPropertyTransformedName(declaredName, inThisClassOnly)
                    ?: superInterfaces.firstNotNullOfOrNull { it.findMemberPropertyTransformedName(declaredName, inThisClassOnly) }
            }

    fun findMemberPropertyDeclaredName(transformedName: String, inThisClassOnly: Boolean = false): String? =
        memberTransformedNameToPropertyName[transformedName] ?:
            Unit.takeIf { !inThisClassOnly }?.let {
                superClass?.findMemberPropertyDeclaredName(transformedName, inThisClassOnly)
                    ?: superInterfaces.firstNotNullOfOrNull { it.findMemberPropertyDeclaredName(transformedName, inThisClassOnly) }
            }

    fun findMemberPropertyVisibility(declaredName: String, inThisClassOnly: Boolean = false): Pair<VisibilityModifier, ClassDefinition>? =
        memberPropertyVisibilities[declaredName]?.let { it to this } ?:
            Unit.takeIf { !inThisClassOnly }?.let {
                superClass?.findMemberPropertyVisibility(declaredName, inThisClassOnly)
                    ?: superInterfaces.firstNotNullOfOrNull { it.findMemberPropertyVisibility(declaredName, inThisClassOnly) }
            }

    fun findMemberFunctionDeclaringClass(transformedName: String, inThisClassOnly: Boolean = false): Pair<FunctionDeclarationNode, ClassDefinition>? =
        memberFunctionsMap.values.firstOrNull { it.transformedRefName == transformedName }?.let { it to this } ?:
            Unit.takeIf { !inThisClassOnly }?.let {
                superClass?.findMemberFunctionDeclaringClass(transformedName, inThisClassOnly)
                    ?: superInterfaces.firstNotNullOfOrNull { iface -> iface.findMemberFunctionDeclaringClass(transformedName, inThisClassOnly) }
            }

    fun isSubclassOf(ancestor: ClassDefinition): Boolean {
        if (this === ancestor || this.fullQualifiedName == ancestor.fullQualifiedName) return true
        if (superClass?.isSubclassOf(ancestor) == true) return true
        return superInterfaces.any { it.isSubclassOf(ancestor) }
    }

    /**
     * Key: Function signature
     */
    fun getAllMemberFunctions(): Map<String, FunctionDeclarationNode> {
        return memberFunctionsMap.let { functionsInThisClass ->
            var result = functionsInThisClass
            if (superClass != null) {
                result = result mergeIfNotExists superClass!!.getAllMemberFunctions()
            }
            superInterfaces.forEach {
                result = result mergeIfNotExists it.getAllMemberFunctions()
            }
            result
        }
    }

    /**
     * Key: Function signature
     */
    fun getMemberFunctionsDeclaredInThisClass(): Map<String, FunctionDeclarationNode> {
        return memberFunctionsMap
    }

    @Deprecated("use findMemberFunctionsWithEnclosingTypeNameByDeclaredName")
    fun findMemberFunctionsWithIndexByDeclaredName(declaredName: String, inThisClassOnly: Boolean = false): Map<String, Pair<FunctionDeclarationNode, Int>> =
        memberFunctionsMap.filter { it.value.name == declaredName }.mapValues { it.value to index } mergeIfNotExists
            (Unit.takeIf { !inThisClassOnly }?.let { superClass?.findMemberFunctionsWithIndexByDeclaredName(declaredName, inThisClassOnly) } ?: emptyMap() )

    fun findMemberFunctionsWithEnclosingTypeNameByDeclaredName(declaredName: String, inThisClassOnly: Boolean = false): Map<String, Pair<FunctionDeclarationNode, String>> =
        memberFunctionsMap.filter { it.value.name == declaredName }.mapValues { it.value to fullQualifiedName } mergeIfNotExists
            (Unit.takeIf { !inThisClassOnly }?.let {
                val result = mutableMapOf<String, Pair<FunctionDeclarationNode, String>>()
                superClass?.findMemberFunctionsWithEnclosingTypeNameByDeclaredName(declaredName, inThisClassOnly)
                    ?.also { result += it }
                val ifaceCandidates = linkedMapOf<String, MutableList<Pair<FunctionDeclarationNode, ClassDefinition>>>()
                getAllSuperInterfaces().forEach { iface ->
                    iface.memberFunctionsMap.forEach { (k, f) ->
                        if (f.name == declaredName) {
                            ifaceCandidates.getOrPut(k) { mutableListOf() } += f to iface
                        }
                    }
                }
                ifaceCandidates.forEach { (k, candidates) ->
                    val best = candidates.filter { FunctionModifier.abstract !in it.first.modifiers && it.first.body != null }
                        .let { concrete ->
                            val pool = concrete.ifEmpty { candidates }
                            pool.firstOrNull { (_, iface) ->
                                pool.none { (_, other) -> other.fullQualifiedName != iface.fullQualifiedName && other.isSubclassOf(iface) }
                            } ?: pool.first()
                        }
                    val existing = result[k]
                    val existingIsAbstract = existing != null && (FunctionModifier.abstract in existing.first.modifiers || existing.first.body == null)
                    val bestIsAbstract = FunctionModifier.abstract in best.first.modifiers || best.first.body == null
                    if (existing == null || (existingIsAbstract && !bestIsAbstract)) {
                        result[k] = best.first to best.second.fullQualifiedName
                    }
                }
                result
            } ?: emptyMap() )

    fun findMemberFunctionsByDeclaredName(declaredName: String, inThisClassOnly: Boolean = false): Map<String, FunctionDeclarationNode> =
        findMemberFunctionsWithEnclosingTypeNameByDeclaredName(declaredName, inThisClassOnly).mapValues { it.value.first }

    @Deprecated("use findMemberFunctionWithEnclosingTypeNameByTransformedName")
    fun findMemberFunctionWithIndexByTransformedName(transformedName: String, inThisClassOnly: Boolean = false): Pair<FunctionDeclarationNode, Int>? =
        memberFunctionsMap[transformedName]?.let { it to index } ?:
            Unit.takeIf { !inThisClassOnly }?.let { superClass?.findMemberFunctionWithIndexByTransformedName(transformedName, inThisClassOnly) }

    /**
     * For semantic analyzer use only. In SA, `memberFunctionsMap` is not indexed by transformedRefName.
     */
    fun findMemberFunctionWithIndexByTransformedNameLinearSearch(transformedName: String, inThisClassOnly: Boolean = false): Pair<FunctionDeclarationNode, Int>? =
        memberFunctionsMap.filter { it.value.transformedRefName == transformedName }.values.firstOrNull()?.let { it to index } ?:
            Unit.takeIf { !inThisClassOnly }?.let { superClass?.findMemberFunctionWithIndexByTransformedNameLinearSearch(transformedName, inThisClassOnly) }

    fun findMemberFunctionWithEnclosingTypeNameByTransformedName(transformedName: String, inThisClassOnly: Boolean = false): Pair<FunctionDeclarationNode, String>? {
        memberFunctionsMap[transformedName]?.let { return it to fullQualifiedName }
        if (inThisClassOnly) return null
        val fromSuper = superClass?.findMemberFunctionWithEnclosingTypeNameByTransformedName(transformedName, false)
        if (fromSuper != null && FunctionModifier.abstract !in fromSuper.first.modifiers && fromSuper.first.body != null) {
            return fromSuper
        }
        val ifaceCandidates = getAllSuperInterfaces().mapNotNull { iface ->
            iface.memberFunctionsMap[transformedName]?.let { it to iface }
        }
        if (ifaceCandidates.isNotEmpty()) {
            val concrete = ifaceCandidates.filter { FunctionModifier.abstract !in it.first.modifiers && it.first.body != null }
            val pool = concrete.ifEmpty { ifaceCandidates }
            val best = pool.firstOrNull { (_, iface) ->
                pool.none { (_, other) -> other.fullQualifiedName != iface.fullQualifiedName && other.isSubclassOf(iface) }
            } ?: pool.first()
            if (fromSuper == null || (FunctionModifier.abstract !in best.first.modifiers && best.first.body != null)) {
                return best.first to best.second.fullQualifiedName
            }
        }
        return fromSuper
    }

    /**
     * For semantic analyzer use only. In SA, `memberFunctionsMap` is not indexed by transformedRefName.
     */
    fun findMemberFunctionWithEnclosingTypeNameByTransformedNameLinearSearch(transformedName: String, inThisClassOnly: Boolean = false): Pair<FunctionDeclarationNode, String>? =
        memberFunctionsMap.filter { it.value.transformedRefName == transformedName }.values.firstOrNull()?.let { it to fullQualifiedName } ?:
            Unit.takeIf { !inThisClassOnly }?.let {
                superClass?.findMemberFunctionWithEnclosingTypeNameByTransformedNameLinearSearch(transformedName, inThisClassOnly)
                    ?: superInterfaces.firstNotNullOfOrNull { it.findMemberFunctionWithEnclosingTypeNameByTransformedNameLinearSearch(transformedName, inThisClassOnly) }
            }

    fun findMemberFunctionByTransformedName(transformedName: String, inThisClassOnly: Boolean = false): FunctionDeclarationNode? =
        findMemberFunctionWithEnclosingTypeNameByTransformedName(transformedName, inThisClassOnly)?.first

    fun findDeclarations(filter: (clazz: ClassDefinition, declaration: ASTNode) -> Boolean): List<ASTNode> {
        return declarations.filter { filter(this, it) } +
            (superClass?.findDeclarations(filter) ?: emptyList()) +
            superInterfaces.flatMap { it.findDeclarations(filter) }
    }

    open fun construct(interpreter: Interpreter, callArguments: Array<RuntimeValue>, typeArguments: Array<DataType>, callPosition: SourcePosition): ClassInstance {
        return interpreter.constructClassInstance(callArguments, callPosition, typeArguments, this@ClassDefinition)
    }

    override fun toString(): String {
        return "ClassDefinition($fullQualifiedName)"
    }
}
