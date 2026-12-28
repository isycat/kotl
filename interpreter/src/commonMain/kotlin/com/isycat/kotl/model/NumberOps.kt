package com.isycat.kotl.model

import com.isycat.kotl.extension.fullClassName

/**
 * Private internal provenance carrier for numeric literals (`literal != null`) and host-tagged exact
 * definitions (`definition != null`, e.g. CAD symbolic values).
 *
 * Computed values are ALWAYS plain Kotlin primitives (`Int`, `Long`, `Double`, etc.), and every value
 * crossing out of the interpreter (`eval()`, `property()`, host callback arguments, collections, maps,
 * arrays) is unwrapped via [unwrapAnnotated] so callers never see a custom wrapper type.
 */
internal class AnnotatedNumber(
    val value: Any,
    val literal: SourcePosition? = null,
    val definition: Any? = null,
)

/** Sentinel distinguishing an uninitialized variable/property slot from a Kotlin `null` value. */
internal object UninitializedValue

internal inline fun unwrapAnnotated(value: Any?): Any? =
    if (value is AnnotatedNumber) value.value else value

internal inline fun literalOf(value: Any?): SourcePosition? =
    if (value is AnnotatedNumber) value.literal else null

internal inline fun definitionOf(value: Any?): Any? =
    if (value is AnnotatedNumber) value.definition else null

internal inline fun isUnsignedNumber(value: Any?): Boolean =
    value is UInt || value is ULong || value is UShort || value is UByte

internal fun unsignedToUInt(value: Any): UInt = when (value) {
    is UInt -> value
    is UByte -> value.toUInt()
    is UShort -> value.toUInt()
    is ULong -> value.toUInt()
    else -> throw RuntimeException("Not an unsigned integer: ${value::class.fullClassName}")
}

internal fun unsignedToULong(value: Any): ULong = when (value) {
    is ULong -> value
    is UInt -> value.toULong()
    is UByte -> value.toULong()
    is UShort -> value.toULong()
    else -> throw RuntimeException("Not an unsigned integer: ${value::class.fullClassName}")
}

fun runtimeTypeOf(value: Any?, rootSymbolTable: SymbolTable): DataType {
    val root = rootSymbolTable.rootScope
    return when (val v = unwrapAnnotated(value)) {
        null -> NULLABLE_NOTHING_TYPE
        is Unit -> UNIT_TYPE
        is Int -> root.IntType
        is Long -> root.LongType
        is Double -> root.DoubleType
        is Float -> root.FloatType
        is Boolean -> root.BooleanType
        is String -> root.StringType
        is Char -> root.CharType
        is Byte -> root.ByteType
        is Short -> root.ShortType
        is UByte -> root.UByteType
        is UShort -> root.UShortType
        is UInt -> root.UIntType
        is ULong -> root.ULongType
        is RuntimeValue -> v.type()
        else -> throw RuntimeException("Unsupported runtime value of type ${v::class.fullClassName}")
    }
}

internal fun describeValueType(value: Any?): String = when (val v = unwrapAnnotated(value)) {
    null -> "Nothing?"
    is Unit -> "Unit"
    is Int -> "Int"
    is Long -> "Long"
    is Double -> "Double"
    is Float -> "Float"
    is Boolean -> "Boolean"
    is String -> "String"
    is Char -> "Char"
    is Byte -> "Byte"
    is Short -> "Short"
    is UByte -> "UByte"
    is UShort -> "UShort"
    is UInt -> "UInt"
    is ULong -> "ULong"
    is RuntimeValue -> v.type().descriptiveName
    else -> v::class.fullClassName
}

fun kotlToString(value: Any?, isCallCustomFunction: Boolean = true): String = when (val v = unwrapAnnotated(value)) {
    null -> "null"
    is Unit -> "Unit"
    is RuntimeValue -> v.convertToString(isCallCustomFunction)
    else -> v.toString()
}

