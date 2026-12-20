package com.sunnychung.lib.multiplatform.kotlite.model

import com.sunnychung.lib.multiplatform.kotlite.extension.fullClassName

sealed interface NumberValue<T> : ComparableRuntimeValueHolder<T, Number>, RuntimeValue/*, Comparable<NumberValue<*>>*/ where T : Number {

    // The operands are read through locals rather than smart casts of `this`: Kotlin/Wasm 2.4.21 emits an invalid
    // ref.cast for a smart-cast `this` read inside this generic interface, which V8 refuses to compile.
    operator fun plus(other: NumberValue<*>): NumberValue<*> =
        arithmetic(other, ints = Int::plus, longs = Long::plus, floats = Float::plus, doubles = Double::plus)

    operator fun minus(other: NumberValue<*>): NumberValue<*> =
        arithmetic(other, ints = Int::minus, longs = Long::minus, floats = Float::minus, doubles = Double::minus)

    operator fun times(other: NumberValue<*>): NumberValue<*> =
        arithmetic(other, ints = Int::times, longs = Long::times, floats = Float::times, doubles = Double::times)

    operator fun div(other: NumberValue<*>): NumberValue<*> =
        arithmetic(
            other,
            ints = { a, b -> a / nonZero(b) },
            longs = { a, b -> a / nonZero(b) },
            floats = Float::div,
            doubles = Double::div,
        )

    operator fun rem(other: NumberValue<*>): NumberValue<*> =
        arithmetic(
            other,
            ints = { a, b -> a % nonZero(b) },
            longs = { a, b -> a % nonZero(b) },
            floats = Float::rem,
            doubles = Double::rem,
        )

    /** Unary `+` following Kotlin's numeric promotion: `Byte`/`Short` widen to `Int`, others keep their type. */
    fun unaryPlusValue(): NumberValue<*> {
        val left: NumberValue<*> = this
        val symbols = (left as PrimitiveValue).rootSymbolTable
        return when (left) {
            is ByteValue -> IntValue(+left.value, symbols)
            is ShortValue -> IntValue(+left.value, symbols)
            is IntValue -> IntValue(+left.value, symbols)
            is LongValue -> LongValue(+left.value, symbols)
            is FloatValue -> FloatValue(+left.value, symbols)
            is DoubleValue -> DoubleValue(+left.value, symbols)
        }
    }

    /** Unary `-` following Kotlin's numeric promotion: `Byte`/`Short` widen to `Int`, others keep their type. */
    fun unaryMinusValue(): NumberValue<*> {
        val left: NumberValue<*> = this
        val symbols = (left as PrimitiveValue).rootSymbolTable
        return when (left) {
            is ByteValue -> IntValue(-left.value, symbols)
            is ShortValue -> IntValue(-left.value, symbols)
            is IntValue -> IntValue(-left.value, symbols)
            is LongValue -> LongValue(-left.value, symbols)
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
            is IntValue -> IntValue(left.value + 1, symbols)
            is LongValue -> LongValue(left.value + 1L, symbols)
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
            is IntValue -> IntValue(left.value - 1, symbols)
            is LongValue -> LongValue(left.value - 1L, symbols)
            is FloatValue -> FloatValue(left.value - 1.0f, symbols)
            is DoubleValue -> DoubleValue(left.value - 1.0, symbols)
        }
    }

    /** IEEE 754 relational comparison (`<`, `<=`, `>`, `>=`) matching Kotlin operators on signed numbers. */
    fun ieeeRelational(operator: String, other: NumberValue<*>): Boolean {
        val left: NumberValue<*> = this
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

    /** [divisor], which a whole number is divided by: never zero, as Kotlin's division by zero fails alike on every platform. */
    private fun nonZero(divisor: Int): Int = if (divisor == 0) throw ArithmeticException("Division by zero") else divisor

    private fun nonZero(divisor: Long): Long = if (divisor == 0L) throw ArithmeticException("Division by zero") else divisor

    private fun arithmetic(
        other: NumberValue<*>,
        ints: (Int, Int) -> Int,
        longs: (Long, Long) -> Long,
        floats: (Float, Float) -> Float,
        doubles: (Double, Double) -> Double,
    ): NumberValue<*> {
        val left: NumberValue<*> = this
        val symbols = (left as PrimitiveValue).rootSymbolTable
        if (left is IntValue && other is IntValue) {
            return IntValue(ints(left.value, other.value), symbols)
        }
        if (left is DoubleValue || other is DoubleValue) {
            return DoubleValue(doubles(left.value.toDouble(), other.value.toDouble()), symbols)
        }
        if (left is FloatValue || other is FloatValue) {
            return FloatValue(floats(left.value.toFloat(), other.value.toFloat()), symbols)
        }
        if (left is LongValue || other is LongValue) {
            return LongValue(longs(left.value.toLong(), other.value.toLong()), symbols)
        }
        return IntValue(ints(left.value.toInt(), other.value.toInt()), symbols)
    }

    /** Total-order `compareTo` matching Kotlin's `Comparable.compareTo` (NaN > +Inf, -0.0 < 0.0). */
    override fun compareTo(other: ComparableRuntimeValue<T, Number>): Int {
        if (other !is ComparableRuntimeValueHolder<T, Number>) {
            throw RuntimeException("Compare target is not a ComparableRuntimeValueHolder but ${other::class.fullClassName}")
        }
        val left: NumberValue<*> = this
        val right: Any = other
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

    operator fun plus(other: UnsignedNumberValue<*>): UnsignedNumberValue<*> =
        unsignedArithmetic(other, uints = UInt::plus, ulongs = ULong::plus)

    operator fun minus(other: UnsignedNumberValue<*>): UnsignedNumberValue<*> =
        unsignedArithmetic(other, uints = UInt::minus, ulongs = ULong::minus)

    operator fun times(other: UnsignedNumberValue<*>): UnsignedNumberValue<*> =
        unsignedArithmetic(other, uints = UInt::times, ulongs = ULong::times)

    operator fun div(other: UnsignedNumberValue<*>): UnsignedNumberValue<*> =
        unsignedArithmetic(
            other,
            uints = { a, b -> if (b == 0u) throw ArithmeticException("Division by zero") else a / b },
            ulongs = { a, b -> if (b == 0uL) throw ArithmeticException("Division by zero") else a / b },
        )

    operator fun rem(other: UnsignedNumberValue<*>): UnsignedNumberValue<*> =
        unsignedArithmetic(
            other,
            uints = { a, b -> if (b == 0u) throw ArithmeticException("Division by zero") else a % b },
            ulongs = { a, b -> if (b == 0uL) throw ArithmeticException("Division by zero") else a % b },
        )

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

    private fun unsignedArithmetic(
        other: UnsignedNumberValue<*>,
        uints: (UInt, UInt) -> UInt,
        ulongs: (ULong, ULong) -> ULong,
    ): UnsignedNumberValue<*> {
        val left: UnsignedNumberValue<*> = this
        val symbols = (left as PrimitiveValue).rootSymbolTable
        return if (left is ULongValue || other is ULongValue) {
            ULongValue(ulongs(left.toULongValue(), other.toULongValue()), symbols)
        } else {
            UIntValue(uints(left.toUIntValue(), other.toUIntValue()), symbols)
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