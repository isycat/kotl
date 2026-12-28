package com.isycat.kotl.test

import com.isycat.kotl.KotlInterpreter
import com.isycat.kotl.evalKotlExpression
import com.isycat.kotl.model.ExecutionEnvironment
import com.isycat.kotl.model.IntValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PublicApiTest {
    @Test
    fun evalCode() {
        val interpreter = KotlInterpreter(
            filename = "<Test>",
            code = "val a = (1 + 2) * 4",
            executionEnvironment = ExecutionEnvironment(),
        )
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        val result = symbolTable.findPropertyByDeclaredName("a")
        assertTrue(result is IntValue)
        assertEquals(12, result.value)
    }

    @Test
    fun evalExpression() {
        val result = evalKotlExpression(
            filename = "<Test>",
            code = "(1 + 2) * 4",
            executionEnvironment = ExecutionEnvironment(),
        )
        assertTrue(result is IntValue)
        assertEquals(12, result.value)
    }
}
