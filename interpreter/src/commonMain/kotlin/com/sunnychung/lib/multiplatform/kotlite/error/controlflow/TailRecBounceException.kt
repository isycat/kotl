package com.sunnychung.lib.multiplatform.kotlite.error.controlflow

import com.sunnychung.lib.multiplatform.kotlite.model.DataType
import com.sunnychung.lib.multiplatform.kotlite.model.RuntimeValue

class TailRecBounceException(
    val targetRefName: String,
    val arguments: Array<RuntimeValue?>,
    val subject: RuntimeValue?,
    val typeArguments: Array<DataType> = emptyArray(),
) : NormalControlFlowException("TailRecBounce")