internal fun isValueCompatibleWithType(rawValue: Any?, target: DataType): Boolean {
    val value = unwrapAnnotated(rawValue)
    if (value is SemanticDummyRuntimeValue) {
        val vt = value.type()
        return target === vt || target.isCastableFrom(vt) || target == vt
    }
    if (value == null) {
        return when (target) {
            is TypeParameterType -> target.isNullable || target.upperBound.isNullable
            else -> target.isNullable
        }
    }
    if (value === Unit) {
        return when (target) {
            is UnitType -> true
            is AnyType -> true
            is ObjectType -> target.name == "Any"
            is TypeParameterType -> isValueCompatibleWithType(value, target.upperBound)
            else -> false
        }
    }
    when (target) {
        is PrimitiveType -> return when (target.typeName) {
            PrimitiveTypeName.Int -> value is Int
            PrimitiveTypeName.Long -> value is Long
            PrimitiveTypeName.Double -> value is Double
            PrimitiveTypeName.Float -> value is Float
            PrimitiveTypeName.Boolean -> value is Boolean
            PrimitiveTypeName.String -> value is String
            PrimitiveTypeName.Char -> value is Char
            PrimitiveTypeName.Byte -> value is Byte
            PrimitiveTypeName.Short -> value is Short
            PrimitiveTypeName.UByte -> value is UByte
            PrimitiveTypeName.UShort -> value is UShort
            PrimitiveTypeName.UInt -> value is UInt
            PrimitiveTypeName.ULong -> value is ULong
        }
        is AnyType -> return true
        is TypeParameterType -> return isValueCompatibleWithType(value, target.upperBound)
        is FunctionType -> return value is LambdaValue && (target === value.type() || target.isCastableFrom(value.type()) || target == value.type())
        is NothingType -> return false
        else -> {
            if (value is RuntimeValue) {
                val vt = value.type()
                return target === vt || target.isCastableFrom(vt) || target == vt
            }
            if (target is ObjectType) {
                return when (target.name) {
                    "Any" -> true
                    "Comparable" -> value is Comparable<*> && (target.arguments.isEmpty() || target.arguments[0].let { arg ->
                        arg.name == "*" || arg is AnyType || arg is TypeParameterType || isValueCompatibleWithType(value, arg)
                    })
                    "Number" -> value is Number
                    "CharSequence" -> value is CharSequence
                    else -> false
                }
            }
            return false
        }
    }
}

internal fun numberPlus(a: Number, b: Number): Number {
    if (a is Int && b is Int) return a + b
    if (a is Double && b is Double) return a + b
    if (a is Long && b is Long) return a + b
    if (a is Double || b is Double) return a.toDouble() + b.toDouble()
    if (a is Float || b is Float) return a.toFloat() + b.toFloat()
    if (a is Long || b is Long) return a.toLong() + b.toLong()
    return a.toInt() + b.toInt()
}

internal fun numberMinus(a: Number, b: Number): Number {
    if (a is Int && b is Int) return a - b
    if (a is Double && b is Double) return a - b
    if (a is Long && b is Long) return a - b
    if (a is Double || b is Double) return a.toDouble() - b.toDouble()
    if (a is Float || b is Float) return a.toFloat() - b.toFloat()
    if (a is Long || b is Long) return a.toLong() - b.toLong()
    return a.toInt() - b.toInt()
}

internal fun numberTimes(a: Number, b: Number): Number {
    if (a is Int && b is Int) return a * b
    if (a is Double && b is Double) return a * b
    if (a is Long && b is Long) return a * b
    if (a is Double || b is Double) return a.toDouble() * b.toDouble()
    if (a is Float || b is Float) return a.toFloat() * b.toFloat()
    if (a is Long || b is Long) return a.toLong() * b.toLong()
    return a.toInt() * b.toInt()
}

