package com.isycat.kotl.test

import com.isycat.kotl.Parser
import com.isycat.kotl.error.ExpectTokenMismatchException
import com.isycat.kotl.error.ParseException
import com.isycat.kotl.error.UnexpectedTokenException
import com.isycat.kotl.lexer.Lexer
import com.isycat.kotl.model.BinaryOpNode
import com.isycat.kotl.model.FrontendLimits
import com.isycat.kotl.model.FunctionCallNode
import com.isycat.kotl.model.FunctionTypeNode
import com.isycat.kotl.model.IntegerNode
import com.isycat.kotl.model.Token
import com.isycat.kotl.model.TokenType
import com.isycat.kotl.model.toTypeNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

fun parser(code: String) = Parser(Lexer(filename = "<Test>", code = code))

class ParserTest {

    fun Token.assertToken(type: TokenType, value: Any) {
        assertEquals(type, this.type)
        assertEquals(value, this.value)
    }

    @Test
    fun expressionWithBracketsAndBinaryOpsAndUnaryOps() {
        val expr = parser("1 + 5 * (7 + 3 )  - - - + - 2 ").expression()
        println(expr.toMermaid())
//        assertTrue(expr is BinaryOpNode)
//        assertEquals("+", expr.operator)
//        assertTrue(expr.node1 is IntegerNode)
//        assertEquals(1, (expr.node1 as IntegerNode).token.value)
//        assertTrue(expr.node2 is BinaryOpNode)
//        assertTrue((expr.node2 as BinaryOpNode).node1 is IntegerNode)
//        assertEquals(5, ((expr.node2 as BinaryOpNode).node1 as IntegerNode).token.value)
//        assertTrue((expr.node2 as BinaryOpNode).node2 is BinaryOpNode)
//        assertTrue(((expr.node2 as BinaryOpNode).node2 as BinaryOpNode).operator == "*")
//        assertTrue((((expr.node2 as BinaryOpNode).node2 as BinaryOpNode).node1 as IntegerNode) == "*")
    }

    @Test
    fun canParseFunctionCalls() {
        parser("""
            fun abc(a: Int, b : Int) {
                val x: Int = 1 + a - b
                val y: Int = x * x
            }
            
            abc(1 + 3, 2)
            val a: Unit = abc(3, 4 * 5)
        """.trimIndent()).script()
            .nodes.any { it is FunctionCallNode }
            .apply { assertTrue(this) }
    }

    @Test
    fun read() {
        val parser = parser("a = b + c")
        assertEquals(0, parser.tokenIndex)
        assertEquals(1, parser.allTokens.size)
        assertEquals(2, parser.tokenCharIndexes.size)
        assertEquals(0, parser.tokenCharIndexes[0])
        parser.currentToken.assertToken(TokenType.Identifier, "a")

        parser.readToken().assertToken(TokenType.Symbol, "=")
        parser.currentToken.assertToken(TokenType.Symbol, "=")
        assertEquals(1, parser.tokenIndex)
        assertEquals(2, parser.allTokens.size)
        assertEquals(3, parser.tokenCharIndexes.size)
        assertEquals(0, parser.tokenCharIndexes[0])
        assertEquals(1, parser.tokenCharIndexes[1])

        parser.readToken().assertToken(TokenType.Identifier, "b")
        parser.currentToken.assertToken(TokenType.Identifier, "b")
        assertEquals(2, parser.tokenIndex)
        assertEquals(3, parser.allTokens.size)
        assertEquals(4, parser.tokenCharIndexes.size)
        assertEquals(0, parser.tokenCharIndexes[0])
        assertEquals(1, parser.tokenCharIndexes[1])
        assertEquals(3, parser.tokenCharIndexes[2])

        parser.resetTokenToIndex(1)
        parser.currentToken.assertToken(TokenType.Symbol, "=")
        assertEquals(1, parser.tokenIndex)
        assertEquals(2, parser.allTokens.size)
        assertEquals(3, parser.tokenCharIndexes.size)
        assertEquals(0, parser.tokenCharIndexes[0])
        assertEquals(1, parser.tokenCharIndexes[1])

        parser.readToken().assertToken(TokenType.Identifier, "b")
        parser.currentToken.assertToken(TokenType.Identifier, "b")
        assertEquals(2, parser.tokenIndex)
        assertEquals(3, parser.allTokens.size)
        assertEquals(4, parser.tokenCharIndexes.size)
        assertEquals(0, parser.tokenCharIndexes[0])
        assertEquals(1, parser.tokenCharIndexes[1])
        assertEquals(3, parser.tokenCharIndexes[2])
    }

