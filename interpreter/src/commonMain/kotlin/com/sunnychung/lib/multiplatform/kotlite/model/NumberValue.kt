package com.sunnychung.lib.multiplatform.kotlite.model

import com.sunnychung.lib.multiplatform.kotlite.extension.fullClassName

sealed interface NumberValue<T> : ComparableRuntimeValueHolder<T, Number>, RuntimeValue/*, Comparable<NumberValue<*>>*/ where T : Number {

    // The operands are read through locals rather than smart casts of `this`: Kotlin/Wasm 2.4.21 emits an invalid
    // ref.cast for a smart-cast `this` read inside this generic interface, which V8 refuses to compile.
    operator fun plus(other: NumberValue<*>): NumberValue<*> {
        val left: NumberValue<*> = this
        val symbols = (left as PrimitiveValue).rootSymbolTable
        if (left is IntValue && other is IntValue) {
            return symbols.intValue(left.value + other.value)
        }
        if (left is DoubleValue && other is DoubleValue) {
            return DoubleValue(left.value + other.value, symbols)
        }
        if (left is LongValue && other is LongValue) {
            return symbols.longValue(left.value + other.value)
        }
        if (left is DoubleValue || other is DoubleValue) {
            return DoubleValue(left.value.toDouble() + other.value.toDouble(), symbols)
        }
        if (left is FloatValue || other is FloatValue) {
            return FloatValue(left.value.toFloat() + other.value.toFloat(), symbols)
        }
        if (left is LongValue || other is LongValue) {
            return symbols.longValue(left.value.toLong() + other.value.toLong())
        }
        return symbols.intValue(left.value.toInt() + other.value.toInt())
    }

    operator fun minus(other: NumberValue<*>): NumberValue<*> {
        val left: NumberValue<*> = this
        val symbols = (left as PrimitiveValue).rootSymbolTable
        if (left is IntValue && other is IntValue) {
            return symbols.intValue(left.value - other.value)
        }
        if (left is DoubleValue && other is DoubleValue) {
            return DoubleValue(left.value - other.value, symbols)
        }
        if (left is LongValue && other is LongValue) {
            return symbols.longValue(left.value - other.value)
        }
        if (left is DoubleValue || other is DoubleValue) {
            return DoubleValue(left.value.toDouble() - other.value.toDouble(), symbols)
        }
        if (left is FloatValue || other is FloatValue) {
            return FloatValue(left.value.toFloat() - other.value.toFloat(), symbols)
        }
        if (left is LongValue || other is LongValue) {
            return symbols.longValue(left.value.toLong() - other.value.toLong())
        }
        return symbols.intValue(left.value.toInt() - other.value.toInt())
    }

    operator fun times(other: NumberValue<*>): NumberValue<*> {
        val left: NumberValue<*> = this
        val symbols = (left as PrimitiveValue).rootSymbolTable
        if (left is IntValue && other is IntValue) {
            return symbols.intValue(left.value * other.value)
        }
        if (left is DoubleValue && other is DoubleValue) {
            return DoubleValue(left.value * other.value, symbols)
        }
        if (left is LongValue && other is LongValue) {
            return symbols.longValue(left.value * other.value)
        }
        if (left is DoubleValue || other is DoubleValue) {
            return DoubleValue(left.value.toDouble() * other.value.toDouble(), symbols)
        }
        if (left is FloatValue || other is FloatValue) {
            return FloatValue(left.value.toFloat() * other.value.toFloat(), symbols)
        }
        if (left is LongValue || other is LongValue) {
            return symbols.longValue(left.value.toLong() * other.value.toLong())
        }
        return symbols.intValue(left.value.toInt() * other.value.toInt())
    }

    operator fun div(other: NumberValue<*>): NumberValue<*> {
        val left: NumberValue<*> = this
        val symbols = (left as PrimitiveValue).rootSymbolTable
        if (left is IntValue && other is IntValue) {
            val b = other.value
            if (b == 0) throw ArithmeticException("Division by zero")
            return symbols.intValue(left.value / b)
        }
        if (left is DoubleValue && other is DoubleValue) {
            return DoubleValue(left.value / other.value, symbols)
        }
        if (left is LongValue && other is LongValue) {
            val b = other.value
            if (b == 0L) throw ArithmeticException("Division by zero")
            return symbols.longValue(left.value / b)
        }
        if (left is DoubleValue || other is DoubleValue) {
            return DoubleValue(left.value.toDouble() / other.value.toDouble(), symbols)
        }
        if (left is FloatValue || other is FloatValue) {
            return FloatValue(left.value.toFloat() / other.value.toFloat(), symbols)
        }
        if (left is LongValue || other is LongValue) {
            val b = other.value.toLong()
            if (b == 0L) throw ArithmeticException("Division by zero")
            return symbols.longValue(left.value.toLong() / b)
        }
        val b = other.value.toInt()
        if (b == 0) throw ArithmeticException("Division by zero")
        return symbols.intValue(left.value.toInt() / b)
    }

