package com.isycat.kotl.extension

fun <T> MutableList<T>.removeAfterIndex(afterIndex: Int) {
    while (lastIndex > afterIndex) {
        removeLast()
    }
}
