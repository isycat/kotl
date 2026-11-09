package com.sunnychung.lib.multiplatform.kotlite.stdlib

import com.sunnychung.lib.multiplatform.kotlite.model.DelegatedValue
import com.sunnychung.lib.multiplatform.kotlite.model.ExtensionProperty
import com.sunnychung.lib.multiplatform.kotlite.model.ProvidedClassDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.RuntimeValue
import com.sunnychung.lib.multiplatform.kotlite.model.TypeParameter
import com.sunnychung.lib.multiplatform.kotlite.stdlib.range.ClosedRangeClass
import com.sunnychung.lib.multiplatform.kotlite.stdlib.range.IntProgressionClass
import com.sunnychung.lib.multiplatform.kotlite.stdlib.range.IntRangeClass
import com.sunnychung.lib.multiplatform.kotlite.stdlib.range.IntRangeValue
import com.sunnychung.lib.multiplatform.kotlite.stdlib.range.LongProgressionClass
import com.sunnychung.lib.multiplatform.kotlite.stdlib.range.LongRangeClass
import com.sunnychung.lib.multiplatform.kotlite.stdlib.range.OpenEndRangeClass

class RangeLibModule : AbstractRangeLibModule() {
    /** `list.indices`: the range of a list's indices, `for (i in xs.indices)`. */
    override val properties: List<ExtensionProperty> = super.properties + ExtensionProperty(
        declaredName = "indices",
        typeParameters = listOf(TypeParameter("T", null)),
        receiver = "List<T>",
        type = "IntRange",
        getter = { interpreter, receiver, _ ->
            @Suppress("UNCHECKED_CAST")
            IntRangeValue((receiver as DelegatedValue<List<RuntimeValue>>).value.indices, interpreter.symbolTable())
        },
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
