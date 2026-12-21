package com.sunnychung.lib.multiplatform.kotlite.model

import com.sunnychung.lib.multiplatform.kotlite.Interpreter
import com.sunnychung.lib.multiplatform.kotlite.error.ExecutionLimitException
import com.sunnychung.lib.multiplatform.kotlite.error.LimitKind
import kotlin.math.min

/** Cooperative cancellation token that can be triggered from outside or inside a host callback. */
class CancellationToken {
    private val cancelled = AtomicFlag(false)
    private var reasonText: String = "evaluation was cancelled"

    val isCancelled: Boolean get() = cancelled.get()
    val reason: String get() = reasonText

    fun cancel(reason: String = "evaluation was cancelled") {
        reasonText = reason
        cancelled.set(true)
    }
}

/**
 * Per-run lifetime token for values (instances, lambdas, sequences, delegates) created during one evaluation.
 * [Interpreter.reset] revokes the previous handle in O(1) so stale escaped handles cannot re-enter a new run.
 */
internal class RunHandle(val interpreter: Interpreter) {
    private val activeFlag = AtomicFlag(true)

    val isActive: Boolean get() = activeFlag.get()

    fun revoke() {
        activeFlag.set(false)
    }
}

/** Mutable budget counters and sticky abort state shared across a root invocation and all nested evaluations/callbacks. */
internal class BudgetState(
    val cancellationToken: CancellationToken?,
) {
    var steps: Long = 0L
    var hostWorkUnits: Long = 0L
    var allocatedBytes: Long = 0L
    var outputBytes: Long = 0L
    var totalCallDepth: Int = 0
    var evaluatorDepth: Int = 0

    var aborted: Boolean = false
        private set
    var abortCause: ExecutionLimitException? = null
        private set

    fun markAborted(cause: ExecutionLimitException): ExecutionLimitException {
        if (!aborted) {
            aborted = true
            abortCause = cause
        }
        return abortCause!!
    }
}

/**
 * Active invocation context created once per top-level evaluation and shared across callbacks and nested runs.
 * Enforces sticky irrevocable aborts, checked overflow-safe quota arithmetic, batched clock/cancellation checks,
 * nested child deadlines & cancellation tokens, and strict monotonic narrowing for nested evaluations.
 */
