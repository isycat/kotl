package com.isycat.kotl.stdlib

import com.isycat.kotl.Interpreter
import com.isycat.kotl.model.CustomFunctionDefinition
import com.isycat.kotl.model.CustomFunctionParameter
import com.isycat.kotl.model.DataType
import com.isycat.kotl.model.ExtensionProperty
import com.isycat.kotl.model.FunctionModifier
import com.isycat.kotl.model.GlobalProperty
import com.isycat.kotl.model.IteratorValue
import com.isycat.kotl.model.KotlinValueHolder
import com.isycat.kotl.model.LambdaValue
import com.isycat.kotl.model.LibraryModule
import com.isycat.kotl.model.ListValue
import com.isycat.kotl.model.ProvidedClassDefinition
import com.isycat.kotl.model.SourcePosition
import com.isycat.kotl.model.SymbolTable
import com.isycat.kotl.model.TypeParameter
import com.isycat.kotl.model.kotlToString
import com.isycat.kotl.stdlib.array.ArrayClass
import com.isycat.kotl.stdlib.array.BooleanArrayClass
import com.isycat.kotl.stdlib.array.BooleanArrayValue
import com.isycat.kotl.stdlib.array.CharArrayClass
import com.isycat.kotl.stdlib.array.CharArrayValue
import com.isycat.kotl.stdlib.array.DoubleArrayClass
import com.isycat.kotl.stdlib.array.DoubleArrayValue
import com.isycat.kotl.stdlib.array.FloatArrayClass
import com.isycat.kotl.stdlib.array.FloatArrayValue
import com.isycat.kotl.stdlib.array.GenericArrayValue
import com.isycat.kotl.stdlib.array.IntArrayClass
import com.isycat.kotl.stdlib.array.IntArrayValue
import com.isycat.kotl.stdlib.array.LongArrayClass
import com.isycat.kotl.stdlib.array.LongArrayValue
import com.isycat.kotl.stdlib.array.ShortArrayClass
import com.isycat.kotl.stdlib.array.ShortArrayValue
import com.isycat.kotl.stdlib.array.UByteArrayClass
import com.isycat.kotl.stdlib.array.UByteArrayStorage
import com.isycat.kotl.stdlib.array.UByteArrayValue
import com.isycat.kotl.stdlib.array.UIntArrayClass
import com.isycat.kotl.stdlib.array.UIntArrayStorage
import com.isycat.kotl.stdlib.array.UIntArrayValue
import com.isycat.kotl.stdlib.array.ULongArrayClass
import com.isycat.kotl.stdlib.array.ULongArrayStorage
import com.isycat.kotl.stdlib.array.ULongArrayValue
import com.isycat.kotl.stdlib.array.UShortArrayClass
import com.isycat.kotl.stdlib.array.UShortArrayStorage
import com.isycat.kotl.stdlib.array.UShortArrayValue
import com.isycat.kotl.stdlib.byte.ByteArrayValue
import com.isycat.kotl.stdlib.collections.MutableListValue
import com.isycat.kotl.stdlib.collections.SequenceValue
import com.isycat.kotl.stdlib.collections.SetValue
import com.isycat.kotl.stdlib.range.IntRangeValue

private val ARR_POS = SourcePosition("Array", 1, 1)

private fun checkBounds(index: Int, size: Int) {
    if (index < 0 || index >= size) {
        throw IndexOutOfBoundsException("Index $index out of bounds for length $size")
    }
}

private fun checkRange(fromIndex: Int, toIndex: Int, size: Int) {
    if (fromIndex < 0 || toIndex > size) {
        throw IndexOutOfBoundsException("fromIndex ($fromIndex) or toIndex ($toIndex) out of bounds for length $size")
    }
    if (fromIndex > toIndex) {
        throw IllegalArgumentException("fromIndex ($fromIndex) > toIndex ($toIndex)")
    }
}

private fun prechargeArray(interpreter: Interpreter, typeName: String, size: Long, elemBytes: Long) {
    if (size < 0L) {
        throw IllegalArgumentException("$typeName size cannot be negative: $size")
    }
    interpreter.chargeAllocation(size, elemBytes, 32L)
}

private fun prechargeArrayInt(interpreter: Interpreter, typeName: String, size: Int, elemBytes: Long) {
    prechargeArray(interpreter, typeName, size.toLong(), elemBytes)
}

/**
 * Uniform descriptor for every native-backed primitive and unsigned array family so constructors,
 * factories, indexing, bounds checking, metering, slicing, copying, sorting, and sequence views
 * share one verified implementation.
 */
