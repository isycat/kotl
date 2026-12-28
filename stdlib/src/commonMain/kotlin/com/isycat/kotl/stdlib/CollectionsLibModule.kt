package com.isycat.kotl.stdlib

import com.isycat.kotl.model.CollectionInterface
import com.isycat.kotl.model.CustomFunctionDefinition
import com.isycat.kotl.model.CustomFunctionParameter
import com.isycat.kotl.model.KotlinValueHolder
import com.isycat.kotl.model.LambdaValue
import com.isycat.kotl.model.ProvidedClassDefinition
import com.isycat.kotl.model.SourcePosition
import com.isycat.kotl.model.TypeParameter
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

class CollectionsLibModule : AbstractCollectionsLibModule() {
    /**
     * Metered `C.onEach` supporting both `Iterable<T>` (List/Set/etc.) and
     * `PrimitiveIterable<T>` (`IntRange`, `LongRange`, progressions).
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
        executable = { interpreter, receiver, args, _ ->
            val action = args[0] as LambdaValue
            val raw = (receiver as KotlinValueHolder<*>).value as Iterable<*>
            for (item in raw) {
                interpreter.chargeHostWork(1L)
                action.execute(arrayOf(item))
            }
            receiver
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
