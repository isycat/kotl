package com.sunnychung.lib.multiplatform.kotlite.stdlib

import com.sunnychung.lib.multiplatform.kotlite.Interpreter
import com.sunnychung.lib.multiplatform.kotlite.model.BooleanValue
import com.sunnychung.lib.multiplatform.kotlite.model.ByteValue
import com.sunnychung.lib.multiplatform.kotlite.model.CharValue
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionParameter
import com.sunnychung.lib.multiplatform.kotlite.model.DoubleValue
import com.sunnychung.lib.multiplatform.kotlite.model.ExtensionProperty
import com.sunnychung.lib.multiplatform.kotlite.model.FloatValue
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionModifier
import com.sunnychung.lib.multiplatform.kotlite.model.GlobalProperty
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.LibraryModule
import com.sunnychung.lib.multiplatform.kotlite.model.LongValue
import com.sunnychung.lib.multiplatform.kotlite.model.ProvidedClassDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.RuntimeValue
import com.sunnychung.lib.multiplatform.kotlite.model.ShortValue
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.UByteValue
import com.sunnychung.lib.multiplatform.kotlite.model.UIntValue
import com.sunnychung.lib.multiplatform.kotlite.model.ULongValue
import com.sunnychung.lib.multiplatform.kotlite.model.UShortValue

private val NUMBERS_POS = SourcePosition("Numbers", 1, 1)

/**
 * Standard Kotlin numeric conversions, bitwise/shift operations, IEEE 754 float predicates,
 * and companion constants (`MIN_VALUE`, `MAX_VALUE`, `SIZE_BYTES`, `SIZE_BITS`, `NaN`, infinities)
 * across all signed and unsigned primitive numeric widths.
 */
class NumbersLibModule : LibraryModule("Numbers") {
    override val classes: List<ProvidedClassDefinition> = emptyList()
    override val globalProperties: List<GlobalProperty> = emptyList()

    private fun companionProp(
        receiver: String,
        name: String,
        type: String,
        getter: (Interpreter) -> RuntimeValue,
    ) = ExtensionProperty(
        declaredName = name,
        receiver = "$receiver.Companion",
        type = type,
        getter = { interpreter, _, _ -> getter(interpreter) },
    )

