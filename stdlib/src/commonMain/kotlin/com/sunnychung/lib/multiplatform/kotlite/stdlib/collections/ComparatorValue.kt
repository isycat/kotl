package com.sunnychung.lib.multiplatform.kotlite.stdlib.collections

import com.sunnychung.lib.multiplatform.kotlite.Interpreter
import com.sunnychung.lib.multiplatform.kotlite.error.ExecutionLimitException
import com.sunnychung.lib.multiplatform.kotlite.error.LimitKind
import com.sunnychung.lib.multiplatform.kotlite.model.ComparableRuntimeValue
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionParameter
import com.sunnychung.lib.multiplatform.kotlite.model.DataType
import com.sunnychung.lib.multiplatform.kotlite.model.DelegatedValue
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionModifier
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.KotlinValueHolder
import com.sunnychung.lib.multiplatform.kotlite.model.LambdaValue
import com.sunnychung.lib.multiplatform.kotlite.model.ListValue
import com.sunnychung.lib.multiplatform.kotlite.model.NullValue
import com.sunnychung.lib.multiplatform.kotlite.model.ProvidedClassDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.RuntimeValue
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.SymbolTable
import com.sunnychung.lib.multiplatform.kotlite.model.TypeParameter
import com.sunnychung.lib.multiplatform.kotlite.model.UnitValue
import com.sunnychung.lib.multiplatform.kotlite.stdlib.MeteredOps
import com.sunnychung.lib.multiplatform.kotlite.util.wrapPrimitiveValueAsRuntimeValue

private val POSITION = SourcePosition("Collections", 1, 1)

fun ComparatorValue(comparator: Comparator<RuntimeValue>, typeArgument: DataType, symbolTable: SymbolTable) =
    DelegatedValue<Comparator<RuntimeValue>>(comparator, ComparatorClass.clazz, listOf(typeArgument), symbolTable)

/**
 * Kotlin's `Comparator<T>` and what makes and uses one: `compareBy`, `thenBy`, `reversed`, `sortedWith`, `maxWith`.
 * Values compare as Kotlin's `compareValues` does: by their own `compareTo`, a null before everything else.
 */
