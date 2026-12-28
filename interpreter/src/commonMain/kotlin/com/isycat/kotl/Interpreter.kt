package com.isycat.kotl

import com.isycat.kotl.error.EvaluateNullPointerException
import com.isycat.kotl.error.ExecutionLimitException
import com.isycat.kotl.error.EvaluateRuntimeException
import com.isycat.kotl.error.EvaluateTypeCastException
import com.isycat.kotl.error.IdentifierClassifier
import com.isycat.kotl.error.InterpreterInvariantError
import com.isycat.kotl.error.LimitKind
import com.isycat.kotl.error.controlflow.NormalBreakException
import com.isycat.kotl.error.controlflow.NormalContinueException
import com.isycat.kotl.error.controlflow.NormalControlFlowException
import com.isycat.kotl.error.controlflow.NormalReturnException
import com.isycat.kotl.error.controlflow.TailRecBounceException
import com.isycat.kotl.extension.emptyToNull
import com.isycat.kotl.extension.fullClassName
import com.isycat.kotl.extension.isValidIntegerLiteralAssignToByte
import com.isycat.kotl.extension.isValidIntegerLiteralAssignToLong
import com.isycat.kotl.extension.isValidIntegerLiteralAssignToShort
import com.isycat.kotl.extension.isValidUnsignedLiteralAssignToUByte
import com.isycat.kotl.extension.isValidUnsignedLiteralAssignToULong
import com.isycat.kotl.extension.isValidUnsignedLiteralAssignToUShort
import com.isycat.kotl.extension.resolveGenericParameterTypeArguments
import com.isycat.kotl.extension.resolveGenericParameterTypeToUpperBound
import com.isycat.kotl.model.ASTNode
import com.isycat.kotl.model.ActiveInvocationContext
import com.isycat.kotl.model.AnnotatedNumber
import com.isycat.kotl.model.AsOpNode
import com.isycat.kotl.model.AssignmentNode
import com.isycat.kotl.model.BinaryOpNode
import com.isycat.kotl.model.BlockNode
import com.isycat.kotl.model.BooleanNode
import com.isycat.kotl.model.BreakNode
import com.isycat.kotl.model.CallStack
import com.isycat.kotl.model.CallableNode
import com.isycat.kotl.model.CallableType
import com.isycat.kotl.model.CancellationToken
import com.isycat.kotl.model.CatchNode
import com.isycat.kotl.model.CharNode
import com.isycat.kotl.model.ClassDeclarationNode
import com.isycat.kotl.model.ClassDefinition
import com.isycat.kotl.model.ClassInstance
import com.isycat.kotl.model.ClassInstanceInitializerNode
import com.isycat.kotl.model.ClassMemberReferenceNode
import com.isycat.kotl.model.ClassModifier
import com.isycat.kotl.model.ClassParameterNode
import com.isycat.kotl.model.ClassPrimaryConstructorNode
import com.isycat.kotl.model.ClassTypeNode
import com.isycat.kotl.model.ConstFoldedValue
import com.isycat.kotl.model.ConstructorDelegationKind
import com.isycat.kotl.model.ContinueNode
import com.isycat.kotl.model.CustomFunctionDeclarationNode
import com.isycat.kotl.model.CustomFunctionDefinition
import com.isycat.kotl.model.CustomFunctionParameter
import com.isycat.kotl.model.DataType
import com.isycat.kotl.model.DoWhileNode
import com.isycat.kotl.model.DoubleNode
import com.isycat.kotl.model.FloatNode
import com.isycat.kotl.model.UIntNode
import com.isycat.kotl.model.ULongNode
import com.isycat.kotl.model.ElvisOpNode
import com.isycat.kotl.model.EnumEntryNode
import com.isycat.kotl.model.ExceptionValue
import com.isycat.kotl.model.ExecutionEnvironment
import com.isycat.kotl.model.ExecutionInvocation
import com.isycat.kotl.model.ExtensionProperty
import com.isycat.kotl.model.ForNode
import com.isycat.kotl.model.FunctionCallArgumentNode
import com.isycat.kotl.model.FunctionCallNode
import com.isycat.kotl.model.FunctionCallResult
import com.isycat.kotl.model.FunctionDeclarationNode
import com.isycat.kotl.model.FunctionModifier
import com.isycat.kotl.model.FunctionType
import com.isycat.kotl.model.FunctionTypeNode
import com.isycat.kotl.model.FunctionValueParameterModifier
import com.isycat.kotl.model.FunctionValueParameterNode
import com.isycat.kotl.model.IfNode
import com.isycat.kotl.model.ImportDirectiveNode
import com.isycat.kotl.model.IndexOpNode
import com.isycat.kotl.model.InfixFunctionCallNode
import com.isycat.kotl.model.IntegerNode
import com.isycat.kotl.model.KotlinFileNode
import com.isycat.kotl.model.LabelNode
import com.isycat.kotl.model.LambdaLiteralNode
import com.isycat.kotl.model.LambdaValue
import com.isycat.kotl.model.ListValue
import com.isycat.kotl.model.LongNode
import com.isycat.kotl.model.ModuleProgramNode
import com.isycat.kotl.model.NavigationNode
import com.isycat.kotl.model.NullNode
import com.isycat.kotl.model.SecondaryConstructorNode
import com.isycat.kotl.model.PackageHeaderNode
import com.isycat.kotl.model.CallableReferenceNode
import com.isycat.kotl.model.DeclarationsNode
import com.isycat.kotl.model.DestructuringDeclarationNode
import com.isycat.kotl.model.DelegatedValue
import com.isycat.kotl.model.PrimitiveIteratorClass
import com.isycat.kotl.model.IteratorClass
import com.isycat.kotl.model.argumentParameters
import com.isycat.kotl.model.varargIndexOf
import com.isycat.kotl.model.KPropertyNode
import com.isycat.kotl.model.KPropertyValue
import com.isycat.kotl.model.RuntimeValueAccessor
import com.isycat.kotl.model.ObjectType
import com.isycat.kotl.model.PairValue
import com.isycat.kotl.model.PrimitiveType
import com.isycat.kotl.model.PrimitiveTypeName
import com.isycat.kotl.model.PropertyAccessorsNode
import com.isycat.kotl.model.PropertyDeclarationNode
import com.isycat.kotl.model.PropertyModifier
import com.isycat.kotl.model.ReturnNode
import com.isycat.kotl.model.RunHandle
import com.isycat.kotl.model.RuntimeValue
import com.isycat.kotl.model.RuntimeValueDelegate
import com.isycat.kotl.model.RuntimeValueHolder
import com.isycat.kotl.model.ScopeType
import com.isycat.kotl.model.ScriptNode
import com.isycat.kotl.model.SourcePosition
import com.isycat.kotl.model.SpecialFunction
import com.isycat.kotl.model.StringLiteralNode
import com.isycat.kotl.model.StringNode
import com.isycat.kotl.model.SymbolTable
import com.isycat.kotl.model.ThrowNode
import com.isycat.kotl.model.ThrowableValue
import com.isycat.kotl.model.TrustMode
import com.isycat.kotl.model.TryNode
import com.isycat.kotl.model.TypeAliasDeclarationNode
import com.isycat.kotl.model.TypeNode
import com.isycat.kotl.model.TypeParameterNode
import com.isycat.kotl.model.UnaryOpNode
import com.isycat.kotl.model.UNIT_TYPE
import com.isycat.kotl.model.UninitializedValue
import com.isycat.kotl.model.UnitType
import com.isycat.kotl.model.UserTypeAliasDefinition
import com.isycat.kotl.model.ValueNode
import com.isycat.kotl.model.ValueParameterDeclarationNode
import com.isycat.kotl.model.VariableReferenceNode
import com.isycat.kotl.model.WhenConditionNode
import com.isycat.kotl.model.WhenEntryNode
import com.isycat.kotl.model.WhenNode
import com.isycat.kotl.model.WhenSubjectNode
import com.isycat.kotl.model.WhileNode
import com.isycat.kotl.model.compareKotlValues
import com.isycat.kotl.model.definitionOf
import com.isycat.kotl.model.describeValueType
import com.isycat.kotl.model.isHostFatalError
import com.isycat.kotl.model.isUnsignedNumber
import com.isycat.kotl.model.isValueCompatibleWithType
import com.isycat.kotl.model.kotlToString
import com.isycat.kotl.model.literalOf
import com.isycat.kotl.model.numberDec
import com.isycat.kotl.model.numberDiv
import com.isycat.kotl.model.numberIeeeEquals
import com.isycat.kotl.model.numberIeeeRelational
import com.isycat.kotl.model.numberInc
import com.isycat.kotl.model.numberMinus
import com.isycat.kotl.model.numberPlus
import com.isycat.kotl.model.numberRem
import com.isycat.kotl.model.numberTimes
import com.isycat.kotl.model.numberUnaryMinus
import com.isycat.kotl.model.numberUnaryPlus
import com.isycat.kotl.model.runtimeTypeOf
import com.isycat.kotl.model.unsignedDec
import com.isycat.kotl.model.unsignedDiv
import com.isycat.kotl.model.unsignedInc
import com.isycat.kotl.model.unsignedMinus
import com.isycat.kotl.model.unsignedPlus
import com.isycat.kotl.model.unsignedRem
import com.isycat.kotl.model.unsignedTimes
import com.isycat.kotl.model.unwrapAnnotated
import com.isycat.kotl.model.utf8ByteLength
import com.isycat.kotl.util.ClassMemberResolver

/**
 * Evaluates [rootNode], analysed with [executionEnvironment]. [literals] gives numbers for literals by the offset where the
 * source writes them, in place of the values parsed: a script whose literals alone changed runs again on the tree already
 * parsed and checked, as long as the literals whose value the analysis read ([SemanticAnalyzer.literalsRead]) keep theirs.
 *
 * Making an interpreter registers every class, function and property of its environment. One interpreter can run every
 * program made from the same library with [ExecutionEnvironment.forProgram], one run at a time: see [reset].
 */
