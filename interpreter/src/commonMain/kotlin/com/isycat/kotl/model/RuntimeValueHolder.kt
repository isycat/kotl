package com.isycat.kotl.model

import com.isycat.kotl.Interpreter

/**
 * Its main use cases are to allow mutations to member properties of nested class instances and in lambdas.
 */
interface RuntimeValueAccessor {
    val type: DataType

    fun assign(interpreter: Interpreter? = null, value: Any?)
    fun read(interpreter: Interpreter? = null): Any?
}

class RuntimeValueHolder(
    override val type: DataType,
    val isMutable: Boolean,
    value: Any? = UninitializedValue,
    val isLateinit: Boolean = false,
    val propertyName: String = "",
) : RuntimeValueAccessor {
    internal var value: Any? = UninitializedValue

    init {
        if (value !== UninitializedValue) {
            assign(value = value)
        }
    }

    override fun assign(interpreter: Interpreter?, value: Any?) {
        if (!isMutable && this.value !== UninitializedValue) {
            throw RuntimeException("val cannot be reassigned")
        }
        if (!isValueCompatibleWithType(value, type)) {
            throw RuntimeException("Type ${describeValueType(value)} cannot be casted to ${type.descriptiveName}")
        }
        this.value = value
    }

    override fun read(interpreter: Interpreter?): Any? {
        val current = value
        if (current === UninitializedValue) {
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

    override fun toString(): String = kotlToString(value, isCallCustomFunction = false)
}

/**
 * For class members with custom accessors
 */
class RuntimeValueDelegate(override val type: DataType, val reader: ((Interpreter?) -> Any?)?, val writer: ((Interpreter?, Any?) -> Unit)?) : RuntimeValueAccessor {
    override fun assign(interpreter: Interpreter?, value: Any?) {
        if (writer == null) throw RuntimeException("Setter is not defined")
        writer!!(interpreter, value)
    }

    override fun read(interpreter: Interpreter?): Any? {
        if (reader == null) throw RuntimeException("Getter is not defined")
        return reader!!(interpreter)
    }
}
