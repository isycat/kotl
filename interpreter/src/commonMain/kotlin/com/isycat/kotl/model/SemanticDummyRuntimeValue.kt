package com.isycat.kotl.model

class SemanticDummyRuntimeValue(private val dataType: DataType) : RuntimeValue {
    override fun type(): DataType = dataType

    override fun convertToString() = "$dataType()"
}
