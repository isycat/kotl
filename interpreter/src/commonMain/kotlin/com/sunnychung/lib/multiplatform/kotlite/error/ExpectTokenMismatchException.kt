package com.sunnychung.lib.multiplatform.kotlite.error

import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition

/** Source that has something else where [expected], written as a reader reads it ("`)`", "a name"), belongs. */
class ExpectTokenMismatchException(val expected: String, position: SourcePosition)
    : ParseException("Expected $expected at line ${position.lineNum} col ${position.col}", position) {
    override val detail: String get() = "Expected $expected"
}