    operator fun rem(other: NumberValue<*>): NumberValue<*> {
        val left: NumberValue<*> = this
        val symbols = (left as PrimitiveValue).rootSymbolTable
        if (left is IntValue && other is IntValue) {
            val b = other.value
            if (b == 0) throw ArithmeticException("Division by zero")
            return symbols.intValue(left.value % b)
        }
        if (left is DoubleValue && other is DoubleValue) {
            return DoubleValue(left.value % other.value, symbols)
        }
        if (left is LongValue && other is LongValue) {
            val b = other.value
            if (b == 0L) throw ArithmeticException("Division by zero")
            return symbols.longValue(left.value % b)
        }
        if (left is DoubleValue || other is DoubleValue) {
            return DoubleValue(left.value.toDouble() % other.value.toDouble(), symbols)
        }
        if (left is FloatValue || other is FloatValue) {
            return FloatValue(left.value.toFloat() % other.value.toFloat(), symbols)
        }
        if (left is LongValue || other is LongValue) {
            val b = other.value.toLong()
            if (b == 0L) throw ArithmeticException("Division by zero")
            return symbols.longValue(left.value.toLong() % b)
        }
        val b = other.value.toInt()
        if (b == 0) throw ArithmeticException("Division by zero")
        return symbols.intValue(left.value.toInt() % b)
    }

    /** Unary `+` following Kotlin's numeric promotion: `Byte`/`Short` widen to `Int`, others keep their type. */
    fun unaryPlusValue(): NumberValue<*> {
        val left: NumberValue<*> = this
        val symbols = (left as PrimitiveValue).rootSymbolTable
        return when (left) {
            is ByteValue -> symbols.intValue(+left.value)
            is ShortValue -> symbols.intValue(+left.value)
            is IntValue -> symbols.intValue(+left.value)
            is LongValue -> symbols.longValue(+left.value)
            is FloatValue -> FloatValue(+left.value, symbols)
            is DoubleValue -> DoubleValue(+left.value, symbols)
        }
    }

    /** Unary `-` following Kotlin's numeric promotion: `Byte`/`Short` widen to `Int`, others keep their type. */
    fun unaryMinusValue(): NumberValue<*> {
        val left: NumberValue<*> = this
        val symbols = (left as PrimitiveValue).rootSymbolTable
        return when (left) {
            is ByteValue -> symbols.intValue(-left.value)
            is ShortValue -> symbols.intValue(-left.value)
            is IntValue -> symbols.intValue(-left.value)
            is LongValue -> symbols.longValue(-left.value)
            is FloatValue -> FloatValue(-left.value, symbols)
            is DoubleValue -> DoubleValue(-left.value, symbols)
        }
    }

    /** Prefix/postfix `++` preserving exact width with Kotlin wrapping semantics. */
    fun incValue(): NumberValue<*> {
        val left: NumberValue<*> = this
        val symbols = (left as PrimitiveValue).rootSymbolTable
        return when (left) {
            is ByteValue -> ByteValue((left.value + 1).toByte(), symbols)
            is ShortValue -> ShortValue((left.value + 1).toShort(), symbols)
            is IntValue -> symbols.intValue(left.value + 1)
            is LongValue -> symbols.longValue(left.value + 1L)
            is FloatValue -> FloatValue(left.value + 1.0f, symbols)
            is DoubleValue -> DoubleValue(left.value + 1.0, symbols)
        }
    }

    /** Prefix/postfix `--` preserving exact width with Kotlin wrapping semantics. */
    fun decValue(): NumberValue<*> {
        val left: NumberValue<*> = this
        val symbols = (left as PrimitiveValue).rootSymbolTable
        return when (left) {
            is ByteValue -> ByteValue((left.value - 1).toByte(), symbols)
            is ShortValue -> ShortValue((left.value - 1).toShort(), symbols)
            is IntValue -> symbols.intValue(left.value - 1)
            is LongValue -> symbols.longValue(left.value - 1L)
            is FloatValue -> FloatValue(left.value - 1.0f, symbols)
            is DoubleValue -> DoubleValue(left.value - 1.0, symbols)
        }
    }

