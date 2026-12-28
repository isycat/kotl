package com.isycat.kotl.error

import com.isycat.kotl.model.Token
import com.isycat.kotl.model.described

class UnexpectedTokenException(val token: Token) : ParseException("Unexpected ${token.described()} at line ${token.position.lineNum} col ${token.position.col}", token.position) {
    override val detail: String get() = "Unexpected ${token.described()}"
}