    override val properties: List<ExtensionProperty> = listOf(
        // Byte.Companion
        companionProp("Byte", "MIN_VALUE", "Byte") { ByteValue(Byte.MIN_VALUE, it.symbolTable()) },
        companionProp("Byte", "MAX_VALUE", "Byte") { ByteValue(Byte.MAX_VALUE, it.symbolTable()) },
        companionProp("Byte", "SIZE_BYTES", "Int") { IntValue(Byte.SIZE_BYTES, it.symbolTable()) },
        companionProp("Byte", "SIZE_BITS", "Int") { IntValue(Byte.SIZE_BITS, it.symbolTable()) },
        // Short.Companion
        companionProp("Short", "MIN_VALUE", "Short") { ShortValue(Short.MIN_VALUE, it.symbolTable()) },
        companionProp("Short", "MAX_VALUE", "Short") { ShortValue(Short.MAX_VALUE, it.symbolTable()) },
        companionProp("Short", "SIZE_BYTES", "Int") { IntValue(Short.SIZE_BYTES, it.symbolTable()) },
        companionProp("Short", "SIZE_BITS", "Int") { IntValue(Short.SIZE_BITS, it.symbolTable()) },
        // Int.Companion
        companionProp("Int", "MIN_VALUE", "Int") { IntValue(Int.MIN_VALUE, it.symbolTable()) },
        companionProp("Int", "MAX_VALUE", "Int") { IntValue(Int.MAX_VALUE, it.symbolTable()) },
        companionProp("Int", "SIZE_BYTES", "Int") { IntValue(Int.SIZE_BYTES, it.symbolTable()) },
        companionProp("Int", "SIZE_BITS", "Int") { IntValue(Int.SIZE_BITS, it.symbolTable()) },
        // Long.Companion
        companionProp("Long", "MIN_VALUE", "Long") { LongValue(Long.MIN_VALUE, it.symbolTable()) },
        companionProp("Long", "MAX_VALUE", "Long") { LongValue(Long.MAX_VALUE, it.symbolTable()) },
        companionProp("Long", "SIZE_BYTES", "Int") { IntValue(Long.SIZE_BYTES, it.symbolTable()) },
        companionProp("Long", "SIZE_BITS", "Int") { IntValue(Long.SIZE_BITS, it.symbolTable()) },
        // Float.Companion
        companionProp("Float", "MIN_VALUE", "Float") { FloatValue(Float.MIN_VALUE, it.symbolTable()) },
        companionProp("Float", "MAX_VALUE", "Float") { FloatValue(Float.MAX_VALUE, it.symbolTable()) },
        companionProp("Float", "POSITIVE_INFINITY", "Float") { FloatValue(Float.POSITIVE_INFINITY, it.symbolTable()) },
        companionProp("Float", "NEGATIVE_INFINITY", "Float") { FloatValue(Float.NEGATIVE_INFINITY, it.symbolTable()) },
        companionProp("Float", "NaN", "Float") { FloatValue(Float.NaN, it.symbolTable()) },
        companionProp("Float", "SIZE_BYTES", "Int") { IntValue(Float.SIZE_BYTES, it.symbolTable()) },
        companionProp("Float", "SIZE_BITS", "Int") { IntValue(Float.SIZE_BITS, it.symbolTable()) },
        // Double.Companion
        companionProp("Double", "MIN_VALUE", "Double") { DoubleValue(Double.MIN_VALUE, it.symbolTable()) },
        companionProp("Double", "MAX_VALUE", "Double") { DoubleValue(Double.MAX_VALUE, it.symbolTable()) },
        companionProp("Double", "POSITIVE_INFINITY", "Double") { DoubleValue(Double.POSITIVE_INFINITY, it.symbolTable()) },
        companionProp("Double", "NEGATIVE_INFINITY", "Double") { DoubleValue(Double.NEGATIVE_INFINITY, it.symbolTable()) },
        companionProp("Double", "NaN", "Double") { DoubleValue(Double.NaN, it.symbolTable()) },
        companionProp("Double", "SIZE_BYTES", "Int") { IntValue(Double.SIZE_BYTES, it.symbolTable()) },
        companionProp("Double", "SIZE_BITS", "Int") { IntValue(Double.SIZE_BITS, it.symbolTable()) },
        // UByte.Companion
        companionProp("UByte", "MIN_VALUE", "UByte") { UByteValue(UByte.MIN_VALUE, it.symbolTable()) },
        companionProp("UByte", "MAX_VALUE", "UByte") { UByteValue(UByte.MAX_VALUE, it.symbolTable()) },
        companionProp("UByte", "SIZE_BYTES", "Int") { IntValue(UByte.SIZE_BYTES, it.symbolTable()) },
        companionProp("UByte", "SIZE_BITS", "Int") { IntValue(UByte.SIZE_BITS, it.symbolTable()) },
        // UShort.Companion
        companionProp("UShort", "MIN_VALUE", "UShort") { UShortValue(UShort.MIN_VALUE, it.symbolTable()) },
        companionProp("UShort", "MAX_VALUE", "UShort") { UShortValue(UShort.MAX_VALUE, it.symbolTable()) },
        companionProp("UShort", "SIZE_BYTES", "Int") { IntValue(UShort.SIZE_BYTES, it.symbolTable()) },
        companionProp("UShort", "SIZE_BITS", "Int") { IntValue(UShort.SIZE_BITS, it.symbolTable()) },
        // UInt.Companion
        companionProp("UInt", "MIN_VALUE", "UInt") { UIntValue(UInt.MIN_VALUE, it.symbolTable()) },
        companionProp("UInt", "MAX_VALUE", "UInt") { UIntValue(UInt.MAX_VALUE, it.symbolTable()) },
        companionProp("UInt", "SIZE_BYTES", "Int") { IntValue(UInt.SIZE_BYTES, it.symbolTable()) },
        companionProp("UInt", "SIZE_BITS", "Int") { IntValue(UInt.SIZE_BITS, it.symbolTable()) },
        // ULong.Companion
        companionProp("ULong", "MIN_VALUE", "ULong") { ULongValue(ULong.MIN_VALUE, it.symbolTable()) },
        companionProp("ULong", "MAX_VALUE", "ULong") { ULongValue(ULong.MAX_VALUE, it.symbolTable()) },
        companionProp("ULong", "SIZE_BYTES", "Int") { IntValue(ULong.SIZE_BYTES, it.symbolTable()) },
        companionProp("ULong", "SIZE_BITS", "Int") { IntValue(ULong.SIZE_BITS, it.symbolTable()) },
        // Char.code
        ExtensionProperty(
            declaredName = "code",
            receiver = "Char",
            type = "Int",
            getter = { interpreter, receiver, _ -> IntValue((receiver as CharValue).value.code, interpreter.symbolTable()) },
        ),
    )