    /** IEEE 754 relational comparison (`<`, `<=`, `>`, `>=`) matching Kotlin operators on signed numbers. */
    fun ieeeRelational(operator: String, other: NumberValue<*>): Boolean {
        val left: NumberValue<*> = this
        if (left is IntValue && other is IntValue) {
            val a = left.value
            val b = other.value
            return when (operator) {
                "<" -> a < b
                "<=" -> a <= b
                ">" -> a > b
                ">=" -> a >= b
                else -> throw UnsupportedOperationException("Unknown comparison operator $operator")
            }
        }
        if (left is DoubleValue && other is DoubleValue) {
            val a = left.value
            val b = other.value
            return when (operator) {
                "<" -> a < b
                "<=" -> a <= b
                ">" -> a > b
                ">=" -> a >= b
                else -> throw UnsupportedOperationException("Unknown comparison operator $operator")
            }
        }
        if (left is LongValue && other is LongValue) {
            val a = left.value
            val b = other.value
            return when (operator) {
                "<" -> a < b
                "<=" -> a <= b
                ">" -> a > b
                ">=" -> a >= b
                else -> throw UnsupportedOperationException("Unknown comparison operator $operator")
            }
        }
        return when {
            left is DoubleValue || other is DoubleValue -> {
                val a = left.value.toDouble()
                val b = other.value.toDouble()
                when (operator) {
                    "<" -> a < b
                    "<=" -> a <= b
                    ">" -> a > b
                    ">=" -> a >= b
                    else -> throw UnsupportedOperationException("Unknown comparison operator $operator")
                }
            }
            left is FloatValue || other is FloatValue -> {
                val a = left.value.toFloat()
                val b = other.value.toFloat()
                when (operator) {
                    "<" -> a < b
                    "<=" -> a <= b
                    ">" -> a > b
                    ">=" -> a >= b
                    else -> throw UnsupportedOperationException("Unknown comparison operator $operator")
                }
            }
            else -> {
                val a = left.value.toLong()
                val b = other.value.toLong()
                when (operator) {
                    "<" -> a < b
                    "<=" -> a <= b
                    ">" -> a > b
                    ">=" -> a >= b
                    else -> throw UnsupportedOperationException("Unknown comparison operator $operator")
                }
            }
        }
    }

    /** IEEE 754 equality for statically-known `Float`/`Double` comparisons (`NaN != NaN`, `-0.0 == 0.0`). */
    fun ieeeEquals(other: NumberValue<*>): Boolean {
        val left: NumberValue<*> = this
        return when {
            left is DoubleValue && other is DoubleValue -> left.value == other.value
            left is FloatValue && other is FloatValue -> left.value == other.value
            left is DoubleValue || other is DoubleValue -> left.value.toDouble() == other.value.toDouble()
            left is FloatValue || other is FloatValue -> left.value.toFloat() == other.value.toFloat()
            else -> left == other
        }
    }

    /** Total-order `compareTo` matching Kotlin's `Comparable.compareTo` (NaN > +Inf, -0.0 < 0.0). */
    override fun compareTo(other: ComparableRuntimeValue<T, Number>): Int {
        if (other !is ComparableRuntimeValueHolder<T, Number>) {
            throw RuntimeException("Compare target is not a ComparableRuntimeValueHolder but ${other::class.fullClassName}")
        }
        val left: NumberValue<*> = this
        val right: Any = other
        if (left is IntValue && right is IntValue) {
            return left.value.compareTo(right.value)
        }
        if (left is DoubleValue && right is DoubleValue) {
            return left.value.compareTo(right.value)
        }
        if (left is LongValue && right is LongValue) {
            return left.value.compareTo(right.value)
        }
        val lv = left.value as Number
        val rv = other.value as Number
        return when {
            left is DoubleValue || right is DoubleValue -> lv.toDouble().compareTo(rv.toDouble())
            left is FloatValue || right is FloatValue -> lv.toFloat().compareTo(rv.toFloat())
            else -> lv.toLong().compareTo(rv.toLong())
        }
    }

    override fun convertToString() = (value as Number).toString()
}

