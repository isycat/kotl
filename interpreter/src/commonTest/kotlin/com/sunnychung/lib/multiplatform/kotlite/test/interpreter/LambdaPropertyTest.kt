package com.sunnychung.lib.multiplatform.kotlite.test.interpreter

import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import kotlin.test.Test
import kotlin.test.assertEquals

/** A class keeping a lambda in a property, generic or not, called as Kotlin calls it: `f(x)` inside, `box.f(x)` outside. */
class LambdaPropertyTest {
    private fun ints(code: String, vararg names: String) = interpreter(code.trimIndent(), isDebug = false).also { it.eval() }
        .symbolTable().let { table -> names.map { (table.findPropertyByDeclaredName(it) as IntValue).value } }

    @Test
    fun aClassCallsTheLambdaItKeeps() {
        val code = """
            class Scale(val f: (Int) -> Int) {
                fun of(x: Int): Int = f(x)
            }
            val s = Scale { it * 3 }
            val a = s.of(2)
            val b = s.f(5)
        """
        assertEquals(listOf(6, 15), ints(code, "a", "b"))
    }

    @Test
    fun aGenericClassKeepsALambdaOfItsTypeParameter() {
        val code = """
            class Box<T>(val f: (T) -> Int) {
                fun of(x: T): Int = f(x)
            }
            class Rule<T>(val test: (T) -> Boolean)
            fun <T> boxOf(f: (T) -> Int): Box<T> = Box<T>(f)
            fun <T> T.measured(box: Box<T>): Int = box.of(this)
            val a = Box<Int> { it * 2 }.of(4)
            val b = Box<Int> { it * 2 }.f(5)
            val c = if (Rule<Int> { it > 2 }.test(3)) 1 else 0
            val d = boxOf<Int> { it + 1 }.of(6)
            val e = 5.measured(Box<Int> { it * 3 })
            val typed: Box<Int> = boxOf { it * 10 }
            val f = typed.of(2) + 7.measured(boxOf { it - 1 })
        """
        assertEquals(listOf(8, 10, 1, 7, 15, 26), ints(code, "a", "b", "c", "d", "e", "f"))
    }
}
