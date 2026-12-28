package com.isycat.kotl.test.interpreter

import com.isycat.kotl.model.CustomFunctionDefinition
import com.isycat.kotl.model.CustomFunctionParameter
import com.isycat.kotl.model.ExecutionEnvironment
import com.isycat.kotl.model.GlobalProperty
import com.isycat.kotl.model.SourcePosition
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A provided global property named as a provided function, as an embedding's `floor` parameter beside its `floor(x)`:
 * a name that is not called is the property, through the overload resolution of a call it is an argument of.
 */
class GlobalPropertyNameTest {
    private fun environment() = ExecutionEnvironment().apply {
        registerGlobalProperty(GlobalProperty(SourcePosition.NONE, "floor", "Int", isMutable = false, getter = { 9 }))
        registerFunction(
            CustomFunctionDefinition(SourcePosition.NONE, null, "floor", "Double", parameterTypes = listOf(CustomFunctionParameter("x", "Double"))) { i, _, args, _ ->
                kotlin.math.floor((args[0] as Double))
            },
        )
        listOf("Int", "Double").forEach { type ->
            registerFunction(
                CustomFunctionDefinition(SourcePosition.NONE, null, "twice", type, parameterTypes = listOf(CustomFunctionParameter("x", type))) { i, _, args, _ ->
                    if (type == "Int") (args[0] as Int) * 2 else (args[0] as Double) * 2
                },
            )
        }
    }

    @Test
    fun aNameNotCalledIsThePropertyAndACallIsTheFunction() {
        val interpreter = interpreter("val a = floor + 1\nval b = twice(floor)\nval c = floor(2.5)", isDebug = false, executionEnvironment = environment())
        interpreter.eval()
        val table = interpreter.symbolTable()
        assertEquals(10, (table.findPropertyByDeclaredName("a") as Int))
        assertEquals(18, (table.findPropertyByDeclaredName("b") as Int), "twice(Int), the overload the property's type picks")
        assertEquals(2.0, (table.findPropertyByDeclaredName("c") as Double))
    }
}
