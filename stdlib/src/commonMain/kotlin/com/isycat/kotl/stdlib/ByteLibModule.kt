package com.isycat.kotl.stdlib

import com.isycat.kotl.model.ProvidedClassDefinition
import com.isycat.kotl.stdlib.byte.ByteArrayClass

class ByteLibModule : AbstractByteLibModule() {
    override val classes: List<ProvidedClassDefinition> = listOf(
        ByteArrayClass.clazz,
    )
}
