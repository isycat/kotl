package com.isycat.kotl.stdlib

import com.isycat.kotl.model.CustomFunctionDefinition
import com.isycat.kotl.model.CustomFunctionParameter
import com.isycat.kotl.model.DelegatedValue
import com.isycat.kotl.model.ExtensionProperty
import com.isycat.kotl.model.FunctionModifier
import com.isycat.kotl.model.KotlinValueHolder
import com.isycat.kotl.model.ProvidedClassDefinition
import com.isycat.kotl.model.SourcePosition
import com.isycat.kotl.model.TypeParameter
import com.isycat.kotl.stdlib.range.ClosedRangeClass
import com.isycat.kotl.stdlib.range.IntProgressionClass
import com.isycat.kotl.stdlib.range.IntRangeClass
import com.isycat.kotl.stdlib.range.IntRangeValue
import com.isycat.kotl.stdlib.range.LongProgressionClass
import com.isycat.kotl.stdlib.range.LongRangeClass
import com.isycat.kotl.stdlib.range.OpenEndRangeClass

class RangeLibModule : AbstractRangeLibModule() {
    private val rangePos = SourcePosition("Range", 1, 1)

    @Suppress("UNCHECKED_CAST")
    private fun extractClosedRangeStart(raw: Any): Any = when (raw) {
        is IntRange -> raw.start
        is LongRange -> raw.start
        else -> (raw as ClosedRange<Comparable<Any>>).start
    }

    @Suppress("UNCHECKED_CAST")
    private fun extractClosedRangeEndInclusive(raw: Any): Any = when (raw) {
        is IntRange -> raw.endInclusive
        is LongRange -> raw.endInclusive
        else -> (raw as ClosedRange<Comparable<Any>>).endInclusive
    }

    @Suppress("UNCHECKED_CAST")
    private fun extractOpenEndRangeStart(raw: Any): Any = when (raw) {
        is IntRange -> raw.start
        is LongRange -> raw.start
        else -> (raw as OpenEndRange<Comparable<Any>>).start
    }

    @Suppress("UNCHECKED_CAST")
    private fun extractOpenEndRangeEndExclusive(raw: Any): Any = when (raw) {
        is IntRange -> (raw as OpenEndRange<Int>).endExclusive
        is LongRange -> (raw as OpenEndRange<Long>).endExclusive
        else -> (raw as OpenEndRange<Comparable<Any>>).endExclusive
    }

    @Suppress("UNCHECKED_CAST")
    private fun rangeContains(raw: Any, arg: Any?, isClosed: Boolean): Boolean = when (raw) {
        is IntRange -> (arg as Int) in raw
        is LongRange -> (arg as Long) in raw
        else -> if (isClosed) {
            (raw as ClosedRange<Comparable<Any>>).contains(arg as Comparable<Any>)
        } else {
            (raw as OpenEndRange<Comparable<Any>>).contains(arg as Comparable<Any>)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun rangeIsEmpty(raw: Any, isClosed: Boolean): Boolean = when (raw) {
        is IntRange -> raw.isEmpty()
        is LongRange -> raw.isEmpty()
        else -> if (isClosed) {
            (raw as ClosedRange<Comparable<Any>>).isEmpty()
        } else {
            (raw as OpenEndRange<Comparable<Any>>).isEmpty()
        }
    }

    /** `ClosedRange`/`OpenEndRange` properties supporting both generic comparable ranges and primitive `IntRange`/`LongRange`, plus `list.indices`. */
    override val properties: List<ExtensionProperty> = super.properties.filterNot {
        it.receiver == "ClosedRange<T>" || it.receiver == "OpenEndRange<T>"
    } + listOf(
        ExtensionProperty(
            declaredName = "start",
            typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = "Comparable<T>")),
            receiver = "ClosedRange<T>",
            type = "T",
            getter = { _, receiver, _ ->
                extractClosedRangeStart((receiver as KotlinValueHolder<*>).value!!)
            },
        ),
        ExtensionProperty(
            declaredName = "endInclusive",
            typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = "Comparable<T>")),
            receiver = "ClosedRange<T>",
            type = "T",
            getter = { _, receiver, _ ->
                extractClosedRangeEndInclusive((receiver as KotlinValueHolder<*>).value!!)
            },
        ),
        ExtensionProperty(
            declaredName = "start",
            typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = "Comparable<T>")),
            receiver = "OpenEndRange<T>",
            type = "T",
            getter = { _, receiver, _ ->
                extractOpenEndRangeStart((receiver as KotlinValueHolder<*>).value!!)
            },
        ),
        ExtensionProperty(
            declaredName = "endExclusive",
            typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = "Comparable<T>")),
            receiver = "OpenEndRange<T>",
            type = "T",
            getter = { _, receiver, _ ->
                extractOpenEndRangeEndExclusive((receiver as KotlinValueHolder<*>).value!!)
            },
        ),
        ExtensionProperty(
            declaredName = "indices",
            typeParameters = listOf(TypeParameter("T", null)),
            receiver = "List<T>",
            type = "IntRange",
            getter = { interpreter, receiver, _ ->
                @Suppress("UNCHECKED_CAST")
                IntRangeValue((receiver as DelegatedValue<List<Any?>>).value.indices, interpreter.symbolTable())
            },
        ),
    )

    override val functions: List<CustomFunctionDefinition> = super.functions.filterNot {
        (it.receiverType == "ClosedRange<T>" || it.receiverType == "OpenEndRange<T>") &&
            (it.functionName == "contains" || it.functionName == "isEmpty")
    } + listOf(
        CustomFunctionDefinition(
            receiverType = "ClosedRange<T>",
            functionName = "contains",
            returnType = "Boolean",
            parameterTypes = listOf(CustomFunctionParameter(name = "value", type = "T")),
            typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = "Comparable<T>")),
            modifiers = setOf(FunctionModifier.operator),
            executable = { _, receiver, args, _ ->
                rangeContains((receiver as KotlinValueHolder<*>).value!!, args[0], isClosed = true)
            },
            position = rangePos,
        ),
        CustomFunctionDefinition(
            receiverType = "ClosedRange<T>",
            functionName = "isEmpty",
            returnType = "Boolean",
            parameterTypes = emptyList(),
            typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = "Comparable<T>")),
            executable = { _, receiver, _, _ ->
                rangeIsEmpty((receiver as KotlinValueHolder<*>).value!!, isClosed = true)
            },
            position = rangePos,
        ),
        CustomFunctionDefinition(
            receiverType = "OpenEndRange<T>",
            functionName = "contains",
            returnType = "Boolean",
            parameterTypes = listOf(CustomFunctionParameter(name = "value", type = "T")),
            typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = "Comparable<T>")),
            modifiers = setOf(FunctionModifier.operator),
            executable = { _, receiver, args, _ ->
                rangeContains((receiver as KotlinValueHolder<*>).value!!, args[0], isClosed = false)
            },
            position = rangePos,
        ),
        CustomFunctionDefinition(
            receiverType = "OpenEndRange<T>",
            functionName = "isEmpty",
            returnType = "Boolean",
            parameterTypes = emptyList(),
            typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = "Comparable<T>")),
            executable = { _, receiver, _, _ ->
                rangeIsEmpty((receiver as KotlinValueHolder<*>).value!!, isClosed = false)
            },
            position = rangePos,
        ),
    )

    override val classes: List<ProvidedClassDefinition> = super.classes +
        listOf(
            ClosedRangeClass.clazz,
            OpenEndRangeClass.clazz,
            IntProgressionClass.clazz,
            IntRangeClass.clazz,
            LongProgressionClass.clazz,
            LongRangeClass.clazz,
        )
}