private class PrimitiveArraySpec<S : Any>(
    val arrayTypeName: String,
    val elemTypeName: String,
    val factoryName: String,
    val elemBytes: Long,
    val clazz: ProvidedClassDefinition,
    val elemDataType: (SymbolTable) -> DataType,
    val wrapArray: (S, SymbolTable) -> Any?,
    val allocate: (Int) -> S,
    val sizeOf: (S) -> Int,
    val getBoxed: (S, Int) -> Any,
    val setBoxed: (S, Int, Any?) -> Unit,
    val copyOf: (S, Int) -> S,
    val copyOfRange: (S, Int, Int) -> S,
    val contentEquals: (S, S) -> Boolean,
    val contentHashCode: (S) -> Int,
    val elementString: (S, Int) -> String,
    val sortAsc: ((S) -> Unit)? = null,
    val sortDesc: ((S) -> Unit)? = null,
    val sortExtraAllocBytesPerElem: Long = 0L,
    val maxCharsPerElement: Long = 12L,
    val elementEquals: ((S, Int, Any?) -> Boolean)? = null,
    val sumTypeName: String? = null,
    val sumOf: ((S) -> Any)? = null,
    val averageOf: ((S) -> Double)? = null,
) {
    @Suppress("UNCHECKED_CAST")
    private fun unwrap(rv: Any?): S = (rv as KotlinValueHolder<*>).value as S

    @Suppress("UNCHECKED_CAST")
    private fun unwrapNullable(rv: Any?): S? =
        if (rv == null) null else (rv as KotlinValueHolder<*>).value as S

    private fun fn(
        receiver: String? = arrayTypeName,
        name: String,
        returnType: String,
        params: List<CustomFunctionParameter> = emptyList(),
        typeParams: List<TypeParameter> = emptyList(),
        modifiers: Set<FunctionModifier> = emptySet(),
        exec: (Interpreter, Any?, List<Any?>, Map<String, DataType>) -> Any?,
    ) = CustomFunctionDefinition(
        receiverType = receiver,
        functionName = name,
        returnType = returnType,
        parameterTypes = params,
        typeParameters = typeParams,
        modifiers = modifiers,
        executable = exec,
        position = ARR_POS,
    )

    fun properties(): List<ExtensionProperty> = listOf(
        ExtensionProperty(
            declaredName = "size",
            receiver = arrayTypeName,
            type = "Int",
            getter = { _, recv, _ -> sizeOf(unwrap(recv)) },
        ),
        ExtensionProperty(
            declaredName = "lastIndex",
            receiver = arrayTypeName,
            type = "Int",
            getter = { _, recv, _ -> sizeOf(unwrap(recv)) - 1 },
        ),
        ExtensionProperty(
            declaredName = "indices",
            receiver = arrayTypeName,
            type = "IntRange",
            getter = { interpreter, recv, _ -> IntRangeValue(0 until sizeOf(unwrap(recv)), interpreter.symbolTable()) },
        ),
    )

    fun functions(): List<CustomFunctionDefinition> = buildList {
        // Constructors: IntArray(size) and IntArray(size) { i -> ... }
        add(fn(
            receiver = null,
            name = arrayTypeName,
            returnType = arrayTypeName,
            params = listOf(CustomFunctionParameter("size", "Int")),
        ) { interpreter, _, args, _ ->
            val size = args[0] as Int
            prechargeArrayInt(interpreter, arrayTypeName, size, elemBytes)
            wrapArray(allocate(size), interpreter.symbolTable())
        })
        add(fn(
            receiver = null,
            name = arrayTypeName,
            returnType = arrayTypeName,
            params = listOf(
                CustomFunctionParameter("size", "Int"),
                CustomFunctionParameter("init", "(Int) -> $elemTypeName"),
            ),
        ) { interpreter, _, args, _ ->
            val size = args[0] as Int
            val init = args[1] as LambdaValue
            prechargeArrayInt(interpreter, arrayTypeName, size, elemBytes)
            val arr = allocate(size)
            val st = interpreter.symbolTable()
            for (i in 0 until size) {
                interpreter.chargeHostWork(1L)
                setBoxed(arr, i, init.execute(arrayOf(i)))
            }
            wrapArray(arr, st)
        })
        // Factory: intArrayOf(vararg elements: Int)
        add(fn(
            receiver = null,
            name = factoryName,
            returnType = arrayTypeName,
            params = listOf(CustomFunctionParameter("elements", elemTypeName, modifiers = setOf("vararg"))),
        ) { interpreter, _, args, _ ->
            @Suppress("UNCHECKED_CAST")
            val elems = (args[0] as KotlinValueHolder<List<Any?>>).value
            prechargeArrayInt(interpreter, arrayTypeName, elems.size, elemBytes)
            val arr = allocate(elems.size)
            for (i in elems.indices) {
                setBoxed(arr, i, elems[i])
            }
            wrapArray(arr, interpreter.symbolTable())
        })
        // Operators: get, set, iterator, contains, plus
        add(fn(
            name = "get",
            returnType = elemTypeName,
            params = listOf(CustomFunctionParameter("index", "Int")),
            modifiers = setOf(FunctionModifier.operator),
        ) { _, recv, args, _ ->
            val arr = unwrap(recv!!)
            val idx = args[0] as Int
            checkBounds(idx, sizeOf(arr))
            getBoxed(arr, idx)
        })
        add(fn(
            name = "set",
            returnType = "Unit",
            params = listOf(
                CustomFunctionParameter("index", "Int"),
                CustomFunctionParameter("value", elemTypeName),
            ),
            modifiers = setOf(FunctionModifier.operator),
        ) { _, recv, args, _ ->
            val arr = unwrap(recv!!)
            val idx = args[0] as Int
            checkBounds(idx, sizeOf(arr))
            setBoxed(arr, idx, args[1])
            Unit
        })
        add(fn(
            name = "iterator",
            returnType = "Iterator<$elemTypeName>",
            modifiers = setOf(FunctionModifier.operator),
        ) { interpreter, recv, _, _ ->
            val arr = unwrap(recv!!)
            val st = interpreter.symbolTable()
            val len = sizeOf(arr)
            val checkHandle = interpreter.captureActiveRunGuard()
            val it = object : Iterator<Any?> {
                var idx = 0
                override fun hasNext(): Boolean {
                    checkHandle()
                    interpreter.checkExecutionAllowed()
                    return idx < len
                }
                override fun next(): Any? {
                    checkHandle()
                    if (idx >= len) throw NoSuchElementException()
                    interpreter.chargeHostWork(1L)
                    return getBoxed(arr, idx++)
                }
            }
            IteratorValue(it, elemDataType(st), st)
        })
        add(fn(
            name = "contains",
            returnType = "Boolean",
            params = listOf(CustomFunctionParameter("element", elemTypeName)),
            modifiers = setOf(FunctionModifier.operator),
        ) { interpreter, recv, args, _ ->
            val arr = unwrap(recv!!)
            val target = args[0]
            val len = sizeOf(arr)
            MeteredOps.prechargeLinearWork(interpreter, len)
            var found = false
            for (i in 0 until len) {
                val matched = elementEquals?.invoke(arr, i, target) ?: (getBoxed(arr, i) == target)
                if (matched) {
                    found = true
                    break
                }
            }
            found
        })
        add(fn(
            name = "plus",
            returnType = arrayTypeName,
            params = listOf(CustomFunctionParameter("element", elemTypeName)),
            modifiers = setOf(FunctionModifier.operator),
        ) { interpreter, recv, args, _ ->
            val arr = unwrap(recv!!)
            val len = sizeOf(arr)
            prechargeArray(interpreter, arrayTypeName, len.toLong() + 1L, elemBytes)
            MeteredOps.prechargeLinearWork(interpreter, len)
            val out = copyOf(arr, len + 1)
            setBoxed(out, len, args[0])
            wrapArray(out, interpreter.symbolTable())
        })
        add(fn(
            name = "plus",
            returnType = arrayTypeName,
            params = listOf(CustomFunctionParameter("elements", arrayTypeName)),
            modifiers = setOf(FunctionModifier.operator),
        ) { interpreter, recv, args, _ ->
            val a = unwrap(recv!!)
            val b = unwrap(args[0])
            val lenA = sizeOf(a)
            val lenB = sizeOf(b)
            val total = lenA.toLong() + lenB.toLong()
            prechargeArray(interpreter, arrayTypeName, total, elemBytes)
            MeteredOps.prechargeLinearWork(interpreter, lenA + lenB)
            val out = copyOf(a, total.toInt())
            for (i in 0 until lenB) {
                setBoxed(out, lenA + i, getBoxed(b, i))
            }
            wrapArray(out, interpreter.symbolTable())
        })
        // Structural equality & formatting
        add(fn(
            receiver = "$arrayTypeName?",
            name = "contentEquals",
            returnType = "Boolean",
            params = listOf(CustomFunctionParameter("other", "$arrayTypeName?")),
            modifiers = setOf(FunctionModifier.infix),
        ) { interpreter, recv, args, _ ->
            val a = unwrapNullable(recv)
            val b = unwrapNullable(args[0])
            when {
                a === b -> true
                a == null || b == null -> false
                else -> {
                    MeteredOps.prechargeLinearWork(interpreter, sizeOf(a))
                    contentEquals(a, b)
                }
            }
        })
        add(fn(
            receiver = "$arrayTypeName?",
            name = "contentToString",
            returnType = "String",
        ) { interpreter, recv, _, _ ->
            val arr = unwrapNullable(recv)
            if (arr == null) return@fn "null"
            val len = sizeOf(arr)
            MeteredOps.prechargeLinearWork(interpreter, len)
            MeteredOps.prechargeStringChars(interpreter, len.toLong() * maxCharsPerElement + 2L)
            val sb = StringBuilder()
            sb.append('[')
            for (i in 0 until len) {
                if (i > 0) sb.append(", ")
                sb.append(elementString(arr, i))
            }
            sb.append(']')
            sb.toString()
        })
        add(fn(
            receiver = "$arrayTypeName?",
            name = "contentHashCode",
            returnType = "Int",
        ) { interpreter, recv, _, _ ->
            val arr = unwrapNullable(recv)
            if (arr == null) return@fn 0
            MeteredOps.prechargeLinearWork(interpreter, sizeOf(arr))
            contentHashCode(arr)
        })
        // Copy / slice / fill / reverse
        add(fn(name = "copyOf", returnType = arrayTypeName) { interpreter, recv, _, _ ->
            val arr = unwrap(recv!!)
            val len = sizeOf(arr)
            prechargeArrayInt(interpreter, arrayTypeName, len, elemBytes)
            MeteredOps.prechargeLinearWork(interpreter, len)
            wrapArray(copyOf(arr, len), interpreter.symbolTable())
        })
        add(fn(
            name = "copyOf",
            returnType = arrayTypeName,
            params = listOf(CustomFunctionParameter("newSize", "Int")),
        ) { interpreter, recv, args, _ ->
            val arr = unwrap(recv!!)
            val newSize = args[0] as Int
            prechargeArrayInt(interpreter, arrayTypeName, newSize, elemBytes)
            MeteredOps.prechargeLinearWork(interpreter, newSize)
            wrapArray(copyOf(arr, newSize), interpreter.symbolTable())
        })
        add(fn(
            name = "copyOfRange",
            returnType = arrayTypeName,
            params = listOf(
                CustomFunctionParameter("fromIndex", "Int"),
                CustomFunctionParameter("toIndex", "Int"),
            ),
        ) { interpreter, recv, args, _ ->
            val arr = unwrap(recv!!)
            val from = args[0] as Int
            val to = args[1] as Int
            checkRange(from, to, sizeOf(arr))
            val len = to - from
            prechargeArrayInt(interpreter, arrayTypeName, len, elemBytes)
            MeteredOps.prechargeLinearWork(interpreter, len)
            wrapArray(copyOfRange(arr, from, to), interpreter.symbolTable())
        })
        add(fn(
            name = "sliceArray",
            returnType = arrayTypeName,
            params = listOf(CustomFunctionParameter("indices", "IntRange")),
        ) { interpreter, recv, args, _ ->
            val arr = unwrap(recv!!)
            val range = (args[0] as KotlinValueHolder<*>).value as IntRange
            val st = interpreter.symbolTable()
            if (range.isEmpty()) {
                prechargeArrayInt(interpreter, arrayTypeName, 0, elemBytes)
                return@fn wrapArray(allocate(0), st)
            }
            checkBounds(range.first, sizeOf(arr))
            checkBounds(range.last, sizeOf(arr))
            val len = range.last - range.first + 1
            prechargeArrayInt(interpreter, arrayTypeName, len, elemBytes)
            MeteredOps.prechargeLinearWork(interpreter, len)
            wrapArray(copyOfRange(arr, range.first, range.last + 1), st)
        })
        add(fn(
            name = "fill",
            returnType = "Unit",
            params = listOf(
                CustomFunctionParameter("element", elemTypeName),
                CustomFunctionParameter("fromIndex", "Int", defaultValueExpression = "0"),
                CustomFunctionParameter("toIndex", "Int", defaultValueExpression = "size"),
            ),
        ) { interpreter, recv, args, _ ->
            val arr = unwrap(recv!!)
            val elem = args[0]
            val from = args[1] as Int
            val to = args[2] as Int
            checkRange(from, to, sizeOf(arr))
            MeteredOps.prechargeLinearWork(interpreter, to - from)
            for (i in from until to) {
                setBoxed(arr, i, elem)
            }
            Unit
        })
        add(fn(name = "reverse", returnType = "Unit") { interpreter, recv, _, _ ->
            val arr = unwrap(recv!!)
            val len = sizeOf(arr)
            MeteredOps.prechargeLinearWork(interpreter, len)
            var lo = 0
            var hi = len - 1
            while (lo < hi) {
                val tmp = getBoxed(arr, lo)
                setBoxed(arr, lo, getBoxed(arr, hi))
                setBoxed(arr, hi, tmp)
                lo++
                hi--
            }
            Unit
        })
        add(fn(name = "reversedArray", returnType = arrayTypeName) { interpreter, recv, _, _ ->
            val arr = unwrap(recv!!)
            val len = sizeOf(arr)
            prechargeArrayInt(interpreter, arrayTypeName, len, elemBytes)
            MeteredOps.prechargeLinearWork(interpreter, len)
            val out = allocate(len)
            for (i in 0 until len) {
                setBoxed(out, len - 1 - i, getBoxed(arr, i))
            }
            wrapArray(out, interpreter.symbolTable())
        })
        if (sortAsc != null) {
            add(fn(name = "sort", returnType = "Unit") { interpreter, recv, _, _ ->
                val arr = unwrap(recv!!)
                val len = sizeOf(arr)
                MeteredOps.prechargeSortWork(interpreter, len)
                if (sortExtraAllocBytesPerElem > 0L && len > 0) {
                    interpreter.chargeAllocation(len.toLong(), sortExtraAllocBytesPerElem, 48L)
                }
                sortAsc(arr)
                Unit
            })
            add(fn(name = "sortedArray", returnType = arrayTypeName) { interpreter, recv, _, _ ->
                val arr = unwrap(recv!!)
                val len = sizeOf(arr)
                MeteredOps.prechargeSortWork(interpreter, len)
                prechargeArrayInt(interpreter, arrayTypeName, len, elemBytes)
                if (sortExtraAllocBytesPerElem > 0L && len > 0) {
                    interpreter.chargeAllocation(len.toLong(), sortExtraAllocBytesPerElem, 48L)
                }
                val out = copyOf(arr, len)
                sortAsc(out)
                wrapArray(out, interpreter.symbolTable())
            })
        }
        if (sortDesc != null) {
            add(fn(name = "sortDescending", returnType = "Unit") { interpreter, recv, _, _ ->
                val arr = unwrap(recv!!)
                val len = sizeOf(arr)
                MeteredOps.prechargeSortWork(interpreter, len)
                if (sortExtraAllocBytesPerElem > 0L && len > 0) {
                    interpreter.chargeAllocation(len.toLong(), sortExtraAllocBytesPerElem, 48L)
                }
                sortDesc(arr)
                Unit
            })
            add(fn(name = "sortedArrayDescending", returnType = arrayTypeName) { interpreter, recv, _, _ ->
                val arr = unwrap(recv!!)
                val len = sizeOf(arr)
                MeteredOps.prechargeSortWork(interpreter, len)
                prechargeArrayInt(interpreter, arrayTypeName, len, elemBytes)
                if (sortExtraAllocBytesPerElem > 0L && len > 0) {
                    interpreter.chargeAllocation(len.toLong(), sortExtraAllocBytesPerElem, 48L)
                }
                val out = copyOf(arr, len)
                sortDesc(out)
                wrapArray(out, interpreter.symbolTable())
            })
        }
        // Sequence & collection views
        add(fn(name = "asSequence", returnType = "Sequence<$elemTypeName>") { interpreter, recv, _, _ ->
            val arr = unwrap(recv!!)
            val st = interpreter.symbolTable()
            val len = sizeOf(arr)
            val checkHandle = interpreter.captureActiveRunGuard()
            val seq = Sequence {
                object : Iterator<Any?> {
                    var idx = 0
                    override fun hasNext(): Boolean {
                        checkHandle()
                        return idx < len
                    }
                    override fun next(): Any? {
                        checkHandle()
                        if (idx >= len) throw NoSuchElementException()
                        return getBoxed(arr, idx++)
                    }
                }
            }
            SequenceValue(meteredSequence(seq, interpreter), elemDataType(st), st)
        })
        add(fn(name = "isEmpty", returnType = "Boolean") { _, recv, _, _ ->
            sizeOf(unwrap(recv!!)) == 0
        })
        add(fn(name = "isNotEmpty", returnType = "Boolean") { _, recv, _, _ ->
            sizeOf(unwrap(recv!!)) != 0
        })
        add(fn(
            name = "getOrNull",
            returnType = "$elemTypeName?",
            params = listOf(CustomFunctionParameter("index", "Int")),
        ) { _, recv, args, _ ->
            val arr = unwrap(recv!!)
            val idx = args[0] as Int
            if (idx in 0 until sizeOf(arr)) getBoxed(arr, idx) else null
        })
        add(fn(
            name = "getOrElse",
            returnType = elemTypeName,
            params = listOf(
                CustomFunctionParameter("index", "Int"),
                CustomFunctionParameter("defaultValue", "(Int) -> $elemTypeName"),
            ),
        ) { _, recv, args, _ ->
            val arr = unwrap(recv!!)
            val idx = args[0] as Int
            if (idx in 0 until sizeOf(arr)) getBoxed(arr, idx)
            else (args[1] as LambdaValue).execute(arrayOf(idx))
        })
        add(fn(
            name = "indexOf",
            returnType = "Int",
            params = listOf(CustomFunctionParameter("element", elemTypeName)),
        ) { interpreter, recv, args, _ ->
            val arr = unwrap(recv!!)
            val len = sizeOf(arr)
            MeteredOps.prechargeLinearWork(interpreter, len)
            val target = args[0]
            var found = -1
            for (i in 0 until len) {
                val matched = elementEquals?.invoke(arr, i, target) ?: (getBoxed(arr, i) == target)
                if (matched) {
                    found = i
                    break
                }
            }
            found
        })
        add(fn(name = "first", returnType = elemTypeName) { _, recv, _, _ ->
            val arr = unwrap(recv!!)
            if (sizeOf(arr) == 0) throw NoSuchElementException("Array is empty.")
            getBoxed(arr, 0)
        })
        add(fn(name = "last", returnType = elemTypeName) { _, recv, _, _ ->
            val arr = unwrap(recv!!)
            val len = sizeOf(arr)
            if (len == 0) throw NoSuchElementException("Array is empty.")
            getBoxed(arr, len - 1)
        })
        add(fn(name = "firstOrNull", returnType = "$elemTypeName?") { _, recv, _, _ ->
            val arr = unwrap(recv!!)
            if (sizeOf(arr) == 0) null else getBoxed(arr, 0)
        })
        add(fn(name = "lastOrNull", returnType = "$elemTypeName?") { _, recv, _, _ ->
            val arr = unwrap(recv!!)
            val len = sizeOf(arr)
            if (len == 0) null else getBoxed(arr, len - 1)
        })
        add(fn(name = "count", returnType = "Int") { _, recv, _, _ ->
            sizeOf(unwrap(recv!!))
        })
        add(fn(
            name = "count",
            returnType = "Int",
            params = listOf(CustomFunctionParameter("predicate", "($elemTypeName) -> Boolean")),
        ) { interpreter, recv, args, _ ->
            val arr = unwrap(recv!!)
            val len = sizeOf(arr)
            val pred = args[0] as LambdaValue
            var c = 0
            for (i in 0 until len) {
                interpreter.chargeHostWork(1L)
                if (pred.execute(arrayOf(getBoxed(arr, i))) as Boolean) c++
            }
            c
        })
        add(fn(
            name = "any",
            returnType = "Boolean",
            params = listOf(CustomFunctionParameter("predicate", "($elemTypeName) -> Boolean")),
        ) { interpreter, recv, args, _ ->
            val arr = unwrap(recv!!)
            val len = sizeOf(arr)
            val pred = args[0] as LambdaValue
            for (i in 0 until len) {
                interpreter.chargeHostWork(1L)
                if (pred.execute(arrayOf(getBoxed(arr, i))) as Boolean) {
                    return@fn true
                }
            }
            false
        })
        add(fn(
            name = "all",
            returnType = "Boolean",
            params = listOf(CustomFunctionParameter("predicate", "($elemTypeName) -> Boolean")),
        ) { interpreter, recv, args, _ ->
            val arr = unwrap(recv!!)
            val len = sizeOf(arr)
            val pred = args[0] as LambdaValue
            for (i in 0 until len) {
                interpreter.chargeHostWork(1L)
                if (!(pred.execute(arrayOf(getBoxed(arr, i))) as Boolean)) {
                    return@fn false
                }
            }
            true
        })
        add(fn(name = "none", returnType = "Boolean") { _, recv, _, _ ->
            sizeOf(unwrap(recv!!)) == 0
        })
        add(fn(
            name = "forEach",
            returnType = "Unit",
            params = listOf(CustomFunctionParameter("action", "($elemTypeName) -> Unit")),
        ) { interpreter, recv, args, _ ->
            val arr = unwrap(recv!!)
            val len = sizeOf(arr)
            val action = args[0] as LambdaValue
            for (i in 0 until len) {
                interpreter.chargeHostWork(1L)
                action.execute(arrayOf(getBoxed(arr, i)))
            }
            Unit
        })
        add(fn(
            name = "forEachIndexed",
            returnType = "Unit",
            params = listOf(CustomFunctionParameter("action", "(Int, $elemTypeName) -> Unit")),
        ) { interpreter, recv, args, _ ->
            val arr = unwrap(recv!!)
            val len = sizeOf(arr)
            val action = args[0] as LambdaValue
            for (i in 0 until len) {
                interpreter.chargeHostWork(1L)
                action.execute(arrayOf(i, getBoxed(arr, i)))
            }
            Unit
        })
        add(fn(
            name = "map",
            returnType = "List<R>",
            params = listOf(CustomFunctionParameter("transform", "($elemTypeName) -> R")),
            typeParams = listOf(TypeParameter("R", null)),
        ) { interpreter, recv, args, typeArgs ->
            val arr = unwrap(recv!!)
            val len = sizeOf(arr)
            MeteredOps.prechargeListInit(interpreter, len)
            val transform = args[0] as LambdaValue
            val st = interpreter.symbolTable()
            val out = ArrayList<Any?>(len)
            for (i in 0 until len) {
                interpreter.chargeHostWork(1L)
                out += transform.execute(arrayOf(getBoxed(arr, i)))
            }
            ListValue(out, typeArgs["R"]!!, st)
        })
        add(fn(
            name = "mapIndexed",
            returnType = "List<R>",
            params = listOf(CustomFunctionParameter("transform", "(Int, $elemTypeName) -> R")),
            typeParams = listOf(TypeParameter("R", null)),
        ) { interpreter, recv, args, typeArgs ->
            val arr = unwrap(recv!!)
            val len = sizeOf(arr)
            MeteredOps.prechargeListInit(interpreter, len)
            val transform = args[0] as LambdaValue
            val st = interpreter.symbolTable()
            val out = ArrayList<Any?>(len)
            for (i in 0 until len) {
                interpreter.chargeHostWork(1L)
                out += transform.execute(arrayOf(i, getBoxed(arr, i)))
            }
            ListValue(out, typeArgs["R"]!!, st)
        })
        add(fn(
            name = "filter",
            returnType = "List<$elemTypeName>",
            params = listOf(CustomFunctionParameter("predicate", "($elemTypeName) -> Boolean")),
        ) { interpreter, recv, args, _ ->
            val arr = unwrap(recv!!)
            val len = sizeOf(arr)
            val pred = args[0] as LambdaValue
            val st = interpreter.symbolTable()
            val out = ArrayList<Any?>()
            for (i in 0 until len) {
                interpreter.chargeHostWork(1L)
                val v = getBoxed(arr, i)
                if (pred.execute(arrayOf(v)) as Boolean) {
                    interpreter.chargeAllocationWithLength(out.size.toLong() + 1L, 1L, 16L, 0L)
                    out += v
                }
            }
            ListValue(out, elemDataType(st), st)
        })
        add(fn(name = "toList", returnType = "List<$elemTypeName>") { interpreter, recv, _, _ ->
            val arr = unwrap(recv!!)
            val len = sizeOf(arr)
            MeteredOps.prechargeLinearWork(interpreter, len)
            MeteredOps.prechargeListInit(interpreter, len)
            val st = interpreter.symbolTable()
            ListValue(List<Any?>(len) { getBoxed(arr, it) }, elemDataType(st), st)
        })
        add(fn(name = "toMutableList", returnType = "MutableList<$elemTypeName>") { interpreter, recv, _, _ ->
            val arr = unwrap(recv!!)
            val len = sizeOf(arr)
            MeteredOps.prechargeLinearWork(interpreter, len)
            MeteredOps.prechargeListInit(interpreter, len)
            val st = interpreter.symbolTable()
            MutableListValue(MutableList<Any?>(len) { getBoxed(arr, it) }, elemDataType(st), st)
        })
        add(fn(name = "asList", returnType = "List<$elemTypeName>") { interpreter, recv, _, _ ->
            val arr = unwrap(recv!!)
            val len = sizeOf(arr)
            MeteredOps.prechargeLinearWork(interpreter, len)
            MeteredOps.prechargeListInit(interpreter, len)
            val st = interpreter.symbolTable()
            ListValue(List<Any?>(len) { getBoxed(arr, it) }, elemDataType(st), st)
        })
        add(fn(name = "toSet", returnType = "Set<$elemTypeName>") { interpreter, recv, _, _ ->
            val arr = unwrap(recv!!)
            val len = sizeOf(arr)
            MeteredOps.prechargeLinearWork(interpreter, len)
            interpreter.chargeAllocation(len.toLong(), 32L, 48L)
            val st = interpreter.symbolTable()
            val out = LinkedHashSet<Any?>(len)
            for (i in 0 until len) out.add(getBoxed(arr, i))
            SetValue(out, elemDataType(st), st)
        })
        add(fn(
            name = "joinToString",
            returnType = "String",
            params = listOf(
                CustomFunctionParameter("separator", "String", defaultValueExpression = "\", \""),
                CustomFunctionParameter("prefix", "String", defaultValueExpression = "\"\""),
                CustomFunctionParameter("postfix", "String", defaultValueExpression = "\"\""),
                CustomFunctionParameter("limit", "Int", defaultValueExpression = "-1"),
                CustomFunctionParameter("truncated", "String", defaultValueExpression = "\"...\""),
            ),
        ) { interpreter, recv, args, _ ->
            val arr = unwrap(recv!!)
            val sep = args[0] as String
            val prefix = args[1] as String
            val postfix = args[2] as String
            val limit = args[3] as Int
            val truncated = args[4] as String
            val len = sizeOf(arr)
            val sb = StringBuilder()
            interpreter.chargeAllocation(0L, 2L, 40L)
            fun appendChecked(s: String) {
                if (s.isNotEmpty()) {
                    interpreter.chargeAllocationWithLength(sb.length.toLong() + s.length.toLong(), s.length.toLong(), 2L, 0L)
                    sb.append(s)
                }
            }
            appendChecked(prefix)
            var count = 0
            for (i in 0 until len) {
                interpreter.chargeHostWork(1L)
                if (++count > 1) appendChecked(sep)
                if (limit < 0 || count <= limit) {
                    appendChecked(elementString(arr, i))
                } else {
                    break
                }
            }
            if (limit >= 0 && count > limit) appendChecked(truncated)
            appendChecked(postfix)
            sb.toString()
        })
        if (sumTypeName != null && sumOf != null) {
            add(fn(name = "sum", returnType = sumTypeName) { interpreter, recv, _, _ ->
                val arr = unwrap(recv!!)
                MeteredOps.prechargeLinearWork(interpreter, sizeOf(arr))
                sumOf(arr)
            })
        }
        if (averageOf != null) {
            add(fn(name = "average", returnType = "Double") { interpreter, recv, _, _ ->
                val arr = unwrap(recv!!)
                MeteredOps.prechargeLinearWork(interpreter, sizeOf(arr))
                averageOf(arr)
            })
        }
    }
}

