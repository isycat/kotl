package com.sunnychung.lib.multiplatform.kotlite.model

import com.sunnychung.lib.multiplatform.kotlite.extension.fullClassName

sealed interface NumberValue<T> : ComparableRuntimeValueHolder<T, Number>, RuntimeValue/*, Comparable<NumberValue<*>>*/ where T : Number {
//    val value: T

    private fun longOp(num1: NumberValue<*>, num2: NumberValue<*>, operation: (Long, Long) -> Long): LongValue? {
        if (!(num1.type() isPrimitiveTypeOf PrimitiveTypeName.Long) && !(num2.type() isPrimitiveTypeOf PrimitiveTypeName.Long)) return null
        if (num1.type() isPrimitiveTypeOf PrimitiveTypeName.Double && num2.type() isPrimitiveTypeOf PrimitiveTypeName.Double) return null

        fun NumberValue<*>.unbox(): Long = (this as? IntValue)?.value?.toLong() ?: (this as LongValue).value

        return LongValue(operation(num1.unbox(), num2.unbox()), (this as PrimitiveValue).rootSymbolTable)
    }

    // The operands are read through locals rather than smart casts of `this`: Kotlin/Wasm 2.4.21 emits an invalid
    // ref.cast for a smart-cast `this` read inside this generic interface, which V8 refuses to compile.
    operator fun plus(other: NumberValue<*>): NumberValue<*> =
        arithmetic(other, bytes = true, ints = Int::plus, longs = Long::plus, doubles = Double::plus, intLeftOnly = false)

    operator fun minus(other: NumberValue<*>): NumberValue<*> =
        arithmetic(other, bytes = true, ints = Int::minus, longs = Long::minus, doubles = Double::minus, intLeftOnly = true)

    operator fun times(other: NumberValue<*>): NumberValue<*> =
        arithmetic(other, bytes = false, ints = Int::times, longs = Long::times, doubles = Double::times, intLeftOnly = false)

    operator fun div(other: NumberValue<*>): NumberValue<*> =
        arithmetic(other, bytes = false, ints = { a, b -> a / nonZero(b) }, longs = { a, b -> a / nonZero(b) }, doubles = Double::div, intLeftOnly = false)

    operator fun rem(other: NumberValue<*>): NumberValue<*> =
        arithmetic(other, bytes = false, ints = { a, b -> a % nonZero(b) }, longs = { a, b -> a % nonZero(b) }, doubles = Double::rem, intLeftOnly = false)

    /** [divisor], which a whole number is divided by: never zero, as Kotlin's division by zero fails alike on every platform. */
    private fun nonZero(divisor: Int): Int = if (divisor == 0) throw ArithmeticException("Division by zero") else divisor

    private fun nonZero(divisor: Long): Long = if (divisor == 0L) throw ArithmeticException("Division by zero") else divisor

    private fun arithmetic(
        other: NumberValue<*>,
        bytes: Boolean,
        ints: (Int, Int) -> Int,
        longs: (Long, Long) -> Long,
        doubles: (Double, Double) -> Double,
        intLeftOnly: Boolean,
    ): NumberValue<*> {
        val left: NumberValue<*> = this
        val symbols = (left as PrimitiveValue).rootSymbolTable
        if (left is IntValue && (intLeftOnly || other is IntValue)) {
            when (other) {
                is IntValue -> return IntValue(ints(left.value, other.value), symbols)
                is ByteValue -> if (bytes) return IntValue(ints(left.value, other.value.toInt()), symbols)
                else -> Unit
            }
        }
        longOp(left, other, longs)?.let { return it }
        return DoubleValue(doubles(left.value.toDouble(), other.value.toDouble()), symbols)
    }

//    override fun compareTo(other: NumberValue<*>): Int {
//        if (type() is IntType && other.type() is IntType) {
//            this as IntValue
//            other as IntValue
//            return value.compareTo(other.value)
//        }
//        return (value.toDouble()).compareTo(other.value.toDouble())
//    }

    override fun compareTo(other: ComparableRuntimeValue<T, Number>): Int {
        if (other !is ComparableRuntimeValueHolder<T, Number>) {
            throw RuntimeException("Compare target is not a ComparableRuntimeValueHolder but ${other::class.fullClassName}")
        }
        val (left, right) = (value as Number) to (other.value as Number)
        return if (this is DoubleValue) left.toDouble().compareTo(right.toDouble()) else left.toLong().compareTo(right.toLong())
    }

    override fun convertToString() = (value as Number).toString()
}