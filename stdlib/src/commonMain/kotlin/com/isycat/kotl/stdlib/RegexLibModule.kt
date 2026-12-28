package com.isycat.kotl.stdlib

import com.isycat.kotl.model.ProvidedClassDefinition
import com.isycat.kotl.stdlib.regex.RegexClass

class RegexLibModule : AbstractRegexLibModule() {
    override val classes: List<ProvidedClassDefinition> = listOf(RegexClass.clazz)
}
