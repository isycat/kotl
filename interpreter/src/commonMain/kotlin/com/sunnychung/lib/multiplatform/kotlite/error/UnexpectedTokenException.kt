package com.sunnychung.lib.multiplatform.kotlite.error

import com.sunnychung.lib.multiplatform.kotlite.model.Token
import com.sunnychung.lib.multiplatform.kotlite.model.described

class UnexpectedTokenException(val token: Token) : ParseException("Unexpected ${token.described()} at line ${token.position.lineNum} col ${token.position.col}", token.position) {
    override val detail: String get() = "Unexpected ${token.described()}"
}
