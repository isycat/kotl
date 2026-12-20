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
    @Suppress("UNCHECKED_CAST")
    private fun iterableOf(receiver: RuntimeValue?): Iterable<*> =
        (receiver as KotlinValueHolder<*>).value as Iterable<*>

    private fun numberOf(item: Any?): Number =
        (item as? NumberValue<*>)?.value ?: item as Number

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
                        val items = iterableOf(receiver)
                        when (type) {
                            "Int" -> {
                                var acc = 0
                                for (item in items) {
                                    interpreter.chargeHostWork(1L)
                                    acc += numberOf(item).toInt()
                                }
                                IntValue(acc, interpreter.symbolTable())
                            }
                            "Long" -> {
                                var acc = 0L
                                for (item in items) {
                                    interpreter.chargeHostWork(1L)
                                    acc += numberOf(item).toLong()
                                }
                                LongValue(acc, interpreter.symbolTable())
                            }
                            else -> {
                                var acc = 0.0
                                for (item in items) {
                                    interpreter.chargeHostWork(1L)
                                    acc += numberOf(item).toDouble()
                                }
                                DoubleValue(acc, interpreter.symbolTable())
                            }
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
                        var sum = 0.0
                        var count = 0
                        for (item in iterableOf(receiver)) {
                            interpreter.chargeHostWork(1L)
                            sum += numberOf(item).toDouble()
                            count++
                        }
                        DoubleValue(if (count == 0) Double.NaN else sum / count, interpreter.symbolTable())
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
                interpreter.chargeAllocation(list.size.toLong(), 16L, 48L)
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
                interpreter.chargeAllocation(set.size.toLong(), 16L, 48L)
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
                interpreter.chargeAllocation(map.size.toLong(), 32L, 64L)
                MapValue(map.toMap(), typeArgs["K"]!!, typeArgs["V"]!!, interpreter.symbolTable())
            },
        ),
    )
}
