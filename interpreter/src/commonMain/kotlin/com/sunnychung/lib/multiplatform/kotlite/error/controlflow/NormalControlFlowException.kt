package com.sunnychung.lib.multiplatform.kotlite.error.controlflow

/**
 * A jump the interpreter makes by throwing: break, continue or return. It records no stack trace where the platform
 * would (the JVM), which cost far more than the jump itself; nothing ever reads it.
 */
expect open class NormalControlFlowException(message: String) : Exception
