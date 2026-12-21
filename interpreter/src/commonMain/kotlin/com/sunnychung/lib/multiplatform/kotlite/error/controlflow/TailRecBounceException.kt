package com.sunnychung.lib.multiplatform.kotlite.error.controlflow

import com.sunnychung.lib.multiplatform.kotlite.model.DataType
import com.sunnychung.lib.multiplatform.kotlite.model.RuntimeValue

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