internal fun numberDiv(a: Number, b: Number): Number {
    if (a is Int && b is Int) {
        if (b == 0) throw ArithmeticException("Division by zero")
        return a / b
    }
    if (a is Double && b is Double) return a / b
    if (a is Long && b is Long) {
        if (b == 0L) throw ArithmeticException("Division by zero")
        return a / b
    }
    if (a is Double || b is Double) return a.toDouble() / b.toDouble()
    if (a is Float || b is Float) return a.toFloat() / b.toFloat()
    if (a is Long || b is Long) {
        val bv = b.toLong()
        if (bv == 0L) throw ArithmeticException("Division by zero")
        return a.toLong() / bv
    }
    val bv = b.toInt()
    if (bv == 0) throw ArithmeticException("Division by zero")
    return a.toInt() / bv
}

internal fun numberRem(a: Number, b: Number): Number {
    if (a is Int && b is Int) {
        if (b == 0) throw ArithmeticException("Division by zero")
        return a % b
    }
    if (a is Double && b is Double) return a % b
    if (a is Long && b is Long) {
        if (b == 0L) throw ArithmeticException("Division by zero")
        return a % b
    }
    if (a is Double || b is Double) return a.toDouble() % b.toDouble()
    if (a is Float || b is Float) return a.toFloat() % b.toFloat()
    if (a is Long || b is Long) {
        val bv = b.toLong()
        if (bv == 0L) throw ArithmeticException("Division by zero")
        return a.toLong() % bv
    }
    val bv = b.toInt()
    if (bv == 0) throw ArithmeticException("Division by zero")
    return a.toInt() % bv
}

internal fun numberUnaryPlus(a: Number): Number = when (a) {
    is Byte -> +a
    is Short -> +a
    is Int -> +a
    is Long -> +a
    is Float -> +a
    is Double -> +a
    else -> +a.toInt()
}

internal fun numberUnaryMinus(a: Number): Number = when (a) {
    is Byte -> -a
    is Short -> -a
    is Int -> -a
    is Long -> -a
    is Float -> -a
    is Double -> -a
    else -> -a.toInt()
}

internal fun numberInc(a: Number): Number = when (a) {
    is Byte -> (a + 1).toByte()
    is Short -> (a + 1).toShort()
    is Int -> a + 1
    is Long -> a + 1L
    is Float -> a + 1.0f
    is Double -> a + 1.0
    else -> a.toInt() + 1
}

internal fun numberDec(a: Number): Number = when (a) {
    is Byte -> (a - 1).toByte()
    is Short -> (a - 1).toShort()
    is Int -> a - 1
    is Long -> a - 1L
    is Float -> a - 1.0f
    is Double -> a - 1.0
    else -> a.toInt() - 1
}

internal fun numberIeeeRelational(operator: String, a: Number, b: Number): Boolean {
    if (a is Int && b is Int) {
        return when (operator) {
            "<" -> a < b
            "<=" -> a <= b
            ">" -> a > b
            ">=" -> a >= b
            else -> throw UnsupportedOperationException("Unknown comparison operator $operator")
        }
    }
    if (a is Double && b is Double) {
        return when (operator) {
            "<" -> a < b
            "<=" -> a <= b
            ">" -> a > b
            ">=" -> a >= b
            else -> throw UnsupportedOperationException("Unknown comparison operator $operator")
        }
    }
    if (a is Long && b is Long) {
        return when (operator) {
            "<" -> a < b
            "<=" -> a <= b
            ">" -> a > b
            ">=" -> a >= b
            else -> throw UnsupportedOperationException("Unknown comparison operator $operator")
        }
    }
    return when {
        a is Double || b is Double -> {
            val lv = a.toDouble()
            val rv = b.toDouble()
            when (operator) {
                "<" -> lv < rv
                "<=" -> lv <= rv
                ">" -> lv > rv
                ">=" -> lv >= rv
                else -> throw UnsupportedOperationException("Unknown comparison operator $operator")
            }
        }
        a is Float || b is Float -> {
            val lv = a.toFloat()
            val rv = b.toFloat()
            when (operator) {
                "<" -> lv < rv
                "<=" -> lv <= rv
                ">" -> lv > rv
                ">=" -> lv >= rv
                else -> throw UnsupportedOperationException("Unknown comparison operator $operator")
            }
        }
        else -> {
            val lv = a.toLong()
            val rv = b.toLong()
            when (operator) {
                "<" -> lv < rv
                "<=" -> lv <= rv
                ">" -> lv > rv
                ">=" -> lv >= rv
                else -> throw UnsupportedOperationException("Unknown comparison operator $operator")
            }
        }
    }
}

