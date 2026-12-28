package com.isycat.kotl.model

import com.isycat.kotl.Interpreter
import com.isycat.kotl.extension.merge

open class ClassInstance(
    currentScope: SymbolTable,
    protected val fullClassName: String,
    clazz: ClassDefinition? = null,
    val typeArguments: List<DataType>,
    private val memberPropertyValues: MutableMap<String, RuntimeValueAccessor> = HashMap(4),

    /**
     * The purpose of `parentInstance` is to support type parameters in superclass and private properties (not supported now)
     * without introducing big changes and complexities to existing codebase.
     *
     * It can be flattened in the future.
     */
    val parentInstance: ClassInstance? = null,
) : RuntimeValue, Comparable<Any> {
    internal var clazz: ClassDefinition? = null
    internal var hasInitialized: Boolean = false
    internal var typeArgumentByName: Map<String, DataType> = emptyMap()
    internal var type: DataType? = null
    internal var runHandle: RunHandle? = null
    internal var samLambda: LambdaValue? = null
    private var backingFieldValues: MutableMap<String, RuntimeValueHolder>? = null

    init {
        if (clazz != null) {
            attach(clazz, currentScope)
        }
    }

    final override fun type(): DataType = type ?: throw RuntimeException("This object has not been initialized")

    internal fun attach(clazz: ClassDefinition, currentScope: SymbolTable) {
        if (clazz.fullQualifiedName != fullClassName) throw RuntimeException("The class to attach does not match with class name")
        if (this.clazz != null) throw RuntimeException("This object has already been initialized")
        this.clazz = clazz
        this.runHandle = clazz.interpreter?.runHandle

        typeArgumentByName = if (clazz.typeParameters.isEmpty()) {
            emptyMap()
        } else {
            clazz.typeParameters.mapIndexed { index, tp ->
                tp.name to typeArguments[index]
            }.toMap()
        }

        val declaredProps = clazz.getDeclaredPropertiesInThisClass()
        if (declaredProps.isNotEmpty()) {
            val hasTypeParams = typeArgumentByName.isNotEmpty()
            declaredProps.forEach {
                memberPropertyValues[it.key] = RuntimeValueHolder(
                    type = if (hasTypeParams) it.value.type.resolveTypeParameter() else it.value.type,
                    isMutable = it.value.isMutable,
                    value = UninitializedValue,
                    isLateinit = clazz.isLateinitProperty(it.key),
                    propertyName = it.key,
                )
            }
        }

        val declaredAccessors = clazz.getDeclaredPropertyAccessorsInThisClass()
        if (declaredAccessors.isNotEmpty()) declaredAccessors.forEach { (propName, accessor) ->
            val propType = clazz.findMemberProperty(propName)!!
            val resolvedPropType = propType.type.resolveTypeParameter()
            val backingInfo = clazz.findMemberPropertyBackingField(propName, inThisClassOnly = true)
            val backingHolder = backingInfo?.let {
                RuntimeValueHolder(
                    type = resolvedPropType,
                    isMutable = true,
                    value = UninitializedValue,
                    propertyName = propName,
                ).also { h ->
                    val map = backingFieldValues ?: mutableMapOf<String, RuntimeValueHolder>().also { backingFieldValues = it }
                    map[propName] = h
                }
            }
            val backingMap = if (backingInfo != null && backingHolder != null) {
                mapOf(backingInfo.second to backingHolder)
            } else {
                emptyMap()
            }
            memberPropertyValues[propName] = RuntimeValueDelegate(
                type = resolvedPropType,
                reader = when {
                    accessor.getter != null -> { interpreter ->
                        with(interpreter!!) {
                            val function = accessor.getter
                            FunctionCallNode(
                                function,
                                emptyList(),
                                emptyList(),
                                SourcePosition("", 1, 1)
                            ).evalClassMemberAnyFunctionCall(
                                subject = this@ClassInstance,
                                function = function,
                                extraPropertyHolders = backingMap,
                            )
                        }
                    }
                    backingHolder != null -> { _ -> backingHolder.read() }
                    else -> null
                },
                writer = when {
                    accessor.setter != null -> { interpreter, value ->
                        with(interpreter!!) {
                            val function = accessor.setter
                            FunctionCallNode(
                                function,
                                listOf(
                                    FunctionCallArgumentNode(
                                        SourcePosition.NONE, index = 0, value = ValueNode(
                                            SourcePosition.NONE, value
                                        )
                                    )
                                ),
                                emptyList(),
                                SourcePosition("", 1, 1)
                            ).evalClassMemberAnyFunctionCall(
                                subject = this@ClassInstance,
                                function = function,
                                extraPropertyHolders = backingMap,
                            )
                        }
                    }
                    propType.isMutable && backingHolder != null -> { _, value -> backingHolder.assign(value = value) }
                    else -> null
                }
            )
        }

        if (clazz.superInterfaces.isNotEmpty()) {
            clazz.getInheritedInterfaceCustomAccessors().forEach { (propName, accessor) ->
                val propType = clazz.findMemberProperty(propName) ?: return@forEach
                val resolvedPropType = propType.type.resolveTypeParameter()
                memberPropertyValues[propName] = RuntimeValueDelegate(
                    type = resolvedPropType,
                    reader = accessor.getter?.let { getterFn ->
                        { interpreter ->
                            with(interpreter!!) {
                                FunctionCallNode(
                                    getterFn,
                                    emptyList(),
                                    emptyList(),
                                    SourcePosition("", 1, 1)
                                ).evalClassMemberAnyFunctionCall(this@ClassInstance, getterFn)
                            }
                        }
                    },
                    writer = accessor.setter?.let { setterFn ->
                        { interpreter, value ->
                            with(interpreter!!) {
                                FunctionCallNode(
                                    setterFn,
                                    listOf(
                                        FunctionCallArgumentNode(
                                            SourcePosition.NONE, index = 0, value = ValueNode(
                                                SourcePosition.NONE, value
                                            )
                                        )
                                    ),
                                    emptyList(),
                                    SourcePosition("", 1, 1)
                                ).evalClassMemberAnyFunctionCall(this@ClassInstance, setterFn)
                            }
                        }
                    },
                )
            }
        }

        type = if (typeArguments.isEmpty() && clazz.typeParameters.isEmpty()) {
            clazz.cachedNonNullableType ?: currentScope.resolveObjectType(clazz, null, false).also {
                if (currentScope.rootState?.isTypeCacheOpen == true && clazz.isInInterpreter) {
                    clazz.cachedNonNullableType = it
                }
            }
        } else {
            currentScope.runtimeObjectType(clazz, typeArguments) {
                currentScope.resolveObjectType(clazz, typeArguments.map { it.toTypeNode() }, false)
            }
        }

        hasInitialized = true
    }

    internal fun initBackingField(declaredName: String, value: Any?) {
        val holder = backingFieldValues?.get(declaredName)
            ?: throw RuntimeException("Backing field for property `$declaredName` not found in class ${clazz!!.fullQualifiedName}")
        holder.assign(value = value)
    }

    internal fun copyMemberPropertiesFrom(source: ClassInstance) {
        memberPropertyValues.putAll(source.memberPropertyValues)
        source.backingFieldValues?.let { srcBacking ->
            val dstBacking = backingFieldValues ?: mutableMapOf<String, RuntimeValueHolder>().also { backingFieldValues = it }
            dstBacking.putAll(srcBacking)
        }
    }

    internal fun readByDeclaredName(interpreter: Interpreter? = null, declaredName: String): Any? {
        var cur: ClassInstance? = this
        while (cur != null) {
            val accessor = cur.memberPropertyValues[declaredName]
            if (accessor != null) {
                return accessor.read(interpreter)
            }
            cur = cur.parentInstance
        }
        throw RuntimeException("Property $declaredName is not defined in class ${clazz!!.fullQualifiedName}")
    }

    internal fun assignByDeclaredName(interpreter: Interpreter? = null, declaredName: String, value: Any?) {
        var cur: ClassInstance? = this
        while (cur != null) {
            val accessor = cur.memberPropertyValues[declaredName]
            if (accessor != null) {
                if (accessor is RuntimeValueDelegate) {
                    accessor.assign(interpreter, value)
                    return
                }
                if (!isValueCompatibleWithType(value, accessor.type)) {
                    throw RuntimeException("Type ${describeValueType(value)} cannot be casted to ${accessor.type.descriptiveName}")
                }
                if (accessor is RuntimeValueHolder) {
                    if (!accessor.isMutable && accessor.value !== UninitializedValue) {
                        throw RuntimeException("val cannot be reassigned")
                    }
                    accessor.value = value
                } else {
                    accessor.assign(interpreter, value)
                }
                return
            }
            cur = cur.parentInstance
        }
        throw RuntimeException("Property $declaredName is not defined in class ${clazz!!.fullQualifiedName}")
    }

    fun assign(interpreter: Interpreter? = null, name: String, value: Any?): Pair<Boolean, FunctionDeclarationNode?> {
        val declaredName = clazz!!.findMemberPropertyDeclaredName(name, inThisClassOnly = true)
            ?: (if (clazz!!.superInterfaces.isNotEmpty()) clazz!!.findInterfaceMemberPropertyDeclaredName(name)?.takeIf { memberPropertyValues.containsKey(it) } else null)
            ?: return parentInstance?.assign(interpreter = interpreter, name = name, value = value)
            ?: throw RuntimeException("Property $name is not defined in class ${clazz!!.fullQualifiedName}")

        val accessor = memberPropertyValues[declaredName]
            ?: throw RuntimeException("Property $declaredName is not defined in class ${clazz!!.fullQualifiedName}")
        if (accessor is RuntimeValueDelegate) {
            accessor.assign(interpreter, value)
            return true to null
        }

        val propertyDefinition = clazz!!.findMemberPropertyWithoutAccessor(declaredName, inThisClassOnly = true)
            ?: throw RuntimeException("Property $declaredName is not defined in class ${clazz!!.fullQualifiedName}")
        if (!isValueCompatibleWithType(value, propertyDefinition.type.resolveTypeParameter())) {
            throw RuntimeException("Type ${describeValueType(value)} cannot be casted to ${propertyDefinition.type.descriptiveName}")
        }

        accessor.assign(interpreter, value)
        return true to null
    }

    /**
     * Return value must be either FunctionDeclarationNode (if custom getter is defined) or property value (`Any?`)
     */
    fun read(interpreter: Interpreter? = null, name: String): Any? {
        val declaredName = clazz!!.findMemberPropertyDeclaredName(name, inThisClassOnly = true)
            ?: (if (clazz!!.superInterfaces.isNotEmpty()) clazz!!.findInterfaceMemberPropertyDeclaredName(name)?.takeIf { memberPropertyValues.containsKey(it) } else null)
            ?: return if (parentInstance != null) {
                parentInstance.read(interpreter = interpreter, name = name)
            } else {
                throw RuntimeException("Property $name is not defined in class ${clazz!!.fullQualifiedName}")
            }

        val accessor = memberPropertyValues[declaredName]
            ?: throw RuntimeException("Property $declaredName is not defined in class ${clazz!!.fullQualifiedName}")
        return unwrapAnnotated(accessor.read(interpreter))
    }

    fun getPropertyHolder(name: String): RuntimeValueAccessor? {
        val declaredName = clazz!!.findMemberPropertyDeclaredName(name, inThisClassOnly = true)
            ?: (if (clazz!!.superInterfaces.isNotEmpty()) clazz!!.findInterfaceMemberPropertyDeclaredName(name)?.takeIf { memberPropertyValues.containsKey(it) } else null)
            ?: return parentInstance?.getPropertyHolder(name)
            ?: throw RuntimeException("Property $name is not declared in class ${clazz!!.fullQualifiedName}")

        return memberPropertyValues[declaredName]
    }

    fun findPropertyByDeclaredName(declaredName: String, interpreter: Interpreter? = null): Any? {
        return unwrapAnnotated(findRawPropertyByDeclaredName(declaredName, interpreter))
    }

    internal fun findRawPropertyByDeclaredName(declaredName: String, interpreter: Interpreter? = null): Any? {
        var cur: ClassInstance? = this
        while (cur != null) {
            val holder = cur.memberPropertyValues[declaredName]
            if (holder != null) {
                return holder.read(interpreter)
            }
            cur = cur.parentInstance
        }
        throw RuntimeException("Property $declaredName is not declared in class ${clazz!!.fullQualifiedName}")
    }

    internal fun getAllMemberProperties(): Map<String, RuntimeValueAccessor> {
        return memberPropertyValues merge (parentInstance?.getAllMemberProperties() ?: emptyMap())
    }

    /**
     * This method should not make use of parentInstance to avoid logic errors, e.g. same type parameter name resolved
     * to an unexpected type.
     */
    private fun DataType.resolveTypeParameter(): DataType = when (this) {
        is TypeParameterType -> typeArgumentByName[name]?.let {
            it.copyOf(isNullable = it.isNullable || isNullable)
        } ?: TODO()
        // `(T) -> Int` of a `Box<Int>` is `(Int) -> Int`: a lambda the instance keeps is checked as this instance types it.
        is FunctionType -> FunctionType(
            arguments = arguments.map { it.resolveTypeParameter() },
            returnType = returnType.resolveTypeParameter(),
            isNullable = isNullable,
            receiverType = receiverType?.resolveTypeParameter(),
        )
        else -> this
    }

    private fun <R> withActiveReentry(block: (Interpreter) -> R): R {
        val handle = runHandle
        val interp = handle?.interpreter ?: clazz?.interpreter
            ?: throw IllegalStateException("Class ${clazz?.fullQualifiedName ?: fullClassName} is not attached")
        return interp.runReentry(handle, interp.providedCallPosition) { block(interp) }
    }

    override fun compareTo(other: Any): Int {
        clazz?.compareToExec?.let { executable ->
            val interp = runHandle?.interpreter ?: clazz?.interpreter
            return if (interp != null) {
                interp.runReentry(runHandle, interp.providedCallPosition) { executable(this, other) }
            } else {
                executable(this, other)
            }
        }
        throw RuntimeException("Class ${clazz!!.fullQualifiedName} is not comparable")
    }

    override fun equals(other: Any?): Boolean {
        clazz?.getSpecialFunction(SpecialFunction.Name.Equals)
            ?.let { fn ->
                return withActiveReentry { interp -> unwrapAnnotated(fn.call(interp, this, listOf(other))) as Boolean }
            }
        return super.equals(other)
    }

    override fun hashCode(): Int {
        clazz?.getSpecialFunction(SpecialFunction.Name.HashCode)
            ?.let { fn ->
                return withActiveReentry { interp -> unwrapAnnotated(fn.call(interp, this, emptyList())) as Int }
            }
        return super.hashCode()
    }

    fun originalHashCode() = super.hashCode()

    override fun convertToString(isCallCustomFunction: Boolean): String {
        if (isCallCustomFunction) {
            clazz?.getSpecialFunction(SpecialFunction.Name.ToString)
                ?.let { fn ->
                    return withActiveReentry { interp -> unwrapAnnotated(fn.call(interp, this, emptyList())) as String }
                }
        }
        return "${clazz!!.fullQualifiedName}()"
    }

    override fun convertToString(): String {
        return convertToString(isCallCustomFunction = true)
    }

    override fun toString(): String = convertToString()
}
