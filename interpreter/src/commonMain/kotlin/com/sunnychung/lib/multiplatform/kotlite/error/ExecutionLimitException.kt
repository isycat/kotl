package com.sunnychung.lib.multiplatform.kotlite.error

import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition

/** An evaluation passed one of its limits (`ExecutionLimits`); scripts cannot catch it. */
class ExecutionLimitException(message: String, val position: SourcePosition) : RuntimeException(message)
