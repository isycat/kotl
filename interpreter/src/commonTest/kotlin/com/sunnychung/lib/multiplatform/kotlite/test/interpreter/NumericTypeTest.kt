package com.sunnychung.lib.multiplatform.kotlite.test.interpreter

import com.sunnychung.lib.multiplatform.kotlite.model.DoubleValue
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.LongValue
import kotlin.test.Test
import kotlin.test.assertEquals

class NumericTypeTest {

    @Test
    fun positiveIntegerZeroAndNegativeInteger() {
        val interpreter = interpreter("""
            val a: Int = 0
            val b: Int = 15
            val c: Int = -12
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        println(symbolTable.propertyValues)
        assertEquals(3, symbolTable.propertyValues.size)
        assertEquals(0, (symbolTable.findPropertyByDeclaredName("a") as IntValue).value)
        assertEquals(15, (symbolTable.findPropertyByDeclaredName("b") as IntValue).value)
        assertEquals(-12, (symbolTable.findPropertyByDeclaredName("c") as IntValue).value)
    }

    @Test
    fun positiveIntegerZeroAndNegativeIntegerWithDot() {
        val interpreter = interpreter("""
            fun <T> T.f(): T = this
            val a: Int = 0.f()
            val b: Int = 15.f()
            val c: Int = -12.f()
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        println(symbolTable.propertyValues)
        assertEquals(3, symbolTable.propertyValues.size)
        assertEquals(0, (symbolTable.findPropertyByDeclaredName("a") as IntValue).value)
        assertEquals(15, (symbolTable.findPropertyByDeclaredName("b") as IntValue).value)
        assertEquals(-12, (symbolTable.findPropertyByDeclaredName("c") as IntValue).value)
    }
}

/** Underscores and exponents in number literals reach the program as the numbers they write. */
class NumberLiteralFormTest {
    @Test
    fun anIntegerLiteralDeclaresALongAsKotlinTypesIt() {
        val interpreter = interpreter("""
            val a: Long = 4
            val b: Long = -7
            val c = a + b
        """.trimIndent(), isDebug = false)
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(listOf(4L, -7L, -3L), listOf("a", "b", "c").map { (symbolTable.findPropertyByDeclaredName(it) as LongValue).value })
    }

    @Test
    fun underscoresAndExponentsAreTheNumbersTheyWrite() {
        val interpreter = interpreter("""
            val a: Int = 1_000 + 2
            val b: Double = 1.5e3 + 2.5e-1
            val c: Long = 3_000_000_000
            val d: Double = 1e3
        """.trimIndent(), isDebug = false)
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        assertEquals(1002, (symbolTable.findPropertyByDeclaredName("a") as IntValue).value)
        assertEquals(1500.25, (symbolTable.findPropertyByDeclaredName("b") as DoubleValue).value)
        assertEquals(3000000000L, (symbolTable.findPropertyByDeclaredName("c") as LongValue).value)
        assertEquals(1000.0, (symbolTable.findPropertyByDeclaredName("d") as DoubleValue).value)
    }
}
