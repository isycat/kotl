package com.sunnychung.lib.multiplatform.kotlite.model

/** A number; [literal] is where the source writes it, when it is a literal and not computed. */
class DoubleValue(override val value: Double, symbolTable: SymbolTable, val literal: SourcePosition? = null) : NumberValue<Double>, PrimitiveValue(symbolTable) {
    override fun primitiveType(rootSymbolTable: SymbolTable) = rootSymbolTable.DoubleType
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DoubleValue) return false

        if (value != other.value) return false

        return true
    }

    override fun hashCode(): Int {
        return value.hashCode()
    }
}