class ExecutionInvocation internal constructor(
    internal val rootInterpreter: Interpreter,
    val policy: SandboxPolicy,
    internal val state: BudgetState,
    private val parent: ExecutionInvocation?,
    private val activeInterpreters: MutableSet<Interpreter>,
    internal val deadlineMillis: Long,
    internal val localCancellationToken: CancellationToken?,
) {
    internal val hasClockOrCancel: Boolean =
        deadlineMillis != Long.MAX_VALUE ||
            state.cancellationToken != null ||
            localCancellationToken != null ||
            (parent?.hasClockOrCancel == true)
    val isAborted: Boolean get() = state.aborted
    val abortCause: ExecutionLimitException? get() = state.abortCause

    val stepsUsed: Long get() = state.steps
    val hostWorkUnitsUsed: Long get() = state.hostWorkUnits
    val allocatedBytesUsed: Long get() = state.allocatedBytes
    val outputBytesUsed: Long get() = state.outputBytes

    internal var closed: Boolean = false
        private set

    private fun checkAborted() {
        if (state.aborted) throw state.abortCause!!
    }

    fun checkNotAborted(position: SourcePosition = SourcePosition.NONE) {
        checkAborted()
        if (hasClockOrCancel) {
            checkClockAndCancel(position)
        }
    }

    fun abort(kind: LimitKind, message: String, position: SourcePosition): Nothing {
        val cause = state.markAborted(ExecutionLimitException(message, position, kind))
        throw cause
    }

    internal fun recordAbort(cause: ExecutionLimitException): ExecutionLimitException =
        state.markAborted(cause)

    internal fun step(position: SourcePosition) {
        checkAborted()
        val next = state.steps + 1L
        if (next < 0L || next > policy.steps) {
            abort(LimitKind.STEPS, "the script ran for more than ${policy.steps} steps", position)
        }
        state.steps = next
        if (hasClockOrCancel && (next and 255L) == 0L) {
            checkClockAndCancel(position)
        }
    }

    internal fun checkClockAndCancel(position: SourcePosition) {
        val rootToken = state.cancellationToken
        if (rootToken != null && rootToken.isCancelled) {
            abort(LimitKind.CANCELLED, rootToken.reason, position)
        }
        var cur: ExecutionInvocation? = this
        while (cur != null) {
            val tok = cur.localCancellationToken
            if (tok != null && tok !== rootToken && tok.isCancelled) {
                abort(LimitKind.CANCELLED, tok.reason, position)
            }
            cur = cur.parent
        }
        if (deadlineMillis != Long.MAX_VALUE && currentMonotonicMillis() >= deadlineMillis) {
            abort(LimitKind.TIMEOUT, "deadline ${policy.timeoutMillis} ms exceeded", position)
        }
    }

    internal fun enterNode(position: SourcePosition) {
        val s = state
        if (s.aborted) throw s.abortCause!!
        val nextStep = s.steps + 1L
        if (nextStep < 0L || nextStep > policy.steps) {
            abort(LimitKind.STEPS, "the script ran for more than ${policy.steps} steps", position)
        }
        s.steps = nextStep
        if (hasClockOrCancel && (nextStep and 255L) == 0L) {
            checkClockAndCancel(position)
        }
        val nextDepth = s.evaluatorDepth + 1
        if (nextDepth > policy.evaluatorDepth) {
            abort(LimitKind.EVALUATOR_DEPTH, "evaluator depth > ${policy.evaluatorDepth}", position)
        }
        s.evaluatorDepth = nextDepth
    }

    internal fun enterEvaluator(position: SourcePosition) {
        checkAborted()
        val next = state.evaluatorDepth + 1
        if (next > policy.evaluatorDepth) {
            abort(LimitKind.EVALUATOR_DEPTH, "evaluator depth > ${policy.evaluatorDepth}", position)
        }
        state.evaluatorDepth = next
    }

    internal fun exitEvaluator() {
        val d = state.evaluatorDepth
        if (d > 0) {
            state.evaluatorDepth = d - 1
        }
    }

    private fun failCallDepth(position: SourcePosition): Nothing =
        abort(LimitKind.CALL_DEPTH, "calls nest deeper than ${policy.callDepth}", position)

    internal fun checkCallDepth(currentDepth: Int, position: SourcePosition) {
        checkAborted()
        if (currentDepth >= policy.callDepth || state.totalCallDepth >= policy.callDepth) {
            failCallDepth(position)
        }
    }

    internal fun enterCall(position: SourcePosition) {
        checkAborted()
        if (state.totalCallDepth >= policy.callDepth) {
            failCallDepth(position)
        }
        state.totalCallDepth++
    }

    internal fun exitCall() {
        if (state.totalCallDepth > 0) {
            state.totalCallDepth--
        }
    }

    fun chargeHostWork(units: Long, position: SourcePosition) {
        checkAborted()
        if (units < 0L) abort(LimitKind.HOST_WORK, "invalid host work", position)
        if (units == 0L) {
            if (hasClockOrCancel) checkClockAndCancel(position)
            return
        }
        val prev = state.hostWorkUnits
        val limit = policy.hostWorkUnits
        if (limit != Long.MAX_VALUE && units > limit - prev) {
            abort(LimitKind.HOST_WORK, "host work > $limit", position)
        }
        val next = if (units > Long.MAX_VALUE - prev) Long.MAX_VALUE else prev + units
        state.hostWorkUnits = next
        if (hasClockOrCancel && (prev ushr 8) != (next ushr 8)) {
            checkClockAndCancel(position)
        }
    }

    fun checkCollectionLength(length: Long, position: SourcePosition) {
        checkAborted()
        if (length < 0L) {
            abort(LimitKind.COLLECTION_LENGTH, "invalid length", position)
        }
        if (length > policy.maxCollectionLength.toLong()) {
            abort(LimitKind.COLLECTION_LENGTH, "length $length > ${policy.maxCollectionLength}", position)
        }
    }

    /**
     * Overflow-safe prevalidation of logical allocation bytes BEFORE allocating host storage.
     * Follows Design §4: reject invalid factors and remaining < header, then require count <= (remaining - header) / elementBytes.
     */
    fun chargeAllocation(count: Long, elementBytes: Long, headerBytes: Long, position: SourcePosition) {
        chargeAllocationWithLength(count, count, elementBytes, headerBytes, position)
    }

    /**
     * Validates [totalLength] against [SandboxPolicy.maxCollectionLength] while charging only [addedCount] elements
     * (prevents quadratic accounting on in-place mutators while enforcing collection length caps).
     */
    fun chargeAllocationWithLength(
        totalLength: Long,
        addedCount: Long,
        elementBytes: Long,
        headerBytes: Long,
        position: SourcePosition,
    ) {
        checkAborted()
        if (totalLength < 0L || addedCount < 0L || elementBytes < 0L || headerBytes < 0L) {
            abort(LimitKind.ALLOCATION_BYTES, "invalid allocation", position)
        }
        if (totalLength > policy.maxCollectionLength.toLong()) {
            abort(LimitKind.COLLECTION_LENGTH, "length $totalLength > ${policy.maxCollectionLength}", position)
        }
        val limit = policy.allocationBytes
        if (limit == Long.MAX_VALUE) return
        val remaining = limit - state.allocatedBytes
        if (remaining < headerBytes || (elementBytes > 0L && addedCount > (remaining - headerBytes) / elementBytes)) {
            abort(LimitKind.ALLOCATION_BYTES, "allocation > $limit", position)
        }
        state.allocatedBytes += headerBytes + addedCount * elementBytes
    }

    fun chargeOutputBytes(utf8Bytes: Long, position: SourcePosition) {
        checkAborted()
        if (utf8Bytes < 0L) abort(LimitKind.OUTPUT_BYTES, "invalid output", position)
        val prev = state.outputBytes
        val limit = policy.outputBytes
        if (limit != Long.MAX_VALUE && utf8Bytes > limit - prev) {
            abort(LimitKind.OUTPUT_BYTES, "output > $limit", position)
        }
        state.outputBytes = if (utf8Bytes > Long.MAX_VALUE - prev) Long.MAX_VALUE else prev + utf8Bytes
    }

    internal fun containsInterpreter(interpreter: Interpreter): Boolean = interpreter in activeInterpreters

    private fun computeChildDeadline(effectivePolicy: SandboxPolicy): Long {
        val t = effectivePolicy.timeoutMillis
        if (t == Long.MAX_VALUE) return deadlineMillis
        val now = currentMonotonicMillis()
        val childDeadline = if (t > Long.MAX_VALUE - now) Long.MAX_VALUE else now + t
        return min(deadlineMillis, childDeadline)
    }

    internal fun createNested(
        childInterpreter: Interpreter,
        childPolicy: SandboxPolicy,
        childCancellationToken: CancellationToken?,
        position: SourcePosition,
    ): ExecutionInvocation {
        checkNotAborted(position)
        if (childInterpreter in activeInterpreters) {
            abort(LimitKind.REENTRY, "reentrant evaluation or reset on an active interpreter is forbidden", position)
        }
        val effective = policy.narrowFrom(childPolicy)
        activeInterpreters.add(childInterpreter)
        return ExecutionInvocation(
            rootInterpreter = rootInterpreter,
            policy = effective,
            state = state,
            parent = this,
            activeInterpreters = activeInterpreters,
            deadlineMillis = computeChildDeadline(effective),
            localCancellationToken = childCancellationToken,
        )
    }

    /** Creates a narrowed child invocation scope for cross-interpreter callback/handle reentry. */
    internal fun enterReentry(targetPolicy: SandboxPolicy, position: SourcePosition): ExecutionInvocation {
        checkNotAborted(position)
        val effective = policy.narrowFrom(targetPolicy)
        val child = ExecutionInvocation(
            rootInterpreter = rootInterpreter,
            policy = effective,
            state = state,
            parent = this,
            activeInterpreters = activeInterpreters,
            deadlineMillis = computeChildDeadline(effective),
            localCancellationToken = null,
        )
        ActiveInvocationContext.set(child)
        return child
    }

    internal fun finishReentry() {
        closed = true
        ActiveInvocationContext.set(parent)
    }

    internal fun finish(ownerInterpreter: Interpreter) {
        closed = true
        activeInterpreters.remove(ownerInterpreter)
        ActiveInvocationContext.set(parent)
    }

    companion object {
        internal fun enter(
            interpreter: Interpreter,
            policy: SandboxPolicy,
            cancellationToken: CancellationToken?,
            position: SourcePosition = SourcePosition.NONE,
        ): ExecutionInvocation {
            val parent = ActiveInvocationContext.current()
            val invocation = if (parent != null) {
                if (cancellationToken != null && cancellationToken.isCancelled) {
                    parent.abort(LimitKind.CANCELLED, cancellationToken.reason, position)
                }
                parent.createNested(interpreter, policy, cancellationToken, position)
            } else {
                val timeout = policy.timeoutMillis
                val deadline = if (timeout != Long.MAX_VALUE) {
                    val now = currentMonotonicMillis()
                    if (timeout > Long.MAX_VALUE - now) Long.MAX_VALUE else now + timeout
                } else {
                    Long.MAX_VALUE
                }
                val state = BudgetState(cancellationToken = cancellationToken)
                ExecutionInvocation(
                    rootInterpreter = interpreter,
                    policy = policy,
                    state = state,
                    parent = null,
                    activeInterpreters = mutableSetOf(interpreter),
                    deadlineMillis = deadline,
                    localCancellationToken = cancellationToken,
                )
            }
            ActiveInvocationContext.set(invocation)
            return invocation
        }
    }
}

