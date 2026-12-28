package com.isycat.kotl.stdlib.byte

import com.isycat.kotl.model.ByteValue
import com.isycat.kotl.model.RuntimeValue
import com.isycat.kotl.model.SymbolTable

class ByteValueIterator(
    private val iterator: Iterator<Byte>,
    private val symbolTable: SymbolTable,
) : Iterator<RuntimeValue> {
    override fun hasNext(): Boolean = iterator.hasNext()
    override fun next(): ByteValue = ByteValue(iterator.next(), symbolTable)
}

internal fun Iterator<Byte>.wrap(symbolTable: SymbolTable) =
    ByteValueIterator(this, symbolTable)
