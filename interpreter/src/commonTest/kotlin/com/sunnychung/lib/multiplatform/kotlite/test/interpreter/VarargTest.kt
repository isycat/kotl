package com.sunnychung.lib.multiplatform.kotlite.test.interpreter

import com.sunnychung.lib.multiplatform.kotlite.error.SemanticException
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionParameter
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.KotlinValueHolder
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** A vararg parameter in any position, as Kotlin has it: the parameters after it are passed by name or as a trailing lambda. */
class VarargTest {
    private fun ints(code: String, vararg names: String, env: ExecutionEnvironment = ExecutionEnvironment()): List<Int> {
        val interpreter = interpreter(code, isDebug = false, executionEnvironment = env)
        interpreter.eval()
        return names.map { (interpreter.symbolTable().findPropertyByDeclaredName(it) as IntValue).value }
    }

    @Test
    fun aVarargAfterOtherParametersTakesTheRestOfThePositionalArguments() {
        val code = """
            fun sum(base: Int, vararg values: Int): Int {
                var total = base * 100
                for (v in values) { total += v }
                return total
            }
            val a = sum(1)
            val b = sum(1, 2)
            val c = sum(1, 2, 3, 4)
        """.trimIndent()
        assertEquals(listOf(100, 102, 109), ints(code, "a", "b", "c"))
    }

    @Test
    fun parametersAfterAVarargArePassedByNameOrAsATrailingLambda() {
        val code = """
            fun scaled(vararg values: Int, factor: Int): Int {
                var total = 0
                for (v in values) { total += v * factor }
                return total
            }
            fun mapped(vararg values: Int, f: (Int) -> Int): Int {
                var total = 0
                for (v in values) { total += f(v) }
                return total
            }
            val a = scaled(1, 2, 3, factor = 10)
            val b = mapped(1, 2, 3) { it * 2 }
        """.trimIndent()
        assertEquals(listOf(60, 12), ints(code, "a", "b"))
    }

    @Test
    fun aVarargBetweenOtherParameters() {
        val code = """
            fun around(first: Int, vararg middle: Int, last: Int = 7): Int {
                var total = first * 1000 + last
                for (m in middle) { total += m * 10 }
                return total
            }
            val a = around(1, 2, 3)
            val b = around(1, 2, last = 4)
            val c = around(first = 5, last = 6)
        """.trimIndent()
        assertEquals(listOf(1057, 1024, 5006), ints(code, "a", "b", "c"))
    }

    @Test
    fun aProvidedFunctionTakesAVarargAfterOtherParameters() {
        val env = ExecutionEnvironment().apply {
            registerFunction(
                CustomFunctionDefinition(
                    position = SourcePosition.NONE,
                    receiverType = null,
                    functionName = "joined",
                    returnType = "String",
                    parameterTypes = listOf(
                        CustomFunctionParameter("prefix", "String"),
                        CustomFunctionParameter("parts", "Int", modifiers = setOf("vararg")),
                    ),
                    executable = { interpreter, _, args, _ ->
                        val parts = (args[1] as KotlinValueHolder<*>).value as List<*>
                        StringValue((args[0] as StringValue).value + ":" + parts.joinToString(",") { (it as IntValue).value.toString() }, interpreter.symbolTable())
                    },
                ),
            )
        }
        val interpreter = interpreter("val s = joined(\"n\", 1, 2, 3)\nval t = joined(\"none\")", isDebug = false, executionEnvironment = env)
        interpreter.eval()
        assertEquals("n:1,2,3", (interpreter.symbolTable().findPropertyByDeclaredName("s") as StringValue).value)
        assertEquals("none:", (interpreter.symbolTable().findPropertyByDeclaredName("t") as StringValue).value)
    }

    @Test
    fun aVarargIsCheckedLikeAnyParameter() {
        assertFailsWith<SemanticException>("one vararg per function") { interpreter("fun f(vararg a: Int, vararg b: Int) {}", isDebug = false) }
        assertFailsWith<SemanticException>("each value has the vararg's type") {
            interpreter("fun f(a: String, vararg b: Int) {}\nf(\"x\", 1, \"y\")", isDebug = false)
        }
        assertFailsWith<SemanticException>("a parameter after the vararg is passed by name") {
            interpreter("fun f(vararg a: Int, b: String) {}\nf(1, \"y\")", isDebug = false)
        }
    }
}
