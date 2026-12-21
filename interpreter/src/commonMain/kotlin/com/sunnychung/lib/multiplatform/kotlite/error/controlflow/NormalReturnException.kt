package com.sunnychung.lib.multiplatform.kotlite.error.controlflow

import com.sunnychung.lib.multiplatform.kotlite.model.RuntimeValue

class NormalReturnException(
    var returnToAddress: String,
    var returnToLabel: String,
    var value: RuntimeValue,
) : NormalControlFlowException("Return") {
    internal var inFlight: Boolean = false
}
