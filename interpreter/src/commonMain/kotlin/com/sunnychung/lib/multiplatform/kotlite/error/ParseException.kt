package com.sunnychung.lib.multiplatform.kotlite.error

import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition

/** Source that cannot be read; [position] is where reading stopped. */
open class ParseException(message: String, val position: SourcePosition? = null) : Exception(message)