    private fun fn0(
        receiver: String,
        name: String,
        returnType: String,
        body: (Interpreter, RuntimeValue) -> RuntimeValue,
    ) = CustomFunctionDefinition(
        receiverType = receiver,
        functionName = name,
        returnType = returnType,
        parameterTypes = emptyList(),
        executable = { interpreter, receiverVal, _, _ -> body(interpreter, receiverVal!!) },
        position = NUMBERS_POS,
    )

    private fun infixFn(
        receiver: String,
        name: String,
        paramName: String,
        paramType: String,
        returnType: String,
        body: (Interpreter, RuntimeValue, RuntimeValue) -> RuntimeValue,
    ) = CustomFunctionDefinition(
        receiverType = receiver,
        functionName = name,
        returnType = returnType,
        parameterTypes = listOf(CustomFunctionParameter(paramName, paramType)),
        modifiers = setOf(FunctionModifier.infix),
        executable = { interpreter, receiverVal, args, _ -> body(interpreter, receiverVal!!, args[0]) },
        position = NUMBERS_POS,
    )

    private val bitwiseAndShiftFunctions: List<CustomFunctionDefinition> = listOf(
        // Int
        infixFn("Int", "shl", "bitCount", "Int", "Int") { i, r, a -> IntValue((r as IntValue).value shl (a as IntValue).value, i.symbolTable()) },
        infixFn("Int", "shr", "bitCount", "Int", "Int") { i, r, a -> IntValue((r as IntValue).value shr (a as IntValue).value, i.symbolTable()) },
        infixFn("Int", "ushr", "bitCount", "Int", "Int") { i, r, a -> IntValue((r as IntValue).value ushr (a as IntValue).value, i.symbolTable()) },
        infixFn("Int", "and", "other", "Int", "Int") { i, r, a -> IntValue((r as IntValue).value and (a as IntValue).value, i.symbolTable()) },
        infixFn("Int", "or", "other", "Int", "Int") { i, r, a -> IntValue((r as IntValue).value or (a as IntValue).value, i.symbolTable()) },
        infixFn("Int", "xor", "other", "Int", "Int") { i, r, a -> IntValue((r as IntValue).value xor (a as IntValue).value, i.symbolTable()) },
        fn0("Int", "inv", "Int") { i, r -> IntValue((r as IntValue).value.inv(), i.symbolTable()) },
        // Long
        infixFn("Long", "shl", "bitCount", "Int", "Long") { i, r, a -> LongValue((r as LongValue).value shl (a as IntValue).value, i.symbolTable()) },
        infixFn("Long", "shr", "bitCount", "Int", "Long") { i, r, a -> LongValue((r as LongValue).value shr (a as IntValue).value, i.symbolTable()) },
        infixFn("Long", "ushr", "bitCount", "Int", "Long") { i, r, a -> LongValue((r as LongValue).value ushr (a as IntValue).value, i.symbolTable()) },
        infixFn("Long", "and", "other", "Long", "Long") { i, r, a -> LongValue((r as LongValue).value and (a as LongValue).value, i.symbolTable()) },
        infixFn("Long", "or", "other", "Long", "Long") { i, r, a -> LongValue((r as LongValue).value or (a as LongValue).value, i.symbolTable()) },
        infixFn("Long", "xor", "other", "Long", "Long") { i, r, a -> LongValue((r as LongValue).value xor (a as LongValue).value, i.symbolTable()) },
        fn0("Long", "inv", "Long") { i, r -> LongValue((r as LongValue).value.inv(), i.symbolTable()) },
        // UInt
        infixFn("UInt", "shl", "bitCount", "Int", "UInt") { i, r, a -> UIntValue((r as UIntValue).value shl (a as IntValue).value, i.symbolTable()) },
        infixFn("UInt", "shr", "bitCount", "Int", "UInt") { i, r, a -> UIntValue((r as UIntValue).value shr (a as IntValue).value, i.symbolTable()) },
        infixFn("UInt", "and", "other", "UInt", "UInt") { i, r, a -> UIntValue((r as UIntValue).value and (a as UIntValue).value, i.symbolTable()) },
        infixFn("UInt", "or", "other", "UInt", "UInt") { i, r, a -> UIntValue((r as UIntValue).value or (a as UIntValue).value, i.symbolTable()) },
        infixFn("UInt", "xor", "other", "UInt", "UInt") { i, r, a -> UIntValue((r as UIntValue).value xor (a as UIntValue).value, i.symbolTable()) },
        fn0("UInt", "inv", "UInt") { i, r -> UIntValue((r as UIntValue).value.inv(), i.symbolTable()) },
        // ULong
        infixFn("ULong", "shl", "bitCount", "Int", "ULong") { i, r, a -> ULongValue((r as ULongValue).value shl (a as IntValue).value, i.symbolTable()) },
        infixFn("ULong", "shr", "bitCount", "Int", "ULong") { i, r, a -> ULongValue((r as ULongValue).value shr (a as IntValue).value, i.symbolTable()) },
        infixFn("ULong", "and", "other", "ULong", "ULong") { i, r, a -> ULongValue((r as ULongValue).value and (a as ULongValue).value, i.symbolTable()) },
        infixFn("ULong", "or", "other", "ULong", "ULong") { i, r, a -> ULongValue((r as ULongValue).value or (a as ULongValue).value, i.symbolTable()) },
        infixFn("ULong", "xor", "other", "ULong", "ULong") { i, r, a -> ULongValue((r as ULongValue).value xor (a as ULongValue).value, i.symbolTable()) },
        fn0("ULong", "inv", "ULong") { i, r -> ULongValue((r as ULongValue).value.inv(), i.symbolTable()) },
        // UByte
        infixFn("UByte", "and", "other", "UByte", "UByte") { i, r, a -> UByteValue((r as UByteValue).value and (a as UByteValue).value, i.symbolTable()) },
        infixFn("UByte", "or", "other", "UByte", "UByte") { i, r, a -> UByteValue((r as UByteValue).value or (a as UByteValue).value, i.symbolTable()) },
        infixFn("UByte", "xor", "other", "UByte", "UByte") { i, r, a -> UByteValue((r as UByteValue).value xor (a as UByteValue).value, i.symbolTable()) },
        fn0("UByte", "inv", "UByte") { i, r -> UByteValue((r as UByteValue).value.inv(), i.symbolTable()) },
        // UShort
        infixFn("UShort", "and", "other", "UShort", "UShort") { i, r, a -> UShortValue((r as UShortValue).value and (a as UShortValue).value, i.symbolTable()) },
        infixFn("UShort", "or", "other", "UShort", "UShort") { i, r, a -> UShortValue((r as UShortValue).value or (a as UShortValue).value, i.symbolTable()) },
        infixFn("UShort", "xor", "other", "UShort", "UShort") { i, r, a -> UShortValue((r as UShortValue).value xor (a as UShortValue).value, i.symbolTable()) },
        fn0("UShort", "inv", "UShort") { i, r -> UShortValue((r as UShortValue).value.inv(), i.symbolTable()) },
        // Boolean bitwise
        infixFn("Boolean", "and", "other", "Boolean", "Boolean") { i, r, a -> BooleanValue((r as BooleanValue).value and (a as BooleanValue).value, i.symbolTable()) },
        infixFn("Boolean", "or", "other", "Boolean", "Boolean") { i, r, a -> BooleanValue((r as BooleanValue).value or (a as BooleanValue).value, i.symbolTable()) },
        infixFn("Boolean", "xor", "other", "Boolean", "Boolean") { i, r, a -> BooleanValue((r as BooleanValue).value xor (a as BooleanValue).value, i.symbolTable()) },
    )

