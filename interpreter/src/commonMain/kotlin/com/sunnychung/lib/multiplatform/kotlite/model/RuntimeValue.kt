package com.sunnychung.lib.multiplatform.kotlite.model

import com.sunnychung.lib.multiplatform.kotlite.Interpreter

sealed interface RuntimeValue {
    fun type(): DataType

    fun convertToString(isCallCustomFunction: Boolean): String = convertToString()
    fun convertToString(): String
}
//data class RuntimeValue(val type: DataType, val value: Any?)

data object UnitValue : RuntimeValue {
    override fun type() = UnitType()

    override fun convertToString() = "Unit"
}
data object NullValue : RuntimeValue {
    override fun type() = NothingType(isNullable = true)

    override fun convertToString() = "null"
}

class BooleanValue(val value: Boolean, symbolTable: SymbolTable) : PrimitiveValue(symbolTable) {

    override fun primitiveType(rootSymbolTable: SymbolTable) = rootSymbolTable.BooleanType
    override fun convertToString() = value.toString()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BooleanValue) return false

        if (value != other.value) return false

        return true
    }

    override fun hashCode(): Int {
        return value.hashCode()
    }
}

/** A number; [literal] is where the source writes it, when it is a literal and not computed. */
class LongValue(override val value: Long, symbolTable: SymbolTable, val literal: SourcePosition? = null) : NumberValue<Long>, PrimitiveValue(symbolTable) {

    override fun primitiveType(rootSymbolTable: SymbolTable) = rootSymbolTable.LongType
    override fun convertToString() = value.toString()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LongValue) return false

        if (value != other.value) return false

        return true
    }

    override fun hashCode(): Int {
        return value.hashCode()
    }
}

class ByteValue(override val value: Byte, symbolTable: SymbolTable) : NumberValue<Byte>, PrimitiveValue(symbolTable) {

    override fun primitiveType(rootSymbolTable: SymbolTable) = rootSymbolTable.ByteType
    override fun convertToString() = value.toString()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ByteValue) return false

        if (value != other.value) return false

        return true
    }

    override fun hashCode(): Int {
        return value.hashCode()
    }
}

class ShortValue(override val value: Short, symbolTable: SymbolTable) : NumberValue<Short>, PrimitiveValue(symbolTable) {

    override fun primitiveType(rootSymbolTable: SymbolTable) = rootSymbolTable.ShortType
    override fun convertToString() = value.toString()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ShortValue) return false
        return value == other.value
    }

    override fun hashCode(): Int = value.hashCode()
}

/** A 32-bit IEEE 754 float; [literal] is where the source writes it, when it is a literal and not computed. */
class FloatValue(override val value: Float, symbolTable: SymbolTable, val literal: SourcePosition? = null) : NumberValue<Float>, PrimitiveValue(symbolTable) {

    override fun primitiveType(rootSymbolTable: SymbolTable) = rootSymbolTable.FloatType
    override fun convertToString() = value.toString()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FloatValue) return false
        return value.toBits() == other.value.toBits()
    }

    override fun hashCode(): Int = value.toBits().hashCode()
}

class UByteValue(override val value: UByte, symbolTable: SymbolTable) : UnsignedNumberValue<UByte>, PrimitiveValue(symbolTable) {

    override fun primitiveType(rootSymbolTable: SymbolTable) = rootSymbolTable.UByteType
    override fun toULongValue(): ULong = value.toULong()
    override fun toUIntValue(): UInt = value.toUInt()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is UByteValue) return false
        return value == other.value
    }

    override fun hashCode(): Int = value.hashCode()
}

class UShortValue(override val value: UShort, symbolTable: SymbolTable) : UnsignedNumberValue<UShort>, PrimitiveValue(symbolTable) {

    override fun primitiveType(rootSymbolTable: SymbolTable) = rootSymbolTable.UShortType
    override fun toULongValue(): ULong = value.toULong()
    override fun toUIntValue(): UInt = value.toUInt()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is UShortValue) return false
        return value == other.value
    }

    override fun hashCode(): Int = value.hashCode()
}

/** An unsigned 32-bit integer; [literal] is where the source writes it, when it is a literal and not computed. */
class UIntValue(override val value: UInt, symbolTable: SymbolTable, val literal: SourcePosition? = null) : UnsignedNumberValue<UInt>, PrimitiveValue(symbolTable) {

    override fun primitiveType(rootSymbolTable: SymbolTable) = rootSymbolTable.UIntType
    override fun toULongValue(): ULong = value.toULong()
    override fun toUIntValue(): UInt = value

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is UIntValue) return false
        return value == other.value
    }

    override fun hashCode(): Int = value.hashCode()
}

/** An unsigned 64-bit integer; [literal] is where the source writes it, when it is a literal and not computed. */
class ULongValue(override val value: ULong, symbolTable: SymbolTable, val literal: SourcePosition? = null) : UnsignedNumberValue<ULong>, PrimitiveValue(symbolTable) {

    override fun primitiveType(rootSymbolTable: SymbolTable) = rootSymbolTable.ULongType
    override fun toULongValue(): ULong = value
    override fun toUIntValue(): UInt = value.toUInt()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ULongValue) return false
        return value == other.value
    }

    override fun hashCode(): Int = value.hashCode()
}

class StringValue(override val value: String, symbolTable: SymbolTable) : ComparableRuntimeValueHolder<String, String>, PrimitiveValue(symbolTable) {

    override fun primitiveType(rootSymbolTable: SymbolTable) = rootSymbolTable.StringType
    override fun convertToString() = value
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is StringValue) return false

        if (value != other.value) return false

        return true
    }

    override fun hashCode(): Int {
        return value.hashCode()
    }
}

class CharValue(override val value: Char, symbolTable: SymbolTable) : ComparableRuntimeValueHolder<Char, Char>, PrimitiveValue(symbolTable) {

    override fun primitiveType(rootSymbolTable: SymbolTable) = rootSymbolTable.CharType
    override fun convertToString() = value.toString()
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CharValue) return false

        if (value != other.value) return false

        return true
    }

    override fun hashCode(): Int {
        return value.hashCode()
    }
}

class LambdaValue(val value: LambdaLiteralNode, private val resolvedType: FunctionType, val symbolRefs: SymbolTable, internal val interpreter: Interpreter) : RuntimeValue {
    internal val runHandle: RunHandle = interpreter.runHandle

    override fun type() = resolvedType

    override fun convertToString() = "Lambda()"

    fun execute(arguments: Array<RuntimeValue?>): RuntimeValue =
        interpreter.runReentry(runHandle, value.position) {
            interpreter.evalFunctionCall(
                arguments = arguments,
                typeArguments = emptyArray(),
                callPosition = value.position,
                functionNode = value,
                extraScopeParameters = emptyMap(),
                extraTypeResolutions = emptyList(),
                extraSymbols = symbolRefs,
            ).result
        }

    fun execute(arguments: Array<RuntimeValue?>, receiver: RuntimeValue): RuntimeValue =
        interpreter.runReentry(runHandle, value.position) {
            interpreter.evalClassMemberAnyFunctionCall(
                position = value.position,
                subject = receiver,
                function = value,
                arguments = arguments,
                typeArguments = emptyArray(),
                extraSymbols = symbolRefs,
            )
        }
}

internal fun findType(typeName: String, value1: RuntimeValue, value2: RuntimeValue): ObjectType {
    val type = if (value1.type().name == typeName) {
        value1.type()
    } else if (value2.type().name == typeName) {
        value2.type()
    } else {
        throw RuntimeException("Type $typeName not found")
    }
    return type as ObjectType
}
