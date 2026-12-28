package com.isycat.kotl.extension

import com.isycat.kotl.error.DuplicateKeyException

infix fun <K, V> Map<K, V>.merge(another: Map<K, V>): Map<K, V> {
    val result = mutableMapOf<K, V>()
    this.toMap(result)
    another.forEach {
        if (result.containsKey(it.key)) {
            throw DuplicateKeyException("Duplicate key while merging maps")
        }
        result[it.key] = it.value
    }
    return result
}

infix fun <K, V> Map<K, V>.mergeIfNotExists(another: Map<K, V>): Map<K, V> {
    val result = mutableMapOf<K, V>()
    this.toMap(result)
    another.forEach {
        if (!result.containsKey(it.key)) {
            result[it.key] = it.value
        }
    }
    return result
}
