package com.sunnychung.lib.multiplatform.kotlite.extension

val Any.fullClassName: String
    get() = this::class.qualifiedName ?: this::class.simpleName ?: "<anonymous>"
