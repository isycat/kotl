package com.isycat.kotl.test.semanticanalysis

import com.isycat.kotl.model.DoubleValue
import com.isycat.kotl.model.ExecutionEnvironment
import com.isycat.kotl.model.GlobalProperty
import com.isycat.kotl.model.SourcePosition
import kotlin.test.Test

class CustomBuiltinPropertyTest {

    @Test
    fun cannotWriteToImmutableProperty() {
        val env = ExecutionEnvironment().apply {
            registerGlobalProperty(
                GlobalProperty(
                    position = SourcePosition("<Test>", 1, 1),
                    declaredName = "myPi",
                    type = "Double",
                    isMutable = false,
                    getter = { interpreter -> DoubleValue(3.14, interpreter.symbolTable()) },
                )
            )
        }
        assertSemanticFail("""
            myPi = 123.0
        """.trimIndent(), environment = env)
    }

    @Test
    fun accessNullablePropertyMemberWithDot() {
        val env = ExecutionEnvironment().apply {
            registerGlobalProperty(
                GlobalProperty(
                    position = SourcePosition("<Test>", 1, 1),
                    declaredName = "x",
                    type = "Pair<Int, Int>?",
                    isMutable = false,
                    getter = { interpreter -> DoubleValue(3.14, interpreter.symbolTable()) },
                )
            )
        }
        assertSemanticFail("""
            val y = x.first
        """.trimIndent(), environment = env)
    }

    @Test
    fun incorrectType() {
        val env = ExecutionEnvironment().apply {
            registerGlobalProperty(
                GlobalProperty(
                    position = SourcePosition("<Test>", 1, 1),
                    declaredName = "myPi",
                    type = "Double",
                    isMutable = false,
                    getter = { interpreter -> DoubleValue(3.14, interpreter.symbolTable()) },
                )
            )
        }
        assertSemanticFail("""
            val x: Int? = myPi
        """.trimIndent(), environment = env)
    }
}
