package com.sunnychung.lib.multiplatform.kotlite.error

import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition

/** Category of limit or sandbox violation that terminated execution. */
enum class LimitKind {
    STEPS,
    HOST_WORK,
    CALL_DEPTH,
    EVALUATOR_DEPTH,
    ALLOCATION_BYTES,
    COLLECTION_LENGTH,
    OUTPUT_BYTES,
    TIMEOUT,
    CANCELLED,
    FRONTEND_BUDGET,
    REENTRY,
    REVOKED_HANDLE,
    POLICY_DENIED,
}

/** An evaluation passed one of its limits (`ExecutionLimits` or `SandboxPolicy`); scripts cannot catch it. */
class ExecutionLimitException(
    message: String,
    val position: SourcePosition,
    val kind: LimitKind = LimitKind.STEPS,
) : RuntimeException(message) {
    /** Binary-compatible two-argument constructor preserved for existing callers. */
    constructor(message: String, position: SourcePosition) : this(message, position, LimitKind.STEPS)
}

/** Internal interpreter invariant failure; never converted into a script-catchable runtime exception. */
internal class InterpreterInvariantError(message: String) : Error(message)
