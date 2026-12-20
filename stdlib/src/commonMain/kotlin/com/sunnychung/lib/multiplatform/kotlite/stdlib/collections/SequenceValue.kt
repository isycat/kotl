package com.sunnychung.lib.multiplatform.kotlite.stdlib.collections

import com.sunnychung.lib.multiplatform.kotlite.Interpreter
import com.sunnychung.lib.multiplatform.kotlite.model.BooleanValue
import com.sunnychung.lib.multiplatform.kotlite.model.ComparableRuntimeValue
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionParameter
import com.sunnychung.lib.multiplatform.kotlite.model.DataType
import com.sunnychung.lib.multiplatform.kotlite.model.DelegatedValue
import com.sunnychung.lib.multiplatform.kotlite.model.DoubleValue
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionModifier
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.IteratorValue
import com.sunnychung.lib.multiplatform.kotlite.model.KotlinValueHolder
import com.sunnychung.lib.multiplatform.kotlite.model.LambdaValue
import com.sunnychung.lib.multiplatform.kotlite.model.ListValue
import com.sunnychung.lib.multiplatform.kotlite.model.LongValue
import com.sunnychung.lib.multiplatform.kotlite.model.NullValue
import com.sunnychung.lib.multiplatform.kotlite.model.NumberValue
import com.sunnychung.lib.multiplatform.kotlite.model.PairValue
import com.sunnychung.lib.multiplatform.kotlite.model.ProvidedClassDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.RuntimeValue
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import com.sunnychung.lib.multiplatform.kotlite.model.SymbolTable
import com.sunnychung.lib.multiplatform.kotlite.model.TypeParameter
import com.sunnychung.lib.multiplatform.kotlite.model.UnitValue
import com.sunnychung.lib.multiplatform.kotlite.stdlib.MeteredOps
import com.sunnychung.lib.multiplatform.kotlite.stdlib.MeteredSequenceWrapper
import com.sunnychung.lib.multiplatform.kotlite.stdlib.meteredSequence
import com.sunnychung.lib.multiplatform.kotlite.util.wrapPrimitiveValueAsRuntimeValue

private val POSITION = SourcePosition("Collections", 1, 1)

fun SequenceValue(value: Sequence<RuntimeValue>, typeArgument: DataType, symbolTable: SymbolTable) =
    DelegatedValue<Sequence<RuntimeValue>>(value, SequenceClass.clazz, listOf(typeArgument), symbolTable)

/**
 * Kotlin's `Sequence<T>`: Kotlin's own lazy sequence of the script's values, so each step runs only when a terminal
 * operation asks for it and an endless `generateSequence` can be taken from. The builders `sequence { yield(x) }` and
 * `iterator { }` suspend, which the interpreter cannot, and are not offered.
 */
