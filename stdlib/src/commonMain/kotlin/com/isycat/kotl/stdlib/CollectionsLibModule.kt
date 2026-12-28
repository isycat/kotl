package com.isycat.kotl.stdlib

import com.isycat.kotl.model.AnyType
import com.isycat.kotl.model.BooleanValue
import com.isycat.kotl.model.ByteValue
import com.isycat.kotl.model.CharValue
import com.isycat.kotl.model.CollectionInterface
import com.isycat.kotl.model.CustomFunctionDefinition
import com.isycat.kotl.model.CustomFunctionParameter
import com.isycat.kotl.model.DoubleValue
import com.isycat.kotl.model.FloatValue
import com.isycat.kotl.model.IntValue
import com.isycat.kotl.model.KotlinValueHolder
import com.isycat.kotl.model.LambdaValue
import com.isycat.kotl.model.LongValue
import com.isycat.kotl.model.NullValue
import com.isycat.kotl.model.ProvidedClassDefinition
import com.isycat.kotl.model.RuntimeValue
import com.isycat.kotl.model.ShortValue
import com.isycat.kotl.model.SourcePosition
import com.isycat.kotl.model.StringValue
import com.isycat.kotl.model.TypeParameter
import com.isycat.kotl.model.UByteValue
import com.isycat.kotl.model.UIntValue
import com.isycat.kotl.model.ULongValue
import com.isycat.kotl.model.UShortValue
import com.isycat.kotl.stdlib.collections.Builders
import com.isycat.kotl.stdlib.collections.ComparatorClass
import com.isycat.kotl.stdlib.collections.MapClass
import com.isycat.kotl.stdlib.collections.MapEntryClass
import com.isycat.kotl.stdlib.collections.MutableListClass
import com.isycat.kotl.stdlib.collections.MutableMapClass
import com.isycat.kotl.stdlib.collections.MutableSetClass
import com.isycat.kotl.stdlib.collections.NumberAggregates
import com.isycat.kotl.stdlib.collections.SequenceClass
import com.isycat.kotl.stdlib.collections.SetClass
import com.isycat.kotl.util.wrapPrimitiveValueAsRuntimeValue

class CollectionsLibModule : AbstractCollectionsLibModule() {
    /**
     * Metered `C.onEach` supporting both `Iterable<RuntimeValue>` (List/Set/etc.) and
     * `PrimitiveIterable<T>` (`IntRange`, `LongRange`, progressions) without re-wrapping or crashing.
     */
    private val safeOnEach = CustomFunctionDefinition(
        receiverType = "C",
        functionName = "onEach",
        returnType = "C",
        parameterTypes = listOf(CustomFunctionParameter(name = "action", type = "(T) -> Unit")),
        typeParameters = listOf(
            TypeParameter(name = "T", typeUpperBound = null),
            TypeParameter(name = "C", typeUpperBound = "Iterable<T>"),
        ),
        executable = { interpreter, receiver, args, typeArgs ->
            val action = args[0] as LambdaValue
            val st = interpreter.symbolTable()
            val raw = (receiver as KotlinValueHolder<*>).value as Iterable<*>
            val elemType = typeArgs["T"] ?: AnyType(isNullable = true)
            for (item in raw) {
                interpreter.chargeHostWork(1L)
                val runtimeItem = when (item) {
                    null -> NullValue
                    is RuntimeValue -> item
                    is Int -> IntValue(item, st)
                    is Long -> LongValue(item, st)
                    is Byte -> ByteValue(item, st)
                    is Short -> ShortValue(item, st)
                    is Float -> FloatValue(item, st)
                    is Double -> DoubleValue(item, st)
                    is Char -> CharValue(item, st)
                    is Boolean -> BooleanValue(item, st)
                    is String -> StringValue(item, st)
                    is UByte -> UByteValue(item, st)
                    is UShort -> UShortValue(item, st)
                    is UInt -> UIntValue(item, st)
                    is ULong -> ULongValue(item, st)
                    else -> wrapPrimitiveValueAsRuntimeValue(item, elemType, st)
                }
                action.execute(arrayOf(runtimeItem))
            }
            receiver!!
        },
        position = SourcePosition("Collections", 1, 1),
    )

    override val functions: List<CustomFunctionDefinition> =
        super.functions.filterNot { it.receiverType == "C" && it.functionName == "onEach" } +
            safeOnEach +
            MapEntryClass.components + ComparatorClass.functions + NumberAggregates.functions + Builders.functions +
            SequenceClass.functions

    override val classes: List<ProvidedClassDefinition> = listOf(
        // they are now part of the interpreter core
//        IterableInterface.clazz,
//        CollectionInterface.collectionClazz,
//        ListValue.clazz,

        CollectionInterface.mutableCollectionClazz,
        MutableListClass.clazz,
        MapClass.clazz,
        MutableMapClass.clazz,
        MapEntryClass.clazz,
        SetClass.clazz,
        MutableSetClass.clazz,
        ComparatorClass.clazz,
        SequenceClass.clazz,
    )
}
