package com.sunnychung.lib.multiplatform.kotlite.test.interpreter

import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import kotlin.test.Test
import kotlin.test.assertEquals

/** Kotlin's smart casts: where a condition says what a `val` or a parameter is, it is read as that. */
class SmartCastTest {
    private fun ints(code: String, vararg names: String) = interpreter(code.trimIndent(), isDebug = false).also { it.eval() }
        .symbolTable().let { table -> names.map { (table.findPropertyByDeclaredName(it) as IntValue).value } }

    @Test
    fun aTypeTestNarrowsWhereItHolds() {
        val code = """
            class Box(val n: Int)
            fun f(x: Any): Int = if (x is Box) x.n else 0
            fun g(x: Any): Int = if (x !is Int) 0 else x + 1
            fun h(x: Any): Int = when (x) {
                is Int -> x * 2
                is Box -> x.n
                else -> 0
            }
            val a = f(Box(4)) + f(1)
            val b = g(4) + g(Box(1))
            val c = h(3) + h(Box(5)) + h("s")
        """
        assertEquals(listOf(4, 5, 11), ints(code, "a", "b", "c"))
    }

    @Test
    fun aNullCheckNarrowsAndConditionsCombine() {
        val code = """
            fun f(x: Int?): Int = if (x != null) x + 1 else 0
            fun g(x: Int?, y: Int?): Int = if (x != null && y != null) x + y else -1
            fun h(x: Int?): Int = if (x == null || x < 0) 0 else x
            fun k(x: Int?): Int = if (!(x == null)) x * 3 else 0
            fun m(x: Int?): Int = when {
                x == null -> 0
                x > 10 -> 10
                else -> x
            }
            val a = f(4) + f(null)
            val b = g(1, 2) + g(1, null)
            val c = h(-2) + h(7) + h(null)
            val d = k(2) + m(null) + m(50) + m(3)
        """
        assertEquals(listOf(5, 2, 7, 19), ints(code, "a", "b", "c", "d"))
    }

    @Test
    fun anEarlyExitNarrowsWhatFollows() {
        val code = """
            fun f(x: Int?): Int {
                if (x == null) return 0
                return x + 1
            }
            fun g(xs: List<Int?>): Int {
                var t = 0
                for (x in xs) {
                    if (x == null) continue
                    t += x
                }
                return t
            }
            fun <T> list(vararg values: T): List<T> = values
            val a = f(4) + f(null)
            val b = g(list(1, null, 2))
        """
        assertEquals(listOf(5, 3), ints(code, "a", "b"))
    }
}
