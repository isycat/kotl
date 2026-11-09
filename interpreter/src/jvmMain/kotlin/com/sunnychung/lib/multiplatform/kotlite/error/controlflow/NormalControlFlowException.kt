package com.sunnychung.lib.multiplatform.kotlite.error.controlflow

actual open class NormalControlFlowException actual constructor(message: String) : Exception(message, null) {
    override fun fillInStackTrace(): Throwable = this
}