/** Unsigned integer primitive value (`UByte`, `UShort`, `UInt`, `ULong`), separate from signed [NumberValue]. */
sealed interface UnsignedNumberValue<T : Comparable<T>> : ComparableRuntimeValueHolder<T, T>, RuntimeValue {
    fun toULongValue(): ULong
    fun toUIntValue(): UInt

    operator fun plus(other: UnsignedNumberValue<*>): UnsignedNumberValue<*> {
        val left: UnsignedNumberValue<*> = this
        val symbols = (left as PrimitiveValue).rootSymbolTable
        return if (left is ULongValue || other is ULongValue) {
            ULongValue(left.toULongValue() + other.toULongValue(), symbols)
        } else {
            UIntValue(left.toUIntValue() + other.toUIntValue(), symbols)
        }
    }

    operator fun minus(other: UnsignedNumberValue<*>): UnsignedNumberValue<*> {
        val left: UnsignedNumberValue<*> = this
        val symbols = (left as PrimitiveValue).rootSymbolTable
        return if (left is ULongValue || other is ULongValue) {
            ULongValue(left.toULongValue() - other.toULongValue(), symbols)
        } else {
            UIntValue(left.toUIntValue() - other.toUIntValue(), symbols)
        }
    }

    operator fun times(other: UnsignedNumberValue<*>): UnsignedNumberValue<*> {
        val left: UnsignedNumberValue<*> = this
        val symbols = (left as PrimitiveValue).rootSymbolTable
        return if (left is ULongValue || other is ULongValue) {
            ULongValue(left.toULongValue() * other.toULongValue(), symbols)
        } else {
            UIntValue(left.toUIntValue() * other.toUIntValue(), symbols)
        }
    }

    operator fun div(other: UnsignedNumberValue<*>): UnsignedNumberValue<*> {
        val left: UnsignedNumberValue<*> = this
        val symbols = (left as PrimitiveValue).rootSymbolTable
        return if (left is ULongValue || other is ULongValue) {
            val b = other.toULongValue()
            if (b == 0uL) throw ArithmeticException("Division by zero")
            ULongValue(left.toULongValue() / b, symbols)
        } else {
            val b = other.toUIntValue()
            if (b == 0u) throw ArithmeticException("Division by zero")
            UIntValue(left.toUIntValue() / b, symbols)
        }
    }

    operator fun rem(other: UnsignedNumberValue<*>): UnsignedNumberValue<*> {
        val left: UnsignedNumberValue<*> = this
        val symbols = (left as PrimitiveValue).rootSymbolTable
        return if (left is ULongValue || other is ULongValue) {
            val b = other.toULongValue()
            if (b == 0uL) throw ArithmeticException("Division by zero")
            ULongValue(left.toULongValue() % b, symbols)
        } else {
            val b = other.toUIntValue()
            if (b == 0u) throw ArithmeticException("Division by zero")
            UIntValue(left.toUIntValue() % b, symbols)
        }
    }

    fun incValue(): UnsignedNumberValue<*> {
        val left: UnsignedNumberValue<*> = this
        val symbols = (left as PrimitiveValue).rootSymbolTable
        return when (left) {
            is UByteValue -> UByteValue((left.value + 1u).toUByte(), symbols)
            is UShortValue -> UShortValue((left.value + 1u).toUShort(), symbols)
            is UIntValue -> UIntValue(left.value + 1u, symbols)
            is ULongValue -> ULongValue(left.value + 1uL, symbols)
        }
    }

    fun decValue(): UnsignedNumberValue<*> {
        val left: UnsignedNumberValue<*> = this
        val symbols = (left as PrimitiveValue).rootSymbolTable
        return when (left) {
            is UByteValue -> UByteValue((left.value - 1u).toUByte(), symbols)
            is UShortValue -> UShortValue((left.value - 1u).toUShort(), symbols)
            is UIntValue -> UIntValue(left.value - 1u, symbols)
            is ULongValue -> ULongValue(left.value - 1uL, symbols)
        }
    }

    override fun compareTo(other: ComparableRuntimeValue<T, T>): Int {
        if (other !is UnsignedNumberValue<*>) {
            throw RuntimeException("Compare target is not an UnsignedNumberValue but ${other::class.fullClassName}")
        }
        val left: UnsignedNumberValue<*> = this
        return left.toULongValue().compareTo(other.toULongValue())
    }

    override fun convertToString(): String = value.toString()
}
