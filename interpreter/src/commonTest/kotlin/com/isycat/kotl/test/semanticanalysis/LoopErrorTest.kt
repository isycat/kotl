package com.isycat.kotl.test.semanticanalysis

import kotlin.test.Test

class LoopErrorTest {
    @Test
    fun forLoopNonIterable() {
        assertSemanticFail("""
            var x = 0
            for (i in 123) {
                ++x
            }
        """.trimIndent())
    }
}