/**
 * Native-backed primitive arrays (`IntArray`, `ShortArray`, `LongArray`, `FloatArray`, `DoubleArray`,
 * `BooleanArray`, `CharArray`), unsigned arrays (`UByteArray`, `UShortArray`, `UIntArray`, `ULongArray`),
 * generic `Array<T>`, and constructor/sequence/slicing completions for `ByteArray`.
 *
 * Every allocating constructor and copy operation enforces metering BEFORE host allocation.
 */
class ArrayLibModule : LibraryModule("Array") {

    private val primitiveSpecs: List<PrimitiveArraySpec<*>> = listOf(
        PrimitiveArraySpec(
            arrayTypeName = "IntArray",
            elemTypeName = "Int",
            factoryName = "intArrayOf",
            elemBytes = 4L,
            clazz = IntArrayClass.clazz,
            elemDataType = { it.IntType },
            wrapArray = ::IntArrayValue,
            allocate = ::IntArray,
            sizeOf = IntArray::size,
            getBoxed = { a, i -> a[i] },
            setBoxed = { a, i, v -> a[i] = v as Int },
            copyOf = IntArray::copyOf,
            copyOfRange = IntArray::copyOfRange,
            contentEquals = IntArray::contentEquals,
            contentHashCode = IntArray::contentHashCode,
            elementString = { a, i -> a[i].toString() },
            sortAsc = IntArray::sort,
            sortDesc = IntArray::sortDescending,
            maxCharsPerElement = 12L,
            sumTypeName = "Int",
            sumOf = { a -> a.sum() },
            averageOf = IntArray::average,
        ),
        PrimitiveArraySpec(
            arrayTypeName = "ShortArray",
            elemTypeName = "Short",
            factoryName = "shortArrayOf",
            elemBytes = 2L,
            clazz = ShortArrayClass.clazz,
            elemDataType = { it.ShortType },
            wrapArray = ::ShortArrayValue,
            allocate = ::ShortArray,
            sizeOf = ShortArray::size,
            getBoxed = { a, i -> a[i] },
            setBoxed = { a, i, v -> a[i] = v as Short },
            copyOf = ShortArray::copyOf,
            copyOfRange = ShortArray::copyOfRange,
            contentEquals = ShortArray::contentEquals,
            contentHashCode = ShortArray::contentHashCode,
            elementString = { a, i -> a[i].toString() },
            sortAsc = ShortArray::sort,
            sortDesc = ShortArray::sortDescending,
            maxCharsPerElement = 8L,
            sumTypeName = "Int",
            sumOf = { a -> a.sum() },
            averageOf = ShortArray::average,
        ),
        PrimitiveArraySpec(
            arrayTypeName = "LongArray",
            elemTypeName = "Long",
            factoryName = "longArrayOf",
            elemBytes = 8L,
            clazz = LongArrayClass.clazz,
            elemDataType = { it.LongType },
            wrapArray = ::LongArrayValue,
            allocate = ::LongArray,
            sizeOf = LongArray::size,
            getBoxed = { a, i -> a[i] },
            setBoxed = { a, i, v -> a[i] = v as Long },
            copyOf = LongArray::copyOf,
            copyOfRange = LongArray::copyOfRange,
            contentEquals = LongArray::contentEquals,
            contentHashCode = LongArray::contentHashCode,
            elementString = { a, i -> a[i].toString() },
            sortAsc = LongArray::sort,
            sortDesc = LongArray::sortDescending,
            maxCharsPerElement = 24L,
            sumTypeName = "Long",
            sumOf = { a -> a.sum() },
            averageOf = LongArray::average,
        ),
        PrimitiveArraySpec(
            arrayTypeName = "FloatArray",
            elemTypeName = "Float",
            factoryName = "floatArrayOf",
            elemBytes = 4L,
            clazz = FloatArrayClass.clazz,
            elemDataType = { it.FloatType },
            wrapArray = ::FloatArrayValue,
            allocate = ::FloatArray,
            sizeOf = FloatArray::size,
            getBoxed = { a, i -> a[i] },
            setBoxed = { a, i, v -> a[i] = v as Float },
            copyOf = FloatArray::copyOf,
            copyOfRange = FloatArray::copyOfRange,
            contentEquals = FloatArray::contentEquals,
            contentHashCode = FloatArray::contentHashCode,
            elementString = { a, i -> a[i].toString() },
            sortAsc = FloatArray::sort,
            sortDesc = FloatArray::sortDescending,
            maxCharsPerElement = 16L,
            elementEquals = { a, i, target -> target is Float && a[i] == target },
            sumTypeName = "Float",
            sumOf = { a -> a.sum() },
            averageOf = FloatArray::average,
        ),
        PrimitiveArraySpec(
            arrayTypeName = "DoubleArray",
            elemTypeName = "Double",
            factoryName = "doubleArrayOf",
            elemBytes = 8L,
            clazz = DoubleArrayClass.clazz,
            elemDataType = { it.DoubleType },
            wrapArray = ::DoubleArrayValue,
            allocate = ::DoubleArray,
            sizeOf = DoubleArray::size,
            getBoxed = { a, i -> a[i] },
            setBoxed = { a, i, v -> a[i] = v as Double },
            copyOf = DoubleArray::copyOf,
            copyOfRange = DoubleArray::copyOfRange,
            contentEquals = DoubleArray::contentEquals,
            contentHashCode = DoubleArray::contentHashCode,
            elementString = { a, i -> a[i].toString() },
            sortAsc = DoubleArray::sort,
            sortDesc = DoubleArray::sortDescending,
            maxCharsPerElement = 24L,
            elementEquals = { a, i, target -> target is Double && a[i] == target },
            sumTypeName = "Double",
            sumOf = { a -> a.sum() },
            averageOf = DoubleArray::average,
        ),
        PrimitiveArraySpec(
            arrayTypeName = "BooleanArray",
            elemTypeName = "Boolean",
            factoryName = "booleanArrayOf",
            elemBytes = 1L,
            clazz = BooleanArrayClass.clazz,
            elemDataType = { it.BooleanType },
            wrapArray = ::BooleanArrayValue,
            allocate = ::BooleanArray,
            sizeOf = BooleanArray::size,
            getBoxed = { a, i -> a[i] },
            setBoxed = { a, i, v -> a[i] = v as Boolean },
            copyOf = BooleanArray::copyOf,
            copyOfRange = BooleanArray::copyOfRange,
            contentEquals = BooleanArray::contentEquals,
            contentHashCode = BooleanArray::contentHashCode,
            elementString = { a, i -> a[i].toString() },
            maxCharsPerElement = 8L,
        ),
        PrimitiveArraySpec(
            arrayTypeName = "CharArray",
            elemTypeName = "Char",
            factoryName = "charArrayOf",
            elemBytes = 2L,
            clazz = CharArrayClass.clazz,
            elemDataType = { it.CharType },
            wrapArray = ::CharArrayValue,
            allocate = ::CharArray,
            sizeOf = CharArray::size,
            getBoxed = { a, i -> a[i] },
            setBoxed = { a, i, v -> a[i] = v as Char },
            copyOf = CharArray::copyOf,
            copyOfRange = CharArray::copyOfRange,
            contentEquals = CharArray::contentEquals,
            contentHashCode = CharArray::contentHashCode,
            elementString = { a, i -> a[i].toString() },
            sortAsc = CharArray::sort,
            sortDesc = CharArray::sortDescending,
            maxCharsPerElement = 4L,
        ),
        PrimitiveArraySpec(
            arrayTypeName = "UByteArray",
            elemTypeName = "UByte",
            factoryName = "ubyteArrayOf",
            elemBytes = 1L,
            clazz = UByteArrayClass.clazz,
            elemDataType = { it.UByteType },
            wrapArray = ::UByteArrayValue,
            allocate = { UByteArrayStorage(ByteArray(it)) },
            sizeOf = { it.data.size },
            getBoxed = { a, i -> a.data[i].toUByte() },
            setBoxed = { a, i, v -> a.data[i] = (v as UByte).toByte() },
            copyOf = { a, n -> UByteArrayStorage(a.data.copyOf(n)) },
            copyOfRange = { a, f, t -> UByteArrayStorage(a.data.copyOfRange(f, t)) },
            contentEquals = { a, b -> a.data.contentEquals(b.data) },
            contentHashCode = { it.data.contentHashCode() },
            elementString = { a, i -> a.data[i].toUByte().toString() },
            sortAsc = { s ->
                val sorted = s.data.map { it.toUByte() }.sorted()
                for (i in sorted.indices) s.data[i] = sorted[i].toByte()
            },
            sortDesc = { s ->
                val sorted = s.data.map { it.toUByte() }.sortedDescending()
                for (i in sorted.indices) s.data[i] = sorted[i].toByte()
            },
            sortExtraAllocBytesPerElem = 32L,
            maxCharsPerElement = 6L,
            sumTypeName = "UInt",
            sumOf = { a ->
                var acc = 0u
                for (b in a.data) acc += b.toUByte().toUInt()
                acc
            },
        ),
        PrimitiveArraySpec(
            arrayTypeName = "UShortArray",
            elemTypeName = "UShort",
            factoryName = "ushortArrayOf",
            elemBytes = 2L,
            clazz = UShortArrayClass.clazz,
            elemDataType = { it.UShortType },
            wrapArray = ::UShortArrayValue,
            allocate = { UShortArrayStorage(ShortArray(it)) },
            sizeOf = { it.data.size },
            getBoxed = { a, i -> a.data[i].toUShort() },
            setBoxed = { a, i, v -> a.data[i] = (v as UShort).toShort() },
            copyOf = { a, n -> UShortArrayStorage(a.data.copyOf(n)) },
            copyOfRange = { a, f, t -> UShortArrayStorage(a.data.copyOfRange(f, t)) },
            contentEquals = { a, b -> a.data.contentEquals(b.data) },
            contentHashCode = { it.data.contentHashCode() },
            elementString = { a, i -> a.data[i].toUShort().toString() },
            sortAsc = { s ->
                val sorted = s.data.map { it.toUShort() }.sorted()
                for (i in sorted.indices) s.data[i] = sorted[i].toShort()
            },
            sortDesc = { s ->
                val sorted = s.data.map { it.toUShort() }.sortedDescending()
                for (i in sorted.indices) s.data[i] = sorted[i].toShort()
            },
            sortExtraAllocBytesPerElem = 32L,
            maxCharsPerElement = 8L,
            sumTypeName = "UInt",
            sumOf = { a ->
                var acc = 0u
                for (v in a.data) acc += v.toUShort().toUInt()
                acc
            },
        ),
        PrimitiveArraySpec(
            arrayTypeName = "UIntArray",
            elemTypeName = "UInt",
            factoryName = "uintArrayOf",
            elemBytes = 4L,
            clazz = UIntArrayClass.clazz,
            elemDataType = { it.UIntType },
            wrapArray = ::UIntArrayValue,
            allocate = { UIntArrayStorage(IntArray(it)) },
            sizeOf = { it.data.size },
            getBoxed = { a, i -> a.data[i].toUInt() },
            setBoxed = { a, i, v -> a.data[i] = (v as UInt).toInt() },
            copyOf = { a, n -> UIntArrayStorage(a.data.copyOf(n)) },
            copyOfRange = { a, f, t -> UIntArrayStorage(a.data.copyOfRange(f, t)) },
            contentEquals = { a, b -> a.data.contentEquals(b.data) },
            contentHashCode = { it.data.contentHashCode() },
            elementString = { a, i -> a.data[i].toUInt().toString() },
            sortAsc = { s ->
                val sorted = s.data.map { it.toUInt() }.sorted()
                for (i in sorted.indices) s.data[i] = sorted[i].toInt()
            },
            sortDesc = { s ->
                val sorted = s.data.map { it.toUInt() }.sortedDescending()
                for (i in sorted.indices) s.data[i] = sorted[i].toInt()
            },
            sortExtraAllocBytesPerElem = 32L,
            maxCharsPerElement = 12L,
            sumTypeName = "UInt",
            sumOf = { a ->
                var acc = 0u
                for (v in a.data) acc += v.toUInt()
                acc
            },
        ),
        PrimitiveArraySpec(
            arrayTypeName = "ULongArray",
            elemTypeName = "ULong",
            factoryName = "ulongArrayOf",
            elemBytes = 8L,
            clazz = ULongArrayClass.clazz,
            elemDataType = { it.ULongType },
            wrapArray = ::ULongArrayValue,
            allocate = { ULongArrayStorage(LongArray(it)) },
            sizeOf = { it.data.size },
            getBoxed = { a, i -> a.data[i].toULong() },
            setBoxed = { a, i, v -> a.data[i] = (v as ULong).toLong() },
            copyOf = { a, n -> ULongArrayStorage(a.data.copyOf(n)) },
            copyOfRange = { a, f, t -> ULongArrayStorage(a.data.copyOfRange(f, t)) },
            contentEquals = { a, b -> a.data.contentEquals(b.data) },
            contentHashCode = { it.data.contentHashCode() },
            elementString = { a, i -> a.data[i].toULong().toString() },
            sortAsc = { s ->
                val sorted = s.data.map { it.toULong() }.sorted()
                for (i in sorted.indices) s.data[i] = sorted[i].toLong()
            },
            sortDesc = { s ->
                val sorted = s.data.map { it.toULong() }.sortedDescending()
                for (i in sorted.indices) s.data[i] = sorted[i].toLong()
            },
            sortExtraAllocBytesPerElem = 32L,
            maxCharsPerElement = 24L,
            sumTypeName = "ULong",
            sumOf = { a ->
                var acc = 0uL
                for (v in a.data) acc += v.toULong()
                acc
            },
        ),
    )

