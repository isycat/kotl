package com.sunnychung.lib.multiplatform.kotlite.model

abstract class PrimitiveValue(symbolTable: SymbolTable) : RuntimeValue {
    internal val rootSymbolTable = symbolTable.rootScope

    val clazz: ClassDefinition = type().clazz

    final override fun type(): ObjectType {
        return primitiveType(rootSymbolTable)
    }

    abstract fun primitiveType(rootSymbolTable: SymbolTable): ObjectType

    override fun toString(): String = convertToString()
}

class PrimitiveType(val typeName: PrimitiveTypeName, isNullable: Boolean, val nonNullableClass: ClassDefinition, val nullableClass: ClassDefinition, superTypes: List<ObjectType>) : ObjectType(
    clazz = if (isNullable) {
        nullableClass
    } else {
        nonNullableClass
    },
    arguments = emptyList(),
    isNullable = isNullable,
    superTypes = superTypes,
) {
    init {
        if (clazz.fullQualifiedName != "${typeName.name}${if (isNullable) "?" else ""}") {
            throw RuntimeException("PrimitiveType class is not consistent -- ${typeName.name}${if (isNullable) "?" else ""} VS ${clazz.fullQualifiedName}")
        }
    }

    fun copyPrimitive(
        isNullable: Boolean = this.isNullable,
        nonNullableClass: ClassDefinition = this.nonNullableClass,
        nullableClass: ClassDefinition = this.nullableClass,
        superTypes: List<ObjectType> = this.superTypes,
    ): PrimitiveType = PrimitiveType(
        typeName = typeName,
        isNullable = isNullable,
        nonNullableClass = nonNullableClass,
        nullableClass = nullableClass,
        superTypes = superTypes,
    )
    override fun copyOf(isNullable: Boolean) = if (this.isNullable == isNullable) this else copyPrimitive(isNullable = isNullable)

    override fun isAssignableFrom(other: DataType): Boolean {
        if (this === other) return true
        if (other is PrimitiveType) {
            return typeName == other.typeName && (isNullable || !other.isNullable)
        }
        if (other is NothingType) return isNullable
        return super.isAssignableFrom(other)
    }

    override fun isConvertibleFrom(other: DataType, isResolveTypeArguments: Boolean): Boolean {
        if (this === other) return true
        if (other is PrimitiveType) {
            return typeName == other.typeName && (isNullable || !other.isNullable)
        }
        if (other is NothingType) return isNullable
        return super.isConvertibleFrom(other, isResolveTypeArguments)
    }

    override fun isCastableFrom(other: DataType): Boolean {
        if (this === other) return true
        if (other is PrimitiveType) {
            return typeName == other.typeName && (isNullable || !other.isNullable)
        }
        if (other is NothingType) return isNullable
        return super.isCastableFrom(other)
    }
}

enum class PrimitiveTypeName {
    Int, Long, Double, Boolean, String, Char, Byte, Short, Float, UByte, UShort, UInt, ULong
}
