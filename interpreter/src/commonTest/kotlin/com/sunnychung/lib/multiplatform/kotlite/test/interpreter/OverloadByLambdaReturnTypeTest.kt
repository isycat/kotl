package com.sunnychung.lib.multiplatform.kotlite.test.interpreter

import com.sunnychung.lib.multiplatform.kotlite.model.DoubleValue
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import kotlin.test.Test
import kotlin.test.assertEquals

/** Overloads that differ only in what a function-type parameter returns are told apart by the lambda, as Kotlin's `sumOf`. */
class OverloadByLambdaReturnTypeTest {
    @Test
    fun theLambdasReturnTypePicksTheOverload() {
        val interpreter = interpreter("""
            class Box<T>(val value: T)
            fun <T> Box<T>.total(f: (T) -> Int): Int = f(value) + 1
            fun <T> Box<T>.total(f: (T) -> Double): Double = f(value) + 0.5
            fun total(f: (Int) -> Int): Int = f(10)
            fun total(f: (Int) -> Double): Double = f(10) * 2.0
            fun twice(x: Int): Int = x * 2
            val a = Box(3).total { it * 2 }
            val b = Box(3).total { it * 2.0 }
            val c = total { it + 1 }
            val d = total { it / 4.0 }
            val e = Box(3).total(::twice)
        """.trimIndent(), isDebug = false)
        interpreter.eval()
        val table = interpreter.callStack.currentSymbolTable()
        assertEquals(7, (table.findPropertyByDeclaredName("a") as IntValue).value)
        assertEquals(6.5, (table.findPropertyByDeclaredName("b") as DoubleValue).value)
        assertEquals(11, (table.findPropertyByDeclaredName("c") as IntValue).value)
        assertEquals(5.0, (table.findPropertyByDeclaredName("d") as DoubleValue).value)
        assertEquals(7, (table.findPropertyByDeclaredName("e") as IntValue).value)
    }
}