    @Test
    fun currentTokenExcludingNL() {
        val parser = parser("a = \n\n\n\n b + c")
        assertEquals(0, parser.tokenIndex)
        assertEquals(1, parser.allTokens.size)
        assertEquals(2, parser.tokenCharIndexes.size)
        assertEquals(0, parser.tokenCharIndexes[0])
        parser.currentToken.assertToken(TokenType.Identifier, "a")
        parser.currentTokenExcludingNL().assertToken(TokenType.Identifier, "a")
        parser.currentTokenExcludingNL().assertToken(TokenType.Identifier, "a")

        parser.readToken().assertToken(TokenType.Symbol, "=")
        parser.currentTokenExcludingNL().assertToken(TokenType.Symbol, "=")
        parser.currentTokenExcludingNL().assertToken(TokenType.Symbol, "=")

        parser.readToken().assertToken(TokenType.NewLine, "\n")
        parser.currentTokenExcludingNL().assertToken(TokenType.Identifier, "b")
        parser.currentTokenExcludingNL().assertToken(TokenType.Identifier, "b")

        parser.readToken().assertToken(TokenType.NewLine, "\n")
        parser.readToken().assertToken(TokenType.NewLine, "\n")
        parser.readToken().assertToken(TokenType.NewLine, "\n")

        parser.readToken().assertToken(TokenType.Identifier, "b")
        parser.currentTokenExcludingNL().assertToken(TokenType.Identifier, "b")
        parser.currentTokenExcludingNL().assertToken(TokenType.Identifier, "b")

        parser.readToken().assertToken(TokenType.Operator, "+")
        parser.currentTokenExcludingNL().assertToken(TokenType.Operator, "+")
        parser.currentTokenExcludingNL().assertToken(TokenType.Operator, "+")

        parser.readToken().assertToken(TokenType.Identifier, "c")
        parser.currentTokenExcludingNL().assertToken(TokenType.Identifier, "c")
        parser.currentTokenExcludingNL().assertToken(TokenType.Identifier, "c")

        parser.readToken().assertToken(TokenType.EOF, '\u0000')
    }

    @Test
    fun invalidQuestionMarkInExtensionFunctionDeclaration1() {
        assertFailsWith<ParseException> {
            parser("""
                fun Int.func?(): Int = 2
            """.trimIndent()
            ).script()
        }
    }

    @Test
    fun invalidQuestionMarkInExtensionFunctionDeclaration2() {
        assertFailsWith<ExpectTokenMismatchException> {
            parser("""
                fun kotlin?.Int.func(): Int = 2
            """.trimIndent()
            ).script()
        }
    }

    @Test
    fun nonAbstractFunctionMustHaveBody() {
        assertFailsWith<ExpectTokenMismatchException> {
            parser("""
                fun f()
            """.trimIndent()).script()
        }
    }

    @Test
    fun unsupportedModifier() {
        assertFailsWith<UnexpectedTokenException> {
            parser("""
                abc fun f()
            """.trimIndent()).script()
        }
    }

    @Test
    fun plainTypeNamesReadTheSameWithAndWithoutTheParser() {
        for (code in listOf("Int", "Int?", "T", "T1", "KProperty", "String?")) {
            val parsed = parser(code).type(isParseDottedIdentifiers = true, isIncludeLastIdentifierAsTypeName = true)
            val direct = code.toTypeNode("<Test>")
            assertEquals(parsed, direct, code)
            assertEquals(parsed.position, direct.position, code)
            assertEquals(code, direct.descriptiveName())
        }
    }

    @Test
    fun everyTypeStringGivesANewNode() {
        // The analyzer records what it resolves on type nodes, so two declarations must never share one.
        for (code in listOf("Int", "List<Int>", "T.() -> Unit")) {
            assertNotSame(code.toTypeNode("<Test>"), code.toTypeNode("<Test>"), code)
        }
    }

    @Test
    fun functionTypesWithReceiversAreStillRead() {
        fun functionType(code: String) = assertIs<FunctionTypeNode>(parser(code).type(), code)

        assertEquals("Int", functionType("Int.() -> Unit").receiverType?.descriptiveName())
        assertEquals("Int?", functionType("Int?.() -> Unit").receiverType?.descriptiveName())
        assertEquals("List<T>", functionType("List<T>.(Int) -> T").receiverType?.descriptiveName())
        assertEquals("Pair.Companion", functionType("Pair.Companion.() -> Unit").receiverType?.descriptiveName())
        assertNull(functionType("(value: Int, List<(T) -> R>) -> R").receiverType)
        assertIs<FunctionTypeNode>(parser("Map<K, V.() -> R>").type().arguments!![1])
    }

    @Test
    fun nestedTypeArgumentsAreReadOnce() {
        val depth = 24
        val code = "List<".repeat(depth) + "Int" + ">".repeat(depth)
        val type = Parser(Lexer("<Test>", code), FrontendLimits.unlimited().narrow { maxAstNodes = 100 }).type()
        assertEquals(code, type.descriptiveName())
    }
}
