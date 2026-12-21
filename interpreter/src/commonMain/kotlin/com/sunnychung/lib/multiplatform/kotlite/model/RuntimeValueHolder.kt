package com.sunnychung.lib.multiplatform.kotlite.model

import com.sunnychung.lib.multiplatform.kotlite.Interpreter

/**
 * Its main use cases are to allow mutations to member properties of nested class instances and in lambdas.
 */
interface RuntimeValueAccessor {
    val type: DataType

    fun assign(interpreter: Interpreter? = null, value: RuntimeValue)
    fun read(interpreter: Interpreter? = null): RuntimeValue
}

class RuntimeValueHolder(
    override val type: DataType,
    val isMutable: Boolean,
    value: RuntimeValue? = null,
    val isLateinit: Boolean = false,
    val propertyName: String = "",
) : RuntimeValueAccessor {
    internal var value: RuntimeValue? = null

    init {
        if (value != null) {
            assign(value = value)
        }
    }

    override fun assign(interpreter: Interpreter?, value: RuntimeValue) {
        if (!isMutable && this.value != null) {
            throw RuntimeException("val cannot be reassigned")
        }
        val valueType = value.type()
        if (type !== valueType && !type.isCastableFrom(valueType) && type != valueType) {
            throw RuntimeException("Type ${valueType.descriptiveName} cannot be casted to ${type.descriptiveName}")
        }
        this.value = value
    }

    override fun read(interpreter: Interpreter?): RuntimeValue {
        val current = value
        if (current == null) {
            if (isLateinit) {
                throw IllegalStateException("lateinit property `$propertyName` has not been initialized")
            }
            if (propertyName.isNotEmpty()) {
                throw IllegalStateException("`$propertyName` has no value yet: give it one before reading it")
            }
            throw IllegalStateException("Property has not been initialized")
        }
        return current
    }

    override fun toString(): String = value.toString()
}

/**
 * For class members with custom accessors
 */
class RuntimeValueDelegate(override val type: DataType, val reader: ((Interpreter?) -> RuntimeValue)?, val writer: ((Interpreter?, RuntimeValue) -> Unit)?) : RuntimeValueAccessor {
    override fun assign(interpreter: Interpreter?, value: RuntimeValue) {
        if (writer == null) throw RuntimeException("Setter is not defined")
        writer!!(interpreter, value)
    }

    override fun read(interpreter: Interpreter?): RuntimeValue {
        if (reader == null) throw RuntimeException("Getter is not defined")
        return reader!!(interpreter)
    }
}
