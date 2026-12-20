package com.sunnychung.lib.multiplatform.kotlite.stdlib

import com.sunnychung.lib.multiplatform.kotlite.model.AnyType
import com.sunnychung.lib.multiplatform.kotlite.model.BooleanValue
import com.sunnychung.lib.multiplatform.kotlite.model.ByteValue
import com.sunnychung.lib.multiplatform.kotlite.model.CharValue
import com.sunnychung.lib.multiplatform.kotlite.model.CollectionInterface
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionParameter
import com.sunnychung.lib.multiplatform.kotlite.model.DoubleValue
import com.sunnychung.lib.multiplatform.kotlite.model.FloatValue
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.KotlinValueHolder
import com.sunnychung.lib.multiplatform.kotlite.model.LambdaValue
import com.sunnychung.lib.multiplatform.kotlite.model.LongValue
import com.sunnychung.lib.multiplatform.kotlite.model.NullValue
import com.sunnychung.lib.multiplatform.kotlite.model.ProvidedClassDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.RuntimeValue
import com.sunnychung.lib.multiplatform.kotlite.model.ShortValue
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import com.sunnychung.lib.multiplatform.kotlite.model.TypeParameter
import com.sunnychung.lib.multiplatform.kotlite.model.UByteValue
import com.sunnychung.lib.multiplatform.kotlite.model.UIntValue
import com.sunnychung.lib.multiplatform.kotlite.model.ULongValue
import com.sunnychung.lib.multiplatform.kotlite.model.UShortValue
import com.sunnychung.lib.multiplatform.kotlite.stdlib.collections.Builders
import com.sunnychung.lib.multiplatform.kotlite.stdlib.collections.ComparatorClass
import com.sunnychung.lib.multiplatform.kotlite.stdlib.collections.MapClass
import com.sunnychung.lib.multiplatform.kotlite.stdlib.collections.MapEntryClass
import com.sunnychung.lib.multiplatform.kotlite.stdlib.collections.MutableListClass
import com.sunnychung.lib.multiplatform.kotlite.stdlib.collections.MutableMapClass
import com.sunnychung.lib.multiplatform.kotlite.stdlib.collections.MutableSetClass
import com.sunnychung.lib.multiplatform.kotlite.stdlib.collections.NumberAggregates
import com.sunnychung.lib.multiplatform.kotlite.stdlib.collections.SequenceClass
import com.sunnychung.lib.multiplatform.kotlite.stdlib.collections.SetClass
import com.sunnychung.lib.multiplatform.kotlite.util.wrapPrimitiveValueAsRuntimeValue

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
