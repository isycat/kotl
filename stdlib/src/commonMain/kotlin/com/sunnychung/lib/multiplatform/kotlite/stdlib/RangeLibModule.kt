package com.sunnychung.lib.multiplatform.kotlite.stdlib

import com.sunnychung.lib.multiplatform.kotlite.model.BooleanValue
import com.sunnychung.lib.multiplatform.kotlite.model.ComparableRuntimeValue
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionParameter
import com.sunnychung.lib.multiplatform.kotlite.model.DelegatedValue
import com.sunnychung.lib.multiplatform.kotlite.model.ExtensionProperty
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionModifier
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.KotlinValueHolder
import com.sunnychung.lib.multiplatform.kotlite.model.LongValue
import com.sunnychung.lib.multiplatform.kotlite.model.ProvidedClassDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.RuntimeValue
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.TypeParameter
import com.sunnychung.lib.multiplatform.kotlite.stdlib.range.ClosedRangeClass
import com.sunnychung.lib.multiplatform.kotlite.stdlib.range.IntProgressionClass
import com.sunnychung.lib.multiplatform.kotlite.stdlib.range.IntRangeClass
import com.sunnychung.lib.multiplatform.kotlite.stdlib.range.IntRangeValue
import com.sunnychung.lib.multiplatform.kotlite.stdlib.range.LongProgressionClass
import com.sunnychung.lib.multiplatform.kotlite.stdlib.range.LongRangeClass
import com.sunnychung.lib.multiplatform.kotlite.stdlib.range.OpenEndRangeClass

class RangeLibModule : AbstractRangeLibModule() {
    private val rangePos = SourcePosition("Range", 1, 1)

    @Suppress("UNCHECKED_CAST")
    private fun extractClosedRangeStart(raw: Any, st: com.sunnychung.lib.multiplatform.kotlite.model.SymbolTable): RuntimeValue = when (raw) {
        is IntRange -> IntValue(raw.start, st)
        is LongRange -> LongValue(raw.start, st)
        else -> (raw as ClosedRange<ComparableRuntimeValue<Comparable<Any>, Any>>).start
    }

    @Suppress("UNCHECKED_CAST")
    private fun extractClosedRangeEndInclusive(raw: Any, st: com.sunnychung.lib.multiplatform.kotlite.model.SymbolTable): RuntimeValue = when (raw) {
        is IntRange -> IntValue(raw.endInclusive, st)
        is LongRange -> LongValue(raw.endInclusive, st)
        else -> (raw as ClosedRange<ComparableRuntimeValue<Comparable<Any>, Any>>).endInclusive
    }

    @Suppress("UNCHECKED_CAST")
    private fun extractOpenEndRangeStart(raw: Any, st: com.sunnychung.lib.multiplatform.kotlite.model.SymbolTable): RuntimeValue = when (raw) {
        is IntRange -> IntValue(raw.start, st)
        is LongRange -> LongValue(raw.start, st)
        else -> (raw as OpenEndRange<ComparableRuntimeValue<Comparable<Any>, Any>>).start
    }

    @Suppress("UNCHECKED_CAST")
    private fun extractOpenEndRangeEndExclusive(raw: Any, st: com.sunnychung.lib.multiplatform.kotlite.model.SymbolTable): RuntimeValue = when (raw) {
        is IntRange -> IntValue((raw as OpenEndRange<Int>).endExclusive, st)
        is LongRange -> LongValue((raw as OpenEndRange<Long>).endExclusive, st)
        else -> (raw as OpenEndRange<ComparableRuntimeValue<Comparable<Any>, Any>>).endExclusive
    }

    @Suppress("UNCHECKED_CAST")
    private fun rangeContains(raw: Any, arg: RuntimeValue, isClosed: Boolean): Boolean = when (raw) {
        is IntRange -> (arg as IntValue).value in raw
        is LongRange -> (arg as LongValue).value in raw
        else -> if (isClosed) {
            (raw as ClosedRange<ComparableRuntimeValue<Comparable<Any>, Any>>).contains(arg as ComparableRuntimeValue<Comparable<Any>, Any>)
        } else {
            (raw as OpenEndRange<ComparableRuntimeValue<Comparable<Any>, Any>>).contains(arg as ComparableRuntimeValue<Comparable<Any>, Any>)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun rangeIsEmpty(raw: Any, isClosed: Boolean): Boolean = when (raw) {
        is IntRange -> raw.isEmpty()
        is LongRange -> raw.isEmpty()
        else -> if (isClosed) {
            (raw as ClosedRange<ComparableRuntimeValue<Comparable<Any>, Any>>).isEmpty()
        } else {
            (raw as OpenEndRange<ComparableRuntimeValue<Comparable<Any>, Any>>).isEmpty()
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
            getter = { interpreter, receiver, _ ->
                extractClosedRangeStart((receiver as KotlinValueHolder<*>).value!!, interpreter.symbolTable())
            },
        ),
        ExtensionProperty(
            declaredName = "endInclusive",
            typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = "Comparable<T>")),
            receiver = "ClosedRange<T>",
            type = "T",
            getter = { interpreter, receiver, _ ->
                extractClosedRangeEndInclusive((receiver as KotlinValueHolder<*>).value!!, interpreter.symbolTable())
            },
        ),
        ExtensionProperty(
            declaredName = "start",
            typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = "Comparable<T>")),
            receiver = "OpenEndRange<T>",
            type = "T",
            getter = { interpreter, receiver, _ ->
                extractOpenEndRangeStart((receiver as KotlinValueHolder<*>).value!!, interpreter.symbolTable())
            },
        ),
        ExtensionProperty(
            declaredName = "endExclusive",
            typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = "Comparable<T>")),
            receiver = "OpenEndRange<T>",
            type = "T",
            getter = { interpreter, receiver, _ ->
                extractOpenEndRangeEndExclusive((receiver as KotlinValueHolder<*>).value!!, interpreter.symbolTable())
            },
        ),
        ExtensionProperty(
            declaredName = "indices",
            typeParameters = listOf(TypeParameter("T", null)),
            receiver = "List<T>",
            type = "IntRange",
            getter = { interpreter, receiver, _ ->
                @Suppress("UNCHECKED_CAST")
                IntRangeValue((receiver as DelegatedValue<List<RuntimeValue>>).value.indices, interpreter.symbolTable())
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
            executable = { interpreter, receiver, args, _ ->
                BooleanValue(rangeContains((receiver as KotlinValueHolder<*>).value!!, args[0], isClosed = true), interpreter.symbolTable())
            },
            position = rangePos,
        ),
        CustomFunctionDefinition(
            receiverType = "ClosedRange<T>",
            functionName = "isEmpty",
            returnType = "Boolean",
            parameterTypes = emptyList(),
            typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = "Comparable<T>")),
            executable = { interpreter, receiver, _, _ ->
                BooleanValue(rangeIsEmpty((receiver as KotlinValueHolder<*>).value!!, isClosed = true), interpreter.symbolTable())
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
            executable = { interpreter, receiver, args, _ ->
                BooleanValue(rangeContains((receiver as KotlinValueHolder<*>).value!!, args[0], isClosed = false), interpreter.symbolTable())
            },
            position = rangePos,
        ),
        CustomFunctionDefinition(
            receiverType = "OpenEndRange<T>",
            functionName = "isEmpty",
            returnType = "Boolean",
            parameterTypes = emptyList(),
            typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = "Comparable<T>")),
            executable = { interpreter, receiver, _, _ ->
                BooleanValue(rangeIsEmpty((receiver as KotlinValueHolder<*>).value!!, isClosed = false), interpreter.symbolTable())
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
