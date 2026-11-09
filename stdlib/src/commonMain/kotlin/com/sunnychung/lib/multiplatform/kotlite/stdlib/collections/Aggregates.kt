package com.sunnychung.lib.multiplatform.kotlite.stdlib.collections

import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionParameter
import com.sunnychung.lib.multiplatform.kotlite.model.DoubleValue
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.KotlinValueHolder
import com.sunnychung.lib.multiplatform.kotlite.model.LambdaValue
import com.sunnychung.lib.multiplatform.kotlite.model.ListValue
import com.sunnychung.lib.multiplatform.kotlite.model.LongValue
import com.sunnychung.lib.multiplatform.kotlite.model.NumberValue
import com.sunnychung.lib.multiplatform.kotlite.model.RuntimeValue
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.TypeParameter

private val POSITION = SourcePosition("Collections", 1, 1)

/**
 * `sum()` and `average()` of a list, set or range of numbers, overloaded on the element type as Kotlin's are: an `Int`
 * sum is an `Int` (and wraps as Kotlin's does), an average is a `Double`, `NaN` when there is nothing to average.
 */
object NumberAggregates {
    private fun numbers(receiver: RuntimeValue?): List<Number> =
        (receiver as KotlinValueHolder<*>).value.let { it as Iterable<*> }.map { (it as? NumberValue<*>)?.value ?: it as Number }

    val functions: List<CustomFunctionDefinition> = listOf("Iterable", "PrimitiveIterable").flatMap { iterable ->
        listOf("Int", "Long", "Double").flatMap { type ->
            listOf(
                CustomFunctionDefinition(
                    position = POSITION,
                    receiverType = "$iterable<$type>",
                    functionName = "sum",
                    returnType = type,
                    parameterTypes = emptyList(),
                    executable = { interpreter, receiver, _, _ ->
                        val numbers = numbers(receiver)
                        when (type) {
                            "Int" -> IntValue(numbers.sumOf { it.toInt() }, interpreter.symbolTable())
                            "Long" -> LongValue(numbers.sumOf { it.toLong() }, interpreter.symbolTable())
                            else -> DoubleValue(numbers.sumOf { it.toDouble() }, interpreter.symbolTable())
                        }
                    },
                ),
                CustomFunctionDefinition(
                    position = POSITION,
                    receiverType = "$iterable<$type>",
                    functionName = "average",
                    returnType = "Double",
                    parameterTypes = emptyList(),
                    executable = { interpreter, receiver, _, _ ->
                        DoubleValue(numbers(receiver).map { it.toDouble() }.average(), interpreter.symbolTable())
                    },
                ),
            )
        }
    }
}

/**
 * `buildList`, `buildSet` and `buildMap`: a mutable collection the builder fills as its receiver, read-only after.
 * The element types are written, `buildList<Int> { add(1) }`, as Kotlin's builder inference is not supported yet.
 */
object Builders {
    val functions: List<CustomFunctionDefinition> = listOf(
        CustomFunctionDefinition(
            position = POSITION,
            receiverType = null,
            functionName = "buildList",
            returnType = "List<E>",
            typeParameters = listOf(TypeParameter("E", null)),
            parameterTypes = listOf(CustomFunctionParameter("builderAction", "MutableList<E>.() -> Unit")),
            executable = { interpreter, _, args, typeArgs ->
                val list = ArrayList<RuntimeValue>()
                (args[0] as LambdaValue).execute(arrayOf(), MutableListValue(list, typeArgs["E"]!!, interpreter.symbolTable()))
                ListValue(list.toList(), typeArgs["E"]!!, interpreter.symbolTable())
            },
        ),
        CustomFunctionDefinition(
            position = POSITION,
            receiverType = null,
            functionName = "buildSet",
            returnType = "Set<E>",
            typeParameters = listOf(TypeParameter("E", null)),
            parameterTypes = listOf(CustomFunctionParameter("builderAction", "MutableSet<E>.() -> Unit")),
            executable = { interpreter, _, args, typeArgs ->
                val set = LinkedHashSet<RuntimeValue>()
                (args[0] as LambdaValue).execute(arrayOf(), MutableSetValue(set, typeArgs["E"]!!, interpreter.symbolTable()))
                SetValue(set.toSet(), typeArgs["E"]!!, interpreter.symbolTable())
            },
        ),
        CustomFunctionDefinition(
            position = POSITION,
            receiverType = null,
            functionName = "buildMap",
            returnType = "Map<K, V>",
            typeParameters = listOf(TypeParameter("K", null), TypeParameter("V", null)),
            parameterTypes = listOf(CustomFunctionParameter("builderAction", "MutableMap<K, V>.() -> Unit")),
            executable = { interpreter, _, args, typeArgs ->
                val map = LinkedHashMap<RuntimeValue, RuntimeValue>()
                (args[0] as LambdaValue).execute(arrayOf(), MutableMapValue(map, typeArgs["K"]!!, typeArgs["V"]!!, interpreter.symbolTable()))
                MapValue(map.toMap(), typeArgs["K"]!!, typeArgs["V"]!!, interpreter.symbolTable())
            },
        ),
    )
}
