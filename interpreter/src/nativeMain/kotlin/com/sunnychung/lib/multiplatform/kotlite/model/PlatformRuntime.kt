package com.sunnychung.lib.multiplatform.kotlite.model

import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.native.concurrent.ThreadLocal
import kotlin.time.TimeSource

private val nativeClockOrigin = TimeSource.Monotonic.markNow()

internal actual fun isHostFatalError(error: Throwable): Boolean = false

internal actual fun currentMonotonicMillis(): Long = nativeClockOrigin.elapsedNow().inWholeMilliseconds

internal actual fun platformSafeDefaultCallDepth(): Int = 64

internal actual fun platformSafeMaxCallDepth(): Int = 128

@ThreadLocal
private var activeInvocation: ExecutionInvocation? = null

internal actual object ActiveInvocationContext {
    actual fun current(): ExecutionInvocation? = activeInvocation

    actual fun set(invocation: ExecutionInvocation?) {
        activeInvocation = invocation
    }
}

@OptIn(ExperimentalAtomicApi::class)
internal actual class AtomicFlag actual constructor(initial: Boolean) {
    private val flag = AtomicBoolean(initial)

    actual fun get(): Boolean = flag.load()

    actual fun set(value: Boolean) {
        flag.store(value)
    }
}

@OptIn(ExperimentalAtomicApi::class)
internal actual class PlatformLock actual constructor() {
    private val locked = AtomicBoolean(false)

    actual fun <R> withLock(block: () -> R): R {
        while (!locked.compareAndSet(expectedValue = false, newValue = true)) {
            // brief spin for short cache map critical section
        }
        return try {
            block()
        } finally {
            locked.store(false)
        }
    }
}