    @Suppress("UNCHECKED_CAST")
    private fun unwrapGeneric(rv: Any?): Array<Any?> =
        (rv as KotlinValueHolder<*>).value as Array<Any?>

    @Suppress("UNCHECKED_CAST")
    private fun unwrapGenericNullable(rv: Any?): Array<Any?>? =
        if (rv == null) null else (rv as KotlinValueHolder<*>).value as Array<Any?>

    private fun genericFn(
        receiver: String? = "Array<T>",
        name: String,
        returnType: String,
        params: List<CustomFunctionParameter> = emptyList(),
        typeParams: List<TypeParameter> = listOf(TypeParameter("T", null)),
        modifiers: Set<FunctionModifier> = emptySet(),
        exec: (Interpreter, Any?, List<Any?>, Map<String, DataType>) -> Any?,
    ) = CustomFunctionDefinition(
        receiverType = receiver,
        functionName = name,
        returnType = returnType,
        parameterTypes = params,
        typeParameters = typeParams,
        modifiers = modifiers,
        executable = exec,
        position = ARR_POS,
    )

    private val genericArrayProperties: List<ExtensionProperty> = listOf(
        ExtensionProperty(
            declaredName = "size",
            typeParameters = listOf(TypeParameter("T", null)),
            receiver = "Array<T>",
            type = "Int",
            getter = { _, recv, _ -> unwrapGeneric(recv).size },
        ),
        ExtensionProperty(
            declaredName = "lastIndex",
            typeParameters = listOf(TypeParameter("T", null)),
            receiver = "Array<T>",
            type = "Int",
            getter = { _, recv, _ -> unwrapGeneric(recv).size - 1 },
        ),
        ExtensionProperty(
            declaredName = "indices",
            typeParameters = listOf(TypeParameter("T", null)),
            receiver = "Array<T>",
            type = "IntRange",
            getter = { interpreter, recv, _ -> IntRangeValue(0 until unwrapGeneric(recv).size, interpreter.symbolTable()) },
        ),
    )

