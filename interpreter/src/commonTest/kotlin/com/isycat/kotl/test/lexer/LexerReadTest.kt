package com.isycat.kotl.test.lexer

import com.isycat.kotl.lexer.Lexer
import com.isycat.kotl.model.Token
import com.isycat.kotl.model.TokenType
import com.isycat.kotl.test.lexer
import kotlin.test.Test
import kotlin.test.assertEquals

class LexerReadTest {

    fun Token.assertToken(type: TokenType, value: Any) {
        assertEquals(type, this.type)
        assertEquals(value, this.value)
    }

    @Test
    fun resetIndex() {
        val lexer = lexer("a = b + c")
        assertEquals(0, lexer.currentCursor())
        lexer.readToken().assertToken(TokenType.Identifier, "a")
        assertEquals(1, lexer.currentCursor())
        lexer.readToken().assertToken(TokenType.Symbol, "=")
        assertEquals(3, lexer.currentCursor())
        lexer.readToken().assertToken(TokenType.Identifier, "b")
        assertEquals(5, lexer.currentCursor())
        lexer.readToken().assertToken(TokenType.Operator, "+")
        assertEquals(7, lexer.currentCursor())
        lexer.resetCursorTo(1)
        lexer.readToken().assertToken(TokenType.Symbol, "=")
    }
}
