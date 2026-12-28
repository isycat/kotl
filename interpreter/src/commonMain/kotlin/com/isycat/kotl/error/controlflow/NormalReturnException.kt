package com.isycat.kotl.error.controlflow

import com.isycat.kotl.model.RuntimeValue

class NormalReturnException(
    var returnToAddress: String,
    var returnToLabel: String,
    var value: RuntimeValue,
) : NormalControlFlowException("Return") {
    internal var inFlight: Boolean = false
}
