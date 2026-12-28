package com.isycat.kotl.stdlib.collections

import com.isycat.kotl.model.DataType
import com.isycat.kotl.model.DelegatedValue
import com.isycat.kotl.model.SymbolTable

class MapEntryIterator<K, V>(
    private val iterator: Iterator<Map.Entry<K, V>>,
    private val keyType: DataType,
    private val valueType: DataType,
    private val symbolTable: SymbolTable,
) : Iterator<DelegatedValue<Map.Entry<Any?, Any?>>> {
    override fun hasNext(): Boolean = iterator.hasNext()
    override fun next(): DelegatedValue<Map.Entry<Any?, Any?>> = MapEntryValue(iterator.next(), keyType, valueType, symbolTable)
}

internal fun <K, V> Iterator<Map.Entry<K, V>>.wrap(keyType: DataType, valueType: DataType, symbolTable: SymbolTable) =
    MapEntryIterator(this, keyType, valueType, symbolTable)

