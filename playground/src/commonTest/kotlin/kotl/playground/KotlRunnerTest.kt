package kotl.playground

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class KotlRunnerTest {
    @Test
    fun defaultSnippetRunsCleanly() {
        val result = KotlRunner.run(KotlRunner.DEFAULT_CODE)
        assertNull(result.error, "Unexpected error: ${result.error}")
        assertTrue("Hello, kotl!" in result.output, result.output)
        assertTrue("Hello, dittoCODE! (x2)" in result.output, result.output)
        assertTrue("Hello, WebAssembly! (x3)" in result.output, result.output)
        assertTrue("Squares: 1, 4, 9, 16, 25" in result.output, result.output)
    }

    @Test
    fun preparingLeavesNothingInTheFirstRun() {
        KotlRunner.prepare()
        val result = KotlRunner.run("val greet = 2\nprintln(greet)")
        assertNull(result.error, "Unexpected error: ${result.error}")
        assertEquals("2", result.output.trim())
    }

    @Test
    fun infiniteLoopStopsAtStepLimit() {
        val result = KotlRunner.run("var x = 0; while (true) { x += 1 }")
        assertNotNull(result.error)
    }
}