/** Tracks lexer, parser, and semantic-analyzer input budgets before and during compilation. */
internal class FrontendBudgetTracker(val limits: FrontendLimits) {
    private var sourceBytes = 0L
    private var tokens = 0
    private var nesting = 0
    private var declarations = 0
    private var astNodes = 0
    private var analysisWork = 0L

    private fun checkCap(actual: Long, cap: Long, position: SourcePosition) {
        if (actual < 0L || actual > cap) {
            throw ExecutionLimitException("frontend budget exceeded ($actual > $cap)", position, LimitKind.FRONTEND_BUDGET)
        }
    }

    fun checkSourceBytes(code: String, filename: String) {
        val next = sourceBytes + utf8ByteLength(code)
        checkCap(next, limits.maxSourceBytes.toLong(), SourcePosition(filename, 1, 1, 0))
        sourceBytes = next
    }

    fun chargeToken(position: SourcePosition) = checkCap((++tokens).toLong(), limits.maxTokens.toLong(), position)

    fun enterNesting(position: SourcePosition) = checkCap((++nesting).toLong(), limits.maxNestingDepth.toLong(), position)

    fun exitNesting() {
        if (nesting > 0) nesting--
    }

    fun chargeDeclaration(position: SourcePosition) = checkCap((++declarations).toLong(), limits.maxDeclarations.toLong(), position)

    fun chargeAstNode(position: SourcePosition) = checkCap((++astNodes).toLong(), limits.maxAstNodes.toLong(), position)

    fun chargeAnalysisWork(units: Long = 1L, position: SourcePosition = SourcePosition.NONE) {
        val next = analysisWork + units
        checkCap(next, limits.maxAnalysisWork, position)
        analysisWork = next
    }
}

/** Exact UTF-8 encoded byte length of [text] without allocating a ByteArray. */
internal fun utf8ByteLength(text: String): Long {
    var bytes = 0L
    var i = 0
    val len = text.length
    while (i < len) {
        val c = text[i].code
        bytes += when {
            c < 0x80 -> 1L
            c < 0x800 -> 2L
            c in 0xD800..0xDBFF && i + 1 < len && text[i + 1].code in 0xDC00..0xDFFF -> {
                i++
                4L
            }
            else -> 3L
        }
        i++
    }
    return bytes
}
