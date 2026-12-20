package com.sunnychung.lib.multiplatform.kotlite.model

import java.util.concurrent.atomic.AtomicBoolean

internal actual fun isHostFatalError(error: Throwable): Boolean =
    error is VirtualMachineError || error is LinkageError

internal actual fun currentMonotonicMillis(): Long = System.nanoTime() / 1_000_000L

internal actual fun platformSafeDefaultCallDepth(): Int = 64

internal actual fun platformSafeMaxCallDepth(): Int = 256

internal actual object ActiveInvocationContext {
    private val local = ThreadLocal<ExecutionInvocation?>()

    actual fun current(): ExecutionInvocation? = local.get()

    actual fun set(invocation: ExecutionInvocation?) {
        if (invocation == null) {
            local.remove()
        } else {
            local.set(invocation)
        }
    }
}

internal actual class AtomicFlag actual constructor(initial: Boolean) {
    private val flag = AtomicBoolean(initial)

    actual fun get(): Boolean = flag.get()

    actual fun set(value: Boolean) {
        flag.set(value)
    }
}

internal actual class PlatformLock actual constructor() {
    private val monitor = Any()

    actual fun <R> withLock(block: () -> R): R = synchronized(monitor, block)
}
