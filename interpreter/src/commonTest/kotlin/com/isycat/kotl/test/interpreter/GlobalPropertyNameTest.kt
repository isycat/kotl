package com.isycat.kotl.test.interpreter

import com.isycat.kotl.model.CustomFunctionDefinition
import com.isycat.kotl.model.CustomFunctionParameter
import com.isycat.kotl.model.DoubleValue
import com.isycat.kotl.model.ExecutionEnvironment
import com.isycat.kotl.model.GlobalProperty
import com.isycat.kotl.model.IntValue
import com.isycat.kotl.model.SourcePosition
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A provided global property named as a provided function, as an embedding's `floor` parameter beside its `floor(x)`:
 * a name that is not called is the property, through the overload resolution of a call it is an argument of.
 */
class GlobalPropertyNameTest {
    private fun environment() = ExecutionEnvironment().apply {
        registerGlobalProperty(GlobalProperty(SourcePosition.NONE, "floor", "Int", isMutable = false, getter = { IntValue(9, it.symbolTable()) }))
        registerFunction(
            CustomFunctionDefinition(SourcePosition.NONE, null, "floor", "Double", parameterTypes = listOf(CustomFunctionParameter("x", "Double"))) { i, _, args, _ ->
                DoubleValue(kotlin.math.floor((args[0] as DoubleValue).value), i.symbolTable())
            },
        )
        listOf("Int", "Double").forEach { type ->
            registerFunction(
                CustomFunctionDefinition(SourcePosition.NONE, null, "twice", type, parameterTypes = listOf(CustomFunctionParameter("x", type))) { i, _, args, _ ->
                    if (type == "Int") IntValue((args[0] as IntValue).value * 2, i.symbolTable()) else DoubleValue((args[0] as DoubleValue).value * 2, i.symbolTable())
                },
            )
        }
    }

    @Test
    fun aNameNotCalledIsThePropertyAndACallIsTheFunction() {
        val interpreter = interpreter("val a = floor + 1\nval b = twice(floor)\nval c = floor(2.5)", isDebug = false, executionEnvironment = environment())
        interpreter.eval()
        val table = interpreter.symbolTable()
        assertEquals(10, (table.findPropertyByDeclaredName("a") as IntValue).value)
        assertEquals(18, (table.findPropertyByDeclaredName("b") as IntValue).value, "twice(Int), the overload the property's type picks")
        assertEquals(2.0, (table.findPropertyByDeclaredName("c") as DoubleValue).value)
    }
}
