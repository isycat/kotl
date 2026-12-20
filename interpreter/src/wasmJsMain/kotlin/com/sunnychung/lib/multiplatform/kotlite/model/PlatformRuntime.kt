package com.sunnychung.lib.multiplatform.kotlite.model

@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun jsMonotonicNow(): Double = js("typeof performance !== 'undefined' ? performance.now() : Date.now()")

internal actual fun isHostFatalError(error: Throwable): Boolean = false

internal actual fun currentMonotonicMillis(): Long = jsMonotonicNow().toLong()

internal actual fun platformSafeDefaultCallDepth(): Int = 48

internal actual fun platformSafeMaxCallDepth(): Int = 96

internal actual object ActiveInvocationContext {
    private var active: ExecutionInvocation? = null

    actual fun current(): ExecutionInvocation? = active

    actual fun set(invocation: ExecutionInvocation?) {
        active = invocation
    }
}

internal actual class AtomicFlag actual constructor(initial: Boolean) {
    private var flag: Boolean = initial

    actual fun get(): Boolean = flag

    actual fun set(value: Boolean) {
        flag = value
    }
}

internal actual class PlatformLock actual constructor() {
    actual fun <R> withLock(block: () -> R): R = block()
}
