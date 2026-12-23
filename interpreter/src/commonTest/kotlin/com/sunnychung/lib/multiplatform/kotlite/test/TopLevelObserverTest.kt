package com.sunnychung.lib.multiplatform.kotlite.test

import com.sunnychung.lib.multiplatform.kotlite.KotliteInterpreter
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.RuntimeValue
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import com.sunnychung.lib.multiplatform.kotlite.model.TopLevelObserver
import com.sunnychung.lib.multiplatform.kotlite.model.UnitValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TopLevelObserverTest {
    private class Seen : TopLevelObserver {
        val events = ArrayList<String>()
        val values = ArrayList<RuntimeValue>()

        override fun before(position: SourcePosition) {
            events += "before ${position.lineNum}"
        }

        override fun after(position: SourcePosition, value: RuntimeValue) {
            events += "after ${position.lineNum}"
            values += value
        }
    }

    @Test
    fun eachTopLevelStatementIsToldInOrderWithItsValue() {
        val seen = Seen()
        val interpreter = KotliteInterpreter(
            filename = "<Test>",
            code = """
                val a = 6
                fun twice(x: Int) = x * 2
                twice(a) + 30
                "done"
            """.trimIndent(),
            executionEnvironment = ExecutionEnvironment(),
        )
        interpreter.topLevelObserver = seen
        val result = interpreter.eval()
        assertEquals(listOf("before 1", "after 1", "before 2", "after 2", "before 3", "after 3", "before 4", "after 4"), seen.events)
        assertTrue(seen.values[0] is UnitValue)
        assertTrue(seen.values[1] is UnitValue)
        assertEquals(42, (seen.values[2] as IntValue).value)
        assertEquals("done", (seen.values[3] as StringValue).value)
        assertEquals("done", (result as StringValue).value)
    }

    @Test
    fun aStatementThatFailsIsToldAsBegunAndNotAsDone() {
        val seen = Seen()
        val interpreter = KotliteInterpreter(
            filename = "<Test>",
            code = """
                val a = 1
                fun zero() = 0
                val b = a / zero()
                val c = 3
            """.trimIndent(),
            executionEnvironment = ExecutionEnvironment(),
        )
        interpreter.topLevelObserver = seen
        assertFailsWith<Throwable> { interpreter.eval() }
        assertEquals(listOf("before 1", "after 1", "before 2", "after 2", "before 3"), seen.events)
    }

    @Test
    fun withoutAnObserverTheScriptGivesItsLastValue() {
        val result = KotliteInterpreter(filename = "<Test>", code = "1\n2 + 3", executionEnvironment = ExecutionEnvironment()).eval()
        assertEquals(5, (result as IntValue).value)
    }
}
