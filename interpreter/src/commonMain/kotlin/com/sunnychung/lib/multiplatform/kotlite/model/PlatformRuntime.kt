package com.sunnychung.lib.multiplatform.kotlite.model

internal expect fun isHostFatalError(error: Throwable): Boolean

internal expect fun currentMonotonicMillis(): Long

internal expect fun platformSafeDefaultCallDepth(): Int

internal expect fun platformSafeMaxCallDepth(): Int

internal expect object ActiveInvocationContext {
    fun current(): ExecutionInvocation?
    fun set(invocation: ExecutionInvocation?)
}

internal expect class AtomicFlag(initial: Boolean = false) {
    fun get(): Boolean
    fun set(value: Boolean)
}

internal expect class PlatformLock() {
    fun <R> withLock(block: () -> R): R
}
