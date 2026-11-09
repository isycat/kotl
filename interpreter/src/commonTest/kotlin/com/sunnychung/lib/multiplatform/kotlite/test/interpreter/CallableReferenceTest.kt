package com.sunnychung.lib.multiplatform.kotlite.test.interpreter

import com.sunnychung.lib.multiplatform.kotlite.error.SemanticException
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Function and property references, `::f`, `Type::f` and `Type::p`, as the lambdas Kotlin defines them to be. */
class CallableReferenceTest {
    private val list = "fun <T> list(vararg values: T): List<T> = values\n" +
        "fun <T> List<T>.total(f: (T) -> Int): Int {\n    var t = 0\n    for (x in this) { t += f(x) }\n    return t\n}\n"

    private fun ints(code: String, vararg names: String) = interpreter(code, isDebug = false).also { it.eval() }.symbolTable().let { table ->
        names.map { (table.findPropertyByDeclaredName(it) as IntValue).value }
    }

    @Test
    fun aFunctionReferenceIsAValueAndAnArgument() {
        val code = list + """
            fun twice(x: Int): Int = x * 2
            val f = ::twice
            val a = f(4)
            val b = list(1, 2, 3).total(::twice)
        """.trimIndent()
        assertEquals(listOf(8, 12), ints(code, "a", "b"))
    }

    @Test
    fun membersExtensionsAndPropertiesAreReferencedThroughTheirType() {
        val code = list + """
            class P(val x: Int) {
                fun scaled(k: Int): Int = x * k
            }
            fun Int.plusTwo(): Int = this + 2
            val scaled = P::scaled
            val a = scaled(P(3), 5)
            val b = list(P(1), P(2), P(3)).total(P::x)
            val c = list(5, 6).total(Int::plusTwo)
        """.trimIndent()
        assertEquals(listOf(15, 6, 15), ints(code, "a", "b", "c"))
    }

    @Test
    fun anOverloadedOrUnknownNameIsRefused() {
        assertFailsWith<SemanticException> { interpreter("fun f(x: Int): Int = x\nfun f(x: String): Int = 1\nval g = ::f", isDebug = false) }
        assertFailsWith<SemanticException> { interpreter("val g = ::nothing", isDebug = false) }
    }
}
