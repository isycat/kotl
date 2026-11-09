package com.sunnychung.lib.multiplatform.kotlite.error

import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition

/** An [operator] that values of types [left] and [right] have none of; [position] is the operator's. */
class OperatorMismatchException(position: SourcePosition, val operator: String, val left: String, val right: String) :
    SemanticException(position, "`$left` and `$right` cannot be combined with `$operator`")
