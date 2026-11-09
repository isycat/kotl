package com.sunnychung.lib.multiplatform.kotlite.test.interpreter

import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import kotlin.test.Test
import kotlin.test.assertEquals

/** A script's own extension properties, read and written as Kotlin's: `val Int.twice: Int get() = this * 2`. */
class ScriptExtensionPropertyTest {
    @Test
    fun extensionPropertiesReadAndWrite() {
        val code = """
            val Int.twice: Int get() = this * 2
            class Box(var n: Int)
            var Box.doubled: Int
                get() = n * 2
                set(value) { n = value / 2 }
            class Holder<T>(val item: T)
            val <T> Holder<T>.held: T get() = item
            val a = 3.twice + 1.twice
            val box = Box(4)
            val b = box.doubled
            box.doubled = 10
            val c = box.n
            val d = Holder(7).held
        """.trimIndent()
        val table = interpreter(code, isDebug = false).also { it.eval() }.symbolTable()
        assertEquals(listOf(8, 8, 5, 7), listOf("a", "b", "c", "d").map { (table.findPropertyByDeclaredName(it) as IntValue).value })
    }
}
