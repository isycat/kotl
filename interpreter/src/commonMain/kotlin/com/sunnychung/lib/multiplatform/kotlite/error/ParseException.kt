package com.sunnychung.lib.multiplatform.kotlite.error

import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition

/**
 * Source that cannot be read; [position] is where reading stopped. A final failure is one no other reading of the
 * source avoids, as a string left open: the parser reports it at once instead of trying another reading.
 */
open class ParseException(message: String, val position: SourcePosition? = null, val isFinal: Boolean = false) : Exception(message) {
    /** What is wrong, without where: [position] says where. */
    open val detail: String get() = message.orEmpty()
}
