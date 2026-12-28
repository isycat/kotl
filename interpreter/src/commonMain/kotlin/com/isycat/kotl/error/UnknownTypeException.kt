package com.isycat.kotl.error

/** A type written by a name that no class or type alias here has: [typeName]. */
class UnknownTypeException(val typeName: String) : RuntimeException("`$typeName` is not a type")
