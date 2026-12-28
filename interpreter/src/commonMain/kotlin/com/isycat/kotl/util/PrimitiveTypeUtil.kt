package com.isycat.kotl.util

import com.isycat.kotl.model.BooleanValue
import com.isycat.kotl.model.ByteValue
import com.isycat.kotl.model.CharValue
import com.isycat.kotl.model.DataType
import com.isycat.kotl.model.DoubleValue
import com.isycat.kotl.model.FloatValue
import com.isycat.kotl.model.IntValue
import com.isycat.kotl.model.LongValue
import com.isycat.kotl.model.PrimitiveTypeName
import com.isycat.kotl.model.RuntimeValue
import com.isycat.kotl.model.ShortValue
import com.isycat.kotl.model.StringValue
import com.isycat.kotl.model.SymbolTable
import com.isycat.kotl.model.UByteValue
import com.isycat.kotl.model.UIntValue
import com.isycat.kotl.model.ULongValue
import com.isycat.kotl.model.UShortValue

fun wrapPrimitiveValueAsRuntimeValue(value: Any?, type: DataType, symbolTable: SymbolTable) =
    when {
        type isPrimitiveTypeOf PrimitiveTypeName.Int -> symbolTable.intValue(value as Int)
        type isPrimitiveTypeOf PrimitiveTypeName.Long -> symbolTable.longValue(value as Long)
        type isPrimitiveTypeOf PrimitiveTypeName.Float -> FloatValue(value as Float, symbolTable)
        type isPrimitiveTypeOf PrimitiveTypeName.Double -> DoubleValue(value as Double, symbolTable)
        type isPrimitiveTypeOf PrimitiveTypeName.Char -> symbolTable.charValue(value as Char)
        type isPrimitiveTypeOf PrimitiveTypeName.Byte -> ByteValue(value as Byte, symbolTable)
        type isPrimitiveTypeOf PrimitiveTypeName.Short -> ShortValue(value as Short, symbolTable)
        type isPrimitiveTypeOf PrimitiveTypeName.UByte -> UByteValue(value as UByte, symbolTable)
        type isPrimitiveTypeOf PrimitiveTypeName.UShort -> UShortValue(value as UShort, symbolTable)
        type isPrimitiveTypeOf PrimitiveTypeName.UInt -> UIntValue(value as UInt, symbolTable)
        type isPrimitiveTypeOf PrimitiveTypeName.ULong -> ULongValue(value as ULong, symbolTable)
        type isPrimitiveTypeOf PrimitiveTypeName.Boolean -> symbolTable.booleanValue(value as Boolean)
        type isPrimitiveTypeOf PrimitiveTypeName.String -> StringValue(value as String, symbolTable)
        else -> value as RuntimeValue
    }
