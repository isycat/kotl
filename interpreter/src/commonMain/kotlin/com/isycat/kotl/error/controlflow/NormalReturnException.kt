package com.isycat.kotl.error.controlflow

class NormalReturnException(
    var returnToAddress: String,
    var returnToLabel: String,
    var value: Any?,
) : NormalControlFlowException("Return") {
    internal var inFlight: Boolean = false
}
