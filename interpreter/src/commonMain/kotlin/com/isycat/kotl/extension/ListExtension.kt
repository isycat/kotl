package com.isycat.kotl.extension

fun <T> List<T>.emptyToNull() = ifEmpty { null }