open class Interpreter(
    rootNode: ASTNode,
    executionEnvironment: ExecutionEnvironment,
    literals: Map<Int, Number> = emptyMap(),
) {
    var rootNode: ASTNode = rootNode
        private set

    var executionEnvironment: ExecutionEnvironment = executionEnvironment
        private set

    private var literals: Map<Int, Number> = literals
    private var hasLiteralOverrides: Boolean = literals.isNotEmpty()


    internal val callStack = CallStack()
    internal var globalScope = callStack.currentSymbolTable()
        private set

    private val companionInstances = mutableMapOf<String, ClassInstance>()
    private var anyParentSingleton: ClassInstance? = null
    private val tailRecBounceSingleton = TailRecBounceException()
    private val unlabeledBreakSingleton = NormalBreakException("")
    private val unlabeledContinueSingleton = NormalContinueException("")
    private val returnExceptionPool = ArrayList<NormalReturnException>(4)

    private fun getOrCreateAnyParent(): ClassInstance {
        anyParentSingleton?.let { return it }
        val builtin = callStack.builtinScope()
        val anyClazz = builtin.findClassDef("Any", isThisScopeOnly = true)!!
        return ClassInstance(builtin, "Any", anyClazz, emptyList()).also {
            anyParentSingleton = it
        }
    }

    private fun acquireReturnException(returnToAddress: String, returnToLabel: String, value: Any?): NormalReturnException {
        for (i in 0 until returnExceptionPool.size) {
            val ex = returnExceptionPool[i]
            if (!ex.inFlight) {
                ex.returnToAddress = returnToAddress
                ex.returnToLabel = returnToLabel
                ex.value = value
                ex.inFlight = true
                return ex
            }
        }
        val ex = NormalReturnException(returnToAddress, returnToLabel, value)
        ex.inFlight = true
        if (returnExceptionPool.size < 8) {
            returnExceptionPool.add(ex)
        }
        return ex
    }

    private fun releaseReturnException(ex: NormalReturnException): Any? {
        val v = ex.value
        ex.value = Unit
        ex.returnToAddress = ""
        ex.returnToLabel = ""
        ex.inFlight = false
        return v
    }

    private fun clearControlFlowPools() {
        tailRecBounceSingleton.clearRefs()
        for (i in 0 until returnExceptionPool.size) {
            val ex = returnExceptionPool[i]
            ex.value = Unit
            ex.returnToAddress = ""
            ex.returnToLabel = ""
            ex.inFlight = false
        }
    }

    private var activeHostReceiverRaw: Any? = null
    private var activeHostArgsRaw: List<Any?> = emptyList()

    /** Source position of the literal receiver during a host function or extension-property call, or `null` if computed. */
    val receiverLiteral: SourcePosition? get() = literalOf(activeHostReceiverRaw)

    /** Source position of literal argument [index] during a host function or constructor call, or `null` if computed. */
    fun argumentLiteral(index: Int): SourcePosition? =
        if (index in activeHostArgsRaw.indices) literalOf(activeHostArgsRaw[index]) else null

    /** Exact host definition attached to the receiver during a host call, or `null` if computed or absent. */
    val receiverDefinition: Any? get() = definitionOf(activeHostReceiverRaw)

    /** Exact host definition attached to argument [index] during a host call, or `null` if computed or absent. */
    fun argumentDefinition(index: Int): Any? =
        if (index in activeHostArgsRaw.indices) definitionOf(activeHostArgsRaw[index]) else null

    /** Returns an opaque annotated value carrying [definition] through variables and generic calls until computed with. */
    fun withDefinition(value: Double, definition: Any?): Any =
        if (definition == null) value else AnnotatedNumber(value, definition = definition)

    /** Returns an opaque annotated numeric value carrying [definition] until computed with. */
    fun withDefinition(value: Number, definition: Any?): Any =
        if (definition == null) value else AnnotatedNumber(value, definition = definition)

    /** Reads the value of property [name] in the current scope as a plain Kotlin value. */
    fun property(name: String): Any? = symbolTable().findPropertyByDeclaredName(name)

    /** Returns the source literal position of property [name], or `null` if computed. */
    fun propertyLiteral(name: String): SourcePosition? = literalOf(symbolTable().findRawPropertyByDeclaredName(name))

    /** Returns the host-attached exact definition of property [name], or `null` if absent or computed. */
    fun propertyDefinition(name: String): Any? = definitionOf(symbolTable().findRawPropertyByDeclaredName(name))

    internal fun invokeHostFunction(
        def: CustomFunctionDefinition,
        receiver: Any?,
        arguments: List<Any?>,
        typeArguments: Map<String, DataType>,
    ): Any? {
        val prevRecv = activeHostReceiverRaw
        val prevArgs = activeHostArgsRaw
        activeHostReceiverRaw = receiver
        activeHostArgsRaw = arguments
        return try {
            val unwrappedRecv = unwrapAnnotated(receiver)
            var needsUnwrap = false
            for (i in arguments.indices) {
                if (arguments[i] is AnnotatedNumber) {
                    needsUnwrap = true
                    break
                }
            }
            val unwrappedArgs = if (needsUnwrap) List(arguments.size) { unwrapAnnotated(arguments[it]) } else arguments
            def.executable(this, unwrappedRecv, unwrappedArgs, typeArguments)
        } finally {
            activeHostReceiverRaw = prevRecv
            activeHostArgsRaw = prevArgs
        }
    }

    internal fun <R> invokeHostConstructor(
        callArguments: Array<Any?>,
        block: (Array<Any?>) -> R,
    ): R {
        val prevRecv = activeHostReceiverRaw
        val prevArgs = activeHostArgsRaw
        activeHostReceiverRaw = null
        activeHostArgsRaw = callArguments.asList()
        return try {
            var needsUnwrap = false
            for (i in callArguments.indices) {
                if (callArguments[i] is AnnotatedNumber) {
                    needsUnwrap = true
                    break
                }
            }
            val unwrapped = if (needsUnwrap) Array(callArguments.size) { unwrapAnnotated(callArguments[it]) } else callArguments
            block(unwrapped)
        } finally {
            activeHostReceiverRaw = prevRecv
            activeHostArgsRaw = prevArgs
        }
    }

    internal fun invokeHostGlobalGetter(getter: (Interpreter) -> Any?): Any? {
        val prevRecv = activeHostReceiverRaw
        val prevArgs = activeHostArgsRaw
        activeHostReceiverRaw = null
        activeHostArgsRaw = emptyList()
        return try {
            getter(this)
        } finally {
            activeHostReceiverRaw = prevRecv
            activeHostArgsRaw = prevArgs
        }
    }

    internal fun invokeHostGlobalSetter(value: Any?, setter: (Interpreter, Any?) -> Unit) {
        val prevRecv = activeHostReceiverRaw
        val prevArgs = activeHostArgsRaw
        activeHostReceiverRaw = null
        activeHostArgsRaw = listOf(value)
        try {
            setter(this, unwrapAnnotated(value))
        } finally {
            activeHostReceiverRaw = prevRecv
            activeHostArgsRaw = prevArgs
        }
    }

    private fun primitiveClassOf(subject: Any?): ClassDefinition? {
        val v = unwrapAnnotated(subject)
        if (v == null || v === Unit || v is RuntimeValue) return null
        return (runtimeTypeOf(v, symbolTable()) as? PrimitiveType)?.clazz
    }

    internal fun getOrCreateCompanionInstance(clazz: ClassDefinition, position: SourcePosition = SourcePosition.NONE): ClassInstance {
        companionInstances[clazz.fullQualifiedName]?.let { return it }
        callStack.push("companion/${clazz.fullQualifiedName}", ScopeType.ClassInitializer, position)
        return try {
            constructClassInstance(emptyArray(), position, emptyArray(), clazz)
        } catch (e: Throwable) {
            companionInstances.remove(clazz.fullQualifiedName)
            throw e
        } finally {
            callStack.pop(ScopeType.ClassInitializer)
        }
    }

    internal var runHandle: RunHandle = RunHandle(this)
        private set

    internal var activeInvocation: ExecutionInvocation? = null
        private set

    /** The active invocation context while an evaluation is running, or null when idle. */
    val currentInvocation: ExecutionInvocation? get() = activeInvocation

    /** Fast check for stdlib/host adapters to skip bookkeeping on completely unlimited trusted runs. */
    val isMetered: Boolean
        get() {
            val inv = activeInvocation ?: return !executionEnvironment.policy.isRuntimeUnlimited
            return !inv.policy.isRuntimeUnlimited || inv.state.cancellationToken != null
        }

    fun chargeHostWork(units: Long = 1L, position: SourcePosition = providedCallPosition) {
        activeInvocation?.chargeHostWork(units, position)
    }

    fun chargeAllocation(count: Long, elementBytes: Long, headerBytes: Long = 32L, position: SourcePosition = providedCallPosition) {
        activeInvocation?.chargeAllocation(count, elementBytes, headerBytes, position)
    }

    fun chargeAllocationWithLength(
        totalLength: Long,
        addedCount: Long,
        elementBytes: Long,
        headerBytes: Long = 0L,
        position: SourcePosition = providedCallPosition,
    ) {
        activeInvocation?.chargeAllocationWithLength(totalLength, addedCount, elementBytes, headerBytes, position)
    }

    fun checkCollectionLength(length: Long, position: SourcePosition = providedCallPosition) {
        activeInvocation?.checkCollectionLength(length, position)
    }

    fun chargeOutput(text: String, position: SourcePosition = providedCallPosition) {
        activeInvocation?.chargeOutputBytes(utf8ByteLength(text), position)
    }

    fun checkExecutionAllowed(position: SourcePosition = providedCallPosition) {
        activeInvocation?.checkNotAborted(position)
    }

    /** Verifies that a host-retained [value] still belongs to an active (non-reset/non-revoked) interpreter run. */
    fun checkHandleActive(value: Any?, position: SourcePosition = providedCallPosition) {
        val handle = (unwrapAnnotated(value) as? ClassInstance)?.runHandle ?: return
        verifyHandleActive(handle, position)
    }

    /** Returns a guard checking that the current interpreter run has not been reset or revoked. */
    fun captureActiveRunGuard(): () -> Unit {
        val handle = runHandle
        return { verifyHandleActive(handle, providedCallPosition) }
    }

    internal fun verifyHandleActive(handle: RunHandle, position: SourcePosition) {
        if (!handle.isActive) {
            val msg = "cannot invoke handle after its interpreter run was reset or revoked"
            (activeInvocation ?: ActiveInvocationContext.current())?.abort(LimitKind.REVOKED_HANDLE, msg, position)
                ?: throw ExecutionLimitException(msg, position, LimitKind.REVOKED_HANDLE)
        }
    }

    /**
     * Executes [block] on this interpreter for a handle/callback reentry, checking revocation and binding
     * any active outer invocation (narrowed with this interpreter's policy) onto [activeInvocation] so
     * cross-interpreter reentry can never escape metering, deadlines, or sandbox ceilings.
     */
    internal fun <R> runReentry(handle: RunHandle?, position: SourcePosition, block: () -> R): R {
        if (handle != null) {
            verifyHandleActive(handle, position)
        }
        val outer = ActiveInvocationContext.current() ?: activeInvocation
        if (outer != null) {
            outer.checkNotAborted(position)
            outer.chargeHostWork(1L, position)
            if (activeInvocation === outer && outer.policy.isNoWiderThan(executionEnvironment.policy)) {
                return block()
            }
            val prev = activeInvocation
            val scoped = outer.enterReentry(executionEnvironment.policy, position)
            activeInvocation = scoped
            return try {
                block()
            } catch (e: ExecutionLimitException) {
                scoped.recordAbort(e)
                throw e
            } finally {
                scoped.finishReentry()
                activeInvocation = prev
            }
        }
        if (executionEnvironment.policy.trustMode == TrustMode.SANDBOXED) {
            throw ExecutionLimitException(
                "reentry into sandboxed user code outside an active invocation is forbidden",
                position,
                LimitKind.REENTRY,
            )
        }
        return block()
    }

    private var activeEvalCount: Int = 0

    /** Revokes all object/lambda handles produced by the current or previous run. */
    fun revokeHandles() {
        runHandle.revoke()
        runHandle = RunHandle(this)
        anyParentSingleton = null
    }

    /**
     * Runs [block] inside a metered invocation context bound to this interpreter so a host can safely
     * inspect or invoke callbacks/methods returned by a sandboxed run.
     */
    fun <R> withInvocation(cancellationToken: CancellationToken? = null, block: () -> R): R {
        val prev = activeInvocation
        val inv = ExecutionInvocation.enter(this, executionEnvironment.policy, cancellationToken)
        activeInvocation = inv
        activeEvalCount++
        return try {
            block()
        } catch (e: ExecutionLimitException) {
            inv.recordAbort(e)
            throw e
        } finally {
            activeEvalCount--
            if (activeEvalCount == 0) {
                clearControlFlowPools()
            }
            inv.finish(this)
            activeInvocation = prev
        }
    }

    /**
     * Produces a bounded, non-reentrant string snapshot of [value] without calling user-defined
     * `toString()`, `equals()`, getters, or lazy initializers. Bounded by depth, per-collection items,
     * total visited nodes, and total output characters to prevent exponential DAG blowups.
     */
    fun snapshot(
        value: Any?,
        maxDepth: Int = 8,
        maxItems: Int = 64,
        maxNodes: Int = 256,
        maxChars: Int = 4096,
    ): String {
        val sb = StringBuilder()
        var nodesLeft = maxNodes.coerceAtLeast(1)
        val charLimit = maxChars.coerceAtLeast(16)

        fun appendBounded(text: String): Boolean {
            val remaining = charLimit - sb.length
            if (remaining <= 0) return false
            if (text.length <= remaining) {
                sb.append(text)
                return true
            }
            sb.append(text, 0, remaining)
            return false
        }

        fun render(rawVal: Any?, depth: Int) {
            if (sb.length >= charLimit) return
            if (nodesLeft <= 0) {
                appendBounded("<truncated>")
                return
            }
            nodesLeft--
            val v = unwrapAnnotated(rawVal)
            when {
                depth > maxDepth -> appendBounded("<max-depth>")
                v == null -> appendBounded("null")
                v === Unit -> appendBounded("Unit")
                v is LambdaValue -> appendBounded("Lambda()")
                v is ClassInstance -> {
                    val className = v.clazz?.fullQualifiedName ?: "Object"
                    val holder = v as? com.isycat.kotl.model.KotlinValueHolder<*>
                    if (holder != null) {
                        when (val raw = holder.value) {
                            is List<*> -> {
                                appendBounded("[")
                                var count = 0
                                for (item in raw) {
                                    if (sb.length >= charLimit || nodesLeft <= 0) {
                                        appendBounded(", <truncated>")
                                        break
                                    }
                                    if (count >= maxItems) {
                                        appendBounded(", ...")
                                        break
                                    }
                                    if (count > 0) appendBounded(", ")
                                    render(item, depth + 1)
                                    count++
                                }
                                appendBounded("]")
                            }
                            is Set<*> -> {
                                appendBounded("[")
                                var count = 0
                                for (item in raw) {
                                    if (sb.length >= charLimit || nodesLeft <= 0) {
                                        appendBounded(", <truncated>")
                                        break
                                    }
                                    if (count >= maxItems) {
                                        appendBounded(", ...")
                                        break
                                    }
                                    if (count > 0) appendBounded(", ")
                                    render(item, depth + 1)
                                    count++
                                }
                                appendBounded("]")
                            }
                            is Map<*, *> -> {
                                appendBounded("{")
                                var count = 0
                                for ((k, mv) in raw.entries) {
                                    if (sb.length >= charLimit || nodesLeft <= 0) {
                                        appendBounded(", <truncated>")
                                        break
                                    }
                                    if (count >= maxItems) {
                                        appendBounded(", ...")
                                        break
                                    }
                                    if (count > 0) appendBounded(", ")
                                    render(k, depth + 1)
                                    appendBounded("=")
                                    render(mv, depth + 1)
                                    count++
                                }
                                appendBounded("}")
                            }
                            is ByteArray -> appendBounded("ByteArray(size=${raw.size})")
                            is ShortArray -> appendBounded("ShortArray(size=${raw.size})")
                            is IntArray -> appendBounded("IntArray(size=${raw.size})")
                            is LongArray -> appendBounded("LongArray(size=${raw.size})")
                            is FloatArray -> appendBounded("FloatArray(size=${raw.size})")
                            is DoubleArray -> appendBounded("DoubleArray(size=${raw.size})")
                            is BooleanArray -> appendBounded("BooleanArray(size=${raw.size})")
                            is CharArray -> appendBounded("CharArray(size=${raw.size})")
                            is Array<*> -> appendBounded("Array(size=${raw.size})")
                            else -> appendBounded("$className(...)")
                        }
                    } else {
                        appendBounded("$className()")
                    }
                }
                v is List<*> -> {
                    appendBounded("[")
                    var count = 0
                    for (item in v) {
                        if (sb.length >= charLimit || nodesLeft <= 0) {
                            appendBounded(", <truncated>")
                            break
                        }
                        if (count >= maxItems) {
                            appendBounded(", ...")
                            break
                        }
                        if (count > 0) appendBounded(", ")
                        render(item, depth + 1)
                        count++
                    }
                    appendBounded("]")
                }
                v is Set<*> -> {
                    appendBounded("[")
                    var count = 0
                    for (item in v) {
                        if (sb.length >= charLimit || nodesLeft <= 0) {
                            appendBounded(", <truncated>")
                            break
                        }
                        if (count >= maxItems) {
                            appendBounded(", ...")
                            break
                        }
                        if (count > 0) appendBounded(", ")
                        render(item, depth + 1)
                        count++
                    }
                    appendBounded("]")
                }
                v is Map<*, *> -> {
                    appendBounded("{")
                    var count = 0
                    for ((k, mv) in v.entries) {
                        if (sb.length >= charLimit || nodesLeft <= 0) {
                            appendBounded(", <truncated>")
                            break
                        }
                        if (count >= maxItems) {
                            appendBounded(", ...")
                            break
                        }
                        if (count > 0) appendBounded(", ")
                        render(k, depth + 1)
                        appendBounded("=")
                        render(mv, depth + 1)
                        count++
                    }
                    appendBounded("}")
                }
                else -> {
                    val s = kotlToString(v, isCallCustomFunction = false)
                    if (s.length > 256) {
                        appendBounded(s.substring(0, 256))
                        appendBounded("...")
                    } else {
                        appendBounded(s)
                    }
                }
            }
        }
        render(value, 0)
        return sb.toString()
    }

    init {
        val classes = mutableListOf<ClassDefinition>()
        executionEnvironment.getBuiltinClasses(globalScope).forEach {
            it.attachToInterpreter(this) // make "ObjectType" resolvable
            callStack.provideBuiltinClass(it)
            classes += it
        }
        callStack.builtinScope().init()
        declareGlobalProperties()
        executionEnvironment.getBuiltinFunctions(globalScope).forEach {
            callStack.provideBuiltinFunction(it)
        }
        executionEnvironment.getExtensionProperties(globalScope).forEach {
            callStack.provideBuiltinExtensionProperty(it)
        }
        globalScope.init()
        classes.forEach { // do this again after registering functions again to make the post-resolution logic works
            it.attachToInterpreter(this)
        }
        callStack.builtinScope().openTypeCache()
    }

    private fun declareGlobalProperties() {
        executionEnvironment.forEachGlobalProperty {
            val accessor = it.createInterpreterAccessor(this)
            globalScope.putPropertyHolder(it.transformedName!!, it.isMutable, accessor)
        }
    }

    /**
     * Prepares a new run of the tree, with [literals] in place of the values parsed. The script's own declarations,
     * its step count and its call stack start afresh; what the environment registered when this interpreter was made
     * is kept, so a run costs only its evaluation rather than registering every class and function again.
     */
    fun reset(literals: Map<Int, Number> = emptyMap()) = reset(rootNode, executionEnvironment, literals)

    /**
     * Prepares a run of [rootNode], a program analysed with [executionEnvironment], with [literals] in place of the values
     * parsed. The program must come from the same library as the one this interpreter was made for (both environments
     * made by one library's [ExecutionEnvironment.forProgram]), whose classes, functions and properties stay registered;
     * the program's own declarations, globals, step count and call stack start afresh.
     */
    fun reset(rootNode: ASTNode, executionEnvironment: ExecutionEnvironment, literals: Map<Int, Number> = emptyMap()) {
        if (activeEvalCount > 0) {
            val msg = "cannot reset an interpreter while it has an active evaluation"
            (activeInvocation ?: ActiveInvocationContext.current())?.abort(LimitKind.REENTRY, msg, providedCallPosition)
                ?: throw ExecutionLimitException(msg, providedCallPosition, LimitKind.REENTRY)
        }
        if (activeInvocation != null) {
            activeInvocation!!.abort(
                LimitKind.REENTRY,
                "cannot reset an interpreter while it has an active evaluation",
                providedCallPosition,
            )
        }
        if (executionEnvironment !== this.executionEnvironment) {
            val library = this.executionEnvironment.builtinsForAnalysis
            require(library != null && executionEnvironment.builtinsForAnalysis === library) {
                "an interpreter runs only programs made from the library it was made for"
            }
            require(this.executionEnvironment.surfaceFingerprint == executionEnvironment.surfaceFingerprint) {
                "an interpreter cannot switch to an environment with a different authority surface"
            }
            if (!executionEnvironment.policy.isNoWiderThan(this.executionEnvironment.policy)) {
                throw ExecutionLimitException(
                    "an interpreter cannot reset to a wider sandbox policy",
                    SourcePosition.NONE,
                    LimitKind.POLICY_DENIED,
                )
            }
        }
        runHandle.revoke()
        runHandle = RunHandle(this)
        this.rootNode = rootNode
        this.executionEnvironment = executionEnvironment
        this.literals = literals
        this.hasLiteralOverrides = literals.isNotEmpty()
        steps = 0
        providedCallPosition = SourcePosition.NONE
        companionInstances.clear()
        anyParentSingleton = null
        clearControlFlowPools()
        globalScope = callStack.resetGlobalScope()
        declareGlobalProperties()
        globalScope.init()
    }

    fun symbolTable() = callStack.currentSymbolTable()

    private var steps = 0L

    /**
     * Where the source writes the call to a function or extension property the embedding application provides, while
     * that call runs: its code reads it on entry, to say where a failure it reports comes from.
     */
    var providedCallPosition: SourcePosition = SourcePosition.NONE
        private set

    internal fun evalBlockChecked(block: BlockNode): Any? = (block as ASTNode).eval()

    fun ASTNode.eval(): Any? {
        val inv = activeInvocation
        if (inv != null) {
            inv.enterNode(position)
            return try {
                evalNode()
            } catch (failure: Throwable) {
                if (failure is ExecutionLimitException) {
                    inv.recordAbort(failure)
                    throw failure
                }
                if (failure is NormalControlFlowException || failure is InterpreterInvariantError || isHostFatalError(failure)) {
                    throw failure
                }
                throw thrownByScript(failure) ?: failure
            } finally {
                inv.exitEvaluator()
            }
        }
        if (!executionEnvironment.policy.isRuntimeUnlimited && ++steps > executionEnvironment.limits.steps) {
            throw ExecutionLimitException("the script ran for more than ${executionEnvironment.limits.steps} steps", position, LimitKind.STEPS)
        }
        return try {
            evalNode()
        } catch (failure: Throwable) {
            if (failure is ExecutionLimitException || failure is NormalControlFlowException || failure is InterpreterInvariantError || isHostFatalError(failure)) {
                throw failure
            }
            throw thrownByScript(failure) ?: failure
        }
    }

    private fun standardScriptExceptionName(failure: Throwable): String? = when (failure) {
        is ArithmeticException -> "ArithmeticException"
        is IndexOutOfBoundsException -> "IndexOutOfBoundsException"
        is NoSuchElementException -> "NoSuchElementException"
        is IllegalArgumentException -> "IllegalArgumentException"
        is IllegalStateException -> "IllegalStateException"
        is ClassCastException -> "ClassCastException"
        is NullPointerException -> "NullPointerException"
        is UnsupportedOperationException -> "UnsupportedOperationException"
        is ConcurrentModificationException -> "ConcurrentModificationException"
        is NotImplementedError -> "NotImplementedError"
        else -> null
    }

    /**
     * A failure a Kotlin program meets as it runs, as a division by zero, an index out of range or a failed `require`,
     * met where this node runs: the script's own exception there, as it is in Kotlin. Any other failure is not the
     * script's, and passes as it is.
     */
    private fun ASTNode.thrownByScript(failure: Throwable): EvaluateRuntimeException? {
        val standardName = standardScriptExceptionName(failure) ?: return null
        val effectivePolicy = activeInvocation?.policy ?: executionEnvironment.policy
        val displayName = if (effectivePolicy.sanitizeHostExceptions) standardName else failure::class.simpleName
        // A call fails where its name is written: `first` in `list.first()`.
        val place = (this as? FunctionCallNode)?.function?.let { (it as? NavigationNode)?.member?.position ?: it.position } ?: position
        val stacktrace = callStack.getStacktrace(place)
        return EvaluateRuntimeException(
            stacktrace = stacktrace,
            error = ThrowableValue(symbolTable(), failure.message, null, stacktrace, displayName),
        )
    }

    private fun ASTNode.evalNode(): Any? {
        return when (this) {
            is VariableReferenceNode -> this.eval()
            is IntegerNode -> this.eval()
            is BinaryOpNode -> this.eval()
            is NavigationNode -> this.eval()
            is FunctionCallNode -> this.eval()
            is AssignmentNode -> this.eval()
            is UnaryOpNode -> this.eval()
            is BlockNode -> this.eval()
            is IfNode -> this.eval()
            is DoubleNode -> this.eval()
            is LongNode -> this.eval()
            is BooleanNode -> this.eval()
            is StringLiteralNode -> this.eval()
            is ReturnNode -> this.eval()
            is WhileNode -> this.eval()
            is ForNode -> this.eval()
            is IndexOpNode -> this.eval()
            is PropertyDeclarationNode -> this.eval()
            is StringNode -> this.eval()
            is LambdaLiteralNode -> this.eval()
            is NullNode -> this.eval()
            is ElvisOpNode -> this.eval()
            is InfixFunctionCallNode -> this.eval()
            is WhenNode -> this.eval()
            is AsOpNode -> this.eval()
            is CharNode -> this.eval()
            is FloatNode -> this.eval()
            is UIntNode -> this.eval()
            is ULongNode -> this.eval()
            is BreakNode -> this.eval()
            is ContinueNode -> this.eval()
            is DoWhileNode -> this.eval()
            is TryNode -> this.eval()
            is ThrowNode -> this.eval()
            is ValueNode -> this.eval()
            is DestructuringDeclarationNode -> {
                holder.eval()
                parts.forEach { it.eval() }
                Unit
            }
            is DeclarationsNode -> {
                nodes.forEach { it.eval() }
                Unit
            }
            is CallableReferenceNode -> this.eval()
            is FunctionDeclarationNode -> this.eval()
            is ClassDeclarationNode -> this.eval()
            is TypeAliasDeclarationNode -> this.eval()
            is KPropertyNode -> KPropertyValue(name, symbolTable())
            is ScriptNode -> this.eval()
            is ModuleProgramNode -> this.eval()
            is SecondaryConstructorNode -> Unit
            is PackageHeaderNode, is ImportDirectiveNode, is KotlinFileNode -> Unit
            is TypeNode -> throw UnsupportedOperationException()
            is FunctionValueParameterNode -> throw UnsupportedOperationException()
            is FunctionCallArgumentNode -> throw UnsupportedOperationException()
            is ClassInstanceInitializerNode -> TODO()
            is ClassParameterNode -> TODO()
            is ClassPrimaryConstructorNode -> TODO()
            is ClassMemberReferenceNode -> TODO()
            is PropertyAccessorsNode -> TODO()
            is TypeParameterNode -> TODO()
            is CatchNode -> TODO()
            is WhenConditionNode -> TODO()
            is WhenEntryNode -> TODO()
            is WhenSubjectNode -> TODO()
            is LabelNode -> TODO()
            is EnumEntryNode -> TODO()
            is ValueParameterDeclarationNode -> TODO()
        }
    }

    /** Runs every statement in order; the script's value is its last statement's, as a lambda's is. */
    fun ModuleProgramNode.eval(): Any? {
        // Two-pass class registration supports mutually referencing top-level classes and enums with properties.
        val deferredClassProperties = mutableListOf<Triple<ClassDeclarationNode, ClassDefinition, List<PropertyDeclarationNode>>>()
        for (i in declarationNodes.indices) {
            val decl = declarationNodes[i]
            if (decl is ClassDeclarationNode) {
                val (clazz, props) = decl.eval(deferMemberProperties = true, deferredExtraClasses = deferredClassProperties)
                deferredClassProperties += Triple(decl, clazz, props)
            } else {
                decl.eval()
            }
        }
        for ((_, clazz, props) in deferredClassProperties) {
            val scope = clazz.currentScope ?: callStack.currentSymbolTable()
            for (prop in props) {
                clazz.addProperty(scope, prop)
            }
        }
        for ((decl, clazz, _) in deferredClassProperties) {
            if (ClassModifier.enum in decl.modifiers) {
                clazz.enumValues = decl.enumEntries.associate {
                    val instance = it.call!!.eval() as ClassInstance
                    it.name to instance
                }
            }
        }
        for (i in orderedTopLevelInitializers.indices) {
            orderedTopLevelInitializers[i].eval()
        }
        return if (entryExpression != null) entryExpression.eval() else Unit
    }

    fun TypeAliasDeclarationNode.eval(): Any? {
        val st = callStack.currentSymbolTable()
        val def = UserTypeAliasDefinition(
            name = name,
            fullQualifiedName = fullQualifiedName,
            typeParameters = typeParameters,
            targetType = targetType,
            declaringScope = st,
            visibility = visibility,
        )
        st.putUserTypeAlias(fullQualifiedName, def)
        if (fullQualifiedName == name) {
            st.putUserTypeAlias(name, def)
        }
        return Unit
    }

    fun CallableReferenceNode.eval(): Any? {
        val capturedRef = boundReceiverCapturedRef
        val boundVal: Any? = if (capturedRef != null) boundReceiver!!.eval() else UninitializedValue
        val lambdaVal = lambda!!.eval() as LambdaValue
        if (capturedRef != null && boundVal !== UninitializedValue) {
            lambdaVal.symbolRefs.putPropertyHolder(capturedRef, false, RuntimeValueHolder(runtimeTypeOf(boundVal, symbolTable()), false, boundVal))
        }
        return lambdaVal
    }

    private fun constFoldedToRuntimeValue(folded: ConstFoldedValue): Any = when (folded) {
        is ConstFoldedValue.ConstByte -> folded.value
        is ConstFoldedValue.ConstShort -> folded.value
        is ConstFoldedValue.ConstInt -> folded.value
        is ConstFoldedValue.ConstLong -> folded.value
        is ConstFoldedValue.ConstFloat -> folded.value
        is ConstFoldedValue.ConstDouble -> folded.value
        is ConstFoldedValue.ConstUByte -> folded.value
        is ConstFoldedValue.ConstUShort -> folded.value
        is ConstFoldedValue.ConstUInt -> folded.value
        is ConstFoldedValue.ConstULong -> folded.value
        is ConstFoldedValue.ConstBoolean -> folded.value
        is ConstFoldedValue.ConstChar -> folded.value
        is ConstFoldedValue.ConstString -> folded.value
    }

    fun ScriptNode.eval(): Any? = nodes.fold<ASTNode, Any?>(Unit) { _, node -> node.eval() }

    private fun isReferentiallyEqual(r1: Any?, r2: Any?): Boolean {
        val a = unwrapAnnotated(r1)
        val b = unwrapAnnotated(r2)
        return when {
            a === b -> true
            a == null || b == null -> a === b
            a === Unit || b === Unit -> a === b
            a is ClassInstance || b is ClassInstance -> a === b
            a is LambdaValue || b is LambdaValue -> a === b
            else -> a == b
        }
    }

    fun BinaryOpNode.eval(): Any? {
        if (hasFunctionCall == true) {
            val result = call!!.eval()
            return when (operator) {
                ">" -> (unwrapAnnotated(result) as Int) > 0
                ">=" -> (unwrapAnnotated(result) as Int) >= 0
                "<" -> (unwrapAnnotated(result) as Int) < 0
                "<=" -> (unwrapAnnotated(result) as Int) <= 0
                else -> result
            }
        }

        return when (operator) {
            "+" -> {
                val r1 = unwrapAnnotated(node1.eval())
                val r2 = unwrapAnnotated(node2.eval())
                if (r1 is Int && r2 is Int) {
                    r1 + r2
                } else if (r1 is Double && r2 is Double) {
                    r1 + r2
                } else if (r1 is String || r1 == null || r2 is String || r2 == null) {
                    val s1 = kotlToString(r1)
                    val s2 = kotlToString(r2)
                    activeInvocation?.chargeAllocation(s1.length.toLong() + s2.length.toLong(), 2L, 40L, position)
                    s1 + s2
                } else if (r1 is Char && r2 is Int) {
                    r1 + r2
                } else if (isUnsignedNumber(r1) && isUnsignedNumber(r2)) {
                    unsignedPlus(r1, r2)
                } else {
                    numberPlus(r1 as Number, r2 as Number)
                }
            }
            "-" -> {
                val r1 = unwrapAnnotated(node1.eval())
                val r2 = unwrapAnnotated(node2.eval())
                if (r1 is Int && r2 is Int) {
                    r1 - r2
                } else if (r1 is Double && r2 is Double) {
                    r1 - r2
                } else if (r1 is Char && r2 is Char) {
                    r1 - r2
                } else if (r1 is Char && r2 is Int) {
                    r1 - r2
                } else if (isUnsignedNumber(r1) && isUnsignedNumber(r2)) {
                    unsignedMinus(r1!!, r2!!)
                } else {
                    numberMinus(r1 as Number, r2 as Number)
                }
            }
            "*" -> {
                val r1 = unwrapAnnotated(node1.eval())
                val r2 = unwrapAnnotated(node2.eval())
                if (r1 is Int && r2 is Int) r1 * r2
                else if (r1 is Double && r2 is Double) r1 * r2
                else if (isUnsignedNumber(r1) && isUnsignedNumber(r2)) unsignedTimes(r1!!, r2!!)
                else numberTimes(r1 as Number, r2 as Number)
            }
            "/" -> {
                val r1 = unwrapAnnotated(node1.eval())
                val r2 = unwrapAnnotated(node2.eval())
                if (r1 is Int && r2 is Int) {
                    if (r2 == 0) throw ArithmeticException("Division by zero")
                    r1 / r2
                } else if (r1 is Double && r2 is Double) {
                    r1 / r2
                } else if (isUnsignedNumber(r1) && isUnsignedNumber(r2)) unsignedDiv(r1!!, r2!!)
                else numberDiv(r1 as Number, r2 as Number)
            }
            "%" -> {
                val r1 = unwrapAnnotated(node1.eval())
                val r2 = unwrapAnnotated(node2.eval())
                if (r1 is Int && r2 is Int) {
                    if (r2 == 0) throw ArithmeticException("Division by zero")
                    r1 % r2
                } else if (r1 is Double && r2 is Double) {
                    r1 % r2
                } else if (isUnsignedNumber(r1) && isUnsignedNumber(r2)) unsignedRem(r1!!, r2!!)
                else numberRem(r1 as Number, r2 as Number)
            }

            "<", "<=", ">", ">=" -> {
                val r1 = unwrapAnnotated(node1.eval())
                val r2 = unwrapAnnotated(node2.eval())
                if (r1 is Int && r2 is Int) {
                    when (operator) {
                        "<" -> r1 < r2
                        "<=" -> r1 <= r2
                        ">" -> r1 > r2
                        else -> r1 >= r2
                    }
                } else if (r1 is Double && r2 is Double) {
                    when (operator) {
                        "<" -> r1 < r2
                        "<=" -> r1 <= r2
                        ">" -> r1 > r2
                        else -> r1 >= r2
                    }
                } else if (r1 is Number && r2 is Number) {
                    numberIeeeRelational(operator, r1, r2)
                } else {
                    val cmp = compareKotlValues(r1, r2)
                    when (operator) {
                        "<" -> cmp < 0
                        "<=" -> cmp <= 0
                        ">" -> cmp > 0
                        else -> cmp >= 0
                    }
                }
            }
            "==" -> {
                val r1 = unwrapAnnotated(node1.eval())
                val r2 = unwrapAnnotated(node2.eval())
                if (r1 is Int && r2 is Int) {
                    return r1 == r2
                }
                if (isIeeeEquality && r1 is Number && r2 is Number) {
                    return numberIeeeEquals(r1, r2)
                }
                if (r1 is ClassInstance) {
                    r1.clazz!!.getSpecialFunction(SpecialFunction.Name.Equals)?.let { func ->
                        logD { "equals($r1, $r2)" }
                        return func.call(interpreter = this@Interpreter, subject = r1, arguments = listOf(r2))
                    }
                }
                return r1 == r2
            }
            "!=" -> {
                val r1 = unwrapAnnotated(node1.eval())
                val r2 = unwrapAnnotated(node2.eval())
                if (r1 is Int && r2 is Int) {
                    return r1 != r2
                }
                if (isIeeeEquality && r1 is Number && r2 is Number) {
                    return !numberIeeeEquals(r1, r2)
                }
                if (r1 is ClassInstance) {
                    r1.clazz!!.getSpecialFunction(SpecialFunction.Name.Equals)?.let { func ->
                        logD { "!equals($r1, $r2)" }
                        return !(unwrapAnnotated(func.call(interpreter = this@Interpreter, subject = r1, arguments = listOf(r2))) as Boolean)
                    }
                }
                return r1 != r2
            }
            "===" -> {
                val r1 = node1.eval()
                val r2 = node2.eval()
                isReferentiallyEqual(r1, r2)
            }
            "!==" -> {
                val r1 = node1.eval()
                val r2 = node2.eval()
                !isReferentiallyEqual(r1, r2)
            }

            "||" -> {
                val a = unwrapAnnotated(node1.eval()) as Boolean
                if (a) true else unwrapAnnotated(node2.eval()) as Boolean
            }
            "&&" -> {
                val a = unwrapAnnotated(node1.eval()) as Boolean
                if (!a) false else unwrapAnnotated(node2.eval()) as Boolean
            }

            else -> throw UnsupportedOperationException()
        }
    }

    /** [value], keeping the position of the literal [operand] when it is one: `-2.5` is still a number written in the source. */
    private fun signedLiteral(value: Number, operand: ASTNode?): Any {
        val literal = when (operand) {
            is IntegerNode -> operand.position
            is LongNode -> operand.position
            is FloatNode -> operand.position
            is DoubleNode -> operand.position
            else -> return value
        }
        return AnnotatedNumber(value, literal = literal)
    }

    fun UnaryOpNode.eval(): Any? {
        if (operator == "post++" || operator == "pre++" || operator == "post--" || operator == "pre--") {
            val isPre = operator[1] == 'r'
            val isInc = operator[operator.length - 1] == '+'
            fun computeNext(current: Any?): Any? {
                if (call != null) {
                    return call!!.evalOnEvaluatedSubject(current)
                }
                return when (val raw = unwrapAnnotated(current)) {
                    is Int -> if (isInc) raw + 1 else raw - 1
                    is Number -> if (isInc) numberInc(raw) else numberDec(raw)
                    is UByte, is UShort, is UInt, is ULong -> if (isInc) unsignedInc(raw) else unsignedDec(raw)
                    is Char -> if (isInc) raw + 1 else raw - 1
                    else -> throw UnsupportedOperationException("Cannot apply `$operator` to ${describeValueType(raw)}")
                }
            }
            return when (val target = node!!) {
                is VariableReferenceNode -> {
                    if (target.ownerRef == null && call == null && target.type !is ClassTypeNode &&
                        !(target.variableName.length > 10 && target.variableName[0] == 'c' &&
                            (target.variableName.startsWith("companion/") || target.variableName.startsWith("companion-self/")))
                    ) {
                        val refName = target.transformedRefName ?: target.variableName
                        val holder = if (target.isGlobal) {
                            globalScope.getPropertyHolderOrNull(refName, isThisScopeOnly = true)
                        } else {
                            callStack.currentSymbolTable().getPropertyHolderOrNull(refName)
                        }
                        if (holder != null) {
                            val oldVal = holder.read()
                            val newVal = computeNext(oldVal)
                            holder.assign(value = newVal)
                            return if (isPre) newVal else oldVal
                        }
                    }
                    val oldVal = target.eval()
                    val newVal = computeNext(oldVal)
                    target.write(newVal)
                    if (isPre) newVal else oldVal
                }
                is IndexOpNode -> {
                    val arrVal = target.subject.eval()
                    val idxVals = target.arguments.map { it.eval() }
                    val idxMap = idxVals.mapIndexed { i, v -> i to v }.toMap()
                    val oldVal = target.call!!.evalOnEvaluatedSubject(arrVal, idxMap)
                    val newVal = computeNext(oldVal)
                    indexAssignCall!!.evalOnEvaluatedSubject(arrVal, idxMap + (idxVals.size to newVal))
                    if (isPre) newVal else oldVal
                }
                is NavigationNode -> {
                    if (target.resolvedPackageTarget != null) {
                        val oldVal = target.resolvedPackageTarget!!.eval()
                        val newVal = computeNext(oldVal)
                        target.resolvedPackageTarget!!.write(newVal)
                        if (isPre) newVal else oldVal
                    } else {
                        val objVal = target.subject.eval().let { target.resolveSuperKeyword(it) }
                        val oldVal = target.readOnEvaluatedSubject(objVal)
                        val newVal = computeNext(oldVal)
                        target.writeOnEvaluatedSubject(objVal, newVal)
                        if (isPre) newVal else oldVal
                    }
                }
                else -> throw UnsupportedOperationException()
            }
        }
        call?.let { return it.eval() }
        val result = node!!.eval()
        if (operator == "!!") {
            if (result == null) {
                throw EvaluateNullPointerException(callStack.currentSymbolTable(), callStack.getStacktrace(position))
            }
            return result
        }
        return when (val raw = unwrapAnnotated(result)) {
            is Number -> when (operator) {
                "+" -> signedLiteral(numberUnaryPlus(raw), node)
                "-" -> signedLiteral(numberUnaryMinus(raw), node)
                else -> throw UnsupportedOperationException()
            }

            is Boolean -> {
                when (operator) {
                    "!" -> !raw
                    else -> throw UnsupportedOperationException()
                }
            }
            else -> TODO()
        }
    }

    private fun isCoercibleNumericLiteralNode(node: ASTNode): Boolean = when (node) {
        is IntegerNode, is UIntNode -> true
        is UnaryOpNode -> node.node is IntegerNode && (node.operator == "+" || node.operator == "-")
        else -> false
    }

    /** Evaluates an integer literal directly into an annotated `Long` when coerced to `Long`, preserving 64-bit literal overrides. */
    private fun evalCoercedLongLiteral(node: ASTNode): Any? = when (node) {
        is IntegerNode -> {
            val overridden = if (hasLiteralOverrides) literals[node.position.index]?.toLong() ?: node.value.toLong() else node.value.toLong()
            AnnotatedNumber(overridden, literal = node.position)
        }
        is UnaryOpNode -> (node.node as? IntegerNode)?.let { lit ->
            val raw = if (hasLiteralOverrides) literals[lit.position.index]?.toLong() ?: lit.value.toLong() else lit.value.toLong()
            when (node.operator) {
                "+" -> AnnotatedNumber(raw, literal = lit.position)
                "-" -> AnnotatedNumber(-raw, literal = lit.position)
                else -> null
            }
        }
        else -> null
    }

    private fun extractSignedLiteralLong(node: ASTNode, evaluated: Any?): Long = when (node) {
        is IntegerNode -> if (hasLiteralOverrides) literals[node.position.index]?.toLong() ?: node.value.toLong() else node.value.toLong()
        is UnaryOpNode -> (node.node as? IntegerNode)?.let { lit ->
            val v = if (hasLiteralOverrides) literals[lit.position.index]?.toLong() ?: lit.value.toLong() else lit.value.toLong()
            if (node.operator == "-") -v else v
        } ?: (unwrapAnnotated(evaluated) as Int).toLong()
        else -> (unwrapAnnotated(evaluated) as Int).toLong()
    }

    private fun coerceByteLiteralAtRuntime(node: ASTNode, evaluated: Any?, declared: DataType): Byte {
        val raw = extractSignedLiteralLong(node, evaluated)
        if (raw !in Byte.MIN_VALUE.toLong()..Byte.MAX_VALUE.toLong()) {
            throw RuntimeException("The integer value $raw cannot be assigned to a Byte due to out of range")
        }
        return raw.toByte()
    }

    private fun coerceShortLiteralAtRuntime(node: ASTNode, evaluated: Any?): Short {
        val raw = extractSignedLiteralLong(node, evaluated)
        if (raw !in Short.MIN_VALUE.toLong()..Short.MAX_VALUE.toLong()) {
            throw RuntimeException("The integer value $raw cannot be assigned to a Short due to out of range")
        }
        return raw.toShort()
    }

    private fun coerceNumericLiteralAtRuntime(node: ASTNode, evaluated: Any?, declared: DataType): Any? = when {
        isValidIntegerLiteralAssignToByte(node, declared) -> coerceByteLiteralAtRuntime(node, evaluated, declared)
        isValidIntegerLiteralAssignToShort(node, declared) -> coerceShortLiteralAtRuntime(node, evaluated)
        isValidUnsignedLiteralAssignToUByte(node, declared) -> {
            val v = unwrapAnnotated(evaluated) as UInt
            if (v > UByte.MAX_VALUE.toUInt()) throw RuntimeException("The unsigned value $v cannot be assigned to a UByte due to out of range")
            v.toUByte()
        }
        isValidUnsignedLiteralAssignToUShort(node, declared) -> {
            val v = unwrapAnnotated(evaluated) as UInt
            if (v > UShort.MAX_VALUE.toUInt()) throw RuntimeException("The unsigned value $v cannot be assigned to a UShort due to out of range")
            v.toUShort()
        }
        isValidUnsignedLiteralAssignToULong(node, declared) -> {
            val v = unwrapAnnotated(evaluated) as UInt
            val pos = (node as? UIntNode)?.position
            if (pos != null) AnnotatedNumber(v.toULong(), literal = pos) else v.toULong()
        }
        else -> evaluated
    }

    fun PropertyDeclarationNode.eval() {
        val symbolTable = callStack.currentSymbolTable()
        extension?.let { extension ->
            extension.getter.eval()
            extension.setter?.eval()
            symbolTable.declareExtensionProperty(position, extension.property.transformedName!!, extension.property)
            return
        }
        val name = transformedRefName!!
        if (PropertyModifier.lateinit in modifiers) {
            val declared = symbolTable.assertToDataType(type)
            symbolTable.putRuntimePropertyHolder(
                name,
                RuntimeValueHolder(declared, isMutable = isMutable, value = UninitializedValue, isLateinit = true, propertyName = this.name),
            )
            return
        }
        delegation?.let { delegation ->
            delegation.holder.eval()
            delegation.assigned?.eval()
            val type = symbolTable.assertToDataType(type)
            symbolTable.putRuntimePropertyHolder(name, object : RuntimeValueAccessor {
                override val type: DataType = type

                override fun read(interpreter: Interpreter?): Any? = delegation.getValue.eval()

                override fun assign(interpreter: Interpreter?, value: Any?) {
                    val assigned = delegation.assigned ?: throw RuntimeException("Property `${this@eval.name}` is a val")
                    symbolTable.assign(assigned.transformedRefName!!, value)
                    delegation.setValue!!.eval()
                }
            })
            return
        }
        if (accessors != null) {
            val declared = symbolTable.assertToDataType(type)
            val backingHolder = if (hasBackingField) {
                val initVal: Any? = if (initialValue != null) {
                    val evaluated: Any? = if (isValidIntegerLiteralAssignToLong(initialValue, declared)) {
                        evalCoercedLongLiteral(initialValue) ?: initialValue.eval()
                    } else {
                        initialValue.eval()
                    }
                    coerceNumericLiteralAtRuntime(initialValue, evaluated, declared)
                } else UninitializedValue
                RuntimeValueHolder(declared, isMutable = isMutable, value = initVal)
            } else null
            val extraHolders: Map<String, RuntimeValueAccessor> = if (backingHolder != null && backingFieldTransformedName != null) {
                mapOf(backingFieldTransformedName!! to backingHolder)
            } else emptyMap()
            symbolTable.putRuntimePropertyHolder(name, RuntimeValueDelegate(
                type = declared,
                reader = { _ ->
                    if (accessors.getter != null) {
                        evalFunctionCallValue(
                            arguments = EMPTY_ARGS,
                            typeArguments = EMPTY_TYPE_NODES,
                            callPosition = position,
                            functionNode = accessors.getter,
                            extraScopeParameters = emptyMap(),
                            extraTypeResolutions = emptyList(),
                            extraPropertyHolders = extraHolders,
                        )
                    } else if (backingHolder != null) {
                        backingHolder.read()
                    } else {
                        throw RuntimeException("Getter for `${this@eval.name}` is not declared")
                    }
                },
                writer = { _, value ->
                    if (accessors.setter != null) {
                        evalFunctionCallValue(
                            arguments = arrayOf(value),
                            typeArguments = EMPTY_TYPE_NODES,
                            callPosition = position,
                            functionNode = accessors.setter,
                            extraScopeParameters = emptyMap(),
                            extraTypeResolutions = emptyList(),
                            extraPropertyHolders = extraHolders,
                        )
                    } else if (backingHolder != null) {
                        backingHolder.assign(value = value)
                    } else {
                        throw RuntimeException("Setter for `${this@eval.name}` is not declared")
                    }
                },
            ))
            return
        }
        if (foldedConstValue != null) {
            val declared = symbolTable.assertToDataType(type)
            symbolTable.declareAndAssignProperty(position, name, declared, isMutable, constFoldedToRuntimeValue(foldedConstValue!!))
            return
        }
        if (initialValue != null) {
            val declared = symbolTable.assertToDataType(type)
            val isCoercible = isCoercibleNumericLiteralNode(initialValue)
            var value: Any? = if (isCoercible && isValidIntegerLiteralAssignToLong(initialValue, declared)) {
                evalCoercedLongLiteral(initialValue) ?: initialValue.eval()
            } else {
                initialValue.eval()
            }
            if (isCoercible) {
                value = coerceNumericLiteralAtRuntime(initialValue, value, declared)
            }
            symbolTable.declareAndAssignProperty(position, name, declared, isMutable, value)
        } else {
            symbolTable.declareProperty(position, name, type, isMutable)
        }
    }

    private fun readOwnerReceiver(ownerName: String, position: SourcePosition): Any? {
        if (ownerName.length > 10 && ownerName[0] == 'c') {
            if (ownerName.startsWith("companion/")) {
                val compFqn = ownerName.removePrefix("companion/")
                val compClazz = symbolTable().findClassDef(compFqn)
                    ?: throw RuntimeException("Companion class `$compFqn` not found")
                return getOrCreateCompanionInstance(compClazz, position)
            }
            if (ownerName.startsWith("companion-self/")) {
                val compFqn = ownerName.removePrefix("companion-self/")
                val compClazz = symbolTable().findClassDef(compFqn)
                    ?: throw RuntimeException("Companion class `$compFqn` not found")
                return getOrCreateCompanionInstance(compClazz, position)
            }
        }
        return callStack.currentSymbolTable().read(ownerName)
    }

    private fun readExtensionPropertyOnSubject(
        obj: Any?,
        memberName: String,
        extRefName: String,
        operator: String,
        position: SourcePosition,
    ): Any? {
        val st = symbolTable()
        val objType = runtimeTypeOf(obj, st)
        val extensionProperty = st.findExtensionProperty(extRefName)
            ?: throw RuntimeException("Extension property `$memberName` on receiver `${objType.nameWithNullable}` could not be found")

        if (obj == null && !extensionProperty.receiverType!!.isNullable) {
            if (operator == ".") {
                throw EvaluateNullPointerException(callStack.currentSymbolTable(), callStack.getStacktrace(position))
            } else if (operator == "?.") {
                return null
            }
        }

        val typeArgumentsMap = extensionProperty.typeArgumentsMap(objType)
        val getter = extensionProperty.getter
            ?: throw RuntimeException("Extension property `$memberName` getter not found")
        if (extensionProperty.isScriptExtension) {
            return getter(this@Interpreter, obj, typeArgumentsMap)
        }
        val prevCallPos = providedCallPosition
        val prevRecv = activeHostReceiverRaw
        val prevArgs = activeHostArgsRaw
        activeHostReceiverRaw = obj
        activeHostArgsRaw = emptyList()
        return try {
            providedCallPosition = position
            getter(this@Interpreter, unwrapAnnotated(obj), typeArgumentsMap)
        } finally {
            providedCallPosition = prevCallPos
            activeHostReceiverRaw = prevRecv
            activeHostArgsRaw = prevArgs
        }
    }

    private fun writeExtensionPropertyOnSubject(
        subject: Any?,
        extRefName: String,
        value: Any?,
        position: SourcePosition,
    ) {
        val st = symbolTable()
        val extensionProperty = st.findExtensionProperty(extRefName)
            ?: throw RuntimeException("Extension property `$extRefName` not found")
        val typeArgumentsMap = extensionProperty.typeArgumentsMap(runtimeTypeOf(subject, st))
        val setter = extensionProperty.setter ?: throw RuntimeException("Setter not found")
        if (extensionProperty.isScriptExtension) {
            setter(this@Interpreter, subject, value, typeArgumentsMap)
            return
        }
        val prevCallPos = providedCallPosition
        val prevRecv = activeHostReceiverRaw
        val prevArgs = activeHostArgsRaw
        activeHostReceiverRaw = subject
        activeHostArgsRaw = listOf(value)
        try {
            providedCallPosition = position
            setter(
                this@Interpreter,
                unwrapAnnotated(subject),
                unwrapAnnotated(value),
                typeArgumentsMap,
            )
        } finally {
            providedCallPosition = prevCallPos
            activeHostReceiverRaw = prevRecv
            activeHostArgsRaw = prevArgs
        }
    }

    protected fun ASTNode.write(value: Any?) {
        when (this) {
            is VariableReferenceNode -> {
                val owner = this.ownerRef
                if (owner != null) {
                    val subjectVal = readOwnerReceiver(owner.ownerRefName, position)
                    val extRef = owner.extensionPropertyRef
                    if (extRef != null) {
                        writeExtensionPropertyOnSubject(subjectVal, extRef, value, position)
                    } else {
                        (subjectVal as ClassInstance).assignByDeclaredName(this@Interpreter, variableName, value)
                    }
                } else if (isGlobal) {
                    globalScope.assign(this.transformedRefName ?: this.variableName, value)
                } else {
                    callStack.currentSymbolTable().assign(this.transformedRefName ?: this.variableName, value)
                }
            }

            is NavigationNode -> {
                resolvedPackageTarget?.let { target ->
                    target.write(value)
                    return
                }
                val subject = this.subject.eval()
                    .let { resolveSuperKeyword(it) }
                writeOnEvaluatedSubject(subject, value)
            }

            else -> throw UnsupportedOperationException()
        }
    }

    private fun NavigationNode.writeOnEvaluatedSubject(subject: Any?, value: Any?) {
        if (transformedRefName != null) { // extension property
            writeExtensionPropertyOnSubject(subject, transformedRefName!!, value, position)
            return
        }
        if (this.subject is VariableReferenceNode && this.subject.variableName == "super" && this.subject.superQualifier != null) {
            val qualClazz = symbolTable().findClassDef(this.subject.type!!.transformedRefName ?: this.subject.type!!.name)
            if (qualClazz != null && qualClazz.isInterface) {
                val accessor = qualClazz.findMemberPropertyCustomAccessor(member.name)
                if (accessor?.setter != null) {
                    evalClassMemberAnyFunctionCall(position, subject, accessor.setter, arrayOf(value))
                    return
                }
            }
        }
        val obj = subject as ClassInstance
        obj.assignByDeclaredName(
            interpreter = this@Interpreter,
            declaredName = (this.member as ClassMemberReferenceNode).name,
            value = value,
        )
    }

    private fun NavigationNode.readOnEvaluatedSubject(obj: Any?): Any? {
        if (memberType == NavigationNode.MemberType.Companion && companionClassFqn != null) {
            val compClazz = symbolTable().findClassDef(companionClassFqn!!)
                ?: throw RuntimeException("Companion class `$companionClassFqn` not found")
            return getOrCreateCompanionInstance(compClazz, position)
        }
        if (memberType == NavigationNode.MemberType.Extension && transformedRefName != null) {
            val st = symbolTable()
            val objType = runtimeTypeOf(obj, st)
            val extensionProperty = st.findExtensionProperty(transformedRefName!!)
                ?: throw RuntimeException("Extension property `${member.name}` on receiver `${objType.nameWithNullable}` could not be found")

            if (obj == null && !extensionProperty.receiverType!!.isNullable) {
                if (operator == ".") {
                    throw EvaluateNullPointerException(callStack.currentSymbolTable(), callStack.getStacktrace(position))
                } else if (operator == "?.") {
                    return null
                }
            }

            val typeArgumentsMap = extensionProperty.typeArgumentsMap(objType)
            extensionProperty.getter?.let { getter ->
                if (extensionProperty.isScriptExtension) {
                    return getter(this@Interpreter, obj, typeArgumentsMap)
                }
                val prevCallPos = providedCallPosition
                val prevRecv = activeHostReceiverRaw
                val prevArgs = activeHostArgsRaw
                activeHostReceiverRaw = obj
                activeHostArgsRaw = emptyList()
                return try {
                    providedCallPosition = position
                    getter(this@Interpreter, unwrapAnnotated(obj), typeArgumentsMap)
                } finally {
                    providedCallPosition = prevCallPos
                    activeHostReceiverRaw = prevRecv
                    activeHostArgsRaw = prevArgs
                }
            }
        }
        if (memberType == NavigationNode.MemberType.Enum) {
            val compClazz = (obj as ClassInstance).clazz!!
            val originalClassName = compClazz.enclosingClassFqn ?: compClazz.fullQualifiedName.removeSuffix(".Companion")
            val enumClazz = symbolTable().findClassDef(originalClassName)
                ?: throw RuntimeException("Cannot find class $originalClassName")
            if (ClassModifier.enum !in enumClazz.modifiers) {
                throw RuntimeException("Class `$originalClassName` is not an enum class")
            }
            return enumClazz.enumValues[member.name]
                ?: throw RuntimeException("No such enum `${member.name}` in class `$originalClassName`")
        }

        if (obj == null) {
            if (operator == "?.") {
                return null
            }
            throw EvaluateNullPointerException(callStack.currentSymbolTable(), callStack.getStacktrace(position))
        }
        val ci = obj as? ClassInstance
            ?: throw RuntimeException("Cannot access member `${member.name}` for type `${runtimeTypeOf(obj, symbolTable()).nameWithNullable}`")

        // Handle qualified `super<InterfaceName>.prop` directly against the qualified interface's default getter
        if (subject is VariableReferenceNode && subject.variableName == "super" && subject.superQualifier != null) {
            val qualClazz = symbolTable().findClassDef(subject.type!!.transformedRefName ?: subject.type!!.name)
            if (qualClazz != null && qualClazz.isInterface) {
                val accessor = qualClazz.findMemberPropertyCustomAccessor(member.name)
                if (accessor?.getter != null) {
                    return evalClassMemberAnyFunctionCall(position, ci, accessor.getter, EMPTY_ARGS)
                }
            }
        }

        return ci.readByDeclaredName(interpreter = this@Interpreter, declaredName = member.name)
    }

    private fun FunctionCallNode.evalOnDirectSubject(
        subjectValue: Any?,
        memberName: String,
        replaceArguments: Map<Int, Any?> = emptyMap(),
    ): Any? {
        when (callableType) {
            CallableType.ClassMemberFunction -> {
                if (subjectValue == null) {
                    throw EvaluateNullPointerException(callStack.currentSymbolTable(), callStack.getStacktrace(position))
                }
                if (subjectValue is ClassInstance) {
                    if (isSamDispatch(subjectValue, functionRefName!!, memberName)) {
                        return evalSamMethodCall(subjectValue, subjectValue.clazz!!.samMethod!!, subjectValue.samLambda!!, replaceArguments = replaceArguments)
                    }
                    val fn = subjectValue.clazz!!.findMemberFunctionByTransformedName(functionRefName!!)
                    if (fn != null) {
                        return evalClassMemberAnyFunctionCall(
                            subject = subjectValue,
                            function = fn,
                            replaceArguments = replaceArguments,
                        )
                    }
                } else {
                    primitiveClassOf(subjectValue)?.findMemberFunctionByTransformedName(functionRefName!!)?.let { fn ->
                        return evalClassMemberAnyFunctionCall(subjectValue, fn, replaceArguments = replaceArguments)
                    }
                }
            }
            CallableType.ExtensionFunction -> {
                val fn = resolveExtensionFunction()
                    ?: throw RuntimeException("Analysed function $functionRefName not found")
                if (subjectValue == null &&
                    !fn.receiver!!.resolveGenericParameterTypeToUpperBound(fn.extraTypeParameters + fn.typeParameters, isResolveRootOnly = true).isNullable
                ) {
                    throw EvaluateNullPointerException(callStack.currentSymbolTable(), callStack.getStacktrace(position))
                }
                return evalClassMemberAnyFunctionCall(
                    subject = subjectValue,
                    function = fn,
                    replaceArguments = replaceArguments,
                )
            }
            else -> {}
        }
        throw RuntimeException("Class Function `$memberName` not found")
    }

    private fun FunctionCallNode.evalOnEvaluatedSubject(
        subjectValue: Any?,
        evaluatedArgs: Map<Int, Any?> = emptyMap(),
    ): Any? {
        val nav = function as NavigationNode
        if (subjectValue == null && nav.operator == "?.") {
            return null
        }
        when (callableType) {
            CallableType.ClassMemberFunction -> {
                if (subjectValue == null) {
                    throw EvaluateNullPointerException(callStack.currentSymbolTable(), callStack.getStacktrace(position))
                }
                (subjectValue as? ClassInstance)
                    ?.let { nav.resolveSuperKeyword(it) as? ClassInstance }
                    ?.let { instance ->
                        if (isSamDispatch(instance, functionRefName!!, nav.member.name)) {
                            return evalSamMethodCall(instance, instance.clazz!!.samMethod!!, instance.samLambda!!, replaceArguments = evaluatedArgs)
                        }
                        val fn = instance.clazz!!.findMemberFunctionByTransformedName(functionRefName!!)
                        if (fn != null) {
                            val actualSubject = if (isSpecialFunction == true) instance else subjectValue
                            return evalClassMemberAnyFunctionCall(
                                subject = actualSubject,
                                function = fn,
                                replaceArguments = evaluatedArgs,
                            )
                        }
                    }
                primitiveClassOf(subjectValue)
                    ?.findMemberFunctionByTransformedName(functionRefName!!)
                    ?.let { fn ->
                        return evalClassMemberAnyFunctionCall(subjectValue, fn, replaceArguments = evaluatedArgs)
                    }
            }
            CallableType.ExtensionFunction -> {
                val fn = resolveExtensionFunction()
                    ?: throw RuntimeException("Analysed function $functionRefName not found")
                if (subjectValue == null &&
                    !fn.receiver!!.resolveGenericParameterTypeToUpperBound(fn.extraTypeParameters + fn.typeParameters, isResolveRootOnly = true).isNullable
                ) {
                    throw EvaluateNullPointerException(callStack.currentSymbolTable(), callStack.getStacktrace(position))
                }
                (subjectValue as? ClassInstance)
                    ?.let { nav.resolveSuperKeyword(it) as? ClassInstance }
                    ?.let { instance ->
                        val actualSubject = if (isSpecialFunction == true) instance else subjectValue
                        return evalClassMemberAnyFunctionCall(
                            subject = actualSubject,
                            function = fn,
                            replaceArguments = evaluatedArgs,
                        )
                    }
                return evalClassMemberAnyFunctionCall(subjectValue, fn, replaceArguments = evaluatedArgs)
            }
            else -> {}
        }
        throw RuntimeException("Class Function `${nav.member.name}` not found")
    }

    fun NavigationNode.resolveSuperKeyword(subjectValue: Any?): Any? {
        // a hack to resolve the "super" keyword. See documentation
        if (subject is VariableReferenceNode && subject.variableName == "super") {
            if (subject.superQualifier != null) {
                val qualClazz = symbolTable().findClassDef(subject.type!!.transformedRefName ?: subject.type!!.name)
                if (qualClazz != null && qualClazz.isInterface) {
                    return subjectValue
                }
            }
            if ((subjectValue as ClassInstance).parentInstance != null) {
                var instance: ClassInstance? = subjectValue
                val typeOfSuper = subject.type!!
                val superFqn = typeOfSuper.transformedRefName ?: typeOfSuper.name
                while (instance != null && instance.clazz!!.fullQualifiedName != superFqn) {
                    instance = instance.parentInstance
                }
                if (instance != null) return instance
            }
        }
        return subjectValue
    }

    private fun applyCompoundOp(operator: String, existingRaw: Any?, rhsRaw: Any?, position: SourcePosition): Any? {
        val existing = unwrapAnnotated(existingRaw)
        val rhs = unwrapAnnotated(rhsRaw)
        return when (operator) {
            "+=" -> {
                if (existing is Int && rhs is Int) {
                    existing + rhs
                } else if (existing is Double && rhs is Double) {
                    existing + rhs
                } else if (existing is String || existing == null) {
                    val s1 = kotlToString(existing)
                    val s2 = kotlToString(rhs)
                    activeInvocation?.chargeAllocation(s1.length.toLong() + s2.length.toLong(), 2L, 40L, position)
                    s1 + s2
                } else if (existing is Char && rhs is Int) {
                    existing + rhs
                } else if (isUnsignedNumber(existing)) {
                    unsignedPlus(existing!!, rhs!!)
                } else {
                    numberPlus(existing as Number, rhs as Number)
                }
            }
            "-=" -> if (existing is Int && rhs is Int) {
                existing - rhs
            } else if (existing is Double && rhs is Double) {
                existing - rhs
            } else if (existing is Char && rhs is Int) {
                existing - rhs
            } else if (isUnsignedNumber(existing)) {
                unsignedMinus(existing!!, rhs!!)
            } else {
                numberMinus(existing as Number, rhs as Number)
            }
            "*=" -> if (existing is Int && rhs is Int) existing * rhs
                else if (existing is Double && rhs is Double) existing * rhs
                else if (isUnsignedNumber(existing)) unsignedTimes(existing!!, rhs!!)
                else numberTimes(existing as Number, rhs as Number)
            "/=" -> if (existing is Int && rhs is Int) {
                if (rhs == 0) throw ArithmeticException("Division by zero")
                existing / rhs
            } else if (existing is Double && rhs is Double) {
                existing / rhs
            } else if (isUnsignedNumber(existing)) unsignedDiv(existing!!, rhs!!)
                else numberDiv(existing as Number, rhs as Number)
            "%=" -> if (existing is Int && rhs is Int) {
                if (rhs == 0) throw ArithmeticException("Division by zero")
                existing % rhs
            } else if (existing is Double && rhs is Double) {
                existing % rhs
            } else if (isUnsignedNumber(existing)) unsignedRem(existing!!, rhs!!)
                else numberRem(existing as Number, rhs as Number)
            else -> throw UnsupportedOperationException()
        }
    }

    fun AssignmentNode.eval() {
        if (subject is NavigationNode && subject.operator == "?.") {
            throw UnsupportedOperationException("?: on left side of assignment is not supported")
        }

        // Strict left-to-right single evaluation of receiver and index expressions!
        when (subject) {
            is VariableReferenceNode -> {
                if (operator == "=") {
                    val result = value.eval()
                    val finalResult = if (isCoercibleNumericLiteralNode(value)) {
                        val targetType = subject.declaredType()
                        if (targetType isPrimitiveTypeOf PrimitiveTypeName.Long && unwrapAnnotated(result) !is Long && isValidIntegerLiteralAssignToLong(value, targetType)) {
                            evalCoercedLongLiteral(value) ?: result
                        } else {
                            coerceNumericLiteralAtRuntime(value, result, targetType)
                        }
                    } else {
                        result
                    }
                    subject.write(finalResult)
                    return
                }
                if (wholeFunctionCall == null && preAssignFunctionCall == null && subject.ownerRef == null &&
                    subject.type !is ClassTypeNode &&
                    !(subject.variableName.length > 10 && subject.variableName[0] == 'c' &&
                        (subject.variableName.startsWith("companion/") || subject.variableName.startsWith("companion-self/")))
                ) {
                    val refName = subject.transformedRefName ?: subject.variableName
                    val holder = if (subject.isGlobal) {
                        globalScope.getPropertyHolderOrNull(refName, isThisScopeOnly = true)
                    } else {
                        callStack.currentSymbolTable().getPropertyHolderOrNull(refName)
                    }
                    if (holder != null) {
                        val existing = holder.read()
                        val rhsVal = value.eval()
                        val newVal = applyCompoundOp(operator, existing, rhsVal, position)
                        holder.assign(value = newVal)
                        return
                    }
                }
                val existing = subject.eval()
                val rhsVal = value.eval()
                wholeFunctionCall?.let { func ->
                    func.evalOnEvaluatedSubject(existing, mapOf(0 to rhsVal))
                    return
                }
                val newVal = preAssignFunctionCall?.evalOnEvaluatedSubject(existing, mapOf(0 to rhsVal))
                    ?: applyCompoundOp(operator, existing, rhsVal, position)
                subject.write(newVal)
            }

            is NavigationNode -> {
                if (subject.resolvedPackageTarget != null) {
                    val target = subject.resolvedPackageTarget!!
                    if (operator == "=") {
                        val rhsVal = value.eval()
                        val finalVal = if (isCoercibleNumericLiteralNode(value)) {
                            val targetType = subject.declaredType()
                            if (targetType isPrimitiveTypeOf PrimitiveTypeName.Long && unwrapAnnotated(rhsVal) !is Long && isValidIntegerLiteralAssignToLong(value, targetType)) {
                                evalCoercedLongLiteral(value) ?: rhsVal
                            } else {
                                coerceNumericLiteralAtRuntime(value, rhsVal, targetType)
                            }
                        } else {
                            rhsVal
                        }
                        target.write(finalVal)
                        return
                    }
                    val existing = target.eval()
                    val rhsVal = value.eval()
                    wholeFunctionCall?.let { func ->
                        func.evalOnEvaluatedSubject(existing, mapOf(0 to rhsVal))
                        return
                    }
                    val newVal = preAssignFunctionCall?.evalOnEvaluatedSubject(existing, mapOf(0 to rhsVal))
                        ?: applyCompoundOp(operator, existing, rhsVal, position)
                    target.write(newVal)
                    return
                }
                val objVal = subject.subject.eval().let { subject.resolveSuperKeyword(it) }
                if (operator == "=") {
                    val rhsVal = value.eval()
                    val finalVal = if (isCoercibleNumericLiteralNode(value)) {
                        val targetType = subject.declaredType()
                        if (targetType isPrimitiveTypeOf PrimitiveTypeName.Long && unwrapAnnotated(rhsVal) !is Long && isValidIntegerLiteralAssignToLong(value, targetType)) {
                            evalCoercedLongLiteral(value) ?: rhsVal
                        } else {
                            coerceNumericLiteralAtRuntime(value, rhsVal, targetType)
                        }
                    } else {
                        rhsVal
                    }
                    subject.writeOnEvaluatedSubject(objVal, finalVal)
                    return
                }
                val existing = subject.readOnEvaluatedSubject(objVal)
                val rhsVal = value.eval()
                wholeFunctionCall?.let { func ->
                    func.evalOnEvaluatedSubject(existing, mapOf(0 to rhsVal))
                    return
                }
                val newVal = preAssignFunctionCall?.evalOnEvaluatedSubject(existing, mapOf(0 to rhsVal))
                    ?: applyCompoundOp(operator, existing, rhsVal, position)
                subject.writeOnEvaluatedSubject(objVal, newVal)
                return
            }

            is IndexOpNode -> {
                val arrVal = subject.subject.eval()
                val argCount = subject.arguments.size
                val argMap = HashMap<Int, Any?>(argCount + 2)
                for (i in 0 until argCount) {
                    argMap[i] = subject.arguments[i].eval()
                }
                if (operator == "=") {
                    argMap[argCount] = value.eval()
                    assignFunctionCall!!.evalOnEvaluatedSubject(arrVal, argMap)
                    return
                }
                val existing = subject.call!!.evalOnEvaluatedSubject(arrVal, argMap)
                val rhsVal = value.eval()
                wholeFunctionCall?.let { func ->
                    func.evalOnEvaluatedSubject(existing, mapOf(0 to rhsVal))
                    return
                }
                val newVal = preAssignFunctionCall?.evalOnEvaluatedSubject(existing, mapOf(0 to rhsVal))
                    ?: applyCompoundOp(operator, existing, rhsVal, position)
                argMap[argCount] = newVal
                assignFunctionCall!!.evalOnEvaluatedSubject(arrVal, argMap)
                return
            }

            else -> {
                if (operator == "=") {
                    val result = value.eval()
                    val finalResult = if (isCoercibleNumericLiteralNode(value)) {
                        val targetType = subject.declaredType()
                        if (targetType isPrimitiveTypeOf PrimitiveTypeName.Long && unwrapAnnotated(result) !is Long && isValidIntegerLiteralAssignToLong(value, targetType)) {
                            evalCoercedLongLiteral(value) ?: result
                        } else {
                            coerceNumericLiteralAtRuntime(value, result, targetType)
                        }
                    } else {
                        result
                    }
                    subject.write(finalResult)
                    return
                }
                val existing = subject.eval()
                val rhsVal = value.eval()
                wholeFunctionCall?.let { func ->
                    func.evalOnEvaluatedSubject(existing, mapOf(0 to rhsVal))
                    return
                }
                val newVal = preAssignFunctionCall?.evalOnEvaluatedSubject(existing, mapOf(0 to rhsVal))
                    ?: applyCompoundOp(operator, existing, rhsVal, position)
                subject.write(newVal)
            }
        }
    }

    fun VariableReferenceNode.eval(): Any? {
        if (isGlobal) {
            return globalScope.read(transformedRefName ?: variableName, isThisScopeOnly = true)
        }
        val owner = ownerRef
        if (owner != null) {
            val ownerName = owner.ownerRefName
            if (ownerName.length > 15 && ownerName[0] == 'c' && ownerName.startsWith("companion-self/")) {
                val compFqn = ownerName.removePrefix("companion-self/")
                val compClazz = symbolTable().findClassDef(compFqn)
                    ?: throw RuntimeException("Companion class `$compFqn` not found")
                return getOrCreateCompanionInstance(compClazz, position)
            }
            val subjectVal = readOwnerReceiver(ownerName, position)
            val extRef = owner.extensionPropertyRef
            if (extRef != null) {
                return readExtensionPropertyOnSubject(subjectVal, variableName, extRef, ".", position)
            }
            return (subjectVal as ClassInstance).readByDeclaredName(this@Interpreter, variableName)
        }
        // Synthetic companion receiver references (unqualified companion access inside enclosing class)
        if (variableName.length > 10 && variableName[0] == 'c') {
            if (variableName.startsWith("companion/")) {
                val compFqn = variableName.removePrefix("companion/")
                val compClazz = symbolTable().findClassDef(compFqn)
                    ?: throw RuntimeException("Companion class `$compFqn` not found")
                return getOrCreateCompanionInstance(compClazz, position)
            }
            if (variableName.startsWith("companion-self/")) {
                val compFqn = variableName.removePrefix("companion-self/")
                val compClazz = symbolTable().findClassDef(compFqn)
                    ?: throw RuntimeException("Companion class `$compFqn` not found")
                return getOrCreateCompanionInstance(compClazz, position)
            }
        }
        if (type is ClassTypeNode) {
            val clsTypeNode = (type as ClassTypeNode).clazz
            val outerClazz = symbolTable().findClassDef(clsTypeNode.name)
                ?: clsTypeNode.transformedRefName?.let { symbolTable().findClassDef(it) }
            val compClazz = outerClazz?.companionObject
                ?: symbolTable().findClassDef("${outerClazz?.fullQualifiedName ?: clsTypeNode.name}.Companion")
                ?: clsTypeNode.transformedRefName?.let { symbolTable().findClassDef("$it.Companion") }
                ?: throw RuntimeException("Companion class for `${clsTypeNode.name}` not found")
            return getOrCreateCompanionInstance(compClazz, position)
        }
        return callStack.currentSymbolTable().read(transformedRefName ?: variableName)
    }

    fun FunctionDeclarationNode.eval() {
        if (receiver == null) {
            callStack.currentSymbolTable().declareFunction(position, transformedRefName!!, this)
        } else {
            globalScope.declareExtensionFunction(position, transformedRefName!!, this)
        }
    }

    private fun FunctionCallNode.resolveFunctionNode(): FunctionDeclarationNode? {
        val ref = functionRefName!!
        return when (targetScopeKind) {
            FunctionCallNode.TargetScopeKind.BUILTIN -> callStack.builtinScope().findFunctionNode(ref, isThisScopeOnly = true)
            FunctionCallNode.TargetScopeKind.GLOBAL -> globalScope.findFunctionNode(ref)
            else -> callStack.currentSymbolTable().findFunctionNode(ref)
        }
    }

    private fun FunctionCallNode.resolveClassDef(): ClassDefinition? {
        val ref = functionRefName!!
        return when (targetScopeKind) {
            FunctionCallNode.TargetScopeKind.BUILTIN -> callStack.builtinScope().findClassDef(ref, isThisScopeOnly = true)
            FunctionCallNode.TargetScopeKind.GLOBAL -> globalScope.findClassDef(ref)
            else -> callStack.currentSymbolTable().findClassDef(ref)
        }
    }

    private fun FunctionCallNode.resolveExtensionFunction(): FunctionDeclarationNode? {
        val ref = functionRefName!!
        return when (targetScopeKind) {
            FunctionCallNode.TargetScopeKind.BUILTIN -> callStack.builtinScope().findExtensionFunction(ref, isThisScopeOnly = true)
            FunctionCallNode.TargetScopeKind.GLOBAL -> globalScope.findExtensionFunction(ref)
            else -> callStack.currentSymbolTable().findExtensionFunction(ref)
        }
    }

    fun FunctionCallNode.eval(replaceArguments: Map<Int, Any?> = emptyMap()): Any? {
        operatorInvokeCall?.let { return it.eval(replaceArguments = replaceArguments) }
        // TODO move to semantic analyzer
        when (function) {
            is VariableReferenceNode, is TypeNode -> {
                val directName = when (function) {
                    is VariableReferenceNode -> function.variableName
                    is TypeNode -> function.name
                    else -> throw UnsupportedOperationException()
                }

                if (function is VariableReferenceNode && function.ownerRef != null) {
                    if (callableType == CallableType.Property) {
                        // `f(x)` in a member, `f` a property of the instance holding a lambda: `this.f` read, then called.
                        return callHeld(function.eval(), replaceArguments)
                    }
                    val subjectVal = readOwnerReceiver(function.ownerRef!!.ownerRefName, position)
                    return evalOnDirectSubject(subjectVal, directName, replaceArguments)
                }

                when (callableType) {
                    CallableType.Function -> {
                        val functionNode = resolveFunctionNode()
                        if (functionNode != null) {
                            return evalFunctionCall(functionNode, replaceArguments = replaceArguments)
                        }
                    }
                    CallableType.Constructor -> {
                        val classDefinition = resolveClassDef()
                        if (classDefinition != null) {
                            return when {
                                isSamConversion -> evalCreateSamInstance(classDefinition, resolvedClassTypeArguments ?: typeArguments, replaceArguments = replaceArguments)
                                resolvedSecondaryConstructor != null -> evalCreateClassInstanceWithSecondaryConstructor(classDefinition, resolvedSecondaryConstructor!!, resolvedClassTypeArguments ?: typeArguments, replaceArguments = replaceArguments)
                                else -> evalCreateClassInstance(classDefinition, resolvedClassTypeArguments ?: typeArguments, replaceArguments = replaceArguments)
                            }
                        }
                    }
                    CallableType.Property -> {
                        val variable = if (targetScopeKind == FunctionCallNode.TargetScopeKind.GLOBAL) {
                            globalScope.read(functionRefName!!, isThisScopeOnly = true)
                        } else {
                            callStack.currentSymbolTable().read(functionRefName!!)
                        }
                        if (variable is LambdaValue) {
                            return evalFunctionCall(variable.value, extraSymbols = variable.symbolRefs, replaceArguments = replaceArguments)
                        }
                    }
                    else -> {}
                }
                throw RuntimeException("Function `$directName` not found")
            }

            is NavigationNode -> {
                if (function.resolvedPackageTarget != null) {
                    when (callableType) {
                        CallableType.Function -> {
                            val functionNode = resolveFunctionNode()
                            if (functionNode != null) {
                                return evalFunctionCall(functionNode, replaceArguments = replaceArguments)
                            }
                        }
                        CallableType.Constructor -> {
                            val classDefinition = resolveClassDef()
                            if (classDefinition != null) {
                                return when {
                                    isSamConversion -> evalCreateSamInstance(classDefinition, resolvedClassTypeArguments ?: typeArguments, replaceArguments = replaceArguments)
                                    resolvedSecondaryConstructor != null -> evalCreateClassInstanceWithSecondaryConstructor(classDefinition, resolvedSecondaryConstructor!!, resolvedClassTypeArguments ?: typeArguments, replaceArguments = replaceArguments)
                                    else -> evalCreateClassInstance(classDefinition, resolvedClassTypeArguments ?: typeArguments, replaceArguments = replaceArguments)
                                }
                            }
                        }
                        CallableType.Property -> {
                            val variable = if (targetScopeKind == FunctionCallNode.TargetScopeKind.GLOBAL) {
                                globalScope.read(functionRefName!!, isThisScopeOnly = true)
                            } else {
                                callStack.currentSymbolTable().read(functionRefName!!)
                            }
                            if (variable is LambdaValue) {
                                return evalFunctionCall(variable.value, extraSymbols = variable.symbolRefs, replaceArguments = replaceArguments)
                            }
                        }
                        else -> {}
                    }
                    throw RuntimeException("Function `${function.member.name}` not found")
                }
                val subject = function.subject.eval()
                if (subject == null) {
                    if (function.operator == "?.") {
                        return null // TODO not always true for extension functions
                    } else {
                        // extension methods of nullable types are allowed to be called
                    }
                }
                when (callableType) {
                    CallableType.ClassMemberFunction -> {
                        if (subject == null) {
                            throw EvaluateNullPointerException(callStack.currentSymbolTable(), callStack.getStacktrace(position))
                        }
                        // Handle `super<InterfaceName>.method(...)` dispatching directly to the qualified supertype's implementation
                        if (function.subject is VariableReferenceNode && function.subject.variableName == "super" && function.subject.superQualifier != null) {
                            val qualClazz = symbolTable().findClassDef(function.subject.type!!.transformedRefName ?: function.subject.type!!.name)
                            if (qualClazz != null) {
                                val targetFn = qualClazz.findMemberFunctionByTransformedName(functionRefName!!)
                                if (targetFn != null) {
                                    val dispatchSubject = if (qualClazz.isInterface) subject else function.resolveSuperKeyword(subject)
                                    return evalClassMemberAnyFunctionCall(
                                        subject = dispatchSubject,
                                        function = targetFn,
                                        replaceArguments = replaceArguments,
                                    )
                                }
                            }
                        }
                        (subject as? ClassInstance)
                            ?.let { function.resolveSuperKeyword(it) as? ClassInstance }
                            ?.let { instance ->
                                if (isSamDispatch(instance, functionRefName!!, function.member.name)) {
                                    return evalSamMethodCall(instance, instance.clazz!!.samMethod!!, instance.samLambda!!, replaceArguments = replaceArguments)
                                }
                                val function = instance.clazz!!.findMemberFunctionByTransformedName(functionRefName!!)
                                if (function != null) {
                                    val actualSubject = if (isSpecialFunction == true) {
                                        instance
                                    } else {
                                        subject
                                    }
                                    return evalClassMemberAnyFunctionCall(
                                        subject = actualSubject,
                                        function = function,
                                        replaceArguments = replaceArguments,
                                    )
                                }
                            }
                        primitiveClassOf(subject)
                            ?.findMemberFunctionByTransformedName(functionRefName!!)
                            ?.let { function ->
                                return evalClassMemberAnyFunctionCall(subject, function, replaceArguments = replaceArguments)
                            }
                    }
                    CallableType.ExtensionFunction -> {
                        val function = resolveExtensionFunction()
                            ?: throw RuntimeException("Analysed function $functionRefName not found")
                        if (subject == null
                            && !function.receiver!!.resolveGenericParameterTypeToUpperBound(function.extraTypeParameters + function.typeParameters, isResolveRootOnly = true).isNullable
                        ) {
                            throw EvaluateNullPointerException(callStack.currentSymbolTable(), callStack.getStacktrace(position))
                        }

                        (subject as? ClassInstance)
                            ?.let { this.function.resolveSuperKeyword(it) as? ClassInstance }
                            ?.let { instance ->
                                val actualSubject = if (isSpecialFunction == true) {
                                    instance
                                } else {
                                    subject
                                }
                                return evalClassMemberAnyFunctionCall(
                                    subject = actualSubject,
                                    function = function,
                                    replaceArguments = replaceArguments,
                                )
                            }

                        return evalClassMemberAnyFunctionCall(subject, function, replaceArguments = replaceArguments)
                    }
                    // `box.f(x)`, `f` a property holding a lambda: read, then called. Also `fn.invoke(...)` / `fn?.invoke(...)`.
                    CallableType.Property -> {
                        if (subject is LambdaValue && function.member.name == "invoke") {
                            val fnType = subject.type() as? FunctionType
                            if (fnType?.receiverType != null && arguments.isNotEmpty()) {
                                val recvVal = arguments[0].value.eval()
                                val restArgs = Array<Any?>(arguments.size - 1) { arguments[it + 1].value.eval() }
                                return subject.executeRaw(restArgs, recvVal)
                            }
                            return callHeld(subject, replaceArguments)
                        }
                        return callHeld(function.eval(), replaceArguments)
                    }
                    else -> {}
                }
                throw RuntimeException("Class Function `${function.member.name}` not found")
            }

            else -> {
                val variable = function.eval()
                if (variable is LambdaValue) {
                    return evalFunctionCall(variable.value, extraSymbols = variable.symbolRefs, replaceArguments = replaceArguments)
                } else {
                    throw RuntimeException("${describeValueType(variable)} is not callable")
                }
            }
        }
    }

    /** Calls the lambda a property holds. */
    private fun FunctionCallNode.callHeld(held: Any?, replaceArguments: Map<Int, Any?>): Any? =
        if (held is LambdaValue) {
            evalFunctionCall(held.value, extraSymbols = held.symbolRefs, replaceArguments = replaceArguments)
        } else {
            throw RuntimeException("${describeValueType(held)} is not callable")
        }

    fun FunctionCallNode.evalFunctionCall(functionNode: CallableNode, extraSymbols: SymbolTable? = null, replaceArguments: Map<Int, Any?> = emptyMap()): Any? {
        return evalFunctionCallValue(this, functionNode, emptyMap(), emptyList(), extraSymbols, replaceArguments)
    }

    private fun unpackSpreadArray(value: Any?, position: SourcePosition): List<Any?> {
        val unwrapped = unwrapAnnotated(value)
        val holder = unwrapped as? com.isycat.kotl.model.KotlinValueHolder<*>
            ?: throw RuntimeException("Spread operator `*` requires an array, got `${describeValueType(unwrapped)}`")
        val raw = holder.value
        val st = symbolTable()
        return when (raw) {
            is Array<*> -> {
                activeInvocation?.chargeAllocation(raw.size.toLong(), 8L, 32L, position)
                raw.map { unwrapAnnotated(it) }
            }
            is IntArray -> {
                activeInvocation?.chargeAllocation(raw.size.toLong(), 8L, 32L, position)
                raw.toList()
            }
            is LongArray -> {
                activeInvocation?.chargeAllocation(raw.size.toLong(), 8L, 32L, position)
                raw.toList()
            }
            is DoubleArray -> {
                activeInvocation?.chargeAllocation(raw.size.toLong(), 8L, 32L, position)
                raw.toList()
            }
            is FloatArray -> {
                activeInvocation?.chargeAllocation(raw.size.toLong(), 8L, 32L, position)
                raw.toList()
            }
            is ByteArray -> {
                activeInvocation?.chargeAllocation(raw.size.toLong(), 8L, 32L, position)
                raw.toList()
            }
            is ShortArray -> {
                activeInvocation?.chargeAllocation(raw.size.toLong(), 8L, 32L, position)
                raw.toList()
            }
            is BooleanArray -> {
                activeInvocation?.chargeAllocation(raw.size.toLong(), 8L, 32L, position)
                raw.toList()
            }
            is CharArray -> {
                activeInvocation?.chargeAllocation(raw.size.toLong(), 8L, 32L, position)
                raw.toList()
            }
            else -> {
                // Unsigned arrays (UByteArray, UShortArray, UIntArray, ULongArray): unpack via registered `iterator()`
                val valType = runtimeTypeOf(unwrapped, st)
                val iterFn = st.findRuntimeZeroArgFunction(valType, "iterator")
                    ?: throw RuntimeException("Spread operator `*` requires an array with `iterator()`, got `${valType.descriptiveName}`")
                val iterVal = evalClassMemberAnyFunctionCall(position, unwrapped, iterFn, EMPTY_ARGS)
                val iterHolder = iterVal as? DelegatedValue<*>
                    ?: throw RuntimeException("Spread operator `*` requires an array, got `${valType.descriptiveName}`")
                @Suppress("UNCHECKED_CAST")
                val iter = iterHolder.value as Iterator<Any?>
                val out = mutableListOf<Any?>()
                while (iter.hasNext()) {
                    activeInvocation?.step(position)
                    activeInvocation?.chargeAllocation(1L, 8L, 0L, position)
                    out += unwrapAnnotated(iter.next())
                }
                out
            }
        }
    }

    fun evalFunctionCall(
        callNode: FunctionCallNode,
        functionNode: CallableNode,
        extraScopeParameters: Map<String, Any?>,
        extraTypeResolutions: List<TypeParameterNode>,
        extraSymbols: SymbolTable? = null,
        replaceArguments: Map<Int, Any?> = emptyMap(),
        subject: Any? = null,
        /** The values of the arguments the caller evaluated already, by their index among the arguments. */
        evaluated: Map<Int, Any?> = emptyMap(),
        extraPropertyHolders: Map<String, RuntimeValueAccessor> = emptyMap(),
    ): FunctionCallResult {
        val result = evalFunctionCallValue(
            callNode = callNode,
            functionNode = functionNode,
            extraScopeParameters = extraScopeParameters,
            extraTypeResolutions = extraTypeResolutions,
            extraSymbols = extraSymbols,
            replaceArguments = replaceArguments,
            subject = subject,
            evaluated = evaluated,
            extraPropertyHolders = extraPropertyHolders,
        )
        return FunctionCallResult(unwrapAnnotated(result), symbolTable())
    }

    internal fun evalFunctionCallValue(
        callNode: FunctionCallNode,
        functionNode: CallableNode,
        extraScopeParameters: Map<String, Any?>,
        extraTypeResolutions: List<TypeParameterNode>,
        extraSymbols: SymbolTable? = null,
        replaceArguments: Map<Int, Any?> = emptyMap(),
        subject: Any? = null,
        evaluated: Map<Int, Any?> = emptyMap(),
        evaluatedArray: Array<Any?>? = null,
        extraPropertyHolders: Map<String, RuntimeValueAccessor> = emptyMap(),
    ): Any? {
        val varargIndex = functionNode.varargIndex
        val paramCount = functionNode.valueParameters.size
        val argNodes = callNode.arguments
        val argCount = argNodes.size
        val callArguments: Array<Any?>
        var varargValues: ArrayList<Any?>? = null

        if (varargIndex < 0 && !callNode.hasNamedOrSpreadArgs) {
            if (argCount == 0 && paramCount == 0) {
                callArguments = EMPTY_ARGS
            } else if (argCount == paramCount) {
                callArguments = Array(paramCount) { i ->
                    when {
                        evaluatedArray != null && evaluatedArray[i] !== UninitializedValue -> evaluatedArray[i]
                        i in evaluated -> evaluated[i]
                        i in replaceArguments -> replaceArguments[i]
                        else -> argNodes[i].value.eval()
                    }
                }
            } else {
                callArguments = Array(paramCount) { UninitializedValue }
                for (i in 0 until argCount) {
                    val value = when {
                        evaluatedArray != null && evaluatedArray[i] !== UninitializedValue -> evaluatedArray[i]
                        i in evaluated -> evaluated[i]
                        i in replaceArguments -> replaceArguments[i]
                        else -> argNodes[i].value.eval()
                    }
                    if (i == argCount - 1 && value is LambdaValue && i < paramCount - 1) {
                        callArguments[paramCount - 1] = value
                    } else {
                        callArguments[i] = value
                    }
                }
            }
        } else {
            val values = ArrayList<Any?>(argCount)
            for (i in 0 until argCount) {
                val value = when {
                    evaluatedArray != null && evaluatedArray[i] !== UninitializedValue -> evaluatedArray[i]
                    i in evaluated -> evaluated[i]
                    i in replaceArguments -> replaceArguments[i]
                    else -> argNodes[i].value.eval()
                }
                values.add(value)
            }
            val parameters = argumentParameters(
                argumentNames = argNodes.map { it.name },
                isLastArgumentLambda = values.lastOrNull() is LambdaValue,
                parameterNames = functionNode.valueParameters.map { it.name },
                varargIndex = varargIndex,
            )
            callArguments = if (paramCount == 0) EMPTY_ARGS else Array(paramCount) { UninitializedValue }
            if (varargIndex >= 0) {
                varargValues = ArrayList()
            }
            for (i in 0 until argCount) {
                val value = values[i]
                when (val index = parameters[i]) {
                    varargIndex -> {
                        if (argNodes[i].isSpread) {
                            varargValues!!.addAll(unpackSpreadArray(value, argNodes[i].position))
                        } else {
                            varargValues!!.add(unwrapAnnotated(value))
                        }
                    }
                    -1 -> throw RuntimeException("Named argument `${argNodes[i].name}` could not be found.")
                    else -> callArguments[index] = value
                }
            }
        }

        if (callNode.isTailRecursiveCall) {
            if (varargIndex >= 0) {
                val vv = varargValues!!
                activeInvocation?.chargeAllocation(vv.size.toLong(), 16L, 40L, callNode.position)
                callArguments[varargIndex] = ListValue(
                    vv,
                    symbolTable().assertToDataType(functionNode.valueParameters[varargIndex].type),
                    symbolTable(),
                )
            }
            val callTypeArgs = callNode.typeArguments
            val bounceTypeArgs = if (callTypeArgs.isEmpty()) {
                EMPTY_DATA_TYPES
            } else {
                val st = symbolTable()
                Array(callTypeArgs.size) { idx -> st.assertToDataType(callTypeArgs[idx]) }
            }
            val bounce = tailRecBounceSingleton
            bounce.targetRefName = (functionNode as? FunctionDeclarationNode)?.transformedRefName ?: functionNode.name.orEmpty()
            bounce.arguments = callArguments
            bounce.subject = subject
            bounce.typeArguments = bounceTypeArgs
            throw bounce
        }

        val callTypeArgs = callNode.typeArguments
        val typeArgsArray = if (callTypeArgs.isEmpty()) EMPTY_TYPE_NODES else callTypeArgs.toTypedArray()

        return evalFunctionCallValue(
            arguments = callArguments,
            typeArguments = typeArgsArray,
            callPosition = callNode.position,
            functionNode = functionNode,
            extraScopeParameters = extraScopeParameters,
            extraTypeResolutions = extraTypeResolutions,
            extraSymbols = extraSymbols,
            replaceArguments = replaceArguments,
            subject = subject,
            varargValues = varargValues,
            extraPropertyHolders = extraPropertyHolders,
        )
    }

    fun evalFunctionCall(
        arguments: Array<Any?>,
        typeArguments: Array<TypeNode>,
        callPosition: SourcePosition,
        functionNode: CallableNode,
        extraScopeParameters: Map<String, Any?>,
        extraTypeResolutions: List<TypeParameterNode>,
        extraSymbols: SymbolTable? = null,
        replaceArguments: Map<Int, Any?> = emptyMap(),
        subject: Any? = null,
        /** The values a call gives the vararg parameter, the vararg's own place in [arguments] left [UninitializedValue]. */
        varargValues: List<Any?>? = null,
        extraPropertyHolders: Map<String, RuntimeValueAccessor> = emptyMap(),
    ): FunctionCallResult {
        val result = evalFunctionCallValue(
            arguments = arguments,
            typeArguments = typeArguments,
            callPosition = callPosition,
            functionNode = functionNode,
            extraScopeParameters = extraScopeParameters,
            extraTypeResolutions = extraTypeResolutions,
            extraSymbols = extraSymbols,
            replaceArguments = replaceArguments,
            subject = subject,
            varargValues = varargValues,
            extraPropertyHolders = extraPropertyHolders,
        )
        return FunctionCallResult(unwrapAnnotated(result), symbolTable())
    }

    private fun evalCustomFunctionDirect(
        callPosition: SourcePosition,
        functionNode: CustomFunctionDeclarationNode,
        subject: Any?,
        arguments: Array<Any?>,
        typeArguments: Array<TypeNode>,
        varargValues: List<Any?>?,
        replaceArguments: Map<Int, Any?> = emptyMap(),
    ): Any? {
        val varargIndex = functionNode.varargIndex
        val isVararg = varargIndex >= 0
        val effectiveArgs: Array<Any?>
        val effectiveVarargValues: List<Any?>?
        if (isVararg && varargValues == null) {
            check(functionNode.valueParameters.size == 1) { "a vararg's values must be given apart where the function has other parameters" }
            effectiveArgs = arrayOf(UninitializedValue)
            effectiveVarargValues = arguments.filter { it !== UninitializedValue }.map { unwrapAnnotated(it) }
        } else {
            effectiveArgs = arguments
            effectiveVarargValues = varargValues
        }

        val callerSt = callStack.currentSymbolTable()
        val isMemberFn = functionNode.transformedRefName != null && functionNode.receiver == null
        val subjectObjType = if (isMemberFn && subject != null) runtimeTypeOf(subject, callerSt) as? ObjectType else null
        val hasClassTypeParams = subjectObjType != null && subjectObjType.clazz.hasTypeParametersInHierarchy()
        val hasFnTypeParams = functionNode.typeParameters.isNotEmpty()

        val typeParametersReplacedWithArguments: Map<String, TypeNode>
        val typeArgumentsInDataType: Map<String, DataType>
        val resolvedReturnTypeNode: TypeNode

        if (!hasClassTypeParams && !hasFnTypeParams) {
            typeParametersReplacedWithArguments = emptyMap()
            typeArgumentsInDataType = emptyMap()
            resolvedReturnTypeNode = functionNode.returnType
        } else {
            val classResolver = if (hasClassTypeParams) {
                callerSt.runtimeMemberResolver(subjectObjType!!.clazz, subjectObjType.arguments) {
                    ClassMemberResolver.create(callerSt, subjectObjType.clazz, subjectObjType.arguments.map { it.toTypeNode() })!!
                }
            } else null
            val resolvedFunction = if (classResolver != null) {
                classResolver.findMemberFunctionWithTypeByTransformedName(functionNode.transformedRefName!!)
            } else null

            val replaced = HashMap<String, TypeNode>(4)
            val resolvedMap = HashMap<String, DataType>(4)
            if (subject is ClassInstance && subject.clazz!!.typeParameters.isNotEmpty()) {
                val tps = subject.clazz!!.typeParameters
                for (i in tps.indices) {
                    val dt = subject.typeArguments[i]
                    replaced[tps[i].name] = dt.toTypeNode()
                    resolvedMap[tps[i].name] = dt
                }
            }
            if (classResolver != null && resolvedFunction != null) {
                classResolver.genericResolutionsByTypeName[resolvedFunction.enclosingTypeName]?.forEach { (k, v) ->
                    replaced[k] = v
                    resolvedMap[k] = callerSt.assertToDataType(v)
                }
            }
            for (i in functionNode.typeParameters.indices) {
                val tp = functionNode.typeParameters[i]
                val ta = typeArguments[i]
                replaced[tp.name] = ta
                resolvedMap[tp.name] = callerSt.assertToDataType(ta)
            }
            typeParametersReplacedWithArguments = replaced
            typeArgumentsInDataType = resolvedMap
            resolvedReturnTypeNode = (resolvedFunction?.resolvedReturnType ?: functionNode.returnType)
                .resolveGenericParameterTypeArguments(replaced)
        }

        val returnType = if (resolvedReturnTypeNode.name == "Unit" && !resolvedReturnTypeNode.isNullable && !hasClassTypeParams && !hasFnTypeParams) {
            UNIT_TYPE
        } else {
            callerSt.assertToDataType(resolvedReturnTypeNode)
        }

        val finalArgs: Array<Any?> = if (isVararg || replaceArguments.isNotEmpty()) {
            effectiveArgs.copyOf().also { copy ->
                if (replaceArguments.isNotEmpty()) {
                    replaceArguments.forEach { (idx, v) -> if (idx < copy.size) copy[idx] = v }
                }
                if (isVararg) {
                    val vv = effectiveVarargValues!!
                    activeInvocation?.chargeAllocation(vv.size.toLong(), 16L, 40L, callPosition)
                    val rawVarargType = functionNode.valueParameters[varargIndex].type
                    val elemDataType = if (typeParametersReplacedWithArguments.isEmpty()) {
                        callerSt.assertToDataType(rawVarargType)
                    } else {
                        val direct = if (rawVarargType.arguments == null) typeArgumentsInDataType[rawVarargType.name] else null
                        if (direct != null) {
                            if (rawVarargType.isNullable) direct.copyOf(isNullable = true) else direct
                        } else {
                            callerSt.assertToDataType(rawVarargType.resolveGenericParameterTypeArguments(typeParametersReplacedWithArguments))
                        }
                    }
                    copy[varargIndex] = ListValue(vv, elemDataType, callerSt)
                }
            }
        } else {
            effectiveArgs
        }

        val inv = activeInvocation
        if (inv != null) {
            inv.checkCallDepth(callStack.functionCallDepth, callPosition)
            inv.enterCall(callPosition)
        } else if (callStack.functionCallDepth >= executionEnvironment.limits.callDepth) {
            throw ExecutionLimitException("calls nest deeper than ${executionEnvironment.limits.callDepth}", callPosition, LimitKind.CALL_DEPTH)
        }
        callStack.push(
            functionFullQualifiedName = functionNode.name,
            isFunctionCall = true,
            scopeType = ScopeType.Function,
            callPosition = callPosition,
        )
        val prevCallPos = providedCallPosition
        try {
            providedCallPosition = callPosition
            val argList = finalArgs.asList()
            val result = try {
                val raw = functionNode.execute(this, subject, argList, typeArgumentsInDataType)
                if (returnType is UnitType) Unit else raw
            } catch (r: NormalReturnException) {
                if (r.returnToLabel.isEmpty()) {
                    if (r.returnToAddress.isNotEmpty() && functionNode.transformedRefName != null && r.returnToAddress != functionNode.transformedRefName) {
                        throw r
                    }
                    releaseReturnException(r)
                } else {
                    if (FunctionModifier.inline in functionNode.modifiers) {
                        throw r
                    }
                    releaseReturnException(r)
                    throw RuntimeException("Returning to a non-lambda callable")
                }
            } finally {
                providedCallPosition = prevCallPos
            }
            if (!isValueCompatibleWithType(result, returnType)) {
                throw RuntimeException("Return value's type ${describeValueType(result)} cannot be casted to ${returnType.descriptiveName} in function `${functionNode.name}` at ${functionNode.position}")
            }
            return result
        } finally {
            callStack.pop(ScopeType.Function)
            inv?.exitCall()
        }
    }

    internal fun evalFunctionCallValue(
        arguments: Array<Any?>,
        typeArguments: Array<TypeNode>,
        callPosition: SourcePosition,
        functionNode: CallableNode,
        extraScopeParameters: Map<String, Any?>,
        extraTypeResolutions: List<TypeParameterNode>,
        extraSymbols: SymbolTable? = null,
        replaceArguments: Map<Int, Any?> = emptyMap(),
        subject: Any? = null,
        /** The values a call gives the vararg parameter, the vararg's own place in [arguments] left [UninitializedValue]. */
        varargValues: List<Any?>? = null,
        extraPropertyHolders: Map<String, RuntimeValueAccessor> = emptyMap(),
    ): Any? {
        val varargIndex = functionNode.varargIndex
        val isVararg = varargIndex >= 0
        // Called with every value in [arguments], as a function whose sole parameter is a vararg was before others had one.
        val effectiveArgs: Array<Any?>
        val effectiveVarargValues: List<Any?>?
        if (isVararg && varargValues == null) {
            check(functionNode.valueParameters.size == 1) { "a vararg's values must be given apart where the function has other parameters" }
            effectiveArgs = arrayOf(UninitializedValue)
            effectiveVarargValues = arguments.filter { it !== UninitializedValue }.map { unwrapAnnotated(it) }
        } else {
            effectiveArgs = arguments
            effectiveVarargValues = varargValues
        }
        val paramCount = functionNode.valueParameters.size
        if (effectiveArgs.size != paramCount) {
            throw RuntimeException("Arguments size not match. Optional arguments should be specified as UninitializedValue.")
        }

        var needsDefaultEval = false
        for (index in 0 until paramCount) {
            if (index != varargIndex && effectiveArgs[index] === UninitializedValue && index !in replaceArguments) {
                val parameterNode = functionNode.valueParameters[index]
                if (parameterNode.defaultValue == null) {
                    throw RuntimeException("Missing parameter `${parameterNode.name} in function call ${functionNode.name}`")
                }
                needsDefaultEval = true
            }
        }

        // Fast path for CustomFunctionDeclarationNode (host/stdlib builtins) when no default expressions need evaluation
        if (functionNode is CustomFunctionDeclarationNode &&
            !needsDefaultEval &&
            extraSymbols == null &&
            extraPropertyHolders.isEmpty() &&
            extraScopeParameters.isEmpty() &&
            extraTypeResolutions.isEmpty()
        ) {
            return evalCustomFunctionDirect(
                callPosition = callPosition,
                functionNode = functionNode,
                subject = subject,
                arguments = effectiveArgs,
                typeArguments = typeArguments,
                varargValues = effectiveVarargValues,
                replaceArguments = replaceArguments,
            )
        }

        val callerSt = callStack.currentSymbolTable()
        val isMemberFn = functionNode is FunctionDeclarationNode &&
            functionNode.transformedRefName != null &&
            functionNode.receiver == null // extension functions are not class members
        val subjectObjType = if (isMemberFn && subject != null) runtimeTypeOf(subject, callerSt) as? ObjectType else null
        val classResolver = if (subjectObjType != null && subjectObjType.clazz.hasTypeParametersInHierarchy()) {
            callerSt.runtimeMemberResolver(subjectObjType.clazz, subjectObjType.arguments) {
                ClassMemberResolver.create(callerSt, subjectObjType.clazz, subjectObjType.arguments.map { it.toTypeNode() })!!
            }
        } else null
        val resolvedFunction = if (classResolver != null) {
            classResolver.findMemberFunctionWithTypeByTransformedName((functionNode as FunctionDeclarationNode).transformedRefName!!)
        } else null

        val hasAnyTypeParams = extraTypeResolutions.isNotEmpty() ||
            (classResolver != null && resolvedFunction != null) ||
            functionNode.typeParameters.isNotEmpty()

        val typeParametersReplacedWithArguments: Map<String, TypeNode>
        val typeArgumentsInDataType: Map<String, DataType>
        if (!hasAnyTypeParams) {
            typeParametersReplacedWithArguments = emptyMap()
            typeArgumentsInDataType = emptyMap()
        } else {
            val replaced = HashMap<String, TypeNode>(4)
            // add `extraTypeResolutions` at first because class type arguments have a lower precedence
            for (i in extraTypeResolutions.indices) {
                val tp = extraTypeResolutions[i]
                replaced[tp.name] = tp.typeUpperBound!!
            }
            if (classResolver != null && resolvedFunction != null) {
                classResolver.genericResolutionsByTypeName[resolvedFunction.enclosingTypeName]?.forEach { (k, v) ->
                    replaced[k] = v
                }
            }
            for (i in functionNode.typeParameters.indices) {
                val tp = functionNode.typeParameters[i]
                replaced[tp.name] = typeArguments[i]
            }
            typeParametersReplacedWithArguments = replaced
            // resolve type arguments to DataType first, so that
            // class with same name of function type parameter name is resolved before function type parameter declarations
            val resolvedMap = HashMap<String, DataType>(replaced.size)
            replaced.forEach { (k, v) ->
                resolvedMap[k] = callerSt.assertToDataType(v)
            }
            typeArgumentsInDataType = resolvedMap
        }

        val scopeType = if (functionNode is FunctionDeclarationNode) ScopeType.Function else ScopeType.Closure

        val extraAliasRes = extraSymbols?.listTypeAliasResolutionInThisScope()
        val rawReturnTypeNode = resolvedFunction?.resolvedReturnType ?: functionNode.returnType
        val returnType = if (typeParametersReplacedWithArguments.isEmpty() && extraAliasRes.isNullOrEmpty()) {
            callerSt.assertToDataType(rawReturnTypeNode)
        } else {
            // 2nd resolution is needed, because the generic type may not be relevant to the class itself.
            // see test case GenericFunctionAndExtensionFunctionWithGenericClassTest#unrelatedTypeParameter()
            val combinedRes = if (extraAliasRes.isNullOrEmpty()) {
                typeParametersReplacedWithArguments
            } else {
                HashMap<String, TypeNode>(typeParametersReplacedWithArguments.size + extraAliasRes.size).apply {
                    putAll(typeParametersReplacedWithArguments)
                    extraAliasRes.forEach { (k, v) -> put(k, v.toTypeNode()) }
                }
            }
            callerSt.assertToDataType(rawReturnTypeNode.resolveGenericParameterTypeArguments(combinedRes))
        }

        val inv = activeInvocation
        if (inv != null) {
            inv.checkCallDepth(callStack.functionCallDepth, callPosition)
            inv.enterCall(callPosition)
        } else if (callStack.functionCallDepth >= executionEnvironment.limits.callDepth) {
            throw ExecutionLimitException("calls nest deeper than ${executionEnvironment.limits.callDepth}", callPosition, LimitKind.CALL_DEPTH)
        }
        callStack.push(
            functionFullQualifiedName = functionNode.name,
            isFunctionCall = true,
            scopeType = scopeType,
            callPosition = callPosition,
        )
        try {
            val symbolTable = callStack.currentSymbolTable()
            extraSymbols?.let {
                symbolTable.mergeFrom(callPosition, it)
            }
            if (extraPropertyHolders.isNotEmpty()) {
                extraPropertyHolders.forEach { (holderKey, holder) ->
                    symbolTable.putRuntimePropertyHolder(holderKey, holder)
                }
            }
            if (extraScopeParameters.isNotEmpty()) {
                extraScopeParameters.forEach {
                    symbolTable.declareAndAssignProperty(callPosition, it.key, runtimeTypeOf(it.value, symbolTable), false, it.value)
                }
            }
            if (functionNode.typeParameters.isNotEmpty()) {
                functionNode.typeParameters.forEach {
                    symbolTable.declareTypeAlias(callPosition, it.name, it.typeUpperBound)
                }
            }
            if (typeParametersReplacedWithArguments.isNotEmpty()) {
                typeParametersReplacedWithArguments.forEach {
                    if (symbolTable.findTypeAlias(it.key) == null) {
                        symbolTable.declareTypeAlias(callPosition, it.key, it.value) // TODO declare the original upper bound
                    }
                    symbolTable.declareTypeAliasResolution(callPosition, it.key, typeArgumentsInDataType[it.key]!!)
                }
            }
            val valueParametersWithGenericsResolved = resolvedFunction?.resolvedValueParameterTypes
                ?: functionNode.valueParameters
            val varargListValueArgument = if (isVararg) {
                activeInvocation?.chargeAllocation(effectiveVarargValues!!.size.toLong(), 16L, 40L, callPosition)
                ListValue(effectiveVarargValues!!, symbolTable.assertToDataType(functionNode.valueParameters[varargIndex].type), symbolTable)
            } else null
            val isTailrec = functionNode is FunctionDeclarationNode && FunctionModifier.tailrec in functionNode.modifiers
            val currentArgs: Array<Any?> = if (isVararg || isTailrec || needsDefaultEval || replaceArguments.isNotEmpty()) {
                effectiveArgs.copyOf().also { if (isVararg) it[varargIndex] = varargListValueArgument }
            } else {
                effectiveArgs
            }
            val tailrecParamTypes: Array<DataType?>? = if (isTailrec) arrayOfNulls(paramCount) else null
            val tailrecParamHolders: Array<RuntimeValueHolder?>? = if (isTailrec) arrayOfNulls(paramCount) else null

            for (index in 0 until paramCount) {
                val it = functionNode.valueParameters[index]
                if (index != varargIndex && !(functionNode is LambdaLiteralNode && it.name == "_")) {
                    val paramDataType = symbolTable.assertToDataType(valueParametersWithGenericsResolved[index].type)
                    val argVal = when {
                        index in replaceArguments -> replaceArguments[index].also { v -> currentArgs[index] = v }
                        currentArgs[index] !== UninitializedValue -> currentArgs[index]
                        else -> it.defaultValue!!.eval().also { v -> currentArgs[index] = v }
                    }
                    val holder = symbolTable.declareAndAssignProperty(callPosition, it.transformedRefName!!, paramDataType, false, argVal)
                    if (isTailrec) {
                        tailrecParamTypes!![index] = paramDataType
                        tailrecParamHolders!![index] = holder
                    }
                } else if (index == varargIndex) {
                    val varargDataType = varargListValueArgument!!.type()
                    val holder = symbolTable.declareAndAssignProperty(callPosition, it.transformedRefName!!, varargDataType, false, varargListValueArgument)
                    if (isTailrec) {
                        tailrecParamTypes!![index] = varargDataType
                        tailrecParamHolders!![index] = holder
                    }
                }
                if (index != varargIndex && (it.type as? FunctionTypeNode)?.receiverType != null) {
                    val type = it.type as FunctionTypeNode

                    fun findTypeParameters(typeNode: TypeNode, result: MutableSet<String>) {
                        result += typeNode.name
                        typeNode.arguments?.forEach {
                            findTypeParameters(it, result)
                        }
                    }
                    val allPossibleTypeParameters = mutableSetOf<String>()
                    (setOfNotNull(type.receiverType, type.returnType) + (type.parameterTypes ?: emptyList()))
                        .forEach { findTypeParameters(it, allPossibleTypeParameters) }

                    symbolTable.declareExtensionFunction(
                        position = it.position,
                        name = type.extensionFunctionRefName!!,
                        node = object : FunctionDeclarationNode(
                            position = it.position,
                            name = "",
                            extraTypeParameters = functionNode.typeParameters.filter {
                                it.name in allPossibleTypeParameters
                            },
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
                        ) {
                            override fun execute(
                                interpreter: Interpreter,
                                receiver: Any?,
                                lambdaArguments: List<Any?>,
                                typeArguments: Map<String, DataType>
                            ): Any? {
                                val fnVal = (if (index in replaceArguments) replaceArguments[index] else currentArgs[index]) as? LambdaValue ?: return null
                                return fnVal.executeRaw(lambdaArguments.toTypedArray(), receiver)
                            }
                        }
                    )
                }
            }

            var currentSubject: Any? = subject
            var currentTypeArgsMap: Map<String, DataType> = typeArgumentsInDataType
            val tailrecBodyCaptures = isTailrec && ((functionNode as FunctionDeclarationNode).body?.containsCapturingConstruct == true)

            // execute function (iteratively for `tailrec fun`)
            val prevCallPos = providedCallPosition
            val returnValue = try {
                providedCallPosition = callPosition
                var loopResult: Any? = Unit
                val argList = currentArgs.asList()
                while (true) {
                    try {
                        val result = functionNode.execute(this, currentSubject, argList, currentTypeArgsMap)
                        loopResult = if (returnType is UnitType) {
                            Unit
                        } else {
                            result
                        }
                        break
                    } catch (bounce: TailRecBounceException) {
                        if (!isTailrec || bounce.targetRefName != (functionNode as FunctionDeclarationNode).transformedRefName) {
                            throw bounce
                        }
                        val bounceArgs = bounce.arguments
                        val bounceSubject = bounce.subject
                        val bounceTypeArgs = bounce.typeArguments
                        bounce.clearRefs()

                        // Charge step & deadline budget on every tail-recursive iteration!
                        val activeInv = activeInvocation
                        if (activeInv != null) {
                            activeInv.step(callPosition)
                        } else if (!executionEnvironment.policy.isRuntimeUnlimited && ++steps > executionEnvironment.limits.steps) {
                            throw ExecutionLimitException("the script ran for more than ${executionEnvironment.limits.steps} steps", callPosition, LimitKind.STEPS)
                        }
                        var typeArgsChanged = false
                        if (bounceTypeArgs.isNotEmpty() && functionNode.typeParameters.isNotEmpty()) {
                            typeArgsChanged = true
                            val updatedMap = currentTypeArgsMap.toMutableMap()
                            functionNode.typeParameters.forEachIndexed { idx, tp ->
                                if (idx < bounceTypeArgs.size) {
                                    val dt = bounceTypeArgs[idx]
                                    symbolTable.replaceTypeAliasResolution(tp.name, dt)
                                    updatedMap[tp.name] = dt
                                }
                            }
                            currentTypeArgsMap = updatedMap
                        }
                        if (bounceSubject !== currentSubject) {
                            currentSubject = bounceSubject
                            rebindThisInScope(symbolTable, callPosition, currentSubject, functionNode.receiver, functionNode)
                            val ci = currentSubject as? ClassInstance
                            if (ci != null && ci.clazz != null && ci.clazz!!.typeParameters.isNotEmpty()) {
                                typeArgsChanged = true
                                val updatedMap = currentTypeArgsMap.toMutableMap()
                                ci.clazz!!.typeParameters.forEachIndexed { idx, tp ->
                                    if (idx < ci.typeArguments.size) {
                                        val dt = ci.typeArguments[idx]
                                        symbolTable.replaceTypeAliasResolution(tp.name, dt)
                                        updatedMap[tp.name] = dt
                                    }
                                }
                                currentTypeArgsMap = updatedMap
                            }
                        }
                        for (index in 0 until paramCount) {
                            val param = functionNode.valueParameters[index]
                            val newVal = if (bounceArgs[index] !== UninitializedValue) bounceArgs[index] else param.defaultValue!!.eval()
                            currentArgs[index] = newVal
                            val refName = param.transformedRefName
                            if (refName != null) {
                                if (typeArgsChanged) {
                                    val newType = symbolTable.assertToDataType(valueParametersWithGenericsResolved[index].type)
                                    tailrecParamTypes!![index] = newType
                                    val newHolder = RuntimeValueHolder(newType, false, newVal)
                                    tailrecParamHolders!![index] = newHolder
                                    symbolTable.replacePropertyHolder(refName, false, newHolder)
                                } else if (!tailrecBodyCaptures) {
                                    val holder = tailrecParamHolders!![index]!!
                                    if (!isValueCompatibleWithType(newVal, holder.type)) {
                                        throw RuntimeException("Type ${describeValueType(newVal)} cannot be casted to ${holder.type.descriptiveName}")
                                    }
                                    holder.value = newVal
                                } else {
                                    val paramType = tailrecParamTypes!![index]!!
                                    val newHolder = RuntimeValueHolder(paramType, false, newVal)
                                    tailrecParamHolders!![index] = newHolder
                                    symbolTable.replacePropertyHolder(refName, false, newHolder)
                                }
                            }
                        }
                    }
                }
                loopResult
            } catch (r: NormalReturnException) {
                if (r.returnToLabel.isEmpty()) {
                    if (functionNode is LambdaLiteralNode) {
                        if (r.returnToAddress.isNotEmpty()) {
                            throw r
                        }
                        if (functionNode.labelName != null) {
                            releaseReturnException(r)
                            throw RuntimeException("Returning to a non-function callable")
                        }
                    } else if (functionNode is FunctionDeclarationNode) {
                        if (r.returnToAddress.isNotEmpty() && functionNode.transformedRefName != null && r.returnToAddress != functionNode.transformedRefName) {
                            throw r
                        }
                    }
                } else {
                    if (functionNode is FunctionDeclarationNode) {
                        if (FunctionModifier.inline in functionNode.modifiers) {
                            throw r
                        }
                        releaseReturnException(r)
                        throw RuntimeException("Returning to a non-lambda callable")
                    } else if (functionNode is LambdaLiteralNode) {
                        if (functionNode.labelName != r.returnToLabel) {
                            if (functionNode.allowNonLocalReturn) {
                                throw r
                            }
                            releaseReturnException(r)
                            throw RuntimeException("Returning to a lambda with mismatching label")
                        }
                    } else if (functionNode.labelName != r.returnToLabel) {
                        releaseReturnException(r)
                        throw RuntimeException("Returning to a lambda with mismatching label")
                    }
                }

                releaseReturnException(r)
            } finally {
                providedCallPosition = prevCallPos
            }

            logV { "Fun Return $returnValue; symbolTable = $symbolTable" }
            if (!isValueCompatibleWithType(returnValue, returnType)) {
                throw RuntimeException("Return value's type ${describeValueType(returnValue)} cannot be casted to ${returnType.descriptiveName} in function `${functionNode.name}` at ${functionNode.position}")
            }

            return returnValue
        } finally {
            callStack.pop(scopeType)
            inv?.exitCall()
        }
    }

    fun FunctionCallNode.evalCreateClassInstance(clazz: ClassDefinition, typeArguments: List<TypeNode>, replaceArguments: Map<Int, Any?> = emptyMap()): ClassInstance {
        val parameters = clazz.primaryConstructor?.parameters ?: emptyList()
        val paramCount = parameters.size
        val superInv = clazz.superClassInvocation
        val isTrivialSuper = superInv == null ||
            (clazz.superClass?.fullQualifiedName == "Any" && superInv.arguments.isEmpty() && superInv.functionRefName == "Any")
        val canSkipInitScope = clazz.orderedInitializersAndPropertyDeclarations.isEmpty() &&
            isTrivialSuper &&
            !hasNamedOrSpreadArgs &&
            arguments.size == paramCount

        val inv = activeInvocation
        if (inv != null) {
            inv.checkCallDepth(callStack.functionCallDepth, position)
            inv.enterCall(position)
        } else if (callStack.functionCallDepth >= executionEnvironment.limits.callDepth) {
            throw ExecutionLimitException("calls nest deeper than ${executionEnvironment.limits.callDepth}", position, LimitKind.CALL_DEPTH)
        }

        if (canSkipInitScope) {
            callStack.enterCallDepth()
            try {
                val callArguments = if (paramCount == 0) EMPTY_ARGS else Array(paramCount) { index ->
                    if (index in replaceArguments) replaceArguments[index] else arguments[index].value.eval()
                }
                val resolvedTypeArgs = if (typeArguments.isEmpty()) {
                    EMPTY_DATA_TYPES
                } else {
                    val st = symbolTable()
                    Array(typeArguments.size) { idx -> st.assertToDataType(typeArguments[idx]) }
                }
                return clazz.construct(this@Interpreter, callArguments, resolvedTypeArgs, position)
            } finally {
                callStack.exitCallDepth()
                inv?.exitCall()
            }
        }

        callStack.push(
            functionFullQualifiedName = "class",
            scopeType = ScopeType.ClassInitializer,
            callPosition = this.position,
            isFunctionCall = false,
            countsTowardCallDepth = true,
        )
        try {
            val callArguments = Array<Any?>(paramCount) { UninitializedValue }
            arguments.forEach { a ->
                val index = if (a.name != null) {
                    parameters.indexOfFirst { it.parameter.name == a.name }
                } else {
                    a.index
                }
                if (index < 0) throw RuntimeException("Named argument `${a.name}` could not be found.")
                callArguments[index] = if (index in replaceArguments) replaceArguments[index] else a.value.eval()
            }
            for (index in 0 until paramCount) {
                val parameterNode = parameters[index].parameter
                if (callArguments[index] === UninitializedValue && parameterNode.defaultValue == null) {
                    throw RuntimeException("Missing parameter `${parameterNode.name} in constructor call of ${clazz.fullQualifiedName}`")
                }
            }

            val typeArgumentByName = if (clazz.typeParameters.isEmpty()) {
                emptyMap()
            } else {
                clazz.typeParameters.mapIndexed { index, tp -> tp.name to typeArguments[index] }.toMap()
            }

            val symbolTable = callStack.currentSymbolTable()
            for (index in 0 until paramCount) {
                val it = parameters[index]
                val value = if (callArguments[index] !== UninitializedValue) callArguments[index] else it.parameter.defaultValue!!.eval()
                val paramTypeNode = if (typeArgumentByName.isEmpty()) {
                    it.parameter.type
                } else {
                    it.parameter.type.resolveGenericParameterTypeArguments(typeArgumentByName)
                }
                val paramDataType = symbolTable.assertToDataType(paramTypeNode)
                symbolTable.declareAndAssignProperty(it.position, it.parameter.transformedRefName!!, paramDataType, false, value)
                callArguments[index] = value
            }

            val resolvedTypeArgs = if (typeArguments.isEmpty()) {
                EMPTY_DATA_TYPES
            } else {
                Array(typeArguments.size) { idx -> symbolTable.assertToDataType(typeArguments[idx]) }
            }
            return clazz.construct(this@Interpreter, callArguments, resolvedTypeArgs, position)
        } finally {
            callStack.pop(ScopeType.ClassInitializer)
            inv?.exitCall()
        }
    }

    private fun rebindThisInScope(
        symbolTable: SymbolTable,
        position: SourcePosition,
        subject: Any?,
        receiverType: TypeNode?,
        function: CallableNode,
    ) {
        val subjType = runtimeTypeOf(subject, symbolTable)
        val declared = mutableSetOf<String>()
        if (subjType is ObjectType) {
            val rootClazz = subjType.clazz
            var c: ClassDefinition? = rootClazz
            while (c != null) {
                if (declared.add(c.fullQualifiedName)) {
                    symbolTable.replacePropertyHolder("this/${c.fullQualifiedName}", false, RuntimeValueHolder(subjType, false, subject))
                }
                c = c.superClass
            }
            rootClazz.getAllSuperInterfaces().forEach { iface ->
                if (declared.add(iface.fullQualifiedName)) {
                    symbolTable.replacePropertyHolder("this/${iface.fullQualifiedName}", false, RuntimeValueHolder(subjType, false, subject))
                }
            }
        } else {
            declared += subjType.name
            symbolTable.replacePropertyHolder("this/${subjType.name}", false, RuntimeValueHolder(subjType, false, subject))
        }
        if (receiverType != null) {
            val receiverIdentifier = receiverType.resolveGenericParameterTypeToUpperBound(function.typeParameters).descriptiveName()
            if (declared.add(receiverIdentifier)) {
                symbolTable.replacePropertyHolder("this/$receiverIdentifier", false, RuntimeValueHolder(subjType, false, subject))
            }
        }
        symbolTable.replacePropertyHolder("this", false, RuntimeValueHolder(subjType, false, subject))
        if (subject is ClassInstance) {
            symbolTable.replacePropertyHolder("super", false, RuntimeValueHolder(subjType, false, subject))
        }
    }

    private fun FunctionCallNode.evalCreateSamInstance(
        clazz: ClassDefinition,
        typeArguments: List<TypeNode>,
        replaceArguments: Map<Int, Any?> = emptyMap(),
    ): ClassInstance {
        val lambdaVal = (if (0 in replaceArguments) replaceArguments[0] else arguments[0].value.eval()) as LambdaValue
        val resolvedTypeArgs = typeArguments.map { symbolTable().assertToDataType(it) }
        activeInvocation?.chargeAllocation(2L, 16L, 48L, position)
        return ClassInstance(symbolTable(), clazz.fullQualifiedName, clazz, resolvedTypeArgs, parentInstance = null).also {
            it.samLambda = lambdaVal
        }
    }

    private fun isSamDispatch(instance: ClassInstance, functionRefName: String, memberName: String): Boolean {
        val samMethod = instance.clazz?.samMethod ?: return false
        if (instance.samLambda == null) return false
        if (samMethod.transformedRefName == functionRefName) return true
        if (samMethod.name != memberName) return false
        val resolved = instance.clazz!!.findMemberFunctionByTransformedName(functionRefName)
        return resolved == null || resolved === samMethod || resolved.body == null
    }

    private fun FunctionCallNode.evalSamMethodCall(
        instance: ClassInstance,
        samMethod: FunctionDeclarationNode,
        samLambda: LambdaValue,
        replaceArguments: Map<Int, Any?> = emptyMap(),
    ): Any? {
        samLambda.runHandle?.let { samLambda.interpreter.verifyHandleActive(it, position) }
        val varargIndex = varargIndexOf(samMethod.valueParameters)
        val values = arguments.mapIndexed { i, a -> if (i in replaceArguments) replaceArguments[i] else a.value.eval() }
        val paramIndices = argumentParameters(
            argumentNames = arguments.map { it.name },
            isLastArgumentLambda = values.lastOrNull() is LambdaValue,
            parameterNames = samMethod.valueParameters.map { it.name },
            varargIndex = varargIndex,
        )
        val callArguments = Array<Any?>(samMethod.valueParameters.size) { UninitializedValue }
        val varargValues = ArrayList<Any?>()
        values.forEachIndexed { i, value ->
            when (val index = paramIndices[i]) {
                varargIndex -> {
                    if (arguments[i].isSpread) {
                        varargValues.addAll(unpackSpreadArray(value, arguments[i].position))
                    } else {
                        varargValues += unwrapAnnotated(value)
                    }
                }
                -1 -> throw RuntimeException("Named argument `${arguments[i].name}` could not be found.")
                else -> callArguments[index] = value
            }
        }
        samMethod.valueParameters.forEachIndexed { index, param ->
            if (index == varargIndex) {
                activeInvocation?.chargeAllocation(varargValues.size.toLong(), 16L, 40L, position)
                callArguments[index] = ListValue(
                    varargValues,
                    symbolTable().assertToDataType(param.type),
                    symbolTable(),
                )
            } else if (callArguments[index] === UninitializedValue && param.defaultValue != null) {
                callArguments[index] = param.defaultValue.eval()
            }
        }
        val lambdaParamCount = samLambda.value.valueParameters.size
        val lambdaArgs = if (lambdaParamCount == callArguments.size) {
            callArguments
        } else {
            Array(lambdaParamCount) { idx -> if (idx < callArguments.size) callArguments[idx] else UninitializedValue }
        }
        return samLambda.interpreter.runReentry(samLambda.runHandle, position) {
            samLambda.interpreter.evalFunctionCallValue(
                arguments = lambdaArgs,
                typeArguments = EMPTY_TYPE_NODES,
                callPosition = position,
                functionNode = samLambda.value,
                extraScopeParameters = emptyMap(),
                extraTypeResolutions = emptyList(),
                extraSymbols = samLambda.symbolRefs,
            )
        }
    }

    private fun FunctionCallNode.evalCreateClassInstanceWithSecondaryConstructor(
        clazz: ClassDefinition,
        secCtor: SecondaryConstructorNode,
        typeArguments: List<TypeNode>,
        replaceArguments: Map<Int, Any?> = emptyMap(),
    ): ClassInstance {
        val resolvedDataTypes = typeArguments.map { symbolTable().assertToDataType(it) }.toTypedArray()
        val varargIndex = varargIndexOf(secCtor.valueParameters)
        val evaluatedValues = arguments.mapIndexed { i, a -> if (i in replaceArguments) replaceArguments[i] else a.value.eval() }
        val paramIndices = argumentParameters(
            argumentNames = arguments.map { it.name },
            isLastArgumentLambda = evaluatedValues.lastOrNull() is LambdaValue,
            parameterNames = secCtor.valueParameters.map { it.name },
            varargIndex = varargIndex,
        )
        val callArguments = Array<Any?>(secCtor.valueParameters.size) { UninitializedValue }
        val varargValues = ArrayList<Any?>()
        evaluatedValues.forEachIndexed { i, value ->
            when (val index = paramIndices[i]) {
                varargIndex -> {
                    if (arguments[i].isSpread) {
                        varargValues.addAll(unpackSpreadArray(value, arguments[i].position))
                    } else {
                        varargValues += unwrapAnnotated(value)
                    }
                }
                -1 -> throw RuntimeException("Named argument `${arguments[i].name}` could not be found.")
                else -> callArguments[index] = value
            }
        }

        val inv = activeInvocation
        if (inv != null) {
            inv.checkCallDepth(callStack.functionCallDepth, position)
            inv.enterCall(position)
        } else if (callStack.functionCallDepth >= executionEnvironment.limits.callDepth) {
            throw ExecutionLimitException("calls nest deeper than ${executionEnvironment.limits.callDepth}", position, LimitKind.CALL_DEPTH)
        }
        callStack.push(
            functionFullQualifiedName = "class",
            scopeType = ScopeType.ClassInitializer,
            callPosition = this.position,
            isFunctionCall = false,
            countsTowardCallDepth = true,
        )
        try {
            val symbolTable = callStack.currentSymbolTable()
            clazz.typeParameters.forEachIndexed { index, tp ->
                if (index < resolvedDataTypes.size) {
                    symbolTable.declareTypeAlias(tp.position, tp.name, tp.typeUpperBound)
                    symbolTable.declareTypeAliasResolution(tp.position, tp.name, resolvedDataTypes[index])
                }
            }
            val typeArgumentByName = clazz.typeParameters.mapIndexedNotNull { index, tp ->
                resolvedDataTypes.getOrNull(index)?.let { tp.name to it.toTypeNode() }
            }.toMap()
            secCtor.valueParameters.forEachIndexed { index, param ->
                val resolvedParamType = param.type.resolveGenericParameterTypeArguments(typeArgumentByName)
                val value = if (index == varargIndex) {
                    activeInvocation?.chargeAllocation(varargValues.size.toLong(), 16L, 40L, position)
                    ListValue(varargValues, symbolTable.assertToDataType(resolvedParamType), symbolTable)
                } else {
                    if (callArguments[index] !== UninitializedValue) callArguments[index] else param.defaultValue!!.eval()
                }
                symbolTable.declareProperty(param.position, param.transformedRefName!!, resolvedParamType, false)
                symbolTable.assign(param.transformedRefName!!, value)
            }

            val instance = when (secCtor.delegationKind) {
                ConstructorDelegationKind.THIS -> {
                    secCtor.delegatedCall!!.eval() as ClassInstance
                }
                ConstructorDelegationKind.SUPER, ConstructorDelegationKind.NONE -> {
                    val parentInstance = secCtor.delegatedCall?.eval() as? ClassInstance
                    constructClassInstance(
                        callArguments = EMPTY_ARGS,
                        callPosition = position,
                        typeArguments = resolvedDataTypes,
                        clazz = clazz,
                        precomputedParentInstance = parentInstance,
                    )
                }
            }

            if (secCtor.body != null) {
                callStack.push(functionFullQualifiedName = "${clazz.fullQualifiedName}.constructor", scopeType = ScopeType.ClassMemberFunction, callPosition = secCtor.position)
                try {
                    val bodyScope = callStack.currentSymbolTable()
                    val thisTypeNode = TypeNode(secCtor.position, instance.clazz!!.fullQualifiedName, resolvedDataTypes.map { it.toTypeNode() }.emptyToNull(), false)
                    bodyScope.declareProperty(secCtor.position, "this", thisTypeNode, false)
                    bodyScope.assign("this", instance)
                    val declaredBodyThis = mutableSetOf(instance.clazz!!.fullQualifiedName)
                    bodyScope.declareProperty(secCtor.position, "this/${instance.clazz!!.fullQualifiedName}", thisTypeNode, false)
                    bodyScope.assign("this/${instance.clazz!!.fullQualifiedName}", instance)
                    var supCur = instance.clazz!!.superClass
                    while (supCur != null) {
                        if (declaredBodyThis.add(supCur.fullQualifiedName)) {
                            bodyScope.declareProperty(secCtor.position, "this/${supCur.fullQualifiedName}", thisTypeNode, false)
                            bodyScope.assign("this/${supCur.fullQualifiedName}", instance)
                        }
                        supCur = supCur.superClass
                    }
                    instance.clazz!!.getAllSuperInterfaces().forEach { iface ->
                        if (declaredBodyThis.add(iface.fullQualifiedName)) {
                            bodyScope.declareProperty(secCtor.position, "this/${iface.fullQualifiedName}", thisTypeNode, false)
                            bodyScope.assign("this/${iface.fullQualifiedName}", instance)
                        }
                    }
                    if (instance.clazz?.superClass != null) {
                        bodyScope.declareProperty(secCtor.position, "super", thisTypeNode, false)
                        bodyScope.assign("super", instance)
                    }
                    try {
                        secCtor.body.eval()
                    } catch (r: NormalReturnException) {
                        if (r.returnToLabel.isNotEmpty() || r.returnToAddress.isNotEmpty()) {
                            throw r
                        }
                        releaseReturnException(r)
                        // Early `return` inside secondary constructor body returns the constructed instance
                    }
                } finally {
                    callStack.pop(ScopeType.ClassMemberFunction)
                }
            }

            return instance
        } finally {
            callStack.pop(ScopeType.ClassInitializer)
            inv?.exitCall()
        }
    }

    fun constructClassInstance(
        callArguments: Array<Any?>,
        callPosition: SourcePosition,
        typeArguments: Array<DataType>,
        clazz: ClassDefinition,
        precomputedParentInstance: ClassInstance? = null,
    ): ClassInstance {
        val superInv = clazz.superClassInvocation
        val parentInstance = precomputedParentInstance ?: when {
            superInv == null -> null
            clazz.superClass?.fullQualifiedName == "Any" &&
                superInv.arguments.isEmpty() &&
                superInv.functionRefName == "Any" -> getOrCreateAnyParent()
            else -> {
                callStack.push("super", ScopeType.Class, SourcePosition("TODO", 1, 1)) // TODO filename
                typeArguments.forEachIndexed { index, dataType ->
                    val typeParameter = clazz.typeParameters[index]
                    symbolTable().declareTypeAlias(typeParameter.position, typeParameter.name, typeParameter.typeUpperBound)
                    symbolTable().declareTypeAliasResolution(typeParameter.position, typeParameter.name, dataType)
                }
                try {
                    superInv.eval() as ClassInstance?
                } finally {
                    callStack.pop(ScopeType.Class)
                }
            }
        }

        val symbolTable = callStack.currentSymbolTable()
        val propSlots = clazz.orderedInitializersAndPropertyDeclarations.size.toLong() +
            (clazz.primaryConstructor?.parameters?.size?.toLong() ?: 0L)
        activeInvocation?.chargeAllocation(propSlots, 16L, 48L, callPosition)
        val typeArgsList = if (typeArguments.isEmpty()) emptyList() else typeArguments.asList()
        val instance = ClassInstance(symbolTable, clazz.fullQualifiedName, clazz, typeArgsList, parentInstance = parentInstance)
        if (clazz.isCompanionObject) {
            companionInstances[clazz.fullQualifiedName] = instance
        }

        val primaryParams = clazz.primaryConstructor?.parameters
        val hasInitializers = clazz.orderedInitializersAndPropertyDeclarations.isNotEmpty()
        var nonPropertyArguments: MutableMap<String, Pair<ClassParameterNode, Any?>>? = null
        if (primaryParams != null) {
            for (index in primaryParams.indices) {
                val it = primaryParams[index]
                val value = callArguments[index]
                if (it.isProperty) {
                    instance.assignByDeclaredName(this@Interpreter, it.parameter.name, value)
                } else if (hasInitializers) {
                    val map = nonPropertyArguments ?: HashMap<String, Pair<ClassParameterNode, Any?>>(4).also { nonPropertyArguments = it }
                    map[it.parameter.transformedRefName!!] = Pair(it, value)
                }
            }
        }

        if (!hasInitializers) {
            return instance
        }

        // move nonPropertyArguments from outer scope into inner scope
        nonPropertyArguments?.keys?.forEach {
            symbolTable.undeclareProperty(it)
        }

        // variable "this" is available after primary constructor
        val instanceClazz = instance.clazz!!
        val instanceType = instance.type()
        symbolTable.declareAndAssignProperty(callPosition, "this", instanceType, false, instance)
        symbolTable.declareAndAssignProperty(callPosition, "this/${instanceClazz.fullQualifiedName}", instanceType, false, instance)
        if (instanceClazz.superClass != null || instanceClazz.superInterfaces.isNotEmpty()) {
            val declaredInitThis = mutableSetOf(instanceClazz.fullQualifiedName)
            var supCur = instanceClazz.superClass
            while (supCur != null) {
                if (declaredInitThis.add(supCur.fullQualifiedName)) {
                    symbolTable.declareAndAssignProperty(callPosition, "this/${supCur.fullQualifiedName}", instanceType, false, instance)
                }
                supCur = supCur.superClass
            }
            if (instanceClazz.superInterfaces.isNotEmpty() || instanceClazz.superClass != null) {
                instanceClazz.getAllSuperInterfaces().forEach { iface ->
                    if (declaredInitThis.add(iface.fullQualifiedName)) {
                        symbolTable.declareAndAssignProperty(callPosition, "this/${iface.fullQualifiedName}", instanceType, false, instance)
                    }
                }
            }
        }

        if (instanceClazz.superClass != null) {
            // a hack to resolve the "super" keyword. See documentation
            symbolTable.declareAndAssignProperty(callPosition, "super", instanceType, false, instance)
        }

        val typeParametersAndArguments = if (clazz.typeParameters.isEmpty()) {
            emptyList()
        } else {
            clazz.typeParameters.mapIndexed { index, tp ->
                TypeParameterNode(tp.position, tp.name, typeArguments[index].toTypeNode())
            }
        }
        val typeArgumentByName = if (typeParametersAndArguments.isEmpty()) {
            emptyMap()
        } else {
            typeParametersAndArguments.associate { it.name to it.typeUpperBound!! }
        }

        val hasNonPropArgs = nonPropertyArguments != null && nonPropertyArguments!!.isNotEmpty()
        for (i in clazz.orderedInitializersAndPropertyDeclarations.indices) {
            val it = clazz.orderedInitializersAndPropertyDeclarations[i]
            if (hasNonPropArgs) {
                callStack.push(
                    functionFullQualifiedName = "init-property",
                    scopeType = ScopeType.ClassInitializer,
                    callPosition = callPosition
                )
            }
            try {
                val innerSymbolTable = callStack.currentSymbolTable()
                if (hasNonPropArgs) {
                    nonPropertyArguments!!.forEach { entry ->
                        val paramTypeNode = if (typeArgumentByName.isEmpty()) {
                            entry.value.first.parameter.type
                        } else {
                            entry.value.first.parameter.type.resolveGenericParameterTypeArguments(typeArgumentByName)
                        }
                        val paramDataType = innerSymbolTable.assertToDataType(paramTypeNode)
                        innerSymbolTable.declareAndAssignProperty(callPosition, entry.value.first.transformedRefNameInBody!!, paramDataType, false, entry.value.second)
                    }
                }
                when (it) {
                    is PropertyDeclarationNode -> {
                        if (it.foldedConstValue != null) {
                            instance.assignByDeclaredName(this@Interpreter, it.name, constFoldedToRuntimeValue(it.foldedConstValue!!))
                        } else if (it.initialValue != null) {
                            val isCoercible = isCoercibleNumericLiteralNode(it.initialValue)
                            val coerced: Any? = if (isCoercible) {
                                val propTypeNode = if (typeArgumentByName.isEmpty()) it.type else it.type.resolveGenericParameterTypeArguments(typeArgumentByName)
                                val propDataType = innerSymbolTable.assertToDataType(propTypeNode)
                                val evaluated: Any? = if (isValidIntegerLiteralAssignToLong(it.initialValue, propDataType)) {
                                    evalCoercedLongLiteral(it.initialValue) ?: it.initialValue.eval()
                                } else {
                                    it.initialValue.eval()
                                }
                                coerceNumericLiteralAtRuntime(it.initialValue, evaluated, propDataType)
                            } else {
                                it.initialValue.eval()
                            }
                            if (it.hasBackingField && it.accessors != null) {
                                instance.initBackingField(it.name, coerced)
                            } else {
                                instance.assignByDeclaredName(this@Interpreter, it.name, coerced)
                            }
                        }
                    }

                    is ClassInstanceInitializerNode -> {
                        if (typeParametersAndArguments.isEmpty()) {
                            it.block.eval()
                        } else {
                            val init = FunctionDeclarationNode(
                                position = it.position,
                                name = "init",
                                declaredReturnType = TypeNode(it.position, "Unit", null, false),
                                valueParameters = emptyList(),
                                body = it.block
                            )
                            evalFunctionCallValue(
                                callNode = FunctionCallNode(
                                    function = init, /* not used */
                                    arguments = emptyList(),
                                    declaredTypeArguments = emptyList(),
                                    position = callPosition,
                                ),
                                functionNode = init,
                                extraScopeParameters = emptyMap(),
                                extraTypeResolutions = typeParametersAndArguments /* type arguments */,
                            )
                        }
                    }

                    else -> Unit
                }
            } finally {
                if (hasNonPropArgs) {
                    callStack.pop(ScopeType.ClassInitializer)
                }
            }
        }
        return instance
    }

    fun FunctionCallNode.evalClassMemberAnyFunctionCall(
        subject: Any?,
        function: FunctionDeclarationNode,
        replaceArguments: Map<Int, Any?> = emptyMap(),
        extraPropertyHolders: Map<String, RuntimeValueAccessor> = emptyMap(),
    ): Any? {
        // Direct tail-recursive member/extension bounce: skip ScopeType.ClassMemberFunction push/pop completely!
        if (this.isTailRecursiveCall) {
            return evalFunctionCallValue(
                callNode = this,
                functionNode = function,
                extraScopeParameters = emptyMap(),
                extraTypeResolutions = emptyList(),
                replaceArguments = replaceArguments,
                subject = subject,
                extraPropertyHolders = extraPropertyHolders,
            )
        }

        // Fast path for host/stdlib CustomFunctionDeclarationNode: skip ScopeType.ClassMemberFunction when no default expressions need evaluation.
        if (function is CustomFunctionDeclarationNode && extraPropertyHolders.isEmpty()) {
            val varargIndex = function.varargIndex
            val paramCount = function.valueParameters.size
            val argCount = arguments.size
            val mightNeedDefault = function.hasDefaultParameters &&
                (varargIndex >= 0 || argCount < paramCount || hasNamedOrSpreadArgs)
            if (!mightNeedDefault && varargIndex < 0 && !hasNamedOrSpreadArgs && argCount == paramCount) {
                val callArguments = if (argCount == 0) {
                    EMPTY_ARGS
                } else {
                    Array(paramCount) { i ->
                        if (i in replaceArguments) replaceArguments[i] else arguments[i].value.eval()
                    }
                }
                val callTypeArgs = this.typeArguments
                val typeArgsArray = if (callTypeArgs.isEmpty()) EMPTY_TYPE_NODES else callTypeArgs.toTypedArray()
                return evalCustomFunctionDirect(
                    callPosition = position,
                    functionNode = function,
                    subject = subject,
                    arguments = callArguments,
                    typeArguments = typeArgsArray,
                    varargValues = null,
                    replaceArguments = replaceArguments,
                )
            }
            if (!function.hasDefaultParameters) {
                // Vararg or named/spread args, still guaranteed no default expressions!
                return evalFunctionCallValue(
                    callNode = this,
                    functionNode = function,
                    extraScopeParameters = emptyMap(),
                    extraTypeResolutions = emptyList(),
                    replaceArguments = replaceArguments,
                    subject = subject,
                )
            }
        }

        // The arguments are the caller's, evaluated before the call enters the receiver's scope: `box.of(this)` passes the
        // caller's `this`. A lambda is made where it always was, as the functions that call it expect.
        val evaluatedArray: Array<Any?>? = if (arguments.isEmpty()) {
            null
        } else {
            Array(arguments.size) { i ->
                val arg = arguments[i]
                if (arg.value !is LambdaLiteralNode) {
                    if (i in replaceArguments) replaceArguments[i] else arg.value.eval()
                } else {
                    UninitializedValue
                }
            }
        }
        return evalClassMemberAnyFunctionCallValue(position, subject, function.receiver, function) { typeResolutions ->
            evalFunctionCallValue(
                callNode = this,
                functionNode = function,
                extraScopeParameters = emptyMap(),
                extraTypeResolutions = typeResolutions /* type arguments */,
                replaceArguments = replaceArguments,
                subject = subject,
                evaluatedArray = evaluatedArray,
                extraPropertyHolders = extraPropertyHolders,
            )
        }
    }

    fun evalClassMemberAnyFunctionCall(
        position: SourcePosition,
        subject: Any?,
        function: CallableNode,
        arguments: Array<Any?>,
        typeArguments: Array<TypeNode> = emptyArray(),
        extraPropertyHolders: Map<String, RuntimeValueAccessor> = emptyMap(),
        extraSymbols: SymbolTable? = null,
    ): Any? {
        if (function is CustomFunctionDeclarationNode && extraSymbols == null && extraPropertyHolders.isEmpty()) {
            val varargIndex = function.varargIndex
            var missing = false
            for (i in function.valueParameters.indices) {
                if (i != varargIndex && (i >= arguments.size || arguments[i] === UninitializedValue)) {
                    missing = true
                    break
                }
            }
            if (!missing) {
                return evalCustomFunctionDirect(
                    callPosition = position,
                    functionNode = function,
                    subject = subject,
                    arguments = arguments,
                    typeArguments = typeArguments,
                    varargValues = null,
                )
            }
        }
        // An extension function names its receiver as it declares it, as a call written in the script does.
        val receiverType = (function as? FunctionDeclarationNode)?.receiver
            ?: (function as? LambdaLiteralNode)?.receiverType
            ?: runtimeTypeOf(subject, symbolTable()).toTypeNode()
        return evalClassMemberAnyFunctionCallValue(position, subject, receiverType, function) { typeResolutions ->
            evalFunctionCallValue(
                arguments = arguments,
                typeArguments = typeArguments,
                callPosition = position,
                functionNode = function,
                extraScopeParameters = emptyMap(),
                extraTypeResolutions = typeResolutions,
                extraSymbols = extraSymbols,
                subject = subject,
                extraPropertyHolders = extraPropertyHolders,
            )
        }
    }

    private inline fun evalClassMemberAnyFunctionCallValue(
        position: SourcePosition,
        subject: Any?,
        receiverType: TypeNode?,
        function: CallableNode,
        callOperation: (typeResolutions: List<TypeParameterNode>) -> Any?,
    ): Any? {
        callStack.push(functionFullQualifiedName = "class", scopeType = ScopeType.ClassMemberFunction, callPosition = position)
        try {
            val symbolTable = callStack.currentSymbolTable()
            val subjectType = runtimeTypeOf(subject, symbolTable)
            val thisHolder = RuntimeValueHolder(subjectType, false, subject)
            var declaredThisClassNames: MutableSet<String>? = null
            var singleDeclaredThisName: String? = null
            if (subjectType is ObjectType) {
                val rootClazz = subjectType.clazz
                if (rootClazz.superClass == null && rootClazz.superInterfaces.isEmpty()) {
                    singleDeclaredThisName = rootClazz.fullQualifiedName
                    symbolTable.putRuntimePropertyHolder("this/$singleDeclaredThisName", thisHolder)
                } else {
                    val set = HashSet<String>(4)
                    declaredThisClassNames = set
                    var clazz: ClassDefinition? = rootClazz
                    while (clazz != null) {
                        if (set.add(clazz.fullQualifiedName)) {
                            symbolTable.putRuntimePropertyHolder("this/${clazz.fullQualifiedName}", thisHolder)
                        }
                        clazz = clazz.superClass
                    }
                    if (rootClazz.superInterfaces.isNotEmpty() || rootClazz.superClass != null) {
                        val ifaces = rootClazz.getAllSuperInterfaces()
                        for (i in ifaces.indices) {
                            val fqn = ifaces[i].fullQualifiedName
                            if (set.add(fqn)) {
                                symbolTable.putRuntimePropertyHolder("this/$fqn", thisHolder)
                            }
                        }
                    }
                }
            } else {
                singleDeclaredThisName = subjectType.name
                symbolTable.putRuntimePropertyHolder("this/$singleDeclaredThisName", thisHolder)
            }
            if (receiverType != null) {
                val receiverIdentifier = if (function.typeParameters.isEmpty()) {
                    receiverType.descriptiveName()
                } else {
                    receiverType.resolveGenericParameterTypeToUpperBound(function.typeParameters).descriptiveName()
                }
                val alreadyDeclared = if (declaredThisClassNames != null) {
                    receiverIdentifier in declaredThisClassNames
                } else {
                    receiverIdentifier == singleDeclaredThisName
                }
                if (!alreadyDeclared) {
                    symbolTable.putRuntimePropertyHolder("this/$receiverIdentifier", thisHolder)
                }
            }
            symbolTable.putRuntimePropertyHolder("this", thisHolder)

            if (subject is ClassInstance) {
                // a hack to resolve "super". See documentation
                symbolTable.putRuntimePropertyHolder("super", thisHolder)
            }

            val instanceGenericTypeResolutions = if (subject is ClassInstance && subject.clazz!!.typeParameters.isNotEmpty()) {
                subject.clazz!!.typeParameters.mapIndexed { index, it ->
                    TypeParameterNode(it.position, it.name, subject.typeArguments[index].toTypeNode())
                }
            } else emptyList()

            return callOperation(instanceGenericTypeResolutions)
        } finally {
            callStack.pop(ScopeType.ClassMemberFunction)
        }
    }

    fun BlockNode.eval(): Any? {
        if (!hasDirectDeclarations) {
            var last: Any? = Unit
            for (i in statements.indices) {
                last = statements[i].eval()
            }
            return last
        }
        // additional scope because new variables can be declared in blocks of `if`, `while`, etc.
        // also, function parameters can be shadowed
        callStack.push(functionFullQualifiedName = null, scopeType = type, callPosition = position)
        return try {
            var last: Any? = Unit
            for (i in statements.indices) {
                last = statements[i].eval()
            }
            last
        } finally {
            callStack.pop(type)
        }
    }

    fun ReturnNode.eval() {
        val value: Any? = if (this.value != null) this.value.eval() else Unit
        throw acquireReturnException(returnToAddress = returnToAddress, returnToLabel = returnToLabel, value = value)
    }

    fun BreakNode.eval() {
        throw if (returnToLabel.isEmpty()) unlabeledBreakSingleton else NormalBreakException(returnToLabel)
    }

    fun ContinueNode.eval() {
        throw if (returnToLabel.isEmpty()) unlabeledContinueSingleton else NormalContinueException(returnToLabel)
    }

    fun IfNode.eval(): Any? {
        val conditionalValue = unwrapAnnotated(condition.eval()) as Boolean
        return if (conditionalValue) {
            if (trueBlock != null) trueBlock.eval() else Unit
        } else {
            if (falseBlock != null) falseBlock.eval() else Unit
        }
    }

    fun WhileNode.eval() {
        val myLabel = label?.label
        try {
            while (unwrapAnnotated(condition.eval()) as Boolean) {
                try {
                    body?.eval()
                } catch (e: NormalContinueException) {
                    if (e.label.isNotEmpty() && e.label != myLabel) throw e
                }
            }
        } catch (e: NormalBreakException) {
            if (e.label.isNotEmpty() && e.label != myLabel) throw e
        }
    }

    fun DoWhileNode.eval() {
        val myLabel = label?.label
        try {
            do {
                try {
                    body?.eval()
                } catch (e: NormalContinueException) {
                    if (e.label.isNotEmpty() && e.label != myLabel) throw e
                }
            } while (unwrapAnnotated(condition.eval()) as Boolean)
        } catch (e: NormalBreakException) {
            if (e.label.isNotEmpty() && e.label != myLabel) throw e
        }
    }

    fun ClassDeclarationNode.eval(
        deferMemberProperties: Boolean = false,
        deferredExtraClasses: MutableList<Triple<ClassDeclarationNode, ClassDefinition, List<PropertyDeclarationNode>>>? = null,
    ): Pair<ClassDefinition, List<PropertyDeclarationNode>> {
        val declarationScope = callStack.currentSymbolTable()
        val classType = TypeNode(
            position = position,
            name = fullQualifiedName,
            arguments = typeParameters.map { TypeNode(it.position, it.name, null, false) }.emptyToNull(),
            isNullable = false,
        )

        val explicitCompanion = declarations.filterIsInstance<ClassDeclarationNode>().singleOrNull { it.isCompanionObject }
        val nonCompanionDeclarations = declarations.filter { !(it is ClassDeclarationNode && it.isCompanionObject) }

        val superTypeNodes: List<TypeNode>
        val superClassInvocation: FunctionCallNode?
        if (isInterface) {
            superInvocations?.firstOrNull { it is FunctionCallNode }
                ?.let {
                    throw RuntimeException("Interface cannot inherit a class")
                }
            superTypeNodes = superInvocations?.filterIsInstance<TypeNode>() ?: emptyList()
            superClassInvocation = null
        } else {
            val superClassInvocations = superInvocations?.filterIsInstance<FunctionCallNode>()
            if ((superClassInvocations?.size ?: 0) > 1) {
                throw RuntimeException("A class can only inherit at most one other class")
            }
            superTypeNodes = superInvocations?.filterIsInstance<TypeNode>() ?: emptyList()
            superClassInvocation = superClassInvocations?.firstOrNull()
        }

        var superClass = (superClassInvocation?.function as? TypeNode)?.let { tn ->
            val expanded = runCatching { declarationScope.expandUserTypeAlias(tn) }.getOrDefault(tn)
            val lookupName = expanded.transformedRefName ?: expanded.name
            (declarationScope.findClass(lookupName) ?: declarationScope.findClass(tn.transformedRefName ?: tn.name))
                ?: throw RuntimeException("Super class `${tn.name}` not found")
        }?.first

        val resolvedInterfaceTypes = mutableListOf<TypeNode>()
        val superInterfacesList = mutableListOf<ClassDefinition>()
        var delegatedSuperTypeNode: TypeNode? = null
        superTypeNodes.forEach { tn ->
            val expanded = runCatching { declarationScope.expandUserTypeAlias(tn) }.getOrDefault(tn)
            val lookupName = expanded.transformedRefName ?: expanded.name
            val resolvedClazz = (symbolTable().findClass(lookupName) ?: symbolTable().findClass(tn.transformedRefName ?: tn.name))?.first
                ?: throw RuntimeException("Interface ${tn.name} cannot be found")
            if (!resolvedClazz.isInterface) {
                if (!isInterface && superClass == null) {
                    superClass = resolvedClazz
                    delegatedSuperTypeNode = TypeNode(expanded.position, expanded.name, expanded.arguments, expanded.isNullable, resolvedClazz.fullQualifiedName)
                } else {
                    throw RuntimeException("${tn.name} is not an interface")
                }
            } else {
                resolvedInterfaceTypes += TypeNode(expanded.position, expanded.name, expanded.arguments, expanded.isNullable, resolvedClazz.fullQualifiedName)
                superInterfacesList += resolvedClazz
            }
        }

        val allRawMemberProperties = (primaryConstructor?.parameters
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
                )
            } ?: emptyList()) + nonCompanionDeclarations.filterIsInstance<PropertyDeclarationNode>()

        val clazz: ClassDefinition
        callStack.push(fullQualifiedName, ScopeType.Class, position)
        try {
            typeParameters.forEach {
                callStack.currentSymbolTable().declareTypeAlias(position, it.name, it.typeUpperBound)
            }

            declarationScope.declareClass(position, ClassDefinition(
                currentScope = callStack.currentSymbolTable(),
                name = name,
                modifiers = modifiers,
                isInterface = isInterface,
                fullQualifiedName = fullQualifiedName,
                typeParameters = typeParameters,
                isInstanceCreationAllowed = true,
                primaryConstructor = primaryConstructor,
                rawMemberProperties = if (deferMemberProperties) emptyList() else allRawMemberProperties,
                memberFunctions = nonCompanionDeclarations
                    .filterIsInstance<FunctionDeclarationNode>()
                    .filter { it.receiver == null },
                orderedInitializersAndPropertyDeclarations = nonCompanionDeclarations
                    .filter { it is ClassInstanceInitializerNode || it is PropertyDeclarationNode },
                declarations = nonCompanionDeclarations,
                superClassInvocation = superClassInvocation,
                superClass = superClass,
                superInterfaceTypes = resolvedInterfaceTypes,
                superInterfaces = superInterfacesList,
                visibility = visibility,
                isSealed = isSealed,
                isObject = isObject,
                isCompanionObject = isCompanionObject,
                isValue = isValue,
                isFunInterface = isFunInterface,
            ).also {
                clazz = it
                it.enumEntryNames = enumEntries.map { e -> e.name }
                it.secondaryConstructors += nonCompanionDeclarations.filterIsInstance<SecondaryConstructorNode>()
                it.delegatedSuperTypeNode = delegatedSuperTypeNode
                it.attachToInterpreter(this@Interpreter)
                if (isFunInterface) {
                    val resolverForSam = ClassMemberResolver.create(symbolTable(), it, null)
                    val allIfaces = listOf(it) + it.getAllSuperInterfaces()
                    val methodsBySig = linkedMapOf<String, MutableList<Pair<ClassDefinition, FunctionDeclarationNode>>>()
                    for (iface in allIfaces) {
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
                    it.samMethod = abstractMethods.singleOrNull()
                }
            })
            // register extension functions in global scope
            nonCompanionDeclarations
                .filterIsInstance<FunctionDeclarationNode>()
                .filter { it.receiver != null }
                .forEach { globalScope.declareExtensionFunction(it.position, it.transformedRefName!!, it) }
        } finally {
            callStack.pop(ScopeType.Class)
        }

        // companion object (explicit or implicit)
        if (!isCompanionObject) {
            val compName = explicitCompanion?.name ?: "Companion"
            val compFqn = explicitCompanion?.fullQualifiedName ?: "$fullQualifiedName.Companion"
            val enumValueOfFunctions: List<FunctionDeclarationNode> = if (ClassModifier.enum in modifiers) {
                listOf(CustomFunctionDeclarationNode(
                    CustomFunctionDefinition(
                        position = position,
                        receiverType = compFqn,
                        functionName = "valueOf",
                        returnType = classType.descriptiveName(),
                        parameterTypes = listOf(CustomFunctionParameter("value", "String")),
                        executable = { interpreter, receiver, args, typeArgs ->
                            val value: String = args[0] as String
                            clazz.enumValues[value]
                                ?: throwEvalRuntimeException(
                                    position,
                                    "Enum value '$value' not found in class $name"
                                )
                        }
                    ),
                    transformedRefName = executionEnvironment.findGeneratedMapping(
                        type = ExecutionEnvironment.SymbolType.Function,
                        receiverType = compFqn,
                        name = "valueOf",
                    ).transformedName,
                ))
            } else emptyList()

            val compClazz = if (explicitCompanion != null) {
                val compSuperInvocations = explicitCompanion.superInvocations
                val compSuperClassInv = compSuperInvocations?.filterIsInstance<FunctionCallNode>()?.firstOrNull()
                val compSuperClass = (compSuperClassInv?.function as? TypeNode)?.let { tn ->
                    val expanded = runCatching { declarationScope.expandUserTypeAlias(tn) }.getOrDefault(tn)
                    val lookupName = expanded.transformedRefName ?: expanded.name
                    (declarationScope.findClass(lookupName) ?: declarationScope.findClass(tn.transformedRefName ?: tn.name))?.first
                }
                val compIfaceTypes = mutableListOf<TypeNode>()
                val compSuperIfaces = compSuperInvocations?.filterIsInstance<TypeNode>().orEmpty().map { tn ->
                    val expanded = runCatching { declarationScope.expandUserTypeAlias(tn) }.getOrDefault(tn)
                    val lookupName = expanded.transformedRefName ?: expanded.name
                    val ic = (symbolTable().findClass(lookupName) ?: symbolTable().findClass(tn.transformedRefName ?: tn.name))!!.first
                    compIfaceTypes += TypeNode(expanded.position, expanded.name, expanded.arguments, expanded.isNullable, ic.fullQualifiedName)
                    ic
                }
                val compRawProps = explicitCompanion.declarations.filterIsInstance<PropertyDeclarationNode>()
                val cd = ClassDefinition(
                    currentScope = callStack.currentSymbolTable(),
                    name = "$name.$compName",
                    fullQualifiedName = compFqn,
                    modifiers = emptySet(),
                    typeParameters = emptyList(),
                    isInstanceCreationAllowed = false,
                    orderedInitializersAndPropertyDeclarations = explicitCompanion.declarations
                        .filter { it is ClassInstanceInitializerNode || it is PropertyDeclarationNode },
                    declarations = explicitCompanion.declarations,
                    rawMemberProperties = if (deferMemberProperties) emptyList() else compRawProps,
                    memberFunctions = explicitCompanion.declarations
                        .filterIsInstance<FunctionDeclarationNode>()
                        .filter { it.receiver == null } + enumValueOfFunctions,
                    primaryConstructor = null,
                    superClassInvocation = compSuperClassInv,
                    superClass = compSuperClass,
                    superInterfaceTypes = compIfaceTypes,
                    superInterfaces = compSuperIfaces,
                    visibility = explicitCompanion.visibility,
                    isObject = true,
                    isCompanionObject = true,
                ).also {
                    it.enclosingClassFqn = fullQualifiedName
                    it.attachToInterpreter(this@Interpreter)
                }
                declarationScope.declareClass(explicitCompanion.position, cd)
                explicitCompanion.declarations
                    .filterIsInstance<FunctionDeclarationNode>()
                    .filter { it.receiver != null }
                    .forEach { globalScope.declareExtensionFunction(it.position, it.transformedRefName!!, it) }
                if (deferMemberProperties && deferredExtraClasses != null) {
                    deferredExtraClasses += Triple(explicitCompanion, cd, compRawProps)
                }
                cd
            } else {
                ClassDefinition(
                    currentScope = callStack.currentSymbolTable(),
                    name = "$name.Companion",
                    fullQualifiedName = compFqn,
                    modifiers = emptySet(),
                    typeParameters = emptyList(),
                    isInstanceCreationAllowed = false,
                    orderedInitializersAndPropertyDeclarations = emptyList(),
                    declarations = emptyList(),
                    rawMemberProperties = emptyList(),
                    memberFunctions = enumValueOfFunctions,
                    primaryConstructor = null,
                    isObject = true,
                    isCompanionObject = true,
                ).also {
                    it.enclosingClassFqn = fullQualifiedName
                    it.attachToInterpreter(this@Interpreter)
                    declarationScope.declareClass(position, it)
                }
            }
            clazz.companionObject = compClazz
            clazz.companionObjectName = compName

            // creating enum values (deferred in module mode until all class properties & functions are registered)
            if (ClassModifier.enum in modifiers) {
                if (!deferMemberProperties) {
                    clazz.enumValues = enumEntries.associate {
                        val instance = it.call!!.eval() as ClassInstance
                        it.name to instance
                    }
                }

                ExtensionProperty(
                    declaredName = "entries",
                    receiver = compFqn,
                    type = "List<${classType.descriptiveName()}>",
                    getter = { interpreter, _, _ ->
                        interpreter.chargeAllocation(clazz.enumValues.size.toLong(), 8L, 40L)
                        ListValue(clazz.enumValues.values.toList(), interpreter.symbolTable().assertToDataType(classType), interpreter.symbolTable())
                    }
                ).also {
                    val transformedName = executionEnvironment.findGeneratedMapping(
                        type = ExecutionEnvironment.SymbolType.ExtensionProperty,
                        receiverType = compFqn,
                        name = "entries",
                    ).transformedName
                    it.transformedName = transformedName
                    symbolTable().declareExtensionProperty(position, transformedName, it)
                }
            }
        }
        return clazz to if (deferMemberProperties) allRawMemberProperties else emptyList()
    }

    fun NavigationNode.eval(): Any? {
        resolvedPackageTarget?.let { return it.eval() }
        if (memberType == NavigationNode.MemberType.Companion && companionClassFqn != null) {
            val compClazz = symbolTable().findClassDef(companionClassFqn!!)
                ?: throw RuntimeException("Companion class `$companionClassFqn` not found")
            return getOrCreateCompanionInstance(compClazz, position)
        }
        val obj = subject.eval()
            .let { resolveSuperKeyword(it) }
        return readOnEvaluatedSubject(obj)
    }

    fun IndexOpNode.eval(): Any? {
        if (hasFunctionCall == true) {
            return call!!.eval()
        } else {
            return subject.eval()
        }
    }

    fun AsOpNode.eval(): Any? {
        val value = expression.eval()
        val st = symbolTable()
        val targetType = st.typeNodeToDataType(type) ?: throw RuntimeException("Unknown type `${type.descriptiveName()}`")
        val valType = runtimeTypeOf(value, st)
        return if (targetType.isCastableFrom(valType)) {
            value
        } else if (isNullable) {
            null
        } else {
            throw EvaluateTypeCastException(st, callStack.getStacktrace(position), valType.descriptiveName, targetType.descriptiveName)
        }
    }

    fun LambdaLiteralNode.eval(): LambdaValue {
        val refs = this.accessedRefs!!
        val currentSymbolTable = callStack.currentSymbolTable()
        val runtimeRefs = SymbolTable(Int.MAX_VALUE, "lambda-symbol-ref", ScopeType.Closure, currentSymbolTable.rootScope)
        refs.properties.forEach {
            runtimeRefs.putRuntimePropertyHolder(it, currentSymbolTable.getPropertyHolder(it))
        }
        refs.functions.forEach {
            runtimeRefs.declareFunction(position, it, currentSymbolTable.findFunctionNode(it)!!)
        }
        refs.extensionFunctions.forEach {
            val extensionFunction = currentSymbolTable.findExtensionFunctionWithReceiver(it)!!
            runtimeRefs.declareExtensionFunction(position, it, extensionFunction.second, extensionFunction.first)
        }
        refs.classes.forEach {
            runtimeRefs.declareClass(position, currentSymbolTable.findClassDef(it)!!)
        }
        refs.typeAlias.forEach {
            val aliasUpper = currentSymbolTable.findTypeAlias(it)?.first ?: return@forEach
            val resolution = currentSymbolTable.findTypeAliasResolution(it) ?: return@forEach
            runtimeRefs.declareTypeAlias(position, it, aliasUpper.toTypeNode(), currentSymbolTable)
            runtimeRefs.declareTypeAliasResolution(position, it, resolution)
        }

        val lambdaType = callStack.currentSymbolTable().typeNodeToDataType(type!!) as FunctionType
        activeInvocation?.chargeAllocation(refs.properties.size.toLong(), 16L, 48L, position)
        return LambdaValue(this, lambdaType, runtimeRefs, this@Interpreter)
    }

    fun InfixFunctionCallNode.eval(): Any? {
        val callNode = call
        if (callNode != null) {
            val res = callNode.eval()
            if (functionName == "!in") {
                return !(unwrapAnnotated(res) as Boolean)
            }
            return res
        }

        val n1 = node1.eval()
        return when (functionName) {
            "to" -> {
                val u1 = unwrapAnnotated(n1)
                val u2 = unwrapAnnotated(node2.eval())
                val st = symbolTable()
                activeInvocation?.chargeAllocation(2L, 16L, 32L, position)
                PairValue(u1 to u2, runtimeTypeOf(u1, st), runtimeTypeOf(u2, st), st)
            }
            "is", "!is" -> {
                val st = symbolTable()
                val type = st.assertToDataType(node2 as TypeNode)
                val isType = type.isAssignableFrom(runtimeTypeOf(n1, st))
                if (functionName == "is") isType else !isType
            }
            "shl", "shr", "ushr", "and", "or", "xor" -> {
                val n2 = node2.eval()
                evalBuiltinBitwiseInfix(functionName, n1, n2)
            }
            else -> throw RuntimeException("Unknown infix function `$functionName`")
        }
    }

    private fun evalBuiltinBitwiseInfix(op: String, aRaw: Any?, bRaw: Any?): Any {
        val a = unwrapAnnotated(aRaw)
        val b = unwrapAnnotated(bRaw)
        return when (op) {
            "shl" -> {
                val shift = b as Int
                when (a) {
                    is Int -> a shl shift
                    is Long -> a shl shift
                    is UInt -> a shl shift
                    is ULong -> a shl shift
                    else -> throw RuntimeException("Unsupported `shl` receiver `${describeValueType(a)}`")
                }
            }
            "shr" -> {
                val shift = b as Int
                when (a) {
                    is Int -> a shr shift
                    is Long -> a shr shift
                    is UInt -> a shr shift
                    is ULong -> a shr shift
                    else -> throw RuntimeException("Unsupported `shr` receiver `${describeValueType(a)}`")
                }
            }
            "ushr" -> {
                val shift = b as Int
                when (a) {
                    is Int -> a ushr shift
                    is Long -> a ushr shift
                    else -> throw RuntimeException("Unsupported `ushr` receiver `${describeValueType(a)}`")
                }
            }
            "and" -> when (a) {
                is Int -> a and (b as Int)
                is Long -> a and (b as Long)
                is UByte -> a and (b as UByte)
                is UShort -> a and (b as UShort)
                is UInt -> a and (b as UInt)
                is ULong -> a and (b as ULong)
                is Boolean -> a and (b as Boolean)
                else -> throw RuntimeException("Unsupported `and` receiver `${describeValueType(a)}`")
            }
            "or" -> when (a) {
                is Int -> a or (b as Int)
                is Long -> a or (b as Long)
                is UByte -> a or (b as UByte)
                is UShort -> a or (b as UShort)
                is UInt -> a or (b as UInt)
                is ULong -> a or (b as ULong)
                is Boolean -> a or (b as Boolean)
                else -> throw RuntimeException("Unsupported `or` receiver `${describeValueType(a)}`")
            }
            "xor" -> when (a) {
                is Int -> a xor (b as Int)
                is Long -> a xor (b as Long)
                is UByte -> a xor (b as UByte)
                is UShort -> a xor (b as UShort)
                is UInt -> a xor (b as UInt)
                is ULong -> a xor (b as ULong)
                is Boolean -> a xor (b as Boolean)
                else -> throw RuntimeException("Unsupported `xor` receiver `${describeValueType(a)}`")
            }
            else -> throw RuntimeException("Unknown bitwise infix `$op`")
        }
    }

    fun ElvisOpNode.eval(): Any? {
        val result = primaryNode.eval()
        if (result != null) {
            return result
        }
        return fallbackNode.eval()
    }

    fun asThrowableValue(value: Any?, position: SourcePosition = providedCallPosition): ThrowableValue {
        var cur: Any? = unwrapAnnotated(value)
        while (cur !is ThrowableValue && cur is ClassInstance) {
            cur = cur.parentInstance
        }
        if (cur !is ThrowableValue) {
            throw EvaluateTypeCastException(
                currentScope = symbolTable(),
                stacktrace = callStack.getStacktrace(position),
                valueType = describeValueType(value),
                targetType = "Throwable",
            )
        }
        if (value === cur) {
            return cur
        }
        val st = symbolTable()
        val runtimeClazz = st.findClassDef(runtimeTypeOf(value, st).name)
            ?: (value as? ClassInstance)?.clazz
            ?: cur.clazz
        return ThrowableValue(
            currentScope = st,
            message = cur.message,
            cause = cur.cause,
            stacktrace = cur.stacktrace,
            thisClazz = runtimeClazz,
        ).also { wrapped ->
            if (value is ClassInstance) {
                wrapped.copyMemberPropertiesFrom(value)
            }
        }
    }

    fun ThrowNode.eval(): Nothing {
        val initialResult = value.eval()
        val result = asThrowableValue(initialResult, position)
        throw EvaluateRuntimeException(stacktrace = callStack.getStacktrace(position), error = result)
    }

    fun throwEvalRuntimeException(position: SourcePosition, message: String): Nothing {
        val stacktrace = callStack.getStacktrace(position)
        val error = ExceptionValue(
            currentScope = symbolTable(),
            message = message,
            cause = null,
            stacktrace = stacktrace,
            thisClazz = ExceptionValue.clazz,
        )
        throw EvaluateRuntimeException(stacktrace = stacktrace, error = error)
    }

    fun TryNode.eval(): Any? {
        val inv = activeInvocation
        var pendingReturn: NormalReturnException? = null
        val result = try {
            mainBlock.eval()
        } catch (e: NormalControlFlowException) {
            if (e is NormalReturnException) pendingReturn = e
            throw e
        } catch (e: ExecutionLimitException) {
            inv?.recordAbort(e)
            throw e
        } catch (e: EvaluateRuntimeException) {
            if (inv?.isAborted == true) throw inv.abortCause!!
            var caught = false
            var handled: Any? = null
            for (catch in catchBlocks) {
                if (symbolTable().assertToDataType(catch.catchType).isAssignableFrom(e.error.type())) {
                    handled = try {
                        catch.eval(e.error)
                    } catch (ce: NormalReturnException) {
                        pendingReturn = ce
                        throw ce
                    }
                    caught = true
                    break
                }
            }
            if (!caught) throw e
            handled
        } catch (e: Throwable) {
            if (inv?.isAborted == true) throw inv.abortCause!!
            if (e is InterpreterInvariantError || isHostFatalError(e)) {
                throw e
            }
            var caught = false
            var handled: Any? = null
            for (catch in catchBlocks) {
                if (catch.catchType.name == "Throwable") {
                    handled = try {
                        catch.eval(e.toValue())
                    } catch (ce: NormalReturnException) {
                        pendingReturn = ce
                        throw ce
                    }
                    caught = true
                    break
                }
            }
            if (!caught) throw e
            handled
        } finally {
            // On irrevocable sandbox abort, stop user execution immediately (do not run user `finally`).
            if (inv?.isAborted != true) {
                try {
                    finallyBlock?.eval()
                } catch (finEx: Throwable) {
                    // finally threw a new control-flow or runtime exception replacing any pending return
                    pendingReturn?.let { releaseReturnException(it) }
                    throw finEx
                }
            } else {
                pendingReturn?.let { releaseReturnException(it) }
            }
        }
        inv?.checkNotAborted(position)
        return result
    }

    /**
     * Executes [block] catching script-level runtime exceptions into [onFailure], while ALWAYS
     * propagating [ExecutionLimitException], [NormalControlFlowException], [InterpreterInvariantError],
     * host fatal errors, and sticky aborted invocations.
     */
    fun <R> runScriptCatching(
        onSuccess: (Any?) -> R,
        onFailure: (ThrowableValue) -> R,
        block: () -> Any?,
    ): R {
        val inv = activeInvocation
        return try {
            val value = block()
            inv?.checkNotAborted(providedCallPosition)
            onSuccess(value)
        } catch (e: ExecutionLimitException) {
            inv?.recordAbort(e)
            throw e
        } catch (e: NormalControlFlowException) {
            throw e
        } catch (e: EvaluateRuntimeException) {
            if (inv?.isAborted == true) throw inv.abortCause!!
            onFailure(e.error)
        } catch (e: Throwable) {
            if (inv?.isAborted == true) throw inv.abortCause!!
            if (e is InterpreterInvariantError || isHostFatalError(e)) {
                throw e
            }
            onFailure(e.toValue())
        }
    }

    fun rethrowScriptException(error: ThrowableValue): Nothing {
        throw EvaluateRuntimeException(
            stacktrace = callStack.getStacktrace(providedCallPosition),
            error = error,
        )
    }

    fun Throwable.toValue(): ThrowableValue {
        val effectivePolicy = activeInvocation?.policy ?: executionEnvironment.policy
        val displayName = if (effectivePolicy.sanitizeHostExceptions) {
            standardScriptExceptionName(this) ?: "HostException"
        } else {
            this.fullClassName
        }
        return ThrowableValue(symbolTable(), message, cause?.toValue(), emptyList(), displayName)
    }

    fun CatchNode.eval(value: ThrowableValue): Any? {
        callStack.push("<catch>", ScopeType.Catch, position)
        return try {
            valueTransformedRefName?.let { valueTransformedRefName ->
                symbolTable().declareProperty(
                    position = position,
                    name = valueTransformedRefName,
                    type = catchType,
                    isMutable = false,
                )
                symbolTable().assign(name = valueTransformedRefName, value = value)
            }
            block.eval()
        } finally {
            callStack.pop(ScopeType.Catch)
        }
    }

    fun WhenNode.eval(): Any? {
        callStack.push("<when>", ScopeType.WhenOuter, position)
        try {
            val subjectValue: Any? = if (subject != null) subject.value.eval() else Unit
            if (subject?.hasValueDeclaration() == true) {
                subject.valueTransformedRefName?.let { valueTransformedRefName ->
                    symbolTable().declareProperty(
                        position = position,
                        name = valueTransformedRefName,
                        type = subject.type!!,
                        isMutable = false,
                    )
                    symbolTable().assign(name = valueTransformedRefName, value = subjectValue)
                }
            }
            entries.forEach { entry ->
                if (entry.conditions.isEmpty() || entry.conditions.any {
                        when (it.testType) {
                            WhenConditionNode.TestType.TypeTest -> {
                                val st = symbolTable()
                                val type = st.assertToDataType(it.expression as TypeNode)
                                type.isAssignableFrom(runtimeTypeOf(subjectValue, st))
                                    .let { result -> if (it.isNegateResult) !result else result }
                            }
                            WhenConditionNode.TestType.RangeTest -> {
                                (unwrapAnnotated(it.call!!.eval(replaceArguments = mapOf(0 to subjectValue))) as Boolean)
                                    .let { result -> if (it.isNegateResult) !result else result }
                            }
                            else -> {
                                val evalExprResult = it.expression.eval()
                                if (subject == null) {
                                    unwrapAnnotated(evalExprResult) as Boolean
                                } else {
                                    val sv = unwrapAnnotated(subjectValue)
                                    val ev = unwrapAnnotated(evalExprResult)
                                    if (ev is Number && sv is Number) {
                                        numberIeeeEquals(sv, ev)
                                    } else if (sv is ClassInstance) {
                                        sv.clazz!!.getSpecialFunction(SpecialFunction.Name.Equals)?.let { func ->
                                            unwrapAnnotated(func.call(interpreter = this@Interpreter, subject = sv, arguments = listOf(ev))) as Boolean
                                        } ?: (sv == ev)
                                    } else {
                                        sv == ev
                                    }
                                }
                            }
                        }
                    }
                ) {
                    return entry.body.eval()
                }
            }
            throw RuntimeException("No match for `when` expression at $position")
        } finally {
            callStack.pop(ScopeType.WhenOuter)
        }
    }

    fun ForNode.eval(): Any? {
        val subjectValue = subject.eval()
        callStack.push("<for>", ScopeType.For, position)
        val forScope = callStack.currentSymbolTable()

        fun FunctionCallNode.enrichIterableCall(receiverType: DataType): FunctionCallNode {
            val functionName = (function as NavigationNode).member.name
            val actualFunction = forScope.findFunctionOrExtensionFunctionIncludingSuperclassesByDeclaredName(
                receiverType.toTypeNode(), functionName
            ).single()
            val functionReceiverType = actualFunction.receiver!!
            val functionTypeParameters = actualFunction.typeParameters
            val inferredTypeArguments: List<TypeNode>

            if (functionTypeParameters.isNotEmpty()) {
                var type: DataType? = receiverType
                if (type != null && type.name != functionReceiverType.name) {
                    type = (type as? ObjectType)?.findSuperType(functionReceiverType.name)
                }
                if (type == null && type !is ObjectType) {
                    throw RuntimeException("Enrich fail -- Receiver type of `$functionName` ${functionReceiverType.descriptiveName()} is not found")
                }
                val functionReceiverClazzTypeParameters = (type as ObjectType).clazz.typeParameters
                val functionReceiverClazzTypeArguments = (type as ObjectType).arguments
                val functionReceiverClazzTypeArgumentsMap = functionReceiverClazzTypeParameters.mapIndexed { i, tp ->
                    tp.name to functionReceiverClazzTypeArguments[i]
                }.toMap()
                inferredTypeArguments = functionTypeParameters.map {
                    functionReceiverClazzTypeArgumentsMap[it.name]!!.toTypeNode()
                }
            } else {
                inferredTypeArguments = emptyList()
            }

            return copy(
                functionRefName = actualFunction.transformedRefName,
                inferredTypeArguments = inferredTypeArguments,
            )
        }

        val myLabel = label?.label
        val varCount = variables.size
        val varNames = Array(varCount) { variables[it].transformedRefName!! }
        val varTypes = Array(varCount) { forScope.assertToDataType(variables[it].type) }
        val bodyCaptures = body.containsCapturingConstruct
        val reusedHolders: Array<RuntimeValueHolder>? = if (!bodyCaptures) {
            Array(varCount) { i ->
                RuntimeValueHolder(varTypes[i], isMutable = false, value = UninitializedValue).also { h ->
                    forScope.putRuntimePropertyHolder(varNames[i], h)
                }
            }
        } else {
            null
        }

        /** One step of the loop: its variables hold [nextValue] while the body runs; `continue` ends the step. */
        fun iterate(nextValue: Any?) {
            if (reusedHolders != null) {
                for (i in 0 until varCount) {
                    val h = reusedHolders[i]
                    if (!isValueCompatibleWithType(nextValue, h.type)) {
                        throw RuntimeException("Expected type ${h.type.descriptiveName} but actual type is ${describeValueType(nextValue)}")
                    }
                    h.value = nextValue
                }
                try {
                    evalBlockChecked(body)
                } catch (e: NormalContinueException) {
                    if (e.label.isNotEmpty() && e.label != myLabel) throw e
                }
            } else {
                for (i in 0 until varCount) {
                    val t = varTypes[i]
                    if (!isValueCompatibleWithType(nextValue, t)) {
                        throw RuntimeException("Expected type ${t.descriptiveName} but actual type is ${describeValueType(nextValue)}")
                    }
                    forScope.replacePropertyHolder(varNames[i], false, RuntimeValueHolder(t, false, nextValue))
                }
                try {
                    evalBlockChecked(body)
                } catch (e: NormalContinueException) {
                    if (e.label.isNotEmpty() && e.label != myLabel) throw e
                }
            }
        }

        try {
            val subjectType = runtimeTypeOf(subjectValue, forScope)
            forScope.putRuntimePropertyHolder("#subject", RuntimeValueHolder(subjectType, false, subjectValue))

            // TODO move the call lookups to Semantic Analyzer. Currently impossible because runtime class type member always has higher priority than compile-time type
            val iteratorValue = FunctionCallNode(
                function = NavigationNode(
                    position = position,
                    subject = VariableReferenceNode(position, "#subject"),
                    operator = ".",
                    member = ClassMemberReferenceNode(position, "iterator")
                ),
                arguments = emptyList(),
                declaredTypeArguments = emptyList(),
                position = position,
                callableType = CallableType.ExtensionFunction,
            ).enrichIterableCall(subjectType).eval()
            val iterType = runtimeTypeOf(iteratorValue, forScope)
            forScope.putRuntimePropertyHolder("#iterator", RuntimeValueHolder(iterType, false, iteratorValue))
            // The built-in iterators (of lists, sets, maps and ranges) are stepped natively: calling their hasNext and
            // next through the interpreter cost a full function call each, about twenty times the loop's own work.
            val builtin = (iteratorValue as? DelegatedValue<*>)?.takeIf {
                it.clazz?.fullQualifiedName == IteratorClass.clazz.fullQualifiedName ||
                    it.clazz?.fullQualifiedName == PrimitiveIteratorClass.clazz.fullQualifiedName
            }
            if (builtin != null) {
                @Suppress("UNCHECKED_CAST")
                val iterator = builtin.value as Iterator<Any?>
                try {
                    while (iterator.hasNext()) {
                        activeInvocation?.step(position)
                        iterate(iterator.next())
                    }
                } catch (e: NormalBreakException) {
                    if (e.label.isNotEmpty() && e.label != myLabel) throw e
                }
                return Unit
            }
            val hasNextCall = FunctionCallNode(
                function = NavigationNode(
                    position = position,
                    subject = VariableReferenceNode(position, "#iterator"),
                    operator = ".",
                    member = ClassMemberReferenceNode(position, "hasNext")
                ),
                arguments = emptyList(),
                declaredTypeArguments = emptyList(),
                position = position,
                callableType = CallableType.ExtensionFunction,
            ).enrichIterableCall(iterType)
            val nextCall = FunctionCallNode(
                function = NavigationNode(
                    position = position,
                    subject = VariableReferenceNode(position, "#iterator"),
                    operator = ".",
                    member = ClassMemberReferenceNode(position, "next")
                ),
                arguments = emptyList(),
                declaredTypeArguments = emptyList(),
                position = position,
                callableType = CallableType.ExtensionFunction,
            ).enrichIterableCall(iterType)

            try {
                while (unwrapAnnotated(hasNextCall.eval()) as Boolean) {
                    iterate(nextCall.eval())
                }
            } catch (e: NormalBreakException) {
                if (e.label.isNotEmpty() && e.label != myLabel) throw e
            }
        } finally {
            callStack.pop(ScopeType.For)
        }
        return Unit
    }

    fun StringNode.eval(): String {
        val sb = StringBuilder()
        val inv = activeInvocation
        inv?.chargeAllocation(0L, 2L, 40L, position)
        for (i in nodes.indices) {
            val part = kotlToString(nodes[i].eval())
            if (inv != null && part.isNotEmpty()) {
                inv.chargeAllocation(part.length.toLong(), 2L, 0L, position)
            }
            sb.append(part)
        }
        return sb.toString()
    }

    fun StringLiteralNode.eval(): String = content

    fun IntegerNode.eval(): Any =
        if (hasLiteralOverrides) literals[position.index]?.toInt()?.let { AnnotatedNumber(it, literal = position) } ?: annotated else annotated
    fun LongNode.eval(): Any =
        if (hasLiteralOverrides) literals[position.index]?.toLong()?.let { AnnotatedNumber(it, literal = position) } ?: annotated else annotated
    fun FloatNode.eval(): Any =
        if (hasLiteralOverrides) literals[position.index]?.toFloat()?.let { AnnotatedNumber(it, literal = position) } ?: annotated else annotated
    fun DoubleNode.eval(): Any =
        if (hasLiteralOverrides) literals[position.index]?.toDouble()?.let { AnnotatedNumber(it, literal = position) } ?: annotated else annotated
    fun UIntNode.eval(): Any = annotated
    fun ULongNode.eval(): Any = annotated
    fun BooleanNode.eval(): Boolean = value
    fun CharNode.eval(): Char = value
    fun NullNode.eval(): Any? = null
    fun ValueNode.eval(): Any? = value

    fun ASTNode.declaredType(): DataType = when (this) {
        is NavigationNode -> this.declaredType()
        is VariableReferenceNode -> this.declaredType()
        is IndexOpNode -> this.declaredType()
        else -> throw UnsupportedOperationException()
    }


    fun NavigationNode.declaredType(): DataType {
        return callStack.currentSymbolTable().assertToDataType(type!!)
    }

    fun VariableReferenceNode.declaredType(): DataType {
        return callStack.currentSymbolTable().assertToDataType(type!!)
    }

    fun IndexOpNode.declaredType(): DataType {
        return callStack.currentSymbolTable().assertToDataType(call!!.returnType!!)
    }

    fun eval(): Any? = eval(cancellationToken = null)

    inline fun <reified T> evalAs(cancellationToken: CancellationToken? = null): T = eval(cancellationToken) as T

    fun eval(cancellationToken: CancellationToken?): Any? {
        logD { "=== Interpreter eval() ===" }
        val policy = executionEnvironment.policy
        if (policy.isRuntimeUnlimited && cancellationToken == null && activeInvocation == null && ActiveInvocationContext.current() == null) {
            activeEvalCount++
            return try {
                unwrapAnnotated(rootNode.eval())
            } finally {
                activeEvalCount--
                if (activeEvalCount == 0) {
                    clearControlFlowPools()
                }
            }
        }
        val prev = activeInvocation
        val inv = ExecutionInvocation.enter(this, policy, cancellationToken, rootNode.position)
        activeInvocation = inv
        activeEvalCount++
        return try {
            val result = unwrapAnnotated(rootNode.eval())
            inv.checkNotAborted(rootNode.position)
            result
        } catch (e: ExecutionLimitException) {
            inv.recordAbort(e)
            throw e
        } finally {
            activeEvalCount--
            if (activeEvalCount == 0) {
                clearControlFlowPools()
            }
            inv.finish(this)
            activeInvocation = prev
        }
    }

    companion object {
        private val EMPTY_ARGS = emptyArray<Any?>()
        private val EMPTY_TYPE_NODES = emptyArray<TypeNode>()
        private val EMPTY_DATA_TYPES = emptyArray<DataType>()
    }

}
