package com.isycat.kotl.error

import com.isycat.kotl.model.SourcePosition

/** A value of type [actual] where [expected] is needed; [position] is the value's. */
class TypeMismatchException(
    position: SourcePosition,
    val expected: String,
    val actual: String,
    detail: String = "Expected `$expected`, but this is `$actual`",
) : SemanticException(position, detail)
