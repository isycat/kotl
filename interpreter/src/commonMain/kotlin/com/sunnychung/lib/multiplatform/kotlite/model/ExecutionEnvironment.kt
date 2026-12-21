package com.sunnychung.lib.multiplatform.kotlite.model

import com.sunnychung.lib.multiplatform.kotlite.SemanticAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.error.ExecutionLimitException
import com.sunnychung.lib.multiplatform.kotlite.error.LimitKind

/**
 * ExecutionEnvironment holds the declarations, filters, and [SandboxPolicy] visible to semantic analysis and evaluation.
 *
 * Prefer [sandboxed] for untrusted scripts (finite resource policy, frozen authority snapshot, reviewed adapters) or
 * [trusted] for explicitly trusted host scripts. Legacy constructors remain binary- and source-compatible during migration.
 *
 * An application that runs many programs registers its library once, in one environment, and gives each program an
 * environment of its own with [forProgram]: that shares the library rather than registering it again, and keeps what
 * analysing the program records, so programs never see each other's declarations or mutable state.
 */
class ExecutionEnvironment private constructor(
    private val functionRegistrationFilter: (CustomFunctionDefinition) -> Boolean,
    private val extensionPropertyRegistrationFilter: (ExtensionProperty) -> Boolean,
    private val globalPropertyRegistrationFilter: (GlobalProperty) -> Boolean,
    private val classRegistrationFilter: (String) -> Boolean,
    private val constructorRegistrationFilter: (ProvidedClassDefinition) -> Boolean,
    val policy: SandboxPolicy,
    initBaseLibrary: Boolean,
    emitImplicitUnlimitedNotice: Boolean,
) {
    constructor(
        functionRegistrationFilter: (CustomFunctionDefinition) -> Boolean = { true },
        extensionPropertyRegistrationFilter: (ExtensionProperty) -> Boolean = { true },
        globalPropertyRegistrationFilter: (GlobalProperty) -> Boolean = { true },
        classRegistrationFilter: (String) -> Boolean = { true },
        limits: ExecutionLimits = IMPLICIT_UNLIMITED_LIMITS,
    ) : this(
        functionRegistrationFilter = functionRegistrationFilter,
        extensionPropertyRegistrationFilter = extensionPropertyRegistrationFilter,
        globalPropertyRegistrationFilter = globalPropertyRegistrationFilter,
        classRegistrationFilter = classRegistrationFilter,
        constructorRegistrationFilter = { true },
        policy = SandboxPolicy.fromLimits(limits),
        initBaseLibrary = true,
        emitImplicitUnlimitedNotice = (limits === IMPLICIT_UNLIMITED_LIMITS),
    )

    /** Legacy limits view backed by [policy]. */
    val limits: ExecutionLimits = policy.toExecutionLimits()

    /** True once authority is frozen (always true for [sandboxed], [trusted], and narrowed snapshots). */
    var isFrozen: Boolean = false
        private set

    internal var isProgramEnvironment: Boolean = false
        private set

    private var installingModule: Boolean = false
    private val cacheLock = PlatformLock()

    private val builtinFunctions: MutableList<CustomFunctionDeclarationNode> = mutableListOf()
    private val extensionProperties: MutableList<ExtensionProperty> = mutableListOf()
    private val globalProperties: MutableList<GlobalProperty> = mutableListOf()
    private val providedClasses: MutableList<ProvidedClassDefinition> = mutableListOf()
    private val initiallyProvidedClasses: MutableList<ProvidedClassDefinition> = mutableListOf()
    private val excludedClasses: MutableSet<String> = mutableSetOf()
    private val deniedBindings: MutableSet<String> = mutableSetOf()

    /** Identifiers of bindings denied by [policy] during module installation. */
    val deniedBindingIds: Set<String> get() = deniedBindings.toSet()

    /** Global properties of one program, named after everything the library registers so they never renumber it. */
    private val programGlobalProperties: MutableList<GlobalProperty> = mutableListOf()

    /** The library's built-ins as analysed once, for the programs made from it; prepared at the first [forProgram]. */
    private var preparedBuiltins: PreparedBuiltins? = null

    /** For a program made with [forProgram]: its library's built-ins, analysed once, which its analysis starts from. */
    internal var builtinsForAnalysis: PreparedBuiltins? = null
        private set

    private var cachedSurfaceFingerprint: String? = null

    /** Lazy canonical fingerprint of the visible library symbol surface (classes, constructors, members, functions, globals), used to guard [Interpreter.reset]. */
    internal val surfaceFingerprint: String
        get() = cachedSurfaceFingerprint ?: computeEnvironmentFingerprint(includeProgramGlobals = false, includePolicy = false).also {
            if (isFrozen || isProgramEnvironment) cachedSurfaceFingerprint = it
        }

    private var cachedPolicyFingerprint: String? = null

    /**
     * Canonical fingerprint of this environment's policy, visible symbol surface, contracts, and program globals.
     * Any policy or declaration change produces a new fingerprint and invalidates incompatible cached plans.
     */
    val policyFingerprint: String
        get() = cachedPolicyFingerprint ?: computeEnvironmentFingerprint(includeProgramGlobals = true, includePolicy = true).also {
            if (isFrozen) cachedPolicyFingerprint = it
        }

    /** Optional isolation hook populated by [freeze] so [KotliteInterpreter] never mutates a frozen library environment without pulling [forProgram] into minimal builds. */
    internal var isolateForScript: (() -> ExecutionEnvironment)? = null
        private set

    private val generatedMapping: MutableMap<MappingKey, AnalyzedMapping> = mutableMapOf()
    private val specialFunctionLookupCache: MutableMap<MappingKey, FunctionDeclarationNode> = mutableMapOf()

    init {
        if (emitImplicitUnlimitedNotice) {
            implicitUnlimitedPolicyHook?.invoke(
                PolicyDiagnostic(
                    kind = PolicyDiagnosticKind.IMPLICIT_UNLIMITED_ENVIRONMENT,
                    message = "Implicit ExecutionLimits.NONE; use ExecutionEnvironment.sandboxed() or trusted()",
                )
            )
        }
        if (initBaseLibrary) {
            for (name in BASE_PRIMITIVE_CLASS_NAMES) {
                if (!classRegistrationFilter(name)) {
                    excludedClasses += name
                }
            }
            registerBaseLibrary()
        }
    }

    /** Freezes this environment so subsequent attempts to register declarations fail closed. */
    fun freeze(): ExecutionEnvironment {
        if (!isFrozen) {
            if (policy.trustMode == TrustMode.SANDBOXED) {
                validateVisibleSurface()
            }
            if (!isProgramEnvironment) {
                isolateForScript = { forProgram() }
            }
            isFrozen = true
        }
        return this
    }

    private fun checkMutable() {
        check(!isFrozen) { "Cannot modify a frozen ExecutionEnvironment" }
    }

    private fun invalidateCaches() {
        preparedBuiltins = null
        builtinsForAnalysis = null
        cachedSurfaceFingerprint = null
        cachedPolicyFingerprint = null
        generatedMapping.clear()
        specialFunctionLookupCache.clear()
    }

    /**
     * An environment for one program: the limits, classes, functions and properties registered here, shared rather
     * than registered again, and [globalProperties] of the program's own. What analysing the program records (the
     * mappings of the classes it declares) is kept in the new environment only.
     */
    fun forProgram(globalProperties: List<GlobalProperty> = emptyList()): ExecutionEnvironment =
        forProgram(
            globalProperties = globalProperties,
            policy = null,
            functionFilter = null,
            extensionPropertyFilter = null,
            globalPropertyFilter = null,
            classFilter = null,
            constructorFilter = null,
        )

    /**
     * Creates a per-program environment optionally narrowed by [policy] and/or additional registration filters.
     * Narrowing can only tighten limits and remove symbols; when the visible surface narrows, parent prepared caches
     * are never reused so privileged symbols or plans cannot leak.
     */
    fun forProgram(
        globalProperties: List<GlobalProperty> = emptyList(),
        policy: SandboxPolicy? = null,
        functionFilter: ((CustomFunctionDefinition) -> Boolean)? = null,
        extensionPropertyFilter: ((ExtensionProperty) -> Boolean)? = null,
        globalPropertyFilter: ((GlobalProperty) -> Boolean)? = null,
        classFilter: ((String) -> Boolean)? = null,
        constructorFilter: ((ProvidedClassDefinition) -> Boolean)? = null,
    ): ExecutionEnvironment {
        val effectivePolicy = if (policy != null) this.policy.narrowFrom(policy) else this.policy
        val hasExtraFilters = functionFilter != null ||
            extensionPropertyFilter != null ||
            globalPropertyFilter != null ||
            classFilter != null ||
            constructorFilter != null
        val surfaceCapabilitiesUnchanged =
            effectivePolicy.trustMode == this.policy.trustMode &&
                effectivePolicy.allowUnsafeRegex == this.policy.allowUnsafeRegex &&
                effectivePolicy.allowAmbientRandom == this.policy.allowAmbientRandom &&
                effectivePolicy.allowUninterruptibleBindings == this.policy.allowUninterruptibleBindings

        val combinedFnFilter: (CustomFunctionDefinition) -> Boolean =
            if (functionFilter == null) functionRegistrationFilter else { fn -> functionRegistrationFilter(fn) && functionFilter(fn) }
        val combinedExtFilter: (ExtensionProperty) -> Boolean =
            if (extensionPropertyFilter == null) extensionPropertyRegistrationFilter else { p -> extensionPropertyRegistrationFilter(p) && extensionPropertyFilter(p) }
        val combinedGlobalFilter: (GlobalProperty) -> Boolean =
            if (globalPropertyFilter == null) globalPropertyRegistrationFilter else { p -> globalPropertyRegistrationFilter(p) && globalPropertyFilter(p) }
        val combinedClassFilter: (String) -> Boolean =
            if (classFilter == null) classRegistrationFilter else { name -> classRegistrationFilter(name) && classFilter(name) }
        val combinedCtorFilter: (ProvidedClassDefinition) -> Boolean =
            if (constructorFilter == null) constructorRegistrationFilter else { c -> constructorRegistrationFilter(c) && constructorFilter(c) }

        val reusePrepared = !hasExtraFilters && surfaceCapabilitiesUnchanged
        val prepared: PreparedBuiltins? = if (reusePrepared) {
            cacheLock.withLock {
                preparedBuiltins ?: prepareBuiltins().also { preparedBuiltins = it }
            }
        } else {
            null
        }

        return ExecutionEnvironment(
            functionRegistrationFilter = combinedFnFilter,
            extensionPropertyRegistrationFilter = combinedExtFilter,
            globalPropertyRegistrationFilter = combinedGlobalFilter,
            classRegistrationFilter = combinedClassFilter,
            constructorRegistrationFilter = combinedCtorFilter,
            policy = effectivePolicy,
            initBaseLibrary = false,
            emitImplicitUnlimitedNotice = false,
        ).also { program ->
            program.isProgramEnvironment = true
            program.excludedClasses.addAll(excludedClasses)
            for (name in BASE_PRIMITIVE_CLASS_NAMES) {
                if (!combinedClassFilter(name)) {
                    program.excludedClasses += name
                }
            }
            program.deniedBindings.addAll(deniedBindings)
            if (reusePrepared && prepared != null) {
                program.builtinFunctions.addAll(prepared.builtinFunctions)
                program.extensionProperties.addAll(prepared.extensionProperties)
                prepared.globalProperties.forEach { program.globalProperties += it.copyDescriptor() }
                program.providedClasses.addAll(this.providedClasses)
                program.initiallyProvidedClasses.addAll(this.initiallyProvidedClasses)
            } else {
                // Rebuild narrowed snapshot from parent declarations without inheriting parent caches or privileged symbols.
                program.installingModule = true
                try {
                    this.initiallyProvidedClasses.forEach { program.registerInitClass(it) }
                    this.providedClasses.forEach { program.registerClass(it) }
                    this.extensionProperties.forEach { program.registerExtensionProperty(it.copyDescriptor()) }
                    this.globalProperties.forEach { program.registerGlobalProperty(it.copyDescriptor()) }
                    this.builtinFunctions.forEach { program.registerFunction(it.definition) }
                } finally {
                    program.installingModule = false
                }
            }
            for (gp in globalProperties) {
                if (!effectivePolicy.permits(gp.contract)) {
                    throw ExecutionLimitException(
                        "Program global property `${gp.declaredName}` is denied by sandbox policy",
                        gp.position,
                        LimitKind.POLICY_DENIED,
                    )
                }
                if (effectivePolicy.trustMode == TrustMode.SANDBOXED) {
                    val hidden = firstExcludedType(gp.type, emptyList(), emptyList(), program.excludedClasses)
                    if (hidden != null) {
                        throw ExecutionLimitException(
                            "Program global property `${gp.declaredName}` exposes hidden type `$hidden`",
                            gp.position,
                            LimitKind.POLICY_DENIED,
                        )
                    }
                }
                if (combinedGlobalFilter(gp)) {
                    program.programGlobalProperties += gp.copyDescriptor()
                }
            }
            if (reusePrepared && prepared != null) {
                program.builtinsForAnalysis = prepared
                cachedSurfaceFingerprint?.let { program.cachedSurfaceFingerprint = it }
                program.generatedMapping.putAll(prepared.generatedMapping)
                program.specialFunctionLookupCache.putAll(prepared.specialFunctionLookupCache)
            }
            if (isFrozen || effectivePolicy.trustMode == TrustMode.SANDBOXED) {
                program.freeze()
            }
        }
    }

    /** The library's built-ins analysed once on an isolated scratch snapshot so user script mappings never leak into [PreparedBuiltins]. */
    private fun prepareBuiltins(): PreparedBuiltins {
        val scratch = ExecutionEnvironment(
            functionRegistrationFilter = functionRegistrationFilter,
            extensionPropertyRegistrationFilter = extensionPropertyRegistrationFilter,
            globalPropertyRegistrationFilter = globalPropertyRegistrationFilter,
            classRegistrationFilter = classRegistrationFilter,
            constructorRegistrationFilter = constructorRegistrationFilter,
            policy = policy,
            initBaseLibrary = false,
            emitImplicitUnlimitedNotice = false,
        ).also {
            it.excludedClasses.addAll(excludedClasses)
            it.deniedBindings.addAll(deniedBindings)
            it.builtinFunctions.addAll(builtinFunctions)
            it.extensionProperties.addAll(extensionProperties)
            globalProperties.forEach { g -> it.globalProperties += g.copyDescriptor() }
            it.providedClasses.addAll(providedClasses)
            it.initiallyProvidedClasses.addAll(initiallyProvidedClasses)
        }
        val analyzer = SemanticAnalyzer(ScriptNode(SourcePosition.BUILTIN, emptyList()), scratch)
        return PreparedBuiltins(
            table = analyzer.builtinSymbolTable,
            functionDefIndex = analyzer.functionDefIndex,
            variableDefIndex = analyzer.variableDefIndex,
            generatedMapping = scratch.generatedMapping.toMap(),
            specialFunctionLookupCache = scratch.specialFunctionLookupCache.toMap(),
            builtinFunctions = scratch.builtinFunctions.toList(),
            extensionProperties = scratch.extensionProperties.toList(),
            globalProperties = scratch.globalProperties.toList(),
        )
    }

    internal fun getProgramGlobalProperties(): List<GlobalProperty> = programGlobalProperties.toList()

    internal inline fun forEachGlobalProperty(action: (GlobalProperty) -> Unit) {
        for (i in globalProperties.indices) action(globalProperties[i])
        for (i in programGlobalProperties.indices) action(programGlobalProperties[i])
    }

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

        PairComponents.functions.forEach { registerFunction(it) }
        registerClass(IndexedValueClass.clazz)
        IndexedValueClass.properties.forEach { registerExtensionProperty(it) }
        IndexedValueClass.functions.forEach { registerFunction(it) }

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

        XmmIntrinsics.functions.forEach {
            registerFunction(it)
        }
    }

    private fun denyIfDirect(name: String, detail: String, position: SourcePosition) {
        if (!installingModule && policy.trustMode == TrustMode.SANDBOXED) {
            throw ExecutionLimitException("$name denied ($detail)", position, LimitKind.POLICY_DENIED)
        }
    }

    private fun rejectIfContractDenied(contract: BindingContract?, name: String, position: SourcePosition): Boolean {
        if (policy.permits(contract)) return false
        val id = contract?.id ?: name
        deniedBindings += id
        denyIfDirect(name, id, position)
        return true
    }

    private fun rejectIfHidden(hidden: String?, name: String, denyKey: String, position: SourcePosition): Boolean {
        if (hidden == null) return false
        if (installingModule) {
            deniedBindings += denyKey
            return true
        }
        denyIfDirect(name, "hidden type $hidden", position)
        return false
    }

    fun registerFunction(function: CustomFunctionDefinition) {
        checkMutable()
        invalidateCaches()
        if (rejectIfContractDenied(function.contract, function.functionName, function.position)) return
        if (!functionRegistrationFilter(function)) return
        val hidden = firstExcludedTypeInFunction(function, excludedClasses, emptyList())
        if (hidden != null) {
            val key = "${function.receiverType?.let { "$it." }.orEmpty()}${function.functionName}"
            if (rejectIfHidden(hidden, function.functionName, key, function.position)) return
        }
        builtinFunctions += CustomFunctionDeclarationNode(function)
    }

    fun registerExtensionProperty(property: ExtensionProperty) {
        checkMutable()
        invalidateCaches()
        val fullName = "${property.receiver}.${property.declaredName}"
        if (rejectIfContractDenied(property.contract, fullName, SourcePosition.BUILTIN)) return
        if (!extensionPropertyRegistrationFilter(property)) return
        var hidden = firstExcludedType(property.receiver, property.typeParameters, emptyList(), excludedClasses)
            ?: firstExcludedType(property.type, property.typeParameters, emptyList(), excludedClasses)
        if (hidden == null) {
            for (tp in property.typeParameters) {
                val ub = tp.typeUpperBound
                if (ub != null) {
                    hidden = firstExcludedType(ub, property.typeParameters, emptyList(), excludedClasses)
                    if (hidden != null) break
                }
            }
        }
        if (rejectIfHidden(hidden, fullName, fullName, SourcePosition.BUILTIN)) return
        // Always copy descriptor so singleton ExtensionProperty objects are never mutated across environments.
        extensionProperties += property.copyDescriptor()
    }

    fun registerGlobalProperty(property: GlobalProperty) {
        checkMutable()
        invalidateCaches()
        if (rejectIfContractDenied(property.contract, property.declaredName, property.position)) return
        if (!globalPropertyRegistrationFilter(property)) return
        val hidden = firstExcludedType(property.type, emptyList(), emptyList(), excludedClasses)
        if (rejectIfHidden(hidden, property.declaredName, property.declaredName, property.position)) return
        globalProperties += property.copyDescriptor()
    }

    private fun admitClass(clazz: ProvidedClassDefinition, target: MutableList<ProvidedClassDefinition>) {
        checkMutable()
        invalidateCaches()
        val contractDenied = !policy.permits(clazz.contract)
        if (contractDenied || !classRegistrationFilter(clazz.fullQualifiedName)) {
            excludedClasses += clazz.fullQualifiedName
            excludedClasses += clazz.name
            if (contractDenied) {
                rejectIfContractDenied(clazz.contract, clazz.fullQualifiedName, clazz.position)
            }
            return
        }
        target += clazz
    }

    fun registerClass(clazz: ProvidedClassDefinition) = admitClass(clazz, providedClasses)

    fun registerInitClass(clazz: ProvidedClassDefinition) = admitClass(clazz, initiallyProvidedClasses)

    /**
     * Verifies that no visible declaration in a sandboxed environment references an excluded class
     * (covering registration order where a function was registered before a class was filtered out).
     */
    private fun validateVisibleSurface() {
        if (excludedClasses.isEmpty()) return
        fun failHidden(name: String, hidden: String, position: SourcePosition): Nothing =
            throw ExecutionLimitException("$name exposes hidden type `$hidden`", position, LimitKind.POLICY_DENIED)

        for (fnNode in builtinFunctions) {
            firstExcludedTypeInFunction(fnNode.definition, excludedClasses, emptyList())?.let { failHidden(fnNode.name, it, fnNode.position) }
        }
        for (prop in extensionProperties) {
            var hidden = firstExcludedType(prop.receiver, prop.typeParameters, emptyList(), excludedClasses)
                ?: firstExcludedType(prop.type, prop.typeParameters, emptyList(), excludedClasses)
            if (hidden == null) {
                for (tp in prop.typeParameters) {
                    val ub = tp.typeUpperBound
                    if (ub != null) {
                        hidden = firstExcludedType(ub, prop.typeParameters, emptyList(), excludedClasses)
                        if (hidden != null) break
                    }
                }
            }
            if (hidden != null) failHidden("${prop.receiver}.${prop.declaredName}", hidden, SourcePosition.BUILTIN)
        }
        for (gp in globalProperties) {
            firstExcludedType(gp.type, emptyList(), emptyList(), excludedClasses)?.let { failHidden(gp.declaredName, it, gp.position) }
        }
        for (clazz in initiallyProvidedClasses + providedClasses) {
            for (tp in clazz.typeParameters_) {
                val ub = tp.typeUpperBound
                if (ub != null) {
                    firstExcludedType(ub, clazz.typeParameters_, emptyList(), excludedClasses)?.let { failHidden(clazz.fullQualifiedName, it, clazz.position) }
                }
            }
            clazz.declaredSuperClassInvocationString?.let { superInv ->
                val superTypeName = superInv.substringBefore('(').trim()
                firstExcludedType(superTypeName, clazz.typeParameters_, emptyList(), excludedClasses)?.let { failHidden(clazz.fullQualifiedName, it, clazz.position) }
            }
            for (iface in clazz.declaredSuperInterfaceTypeNames) {
                firstExcludedType(iface, clazz.typeParameters_, emptyList(), excludedClasses)?.let { failHidden(clazz.fullQualifiedName, it, clazz.position) }
            }
            if (clazz.isInstanceCreationAllowed && constructorRegistrationFilter(clazz)) {
                for (p in clazz.declaredConstructorParameters) {
                    firstExcludedType(p.type, clazz.typeParameters_, emptyList(), excludedClasses)?.let { failHidden(clazz.fullQualifiedName, it, clazz.position) }
                }
            }
            for (fn in clazz.declaredMemberFunctions) {
                if (functionRegistrationFilter(fn) && policy.permits(fn.contract)) {
                    firstExcludedTypeInFunction(fn, excludedClasses, clazz.typeParameters_)
                        ?.let { failHidden("${clazz.fullQualifiedName}.${fn.functionName}", it, fn.position) }
                }
            }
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

    private fun memberFunctionPermitted(fn: CustomFunctionDefinition, enclosingTypeParams: List<TypeParameter>): Boolean =
        policy.permits(fn.contract) && functionRegistrationFilter(fn) &&
            firstExcludedTypeInFunction(fn, excludedClasses, enclosingTypeParams) == null

    private fun copyProvidedClasses(classes: List<ProvidedClassDefinition>): List<ClassDefinition> {
        val out = ArrayList<ClassDefinition>(classes.size * 3)
        for (i in classes.indices) {
            val c = classes[i]
            if (classRegistrationFilter(c.fullQualifiedName) && policy.permits(c.contract)) {
                val tp = c.typeParameters_
                out.add(c.copyClassDefinition(constructorRegistrationFilter(c)) { fn -> memberFunctionPermitted(fn, tp) })
                out.add(c.copyNullableClassDefinition())
                out.add(c.copyCompanionClassDefinition())
            }
        }
        return out
    }

    fun getBuiltinClasses(topmostSymbolTable: SymbolTable): List<ClassDefinition> {
        return copyProvidedClasses(initiallyProvidedClasses) +
                BASE_PRIMITIVE_CLASS_NAMES.flatMap { className ->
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
                        in COMPARABLE_PRIMITIVE_CLASS_NAMES -> {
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
                                ) to ComparableInterface.memberFunctions.mapNotNull {
                                    val def = it.copy(
                                        receiverType = className,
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
                                    ).also { copied -> copied.contract = it.contract }
                                    if (!functionRegistrationFilter(def) || !policy.permits(def.contract)) {
                                        null
                                    } else {
                                        CustomFunctionDeclarationNode(def.copy(receiverType = it.receiverType).also { c -> c.contract = def.contract })
                                    }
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
                } + copyProvidedClasses(providedClasses)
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

    internal fun snapshotBindingContracts(): Map<String, BindingContract> {
        val out = LinkedHashMap<String, BindingContract>()
        for (fn in builtinFunctions) {
            val contract = fn.definition.contract ?: continue
            fn.transformedRefName?.let { out[it] = contract }
            val sigKey = buildString {
                fn.receiver?.let { append(it.descriptiveName()).append('.') }
                append(fn.name)
            }
            if (sigKey !in out) out[sigKey] = contract
        }
        for (ext in extensionProperties) {
            val contract = ext.contract ?: continue
            ext.transformedName?.let { out[it] = contract }
        }
        for (gp in globalProperties) {
            val contract = gp.contract ?: continue
            gp.transformedName?.let { out[it] = contract }
        }
        for (gp in programGlobalProperties) {
            val contract = gp.contract ?: continue
            gp.transformedName?.let { out[it] = contract }
        }
        for (cls in providedClasses) {
            cls.contract?.let { out[cls.fullQualifiedName] = it }
            for (m in cls.declaredMemberFunctions) {
                val c = m.contract ?: continue
                out["${cls.fullQualifiedName}.${m.functionName}"] = c
            }
        }
        return out
    }

    internal fun findXmmIntrinsicId(transformedRefName: String?): String? {
        if (transformedRefName == null) return null
        for (i in builtinFunctions.indices) {
            val fn = builtinFunctions[i]
            if (fn.transformedRefName == transformedRefName) {
                val cid = fn.definition.contract?.id
                return if (XmmIntrinsics.isXmmIntrinsicId(cid)) cid else null
            }
        }
        return null
    }

    internal fun findBuiltinApiId(transformedRefName: String): String? {
        for (fn in builtinFunctions) {
            if (fn.transformedRefName == transformedRefName) {
                val d = fn.definition
                return d.contract?.id ?: buildString {
                    d.receiverType?.let { append(it).append('.') }
                    append(d.functionName)
                    append('(')
                    append(d.parameterTypes.joinToString(",") { it.type })
                    append(')')
                }
            }
        }
        for (ext in extensionProperties) {
            if (ext.transformedName == transformedRefName) {
                return ext.contract?.id ?: "${ext.receiver}.${ext.declaredName}"
            }
        }
        for (gp in globalProperties) {
            if (gp.transformedName == transformedRefName) {
                return gp.contract?.id ?: gp.declaredName
            }
        }
        for (gp in programGlobalProperties) {
            if (gp.transformedName == transformedRefName) {
                return gp.contract?.id ?: gp.declaredName
            }
        }
        return null
    }

    internal fun findBuiltinClassMemberApiId(className: String, memberName: String): String? {
        for (cls in providedClasses) {
            if (cls.fullQualifiedName == className || cls.name == className) {
                val m = cls.declaredMemberFunctions.firstOrNull { it.functionName == memberName }
                if (m != null) {
                    return m.contract?.id ?: buildString {
                        append(cls.fullQualifiedName).append('.').append(m.functionName).append('(')
                        append(m.parameterTypes.joinToString(",") { it.type })
                        append(')')
                    }
                }
            }
        }
        return null
    }

    internal fun findBuiltinClassMemberContract(className: String, memberName: String): BindingContract? {
        for (cls in providedClasses) {
            if (cls.fullQualifiedName == className || cls.name == className) {
                val m = cls.declaredMemberFunctions.firstOrNull { it.functionName == memberName }
                if (m?.contract != null) return m.contract
                if (cls.contract != null) return cls.contract
            }
        }
        return null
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
        checkMutable()
        val prev = installingModule
        installingModule = true
        try {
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
        } finally {
            installingModule = prev
        }
    }

    private fun computeEnvironmentFingerprint(includeProgramGlobals: Boolean, includePolicy: Boolean): String = computeFingerprint(
        buildString {
            if (includePolicy) {
                append("policy=").append(policy.fingerprint)
            } else {
                append("caps=").append(policy.trustMode).append(':').append(policy.allowUnsafeRegex).append(':').append(policy.allowAmbientRandom).append(':').append(policy.allowUninterruptibleBindings)
            }
            append("|prims=")
            for (name in BASE_PRIMITIVE_CLASS_NAMES) {
                if (classRegistrationFilter(name)) {
                    append(name)
                    if (name in COMPARABLE_PRIMITIVE_CLASS_NAMES) {
                        for (m in ComparableInterface.memberFunctions) {
                            val def = m.copy(
                                receiverType = name,
                                modifiers = setOf(FunctionModifier.open, FunctionModifier.override),
                                parameterTypes = listOf(CustomFunctionParameter(name = "other", type = name)),
                            ).also { it.contract = m.contract }
                            if (functionRegistrationFilter(def) && policy.permits(def.contract)) {
                                append(':').append(def.functionName)
                            }
                        }
                    }
                    append(';')
                }
            }
            append("|classes=")
            (initiallyProvidedClasses + providedClasses)
                .map { c ->
                    val allowCtor = c.isInstanceCreationAllowed && constructorRegistrationFilter(c)
                    val members = c.declaredMemberFunctions
                        .filter { memberFunctionPermitted(it, c.typeParameters_) }
                        .map { m -> "${m.functionName}(${m.parameterTypes.joinToString(",") { it.type }}):${m.returnType}:${m.contract?.canonicalString().orEmpty()}" }
                        .sorted()
                        .joinToString(",")
                    "${c.fullQualifiedName}:$allowCtor:${c.contract?.canonicalString().orEmpty()}[$members]"
                }
                .sorted()
                .forEach { append(it).append(';') }
            append("|fns=")
            builtinFunctions
                .map { fn ->
                    val d = fn.definition
                    "${d.receiverType.orEmpty()}.${d.functionName}(${d.parameterTypes.joinToString(",") { it.type }}):${d.returnType}:${d.contract?.canonicalString().orEmpty()}"
                }
                .sorted()
                .forEach { append(it).append(';') }
            append("|ext=")
            extensionProperties
                .map { p -> "${p.receiver}.${p.declaredName}:${p.type}:${p.contract?.canonicalString().orEmpty()}" }
                .sorted()
                .forEach { append(it).append(';') }
            append("|globals=")
            globalProperties
                .map { g -> "${g.declaredName}:${g.type}:${g.isMutable}:${g.contract?.canonicalString().orEmpty()}" }
                .sorted()
                .forEach { append(it).append(';') }
            if (includeProgramGlobals) {
                append("|pglobals=")
                programGlobalProperties
                    .map { g -> "${g.declaredName}:${g.type}:${g.isMutable}:${g.contract?.canonicalString().orEmpty()}" }
                    .sorted()
                    .forEach { append(it).append(';') }
            }
        }
    )

    internal data class MappingKey(val type: SymbolType, val receiverType: String?, val parentName: String? = null, val name: String)
    internal data class AnalyzedMapping(val key: MappingKey, val transformedName: String)

    internal enum class SymbolType {
        Function, ExtensionFunction, Property, ExtensionProperty, ValueParameter
    }

    companion object {
        private val IMPLICIT_UNLIMITED_LIMITS = ExecutionLimits(steps = Long.MAX_VALUE, callDepth = Int.MAX_VALUE)
        private val BASE_PRIMITIVE_CLASS_NAMES = listOf("Int", "Double", "Long", "Float", "Short", "Byte", "UByte", "UShort", "UInt", "ULong", "Boolean", "String", "Char", "Unit", "Nothing", "Function", "Class")
        private val COMPARABLE_PRIMITIVE_CLASS_NAMES = setOf("Int", "Double", "Long", "Float", "Short", "Byte", "UByte", "UShort", "UInt", "ULong", "Boolean", "String", "Char")

        /**
         * Optional host-visible diagnostic callback notified when the legacy no-limit [ExecutionEnvironment]
         * constructor is used with implicit [ExecutionLimits.NONE]. The library never prints warnings directly.
         */
        var implicitUnlimitedPolicyHook: ((PolicyDiagnostic) -> Unit)? = null

        /**
         * Creates and freezes a sandboxed environment with finite resource limits, denied unsafe/uninterruptible
         * adapters, and validated symbol surface.
         */
        fun sandboxed(
            policy: SandboxPolicy = SandboxPolicy.defaults(),
            functionFilter: (CustomFunctionDefinition) -> Boolean = { true },
            extensionPropertyFilter: (ExtensionProperty) -> Boolean = { true },
            globalPropertyFilter: (GlobalProperty) -> Boolean = { true },
            classFilter: (String) -> Boolean = { true },
            constructorFilter: (ProvidedClassDefinition) -> Boolean = { true },
            configure: ExecutionEnvironment.() -> Unit = {},
        ): ExecutionEnvironment {
            val sandboxPolicy = if (policy.trustMode == TrustMode.SANDBOXED) {
                policy
            } else {
                policy.narrowFrom(SandboxPolicy.defaults())
            }
            return ExecutionEnvironment(
                functionRegistrationFilter = functionFilter,
                extensionPropertyRegistrationFilter = extensionPropertyFilter,
                globalPropertyRegistrationFilter = globalPropertyFilter,
                classRegistrationFilter = classFilter,
                constructorRegistrationFilter = constructorFilter,
                policy = sandboxPolicy,
                initBaseLibrary = true,
                emitImplicitUnlimitedNotice = false,
            ).apply {
                configure()
                freeze()
            }
        }

        /**
         * Creates and freezes an explicitly trusted environment for host-controlled scripts.
         * Does not trigger [implicitUnlimitedPolicyHook].
         */
        fun trusted(
            policy: SandboxPolicy = SandboxPolicy.trusted(),
            functionFilter: (CustomFunctionDefinition) -> Boolean = { true },
            extensionPropertyFilter: (ExtensionProperty) -> Boolean = { true },
            globalPropertyFilter: (GlobalProperty) -> Boolean = { true },
            classFilter: (String) -> Boolean = { true },
            constructorFilter: (ProvidedClassDefinition) -> Boolean = { true },
            configure: ExecutionEnvironment.() -> Unit = {},
        ): ExecutionEnvironment = ExecutionEnvironment(
            functionRegistrationFilter = functionFilter,
            extensionPropertyRegistrationFilter = extensionPropertyFilter,
            globalPropertyRegistrationFilter = globalPropertyFilter,
            classRegistrationFilter = classFilter,
            constructorRegistrationFilter = constructorFilter,
            policy = policy,
            initBaseLibrary = true,
            emitImplicitUnlimitedNotice = false,
        ).apply {
            configure()
            freeze()
        }
    }
}

private fun firstExcludedTypeInFunction(
    fn: CustomFunctionDefinition,
    excluded: Set<String>,
    enclosingTypeParams: List<TypeParameter>,
): String? {
    if (excluded.isEmpty()) return null
    val tp = fn.typeParameters
    val recv = fn.receiverType
    if (recv != null) {
        val h = firstExcludedType(recv, tp, enclosingTypeParams, excluded)
        if (h != null) return h
    }
    val ret = firstExcludedType(fn.returnType, tp, enclosingTypeParams, excluded)
    if (ret != null) return ret
    for (i in tp.indices) {
        val ub = tp[i].typeUpperBound
        if (ub != null) {
            val h = firstExcludedType(ub, tp, enclosingTypeParams, excluded)
            if (h != null) return h
        }
    }
    val params = fn.parameterTypes
    for (i in params.indices) {
        val h = firstExcludedType(params[i].type, tp, enclosingTypeParams, excluded)
        if (h != null) return h
    }
    return null
}

private fun hasTypeParamName(list: List<TypeParameter>, name: String): Boolean {
    for (i in list.indices) {
        if (list[i].name == name) return true
    }
    return false
}

private fun firstExcludedType(
    typeExpr: String,
    typeParams1: List<TypeParameter>,
    typeParams2: List<TypeParameter>,
    excluded: Set<String>,
): String? {
    if (excluded.isEmpty()) return null
    var i = 0
    val len = typeExpr.length
    while (i < len) {
        val c = typeExpr[i]
        if (c.isLetter() || c == '_') {
            val start = i
            i++
            while (i < len && (typeExpr[i].isLetterOrDigit() || typeExpr[i] == '_' || typeExpr[i] == '.')) {
                i++
            }
            val token = typeExpr.substring(start, i)
            if (token in excluded && !hasTypeParamName(typeParams1, token) && !hasTypeParamName(typeParams2, token)) {
                return token
            }
            val dot = token.lastIndexOf('.')
            if (dot >= 0) {
                val simple = token.substring(dot + 1)
                if (simple in excluded && !hasTypeParamName(typeParams1, simple) && !hasTypeParamName(typeParams2, simple)) {
                    return simple
                }
                if (simple == "Companion") {
                    val owner = token.substring(0, dot)
                    if (owner in excluded && !hasTypeParamName(typeParams1, owner) && !hasTypeParamName(typeParams2, owner)) {
                        return owner
                    }
                    val ownerDot = owner.lastIndexOf('.')
                    if (ownerDot >= 0) {
                        val ownerSimple = owner.substring(ownerDot + 1)
                        if (ownerSimple in excluded && !hasTypeParamName(typeParams1, ownerSimple) && !hasTypeParamName(typeParams2, ownerSimple)) {
                            return ownerSimple
                        }
                    }
                }
            }
        } else {
            i++
        }
    }
    return null
}

/** A library's built-ins as one analysis declared them, and where that analysis left its counters of generated names. */
internal class PreparedBuiltins(
    val table: SymbolTable,
    val functionDefIndex: Int,
    val variableDefIndex: Int,
    val generatedMapping: Map<ExecutionEnvironment.MappingKey, ExecutionEnvironment.AnalyzedMapping>,
    val specialFunctionLookupCache: Map<ExecutionEnvironment.MappingKey, FunctionDeclarationNode>,
    val builtinFunctions: List<CustomFunctionDeclarationNode>,
    val extensionProperties: List<ExtensionProperty>,
    val globalProperties: List<GlobalProperty>,
)