    private val genericArrayFunctions: List<CustomFunctionDefinition> = listOf(
        genericFn(
            receiver = null,
            name = "Array",
            returnType = "Array<T>",
            params = listOf(
                CustomFunctionParameter("size", "Int"),
                CustomFunctionParameter("init", "(Int) -> T"),
            ),
        ) { interpreter, _, args, typeArgs ->
            val size = args[0] as Int
            val init = args[1] as LambdaValue
            prechargeArrayInt(interpreter, "Array", size, 8L)
            val arr = arrayOfNulls<Any?>(size)
            val st = interpreter.symbolTable()
            for (i in 0 until size) {
                interpreter.chargeHostWork(1L)
                arr[i] = init.execute(arrayOf(i))
            }
            GenericArrayValue(arr, typeArgs["T"]!!, st)
        },
        genericFn(
            receiver = null,
            name = "arrayOf",
            returnType = "Array<T>",
            params = listOf(CustomFunctionParameter("elements", "T", modifiers = setOf("vararg"))),
        ) { interpreter, _, args, typeArgs ->
            @Suppress("UNCHECKED_CAST")
            val elems = (args[0] as KotlinValueHolder<List<Any?>>).value
            prechargeArrayInt(interpreter, "Array", elems.size, 8L)
            val arr = Array<Any?>(elems.size) { elems[it] }
            GenericArrayValue(arr, typeArgs["T"]!!, interpreter.symbolTable())
        },
        genericFn(
            receiver = null,
            name = "arrayOfNulls",
            returnType = "Array<T?>",
            params = listOf(CustomFunctionParameter("size", "Int")),
        ) { interpreter, _, args, typeArgs ->
            val size = args[0] as Int
            prechargeArrayInt(interpreter, "Array", size, 8L)
            val arr = arrayOfNulls<Any?>(size)
            GenericArrayValue(arr, typeArgs["T"]!!.copyOf(isNullable = true), interpreter.symbolTable())
        },
        genericFn(
            receiver = null,
            name = "emptyArray",
            returnType = "Array<T>",
        ) { interpreter, _, _, typeArgs ->
            GenericArrayValue(emptyArray(), typeArgs["T"]!!, interpreter.symbolTable())
        },
        genericFn(
            name = "get",
            returnType = "T",
            params = listOf(CustomFunctionParameter("index", "Int")),
            modifiers = setOf(FunctionModifier.operator),
        ) { _, recv, args, _ ->
            val arr = unwrapGeneric(recv!!)
            val idx = args[0] as Int
            checkBounds(idx, arr.size)
            arr[idx]
        },
        genericFn(
            name = "set",
            returnType = "Unit",
            params = listOf(
                CustomFunctionParameter("index", "Int"),
                CustomFunctionParameter("value", "T"),
            ),
            modifiers = setOf(FunctionModifier.operator),
        ) { _, recv, args, _ ->
            val arr = unwrapGeneric(recv!!)
            val idx = args[0] as Int
            checkBounds(idx, arr.size)
            arr[idx] = args[1]
            Unit
        },
        genericFn(
            name = "iterator",
            returnType = "Iterator<T>",
            modifiers = setOf(FunctionModifier.operator),
        ) { interpreter, recv, _, typeArgs ->
            val arr = unwrapGeneric(recv!!)
            val st = interpreter.symbolTable()
            val checkHandle = interpreter.captureActiveRunGuard()
            val it = object : Iterator<Any?> {
                var idx = 0
                override fun hasNext(): Boolean {
                    checkHandle()
                    interpreter.checkExecutionAllowed()
                    return idx < arr.size
                }
                override fun next(): Any? {
                    checkHandle()
                    if (idx >= arr.size) throw NoSuchElementException()
                    interpreter.chargeHostWork(1L)
                    return arr[idx++]
                }
            }
            IteratorValue(it, typeArgs["T"]!!, st)
        },
        genericFn(
            name = "contains",
            returnType = "Boolean",
            params = listOf(CustomFunctionParameter("element", "T")),
            modifiers = setOf(FunctionModifier.operator),
        ) { interpreter, recv, args, _ ->
            val arr = unwrapGeneric(recv!!)
            MeteredOps.prechargeLinearWork(interpreter, arr.size)
            val target = args[0]
            var found = false
            for (item in arr) {
                if (item == target) {
                    found = true
                    break
                }
            }
            found
        },
        genericFn(
            receiver = "Array<T>?",
            name = "contentEquals",
            returnType = "Boolean",
            params = listOf(CustomFunctionParameter("other", "Array<T>?")),
            modifiers = setOf(FunctionModifier.infix),
        ) { interpreter, recv, args, _ ->
            val a = unwrapGenericNullable(recv)
            val b = unwrapGenericNullable(args[0])
            when {
                a === b -> true
                a == null || b == null -> false
                a.size != b.size -> false
                else -> {
                    MeteredOps.prechargeLinearWork(interpreter, a.size)
                    var eq = true
                    for (i in a.indices) {
                        if (a[i] != b[i]) {
                            eq = false
                            break
                        }
                    }
                    eq
                }
            }
        },
        genericFn(
            receiver = "Array<T>?",
            name = "contentToString",
            returnType = "String",
        ) { interpreter, recv, _, _ ->
            val arr = unwrapGenericNullable(recv)
            if (arr == null) return@genericFn "null"
            MeteredOps.prechargeLinearWork(interpreter, arr.size)
            val sb = StringBuilder()
            interpreter.chargeAllocation(0L, 2L, 40L)
            sb.append('[')
            for (i in arr.indices) {
                if (i > 0) {
                    interpreter.chargeAllocationWithLength(sb.length.toLong() + 2L, 2L, 2L, 0L)
                    sb.append(", ")
                }
                val part = kotlToString(arr[i])
                if (part.isNotEmpty()) {
                    interpreter.chargeAllocationWithLength(sb.length.toLong() + part.length.toLong(), part.length.toLong(), 2L, 0L)
                    sb.append(part)
                }
            }
            sb.append(']')
            sb.toString()
        },
        genericFn(
            receiver = "Array<T>?",
            name = "contentHashCode",
            returnType = "Int",
        ) { interpreter, recv, _, _ ->
            val arr = unwrapGenericNullable(recv)
            if (arr == null) return@genericFn 0
            MeteredOps.prechargeLinearWork(interpreter, arr.size)
            var h = 1
            for (item in arr) {
                h = 31 * h + (item?.hashCode() ?: 0)
            }
            h
        },
        genericFn(name = "copyOf", returnType = "Array<T>") { interpreter, recv, _, typeArgs ->
            val arr = unwrapGeneric(recv!!)
            prechargeArrayInt(interpreter, "Array", arr.size, 8L)
            MeteredOps.prechargeLinearWork(interpreter, arr.size)
            GenericArrayValue(arr.copyOf(), typeArgs["T"]!!, interpreter.symbolTable())
        },
        genericFn(
            name = "copyOf",
            returnType = "Array<T?>",
            params = listOf(CustomFunctionParameter("newSize", "Int")),
        ) { interpreter, recv, args, typeArgs ->
            val arr = unwrapGeneric(recv!!)
            val newSize = args[0] as Int
            prechargeArrayInt(interpreter, "Array", newSize, 8L)
            MeteredOps.prechargeLinearWork(interpreter, newSize)
            val out = Array<Any?>(newSize) { if (it < arr.size) arr[it] else null }
            GenericArrayValue(out, typeArgs["T"]!!.copyOf(isNullable = true), interpreter.symbolTable())
        },
        genericFn(
            name = "copyOfRange",
            returnType = "Array<T>",
            params = listOf(
                CustomFunctionParameter("fromIndex", "Int"),
                CustomFunctionParameter("toIndex", "Int"),
            ),
        ) { interpreter, recv, args, typeArgs ->
            val arr = unwrapGeneric(recv!!)
            val from = args[0] as Int
            val to = args[1] as Int
            checkRange(from, to, arr.size)
            val len = to - from
            prechargeArrayInt(interpreter, "Array", len, 8L)
            MeteredOps.prechargeLinearWork(interpreter, len)
            GenericArrayValue(arr.copyOfRange(from, to), typeArgs["T"]!!, interpreter.symbolTable())
        },
        genericFn(
            name = "sliceArray",
            returnType = "Array<T>",
            params = listOf(CustomFunctionParameter("indices", "IntRange")),
        ) { interpreter, recv, args, typeArgs ->
            val arr = unwrapGeneric(recv!!)
            val range = (args[0] as KotlinValueHolder<*>).value as IntRange
            val st = interpreter.symbolTable()
            if (range.isEmpty()) {
                prechargeArrayInt(interpreter, "Array", 0, 8L)
                return@genericFn GenericArrayValue(emptyArray(), typeArgs["T"]!!, st)
            }
            checkBounds(range.first, arr.size)
            checkBounds(range.last, arr.size)
            val len = range.last - range.first + 1
            prechargeArrayInt(interpreter, "Array", len, 8L)
            MeteredOps.prechargeLinearWork(interpreter, len)
            GenericArrayValue(arr.copyOfRange(range.first, range.last + 1), typeArgs["T"]!!, st)
        },
        genericFn(
            name = "fill",
            returnType = "Unit",
            params = listOf(
                CustomFunctionParameter("element", "T"),
                CustomFunctionParameter("fromIndex", "Int", defaultValueExpression = "0"),
                CustomFunctionParameter("toIndex", "Int", defaultValueExpression = "size"),
            ),
        ) { interpreter, recv, args, _ ->
            val arr = unwrapGeneric(recv!!)
            val from = args[1] as Int
            val to = args[2] as Int
            checkRange(from, to, arr.size)
            MeteredOps.prechargeLinearWork(interpreter, to - from)
            for (i in from until to) arr[i] = args[0]
            Unit
        },
        genericFn(name = "reverse", returnType = "Unit") { interpreter, recv, _, _ ->
            val arr = unwrapGeneric(recv!!)
            MeteredOps.prechargeLinearWork(interpreter, arr.size)
            arr.reverse()
            Unit
        },
        genericFn(name = "reversedArray", returnType = "Array<T>") { interpreter, recv, _, typeArgs ->
            val arr = unwrapGeneric(recv!!)
            prechargeArrayInt(interpreter, "Array", arr.size, 8L)
            MeteredOps.prechargeLinearWork(interpreter, arr.size)
            GenericArrayValue(arr.reversedArray(), typeArgs["T"]!!, interpreter.symbolTable())
        },
        genericFn(name = "asSequence", returnType = "Sequence<T>") { interpreter, recv, _, typeArgs ->
            val arr = unwrapGeneric(recv!!)
            val st = interpreter.symbolTable()
            val checkHandle = interpreter.captureActiveRunGuard()
            val seq = Sequence {
                object : Iterator<Any?> {
                    var idx = 0
                    override fun hasNext(): Boolean {
                        checkHandle()
                        return idx < arr.size
                    }
                    override fun next(): Any? {
                        checkHandle()
                        if (idx >= arr.size) throw NoSuchElementException()
                        return arr[idx++]
                    }
                }
            }
            SequenceValue(meteredSequence(seq, interpreter), typeArgs["T"]!!, st)
        },
        genericFn(name = "isEmpty", returnType = "Boolean") { _, recv, _, _ ->
            unwrapGeneric(recv!!).isEmpty()
        },
        genericFn(name = "isNotEmpty", returnType = "Boolean") { _, recv, _, _ ->
            unwrapGeneric(recv!!).isNotEmpty()
        },
        genericFn(
            name = "getOrNull",
            returnType = "T?",
            params = listOf(CustomFunctionParameter("index", "Int")),
        ) { _, recv, args, _ ->
            val arr = unwrapGeneric(recv!!)
            val idx = args[0] as Int
            if (idx in arr.indices) arr[idx] else null
        },
        genericFn(
            name = "getOrElse",
            returnType = "T",
            params = listOf(
                CustomFunctionParameter("index", "Int"),
                CustomFunctionParameter("defaultValue", "(Int) -> T"),
            ),
        ) { _, recv, args, _ ->
            val arr = unwrapGeneric(recv!!)
            val idx = args[0] as Int
            if (idx in arr.indices) arr[idx]
            else (args[1] as LambdaValue).execute(arrayOf(idx))
        },
        genericFn(
            name = "indexOf",
            returnType = "Int",
            params = listOf(CustomFunctionParameter("element", "T")),
        ) { interpreter, recv, args, _ ->
            val arr = unwrapGeneric(recv!!)
            MeteredOps.prechargeLinearWork(interpreter, arr.size)
            arr.indexOf(args[0])
        },
        genericFn(name = "first", returnType = "T") { _, recv, _, _ -> unwrapGeneric(recv!!).first() },
        genericFn(name = "last", returnType = "T") { _, recv, _, _ -> unwrapGeneric(recv!!).last() },
        genericFn(name = "firstOrNull", returnType = "T?") { _, recv, _, _ ->
            val arr = unwrapGeneric(recv!!)
            if (arr.isEmpty()) null else arr[0]
        },
        genericFn(name = "lastOrNull", returnType = "T?") { _, recv, _, _ ->
            val arr = unwrapGeneric(recv!!)
            if (arr.isEmpty()) null else arr[arr.lastIndex]
        },
        genericFn(name = "count", returnType = "Int") { _, recv, _, _ ->
            unwrapGeneric(recv!!).size
        },
        genericFn(
            name = "count",
            returnType = "Int",
            params = listOf(CustomFunctionParameter("predicate", "(T) -> Boolean")),
        ) { interpreter, recv, args, _ ->
            val arr = unwrapGeneric(recv!!)
            val pred = args[0] as LambdaValue
            var c = 0
            for (item in arr) {
                interpreter.chargeHostWork(1L)
                if (pred.execute(arrayOf(item)) as Boolean) c++
            }
            c
        },
        genericFn(
            name = "forEach",
            returnType = "Unit",
            params = listOf(CustomFunctionParameter("action", "(T) -> Unit")),
        ) { interpreter, recv, args, _ ->
            val arr = unwrapGeneric(recv!!)
            val action = args[0] as LambdaValue
            for (item in arr) {
                interpreter.chargeHostWork(1L)
                action.execute(arrayOf(item))
            }
            Unit
        },
        genericFn(
            name = "forEachIndexed",
            returnType = "Unit",
            params = listOf(CustomFunctionParameter("action", "(Int, T) -> Unit")),
        ) { interpreter, recv, args, _ ->
            val arr = unwrapGeneric(recv!!)
            val action = args[0] as LambdaValue
            for (i in arr.indices) {
                interpreter.chargeHostWork(1L)
                action.execute(arrayOf(i, arr[i]))
            }
            Unit
        },
        genericFn(
            name = "map",
            returnType = "List<R>",
            params = listOf(CustomFunctionParameter("transform", "(T) -> R")),
            typeParams = listOf(TypeParameter("T", null), TypeParameter("R", null)),
        ) { interpreter, recv, args, typeArgs ->
            val arr = unwrapGeneric(recv!!)
            MeteredOps.prechargeListInit(interpreter, arr.size)
            val transform = args[0] as LambdaValue
            val out = ArrayList<Any?>(arr.size)
            for (item in arr) {
                interpreter.chargeHostWork(1L)
                out += transform.execute(arrayOf(item))
            }
            ListValue(out, typeArgs["R"]!!, interpreter.symbolTable())
        },
        genericFn(
            name = "filter",
            returnType = "List<T>",
            params = listOf(CustomFunctionParameter("predicate", "(T) -> Boolean")),
        ) { interpreter, recv, args, typeArgs ->
            val arr = unwrapGeneric(recv!!)
            val pred = args[0] as LambdaValue
            val out = ArrayList<Any?>()
            for (item in arr) {
                interpreter.chargeHostWork(1L)
                if (pred.execute(arrayOf(item)) as Boolean) {
                    interpreter.chargeAllocationWithLength(out.size.toLong() + 1L, 1L, 16L, 0L)
                    out += item
                }
            }
            ListValue(out, typeArgs["T"]!!, interpreter.symbolTable())
        },
        genericFn(
            receiver = "Array<T?>",
            name = "filterNotNull",
            returnType = "List<T>",
            typeParams = listOf(TypeParameter("T", "Any")),
        ) { interpreter, recv, _, typeArgs ->
            val arr = unwrapGeneric(recv!!)
            MeteredOps.prechargeLinearWork(interpreter, arr.size)
            val out = ArrayList<Any?>()
            for (item in arr) {
                if (item != null) {
                    interpreter.chargeAllocationWithLength(out.size.toLong() + 1L, 1L, 16L, 0L)
                    out += item
                }
            }
            ListValue(out, typeArgs["T"]!!, interpreter.symbolTable())
        },
        genericFn(name = "toList", returnType = "List<T>") { interpreter, recv, _, typeArgs ->
            val arr = unwrapGeneric(recv!!)
            MeteredOps.prechargeLinearWork(interpreter, arr.size)
            MeteredOps.prechargeListInit(interpreter, arr.size)
            ListValue(arr.toList(), typeArgs["T"]!!, interpreter.symbolTable())
        },
        genericFn(name = "toMutableList", returnType = "MutableList<T>") { interpreter, recv, _, typeArgs ->
            val arr = unwrapGeneric(recv!!)
            MeteredOps.prechargeLinearWork(interpreter, arr.size)
            MeteredOps.prechargeListInit(interpreter, arr.size)
            MutableListValue(arr.toMutableList(), typeArgs["T"]!!, interpreter.symbolTable())
        },
        genericFn(name = "asList", returnType = "List<T>") { interpreter, recv, _, typeArgs ->
            val arr = unwrapGeneric(recv!!)
            MeteredOps.prechargeLinearWork(interpreter, arr.size)
            MeteredOps.prechargeListInit(interpreter, arr.size)
            ListValue(arr.toList(), typeArgs["T"]!!, interpreter.symbolTable())
        },
        genericFn(name = "toSet", returnType = "Set<T>") { interpreter, recv, _, typeArgs ->
            val arr = unwrapGeneric(recv!!)
            MeteredOps.prechargeLinearWork(interpreter, arr.size)
            interpreter.chargeAllocation(arr.size.toLong(), 32L, 48L)
            SetValue(arr.toSet(), typeArgs["T"]!!, interpreter.symbolTable())
        },
        genericFn(
            name = "plus",
            returnType = "Array<T>",
            params = listOf(CustomFunctionParameter("element", "T")),
            modifiers = setOf(FunctionModifier.operator),
        ) { interpreter, recv, args, typeArgs ->
            val arr = unwrapGeneric(recv!!)
            prechargeArray(interpreter, "Array", arr.size.toLong() + 1L, 8L)
            MeteredOps.prechargeLinearWork(interpreter, arr.size)
            GenericArrayValue(arr.plus(element = args[0]), typeArgs["T"]!!, interpreter.symbolTable())
        },
        genericFn(
            name = "plus",
            returnType = "Array<T>",
            params = listOf(CustomFunctionParameter("elements", "Array<T>")),
            modifiers = setOf(FunctionModifier.operator),
        ) { interpreter, recv, args, typeArgs ->
            val a = unwrapGeneric(recv!!)
            val b = unwrapGeneric(args[0])
            prechargeArray(interpreter, "Array", a.size.toLong() + b.size.toLong(), 8L)
            MeteredOps.prechargeLinearWork(interpreter, a.size + b.size)
            GenericArrayValue(a.plus(elements = b), typeArgs["T"]!!, interpreter.symbolTable())
        },
    )

