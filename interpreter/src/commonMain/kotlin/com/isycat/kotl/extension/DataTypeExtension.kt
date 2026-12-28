package com.isycat.kotl.extension

import com.isycat.kotl.Parser
import com.isycat.kotl.lexer.BuiltinFilename
import com.isycat.kotl.lexer.Lexer
import com.isycat.kotl.model.DataType
import com.isycat.kotl.model.RepeatedType
import com.isycat.kotl.model.SymbolTable
import com.isycat.kotl.model.TypeParameterType

fun DataType.unboxTypeParameterType(): DataType {
    return if (this is TypeParameterType) {
        val isNullable = this.isNullable || this.upperBound.isNullable
        this.upperBound.copyOf(isNullable = isNullable)
    } else {
        this
    }
}

fun DataType.unboxRepeatedType(currentScope: SymbolTable): DataType {
    return if (this is RepeatedType) {
        currentScope.typeNodeToDataType(
            Parser(
                Lexer(
                    BuiltinFilename.BUILTIN,
                    this.realTypeDescriptiveName
                )
            ).type()
        ) ?: this
    } else {
        this
    }
}
