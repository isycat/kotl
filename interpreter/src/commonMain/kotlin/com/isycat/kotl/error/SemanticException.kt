package com.isycat.kotl.error

import com.isycat.kotl.model.SourcePosition

/** A script that reads but does not make sense, as a type mismatch; [detail] says what, [position] where. */
open class SemanticException(val position: SourcePosition, val detail: String, cause: Throwable? = null)
    : Exception("$detail at [${position.filename}:${position.lineNum}:${position.col}]", cause)
