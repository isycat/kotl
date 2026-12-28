package com.isycat.kotl.error

import com.isycat.kotl.model.NullPointerExceptionValue
import com.isycat.kotl.model.SymbolTable

class EvaluateNullPointerException(currentScope: SymbolTable, stacktrace: List<String>)
    : EvaluateRuntimeException(stacktrace, NullPointerExceptionValue(currentScope = currentScope, stacktrace = stacktrace))