object ComparatorClass {
    val clazz = ProvidedClassDefinition(
        fullQualifiedName = "Comparator",
        typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = null)),
        isInstanceCreationAllowed = false,
        primaryConstructorParameters = emptyList(),
        constructInstance = { _, _, _ -> throw UnsupportedOperationException() },
        position = POSITION,
    )

    private val T = listOf(TypeParameter(name = "T", typeUpperBound = null))
    private val COMPARABLE_T = listOf(TypeParameter(name = "T", typeUpperBound = "Comparable<T>"))
    private const val SELECTOR = "(T) -> Comparable<*>?"

    @Suppress("UNCHECKED_CAST")
    private fun compareValues(a: RuntimeValue?, b: RuntimeValue?): Int = when {
        a === b -> 0
        a == null || a == NullValue -> -1
        b == null || b == NullValue -> 1
        else -> (a as ComparableRuntimeValue<Comparable<Any>, Any>).compareTo(b as ComparableRuntimeValue<Comparable<Any>, Any>)
    }

    /** Reversing wrapper that cancels double-reversal to prevent unbounded wrapper stacking. */
    private class FlatReversedComparator(val base: Comparator<RuntimeValue>) : Comparator<RuntimeValue> {
        override fun compare(a: RuntimeValue, b: RuntimeValue): Int = base.compare(b, a)
    }

    /** Depth-bounded metered comparator preventing unbounded wrapper stacking (`reversed`/`then`). */
    private class BoundedComparator(
        val delegate: Comparator<RuntimeValue>,
        val depth: Int,
    ) : Comparator<RuntimeValue> {
        override fun compare(a: RuntimeValue, b: RuntimeValue): Int = delegate.compare(a, b)
    }

    private fun wrapDepth(interpreter: Interpreter, comparator: Comparator<RuntimeValue>, depth: Int): Comparator<RuntimeValue> {
        val maxDepth = interpreter.executionEnvironment.policy.evaluatorDepth
        if (depth > maxDepth) {
            val msg = "comparator chain depth > $maxDepth"
            interpreter.currentInvocation?.abort(LimitKind.EVALUATOR_DEPTH, msg, interpreter.providedCallPosition)
                ?: throw ExecutionLimitException(msg, interpreter.providedCallPosition, LimitKind.EVALUATOR_DEPTH)
        }
        return BoundedComparator(comparator, depth)
    }

    private fun depthOf(c: Comparator<RuntimeValue>): Int = if (c is BoundedComparator) c.depth else 1

    private fun unwrapBounded(c: Comparator<RuntimeValue>): Comparator<RuntimeValue> =
        if (c is BoundedComparator) c.delegate else c

    private fun flatReverse(interpreter: Interpreter, c: Comparator<RuntimeValue>): Comparator<RuntimeValue> {
        val inner = unwrapBounded(c)
        return if (inner is FlatReversedComparator) {
            wrapDepth(interpreter, inner.base, (depthOf(c) - 1).coerceAtLeast(1))
        } else {
            wrapDepth(interpreter, FlatReversedComparator(inner), depthOf(c) + 1)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun rawComparatorOf(value: RuntimeValue?): Comparator<RuntimeValue> =
        (value as DelegatedValue<Comparator<RuntimeValue>>).value

    @Suppress("UNCHECKED_CAST")
    private fun comparatorOf(value: RuntimeValue?, interpreter: Interpreter): Comparator<RuntimeValue> {
        interpreter.checkHandleActive(value)
        val raw = rawComparatorOf(value)
        return Comparator { a, b ->
            interpreter.checkHandleActive(value)
            interpreter.chargeHostWork(1L)
            raw.compare(a, b)
        }
    }

    private fun selecting(selector: RuntimeValue): Comparator<RuntimeValue> {
        val lambda = selector as LambdaValue
        return Comparator { a, b -> compareValues(lambda.execute(arrayOf(a)), lambda.execute(arrayOf(b))) }
    }

    private fun comparing(comparison: RuntimeValue): Comparator<RuntimeValue> {
        val lambda = comparison as LambdaValue
        return Comparator { a, b -> (lambda.execute(arrayOf(a, b)) as IntValue).value }
    }

    /** The elements of a list, set or range, as runtime values, metered during collection. */
    @Suppress("UNCHECKED_CAST")
    internal fun elementsOf(receiver: RuntimeValue?, elementType: DataType, interpreter: Interpreter): List<RuntimeValue> {
        val raw = (receiver as KotlinValueHolder<Iterable<*>>).value
        val known = MeteredOps.knownIterableCount(raw)
        if (known != null) {
            interpreter.chargeAllocation(known, 16L, 48L)
        }
        val out = ArrayList<RuntimeValue>()
        for (item in raw) {
            interpreter.chargeHostWork(1L)
            if (known == null) {
                interpreter.chargeAllocationWithLength(out.size.toLong() + 1L, 1L, 16L, 0L)
            }
            out += item as? RuntimeValue ?: wrapPrimitiveValueAsRuntimeValue(item, elementType, interpreter.symbolTable())
        }
        return out
    }

    private fun make(
        name: String,
        returnType: String,
        parameters: List<CustomFunctionParameter>,
        typeParameters: List<TypeParameter> = T,
        receiverType: String? = null,
        modifiers: Set<FunctionModifier> = emptySet(),
        executable: (Interpreter, RuntimeValue?, List<RuntimeValue?>, Map<String, DataType>) -> RuntimeValue,
    ) = CustomFunctionDefinition(
        receiverType = receiverType,
        functionName = name,
        returnType = returnType,
        parameterTypes = parameters,
        typeParameters = typeParameters,
        modifiers = modifiers,
        executable = { interpreter, receiver, args, typeArgs -> executable(interpreter, receiver, args, typeArgs) },
        position = POSITION,
    )

    private fun comparator(name: String, parameters: List<CustomFunctionParameter>, typeParameters: List<TypeParameter> = T, make: (List<RuntimeValue?>) -> Comparator<RuntimeValue>) =
        make(name, "Comparator<T>", parameters, typeParameters) { interpreter, _, args, typeArgs ->
            ComparatorValue(make(args), typeArgs["T"]!!, interpreter.symbolTable())
        }

    private fun then(
        name: String,
        parameters: List<CustomFunctionParameter>,
        modifiers: Set<FunctionModifier> = emptySet(),
        next: (Interpreter, Comparator<RuntimeValue>, List<RuntimeValue?>) -> Comparator<RuntimeValue>,
    ) =
        make(name, "Comparator<T>", parameters, receiverType = "Comparator<T>", modifiers = modifiers) { interpreter, receiver, args, typeArgs ->
            ComparatorValue(next(interpreter, rawComparatorOf(receiver), args), typeArgs["T"]!!, interpreter.symbolTable())
        }

    private val makers = listOf(
        comparator("Comparator", listOf(CustomFunctionParameter("comparison", "(a: T, b: T) -> Int"))) { comparing(it[0]!!) },
        comparator("compareBy", listOf(CustomFunctionParameter("selector", SELECTOR))) { selecting(it[0]!!) },
        comparator("compareByDescending", listOf(CustomFunctionParameter("selector", SELECTOR))) { FlatReversedComparator(selecting(it[0]!!)) },
        comparator("naturalOrder", emptyList(), COMPARABLE_T) { Comparator(::compareValues) },
        comparator("reverseOrder", emptyList(), COMPARABLE_T) { FlatReversedComparator(Comparator(::compareValues)) },
    )

    private val chaining = listOf(
        then("thenBy", listOf(CustomFunctionParameter("selector", SELECTOR))) { interp, first, args ->
            wrapDepth(interp, first.then(selecting(args[0]!!)), depthOf(first) + 1)
        },
        then("thenByDescending", listOf(CustomFunctionParameter("selector", SELECTOR))) { interp, first, args ->
            wrapDepth(interp, first.then(FlatReversedComparator(selecting(args[0]!!))), depthOf(first) + 1)
        },
        then("thenComparator", listOf(CustomFunctionParameter("comparison", "(a: T, b: T) -> Int"))) { interp, first, args ->
            wrapDepth(interp, first.then(comparing(args[0]!!)), depthOf(first) + 1)
        },
        then("then", listOf(CustomFunctionParameter("comparator", "Comparator<T>")), setOf(FunctionModifier.infix)) { interp, first, args ->
            val second = rawComparatorOf(args[0])
            wrapDepth(interp, first.then(second), maxOf(depthOf(first), depthOf(second)) + 1)
        },
        then("thenDescending", listOf(CustomFunctionParameter("comparator", "Comparator<T>"))) { interp, first, args ->
            val second = rawComparatorOf(args[0])
            wrapDepth(interp, first.then(flatReverse(interp, second)), maxOf(depthOf(first), depthOf(second)) + 1)
        },
        then("reversed", emptyList()) { interp, first, _ -> flatReverse(interp, first) },
        make("compare", "Int", listOf(CustomFunctionParameter("a", "T"), CustomFunctionParameter("b", "T")), receiverType = "Comparator<T>") { interpreter, receiver, args, _ ->
            IntValue(comparatorOf(receiver, interpreter).compare(args[0]!!, args[1]!!), interpreter.symbolTable())
        },
    )

    /** What takes a comparator: on a list, a set or a range, as Kotlin offers each on an `Iterable`. */
    private val users = listOf("Iterable<T>", "PrimitiveIterable<T>").flatMap { receiver ->
        val by = listOf(CustomFunctionParameter("comparator", "Comparator<T>"))
        fun elements(interpreter: Interpreter, of: RuntimeValue?, typeArgs: Map<String, DataType>) = elementsOf(of, typeArgs["T"]!!, interpreter)
        listOf(
            make("sortedWith", "List<T>", by, receiverType = receiver) { interpreter, subject, args, typeArgs ->
                val list = elements(interpreter, subject, typeArgs)
                MeteredOps.prechargeCollectionAdd(interpreter, list.size, 0L)
                ListValue(list.sortedWith(comparatorOf(args[0], interpreter)), typeArgs["T"]!!, interpreter.symbolTable())
            },
            make("maxWith", "T", by, receiverType = receiver) { interpreter, subject, args, typeArgs ->
                elements(interpreter, subject, typeArgs).maxWith(comparatorOf(args[0], interpreter))
            },
            make("minWith", "T", by, receiverType = receiver) { interpreter, subject, args, typeArgs ->
                elements(interpreter, subject, typeArgs).minWith(comparatorOf(args[0], interpreter))
            },
            make("maxWithOrNull", "T?", by, receiverType = receiver) { interpreter, subject, args, typeArgs ->
                elements(interpreter, subject, typeArgs).maxWithOrNull(comparatorOf(args[0], interpreter)) ?: NullValue
            },
            make("minWithOrNull", "T?", by, receiverType = receiver) { interpreter, subject, args, typeArgs ->
                elements(interpreter, subject, typeArgs).minWithOrNull(comparatorOf(args[0], interpreter)) ?: NullValue
            },
        )
    } + make("sortWith", "Unit", listOf(CustomFunctionParameter("comparator", "Comparator<T>")), receiverType = "MutableList<T>") { interpreter, subject, args, _ ->
        @Suppress("UNCHECKED_CAST")
        (subject as DelegatedValue<MutableList<RuntimeValue>>).value.sortWith(comparatorOf(args[0], interpreter))
        UnitValue
    }

    val functions: List<CustomFunctionDefinition> = makers + chaining + users
}
