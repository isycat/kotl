package com.sunnychung.lib.multiplatform.kotlite.stdlib.array

import com.sunnychung.lib.multiplatform.kotlite.model.DataType
import com.sunnychung.lib.multiplatform.kotlite.model.DelegatedValue
import com.sunnychung.lib.multiplatform.kotlite.model.ProvidedClassDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.RuntimeValue
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.SymbolTable
import com.sunnychung.lib.multiplatform.kotlite.model.TypeParameter

private val ARRAY_POS = SourcePosition("Array", 1, 1)

private fun arrayClassDef(name: String, typeParams: List<TypeParameter> = emptyList()) = ProvidedClassDefinition(
    fullQualifiedName = name,
    typeParameters = typeParams,
    isInstanceCreationAllowed = false,
    primaryConstructorParameters = emptyList(),
    constructInstance = { _, _, _ -> throw UnsupportedOperationException() },
    position = ARRAY_POS,
)

/** Compact native-backed storage holders for unsigned primitive arrays (zero experimental opt-in required). */
class UByteArrayStorage(val data: ByteArray)
class UShortArrayStorage(val data: ShortArray)
class UIntArrayStorage(val data: IntArray)
class ULongArrayStorage(val data: LongArray)

object ShortArrayClass { val clazz = arrayClassDef("ShortArray") }
object IntArrayClass { val clazz = arrayClassDef("IntArray") }
object LongArrayClass { val clazz = arrayClassDef("LongArray") }
object FloatArrayClass { val clazz = arrayClassDef("FloatArray") }
object DoubleArrayClass { val clazz = arrayClassDef("DoubleArray") }
object BooleanArrayClass { val clazz = arrayClassDef("BooleanArray") }
object CharArrayClass { val clazz = arrayClassDef("CharArray") }
object UByteArrayClass { val clazz = arrayClassDef("UByteArray") }
object UShortArrayClass { val clazz = arrayClassDef("UShortArray") }
object UIntArrayClass { val clazz = arrayClassDef("UIntArray") }
object ULongArrayClass { val clazz = arrayClassDef("ULongArray") }
object ArrayClass {
    val clazz = arrayClassDef("Array", listOf(TypeParameter(name = "T", typeUpperBound = null)))
}

fun ShortArrayValue(value: ShortArray, symbolTable: SymbolTable) =
    DelegatedValue(value, ShortArrayClass.clazz, emptyList(), symbolTable)

fun IntArrayValue(value: IntArray, symbolTable: SymbolTable) =
    DelegatedValue(value, IntArrayClass.clazz, emptyList(), symbolTable)

fun LongArrayValue(value: LongArray, symbolTable: SymbolTable) =
    DelegatedValue(value, LongArrayClass.clazz, emptyList(), symbolTable)

fun FloatArrayValue(value: FloatArray, symbolTable: SymbolTable) =
    DelegatedValue(value, FloatArrayClass.clazz, emptyList(), symbolTable)

fun DoubleArrayValue(value: DoubleArray, symbolTable: SymbolTable) =
    DelegatedValue(value, DoubleArrayClass.clazz, emptyList(), symbolTable)

fun BooleanArrayValue(value: BooleanArray, symbolTable: SymbolTable) =
    DelegatedValue(value, BooleanArrayClass.clazz, emptyList(), symbolTable)

fun CharArrayValue(value: CharArray, symbolTable: SymbolTable) =
    DelegatedValue(value, CharArrayClass.clazz, emptyList(), symbolTable)

fun UByteArrayValue(value: UByteArrayStorage, symbolTable: SymbolTable) =
    DelegatedValue(value, UByteArrayClass.clazz, emptyList(), symbolTable)

fun UShortArrayValue(value: UShortArrayStorage, symbolTable: SymbolTable) =
    DelegatedValue(value, UShortArrayClass.clazz, emptyList(), symbolTable)

fun UIntArrayValue(value: UIntArrayStorage, symbolTable: SymbolTable) =
    DelegatedValue(value, UIntArrayClass.clazz, emptyList(), symbolTable)

fun ULongArrayValue(value: ULongArrayStorage, symbolTable: SymbolTable) =
    DelegatedValue(value, ULongArrayClass.clazz, emptyList(), symbolTable)

fun GenericArrayValue(value: Array<RuntimeValue>, elementType: DataType, symbolTable: SymbolTable) =
    DelegatedValue(value, ArrayClass.clazz, listOf(elementType), symbolTable)
