package com.isycat.kotl.error

import com.isycat.kotl.model.SourcePosition

class CannotInferTypeException(position: SourcePosition, what: String? = null) : SemanticException(position, "Cannot infer ${what ?: "at least one type"}. Please specify types manually")
