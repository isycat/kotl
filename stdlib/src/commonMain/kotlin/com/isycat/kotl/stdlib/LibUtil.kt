package com.isycat.kotl.stdlib

data class BasicMapEntry<K, V>(override val key: K, override val value: V) : Map.Entry<K, V>
