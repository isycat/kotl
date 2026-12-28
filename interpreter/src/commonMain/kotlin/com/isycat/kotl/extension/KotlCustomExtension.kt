package com.isycat.kotl.extension

import com.isycat.kotl.Parser
import com.isycat.kotl.lexer.Lexer
import com.isycat.kotl.model.SymbolTable

fun String.toDataType(symbolTable: SymbolTable) =
    Parser(Lexer("-", this)).type(isParseDottedIdentifiers = true, isIncludeLastIdentifierAsTypeName = true)
        .let { symbolTable.assertToDataType(it) }
