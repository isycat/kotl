package com.isycat.kotl.extension

val Any.fullClassName: String
    get() = this::class.qualifiedName ?: this::class.simpleName ?: "<anonymous>"
