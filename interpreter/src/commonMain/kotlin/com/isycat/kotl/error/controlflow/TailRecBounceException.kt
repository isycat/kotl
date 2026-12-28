package com.isycat.kotl.error.controlflow

import com.isycat.kotl.model.DataType
import com.isycat.kotl.model.RuntimeValue

class TailRecBounceException(
    var targetRefName: String = "",
    var arguments: Array<RuntimeValue?> = emptyArray(),
    var subject: RuntimeValue? = null,
    var typeArguments: Array<DataType> = emptyArray(),
) : NormalControlFlowException("TailRecBounce") {
    internal fun clearRefs() {
        targetRefName = ""
        arguments = emptyArray()
        subject = null
        typeArguments = emptyArray()
    }
}
