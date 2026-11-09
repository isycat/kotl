package com.sunnychung.lib.multiplatform.kotlite.test.interpreter

import com.sunnychung.lib.multiplatform.kotlite.error.SemanticException
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Data classes, objects and sealed types, as Kotlin declares them. */
class DataObjectSealedTest {
    private fun run(code: String) = interpreter(code.trimIndent(), isDebug = false).also { it.eval() }.symbolTable()

    private fun ints(code: String, vararg names: String) = run(code).let { table -> names.map { (table.findPropertyByDeclaredName(it) as IntValue).value } }

    @Test
    fun aDataClassComparesCopiesDestructuresAndWritesItself() {
        val code = """
            data class Hole(val x: Int, val depth: Int)
            data class Pair2<A>(val first: A, val second: A)
            val h = Hole(3, 10)
            val (x, depth) = h.copy(depth = 12)
            val a = if (h == Hole(3, 10) && h != Hole(3, 11)) 1 else 0
            val b = x + depth
            val c = if (h.hashCode() == Hole(3, 10).hashCode()) 1 else 0
            val d = if (Pair2(1, 2) == Pair2(1, 2)) Pair2(1, 2).copy(second = 5).second else 0
            val written = h.toString() + " " + Pair2(1, 2).toString()
        """
        val table = run(code)
        assertEquals(listOf(1, 15, 1, 5), listOf("a", "b", "c", "d").map { (table.findPropertyByDeclaredName(it) as IntValue).value })
        assertEquals("Hole(x=3, depth=10) Pair2(first=1, second=2)", (table.findPropertyByDeclaredName("written") as StringValue).value)
    }

    @Test
    fun anObjectIsOneInstanceUnderItsName() {
        val code = """
            interface Named { fun label(): Int }
            object Config : Named {
                val size = 3
                var count = 0
                fun twice(): Int = size * 2
                override fun label(): Int = 7
            }
            data object Empty
            Config.count += 2
            Config.count += 3
            fun labelOf(n: Named): Int = n.label()
            val a = Config.size + Config.twice()
            val b = Config.count
            val c = labelOf(Config)
            val e = if (Empty.toString() == "Empty") 1 else 0
        """
        assertEquals(listOf(9, 5, 7, 1), ints(code, "a", "b", "c", "e"))
    }

    @Test
    fun aSealedClassIsAbstractAndItsSubclassesAreItsCases() {
        val code = """
            sealed class Shape
            class Square(val side: Int) : Shape()
            class Circle(val r: Int) : Shape()
            sealed interface Kind
            class Hollow : Kind
            fun area(s: Shape): Int = when (s) {
                is Square -> s.side * s.side
                is Circle -> 3 * s.r * s.r
                else -> 0
            }
            val a = area(Square(3)) + area(Circle(1))
            val b = if (Hollow() is Kind) 1 else 0
        """
        assertEquals(listOf(12, 1), ints(code, "a", "b"))
        assertFailsWith<SemanticException> { run("sealed class Shape\nval s = Shape()") }
    }

    @Test
    fun aPropertyNamedAsAFunctionIsReadAsTheProperty() {
        assertEquals(listOf(7, 4), ints("fun floor(x: Int): Int = x\nval floor = 3\nval a = floor + 4\nval b = floor(4)", "a", "b"))
    }

    @Test
    fun dataAndSealedAreStillNames() {
        assertEquals(listOf(4, 6), ints("val data = 3\nval sealed = 5\nval a = data + 1\nval b = sealed + 1", "a", "b"))
    }
}