    // Note: Core.kt already defines Int.toLong, Int.toDouble, Long.toInt, Long.toDouble, Double.toInt, Double.toLong,
    // Double.isFinite, Double.isInfinite, Double.isNaN; Byte.kt already defines Int.toByte, Long.toByte, Byte.toInt,
    // Byte.toLong, Byte.toDouble. Everything else across all 10 numeric types is declared here without duplicates.
    private val conversionAndPredicateFunctions: List<CustomFunctionDefinition> = listOf(
        // Float predicates
        fn0("Float", "isFinite", "Boolean") { i, r -> BooleanValue((r as FloatValue).value.isFinite(), i.symbolTable()) },
        fn0("Float", "isInfinite", "Boolean") { i, r -> BooleanValue((r as FloatValue).value.isInfinite(), i.symbolTable()) },
        fn0("Float", "isNaN", "Boolean") { i, r -> BooleanValue((r as FloatValue).value.isNaN(), i.symbolTable()) },

        // Byte conversions (toInt/toLong/toDouble are in Byte.kt)
        fn0("Byte", "toByte", "Byte") { _, r -> r },
        fn0("Byte", "toShort", "Short") { i, r -> ShortValue((r as ByteValue).value.toShort(), i.symbolTable()) },
        fn0("Byte", "toFloat", "Float") { i, r -> FloatValue((r as ByteValue).value.toFloat(), i.symbolTable()) },
        fn0("Byte", "toUByte", "UByte") { i, r -> UByteValue((r as ByteValue).value.toUByte(), i.symbolTable()) },
        fn0("Byte", "toUShort", "UShort") { i, r -> UShortValue((r as ByteValue).value.toUShort(), i.symbolTable()) },
        fn0("Byte", "toUInt", "UInt") { i, r -> UIntValue((r as ByteValue).value.toUInt(), i.symbolTable()) },
        fn0("Byte", "toULong", "ULong") { i, r -> ULongValue((r as ByteValue).value.toULong(), i.symbolTable()) },

        // Short conversions
        fn0("Short", "toByte", "Byte") { i, r -> ByteValue((r as ShortValue).value.toByte(), i.symbolTable()) },
        fn0("Short", "toShort", "Short") { _, r -> r },
        fn0("Short", "toInt", "Int") { i, r -> IntValue((r as ShortValue).value.toInt(), i.symbolTable()) },
        fn0("Short", "toLong", "Long") { i, r -> LongValue((r as ShortValue).value.toLong(), i.symbolTable()) },
        fn0("Short", "toFloat", "Float") { i, r -> FloatValue((r as ShortValue).value.toFloat(), i.symbolTable()) },
        fn0("Short", "toDouble", "Double") { i, r -> DoubleValue((r as ShortValue).value.toDouble(), i.symbolTable()) },
        fn0("Short", "toUByte", "UByte") { i, r -> UByteValue((r as ShortValue).value.toUByte(), i.symbolTable()) },
        fn0("Short", "toUShort", "UShort") { i, r -> UShortValue((r as ShortValue).value.toUShort(), i.symbolTable()) },
        fn0("Short", "toUInt", "UInt") { i, r -> UIntValue((r as ShortValue).value.toUInt(), i.symbolTable()) },
        fn0("Short", "toULong", "ULong") { i, r -> ULongValue((r as ShortValue).value.toULong(), i.symbolTable()) },

        // Int conversions (toByte is in Byte.kt; toLong/toDouble are in Core.kt)
        fn0("Int", "toShort", "Short") { i, r -> ShortValue((r as IntValue).value.toShort(), i.symbolTable()) },
        fn0("Int", "toInt", "Int") { _, r -> r },
        fn0("Int", "toFloat", "Float") { i, r -> FloatValue((r as IntValue).value.toFloat(), i.symbolTable()) },
        fn0("Int", "toUByte", "UByte") { i, r -> UByteValue((r as IntValue).value.toUByte(), i.symbolTable()) },
        fn0("Int", "toUShort", "UShort") { i, r -> UShortValue((r as IntValue).value.toUShort(), i.symbolTable()) },
        fn0("Int", "toUInt", "UInt") { i, r -> UIntValue((r as IntValue).value.toUInt(), i.symbolTable()) },
        fn0("Int", "toULong", "ULong") { i, r -> ULongValue((r as IntValue).value.toULong(), i.symbolTable()) },
        fn0("Int", "toChar", "Char") { i, r -> CharValue((r as IntValue).value.toChar(), i.symbolTable()) },

        // Long conversions (toByte is in Byte.kt; toInt/toDouble are in Core.kt)
        fn0("Long", "toShort", "Short") { i, r -> ShortValue((r as LongValue).value.toShort(), i.symbolTable()) },
        fn0("Long", "toLong", "Long") { _, r -> r },
        fn0("Long", "toFloat", "Float") { i, r -> FloatValue((r as LongValue).value.toFloat(), i.symbolTable()) },
        fn0("Long", "toUByte", "UByte") { i, r -> UByteValue((r as LongValue).value.toUByte(), i.symbolTable()) },
        fn0("Long", "toUShort", "UShort") { i, r -> UShortValue((r as LongValue).value.toUShort(), i.symbolTable()) },
        fn0("Long", "toUInt", "UInt") { i, r -> UIntValue((r as LongValue).value.toUInt(), i.symbolTable()) },
        fn0("Long", "toULong", "ULong") { i, r -> ULongValue((r as LongValue).value.toULong(), i.symbolTable()) },

        // Float conversions
        fn0("Float", "toInt", "Int") { i, r -> IntValue((r as FloatValue).value.toInt(), i.symbolTable()) },
        fn0("Float", "toLong", "Long") { i, r -> LongValue((r as FloatValue).value.toLong(), i.symbolTable()) },
        fn0("Float", "toFloat", "Float") { _, r -> r },
        fn0("Float", "toDouble", "Double") { i, r -> DoubleValue((r as FloatValue).value.toDouble(), i.symbolTable()) },
        fn0("Float", "toUInt", "UInt") { i, r -> UIntValue((r as FloatValue).value.toUInt(), i.symbolTable()) },
        fn0("Float", "toULong", "ULong") { i, r -> ULongValue((r as FloatValue).value.toULong(), i.symbolTable()) },
        fn0("Float", "toBits", "Int") { i, r -> IntValue((r as FloatValue).value.toBits(), i.symbolTable()) },
        fn0("Float", "toRawBits", "Int") { i, r -> IntValue((r as FloatValue).value.toRawBits(), i.symbolTable()) },

        // Double conversions (toInt/toLong are in Core.kt)
        fn0("Double", "toFloat", "Float") { i, r -> FloatValue((r as DoubleValue).value.toFloat(), i.symbolTable()) },
        fn0("Double", "toDouble", "Double") { _, r -> r },
        fn0("Double", "toUInt", "UInt") { i, r -> UIntValue((r as DoubleValue).value.toUInt(), i.symbolTable()) },
        fn0("Double", "toULong", "ULong") { i, r -> ULongValue((r as DoubleValue).value.toULong(), i.symbolTable()) },
        fn0("Double", "toBits", "Long") { i, r -> LongValue((r as DoubleValue).value.toBits(), i.symbolTable()) },
        fn0("Double", "toRawBits", "Long") { i, r -> LongValue((r as DoubleValue).value.toRawBits(), i.symbolTable()) },

        // UByte conversions
        fn0("UByte", "toByte", "Byte") { i, r -> ByteValue((r as UByteValue).value.toByte(), i.symbolTable()) },
        fn0("UByte", "toShort", "Short") { i, r -> ShortValue((r as UByteValue).value.toShort(), i.symbolTable()) },
        fn0("UByte", "toInt", "Int") { i, r -> IntValue((r as UByteValue).value.toInt(), i.symbolTable()) },
        fn0("UByte", "toLong", "Long") { i, r -> LongValue((r as UByteValue).value.toLong(), i.symbolTable()) },
        fn0("UByte", "toFloat", "Float") { i, r -> FloatValue((r as UByteValue).value.toFloat(), i.symbolTable()) },
        fn0("UByte", "toDouble", "Double") { i, r -> DoubleValue((r as UByteValue).value.toDouble(), i.symbolTable()) },
        fn0("UByte", "toUByte", "UByte") { _, r -> r },
        fn0("UByte", "toUShort", "UShort") { i, r -> UShortValue((r as UByteValue).value.toUShort(), i.symbolTable()) },
        fn0("UByte", "toUInt", "UInt") { i, r -> UIntValue((r as UByteValue).value.toUInt(), i.symbolTable()) },
        fn0("UByte", "toULong", "ULong") { i, r -> ULongValue((r as UByteValue).value.toULong(), i.symbolTable()) },

        // UShort conversions
        fn0("UShort", "toByte", "Byte") { i, r -> ByteValue((r as UShortValue).value.toByte(), i.symbolTable()) },
        fn0("UShort", "toShort", "Short") { i, r -> ShortValue((r as UShortValue).value.toShort(), i.symbolTable()) },
        fn0("UShort", "toInt", "Int") { i, r -> IntValue((r as UShortValue).value.toInt(), i.symbolTable()) },
        fn0("UShort", "toLong", "Long") { i, r -> LongValue((r as UShortValue).value.toLong(), i.symbolTable()) },
        fn0("UShort", "toFloat", "Float") { i, r -> FloatValue((r as UShortValue).value.toFloat(), i.symbolTable()) },
        fn0("UShort", "toDouble", "Double") { i, r -> DoubleValue((r as UShortValue).value.toDouble(), i.symbolTable()) },
        fn0("UShort", "toUByte", "UByte") { i, r -> UByteValue((r as UShortValue).value.toUByte(), i.symbolTable()) },
        fn0("UShort", "toUShort", "UShort") { _, r -> r },
        fn0("UShort", "toUInt", "UInt") { i, r -> UIntValue((r as UShortValue).value.toUInt(), i.symbolTable()) },
        fn0("UShort", "toULong", "ULong") { i, r -> ULongValue((r as UShortValue).value.toULong(), i.symbolTable()) },

        // UInt conversions
        fn0("UInt", "toByte", "Byte") { i, r -> ByteValue((r as UIntValue).value.toByte(), i.symbolTable()) },
        fn0("UInt", "toShort", "Short") { i, r -> ShortValue((r as UIntValue).value.toShort(), i.symbolTable()) },
        fn0("UInt", "toInt", "Int") { i, r -> IntValue((r as UIntValue).value.toInt(), i.symbolTable()) },
        fn0("UInt", "toLong", "Long") { i, r -> LongValue((r as UIntValue).value.toLong(), i.symbolTable()) },
        fn0("UInt", "toFloat", "Float") { i, r -> FloatValue((r as UIntValue).value.toFloat(), i.symbolTable()) },
        fn0("UInt", "toDouble", "Double") { i, r -> DoubleValue((r as UIntValue).value.toDouble(), i.symbolTable()) },
        fn0("UInt", "toUByte", "UByte") { i, r -> UByteValue((r as UIntValue).value.toUByte(), i.symbolTable()) },
        fn0("UInt", "toUShort", "UShort") { i, r -> UShortValue((r as UIntValue).value.toUShort(), i.symbolTable()) },
        fn0("UInt", "toUInt", "UInt") { _, r -> r },
        fn0("UInt", "toULong", "ULong") { i, r -> ULongValue((r as UIntValue).value.toULong(), i.symbolTable()) },

        // ULong conversions
        fn0("ULong", "toByte", "Byte") { i, r -> ByteValue((r as ULongValue).value.toByte(), i.symbolTable()) },
        fn0("ULong", "toShort", "Short") { i, r -> ShortValue((r as ULongValue).value.toShort(), i.symbolTable()) },
        fn0("ULong", "toInt", "Int") { i, r -> IntValue((r as ULongValue).value.toInt(), i.symbolTable()) },
        fn0("ULong", "toLong", "Long") { i, r -> LongValue((r as ULongValue).value.toLong(), i.symbolTable()) },
        fn0("ULong", "toFloat", "Float") { i, r -> FloatValue((r as ULongValue).value.toFloat(), i.symbolTable()) },
        fn0("ULong", "toDouble", "Double") { i, r -> DoubleValue((r as ULongValue).value.toDouble(), i.symbolTable()) },
        fn0("ULong", "toUByte", "UByte") { i, r -> UByteValue((r as ULongValue).value.toUByte(), i.symbolTable()) },
        fn0("ULong", "toUShort", "UShort") { i, r -> UShortValue((r as ULongValue).value.toUShort(), i.symbolTable()) },
        fn0("ULong", "toUInt", "UInt") { i, r -> UIntValue((r as ULongValue).value.toUInt(), i.symbolTable()) },
        fn0("ULong", "toULong", "ULong") { _, r -> r },
    )

    override val functions: List<CustomFunctionDefinition> =
        bitwiseAndShiftFunctions + conversionAndPredicateFunctions
}
