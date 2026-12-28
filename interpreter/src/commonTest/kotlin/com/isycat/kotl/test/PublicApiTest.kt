package com.isycat.kotl.test

import com.isycat.kotl.KotlInterpreter
import com.isycat.kotl.evalKotlExpression
import com.isycat.kotl.model.ExecutionEnvironment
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
        val result = interpreter.property("a")
        assertTrue(result is Int)
        assertEquals(12, result)
    }

    @Test
    fun evalExpression() {
        val result = evalKotlExpression(
            filename = "<Test>",
            code = "(1 + 2) * 4",
            executionEnvironment = ExecutionEnvironment(),
        )
        assertTrue(result is Int)
        assertEquals(12, result)
    }

    @Test
    fun evalAsNativeType() {
        val interpreter = KotlInterpreter(
            filename = "<Test>",
            code = "fun area(w: Int, h: Int) = w * h\narea(6, 7)",
            executionEnvironment = ExecutionEnvironment(),
        )
        assertEquals(42, interpreter.eval())
        interpreter.reset()
        assertEquals(42, interpreter.evalAs<Int>())
    }
}