internal fun numberIeeeEquals(a: Number, b: Number): Boolean = when {
    a is Double && b is Double -> a == b
    a is Float && b is Float -> a == b
    a is Double || b is Double -> a.toDouble() == b.toDouble()
    a is Float || b is Float -> a.toFloat() == b.toFloat()
    else -> a == b
}

internal fun numberCompare(a: Number, b: Number): Int {
    if (a is Int && b is Int) return a.compareTo(b)
    if (a is Double && b is Double) return a.compareTo(b)
    if (a is Long && b is Long) return a.compareTo(b)
    return when {
        a is Double || b is Double -> a.toDouble().compareTo(b.toDouble())
        a is Float || b is Float -> a.toFloat().compareTo(b.toFloat())
        else -> a.toLong().compareTo(b.toLong())
    }
}

internal fun unsignedPlus(a: Any, b: Any): Any =
    if (a is ULong || b is ULong) unsignedToULong(a) + unsignedToULong(b) else unsignedToUInt(a) + unsignedToUInt(b)

internal fun unsignedMinus(a: Any, b: Any): Any =
    if (a is ULong || b is ULong) unsignedToULong(a) - unsignedToULong(b) else unsignedToUInt(a) - unsignedToUInt(b)

internal fun unsignedTimes(a: Any, b: Any): Any =
    if (a is ULong || b is ULong) unsignedToULong(a) * unsignedToULong(b) else unsignedToUInt(a) * unsignedToUInt(b)

internal fun unsignedDiv(a: Any, b: Any): Any = if (a is ULong || b is ULong) {
    val bv = unsignedToULong(b)
    if (bv == 0uL) throw ArithmeticException("Division by zero")
    unsignedToULong(a) / bv
} else {
    val bv = unsignedToUInt(b)
    if (bv == 0u) throw ArithmeticException("Division by zero")
    unsignedToUInt(a) / bv
}

internal fun unsignedRem(a: Any, b: Any): Any = if (a is ULong || b is ULong) {
    val bv = unsignedToULong(b)
    if (bv == 0uL) throw ArithmeticException("Division by zero")
    unsignedToULong(a) % bv
} else {
    val bv = unsignedToUInt(b)
    if (bv == 0u) throw ArithmeticException("Division by zero")
    unsignedToUInt(a) % bv
}

internal fun unsignedInc(a: Any): Any = when (a) {
    is UByte -> (a + 1u).toUByte()
    is UShort -> (a + 1u).toUShort()
    is UInt -> a + 1u
    is ULong -> a + 1uL
    else -> throw RuntimeException("Not an unsigned integer: ${a::class.fullClassName}")
}

internal fun unsignedDec(a: Any): Any = when (a) {
    is UByte -> (a - 1u).toUByte()
    is UShort -> (a - 1u).toUShort()
    is UInt -> a - 1u
    is ULong -> a - 1uL
    else -> throw RuntimeException("Not an unsigned integer: ${a::class.fullClassName}")
}

internal fun unsignedCompare(a: Any, b: Any): Int =
    unsignedToULong(a).compareTo(unsignedToULong(b))

@Suppress("UNCHECKED_CAST")
fun compareKotlValues(rawA: Any?, rawB: Any?): Int {
    val a = unwrapAnnotated(rawA)
    val b = unwrapAnnotated(rawB)
    if (a === b) return 0
    if (a == null) return -1
    if (b == null) return 1
    if (a is Int && b is Int) return a.compareTo(b)
    if (a is Number && b is Number) return numberCompare(a, b)
    if (isUnsignedNumber(a) && isUnsignedNumber(b)) return unsignedCompare(a, b)
    if (a is Comparable<*>) return (a as Comparable<Any>).compareTo(b)
    throw RuntimeException("${describeValueType(a)} is not comparable with ${describeValueType(b)}")
}
