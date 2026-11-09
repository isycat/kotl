package com.sunnychung.lib.multiplatform.kotlite.test.interpreter

import com.sunnychung.lib.multiplatform.kotlite.error.SemanticException
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** A generic call's type arguments inferred from where its result goes, as Kotlin infers them. */
class ExpectedTypeInferenceTest {
    private val helpers = """
        fun <T> rule(f: (T) -> Int): (T) -> Int = f
        fun <T> list(vararg values: T): List<T> = values
        fun <T> List<T>.total(measure: (T) -> Int): Int {
            var t = 0
            for (x in this) { t += measure(x) }
            return t
        }
        fun <T> T.measured(measure: (T) -> Int): Int = measure(this)
        fun <T, R> T.into(f: (T) -> R): R = f(this)
    """.trimIndent()

    private fun ints(code: String, vararg names: String) = interpreter(helpers + "\n" + code.trimIndent(), isDebug = false).also { it.eval() }
        .symbolTable().let { table -> names.map { (table.findPropertyByDeclaredName(it) as IntValue).value } }

    @Test
    fun anArgumentTakesTheTypeItsParameterExpects() {
        val code = """
            val a = list(1, 2, 3).total(rule { it * 10 })
            val b = 7.measured(rule { it + 1 })
        """
        assertEquals(listOf(60, 8), ints(code, "a", "b"))
    }

    @Test
    fun aDeclaredTypeAReturnAndAnAssignmentAreExpectedTypes() {
        val code = """
            val declared: (Int) -> Int = rule { it + 1 }
            fun made(): (Int) -> Int = rule { it * 10 }
            fun returned(): (Int) -> Int {
                return rule { it * 100 }
            }
            var assigned: (Int) -> Int = declared
            assigned = rule { it * 1000 }
            val a = declared(2)
            val b = made()(2)
            val c = returned()(1)
            val d = assigned(1)
        """
        assertEquals(listOf(3, 20, 100, 1000), ints(code, "a", "b", "c", "d"))
    }

    @Test
    fun whatTheArgumentsAndLambdasSayIsInferredAsBefore() {
        val code = """
            val a = 5.measured(rule { it.into { x -> x * 2 } })
            val b = 3.measured(rule<Int> { 7 })
            val c = list(1, 2, 3).total(rule { it.into { x -> x + 1 } })
            val d = 4.into { it * 3 }.into { it + 1 }
        """
        assertEquals(listOf(10, 7, 9, 13), ints(code, "a", "b", "c", "d"))
    }

    @Test
    fun withNoExpectedTypeTheLambdaCannotBeTyped() {
        assertFailsWith<SemanticException> { ints("val a = rule { it * 2 }") }
    }
}
