package com.isycat.kotl.stdlib

import com.isycat.kotl.Interpreter
import com.isycat.kotl.model.CustomFunctionDefinition
import com.isycat.kotl.model.CustomFunctionParameter
import com.isycat.kotl.model.ExtensionProperty
import com.isycat.kotl.model.FunctionModifier
import com.isycat.kotl.model.GlobalProperty
import com.isycat.kotl.model.LibraryModule
import com.isycat.kotl.model.ProvidedClassDefinition
import com.isycat.kotl.model.SourcePosition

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
        getter: (Interpreter) -> Any?,
    ) = ExtensionProperty(
        declaredName = name,
        receiver = "$receiver.Companion",
        type = type,
        getter = { interpreter, _, _ -> getter(interpreter) },
    )

    override val properties: List<ExtensionProperty> = listOf(
        // Byte.Companion
        companionProp("Byte", "MIN_VALUE", "Byte") { Byte.MIN_VALUE },
        companionProp("Byte", "MAX_VALUE", "Byte") { Byte.MAX_VALUE },
        companionProp("Byte", "SIZE_BYTES", "Int") { Byte.SIZE_BYTES },
        companionProp("Byte", "SIZE_BITS", "Int") { Byte.SIZE_BITS },
        // Short.Companion
        companionProp("Short", "MIN_VALUE", "Short") { Short.MIN_VALUE },
        companionProp("Short", "MAX_VALUE", "Short") { Short.MAX_VALUE },
        companionProp("Short", "SIZE_BYTES", "Int") { Short.SIZE_BYTES },
        companionProp("Short", "SIZE_BITS", "Int") { Short.SIZE_BITS },
        // Int.Companion
        companionProp("Int", "MIN_VALUE", "Int") { Int.MIN_VALUE },
        companionProp("Int", "MAX_VALUE", "Int") { Int.MAX_VALUE },
        companionProp("Int", "SIZE_BYTES", "Int") { Int.SIZE_BYTES },
        companionProp("Int", "SIZE_BITS", "Int") { Int.SIZE_BITS },
        // Long.Companion
        companionProp("Long", "MIN_VALUE", "Long") { Long.MIN_VALUE },
        companionProp("Long", "MAX_VALUE", "Long") { Long.MAX_VALUE },
        companionProp("Long", "SIZE_BYTES", "Int") { Long.SIZE_BYTES },
        companionProp("Long", "SIZE_BITS", "Int") { Long.SIZE_BITS },
        // Float.Companion
        companionProp("Float", "MIN_VALUE", "Float") { Float.MIN_VALUE },
        companionProp("Float", "MAX_VALUE", "Float") { Float.MAX_VALUE },
        companionProp("Float", "POSITIVE_INFINITY", "Float") { Float.POSITIVE_INFINITY },
        companionProp("Float", "NEGATIVE_INFINITY", "Float") { Float.NEGATIVE_INFINITY },
        companionProp("Float", "NaN", "Float") { Float.NaN },
        companionProp("Float", "SIZE_BYTES", "Int") { Float.SIZE_BYTES },
        companionProp("Float", "SIZE_BITS", "Int") { Float.SIZE_BITS },
        // Double.Companion
        companionProp("Double", "MIN_VALUE", "Double") { Double.MIN_VALUE },
        companionProp("Double", "MAX_VALUE", "Double") { Double.MAX_VALUE },
        companionProp("Double", "POSITIVE_INFINITY", "Double") { Double.POSITIVE_INFINITY },
        companionProp("Double", "NEGATIVE_INFINITY", "Double") { Double.NEGATIVE_INFINITY },
        companionProp("Double", "NaN", "Double") { Double.NaN },
        companionProp("Double", "SIZE_BYTES", "Int") { Double.SIZE_BYTES },
        companionProp("Double", "SIZE_BITS", "Int") { Double.SIZE_BITS },
        // UByte.Companion
        companionProp("UByte", "MIN_VALUE", "UByte") { UByte.MIN_VALUE },
        companionProp("UByte", "MAX_VALUE", "UByte") { UByte.MAX_VALUE },
        companionProp("UByte", "SIZE_BYTES", "Int") { UByte.SIZE_BYTES },
        companionProp("UByte", "SIZE_BITS", "Int") { UByte.SIZE_BITS },
        // UShort.Companion
        companionProp("UShort", "MIN_VALUE", "UShort") { UShort.MIN_VALUE },
        companionProp("UShort", "MAX_VALUE", "UShort") { UShort.MAX_VALUE },
        companionProp("UShort", "SIZE_BYTES", "Int") { UShort.SIZE_BYTES },
        companionProp("UShort", "SIZE_BITS", "Int") { UShort.SIZE_BITS },
        // UInt.Companion
        companionProp("UInt", "MIN_VALUE", "UInt") { UInt.MIN_VALUE },
        companionProp("UInt", "MAX_VALUE", "UInt") { UInt.MAX_VALUE },
        companionProp("UInt", "SIZE_BYTES", "Int") { UInt.SIZE_BYTES },
        companionProp("UInt", "SIZE_BITS", "Int") { UInt.SIZE_BITS },
        // ULong.Companion
        companionProp("ULong", "MIN_VALUE", "ULong") { ULong.MIN_VALUE },
        companionProp("ULong", "MAX_VALUE", "ULong") { ULong.MAX_VALUE },
        companionProp("ULong", "SIZE_BYTES", "Int") { ULong.SIZE_BYTES },
        companionProp("ULong", "SIZE_BITS", "Int") { ULong.SIZE_BITS },
        // Char.code
        ExtensionProperty(
            declaredName = "code",
            receiver = "Char",
            type = "Int",
            getter = { _, receiver, _ -> (receiver as Char).code },
        ),
    )

    private fun fn0(
        receiver: String,
        name: String,
        returnType: String,
        body: (Any?) -> Any?,
    ) = CustomFunctionDefinition(
        receiverType = receiver,
        functionName = name,
        returnType = returnType,
        parameterTypes = emptyList(),
        executable = { _, receiverVal, _, _ -> body(receiverVal) },
        position = NUMBERS_POS,
    )

    private fun infixFn(
        receiver: String,
        name: String,
        paramName: String,
        paramType: String,
        returnType: String,
        body: (Any?, Any?) -> Any?,
    ) = CustomFunctionDefinition(
        receiverType = receiver,
        functionName = name,
        returnType = returnType,
        parameterTypes = listOf(CustomFunctionParameter(paramName, paramType)),
        modifiers = setOf(FunctionModifier.infix),
        executable = { _, receiverVal, args, _ -> body(receiverVal, args[0]) },
        position = NUMBERS_POS,
    )

    private val bitwiseAndShiftFunctions: List<CustomFunctionDefinition> = listOf(
        // Int
        infixFn("Int", "shl", "bitCount", "Int", "Int") { r, a -> (r as Int) shl (a as Int) },
        infixFn("Int", "shr", "bitCount", "Int", "Int") { r, a -> (r as Int) shr (a as Int) },
        infixFn("Int", "ushr", "bitCount", "Int", "Int") { r, a -> (r as Int) ushr (a as Int) },
        infixFn("Int", "and", "other", "Int", "Int") { r, a -> (r as Int) and (a as Int) },
        infixFn("Int", "or", "other", "Int", "Int") { r, a -> (r as Int) or (a as Int) },
        infixFn("Int", "xor", "other", "Int", "Int") { r, a -> (r as Int) xor (a as Int) },
        fn0("Int", "inv", "Int") { r -> (r as Int).inv() },
        // Long
        infixFn("Long", "shl", "bitCount", "Int", "Long") { r, a -> (r as Long) shl (a as Int) },
        infixFn("Long", "shr", "bitCount", "Int", "Long") { r, a -> (r as Long) shr (a as Int) },
        infixFn("Long", "ushr", "bitCount", "Int", "Long") { r, a -> (r as Long) ushr (a as Int) },
        infixFn("Long", "and", "other", "Long", "Long") { r, a -> (r as Long) and (a as Long) },
        infixFn("Long", "or", "other", "Long", "Long") { r, a -> (r as Long) or (a as Long) },
        infixFn("Long", "xor", "other", "Long", "Long") { r, a -> (r as Long) xor (a as Long) },
        fn0("Long", "inv", "Long") { r -> (r as Long).inv() },
        // UInt
        infixFn("UInt", "shl", "bitCount", "Int", "UInt") { r, a -> (r as UInt) shl (a as Int) },
        infixFn("UInt", "shr", "bitCount", "Int", "UInt") { r, a -> (r as UInt) shr (a as Int) },
        infixFn("UInt", "and", "other", "UInt", "UInt") { r, a -> (r as UInt) and (a as UInt) },
        infixFn("UInt", "or", "other", "UInt", "UInt") { r, a -> (r as UInt) or (a as UInt) },
        infixFn("UInt", "xor", "other", "UInt", "UInt") { r, a -> (r as UInt) xor (a as UInt) },
        fn0("UInt", "inv", "UInt") { r -> (r as UInt).inv() },
        // ULong
        infixFn("ULong", "shl", "bitCount", "Int", "ULong") { r, a -> (r as ULong) shl (a as Int) },
        infixFn("ULong", "shr", "bitCount", "Int", "ULong") { r, a -> (r as ULong) shr (a as Int) },
        infixFn("ULong", "and", "other", "ULong", "ULong") { r, a -> (r as ULong) and (a as ULong) },
        infixFn("ULong", "or", "other", "ULong", "ULong") { r, a -> (r as ULong) or (a as ULong) },
        infixFn("ULong", "xor", "other", "ULong", "ULong") { r, a -> (r as ULong) xor (a as ULong) },
        fn0("ULong", "inv", "ULong") { r -> (r as ULong).inv() },
        // UByte
        infixFn("UByte", "and", "other", "UByte", "UByte") { r, a -> (r as UByte) and (a as UByte) },
        infixFn("UByte", "or", "other", "UByte", "UByte") { r, a -> (r as UByte) or (a as UByte) },
        infixFn("UByte", "xor", "other", "UByte", "UByte") { r, a -> (r as UByte) xor (a as UByte) },
        fn0("UByte", "inv", "UByte") { r -> (r as UByte).inv() },
        // UShort
        infixFn("UShort", "and", "other", "UShort", "UShort") { r, a -> (r as UShort) and (a as UShort) },
        infixFn("UShort", "or", "other", "UShort", "UShort") { r, a -> (r as UShort) or (a as UShort) },
        infixFn("UShort", "xor", "other", "UShort", "UShort") { r, a -> (r as UShort) xor (a as UShort) },
        fn0("UShort", "inv", "UShort") { r -> (r as UShort).inv() },
        // Boolean bitwise
        infixFn("Boolean", "and", "other", "Boolean", "Boolean") { r, a -> (r as Boolean) and (a as Boolean) },
        infixFn("Boolean", "or", "other", "Boolean", "Boolean") { r, a -> (r as Boolean) or (a as Boolean) },
        infixFn("Boolean", "xor", "other", "Boolean", "Boolean") { r, a -> (r as Boolean) xor (a as Boolean) },
    )

    // Note: Core.kt already defines Int.toLong, Int.toDouble, Long.toInt, Long.toDouble, Double.toInt, Double.toLong,
    // Double.isFinite, Double.isInfinite, Double.isNaN; Byte.kt already defines Int.toByte, Long.toByte, Byte.toInt,
    // Byte.toLong, Byte.toDouble. Everything else across all 10 numeric types is declared here without duplicates.
    private val conversionAndPredicateFunctions: List<CustomFunctionDefinition> = listOf(
        // Float predicates
        fn0("Float", "isFinite", "Boolean") { r -> (r as Float).isFinite() },
        fn0("Float", "isInfinite", "Boolean") { r -> (r as Float).isInfinite() },
        fn0("Float", "isNaN", "Boolean") { r -> (r as Float).isNaN() },

        // Byte conversions (toInt/toLong/toDouble are in Byte.kt)
        fn0("Byte", "toByte", "Byte") { r -> r },
        fn0("Byte", "toShort", "Short") { r -> (r as Byte).toShort() },
        fn0("Byte", "toFloat", "Float") { r -> (r as Byte).toFloat() },
        fn0("Byte", "toUByte", "UByte") { r -> (r as Byte).toUByte() },
        fn0("Byte", "toUShort", "UShort") { r -> (r as Byte).toUShort() },
        fn0("Byte", "toUInt", "UInt") { r -> (r as Byte).toUInt() },
        fn0("Byte", "toULong", "ULong") { r -> (r as Byte).toULong() },

        // Short conversions
        fn0("Short", "toByte", "Byte") { r -> (r as Short).toByte() },
        fn0("Short", "toShort", "Short") { r -> r },
        fn0("Short", "toInt", "Int") { r -> (r as Short).toInt() },
        fn0("Short", "toLong", "Long") { r -> (r as Short).toLong() },
        fn0("Short", "toFloat", "Float") { r -> (r as Short).toFloat() },
        fn0("Short", "toDouble", "Double") { r -> (r as Short).toDouble() },
        fn0("Short", "toUByte", "UByte") { r -> (r as Short).toUByte() },
        fn0("Short", "toUShort", "UShort") { r -> (r as Short).toUShort() },
        fn0("Short", "toUInt", "UInt") { r -> (r as Short).toUInt() },
        fn0("Short", "toULong", "ULong") { r -> (r as Short).toULong() },

        // Int conversions (toByte is in Byte.kt; toLong/toDouble are in Core.kt)
        fn0("Int", "toShort", "Short") { r -> (r as Int).toShort() },
        fn0("Int", "toInt", "Int") { r -> r },
        fn0("Int", "toFloat", "Float") { r -> (r as Int).toFloat() },
        fn0("Int", "toUByte", "UByte") { r -> (r as Int).toUByte() },
        fn0("Int", "toUShort", "UShort") { r -> (r as Int).toUShort() },
        fn0("Int", "toUInt", "UInt") { r -> (r as Int).toUInt() },
        fn0("Int", "toULong", "ULong") { r -> (r as Int).toULong() },
        fn0("Int", "toChar", "Char") { r -> (r as Int).toChar() },

        // Long conversions (toByte is in Byte.kt; toInt/toDouble are in Core.kt)
        fn0("Long", "toShort", "Short") { r -> (r as Long).toShort() },
        fn0("Long", "toLong", "Long") { r -> r },
        fn0("Long", "toFloat", "Float") { r -> (r as Long).toFloat() },
        fn0("Long", "toUByte", "UByte") { r -> (r as Long).toUByte() },
        fn0("Long", "toUShort", "UShort") { r -> (r as Long).toUShort() },
        fn0("Long", "toUInt", "UInt") { r -> (r as Long).toUInt() },
        fn0("Long", "toULong", "ULong") { r -> (r as Long).toULong() },

        // Float conversions
        fn0("Float", "toInt", "Int") { r -> (r as Float).toInt() },
        fn0("Float", "toLong", "Long") { r -> (r as Float).toLong() },
        fn0("Float", "toFloat", "Float") { r -> r },
        fn0("Float", "toDouble", "Double") { r -> (r as Float).toDouble() },
        fn0("Float", "toUInt", "UInt") { r -> (r as Float).toUInt() },
        fn0("Float", "toULong", "ULong") { r -> (r as Float).toULong() },
        fn0("Float", "toBits", "Int") { r -> (r as Float).toBits() },
        fn0("Float", "toRawBits", "Int") { r -> (r as Float).toRawBits() },

        // Double conversions (toInt/toLong are in Core.kt)
        fn0("Double", "toFloat", "Float") { r -> (r as Double).toFloat() },
        fn0("Double", "toDouble", "Double") { r -> r },
        fn0("Double", "toUInt", "UInt") { r -> (r as Double).toUInt() },
        fn0("Double", "toULong", "ULong") { r -> (r as Double).toULong() },
        fn0("Double", "toBits", "Long") { r -> (r as Double).toBits() },
        fn0("Double", "toRawBits", "Long") { r -> (r as Double).toRawBits() },

        // UByte conversions
        fn0("UByte", "toByte", "Byte") { r -> (r as UByte).toByte() },
        fn0("UByte", "toShort", "Short") { r -> (r as UByte).toShort() },
        fn0("UByte", "toInt", "Int") { r -> (r as UByte).toInt() },
        fn0("UByte", "toLong", "Long") { r -> (r as UByte).toLong() },
        fn0("UByte", "toFloat", "Float") { r -> (r as UByte).toFloat() },
        fn0("UByte", "toDouble", "Double") { r -> (r as UByte).toDouble() },
        fn0("UByte", "toUByte", "UByte") { r -> r },
        fn0("UByte", "toUShort", "UShort") { r -> (r as UByte).toUShort() },
        fn0("UByte", "toUInt", "UInt") { r -> (r as UByte).toUInt() },
        fn0("UByte", "toULong", "ULong") { r -> (r as UByte).toULong() },

        // UShort conversions
        fn0("UShort", "toByte", "Byte") { r -> (r as UShort).toByte() },
        fn0("UShort", "toShort", "Short") { r -> (r as UShort).toShort() },
        fn0("UShort", "toInt", "Int") { r -> (r as UShort).toInt() },
        fn0("UShort", "toLong", "Long") { r -> (r as UShort).toLong() },
        fn0("UShort", "toFloat", "Float") { r -> (r as UShort).toFloat() },
        fn0("UShort", "toDouble", "Double") { r -> (r as UShort).toDouble() },
        fn0("UShort", "toUByte", "UByte") { r -> (r as UShort).toUByte() },
        fn0("UShort", "toUShort", "UShort") { r -> r },
        fn0("UShort", "toUInt", "UInt") { r -> (r as UShort).toUInt() },
        fn0("UShort", "toULong", "ULong") { r -> (r as UShort).toULong() },

        // UInt conversions
        fn0("UInt", "toByte", "Byte") { r -> (r as UInt).toByte() },
        fn0("UInt", "toShort", "Short") { r -> (r as UInt).toShort() },
        fn0("UInt", "toInt", "Int") { r -> (r as UInt).toInt() },
        fn0("UInt", "toLong", "Long") { r -> (r as UInt).toLong() },
        fn0("UInt", "toFloat", "Float") { r -> (r as UInt).toFloat() },
        fn0("UInt", "toDouble", "Double") { r -> (r as UInt).toDouble() },
        fn0("UInt", "toUByte", "UByte") { r -> (r as UInt).toUByte() },
        fn0("UInt", "toUShort", "UShort") { r -> (r as UInt).toUShort() },
        fn0("UInt", "toUInt", "UInt") { r -> r },
        fn0("UInt", "toULong", "ULong") { r -> (r as UInt).toULong() },

        // ULong conversions
        fn0("ULong", "toByte", "Byte") { r -> (r as ULong).toByte() },
        fn0("ULong", "toShort", "Short") { r -> (r as ULong).toShort() },
        fn0("ULong", "toInt", "Int") { r -> (r as ULong).toInt() },
        fn0("ULong", "toLong", "Long") { r -> (r as ULong).toLong() },
        fn0("ULong", "toFloat", "Float") { r -> (r as ULong).toFloat() },
        fn0("ULong", "toDouble", "Double") { r -> (r as ULong).toDouble() },
        fn0("ULong", "toUByte", "UByte") { r -> (r as ULong).toUByte() },
        fn0("ULong", "toUShort", "UShort") { r -> (r as ULong).toUShort() },
        fn0("ULong", "toUInt", "UInt") { r -> (r as ULong).toUInt() },
        fn0("ULong", "toULong", "ULong") { r -> r },
    )

    override val functions: List<CustomFunctionDefinition> =
        bitwiseAndShiftFunctions + conversionAndPredicateFunctions
}
