package com.isycat.kotl.error.controlflow

import com.isycat.kotl.model.DataType

class TailRecBounceException(
    var targetRefName: String = "",
    var arguments: Array<Any?> = emptyArray(),
    var subject: Any? = null,
    var typeArguments: Array<DataType> = emptyArray(),
) : NormalControlFlowException("TailRecBounce") {
    internal fun clearRefs() {
        targetRefName = ""
        arguments = emptyArray()
        subject = null
        typeArguments = emptyArray()
    }
}