    // ByteArray constructors & missing helpers complementing ByteLibModule without duplicating Byte.kt
    private val byteArrayExtensionProperties: List<ExtensionProperty> = listOf(
        ExtensionProperty(
            declaredName = "indices",
            receiver = "ByteArray",
            type = "IntRange",
            getter = { interpreter, recv, _ ->
                IntRangeValue(0 until ((recv as KotlinValueHolder<*>).value as ByteArray).size, interpreter.symbolTable())
            },
        ),
    )

    private val byteArrayExtensionFunctions: List<CustomFunctionDefinition> = listOf(
        CustomFunctionDefinition(
            receiverType = null,
            functionName = "ByteArray",
            returnType = "ByteArray",
            parameterTypes = listOf(CustomFunctionParameter("size", "Int")),
            executable = { interpreter, _, args, _ ->
                val size = args[0] as Int
                prechargeArrayInt(interpreter, "ByteArray", size, 1L)
                ByteArrayValue(ByteArray(size), interpreter.symbolTable())
            },
            position = ARR_POS,
        ),
        CustomFunctionDefinition(
            receiverType = null,
            functionName = "ByteArray",
            returnType = "ByteArray",
            parameterTypes = listOf(
                CustomFunctionParameter("size", "Int"),
                CustomFunctionParameter("init", "(Int) -> Byte"),
            ),
            executable = { interpreter, _, args, _ ->
                val size = args[0] as Int
                val init = args[1] as LambdaValue
                prechargeArrayInt(interpreter, "ByteArray", size, 1L)
                val arr = ByteArray(size)
                val st = interpreter.symbolTable()
                for (i in 0 until size) {
                    interpreter.chargeHostWork(1L)
                    arr[i] = init.execute(arrayOf(i)) as Byte
                }
                ByteArrayValue(arr, st)
            },
            position = ARR_POS,
        ),
        CustomFunctionDefinition(
            receiverType = "ByteArray",
            functionName = "asSequence",
            returnType = "Sequence<Byte>",
            parameterTypes = emptyList(),
            executable = { interpreter, recv, _, _ ->
                val arr = (recv as KotlinValueHolder<*>).value as ByteArray
                val st = interpreter.symbolTable()
                val checkHandle = interpreter.captureActiveRunGuard()
                val seq = Sequence {
                    object : Iterator<Any?> {
                        var idx = 0
                        override fun hasNext(): Boolean {
                            checkHandle()
                            return idx < arr.size
                        }
                        override fun next(): Any? {
                            checkHandle()
                            if (idx >= arr.size) throw NoSuchElementException()
                            return arr[idx++]
                        }
                    }
                }
                SequenceValue(meteredSequence(seq, interpreter), st.ByteType, st)
            },
            position = ARR_POS,
        ),
        CustomFunctionDefinition(
            receiverType = "ByteArray",
            functionName = "isEmpty",
            returnType = "Boolean",
            parameterTypes = emptyList(),
            executable = { _, recv, _, _ ->
                ((recv as KotlinValueHolder<*>).value as ByteArray).isEmpty()
            },
            position = ARR_POS,
        ),
        CustomFunctionDefinition(
            receiverType = "ByteArray",
            functionName = "isNotEmpty",
            returnType = "Boolean",
            parameterTypes = emptyList(),
            executable = { _, recv, _, _ ->
                ((recv as KotlinValueHolder<*>).value as ByteArray).isNotEmpty()
            },
            position = ARR_POS,
        ),
        CustomFunctionDefinition(
            receiverType = "ByteArray",
            functionName = "contains",
            returnType = "Boolean",
            parameterTypes = listOf(CustomFunctionParameter("element", "Byte")),
            modifiers = setOf(FunctionModifier.operator),
            executable = { interpreter, recv, args, _ ->
                val arr = (recv as KotlinValueHolder<*>).value as ByteArray
                MeteredOps.prechargeLinearWork(interpreter, arr.size)
                arr.contains(args[0] as Byte)
            },
            position = ARR_POS,
        ),
        CustomFunctionDefinition(
            receiverType = "ByteArray",
            functionName = "sliceArray",
            returnType = "ByteArray",
            parameterTypes = listOf(CustomFunctionParameter("indices", "IntRange")),
            executable = { interpreter, recv, args, _ ->
                val arr = (recv as KotlinValueHolder<*>).value as ByteArray
                val range = (args[0] as KotlinValueHolder<*>).value as IntRange
                val st = interpreter.symbolTable()
                if (range.isEmpty()) {
                    prechargeArrayInt(interpreter, "ByteArray", 0, 1L)
                    ByteArrayValue(ByteArray(0), st)
                } else {
                    checkBounds(range.first, arr.size)
                    checkBounds(range.last, arr.size)
                    val len = range.last - range.first + 1
                    prechargeArrayInt(interpreter, "ByteArray", len, 1L)
                    MeteredOps.prechargeLinearWork(interpreter, len)
                    ByteArrayValue(arr.copyOfRange(range.first, range.last + 1), st)
                }
            },
            position = ARR_POS,
        ),
    )

    override val classes: List<ProvidedClassDefinition> =
        primitiveSpecs.map { it.clazz } + ArrayClass.clazz

    override val properties: List<ExtensionProperty> =
        primitiveSpecs.flatMap { it.properties() } + genericArrayProperties + byteArrayExtensionProperties

    override val globalProperties: List<GlobalProperty> = emptyList()

    override val functions: List<CustomFunctionDefinition> =
        primitiveSpecs.flatMap { it.functions() } + genericArrayFunctions + byteArrayExtensionFunctions
}
