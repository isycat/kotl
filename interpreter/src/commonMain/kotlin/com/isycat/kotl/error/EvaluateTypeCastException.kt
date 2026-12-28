package com.isycat.kotl.error

import com.isycat.kotl.model.SymbolTable
import com.isycat.kotl.model.TypeCastExceptionValue

class EvaluateTypeCastException(currentScope: SymbolTable, stacktrace: List<String>, val valueType: String, val targetType: String)
    : EvaluateRuntimeException(stacktrace, TypeCastExceptionValue(
    currentScope = currentScope,
    valueType = valueType,
    targetType = targetType,
    stacktrace = stacktrace,
))
