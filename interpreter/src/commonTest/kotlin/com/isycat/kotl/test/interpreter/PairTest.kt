package com.isycat.kotl.test.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals

class PairTest {
    @Test
    fun simplePairCreatedUsingToInfix() {
        val interpreter = interpreter("""
            val p: Pair<String, String> = "abc" to "def"
            val a: String = p.first
            val b: String = p.second
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        println(symbolTable.propertyValues)
        assertEquals(3, symbolTable.propertyValues.size)
        assertEquals("abc", (symbolTable.findPropertyByDeclaredName("a") as String))
        assertEquals("def", (symbolTable.findPropertyByDeclaredName("b") as String))
    }

    @Test
    fun pairOfDifferentTypes() {
        val interpreter = interpreter("""
            val p: Pair<String, Int> = "abc" to (123 + 4)
            val a: String = p.first
            val b: Int = p.second
            
            val q = b to 45.6
            val c = q.first
            val d = q.second
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        println(symbolTable.propertyValues)
        assertEquals(6, symbolTable.propertyValues.size)
        assertEquals("abc", (symbolTable.findPropertyByDeclaredName("a") as String))
        assertEquals(127, (symbolTable.findPropertyByDeclaredName("b") as Int))
        assertEquals(127, (symbolTable.findPropertyByDeclaredName("c") as Int))
        compareNumber(45.6, symbolTable.findPropertyByDeclaredName("d") as Double)
    }

    @Test
    fun pairOfNestedGenericClasses1() {
        val interpreter = interpreter("""
            class Value<T>(val value: T)
            class A(val a: Int, val b: String)
            class B(val x: Value<Double>)
            val p = Value(Value(A(123, "abc"))) to Value(B(Value(45.6)))
            val a: Int = p.first.value.value.a
            val b: String = p.first.value.value.b
            val c = p.second.value.x.value
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        println(symbolTable.propertyValues)
        assertEquals(4, symbolTable.propertyValues.size)
        assertEquals(123, (symbolTable.findPropertyByDeclaredName("a") as Int))
        assertEquals("abc", (symbolTable.findPropertyByDeclaredName("b") as String))
        compareNumber(45.6, symbolTable.findPropertyByDeclaredName("c") as Double)
    }

    @Test
    fun pairOfNestedGenericClasses2() {
        val interpreter = interpreter("""
            open class Base
            class Value<T>(val value: T) : Base()
            class A(val a: Int, val b: String) : Base()
            class B(val x: Value<Double>) : Base()
            val p = Value(Value(A(123, "abc"))) to Value(B(Value(45.6)))
            val a: Int = p.first.value.value.a
            val b: String = p.first.value.value.b
            val c = p.second.value.x.value
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        println(symbolTable.propertyValues)
        assertEquals(4, symbolTable.propertyValues.size)
        assertEquals(123, (symbolTable.findPropertyByDeclaredName("a") as Int))
        assertEquals("abc", (symbolTable.findPropertyByDeclaredName("b") as String))
        compareNumber(45.6, symbolTable.findPropertyByDeclaredName("c") as Double)
    }

    @Test
    fun nestedPairs() {
        val interpreter = interpreter("""
            val x = 67 to "abc"
            val p = 12 to ( (345 to x) to 89 )
            val a = p.first
            val b = p.second.first.first
            val c = p.second.first.second.first
            val d = p.second.first.second.second
            val e = p.second.second
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        println(symbolTable.propertyValues)
        assertEquals(7, symbolTable.propertyValues.size)
        assertEquals(12, (symbolTable.findPropertyByDeclaredName("a") as Int))
        assertEquals(345, (symbolTable.findPropertyByDeclaredName("b") as Int))
        assertEquals(67, (symbolTable.findPropertyByDeclaredName("c") as Int))
        assertEquals("abc", (symbolTable.findPropertyByDeclaredName("d") as String))
        assertEquals(89, (symbolTable.findPropertyByDeclaredName("e") as Int))
    }

    @Test
    fun pairOfSameClass() {
        val interpreter = interpreter("""
            open class Base
            class Value<T>(val value: T) : Base()
            class B(val x: Int) : Base()
            val p = Pair(Value(B(123)), Value(B(234)))
            val a: Int = p.first.value.x
            val b: Int = p.second.value.x
        """.trimIndent())
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        println(symbolTable.propertyValues)
        assertEquals(3, symbolTable.propertyValues.size)
        assertEquals(123, (symbolTable.findPropertyByDeclaredName("a") as Int))
        assertEquals(234, (symbolTable.findPropertyByDeclaredName("b") as Int))
    }
}
