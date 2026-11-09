package com.sunnychung.lib.multiplatform.kotlite.test.lexer

import com.sunnychung.lib.multiplatform.kotlite.error.ParseException
import com.sunnychung.lib.multiplatform.kotlite.model.TokenType
import com.sunnychung.lib.multiplatform.kotlite.test.lexer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Number literals as Kotlin writes them: underscores between digits, and exponents. */
class LexerNumberTest {
    private fun tokens(code: String) = lexer(code).readAllTokens().dropLast(1).map { it.type to it.value }

    @Test
    fun underscoresSeparateDigits() {
        assertEquals(listOf(TokenType.Integer to 1000), tokens("1_000"))
        assertEquals(listOf(TokenType.Integer to 1000000), tokens("1__000_000"))
        assertEquals(listOf(TokenType.Long to 3000000000L), tokens("3_000_000_000"))
        assertEquals(listOf(TokenType.Long to 1000L), tokens("1_000L"))
        assertEquals(listOf(TokenType.Double to 1234.5678), tokens("1_234.567_8"))
    }

    @Test
    fun anExponentMakesADouble() {
        assertEquals(listOf(TokenType.Double to 1000.0), tokens("1e3"))
        assertEquals(listOf(TokenType.Double to 1500.0), tokens("1.5E3"))
        assertEquals(listOf(TokenType.Double to 0.0025), tokens("2.5e-3"))
        assertEquals(listOf(TokenType.Double to 20.0), tokens("2e+1"))
        assertEquals(listOf(TokenType.Double to 1e10), tokens("1e1_0"))
    }

    @Test
    fun aNumberEndsWhereKotlinEndsIt() {
        assertEquals(
            listOf(TokenType.Integer to 1, TokenType.Operator to ".", TokenType.Identifier to "e3"),
            tokens("1.e3"),
            "a dot not followed by a digit is a member access",
        )
        assertEquals(listOf(TokenType.Double to 1000.0, TokenType.Operator to ".", TokenType.Identifier to "mm"), tokens("1e3.mm"))
        assertEquals(listOf(TokenType.Integer to 2, TokenType.Operator to ".", TokenType.Identifier to "em"), tokens("2.em"))
        assertEquals(listOf(TokenType.Integer to 1, TokenType.Identifier to "_"), tokens("1_"), "an underscore after the last digit is not the number's")
        assertEquals(TokenType.Integer to 3, tokens("3e")[0], "an e without digits is not an exponent")
    }

    @Test
    fun aDoubleOutOfRangeIsRefused() {
        assertFailsWith<ParseException> { tokens("1e400") }
    }
}