object SequenceClass {
    val clazz = ProvidedClassDefinition(
        fullQualifiedName = "Sequence",
        typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = null)),
        isInstanceCreationAllowed = false,
        primaryConstructorParameters = emptyList(),
        constructInstance = { _, _, _ -> throw UnsupportedOperationException() },
        position = POSITION,
    )

    /** What one native function sees: the interpreter, its receiver's sequence, its arguments and type arguments. */
    private class Call(val interpreter: Interpreter, val receiver: RuntimeValue?, val args: List<RuntimeValue>, val typeArgs: Map<String, DataType>) {
        @Suppress("UNCHECKED_CAST")
        val sequence: Sequence<RuntimeValue>
            get() {
                interpreter.checkHandleActive(receiver)
                return meteredSequence((receiver as DelegatedValue<Sequence<RuntimeValue>>).value, interpreter)
            }

        val symbols: SymbolTable get() = interpreter.symbolTable()

        fun type(name: String): DataType = typeArgs[name]!!

        fun lambda(index: Int): LambdaValue = args[index] as LambdaValue

        fun of(index: Int): (RuntimeValue) -> RuntimeValue = lambda(index).let { f -> { x -> f.execute(arrayOf(x)) } }

        fun of2(index: Int): (RuntimeValue, RuntimeValue) -> RuntimeValue = lambda(index).let { f -> { a, b -> f.execute(arrayOf(a, b)) } }

        fun test(index: Int): (RuntimeValue) -> Boolean = of(index).let { f -> { x -> (f(x) as BooleanValue).value } }

        fun intArg(index: Int): Int = (args[index] as IntValue).value

        val receiverDepth: Int
            get() = ((receiver as? DelegatedValue<*>)?.value as? MeteredSequenceWrapper)?.depth ?: 0

        fun sequenceOf(values: Sequence<RuntimeValue>, typeName: String = "T") =
            SequenceValue(meteredSequence(values, interpreter, depth = receiverDepth + 1), type(typeName), symbols)

        fun listOf(values: List<RuntimeValue>, typeName: String = "T") = ListValue(values, type(typeName), symbols)

        fun boolean(value: Boolean) = BooleanValue(value, symbols)

        fun int(value: Int) = IntValue(value, symbols)

        fun collectList(): MutableList<RuntimeValue> {
            val out = ArrayList<RuntimeValue>()
            for (item in sequence) {
                interpreter.chargeAllocationWithLength(out.size.toLong() + 1L, 1L, 16L, 0L)
                out += item
            }
            return out
        }

        fun collectSet(): LinkedHashSet<RuntimeValue> {
            val out = LinkedHashSet<RuntimeValue>()
            for (item in sequence) {
                if (out.add(item)) {
                    interpreter.chargeAllocationWithLength(out.size.toLong(), 1L, 32L, 0L)
                }
            }
            return out
        }

        fun collectJoined(separator: String, transform: (RuntimeValue) -> String): String {
            val sb = StringBuilder()
            interpreter.chargeAllocation(0L, 2L, 40L)
            var first = true
            for (item in sequence) {
                if (!first) {
                    if (separator.isNotEmpty()) {
                        val len = separator.length.toLong()
                        interpreter.chargeAllocationWithLength(sb.length.toLong() + len, len, 2L, 0L)
                        sb.append(separator)
                    }
                } else {
                    first = false
                }
                val part = transform(item)
                if (part.isNotEmpty()) {
                    val len = part.length.toLong()
                    interpreter.chargeAllocationWithLength(sb.length.toLong() + len, len, 2L, 0L)
                    sb.append(part)
                }
            }
            return sb.toString()
        }
    }

    private fun define(
        name: String,
        returns: String,
        parameters: List<String> = emptyList(),
        receiver: String? = "Sequence<T>",
        typeParameters: String = "T",
        modifiers: Set<FunctionModifier> = emptySet(),
        run: Call.() -> RuntimeValue,
    ) = CustomFunctionDefinition(
        position = POSITION,
        receiverType = receiver,
        functionName = name,
        returnType = returns,
        typeParameters = typeParameters.split(",").map { it.trim() }.filter { it.isNotEmpty() }.map { written ->
            written.split(":").let { TypeParameter(it[0].trim(), it.getOrNull(1)?.trim()) }
        },
        parameterTypes = parameters.map { written ->
            val (parameter, type) = written.split(":", limit = 2).map { it.trim() }
            val isVararg = parameter.startsWith("vararg ")
            CustomFunctionParameter(parameter.removePrefix("vararg "), type, modifiers = if (isVararg) setOf("vararg") else emptySet())
        },
        modifiers = modifiers,
        executable = { interpreter, receiver, args, typeArgs -> Call(interpreter, receiver, args, typeArgs).run() },
    )

    @Suppress("UNCHECKED_CAST")
    private fun compare(a: RuntimeValue, b: RuntimeValue): Int = when {
        a === b -> 0
        a == NullValue -> -1
        b == NullValue -> 1
        else -> (a as ComparableRuntimeValue<Comparable<Any>, Any>).compareTo(b as ComparableRuntimeValue<Comparable<Any>, Any>)
    }

    private val ORDER = Comparator<RuntimeValue>(::compare)

    private fun Call.elementsOf(value: RuntimeValue, typeName: String): Sequence<RuntimeValue> =
        ((value as KotlinValueHolder<*>).value as Iterable<*>).asSequence().map { it as? RuntimeValue ?: wrapPrimitiveValueAsRuntimeValue(it, type(typeName), symbols) }

    /** Making a sequence: of values, of a collection or a range, or from a seed and a step. */
    private val makers = listOf(
        define("sequenceOf", "Sequence<T>", listOf("vararg elements: T"), receiver = null) {
            sequenceOf(((args[0] as KotlinValueHolder<*>).value as List<*>).map { it as RuntimeValue }.asSequence())
        },
        define("emptySequence", "Sequence<T>", receiver = null) { sequenceOf(emptySequence()) },
        define("asSequence", "Sequence<T>", receiver = "Iterable<T>") { sequenceOf(elementsOf(receiver!!, "T")) },
        define("asSequence", "Sequence<T>", receiver = "PrimitiveIterable<T>") { sequenceOf(elementsOf(receiver!!, "T")) },
        define("generateSequence", "Sequence<T>", listOf("seed: T?", "nextFunction: (T) -> T?"), receiver = null, typeParameters = "T : Any") {
            val next = of(1)
            sequenceOf(generateSequence(args[0].takeIf { it != NullValue }) { current -> next(current).takeIf { it != NullValue } })
        },
        define("generateSequence", "Sequence<T>", listOf("nextFunction: () -> T?"), receiver = null, typeParameters = "T : Any") {
            val next = lambda(0)
            sequenceOf(generateSequence { next.execute(arrayOf()).takeIf { it != NullValue } })
        },
        define("iterator", "Iterator<T>", modifiers = setOf(FunctionModifier.operator)) { IteratorValue(sequence.iterator(), type("T"), symbols) },
    )

    /** The lazy steps: each gives a sequence that runs only as far as it is read. */
    private val steps = listOf(
        define("map", "Sequence<R>", listOf("transform: (T) -> R"), typeParameters = "T, R") { sequenceOf(sequence.map(of(0)), "R") },
        define("mapIndexed", "Sequence<R>", listOf("transform: (index: Int, T) -> R"), typeParameters = "T, R") {
            val f = of2(0)
            sequenceOf(sequence.mapIndexed { i, x -> f(int(i), x) }, "R")
        },
        define("mapNotNull", "Sequence<R>", listOf("transform: (T) -> R?"), typeParameters = "T, R : Any") {
            val f = of(0)
            sequenceOf(sequence.mapNotNull { x -> f(x).takeIf { it != NullValue } }, "R")
        },
        define("filter", "Sequence<T>", listOf("predicate: (T) -> Boolean")) { sequenceOf(sequence.filter(test(0))) },
        define("filterNot", "Sequence<T>", listOf("predicate: (T) -> Boolean")) { sequenceOf(sequence.filterNot(test(0))) },
        define("filterIndexed", "Sequence<T>", listOf("predicate: (index: Int, T) -> Boolean")) {
            val f = of2(0)
            sequenceOf(sequence.filterIndexed { i, x -> (f(int(i), x) as BooleanValue).value })
        },
        define("take", "Sequence<T>", listOf("n: Int")) { sequenceOf(sequence.take(intArg(0))) },
        define("drop", "Sequence<T>", listOf("n: Int")) { sequenceOf(sequence.drop(intArg(0))) },
        define("takeWhile", "Sequence<T>", listOf("predicate: (T) -> Boolean")) { sequenceOf(sequence.takeWhile(test(0))) },
        define("dropWhile", "Sequence<T>", listOf("predicate: (T) -> Boolean")) { sequenceOf(sequence.dropWhile(test(0))) },
        define("distinct", "Sequence<T>") {
            val interp = interpreter
            val src = sequence
            sequenceOf(Sequence {
                val seen = HashSet<RuntimeValue>()
                val it = src.iterator()
                var hasNextCached: Boolean? = null
                var nextItem: RuntimeValue? = null
                object : Iterator<RuntimeValue> {
                    private fun advance() {
                        while (it.hasNext()) {
                            val candidate = it.next()
                            if (seen.add(candidate)) {
                                interp.chargeAllocationWithLength(seen.size.toLong(), 1L, 32L, 0L)
                                nextItem = candidate
                                hasNextCached = true
                                return
                            }
                        }
                        hasNextCached = false
                    }
                    override fun hasNext(): Boolean {
                        if (hasNextCached == null) advance()
                        return hasNextCached!!
                    }
                    override fun next(): RuntimeValue {
                        if (!hasNext()) throw NoSuchElementException()
                        hasNextCached = null
                        return nextItem!!
                    }
                }
            })
        },
        define("distinctBy", "Sequence<T>", listOf("selector: (T) -> K"), typeParameters = "T, K") {
            val f = of(0)
            val interp = interpreter
            val src = sequence
            sequenceOf(Sequence {
                val seen = HashSet<RuntimeValue>()
                val it = src.iterator()
                var hasNextCached: Boolean? = null
                var nextItem: RuntimeValue? = null
                object : Iterator<RuntimeValue> {
                    private fun advance() {
                        while (it.hasNext()) {
                            val candidate = it.next()
                            if (seen.add(f(candidate))) {
                                interp.chargeAllocationWithLength(seen.size.toLong(), 1L, 32L, 0L)
                                nextItem = candidate
                                hasNextCached = true
                                return
                            }
                        }
                        hasNextCached = false
                    }
                    override fun hasNext(): Boolean {
                        if (hasNextCached == null) advance()
                        return hasNextCached!!
                    }
                    override fun next(): RuntimeValue {
                        if (!hasNext()) throw NoSuchElementException()
                        hasNextCached = null
                        return nextItem!!
                    }
                }
            })
        },
        define("onEach", "Sequence<T>", listOf("action: (T) -> Unit")) { sequenceOf(sequence.onEach { of(0)(it) }) },
        define("flatMap", "Sequence<R>", listOf("transform: (T) -> Sequence<R>"), typeParameters = "T, R") {
            val f = of(0)
            @Suppress("UNCHECKED_CAST")
            sequenceOf(sequence.flatMap { x -> (f(x) as DelegatedValue<Sequence<RuntimeValue>>).value }, "R")
        },
        define("flatMap", "Sequence<R>", listOf("transform: (T) -> Iterable<R>"), typeParameters = "T, R") {
            val f = of(0)
            sequenceOf(sequence.flatMap { x -> elementsOf(f(x), "R") }, "R")
        },
        define("zip", "Sequence<Pair<T, R>>", listOf("other: Sequence<R>"), typeParameters = "T, R") {
            interpreter.checkHandleActive(args[0])
            @Suppress("UNCHECKED_CAST")
            val other = (args[0] as DelegatedValue<Sequence<RuntimeValue>>).value
            val otherDepth = (other as? MeteredSequenceWrapper)?.depth ?: 0
            val zipped = sequence.zip(other) { a, b -> PairValue(a to b, type("T"), type("R"), symbols) }
            SequenceValue(meteredSequence(zipped, interpreter, depth = maxOf(receiverDepth, otherDepth) + 1), PairValue(UnitValue to UnitValue, type("T"), type("R"), symbols).type(), symbols)
        },
        define("zipWithNext", "Sequence<R>", listOf("transform: (a: T, b: T) -> R"), typeParameters = "T, R") {
            val f = of2(0)
            sequenceOf(sequence.zipWithNext { a, b -> f(a, b) }, "R")
        },
        define("runningFold", "Sequence<R>", listOf("initial: R", "operation: (acc: R, T) -> R"), typeParameters = "T, R") {
            val f = of2(1)
            sequenceOf(sequence.runningFold(args[0]) { acc, x -> f(acc, x) }, "R")
        },
        define("chunked", "Sequence<List<T>>", listOf("size: Int")) {
            val t = type("T")
            val chunkSize = intArg(0)
            MeteredOps.prechargeListInit(interpreter, chunkSize)
            SequenceValue(
                meteredSequence(
                    sequence.chunked(chunkSize).map { chunk ->
                        interpreter.chargeAllocation(chunk.size.toLong(), 16L, 40L)
                        ListValue(chunk, t, symbols)
                    },
                    interpreter,
                    depth = receiverDepth + 1,
                ),
                ListValue(emptyList(), t, symbols).type(),
                symbols,
            )
        },
        define("windowed", "Sequence<List<T>>", listOf("size: Int", "step: Int")) {
            val t = type("T")
            val windowSize = intArg(0)
            val stepSize = intArg(1)
            MeteredOps.prechargeListInit(interpreter, windowSize)
            SequenceValue(
                meteredSequence(
                    sequence.windowed(windowSize, stepSize).map { window ->
                        interpreter.chargeAllocation(window.size.toLong(), 16L, 40L)
                        ListValue(window, t, symbols)
                    },
                    interpreter,
                    depth = receiverDepth + 1,
                ),
                ListValue(emptyList(), t, symbols).type(),
                symbols,
            )
        },
        define("plus", "Sequence<T>", listOf("element: T"), modifiers = setOf(FunctionModifier.operator)) { sequenceOf(sequence + args[0]) },
        define("sortedBy", "Sequence<T>", listOf("selector: (T) -> R?"), typeParameters = "T, R : Comparable<R>") {
            val f = of(0)
            val interp = interpreter
            val src = sequence
            sequenceOf(Sequence {
                val items = ArrayList<RuntimeValue>()
                for (item in src) {
                    interp.chargeAllocationWithLength(items.size.toLong() + 1L, 1L, 16L, 0L)
                    items += item
                }
                items.sortWith { a, b ->
                    interp.chargeHostWork(1L)
                    compare(f(a), f(b))
                }
                items.iterator()
            })
        },
        define("sorted", "Sequence<T>", typeParameters = "T : Comparable<T>") {
            val interp = interpreter
            val src = sequence
            sequenceOf(Sequence {
                val items = ArrayList<RuntimeValue>()
                for (item in src) {
                    interp.chargeAllocationWithLength(items.size.toLong() + 1L, 1L, 16L, 0L)
                    items += item
                }
                items.sortWith { a, b ->
                    interp.chargeHostWork(1L)
                    compare(a, b)
                }
                items.iterator()
            })
        },
    )

    /** The terminal operations: each reads the sequence as far as it needs. */
    private val ends = listOf(
        define("toList", "List<T>") { listOf(collectList()) },
        define("toMutableList", "MutableList<T>") { MutableListValue(collectList(), type("T"), symbols) },
        define("toSet", "Set<T>") { SetValue(collectSet(), type("T"), symbols) },
        define("first", "T") { sequence.first() },
        define("first", "T", listOf("predicate: (T) -> Boolean")) { sequence.first(test(0)) },
        define("firstOrNull", "T?") { sequence.firstOrNull() ?: NullValue },
        define("firstOrNull", "T?", listOf("predicate: (T) -> Boolean")) { sequence.firstOrNull(test(0)) ?: NullValue },
        define("last", "T") { sequence.last() },
        define("lastOrNull", "T?") { sequence.lastOrNull() ?: NullValue },
        define("find", "T?", listOf("predicate: (T) -> Boolean")) { sequence.find(test(0)) ?: NullValue },
        define("elementAt", "T", listOf("index: Int")) { sequence.elementAt(intArg(0)) },
        define("count", "Int") { int(sequence.count()) },
        define("count", "Int", listOf("predicate: (T) -> Boolean")) { int(sequence.count(test(0))) },
        define("any", "Boolean") { boolean(sequence.any()) },
        define("any", "Boolean", listOf("predicate: (T) -> Boolean")) { boolean(sequence.any(test(0))) },
        define("all", "Boolean", listOf("predicate: (T) -> Boolean")) { boolean(sequence.all(test(0))) },
        define("none", "Boolean", listOf("predicate: (T) -> Boolean")) { boolean(sequence.none(test(0))) },
        define("contains", "Boolean", listOf("element: T"), modifiers = setOf(FunctionModifier.operator)) { boolean(sequence.contains(args[0])) },
        define("indexOf", "Int", listOf("element: T")) { int(sequence.indexOf(args[0])) },
        define("forEach", "Unit", listOf("action: (T) -> Unit")) {
            val f = of(0)
            sequence.forEach { f(it) }
            UnitValue
        },
        define("forEachIndexed", "Unit", listOf("action: (index: Int, T) -> Unit")) {
            val f = of2(0)
            sequence.forEachIndexed { i, x -> f(int(i), x) }
            UnitValue
        },
        define("fold", "R", listOf("initial: R", "operation: (acc: R, T) -> R"), typeParameters = "T, R") {
            val f = of2(1)
            sequence.fold(args[0]) { acc, x -> f(acc, x) }
        },
        define("reduce", "T", listOf("operation: (acc: T, T) -> T")) {
            val f = of2(0)
            sequence.reduce { acc, x -> f(acc, x) }
        },
        define("maxOrNull", "T?", typeParameters = "T : Comparable<T>") { sequence.maxWithOrNull(ORDER) ?: NullValue },
        define("minOrNull", "T?", typeParameters = "T : Comparable<T>") { sequence.minWithOrNull(ORDER) ?: NullValue },
        define("max", "T", typeParameters = "T : Comparable<T>") { sequence.maxWith(ORDER) },
        define("min", "T", typeParameters = "T : Comparable<T>") { sequence.minWith(ORDER) },
        define("maxBy", "T", listOf("selector: (T) -> R"), typeParameters = "T, R : Comparable<R>") {
            val f = of(0)
            sequence.maxWith { a, b -> compare(f(a), f(b)) }
        },
        define("minBy", "T", listOf("selector: (T) -> R"), typeParameters = "T, R : Comparable<R>") {
            val f = of(0)
            sequence.minWith { a, b -> compare(f(a), f(b)) }
        },
        define("joinToString", "String", listOf("separator: String")) {
            StringValue(collectJoined((args[0] as StringValue).value) { it.convertToString() }, symbols)
        },
        define("joinToString", "String", listOf("separator: String", "transform: (T) -> String")) {
            val f = of(1)
            StringValue(collectJoined((args[0] as StringValue).value) { (f(it) as StringValue).value }, symbols)
        },
        define("joinToString", "String") { StringValue(collectJoined(", ") { it.convertToString() }, symbols) },
    ) + listOf("Int", "Long", "Double").flatMap { type ->
        listOf(
            define("sum", type, receiver = "Sequence<$type>", typeParameters = "") {
                val numbers = sequence.map { (it as NumberValue<*>).value }
                when (type) {
                    "Int" -> IntValue(numbers.sumOf { it.toInt() }, symbols)
                    "Long" -> LongValue(numbers.sumOf { it.toLong() }, symbols)
                    else -> DoubleValue(numbers.sumOf { it.toDouble() }, symbols)
                }
            },
            define("average", "Double", receiver = "Sequence<$type>", typeParameters = "") {
                DoubleValue(sequence.map { (it as NumberValue<*>).value.toDouble() }.average(), symbols)
            },
            define("sumOf", type, listOf("selector: (T) -> $type")) {
                val f = of(0)
                val numbers = sequence.map { (f(it) as NumberValue<*>).value }
                when (type) {
                    "Int" -> IntValue(numbers.sumOf { it.toInt() }, symbols)
                    "Long" -> LongValue(numbers.sumOf { it.toLong() }, symbols)
                    else -> DoubleValue(numbers.sumOf { it.toDouble() }, symbols)
                }
            },
        )
    }

    val functions: List<CustomFunctionDefinition> = makers + steps + ends
}
