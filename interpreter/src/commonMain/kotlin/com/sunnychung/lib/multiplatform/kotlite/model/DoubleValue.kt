package com.sunnychung.lib.multiplatform.kotlite.model

/**
 * A number; [literal] is where the source writes it, when it is a literal and not computed. [definition] is what an
 * embedding's own function knows the number to be exactly, as `sqrt(2)` rather than its binary approximation; the
 * interpreter carries it with the value and computes nothing from it.
 */
class DoubleValue(
    override val value: Double,
    symbolTable: SymbolTable,
    val literal: SourcePosition? = null,
    val definition: Any? = null,
) : NumberValue<Double>, PrimitiveValue(symbolTable) {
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
