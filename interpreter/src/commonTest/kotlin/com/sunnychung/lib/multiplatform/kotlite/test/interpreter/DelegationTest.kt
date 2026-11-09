package com.sunnychung.lib.multiplatform.kotlite.test.interpreter

import com.sunnychung.lib.multiplatform.kotlite.error.SemanticException
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Delegated properties, `val name by delegate`, as Kotlin defines them for top-level and local properties. */
class DelegationTest {
    private val box = "class Box(val v: Int) { operator fun getValue(thisRef: Any?, property: KProperty<*>): Int = v * 10 }\n"

    private fun run(code: String) = interpreter(code, isDebug = false).also { it.eval() }.symbolTable()

    private fun int(code: String, name: String) = (run(code).findPropertyByDeclaredName(name) as IntValue).value

    @Test
    fun readingADelegatedPropertyCallsGetValue() {
        assertEquals(41, int(box + "val x by Box(4)\nval y = x + 1", "y"))
        assertEquals(10, int(box + "val x: Int by Box(1)\nval y = x", "y"), "with its type declared")
    }

    @Test
    fun getValueIsCalledOnEveryRead() {
        val code = """
            var calls = 0
            class Counting { operator fun getValue(thisRef: Any?, property: KProperty<*>): Int { calls++; return calls } }
            val n by Counting()
            val a = n
            val b = n
        """.trimIndent()
        assertEquals(2, int(code, "b"))
    }

    @Test
    fun provideDelegateReceivesTheProperty() {
        val code = """
            class Named(val value: String) { operator fun getValue(thisRef: Any?, property: KProperty<*>): String = value }
            class Namer { operator fun provideDelegate(thisRef: Any?, property: KProperty<*>): Named = Named("I am " + property.name) }
            val alice by Namer()
            val said = alice
        """.trimIndent()
        assertEquals("I am alice", (run(code).findPropertyByDeclaredName("said") as StringValue).value)
    }

    @Test
    fun writingADelegatedVarCallsSetValue() {
        val code = """
            class Cell(var stored: Int) {
                operator fun getValue(thisRef: Any?, property: KProperty<*>): Int = stored
                operator fun setValue(thisRef: Any?, property: KProperty<*>, value: Int) { stored = value * 2 }
            }
            var c by Cell(1)
            c = 5
            val read = c
        """.trimIndent()
        assertEquals(10, int(code, "read"))
    }

    @Test
    fun localPropertiesCanBeDelegated() {
        assertEquals(21, int(box + "fun f(): Int {\n    val z by Box(2)\n    return z + 1\n}\nval r = f()", "r"))
        assertEquals(30, int(box + "var total = 0\nvar i = 0\nwhile (i < 3) {\n    val step by Box(1)\n    total += step\n    i++\n}\nval t = total", "t"))
    }

    @Test
    fun delegationIsTypeChecked() {
        assertFailsWith<SemanticException> { run(box + "val s: String by Box(1)") }
        assertFailsWith<SemanticException> { run("val q by 5") }
        assertFailsWith<SemanticException> { run(box + "val x by Box(1)\nx = 3") }
    }
}
