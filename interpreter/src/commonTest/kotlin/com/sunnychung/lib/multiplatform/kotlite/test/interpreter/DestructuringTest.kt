package com.sunnychung.lib.multiplatform.kotlite.test.interpreter

import com.sunnychung.lib.multiplatform.kotlite.error.SemanticException
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Destructuring, as Kotlin defines it: each name is the value's `componentN()`, and `_` skips one. */
class DestructuringTest {
    private val list = "fun <T> list(vararg values: T): List<T> = values\n"

    private fun run(code: String) = interpreter(code, isDebug = false).also { it.eval() }.symbolTable()

    private fun ints(code: String, vararg names: String) = run(code).let { table ->
        names.map { (table.findPropertyByDeclaredName(it) as IntValue).value }
    }

    @Test
    fun aDeclarationTakesEachComponent() {
        assertEquals(listOf(1, 2), ints("val (a, b) = 1 to 2", "a", "b"))
        assertEquals(listOf(5), ints("val (_, b) = \"x\" to 5", "b"))
        val code = """
            class Point(val x: Int, val y: Int, val z: Int) {
                operator fun component1(): Int = x
                operator fun component2(): Int = y
                operator fun component3(): Int = z
            }
            fun f(): Int {
                val (x, _, z) = Point(3, 4, 5)
                return x * 10 + z
            }
            val r = f()
            var (m, n) = 7 to 8
            m += n
        """.trimIndent()
        assertEquals(listOf(35, 15), ints(code, "r", "m"))
    }

    @Test
    fun aForLoopDestructuresEachElement() {
        val code = list + """
            var total = 0
            for ((i, x) in list(10, 20, 30).withIndex()) { total += i * x }
            var keys = ""
            for ((k, _) in list("a" to 1, "b" to 2)) { keys += k }
        """.trimIndent()
        val table = run(code)
        assertEquals(20 + 60, (table.findPropertyByDeclaredName("total") as IntValue).value)
        assertEquals("ab", (table.findPropertyByDeclaredName("keys") as StringValue).value)
    }

    @Test
    fun aLambdaDestructuresItsParameters() {
        val code = list + """
            fun <T> List<T>.total(f: (T) -> Int): Int {
                var t = 0
                for (x in this) { t += f(x) }
                return t
            }
            val r = list(1 to 2, 3 to 4).total { (a, b) -> a * b }
            val s = list(1 to 2, 3 to 4).total { (_, b) -> b }
            val w = list(10, 20).withIndex().total { (i, x) -> i + x }
        """.trimIndent()
        assertEquals(listOf(14, 6, 31), ints(code, "r", "s", "w"))
    }

    @Test
    fun indexedValuesHaveTheirIndexAndValue() {
        val code = list + "var i = 0\nvar x = 0\nfor (v in list(10, 20).withIndex()) {\n    i = v.index\n    x = v.value\n}"
        assertEquals(listOf(1, 20), ints(code, "i", "x"))
    }

    @Test
    fun aMissingComponentIsATypeError() {
        assertFailsWith<SemanticException> { run("val (a, b, c) = 1 to 2") }
        assertFailsWith<SemanticException> { run("class C\nval (a) = C()") }
    }
}
